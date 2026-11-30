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
import stroom.ai.shared.AiSpanEvent;
import stroom.ai.shared.AiSpanEventColumn;
import stroom.ai.shared.AiSpanEventField;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The events a bar of a timeline's chart is made of, for the chat to list in a table when its count of events is
/// clicked (asked for by the user 2026-11-29, chat 197): read from the timeline's `events.csv`, beside the chart's
/// table, by its membership columns ([TimelineTables#MEMBERSHIP_COLUMNS]). A finest span's events name it in `span`,
/// a task's (a thematic span's or run's) in `task` (`merged` in an older Stroom's tables), a theme's in `theme`
/// (`activity` in an older Stroom's tables), a period's in `periods`, and an event of a run is itself
/// (`StreamId:EventId`). A theme or period drawn in pieces (a piece a day, `a1_2`) is made of its events in its
/// piece's time, as the chart's table gives it, as is a task in no theme drawn in parts (`t5`, `t5_2`). In time
/// order, all of them: the chat's table of them pages, sorts and filters them ([SpanEventsView]). Each event has a
/// value in each column of the table ([#columns]): the default ones ([AiSpanEventColumn]), then every other
/// column of the events table (decided by the user 2026-11-30).
public final class SpanEvents {

    /// The events table beside a chart's table.
    public static final String EVENTS_FILE = ActivityTimelineTool.EVENTS_FILE;
    /// What an events table's column's heading is told apart from a default column's by ([#distinctHeading]).
    static final String RAW = "raw";

    private static final List<String> ID_COLUMNS = List.of("id", "span", "period", "theme", "activity");
    // The theme's column, and what an older Stroom's tables called it.
    private static final List<String> THEME_COLUMNS = List.of("theme", "activity");
    // The task's column, and what an older Stroom's tables called it.
    private static final List<String> TASK_COLUMNS = List.of("task", "merged");
    // A level's kinds of a minor part's marker and a run's event.
    private static final String MINOR_PART = "minor part";
    private static final String EVENT_KIND = "event";
    // The tasks' level.
    private static final String TASK_LEVEL = "2";
    // A piece's id: the whole's id, `_` and its number.
    private static final Pattern PIECE = Pattern.compile("(.+)_(\\d+)");
    // The events table's columns a default column shows wherever they have a value, so not columns of their own: a
    // default column falling back to another column (Type to kind, Object to object) leaves that one its own.
    private static final Set<String> SHOWN_BY_DEFAULT_COLUMNS = Set.of("time", "label", "type", "host", "account",
            "title");

    private SpanEvents() {
        // Static only.
    }

    /// @param table  The chart's table (a timeline's `levels.csv`, `spans.csv`, or a copy of either; an older
    ///               Stroom's `activity-levels.csv` too).
    /// @param events Its timeline's `events.csv`.
    /// @param id     The bar's id, as the chart gives it ([GanttCharts#chartIds]: a run's event `73369:9` drawn as
    ///               `t73369_9`, a second row of one id numbered `_2`), or as the table holds it.
    /// @return The bar's events, in time order, their times as the events table holds them (ISO 8601, UTC), with
    /// how many there are; none, saying why, where there are none.
    /// @throws IOException if either can't be read.
    public static AiSpanEvents read(final Reader table,
                                    final Reader events,
                                    final String id) throws IOException {
        final String wanted = NullSafe.trim(id);
        if (wanted.isEmpty()) {
            return new AiSpanEvents(List.of(), 0, "No bar was given.");
        }
        final List<Map<String, String>> rows = records(table).rows();
        final Map<String, String> row = row(rows, wanted);
        final Csv eventsCsv = records(events);
        final Events all = new Events(eventsCsv.rows());
        final List<Integer> found = found(rows, row, row == null
                ? wanted
                : idOf(row), all);
        final Map<String, String> others = otherColumns(eventsCsv.header());
        final List<AiSpanEvent> listed = found.stream()
                .map(index -> event(all.rows().get(index), others))
                .toList();
        return new AiSpanEvents(columns(others), listed, found.size(), found.isEmpty()
                ? "No events of " + wanted + " are in the timeline's events table."
                : null);
    }

    /// Every bar's events at once ([#read], for each of the table's rows): for each event of the events table, in
    /// its order, the ids of the table's rows whose events it is, as each row's events dialog lists them. A row
    /// holds its id once, however many of its id the table has.
    ///
    /// @param table  The chart's table (a timeline's `levels.csv` or `spans.csv`, or a part of either).
    /// @param events Its timeline's `events.csv`.
    /// @return The events, each by its columns, and each one's rows' ids.
    /// @throws IOException if either can't be read.
    public static Bars bars(final Reader table, final Reader events) throws IOException {
        final List<Map<String, String>> rows = records(table).rows();
        final Events all = new Events(records(events).rows());
        final List<List<String>> ids = new ArrayList<>();
        all.rows().forEach(event -> ids.add(new ArrayList<>()));
        for (final Map<String, String> row : rows) {
            final String rowId = idOf(row);
            if (rowId.isEmpty()) {
                continue;
            }
            for (final int index : found(rows, row, rowId, all)) {
                final List<String> of = ids.get(index);
                if (!of.contains(rowId)) {
                    of.add(rowId);
                }
            }
        }
        return new Bars(all.rows(), ids.stream().map(List::copyOf).toList());
    }

    // A row's events, by their indexes in the events table, in time order (then the table's order): those naming
    // its id, as a row of each kind is made of them; the row may be null (an id the table doesn't hold).
    private static List<Integer> found(final List<Map<String, String>> rows,
                                       final Map<String, String> row,
                                       final String rowId,
                                       final Events all) {
        final List<Integer> found = new ArrayList<>(all.of(rowId));
        final String task = row == null
                ? null
                : partedTask(row, rows);
        if (task != null) {
            // A part of a task in no theme cut at midnight (`t5`, `t5_2`): its task's events in its time.
            found.clear();
            all.of(task).stream()
                    .filter(index -> inPart(all.rows().get(index), row, rows, task))
                    .forEach(found::add);
        } else if (row != null) {
            final String theme = themeOf(row);
            if (!found.isEmpty()) {
                // A theme's (or period's) first piece, named by its events: those in its time.
                if (rowId.equals(theme)) {
                    found.removeIf(index -> !inPiece(all.rows().get(index), row, rows));
                }
            } else if (MINOR_PART.equals(cell(row, "kind"))) {
                // A minor part's marker: its span's events.
                final List<String> madeOf = Arrays.asList(cell(row, "made_of").split(";\\s*"));
                final Set<Integer> inSpans = new TreeSet<>();
                madeOf.forEach(span -> inSpans.addAll(all.inSpan(span)));
                found.addAll(inSpans);
            } else if (isPiece(row, theme)) {
                // A piece of a theme or period (named by none): its theme's events in its time.
                all.of(theme).stream()
                        .filter(index -> inPiece(all.rows().get(index), row, rows))
                        .forEach(found::add);
            } else if (EVENT_KIND.equals(cell(row, "kind"))) {
                // An event of a run with no event in Stroom: the run's event at its time.
                final String parent = cell(row, "parent");
                all.ofTask(parent).stream()
                        .filter(index -> cell(all.rows().get(index), "time").equals(cell(row, "start")))
                        .forEach(found::add);
            } else {
                // A piece of an activity cut at midnight (`s12_2`): its span's events.
                final Map<String, String> whole = wholeOf(row, rows);
                if (whole != null) {
                    found.addAll(all.of(idOf(whole)));
                }
            }
        }
        found.sort(Comparator.<Integer, String>comparing(index -> NullSafe.string(all.rows().get(index).get("time")))
                .thenComparingInt(index -> index));
        return found;
    }

    /// @param time     A time.
    /// @param from     A piece's start.
    /// @param to       Its end.
    /// @param endShared True where the next piece of its theme starts as it ends (cut at midnight, or Monday's).
    /// @return True if the time is in the piece: from its start up to its end, its end too unless the next piece
    /// starts there (an instant at a cut is the later piece's, as its day is).
    static boolean inPiece(final long time, final long from, final long to, final boolean endShared) {
        return time >= from && (time < to || (time == to && !endShared));
    }

    // True if an event is in a piece's time ([#inPiece]), a piece of the same theme starting as it ends sharing its
    // end; an event or piece whose time doesn't read is. A piece of a theme in a lane a host
    // ([TimelineTables#BY_HOST_HOW]) holds only its host's (else source's) events, its end shared only by its host's
    // next piece.
    private static boolean inPiece(final Map<String, String> event,
                                   final Map<String, String> piece,
                                   final List<Map<String, String>> rows) {
        final boolean byHost = TimelineTables.BY_HOST_HOW.equals(cell(piece, "how"));
        if (byHost && !cell(piece, "lane").equals(NullSafe.nonBlankStringElse(cell(event, "host"),
                cell(event, "source")))) {
            return false;
        }
        final Long time = millis(event.get("time"));
        final Long from = millis(piece.get("start"));
        final Long to = millis(piece.get("end"));
        if (time == null || from == null || to == null) {
            return true;
        }
        final String theme = themeOf(piece);
        final boolean shared = rows.stream()
                .anyMatch(other -> other != piece && theme.equals(themeOf(other))
                                   && cell(other, "level").equals(cell(piece, "level"))
                                   && !MINOR_PART.equals(cell(other, "kind"))
                                   && (!byHost || cell(other, "lane").equals(cell(piece, "lane")))
                                   && to.equals(millis(other.get("start"))));
        return inPiece(time, from, to, shared);
    }

    // The task a row is a part of, where it is a task's row in no theme drawn in parts (cut at midnight, or Monday's:
    // `t5`, `t5_2`); null for any other row.
    private static String partedTask(final Map<String, String> row, final List<Map<String, String>> rows) {
        if (!TASK_LEVEL.equals(cell(row, "level")) || !themeOf(row).isEmpty()) {
            return null;
        }
        final String id = idOf(row);
        final Matcher piece = PIECE.matcher(id);
        final String task = piece.matches() && isPartOf(piece.group(1), rows)
                ? piece.group(1)
                : id;
        return rows.stream().anyMatch(other -> other != row && isPart(other, task))
                ? task
                : null;
    }

    // True if the task's row is in the table at the task level.
    private static boolean isPartOf(final String task, final List<Map<String, String>> rows) {
        return rows.stream().anyMatch(other -> task.equals(idOf(other)) && TASK_LEVEL.equals(cell(other, "level")));
    }

    // True for a part of the task: its row, or one numbered after it (`t5_2`), at the task level in no theme.
    private static boolean isPart(final Map<String, String> row, final String task) {
        final String id = idOf(row);
        return TASK_LEVEL.equals(cell(row, "level")) && themeOf(row).isEmpty()
               && (id.equals(task) || (id.startsWith(task + "_") && PIECE.matcher(id).matches()));
    }

    // True if an event is in a task's part's time ([#inPiece]), a part of the same task starting as it ends sharing
    // its end; an event or part whose time doesn't read is.
    private static boolean inPart(final Map<String, String> event,
                                  final Map<String, String> part,
                                  final List<Map<String, String>> rows,
                                  final String task) {
        final Long time = millis(event.get("time"));
        final Long from = millis(part.get("start"));
        final Long to = millis(part.get("end"));
        if (time == null || from == null || to == null) {
            return true;
        }
        final boolean shared = rows.stream()
                .anyMatch(other -> other != part && isPart(other, task) && to.equals(millis(other.get("start"))));
        return inPiece(time, from, to, shared);
    }

    // True for a piece of a theme or period: a level-1 row (or one of a table without levels) of a theme.
    private static boolean isPiece(final Map<String, String> row, final String theme) {
        final String level = cell(row, "level");
        return !theme.isEmpty() && (level.isEmpty() || "1".equals(level));
    }

    // The row a piece of an activity cut at midnight (`s12_2`) is of: the row of its id less its number, at its level
    // and of its kind; null for none.
    private static Map<String, String> wholeOf(final Map<String, String> row, final List<Map<String, String>> rows) {
        final Matcher piece = PIECE.matcher(idOf(row));
        if (!piece.matches()) {
            return null;
        }
        return rows.stream()
                .filter(other -> piece.group(1).equals(idOf(other))
                                 && cell(other, "level").equals(cell(row, "level"))
                                 && cell(other, "kind").equals(cell(row, "kind")))
                .findFirst()
                .orElse(null);
    }

    // The chart table's row of the id: the row the chart gives that id ([GanttCharts#chartIds]), else the first
    // whose id column holds it; null for none.
    private static Map<String, String> row(final List<Map<String, String>> rows, final String id) {
        final List<String> chartIds = GanttCharts.chartIds(rows.stream().map(SpanEvents::idOf).toList());
        final int drawn = chartIds.indexOf(id);
        if (drawn >= 0) {
            return rows.get(drawn);
        }
        return rows.stream().filter(row -> id.equals(idOf(row))).findFirst().orElse(null);
    }

    // A row's id: its id column's (a level's id, a span's, a theme's), stripped; empty for none.
    private static String idOf(final Map<String, String> row) {
        return ID_COLUMNS.stream()
                .filter(row::containsKey)
                .findFirst()
                .map(column -> cell(row, column))
                .orElse("");
    }

    private static String cell(final Map<String, String> row, final String column) {
        return NullSafe.string(row.get(column)).strip();
    }

    // A CSV table: its header, and its rows, each by the header's columns.
    private static Csv records(final Reader reader) throws IOException {
        final List<Map<String, String>> rows = new ArrayList<>();
        List<String> header = null;
        try (final CSVParser parser = CSVParser.parse(reader, CSVFormat.DEFAULT)) {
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
        return new Csv(NullSafe.list(header), rows);
    }

    /// @param header The events table's header.
    /// @return Its columns other than those a default column shows ([AiSpanEventColumn]), in its order, each by the
    /// id the table of a bar's events gives it (its name, made unique where it is a default column's id or a blank
    /// name, `_` added), to its name.
    static Map<String, String> otherColumns(final List<String> header) {
        final Set<String> ids = new LinkedHashSet<>();
        for (final AiSpanEventColumn column : AiSpanEventColumn.values()) {
            ids.add(column.getId());
        }
        final Map<String, String> others = new LinkedHashMap<>();
        for (final String name : NullSafe.list(header)) {
            if (NullSafe.isBlankString(name) || SHOWN_BY_DEFAULT_COLUMNS.contains(name) || others.containsValue(name)) {
                continue;
            }
            String id = name;
            while (ids.contains(id)) {
                id = id + "_";
            }
            ids.add(id);
            others.put(id, name);
        }
        return others;
    }

    /// @param others The events table's other columns ([#otherColumns]), by id, to their names.
    /// @return The columns of the table of a bar's events: the default ones, then the events table's others, each
    /// headed by its name made readable ([#readable]), told apart from any heading before it that reads the same
    /// ignoring case ([#distinctHeading]), its id unchanged.
    static List<AiSpanEventField> columns(final Map<String, String> others) {
        final List<AiSpanEventField> columns = new ArrayList<>();
        final Map<String, String> defaultHeadings = new LinkedHashMap<>();
        final Map<String, String> taken = new LinkedHashMap<>();
        for (final AiSpanEventColumn column : AiSpanEventColumn.values()) {
            columns.add(new AiSpanEventField(column.getId(), column.getHeading()));
            defaultHeadings.put(key(column.getHeading()), column.getHeading());
        }
        taken.putAll(defaultHeadings);
        others.forEach((id, name) -> {
            final String heading = distinctHeading(readable(name), defaultHeadings, taken);
            taken.putIfAbsent(key(heading), heading);
            columns.add(new AiSpanEventField(id, heading));
        });
        return columns;
    }

    /// @param heading         An events table's column's heading, made readable.
    /// @param defaultHeadings The default columns' headings, by their lower case.
    /// @param taken           The headings given so far, by their lower case.
    /// @return The heading where none given reads the same, ignoring case. Else, written in the case of the one
    /// before it (asked for by the user 2026-12-01: normalised): where it is a default column's, so the two would
    /// read as one (seen 2026-12-01: the events table's `object` beside the default Object, its title else its
    /// object), with [#RAW] after it, e.g. `Object (raw)` for `object` and `Time (raw)` for `TIME`: the value as the
    /// events table holds it, not as a default column shows it; where it is another column's (`source` and
    /// `SOURCE`), numbered, e.g. `Source 2`; numbered too where that is taken, e.g. `Object (raw 2)`.
    static String distinctHeading(final String heading,
                                  final Map<String, String> defaultHeadings,
                                  final Map<String, String> taken) {
        final String before = taken.get(key(heading));
        if (before == null) {
            return heading;
        }
        final String defaultHeading = defaultHeadings.get(key(heading));
        if (defaultHeading != null) {
            String distinct = defaultHeading + " (" + RAW + ")";
            int number = 2;
            while (taken.containsKey(key(distinct))) {
                distinct = defaultHeading + " (" + RAW + " " + number + ")";
                number++;
            }
            return distinct;
        }
        int number = 2;
        String distinct = before + " " + number;
        while (taken.containsKey(key(distinct))) {
            number++;
            distinct = before + " " + number;
        }
        return distinct;
    }

    // A heading as headings are told apart: ignoring case.
    private static String key(final String heading) {
        return heading.toLowerCase(Locale.ROOT);
    }

    /// @param name A column's name in the events table.
    /// @return Its heading, made readable: `_` a space, a word in camel case split (`StreamId` `Stream Id`, not a
    /// dotted field's path, `EventSource.Device.IP` kept), its first letter upper case (`classified_by`
    /// `Classified by`).
    static String readable(final String name) {
        final String spaced = name.strip().replace('_', ' ').strip();
        if (spaced.isEmpty()) {
            return name;
        }
        final StringBuilder sb = new StringBuilder();
        final boolean split = spaced.indexOf('.') < 0;
        for (int i = 0; i < spaced.length(); i++) {
            final char c = spaced.charAt(i);
            if (split && i > 0 && Character.isUpperCase(c) && Character.isLowerCase(spaced.charAt(i - 1))) {
                sb.append(' ');
            }
            sb.append(c);
        }
        return sb.substring(0, 1).toUpperCase(Locale.ROOT) + sb.substring(1);
    }

    // The events naming an id: in a membership column, or as the event itself.
    private static List<String> namesOf(final Map<String, String> event) {
        final List<String> names = new ArrayList<>(words(event.get("span")));
        names.add(firstColumn(event, TASK_COLUMNS));
        names.add(themeOf(event));
        names.addAll(words(event.get("periods")));
        names.add(NullSafe.string(event.get("StreamId")).strip() + ":" + NullSafe.string(event.get("EventId")).strip());
        return names;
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

    // An event as the table of a bar's events shows it: its value in each default column, then in each other
    // column (by its id, to its name), a blank one left out.
    private static AiSpanEvent event(final Map<String, String> event, final Map<String, String> others) {
        final Map<String, String> values = new LinkedHashMap<>();
        put(values, AiSpanEventColumn.TIME.getId(), event.get("time"));
        put(values, AiSpanEventColumn.EVENT.getId(), event.get("label"));
        put(values, AiSpanEventColumn.TYPE.getId(), firstOf(event.get("type"), event.get("kind")));
        put(values, AiSpanEventColumn.HOST.getId(), event.get("host"));
        put(values, AiSpanEventColumn.ACCOUNT.getId(), event.get("account"));
        put(values, AiSpanEventColumn.OBJECT.getId(), firstOf(event.get("title"), event.get("object")));
        others.forEach((id, name) -> put(values, id, event.get(name)));
        return new AiSpanEvent(values, blankAsNull(event.get("StreamId")), blankAsNull(event.get("EventId")));
    }

    private static void put(final Map<String, String> values, final String id, final String value) {
        final String stripped = blankAsNull(value);
        if (stripped != null) {
            values.put(id, stripped);
        }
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


    // --------------------------------------------------------------------------------


    /// The events of a timeline's events table and the rows of a chart's table whose events each is
    /// ([SpanEvents#bars]).
    ///
    /// @param events The events, each by its columns, in the table's order.
    /// @param ids    For each event, the ids of the rows whose events it is.
    public record Bars(List<Map<String, String>> events, List<List<String>> ids) {

    }


    // A CSV table's header and rows.
    private record Csv(List<String> header, List<Map<String, String>> rows) {

    }


    // The events table, indexed by the ids its membership columns name (as [#namesOf] gives them), the indexes of
    // each id's events in the table's order.
    private static final class Events {

        private final List<Map<String, String>> rows;
        private final Map<String, List<Integer>> byName = new HashMap<>();
        private final Map<String, List<Integer>> bySpan = new HashMap<>();
        private final Map<String, List<Integer>> byTask = new HashMap<>();

        private Events(final List<Map<String, String>> rows) {
            this.rows = rows;
            for (int i = 0; i < rows.size(); i++) {
                final Map<String, String> event = rows.get(i);
                for (final String name : namesOf(event)) {
                    add(byName, name, i);
                }
                for (final String span : words(event.get("span"))) {
                    add(bySpan, span, i);
                }
                add(byTask, firstColumn(event, TASK_COLUMNS), i);
            }
        }

        private static void add(final Map<String, List<Integer>> index, final String name, final int event) {
            if (name.isEmpty()) {
                return;
            }
            final List<Integer> events = index.computeIfAbsent(name, key -> new ArrayList<>());
            if (events.isEmpty() || events.getLast() != event) {
                events.add(event);
            }
        }

        private List<Map<String, String>> rows() {
            return rows;
        }

        // The events naming an id, in the table's order.
        private List<Integer> of(final String id) {
            return byName.getOrDefault(id, List.of());
        }

        // The events of a finest span.
        private List<Integer> inSpan(final String span) {
            return bySpan.getOrDefault(span, List.of());
        }

        // The events of a task.
        private List<Integer> ofTask(final String task) {
            return byTask.getOrDefault(task, List.of());
        }
    }
}
