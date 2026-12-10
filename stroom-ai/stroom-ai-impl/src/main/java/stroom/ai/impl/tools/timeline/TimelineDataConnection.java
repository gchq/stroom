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

import stroom.dataconnection.shared.CsvSettings;
import stroom.dataconnection.shared.DataColumn;
import stroom.dataconnection.shared.DataColumnType;
import stroom.dataconnection.shared.DataConnectionDoc;
import stroom.dataconnection.shared.DataConnectionType;
import stroom.util.shared.NullSafe;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// How a timeline's table is written as a CSV Data Connection (stroom#6010), so a dashboard can query it: the
/// table's CSV held in the document as it is, each column typed (its times Date, its counts numbers, the rest
/// text), `start` its time field, named for the entity, the period and the table, e.g. `Timeline sam.patel
/// 2026-10-20 to 2026-10-26 (spans)`, and described as the dated snapshot it is.
public final class TimelineDataConnection {

    /// The finest spans' table (`spans.csv`).
    public static final String SPANS = "spans";
    /// The levels' table: themes, tasks and activities (`levels.csv`), written down to a detail ([#DETAILS]).
    public static final String LEVELS = "levels";
    /// What an older Stroom called [#LEVELS], read as it.
    public static final String OLD_LEVELS = "activities";
    /// The tables that can be written.
    public static final List<String> TABLES = List.of(SPANS, LEVELS);
    /// The levels' detail drawn down to the themes (level 1).
    public static final String THEMES = "themes";
    /// The levels' detail drawn down to the tasks (levels 1 and 2), as the chat's chart opens.
    public static final String TASKS = "tasks";
    /// Every level of the levels, down to the activities.
    public static final String ACTIVITIES = "activities";
    /// The levels' details, the broadest first: which of the levels a dashboard's Data Connection holds, chosen
    /// when it is built (decided by the user 2026-11-30).
    public static final List<String> DETAILS = List.of(THEMES, TASKS, ACTIVITIES);
    /// The detail a dashboard of the levels is built at where none is chosen.
    public static final String DEFAULT_DETAIL = TASKS;
    /// The time field: a dashboard's time range keeps the rows starting in it.
    public static final String TIME_FIELD = "start";
    /// The events' time field, and the time of each event.
    public static final String EVENT_TIME_FIELD = "time";
    /// The events' column holding the ids of the bars each event is part of, each between bars (`|a1|m1|s3|`), so a
    /// filter keeps a clicked bar's by containing `|` and its id and `|`.
    public static final String BARS_FIELD = "bars";
    /// The separator around each id in [#BARS_FIELD].
    public static final String BARS_SEPARATOR = "|";
    /// The columns of a timeline's events as a Data Connection holds them, each event once: when, what (its label in
    /// the imperative), its type, host, account and object, its source, its stream and event in Stroom (so a
    /// dashboard's table opens it), and the bars it is part of.
    public static final List<String> EVENT_COLUMNS = List.of(EVENT_TIME_FIELD, "label", "type", "host", "account",
            "object", "source", "StreamId", "EventId", BARS_FIELD);

    private static final String PREFIX = "Timeline ";
    // A name Stroom's explorer takes: its characters, as the UI's name pattern allows them.
    private static final Pattern NOT_IN_NAME = Pattern.compile("[^A-Za-z0-9_\\- .()]");
    // A timeline's name: what is before its table, the table, and any number.
    private static final Pattern NUMBERED = Pattern.compile("^(.*) \\(([^() ]+)(?: \\d+)?\\)$");
    private static final Map<String, DataColumnType> SPAN_TYPES = Map.of(
            "start", DataColumnType.DATE,
            "end", DataColumnType.DATE,
            "events", DataColumnType.LONG);
    private static final Map<String, DataColumnType> LEVEL_TYPES = Map.of(
            "start", DataColumnType.DATE,
            "end", DataColumnType.DATE,
            "level", DataColumnType.LONG,
            "events", DataColumnType.LONG,
            "active_minutes", DataColumnType.DOUBLE);

    private TimelineDataConnection() {
        // Static only.
    }

    /// @param table [#SPANS] or [#LEVELS].
    /// @return The table's file in the timeline's folder.
    public static String file(final String table) {
        return SPANS.equals(table)
                ? ActivityTimelineTool.SPANS_FILE
                : ActivityTimelineTool.LEVELS_FILE;
    }

    /// The table's columns, typed: its start and end Date (ISO 8601 instants, as the table has them), its counts
    /// numbers, the rest text (a day stays text, as it is a lane's name).
    ///
    /// @param table [#SPANS] or [#LEVELS].
    /// @return The columns, in the table's order.
    public static List<DataColumn> columns(final String table) {
        final boolean spans = SPANS.equals(table);
        final List<String> names = spans
                ? TimelineTables.SPAN_COLUMNS
                : TimelineTables.LEVEL_COLUMNS;
        final Map<String, DataColumnType> types = spans
                ? SPAN_TYPES
                : LEVEL_TYPES;
        final List<DataColumn> columns = new ArrayList<>();
        names.forEach(name -> columns.add(new DataColumn(name, types.getOrDefault(name, DataColumnType.TEXT))));
        return List.copyOf(columns);
    }

    /// Checks a table's header is the one its columns are typed for, as a table written by an older Stroom may not
    /// be.
    ///
    /// @param table  [#SPANS] or [#LEVELS].
    /// @param header The table's first line.
    /// @return Why it isn't, or empty if it is.
    public static Optional<String> headerProblem(final String table, final String header) {
        final String expected = String.join(",", columns(table).stream().map(DataColumn::getName).toList());
        final String given = NullSafe.string(header).strip();
        return expected.equals(given)
                ? Optional.empty()
                : Optional.of("its columns are '" + given + "', not '" + expected + "' as this Stroom writes "
                              + "them");
    }

    /// The name of a timeline's Data Connection of the levels at a detail ([#name(String, long, long, ZoneId,
    /// String)]), its table named by the detail where it holds less than every level, e.g. `Timeline sam.patel
    /// 2026-10-20 to 2026-10-26 (tasks)`; `(levels)` for every level, as before the detail was chosen (an older
    /// Stroom's `(activities)` is another table's).
    ///
    /// @param entity The user (or entity).
    /// @param fromMs The period's start.
    /// @param toMs   The period's end.
    /// @param zone   The user's zone.
    /// @param table  [#SPANS] or [#LEVELS].
    /// @param detail For the levels, the detail ([#DETAILS]); ignored for the spans.
    /// @return The name.
    public static String name(final String entity,
                              final long fromMs,
                              final long toMs,
                              final ZoneId zone,
                              final String table,
                              final String detail) {
        final String named = ACTIVITIES.equals(detail(detail))
                ? LEVELS
                : detail(detail);
        return name(entity, fromMs, toMs, zone, SPANS.equals(table)
                ? SPANS
                : named);
    }

    /// The name of a timeline's Data Connection: the entity (with any character a name can't hold made `_`), the
    /// period's first and last days in the user's zone, and the table.
    ///
    /// @param entity The user (or entity).
    /// @param fromMs The period's start.
    /// @param toMs   The period's end (a day's end at midnight is the day before's).
    /// @param zone   The user's zone.
    /// @param table  [#SPANS] or [#LEVELS], or a detail of the levels ([#DETAILS]).
    /// @return The name, e.g. `Timeline sam.patel 2026-10-20 to 2026-10-26 (spans)`.
    public static String name(final String entity,
                              final long fromMs,
                              final long toMs,
                              final ZoneId zone,
                              final String table) {
        return namePrefix(entity) + days(fromMs, toMs, zone) + " (" + table + ")";
    }

    /// @param fromMs A period's start.
    /// @param toMs   Its end (a day's end at midnight is the day before's).
    /// @param zone   The user's zone.
    /// @return Its first and last days in the zone, e.g. `2026-10-20 to 2026-10-26`, or its one day.
    public static String days(final long fromMs, final long toMs, final ZoneId zone) {
        final LocalDate first = Instant.ofEpochMilli(fromMs).atZone(zone).toLocalDate();
        final ZonedDateTime end = Instant.ofEpochMilli(toMs).atZone(zone);
        final LocalDate last = end.toLocalTime().equals(LocalTime.MIDNIGHT) && toMs > fromMs
                ? end.toLocalDate().minusDays(1)
                : end.toLocalDate();
        return first + (!last.isAfter(first)
                ? ""
                : " to " + last);
    }

    /// Says whether a name is that of a timeline's Data Connection of the same entity and table, for any period and
    /// with any number ([#numbered]): an earlier build's, left as it is for the dashboards built on it.
    ///
    /// @param name   A document's name.
    /// @param entity The user (or entity).
    /// @param table  [#SPANS] or [#LEVELS].
    /// @return True if it is.
    public static boolean isFor(final String name, final String entity, final String table) {
        final String text = NullSafe.string(name);
        if (!text.startsWith(namePrefix(entity))) {
            return false;
        }
        // The levels' are named by their table, or (since 2026-11-30) by their detail where it is less than every
        // level.
        final List<String> names = SPANS.equals(table)
                ? List.of(SPANS)
                : List.of(LEVELS, THEMES, TASKS);
        return names.stream().anyMatch(named -> text.endsWith(" (" + named + ")")
                                                || Pattern.compile(" \\(" + Pattern.quote(named) + " \\d+\\)$")
                                                        .matcher(text).find());
    }

    /// The name of the Data Connection of a timeline's events written beside its table's ([#eventsTable]): its
    /// table's name with `, events` in its brackets, e.g. `Timeline sam.patel 2026-10-20 to 2026-10-26 (tasks 2,
    /// events)`.
    ///
    /// @param name The name of the table's Data Connection.
    /// @return The events' name.
    public static String eventsName(final String name) {
        final String text = NullSafe.string(name);
        return text.endsWith(")")
                ? text.substring(0, text.length() - 1) + ", events)"
                : text + " (events)";
    }

    /// @param given A call's detail, or null.
    /// @return The detail it names ([#DETAILS]), ignoring case and space; [#DEFAULT_DETAIL] for none.
    public static String detail(final String given) {
        final String text = NullSafe.trim(given).toLowerCase(Locale.ROOT);
        return DETAILS.contains(text)
                ? text
                : DEFAULT_DETAIL;
    }

    /// @param given A call's detail.
    /// @return True if it names one of [#DETAILS], ignoring case and space.
    public static boolean isDetail(final String given) {
        return DETAILS.contains(NullSafe.trim(given).toLowerCase(Locale.ROOT));
    }

    /// @param detail A detail ([#DETAILS]).
    /// @return It as the chat's chart names it: `Themes`, `Tasks` or `Activities`.
    public static String detailName(final String detail) {
        final String text = detail(detail);
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /// @param detail A detail ([#DETAILS]).
    /// @return The finest level it holds: 1 for the themes, 2 for the tasks; every level for the activities.
    public static int finestLevel(final String detail) {
        return switch (detail(detail)) {
            case THEMES -> 1;
            case TASKS -> 2;
            default -> Integer.MAX_VALUE;
        };
    }

    /// The levels' table as a Data Connection at a detail holds it: its rows of that level and broader, as the chat's
    /// chart draws them at that detail (the tasks: the themes and the tasks); a row of no level only with every
    /// level. The table's rows are kept as they are, in their order.
    ///
    /// @param csv    The levels' table, as written to the workspace.
    /// @param detail The detail ([#DETAILS]).
    /// @return The table at that detail, as CSV; the table as it is for the activities.
    public static String atDetail(final String csv, final String detail) {
        final int finest = finestLevel(detail);
        if (finest == Integer.MAX_VALUE) {
            return csv;
        }
        final StringBuilder sb = new StringBuilder();
        try (final CSVParser parser = CSVParser.parse(new StringReader(NullSafe.string(csv)), CSVFormat.DEFAULT);
                final CSVPrinter printer = new CSVPrinter(sb, CSVFormat.DEFAULT)) {
            int levelIndex = -1;
            for (final CSVRecord record : parser) {
                if (record.getRecordNumber() == 1) {
                    levelIndex = record.toList().indexOf("level");
                    printer.printRecord(record.toList());
                } else if (levelOf(record, levelIndex) <= finest) {
                    printer.printRecord(record.toList());
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return sb.toString();
    }

    // A row's level: its level column's number, or past every level where it has none.
    private static int levelOf(final CSVRecord record, final int levelIndex) {
        if (levelIndex < 0 || levelIndex >= record.size()) {
            return Integer.MAX_VALUE;
        }
        try {
            return Integer.parseInt(record.get(levelIndex).strip());
        } catch (final NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    /// A timeline's name ([#name]) numbered, for a build whose name another build's documents already hold in the
    /// folder (decided with the user 2026-11-30: each build gets its own Data Connection and Visualisation).
    ///
    /// @param name   A timeline's name, numbered or not.
    /// @param number 1 for the name unnumbered; else the number, after the table, e.g. `Timeline sam.patel
    ///               2026-10-20 to 2026-10-26 (spans 2)`.
    /// @return The name with that number.
    public static String numbered(final String name, final int number) {
        final Matcher matcher = NUMBERED.matcher(NullSafe.string(name));
        if (!matcher.matches()) {
            return number <= 1
                    ? name
                    : name + " " + number;
        }
        return matcher.group(1) + " (" + matcher.group(2) + (number <= 1
                ? ""
                : " " + number) + ")";
    }

    /// @param given A call's table argument.
    /// @return The table it names, by its name or the name an older Stroom gave it, or null for none.
    public static String table(final String given) {
        final String text = NullSafe.trim(given);
        if (OLD_LEVELS.equals(text)) {
            return LEVELS;
        }
        return TABLES.contains(text)
                ? text
                : null;
    }

    /// Says whether a Data Connection holds a table's columns as this Stroom writes them: one written by an older
    /// Stroom (e.g. `activity_label` where `theme_label` is now) isn't rewritten under the dashboards built on it.
    ///
    /// @param doc   The Data Connection.
    /// @param table [#SPANS] or [#LEVELS].
    /// @return True if its columns are the table's.
    public static boolean holdsColumns(final DataConnectionDoc doc, final String table) {
        final List<String> names = NullSafe.list(NullSafe.get(doc, DataConnectionDoc::getCsv, CsvSettings::getColumns))
                .stream()
                .map(DataColumn::getName)
                .toList();
        return names.equals(columns(table).stream().map(DataColumn::getName).toList());
    }

    /// The description of a timeline's Data Connection: the dated snapshot it is, of whom, for which period, from
    /// which sources.
    ///
    /// @param snapshot The run.
    /// @param table    [#SPANS] or [#LEVELS].
    /// @return The description.
    public static String description(final TimelineSnapshot snapshot, final String table) {
        return description(snapshot, table, ACTIVITIES);
    }

    /// The description of a timeline's Data Connection ([#description(TimelineSnapshot, String)]), saying which of
    /// the levels it holds.
    ///
    /// @param snapshot The run.
    /// @param table    [#SPANS] or [#LEVELS].
    /// @param detail   For the levels, the detail it holds ([#DETAILS]); ignored for the spans.
    /// @return The description.
    public static String description(final TimelineSnapshot snapshot, final String table, final String detail) {
        final ZoneId zone = zone(snapshot.zone());
        return NullSafe.getOrElse(TimelineCompleteness.lead(snapshot.incomplete()), lead -> lead + " ", "")
               + "A snapshot of " + snapshot.entity() + "'s activity timeline ("
               + (SPANS.equals(table)
                ? "the finest spans: focus sessions, pairs and activity periods"
                : "its levels down to the " + detail(detail) + ": the themes rolled up from the spans, "
                  + themeRows(snapshot) + finerLevels(detail))
               + ") for " + local(snapshot.fromMs(), zone) + " to " + local(snapshot.toMs(), zone) + " (" + zone.getId()
               + "), built by Stroom AI's activity_timeline at " + snapshot.built() + " from "
               + (snapshot.sources().isEmpty()
                ? "its sources"
                : String.join(", ", snapshot.sources()))
               + ". It holds the user's activity, and isn't updated: building the timeline again writes a new one "
               + "beside it. Times are UTC.";
    }

    /// The events of a timeline's table as a Data Connection holds them ([#EVENT_COLUMNS]): every event of its
    /// events table, in time order, with the ids of the table's rows whose events it is ([SpanEvents#bars]), as each
    /// row's events dialog lists them; its type its type else its kind, its object its title else its object.
    ///
    /// @param table  The table as written ([#atDetail] for the levels).
    /// @param events The timeline's `events.csv`.
    /// @return The events, as CSV.
    public static String eventsTable(final String table, final String events) {
        final StringBuilder sb = new StringBuilder();
        try (final CSVPrinter printer = new CSVPrinter(sb, CSVFormat.DEFAULT)) {
            final SpanEvents.Bars bars = SpanEvents.bars(new StringReader(NullSafe.string(table)),
                    new StringReader(NullSafe.string(events)));
            printer.printRecord(EVENT_COLUMNS);
            final List<Integer> order = new ArrayList<>();
            for (int i = 0; i < bars.events().size(); i++) {
                order.add(i);
            }
            order.sort(Comparator.<Integer, String>comparing(i -> cell(bars.events().get(i),
                    EVENT_TIME_FIELD)).thenComparingInt(i -> i));
            for (final int index : order) {
                final Map<String, String> event = bars.events().get(index);
                printer.printRecord(cell(event, EVENT_TIME_FIELD), cell(event, "label"),
                        firstOf(cell(event, "type"), cell(event, "kind")), cell(event, "host"),
                        cell(event, "account"), firstOf(cell(event, "title"), cell(event, "object")),
                        cell(event, "source"), cell(event, "StreamId"), cell(event, "EventId"),
                        bars.ids().get(index).isEmpty()
                                ? ""
                                : BARS_SEPARATOR + String.join(BARS_SEPARATOR, bars.ids().get(index))
                                  + BARS_SEPARATOR);
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return sb.toString();
    }

    /// @return The events' columns, typed: their time Date, the rest text (their ids as Stroom shows them).
    public static List<DataColumn> eventColumns() {
        return EVENT_COLUMNS.stream()
                .map(name -> new DataColumn(name, EVENT_TIME_FIELD.equals(name)
                        ? DataColumnType.DATE
                        : DataColumnType.TEXT))
                .toList();
    }

    /// The description of a timeline's events' Data Connection: the events of which table's Data Connection, and
    /// that table's description (the dated snapshot it is, of whom, for which period, from which sources).
    ///
    /// @param description The description of the table's Data Connection ([#description]).
    /// @param name        The name of the table's Data Connection.
    /// @return The description.
    public static String eventsDescription(final String description, final String name) {
        return "The events of Data Connection '" + name + "', each once with the ids of the bars it is part of ("
               + BARS_FIELD + "), so a dashboard's table lists a clicked bar's events. " + NullSafe.string(description);
    }

    /// A Data Connection's settings holding a timeline's events ([#eventsTable]).
    ///
    /// @param builder     The document's builder.
    /// @param csv         The events, as [#eventsTable] gives them.
    /// @param description Its description ([#eventsDescription]).
    /// @return The builder, with the settings.
    public static DataConnectionDoc.Builder applyEvents(final DataConnectionDoc.Builder builder,
                                                        final String csv,
                                                        final String description) {
        return builder.sourceType(DataConnectionType.CSV)
                .csv(CsvSettings.builder()
                        .header(true)
                        .columns(eventColumns())
                        .data(csv)
                        .build())
                .timeField(EVENT_TIME_FIELD)
                .description(description);
    }

    private static String cell(final Map<String, String> row, final String column) {
        return NullSafe.string(row.get(column)).strip();
    }

    private static String firstOf(final String first, final String second) {
        return first.isEmpty()
                ? second
                : first;
    }

    /// A Data Connection's settings holding a timeline's table.
    ///
    /// @param builder     The document's builder.
    /// @param table       [#SPANS] or [#LEVELS].
    /// @param csv         The table's CSV, as written to the workspace.
    /// @param description Its description ([#description]).
    /// @return The builder, with the settings.
    public static DataConnectionDoc.Builder apply(final DataConnectionDoc.Builder builder,
                                                  final String table,
                                                  final String csv,
                                                  final String description) {
        return builder.sourceType(DataConnectionType.CSV)
                .csv(CsvSettings.builder()
                        .header(true)
                        .columns(columns(table))
                        .data(csv)
                        .build())
                .timeField(TIME_FIELD)
                .description(description);
    }

    /// @param zoneId A zone's id.
    /// @return The zone, or UTC if it can't be read.
    static ZoneId zone(final String zoneId) {
        try {
            return ZoneId.of(NullSafe.nonBlankStringElse(zoneId, "UTC"));
        } catch (final RuntimeException e) {
            return ZoneId.of("UTC");
        }
    }

    // What a detail holds below the themes, for a description.
    private static String finerLevels(final String detail) {
        return switch (detail(detail)) {
            case THEMES -> "";
            case TASKS -> ", and the tasks in them";
            default -> ", the tasks in them and their activities";
        };
    }

    // How the levels' themes are cut into rows, as the chat's chart lanes them.
    private static String themeRows(final TimelineSnapshot snapshot) {
        return switch (TimelineTables.Cut.of(snapshot.lanes(), new TimelineRun.Period(snapshot.fromMs(),
                snapshot.toMs(), null))) {
            case DAY -> "a row per theme per day";
            case WEEK -> "a row per theme per week";
            case NONE -> "a row per stretch of a theme";
            case HOST -> "a row per stretch of a theme on each host";
        };
    }

    private static String namePrefix(final String entity) {
        return PREFIX + NOT_IN_NAME.matcher(NullSafe.string(entity).strip()).replaceAll("_") + " ";
    }

    private static String local(final long ms, final ZoneId zone) {
        return Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime().toString().replace('T', ' ');
    }
}
