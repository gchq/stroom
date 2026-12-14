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

package stroom.ai.impl.tools.workspace;

import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.tools.workspace.GanttCharts.Chart;
import stroom.ai.impl.tools.workspace.GanttCharts.Options;
import stroom.ai.impl.tools.workspace.GanttCharts.Row;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.TableEngine;
import stroom.ai.impl.workspace.TableEngine.Format;
import stroom.ai.impl.workspace.TableEngine.Query;
import stroom.ai.impl.workspace.TableEngine.Result;
import stroom.ai.impl.workspace.TableJoin;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiChartMarkers;
import stroom.ai.shared.AiToolCategory;
import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGanttParser;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/// `gantt_chart`: draws a workspace table of times as a timeline in the chat, as a ```` ```mermaid ```` `gantt`
/// block ([GanttCharts]) kept with the result, the agent given only a marker of it ([AiChartMarkers]) to place in
/// its reply, where the chat draws the block with its own renderer: the agent never retypes it (seen in chat 197:
/// 46,000 characters, 200 bars, most of the time the answer took). The chat draws only this kind of chart: for any
/// other the agent offers a dashboard.
public class GanttChartTool extends AbstractWorkspaceTool {

    public static final String NAME = "gantt_chart";
    /// What a title given ends with where what it charts is incomplete (as activity_timeline gives it): kept whole
    /// after the title is cut short, and drawn by the chat below the title with the time zone, apart from it.
    public static final String INCOMPLETE_NOTE = " (incomplete)";
    /// The column of a table's levels of detail, drawn a level at a time in the chat.
    static final String LEVEL_COLUMN = "level";
    /// The column of a row's id, which its finer rows name as their parent.
    static final String ID_COLUMN = "id";
    /// The column of a row's parent, one level broader.
    static final String PARENT_COLUMN = "parent";
    /// The columns saying what a row is or how it was made, the first with a value in a row shown when its bar is
    /// pointed at: a description, the model's reason, or code's rule (as a timeline's levels table has them).
    static final List<String> ABOUT_COLUMNS = List.of("description", "reason", "how");
    /// The column of how many events a row holds, shown when its bar is pointed at.
    static final String EVENTS_COLUMN = "events";
    /// The column of what kind of span a row of a level is (e.g. `theme`), which the chat can colour it by.
    static final String KIND_COLUMN = "kind";
    /// The column naming the theme a row of a level is part of (as a timeline's levels table has it): the rows of
    /// one theme (its pieces, a bar a day or between long gaps, each labelled by its own children) are kept as one
    /// label, or shown as Other together, and share a colour (decided by the user 2026-11-29).
    static final String SERIES_COLUMN = "theme_label";
    /// The column of what was done in a row of a level (as a timeline's levels table has it, e.g. `View`), which the
    /// chat can colour it by (decided by the user 2026-11-29).
    static final String ACTION_COLUMN = "action";
    /// The column of how many minutes of a row's time were active (e.g. a timeline's activity, from its first span
    /// to its last), shown with its length when its bar is pointed at.
    static final String ACTIVE_COLUMN = "active_minutes";
    /// The column of how many events fell during a row's time where it is a state from its start event to its end
    /// (a timeline's period), which its events table lists, beside the two it is made of.
    static final String DURING_COLUMN = "events_during";
    /// The column saying what the event a row starts at was of (its object or title).
    static final String START_DETAIL_COLUMN = "start_detail";
    /// The column saying what the event a row ends at was of.
    static final String END_DETAIL_COLUMN = "end_detail";
    /// The column of the event in Stroom a row starts at, as `StreamId:EventId`, which the chat opens from the chart.
    static final String START_REF_COLUMN = "start_ref";
    /// The column of the event in Stroom a row ends at, as `StreamId:EventId`.
    static final String END_REF_COLUMN = "end_ref";
    /// The columns of a row's own event in Stroom (a table of events), the event it starts at where it has no
    /// [#START_REF_COLUMN].
    static final List<String> EVENT_COLUMNS = List.of("StreamId", "EventId");
    static final String START_ARG = "start";
    static final String END_ARG = "end";
    static final String LABEL_ARG = "label";
    static final String LANE_ARG = "lane";
    /// The lane argument drawing every row in one lane, where the table has no column of that name.
    public static final String ONE_LANE = "none";
    /// The name of that one lane.
    public static final String ONE_LANE_NAME = "All";
    static final String START_EVENT_ARG = "start_event";
    static final String END_EVENT_ARG = "end_event";
    static final String TITLE_ARG = "title";
    static final String TOP_ARG = "top";
    static final String MIN_SECONDS_ARG = "min_seconds";
    static final String MERGE_SECONDS_ARG = "merge_seconds";
    /// Bars shorter than this are left out unless the call says otherwise.
    static final int DEFAULT_MIN_SECONDS = 60;
    /// Bars of a label this close are merged unless the call says otherwise.
    static final int DEFAULT_MERGE_SECONDS = 300;
    /// What the result says the chat draws, and what it doesn't.
    public static final String CHAT_DRAWS = "The chat draws only timelines (Mermaid gantt). For any other kind of "
                                            + "chart (a heat map, network, pie, bars or lines, a map) offer only a "
                                            + "dashboard (propose_dashboard, or propose_visualisation for the "
                                            + "attached one), never a chat chart that approximates it.";
    /// What the result tells the agent to do with the chart's marker, after the marker.
    public static final String PLACE_MARKER = " on a line of its own in your reply where the chart is to go: the "
                                              + "chat draws the chart there (it is kept with this result). Don't "
                                              + "retype or describe the chart, or write chart code.";
    /// The hex digits of a chart's id: of a hash of its block, so the same chart has the same id.
    static final int CHART_ID_LENGTH = 12;
    // A date as a lane holds it, e.g. a table's day column.
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    /// @param workspace The chats' workspaces, which the tool reads and writes.
    @Inject
    public GanttChartTool(final ChatWorkspace workspace) {
        super(workspace);
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CORE;
    }

    @Override
    public boolean isChatOnly() {
        // Its block is drawn by the chat; a client over /mcp is offered the dashboard tools for charts.
        return true;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description(ToolDescription.builder()
                        .general("Draws a table of times as a timeline in the chat: gives a [chart:<id>] line "
                                 + "to put in your reply, where the chat draws the chart (a bar from each "
                                 + "row's start to its end, a marker where it has no end, a section per lane or "
                                 + "per day, a colour per label). Large tables are folded to stay readable (bars "
                                 + "of a label merged, short ones left out, the top labels kept and the rest as "
                                 + "Other), the result saying how. A table with level, id and parent columns is "
                                 + "drawn a level of detail at a time (its kind column colouring it by kind); its "
                                 + "description (or reason, or how), events, active_minutes, start_detail and "
                                 + "end_detail columns show when a bar is pointed at; its start_ref and end_ref "
                                 + "(StreamId:EventId), or StreamId and EventId, columns let the user open the "
                                 + "events from the chart. Never write chart code yourself.")
                        .chatOnly(" Where a timeline is asked for and the user hasn't said where, ask them "
                                  + "(ask_user): in the chat, or a dashboard (propose_visualisation, kind "
                                  + "timeline, from the same columns). " + CHAT_DRAWS)
                        .build())
                .parameters(ObjectSchema.builder()
                        .addStringProperty(PATH_ARG, ToolDescription.builder()
                                .general("The table")
                                .chatOnly(", e.g. /outputs/sessions.csv")
                                .general(".")
                                .build())
                        .addStringProperty(START_ARG, "The column of each row's start time (ISO 8601, UTC if no "
                                                      + "zone, or epoch ms).")
                        .addStringProperty(END_ARG, "The column of each row's end time; a row without one is a "
                                                    + "marker.")
                        .addStringProperty(LABEL_ARG, "The column naming what each row is (e.g. the "
                                                      + "application).")
                        .addStringProperty(LANE_ARG, "The column of each row's lane (e.g. the host); default a "
                                                     + "lane per day; none for one lane.")
                        .addStringProperty(START_EVENT_ARG, "The column naming the event each row starts at "
                                                            + "(e.g. Logon-User), shown on its start marker.")
                        .addStringProperty(END_EVENT_ARG, "The column naming the event each row ends at.")
                        .addStringProperty(TITLE_ARG, "What the chart shows.")
                        .addIntegerProperty(TOP_ARG, "The most labels kept, 1 to " + GanttCharts.MAX_TOP
                                                     + " (default); the rest are Other.")
                        .addIntegerProperty(MIN_SECONDS_ARG, "Bars shorter than this are left out (default "
                                                             + DEFAULT_MIN_SECONDS + ").")
                        .addIntegerProperty(MERGE_SECONDS_ARG, "Bars of a label in a lane this close are merged "
                                                               + "(default " + DEFAULT_MERGE_SECONDS + ").")
                        .addStringProperty(UserTimeZones.ARG, UserTimeZones.DESCRIPTION)
                        .required(PATH_ARG, START_ARG, LABEL_ARG)
                        .build())
                .build();
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        final WorkspacePath path = pathArg(request, PATH_ARG);
        final ToolTimeZone zone = timeZone(request, context);
        final Spec spec = new Spec(required(request, START_ARG), stringArg(request, END_ARG),
                required(request, LABEL_ARG), stringArg(request, LANE_ARG), stringArg(request, START_EVENT_ARG),
                stringArg(request, END_EVENT_ARG), stringArg(request, TITLE_ARG), intArg(request, TOP_ARG),
                intArg(request, MIN_SECONDS_ARG), intArg(request, MERGE_SECONDS_ARG));
        final Drawn drawn = draw(sessionWorkspace(context), path, spec, zone);
        return ToolResult.text(drawn.text()).withChart(drawn.id(), drawn.mermaid());
    }

    /// Draws a workspace table as gantt_chart does: its result, with the marker to put in the reply and what was
    /// folded, and the chart.
    ///
    /// @param workspace The chat's workspace.
    /// @param path      The table.
    /// @param spec      Its columns and how to draw them.
    /// @param zone      The time zone to draw its times in.
    /// @return The result, as gantt_chart gives it, and the chart its marker is of, to keep with the result
    /// ([ToolResult#withChart]).
    /// @throws WorkspaceException if the table, or a column, isn't there, or it has no row to draw.
    public static Drawn draw(final SessionWorkspace workspace,
                              final WorkspacePath path,
                              final Spec spec,
                              final ToolTimeZone zone) {
        TableTool.refuseUnlessATable(path);
        final Result table = TableEngine.run(workspace.localFile(path), Format.forPath(path),
                new Query(List.of(), List.of(), List.of(), List.of(), false, false, List.of(), null));
        final List<String> columns = table.columns();
        final int start = TableEngine.index(spec.start(), columns);
        final int label = TableEngine.index(spec.label(), columns);
        final int end = column(spec.end(), columns);
        // One lane asked for (no column of that name): every row in it, no day sections.
        final boolean oneLane = ONE_LANE.equalsIgnoreCase(NullSafe.trim(spec.lane()))
                                && columns.stream().noneMatch(ONE_LANE::equalsIgnoreCase);
        final int givenLane = oneLane
                ? -1
                : column(spec.lane(), columns);
        final int startEvent = column(spec.startEvent(), columns);
        final int endEvent = column(spec.endEvent(), columns);
        // A table with levels of detail (its level, id and parent columns, as a timeline's activity levels have) is
        // drawn a level at a time in the chat.
        final int[] levels = {named(LEVEL_COLUMN, columns), named(ID_COLUMN, columns), named(PARENT_COLUMN,
                columns), named(KIND_COLUMN, columns), named(SERIES_COLUMN, columns),
                named(ACTION_COLUMN, columns)};
        final AboutColumns about = AboutColumns.in(columns);
        final RefColumns refs = RefColumns.in(columns);

        if (table.rows().isEmpty()) {
            throw new WorkspaceException(path + " has no rows, so there is nothing to draw.");
        }
        final List<String> folded = new ArrayList<>();
        // A lane of dates (a table's days, cut in whatever zone it was written in) is drawn as the days of the
        // chart's zone, so a section holds the bars its times say are of that day.
        final int lane;
        if (givenLane >= 0 && isDates(table.rows(), givenLane)) {
            lane = -1;
            folded.add("The lane " + columns.get(givenLane) + " holds dates, so its sections are the days in "
                       + zone.id() + ", as the bars' times are.");
        } else {
            lane = givenLane;
        }
        final List<Row> drawnRows = rows(table.rows(), start, end, label, lane, startEvent, endEvent, levels,
                about, refs, columns, folded);
        final List<Row> rows = oneLane
                ? inOneLane(drawnRows)
                : drawnRows;
        if (rows.isEmpty()) {
            throw new WorkspaceException("No row of " + path + " has a start time that could be read in "
                                         + columns.get(start) + ", so there is nothing to draw.");
        }
        final Options options = new Options(spec.title(), zone, lane >= 0 || oneLane,
                orDefault(spec.top(), GanttCharts.MAX_TOP),
                Math.max(0, orDefault(spec.minSeconds(), DEFAULT_MIN_SECONDS)),
                Math.max(0, orDefault(spec.mergeSeconds(), DEFAULT_MERGE_SECONDS)), spec.rangeFrom(),
                spec.rangeTo());
        final Chart chart = GanttCharts.write(rows, options);
        folded.addAll(chart.folded());
        final String mermaid = withTable(chart.mermaid(), path);
        final String id = chartId(mermaid);
        // The rows' own offsets, not today's.
        final long from = rows.stream().mapToLong(Row::start).min().orElseThrow();
        final long to = rows.stream().mapToLong(row -> Objects.requireNonNullElse(row.end(), row.start())).max()
                .orElseThrow();
        return new Drawn(result(chart, AiChartMarkers.marker(id), folded, path, table.rows().size(),
                zone.stated(from, to)), id, mermaid);
    }

    /// @param mermaid A chart's block, as [GanttCharts#write] writes it.
    /// @param path    The table it was drawn from.
    /// @return It naming the table (`%% table <path>`, after its axis format), for the chat to list a bar's events
    /// from the events table beside it (chat 197, 2026-11-29); as it was where the path holds a character the
    /// block can't.
    static String withTable(final String mermaid, final WorkspacePath path) {
        final String text = path.path();
        final boolean writable = text.chars().noneMatch(c -> c < ' '
                                                             || MermaidGanttParser.SYNTAX_CHARACTERS.indexOf(c) >= 0);
        final int axis = mermaid.indexOf("\n    axisFormat ");
        final int after = axis < 0
                ? -1
                : mermaid.indexOf('\n', axis + 1);
        if (!writable || after < 0) {
            return mermaid;
        }
        return mermaid.substring(0, after + 1) + "    %% table " + text + "\n" + mermaid.substring(after + 1);
    }

    /// @param mermaid A chart's Mermaid block.
    /// @return Its id: the first [#CHART_ID_LENGTH] hex digits of its SHA-256 hash, so the same chart has the same
    /// id and two charts in a chat (almost) never do.
    static String chartId(final String mermaid) {
        try {
            final byte[] hash = MessageDigest.getInstance("SHA-256").digest(mermaid.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, CHART_ID_LENGTH);
        } catch (final NoSuchAlgorithmException e) {
            // Every Java has SHA-256.
            throw new IllegalStateException(e);
        }
    }

    // The rows, each in the one lane.
    private static List<Row> inOneLane(final List<Row> rows) {
        return rows.stream()
                .map(row -> new Row(row.start(), row.end(), row.label(), ONE_LANE_NAME, row.startEvent(),
                        row.endEvent(), row.level(), row.id(), row.parent(), row.open(), row.about(), row.kind(),
                        row.startRef(), row.endRef(), row.series(), row.action()))
                .toList();
    }

    // The rows with a start time, each row without one, or ending before it starts, counted as left out.
    private static List<Row> rows(final List<List<String>> cells,
                                  final int start,
                                  final int end,
                                  final int label,
                                  final int lane,
                                  final int startEvent,
                                  final int endEvent,
                                  final int[] levels,
                                  final AboutColumns about,
                                  final RefColumns refs,
                                  final List<String> columns,
                                  final List<String> folded) {
        final List<Row> rows = new ArrayList<>();
        int noStart = 0;
        int backwards = 0;
        long latest = Long.MIN_VALUE;
        final List<Integer> open = new ArrayList<>();
        for (final List<String> row : cells) {
            final Long from = TableJoin.millis(cell(row, start));
            if (from == null) {
                noStart++;
                continue;
            }
            // A row with an end column and none in it is still open: drawn to the end of the data's time.
            final boolean noEnd = end >= 0 && NullSafe.isBlankString(cell(row, end));
            final Long to = end < 0 || noEnd
                    ? null
                    : TableJoin.millis(cell(row, end));
            if (to != null && to < from) {
                backwards++;
                continue;
            }
            // The data's time ends at the latest start or end of the rows drawn.
            latest = Math.max(latest, Math.max(from, Objects.requireNonNullElse(to, from)));
            if (noEnd) {
                open.add(rows.size());
            }
            rows.add(new Row(from, to, cell(row, label), lane < 0
                    ? null
                    : cell(row, lane), startEvent < 0
                    ? null
                    : cell(row, startEvent), endEvent < 0
                    ? null
                    : cell(row, endEvent), level(row, levels[0]), levels[0] < 0 || levels[1] < 0
                    ? null
                    : cell(row, levels[1]), levels[0] < 0 || levels[2] < 0
                    ? null
                    : cell(row, levels[2]), false, about.aboutOf(row), levels[0] < 0 || levels[3] < 0
                    ? null
                    : cell(row, levels[3])).withRefs(refs.startOf(row), refs.endOf(row)).withSeries(levels[0] < 0
                    || levels[4] < 0
                    ? null
                    : cell(row, levels[4])).withAction(levels[0] < 0 || levels[5] < 0
                    ? null
                    : cell(row, levels[5])));
        }
        for (final int i : open) {
            final Row row = rows.get(i);
            // Still open: no event ends it.
            rows.set(i, new Row(row.start(), Math.max(row.start(), latest), row.label(), row.lane(), row.startEvent(),
                    null, row.level(), row.id(), row.parent(), true, row.about(), row.kind(), row.startRef(), null,
                    row.series(), row.action()));
        }
        if (!open.isEmpty()) {
            folded.add("Drew " + open.size() + " row(s) with no end in " + columns.get(end) + " to the end of the "
                       + "data's time, marked active (still open).");
        }
        if (noStart > 0) {
            folded.add("Left out " + noStart + " row(s) with no time in " + columns.get(start)
                       + " that could be read.");
        }
        if (backwards > 0) {
            folded.add("Left out " + backwards + " row(s) ending before they start.");
        }
        return rows;
    }

    private static String result(final Chart chart,
                                 final String marker,
                                 final List<String> folded,
                                 final WorkspacePath path,
                                 final int rowCount,
                                 final String zoneStated) {
        final StringBuilder sb = new StringBuilder("Put ").append(marker).append(PLACE_MARKER).append("\n\n");
        sb.append(chart.bars()).append(" bar(s) and ").append(chart.markers()).append(" marker(s) in ")
                .append(chart.sections()).append(" section(s), from ").append(rowCount).append(" row(s) of ")
                .append(path).append(", the whole table.");
        if (folded.isEmpty()) {
            sb.append(" Nothing was folded.");
        } else {
            sb.append(" Folded to stay readable (say so with the chart):");
            folded.forEach(line -> sb.append("\n- ").append(line));
        }
        sb.append("\n\n").append(zoneStated).append("\n\n").append(CHAT_DRAWS);
        return sb.toString();
    }

    // A row's level of detail, 1 to the parser's deepest; 0 for none (no level column, or no number in it).
    private static int level(final List<String> row, final int column) {
        if (column < 0) {
            return 0;
        }
        try {
            final int level = Integer.parseInt(cell(row, column).strip());
            return level >= 1 && level <= MermaidGanttParser.MAX_LEVEL
                    ? level
                    : 0;
        } catch (final RuntimeException e) {
            return 0;
        }
    }

    // The index of a column of that name, any case, or -1 if the table has none.
    private static int named(final String name, final List<String> columns) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).equalsIgnoreCase(name)) {
                return i;
            }
        }
        return -1;
    }

    // The index of a column, or -1 if none is named.
    private static int column(final String name, final List<String> columns) {
        return name == null
                ? -1
                : TableEngine.index(name, columns);
    }

    // True if every row's value in a column is a date (yyyy-MM-dd), and some row has one.
    private static boolean isDates(final List<List<String>> cells, final int column) {
        boolean any = false;
        for (final List<String> row : cells) {
            final String value = cell(row, column);
            if (value == null || value.isBlank()) {
                continue;
            }
            if (!DATE.matcher(value.strip()).matches()) {
                return false;
            }
            any = true;
        }
        return any;
    }

    private String required(final ToolCall request, final String name) {
        final String value = stringArg(request, name);
        if (value == null) {
            throw new WorkspaceException("Give " + name + ": the column of the table to use.");
        }
        return value;
    }

    private static String cell(final List<String> row, final int index) {
        return index < row.size()
                ? row.get(index)
                : null;
    }

    private static int orDefault(final Integer value, final int other) {
        return value == null
                ? other
                : value;
    }


    // --------------------------------------------------------------------------------


    /// A table drawn as gantt_chart draws it.
    ///
    /// @param text    The result, as gantt_chart gives it, with the chart's marker in it.
    /// @param id      The chart's id, as its marker gives it.
    /// @param mermaid The chart's Mermaid block, without its fence.
    public record Drawn(String text, String id, String mermaid) {

    }


    // --------------------------------------------------------------------------------


    /// The columns of a table to draw, and how to draw them.
    ///
    /// @param start        The column of each row's start time.
    /// @param end          The column of each row's end time, or null for markers.
    /// @param label        The column naming what each row is.
    /// @param lane         The column of each row's lane, [#ONE_LANE] for one lane, or null for a lane per day.
    /// @param startEvent   The column naming the event each row starts at, or null.
    /// @param endEvent     The column naming the event each row ends at, or null.
    /// @param title        What the chart shows, or null.
    /// @param top          The most labels kept, or null for the default.
    /// @param minSeconds   Bars shorter than this are left out, or null for the default.
    /// @param mergeSeconds Bars of a label in a lane this close are merged, or null for the default.
    /// @param rangeFrom    The start of the range of time the chart is of (a timeline's period), named after its
    ///                     title, in epoch milliseconds; null for its rows' first time.
    /// @param rangeTo      Its end; null for its rows' last time.
    public record Spec(String start,
                       String end,
                       String label,
                       String lane,
                       String startEvent,
                       String endEvent,
                       String title,
                       Integer top,
                       Integer minSeconds,
                       Integer mergeSeconds,
                       Long rangeFrom,
                       Long rangeTo) {

        /// Of its rows' range of time.
        ///
        /// @param start        The start column.
        /// @param end          The end column, or null.
        /// @param label        The label column.
        /// @param lane         The lane column, [#ONE_LANE], or null.
        /// @param startEvent   The start event column, or null.
        /// @param endEvent     The end event column, or null.
        /// @param title        What the chart shows, or null.
        /// @param top          The most labels kept, or null.
        /// @param minSeconds   The shortest bar kept, or null.
        /// @param mergeSeconds How close bars of a label are merged, or null.
        public Spec(final String start,
                    final String end,
                    final String label,
                    final String lane,
                    final String startEvent,
                    final String endEvent,
                    final String title,
                    final Integer top,
                    final Integer minSeconds,
                    final Integer mergeSeconds) {
            this(start, end, label, lane, startEvent, endEvent, title, top, minSeconds, mergeSeconds, null, null);
        }
    }


    // --------------------------------------------------------------------------------


    // The table's columns of what more a row says of itself, each -1 where it has none.
    private record AboutColumns(List<Integer> text,
                                int events,
                                int startDetail,
                                int endDetail,
                                int active,
                                int during) {

        private static AboutColumns in(final List<String> columns) {
            return new AboutColumns(ABOUT_COLUMNS.stream().map(name -> named(name, columns)).filter(i -> i >= 0)
                    .toList(), named(EVENTS_COLUMN, columns), named(START_DETAIL_COLUMN, columns),
                    named(END_DETAIL_COLUMN, columns), named(ACTIVE_COLUMN, columns), named(DURING_COLUMN, columns));
        }

        // What a row says of itself, or null for nothing: the first of its about columns with a value, its count
        // of events where it is one, and its start and end details.
        private MermaidGantt.About aboutOf(final List<String> row) {
            final String about = text.stream().map(i -> cell(row, i)).filter(NullSafe::isNonBlankString)
                    .findFirst().map(String::strip).orElse(null);
            final MermaidGantt.About known = new MermaidGantt.About(about, count(at(row, events)),
                    stripped(at(row, startDetail)), stripped(at(row, endDetail)), seconds(at(row, active)),
                    count(at(row, during)));
            return known.isEmpty()
                    ? null
                    : known;
        }

        private static String at(final List<String> row, final int column) {
            return column < 0
                    ? null
                    : cell(row, column);
        }

        private static int count(final String value) {
            if (NullSafe.isBlankString(value)) {
                return -1;
            }
            try {
                return Math.max(-1, Integer.parseInt(value.strip()));
            } catch (final NumberFormatException e) {
                return -1;
            }
        }

        // Minutes (a decimal) as whole seconds; -1 for none, or none that can be read.
        private static long seconds(final String minutes) {
            if (NullSafe.isBlankString(minutes)) {
                return -1;
            }
            try {
                final double value = Double.parseDouble(minutes.strip());
                return value < 0 || Double.isNaN(value) || Double.isInfinite(value)
                        ? -1
                        : Math.round(value * 60);
            } catch (final NumberFormatException e) {
                return -1;
            }
        }

        private static String stripped(final String value) {
            return NullSafe.isBlankString(value)
                    ? null
                    : value.strip();
        }
    }


    // --------------------------------------------------------------------------------


    // The table's columns of the events in Stroom a row starts and ends at, each -1 where it has none: its start_ref
    // and end_ref, and its own event's StreamId and EventId (a table of events).
    private record RefColumns(int start, int end, int streamId, int eventId) {

        private static RefColumns in(final List<String> columns) {
            return new RefColumns(named(START_REF_COLUMN, columns), named(END_REF_COLUMN, columns),
                    named(EVENT_COLUMNS.get(0), columns), named(EVENT_COLUMNS.get(1), columns));
        }

        // The event a row starts at: its start_ref, else its own event; null for none, or none that reads.
        private MermaidGantt.Ref startOf(final List<String> row) {
            final MermaidGantt.Ref ref = start < 0
                    ? null
                    : MermaidGantt.Ref.parse(cell(row, start));
            if (ref != null || streamId < 0 || eventId < 0) {
                return ref;
            }
            return MermaidGantt.Ref.parse(NullSafe.string(cell(row, streamId)).strip() + ":"
                                          + NullSafe.string(cell(row, eventId)).strip());
        }

        private MermaidGantt.Ref endOf(final List<String> row) {
            return end < 0
                    ? null
                    : MermaidGantt.Ref.parse(cell(row, end));
        }
    }
}
