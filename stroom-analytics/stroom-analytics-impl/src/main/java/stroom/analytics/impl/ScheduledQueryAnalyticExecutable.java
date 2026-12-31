/*
 * Copyright 2023 Crown Copyright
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

package stroom.analytics.impl;

import stroom.analytics.impl.ScheduledExecutorService.ExecutionResult;
import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.analytics.shared.ExecutionSchedule;
import stroom.analytics.shared.ExecutionTracker;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentNotFoundException;
import stroom.pipeline.errorhandler.ErrorReceiverProxy;
import stroom.query.api.Column;
import stroom.query.api.DestroyReason;
import stroom.query.api.HoppingWindow;
import stroom.query.api.OffsetRange;
import stroom.query.api.ParamUtil;
import stroom.query.api.Query;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.SearchRequestSource;
import stroom.query.api.SearchRequestSource.SourceType;
import stroom.query.api.TableSettings;
import stroom.query.api.TimeFilter;
import stroom.query.api.TimeRange;
import stroom.query.common.v2.CompiledColumns;
import stroom.query.common.v2.ConditionErrors;
import stroom.query.common.v2.ConditionalFormattingMapper;
import stroom.query.common.v2.DataStore;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.common.v2.ExpressionContextFactory;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.FilteredMapper;
import stroom.query.common.v2.Item;
import stroom.query.common.v2.ItemMapper;
import stroom.query.common.v2.OpenGroups;
import stroom.query.common.v2.ResultStoreManager;
import stroom.query.common.v2.ResultStoreManager.RequestAndStore;
import stroom.query.common.v2.RowValueFilter;
import stroom.query.common.v2.SimpleMapper;
import stroom.query.common.v2.Sizes;
import stroom.query.common.v2.SizesProvider;
import stroom.query.common.v2.ValFilter;
import stroom.query.common.v2.WholeWindowFilter;
import stroom.query.common.v2.format.ColumnFormatter;
import stroom.query.common.v2.format.FormatterFactory;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Millis;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.query.language.functions.ref.LeftOut;
import stroom.security.api.SecurityContext;
import stroom.ui.config.shared.AnalyticUiDefaultConfig;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.date.DateUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.scheduler.Trigger;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;

public class ScheduledQueryAnalyticExecutable extends AbstractScheduledQueryExecutable<AnalyticRuleDoc> {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ScheduledQueryAnalyticExecutable.class);

    private final AnalyticRuleStore analyticRuleStore;
    private final ResultStoreManager searchResponseCreatorManager;
    private final Provider<DetectionConsumerProxy> detectionConsumerProxyProvider;
    private final Provider<ErrorReceiverProxy> errorReceiverProxyProvider;
    private final DetectionConsumerFactory detectionConsumerFactory;
    private final SearchRequestFactory searchRequestFactory;
    private final ExpressionContextFactory expressionContextFactory;
    private final DuplicateCheckFactory duplicateCheckFactory;
    private final ExpressionPredicateFactory expressionPredicateFactory;
    private final Provider<AnalyticUiDefaultConfig> analyticUiDefaultConfigProvider;
    private final SecurityContext securityContext;
    final WordListProvider wordListProvider;
    private final SizesProvider sizesProvider;

    @Inject
    ScheduledQueryAnalyticExecutable(final AnalyticRuleStore analyticRuleStore,
                                     final ResultStoreManager searchResponseCreatorManager,
                                     final Provider<DetectionConsumerProxy> detectionConsumerProxyProvider,
                                     final Provider<AnalyticErrorWriter> analyticErrorWriterProvider,
                                     final Provider<ErrorReceiverProxy> errorReceiverProxyProvider,
                                     final Provider<AnalyticRuleHolder> analyticRuleHolderProvider,
                                     final DetectionConsumerFactory detectionConsumerFactory,
                                     final SearchRequestFactory searchRequestFactory,
                                     final ExpressionContextFactory expressionContextFactory,
                                     final DuplicateCheckFactory duplicateCheckFactory,
                                     final ExpressionPredicateFactory expressionPredicateFactory,
                                     final Provider<AnalyticUiDefaultConfig> analyticUiDefaultConfigProvider,
                                     final WordListProvider wordListProvider,
                                     final SecurityContext securityContext,
                                     final SizesProvider sizesProvider,
                                     final Provider<RuleTimeZones> ruleTimeZonesProvider) {
        super(analyticErrorWriterProvider, errorReceiverProxyProvider, analyticRuleHolderProvider,
                ruleTimeZonesProvider);
        this.analyticRuleStore = analyticRuleStore;
        this.securityContext = securityContext;
        this.searchResponseCreatorManager = searchResponseCreatorManager;
        this.detectionConsumerProxyProvider = detectionConsumerProxyProvider;
        this.errorReceiverProxyProvider = errorReceiverProxyProvider;
        this.detectionConsumerFactory = detectionConsumerFactory;
        this.searchRequestFactory = searchRequestFactory;
        this.expressionContextFactory = expressionContextFactory;
        this.duplicateCheckFactory = duplicateCheckFactory;
        this.expressionPredicateFactory = expressionPredicateFactory;
        this.analyticUiDefaultConfigProvider = analyticUiDefaultConfigProvider;
        this.wordListProvider = wordListProvider;
        this.sizesProvider = sizesProvider;
    }

    @Override
    public ExecutionResult run(final AnalyticRuleDoc doc,
                               final Trigger trigger,
                               final Instant executionTime,
                               final Instant effectiveExecutionTime,
                               final ExecutionSchedule executionSchedule,
                               final ExecutionTracker currentTracker,
                               ExecutionResult executionResult) {
        try {
            final ErrorConsumer errorConsumer = new ErrorConsumerImpl();

            // A rule with a window clause judges the windows that are ready in its time range, which may
            // need events from before the start of the range, so the search starts early enough for them.
            final MappedRequestBundle requestedBundle = buildMappedSearchRequest(
                    doc,
                    effectiveExecutionTime,
                    doc.getTimeRange());
            final WholeWindowFilter wholeWindowFilter = createWholeWindowFilter(
                    requestedBundle,
                    effectiveExecutionTime);
            final MappedRequestBundle mappedRequestBundle = wholeWindowFilter != null
                                                            && wholeWindowFilter.searchesBeforeRange()
                    ? buildMappedSearchRequest(
                            doc,
                            effectiveExecutionTime,
                            new TimeRange(
                                    null,
                                    doc.getTimeRange().getCondition(),
                                    DateUtil.createNormalDateTimeString(wholeWindowFilter.getSearchFrom()),
                                    doc.getTimeRange().getTo()))
                    : requestedBundle;
            final ExpressionContext expressionContext = mappedRequestBundle.expressionContext;
            // The store of a rule with a window clause holds rows of windows that the rule does not
            // judge, so the limit of the query is applied to the rows it judges and not to the store.
            final long judgedRowLimit = wholeWindowFilter != null
                    ? getRowLimit(mappedRequestBundle.mappedRequest)
                    : Long.MAX_VALUE;
            final SearchRequest mappedRequest = wholeWindowFilter != null
                    ? raiseRowLimits(mappedRequestBundle.mappedRequest, sizesProvider.getDefaultMaxResultsSizes())
                    : mappedRequestBundle.mappedRequest;

            // Fix table result requests.
            final List<ResultRequest> resultRequests = mappedRequest.getResultRequests();
            if (NullSafe.size(resultRequests) == 1) {
                final ResultRequest resultRequest = resultRequests.getFirst().copy()
                        .openGroups(null)
                        .requestedRange(OffsetRange.UNBOUNDED)
                        .build();

                // Create a result store and begin search.
                final RequestAndStore requestAndStore = searchResponseCreatorManager
                        .getResultStore(mappedRequest);
                final SearchRequest modifiedRequest = requestAndStore.searchRequest();
                try {
                    // A search with joins starts with a placeholder store, so wait for the store
                    // that holds the results.
                    final DataStore dataStore = searchResponseCreatorManager
                            .getSearchStore(requestAndStore)
                            .getData(SearchRequestFactory.TABLE_COMPONENT_ID);
                    // Wait for search to complete.
                    dataStore.getCompletionState().awaitCompletion();

                    // Now consume all results as detections.
                    final TableSettings tableSettings = resultRequest.getMappings().getFirst();
                    final List<Column> columns = tableSettings.getColumns();
                    final Map<String, String> paramMap = ParamUtil
                            .createParamMap(mappedRequest.getQuery().getParams());
                    final CompiledColumns compiledColumns = CompiledColumns.create(
                            expressionContext,
                            columns,
                            paramMap);
                    final Predicate<Val[]> valFilter = ValFilter.create(
                            tableSettings.getValueFilter(),
                            compiledColumns,
                            modifiedRequest.getDateTimeSettings(),
                            expressionPredicateFactory,
                            paramMap, wordListProvider);

                    final Provider<DetectionConsumer> detectionConsumerProvider =
                            detectionConsumerFactory.create(doc);
                    final DetectionConsumerProxy detectionConsumerProxy = detectionConsumerProxyProvider.get();
                    detectionConsumerProxy.setAnalyticRuleDoc(doc);
                    detectionConsumerProxy.setDateTimeSettings(expressionContext.getDateTimeSettings());
                    detectionConsumerProxy.setExecutionSchedule(executionSchedule);
                    detectionConsumerProxy.setExecutionTime(executionTime);
                    detectionConsumerProxy.setEffectiveExecutionTime(effectiveExecutionTime);
                    detectionConsumerProxy.setCompiledColumns(compiledColumns);
                    detectionConsumerProxy.setValFilter(valFilter);
                    detectionConsumerProxy.setDetectionsConsumerProvider(detectionConsumerProvider);

                    final ColumnFormatter fieldFormatter =
                            new ColumnFormatter(new FormatterFactory(expressionContext.getDateTimeSettings()));

                    // Only the rows of the time windows that are ready in the time range are judged.
                    final Predicate<Item> judgedWindowFilter = createJudgedWindowFilter(
                            wholeWindowFilter,
                            dataStore.getColumns());
                    final AtomicLong judgedRows = new AtomicLong();

                    try (final DuplicateCheck duplicateCheck =
                            duplicateCheckFactory.create(doc, compiledColumns)) {
                        detectionConsumerProxy.start();
                        final Consumer<Item> itemConsumer = item -> {
                            if (judgedWindowFilter.test(item)
                                && judgedRows.incrementAndGet() <= judgedRowLimit
                                && duplicateCheck.check(item)) {
                                Long streamId = null;
                                Long eventId = null;
                                final List<DetectionValue> values = new ArrayList<>();
                                for (int i = 0; i < dataStore.getColumns().size(); i++) {
                                    final Column column = dataStore.getColumns().get(i);
                                    final String columnName = column.getName();
                                    final Val val = item.getValue(i);
                                    if (val != null) {
                                        boolean detectionValue = !Boolean.FALSE.equals(column.isVisible());
                                        if (FieldIndex.isStreamIdFieldName(columnName)) {
                                            streamId = DetectionConsumerProxy.getSafeLong(val);
                                            detectionValue = true;
                                        } else if (FieldIndex.isEventIdFieldName(columnName)) {
                                            eventId = DetectionConsumerProxy.getSafeLong(val);
                                            detectionValue = true;
                                        }
                                        // Any other hidden column is one the query needs but the
                                        // select clause does not name, such as the key of a time
                                        // window, so it is not a value of the detection.
                                        if (detectionValue) {
                                            final String fieldValStr = fieldFormatter.format(column, val);
                                            values.add(new DetectionValue(columnName, fieldValStr));
                                        }
                                    }
                                }

                                List<DetectionLinkedEvent> linkedEvents = null;
                                if (streamId != null || eventId != null) {
                                    linkedEvents = List.of(new DetectionLinkedEvent(null, streamId, eventId));
                                }

                                final Detection detection = Detection
                                        .builder()
                                        .withDetectTime(DateUtil.createNormalDateTimeString())
                                        .withDetectorName(doc.getName())
                                        .withDetectorUuid(doc.getUuid())
                                        .withDetectorVersion(doc.getVersion())
                                        .withDetailedDescription(RuleUtil.getDetailedDescription(doc))
                                        .withRandomDetectionUniqueId()
                                        .withDetectionRevision(0)
                                        .withExecutionSchedule(NullSafe
                                                .get(executionSchedule, ExecutionSchedule::getName))
                                        .withExecutionTime(executionTime)
                                        .withEffectiveExecutionTime(effectiveExecutionTime)
                                        .notDefunct()
                                        .withValues(values)
                                        .withLinkedEvents(linkedEvents)
                                        .withLevel(RuleUtil.getLevel(doc))
                                        .withStatus(RuleUtil.getStatus(doc))
                                        .build();
                                detectionConsumerProxy.getDetectionConsumer().accept(detection);
                            }
                        };
                        final Consumer<Long> countConsumer = count -> {

                        };

                        if (RowValueFilter.matches(columns)) {
                            // The rows that having leaves out because it was an error for them.
                            final LeftOut leftOut = new LeftOut();
                            ItemMapper mapper;
                            mapper = SimpleMapper.create(dataStore.getColumns(), columns);
                            mapper = FilteredMapper.create(
                                    columns,
                                    tableSettings.getAggregateFilter(),
                                    expressionContext.getDateTimeSettings(),
                                    errorConsumer,
                                    expressionPredicateFactory,
                                    mapper,
                                    ConditionErrors.counted(leftOut, ConditionErrors.HAVING));

                            mapper = ConditionalFormattingMapper.create(resultRequest.getSourceComponentId(),
                                    resultRequest.getSourceComponentName(),
                                    columns,
                                    tableSettings.getConditionalFormattingRules(),
                                    expressionContext.getDateTimeSettings(),
                                    expressionPredicateFactory,
                                    errorConsumer,
                                    mapper);

                            dataStore.fetch(
                                    columns,
                                    OffsetRange.UNBOUNDED,
                                    OpenGroups.NONE,
                                    resultRequest.getTimeFilter(),
                                    mapper,
                                    itemConsumer,
                                    countConsumer);
                            leftOut.report(errorConsumer);
                        }

                    } finally {
                        final List<ErrorMessage> errorMessages = errorConsumer.getErrorMessages();
                        if (errorMessages != null) {
                            for (final ErrorMessage errorMessage : errorMessages) {
                                if (executionResult.status() == null && failsTheRun(errorMessage)) {
                                    executionResult = ExecutionResult.error(errorMessage.getMessage());
                                }

                                errorReceiverProxyProvider.get()
                                        .getErrorReceiver()
                                        .log(errorMessage.getSeverity(),
                                                null,
                                                null,
                                                errorMessage.getMessage(),
                                                null);
                            }
                        }

                        detectionConsumerProxy.end();
                    }
                } finally {
                    // Destroy search result store.
                    searchResponseCreatorManager.destroy(modifiedRequest.getKey(), DestroyReason.NO_LONGER_NEEDED);
                }
            }
        } catch (final InterruptedException e) {
            throw UncheckedInterruptedException.create(e);
        }

        return executionResult;
    }

    /// Tells whether a message of a run makes the run fail, as an error does, where a warning, as of the rows that
    /// `having` left out as errors, is logged without failing it.
    ///
    /// @param errorMessage The message.
    /// @return True if it is an error or worse, as a message with no severity is.
    static boolean failsTheRun(final ErrorMessage errorMessage) {
        return errorMessage.getSeverity().greaterThanOrEqual(Severity.ERROR);
    }

    @Override
    public void postExecuteTidyUp(final List<AnalyticRuleDoc> analyticDocs) {
        // Deliberately re-reads the rules rather than using the list we were handed. That list
        // comes from getRules(), which logs and skips any rule it fails to read, and is then
        // filtered by process type. A rule missing from it for either reason would look deleted
        // here and lose its duplicate check store, which holds the record of what has already
        // been notified on. Only a complete list of ALL rules is safe to delete against.
        final List<AnalyticRuleDoc> currentRules;
        try {
            // As the processing user, because AnalyticRuleStore.list() silently filters out
            // docs the caller cannot read. A rule filtered out that way is indistinguishable
            // from a deleted one here, and would lose its duplicate check store. The job
            // already runs as the processing user; this makes the sweep depend on that
            // explicitly rather than inheriting it from a caller that could change.
            currentRules = securityContext.asProcessingUserResult(this::loadAllRulesForDeletion);
        } catch (final RuntimeException e) {
            LOGGER.error(() -> "Not deleting unused duplicate check stores as the current rules could not " +
                               "all be read: " + e.getMessage(), e);
            return;
        }

        // Delete unused duplicate stores. Routed through the factory, not the dirs, because the
        // factory owns the pool that holds a store's env open while it is borrowed and so is the
        // only thing that can tell whether a store's files are safe to unlink.
        duplicateCheckFactory.deleteUnusedStores(currentRules);
    }

    /**
     * As {@link #getRules()} but does not swallow read failures, and does not filter by process
     * type, so that a rule which still exists is not mistaken for a deleted one.
     * <p>
     * Must be called as the processing user: the list() it builds on filters out docs the
     * caller cannot read, and it cannot tell that from a doc that has been deleted.
     *
     * @throws RuntimeException if any listed rule could not be read.
     */
    private List<AnalyticRuleDoc> loadAllRulesForDeletion() {
        final List<AnalyticRuleDoc> currentRules = new ArrayList<>();
        for (final DocRef docRef : analyticRuleStore.list()) {
            try {
                final AnalyticRuleDoc analyticRuleDoc = analyticRuleStore.readDocument(docRef);
                if (analyticRuleDoc != null) {
                    currentRules.add(analyticRuleDoc);
                }
            } catch (final DocumentNotFoundException e) {
                // Deleted since the list above, so genuinely not a current rule.
                LOGGER.debug(e::getMessage, e);
            }
        }
        return currentRules;
    }

    @Override
    public DocRef getDocRef(final AnalyticRuleDoc doc) {
        return doc.asDocRef();
    }

    @Override
    public AnalyticRuleDoc load(final DocRef docRef) {
        return analyticRuleStore.readDocument(docRef);
    }

    @Override
    public AnalyticRuleDoc reload(final AnalyticRuleDoc doc) {
        return analyticRuleStore.readDocument(doc.asDocRef());
    }

    @Override
    public String getIdentity(final AnalyticRuleDoc doc) {
        return RuleUtil.getRuleIdentity(doc);
    }

    @Override
    public String getProcessType() {
        return "analytic rule";
    }

    @Override
    List<AnalyticRuleDoc> getRules() {
        // TODO this is not very efficient. It fetches all the docrefs from the DB,
        //  then loops over them to fetch+deser the associated doc for each one (one by one)
        //  so the caller can filter half of them out by type.
        //  It would be better if we had a json type col in the doc table, so that the
        //  we can pass some kind of json path query to the persistence layer that the DBPersistence
        //  can translate to a MySQL json path query.
        final List<AnalyticRuleDoc> currentRules = new ArrayList<>();
        final List<DocRef> docRefs = analyticRuleStore.list();
        for (final DocRef docRef : docRefs) {
            try {
                final AnalyticRuleDoc analyticRuleDoc = analyticRuleStore.readDocument(docRef);
                if (analyticRuleDoc != null) {
                    currentRules.add(analyticRuleDoc);
                }
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
            }
        }
        return currentRules;
    }

    @Override
    String getErrorFeedName(final AnalyticRuleDoc doc) {
        String errorFeedName = null;
        if (doc.getErrorFeed() != null) {
            errorFeedName = doc.getErrorFeed().getName();
        }
        if (errorFeedName == null) {
            LOGGER.debug(() -> LogUtil.message("Error feed not defined: {}", RuleUtil.getRuleIdentity(doc)));

            final DocRef defaultErrorFeed = analyticUiDefaultConfigProvider.get().getDefaultErrorFeed();
            if (defaultErrorFeed == null) {
                throw new RuntimeException("Default error feed not defined");
            }
            errorFeedName = defaultErrorFeed.getName();
        }
        return errorFeedName;
    }

    /// Compiles the query of a rule for a run, in the time zone of the rule, or in the one that the text of its
    /// query sets.
    ///
    /// @param analytic               The rule.
    /// @param effectiveExecutionTime The time that the run is for, which is the time now of its query.
    /// @param timeRange              The time range of the search.
    /// @return The compiled request, the request that it was compiled from, and the context that what is made of
    ///         its results is compiled in, which has the zone of the compiled request.
    MappedRequestBundle buildMappedSearchRequest(final AnalyticRuleDoc analytic,
                                                 final Instant effectiveExecutionTime,
                                                 final TimeRange timeRange) {
        final SearchRequestSource searchRequestSource = SearchRequestSource
                .builder()
                .sourceType(SourceType.SCHEDULED_QUERY_ANALYTIC)
                .componentId(SearchRequestFactory.TABLE_COMPONENT_ID)
                .build();

        final String query = analytic.getQuery();
        final Query sampleQuery = Query
                .builder()
                .params(analytic.getParameters())
                .timeRange(timeRange)
                .build();
        final SearchRequest sampleRequest = new SearchRequest(
                searchRequestSource,
                null,
                sampleQuery,
                null,
                // In the time zone of the rule, which is UTC where it has none
                ruleTimeZones().dateTimeSettingsOf(analytic, effectiveExecutionTime.toEpochMilli()),
                false);
        final ExpressionContext expressionContext = expressionContextFactory.createContext(sampleRequest);
        final SearchRequest mappedRequest = searchRequestFactory.create(query, sampleRequest, expressionContext);

        // The query may set a zone of its own, which what is made of its results is in too.
        return new MappedRequestBundle(
                mappedRequest,
                sampleRequest,
                expressionContext.copy().dateTimeSettings(mappedRequest.getDateTimeSettings()).build());
    }

    public List<String> extractColumnNames(final AnalyticRuleDoc analytic) {
        if (analytic.getDuplicateNotificationConfig() != null) {
            // Time doesn't matter, so just use now()
            final MappedRequestBundle mappedRequestBundle = buildMappedSearchRequest(
                    analytic,
                    Instant.now(),
                    analytic.getTimeRange());
            final SearchRequest mappedRequest = mappedRequestBundle.mappedRequest;
            final List<ResultRequest> resultRequests = mappedRequest.getResultRequests();
            final TableSettings tableSettings = NullSafe.get(
                    resultRequests,
                    List::getFirst,
                    req -> NullSafe.first(req.getMappings()));
            if (tableSettings != null) {
                final List<Column> columns = tableSettings.getColumns();
                if (NullSafe.hasItems(columns)) {
                    final Map<String, String> paramMap = ParamUtil
                            .createParamMap(mappedRequest.getQuery().getParams());
                    final CompiledColumns compiledColumns = CompiledColumns.create(
                            mappedRequestBundle.expressionContext,
                            columns,
                            paramMap);

                    final List<String> filteredColumnNames = getFilteredColumnNames(analytic, compiledColumns);
                    LOGGER.debug("extractColumnNames() - analytic: {}, filteredColumnNames: {}",
                            analytic, filteredColumnNames);
                    return filteredColumnNames;
                }
            }
        }
        return Collections.emptyList();
    }

    private List<String> getFilteredColumnNames(final AnalyticRuleDoc analytic,
                                                final CompiledColumns compiledColumns) {
        final DuplicateCheckRowFactory duplicateCheckRowFactory = new DuplicateCheckRowFactory(
                analytic.getDuplicateNotificationConfig(),
                compiledColumns);
        return duplicateCheckRowFactory.getColumnNames();
    }


    // --------------------------------------------------------------------------------


    // Chooses the time windows that the rule judges, from the windows of the query's window clause and
    // the time range of the rule, which ends at the time the rule is run for if the range has no
    // earlier end. Gives null if the query has no window clause.
    private WholeWindowFilter createWholeWindowFilter(final MappedRequestBundle bundle,
                                                      final Instant effectiveExecutionTime) {
        final SearchRequest searchRequest = bundle.mappedRequest();
        final TableSettings tableSettings = NullSafe.get(
                searchRequest.getResultRequests(),
                List::getFirst,
                resultRequest -> NullSafe.first(resultRequest.getMappings()));
        if (tableSettings == null || !(tableSettings.getWindow() instanceof final HoppingWindow window)) {
            return null;
        }
        final CompiledColumns compiledColumns = CompiledColumns.create(
                bundle.expressionContext(),
                tableSettings.getColumns(),
                ParamUtil.createParamMap(searchRequest.getQuery().getParams()));

        // The time range of the query only bounds the windows if it is applied to the field that
        // the windows are of.
        final TimeRange timeRange = searchRequest.getQuery().getTimeRange();
        final boolean rangeIsOfWindowField = timeRange != null
                                             && searchResponseCreatorManager
                                                     .getTimeRangeField(searchRequest.getQuery().getDataSource())
                                                     .filter(field -> field.equals(window.getTimeField()))
                                                     .isPresent();
        final TimeFilter searched = rangeIsOfWindowField
                ? DateExpressionParser.getTimeFilter(timeRange, searchRequest.getDateTimeSettings())
                : new TimeFilter(Long.MIN_VALUE, Long.MAX_VALUE);
        final long from = rangeIsOfWindowField && !NullSafe.isBlankString(timeRange.getFrom())
                ? searched.getFrom()
                : WholeWindowFilter.NO_START;
        return new WholeWindowFilter(
                window,
                compiledColumns.getValueReferenceIndex().getWindowShifts(),
                new TimeFilter(from, Math.min(searched.getTo(), effectiveExecutionTime.toEpochMilli())));
    }

    // Creates a test of whether a row is of a time window that the rule judges. Every row passes if
    // the query has no window clause.
    private Predicate<Item> createJudgedWindowFilter(final WholeWindowFilter wholeWindowFilter,
                                                     final List<Column> columns) {
        if (wholeWindowFilter == null) {
            return item -> true;
        }
        int windowKeyIndex = -1;
        for (int i = 0; i < columns.size(); i++) {
            if (SearchRequestFactory.WINDOW_COLUMN_NAME.equals(columns.get(i).getName())) {
                windowKeyIndex = i;
            }
        }
        if (windowKeyIndex == -1) {
            // The search may reach back before the time range, so judging every row would judge
            // windows that are not in it.
            throw new IllegalStateException("The query has a window clause but no column of the window of a row");
        }
        final int index = windowKeyIndex;
        return item -> {
            final Long windowKey = NullSafe.get(item.getValue(index), Millis::cutOff);
            return windowKey != null && wholeWindowFilter.isJudged(windowKey);
        };
    }

    // Gets the most rows that the query's limit allows at the top level of its table, or no limit if
    // the query has none.
    private static long getRowLimit(final SearchRequest searchRequest) {
        final List<Long> maxResults = NullSafe.get(
                searchRequest.getResultRequests(),
                List::getFirst,
                resultRequest -> NullSafe.first(resultRequest.getMappings()),
                TableSettings::getMaxResults);
        final Long limit = NullSafe.first(maxResults);
        return limit != null
                ? limit
                : Long.MAX_VALUE;
    }

    /// Raises the limit of the top level of each table of a query to at least the store's default,
    /// so that the store keeps the rows of windows that the rule does not judge as well as those it
    /// does. The limits of the lower levels are kept.
    ///
    /// @param searchRequest The request of the query.
    /// @param defaultSizes  The most rows a store keeps at each level if a query gives no limit.
    /// @return The request with its limits raised. A table with no limit keeps none.
    static SearchRequest raiseRowLimits(final SearchRequest searchRequest, final Sizes defaultSizes) {
        final List<ResultRequest> resultRequests = NullSafe.list(searchRequest.getResultRequests())
                .stream()
                .map(resultRequest -> resultRequest.copy()
                        .mappings(NullSafe.list(resultRequest.getMappings())
                                .stream()
                                .map(tableSettings -> tableSettings.copy()
                                        .maxResults(raiseTopLimit(tableSettings.getMaxResults(), defaultSizes))
                                        .build())
                                .toList())
                        .build())
                .toList();
        return searchRequest.copy().resultRequests(resultRequests).build();
    }

    // Raises the first limit to at least the default for the top level. A single limit is also the
    // limit of every lower level, so it is kept for them.
    private static List<Long> raiseTopLimit(final List<Long> maxResults, final Sizes defaultSizes) {
        final Long top = NullSafe.first(maxResults);
        if (top == null) {
            return maxResults;
        }
        final List<Long> raised = new ArrayList<>(maxResults);
        raised.set(0, Math.max(top, defaultSizes.size(0)));
        if (maxResults.size() == 1) {
            raised.add(top);
        }
        return raised;
    }

    /// The compiled query of a rule for a run.
    ///
    /// @param mappedRequest     The request that the query was compiled into.
    /// @param sampleRequest     The request that it was compiled from.
    /// @param expressionContext The context that what is made of its results is compiled in.
    record MappedRequestBundle(SearchRequest mappedRequest,
                               SearchRequest sampleRequest,
                               ExpressionContext expressionContext) {

    }
}
