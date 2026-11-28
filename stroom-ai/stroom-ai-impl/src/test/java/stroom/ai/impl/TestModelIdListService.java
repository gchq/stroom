/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.ai.impl;

import stroom.ai.api.AiService;
import stroom.ai.api.OpenAIModelStore;
import stroom.credentials.api.HttpConfigResolver;
import stroom.credentials.api.StoredSecret;
import stroom.credentials.api.StoredSecrets;
import stroom.credentials.shared.AccessTokenSecret;
import stroom.credentials.shared.Credential;
import stroom.openai.shared.ListModelIdsRequest;
import stroom.openai.shared.ListModelIdsResponse;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.http.HttpClientConfiguration;
import stroom.util.jersey.HttpClientProvider;
import stroom.util.jersey.HttpClientProviderCache;
import stroom.util.shared.PermissionException;
import stroom.util.shared.http.HttpClientConfig;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Listing the models an AI model's endpoint serves, to suggest for its model ID.
class TestModelIdListService {

    private static final String LISTED = """
            {"object": "list", "data": [
              {"id": "qwen3:32b", "object": "model"},
              {"id": "GPT-4o", "object": "model"},
              {"id": "gpt-4o-mini", "object": "model"},
              {"id": "qwen3:32b", "object": "model"},
              {"id": "", "object": "model"},
              {"object": "model"},
              {"id": 42, "object": "model"},
              {"id": "alpha", "object": "model"}
            ]}""";

    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final OpenAIModelStore store = Mockito.mock(OpenAIModelStore.class);
    private final StoredSecrets storedSecrets = Mockito.mock(StoredSecrets.class);
    private final AiService aiService = Mockito.mock(AiService.class);
    private final HttpClientProviderCache cache = Mockito.mock(HttpClientProviderCache.class);
    private final CloseableHttpClient httpClient = HttpClients.createDefault();
    // What each request to the endpoint carried as its Authorization header ("" for none).
    private final List<String> authorisations = new CopyOnWriteArrayList<>();
    private final Map<String, Answer> answers = new ConcurrentHashMap<>();

    private HttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();

        final HttpClientProvider provider = Mockito.mock(HttpClientProvider.class);
        Mockito.when(provider.get()).thenReturn(httpClient);
        Mockito.when(cache.get(Mockito.any())).thenReturn(provider);
        Mockito.when(aiService.getDefaultHttpClientConfig()).thenReturn(HttpClientConfig.builder().build());
        Mockito.when(securityContext.useAsReadResult(Mockito.any())).thenAnswer(invocation ->
                invocation.<Supplier<?>>getArgument(0).get());
        Mockito.when(storedSecrets.get("screen-key")).thenReturn(secret("screen-token"));
        Mockito.when(storedSecrets.get("saved-key")).thenReturn(secret("saved-token"));
        Mockito.when(store.readDocument(Mockito.any())).thenReturn(OpenAIModelDoc.builder()
                .uuid("model-uuid")
                .apiKey("saved-key")
                .build());
        allowEdit(true);
    }

    @AfterEach
    void tearDown() throws IOException {
        server.stop(0);
        httpClient.close();
    }

    @Test
    void listsTheModelIdsSortedEachOnce() {
        answer("/v1/models", 200, LISTED);

        final ListModelIdsResponse response = service().listModelIds(request("screen-key", true));

        assertThat(response.getModelIds())
                .as("sorted ignoring case, each once, only textual non-blank ids")
                .containsExactly("alpha", "GPT-4o", "gpt-4o-mini", "qwen3:32b");
        assertThat(response.getMessage()).isNull();
        assertThat(authorisations).containsExactly("Bearer screen-token");
    }

    @Test
    void theSavedKeyIsUsedOnlyWhenTheKeyWasNotChangedOnScreen() {
        answer("/v1/models", 200, LISTED);

        // Untouched: whatever the screen shows (here nothing, as if the credential hadn't loaded), the saved key.
        service().listModelIds(request(null, false));
        // Changed to another key: that one.
        service().listModelIds(request("screen-key", true));
        // Changed to none: none, though one is saved.
        service().listModelIds(request(null, true));

        assertThat(authorisations).containsExactly("Bearer saved-token", "Bearer screen-token", "");
        Mockito.verify(store, Mockito.times(1)).readDocument(Mockito.any());
    }

    @Test
    void aUserWhoCannotEditTheModelIsRefusedBeforeAnyRequest() {
        answer("/v1/models", 200, LISTED);
        allowEdit(false);
        Mockito.when(securityContext.hasDocumentPermission(Mockito.any(), Mockito.eq(DocumentPermission.USE)))
                .thenReturn(true);

        assertThatThrownBy(() -> service().listModelIds(request(null, false)))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("EDIT permission on AI model");
        assertThat(authorisations).as("no request made").isEmpty();
        Mockito.verifyNoInteractions(store, storedSecrets);
        Mockito.verify(securityContext).hasDocumentPermission(
                Mockito.argThat(docRef -> "model-uuid".equals(docRef.getUuid())
                                          && OpenAIModelDoc.TYPE.equals(docRef.getType())),
                Mockito.eq(DocumentPermission.EDIT));
    }

    @Test
    void aKeyTheUserCannotUseIsSaidAndNotSent() {
        answer("/v1/models", 200, LISTED);
        Mockito.when(storedSecrets.get("saved-key")).thenThrow(
                new PermissionException(null, "You do not have permission to view these credentials"));

        final ListModelIdsResponse response = service().listModelIds(request(null, false));

        assertThat(response.getModelIds()).isEmpty();
        assertThat(response.getMessage()).contains("permission");
        assertThat(authorisations).isEmpty();
    }

    @Test
    void moreModelsThanTheCapGiveTheFirstSortedAndSaySo() {
        answer("/v1/models", 200, LISTED);

        final ListModelIdsResponse response = service(Duration.ofSeconds(5), 1_000_000, 2)
                .listModelIds(request(null, true));

        assertThat(response.getModelIds()).containsExactly("alpha", "GPT-4o");
        assertThat(response.getMessage()).isEqualTo("The endpoint lists 4 models; the first 2 are suggested.");
    }

    @Test
    void anAnswerOverTheByteCapIsNotRead() {
        answer("/v1/models", 200, LISTED);

        final ListModelIdsResponse response = service(Duration.ofSeconds(5), 100, 2_000)
                .listModelIds(request(null, true));

        assertThat(response.getModelIds()).isEmpty();
        assertThat(response.getMessage()).endsWith("gave a list of models over 100 bytes, too long to read.");
    }

    @Test
    void aSlowEndpointIsGivenUpOn() {
        server.createContext("/slow/models", exchange -> {
            try {
                Thread.sleep(3_000);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, LISTED);
        });
        final long start = System.nanoTime();

        final ListModelIdsResponse response = service(Duration.ofMillis(300), 1_000_000, 2_000)
                .listModelIds(new ListModelIdsRequest(model("/slow", null), true));

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        assertThat(response.getModelIds()).isEmpty();
        assertThat(response.getMessage()).endsWith("didn't give its list of models within 300 ms.");
    }

    @Test
    void theClientsTimeoutsAreNoLongerThanTheListingIsAllowed() {
        answer("/v1/models", 200, LISTED);
        final OpenAIModelDoc onScreen = model("/v1", null).copy()
                .httpClientConfiguration(HttpClientConfig.builder().build())
                .build();

        service().listModelIds(new ListModelIdsRequest(onScreen, true));

        final ArgumentCaptor<HttpClientConfiguration> captor = ArgumentCaptor.forClass(HttpClientConfiguration.class);
        Mockito.verify(cache).get(captor.capture());
        assertThat(captor.getValue().getConnectionTimeout().getDuration()).isEqualTo(Duration.ofSeconds(5));
        assertThat(captor.getValue().getTimeout().getDuration()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void aRefusalSaysWhatToCheckAndNeverTheKey() {
        answer("/v1/models", 401, "{\"error\": \"bad key screen-token\"}");

        final ListModelIdsResponse response = service().listModelIds(request("screen-key", true));

        assertThat(response.getModelIds()).isEmpty();
        assertThat(response.getMessage())
                .isEqualTo("GET " + baseUrl() + "/v1/models returned 401 Unauthorized. Check the API key.")
                .doesNotContain("screen-token");
    }

    @Test
    void aMissingListSaysToCheckTheBaseUrl() {
        final ListModelIdsResponse response = service().listModelIds(new ListModelIdsRequest(
                model("/nothing-here", null), true));

        assertThat(response.getMessage()).endsWith("returned 404 Not Found. Check the base URL.");
    }

    @Test
    void anAnswerThatIsNotAModelListListsNothingAndSaysWhy() {
        answer("/html/models", 200, "<html>Hello</html>");
        answer("/other/models", 200, "{\"models\": []}");
        answer("/empty/models", 200, "{\"data\": []}");

        assertThat(service().listModelIds(new ListModelIdsRequest(model("/html", null), true)).getMessage())
                .isEqualTo("The endpoint's answer isn't JSON.");
        assertThat(service().listModelIds(new ListModelIdsRequest(model("/other", null), true)).getMessage())
                .isEqualTo("The endpoint's answer isn't a list of models.");
        assertThat(service().listModelIds(new ListModelIdsRequest(model("/empty", null), true)).getMessage())
                .isEqualTo("The endpoint lists no models.");
    }

    @Test
    void anUnreachableEndpointSaysSo() throws IOException {
        final String url = baseUrl();
        server.stop(0);

        final ListModelIdsResponse response = service().listModelIds(new ListModelIdsRequest(
                OpenAIModelDoc.builder().uuid("model-uuid").baseUrl(url + "/v1").build(), true));

        assertThat(response.getModelIds()).isEmpty();
        assertThat(response.getMessage()).startsWith("Couldn't reach " + url + "/v1/models: ");
    }

    @Test
    void aBadBaseUrlSaysSo() {
        final ListModelIdsResponse response = service().listModelIds(new ListModelIdsRequest(
                OpenAIModelDoc.builder().uuid("model-uuid").baseUrl("not a url").build(), true));

        assertThat(response.getModelIds()).isEmpty();
        assertThat(response.getMessage()).isNotBlank();
    }

    @Test
    void noModelListsNothing() {
        assertThat(service().listModelIds(null).getMessage()).isEqualTo("No model was given.");
        assertThat(service().listModelIds(new ListModelIdsRequest(null, true)).getMessage())
                .isEqualTo("No model was given.");
    }

    private ModelIdListService service() {
        return service(Duration.ofSeconds(5), 1_000_000, 2_000);
    }

    private ModelIdListService service(final Duration timeout, final int maxBytes, final int maxIds) {
        return new ModelIdListService(
                () -> securityContext,
                () -> store,
                () -> storedSecrets,
                new HttpConfigResolver(() -> storedSecrets),
                () -> cache,
                () -> aiService,
                timeout,
                maxBytes,
                maxIds);
    }

    private ListModelIdsRequest request(final String apiKeyName, final boolean apiKeyChanged) {
        return new ListModelIdsRequest(model("/v1", apiKeyName), apiKeyChanged);
    }

    private OpenAIModelDoc model(final String path, final String apiKeyName) {
        return OpenAIModelDoc.builder()
                .uuid("model-uuid")
                .baseUrl(baseUrl() + path)
                .apiKey(apiKeyName)
                .build();
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void answer(final String path, final int code, final String body) {
        answers.put(path, new Answer(code, body));
    }

    private void handle(final HttpExchange exchange) throws IOException {
        authorisations.add(Objects.requireNonNullElse(
                exchange.getRequestHeaders().getFirst("Authorization"), ""));
        final Answer answer = answers.get(exchange.getRequestURI().getPath());
        if (answer == null) {
            respond(exchange, 404, "");
        } else {
            respond(exchange, answer.code(), answer.body());
        }
    }

    private static void respond(final HttpExchange exchange, final int code, final String body) throws IOException {
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(code, bytes.length == 0
                ? -1
                : bytes.length);
        try (final OutputStream outputStream = exchange.getResponseBody()) {
            outputStream.write(bytes);
        }
    }

    private void allowEdit(final boolean allowed) {
        Mockito.when(securityContext.hasDocumentPermission(Mockito.any(), Mockito.eq(DocumentPermission.EDIT)))
                .thenReturn(allowed);
    }

    private static StoredSecret secret(final String token) {
        return new StoredSecret(new Credential(), new AccessTokenSecret(token), null);
    }

    private record Answer(int code, String body) {

    }
}
