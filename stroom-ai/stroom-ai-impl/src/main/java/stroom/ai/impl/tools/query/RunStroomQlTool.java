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

import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.time.DateFunctionZones;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.EventsFile;
import stroom.ai.impl.workspace.MarkdownTables;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.TableProfiler;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.dashboard.shared.DashboardSearchResponse;
import stroom.dashboard.shared.DownloadSearchResultFileType;
import stroom.dashboard.shared.ValidateExpressionResult;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.OffsetRange;
import stroom.query.api.QueryKey;
import stroom.query.api.SearchRequestSource;
import stroom.query.api.SearchRequestSource.SourceType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.QueryField;
import stroom.query.impl.QueryService;
import stroom.query.shared.DownloadQueryResultsRequest;
import stroom.query.shared.QueryContext;
import stroom.query.shared.QuerySearchRequest;
import stroom.resource.api.ResourceStore;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResourceGeneration;
import stroom.util.shared.ResourceKey;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * {@code run_stroomql} - runs a StroomQL query as the chat's user (so only data they can see), and writes the
 * results to the workspace as a table, giving the model a profile of it rather than the rows. It only reads, and
 * is limited in time and in the size of what it writes.
 */
public class RunStroomQlTool extends AbstractWorkspaceTool {

    public static final String NAME = "run_stroomql";
    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RunStroomQlTool.class);

    static final String QUERY_ARG = "query";
    private static final Duration POLL_INTERVAL = Duration.ofMillis(500);

    private final Provider<QueryService> queryServiceProvider;
    private final Provider<StroomQlSources> stroomQlSourcesProvider;
    private final Provider<ResourceStore> resourceStoreProvider;
    private final AgentSearches agentSearches;
    private LuceneTextFields luceneTextFields;
    private VectorFields vectorFields;
    private Provider<ElasticEsql> elasticEsqlProvider;
    private ObjectArrays objectArrays;
    private LuceneClauseLimit luceneClauseLimit;
    private StroomSearchSettings searchSettings;

    /// @param workspace The chats' workspaces, which the tool reads and writes.
    /// @param queryServiceProvider    Runs the query.
    /// @param stroomQlSourcesProvider Reads the data sources a query names.
    /// @param resourceStoreProvider   Holds the results downloaded.
    /// @param agentSearches           Stops the searches the tool starts.
    @Inject
    public RunStroomQlTool(final ChatWorkspace workspace,
                           final Provider<QueryService> queryServiceProvider,
                           final Provider<StroomQlSources> stroomQlSourcesProvider,
                           final Provider<ResourceStore> resourceStoreProvider,
                           final AgentSearches agentSearches) {
        super(workspace);
        this.queryServiceProvider = queryServiceProvider;
        this.stroomQlSourcesProvider = stroomQlSourcesProvider;
        this.agentSearches = agentSearches;
        this.resourceStoreProvider = resourceStoreProvider;
    }

    /// @param luceneTextFields A Lucene index's text fields' analyzers, for the misleading-search check (found
    ///                         reviewing the tools: without them, a CONTAINS on a keyword field ran, and found
    ///                         nothing).
    @Inject
    void setLuceneTextFields(final LuceneTextFields luceneTextFields) {
        this.luceneTextFields = luceneTextFields;
    }

    /// @param vectorFields An index's dense vector fields: a condition on one is checked as Stroom can search it
    ///                     (EQUALS with text, an embedding model set), and the result says it is a semantic search.
    @Inject
    void setVectorFields(final VectorFields vectorFields) {
        this.vectorFields = vectorFields;
    }

    /// @param objectArrays Says where the query's conditions name two leaves of one array of objects.
    @Inject
    void setObjectArrays(final ObjectArrays objectArrays) {
        this.objectArrays = objectArrays;
    }

    /// @param luceneClauseLimit Refuses a query whose `in dictionary` condition on a Lucene index has more words than
    ///                          a Lucene search may have clauses, which finds nothing.
    @Inject
    void setLuceneClauseLimit(final LuceneClauseLimit luceneClauseLimit) {
        this.luceneClauseLimit = luceneClauseLimit;
    }

    /// @param searchSettings Stroom's search settings, for the most rows Stroom gives of a sorted result.
    @Inject
    void setSearchSettings(final StroomSearchSettings searchSettings) {
        this.searchSettings = searchSettings;
    }

    /// @param elasticEsqlProvider Runs ES|QL on an Elastic Index, for the hint that an aggregation there is
    ///                            better done by esql_query (with how many documents Stroom read for it).
    @Inject
    void setElasticEsql(final Provider<ElasticEsql> elasticEsqlProvider) {
        this.elasticEsqlProvider = elasticEsqlProvider;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .note("Use on the query's data source is checked by Stroom's query service when the search runs, "
                      + "as for any search.")
                .build();
    }

    @Override
    public boolean usesRunSlot() {
        // It runs a search.
        return true;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.SEARCH;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description(ToolDescription.builder()
                        .general("Runs a StroomQL query as the user (e.g. 'from \"My View\" where EventTime > "
                                 + "day() - 1d group by Host select Host, count() as N') and writes the results to a "
                                 + "table")
                        .chatOnly(" in the workspace")
                        .general(". You get the table's path and a profile of it (row count, columns, common "
                                 + "values)")
                        .chatOnly("; query it further with the table tool")
                        .general(". Use eval (e.g. 'eval Rate = Bytes / Duration') to work values out in the query, "
                                 + "in Stroom's expression language")
                        .chatOnly(", as the table tool's expressions are")
                        .general(". It is right for row-level results, Lucene indexes, views and other data sources, "
                                 + "and Stroom's own expression functions; on an Elasticsearch index, totals, top N "
                                 + "and grouped questions are answered faster by Elasticsearch with ES|QL")
                        .chatOnly(" (esql_query), as a StroomQL query reads every matching document through "
                                  + "Stroom to group them")
                        .general(". It can join Stroom data sources (join lines, or where X in (from ...)); join "
                                 + "kinds, keys and limits, and sequences: the joins guide (stroom://guide/joins")
                        .chatOnly(", or get_instructions guide=joins")
                        .general("). Add a limit to the query for large results. If more than one data source could "
                                 + "hold what the user asked for, ask them which to use")
                        .chatOnly(" with ask_user")
                        .general(" first; never choose one for them.")
                        .chatOnly(" If the user may instead want a Query document to run themselves "
                                  + "(propose_query), ask them which.")
                        .general(" A query on a Lucene or Elastic index whose answer through Stroom would mislead "
                                 + "(e.g. is null on Elasticsearch, which matches every document) is refused, "
                                 + "saying what to query instead. Stroom's warnings, a join's too, follow 'Stroom "
                                 + "warned:' in the result.")
                        .chatOnly(" To find an event the user describes in an index, with each hit's StreamId and "
                                  + "EventId and the streams holding every match, use search_events with index.")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addStringProperty(QUERY_ARG, "The StroomQL query (a field whose name has a space is "
                                + "${Field Name}; double quotes give text).")
                        .addStringProperty(UserTimeZones.ARG, UserTimeZones.DESCRIPTION)
                        .addStringProperty(OUT_ARG, ToolDescription.builder()
                                .chatOnly("A .md file in /outputs/ for the results (default "
                                          + "/outputs/queries/query-<time>.md).")
                                .build())
                        .required(QUERY_ARG)
                        .build())
                .build();
    }

    @Override
    protected Duration timeLimit(final ToolCallContext context) {
        return limits(context).getQueryTimeLimit().getDuration();
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        final SessionWorkspace workspace = sessionWorkspace(context);
        final String given = rawArg(request, QUERY_ARG);
        if (given == null || given.isBlank()) {
            throw new WorkspaceException("Give a StroomQL query.");
        }
        final int maxQueryLength = limits(context).getMaxQueryLength();
        if (given.length() > maxQueryLength) {
            throw new WorkspaceException("The query may be at most " + maxQueryLength + " characters.");
        }
        // Never an unbounded search: the rows are capped, whatever the query asks for; higher for a query that
        // groups, whose rows are already totals.
        final RowCap cap = rowCap(StroomQlLimit.shape(given), limits(context), searchSettings == null
                ? OptionalInt.empty()
                : searchSettings.maxSortedItems());
        final int maxRows = cap.rows();
        final StroomQlLimit.Limited limited = StroomQlLimit.apply(given, maxRows);
        // The zone day(), a time without an offset and the results' times are in.
        final ToolTimeZone zone = timeZone(request, context);
        final long referenceTime = System.currentTimeMillis();
        // formatDate and parseDate calls without a zone get the call's too, as Stroom's work in UTC.
        final String query = DateFunctionZones.withZone(StroomQlDatePoints.inZone(limited.query(), zone,
                referenceTime), zone);
        // The times its conditions' date points stood for, said in the result: the Stroom UI works them out in UTC.
        final List<String> datePoints = StroomQlDatePoints.used(limited.query(), zone, referenceTime);
        final boolean changed = limited.change() != StroomQlLimit.Change.NONE || !query.equals(limited.query());
        final WorkspacePath givenOut = outArg(request);
        final WorkspacePath out = givenOut != null
                ? givenOut
                : workspace.newFile("/outputs/queries/query", ".md");
        final QueryService queryService = queryServiceProvider.get();
        final DocRef dataSource = queryService.getReferencedDataSource(query).orElse(null);
        final String sourceDocUuid = NullSafe.get(dataSource, DocRef::getUuid);
        final List<StroomQlSources.Source> sources = sources(query);
        final Optional<String> tooManyWords = luceneClauseLimit == null
                ? Optional.empty()
                : luceneClauseLimit.refusal(sources);
        if (tooManyWords.isPresent()) {
            throw new WorkspaceException(tooManyWords.get());
        }
        final Map<DocRef, Map<String, VectorFields.VectorField>> vectors = new LinkedHashMap<>();
        final Optional<String> misleading = misleading(queryService, sources, source ->
                luceneTextFields == null
                        ? Map.of()
                        : luceneTextFields.of(source), source -> vectors.computeIfAbsent(source, ref ->
                vectorFields == null
                        ? Map.of()
                        : vectorFields.of(ref)));
        if (misleading.isPresent()) {
            throw new WorkspaceException(misleading.get());
        }
        // A semantic search's hits by their rerank score, highest first, where the field has a rerank model.
        final RerankOrder.Ordered ordered = RerankOrder.apply(query, searchedVectors(sources, vectors));
        final String semantic = semanticNote(sources, vectors, ordered);

        final QuerySearchRequest searchRequest = QuerySearchRequest.builder()
                .searchRequestSource(SearchRequestSource.builder().sourceType(SourceType.API).build())
                .query(ordered.query())
                .queryContext(QueryContext.builder().dateTimeSettings(zone.dateTimeSettings(referenceTime)).build())
                .incremental(false)
                .timeout(timeLimit(context).toMillis())
                .storeHistory(false)
                .requestedRange(new OffsetRange(0L, 100L))
                .build();
        QueryKey queryKey = null;
        try {
            DashboardSearchResponse response = queryService.search(searchRequest);
            queryKey = NullSafe.get(response, DashboardSearchResponse::getQueryKey);
            // Whether the search started, so a failure says if it failed part way rather than before it began.
            boolean started = false;
            while (response != null && SearchProblems.errors(response).isEmpty() && !response.isComplete()) {
                started = true;
                pause();
                response = queryService.search(searchRequest.copy().queryKey(response.getQueryKey()).build());
            }
            return ToolResult.text(results(workspace, searchRequest, response, started, out, sourceDocUuid, given,
                    new Written(limited, changed || ordered.changed(), zone, datePoints,
                            QuotedSelectFields.note(queryService, dataSource, given)), cap)
                                   + semantic + esqlHint(queryService, dataSource, given, context)
                                   + arraysNote(objectArrays, sources, context.stopped()));
        } finally {
            // The search is the agent's own, and is never left running, e.g. when the time limit is reached.
            agentSearches.destroy(queryKey);
        }
    }

    /// What the result says where the query's conditions name two or more leaves of one array of objects in an
    /// Elastic Index: that they may match different objects, or are matched within one ([ObjectArrays]).
    ///
    /// @param objectArrays Finds the arrays of objects, or null for none.
    /// @param sources      The data sources the query searches, with their conditions.
    /// @param stopped      True once the caller wants it stopped.
    /// @return The note, or empty for none.
    static String arraysNote(final ObjectArrays objectArrays,
                             final List<StroomQlSources.Source> sources,
                             final BooleanSupplier stopped) {
        if (objectArrays == null) {
            return "";
        }
        final List<String> lines = new ArrayList<>();
        for (final StroomQlSources.Source source : NullSafe.list(sources)) {
            try {
                lines.addAll(objectArrays.searchWarnings(source.dataSource(), MisleadingSearches.searches(
                        source.expression()).stream().map(MisleadingSearches.Search::field).toList(),
                        stopped));
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Unable to check the query's arrays: {}", e.getMessage()), e);
            }
        }
        return lines.isEmpty()
                ? ""
                : "\n\nArrays of objects: " + String.join(" ", lines);
    }

    // Every data source the query searches (the first, then each joined one), with what is pushed down to it; none
    // if it can't be read, as Stroom then refuses it with its own error when it runs.
    private List<StroomQlSources.Source> sources(final String query) {
        try {
            return stroomQlSourcesProvider.get().of(query);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the query's data sources: {}", e.getMessage()), e);
            return List.of();
        }
    }

    /// The refusal for a query whose search of a Lucene or Elastic index would give a misleading answer through
    /// Stroom (e.g. IS_NULL on Elasticsearch matches every document, and a wildcard on an ip field finds nothing):
    /// it says what to query instead. Each data source the query searches is checked, with the conditions pushed
    /// down to it: the first source's, and each joined source's (a join line's, or a `where` subquery's).
    ///
    /// @param queryService Lists each index's fields.
    /// @param sources      The data sources the query searches ([StroomQlSources]).
    /// @param luceneText   A Lucene index's text fields and their analyzers ([LuceneTextFields]), or none, by data
    ///                     source.
    /// @return The refusal for the first source whose search would mislead, or empty if each can be trusted, isn't
    /// on an index, or can't be checked.
    static Optional<String> misleading(final QueryService queryService,
                                       final List<StroomQlSources.Source> sources,
                                       final Function<DocRef, Map<String, String>> luceneText) {
        return misleading(queryService, sources, luceneText, dataSource -> Map.of());
    }

    /// As [#misleading(QueryService, List, Function)], with each data source's dense vector fields checked too
    /// ([VectorFields#problems]).
    ///
    /// @param queryService Lists each index's fields.
    /// @param sources      The data sources the query searches ([StroomQlSources]).
    /// @param luceneText   A Lucene index's text fields and their analyzers ([LuceneTextFields]), or none, by data
    ///                     source.
    /// @param vectors      An index's dense vector fields ([VectorFields]), or none, by data source.
    /// @return The refusal for the first source whose search would mislead, or empty.
    static Optional<String> misleading(final QueryService queryService,
                                       final List<StroomQlSources.Source> sources,
                                       final Function<DocRef, Map<String, String>> luceneText,
                                       final Function<DocRef, Map<String, VectorFields.VectorField>> vectors) {
        for (final StroomQlSources.Source source : NullSafe.list(sources)) {
            final Optional<String> refusal = misleading(queryService, source.expression(), source.dataSource(),
                    luceneText.apply(source.dataSource()), vectors);
            if (refusal.isPresent()) {
                return refusal.map(text -> text + (source.joined()
                        ? ". They are in the search of the joined data source "
                          + DataSourceAccess.describe(source.dataSource())
                        : "") + ". In StroomQL, EQUALS is = and NOT_EQUALS is !=.");
            }
        }
        return Optional.empty();
    }

    /// The refusal for one data source's search, as [#misleading(QueryService, List, Function)] gives it, without
    /// its closing hint.
    ///
    /// @param queryService Lists the index's fields.
    /// @param expression   The conditions pushed down to the data source's search, or null for none.
    /// @param dataSource   The data source, or null.
    /// @param luceneText   A Lucene index's text fields and their analyzers ([LuceneTextFields]), or none.
    /// @return The refusal, or empty if the search can be trusted, isn't on an index, or can't be checked.
    static Optional<String> misleading(final QueryService queryService,
                                       final ExpressionOperator expression,
                                       final DocRef dataSource,
                                       final Map<String, String> luceneText) {
        return misleading(queryService, expression, dataSource, luceneText, ref -> Map.of());
    }

    // As above, with the data source's dense vector fields checked too, read only where it lists one.
    private static Optional<String> misleading(final QueryService queryService,
                                               final ExpressionOperator expression,
                                               final DocRef dataSource,
                                               final Map<String, String> luceneText,
                                               final Function<DocRef, Map<String, VectorFields.VectorField>>
                                                       vectors) {
        final Optional<String> backend = MisleadingSearches.backendOf(dataSource);
        if (backend.isEmpty()) {
            return Optional.empty();
        }
        final List<MisleadingSearches.Search> searches;
        final List<QueryField> fields;
        try {
            searches = MisleadingSearches.searches(expression);
            if (searches.isEmpty()) {
                return Optional.empty();
            }
            fields = NullSafe.list(NullSafe.get(queryService.findFields(new FindFieldCriteria(
                    new PageRequest(0, IndexEvents.MAX_FIELDS), FindFieldCriteria.DEFAULT_SORT_LIST, dataSource,
                    null, null)), ResultPage::getValues));
        } catch (final RuntimeException e) {
            // A check on the query, not a reason for it not to run: its own errors are Stroom's to give.
            LOGGER.debug(() -> LogUtil.message("Unable to check the query's searches: {}", e.getMessage()), e);
            return Optional.empty();
        }
        final Set<String> vectorNames = VectorFields.names(fields);
        final List<String> vectorProblems = searches.stream().anyMatch(search -> vectorNames.contains(search.field()))
                ? VectorFields.problems(searches, vectors.apply(dataSource))
                : List.of();
        if (!vectorProblems.isEmpty()) {
            return Optional.of(VectorFields.REFUSAL + String.join("; ", vectorProblems));
        }
        return MisleadingSearches.refusal(backend.get(), searches.stream()
                        .filter(search -> !vectorNames.contains(search.field()))
                        .toList(), MisleadingSearches.ipFields(fields), List.of(),
                luceneText, MisleadingSearches.unindexed(dataSource, fields,
                        searches.stream().map(MisleadingSearches.Search::field).toList()));
    }

    /// The dense vector fields the query's own search (its first data source's, not a joined one's) has a condition
    /// on, in the order of its conditions.
    ///
    /// @param sources The data sources the query searches ([StroomQlSources]).
    /// @param vectors Each data source's dense vector fields ([VectorFields]), where read.
    /// @return The fields, each once.
    static List<VectorFields.VectorField> searchedVectors(
            final List<StroomQlSources.Source> sources,
            final Map<DocRef, Map<String, VectorFields.VectorField>> vectors) {
        final StroomQlSources.Source first = NullSafe.list(sources).stream()
                .filter(source -> !source.joined())
                .findFirst()
                .orElse(null);
        if (first == null) {
            return List.of();
        }
        final Map<String, VectorFields.VectorField> fields = vectors.getOrDefault(first.dataSource(), Map.of());
        if (fields.isEmpty()) {
            return List.of();
        }
        try {
            return MisleadingSearches.searches(first.expression()).stream()
                    .map(search -> fields.get(search.field()))
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
        } catch (final RuntimeException e) {
            return List.of();
        }
    }

    // For a query with a condition on a dense vector field: what it found (the documents nearest the text by the
    // field's model, in no order of similarity unless sorted by a rerank score), so the rows aren't read as all that
    // match.
    private static String semanticNote(final List<StroomQlSources.Source> sources,
                                       final Map<DocRef, Map<String, VectorFields.VectorField>> vectors,
                                       final RerankOrder.Ordered ordered) {
        final List<String> notes = new ArrayList<>();
        for (final StroomQlSources.Source source : NullSafe.list(sources)) {
            final Map<String, VectorFields.VectorField> fields = vectors.getOrDefault(source.dataSource(), Map.of());
            if (fields.isEmpty()) {
                continue;
            }
            final List<MisleadingSearches.Search> searches;
            try {
                searches = MisleadingSearches.searches(source.expression());
            } catch (final RuntimeException e) {
                continue;
            }
            searches.stream()
                    .map(search -> fields.get(search.field()))
                    .filter(Objects::nonNull)
                    .distinct()
                    .forEach(vector -> {
                        final boolean rerankOrdered = !source.joined() && ordered.changed()
                                                      && vector.equals(ordered.by());
                        notes.add(vector.name() + " is a " + vector.describe(rerankOrdered));
                    });
        }
        return notes.isEmpty()
                ? ""
                : "\n\nSemantic search: " + String.join("; ", notes) + "." + ordered.note();
    }

    // For an aggregation on an Elastic Index that translates exactly to ES|QL: the esql_query pipeline that gives the
    // same rows with the grouping done in Elasticsearch, and how many documents Stroom read to group them here.
    // Nothing for anything else, or if ES|QL can't run on the index's cluster.
    private String esqlHint(final QueryService queryService,
                            final DocRef dataSource,
                            final String query,
                            final ToolCallContext context) {
        if (elasticEsqlProvider == null || dataSource == null || !ElasticIndexDoc.TYPE.equals(dataSource.getType())) {
            return "";
        }
        final Map<String, FieldType> types = new HashMap<>();
        try {
            NullSafe.list(NullSafe.get(queryService.findFields(new FindFieldCriteria(new PageRequest(0,
                            IndexEvents.MAX_FIELDS), FindFieldCriteria.DEFAULT_SORT_LIST, dataSource, null, null)),
                    ResultPage::getValues)).forEach(field -> types.put(field.getFldName(), field.getFldType()));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to list the index's fields: {}", e.getMessage()), e);
            return "";
        }
        final Optional<StroomQlToEsql.Translation> translation = StroomQlToEsql.translate(query, types);
        if (translation.isEmpty()) {
            return "";
        }
        String read = "";
        try {
            final String where = translation.get().where();
            final ElasticEsql.Result counted = elasticEsqlProvider.get().query(ElasticEsql.Request.builder()
                    .index(dataSource)
                    .pipeline((where.isEmpty()
                            ? ""
                            : where + " ") + "| STATS documents = COUNT(*)")
                    .limit(1)
                    .timeLimit(timeLimit(context))
                    .build());
            if (!counted.rows().isEmpty() && counted.rows().getFirst().getFirst() instanceof final Number number) {
                read = " Stroom read " + number.longValue() + " documents from Elasticsearch to group them here.";
            }
        } catch (final ElasticEsql.Refusal e) {
            if (e.reason() == ElasticEsql.Reason.CLUSTER_TOO_OLD) {
                return "";
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to count the documents read: {}", e.getMessage()), e);
        }
        return "\n\nThis is an aggregation on an Elasticsearch index." + read + " esql_query gives the same rows with "
               + "the grouping done in Elasticsearch: index '" + dataSource.getUuid() + "', pipeline '"
               + translation.get().pipeline() + "'.";
    }

    // The parser's error for the query as the agent wrote it, when what this tool changed (the limit, or a date
    // point put in the call's time zone) is in the one that failed: a query with group by after select fails at the
    // limit added before select, a token the agent never wrote (seen with Haiku in eval case 71). Empty if the query
    // ran as written, or the query as written parses.
    private static Optional<String> errorAsWritten(final QueryService queryService,
                                                   final String given,
                                                   final boolean changed) {
        if (!changed) {
            return Optional.empty();
        }
        final ValidateExpressionResult result = queryService.validateQuery(given);
        return result == null || result.isOk()
                ? Optional.empty()
                : Optional.ofNullable(NullSafe.nonBlankStringElse(result.getString(), null));
    }

    // Writes the results of a search that has finished to the workspace, and says what they hold.
    private String results(final SessionWorkspace workspace,
                           final QuerySearchRequest searchRequest,
                           final DashboardSearchResponse response,
                           final boolean started,
                           final WorkspacePath out,
                           final String sourceDocUuid,
                           final String given,
                           final Written written,
                           final RowCap cap) {
        final int maxRows = cap.rows();
        final StroomQlLimit.Limited limited = written.limited();
        final QueryService queryService = queryServiceProvider.get();
        if (response == null) {
            throw new WorkspaceException(started
                    ? "The query started, but Stroom's query service then gave no response."
                    : "The query did not run: Stroom's query service gave no response.");
        }
        final List<String> errors = SearchProblems.errors(response);
        if (!errors.isEmpty()) {
            throw new WorkspaceException(started
                    ? "The query started, but failed while it ran: " + String.join("; ", errors)
                    : "The query failed: " + StroomQlErrorHints.appendTo(errorAsWritten(queryService, given,
                            written.changed()).orElse(String.join("; ", errors)), given));
        }
        // Warnings don't stop the results being used, but say what to make of them (e.g. a join's row matching
        // very many rows).
        final List<String> warnings = SearchProblems.warnings(response);

        // The download takes the rows the request asks for, so it asks for all those the limit allows, not the few
        // the search was polled for.
        final ResourceGeneration generation = queryService.downloadSearchResults(new DownloadQueryResultsRequest(
                searchRequest.copy()
                        .queryKey(response.getQueryKey())
                        .requestedRange(new OffsetRange(0L, (long) maxRows))
                        .build(),
                // With each row's stream and event ids, so the events behind the rows can be fetched.
                DownloadSearchResultFileType.MARKDOWN, false, 100, true));
        final ResourceKey resourceKey = generation.getResourceKey();
        if (resourceKey == null) {
            throw new WorkspaceException("The query's results could not be written: " + generation.getMessageList());
        }
        final ResourceStore resourceStore = resourceStoreProvider.get();
        // The times shown in the zone, so the result says their offsets, not today's.
        final LongSummaryStatistics shownTimes = new LongSummaryStatistics();
        try {
            // A data source without streams gives empty ids, which only mislead.
            MarkdownTables.dropEmptyColumns(resourceStore.getTempFile(resourceKey), EventsFile.SOURCE_ID_COLUMNS);
            // Stroom gives a date field's values in UTC whatever the query's zone: they are shown in it.
            final ToolTimeZone zone = written.zone();
            if (!zone.isUtc()) {
                MarkdownTables.mapCells(resourceStore.getTempFile(resourceKey), cell -> {
                    final Long ms = ToolTimeZone.stroomUtcTimeMs(cell);
                    if (ms != null) {
                        shownTimes.accept(ms);
                    }
                    return zone.inZone(cell);
                });
            }
            // Held to the query results' file cap, so a query that groups can write all its rows.
            workspace.writeQueryResult(out, resourceStore.getTempFile(resourceKey), sourceDocUuid);
        } finally {
            resourceStore.deleteTempFile(resourceKey);
        }
        try (final Reader reader = Files.newBufferedReader(workspace.localFile(out),
                StandardCharsets.UTF_8)) {
            final String profile = TableProfiler.profile(reader, out.path());
            final long rows = MarkdownTables.countRows(workspace.localFile(out));
            final String stated = shownTimes.getCount() > 0
                    ? written.zone().stated(shownTimes.getMin(), shownTimes.getMax())
                    : written.zone().stated();
            return "Ran the query. The results are in " + out + ". " + stated
                   + datePointsNote(written.datePoints())
                   + limitNote(limited, cap, rows)
                   + (warnings.isEmpty()
                    ? ""
                    : " Stroom warned: " + String.join("; ", warnings))
                   + written.quotedFields()
                   + "\n\n" + profile;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// @param datePoints The times the query's conditions' date points stood for ([StroomQlDatePoints#used]).
    /// @return What the result says of them, e.g. " In its conditions day() = 2026-11-21T00:00:00+11:00.", or
    /// nothing if there were none.
    static String datePointsNote(final List<String> datePoints) {
        return datePoints.isEmpty()
                ? ""
                : " In its conditions " + String.join(", ", datePoints) + ".";
    }

    /// The most rows a query may return: [AiWorkspaceConfig#getMaxQueryRows()]; for one that groups,
    /// [AiWorkspaceConfig#getMaxGroupedQueryRows()], and if it also sorts, no more than Stroom gives of a sorted
    /// result (`stroom.search.resultStore.maxSortedItems`, which Stroom trims each sorted level of its results to).
    ///
    /// @param shape          Whether the query groups and sorts.
    /// @param limits         The workspace's limits.
    /// @param maxSortedItems Stroom's `stroom.search.resultStore.maxSortedItems`, or empty if not known.
    /// @return The cap, with what to call it.
    static RowCap rowCap(final StroomQlLimit.Shape shape,
                         final AiWorkspaceConfig limits,
                         final OptionalInt maxSortedItems) {
        if (!shape.groups()) {
            return new RowCap(limits.getMaxQueryRows(), "the most rows a query may return here", false);
        }
        final int grouped = limits.getMaxGroupedQueryRows();
        if (shape.sorts() && maxSortedItems.isPresent() && maxSortedItems.getAsInt() < grouped) {
            return new RowCap(maxSortedItems.getAsInt(), "the most rows Stroom gives of a sorted result (its "
                                                         + StroomSearchSettings.MAX_SORTED_ITEMS + ")", true);
        }
        return new RowCap(grouped, "the most rows a query that groups may return here", true);
    }

    /// @return What the model is told about the row limit: nothing if the query's own limit was used and the rows
    /// didn't reach the most allowed.
    public static String limitNote(final StroomQlLimit.Limited limited, final int maxRows, final long rows) {
        return limitNote(limited, new RowCap(maxRows, "the most rows a query may return here", false), rows);
    }

    /// @param limited What was done to the query's limit.
    /// @param cap     The most rows it may return ([#rowCap]).
    /// @param rows    The rows it returned.
    /// @return What the model is told about the row limit: nothing if the query's own limit was used and the rows
    /// didn't reach the most allowed.
    static String limitNote(final StroomQlLimit.Limited limited, final RowCap cap, final long rows) {
        final int maxRows = cap.rows();
        final StringBuilder sb = new StringBuilder();
        if (limited.change() == StroomQlLimit.Change.ADDED) {
            sb.append(" The query had no limit, so 'limit ").append(maxRows).append("' (").append(cap.said())
                    .append(") was added.");
        } else if (limited.change() == StroomQlLimit.Change.LOWERED) {
            sb.append(" The query's limit was over ").append(maxRows).append(", ").append(cap.said())
                    .append(", so it was lowered to that.");
        }
        if (rows >= maxRows) {
            sb.append(" It returned ").append(maxRows).append(" rows, the most allowed, so there may be more: don't "
                                                              + "take the row count for a total.");
            if (!cap.grouped()) {
                sb.append(" To count rows, use count() with group by (without group by, each row is its own "
                          + "group).");
            }
        }
        return sb.toString();
    }

    private static void pause() {
        ToolDeadline.check();
        try {
            Thread.sleep(POLL_INTERVAL.toMillis());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolTimeoutException();
        }
    }

    @Override
    public boolean readsUntrustedContent() {
        // Stroom data can hold text written by anyone.
        return true;
    }


    // --------------------------------------------------------------------------------


    /// The most rows a query may return ([#rowCap]).
    ///
    /// @param rows    The most rows.
    /// @param said    What the cap is, for the model, e.g. "the most rows a query may return here".
    /// @param grouped True if it is the cap of a query that groups.
    record RowCap(int rows, String said, boolean grouped) {

    }

    // The query as run: its limit, whether it differs from the agent's, the time zone it ran in, the times its
    // conditions' date points stood for, and what to say of fields its select names in double quotes.
    private record Written(StroomQlLimit.Limited limited, boolean changed, ToolTimeZone zone,
                           List<String> datePoints, String quotedFields) {

    }
}
