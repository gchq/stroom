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

package stroom.ai.impl.vis;

import stroom.ai.impl.vis.TimelineRows.Bar;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestTimelineRows {

    @Test
    void overlappingBarsAreDrawnOneUnderAnother() {
        // 0-10 and 10-20 share a row (one starts as the other ends); 5-8 overlaps the first, and 8-9 follows 5-8.
        final List<Bar> bars = List.of(new Bar(0, 10), new Bar(5, 8), new Bar(10, 20), new Bar(8, 9));

        assertThat(TimelineRows.pack(bars)).containsExactly(0, 1, 0, 1);
        assertThat(TimelineRows.rowCount(bars)).isEqualTo(2);
    }

    @Test
    void aMarkerIsNeverDrawnOverABarOrAnotherMarker() {
        // A marker where a bar ends goes below it, a second marker at the same time below that, and a bar starting
        // where the first ends follows it in its row.
        final List<Bar> bars = List.of(new Bar(0, 10), new Bar(10, 10), new Bar(10, 10), new Bar(10, 20));

        assertThat(TimelineRows.pack(bars)).containsExactly(0, 1, 2, 0);
        // A marker within a bar.
        assertThat(TimelineRows.pack(List.of(new Bar(0, 10), new Bar(5, 5)))).containsExactly(0, 1);
        // A marker before a bar, apart from it, shares its row.
        assertThat(TimelineRows.pack(List.of(new Bar(20, 30), new Bar(5, 5)))).containsExactly(0, 0);
    }

    @Test
    void barsArePlacedInOrderOfStartAndGivenInTheOrderGiven() {
        assertThat(TimelineRows.pack(List.of(new Bar(20, 30), new Bar(0, 25)))).containsExactly(1, 0);
        // The same start: the shorter first.
        assertThat(TimelineRows.pack(List.of(new Bar(0, 30), new Bar(0, 10), new Bar(10, 40))))
                .containsExactly(1, 0, 0);
    }

    @Test
    void barsNotOverlappingShareOneRow() {
        assertThat(TimelineRows.pack(List.of(new Bar(0, 1), new Bar(2, 3), new Bar(4, 5)))).containsExactly(0, 0, 0);
        assertThat(TimelineRows.rowCount(List.of(new Bar(0, 1), new Bar(2, 3)))).isEqualTo(1);
    }

    @Test
    void noBarsNeedNoRows() {
        assertThat(TimelineRows.pack(List.of())).isEmpty();
        assertThat(TimelineRows.rowCount(List.of())).isZero();
    }

    @Test
    void aBarsChildrenAreDrawnInTheRowsDirectlyBelowIt() {
        // Two themes overlapping in time, each with a task: by time alone the second theme takes row 1, between the
        // first and its task; by family each theme is directly above its own task.
        final List<Bar> bars = List.of(
                new Bar(0, 100, "a1", null, 1),
                new Bar(5, 150, "a2", null, 1),
                new Bar(20, 40, "m1", "a1", 2),
                new Bar(60, 140, "m2", "a2", 2));

        assertThat(TimelineRows.pack(bars)).containsExactly(0, 1, 2, 2);
        assertThat(TimelineRows.packFamilies(bars)).containsExactly(0, 2, 1, 3);
        assertThat(TimelineRows.familyRowCount(bars)).isEqualTo(4);
    }

    @Test
    void familiesShareRowsWhereTheyDontOverlap() {
        // Two themes apart in time share their rows: each theme in row 0, its task in row 1, its activity in row 2.
        final List<Bar> bars = List.of(
                new Bar(0, 100, "a1", null, 1),
                new Bar(10, 50, "m1", "a1", 2),
                new Bar(20, 30, "s1", "m1", 3),
                new Bar(200, 300, "a2", null, 1),
                new Bar(210, 260, "m2", "a2", 2),
                new Bar(220, 230, "s2", "m2", 3));

        assertThat(TimelineRows.packFamilies(bars)).containsExactly(0, 1, 2, 0, 1, 2);
    }

    @Test
    void aChildsFamilyGoesInTheFirstRowsBelowItsParentWhereItFits() {
        // Two overlapping tasks of a theme: the second's family in the first rows below the theme where it fits,
        // beside the first task's activity, which it doesn't overlap; its own activity below it.
        final List<Bar> bars = List.of(
                new Bar(0, 100, "a1", null, 1),
                new Bar(10, 60, "m1", "a1", 2),
                new Bar(15, 20, "s1", "m1", 3),
                new Bar(40, 90, "m2", "a1", 2),
                new Bar(45, 50, "s2", "m2", 3));

        assertThat(TimelineRows.packFamilies(bars)).containsExactly(0, 1, 2, 2, 3);
    }

    @Test
    void theBroadestFamiliesArePlacedFirst() {
        // An activity in no theme (level 3, no parent) starting first is placed after the theme of level 1.
        final List<Bar> bars = List.of(
                new Bar(0, 50, "s9", null, 3),
                new Bar(10, 100, "a1", null, 1));

        assertThat(TimelineRows.packFamilies(bars)).containsExactly(1, 0);
        // A bar of no level comes after every level.
        assertThat(TimelineRows.packFamilies(List.of(new Bar(0, 50, "x", null, 0), new Bar(10, 100, "a1", null,
                2)))).containsExactly(1, 0);
    }

    @Test
    void aBarWhoseParentIsntInTheLaneHeadsAFamilyAndACycleOfParentsEnds() {
        final List<Bar> bars = List.of(
                new Bar(0, 10, "s1", "elsewhere", 3),
                new Bar(5, 15, "x", "y", 0),
                new Bar(5, 15, "y", "x", 0));

        assertThat(TimelineRows.packFamilies(bars)).containsExactly(0, 1, 2);
        // Bars with no ids pack as they would by time.
        final List<Bar> plain = List.of(new Bar(0, 10), new Bar(5, 8), new Bar(10, 20));
        assertThat(TimelineRows.packFamilies(plain)).containsExactly(0, 1, 0);
    }

    @Test
    void aBarEndingAsItStartsIsAMarker() {
        assertThat(new Bar(5, 5).isMarker()).isTrue();
        assertThat(new Bar(5, 6).isMarker()).isFalse();
    }
}
