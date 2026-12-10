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
import stroom.ai.shared.MermaidGanttParser;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// Zooming the chat's charts: a drag's span in time, the tasks a span shows and how much of each, nested zooms,
/// resetting, the ticks for a span, and a drag too short to zoom.
class TestAiGanttZoom {

    private static final long SECOND = 1_000L;
    private static final long MINUTE = 60 * SECOND;
    private static final long HOUR = 60 * MINUTE;
    private static final long DAY = MermaidGantt.MILLIS_PER_DAY;
    private static final long NINE = MermaidGantt.wallClock(2026, 11, 23, 9, 0, 0, 0);
    private static final String BLOCK = """
            gantt
                title Activity of alice (times in UTC)
                dateFormat YYYY-MM-DD HH:mm:ss
                axisFormat %H:%M
                section host-1
                Chrome :2026-11-23 09:00:00, 2026-11-23 10:00:00
                USB copy :milestone, 2026-11-23 10:30:00, 0d
                Word :2026-11-23 11:00:00, 2026-11-23 12:00:00
                section host-2
                Excel :2026-11-23 13:00:00, 2026-11-23 15:00:00
                Logon :milestone, 2026-11-23 17:00:00, 0d
            """;

    @Test
    void thePointerIsMappedToTheChartsPixelsAndTimes() {
        // A chart drawn 720 wide, shown 360 wide from x 100 on the page: scaled by a half.
        assertThat(AiGanttZoom.toSvg(280, 100, 360, 720)).isEqualTo(360.0);
        assertThat(AiGanttZoom.toSvg(150, 100, 0, 720)).isEqualTo(50.0);

        final Scale scale = new Scale(NINE, NINE + 10 * HOUR, 100, 1100);
        assertThat(AiGanttZoom.timeAt(scale, 100)).isEqualTo(NINE);
        assertThat(AiGanttZoom.timeAt(scale, 600)).isEqualTo(NINE + 5 * HOUR);
        // Held to the span outside the plot.
        assertThat(AiGanttZoom.timeAt(scale, 0)).isEqualTo(NINE);
        assertThat(AiGanttZoom.timeAt(scale, 5000)).isEqualTo(NINE + 10 * HOUR);
        // And the other way, as the chart draws it.
        assertThat(scale.position(AiGanttZoom.timeAt(scale, 350))).isEqualTo(350.0);
    }

    @Test
    void aDragGivesTheSpanItCoveredEarlierFirstAndHeldToThePlot() {
        final Scale scale = new Scale(NINE, NINE + 10 * HOUR, 100, 1100);

        assertThat(AiGanttZoom.dragRange(scale, 200, 400)).containsExactly(NINE + HOUR, NINE + 3 * HOUR);
        // Dragged right to left: the same span.
        assertThat(AiGanttZoom.dragRange(scale, 400, 200)).containsExactly(NINE + HOUR, NINE + 3 * HOUR);
        // Past the plot's ends (over the lane labels, or off the chart): held to the period.
        assertThat(AiGanttZoom.dragRange(scale, 20, 300)).containsExactly(NINE, NINE + 2 * HOUR);
        assertThat(AiGanttZoom.dragRange(scale, 900, 2000)).containsExactly(NINE + 8 * HOUR, NINE + 10 * HOUR);
    }

    @Test
    void aDragUnderTheMinimumIsAClickNotAZoom() {
        final Scale scale = new Scale(NINE, NINE + 10 * HOUR, 100, 1100);

        assertThat(AiGanttZoom.dragRange(scale, 300, 300)).isNull();
        assertThat(AiGanttZoom.dragRange(scale, 300, 304.9)).isNull();
        assertThat(AiGanttZoom.dragRange(scale, 304.9, 300)).isNull();
        // Wholly outside the plot, however long.
        assertThat(AiGanttZoom.dragRange(scale, 0, 90)).isNull();
        assertThat(AiGanttZoom.dragRange(scale, 300, 305)).isNotNull();
    }

    @Test
    void aSpanIsNeverShorterThanTheAxissLeastStep() {
        // A minute across a thousand pixels: five pixels is 300 ms, widened to a second.
        final Scale scale = new Scale(NINE, NINE + MINUTE, 0, 1000);

        assertThat(AiGanttZoom.dragRange(scale, 100, 105)).containsExactly(NINE + 6 * SECOND,
                NINE + 7 * SECOND);
        // At the period's end, widened back into it.
        assertThat(AiGanttZoom.dragRange(scale, 995, 1000)).containsExactly(NINE + MINUTE - SECOND, NINE + MINUTE);
    }

    @Test
    void zoomingAgainWithinAZoomedChartNarrowsFurther() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);
        final long[] whole = AiGanttChart.range(gantt);
        assertThat(whole).containsExactly(NINE, NINE + 8 * HOUR);
        final Scale wholeScale = new Scale(whole[0], whole[1], 0, 800);

        final long[] first = AiGanttZoom.dragRange(wholeScale, 100, 300);
        assertThat(first).containsExactly(NINE + HOUR, NINE + 3 * HOUR);
        // The same pixels on the zoomed chart are a quarter of the time.
        final Scale zoomed = new Scale(first[0], first[1], 0, 800);
        final long[] second = AiGanttZoom.dragRange(zoomed, 100, 300);
        assertThat(second).containsExactly(NINE + HOUR + 15 * MINUTE, NINE + HOUR + 45 * MINUTE);
        assertThat(second[0]).isGreaterThanOrEqualTo(first[0]);
        assertThat(second[1]).isLessThanOrEqualTo(first[1]);
    }

    @Test
    void aSpanShowsTheBarsRunningIntoItAndTheMarkersInIt() {
        final Task bar = task(NINE + HOUR, NINE + 2 * HOUR);
        final Task marker = new Task("m", null, List.of(Task.MILESTONE), NINE + 3 * HOUR, NINE + 3 * HOUR);

        // A bar overlapping either end, or holding the span, or inside it.
        assertThat(AiGanttZoom.isVisible(bar, NINE, NINE + HOUR + MINUTE)).isTrue();
        assertThat(AiGanttZoom.isVisible(bar, NINE + 2 * HOUR - MINUTE, NINE + 3 * HOUR)).isTrue();
        assertThat(AiGanttZoom.isVisible(bar, NINE + HOUR + MINUTE, NINE + HOUR + 2 * MINUTE)).isTrue();
        assertThat(AiGanttZoom.isVisible(bar, NINE, NINE + 3 * HOUR)).isTrue();
        // Wholly outside, or only touching an end.
        assertThat(AiGanttZoom.isVisible(bar, NINE + 2 * HOUR, NINE + 3 * HOUR)).isFalse();
        assertThat(AiGanttZoom.isVisible(bar, NINE, NINE + HOUR)).isFalse();
        assertThat(AiGanttZoom.isVisible(bar, NINE + 5 * HOUR, NINE + 6 * HOUR)).isFalse();
        // A marker in the span, its ends included; not one outside it.
        assertThat(AiGanttZoom.isVisible(marker, NINE + 2 * HOUR, NINE + 4 * HOUR)).isTrue();
        assertThat(AiGanttZoom.isVisible(marker, NINE + 3 * HOUR, NINE + 4 * HOUR)).isTrue();
        assertThat(AiGanttZoom.isVisible(marker, NINE + 2 * HOUR, NINE + 3 * HOUR)).isTrue();
        assertThat(AiGanttZoom.isVisible(marker, NINE, NINE + 2 * HOUR)).isFalse();
        assertThat(AiGanttZoom.visible(List.of(bar, marker), NINE + HOUR + 30 * MINUTE, NINE + 2 * HOUR + 30 * MINUTE))
                .containsExactly(bar);
    }

    @Test
    void aBarIsCutToTheSpan() {
        final Task bar = task(NINE + HOUR, NINE + 3 * HOUR);

        assertThat(AiGanttZoom.clip(bar, NINE + 2 * HOUR, NINE + 4 * HOUR)).containsExactly(NINE + 2 * HOUR,
                NINE + 3 * HOUR);
        assertThat(AiGanttZoom.clip(bar, NINE, NINE + 2 * HOUR)).containsExactly(NINE + HOUR, NINE + 2 * HOUR);
        assertThat(AiGanttZoom.clip(bar, NINE + 90 * MINUTE, NINE + 2 * HOUR)).containsExactly(NINE + 90 * MINUTE,
                NINE + 2 * HOUR);
        assertThat(AiGanttZoom.clip(bar, NINE, NINE + 5 * HOUR)).containsExactly(NINE + HOUR, NINE + 3 * HOUR);
    }

    @Test
    void aZoomedChartDrawsOnlyWhatTheSpanShowsCutToThePlot() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);
        // 09:30 to 11:30: half of Chrome, the USB copy, half of Word; nothing on host-2.
        final long[] view = {NINE + 30 * MINUTE, NINE + 2 * HOUR + 30 * MINUTE};

        final String svg = AiGanttChart.svg(gantt, view, AiGanttChart.WIDTH);

        assertThat(count(svg, "<rect class=\"ai-gantt-bar ")).isEqualTo(2);
        assertThat(count(svg, "<path class=\"ai-gantt-marker ")).isEqualTo(1);
        // Chrome's start, before the span, has no marker; its end has. Word's end, after it, has none.
        assertThat(group(svg, "0.0")).contains("data-edge=\"end\"").doesNotContain("data-edge=\"start\"");
        assertThat(group(svg, "0.1")).contains("<path class=\"ai-gantt-marker ");
        assertThat(group(svg, "0.2")).contains("data-edge=\"start\"").doesNotContain("data-edge=\"end\"");
        // Nothing of host-2 is in the span.
        assertThat(svg).doesNotContain("data-task=\"1.")
                // Both lanes still drawn, so the chart keeps its shape.
                .contains(">host-1</text>", ">host-2</text>")
                .contains("data-from=\"" + view[0] + "\"", "data-to=\"" + view[1] + "\"")
                .contains(">09:30</text>", ">11:30</text>")
                .doesNotContain(">09:00</text>", ">12:00</text>");
        // Every bar inside the plot (162 to 700 at 720 wide), cut at its edges.
        final Matcher bar = Pattern.compile("<rect class=\"ai-gantt-bar [^\"]+\"[^>]*? x=\"([0-9.]+)\" "
                                            + "y=\"[0-9]+\" width=\"([0-9.]+)\"").matcher(svg);
        final List<Double> lefts = new ArrayList<>();
        final List<Double> rights = new ArrayList<>();
        while (bar.find()) {
            lefts.add(Double.parseDouble(bar.group(1)));
            rights.add(Double.parseDouble(bar.group(1)) + Double.parseDouble(bar.group(2)));
        }
        assertThat(lefts).containsExactlyInAnyOrder(162.0, 565.5);
        assertThat(rights).containsExactlyInAnyOrder(296.5, 700.0);
    }

    @Test
    void aZoomsLegendHasOnlyTheSeriesItShowsEachInTheColourItHadUnzoomed() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);
        final String whole = AiGanttChart.svg(gantt);
        // 11:00 to 13:30: Word and Excel only.
        final String zoomed = AiGanttChart.svg(gantt, new long[]{NINE + 2 * HOUR, NINE + 4 * HOUR + 30 * MINUTE},
                AiGanttChart.WIDTH);

        assertThat(legend(whole)).containsExactly("Chrome", "USB copy", "Word", "Excel", "Logon");
        assertThat(legend(zoomed)).containsExactly("Word", "Excel");
        // Their colours as they were: a series keeps its colour whatever else the legend lists.
        assertThat(swatch(zoomed, "Word")).isEqualTo(swatch(whole, "Word")).isEqualTo("ai-gantt-c3");
        assertThat(swatch(zoomed, "Excel")).isEqualTo(swatch(whole, "Excel")).isEqualTo("ai-gantt-c4");
    }

    @Test
    void resettingDrawsTheWholePeriodAgain() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);
        final long[] view = {NINE + 30 * MINUTE, NINE + HOUR};
        final String zoomed = AiGanttChart.svg(gantt, view, AiGanttChart.WIDTH);
        final String attribute = AiGanttZoom.toAttribute(view);
        assertThat(AiGanttZoom.fromAttribute(attribute)).containsExactly(view);

        // The whole period: no span held, so the chart is drawn as it first was.
        assertThat(AiGanttZoom.toAttribute(null)).isNull();
        assertThat(AiGanttZoom.fromAttribute(null)).isNull();
        assertThat(AiGanttZoom.fromAttribute("")).isNull();
        final String reset = AiGanttChart.svg(gantt, AiGanttZoom.fromAttribute(null), AiGanttChart.WIDTH);
        assertThat(reset).isEqualTo(AiGanttChart.svg(gantt)).isNotEqualTo(zoomed)
                .contains("data-from=\"" + NINE + "\"", "data-to=\"" + (NINE + 8 * HOUR) + "\"");
        assertThat(count(reset, "<rect class=\"ai-gantt-bar ")).isEqualTo(3);
        assertThat(count(reset, "<path class=\"ai-gantt-marker ")).isEqualTo(2);
    }

    @Test
    void aSpanThatCantBeReadIsTheWholePeriod() {
        assertThat(AiGanttZoom.fromAttribute("1,x")).isNull();
        assertThat(AiGanttZoom.fromAttribute("5,5")).isNull();
        assertThat(AiGanttZoom.fromAttribute("9,1")).isNull();
        assertThat(AiGanttZoom.fromAttribute(",1")).isNull();
        assertThat(AiGanttZoom.fromAttribute("12")).isNull();
    }

    @Test
    void ticksForASpanOfMinutesShowSecondsWithTheDateOnceBelow() {
        final long from = NINE + 10 * MINUTE;

        final List<AiGanttChart.AxisLabel> labels = AiGanttChart.axisLabels(new Scale(from, from + 2 * MINUTE, 162,
                700), false);

        // The times closest to the plot, to the second; the date once, in the row below.
        assertThat(texts(labels, 1)).containsExactly("09:10:00", "09:10:30", "09:11:00", "09:11:30", "09:12:00");
        assertThat(texts(labels, 2)).containsExactly("Mon 23 Nov 2026");
    }

    @Test
    void ticksForASpanOfHoursShowHoursAndMinutesAndEachDateAtItsMidnight() {
        assertThat(texts(AiGanttChart.axisLabels(new Scale(NINE, NINE + 3 * HOUR, 162, 700), false), 1))
                .startsWith("09:00", "09:30").allMatch(text -> text.length() == 5);
        // Across midnight: the first tick's date, and the next day's at its midnight.
        final List<AiGanttChart.AxisLabel> overnight = AiGanttChart.axisLabels(new Scale(NINE + 13 * HOUR,
                NINE + 17 * HOUR, 162, 700), false);
        assertThat(texts(overnight, 2)).containsExactly("Mon 23 Nov 2026", "Tue 24 Nov 2026");
        final double midnight = overnight.stream().filter(label -> "00:00".equals(label.text())).findFirst()
                .orElseThrow().x();
        assertThat(overnight.stream().filter(label -> label.row() == 2).toList().get(1).x()).isEqualTo(midnight);
        // A midnight just after the first tick: the first tick's date ends before the midnight's, so it isn't
        // written over, yet the first day still has its date (the headless chart review, 2026-11-28).
        final List<AiGanttChart.AxisLabel> late = AiGanttChart.axisLabels(new Scale(NINE + 14 * HOUR + 30 * MINUTE,
                NINE + 19 * HOUR, 162, 700), false);
        assertThat(texts(late, 2)).containsExactly("Mon 23 Nov 2026", "Tue 24 Nov 2026");
        final List<AiGanttChart.AxisLabel> lateDates = late.stream().filter(label -> label.row() == 2).toList();
        assertThat(lateDates.get(0).end()).isTrue();
        assertThat(lateDates.get(0).x()).isEqualTo(lateDates.get(1).x() - 6);
        assertThat(lateDates.get(1).end()).isFalse();
    }

    @Test
    void aSpanFromTheEveningHasItsFirstDaysDateThoughNoTickIsInIt() {
        // 20:03 to the next day's evening: six-hourly ticks from midnight, none in the first day.
        final long evening = NINE + 11 * HOUR + 3 * MINUTE;
        final List<AiGanttChart.AxisLabel> labels = AiGanttChart.axisLabels(new Scale(evening, evening + DAY, 162,
                700), false);

        assertThat(texts(labels, 1).getFirst()).isEqualTo("00:00");
        assertThat(texts(labels, 2)).containsExactly("Mon 23 Nov 2026", "Tue 24 Nov 2026");
        assertThat(labels.stream().filter(label -> label.row() == 2).toList().getFirst().end()).isTrue();
        // One starting at midnight has no day before it.
        assertThat(texts(AiGanttChart.axisLabels(new Scale(NINE + 15 * HOUR, NINE + 15 * HOUR + DAY, 162, 700),
                false), 2)).containsExactly("Tue 24 Nov 2026", "Wed 25 Nov 2026");
    }

    @Test
    void aDraggedBandsTimesAreWrittenOutsideItInThePlotElseInsideNeverOverTheLaneLabels() {
        // The headless chart review (2026-11-28): the left time ran over the first lane's label.
        assertThat(AiGanttZoom.extent(170, 60, true, 162, 700)).isEqualTo(new AiGanttZoom.Extent(173, false));
        assertThat(AiGanttZoom.extent(400, 60, true, 162, 700)).isEqualTo(new AiGanttZoom.Extent(397, true));
        assertThat(AiGanttZoom.extent(225, 60, true, 162, 700)).isEqualTo(new AiGanttZoom.Extent(222, true));
        assertThat(AiGanttZoom.extent(224, 60, true, 162, 700)).isEqualTo(new AiGanttZoom.Extent(227, false));
        // The right: outside where it fits before the plot's right.
        assertThat(AiGanttZoom.extent(400, 60, false, 162, 700)).isEqualTo(new AiGanttZoom.Extent(403, false));
        assertThat(AiGanttZoom.extent(690, 60, false, 162, 700)).isEqualTo(new AiGanttZoom.Extent(687, true));
    }

    @Test
    void theAxisShowsTimesWithinADayAndTheDateAtEachMidnightItCrossesNever24() {
        // Chat 197 (2026-11-29): adaptive to the span shown, zoomed or not.
        // Within a day: times only on the ticks (the date once, below).
        final List<AiGanttChart.AxisLabel> day = AiGanttChart.axisLabels(new Scale(NINE, NINE + 8 * HOUR, 162,
                700), false);
        assertThat(texts(day, 1)).allMatch(text -> text.matches("\\d\\d:\\d\\d"));
        assertThat(texts(day, 2)).containsExactly("Mon 23 Nov 2026");
        // Zoomed within a day, to minutes: still times.
        assertThat(texts(AiGanttChart.axisLabels(new Scale(NINE, NINE + 20 * MINUTE, 162, 700), false), 1))
                .startsWith("09:00", "09:05");
        // Two days: 00:00 at the midnight, its date beneath it; never 24:00.
        final long two = NINE - 9 * HOUR;
        final List<AiGanttChart.AxisLabel> days = AiGanttChart.axisLabels(new Scale(two, two + 2 * DAY, 162, 700),
                false);
        assertThat(texts(days, 1)).contains("00:00").doesNotContain("24:00");
        assertThat(texts(days, 2)).containsExactly("Mon 23 Nov 2026", "Tue 24 Nov 2026", "Wed 25 Nov 2026");
        final double midnight = days.stream().filter(label -> label.row() == 1 && "00:00".equals(label.text()))
                .skip(1).findFirst().orElseThrow().x();
        assertThat(days.stream().filter(label -> label.row() == 2).toList().get(1).x()).isEqualTo(midnight);
        // A week: the date in place of 00:00 at each midnight.
        final List<AiGanttChart.AxisLabel> week = AiGanttChart.axisLabels(new Scale(two, two + 7 * DAY, 162, 700),
                false);
        assertThat(texts(week, 1)).startsWith("23 Nov", "24 Nov").doesNotContain("00:00", "24:00");
    }

    @Test
    void ticksForASpanOfDaysShowTheDayAndTheYearOnce() {
        final List<AiGanttChart.AxisLabel> labels = AiGanttChart.axisLabels(new Scale(NINE, NINE + 5 * DAY, 162,
                700), false);

        assertThat(texts(labels, 1)).startsWith("24 Nov", "25 Nov");
        assertThat(texts(labels, 2)).containsExactly("2026");
    }

    @Test
    void theStepAdaptsToTheSpanShownSoAZoomGivesFinerTicks() {
        assertThat(AiGanttChart.step(NINE, NINE + 7 * DAY, AiGanttChart.MAX_TICKS)).isEqualTo(DAY);
        assertThat(AiGanttChart.step(NINE, NINE + DAY, AiGanttChart.MAX_TICKS)).isEqualTo(6 * HOUR);
        assertThat(AiGanttChart.step(NINE, NINE + HOUR, AiGanttChart.MAX_TICKS)).isEqualTo(10 * MINUTE);
        assertThat(AiGanttChart.step(NINE, NINE + MINUTE, AiGanttChart.MAX_TICKS)).isEqualTo(15_000L);
    }

    @Test
    void dayLanesHaveTheTimeOfDayFromMidnightToMidnightAndNoDates() {
        // Chat 197 (2026-11-29): the day's end read 24:00, an impossible time.
        final List<AiGanttChart.AxisLabel> labels = AiGanttChart.axisLabels(new Scale(0, DAY, 162, 700), true);

        assertThat(texts(labels, 1)).containsExactly("00:00", "06:00", "12:00", "18:00", "00:00");
        assertThat(texts(labels, 2)).isEmpty();
        // Zoomed to a morning: finer, still times of day.
        assertThat(texts(AiGanttChart.axisLabels(new Scale(4 * HOUR, 7 * HOUR, 162, 700), true), 1))
                .startsWith("04:00", "04:30");
    }

    @Test
    void theTimeUnderThePointerIsTheDayAndTimeOrTheLanesDayAndTheTimeOfDay() {
        final Scale week = new Scale(NINE, NINE + 4 * HOUR, 100, 500);
        assertThat(AiGanttZoom.pointerText(week, 300, false, 0)).isEqualTo("Mon 23 Nov 2026 11:00");
        // Two hours or less shown: to the second.
        assertThat(AiGanttZoom.pointerText(new Scale(NINE, NINE + HOUR, 100, 500), 300, false, 0))
                .isEqualTo("Mon 23 Nov 2026 09:30:00");
        // Lanes by day: the lane's day, the time of day.
        final long day = MermaidGantt.wallClock(2026, 10, 26, 0, 0, 0, 0);
        assertThat(AiGanttZoom.pointerText(new Scale(0, DAY, 100, 500), 400, true, day))
                .isEqualTo("Mon 26 Oct 2026 18:00");
        // The lane's end: the next day's midnight, never 24:00.
        assertThat(AiGanttZoom.pointerText(new Scale(0, DAY, 100, 500), 500, true, day))
                .isEqualTo("Tue 27 Oct 2026 00:00");
        // Its label right of the pointer, or left of it near the plot's right.
        assertThat(AiGanttZoom.labelLeft(200, 100, 100, 500)).isEqualTo(208);
        assertThat(AiGanttZoom.labelLeft(450, 100, 100, 500)).isEqualTo(342);
    }

    @Test
    void aDraggedBandShowsTheTimesAtItsEdgesEarlierFirst() {
        final Scale scale = new Scale(NINE, NINE + 4 * HOUR, 100, 500);

        // Dragged right to left: still the earlier at the left.
        assertThat(AiGanttZoom.bandTexts(scale, 300, 200, false)).containsExactly("23 Nov 10:00", "23 Nov 11:00");
        // Lanes by day: times of day.
        assertThat(AiGanttZoom.bandTexts(new Scale(0, DAY, 100, 500), 100, 500, true))
                .containsExactly("00:00", "00:00");
        assertThat(AiGanttZoom.bandTexts(new Scale(0, 2 * HOUR, 100, 500), 100, 150, true))
                .containsExactly("00:00:00", "00:15:00");
    }

    @Test
    void whereLanesAreWeeksThePointerGivesTheWholeDateAndTheBandTheWeekday() {
        // A lane of the week from Monday 5 October 2026, drawn from the week's origin (a Monday's midnight).
        final long origin = AiGanttChart.WEEK_ORIGIN;
        final long monday = MermaidGantt.wallClock(2026, 10, 5, 0, 0, 0, 0);
        final Scale week = new Scale(origin, origin + 7 * DAY, 100, 800);

        // 350 of 700: halfway, Thursday noon.
        assertThat(AiGanttZoom.pointerText(week, 450, true, monday - origin)).isEqualTo("Thu 08 Oct 2026 12:00");
        assertThat(AiGanttZoom.bandTexts(week, 100, 450, false, true)).containsExactly("Mon 00:00", "Thu 12:00");
    }

    @Test
    void whereLanesAreWeeksTheAxisNamesTheWeekdaysAndNoYear() {
        final long origin = AiGanttChart.WEEK_ORIGIN;

        final List<AiGanttChart.AxisLabel> whole = AiGanttChart.axisLabels(new Scale(origin, origin + 7 * DAY, 162,
                700), false, true);
        assertThat(whole).extracting(AiGanttChart.AxisLabel::text).contains("Mon", "Tue", "Sun")
                .noneMatch(text -> text.contains("1970") || text.contains("Jan"));
        // Zoomed into a day and a half: times, with each midnight's weekday below them.
        final List<AiGanttChart.AxisLabel> zoomed = AiGanttChart.axisLabels(new Scale(origin + DAY + 12 * HOUR,
                origin + 3 * DAY, 162, 700), false, true);
        assertThat(texts(zoomed, 2)).contains("Wed").noneMatch(text -> text.contains("1970"));
        assertThat(texts(zoomed, 1)).allMatch(text -> text.matches("\\d\\d:\\d\\d"));
    }

    @Test
    void aWiderChartHasMoreTicksAndALongerPlot() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);
        assertThat(AiGanttChart.maxTicks(new Scale(0, 1, 162, 700))).isEqualTo(AiGanttChart.MAX_TICKS);
        assertThat(AiGanttChart.maxTicks(new Scale(0, 1, 162, 1580))).isEqualTo(20);

        final String wide = AiGanttChart.svg(gantt, null, 1600);
        assertThat(wide).contains("viewBox=\"0 0 1600 ", "data-plot-right=\"1580\"", "data-width=\"1600\"");
        assertThat(count(wide, "class=\"ai-gantt-tick\"")).isGreaterThan(count(AiGanttChart.svg(gantt),
                "class=\"ai-gantt-tick\""));
        // Never narrower than the least width.
        assertThat(AiGanttChart.svg(gantt, null, 100)).contains("viewBox=\"0 0 " + AiGanttChart.MIN_WIDTH + " ");
    }

    // The names a chart's legend lists.
    private static List<String> legend(final String svg) {
        final Matcher text = Pattern.compile("<text class=\"ai-gantt-legend-text\"[^>]*>([^<]*)</text>")
                .matcher(svg);
        final List<String> names = new ArrayList<>();
        while (text.find()) {
            names.add(text.group(1));
        }
        return names;
    }

    // The colour of a legend item's swatch, by its name.
    private static String swatch(final String svg, final String name) {
        final Matcher item = Pattern.compile("<rect class=\"ai-gantt-swatch ([^\"]+)\"[^>]*/><text "
                                             + "class=\"ai-gantt-legend-text\"[^>]*>" + Pattern.quote(name)
                                             + "</text>").matcher(svg);
        assertThat(item.find()).as("a legend item of " + name).isTrue();
        return item.group(1);
    }

    // The texts of an axis's row.
    private static List<String> texts(final List<AiGanttChart.AxisLabel> labels, final int row) {
        return labels.stream().filter(label -> label.row() == row).map(AiGanttChart.AxisLabel::text).toList();
    }

    private static Task task(final long start, final long end) {
        return new Task("t", null, List.of(), start, end);
    }

    // A task's group in a chart's SVG, by its key.
    private static String group(final String svg, final String key) {
        final int at = svg.indexOf(AiGanttChart.TASK_ATTRIBUTE + "=\"" + key + "\"");
        assertThat(at).as("the task " + key).isNotNegative();
        return svg.substring(at, svg.indexOf("</g>", at));
    }

    private static int count(final String text, final String part) {
        int count = 0;
        int at = text.indexOf(part);
        while (at >= 0) {
            count++;
            at = text.indexOf(part, at + part.length());
        }
        return count;
    }
}
