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

package stroom.ai.shared;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The chat's chart markers: each put back as its chart's Mermaid block, one whose chart isn't known as a short note,
/// and anything else left as it is.
class TestAiChartMarkers {

    private static final String CHART = """
            gantt
                title Activity of alice (times in UTC)
                dateFormat YYYY-MM-DD HH:mm:ss
                section host-1
                Word :2026-11-23 09:00:00, 2026-11-23 10:00:00
            """;

    @Test
    void aMarkerIsReplacedByItsChartAsAMermaidBlockOnLinesOfItsOwn() {
        final String answer = "Here is alice's day.\n\n" + AiChartMarkers.marker("ab12cd34ef56") + "\n\nWord "
                              + "took the morning.";

        final String expanded = AiChartMarkers.expand(answer, Map.of("ab12cd34ef56", CHART)::get);

        assertThat(expanded).isEqualTo("Here is alice's day.\n\n\n\n```mermaid\n" + CHART + "```\n\n\n\nWord took "
                                       + "the morning.");
        // The block reads as the chat's parser reads a block the model wrote.
        final String block = expanded.substring(expanded.indexOf("```mermaid\n") + 11,
                expanded.lastIndexOf("```"));
        assertThat(MermaidGanttParser.parse(block).taskCount()).isEqualTo(1);
    }

    @Test
    void aMarkerWrittenAsCodeOrInASentenceIsReplacedTooEachOfSeveral() {
        final Map<String, String> charts = Map.of("one", CHART, "two", "gantt\n    title Two");

        final String expanded = AiChartMarkers.expand("First `[chart:one]` then [chart:two].", charts::get);

        assertThat(expanded).isEqualTo("First \n\n```mermaid\n" + CHART + "```\n\n then \n\n```mermaid\ngantt\n"
                                       + "    title Two\n```\n\n.");
    }

    @Test
    void aMarkerWhoseChartIsntKnownIsANoteNeverTheRawMarker() {
        assertThat(AiChartMarkers.expand("See:\n\n[chart:gone]\n", id -> null))
                .isEqualTo("See:\n\n" + AiChartMarkers.NOT_AVAILABLE + "\n");
    }

    @Test
    void textThatIsntAMarkerIsLeftAsItIs() {
        final Map<String, String> charts = Map.of("one", CHART);

        assertThat(AiChartMarkers.expand(null, charts::get)).isNull();
        assertThat(AiChartMarkers.expand("No chart here.", charts::get)).isEqualTo("No chart here.");
        // An empty id, one with other characters, or one not closed.
        assertThat(AiChartMarkers.expand("[chart:] [chart:a b] [chart:one", charts::get))
                .isEqualTo("[chart:] [chart:a b] [chart:one");
        // An id longer than any is.
        final String tooLong = "[chart:" + "a".repeat(AiChartMarkers.MAX_ID_LENGTH + 1) + "]";
        assertThat(AiChartMarkers.expand(tooLong, charts::get)).isEqualTo(tooLong);
        assertThat(AiChartMarkers.hasMarker("[chart:one]")).isTrue();
        assertThat(AiChartMarkers.hasMarker("a chart")).isFalse();
    }

    @Test
    void aChartWithBackticksInItIsFencedLongerThanAnyOfThem() {
        final String chart = "gantt\n    %% about ```odd``` | 2 |  |\n";

        assertThat(AiChartMarkers.expand("[chart:x]", Map.of("x", chart)::get))
                .isEqualTo("\n\n````mermaid\n" + chart + "````\n\n");
    }
}
