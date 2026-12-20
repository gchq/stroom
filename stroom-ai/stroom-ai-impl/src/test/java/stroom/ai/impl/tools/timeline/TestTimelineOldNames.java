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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.timeline.TimelineOldNames.Renamed;
import stroom.ai.impl.tools.timeline.TimelineRun.View;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The timeline's names before the levels were renamed (the tiers are themes, tasks, activities and events, from the
/// broadest), each pointed at the new, and the old argument values read as the new.
class TestTimelineOldNames {

    @Test
    void theOldViewsAreReadAsTheNewOnesAndAnythingElseIsNone() {
        assertThat(View.named("levels")).isEqualTo(View.LEVELS);
        assertThat(View.named("spans")).isEqualTo(View.SPANS);
        // No value changed what it names: activities was always the levels view; actions (this morning's name)
        // and detail (before it) the spans view.
        assertThat(View.named("Actions")).isEqualTo(View.SPANS);
        assertThat(View.named("both")).isEqualTo(View.BOTH);
        assertThat(View.named(" activities ")).isEqualTo(View.LEVELS);
        assertThat(View.named("DETAIL")).isEqualTo(View.SPANS);
        assertThat(View.named("summary")).isNull();
        assertThat(View.named(null)).isNull();
    }

    @Test
    void aCallsOldArgumentsAreGivenTheirNewNamesForCheckingAgainstTheTool() {
        final Map<String, Object> old = Map.of("entity", "pat", "view", "activities", "lanes", "Activity");

        assertThat(TimelineOldNames.normalised(ToolName.ACTIVITY_TIMELINE.id(), old))
                .isEqualTo(Map.of("entity", "pat", "view", "levels", "lanes", "theme"));
        assertThat(TimelineOldNames.normalised(ToolName.ACTIVITY_TIMELINE.id(), Map.of("view", "detail")))
                .isEqualTo(Map.of("view", "spans"));
        assertThat(TimelineOldNames.normalised(ToolName.ACTIVITY_TIMELINE.id(), Map.of("view", "actions")))
                .isEqualTo(Map.of("view", "spans"));
        assertThat(TimelineOldNames.inCall(ToolName.ACTIVITY_TIMELINE.id(), Map.of("view", "actions")))
                .containsExactly(new Renamed("view", "actions", "spans"));
        assertThat(TimelineOldNames.normalised(ToolName.PROPOSE_TIMELINE_DASHBOARD.id(), Map.of("table", "activities")))
                .isEqualTo(Map.of("table", "levels"));
        // The new names, another tool's arguments, and none, as they are.
        final Map<String, Object> renamed = Map.of("view", "levels", "lanes", "host");
        assertThat(TimelineOldNames.normalised(ToolName.ACTIVITY_TIMELINE.id(), renamed)).isSameAs(renamed);
        assertThat(TimelineOldNames.normalised("table", old)).isSameAs(old);
        assertThat(TimelineOldNames.normalised(ToolName.ACTIVITY_TIMELINE.id(), null)).isNull();
    }

    @Test
    void aCallReadingATimelineTableByAnOldColumnOrFileIsFoundButTheWordInPassingIsNot() {
        assertThat(TimelineOldNames.inCall("table", Map.of("path", "/outputs/timelines/pat/events.csv",
                "group_by", List.of("activity")))).containsExactly(new Renamed("column", "activity",
                "theme"));
        assertThat(TimelineOldNames.inCall("table", Map.of("path", "/outputs/timelines/pat/spans.csv",
                "expression", "concat(${activity}, ' ', ${label})"))).containsExactly(new Renamed("column",
                "activity", "theme"));
        // The task's membership column (and its kind in the levels table) was merged.
        assertThat(TimelineOldNames.inCall("table", Map.of("path", "/outputs/timelines/pat/events.csv",
                "group_by", List.of("merged")))).containsExactly(new Renamed("column", "merged", "task"));
        assertThat(TimelineOldNames.inCall("table", Map.of("path", "/outputs/timelines/pat/levels.csv",
                "where", List.of(Map.of("column", "kind", "op", "=", "value", "merged")))))
                .containsExactly(new Renamed("column", "merged", "task"));
        assertThat(TimelineOldNames.inCall("table", Map.of("path", "/outputs/timelines/pat/events.csv",
                "expression", "concat(${merged}, ' ', ${label})"))).containsExactly(new Renamed("column",
                "merged", "task"));
        final List<Renamed> drawn = TimelineOldNames.inCall("gantt_chart", Map.of("path",
                "/outputs/timelines/pat/activities.csv", "lane", "activity_label"));
        assertThat(drawn).containsExactlyInAnyOrder(new Renamed("table", "activities.csv", "themes.csv"),
                new Renamed("column", "activity_label", "theme_label"));
        // Not a timeline's table, or the word in a sentence: nothing.
        assertThat(TimelineOldNames.inCall("run_stroomql", Map.of("query", "from activity select activity")))
                .isEmpty();
        assertThat(TimelineOldNames.inCall("table", Map.of("path", "/outputs/timelines/pat/events.csv",
                "title", "Each theme's activity", "group_by", "theme"))).isEmpty();
        assertThat(TimelineOldNames.inText("daily-activity.csv and themes.csv, by compare_activity")).isEmpty();
        assertThat(TimelineOldNames.inCall("table", Map.of("path", "/outputs/timelines/pat/events.csv",
                "group_by", "task"))).isEmpty();
        assertThat(TimelineOldNames.inCall("table", Map.of("path", "/outputs/compare/merged.csv",
                "group_by", "merged"))).isEmpty();
    }
}
