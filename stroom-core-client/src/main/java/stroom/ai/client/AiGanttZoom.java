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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/// The maths of zooming a chart drawn by [AiGanttChart]: where a drag across it falls in time, which tasks a span
/// shows and how much of each, the span written on the chart's element so it can be drawn again, and the times shown
/// under the pointer and at a dragged band's edges. Plain Java, so it can be tested; the browser's side (the mouse,
/// the buttons) is [AiGanttInteraction].
final class AiGanttZoom {

    /// The least a drag must cover, in the chart's pixels, to zoom: less is a click.
    static final double MIN_DRAG_PIXELS = 5;
    /// The shortest span a chart zooms to: the axis's least step.
    static final long MIN_SPAN = 1_000L;

    private static final long HOUR = 3_600_000L;
    private static final String DATE_FORMAT = "%a %d %b %Y";
    // The room between the pointer and its label.
    private static final double LABEL_GAP = 8;
    // The room between a dragged band's edge and the time written at it.
    private static final double EXTENT_GAP = 3;

    private AiGanttZoom() {
        // Static only.
    }

    /// @param clientX   Where the pointer is, across the page.
    /// @param boxLeft   Where the chart's SVG starts on the page.
    /// @param boxWidth  How wide it is shown on the page (scaled to fit the chat, so not always as drawn).
    /// @param svgWidth  How wide it is drawn (its `viewBox`).
    /// @return Where the pointer is in the chart's own pixels.
    static double toSvg(final double clientX, final double boxLeft, final double boxWidth, final double svgWidth) {
        if (boxWidth <= 0) {
            return clientX - boxLeft;
        }
        return (clientX - boxLeft) * svgWidth / boxWidth;
    }

    /// @param scale Where times are drawn.
    /// @param x     A position across the chart, in its pixels.
    /// @return The time drawn there, held to the scale's span when `x` is outside the plot.
    static long timeAt(final Scale scale, final double x) {
        final double clamped = Math.max(scale.left(), Math.min(scale.right(), x));
        final double fraction = (clamped - scale.left()) / (scale.right() - scale.left());
        return scale.from() + Math.round(fraction * (scale.to() - scale.from()));
    }

    /// @param scale  Where times are drawn now (the whole period, or a span already zoomed to).
    /// @param startX Where a drag started, in the chart's pixels.
    /// @param endX   Where it ended.
    /// @return The span the drag covered, earlier time first, held to the scale's span and at least [#MIN_SPAN]
    /// long; or null when it covered less than [#MIN_DRAG_PIXELS] of the plot (a click, not a zoom).
    static long[] dragRange(final Scale scale, final double startX, final double endX) {
        final double left = Math.max(scale.left(), Math.min(startX, endX));
        final double right = Math.min(scale.right(), Math.max(startX, endX));
        if (right - left < MIN_DRAG_PIXELS) {
            return null;
        }
        long from = timeAt(scale, left);
        long to = timeAt(scale, right);
        if (to - from < MIN_SPAN) {
            to = from + MIN_SPAN;
            if (to > scale.to() && scale.to() - MIN_SPAN >= scale.from()) {
                to = scale.to();
                from = to - MIN_SPAN;
            }
        }
        return new long[]{from, to};
    }

    /// @param scale    Where times are drawn (times of day where lanes are days).
    /// @param x        Where the pointer is across the plot, in the chart's pixels.
    /// @param dayLanes True where the lanes are days (or weeks).
    /// @param laneDay  What the times of the lane pointed at are drawn less, where lanes are days (its day's first
    ///                 time) or weeks ([AiGanttChart#DAY_ATTRIBUTE]).
    /// @return The time under the pointer, for its label: the day and the time (with seconds where the span drawn
    /// is two hours or less); where lanes are days, the lane's day and the time of day (the lane's end the next
    /// day's 00:00).
    static String pointerText(final Scale scale, final double x, final boolean dayLanes, final long laneDay) {
        final long time = timeAt(scale, x);
        return AiGanttChart.format(dayLanes
                ? laneDay + time
                : time, DATE_FORMAT) + " " + clock(scale, time);
    }

    /// @param scale    Where times are drawn now.
    /// @param startX   Where a drag started, in the chart's pixels.
    /// @param endX     Where the pointer is now.
    /// @param dayLanes True where the lanes are days.
    /// @return The times at the left and right edges of the band dragged, as they are shown at its edges: the day
    /// and the time; where lanes are days, the time of day.
    static String[] bandTexts(final Scale scale, final double startX, final double endX, final boolean dayLanes) {
        return bandTexts(scale, startX, endX, dayLanes, false);
    }

    /// @param scale     Where times are drawn now.
    /// @param startX    Where a drag started, in the chart's pixels.
    /// @param endX      Where the pointer is now.
    /// @param dayLanes  True where the lanes are days.
    /// @param weekLanes True where the lanes are weeks.
    /// @return As [#bandTexts(Scale, double, double, boolean)] gives them; where lanes are weeks, the weekday and
    /// the time (each lane is another week).
    static String[] bandTexts(final Scale scale,
                              final double startX,
                              final double endX,
                              final boolean dayLanes,
                              final boolean weekLanes) {
        final long from = timeAt(scale, Math.min(startX, endX));
        final long to = timeAt(scale, Math.max(startX, endX));
        return new String[]{edgeText(scale, from, dayLanes, weekLanes), edgeText(scale, to, dayLanes, weekLanes)};
    }

    /// @param x     Where the pointer is, in the chart's pixels.
    /// @param width How wide its label is.
    /// @param left  Where the plot starts.
    /// @param right Where it ends.
    /// @return Where the label's left is: just right of the pointer, or just left of it where it would run past
    /// the plot's right.
    static double labelLeft(final double x, final double width, final double left, final double right) {
        if (x + LABEL_GAP + width <= right) {
            return x + LABEL_GAP;
        }
        return Math.max(left, x - LABEL_GAP - width);
    }

    /// @param edge      The x of one of a dragged band's edges, in the chart's pixels.
    /// @param width     How wide the time written at it is.
    /// @param leftEdge  True for the band's left edge, false for its right.
    /// @param plotLeft  Where the plot starts.
    /// @param plotRight Where it ends.
    /// @return Where the time is written: outside the band where it fits inside the plot, else inside the band; so
    /// it is never written over the lane labels left of the plot, nor past its right.
    static Extent extent(final double edge,
                         final double width,
                         final boolean leftEdge,
                         final double plotLeft,
                         final double plotRight) {
        if (leftEdge) {
            return edge - EXTENT_GAP - width >= plotLeft
                    ? new Extent(edge - EXTENT_GAP, true)
                    : new Extent(edge + EXTENT_GAP, false);
        }
        return edge + EXTENT_GAP + width <= plotRight
                ? new Extent(edge + EXTENT_GAP, false)
                : new Extent(edge - EXTENT_GAP, true);
    }

    // A band's edge: the time of day where lanes are days, the weekday and time where they are weeks, else the day
    // and time.
    private static String edgeText(final Scale scale,
                                   final long time,
                                   final boolean dayLanes,
                                   final boolean weekLanes) {
        if (dayLanes) {
            return clock(scale, time);
        }
        return AiGanttChart.format(time, weekLanes
                ? "%a"
                : "%d %b") + " " + clock(scale, time);
    }

    // A time's clock: hours and minutes, and seconds where the span drawn is two hours or less; the day's end is the
    // next day's 00:00, never 24:00.
    private static String clock(final Scale scale, final long time) {
        final boolean seconds = scale.to() - scale.from() <= 2 * HOUR;
        return AiGanttChart.format(time, seconds
                ? "%H:%M:%S"
                : "%H:%M");
    }

    /// @param task A task.
    /// @param from The span's first time.
    /// @param to   Its last.
    /// @return True if the span shows any of it: a bar that runs into the span (not one that only touches its
    /// ends), or a marker in it, its ends included.
    static boolean isVisible(final Task task, final long from, final long to) {
        return task.isMarker()
                ? task.start() >= from && task.start() <= to
                : task.start() < to && task.drawnEnd() > from;
    }

    /// @param tasks A section's tasks.
    /// @param from  The span's first time.
    /// @param to    Its last.
    /// @return Those the span shows ([#isVisible]), in their order.
    static List<Task> visible(final List<Task> tasks, final long from, final long to) {
        final List<Task> visible = new ArrayList<>();
        for (final Task task : tasks) {
            if (isVisible(task, from, to)) {
                visible.add(task);
            }
        }
        return visible;
    }

    /// @param task A task the span shows.
    /// @param from The span's first time.
    /// @param to   Its last.
    /// @return The part of it that is drawn: its start and end held to the span.
    static long[] clip(final Task task, final long from, final long to) {
        return new long[]{Math.max(task.start(), from), Math.min(task.drawnEnd(), to)};
    }

    /// @param view A span, as [#dragRange] gives it, or null for the whole period.
    /// @return It as an attribute's value (`from,to`), or null for the whole period.
    static String toAttribute(final long[] view) {
        return view == null
                ? null
                : view[0] + "," + view[1];
    }

    /// @param value An attribute's value, as [#toAttribute] writes it, or null or empty.
    /// @return The span it holds, or null (the whole period) if it holds none that can be read.
    static long[] fromAttribute(final String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        final int comma = value.indexOf(',');
        if (comma <= 0) {
            return null;
        }
        try {
            final long from = Long.parseLong(value.substring(0, comma).trim());
            final long to = Long.parseLong(value.substring(comma + 1).trim());
            return to > from
                    ? new long[]{from, to}
                    : null;
        } catch (final NumberFormatException e) {
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// What a chart is zoomed to: a span of its time, and a lane shown alone (its label clicked, asked for by the
    /// user 2026-11-29, as a zoom of the lanes); its "Reset zoom" button is shown while either is, and resets both.
    ///
    /// A class, not a record: GWT's compiler fails on this record's implicit accessors ("body is null").
    static final class Zoom {

        /// Not zoomed: the whole period, every lane.
        static final Zoom NONE = new Zoom(null, null);

        private final long[] view;
        private final String lane;

        /// @param view The span shown ([#dragRange]), or null for the whole period.
        /// @param lane The name of the section shown alone, or null for every lane.
        Zoom(final long[] view, final String lane) {
            this.view = view;
            this.lane = lane;
        }

        /// @return The span shown, or null for the whole period.
        long[] view() {
            return view;
        }

        /// @return The name of the section shown alone, or null for every lane.
        String lane() {
            return lane;
        }

        @Override
        public boolean equals(final Object o) {
            return this == o || (o instanceof final Zoom other && Arrays.equals(view, other.view)
                                 && Objects.equals(lane, other.lane));
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(view) + Objects.hashCode(lane);
        }

        /// @return True if it shows less than the whole chart: a span, or one lane.
        boolean isZoomed() {
            return view != null || lane != null;
        }

        /// @param span A span to show, or null for the whole period.
        /// @return It zoomed to the span, its lane kept.
        Zoom withView(final long[] span) {
            return new Zoom(span, lane);
        }

        /// @param name The section of a lane's label clicked.
        /// @return It with only that lane shown, its span kept; every lane where it was shown alone already.
        Zoom toggledLane(final String name) {
            return new Zoom(view, name == null || name.equals(lane)
                    ? null
                    : name);
        }
    }


    // --------------------------------------------------------------------------------


    /// Where the time at a dragged band's edge is written ([#extent]).
    ///
    /// @param x   Its x.
    /// @param end True if it ends at `x` (written leftwards), false if it starts there.
    record Extent(double x, boolean end) {

    }
}
