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
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.docref.DocRef;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserIdentity;
import stroom.task.api.TaskTerminatedException;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.ModelNotFoundException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonRawSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A chat's side calls ([ChatModelSideCalls]): made to the run's model as step and compaction summaries are
/// ([ModelStreamer#callUnseen]), outside the chat's conversation, their tokens added to the run's usage; none
/// without a model; each as the run's user, on whichever thread it is made.
class TestChatModelSideCalls {

    private static final String NO_USER = "Attempt to elevate permissions without a current user";

    // The user of the thread, as Stroom's security context holds it: per thread, so a worker thread has none.
    private final ThreadLocal<UserIdentity> current = new ThreadLocal<>();
    private final SecurityContext securityContext = threadLocalSecurityContext();
    private final AiService aiService = Mockito.mock(AiService.class);
    private final ModelStreamer modelStreamer = Mockito.mock(ModelStreamer.class);
    private final AiChatRunManager runManager = Mockito.mock(AiChatRunManager.class);
    private final AiConfig aiConfig = Mockito.mock(AiConfig.class);
    private final OpenAIModelStore modelStore = Mockito.mock(OpenAIModelStore.class);
    private final ChatModelSideCalls sideCalls = new ChatModelSideCalls(aiService, modelStreamer, () -> runManager,
            () -> securityContext, () -> aiConfig, () -> modelStore);
    private final ChatModel chatModel = Mockito.mock(ChatModel.class);

    @Test
    void aSideCallGoesToTheRunsModelUnseenAndItsTokensCountTowardsTheRun() {
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any())).thenReturn(ChatResponse.builder()
                .aiMessage(AiMessage.from("  [{\"item\": \"x\"}]  "))
                .tokenUsage(new TokenUsage(120, 30))
                .build());
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, null, () -> false));

        final ModelSideCalls.Answer answer = calls.ask(new ModelSideCalls.Question("Classify.", "the items", 500));

        assertThat(calls.available()).isTrue();
        assertThat(calls.via()).isEqualTo("the chat's model");
        assertThat(answer.text()).isEqualTo("[{\"item\": \"x\"}]");
        assertThat(answer.inputTokens()).isEqualTo(120);
        final ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        Mockito.verify(modelStreamer).callUnseen(Mockito.eq(chatModel), Mockito.isNull(), request.capture(),
                Mockito.eq(7), Mockito.any());
        assertThat(request.getValue().messages()).containsExactly(new SystemMessage("Classify."),
                new UserMessage("the items"));
        assertThat(request.getValue().maxOutputTokens()).isEqualTo(ModelSideCalls.LEAST_ANSWER_TOKENS);
        Mockito.verify(runManager).addUsage(7, 120, 30, 0);
    }

    @Test
    void everyQuestionLeavesRoomForTheModelsReasoning() {
        // A reasoning model's hidden reasoning counts against the answer's tokens, so a cap sized for the answer
        // alone cuts it off.
        assertThat(new ModelSideCalls.Question("s", "u", 400).maxTokens())
                .isEqualTo(ModelSideCalls.LEAST_ANSWER_TOKENS);
        assertThat(new ModelSideCalls.Question("s", "u", 9_000).maxTokens()).isEqualTo(9_000);
        assertThat(new ModelSideCalls.Question("s", "u", 0).maxTokens()).isZero();
    }

    @Test
    void aCutOffAnswerIsAskedOnceMoreWithTwiceTheRoomAndItsTokensCount() {
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any()))
                .thenReturn(cutOff("{\"a\": "))
                .thenReturn(ChatResponse.builder()
                        .aiMessage(AiMessage.from("{\"a\": 1}"))
                        .tokenUsage(new TokenUsage(100, 700))
                        .finishReason(FinishReason.STOP)
                        .build());
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, null, () -> false));

        final ModelSideCalls.Answer answer = calls.ask(new ModelSideCalls.Question("s", "u", 6_000));

        assertThat(answer.text()).isEqualTo("{\"a\": 1}");
        assertThat(requests(2)).extracting(ChatRequest::maxOutputTokens).containsExactly(6_000, 12_000);
        Mockito.verify(runManager).addUsage(7, 100, 6_000, 0);
        Mockito.verify(runManager).addUsage(7, 100, 700, 0);
    }

    @Test
    void anAnswerCutOffTwiceIsASideCallExceptionSayingSo() {
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any())).thenReturn(cutOff("{\"a\": "));
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, null, () -> false));

        assertThatThrownBy(() -> calls.ask(new ModelSideCalls.Question("s", "u", 6_000)))
                .isInstanceOf(ModelSideCalls.SideCallException.class)
                .hasMessage("the model's answer was cut off at 12000 tokens");
        requests(2);
    }

    @Test
    void anAnswerCutOffWithNoCapIsASideCallExceptionNotTakenAsWhole() {
        // With no cap there is no more room to ask for, and a cut-off answer would read as a whole one.
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any())).thenReturn(cutOff("{\"a\": [1, "));
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, null, () -> false));

        assertThatThrownBy(() -> calls.ask(new ModelSideCalls.Question("s", "u", 0)))
                .isInstanceOf(ModelSideCalls.SideCallException.class)
                .hasMessage("the model's answer was cut off");
        requests(1);
        Mockito.verify(runManager).addUsage(7, 100, 6_000, 0);
    }

    @Test
    void anEmptyOrFailedAnswerIsASideCallExceptionAndAStopEndsTheRun() {
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, null, () -> false));
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any())).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from(" ")).build());
        assertThatThrownBy(() -> calls.ask(new ModelSideCalls.Question("s", "u", 10)))
                .isInstanceOf(ModelSideCalls.SideCallException.class)
                .hasMessage("the model gave an empty answer");

        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any())).thenThrow(new IllegalStateException("rate limited"));
        assertThatThrownBy(() -> calls.ask(new ModelSideCalls.Question("s", "u", 10)))
                .isInstanceOf(ModelSideCalls.SideCallException.class)
                .hasMessage("rate limited");

        Mockito.reset(modelStreamer);
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any())).thenThrow(new TaskTerminatedException());
        assertThatThrownBy(() -> calls.ask(new ModelSideCalls.Question("s", "u", 10)))
                .isInstanceOf(TaskTerminatedException.class);
    }

    @Test
    void aRunWithNoModelHasNoSideCalls() {
        assertThat(sideCalls.forRun(7, new ToolRunContext(null, null, () -> false))).isSameAs(ModelSideCalls.NONE);
        assertThat(sideCalls.forRun(7, null)).isSameAs(ModelSideCalls.NONE);
        assertThat(ModelSideCalls.NONE.available()).isFalse();
        assertThatThrownBy(() -> ModelSideCalls.NONE.ask(new ModelSideCalls.Question("s", "u", 1)))
                .isInstanceOf(ModelSideCalls.SideCallException.class);
    }

    @Test
    void aSideCallOnAWorkerThreadIsMadeAsTheRunsUser() throws Exception {
        // Reading the model's API key elevates the user's permissions, which needs a user on the thread.
        Mockito.when(aiService.getStreamingChatModel(Mockito.any())).thenAnswer(invocation -> {
            if (current.get() == null) {
                throw new IllegalStateException(NO_USER);
            }
            return null;
        });
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any())).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("[]")).build());
        final UserIdentity user = Mockito.mock(UserIdentity.class);
        final OpenAIModelDoc modelDoc = OpenAIModelDoc.builder().uuid("model").name("Model").modelId("m").build();
        // The tool's own thread has the run's user.
        current.set(user);
        final ModelSideCalls calls;
        try {
            calls = sideCalls.forRun(7, new ToolRunContext(chatModel, modelDoc, () -> false));
        } finally {
            current.remove();
        }

        // As characterisation's batches are: in parallel, on threads with no user of their own.
        final ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            final CompletableFuture<String> first = CompletableFuture.supplyAsync(() ->
                    calls.ask(new ModelSideCalls.Question("s", "batch 1", 10)).text(), workers);
            final CompletableFuture<String> second = CompletableFuture.supplyAsync(() ->
                    calls.ask(new ModelSideCalls.Question("s", "batch 2", 10)).text(), workers);
            assertThat(first.get()).isEqualTo("[]");
            assertThat(second.get()).isEqualTo("[]");
        } finally {
            workers.shutdownNow();
        }
        Mockito.verify(securityContext, Mockito.times(2)).asUserResult(Mockito.eq(user),
                Mockito.<Supplier<Object>>any());
    }

    @Test
    void aSideCallWithNoUserIsMadeAsItIs() {
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any())).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("[]")).build());
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, null, () -> false));

        assertThat(calls.ask(new ModelSideCalls.Question("s", "u", 10)).text()).isEqualTo("[]");
        Mockito.verify(securityContext, Mockito.never()).asUserResult(Mockito.any(UserIdentity.class),
                Mockito.<Supplier<Object>>any());
    }

    @Test
    void theSideCallModelIsUsedWhenSetAndNamedByVia() {
        final OpenAIModelDoc side = model("side", null);
        sideCallsConfig(new DocRef(OpenAIModelDoc.TYPE, "side", "Model side"), null);
        Mockito.when(modelStore.readDocument(Mockito.any())).thenReturn(side);
        final StreamingChatModel sideStreaming = Mockito.mock(StreamingChatModel.class);
        Mockito.when(aiService.getStreamingChatModel(side)).thenReturn(sideStreaming);
        answers("{}");
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, model("chat", null),
                () -> false));

        calls.ask(new ModelSideCalls.Question("s", "u", 10));

        assertThat(calls.via()).isEqualTo("the side-call model (Model side)");
        Mockito.verify(modelStreamer).callUnseen(Mockito.isNull(), Mockito.same(sideStreaming), Mockito.any(),
                Mockito.eq(7), Mockito.any());
        // Read as the run's user, with Use enough, as a chat's model is.
        Mockito.verify(securityContext).useAsReadResult(Mockito.any());
    }

    @Test
    void withNoSideCallModelOrOneThatCantBeReadTheChatsModelIsUsed() {
        final OpenAIModelDoc chat = model("chat", null);
        final StreamingChatModel chatStreaming = Mockito.mock(StreamingChatModel.class);
        Mockito.when(aiService.getStreamingChatModel(chat)).thenReturn(chatStreaming);
        answers("{}");

        sideCallsConfig(null, null);
        final ModelSideCalls unset = sideCalls.forRun(7, new ToolRunContext(chatModel, chat, () -> false));
        unset.ask(new ModelSideCalls.Question("s", "u", 10));
        assertThat(unset.via()).isEqualTo("the chat's model (Model chat)");

        sideCallsConfig(new DocRef(OpenAIModelDoc.TYPE, "denied"), null);
        Mockito.when(modelStore.readDocument(Mockito.any())).thenThrow(new RuntimeException("no permission"));
        final ModelSideCalls unreadable = sideCalls.forRun(7, new ToolRunContext(chatModel, chat, () -> false));
        unreadable.ask(new ModelSideCalls.Question("s", "u", 10));
        assertThat(unreadable.via()).isEqualTo("the chat's model (Model chat)");

        Mockito.verify(modelStreamer, Mockito.times(2)).callUnseen(Mockito.same(chatModel),
                Mockito.same(chatStreaming), Mockito.any(), Mockito.eq(7), Mockito.any());
    }

    @Test
    void aReasoningEffortIsAskedOnlyWhereTheDocHasOneAndATemperatureOnlyWhereItHasNone() {
        answers("{}");
        sideCallsConfig(null, null);
        sideCalls.forRun(7, new ToolRunContext(chatModel, model("reasons", "high"), () -> false))
                .ask(new ModelSideCalls.Question("s", "u", 10));
        sideCalls.forRun(7, new ToolRunContext(chatModel, model("plain", null), () -> false))
                .ask(new ModelSideCalls.Question("s", "u", 10));
        sideCallsConfig(null, "");
        sideCalls.forRun(7, new ToolRunContext(chatModel, model("own", "medium"), () -> false))
                .ask(new ModelSideCalls.Question("s", "u", 10));

        final List<ChatRequest> requests = requests(3);
        assertThat(parameters(requests.get(0)).reasoningEffort()).isEqualTo("low");
        assertThat(parameters(requests.get(0)).temperature()).isNull();
        assertThat(parameters(requests.get(1)).reasoningEffort()).isNull();
        assertThat(parameters(requests.get(1)).temperature()).isEqualTo(0.0);
        // Empty: the doc's own effort, which the model was built with.
        assertThat(parameters(requests.get(2)).reasoningEffort()).isNull();
        assertThat(parameters(requests.get(2)).temperature()).isNull();
    }

    @Test
    void theAnswersSchemaIsAskedForAsItsResponseFormat() {
        answers("{}");
        sideCallsConfig(null, null);
        final String schema = "{\"type\": \"object\"}";
        sideCalls.forRun(7, new ToolRunContext(chatModel, model("m", null), () -> false))
                .ask(new ModelSideCalls.Question("s", "u", 10, schema));

        final ChatRequest request = requests(1).getFirst();
        assertThat(request.responseFormat().type()).isEqualTo(ResponseFormatType.JSON);
        assertThat(((JsonRawSchema) request.responseFormat().jsonSchema().rootElement()).schema()).isEqualTo(schema);
        assertThat(request.maxOutputTokens()).isEqualTo(ModelSideCalls.LEAST_ANSWER_TOKENS);
    }

    @Test
    void aRefusedTemperatureIsLeftOutAndTheSchemaKeptFromThenOnForThatModel() {
        // A model may refuse only the temperature; leaving the schema out with it would leave every side call to
        // that model unconstrained.
        sideCallsConfig(null, null);
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any()))
                .thenThrow(new RuntimeException(new InvalidRequestException("temperature is deprecated")))
                .thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("first")).build())
                .thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("second")).build());
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, model("no-temp", null),
                () -> false));

        assertThat(calls.ask(new ModelSideCalls.Question("s", "u", 10, "{}")).text()).isEqualTo("first");
        assertThat(calls.ask(new ModelSideCalls.Question("s", "u", 10, "{}")).text()).isEqualTo("second");

        final List<ChatRequest> requests = requests(3);
        assertThat(requests.get(0).temperature()).isEqualTo(0.0);
        for (final ChatRequest withoutTemperature : requests.subList(1, 3)) {
            assertThat(withoutTemperature.temperature()).isNull();
            assertThat(withoutTemperature.responseFormat()).isNotNull();
        }
    }

    @Test
    void aUsageLimitIsAskedOnceAndTheRunsOtherSideCallsFailAtOnce() {
        // An API usage limit is an invalid request too: asked again without the temperature, then plainly, then for
        // every review and vetting of the call, each was refused again until access is back.
        sideCallsConfig(null, null);
        final String limited = "You have reached your specified API usage limits. You will regain access on "
                               + "2027-01-01 at 00:00 UTC.";
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any()))
                .thenThrow(new RuntimeException(new InvalidRequestException(limited)));
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, model("limited", null),
                () -> false));

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> calls.ask(new ModelSideCalls.Question("s", "u", 10, "{}")))
                    .isInstanceOf(ModelSideCalls.SideCallException.class)
                    .hasMessageContaining("usage limits");
        }
        requests(1);
    }

    @Test
    void aRefusedSchemaIsAskedPlainlyAndPlainlyFromThenOnForThatModel() {
        sideCallsConfig(null, null);
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any()))
                .thenThrow(new RuntimeException(new InvalidRequestException("response_format is not supported")))
                .thenThrow(new RuntimeException(new InvalidRequestException("response_format is not supported")))
                .thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("first")).build())
                .thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("second")).build());
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, model("refuses", null),
                () -> false));

        assertThat(calls.ask(new ModelSideCalls.Question("s", "u", 10, "{}")).text()).isEqualTo("first");
        assertThat(calls.ask(new ModelSideCalls.Question("s", "u", 10, "{}")).text()).isEqualTo("second");

        final List<ChatRequest> requests = requests(4);
        assertThat(requests.get(0).responseFormat()).isNotNull();
        assertThat(requests.get(0).temperature()).isEqualTo(0.0);
        assertThat(requests.get(1).responseFormat()).isNotNull();
        assertThat(requests.get(1).temperature()).isNull();
        for (final ChatRequest plain : requests.subList(2, 4)) {
            assertThat(plain.responseFormat()).isNull();
            assertThat(plain.temperature()).isNull();
        }
    }

    @Test
    void aRefusalIsNotRememberedWhenThePlainRequestFailsTooOrForOtherFailures() {
        sideCallsConfig(null, null);
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any()))
                .thenThrow(new InvalidRequestException("context too long"))
                .thenThrow(new InvalidRequestException("context too long"))
                .thenThrow(new InvalidRequestException("context too long"))
                .thenThrow(new IllegalStateException("rate limited"))
                .thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("ok")).build());
        final ModelSideCalls calls = sideCalls.forRun(7, new ToolRunContext(chatModel, model("m", null),
                () -> false));

        assertThatThrownBy(() -> calls.ask(new ModelSideCalls.Question("s", "u", 10, "{}")))
                .isInstanceOf(ModelSideCalls.SideCallException.class)
                .hasMessage("context too long");
        assertThatThrownBy(() -> calls.ask(new ModelSideCalls.Question("s", "u", 10, "{}")))
                .isInstanceOf(ModelSideCalls.SideCallException.class)
                .hasMessage("rate limited");
        assertThat(calls.ask(new ModelSideCalls.Question("s", "u", 10, "{}")).text()).isEqualTo("ok");

        final List<ChatRequest> requests = requests(5);
        assertThat(requests.get(4).responseFormat()).isNotNull();
        assertThat(requests.get(4).temperature()).isEqualTo(0.0);
    }

    @Test
    void anUnavailableSideCallModelIsPassedOverForTheChatsModelAWhileAndViaSaysWhy() {
        // A model on vLLM isn't always loaded, a paid endpoint isn't always running.
        final AtomicLong now = new AtomicLong(1_000_000L);
        final ChatModelSideCalls clocked = new ChatModelSideCalls(aiService, modelStreamer, () -> runManager,
                () -> securityContext, () -> aiConfig, () -> modelStore, now::get, Duration.ofSeconds(60));
        final StreamingChatModel sideStreaming = sideModel();
        Mockito.when(modelStreamer.callUnseen(Mockito.isNull(), Mockito.same(sideStreaming), Mockito.any(),
                Mockito.anyInt(), Mockito.any())).thenThrow(new ModelNotFoundException("model not loaded"));
        Mockito.when(modelStreamer.callUnseen(Mockito.same(chatModel), Mockito.isNull(), Mockito.any(),
                Mockito.anyInt(), Mockito.any())).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("{}"))
                .build());

        final ModelSideCalls calls = clocked.forRun(7, run());
        assertThat(calls.ask(new ModelSideCalls.Question("s", "u", 10)).text()).isEqualTo("{}");
        assertThat(calls.via()).startsWith("the chat's model (Model chat), as the side-call model (Model side) is "
                                           + "unavailable: ");

        // Passed over by the next run too, without being asked again, until DOWN_FOR has passed.
        final ModelSideCalls next = clocked.forRun(8, run());
        next.ask(new ModelSideCalls.Question("s", "u", 10));
        assertThat(next.via()).contains("is unavailable");
        Mockito.verify(modelStreamer, Mockito.times(1)).callUnseen(Mockito.isNull(), Mockito.same(sideStreaming),
                Mockito.any(), Mockito.anyInt(), Mockito.any());
        now.addAndGet(ChatModelSideCalls.DOWN_FOR.toMillis());
        assertThat(clocked.forRun(9, run()).via()).isEqualTo("the side-call model (Model side)");
    }

    @Test
    void aSideCallModelGivingNoFirstAnswerInTimeIsPassedOver() {
        // A paused paid endpoint may take minutes to start.
        final ChatModelSideCalls quick = new ChatModelSideCalls(aiService, modelStreamer, () -> runManager,
                () -> securityContext, () -> aiConfig, () -> modelStore, System::currentTimeMillis,
                Duration.ofMillis(200));
        final StreamingChatModel sideStreaming = sideModel();
        Mockito.when(modelStreamer.callUnseen(Mockito.isNull(), Mockito.same(sideStreaming), Mockito.any(),
                Mockito.anyInt(), Mockito.any())).thenAnswer(invocation -> {
                    Thread.sleep(5_000);
                    return ChatResponse.builder().aiMessage(AiMessage.from("late")).build();
                });
        Mockito.when(modelStreamer.callUnseen(Mockito.same(chatModel), Mockito.isNull(), Mockito.any(),
                Mockito.anyInt(), Mockito.any())).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("{}"))
                .build());
        current.set(Mockito.mock(UserIdentity.class));
        final ModelSideCalls calls;
        try {
            calls = quick.forRun(7, run());
        } finally {
            current.remove();
        }

        assertThat(calls.ask(new ModelSideCalls.Question("s", "u", 10)).text()).isEqualTo("{}");
        assertThat(calls.via()).endsWith("is unavailable: no answer within 0 seconds");
        // The call given up on is told to stop, rather than running on to its own timeout.
        final ArgumentCaptor<BooleanSupplier> stop = ArgumentCaptor.forClass(BooleanSupplier.class);
        Mockito.verify(modelStreamer).callUnseen(Mockito.isNull(), Mockito.same(sideStreaming), Mockito.any(),
                Mockito.anyInt(), stop.capture());
        assertThat(stop.getValue().getAsBoolean()).isTrue();
    }

    @Test
    void aSideCallModelGivingNoFirstAnswerInTimeIsPassedOverWithNoUserToo() {
        // Waiting on the first answer needs no user: the call is made as it would be on this thread.
        final ChatModelSideCalls quick = new ChatModelSideCalls(aiService, modelStreamer, () -> runManager,
                () -> securityContext, () -> aiConfig, () -> modelStore, System::currentTimeMillis,
                Duration.ofMillis(200));
        final StreamingChatModel sideStreaming = sideModel();
        Mockito.when(modelStreamer.callUnseen(Mockito.isNull(), Mockito.same(sideStreaming), Mockito.any(),
                Mockito.anyInt(), Mockito.any())).thenAnswer(invocation -> {
                    Thread.sleep(3_000);
                    return ChatResponse.builder().aiMessage(AiMessage.from("late")).build();
                });
        Mockito.when(modelStreamer.callUnseen(Mockito.same(chatModel), Mockito.isNull(), Mockito.any(),
                Mockito.anyInt(), Mockito.any())).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from("{}"))
                .build());
        final ModelSideCalls calls = quick.forRun(7, run());

        assertThat(calls.ask(new ModelSideCalls.Question("s", "u", 10)).text()).isEqualTo("{}");
        assertThat(calls.via()).endsWith("is unavailable: no answer within 0 seconds");
        Mockito.verify(securityContext, Mockito.never()).asUserResult(Mockito.any(UserIdentity.class),
                Mockito.<Supplier<Object>>any());
    }

    @Test
    void aFailureOfTheQuestionItselfIsNoReasonToPassTheSideCallModelOver() {
        final StreamingChatModel sideStreaming = sideModel();
        Mockito.when(modelStreamer.callUnseen(Mockito.isNull(), Mockito.same(sideStreaming), Mockito.any(),
                Mockito.anyInt(), Mockito.any())).thenThrow(new IllegalStateException("unreadable"));
        final ModelSideCalls calls = sideCalls.forRun(7, run());

        assertThatThrownBy(() -> calls.ask(new ModelSideCalls.Question("s", "u", 10)))
                .isInstanceOf(ModelSideCalls.SideCallException.class);
        assertThat(calls.via()).isEqualTo("the side-call model (Model side)");
        assertThat(ChatModelSideCalls.unavailable(new RuntimeException(new java.net.ConnectException("refused"))))
                .isTrue();
        assertThat(ChatModelSideCalls.unavailable(new HttpException(503, "paused"))).isTrue();
        assertThat(ChatModelSideCalls.unavailable(new HttpException(400, "bad"))).isFalse();
    }

    // The side-call model set, readable, and streaming.
    private StreamingChatModel sideModel() {
        final OpenAIModelDoc side = model("side", null);
        sideCallsConfig(new DocRef(OpenAIModelDoc.TYPE, "side", "Model side"), null);
        Mockito.when(modelStore.readDocument(Mockito.any())).thenReturn(side);
        final StreamingChatModel sideStreaming = Mockito.mock(StreamingChatModel.class);
        Mockito.when(aiService.getStreamingChatModel(side)).thenReturn(sideStreaming);
        return sideStreaming;
    }

    private ToolRunContext run() {
        return new ToolRunContext(chatModel, model("chat", null), () -> false);
    }

    // A security context holding the user per thread, as Stroom's does: asUserResult sets it for the work.
    private SecurityContext threadLocalSecurityContext() {
        final SecurityContext context = Mockito.mock(SecurityContext.class);
        Mockito.when(context.getUserIdentity()).thenAnswer(invocation -> current.get());
        Mockito.when(context.asUserResult(Mockito.any(UserIdentity.class), Mockito.any())).thenAnswer(invocation -> {
            final UserIdentity before = current.get();
            current.set(invocation.getArgument(0));
            try {
                return ((Supplier<?>) invocation.getArgument(1)).get();
            } finally {
                current.set(before);
            }
        });
        Mockito.when(context.useAsReadResult(Mockito.any())).thenAnswer(invocation ->
                ((Supplier<?>) invocation.getArgument(0)).get());
        return context;
    }

    private void sideCallsConfig(final DocRef modelRef, final String reasoningEffort) {
        Mockito.when(aiConfig.getSideCalls()).thenReturn(new AiSideCallsConfig(modelRef, reasoningEffort));
    }

    private static ChatResponse cutOff(final String text) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.from(text))
                .tokenUsage(new TokenUsage(100, 6_000))
                .finishReason(FinishReason.LENGTH)
                .build();
    }

    private void answers(final String text) {
        Mockito.when(modelStreamer.callUnseen(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt(),
                Mockito.any())).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from(text)).build());
    }

    // The requests the model was sent, in order.
    private List<ChatRequest> requests(final int times) {
        final ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        Mockito.verify(modelStreamer, Mockito.times(times)).callUnseen(Mockito.any(), Mockito.any(),
                request.capture(), Mockito.anyInt(), Mockito.any());
        return request.getAllValues();
    }

    private static OpenAiChatRequestParameters parameters(final ChatRequest request) {
        return (OpenAiChatRequestParameters) request.parameters();
    }

    private static OpenAIModelDoc model(final String uuid, final String reasoningEffort) {
        return OpenAIModelDoc.builder().uuid(uuid).name("Model " + uuid).modelId("m-" + uuid)
                .reasoningEffort(reasoningEffort).build();
    }
}
