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

import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.TabSnapshots.StoredTabSnapshot;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolUserAction;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.propose.ProposeCodeChangeTool;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.vis.ChartCheck;
import stroom.ai.impl.vis.ChartKind;
import stroom.ai.impl.vis.ChartLibraries;
import stroom.ai.impl.vis.ChartLibraries.EChartsInstall;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dataconnection.shared.DataConnectionDoc;
import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerConstants;
import stroom.explorer.shared.ExplorerNode;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.NullSafe;
import stroom.visualisation.shared.VisualisationDoc;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/// `propose_timeline_dashboard`: offers the user one button that puts a timeline the chat built
/// (`activity_timeline`) on a dashboard, as a dashboard can't read the chat's workspace. The button writes the
/// timeline's finest spans (`spans.csv`) or its levels (`levels.csv`), as they are, as a CSV Data Connection
/// (stroom#6010) in the folder the user chooses, named for the entity, the period and the table, and described as the
/// dated snapshot it is ([TimelineDataConnection]), with its timeline chart as a Visualisation beside it; then
/// opens Stroom's New Dashboard dialog for a dashboard of them: a query of the Data Connection, the chart, and a
/// table a click on a bar filters to its interval ([TimelineDashboardConfig]). Nothing is written until the user
/// clicks it ([TimelineDashboards]).
///
/// A new action of `activity_timeline` would run the whole timeline again (its searches and side calls) for what
/// its tables already hold, and `propose_dashboard` reads data sources, never the workspace; so this is a tool of its
/// own in the timelines group, offered only once the group is turned on.
///
/// Each build of the timeline gets its own Data Connection and Visualisation: an
/// earlier build's in the folder, of any period or columns (an older Stroom's `activity_label` before
/// `theme_label`), is left as it is for the dashboards built on it, and a name it holds is numbered for the new one
/// ([TimelineDashboards#choose]); offering the same build again names its own documents, which the button rewrites.
/// Needs Create (Data Connection and Visualisation) in the folder, checked before the button is offered.
public class ProposeTimelineDashboardTool extends AbstractWorkspaceTool {

    static final String ENTITY_ARG = ActivityTimelineTool.ENTITY_ARG;
    static final String TABLE_ARG = "table";
    static final String FOLDER_ARG = "folder";
    static final String DETAIL_ARG = "detail";
    /// The folder form's key (the detail asked in it too where both are).
    static final String FOLDER_FORM = "timeline-dashboard-folder";
    /// The detail form's key, where only the detail is asked.
    static final String DETAIL_FORM = "timeline-dashboard-detail";
    /// The question asked for the folder.
    static final String FOLDER_QUESTION = "Which folder should the timeline's Data Connection and chart go in?";
    /// The question asked for the levels' detail.
    static final String DETAIL_QUESTION = "Which level of detail should the dashboard's timeline show?";
    /// The most rows of the table the chart check reads.
    static final int SAMPLE_ROWS = 2_000;

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final DocumentAccess documentAccess;
    private final ChartLibraries chartLibraries;
    private final Provider<TabSnapshots> tabSnapshotsProvider;
    private final DataSourceAccess dataSourceAccess;

    /// @param workspace            The chats' workspaces, holding the timeline's tables.
    /// @param documentAccess       Finds the folder, its documents and the user's permissions on them.
    /// @param chartLibraries       Finds ECharts, which draws the chart.
    /// @param tabSnapshotsProvider Gives the dashboard attached to the chat's question, whose folder is suggested.
    /// @param dataSourceAccess     Says whether the user can use an Elastic Index, which a timeline reads.
    @Inject
    ProposeTimelineDashboardTool(final ChatWorkspace workspace,
                                 final DocumentAccess documentAccess,
                                 final ChartLibraries chartLibraries,
                                 final Provider<TabSnapshots> tabSnapshotsProvider,
                                 final DataSourceAccess dataSourceAccess) {
        super(ToolName.PROPOSE_TIMELINE_DASHBOARD, workspace);
        this.documentAccess = documentAccess;
        this.chartLibraries = chartLibraries;
        this.tabSnapshotsProvider = tabSnapshotsProvider;
        this.dataSourceAccess = dataSourceAccess;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .note("Offered only if the user may create a Data Connection and a Visualisation in the folder; "
                      + "the button writes them as the user, and the New Dashboard dialog checks the dashboard's "
                      + "folder.")
                .build();
    }

    /// Offered to a user who can use an Elastic Index, as `activity_timeline` is: there is no timeline to put on a
    /// dashboard without one.
    ///
    /// @return True if the user can use at least one Elastic Index.
    @Override
    public boolean isUsable() {
        return dataSourceAccess.canUseAny(ElasticIndexDoc.TYPE);
    }

    @Override
    public boolean isChatOnly() {
        // The user writes it with a button in the chat.
        return true;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(ToolDescription.builder()
                        .general("Puts an activity timeline built in this session on a dashboard, when the user "
                                 + "wants it there rather than in the chat: offers one button that writes its spans "
                                 + "(activities) or levels table (down to the detail chosen) as a CSV Data "
                                 + "Connection (a dated snapshot, named for the entity and period) with its "
                                 + "timeline chart and its events in the folder the user chooses, then opens the "
                                 + "New Dashboard dialog for a dashboard of the chart and a table of the events a "
                                 + "bar's click filters. Each build gets its own (an earlier build's are left for "
                                 + "their dashboards). It holds the user's activity: anyone who can view the folder "
                                 + "can read it. Omit folder (and detail) to ask the user")
                        .chatOnly(" (the attached dashboard's folder suggested)")
                        .general(".")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addStringProperty(ENTITY_ARG, "The user (or entity), as the timeline was built for.")
                        .addEnumProperty(TABLE_ARG, TimelineDataConnection.TABLES, "Which table: spans (the "
                                                                                    + "activities) or levels "
                                                                                    + "(themes, tasks and "
                                                                                    + "activities).")
                        .addStringProperty(FOLDER_ARG, "Optional: the folder, by UUID or Explorer path, as the "
                                                       + "user chose it.")
                        .addEnumProperty(DETAIL_ARG, TimelineDataConnection.DETAILS, "Optional, for levels: how "
                                                                                     + "deep the dashboard's "
                                                                                     + "timeline goes, fixed once "
                                                                                     + "built; omit to ask the "
                                                                                     + "user (tasks by default).")
                        .required(ENTITY_ARG, TABLE_ARG)
                        .build())
                .build();
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        final String entity = stringArg(request, ENTITY_ARG);
        final String table = TimelineDataConnection.table(stringArg(request, TABLE_ARG));
        if (entity == null) {
            throw new WorkspaceException("Give " + ENTITY_ARG + ": the user (or entity) whose timeline to put on a "
                                         + "dashboard.");
        }
        if (table == null) {
            throw new WorkspaceException("Give " + TABLE_ARG + ": " + String.join(" or ",
                    TimelineDataConnection.TABLES) + ".");
        }
        if (context.runContext().isEmpty()) {
            return ToolResult.text("Error: a button can only be offered while answering a question in a chat.");
        }
        final SessionWorkspace workspace = sessionWorkspace(context);
        final String timelineFolder = ActivityTimelineTool.FOLDER + ActivityTimelineTool.safe(entity) + "/";
        final TimelineSnapshot snapshot = TimelineSnapshot.read(workspace, timelineFolder)
                .filter(found -> entity.strip().equals(found.entity()))
                .orElse(null);
        if (snapshot == null) {
            return ToolResult.text("Error: this chat has no timeline of " + entity + " yet (or it was built before "
                                   + "Stroom wrote what a dashboard needs): build it with activity_timeline first.");
        }
        final boolean levels = TimelineDataConnection.LEVELS.equals(table);
        final String givenDetail = levels
                ? stringArg(request, DETAIL_ARG)
                : null;
        if (givenDetail != null && !TimelineDataConnection.isDetail(givenDetail)) {
            throw new WorkspaceException("Give " + DETAIL_ARG + " as " + String.join(", ",
                    TimelineDataConnection.DETAILS) + ", or leave it out to ask the user.");
        }
        final WorkspacePath path = WorkspacePath.parse(timelineFolder + TimelineDataConnection.file(table));
        final Table whole = read(workspace, path).orElse(null);
        if (whole == null) {
            return ToolResult.text("Error: the timeline of " + entity + " has no " + path + ": build it again with "
                                   + "activity_timeline.");
        }
        final Optional<String> headerProblem = TimelineDataConnection.headerProblem(table, String.join(",",
                whole.header()));
        if (headerProblem.isPresent()) {
            return ToolResult.text("Error: " + path + " can't be written as a Data Connection: "
                                   + headerProblem.get() + ". Build the timeline again with activity_timeline.");
        }
        if (whole.count() == 0) {
            return ToolResult.text("Error: " + path + " has no rows, so there is nothing to put on a dashboard"
                                   + (levels
                    ? ": the themes are found only with view levels (or both, or characterise)."
                    : "."));
        }

        final Choices chosen = choose(request, context, levels && givenDetail == null).orElse(null);
        if (chosen == null) {
            return ToolResult.text("No button was offered: the user didn't choose "
                                   + (stringArg(request, FOLDER_ARG) == null
                    ? "a folder for the Data Connection. Ask which, or give " + FOLDER_ARG + "."
                    : "the level of detail. Ask which, or give " + DETAIL_ARG + "."));
        }
        final DocRef folder = chosen.folder();
        // The levels at the detail chosen (fixed once the dashboard is built), the spans as they are.
        final String detail = levels
                ? TimelineDataConnection.detail(givenDetail != null
                ? givenDetail
                : chosen.detail())
                : null;
        final Table rows = levels
                ? parse(TimelineDataConnection.atDetail(whole.csv(), detail), path)
                : whole;
        if (rows.count() == 0) {
            return ToolResult.text("Error: " + path + " has no rows at the " + detail + " detail, so there is "
                                   + "nothing to put on a dashboard: choose more detail.");
        }
        if (rows.count() > DataConnectionDoc.DEFAULT_MAX_ROWS) {
            return ToolResult.text("Error: " + path + " has " + rows.count() + " rows" + (levels
                    ? " at the " + detail + " detail"
                    : "") + ", more than a Data Connection reads (" + DataConnectionDoc.DEFAULT_MAX_ROWS + "): "
                                   + "build the timeline for a shorter period" + (levels
                    ? ", or choose less detail."
                    : "."));
        }
        final String where = "folder '" + folderPath(folder) + "'";
        final List<String> cannot = new ArrayList<>();
        if (!documentAccess.canCreate(folder, DataConnectionDoc.TYPE)) {
            cannot.add("a Data Connection");
        }
        if (!documentAccess.canCreate(folder, VisualisationDoc.TYPE)) {
            cannot.add("a Visualisation");
        }
        if (!cannot.isEmpty()) {
            return ToolResult.text("No button was offered: you don't have permission to create "
                                   + String.join(" or ", cannot) + " in " + where + ". Ask the user for a folder "
                                   + "they may create documents in, or ask someone who can to grant Create there.");
        }
        final EChartsInstall echarts = chartLibraries.findECharts().orElse(null);
        if (echarts == null || !chartLibraries.currentUserCanUse(echarts.script())) {
            return ToolResult.text("No button was offered: the timeline chart is drawn with ECharts, which "
                                   + (echarts == null
                    ? "isn't installed as a Script doc"
                    : "you don't have Use permission on (Script '" + echarts.script().getName() + "')")
                                   + ". Ask an administrator for it, or draw the timeline in the chat with "
                                   + "gantt_chart.");
        }

        // The levels laned as the chat's chart lanes them: by day up to 7 days, by week past that, or one lane.
        final boolean byWeek = TimelineWindow.byWeek(snapshot.fromMs(), snapshot.toMs());
        final Map<String, String> mappings = TimelineDashboardConfig.mappings(table, snapshot.lanes(), byWeek,
                snapshot.characterised());
        final String laneTitle = laneTitle(snapshot, table, byWeek);
        final ChartCheck.Result check = ChartCheck.check(ChartKind.TIMELINE, mappings,
                TimelineDashboardConfig.chartStyle(mappings, laneTitle),
                TimelineDashboardConfig.chartColumns(table), new ChartCheck.Sample(rows.header(), rows.sample()));
        if (!check.ok()) {
            return ToolResult.text("No button was offered: the timeline chart can't be drawn from " + path + ": "
                                   + String.join(" ", check.problems()));
        }

        final List<ExplorerNode> children = documentAccess.children(folder);
        final String description = TimelineDataConnection.description(snapshot, table, detail);
        final String hash = ProposeCodeChangeTool.sha256(whole.csv());
        final String writtenHash = ProposeCodeChangeTool.sha256(rows.csv());
        final TimelineDashboards.Choice choice = TimelineDashboards.choose(children, TimelineDataConnection.name(
                        snapshot.entity(), snapshot.fromMs(), snapshot.toMs(),
                        TimelineDataConnection.zone(snapshot.zone()), table, detail),
                doc -> TimelineDashboards.isThisBuilds(documentAccess, doc, description, writtenHash));
        // The events beside the table, for the dashboard's table to list a clicked bar's.
        final WorkspacePath eventsPath = WorkspacePath.parse(timelineFolder + ActivityTimelineTool.EVENTS_FILE);
        final String eventsHash = eventsHash(workspace, eventsPath);
        final String name = choice.name();
        // Earlier builds' are left for the dashboards built on them.
        final List<DocRef> earlier = children.stream()
                .map(ExplorerNode::getDocRef)
                .filter(doc -> doc != null && DataConnectionDoc.TYPE.equals(doc.getType())
                               && TimelineDataConnection.isFor(doc.getName(), snapshot.entity(), table)
                               && !doc.equals(choice.own()))
                .toList();
        final TimelineDashboardPlan plan = new TimelineDashboardPlan(snapshot.entity(), table, path.toString(),
                hash, rows.count(), snapshot.fromMs(), snapshot.toMs(), description, mappings, laneTitle,
                snapshot.incomplete(), detail, snapshot.zone(), eventsHash == null
                ? null
                : eventsPath.toString(), eventsHash);

        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("doc", ProposeCodeChangeTool.docRefMap(folder));
        arguments.put("name", name);
        arguments.put("plan", plan.toJson());
        arguments.put("summary", rows.count() + " " + (levels
                ? "level rows down to the " + detail
                : "spans") + " of " + snapshot.entity() + ", as built at " + snapshot.builtShown() + ".");
        final ToolUserAction action = new ToolUserAction("create-timeline-dashboard-" + SEQUENCE.incrementAndGet(),
                UserActions.CREATE_TIMELINE_DASHBOARD, arguments);
        documentAccess.logView(context.session(), folder, "Folder for a timeline's Data Connection, offered by "
                                                          + ToolName.PROPOSE_TIMELINE_DASHBOARD.id());
        final StringBuilder text = new StringBuilder(describe(name, where, snapshot, table, rows.count(), mappings,
                laneTitle, choice.own() != null, earlier, check, documentAccess.canCreate(folder, DashboardDoc.TYPE),
                eventsHash != null, detail));
        if (levels) {
            text.append("\nDetail: the timeline shows the ").append(detail).append(" (")
                    .append(switch (TimelineDataConnection.finestLevel(detail)) {
                        case 1 -> "the themes only";
                        case 2 -> "the themes and their tasks";
                        default -> "every level, down to the activities";
                    })
                    .append("), ").append(givenDetail != null
                            ? "as the call gave it"
                            : chosen.asked()
                                    ? "as the user chose it"
                                    : "the default, as no form could be shown to ask")
                    .append("; fixed once the dashboard is built (offer the button again for another).");
        }
        return ToolResult.text(text.toString()).withUserAction(action);
    }

    // The SHA-256 of the timeline's events table, or null where it has none.
    private static String eventsHash(final SessionWorkspace workspace, final WorkspacePath path) {
        if (workspace.find(path).isEmpty()) {
            return null;
        }
        try {
            return ProposeCodeChangeTool.sha256(Files.readString(workspace.localFile(path), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// What the button says, as the chat shows it (`UserActionsUi#buttonText`): for the levels, the detail it
    /// writes them at.
    ///
    /// @param detail The levels' detail ([TimelineDataConnection#DETAILS]), or null for the spans.
    /// @return The button's text, e.g. `Create Data Connection and dashboard (Tasks)…`.
    static String buttonText(final String detail) {
        return detail == null
                ? "Create Data Connection and dashboard…"
                : "Create Data Connection and dashboard (" + TimelineDataConnection.detailName(detail) + ")…";
    }

    // What the lanes are: the levels' worked out again from the period (a snapshot built before the levels were
    // laned by week past 7 days titled its lanes by day), the spans' as the run titled them.
    private static String laneTitle(final TimelineSnapshot snapshot, final String table, final boolean byWeek) {
        if (!TimelineDataConnection.LEVELS.equals(table)) {
            return snapshot.laneTitles().get(table);
        }
        final String zone = TimelineDataConnection.zone(snapshot.zone()).getId();
        return TimelineLaneTitles.activities(snapshot.lanes(), zone, byWeek);
    }

    // What the user has been offered, for the model to tell them.
    private static String describe(final String name,
                                   final String where,
                                   final TimelineSnapshot snapshot,
                                   final String table,
                                   final int rows,
                                   final Map<String, String> mappings,
                                   final String laneTitle,
                                   final boolean rewrite,
                                   final List<DocRef> earlier,
                                   final ChartCheck.Result check,
                                   final boolean canCreateDashboard,
                                   final boolean events,
                                   final String detail) {
        final StringBuilder sb = new StringBuilder("The user has been offered a '" + buttonText(detail)
                                                   + "' button. Nothing is written until they click it; then Stroom, "
                                                   + "as the user, ");
        sb.append(rewrite
                        ? "rewrites Data Connection '" + name + "' (written from this same build before)"
                        : "writes Data Connection '" + name + "'")
                .append(" in ").append(where).append(": the ").append(rows).append(" rows of ")
                .append(TimelineDataConnection.file(table)).append(" as a CSV, a snapshot as built at ")
                .append(snapshot.builtShown())
                .append(" (its description says so, and from which sources), typed (start and end Date), its time "
                        + "field start; and beside it Visualisation '")
                .append(name).append("', a timeline of start to end, label ").append(mappings.get("label"))
                .append(NullSafe.getOrElse(mappings.get("lane"), lane -> ", lane " + lane, ", one lane"))
                .append(NullSafe.getOrElse(laneTitle, title -> " (titled '" + title + "')", ""))
                .append(", colour ").append(mappings.get("colour"))
                .append(", each bar's label drawn in it and its tooltip saying when, how long, how many events "
                        + "and what happened");
        if (events) {
            sb.append("; and Data Connection '").append(TimelineDataConnection.eventsName(name))
                    .append("' of the timeline's events, each with the bars it is part of. Then Stroom's New "
                            + "Dashboard dialog opens in that folder for a dashboard of a query of each over the "
                            + "timeline's period, the chart (drawn from its own unfiltered table, in a hidden tab "
                            + "behind it), and a table of the events in time order (with StreamId and EventId, so "
                            + "each opens), which a click on a bar filters to that bar's events; a click on the bar "
                            + "again, or on the chart's background, shows every event again.");
        } else {
            sb.append(". Then Stroom's New Dashboard dialog opens in that folder for a dashboard of a query of the "
                      + "Data Connection over the timeline's period, the chart (drawn from its own unfiltered table, "
                      + "in a hidden tab behind it), and a table of its columns in time order, which a click on a "
                      + "bar filters to the rows starting within the bar's interval; a click on the bar again, or "
                      + "on the chart's background, shows every row again.");
        }
        if (!earlier.isEmpty()) {
            final boolean one = earlier.size() == 1;
            sb.append(one
                            ? " Data Connection "
                            : " Data Connections ").append(earlier.stream().map(doc -> "'" + doc.getName() + "'")
                            .collect(Collectors.joining(", ")))
                    .append(one
                            ? " in that folder, of an earlier timeline of "
                            : " in that folder, of earlier timelines of ").append(snapshot.entity())
                    .append(one
                            ? ", and its chart are"
                            : ", and their charts are").append(" left as they are for the dashboards built on them.");
        }
        if (!canCreateDashboard) {
            sb.append(" The user can't create a dashboard in that folder: they choose another in the dialog.");
        }
        sb.append("\nPrivacy: the Data Connection holds ").append(snapshot.entity())
                .append("'s activity, with the folder's permissions: anyone who can view ").append(where)
                .append(" can read it. Tell the user so, and that it isn't updated (building the timeline again "
                        + "writes a new one beside it). Tell them about the button rather than saying it was written.");
        if (!check.warnings().isEmpty()) {
            sb.append("\nThe chart: ").append(String.join(" ", check.warnings()));
        }
        return sb.toString();
    }

    // The folder (the call's; else asked, the attached dashboard's folder suggested) and, where it is wanted and
    // not given, the levels' detail (asked in the same form, Tasks recommended; the default where no form can be
    // shown). Empty if the user declined.
    private Optional<Choices> choose(final ToolCall request,
                                     final ToolCallContext context,
                                     final boolean detailWanted) {
        final String given = stringArg(request, FOLDER_ARG);
        DocRef folder = null;
        if (given != null) {
            folder = documentAccess.findFolder(given).orElse(null);
            if (folder == null || !ExplorerConstants.FOLDER_TYPE.equals(folder.getType())) {
                throw new WorkspaceException("No folder '" + given + "' that you can see. Give a folder's UUID or "
                                             + "Explorer path.");
            }
        }
        final boolean canAsk = context.userQuestions().canAsk();
        if (folder == null && !canAsk) {
            throw new WorkspaceException("Give " + FOLDER_ARG + ": the folder the user chose for the Data "
                                         + "Connection.");
        }
        final boolean askDetail = detailWanted && canAsk;
        if (folder != null && !askDetail) {
            return Optional.of(new Choices(folder, null, false));
        }

        final Map<String, Object> properties = new LinkedHashMap<>();
        if (folder == null) {
            final String suggested = dashboardFolder(context).orElse(null);
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("type", "string");
            field.put("title", "Folder");
            field.put("description", "An Explorer path, e.g. /Investigations/Case 12. The timeline goes there with "
                                     + "its permissions: anyone who can view the folder can read it.");
            if (suggested != null) {
                field.put("default", suggested);
            }
            // The folder suggested its example, else what the box is for alone: no invented folder.
            FormPlaceholders.put(field, FormPlaceholders.of(suggested, "the folder the timeline goes in"));
            properties.put(FOLDER_ARG, field);
        }
        if (askDetail) {
            properties.put(DETAIL_ARG, detailField());
        }
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        form.put("properties", properties);
        form.put("required", List.copyOf(properties.keySet()));
        final String question = folder == null
                ? (askDetail
                ? FOLDER_QUESTION + " " + DETAIL_QUESTION
                : FOLDER_QUESTION)
                : DETAIL_QUESTION;
        final String title = folder == null
                ? "Dashboard folder"
                : "Dashboard details";
        final ElicitResult answer = context.formTitled(title).userQuestions()
                .ask(ToolName.PROPOSE_TIMELINE_DASHBOARD.id(), UserQuestions.formCallId(
                request.id(),
                folder == null
                        ? FOLDER_FORM
                        : DETAIL_FORM), question, form);
        McpElicitations.unlessSentInstead(answer, question, ToolName.PROPOSE_TIMELINE_DASHBOARD.id(), "");
        if (answer.action() != ElicitResult.Action.ACCEPT) {
            return Optional.empty();
        }
        final Map<String, Object> content = NullSafe.map(answer.content());
        if (folder == null) {
            final Object value = content.get(FOLDER_ARG);
            final String chosen = value == null
                    ? ""
                    : String.valueOf(value).strip();
            folder = documentAccess.findFolder(chosen).orElse(null);
            if (folder == null || !ExplorerConstants.FOLDER_TYPE.equals(folder.getType())) {
                throw new WorkspaceException("No folder '" + chosen + "' that you can see: ask the user again for a "
                                             + "folder's Explorer path.");
            }
        }
        final Object detail = content.get(DETAIL_ARG);
        return Optional.of(new Choices(folder, askDetail && detail != null
                ? TimelineDataConnection.detail(String.valueOf(detail))
                : null, askDetail));
    }

    // The detail's field: the chat's chart's levels, Tasks recommended (the chart opens there).
    private static Map<String, Object> detailField() {
        final Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "string");
        field.put("title", "Level of detail");
        field.put("description", "Fixed once the dashboard is built: its Data Connection holds only these levels.");
        field.put("oneOf", List.of(
                Map.of("const", TimelineDataConnection.THEMES, "title", "Themes"),
                Map.of("const", TimelineDataConnection.TASKS, "title", "Tasks (recommended)"),
                Map.of("const", TimelineDataConnection.ACTIVITIES, "title", "Activities (all levels)")));
        field.put("default", TimelineDataConnection.DEFAULT_DETAIL);
        return field;
    }

    // A folder's own Explorer path, e.g. /Investigations/Case 12 (DocumentAccess#path gives the folder holding it).
    private String folderPath(final DocRef folder) {
        if (ExplorerConstants.SYSTEM_DOC_REF.getUuid().equals(folder.getUuid())) {
            return "/";
        }
        final String parent = documentAccess.path(folder);
        final String name = NullSafe.nonBlankStringElse(folder.getName(), folder.getUuid());
        return parent.endsWith("/")
                ? parent + name
                : parent + "/" + name;
    }

    // The Explorer path of the folder holding the dashboard attached to the chat's latest question, if one is.
    private Optional<String> dashboardFolder(final ToolCallContext context) {
        try {
            if (context.session().chatId().isEmpty()) {
                return Optional.empty();
            }
            final StoredTabSnapshot tab = tabSnapshotsProvider.get()
                    .forLatestQuestion(context.session().chatId().getAsInt()).orElse(null);
            if (tab == null || tab.docRef() == null || !DashboardDoc.TYPE.equals(tab.docRef().getType())) {
                return Optional.empty();
            }
            return Optional.of(documentAccess.path(tab.docRef()));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    // The table: its header, its rows' count and a sample of them, and its CSV.
    private static Optional<Table> read(final SessionWorkspace workspace, final WorkspacePath path) {
        if (workspace.find(path).isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(parse(Files.readString(workspace.localFile(path), StandardCharsets.UTF_8), path));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // A table's CSV: its header, its rows' count and a sample of them.
    private static Table parse(final String csv, final WorkspacePath path) {
        final List<String> header = new ArrayList<>();
        final List<List<String>> sample = new ArrayList<>();
        int count = 0;
        try (final CSVParser parser = CSVParser.parse(new StringReader(csv), CSVFormat.DEFAULT)) {
            for (final CSVRecord record : parser) {
                if (record.getRecordNumber() == 1) {
                    header.addAll(record.toList());
                } else {
                    count++;
                    if (sample.size() < SAMPLE_ROWS) {
                        sample.add(record.toList());
                    }
                }
            }
        } catch (final IOException | UncheckedIOException | IllegalStateException e) {
            throw new WorkspaceException(path + " can't be read as CSV: " + e.getMessage());
        }
        return new Table(csv, header, count, sample);
    }


    // --------------------------------------------------------------------------------


    // A table read from the workspace.
    private record Table(String csv, List<String> header, int count, List<List<String>> sample) {

    }


    // What the user chose (or the call gave): the folder, and the levels' detail where it was asked (else null);
    // asked if a form was shown.
    private record Choices(DocRef folder, String detail, boolean asked) {

    }
}
