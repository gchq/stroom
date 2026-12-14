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

import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.workspace.WorkspaceStore;
import stroom.ai.shared.AiAgentMode;
import stroom.ai.shared.AiAttachmentStatus;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChatAttachment;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiSteppingContext;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.docref.DocRef;
import stroom.util.json.JsonUtil;

import com.sun.management.ThreadMXBean;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestContextAssembler {

    @Test
    void testToolLog() {
        final List<AiChatMessage> toolMessages = List.of(
                message(1, AiMessageType.TOOL_CALL,
                        new ToolCallRecord("c1", "stroom__find_documents", "{\"name\":\"fw\"}", "looking")),
                message(2, AiMessageType.TOOL_RESULT,
                        new ToolResultRecord("c1", "stroom__find_documents", false, "Found 2 feeds", null,
                                13, 5, null)),
                message(3, AiMessageType.TOOL_CALL,
                        new ToolCallRecord("c2", "run_stroomql", "{\"query\":\"from x\"}", null)),
                message(4, AiMessageType.TOOL_RESULT,
                        new ToolResultRecord("c2", "run_stroomql", false, "stub", "/outputs/turn-1/call-3.txt",
                                90_000, 50, null)));

        assertThat(ContextAssembler.toolLog(toolMessages)).isEqualTo("""
                Tools you used to answer this:
                - stroom__find_documents({"name":"fw"}) -> Found 2 feeds
                - run_stroomql({"query":"from x"}) -> result saved to /outputs/turn-1/call-3.txt""");
    }

    @Test
    void testToolLog_none() {
        assertThat(ContextAssembler.toolLog(null)).isNull();
        assertThat(ContextAssembler.toolLog(List.of())).isNull();
    }

    @Test
    void testToolLog_longArgumentsAndResultsAreShortened() {
        final String longText = "y".repeat(500);
        final List<AiChatMessage> toolMessages = List.of(
                message(1, AiMessageType.TOOL_CALL, new ToolCallRecord("c1", "t", longText, null)),
                message(2, AiMessageType.TOOL_RESULT, new ToolResultRecord("c1", "t", false, longText, null,
                        500, 1, null)));

        assertThat(ContextAssembler.toolLog(toolMessages))
                .contains("y".repeat(ContextAssembler.TOOL_LOG_ARGS_LIMIT - 1) + "…")
                .hasSizeLessThan(500);
    }

    @Test
    void testEstimateUsage() {
        final stroom.ai.api.AiService aiService = Mockito.mock(stroom.ai.api.AiService.class);
        final AiDao aiDao = Mockito.mock(AiDao.class);
        final stroom.ai.impl.AiWorkspaceDao workspaceDao = Mockito.mock(stroom.ai.impl.AiWorkspaceDao.class);
        final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
        final ContextAssembler assembler = new ContextAssembler(
                () -> null, AiConfig::new, null, aiService, aiDao, workspaceDao, tracker, null, null);
        StoredChats.stub(aiDao, 1, List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.ATTACHMENT, 50, "table", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 1, 100),
                new AiChatMessage(3, 1, 0L, AiMessageType.AI_RESPONSE, null, "a", 1, 200),
                // Not sent to the model.
                new AiChatMessage(4, 1, 0L, AiMessageType.ERROR, null, "x".repeat(4_000), 1, null),
                new AiChatMessage(5, 1, 0L, AiMessageType.USER_MESSAGE, null, "q2", 2, 50)));
        Mockito.when(workspaceDao.getSize(50)).thenReturn(4_000L);
        Mockito.when(tracker.getToolDefinitionTokens(1)).thenReturn(300);
        Mockito.when(tracker.getCorrection(1)).thenReturn(java.util.Optional.empty());
        Mockito.when(aiDao.getUsage(1)).thenReturn(new AiDao.ChatUsage("m", 10_000, null, 0, 0));

        final stroom.ai.shared.AiContextUsage usage = assembler.estimateUsage(1);

        assertThat(usage.getParts())
                .containsEntry(ContextAssembler.PART_CONVERSATION, 350L)
                .containsEntry(ContextAssembler.PART_ATTACHMENTS, 1_000L)
                .containsEntry(ContextAssembler.PART_TOOL_DEFINITIONS, 300L)
                .containsEntry(ContextAssembler.PART_TOOL_RESULTS, 0L)
                .containsEntry(ContextAssembler.PART_EARLIER_TURNS, 0L);
        assertThat(usage.isEstimated()).isTrue();
        assertThat(usage.getContextWindowTokens()).isEqualTo(10_000);
        final long sum = usage.getParts().values().stream().mapToLong(Long::longValue).sum();
        assertThat(usage.getUsedTokens()).isEqualTo(sum);
        assertThat(usage.getPercentUsed()).isEqualTo((int) (sum * 100 / 10_000));

        // Once a call has been measured, the estimate is corrected.
        Mockito.when(tracker.getCorrection(1)).thenReturn(java.util.Optional.of(2.0));
        final stroom.ai.shared.AiContextUsage corrected = assembler.estimateUsage(1);
        assertThat(corrected.isEstimated()).isFalse();
        assertThat(corrected.getUsedTokens()).isEqualTo(sum * 2);
    }

    @Test
    void testTheEstimateForCompactingErrsLargeUntilACallIsMeasured() {
        final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
        final ContextAssembler assembler = new ContextAssembler(
                () -> null, AiConfig::new, null, Mockito.mock(stroom.ai.api.AiService.class),
                Mockito.mock(AiDao.class), Mockito.mock(AiWorkspaceDao.class), tracker, null, null);
        final List<ChatMessage> messages = List.of(UserMessage.from("x".repeat(4_000)));
        Mockito.when(tracker.getToolDefinitionTokens(1)).thenReturn(100);
        Mockito.when(tracker.getCorrection(1)).thenReturn(java.util.Optional.empty());

        final long unmeasured = assembler.estimateTokens(1, messages);

        Mockito.when(tracker.getCorrection(1)).thenReturn(java.util.Optional.of(1.0));
        final long measured = assembler.estimateTokens(1, messages);
        // As the agent loop estimates, so the chat is compacted before the run has to shorten its own steps.
        assertThat(unmeasured).isEqualTo(Math.round(measured * ContextUsageTracker.UNMEASURED_SAFETY_FACTOR));
        Mockito.when(tracker.getCorrection(1)).thenReturn(java.util.Optional.of(2.0));
        assertThat(assembler.estimateTokens(1, messages)).isEqualTo(measured * 2);
    }

    @Test
    void testUsageWhileAnsweringIsWhatTheModelWasLastSentAndWhatHasBeenAddedSince() {
        final stroom.ai.api.AiService aiService = Mockito.mock(stroom.ai.api.AiService.class);
        final AiDao aiDao = Mockito.mock(AiDao.class);
        final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
        final ContextAssembler assembler = new ContextAssembler(
                () -> null, AiConfig::new, null, aiService, aiDao, Mockito.mock(AiWorkspaceDao.class), tracker,
                null, null);
        final List<AiChatMessage> answering = List.of(
                new AiChatMessage(10, 1, 1_000L, AiMessageType.USER_MESSAGE, null, "onboard it", 10, 5),
                // Stored at full size, though the run has shortened it in what it sends.
                new AiChatMessage(11, 1, 1_500L, AiMessageType.TOOL_RESULT, null, "{}", 10, 90_000),
                // Since the last call, so the next call adds it.
                new AiChatMessage(12, 1, 2_500L, AiMessageType.TOOL_RESULT, null, "{}", 10, 300));
        StoredChats.stub(aiDao, 1, answering);
        Mockito.when(tracker.getLastCall(1)).thenReturn(java.util.Optional.of(
                new ContextUsageTracker.MeasuredCall(5_000, 2_000L)));
        Mockito.when(tracker.getShortenedParts(1)).thenReturn(7);
        Mockito.when(aiDao.getUsage(1)).thenReturn(new AiDao.ChatUsage("m", 10_000, null, 0, 0));

        final stroom.ai.shared.AiContextUsage usage = assembler.estimateUsage(1);

        assertThat(usage.getUsedTokens()).isEqualTo(5_300L);
        assertThat(usage.isEstimated()).isFalse();
        assertThat(usage.getShortenedParts()).isEqualTo(7);
        // The parts are as stored, for the breakdown.
        assertThat(usage.getParts()).containsEntry(ContextAssembler.PART_TOOL_RESULTS, 90_300L);

        // Never more than the window the model accepted the call within.
        Mockito.when(aiDao.getUsage(1)).thenReturn(new AiDao.ChatUsage("m", 5_100, null, 0, 0));
        assertThat(assembler.estimateUsage(1).getPercentUsed()).isEqualTo(100);

        // A call measured before the question, or a question answered, is the stored estimate.
        Mockito.when(tracker.getLastCall(1)).thenReturn(java.util.Optional.of(
                new ContextUsageTracker.MeasuredCall(5_000, 500L)));
        assertThat(assembler.estimateUsage(1).getShortenedParts()).isZero();
        Mockito.when(tracker.getLastCall(1)).thenReturn(java.util.Optional.of(
                new ContextUsageTracker.MeasuredCall(5_000, 2_000L)));
        final List<AiChatMessage> answered = new java.util.ArrayList<>(answering);
        answered.add(new AiChatMessage(13, 1, 3_000L, AiMessageType.AI_RESPONSE, null, "done", 10, 2));
        StoredChats.stub(aiDao, 1, answered);
        assertThat(assembler.estimateUsage(1).getShortenedParts()).isZero();
    }

    @Test
    void testTheCallsOfTheQuestionBeingAnsweredAreCountedOnce() {
        // Seen: a question's calls counted in full and again as the one-line record an answered question is sent
        // with, so the breakdown's parts added up to more than was sent.
        final stroom.ai.api.AiService aiService = Mockito.mock(stroom.ai.api.AiService.class);
        final AiDao aiDao = Mockito.mock(AiDao.class);
        final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
        final ContextAssembler assembler = new ContextAssembler(
                () -> null, AiConfig::new, null, aiService, aiDao, Mockito.mock(AiWorkspaceDao.class), tracker,
                null, null);
        final List<AiChatMessage> answering = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 1, 5),
                new AiChatMessage(2, 1, 0L, AiMessageType.TOOL_CALL, null, JsonUtil.writeValueAsString(
                        new ToolCallRecord("c1", "search", "{\"query\":\"" + "x".repeat(150) + "\"}", null),
                        false), 1, 100),
                new AiChatMessage(3, 1, 0L, AiMessageType.TOOL_RESULT, null, JsonUtil.writeValueAsString(
                        new ToolResultRecord("c1", "search", false, "y".repeat(150), null, 150, 1, null), false),
                        1, 200));
        StoredChats.stub(aiDao, 1, answering);
        Mockito.when(tracker.getCorrection(1)).thenReturn(java.util.Optional.empty());

        final stroom.ai.shared.AiContextUsage usage = assembler.estimateUsage(1);

        assertThat(usage.getParts())
                .containsEntry(ContextAssembler.PART_CONVERSATION, 5L)
                .containsEntry(ContextAssembler.PART_TOOL_RESULTS, 300L);

        // Once answered, the next question is sent the calls as a one-line record each, not in full.
        final List<AiChatMessage> answered = new java.util.ArrayList<>(answering);
        answered.add(new AiChatMessage(4, 1, 0L, AiMessageType.AI_RESPONSE, null, "a", 1, 2));
        StoredChats.stub(aiDao, 1, answered);

        final stroom.ai.shared.AiContextUsage afterwards = assembler.estimateUsage(1);

        assertThat(afterwards.getParts()).containsEntry(ContextAssembler.PART_TOOL_RESULTS, 0L);
        assertThat(afterwards.getParts().get(ContextAssembler.PART_CONVERSATION)).isGreaterThan(5L + 2L);
    }

    @Test
    void testStepsTheRunShortenedAreShownAsSentWithWhatTheyTakeAsStored() {
        final stroom.ai.api.AiService aiService = Mockito.mock(stroom.ai.api.AiService.class);
        final AiDao aiDao = Mockito.mock(AiDao.class);
        final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
        final ContextAssembler assembler = new ContextAssembler(
                () -> null, AiConfig::new, null, aiService, aiDao, Mockito.mock(AiWorkspaceDao.class), tracker,
                null, null);
        StoredChats.stub(aiDao, 1, List.of(
                new AiChatMessage(10, 1, 1_000L, AiMessageType.USER_MESSAGE, null, "onboard it", 10, 5),
                new AiChatMessage(11, 1, 1_500L, AiMessageType.TOOL_RESULT, null, "{}", 10, 90_000)));
        Mockito.when(tracker.getLastCall(1)).thenReturn(java.util.Optional.of(
                new ContextUsageTracker.MeasuredCall(5_000, 2_000L)));
        Mockito.when(tracker.getShortenedParts(1)).thenReturn(7);
        Mockito.when(tracker.getSentStepTokens(1)).thenReturn(java.util.Optional.of(4_000L));
        Mockito.when(tracker.getLargestTools(1)).thenReturn(java.util.Map.of("propose_visualisation", 3_421L));
        Mockito.when(aiDao.getUsage(1)).thenReturn(new AiDao.ChatUsage("m", 10_000, null, 0, 0));

        final stroom.ai.shared.AiContextUsage usage = assembler.estimateUsage(1);

        assertThat(usage.getParts()).containsEntry(ContextAssembler.PART_TOOL_RESULTS, 4_000L);
        assertThat(usage.getStoredToolResultTokens()).isEqualTo(90_000L);
        assertThat(usage.getLargestTools()).containsEntry("propose_visualisation", 3_421L);

        // Nothing shortened: the steps are as stored.
        Mockito.when(tracker.getShortenedParts(1)).thenReturn(0);
        final stroom.ai.shared.AiContextUsage whole = assembler.estimateUsage(1);
        assertThat(whole.getParts()).containsEntry(ContextAssembler.PART_TOOL_RESULTS, 90_000L);
        assertThat(whole.getStoredToolResultTokens()).isZero();
    }

    @Test
    void testUnavailableAttachmentIsSaidToBeGone() {
        final stroom.ai.api.AiService aiService = Mockito.mock(stroom.ai.api.AiService.class);
        final AiWorkspaceDao workspaceDao = Mockito.mock(AiWorkspaceDao.class);
        final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
        final ContextAssembler assembler = new ContextAssembler(
                () -> null, AiConfig::new, null, aiService, null, workspaceDao, tracker, null, null);
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.ATTACHMENT, 50, "Firewall events", 0, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 2, null));
        Mockito.when(workspaceDao.getFileInfo(50)).thenReturn(java.util.Optional.of(new AiWorkspaceDao.FileInfo(
                50, 1, "/attachments/50.md", AiAttachmentStatus.UNAVAILABLE, null, null,
                "it reached its retention age", 0L)));

        final List<ChatMessage> messages = assembler.assemble(new AskStroomAiRequest(null, null, null, "q"), 1,
                java.util.Map.of(), history, CompactionRecord.NONE);

        assertThat(((UserMessage) messages.get(1)).singleText())
                .contains("'Firewall events' is no longer available (it reached its retention age)")
                .contains("ask the user to attach it again");
    }

    @Test
    void testTheAttachedTabIsNotedForTheLatestQuestionOnly() {
        final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
        final AiWorkspaceDao workspaceDao = Mockito.mock(AiWorkspaceDao.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), null, workspaceDao,
                Mockito.mock(ContextUsageTracker.class), null, null, tabSnapshots);
        final TabSnapshots.StoredTabSnapshot earlier = tab(7, new DocRef("XSLT", "x", "Event translation"));
        final TabSnapshots.StoredTabSnapshot latest = tab(8, new DocRef("XSLT", "x", "Event translation"));
        Mockito.when(tabSnapshots.isEnabled()).thenReturn(true);
        Mockito.when(tabSnapshots.read(71)).thenReturn(java.util.Optional.of(earlier));
        Mockito.when(tabSnapshots.read(81)).thenReturn(java.util.Optional.of(latest));
        Mockito.when(tabSnapshots.note(1, latest)).thenReturn("[Attached tab: XSLT 'Event translation'.]");
        Mockito.when(workspaceDao.getFileInfo(71)).thenReturn(java.util.Optional.of(new AiWorkspaceDao.FileInfo(
                71, 1, "/tabs/7/snapshot.json", AiAttachmentStatus.READY, "x", null, null, 10L)));
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, 71, "first", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.AI_RESPONSE, null, "a1", 1, null),
                new AiChatMessage(3, 1, 0L, AiMessageType.USER_MESSAGE, 81, "second", 3, null));

        final List<ChatMessage> messages = assembler.assemble(new AskStroomAiRequest(null, null, null, "second"),
                1, java.util.Map.of(), history, CompactionRecord.NONE, true);

        assertThat(((UserMessage) messages.get(1)).singleText())
                .isEqualTo("[Asked with a tab attached; its snapshot is in /tabs/7/]\nfirst");
        assertThat(((UserMessage) messages.getLast()).singleText())
                .isEqualTo("second\n\n[Attached tab: XSLT 'Event translation'.]");
        Mockito.verify(tabSnapshots, Mockito.never()).note(1, earlier);
        // Not a query, so no query guidance.
        assertThat(((SystemMessage) messages.getFirst()).text()).doesNotContain(ContextAssembler.QUERY_GUIDANCE);
    }

    @Test
    void testQueryGuidanceIsGivenOnlyWhileAQueryTabIsActive() {
        final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), null, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), null, null, tabSnapshots);
        final TabSnapshots.StoredTabSnapshot query = tab(2, new DocRef("Query", "q", "Logons"));
        Mockito.when(tabSnapshots.isEnabled()).thenReturn(true);
        Mockito.when(tabSnapshots.read(21)).thenReturn(java.util.Optional.of(query));
        Mockito.when(tabSnapshots.note(Mockito.anyInt(), Mockito.any())).thenReturn("[Attached tab]");
        final AskStroomAiRequest request = new AskStroomAiRequest(null, null, null, "q");

        final String withQuery = ((SystemMessage) assembler.assemble(request, 1, java.util.Map.of(), List.of(
                        new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, 21, "q", 1, null)),
                CompactionRecord.NONE, true).getFirst()).text();
        final String withoutTab = ((SystemMessage) assembler.assemble(request, 1, java.util.Map.of(), List.of(
                        new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 1, null)),
                CompactionRecord.NONE, true).getFirst()).text();

        assertThat(withQuery).contains(ContextAssembler.QUERY_GUIDANCE).contains("validate_stroomql");
        assertThat(withoutTab).doesNotContain(ContextAssembler.QUERY_GUIDANCE);
        // The tools' guidance says when to offer, rather than run, a refresh of the tab's results.
        assertThat(withoutTab).contains("Never pass refresh unless the user has said yes");
    }

    @Test
    void testSteppingGuidanceIsGivenOnlyWhileTheSteppingTabIsActive() {
        final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), null, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), null, null, tabSnapshots);
        final DocRef pipeline = new DocRef("Pipeline", "p", "Acme-Events");
        final TabSnapshots.StoredTabSnapshot stepping = new TabSnapshots.StoredTabSnapshot(31, 3, pipeline, "/",
                "Acme-Events", "Stepping", false, null, "h", 0L, List.of(), List.of(),
                new AiSteppingContext("ACME", 12L, "Raw Events", null, 1L, 1L, null, List.of(), List.of()));
        // The same pipeline, showing its Structure tab rather than stepping.
        final TabSnapshots.StoredTabSnapshot structure = tab(4, pipeline);
        Mockito.when(tabSnapshots.isEnabled()).thenReturn(true);
        Mockito.when(tabSnapshots.read(31)).thenReturn(java.util.Optional.of(stepping));
        Mockito.when(tabSnapshots.read(41)).thenReturn(java.util.Optional.of(structure));
        Mockito.when(tabSnapshots.note(Mockito.anyInt(), Mockito.any())).thenReturn("[Attached tab]");
        final AskStroomAiRequest request = new AskStroomAiRequest(null, null, null, "q");

        final String whileStepping = systemText(assembler, request, 31);
        final String notStepping = systemText(assembler, request, 41);
        final String withoutTab = systemText(assembler, request, null);

        assertThat(whileStepping).contains(ContextAssembler.STEPPING_GUIDANCE)
                .contains("propose_code_change")
                .doesNotContain(ContextAssembler.QUERY_GUIDANCE);
        assertThat(notStepping).doesNotContain(ContextAssembler.STEPPING_GUIDANCE);
        assertThat(withoutTab).doesNotContain(ContextAssembler.STEPPING_GUIDANCE);
    }

    @Test
    void testDashboardGuidanceIsGivenOnlyWhileADashboardTabIsActive() {
        final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), null, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), null, null, tabSnapshots);
        Mockito.when(tabSnapshots.isEnabled()).thenReturn(true);
        Mockito.when(tabSnapshots.read(31)).thenReturn(java.util.Optional.of(tab(3,
                new DocRef("Dashboard", "d", "Logons"))));
        Mockito.when(tabSnapshots.read(41)).thenReturn(java.util.Optional.of(tab(4,
                new DocRef("XSLT", "x", "Event translation"))));
        Mockito.when(tabSnapshots.note(Mockito.anyInt(), Mockito.any())).thenReturn("[Attached tab]");
        final AskStroomAiRequest request = new AskStroomAiRequest(null, null, null, "q");

        final String withDashboard = systemText(assembler, request, 31);
        final String withXslt = systemText(assembler, request, 41);
        final String withoutTab = systemText(assembler, request, null);

        assertThat(withDashboard).contains(ContextAssembler.DASHBOARD_GUIDANCE)
                .contains("propose_dashboard_change")
                .contains("with_event_ids")
                .doesNotContain(ContextAssembler.QUERY_GUIDANCE)
                .doesNotContain(ContextAssembler.STEPPING_GUIDANCE);
        assertThat(withXslt).doesNotContain(ContextAssembler.DASHBOARD_GUIDANCE);
        assertThat(withoutTab).doesNotContain(ContextAssembler.DASHBOARD_GUIDANCE);
    }

    private static String systemText(final ContextAssembler assembler,
                                     final AskStroomAiRequest request,
                                     final Integer snapshotId) {
        return ((SystemMessage) assembler.assemble(request, 1, java.util.Map.of(), List.of(
                        new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, snapshotId, "q", 1, null)),
                CompactionRecord.NONE, true).getFirst()).text();
    }

    private static TabSnapshots.StoredTabSnapshot tab(final int number, final DocRef docRef) {
        return new TabSnapshots.StoredTabSnapshot(number * 10 + 1, number, docRef, "/", docRef.getName(), null,
                false, null, "h", 0L, List.of(), List.of(), null);
    }

    @Test
    void testOnlyModelsWithToolsAreToldAboutThem() {
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), null, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), null, null);
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 1, null));
        final AskStroomAiRequest request = new AskStroomAiRequest(null, null, null, "q");

        final String withTools = ((SystemMessage) assembler.assemble(request, 1, java.util.Map.of(), history,
                CompactionRecord.NONE, true).getFirst()).text();
        final String withoutTools = ((SystemMessage) assembler.assemble(request, 1, java.util.Map.of(), history,
                CompactionRecord.NONE, false).getFirst()).text();

        assertThat(withTools)
                .startsWith(AskStroomAiConfig.DEFAULT_CHAT_SYSTEM_PROMPT)
                .contains("## Tools")
                .contains("read_turn and search_history");
        assertThat(withoutTools)
                .isEqualTo(AskStroomAiConfig.DEFAULT_CHAT_SYSTEM_PROMPT);
    }

    @Test
    void testConversationContextIsTheChatAsCompacted() {
        final stroom.ai.api.AiService aiService = Mockito.mock(stroom.ai.api.AiService.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null, aiService, null,
                Mockito.mock(AiWorkspaceDao.class), Mockito.mock(ContextUsageTracker.class), null, null);
        Mockito.when(aiService.getMessages(1)).thenReturn(List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, null, "first question", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.AI_RESPONSE, null, "a long first answer", 1, null),
                new AiChatMessage(3, 1, 0L, AiMessageType.COMPACTION_SUMMARY, null,
                        "{\"digestsUpToTurnId\":1,\"summaryUpToTurnId\":1,\"summary\":\"They asked about "
                        + "firewalls.\"}", 1, null),
                new AiChatMessage(4, 1, 0L, AiMessageType.USER_MESSAGE, null, "second question", 4, null),
                new AiChatMessage(5, 1, 0L, AiMessageType.AI_RESPONSE, null, "second answer", 4, null),
                new AiChatMessage(6, 1, 0L, AiMessageType.USER_MESSAGE, null, "the current question", 6, null)));

        final String context = assembler.conversationContext(1, 1_000);

        // Earlier turns as the model sees them, then later ones in full, without the question being answered.
        assertThat(context)
                .contains("They asked about firewalls.")
                .doesNotContain("a long first answer")
                .endsWith("User: second question\nAI: second answer")
                .doesNotContain("the current question");

        // The most recent turns are kept when there is little room.
        assertThat(assembler.conversationContext(1, 5)).isEqualTo("AI: second answer");
        assertThat(assembler.conversationContext(1, 0)).isEmpty();
    }

    @Test
    void testAskAndPlanModesAreExplainedToTheModel() {
        final AiDao aiDao = Mockito.mock(AiDao.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), aiDao, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), null, null);
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 1, null));
        final AskStroomAiRequest request = new AskStroomAiRequest(null, null, null, "q");

        Mockito.when(aiDao.getAgentMode(1)).thenReturn(AiAgentMode.AGENT);
        // So that after a switch from Plan mode, the model knows it can now do what it planned.
        assertThat(((SystemMessage) assembler.assemble(request, 1, java.util.Map.of(), history,
                CompactionRecord.NONE, true).getFirst()).text()).contains(ContextAssembler.AGENT_GUIDANCE);
        // A model without tools has nothing to change things with.
        assertThat(((SystemMessage) assembler.assemble(request, 1, java.util.Map.of(), history,
                CompactionRecord.NONE, false).getFirst()).text()).doesNotContain("## Mode");

        Mockito.when(aiDao.getAgentMode(1)).thenReturn(AiAgentMode.ASK);
        assertThat(((SystemMessage) assembler.assemble(request, 1, java.util.Map.of(), history,
                CompactionRecord.NONE, true).getFirst()).text()).contains(ContextAssembler.ASK_GUIDANCE);

        Mockito.when(aiDao.getAgentMode(1)).thenReturn(AiAgentMode.PLAN);
        assertThat(((SystemMessage) assembler.assemble(request, 1, java.util.Map.of(), history,
                CompactionRecord.NONE, true).getFirst()).text()).contains(ContextAssembler.PLAN_GUIDANCE);
    }

    @Test
    void testTablesAreGivenAsProfilesToModelsWithTools(@TempDir final Path tempDir) throws IOException {
        final AiWorkspaceDao workspaceDao = Mockito.mock(AiWorkspaceDao.class);
        final WorkspaceStore workspaceStore = Mockito.mock(WorkspaceStore.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, workspaceStore,
                Mockito.mock(stroom.ai.api.AiService.class), null, workspaceDao,
                Mockito.mock(ContextUsageTracker.class), null, null);
        final AiChatAttachment attachment = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.DASHBOARD, "Firewall events", 2, false, null);
        final Path table = tempDir.resolve("50.md");
        // Too many rows to be given in full.
        Files.writeString(table, tableOf(ContextAssembler.MAX_FULL_TABLE_ROWS + 1));
        final Path profile = tempDir.resolve("51.md");
        Files.writeString(profile, "Profile of Firewall events: 201 rows, 1 columns.");
        Mockito.when(workspaceStore.localFile(50)).thenReturn(table);
        Mockito.when(workspaceStore.localFile(51)).thenReturn(profile);
        Mockito.when(workspaceDao.findFile(1, "/attachments/50.profile.md")).thenReturn(java.util.Optional.of(51));
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.ATTACHMENT, 50, "Firewall events", 0, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 2, null));
        final AskStroomAiRequest request = new AskStroomAiRequest(null, null, null, "q");

        final String withTools = ((UserMessage) assembler.assemble(request, 1, java.util.Map.of(50, attachment),
                history, CompactionRecord.NONE, true).get(1)).singleText();
        final String withoutTools = ((UserMessage) assembler.assemble(request, 1, java.util.Map.of(50, attachment),
                history, CompactionRecord.NONE, false).get(1)).singleText();

        assertThat(withTools)
                .contains("The whole table is the workspace file /attachments/50.md")
                .contains("Profile of Firewall events")
                .doesNotContain("| fw2 |");
        assertThat(withoutTools).contains("| fw2 |").doesNotContain("Profile of");
    }

    @Test
    void aPastedListIsSavedAsATableNotedAsOneAndAbbreviatedInLaterTurns(@TempDir final Path tempDir)
            throws IOException {
        final AiWorkspaceDao workspaceDao = Mockito.mock(AiWorkspaceDao.class);
        final WorkspaceStore workspaceStore = Mockito.mock(WorkspaceStore.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, workspaceStore,
                Mockito.mock(stroom.ai.api.AiService.class), null, workspaceDao,
                Mockito.mock(ContextUsageTracker.class), null, null);
        final String description = PastedLists.DESCRIPTION + " 1 from the message below";
        final AiChatAttachment attachment = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.GENERAL, description + " (250 rows, 1 cols)", 250, false, null);
        final Path table = tempDir.resolve("50.md");
        Files.writeString(table, tableOf(250));
        final Path profile = tempDir.resolve("51.md");
        Files.writeString(profile, "Profile of the list: 250 rows, 1 columns.");
        Mockito.when(workspaceStore.localFile(50)).thenReturn(table);
        Mockito.when(workspaceStore.localFile(51)).thenReturn(profile);
        Mockito.when(workspaceDao.findFile(1, "/attachments/50.profile.md")).thenReturn(java.util.Optional.of(51));
        final StringBuilder list = new StringBuilder();
        for (int i = 1; i <= 250; i++) {
            list.append("fw").append(i).append('\n');
        }
        final String asked = "Count events for each of these hosts:\n" + list + "over the past week.";
        final AskStroomAiRequest first = new AskStroomAiRequest(null, null, null, asked);
        final List<AiChatMessage> firstTurn = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.ATTACHMENT, 50, description, 0, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.USER_MESSAGE, null, asked, 2, null));

        // The turn it is asked in: the list's table, noted as the pasted list, then the question in full.
        final List<ChatMessage> asking = assembler.assemble(first, 1, java.util.Map.of(50, attachment), firstTurn,
                CompactionRecord.NONE, true);
        assertThat(((UserMessage) asking.get(1)).singleText())
                .contains("The whole table is the workspace file /attachments/50.md")
                .contains("It is a list the user pasted in their message")
                .contains("join with it (the table tool's join; keep: unmatched");
        assertThat(((UserMessage) asking.getLast()).singleText()).isEqualTo(asked);

        // A later turn: the question's list is a note of where it is, the text round it kept.
        final List<AiChatMessage> later = new java.util.ArrayList<>(firstTurn);
        later.add(new AiChatMessage(3, 1, 0L, AiMessageType.AI_RESPONSE, null, "Done.", 2, null));
        later.add(new AiChatMessage(4, 1, 0L, AiMessageType.USER_MESSAGE, null, "And last month?", 3, null));
        final List<ChatMessage> next = assembler.assemble(new AskStroomAiRequest(null, null, null,
                "And last month?"), 1, java.util.Map.of(50, attachment), later, CompactionRecord.NONE, true);
        assertThat(next).filteredOn(UserMessage.class::isInstance)
                .map(message -> ((UserMessage) message).singleText())
                .anySatisfy(text -> assertThat(text).isEqualTo("Count events for each of these hosts:\n(list of 250 "
                                                               + "values, saved as /attachments/50.md)\nover the "
                                                               + "past week."))
                .noneSatisfy(text -> assertThat(text).contains("fw17\n"));
    }

    @Test
    void aListPastedInASteerIsNotedInItsTurnAndAbbreviatedInLaterOnes(@TempDir final Path tempDir)
            throws IOException {
        final AiWorkspaceDao workspaceDao = Mockito.mock(AiWorkspaceDao.class);
        final WorkspaceStore workspaceStore = Mockito.mock(WorkspaceStore.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, workspaceStore,
                Mockito.mock(stroom.ai.api.AiService.class), null, workspaceDao,
                Mockito.mock(ContextUsageTracker.class), null, null);
        final Path profile = tempDir.resolve("51.md");
        Files.writeString(profile, "Profile of the list: 250 rows, 1 columns.");
        Mockito.when(workspaceStore.localFile(50)).thenReturn(tempDir.resolve("50.md"));
        Mockito.when(workspaceStore.localFile(51)).thenReturn(profile);
        Mockito.when(workspaceDao.findFile(1, "/attachments/50.profile.md")).thenReturn(java.util.Optional.of(51));
        final StringBuilder list = new StringBuilder();
        for (int i = 1; i <= 250; i++) {
            list.append("fw").append(i).append('\n');
        }
        final String steer = "also these:\n" + list + "thanks for that.";
        final String description = PastedLists.DESCRIPTION + " 1 from the message below";
        final List<AiChatMessage> working = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, null, "count hosts", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.ATTACHMENT, 50, description, 1, null),
                new AiChatMessage(3, 1, 0L, AiMessageType.STEER_MESSAGE, null, steer, 1, null));

        // In its own turn: the list's note, then the message in full.
        final List<String> now = ContextAssembler.currentTurn(working).stream()
                .map(message -> ((UserMessage) message).singleText())
                .toList();
        assertThat(now).hasSize(2);
        assertThat(now.getFirst()).startsWith(McpAgentChat.ATTACHED_WHILE_WORKING + "[" + description
                                               + " was saved as the workspace file /attachments/50.md");
        assertThat(now.getLast()).contains("fw250\nthanks for that.");

        // In a later turn: the note in place of the list.
        final List<AiChatMessage> later = new java.util.ArrayList<>(working);
        later.add(new AiChatMessage(4, 1, 0L, AiMessageType.AI_RESPONSE, null, "Done.", 1, null));
        later.add(new AiChatMessage(5, 1, 0L, AiMessageType.USER_MESSAGE, null, "next", 2, null));
        final AiChatAttachment attachment = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.GENERAL, description + " (250 rows, 1 cols)", 250, false, null);
        final List<ChatMessage> next = assembler.assemble(new AskStroomAiRequest(null, null, null, "next"), 1,
                java.util.Map.of(50, attachment), later, CompactionRecord.NONE, true);
        assertThat(next).filteredOn(UserMessage.class::isInstance)
                .map(message -> ((UserMessage) message).singleText())
                .contains(McpAgentChat.STEER_PREFIX + "also these:\n(list of 250 values, saved as "
                          + "/attachments/50.md)\nthanks for that.");
    }

    @Test
    void aListPastedInASteerOfAnUnfinishedEarlierTurnIsGivenAsANote(@TempDir final Path tempDir)
            throws IOException {
        final AiWorkspaceDao workspaceDao = Mockito.mock(AiWorkspaceDao.class);
        final WorkspaceStore workspaceStore = Mockito.mock(WorkspaceStore.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, workspaceStore,
                Mockito.mock(stroom.ai.api.AiService.class), null, workspaceDao,
                Mockito.mock(ContextUsageTracker.class), null, null);
        final Path profile = tempDir.resolve("51.md");
        Files.writeString(profile, "Profile of the list: 250 rows, 1 columns.");
        Mockito.when(workspaceStore.localFile(50)).thenReturn(tempDir.resolve("50.md"));
        Mockito.when(workspaceStore.localFile(51)).thenReturn(profile);
        Mockito.when(workspaceDao.findFile(1, "/attachments/50.profile.md")).thenReturn(java.util.Optional.of(51));
        final StringBuilder list = new StringBuilder();
        for (int i = 1; i <= 250; i++) {
            list.append("fw").append(i).append('\n');
        }
        final String description = PastedLists.DESCRIPTION + " 1 from the message below";
        final AiChatAttachment attachment = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.GENERAL, description + " (250 rows, 1 cols)", 250, false, null);
        // The turn stopped at the step limit, after a steer with a list; the user says to carry on.
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, null, "count hosts", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.ATTACHMENT, 50, description, 1, null),
                new AiChatMessage(3, 1, 0L, AiMessageType.STEER_MESSAGE, null,
                        "also these:\n" + list + "thanks for that.", 1, null),
                new AiChatMessage(4, 1, 0L, AiMessageType.WARNING, null,
                        "Stopped after 50" + McpAgentChat.STEP_LIMIT_WARNING_END, 1, null),
                new AiChatMessage(5, 1, 0L, AiMessageType.USER_MESSAGE, null, "continue", 5, null));

        final List<String> texts = assembler.assemble(new AskStroomAiRequest(null, null, null, "continue"), 1,
                        java.util.Map.of(50, attachment), history, CompactionRecord.NONE, true).stream()
                .filter(UserMessage.class::isInstance)
                .map(message -> ((UserMessage) message).singleText())
                .toList();

        assertThat(texts)
                .contains(McpAgentChat.STEER_PREFIX + "also these:\n(list of 250 values, saved as "
                          + "/attachments/50.md)\nthanks for that.")
                .noneSatisfy(text -> assertThat(text).contains("fw17\n"));
    }

    @Test
    void testSmallTablesAreGivenInFullToModelsWithTools(@TempDir final Path tempDir) throws IOException {
        final WorkspaceStore workspaceStore = Mockito.mock(WorkspaceStore.class);
        final AiWorkspaceDao workspaceDao = Mockito.mock(AiWorkspaceDao.class);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, workspaceStore,
                Mockito.mock(stroom.ai.api.AiService.class), null, workspaceDao,
                Mockito.mock(ContextUsageTracker.class), null, null);
        final AiChatAttachment attachment = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.DASHBOARD, "PowerShell events", 3, false, null);
        final Path table = tempDir.resolve("50.md");
        Files.writeString(table, "| Command | StreamId | EventId |\n| --- | --- | --- |\n| Get-Process | 1 | 1 |\n"
                                 + "| Get-Item | 1 | 2 |\n| Set-Item | 1 | 3 |\n");
        final Path profile = tempDir.resolve("51.md");
        Files.writeString(profile, "Profile of PowerShell events: 3 rows, 3 columns.");
        Mockito.when(workspaceStore.localFile(50)).thenReturn(table);
        Mockito.when(workspaceStore.localFile(51)).thenReturn(profile);
        Mockito.when(workspaceDao.findFile(1, "/attachments/50.profile.md")).thenReturn(java.util.Optional.of(51));
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.ATTACHMENT, 50, "PowerShell events", 0, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 2, null));

        final String text = ((UserMessage) assembler.assemble(new AskStroomAiRequest(null, null, null, "q"), 1,
                java.util.Map.of(50, attachment), history, CompactionRecord.NONE, true).get(1)).singleText();

        // The rows, so the model can answer without a tool call first, and the path, for the table tool.
        assertThat(text)
                .startsWith("[Attached table: PowerShell events. The whole table is below, and is the workspace "
                            + "file /attachments/50.md.")
                .contains("with the table tool")
                .contains("use fetch_events")
                .endsWith("| Get-Process | 1 | 1 |\n| Get-Item | 1 | 2 |\n| Set-Item | 1 | 3 |\n")
                .doesNotContain("Profile of");
    }

    @Test
    void testATableIsSmallUpToTheRowAndCharacterLimits(@TempDir final Path tempDir) throws IOException {
        final Path table = tempDir.resolve("t.md");

        Files.writeString(table, tableOf(ContextAssembler.MAX_FULL_TABLE_ROWS));
        assertThat(ContextAssembler.smallTable(table)).isEqualTo(Files.readString(table));
        Files.writeString(table, tableOf(ContextAssembler.MAX_FULL_TABLE_ROWS + 1));
        assertThat(ContextAssembler.smallTable(table)).isNull();

        // At most so many characters, whatever the rows.
        final String header = "| x |\n| --- |\n";
        final String row = "| " + "a".repeat(ContextAssembler.MAX_FULL_TABLE_CHARS - header.length() - 5) + " |\n";
        Files.writeString(table, header + row);
        assertThat(Files.readString(table)).hasSize(ContextAssembler.MAX_FULL_TABLE_CHARS);
        assertThat(ContextAssembler.smallTable(table)).isNotNull();
        Files.writeString(table, header + "| a" + row.substring(2));
        assertThat(ContextAssembler.smallTable(table)).isNull();

        // Characters, not bytes, are counted.
        Files.writeString(table, header + "| " + "é".repeat(ContextAssembler.MAX_FULL_TABLE_CHARS - 20) + " |\n");
        assertThat(ContextAssembler.smallTable(table)).isNotNull();

        // Nothing to give.
        Files.writeString(table, "");
        assertThat(ContextAssembler.smallTable(table)).isNull();
        assertThat(ContextAssembler.smallTable(tempDir.resolve("missing.md"))).isNull();
        assertThat(ContextAssembler.smallTable(null)).isNull();
    }

    @Test
    void testTheEstimateCountsASmallTableInFullAndALargeOneAsItsProfile() {
        final stroom.ai.api.AiService aiService = Mockito.mock(stroom.ai.api.AiService.class);
        final AiWorkspaceDao workspaceDao = Mockito.mock(AiWorkspaceDao.class);
        final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
        final AiDao aiDao = Mockito.mock(AiDao.class);
        final ContextAssembler assembler = new ContextAssembler(
                () -> null, AiConfig::new, null, aiService, aiDao, workspaceDao, tracker, null, null);
        StoredChats.stub(aiDao, 1, List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.ATTACHMENT, 50, "table", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 1, 1)));
        Mockito.when(tracker.getCorrection(1)).thenReturn(java.util.Optional.empty());
        Mockito.when(workspaceDao.findFile(1, "/attachments/50.profile.md")).thenReturn(java.util.Optional.of(51));
        Mockito.when(workspaceDao.getSize(51)).thenReturn(400L);
        final AiChatAttachment small = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.DASHBOARD, "table", ContextAssembler.MAX_FULL_TABLE_ROWS, false, null);
        Mockito.when(aiService.getAttachment(50)).thenReturn(java.util.Optional.of(small));

        Mockito.when(workspaceDao.getSize(50)).thenReturn((long) ContextAssembler.MAX_FULL_TABLE_CHARS);
        assertThat(assembler.estimateUsage(1).getParts())
                .containsEntry(ContextAssembler.PART_ATTACHMENTS, ContextAssembler.MAX_FULL_TABLE_CHARS / 4L);

        Mockito.when(workspaceDao.getSize(50)).thenReturn(ContextAssembler.MAX_FULL_TABLE_CHARS + 1L);
        assertThat(assembler.estimateUsage(1).getParts())
                .containsEntry(ContextAssembler.PART_ATTACHMENTS, 100L);

        final AiChatAttachment manyRows = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.DASHBOARD, "table", ContextAssembler.MAX_FULL_TABLE_ROWS + 1, false, null);
        Mockito.when(aiService.getAttachment(50)).thenReturn(java.util.Optional.of(manyRows));
        Mockito.when(workspaceDao.getSize(50)).thenReturn(1_000L);
        assertThat(assembler.estimateUsage(1).getParts())
                .containsEntry(ContextAssembler.PART_ATTACHMENTS, 100L);
    }

    // A one-column markdown table of so many rows.
    private static String tableOf(final int rows) {
        final StringBuilder sb = new StringBuilder("| host |\n| --- |\n");
        for (int i = 1; i <= rows; i++) {
            sb.append("| fw").append(i).append(" |\n");
        }
        return sb.toString();
    }

    @Test
    void testModelsWithoutToolsAreGivenOnlySoManyRows(@TempDir final Path tempDir) throws IOException {
        final WorkspaceStore workspaceStore = Mockito.mock(WorkspaceStore.class);
        final stroom.ai.shared.AskStroomAiConfig config = stroom.ai.shared.AskStroomAiConfig.builder()
                .tableAnalysisConfig(stroom.ai.shared.TableAnalysisConfig.builder().maxRowsWithoutTools(2).build())
                .build();
        final ContextAssembler assembler = new ContextAssembler(() -> config, AiConfig::new, workspaceStore,
                Mockito.mock(stroom.ai.api.AiService.class), null, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), null, null);
        final AiChatAttachment attachment = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.DASHBOARD, "Firewall events", 3, false, null);
        final Path table = tempDir.resolve("50.md");
        Files.writeString(table, "| host |\n| --- |\n| fw1 |\n| fw2 |\n| fw3 |\n");
        Mockito.when(workspaceStore.localFile(50)).thenReturn(table);
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.ATTACHMENT, 50, "Firewall events", 0, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 2, null));

        final String text = ((UserMessage) assembler.assemble(new AskStroomAiRequest(null, null, null, "q"), 1,
                java.util.Map.of(50, attachment), history, CompactionRecord.NONE, false).get(1)).singleText();

        assertThat(text)
                .contains("| host |\n| --- |\n| fw1 |\n| fw2 |\n")
                .doesNotContain("fw3")
                .contains("Only the first 2 rows are given here");
    }

    @Test
    void testCurrentTurnIsReplayed() {
        final List<AiChatMessage> history = List.of(
                message(1, AiMessageType.USER_MESSAGE, "earlier"),
                message(2, AiMessageType.AI_RESPONSE, "earlier answer"),
                message(10, AiMessageType.USER_MESSAGE, "q"),
                message(11, AiMessageType.TOOL_CALL, new ToolCallRecord("a", "t", "{}", null)),
                message(12, AiMessageType.TOOL_RESULT, new ToolResultRecord("a", "t", false, "r1", null, 2, 1, null)),
                message(13, AiMessageType.STEER_MESSAGE, "also b"),
                // Waiting for approval: left to the agent loop.
                message(14, AiMessageType.TOOL_CALL, new ToolCallRecord("b", "t", "{}", null)));

        final List<ChatMessage> replay = ContextAssembler.currentTurn(history);

        assertThat(replay).hasSize(3);
        assertThat(((AiMessage) replay.get(0)).toolExecutionRequests().getFirst().id()).isEqualTo("a");
        assertThat(((ToolExecutionResultMessage) replay.get(1)).text()).isEqualTo("r1");
        assertThat(((UserMessage) replay.get(2)).singleText()).isEqualTo(McpAgentChat.STEER_PREFIX + "also b");
        assertThat(ContextAssembler.currentTurn(List.of())).isEmpty();
    }

    @Test
    void testASteerSentWithTheTabSaysTheTabMayHaveChanged() {
        final List<AiChatMessage> history = List.of(
                message(10, AiMessageType.USER_MESSAGE, "q"),
                new AiChatMessage(11, 1, 0L, AiMessageType.STEER_MESSAGE, 42, "now map the domain", 10, null));

        final List<ChatMessage> replay = ContextAssembler.currentTurn(history);

        assertThat(((UserMessage) replay.getFirst()).singleText()).isEqualTo(
                McpAgentChat.STEER_PREFIX + "now map the domain\n\n" + McpAgentChat.STEER_TAB_NOTE);
    }

    @Test
    void testCurrentTurnIsReplayedAsTheModelsStepsWithWhatItSaid() {
        final List<AiChatMessage> history = List.of(
                message(10, AiMessageType.USER_MESSAGE, "q"),
                // Two calls made together, then one on its own.
                message(11, AiMessageType.TOOL_CALL, new ToolCallRecord("a", "t", "{}", "Checking both feeds.")),
                message(12, AiMessageType.TOOL_CALL, new ToolCallRecord("b", "t", "{}", "Checking both feeds.")),
                message(13, AiMessageType.TOOL_RESULT, new ToolResultRecord("a", "t", false, "r1", null, 2, 1, null)),
                message(14, AiMessageType.TOOL_RESULT, new ToolResultRecord("b", "t", false, "r2", null, 2, 1, null)),
                message(15, AiMessageType.TOOL_CALL, new ToolCallRecord("c", "t", "{}", "Now the pipeline.")),
                message(16, AiMessageType.TOOL_RESULT, new ToolResultRecord("c", "t", false, "r3", null, 2, 1, null)));

        final List<ChatMessage> replay = ContextAssembler.currentTurn(history);

        assertThat(replay).hasSize(5);
        assertThat(((AiMessage) replay.get(0)).text()).isEqualTo("Checking both feeds.");
        assertThat(((AiMessage) replay.get(0)).toolExecutionRequests())
                .extracting(ToolExecutionRequest::id)
                .containsExactly("a", "b");
        assertThat(((ToolExecutionResultMessage) replay.get(1)).text()).isEqualTo("r1");
        assertThat(((ToolExecutionResultMessage) replay.get(2)).text()).isEqualTo("r2");
        assertThat(((AiMessage) replay.get(3)).text()).isEqualTo("Now the pipeline.");
        assertThat(((ToolExecutionResultMessage) replay.get(4)).text()).isEqualTo("r3");
    }

    @Test
    void testAnUnfinishedQuestionsStepsAreGivenInFullWithTheNext() {
        // Seen: the model worked out the fix, said it would make it and stopped; told "go", it was given only the
        // tools it had used, and worked everything out again.
        final List<AiChatMessage> history = unfinishedTurn("Found it: the guard isn't in the XSLT. Let me rebuild "
                                                           + "the translation with it.");

        final List<ChatMessage> messages = assembleFor(history);

        assertThat(messages).hasSize(7);
        assertThat(((UserMessage) messages.get(1)).singleText()).isEqualTo("fix the '-' in Server-IP");
        assertThat(((AiMessage) messages.get(2)).text()).isEqualTo("Reading the generated XSLT.");
        assertThat(((AiMessage) messages.get(2)).toolExecutionRequests().getFirst().id()).isEqualTo("a");
        assertThat(((ToolExecutionResultMessage) messages.get(3)).text()).isEqualTo("mcp:data('Server-IP', ...)");
        // What the user added as it worked, given once, in its place.
        assertThat(((UserMessage) messages.get(4)).singleText())
                .isEqualTo(McpAgentChat.STEER_PREFIX + "Connect events too");
        assertThat(((AiMessage) messages.get(5)).text()).startsWith("Found it");
        assertThat(((UserMessage) messages.get(6)).singleText())
                .startsWith("go\n\n" + ContextAssembler.UNFINISHED_TURN_NOTE);
    }

    @Test
    void testAFinishedQuestionIsGivenWithTheToolsItUsed() {
        final List<AiChatMessage> history = unfinishedTurn("Fixed: Server-IP is left out when it is '-'.");

        final List<ChatMessage> messages = assembleFor(history);

        assertThat(ContextAssembler.unfinishedTurnId(history, CompactionRecord.NONE)).isZero();
        assertThat(messages).hasSize(5);
        assertThat(((UserMessage) messages.get(1)).singleText())
                .startsWith("fix the '-' in Server-IP\n\n[Tools you used to answer this:");
        assertThat(((UserMessage) messages.getLast()).singleText())
                .doesNotContain(ContextAssembler.UNFINISHED_TURN_NOTE);
    }

    @Test
    void testAQuestionStoppedAtTheStepLimitIsUnfinished() {
        final List<AiChatMessage> history = new java.util.ArrayList<>(unfinishedTurn("Done so far: the XSLT read."));
        history.add(history.size() - 1, new AiChatMessage(7, 1, 0L, AiMessageType.WARNING, null,
                "Stopped after 50" + McpAgentChat.STEP_LIMIT_WARNING_END, 1, null));

        assertThat(ContextAssembler.unfinishedTurnId(history, CompactionRecord.NONE)).isEqualTo(1);
    }

    @Test
    void testAnUnfinishedQuestionCompactedIsLeftToItsDigest() {
        final List<AiChatMessage> history = unfinishedTurn("Let me rebuild the translation.");

        assertThat(ContextAssembler.unfinishedTurnId(history, CompactionRecord.NONE)).isEqualTo(1);
        assertThat(ContextAssembler.unfinishedTurnId(history, CompactionRecord.NONE.withDigestsUpTo(1))).isZero();
        // Only the question before the latest one counts.
        assertThat(ContextAssembler.unfinishedTurnId(history.subList(0, history.size() - 1), CompactionRecord.NONE))
                .isZero();
    }

    // A question with one tool call and a message the user added, answered with the reply given, then "go".
    private static List<AiChatMessage> unfinishedTurn(final String reply) {
        return List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, null, "fix the '-' in Server-IP", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.TOOL_CALL, null, JsonUtil.writeValueAsString(
                        new ToolCallRecord("a", "read_file", "{}", "Reading the generated XSLT."), false), 1, null),
                new AiChatMessage(3, 1, 0L, AiMessageType.TOOL_RESULT, null, JsonUtil.writeValueAsString(
                        new ToolResultRecord("a", "read_file", false, "mcp:data('Server-IP', ...)", null, 2, 1, null),
                        false), 1, null),
                new AiChatMessage(4, 1, 0L, AiMessageType.STEER_MESSAGE, null, "Connect events too", 1, null),
                new AiChatMessage(5, 1, 0L, AiMessageType.AI_RESPONSE, null, reply, 1, null),
                new AiChatMessage(10, 1, 0L, AiMessageType.USER_MESSAGE, null, "go", 10, null));
    }

    private static List<ChatMessage> assembleFor(final List<AiChatMessage> history) {
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), null, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), null, null, Mockito.mock(TabSnapshots.class));
        return assembler.assemble(new AskStroomAiRequest(null, null, null, "go"), 1, java.util.Map.of(), history,
                CompactionRecord.NONE, true);
    }

    private static AiChatMessage message(final int id, final AiMessageType type, final String text) {
        return new AiChatMessage(id, 1, 0L, type, null, text, id < 10
                ? 1
                : 10, null);
    }

    private static AiChatMessage message(final int id, final AiMessageType type, final Object record) {
        return new AiChatMessage(id, 1, 0L, type, null, JsonUtil.writeValueAsString(record, false), 1, null);
    }

    @Test
    void estimatingUsageWhileARunWorksTakesLittleMemory() {
        // Seen on a preprod node (2026-12-09): the chat's poll, every second while a run works, estimated the usage
        // from every message of the chat, reading every tool result of the answered questions in full to write
        // their one-line records, and the node ran out of memory. Ten answered questions of ten 200 KB results each.
        final List<AiChatMessage> history = new ArrayList<>();
        final String text = "x".repeat(200 * 1024);
        int id = 1;
        for (int turn = 1; turn <= 11; turn++) {
            history.add(new AiChatMessage(id++, 1, turn * 1_000L, AiMessageType.USER_MESSAGE, null, "q", turn, 1));
            for (int call = 0; call < 10 && turn <= 10; call++) {
                final String callId = "c" + turn + "_" + call;
                history.add(new AiChatMessage(id++, 1, turn * 1_000L, AiMessageType.TOOL_CALL, null,
                        JsonUtil.writeValueAsString(new ToolCallRecord(callId, "fetch_events", "{}", null), false),
                        turn, 10));
                history.add(new AiChatMessage(id++, 1, turn * 1_000L, AiMessageType.TOOL_RESULT, null,
                        JsonUtil.writeValueAsString(new ToolResultRecord(callId, "fetch_events", false, text, null,
                                text.length(), 1, null), false), turn, text.length() / 4));
            }
            if (turn <= 10) {
                history.add(new AiChatMessage(id++, 1, turn * 1_000L, AiMessageType.AI_RESPONSE, null, "a", turn, 1));
            }
        }
        final AiDao aiDao = Mockito.mock(AiDao.class);
        final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
        StoredChats.stub(aiDao, 1, history);
        Mockito.when(tracker.getCorrection(1)).thenReturn(java.util.Optional.empty());
        Mockito.when(tracker.getLastCall(1)).thenReturn(java.util.Optional.empty());
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), aiDao, Mockito.mock(AiWorkspaceDao.class), tracker,
                null, null);
        final long whenFirstEstimated = assembler.estimateUsage(1).getUsedTokens();
        // The first estimate reads each answered question's calls and results, a question at a time, never the
        // whole chat in full.
        Mockito.verify(aiDao, Mockito.never()).getMessages(1);
        Mockito.verify(aiDao, Mockito.times(10)).getMessagesById(Mockito.eq(1),
                Mockito.argThat(ids -> ids.size() == 20));

        Mockito.clearInvocations(aiDao);
        final ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        final long before = threads.getCurrentThreadAllocatedBytes();
        final long whenEstimatedAgain = assembler.estimateUsage(1).getUsedTokens();
        assertThat(threads.getCurrentThreadAllocatedBytes() - before)
                .as("bytes one estimate allocated")
                .isLessThan(8L * 1024 * 1024);
        // Later estimates read no message's text, as what the answered questions' records take is kept.
        Mockito.verify(aiDao, Mockito.never()).getMessagesById(Mockito.anyInt(), Mockito.any());
        assertThat(whenEstimatedAgain).isEqualTo(whenFirstEstimated);

        // A question changed (ChatCompactor.onTurnChanged) is read again.
        assembler.forgetTurn(1, 1);
        assertThat(assembler.estimateUsage(1).getUsedTokens()).isEqualTo(whenFirstEstimated);
        Mockito.verify(aiDao, Mockito.times(1)).getMessagesById(Mockito.anyInt(), Mockito.any());
    }

    @Test
    void estimatesRepresentativeChatsAsBefore() {
        // The figures the estimate gave when it read every message of the chat in full (2026-12-09), kept so that
        // reading less of the chat gives the same estimate: compaction (a stale one after it, a summary, a stored
        // digest and one built), attached tables, answered turns and a running one.
        final List<AiChatMessage> running = representativeChat(false);
        final stroom.ai.shared.AiContextUsage whileRunning = estimateOf(running, false);
        assertThat(withoutSystemPrompt(whileRunning)).isEqualTo(expectedParts(111L, 2_540L));
        assertThat(whileRunning.getUsedTokens()).isEqualTo(Math.round(sum(whileRunning) * 1.25));
        // What the model reported for its latest call, and the result stored since.
        assertThat(estimateOf(running, true).getUsedTokens()).isEqualTo(9_522L);

        final List<AiChatMessage> answered = representativeChat(true);
        final stroom.ai.shared.AiContextUsage onceAnswered = estimateOf(answered, false);
        assertThat(withoutSystemPrompt(onceAnswered)).isEqualTo(expectedParts(178L, 0L));
        assertThat(onceAnswered.getUsedTokens()).isEqualTo(Math.round(sum(onceAnswered) * 1.25));
        assertThat(estimateOf(answered, true).getUsedTokens()).isEqualTo(onceAnswered.getUsedTokens());
    }

    // The system prompt's part changes whenever the prompt is reworded, so is left out.
    private static java.util.Map<String, Long> withoutSystemPrompt(final stroom.ai.shared.AiContextUsage usage) {
        final java.util.Map<String, Long> parts = new java.util.HashMap<>(usage.getParts());
        parts.remove(ContextAssembler.PART_SYSTEM_PROMPT);
        return parts;
    }

    private static long sum(final stroom.ai.shared.AiContextUsage usage) {
        return usage.getParts().values().stream().mapToLong(Long::longValue).sum();
    }

    private static java.util.Map<String, Long> expectedParts(final long conversation, final long toolResults) {
        return java.util.Map.of(
                ContextAssembler.PART_TOOL_DEFINITIONS, 120L,
                ContextAssembler.PART_SERVER_INSTRUCTIONS, 30L,
                ContextAssembler.PART_MEMORY, 0L,
                ContextAssembler.PART_EARLIER_TURNS, 412L,
                ContextAssembler.PART_CONVERSATION, conversation,
                ContextAssembler.PART_ATTACHMENTS, 1_225L,
                ContextAssembler.PART_TOOL_RESULTS, toolResults);
    }

    // The estimate of a chat, with a model call measured since its latest question was asked, or none.
    private static stroom.ai.shared.AiContextUsage estimateOf(final List<AiChatMessage> history,
                                                             final boolean measured) {
        final stroom.ai.api.AiService aiService = Mockito.mock(stroom.ai.api.AiService.class);
        final AiDao aiDao = Mockito.mock(AiDao.class);
        final AiWorkspaceDao workspaceDao = Mockito.mock(AiWorkspaceDao.class);
        final ContextUsageTracker tracker = Mockito.mock(ContextUsageTracker.class);
        StoredChats.stub(aiDao, 1, history);
        Mockito.when(workspaceDao.getSize(50)).thenReturn(4_000L);
        Mockito.when(workspaceDao.getSize(60)).thenReturn(30_000L);
        Mockito.when(workspaceDao.findFile(1, "/attachments/60.profile.md")).thenReturn(java.util.Optional.of(61));
        Mockito.when(workspaceDao.getSize(61)).thenReturn(900L);
        Mockito.when(tracker.getToolDefinitionTokens(1)).thenReturn(120);
        Mockito.when(tracker.getServerInstructionTokens(1)).thenReturn(30);
        Mockito.when(tracker.getCorrection(1)).thenReturn(java.util.Optional.of(1.25));
        Mockito.when(tracker.getLastCall(1)).thenReturn(measured
                ? java.util.Optional.of(new ContextUsageTracker.MeasuredCall(7_000, 2_850L))
                : java.util.Optional.empty());
        Mockito.when(aiDao.getUsage(1)).thenReturn(new AiDao.ChatUsage("m", 200_000, null, 0, 0));
        return new ContextAssembler(() -> null, AiConfig::new, null, aiService, aiDao, workspaceDao, tracker, null,
                null).estimateUsage(1);
    }

    // A chat of five turns: the first two compacted (the first in a summary, the second as a digest built from it,
    // as none is stored), a third compacted as its stored digest, a fourth answered in full, and a fifth being
    // answered (or answered, if asked). A compaction made later was marked stale, so the earlier one is in use.
    private static List<AiChatMessage> representativeChat(final boolean lastAnswered) {
        final List<AiChatMessage> history = new ArrayList<>();
        final String table = "| Column | Type |\n| User | text |";
        history.add(new AiChatMessage(1, 1, 100L, AiMessageType.ATTACHMENT, 50, table, 0, null));
        // Turn 2: in the summary.
        history.add(new AiChatMessage(2, 1, 200L, AiMessageType.USER_MESSAGE, null, "Which feeds failed?", 2, 5));
        history.add(toolCall(3, 2, "c1", "find_feeds", "{\"status\":\"failed\"}"));
        history.add(toolResult(4, 2, "c1", "find_feeds", "FEED_A\nFEED_B\n".repeat(40), null));
        history.add(new AiChatMessage(5, 1, 500L, AiMessageType.AI_RESPONSE, null, "FEED_A and FEED_B.", 2, 4));
        history.add(new AiChatMessage(6, 1, 600L, AiMessageType.TURN_DIGEST, null, "Turn 2:\n- Question: feeds", 2,
                6));
        // Turn 7: a digest built when needed, as none is stored.
        history.add(new AiChatMessage(7, 1, 700L, AiMessageType.USER_MESSAGE, null, "Why did FEED_A fail? "
                                                                                      + "x".repeat(700), 7, 180));
        history.add(new AiChatMessage(8, 1, 800L, AiMessageType.STEER_MESSAGE, null, "Look at today only", 7, 4));
        history.add(toolCall(9, 7, "c2", "fetch_events", "{\"feed\":\"FEED_A\",\"query\":\""
                                                         + "y".repeat(300) + "\"}"));
        history.add(toolResult(10, 7, "c2", "fetch_events", "z".repeat(5_000), "/results/c2.txt"));
        history.add(toolCall(11, 7, "c3", "read_file", "{}"));
        history.add(toolResult(12, 7, "c3", "read_file", "line one\nline two", null));
        history.add(new AiChatMessage(13, 1, 1_300L, AiMessageType.AI_RESPONSE, null,
                "It failed as its pipeline was missing.\n\nMore detail follows.", 7, 15));
        // Turn 14: compacted as its stored digest.
        history.add(new AiChatMessage(14, 1, 1_400L, AiMessageType.USER_MESSAGE, null, "Fix it", 14, 2));
        history.add(toolCall(15, 14, "c4", "update_pipeline", "{\"name\":\"P\"}"));
        history.add(toolResult(16, 14, "c4", "update_pipeline", "Done", null));
        history.add(new AiChatMessage(17, 1, 1_700L, AiMessageType.AI_RESPONSE, null, "Fixed.", 14, 2));
        history.add(new AiChatMessage(18, 1, 1_800L, AiMessageType.TURN_DIGEST, null,
                "Turn 14:\n- Question: Fix it\n- Tool update_pipeline -> Done\n- Answer (start): Fixed.", 14, 20));
        history.add(compaction(19, 14, new CompactionRecord(14, 2, "The user asked which feeds failed.", 9_000,
                2_000, 9, false, false, false)));
        // Turn 20: answered, so sent with a one-line record of each call. The question is from before token
        // counts were stored.
        history.add(new AiChatMessage(20, 1, 2_000L, AiMessageType.USER_MESSAGE, null, "Check it again "
                                                                                       + "w".repeat(97), 20, null));
        history.add(toolCall(21, 20, "c5", "fetch_events", "{\"feed\":\"FEED_A\"}"));
        history.add(toolResult(22, 20, "c5", "fetch_events", "row\t1\n".repeat(3_000), null));
        history.add(toolCall(23, 20, "c6", "fetch_events", "{\"feed\":\"FEED_B\"}"));
        history.add(new AiChatMessage(24, 1, 2_400L, AiMessageType.AI_RESPONSE, null, "All good now.", 20, 3));
        history.add(compaction(25, 20, new CompactionRecord(20, 14, "Stale", 9_000, 2_000, 9, false, false, true)));
        // Turn 27: being answered, with a large table attached for it.
        history.add(new AiChatMessage(26, 1, 2_600L, AiMessageType.ATTACHMENT, 60, table, 20, null));
        history.add(new AiChatMessage(27, 1, 2_700L, AiMessageType.USER_MESSAGE, null, "Summarise the table", 27,
                5));
        history.add(toolCall(28, 27, "c7", "query_table", "{\"sql\":\"select *\"}"));
        history.add(toolResult(29, 27, "c7", "query_table", "a,b\n".repeat(2_000), null));
        history.add(new AiChatMessage(30, 1, 3_000L, AiMessageType.THINKING, null, "Thinking...", 27, 3));
        if (lastAnswered) {
            history.add(new AiChatMessage(31, 1, 3_100L, AiMessageType.AI_RESPONSE, null, "It holds rows.", 27,
                    4));
        }
        return history;
    }

    private static AiChatMessage toolCall(final int id,
                                          final int turnId,
                                          final String callId,
                                          final String tool,
                                          final String arguments) {
        final String text = JsonUtil.writeValueAsString(new ToolCallRecord(callId, tool, arguments, null), false);
        return new AiChatMessage(id, 1, id * 100L, AiMessageType.TOOL_CALL, null, text, turnId, text.length() / 4);
    }

    private static AiChatMessage toolResult(final int id,
                                            final int turnId,
                                            final String callId,
                                            final String tool,
                                            final String result,
                                            final String path) {
        final String text = JsonUtil.writeValueAsString(new ToolResultRecord(callId, tool, false, result, path,
                result.length(), 1, null), false);
        return new AiChatMessage(id, 1, id * 100L, AiMessageType.TOOL_RESULT, null, text, turnId, text.length() / 4);
    }

    private static AiChatMessage compaction(final int id, final int turnId, final CompactionRecord record) {
        final String text = JsonUtil.writeValueAsString(record, false);
        return new AiChatMessage(id, 1, id * 100L, AiMessageType.COMPACTION_SUMMARY, null, text, turnId,
                text.length() / 4);
    }

    @Test
    void attachedTablesWithEventIdsMentionTheEventTools() {
        assertThat(ContextAssembler.eventsNote("| Column | Type |\n| User | text |\n| StreamId | number |\n"
                                               + "| EventId | number |"))
                .contains("fetch_events")
                .contains("search_events");
        // A grouped table has no event ids.
        assertThat(ContextAssembler.eventsNote("| Column | Type |\n| User | text |\n| Count | number |")).isEmpty();
    }


    @Test
    void testMemoryIsKeptWhenEarlierTurnsAreCompacted() {
        // The chat's memory is in the system prompt, read afresh each time, so compacting the turns it was
        // written in loses none of it.
        final stroom.ai.impl.memory.AiMemoryService memoryService =
                Mockito.mock(stroom.ai.impl.memory.AiMemoryService.class);
        final String memory = "## Memory\n\n### This chat's memory\n\n/memories/session/notes.md:\n42 errors on fw1";
        Mockito.when(memoryService.preload(1, true)).thenReturn(memory);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), null, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), memoryService, null);
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.USER_MESSAGE, null, "q1", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.AI_RESPONSE, null, "a1", 1, null),
                new AiChatMessage(3, 1, 0L, AiMessageType.USER_MESSAGE, null, "q2", 2, null));

        final List<ChatMessage> messages = assembler.assemble(new AskStroomAiRequest(null, null, null, "q2"), 1,
                java.util.Map.of(), history, new CompactionRecord(1, 1, "Summary", 0, 0, 0, false, false, false),
                true);

        assertThat(((SystemMessage) messages.getFirst()).text()).endsWith(memory);
        assertThat(messages).filteredOn(UserMessage.class::isInstance)
                .extracting(message -> ((UserMessage) message).singleText())
                .noneMatch(text -> text.equals("q1"));
    }

    @Test
    void testAReferencedDocumentsNoteSurvivesCompaction() {
        final DocRef dictionary = new DocRef("Dictionary", "dict-uuid", "Malicious IPs");
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        Mockito.when(documentAccess.canView(dictionary)).thenReturn(true);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), null, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), null,
                new DocumentReferences(Mockito.mock(stroom.ai.api.AiService.class), documentAccess));
        final AiChatAttachment reference = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.DOCUMENT, "Dictionary 'Malicious IPs'", null, false, null, dictionary,
                "/Security/Lookups");
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.ATTACHMENT, 50, "Dictionary 'Malicious IPs'", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.USER_MESSAGE, null, "q1", 1, null),
                new AiChatMessage(3, 1, 0L, AiMessageType.AI_RESPONSE, null, "a1", 1, null),
                new AiChatMessage(4, 1, 0L, AiMessageType.USER_MESSAGE, null, "q2", 2, null));

        // The turn it was attached in is compacted.
        final List<ChatMessage> messages = assembler.assemble(new AskStroomAiRequest(null, null, null, "q2"), 1,
                java.util.Map.of(50, reference), history,
                new CompactionRecord(1, 1, "Summary", 0, 0, 0, false, false, false), true);

        assertThat(messages).filteredOn(UserMessage.class::isInstance)
                .extracting(message -> ((UserMessage) message).singleText())
                .contains("[Referenced document: Dictionary 'Malicious IPs' (uuid dict-uuid, /Security/Lookups). "
                          + "Use document_info, read_document or document_documentation with its uuid to see it.]")
                .noneMatch(text -> text.equals("q1"));
    }

    @Test
    void testAReferencedDocumentTheUserCanNoLongerViewIsSaidToBeGone() {
        final DocRef dictionary = new DocRef("Dictionary", "dict-uuid", "Malicious IPs");
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        Mockito.when(documentAccess.canView(dictionary)).thenReturn(false);
        final ContextAssembler assembler = new ContextAssembler(() -> null, AiConfig::new, null,
                Mockito.mock(stroom.ai.api.AiService.class), null, Mockito.mock(AiWorkspaceDao.class),
                Mockito.mock(ContextUsageTracker.class), null,
                new DocumentReferences(Mockito.mock(stroom.ai.api.AiService.class), documentAccess));
        final AiChatAttachment reference = new AiChatAttachment(50, 1, 0L, 0L, AiAttachmentStatus.READY,
                AiAttachmentType.DOCUMENT, "Dictionary 'Malicious IPs'", null, false, null, dictionary,
                "/Security/Lookups");
        final List<AiChatMessage> history = List.of(
                new AiChatMessage(1, 1, 0L, AiMessageType.ATTACHMENT, 50, "Dictionary 'Malicious IPs'", 1, null),
                new AiChatMessage(2, 1, 0L, AiMessageType.USER_MESSAGE, null, "q", 1, null));

        final List<ChatMessage> messages = assembler.assemble(new AskStroomAiRequest(null, null, null, "q"), 1,
                java.util.Map.of(50, reference), history, CompactionRecord.NONE, true);

        assertThat(((UserMessage) messages.get(1)).singleText())
                .contains("The referenced document Dictionary 'Malicious IPs' is no longer available")
                .doesNotContain("dict-uuid")
                .doesNotContain("/Security/Lookups");
    }

    @Test
    void theModelIsPointedToTheJoinsGuideForJoinsAndOrderedQuestions() {
        // Seen in acceptance runs on a small model: "a USB device connected, then a file copied to it within 10
        // minutes" answered by joining esql_query results by hand, and wrongly; and in eval cases 71 to 74. One line
        // points to the guide, which holds the facts (the user, 2026-11-21).
        assertThat(ContextAssembler.TOOL_GUIDANCE)
                .contains("- Combining data from two places, or \"X, then Y, within N\": get_instructions "
                          + "guide=joins (StroomQL joins, sequence_query in the sequences group; a user's activity "
                          + "over time: activity_timeline in the timelines group); let Stroom match over all the "
                          + "rows, never by reading them.\n")
                .doesNotContain("For \"X, then Y\" questions");
    }

    @Test
    void theGuidanceOnAToolTheChatIsntOfferedIsLeftOut() {
        // Seen as a risk: without a data source the chat isn't offered sequence_query, and the guidance mustn't send
        // the model to it.
        final String prompt = "system\n\n" + ContextAssembler.TOOL_GUIDANCE;

        assertThat(ContextAssembler.withoutGuidanceForToolsNotOffered(prompt, name -> true)).isEqualTo(prompt);
        final String without = ContextAssembler.withoutGuidanceForToolsNotOffered(prompt,
                name -> !ContextAssembler.SEQUENCE_TOOL.equals(name));
        // The pointer to the joins guide stays, without the tool.
        assertThat(without).doesNotContain("sequence_query").doesNotContain("sequences")
                .isEqualTo(prompt.replace(ContextAssembler.SEQUENCE_GUIDANCE, ""))
                .contains("get_instructions guide=joins (StroomQL joins; a user's activity over time: "
                          + "activity_timeline in the timelines group); let Stroom match");
        assertThat(ContextAssembler.withoutGuidanceForToolsNotOffered(null, name -> false)).isNull();
        // activity_timeline too, as the /mcp server instructions name it: left out for a chat not offered it.
        final String withoutTimeline = ContextAssembler.withoutGuidanceForToolsNotOffered(prompt,
                name -> !ContextAssembler.TIMELINE_TOOL.equals(name));
        assertThat(withoutTimeline).doesNotContain("activity_timeline").doesNotContain("timelines group")
                .isEqualTo(prompt.replace(ContextAssembler.TIMELINE_GUIDANCE, ""))
                .contains("(StroomQL joins, sequence_query in the sequences group); let Stroom match");
        assertThat(ContextAssembler.withoutGuidanceForToolsNotOffered(prompt, name -> false))
                .contains("get_instructions guide=joins (StroomQL joins); let Stroom match");
    }

    @Test
    void theModelIsToldToAskWhichDataSourceAndWhetherToRunOrCreateAQuery() {
        assertThat(ContextAssembler.TOOL_GUIDANCE)
                .contains("Never choose a data source for the user")
                .contains("ask them which to use with ask_user, one option for each")
                .contains("run a search and give them the results (run_stroomql), or to set up a Query document "
                          + "they can run themselves (propose_query)")
                .contains("in the same ask_user call");
    }

    @Test
    void theModelIsToldThatQuestionsBelongInAskUserOrItsAnswerNotAlongsideToolCalls() {
        // What the model writes alongside tool calls is shown in the chat, but a question there goes unanswered
        // while it carries on calling tools.
        assertThat(ContextAssembler.TOOL_GUIDANCE)
                .contains("What you write alongside tool calls is shown in the chat as you work")
                .doesNotContain("folded away")
                .contains("with ask_user, or in your answer at the end of the turn, and then wait for them")
                .contains("Never ask a question and carry on calling tools in the same turn");
    }

    @Test
    void theModelIsToldThatABuildGoesOnThroughItsNextStepsWithoutAsking() {
        // Seen in Ask Stroom AI: an onboarding stopped after each stage to ask "Shall I write the documentation
        // now?", taking each next step as a change the user hadn't asked for.
        assertThat(ContextAssembler.TOOL_GUIDANCE)
                .contains("A request to onboard a source or to build or change a pipeline asks for every step its "
                          + "build's `next` gives: go on to each without asking first")
                .contains("end your turn only for what is the user's");
    }

    @Test
    void theModelIsToldToLookIntoEveryWarning() {
        // Seen in Ask Stroom AI: processing's warning that characters not valid in XML were removed went unread.
        assertThat(ContextAssembler.TOOL_GUIDANCE)
                .contains("Look into every warning or error a result reports")
                .contains("fix its cause, or tell the user what it is and why it stays. Never pass over one.");
    }
}
