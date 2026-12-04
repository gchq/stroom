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

package stroom.ai.shared;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/// A chart written back out as a Mermaid gantt block, as the tool lays one out, reading back as the same chart: the
/// chat copies a chart at the level of detail it is drawn at with it.
class TestMermaidGanttWriter {

    // As the gantt_chart tool writes a block: every comment, a marker, an open bar, a task of no level.
    private static final String BLOCK = """
            gantt
                title Activity of alice (times in Europe/London)
                dateFormat YYYY-MM-DD HH:mm:ss
                axisFormat %H:%M
                section 2026-11-23 Mon
                Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                %% events Logon-User |
                %% refs 10:1 |
                %% level 1 | | activity
                %% series Month-end
                %% about month-end work | 20 |  |  | 2520
                Searching :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                %% level 2 | a1 | theme
                Word :s1, 2026-11-23 09:10:00, 2026-11-23 09:12:00
                %% events Open-File | Close-File
                %% refs 10:2 | 10:7
                %% level 3 | m1 | pair
                %% about pair | 2 | Q3 report.docx | Q3 report.docx - Word
                Copy :milestone, s2, 2026-11-23 09:30:00, 0d
                %% events | Copy-File
                %% refs 11:4 |
                %% level 3 | m1
                section VPN
                VPN :active, 2026-11-23 10:00:00, 2026-11-23 11:00:00
                Ended :crit, done, 2026-11-23 11:00:00, 2026-11-23 11:05:00
                %% events Disconnect |
            """;

    @Test
    void aBlockAsTheToolWritesItIsWrittenBackTheSame() {
        assertThat(MermaidGanttWriter.write(MermaidGanttParser.parse(BLOCK))).isEqualTo(BLOCK);
    }

    @Test
    void aTasksOffsetsAreReadAndWrittenBackTheSame() {
        // Decided by the user 2026-11-30: a chart across a change of clocks carries each task's offsets, after all
        // its other comments; one where its start's and end's are the same, a marker's always.
        final String block = """
                gantt
                    title Night shift (2026-04-05 00:00 \u2013 2026-04-05 06:00 (GMT +11:00 / +10:00))
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-04-05 Sun
                    Copying :a1, 2026-04-05 02:30:00, 2026-04-05 02:40:00
                    %% events Open-File | Close-File
                    %% about copy | 4 |  |
                    %% offset +11:00 +10:00
                    Before :b1, 2026-04-05 01:00:00, 2026-04-05 01:30:00
                    %% offset +11:00
                    Paste :milestone, m1, 2026-04-05 02:35:00, 0d
                    %% offset +10:00
                    Old :o1, 2026-04-05 04:00:00, 2026-04-05 05:00:00
                """;
        final MermaidGantt gantt = MermaidGanttParser.parse(block);

        assertThat(gantt.getSections().getFirst().tasks())
                .extracting(MermaidGantt.Task::startOffset, MermaidGantt.Task::endOffset)
                .containsExactly(tuple("+11:00", "+10:00"), tuple("+11:00", "+11:00"),
                        tuple("+10:00", "+10:00"), tuple(null, null));
        assertThat(MermaidGanttWriter.write(gantt)).isEqualTo(block);
        // Kept at a level of detail, and with the task's other comments changed.
        final MermaidGantt.Task first = gantt.getSections().getFirst().tasks().getFirst();
        assertThat(first.withSeries("Copy").withAction("Copy").offsetOf(false)).isEqualTo("+10:00");
        assertThat(first.offsetOf(true)).isEqualTo("+11:00");
        // A bar with only one of them can't say it: none written.
        assertThat(MermaidGanttWriter.offsets(first.withOffsets("+11:00", null))).isNull();
        assertThat(MermaidGanttWriter.offsets(first.withOffsets(null, null))).isNull();
    }

    @Test
    void aBarWhoseEndReadsEarlierOrTheSameOnTheClockAcrossAChangeOfClocksIsWrittenBackTheSame() {
        // 02:45 +11:00 to 02:30 +10:00 (45 minutes) and 02:30 +11:00 to 02:30 +10:00 (an hour) as Sydney's clocks
        // go back: each its times and both its offsets, the second its end's time, not a marker's 0d.
        final String block = """
                gantt
                    title Night shift (2026-04-05 00:00 \u2013 2026-04-05 06:00 (GMT +11:00 / +10:00))
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-04-05 Sun
                    Copying :a1, 2026-04-05 02:45:00, 2026-04-05 02:30:00
                    %% refs 7:1 | 7:2
                    %% offset +11:00 +10:00
                    Pasting :a2, 2026-04-05 02:30:00, 2026-04-05 02:30:00
                    %% refs 7:3 | 7:4
                    %% offset +11:00 +10:00
                """;
        final MermaidGantt gantt = MermaidGanttParser.parse(block);

        assertThat(gantt.getSections().getFirst().tasks()).extracting(MermaidGantt.Task::length)
                .containsExactly(45 * 60_000L, 60 * 60_000L);
        assertThat(MermaidGanttWriter.write(gantt)).isEqualTo(block);
    }

    @Test
    void aTasksActionAndWholeNameAreReadAndWrittenBackTheSame() {
        // Decided by the user 2026-11-29: what was done in a span (the chat's "By action" colours) and its whole
        // name where the name on its line was cut, after its series and before its about.
        final String block = """
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Execute/Termin…16 OUTLOOK.EXE :a1, 2026-11-23 10:00:00, 2026-11-23 11:00:00
                    %% level 1 | | theme
                    %% series Mail
                    %% action Execute
                    %% name Execute/Terminate Program Files Office16 OUTLOOK.EXE
                    %% about Labelled in code | 4 |  |
                    View report :milestone, s1, 2026-11-23 10:10:00, 0d
                    %% level 3 | a1
                    %% action View
                """;

        assertThat(MermaidGanttWriter.write(MermaidGanttParser.parse(block))).isEqualTo(block);
    }

    @Test
    void aPeriodsEventsDuringItAreReadAndWrittenBackTheSame() {
        // Decided by the user 2026-11-29: a period's bar counts the events during it, after its active seconds
        // (empty where not known).
        final String block = """
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    VPN :pr1, 2026-11-23 10:00:00, 2026-11-23 11:00:00
                    %% about A period | 2 | Connect | Disconnect |  | 193
                    Both :a1, 2026-11-23 10:00:00, 2026-11-23 11:00:00
                    %% about | 4 |  |  | 60 | 7
                """;

        final MermaidGantt gantt = MermaidGanttParser.parse(block);

        assertThat(gantt.getSections().getFirst().tasks()).extracting(task -> task.about().activeSeconds(),
                task -> task.about().during()).containsExactly(tuple(-1L, 193), tuple(60L, 7));
        assertThat(MermaidGanttWriter.write(gantt)).isEqualTo(block);
        assertThatThrownBy(() -> MermaidGanttParser.parse(block.replace("| 193", "| many")))
                .hasMessageContaining("events during it are a count");
    }

    @Test
    void theTableAChartWasDrawnFromIsWrittenAfterItsAxisFormat() {
        final String block = """
                gantt
                    title t
                    dateFormat YYYY-MM-DD HH:mm:ss
                    axisFormat %H:%M
                    %% table /outputs/timelines/pat/activity-levels.csv
                    section a
                    x :2026-11-23 09:00:00, 2026-11-23 10:00:00
                """;

        assertThat(MermaidGanttWriter.write(MermaidGanttParser.parse(block))).isEqualTo(block);
    }

    @Test
    void whatIsWrittenReadsBackAsTheSameChart() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);
        final MermaidGantt again = MermaidGanttParser.parse(MermaidGanttWriter.write(gantt));

        assertThat(again.getTitle()).isEqualTo(gantt.getTitle());
        assertThat(again.getDateFormat()).isEqualTo(gantt.getDateFormat());
        assertThat(again.getAxisFormat()).isEqualTo(gantt.getAxisFormat());
        assertThat(again.getSections()).isEqualTo(gantt.getSections());
    }

    @Test
    void aLevelOfTheChartIsWrittenWithItsTasksAndTheirCommentsOnly() {
        final MermaidGantt gantt = MermaidGanttParser.parse(BLOCK);

        final String activities = MermaidGanttWriter.write(gantt.atLevel(1));

        assertThat(activities).isEqualTo("""
                gantt
                    title Activity of alice (times in Europe/London)
                    dateFormat YYYY-MM-DD HH:mm:ss
                    axisFormat %H:%M
                    section 2026-11-23 Mon
                    Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% events Logon-User |
                    %% refs 10:1 |
                    %% level 1 | | activity
                    %% series Month-end
                    %% about month-end work | 20 |  |  | 2520
                """);
        assertThat(MermaidGanttParser.parse(activities).getSections())
                .isEqualTo(gantt.atLevel(1).getSections());
        // The themes level keeps its activity, and the deepest everything.
        assertThat(MermaidGanttParser.parse(MermaidGanttWriter.write(gantt.atLevel(2))).taskCount()).isEqualTo(2);
        assertThat(MermaidGanttWriter.write(gantt.atLevel(3))).isEqualTo(BLOCK);
    }

    @Test
    void aChartWithNoTitleAxisFormatOrSectionIsWrittenWithoutThem() {
        final String block = """
                gantt
                    dateFormat YYYY-MM-DD
                    One :2026-11-23, 2026-11-25
                """;
        assertThat(MermaidGanttWriter.write(MermaidGanttParser.parse("gantt\n One : 2026-11-23, 2d\n")))
                .isEqualTo(block);
    }

    @Test
    void timesAreWrittenInTheChartsDateFormat() {
        final long time = MermaidGantt.wallClock(2026, 3, 7, 8, 5, 9, 42);

        assertThat(MermaidGanttWriter.time(time, "YYYY-MM-DD HH:mm:ss")).isEqualTo("2026-03-07 08:05:09");
        assertThat(MermaidGanttWriter.time(time, "DD/MM/YYYY HH:mm:ss.SSS")).isEqualTo("07/03/2026 08:05:09.042");
        assertThat(MermaidGanttWriter.time(time, "YYYY-MM-DDTHH:mm")).isEqualTo("2026-03-07T08:05");
        assertThat(MermaidGanttParser.time(MermaidGanttWriter.time(time, "DD/MM/YYYY HH:mm:ss.SSS"),
                "DD/MM/YYYY HH:mm:ss.SSS")).isEqualTo(time);
    }
}
