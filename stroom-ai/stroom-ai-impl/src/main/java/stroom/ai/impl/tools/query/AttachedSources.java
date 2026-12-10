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

package stroom.ai.impl.tools.query;

import stroom.ai.api.AiService;
import stroom.ai.impl.ExpressionDescriber;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.TabSnapshots.StoredTabSnapshot;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChatAttachment;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiTabSearch;
import stroom.ai.shared.AskStroomAiContext;
import stroom.ai.shared.DashboardTableContext;
import stroom.ai.shared.QueryTableContext;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.DashboardSearchRequest;
import stroom.dashboard.shared.Search;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.Param;
import stroom.query.api.TimeRange;
import stroom.query.shared.QueryContext;
import stroom.query.shared.QuerySearchRequest;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The default sources the chat's attachments give a person tool (activity_timeline, compare_activity,
/// sequence_query) where the call names none (decided by the user 2026-11-28):
///
/// - **An attached table** (the latest dashboard table or query table attached with the chat's latest question, see
///   [#withLatestQuestion(List)]; one attached with an earlier question isn't used): its query only: its data
///   source, read under its query's conditions (the tool's filter on it) and in its time range (the period, where
///   the call gives none and the table's query is what is read); never row by row, and not its column filters or
///   formatting. Where its data source isn't one the tool can read under a filter, or the user can't use it, that
///   is said and the usual choice made.
/// - **An attached dashboard** (the tab attached to the latest question, a Dashboard): the data sources its
///   searches read.
/// - **Both**: the table, the narrower.
///
/// Anything the call names (sources, a filter, a period) wins: the tools only ask for this where the call names no
/// sources.
public class AttachedSources {

    /// Where a table's default comes from, for the forms and results.
    public static final String TABLE = "the attached table's query";
    /// Where a dashboard's default comes from, for the forms and results.
    public static final String DASHBOARD = "the attached dashboard's sources";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AttachedSources.class);
    private static final Set<AiAttachmentType> TABLES = Set.of(AiAttachmentType.DASHBOARD, AiAttachmentType.QUERY);

    private final Provider<TabSnapshots> tabSnapshotsProvider;
    private final Provider<AiService> aiServiceProvider;
    private final DataSourceAccess dataSourceAccess;
    private final Provider<StroomQlSources> stroomQlSourcesProvider;

    /// @param tabSnapshotsProvider    Gives the tab attached to the chat's latest question.
    /// @param aiServiceProvider       Gives the chat's attachments and what each was made from; null for none.
    /// @param dataSourceAccess        Says which data sources the user can use.
    /// @param stroomQlSourcesProvider Reads a query table's StroomQL for its data source and conditions; null where
    ///                                there are none to read.
    @Inject
    public AttachedSources(final Provider<TabSnapshots> tabSnapshotsProvider,
                           final Provider<AiService> aiServiceProvider,
                           final DataSourceAccess dataSourceAccess,
                           final Provider<StroomQlSources> stroomQlSourcesProvider) {
        this.tabSnapshotsProvider = tabSnapshotsProvider;
        this.aiServiceProvider = aiServiceProvider;
        this.dataSourceAccess = dataSourceAccess;
        this.stroomQlSourcesProvider = stroomQlSourcesProvider;
    }

    /// The default the chat's attachments give, of the data source types the tool reads.
    ///
    /// @param context        The call's context: only a chat has attachments.
    /// @param dashboardTypes The data source types the tool reads; null for any.
    /// @param tableTypes     The data source types the tool can read under a table's query (a subset); null for any.
    /// @return The table's query, else the dashboard's sources, else none; with why a table attached wasn't used.
    public Attached find(final ToolCallContext context,
                         final Set<String> dashboardTypes,
                         final Set<String> tableTypes) {
        if (context == null || context.session().chatId().isEmpty()) {
            return Attached.NONE;
        }
        final int chatId = context.session().chatId().getAsInt();
        String note = null;
        final Table table = latestTable(chatId);
        if (table != null) {
            if (table.problem() != null) {
                note = table.problem();
            } else if (tableTypes != null && !tableTypes.contains(table.source().getType())) {
                note = "The attached table's data source, " + describe(table.source()) + ", isn't one this tool can "
                       + "read under the table's query, so its usual sources were used.";
            } else if (!dataSourceAccess.canUse(table.source())) {
                note = "You can't use the attached table's data source, so its usual sources were used.";
            } else {
                return new Attached(Kind.TABLE, List.of(table.source()), table.filter(), table.from(), table.to(),
                        null);
            }
        }
        final List<DocRef> dashboard = dashboardSources(chatId, dashboardTypes);
        return dashboard.isEmpty()
                ? new Attached(Kind.NONE, List.of(), null, null, null, note)
                : new Attached(Kind.DASHBOARD, dashboard, null, null, null, note);
    }

    // The latest table attached with the chat's latest question, read; null if none was.
    private Table latestTable(final int chatId) {
        if (aiServiceProvider == null) {
            return null;
        }
        try {
            final AiService aiService = aiServiceProvider.get();
            final Set<Integer> withQuestion = withLatestQuestion(NullSafe.list(aiService.getMessages(chatId)));
            if (withQuestion.isEmpty()) {
                return null;
            }
            final List<AiChatAttachment> attachments = NullSafe.list(aiService.getAttachmentsByChatId(chatId));
            for (final AiChatAttachment attachment : attachments.reversed()) {
                if (!TABLES.contains(attachment.getAttachmentType())
                    || !withQuestion.contains(attachment.getId())) {
                    continue;
                }
                final String json = aiService.getAttachmentContextJson(attachment.getId()).orElse(null);
                if (NullSafe.isBlankString(json)) {
                    return new Table(null, null, null, null, "The attached table's query couldn't be read, so "
                                                             + "the usual sources were used.");
                }
                return table(JsonUtil.readValue(json, AskStroomAiContext.class));
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read the chat's attached table: " + e.getMessage(), e);
            return new Table(null, null, null, null, "The attached table's query couldn't be read, so the usual "
                                                     + "sources were used.");
        }
        return null;
    }

    /// The attachments made with the chat's latest question: those attached after the question before it and
    /// before it (decided by the user 2026-11-28). One attached while a run works is given to the model with the
    /// user's next question, so it is that question's; one attached since the latest question isn't yet sent.
    ///
    /// @param messages The chat's messages, in order.
    /// @return The ids of the attachments, empty where the chat has no question.
    static Set<Integer> withLatestQuestion(final List<AiChatMessage> messages) {
        int latest = messages.size() - 1;
        while (latest >= 0 && messages.get(latest).getMessageType() != AiMessageType.USER_MESSAGE) {
            latest--;
        }
        final Set<Integer> ids = new LinkedHashSet<>();
        for (int i = latest - 1; i >= 0; i--) {
            final AiChatMessage message = messages.get(i);
            if (message.getMessageType() == AiMessageType.USER_MESSAGE) {
                break;
            }
            if (message.getMessageType() == AiMessageType.ATTACHMENT && message.getAttachmentId() != null) {
                ids.add(message.getAttachmentId());
            }
        }
        return ids;
    }

    /// The data source, conditions and time range of an attached table's query.
    ///
    /// @param context What the table was attached from.
    /// @return Them, or why they can't be had.
    Table table(final AskStroomAiContext context) {
        return switch (context) {
            case final DashboardTableContext dashboard -> dashboardTable(dashboard);
            case final QueryTableContext query -> queryTable(query);
            default -> null;
        };
    }

    private static Table dashboardTable(final DashboardTableContext context) {
        final Search search = NullSafe.get(context.getSearchRequest(), DashboardSearchRequest::getSearch);
        if (search == null || search.getDataSourceRef() == null) {
            return new Table(null, null, null, null, "The attached table has no data source, so the usual sources "
                                                     + "were used.");
        }
        return new Table(search.getDataSourceRef(), conditions(search.getExpression(), search.getParams(), null),
                from(search.getTimeRange()), to(search.getTimeRange()), null);
    }

    private Table queryTable(final QueryTableContext context) {
        final QuerySearchRequest request = context.getSearchRequest();
        final String text = NullSafe.get(request, QuerySearchRequest::getQuery);
        if (NullSafe.isBlankString(text) || stroomQlSourcesProvider == null) {
            return new Table(null, null, null, null, "The attached table has no query, so the usual sources were "
                                                     + "used.");
        }
        final List<StroomQlSources.Source> sources;
        try {
            sources = stroomQlSourcesProvider.get().of(text);
        } catch (final RuntimeException e) {
            return new Table(null, null, null, null, "The attached table's query couldn't be read (" + e.getMessage()
                                                     + "), so the usual sources were used.");
        }
        if (sources.isEmpty()) {
            return new Table(null, null, null, null, "The attached table's query has no data source, so the usual "
                                                     + "sources were used.");
        }
        if (sources.size() > 1) {
            return new Table(null, null, null, null, "The attached table's query joins " + sources.size()
                                                     + " data sources, so it can't be read as one data source's "
                                                     + "conditions: the usual sources were used.");
        }
        final QueryContext queryContext = request.getQueryContext();
        final StroomQlSources.Source source = sources.getFirst();
        return new Table(source.dataSource(), conditions(source.expression(), NullSafe.get(queryContext,
                QueryContext::getParams), NullSafe.get(queryContext, QueryContext::getAdditionalQueryExpression)),
                from(NullSafe.get(queryContext, QueryContext::getTimeRange)),
                to(NullSafe.get(queryContext, QueryContext::getTimeRange)), null);
    }

    // A query's conditions with its parameters' values put in, and any more it is run with; null for none.
    private static ExpressionOperator conditions(final ExpressionOperator expression,
                                                 final List<Param> params,
                                                 final ExpressionOperator additional) {
        final ExpressionOperator replaced = expression == null || NullSafe.isEmptyCollection(params)
                ? expression
                : ExpressionUtil.replaceExpressionParameters(expression, params);
        return SourceFilters.and(holding(replaced), holding(additional));
    }

    // An expression, or null where it holds no condition (matching everything).
    private static ExpressionOperator holding(final ExpressionOperator expression) {
        if (expression == null || !expression.enabled()) {
            return null;
        }
        final List<ExpressionItem> enabled = NullSafe.list(expression.getChildren()).stream()
                .filter(ExpressionItem::enabled)
                .toList();
        return enabled.isEmpty()
                ? null
                : expression;
    }

    private static String from(final TimeRange range) {
        return blankAsNull(NullSafe.get(range, TimeRange::getFrom));
    }

    private static String to(final TimeRange range) {
        return blankAsNull(NullSafe.get(range, TimeRange::getTo));
    }

    private static String blankAsNull(final String text) {
        return NullSafe.isBlankString(text)
                ? null
                : text.strip();
    }

    // The data sources of the given types (any, for null) the dashboard attached to the chat's latest question
    // searches, that the user can use.
    private List<DocRef> dashboardSources(final int chatId, final Set<String> types) {
        if (tabSnapshotsProvider == null) {
            return List.of();
        }
        try {
            final StoredTabSnapshot tab = tabSnapshotsProvider.get().forLatestQuestion(chatId).orElse(null);
            if (tab == null || tab.docRef() == null || !DashboardDoc.TYPE.equals(tab.docRef().getType())) {
                return List.of();
            }
            final Set<DocRef> found = new LinkedHashSet<>();
            for (final AiTabSearch search : NullSafe.list(tab.searches())) {
                for (final DocRef doc : new DocRef[]{ResultsRequests.dashboardDataSource(search.getResults()),
                        ResultsRequests.dashboardDataSource(search.getLive())}) {
                    if (doc != null && (types == null || types.contains(doc.getType()))
                        && dataSourceAccess.canUse(doc)) {
                        found.add(doc);
                    }
                }
            }
            return List.copyOf(found);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read the attached dashboard's sources: " + e.getMessage(), e);
            return List.of();
        }
    }

    private static String describe(final DocRef doc) {
        return NullSafe.nonBlankStringElse(doc.getName(), doc.getUuid()) + " (" + doc.getType() + ")";
    }


    // --------------------------------------------------------------------------------


    /// What is attached.
    public enum Kind {
        /// Nothing the tool can use.
        NONE,
        /// A table: its query.
        TABLE,
        /// A dashboard: its sources.
        DASHBOARD
    }


    // --------------------------------------------------------------------------------


    /// The default the chat's attachments give.
    ///
    /// @param kind     What gives it.
    /// @param sources  The data sources: the table's one, or the dashboard's; empty for none.
    /// @param filter   The table's conditions, the tool's filter on its data source; null for none.
    /// @param timeFrom The table's time range's start (as Stroom writes it, e.g. `now()-7d`), or null.
    /// @param timeTo   The table's time range's end, or null.
    /// @param problem  Why an attached table wasn't used, to say in the result; null where none was passed over.
    public record Attached(Kind kind,
                           List<DocRef> sources,
                           ExpressionOperator filter,
                           String timeFrom,
                           String timeTo,
                           String problem) {

        /// Nothing attached.
        public static final Attached NONE = new Attached(Kind.NONE, List.of(), null, null, null, null);

        /// Copies the list.
        public Attached {
            sources = List.copyOf(NullSafe.list(sources));
        }

        /// @return True if it gives sources.
        public boolean present() {
            return kind != Kind.NONE && !sources.isEmpty();
        }

        /// @return True if a table gives them.
        public boolean table() {
            return kind == Kind.TABLE && !sources.isEmpty();
        }

        /// @return The filter on each source, by uuid: the table's conditions on its data source; none otherwise.
        public SourceFilters filters() {
            if (!table() || filter == null) {
                return SourceFilters.NONE;
            }
            final Map<String, ExpressionOperator> byUuid = new LinkedHashMap<>();
            byUuid.put(sources.getFirst().getUuid(), filter);
            return SourceFilters.of(byUuid);
        }

        /// @return Where the default came from, briefly, naming the sources: e.g. `the attached table's query
        /// (Proxy logs)`; null if nothing is attached.
        public String how() {
            if (!present()) {
                return null;
            }
            return (table()
                    ? TABLE
                    : DASHBOARD) + " (" + String.join(", ", sources.stream()
                    .map(doc -> NullSafe.nonBlankStringElse(doc.getName(), doc.getUuid()))
                    .toList()) + ")";
        }

        /// @return What a result says of a table's query used: its conditions and time range, and that the table's
        /// own settings beyond its query weren't applied; null where no table's query was used.
        public String tableNote() {
            if (!table()) {
                return null;
            }
            final List<String> parts = new ArrayList<>();
            parts.add(filter == null
                    ? "no conditions"
                    : "its conditions (" + ExpressionDescriber.describe(filter) + ")");
            if (timeFrom != null || timeTo != null) {
                parts.add("its time range (" + NullSafe.nonBlankStringElse(timeFrom, "any time") + " to "
                          + NullSafe.nonBlankStringElse(timeTo, "now") + ") where the call gave no period");
            }
            return "The attached table's query was used: " + String.join(", ", parts) + "; not its column filters "
                   + "or conditional formatting.";
        }

        /// The call with the table's time range as its period, where it gives none.
        ///
        /// @param request The call.
        /// @param fromArg The tool's argument for the period's start.
        /// @param toArg   The tool's argument for the period's end.
        /// @return The call, its period the table's where it gives neither bound; as it is otherwise.
        public ToolCall withPeriod(final ToolCall request, final String fromArg, final String toArg) {
            if (!table() || (timeFrom == null && timeTo == null)) {
                return request;
            }
            final Map<String, Object> args = new LinkedHashMap<>();
            AbstractBuiltInTool.argsMap(request).forEach((key, value) -> args.put(String.valueOf(key), value));
            if (!NullSafe.isBlankString(text(args.get(fromArg))) || !NullSafe.isBlankString(text(args.get(toArg)))) {
                return request;
            }
            if (timeFrom != null) {
                args.put(fromArg, timeFrom);
            }
            if (timeTo != null) {
                args.put(toArg, timeTo);
            }
            return new ToolCall(request.id(), request.name(), JsonUtil.writeValueAsString(args, false));
        }

        private static String text(final Object value) {
            return value == null
                    ? null
                    : String.valueOf(value);
        }
    }


    // --------------------------------------------------------------------------------


    /// An attached table's query, read.
    ///
    /// @param source  Its data source, or null where it couldn't be read.
    /// @param filter  Its conditions, or null for none.
    /// @param from    Its time range's start, or null.
    /// @param to      Its time range's end, or null.
    /// @param problem Why it can't be used, or null.
    record Table(DocRef source, ExpressionOperator filter, String from, String to, String problem) {

    }
}
