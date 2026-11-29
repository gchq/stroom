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

package stroom.ai.client;

import stroom.ai.shared.MermaidGanttParser;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// An answer copied as Markdown: each chart with levels at the level it is drawn at, written as a gantt block that
/// reads back; anything else as it is.
class TestAiChartCopies {

    private static final String CHART = """
            gantt
                dateFormat YYYY-MM-DD HH:mm:ss
                section 2026-11-23 Mon
                Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                %% events Logon-User |
                %% refs 10:1 |
                %% level 1 | | activity
                Searching :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                %% level 2 | a1 | theme
                Word :s1, 2026-11-23 09:10:00, 2026-11-23 09:12:00
                %% events Open-File | Close-File
                %% refs 10:2 | 10:7
                %% level 3 | m1 | pair
            """;
    private static final String ACTIVITIES = """
            gantt
                dateFormat YYYY-MM-DD HH:mm:ss
                section 2026-11-23 Mon
                Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                %% events Logon-User |
                %% refs 10:1 |
                %% level 1 | | activity
            """;
    private static final String FLAT = """
            gantt
                dateFormat YYYY-MM-DD HH:mm:ss
                Word :2026-11-23 09:10:00, 2026-11-23 09:12:00
            """;

    @Test
    void aChartWithLevelsIsCopiedAtTheLevelItIsDrawnAt() {
        final String answer = "Here is the timeline.\n\n```mermaid\n" + CHART + "```\n\nThat is all.";

        final String activities = AiChartCopies.atLevels(answer, List.of(new AiChartCopies.Drawn(CHART, 1)));

        assertThat(activities).isEqualTo("Here is the timeline.\n\n```mermaid\n" + ACTIVITIES
                                         + "```\n\nThat is all.");
        assertThat(MermaidGanttParser.parse(ACTIVITIES).taskCount()).isOne();
        // Activities, the finest level: every bar, as it was.
        assertThat(AiChartCopies.atLevels(answer, List.of(new AiChartCopies.Drawn(CHART, 3)))).isEqualTo(answer);
        assertThat(AiChartCopies.atLevels(answer, List.of(new AiChartCopies.Drawn(CHART, 2))))
                .contains("Searching :m1").doesNotContain("Word :s1");
    }

    @Test
    void eachChartIsCopiedAtItsOwnLevelAndAnythingElseAsItIs() {
        final String answer = "```mermaid\n" + CHART + "```\n\n```mermaid\n" + FLAT + "```\n\n```java\nint a;\n```\n"
                              + "````mermaid\n" + CHART + "````\n";

        final String copied = AiChartCopies.atLevels(answer, List.of(new AiChartCopies.Drawn(CHART, 1),
                new AiChartCopies.Drawn(FLAT, 1), new AiChartCopies.Drawn(CHART, 2)));

        // The first at its level; the one with no levels and the code as they were; the second of the same text at
        // its own, inside its longer fence.
        assertThat(copied).isEqualTo("```mermaid\n" + ACTIVITIES + "```\n\n```mermaid\n" + FLAT
                                     + "```\n\n```java\nint a;\n```\n````mermaid\n" + ACTIVITIES
                                     + "    Searching :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00\n"
                                     + "    %% level 2 | a1 | theme\n````\n");
    }

    @Test
    void aBlockNotDrawnAsAChartIsCopiedAsItIs() {
        final String answer = "```mermaid\nflowchart LR\n  a --> b\n```\n";

        assertThat(AiChartCopies.atLevels(answer, List.of(new AiChartCopies.Drawn(CHART, 1)))).isEqualTo(answer);
        assertThat(AiChartCopies.atLevels(answer, List.of())).isEqualTo(answer);
        assertThat(AiChartCopies.atLevels("```mermaid\n" + CHART, List.of(new AiChartCopies.Drawn(CHART, 1))))
                .isEqualTo("```mermaid\n" + CHART);
    }
}
