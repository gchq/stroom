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

package stroom.ai.client;

import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGantt.Section;
import stroom.ai.shared.MermaidGantt.Task;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Draws a Mermaid gantt chart of the subset ([stroom.ai.shared.MermaidGanttParser]) as SVG, in the chat, with
/// Stroom's own code (no Mermaid library, nothing run): a lane per section, a bar per task and a diamond per marker,
/// a time axis below and a legend. A bar shows its title in it where it fits, and a small diamond at each end for its
/// start and end events. Each task, and each of its ends, says which it is (data attributes) for
/// [AiGanttInteraction] to show Stroom's own tooltip of it ([AiGanttTooltips]) when it is pointed at; a legend item
/// or a lane's label cut short keeps its whole name for its tooltip (a lane's label cut from its middle, so the end
/// that tells lanes apart shows). A bar's end, or a marker a click doesn't pin ([#pins]), whose event the block
/// names in Stroom (`%% refs`) keeps the chat's link opening it, for a click to follow. The notes the tools add to
/// a title ("(incomplete)", "(times in ...)") are drawn in a line of their own below it ([#titleParts]). Every text
/// is escaped; the colours and lines are CSS classes, themed for light and dark (`ask-stroom-ai.css`). The layout's
/// maths are here, apart from the markup, so they can be tested.
///
/// Colours: a chart without levels colours each task by its series (`%% series`) or, without one, by its name less
/// the count of events it ends in ([MermaidGantt#withoutCount]; eight colours in the order the series first appear,
/// the rest grey). A chart with levels colours each task by its level-1 activity (the task it belongs to at the
/// broadest level, by that task's series where it names one, so a theme's pieces share a colour: a family shares a
/// colour, so colours never change between levels), or, as the chart's colour scheme chooses, by its kind
/// (`%% level`'s third part: a theme, a run, a focus session...) or by its action (`%% action`: what was done, e.g.
/// View, Execute; ignoring case, the commonest actions of the whole chart coloured, the rest grey as "Other
/// actions"). The order of the colours is of the whole chart,
/// every level, so a series keeps its colour; the legend lists only the series of the tasks the span and level drawn
/// show (decided by the user, 2026-11-28).
///
/// Lanes: tasks are packed into as few rows as don't overlap, a parent always above its children and each family
/// (a task and the tasks under it in its lane) in rows of its own, side by side with other families where they
/// don't overlap in time. A chart whose lanes are all days (sections named `YYYY-MM-DD`, as gantt_chart's "by day"
/// charts are) is drawn on the time of day, midnight to midnight, shared by every lane, each task at its time of
/// day in its day's lane (and in the next day's where it runs past midnight); its zoom is on the time of day too.
/// One whose lanes are all weeks (`Week of YYYY-MM-DD`, each from its Monday, as activity_timeline's levels chart
/// has past a week) is drawn so on the time of the week, Monday to Monday. A day's lane is labelled by its date as
/// people write it ("Wed 28 Oct"), a week's by its Monday's ("Week of Mon 5 Oct").
///
/// Axis: the times closest to the plot, the dates in a second row below them (each date once, at its first tick or
/// at midnight; a first day too short for its date at its first tick has it ending at the next midnight); the step
/// and format of the ticks chosen from the span drawn (seconds, minutes, hours or days), so they are redone on every
/// zoom; a chart of day lanes shows the time of day only; one of week lanes the weekdays in place of the dates.
///
/// Interaction without drawing again ([AiGanttInteraction]): every child-to-parent connector is drawn, hidden until
/// the links are shown or its task is in focus; the task in focus, the links shown and the series picked out are
/// classes the browser changes on the SVG drawn, so the element pointed at stays where it is. The SVG carries its
/// span and plot's bounds as data attributes (and each lane's day, where lanes are days) for the browser to map the
/// pointer to times, a hidden band and its edges' times it shows while dragging, and a hidden guide and label of the
/// time under the pointer.
final class AiGanttChart {

    /// The width a chart is first drawn at in the chat, before it is drawn again at the width it has room for
    /// ([#fitWidth]).
    static final int WIDTH = 720;
    /// The least width a chart is drawn at, e.g. in a small dialog or the side panel (scrolled sideways there).
    static final int MIN_WIDTH = 480;
    /// The least room between two ticks, in pixels, on a chart drawn wider than [#WIDTH].
    static final int TICK_SPACING = 70;
    /// The attribute on the SVG giving the first time of the span drawn (a time of day where lanes are days).
    static final String FROM_ATTRIBUTE = "data-from";
    /// The attribute on the SVG giving the last time of the span drawn.
    static final String TO_ATTRIBUTE = "data-to";
    /// The attribute on the SVG giving the x where the plot starts.
    static final String PLOT_LEFT_ATTRIBUTE = "data-plot-left";
    /// The attribute on the SVG giving the x where the plot ends.
    static final String PLOT_RIGHT_ATTRIBUTE = "data-plot-right";
    /// The attribute on the SVG giving the y where the plot starts.
    static final String PLOT_TOP_ATTRIBUTE = "data-plot-top";
    /// The attribute on the SVG giving the y where the plot's axis ends.
    static final String PLOT_BOTTOM_ATTRIBUTE = "data-plot-bottom";
    /// The attribute on the SVG giving the y where the lanes end (the axis's top).
    static final String LANES_BOTTOM_ATTRIBUTE = "data-lanes-bottom";
    /// The attribute on the SVG giving the width it is drawn at.
    static final String WIDTH_ATTRIBUTE = "data-width";
    /// The attribute on the SVG giving the height it is drawn at.
    static final String HEIGHT_ATTRIBUTE = "data-height";
    /// The attribute on the SVG, `true` where its lanes are days drawn on the time of day.
    static final String DAY_LANES_ATTRIBUTE = "data-day-lanes";
    /// The attribute on the SVG, `true` where its lanes are weeks drawn on the time of the week, Monday first.
    static final String WEEK_LANES_ATTRIBUTE = "data-week-lanes";
    /// The attribute on a lane giving what its times are drawn less (where lanes are days or weeks): a day's lane
    /// its day's first time; a week's its Monday's less [#WEEK_ORIGIN]. Added to a time drawn, it gives the time.
    static final String DAY_ATTRIBUTE = "data-day";
    /// What starts the name of a section that is a week, `Week of YYYY-MM-DD` (its Monday), as activity_timeline's
    /// levels chart names its rows past a week.
    static final String WEEK_PREFIX = "Week of ";
    /// Where a week's lane starts on the time drawn: a Monday's midnight (1970-01-05), so each day of the week drawn
    /// is named as it is.
    static final long WEEK_ORIGIN = 4 * MermaidGantt.MILLIS_PER_DAY;
    /// The attribute on a lane giving its top.
    static final String LANE_TOP_ATTRIBUTE = "data-top";
    /// The attribute on a lane giving its bottom.
    static final String LANE_BOTTOM_ATTRIBUTE = "data-bottom";
    /// The class of a lane's group.
    static final String LANE_CLASS = "ai-gantt-lane";
    /// The attribute on a lane's label giving its section's name, for a click (or Enter) to show only that lane.
    static final String LANE_NAME_ATTRIBUTE = "data-lane";
    /// The class of a lane's label.
    static final String LANE_LABEL_CLASS = "ai-gantt-lane-label";
    /// The class of the band shown over the plot while a span is dragged across it.
    static final String BAND_CLASS = "ai-gantt-band";
    /// The class of the time at the band's left edge while a span is dragged.
    static final String BAND_FROM_CLASS = "ai-gantt-band-from";
    /// The class of the time at the band's right edge while a span is dragged.
    static final String BAND_TO_CLASS = "ai-gantt-band-to";
    /// The class of the faint line under the pointer over the plot.
    static final String GUIDE_CLASS = "ai-gantt-guide";
    /// The class of the label of the time under the pointer.
    static final String POINTER_CLASS = "ai-gantt-pointer";
    /// The class of the label's background.
    static final String POINTER_BACK_CLASS = "ai-gantt-pointer-back";
    /// The class of the label's text.
    static final String POINTER_TEXT_CLASS = "ai-gantt-pointer-text";
    /// The most names with a colour of their own; the rest are grey.
    static final int COLOURS = 8;
    /// The name drawn grey, as the tool writes the names past its top ones.
    static final String OTHER = "Other";
    /// The most ticks on the axis.
    static final int MAX_TICKS = 8;
    /// The attribute on a bar, marker, end, title or legend item giving the series it is of, as its colour's class
    /// (one legend item, so one series, holds the grey names together).
    static final String SERIES_ATTRIBUTE = "data-series";
    /// The class of a legend item, which a click or Enter picks out.
    static final String LEGEND_ITEM_CLASS = "ai-gantt-legend-item";
    /// The class of what isn't of the series picked out.
    static final String DIMMED_CLASS = "ai-gantt--dimmed";
    /// The class of a task's group: its bar or marker, its title and its ends.
    static final String TASK_CLASS = "ai-gantt-task";
    /// The attribute on a task's group giving which task it is in the chart as drawn ([#taskKey]).
    static final String TASK_ATTRIBUTE = "data-task";
    /// The attribute on a task's group giving its id, where it has one.
    static final String TASK_ID_ATTRIBUTE = "data-task-id";
    /// The attribute on a bar's end marker saying which end it is: [#START] or [#END].
    static final String EDGE_ATTRIBUTE = "data-edge";
    /// A bar's start, as [#EDGE_ATTRIBUTE] says it.
    static final String START = "start";
    /// A bar's end, as [#EDGE_ATTRIBUTE] says it.
    static final String END = "end";
    /// The attribute on a bar's end marker, or a marker, whose event is in Stroom: the chat's link opening it
    /// ([#eventLink]), which a click on it follows.
    static final String EVENT_LINK_ATTRIBUTE = "data-event-link";
    /// The attribute on a legend item, or a lane's label, cut short giving its whole text, for its tooltip.
    static final String FULL_TEXT_ATTRIBUTE = "data-full-text";
    /// The class of the line of a title's notes, below it.
    static final String TITLE_NOTE_CLASS = "ai-gantt-title-note";
    /// The class of the task in focus (pointed at or pinned).
    static final String CURRENT_CLASS = "ai-gantt-task--current";
    /// The class of the parent and children of the task in focus.
    static final String RELATED_CLASS = "ai-gantt-task--related";
    /// The class of a child drawn in a shade of its parent's colour, with its shade (1 to [AiGanttHierarchy#SHADES]).
    static final String SHADE_CLASS = "ai-gantt-shade-";
    /// The class of the other tasks while one is in focus.
    static final String FADED_CLASS = "ai-gantt-task--faded";
    /// The class of a connector to a child from its parent (or from the marker before it, of the same parent), a
    /// group of its line and arrowhead in the child's colour, hidden unless the links are shown or it is in focus.
    static final String LINK_CLASS = "ai-gantt-link";
    /// The class of a connector of the task in focus.
    static final String LINK_FOCUS_CLASS = "ai-gantt-link--focus";
    /// The class of a connector from a marker to the next of the same parent in the same lane, in time order.
    static final String LINK_CHAIN_CLASS = "ai-gantt-link--chain";
    /// The class of a connector's line.
    static final String LINK_LINE_CLASS = "ai-gantt-link-line";
    /// The class of a connector's arrowhead, at the child's end.
    static final String LINK_ARROW_CLASS = "ai-gantt-link-arrow";
    /// The attribute on a connector giving its child's id.
    static final String LINK_CHILD_ATTRIBUTE = "data-child";
    /// The attribute on a connector giving its parent's id.
    static final String LINK_PARENT_ATTRIBUTE = "data-parent";
    /// The class of the SVG while every connector is shown.
    static final String LINKS_SHOWN_CLASS = "ai-gantt-svg--links";
    /// The class of the SVG.
    static final String SVG_CLASS = "ai-gantt-svg";
    /// The colour scheme colouring a chart with levels by each task's level-1 theme (the default).
    static final String BY_RELATION = "relation";
    /// The colour scheme colouring a chart with levels by each task's kind.
    static final String BY_KIND = "kind";
    /// The colour scheme colouring a chart with levels by what was done in each task (`%% action`; decided by the
    /// user 2026-11-29): a marker's event's action, a span's events' commonest, the same word as its label shows.
    static final String BY_ACTION = "action";
    /// What the legend calls the actions past the coloured ones, and the tasks of none, by action.
    static final String OTHER_ACTIONS = "Other actions";
    /// The level of detail a chart with levels is first drawn at: the broadest.
    static final int FIRST_LEVEL = 1;

    // The kinds the timeline tables give each tier's bars (TimelineTables' level rows): a theme's, a period's and
    // a minor part's marker; a task's and a run's; the finest spans' and a run's events.
    private static final List<String> THEME_KINDS = List.of("theme", "period", "minor part");
    private static final List<String> TASK_KINDS = List.of("task", "run");
    private static final List<String> ACTIVITY_KINDS = List.of("focus session", "pair", "activity period",
            "key span", "event");

    private static final int PADDING = 12;
    private static final int TITLE_HEIGHT = 26;
    // The line of a title's notes below it.
    private static final int TITLE_NOTE_HEIGHT = 21;
    private static final String NOTE_SEPARATOR = " · ";
    // The note a timeline's title has where it is incomplete, and the first words of the one naming its time zone.
    private static final String INCOMPLETE_NOTE = "incomplete";
    private static final String ZONE_NOTE = "times in ";
    // A range of time and its zone, as the tools write it at a title's end.
    private static final String RANGE_NOTE = "\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2} \u2013 \\d{4}-\\d{2}-\\d{2} "
                                             + "\\d{2}:\\d{2} \\((UTC|GMT [+-]\\d{2}:\\d{2}( / [+-]\\d{2}:\\d{2})*)\\)";
    private static final String ELLIPSIS = "…";
    private static final int LANE_LABEL_WIDTH = 150;
    private static final int LANE_LABEL_CHARS = 22;
    private static final int PLOT_LEFT = PADDING + LANE_LABEL_WIDTH;
    private static final int PLOT_RIGHT_MARGIN = PADDING + 8;
    // Rows and bars tall enough for bar titles at the lane labels' size, 12px (asked for by the user 2026-11-29).
    private static final int ROW_HEIGHT = 22;
    private static final int BAR_HEIGHT = 16;
    // The tallest a bar of a lane shown alone, its rows spread over the chart's height, is drawn.
    private static final int MAX_BAR_HEIGHT = 30;
    private static final int LANE_PADDING = 4;
    // The axis's rows: the times, then the dates below them.
    private static final int TIME_ROW = 14;
    private static final int DATE_ROW = 28;
    private static final int AXIS_HEIGHT = 36;
    private static final int DAY_AXIS_HEIGHT = 22;
    // The room a date on the axis takes, so the first tick's isn't written over the next day's.
    private static final int DATE_LABEL_WIDTH = 100;
    // The room between a first day's date ending before the next midnight and that midnight's date.
    private static final int DATE_GAP = 6;
    private static final int LEGEND_ROW_HEIGHT = 18;
    private static final int LEGEND_SWATCH = 10;
    private static final int LEGEND_CHAR_WIDTH = 7;
    private static final int LEGEND_GAP = 18;
    private static final int LEGEND_NAME_CHARS = 30;
    private static final int MARKER_RADIUS = 5;
    // The gap between a bar and the next row's, either side of the middle between them.
    private static final int LINK_GAP = (ROW_HEIGHT - BAR_HEIGHT) / 2;
    // How far before a child's start a connector comes down (or up) to its row, and its arrowhead's length and half
    // its width.
    private static final int LINK_ELBOW = 10;
    private static final double ARROW_LENGTH = 6;
    private static final double ARROW_HALF_WIDTH = 3.5;
    // A bar's start and end markers, smaller than a milestone's.
    private static final int EDGE_RADIUS = 4;
    // A bar's title: its characters' width (at its font size, 12px, as the lane labels'), the room either side of it,
    // and the fewest characters shown before an ellipsis (fewer aren't legible as a title).
    private static final double BAR_LABEL_CHAR_WIDTH = 7;
    private static final double BAR_LABEL_PADDING = 3;
    private static final int MIN_BAR_LABEL_CHARS = 3;
    // The least gap between two tasks in a row, in pixels.
    private static final double ROW_GAP = 2;
    private static final double MIN_BAR_WIDTH = 2;
    // How far up a task's parents are followed to its activity.
    private static final int MAX_DEPTH = 12;
    private static final long SECOND = 1_000L;
    private static final long MINUTE = 60 * SECOND;
    private static final long HOUR = 60 * MINUTE;
    private static final long DAY = MermaidGantt.MILLIS_PER_DAY;
    private static final long WEEK = 7 * DAY;
    // The steps the axis's ticks may be apart, the least first.
    private static final long[] STEPS = {
            SECOND, 5 * SECOND, 15 * SECOND, 30 * SECOND,
            MINUTE, 5 * MINUTE, 10 * MINUTE, 15 * MINUTE, 30 * MINUTE,
            HOUR, 2 * HOUR, 3 * HOUR, 6 * HOUR, 12 * HOUR,
            DAY, 2 * DAY, 7 * DAY, 14 * DAY, 30 * DAY, 90 * DAY, 365 * DAY};
    private static final String[] MONTHS = {
            "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
    private static final String[] WEEKDAYS = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
    // A day's or a week's lane's date, e.g. "Wed 28 Oct".
    private static final String LANE_DATE_FORMAT = "%a %e %b";
    // Mermaid's axis format when a chart gives none.
    private static final String DEFAULT_AXIS_FORMAT = "%Y-%m-%d";
    private static final String GREY = "ai-gantt-other";

    private AiGanttChart() {
        // Static only.
    }

    /// @param wanted A level of detail asked for.
    /// @param levels The chart's deepest level ([MermaidGantt#maxLevel]).
    /// @return The level to draw it at: the one asked for, kept within [#FIRST_LEVEL] and its deepest.
    static int level(final int wanted, final int levels) {
        return Math.max(FIRST_LEVEL, Math.min(Math.max(FIRST_LEVEL, levels), wanted));
    }

    /// @param level  A level of detail.
    /// @param levels The chart's deepest level.
    /// @return What the detail drop-down calls it: "Themes" for the broadest, "Activities" for the deepest,
    /// "Tasks" for the second of three or more, else "Level n" (decided by the user 2026-11-29: the tiers are
    /// themes, tasks, activities and events, the events the markers and a bar's list of events).
    static String levelName(final int level, final int levels) {
        return levelName(level, levels, null);
    }

    /// @param level  A level of detail.
    /// @param levels The chart's deepest level.
    /// @param gantt  The chart, its levels named by the tier their bars' kinds are of where it says (see
    ///               [#tierOf(String)]), or null to name them by their place alone.
    /// @return The level's name in the detail drop-down: by its bars' tier, so a chart left without its
    /// activities (too many bars) names its second level Tasks, not Activities (the user's chat 202, 2026-11-30),
    /// and a second level of runs alone is Tasks too; else by its place ([#levelName(int, int)]'s rule). By place
    /// for every level where naming by tier would give two levels one name.
    static String levelName(final int level, final int levels, final MermaidGantt gantt) {
        if (gantt == null) {
            return nameByPlace(level, levels);
        }
        final List<String> names = new ArrayList<>();
        for (int each = FIRST_LEVEL; each <= levels; each++) {
            final String byKind = nameByKind(gantt, each);
            names.add(byKind == null
                    ? nameByPlace(each, levels)
                    : byKind);
        }
        if (new HashSet<>(names).size() < names.size() || level < FIRST_LEVEL || level > levels) {
            return nameByPlace(level, levels);
        }
        return names.get(level - FIRST_LEVEL);
    }

    /// @param kind A bar's kind, as the timeline tables write it (`%% level`'s third part).
    /// @return Its tier's name: "Themes" for a level-1 kind (`theme`, `period`, `minor part`), "Tasks" for a
    /// level-2 kind (`task`, `run`), "Activities" for the finest spans' kinds (`focus session`, `pair`,
    /// `activity period`, `key span`, and `event`, a run's event); null for any other kind (e.g. one from a user's
    /// table) or none.
    static String tierOf(final String kind) {
        if (kind == null) {
            return null;
        }
        final String trimmed = kind.trim();
        if (THEME_KINDS.contains(trimmed)) {
            return "Themes";
        } else if (TASK_KINDS.contains(trimmed)) {
            return "Tasks";
        } else if (ACTIVITY_KINDS.contains(trimmed)) {
            return "Activities";
        }
        return null;
    }

    // A level named by the one tier its bars' kinds are of ([#tierOf]); null where none says its kind, where any
    // kind is of no tier known, or where its kinds are of more than one tier.
    private static String nameByKind(final MermaidGantt gantt, final int level) {
        String name = null;
        for (final Section section : gantt.getSections()) {
            for (final Task task : section.tasks()) {
                if (task.level() != level || task.kind() == null || task.kind().isBlank()) {
                    continue;
                }
                final String tier = tierOf(task.kind());
                if (tier == null || (name != null && !name.equals(tier))) {
                    return null;
                }
                name = tier;
            }
        }
        return name;
    }

    // A level named by its place: the broadest Themes, the deepest Activities, a second between them Tasks.
    private static String nameByPlace(final int level, final int levels) {
        if (level <= FIRST_LEVEL) {
            return "Themes";
        } else if (level >= levels) {
            return "Activities";
        } else if (level == 2) {
            return "Tasks";
        }
        return "Level " + level;
    }

    /// @param available The width, in pixels, a chart has room for in the chat; 0 or less when it isn't known
    ///                  (the chat hidden, say).
    /// @return The width to draw it at: the room it has, but at least [#MIN_WIDTH], so it stays readable (in a
    /// narrower room, e.g. the side panel, it is scrolled sideways rather than scaled down to a size too small to
    /// read); 0 when the room isn't known, to leave it as drawn.
    static int fitWidth(final int available) {
        return available <= 0
                ? 0
                : Math.max(MIN_WIDTH, available);
    }

    /// @param gantt A chart of the subset.
    /// @return It drawn as SVG, the whole period at [#WIDTH], every level.
    static String svg(final MermaidGantt gantt) {
        return svg(gantt, null, WIDTH);
    }

    /// @param gantt A chart of the subset.
    /// @param view  The span to draw ([AiGanttZoom#dragRange]), or null for the whole period ([#range]).
    /// @param width The width to draw it at, at least [#MIN_WIDTH].
    /// @return It drawn as SVG, every level.
    static String svg(final MermaidGantt gantt, final long[] view, final int width) {
        return svg(gantt, view, width, null);
    }

    /// @param gantt     A chart of the subset.
    /// @param view      The span to draw, or null for the whole period.
    /// @param width     The width to draw it at, at least [#MIN_WIDTH].
    /// @param highlight The series picked out (a colour's class, as [#colourClass] gives it), or null for none.
    /// @return It drawn as SVG, every level, the series picked out highlighted and the rest dimmed.
    static String svg(final MermaidGantt gantt, final long[] view, final int width, final String highlight) {
        return svg(gantt, view, width, highlight, false, null);
    }

    /// @param gantt     A chart of the subset.
    /// @param view      The span to draw, or null for the whole period.
    /// @param width     The width to draw it at, at least [#MIN_WIDTH].
    /// @param highlight The series picked out, or null for none.
    /// @param links     True to show every child-to-parent connector of the tasks drawn.
    /// @param focus     The id of the task in focus (pointed at or pinned), or null for none.
    /// @return It drawn as SVG, every level, coloured by relation.
    static String svg(final MermaidGantt gantt,
                      final long[] view,
                      final int width,
                      final String highlight,
                      final boolean links,
                      final String focus) {
        return svg(gantt, new Settings(gantt.maxLevel(), view, width, highlight, links, focus, BY_RELATION, null));
    }

    /// @param gantt    A chart of the subset, every level of it.
    /// @param settings How to draw it.
    /// @return It drawn as SVG at the level asked for (every level of a chart without levels): the tasks the span
    /// shows, cut to it; the task in focus with its parent and children outlined and connected to it, the rest
    /// faded ([AiGanttHierarchy#role]); every connector drawn, shown where the links are.
    static String svg(final MermaidGantt gantt, final Settings settings) {
        final int levels = gantt.maxLevel();
        final MermaidGantt drawn = levels > 0
                ? gantt.atLevel(level(settings.level(), levels))
                : gantt;
        final String focus = AiGanttHierarchy.isDrawn(settings.focus(), drawn)
                ? settings.focus()
                : null;
        final String highlight = settings.highlight();
        final int drawnWidth = Math.max(MIN_WIDTH, settings.width());
        final int plotRight = drawnWidth - PLOT_RIGHT_MARGIN;
        final Colours colours = Colours.of(gantt, settings.scheme());
        final boolean dayLanes = isDayLanes(drawn);
        final boolean weekLanes = !dayLanes && isWeekLanes(drawn);
        final long[] range = settings.view() == null
                ? (dayLanes
                ? new long[]{0, DAY}
                : weekLanes
                        ? new long[]{WEEK_ORIGIN, WEEK_ORIGIN + WEEK}
                        : range(drawn))
                : settings.view();
        final Scale scale = new Scale(range[0], range[1], PLOT_LEFT, plotRight);
        final StringBuilder body = new StringBuilder();
        int y = PADDING;
        final boolean titled = gantt.getTitle() != null && !gantt.getTitle().isEmpty();
        final TitleParts parts = titled
                ? titleParts(gantt.getTitle())
                : new TitleParts("", null);
        if (titled) {
            body.append("<text class=\"ai-gantt-title\" x=\"").append(PADDING).append("\" y=\"").append(y + 14)
                    .append("\">").append(AiChatOverview.escape(parts.title())).append("</text>");
            y += TITLE_HEIGHT;
        }
        final String notes = withLane(parts.notes(), drawnLane(drawn, settings.lane()));
        if (notes != null) {
            // Below it, whole, rather than cut off at its end.
            body.append("<text class=\"").append(TITLE_NOTE_CLASS).append("\" x=\"").append(PADDING)
                    .append("\" y=\"").append(y + 6).append("\">").append(AiChatOverview.escape(notes))
                    .append("</text>");
            y += TITLE_NOTE_HEIGHT;
        }
        final int plotTop = y;
        final StringBuilder lanes = new StringBuilder();
        final List<Box> boxes = new ArrayList<>();
        final List<Section> sections = drawn.getSections();
        final List<List<List<Piece>>> laneRows = new ArrayList<>();
        final List<Long> shifts = new ArrayList<>();
        int lanesHeight = 0;
        for (int laneIndex = 0; laneIndex < sections.size(); laneIndex++) {
            final Section section = sections.get(laneIndex);
            final long laneStart = dayLanes
                    ? dayStart(section.name())
                    : weekLanes
                            ? weekStart(section.name())
                            : 0;
            final long length = dayLanes
                    ? DAY
                    : weekLanes
                            ? WEEK
                            : 0;
            final long shift = weekLanes
                    ? laneStart - WEEK_ORIGIN
                    : laneStart;
            final List<Piece> pieces = visible(pieces(drawn, laneIndex, length, laneStart, shift), scale.from(),
                    scale.to());
            final List<List<Piece>> rows = packed(pieces, scale, colours::rootOf);
            laneRows.add(rows);
            shifts.add(shift);
            lanesHeight += naturalHeight(rows);
        }
        // A lane shown alone (its label clicked): its rows spread over the height every lane takes, its bars
        // taller (asked for by the user 2026-11-29); every lane where it isn't drawn at this level.
        final int alone = laneIndex(sections, settings.lane());
        final int barHeight = alone < 0
                ? BAR_HEIGHT
                : aloneBarHeight(laneRows.get(alone).size(), lanesHeight);
        final Drawing drawing = new Drawing(drawn, levels > 0, colours, scale, highlight, focus, boxes, barHeight);
        for (int laneIndex = 0; laneIndex < sections.size(); laneIndex++) {
            if (alone >= 0 && laneIndex != alone) {
                continue;
            }
            final List<List<Piece>> rows = laneRows.get(laneIndex);
            final int laneHeight = alone < 0
                    ? naturalHeight(rows)
                    : Math.max(naturalHeight(rows), lanesHeight);
            appendLane(lanes, new Lane(sections.get(laneIndex), laneIndex, y, laneHeight, dayLanes || weekLanes,
                    shifts.get(laneIndex), alone >= 0), rows, drawing, drawnWidth);
            y += laneHeight;
        }
        appendLinks(lanes, drawing);
        if (sections.isEmpty()) {
            lanes.append("<text class=\"ai-gantt-empty\" x=\"").append(PLOT_LEFT).append("\" y=\"")
                    .append(y + 14).append("\">No tasks</text>");
            y += ROW_HEIGHT + 2 * LANE_PADDING;
        }
        final int lanesBottom = y;
        appendAxis(body, scale, dayLanes, weekLanes, plotTop, lanesBottom);
        body.append(lanes);
        // Over the lanes, hidden until a span is dragged or the pointer is over the plot; never in its way.
        body.append("<rect class=\"").append(BAND_CLASS).append("\" x=\"").append(PLOT_LEFT).append("\" y=\"")
                .append(plotTop).append("\" width=\"0\" height=\"").append(lanesBottom - plotTop)
                .append("\" visibility=\"hidden\"/>");
        body.append("<text class=\"").append(BAND_FROM_CLASS).append("\" x=\"").append(PLOT_LEFT)
                .append("\" y=\"").append(plotTop + 11).append("\" text-anchor=\"end\" visibility=\"hidden\"></text>");
        body.append("<text class=\"").append(BAND_TO_CLASS).append("\" x=\"").append(PLOT_LEFT).append("\" y=\"")
                .append(plotTop + 11).append("\" text-anchor=\"start\" visibility=\"hidden\"></text>");
        body.append("<line class=\"").append(GUIDE_CLASS).append("\" x1=\"").append(PLOT_LEFT).append("\" y1=\"")
                .append(plotTop).append("\" x2=\"").append(PLOT_LEFT).append("\" y2=\"").append(lanesBottom)
                .append("\" visibility=\"hidden\"/>");
        body.append("<g class=\"").append(POINTER_CLASS).append("\" visibility=\"hidden\"><rect class=\"")
                .append(POINTER_BACK_CLASS).append("\" x=\"0\" y=\"0\" width=\"0\" height=\"16\" rx=\"3\"/>")
                .append("<text class=\"").append(POINTER_TEXT_CLASS).append("\" x=\"0\" y=\"0\"></text></g>");
        y = lanesBottom + (dayLanes
                ? DAY_AXIS_HEIGHT
                : AXIS_HEIGHT);
        final int axisBottom = y;
        y = appendLegend(body, legendEntries(colours, boxes, drawing), y, plotRight, highlight);
        final int height = y + PADDING;
        final String label = gantt.getTitle() == null
                ? "Timeline"
                : gantt.getTitle();
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" class=\"" + SVG_CLASS + (settings.links()
                ? " " + LINKS_SHOWN_CLASS
                : "") + "\" viewBox=\"0 0 " + drawnWidth + " " + height + "\" width=\"" + drawnWidth
               + "\" role=\"img\" aria-label=\"" + AiChatOverview.escape(label) + "\" " + FROM_ATTRIBUTE + "=\""
               + scale.from() + "\" " + TO_ATTRIBUTE + "=\"" + scale.to() + "\" " + PLOT_LEFT_ATTRIBUTE + "=\""
               + PLOT_LEFT + "\" " + PLOT_RIGHT_ATTRIBUTE + "=\"" + plotRight + "\" " + PLOT_TOP_ATTRIBUTE + "=\""
               + plotTop + "\" " + PLOT_BOTTOM_ATTRIBUTE + "=\"" + axisBottom + "\" " + LANES_BOTTOM_ATTRIBUTE
               + "=\"" + lanesBottom + "\" " + DAY_LANES_ATTRIBUTE + "=\"" + dayLanes + "\" " + WEEK_LANES_ATTRIBUTE
               + "=\"" + weekLanes + "\" " + WIDTH_ATTRIBUTE
               + "=\"" + drawnWidth + "\" " + HEIGHT_ATTRIBUTE + "=\"" + height + "\">" + body + "</svg>";
    }

    /// @param sections A chart's sections, as drawn.
    /// @param lane     The name of the section shown alone, or null for every lane.
    /// @return Its index among them, or -1 for every lane: none asked for, or none of that name drawn (e.g. at
    /// another level of detail).
    static int laneIndex(final List<Section> sections, final String lane) {
        if (lane == null) {
            return -1;
        }
        for (int i = 0; i < sections.size(); i++) {
            if (lane.equals(sections.get(i).name())) {
                return i;
            }
        }
        return -1;
    }

    /// @param rows        The rows of a lane shown alone.
    /// @param lanesHeight The height every lane takes, drawn together.
    /// @return How tall its bars are drawn: its rows spread over that height, each bar its row's height less the
    /// room between rows, at least as tall as drawn with every lane and at most [#MAX_BAR_HEIGHT].
    static int aloneBarHeight(final int rows, final int lanesHeight) {
        final double pitch = (double) (lanesHeight - 2 * LANE_PADDING) / Math.max(1, rows);
        return (int) Math.max(BAR_HEIGHT, Math.min(MAX_BAR_HEIGHT, Math.floor(pitch) - (ROW_HEIGHT - BAR_HEIGHT)));
    }

    /// @param notes A title's notes, as one line ([#titleParts]), or null for none.
    /// @param lane  The title of the lane shown alone ([#laneTitle]), or null for every lane.
    /// @return The notes with the lane after them, e.g. "Incomplete · Lane: ws-qquigley"; null for none.
    static String withLane(final String notes, final String lane) {
        if (lane == null) {
            return notes;
        }
        final String laneNote = "Lane: " + lane;
        return notes == null
                ? laneNote
                : notes + NOTE_SEPARATOR + laneNote;
    }

    // The title of the lane shown alone, where it is drawn; null for every lane.
    private static String drawnLane(final MermaidGantt drawn, final String lane) {
        final int index = laneIndex(drawn.getSections(), lane);
        return index < 0
                ? null
                : laneTitle(drawn.getSections().get(index).name());
    }

    // A lane's height with its rows drawn one under the other.
    private static int naturalHeight(final List<List<Piece>> rows) {
        return Math.max(1, rows.size()) * ROW_HEIGHT + 2 * LANE_PADDING;
    }

    /// @param name  A bar's title.
    /// @param width The bar's width, in pixels, as drawn.
    /// @return What of it is shown in the bar: all of it where it fits, else as many characters as fit, the last an
    /// ellipsis; null where too few would fit to read.
    static String barLabel(final String name, final double width) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        final int fit = (int) Math.floor((width - 2 * BAR_LABEL_PADDING) / BAR_LABEL_CHAR_WIDTH);
        if (name.length() <= fit) {
            return name;
        }
        return fit - 1 >= MIN_BAR_LABEL_CHARS
                ? name.substring(0, fit - 1) + "…"
                : null;
    }

    /// @param title A chart's title.
    /// @return It apart from the notes the tools add at its end, each in brackets: "(incomplete)" (or what is left
    /// of it where an older title was cut short in it, e.g. "(incomplet…") and "(times in ...)"; the notes as one
    /// line, each with a capital, e.g. "Incomplete · Times in UTC", or null for none. A title of notes alone is
    /// kept whole, with none.
    static TitleParts titleParts(final String title) {
        if (title == null) {
            return new TitleParts("", null);
        }
        String rest = title.strip();
        final List<String> notes = new ArrayList<>();
        while (true) {
            final int open = noteStart(rest);
            if (open <= 0) {
                break;
            }
            final String note = rest.substring(open + 1, rest.endsWith(")")
                    ? rest.length() - 1
                    : rest.length());
            notes.add(0, note.endsWith(ELLIPSIS)
                    ? INCOMPLETE_NOTE
                    : note);
            rest = rest.substring(0, open).strip();
        }
        if (notes.isEmpty() || rest.isEmpty()) {
            return new TitleParts(title, null);
        }
        final List<String> shown = new ArrayList<>();
        notes.forEach(note -> shown.add(Character.toUpperCase(note.charAt(0)) + note.substring(1)));
        return new TitleParts(rest, String.join(NOTE_SEPARATOR, shown));
    }

    /// @param name     A lane's name.
    /// @param maxChars The most characters its label shows.
    /// @return Its label: all of it where it fits, else its start and its end with an ellipsis between them, the
    /// end the longer, as it is what tells lanes of a common start apart (e.g. "sites/finance/Finance ..."). A
    /// character of two code units is never cut in half.
    static String laneLabel(final String name, final int maxChars) {
        if (name == null || name.length() <= maxChars) {
            return name;
        }
        final int kept = maxChars - 1;
        int head = kept / 2;
        int tail = name.length() - (kept - head);
        if (head > 0 && Character.isHighSurrogate(name.charAt(head - 1))) {
            head--;
        }
        if (tail < name.length() && Character.isLowSurrogate(name.charAt(tail))) {
            tail++;
        }
        return name.substring(0, head).strip() + ELLIPSIS + name.substring(tail).strip();
    }

    /// @param task  A task.
    /// @param gantt The whole chart it is in, every level.
    /// @return True if a click on it pins it, with its hierarchy and its tooltip (listing its events as links): a
    /// task with an id in a chart with levels, a bar or a marker alike (a marker's own event a link in its tooltip,
    /// asked for by the user, 2026-11-28, rather than opened by the click).
    static boolean pins(final Task task, final MermaidGantt gantt) {
        return pins(task, gantt.maxLevel() > 0);
    }

    // True if a click on a task pins it, in a chart with levels or without.
    private static boolean pins(final Task task, final boolean levels) {
        return levels && task.id() != null && !task.id().isEmpty();
    }

    /// @param current The series picked out, or null for none.
    /// @param clicked The series clicked (a bar's or a legend item's), or null for the chart's background.
    /// @return The series picked out once clicked: the one clicked, unless it is already (then none), and none for
    /// the background.
    static String toggled(final String current, final String clicked) {
        return clicked == null || clicked.equals(current)
                ? null
                : clicked;
    }

    /// @param series    An element's series (a colour's class).
    /// @param highlight The series picked out, or null for none.
    /// @return True if it is dimmed: something else is picked out.
    static boolean isDimmed(final String series, final String highlight) {
        return highlight != null && !highlight.equals(series);
    }

    /// @param scale Where times are drawn.
    /// @return The most ticks its axis has room for: [#MAX_TICKS] at [#WIDTH], more on a wider chart.
    static int maxTicks(final Scale scale) {
        return Math.max(MAX_TICKS, (int) ((scale.right() - scale.left()) / TICK_SPACING));
    }

    /// @param gantt A chart.
    /// @return Its tasks' names, each once, in the order they first appear.
    static List<String> names(final MermaidGantt gantt) {
        final List<String> names = new ArrayList<>();
        for (final Section section : gantt.getSections()) {
            for (final Task task : section.tasks()) {
                if (!names.contains(task.name())) {
                    names.add(task.name());
                }
            }
        }
        return names;
    }

    /// @param task   A task.
    /// @param gantt  The whole chart it is in, every level.
    /// @param scheme The colour scheme ([#BY_RELATION] or [#BY_KIND]).
    /// @return The class of its colour, as it is drawn.
    static String seriesClass(final Task task, final MermaidGantt gantt, final String scheme) {
        return Colours.of(gantt, scheme).classOf(task);
    }

    /// @param value A colour scheme as a chart's element or drop-down holds it, or null.
    /// @return It as one of the schemes: [#BY_KIND], [#BY_ACTION], else [#BY_RELATION] (the default).
    static String scheme(final String value) {
        if (BY_KIND.equals(value)) {
            return BY_KIND;
        }
        return BY_ACTION.equals(value)
                ? BY_ACTION
                : BY_RELATION;
    }

    /// @param gantt A chart.
    /// @return True if any of its tasks says what was done in it (`%% action`), so it can be coloured by action; an
    /// older block, with none, isn't offered that scheme.
    static boolean hasActions(final MermaidGantt gantt) {
        for (final Section section : gantt.getSections()) {
            for (final Task task : section.tasks()) {
                if (task.action() != null) {
                    return true;
                }
            }
        }
        return false;
    }

    /// @param gantt A chart, every level of it.
    /// @return Its actions as coloured by action: grouped ignoring case (each as first spelt), the most tasks
    /// first, a tie in the order first seen; the first [#COLOURS] take a colour each, the rest grey.
    static List<String> actions(final MermaidGantt gantt) {
        final Map<String, String> spelt = new HashMap<>();
        final Map<String, Integer> counts = new HashMap<>();
        final List<String> order = new ArrayList<>();
        for (final Section section : gantt.getSections()) {
            for (final Task task : section.tasks()) {
                if (task.action() == null) {
                    continue;
                }
                final String key = task.action().toLowerCase();
                if (!spelt.containsKey(key)) {
                    spelt.put(key, task.action());
                    order.add(key);
                }
                counts.put(key, counts.getOrDefault(key, 0) + 1);
            }
        }
        final List<String> ranked = new ArrayList<>(order);
        // A stable sort: a tie keeps the order first seen.
        ranked.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));
        final List<String> names = new ArrayList<>();
        for (final String key : ranked) {
            names.add(spelt.get(key));
        }
        return names;
    }

    /// @param name  A series' name.
    /// @param names The chart's series, in the order of their colours.
    /// @return The class of its colour: one of [#COLOURS] by the order the names first appear (but [#OTHER],
    /// which takes none), or grey for [#OTHER] and the names past the colours there are.
    static String colourClass(final String name, final List<String> names) {
        int index = 0;
        for (final String other : names) {
            if (other.equals(name)) {
                return OTHER.equals(name) || index >= COLOURS
                        ? GREY
                        : "ai-gantt-c" + (index + 1);
            } else if (!OTHER.equals(other)) {
                index++;
            }
        }
        return GREY;
    }

    /// @param gantt A chart.
    /// @return The times its axis runs from and to: its tasks' earliest start and latest end, half an hour either
    /// side of a chart whose tasks are all at one time, and a day from midnight for one with no tasks.
    static long[] range(final MermaidGantt gantt) {
        long from = Long.MAX_VALUE;
        long to = Long.MIN_VALUE;
        for (final Section section : gantt.getSections()) {
            for (final Task task : section.tasks()) {
                from = Math.min(from, task.start());
                // Where its end is drawn: by its length across a change of clocks (Task.drawnEnd).
                to = Math.max(to, task.drawnEnd());
            }
        }
        if (from == Long.MAX_VALUE) {
            return new long[]{0, DAY};
        } else if (from == to) {
            return new long[]{from - 30 * MINUTE, to + 30 * MINUTE};
        }
        return new long[]{from, to};
    }

    /// @param name A section's name.
    /// @return The first time of the day it names (`YYYY-MM-DD`, then a space and anything, e.g. its weekday), as
    /// [MermaidGantt#wallClock] gives it; -1 if it names none.
    static long dayStart(final String name) {
        if (name == null || name.length() < 10 || (name.length() > 10 && name.charAt(10) != ' ')
            || name.charAt(4) != '-' || name.charAt(7) != '-') {
            return -1;
        }
        final int year = digits(name, 0, 4);
        final int month = digits(name, 5, 7);
        final int day = digits(name, 8, 10);
        if (year < 0 || month < 1 || month > 12 || day < 1 || day > MermaidGantt.daysInMonth(year, month)) {
            return -1;
        }
        return MermaidGantt.wallClock(year, month, day, 0, 0, 0, 0);
    }

    /// @param name A section's name.
    /// @return The first time of the week it names (`Week of YYYY-MM-DD`, its Monday, as [#dayStart] reads the
    /// date); -1 if it names none.
    static long weekStart(final String name) {
        if (name == null || !name.startsWith(WEEK_PREFIX)) {
            return -1;
        }
        final String date = name.substring(WEEK_PREFIX.length());
        return date.length() == 10
                ? dayStart(date)
                : -1;
    }

    /// @param gantt A chart, as drawn.
    /// @return True if its lanes are weeks: it has a section, and every one names a week ([#weekStart]).
    static boolean isWeekLanes(final MermaidGantt gantt) {
        if (gantt.getSections().isEmpty()) {
            return false;
        }
        for (final Section section : gantt.getSections()) {
            if (weekStart(section.name()) < 0) {
                return false;
            }
        }
        return true;
    }

    /// @param name A section's name.
    /// @return What its lane is labelled: a day's date as people write it (`2026-10-28` as "Wed 28 Oct"), a week's
    /// as its Monday's ("Week of Mon 5 Oct"); any other name as it is.
    static String laneTitle(final String name) {
        final long week = weekStart(name);
        if (week >= 0) {
            return WEEK_PREFIX + format(week, LANE_DATE_FORMAT);
        }
        final long day = dayStart(name);
        return day >= 0
                ? format(day, LANE_DATE_FORMAT)
                : name;
    }

    /// @param gantt A chart, as drawn.
    /// @return True if its lanes are days: it has a section, and every one names a day ([#dayStart]).
    static boolean isDayLanes(final MermaidGantt gantt) {
        if (gantt.getSections().isEmpty()) {
            return false;
        }
        for (final Section section : gantt.getSections()) {
            if (dayStart(section.name()) < 0) {
                return false;
            }
        }
        return true;
    }

    /// @param from     The axis's first time.
    /// @param to       Its last.
    /// @param maxTicks The most ticks.
    /// @return The least step that gives no more than `maxTicks` between the two.
    static long step(final long from, final long to, final int maxTicks) {
        for (final long candidate : STEPS) {
            if ((to - from) / candidate < maxTicks) {
                return candidate;
            }
        }
        return STEPS[STEPS.length - 1];
    }

    /// @param from     The axis's first time.
    /// @param to       Its last.
    /// @param maxTicks The most ticks.
    /// @return The ticks: whole multiples of [#step] between the two (on the wall clock, so days start at
    /// midnight).
    static List<Long> ticks(final long from, final long to, final int maxTicks) {
        final long step = step(from, to, maxTicks);
        final List<Long> ticks = new ArrayList<>();
        // The least multiple of the step at or after the first time.
        long first = Math.floorDiv(from, step) * step;
        if (first < from) {
            first += step;
        }
        for (long tick = first; tick <= to; tick += step) {
            ticks.add(tick);
        }
        return ticks;
    }

    /// @param scale    Where times are drawn.
    /// @param dayLanes True where the lanes are days and the times are times of day.
    /// @return The axis's labels: a time at each tick in the first row, in a format chosen from the ticks' step
    /// (seconds under a minute, hours and minutes under a day, else the day and month; a time of day where lanes
    /// are days; a midnight always 00:00, never 24:00); and, but where lanes are days, the dates in the second row,
    /// each once: at the first tick and at each midnight, or the years where the ticks are days apart. A first day
    /// with no room for its date at its first tick (the next date would be written over it), or with no tick of its
    /// own (a span from the evening before the first midnight), has its date ending just before the next midnight's.
    static List<AxisLabel> axisLabels(final Scale scale, final boolean dayLanes) {
        return axisLabels(scale, dayLanes, false);
    }

    /// @param scale     Where times are drawn.
    /// @param dayLanes  True where the lanes are days and the times are times of day.
    /// @param weekLanes True where the lanes are weeks and the times are times of the week ([#WEEK_ORIGIN]).
    /// @return The axis's labels, as [#axisLabels(Scale, boolean)] gives them; where lanes are weeks, each day
    /// named by its weekday in place of its date (every lane is a different week, all from a Monday), and no
    /// years.
    static List<AxisLabel> axisLabels(final Scale scale, final boolean dayLanes, final boolean weekLanes) {
        final int maxTicks = maxTicks(scale);
        final long step = step(scale.from(), scale.to(), maxTicks);
        final List<Long> ticks = ticks(scale.from(), scale.to(), maxTicks);
        final List<AxisLabel> labels = new ArrayList<>();
        final String dateFormat = weekLanes
                ? "%a"
                : "%a %d %b %Y";
        final String timeFormat = step < MINUTE
                ? "%H:%M:%S"
                : step < DAY || dayLanes
                        ? "%H:%M"
                        : weekLanes
                                ? "%a"
                                : "%d %b";
        for (final long tick : ticks) {
            // A day's end reads 00:00 (the next day's start), never 24:00.
            labels.add(new AxisLabel(scale.position(tick), format(tick, timeFormat), 1, false));
        }
        if (dayLanes) {
            return labels;
        }
        final List<AxisLabel> dates = new ArrayList<>();
        if (step < DAY) {
            for (final long tick : ticks) {
                if (Math.floorMod(tick, DAY) == 0) {
                    dates.add(new AxisLabel(scale.position(tick), format(tick, dateFormat), 2, false));
                }
            }
            final long first = ticks.isEmpty()
                    ? scale.from()
                    : ticks.get(0);
            final double firstX = scale.position(first);
            final boolean firstIsMidnight = !dates.isEmpty() && dates.get(0).x() == firstX;
            if (!firstIsMidnight && (dates.isEmpty() || dates.get(0).x() - firstX >= DATE_LABEL_WIDTH)) {
                dates.add(0, new AxisLabel(firstX, format(first, dateFormat), 2, false));
            } else if (!dates.isEmpty()
                       && Math.floorDiv(scale.from(), DAY) < Math.floorDiv(firstMidnight(ticks), DAY)) {
                // A first day with no room for its date at its first tick (or no tick at all, e.g. a span from the
                // evening): its date ends just before the next midnight's, over the lane labels' column if need be.
                dates.add(0, new AxisLabel(dates.get(0).x() - DATE_GAP, format(scale.from(), dateFormat), 2,
                        true));
            }
        } else if (!weekLanes) {
            String year = null;
            for (final long tick : ticks) {
                final String own = format(tick, "%Y");
                if (!own.equals(year)) {
                    dates.add(new AxisLabel(scale.position(tick), own, 2, false));
                    year = own;
                }
            }
        }
        labels.addAll(dates);
        return labels;
    }

    // The first tick at midnight (there is one where this is asked).
    private static long firstMidnight(final List<Long> ticks) {
        for (final long tick : ticks) {
            if (Math.floorMod(tick, DAY) == 0) {
                return tick;
            }
        }
        return Long.MIN_VALUE;
    }

    /// @param tasks A section's tasks, each drawn from its start to its end.
    /// @param scale Where times are drawn.
    /// @return The tasks in rows, packed as [#packed] packs them.
    static List<List<Task>> rows(final List<Task> tasks, final Scale scale) {
        final List<Piece> pieces = new ArrayList<>();
        for (int i = 0; i < tasks.size(); i++) {
            final Task task = tasks.get(i);
            pieces.add(new Piece(task, String.valueOf(i), task.start(), task.drawnEnd(), true, true, false));
        }
        final List<List<Task>> rows = new ArrayList<>();
        for (final List<Piece> row : packed(pieces, scale, task -> null)) {
            final List<Task> tasksOfRow = new ArrayList<>();
            row.forEach(piece -> tasksOfRow.add(piece.task()));
            rows.add(tasksOfRow);
        }
        return rows;
    }

    /// Packs a lane's pieces into rows, top-down by their hierarchy: each piece whose parent isn't in the lane is a
    /// family's head (but one whose activity is in the lane as another piece, e.g. a span continued past midnight
    /// from the day before, is put under that piece), the families the broadest first, then in order of start; each
    /// family packed as its head's row above its children's
    /// families (each child's own, in order of start, packed the same way), a child's family in the first rows
    /// below its parent where it overlaps nothing; then each family placed in the lane at the first row where every
    /// one of its rows overlaps nothing already there. So a parent is always above its children, a family's rows
    /// stay together and in order, and families share rows where they don't overlap in time. A lane without
    /// levels (no parents) is each task in the first row it doesn't overlap, in order of start, as Mermaid's
    /// compact display.
    ///
    /// @param pieces A lane's pieces, as drawn.
    /// @param scale  Where times are drawn.
    /// @param rootOf The level-1 task a task belongs to (its activity), or null for none.
    /// @return Its rows, each in order of start.
    static List<List<Piece>> packed(final List<Piece> pieces,
                                    final Scale scale,
                                    final java.util.function.Function<Task, Task> rootOf) {
        // Each id's piece in the lane: its own, else the one continued from the day before.
        final Map<String, Piece> heads = new HashMap<>();
        for (final boolean continued : new boolean[]{false, true}) {
            for (final Piece piece : pieces) {
                if (piece.task().id() != null && piece.continued() == continued
                    && !heads.containsKey(piece.task().id())) {
                    heads.put(piece.task().id(), piece);
                }
            }
        }
        final Map<Piece, List<Piece>> children = new IdentityHashMap<>();
        final List<Piece> roots = new ArrayList<>();
        for (final Piece piece : pieces) {
            Piece parent = piece.task().parent() == null
                    ? null
                    : heads.get(piece.task().parent());
            if (parent == null && piece.task().parent() != null) {
                parent = pieceOfActivity(pieces, piece, rootOf);
            }
            if (parent == null || parent == piece) {
                roots.add(piece);
            } else {
                children.computeIfAbsent(parent, p -> new ArrayList<>()).add(piece);
            }
        }
        sortByStart(roots);
        // The broadest first, so an activity is above a detail of no family in the lane.
        roots.sort((a, b) -> Integer.compare(depth(a.task()), depth(b.task())));
        children.values().forEach(AiGanttChart::sortByStart);
        final Block lane = new Block();
        final Map<Piece, Boolean> placed = new IdentityHashMap<>();
        for (final Piece root : roots) {
            final Block family = family(root, null, children, scale, placed, 0);
            lane.add(family, lane.fit(family, 0));
        }
        // A piece in a cycle of parents, never reached from a head: in a family of its own.
        for (final Piece piece : pieces) {
            if (!placed.containsKey(piece)) {
                final Block family = family(piece, null, children, scale, placed, MAX_DEPTH);
                lane.add(family, lane.fit(family, 0));
            }
        }
        final List<List<Piece>> rows = new ArrayList<>();
        for (final List<Entry> row : lane.rows()) {
            final List<Piece> ofRow = new ArrayList<>();
            row.forEach(entry -> ofRow.add(entry.piece()));
            sortByStart(ofRow);
            rows.add(ofRow);
        }
        return rows;
    }

    /// @param wallClock A time, as [MermaidGantt#wallClock] gives it.
    /// @param format    A d3 time format of the subset (`%Y`, `%y`, `%m`, `%d`, `%e`, `%b`, `%a`, `%H`, `%M`,
    ///                  `%S`), or null for Mermaid's default.
    /// @return The time in the format.
    static String format(final long wallClock, final String format) {
        final String pattern = format == null
                ? DEFAULT_AXIS_FORMAT
                : format;
        final int[] fields = MermaidGantt.fieldsOf(wallClock);
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            final char c = pattern.charAt(i);
            if (c == '%' && i + 1 < pattern.length()) {
                i++;
                switch (pattern.charAt(i)) {
                    case 'Y' -> sb.append(fields[0]);
                    case 'y' -> sb.append(twoDigits(fields[0] % 100));
                    case 'm' -> sb.append(twoDigits(fields[1]));
                    case 'd' -> sb.append(twoDigits(fields[2]));
                    case 'e' -> sb.append(fields[2]);
                    case 'b' -> sb.append(MONTHS[fields[1] - 1]);
                    case 'a' -> sb.append(WEEKDAYS[fields[7]]);
                    case 'H' -> sb.append(twoDigits(fields[3]));
                    case 'M' -> sb.append(twoDigits(fields[4]));
                    case 'S' -> sb.append(twoDigits(fields[5]));
                    default -> sb.append('%').append(pattern.charAt(i));
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /// @param millis A length of time.
    /// @return It for people, e.g. "45 s", "12 min", "1 h 30 min".
    static String duration(final long millis) {
        final long seconds = millis / SECOND;
        if (seconds < 60) {
            return seconds + " s";
        } else if (seconds < 3_600) {
            return seconds / 60 + " min";
        }
        final long minutes = seconds / 60 % 60;
        return seconds / 3_600 + " h" + (minutes == 0
                ? ""
                : " " + minutes + " min");
    }

    /// @param sectionIndex The index of a task's section in the chart drawn.
    /// @param section      The section.
    /// @param task         One of its tasks.
    /// @return Which task it is in the chart drawn, as [#TASK_ATTRIBUTE] gives it: its section's index and its own,
    /// e.g. `0.3`.
    static String taskKey(final int sectionIndex, final Section section, final Task task) {
        return sectionIndex + "." + section.tasks().indexOf(task);
    }

    /// @param gantt A chart, as drawn.
    /// @param key   A task's key, as [#taskKey] gives it.
    /// @return The task, or null if there is none of that key.
    static Task taskOf(final MermaidGantt gantt, final String key) {
        if (key == null) {
            return null;
        }
        final int dot = key.indexOf('.');
        try {
            final int section = Integer.parseInt(key.substring(0, dot));
            final int task = Integer.parseInt(key.substring(dot + 1));
            return section >= 0 && section < gantt.getSections().size()
                   && task >= 0 && task < gantt.getSections().get(section).tasks().size()
                    ? gantt.getSections().get(section).tasks().get(task)
                    : null;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// @param childId  A connector's child's id.
    /// @param parentId Its parent's id.
    /// @param focus    The id of the task in focus, or null for none.
    /// @return True if it is a connector of the task in focus: from it, or to it.
    static boolean isFocusLink(final String childId, final String parentId, final String focus) {
        return focus != null && (focus.equals(childId) || focus.equals(parentId));
    }

    /// @param child  Where a child is drawn.
    /// @param parent Where its parent is drawn.
    /// @return The connector from the parent to the child, as an SVG path of right angles only (`M`, `H`, `V`): see
    /// [#connector(Box, Box, int)].
    static String connector(final Box child, final Box parent) {
        return connector(child, parent, BAR_HEIGHT);
    }

    /// @param child     Where a child is drawn.
    /// @param parent    Where its parent is drawn.
    /// @param barHeight How tall the bars are drawn.
    /// @return The connector from the parent to the child, its line stopping short of the child by its arrowhead
    /// ([#arrowhead]): from the parent's nearer edge down (or up) to the child's row, then across into the child's
    /// start from before it; where the parent doesn't reach there (or the child starts at the parent's start), first
    /// along the gap between the rows next to the child's to there. A child cut off by a zoom at the plot's left is
    /// entered from above (or below) instead.
    static String connector(final Box child, final Box parent, final int barHeight) {
        return line(route(child, parent, barHeight));
    }

    /// @param from      Where a marker is drawn.
    /// @param to        Where the next marker of the same parent in the same lane is drawn, in time order.
    /// @param barHeight How tall the bars are drawn.
    /// @return The connector from the one to the next, as [#connector(Box, Box, int)] gives it: in one row, straight
    /// across; else across its row to over (or under) the next, then down (or up) to it.
    static String chainConnector(final Box from, final Box to, final int barHeight) {
        return line(chainRoute(from, to, barHeight));
    }

    // The corners of the connector from a parent to its child, ending where it meets the child.
    private static List<double[]> route(final Box child, final Box parent, final int barHeight) {
        final double childCentre = child.centre();
        final boolean below = childCentre >= parent.centre();
        final double sign = below
                ? 1
                : -1;
        final double parentEdge = parent.centre() + sign * halfHeight(parent, barHeight);
        // The side of the child's row it comes from: the parent's, or below for one in the parent's row.
        final double side = childCentre == parent.centre()
                ? -sign
                : sign;
        final double gap = childCentre - side * (barHeight / 2.0 + LINK_GAP);
        final List<double[]> points = new ArrayList<>();
        if (childCentre == parent.centre() && child.left() > parent.right()) {
            // In the parent's row, after it: straight across.
            points.add(new double[]{parent.right(), childCentre});
            points.add(new double[]{child.left(), childCentre});
            return points;
        }
        final double trunk = child.left() - LINK_ELBOW;
        final boolean fromAbove = trunk < PLOT_LEFT;
        // Entered from the side (before its start), or from above (or below) where there is no room before it.
        final double entryX = fromAbove
                ? entryOf(child)
                : trunk;
        final double startX = Math.max(parent.left(), Math.min(parent.right(), entryX));
        points.add(new double[]{startX, parentEdge});
        if (startX != entryX || childCentre == parent.centre()) {
            points.add(new double[]{startX, gap});
            points.add(new double[]{entryX, gap});
        }
        if (fromAbove) {
            points.add(new double[]{entryX, childCentre - side * halfHeight(child, barHeight)});
        } else {
            points.add(new double[]{entryX, childCentre});
            points.add(new double[]{child.left(), childCentre});
        }
        return points;
    }

    // The corners of the connector from a marker to the next, ending where it meets the next.
    private static List<double[]> chainRoute(final Box from, final Box to, final int barHeight) {
        final List<double[]> points = new ArrayList<>();
        if (from.centre() == to.centre()) {
            points.add(new double[]{from.right(), from.centre()});
            points.add(new double[]{to.left(), to.centre()});
            return points;
        }
        final double sign = to.centre() > from.centre()
                ? 1
                : -1;
        final double fromX = (from.left() + from.right()) / 2;
        final double toX = (to.left() + to.right()) / 2;
        final double toEdge = to.centre() - sign * halfHeight(to, barHeight);
        if (toX > from.right()) {
            // Across its row, then down (or up) to the next.
            points.add(new double[]{from.right(), from.centre()});
            points.add(new double[]{toX, from.centre()});
        } else {
            // At about the same time: down (or up) from it, along the gap next to the next's row where they differ.
            points.add(new double[]{fromX, from.centre() + sign * halfHeight(from, barHeight)});
            if (toX != fromX) {
                final double gap = to.centre() - sign * (barHeight / 2.0 + LINK_GAP);
                points.add(new double[]{fromX, gap});
                points.add(new double[]{toX, gap});
            }
        }
        points.add(new double[]{toX, toEdge});
        return points;
    }

    // Half a box's height: a marker's diamond's, else a bar's.
    private static double halfHeight(final Box box, final int barHeight) {
        return box.marker()
                ? MARKER_RADIUS
                : barHeight / 2.0;
    }

    // Where a connector entering a child from above (or below) meets it: a marker's centre, a bar's start 3 pixels
    // in (less for a narrow one).
    private static double entryOf(final Box box) {
        return box.marker()
                ? (box.left() + box.right()) / 2
                : box.left() + Math.min(3, (box.right() - box.left()) / 2);
    }

    // A route's line, as an SVG path of right angles, its last segment stopping short of its end by the arrowhead's
    // length (or the segment's, if shorter); corners where nothing turns left out.
    private static String line(final List<double[]> points) {
        final double[] base = arrowBase(points);
        final StringBuilder sb = new StringBuilder();
        double[] last = points.get(0);
        sb.append('M').append(number(last[0])).append(',').append(number(last[1]));
        for (int i = 1; i < points.size(); i++) {
            final double[] point = i == points.size() - 1
                    ? base
                    : points.get(i);
            if (point[0] != last[0]) {
                sb.append(" H").append(number(point[0]));
            } else if (point[1] != last[1]) {
                sb.append(" V").append(number(point[1]));
            }
            last = point;
        }
        return sb.toString();
    }

    /// @param child     Where a child is drawn (or the next marker of a chain).
    /// @param parent    Where its parent is drawn (or the marker before it).
    /// @param barHeight How tall the bars are drawn.
    /// @param chain     True for a connector between markers ([#chainConnector]), false for one from a parent
    ///                  ([#connector(Box, Box, int)]).
    /// @return The arrowhead at the connector's end, pointing the way its last segment runs, its tip where it meets
    /// the child: a small triangle as an SVG path.
    static String arrowhead(final Box child, final Box parent, final int barHeight, final boolean chain) {
        return arrowhead(chain
                ? chainRoute(parent, child, barHeight)
                : route(child, parent, barHeight));
    }

    private static String arrowhead(final List<double[]> points) {
        final double[] tip = points.get(points.size() - 1);
        final double[] base = arrowBase(points);
        final double length = Math.abs(tip[0] - base[0]) + Math.abs(tip[1] - base[1]);
        if (length == 0) {
            return "M" + number(tip[0]) + "," + number(tip[1]);
        }
        // Across the way it points, at the base.
        final double acrossX = (tip[1] - base[1]) / length * ARROW_HALF_WIDTH;
        final double acrossY = (base[0] - tip[0]) / length * ARROW_HALF_WIDTH;
        return "M" + number(tip[0]) + "," + number(tip[1]) + " L" + number(base[0] + acrossX) + ","
               + number(base[1] + acrossY) + " L" + number(base[0] - acrossX) + "," + number(base[1] - acrossY)
               + " Z";
    }

    // Where a route's arrowhead starts: back from its end along its last segment by the arrowhead's length, no
    // further than the segment's start.
    private static double[] arrowBase(final List<double[]> points) {
        final double[] tip = points.get(points.size() - 1);
        final double[] before = points.size() > 1
                ? points.get(points.size() - 2)
                : tip;
        final double length = Math.abs(tip[0] - before[0]) + Math.abs(tip[1] - before[1]);
        if (length == 0) {
            return tip;
        }
        final double back = Math.min(ARROW_LENGTH, length) / length;
        return new double[]{tip[0] + (before[0] - tip[0]) * back, tip[1] + (before[1] - tip[1]) * back};
    }

    // A family's block: its head's row, then each child's family in the first rows below it where it fits.
    private static Block family(final Piece head,
                                final Piece parent,
                                final Map<Piece, List<Piece>> children,
                                final Scale scale,
                                final Map<Piece, Boolean> placed,
                                final int depth) {
        placed.put(head, Boolean.TRUE);
        final Block block = new Block();
        block.put(0, new Entry(head, left(head, scale, parentTo(parent)), right(head, scale, parentTo(parent))));
        if (depth >= MAX_DEPTH) {
            return block;
        }
        for (final Piece child : children.getOrDefault(head, List.of())) {
            if (placed.containsKey(child)) {
                continue;
            }
            final Block sub = family(child, head, children, scale, placed, depth + 1);
            block.add(sub, block.fit(sub, 1));
        }
        return block;
    }

    // A level for packing: of no level, the deepest.
    private static int depth(final Task task) {
        return task.level() == 0
                ? Integer.MAX_VALUE
                : task.level();
    }

    // The lane's level-1 piece of a piece's activity that overlaps it, for a piece whose parent isn't in the lane;
    // null if there is none. Another piece of the activity is one of its series (`%% series`, else its name, as
    // [Colours#seriesOf] colours it by relation): a theme's pieces, each labelled by its own, share the series and
    // not the name.
    private static Piece pieceOfActivity(final List<Piece> pieces,
                                         final Piece piece,
                                         final java.util.function.Function<Task, Task> rootOf) {
        final Task root = rootOf.apply(piece.task());
        if (root == null || root == piece.task()) {
            return null;
        }
        for (final Piece other : pieces) {
            if (other != piece && other.task().level() == FIRST_LEVEL && other.task().parent() == null
                && (other.task() == root || seriesKey(other.task()).equals(seriesKey(root)))
                && other.from() <= piece.to()
                && other.to() >= piece.from()) {
                return other;
            }
        }
        return null;
    }

    // The series a level-1 task is one piece of: the one it names, else its name.
    private static String seriesKey(final Task task) {
        return task.series() == null
                ? task.name()
                : task.series();
    }

    private static void sortByStart(final List<Piece> pieces) {
        pieces.sort((a, b) -> {
            final int byStart = Long.compare(a.from(), b.from());
            return byStart != 0
                    ? byStart
                    : Long.compare(b.to(), a.to());
        });
    }

    // The pieces a lane draws: its section's tasks, from their starts to their ends; or, where lanes are days (or
    // weeks, `length` long, from `day`), every task with time in its day, drawn less `shift` (at its time of day, or
    // of the week), cut to the day (a task that runs past midnight is in the next day's lane too, continued there).
    private static List<Piece> pieces(final MermaidGantt drawn,
                                      final int laneIndex,
                                      final long length,
                                      final long day,
                                      final long shift) {
        final List<Piece> pieces = new ArrayList<>();
        final List<Section> sections = drawn.getSections();
        if (length <= 0) {
            final Section section = sections.get(laneIndex);
            for (final Task task : section.tasks()) {
                pieces.add(new Piece(task, taskKey(laneIndex, section, task), task.start(), task.drawnEnd(), true,
                        true, false));
            }
            return pieces;
        }
        final long dayEnd = day + length;
        for (int index = 0; index < sections.size(); index++) {
            final Section section = sections.get(index);
            for (final Task task : section.tasks()) {
                // Drawn for as long as it lasted, by UTC across a change of clocks (Task.drawnEnd).
                final long end = task.drawnEnd();
                final boolean inDay = task.isMarker()
                        ? task.start() >= day && task.start() < dayEnd
                        : task.start() < dayEnd && end > day;
                final boolean own = index == laneIndex;
                if (inDay && (own || task.start() < day)) {
                    pieces.add(new Piece(task, taskKey(index, section, task), Math.max(task.start(), day) - shift,
                            Math.min(end, dayEnd) - shift, task.start() >= day, end <= dayEnd,
                            task.start() < day));
                }
            }
        }
        return pieces;
    }

    // The pieces the span shows: a bar that runs into it (not one that only touches its ends), or a marker in it.
    private static List<Piece> visible(final List<Piece> pieces, final long from, final long to) {
        final List<Piece> visible = new ArrayList<>();
        for (final Piece piece : pieces) {
            final boolean shown = piece.task().isMarker()
                    ? piece.from() >= from && piece.from() <= to
                    : piece.from() < to && piece.to() > from;
            if (shown) {
                visible.add(piece);
            }
        }
        return visible;
    }

    private static void appendLane(final StringBuilder sb,
                                   final Lane lane,
                                   final List<List<Piece>> rows,
                                   final Drawing drawing,
                                   final int width) {
        final Section section = lane.section();
        final int top = lane.top();
        final int height = lane.height();
        sb.append("<g class=\"").append(LANE_CLASS).append(lane.index() % 2 == 1
                ? " ai-gantt-lane--odd"
                : "").append("\" ").append(LANE_TOP_ATTRIBUTE).append("=\"").append(top).append("\" ")
                .append(LANE_BOTTOM_ATTRIBUTE).append("=\"").append(top + height).append('"');
        if (lane.dayLane()) {
            sb.append(' ').append(DAY_ATTRIBUTE).append("=\"").append(lane.day()).append('"');
        }
        sb.append('>');
        sb.append("<rect class=\"ai-gantt-lane-back\" x=\"").append(PADDING).append("\" y=\"").append(top)
                .append("\" width=\"").append(width - 2 * PADDING).append("\" height=\"").append(height)
                .append("\"/>");
        final String title = laneTitle(section.name());
        final String label = laneLabel(title, LANE_LABEL_CHARS);
        // A button for the keyboard too: a click, or Enter, shows only this lane, or every lane again where it is
        // shown alone.
        sb.append("<text class=\"").append(LANE_LABEL_CLASS).append("\" x=\"").append(PADDING + 6)
                .append("\" y=\"").append(top + height / 2 + 4).append("\" ").append(LANE_NAME_ATTRIBUTE)
                .append("=\"").append(AiChatOverview.escape(section.name())).append("\" tabindex=\"0\" "
                                                                              + "role=\"button\" aria-label=\"")
                .append(AiChatOverview.escape(lane.alone()
                        ? "Show every lane"
                        : "Show only " + title)).append('"');
        if (!label.equals(title)) {
            // Cut short: its whole name kept for Stroom's own tooltip, as a legend item's.
            sb.append(' ').append(FULL_TEXT_ATTRIBUTE).append("=\"").append(AiChatOverview.escape(title))
                    .append('"');
        }
        sb.append('>').append(AiChatOverview.escape(label)).append("</text>");
        // Its rows spread over its height where it is shown alone.
        final double pitch = lane.alone()
                ? (double) (height - 2 * LANE_PADDING) / Math.max(1, rows.size())
                : ROW_HEIGHT;
        for (int row = 0; row < rows.size(); row++) {
            final int centre = (int) Math.round(top + LANE_PADDING + row * pitch + pitch / 2);
            for (final Piece piece : rows.get(row)) {
                appendTask(sb, piece, lane.index(), drawing, centre);
            }
        }
        sb.append("</g>");
    }

    private static void appendTask(final StringBuilder sb,
                                   final Piece piece,
                                   final int laneIndex,
                                   final Drawing drawing,
                                   final int centre) {
        final Task task = piece.task();
        final Scale scale = drawing.scale();
        final String highlight = drawing.highlight();
        final String series = drawing.colours().classOf(task);
        final String classes = series
                               + (task.tags().contains("crit")
                ? " ai-gantt--crit"
                : "")
                               + (task.tags().contains("done")
                ? " ai-gantt--done"
                : "")
                               + (task.tags().contains("active")
                ? " ai-gantt--open"
                : "")
                               + dimmed(series, highlight)
                               + shade(task, drawing);
        final String seriesAttribute = " " + SERIES_ATTRIBUTE + "=\"" + series + "\"";
        final String role = AiGanttHierarchy.role(task, drawing.focus(), drawing.gantt());
        // Its group says which task it is, for its tooltip and its place in the hierarchy.
        sb.append("<g class=\"").append(TASK_CLASS).append(role == null
                ? ""
                : " " + role).append("\" ").append(TASK_ATTRIBUTE).append("=\"").append(piece.key()).append('"');
        if (task.id() != null) {
            sb.append(' ').append(TASK_ID_ATTRIBUTE).append("=\"").append(AiChatOverview.escape(task.id()))
                    .append('"');
        }
        sb.append('>');
        final Task parent = drawing.levels()
                ? AiGanttHierarchy.parentOf(task, drawing.gantt())
                : null;
        final long parentTo = parent == null
                ? Long.MAX_VALUE
                : parent.drawnEnd();
        final double left = left(piece, scale, parentTo);
        final double right = right(piece, scale, parentTo);
        drawing.boxes().add(new Box(task, left, right, centre, task.isMarker(), laneIndex, piece.continued()));
        if (task.isMarker()) {
            // A marker a click pins lists its event as a link in its pinned tooltip; another opens it on a click.
            sb.append("<path class=\"ai-gantt-marker ").append(classes).append('"').append(seriesAttribute)
                    .append(pins(task, drawing.levels())
                            ? ""
                            : eventLinkAttribute(task, true)).append(" d=\"")
                    .append(diamond(scale.position(piece.from()), centre, MARKER_RADIUS))
                    .append("\"/></g>");
            return;
        }
        final double barWidth = right - left;
        final int barHeight = drawing.barHeight();
        final int top = centre - barHeight / 2;
        sb.append("<rect class=\"ai-gantt-bar ").append(classes).append('"').append(seriesAttribute)
                .append(" x=\"").append(number(left)).append("\" y=\"").append(top).append("\" width=\"")
                .append(number(barWidth)).append("\" height=\"").append(barHeight).append("\" rx=\"2\"/>");
        final String label = barLabel(task.name(), barWidth);
        if (label != null) {
            // In a box the bar's size, so it never runs past it; the pointer goes through it to the bar.
            sb.append("<svg class=\"ai-gantt-bar-label-box").append(dimmed(series, highlight)).append('"')
                    .append(seriesAttribute).append(" x=\"").append(number(left)).append("\" y=\"").append(top)
                    .append("\" width=\"").append(number(barWidth)).append("\" height=\"")
                    .append(barHeight).append("\"><text class=\"ai-gantt-bar-label\" x=\"50%\" y=\"")
                    .append((barHeight + 8) / 2).append("\" text-anchor=\"middle\">")
                    .append(AiChatOverview.escape(label)).append("</text></svg>");
        }
        // Its start and end, where the span drawn shows them: a diamond each, its tooltip naming its event and
        // when it was.
        if (piece.startShown() && piece.from() >= scale.from()) {
            appendEdge(sb, scale.position(piece.from()), centre, START, series, highlight,
                    eventLinkAttribute(task, true));
        }
        if (piece.endShown() && piece.to() <= scale.to()) {
            appendEdge(sb, scale.position(piece.to()), centre, END, series, highlight,
                    eventLinkAttribute(task, false));
        }
        sb.append("</g>");
    }

    private static void appendEdge(final StringBuilder sb,
                                   final double x,
                                   final int centre,
                                   final String edge,
                                   final String series,
                                   final String highlight,
                                   final String eventLink) {
        // Of its bar's colour, ringed by the page's background so it shows on the bar (asked for by the user,
        // 2026-11-26).
        sb.append("<path class=\"ai-gantt-edge ").append(series).append(dimmed(series, highlight)).append("\" ")
                .append(SERIES_ATTRIBUTE).append("=\"").append(series).append("\" ").append(EDGE_ATTRIBUTE)
                .append("=\"").append(edge).append('"').append(eventLink).append(" d=\"")
                .append(diamond(x, centre, EDGE_RADIUS))
                .append("\"/>");
    }

    // Every connector among the tasks drawn, each the colour of the task it leads to with an arrowhead there: from a
    // parent to each span of it (in the same lane where it is there), and to the first of its markers in a lane,
    // each marker then to the next in time; hidden unless the links are shown (a class on the SVG) or it is of the
    // task in focus; the browser changes which are in focus. Never in the pointer's way.
    private static void appendLinks(final StringBuilder sb, final Drawing drawing) {
        final List<Box> boxes = drawing.boxes();
        final StringBuilder paths = new StringBuilder();
        final Map<String, List<Box>> markers = new LinkedHashMap<>();
        for (final Box child : boxes) {
            final String parentId = child.task().parent();
            if (parentId == null || child.continued()) {
                continue;
            }
            if (child.marker()) {
                markers.computeIfAbsent(child.lane() + " " + parentId, key -> new ArrayList<>()).add(child);
                continue;
            }
            final Box parent = boxOf(boxes, parentId, child.lane());
            if (parent != null) {
                appendLink(paths, child, parent, false, drawing);
            }
        }
        for (final List<Box> chain : markers.values()) {
            final Box first = chain.get(0);
            final Box parent = boxOf(boxes, first.task().parent(), first.lane());
            if (parent == null) {
                continue;
            }
            // In time order, those at one time as drawn left to right.
            chain.sort((a, b) -> a.task().start() == b.task().start()
                    ? Double.compare(a.left(), b.left())
                    : Long.compare(a.task().start(), b.task().start()));
            appendLink(paths, chain.get(0), parent, false, drawing);
            for (int i = 1; i < chain.size(); i++) {
                appendLink(paths, chain.get(i), chain.get(i - 1), true, drawing);
            }
        }
        if (!paths.isEmpty()) {
            sb.append("<g class=\"ai-gantt-links\">").append(paths).append("</g>");
        }
    }

    // A connector to a child from its parent (or, in a chain, from the marker before it): its line and arrowhead in
    // a group of the child's colour, saying whose it is (the child's own parent) for the task in focus.
    private static void appendLink(final StringBuilder sb,
                                   final Box child,
                                   final Box from,
                                   final boolean chain,
                                   final Drawing drawing) {
        final Task task = child.task();
        final String parentId = task.parent();
        final String series = drawing.colours().classOf(task);
        final boolean ofFocus = isFocusLink(task.id(), parentId, drawing.focus());
        final int barHeight = drawing.barHeight();
        final String classes = LINK_CLASS + " " + series + shade(task, drawing) + dimmed(series, drawing.highlight())
                               + (chain
                ? " " + LINK_CHAIN_CLASS
                : "")
                               + (ofFocus
                ? " " + LINK_FOCUS_CLASS
                : "");
        final String line = chain
                ? chainConnector(from, child, barHeight)
                : connector(child, from, barHeight);
        sb.append("<g class=\"").append(classes).append("\" ").append(SERIES_ATTRIBUTE).append("=\"").append(series)
                .append("\" ").append(LINK_CHILD_ATTRIBUTE).append("=\"")
                .append(AiChatOverview.escape(nullToEmpty(task.id()))).append("\" ").append(LINK_PARENT_ATTRIBUTE)
                .append("=\"").append(AiChatOverview.escape(parentId)).append("\"><path class=\"")
                .append(LINK_LINE_CLASS).append("\" d=\"").append(line).append("\"/><path class=\"")
                .append(LINK_ARROW_CLASS).append("\" d=\"").append(arrowhead(child, from, barHeight, chain))
                .append("\"/></g>");
    }

    // Where the task of an id is drawn: in a lane, else the first of that id; null if it isn't.
    private static Box boxOf(final List<Box> boxes, final String id, final int lane) {
        Box first = null;
        for (final Box box : boxes) {
            if (id.equals(box.task().id())) {
                if (box.lane() == lane) {
                    return box;
                } else if (first == null) {
                    first = box;
                }
            }
        }
        return first;
    }

    /// @param task  A task.
    /// @param start True for the event it starts at (a marker's own), false for the one it ends at.
    /// @return The chat's link opening that event in Stroom's data viewer ([ChatLinks#openStreamLink]), or null if
    /// the block names none (no `%% refs`; a marker has no end).
    static String eventLink(final Task task, final boolean start) {
        final MermaidGantt.Ref ref = task.refOf(start);
        return ref == null
                ? null
                : ChatLinks.openStreamLink(ref.streamId(), ref.eventId());
    }

    // The attribute giving the link opening an end's (or a marker's) event, with a space before it; empty for none.
    private static String eventLinkAttribute(final Task task, final boolean start) {
        final String link = eventLink(task, start);
        return link == null
                ? ""
                : " " + EVENT_LINK_ATTRIBUTE + "=\"" + AiChatOverview.escape(link) + "\"";
    }

    // A diamond's path about a point.
    private static String diamond(final double x, final int centre, final int radius) {
        return "M" + number(x) + "," + (centre - radius) + " L" + number(x + radius) + "," + centre + " L"
               + number(x) + "," + (centre + radius) + " L" + number(x - radius) + "," + centre + " Z";
    }

    // The class of what isn't of the series picked out; nothing with none picked out.
    private static String dimmed(final String series, final String highlight) {
        return isDimmed(series, highlight)
                ? " " + DIMMED_CLASS
                : "";
    }

    private static void appendAxis(final StringBuilder sb,
                                   final Scale scale,
                                   final boolean dayLanes,
                                   final boolean weekLanes,
                                   final int top,
                                   final int bottom) {
        sb.append("<g class=\"ai-gantt-axis\">");
        for (final AxisLabel label : axisLabels(scale, dayLanes, weekLanes)) {
            final String x = number(label.x());
            if (label.row() == 1) {
                sb.append("<line class=\"ai-gantt-grid\" x1=\"").append(x).append("\" y1=\"").append(top)
                        .append("\" x2=\"").append(x).append("\" y2=\"").append(bottom).append("\"/>");
                sb.append("<text class=\"ai-gantt-tick\" x=\"").append(x).append("\" y=\"")
                        .append(bottom + TIME_ROW).append("\" text-anchor=\"middle\">")
                        .append(AiChatOverview.escape(label.text())).append("</text>");
            } else {
                // A date: from its tick on, so it never runs left of the day it names; a first day's without room
                // there, ending before the next day's.
                sb.append("<text class=\"ai-gantt-tick ai-gantt-date\" x=\"").append(x).append("\" y=\"")
                        .append(bottom + DATE_ROW).append("\" text-anchor=\"").append(label.end()
                                ? "end"
                                : "start").append("\">")
                        .append(AiChatOverview.escape(label.text())).append("</text>");
            }
        }
        sb.append("<line class=\"ai-gantt-baseline\" x1=\"").append(PLOT_LEFT).append("\" y1=\"").append(bottom)
                .append("\" x2=\"").append(number(scale.right())).append("\" y2=\"").append(bottom).append("\"/>");
        sb.append("</g>");
    }

    // The legend's entries: each series of a task drawn (in the span and level shown) with a colour, in the order
    // of the colours, then those without one as one grey entry.
    private static List<LegendEntry> legendEntries(final Colours colours,
                                                   final List<Box> boxes,
                                                   final Drawing drawing) {
        final Set<String> shown = new LinkedHashSet<>();
        for (final Box box : boxes) {
            shown.add(colours.seriesOf(box.task()));
        }
        final List<LegendEntry> entries = new ArrayList<>();
        int others = 0;
        boolean otherShown = false;
        for (final String name : colours.names()) {
            if (!shown.contains(name)) {
                continue;
            }
            final String colour = colourClass(name, colours.names());
            if (!GREY.equals(colour)) {
                entries.add(new LegendEntry(name, colour));
            } else if (OTHER.equals(name)) {
                otherShown = true;
            } else {
                others++;
            }
        }
        if (shown.contains(OTHER) && !colours.names().contains(OTHER)) {
            otherShown = true;
        }
        if (colours.byAction() && (otherShown || others > 0)) {
            entries.add(new LegendEntry(OTHER_ACTIONS, GREY));
        } else if (otherShown || others > 0) {
            entries.add(new LegendEntry(otherShown && others == 0
                    ? OTHER
                    : (otherShown
                            ? OTHER + " and "
                            : "") + others + " more", GREY));
        }
        return entries;
    }

    // The legend: a swatch and name for each entry, wrapped to the chart's width. Returns the y below it.
    private static int appendLegend(final StringBuilder sb,
                                    final List<LegendEntry> entries,
                                    final int top,
                                    final int plotRight,
                                    final String highlight) {
        if (entries.isEmpty()) {
            return top;
        }
        sb.append("<g class=\"ai-gantt-legend\">");
        int x = PLOT_LEFT;
        int y = top + 4;
        for (final LegendEntry entry : entries) {
            final String text = shortened(entry.name(), LEGEND_NAME_CHARS);
            final int width = LEGEND_SWATCH + 6 + text.length() * LEGEND_CHAR_WIDTH;
            if (x > PLOT_LEFT && x + width > plotRight) {
                x = PLOT_LEFT;
                y += LEGEND_ROW_HEIGHT;
            }
            // A button of its own: a click, or Enter or Space when focused, picks its series out.
            final String series = entry.colour();
            sb.append("<g class=\"").append(LEGEND_ITEM_CLASS).append(dimmed(series, highlight)).append("\" ")
                    .append(SERIES_ATTRIBUTE).append("=\"").append(series).append("\" tabindex=\"0\" "
                                                                                + "role=\"button\" aria-pressed=\"")
                    .append(series.equals(highlight)).append("\" aria-label=\"")
                    .append(AiChatOverview.escape("Pick out " + entry.name())).append('"');
            if (!text.equals(entry.name())) {
                // Cut short: its whole text kept for its tooltip.
                sb.append(' ').append(FULL_TEXT_ATTRIBUTE).append("=\"").append(AiChatOverview.escape(entry.name()))
                        .append('"');
            }
            sb.append('>');
            sb.append("<rect class=\"ai-gantt-swatch ").append(series).append("\" x=\"").append(x)
                    .append("\" y=\"").append(y).append("\" width=\"").append(LEGEND_SWATCH).append("\" height=\"")
                    .append(LEGEND_SWATCH).append("\" rx=\"2\"/>");
            sb.append("<text class=\"ai-gantt-legend-text\" x=\"").append(x + LEGEND_SWATCH + 6).append("\" y=\"")
                    .append(y + LEGEND_SWATCH - 1).append("\">").append(AiChatOverview.escape(text))
                    .append("</text></g>");
            x += width + LEGEND_GAP;
        }
        sb.append("</g>");
        return y + LEGEND_ROW_HEIGHT;
    }

    /// @param title A chart's title.
    /// @return The zone its times are in, as the note at its end says it: a range's zone (`UTC`, `GMT +11:00`,
    /// `GMT +10:00 / +11:00`), or an older Stroom's "times in" zone (e.g. `Australia/Canberra`); null where it says
    /// none.
    static String zoneOf(final String title) {
        if (title == null) {
            return null;
        }
        String rest = title.strip();
        while (true) {
            final int open = noteStart(rest);
            if (open <= 0) {
                return null;
            }
            final String note = rest.substring(open + 1, rest.endsWith(")")
                    ? rest.length() - 1
                    : rest.length());
            if (isRangeNote(note)) {
                return note.substring(note.lastIndexOf('(') + 1, note.length() - 1);
            } else if (note.startsWith(ZONE_NOTE)) {
                return note.substring(ZONE_NOTE.length()).strip();
            }
            rest = rest.substring(0, open).strip();
        }
    }

    /// @param note A bracketed note's text.
    /// @return True if it is the range of time a chart is of and its zone, as the tools write it (2026-11-29), e.g.
    /// `2026-10-23 00:00 – 2026-10-31 00:00 (UTC)` or `... (GMT +10:00 / +11:00)`.
    static boolean isRangeNote(final String note) {
        return note != null && note.matches(RANGE_NOTE);
    }

    // Where the note at the end of a title starts (its opening bracket), or -1 if it doesn't end with one: a
    // bracketed "incomplete", "times in ..." or range of time, or an "(incomplete" cut short with an ellipsis.
    private static int noteStart(final String text) {
        if (text.endsWith(")")) {
            int depth = 0;
            for (int i = text.length() - 1; i >= 0; i--) {
                final char c = text.charAt(i);
                if (c == ')') {
                    depth++;
                } else if (c == '(') {
                    depth--;
                    if (depth == 0) {
                        final String inner = text.substring(i + 1, text.length() - 1);
                        return inner.equals(INCOMPLETE_NOTE) || inner.startsWith(ZONE_NOTE) || isRangeNote(inner)
                                ? i
                                : -1;
                    }
                }
            }
            return -1;
        } else if (text.endsWith(ELLIPSIS)) {
            final int open = text.lastIndexOf('(');
            final String inner = open < 0
                    ? ""
                    : text.substring(open + 1, text.length() - ELLIPSIS.length());
            return !inner.isEmpty() && INCOMPLETE_NOTE.startsWith(inner)
                    ? open
                    : -1;
        }
        return -1;
    }

    // A child's shade of its parent's colour, coloured by relation (where it shares its parent's colour); none
    // otherwise.
    private static String shade(final Task task, final Drawing drawing) {
        if (!drawing.levels() || !drawing.colours().byRelation()) {
            return "";
        }
        final int shade = AiGanttHierarchy.shadeOf(task, drawing.gantt());
        return shade == 0
                ? ""
                : " " + SHADE_CLASS + shade;
    }

    // A piece's ends are held to the span drawn, so a zoomed chart cuts it at the plot's edges; a bar widened to
    // MIN_BAR_WIDTH is as [#right] places it, its left that far before its right.
    private static double left(final Piece piece, final Scale scale, final long parentTo) {
        return piece.task().isMarker()
                ? scale.position(piece.from()) - MARKER_RADIUS
                : Math.min(scale.position(Math.max(piece.from(), scale.from())),
                        right(piece, scale, parentTo) - MIN_BAR_WIDTH);
    }

    // A bar's right: its end, at least MIN_BAR_WIDTH past its start; one widened past its parent's end (parentTo,
    // Long.MAX_VALUE for none) is shifted left to end there, no further than its own end, so it stays within its
    // parent at the same width (the headless round of 2026-11-30: a 19-second span ending at its task's end stuck
    // out 2px past it).
    private static double right(final Piece piece, final Scale scale, final long parentTo) {
        if (piece.task().isMarker()) {
            return scale.position(piece.from()) + MARKER_RADIUS;
        }
        final long from = Math.max(piece.from(), scale.from());
        final long to = Math.min(piece.to(), scale.to());
        final double end = scale.position(to);
        final double widened = scale.position(from) + MIN_BAR_WIDTH;
        if (end >= widened || parentTo == Long.MAX_VALUE) {
            return Math.max(end, widened);
        }
        return Math.max(end, Math.min(widened, scale.position(Math.min(parentTo, scale.to()))));
    }

    // The end of the piece a piece's bar is held within: its parent's in the lane's packing, else its parent
    // task's; Long.MAX_VALUE for none.
    private static long parentTo(final Piece parent) {
        return parent == null
                ? Long.MAX_VALUE
                : parent.to();
    }

    private static String shortened(final String text, final int maxChars) {
        return text.length() > maxChars
                ? text.substring(0, maxChars - 1) + "…"
                : text;
    }

    private static String nullToEmpty(final String text) {
        return text == null
                ? ""
                : text;
    }

    // The number in a run of digits, or -1 if it isn't one.
    private static int digits(final String text, final int from, final int to) {
        int value = 0;
        for (int i = from; i < to; i++) {
            final char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            value = value * 10 + (c - '0');
        }
        return value;
    }

    private static String twoDigits(final int value) {
        return value < 10
                ? "0" + value
                : String.valueOf(value);
    }

    // A coordinate to a tenth of a pixel, as SVG takes it.
    private static String number(final double value) {
        final long tenths = Math.round(value * 10);
        final long whole = tenths / 10;
        final long tenth = Math.abs(tenths % 10);
        return tenth == 0
                ? String.valueOf(whole)
                : (tenths < 0 && whole == 0
                        ? "-"
                        : "") + whole + "." + tenth;
    }


    // --------------------------------------------------------------------------------


    /// Where times are drawn across the chart.
    ///
    /// @param from  The axis's first time.
    /// @param to    Its last, after `from`.
    /// @param left  The x of `from`.
    /// @param right The x of `to`.
    record Scale(long from, long to, double left, double right) {

        /// @param time A time.
        /// @return Its x.
        double position(final long time) {
            return left + (right - left) * (time - from) / (double) (to - from);
        }
    }


    // --------------------------------------------------------------------------------


    /// How a chart is drawn.
    ///
    /// @param level     The level of detail of a chart with levels.
    /// @param view      The span to draw, or null for the whole period (midnight to midnight where lanes are days).
    /// @param width     The width to draw it at.
    /// @param highlight The series picked out, or null for none.
    /// @param links     True to show every child-to-parent connector.
    /// @param focus     The id of the task in focus, or null for none.
    /// @param scheme    The colour scheme of a chart with levels ([#BY_RELATION] or [#BY_KIND]).
    /// @param lane      The section shown alone (its lane's label clicked), or null for every lane.
    record Settings(int level,
                    long[] view,
                    int width,
                    String highlight,
                    boolean links,
                    String focus,
                    String scheme,
                    String lane) {

        // No other constructor: GWT's compiler fails on a record whose extra constructor calls its canonical one
        // ("body is null").
    }


    // --------------------------------------------------------------------------------


    /// A task as a lane draws it.
    ///
    /// @param task       The task.
    /// @param key        Which it is in the chart drawn ([#taskKey]).
    /// @param from       Where it starts on the axis: its start, or its time of day where lanes are days.
    /// @param to         Where it ends on the axis.
    /// @param startShown True if its start is in the lane (not a day before).
    /// @param endShown   True if its end is in the lane (not a day after).
    /// @param continued  True if it started in an earlier day's lane.
    record Piece(Task task, String key, long from, long to, boolean startShown, boolean endShown,
                 boolean continued) {

    }


    // --------------------------------------------------------------------------------


    /// Where a task is drawn.
    ///
    /// @param task      The task.
    /// @param left      The x of its left (a marker's diamond's).
    /// @param right     The x of its right.
    /// @param centre    The y of its middle.
    /// @param marker    True if it is a marker.
    /// @param lane      The index of its lane.
    /// @param continued True if it is a task continued from an earlier day's lane.
    record Box(Task task, double left, double right, int centre, boolean marker, int lane, boolean continued) {

    }


    // --------------------------------------------------------------------------------


    /// A label of the axis.
    ///
    /// @param x    Where it is.
    /// @param text What it says.
    /// @param row  1 for the times, 2 for the dates below them.
    /// @param end  True if it ends at `x` (a first day's date before the next midnight's), false if it starts or is
    ///             centred there.
    record AxisLabel(double x, String text, int row, boolean end) {

    }


    // --------------------------------------------------------------------------------


    /// A chart's title apart from its notes ([#titleParts]).
    ///
    /// @param title The title.
    /// @param notes The notes, as one line, or null for none.
    record TitleParts(String title, String notes) {

    }


    // --------------------------------------------------------------------------------


    // A lane as drawn: its section, its index, its top and its height, and what its times are drawn less where
    // lanes are days or weeks ([#DAY_ATTRIBUTE]).
    private record Lane(Section section, int index, int top, int height, boolean dayLane, long day,
                        boolean alone) {

    }


    // --------------------------------------------------------------------------------


    // An entry of the legend: its name and its colour's class.
    private record LegendEntry(String name, String colour) {

    }


    // --------------------------------------------------------------------------------


    // A piece placed in a row, from its left to its right.
    private record Entry(Piece piece, double left, double right) {

    }


    // --------------------------------------------------------------------------------


    // Rows of pieces placed, for packing: a family's, or a lane's.
    private static final class Block {

        private final List<List<Entry>> rows = new ArrayList<>();

        List<List<Entry>> rows() {
            return rows;
        }

        void put(final int row, final Entry entry) {
            while (rows.size() <= row) {
                rows.add(new ArrayList<>());
            }
            rows.get(row).add(entry);
        }

        // The first row, from the least, a block fits at: none of its rows overlapping this one's there.
        int fit(final Block block, final int least) {
            int at = least;
            while (!fits(block, at)) {
                at++;
            }
            return at;
        }

        void add(final Block block, final int at) {
            for (int i = 0; i < block.rows.size(); i++) {
                for (final Entry entry : block.rows.get(i)) {
                    put(at + i, entry);
                }
            }
        }

        private boolean fits(final Block block, final int at) {
            for (int i = 0; i < block.rows.size() && at + i < rows.size(); i++) {
                for (final Entry entry : block.rows.get(i)) {
                    for (final Entry other : rows.get(at + i)) {
                        if (entry.left() < other.right() + ROW_GAP && other.left() < entry.right() + ROW_GAP) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }
    }


    // --------------------------------------------------------------------------------


    // What a drawing's tasks are coloured by: each task's series (its name, its level-1 activity's, or its kind),
    // and the series in the order of their colours, of the whole chart so they never change between levels or
    // zooms.
    private static final class Colours {

        private final List<String> names;
        private final Map<String, Task> byId;
        private final boolean levels;
        private final String scheme;
        // By action: each action's name in the legend, by its spelling ignoring case.
        private final Map<String, String> actionNames;

        private Colours(final List<String> names,
                        final Map<String, Task> byId,
                        final boolean levels,
                        final String scheme,
                        final Map<String, String> actionNames) {
            this.names = names;
            this.byId = byId;
            this.levels = levels;
            this.scheme = scheme;
            this.actionNames = actionNames;
        }

        static Colours of(final MermaidGantt gantt, final String scheme) {
            final boolean levels = gantt.maxLevel() > 0;
            final Map<String, Task> byId = new HashMap<>();
            for (final Section section : gantt.getSections()) {
                for (final Task task : section.tasks()) {
                    if (task.id() != null && !byId.containsKey(task.id())) {
                        byId.put(task.id(), task);
                    }
                }
            }
            final String chosen = levels
                    ? scheme(scheme)
                    : BY_RELATION;
            final Map<String, String> actionNames = new HashMap<>();
            final List<String> names = new ArrayList<>();
            if (BY_ACTION.equals(chosen)) {
                // The commonest actions first, so they take the colours.
                for (final String action : actions(gantt)) {
                    actionNames.put(action.toLowerCase(), action);
                    names.add(action);
                }
            }
            final Colours colours = new Colours(names, byId, levels, chosen, actionNames);
            for (final Section section : gantt.getSections()) {
                for (final Task task : section.tasks()) {
                    final String series = colours.seriesOf(task);
                    if (!colours.names.contains(series)) {
                        colours.names.add(series);
                    }
                }
            }
            // Grey last: never one of the colours.
            if (colours.names.remove(OTHER)) {
                colours.names.add(OTHER);
            }
            return colours;
        }

        List<String> names() {
            return names;
        }

        // True for the colours of each task's level-1 theme (the default), where a child is a shade of its parent.
        boolean byRelation() {
            return BY_RELATION.equals(scheme);
        }

        // True for the colours of what was done in each task.
        boolean byAction() {
            return BY_ACTION.equals(scheme);
        }

        String classOf(final Task task) {
            return colourClass(seriesOf(task), names);
        }

        // The level-1 task a task belongs to, following its parents; null where it belongs to none.
        Task rootOf(final Task task) {
            Task root = task;
            final Set<String> seen = new HashSet<>();
            for (int depth = 0; depth < MAX_DEPTH && root.parent() != null && seen.add(root.parent()); depth++) {
                final Task parent = byId.get(root.parent());
                if (parent == null || parent == root) {
                    break;
                }
                root = parent;
            }
            return root.level() == FIRST_LEVEL
                    ? root
                    : null;
        }

        // A task's series: in a chart without levels, the series it names (`%% series`), else its name less the
        // count of events it ends in (so a span's label with 2 events and with 4 share a colour, as gantt_chart
        // keeps them as one label); by kind, its kind (Other for none); by action, its action as the legend names it
        // (ignoring case; Other for none); by relation, the level-1 task it belongs to
        // (itself for one): the series that names, else its name (so a theme's pieces, a bar a day each labelled by
        // its own, share a colour, as gantt_chart keeps them as one label), Other for a finer task in none.
        String seriesOf(final Task task) {
            if (!levels) {
                return ownSeries(task);
            } else if (BY_KIND.equals(scheme)) {
                return task.kind() == null
                        ? OTHER
                        : task.kind();
            } else if (byAction()) {
                final String action = task.action() == null
                        ? null
                        : actionNames.get(task.action().toLowerCase());
                return action == null
                        ? OTHER
                        : action;
            }
            final Task root = rootOf(task);
            if (root == null) {
                return OTHER;
            }
            return root.series() == null
                    ? root.name()
                    : root.series();
        }

        // The series a task names, else its name less its count of events.
        private static String ownSeries(final Task task) {
            return task.series() == null
                    ? MermaidGantt.withoutCount(task.name())
                    : task.series();
        }
    }


    // --------------------------------------------------------------------------------


    // What every task of a drawing is drawn with: the chart drawn, whether the whole chart has levels (so a click
    // pins a task with an id), its colours, its scale, the series picked out, the task in focus (null for none), and
    // where each task drawn is (filled as they are drawn).
    private record Drawing(MermaidGantt gantt,
                           boolean levels,
                           Colours colours,
                           Scale scale,
                           String highlight,
                           String focus,
                           List<Box> boxes,
                           int barHeight) {

    }
}
