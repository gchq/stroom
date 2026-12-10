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
import stroom.ai.shared.AiMessageType;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;
import jakarta.inject.Inject;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/// Calls a model that streams its answer, writing the answer and reasoning so far into
/// [AiMessageType#STREAMING_ANSWER] and [AiMessageType#STREAMING_THINKING] messages as they arrive, so the user
/// can watch them being written. The messages are removed when the call ends, as the caller stores the finished
/// answer and reasoning.
///
/// The messages are written from the calling thread, at most every [#FLUSH_INTERVAL], rather than for every
/// chunk the model sends. Each write is of the whole text, so the reasoning, which can run to hundreds of
/// thousands of characters, is written less often as it grows (see [#thinkingInterval(int)]).
class ModelStreamer {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ModelStreamer.class);

    static final Duration FLUSH_INTERVAL = Duration.ofMillis(300);
    private static final Duration MAX_WAIT = Duration.ofMinutes(30);
    /// The reasoning is written one [#FLUSH_INTERVAL] later for each this many characters it has.
    static final int THINKING_CHARS_PER_INTERVAL = 4_000;
    /// The longest the reasoning goes unwritten while more of it arrives.
    static final Duration MAX_THINKING_INTERVAL = Duration.ofSeconds(10);

    private final AiService aiService;

    @Inject
    ModelStreamer(final AiService aiService) {
        this.aiService = aiService;
    }

    /// Calls the model, streaming its answer and reasoning into the chat as they arrive.
    ///
    /// @param model         The model.
    /// @param request       The request.
    /// @param chatId        The chat to stream into.
    /// @param keepReasoning True if the model's reasoning is kept, so streamed into the chat as it arrives.
    /// @param cancelled     Says if the user has stopped the run.
    /// @return The model's response, with how long it spent thinking.
    /// @throws TaskTerminatedException If the run was stopped.
    StreamedResponse chat(final StreamingChatModel model,
                          final ChatRequest request,
                          final int chatId,
                          final boolean keepReasoning,
                          final BooleanSupplier cancelled) {
        final Collector collector = new Collector();
        stream(model, request, chatId, collector);
        final StreamedRow answerRow = new StreamedRow(chatId, AiMessageType.STREAMING_ANSWER);
        final StreamedRow thinkingRow = new StreamedRow(chatId, AiMessageType.STREAMING_THINKING);
        try {
            final ChatResponse response = await(collector.future, chatId, cancelled, collector::cancel, () -> {
                if (keepReasoning) {
                    // Once the answer has started the reasoning is complete, so it is written in full at once.
                    final int thinkingLength = collector.thinkingLength();
                    final Duration interval = collector.isThinkingDone()
                            ? Duration.ZERO
                            : thinkingInterval(thinkingLength);
                    if (thinkingRow.isDue(thinkingLength, interval)) {
                        thinkingRow.write(collector.thinking());
                    }
                }
                answerRow.write(collector.answer());
            });
            return new StreamedResponse(response, collector.thinkingMs(System.currentTimeMillis()));
        } finally {
            thinkingRow.delete();
            answerRow.delete();
        }
    }

    /// Calls the model for something the chat doesn't show as it is written (e.g. a summary of earlier steps), so
    /// that a stop is seen while the model is answering rather than only once it has answered. Either way the
    /// model's HTTP request is aborted, so the call ends at once.
    ///
    /// @param chatModel      The model, used if it can't stream.
    /// @param streamingModel The model as one that streams, or null.
    /// @param request        The request.
    /// @param chatId         The chat the call is for.
    /// @param cancelled      Says if the user has stopped the run.
    /// @return The model's response.
    /// @throws TaskTerminatedException If the run was stopped.
    ChatResponse callUnseen(final ChatModel chatModel,
                            final StreamingChatModel streamingModel,
                            final ChatRequest request,
                            final int chatId,
                            final BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new TaskTerminatedException();
        }
        if (streamingModel != null) {
            final Collector collector = new Collector();
            stream(streamingModel, request, chatId, collector);
            return await(collector.future, chatId, cancelled, collector::cancel, () -> {
            });
        }
        // A blocking call is made on its own thread, so it can be given up on, and its request aborted.
        final CompletableFuture<ChatResponse> future = new CompletableFuture<>();
        final ModelCallCancellation cancellation = new ModelCallCancellation();
        Thread.ofVirtual()
                .name("ai-model-call-" + chatId)
                .start(() -> cancellation.runWithin(() -> {
                    try {
                        future.complete(chatModel.chat(request));
                    } catch (final RuntimeException e) {
                        future.completeExceptionally(e);
                    }
                }));
        return await(future, chatId, cancelled, () -> {
            cancellation.cancel();
            future.cancel(false);
        }, () -> {
        });
    }

    /// How long the reasoning goes unwritten while more of it arrives: [#FLUSH_INTERVAL], and one more for each
    /// [#THINKING_CHARS_PER_INTERVAL] characters it has, up to [#MAX_THINKING_INTERVAL]. As each write is of the
    /// whole text, the bytes written each second then stay about the same as it grows, rather than growing with
    /// it.
    ///
    /// @param length How many characters of reasoning have arrived.
    /// @return How long to leave between writes of it.
    static Duration thinkingInterval(final int length) {
        final long intervalMs = FLUSH_INTERVAL.toMillis() * (1 + (long) length / THINKING_CHARS_PER_INTERVAL);
        return Duration.ofMillis(Math.min(intervalMs, MAX_THINKING_INTERVAL.toMillis()));
    }

    // Some models stream on the calling thread, so the call is made on its own thread to leave the caller free to
    // look at what has arrived. The call runs within the collector's cancellation, so its request can be aborted.
    private static void stream(final StreamingChatModel model,
                               final ChatRequest request,
                               final int chatId,
                               final Collector collector) {
        Thread.ofVirtual()
                .name("ai-model-stream-" + chatId)
                .start(() -> collector.cancellation.runWithin(() -> {
                    try {
                        model.chat(request, collector);
                    } catch (final RuntimeException e) {
                        collector.onError(e);
                    }
                }));
    }

    /// Waits for the model's response, looking every [#FLUSH_INTERVAL] to see if the run has been stopped.
    ///
    /// @param future       Completed with the response.
    /// @param chatId       The chat the call is for.
    /// @param cancelled    Says if the user has stopped the run.
    /// @param cancel       Gives up on the call.
    /// @param eachInterval Run each time the response hasn't come yet, e.g. to show what has arrived.
    private static ChatResponse await(final CompletableFuture<ChatResponse> future,
                                      final int chatId,
                                      final BooleanSupplier cancelled,
                                      final Runnable cancel,
                                      final Runnable eachInterval) {
        final long startMs = System.currentTimeMillis();
        try {
            while (true) {
                try {
                    return future.get(FLUSH_INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
                } catch (final TimeoutException e) {
                    if (cancelled.getAsBoolean()) {
                        LOGGER.info("Stopping the model call for chatId={} as the run has been stopped", chatId);
                        cancel.run();
                        throw new TaskTerminatedException();
                    }
                    if (System.currentTimeMillis() - startMs > MAX_WAIT.toMillis()) {
                        LOGGER.warn("Stopping the model call for chatId={} as it has not finished within {}",
                                chatId, MAX_WAIT);
                        cancel.run();
                        throw new RuntimeException("The model did not finish answering within "
                                                   + MAX_WAIT.toMinutes() + " minutes");
                    }
                    eachInterval.run();
                }
            }
        } catch (final ExecutionException e) {
            if (e.getCause() instanceof final RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new RuntimeException(e.getCause());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.info("Stopping the model call for chatId={} as its thread has been interrupted", chatId);
            cancel.run();
            throw new TaskTerminatedException();
        }
    }


    // --------------------------------------------------------------------------------


    /// The model's response, and how long it spent thinking (0 if it didn't, or that is not known).
    record StreamedResponse(ChatResponse response, long thinkingMs) {

    }


    // --------------------------------------------------------------------------------


    /// A message holding what has been streamed so far, written only when it changes. What is streamed is only
    /// ever added to, so it has changed when it is longer.
    private final class StreamedRow {

        private final int chatId;
        private final AiMessageType type;
        private Integer messageId;
        private int writtenLength;
        private long writtenMs;

        private StreamedRow(final int chatId, final AiMessageType type) {
            this.chatId = chatId;
            this.type = type;
        }

        // Whether text of this length is to be written, at least the interval having passed since the last write.
        private boolean isDue(final int length, final Duration interval) {
            return length > writtenLength
                   && System.currentTimeMillis() - writtenMs >= interval.toMillis();
        }

        private void write(final String text) {
            if (text.length() <= writtenLength) {
                return;
            }
            try {
                if (messageId == null) {
                    messageId = aiService.storeMessage(chatId, type, text).getId();
                } else {
                    aiService.updateMessageText(messageId, text);
                }
                writtenLength = text.length();
                writtenMs = System.currentTimeMillis();
            } catch (final RuntimeException e) {
                // Streaming is only to show progress, so the answer carries on without it.
                LOGGER.debug(() -> "Unable to write the " + type + " message for chatId=" + chatId, e);
            }
        }

        private void delete() {
            if (messageId != null) {
                try {
                    aiService.deleteMessage(messageId);
                } catch (final RuntimeException e) {
                    LOGGER.debug(() -> "Unable to delete the " + type + " message for chatId=" + chatId, e);
                }
            }
        }
    }


    // --------------------------------------------------------------------------------


    /// Collects what the model sends, on whichever thread it sends it.
    private static final class Collector implements StreamingChatResponseHandler {

        private final CompletableFuture<ChatResponse> future = new CompletableFuture<>();
        private final ModelCallCancellation cancellation = new ModelCallCancellation();
        private final StringBuilder answer = new StringBuilder();
        private final StringBuilder thinking = new StringBuilder();
        private long thinkingStartMs;
        private long thinkingEndMs;
        private volatile StreamingHandle handle;

        @Override
        public void onPartialResponse(final PartialResponse partialResponse, final PartialResponseContext context) {
            handle = context.streamingHandle();
            onPartialResponse(partialResponse.text());
        }

        @Override
        public synchronized void onPartialResponse(final String partialResponse) {
            if (thinkingStartMs > 0 && thinkingEndMs == 0) {
                thinkingEndMs = System.currentTimeMillis();
            }
            if (partialResponse != null) {
                answer.append(partialResponse);
            }
        }

        @Override
        public void onPartialThinking(final PartialThinking partialThinking, final PartialThinkingContext context) {
            handle = context.streamingHandle();
            onPartialThinking(partialThinking);
        }

        @Override
        public synchronized void onPartialThinking(final PartialThinking partialThinking) {
            if (thinkingStartMs == 0) {
                thinkingStartMs = System.currentTimeMillis();
            }
            if (partialThinking != null && partialThinking.text() != null) {
                thinking.append(partialThinking.text());
            }
        }

        @Override
        public void onCompleteResponse(final ChatResponse completeResponse) {
            future.complete(completeResponse);
        }

        @Override
        public void onError(final Throwable error) {
            future.completeExceptionally(error);
        }

        private synchronized String answer() {
            return answer.toString();
        }

        private synchronized String thinking() {
            return thinking.toString();
        }

        private synchronized int thinkingLength() {
            return thinking.length();
        }

        private synchronized boolean isThinkingDone() {
            return thinkingEndMs > 0;
        }

        private synchronized long thinkingMs(final long nowMs) {
            if (thinkingStartMs == 0) {
                return 0;
            }
            return (thinkingEndMs > 0
                    ? thinkingEndMs
                    : nowMs) - thinkingStartMs;
        }

        // Aborts the model's request, whether or not anything has arrived yet. Cancelling the stream's handle
        // instead closes the stream, which reads the rest of it first, so is only done for a model that doesn't
        // make its requests through ApacheHttpClient (e.g. the stub).
        private void cancel() {
            if (cancellation.cancel()) {
                return;
            }
            final StreamingHandle streamingHandle = handle;
            if (streamingHandle != null && !streamingHandle.isCancelled()) {
                try {
                    streamingHandle.cancel();
                } catch (final RuntimeException e) {
                    LOGGER.debug("Unable to cancel the model's stream", e);
                }
            }
        }
    }
}
