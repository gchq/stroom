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

import stroom.ai.impl.FakeTabWorkspace;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// Asserts a timeline's tables hold of each other what [TimelineInvariants] says they must, for the timeline
/// tests to check every run's tables.
final class LevelsInvariants {

    private LevelsInvariants() {
        // Static only.
    }

    /// Asserts the invariants of one levels table.
    ///
    /// @param levelsCsv The levels table.
    /// @param eventsCsv Its timeline's events table.
    /// @param spansCsv  Its timeline's spans table, or null.
    /// @param whole     True for a run's whole levels table, false for a redraw's.
    static void check(final String levelsCsv, final String eventsCsv, final String spansCsv, final boolean whole) {
        assertThat(TimelineInvariants.check(levelsCsv, eventsCsv, spansCsv, whole)).as(levelsCsv).isEmpty();
    }

    /// Asserts the invariants of every levels table in a workspace (each run's `levels.csv`, and each redraw's
    /// `levels-only-*.csv`) that has an events table beside it.
    ///
    /// @param files The workspace.
    /// @return How many tables were checked.
    static int checkAll(final FakeTabWorkspace files) {
        int checked = 0;
        for (final String path : List.copyOf(files.paths())) {
            final String name = path.substring(path.lastIndexOf('/') + 1);
            final boolean whole = name.equals(ActivityTimelineTool.LEVELS_FILE);
            if (!whole && !(name.startsWith("levels-only-") && name.endsWith(".csv"))) {
                continue;
            }
            final String folder = path.substring(0, path.lastIndexOf('/') + 1);
            final String levels = files.content(path).orElse("");
            final String events = files.content(folder + ActivityTimelineTool.EVENTS_FILE).orElse(null);
            if (events == null || levels.isBlank()) {
                continue;
            }
            assertThat(TimelineInvariants.check(levels, events, files.content(folder
                    + ActivityTimelineTool.SPANS_FILE).orElse(null), whole)).as(path).isEmpty();
            checked++;
        }
        return checked;
    }
}
