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
import stroom.ai.impl.FakeModelServer.Reply;
import stroom.ai.impl.tools.workspace.GanttChartTool;
import stroom.ai.shared.AiAgentMode;
import stroom.ai.shared.AiChartMarkers;
import stroom.ai.shared.AiChat;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiToolAccess;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGanttParser;
import stroom.docref.DocRef;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.test.AbstractAiIntegrationTest;
import stroom.util.json.JsonUtil;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/// gantt_chart end to end in Ask Stroom AI's chat: a table written to the chat's workspace, the dashboards group
/// turned on, and the table drawn as a Mermaid gantt block the chat's renderer reads, kept with the result, the model
/// given a marker of it to put in its answer, with only the chat model replaced by a scripted model server
/// ([FakeModelServer]).
class TestAskStroomAiGanttChart extends AbstractAiIntegrationTest {

    private static final String TABLE = "/outputs/sessions.csv";
    // Times in UTC; Canberra is 11 hours ahead in November.
    private static final String SESSIONS = """
            Start,End,Application,Host,start_ref,end_ref
            2026-11-22T22:00:00Z,2026-11-22T22:30:00Z,Outlook,ws-01,10:1,10:2
            2026-11-22T22:32:00Z,2026-11-22T22:40:00Z,Outlook,ws-01,10:3,10:4
            2026-11-22T22:45:00Z,,USB copy,ws-01,10:5,
            2026-11-22T23:00:00Z,2026-11-22T23:30:00Z,Chrome,ws-02,,
            """;

    @Inject
    private AskStroomAIService askStroomAIService;
    @Inject
    private AiService aiService;
    @Inject
    private OpenAIModelStore modelStore;
    @Inject
    private AiChatRunManager runManager;

    private FakeModelServer model;
    private UserRef user;

    @BeforeEach
    void setUp() throws IOException {
        model = FakeModelServer.start();
        user = administrator();
        toolPolicy("Everything", AiToolAccess.READ_WRITE, user);
    }

    @AfterEach
    void tearDown() {
        model.close();
    }

    @Test
    void aWorkspaceTableIsDrawnAsAGanttBlockTheChatCanReadTheModelGivenAMarkerOfIt() {
        final DocRef modelRef = asUser(user, this::fakeModel);
        final List<Reply> script = List.of(
                Reply.called("write_file", JsonUtil.writeValueAsString(Map.of("path", TABLE, "content", SESSIONS),
                        false)),
                Reply.called("activate_dashboards", "{}"),
                Reply.called("gantt_chart", JsonUtil.writeValueAsString(Map.of("path", TABLE,
                        "start", "Start", "end", "End", "label", "Application", "lane", "Host",
                        "title", "Window focus of alice", "time_zone", "Australia/Canberra"), false)));
        final AtomicInteger turn = new AtomicInteger();
        // The model puts the marker it was given in its answer, as it is told to.
        model.answeringAgentTurns(request -> {
            final int at = turn.getAndIncrement();
            return at < script.size()
                    ? script.get(at)
                    : Reply.answered("Here is alice's morning.\n\n" + markerIn(request) + "\n\nOutlook took most "
                                     + "of it.");
        });

        final AiChat chat = asUser(user, () -> askStroomAIService.createChat());
        asUser(user, () -> askStroomAIService.askStroomAi(new AskStroomAiRequest(chat,
                AskStroomAiConfig.builder().modelRef(modelRef).build(), null,
                "Show me a timeline of alice's window focus", AiAgentMode.AGENT)));
        final List<AiChatMessage> messages = asUser(user, () -> answered(chat.getId(), 1));

        final ToolResultRecord written = result(messages, "write_file");
        assertThat(written.error()).as(written.text()).isFalse();
        final ToolResultRecord chart = result(messages, "gantt_chart");
        assertThat(chart.error()).as(chart.text()).isFalse();
        // Chat 197: the model is given a marker of the chart, not its block to retype; the block is kept with the
        // result, for the chat to draw where the model puts the marker.
        assertThat(chart.charts()).hasSize(1);
        final String id = chart.charts().keySet().iterator().next();
        final String marker = AiChartMarkers.marker(id);
        assertThat(chart.text())
                .startsWith("Put " + marker + GanttChartTool.PLACE_MARKER)
                .contains("3 bar(s) and 0 marker(s) in 2 section(s), from 4 row(s) of " + TABLE,
                        "- Merged 1 bar(s) into the bar before of the same label in the same lane")
                .doesNotContain("```", "section ws-01")
                .endsWith("never a chat chart that approximates it.");
        final String block = chart.charts().get(id);
        // The title gives the rows' range of time and the zone's offset (decided by the user 2026-11-29).
        assertThat(block).contains("title Window focus of alice (2026-11-23 09:00 – 2026-11-23 10:30 (GMT +11:00))",
                "section ws-01",
                "Outlook :2026-11-23 09:00:00, 2026-11-23 09:40:00",
                "USB copy :active, 2026-11-23 09:45:00, 2026-11-23 10:30:00",
                "section ws-02",
                "Chrome :2026-11-23 10:00:00, 2026-11-23 10:30:00");
        // The events in Stroom each bar starts and ends at, for the chat to open: a merged bar's first start and
        // last end, an open one's start alone, none for a row naming none.
        assertThat(block).contains("""
                    Outlook :2026-11-23 09:00:00, 2026-11-23 09:40:00
                    %% refs 10:1 | 10:4
                    USB copy :active, 2026-11-23 09:45:00, 2026-11-23 10:30:00
                    %% refs 10:5 |
                """).contains("""
                    Chrome :2026-11-23 10:00:00, 2026-11-23 10:30:00
                """).doesNotContain("%% refs |");
        // The block reads under the parser the chat draws it with.
        final MermaidGantt gantt = MermaidGanttParser.parse(block);
        assertThat(gantt.taskCount()).isEqualTo(3);

        // The model was given the marker, never the block; its answer, as stored, holds the marker.
        final String toModel = JsonUtil.writeValueAsString(model.agentRequests().getLast().get("messages"), false);
        assertThat(toModel).contains(marker).doesNotContain("```mermaid", "section ws-01");
        final String answer = messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.AI_RESPONSE)
                .findFirst().orElseThrow().getMessage();
        assertThat(answer).contains(marker).doesNotContain("```");
        // The chart is drawn from the stored result where the marker is (as the chat, and a download, put it back).
        assertThat(AiActivityExport.answer(answer, AiActivityExport.charts(messages)))
                .contains("Here is alice's morning.", "```mermaid\n" + block + "```", "Outlook took most of it.")
                .doesNotContain(marker);

        // A later question doesn't carry the block either: only the marker, in the answer and the result.
        asUser(user, () -> askStroomAIService.askStroomAi(new AskStroomAiRequest(chat,
                AskStroomAiConfig.builder().modelRef(modelRef).build(), null, "And which was longest?",
                AiAgentMode.AGENT)));
        asUser(user, () -> answered(chat.getId(), 2));
        final String later = JsonUtil.writeValueAsString(model.agentRequests().getLast().get("messages"), false);
        assertThat(later).contains("And which was longest?", marker).doesNotContain("```mermaid", "section ws-01");

        // The model was offered the dashboards group's tool once the group was turned on, not before.
        final List<Map<String, Object>> turns = model.agentRequests();
        assertThat(JsonUtil.writeValueAsString(turns.getFirst().get("tools"), false))
                .contains("activate_dashboards")
                .doesNotContain("\"gantt_chart\"");
        assertThat(JsonUtil.writeValueAsString(turns.get(2).get("tools"), false)).contains("gantt_chart");
    }

    // The last chart marker the model was given in a request.
    private static String markerIn(final Map<String, Object> request) {
        final String sent = JsonUtil.writeValueAsString(request.get("messages"), false);
        final int at = sent.lastIndexOf(AiChartMarkers.PREFIX);
        assertThat(at).as("no marker in %s", sent).isNotNegative();
        return sent.substring(at, sent.indexOf(AiChartMarkers.SUFFIX, at) + 1);
    }

    private static ToolResultRecord result(final List<AiChatMessage> messages, final String tool) {
        return messages.stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_RESULT)
                .map(message -> JsonUtil.readValue(message.getMessage(), ToolResultRecord.class))
                .filter(record -> tool.equals(record.tool()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No result of " + tool));
    }

    // A model doc pointing at the fake model server, with tools turned on.
    private DocRef fakeModel() {
        final DocRef ref = modelStore.createDocument("Fake model");
        final OpenAIModelDoc doc = modelStore.readDocument(ref).copy()
                .baseUrl(model.baseUrl())
                .apiKey("key")
                .modelId("fake")
                .toolsEnabled(true)
                .build();
        modelStore.writeDocument(doc);
        return ref;
    }

    // The chat's messages once the run has given that many answers (or failed) and has ended, so that nothing it
    // does is left to happen once the test's database has gone.
    private List<AiChatMessage> answered(final int chatId, final int answers) {
        final Instant until = Instant.now().plus(Duration.ofMinutes(2));
        while (Instant.now().isBefore(until)) {
            final List<AiChatMessage> messages = aiService.getMessages(chatId);
            final List<AiChatMessage> ends = messages.stream()
                    .filter(message -> message.getMessageType() == AiMessageType.AI_RESPONSE
                                       || message.getMessageType() == AiMessageType.ERROR)
                    .toList();
            if (ends.size() >= answers && !runManager.isRunningHere(chatId)) {
                assertThat(ends).as("The run failed: %s", ends).allSatisfy(end ->
                        assertThat(end.getMessageType()).isEqualTo(AiMessageType.AI_RESPONSE));
                return messages;
            }
            try {
                Thread.sleep(100);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("The chat wasn't answered in time");
    }
}
