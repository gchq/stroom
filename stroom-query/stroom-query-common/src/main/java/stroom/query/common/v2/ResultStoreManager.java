/*
 * Copyright 2020 Crown Copyright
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

package stroom.query.common.v2;

import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.DestroyReason;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.FindResultStoreCriteria;
import stroom.query.api.FlatResult;
import stroom.query.api.LifespanInfo;
import stroom.query.api.OffsetRange;
import stroom.query.api.Param;
import stroom.query.api.ParamUtil;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.Result;
import stroom.query.api.ResultRequest;
import stroom.query.api.ResultStoreInfo;
import stroom.query.api.SearchRequest;
import stroom.query.api.SearchResponse;
import stroom.query.api.TableResult;
import stroom.query.api.TableSettings;
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.ConditionText;
import stroom.query.language.functions.ParamKeys;
import stroom.security.api.SecurityContext;
import stroom.security.user.api.UserRefLookup;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContextFactory;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.Clearable;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Severity;
import stroom.util.shared.UserRef;
import stroom.util.time.StroomDuration;

import com.google.common.base.Preconditions;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Singleton
public final class ResultStoreManager implements Clearable, HasResultStoreInfo {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ResultStoreManager.class);
    // How long a non-incremental search with joins and no timeout waits, as SearchResponseCreator waits.
    private static final Duration NON_INCREMENTAL_JOIN_TIMEOUT = Duration.ofMinutes(5);
    private static final long HAND_OVER_WAIT_MS = 200;

    private final TaskContextFactory taskContextFactory;
    private final SecurityContext securityContext;
    private final ExecutorProvider executorProvider;
    private final Map<QueryKey, ResultStore> resultStoreMap;
    private final SearchProviderRegistry searchProviderRegistry;
    private final DataSourceFieldTypes dataSourceFieldTypes;
    private final UserRefLookup userRefLookup;
    private final Provider<JoinSearchRunner> joinSearchRunnerProvider;
    // The searches with joins, by key, until destroyed: each one's placeholder store and the store that
    // takes its place.
    private final Map<QueryKey, JoinSearchHandOver> joinSearches = new ConcurrentHashMap<>();

    @Inject
    ResultStoreManager(final TaskContextFactory taskContextFactory,
                       final SecurityContext securityContext,
                       final ExecutorProvider executorProvider,
                       final SearchProviderRegistry searchProviderRegistry,
                       final UserRefLookup userRefLookup,
                       final Provider<JoinSearchRunner> joinSearchRunnerProvider,
                       final DataSourceFieldTypes dataSourceFieldTypes) {
        this.taskContextFactory = taskContextFactory;
        this.securityContext = securityContext;
        this.executorProvider = executorProvider;
        this.userRefLookup = userRefLookup;
        this.resultStoreMap = new ConcurrentHashMap<>();
        this.searchProviderRegistry = searchProviderRegistry;
        this.joinSearchRunnerProvider = joinSearchRunnerProvider;
        this.dataSourceFieldTypes = dataSourceFieldTypes;
    }

    public void update(final QueryKey queryKey,
                       final LifespanInfo searchProcessLifespan,
                       final LifespanInfo storeLifespan) {
        final Optional<ResultStore> optionalResultStore = getIfPresent(queryKey);
        if (optionalResultStore.isPresent()) {
            final ResultStore resultStore = optionalResultStore.get();
            checkPermissions(resultStore);

            final ResultStoreSettings newSettings = new ResultStoreSettings(
                    parseLifespanInfo(searchProcessLifespan),
                    parseLifespanInfo(storeLifespan));

            resultStore.setResultStoreSettings(newSettings);
        }
    }

    private Lifespan parseLifespanInfo(final LifespanInfo lifespanInfo) {
        return new Lifespan(StroomDuration.parse(lifespanInfo.getTimeToIdle()),
                StroomDuration.parse(lifespanInfo.getTimeToLive()),
                lifespanInfo.isDestroyOnTabClose(),
                lifespanInfo.isDestroyOnWindowClose());
    }

    private boolean hasPermission(final ResultStore resultStore) {
        return securityContext.isAdmin() || Objects.equals(securityContext.getUserRef(), resultStore.getUserRef());
    }

    private void checkPermissions(final ResultStore resultStore) {
        if (!hasPermission(resultStore)) {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to modify this store");
        }
    }

    private void destroyAndRemove(final QueryKey queryKey, final ResultStore resultStore) {
        joinSearches.remove(queryKey);
        try {
            securityContext.asProcessingUser(resultStore::destroy);
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
        } finally {
            resultStoreMap.remove(queryKey);
        }
    }

    public Optional<ResultStore> getIfPresent(final QueryKey key) {
        return Optional.ofNullable(resultStoreMap.get(key));
    }

    public SearchResponse search(final SearchRequest searchRequest) {
        // A condition's fields come from whoever sent it, and what reads the expression trusts them.
        if (searchRequest.getQuery() != null) {
            ConditionFields.check(searchRequest.getQuery().getExpression());
        }
        RequestAndStore requestAndStore = getResultStore(searchRequest);
        if (!requestAndStore.searchRequest().incremental()) {
            requestAndStore = awaitSearchStoreForResponse(requestAndStore);
        }
        // A placeholder that has already been replaced needn't make a response only to lose it.
        final Optional<ResultStore> earlyReplacement = getReplacement(requestAndStore);
        if (earlyReplacement.isPresent()) {
            requestAndStore = new RequestAndStore(requestAndStore.searchRequest(), earlyReplacement.get());
        }
        final SearchResponse response = searchWithDefaultResultCreators(requestAndStore);
        // A search with joins' placeholder is cleared, which completes it with no rows, once another
        // store takes its place, which can happen while the response is made. A response from a
        // replaced placeholder would wrongly say the search is complete, so it comes from the store
        // that took the placeholder's place instead.
        final Optional<ResultStore> replacement = getReplacement(requestAndStore);
        if (replacement.isPresent()) {
            return searchWithDefaultResultCreators(
                    new RequestAndStore(requestAndStore.searchRequest(), replacement.get()));
        }
        return response;
    }

    private SearchResponse searchWithDefaultResultCreators(final RequestAndStore requestAndStore) {
        final Map<String, ResultCreator> defaultResultCreators =
                requestAndStore.resultStore.makeDefaultResultCreators(requestAndStore.searchRequest);
        return search(requestAndStore, defaultResultCreators);
    }

    // The store that took the place of the store a search started with, if that was a search with
    // joins' placeholder and another store has taken its place.
    private Optional<ResultStore> getReplacement(final RequestAndStore requestAndStore) {
        final JoinSearchHandOver handOver = joinSearches.get(requestAndStore.searchRequest().getKey());
        if (handOver == null
            || handOver.placeholder() != requestAndStore.resultStore()
            || !handOver.searchStore().isDone()
            || handOver.searchStore().isCompletedExceptionally()) {
            return Optional.empty();
        }
        return Optional.of(handOver.searchStore().join());
    }

    public SearchResponse search(final RequestAndStore requestAndStore,
                                 final Map<String, ResultCreator> resultCreatorMap) {
        // Perform search.
        final Supplier<SearchResponse> supplier =
                taskContextFactory.contextResult("Getting search results", taskContext -> {
                    taskContext.info(() -> "Creating search result");
                    return securityContext.useAsReadResult(() ->
                            doSearch(requestAndStore.resultStore, requestAndStore.searchRequest, resultCreatorMap));
                });
        final Executor executor = executorProvider.get();
        final CompletableFuture<SearchResponse> completableFuture = CompletableFuture.supplyAsync(supplier, executor);
        try {
            return completableFuture.get();
        } catch (final InterruptedException | ExecutionException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    public RequestAndStore getResultStore(final SearchRequest searchRequest) {
        if (LOGGER.isDebugEnabled()) {
            final String json = JsonUtil.writeValueAsString(searchRequest);
            LOGGER.debug("/search called with searchRequest:\n{}", json);
        }

        SearchRequest modifiedRequest = searchRequest;

        final UserRef userRef = securityContext.getUserRef();
        Objects.requireNonNull(userRef, "No user is logged in");

        final ResultStore resultStore;
        if (modifiedRequest.getKey() != null) {
            final QueryKey queryKey = modifiedRequest.getKey();
            final Optional<ResultStore> optionalResultStore =
                    getIfPresent(queryKey);

            final String message = "No active search found for key = " + queryKey;
            resultStore = optionalResultStore.orElseThrow(() ->
                    new RuntimeException(message));

            // Check user identity.
            if (!Objects.equals(resultStore.getUserRef(), userRef)) {
                throw new RuntimeException(
                        "You do not have permission to get the search results associated with this key");
            }

        } else {
            // If the query doesn't have a key then this is new.
            LOGGER.debug(() -> "New query");

            // Get the data source.
            Objects.requireNonNull(modifiedRequest.getQuery(),
                    "Query is null");
            final DocRef dataSourceRef = modifiedRequest.getQuery().getDataSource();
            if (dataSourceRef == null || dataSourceRef.getUuid() == null) {
                throw new RuntimeException("No search data source has been specified");
            }
            if (modifiedRequest.getQuery().needsJoinSupport()) {
                return startJoinSearch(modifiedRequest);
            }

            // Get a store factory to perform this new search.
            final Optional<SearchProvider> optionalSearchProvider =
                    searchProviderRegistry.getSearchProvider(modifiedRequest.getQuery().getDataSource());
            final SearchProvider searchProvider = optionalSearchProvider
                    .orElseThrow(() ->
                            new RuntimeException("No search provider found for " +
                                                 searchRequest.getQuery().getDataSource().getType()));


            // Create a new search UUID.
            modifiedRequest = addQueryKey(modifiedRequest);

            // Add a param for `currentUser()`
            modifiedRequest = addCurrentUserParam(modifiedRequest);

            // Add partition time constraints to the query.
            modifiedRequest = addTimeRangeExpression(searchProvider.getTimeField(dataSourceRef), modifiedRequest);

            // Ensure we have a reference time so relative time expression work
            modifiedRequest = addReferenceTime(modifiedRequest);

            // Write the parameters into the typed terms, read as the types of their fields.
            modifiedRequest = replaceParameters(modifiedRequest);

            final SearchRequest finalModifiedRequest = modifiedRequest;
            final QueryKey queryKey = finalModifiedRequest.getKey();
            LOGGER.trace(() -> "get() " + queryKey);
            try {
                LOGGER.trace(() -> "create() " + queryKey);
                LOGGER.debug(() -> "Creating new store for key: " + queryKey);
                resultStore = searchProvider.createResultStore(finalModifiedRequest);
                resultStoreMap.put(queryKey, resultStore);
            } catch (final RuntimeException e) {
                LOGGER.debug(e.getMessage(), e);
                throw e;
            }
        }

        return new RequestAndStore(modifiedRequest, resultStore);
    }

    // Starts a search whose query has joins, an alias or a bracketed query in from. Polls see a
    // placeholder store until the joined sources are searched and the first source's search takes its
    // place.
    private RequestAndStore startJoinSearch(final SearchRequest searchRequest) {
        final SearchRequest modifiedRequest = addReferenceTime(addCurrentUserParam(addQueryKey(searchRequest)));
        final QueryKey queryKey = modifiedRequest.getKey();
        final JoinSearchRunner joinSearchRunner = joinSearchRunnerProvider.get();
        final ResultStore placeholder = joinSearchRunner.createPlaceholder(modifiedRequest);
        final JoinSearchHandOver handOver = new JoinSearchHandOver(placeholder, new CompletableFuture<>());
        joinSearches.put(queryKey, handOver);
        resultStoreMap.put(queryKey, placeholder);
        LOGGER.debug(() -> "Starting join search for key: " + queryKey);
        joinSearchRunner.start(
                modifiedRequest,
                placeholder,
                this::startSearchForJoin,
                searchStore -> {
                    if (resultStoreMap.replace(queryKey, placeholder, searchStore)) {
                        handOver.searchStore().complete(searchStore);
                    } else {
                        // The search was destroyed while its joined sources were searched. Ending a
                        // search needs the Manage Tasks permission, as for any store destroyed here.
                        securityContext.asProcessingUser(searchStore::destroy);
                    }
                });
        return new RequestAndStore(modifiedRequest, placeholder);
    }

    /// Gets the result store that holds a search's results, for a caller that reads them itself rather
    /// than polling with the search's key. For most searches that is the store the search started
    /// with. A search with joins starts with a placeholder store, which another store takes the place
    /// of once its joined sources are searched; this waits for that store. If the search with joins
    /// is stopped before then, the placeholder, which has no rows, is the store.
    ///
    /// @param requestAndStore The search's request and the store it started with.
    /// @return The store that holds the search's results.
    /// @throws InterruptedException If interrupted while waiting.
    /// @throws IllegalStateException If the search with joins failed before its first source was
    ///                               searched, with the reasons it failed.
    public ResultStore getSearchStore(final RequestAndStore requestAndStore) throws InterruptedException {
        final ResultStore store = awaitSearchStore(requestAndStore, null);
        if (isUnreplacedJoinPlaceholder(requestAndStore, store)) {
            final String errors = store.getErrors()
                    .stream()
                    .filter(message -> message.getSeverity().greaterThanOrEqual(Severity.ERROR))
                    .map(ErrorMessage::getMessage)
                    .collect(Collectors.joining("; "));
            if (!errors.isEmpty()) {
                throw new IllegalStateException("The search failed: " + errors);
            }
        }
        return store;
    }

    // True if the store a search started with is a search with joins' placeholder that no store took
    // the place of, as the search failed or was stopped or destroyed first.
    private static boolean isUnreplacedJoinPlaceholder(final RequestAndStore requestAndStore,
                                                       final ResultStore store) {
        return store == requestAndStore.resultStore()
               && requestAndStore.searchRequest().getQuery().needsJoinSupport();
    }

    // For a non-incremental search: waits, within the request's timeout, for the store that holds its
    // results, and gives the response whatever is left of the timeout, so the whole wait is no longer
    // than the request asked for.
    private RequestAndStore awaitSearchStoreForResponse(final RequestAndStore requestAndStore) {
        final SearchRequest request = requestAndStore.searchRequest();
        if (!request.getQuery().needsJoinSupport()) {
            return requestAndStore;
        }
        final Duration timeout = request.getTimeout() == null
                ? NON_INCREMENTAL_JOIN_TIMEOUT
                : Duration.ofMillis(request.getTimeout());
        final Instant deadline = Instant.now().plus(timeout);
        try {
            final ResultStore store = awaitSearchStore(requestAndStore, deadline);
            final long remainingMs = Math.max(0, Duration.between(Instant.now(), deadline).toMillis());
            return new RequestAndStore(request.copy().timeout(remainingMs).build(), store);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while waiting for the search", e);
        }
    }

    // Waits through a search's placeholder store, if it has one, for the store that took its place,
    // until the deadline if there is one. If the search with joins fails, is stopped or destroyed, or
    // the deadline passes before another store takes the placeholder's place, the placeholder, which
    // holds any errors, is returned.
    private ResultStore awaitSearchStore(final RequestAndStore requestAndStore,
                                         final Instant deadline) throws InterruptedException {
        final ResultStore store = requestAndStore.resultStore();
        final JoinSearchHandOver handOver = joinSearches.get(requestAndStore.searchRequest().getKey());
        if (handOver == null || handOver.placeholder() != store) {
            return store;
        }
        while (true) {
            try {
                return handOver.searchStore().get(HAND_OVER_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (final TimeoutException e) {
                // A placeholder completes once it is cleared after the hand-over, or when its search
                // fails, stops or is destroyed, so a complete one with no hand-over won't get one.
                if (store.isComplete() && !handOver.searchStore().isDone()) {
                    return store;
                }
                if (deadline != null && Instant.now().isAfter(deadline)) {
                    return store;
                }
            } catch (final ExecutionException e) {
                return store;
            }
        }
    }

    // Starts the search of one data source of a search with joins: a joined source's child search,
    // which has no key yet and isn't held here, or the first source's search, under the search's key.
    private ResultStore startSearchForJoin(final SearchRequest searchRequest) {
        final DocRef dataSourceRef = searchRequest.getQuery().getDataSource();
        final SearchProvider searchProvider = searchProviderRegistry.getSearchProvider(dataSourceRef)
                .orElseThrow(() -> new RuntimeException("No search provider found for " + dataSourceRef.getType()));
        SearchRequest modifiedRequest = searchRequest;
        if (modifiedRequest.getKey() == null) {
            modifiedRequest = addCurrentUserParam(addQueryKey(modifiedRequest));
        }
        modifiedRequest = addTimeRangeExpression(searchProvider.getTimeField(dataSourceRef), modifiedRequest);
        modifiedRequest = addReferenceTime(modifiedRequest);
        modifiedRequest = replaceParameters(modifiedRequest);
        return searchProvider.createResultStore(modifiedRequest);
    }

    /// Gets the field of a data source that the time range of a query is applied to.
    ///
    /// @param dataSource The data source.
    /// @return The name of the field, or empty if the time range of a query on the data source is
    ///         not applied.
    public Optional<String> getTimeRangeField(final DocRef dataSource) {
        return searchProviderRegistry
                .getSearchProvider(dataSource)
                .flatMap(searchProvider -> searchProvider.getTimeField(dataSource))
                .map(QueryField::getFldName);
    }

    private SearchRequest addQueryKey(final SearchRequest searchRequest) {
        // Create a new search UUID.
        final String searchUuid = UUID.randomUUID().toString();
        LOGGER.debug(() -> "Creating new search UUID = " + searchUuid);
        final QueryKey queryKey = new QueryKey(searchUuid);
        return searchRequest.copy().key(queryKey).build();
    }

    private SearchRequest addCurrentUserParam(final SearchRequest searchRequest) {
        final List<Param> params = NullSafe.mutableList(searchRequest.getQuery().getParams());
        final UserRef userRef = securityContext.getUserRef();
        params.add(new Param(ParamKeys.CURRENT_USER_UUID, userRef.getUuid()));
        params.add(new Param(ParamKeys.CURRENT_USER, userRef.toDisplayString()));
        if (userRef.getDisplayName() != null) {
            params.add(new Param(ParamKeys.CURRENT_USER_DISPLAY_NAME, userRef.getDisplayName()));
        }
        if (userRef.getSubjectId() != null) {
            params.add(new Param(ParamKeys.CURRENT_USER_SUBJECT_ID, userRef.getSubjectId()));
        }
        if (userRef.getFullName() != null) {
            params.add(new Param(ParamKeys.CURRENT_USER_FULL_NAME, userRef.getFullName()));
        }

        // A source that works out a condition for each row isn't given the parameters of the search, so they are
        // written into each condition here, where every search starts, both those of the query and those that the
        // tables test, as the conditions of where that run on joined rows.
        final Map<String, String> paramMap = ParamUtil.createParamMap(params);
        final ExpressionOperator expression = (ExpressionOperator) ConditionText.resolveParams(
                searchRequest.getQuery().getExpression(), paramMap);
        final List<ResultRequest> resultRequests = searchRequest.getResultRequests() == null
                ? null
                : searchRequest.getResultRequests()
                        .stream()
                        .map(resultRequest -> resolveParams(resultRequest, paramMap))
                        .toList();
        return searchRequest
                .copy()
                .query(searchRequest
                        .getQuery()
                        .copy()
                        .params(params)
                        .expression(expression)
                        .build())
                .resultRequests(resultRequests)
                .build();
    }

    /// Gives a result request with the parameters of a search written into the conditions that its tables test.
    ///
    /// @param resultRequest The result request.
    /// @param paramMap      The parameters of the search, by name.
    /// @return The result request with the parameters written in.
    static ResultRequest resolveParams(final ResultRequest resultRequest,
                                               final Map<String, String> paramMap) {
        if (resultRequest.getMappings() == null) {
            return resultRequest;
        }
        final List<TableSettings> mappings = resultRequest.getMappings()
                .stream()
                .map(table -> table.getValueFilter() == null
                        ? table
                        : table.copy()
                                .valueFilter((ExpressionOperator) ConditionText.resolveParams(
                                        table.getValueFilter(), paramMap))
                                .build())
                .toList();
        return resultRequest.copy().mappings(mappings).build();
    }

    private SearchRequest addTimeRangeExpression(final Optional<QueryField> optionalPartitionTimeField,
                                                 final SearchRequest searchRequest) {
        SearchRequest result = searchRequest;

        // Add the time range to the expression.
        if (optionalPartitionTimeField.isPresent()) {
            final QueryField partitionTimeField = optionalPartitionTimeField.get();
            final TimeRange timeRange = result.getQuery().getTimeRange();
            if (timeRange != null && (timeRange.getFrom() != null || timeRange.getTo() != null)) {
                final ExpressionOperator.Builder and = ExpressionOperator.builder().op(Op.AND);
                if (timeRange.getFrom() != null) {
                    and.addDateTerm(
                            partitionTimeField,
                            Condition.GREATER_THAN_OR_EQUAL_TO,
                            timeRange.getFrom());
                }
                if (timeRange.getTo() != null) {
                    and.addDateTerm(
                            partitionTimeField,
                            Condition.LESS_THAN,
                            timeRange.getTo());
                }
                Query query = result.getQuery();
                and.addOperator(query.getExpression());
                query = query.copy().expression(and.build()).build();
                result = result.copy().query(query).build();
            }
        }

        return result;
    }

    // The parameters of a search written into the values of its terms, each value of a typed term that is a
    // parameter alone read as the type of its field, as the data source declares it, in the time zone of the search.
    // This is the only place that they are written in, as a value with ${ in it, written in again, would change.
    private SearchRequest replaceParameters(final SearchRequest searchRequest) {
        final List<QueryField> fields = dataSourceFieldTypes.fieldsOf(searchRequest.getQuery().getDataSource());
        return ExpressionUtil.replaceExpressionParameters(
                searchRequest,
                new FieldParamLiterals(fields, searchRequest.getDateTimeSettings()));
    }

    private SearchRequest addReferenceTime(final SearchRequest searchRequest) {
        DateTimeSettings dateTimeSettings = searchRequest.getDateTimeSettings();
        if (dateTimeSettings == null) {
            LOGGER.debug("Adding dateTimeSettings");
            dateTimeSettings = DateTimeSettings.builder().referenceTime(System.currentTimeMillis()).build();
            return searchRequest.copy().dateTimeSettings(dateTimeSettings).build();
        } else if (dateTimeSettings.getReferenceTime() == null) {
            LOGGER.debug("Adding referenceTime");
            dateTimeSettings = dateTimeSettings.copy().referenceTime(System.currentTimeMillis()).build();
            return searchRequest.copy().dateTimeSettings(dateTimeSettings).build();
        } else {
            return searchRequest;
        }
    }

    private SearchResponse doSearch(final ResultStore resultStore,
                                    final SearchRequest request,
                                    final Map<String, ResultCreator> resultCreatorMap) {
        Preconditions.checkNotNull(request);

        try {
            // Create a response from the data found so far, this could be complete/incomplete
            final SearchResponse response = resultStore.search(request, resultCreatorMap);

            LOGGER.trace(() -> getResponseInfoForLogging(request, response));

            return response;

        } catch (final RuntimeException e) {
            // Create an error response.
            final List<Result> results;
            if (request.getResultRequests() != null) {
                results = request.getResultRequests().stream()
                        .map(resultRequest -> new TableResult(
                                resultRequest.getComponentId(),
                                Collections.emptyList(),
                                Collections.emptyList(),
                                new OffsetRange(0, 0),
                                0L,
                                null,
                                null))
                        .collect(Collectors.toList());
            } else {
                results = Collections.emptyList();
            }

            return new SearchResponse(
                    request.getKey(),
                    Collections.emptyList(),
                    results,
                    null,
                    true,
                    Collections.singletonList(new ErrorMessage(Severity.ERROR, e.getMessage())));
        }
    }

    private String getResponseInfoForLogging(final SearchRequest request, final SearchResponse searchResponse) {
        final String resultInfo;

        if (searchResponse.getResults() != null) {
            resultInfo = "\n" + searchResponse.getResults().stream()
                    .map(result -> {
                        if (result instanceof final FlatResult flatResult) {
                            return LogUtil.message(
                                    "  FlatResult - componentId: {}, size: {}, ",
                                    flatResult.getComponentId(),
                                    flatResult.getSize());
                        } else if (result instanceof final TableResult tableResult) {
                            return LogUtil.message(
                                    "  TableResult - componentId: {}, rows: {}, totalResults: {}, " +
                                    "resultRange: {}",
                                    tableResult.getComponentId(),
                                    tableResult.getRows().size(),
                                    tableResult.getTotalResults(),
                                    tableResult.getResultRange());
                        } else {
                            return "  Unknown type " + result.getClass().getName();
                        }
                    })
                    .collect(Collectors.joining("\n"));
        } else {
            resultInfo = "null";
        }

        return LogUtil.message("Return search response, key: {}, result sets: {}, " +
                               "complete: {}, errors: {}, results: {}",
                request.getKey().toString(),
                searchResponse.getResults(),
                searchResponse.complete(),
                searchResponse.getErrorMessages(),
                resultInfo);
    }

    /**
     * Terminate all running search processes associated with a result store.
     *
     * @param queryKey The key of the result store to terminate searches on.
     */
    public Boolean terminate(final QueryKey queryKey) {
        if (LOGGER.isDebugEnabled()) {
            final String json = JsonUtil.writeValueAsString(queryKey);
            LOGGER.debug("/terminate called with queryKey:\n{}", json);
        }

        final Supplier<Boolean> supplier = taskContextFactory.contextResult("Terminate search",
                taskContext -> {
                    taskContext.info(queryKey::getUuid);
                    LOGGER.debug(() -> "terminate called for queryKey " + queryKey);
                    final Optional<ResultStore> optionalResultStore = getIfPresent(queryKey);
                    if (optionalResultStore.isPresent()) {
                        final ResultStore resultStore = optionalResultStore.get();
                        checkPermissions(resultStore);
                        resultStore.terminate();
                        return true;
                    }
                    return false;
                });
        final Executor executor = executorProvider.get();
        final CompletableFuture<Boolean> completableFuture = CompletableFuture.supplyAsync(supplier, executor);
        try {
            return completableFuture.get();
        } catch (final InterruptedException | ExecutionException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    /**
     * Destroy a result store for the specified query key.
     *
     * @param queryKey The key of the result store to destroy.
     */
    public Boolean destroy(final QueryKey queryKey,
                           final DestroyReason destroyReason) {
        if (LOGGER.isDebugEnabled()) {
            final String json = JsonUtil.writeValueAsString(queryKey);
            LOGGER.debug("/destroy called with queryKey:\n{}", json);
        }

        final Supplier<Boolean> supplier = taskContextFactory.contextResult("Destroy search",
                taskContext -> {
                    taskContext.info(queryKey::getUuid);
                    LOGGER.debug(() -> "remove called for queryKey " + queryKey);
                    final Optional<ResultStore> resultStore = getIfPresent(queryKey);
                    resultStore.ifPresent(store -> {
                        checkPermissions(store);
                        if (destroyReason == null) {
                            destroyAndRemove(queryKey, store);
                        } else {
                            switch (destroyReason) {
                                case NO_LONGER_NEEDED, MANUAL -> destroyAndRemove(queryKey, store);
                                case TAB_CLOSE -> {
                                    final ResultStoreSettings resultStoreSettings = store.getResultStoreSettings();
                                    if (resultStoreSettings.getStoreLifespan()
                                            .isDestroyOnTabClose()) {
                                        destroyAndRemove(queryKey, store);
                                    } else if (resultStoreSettings.getSearchProcessLifespan()
                                            .isDestroyOnTabClose()) {
                                        store.terminate();
                                    }
                                }
                                case WINDOW_CLOSE -> {
                                    final ResultStoreSettings resultStoreSettings = store.getResultStoreSettings();
                                    if (resultStoreSettings.getStoreLifespan()
                                            .isDestroyOnWindowClose()) {
                                        destroyAndRemove(queryKey, store);
                                    } else if (resultStoreSettings.getSearchProcessLifespan()
                                            .isDestroyOnWindowClose()) {
                                        store.terminate();
                                    }
                                }
                            }
                        }
                    });
                    return true;
                });
        final Executor executor = executorProvider.get();
        final CompletableFuture<Boolean> completableFuture = CompletableFuture.supplyAsync(supplier, executor);
        try {
            return completableFuture.get();
        } catch (final InterruptedException | ExecutionException e) {
            LOGGER.debug(e::getMessage, e);
            return false;
        }
    }

    /**
     * Evicts any expired result stores.
     */
    public void evictExpiredElements() {
        securityContext.asProcessingUser(() -> {
            taskContextFactory.current().info(() -> "Evicting expired search responses");
            final Instant now = Instant.now();
            resultStoreMap.forEach((queryKey, resultStore) -> {
                try {
                    final ResultStoreSettings settings = resultStore.getResultStoreSettings();
                    final Instant createTime = resultStore.getCreationTime();
                    final Instant accessTime = resultStore.getLastAccessTime();
                    final UserRef userRef = resultStore.getUserRef();

                    if (settings.getStoreLifespan().getTimeToLive() != null &&
                        now.isAfter(createTime.plus(settings.getStoreLifespan().getTimeToLive()))) {
                        LOGGER.debug("Destroying resultStore for queryKey {} for user {} that is beyond the store TTL",
                                queryKey, resultStore);
                        destroyAndRemove(queryKey, resultStore);
                    } else if (settings.getStoreLifespan().getTimeToIdle() != null &&
                               now.isAfter(accessTime.plus(settings.getStoreLifespan().getTimeToIdle()))) {
                        LOGGER.debug("Destroying resultStore for queryKey {} for user {} that is beyond the store TTI",
                                queryKey, resultStore);
                        destroyAndRemove(queryKey, resultStore);
                    } else if (settings.getSearchProcessLifespan().getTimeToLive() != null &&
                               now.isAfter(createTime.plus(settings.getSearchProcessLifespan().getTimeToLive()))) {
                        LOGGER.debug("Terminating resultStore for queryKey {} for user {} that is beyond the " +
                                     "search process TTL", queryKey, resultStore);
                        resultStore.terminate();
                    } else if (settings.getSearchProcessLifespan().getTimeToIdle() != null &&
                               now.isAfter(accessTime.plus(settings.getSearchProcessLifespan().getTimeToIdle()))) {
                        LOGGER.debug("Terminating resultStore for queryKey {} for user {} that is beyond the " +
                                     "search process TTI", queryKey, resultStore);
                        resultStore.terminate();
                    } else {
                        final String ownerUuid = NullSafe.get(userRef, UserRef::getUuid);
                        final Optional<UserRef> optUserRef = userRefLookup.getByUuid(ownerUuid);
                        if (optUserRef.isEmpty()) {
                            // User has been deleted so destroy the store
                            LOGGER.debug("Destroying resultStore for queryKey {} for deleted user {}",
                                    queryKey, resultStore);
                            destroyAndRemove(queryKey, resultStore);
                        }
                    }
                } catch (final RuntimeException e) {
                    LOGGER.error(e::getMessage, e);
                }
            });
        });
    }

    @Override
    public void clear() {
        resultStoreMap.forEach(this::destroyAndRemove);
    }

    @Override
    public ResultPage<ResultStoreInfo> find(final FindResultStoreCriteria criteria) {
        final List<ResultStoreInfo> list = new ArrayList<>();
        resultStoreMap.forEach((queryKey, resultStore) -> {
            if (hasPermission(resultStore)) {
                final UserRef createUser = resultStore.getUserRef();
                list.add(new ResultStoreInfo(
                        resultStore.getSearchRequestSource(),
                        queryKey,
                        createUser,
                        resultStore.getCreationTime().toEpochMilli(),
                        resultStore.getNodeName(),
                        resultStore.getCoprocessors().getByteSize(),
                        resultStore.isComplete(),
                        resultStore.getSearchTaskProgress(),
                        getLifespanInfo(resultStore.getResultStoreSettings().getSearchProcessLifespan()),
                        getLifespanInfo(resultStore.getResultStoreSettings().getStoreLifespan())));
            } else {
                LOGGER.debug(() -> LogUtil.message("User {} has no perms on resultStore {} with owner: {}",
                        securityContext.getUserRef(),
                        resultStore,
                        resultStore.getUserRef().toDebugString()));
            }

        });
        return new ResultPage<>(list);
    }

    private LifespanInfo getLifespanInfo(final Lifespan lifespan) {
        return new LifespanInfo(
                getDurationString(lifespan.getTimeToIdle()),
                getDurationString(lifespan.getTimeToLive()),
                lifespan.isDestroyOnTabClose(),
                lifespan.isDestroyOnWindowClose());
    }

    private String getDurationString(final StroomDuration duration) {
        if (duration == null) {
            return null;
        }
        return duration.getValueAsStr();
    }

    public void put(final QueryKey queryKey, final ResultStore resultStore) {
        resultStoreMap.put(queryKey, resultStore);
    }


    // --------------------------------------------------------------------------------


    public record RequestAndStore(SearchRequest searchRequest, ResultStore resultStore) {

    }


    // --------------------------------------------------------------------------------


    // A search with joins: its placeholder store, and the store that takes the placeholder's place,
    // once one has.
    private record JoinSearchHandOver(ResultStore placeholder, CompletableFuture<ResultStore> searchStore) {

    }
}
