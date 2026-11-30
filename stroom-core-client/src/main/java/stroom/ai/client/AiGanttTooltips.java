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
import stroom.ai.shared.MermaidGantt.About;
import stroom.ai.shared.MermaidGantt.Task;
import stroom.ai.shared.MermaidGanttParser;
import stroom.svg.shared.SvgImage;
import stroom.widget.util.client.HtmlBuilder;
import stroom.widget.util.client.HtmlBuilder.Attribute;
import stroom.widget.util.client.TableBuilder;
import stroom.widget.util.client.TableCell;

import com.google.gwt.safehtml.shared.SafeHtml;
import com.google.gwt.safehtml.shared.SafeHtmlUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/// The HTML of the tooltips of the chat's charts ([AiGanttChart]), shown in Stroom's own tooltip
/// ([AiGanttTooltip]): a task's name in bold with a swatch of its colour, then at most a few short lines, each a
/// muted label and a plain value, every text escaped. A task's lines are when it was from and to and its duration
/// (with how much of that was active, for one holding finer spans whose active time is known), then:
///
/// * for a task with children (a task, a theme or a run): what it is or how it was made, how many events it
///   is made of, and what it contains (its first few children's names);
/// * for any other: the events it starts and ends at and what they were of, then what it is and its events (a
///   period's, the events during it).
///
/// A bar's end has its own: its event, when, what it was of, and its bar. An end, or a marker a click doesn't pin
/// ([AiGanttChart#pins]), whose event is in Stroom (the block's `%% refs`) adds that a click opens it. A bar or a
/// marker pinned by a click has its tooltip kept open by it ([#pinned]): its whole name, a button copying it, the
/// events it starts and ends at (a marker's own) as links, which open them (each said once, as its link), and its
/// count of events as a link to a table of them. A hover tooltip is see-through and placed off the row pointed at
/// ([#placement]). A legend item or a lane's label cut short shows its whole name; the chart's help button, how to
/// use the chart. The lines are worked out apart from the markup, so they can be tested.
final class AiGanttTooltips {

    /// The most lines a task's tooltip has, below its name.
    static final int MAX_LINES = 7;
    /// The label of the line of how many events a task is made of.
    static final String MADE_OF = "Made of";
    /// The label of the line of how many events fell during a period (a state from its start event to its end),
    /// in place of [#MADE_OF] (decided by the user 2026-11-29: a period is made of its start and end, linked as any
    /// bar's are, and its table lists every event in its time).
    static final String DURING = "Events";
    /// The class of the button copying a pinned tooltip's name.
    static final String COPY_CLASS = "ai-gantt-tooltip-copy";
    /// The class of a pinned tooltip's line holding a copy button (its name, or a time's value): the button shows
    /// only while the pointer is over the line (a time's whole row) or the focus is in it (asked for by the user
    /// 2026-11-30, as Stroom's tables show their copy icons and the chat its messages' buttons).
    static final String COPYABLE_CLASS = "ai-gantt-tooltip-copyable";
    // The class of a tooltip's name.
    private static final String NAME_CLASS = "ai-gantt-tooltip-name";
    /// The attribute holding the text the copy button copies.
    static final String COPY_TEXT_ATTRIBUTE = "data-copy-text";
    /// The title of the button copying a pinned tooltip's name.
    static final String COPY_LABEL = "Copy label";
    /// The title of a button copying one of a pinned tooltip's times.
    static final String COPY_UTC_LABEL = "Copy as UTC";
    // Keeps a copy button on the line of the word before it.
    private static final String WORD_JOINER = "&#8288;";
    /// The class of a hover tooltip's content (not pinned): see-through, letting the pointer through.
    static final String HOVER_CLASS = "ai-gantt-tooltip--hover";
    /// The room between a bar and its tooltip, above or below it, in pixels.
    static final double BAR_GAP = 4;
    /// The room between a marker (or a bar's end) and its tooltip: more than a bar's, so it is clear of the diamond.
    static final double MARKER_GAP = 8;
    /// The most children listed in a task's "Contains", one a line; the rest are counted.
    static final int MAX_CHILDREN_NAMED = 3;
    /// The label of the list of what a task contains.
    static final String CONTAINS = "Contains";
    /// The class of a line of what a task contains.
    static final String CONTAINED_CLASS = "ai-gantt-tooltip-contained";
    /// The class of the tooltip's content.
    static final String TOOLTIP_CLASS = "ai-gantt-tooltip";

    // A tooltip's times in full, From and To alike, then each its zone (asked for by the user 2026-11-30).
    private static final String TIME_FORMAT = "%a %d %b %Y %H:%M:%S";
    private static final String UTC = "UTC";
    private static final String GMT = "GMT";
    /// Offsets known nowhere: a chart's own single offset (or UTC) is still said, but not which of several.
    static final Offsets NO_OFFSETS = new Offsets() {
        @Override
        public String ofZone(final String zoneId, final long wallClock) {
            return null;
        }

        @Override
        public String ofUser(final long wallClock) {
            return null;
        }
    };
    private static final String SEPARATOR = " · ";
    private static final String LABEL_CLASS = "ai-gantt-tooltip-label";
    /// What an end's, or a marker's, tooltip adds where its event is in Stroom.
    static final String OPEN_HINT = "Click to open the event";
    /// The class of a link in a pinned tooltip, opening an event.
    static final String LINK_CLASS = "ai-gantt-tooltip-link";
    private static final String HINT_CLASS = "ai-gantt-tooltip-hint";

    private AiGanttTooltips() {
        // Static only.
    }

    /// @param task   A task drawn.
    /// @param gantt  The whole chart it is in (every level), for its children.
    /// @param colour The class of its colour ([AiGanttChart#colourClass]).
    /// @return Its tooltip.
    static SafeHtml task(final Task task, final MermaidGantt gantt, final String colour) {
        return task(task, gantt, colour, NO_OFFSETS);
    }

    /// @param task    A task drawn.
    /// @param gantt   The whole chart it is in (every level), for its children and its zone.
    /// @param colour  The class of its colour ([AiGanttChart#colourClass]).
    /// @param offsets The browser's knowledge of zones, for each time's offset ([#zoned]).
    /// @return Its tooltip.
    static SafeHtml task(final Task task, final MermaidGantt gantt, final String colour, final Offsets offsets) {
        return html(task.name(), colour, lines(task, gantt, false, offsets), contained(task, gantt, false),
                hint(task, null, gantt), List.of(), true);
    }

    /// @param task   A task pinned by a click.
    /// @param gantt  The whole chart it is in (every level).
    /// @param colour The class of its colour.
    /// @return Its tooltip as it stays open while it is pinned: its name with a button copying it, its lines (but
    /// those of the events linked below, said once: chat 197, 2026-11-29), then the events it starts and ends at (a
    /// marker's own) as links opening them ([#eventLinks]) and its count of events as a link to a table of them
    /// ([#eventsLink]), reached by Tab.
    static SafeHtml pinned(final Task task, final MermaidGantt gantt, final String colour) {
        return pinned(task, gantt, colour, NO_OFFSETS);
    }

    /// @param task    A task pinned by a click.
    /// @param gantt   The whole chart it is in (every level).
    /// @param colour  The class of its colour.
    /// @param offsets The browser's knowledge of zones, for each time's offset ([#zoned]).
    /// @return Its pinned tooltip, as [#pinned(Task, MermaidGantt, String)] gives it.
    static SafeHtml pinned(final Task task, final MermaidGantt gantt, final String colour, final Offsets offsets) {
        final List<EventLink> links = new ArrayList<>(eventLinks(task));
        final EventLink events = eventsLink(task, gantt);
        if (events != null) {
            links.add(events);
        }
        return html(pinnedTitle(task), colour, lines(task, gantt, true, offsets), contained(task, gantt, true), null,
                links, false, copies(task, gantt, offsets));
    }

    /// @param task    A task pinned.
    /// @param gantt   The whole chart it is in, for its zone.
    /// @param offsets The browser's knowledge of zones.
    /// @return What its pinned tooltip's From and To (a marker's At) copy, by their labels: each time in UTC in
    /// Stroom's own format ([#utcCopy]); none where its offset isn't known.
    static Map<String, String> copies(final Task task, final MermaidGantt gantt, final Offsets offsets) {
        final String zone = gantt == null
                ? null
                : AiGanttChart.zoneOf(gantt.getTitle());
        final Map<String, String> copies = new HashMap<>();
        putCopy(copies, task.isMarker()
                ? "At"
                : "From", utcCopy(task.start(), zone, offsets, task.startOffset()));
        if (!task.isMarker()) {
            putCopy(copies, "To", utcCopy(task.end(), zone, offsets, task.endOffset()));
        }
        return copies;
    }

    private static void putCopy(final Map<String, String> copies, final String label, final String text) {
        if (text != null) {
            copies.put(label, text);
        }
    }

    /// @param task A task pinned.
    /// @return Its pinned tooltip's title, which its copy button copies: its whole name where the block carries one
    /// (`%% name`, where the name on its bar was cut; decided by the user 2026-11-29), else its name as shown. A
    /// hover tooltip keeps the name as shown.
    static String pinnedTitle(final Task task) {
        return task.wholeName();
    }

    /// @param task  A task pinned.
    /// @param gantt The whole chart it is in.
    /// @return The link to a table of the events it is made of ([ChatLinks#spanEventsLink]), labelled
    /// [#MADE_OF] and named by their count (e.g. `11 events`); a period's, of the events during it, labelled
    /// [#DURING] (e.g. `193 events during it`); null where the chart doesn't say which table it is of, or the task
    /// has no id or no events.
    static EventLink eventsLink(final Task task, final MermaidGantt gantt) {
        final About about = task.about();
        if (gantt == null || gantt.getTable() == null || task.id() == null || about == null) {
            return null;
        }
        final boolean period = about.during() >= 0;
        final int count = period
                ? about.during()
                : about.events();
        if (count <= 0) {
            return null;
        }
        final String href = ChatLinks.spanEventsLink(task.id(), count);
        if (href == null) {
            return null;
        }
        return period
                ? new EventLink(DURING, eventsDuring(count), href)
                : new EventLink(MADE_OF, eventCount(count), href);
    }

    /// @param events How many events fell during a period.
    /// @return Them counted, e.g. `1 event during it`, `193 events during it`.
    static String eventsDuring(final int events) {
        return eventCount(events) + " during it";
    }

    /// @param events How many events.
    /// @return Them counted, e.g. `1 event`, `11 events`.
    static String eventCount(final int events) {
        return events + (events == 1
                ? " event"
                : " events");
    }

    /// @param task   A bar.
    /// @param start  True for its start, false for its end.
    /// @param colour The class of its colour.
    /// @return The tooltip of its end: the event it is (or "Start" or "End"), when, what it was of, and the bar.
    static SafeHtml edge(final Task task, final boolean start, final String colour) {
        return edge(task, start, colour, null, NO_OFFSETS);
    }

    /// @param task      A bar.
    /// @param start     True for its start, false for its end.
    /// @param colour    The class of its colour.
    /// @param chartZone The zone the chart's times are in ([AiGanttChart#zoneOf]), or null where it says none.
    /// @param offsets   The browser's knowledge of zones, for its time's offset ([#zoned]).
    /// @return The tooltip of its end, as [#edge(Task, boolean, String)] gives it, its time with its zone.
    static SafeHtml edge(final Task task,
                         final boolean start,
                         final String colour,
                         final String chartZone,
                         final Offsets offsets) {
        return html(edgeName(task, start), colour, edgeLines(task, start, chartZone, offsets), List.of(),
                hint(task, start, null), List.of(), true);
    }

    /// @param task  A task.
    /// @param start For one of a bar's ends, true for its start and false for its end; null for the task itself.
    /// @param gantt The whole chart it is in (every level), for whether a click pins it; null for an end.
    /// @return What its tooltip adds where a click opens its event ([#OPEN_HINT]): for an end whose event is in
    /// Stroom, or a marker whose is that a click doesn't pin ([AiGanttChart#pins]); null otherwise (a bar itself, and
    /// a marker a click pins, pin their hierarchy, the pinned tooltip linking their events).
    static String hint(final Task task, final Boolean start, final MermaidGantt gantt) {
        if (start == null) {
            return task.isMarker() && AiGanttChart.eventLink(task, true) != null
                   && (gantt == null || !AiGanttChart.pins(task, gantt))
                    ? OPEN_HINT
                    : null;
        }
        return AiGanttChart.eventLink(task, start) != null
                ? OPEN_HINT
                : null;
    }

    /// @param task A task.
    /// @return The links a pinned tooltip lists, opening the events it starts and ends at in Stroom (a marker's
    /// own), each labelled by what it is and named by its event's label (the `%% about`'s start or end detail, e.g.
    /// `View CUST-00739`), else by its event (e.g. `record.view`, or "Start" or "End"); empty for none.
    static List<EventLink> eventLinks(final Task task) {
        final List<EventLink> links = new ArrayList<>();
        final String start = AiGanttChart.eventLink(task, true);
        if (start != null) {
            links.add(new EventLink(task.isMarker()
                    ? "Event"
                    : "Start event", linkName(task, true), start));
        }
        final String end = AiGanttChart.eventLink(task, false);
        if (end != null) {
            links.add(new EventLink("End event", linkName(task, false), end));
        }
        return links;
    }

    /// @param levels The chart's deepest level of detail ([MermaidGantt#maxLevel]), 0 for a chart without levels
    ///               (no detail and colour drop-downs, nor Show links).
    /// @return The tooltip of a chart's help button: how to use it.
    static SafeHtml help(final int levels) {
        return help(levels, null);
    }

    /// @param levels The chart's deepest level of detail, 0 for a chart without levels.
    /// @param gantt  The chart, its levels named by what their bars are where it says; null to name them by place.
    /// @return The help tooltip: what each part of the chart does.
    static SafeHtml help(final int levels, final MermaidGantt gantt) {
        return html(AiMermaidCharts.HELP_LABEL, null, helpLines(levels, gantt), List.of(), null, List.of(), false);
    }

    /// @param levels The chart's deepest level of detail, 0 for a chart without levels.
    /// @return The help tooltip's lines: what each part of the chart does; the detail drop-down's levels as it
    /// names them ([AiGanttChart#levelName]): Themes or Activities in a chart of two.
    static List<Line> helpLines(final int levels) {
        return helpLines(levels, null);
    }

    /// @param levels The chart's deepest level of detail, 0 for a chart without levels.
    /// @param gantt  The chart, its levels named by what their bars are where it says; null to name them by place.
    /// @return The help tooltip's lines, the detail drop-down's levels as it names them ([AiGanttChart#levelName]).
    static List<Line> helpLines(final int levels, final MermaidGantt gantt) {
        final List<Line> lines = new ArrayList<>();
        lines.add(new Line("Zoom", "Drag across the times: the times at the band's edges show as you drag. "
                                   + "Double-click, or Reset zoom, to see the whole period again."));
        lines.add(new Line("Lanes", "Click a lane's name (or press Enter on it) to show only that lane; click it "
                                    + "again, or Reset zoom, to see every lane."));
        lines.add(new Line("Time", "Point at the chart away from a bar to see the time under the pointer."));
        if (levels > 0) {
            lines.add(new Line("Spans", "Point at a bar or a marker to see what it holds, with its parent and "
                                        + "children outlined; click it to keep that and its tooltip, with links to "
                                        + "its events (click it again, or press Escape, to let go)."));
            lines.add(new Line("Events", "Click a bar's end to open its event, where it has one; a marker's is a "
                                         + "link in its tooltip once clicked."));
            lines.add(new Line("Detail", detailHelp(levels, gantt) + ": the spans at that level. A marker is one "
                                         + "event in Stroom, as is each row of a bar's events."));
            lines.add(new Line("Colours", "By relation colours each span as the theme it is part of; By kind "
                                          + "colours it by what kind of span it is; By action (where the chart "
                                          + "says) colours it by what was done: a marker's event's action, a "
                                          + "span's commonest."));
            lines.add(new Line("Links", "Show links joins each span to the one it is part of."));
            lines.add(new Line("Legend", "Click a name to pick its spans out."));
        } else {
            lines.add(new Line("Bars", "Point at a bar to see what it holds; click it, or a name in the legend, "
                                       + "to pick its bars out."));
            lines.add(new Line("Events", "Click a bar's end, or a marker, to open its event, where it has one."));
        }
        // Decided by the user 2026-11-29: the timeline moved by its own length, by asking.
        lines.add(new Line("Period", "Ask in the chat for the next or previous period to see as long a time after "
                                     + "or before this one."));
        return lines;
    }

    /// @param text   A legend item's, or a lane label's, whole text.
    /// @param colour The class of its colour, or null for none (a lane's).
    /// @return Its tooltip: its text alone.
    static SafeHtml legend(final String text, final String colour) {
        return html(text, colour, List.of(), List.of(), null, List.of(), true);
    }

    /// @param title A lane's whole title ([AiGanttChart#laneTitle]).
    /// @param alone True if it is shown alone.
    /// @return Its label's tooltip: its title, and what a click on it does ([#laneHint]).
    static SafeHtml lane(final String title, final boolean alone) {
        return html(title, null, List.of(), List.of(), laneHint(alone), List.of(), true);
    }

    /// @param alone True if a lane is shown alone.
    /// @return What a click on its label does: "Click to show only this lane", or to show every lane again.
    static String laneHint(final boolean alone) {
        return alone
                ? "Click to show every lane again"
                : "Click to show only this lane";
    }

    /// @param task  A task drawn.
    /// @param gantt The whole chart it is in (every level).
    /// @return Its tooltip's lines below its name, at most [#MAX_LINES].
    static List<Line> lines(final Task task, final MermaidGantt gantt) {
        return lines(task, gantt, false, NO_OFFSETS);
    }

    /// @param task   A task drawn.
    /// @param gantt  The whole chart it is in (every level).
    /// @param pinned True for its pinned tooltip.
    /// @return Its tooltip's lines, as [#lines(Task, MermaidGantt, boolean, Offsets)] gives them, offsets known
    /// nowhere.
    static List<Line> lines(final Task task, final MermaidGantt gantt, final boolean pinned) {
        return lines(task, gantt, pinned, NO_OFFSETS);
    }

    /// @param task    A task drawn.
    /// @param gantt   The whole chart it is in (every level), and its zone ([AiGanttChart#zoneOf]).
    /// @param pinned  True for its pinned tooltip: the lines of its events that are links below left out (an event
    ///                said once, as its link), and its count of events too where that is a link
    ///                ([#eventsLink]).
    /// @param offsets The browser's knowledge of zones, for each time's offset ([#zoned]).
    /// @return Its tooltip's lines below its name, at most [#MAX_LINES]: when it was from and to (a marker's
    /// time), each in full with its zone, how long (with how much was active, where known), its events, and how
    /// many events it is made of. Not the block's `%% about` text, why it was named so (dropped by the user
    /// 2026-11-30); what it contains is a list
    /// of its own ([#contained]).
    static List<Line> lines(final Task task,
                            final MermaidGantt gantt,
                            final boolean pinned,
                            final Offsets offsets) {
        final String zone = gantt == null
                ? null
                : AiGanttChart.zoneOf(gantt.getTitle());
        final List<Line> lines = new ArrayList<>();
        if (task.isMarker()) {
            lines.add(new Line("At", zoned(task.start(), zone, offsets, task.startOffset())));
        }
        final About about = task.about();
        final List<Task> children = AiGanttHierarchy.childrenOf(task, gantt);
        if (!task.isMarker()) {
            lines.add(new Line("From", zoned(task.start(), zone, offsets, task.startOffset())));
            lines.add(new Line("To", zoned(task.end(), zone, offsets, task.endOffset())));
            lines.add(new Line("Duration", lasted(task, !children.isEmpty())));
        }
        if (children.isEmpty()) {
            if (!pinned || AiGanttChart.eventLink(task, true) == null) {
                addEvent(lines, task.isMarker()
                        ? "Event"
                        : "Starts at", task.startEvent(), about == null
                        ? null
                        : about.startDetail());
            }
            if (!task.isMarker() && (!pinned || AiGanttChart.eventLink(task, false) == null)) {
                addEvent(lines, "Ends at", task.endEvent(), about == null
                        ? null
                        : about.endDetail());
            }
        }
        if (about != null && (!pinned || eventsLink(task, gantt) == null)) {
            if (about.during() >= 0) {
                lines.add(new Line(DURING, eventsDuring(about.during())));
            } else if (about.events() >= 0) {
                lines.add(new Line(MADE_OF, eventCount(about.events())));
            }
        }
        return lines.size() > MAX_LINES
                ? lines.subList(0, MAX_LINES)
                : lines;
    }

    /// @param task  A bar.
    /// @param start True for its start, false for its end.
    /// @return Its end's tooltip's lines below its name.
    static List<Line> edgeLines(final Task task, final boolean start) {
        return edgeLines(task, start, null, NO_OFFSETS);
    }

    /// @param task      A bar.
    /// @param start     True for its start, false for its end.
    /// @param chartZone The zone the chart's times are in, or null where it says none.
    /// @param offsets   The browser's knowledge of zones.
    /// @return Its end's tooltip's lines below its name, its time in full with its zone ([#zoned]).
    static List<Line> edgeLines(final Task task, final boolean start, final String chartZone, final Offsets offsets) {
        final List<Line> lines = new ArrayList<>();
        lines.add(new Line("At", zoned(start
                ? task.start()
                : task.end(), chartZone, offsets, task.offsetOf(start))));
        final String detail = task.about() == null
                ? null
                : start
                        ? task.about().startDetail()
                        : task.about().endDetail();
        if (detail != null) {
            lines.add(new Line("Of", detail));
        }
        lines.add(new Line(start
                ? "Starts"
                : "Ends", task.name()));
        return lines;
    }

    /// @param task        A bar.
    /// @param hasChildren True if it holds finer spans.
    /// @return How long it lasted: from its start to its end, and, for one holding finer spans whose active time is
    /// known, how much of that was active, e.g. "7 h 9 min (active 42 min)" (asked for by the user, 2026-11-28: an
    /// activity's first-to-last read as time spent); "no end, still open: at least ..." for one still open.
    static String lasted(final Task task, final boolean hasChildren) {
        // By UTC across a change of clocks, where its offsets say (Task.length).
        final String length = AiGanttChart.duration(task.length());
        if (task.tags().contains("active")) {
            return "no end, still open: at least " + length;
        }
        final long active = task.about() == null
                ? -1
                : task.about().activeSeconds();
        return hasChildren && active >= 0
                ? length + " (active " + AiGanttChart.duration(active * 1_000L) + ")"
                : length;
    }

    /// @param task   A task drawn.
    /// @param gantt  The whole chart it is in (every level).
    /// @param pinned True for its pinned tooltip, where each child's count of events is a link listing them
    ///               ([#eventsLink]).
    /// @return What its tooltip's "Contains" lists, one child a line (asked for by the user 2026-11-30, in place of
    /// their names on one line): the first [#MAX_CHILDREN_NAMED] children, each with its count of events, then how
    /// many more there are; empty for a task with no children.
    static List<Contained> contained(final Task task, final MermaidGantt gantt, final boolean pinned) {
        final List<Task> children = AiGanttHierarchy.childrenOf(task, gantt);
        final List<Contained> contained = new ArrayList<>();
        for (int i = 0; i < Math.min(MAX_CHILDREN_NAMED, children.size()); i++) {
            final Task child = children.get(i);
            final int count = eventsOf(child);
            final EventLink link = pinned
                    ? eventsLink(child, gantt)
                    : null;
            // The name without the count it ends in, as a chart draws it, where the count follows it (seen
            // 2026-12-01: said twice).
            contained.add(new Contained(count < 0
                    ? child.name()
                    : MermaidGantt.withoutCount(child.name()), count < 0
                    ? null
                    : "(" + eventCount(count) + ")", link == null
                    ? null
                    : link.href()));
        }
        if (children.size() > MAX_CHILDREN_NAMED) {
            contained.add(new Contained("and " + (children.size() - MAX_CHILDREN_NAMED) + " more", null, null));
        }
        return contained;
    }

    /// @param contained A line of what a task contains.
    /// @return It as text, e.g. "one.example (2 events)".
    static String text(final Contained contained) {
        return contained.events() == null
                ? contained.name()
                : contained.name() + " " + contained.events();
    }

    // How many events a task is of: during a period, else made of; -1 where the chart doesn't say.
    private static int eventsOf(final Task task) {
        final About about = task.about();
        if (about == null) {
            return -1;
        }
        return about.during() >= 0
                ? about.during()
                : about.events();
    }

    /// @param wallClock A time of the chart, on its clock ([MermaidGantt#wallClock]).
    /// @param chartZone The zone its times are in, as its notes say it ([AiGanttChart#zoneOf]): `UTC`, `GMT +11:00`,
    ///                  `GMT +10:00 / +11:00` across a change of clocks, or an older chart's zone id; null for none.
    /// @param offsets   The browser's knowledge of zones.
    /// @return The time in full with its zone, as [#zoned(long, String, Offsets, String)] gives it, the chart
    /// carrying no offset of its own for it.
    static String zoned(final long wallClock, final String chartZone, final Offsets offsets) {
        return zoned(wallClock, chartZone, offsets, null);
    }

    /// @param wallClock A time of the chart, on its clock ([MermaidGantt#wallClock]).
    /// @param chartZone The zone its times are in, as its notes say it ([AiGanttChart#zoneOf]): `UTC`, `GMT +11:00`,
    ///                  `GMT +10:00 / +11:00` across a change of clocks, or an older chart's zone id; null for none.
    /// @param offsets   The browser's knowledge of zones.
    /// @param own       The time's own offset as the chart carries it (its task's `%% offset`, e.g. `+11:00`), or
    ///                  null where it carries none.
    /// @return The time in full with its own offset, e.g. "Mon 12 Nov 2026 14:03:22 GMT+11:00" (asked for by the
    /// user 2026-11-30, From and To alike, so a change of clocks between them shows two offsets): the one the chart
    /// carries for it, whatever the viewer's zone (decided by the user 2026-11-30); else of the chart's zone where it
    /// names one offset (or UTC, said "UTC"); across a change of clocks in an older chart, the user's own zone's
    /// offset then where it is one of the chart's (as the chart was most likely drawn in it, as its table of events
    /// takes it), else the chart's offsets as they are; an older chart's zone id's offset then, else the id; UTC
    /// where the chart names no zone (as its table of events takes it, decided by the user 2026-11-30).
    static String zoned(final long wallClock, final String chartZone, final Offsets offsets, final String own) {
        final String time = AiGanttChart.format(wallClock, TIME_FORMAT);
        final String zone = zoneText(chartZone);
        if (UTC.equalsIgnoreCase(zone)) {
            return time + " " + UTC;
        } else if (MermaidGanttParser.isOffset(own)) {
            return time + " " + GMT + own;
        } else if (zone.isEmpty()) {
            return time + " " + UTC;
        }
        final String offset = offsetOf(wallClock, zone, offsets);
        if (offset != null) {
            return time + " " + GMT + offset;
        }
        // Not known: an older chart's zone id as it is, or the chart's offsets.
        return time + " " + (zone.startsWith(GMT + " ")
                ? GMT + String.join("/", namedOffsets(zone))
                : zone);
    }

    /// @param wallClock A time of the chart, on its clock.
    /// @param chartZone The zone its times are in, as [#zoned] takes it.
    /// @param offsets   The browser's knowledge of zones.
    /// @return The time in UTC, as [#utcCopy(long, String, Offsets, String)] gives it, the chart carrying no offset
    /// of its own for it.
    static String utcCopy(final long wallClock, final String chartZone, final Offsets offsets) {
        return utcCopy(wallClock, chartZone, offsets, null);
    }

    /// @param wallClock A time of the chart, on its clock.
    /// @param chartZone The zone its times are in, as [#zoned] takes it.
    /// @param offsets   The browser's knowledge of zones.
    /// @param own       The time's own offset as the chart carries it, or null where it carries none.
    /// @return The time in UTC in Stroom's own date-time format (as `DateUtil.createNormalDateTimeString` gives it,
    /// e.g. `2026-11-12T03:03:22.000Z`), for pasting into a dashboard's expression (asked for by the user
    /// 2026-11-30), by the offset [#zoned(long, String, Offsets, String)] says (UTC's where the chart names no
    /// zone); null where that doesn't say one.
    static String utcCopy(final long wallClock, final String chartZone, final Offsets offsets, final String own) {
        final String zone = zoneText(chartZone);
        final String offset;
        if (UTC.equalsIgnoreCase(zone)) {
            offset = "+00:00";
        } else if (MermaidGanttParser.isOffset(own)) {
            offset = own;
        } else if (zone.isEmpty()) {
            offset = "+00:00";
        } else {
            offset = offsetOf(wallClock, zone, offsets);
        }
        final int minutes = minutesOf(offset);
        if (offset == null || minutes == Integer.MIN_VALUE) {
            return null;
        }
        final int[] fields = MermaidGantt.fieldsOf(wallClock - minutes * 60_000L);
        return fields[0] + "-" + pad(fields[1], 2) + "-" + pad(fields[2], 2) + "T" + pad(fields[3], 2) + ":"
               + pad(fields[4], 2) + ":" + pad(fields[5], 2) + "." + pad(fields[6], 3) + "Z";
    }

    // A chart's zone as its notes say it, stripped; empty for none.
    private static String zoneText(final String chartZone) {
        return chartZone == null
                ? ""
                : chartZone.strip();
    }

    // A time's offset in a chart's zone (not UTC), e.g. "+11:00": its one offset; across a change of clocks, the
    // user's own zone's then where it is one of them; an older chart's zone id's; null where it isn't known.
    private static String offsetOf(final long wallClock, final String zone, final Offsets offsets) {
        if (!zone.startsWith(GMT + " ")) {
            return offsets.ofZone(zone, wallClock);
        }
        final List<String> named = namedOffsets(zone);
        if (named.size() == 1) {
            return named.get(0);
        }
        final String own = offsets.ofUser(wallClock);
        return own != null && named.contains(own)
                ? own
                : null;
    }

    // The offsets a chart's zone names after its GMT, e.g. ["+10:00", "+11:00"].
    private static List<String> namedOffsets(final String zone) {
        final List<String> named = new ArrayList<>();
        for (final String part : zone.substring(GMT.length() + 1).split("/")) {
            named.add(part.strip());
        }
        return named;
    }

    // An offset (`+HH:MM`) in minutes; Integer.MIN_VALUE for null or one that isn't.
    private static int minutesOf(final String offset) {
        if (offset == null || !offset.matches("[+-]\\d{2}:\\d{2}")) {
            return Integer.MIN_VALUE;
        }
        final int minutes = Integer.parseInt(offset.substring(1, 3)) * 60 + Integer.parseInt(offset.substring(4));
        return offset.charAt(0) == '-'
                ? -minutes
                : minutes;
    }

    private static String pad(final int value, final int digits) {
        final StringBuilder sb = new StringBuilder(String.valueOf(value));
        while (sb.length() < digits) {
            sb.insert(0, '0');
        }
        return sb.toString();
    }

    /// Where a tooltip of a bar or a marker goes, hovered or pinned by a click (asked for by the user 2026-11-29: it
    /// hid the bars around the one pointed at, and a pinned one hid the one clicked): never over the row of what is
    /// pointed at, but above or below it, clear of it by a gap (a marker's, or a bar's end's, wider: the tooltip
    /// sat against a marker's diamond), on the side with more of the chart (and the window) free, its left at what
    /// is pointed at held inside them.
    ///
    /// @param bar    What is pointed at, on the page.
    /// @param area   The chart, as much of it as is in the window, on the page.
    /// @param marker True for a marker or a bar's end, false for a bar.
    /// @return The band to show the tooltip by (what is pointed at, and the gap above and below it), and whether
    /// above it (else below).
    static Placement placement(final Box bar, final Box area, final boolean marker) {
        final double gap = marker
                ? MARKER_GAP
                : BAR_GAP;
        final double roomAbove = bar.top() - area.top();
        final double roomBelow = area.bottom() - bar.bottom();
        final double left = clamp(bar.left(), area.left(), area.right());
        final double right = clamp(bar.right(), left, area.right());
        return new Placement(new Box(bar.top() - gap, bar.bottom() + gap, left, right), roomAbove > roomBelow);
    }

    private static double clamp(final double value, final double min, final double max) {
        return Math.max(min, Math.min(max, value));
    }

    // An end's name: its event's, else "Start" or "End".
    private static String edgeName(final Task task, final boolean start) {
        final String event = start
                ? task.startEvent()
                : task.endEvent();
        return event != null
                ? event
                : start
                        ? "Start"
                        : "End";
    }

    // The name of a link to one of a task's events: its label where the chart has it, else its event's name.
    private static String linkName(final Task task, final boolean start) {
        final String detail = task.about() == null
                ? null
                : start
                        ? task.about().startDetail()
                        : task.about().endDetail();
        return detail != null
                ? detail
                : edgeName(task, start);
    }

    // A line of an event and what it was of, where either is known.
    private static void addEvent(final List<Line> lines,
                                 final String label,
                                 final String event,
                                 final String detail) {
        if (event != null && detail != null) {
            lines.add(new Line(label, event + SEPARATOR + detail));
        } else if (event != null || detail != null) {
            lines.add(new Line(label, event != null
                    ? event
                    : detail));
        }
    }

    // The tooltip: a swatch (where there is a colour) and the name in bold, then the lines as a table, labels
    // muted, values wrapped; then the hint, and the links to the events, where there are any. One with links can
    // take the focus (to Tab to them), and has a button copying its name. A hover one is see-through, the pointer
    // passing through it to the bars behind (chat 197, 2026-11-29).
    private static SafeHtml html(final String name,
                                 final String colour,
                                 final List<Line> lines,
                                 final List<Contained> contained,
                                 final String hint,
                                 final List<EventLink> links,
                                 final boolean hover) {
        return html(name, colour, lines, contained, hint, links, hover, Map.of());
    }

    // The tooltip, as above, the lines labelled in copies (a pinned one's times) each with a button copying its
    // text.
    private static SafeHtml html(final String name,
                                 final String colour,
                                 final List<Line> lines,
                                 final List<Contained> contained,
                                 final String hint,
                                 final List<EventLink> links,
                                 final boolean hover,
                                 final Map<String, String> copies) {
        final HtmlBuilder html = new HtmlBuilder();
        final boolean linked = !links.isEmpty() || isLinked(contained) || !copies.isEmpty();
        final Attribute className = Attribute.className("infoTable " + TOOLTIP_CLASS + (hover
                ? " " + HOVER_CLASS
                : ""));
        final Consumer<HtmlBuilder> body = content -> {
            content.div(title -> {
                if (colour != null) {
                    title.appendTrustedString("<svg class=\"ai-gantt-tooltip-swatch\" width=\"10\" height=\"10\" "
                                              + "viewBox=\"0 0 10 10\" aria-hidden=\"true\"><rect class=\""
                                              + SafeHtmlUtils.htmlEscape(colour)
                                              + "\" width=\"10\" height=\"10\" rx=\"2\"/></svg>");
                }
                title.bold(name);
                if (linked) {
                    // Its whole name copied (to paste into a question): Stroom's copy icon, a button for the keyboard,
                    // just after its last word (asked for by the user 2026-11-30).
                    title.appendTrustedString(copyButton(name, COPY_LABEL));
                }
            }, Attribute.className(linked
                    ? NAME_CLASS + " " + COPYABLE_CLASS
                    : NAME_CLASS));
            if (!lines.isEmpty() || !contained.isEmpty()) {
                final TableBuilder table = new TableBuilder();
                for (final Line line : lines) {
                    final String copy = copies.get(line.label());
                    final SafeHtml value = copy == null
                            ? SafeHtmlUtils.fromString(line.value())
                            : SafeHtmlUtils.fromTrustedString(SafeHtmlUtils.htmlEscape(line.value())
                                                              + copyButton(copy, COPY_UTC_LABEL));
                    final TableCell.Builder valueCell = TableCell.builder().value(value)
                            .addClass(TableCell.WRAP_CLASS);
                    if (copy != null) {
                        valueCell.addClass(COPYABLE_CLASS);
                    }
                    table.row(TableCell.builder().value(line.label()).addClass(LABEL_CLASS).build(),
                            valueCell.build());
                }
                if (!contained.isEmpty()) {
                    table.row(TableCell.builder().value(CONTAINS).addClass(LABEL_CLASS).build(),
                            TableCell.builder().value(containedHtml(contained)).addClass(TableCell.WRAP_CLASS)
                                    .build());
                }
                table.write(content);
            }
            if (hint != null) {
                content.div(hint, Attribute.className(HINT_CLASS));
            }
            if (!links.isEmpty()) {
                final TableBuilder table = new TableBuilder();
                for (final EventLink link : links) {
                    final HtmlBuilder anchor = new HtmlBuilder();
                    anchor.elem(link.name(), SafeHtmlUtils.fromSafeConstant("a"), new Attribute("href", link.href()),
                            Attribute.className(LINK_CLASS));
                    table.row(TableCell.builder().value(link.label()).addClass(LABEL_CLASS).build(),
                            TableCell.builder().value(anchor.toSafeHtml()).addClass(TableCell.WRAP_CLASS).build());
                }
                table.write(content);
            }
        };
        if (!linked) {
            html.div(body, className);
        } else {
            html.div(body, className, new Attribute("tabindex", "-1"));
        }
        return html.toSafeHtml();
    }


    // A button copying a text: Stroom's copy icon, kept on the line of the word before it (a word joiner).
    private static String copyButton(final String text, final String label) {
        return WORD_JOINER + "<button type=\"button\" class=\"" + COPY_CLASS + "\" " + COPY_TEXT_ATTRIBUTE + "=\""
               + SafeHtmlUtils.htmlEscape(text) + "\" title=\"" + label + "\" aria-label=\"" + label + "\"><div "
               + "class=\"svgIcon " + SvgImage.COPY.getClassName() + "\">" + SvgImage.COPY.getSvg()
               + "</div></button>";
    }

    // True if any child's count of events is a link.
    private static boolean isLinked(final List<Contained> contained) {
        for (final Contained child : contained) {
            if (child.href() != null) {
                return true;
            }
        }
        return false;
    }

    // What a task contains, one child a line, each count of events with a link listing them where it has one.
    private static SafeHtml containedHtml(final List<Contained> contained) {
        final HtmlBuilder html = new HtmlBuilder();
        for (final Contained child : contained) {
            html.div(line -> {
                line.append(child.name());
                if (child.events() != null) {
                    line.append(" ");
                    if (child.href() == null) {
                        line.append(child.events());
                    } else {
                        line.elem(child.events(), SafeHtmlUtils.fromSafeConstant("a"),
                                new Attribute("href", child.href()), Attribute.className(LINK_CLASS));
                    }
                }
            }, Attribute.className(CONTAINED_CLASS));
        }
        return html.toSafeHtml();
    }


    // --------------------------------------------------------------------------------


    /// What the browser knows of time zones, for the offset of a time of a chart (on its clock) in a zone.
    interface Offsets {

        /// @param zoneId    A zone's id, e.g. `Australia/Sydney`.
        /// @param wallClock A time on that zone's clock ([MermaidGantt#wallClock]).
        /// @return Its offset from UTC then, e.g. `+11:00`, `+00:00`; null where the zone isn't known.
        String ofZone(String zoneId, long wallClock);

        /// @param wallClock A time on the user's own clock (their Stroom time zone preference).
        /// @return Its offset from UTC then, e.g. `+11:00`; null where it isn't known.
        String ofUser(long wallClock);
    }


    // --------------------------------------------------------------------------------


    /// A line of what a task contains ([#contained]).
    ///
    /// @param name   A child's name, or how many more children there are (e.g. "and 3 more").
    /// @param events Its count of events, e.g. "(42 events)"; null where the chart doesn't say.
    /// @param href   The link listing its events ([#eventsLink]), in a pinned tooltip; null for none.
    record Contained(String name, String events, String href) {

    }


    // --------------------------------------------------------------------------------


    /// A line of a tooltip.
    ///
    /// @param label What it says, muted (e.g. "When").
    /// @param value Its value.
    record Line(String label, String value) {

    }


    // --------------------------------------------------------------------------------


    /// A box on the page.
    ///
    /// @param top    Its top.
    /// @param bottom Its bottom.
    /// @param left   Its left.
    /// @param right  Its right.
    record Box(double top, double bottom, double left, double right) {

    }


    // --------------------------------------------------------------------------------


    /// Where a hover tooltip goes.
    ///
    /// @param band  What to show it by: the row band of what is pointed at, its sides held to the chart.
    /// @param above True to show it above the band, false below.
    record Placement(Box band, boolean above) {

    }



    // The levels the detail drop-down offers, each said as what it holds, e.g. "Themes, Tasks (thematic groups and
    // runs) or Activities (the finest spans, each with a start and end)".
    private static String detailHelp(final int levels, final MermaidGantt gantt) {
        final List<String> parts = new ArrayList<>();
        for (int level = AiGanttChart.FIRST_LEVEL; level <= levels; level++) {
            final String name = AiGanttChart.levelName(level, levels, gantt);
            // Plain ifs: GWT's compiler can't inline a switch expression as an argument ("cannot be cloned").
            if ("Tasks".equals(name)) {
                parts.add("Tasks (thematic groups and runs)");
            } else if ("Activities".equals(name)) {
                parts.add("Activities (the finest spans, each with a start and end)");
            } else {
                parts.add(name);
            }
        }
        // get(0) and get(size - 1): GWT's List has no getFirst or getLast.
        if (parts.size() == 1) {
            return parts.get(0);
        }
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " or " + parts.get(parts.size() - 1);
    }

    // --------------------------------------------------------------------------------


    /// A link in a pinned tooltip, opening an event in Stroom.
    ///
    /// @param label What event it is, muted (e.g. "Start event").
    /// @param name  The event's name, its text.
    /// @param href  The chat's link opening it ([ChatLinks#openStreamLink]).
    record EventLink(String label, String name, String href) {

    }
}
