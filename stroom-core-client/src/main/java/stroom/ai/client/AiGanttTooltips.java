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

/// The HTML of the tooltips of the chat's charts ([AiGanttChart]), shown in Stroom's own tooltip
/// ([AiGanttTooltip]): a task's name in bold with a swatch of its colour, then at most a few short lines, each a
/// muted label and a plain value, every text escaped. A task's lines are when it was and how long it lasted, then:
///
/// * for a task with children (an activity, a theme or a run): what it is or how it was made, its events, and
///   what it contains (its first few children's names);
/// * for any other: the events it starts and ends at and what they were of, then what it is and its events.
///
/// A bar's end has its own: its event, when, what it was of, and its bar. A legend item cut short shows its whole
/// name. The lines are worked out apart from the markup, so they can be tested.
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

    private AiGanttTooltips() {
        // Static only.
    }

    /// @param task   A task drawn.
    /// @param gantt  The whole chart it is in (every level), for its children.
    /// @param colour The class of its colour ([AiGanttChart#colourClass]).
    /// @return Its tooltip.
    static SafeHtml task(final Task task, final MermaidGantt gantt, final String colour) {
        return html(task.name(), colour, lines(task, gantt));
    }

    /// @param task   A bar.
    /// @param start  True for its start, false for its end.
    /// @param colour The class of its colour.
    /// @return The tooltip of its end: the event it is (or "Start" or "End"), when, what it was of, and the bar.
    static SafeHtml edge(final Task task, final boolean start, final String colour) {
        return html(edgeName(task, start), colour, edgeLines(task, start));
    }

    /// @param text   A legend item's whole text.
    /// @param colour The class of its colour.
    /// @return Its tooltip: its text alone.
    static SafeHtml legend(final String text, final String colour) {
        return html(text, colour, List.of());
    }

    /// @param task  A task drawn.
    /// @param gantt The whole chart it is in (every level).
    /// @return Its tooltip's lines below its name, at most [#MAX_LINES].
    static List<Line> lines(final Task task, final MermaidGantt gantt) {
        final List<Line> lines = new ArrayList<>();
        if (task.isMarker()) {
            lines.add(new Line("At", AiGanttChart.format(task.start(), TIME_FORMAT)));
        } else {
            lines.add(new Line("When", when(task.start(), task.end())));
            lines.add(new Line("Lasted", task.tags().contains("active")
                    ? "no end, still open: at least " + AiGanttChart.duration(task.end() - task.start())
                    : AiGanttChart.duration(task.end() - task.start())));
        }
        final About about = task.about();
        final List<Task> children = AiGanttHierarchy.childrenOf(task, gantt);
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

    // The tooltip: a swatch and the name in bold, then the lines as a table, labels muted, values wrapped.
    private static SafeHtml html(final String name, final String colour, final List<Line> lines) {
        final HtmlBuilder html = new HtmlBuilder();
        html.div(content -> {
            content.div(title -> {
                title.appendTrustedString("<svg class=\"ai-gantt-tooltip-swatch\" width=\"10\" height=\"10\" "
                                          + "viewBox=\"0 0 10 10\" aria-hidden=\"true\"><rect class=\""
                                          + SafeHtmlUtils.htmlEscape(colour)
                                          + "\" width=\"10\" height=\"10\" rx=\"2\"/></svg>");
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
        }, Attribute.className("infoTable " + TOOLTIP_CLASS));
        return html.toSafeHtml();
    }


    // --------------------------------------------------------------------------------


    /// A line of a tooltip.
    ///
    /// @param label What it says, muted (e.g. "When").
    /// @param value Its value.
    record Line(String label, String value) {

    }
}
