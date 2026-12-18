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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.TabSnapshots.StoredTabSnapshot;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.FormAnswers;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.propose.ProposeCodeChangeTool;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.vis.ChartLibraries;
import stroom.ai.impl.vis.ChartLibraries.EChartsInstall;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dataconnection.shared.CsvSettings;
import stroom.dataconnection.shared.DataColumn;
import stroom.dataconnection.shared.DataColumnType;
import stroom.dataconnection.shared.DataConnectionDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.explorer.shared.ExplorerConstants;
import stroom.explorer.shared.ExplorerNode;
import stroom.script.shared.ScriptDoc;
import stroom.util.json.JsonUtil;
import stroom.visualisation.shared.VisualisationDoc;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// propose_timeline_dashboard: the button it offers for a timeline the chat built (the table's hash, its rows, the
/// chart's columns, its name numbered past an earlier build's), the folder asked (the attached dashboard's
/// suggested), and what it refuses: no timeline, an empty table, a folder the user can't create in, a Data
/// Connection of no build of theirs to rewrite, no ECharts.
@SuppressWarnings("unchecked")
class TestProposeTimelineDashboardTool {

    private static final int CHAT = 7;
    private static final String FOLDER_PATH = "/Investigations/Case 12";
    private static final DocRef FOLDER = new DocRef(ExplorerConstants.FOLDER_TYPE,
            "0f5b7a2e-6a1d-4c3b-9d7e-2a1b3c4d5e6f", "Case 12");
    private static final DocRef SCRIPT = new DocRef(ScriptDoc.TYPE, "echarts-uuid", "ECharts");
    private static final String SPANS = "/outputs/timelines/jsmith/spans.csv";
    private static final String CSV = String.join(",", TimelineTables.SPAN_COLUMNS) + "\r\n"
                                      + "s1,2026-11-10T09:00:00Z,2026-11-10T09:20:00Z,WINWORD.EXE,Focus,ws-01,focus,"
                                      + ",,ws-01,Endpoint,3,focus,,actor\r\n"
                                      + "a1,2026-11-10T09:25:00Z,2026-11-10T09:27:00Z,research.example.org,View,"
                                      + "ws-01,activity,,,ws-01,Proxy,2,time,\r\n";

    @TempDir
    Path tempDir;

    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final ChartLibraries chartLibraries = Mockito.mock(ChartLibraries.class);
    private final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
    private final List<Map<String, Object>> forms = new ArrayList<>();
    private FakeTabWorkspace files;
    private SessionWorkspace workspace;
    private ProposeTimelineDashboardTool tool;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        workspace = new SessionWorkspace(files.workspace(), CHAT);
        Mockito.when(documentAccess.findFolder(FOLDER_PATH)).thenReturn(Optional.of(FOLDER));
        // The path of the folder holding it.
        Mockito.when(documentAccess.path(FOLDER)).thenReturn("/Investigations");
        Mockito.when(documentAccess.children(FOLDER)).thenReturn(List.of());
        Mockito.when(documentAccess.canCreate(Mockito.eq(FOLDER), Mockito.anyString())).thenReturn(true);
        Mockito.when(chartLibraries.findECharts()).thenReturn(Optional.of(new EChartsInstall(SCRIPT, "6.1.0")));
        Mockito.when(chartLibraries.currentUserCanUse(SCRIPT)).thenReturn(true);
        tool = new ProposeTimelineDashboardTool(files.workspace(), documentAccess, chartLibraries,
                () -> tabSnapshots, Mockito.mock(DataSourceAccess.class));
    }

    @Test
    void aButtonIsOfferedForTheSpansAsTheyAreInTheFolderGiven() {
        timeline(CSV);

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans", "folder", FOLDER_PATH));

        assertThat(result.text()).contains("'Create Data Connection and dashboard…' button",
                "writes Data Connection 'Timeline jsmith 2026-11-09 to 2026-11-13 (spans)' in folder "
                + "'/Investigations/Case 12': the 2 rows of spans.csv",
                "label label, lane lane (titled 'Device host name (host.name)'), colour kind",
                "drawn from its own unfiltered table, in a hidden tab behind it",
                "anyone who can view folder '/Investigations/Case 12' can read it");
        final Map<String, Object> action = result.userActions().getFirst().toMap();
        assertThat(action).containsEntry("action", UserActions.CREATE_TIMELINE_DASHBOARD)
                .containsEntry("doc", Map.of("type", ExplorerConstants.FOLDER_TYPE, "uuid", FOLDER.getUuid()))
                .containsEntry("name", "Timeline jsmith 2026-11-09 to 2026-11-13 (spans)")
                .doesNotContainKey("replace");
        final TimelineDashboardPlan plan = TimelineDashboardPlan.fromJson((String) action.get("plan"));
        assertThat(plan.path()).isEqualTo(SPANS);
        assertThat(plan.hash()).isEqualTo(ProposeCodeChangeTool.sha256(CSV));
        assertThat(plan.rows()).isEqualTo(2);
        assertThat(plan.fromMs()).isEqualTo(Instant.parse("2026-11-09T00:00:00Z").toEpochMilli());
        assertThat(plan.mappings()).containsEntry("lane", "lane").containsEntry("colour", "kind");
        assertThat(plan.description()).contains("A snapshot of jsmith's activity timeline", "from Endpoint, Proxy");
    }

    @Test
    void whenItWasBuiltIsShownInTheTimelinesZoneAndTheDataConnectionSaysItInUtc() {
        final TimelineSnapshot snapshot = new TimelineSnapshot("jsmith",
                Instant.parse("2026-11-09T00:00:00Z").toEpochMilli(),
                Instant.parse("2026-11-14T00:00:00Z").toEpochMilli(), "Australia/Sydney", "detail", null,
                List.of("Endpoint"), false,
                Instant.parse("2026-11-24T10:00:00Z").toEpochMilli(), Map.of());

        assertThat(snapshot.builtShown()).isEqualTo("2026-11-24T21:00:00+11:00");
        // The Data Connection is a shared document, read in other zones.
        assertThat(TimelineDataConnection.description(snapshot, TimelineDataConnection.SPANS))
                .contains("built by Stroom AI's activity_timeline at 2026-11-24T10:00:00Z");
    }

    @Test
    void withNoFolderGivenTheUserIsAskedTheAttachedDashboardsFolderSuggested() {
        timeline(CSV);
        final DocRef dashboard = new DocRef(DashboardDoc.TYPE, "dash-uuid", "Case 12 dashboard");
        Mockito.when(tabSnapshots.forLatestQuestion(CHAT)).thenReturn(Optional.of(new StoredTabSnapshot(1, 1,
                dashboard, FOLDER_PATH, "Case 12 dashboard", null, false, null, null, 0L, List.of(), List.of(),
                null)));
        Mockito.when(documentAccess.path(dashboard)).thenReturn(FOLDER_PATH);

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans"),
                answering(Map.of("folder", FOLDER_PATH)));

        final Map<String, Object> field = (Map<String, Object>) ((Map<String, Object>) forms.getFirst()
                .get("properties")).get("folder");
        assertThat(field).containsEntry("default", FOLDER_PATH)
                .containsEntry("x-stroom-placeholder", FOLDER_PATH + " (the folder the timeline goes in)");
        assertThat(result.userActions()).hasSize(1);
    }

    @Test
    void aFolderTheUserDoesntChooseOffersNothing() {
        timeline(CSV);
        final List<Map<String, Object>> asked = new ArrayList<>();

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans"), new UserQuestions() {
            @Override
            public boolean canAsk() {
                return true;
            }

            @Override
            public ElicitResult ask(final String toolName, final String callId, final String intro,
                                    final Map<String, Object> form) {
                asked.add(form);
                return new ElicitResult(ElicitResult.Action.DECLINE, null);
            }
        });

        assertThat(result.text()).contains("the user didn't choose a folder");
        assertThat(result.userActions()).isEmpty();
        // No folder to suggest: the box says what it is for alone, no invented folder (decided by the user
        // 2026-12-18).
        assertThat((Map<String, Object>) ((Map<String, Object>) asked.getFirst().get("properties")).get("folder"))
                .doesNotContainKey("default")
                .containsEntry("x-stroom-placeholder", "The folder the timeline goes in");
    }

    @Test
    void aMessageSentInsteadOfChoosingAFolderOffersNothingAndIsReplied() {
        timeline(CSV);

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans"),
                FormAnswers.sendingInstead("Put it in /Security"));

        assertThat(result.text()).contains("The user sent a message instead of answering 'Which folder should the "
                                           + "timeline's Data Connection and chart go in?': \"Put it in /Security\"");
        assertThat(result.userActions()).isEmpty();
    }

    @Test
    void anEarlierBuildsDocumentsAreLeftAndANameTheyHoldIsNumbered() {
        timeline(CSV);
        // An earlier build of another period, one of the same period (its name the new one's), and one an older
        // Stroom wrote with other columns: each left for the dashboards built on it.
        final DocRef otherPeriod = new DocRef(DataConnectionDoc.TYPE, "dc-uuid",
                "Timeline jsmith 2026-10-01 to 2026-10-07 (spans)");
        final DocRef samePeriod = new DocRef(DataConnectionDoc.TYPE, "dc-same",
                "Timeline jsmith 2026-11-09 to 2026-11-13 (spans)");
        final DocRef older = new DocRef(DataConnectionDoc.TYPE, "dc-older",
                "Timeline jsmith 2026-11-09 to 2026-11-13 (spans 2)");
        Mockito.when(documentAccess.children(FOLDER)).thenReturn(List.of(
                ExplorerNode.builder().docRef(new DocRef(DataConnectionDoc.TYPE, "other-uuid",
                        "Timeline jsmith 2026-10-01 (activities)")).build(),
                ExplorerNode.builder().docRef(otherPeriod).build(), ExplorerNode.builder().docRef(samePeriod).build(),
                ExplorerNode.builder().docRef(older).build()));
        Mockito.when(documentAccess.canEdit(Mockito.any())).thenReturn(true);
        dataConnections(Map.of(otherPeriod, TimelineTables.SPAN_COLUMNS, samePeriod, TimelineTables.SPAN_COLUMNS,
                older, TimelineTables.SPAN_COLUMNS.stream()
                        .map(column -> switch (column) {
                            case "theme" -> "activity";
                            case "theme_label" -> "activity_label";
                            default -> column;
                        })
                        .toList()));

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans", "folder", FOLDER_PATH));

        assertThat(result.text()).contains("writes Data Connection 'Timeline jsmith 2026-11-09 to 2026-11-13 "
                                           + "(spans 3)'", "Visualisation 'Timeline jsmith 2026-11-09 to "
                                                           + "2026-11-13 (spans 3)'",
                "Data Connections 'Timeline jsmith 2026-10-01 to 2026-10-07 (spans)', 'Timeline jsmith 2026-11-09 "
                + "to 2026-11-13 (spans)', 'Timeline jsmith 2026-11-09 to 2026-11-13 (spans 2)' in that folder, of "
                + "earlier timelines of jsmith, and their charts are left as they are for the dashboards built on "
                + "them.", "building the timeline again writes a new one beside it");
        assertThat(result.text()).doesNotContain("replace");
        final Map<String, Object> action = result.userActions().getFirst().toMap();
        assertThat(action).containsEntry("name", "Timeline jsmith 2026-11-09 to 2026-11-13 (spans 3)")
                .doesNotContainKey("replace");
    }

    @Test
    void theSameBuildOfferedAgainNamesItsOwnDocuments() {
        timeline(CSV);
        final DocRef own = new DocRef(DataConnectionDoc.TYPE, "dc-own",
                "Timeline jsmith 2026-11-09 to 2026-11-13 (spans)");
        Mockito.when(documentAccess.children(FOLDER)).thenReturn(List.of(ExplorerNode.builder().docRef(own)
                .build()));
        Mockito.when(documentAccess.canEdit(own)).thenReturn(true);
        final ToolResult first = run(Map.of("entity", "jsmith", "table", "spans", "folder", FOLDER_PATH));
        final TimelineDashboardPlan plan = TimelineDashboardPlan.fromJson((String) first.userActions().getFirst()
                .toMap().get("plan"));
        final DocumentActionHandler handler = Mockito.mock(DocumentActionHandler.class);
        Mockito.when(handler.readDocument(own)).thenReturn(DataConnectionDoc.builder().uuid(own.getUuid())
                .name(own.getName()).description(plan.description()).csv(CsvSettings.builder().data(CSV).build())
                .build());
        Mockito.when(documentAccess.handler(DataConnectionDoc.TYPE)).thenReturn(Optional.of(handler));

        final ToolResult again = run(Map.of("entity", "jsmith", "table", "spans", "folder", FOLDER_PATH));

        assertThat(first.userActions().getFirst().toMap()).containsEntry("name",
                "Timeline jsmith 2026-11-09 to 2026-11-13 (spans 2)");
        assertThat(again.text()).contains("rewrites Data Connection 'Timeline jsmith 2026-11-09 to 2026-11-13 "
                                          + "(spans)' (written from this same build before)")
                .doesNotContain("left as they are");
        assertThat(again.userActions().getFirst().toMap()).containsEntry("name",
                "Timeline jsmith 2026-11-09 to 2026-11-13 (spans)");
    }

    @Test
    void aFolderTheUserCantCreateInOffersNothing() {
        timeline(CSV);
        Mockito.when(documentAccess.canCreate(FOLDER, DataConnectionDoc.TYPE)).thenReturn(false);
        Mockito.when(documentAccess.canCreate(FOLDER, VisualisationDoc.TYPE)).thenReturn(false);

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans", "folder", FOLDER_PATH));

        assertThat(result.text()).contains("you don't have permission to create a Data Connection or a "
                                           + "Visualisation in folder '/Investigations/Case 12'");
        assertThat(result.userActions()).isEmpty();
    }

    @Test
    void aFolderTheUserCantSeeIsRefused() {
        timeline(CSV);

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans", "folder", "/Secret"));

        assertThat(result.text()).startsWith("Error: No folder '/Secret'");
        assertThat(result.userActions()).isEmpty();
    }

    @Test
    void withoutEChartsNothingIsOffered() {
        timeline(CSV);
        Mockito.when(chartLibraries.findECharts()).thenReturn(Optional.empty());

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans", "folder", FOLDER_PATH));

        assertThat(result.text()).contains("isn't installed as a Script doc", "gantt_chart");
        assertThat(result.userActions()).isEmpty();
    }

    @Test
    void aTimelineNotBuiltInTheChatIsRefused() {
        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans", "folder", FOLDER_PATH));

        assertThat(result.text()).startsWith("Error: this chat has no timeline of jsmith yet");
        assertThat(result.userActions()).isEmpty();
    }

    @Test
    void anEmptyLevelsTableSaysHowToFillIt() {
        timeline(CSV);
        workspace.write(WorkspacePath.parse("/outputs/timelines/jsmith/levels.csv"),
                String.join(",", TimelineTables.LEVEL_COLUMNS) + "\r\n", null);

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "levels", "folder", FOLDER_PATH));

        assertThat(result.text()).contains("/outputs/timelines/jsmith/levels.csv has no rows", "view levels");
        assertThat(result.userActions()).isEmpty();
        // The table as an older Stroom named it is read as levels.
        assertThat(run(Map.of("entity", "jsmith", "table", "activities", "folder", FOLDER_PATH)).text())
                .isEqualTo(result.text());
    }

    @Test
    void aTableOfOtherColumnsIsRefused() {
        timeline("span,start,end\r\ns1,2026-11-10T09:00:00Z,2026-11-10T09:20:00Z\r\n");

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans", "folder", FOLDER_PATH));

        assertThat(result.text()).contains("can't be written as a Data Connection", "'span,start,end'");
        assertThat(result.userActions()).isEmpty();
    }

    @Test
    void aTableIsNeeded() {
        timeline(CSV);

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "sessions", "folder", FOLDER_PATH));

        assertThat(result.text()).startsWith("Error: Give table: spans or levels.");
    }

    @Test
    void theLevelsAreLanedAsTheChatsChartIsAWeekARowPastSevenDays() {
        // Decided by the user 2026-11-29: the dashboard's levels follow the chat's chart, a lane a day up to 7 days,
        // a lane a week past that, one lane where the lanes are combined.
        levelsTimeline("2026-11-01T00:00:00Z", null);

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "levels", "folder", FOLDER_PATH));

        assertThat(result.text()).contains("label bar_label, lane week (titled 'Week (UTC)'), colour theme_label");
        final TimelineDashboardPlan plan = plan(result);
        assertThat(plan.mappings()).containsEntry("lane", "week");
        assertThat(plan.laneTitle()).isEqualTo("Week (UTC)");
        assertThat(plan.description()).contains("a row per theme per week");
    }

    @Test
    void theLevelsAreLanedByDayUpToSevenDays() {
        levelsTimeline("2026-11-09T00:00:00Z", null);

        final TimelineDashboardPlan plan = plan(run(Map.of("entity", "jsmith", "table", "levels", "folder",
                FOLDER_PATH)));

        assertThat(plan.mappings()).containsEntry("lane", "day");
        assertThat(plan.laneTitle()).isEqualTo("Day (UTC)");
        assertThat(plan.description()).contains("a row per theme per day");
    }

    @Test
    void theLevelsOfLanesCombinedAreOneLane() {
        levelsTimeline("2026-11-01T00:00:00Z", "combined");

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "levels", "folder", FOLDER_PATH));

        assertThat(result.text()).contains("label bar_label, one lane (titled 'All'), colour theme_label");
        final TimelineDashboardPlan plan = plan(result);
        assertThat(plan.mappings()).doesNotContainKey("lane").containsEntry("label", "bar_label");
        assertThat(plan.description()).contains("a row per stretch of a theme");
    }

    @Test
    void theLevelsDetailIsAskedTasksRecommendedAndTheDataConnectionHoldsTheLevelsDownToIt() {
        // Decided by the user 2026-11-30: the detail is fixed once the dashboard is built.
        levelsOfThree();

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "levels", "folder", FOLDER_PATH),
                answering(Map.of("detail", "themes")));

        assertThat(forms).singleElement().satisfies(form -> {
            final Map<String, Object> properties = (Map<String, Object>) form.get("properties");
            assertThat(properties).containsOnlyKeys("detail");
            final Map<String, Object> detail = (Map<String, Object>) properties.get("detail");
            assertThat(detail).containsEntry("default", "tasks").containsEntry("title", "Level of detail");
            assertThat((List<Map<String, Object>>) detail.get("oneOf")).extracting(option -> option.get("title"))
                    .containsExactly("Themes", "Tasks (recommended)", "Activities (all levels)");
        });
        final TimelineDashboardPlan plan = plan(result);
        assertThat(plan.detail()).isEqualTo("themes");
        assertThat(plan.rows()).isEqualTo(1);
        assertThat(plan.description()).contains("its levels down to the themes");
        assertThat(result.userActions().getFirst().toMap()).containsEntry("name",
                "Timeline jsmith 2026-11-09 to 2026-11-13 (themes)");
        assertThat(result.text()).contains("'Create Data Connection and dashboard (Themes)…' button",
                "Detail: the timeline shows the themes (the themes only), as the user chose it; fixed once the "
                + "dashboard is built");
    }

    @Test
    void withNoFolderNorDetailOneFormAsksBoth() {
        levelsOfThree();

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "levels"),
                answering(Map.of("folder", FOLDER_PATH, "detail", "activities")));

        assertThat(forms).singleElement().satisfies(form -> assertThat((Map<String, Object>) form.get(
                "properties")).containsOnlyKeys("folder", "detail"));
        assertThat(plan(result).detail()).isEqualTo("activities");
        assertThat(plan(result).rows()).isEqualTo(3);
    }

    @Test
    void aDetailGivenAsksNothingAndWithNoFormTheDefaultIsSaid() {
        levelsOfThree();

        final ToolResult given = run(Map.of("entity", "jsmith", "table", "levels", "folder", FOLDER_PATH, "detail",
                "Activities"), answering(Map.of()));
        assertThat(forms).isEmpty();
        assertThat(plan(given).detail()).isEqualTo("activities");
        assertThat(given.text()).contains("as the call gave it");

        final ToolResult unasked = run(Map.of("entity", "jsmith", "table", "levels", "folder", FOLDER_PATH));
        assertThat(plan(unasked).detail()).isEqualTo("tasks");
        assertThat(plan(unasked).rows()).isEqualTo(2);
        assertThat(unasked.text()).contains("the default, as no form could be shown to ask");
        assertThat(unasked.userActions().getFirst().toMap()).containsEntry("name",
                "Timeline jsmith 2026-11-09 to 2026-11-13 (tasks)");

        assertThat(run(Map.of("entity", "jsmith", "table", "levels", "folder", FOLDER_PATH, "detail", "pieces"))
                .text()).startsWith("Error: Give detail as themes, tasks, activities");
    }

    @Test
    void theTimelinesEventsAreWrittenBesideItForTheDashboardToListABarsEvents() {
        timeline(CSV);
        final String events = "time,label,span\r\n2026-11-10T09:05:00Z,Edit Ledger,s1\r\n";
        workspace.write(WorkspacePath.parse("/outputs/timelines/jsmith/events.csv"), events, null);

        final ToolResult result = run(Map.of("entity", "jsmith", "table", "spans", "folder", FOLDER_PATH));

        final TimelineDashboardPlan plan = plan(result);
        assertThat(plan.eventsPath()).isEqualTo("/outputs/timelines/jsmith/events.csv");
        assertThat(plan.eventsHash()).isEqualTo(ProposeCodeChangeTool.sha256(events));
        assertThat(result.text()).contains("Data Connection 'Timeline jsmith 2026-11-09 to 2026-11-13 (spans, "
                                           + "events)' of the timeline's events",
                "a table of the events in time order (with StreamId and EventId, so each opens), which a click on "
                + "a bar filters to that bar's events");
    }

    private static TimelineDashboardPlan plan(final ToolResult result) {
        assertThat(result.userActions()).as(result.text()).hasSize(1);
        return TimelineDashboardPlan.fromJson((String) result.userActions().getFirst().toMap().get("plan"));
    }

    // A timeline of jsmith from a time to 2026-11-14, with lanes as given, and a levels table of one theme's row
    // (each column by its name, so a column added later is left empty).
    private void levelsTimeline(final String from, final String lanes) {
        final Map<String, String> row = Map.ofEntries(Map.entry("id", "a1"), Map.entry("level", "1"),
                Map.entry("theme", "a1"), Map.entry("theme_label", "Q3 proposal"), Map.entry("day", "2026-11-10"),
                Map.entry("start", "2026-11-10T09:00:00Z"), Map.entry("end", "2026-11-10T09:40:00Z"),
                Map.entry("bar_label", "Q3 proposal"), Map.entry("lane", "ws-01"), Map.entry("how",
                        "characterisation"), Map.entry("events", "4"), Map.entry("kind", "theme"),
                Map.entry("week", "Week of 2026-11-09"));
        final String csv = String.join(",", TimelineTables.LEVEL_COLUMNS) + "\r\n"
                           + String.join(",", TimelineTables.LEVEL_COLUMNS.stream()
                .map(column -> row.getOrDefault(column, "")).toList()) + "\r\n";
        workspace.write(WorkspacePath.parse("/outputs/timelines/jsmith/levels.csv"), csv, null);
        new TimelineSnapshot("jsmith", Instant.parse(from).toEpochMilli(),
                Instant.parse("2026-11-14T00:00:00Z").toEpochMilli(), "UTC", "levels", lanes, List.of("Endpoint"),
                true, Instant.parse("2026-11-24T10:00:00Z").toEpochMilli(), Map.of())
                .write(workspace, "/outputs/timelines/jsmith/");
    }

    // A timeline of jsmith's levels: a theme, its task and its activity.
    private void levelsOfThree() {
        levelsTimeline("2026-11-09T00:00:00Z", null);
        final WorkspacePath path = WorkspacePath.parse("/outputs/timelines/jsmith/levels.csv");
        final String csv;
        try {
            csv = Files.readString(workspace.localFile(path), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        final int columns = TimelineTables.LEVEL_COLUMNS.size();
        workspace.write(path, csv + row(columns, Map.of(0, "m1", 1, "2", 2, "a1", 6, "2026-11-10T09:00:00Z", 7,
                "2026-11-10T09:20:00Z", 8, "Draft")) + row(columns, Map.of(0, "s1", 1, "3", 2, "m1", 6,
                "2026-11-10T09:00:00Z", 7, "2026-11-10T09:10:00Z", 8, "Word")), null);
    }

    // A row of the levels: the values given by their column's index, the rest empty.
    private static String row(final int columns, final Map<Integer, String> values) {
        final List<String> cells = new ArrayList<>();
        for (int i = 0; i < columns; i++) {
            cells.add(values.getOrDefault(i, ""));
        }
        return String.join(",", cells) + "\r\n";
    }

    // The Data Connections in the folder, each holding the columns given.
    @SuppressWarnings("rawtypes")
    private void dataConnections(final Map<DocRef, List<String>> columns) {
        final DocumentActionHandler handler = Mockito.mock(DocumentActionHandler.class);
        columns.forEach((doc, names) -> Mockito.when(handler.readDocument(doc)).thenReturn(DataConnectionDoc.builder()
                .uuid(doc.getUuid())
                .name(doc.getName())
                .csv(CsvSettings.builder()
                        .header(true)
                        .columns(names.stream().map(name -> new DataColumn(name, DataColumnType.TEXT)).toList())
                        .build())
                .build()));
        Mockito.when(documentAccess.handler(DataConnectionDoc.TYPE)).thenReturn(Optional.of(handler));
    }

    // A timeline of jsmith, built in the chat: its spans and the run's snapshot.
    private void timeline(final String spans) {
        workspace.write(WorkspacePath.parse(SPANS), spans, null);
        new TimelineSnapshot("jsmith", Instant.parse("2026-11-09T00:00:00Z").toEpochMilli(),
                Instant.parse("2026-11-14T00:00:00Z").toEpochMilli(), "UTC", "detail", null,
                List.of("Endpoint", "Proxy"), false, Instant.parse("2026-11-24T10:00:00Z").toEpochMilli(),
                Map.of(TimelineDataConnection.SPANS, "Device host name (host.name)"))
                .write(workspace, "/outputs/timelines/jsmith/");
    }

    private UserQuestions answering(final Map<String, Object> answers) {
        return new UserQuestions() {
            @Override
            public boolean canAsk() {
                return true;
            }

            @Override
            public ElicitResult ask(final String toolName, final String callId, final String intro,
                                    final Map<String, Object> form) {
                forms.add(form);
                return new ElicitResult(ElicitResult.Action.ACCEPT, answers);
            }
        };
    }

    private ToolResult run(final Map<String, Object> arguments) {
        return run(arguments, UserQuestions.NONE);
    }

    private ToolResult run(final Map<String, Object> arguments, final UserQuestions questions) {
        final ToolCallContext context = ToolCallContext.builder(ToolSession.chat(CHAT))
                .workspace(workspace)
                .userQuestions(questions)
                .runContext(new ToolRunContext(null, null, () -> false))
                .build();
        return tool.execute(new ToolCall("c1", ProposeTimelineDashboardTool.NAME,
                JsonUtil.writeValueAsString(arguments)), context);
    }
}
