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
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.propose.ProposeCodeChangeTool;
import stroom.ai.impl.vis.ChartLibraries;
import stroom.ai.impl.vis.ChartLibraries.EChartsInstall;
import stroom.ai.impl.vis.EChartsTemplate;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.dashboard.impl.visualisation.VisualisationStore;
import stroom.dashboard.shared.VisComponentSettings;
import stroom.dataconnection.shared.CsvSettings;
import stroom.dataconnection.shared.DataConnectionDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.ExplorerConstants;
import stroom.explorer.shared.ExplorerNode;
import stroom.explorer.shared.PermissionInheritance;
import stroom.script.shared.ScriptDoc;
import stroom.visualisation.shared.VisualisationDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// What the create_timeline_dashboard button writes, as the user: a new Data Connection and chart in the folder, or
/// an earlier run's rewritten and renamed; nothing if the table changed since the button was offered; a new Data
/// Connection that can't be filled deleted again.
@SuppressWarnings({"unchecked", "rawtypes"})
class TestTimelineDashboards {

    private static final int CHAT = 4;
    private static final DocRef FOLDER = new DocRef(ExplorerConstants.FOLDER_TYPE, "folder-uuid", "Case 12");
    private static final ExplorerNode FOLDER_NODE = ExplorerNode.builder().docRef(FOLDER).build();
    private static final DocRef SCRIPT = new DocRef(ScriptDoc.TYPE, "echarts-uuid", "ECharts");
    private static final DocRef ADAPTER = new DocRef(ScriptDoc.TYPE, "adapter-uuid", "ECharts Generic");
    private static final String NAME = "Timeline jsmith 2026-11-09 to 2026-11-13 (spans)";
    private static final String NUMBERED_2 = "Timeline jsmith 2026-11-09 to 2026-11-13 (spans 2)";
    private static final String NUMBERED_3 = "Timeline jsmith 2026-11-09 to 2026-11-13 (spans 3)";
    private static final String SPANS = "/outputs/timelines/jsmith/spans.csv";
    private static final String LEVELS = "/outputs/timelines/jsmith/levels.csv";
    private static final String EVENTS = "/outputs/timelines/jsmith/events.csv";
    private static final String CSV = String.join(",", TimelineTables.SPAN_COLUMNS) + "\r\n"
                                      + "s1,2026-11-10T09:00:00Z,2026-11-10T09:20:00Z,WINWORD.EXE,ws-01,focus,,,"
                                      + "ws-01,Endpoint,3,focus,,actor\r\n";

    @TempDir
    Path tempDir;

    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final ChartLibraries chartLibraries = Mockito.mock(ChartLibraries.class);
    private final ExplorerService explorerService = Mockito.mock(ExplorerService.class);
    private final ExplorerNodeService explorerNodeService = Mockito.mock(ExplorerNodeService.class);
    private final VisualisationStore visualisationStore = Mockito.mock(VisualisationStore.class);
    private final DocumentActionHandler handler = Mockito.mock(DocumentActionHandler.class);
    private FakeTabWorkspace files;
    private TimelineDashboards dashboards;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(SPANS), CSV, null);
        Mockito.when(explorerNodeService.getNode(FOLDER)).thenReturn(Optional.of(FOLDER_NODE));
        Mockito.when(explorerNodeService.getNode(Mockito.argThat(doc -> doc != null && !FOLDER.equals(doc))))
                .thenAnswer(invocation -> Optional.of(ExplorerNode.builder()
                        .docRef(invocation.<DocRef>getArgument(0)).build()));
        Mockito.when(documentAccess.children(FOLDER)).thenReturn(List.of());
        Mockito.when(documentAccess.handler(DataConnectionDoc.TYPE)).thenReturn(Optional.of(handler));
        Mockito.when(handler.readDocument(Mockito.any())).thenAnswer(invocation -> {
            final DocRef doc = invocation.getArgument(0);
            return DataConnectionDoc.builder().uuid(doc.getUuid()).name(doc.getName()).build();
        });
        Mockito.when(visualisationStore.readDocument(Mockito.any())).thenAnswer(invocation -> {
            final DocRef doc = invocation.getArgument(0);
            return VisualisationDoc.builder().uuid(doc.getUuid()).name(doc.getName()).build();
        });
        Mockito.when(explorerService.create(Mockito.anyString(), Mockito.anyString(), Mockito.eq(FOLDER_NODE),
                Mockito.eq(PermissionInheritance.DESTINATION))).thenAnswer(invocation -> ExplorerNode.builder()
                .docRef(new DocRef(invocation.getArgument(0), invocation.<String>getArgument(0).toLowerCase()
                                                              + (invocation.<String>getArgument(1)
                                                                         .endsWith(", events)")
                        ? "-events"
                        : "-new"), invocation.getArgument(1)))
                .build());
        Mockito.when(explorerService.rename(Mockito.any(), Mockito.anyString())).thenAnswer(invocation -> {
            final ExplorerNode node = invocation.getArgument(0);
            return ExplorerNode.builder().docRef(node.getDocRef().copy().name(invocation.getArgument(1)).build())
                    .build();
        });
        Mockito.when(chartLibraries.findECharts()).thenReturn(Optional.of(new EChartsInstall(SCRIPT, "6.1.0")));
        Mockito.when(chartLibraries.currentUserCanUse(SCRIPT)).thenReturn(true);
        Mockito.when(chartLibraries.ensureAdapter(Mockito.any(EChartsInstall.class))).thenReturn(ADAPTER);
        Mockito.when(chartLibraries.isGenerated(Mockito.any())).thenReturn(true);
        dashboards = new TimelineDashboards(files.workspace(), documentAccess, chartLibraries, () -> explorerService,
                () -> explorerNodeService, () -> visualisationStore);
    }

    @Test
    void aNewDataConnectionAndChartAreWrittenInTheFolder() {
        final TimelineDashboards.Written written = dashboards.write(CHAT, FOLDER, NAME, plan(CSV));

        assertThat(written.dataConnection()).isEqualTo(new DocRef(DataConnectionDoc.TYPE, "dataconnection-new",
                NAME));
        assertThat(written.visualisation()).isEqualTo(new DocRef(VisualisationDoc.TYPE, "visualisation-new", NAME));
        assertThat(written.rewritten()).isNull();
        final ArgumentCaptor<DataConnectionDoc> doc = ArgumentCaptor.forClass(DataConnectionDoc.class);
        Mockito.verify(handler).writeDocument(doc.capture());
        assertThat(doc.getValue().getCsv().getData()).isEqualTo(CSV);
        assertThat(doc.getValue().getTimeField()).isEqualTo("start");
        assertThat(doc.getValue().getDescription()).isEqualTo("A snapshot.");
        final ArgumentCaptor<VisualisationDoc> chart = ArgumentCaptor.forClass(VisualisationDoc.class);
        Mockito.verify(visualisationStore).writeDocument(chart.capture());
        assertThat(chart.getValue().getScriptRef()).isEqualTo(ADAPTER);
        assertThat(chart.getValue().getFunctionName()).isEqualTo(EChartsTemplate.FUNCTION_NAME);
        assertThat(EChartsTemplate.defaults(chart.getValue().getSettings()))
                .containsEntry(EChartsTemplate.KIND_CONTROL, "timeline").containsEntry("lane", "lane");
        // The dashboard draws them, in the folder's dialog.
        final VisComponentSettings vis = (VisComponentSettings) written.config().getComponents().get(1)
                .getSettings();
        assertThat(vis.getVisualisation()).isEqualTo(written.visualisation());
        assertThat(written.folder().getDocRef()).isEqualTo(FOLDER);
        assertThat(written.folder().getRootNodeUuid()).isEqualTo(ExplorerConstants.SYSTEM_DOC_REF.getUuid());
        Mockito.verify(explorerService, Mockito.never()).rename(Mockito.any(), Mockito.anyString());
    }

    @Test
    void anotherBuildsDocumentsOfTheNameAreLeftAndTheNewOnesNumbered() {
        // The headless round of 2026-11-30: a second build of the same period replaced the first's documents, so its
        // dashboard redrew with the second's layout.
        final DocRef otherBuilds = new DocRef(DataConnectionDoc.TYPE, "dc-other", NAME);
        Mockito.when(documentAccess.canEdit(Mockito.any())).thenReturn(true);
        Mockito.when(documentAccess.children(FOLDER)).thenReturn(List.of(
                ExplorerNode.builder().docRef(otherBuilds).build(),
                ExplorerNode.builder().docRef(new DocRef(VisualisationDoc.TYPE, "vis-other", NAME)).build(),
                // A name only a Visualisation holds is taken too.
                ExplorerNode.builder().docRef(new DocRef(VisualisationDoc.TYPE, "vis-2", NUMBERED_2)).build()));

        final TimelineDashboards.Written written = dashboards.write(CHAT, FOLDER, NAME, plan(CSV));

        assertThat(written.dataConnection()).isEqualTo(new DocRef(DataConnectionDoc.TYPE, "dataconnection-new",
                NUMBERED_3));
        assertThat(written.visualisation()).isEqualTo(new DocRef(VisualisationDoc.TYPE, "visualisation-new",
                NUMBERED_3));
        assertThat(written.rewritten()).isNull();
        final ArgumentCaptor<DataConnectionDoc> doc = ArgumentCaptor.forClass(DataConnectionDoc.class);
        Mockito.verify(handler).writeDocument(doc.capture());
        assertThat(doc.getValue().getUuid()).isEqualTo("dataconnection-new");
        final ArgumentCaptor<VisualisationDoc> chart = ArgumentCaptor.forClass(VisualisationDoc.class);
        Mockito.verify(visualisationStore).writeDocument(chart.capture());
        assertThat(chart.getValue().getUuid()).isEqualTo("visualisation-new");
    }

    @Test
    void thisBuildsDataConnectionIsFoundByItsTableAndDescriptionPastANameTaken() {
        final DocRef otherBuilds = new DocRef(DataConnectionDoc.TYPE, "dc-other", NAME);
        final DocRef own = new DocRef(DataConnectionDoc.TYPE, "dc-own", NUMBERED_2);
        final DocRef cantEdit = new DocRef(DataConnectionDoc.TYPE, "dc-locked", NAME);
        Mockito.when(documentAccess.canEdit(Mockito.any())).thenReturn(true);
        Mockito.when(documentAccess.canEdit(cantEdit)).thenReturn(false);
        builtFrom(own, "A snapshot.", CSV);
        builtFrom(cantEdit, "A snapshot.", CSV);
        // Another build of the same table (a combined lane), its description saying when it was built.
        builtFrom(otherBuilds, "Another snapshot.", CSV);
        final List<ExplorerNode> children = List.of(ExplorerNode.builder().docRef(otherBuilds).build(),
                ExplorerNode.builder().docRef(cantEdit).build(), ExplorerNode.builder().docRef(own).build());
        final String hash = ProposeCodeChangeTool.sha256(CSV);

        assertThat(TimelineDashboards.choose(children, NAME, doc -> TimelineDashboards.isThisBuilds(documentAccess,
                doc, "A snapshot.", hash))).isEqualTo(new TimelineDashboards.Choice(NUMBERED_2, own));
        // Another table of the build's description is another build's.
        assertThat(TimelineDashboards.choose(children, NAME, doc -> TimelineDashboards.isThisBuilds(documentAccess,
                doc, "A snapshot.", ProposeCodeChangeTool.sha256("other"))))
                .isEqualTo(new TimelineDashboards.Choice(NUMBERED_3, null));
    }

    @Test
    void aSecondClickRewritesTheSameDocuments() {
        final DocRef written = new DocRef(DataConnectionDoc.TYPE, "dc-1", NAME);
        Mockito.when(documentAccess.canEdit(written)).thenReturn(true);
        builtFrom(written, "A snapshot.", CSV);
        Mockito.when(documentAccess.children(FOLDER)).thenReturn(List.of(ExplorerNode.builder().docRef(written)
                .build(), ExplorerNode.builder().docRef(new DocRef(VisualisationDoc.TYPE, "vis-1", NAME)).build()));

        final TimelineDashboards.Written again = dashboards.write(CHAT, FOLDER, NAME, plan(CSV));

        assertThat(again.dataConnection()).isEqualTo(written);
        assertThat(again.visualisation().getUuid()).isEqualTo("vis-1");
        assertThat(again.rewritten()).isEqualTo(written);
        Mockito.verify(explorerService, Mockito.never()).create(Mockito.anyString(), Mockito.anyString(),
                Mockito.any(), Mockito.any());
    }

    @Test
    void aTableChangedSinceTheButtonWasOfferedWritesNothing() {
        assertThatThrownBy(() -> dashboards.write(CHAT, FOLDER, NAME, plan("other,csv\r\n")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("built again since this button was offered");
        Mockito.verifyNoInteractions(explorerService, handler, visualisationStore);
    }

    @Test
    void aTableAnOlderStroomWroteIsNeverWrittenUnderTheNewColumns() {
        // Offered before the levels were renamed (2026-11-29) and clicked after: its spans.csv still names the theme
        // activity, so writing it under this Stroom's columns would break the Data Connection's dashboards.
        final String older = CSV.replace(",theme,theme_label,", ",activity,activity_label,");
        new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(SPANS), older, null);

        assertThatThrownBy(() -> dashboards.write(CHAT, FOLDER, NAME, plan(older)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("can't be written as a Data Connection: its columns are 'span,start,end,label,"
                                      + "action,lane,kind,activity,activity_label,")
                .hasMessageContaining("Ask for the timeline again.");
        Mockito.verifyNoInteractions(explorerService, handler, visualisationStore);
    }

    @Test
    void aNewDataConnectionThatCantBeFilledIsDeletedAgain() {
        Mockito.when(handler.writeDocument(Mockito.any())).thenThrow(new RuntimeException("The CSV is 9 MiB, more "
                                                                                          + "than the limit"));

        assertThatThrownBy(() -> dashboards.write(CHAT, FOLDER, NAME, plan(CSV)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The Data Connection couldn't be written: The CSV is 9 MiB, more than the limit");
        Mockito.verify(explorerService).delete(Mockito.argThat(nodes -> nodes.size() == 1
                                                                        && "dataconnection-new".equals(
                nodes.getFirst().getDocRef().getUuid())));
        Mockito.verifyNoInteractions(visualisationStore);
    }

    @Test
    void theLevelsAreWrittenDownToTheDetailChosen() {
        // Decided by the user 2026-11-30: the detail is fixed when the dashboard is built, its Data Connection
        // holding the levels down to it (the tasks: the themes and the tasks).
        final String levels = "id,level,parent,start,end\r\n"
                              + "a1,1,,2026-11-10T09:00:00Z,2026-11-10T10:00:00Z\r\n"
                              + "m1,2,a1,2026-11-10T09:00:00Z,2026-11-10T09:30:00Z\r\n"
                              + "s1,3,m1,2026-11-10T09:00:00Z,2026-11-10T09:10:00Z\r\n";
        final TimelineDashboardPlan plan = levelsPlan(levels, TimelineDataConnection.TASKS);

        assertThat(TimelineDashboards.written(plan, levels)).isEqualTo("id,level,parent,start,end\r\n"
                                                                       + "a1,1,,2026-11-10T09:00:00Z,"
                                                                       + "2026-11-10T10:00:00Z\r\n"
                                                                       + "m1,2,a1,2026-11-10T09:00:00Z,"
                                                                       + "2026-11-10T09:30:00Z\r\n");
        assertThat(TimelineDashboards.written(levelsPlan(levels, TimelineDataConnection.THEMES), levels).lines())
                .containsExactly("id,level,parent,start,end", "a1,1,,2026-11-10T09:00:00Z,2026-11-10T10:00:00Z");
        assertThat(TimelineDashboards.written(levelsPlan(levels, TimelineDataConnection.ACTIVITIES), levels))
                .isEqualTo(levels);
        // A button offered before the detail was chosen: the default (the tasks).
        assertThat(TimelineDashboards.written(levelsPlan(levels, null), levels).lines()).hasSize(3);
        // The spans as they are.
        assertThat(TimelineDashboards.written(plan(CSV), CSV)).isEqualTo(CSV);
    }

    @Test
    void theEventsAreWrittenBesideTheTableEachWithTheBarsItIsPartOf() {
        final String events = "time,label,kind,host,account,title,object,source,StreamId,EventId,type,span,task,"
                              + "theme,periods\r\n"
                              + "2026-11-10T09:05:00Z,Edit Ledger,edit,ws-01,jsmith,Ledger.docx,,Endpoint,73369,7,,"
                              + "s1,,,\r\n"
                              + "2026-11-10T11:00:00Z,View mail,view,ws-01,jsmith,,mail.pst,Endpoint,73369,8,"
                              + "Read-File,s9,,,\r\n";
        new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(EVENTS), events, null);

        final TimelineDashboards.Written written = dashboards.write(CHAT, FOLDER, NAME, withEvents(plan(CSV),
                events));

        final String eventsName = "Timeline jsmith 2026-11-09 to 2026-11-13 (spans, events)";
        assertThat(written.events()).isEqualTo(new DocRef(DataConnectionDoc.TYPE, "dataconnection-events",
                eventsName));
        assertThat(written.eventsProblem()).isNull();
        final ArgumentCaptor<DataConnectionDoc> docs = ArgumentCaptor.forClass(DataConnectionDoc.class);
        Mockito.verify(handler, Mockito.times(2)).writeDocument(docs.capture());
        final DataConnectionDoc eventsDoc = docs.getAllValues().getLast();
        assertThat(eventsDoc.getTimeField()).isEqualTo("time");
        assertThat(eventsDoc.getDescription()).startsWith("The events of Data Connection '" + NAME + "'")
                .endsWith("A snapshot.");
        // Each event once, its type else its kind, its title else its object, the bars it is part of between bars.
        assertThat(eventsDoc.getCsv().getData().lines()).containsExactly(
                String.join(",", TimelineDataConnection.EVENT_COLUMNS),
                "2026-11-10T09:05:00Z,Edit Ledger,edit,ws-01,jsmith,Ledger.docx,Endpoint,73369,7,|s1|",
                "2026-11-10T11:00:00Z,View mail,Read-File,ws-01,jsmith,mail.pst,Endpoint,73369,8,");
        // The dashboard's table lists a clicked bar's events.
        assertThat(written.config().getComponents()).extracting(component -> component.getId())
                .contains(TimelineDashboardConfig.EVENTS_QUERY_ID);
    }

    @Test
    void eventsThatCantBeWrittenLeaveTheDashboardsTableTheTimelinesOwnRows() {
        final String events = "time,label,span\r\n2026-11-10T09:05:00Z,Edit Ledger,s1\r\n";
        new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(EVENTS), events, null);
        Mockito.when(handler.writeDocument(Mockito.argThat(doc -> doc instanceof final DataConnectionDoc dc
                                                                   && "time".equals(dc.getTimeField()))))
                .thenThrow(new RuntimeException("The CSV is 9 MiB, more than the limit"));

        final TimelineDashboards.Written written = dashboards.write(CHAT, FOLDER, NAME, withEvents(plan(CSV),
                events));

        assertThat(written.events()).isNull();
        assertThat(written.eventsProblem()).isEqualTo("The Data Connection of the timeline's events couldn't be "
                                                      + "written: The CSV is 9 MiB, more than the limit");
        assertThat(written.dataConnection().getName()).isEqualTo(NAME);
        assertThat(written.config().getComponents()).extracting(component -> component.getId())
                .doesNotContain(TimelineDashboardConfig.EVENTS_QUERY_ID);
        // The new one, empty, deleted again.
        Mockito.verify(explorerService).delete(Mockito.argThat(nodes -> nodes.size() == 1
                                                                        && "dataconnection-events".equals(
                nodes.getFirst().getDocRef().getUuid())));
    }

    @Test
    void anEventsTableChangedSinceTheButtonWasOfferedWritesNothing() {
        new SessionWorkspace(files.workspace(), CHAT).write(WorkspacePath.parse(EVENTS), "time,label\r\n", null);

        assertThatThrownBy(() -> dashboards.write(CHAT, FOLDER, NAME, withEvents(plan(CSV), "time,other\r\n")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("its events have changed");
        Mockito.verifyNoInteractions(explorerService, handler, visualisationStore);
    }

    @Test
    void theUserMustBeAbleToUseECharts() {
        Mockito.when(chartLibraries.currentUserCanUse(SCRIPT)).thenReturn(false);

        assertThatThrownBy(() -> dashboards.write(CHAT, FOLDER, NAME, plan(CSV)))
                .hasMessageContaining("You don't have Use permission on Script 'ECharts'");
        Mockito.verifyNoInteractions(explorerService);
    }

    // A Data Connection holding a build's table and description.
    private void builtFrom(final DocRef doc, final String description, final String csv) {
        Mockito.when(handler.readDocument(doc)).thenReturn(DataConnectionDoc.builder().uuid(doc.getUuid())
                .name(doc.getName()).description(description).csv(CsvSettings.builder().data(csv).build()).build());
    }

    private TimelineDashboardPlan levelsPlan(final String csv, final String detail) {
        return new TimelineDashboardPlan("jsmith", TimelineDataConnection.LEVELS, LEVELS,
                ProposeCodeChangeTool.sha256(csv), 1, 0L, 1L, "A snapshot.",
                TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS, null, false), null, List.of(), detail,
                "UTC", null, null);
    }

    private static TimelineDashboardPlan withEvents(final TimelineDashboardPlan plan, final String events) {
        return new TimelineDashboardPlan(plan.entity(), plan.table(), plan.path(), plan.hash(), plan.rows(),
                plan.fromMs(), plan.toMs(), plan.description(), plan.mappings(), plan.laneTitle(), plan.incomplete(),
                plan.detail(), plan.zone(), EVENTS, ProposeCodeChangeTool.sha256(events));
    }

    private static TimelineDashboardPlan plan(final String csv) {
        return new TimelineDashboardPlan("jsmith", TimelineDataConnection.SPANS, SPANS,
                ProposeCodeChangeTool.sha256(csv), 1, 0L, 1L, "A snapshot.",
                TimelineDashboardConfig.mappings(TimelineDataConnection.SPANS, null, false),
                "Device host name (host.name)");
    }
}
