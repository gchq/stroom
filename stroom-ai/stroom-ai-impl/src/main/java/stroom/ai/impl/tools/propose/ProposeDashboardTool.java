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

package stroom.ai.impl.tools.propose;

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.DashboardBuilder;
import stroom.ai.impl.DashboardBuilder.Built;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.BuildProgress;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolUserAction;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.StroomQlFormatter;
import stroom.ai.impl.tools.query.StroomQlUseCheck;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.shared.AiToolCategory;
import stroom.dashboard.shared.ValidateExpressionResult;
import stroom.docref.DocRef;
import stroom.query.impl.QueryService;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/// `propose_dashboard` - offers the user a "Create dashboard…" button for a new dashboard built from a StroomQL
/// query the agent has written: the query (kept as StroomQL, or turned into a classic expression query, as the user
/// chose), a table of the columns its `select` gives, and, if the user wants one, a data preview (Text) widget.
/// It creates nothing itself: the button opens Stroom's own New Dashboard dialog with the suggested name, and the
/// dashboard is only created, with the agent's settings, if the user confirms the dialog (which checks their
/// permission to create it in the folder they choose, and logs it as Stroom logs any new document). The query must
/// be valid and read a data source the user can use, and the dashboard must be one Stroom can build from it.
///
/// While the session's build has an indexing pipeline whose indexing isn't verified ([BuildProgress]), it is refused:
/// the plan's indexing steps end with verify_index, which makes the build's own dashboard over the data's real time
/// window.
public class ProposeDashboardTool extends AbstractWorkspaceTool {

    static final String NAME_ARG = "name";
    static final String QUERY_ARG = "query";
    static final String QUERY_TYPE_ARG = "query_type";
    static final String PREVIEW_ARG = "preview";
    static final String DESCRIPTION_ARG = "description";
    static final int MAX_NAME_CHARS = 200;

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final StroomQlUseCheck useCheck;
    private final AiAuditLog auditLog;
    private final Provider<QueryService> queryServiceProvider;
    private final DashboardBuilder dashboardBuilder;
    private final Optional<BuildProgress> buildProgress;

    @Inject
    ProposeDashboardTool(final ChatWorkspace workspace,
                         final StroomQlUseCheck useCheck,
                         final Provider<QueryService> queryServiceProvider,
                         final DashboardBuilder dashboardBuilder,
                         final AiAuditLog auditLog,
                         final Optional<BuildProgress> buildProgress) {
        super(ToolName.PROPOSE_DASHBOARD, workspace);
        this.useCheck = useCheck;
        this.auditLog = auditLog;
        this.queryServiceProvider = queryServiceProvider;
        this.dashboardBuilder = dashboardBuilder;
        this.buildProgress = buildProgress;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.USE)
                .build();
    }

    @Override
    public boolean isChatOnly() {
        // It proposes a dashboard to the user in the chat, for them to open.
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
                        .general("Offers the user a 'Create dashboard…' button for a new Dashboard built from your "
                                 + "StroomQL: a query, a table of the columns your select gives (with any grouping, "
                                 + "sorting and limit), and optionally a data preview (a Text widget showing the "
                                 + "event of the selected row). It creates nothing itself")
                        .chatOnly(": the button opens Stroom's New Dashboard dialog with the name you suggest")
                        .general(". Before using it, ask the user")
                        .chatOnly(" with one ask_user call")
                        .general(": whether the query should be StroomQL or Expression Language (classic); which "
                                 + "fields the table should show, unless their request says")
                        .chatOnly(" (offer sets of fields from describe_data_source as options)")
                        .general("; whether they want a data preview; and which data source, if more than one "
                                 + "could hold what they asked for. Write the query in StroomQL either way: for "
                                 + "classic, Stroom turns its where clause into the query's expression and its "
                                 + "select into the table's columns. Validate it first. While a build's indexing "
                                 + "isn't verified, it is refused: follow the build's plan (verify_index makes its "
                                 + "dashboard).")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addStringProperty(NAME_ARG, "The name to suggest for the new dashboard.")
                        .addStringProperty(QUERY_ARG, "The StroomQL, with a select clause giving the table's "
                                                      + "columns.")
                        .addEnumProperty(QUERY_TYPE_ARG, DashboardBuilder.QUERY_TYPES, "As the user chose: "
                                + DashboardBuilder.STROOMQL + " keeps the query as StroomQL (an Embedded "
                                + "Query, which shows its own table); " + DashboardBuilder.CLASSIC + " makes an "
                                + "Expression Language query and a separate table. Classic can't hold joins, window, "
                                + "filter, having or show clauses.")
                        .addBooleanProperty(PREVIEW_ARG, "Whether the user wants a data preview below the table, "
                                                         + "as they answered when asked. It needs ungrouped "
                                                         + "rows: if the query groups, say so when you ask.")
                        .addStringProperty(DESCRIPTION_ARG, ToolDescription.builder()
                                .general("Optional. A sentence saying what the dashboard shows")
                                .chatOnly(", shown with the button")
                                .general(".")
                                .build())
                        .required(NAME_ARG, QUERY_ARG, QUERY_TYPE_ARG, PREVIEW_ARG)
                        .build())
                .build();
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        final String name = stringArg(request, NAME_ARG);
        // Laid out as people write queries, as it is what an Embedded Query will hold.
        final String query = StroomQlFormatter.format(rawArg(request, QUERY_ARG));
        final String queryType = stringArg(request, QUERY_TYPE_ARG);
        if (name == null || name.length() > MAX_NAME_CHARS || name.chars().anyMatch(Character::isISOControl)) {
            throw new WorkspaceException("Give a name for the dashboard, of at most " + MAX_NAME_CHARS
                                         + " characters on one line.");
        }
        if (query == null || query.isBlank()) {
            throw new WorkspaceException("Give the query's StroomQL.");
        }
        if (query.length() > limits(context).getMaxQueryLength()) {
            throw new WorkspaceException("The query may be at most " + limits(context).getMaxQueryLength()
                                         + " characters.");
        }
        if (!(argsMap(request).get(PREVIEW_ARG) instanceof final Boolean preview)) {
            throw new WorkspaceException("Say whether the user wants a data preview (true or false). If they "
                                         + "haven't said, ask them with ask_user.");
        }
        if (context.runContext().isEmpty()) {
            return ToolResult.text("Error: a button can only be offered while answering a question in a chat.");
        }
        // Mid-build, an agent may skip the processor filter and verify_index and propose a dashboard over the last
        // 24 hours, which would show none of the sample's months-old events.
        final Optional<String> notYet = buildProgress.flatMap(progress -> progress.beforeDashboard(context));
        if (notYet.isPresent()) {
            return ToolResult.text(notYet.get());
        }
        final QueryService queryService = queryServiceProvider.get();
        // Every data source the query names, joined ones too, must be one the user can use.
        final StroomQlUseCheck.Checked checked = useCheck.check(query);
        if (!checked.usable()) {
            auditLog.processedDocuments(context.session(), checked.audited(), ToolName.PROPOSE_DASHBOARD.id(), query,
                    "Not offered: " + checked.refusal(), false);
            return ToolResult.text(checked.refusal());
        }
        final DocRef dataSource = checked.first();
        final ValidateExpressionResult validation = queryService.validateQuery(query);
        if (validation == null || !validation.isOk()) {
            auditLog.processedDocuments(context.session(), checked.audited(), ToolName.PROPOSE_DASHBOARD.id(), query,
                    "Not offered: invalid: " + NullSafe.get(validation, ValidateExpressionResult::getString), true);
            return ToolResult.text(
                    "The query is not valid, so no button was offered: "
                    + NullSafe.nonBlankStringElse(NullSafe.get(validation, ValidateExpressionResult::getString),
                     "the parser gave no reason") + "\nFix it and propose it again.");
        }
        final Built built;
        try {
            built = dashboardBuilder.build(name, query, queryType, preview);
        } catch (final IllegalArgumentException e) {
            auditLog.processedDocuments(context.session(), checked.audited(), ToolName.PROPOSE_DASHBOARD.id(), query,
                    "Not offered: " + e.getMessage(), true);
            return ToolResult.text("No button was offered: " + e.getMessage());
        }

        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("name", name);
        arguments.put("query", query.strip());
        arguments.put("query_type", built.queryType());
        arguments.put("preview", preview);
        if (!built.outline().isEmpty()) {
            arguments.put("outline", built.outline());
        }
        NullSafe.consume(stringArg(request, DESCRIPTION_ARG), description -> arguments.put("description", description));
        final ToolUserAction action = new ToolUserAction("create-dashboard-" + SEQUENCE.incrementAndGet(),
                UserActions.CREATE_DASHBOARD, arguments);
        auditLog.processedDocuments(context.session(), checked.audited(), ToolName.PROPOSE_DASHBOARD.id(), query,
                "Offered", true);
        return ToolResult.text(
                "The user has been offered a 'Create dashboard…' button for '" + name + "', reading "
                + DataSourceAccess.describe(dataSource) + ": " + built.describe() + ". Nothing is created until "
                + "they click it and confirm Stroom's New Dashboard dialog, which lets them choose the folder; then "
                + "the dashboard opens in a new tab, ready to run, and is attached to the chat, so they can ask you to "
                + "refine it (propose_dashboard_change). Tell them about the button rather than saying the dashboard "
                + "was created.").withUserAction(action);
    }

    @Override
    public boolean readsUntrustedContent() {
        // It names the data source the query reads as Stroom holds it (a document name, written by whoever made
        // the document), and the parser's errors are not known to quote only what the model wrote.
        return true;
    }
}
