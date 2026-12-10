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

import stroom.ai.shared.MermaidGantt.Section;
import stroom.ai.shared.MermaidGantt.Task;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The Mermaid gantt subset Stroom AI writes and its chat draws: what reads, and what is outside it (shown as
/// code, never run).
class TestMermaidGanttParser {

    private static final String CHART = """
            gantt
                title Activity of alice (times in Europe/London)
                dateFormat YYYY-MM-DD HH:mm:ss
                axisFormat %H:%M
                section host-1
                Chrome :2026-11-23 09:00:00, 2026-11-23 09:30:00
                Word :done, w1, 2026-11-23 09:30:00, 45m
                Copy :milestone, 2026-11-23 09:40:00, 0d
                section host-2
                Outlook :crit, active, 2026-11-23 10:00:00, 2026-11-23 10:00:30
            """;

    @Test
    void aChartOfTheSubsetIsReadWithItsSectionsTasksAndTimes() {
        final MermaidGantt gantt = MermaidGanttParser.parse(CHART);

        assertThat(gantt.getTitle()).isEqualTo("Activity of alice (times in Europe/London)");
        assertThat(gantt.getDateFormat()).isEqualTo("YYYY-MM-DD HH:mm:ss");
        assertThat(gantt.getAxisFormat()).isEqualTo("%H:%M");
        assertThat(gantt.getSections()).extracting(Section::name).containsExactly("host-1", "host-2");
        assertThat(gantt.taskCount()).isEqualTo(4);

        final Task chrome = gantt.getSections().get(0).tasks().get(0);
        assertThat(chrome.name()).isEqualTo("Chrome");
        assertThat(chrome.start()).isEqualTo(millis("2026-11-23T09:00:00"));
        assertThat(chrome.end()).isEqualTo(millis("2026-11-23T09:30:00"));
        assertThat(chrome.isMarker()).isFalse();

        final Task word = gantt.getSections().get(0).tasks().get(1);
        assertThat(word.tags()).containsExactly("done");
        assertThat(word.id()).isEqualTo("w1");
        assertThat(word.end() - word.start()).isEqualTo(45 * 60_000L);

        final Task copy = gantt.getSections().get(0).tasks().get(2);
        assertThat(copy.isMarker()).isTrue();
        assertThat(copy.start()).isEqualTo(copy.end());

        final Task outlook = gantt.getSections().get(1).tasks().getFirst();
        assertThat(outlook.tags()).containsExactly("crit", "active");
        assertThat(outlook.end() - outlook.start()).isEqualTo(30_000L);
    }

    @Test
    void aChartWithNoDateFormatHasMermaidsDefaultAndTasksBeforeAnySectionAreInAnUnnamedOne() {
        final MermaidGantt gantt = MermaidGanttParser.parse("gantt\n  Build :2026-11-01, 3d\n");

        assertThat(gantt.getDateFormat()).isEqualTo(MermaidGanttParser.DEFAULT_DATE_FORMAT);
        assertThat(gantt.getTitle()).isNull();
        assertThat(gantt.getAxisFormat()).isNull();
        assertThat(gantt.getSections()).singleElement().extracting(Section::name).isEqualTo("");
        final Task build = gantt.getSections().getFirst().tasks().getFirst();
        assertThat(build.start()).isEqualTo(millis("2026-11-01T00:00:00"));
        assertThat(build.end()).isEqualTo(millis("2026-11-04T00:00:00"));
    }

    @Test
    void blankLinesWindowsLineEndingsAndKeywordCaseAreRead() {
        final MermaidGantt gantt = MermaidGanttParser.parse("\r\n\r\nGANTT\r\n  DATEFORMAT YYYY-MM-DDTHH:mm\r\n"
                                                            + "  Section A\r\n\r\n  t :2026-02-28T23:59, 1m\r\n");

        assertThat(gantt.getSections()).singleElement().extracting(Section::name).isEqualTo("A");
        assertThat(gantt.getSections().getFirst().tasks().getFirst().end())
                .isEqualTo(millis("2026-03-01T00:00:00"));
    }

    @Test
    void aChartNamesTheTableItWasDrawnFromOnceBeforeItsTasks() {
        // Chat 197 (2026-11-29): so the chat can list a bar's events from the events table beside it.
        final MermaidGantt gantt = MermaidGanttParser.parse("gantt\n    dateFormat YYYY-MM-DD\n"
                                                            + "    %% table /outputs/timelines/pat/spans.csv\n"
                                                            + "    t :2026-11-23, 1d\n");

        assertThat(gantt.getTable()).isEqualTo("/outputs/timelines/pat/spans.csv");
        assertThat(gantt.atLevel(1).getTable()).isEqualTo("/outputs/timelines/pat/spans.csv");
        assertThat(MermaidGanttParser.parse("gantt\n    t :2026-11-23, 1d\n").getTable()).isNull();
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\n    t :2026-11-23, 1d\n    %% table /a.csv\n"))
                .hasMessageContaining("the table must come before the tasks");
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\n    %% table /a.csv\n    %% table /b.csv\n"))
                .hasMessageContaining("a second table");
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\n    %% table a.csv\n"))
                .hasMessageContaining("a workspace path");
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\n    %% table /a;b.csv\n"))
                .hasMessageContaining("outside the subset");
    }

    @Test
    void aTasksOffsetsComeAfterAllItsOtherCommentsOnceAndAreOffsetsFromUtc() {
        final String task = "gantt\n    dateFormat YYYY-MM-DD HH:mm\n    t :a1, 2026-11-23 10:00, 2026-11-23 11:00\n";
        final String marker = "gantt\n    dateFormat YYYY-MM-DD HH:mm\n    m :milestone, 2026-11-23 10:00, 0d\n";
        assertThat(MermaidGanttParser.parse(task + "    %% offset -05:30\n").getSections().getFirst().tasks()
                .getFirst().endOffset()).isEqualTo("-05:30");
        assertThatThrownBy(() -> MermaidGanttParser.parse(task + "    %% offset +11:00\n    %% offset +11:00\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("once");
        assertThatThrownBy(() -> MermaidGanttParser.parse(task + "    %% offset +11:00\n    %% series a\n"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\n    %% offset +11:00\n"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MermaidGanttParser.parse(task + "    section s\n    %% offset +11:00\n"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MermaidGanttParser.parse(marker + "    %% offset +11:00 +10:00\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("a marker has one offset");
        assertThatThrownBy(() -> MermaidGanttParser.parse(task + "    %% offset +11:00 +10:00 +09:00\n"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MermaidGanttParser.parse(task + "    %% offset\n"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(MermaidGanttParser.isOffset("+11:00")).isTrue();
        assertThat(MermaidGanttParser.isOffset("+00:00")).isTrue();
        assertThat(MermaidGanttParser.isOffset("-18:00")).isTrue();
        assertThat(MermaidGanttParser.isOffset("+18:01")).isFalse();
        assertThat(MermaidGanttParser.isOffset("+10:60")).isFalse();
        assertThat(MermaidGanttParser.isOffset("11:00")).isFalse();
        assertThat(MermaidGanttParser.isOffset("+1100")).isFalse();
        assertThat(MermaidGanttParser.isOffset("Z")).isFalse();
        assertThat(MermaidGanttParser.isOffset(null)).isFalse();
    }

    @Test
    void aBarWhoseEndReadsEarlierOnTheClockIsReadWhereItsOffsetsOrderItAndRefusedWhereNot() {
        // Sydney's clocks went back at 03:00 +11:00 on 2026-04-05: 02:45 +11:00 to 02:30 +10:00 is 45 minutes,
        // though its end reads earlier on the clock than its start (decided by the user 2026-11-30).
        final String bar = "gantt\n    dateFormat YYYY-MM-DD HH:mm:ss\n"
                           + "    t :a1, 2026-04-05 02:45:00, 2026-04-05 02:30:00\n";
        final Task task = MermaidGanttParser.parse(bar + "    %% events Open | Close\n    %% refs 7:1 | 7:2\n"
                                                   + "    %% offset +11:00 +10:00\n").getSections().getFirst()
                .tasks().getFirst();
        assertThat(task.isMarker()).isFalse();
        assertThat(task.length()).isEqualTo(45 * 60_000L);
        assertThat(task.drawnEnd()).isEqualTo(task.start() + 45 * 60_000L);
        assertThat(task.endRef()).isNotNull();
        // Without offsets (an older block) it ends before it starts, as before, said at its own line.
        assertThatThrownBy(() -> MermaidGanttParser.parse(bar))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Line 3: the task ends before it starts");
        assertThatThrownBy(() -> MermaidGanttParser.parse(bar + "    %% events Open | Close\n    section s\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Line 3: the task ends before it starts");
        assertThatThrownBy(() -> MermaidGanttParser.parse(bar + "    later :2026-04-05 04:00:00, 1h\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Line 3: the task ends before it starts");
        // One offset says its start's and end's are the same: still before.
        assertThatThrownBy(() -> MermaidGanttParser.parse(bar + "    %% offset +11:00\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Line 3: the task ends before it starts, by its offsets too");
        // Offsets that put its end further before its start.
        assertThatThrownBy(() -> MermaidGanttParser.parse(bar + "    %% offset +10:00 +11:00\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Line 3: the task ends before it starts, by its offsets too");
        // In order on the clock, but its offsets put its end before its start (01:30 +10:00 is 15:30 UTC, 01:45
        // +11:00 14:45 UTC).
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\n    dateFormat YYYY-MM-DD HH:mm:ss\n"
                                                          + "    t :2026-04-05 01:30:00, 2026-04-05 01:45:00\n"
                                                          + "    %% offset +10:00 +11:00\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Line 3: the task ends before it starts, by its offsets too");
    }

    @Test
    void aBarWhoseTimesReadTheSameOnTheClockIsABarWhereItsOffsetsDiffer() {
        // 02:30 +11:00 to 02:30 +10:00: an hour long, drawn as a bar, its end's event kept.
        final String same = "gantt\n    dateFormat YYYY-MM-DD HH:mm:ss\n"
                            + "    t :a1, 2026-04-05 02:30:00, 2026-04-05 02:30:00\n    %% refs 7:1 | 7:2\n";
        final Task task = MermaidGanttParser.parse(same + "    %% offset +11:00 +10:00\n").getSections()
                .getFirst().tasks().getFirst();
        assertThat(task.isMarker()).isFalse();
        assertThat(task.length()).isEqualTo(60 * 60_000L);
        assertThat(task.refOf(false)).isNotNull();
        // One offset, or none: a marker, which has no end to refer to.
        assertThatThrownBy(() -> MermaidGanttParser.parse(same + "    %% offset +11:00\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Line 3: a marker has no end to refer to");
        assertThatThrownBy(() -> MermaidGanttParser.parse(same))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Line 3: a marker has no end to refer to");
        final Task marker = MermaidGanttParser.parse("gantt\n    dateFormat YYYY-MM-DD HH:mm:ss\n"
                                                     + "    t :a1, 2026-04-05 02:30:00, 2026-04-05 02:30:00\n"
                                                     + "    %% offset +11:00\n").getSections().getFirst().tasks()
                .getFirst();
        assertThat(marker.isMarker()).isTrue();
        // A milestone is a marker whatever its offsets would say.
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\n    dateFormat YYYY-MM-DD HH:mm:ss\n"
                                                          + "    m :milestone, 2026-04-05 02:30:00, 0d\n"
                                                          + "    %% offset +11:00 +10:00\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("a marker has one offset");
    }

    @Test
    void aBarAcrossTheSpringChangeOfClocksLastsItsTimeByUtc() {
        // Sydney's clocks went forward at 02:00 +10:00 on 2026-10-04 to 03:00 +11:00: 01:30 +10:00 to 03:30 +11:00
        // is an hour, though two on the clock; without offsets, two.
        final String bar = "gantt\n    dateFormat YYYY-MM-DD HH:mm:ss\n"
                           + "    t :2026-10-04 01:30:00, 2026-10-04 03:30:00\n";
        final Task task = MermaidGanttParser.parse(bar + "    %% offset +10:00 +11:00\n").getSections().getFirst()
                .tasks().getFirst();
        assertThat(task.length()).isEqualTo(60 * 60_000L);
        assertThat(task.drawnEnd()).isEqualTo(task.start() + 60 * 60_000L);
        final Task old = MermaidGanttParser.parse(bar).getSections().getFirst().tasks().getFirst();
        assertThat(old.length()).isEqualTo(2 * 60 * 60_000L);
        assertThat(old.drawnEnd()).isEqualTo(old.end());
        assertThat(MermaidGantt.offsetMillis("+11:00")).isEqualTo(11 * 60 * 60_000L);
        assertThat(MermaidGantt.offsetMillis("-05:30")).isEqualTo(-(5 * 60 + 30) * 60_000L);
        assertThat(MermaidGantt.offsetMillis("+00:00")).isZero();
    }

    @Test
    void everyDurationUnitIsRead() {
        assertThat(MermaidGanttParser.duration("250ms")).isEqualTo(250);
        assertThat(MermaidGanttParser.duration("1.5s")).isEqualTo(1_500);
        assertThat(MermaidGanttParser.duration("2m")).isEqualTo(120_000);
        assertThat(MermaidGanttParser.duration("1h")).isEqualTo(3_600_000);
        assertThat(MermaidGanttParser.duration("0d")).isZero();
        assertThat(MermaidGanttParser.duration("1w")).isEqualTo(7 * MermaidGantt.MILLIS_PER_DAY);
        // Months and years have no one length; and the rest aren't durations at all.
        assertThat(MermaidGanttParser.duration("1M")).isEqualTo(-1);
        assertThat(MermaidGanttParser.duration("1y")).isEqualTo(-1);
        assertThat(MermaidGanttParser.duration("h")).isEqualTo(-1);
        assertThat(MermaidGanttParser.duration("1.2.3s")).isEqualTo(-1);
        assertThat(MermaidGanttParser.duration("2026-11-23")).isEqualTo(-1);
    }

    @Test
    void wallClockTimesMatchTheCalendarAcrossLeapYearsAndBefore1970() {
        for (final String time : new String[]{"1969-12-31T23:59:59", "2000-02-29T12:00:00", "2100-03-01T00:00:00",
                "2026-11-23T13:45:07"}) {
            final LocalDateTime local = LocalDateTime.parse(time);
            final long wallClock = MermaidGantt.wallClock(local.getYear(), local.getMonthValue(),
                    local.getDayOfMonth(), local.getHour(), local.getMinute(), local.getSecond(), 0);

            assertThat(wallClock).isEqualTo(millis(time));
            final int[] fields = MermaidGantt.fieldsOf(wallClock);
            assertThat(fields).startsWith(local.getYear(), local.getMonthValue(), local.getDayOfMonth(),
                    local.getHour(), local.getMinute(), local.getSecond(), 0);
            assertThat(fields[7]).isEqualTo(local.getDayOfWeek().getValue() % 7);
        }
    }

    /// Mermaid reads these as other statements, or as syntax, so a block holding one is outside the subset.
    @ParameterizedTest
    @ValueSource(strings = {
            "%%{init: {'theme': 'dark'}}%%",
            "%% a comment",
            "click t1 call alert()",
            "click t1 href \"javascript:alert(1)\"",
            "call t1",
            "excludes weekends",
            "todayMarker off",
            "tickInterval 1day",
            "inclusiveEndDates",
            "topAxis",
            "weekday monday",
            "accTitle: a title",
            "accDescr: a description",
            "Chrome #35; :2026-11-23, 1d",
            "Chrome :2026-11-23, 1d; Word :2026-11-24, 1d",
            "\"Chrome\" :2026-11-23, 1d",
            "<b>Chrome</b> :2026-11-23, 1d",
            "Chrome :after t1, 1d",
            "Chrome :2026-11-23, until t2",
            "Chrome :2026-11-23",
            "Chrome",
            " :2026-11-23, 1d",
            "Chrome :2026-11-23, 1M",
            "Chrome :2026-13-01, 1d",
            "Chrome :2026-02-30, 1d",
            "Chrome :2026-11-23, 2026-11-22",
            "Chrome :t 1, 2026-11-23, 1d",
            "Chrome :done, done, 2026-11-23, 1d",
            "2026-11-23 Chrome :2026-11-23, 1d",
            "Clicks :2026-11-23, 1d",
            "title",
            "axisFormat %Q",
            "axisFormat %%",
            "dateFormat X",
            "dateFormat HH:mm"})
    void aStatementOutsideTheSubsetIsRefused(final String statement) {
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\n    " + statement + "\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("Line 2: ");
        assertThat(MermaidGanttParser.isValid("gantt\n" + statement)).isFalse();
    }

    /// A backslash isn't Mermaid's syntax in a gantt chart's text, so a path from the data keeps its own (seen in a
    /// timeline of file shares and Windows paths, drawn without them).
    @Test
    void backslashesInTextAreKept() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    title Files under C:\\Users\\pat
                    section \\\\fs01\\finance
                    \\\\fs01\\finance\\Board report.docx :2026-11-23, 1d
                    %% events open \\\\fs01\\a | close C:\\b
                    %% about Read from C:\\Users | 2 | \\\\fs01\\a | C:\\b
                """);
        assertThat(gantt.getTitle()).isEqualTo("Files under C:\\Users\\pat");
        final MermaidGantt.Section section = gantt.getSections().getFirst();
        assertThat(section.name()).isEqualTo("\\\\fs01\\finance");
        final MermaidGantt.Task task = section.tasks().getFirst();
        assertThat(task.name()).isEqualTo("\\\\fs01\\finance\\Board report.docx");
        assertThat(task.startEvent()).isEqualTo("open \\\\fs01\\a");
        assertThat(task.endEvent()).isEqualTo("close C:\\b");
        assertThat(task.about().text()).isEqualTo("Read from C:\\Users");
        assertThat(task.about().startDetail()).isEqualTo("\\\\fs01\\a");
    }

    @Test
    void aBlockThatIsntAGanttChartIsRefused() {
        assertThat(MermaidGanttParser.isValid(null)).isFalse();
        assertThat(MermaidGanttParser.isValid("")).isFalse();
        assertThat(MermaidGanttParser.isValid("pie\n  \"a\" : 1")).isFalse();
        assertThat(MermaidGanttParser.isValid("---\ntitle: x\n---\ngantt")).isFalse();
        assertThat(MermaidGanttParser.isValid("graph TD\n  A --> B")).isFalse();
        assertThatThrownBy(() -> MermaidGanttParser.parse("flowchart LR"))
                .hasMessage("Line 1: not a gantt chart: it must start with 'gantt'");
    }

    @Test
    void aDateFormatMustComeBeforeTheTasksAndEachHeaderOnlyOnce() {
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\nt :2026-11-23, 1d\ndateFormat YYYY-MM-DD"))
                .hasMessage("Line 3: the date format must come before the tasks");
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\ntitle a\ntitle b"))
                .hasMessage("Line 3: a second title");
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\ndateFormat YYYY-MM-DD\n"
                                                          + "dateFormat YYYY-MM-DD"))
                .hasMessage("Line 3: a second date format");
    }

    @Test
    void aTimeMustBeInTheChartsDateFormatExactly() {
        assertThat(MermaidGanttParser.isValid("gantt\ndateFormat YYYY-MM-DD HH:mm\nt :2026-11-23, 1d")).isFalse();
        assertThat(MermaidGanttParser.isValid("gantt\ndateFormat YYYY-MM-DD HH:mm\nt :2026-11-23 9:00, 1h"))
                .isFalse();
        assertThat(MermaidGanttParser.isValid("gantt\ndateFormat YYYY-MM-DD HH:mm\nt :2026-11-23 24:00, 1h"))
                .isFalse();
        assertThat(MermaidGanttParser.isValid("gantt\ndateFormat YYYY-MM-DD HH:mm\nt :2026-11-23 09:00, 1h"))
                .isTrue();
    }

    @Test
    void hugeBlocksAreRefusedBeforeTheyCanSlowTheChat() {
        final StringBuilder tasks = new StringBuilder("gantt\n");
        for (int i = 0; i <= MermaidGanttParser.MAX_TASKS; i++) {
            tasks.append("t :2026-11-23, 1d\n");
        }
        assertThatThrownBy(() -> MermaidGanttParser.parse(tasks.toString()))
                .hasMessageContaining("more than " + MermaidGanttParser.MAX_TASKS + " tasks");
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\n" + "x".repeat(MermaidGanttParser.MAX_CHARS)))
                .hasMessage("Longer than " + MermaidGanttParser.MAX_CHARS + " characters");
    }

    @Test
    void namesMermaidWouldReadAsStatementsOrDatesAreTold() {
        assertThat(MermaidGanttParser.startsLikeAStatement("click here")).isTrue();
        assertThat(MermaidGanttParser.startsLikeAStatement("Section 3")).isTrue();
        assertThat(MermaidGanttParser.startsLikeAStatement("GANTT viewer")).isTrue();
        assertThat(MermaidGanttParser.startsLikeAStatement("2026-11-23 report")).isTrue();
        assertThat(MermaidGanttParser.startsLikeAStatement("Chrome")).isFalse();
        assertThat(MermaidGanttParser.startsLikeAStatement("Report 2026-11-23")).isFalse();
        assertThat(MermaidGanttParser.startsLikeAStatement("\u00b7 click here")).isFalse();
    }

    @Test
    void aTasksStartAndEndEventsAreReadFromTheCommentAfterIt() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section host-1
                    logged on :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% events Logon-User | Logoff-User
                    Chrome :2026-11-23 09:10:00, 2026-11-23 09:30:00
                    Copy :milestone, 2026-11-23 09:40:00, 0d
                    %% events File copied |
                    Word :2026-11-23 10:00:00, 2026-11-23 10:30:00
                    %%   events   | Close-Window
                """);

        final List<Task> tasks = gantt.getSections().getFirst().tasks();
        assertThat(tasks).extracting(Task::startEvent)
                .containsExactly("Logon-User", null, "File copied", null);
        assertThat(tasks).extracting(Task::endEvent)
                .containsExactly("Logoff-User", null, null, "Close-Window");
        assertThat(tasks.getFirst().name()).isEqualTo("logged on");
        assertThat(gantt.taskCount()).isEqualTo(4);
    }

    @Test
    void aTasksLevelAndParentAreReadFromTheCommentAfterItAndTheChartIsDrawnALevelAtATime() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section Finance proposal
                    Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 |
                    Real-estate sites :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                    %% events View | View
                    %% level 2 | a1
                    realestate.example :s3, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                    %% level 3 | m1
                    No level :2026-11-23 10:00:00, 2026-11-23 10:30:00
                """);

        final List<Task> tasks = gantt.getSections().getFirst().tasks();
        assertThat(tasks).extracting(Task::level).containsExactly(1, 2, 3, 0);
        assertThat(tasks).extracting(Task::parent).containsExactly(null, "a1", "m1", null);
        assertThat(tasks.get(1).startEvent()).isEqualTo("View");
        assertThat(gantt.maxLevel()).isEqualTo(3);
        // A task of no level in a chart with levels is a detail, of the deepest: never drawn as an activity (chat
        // 197's answer had a span's line copied without its comments).
        assertThat(gantt.atLevel(1).getSections().getFirst().tasks()).extracting(Task::name)
                .containsExactly("Finance proposal");
        assertThat(gantt.atLevel(2).taskCount()).isEqualTo(2);
        assertThat(gantt.atLevel(3).getSections().getFirst().tasks()).extracting(Task::name)
                .endsWith("No level");
        assertThat(MermaidGanttParser.parse(CHART).maxLevel()).isZero();
    }

    @Test
    void aTasksKindIsReadFromItsLevelsThirdPartWhereGiven() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Reviewing :a1, 2026-11-23 09:00:00, 2026-11-23 16:09:00
                    %% level 1 | | activity
                    Searching :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                    %% level 2 | a1 | theme
                    Chrome :s1, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                    %% level 3 | m1 | focus session
                    Unkinded :s2, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                    %% level 3 | m1
                """);

        assertThat(gantt.getSections().getFirst().tasks()).extracting(Task::kind)
                .containsExactly("activity", "theme", "focus session", null);
        assertThat(gantt.getSections().getFirst().tasks()).extracting(Task::parent)
                .containsExactly(null, "a1", "m1", "m1");
    }

    @Test
    void aKindOfNonAsciiLettersIsReadAndItsCharactersByOneRuleTheBrowsersToo() {
        // A user's table's kind in German: read on the server by the JVM's Character.isLetterOrDigit, refused in
        // the browser by GWT's, which knows only ASCII.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Prüfen :a1, 2026-11-23 09:00:00, 2026-11-23 16:09:00
                    %% level 1 | | Überprüfung 2
                    Lesen :s1, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                    %% level 2 | a1 | 読む
                """);
        assertThat(gantt.getSections().getFirst().tasks()).extracting(Task::kind)
                .containsExactly("Überprüfung 2", "読む");

        assertThat("aZ09 -ÀéüÿĀ読".chars().allMatch(c -> MermaidGanttParser.isKindCharacter((char) c))).isTrue();
        // Symbols, punctuation and the wider spaces, ASCII or not, and surrogates (a pair never split by a cut).
        assertThat("_.:·×÷\u00A0\u2003\u2014\u2190\u2211\u2500\u3000\u3001\uFEFF\uD83D\uDE00".chars()
                .noneMatch(c -> MermaidGanttParser.isKindCharacter((char) c))).isTrue();
        assertThatThrownBy(() -> MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Prüfen :a1, 2026-11-23 09:00:00, 2026-11-23 16:09:00
                    %% level 1 | | review · mail
                """)).hasMessageContaining("isn't a kind");
    }

    @Test
    void aTasksSeriesIsReadFromItsSeriesCommentAfterItsLevelAndABlockWithoutOneHasNone() {
        // Decided by the user 2026-11-29: a theme's pieces, each labelled by its own children, name the theme's
        // series, which the chat colours them by.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Build agent, Review PR :a1, 2026-11-23 09:00:00, 2026-11-23 10:00:00
                    %% refs 10:1 |
                    %% level 1 | | theme
                    %% series Browse and build +3
                    %% about Labelled in code | 4 |  |
                    Run tests :a1_2, 2026-11-24 09:00:00, 2026-11-24 10:00:00
                    %% series Browse and build +3
                    Old :a2, 2026-11-24 11:00:00, 2026-11-24 12:00:00
                    %% level 1 |
                """);

        assertThat(gantt.getSections().getFirst().tasks()).extracting(Task::series)
                .containsExactly("Browse and build +3", "Browse and build +3", null);
        assertThat(gantt.getSections().getFirst().tasks().getFirst().about().events()).isEqualTo(4);
    }

    /// A series belongs to the task just before it, once, after its events, refs and level and before its about,
    /// with a name of no syntax.
    @ParameterizedTest
    @ValueSource(strings = {
            "gantt\n%% series a",
            "gantt\nt :2026-11-23, 1d\n%% series",
            "gantt\nt :2026-11-23, 1d\n%% series a\n%% series b",
            "gantt\nt :2026-11-23, 1d\n%% series a\n%% level 1 |",
            "gantt\nt :2026-11-23, 1d\n%% series a\n%% events x | y",
            "gantt\nt :2026-11-23, 1d\n%% about x | 1 |  |\n%% series a",
            "gantt\nt :2026-11-23, 1d\n%% series a;b"})
    void aSeriesOutOfPlaceOrMalformedIsOutsideTheSubset(final String text) {
        assertThatThrownBy(() -> MermaidGanttParser.parse(text)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTasksActionAndWholeNameAreReadFromTheirCommentsAndABlockWithoutThemHasNone() {
        // Decided by the user 2026-11-29: a span's action, which the chat can colour it by, and its whole name where
        // the name on its line was cut.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Execute/Termin…16\\OUTLOOK.EXE :a1, 2026-11-23 09:00:00, 2026-11-23 10:00:00
                    %% level 1 | | theme
                    %% series Mail
                    %% action Execute
                    %% name Execute/Terminate C:\\Program Files\\Office16\\OUTLOOK.EXE
                    %% about Labelled in code | 4 |  |
                    View report :s1, 2026-11-23 09:00:00, 2026-11-23 09:10:00
                    %% level 3 | a1
                    %% action view
                    Old :a2, 2026-11-24 11:00:00, 2026-11-24 12:00:00
                    %% level 1 |
                """);

        assertThat(gantt.getSections().getFirst().tasks()).extracting(Task::action)
                .containsExactly("Execute", "view", null);
        assertThat(gantt.getSections().getFirst().tasks()).extracting(Task::fullName)
                .containsExactly("Execute/Terminate C:\\Program Files\\Office16\\OUTLOOK.EXE", null, null);
        assertThat(gantt.getSections().getFirst().tasks()).extracting(Task::wholeName)
                .containsExactly("Execute/Terminate C:\\Program Files\\Office16\\OUTLOOK.EXE", "View report",
                        "Old");
        assertThat(gantt.getSections().getFirst().tasks().getFirst().about().events()).isEqualTo(4);
    }

    /// An action belongs to the task just before it, once, after its series and before its name and about; a whole
    /// name once, after its action and before its about, of no syntax and at most the longest allowed.
    @ParameterizedTest
    @ValueSource(strings = {
            "gantt\n%% action View",
            "gantt\nt :2026-11-23, 1d\n%% action",
            "gantt\nt :2026-11-23, 1d\n%% action a\n%% action b",
            "gantt\nt :2026-11-23, 1d\n%% action a\n%% series b",
            "gantt\nt :2026-11-23, 1d\n%% action a\n%% level 1 |",
            "gantt\nt :2026-11-23, 1d\n%% about x | 1 |  |\n%% action a",
            "gantt\nt :2026-11-23, 1d\n%% action a;b",
            "gantt\n%% name t",
            "gantt\nt :2026-11-23, 1d\n%% name",
            "gantt\nt :2026-11-23, 1d\n%% name a\n%% name b",
            "gantt\nt :2026-11-23, 1d\n%% name a\n%% action b",
            "gantt\nt :2026-11-23, 1d\n%% about x | 1 |  |\n%% name a",
            "gantt\nt :2026-11-23, 1d\n%% name a#b"})
    void anActionOrNameOutOfPlaceOrMalformedIsOutsideTheSubset(final String text) {
        assertThatThrownBy(() -> MermaidGanttParser.parse(text)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aWholeNamePastTheLongestIsOutsideTheSubset() {
        final String name = "n".repeat(MermaidGanttParser.MAX_NAME_CHARS);

        assertThat(MermaidGanttParser.parse("gantt\nt :2026-11-23, 1d\n%% name " + name).getSections()
                .getFirst().tasks().getFirst().fullName()).isEqualTo(name);
        assertThatThrownBy(() -> MermaidGanttParser.parse("gantt\nt :2026-11-23, 1d\n%% name " + name + "n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("longer than " + MermaidGanttParser.MAX_NAME_CHARS);
    }

    /// A level belongs to the task just before it, once, a number from 1 with an id or nothing after it.
    @ParameterizedTest
    @ValueSource(strings = {
            "gantt\n%% level 1 |",
            "gantt\nt :2026-11-23, 1d\nsection s\n%% level 1 |",
            "gantt\nt :2026-11-23, 1d\n%% level 1 |\n%% level 2 |",
            "gantt\nt :2026-11-23, 1d\n%% level 0 |",
            "gantt\nt :2026-11-23, 1d\n%% level 12 |",
            "gantt\nt :2026-11-23, 1d\n%% level 2",
            "gantt\nt :2026-11-23, 1d\n%% level 2 | not an id",
            "gantt\nt :2026-11-23, 1d\n%% level 2 | a1 | theme | more",
            "gantt\nt :2026-11-23, 1d\n%% level 2 | a1 | the_me"})
    void aLevelOutOfPlaceOrMalformedIsOutsideTheSubset(final String text) {
        assertThatThrownBy(() -> MermaidGanttParser.parse(text)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void whatMoreIsKnownOfATaskIsReadFromItsAboutCommentAfterItsEventsAndLevel() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Searching :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                    %% events View | View
                    %% level 2 | a1
                    %% about the same domain: search.example | 12 |  |
                    Opened report :s3, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                    %% level 3 | m1
                    %% about  |  | Q3 report.docx | Q3 report.docx - Word
                    Plain :2026-11-23 10:00:00, 2026-11-23 10:30:00
                    Nothing known :2026-11-23 10:00:00, 2026-11-23 10:30:00
                    %% about  |  |  |
                """);

        final List<Task> tasks = gantt.getSections().getFirst().tasks();
        assertThat(tasks.getFirst().about())
                .isEqualTo(new MermaidGantt.About("the same domain: search.example", 12, null, null));
        assertThat(tasks.getFirst().startEvent()).isEqualTo("View");
        assertThat(tasks.getFirst().level()).isEqualTo(2);
        assertThat(tasks.get(1).about())
                .isEqualTo(new MermaidGantt.About(null, -1, "Q3 report.docx", "Q3 report.docx - Word"));
        // None, or one saying nothing, is none.
        assertThat(tasks.get(2).about()).isNull();
        assertThat(tasks.get(3).about()).isNull();
        // Kept as the chart is drawn a level at a time.
        assertThat(gantt.atLevel(2).getSections().getFirst().tasks().getFirst().about().events()).isEqualTo(12);
    }

    @Test
    void aTasksActiveTimeIsReadFromItsAboutCommentsFifthPartWhereGiven() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Reviewing :a1, 2026-11-23 09:00:00, 2026-11-23 16:09:00
                    %% level 1 |
                    %% about the mailbox | 34 |  |  | 2520
                    Searching :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                    %% level 2 | a1
                    %% about the same domain | 12 |  |
                    Only active :m2, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                    %% about  |  |  |  | 60
                """);

        final List<Task> tasks = gantt.getSections().getFirst().tasks();
        assertThat(tasks.getFirst().about())
                .isEqualTo(new MermaidGantt.About("the mailbox", 34, null, null, 2_520));
        // Not given: not known.
        assertThat(tasks.get(1).about().activeSeconds()).isEqualTo(-1);
        // An about comment saying only its active time says something.
        assertThat(tasks.get(2).about()).isEqualTo(new MermaidGantt.About(null, -1, null, null, 60));
    }

    /// An about comment belongs to the task just before it (after its events and level), once, has its four parts
    /// (then at most its active seconds and its events during it, each a count), a count of events, only text, and
    /// is no longer than the most.
    @ParameterizedTest
    @ValueSource(strings = {
            "gantt\n%% about a | 1 | b | c",
            "gantt\nt :2026-11-23, 1d\nsection s\n%% about a | 1 | b | c",
            "gantt\nt :2026-11-23, 1d\n%% about a | 1 | b | c\n%% about a | 1 | b | c",
            "gantt\nt :2026-11-23, 1d\n%% about a | 1 | b | c\n%% events a | b",
            "gantt\nt :2026-11-23, 1d\n%% about a | 1 | b | c\n%% level 1 |",
            "gantt\nt :2026-11-23, 1d\n%% about a | 1 | b",
            "gantt\nt :2026-11-23, 1d\n%% about a | 1 | b | c | d",
            "gantt\nt :2026-11-23, 1d\n%% about a | 1 | b | c | 60 | 2 | 3",
            "gantt\nt :2026-11-23, 1d\n%% about a | 1 | b | c | 60 | some",
            "gantt\nt :2026-11-23, 1d\n%% about a | 1 | b | c | -60",
            "gantt\nt :2026-11-23, 1d\n%% about a | many | b | c",
            "gantt\nt :2026-11-23, 1d\n%% about a | -1 | b | c",
            "gantt\nt :2026-11-23, 1d\n%% about <b>a</b> | 1 | b | c",
            "gantt\nt :2026-11-23, 1d\n%% about a # b | 1 | b | c",
            "gantt\nt :2026-11-23, 1d\n%%about a | 1 | b | c"})
    void anAboutCommentOutOfPlaceOrMalformedIsOutsideTheSubset(final String block) {
        assertThat(MermaidGanttParser.isValid(block)).isFalse();
    }

    @Test
    void anAboutCommentLongerThanTheMostIsOutsideTheSubset() {
        final String longest = "x".repeat(MermaidGanttParser.MAX_ABOUT_CHARS - " | 1 | b | c".length() - 1);

        assertThat(MermaidGanttParser.isValid("gantt\nt :2026-11-23, 1d\n%% about " + longest + " | 1 | b | c"))
                .isTrue();
        assertThat(MermaidGanttParser.isValid("gantt\nt :2026-11-23, 1d\n%% about " + longest + "xx | 1 | b | c"))
                .isFalse();
    }

    @Test
    void aBlockWithoutEventsHasNone() {
        final MermaidGantt gantt = MermaidGanttParser.parse(CHART);

        gantt.getSections().forEach(section -> section.tasks().forEach(task -> {
            assertThat(task.startEvent()).isNull();
            assertThat(task.endEvent()).isNull();
        }));
    }

    /// Events belong to the task just before them, once, and hold only text.
    @ParameterizedTest
    @ValueSource(strings = {
            "gantt\n%% events a | b",
            "gantt\nsection s\n%% events a | b",
            "gantt\nt :2026-11-23, 1d\nsection s\n%% events a | b",
            "gantt\nt :2026-11-23, 1d\n%% events a | b\n%% events c | d",
            "gantt\nt :2026-11-23, 1d\n%% events a",
            "gantt\nt :2026-11-23, 1d\n%% events a | b | c",
            "gantt\nt :2026-11-23, 1d\n%% events a # b | c",
            "gantt\nt :2026-11-23, 1d\n%% events a % b | c",
            "gantt\nt :2026-11-23, 1d\n%% events a ; b | c",
            "gantt\nt :2026-11-23, 1d\n%% events <b>a</b> | c",
            "gantt\nt :2026-11-23, 1d\n%%events a | b",
            "gantt\nt :2026-11-23, 1d\n%% event a | b",
            "gantt\nt :2026-11-23, 1d\n%%{init: {}}%% events a | b"})
    void eventsOutsideTheSubsetAreRefused(final String block) {
        assertThat(MermaidGanttParser.isValid(block)).isFalse();
    }

    @Test
    void anEventsLineWithNeitherNameIsLikeNone() {
        final Task task = MermaidGanttParser.parse("gantt\nt :2026-11-23, 1d\n%% events  | ")
                .getSections().getFirst().tasks().getFirst();

        assertThat(task.startEvent()).isNull();
        assertThat(task.endEvent()).isNull();
    }

    @Test
    void aTasksEventsInStroomAreReadFromItsRefsCommentAfterItsEvents() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Word :a1, 2026-11-23 09:00:00, 2026-11-23 09:30:00
                    %% events Open-File | Close-File
                    %% refs 1234:5 | 1234:9
                    %% level 1 |
                    Opened :2026-11-23 10:00:00, 2026-11-23 10:30:00
                    %% refs 77:1 |
                    Closed :2026-11-23 11:00:00, 2026-11-23 11:30:00
                    %% refs  | 78:2
                    Copy :milestone, 2026-11-23 12:00:00, 0d
                    %% events Copy-File |
                    %% refs 99:3 |
                    Plain :2026-11-23 13:00:00, 2026-11-23 13:30:00
                """);
        final List<Task> tasks = gantt.getSections().getFirst().tasks();

        assertThat(tasks.get(0).startRef()).isEqualTo(new MermaidGantt.Ref(1234, 5));
        assertThat(tasks.get(0).endRef()).isEqualTo(new MermaidGantt.Ref(1234, 9));
        // The level after it still read.
        assertThat(tasks.get(0).level()).isEqualTo(1);
        assertThat(tasks.get(1).startRef()).isEqualTo(new MermaidGantt.Ref(77, 1));
        assertThat(tasks.get(1).endRef()).isNull();
        assertThat(tasks.get(2).startRef()).isNull();
        assertThat(tasks.get(2).endRef()).isEqualTo(new MermaidGantt.Ref(78, 2));
        // A marker's own event is its start's; it has no end.
        assertThat(tasks.get(3).refOf(true)).isEqualTo(new MermaidGantt.Ref(99, 3));
        assertThat(tasks.get(3).refOf(false)).isNull();
        // A task without the comment has none to open.
        assertThat(tasks.get(4).startRef()).isNull();
        assertThat(tasks.get(4).endRef()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "gantt\n%% refs 1:2 | 1:3",
            "gantt\nt :2026-11-23, 1d\n%% refs 1:2 | 1:3\n%% refs 1:2 | 1:3",
            "gantt\nt :2026-11-23, 1d\n%% level 1 |\n%% refs 1:2 | 1:3",
            "gantt\nt :2026-11-23, 1d\n%% about a | 1 |  |\n%% refs 1:2 | 1:3",
            "gantt\nt :2026-11-23, 1d\n%% refs 1:2 | 1:3\n%% events a | b",
            "gantt\nt :2026-11-23, 1d\n%% refs 1:2",
            "gantt\nt :2026-11-23, 1d\n%% refs 1:2 | 1:3 | 1:4",
            "gantt\nt :2026-11-23, 1d\n%% refs 12 | 1:3",
            "gantt\nt :2026-11-23, 1d\n%% refs 0:1 | 1:3",
            "gantt\nt :2026-11-23, 1d\n%% refs 1:-2 | 1:3",
            "gantt\nt :2026-11-23, 1d\n%% refs a:b | 1:3",
            "gantt\nt :2026-11-23, 1d\n%% refs 1:2:3 | 1:3",
            "gantt\nt :2026-11-23, 1d\n%% refs 1234567890123456789:1 | 1:3",
            "gantt\nt :2026-11-23, 1d\n%%refs 1:2 | 1:3",
            "gantt\nm :milestone, 2026-11-23, 0d\n%% refs 1:2 | 1:3"})
    void refsOutOfPlaceOrMalformedAreOutsideTheSubset(final String block) {
        assertThat(MermaidGanttParser.isValid(block)).isFalse();
    }

    @Test
    void anEventInStroomIsReadFromItsStreamIdAndEventIdOnly() {
        assertThat(MermaidGantt.Ref.parse(" 12:345 ")).isEqualTo(new MermaidGantt.Ref(12, 345));
        assertThat(MermaidGantt.Ref.parse("12:345").text()).isEqualTo("12:345");
        assertThat(MermaidGantt.Ref.parse(null)).isNull();
        assertThat(MermaidGantt.Ref.parse("")).isNull();
        assertThat(MermaidGantt.Ref.parse("12")).isNull();
        assertThat(MermaidGantt.Ref.parse("12:")).isNull();
        assertThat(MermaidGantt.Ref.parse(":3")).isNull();
        assertThat(MermaidGantt.Ref.parse("0:3")).isNull();
        assertThat(MermaidGantt.Ref.parse("e12")).isNull();
        assertThat(MermaidGantt.Ref.parse("12:3.5")).isNull();
    }

    private static long millis(final String localTime) {
        return LocalDateTime.parse(localTime).toInstant(ZoneOffset.UTC).toEpochMilli();
    }
}
