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

import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiChartMarkers;
import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGanttParser;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// gantt_chart on a workspace table: the marker to place in the reply (the chart's block kept with the result, for the
/// chat to draw there), what was folded, the zone its times are in, and that the chat draws only timelines.
class TestGanttChartTool {

    private static final int CHAT = 1;
    private static final String TABLE = "/outputs/sessions.csv";

    @TempDir
    Path tempDir;

    private FakeTabWorkspace files;
    private GanttChartTool tool;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse(TABLE), """
                Start,End,Application,Host
                2026-11-23T09:00:00.000Z,2026-11-23T09:30:00.000Z,Chrome,host-1
                2026-11-23T09:31:00.000Z,2026-11-23T09:40:00.000Z,Chrome,host-1
                2026-11-23T09:45:00.000Z,,USB copy,host-1
                2026-11-23 10:00:00,1795429260000,Word,host-2
                not a time,2026-11-23T11:00:00.000Z,Excel,host-2
                2026-11-23T12:00:00.000Z,2026-11-23T11:00:00.000Z,Outlook,host-2
                """, null);
        tool = new GanttChartTool(files.workspace());
    }

    @Test
    void aTableIsDrawnAsAMarkerForTheReplyItsChartKeptWithTheResultSayingWhatWasFoldedAndTheZone() {
        final ToolResult drawn = call("{\"path\":\"" + TABLE + "\",\"start\":\"Start\",\"end\":\"End\","
                                      + "\"label\":\"Application\",\"lane\":\"host\",\"title\":\"alice's day\","
                                      + "\"time_zone\":\"Europe/London\"}");
        final String result = drawn.text();

        // Chat 197: the model retyped a 46,000-character block; it is given a marker of it instead, the block kept
        // with the result for the chat to draw where the marker is put.
        assertThat(drawn.charts()).hasSize(1);
        final Map.Entry<String, String> chart = drawn.charts().entrySet().iterator().next();
        assertThat(chart.getKey()).matches("[0-9a-f]{" + GanttChartTool.CHART_ID_LENGTH + "}");
        assertThat(result)
                .startsWith("Put " + AiChartMarkers.marker(chart.getKey()) + GanttChartTool.PLACE_MARKER + "\n\n")
                .doesNotContain("```", "gantt\n", "section host-1");
        assertThat(chart.getValue()).isEqualTo("""
                        gantt
                            title alices day (2026-11-23 09:00 – 2026-11-23 10:21 (GMT +00:00))
                            dateFormat YYYY-MM-DD HH:mm:ss
                            axisFormat %H:%M
                            %% table /outputs/sessions.csv
                            section host-1
                            Chrome :2026-11-23 09:00:00, 2026-11-23 09:40:00
                            USB copy :active, 2026-11-23 09:45:00, 2026-11-23 10:21:00
                            section host-2
                            Word :2026-11-23 10:00:00, 2026-11-23 10:21:00
                        """);
        assertThat(result)
                // A row with no end, still open: drawn to the end of the data's time (Word's end), tagged active
                // (decided by the user 2026-11-27, as the dashboard's chart draws it).
                .contains("- Drew 1 row(s) with no end in End to the end of the data's time, marked active (still "
                          + "open).")
                .contains("3 bar(s) and 0 marker(s) in 2 section(s), from 6 row(s) of " + TABLE
                          + ", the whole table. Folded to stay readable (say so with the chart):")
                .contains("- Left out 1 row(s) with no time in Start that could be read.")
                .contains("- Left out 1 row(s) ending before they start.")
                .contains("- Merged 1 bar(s) into the bar before of the same label in the same lane")
                .contains("Times are in Europe/London (")
                .endsWith(GanttChartTool.CHAT_DRAWS);
        assertThat(MermaidGanttParser.parse(chart.getValue()).taskCount()).isEqualTo(3);
        // The same chart drawn again has the same id; another chart another.
        assertThat(call("{\"path\":\"" + TABLE + "\",\"start\":\"Start\",\"end\":\"End\","
                        + "\"label\":\"Application\",\"lane\":\"host\",\"title\":\"alice's day\","
                        + "\"time_zone\":\"Europe/London\"}").charts()).isEqualTo(drawn.charts());
        assertThat(call("{\"path\":\"" + TABLE + "\",\"start\":\"Start\",\"label\":\"Application\"}").charts())
                .doesNotContainKey(chart.getKey());
    }

    @Test
    void laneNoneDrawsEveryRowInOneLaneWithNoDaySections() {
        // Chat 197 (2026-11-29): "a continuous timeline with a single lane".
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/days.csv"), """
                Start,End,Application
                2026-11-23T09:00:00.000Z,2026-11-23T09:30:00.000Z,Chrome
                2026-11-24T09:00:00.000Z,2026-11-24T09:30:00.000Z,Word
                """, null);

        final String chart = chart(call("{\"path\":\"/outputs/days.csv\",\"start\":\"Start\",\"end\":\"End\","
                                        + "\"label\":\"Application\",\"lane\":\"none\",\"time_zone\":\"UTC\"}"));

        assertThat(chart).containsOnlyOnce("    section ").contains("    section All\n")
                .doesNotContain("section 2026-");
        assertThat(MermaidGanttParser.parse(chart).getSections()).singleElement()
                .satisfies(section -> assertThat(section.tasks()).hasSize(2));
        // Without it, a lane per day.
        assertThat(chart(call("{\"path\":\"/outputs/days.csv\",\"start\":\"Start\",\"end\":\"End\","
                              + "\"label\":\"Application\",\"time_zone\":\"UTC\"}")))
                .contains("section 2026-11-23 Mon", "section 2026-11-24 Tue");
    }

    @Test
    void aFailedCallHasNoChart() {
        final ToolResult refused = call("{\"path\":\"" + TABLE + "\",\"start\":\"Begin\",\"label\":\"Application\"}");

        assertThat(refused.isError()).isTrue();
        assertThat(refused.charts()).isEmpty();
    }

    @Test
    void withoutAZoneTheUsersPreferenceIsUsedOrUtcSayingSo() {
        final ToolResult drawn = call("{\"path\":\"" + TABLE + "\",\"start\":\"Start\",\"label\":\"Application\"}");

        assertThat(chart(drawn))
                .contains("title Timeline (2026-11-23 09:00 – 2026-11-23 12:00 (UTC))")
                .contains("section 2026-11-23 Mon")
                // No end column: every row is a marker.
                .contains("Chrome :milestone, 2026-11-23 09:00:00, 0d");
        assertThat(drawn.text()).contains(UserTimeZones.PREFERENCE_NOT_KNOWN);
    }

    @Test
    void aColumnThatIsntThereOrATableWithNoTimesIsRefusedSayingWhatThereIs() {
        assertThat(run("{\"path\":\"" + TABLE + "\",\"start\":\"Begin\",\"label\":\"Application\"}"))
                .isEqualTo("Error: There is no column 'Begin'. The columns are: Start, End, Application, Host.");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"start\":\"Host\",\"label\":\"Application\"}"))
                .isEqualTo("Error: No row of " + TABLE + " has a start time that could be read in Host, so there "
                           + "is nothing to draw.");
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/empty.csv"), "Start,Application\n", null);
        assertThat(run("{\"path\":\"/outputs/empty.csv\",\"start\":\"Start\",\"label\":\"Application\"}"))
                .isEqualTo("Error: /outputs/empty.csv has no rows, so there is nothing to draw.");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"label\":\"Application\"}"))
                .isEqualTo("Error: Give start: the column of the table to use.");
        assertThat(run("{\"path\":\"/outputs/events.json\",\"start\":\"a\",\"label\":\"b\"}"))
                .startsWith("Error: /outputs/events.json is JSON, not a table");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"start\":\"Start\",\"label\":\"Application\","
                       + "\"time_zone\":\"Mars/Olympus\"}"))
                .startsWith("Error: unknown time zone 'Mars/Olympus'");
    }

    @Test
    void theColumnsOfEachRowsStartAndEndEventsAreNamedAfterItsBar() {
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/spans.csv"), """
                start,end,label,lane,start_event,end_event
                2026-11-23T09:00:00Z,2026-11-23T17:00:00Z,logged on,host-1,Logon-User,Logoff-User
                2026-11-23T10:00:00Z,2026-11-23T10:30:00Z,Word,host-1,,
                """, null);

        final String chart = chart(call("{\"path\":\"/outputs/spans.csv\",\"start\":\"start\",\"end\":\"end\","
                                        + "\"label\":\"label\",\"lane\":\"lane\",\"start_event\":\"start_event\","
                                        + "\"end_event\":\"end_event\",\"time_zone\":\"UTC\"}"));

        assertThat(chart).endsWith("""
                    logged on :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% events Logon-User | Logoff-User
                    Word :2026-11-23 10:00:00, 2026-11-23 10:30:00
                """);
        assertThat(run("{\"path\":\"/outputs/spans.csv\",\"start\":\"start\",\"label\":\"label\","
                       + "\"start_event\":\"first\"}"))
                .startsWith("Error: There is no column 'first'.");
    }

    @Test
    void theColumnsOfTheEventsInStroomEachRowStartsAndEndsAtAreWrittenForTheChatToOpen() {
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/spans.csv"), """
                start,end,label,lane,start_ref,end_ref
                2026-11-23T09:00:00Z,2026-11-23T17:00:00Z,logged on,host-1,10:1,10:9
                2026-11-23T10:00:00Z,2026-11-23T10:30:00Z,Word,host-1,,
                2026-11-23T11:00:00Z,2026-11-23T11:30:00Z,Excel,host-1,not a ref,e12
                2026-11-23T12:00:00Z,,Copy,host-1,11:4,11:5
                """, null);

        final String chart = chart(call("{\"path\":\"/outputs/spans.csv\",\"start\":\"start\",\"end\":\"end\","
                                        + "\"label\":\"label\",\"lane\":\"lane\",\"time_zone\":\"UTC\"}"));

        assertThat(chart).contains("""
                    logged on :2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% refs 10:1 | 10:9
                    Word :2026-11-23 10:00:00, 2026-11-23 10:30:00
                    Excel :2026-11-23 11:00:00, 2026-11-23 11:30:00
                """);
        // Still open: its start's event, and none ends it.
        assertThat(chart).contains("""
                    %% refs 11:4 |
                """);
    }

    @Test
    void aTableOfEventsHasEachRowsOwnEventOpenedFromItsMarker() {
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/events.csv"), """
                time,title,StreamId,EventId
                2026-11-23T09:00:00Z,Logon,10,1
                2026-11-23T09:10:00Z,Copy,,
                """, null);

        final String chart = chart(call("{\"path\":\"/outputs/events.csv\",\"start\":\"time\","
                                        + "\"label\":\"title\",\"time_zone\":\"UTC\"}"));

        assertThat(chart).contains("""
                    Logon :milestone, 2026-11-23 09:00:00, 0d
                    %% refs 10:1 |
                    Copy :milestone, 2026-11-23 09:10:00, 0d
                """);
    }

    @Test
    void aLevelsTablesDescriptionHowEventsAndDetailsAreWrittenForTheChatToShowOnABar() {
        // As a timeline's levels table has them: the model's reason before code's rule, a count of events, and what
        // a finest span's start and end events were of.
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/levels.csv"), """
                id,level,parent,start,end,bar_label,lane,how,events,reason,start_detail,end_detail
                a1,1,,2026-11-23T09:00:00Z,2026-11-23T12:00:00Z,Finance,day,characterisation,20,month-end work,,
                m1,2,a1,2026-11-23T09:10:00Z,2026-11-23T09:40:00Z,Searching,day,the same domain: search.example,12,,,
                s3,3,m1,2026-11-23T09:10:00Z,2026-11-23T09:20:00Z,Report,day,pair,2,,Q3 report.docx,Q3 - Word
                s4,3,m1,2026-11-23T09:20:00Z,2026-11-23T09:30:00Z,Other,day,,n/a,,,
                """, null);

        final String result = chart(call("{\"path\":\"/outputs/levels.csv\",\"start\":\"start\",\"end\":\"end\","
                                         + "\"label\":\"bar_label\",\"lane\":\"lane\",\"time_zone\":\"UTC\"}"));

        assertThat(result).contains("%% level 1 |\n    %% about month-end work | 20 |  |\n",
                "%% level 2 | a1\n    %% about the same domain: search.example | 12 |  |\n",
                "%% level 3 | m1\n    %% about pair | 2 | Q3 report.docx | Q3 - Word\n");
        // A count that isn't one, and no text, say nothing.
        assertThat(result).endsWith("%% level 3 | m1\n");
        assertThat(MermaidGanttParser.parse(result).taskCount()).isEqualTo(4);
    }

    @Test
    void aLevelsTablesKindAndActiveMinutesAreWrittenForTheChatToColourAndShowOnABar() {
        // An activity of seven hours, 42 minutes of it active; each row's kind for the chat to colour it by.
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/levels.csv"), """
                id,level,parent,start,end,bar_label,lane,kind,description,active_minutes
                a1,1,,2026-11-23T09:00:00Z,2026-11-23T16:09:00Z,Finance,day,activity,month-end work,42
                m1,2,a1,2026-11-23T09:10:00Z,2026-11-23T09:40:00Z,Searching,day,theme,,12.5
                s3,3,m1,2026-11-23T09:10:00Z,2026-11-23T09:20:00Z,Report,day,focus session,,
                s4,3,m1,2026-11-23T09:20:00Z,2026-11-23T09:30:00Z,Odd,day,"<b>odd; kind</b>",,n/a
                """, null);

        final String result = chart(call("{\"path\":\"/outputs/levels.csv\",\"start\":\"start\",\"end\":"
                                          + "\"end\",\"label\":\"bar_label\",\"lane\":\"lane\",\"time_zone\":"
                                          + "\"UTC\"}"));

        assertThat(result).contains("%% level 1 | | activity\n    %% about month-end work |  |  |  | 2520\n",
                "%% level 2 | a1 | theme\n    %% about |  |  |  | 750\n",
                "%% level 3 | m1 | focus session\n",
                // A kind's syntax taken out; minutes that aren't a number say nothing.
                "%% level 3 | m1 | b odd kind b\n");
        final MermaidGantt gantt = MermaidGanttParser.parse(result);
        assertThat(gantt.getSections().getFirst().tasks().getFirst().about().activeSeconds()).isEqualTo(2_520);
        assertThat(gantt.getSections().getFirst().tasks()).extracting(MermaidGantt.Task::id,
                        MermaidGantt.Task::kind)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("a1", "activity"),
                        org.assertj.core.groups.Tuple.tuple("m1", "theme"),
                        org.assertj.core.groups.Tuple.tuple("s3", "focus session"),
                        org.assertj.core.groups.Tuple.tuple("s4", "b odd kind b"));
    }

    @Test
    void aPeriodsEventsDuringItAreWrittenForTheChatToCountAndList() {
        // Decided by the user 2026-11-29: a period (a VPN connect to its disconnect) is made of its two events, and
        // its tooltip counts the events during it, as its events table lists them.
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/spans.csv"), """
                span,start,end,label,lane,events,start_detail,end_detail,events_during
                pr1,2026-11-23T09:00:00Z,2026-11-23T17:00:00Z,Remote session,ns-gw01,2,Connect,Disconnect,193
                s1,2026-11-23T09:10:00Z,2026-11-23T09:20:00Z,Edit report,ws-01,4,,,
                """, null);

        final String result = chart(call("{\"path\":\"/outputs/spans.csv\",\"start\":\"start\",\"end\":"
                                          + "\"end\",\"label\":\"label\",\"lane\":\"lane\",\"time_zone\":"
                                          + "\"UTC\"}"));

        assertThat(result).contains("%% about | 2 | Connect | Disconnect |  | 193\n");
        final MermaidGantt gantt = MermaidGanttParser.parse(result);
        assertThat(gantt.getSections()).flatExtracting(MermaidGantt.Section::tasks)
                .extracting(task -> task.about().events(), task -> task.about().during())
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(2, 193),
                        org.assertj.core.groups.Tuple.tuple(4, -1));
    }

    @Test
    void aLevelsTablesThemeLabelIsEachRowsSeriesAndATableWithoutLevelsHasNone() {
        // Decided by the user 2026-11-29: a theme's pieces, each labelled by its own children, are one label and
        // colour, the theme's (its theme_label); a table without levels (spans.csv has a theme_label too) as before.
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/levels.csv"), """
                id,level,parent,theme,theme_label,start,end,bar_label,lane
                a1,1,,a1,Browse and build +3,2026-11-23T09:00:00Z,2026-11-23T10:00:00Z,Build agent,ws-01
                a1_2,1,,a1,Browse and build +3,2026-11-24T09:00:00Z,2026-11-24T10:00:00Z,Run tests,ws-01
                s1,3,a1_2,a1,Browse and build +3,2026-11-24T09:10:00Z,2026-11-24T09:20:00Z,Edit notes,ws-01
                """, null);
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/spans.csv"), """
                span,start,end,label,lane,theme_label
                s1,2026-11-23T09:00:00Z,2026-11-23T10:00:00Z,Edit notes,ws-01,Browse and build +3
                """, null);

        final String levels = chart(call("{\"path\":\"/outputs/levels.csv\",\"start\":\"start\",\"end\":"
                                          + "\"end\",\"label\":\"bar_label\",\"lane\":\"lane\",\"time_zone\":"
                                          + "\"UTC\"}"));
        final String spans = chart(call("{\"path\":\"/outputs/spans.csv\",\"start\":\"start\",\"end\":"
                                         + "\"end\",\"label\":\"label\",\"lane\":\"lane\",\"time_zone\":"
                                         + "\"UTC\"}"));

        assertThat(MermaidGanttParser.parse(levels).getSections()).flatExtracting(MermaidGantt.Section::tasks)
                .extracting(MermaidGantt.Task::name, MermaidGantt.Task::series)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Build agent", "Browse and build +3"),
                        org.assertj.core.groups.Tuple.tuple("Run tests", "Browse and build +3"),
                        org.assertj.core.groups.Tuple.tuple("Edit notes", null));
        assertThat(spans).doesNotContain("%% series");
    }

    @Test
    void aLevelsTablesActionIsEachRowsActionAndATableWithoutLevelsHasNone() {
        // Decided by the user 2026-11-29: the chat's "By action" colours, from the timeline's levels table; the spans
        // table's own action column (a pair's types) isn't a level's, so it is drawn as before.
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/levels.csv"), """
                id,level,parent,start,end,bar_label,lane,action
                a1,1,,2026-11-23T09:00:00Z,2026-11-23T10:00:00Z,Browse,ws-01,View
                m1,2,a1,2026-11-23T09:00:00Z,2026-11-23T09:30:00Z,Fetch,ws-01,Download
                e1,3,m1,2026-11-23T09:05:00Z,2026-11-23T09:05:00Z,Get report,ws-01,Download
                s1,3,m1,2026-11-23T09:10:00Z,2026-11-23T09:20:00Z,Idle,ws-01,
                """, null);
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/spans.csv"), """
                span,start,end,label,lane,action
                s1,2026-11-23T09:00:00Z,2026-11-23T10:00:00Z,Edit notes,ws-01,Open-File/Close-File
                """, null);

        final String levels = chart(call("{\"path\":\"/outputs/levels.csv\",\"start\":\"start\",\"end\":"
                                          + "\"end\",\"label\":\"bar_label\",\"lane\":\"lane\",\"time_zone\":"
                                          + "\"UTC\"}"));
        final String spans = chart(call("{\"path\":\"/outputs/spans.csv\",\"start\":\"start\",\"end\":"
                                         + "\"end\",\"label\":\"label\",\"lane\":\"lane\",\"time_zone\":"
                                         + "\"UTC\"}"));

        assertThat(MermaidGanttParser.parse(levels).getSections()).flatExtracting(MermaidGantt.Section::tasks)
                .extracting(MermaidGantt.Task::name, MermaidGantt.Task::action)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("Browse", "View"),
                        org.assertj.core.groups.Tuple.tuple("Fetch", "Download"),
                        org.assertj.core.groups.Tuple.tuple("Get report", "Download"),
                        org.assertj.core.groups.Tuple.tuple("Idle", null));
        assertThat(spans).doesNotContain("%% action");
    }

    @Test
    void aBarsWholeNameIsWrittenOnlyWhereItsNameWasCutAndCutFromTheMiddleToTheLongest() {
        // Decided by the user 2026-11-29: the chat's pinned tooltip and its copy button show a bar's whole name,
        // at most 100 characters, cut from the middle past that.
        final String cut = "Execute/Terminate C:\\Program Files\\Microsoft Office\\root\\Office16\\OUTLOOK.EXE";
        final String long1 = "View " + "a".repeat(100) + " end";
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/levels.csv"), "id,level,parent,start,end,"
                                                                                          + "bar_label,lane\n"
                + "a1,1,,2026-11-23T09:00:00Z,2026-11-23T10:00:00Z,\"" + cut + "\",ws-01\n"
                + "a2,1,,2026-11-23T11:00:00Z,2026-11-23T12:00:00Z,Short name,ws-01\n"
                + "a3,1,,2026-11-23T13:00:00Z,2026-11-23T14:00:00Z," + long1 + ",ws-01\n", null);

        final String levels = chart(call("{\"path\":\"/outputs/levels.csv\",\"start\":\"start\",\"end\":"
                                          + "\"end\",\"label\":\"bar_label\",\"lane\":\"lane\",\"time_zone\":"
                                          + "\"UTC\"}"));

        final List<MermaidGantt.Task> tasks = MermaidGanttParser.parse(levels).getSections().stream()
                .flatMap(section -> section.tasks().stream()).toList();
        assertThat(tasks).extracting(MermaidGantt.Task::name).allSatisfy(name ->
                assertThat(name).hasSizeLessThanOrEqualTo(GanttCharts.MAX_LABEL_CHARS));
        // Its colon kept, which a task's name can't hold.
        assertThat(tasks.get(0).fullName()).isEqualTo(cut);
        assertThat(tasks.get(1).fullName()).isNull();
        assertThat(tasks.get(1).wholeName()).isEqualTo("Short name");
        assertThat(tasks.get(2).fullName()).hasSize(MermaidGanttParser.MAX_NAME_CHARS).startsWith("View aaa")
                .endsWith("aa end").contains("…");
        // Written for the two cut only.
        assertThat(levels.split("%% name ", -1)).hasSize(3);
    }

    @Test
    void aLaneOfDatesIsDrawnAsTheDaysOfTheChartsZoneAsItsTimesAre() {
        // Days cut at UTC midnight, drawn in Sydney (11 hours ahead): the 11:00 cut is merged away.
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/activities.csv"), """
                activity_label,day,start,end
                Forecast,2026-10-26,2026-10-26T21:40:00Z,2026-10-27T00:00:00Z
                Forecast,2026-10-27,2026-10-27T00:00:00Z,2026-10-27T05:20:00Z
                Mail,2026-10-27,2026-10-27T21:50:00Z,2026-10-27T23:00:00Z
                """, null);

        final ToolResult drawn = call("{\"path\":\"/outputs/activities.csv\",\"start\":\"start\",\"end\":\"end\","
                                      + "\"label\":\"activity_label\",\"lane\":\"day\","
                                      + "\"time_zone\":\"Australia/Sydney\"}");

        assertThat(chart(drawn))
                .contains("""
                            section 2026-10-27 Tue
                            Forecast :2026-10-27 08:40:00, 2026-10-27 16:20:00
                            section 2026-10-28 Wed
                            Mail :2026-10-28 08:50:00, 2026-10-28 10:00:00
                        """)
                .doesNotContain("section 2026-10-26");
        assertThat(drawn.text())
                .contains("- The lane day holds dates, so its sections are the days in Australia/Sydney, as the "
                          + "bars' times are.");
        // A lane of anything else is kept as it is.
        final ToolResult kept = call("{\"path\":\"/outputs/activities.csv\",\"start\":\"start\",\"end\":\"end\","
                                     + "\"label\":\"day\",\"lane\":\"activity_label\","
                                     + "\"time_zone\":\"Australia/Sydney\"}");
        assertThat(chart(kept)).contains("section Forecast");
        assertThat(kept.text()).doesNotContain("holds dates");
    }

    @Test
    void itIsOnlyOfferedInTheChatAndOnlyReads() {
        assertThat(tool.isChatOnly()).isTrue();
        assertThat(tool.isReadOnly()).isTrue();
        assertThat(tool.execute(ToolCalls.call(GanttChartTool.NAME, "{}"), ToolCalls.outsideChat()).text())
                .contains("only");
        // The rule for choosing between the chat and a dashboard is in what the chat's model is told.
        assertThat(tool.definition().description())
                .contains("ask them (ask_user): in the chat, or a dashboard")
                .contains("offer only a dashboard (propose_dashboard");
    }

    private String run(final String arguments) {
        return call(arguments).text();
    }

    private ToolResult call(final String arguments) {
        return tool.execute(ToolCalls.call(GanttChartTool.NAME, arguments), ToolCalls.inChat(CHAT,
                files.workspace()));
    }

    // The one chart a result keeps, its marker in its text.
    private static String chart(final ToolResult result) {
        assertThat(result.charts()).hasSize(1);
        final Map.Entry<String, String> chart = result.charts().entrySet().iterator().next();
        assertThat(result.text()).contains(AiChartMarkers.marker(chart.getKey()));
        return chart.getValue();
    }
}
