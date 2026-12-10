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

import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.workspace.GanttCharts.Chart;
import stroom.ai.impl.tools.workspace.GanttCharts.Options;
import stroom.ai.impl.tools.workspace.GanttCharts.Row;
import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGantt.Ref;
import stroom.ai.shared.MermaidGantt.Section;
import stroom.ai.shared.MermaidGantt.Task;
import stroom.ai.shared.MermaidGanttParser;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// gantt_chart's writer: the same layout every time, every value from the data stripped of Mermaid's syntax,
/// folding that says what it did, times in the zone named in the title, and a block that always reads back.
class TestGanttCharts {

    private static final ToolTimeZone UTC = ToolTimeZone.UTC;
    private static final ToolTimeZone LONDON = new ToolTimeZone(ZoneId.of("Europe/London"),
            ToolTimeZone.Source.GIVEN, null);
    private static final ToolTimeZone CANBERRA = new ToolTimeZone(ZoneId.of("Australia/Canberra"),
            ToolTimeZone.Source.BROWSER, null);

    @Test
    void rowsWithLevelsKeepTheirIdsAndLabelsAndAreWrittenWithTheirLevelsForTheChat() {
        final List<Row> rows = new ArrayList<>();
        rows.add(new Row(ms("09:00"), ms("12:00"), "Finance proposal", "Finance proposal", null, null, 1, "a1",
                null));
        // Its next day's row: an id of its own.
        rows.add(new Row(ms("13:00"), ms("14:00"), "Finance proposal", "Finance proposal", null, null, 1, "a1",
                null));
        rows.add(new Row(ms("09:10"), ms("09:40"), "Real-estate sites", "Finance proposal", null, null, 2, "m1",
                "a1"));
        for (int i = 0; i < 12; i++) {
            final long at = ms("09:10") + i * 60_000L;
            rows.add(new Row(at, at + 30_000L, "site" + i + ".example", "Finance proposal", null, null, 3, "7:" + i,
                    "m1"));
        }

        final Chart chart = GanttCharts.write(rows, new Options("Levels", UTC, true, 8, 0, 3_600));

        final MermaidGantt gantt = MermaidGanttParser.parse(chart.mermaid());
        final List<Task> tasks = gantt.getSections().getFirst().tasks();
        assertThat(gantt.maxLevel()).isEqualTo(3);
        assertThat(tasks).extracting(Task::id).contains("a1", "a1_2", "m1", "t7_0", "t7_11");
        // Never merged, nor shown as Other, however many labels.
        assertThat(tasks).filteredOn(task -> task.level() == 3).hasSize(12)
                .allSatisfy(task -> assertThat(task.parent()).isEqualTo("m1"))
                .noneMatch(task -> GanttCharts.OTHER.equals(task.name()));
        assertThat(gantt.atLevel(1).taskCount()).isEqualTo(2);
        assertThat(chart.mermaid()).contains("%% level 2 | a1\n");
    }

    @Test
    void levelsWithOneMissingAreWrittenNumberedWithNoneMissing() {
        // A timeline with no tasks: its themes level 1, its activities level 3, which the chat's Detail drop-down
        // offered as Themes, an empty Tasks, and Activities.
        final List<Row> rows = List.of(
                new Row(ms("09:00"), ms("12:00"), "Finance proposal", "day", null, null, 1, "a1", null),
                new Row(ms("09:10"), ms("09:40"), "Word", "day", null, null, 3, "s1", "a1"),
                new Row(ms("10:00"), ms("10:30"), "Excel", "day", null, null, 3, "s2", "a1"));

        final Chart chart = GanttCharts.write(rows, new Options("Levels", UTC, true, 8, 0, 3_600));

        final MermaidGantt gantt = MermaidGanttParser.parse(chart.mermaid());
        assertThat(gantt.maxLevel()).isEqualTo(2);
        assertThat(gantt.getSections().getFirst().tasks()).extracting(Task::id, Task::level, Task::parent)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("a1", 1, null),
                        org.assertj.core.groups.Tuple.tuple("s1", 2, "a1"),
                        org.assertj.core.groups.Tuple.tuple("s2", 2, "a1"));
    }

    @Test
    void rowsAreWrittenAsBarsAndMarkersInASectionPerLaneWithTheZoneInTheTitle() {
        final Chart chart = GanttCharts.write(List.of(
                row("2026-11-23T09:00:00Z", "2026-11-23T09:30:00Z", "Chrome", "host-1"),
                row("2026-11-23T09:40:00Z", null, "File copy", "host-1"),
                row("2026-11-23T09:10:00Z", "2026-11-23T09:20:00Z", "Word", "host-2")),
                options("Activity of alice", UTC, true));

        assertThat(chart.mermaid()).isEqualTo("""
                gantt
                    title Activity of alice (2026-11-23 09:00 – 2026-11-23 09:40 (UTC))
                    dateFormat YYYY-MM-DD HH:mm:ss
                    axisFormat %H:%M
                    section host-1
                    Chrome :2026-11-23 09:00:00, 2026-11-23 09:30:00
                    File copy :milestone, 2026-11-23 09:40:00, 0d
                    section host-2
                    Word :2026-11-23 09:10:00, 2026-11-23 09:20:00
                """);
        assertThat(chart.bars()).isEqualTo(2);
        assertThat(chart.markers()).isEqualTo(1);
        assertThat(chart.sections()).isEqualTo(2);
        assertThat(chart.folded()).isEmpty();
    }

    @Test
    void timesAreWrittenInTheZoneNamedInTheTitleAcrossAChangeOfClocks() {
        // Canberra's clocks went forward at 02:00 local time on 2026-10-04 (16:00 UTC the day before).
        final Chart chart = GanttCharts.write(List.of(
                row("2026-10-03T15:30:00Z", "2026-10-03T16:30:00Z", "Night shift", null)),
                options(null, CANBERRA, false));

        assertThat(chart.mermaid())
                .contains("title Timeline (2026-10-04 01:30 – 2026-10-04 03:30 (GMT +10:00 / "
                          + "+11:00))")
                .contains("section 2026-10-04 Sun")
                .contains("Night shift :2026-10-04 01:30:00, 2026-10-04 03:30:00");
        // An offset zone: its offset (chat 197, 2026-11-29: the range and the zone as an offset, in place of "times
        // in <zone>").
        final ToolTimeZone offset = new ToolTimeZone(ZoneId.of("+05:30"), ToolTimeZone.Source.GIVEN, null);
        assertThat(GanttCharts.write(List.of(row("2026-11-23T00:00:00Z", "2026-11-23T01:00:00Z", "a", null)),
                options(null, offset, false)).mermaid())
                .contains("title Timeline (2026-11-23 05:30 – 2026-11-23 06:30 (GMT +05:30))")
                .contains("a :2026-11-23 05:30:00, 2026-11-23 06:30:00");
    }

    @Test
    void aChartAcrossAChangeOfClocksCarriesEachTasksOffsets() {
        // Decided by the user 2026-11-30: a wall-clock time alone doesn't say its offset across a change of clocks
        // (02:00 to 03:00 is repeated in Sydney on 2026-04-05), so each task carries its start's and end's. Sydney's
        // clocks went back at 03:00 on 2026-04-05 (16:00 UTC the day before) and forward at 02:00 on 2026-10-04
        // (16:00 UTC the day before).
        final ToolTimeZone sydney = new ToolTimeZone(ZoneId.of("Australia/Sydney"), ToolTimeZone.Source.GIVEN, null);
        final Chart chart = GanttCharts.write(List.of(
                row("2026-04-04T14:00:00Z", "2026-04-04T14:30:00Z", "April before", "h"),
                row("2026-04-04T15:30:00Z", "2026-04-04T16:45:00Z", "April spanning", "h"),
                new Row(Instant.parse("2026-04-04T16:10:00Z").toEpochMilli(), null, "April marker", "h"),
                row("2026-04-04T17:00:00Z", "2026-04-04T17:30:00Z", "April after", "h"),
                row("2026-10-03T15:00:00Z", "2026-10-03T15:30:00Z", "October before", "h"),
                row("2026-10-03T15:30:00Z", "2026-10-03T16:30:00Z", "October spanning", "h"),
                row("2026-10-03T17:00:00Z", "2026-10-03T17:30:00Z", "October after", "h")),
                options(null, sydney, true));

        assertThat(chart.mermaid())
                .contains("(GMT +11:00 / +10:00 / +11:00))\n")
                .contains("""
                            April before :2026-04-05 01:00:00, 2026-04-05 01:30:00
                            %% offset +11:00
                        """)
                .contains("""
                            April spanning :2026-04-05 02:30:00, 2026-04-05 02:45:00
                            %% offset +11:00 +10:00
                        """)
                .contains("""
                            April marker :milestone, 2026-04-05 02:10:00, 0d
                            %% offset +10:00
                        """)
                .contains("""
                            April after :2026-04-05 03:00:00, 2026-04-05 03:30:00
                            %% offset +10:00
                        """)
                .contains("""
                            October before :2026-10-04 01:00:00, 2026-10-04 01:30:00
                            %% offset +10:00
                        """)
                .contains("""
                            October spanning :2026-10-04 01:30:00, 2026-10-04 03:30:00
                            %% offset +10:00 +11:00
                        """)
                .contains("""
                            October after :2026-10-04 04:00:00, 2026-10-04 04:30:00
                            %% offset +11:00
                        """);
        // Read back with them, each task's times then exact in UTC.
        final List<Task> tasks = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks();
        assertThat(tasks).extracting(Task::startOffset, Task::endOffset).containsExactly(
                tuple("+11:00", "+11:00"), tuple("+11:00", "+10:00"), tuple("+10:00", "+10:00"),
                tuple("+10:00", "+10:00"), tuple("+10:00", "+10:00"), tuple("+10:00", "+11:00"),
                tuple("+11:00", "+11:00"));
    }

    @Test
    void aChartOfOneOffsetCarriesNoneOfItsTasks() {
        // Said once, in its title: no line a task more.
        final ToolTimeZone sydney = new ToolTimeZone(ZoneId.of("Australia/Sydney"), ToolTimeZone.Source.GIVEN, null);
        assertThat(GanttCharts.write(List.of(row("2026-11-23T00:00:00Z", "2026-11-23T01:00:00Z", "a", "h")),
                options(null, sydney, true)).mermaid()).contains("(GMT +11:00))").doesNotContain("%% offset");
        assertThat(GanttCharts.write(List.of(row("2026-04-04T15:30:00Z", "2026-04-04T16:30:00Z", "a", "h")),
                options(null, UTC, true)).mermaid()).doesNotContain("%% offset");
        // A range of one offset but a task in another (a range given): its offsets are carried.
        assertThat(GanttCharts.write(List.of(row("2026-04-04T17:00:00Z", "2026-04-04T17:30:00Z", "a", "h")),
                new Options(null, sydney, true, GanttCharts.MAX_TOP, 0, 0,
                        Instant.parse("2026-04-04T10:00:00Z").toEpochMilli(),
                        Instant.parse("2026-04-04T15:00:00Z").toEpochMilli())).mermaid())
                .contains("(GMT +11:00))").contains("%% offset +10:00\n");
    }

    @Test
    void aBarWhoseWallClockTimesAreTheSameAcrossAChangeOfClocksReadsBackAsABarWithBothOffsets() {
        // 02:30 +11:00 to 02:30 +10:00: an hour long, its offsets saying so, so read back as a bar, not a marker
        // (decided by the user 2026-11-30: a bar whose end is after its start by UTC is one however its times read).
        final ToolTimeZone sydney = new ToolTimeZone(ZoneId.of("Australia/Sydney"), ToolTimeZone.Source.GIVEN, null);
        final Chart chart = GanttCharts.write(List.of(
                row("2026-04-04T15:30:00Z", "2026-04-04T16:30:00Z", "a", "h")), options(null, sydney, true));
        assertThat(chart.mermaid()).contains("""
                    a :2026-04-05 02:30:00, 2026-04-05 02:30:00
                    %% offset +11:00 +10:00
                """);
        final Task task = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks().getFirst();
        assertThat(task.isMarker()).isFalse();
        assertThat(task.length()).isEqualTo(3_600_000L);
    }

    @Test
    void aBarWhoseEndReadsEarlierOnTheClockThanItsStartAcrossAChangeOfClocksIsWrittenAndReadsBack() {
        // 02:45 +11:00 to 02:30 +10:00 as Sydney's clocks go back (03:00 +11:00 to 02:00 +10:00 on 2026-04-05): 45
        // minutes long, though its end reads 15 minutes before its start on the clock. Its offsets make it exact.
        final ToolTimeZone sydney = new ToolTimeZone(ZoneId.of("Australia/Sydney"), ToolTimeZone.Source.GIVEN, null);
        final Chart chart = GanttCharts.write(List.of(
                row("2026-04-04T15:45:00Z", "2026-04-04T16:30:00Z", "a", "h")), options(null, sydney, true));
        assertThat(chart.mermaid()).contains("""
                    a :2026-04-05 02:45:00, 2026-04-05 02:30:00
                    %% offset +11:00 +10:00
                """);
        assertThat(chart.bars()).isEqualTo(1);
        final Task task = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks().getFirst();
        assertThat(task.isMarker()).isFalse();
        assertThat(task.startOffset()).isEqualTo("+11:00");
        assertThat(task.endOffset()).isEqualTo("+10:00");
        assertThat(task.length()).isEqualTo(45 * 60_000L);
    }

    @Test
    void aTitleCutShortKeepsItsIncompleteNoteWhole() {
        final String range = "(2026-11-23 09:00 – 2026-11-23 10:00 (UTC))";
        // As activity_timeline gives it: 41 characters with its note, so the note was cut mid-word ("(incomplet…",
        // the headless chart review, 2026-11-28); the title is cut, its notes kept whole after it.
        final String given = "P10001 spans by host+account" + GanttChartTool.INCOMPLETE_NOTE;
        assertThat(GanttCharts.write(List.of(row("2026-11-23T09:00:00Z", "2026-11-23T10:00:00Z", "a", "x")),
                options(given, UTC, true)).mermaid())
                .contains("title P10001 spans by host+account (incomplete) " + range + "\n");
        final String longer = "P10001 spans by host+account and application and window";
        assertThat(GanttCharts.write(List.of(row("2026-11-23T09:00:00Z", "2026-11-23T10:00:00Z", "a", "x")),
                options(longer + GanttChartTool.INCOMPLETE_NOTE, UTC, true)).mermaid())
                .contains("title " + GanttCharts.cleanTitle(longer) + " (incomplete) " + range + "\n")
                .contains("title P10001 spans by host+account and applic\u2026 (incomplete)");
        // A title without the note is cut as any value from the data.
        assertThat(GanttCharts.write(List.of(row("2026-11-23T09:00:00Z", "2026-11-23T10:00:00Z", "a", "x")),
                options("x".repeat(60) + " (incomplete data)", UTC, true)).mermaid())
                .contains("title " + "x".repeat(GanttCharts.MAX_LABEL_CHARS - 1) + "\u2026 " + range + "\n");
    }

    @Test
    void withoutALaneEachDayInTheZoneIsASection() {
        final Chart chart = GanttCharts.write(List.of(
                row("2026-11-22T23:30:00Z", "2026-11-22T23:50:00Z", "Late", null),
                row("2026-11-23T00:10:00Z", "2026-11-23T00:40:00Z", "Early", null)),
                options(null, LONDON, false));

        assertThat(sectionNames(chart)).containsExactly("2026-11-22 Sun", "2026-11-23 Mon");
        assertThat(chart.mermaid()).contains("axisFormat %H:%M");
    }

    @Test
    void valuesFromTheDataAreStrippedOfMermaidSyntax() {
        final Chart chart = GanttCharts.write(List.of(
                row("2026-11-23T09:00:00Z", "2026-11-23T10:00:00Z",
                        "evil :2026-01-01, 1d\nclick x call alert(1); %%{init: {\"theme\":\"dark\"}}%% #35; <b>'q'`",
                        "lane: one;\r\nsection two # three"),
                row("2026-11-23T09:00:00Z", "2026-11-23T10:00:00Z", "click me", "click lane"),
                row("2026-11-23T09:00:00Z", "2026-11-23T10:00:00Z", "2026-11-23 report", "x"),
                row("2026-11-23T09:00:00Z", "2026-11-23T10:00:00Z", " \t ", "y"),
                row("2026-11-23T09:00:00Z", "2026-11-23T10:00:00Z", "a\u2028b\u0000c", "z")),
                new Options("Title: with # and ; and %%", UTC, true, 8, 0, 0));

        final String text = chart.mermaid();
        for (final String line : text.split("\n")) {
            final String body = line.strip();
            if (body.startsWith("title ") || body.startsWith("section ")) {
                // The title's own text: the range note after it is the tools' own, its times with colons.
                final int note = body.indexOf(" (2026-");
                assertThat(note < 0
                        ? body
                        : body.substring(0, note))
                        .doesNotContain(":", ";", "#", "%", "\"", "'", "`", "<", ">", "{", "}");
            } else if (body.startsWith("%% name ")) {
                // A cut name's whole text: a comment, which may hold `:` and `,`, but no other syntax.
                assertThat(body.substring("%% name ".length()))
                        .doesNotContain(";", "#", "%", "\"", "'", "`", "<", ">", "{", "}");
            } else if (!body.startsWith("axisFormat") && !body.startsWith("dateFormat") && !body.equals("gantt")) {
                // A task: its name has no syntax, its data only the times.
                final String name = body.substring(0, body.indexOf(" :"));
                assertThat(name).doesNotContain(":", ";", "#", "%", "\"", "'", "`", "<", ">", "{", "}", ",");
                assertThat(MermaidGanttParser.startsLikeAStatement(name)).isFalse();
            }
        }
        assertThat(text)
                .doesNotContain("\r", "\u2028", "\u0000")
                .contains("title Title with and and (2026-11-23 09:00 – 2026-11-23 10:00 (UTC))")
                .contains("section lane one section two three")
                .contains("\u00b7 click me :")
                .contains("section click lane")
                .contains("\u00b7 2026-11-23 report :")
                .contains(GanttCharts.NONE + " :")
                .contains("a b c :");
        // Cut to the longest a label is written.
        assertThat(GanttCharts.clean("x".repeat(100))).hasSize(GanttCharts.MAX_LABEL_CHARS).contains("\u2026");
        assertThat(MermaidGanttParser.parse(text).taskCount()).isEqualTo(5);
    }

    /// A path from the data keeps its backslashes, in a label and in a comment: Mermaid doesn't read them as syntax.
    @Test
    void backslashesInValuesAreKept() {
        assertThat(GanttCharts.clean("\\\\fs01\\finance\\Board report.docx"))
                .isEqualTo("\\\\fs01\\finance\\Board report.docx");
        assertThat(GanttCharts.clean("C:\\Users\\pat")).isEqualTo("C\\Users\\pat");
        assertThat(GanttCharts.aboutText("C:\\Users | x", 100)).isEqualTo("C:\\Users x");
    }

    @Test
    void consecutiveBarsOfOneLabelInALaneAreMergedAndShortOnesLeftOutSayingSo() {
        final Chart chart = GanttCharts.write(List.of(
                // Three of Chrome a minute apart: one bar.
                row("2026-11-23T09:00:00Z", "2026-11-23T09:10:00Z", "Chrome", "h"),
                row("2026-11-23T09:11:00Z", "2026-11-23T09:20:00Z", "Chrome", "h"),
                row("2026-11-23T09:21:00Z", "2026-11-23T09:30:00Z", "Chrome", "h"),
                // Word between: Chrome after it is a bar of its own.
                row("2026-11-23T09:31:00Z", "2026-11-23T09:40:00Z", "Word", "h"),
                row("2026-11-23T09:41:00Z", "2026-11-23T09:50:00Z", "Chrome", "h"),
                // Twenty seconds of Excel, under the minute.
                row("2026-11-23T10:00:00Z", "2026-11-23T10:00:20Z", "Excel", "h"),
                // Chrome an hour later: too far to merge.
                row("2026-11-23T11:00:00Z", "2026-11-23T11:10:00Z", "Chrome", "h")),
                new Options(null, UTC, true, 8, 60, 300));

        assertThat(chart.mermaid()).contains("""
                    Chrome :2026-11-23 09:00:00, 2026-11-23 09:30:00
                    Word :2026-11-23 09:31:00, 2026-11-23 09:40:00
                    Chrome :2026-11-23 09:41:00, 2026-11-23 09:50:00
                    Chrome :2026-11-23 11:00:00, 2026-11-23 11:10:00
                """).doesNotContain("Excel");
        assertThat(chart.folded()).containsExactly(
                "Merged 2 bar(s) into the bar before of the same label in the same lane (gaps of up to 5 min).",
                "Left out 1 bar(s) shorter than 1 min.");
    }

    @Test
    void barsShownAsOtherAreNeverMergedEachKeepingItsOwnTime() {
        // The headless checks of 2026-11-29: labels past the top ones, side by side as Other, merged into one bar
        // hiding where each was (e.g. "Other 09:28-16:47" over a lane's day).
        final Chart chart = GanttCharts.write(List.of(
                row("2026-11-23T09:00:00Z", "2026-11-23T10:00:00Z", "Chrome", "h"),
                row("2026-11-23T10:01:00Z", "2026-11-23T10:10:00Z", "Word", "h"),
                row("2026-11-23T10:11:00Z", "2026-11-23T10:20:00Z", "Excel", "h")),
                new Options(null, UTC, true, 1, 60, 300));

        assertThat(chart.mermaid()).contains("""
                    Chrome :2026-11-23 09:00:00, 2026-11-23 10:00:00
                    Other :2026-11-23 10:01:00, 2026-11-23 10:10:00
                    Other :2026-11-23 10:11:00, 2026-11-23 10:20:00
                """);
        assertThat(chart.folded()).noneMatch(said -> said.startsWith("Merged"));
    }

    @Test
    void aLongLabelIsCutFromTheMiddleKeepingItsCountOfEventsWhole() {
        // The headless checks of 2026-11-29: cut at its end, a span's label lost its count and the end telling it
        // apart ("CONNECT/GET jobs.seek-like.example (4 e…").
        final String label = "CONNECT/GET careers.jobs.seek-like.example (4 events)";
        final String cut = GanttCharts.clean(label);
        assertThat(cut).hasSize(GanttCharts.MAX_LABEL_CHARS)
                .isEqualTo("CONNECT/GET ca\u2026k-like.example (4 events)")
                .contains("\u2026");
        assertThat(GanttCharts.clean("View a very long report name, its year at the end: 2027 (1 event)"))
                .hasSize(GanttCharts.MAX_LABEL_CHARS).startsWith("View a very").endsWith("2027 (1 event)");
        // Without a count, its start and end kept.
        assertThat(GanttCharts.clean("\\\\fs01\\finance\\board\\2026\\Q3\\Board report final.docx"))
                .hasSize(GanttCharts.MAX_LABEL_CHARS).startsWith("\\\\fs01\\finance").endsWith("final.docx")
                .contains("\u2026");
        // A count with too little room beside it: the whole cut from the middle.
        assertThat(GanttCharts.clean("x".repeat(10) + " (" + "9".repeat(35) + " events)"))
                .hasSize(GanttCharts.MAX_LABEL_CHARS).startsWith("xxxxxxxxxx (99").endsWith("9 events)");
        // Short ones as they are.
        assertThat(GanttCharts.clean("View report (2 events)")).isEqualTo("View report (2 events)");
    }

    @Test
    void labelsDifferingOnlyInTheirCountsOfEventsAreKeptAsOne() {
        // The headless checks of 2026-11-29: "Network invoices.corp.example (2 events)" and "(4 events)" counted
        // as two labels, so more bars were shown as Other.
        final List<Row> rows = new ArrayList<>();
        rows.add(new Row(hour(1), hour(1) + 10 * 60_000L, "Network invoices.corp.example (2 events)", "h"));
        rows.add(new Row(hour(2), hour(2) + 10 * 60_000L, "Network invoices.corp.example (4 events)", "h"));
        rows.add(new Row(hour(3), hour(3) + 15 * 60_000L, "View report (1 event)", "h"));
        rows.add(new Row(hour(4), hour(4) + 5 * 60_000L, "Print (1 event)", "h"));

        final Chart chart = GanttCharts.write(rows, new Options(null, UTC, true, 2, 0, 0));

        // Their 20 minutes together keep them, each with its own count, beside the 15 of the next.
        assertThat(taskNames(chart)).containsExactly("Network invoices.corp.example (2 events)",
                "Network invoices.corp.example (4 events)", "View report (1 event)", "Other");
        assertThat(chart.folded()).containsExactly("Kept 2 label(s) (those with the most time, and of markers the "
                                                   + "most rows); the other 1 (Print) are shown as Other.");
    }

    @Test
    void aThemesPiecesEachLabelledByItsOwnAreKeptAsOneLabelOfTheirSeries() {
        // Decided by the user 2026-11-29: a theme drawn in 5 pieces, each labelled by its own children, took 5 of
        // the top labels (85 of 100 bars shown as Other in the unnamed run); its series keeps them as one, each
        // bar with its own label, and names it for the chat to colour them as one.
        final List<Row> rows = new ArrayList<>();
        for (int n = 1; n <= 5; n++) {
            rows.add(new Row(hour(n), hour(n) + 10 * 60_000L, "Piece " + n + " (" + n + " events)", "h", null,
                    null, 1, "a1" + (n == 1
                    ? ""
                    : "_" + n), null).withSeries("Browse and build +3"));
        }
        rows.add(new Row(hour(6), hour(6) + 15 * 60_000L, "Read mail", "h", null, null, 1, "a2", null));
        rows.add(new Row(hour(7), hour(7) + 12 * 60_000L, "Plan sprint", "h", null, null, 1, "a3", null));
        rows.add(new Row(hour(8), hour(8) + 5 * 60_000L, "Print", "h", null, null, 1, "a4", null)
                .withSeries("Print things"));

        final Chart chart = GanttCharts.write(rows, new Options(null, UTC, true, 3, 0, 0));

        assertThat(taskNames(chart)).containsExactly("Piece 1 (1 events)", "Piece 2 (2 events)",
                "Piece 3 (3 events)", "Piece 4 (4 events)", "Piece 5 (5 events)", "Read mail", "Plan sprint",
                "Other");
        assertThat(chart.folded()).containsExactly("Kept 3 label(s) (those with the most time, and of markers the "
                                                   + "most rows); the other 1 (Print things) are shown as Other.");
        // Each piece names its series; a row of none, or shown as Other, names none.
        assertThat(MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks())
                .extracting(Task::series).containsExactly("Browse and build +3", "Browse and build +3",
                        "Browse and build +3", "Browse and build +3", "Browse and build +3", null, null, null);
        // Without the series, each piece is a label of its own, below the others.
        final List<Row> unnamed = rows.stream().map(row -> row.withSeries(null)).toList();
        assertThat(taskNames(GanttCharts.write(unnamed, new Options(null, UTC, true, 3, 0, 0))))
                .containsExactly("Piece 1 (1 events)", "Other", "Other", "Other", "Other", "Read mail",
                        "Plan sprint", "Other");
    }

    @Test
    void theLabelsWithTheMostTimeAreKeptAndTheRestShownAsOther() {
        final List<Row> rows = new ArrayList<>();
        // Ten applications, the nth used for n minutes, an hour apart.
        IntStream.rangeClosed(1, 10).forEach(n -> rows.add(new Row(hour(n), hour(n) + n * 60_000L, "app" + n,
                "h")));

        final Chart chart = GanttCharts.write(rows, new Options(null, UTC, true, 3, 0, 0));

        assertThat(taskNames(chart)).containsExactly("Other", "Other", "Other", "Other", "Other", "Other",
                "Other", "app8", "app9", "app10");
        assertThat(chart.folded()).containsExactly("Kept 3 label(s) (those with the most time, and of markers the "
                                                   + "most rows); the other 7 (app7, app6, app5, app4, app3 and 2 "
                                                   + "more) are shown as Other.");
        // At most eight, the colours the chat has.
        assertThat(GanttCharts.write(rows, new Options(null, UTC, true, 50, 0, 0)).folded())
                .singleElement().asString().startsWith("Kept " + GanttCharts.MAX_TOP + " label(s)");
    }

    @Test
    void theLabelsOfMarkersAreKeptBesideTheLabelsWithTheMostTime() {
        final List<Row> rows = new ArrayList<>();
        IntStream.rangeClosed(1, 6).forEach(n -> rows.add(new Row(hour(n), hour(n) + n * 60_000L, "app" + n,
                "h")));
        IntStream.rangeClosed(1, 3).forEach(n -> rows.add(new Row(hour(10 + n), null, "USB copy", "h")));
        rows.add(new Row(hour(20), null, "Print", "h"));

        assertThat(taskNames(GanttCharts.write(rows, new Options(null, UTC, true, 4, 0, 0))))
                .containsOnly("Other", "app5", "app6", "USB copy", "Print");
        // Only one kept: the label with the most time.
        assertThat(taskNames(GanttCharts.write(rows, new Options(null, UTC, true, 1, 0, 0))))
                .containsOnly("Other", "app6");
        // Only markers: as many of their labels as there may be.
        assertThat(taskNames(GanttCharts.write(rows.subList(6, 10), new Options(null, UTC, true, 1, 0, 0))))
                .containsOnly("USB copy", "Other");
    }

    @Test
    void lanesPastTheMostAChartHasAreInASectionOfTheirOwn() {
        final List<Row> rows = new ArrayList<>();
        IntStream.range(0, GanttCharts.MAX_SECTIONS + 5).forEach(n -> rows.add(new Row(hour(1),
                hour(1) + (n + 1) * 60_000L, "a", "host-" + n)));

        final Chart chart = GanttCharts.write(rows, options(null, UTC, true));

        assertThat(chart.sections()).isEqualTo(GanttCharts.MAX_SECTIONS + 1);
        assertThat(sectionNames(chart)).contains(GanttCharts.OTHER).doesNotContain("host-0", "host-4")
                .contains("host-5", "host-24");
        // (The five lanes' bars of one label, at one time, are merged in Other.)
        assertThat(chart.folded()).first().asString()
                .isEqualTo("Kept the 20 lanes with the most time; the other 5 (host-4, host-3, host-2, host-1, "
                           + "host-0) are in the section Other.");
    }

    @Test
    void aChartIsKeptToTheMostBarsTheShortestLeftOutFirst() {
        final List<Row> rows = new ArrayList<>();
        // 250 bars of different labels, each in a lane of its own row of time, the nth n seconds long.
        IntStream.rangeClosed(1, 250).forEach(n -> rows.add(new Row(hour(n), hour(n) + n * 1_000L,
                n % 2 == 0
                        ? "even"
                        : "odd", "h")));
        IntStream.range(0, 10).forEach(n -> rows.add(new Row(hour(300 + n), null, "copy", "h")));

        final Chart chart = GanttCharts.write(rows, new Options(null, UTC, true, 8, 0, 0));

        assertThat(chart.bars() + chart.markers()).isEqualTo(GanttCharts.MAX_BARS);
        assertThat(chart.markers()).isEqualTo(10);
        assertThat(chart.folded()).containsExactly("Left out the 60 shortest bar(s) (each 1 min or shorter) to "
                                                   + "keep to 200.");

        // Markers alone over the most: the latest are left out.
        final List<Row> markers = new ArrayList<>();
        IntStream.range(0, 210).forEach(n -> markers.add(new Row(hour(n), null, "copy", "h")));
        final Chart onlyMarkers = GanttCharts.write(markers, new Options(null, UTC, true, 8, 0, 0));
        assertThat(onlyMarkers.markers()).isEqualTo(GanttCharts.MAX_BARS);
        assertThat(onlyMarkers.folded()).containsExactly("Left out the 10 latest marker(s) to keep to 200.");
        assertThat(onlyMarkers.mermaid()).doesNotContain(time(hour(205)));
    }

    @Test
    void aLongChartWithLevelsLeavesOutItsDeepestLevelWholeBeforeAShallowerOne() {
        // A 10-day chat's levels (the headless round of 2026-11-30): 173 themes, 44 tasks and 971 activities, 930
        // of them bars a few seconds long and 41 markers. The tasks were all left out while 41 activity markers
        // stayed, and the note said only the shortest bars had gone.
        final List<Row> rows = new ArrayList<>();
        for (int theme = 0; theme < 173; theme++) {
            rows.add(new Row(hour(theme), hour(theme) + 3_000_000L, "Theme", "day", null, null, 1,
                    "a" + theme, null));
        }
        for (int task = 0; task < 44; task++) {
            // The nth task n minutes long, the first 17 the shortest.
            rows.add(new Row(hour(task), hour(task) + (task + 1) * 60_000L, "Task " + task, "day", null, null, 2,
                    "m" + task, "a" + task));
        }
        for (int activity = 0; activity < 971; activity++) {
            final int task = activity % 44;
            final long at = hour(task) + (activity / 44) * 1_000L;
            rows.add(new Row(at, activity < 41
                    ? null
                    : at + 5_000L, "Activity " + activity, "day", null, null, 3, "s" + activity, "m" + task));
        }

        final Chart chart = GanttCharts.write(rows, new Options("Levels", UTC, true, 8, 0, 0));

        final MermaidGantt gantt = MermaidGanttParser.parse(chart.mermaid());
        final List<Task> tasks = gantt.getSections().stream().flatMap(section -> section.tasks().stream()).toList();
        assertThat(tasks).hasSize(GanttCharts.MAX_BARS);
        assertThat(gantt.maxLevel()).isEqualTo(2);
        assertThat(tasks).filteredOn(task -> task.level() == 1).hasSize(173);
        // The longest 27 tasks kept: every one left out was shorter.
        assertThat(tasks).filteredOn(task -> task.level() == 2).hasSize(27)
                .extracting(Task::name)
                .allSatisfy(name -> assertThat(Integer.parseInt(name.substring("Task ".length())))
                        .isGreaterThanOrEqualTo(17));
        assertThat(chart.folded()).containsExactly(
                "Left out the activities level (930 bar(s) and 41 marker(s)) to keep the chart within 200 bars.",
                "Left out 17 bar(s) of the tasks level (the shortest, each 17 min or shorter) to keep the chart "
                + "within 200 bars.");
    }

    @Test
    void aChartWithLevelsLeavesOutItsDeepestLevelsMarkersBeforeItsBars() {
        final List<Row> rows = new ArrayList<>();
        rows.add(new Row(hour(0), hour(5), "Theme", "day", null, null, 1, "a1", null));
        for (int activity = 0; activity < 205; activity++) {
            final long at = hour(0) + activity * 60_000L;
            // The first ten markers, the rest bars of 30 seconds.
            rows.add(new Row(at, activity < 10
                    ? null
                    : at + 30_000L, "Activity " + activity, "day", null, null, 2, "s" + activity, "a1"));
        }

        final Chart chart = GanttCharts.write(rows, new Options("Levels", UTC, true, 8, 0, 0));

        assertThat(chart.bars() + chart.markers()).isEqualTo(GanttCharts.MAX_BARS);
        assertThat(chart.markers()).isEqualTo(4);
        assertThat(chart.folded()).containsExactly("Left out 6 marker(s) of the activities level (the latest) to "
                                                   + "keep the chart within 200 bars.");
    }

    @Test
    void theSameRowsInAnotherOrderGiveTheSameChart() {
        final List<Row> rows = new ArrayList<>(List.of(
                row("2026-11-23T09:00:00Z", "2026-11-23T09:30:00Z", "Chrome", "b"),
                row("2026-11-23T09:00:00Z", "2026-11-23T09:30:00Z", "Word", "a"),
                row("2026-11-23T08:00:00Z", null, "Copy", "a"),
                row("2026-11-23T09:00:00Z", "2026-11-23T09:30:00Z", "Excel", "b")));
        final String first = GanttCharts.write(rows, options(null, UTC, true)).mermaid();
        Collections.reverse(rows);

        assertThat(GanttCharts.write(rows, options(null, UTC, true)).mermaid()).isEqualTo(first);
        // Sections in the order their first tasks start; tasks by start, then end, then name.
        assertThat(first).containsSubsequence("section a", "Copy", "Word", "section b", "Chrome", "Excel");
    }

    @Test
    void everyBlockWrittenReadsBackWithItsTimes() {
        final Chart chart = GanttCharts.write(List.of(
                row("2026-11-23T09:00:00.750Z", "2026-11-23T09:00:01.250Z", "Blink", "h"),
                row("2026-11-23T09:00:00Z", "2026-11-23T09:00:00Z", "Zero", "h")),
                new Options(null, UTC, true, 8, 0, 0));

        final MermaidGantt gantt = MermaidGanttParser.parse(chart.mermaid());
        final List<Task> tasks = gantt.getSections().getFirst().tasks();
        // A bar of under a second is written a second long, never as a marker; one with no length is a marker.
        assertThat(tasks).extracting(Task::name).containsExactly("Zero", "Blink");
        assertThat(tasks.get(0).isMarker()).isTrue();
        assertThat(tasks.get(1).isMarker()).isFalse();
        assertThat(tasks.get(1).end() - tasks.get(1).start()).isEqualTo(1_000L);
    }

    @Test
    void lengthsAreSaidForPeople() {
        assertThat(GanttCharts.human(0)).isEqualTo("0 s");
        assertThat(GanttCharts.human(90)).isEqualTo("90 s");
        assertThat(GanttCharts.human(300)).isEqualTo("5 min");
        assertThat(GanttCharts.human(7_200)).isEqualTo("2 h");
    }

    @Test
    void aRowsStartAndEndEventsAreWrittenAfterItsTaskAndReadBack() {
        final Chart chart = GanttCharts.write(List.of(
                new Row(Instant.parse("2026-11-23T09:00:00Z").toEpochMilli(),
                        Instant.parse("2026-11-23T17:00:00Z").toEpochMilli(), "logged on", "host-1",
                        "Logon-User", "Logoff-User"),
                new Row(Instant.parse("2026-11-23T09:40:00Z").toEpochMilli(), null, "File copy", "host-1",
                        "Copy-File", "ignored for a marker"),
                row("2026-11-23T10:00:00Z", "2026-11-23T10:30:00Z", "Word", "host-1")),
                options("a", UTC, true));

        assertThat(chart.mermaid()).contains("""
                    logged on :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% events Logon-User | Logoff-User
                    File copy :milestone, 2026-11-23 09:40:00, 0d
                    %% events Copy-File |
                    Word :2026-11-23 10:00:00, 2026-11-23 10:30:00
                """);
        final List<Task> tasks = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks();
        assertThat(tasks).extracting(Task::startEvent).containsExactly("Logon-User", "Copy-File", null);
        assertThat(tasks).extracting(Task::endEvent).containsExactly("Logoff-User", null, null);
    }

    @Test
    void aKindKeepsOnlyWhatTheChatReadsAsAKindItsNonAsciiLettersAmongThem() {
        // The JVM's Character.isLetterOrDigit kept letters and digits of every script, and the chat's (GWT's)
        // refused all but ASCII: both now keep what MermaidGanttParser.isKindCharacter allows.
        assertThat(GanttCharts.kindName("Überprüfung · réseau")).isEqualTo("Überprüfung réseau");
        assertThat(GanttCharts.kindName("in → out ∑ \u0660")).isEqualTo("in out \u0660");
        final String kind = GanttCharts.kindName("a_b.c:d|e%f→g\uD83D\uDE00h—i 読む");
        assertThat(kind).isEqualTo("a b c d e f g h i 読む");
        assertThat(kind.chars().allMatch(c -> MermaidGanttParser.isKindCharacter((char) c))).isTrue();
    }

    @Test
    void eventNamesAreStrippedOfMermaidSyntaxAndTheSeparator() {
        final Chart chart = GanttCharts.write(List.of(
                new Row(hour(1), hour(2), "a", null, "%%{init}%% | x # ; <b>", "end\nsection evil")),
                options(null, UTC, false));

        final Task task = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks().getFirst();
        assertThat(task.startEvent()).isEqualTo("init x b");
        assertThat(task.endEvent()).isEqualTo("end section evil");
    }

    @Test
    void aMergedBarKeepsTheFirstBarsStartEventAndTheLastBarsEndEvent() {
        final Chart chart = GanttCharts.write(List.of(
                new Row(hour(1), hour(2), "Excel", "h", "Open-1", "Close-1"),
                new Row(hour(2), hour(3), "Excel", "h", "Open-2", "Close-2")),
                new Options(null, UTC, true, GanttCharts.MAX_TOP, 0, 60));

        final Task task = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks().getFirst();
        assertThat(chart.bars()).isOne();
        assertThat(task.startEvent()).isEqualTo("Open-1");
        assertThat(task.endEvent()).isEqualTo("Close-2");
    }

    @Test
    void theEventsInStroomARowStartsAndEndsAtAreWrittenAfterItsEventsAndReadBack() {
        final Chart chart = GanttCharts.write(List.of(
                new Row(Instant.parse("2026-11-23T09:00:00Z").toEpochMilli(),
                        Instant.parse("2026-11-23T17:00:00Z").toEpochMilli(), "logged on", "host-1",
                        "Logon-User", "Logoff-User").withRefs(new Ref(10, 1), new Ref(10, 9)),
                // A marker's own event; it has no end to refer to.
                new Row(Instant.parse("2026-11-23T09:40:00Z").toEpochMilli(), null, "File copy", "host-1",
                        "Copy-File", null).withRefs(new Ref(11, 4), new Ref(11, 5)),
                // Only its end in Stroom.
                new Row(Instant.parse("2026-11-23T10:00:00Z").toEpochMilli(),
                        Instant.parse("2026-11-23T10:30:00Z").toEpochMilli(), "Excel", "host-1")
                        .withRefs(null, new Ref(12, 2)),
                // None: nothing to open.
                row("2026-11-23T11:00:00Z", "2026-11-23T11:30:00Z", "Word", "host-1")),
                options("a", UTC, true));

        assertThat(chart.mermaid()).contains("""
                    logged on :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% events Logon-User | Logoff-User
                    %% refs 10:1 | 10:9
                    File copy :milestone, 2026-11-23 09:40:00, 0d
                    %% events Copy-File |
                    %% refs 11:4 |
                    Excel :2026-11-23 10:00:00, 2026-11-23 10:30:00
                    %% refs | 12:2
                    Word :2026-11-23 11:00:00, 2026-11-23 11:30:00
                """);
        final List<Task> tasks = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks();
        assertThat(tasks).extracting(Task::startRef).containsExactly(new Ref(10, 1), new Ref(11, 4), null, null);
        assertThat(tasks).extracting(Task::endRef).containsExactly(new Ref(10, 9), null, new Ref(12, 2), null);
    }

    @Test
    void aMergedBarStartsAtTheFirstBarsEventInStroomAndEndsAtTheLastBars() {
        final Chart chart = GanttCharts.write(List.of(
                new Row(hour(1), hour(2), "Excel", "h", "Open-1", "Close-1").withRefs(new Ref(1, 1), new Ref(1, 2)),
                new Row(hour(2), hour(3), "Excel", "h", "Open-2", "Close-2").withRefs(new Ref(1, 3), new Ref(1, 4))),
                new Options(null, UTC, true, GanttCharts.MAX_TOP, 0, 60));

        final Task task = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks().getFirst();
        assertThat(chart.bars()).isOne();
        assertThat(task.startRef()).isEqualTo(new Ref(1, 1));
        assertThat(task.endRef()).isEqualTo(new Ref(1, 4));
    }

    @Test
    void whatARowSaysOfItselfIsWrittenAfterItsLevelAsAnAboutCommentAndReadBack() {
        final List<Row> rows = List.of(
                new Row(ms("09:00"), ms("12:00"), "Searching", "Finance", "Open", "Close", 2, "m1", "a1", false,
                        new MermaidGantt.About("the same domain: search.example", 12, null, null)),
                new Row(ms("09:10"), ms("09:20"), "Opened report", "Finance", null, null, 3, "s3", "m1", false,
                        new MermaidGantt.About(null, 1, "Q3 report.docx", "Q3 report.docx - Word")),
                new Row(ms("10:00"), ms("10:30"), "Nothing known", "Finance", null, null, 3, "s4", "m1"));

        final Chart chart = GanttCharts.write(rows, new Options(null, UTC, true, 8, 0, 0));

        // After its events and level; with nothing known, none.
        assertThat(chart.mermaid()).contains("""
                    Searching :m1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% events Open | Close
                    %% level 2 | a1
                    %% about the same domain: search.example | 12 |  |
                    Opened report :s3, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                    %% level 3 | m1
                    %% about | 1 | Q3 report.docx | Q3 report.docx - Word
                    Nothing known :s4, 2026-11-23 10:00:00, 2026-11-23 10:30:00
                    %% level 3 | m1
                """);
        assertThat(chart.mermaid()).doesNotContain(" \n");
        final List<Task> tasks = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks();
        assertThat(tasks).extracting(Task::about).containsExactly(
                new MermaidGantt.About("the same domain: search.example", 12, null, null),
                new MermaidGantt.About(null, 1, "Q3 report.docx", "Q3 report.docx - Word"),
                null);
    }

    @Test
    void anAboutCommentIsStrippedOfMermaidSyntaxAndItsSeparatorAndCutToFit() {
        final String longText = "shared terms: ledger, test " + "word ".repeat(100);
        final Chart chart = GanttCharts.write(List.of(
                new Row(hour(1), hour(2), "a", null, null, null, 1, "a1", null, false,
                        new MermaidGantt.About("%%{init}%% | x # ; <b>it's</b> \"q\"\nsection evil", 3,
                                "x".repeat(200), "end | of `it`"))),
                options(null, UTC, false));

        final Task task = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks().getFirst();
        assertThat(task.about().text()).isEqualTo("init x bits/b q section evil");
        assertThat(task.about().startDetail()).hasSize(GanttCharts.MAX_ABOUT_DETAIL_CHARS).endsWith("\u2026");
        assertThat(task.about().endDetail()).isEqualTo("end of it");
        assertThat(chart.mermaid()).doesNotContain("%%{", "<b>", "`");

        // The longest of each part still fits the parser's limit for the comment.
        final Chart longest = GanttCharts.write(List.of(
                new Row(hour(1), hour(2), "a", null, null, null, 1, "a1", null, false,
                        new MermaidGantt.About(longText, 999_999_999, "y".repeat(200), "z".repeat(200)))),
                options(null, UTC, false));
        final MermaidGantt.About about = MermaidGanttParser.parse(longest.mermaid()).getSections().getFirst()
                .tasks().getFirst().about();
        assertThat(about.text()).hasSize(GanttCharts.MAX_ABOUT_TEXT_CHARS).startsWith("shared terms: ledger, test");
        assertThat(about.events()).isEqualTo(999_999_999);
    }

    @Test
    void aBarMergedFromSeveralSaysNothingOfItself() {
        final Chart chart = GanttCharts.write(List.of(
                new Row(hour(1), hour(2), "Excel", "h", null, null, 0, null, null, false,
                        new MermaidGantt.About("first", 2, null, null)),
                new Row(hour(2), hour(3), "Excel", "h", null, null, 0, null, null, false,
                        new MermaidGantt.About("second", 3, null, null)),
                new Row(hour(5), hour(6), "Word", "h", null, null, 0, null, null, false,
                        new MermaidGantt.About("alone", 1, null, null))),
                new Options(null, UTC, true, GanttCharts.MAX_TOP, 0, 60));

        final List<Task> tasks = MermaidGanttParser.parse(chart.mermaid()).getSections().getFirst().tasks();
        assertThat(tasks).extracting(Task::about).containsExactly(null, new MermaidGantt.About("alone", 1, null,
                null));
    }

    private static Options options(final String title, final ToolTimeZone zone, final boolean byLane) {
        return new Options(title, zone, byLane, GanttCharts.MAX_TOP, 0, 0);
    }

    private static Row row(final String start, final String end, final String label, final String lane) {
        return new Row(Instant.parse(start).toEpochMilli(), end == null
                ? null
                : Instant.parse(end).toEpochMilli(), label, lane);
    }

    private static long ms(final String time) {
        return Instant.parse("2026-11-23T" + time + ":00Z").toEpochMilli();
    }

    private static long hour(final int n) {
        return Instant.parse("2026-11-01T00:00:00Z").toEpochMilli() + n * 3_600_000L;
    }

    private static String time(final long millis) {
        return Instant.ofEpochMilli(millis).toString().replace('T', ' ').replace("Z", "");
    }

    private static List<String> sectionNames(final Chart chart) {
        return MermaidGanttParser.parse(chart.mermaid()).getSections().stream().map(Section::name).toList();
    }

    private static List<String> taskNames(final Chart chart) {
        return MermaidGanttParser.parse(chart.mermaid()).getSections().stream()
                .flatMap(section -> section.tasks().stream())
                .map(Task::name)
                .toList();
    }
}
