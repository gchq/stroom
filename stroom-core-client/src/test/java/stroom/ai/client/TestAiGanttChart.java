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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

/// The chat's own drawing of a Mermaid gantt chart: its layout's maths (the axis, rows of tasks that don't
/// overlap, colours by name) and SVG whose every text is escaped.
class TestAiGanttChart {

    private static final long MINUTE = 60_000L;
    private static final long HOUR = 60 * MINUTE;
    private static final long DAY = MermaidGantt.MILLIS_PER_DAY;

    @Test
    void ticksAreWholeStepsFewEnoughToRead() {
        final long nine = MermaidGantt.wallClock(2026, 11, 23, 9, 7, 0, 0);

        // Under an hour: ten minutes apart, from the first whole ten.
        assertThat(AiGanttChart.ticks(nine, nine + 50 * MINUTE, 8)).extracting(tick -> AiGanttChart.format(tick,
                "%H:%M")).containsExactly("09:10", "09:20", "09:30", "09:40", "09:50");
        // A day: six hours apart, on the wall clock's hours, midnight among them.
        assertThat(AiGanttChart.ticks(nine, nine + DAY, 8)).extracting(tick -> AiGanttChart.format(tick,
                "%d %H:%M")).containsExactly("23 12:00", "23 18:00", "24 00:00", "24 06:00");
        // A week: a tick a day.
        assertThat(AiGanttChart.ticks(nine, nine + 7 * DAY, 8)).hasSize(7)
                .allMatch(tick -> tick % DAY == 0);
        assertThat(AiGanttChart.ticks(nine, nine + 400 * DAY * 10, 8)).hasSizeLessThanOrEqualTo(11);
    }

    @Test
    void aChartInTheChatIsDrawnAtTheWidthItHasRoomForButNoNarrowerThanTheLeast() {
        // As wide as the chat gives it, narrower or wider than the width first drawn at.
        assertThat(AiGanttChart.fitWidth(600)).isEqualTo(600);
        assertThat(AiGanttChart.fitWidth(1400)).isEqualTo(1400);
        // Below the least, drawn at the least and scaled down to fit, so its labels don't crowd.
        assertThat(AiGanttChart.fitWidth(300)).isEqualTo(AiGanttChart.MIN_WIDTH);
        assertThat(AiGanttChart.fitWidth(AiGanttChart.MIN_WIDTH)).isEqualTo(AiGanttChart.MIN_WIDTH);
        // No room known (the chat hidden, say): left as drawn.
        assertThat(AiGanttChart.fitWidth(0)).isZero();
        assertThat(AiGanttChart.fitWidth(-5)).isZero();
    }

    @Test
    void timesAreFormattedWithTheAxisFormatsTokens() {
        final long time = MermaidGantt.wallClock(2026, 1, 5, 7, 3, 9, 0);

        assertThat(AiGanttChart.format(time, "%Y-%m-%d %H:%M:%S")).isEqualTo("2026-01-05 07:03:09");
        assertThat(AiGanttChart.format(time, "%a %e %b %y")).isEqualTo("Mon 5 Jan 26");
        // Mermaid's default.
        assertThat(AiGanttChart.format(time, null)).isEqualTo("2026-01-05");
    }

    @Test
    void tasksArePackedIntoRowsTheyDontOverlapIn() {
        final Scale scale = new Scale(0, 10 * HOUR, 0, 1000);
        final Task a = task("a", 0, HOUR);
        final Task b = task("b", HOUR / 2, 2 * HOUR);
        final Task c = task("c", 2 * HOUR + MINUTE * 5, 3 * HOUR);
        final Task marker = task("m", HOUR + 20 * MINUTE, HOUR + 20 * MINUTE);

        final List<List<Task>> rows = AiGanttChart.rows(List.of(c, marker, b, a), scale);

        // b overlaps a; the marker's diamond overlaps b, not a; c starts after b ends.
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsExactly(a, marker, c);
        assertThat(rows.get(1)).containsExactly(b);
    }

    @Test
    void aChartWithLevelsIsFilteredToALevelAndPackedIntoFewerRows() {
        final Scale scale = new Scale(0, 10 * HOUR, 0, 1000);
        final Task theme = task("theme", 0, 3 * HOUR).withLevel(1, null);
        final Task merged = task("merged", 0, HOUR).withLevel(2, "a1");
        final Task finest = task("finest", HOUR / 2, 2 * HOUR).withLevel(3, "m1");
        final Task plain = task("plain", 4 * HOUR, 5 * HOUR);
        final MermaidGantt gantt = new MermaidGantt(null, "YYYY-MM-DD", null,
                List.of(new MermaidGantt.Section("lane", List.of(theme, merged, finest, plain))));

        final List<Task> atOne = gantt.atLevel(AiGanttChart.level(0, gantt.maxLevel())).getSections().getFirst()
                .tasks();
        final List<Task> atThree = gantt.atLevel(AiGanttChart.level(9, gantt.maxLevel())).getSections().getFirst()
                .tasks();

        // A task of no level in a chart with levels is a detail, drawn at the deepest level only.
        assertThat(atOne).containsExactly(theme);
        assertThat(atThree).containsExactly(theme, merged, finest, plain);
        assertThat(AiGanttChart.rows(atOne, scale)).hasSize(1);
        assertThat(AiGanttChart.rows(atThree, scale)).hasSize(3);
        assertThat(AiGanttChart.level(2, 3)).isEqualTo(2);
        assertThat(AiGanttChart.level(5, 0)).isEqualTo(AiGanttChart.FIRST_LEVEL);
    }

    @Test
    void namesAreColouredInTheOrderTheyFirstAppearWithOtherAndThoseAfterTheEighthGrey() {
        final List<String> names = List.of("a", "b", "Other", "c", "d", "e", "f", "g", "h", "i");

        assertThat(AiGanttChart.colourClass("a", names)).isEqualTo("ai-gantt-c1");
        assertThat(AiGanttChart.colourClass("c", names)).isEqualTo("ai-gantt-c3");
        assertThat(AiGanttChart.colourClass("Other", names)).isEqualTo("ai-gantt-other");
        assertThat(AiGanttChart.colourClass("h", names)).isEqualTo("ai-gantt-c8");
        assertThat(AiGanttChart.colourClass("i", names)).isEqualTo("ai-gantt-other");
    }

    @Test
    void labelsDifferingOnlyInTheirCountsOfEventsShareAColour() {
        // The headless checks of 2026-11-29: "Network invoices.corp.example (2 events)" and "(4 events)" were
        // coloured as two labels.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Network invoices.corp.example (2 events) :2026-11-23 09:00:00, 2026-11-23 09:30:00
                    View report (1 event) :2026-11-23 10:00:00, 2026-11-23 10:30:00
                    Network invoices.corp.example (4 events) :2026-11-23 11:00:00, 2026-11-23 11:30:00
                """);
        final List<MermaidGantt.Task> tasks = gantt.getSections().getFirst().tasks();

        assertThat(AiGanttChart.seriesClass(tasks.get(0), gantt, AiGanttChart.BY_RELATION))
                .isEqualTo("ai-gantt-c1")
                .isEqualTo(AiGanttChart.seriesClass(tasks.get(2), gantt, AiGanttChart.BY_RELATION));
        assertThat(AiGanttChart.seriesClass(tasks.get(1), gantt, AiGanttChart.BY_RELATION))
                .isEqualTo("ai-gantt-c2");
        // The legend names each series once, without a count.
        assertThat(AiGanttChart.svg(gantt)).contains(">Network invoices.corp.example<")
                .doesNotContain("Network invoices.corp.example (2 events)<tspan");
    }

    @Test
    void aThemesPiecesEachWithALabelOfItsOwnShareTheColourOfTheirSeries() {
        // Decided by the user 2026-11-29: a theme drawn a bar a day, each piece labelled by its own children, is
        // one series (`%% series`), its pieces one colour and its children theirs; a block without one is coloured
        // by name, as before.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Build agent, Review PR :a1, 2026-11-23 09:00:00, 2026-11-23 10:00:00
                    %% level 1 |
                    %% series Browse and build +3
                    Run tests :a1_2, 2026-11-24 09:00:00, 2026-11-24 10:00:00
                    %% level 1 |
                    %% series Browse and build +3
                    Edit notes (3 events) :s1, 2026-11-24 09:10:00, 2026-11-24 09:20:00
                    %% level 3 | a1_2
                    View mail :a2, 2026-11-24 11:00:00, 2026-11-24 12:00:00
                    %% level 1 |
                """);
        final List<MermaidGantt.Task> tasks = gantt.getSections().getFirst().tasks();

        assertThat(AiGanttChart.seriesClass(tasks.get(0), gantt, AiGanttChart.BY_RELATION))
                .isEqualTo("ai-gantt-c1")
                .isEqualTo(AiGanttChart.seriesClass(tasks.get(1), gantt, AiGanttChart.BY_RELATION))
                .isEqualTo(AiGanttChart.seriesClass(tasks.get(2), gantt, AiGanttChart.BY_RELATION));
        assertThat(AiGanttChart.seriesClass(tasks.get(3), gantt, AiGanttChart.BY_RELATION))
                .isEqualTo("ai-gantt-c2");
        // The legend names the series once; each bar keeps its own label.
        final String svg = AiGanttChart.svg(gantt);
        assertThat(svg).contains(">Browse and build +3<");
        assertThat(count(svg, ">Browse and build +3<")).isOne();

        // Without levels too: bars of one series share its colour whatever their names.
        final MermaidGantt flat = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Build agent :2026-11-23 09:00:00, 2026-11-23 10:00:00
                    %% series Work
                    View mail :2026-11-23 10:30:00, 2026-11-23 11:00:00
                    Run tests :2026-11-23 11:30:00, 2026-11-23 12:00:00
                    %% series Work
                """);
        final List<MermaidGantt.Task> flatTasks = flat.getSections().getFirst().tasks();
        assertThat(AiGanttChart.seriesClass(flatTasks.get(0), flat, AiGanttChart.BY_RELATION))
                .isEqualTo("ai-gantt-c1")
                .isEqualTo(AiGanttChart.seriesClass(flatTasks.get(2), flat, AiGanttChart.BY_RELATION));
        assertThat(AiGanttChart.seriesClass(flatTasks.get(1), flat, AiGanttChart.BY_RELATION))
                .isEqualTo("ai-gantt-c2");
    }

    @Test
    void aChartIsDrawnWithALanePerSectionBarsMarkersAnAxisAndALegend() {
        final String svg = AiGanttChart.svg(MermaidGanttParser.parse("""
                gantt
                    title Activity of alice (times in UTC)
                    dateFormat YYYY-MM-DD HH:mm:ss
                    axisFormat %H:%M
                    section host-1
                    Chrome :2026-11-23 09:00:00, 2026-11-23 09:30:00
                    USB copy :milestone, 2026-11-23 09:40:00, 0d
                    section host-2
                    Word :crit, 2026-11-23 09:10:00, 2026-11-23 10:00:00
                """));

        assertThat(svg)
                .startsWith("<svg xmlns=\"http://www.w3.org/2000/svg\" class=\"ai-gantt-svg\" viewBox=\"0 0 720 ")
                .contains("aria-label=\"Activity of alice (times in UTC)\"")
                // Its note below it, apart.
                .contains(">Activity of alice</text>")
                // A little further below it (chat 197, 2026-11-29).
                .contains("class=\"" + AiGanttChart.TITLE_NOTE_CLASS + "\" x=\"12\" y=\"44\">Times in UTC</text>")
                .contains(">host-1</text>", ">host-2</text>")
                .contains("class=\"ai-gantt-bar ai-gantt-c1\"")
                .contains("class=\"ai-gantt-marker ai-gantt-c2\"")
                .contains("class=\"ai-gantt-bar ai-gantt-c3 ai-gantt--crit\"")
                // A bar's tooltip is Stroom's own (AiGanttTooltips), not the SVG's (chat 197).
                .doesNotContain("<title>Chrome")
                .contains(">09:00</text>", ">10:00</text>")
                .contains(">USB copy</text>")
                .endsWith("</svg>");
        assertThat(count(svg, "<rect class=\"ai-gantt-bar ")).isEqualTo(2);
        assertThat(count(svg, "<path class=\"ai-gantt-marker ")).isEqualTo(1);
        assertThat(count(svg, "<g class=\"ai-gantt-lane")).isEqualTo(2);
        // Every bar starts and ends inside the plot.
        final Matcher bar = Pattern.compile("<rect class=\"ai-gantt-bar [^\"]+\"[^>]*? x=\"([0-9.]+)\" "
                                            + "y=\"[0-9]+\" width=\"([0-9.]+)\"").matcher(svg);
        while (bar.find()) {
            final double x = Double.parseDouble(bar.group(1));
            assertThat(x).isBetween(162.0, 700.0);
            assertThat(x + Double.parseDouble(bar.group(2))).isBetween(162.0, 700.0);
        }
    }

    @Test
    void aBarWidenedToTheMinimumEndsNoLaterThanItsParent() {
        // The headless round of 2026-11-30: a 19-second span ending at its task's end was widened to 2px past it
        // (drawn 650-652, its parent 505-650). It is shifted left to end at its parent's end, still 2px wide.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section ws-01
                    Build :a1, 2026-11-23 00:00:00, 2026-11-23 23:59:00
                    %% level 1 |
                    Run builds :t2, 2026-11-23 18:00:00, 2026-11-23 20:00:00
                    %% level 2 | a1
                    Compile :s100, 2026-11-23 19:59:41, 2026-11-23 20:00:00
                    %% level 3 | t2
                    Link :s101, 2026-11-23 18:00:00, 2026-11-23 18:00:10
                    %% level 3 | t2
                """);

        final String svg = AiGanttChart.svg(gantt);

        final double[] parent = bar(group(svg, key(gantt, "t2")));
        final double[] child = bar(group(svg, key(gantt, "s100")));
        assertThat(child[1]).isEqualTo(2.0);
        // As drawn, to a tenth of a pixel.
        assertThat(child[0] + child[1]).isLessThanOrEqualTo(parent[0] + parent[1])
                .isCloseTo(parent[0] + parent[1], within(0.11));
        // One widened at its parent's start stays there.
        final double[] first = bar(group(svg, key(gantt, "s101")));
        assertThat(first[0]).isCloseTo(parent[0], within(0.11));
        assertThat(first[1]).isEqualTo(2.0);
    }

    @Test
    void anActiveBarStillOpenIsMarkedOpenAndSaysItHasNoEnd() {
        // A row with no end, drawn by gantt_chart to the data's end and tagged active (decided by the user
        // 2026-11-27, as the dashboard's chart draws it).
        final String svg = AiGanttChart.svg(MermaidGanttParser.parse("""
                gantt
                    title Sessions (times in UTC)
                    dateFormat YYYY-MM-DD HH:mm:ss
                    axisFormat %H:%M
                    section host-1
                    VPN :active, 2026-11-23 09:00:00, 2026-11-23 10:00:00
                    Chrome :2026-11-23 09:10:00, 2026-11-23 09:40:00
                """));

        assertThat(svg).contains("class=\"ai-gantt-bar ai-gantt-c1 ai-gantt--open\"");
        assertThat(count(svg, "ai-gantt--open")).isEqualTo(1);
    }

    @Test
    void everyTextFromTheBlockIsEscaped() {
        // The subset has no angle brackets or quotes, but an ampersand is text, and the renderer escapes all.
        final String svg = AiGanttChart.svg(MermaidGanttParser.parse("""
                gantt
                    title R&D (times in UTC)
                    section A&B
                    Q&A :2026-11-23, 1d
                """));

        assertThat(svg).contains(">R&amp;D</text>", ">A&amp;B</text>", ">Q&amp;A</text>")
                .doesNotContain("R&D", ">A&B<", ">Q&A<");
    }

    @Test
    void aChartWithNoTasksOrTasksAtOneTimeIsStillDrawn() {
        assertThat(AiGanttChart.svg(MermaidGanttParser.parse("gantt\n  title Nothing"))).contains(">No tasks<");
        final MermaidGantt one = MermaidGanttParser.parse("gantt\n  m :milestone, 2026-11-23, 0d");
        final long[] range = AiGanttChart.range(one);
        assertThat(range[1] - range[0]).isEqualTo(HOUR);
        assertThat(AiGanttChart.svg(one)).contains("ai-gantt-marker").doesNotContain("NaN", "Infinity");
    }

    @Test
    void aBarWhoseEndReadsEarlierOnTheClockAcrossAChangeOfClocksIsDrawnForItsRealLength() {
        // Decided by the user 2026-11-30: 02:45 +11:00 to 02:30 +10:00 as Sydney's clocks go back is 45 minutes, so
        // it is drawn 45 minutes long from its start, as wide as a 45-minute bar of one offset.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    title Night shift (2026-04-05 01:00 \u2013 2026-04-05 04:00 (GMT +11:00 / +10:00))
                    section h
                    Before :b1, 2026-04-05 01:45:00, 2026-04-05 02:30:00
                    %% offset +11:00
                    Across :a1, 2026-04-05 02:45:00, 2026-04-05 02:30:00
                    %% offset +11:00 +10:00
                """);
        final MermaidGantt.Section section = gantt.getSections().getFirst();

        assertThat(AiGanttChart.range(gantt)).containsExactly(MermaidGantt.wallClock(2026, 4, 5, 1, 45, 0, 0),
                MermaidGantt.wallClock(2026, 4, 5, 3, 30, 0, 0));
        final String svg = AiGanttChart.svg(gantt);
        assertThat(svg).doesNotContain("NaN", "Infinity");
        final double[] before = bar(group(svg, AiGanttChart.taskKey(0, section, section.tasks().get(0))));
        final double[] across = bar(group(svg, AiGanttChart.taskKey(0, section, section.tasks().get(1))));
        assertThat(across[1]).isCloseTo(before[1], org.assertj.core.data.Offset.offset(1.0)).isPositive();
        // From an hour after the first bar's start.
        assertThat(across[0] - before[0]).isCloseTo(before[1] * 60 / 45, org.assertj.core.data.Offset.offset(1.0));
        // Placed in its rows by that length: it doesn't overlap the bar before, so they share a row.
        assertThat(AiGanttChart.rows(section.tasks(), new Scale(AiGanttChart.range(gantt)[0],
                AiGanttChart.range(gantt)[1], 0, 1000))).hasSize(1);
        // In a zoomed span, by that length too.
        final Task task = section.tasks().get(1);
        assertThat(AiGanttZoom.isVisible(task, MermaidGantt.wallClock(2026, 4, 5, 3, 0, 0, 0),
                MermaidGantt.wallClock(2026, 4, 5, 4, 0, 0, 0))).isTrue();
        assertThat(AiGanttZoom.clip(task, 0, Long.MAX_VALUE)).containsExactly(task.start(), task.drawnEnd());
    }

    @Test
    void theLegendGroupsTheNamesWithoutAColour() {
        final StringBuilder block = new StringBuilder("gantt\n");
        for (int i = 1; i <= 10; i++) {
            block.append("app").append(i).append(" :2026-11-23, 1d\n");
        }
        block.append("Other :2026-11-23, 1d\n");
        final String svg = AiGanttChart.svg(MermaidGanttParser.parse(block.toString()));

        final String legend = svg.substring(svg.indexOf("<g class=\"ai-gantt-legend\">"));
        assertThat(legend).contains(">app8</text>", ">Other and 2 more</text>").doesNotContain(">app9</text>");
        assertThat(AiGanttChart.duration(90 * MINUTE)).isEqualTo("1 h 30 min");
        assertThat(AiGanttChart.duration(45_000)).isEqualTo("45 s");
    }

    @Test
    void aBarsTitleIsShownInItWhereItFitsCutToItsWidthAndLeftOutWhereItWouldntBeLegible() {
        final String name = "Reviewing finance mail archive";

        assertThat(AiGanttChart.barLabel(name, 400)).isEqualTo(name);
        // As many characters as fit, the last an ellipsis.
        assertThat(AiGanttChart.barLabel(name, 60)).isEqualTo("Review\u2026");
        assertThat(AiGanttChart.barLabel("Word", 40)).isEqualTo("Word");
        // Too narrow for a few characters: none.
        assertThat(AiGanttChart.barLabel(name, 20)).isNull();
        assertThat(AiGanttChart.barLabel(name, 0)).isNull();
        assertThat(AiGanttChart.barLabel("", 400)).isNull();

        final String svg = AiGanttChart.svg(MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Reviewing finance mail archive :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    Short one :2026-11-23 17:00:00, 2026-11-23 17:01:00
                """));
        // In a box the width of the bar, so it never runs past it; never in the pointer's way.
        assertThat(barLabels(svg)).containsExactly("Reviewing finance mail archive");
        // Centred in its bar (asked for by the user, 2026-11-26).
        assertThat(svg).contains("<text class=\"ai-gantt-bar-label\" x=\"50%\" y=\"12\" text-anchor=\"middle\">"
                                 + "Reviewing finance mail archive</text>");
        // Drawn again at another width (a zoom or a resize), it is cut to the bar's width there.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Reviewing finance mail archive :2026-11-23 09:00:00, 2026-11-23 09:30:00
                    Other work :2026-11-23 09:30:00, 2026-11-23 17:00:00
                """);
        assertThat(barLabels(AiGanttChart.svg(gantt, null, AiGanttChart.MIN_WIDTH))).containsExactly("Other work");
        final long nine = MermaidGantt.wallClock(2026, 11, 23, 9, 0, 0, 0);
        assertThat(barLabels(AiGanttChart.svg(gantt, new long[]{nine, nine + 40 * MINUTE}, AiGanttChart.WIDTH)))
                .containsExactly("Reviewing finance mail archive", "Other work");
    }

    @Test
    void anEndOrAMarkerWhoseEventIsInStroomKeepsTheLinkOpeningItAndNoOtherDoes() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    logged on :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% events Logon-User | Logoff-User
                    %% refs 10:1 | 10:9
                    Chrome :2026-11-23 10:00:00, 2026-11-23 10:30:00
                    %% refs | 12:2
                    Copy :milestone, 2026-11-23 11:00:00, 0d
                    %% refs 11:4 |
                    Paste :milestone, 2026-11-23 12:00:00, 0d
                """);
        final List<Task> tasks = gantt.getSections().getFirst().tasks();

        assertThat(AiGanttChart.eventLink(tasks.get(0), true)).isEqualTo("?action=open-stream&id=10&recordNo=1");
        assertThat(AiGanttChart.eventLink(tasks.get(0), false)).isEqualTo("?action=open-stream&id=10&recordNo=9");
        assertThat(AiGanttChart.eventLink(tasks.get(1), true)).isNull();
        assertThat(AiGanttChart.eventLink(tasks.get(1), false)).isEqualTo("?action=open-stream&id=12&recordNo=2");
        // A marker's own event; it has no end.
        assertThat(AiGanttChart.eventLink(tasks.get(2), true)).isEqualTo("?action=open-stream&id=11&recordNo=4");
        assertThat(AiGanttChart.eventLink(tasks.get(2), false)).isNull();
        assertThat(AiGanttChart.eventLink(tasks.get(3), true)).isNull();

        final String svg = AiGanttChart.svg(gantt);
        // Escaped as attributes are: three ends and one marker.
        assertThat(count(svg, AiGanttChart.EVENT_LINK_ATTRIBUTE + "=")).isEqualTo(4);
        assertThat(svg).contains(AiGanttChart.EDGE_ATTRIBUTE + "=\"" + AiGanttChart.START + "\" "
                                 + AiGanttChart.EVENT_LINK_ATTRIBUTE
                                 + "=\"?action=open-stream&amp;id=10&amp;recordNo=1\"")
                .contains(AiGanttChart.EDGE_ATTRIBUTE + "=\"" + AiGanttChart.END + "\" "
                          + AiGanttChart.EVENT_LINK_ATTRIBUTE + "=\"?action=open-stream&amp;id=12&amp;recordNo=2\"")
                .contains("ai-gantt-marker ai-gantt-c3\" " + AiGanttChart.SERIES_ATTRIBUTE + "=\"ai-gantt-c3\" "
                          + AiGanttChart.EVENT_LINK_ATTRIBUTE + "=\"?action=open-stream&amp;id=11&amp;recordNo=4\"");
        // A chart naming none has none.
        assertThat(AiGanttChart.svg(MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    logged on :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% events Logon-User | Logoff-User
                    Copy :milestone, 2026-11-23 11:00:00, 0d
                """))).doesNotContain(AiGanttChart.EVENT_LINK_ATTRIBUTE);
    }

    @Test
    void eachBarHasAStartAndAnEndMarkerNamingItsEventAndWhenItHappened() {
        final String svg = AiGanttChart.svg(MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    logged on :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% events Logon-User | Logoff-User
                    Chrome :2026-11-23 10:00:00, 2026-11-23 10:30:00
                """));

        assertThat(count(svg, "<path class=\"ai-gantt-edge")).isEqualTo(4);
        // Each of its bar's colour (asked for by the user, 2026-11-26), saying which end it is for its tooltip.
        assertThat(count(svg, "<path class=\"ai-gantt-edge ai-gantt-c1\"")).isEqualTo(2);
        assertThat(count(svg, "<path class=\"ai-gantt-edge ai-gantt-c2\"")).isEqualTo(2);
        assertThat(count(svg, AiGanttChart.EDGE_ATTRIBUTE + "=\"" + AiGanttChart.START + "\"")).isEqualTo(2);
        assertThat(count(svg, AiGanttChart.EDGE_ATTRIBUTE + "=\"" + AiGanttChart.END + "\"")).isEqualTo(2);
        assertThat(svg).doesNotContain("<title>");
        // A milestone is a marker of its own, with no edges.
        assertThat(count(AiGanttChart.svg(MermaidGanttParser.parse("gantt\n  m :milestone, 2026-11-23, 0d")),
                "<path class=\"ai-gantt-edge")).isZero();
        // An end past the span drawn isn't drawn.
        final long nine = MermaidGantt.wallClock(2026, 11, 23, 9, 0, 0, 0);
        final String zoomed = AiGanttChart.svg(MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    logged on :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% events Logon-User | Logoff-User
                """), new long[]{nine - HOUR, nine + HOUR}, AiGanttChart.WIDTH);
        assertThat(zoomed).contains(AiGanttChart.EDGE_ATTRIBUTE + "=\"" + AiGanttChart.START + "\"")
                .doesNotContain(AiGanttChart.EDGE_ATTRIBUTE + "=\"" + AiGanttChart.END + "\"");
    }

    @Test
    void aNamePickedOutHasItsBarsHighlightedAndTheOthersDimmedAndTheLegendSaysSo() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    Chrome :2026-11-23, 1d
                    Word :2026-11-24, 1d
                    Chrome :2026-11-25, 1d
                """);

        // Bars, markers and legend items say which name they are of, for a click to pick it out.
        final String plain = AiGanttChart.svg(gantt, null, AiGanttChart.WIDTH, null);
        assertThat(plain).contains("class=\"ai-gantt-bar ai-gantt-c1\" " + AiGanttChart.SERIES_ATTRIBUTE
                                   + "=\"ai-gantt-c1\"")
                .contains("<g class=\"ai-gantt-legend-item\" " + AiGanttChart.SERIES_ATTRIBUTE + "=\"ai-gantt-c2\" "
                          + "tabindex=\"0\" role=\"button\" aria-pressed=\"false\" aria-label=\"Pick out Word\">")
                .doesNotContain("ai-gantt--dimmed");

        final String picked = AiGanttChart.svg(gantt, null, AiGanttChart.WIDTH, "ai-gantt-c2");
        assertThat(count(picked, "<rect class=\"ai-gantt-bar ai-gantt-c1 ai-gantt--dimmed\"")).isEqualTo(2);
        assertThat(count(picked, "<rect class=\"ai-gantt-bar ai-gantt-c2\"")).isOne();
        assertThat(picked).contains(AiGanttChart.SERIES_ATTRIBUTE + "=\"ai-gantt-c2\" tabindex=\"0\" "
                                    + "role=\"button\" aria-pressed=\"true\"")
                .contains("class=\"ai-gantt-legend-item ai-gantt--dimmed\" " + AiGanttChart.SERIES_ATTRIBUTE
                          + "=\"ai-gantt-c1\"");
        // Picking it again, or the background, clears it.
        assertThat(AiGanttChart.toggled("ai-gantt-c2", "ai-gantt-c2")).isNull();
        assertThat(AiGanttChart.toggled("ai-gantt-c1", "ai-gantt-c2")).isEqualTo("ai-gantt-c2");
        assertThat(AiGanttChart.toggled(null, "ai-gantt-c2")).isEqualTo("ai-gantt-c2");
        assertThat(AiGanttChart.toggled("ai-gantt-c2", null)).isNull();
    }

    private static final String LEVELS = """
            gantt
                dateFormat YYYY-MM-DD HH:mm:ss
                section Finance proposal
                Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                %% level 1 |
                Real-estate sites :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                %% level 2 | a1
                Mail :m2, 2026-11-23 10:00:00, 2026-11-23 11:00:00
                %% level 2 | a1
                realestate.example :s3, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                %% level 3 | m1
                search.example :s4, 2026-11-23 09:25:00, 2026-11-23 09:35:00
                %% level 3 | m1
                Inbox :s5, 2026-11-23 10:05:00, 2026-11-23 10:15:00
                %% level 3 | m2
            """;

    @Test
    void eachTaskSaysWhichItIsForItsTooltipAndItsPlaceInTheHierarchy() {
        final MermaidGantt gantt = MermaidGanttParser.parse(LEVELS);

        final String svg = AiGanttChart.svg(gantt);

        // A group per task: its key in the chart drawn, and its id.
        assertThat(count(svg, "<g class=\"" + AiGanttChart.TASK_CLASS + "\"")).isEqualTo(6);
        assertThat(svg).contains("<g class=\"ai-gantt-task\" data-task=\"0.0\" data-task-id=\"a1\">",
                "<g class=\"ai-gantt-task\" data-task=\"0.5\" data-task-id=\"s5\">");
        assertThat(AiGanttChart.taskOf(gantt, "0.3").name()).isEqualTo("realestate.example");
        assertThat(AiGanttChart.taskOf(gantt, "0.6")).isNull();
        assertThat(AiGanttChart.taskOf(gantt, "1.0")).isNull();
        assertThat(AiGanttChart.taskOf(gantt, "x")).isNull();
        assertThat(AiGanttChart.taskOf(gantt, null)).isNull();
        // A task with no id has none.
        assertThat(AiGanttChart.svg(MermaidGanttParser.parse("gantt\n    t :2026-11-23, 1d\n")))
                .contains("<g class=\"ai-gantt-task\" data-task=\"0.0\">");
        // Every connector drawn, hidden: nothing in focus and the links not shown.
        assertThat(svg).doesNotContain(AiGanttChart.LINK_FOCUS_CLASS, AiGanttChart.LINKS_SHOWN_CLASS);
        assertThat(links(svg)).extracting(Link::ends).contains("m1 to a1");
    }

    @Test
    void theTaskInFocusHasItsParentAndChildrenOutlinedAndConnectedToItAndTheRestFaded() {
        final MermaidGantt gantt = MermaidGanttParser.parse(LEVELS);

        final String svg = AiGanttChart.svg(gantt, null, AiGanttChart.WIDTH, null, false, "m1");

        assertThat(svg).contains("<g class=\"ai-gantt-task " + AiGanttChart.CURRENT_CLASS + "\" data-task=\"0.1\"",
                // Its parent, and its two children.
                "<g class=\"ai-gantt-task " + AiGanttChart.RELATED_CLASS + "\" data-task=\"0.0\"",
                "<g class=\"ai-gantt-task " + AiGanttChart.RELATED_CLASS + "\" data-task=\"0.3\"",
                "<g class=\"ai-gantt-task " + AiGanttChart.RELATED_CLASS + "\" data-task=\"0.4\"",
                // Its sibling and its sibling's child.
                "<g class=\"ai-gantt-task " + AiGanttChart.FADED_CLASS + "\" data-task=\"0.2\"",
                "<g class=\"ai-gantt-task " + AiGanttChart.FADED_CLASS + "\" data-task=\"0.5\"");
        // A connector to its parent and from each child shown; the others drawn, hidden.
        assertThat(links(svg)).filteredOn(Link::focus).extracting(Link::ends)
                .containsExactly("m1 to a1", "s3 to m1", "s4 to m1");
        assertThat(links(svg)).hasSize(5);
        // Drawn over the lanes, never in the pointer's way (the CSS says so of the group).
        assertThat(svg).contains("<g class=\"ai-gantt-links\">");

        // A focus not drawn (a level hidden, or a zoom) changes nothing.
        assertThat(AiGanttChart.svg(gantt.atLevel(1), null, AiGanttChart.WIDTH, null, false, "m1"))
                .doesNotContain(AiGanttChart.CURRENT_CLASS, AiGanttChart.FADED_CLASS, AiGanttChart.LINK_CLASS);
        assertThat(AiGanttChart.svg(gantt, null, AiGanttChart.WIDTH, null, false, "nothing"))
                .doesNotContain(AiGanttChart.FADED_CLASS);
    }

    @Test
    void showingTheLinksDrawsEveryChildToParentConnectorOfTheLevelsDrawn() {
        final MermaidGantt gantt = MermaidGanttParser.parse(LEVELS);

        // Five children, each with its parent drawn: shown by a class on the SVG.
        final String all = AiGanttChart.svg(gantt, null, AiGanttChart.WIDTH, null, true, null);
        assertThat(links(all)).hasSize(5);
        assertThat(all).startsWith("<svg xmlns=\"http://www.w3.org/2000/svg\" class=\"ai-gantt-svg "
                                   + AiGanttChart.LINKS_SHOWN_CLASS + "\"");
        assertThat(all).doesNotContain(AiGanttChart.LINK_FOCUS_CLASS, AiGanttChart.FADED_CLASS);
        // At level 2, the two themes' links to the activity only.
        assertThat(links(AiGanttChart.svg(gantt.atLevel(2), null, AiGanttChart.WIDTH, null, true, null)))
                .hasSize(2);
        // With one in focus too, its own are picked out among them.
        final String both = AiGanttChart.svg(gantt, null, AiGanttChart.WIDTH, null, true, "m2");
        assertThat(links(both)).hasSize(5);
        assertThat(count(both, AiGanttChart.LINK_FOCUS_CLASS)).isEqualTo(2);
        // A chart without levels has none.
        assertThat(AiGanttChart.svg(MermaidGanttParser.parse("gantt\n    t :2026-11-23, 1d\n"), null,
                AiGanttChart.WIDTH, null, true, null)).doesNotContain(AiGanttChart.LINK_CLASS);
    }

    @Test
    void aConnectorRunsAtRightAnglesFromItsParentsNearerEdgeIntoTheChildsStart() {
        final Task child = task("c", 0, HOUR);
        final Task parent = task("p", 0, 2 * HOUR);
        final AiGanttChart.Box span = new AiGanttChart.Box(child, 300, 400, 54, false, 0, false);

        // The parent a row above: down from its bottom 10 pixels before the child's start to the child's row, then
        // across into its start, the line stopping where the arrowhead starts.
        final AiGanttChart.Box above = new AiGanttChart.Box(parent, 190, 500, 32, false, 0, false);
        assertThat(AiGanttChart.connector(span, above)).isEqualTo("M290,40 V54 H294");
        assertThat(AiGanttChart.arrowhead(span, above, 16, false)).isEqualTo("M300,54 L294,50.5 L294,57.5 Z");
        // Below it: up from its top.
        assertThat(AiGanttChart.connector(span, new AiGanttChart.Box(parent, 190, 500, 76, false, 0, false)))
                .isEqualTo("M290,68 V54 H294");
        // A child starting where its parent starts: along the gap above the child's row to before it.
        assertThat(AiGanttChart.connector(new AiGanttChart.Box(child, 200, 300, 54, false, 0, false),
                new AiGanttChart.Box(parent, 200, 500, 32, false, 0, false))).isEqualTo("M200,40 V43 H190 V54 H194");
        // A parent cut off by a zoom before the child's start: from where it ends.
        assertThat(AiGanttChart.connector(span, new AiGanttChart.Box(parent, 170, 250, 32, false, 0, false)))
                .isEqualTo("M250,40 V43 H290 V54 H294");
        // A marker's into its diamond's left point.
        final AiGanttChart.Box marker = new AiGanttChart.Box(child, 295, 305, 54, true, 0, false);
        assertThat(AiGanttChart.connector(marker, above)).isEqualTo("M285,40 V54 H289");
        // In the parent's row, after it: straight across.
        assertThat(AiGanttChart.connector(span, new AiGanttChart.Box(parent, 170, 250, 54, false, 0, false)))
                .isEqualTo("M250,54 H294");
        // A child cut off by a zoom at the plot's left, with no room before it: entered from above, 3 pixels in.
        final AiGanttChart.Box cut = new AiGanttChart.Box(child, 162, 400, 54, false, 0, false);
        final AiGanttChart.Box twoUp = new AiGanttChart.Box(parent, 162, 500, 10, false, 0, false);
        assertThat(AiGanttChart.connector(cut, twoUp)).isEqualTo("M165,18 V40");
        assertThat(AiGanttChart.arrowhead(cut, twoUp, 16, false)).isEqualTo("M165,46 L168.5,40 L161.5,40 Z");
        // Taller bars (a lane shown alone): from and to their edges.
        assertThat(AiGanttChart.connector(span, new AiGanttChart.Box(parent, 190, 500, 20, false, 0, false), 24))
                .isEqualTo("M290,32 V54 H294");
    }

    @Test
    void aMarkersConnectorToTheNextRunsAcrossThenDownToIt() {
        final Task task = task("m", 0, 0);
        final AiGanttChart.Box from = new AiGanttChart.Box(task, 295, 305, 54, true, 0, false);

        // In one row: straight across, the arrowhead pointing at the next.
        final AiGanttChart.Box beside = new AiGanttChart.Box(task, 335, 345, 54, true, 0, false);
        assertThat(AiGanttChart.chainConnector(from, beside, 16)).isEqualTo("M305,54 H329");
        assertThat(AiGanttChart.arrowhead(beside, from, 16, true)).isEqualTo("M335,54 L329,50.5 L329,57.5 Z");
        // A row below: across to over it, then down to its top point.
        final AiGanttChart.Box below = new AiGanttChart.Box(task, 335, 345, 76, true, 0, false);
        assertThat(AiGanttChart.chainConnector(from, below, 16)).isEqualTo("M305,54 H340 V65");
        assertThat(AiGanttChart.arrowhead(below, from, 16, true)).isEqualTo("M340,71 L343.5,65 L336.5,65 Z");
        // A row above, at the same time: straight up.
        assertThat(AiGanttChart.chainConnector(from, new AiGanttChart.Box(task, 295, 305, 32, true, 0, false), 16))
                .isEqualTo("M300,49 V43");
        // A row below, a moment later (overlapping it): down, along the gap above its row, then down to it.
        assertThat(AiGanttChart.chainConnector(from, new AiGanttChart.Box(task, 297, 307, 76, true, 0, false), 16))
                .isEqualTo("M300,59 V65 H302");
    }

    @Test
    void aParentsMarkersAreChainedInTimeOrderAndEachLinkIsTheColourOfWhatItLeadsTo() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section Desk
                    Run :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 |
                    Paste :milestone, e3, 2026-11-23 11:00:00, 0d
                    %% level 3 | a1
                    Copy :milestone, e1, 2026-11-23 09:30:00, 0d
                    %% level 3 | a1
                    Open :milestone, e2, 2026-11-23 10:15:00, 0d
                    %% level 3 | a1
                    Edit :s4, 2026-11-23 09:40:00, 2026-11-23 10:40:00
                    %% level 3 | a1
                    section Laptop
                    Run :a2, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 |
                    Save :milestone, e5, 2026-11-23 09:45:00, 0d
                    %% level 3 | a2
                """);

        for (final String scheme : List.of(AiGanttChart.BY_RELATION, AiGanttChart.BY_KIND)) {
            final String svg = AiGanttChart.svg(gantt, settings(3, null, true, null, scheme));
            final List<Link> links = links(svg);

            // The span to its parent; the first marker in time to it, each then to the next; one lane's markers
            // never chained to another's.
            assertThat(links).extracting(Link::ends, Link::chain).containsExactly(
                    tuple("s4 to a1", false),
                    tuple("e1 to a1", false),
                    tuple("e2 to a1", true),
                    tuple("e3 to a1", true),
                    tuple("e5 to a2", false));
            for (final Link link : links) {
                // Of its child's colour (and shade), as the child is drawn.
                assertThat(link.classes()).as(scheme + ": " + link.ends())
                        .startsWith(AiGanttChart.LINK_CLASS + " " + colourOf(svg, link.child()));
                // Right angles only, solid (no dash anywhere), with an arrowhead at its end.
                assertThat(link.line()).matches("M[0-9.]+,[0-9.]+( [HV][0-9.]+)+");
                assertThat(link.arrow()).matches("M[0-9.]+,[0-9.]+ L[0-9.]+,[0-9.]+ L[0-9.]+,[0-9.]+ Z");
            }
            assertThat(svg).doesNotContain("dasharray");
            // Each marker's link to the next from its right point (its diamond's centre and radius).
            assertThat(startX(links.get(2).line())).isEqualTo(markerX(svg, "e1") + 5);
            assertThat(startX(links.get(3).line())).isEqualTo(markerX(svg, "e2") + 5);
        }

        // The parent in focus: every link of its children, the chain's too; a marker in focus: the one to it.
        assertThat(links(AiGanttChart.svg(gantt, settings(3, null, false, "a1", AiGanttChart.BY_RELATION))))
                .filteredOn(Link::focus).extracting(Link::ends)
                .containsExactly("s4 to a1", "e1 to a1", "e2 to a1", "e3 to a1");
        assertThat(links(AiGanttChart.svg(gantt, settings(3, null, false, "e2", AiGanttChart.BY_RELATION))))
                .filteredOn(Link::focus).extracting(Link::ends).containsExactly("e2 to a1");
        // Dimmed with the rest where another series is picked out.
        final String picked = AiGanttChart.svg(gantt, new AiGanttChart.Settings(3, null, 1000, "ai-gantt-c8", true,
                null, AiGanttChart.BY_KIND, null));
        assertThat(links(picked)).allSatisfy(link -> assertThat(link.classes()).contains(AiGanttChart.DIMMED_CLASS));
    }

    @Test
    void aLegendItemCutShortKeepsItsWholeTextForItsTooltip() {
        final String name = "Reviewing the quarterly finance mail archive";
        final String svg = AiGanttChart.svg(MermaidGanttParser.parse("gantt\n    " + name + " :2026-11-23, 1d\n"
                                                                    + "    Word :2026-11-24, 1d\n"));

        final String legend = svg.substring(svg.indexOf("<g class=\"ai-gantt-legend\">"));
        assertThat(legend).contains(AiGanttChart.FULL_TEXT_ATTRIBUTE + "=\"" + name + "\">")
                .contains(">Reviewing the quarterly finan\u2026</text>");
        // One shown whole has none.
        assertThat(count(legend, AiGanttChart.FULL_TEXT_ATTRIBUTE)).isOne();
    }

    @Test
    void aTitlesNotesAreDrawnWholeInALineOfTheirOwnBelowIt() {
        // The headless chart review (2026-11-28): "(incomplet… (times in …)" cut mid-word at the title's end.
        assertThat(AiGanttChart.titleParts("P10001 spans by host (incomplete) (times in Australia/Sydney)"))
                .isEqualTo(new AiGanttChart.TitleParts("P10001 spans by host",
                        "Incomplete \u00b7 Times in Australia/Sydney"));
        // A title an older chart cut short in its note.
        assertThat(AiGanttChart.titleParts("P10001 spans by host+account (incomplet\u2026 (times in Australia/Sydney)"))
                .isEqualTo(new AiGanttChart.TitleParts("P10001 spans by host+account",
                        "Incomplete \u00b7 Times in Australia/Sydney"));
        // A zone said with its offsets, in brackets of its own.
        assertThat(AiGanttChart.titleParts("Logons (times in Australia/Sydney (+10:00 to +11:00))").notes())
                .isEqualTo("Times in Australia/Sydney (+10:00 to +11:00)");
        // Brackets of the title's own aren't notes; nor is a title of notes alone split.
        assertThat(AiGanttChart.titleParts("Logons (Finance)")).isEqualTo(new AiGanttChart.TitleParts(
                "Logons (Finance)", null));
        assertThat(AiGanttChart.titleParts("Logons (Finance) (times in UTC)")).isEqualTo(new AiGanttChart.TitleParts(
                "Logons (Finance)", "Times in UTC"));
        assertThat(AiGanttChart.titleParts("(times in UTC)")).isEqualTo(new AiGanttChart.TitleParts(
                "(times in UTC)", null));
        assertThat(AiGanttChart.titleParts("Logons (times in UTC")).isEqualTo(new AiGanttChart.TitleParts(
                "Logons (times in UTC", null));

        final String svg = AiGanttChart.svg(MermaidGanttParser.parse("""
                gantt
                    title P10001 spans by host+account (incomplete) (times in Australia/Sydney)
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section host-1
                    Chrome :2026-11-23 09:00:00, 2026-11-23 09:30:00
                """));
        assertThat(svg).contains(">P10001 spans by host+account</text>")
                .contains(">Incomplete \u00b7 Times in Australia/Sydney</text>")
                .contains("aria-label=\"P10001 spans by host+account (incomplete) (times in Australia/Sydney)\"");
        // The plot starts below both lines.
        assertThat(svg).contains(AiGanttChart.PLOT_TOP_ATTRIBUTE + "=\"59\"");
        assertThat(AiGanttChart.svg(MermaidGanttParser.parse("gantt\n  title Logons\n  a :2026-11-23, 1d")))
                .contains(AiGanttChart.PLOT_TOP_ATTRIBUTE + "=\"38\"")
                .doesNotContain(AiGanttChart.TITLE_NOTE_CLASS);
    }

    @Test
    void aLaneLabelCutShortKeepsItsEndAndItsWholeNameForStroomsTooltip() {
        // The headless chart review (2026-11-28): three "sites/finance/Finance…" lanes looked the same.
        final String first = "sites/finance/Finance team/Q1 reports";
        final String second = "sites/finance/Finance team/Q2 reports";
        assertThat(AiGanttChart.laneLabel(first, 22)).isEqualTo("sites/fina\u2026/Q1 reports").hasSize(22);
        assertThat(AiGanttChart.laneLabel(second, 22)).isEqualTo("sites/fina\u2026/Q2 reports");
        assertThat(AiGanttChart.laneLabel("host-1", 22)).isEqualTo("host-1");
        assertThat(AiGanttChart.laneLabel("x".repeat(22), 22)).isEqualTo("x".repeat(22));
        // Never half a character of two code units.
        final String emoji = "aaaaaaaaa\uD83D\uDE00" + "b".repeat(30);
        assertThat(AiGanttChart.laneLabel(emoji, 22)).doesNotContain("\uD83D\u2026").startsWith("aaaaaaaaa\u2026");
        final String tail = "a".repeat(30) + "\uD83D\uDE00bbbbbbbbbb";
        assertThat(AiGanttChart.laneLabel(tail, 22)).endsWith("\u2026bbbbbbbbbb");

        final String svg = AiGanttChart.svg(MermaidGanttParser.parse("gantt\n    section " + first
                                                                    + "\n    a :2026-11-23, 1d\n    section host-1"
                                                                    + "\n    b :2026-11-23, 1d\n"));
        assertThat(svg).contains(AiGanttChart.FULL_TEXT_ATTRIBUTE + "=\"" + first
                                 + "\">sites/fina\u2026/Q1 reports</text>")
                .contains("\">host-1</text>")
                // Stroom's own tooltip, not the SVG's.
                .doesNotContain("<title>");
        final String lanes = svg.substring(0, svg.indexOf("<g class=\"ai-gantt-legend\">"));
        assertThat(count(lanes, AiGanttChart.FULL_TEXT_ATTRIBUTE)).isOne();
    }

    @Test
    void aMarkerAClickPinsHasNoLinkToOpenItsEventButABarsEndStillHas() {
        // Markers pin like bars (decided by the user, 2026-11-28): the marker's event a link in its pinned tooltip.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Finance :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% refs 10:1 | 10:9
                    %% level 1 |
                    Copy :milestone, s1, 2026-11-23 11:00:00, 0d
                    %% refs 11:4 |
                    %% level 2 | a1
                    Paste :milestone, 2026-11-23 11:30:00, 0d
                    %% refs 11:5 |
                    %% level 2 | a1
                """);
        final List<Task> tasks = gantt.getSections().getFirst().tasks();

        assertThat(AiGanttChart.pins(tasks.get(0), gantt)).isTrue();
        assertThat(AiGanttChart.pins(tasks.get(1), gantt)).isTrue();
        // Without an id, nothing to pin it by: it still opens its event.
        assertThat(AiGanttChart.pins(tasks.get(2), gantt)).isFalse();
        final String svg = AiGanttChart.svg(gantt, new AiGanttChart.Settings(2, null, AiGanttChart.WIDTH, null,
                false, null, AiGanttChart.BY_RELATION, null));
        assertThat(svg).doesNotContain("recordNo=4")
                .contains(AiGanttChart.EVENT_LINK_ATTRIBUTE + "=\"?action=open-stream&amp;id=11&amp;recordNo=5\"")
                .contains(AiGanttChart.EVENT_LINK_ATTRIBUTE + "=\"?action=open-stream&amp;id=10&amp;recordNo=1\"");
        // A chart without levels pins nothing: its markers open their events.
        assertThat(AiGanttChart.pins(MermaidGanttParser.parse("gantt\n  m :milestone, s1, 2026-11-23, 0d")
                .getSections().getFirst().tasks().getFirst(), MermaidGanttParser.parse("gantt\n  m :milestone, s1, "
                                                                                      + "2026-11-23, 0d"))).isFalse();
    }

    @Test
    void aFirstDayWithoutATickOfItsOwnHasItsDateEndingBeforeTheNextMidnight() {
        // The headless chart review (2026-11-28): a span from 20:03 had no date until the next midnight's.
        final String svg = AiGanttChart.svg(MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section ns-gw01
                    remote_session :2026-09-15 20:03:00, 2026-09-15 21:59:00
                    remote_session :2026-09-18 08:26:00, 2026-09-18 16:47:00
                """));
        final Matcher date = Pattern.compile("<text class=\"ai-gantt-tick ai-gantt-date\" x=\"([0-9.]+)\" y=\"[0-9]+\" "
                                             + "text-anchor=\"(start|end)\">([^<]*)</text>").matcher(svg);
        final List<String> dates = new ArrayList<>();
        while (date.find()) {
            dates.add(date.group(3) + "/" + date.group(2));
        }
        assertThat(dates).containsExactly("Tue 15 Sep 2026/end", "Wed 16 Sep 2026/start", "Thu 17 Sep 2026/start",
                "Fri 18 Sep 2026/start");
    }

    @Test
    void aTitlesRangeOfTimeAndZoneIsItsNoteBelowIt() {
        // Chat 197 (2026-11-29): the range and the zone's offset in place of "times in <zone>".
        assertThat(AiGanttChart.titleParts("qquigley activities (2026-10-23 00:00 \u2013 2026-10-31 00:00 (UTC))"))
                .isEqualTo(new AiGanttChart.TitleParts("qquigley activities",
                        "2026-10-23 00:00 \u2013 2026-10-31 00:00 (UTC)"));
        assertThat(AiGanttChart.titleParts("P1 spans (incomplete) (2026-10-02 00:00 \u2013 2026-10-08 00:00 (GMT "
                                           + "+10:00 / +11:00))").notes())
                .isEqualTo("Incomplete \u00b7 2026-10-02 00:00 \u2013 2026-10-08 00:00 (GMT +10:00 / +11:00)");
        assertThat(AiGanttChart.isRangeNote("2026-11-02 09:00 \u2013 2026-11-02 17:30 (GMT -05:00)")).isTrue();
        assertThat(AiGanttChart.isRangeNote("2026-11-02 09:00 to 2026-11-02 17:30 (UTC)")).isFalse();
        assertThat(AiGanttChart.isRangeNote("Finance")).isFalse();
        assertThat(AiGanttChart.titleParts("Logons (Finance)").notes()).isNull();
    }

    @Test
    void lanesOfDaysAreDrawnOnTheTimeOfDayEachBarInItsLanesDay() {
        // Chat 197's chart, lanes by day (2026-11-28): each day's bars were in its sixth of a week's axis.
        final MermaidGantt gantt = c197("c197-pieces.mmd");

        final String svg = AiGanttChart.svg(gantt, settings(1, null, false, null, AiGanttChart.BY_RELATION));

        assertThat(AiGanttChart.isDayLanes(gantt)).isTrue();
        assertThat(svg).contains("data-day-lanes=\"true\"", "data-from=\"0\"",
                "data-to=\"" + MermaidGantt.MILLIS_PER_DAY + "\"",
                "data-day=\"" + MermaidGantt.wallClock(2026, 10, 26, 0, 0, 0, 0) + "\"");
        // Monday's mailbox archive, 00:00 to 07:09: from the plot's left, over a quarter of its width (162 to 700).
        final String monday = group(svg, key(gantt, "a1_2"));
        assertThat(monday).contains(" x=\"162\" ");
        assertThat(barWidth(monday)).isGreaterThan(0.29 * 538);
        // The axis the time of day only: no dates, midnight to midnight, never 24:00.
        assertThat(svg).contains(">00:00</text>").doesNotContain(">24:00</text>", "ai-gantt-date");
        assertThat(AiGanttChart.dayStart("2026-10-25 Sun")).isEqualTo(MermaidGantt.wallClock(2026, 10, 25, 0, 0, 0,
                0));
        assertThat(AiGanttChart.dayStart("host-1")).isEqualTo(-1);
        assertThat(AiGanttChart.dayStart("2026-13-01")).isEqualTo(-1);
        assertThat(AiGanttChart.dayStart("2026-10-25x")).isEqualTo(-1);
    }

    @Test
    void lanesOfWeeksAreDrawnOnTheTimeOfTheWeekEachBarInItsWeeksLane() {
        // Chat 199 (2026-11-29): 30 days were a lane a day, too many for one chart; past a week the levels chart has
        // a lane a week, from its Monday.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section Week of 2026-10-05
                    Mail :w1, 2026-10-07 12:00:00, 2026-10-07 18:00:00
                    section Week of 2026-10-12
                    Build :w2, 2026-10-12 00:00:00, 2026-10-12 12:00:00
                """);

        final String svg = AiGanttChart.svg(gantt, settings(0, null, false, null, AiGanttChart.BY_RELATION));

        assertThat(AiGanttChart.isWeekLanes(gantt)).isTrue();
        assertThat(AiGanttChart.isDayLanes(gantt)).isFalse();
        final long origin = AiGanttChart.WEEK_ORIGIN;
        final long week = 7 * MermaidGantt.MILLIS_PER_DAY;
        assertThat(svg).contains("data-week-lanes=\"true\"", "data-day-lanes=\"false\"",
                "data-from=\"" + origin + "\"", "data-to=\"" + (origin + week) + "\"",
                "data-day=\"" + (MermaidGantt.wallClock(2026, 10, 5, 0, 0, 0, 0) - origin) + "\"");
        // Wednesday noon is two and a half days into the week, from the plot's left (162).
        final String mail = group(svg, AiGanttChart.taskKey(0, gantt.getSections().get(0),
                gantt.getSections().get(0).tasks().getFirst()));
        final Matcher x = Pattern.compile("<rect class=\"ai-gantt-bar [^>]* x=\"([0-9.]+)\"").matcher(mail);
        assertThat(x.find()).isTrue();
        final Matcher right = Pattern.compile(AiGanttChart.PLOT_RIGHT_ATTRIBUTE + "=\"([0-9.]+)\"").matcher(svg);
        assertThat(right.find()).isTrue();
        final double plotRight = Double.parseDouble(right.group(1));
        assertThat(Double.parseDouble(x.group(1))).isCloseTo(162 + (plotRight - 162) * 2.5 / 7,
                org.assertj.core.data.Offset.offset(1.0));
        // The next week's Monday from the plot's left.
        final String build = group(svg, AiGanttChart.taskKey(1, gantt.getSections().get(1),
                gantt.getSections().get(1).tasks().getFirst()));
        assertThat(build).contains(" x=\"162\" ");
        // Labelled by the Monday; the axis by the weekdays, never a date of 1970.
        assertThat(svg).contains(">Week of Mon 5 Oct</text>", ">Week of Mon 12 Oct</text>", ">Wed</text>")
                .doesNotContain("1970", "Jan");
        assertThat(AiGanttChart.weekStart("Week of 2026-10-05")).isEqualTo(MermaidGantt.wallClock(2026, 10, 5, 0,
                0, 0, 0));
        assertThat(AiGanttChart.weekStart("Week of 5 Oct")).isEqualTo(-1);
        assertThat(AiGanttChart.weekStart("2026-10-05")).isEqualTo(-1);
        assertThat(AiGanttChart.weekStart(null)).isEqualTo(-1);
    }

    @Test
    void aDaysOrAWeeksLaneIsLabelledByItsDateAsPeopleWriteIt() {
        assertThat(AiGanttChart.laneTitle("2026-10-28")).isEqualTo("Wed 28 Oct");
        assertThat(AiGanttChart.laneTitle("2026-10-28 Wed")).isEqualTo("Wed 28 Oct");
        assertThat(AiGanttChart.laneTitle("2026-11-02")).isEqualTo("Mon 2 Nov");
        assertThat(AiGanttChart.laneTitle("Week of 2026-10-05")).isEqualTo("Week of Mon 5 Oct");
        assertThat(AiGanttChart.laneTitle("ws-qquigley")).isEqualTo("ws-qquigley");
        assertThat(AiGanttChart.laneTitle("Week of next")).isEqualTo("Week of next");
        final String svg = AiGanttChart.svg(c197("c197-pieces.mmd"), settings(1, null, false, null,
                AiGanttChart.BY_RELATION));
        assertThat(svg).contains(">Mon 26 Oct</text>").doesNotContain(">2026-10-26</text>");
    }

    @Test
    void aSpanPastMidnightIsDrawnInEachDaysLaneItsEndsWhereTheyAre() {
        final MermaidGantt gantt = c197("c197-pieces.mmd");

        final String svg = AiGanttChart.svg(gantt, settings(3, null, false, null, AiGanttChart.BY_RELATION));

        // Outlook, Sunday 23:41 to Monday 07:09: its start in Sunday's lane, its end in Monday's.
        final String key = key(gantt, "s78");
        final List<String> groups = groups(svg, key);
        assertThat(groups).hasSize(2);
        assertThat(groups.get(0)).contains("data-edge=\"start\"").doesNotContain("data-edge=\"end\"");
        assertThat(groups.get(1)).contains("data-edge=\"end\"").doesNotContain("data-edge=\"start\"");
    }

    @Test
    void connectorsRunToThePieceOfTheActivityInTheChildsOwnLaneAndUp() {
        final MermaidGantt gantt = c197("c197-pieces.mmd");

        final String svg = AiGanttChart.svg(gantt, settings(3, null, true, null, AiGanttChart.BY_RELATION));

        final List<int[]> lanes = lanes(svg);
        int links = 0;
        final List<String> across = new ArrayList<>();
        for (final Link link : links(svg)) {
            if (link.chain() || !link.parent().matches("a\\d+(?:_\\d+)?")) {
                continue;
            }
            final double from = tipY(link.arrow());
            final double to = startY(link.line());
            // Each to its activity's piece of the child's day: in the same lane, and above it.
            if (laneOf(lanes, from) == laneOf(lanes, to)) {
                assertThat(to).as(link.ends()).isLessThan(from);
            } else {
                across.add(link.ends());
            }
            links++;
        }
        assertThat(links).isGreaterThan(30);
        // But a theme on a day its activity has no piece (m19, a Wednesday theme of Tuesday's activity), as its
        // data says.
        assertThat(across).containsExactly("m19 to a3");
    }

    @Test
    void aParentIsAboveItsChildrenAndEachFamilyInRowsOfItsOwn() {
        final Scale scale = new Scale(0, 10 * HOUR, 0, 1000);
        // Two activities at once, each with a span: today's packing by start put the second activity between the
        // first and its span (the user, 2026-11-28).
        final Task first = new Task("first", "a1", List.of(), 0, 4 * HOUR).withLevel(1, null);
        final Task second = new Task("second", "a2", List.of(), HOUR, 5 * HOUR).withLevel(1, null);
        final Task firstSpan = new Task("first span", "s1", List.of(), 0, 2 * HOUR).withLevel(3, "a1");
        final Task secondSpan = new Task("second span", "s2", List.of(), 2 * HOUR, 3 * HOUR).withLevel(3, "a2");
        final Task later = new Task("later", "a3", List.of(), 6 * HOUR, 7 * HOUR).withLevel(1, null);
        final Task laterSpan = new Task("later span", "s3", List.of(), 6 * HOUR, 7 * HOUR).withLevel(3, "a3");

        final List<List<Task>> rows = AiGanttChart.rows(List.of(secondSpan, firstSpan, second, first, laterSpan,
                later), scale);

        // The first family, then the second below it; the later family beside the first, sharing its rows.
        assertThat(rows).hasSize(4);
        assertThat(rows.get(0)).containsExactly(first, later);
        assertThat(rows.get(1)).containsExactly(firstSpan, laterSpan);
        assertThat(rows.get(2)).containsExactly(second);
        assertThat(rows.get(3)).containsExactly(secondSpan);
    }

    @Test
    void chat197sLanesKeepEveryParentAboveItsChildren() {
        final MermaidGantt gantt = c197("c197-pieces.mmd");

        for (int level = 2; level <= 3; level++) {
            final String svg = AiGanttChart.svg(gantt, settings(level, null, true, null, AiGanttChart.BY_RELATION));
            final List<int[]> lanes = lanes(svg);
            for (final Link link : links(svg)) {
                if (link.chain()) {
                    continue;
                }
                final double from = tipY(link.arrow());
                final double to = startY(link.line());
                if (laneOf(lanes, from) == laneOf(lanes, to)) {
                    assertThat(to).as("level " + level + ": " + link.ends()).isLessThan(from);
                }
            }
        }
    }

    @Test
    void pointingAtATaskChangesOnlyClassesSoEveryElementStaysAsDrawn() {
        // Each hover drew the whole chart again (chat 197, 2026-11-28): the element pointed at was replaced and its
        // tooltip anchored to one no longer shown.
        final MermaidGantt gantt = c197("c197-pieces.mmd");

        final String plain = AiGanttChart.svg(gantt, settings(3, null, false, null, AiGanttChart.BY_RELATION));
        final String focused = AiGanttChart.svg(gantt, settings(3, null, false, "a1_2", AiGanttChart.BY_RELATION));
        final String linked = AiGanttChart.svg(gantt, settings(3, null, true, null, AiGanttChart.BY_RELATION));
        final String picked = AiGanttChart.svg(gantt, new AiGanttChart.Settings(3, null, 1000, "ai-gantt-c1", false,
                null, AiGanttChart.BY_RELATION, null));

        // The same elements, in the same places: only their classes differ.
        assertThat(withoutClasses(focused)).isEqualTo(withoutClasses(plain));
        assertThat(withoutClasses(linked)).isEqualTo(withoutClasses(plain));
        assertThat(withoutClasses(picked)).isEqualTo(withoutClasses(plain));
        assertThat(focused).contains(AiGanttChart.CURRENT_CLASS, AiGanttChart.LINK_FOCUS_CLASS);
        // Which connectors are its: the browser's test, on each connector's ends.
        assertThat(AiGanttChart.isFocusLink("s5", "a1_2", "a1_2")).isTrue();
        assertThat(AiGanttChart.isFocusLink("a1_2", "x", "a1_2")).isTrue();
        assertThat(AiGanttChart.isFocusLink("s5", "m2", "a1_2")).isFalse();
        assertThat(AiGanttChart.isFocusLink("s5", "m2", null)).isFalse();
        assertThat(AiGanttChart.isDimmed("ai-gantt-c2", "ai-gantt-c1")).isTrue();
        assertThat(AiGanttChart.isDimmed("ai-gantt-c1", "ai-gantt-c1")).isFalse();
        assertThat(AiGanttChart.isDimmed("ai-gantt-c2", null)).isFalse();
    }

    @Test
    void byRelationEachSpanHasItsActivitysColourAtEveryLevelAndTheLegendIsTheActivities() {
        final MermaidGantt gantt = c197("c197-pieces.mmd");
        final Task mailbox = taskById(gantt, "a1_2");
        final Task outlook = taskById(gantt, "s5");
        final Task chrome = taskById(gantt, "s76");

        final String colour = AiGanttChart.seriesClass(mailbox, gantt, AiGanttChart.BY_RELATION);
        // A detail of the mailbox archive in its colour; one in no activity grey.
        assertThat(AiGanttChart.seriesClass(outlook, gantt, AiGanttChart.BY_RELATION)).isEqualTo(colour);
        assertThat(AiGanttChart.seriesClass(chrome, gantt, AiGanttChart.BY_RELATION)).isEqualTo("ai-gantt-other");
        final List<String> atOne = legend(AiGanttChart.svg(gantt, settings(1, null, false, null,
                AiGanttChart.BY_RELATION)));
        final List<String> atThree = legend(AiGanttChart.svg(gantt, settings(3, null, false, null,
                AiGanttChart.BY_RELATION)));
        assertThat(atOne).startsWith("Reviewing mailbox archive").doesNotContain("pull request", "inbox outlook");
        assertThat(atThree).startsWith(atOne.toArray(String[]::new));
        assertThat(colourIn(AiGanttChart.svg(gantt, settings(1, null, false, null, AiGanttChart.BY_RELATION)),
                key(gantt, "a1_2"))).isEqualTo(colourIn(AiGanttChart.svg(gantt, settings(3, null, false, null,
                AiGanttChart.BY_RELATION)), key(gantt, "a1_2"))).isEqualTo(colour);
    }

    @Test
    void aSpansLineCopiedWithoutItsLevelIsNeverAnActivity() {
        // Chat 197's answer ended with a span's line copied again without its comments: it was drawn as a level-1
        // activity, "Focus-Window · build-agent-07 - Terminal" in the activities' legend.
        final MermaidGantt gantt = c197("c197-block.mmd");

        final String svg = AiGanttChart.svg(gantt, settings(1, null, false, null, AiGanttChart.BY_RELATION));

        assertThat(legend(svg)).noneMatch(name -> name.startsWith("Focus-Window"));
        assertThat(svg).doesNotContain(">Focus-Window");
    }

    @Test
    void byKindEachSpanIsColouredByItsKindAndTheLegendIsTheKinds() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section host
                    Finance :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 | | activity
                    Sites :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                    %% level 2 | a1 | theme
                    Chrome :s1, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                    %% level 3 | m1 | focus session
                    Word :s2, 2026-11-23 10:10:00, 2026-11-23 10:20:00
                    %% level 3 | a1 | focus session
                """);

        final String byKind = AiGanttChart.svg(gantt, settings(3, null, false, null, AiGanttChart.BY_KIND));
        final String byRelation = AiGanttChart.svg(gantt, settings(3, null, false, null, AiGanttChart.BY_RELATION));

        assertThat(legend(byKind)).containsExactly("activity", "theme", "focus session");
        assertThat(legend(byRelation)).containsExactly("Finance");
        assertThat(AiGanttChart.seriesClass(taskById(gantt, "s2"), gantt, AiGanttChart.BY_KIND))
                .isEqualTo(AiGanttChart.seriesClass(taskById(gantt, "s1"), gantt, AiGanttChart.BY_KIND))
                .isEqualTo("ai-gantt-c3");
        // Its colours of every level: at the broadest, the activity keeps the first.
        assertThat(legend(AiGanttChart.svg(gantt, settings(1, null, false, null, AiGanttChart.BY_KIND))))
                .containsExactly("activity");
        // A chart without levels keeps its names' colours whatever the scheme.
        final MermaidGantt flat = MermaidGanttParser.parse("gantt\n    t :2026-11-23, 1d\n");
        assertThat(AiGanttChart.seriesClass(flat.getSections().getFirst().tasks().getFirst(), flat,
                AiGanttChart.BY_KIND)).isEqualTo("ai-gantt-c1");
        // Decided by the user 2026-11-29: themes, tasks, activities (and events, the markers), from the broadest.
        assertThat(AiGanttChart.levelName(1, 3)).isEqualTo("Themes");
        assertThat(AiGanttChart.levelName(2, 3)).isEqualTo("Tasks");
        assertThat(AiGanttChart.levelName(3, 3)).isEqualTo("Activities");
        assertThat(AiGanttChart.levelName(3, 4)).isEqualTo("Level 3");
    }

    @Test
    void byActionEachSpanIsColouredByWhatWasDoneIgnoringCaseTheCommonestFirst() {
        // Decided by the user 2026-11-29: a third scheme, by the events' action, at every level.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section host
                    Finance :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 | | theme
                    %% action Execute
                    Sites :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                    %% level 2 | a1 | task
                    %% action View
                    Chrome :s1, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                    %% level 3 | m1 | focus session
                    %% action view
                    Report :milestone, s2, 2026-11-23 09:30:00, 0d
                    %% level 3 | m1
                    %% action VIEW
                    Word :s3, 2026-11-23 10:10:00, 2026-11-23 10:20:00
                    %% level 3 | a1 | focus session
                    %% action Execute
                    Idle :s4, 2026-11-23 10:30:00, 2026-11-23 10:40:00
                    %% level 3 | a1
                """);

        // View four times (any case, its first spelling kept), Execute twice: View takes the first colour.
        assertThat(AiGanttChart.actions(gantt)).containsExactly("View", "Execute");
        assertThat(AiGanttChart.hasActions(gantt)).isTrue();
        assertThat(AiGanttChart.seriesClass(taskById(gantt, "m1"), gantt, AiGanttChart.BY_ACTION))
                .isEqualTo(AiGanttChart.seriesClass(taskById(gantt, "s1"), gantt, AiGanttChart.BY_ACTION))
                .isEqualTo(AiGanttChart.seriesClass(taskById(gantt, "s2"), gantt, AiGanttChart.BY_ACTION))
                .isEqualTo("ai-gantt-c1");
        assertThat(AiGanttChart.seriesClass(taskById(gantt, "a1"), gantt, AiGanttChart.BY_ACTION))
                .isEqualTo(AiGanttChart.seriesClass(taskById(gantt, "s3"), gantt, AiGanttChart.BY_ACTION))
                .isEqualTo("ai-gantt-c2");
        // A span of no action is grey, in the legend as the other actions.
        assertThat(AiGanttChart.seriesClass(taskById(gantt, "s4"), gantt, AiGanttChart.BY_ACTION))
                .isEqualTo("ai-gantt-other");
        final String finest = AiGanttChart.svg(gantt, settings(3, null, false, null, AiGanttChart.BY_ACTION));
        assertThat(legend(finest)).containsExactly("View", "Execute", AiGanttChart.OTHER_ACTIONS);
        // No shades of a parent's colour: a child is its own action's.
        assertThat(finest).doesNotContain(AiGanttChart.SHADE_CLASS);
        // At the broadest level, the theme's own action.
        assertThat(legend(AiGanttChart.svg(gantt, settings(1, null, false, null, AiGanttChart.BY_ACTION))))
                .containsExactly("Execute");
        // By relation, as before.
        assertThat(legend(AiGanttChart.svg(gantt, settings(3, null, false, null, AiGanttChart.BY_RELATION))))
                .containsExactly("Finance");
    }

    @Test
    void byActionTheActionsPastTheColoursAreGreyAsOtherActionsAndATieGoesToTheFirstSeen() {
        final StringBuilder text = new StringBuilder("gantt\n    dateFormat YYYY-MM-DD HH:mm:ss\n");
        for (int i = 0; i < 10; i++) {
            text.append("    t").append(i).append(" :s").append(i).append(", 2026-11-23 09:0").append(i)
                    .append(":00, 2026-11-23 09:0").append(i).append(":30\n    %% level 1 |\n    %% action Act")
                    .append(i).append('\n');
        }
        final MermaidGantt gantt = MermaidGanttParser.parse(text.toString());

        assertThat(AiGanttChart.actions(gantt)).startsWith("Act0", "Act1").hasSize(10);
        assertThat(AiGanttChart.seriesClass(taskById(gantt, "s0"), gantt, AiGanttChart.BY_ACTION))
                .isEqualTo("ai-gantt-c1");
        assertThat(AiGanttChart.seriesClass(taskById(gantt, "s7"), gantt, AiGanttChart.BY_ACTION))
                .isEqualTo("ai-gantt-c8");
        assertThat(AiGanttChart.seriesClass(taskById(gantt, "s8"), gantt, AiGanttChart.BY_ACTION))
                .isEqualTo("ai-gantt-other");
        assertThat(legend(AiGanttChart.svg(gantt, settings(1, null, false, null, AiGanttChart.BY_ACTION))))
                .hasSize(AiGanttChart.COLOURS + 1).endsWith(AiGanttChart.OTHER_ACTIONS);
    }

    @Test
    void aSchemeIsReadAsOneOfTheThreeAndAnOlderBlockHasNoActions() {
        assertThat(AiGanttChart.scheme("kind")).isEqualTo(AiGanttChart.BY_KIND);
        assertThat(AiGanttChart.scheme("action")).isEqualTo(AiGanttChart.BY_ACTION);
        assertThat(AiGanttChart.scheme("relation")).isEqualTo(AiGanttChart.BY_RELATION);
        assertThat(AiGanttChart.scheme(null)).isEqualTo(AiGanttChart.BY_RELATION);
        assertThat(AiGanttChart.scheme("bogus")).isEqualTo(AiGanttChart.BY_RELATION);
        final MermaidGantt old = MermaidGanttParser.parse("gantt\n    t :a1, 2026-11-23, 1d\n    %% level 1 |\n");
        assertThat(AiGanttChart.hasActions(old)).isFalse();
        assertThat(AiGanttChart.actions(old)).isEmpty();
    }

    @Test
    void levelsAreNamedByTheTierOfTheirBarsKindsSoNoTwoShareAName() {
        // A second level of runs alone read "Activities", as the third did: two "Activities" in the drop-down.
        final String levels = """
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-10-01
                    Review mail archive :a1, 2026-10-01 09:00:00, 2026-10-01 12:00:00
                    %% level 1 | | theme
                    Commands typed :r1, 2026-10-01 09:10:00, 2026-10-01 10:40:00
                    %% level 2 | a1 | run
                    Outlook :s1, 2026-10-01 09:12:00, 2026-10-01 09:40:00
                    %% level 3 | r1 | focus session
                """;
        final MermaidGantt gantt = AiMermaidCharts.parse(levels);
        assertThat(names(gantt, 3)).containsExactly("Themes", "Tasks", "Activities");

        // The same, its activities left out (too many bars): its runs still Tasks.
        final MermaidGantt withoutActivities = AiMermaidCharts.parse(levels.substring(0,
                levels.indexOf("    Outlook")));
        assertThat(names(withoutActivities, 2)).containsExactly("Themes", "Tasks");

        // A first level of periods and a minor part's marker: Themes, not Activities.
        final MermaidGantt periods = AiMermaidCharts.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-10-01
                    Logged on :pr1, 2026-10-01 09:00:00, 2026-10-01 12:00:00
                    %% level 1 | | period
                    Note :m1, 2026-10-01 09:30:00, 2026-10-01 09:30:00
                    %% level 1 | | minor part
                    Outlook :s1, 2026-10-01 09:12:00, 2026-10-01 09:40:00
                    %% level 2 | pr1 | pair
                """);
        assertThat(names(periods, 2)).containsExactly("Themes", "Activities");
    }

    @Test
    void levelsOfKindsMixedUnknownOrNamedTwiceAreNamedByTheirPlace() {
        // A user's table's kinds: no tier known, so by place.
        final MermaidGantt unknown = AiMermaidCharts.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-10-01
                    Shift :a1, 2026-10-01 09:00:00, 2026-10-01 12:00:00
                    %% level 1 | | shift
                    Call :s1, 2026-10-01 09:12:00, 2026-10-01 09:40:00
                    %% level 2 | a1 | phone call
                """);
        assertThat(names(unknown, 2)).containsExactly("Themes", "Activities");

        // Kinds of two tiers on one level: that level by place.
        final MermaidGantt mixed = AiMermaidCharts.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-10-01
                    Review :a1, 2026-10-01 09:00:00, 2026-10-01 12:00:00
                    %% level 1 | | theme
                    Run :r1, 2026-10-01 09:10:00, 2026-10-01 10:40:00
                    %% level 2 | a1 | run
                    Outlook :s1, 2026-10-01 09:12:00, 2026-10-01 09:40:00
                    %% level 2 | a1 | pair
                    Word :s2, 2026-10-01 09:12:00, 2026-10-01 09:40:00
                    %% level 3 | r1 | pair
                """);
        assertThat(names(mixed, 3)).containsExactly("Themes", "Tasks", "Activities");

        // Two levels of one tier: every level by place, never two of one name.
        final MermaidGantt twice = AiMermaidCharts.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-10-01
                    Review :a1, 2026-10-01 09:00:00, 2026-10-01 12:00:00
                    %% level 1 | | theme
                    Run :r1, 2026-10-01 09:10:00, 2026-10-01 10:40:00
                    %% level 2 | a1 | pair
                    Outlook :s1, 2026-10-01 09:12:00, 2026-10-01 09:40:00
                    %% level 3 | r1 | pair
                """);
        assertThat(names(twice, 3)).containsExactly("Themes", "Tasks", "Activities");
        assertThat(AiGanttChart.tierOf(null)).isNull();
        assertThat(AiGanttChart.tierOf(" key span ")).isEqualTo("Activities");
    }

    @Test
    void aChildContinuedPastMidnightIsPutUnderItsThemesPieceOfAnotherLabelButOneSeries() {
        // Per-piece labels (each piece of a theme labelled by its own children): matched by name, a child continued
        // into the next day's lane lost its theme's piece there, packed below another theme.
        final Scale scale = new Scale(0, 10 * HOUR, 0, 1000);
        final Task sunday = new Task("Reading mail.pst", "a1", List.of(), 0, 0).withLevel(1, null)
                .withSeries("Reviewing mailbox archive");
        final Task monday = new Task("Sending mail", "a1_2", List.of(), 0, 7 * HOUR).withLevel(1, null)
                .withSeries("Reviewing mailbox archive");
        final Task other = new Task("Browsing", "a2", List.of(), HOUR, 3 * HOUR).withLevel(1, null)
                .withSeries("Browsing");
        final Task child = new Task("Outlook", "s78", List.of(), 0, 7 * HOUR).withLevel(3, "a1");
        final List<AiGanttChart.Piece> pieces = List.of(
                new AiGanttChart.Piece(monday, "m", 0, 7 * HOUR, true, true, false),
                new AiGanttChart.Piece(other, "o", HOUR, 3 * HOUR, true, true, false),
                new AiGanttChart.Piece(child, "c", 0, 7 * HOUR, false, true, true));

        final List<List<AiGanttChart.Piece>> rows = AiGanttChart.packed(pieces, scale, task -> task == child
                ? sunday
                : null);

        assertThat(rows).extracting(row -> row.getFirst().task().id()).containsExactly("a1_2", "s78", "a2");
    }

    @Test
    void aChildPastMidnightOfAThemeInPiecesOfTheirOwnLabelsIsConnectedToItsParent() {
        final MermaidGantt gantt = AiMermaidCharts.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-10-25 Sun
                    Reading mail.pst :a1, 2026-10-25 23:00:00, 2026-10-26 00:00:00
                    %% level 1 | | theme
                    %% series Reviewing mailbox archive
                    Outlook :s78, 2026-10-25 23:10:00, 2026-10-26 07:00:00
                    %% level 3 | a1 | pair
                    section 2026-10-26 Mon
                    Sending mail :a1_2, 2026-10-26 00:00:00, 2026-10-26 07:00:00
                    %% level 1 | | theme
                    %% series Reviewing mailbox archive
                    Browsing :a2, 2026-10-26 01:00:00, 2026-10-26 03:00:00
                    %% level 1 | | theme
                    %% series Browsing
                """);

        final String svg = AiGanttChart.svg(gantt, settings(3, null, true, null, AiGanttChart.BY_RELATION));

        assertThat(links(svg)).extracting(Link::ends).contains("s78 to a1");
        // Monday: the child's piece in its theme's piece's family, above the other theme.
        final List<String> monday = groups(svg, key(gantt, "s78"));
        assertThat(monday).hasSize(2);
        assertThat(top(monday.get(1))).isLessThan(top(group(svg, key(gantt, "a2"))))
                .isGreaterThan(top(group(svg, key(gantt, "a1_2"))));
    }

    private static AiGanttChart.Settings settings(final int level,
                                                  final long[] view,
                                                  final boolean links,
                                                  final String focus,
                                                  final String scheme) {
        return new AiGanttChart.Settings(level, view, 1000, null, links, focus, scheme, null);
    }

    // Each level's name in the detail drop-down.
    private static List<String> names(final MermaidGantt gantt, final int levels) {
        final List<String> names = new ArrayList<>();
        for (int level = 1; level <= levels; level++) {
            names.add(AiGanttChart.levelName(level, levels, gantt));
        }
        return names;
    }

    // Where a task's group is drawn down the chart: its bar's top.
    private static double top(final String group) {
        final Matcher matcher = Pattern.compile("<rect[^>]* y=\"([0-9.]+)\"").matcher(group);
        assertThat(matcher.find()).as(group).isTrue();
        return Double.parseDouble(matcher.group(1));
    }

    private static MermaidGantt c197(final String resource) {
        try (InputStream in = TestAiGanttChart.class.getResourceAsStream(resource)) {
            return MermaidGanttParser.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Task taskById(final MermaidGantt gantt, final String id) {
        return gantt.getSections().stream().flatMap(section -> section.tasks().stream())
                .filter(task -> id.equals(task.id())).findFirst().orElseThrow();
    }

    // A task's key in the chart drawn whole.
    private static String key(final MermaidGantt gantt, final String id) {
        for (int i = 0; i < gantt.getSections().size(); i++) {
            final MermaidGantt.Section section = gantt.getSections().get(i);
            for (final Task task : section.tasks()) {
                if (id.equals(task.id())) {
                    return AiGanttChart.taskKey(i, section, task);
                }
            }
        }
        throw new AssertionError("no task " + id);
    }

    private static String group(final String svg, final String key) {
        return groups(svg, key).getFirst();
    }

    // Each group drawn of a task, by its key.
    private static List<String> groups(final String svg, final String key) {
        final List<String> groups = new ArrayList<>();
        int at = svg.indexOf(AiGanttChart.TASK_ATTRIBUTE + "=\"" + key + "\"");
        while (at >= 0) {
            groups.add(svg.substring(at, svg.indexOf("</g>", at)));
            at = svg.indexOf(AiGanttChart.TASK_ATTRIBUTE + "=\"" + key + "\"", at + 1);
        }
        assertThat(groups).as("the task " + key).isNotEmpty();
        return groups;
    }

    // A bar's x and width.
    private static double[] bar(final String group) {
        final Matcher bar = Pattern.compile("<rect class=\"ai-gantt-bar [^>]* x=\"([0-9.]+)\" y=\"[0-9]+\" "
                                            + "width=\"([0-9.]+)\"").matcher(group);
        assertThat(bar.find()).isTrue();
        return new double[]{Double.parseDouble(bar.group(1)), Double.parseDouble(bar.group(2))};
    }

    private static double barWidth(final String group) {
        final Matcher width = Pattern.compile("<rect class=\"ai-gantt-bar [^>]* width=\"([0-9.]+)\"").matcher(group);
        assertThat(width.find()).isTrue();
        return Double.parseDouble(width.group(1));
    }

    private static String colourIn(final String svg, final String key) {
        final Matcher series = Pattern.compile("data-series=\"([^\"]+)\"").matcher(group(svg, key));
        assertThat(series.find()).isTrue();
        return series.group(1);
    }

    // Each lane's top and bottom.
    private static List<int[]> lanes(final String svg) {
        final Matcher lane = Pattern.compile("<g class=\"ai-gantt-lane[^\"]*\" data-top=\"(\\d+)\" "
                                             + "data-bottom=\"(\\d+)\"").matcher(svg);
        final List<int[]> lanes = new ArrayList<>();
        while (lane.find()) {
            lanes.add(new int[]{Integer.parseInt(lane.group(1)), Integer.parseInt(lane.group(2))});
        }
        return lanes;
    }

    private static int laneOf(final List<int[]> lanes, final double y) {
        for (int i = 0; i < lanes.size(); i++) {
            if (y >= lanes.get(i)[0] && y < lanes.get(i)[1]) {
                return i;
            }
        }
        return -1;
    }

    private static String withoutClasses(final String svg) {
        return svg.replaceAll(" class=\"[^\"]*\"", "").replaceAll(" aria-pressed=\"[^\"]*\"", "");
    }

    private static List<String> legend(final String svg) {
        final Matcher text = Pattern.compile("<text class=\"ai-gantt-legend-text\"[^>]*>([^<]*)</text>")
                .matcher(svg);
        final List<String> names = new ArrayList<>();
        while (text.find()) {
            names.add(text.group(1).replace("\u2026", ""));
        }
        return names;
    }

    private static Task task(final String name, final long start, final long end) {
        return new Task(name, null, List.of(), start, end);
    }

    // The titles shown in bars.
    private static List<String> barLabels(final String svg) {
        final Matcher label = Pattern.compile("<text class=\"ai-gantt-bar-label\"[^>]*>([^<]*)</text>").matcher(svg);
        final List<String> labels = new ArrayList<>();
        while (label.find()) {
            labels.add(label.group(1));
        }
        return labels;
    }

    // Every connector drawn, in order.
    private static List<Link> links(final String svg) {
        final String attributes = "data-series=\"[^\"]*\" data-child=\"([^\"]*)\" data-parent=\"([^\"]*)\"";
        final Matcher matcher = Pattern.compile("<g class=\"(" + AiGanttChart.LINK_CLASS + " [^\"]*)\" " + attributes
                                                + "><path class=\"" + AiGanttChart.LINK_LINE_CLASS
                                                + "\" d=\"([^\"]*)\"/><path class=\"" + AiGanttChart.LINK_ARROW_CLASS
                                                + "\" d=\"([^\"]*)\"/></g>")
                .matcher(svg);
        final List<Link> links = new ArrayList<>();
        while (matcher.find()) {
            links.add(new Link(matcher.group(1), matcher.group(2), matcher.group(3), matcher.group(4),
                    matcher.group(5)));
        }
        assertThat(count(svg, "<g class=\"" + AiGanttChart.LINK_CLASS + " ")).isEqualTo(links.size());
        return links;
    }

    // A task's colour class (and shade) as its bar or marker is drawn.
    private static String colourOf(final String svg, final String id) {
        final Matcher matcher = Pattern.compile("data-task-id=\"" + id + "\"><(?:path class=\"ai-gantt-marker|rect "
                                                + "class=\"ai-gantt-bar) ((?:ai-gantt-c\\d|ai-gantt-other)"
                                                + "(?: ai-gantt-shade-\\d)?)").matcher(svg);
        assertThat(matcher.find()).as(id).isTrue();
        return matcher.group(1);
    }

    private static double startX(final String path) {
        return Double.parseDouble(path.substring(1, path.indexOf(',')));
    }

    private static double startY(final String path) {
        final int comma = path.indexOf(',');
        final int space = path.indexOf(' ', comma);
        return Double.parseDouble(path.substring(comma + 1, space < 0
                ? path.length()
                : space));
    }

    // The x of a marker's centre: its diamond's top point.
    private static double markerX(final String svg, final String id) {
        final Matcher matcher = Pattern.compile("data-task-id=\"" + id + "\"><path class=\"ai-gantt-marker[^>]* d=\""
                                                + "M([0-9.]+),").matcher(svg);
        assertThat(matcher.find()).as(id).isTrue();
        return Double.parseDouble(matcher.group(1));
    }

    private static double tipY(final String arrow) {
        return startY(arrow);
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


    // --------------------------------------------------------------------------------


    // A connector as drawn: its classes, its child's and parent's ids, its line and its arrowhead.
    private record Link(String classes, String child, String parent, String line, String arrow) {

        String ends() {
            return child + " to " + parent;
        }

        boolean chain() {
            return classes.contains(AiGanttChart.LINK_CHAIN_CLASS);
        }

        boolean focus() {
            return classes.contains(AiGanttChart.LINK_FOCUS_CLASS);
        }
    }
}
