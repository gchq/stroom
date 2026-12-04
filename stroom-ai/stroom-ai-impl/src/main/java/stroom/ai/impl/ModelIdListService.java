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
import stroom.credentials.api.StoredSecrets;
import stroom.docref.DocRef;
import stroom.openai.shared.ListModelIdsRequest;
import stroom.openai.shared.ListModelIdsResponse;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.http.HttpClientUtil;
import stroom.util.jersey.HttpClientProvider;
import stroom.util.jersey.HttpClientProviderCache;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.net.SsrfGuard;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;
import stroom.util.shared.http.HttpClientConfig;
import stroom.util.shared.time.SimpleDuration;
import stroom.util.shared.time.TimeUnit;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.util.Timeout;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/// Lists the IDs of the models an AI model's endpoint serves (OpenAI's `GET <base URL>/models`), to suggest for
/// the model ID on its settings screen. The endpoint is asked with the settings as they are on screen, by a user
/// who can edit the model, through the same HTTP client setup (proxy, TLS, headers) a chat with it uses. The ask
/// is short (a few seconds) and its answer capped, as it is only a convenience: the user may type any model ID.
@Singleton
public class ModelIdListService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ModelIdListService.class);

    // How long the endpoint has to answer in full.
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    // The most of an answer read. Some endpoints describe each model at length (hundreds of models, ~1 MiB).
    static final int DEFAULT_MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    // The most model IDs given to the screen.
    static final int DEFAULT_MAX_MODEL_IDS = 2_000;

    private static final int READ_BUFFER_BYTES = 8 * 1024;

    private final Provider<SecurityContext> securityContextProvider;
    private final Provider<OpenAIModelStore> openAIModelStoreProvider;
    private final Provider<StoredSecrets> storedSecretsProvider;
    private final HttpConfigResolver httpConfigResolver;
    private final Provider<HttpClientProviderCache> httpClientCacheProvider;
    private final Provider<AiService> aiServiceProvider;
    private final Duration timeout;
    private final int maxResponseBytes;
    private final int maxModelIds;

    @Inject
    ModelIdListService(final Provider<SecurityContext> securityContextProvider,
                       final Provider<OpenAIModelStore> openAIModelStoreProvider,
                       final Provider<StoredSecrets> storedSecretsProvider,
                       final HttpConfigResolver httpConfigResolver,
                       final Provider<HttpClientProviderCache> httpClientCacheProvider,
                       final Provider<AiService> aiServiceProvider) {
        this(securityContextProvider,
                openAIModelStoreProvider,
                storedSecretsProvider,
                httpConfigResolver,
                httpClientCacheProvider,
                aiServiceProvider,
                DEFAULT_TIMEOUT,
                DEFAULT_MAX_RESPONSE_BYTES,
                DEFAULT_MAX_MODEL_IDS);
    }

    /// For tests, with limits of their own.
    ModelIdListService(final Provider<SecurityContext> securityContextProvider,
                       final Provider<OpenAIModelStore> openAIModelStoreProvider,
                       final Provider<StoredSecrets> storedSecretsProvider,
                       final HttpConfigResolver httpConfigResolver,
                       final Provider<HttpClientProviderCache> httpClientCacheProvider,
                       final Provider<AiService> aiServiceProvider,
                       final Duration timeout,
                       final int maxResponseBytes,
                       final int maxModelIds) {
        this.securityContextProvider = securityContextProvider;
        this.openAIModelStoreProvider = openAIModelStoreProvider;
        this.storedSecretsProvider = storedSecretsProvider;
        this.httpConfigResolver = httpConfigResolver;
        this.httpClientCacheProvider = httpClientCacheProvider;
        this.aiServiceProvider = aiServiceProvider;
        this.timeout = timeout;
        this.maxResponseBytes = maxResponseBytes;
        this.maxModelIds = maxModelIds;
    }

    /// Lists the IDs of the models the endpoint serves.
    ///
    /// @param request The model with the settings on screen, and whether its API key was changed there.
    /// @return The model IDs, sorted; or none, with why, when the endpoint couldn't be asked or its answer isn't a
    /// list of models.
    /// @throws PermissionException When the user can't edit the model.
    public ListModelIdsResponse listModelIds(final ListModelIdsRequest request) {
        final OpenAIModelDoc onScreen = NullSafe.get(request, ListModelIdsRequest::getModel);
        if (onScreen == null || NullSafe.isBlankString(onScreen.getUuid())) {
            return new ListModelIdsResponse(List.of(), "No model was given.");
        }

        // Stroom connects to a URL given in the request, with a stored API key, so only someone who could save
        // these settings on the model may ask, as for testing the model.
        final DocRef docRef = DocRef.builder()
                .uuid(onScreen.getUuid())
                .type(OpenAIModelDoc.TYPE)
                .build();
        final SecurityContext securityContext = securityContextProvider.get();
        if (!securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have EDIT permission on AI model " + docRef);
        }

        // The screen shows the saved key only once it has loaded (and not at all to a user who can't see the
        // credential), so unless the user chose a key there, the saved one is used.
        final String apiKeyName = request.isApiKeyChanged()
                ? onScreen.getApiKeyName()
                : savedApiKeyName(docRef);

        final String url = AiServiceImpl.getUrl(onScreen, "models");
        try {
            return parse(fetch(url, onScreen, apiKeyName), maxModelIds);
        } catch (final ListingException e) {
            return new ListModelIdsResponse(List.of(), e.getMessage());
        } catch (final SocketTimeoutException e) {
            LOGGER.debug(() -> "listModelIds: GET '" + url + "' timed out: " + e.getMessage(), e);
            return new ListModelIdsResponse(List.of(), notInTime(url));
        } catch (final IOException e) {
            LOGGER.debug(() -> "listModelIds: GET '" + url + "' failed: " + e.getMessage(), e);
            return new ListModelIdsResponse(List.of(), "Couldn't reach " + url + ": "
                                                       + NullSafe.nonBlankStringElse(e.getMessage(), e.toString()));
        } catch (final PermissionException e) {
            // Of the API key: the user can't use the credential.
            return new ListModelIdsResponse(List.of(), NullSafe.nonBlankStringElse(e.getMessage(),
                    "You can't use the API key's credential."));
        } catch (final RuntimeException e) {
            // A URL that isn't one, or one Stroom won't connect to, say.
            LOGGER.debug(() -> "listModelIds: GET '" + url + "' failed: " + e.getMessage(), e);
            return new ListModelIdsResponse(List.of(), NullSafe.nonBlankStringElse(e.getMessage(), e.toString()));
        }
    }

    // The name of the API key's credential saved on the model, or null for none.
    private String savedApiKeyName(final DocRef docRef) {
        final OpenAIModelDoc saved = openAIModelStoreProvider.get().readDocument(docRef);
        return NullSafe.get(saved, OpenAIModelDoc::getApiKeyName);
    }

    // The body of the endpoint's answer to GET url, read within the time and size limits.
    private String fetch(final String url,
                         final OpenAIModelDoc onScreen,
                         final String apiKeyName) throws IOException {
        // Reject cloud-metadata/wildcard targets, as for every other request to a model's endpoint.
        SsrfGuard.rejectMetadataAndWildcard(url);

        final HttpClientConfig httpClientConfig = limited(NullSafe.getOrElseGet(
                onScreen,
                OpenAIModelDoc::getHttpClientConfiguration,
                () -> aiServiceProvider.get().getDefaultHttpClientConfig()));

        final HttpGet httpGet = new HttpGet(url);
        httpGet.addHeader(HttpHeaders.ACCEPT, ContentType.APPLICATION_JSON.getMimeType());
        if (NullSafe.isNonBlankString(apiKeyName)) {
            AiServiceImpl.apiKey(securityContextProvider.get(), storedSecretsProvider.get(), apiKeyName)
                    .ifPresent(apiKey -> httpGet.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey));
        }
        HttpClientUtil.headers(httpClientConfig).forEach((name, value) -> {
            if (!httpGet.containsHeader(name)) {
                httpGet.addHeader(name, value);
            }
        });
        // The request's own limits too, so a slow answer is cut whatever client it goes through.
        httpGet.setConfig(RequestConfig.custom()
                .setResponseTimeout(Timeout.of(timeout))
                .setConnectionRequestTimeout(Timeout.of(timeout))
                .build());

        final long deadline = System.nanoTime() + timeout.toNanos();
        try (final HttpClientProvider httpClientProvider =
                httpClientCacheProvider.get().get(httpConfigResolver.resolve(httpClientConfig))) {
            return httpClientProvider.get().execute(httpGet, response -> read(url, response, deadline));
        }
    }

    // The model's HTTP client configuration with timeouts no longer than the ask is allowed.
    private HttpClientConfig limited(final HttpClientConfig httpClientConfig) {
        final SimpleDuration limit = SimpleDuration.builder()
                .time(timeout.toMillis())
                .timeUnit(TimeUnit.MILLISECONDS)
                .build();
        return httpClientConfig.copy()
                .timeout(limit)
                .connectionTimeout(limit)
                .connectionRequestTimeout(limit)
                .build();
    }

    private String read(final String url,
                        final ClassicHttpResponse response,
                        final long deadline) throws IOException {
        final int code = response.getCode();
        LOGGER.debug(() -> "listModelIds: GET '" + url + "' returned " + code);
        if (code < HttpStatus.SC_SUCCESS || code >= HttpStatus.SC_REDIRECTION) {
            throw new ListingException(describeStatus(url, code, response.getReasonPhrase()));
        }

        final HttpEntity entity = response.getEntity();
        if (entity == null) {
            throw new ListingException(url + " gave no list of models.");
        }
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (final InputStream inputStream = entity.getContent()) {
            final byte[] buffer = new byte[READ_BUFFER_BYTES];
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                if (body.size() + read > maxResponseBytes) {
                    throw new ListingException(url + " gave a list of models over "
                                               + describeBytes(maxResponseBytes) + ", too long to read.");
                }
                body.write(buffer, 0, read);
                if (System.nanoTime() > deadline) {
                    throw new ListingException(notInTime(url));
                }
            }
        }
        return body.toString(StandardCharsets.UTF_8);
    }

    private String notInTime(final String url) {
        return url + " didn't give its list of models within " + describeDuration(timeout) + ".";
    }

    /// The model IDs an OpenAI-compatible `/models` answer lists (`data[].id`), each once, sorted.
    ///
    /// @param body        The answer's body.
    /// @param maxModelIds The most IDs to give.
    /// @return The IDs, or none with why when the body isn't such a list; when it lists more than the most, the
    /// first of them sorted, saying so.
    static ListModelIdsResponse parse(final String body, final int maxModelIds) {
        final JsonNode root;
        try {
            root = JsonUtil.getMapper().readTree(NullSafe.string(body));
        } catch (final JacksonException e) {
            LOGGER.debug(() -> "parse: not JSON: " + e.getMessage(), e);
            return new ListModelIdsResponse(List.of(), "The endpoint's answer isn't JSON.");
        }
        final JsonNode data = root == null
                ? null
                : root.path("data");
        if (data == null || !data.isArray()) {
            return new ListModelIdsResponse(List.of(), "The endpoint's answer isn't a list of models.");
        }

        final Set<String> ids = new LinkedHashSet<>();
        for (final JsonNode model : data) {
            final JsonNode id = model.path("id");
            if (id.isTextual() && NullSafe.isNonBlankString(id.asText())) {
                ids.add(id.asText());
            }
        }
        if (ids.isEmpty()) {
            return new ListModelIdsResponse(List.of(), "The endpoint lists no models.");
        }

        final List<String> sorted = new ArrayList<>(ids);
        sorted.sort(String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder()));
        if (sorted.size() > maxModelIds) {
            return new ListModelIdsResponse(List.copyOf(sorted.subList(0, maxModelIds)),
                    "The endpoint lists " + sorted.size() + " models; the first " + maxModelIds + " are suggested.");
        }
        return new ListModelIdsResponse(sorted, null);
    }

    // What a failed status says, briefly, with what to check where that is clear.
    private static String describeStatus(final String url, final int code, final String reasonPhrase) {
        final StringBuilder sb = new StringBuilder("GET ")
                .append(url)
                .append(" returned ")
                .append(code);
        if (NullSafe.isNonBlankString(reasonPhrase)) {
            sb.append(" ").append(reasonPhrase);
        }
        sb.append(".");
        if (code == HttpStatus.SC_UNAUTHORIZED || code == HttpStatus.SC_FORBIDDEN) {
            sb.append(" Check the API key.");
        } else if (code == HttpStatus.SC_NOT_FOUND) {
            sb.append(" Check the base URL.");
        } else if (code >= HttpStatus.SC_REDIRECTION && code < HttpStatus.SC_CLIENT_ERROR) {
            sb.append(" The redirect wasn't followed.");
        }
        return sb.toString();
    }

    private static String describeDuration(final Duration duration) {
        if (duration.toMillis() % 1_000 != 0) {
            return duration.toMillis() + " ms";
        }
        return duration.toSeconds() == 1
                ? "1 second"
                : duration.toSeconds() + " seconds";
    }

    private static String describeBytes(final int bytes) {
        return bytes % (1024 * 1024) == 0
                ? (bytes / (1024 * 1024)) + " MiB"
                : bytes + " bytes";
    }

    /// A failure of the listing to tell the user as it is.
    private static final class ListingException extends IOException {

        private ListingException(final String message) {
            super(message);
        }
    }
}
