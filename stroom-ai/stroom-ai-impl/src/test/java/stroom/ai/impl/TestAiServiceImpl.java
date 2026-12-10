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

import stroom.cache.api.CacheManager;
import stroom.credentials.api.HttpConfigResolver;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.util.http.HttpClientConfiguration;
import stroom.util.jersey.HttpClientProviderCache;
import stroom.util.json.JsonUtil;
import stroom.util.shared.http.HttpClientConfig;
import stroom.util.shared.time.SimpleDuration;
import stroom.util.time.SimpleDurationUtil;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// What testing a model checks of its endpoint's answers: the model must be one the endpoint serves, and what is
/// shown is that model's own entry, not the whole list.
class TestAiServiceImpl {

    private static final String LISTED = """
            {"object": "list", "data": [
              {"id": "gpt-4o", "object": "model", "created": 1715367049, "owned_by": "system"},
              {"id": "qwen3:32b", "object": "model", "created": 1730000000, "owned_by": "library",
               "context_length": 40960}
            ]}""";

    @Test
    void aListedModelIsFoundAndOnlyItsEntryIsGiven() {
        final Optional<JsonNode> entry = AiServiceImpl.modelEntry(LISTED, "qwen3:32b");

        assertThat(entry).isPresent();
        assertThat(entry.get().path("context_length").asInt()).isEqualTo(40960);
        final String shown = JsonUtil.getMapper(true).writeValueAsString(entry.get());
        assertThat(shown).as("the model's parameters, not every model")
                .contains("\"owned_by\" : \"library\"")
                .doesNotContain("gpt-4o");
    }

    @Test
    void aModelTheEndpointDoesNotListIsNotFound() {
        // The endpoint was reached, but chats with this model would all fail.
        assertThat(AiServiceImpl.modelEntry(LISTED, "gpt-5")).isEmpty();
        assertThat(AiServiceImpl.modelEntry(LISTED, "GPT-4O")).as("IDs are compared exactly").isEmpty();
        assertThat(AiServiceImpl.modelIds(LISTED)).containsExactly("gpt-4o", "qwen3:32b");
    }

    @Test
    void aBodyThatIsNotAModelListListsNothing() {
        assertThat(AiServiceImpl.modelIds("<html>Not found</html>")).isEmpty();
        assertThat(AiServiceImpl.modelIds("{\"error\": \"no\"}")).isEmpty();
        assertThat(AiServiceImpl.modelIds("")).isEmpty();
        assertThat(AiServiceImpl.modelIds(null)).isEmpty();
        assertThat(AiServiceImpl.modelEntry("[1, 2]", "gpt-4o")).isEmpty();
    }

    @Test
    void aModelFoundByItsIdIsDescribedByWhatTheEndpointSaid() {
        assertThat(AiServiceImpl.modelDescription("{\"id\": \"router/any\", \"owned_by\": \"gateway\"}",
                "router/any")).contains("\"owned_by\" : \"gateway\"");
        assertThat(AiServiceImpl.modelDescription("OK", "router/any")).isEqualTo("Model 'router/any' was found.");
    }

    @Test
    void anEmptyBaseUrlMeansOpenAisOwn() {
        // As it does for the model clients; the settings screen gives an empty base URL when none is entered.
        assertThat(AiServiceImpl.getUrl(OpenAIModelDoc.builder().uuid("u").baseUrl("").build(), "models"))
                .isEqualTo("https://api.openai.com/v1/models");
        assertThat(AiServiceImpl.getUrl(OpenAIModelDoc.builder().uuid("u").build(), "models"))
                .isEqualTo("https://api.openai.com/v1/models");
        assertThat(AiServiceImpl.getUrl(OpenAIModelDoc.builder().uuid("u").baseUrl("http://h/v1/").build(),
                "models")).isEqualTo("http://h/v1/models");
    }

    @Test
    void testDefaultHttpClientConfigTimeouts() {
        // From upstream (gh-6017). Now that the model document's timeouts are honoured, the default connection
        // timeout must stay short so an unreachable model server is reported promptly, while the response timeout
        // stays long enough for slow models.
        final AiServiceImpl aiService = new AiServiceImpl(
                null, null, null, null, null, null, null, Mockito.mock(CacheManager.class), null);

        final HttpClientConfig config = aiService.getDefaultHttpClientConfig();

        assertThat(toDuration(config.getConnectionTimeout()))
                .isEqualTo(Duration.ofSeconds(30));
        assertThat(toDuration(config.getTimeout()))
                .isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void testDefaultHttpClientConfigIsReused() {
        final AiServiceImpl aiService = new AiServiceImpl(
                null, null, null, null, null, null, null, Mockito.mock(CacheManager.class), null);

        assertThat(aiService.getDefaultHttpClientConfig())
                .isSameAs(aiService.getDefaultHttpClientConfig());
    }

    @Test
    void theOutputLimitIsSentByBothModelsWhenSet() {
        final AiServiceImpl aiService = aiServiceForModels();
        final OpenAIModelDoc limited = OpenAIModelDoc.builder()
                .uuid("u")
                .modelId("qwen")
                .baseUrl("http://localhost:1/v1")
                .maxOutputTokens(8192)
                .build();

        final ChatModel chatModel = aiService.getChatModel(limited);
        final StreamingChatModel streamingModel = aiService.getStreamingChatModel(limited);

        assertThat(chatModel.defaultRequestParameters().maxOutputTokens()).isEqualTo(8192);
        assertThat(streamingModel.defaultRequestParameters().maxOutputTokens()).isEqualTo(8192);
    }

    @Test
    void noOutputLimitIsSentWhenNoneIsSet() {
        final AiServiceImpl aiService = aiServiceForModels();
        final OpenAIModelDoc unlimited = OpenAIModelDoc.builder()
                .uuid("u")
                .modelId("qwen")
                .baseUrl("http://localhost:1/v1")
                .build();

        assertThat(aiService.getChatModel(unlimited).defaultRequestParameters().maxOutputTokens()).isNull();
        assertThat(aiService.getStreamingChatModel(unlimited).defaultRequestParameters().maxOutputTokens())
                .isNull();
    }

    private static AiServiceImpl aiServiceForModels() {
        final HttpConfigResolver httpConfigResolver = Mockito.mock(HttpConfigResolver.class);
        Mockito.when(httpConfigResolver.resolve(Mockito.any(HttpClientConfig.class)))
                .thenReturn(HttpClientConfiguration.builder().build());
        final HttpClientProviderCache cache = Mockito.mock(HttpClientProviderCache.class);
        return new AiServiceImpl(null, null, null, httpConfigResolver, () -> cache, null, null,
                Mockito.mock(CacheManager.class), null);
    }

    private static Duration toDuration(final SimpleDuration simpleDuration) {
        return SimpleDurationUtil.convertToStroomDuration(simpleDuration).getDuration();
    }
}
