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

import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGantt.Task;
import stroom.ai.shared.MermaidGanttParser;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// How a chart's spans nest: each task's parent and children by their ids, and what each task drawn is to the one
/// in focus.
class TestAiGanttHierarchy {

    private static final MermaidGantt GANTT = MermaidGanttParser.parse("""
            gantt
                dateFormat YYYY-MM-DD HH:mm:ss
                section day 1
                Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                %% level 1 |
                Real-estate sites :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                %% level 2 | a1
                section day 2
                Mail :m2, 2026-11-24 10:00:00, 2026-11-24 11:00:00
                %% level 2 | a1
                realestate.example :s3, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                %% level 3 | m1
                Orphan :s9, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                %% level 3 | gone
                No id :2026-11-23 10:00:00, 2026-11-23 10:30:00
            """);

    @Test
    void aTasksParentAndChildrenAreFoundByTheirIdsAcrossSections() {
        final Task activity = task("a1");
        final Task theme = task("m1");

        assertThat(AiGanttHierarchy.childrenOf(activity, GANTT)).extracting(Task::id).containsExactly("m1", "m2");
        assertThat(AiGanttHierarchy.childrenOf(theme, GANTT)).extracting(Task::id).containsExactly("s3");
        assertThat(AiGanttHierarchy.parentOf(theme, GANTT)).isSameAs(activity);
        assertThat(AiGanttHierarchy.parentOf(activity, GANTT)).isNull();
        // A parent not in the chart, and a task with no id.
        assertThat(AiGanttHierarchy.parentOf(task("s9"), GANTT)).isNull();
        final Task noId = GANTT.getSections().get(1).tasks().getLast();
        assertThat(AiGanttHierarchy.childrenOf(noId, GANTT)).isEmpty();
    }

    @Test
    void aParentsChildrenAreDrawnInShadesOfItsColourInTurn() {
        // Chat 197 (2026-11-29): a parent and its child showed no relation.
        assertThat(List.of("a1", "m1", "m2", "s3", "s9")).extracting(id -> AiGanttHierarchy.shadeOf(task(id), GANTT))
                .containsExactly(0, 1, 2, 1, 0);
        // Taken in turn past the shades there are.
        final StringBuilder chart = new StringBuilder("gantt\n    dateFormat YYYY-MM-DD\n    P :p, 2026-11-23, 1d\n"
                                                      + "    %% level 1 |\n");
        for (int i = 1; i <= 4; i++) {
            chart.append("    C").append(i).append(" :c").append(i).append(", 2026-11-23, 1d\n    %% level 2 | p\n");
        }
        final MermaidGantt gantt = MermaidGanttParser.parse(chart.toString());
        assertThat(gantt.getSections().getFirst().tasks()).extracting(task -> AiGanttHierarchy.shadeOf(task, gantt))
                .containsExactly(0, 1, 2, 3, 1);
    }

    @Test
    void eachTaskDrawnIsTheFocusItsParentOrChildOrFaded() {
        assertThat(List.of("a1", "m1", "m2", "s3", "s9")).extracting(id -> AiGanttHierarchy.role(task(id), "m1",
                GANTT)).containsExactly(AiGanttChart.RELATED_CLASS, AiGanttChart.CURRENT_CLASS,
                AiGanttChart.FADED_CLASS, AiGanttChart.RELATED_CLASS, AiGanttChart.FADED_CLASS);
        // Nothing in focus, or a focus not drawn: nothing.
        assertThat(AiGanttHierarchy.role(task("a1"), null, GANTT)).isNull();
        assertThat(AiGanttHierarchy.role(task("a1"), "gone", GANTT)).isNull();
        assertThat(AiGanttHierarchy.role(task("m1"), "s3", GANTT.atLevel(2))).isNull();
        assertThat(AiGanttHierarchy.isDrawn("s3", GANTT)).isTrue();
        assertThat(AiGanttHierarchy.isDrawn("s3", GANTT.atLevel(2))).isFalse();
        assertThat(AiGanttHierarchy.isDrawn(null, GANTT)).isFalse();
    }

    private static Task task(final String id) {
        return GANTT.getSections().stream().flatMap(section -> section.tasks().stream())
                .filter(task -> id.equals(task.id())).findFirst().orElseThrow();
    }
}
