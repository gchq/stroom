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

package stroom.ai.impl.workspace;

import stroom.ai.impl.workspace.TableEngine.Format;
import stroom.ai.impl.workspace.TableEngine.Query;
import stroom.ai.impl.workspace.TableEngine.Result;
import stroom.util.date.DateUtil;
import stroom.util.shared.NullSafe;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// Joins two tables in the workspace on the columns they share a value in, optionally only where their times are
/// close, or where one's time falls within the other's start and end (an interval join), for the table tool to query
/// as one. Seen: a chat matched mail items accessed then deleted by the same user
/// (by message id) across two flattened files, which took some 15 calls of grep and jq, the jq join failing, as no
/// tool joined two files.
public final class TableJoin {

    /// The prefix given to a column of the right table whose name the left table has too.
    public static final String RIGHT_PREFIX = "right.";

    private TableJoin() {
        // Static only.
    }

    /// Joins two tables.
    ///
    /// @param left        The left table (the table queried).
    /// @param leftFormat  Its format.
    /// @param right       The right table (the one joined to it).
    /// @param rightFormat Its format.
    /// @param spec        How to join them.
    /// @return The joined table: the left table's columns then the right's (bar its key columns), or, for
    /// [Keep#UNMATCHED], the left rows no right row matches.
    /// @throws WorkspaceException if a column isn't in its table, or the join would make too many rows.
    public static Joined join(final Path left,
                              final Format leftFormat,
                              final Path right,
                              final Format rightFormat,
                              final Spec spec) {
        return join(left, leftFormat, right, rightFormat, spec, TableEngine.MAX_ROWS_HELD);
    }

    /// Joins two tables, making at most so many rows.
    ///
    /// @param left        The left table (the table queried).
    /// @param leftFormat  Its format.
    /// @param right       The right table (the one joined to it).
    /// @param rightFormat Its format.
    /// @param spec        How to join them.
    /// @param maxRows     The most rows the join may make.
    /// @return The joined table.
    /// @throws WorkspaceException if a column isn't in its table, or the join would make more than `maxRows` rows.
    static Joined join(final Path left,
                       final Format leftFormat,
                       final Path right,
                       final Format rightFormat,
                       final Spec spec,
                       final int maxRows) {
        if (spec.within() != null && spec.during() != null) {
            throw new WorkspaceException("Give join.within or join.during, not both.");
        }
        if (spec.on().isEmpty() && spec.during() == null) {
            throw new WorkspaceException("Give join.on: the columns whose values must be the same in both tables "
                                         + "(or join.during alone, to match by time only).");
        }
        final Result leftTable = all(left, leftFormat);
        final Result rightTable = all(right, rightFormat);
        final List<String> rightOn = spec.rightOn().isEmpty()
                ? spec.on()
                : spec.rightOn();
        if (rightOn.size() != spec.on().size()) {
            throw new WorkspaceException("join.right_on must name as many columns as join.on (" + spec.on().size()
                                         + "), in the same order.");
        }
        final List<Integer> leftKeys = indexes(spec.on(), leftTable.columns(), "the table");
        final List<Integer> rightKeys = indexes(rightOn, rightTable.columns(), "join.path");
        final Integer leftTime = spec.within() == null
                ? null
                : index(spec.within().column(), leftTable.columns(), "the table");
        final Integer rightTime = spec.within() == null
                ? null
                : index(Objects.requireNonNullElse(spec.within().rightColumn(), spec.within().column()),
                        rightTable.columns(), "join.path");

        // The right rows by key; rows with an empty key cell are never matched.
        final Map<List<String>, List<List<String>>> byKey = new HashMap<>();
        for (final List<String> row : rightTable.rows()) {
            final List<String> key = key(row, rightKeys);
            if (key != null) {
                byKey.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
            }
        }

        final Set<Integer> rightKeySet = new HashSet<>(rightKeys);
        final List<Integer> rightKept = new ArrayList<>();
        for (int i = 0; i < rightTable.columns().size(); i++) {
            if (!rightKeySet.contains(i)) {
                rightKept.add(i);
            }
        }
        final List<String> columns = new ArrayList<>(leftTable.columns());
        if (spec.keep() == Keep.BOTH) {
            final Set<String> leftNames = new HashSet<>(leftTable.columns());
            for (final int i : rightKept) {
                final String name = rightTable.columns().get(i);
                columns.add(leftNames.contains(name)
                        ? RIGHT_PREFIX + name
                        : name);
            }
        }

        if (spec.during() != null) {
            return during(leftTable, rightTable, spec, leftKeys, rightKeys, rightKept, columns, maxRows);
        }
        final List<List<String>> rows = new ArrayList<>();
        long leftMatched = 0;
        long untimed = 0;
        long read = 0;
        for (final List<String> leftRow : leftTable.rows()) {
            if (++read % 1_000 == 0) {
                ToolDeadline.check();
            }
            final List<String> key = key(leftRow, leftKeys);
            final List<List<String>> candidates = key == null
                    ? List.of()
                    : byKey.getOrDefault(key, List.of());
            final Long leftMillis = leftTime == null || candidates.isEmpty()
                    ? null
                    : millis(cell(leftRow, leftTime));
            if (leftTime != null && !candidates.isEmpty() && leftMillis == null) {
                untimed++;
            }
            boolean matched = false;
            for (final List<String> rightRow : candidates) {
                if (leftTime != null && !within(spec.within(), leftMillis, millis(cell(rightRow, rightTime)))) {
                    continue;
                }
                matched = true;
                if (spec.keep() == Keep.UNMATCHED) {
                    break;
                }
                rows.add(joinedRow(leftRow, leftTable.columns().size(), rightRow, rightKept, rows.size(),
                        maxRows));
            }
            if (matched) {
                leftMatched++;
            } else if (spec.keep() == Keep.UNMATCHED) {
                final List<String> unmatched = new ArrayList<>(leftRow);
                padTo(unmatched, leftTable.columns().size());
                rows.add(unmatched);
            }
        }
        return new Joined(columns, rows, leftTable.rows().size(), rightTable.rows().size(), leftMatched, untimed, 0,
                0);
    }

    // The interval join: each left row with the right rows (of its key, if on is given) whose start and end its
    // time falls within, by an index of each key's intervals sorted by start, so it stays linear for intervals that
    // seldom overlap, not a cross product.
    private static Joined during(final Result leftTable,
                                 final Result rightTable,
                                 final Spec spec,
                                 final List<Integer> leftKeys,
                                 final List<Integer> rightKeys,
                                 final List<Integer> rightKept,
                                 final List<String> columns,
                                 final int maxRows) {
        final During during = spec.during();
        final int leftTime = index(during.column(), leftTable.columns(), "the table");
        final int startColumn = index(during.rightStart(), rightTable.columns(), "join.path");
        final int endColumn = index(during.rightEnd(), rightTable.columns(), "join.path");

        // An empty end is open to the data's end, the latest time in either table, that time included (as the charts
        // draw an open row to the data's end, decided by the user 2026-11-26): e.g. a period still open at the end of
        // periods.csv holds the events after its start.
        long latest = Long.MIN_VALUE;
        for (final List<String> row : rightTable.rows()) {
            for (final int column : List.of(startColumn, endColumn)) {
                final Long millis = millis(cell(row, column));
                if (millis != null) {
                    latest = Math.max(latest, millis);
                }
            }
        }
        for (final List<String> row : leftTable.rows()) {
            final Long millis = millis(cell(row, leftTime));
            if (millis != null) {
                latest = Math.max(latest, millis);
            }
        }
        final Map<List<String>, List<Interval>> byKey = new HashMap<>();
        long unread = 0;
        long open = 0;
        for (final List<String> row : rightTable.rows()) {
            final List<String> key = key(row, rightKeys);
            if (key == null) {
                continue;
            }
            final Long start = millis(cell(row, startColumn));
            final String endCell = cell(row, endColumn);
            final boolean isOpen = endCell.isBlank();
            final Long end = isOpen
                    ? (Long) (latest + 1)
                    : millis(endCell);
            if (start == null || end == null || end < start) {
                unread++;
                continue;
            }
            if (isOpen) {
                open++;
            }
            byKey.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new Interval(start, end, row));
        }
        final Map<List<String>, Intervals> indexed = new HashMap<>();
        byKey.forEach((key, intervals) -> indexed.put(key, Intervals.of(intervals)));

        final List<List<String>> rows = new ArrayList<>();
        long leftMatched = 0;
        long untimed = 0;
        long read = 0;
        for (final List<String> leftRow : leftTable.rows()) {
            if (++read % 1_000 == 0) {
                ToolDeadline.check();
            }
            final List<String> key = key(leftRow, leftKeys);
            final Intervals intervals = key == null
                    ? null
                    : indexed.get(key);
            final List<List<String>> matches;
            if (intervals == null) {
                matches = List.of();
            } else {
                final Long millis = millis(cell(leftRow, leftTime));
                if (millis == null) {
                    untimed++;
                    matches = List.of();
                } else {
                    matches = intervals.containing(millis);
                }
            }
            if (!matches.isEmpty()) {
                leftMatched++;
                if (spec.keep() == Keep.BOTH) {
                    for (final List<String> rightRow : matches) {
                        rows.add(joinedRow(leftRow, leftTable.columns().size(), rightRow, rightKept, rows.size(),
                                maxRows));
                    }
                }
            } else if (spec.keep() == Keep.UNMATCHED) {
                final List<String> unmatched = new ArrayList<>(leftRow);
                padTo(unmatched, leftTable.columns().size());
                rows.add(unmatched);
            }
        }
        return new Joined(columns, rows, leftTable.rows().size(), rightTable.rows().size(), leftMatched, untimed,
                unread, open);
    }

    // A left row with a right row's kept cells, refused past the most rows a join may make.
    private static List<String> joinedRow(final List<String> leftRow,
                                          final int leftColumns,
                                          final List<String> rightRow,
                                          final List<Integer> rightKept,
                                          final int made,
                                          final int maxRows) {
        if (made >= maxRows) {
            throw new WorkspaceException("The join makes more than " + maxRows + " rows. Join on more columns, "
                                         + "or filter the tables first.");
        }
        final List<String> joined = new ArrayList<>(leftRow);
        padTo(joined, leftColumns);
        for (final int i : rightKept) {
            joined.add(cell(rightRow, i));
        }
        return joined;
    }

    /// @param within      The time condition.
    /// @param leftMillis  The left row's time, or null if it has none that can be read.
    /// @param rightMillis The right row's time, or null.
    /// @return True if both have times and the right row's is within the condition's seconds of the left's: at it
    /// or after it if [Within#after], else either side.
    static boolean within(final Within within, final Long leftMillis, final Long rightMillis) {
        if (leftMillis == null || rightMillis == null) {
            return false;
        }
        final long difference = rightMillis - leftMillis;
        final long limit = within.seconds() * 1_000L;
        return within.after()
                ? difference >= 0 && difference <= limit
                : Math.abs(difference) <= limit;
    }

    /// A cell's time: an ISO 8601 date and time (one without a zone is taken as UTC), or epoch milliseconds.
    ///
    /// @param cell The cell.
    /// @return The time in epoch milliseconds, or null if the cell is empty or isn't a time.
    public static Long millis(final String cell) {
        if (NullSafe.isBlankString(cell)) {
            return null;
        }
        final String text = cell.strip();
        try {
            return DateUtil.parseUnknownString(text);
        } catch (final RuntimeException e) {
            // Not ISO 8601 with a zone, nor a number: perhaps a local date and time, which is UTC here.
        }
        try {
            return LocalDateTime.parse(text.replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    // Every row of a table.
    private static Result all(final Path file, final Format format) {
        return TableEngine.run(file, format, new Query(List.of(), List.of(), List.of(), List.of(), false, false,
                List.of(), null));
    }

    // The key of a row, or null if any of its cells is empty.
    private static List<String> key(final List<String> row, final List<Integer> indexes) {
        final List<String> key = new ArrayList<>(indexes.size());
        for (final int index : indexes) {
            final String cell = cell(row, index);
            if (cell.isEmpty()) {
                return null;
            }
            key.add(cell);
        }
        return key;
    }

    private static String cell(final List<String> row, final int index) {
        return index < row.size()
                ? Objects.requireNonNullElse(row.get(index), "")
                : "";
    }

    private static void padTo(final List<String> row, final int size) {
        while (row.size() < size) {
            row.add("");
        }
    }

    private static List<Integer> indexes(final List<String> names, final List<String> columns, final String table) {
        final List<Integer> indexes = new ArrayList<>(names.size());
        for (final String name : names) {
            indexes.add(index(name, columns, table));
        }
        return indexes;
    }

    private static int index(final String name, final List<String> columns, final String table) {
        final int index = columns.indexOf(name);
        if (index >= 0) {
            return index;
        }
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).equalsIgnoreCase(NullSafe.trim(name))) {
                return i;
            }
        }
        throw new WorkspaceException("There is no column '" + name + "' in " + table + ". Its columns are: "
                                     + String.join(", ", columns) + ".");
    }

    /// What a join keeps.
    public enum Keep {
        /// Each left row with each right row it matches.
        BOTH,
        /// The left rows that no right row matches.
        UNMATCHED
    }

    /// How to join two tables.
    ///
    /// @param on      The left table's columns that must equal the right's; may be empty with `during`, when every
    ///                right row is a candidate.
    /// @param rightOn The right table's columns, in the same order, if named differently; empty if named as `on`.
    /// @param keep    What to keep.
    /// @param within  A time condition as well, or null.
    /// @param during  An interval condition as well (not with `within`), or null.
    public record Spec(List<String> on, List<String> rightOn, Keep keep, Within within, During during) {

        public Spec {
            on = List.copyOf(Objects.requireNonNullElse(on, List.of()));
            rightOn = List.copyOf(Objects.requireNonNullElse(rightOn, List.of()));
            keep = Objects.requireNonNullElse(keep, Keep.BOTH);
        }

        /// A join with no interval condition.
        ///
        /// @param on      The left table's columns that must equal the right's.
        /// @param rightOn The right table's columns, if named differently.
        /// @param keep    What to keep.
        /// @param within  A time condition as well, or null.
        public Spec(final List<String> on, final List<String> rightOn, final Keep keep, final Within within) {
            this(on, rightOn, keep, within, null);
        }
    }

    /// Rows match only where the left row's time falls within the right row's start and end: at or after its start
    /// and before its end; an empty end open to the latest time in either table, that time included.
    ///
    /// @param column     The left table's time column.
    /// @param rightStart The right table's start column.
    /// @param rightEnd   The right table's end column.
    public record During(String column, String rightStart, String rightEnd) {

    }

    /// Rows match only where their times are close.
    ///
    /// @param column      The left table's time column.
    /// @param rightColumn The right table's, or null if named as `column`.
    /// @param seconds     The most seconds apart.
    /// @param after       True if the right row's time must be at or after the left's, false for either side.
    public record Within(String column, String rightColumn, long seconds, boolean after) {

    }

    /// A joined table.
    ///
    /// @param columns     Its columns.
    /// @param rows        Its rows.
    /// @param leftRows    The rows of the left table.
    /// @param rightRows   The rows of the right table.
    /// @param leftMatched The left rows matched by at least one right row.
    /// @param untimed     The left rows with a key match whose time couldn't be read, so matched nothing.
    /// @param unreadIntervals For `during`, the right rows whose start or end couldn't be read (or whose end is
    ///                    before their start), so matched nothing.
    /// @param openIntervals For `during`, the right rows with an empty end, taken as open to the latest time.
    public record Joined(List<String> columns,
                         List<List<String>> rows,
                         long leftRows,
                         long rightRows,
                         long leftMatched,
                         long untimed,
                         long unreadIntervals,
                         long openIntervals) {

    }

    // A right row's interval: its start, its end (exclusive) and the row.
    private record Interval(long start, long end, List<String> row) {

    }

    // One key's intervals sorted by start, with the latest end of each and those before it, so the intervals holding
    // a time are found by searching back from the last one starting at or before it until no earlier one ends after
    // it.
    private record Intervals(long[] starts, long[] ends, long[] latestEnds, List<List<String>> rows) {

        static Intervals of(final List<Interval> intervals) {
            final List<Interval> sorted = intervals.stream().sorted(Comparator.comparingLong(Interval::start)).toList();
            final int size = sorted.size();
            final long[] starts = new long[size];
            final long[] ends = new long[size];
            final long[] latestEnds = new long[size];
            final List<List<String>> rows = new ArrayList<>(size);
            long latest = Long.MIN_VALUE;
            for (int i = 0; i < size; i++) {
                final Interval interval = sorted.get(i);
                starts[i] = interval.start();
                ends[i] = interval.end();
                latest = Math.max(latest, interval.end());
                latestEnds[i] = latest;
                rows.add(interval.row());
            }
            return new Intervals(starts, ends, latestEnds, rows);
        }

        // The rows whose interval holds the time, in order of their start.
        List<List<String>> containing(final long time) {
            int last = Arrays.binarySearch(starts, time);
            if (last < 0) {
                last = -last - 2;
            } else {
                // The last of several starting at the time.
                while (last + 1 < starts.length && starts[last + 1] == time) {
                    last++;
                }
            }
            final List<List<String>> out = new ArrayList<>();
            long steps = 0;
            for (int i = last; i >= 0 && latestEnds[i] > time; i--) {
                if (++steps % 10_000 == 0) {
                    ToolDeadline.check();
                }
                if (ends[i] > time) {
                    out.add(rows.get(i));
                }
            }
            Collections.reverse(out);
            return out;
        }
    }
}
