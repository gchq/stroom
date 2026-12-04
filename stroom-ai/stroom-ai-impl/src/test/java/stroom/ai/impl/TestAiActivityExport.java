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

import stroom.ai.impl.downloads.DownloadFile;
import stroom.ai.impl.downloads.DownloadKind;
import stroom.ai.impl.downloads.DownloadOffer;
import stroom.ai.impl.downloads.DownloadOffers;
import stroom.ai.shared.AiChartMarkers;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiDownloadMarkers;
import stroom.ai.shared.AiMessageType;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestAiActivityExport {

    @Test
    void thinkingIsWrittenAsItsText() {
        final String json = JsonUtil.writeValueAsString(new ThinkingRecord("Let me think.", 1200), false);

        assertThat(AiActivityExport.body(message(AiMessageType.THINKING, json))).isEqualTo("Let me think.");
        // Older reasoning was stored as plain text.
        assertThat(AiActivityExport.body(message(AiMessageType.THINKING, "Plain thoughts")))
                .isEqualTo("Plain thoughts");
    }

    @Test
    void toolCallsAndResultsShowTheToolAndItsArgumentsOrResult() {
        final String call = JsonUtil.writeValueAsString(
                new ToolCallRecord("1", "grep", "{\"pattern\":\"ERROR\"}", null), false);
        final String result = JsonUtil.writeValueAsString(
                new ToolResultRecord("1", "grep", true, "No such file", "/outputs/x.txt", 12, 30, null), false);

        assertThat(AiActivityExport.body(message(AiMessageType.TOOL_CALL, call)))
                .startsWith("`grep`")
                .contains("{\"pattern\":\"ERROR\"}");
        assertThat(AiActivityExport.body(message(AiMessageType.TOOL_RESULT, result)))
                .contains("`grep` (failed)")
                .contains("/outputs/x.txt")
                .contains("No such file");
    }

    @Test
    void textCannotEndTheFenceEarly() {
        final String result = JsonUtil.writeValueAsString(
                new ToolResultRecord("1", "read_file", false, "a\n~~~~~~~~\n# Not a heading", null,
                        30, 1, null), false);

        final String body = AiActivityExport.body(message(AiMessageType.TOOL_RESULT, result));

        // Only the opening and closing fences remain.
        assertThat(body.split("\n~~~~~~~~\n", -1)).hasSize(2);
        assertThat(body).endsWith("\n~~~~~~~~");
    }

    @Test
    void unreadableJsonIsWrittenAsItIs() {
        assertThat(AiActivityExport.body(message(AiMessageType.TOOL_CALL, "not json"))).contains("not json");
    }

    @Test
    void anAnswersChartMarkersAreDownloadedAsTheChartsTheChatDrewThere() {
        final String chart = "gantt\n    title Alice\n";
        final String result = JsonUtil.writeValueAsString(new ToolResultRecord("1", "gantt_chart", false,
                "Put [chart:abc] on a line of its own", null, 40, 1, null, Map.of("abc", chart)), false);
        final List<AiChatMessage> messages = List.of(message(AiMessageType.TOOL_RESULT, result),
                message(AiMessageType.TOOL_RESULT, JsonUtil.writeValueAsString(new ToolResultRecord("2", "grep",
                        false, "x", null, 1, 1, null), false)));

        final Map<String, String> charts = AiActivityExport.charts(messages);

        assertThat(charts).isEqualTo(Map.of("abc", chart));
        assertThat(AiActivityExport.answer("Alice's day:\n\n[chart:abc]\n\n[chart:gone]", charts))
                .isEqualTo("Alice's day:\n\n\n\n```mermaid\n" + chart + "```\n\n\n\n" + AiChartMarkers.NOT_AVAILABLE);
        // A record stored before charts were kept reads with none.
        assertThat(AiActivityExport.charts(List.of(message(AiMessageType.TOOL_RESULT,
                "{\"callId\":\"1\",\"tool\":\"x\",\"text\":\"\\\"charts\\\"\"}")))).isEmpty();
    }

    @Test
    void anAnswersDownloadOffersAreDownloadedAsAPlainListOfTheFilesNames() {
        final DownloadOffer offer = new DownloadOffer("ab12", 1, null, List.of(
                new DownloadFile("/outputs/q.md", "Event counts.csv", DownloadKind.TABLE, 10, 2L, null, "h", null),
                new DownloadFile("/outputs/f.md", "Findings.md", DownloadKind.DOCUMENT, 10, null, 1, "h", null)));
        final List<AiChatMessage> messages = List.of(message(AiMessageType.TOOL_RESULT,
                JsonUtil.writeValueAsString(new ToolResultRecord("1", "offer_downloads", false,
                        "Put [downloads:ab12] on a line of its own", null, 40, 1, null, null, offer), false)));

        final Map<String, List<String>> downloads = DownloadOffers.namesById(messages);

        assertThat(downloads).isEqualTo(Map.of("ab12", List.of("Event counts.csv", "Findings.md")));
        assertThat(AiActivityExport.answer("Here they are:\n\n[downloads:ab12]\n\n[downloads:gone]", Map.of(),
                downloads))
                .isEqualTo("Here they are:\n\n\n\nFiles offered for download:\n\n- Event counts.csv\n"
                           + "- Findings.md\n\n\n\n" + AiDownloadMarkers.NOT_AVAILABLE);
    }

    private static AiChatMessage message(final AiMessageType type, final String text) {
        return new AiChatMessage(1, 1, 0L, type, null, text, 1, null);
    }
}
