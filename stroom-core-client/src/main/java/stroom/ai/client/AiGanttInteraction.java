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

import stroom.ai.client.AiGanttChart.Scale;
import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGantt.Task;
import stroom.widget.util.client.ElementUtil;
import stroom.widget.util.client.MouseUtil;

import com.google.gwt.dom.client.Document;
import com.google.gwt.dom.client.Element;
import com.google.gwt.dom.client.EventTarget;
import com.google.gwt.dom.client.NativeEvent;
import com.google.gwt.dom.client.NodeList;
import com.google.gwt.event.dom.client.ChangeEvent;
import com.google.gwt.event.dom.client.ClickEvent;
import com.google.gwt.event.dom.client.DoubleClickEvent;
import com.google.gwt.event.dom.client.KeyCodes;
import com.google.gwt.event.dom.client.KeyDownEvent;
import com.google.gwt.event.dom.client.KeyUpEvent;
import com.google.gwt.event.dom.client.MouseDownEvent;
import com.google.gwt.event.dom.client.MouseMoveEvent;
import com.google.gwt.event.dom.client.MouseOutEvent;
import com.google.gwt.event.dom.client.MouseOverEvent;
import com.google.gwt.event.shared.HandlerRegistration;
import com.google.gwt.safehtml.shared.SafeHtml;
import com.google.gwt.user.client.Event;
import com.google.gwt.user.client.ui.Widget;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/// The browser's side of zooming the chat's charts ([AiMermaidCharts], [AiGanttChart]): a drag across a chart's plot or
/// axis zooms it to the span dragged (a band shown while dragging, the times at its edges; Escape cancels), a click on
/// a lane's label (or Enter on it) shows only that lane, its rows spread over the chart's height and the lane named in
/// its notes (a click on it again shows every lane), as a zoom of its lanes (asked for by the user 2026-11-29); a
/// double-click on the plot or its "Reset zoom" button shows the whole period and every lane again, and its "Maximise"
/// button is passed on to be shown in a dialog. Pointing at the plot (not at a bar) shows the time under the pointer by
/// a faint guide line; its "?" button shows how to use it, in the same tooltip (a click again, Escape or a press
/// elsewhere hides it). A click on a bar, a marker or a legend item (or Enter or Space on a legend item) picks its
/// series out: its bars highlighted, the others dimmed; a click on it again, or on the chart's background, clears it. A
/// click isn't a drag: a drag too short to zoom is a click. The maths are [AiGanttZoom]'s.
///
/// Pointing at a task, one of a bar's ends, or a legend item or lane label cut short shows Stroom's own tooltip of
/// it ([AiGanttTooltips]; a legend item focused by the keyboard shows its too). In a chart with levels, pointing at
/// a task with an id puts it in focus: its parent and children outlined and connected to it, the rest faded
/// ([AiGanttHierarchy]); a click on it, a bar or a marker alike, pins that (instead of picking its name out, which
/// its legend item still does) until it is clicked again, another is, or Escape is pressed, its tooltip kept open
/// beside it while it is, listing the events it starts and ends at (a marker's own) as links, and its count of
/// events as a link to a table of them (a press outside it and the chart, or on the chart's empty area, lets it go
/// too). A click on a bar's end, or on a marker that doesn't pin (in a chart without levels), whose event is in
/// Stroom (the block's `%% refs`) opens that event, by the chat's own link handling, rather than pinning or picking
/// out. Its "Show links" button shows every
/// child-to-parent connector of the level shown; its "Detail" drop-down draws it at another level, its "Colours"
/// drop-down in another colour scheme.
///
/// Pointing, pinning, picking out and showing the links never draw a chart again: they change the classes of the
/// SVG drawn (asked for by the user, 2026-11-28: each hover drew the chart again, so the element pointed at was
/// replaced, its tooltip anchored to an element no longer shown, and the links only showed on a click), so the
/// element pointed at stays and its tooltip with it. A chart is drawn again only when zoomed, at another level or
/// colour scheme, or at another width.
///
/// The charts are HTML inserted into the conversation (and drawn again as answers are), so nothing is bound to
/// them: the handlers are on the element that holds them (the conversation, or the dialog), delegated by the event's
/// target, and released with the registrations [#bind] returns. A drag listens to the page (a native preview
/// handler) only from its mouse down to its mouse up. A chart is drawn again from the text it keeps, so its state
/// is only its attributes and goes with it when it is replaced.
final class AiGanttInteraction {

    // How far up from an event's target a chart's element or SVG may be.
    private static final int MAX_DEPTH = 10;
    private static final String VISIBILITY = "visibility";
    // The label of the time under the pointer: its characters' width (at its font size, 10px), the room either
    // side of its text, and its height.
    private static final double LABEL_CHAR_WIDTH = 6;
    private static final double LABEL_PADDING = 5;
    private static final double LABEL_HEIGHT = 16;

    // The last chart read (its text and what it holds), as a chart is read on every pointing.
    private static String lastSource;
    private static MermaidGantt lastGantt;

    private final Consumer<Element> onMaximise;
    private final Tooltip tooltip;
    private final Consumer<String> onOpen;
    private final Consumer<EventsOf> onEvents;
    // The chart whose pinned task's tooltip is shown, or null.
    private Element pinnedTooltipChart;
    private final List<Element> pinned = new ArrayList<>();
    // The charts a series is picked out in.
    private final List<Element> picked = new ArrayList<>();
    private HandlerRegistration drag;
    // Unpins the charts pinned, and clears what is picked out, on Escape, while any chart has either; so an Escape
    // closes the Maximise dialog only when there is nothing to clear.
    private HandlerRegistration escape;
    // True from a drag's zoom until the click its mouse up gives, which isn't a pick.
    private boolean zoomed;
    // What the tooltip is shown for (a chart's key of it), or null while it is hidden.
    private String tooltipFor;
    // The chart a task is pointed at in, or null.
    private Element hovered;
    // The SVG the time under the pointer is shown in, or null.
    private Element pointerSvg;
    // The help button whose tooltip is shown, and the handler hiding it on Escape, while it is.
    private Element helpButton;
    private HandlerRegistration help;

    /// @param onMaximise Shows a chart (its element) in a larger dialog.
    /// @param tooltip    Shows the tooltip of what is pointed at, and of the task pinned.
    /// @param onOpen     Opens a link to an event ([AiGanttChart#eventLink]) as the chat opens a link in an answer.
    /// @param onEvents   Lists the events a pinned bar is made of, from its count's link in its tooltip
    ///                   ([AiGanttTooltips#eventsLink]).
    AiGanttInteraction(final Consumer<Element> onMaximise,
                       final Tooltip tooltip,
                       final Consumer<String> onOpen,
                       final Consumer<EventsOf> onEvents) {
        this.onMaximise = onMaximise;
        this.tooltip = tooltip;
        this.onOpen = onOpen;
        this.onEvents = onEvents;
    }

    /// Handles the charts in a container.
    ///
    /// @param container The element the charts are in, e.g. the conversation.
    /// @return The handlers' registrations, to be removed with the container's owner (e.g. by a presenter's
    /// `registerHandler`).
    List<HandlerRegistration> bind(final Widget container) {
        final List<HandlerRegistration> registrations = new ArrayList<>();
        registrations.add(container.addDomHandler(this::onMouseDown, MouseDownEvent.getType()));
        registrations.add(container.addDomHandler(this::onDoubleClick, DoubleClickEvent.getType()));
        registrations.add(container.addDomHandler(this::onClick, ClickEvent.getType()));
        registrations.add(container.addDomHandler(this::onKeyDown, KeyDownEvent.getType()));
        registrations.add(container.addDomHandler(this::onKeyUp, KeyUpEvent.getType()));
        registrations.add(container.addDomHandler(this::onMouseOver, MouseOverEvent.getType()));
        registrations.add(container.addDomHandler(this::onMouseOut, MouseOutEvent.getType()));
        registrations.add(container.addDomHandler(this::onMouseMove, MouseMoveEvent.getType()));
        registrations.add(container.addDomHandler(this::onChange, ChangeEvent.getType()));
        registrations.add(() -> {
            endDrag(null);
            hideTooltip();
            hidePinnedTooltip();
            endEscape();
        });
        return registrations;
    }

    /// Draws a chart again, in place.
    ///
    /// @param chart Its element (of [AiMermaidCharts#CHART_CLASS]).
    /// @param view  The span to show, or null for the whole period.
    /// @param width The width to draw it at.
    static void draw(final Element chart, final long[] view, final int width) {
        final MermaidGantt gantt = ganttOf(chart);
        final Element plot = ElementUtil.findChild(chart, AiMermaidCharts.PLOT_CLASS);
        if (gantt == null || plot == null) {
            return;
        }
        // A legend item focused is drawn again: the focus goes back to it.
        final Element active = activeElement();
        final String focusedSeries = active != null && plot.isOrHasChild(active)
                                     && active.hasAttribute(AiGanttChart.SERIES_ATTRIBUTE)
                ? active.getAttribute(AiGanttChart.SERIES_ATTRIBUTE)
                : null;
        // The same escaped SVG as the chart was first drawn with, of the text it was drawn from, at its level of
        // detail and colour scheme where it has levels, with the task in focus and the links where they are shown.
        plot.setInnerHTML(AiGanttChart.svg(gantt, new AiGanttChart.Settings(levelOf(chart), view, width,
                highlightOf(chart), linksOf(chart), focusOf(chart), schemeOf(chart), laneOf(chart))));
        if (focusedSeries != null) {
            final Element again = legendItem(chart, focusedSeries);
            if (again != null) {
                again.focus();
            }
        }
        if (view == null) {
            chart.removeAttribute(AiMermaidCharts.VIEW_ATTRIBUTE);
        } else {
            chart.setAttribute(AiMermaidCharts.VIEW_ATTRIBUTE, AiGanttZoom.toAttribute(view));
        }
        final Element reset = ElementUtil.findChild(chart, AiMermaidCharts.RESET_CLASS);
        if (reset != null) {
            if (!new AiGanttZoom.Zoom(view, laneOf(chart)).isZoomed()) {
                reset.setAttribute("hidden", "");
            } else {
                reset.removeAttribute("hidden");
            }
        }
    }

    /// @param root An element charts are drawn in, e.g. an answer's.
    /// @return Each chart drawn in it, in order: its block's text and the level of detail it is drawn at, for
    /// copying it at that level ([AiChartCopies]).
    static List<AiChartCopies.Drawn> drawnIn(final Element root) {
        final List<AiChartCopies.Drawn> drawn = new ArrayList<>();
        final NodeList<Element> found = charts(root, "[" + AiMermaidCharts.SOURCE_ATTRIBUTE + "]");
        for (int i = 0; i < found.getLength(); i++) {
            final Element chart = found.getItem(i);
            drawn.add(new AiChartCopies.Drawn(chart.getAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE), levelOf(chart)));
        }
        return drawn;
    }

    /// Draws each chart in an element again at the width it has room for ([AiGanttChart#fitWidth]), keeping the
    /// span it shows; one already drawn at that width, or with no room known, is left as it is.
    ///
    /// @param root The element the charts are in, e.g. the conversation or one message.
    static void fit(final Element root) {
        if (root == null) {
            return;
        }
        final NodeList<Element> charts = charts(root, "." + AiMermaidCharts.CHART_CLASS);
        for (int i = 0; i < charts.getLength(); i++) {
            final Element chart = charts.getItem(i);
            final int width = AiGanttChart.fitWidth(chart.getClientWidth());
            if (width > 0 && width != widthOf(chart)) {
                chart.setAttribute(AiMermaidCharts.WIDTH_ATTRIBUTE, String.valueOf(width));
                draw(chart, viewOf(chart), width);
            }
        }
    }

    /// @param chart A chart's element.
    /// @param gantt The chart it holds.
    /// @return It as drawn: at its level of detail where it has levels.
    static MermaidGantt drawnOf(final Element chart, final MermaidGantt gantt) {
        final int levels = gantt.maxLevel();
        return levels > 0
                ? gantt.atLevel(AiGanttChart.level(levelOf(chart), levels))
                : gantt;
    }

    /// @param chart A chart's element.
    /// @return The id of the task in focus in it: the one pinned, else the one pointed at; null for none, and for a
    /// chart without levels (which has no hierarchy to show).
    static String focusOf(final Element chart) {
        if (!chart.hasAttribute(AiMermaidCharts.LEVEL_ATTRIBUTE)) {
            return null;
        }
        final String pin = chart.getAttribute(AiMermaidCharts.PINNED_ATTRIBUTE);
        if (pin != null && !pin.isEmpty()) {
            return pin;
        }
        final String hover = chart.getAttribute(AiMermaidCharts.HOVER_ATTRIBUTE);
        return hover == null || hover.isEmpty()
                ? null
                : hover;
    }

    /// @param chart A chart's element.
    /// @return Its colour scheme: [AiGanttChart#BY_KIND] or [AiGanttChart#BY_ACTION] where chosen, else
    /// [AiGanttChart#BY_RELATION].
    static String schemeOf(final Element chart) {
        return AiGanttChart.scheme(chart.getAttribute(AiMermaidCharts.COLOUR_ATTRIBUTE));
    }

    /// @param chart A chart's element.
    /// @return The chart it holds, every level of it, or null if its text isn't one; the last read kept, as it is
    /// read on every pointing.
    static MermaidGantt ganttOf(final Element chart) {
        final String source = chart.getAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE);
        if (source == null) {
            return null;
        }
        if (!source.equals(lastSource)) {
            lastGantt = AiMermaidCharts.parse(source);
            lastSource = source;
        }
        return lastGantt;
    }

    /// @param chart A chart's element.
    /// @return True if every child-to-parent link is shown in it.
    static boolean linksOf(final Element chart) {
        return "true".equals(chart.getAttribute(AiMermaidCharts.LINKS_ATTRIBUTE));
    }

    /// @param chart A chart's element.
    /// @return The series picked out in it (a colour's class), or null for none.
    static String highlightOf(final Element chart) {
        final String highlight = chart.getAttribute(AiMermaidCharts.HIGHLIGHT_ATTRIBUTE);
        return highlight == null || highlight.isEmpty()
                ? null
                : highlight;
    }

    /// @param chart A chart's element.
    /// @return The name of the section it shows alone, or null for every lane.
    static String laneOf(final Element chart) {
        final String lane = chart.getAttribute(AiMermaidCharts.LANE_ATTRIBUTE);
        return lane == null || lane.isEmpty()
                ? null
                : lane;
    }

    /// @param chart A chart's element.
    /// @return What it is zoomed to: its span and the lane it shows alone.
    static AiGanttZoom.Zoom zoomOf(final Element chart) {
        return new AiGanttZoom.Zoom(viewOf(chart), laneOf(chart));
    }

    /// @param chart A chart's element.
    /// @return The span it shows, or null for the whole period.
    static long[] viewOf(final Element chart) {
        return AiGanttZoom.fromAttribute(chart.getAttribute(AiMermaidCharts.VIEW_ATTRIBUTE));
    }

    /// @param chart A chart's element.
    /// @return The width it is drawn at.
    static int widthOf(final Element chart) {
        final String width = chart.getAttribute(AiMermaidCharts.WIDTH_ATTRIBUTE);
        if (width == null || width.isEmpty()) {
            return AiGanttChart.WIDTH;
        }
        try {
            return Integer.parseInt(width);
        } catch (final NumberFormatException e) {
            return AiGanttChart.WIDTH;
        }
    }

    private void onMouseDown(final MouseDownEvent event) {
        // A press hides the tooltip (Stroom's hides itself on a press outside it): shown again once pointed at; but
        // a press on the help button, whose click shows or hides its own.
        final Element pressed = event.getNativeEvent().getEventTarget().cast();
        if (helpButton == null || pressed == null || !helpButton.isOrHasChild(pressed)) {
            hideTooltip();
        }
        if (!MouseUtil.isPrimary(event)) {
            return;
        }
        final Element target = event.getNativeEvent().getEventTarget().cast();
        final Element svg = findSvg(target);
        final Element chart = findChart(svg);
        if (chart == null) {
            return;
        }
        final double x = svgX(svg, event.getClientX());
        final double y = svgY(svg, event.getClientY());
        if (!isInPlot(svg, x, y)) {
            return;
        }
        // No text selected (or dragged) by a drag across the plot.
        event.preventDefault();
        startDrag(chart, svg, x);
    }

    private void onDoubleClick(final DoubleClickEvent event) {
        final Element target = event.getNativeEvent().getEventTarget().cast();
        final Element svg = findSvg(target);
        final Element chart = findChart(svg);
        if (chart != null && zoomOf(chart).isZoomed()
            && isInPlot(svg, svgX(svg, event.getClientX()), svgY(svg, event.getClientY()))) {
            event.preventDefault();
            zoom(chart, AiGanttZoom.Zoom.NONE);
        }
    }

    private void onClick(final ClickEvent event) {
        final boolean afterZoom = zoomed;
        zoomed = false;
        if (!MouseUtil.isPrimary(event)) {
            return;
        }
        final Element target = event.getNativeEvent().getEventTarget().cast();
        final Element button = ElementUtil.findParent(target, element ->
                element.getTagName().equalsIgnoreCase("button"), 4);
        if (button == null) {
            if (!afterZoom && !toggleLane(target) && !open(target) && !pin(target) && !closePinned(target)) {
                pick(target);
            }
            return;
        }
        final Element chart = ElementUtil.findParent(button, element ->
                element.hasAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE), 4);
        if (chart == null) {
            return;
        }
        if (button.hasClassName(AiMermaidCharts.RESET_CLASS)) {
            zoom(chart, AiGanttZoom.Zoom.NONE);
            // The button is hidden once the whole period is shown, so the focus goes to the chart's next button.
            final Element maximise = ElementUtil.findChild(chart, AiMermaidCharts.MAXIMISE_CLASS);
            if (maximise != null) {
                maximise.focus();
            }
        } else if (button.hasClassName(AiMermaidCharts.HELP_CLASS)) {
            toggleHelp(chart, button);
        } else if (button.hasClassName(AiMermaidCharts.MAXIMISE_CLASS)) {
            onMaximise.accept(chart);
        } else if (button.hasClassName(AiMermaidCharts.LINKS_CLASS)) {
            final boolean shown = !linksOf(chart);
            if (shown) {
                chart.setAttribute(AiMermaidCharts.LINKS_ATTRIBUTE, "true");
            } else {
                chart.removeAttribute(AiMermaidCharts.LINKS_ATTRIBUTE);
            }
            button.setAttribute("aria-pressed", String.valueOf(shown));
            final Element svg = svgOf(chart);
            if (svg != null) {
                toggleClass(svg, AiGanttChart.LINKS_SHOWN_CLASS, shown);
            }
        }
    }

    // A click on a chart's empty area (no bar, marker or legend item) lets its pinned task go, closing its tooltip
    // (asked for by the user 2026-11-29). True if it did.
    private boolean closePinned(final Element target) {
        final Element chart = findChart(findSvg(target));
        final boolean onSeries = ElementUtil.findParent(target, element ->
                element.hasAttribute(AiGanttChart.SERIES_ATTRIBUTE), 3) != null;
        if (chart == null || !closesPinned(taskElement(target) != null, onSeries,
                chart.hasAttribute(AiMermaidCharts.PINNED_ATTRIBUTE))) {
            return false;
        }
        hidePinnedTooltip();
        unpin(chart);
        return true;
    }

    /// @param onTask    True for a click on a bar or a marker.
    /// @param onSeries  True for a click on a legend item (or what picks a series out).
    /// @param hasPinned True if the chart has a task pinned.
    /// @return True if the click lets the pinned task go: one on the chart's empty area while one is pinned.
    static boolean closesPinned(final boolean onTask, final boolean onSeries, final boolean hasPinned) {
        return hasPinned && !onTask && !onSeries;
    }

    // Shows how to use a chart in the tooltip by its help button, or hides it if it is shown; Escape, a press
    // elsewhere or pointing at the chart hides it too.
    private void toggleHelp(final Element chart, final Element button) {
        final String key = "help/" + chart.getAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE).hashCode();
        if (key.equals(tooltipFor)) {
            hideTooltip();
            return;
        }
        hideTooltip();
        tooltipFor = key;
        helpButton = button;
        button.setAttribute("aria-expanded", "true");
        final MermaidGantt gantt = chart.hasAttribute(AiMermaidCharts.LEVEL_ATTRIBUTE)
                ? ganttOf(chart)
                : null;
        tooltip.show(AiGanttTooltips.help(gantt == null
                ? 0
                : gantt.maxLevel(), gantt), button);
        if (help == null) {
            help = Event.addNativePreviewHandler(preview -> {
                if (preview.getTypeInt() == Event.ONKEYDOWN
                    && preview.getNativeEvent().getKeyCode() == KeyCodes.KEY_ESCAPE
                    && tooltipFor != null && tooltipFor.startsWith("help/")) {
                    hideTooltip();
                    preview.cancel();
                }
            });
        }
    }

    // A drop-down of a chart's changed: the chart drawn again at the level of detail, or in the colour scheme,
    // chosen.
    private void onChange(final ChangeEvent event) {
        final Element target = event.getNativeEvent().getEventTarget().cast();
        if (target == null || !"select".equalsIgnoreCase(target.getTagName())) {
            return;
        }
        final Element chart = ElementUtil.findParent(target, element ->
                element.hasAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE), 5);
        if (chart == null) {
            return;
        }
        final String value = selectValue(target);
        if (target.hasClassName(AiMermaidCharts.DETAIL_CLASS)) {
            final MermaidGantt gantt = ganttOf(chart);
            if (gantt == null || gantt.maxLevel() == 0) {
                return;
            }
            int level;
            try {
                level = Integer.parseInt(value);
            } catch (final NumberFormatException e) {
                level = AiGanttChart.FIRST_LEVEL;
            }
            chart.setAttribute(AiMermaidCharts.LEVEL_ATTRIBUTE, String.valueOf(AiGanttChart.level(level,
                    gantt.maxLevel())));
        } else if (target.hasClassName(AiMermaidCharts.COLOUR_CLASS)) {
            final String scheme = AiGanttChart.scheme(value);
            if (!AiGanttChart.BY_RELATION.equals(scheme)) {
                chart.setAttribute(AiMermaidCharts.COLOUR_ATTRIBUTE, scheme);
            } else {
                chart.removeAttribute(AiMermaidCharts.COLOUR_ATTRIBUTE);
            }
            // What is picked out is of the other scheme's colours.
            chart.removeAttribute(AiMermaidCharts.HIGHLIGHT_ATTRIBUTE);
            picked.remove(chart);
            updateEscape();
        } else {
            return;
        }
        hideTooltip();
        redraw(chart, viewOf(chart));
    }

    // Shows only the lane of a lane's label clicked (or pressed Enter on), or every lane again where it is shown
    // alone, the focus kept on its label. True if it did.
    private boolean toggleLane(final Element target) {
        final Element label = laneLabel(target);
        final Element chart = label == null
                ? null
                : findChart(findSvg(label));
        if (chart == null) {
            return false;
        }
        final String name = label.getAttribute(AiGanttChart.LANE_NAME_ATTRIBUTE);
        hideTooltip();
        zoom(chart, zoomOf(chart).toggledLane(name));
        final Element again = laneLabelOf(chart, name);
        if (again != null) {
            again.focus();
        }
        return true;
    }

    // Draws a chart again zoomed: to its span, and to its lane shown alone (or every lane).
    private void zoom(final Element chart, final AiGanttZoom.Zoom zoom) {
        if (zoom.lane() == null) {
            chart.removeAttribute(AiMermaidCharts.LANE_ATTRIBUTE);
        } else {
            chart.setAttribute(AiMermaidCharts.LANE_ATTRIBUTE, zoom.lane());
        }
        redraw(chart, zoom.view());
    }

    // The label of a lane an event's target is, or is in, or null.
    private static Element laneLabel(final Element target) {
        return target == null
                ? null
                : ElementUtil.findParent(target, element ->
                        element.hasAttribute(AiGanttChart.LANE_NAME_ATTRIBUTE), 2);
    }

    // The label of a chart's lane of a section, as drawn now, or null.
    private static Element laneLabelOf(final Element chart, final String name) {
        final NodeList<Element> labels = charts(chart, "[" + AiGanttChart.LANE_NAME_ATTRIBUTE + "]");
        for (int i = 0; i < labels.getLength(); i++) {
            if (name.equals(labels.getItem(i).getAttribute(AiGanttChart.LANE_NAME_ATTRIBUTE))) {
                return labels.getItem(i);
            }
        }
        return null;
    }

    // Draws a chart again in place, its pinned task's tooltip by it again where it is still drawn.
    private void redraw(final Element chart, final long[] view) {
        draw(chart, view, widthOf(chart));
        if (chart == pinnedTooltipChart) {
            showPinnedTooltip(chart);
        }
    }

    // Opens the event of a bar's end, or a marker, clicked, where it is in Stroom. True if it did.
    private boolean open(final Element target) {
        if (target == null || findChart(findSvg(target)) == null) {
            return false;
        }
        final Element openable = ElementUtil.findParent(target, element ->
                element.hasAttribute(AiGanttChart.EVENT_LINK_ATTRIBUTE), 1);
        if (openable == null) {
            return false;
        }
        hideTooltip();
        onOpen.accept(openable.getAttribute(AiGanttChart.EVENT_LINK_ATTRIBUTE));
        return true;
    }

    // Shows the tooltip of a chart's pinned task beside it, kept open until it is let go; hidden if it isn't drawn.
    private void showPinnedTooltip(final Element chart) {
        final String id = chart.getAttribute(AiMermaidCharts.PINNED_ATTRIBUTE);
        final MermaidGantt gantt = ganttOf(chart);
        final Element svg = svgOf(chart);
        final Element taskElement = id == null || id.isEmpty() || svg == null
                ? null
                : firstTaskElement(svg, id);
        final Task task = taskElement == null || gantt == null
                ? null
                : AiGanttChart.taskOf(drawnOf(chart, gantt), taskElement.getAttribute(AiGanttChart.TASK_ATTRIBUTE));
        if (task == null) {
            hidePinnedTooltip();
            return;
        }
        hideTooltip();
        pinnedTooltipChart = chart;
        final SafeHtml html = AiGanttTooltips.pinned(task, gantt, AiGanttChart.seriesClass(task, gantt,
                schemeOf(chart)), tooltip.offsets());
        // Closed by a press outside it and the chart: the task let go too. Its count of events lists them (as each
        // child's in its Contains does, the dialog named by that child), the tooltip closed and the task let go
        // first, so it isn't left open behind the dialog (asked for by the user 2026-11-29, in the chat and the
        // maximised chart alike); its other links open as the chat opens links.
        final String table = gantt.getTable();
        tooltip.showPinned(html, taskElement, chart, href -> {
            final ChatLinks.SpanEventsTarget events = ChatLinks.spanEventsTarget(href);
            if (events != null && table != null) {
                hidePinnedTooltip();
                unpin(chart);
                onEvents.accept(new EventsOf(table, events.id(), eventsName(events.id(), task, gantt),
                        events.events(), AiGanttChart.zoneOf(gantt.getTitle())));
            } else {
                onOpen.accept(href);
            }
        }, () -> onPinnedTooltipClosed(chart));
    }

    /// @param id     The id of the task whose events a pinned tooltip's link lists.
    /// @param pinned The task pinned.
    /// @param gantt  The whole chart.
    /// @return The name the list of its events is shown under: the task of that id's (the pinned task's, or one of
    /// its children's in its Contains), else the pinned task's.
    static String eventsName(final String id, final Task pinned, final MermaidGantt gantt) {
        final Task task = id == null || id.equals(pinned.id())
                ? pinned
                : AiGanttHierarchy.byId(id, gantt);
        return task == null
                ? pinned.name()
                : task.name();
    }

    private void onPinnedTooltipClosed(final Element chart) {
        pinnedTooltipChart = null;
        unpin(chart);
    }

    private void hidePinnedTooltip() {
        pinnedTooltipChart = null;
        tooltip.hidePinned();
    }

    // The first task drawn of an id in a chart's SVG, or null.
    private static Element firstTaskElement(final Element svg, final String id) {
        final NodeList<Element> tasks = charts(svg, "[" + AiGanttChart.TASK_ID_ATTRIBUTE + "]");
        for (int i = 0; i < tasks.getLength(); i++) {
            if (id.equals(tasks.getItem(i).getAttribute(AiGanttChart.TASK_ID_ATTRIBUTE))) {
                return tasks.getItem(i);
            }
        }
        return null;
    }

    // Lets a chart's pinned task go.
    private void unpin(final Element chart) {
        chart.removeAttribute(AiMermaidCharts.PINNED_ATTRIBUTE);
        pinned.remove(chart);
        if (Document.get().getBody().isOrHasChild(chart)) {
            applyFocus(chart);
        }
        updateEscape();
    }

    // Pins (or unpins) the task clicked in a chart with levels, where it has an id. True if it did.
    private boolean pin(final Element target) {
        final Element chart = findChart(findSvg(target));
        final Element task = taskElement(target);
        if (chart == null || task == null || !chart.hasAttribute(AiMermaidCharts.LEVEL_ATTRIBUTE)) {
            return false;
        }
        final String id = task.getAttribute(AiGanttChart.TASK_ID_ATTRIBUTE);
        if (id == null || id.isEmpty()) {
            return false;
        }
        final String pinnedNow = AiGanttChart.toggled(chart.getAttribute(AiMermaidCharts.PINNED_ATTRIBUTE), id);
        if (pinnedNow == null) {
            chart.removeAttribute(AiMermaidCharts.PINNED_ATTRIBUTE);
            pinned.remove(chart);
        } else {
            // One task pinned at a time, its tooltip with it: another chart's is let go.
            for (final Element other : new ArrayList<>(pinned)) {
                if (other != chart) {
                    unpin(other);
                }
            }
            chart.setAttribute(AiMermaidCharts.PINNED_ATTRIBUTE, pinnedNow);
            if (!pinned.contains(chart)) {
                pinned.add(chart);
            }
        }
        applyFocus(chart);
        if (pinnedNow == null) {
            hidePinnedTooltip();
        } else {
            showPinnedTooltip(chart);
        }
        updateEscape();
        return true;
    }

    // Listens for Escape while a chart has a task pinned or a series picked out, and not otherwise.
    private void updateEscape() {
        if (pinned.isEmpty() && picked.isEmpty()) {
            endEscape();
        } else if (escape == null) {
            escape = Event.addNativePreviewHandler(preview -> {
                if (preview.getTypeInt() == Event.ONKEYDOWN
                    && preview.getNativeEvent().getKeyCode() == KeyCodes.KEY_ESCAPE && clearOnEscape()) {
                    preview.cancel();
                }
            });
        }
    }

    // Unpins every chart pinned and clears what is picked out in each. True if any still shown had either.
    private boolean clearOnEscape() {
        final boolean unpinned = unpinAll();
        boolean cleared = false;
        for (final Element chart : picked) {
            chart.removeAttribute(AiMermaidCharts.HIGHLIGHT_ATTRIBUTE);
            if (Document.get().getBody().isOrHasChild(chart)) {
                applyHighlight(chart);
                cleared = true;
            }
        }
        picked.clear();
        updateEscape();
        return unpinned || cleared;
    }

    // Unpins every chart pinned. True if any still shown was.
    private boolean unpinAll() {
        boolean any = false;
        for (final Element chart : pinned) {
            chart.removeAttribute(AiMermaidCharts.PINNED_ATTRIBUTE);
            if (Document.get().getBody().isOrHasChild(chart)) {
                applyFocus(chart);
                any = true;
            }
        }
        pinned.clear();
        hidePinnedTooltip();
        updateEscape();
        return any;
    }

    private void endEscape() {
        if (escape != null) {
            escape.removeHandler();
            escape = null;
        }
    }

    // The pointer coming over the container from outside it. A widget's DOM handlers aren't given a mouse over (nor a
    // mouse out) whose other element is inside the widget, so moving from the conversation onto a bar gives none:
    // what is pointed at is followed by the mouse moves too.
    private void onMouseOver(final MouseOverEvent event) {
        if (drag == null) {
            point(event.getNativeEvent().getEventTarget().cast());
        }
    }

    // Shows the tooltip of what is pointed at (a task, one of a bar's ends, or a legend item cut short) and puts a
    // task in focus; hides it, and takes the focus off, over anything else. Nothing changes while the pointer stays
    // over the same thing.
    private void point(final Element target) {
        // A chart drawn again with its answer (a new element) leaves its pinned task's tooltip of nothing shown.
        if (pinnedTooltipChart != null && !Document.get().getBody().isOrHasChild(pinnedTooltipChart)) {
            pinned.remove(pinnedTooltipChart);
            hidePinnedTooltip();
        }
        final Element chart = findChart(findSvg(target));
        if (chart == null) {
            leave();
            return;
        }
        final Element task = taskElement(target);
        if (task != null) {
            final Element edge = ElementUtil.findParent(target, element ->
                    element.hasAttribute(AiGanttChart.EDGE_ATTRIBUTE), 1);
            showTaskTooltip(chart, task, edge);
            hover(chart, task.getAttribute(AiGanttChart.TASK_ID_ATTRIBUTE));
            return;
        }
        hover(chart, null);
        // A lane's label: its whole name and what a click on it does.
        final Element lane = laneLabel(target);
        if (lane != null) {
            showLaneTooltip(chart, lane);
            return;
        }
        // A legend item cut short.
        final Element legend = ElementUtil.findParent(target, element ->
                element.hasAttribute(AiGanttChart.FULL_TEXT_ATTRIBUTE), 3);
        if (legend != null) {
            showLegendTooltip(chart, legend);
        } else {
            hideHoverTooltip();
        }
    }

    // Leaving the container: the tooltip hidden and the focus off (leaving a chart for elsewhere in the container is
    // seen by the mouse moves).
    private void onMouseOut(final MouseOutEvent event) {
        final EventTarget to = event.getNativeEvent().getRelatedEventTarget();
        if (to == null || !Element.is(to) || findSvg(Element.as(to)) == null) {
            leave();
        }
    }

    // A legend item cut short and focused by the keyboard shows its tooltip; anything else focused hides it.
    private void onKeyUp(final KeyUpEvent event) {
        if (event.getNativeKeyCode() != KeyCodes.KEY_TAB) {
            return;
        }
        final Element target = event.getNativeEvent().getEventTarget().cast();
        final Element chart = findChart(findSvg(target));
        if (chart != null && target.hasAttribute(AiGanttChart.LANE_NAME_ATTRIBUTE)) {
            showLaneTooltip(chart, target);
        } else if (chart != null && target.hasAttribute(AiGanttChart.FULL_TEXT_ATTRIBUTE)) {
            showLegendTooltip(chart, target);
        } else {
            hideTooltip();
        }
    }

    private void leave() {
        hideHoverTooltip();
        hidePointer();
        if (hovered != null) {
            hover(hovered, null);
        }
    }

    // Puts a task in focus in a chart for the pointer (none for null or empty), changing the classes of what it
    // shows; a task pinned keeps the focus.
    private void hover(final Element chart, final String id) {
        final String focus = id == null || id.isEmpty()
                ? null
                : id;
        if (hovered != null && hovered != chart) {
            final Element before = hovered;
            hovered = null;
            hover(before, null);
        }
        hovered = focus == null
                ? null
                : chart;
        final String current = chart.getAttribute(AiMermaidCharts.HOVER_ATTRIBUTE);
        if (focus == null
                ? current == null || current.isEmpty()
                : focus.equals(current)) {
            return;
        }
        final String shownBefore = focusOf(chart);
        if (focus == null) {
            chart.removeAttribute(AiMermaidCharts.HOVER_ATTRIBUTE);
        } else {
            chart.setAttribute(AiMermaidCharts.HOVER_ATTRIBUTE, focus);
        }
        // Only a chart with levels shows its hierarchy.
        final String shownNow = focusOf(chart);
        if (chart.hasAttribute(AiMermaidCharts.LEVEL_ATTRIBUTE)
            && !(shownBefore == null ? shownNow == null : shownBefore.equals(shownNow))) {
            applyFocus(chart);
        }
    }

    /// Shows a chart's task in focus ([#focusOf]) on its SVG as drawn: each task's class its role
    /// ([AiGanttHierarchy#role]: in focus, its parent or a child, or faded), each connector of the task in focus
    /// shown. Nothing is drawn again.
    ///
    /// @param chart A chart's element.
    static void applyFocus(final Element chart) {
        final Element svg = svgOf(chart);
        final MermaidGantt gantt = ganttOf(chart);
        if (svg == null || gantt == null) {
            return;
        }
        final MermaidGantt drawn = drawnOf(chart, gantt);
        final String wanted = focusOf(chart);
        final String focus = AiGanttHierarchy.isDrawn(wanted, drawn)
                ? wanted
                : null;
        final NodeList<Element> tasks = charts(svg, "[" + AiGanttChart.TASK_ATTRIBUTE + "]");
        for (int i = 0; i < tasks.getLength(); i++) {
            final Element element = tasks.getItem(i);
            final Task task = AiGanttChart.taskOf(drawn, element.getAttribute(AiGanttChart.TASK_ATTRIBUTE));
            final String role = task == null
                    ? null
                    : AiGanttHierarchy.role(task, focus, drawn);
            element.setAttribute("class", AiGanttChart.TASK_CLASS + (role == null
                    ? ""
                    : " " + role));
        }
        final NodeList<Element> links = charts(svg, "." + AiGanttChart.LINK_CLASS);
        for (int i = 0; i < links.getLength(); i++) {
            final Element link = links.getItem(i);
            toggleClass(link, AiGanttChart.LINK_FOCUS_CLASS, AiGanttChart.isFocusLink(
                    link.getAttribute(AiGanttChart.LINK_CHILD_ATTRIBUTE),
                    link.getAttribute(AiGanttChart.LINK_PARENT_ATTRIBUTE), focus));
        }
    }

    /// Shows the series picked out in a chart ([#highlightOf]) on its SVG as drawn: what isn't of it dimmed, its
    /// legend item pressed. Nothing is drawn again.
    ///
    /// @param chart A chart's element.
    static void applyHighlight(final Element chart) {
        final Element svg = svgOf(chart);
        if (svg == null) {
            return;
        }
        final String highlight = highlightOf(chart);
        final NodeList<Element> items = charts(svg, "[" + AiGanttChart.SERIES_ATTRIBUTE + "]");
        for (int i = 0; i < items.getLength(); i++) {
            final Element item = items.getItem(i);
            final String series = item.getAttribute(AiGanttChart.SERIES_ATTRIBUTE);
            toggleClass(item, AiGanttChart.DIMMED_CLASS, AiGanttChart.isDimmed(series, highlight));
            if (item.hasAttribute("aria-pressed")) {
                item.setAttribute("aria-pressed", String.valueOf(series.equals(highlight)));
            }
        }
    }

    // A chart's SVG, or null.
    private static Element svgOf(final Element chart) {
        final Element plot = ElementUtil.findChild(chart, AiMermaidCharts.PLOT_CLASS);
        return plot == null
                ? null
                : plot.getFirstChildElement();
    }

    private void showTaskTooltip(final Element chart, final Element taskElement, final Element edge) {
        final String key = chart.getAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE).hashCode() + "/"
                           + levelOf(chart) + "/" + schemeOf(chart) + "/"
                           + taskElement.getAttribute(AiGanttChart.TASK_ATTRIBUTE) + "/"
                           + (edge == null
                ? ""
                : edge.getAttribute(AiGanttChart.EDGE_ATTRIBUTE));
        if (key.equals(tooltipFor)) {
            return;
        }
        final MermaidGantt gantt = ganttOf(chart);
        if (gantt == null) {
            return;
        }
        final MermaidGantt drawn = drawnOf(chart, gantt);
        final Task task = AiGanttChart.taskOf(drawn, taskElement.getAttribute(AiGanttChart.TASK_ATTRIBUTE));
        // While a task is pinned, its tooltip is the one shown beside it: a bar or a marker a click pins shows none
        // when pointed at (the bars' ends, and markers that don't pin, still do, saying a click opens their events).
        if (task == null || (chart == pinnedTooltipChart && edge == null
                             && (!task.isMarker() || AiGanttChart.pins(task, gantt)))) {
            hideTooltip();
            return;
        }
        final String colour = AiGanttChart.seriesClass(task, gantt, schemeOf(chart));
        final SafeHtml html = edge == null
                ? AiGanttTooltips.task(task, gantt, colour, tooltip.offsets())
                : AiGanttTooltips.edge(task, AiGanttChart.START.equals(edge.getAttribute(
                        AiGanttChart.EDGE_ATTRIBUTE)), colour, AiGanttChart.zoneOf(gantt.getTitle()),
                        tooltip.offsets());
        hideTooltip();
        tooltipFor = key;
        tooltip.show(html, edge == null
                ? taskElement
                : edge);
    }

    private void showLegendTooltip(final Element chart, final Element legend) {
        final String text = legend.getAttribute(AiGanttChart.FULL_TEXT_ATTRIBUTE);
        final String key = chart.getAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE).hashCode() + "/legend/" + text;
        if (key.equals(tooltipFor)) {
            return;
        }
        hideTooltip();
        tooltipFor = key;
        // A lane's label has no colour.
        final String series = legend.getAttribute(AiGanttChart.SERIES_ATTRIBUTE);
        tooltip.show(AiGanttTooltips.legend(text, series == null || series.isEmpty()
                ? null
                : series), legend);
    }

    // A lane label's tooltip: the lane's whole title (its label may be cut short) and what a click on it does.
    private void showLaneTooltip(final Element chart, final Element label) {
        final String name = label.getAttribute(AiGanttChart.LANE_NAME_ATTRIBUTE);
        final String key = chart.getAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE).hashCode() + "/lane/" + name
                           + "/" + laneOf(chart);
        if (key.equals(tooltipFor)) {
            return;
        }
        hideTooltip();
        tooltipFor = key;
        tooltip.show(AiGanttTooltips.lane(AiGanttChart.laneTitle(name), name.equals(laneOf(chart))), label);
    }

    // Hides the tooltip of what was pointed at; the help's stays until a click or Escape.
    private void hideHoverTooltip() {
        if (helpButton == null) {
            hideTooltip();
        }
    }

    private void hideTooltip() {
        if (tooltipFor != null) {
            tooltipFor = null;
            tooltip.hide();
        }
        if (helpButton != null) {
            helpButton.setAttribute("aria-expanded", "false");
            helpButton = null;
        }
        if (help != null) {
            help.removeHandler();
            help = null;
        }
    }

    // The group of the task an event's target is in, or null.
    private static Element taskElement(final Element target) {
        return target == null
                ? null
                : ElementUtil.findParent(target, element -> element.hasAttribute(AiGanttChart.TASK_ATTRIBUTE), 4);
    }

    /// @param chart A chart's element.
    /// @return The level of detail it is drawn at; the first where none is set.
    static int levelOf(final Element chart) {
        final String level = chart.getAttribute(AiMermaidCharts.LEVEL_ATTRIBUTE);
        try {
            return level == null || level.isEmpty()
                    ? AiGanttChart.FIRST_LEVEL
                    : Integer.parseInt(level);
        } catch (final NumberFormatException e) {
            return AiGanttChart.FIRST_LEVEL;
        }
    }

    private void onKeyDown(final KeyDownEvent event) {
        final int key = event.getNativeKeyCode();
        if (key != KeyCodes.KEY_ENTER && key != KeyCodes.KEY_SPACE) {
            return;
        }
        final Element target = event.getNativeEvent().getEventTarget().cast();
        // A lane's label shows only its lane, or every lane again.
        if (target != null && target.hasAttribute(AiGanttChart.LANE_NAME_ATTRIBUTE) && toggleLane(target)) {
            event.preventDefault();
            return;
        }
        // A legend item is known by its attributes: an SVG element's className isn't a string in the browser.
        if (target != null && target.hasAttribute(AiGanttChart.SERIES_ATTRIBUTE)
            && "button".equals(target.getAttribute("role")) && pick(target)) {
            // Not a scroll of the conversation (Space), nor a press of anything else.
            event.preventDefault();
        }
    }

    // Picks out the series of what was clicked (a bar, a marker or a legend item), or clears what is picked out for
    // a click on the chart's background. True if what is picked out changed.
    private boolean pick(final Element target) {
        final Element svg = findSvg(target);
        final Element chart = findChart(svg);
        if (chart == null) {
            return false;
        }
        final Element item = ElementUtil.findParent(target, element ->
                element.hasAttribute(AiGanttChart.SERIES_ATTRIBUTE), 3);
        final String series = item == null
                ? null
                : item.getAttribute(AiGanttChart.SERIES_ATTRIBUTE);
        final String current = highlightOf(chart);
        final String pickedNow = AiGanttChart.toggled(current, series);
        if (pickedNow == null && current == null) {
            return false;
        }
        if (pickedNow == null) {
            chart.removeAttribute(AiMermaidCharts.HIGHLIGHT_ATTRIBUTE);
            picked.remove(chart);
        } else {
            chart.setAttribute(AiMermaidCharts.HIGHLIGHT_ATTRIBUTE, pickedNow);
            if (!picked.contains(chart)) {
                picked.add(chart);
            }
        }
        updateEscape();
        // Not drawn again: the legend item keeps the keyboard's focus.
        applyHighlight(chart);
        return true;
    }

    // Follows what is pointed at ([#point]), and shows the time under the pointer over a chart's lanes, by a faint
    // guide line, but over a task (whose tooltip says its times) or while dragging; hides it anywhere else.
    private void onMouseMove(final MouseMoveEvent event) {
        if (drag != null) {
            return;
        }
        final Element target = event.getNativeEvent().getEventTarget().cast();
        point(target);
        final Element svg = findSvg(target);
        if (svg == null || taskElement(target) != null) {
            hidePointer();
            return;
        }
        final double x = svgX(svg, event.getClientX());
        final double y = svgY(svg, event.getClientY());
        final double top = number(svg, AiGanttChart.PLOT_TOP_ATTRIBUTE);
        final double bottom = number(svg, AiGanttChart.LANES_BOTTOM_ATTRIBUTE);
        if (x < number(svg, AiGanttChart.PLOT_LEFT_ATTRIBUTE) || x > number(svg, AiGanttChart.PLOT_RIGHT_ATTRIBUTE)
            || y < top || y > bottom) {
            hidePointer();
            return;
        }
        // Where lanes are days or weeks, the time drawn plus the lane's: the whole date and time.
        final boolean clockLanes = "true".equals(svg.getAttribute(AiGanttChart.DAY_LANES_ATTRIBUTE))
                                   || "true".equals(svg.getAttribute(AiGanttChart.WEEK_LANES_ATTRIBUTE));
        final String text = AiGanttZoom.pointerText(scaleOf(svg), x, clockLanes, clockLanes
                ? laneDay(svg, y)
                : 0);
        if (pointerSvg != null && pointerSvg != svg) {
            hidePointer();
        }
        pointerSvg = svg;
        final Element guide = ElementUtil.findChild(svg, AiGanttChart.GUIDE_CLASS);
        if (guide != null) {
            guide.setAttribute("x1", String.valueOf(x));
            guide.setAttribute("x2", String.valueOf(x));
            guide.setAttribute(VISIBILITY, "visible");
        }
        final Element pointer = ElementUtil.findChild(svg, AiGanttChart.POINTER_CLASS);
        if (pointer != null) {
            final double width = text.length() * LABEL_CHAR_WIDTH + 2 * LABEL_PADDING;
            final double left = AiGanttZoom.labelLeft(x, width, number(svg, AiGanttChart.PLOT_LEFT_ATTRIBUTE),
                    number(svg, AiGanttChart.PLOT_RIGHT_ATTRIBUTE));
            final double labelTop = Math.max(top, Math.min(bottom - LABEL_HEIGHT, y - LABEL_HEIGHT - 6));
            final Element back = ElementUtil.findChild(pointer, AiGanttChart.POINTER_BACK_CLASS);
            final Element label = ElementUtil.findChild(pointer, AiGanttChart.POINTER_TEXT_CLASS);
            if (back != null) {
                back.setAttribute("x", String.valueOf(left));
                back.setAttribute("y", String.valueOf(labelTop));
                back.setAttribute("width", String.valueOf(width));
            }
            if (label != null) {
                setText(label, text);
                label.setAttribute("x", String.valueOf(left + LABEL_PADDING));
                label.setAttribute("y", String.valueOf(labelTop + LABEL_HEIGHT - 4));
            }
            pointer.setAttribute(VISIBILITY, "visible");
        }
    }

    private void hidePointer() {
        if (pointerSvg == null) {
            return;
        }
        for (final String className : new String[]{AiGanttChart.GUIDE_CLASS, AiGanttChart.POINTER_CLASS}) {
            final Element element = ElementUtil.findChild(pointerSvg, className);
            if (element != null) {
                element.setAttribute(VISIBILITY, "hidden");
            }
        }
        pointerSvg = null;
    }

    // What the times of the lane at a height of a chart whose lanes are days or weeks are drawn less
    // (AiGanttChart.DAY_ATTRIBUTE), or 0 if none is there.
    private static long laneDay(final Element svg, final double y) {
        final NodeList<Element> lanes = charts(svg, "." + AiGanttChart.LANE_CLASS);
        for (int i = 0; i < lanes.getLength(); i++) {
            final Element lane = lanes.getItem(i);
            if (y >= number(lane, AiGanttChart.LANE_TOP_ATTRIBUTE) && y < number(lane,
                    AiGanttChart.LANE_BOTTOM_ATTRIBUTE)) {
                try {
                    return Long.parseLong(lane.getAttribute(AiGanttChart.DAY_ATTRIBUTE));
                } catch (final NumberFormatException e) {
                    return 0;
                }
            }
        }
        return 0;
    }

    private void startDrag(final Element chart, final Element svg, final double startX) {
        endDrag(null);
        hideTooltip();
        hidePointer();
        final Element band = ElementUtil.findChild(svg, AiGanttChart.BAND_CLASS);
        drag = Event.addNativePreviewHandler(preview -> {
            final NativeEvent nativeEvent = preview.getNativeEvent();
            switch (preview.getTypeInt()) {
                case Event.ONMOUSEMOVE -> {
                    showBand(svg, band, startX, svgX(svg, nativeEvent.getClientX()));
                    preview.cancel();
                }
                case Event.ONMOUSEUP -> {
                    endDrag(band);
                    final long[] range = AiGanttZoom.dragRange(scaleOf(svg), startX,
                            svgX(svg, nativeEvent.getClientX()));
                    // Not if the chart was drawn again (its answer re-rendered) during the drag.
                    if (range != null && Document.get().getBody().isOrHasChild(svg)) {
                        redraw(chart, range);
                        // The click this mouse up gives is the drag's, not a pick.
                        zoomed = true;
                    }
                }
                case Event.ONKEYDOWN -> {
                    if (nativeEvent.getKeyCode() == KeyCodes.KEY_ESCAPE) {
                        endDrag(band);
                        preview.cancel();
                    }
                }
                default -> {
                    // Nothing else is affected.
                }
            }
        });
    }

    private void endDrag(final Element band) {
        if (drag != null) {
            drag.removeHandler();
            drag = null;
        }
        if (band != null) {
            band.setAttribute(VISIBILITY, "hidden");
            final Element svg = band.getParentElement();
            for (final String className : new String[]{AiGanttChart.BAND_FROM_CLASS, AiGanttChart.BAND_TO_CLASS}) {
                final Element label = ElementUtil.findChild(svg, className);
                if (label != null) {
                    label.setAttribute(VISIBILITY, "hidden");
                }
            }
        }
    }

    private static void showBand(final Element svg, final Element band, final double startX, final double x) {
        if (band == null) {
            return;
        }
        final Scale scale = scaleOf(svg);
        final double left = Math.max(scale.left(), Math.min(startX, x));
        final double right = Math.min(scale.right(), Math.max(startX, x));
        band.setAttribute("x", String.valueOf(left));
        band.setAttribute("width", String.valueOf(Math.max(0, right - left)));
        final String visibility = right - left >= AiGanttZoom.MIN_DRAG_PIXELS
                ? "visible"
                : "hidden";
        band.setAttribute(VISIBILITY, visibility);
        // The times at its edges, updated as it is dragged: outside it where there is room in the plot, else
        // inside; never over the lane labels.
        final String[] texts = AiGanttZoom.bandTexts(scale, startX, x,
                "true".equals(svg.getAttribute(AiGanttChart.DAY_LANES_ATTRIBUTE)),
                "true".equals(svg.getAttribute(AiGanttChart.WEEK_LANES_ATTRIBUTE)));
        showExtent(ElementUtil.findChild(svg, AiGanttChart.BAND_FROM_CLASS), texts[0],
                AiGanttZoom.extent(left, texts[0].length() * LABEL_CHAR_WIDTH, true, scale.left(), scale.right()),
                visibility);
        showExtent(ElementUtil.findChild(svg, AiGanttChart.BAND_TO_CLASS), texts[1],
                AiGanttZoom.extent(right, texts[1].length() * LABEL_CHAR_WIDTH, false, scale.left(), scale.right()),
                visibility);
    }

    private static void showExtent(final Element label,
                                   final String text,
                                   final AiGanttZoom.Extent extent,
                                   final String visibility) {
        if (label == null) {
            return;
        }
        setText(label, text);
        label.setAttribute("x", String.valueOf(extent.x()));
        label.setAttribute("text-anchor", extent.end()
                ? "end"
                : "start");
        label.setAttribute(VISIBILITY, visibility);
    }

    private static Element findSvg(final Element target) {
        return target == null
                ? null
                : ElementUtil.findParent(target, element ->
                        element.hasAttribute(AiGanttChart.PLOT_LEFT_ATTRIBUTE), MAX_DEPTH);
    }

    private static Element findChart(final Element svg) {
        return svg == null
                ? null
                : ElementUtil.findParent(svg, element ->
                        element.hasAttribute(AiMermaidCharts.SOURCE_ATTRIBUTE), 3);
    }

    // True if a point (in the chart's pixels) is over the plot or its axis.
    private static boolean isInPlot(final Element svg, final double x, final double y) {
        return x >= number(svg, AiGanttChart.PLOT_LEFT_ATTRIBUTE)
               && x <= number(svg, AiGanttChart.PLOT_RIGHT_ATTRIBUTE)
               && y >= number(svg, AiGanttChart.PLOT_TOP_ATTRIBUTE)
               && y <= number(svg, AiGanttChart.PLOT_BOTTOM_ATTRIBUTE);
    }

    private static Scale scaleOf(final Element svg) {
        return new Scale(
                Long.parseLong(svg.getAttribute(AiGanttChart.FROM_ATTRIBUTE)),
                Long.parseLong(svg.getAttribute(AiGanttChart.TO_ATTRIBUTE)),
                number(svg, AiGanttChart.PLOT_LEFT_ATTRIBUTE),
                number(svg, AiGanttChart.PLOT_RIGHT_ATTRIBUTE));
    }

    private static double svgX(final Element svg, final int clientX) {
        return AiGanttZoom.toSvg(clientX, boxLeft(svg), boxWidth(svg), number(svg, AiGanttChart.WIDTH_ATTRIBUTE));
    }

    private static double svgY(final Element svg, final int clientY) {
        return AiGanttZoom.toSvg(clientY, boxTop(svg), boxHeight(svg), number(svg, AiGanttChart.HEIGHT_ATTRIBUTE));
    }

    private static double number(final Element element, final String attribute) {
        try {
            return Double.parseDouble(element.getAttribute(attribute));
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    // A chart's legend item of a series, or null.
    private static Element legendItem(final Element chart, final String series) {
        final NodeList<Element> items = charts(chart, "." + AiGanttChart.LEGEND_ITEM_CLASS);
        for (int i = 0; i < items.getLength(); i++) {
            if (series.equals(items.getItem(i).getAttribute(AiGanttChart.SERIES_ATTRIBUTE))) {
                return items.getItem(i);
            }
        }
        return null;
    }

    private static native void toggleClass(Element element, String className, boolean on) /*-{
        element.classList.toggle(className, on);
    }-*/;

    private static native String selectValue(Element select) /*-{
        return select.value;
    }-*/;

    private static native void setText(Element element, String text) /*-{
        element.textContent = text;
    }-*/;

    private static native Element activeElement() /*-{
        return $doc.activeElement;
    }-*/;

    private static native NodeList<Element> charts(Element root, String selector) /*-{
        return root.querySelectorAll(selector);
    }-*/;

    private static native double boxLeft(Element element) /*-{
        return element.getBoundingClientRect().left;
    }-*/;

    private static native double boxTop(Element element) /*-{
        return element.getBoundingClientRect().top;
    }-*/;

    private static native double boxWidth(Element element) /*-{
        return element.getBoundingClientRect().width;
    }-*/;

    private static native double boxHeight(Element element) /*-{
        return element.getBoundingClientRect().height;
    }-*/;


    // --------------------------------------------------------------------------------


    /// The events a pinned bar is made of, to list.
    ///
    /// @param table  The chart's table (its `%% table`).
    /// @param id     The bar's id.
    /// @param name   Its name.
    /// @param events How many events the chart says it is made of.
    /// @param zone   The zone the chart's times are in, as its title says it ([AiGanttChart#zoneOf]), or null.
    record EventsOf(String table, String id, String name, int events, String zone) {

    }


    // --------------------------------------------------------------------------------


    /// Shows the tooltip of what is pointed at in a chart.
    interface Tooltip {

        /// @return What the browser knows of time zones, for the offsets of a tooltip's times
        /// ([AiGanttTooltips#zoned]).
        AiGanttTooltips.Offsets offsets();

        /// Shows the tooltip by an element, in place of any shown.
        ///
        /// @param html   Its content.
        /// @param anchor What it is of.
        void show(SafeHtml html, Element anchor);

        /// Hides the tooltip, if it is shown.
        void hide();

        /// Shows the tooltip of a task pinned by a click beside it, apart from the one of what is pointed at, in
        /// place of any pinned one shown: it stays open as the pointer moves, and as the chart is pressed, until
        /// [#hidePinned]; a press outside it and the chart closes it. A click on a link in it is passed on, not
        /// followed. It takes the focus, so Tab reaches its links.
        ///
        /// @param html     Its content.
        /// @param anchor   What it is of.
        /// @param chart    The chart it is in, a press in which leaves it open.
        /// @param onLink   Opens a link clicked in it (its `href`).
        /// @param onClosed Called if it is closed by a press outside it and the chart (not by [#hidePinned]).
        void showPinned(SafeHtml html, Element anchor, Element chart, Consumer<String> onLink, Runnable onClosed);

        /// Hides the pinned task's tooltip, if it is shown.
        void hidePinned();
    }
}
