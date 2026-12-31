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

package stroom.query.language.cases;

import stroom.query.api.HoppingWindow;
import stroom.query.language.cases.CaseTable.Case;
import stroom.query.language.functions.TimeWindows;

import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Runs the table of cases of the windows of a `window` clause, `windows.md`.
///
/// The windows of a case are made as a query makes them, from the size, advance and offset as they are written and
/// the context zone. Stage 18 of `stroom-query-language/docs/types-and-comparisons-plan.md` builds the rules of the
/// cases, and moves this to whatever then makes the windows of a clause.
class TestWindowCases {

    private static final String REFUSED = "refused";
    // The clause from `by` on: a size, and an advance and an offset if it has them.
    private static final Pattern WINDOW = Pattern.compile("by (\\S+)(?: advance (\\S+))?(?: offset (\\S+))?");

    @TestFactory
    Stream<DynamicTest> windowCases() {
        return CaseTable.read("windows.md")
                .stream()
                .map(c -> DynamicTest.dynamicTest(c.name(), () -> testCase(c)));
    }

    // Every case is read, due or not, so that a mistake in the table is found when it is written.
    @Test
    void everyCaseIsWellMade() {
        assertThat(CaseTable.read("windows.md")).isNotEmpty().allSatisfy(c -> {
            assertThat(c.get("Window")).as(c.where()).matches(WINDOW);
            assertThat(Instant.parse(c.get("Time"))).as(c.where()).isNotNull();
            if (REFUSED.equals(c.get("Start"))) {
                assertThat(c.get("Windows")).as("%s: A clause that is refused has no windows", c.where()).isEmpty();
            } else {
                assertThat(Integer.parseInt(c.get("Windows"))).as(c.where()).isPositive();
                assertThat(Instant.parse(c.get("Start")))
                        .as(c.where())
                        .isBeforeOrEqualTo(Instant.parse(c.get("Time")));
                assertThat(Instant.parse(c.get("End"))).as(c.where()).isAfter(Instant.parse(c.get("Time")));
            }
        });
    }

    private static void testCase(final Case c) {
        Assumptions.assumeThat(c.isDue()).as(c.due()).isTrue();
        final Matcher matcher = WINDOW.matcher(c.get("Window"));
        assertThat(matcher.matches()).as("%s: %s is a window clause from by on", c.where(), c.get("Window")).isTrue();
        final HoppingWindow window = new HoppingWindow("Time", matcher.group(1), matcher.group(2), matcher.group(3),
                c.zone().getId());

        if (REFUSED.equals(c.get("Start"))) {
            assertThatThrownBy(() -> TimeWindows.create(window))
                    .as("%s: %s is refused", c.where(), c.get("Window"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(c.get("End"));
            return;
        }

        final TimeWindows windows = TimeWindows.create(window);
        final Instant time = Instant.parse(c.get("Time"));
        final List<Long> keys = new ArrayList<>();
        windows.forEachWindow(time.toEpochMilli(), keys::add);
        assertThat(keys)
                .as("%s: The windows that %s is in", c.where(), c.get("Time"))
                .hasSize(Integer.parseInt(c.get("Windows")))
                .doesNotHaveDuplicates()
                .isSorted();
        // Every one of them holds the time, the earliest as the latest.
        assertThat(keys).allSatisfy(key -> {
            assertThat(Instant.ofEpochMilli(windows.getWindowStart(key)))
                    .as("%s: The start of a window that %s is in", c.where(), c.get("Time"))
                    .isBeforeOrEqualTo(time);
            assertThat(Instant.ofEpochMilli(windows.getWindowEnd(key)))
                    .as("%s: The end of a window that %s is in", c.where(), c.get("Time"))
                    .isAfter(time);
        });
        assertThat(Instant.ofEpochMilli(windows.getWindowStart(keys.getLast())))
                .as("%s: The start of the latest window that %s is in", c.where(), c.get("Time"))
                .isEqualTo(Instant.parse(c.get("Start")));
        assertThat(Instant.ofEpochMilli(windows.getWindowEnd(keys.getLast())))
                .as("%s: The end of the latest window that %s is in", c.where(), c.get("Time"))
                .isEqualTo(Instant.parse(c.get("End")));
    }
}
