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

import stroom.ai.shared.AiSpanEvent;
import stroom.ai.shared.AiSpanEvents;
import stroom.util.shared.NullSafe;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

import java.io.IOException;
import java.io.Reader;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// The events a bar of a timeline's chart is made of, for the chat to list in a table when its count of events is
/// clicked (asked for by the user 2026-11-29, chat 197): read from the timeline's `events.csv`, beside the chart's
/// table, by its membership columns ([TimelineTables#MEMBERSHIP_COLUMNS]). A finest span's events name it in `span`,
/// a task's (a thematic span's or run's) in `task` (`merged` in an older Stroom's tables), a theme's in `theme`
/// (`activity` in an older Stroom's tables), a period's in `periods`, and an event of a run is itself
/// (`StreamId:EventId`). A theme or period drawn in pieces (a piece a day, `a1_2`) is made of its events in its
/// piece's time, as the chart's table gives it. In time order, at most a cap of them.
public final class SpanEvents {

    /// The most events listed.
    public static final int MAX_EVENTS = 500;
    /// The events table beside a chart's table.
    public static final String EVENTS_FILE = ActivityTimelineTool.EVENTS_FILE;

    private static final List<String> ID_COLUMNS = List.of("id", "span", "period", "theme", "activity");
    // The theme's column, and what an older Stroom's tables called it.
    private static final List<String> THEME_COLUMNS = List.of("theme", "activity");
    // The task's column, and what an older Stroom's tables called it.
    private static final List<String> TASK_COLUMNS = List.of("task", "merged");

    private SpanEvents() {
        // Static only.
    }

    /// @param table  The chart's table (a timeline's `levels.csv`, `spans.csv`, or a copy of either; an older
    ///               Stroom's `activity-levels.csv` too).
    /// @param events Its timeline's `events.csv`.
    /// @param id     The bar's id.
    /// @param max    The most events listed.
    /// @return The bar's events, in time order, at most `max` of them, with how many there are in all.
    /// @throws IOException if either can't be read.
    public static AiSpanEvents read(final Reader table,
                                    final Reader events,
                                    final String id,
                                    final int max) throws IOException {
        final String wanted = NullSafe.trim(id);
        if (wanted.isEmpty()) {
            return new AiSpanEvents(List.of(), 0, "No bar was given.");
        }
        final Map<String, String> row = row(table, wanted);
        final List<Map<String, String>> direct = new ArrayList<>();
        final List<Map<String, String>> ofActivity = new ArrayList<>();
        final String activity = row == null
                ? ""
                : themeOf(row);
        for (final Map<String, String> event : records(events)) {
            if (isOf(event, wanted)) {
                direct.add(event);
            } else if (!activity.isEmpty() && isOf(event, activity)) {
                ofActivity.add(event);
            }
        }
        // A piece of an activity or period (named by none): its activity's events in its time. An activity's
        // events in the activity column likewise held to its row's time, where it is drawn in pieces.
        final List<Map<String, String>> found = new ArrayList<>(direct.isEmpty()
                ? ofActivity
                : direct);
        if (row != null && (direct.isEmpty() || wanted.equals(activity))) {
            final Long from = millis(row.get("start"));
            final Long to = millis(row.get("end"));
            if (from != null && to != null) {
                found.removeIf(event -> {
                    final Long time = millis(event.get("time"));
                    return time != null && (time < from || time > to);
                });
            }
        }
        found.sort(Comparator.comparing(event -> NullSafe.string(event.get("time"))));
        final List<AiSpanEvent> listed = found.stream()
                .limit(Math.max(0, max))
                .map(SpanEvents::event)
                .toList();
        return new AiSpanEvents(listed, found.size(), found.isEmpty()
                ? "No events of " + wanted + " are in the timeline's events table."
                : null);
    }

    // The chart table's row of the id: by its id column (a level's id, a span's), or null.
    private static Map<String, String> row(final Reader table, final String id) throws IOException {
        for (final Map<String, String> row : records(table)) {
            final String column = ID_COLUMNS.stream().filter(row::containsKey).findFirst().orElse(null);
            if (column == null) {
                return null;
            } else if (id.equals(NullSafe.string(row.get(column)).strip())) {
                return row;
            }
        }
        return null;
    }

    // A CSV table's rows, each by its header's columns.
    private static List<Map<String, String>> records(final Reader reader) throws IOException {
        final List<Map<String, String>> rows = new ArrayList<>();
        try (final CSVParser parser = CSVParser.parse(reader, CSVFormat.DEFAULT)) {
            List<String> header = null;
            for (final CSVRecord record : parser) {
                if (header == null) {
                    header = record.toList().stream().map(String::strip).toList();
                    continue;
                }
                final Map<String, String> row = new HashMap<>();
                for (int i = 0; i < header.size() && i < record.size(); i++) {
                    row.put(header.get(i), record.get(i));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    // True if an event is of the id: named in a membership column, or it is the event.
    private static boolean isOf(final Map<String, String> event, final String id) {
        return words(event.get("span")).contains(id)
               || id.equals(firstColumn(event, TASK_COLUMNS))
               || id.equals(themeOf(event))
               || words(event.get("periods")).contains(id)
               || id.equals(NullSafe.string(event.get("StreamId")).strip() + ":"
                            + NullSafe.string(event.get("EventId")).strip());
    }

    // A row's theme: its theme column's, or the one an older Stroom's table named activity; empty for none.
    private static String themeOf(final Map<String, String> row) {
        return firstColumn(row, THEME_COLUMNS);
    }

    // The value of the first of the columns a row has, stripped; empty for none.
    private static String firstColumn(final Map<String, String> row, final List<String> columns) {
        return columns.stream()
                .map(row::get)
                .filter(Objects::nonNull)
                .map(String::strip)
                .findFirst()
                .orElse("");
    }

    private static List<String> words(final String cell) {
        return NullSafe.isBlankString(cell)
                ? List.of()
                : Arrays.asList(cell.strip().split("\\s+"));
    }

    private static Long millis(final String time) {
        if (NullSafe.isBlankString(time)) {
            return null;
        }
        try {
            return Instant.parse(time.strip()).toEpochMilli();
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    private static AiSpanEvent event(final Map<String, String> event) {
        return new AiSpanEvent(blankAsNull(event.get("time")), blankAsNull(event.get("label")),
                firstOf(event.get("type"), event.get("kind")),
                blankAsNull(event.get("host")), blankAsNull(event.get("account")),
                firstOf(event.get("title"), event.get("object")),
                blankAsNull(event.get("StreamId")), blankAsNull(event.get("EventId")));
    }

    private static String firstOf(final String first, final String second) {
        final String one = blankAsNull(first);
        return one != null
                ? one
                : blankAsNull(second);
    }

    private static String blankAsNull(final String value) {
        return NullSafe.isBlankString(value)
                ? null
                : value.strip();
    }
}
