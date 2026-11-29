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
import stroom.ai.shared.MermaidGanttParser;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// A chart drilled down into one lane (asked for by the user 2026-11-29): a click on a lane's label shows only that
/// lane, its bars filling the chart's height and the lane named in the notes line, as a zoom the "Reset zoom"
/// button resets with the time's.
class TestAiGanttLaneDrill {

    private static final String BLOCK = """
            gantt
                title What pat did (2026-11-02 00:00 – 2026-11-03 00:00 (UTC))
                dateFormat YYYY-MM-DDTHH:mm
                section ws-qquigley
                    Mail :2026-11-02T09:00, 2026-11-02T10:00
                    Ledger :2026-11-02T09:30, 2026-11-02T11:00
                section srv-a-very-long-host-name-in-the-finance-domain
                    Build :2026-11-02T12:00, 2026-11-02T13:00
                section ws-other
                    Print :2026-11-02T14:00, 2026-11-02T14:30
            """;

    @Test
    void aLaneShownAloneIsPartOfTheZoomWhichResetClearsWithTheSpan() {
        final long[] span = {1_000L, 5_000L};
        final AiGanttZoom.Zoom none = AiGanttZoom.Zoom.NONE;
        assertThat(none.isZoomed()).isFalse();

        final AiGanttZoom.Zoom lane = none.toggledLane("ws-qquigley");
        assertThat(lane.isZoomed()).isTrue();
        assertThat(lane.lane()).isEqualTo("ws-qquigley");
        assertThat(lane.view()).isNull();
        // A drag keeps the lane; another lane's label shows that lane; its own again shows every lane.
        final AiGanttZoom.Zoom both = lane.withView(span);
        assertThat(both.lane()).isEqualTo("ws-qquigley");
        assertThat(both.view()).isEqualTo(span);
        assertThat(both.toggledLane("ws-other").lane()).isEqualTo("ws-other");
        assertThat(both.toggledLane("ws-qquigley").lane()).isNull();
        assertThat(both.toggledLane("ws-qquigley").view()).isEqualTo(span);
        assertThat(none.withView(span).isZoomed()).isTrue();
        // Reset: the whole period, every lane.
        assertThat(AiGanttZoom.Zoom.NONE.view()).isNull();
        assertThat(AiGanttZoom.Zoom.NONE.lane()).isNull();
    }

    @Test
    void onlyTheLaneIsDrawnFillingTheChartsHeightAndNamedInTheNotes() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);
        final String all = AiGanttChart.svg(gantt, settings(null));
        final String alone = AiGanttChart.svg(gantt, settings("ws-qquigley"));

        assertThat(lanes(all)).hasSize(3);
        final List<int[]> drawn = lanes(alone);
        assertThat(drawn).hasSize(1);
        // As tall as every lane was together.
        final int together = lanes(all).stream().mapToInt(lane -> lane[1] - lane[0]).sum();
        assertThat(drawn.getFirst()[1] - drawn.getFirst()[0]).isEqualTo(together);
        assertThat(alone).contains("(UTC) · Lane: ws-qquigley</text>", ">Mail<", ">Ledger<")
                .doesNotContain(">Build<", ">Print<");
        assertThat(all).doesNotContain("Lane: ");
        // Its two rows' bars taller than drawn with every lane.
        assertThat(barHeights(alone)).hasSize(2).allMatch(height -> height > 12);
        assertThat(barHeights(all)).allMatch(height -> height == 12);
    }

    @Test
    void aLaneNotDrawnAtThisLevelLeavesEveryLaneShown() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);

        assertThat(lanes(AiGanttChart.svg(gantt, settings("not-a-lane")))).hasSize(3);
        assertThat(AiGanttChart.laneIndex(gantt.getSections(), "ws-other")).isEqualTo(2);
        assertThat(AiGanttChart.laneIndex(gantt.getSections(), null)).isEqualTo(-1);
    }

    @Test
    void eachLanesLabelIsAButtonForTheKeyboardWithItsNameAndATooltipHint() {
        final String svg = AiGanttChart.svg(MermaidGanttParser.parse(BLOCK), settings(null));

        assertThat(svg).contains(AiGanttChart.LANE_NAME_ATTRIBUTE + "=\"ws-qquigley\" tabindex=\"0\" role=\"button\" "
                                 + "aria-label=\"Show only ws-qquigley\"")
                // A cut label keeps its whole name for its tooltip.
                .contains(AiGanttChart.LANE_NAME_ATTRIBUTE + "=\"srv-a-very-long-host-name-in-the-finance-domain\"")
                .contains(AiGanttChart.FULL_TEXT_ATTRIBUTE + "=\"srv-a-very-long-host-name-in-the-finance-domain\"");
        assertThat(AiGanttChart.svg(MermaidGanttParser.parse(BLOCK), settings("ws-other")))
                .contains("aria-label=\"Show every lane\"");
        assertThat(AiGanttTooltips.laneHint(false)).isEqualTo("Click to show only this lane");
        assertThat(AiGanttTooltips.lane("ws-qquigley", false).asString())
                .contains("ws-qquigley", "Click to show only this lane");
        assertThat(AiGanttTooltips.lane("ws-qquigley", true).asString()).contains("Click to show every lane again");
    }

    @Test
    void theNotesNameTheLaneAfterTheTitlesOwnAndABarFillsItsRowUpToACap() {
        assertThat(AiGanttChart.withLane("Incomplete · UTC", "ws-qquigley"))
                .isEqualTo("Incomplete · UTC · Lane: ws-qquigley");
        assertThat(AiGanttChart.withLane(null, "ws-qquigley")).isEqualTo("Lane: ws-qquigley");
        assertThat(AiGanttChart.withLane("UTC", null)).isEqualTo("UTC");
        // One row over 300 pixels: capped; ten rows over 100: never thinner than with every lane.
        assertThat(AiGanttChart.aloneBarHeight(1, 300)).isEqualTo(30);
        assertThat(AiGanttChart.aloneBarHeight(2, 52)).isEqualTo(16);
        assertThat(AiGanttChart.aloneBarHeight(10, 100)).isEqualTo(12);
    }

    @Test
    void theChartsElementKeepsItsLaneAndShowsResetWhileOneIsShownAlone() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);
        final String drilled = AiMermaidCharts.zoomedChart(BLOCK, gantt, new AiGanttZoom.Zoom(null, "ws-qquigley"),
                AiGanttChart.WIDTH, true, AiGanttChart.FIRST_LEVEL, AiGanttChart.BY_RELATION);
        final String whole = AiMermaidCharts.zoomedChart(BLOCK, gantt, AiGanttZoom.Zoom.NONE, AiGanttChart.WIDTH, true,
                AiGanttChart.FIRST_LEVEL, AiGanttChart.BY_RELATION);

        assertThat(drilled).contains(AiMermaidCharts.LANE_ATTRIBUTE + "=\"ws-qquigley\"")
                .containsPattern("class=\"ai-gantt-button " + AiMermaidCharts.RESET_CLASS + "\"[^>]*aria-label=\""
                                 + "Show the whole period and every lane again\">")
                .contains("Lane: ws-qquigley");
        assertThat(whole).doesNotContain(AiMermaidCharts.LANE_ATTRIBUTE)
                .containsPattern("class=\"ai-gantt-button " + AiMermaidCharts.RESET_CLASS + "\"[^>]*hidden");
    }

    private static AiGanttChart.Settings settings(final String lane) {
        return new AiGanttChart.Settings(AiGanttChart.FIRST_LEVEL, null, AiGanttChart.WIDTH, null, false, null,
                AiGanttChart.BY_RELATION, lane);
    }

    // Each lane's top and bottom.
    private static List<int[]> lanes(final String svg) {
        final List<int[]> lanes = new ArrayList<>();
        final Matcher matcher = Pattern.compile("class=\"ai-gantt-lane[^\"]*\" data-top=\"(\\d+)\" "
                                                + "data-bottom=\"(\\d+)\"").matcher(svg);
        while (matcher.find()) {
            lanes.add(new int[]{Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))});
        }
        return lanes;
    }

    private static List<Integer> barHeights(final String svg) {
        final List<Integer> heights = new ArrayList<>();
        final Matcher matcher = Pattern.compile("<rect class=\"ai-gantt-bar [^>]* height=\"(\\d+)\"").matcher(svg);
        while (matcher.find()) {
            heights.add(Integer.parseInt(matcher.group(1)));
        }
        return heights;
    }
}
