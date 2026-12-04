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

import stroom.ai.impl.tools.workspace.GanttCharts;
import stroom.util.shared.NullSafe;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// What a timeline's tables must hold of each other (found in the invariants audit of 2026-11-30, chat 202: tasks
/// outside their parents, counts their events dialogs didn't list), as the timeline tests and the end-to-end tests
/// check every run's tables. For every row of `levels.csv` (or a redraw's `levels-only-*.csv`):
///
/// * its parent is a row of the table, one level broader, whose start and end hold its own and whose theme is its
///   own. The roots, by design, are the level-1 rows (themes' pieces and periods' bands) and the rows in no theme
///   (a task, or an activity, no theme holds); a minor part's marker is a level-1 row under the piece it is in.
/// * how many events it says it holds (a period's `events_during`: its bar's events are those in its time) is how
///   many its events dialog lists ([SpanEvents#read]) for the id the chart gives it ([GanttCharts#chartIds]).
/// * where `events.csv` names a task, span or theme for an event, the levels table has it (a whole run's table only;
///   a redraw's holds some of them), and a task's theme is its events' theme.
/// * each activity's row (a finest span, or a piece of one cut at midnight, `s12_2`) is a row of `spans.csv`
///   holding as many events, where that table is given.
public final class TimelineInvariants {

    // A level's kinds whose rows are a finest span's, as spans.csv has them.
    private static final Set<String> SPAN_KINDS = Set.of("focus session", "pair", "activity period", "key span");
    private static final Pattern PIECE = Pattern.compile("(.+)_(\\d+)");

    private TimelineInvariants() {
        // Static only.
    }

    /// @param levelsCsv The levels table (`levels.csv`, or a redraw's `levels-only-*.csv`).
    /// @param eventsCsv Its timeline's `events.csv`.
    /// @param spansCsv  Its timeline's `spans.csv`, or null not to check the activities against it.
    /// @param whole     True for a run's whole levels table, so every task, span and theme `events.csv` names is in
    ///                  it; false for a redraw's, which holds only some.
    /// @return What doesn't hold, a line each (the row's id and what of it); empty where all does.
    public static List<String> check(final String levelsCsv,
                                     final String eventsCsv,
                                     final String spansCsv,
                                     final boolean whole) {
        final List<Map<String, String>> levels = rows(levelsCsv);
        final List<String> out = new ArrayList<>();
        final Map<String, Map<String, String>> byId = new HashMap<>();
        for (final Map<String, String> row : levels) {
            if (byId.putIfAbsent(id(row), row) != null) {
                out.add(id(row) + ": its id is on more than one row");
            }
        }
        for (final Map<String, String> row : levels) {
            parent(row, byId, out);
        }
        events(levelsCsv, eventsCsv, levels, out);
        membership(rows(eventsCsv), byId, whole, out);
        if (spansCsv != null) {
            spans(levels, rows(spansCsv), out);
        }
        return out;
    }

    // A row's parent: there, one level broader, holding its time, of its theme; or a root by design.
    private static void parent(final Map<String, String> row,
                               final Map<String, Map<String, String>> byId,
                               final List<String> out) {
        final String id = id(row);
        final int level = level(row);
        final String parentId = cell(row, "parent");
        final boolean marker = "minor part".equals(cell(row, "kind"));
        if (parentId.isEmpty()) {
            if (marker) {
                out.add(id + ": a minor part's marker has no parent");
            } else if (level > 1 && !cell(row, "theme").isEmpty()) {
                out.add(id + ": a level-" + level + " row of theme " + cell(row, "theme") + " has no parent");
            }
            return;
        }
        final Map<String, String> parent = byId.get(parentId);
        if (parent == null) {
            out.add(id + ": its parent " + parentId + " isn't in the table");
            return;
        }
        if (level == 1 && !marker) {
            out.add(id + ": a level-1 row has a parent, " + parentId);
        }
        if (marker
                ? level(parent) != 1
                : level(parent) >= level) {
            out.add(id + ": its parent " + parentId + " is at level " + level(parent) + ", it at " + level);
        }
        final Long start = millis(cell(row, "start"));
        final Long end = millis(cell(row, "end"));
        final Long from = millis(cell(parent, "start"));
        final Long to = millis(cell(parent, "end"));
        if (start == null || end == null || from == null || to == null) {
            out.add(id + ": it or its parent " + parentId + " has a time that doesn't read");
        } else if (start < from || end > to) {
            out.add(id + ": its time " + cell(row, "start") + " to " + cell(row, "end") + " isn't within its parent "
                    + parentId + "'s, " + cell(parent, "start") + " to " + cell(parent, "end"));
        }
        if (!cell(row, "theme").equals(cell(parent, "theme"))) {
            out.add(id + ": its theme " + cell(row, "theme") + " isn't its parent " + parentId + "'s, "
                    + cell(parent, "theme"));
        }
    }

    // Each row's events, as it counts them, are those its events dialog lists for the id the chart gives it.
    private static void events(final String levelsCsv,
                               final String eventsCsv,
                               final List<Map<String, String>> levels,
                               final List<String> out) {
        final List<String> chartIds = GanttCharts.chartIds(levels.stream().map(TimelineInvariants::id).toList());
        for (int i = 0; i < levels.size(); i++) {
            final Map<String, String> row = levels.get(i);
            final boolean period = "period".equals(cell(row, "kind"));
            final String column = period
                    ? TimelineTables.DURING
                    : "events";
            final int said = count(cell(row, column));
            final int listed;
            try {
                listed = SpanEvents.read(new StringReader(levelsCsv), new StringReader(eventsCsv), chartIds.get(i))
                        .getTotal();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            if (said != listed) {
                out.add(id(row) + ": its " + column + " says " + said + " but its events dialog (" + chartIds.get(i)
                        + ") lists " + listed);
            }
        }
    }

    // What events.csv names of each event is in the levels table, and a task's events are of its theme.
    private static void membership(final List<Map<String, String>> events,
                                   final Map<String, Map<String, String>> byId,
                                   final boolean whole,
                                   final List<String> out) {
        final Set<String> said = new HashSet<>();
        for (final Map<String, String> event : events) {
            final String ref = cell(event, "StreamId") + ":" + cell(event, "EventId") + " at " + cell(event, "time");
            final String task = NullSafe.nonBlankStringElse(cell(event, "task"), cell(event, "merged"));
            final String theme = cell(event, "theme");
            if (!task.isEmpty()) {
                final Map<String, String> row = byId.get(task);
                if (row == null) {
                    if (whole && said.add("task " + task)) {
                        out.add(task + ": events.csv names the task (event " + ref + ") but the table hasn't it");
                    }
                } else if (!"2".equals(cell(row, "level"))) {
                    out.add(task + ": events.csv names it as a task but it is at level " + cell(row, "level"));
                } else if (!theme.equals(cell(row, "theme")) && said.add("theme " + task + " " + theme)) {
                    out.add(task + ": its theme is " + cell(row, "theme") + " but its event " + ref + "'s is "
                            + theme);
                }
            }
            if (whole && !theme.isEmpty() && byId.get(theme) == null && said.add("theme " + theme)) {
                out.add(theme + ": events.csv names the theme (event " + ref + ") but the table hasn't it");
            }
        }
    }

    // Each activity's row is a span of spans.csv (or a piece of one), holding as many events.
    private static void spans(final List<Map<String, String>> levels,
                              final List<Map<String, String>> spans,
                              final List<String> out) {
        final Map<String, Map<String, String>> byId = new HashMap<>();
        spans.forEach(span -> byId.putIfAbsent(cell(span, "span"), span));
        for (final Map<String, String> row : levels) {
            if (!SPAN_KINDS.contains(cell(row, "kind"))) {
                continue;
            }
            Map<String, String> span = byId.get(id(row));
            if (span == null) {
                final Matcher piece = PIECE.matcher(id(row));
                span = piece.matches()
                        ? byId.get(piece.group(1))
                        : null;
            }
            if (span == null) {
                out.add(id(row) + ": an activity's row that isn't a span of spans.csv");
            } else if (count(cell(row, "events")) != count(cell(span, "events"))) {
                out.add(id(row) + ": it holds " + cell(row, "events") + " events, its span " + cell(span, "span")
                        + " in spans.csv " + cell(span, "events"));
            }
        }
    }

    private static String id(final Map<String, String> row) {
        return cell(row, "id");
    }

    private static int level(final Map<String, String> row) {
        return count(cell(row, "level"));
    }

    private static String cell(final Map<String, String> row, final String column) {
        return NullSafe.string(row.get(column)).strip();
    }

    private static int count(final String text) {
        try {
            return Integer.parseInt(text);
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    private static Long millis(final String time) {
        try {
            return Instant.parse(time).toEpochMilli();
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    // A CSV table's rows, each by its header's columns.
    private static List<Map<String, String>> rows(final String csv) {
        final List<Map<String, String>> rows = new ArrayList<>();
        try (final CSVParser parser = CSVParser.parse(new StringReader(NullSafe.string(csv)), CSVFormat.DEFAULT)) {
            List<String> header = null;
            for (final CSVRecord record : parser) {
                if (header == null) {
                    header = Arrays.stream(record.values()).map(String::strip).toList();
                    continue;
                }
                final Map<String, String> row = new HashMap<>();
                for (int i = 0; i < header.size() && i < record.size(); i++) {
                    row.put(header.get(i), record.get(i));
                }
                rows.add(row);
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return rows;
    }
}
