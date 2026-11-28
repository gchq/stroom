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
import stroom.widget.util.client.HtmlBuilder;
import stroom.widget.util.client.HtmlBuilder.Attribute;
import stroom.widget.util.client.TableBuilder;
import stroom.widget.util.client.TableCell;

import com.google.gwt.safehtml.shared.SafeHtml;
import com.google.gwt.safehtml.shared.SafeHtmlUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/// The HTML of the tooltips of the chat's charts ([AiGanttChart]), shown in Stroom's own tooltip
/// ([AiGanttTooltip]): a task's name in bold with a swatch of its colour, then at most a few short lines, each a
/// muted label and a plain value, every text escaped. A task's lines are when it was and how long it lasted (with
/// how much of that was active, for one holding finer spans whose active time is known), then:
///
/// * for a task with children (an activity, a theme or a run): what it is or how it was made, its events, and
///   what it contains (its first few children's names);
/// * for any other: the events it starts and ends at and what they were of, then what it is and its events.
///
/// A bar's end has its own: its event, when, what it was of, and its bar. An end, or a marker a click doesn't pin
/// ([AiGanttChart#pins]), whose event is in Stroom (the block's `%% refs`) adds that a click opens it. A bar or a
/// marker pinned by a click has its tooltip kept open by it ([#pinned]), listing the events it starts and ends at
/// (a marker's own) as links, which open them. A legend item or a lane's label cut short shows its whole name; the
/// chart's help button, how to use the chart. The lines are worked out
/// apart from the markup, so they can be tested.
final class AiGanttTooltips {

    /// The most lines a task's tooltip has, below its name.
    static final int MAX_LINES = 5;
    /// The most children named in a task's "Contains" line; the rest are counted.
    static final int MAX_CHILDREN_NAMED = 3;
    /// The class of the tooltip's content.
    static final String TOOLTIP_CLASS = "ai-gantt-tooltip";

    private static final String TIME_FORMAT = "%d %b %Y %H:%M:%S";
    private static final String CLOCK_FORMAT = "%H:%M:%S";
    private static final String DAY_FORMAT = "%Y-%m-%d";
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
        return html(task.name(), colour, lines(task, gantt), hint(task, null, gantt), List.of());
    }

    /// @param task   A task pinned by a click.
    /// @param gantt  The whole chart it is in (every level).
    /// @param colour The class of its colour.
    /// @return Its tooltip as it stays open while it is pinned: its lines, then the events it starts and ends at (a
    /// marker's own) as links opening them ([#eventLinks]), reached by Tab.
    static SafeHtml pinned(final Task task, final MermaidGantt gantt, final String colour) {
        return html(task.name(), colour, lines(task, gantt), null, eventLinks(task));
    }

    /// @param task   A bar.
    /// @param start  True for its start, false for its end.
    /// @param colour The class of its colour.
    /// @return The tooltip of its end: the event it is (or "Start" or "End"), when, what it was of, and the bar.
    static SafeHtml edge(final Task task, final boolean start, final String colour) {
        return html(edgeName(task, start), colour, edgeLines(task, start), hint(task, start, null), List.of());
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

    /// @param levels True for a chart with levels (its detail and colour drop-downs and Show links).
    /// @return The tooltip of a chart's help button: how to use it.
    static SafeHtml help(final boolean levels) {
        return html(AiMermaidCharts.HELP_LABEL, null, helpLines(levels), null, List.of());
    }

    /// @param levels True for a chart with levels.
    /// @return The help tooltip's lines: what each part of the chart does.
    static List<Line> helpLines(final boolean levels) {
        final List<Line> lines = new ArrayList<>();
        lines.add(new Line("Zoom", "Drag across the times: the times at the band's edges show as you drag. "
                                   + "Double-click, or Reset zoom, to see the whole period again."));
        lines.add(new Line("Time", "Point at the chart away from a bar to see the time under the pointer."));
        if (levels) {
            lines.add(new Line("Spans", "Point at a bar or a marker to see what it holds, with its parent and "
                                        + "children outlined; click it to keep that and its tooltip, with links to "
                                        + "its events (click it again, or press Escape, to let go)."));
            lines.add(new Line("Events", "Click a bar's end to open its event, where it has one; a marker's is a "
                                         + "link in its tooltip once clicked."));
            lines.add(new Line("Detail", "Activities, Themes or Full detail: the spans at that level."));
            lines.add(new Line("Colours", "By relation colours each span as the activity it is part of; By kind "
                                          + "colours it by what kind of span it is."));
            lines.add(new Line("Links", "Show links joins each span to the one it is part of."));
            lines.add(new Line("Legend", "Click a name to pick its spans out."));
        } else {
            lines.add(new Line("Bars", "Point at a bar to see what it holds; click it, or a name in the legend, "
                                       + "to pick its bars out."));
            lines.add(new Line("Events", "Click a bar's end, or a marker, to open its event, where it has one."));
        }
        return lines;
    }

    /// @param text   A legend item's, or a lane label's, whole text.
    /// @param colour The class of its colour, or null for none (a lane's).
    /// @return Its tooltip: its text alone.
    static SafeHtml legend(final String text, final String colour) {
        return html(text, colour, List.of(), null, List.of());
    }

    /// @param task  A task drawn.
    /// @param gantt The whole chart it is in (every level).
    /// @return Its tooltip's lines below its name, at most [#MAX_LINES].
    static List<Line> lines(final Task task, final MermaidGantt gantt) {
        final List<Line> lines = new ArrayList<>();
        if (task.isMarker()) {
            lines.add(new Line("At", AiGanttChart.format(task.start(), TIME_FORMAT)));
        }
        final About about = task.about();
        final List<Task> children = AiGanttHierarchy.childrenOf(task, gantt);
        if (!task.isMarker()) {
            lines.add(new Line("When", when(task.start(), task.end())));
            lines.add(new Line("Lasted", lasted(task, !children.isEmpty())));
        }
        if (children.isEmpty()) {
            addEvent(lines, task.isMarker()
                    ? "Event"
                    : "Starts at", task.startEvent(), about == null
                    ? null
                    : about.startDetail());
            if (!task.isMarker()) {
                addEvent(lines, "Ends at", task.endEvent(), about == null
                        ? null
                        : about.endDetail());
            }
        }
        if (about != null && about.text() != null) {
            lines.add(new Line("About", about.text()));
        }
        if (about != null && about.events() >= 0) {
            lines.add(new Line("Events", String.valueOf(about.events())));
        }
        if (!children.isEmpty()) {
            lines.add(new Line("Contains", contains(children)));
        }
        return lines.size() > MAX_LINES
                ? lines.subList(0, MAX_LINES)
                : lines;
    }

    /// @param task  A bar.
    /// @param start True for its start, false for its end.
    /// @return Its end's tooltip's lines below its name.
    static List<Line> edgeLines(final Task task, final boolean start) {
        final List<Line> lines = new ArrayList<>();
        lines.add(new Line("At", AiGanttChart.format(start
                ? task.start()
                : task.end(), TIME_FORMAT)));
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
    /// known, how much of that was active, e.g. "7 h 9 min, 42 min active" (asked for by the user, 2026-11-28: an
    /// activity's first-to-last read as time spent); "no end, still open: at least ..." for one still open.
    static String lasted(final Task task, final boolean hasChildren) {
        final String length = AiGanttChart.duration(task.end() - task.start());
        if (task.tags().contains("active")) {
            return "no end, still open: at least " + length;
        }
        final long active = task.about() == null
                ? -1
                : task.about().activeSeconds();
        return hasChildren && active >= 0
                ? length + ", " + AiGanttChart.duration(active * 1_000L) + " active"
                : length;
    }

    /// @param children A task's children.
    /// @return Their names, the first [#MAX_CHILDREN_NAMED] of them each once, and how many more there are.
    static String contains(final List<Task> children) {
        final List<String> names = new ArrayList<>();
        for (final Task child : children) {
            if (!names.contains(child.name())) {
                names.add(child.name());
            }
        }
        final String named = String.join(", ", names.subList(0, Math.min(MAX_CHILDREN_NAMED, names.size())));
        return names.size() > MAX_CHILDREN_NAMED
                ? named + " and " + (names.size() - MAX_CHILDREN_NAMED) + " more"
                : named;
    }

    /// @param start When something starts.
    /// @param end   When it ends.
    /// @return From and to, e.g. "23 Nov 2026 09:00:00 to 09:30:00", the end's date said only where it is another
    /// day.
    static String when(final long start, final long end) {
        final boolean sameDay = AiGanttChart.format(start, DAY_FORMAT).equals(AiGanttChart.format(end, DAY_FORMAT));
        return AiGanttChart.format(start, TIME_FORMAT) + " to " + AiGanttChart.format(end, sameDay
                ? CLOCK_FORMAT
                : TIME_FORMAT);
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
    // take the focus (to Tab to them).
    private static SafeHtml html(final String name,
                                 final String colour,
                                 final List<Line> lines,
                                 final String hint,
                                 final List<EventLink> links) {
        final HtmlBuilder html = new HtmlBuilder();
        final Attribute className = Attribute.className("infoTable " + TOOLTIP_CLASS);
        final Consumer<HtmlBuilder> body = content -> {
            content.div(title -> {
                if (colour != null) {
                    title.appendTrustedString("<svg class=\"ai-gantt-tooltip-swatch\" width=\"10\" height=\"10\" "
                                              + "viewBox=\"0 0 10 10\" aria-hidden=\"true\"><rect class=\""
                                              + SafeHtmlUtils.htmlEscape(colour)
                                              + "\" width=\"10\" height=\"10\" rx=\"2\"/></svg>");
                }
                title.bold(name);
            }, Attribute.className("ai-gantt-tooltip-name"));
            if (!lines.isEmpty()) {
                final TableBuilder table = new TableBuilder();
                for (final Line line : lines) {
                    table.row(TableCell.builder().value(line.label()).addClass(LABEL_CLASS).build(),
                            TableCell.builder().value(line.value()).addClass(TableCell.WRAP_CLASS).build());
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
        if (links.isEmpty()) {
            html.div(body, className);
        } else {
            html.div(body, className, new Attribute("tabindex", "-1"));
        }
        return html.toSafeHtml();
    }


    // --------------------------------------------------------------------------------


    /// A line of a tooltip.
    ///
    /// @param label What it says, muted (e.g. "When").
    /// @param value Its value.
    record Line(String label, String value) {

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
