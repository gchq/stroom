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

import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.propose.ProposeCodeChangeTool;
import stroom.ai.impl.vis.ChartKind;
import stroom.ai.impl.vis.ChartLibraries;
import stroom.ai.impl.vis.ChartLibraries.EChartsInstall;
import stroom.ai.impl.vis.ChartLibrary;
import stroom.ai.impl.vis.EChartsTemplate;
import stroom.ai.impl.vis.VisualisationActions;
import stroom.ai.impl.vis.VisualisationPlan;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.dashboard.impl.visualisation.VisualisationStore;
import stroom.dashboard.shared.DashboardConfig;
import stroom.dataconnection.shared.CsvSettings;
import stroom.dataconnection.shared.DataConnectionDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.ExplorerNode;
import stroom.explorer.shared.PermissionInheritance;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.visualisation.shared.VisualisationDoc;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/// Writes what a `create_timeline_dashboard` button offers ([ProposeTimelineDashboardTool]), when the user clicks
/// it, as the user, in the folder they chose: the timeline's table as a CSV Data Connection ([TimelineDataConnection])
/// and its timeline chart as a Visualisation drawn with ECharts, then gives the settings of the dashboard of them
/// ([TimelineDashboardConfig]) for Stroom's New Dashboard dialog. The table must be as it was when the button was
/// offered. Each build gets its own Data Connection and Visualisation (decided with the user 2026-11-30): a name
/// another build's documents hold in the folder is numbered ([TimelineDataConnection#numbered]), and the earlier
/// build's are left as they are for the dashboards built on them. Writing again (a second click, e.g. after the
/// user cancelled the dialog) rewrites the same documents: a Data Connection of the name holding this build's table
/// and description ([#isThisBuilds]).
public class TimelineDashboards {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TimelineDashboards.class);

    private final ChatWorkspace workspace;
    private final DocumentAccess documentAccess;
    private final ChartLibraries chartLibraries;
    private final Provider<ExplorerService> explorerServiceProvider;
    private final Provider<ExplorerNodeService> explorerNodeServiceProvider;
    private final Provider<VisualisationStore> visualisationStoreProvider;

    /// @param workspace                   The chats' workspaces, holding the timeline's tables.
    /// @param documentAccess              Finds the folder's documents, and the Data Connection's handler.
    /// @param chartLibraries              Finds ECharts and puts Stroom's adapter beside it.
    /// @param explorerServiceProvider     Creates documents, as the user.
    /// @param explorerNodeServiceProvider Finds the folder's node.
    /// @param visualisationStoreProvider  Writes the chart's Visualisation.
    @Inject
    public TimelineDashboards(final ChatWorkspace workspace,
                              final DocumentAccess documentAccess,
                              final ChartLibraries chartLibraries,
                              final Provider<ExplorerService> explorerServiceProvider,
                              final Provider<ExplorerNodeService> explorerNodeServiceProvider,
                              final Provider<VisualisationStore> visualisationStoreProvider) {
        this.workspace = workspace;
        this.documentAccess = documentAccess;
        this.chartLibraries = chartLibraries;
        this.explorerServiceProvider = explorerServiceProvider;
        this.explorerNodeServiceProvider = explorerNodeServiceProvider;
        this.visualisationStoreProvider = visualisationStoreProvider;
    }

    /// Writes the Data Connection and the chart's Visualisation in the folder, as the user, and builds the
    /// dashboard's settings.
    ///
    /// @param chatId The chat whose workspace holds the table.
    /// @param folder The folder the user chose.
    /// @param name   The Data Connection's name (the Visualisation's too), as the button was offered; numbered if
    ///               another build's documents have taken it since.
    /// @param plan   What the button writes.
    /// @return What was written, and the dashboard's settings.
    /// @throws IllegalStateException saying why nothing (or only part) could be written, e.g. the table has changed
    /// since the button was offered, or the user may not create documents in the folder.
    public Written write(final int chatId,
                         final DocRef folder,
                         final String name,
                         final TimelineDashboardPlan plan) {
        final ExplorerNode folderNode = explorerNodeServiceProvider.get().getNode(folder)
                .orElseThrow(() -> new IllegalStateException("The folder no longer exists, or you can't see it."));
        final String csv = written(plan, table(chatId, plan));
        final String eventsCsv = plan.eventsWritten()
                ? events(chatId, plan)
                : null;
        final EChartsInstall echarts = chartLibraries.findECharts()
                .orElseThrow(() -> new IllegalStateException(ChartLibrary.ECHARTS.displayName() + " is no longer "
                                                             + "installed as a Script doc, so the timeline can't "
                                                             + "be drawn. Ask an administrator to install it."));
        if (!chartLibraries.currentUserCanUse(echarts.script())) {
            throw new IllegalStateException("You don't have Use permission on Script '" + echarts.script().getName()
                                            + "' (ECharts), so the timeline wouldn't load for you. Ask an "
                                            + "administrator for it.");
        }

        final List<ExplorerNode> children = documentAccess.children(folder);
        final Choice choice = choose(children, name, doc -> isThisBuilds(documentAccess, doc, plan.description(),
                ProposeCodeChangeTool.sha256(csv)));
        final DocRef existing = choice.own();
        final DocRef dataConnection = writeDataConnection(folderNode, existing, choice.name(),
                builder -> TimelineDataConnection.apply(builder, plan.table(), csv, plan.description()), "");

        // The events beside it, for the dashboard's table to list a clicked bar's; the timeline's own rows where
        // they can't be written (e.g. more than a Data Connection may hold).
        DocRef events = null;
        String eventsProblem = null;
        if (eventsCsv != null) {
            final String eventsName = TimelineDataConnection.eventsName(choice.name());
            final DocRef existingEvents = existing == null
                    ? null
                    : named(children, DataConnectionDoc.TYPE, eventsName).orElse(null);
            try {
                final String table = TimelineDataConnection.eventsTable(csv, eventsCsv);
                events = writeDataConnection(folderNode, existingEvents, eventsName,
                        builder -> TimelineDataConnection.applyEvents(builder, table,
                                TimelineDataConnection.eventsDescription(plan.description(), choice.name())),
                        " of the timeline's events");
            } catch (final IllegalStateException | UncheckedIOException e) {
                eventsProblem = e.getMessage();
                LOGGER.debug(() -> LogUtil.message("The timeline's events weren't written: {}", e.getMessage()));
            }
        }

        final DocRef adapter = chartLibraries.ensureAdapter(echarts);
        // A name no other build's documents hold: only this build's own chart has it.
        final DocRef existingChart = existing == null
                ? null
                : named(children, VisualisationDoc.TYPE, choice.name())
                        .filter(chartLibraries::isGenerated)
                        .orElse(null);
        final DocRef visualisation = writeVisualisation(folderNode, existingChart, choice.name(), plan, adapter,
                echarts.version());

        final DashboardConfig config = TimelineDashboardConfig.build(dataConnection, visualisation, events, plan);
        return new Written(dataConnection, visualisation, existing, config,
                VisualisationActions.inExplorerTree(folderNode), events, eventsProblem);
    }

    /// The table as its Data Connection holds it: the levels at the plan's detail
    /// ([TimelineDataConnection#atDetail]), the spans as they are.
    ///
    /// @param plan What the button writes.
    /// @param csv  The table, as written to the workspace.
    /// @return The table to write.
    static String written(final TimelineDashboardPlan plan, final String csv) {
        return plan.levelsTable()
                ? TimelineDataConnection.atDetail(csv, plan.levelDetail())
                : csv;
    }

    // The timeline's events table, as it was when the button was offered.
    private String events(final int chatId, final TimelineDashboardPlan plan) {
        final String csv = read(chatId, plan.eventsPath());
        if (!plan.eventsHash().equals(ProposeCodeChangeTool.sha256(csv))) {
            throw new IllegalStateException("The timeline has been built again since this button was offered, so "
                                            + "its events have changed: ask for the dashboard again, to write the "
                                            + "new one.");
        }
        return csv;
    }

    // A file of the chat's workspace.
    private String read(final int chatId, final String file) {
        final SessionWorkspace session = new SessionWorkspace(workspace, chatId);
        final WorkspacePath path = WorkspacePath.parse(file);
        if (session.find(path).isEmpty()) {
            throw new IllegalStateException("The timeline's table " + file + " is no longer in the chat's "
                                            + "workspace: ask for the timeline again.");
        }
        try {
            return Files.readString(session.localFile(path), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // The table's CSV, as it was when the button was offered.
    private String table(final int chatId, final TimelineDashboardPlan plan) {
        final String csv = read(chatId, plan.path());
        if (!plan.hash().equals(ProposeCodeChangeTool.sha256(csv))) {
            throw new IllegalStateException("The timeline has been built again since this button was offered, so "
                                            + "its table has changed: ask for the dashboard again, to write the "
                                            + "new one.");
        }
        // A table an older Stroom wrote (its columns named otherwise) isn't written under this Stroom's columns.
        final String header = csv.lines().findFirst().orElse("");
        TimelineDataConnection.headerProblem(plan.table(), header).ifPresent(problem -> {
            throw new IllegalStateException("The timeline's table " + plan.path() + " can't be written as a Data "
                                            + "Connection: " + problem + ". Ask for the timeline again.");
        });
        return csv;
    }

    // Writes a Data Connection: rewriting the one given (this build's), or a new one, deleted again if it can't
    // be filled; what it is (e.g. " of the timeline's events") said if it can't.
    @SuppressWarnings({"unchecked", "rawtypes"})
    private DocRef writeDataConnection(final ExplorerNode folderNode,
                                       final DocRef existing,
                                       final String name,
                                       final UnaryOperator<DataConnectionDoc.Builder> settings,
                                       final String what) {
        final DocumentActionHandler handler = documentAccess.handler(DataConnectionDoc.TYPE)
                .orElseThrow(() -> new IllegalStateException("This Stroom has no Data Connections."));
        final DocRef target = existing != null
                ? existing
                : create(DataConnectionDoc.TYPE, name, folderNode);
        try {
            final DataConnectionDoc doc = (DataConnectionDoc) handler.readDocument(target);
            handler.writeDocument(settings.apply(doc.copy()).build());
        } catch (final RuntimeException e) {
            if (existing == null) {
                deleteQuietly(target);
            }
            throw new IllegalStateException("The Data Connection" + what + " couldn't be written: " + message(e), e);
        }
        return target;
    }

    // Writes the chart's Visualisation: rewriting the one Stroom AI generated earlier for this build, or a new one.
    private DocRef writeVisualisation(final ExplorerNode folderNode,
                                      final DocRef existing,
                                      final String name,
                                      final TimelineDashboardPlan plan,
                                      final DocRef adapter,
                                      final String version) {
        final VisualisationStore store = visualisationStoreProvider.get();
        final DocRef target = existing != null
                ? existing
                : create(VisualisationDoc.TYPE, name, folderNode);
        final String settings = EChartsTemplate.settingsJson(ChartKind.TIMELINE,
                TimelineDashboardConfig.chartMappings(plan),
                VisualisationPlan.normaliseStyle(ChartKind.TIMELINE, TimelineDashboardConfig.chartStyle(plan)),
                VisualisationPlan.normaliseOptions(null, ChartLibrary.ECHARTS));
        try {
            final VisualisationDoc doc = store.readDocument(target);
            store.writeDocument(doc.copy()
                    .functionName(ChartLibrary.ECHARTS.functionName())
                    .scriptRef(adapter)
                    .settings(settings)
                    .description("Generated by Stroom AI: a timeline of Data Connection '" + name + "', drawn with "
                                 + ChartLibrary.ECHARTS.displayName() + " " + version + ". Change its columns and "
                                 + "style in its settings, or ask Stroom AI to tailor it.")
                    .build());
        } catch (final RuntimeException e) {
            if (existing == null) {
                deleteQuietly(target);
            }
            throw new IllegalStateException("The timeline chart's Visualisation couldn't be written: " + message(e),
                    e);
        }
        return target;
    }

    // Creates a document in the folder, as the user: Stroom checks they may create it there, and logs it.
    private DocRef create(final String type, final String name, final ExplorerNode folderNode) {
        try {
            return explorerServiceProvider.get().create(type, name, folderNode, PermissionInheritance.DESTINATION)
                    .getDocRef();
        } catch (final RuntimeException e) {
            throw new IllegalStateException("The " + (DataConnectionDoc.TYPE.equals(type)
                    ? "Data Connection"
                    : "Visualisation") + " couldn't be created in the folder: " + message(e), e);
        }
    }

    private void deleteQuietly(final DocRef doc) {
        try {
            explorerNodeServiceProvider.get().getNode(doc)
                    .ifPresent(node -> explorerServiceProvider.get().delete(List.of(node)));
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> "Unable to delete the empty " + doc + " after failing to fill it", e);
        }
    }

    /// Chooses the name of a build's Data Connection and Visualisation in a folder: the first of the name and its
    /// numbered names ([TimelineDataConnection#numbered]) that no Data Connection or Visualisation there holds, or
    /// that a Data Connection of this build's holds (written by an earlier click, or offered again).
    ///
    /// @param children     The folder's documents.
    /// @param name         The build's name ([TimelineDataConnection#name]).
    /// @param isThisBuilds Says whether a Data Connection is this build's ([#isThisBuilds]).
    /// @return The name, and this build's Data Connection that holds it, if one does.
    static Choice choose(final List<ExplorerNode> children,
                         final String name,
                         final Predicate<DocRef> isThisBuilds) {
        for (int number = 1; ; number++) {
            final String candidate = TimelineDataConnection.numbered(name, number);
            final List<DocRef> dataConnections = all(children, DataConnectionDoc.TYPE, candidate);
            final Optional<DocRef> own = dataConnections.stream().filter(isThisBuilds).findFirst();
            if (own.isPresent()) {
                return new Choice(candidate, own.get());
            }
            // Its events' Data Connection's name too ([TimelineDataConnection#eventsName]).
            if (dataConnections.isEmpty() && all(children, VisualisationDoc.TYPE, candidate).isEmpty()
                && all(children, DataConnectionDoc.TYPE, TimelineDataConnection.eventsName(candidate)).isEmpty()) {
                return new Choice(candidate, null);
            }
        }
    }

    /// Says whether a Data Connection is a build's: it holds the build's table, as written, and its description
    /// (which says when it was built), and the user may edit it.
    ///
    /// @param documentAccess Reads it and checks the user may edit it.
    /// @param doc            The Data Connection.
    /// @param description    The build's description ([TimelineDataConnection#description]).
    /// @param hash           The SHA-256 of the build's table, as hex.
    /// @return True if it is the build's; false if it isn't, or can't be read.
    static boolean isThisBuilds(final DocumentAccess documentAccess,
                                final DocRef doc,
                                final String description,
                                final String hash) {
        try {
            return documentAccess.canEdit(doc) && documentAccess.handler(DataConnectionDoc.TYPE)
                    .map(handler -> handler.readDocument(doc))
                    .filter(DataConnectionDoc.class::isInstance)
                    .map(DataConnectionDoc.class::cast)
                    .filter(read -> Objects.equals(description, read.getDescription()))
                    .map(read -> NullSafe.get(read, DataConnectionDoc::getCsv, CsvSettings::getData))
                    .filter(data -> hash.equals(ProposeCodeChangeTool.sha256(data)))
                    .isPresent();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read Data Connection {}: {}", doc, e.getMessage()));
            return false;
        }
    }

    private static List<DocRef> all(final List<ExplorerNode> children, final String type, final String name) {
        return children.stream()
                .map(ExplorerNode::getDocRef)
                .filter(Objects::nonNull)
                .filter(doc -> type.equals(doc.getType()) && Objects.equals(name, doc.getName()))
                .toList();
    }

    /// @param children A folder's documents.
    /// @param type     A document type.
    /// @param name     A name.
    /// @return The first of the type with the name, if there is one.
    static Optional<DocRef> named(final List<ExplorerNode> children, final String type, final String name) {
        return children.stream()
                .map(ExplorerNode::getDocRef)
                .filter(Objects::nonNull)
                .filter(doc -> type.equals(doc.getType()) && Objects.equals(name, doc.getName()))
                .findFirst();
    }

    private static String message(final RuntimeException e) {
        return Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName());
    }


    // --------------------------------------------------------------------------------


    /// What was written.
    ///
    /// @param dataConnection The Data Connection.
    /// @param visualisation  The timeline chart's Visualisation.
    /// @param rewritten      This build's Data Connection, rewritten (a second click), or null if it was new.
    /// @param config         The dashboard's settings.
    /// @param folder         The folder, as the explorer tree holds it, for the New Dashboard dialog.
    /// @param events         The Data Connection of the timeline's events, whose table lists a clicked bar's; null
    ///                       where none was written.
    /// @param eventsProblem  Why the events couldn't be written (the dashboard's table is then the timeline's own
    ///                       rows); null where they were, or weren't to be.
    public record Written(DocRef dataConnection,
                          DocRef visualisation,
                          DocRef rewritten,
                          DashboardConfig config,
                          ExplorerNode folder,
                          DocRef events,
                          String eventsProblem) {

    }


    /// A build's name in a folder.
    ///
    /// @param name The name of its Data Connection and Visualisation.
    /// @param own  This build's Data Connection that holds it, or null for none (both are new).
    record Choice(String name, DocRef own) {

    }
}
