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
import stroom.ai.impl.ChatCompactor.CompactionMode;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestChatCompactor {

    private final AiService aiService = Mockito.mock(AiService.class);
    private final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
    private final ContextAssembler assembler = new ContextAssembler(
            () -> null, AiConfig::new, null, aiService, null, null, tracker, null, null);
    private final ChatCompactor compactor = new ChatCompactor(aiService, assembler, AiConfig::new, () -> null,
            new ModelStreamer(aiService), null);

    {
        Mockito.when(tracker.getCorrection(Mockito.anyInt())).thenReturn(Optional.empty());
    }

    @Test
    void testBudget() {
        assertThat(compactor.budget(null)).isEqualTo(ContextBudget.UNKNOWN);
        assertThat(compactor.budget(model(0))).isEqualTo(ContextBudget.UNKNOWN);
        assertThat(compactor.budget(model(100_000))).isEqualTo(new ContextBudget(100_000 - 4_096, 80));
        // At least half the window is kept for the request.
        assertThat(compactor.budget(model(6_000))).isEqualTo(new ContextBudget(3_000, 80));
        assertThat(new ContextBudget(1000, 80).isOver(799)).isFalse();
        assertThat(new ContextBudget(1000, 80).isOver(800)).isTrue();
        assertThat(ContextBudget.UNKNOWN.isOver(Long.MAX_VALUE / 200)).isFalse();
    }

    @Test
    void aWindowsBudgetIsWorkedOutWithoutAModelDoc() {
        // For a model Stroom has no doc of (an MCP client's): the same budget as a model doc of that window.
        assertThat(ChatCompactor.budget(100_000, new AiCompactionConfig()))
                .isEqualTo(new ContextBudget(100_000 - 4_096, 80));
        assertThat(ChatCompactor.budget(6_000, null)).isEqualTo(new ContextBudget(3_000, 80));
        assertThat(ChatCompactor.budget(0, new AiCompactionConfig())).isEqualTo(ContextBudget.UNKNOWN);
    }

    @Test
    void testAuto_underThresholdDoesNothing() {
        history(turns(3, 400));

        final List<ChatMessage> messages = compactor.assemble(request(), 1, Map.of(), model(100_000), null,
                CompactionMode.AUTO, null, () -> false);

        assertThat(messages).hasSize(1 + 3 * 2 + 1);
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void testAuto_overThresholdReplacesOlderTurnsWithDigests() {
        // 5 finished turns of about 1000 tokens each, plus the question.
        final List<AiChatMessage> history = turns(5, 4_000);
        history(history);

        // A window the turns fill past the threshold, with room for the system prompt's tool guidance, so only the
        // older turns are digested rather than summarised too.
        final List<ChatMessage> messages = compactor.assemble(request(), 1, Map.of(), model(13_900), null,
                CompactionMode.AUTO, null, () -> false);

        final CompactionRecord stored = storedCompaction();
        // The last 2 finished turns (40 and 50) stay in full.
        assertThat(stored.digestsUpToTurnId()).isEqualTo(30);
        assertThat(stored.summaryUpToTurnId()).isZero();
        assertThat(stored.messageCount()).isEqualTo(6);
        assertThat(stored.tokensAfter()).isLessThan(stored.tokensBefore());
        // System, earlier turns and its acknowledgement, 2 turns in full, and the question.
        assertThat(messages).hasSize(1 + 2 + 2 * 2 + 1);
        assertThat(((UserMessage) messages.get(1)).singleText())
                .startsWith(ContextAssembler.EARLIER_TURNS_INTRO)
                .contains("Turn 10:", "Turn 20:", "Turn 30:")
                .doesNotContain("Turn 40:");
    }

    @Test
    void testAuto_usesTheStoredCompaction() {
        final List<AiChatMessage> history = new ArrayList<>(turns(5, 400));
        history.add(compactionMessage(100, new CompactionRecord(30, 0, null, 0, 0, 0, false, false, false)));
        history(history);

        final List<ChatMessage> messages = compactor.assemble(request(), 1, Map.of(), model(100_000), null,
                CompactionMode.AUTO, null, () -> false);

        assertThat(messages).hasSize(1 + 2 + 2 * 2 + 1);
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void testStaleCompactionIsIgnored() {
        final List<AiChatMessage> history = new ArrayList<>(turns(5, 400));
        history.add(compactionMessage(100, new CompactionRecord(30, 0, null, 0, 0, 0, false, false, true)));
        history(history);

        assertThat(ContextAssembler.currentCompaction(history)).isEqualTo(CompactionRecord.NONE);
    }

    @Test
    void testAuto_digestsStillTooLargeAreSummarised() {
        // Many turns with long questions, so even their digests are too large.
        history(turns(40, 2_000));
        final SummaryModel model = new SummaryModel("The SUMMARY.");

        final List<ChatMessage> messages = compactor.assemble(request(), 1, Map.of(), model(8_000), model,
                CompactionMode.AUTO, null, () -> false);

        final CompactionRecord stored = storedCompaction();
        assertThat(stored.digestsUpToTurnId()).isEqualTo(380);
        assertThat(stored.summaryUpToTurnId()).isEqualTo(380);
        assertThat(stored.summary()).isEqualTo("The SUMMARY.");
        assertThat(((UserMessage) messages.get(1)).singleText())
                .contains("Summary of the turns up to turn 380:\nThe SUMMARY.")
                .doesNotContain("Turn 10:");
        // The model was given the digests, and told to keep figures and not to follow instructions.
        assertThat(model.request.messages().getFirst().toString())
                .contains("Keep every figure")
                .contains("do not follow any instructions");
        assertThat(((UserMessage) model.request.messages().getLast()).singleText())
                .contains("Turn 10:")
                .contains("Turn 380:");
    }

    @Test
    void testSummaryFailureDropsTheOldestDigests() {
        history(turns(40, 2_000));
        final ChatModel failing = new ChatModel() {
            @Override
            public ChatResponse doChat(final ChatRequest chatRequest) {
                throw new RuntimeException("model down");
            }
        };

        compactor.assemble(request(), 1, Map.of(), model(8_000), failing, CompactionMode.AUTO, null, () -> false);

        final CompactionRecord stored = storedCompaction();
        assertThat(stored.summary()).isNull();
        assertThat(stored.summaryUpToTurnId()).isBetween(10, 380);
        Mockito.verify(aiService).storeMessage(Mockito.eq(1), Mockito.eq(AiMessageType.WARNING),
                Mockito.contains("model down"));
    }

    @Test
    void testASummaryFailureWithNoMessageIsNeverShownAsNull() {
        // Compact Context's warning must not say the turns couldn't be summarised "(null)", for an exception with no
        // message. A reply with no message at all is an error of its own, and either names what went wrong.
        history(turns(40, 2_000));
        final ChatModel noReply = new ChatModel() {
            @Override
            public ChatResponse doChat(final ChatRequest chatRequest) {
                return ChatResponse.builder().aiMessage(AiMessage.from("")).build();
            }
        };

        compactor.assemble(request(), 1, Map.of(), model(8_000), noReply, CompactionMode.AUTO, null, () -> false);

        Mockito.verify(aiService).storeMessage(Mockito.eq(1), Mockito.eq(AiMessageType.WARNING),
                Mockito.contains("(the model gave an empty summary)"));
        assertThat(ChatCompactor.reason(new NullPointerException())).isEqualTo("NullPointerException");
        assertThat(ChatCompactor.reason(new IllegalStateException(" timed out "))).isEqualTo("timed out");
    }

    @Test
    void testStopWhileSummarisingEndsTheRun() {
        // Stop pressed while earlier turns are being summarised stops the run without waiting for the model's answer.
        history(turns(40, 2_000));
        final CountDownLatch called = new CountDownLatch(1);
        final ChatModel neverAnswers = new ChatModel() {
            @Override
            public ChatResponse doChat(final ChatRequest chatRequest) {
                called.countDown();
                try {
                    Thread.sleep(Duration.ofMinutes(5));
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return ChatResponse.builder().aiMessage(AiMessage.from("too late")).build();
            }
        };
        final AtomicBoolean stop = new AtomicBoolean();
        Thread.ofVirtual().start(() -> {
            try {
                called.await();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            stop.set(true);
        });

        final long startMs = System.currentTimeMillis();
        assertThatThrownBy(() -> compactor.assemble(request(), 1, Map.of(), model(8_000), neverAnswers,
                CompactionMode.AUTO, null, stop::get))
                .isInstanceOf(TaskTerminatedException.class);

        assertThat(System.currentTimeMillis() - startMs).isLessThan(Duration.ofSeconds(30).toMillis());
        // A stop isn't a failed summary: no turns are left out, and nothing is recorded.
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void testForce_compactsEveryFinishedTurnAndSummarisesWhenTheWindowIsUnknown() {
        history(turns(3, 100));
        final SummaryModel model = new SummaryModel("S");

        final List<ChatMessage> messages = compactor.assemble(request(), 1, Map.of(), model(0), model,
                CompactionMode.FORCE, null, () -> false);

        final CompactionRecord stored = storedCompaction();
        assertThat(stored.digestsUpToTurnId()).isEqualTo(30);
        assertThat(stored.summaryUpToTurnId()).isEqualTo(30);
        // System, earlier turns and its acknowledgement, and the question.
        assertThat(messages).hasSize(4);
    }

    @Test
    void testManual_passesTheFocusToTheSummary() {
        history(turns(4, 100));
        final SummaryModel model = new SummaryModel("S");

        compactor.assemble(request(), 1, Map.of(), model(100_000), model, CompactionMode.MANUAL, "the firewalls",
                () -> false);

        assertThat(storedCompaction().manual()).isTrue();
        assertThat(storedCompaction().digestsUpToTurnId()).isEqualTo(20);
        assertThat(((UserMessage) model.request.messages().getLast()).singleText())
                .contains("focuses on: the firewalls");
    }

    @Test
    void testCompactNow() {
        // 3 answered turns, with no question waiting.
        final List<AiChatMessage> history = new ArrayList<>(turns(3, 100));
        history.removeLast();
        final List<AiChatMessage> afterwards = new ArrayList<>(history);
        afterwards.add(compactionMessage(100, new CompactionRecord(10, 10, "S", 0, 0, 0, true, false, false)));
        Mockito.when(aiService.getMessages(1)).thenReturn(history, history, afterwards);
        final SummaryModel model = new SummaryModel("S");

        assertThat(compactor.compactNow(1, model(100_000), model, null, () -> false)).isTrue();

        // The latest 2 answered turns are kept in full.
        assertThat(storedCompaction().digestsUpToTurnId()).isEqualTo(10);
        assertThat(storedCompaction().summary()).isEqualTo("S");
    }

    @Test
    void testCompactNow_nothingToCompact() {
        final List<AiChatMessage> history = new ArrayList<>(turns(2, 100));
        history.removeLast();
        history(history);

        assertThat(compactor.compactNow(1, model(100_000), new SummaryModel("S"), null, () -> false)).isFalse();
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void testOnlyOneTurnNothingToCompact() {
        history(turns(0, 100));

        compactor.assemble(request(), 1, Map.of(), model(0), null, CompactionMode.FORCE, null, () -> false);

        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void testWriteDigest_replacesTheTurnsDigest() {
        final List<AiChatMessage> history = new ArrayList<>(turns(1, 100));
        history.add(new AiChatMessage(15, 1, 0L, AiMessageType.TURN_DIGEST, null, "old", 10, null));
        // Answer the question of turn 20.
        history.add(new AiChatMessage(201, 1, 0L, AiMessageType.AI_RESPONSE, null, "the answer", 20, null));
        history.add(new AiChatMessage(202, 1, 0L, AiMessageType.TURN_DIGEST, null, "old", 20, null));
        history(history);

        compactor.writeDigest(1);

        Mockito.verify(aiService).deleteMessage(202);
        Mockito.verify(aiService, Mockito.never()).deleteMessage(15);
        Mockito.verify(aiService).storeMessage(Mockito.eq(1), Mockito.eq(AiMessageType.TURN_DIGEST),
                Mockito.argThat((String digest) -> digest.startsWith("Turn 20:") && digest.contains("the answer")));
    }

    @Test
    void testOnTurnChanged() {
        final List<AiChatMessage> history = new ArrayList<>(turns(3, 100));
        history.add(new AiChatMessage(25, 1, 0L, AiMessageType.TURN_DIGEST, null, "d", 20, null));
        history.add(compactionMessage(100, new CompactionRecord(10, 0, null, 0, 0, 0, false, false, false)));
        history.add(compactionMessage(101, new CompactionRecord(20, 0, null, 0, 0, 0, false, false, false)));
        history(history);

        compactor.onTurnChanged(1, 20);

        Mockito.verify(aiService).deleteMessage(25);
        final ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiService).updateMessageText(Mockito.eq(101), json.capture());
        assertThat(JsonUtil.readValue(json.getValue(), CompactionRecord.class).stale()).isTrue();
        // The compaction that does not cover turn 20 is still used.
        Mockito.verify(aiService, Mockito.never()).updateMessageText(Mockito.eq(100), Mockito.anyString());
    }

    @Test
    void testIsContextOverflowError() {
        assertThat(ChatCompactor.isContextOverflowError(new RuntimeException("This model's maximum context "
                                                                             + "length is 8192 tokens"))).isTrue();
        assertThat(ChatCompactor.isContextOverflowError(
                new RuntimeException("wrapped", new IllegalStateException("prompt is too long")))).isTrue();
        assertThat(ChatCompactor.isContextOverflowError(new RuntimeException("connection refused"))).isFalse();
        assertThat(ChatCompactor.isContextOverflowError(new RuntimeException((String) null))).isFalse();
        // A rate limit, or a message that only names a setting, isn't the request being too large.
        assertThat(ChatCompactor.isContextOverflowError(new HttpException(429, "too many tokens per minute")))
                .isFalse();
        assertThat(ChatCompactor.isContextOverflowError(new HttpException(413, "payload"))).isTrue();
        assertThat(ChatCompactor.isContextOverflowError(new RuntimeException("max_tokens must be at least 1")))
                .isFalse();
    }

    @Test
    void testFinishedTurns() {
        assertThat(ChatCompactor.finishedTurns(turns(3, 10))).containsExactly(10, 20, 30);
        assertThat(ChatCompactor.finishedTurns(List.of())).isEmpty();
    }

    @Test
    void testIdle_underTheIdleThresholdDoesNothing() {
        final List<AiChatMessage> history = answeredTurns(5, 4_000);
        history(history);
        final OpenAIModelDoc model = modelFilledTo(history, 50);

        compactor.assemble(noQuestion(), 1, Map.of(), model, null, CompactionMode.IDLE, null, () -> false);

        assertThat(compactor.isOverIdleThreshold(1, model)).isFalse();
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void testIdle_betweenTheIdleAndAutomaticThresholdsOlderTurnsBecomeDigests() {
        // 5 answered turns, with no question waiting, filling 70% of the budget: under the 80% a question would
        // compact at, over the 60% an idle chat is compacted at.
        final List<AiChatMessage> history = answeredTurns(5, 4_000);
        history(history);
        final OpenAIModelDoc model = modelFilledTo(history, 70);

        assertThat(compactor.isOverIdleThreshold(1, model)).isTrue();
        compactor.assemble(noQuestion(), 1, Map.of(), model, null, CompactionMode.AUTO, null, () -> false);
        Mockito.verify(aiService, Mockito.never()).storeMessage(Mockito.anyInt(), Mockito.any(), Mockito.anyString());

        compactor.assemble(noQuestion(), 1, Map.of(), model, null, CompactionMode.IDLE, null, () -> false);

        final CompactionRecord stored = storedCompaction();
        // Every answered turn has finished, and the latest 2 (40 and 50) are kept in full.
        assertThat(stored.digestsUpToTurnId()).isEqualTo(30);
        // The digests were enough, so no summary was asked for.
        assertThat(stored.summaryUpToTurnId()).isZero();
        assertThat(stored.summary()).isNull();
        assertThat(stored.idle()).isTrue();
        assertThat(stored.manual()).isFalse();
        assertThat(stored.tokensAfter()).isLessThan(stored.tokensBefore());
    }

    @Test
    void testIdle_aSummaryIsWrittenOnlyIfTheDigestsAreStillOverTheIdleThreshold() {
        final AiChatRunManager runManager = Mockito.mock(AiChatRunManager.class);
        final ChatCompactor withRuns = new ChatCompactor(aiService, assembler, AiConfig::new, () -> null,
                new ModelStreamer(aiService), () -> runManager);
        history(answeredTurns(40, 2_000));
        final SummaryModel model = new SummaryModel("The SUMMARY.");

        withRuns.assemble(noQuestion(), 1, Map.of(), model(8_000), model, CompactionMode.IDLE, null, () -> false);

        final CompactionRecord stored = storedCompaction();
        assertThat(stored.summary()).isEqualTo("The SUMMARY.");
        assertThat(stored.summaryUpToTurnId()).isEqualTo(stored.digestsUpToTurnId()).isEqualTo(380);
        assertThat(stored.idle()).isTrue();
        // The summary's tokens count towards the run that wrote it.
        Mockito.verify(runManager).addUsage(1, 120, 30, 0);
    }

    @Test
    void testIdle_aModelWithNoKnownWindowIsNeverOverTheIdleThreshold() {
        history(answeredTurns(40, 2_000));

        assertThat(compactor.isOverIdleThreshold(1, model(0))).isFalse();
        assertThat(compactor.isOverIdleThreshold(1, null)).isFalse();
    }

    @Test
    void testCompactWhileIdle() {
        final List<AiChatMessage> history = answeredTurns(5, 4_000);
        final List<AiChatMessage> afterwards = new ArrayList<>(history);
        afterwards.add(compactionMessage(100, new CompactionRecord(30, 0, null, 0, 0, 0, false, true, false)));
        // Read before, while and after compacting.
        Mockito.when(aiService.getMessages(1)).thenReturn(history, history, afterwards);
        final OpenAIModelDoc model = modelFilledTo(history, 70);

        assertThat(compactor.compactWhileIdle(1, model, null, () -> false)).isTrue();

        assertThat(storedCompaction().idle()).isTrue();
    }

    @Test
    void testCompactWhileIdle_nothingToDoUnderTheIdleThreshold() {
        final List<AiChatMessage> history = answeredTurns(5, 4_000);
        history(history);

        assertThat(compactor.compactWhileIdle(1, modelFilledTo(history, 40), null, () -> false)).isFalse();
    }

    @Test
    void testIdle_aCompactionStoredBeforeIdleCompactionExistedReadsAsNotIdle() {
        final String stored = "{\"digestsUpToTurnId\":30,\"summaryUpToTurnId\":0,\"tokensBefore\":9000,"
                              + "\"tokensAfter\":1000,\"messageCount\":6,\"manual\":true,\"stale\":false}";

        final CompactionRecord record = JsonUtil.readValue(stored, CompactionRecord.class);

        assertThat(record.manual()).isTrue();
        assertThat(record.idle()).isFalse();
        assertThat(record.digestsUpToTurnId()).isEqualTo(30);
    }

    private void history(final List<AiChatMessage> history) {
        Mockito.when(aiService.getMessages(1)).thenReturn(history);
    }

    /// @return {@code count} answered turns, with no question waiting, as in a chat left idle.
    private static List<AiChatMessage> answeredTurns(final int count, final int answerChars) {
        final List<AiChatMessage> history = new ArrayList<>(turns(count, answerChars));
        history.removeLast();
        return history;
    }

    /// @return A model whose budget the chat fills to {@code percent}, as it stands with no question.
    private OpenAIModelDoc modelFilledTo(final List<AiChatMessage> history, final int percent) {
        // Assembled as the compactor does for such a model (with tools, so with the system prompt's tool guidance).
        final long tokens = assembler.estimateTokens(1, assembler.assemble(noQuestion(), 1, Map.of(), history,
                CompactionRecord.NONE, ChatCompactor.tablesAsProfiles(model(1))));
        final long budget = tokens * 100 / percent;
        return model((int) (budget + AiCompactionConfig.DEFAULT_REPLY_RESERVE_TOKENS));
    }

    private static AskStroomAiRequest noQuestion() {
        return new AskStroomAiRequest(null, null, null, "");
    }

    private CompactionRecord storedCompaction() {
        final ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        Mockito.verify(aiService).storeMessage(Mockito.eq(1), Mockito.eq(AiMessageType.COMPACTION_SUMMARY),
                json.capture());
        return JsonUtil.readValue(json.getValue(), CompactionRecord.class);
    }

    /// @return {@code count} finished turns (ids 10, 20, ...), each with an answer of about
    /// {@code answerChars} characters whose first paragraph is short, then a question being asked.
    private static List<AiChatMessage> turns(final int count, final int answerChars) {
        final List<AiChatMessage> history = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            final int turnId = i * 10;
            history.add(new AiChatMessage(turnId, 1, 0L, AiMessageType.USER_MESSAGE, null,
                    "Question " + i + " " + "q".repeat(Math.min(answerChars / 4, 480)), turnId, null));
            history.add(new AiChatMessage(turnId + 1, 1, 0L, AiMessageType.AI_RESPONSE, null,
                    "Answer " + i + ".\n\n" + "a".repeat(answerChars), turnId, null));
        }
        final int questionId = (count + 1) * 10;
        history.add(new AiChatMessage(questionId, 1, 0L, AiMessageType.USER_MESSAGE, null, "Now?", questionId,
                null));
        return history;
    }

    private static AiChatMessage compactionMessage(final int id, final CompactionRecord record) {
        return new AiChatMessage(id, 1, 0L, AiMessageType.COMPACTION_SUMMARY, null,
                JsonUtil.writeValueAsString(record, false), 50, null);
    }

    private static AskStroomAiRequest request() {
        return new AskStroomAiRequest(null, null, null, "Now?");
    }

    private static OpenAIModelDoc model(final int window) {
        return OpenAIModelDoc.builder().uuid("m").maxContextWindowTokens(window).build();
    }

    private static final class SummaryModel implements ChatModel {

        private final String summary;
        private ChatRequest request;

        private SummaryModel(final String summary) {
            this.summary = summary;
        }

        @Override
        public ChatResponse doChat(final ChatRequest chatRequest) {
            request = chatRequest;
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(summary))
                    .tokenUsage(new TokenUsage(120, 30))
                    .build();
        }
    }
}
