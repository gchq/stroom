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
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.task.api.TaskTerminatedException;
import stroom.util.http.HttpClientConfiguration;
import stroom.util.jersey.HttpClientProvider;
import stroom.util.jersey.HttpClientProviderCache;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestModelStreamer {

    private final AiService aiService = Mockito.mock(AiService.class);
    private final ModelStreamer modelStreamer = new ModelStreamer(aiService);
    private final AtomicInteger nextId = new AtomicInteger(100);
    private final List<String> written = new ArrayList<>();
    private final ChatRequest request = ChatRequest.builder()
            .messages(List.of(UserMessage.from("hello")))
            .build();

    {
        Mockito.when(aiService.storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString()))
                .thenAnswer(invocation -> {
                    written.add(invocation.getArgument(1) + ":" + invocation.getArgument(2));
                    return new AiChatMessage(nextId.getAndIncrement(), invocation.getArgument(0), 0L,
                            invocation.getArgument(1), null, invocation.getArgument(2), 1, null);
                });
    }

    @Test
    void theAnswerAndReasoningAreWrittenAsTheyArriveThenRemoved() {
        final String thinking = "Thinking about it. ".repeat(4);
        final String answer = "The answer is 42.";
        final StreamingChatModel model = slowModel(thinking, answer);

        final ModelStreamer.StreamedResponse streamed = modelStreamer.chat(model, request, 5, true, () -> false);

        assertThat(streamed.response().aiMessage().text()).isEqualTo(answer);
        assertThat(streamed.thinkingMs()).isPositive();
        // Each row holds what had arrived when it was written, which (on a busy machine) may be just a
        // character or two, so check it is the start of the text rather than some particular amount of it.
        assertThat(written).anySatisfy(row -> assertStartOf(row, "STREAMING_THINKING:", thinking));
        assertThat(written).anySatisfy(row -> assertStartOf(row, "STREAMING_ANSWER:", answer));
        // Both rows are removed once the call ends, as the caller stores the finished answer and reasoning.
        Mockito.verify(aiService, Mockito.times(written.size())).deleteMessage(Mockito.anyInt());
    }

    private static void assertStartOf(final String row, final String prefix, final String text) {
        assertThat(row).startsWith(prefix);
        final String written = row.substring(prefix.length());
        assertThat(written).isNotEmpty();
        assertThat(text).startsWith(written);
    }

    @Test
    void reasoningIsNotWrittenWhenNotShown() {
        final StreamingChatModel model = slowModel("Thinking about it. ".repeat(4), "The answer is 42.");

        modelStreamer.chat(model, request, 5, false, () -> false);

        assertThat(written).noneSatisfy(row -> assertThat(row).startsWith("STREAMING_THINKING"));
    }

    @Test
    void stoppingTheRunStopsTheCall() {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final StreamingChatModel model = slowModel("x".repeat(200), "never finished");

        new Thread(() -> {
            sleep(ModelStreamer.FLUSH_INTERVAL.toMillis() * 2);
            cancelled.set(true);
        }).start();

        assertThatThrownBy(() -> modelStreamer.chat(model, request, 5, true, cancelled::get))
                .isInstanceOf(TaskTerminatedException.class);
        Mockito.verify(aiService, Mockito.atLeastOnce()).deleteMessage(Mockito.anyInt());
    }

    @Test
    void anErrorFromTheModelIsThrown() {
        final StreamingChatModel model = new StreamingChatModel() {
            @Override
            public void doChat(final ChatRequest chatRequest, final StreamingChatResponseHandler handler) {
                handler.onError(new IllegalStateException("context_length_exceeded"));
            }
        };

        assertThatThrownBy(() -> modelStreamer.chat(model, request, 5, true, () -> false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("context_length_exceeded");
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(),
                Mockito.anyString());
    }

    @Test
    void theStubStreamsItsThinking() {
        final ModelStreamer.StreamedResponse streamed = modelStreamer.chat(
                new StubStreamingChatModel(new StubChatModel()),
                ChatRequest.builder().messages(List.of(UserMessage.from("hello [[think]]"))).build(),
                5, true, () -> false);

        assertThat(streamed.response().aiMessage().thinking()).contains("Planning the answer");
        assertThat(streamed.response().aiMessage().text()).contains("You asked: hello");
    }

    @Test
    void theReasoningIsWrittenLessOftenAsItGrows() {
        assertThat(ModelStreamer.thinkingInterval(0)).isEqualTo(ModelStreamer.FLUSH_INTERVAL);
        assertThat(ModelStreamer.thinkingInterval(ModelStreamer.THINKING_CHARS_PER_INTERVAL - 1))
                .isEqualTo(ModelStreamer.FLUSH_INTERVAL);
        assertThat(ModelStreamer.thinkingInterval(ModelStreamer.THINKING_CHARS_PER_INTERVAL * 3))
                .isEqualTo(ModelStreamer.FLUSH_INTERVAL.multipliedBy(4));
        assertThat(ModelStreamer.thinkingInterval(1_000_000)).isEqualTo(ModelStreamer.MAX_THINKING_INTERVAL);
        assertThat(ModelStreamer.thinkingInterval(Integer.MAX_VALUE)).isEqualTo(ModelStreamer.MAX_THINKING_INTERVAL);
    }

    @Test
    void longReasoningIsNotRewrittenEveryInterval() {
        // Seen with a local Qwen model: 100,000s of characters of reasoning, rewritten whole every 300 ms.
        final String longThinking = "x".repeat(100_000);
        final StreamingChatModel model = new StreamingChatModel() {
            @Override
            public void doChat(final ChatRequest chatRequest, final StreamingChatResponseHandler handler) {
                handler.onPartialThinking(new PartialThinking(longThinking));
                // More arrives for several intervals, each of which rewrote the whole text.
                for (int i = 0; i < 30; i++) {
                    sleep(50);
                    handler.onPartialThinking(new PartialThinking("y"));
                }
                handler.onPartialResponse("Done.");
                sleep(ModelStreamer.FLUSH_INTERVAL.toMillis() * 2);
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.builder().text("Done.").thinking(longThinking).build())
                        .build());
            }
        };

        modelStreamer.chat(model, request, 5, true, () -> false);

        // Written once while it grew, as it had already grown long, then in full once the answer started; the
        // answer is still written as it arrives.
        assertThat(written).filteredOn(row -> row.startsWith("STREAMING_THINKING:")).hasSize(1);
        Mockito.verify(aiService, Mockito.times(1)).updateMessageText(Mockito.eq(100), Mockito.anyString());
        Mockito.verify(aiService).updateMessageText(100, longThinking + "y".repeat(30));
        assertThat(written).contains("STREAMING_ANSWER:Done.");
    }

    @Test
    void stoppingAStreamedAnswerAbortsTheRequestAtOnce() throws Exception {
        // The model streams a chunk every 50 ms for ever. Closing the stream read the rest of its body, so a stop
        // waited for the model to finish.
        try (final EndlessModelServer server = EndlessModelServer.start(Duration.ZERO);
                final CloseableHttpClient httpClient = HttpClients.createDefault()) {
            assertStopAbortsTheRequest(server, httpClient, streamingModel(server, httpClient), true);
        }
    }

    @Test
    void stoppingBeforeTheFirstChunkAbortsTheRequest() throws Exception {
        // The model sends nothing for 1.5 s, so the stop comes before the first chunk, when there was no stream to
        // cancel and the request carried on on its own.
        try (final EndlessModelServer server = EndlessModelServer.start(Duration.ofMillis(1500));
                final CloseableHttpClient httpClient = HttpClients.createDefault()) {
            assertStopAbortsTheRequest(server, httpClient, streamingModel(server, httpClient), true);
        }
    }

    @Test
    void stoppingAnUnseenBlockingCallAbortsTheRequest() throws Exception {
        try (final EndlessModelServer server = EndlessModelServer.start(Duration.ofMillis(1500));
                final CloseableHttpClient httpClient = HttpClients.createDefault()) {
            assertStopAbortsTheRequest(server, httpClient, null, false);
        }
    }

    private void assertStopAbortsTheRequest(final EndlessModelServer server,
                                            final CloseableHttpClient httpClient,
                                            final StreamingChatModel streamingModel,
                                            final boolean seen) throws Exception {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final CompletableFuture<Throwable> outcome = CompletableFuture.supplyAsync(() -> {
            try {
                if (seen) {
                    modelStreamer.chat(streamingModel, request, 5, true, cancelled::get);
                } else {
                    modelStreamer.callUnseen(chatModel(server, httpClient), null, request, 5, cancelled::get);
                }
                return null;
            } catch (final RuntimeException e) {
                return e;
            }
        });
        assertThat(server.requested.await(5, TimeUnit.SECONDS)).isTrue();
        sleep(500);
        final long stopMs = System.currentTimeMillis();
        cancelled.set(true);

        final Throwable thrown = outcome.get(10, TimeUnit.SECONDS);
        assertThat(thrown).isInstanceOf(TaskTerminatedException.class);
        assertThat(System.currentTimeMillis() - stopMs).isLessThan(1000);
        // The server sees the connection closed, rather than the request carrying on.
        assertThat(server.closed.await(5, TimeUnit.SECONDS)).isTrue();
    }

    private static OpenAiStreamingChatModel streamingModel(final EndlessModelServer server,
                                                           final CloseableHttpClient httpClient) {
        return OpenAiStreamingChatModel.builder()
                .baseUrl(server.baseUrl())
                .apiKey("key")
                .modelName("fake")
                .httpClientBuilder(clientBuilder(httpClient))
                .build();
    }

    private static OpenAiChatModel chatModel(final EndlessModelServer server, final CloseableHttpClient httpClient) {
        return OpenAiChatModel.builder()
                .baseUrl(server.baseUrl())
                .apiKey("key")
                .modelName("fake")
                .maxRetries(0)
                .httpClientBuilder(clientBuilder(httpClient))
                .build();
    }

    private static ApacheHttpClientBuilder clientBuilder(final CloseableHttpClient httpClient) {
        final HttpClientProvider provider = Mockito.mock(HttpClientProvider.class);
        Mockito.when(provider.get()).thenReturn(httpClient);
        final HttpClientProviderCache cache = Mockito.mock(HttpClientProviderCache.class);
        Mockito.when(cache.get(Mockito.any())).thenReturn(provider);
        return new ApacheHttpClientBuilder(cache, HttpClientConfiguration.builder().build(), Map.of());
    }

    /// A model that sends its reasoning, then its answer, a character at a time, slowly enough for several
    /// writes to be made while it does.
    private static StreamingChatModel slowModel(final String thinking, final String answer) {
        return new StreamingChatModel() {
            @Override
            public void doChat(final ChatRequest chatRequest, final StreamingChatResponseHandler handler) {
                for (final char c : thinking.toCharArray()) {
                    handler.onPartialThinking(new PartialThinking(String.valueOf(c)));
                    sleep(10);
                }
                for (final char c : answer.toCharArray()) {
                    handler.onPartialResponse(String.valueOf(c));
                    sleep(30);
                }
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.builder().text(answer).thinking(thinking).build())
                        .build());
            }
        };
    }

    private static void sleep(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }


    // --------------------------------------------------------------------------------


    /// An OpenAI-compatible server whose model, after an optional delay, streams its answer a chunk every
    /// 50 ms for ever, noting when the request arrives and when it finds the connection closed.
    private static final class EndlessModelServer implements AutoCloseable {

        private final HttpServer server;
        private final Duration firstChunkDelay;
        private final CountDownLatch requested = new CountDownLatch(1);
        private final CountDownLatch closed = new CountDownLatch(1);

        private EndlessModelServer(final Duration firstChunkDelay) throws IOException {
            this.firstChunkDelay = firstChunkDelay;
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/v1/chat/completions", this::handle);
            server.start();
        }

        private static EndlessModelServer start(final Duration firstChunkDelay) throws IOException {
            return new EndlessModelServer(firstChunkDelay);
        }

        private String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        }

        private void handle(final HttpExchange exchange) throws IOException {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                requested.countDown();
                sleep(firstChunkDelay.toMillis());
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                final OutputStream out = exchange.getResponseBody();
                final byte[] chunk = ("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"model\":"
                                      + "\"fake\",\"choices\":[{\"index\":0,\"delta\":"
                                      + "{\"content\":\"hmm \"}}]}\n\n")
                        .getBytes(StandardCharsets.UTF_8);
                while (!Thread.currentThread().isInterrupted()) {
                    out.write(chunk);
                    out.flush();
                    sleep(50);
                }
            } catch (final IOException e) {
                // The client has closed the connection.
                closed.countDown();
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
