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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// How a timeline packs the bars of one lane into rows so that none hides another, as the chat's Gantt chart does
/// (`AiGanttChart`) but by time rather than by pixels, so the rows don't change as the chart zooms. Both adapters
/// (`timelinePack` in `echarts-generic.js` and `d3-generic.js`) pack the same way; [ChartCheck] uses this to say how
/// many rows the busiest lane needs.
///
/// Bars are taken in order of start (then end), each into the first row it fits in: one whose last bar ends before
/// it starts, or as it starts where neither is a marker (a bar ending as it starts). A marker is never put where a
/// bar ends or another marker is, as it would be drawn over it.
///
/// Bars with ids and parents ([#packFamilies]) are packed by family, as the chat's chart packs its levels: each bar
/// directly above its children, a family's rows together, families sharing rows where they don't overlap.
public final class TimelineRows {

    // The deepest a family is followed, so a cycle of parents ends.
    private static final int MAX_DEPTH = 32;

    private TimelineRows() {
        // Static only.
    }

    /// Packs a lane's bars into rows.
    ///
    /// @param bars The lane's bars, in any order; each ends at or after it starts.
    /// @return The row (from 0) of each bar, in the order given.
    public static List<Integer> pack(final List<Bar> bars) {
        final List<Integer> order = new ArrayList<>();
        for (int i = 0; i < bars.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.<Integer>comparingLong(i -> bars.get(i).start())
                .thenComparingLong(i -> bars.get(i).end()));
        final List<Integer> rows = new ArrayList<>(bars.size());
        for (int i = 0; i < bars.size(); i++) {
            rows.add(0);
        }
        // The last bar placed in each row.
        final List<Bar> lastInRow = new ArrayList<>();
        for (final int index : order) {
            final Bar bar = bars.get(index);
            int row = 0;
            while (row < lastInRow.size() && !fitsAfter(lastInRow.get(row), bar)) {
                row++;
            }
            if (row == lastInRow.size()) {
                lastInRow.add(bar);
            } else {
                lastInRow.set(row, bar);
            }
            rows.set(index, row);
        }
        return rows;
    }

    /// @param bars A lane's bars.
    /// @return How many rows they are packed into: 0 for none.
    public static int rowCount(final List<Bar> bars) {
        return count(pack(bars));
    }

    /// Packs a lane's bars into rows by family, as the chat's chart packs its levels (`AiGanttChart#packed`), by
    /// time: a bar whose parent isn't in the lane heads a family; the families are placed the broadest first (by
    /// level, a bar of no level after every level), then in order of start (the longer first); a
    /// family is its head's row, then each child's family (in order of start) in the first rows below it where it
    /// overlaps nothing; and each family goes in the first rows of the lane where none of its rows overlaps what is
    /// there. So every bar is above its children, a family's rows stay together, and families share rows where they
    /// don't overlap in time. Of bars sharing an id in the lane, the first is the parent.
    ///
    /// @param bars The lane's bars, in any order; each ends at or after it starts.
    /// @return The row (from 0) of each bar, in the order given.
    public static List<Integer> packFamilies(final List<Bar> bars) {
        final Map<String, Integer> heads = new HashMap<>();
        for (int i = 0; i < bars.size(); i++) {
            final String id = bars.get(i).id();
            if (id != null && !id.isEmpty()) {
                heads.putIfAbsent(id, i);
            }
        }
        final List<List<Integer>> children = new ArrayList<>();
        bars.forEach(bar -> children.add(new ArrayList<>()));
        final List<Integer> roots = new ArrayList<>();
        for (int i = 0; i < bars.size(); i++) {
            final String parent = bars.get(i).parent();
            final Integer head = parent == null || parent.isEmpty()
                    ? null
                    : heads.get(parent);
            if (head == null || head == i) {
                roots.add(i);
            } else {
                children.get(head).add(i);
            }
        }
        final Comparator<Integer> byStart = Comparator.<Integer>comparingLong(i -> bars.get(i).start())
                .thenComparing(Comparator.<Integer>comparingLong(i -> bars.get(i).end()).reversed())
                .thenComparingInt(i -> i);
        roots.sort(Comparator.<Integer>comparingInt(i -> depth(bars.get(i))).thenComparing(byStart));
        children.forEach(list -> list.sort(byStart));

        final boolean[] placed = new boolean[bars.size()];
        final Block lane = new Block(bars);
        for (final int root : roots) {
            final Block family = family(root, bars, children, placed, 0);
            lane.add(family, lane.fit(family, 0));
        }
        // A bar in a cycle of parents, never reached from a head: a family of its own.
        for (int i = 0; i < bars.size(); i++) {
            if (!placed[i]) {
                final Block family = family(i, bars, children, placed, MAX_DEPTH);
                lane.add(family, lane.fit(family, 0));
            }
        }
        final List<Integer> rows = new ArrayList<>(bars.size());
        bars.forEach(bar -> rows.add(0));
        for (int row = 0; row < lane.rows.size(); row++) {
            for (final int index : lane.rows.get(row)) {
                rows.set(index, row);
            }
        }
        return rows;
    }

    /// @param bars A lane's bars, with their ids and parents.
    /// @return How many rows they are packed into by family ([#packFamilies]): 0 for none.
    public static int familyRowCount(final List<Bar> bars) {
        return count(packFamilies(bars));
    }

    private static int count(final List<Integer> rows) {
        return rows.stream()
                .mapToInt(row -> row + 1)
                .max()
                .orElse(0);
    }

    // A family's rows: its head's, then each child's family in the first rows below it where it fits.
    private static Block family(final int head,
                                final List<Bar> bars,
                                final List<List<Integer>> children,
                                final boolean[] placed,
                                final int depth) {
        placed[head] = true;
        final Block block = new Block(bars);
        block.put(0, head);
        if (depth >= MAX_DEPTH) {
            return block;
        }
        for (final int child : children.get(head)) {
            if (!placed[child]) {
                final Block sub = family(child, bars, children, placed, depth + 1);
                block.add(sub, block.fit(sub, 1));
            }
        }
        return block;
    }

    // How broad a bar is, for ordering families: its level (1 the broadest); a bar of no level after every level.
    private static int depth(final Bar bar) {
        return bar.level() > 0
                ? bar.level()
                : Integer.MAX_VALUE;
    }

    // Whether two bars in one row would hide each other: neither follows the other.
    private static boolean clash(final Bar a, final Bar b) {
        return !fitsAfter(a, b) && !fitsAfter(b, a);
    }

    // Whether a bar can follow the last one in a row without either hiding the other.
    private static boolean fitsAfter(final Bar last, final Bar bar) {
        if (last.end() < bar.start()) {
            return true;
        }
        return last.end() == bar.start() && !last.isMarker() && !bar.isMarker();
    }

    // ---------------------------------------------------------------------------------------------------------

    /// A bar of a timeline, by its times, with its id, its parent's id and its level where the timeline has them.
    ///
    /// @param start  When it starts, in milliseconds since 1970.
    /// @param end    When it ends, at or after its start.
    /// @param id     Its id, or null for none.
    /// @param parent The id of the bar it is part of, or null for none.
    /// @param level  How broad it is, 1 the broadest, or 0 for no level.
    public record Bar(long start, long end, String id, String parent, int level) {

        /// A bar of no family.
        ///
        /// @param start When it starts, in milliseconds since 1970.
        /// @param end   When it ends, at or after its start.
        public Bar(final long start, final long end) {
            this(start, end, null, null, 0);
        }

        /// @return True if it ends as it starts, so it is drawn as a marker.
        public boolean isMarker() {
            return end == start;
        }
    }


    // ---------------------------------------------------------------------------------------------------------


    // Rows of bars placed, by their indexes, for packing: a family's, or a lane's.
    private static final class Block {

        private final List<Bar> bars;
        private final List<List<Integer>> rows = new ArrayList<>();

        private Block(final List<Bar> bars) {
            this.bars = bars;
        }

        private void put(final int row, final int index) {
            while (rows.size() <= row) {
                rows.add(new ArrayList<>());
            }
            rows.get(row).add(index);
        }

        // The first row, from the least, a block fits at: none of its rows overlapping this one's there.
        private int fit(final Block block, final int least) {
            int at = least;
            while (!fits(block, at)) {
                at++;
            }
            return at;
        }

        private void add(final Block block, final int at) {
            for (int i = 0; i < block.rows.size(); i++) {
                for (final int index : block.rows.get(i)) {
                    put(at + i, index);
                }
            }
        }

        private boolean fits(final Block block, final int at) {
            for (int i = 0; i < block.rows.size() && at + i < rows.size(); i++) {
                for (final int index : block.rows.get(i)) {
                    for (final int other : rows.get(at + i)) {
                        if (clash(bars.get(index), bars.get(other))) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }
    }
}
