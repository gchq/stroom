/*
 * Copyright 2019 Crown Copyright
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

package stroom.search.extraction;

import stroom.data.store.api.DataException;
import stroom.docref.DocRef;
import stroom.docstore.shared.DocRefUtil;
import stroom.index.shared.IndexConstants;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Meta;
import stroom.pipeline.PipelineStore;
import stroom.pipeline.factory.PipelineDataCache;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.data.PipelineData;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.common.v2.ConditionErrors;
import stroom.query.common.v2.Coprocessors;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.RerankScoringFilter;
import stroom.query.common.v2.RerankScoringFilterFactory;
import stroom.query.common.v2.SearchProgressLog;
import stroom.query.common.v2.SearchProgressLog.SearchPhase;
import stroom.query.common.v2.WhereCheck;
import stroom.query.common.v2.WhereCheck.Outcome;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.query.language.functions.ref.LeftOut;
import stroom.search.extraction.StreamEventMap.EventSet;
import stroom.security.api.SecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskTerminatedException;
import stroom.task.api.TerminateHandlerFactory;
import stroom.task.api.ThreadPoolImpl;
import stroom.task.shared.ThreadPool;
import stroom.util.concurrent.CompleteException;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.pipeline.scope.PipelineScopeRunnable;

import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

public class ExtractionDecorator {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ExtractionDecorator.class);
    // Rows that Stroom couldn't check, as neither the pipeline nor the index gave the value of a field it needs.
    private static final String NOT_CHECKED =
            "Rows kept without Stroom's check of the where, as neither the extraction pipeline nor the index gave " +
            "the value of a field it checks";

    private static final ThreadPool STREAM_MAP_CREATOR_THREAD_POOL = new ThreadPoolImpl(
            "Extraction - Stream Map Creator");
    private static final ThreadPool EXTRACTION_THREAD_POOL = new ThreadPoolImpl("Extraction");

    private final FieldValueExtractorFactory fieldValueExtractorFactory;
    private final ExtractionConfig extractionConfig;
    private final ExecutorProvider executorProvider;
    private final TaskContextFactory taskContextFactory;
    private final PipelineScopeRunnable pipelineScopeRunnable;
    private final SecurityContext securityContext;
    private final MetaService metaService;
    private final PipelineStore pipelineStore;
    private final PipelineDataCache pipelineDataCache;
    private final Provider<ExtractionTaskHandler> handlerProvider;
    private final Provider<QueryInfoHolder> queryInfoHolderProvider;
    private final Provider<FieldListConsumerHolder> fieldListConsumerHolderProvider;
    private final QueryKey queryKey;
    private final RerankScoringFilterFactory rerankScoringFilterFactory;

    private final Map<DocRef, PipelineData> pipelineDataMap = new ConcurrentHashMap<>();
    // The fields that the search has warned had more than one value where they can't, so that each is warned of
    // once in the search, rather than once in each stream.
    private final Set<String> fieldsWarnedOfManyValues = ConcurrentHashMap.newKeySet();
    private final StreamEventMap streamEventMap;
    private final StoredDataQueue storedDataQueue;
    // The fields that Stroom checks for the where, none if it checks nothing.
    private List<CheckedField> checkedFields = List.of();
    private final Map<DocRef, Receiver> receivers;
    private final List<RerankScoringFilter> rerankScoringFilterList = new ArrayList<>();

    private DocRef dataSource;

    ExtractionDecorator(final FieldValueExtractorFactory fieldValueExtractorFactory,
                        final ExtractionConfig extractionConfig,
                        final ExecutorProvider executorProvider,
                        final TaskContextFactory taskContextFactory,
                        final PipelineScopeRunnable pipelineScopeRunnable,
                        final SecurityContext securityContext,
                        final MetaService metaService,
                        final PipelineStore pipelineStore,
                        final PipelineDataCache pipelineDataCache,
                        final Provider<ExtractionTaskHandler> handlerProvider,
                        final Provider<QueryInfoHolder> queryInfoHolderProvider,
                        final Provider<FieldListConsumerHolder> fieldListConsumerHolderProvider,
                        final QueryKey queryKey,
                        final RerankScoringFilterFactory rerankScoringFilterFactory) {
        this.fieldValueExtractorFactory = fieldValueExtractorFactory;
        this.extractionConfig = extractionConfig;
        this.executorProvider = executorProvider;
        this.taskContextFactory = taskContextFactory;
        this.pipelineScopeRunnable = pipelineScopeRunnable;
        this.securityContext = securityContext;
        this.metaService = metaService;
        this.pipelineStore = pipelineStore;
        this.pipelineDataCache = pipelineDataCache;
        this.handlerProvider = handlerProvider;
        this.queryInfoHolderProvider = queryInfoHolderProvider;
        this.fieldListConsumerHolderProvider = fieldListConsumerHolderProvider;
        this.queryKey = queryKey;
        this.rerankScoringFilterFactory = rerankScoringFilterFactory;

        // Create a queue to receive values and store them for asynchronous processing.
        streamEventMap = new StreamEventMap(extractionConfig.getMaxStreamEventMapSize());
        storedDataQueue = new StoredDataQueue(queryKey, extractionConfig.getMaxStoredDataQueueSize());
        receivers = new HashMap<>();
    }

    /// Makes the queue that a source gives the rows it finds to, from which they are extracted, if they are, and
    /// given to the coprocessors, for a source that searches its whole `where` exactly.
    ///
    /// @param coprocessors The coprocessors of the search.
    /// @param query        The query.
    /// @return The queue.
    public StoredDataQueue createStoredDataQueue(final Coprocessors coprocessors,
                                                 final Query query) {
        return createStoredDataQueue(coprocessors, query, query.getExpression(), null);
    }

    /// Makes the queue that a source gives the rows it finds to, from which they are extracted, if they are, and
    /// given to the coprocessors once Stroom has checked the parts of the `where` that the source only narrowed.
    ///
    /// @param coprocessors The coprocessors of the search.
    /// @param query        The query.
    /// @param where        The `where` that the source searched.
    /// @param plan         What the source searched exactly and what Stroom must check, or null if it searched the
    ///                     whole `where` exactly.
    /// @return The queue.
    public StoredDataQueue createStoredDataQueue(final Coprocessors coprocessors,
                                                 final Query query,
                                                 final ExpressionOperator where,
                                                 final IndexSearchPlan plan) {
        // Remember the datasource.
        this.dataSource = query.getDataSource();

        // We are going to do extraction or at least filter streams so add fields to the field index to do this.
        coprocessors.getFieldIndex().create(IndexConstants.STREAM_ID);
        coprocessors.getFieldIndex().create(IndexConstants.EVENT_ID);
        // Stroom's check of what the source only narrowed, whose fields are added to the field index, so are read or
        // extracted for each row.
        final Optional<WhereCheck> whereCheck = plan == null
                ? Optional.empty()
                : WhereCheck.create(
                        where,
                        plan::isChecked,
                        coprocessors.getFieldIndex(),
                        plan::fieldType,
                        coprocessors.getExpressionContext().getDateTimeSettings(),
                        new ExpressionPredicateFactory(),
                        ConditionErrors.where(coprocessors, where));
        checkedFields = whereCheck
                .map(check -> check.getFields()
                        .stream()
                        .map(field -> new CheckedField(field,
                                coprocessors.getFieldIndex().getPos(field),
                                plan.isStored(field)))
                        .toList())
                .orElse(List.of());
        final LeftOut leftOut = coprocessors.getLeftOut();
        coprocessors.forEachExtractionCoprocessor((docRef, coprocessorSet) -> {
            // We assume all coprocessors for the same extraction use the same field index map.
            // This is only the case at the moment as the CoprocessorsFactory creates field index maps this way.
            final FieldIndex fieldIndex = coprocessors.getFieldIndex();

            // Create a receiver that will send data to all coprocessors.
            final ValuesConsumer valuesConsumer;
            if (coprocessorSet.size() == 1) {
                valuesConsumer = coprocessorSet.iterator().next();
            } else {
                valuesConsumer = values ->
                        coprocessorSet.forEach(coprocessor ->
                                coprocessor.accept(values));
            }

            // Insert rerank scoring filter.
            final Optional<RerankScoringFilter> optionalRerankScoringFilter = rerankScoringFilterFactory.create(
                    query.getDataSource(),
                    query.getExpression(),
                    fieldIndex,
                    valuesConsumer,
                    coprocessors.getErrorConsumer());
            optionalRerankScoringFilter.ifPresent(rerankScoringFilterList::add);
            final ValuesConsumer scored = optionalRerankScoringFilter
                    .map(rerankScoringFilter -> (ValuesConsumer) rerankScoringFilter)
                    .orElse(valuesConsumer);
            // Only the rows that pass the check go on. A row that has no value of a field the check needs, as the
            // pipeline doesn't give it and the index doesn't store it, is kept as the index found it, and counted.
            final ValuesConsumer consumer = whereCheck
                    .map(check -> (ValuesConsumer) values -> {
                        final CheckedField missing = missing(values);
                        if (missing != null) {
                            if (leftOut != null) {
                                leftOut.add(NOT_CHECKED, missing.name());
                            }
                            scored.accept(values);
                        } else if (passes(check, values, checkedFields, leftOut, () -> exampleOf(values, fieldIndex))) {
                            scored.accept(values);
                        }
                    })
                    .orElse(scored);

            // Add the receiver.
            receivers.put(docRef, new Receiver(fieldIndex, consumer));
        });

        // Set the delay to use for extraction of each stream.
        streamEventMap.setExtractionDelayMs(getExtractionDelayMs());

        return storedDataQueue;
    }

    public CompletableFuture<Void> startMapping(final TaskContext parentContext,
                                                final Coprocessors coprocessors) {
        final Executor executor = executorProvider.get(STREAM_MAP_CREATOR_THREAD_POOL);
        final Runnable runnable = mapStreams(
                parentContext,
                storedDataQueue,
                receivers,
                coprocessors);
        return CompletableFuture.runAsync(runnable, executor);
    }

    private Runnable mapStreams(final TaskContext parentContext,
                                final StoredDataQueue storedDataQueue,
                                final Map<DocRef, Receiver> receivers,
                                final Coprocessors coprocessors) {
        // Create an object to make event lists from raw index data.
        final EventFactory eventFactory = new EventFactory(coprocessors.getFieldIndex());
        final ErrorConsumer errorConsumer = coprocessors.getErrorConsumer();

        return taskContextFactory.childContext(
                parentContext,
                "Extraction Task Mapper",
                TerminateHandlerFactory.NOOP_FACTORY,
                taskContext -> {
                    info(taskContext, () -> "Starting extraction task producer");
                    try {
                        boolean done = false;
                        while (!done) {
                            if (taskContext.isTerminated()) {
                                // We are terminating so terminate the queue.
                                storedDataQueue.terminate();
                                done = true;

                            } else {
                                // Poll for the next set of values.
                                // When we get null we are done.
                                final Val[] values = storedDataQueue.take();
                                if (values == null) {
                                    done = true;
                                } else {
                                    try {
                                        info(taskContext, () ->
                                                "Creating extraction tasks - stored data queue size: " +
                                                storedDataQueue.size() +
                                                " stream event map size: " +
                                                streamEventMap.size());

                                        // If we have some values then map them.
                                        SearchProgressLog.increment(queryKey,
                                                SearchPhase.EXTRACTION_DECORATOR_FACTORY_STORED_DATA_QUEUE_TAKE);
                                        final Event event = eventFactory.create(values);
                                        SearchProgressLog.increment(
                                                queryKey,
                                                SearchPhase.EXTRACTION_DECORATOR_FACTORY_STREAM_EVENT_MAP_PUT);
                                        streamEventMap.put(event);

                                    } catch (final RuntimeException | CompleteException e) {
                                        LOGGER.debug(e::getMessage, e);
                                        receivers.values().forEach(receiver ->
                                                errorConsumer.add(e));
                                    }
                                }
                            }
                        }
                    } catch (final RuntimeException e) {
                        LOGGER.error(e::getMessage, e);
                    } finally {
                        info(taskContext, () -> "Finished creating extraction tasks");
                        // We have finished mapping streams so mark the stream event map as complete.
                        LOGGER.debug(() -> "Completed stream mapping");
                        if (taskContext.isTerminated()) {
                            streamEventMap.terminate();
                        } else {
                            streamEventMap.complete();
                        }
                    }
                });
    }

    private void info(final TaskContext taskContext, final Supplier<String> messageSupplier) {
        taskContext.info(messageSupplier);
        LOGGER.debug(messageSupplier);
    }

    private long getExtractionDelayMs() {
        // Delay extraction if we are going to use one or more extraction pipelines.
        return receivers.keySet()
                .stream()
                .filter(Objects::nonNull)
                .findFirst()
                .map(docRef -> extractionConfig.getExtractionDelayMs())
                .orElse(0L);
    }

    @SuppressWarnings("unchecked")
    public CompletableFuture<Void> startExtraction(final TaskContext parentContext,
                                                   final LongAdder extractionCount,
                                                   final ErrorConsumer errorConsumer) {
        // Delay extraction if we are going to use one or more extraction pipelines.
        receivers.keySet().stream().filter(Objects::nonNull).findFirst().ifPresent(docRef -> {
            try {
                Thread.sleep(extractionConfig.getExtractionDelayMs());
            } catch (final InterruptedException e) {
                LOGGER.trace(e::getMessage, e);
                // Keep interrupting this thread.
                Thread.currentThread().interrupt();
            }
        });

        final Executor executor = executorProvider.get(EXTRACTION_THREAD_POOL);
        final int threadCount = extractionConfig.getMaxThreadsPerTask();
        final CompletableFuture<Void>[] futures = new CompletableFuture[threadCount];
        for (int i = 0; i < threadCount; i++) {
            futures[i] = CompletableFuture.runAsync(() ->
                    extractData(parentContext, queryKey, extractionCount, errorConsumer), executor);
        }

        // If we are not reranking then just deliver a completable future to cover extraction processes.
        if (rerankScoringFilterList.isEmpty()) {
            return CompletableFuture.allOf(futures);
        }

        // If we are doing rerank scoring then ensure a final scoring is done after completion.
        return CompletableFuture.runAsync(() -> {
            awaitThenCloseRerankScoringFilters(CompletableFuture.allOf(futures),
                    parentContext,
                    rerankScoringFilterList,
                    errorConsumer);
        }, executor);
    }

    /// Waits for extraction to finish, then closes the filters, which score and pass on their last
    /// rows. The filters are closed even if extraction failed, or those rows would be lost, but not
    /// if the search was stopped, as it needs no more scoring.
    ///
    /// @param extractions          Completes when every extraction thread has finished.
    /// @param parentContext        The search's task context, to tell whether it was stopped.
    /// @param rerankScoringFilters The filters to close.
    /// @param errorConsumer        Receives any failure closing them.
    static void awaitThenCloseRerankScoringFilters(final CompletableFuture<Void> extractions,
                                                   final TaskContext parentContext,
                                                   final List<RerankScoringFilter> rerankScoringFilters,
                                                   final ErrorConsumer errorConsumer) {
        try {
            extractions.join();
        } finally {
            if (!parentContext.isTerminated() && !Thread.currentThread().isInterrupted()) {
                closeRerankScoringFilters(rerankScoringFilters, errorConsumer);
            }
        }
    }

    /// Closes each filter, which scores its last batch of rows. Nothing waits on the outcome of the
    /// task that calls this, so a failure is reported to the user here, or they would never see it.
    /// A failure closing one filter does not stop the others being closed. A stopped search is not a
    /// failure, so it is passed on and no more filters are closed, as each would call the model.
    ///
    /// @param rerankScoringFilters The filters to close.
    /// @param errorConsumer        Receives any failure.
    static void closeRerankScoringFilters(final List<RerankScoringFilter> rerankScoringFilters,
                                          final ErrorConsumer errorConsumer) {
        for (final RerankScoringFilter rerankScoringFilter : rerankScoringFilters) {
            try {
                rerankScoringFilter.close();
            } catch (final TaskTerminatedException | UncheckedInterruptedException e) {
                throw e;
            } catch (final RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                LOGGER.debug(e::getMessage, e);
                errorConsumer.add(e);
            }
        }
    }

    private void extractData(final TaskContext parentContext,
                             final QueryKey queryKey,
                             final LongAdder extractionCount,
                             final ErrorConsumer errorConsumer) {
        try {
            final AtomicBoolean done = new AtomicBoolean(false);
            while (!done.get()) {
                if (parentContext.isTerminated()) {
                    // If we are terminating then just take until we get a complete exception.
                    streamEventMap.take();
                } else {
                    taskContextFactory.childContext(
                            parentContext,
                            "Extraction Task",
                            taskContext -> {
                                try {
                                    final EventSet eventSet = streamEventMap.take();
                                    if (eventSet != null) {
                                        SearchProgressLog.add(queryKey,
                                                SearchPhase.EXTRACTION_DECORATOR_FACTORY_STREAM_EVENT_MAP_TAKE,
                                                eventSet.size());

                                        securityContext.useAsRead(() ->
                                                extractEvents(taskContext,
                                                        eventSet.streamId(),
                                                        eventSet.events(),
                                                        extractionCount,
                                                        errorConsumer));
                                    }
                                } catch (final CompleteException e) {
                                    done.set(true);
                                    LOGGER.debug(() -> "Complete");
                                    LOGGER.trace(e::getMessage, e);
                                }
                            }).run();
                }
            }
        } catch (final CompleteException e) {
            LOGGER.debug(() -> "Complete");
            LOGGER.trace(e::getMessage, e);
        }
        LOGGER.debug("Completed extraction thread");
    }

    private void extractEvents(final TaskContext taskContext,
                               final long streamId,
                               final Set<Event> events,
                               final LongAdder extractionCount,
                               final ErrorConsumer errorConsumer) {
        SearchProgressLog.increment(queryKey, SearchPhase.EXTRACTION_DECORATOR_FACTORY_CREATE_TASKS);
        SearchProgressLog.add(queryKey, SearchPhase.EXTRACTION_DECORATOR_FACTORY_CREATE_TASKS_EVENTS, events.size());

        // Sort events if we are performing extraction.
        final long[] eventIds;
        if (receivers.size() > 1 ||
            (receivers.size() == 1 && receivers.keySet().iterator().next() != null)) {
            eventIds = events.stream().mapToLong(Event::getEventId).sorted().toArray();
        } else {
            eventIds = null;
        }

        if (!receivers.isEmpty() && !Thread.currentThread().isInterrupted()) {
            try {
                Meta meta = null;

                for (final Entry<DocRef, Receiver> entry : receivers.entrySet()) {
                    if (Thread.currentThread().isInterrupted()) {
                        LOGGER.debug("Interrupted, breaking out");
                        break;
                    }
                    final DocRef docRef = entry.getKey();
                    final Receiver receiver = entry.getValue();

                    if (docRef != null) {
                        SearchProgressLog.add(queryKey, SearchPhase.EXTRACTION_DECORATOR_FACTORY_CREATE_TASKS_DOCREF,
                                events.size());

                        // Get cached pipeline data.
                        final PipelineData pipelineData = getPipelineData(docRef);

                        // Execute the extraction within a fresh pipeline scope.
                        meta = pipelineScopeRunnable.scopeResult(() -> {
                            final ExtractionTaskHandler handler = handlerProvider.get();

                            // Get the index and index fields from the cache.
                            final FieldValueExtractor fieldValueExtractor =
                                    fieldValueExtractorFactory.create(dataSource, receiver.fieldIndex);
                            final StandardFieldListConsumer fieldListConsumer =
                                    new StandardFieldListConsumer(fieldValueExtractor,
                                            errorConsumer,
                                            fieldsWarnedOfManyValues);
                            fieldListConsumer.setQueryKey(queryKey);
                            fieldListConsumer.setFieldIndex(receiver.fieldIndex);
                            // A field that the pipeline doesn't give has the value the index stored, if it did.
                            final Map<Long, Val[]> storedValues = storedValues(events);
                            fieldListConsumer.setReceiver(values -> receiver.valuesConsumer.accept(
                                    withStored(values,
                                            storedOf(values, storedValues, receiver.fieldIndex),
                                            checkedFields)));
                            fieldListConsumerHolderProvider.get().setFieldListConsumer(fieldListConsumer);

                            final QueryInfoHolder queryInfoHolder = queryInfoHolderProvider.get();
                            queryInfoHolder.setQueryKey(queryKey);
                            queryInfoHolder.setFieldIndex(receiver.fieldIndex);

                            return handler.extract(
                                    taskContext,
                                    queryKey,
                                    streamId,
                                    eventIds,
                                    docRef,
                                    errorConsumer,
                                    pipelineData);
                        });

                        extractionCount.add(events.size());

                    } else {
                        // See if we can load the stream. We might get a StreamPermissionException if we aren't
                        // allowed to read from this stream.
                        if (meta == null) {
                            meta = metaService.getMeta(streamId);
                            if (meta == null) {
                                throw new DataException(
                                        "Unable to find data, could be due to lack of permissions");
                            }
                        }

                        SearchProgressLog.add(queryKey,
                                SearchPhase.EXTRACTION_DECORATOR_FACTORY_CREATE_TASKS_NO_DOCREF,
                                events.size());
                        taskContext.reset();
                        info(taskContext,
                                () -> "Transferring " + events.size() + " records from stream " + streamId);
                        // Pass raw values to coprocessors that are not requesting values to be extracted.
                        for (final Event event : events) {
                            if (Thread.currentThread().isInterrupted()) {
                                LOGGER.debug("Interrupted, breaking out");
                                break;
                            }
                            receiver.valuesConsumer.accept(
                                    withStored(event.getValues(), event.getValues(), checkedFields));
                            extractionCount.increment();
                        }
                    }
                }
            } catch (final DataException e) {
                LOGGER.debug(e::getMessage, e);
            } catch (final ExtractionException e) {
                // Something went wrong extracting data from this stream.
                errorConsumer.add(e);
            } catch (final RuntimeException e) {
                // Something went wrong extracting data from this stream.
                final ExtractionException extractionException =
                        new ExtractionException("Unable to extract data from stream source with id: " +
                                                streamId + " - " + e.getMessage(), e);
                errorConsumer.add(extractionException);
            }
        }
    }

    /// Tells whether a row passes the check. A row with a list of values of a field it checks, as a field that can
    /// have many values gives, passes if any of them does, as the index finds it, and one with too many to try is
    /// kept and counted.
    ///
    /// @param check         The check.
    /// @param values        The row.
    /// @param checkedFields The fields that the check reads, with their positions in the row.
    /// @param leftOut       Where a row kept unchecked is counted, or null for nowhere.
    /// @param example       Gives the row as an example of one kept unchecked.
    /// @return True if the row is kept.
    static boolean passes(final WhereCheck check,
                          final Val[] values,
                          final List<CheckedField> checkedFields,
                          final LeftOut leftOut,
                          final Supplier<String> example) {
        boolean lists = false;
        for (final CheckedField field : checkedFields) {
            lists |= values[field.pos()] instanceof ValList;
        }
        if (!lists) {
            return check.test(values);
        }
        final Map<String, List<Val>> byField = new HashMap<>();
        for (final CheckedField field : checkedFields) {
            final Val value = values[field.pos()];
            byField.put(field.name(), value instanceof final ValList list
                    ? list.getValues()
                    : Collections.singletonList(value));
        }
        final Outcome outcome = check.testAny(byField::get);
        if (outcome == Outcome.NOT_CHECKED && leftOut != null) {
            leftOut.add(WhereCheck.TOO_MANY_VALUES, example.get());
        }
        return outcome != Outcome.LEFT_OUT;
    }

    /// Names a row by its stream and event, as an example of a row kept unchecked.
    ///
    /// @param values     The row.
    /// @param fieldIndex The positions of the row's fields.
    /// @return The example, with null for an id the row doesn't have.
    static String exampleOf(final Val[] values, final FieldIndex fieldIndex) {
        return "Stream " + valueAt(values, fieldIndex.getPos(IndexConstants.STREAM_ID))
               + ", event " + valueAt(values, fieldIndex.getPos(IndexConstants.EVENT_ID));
    }

    private static Val valueAt(final Val[] values, final Integer pos) {
        return pos == null || pos >= values.length
                ? null
                : values[pos];
    }

    // The values that the index stored for each event, by its id, when Stroom checks a field, or null if it doesn't.
    private Map<Long, Val[]> storedValues(final Set<Event> events) {
        if (checkedFields.isEmpty()) {
            return null;
        }
        final Map<Long, Val[]> map = new HashMap<>();
        for (final Event event : events) {
            map.put(event.getEventId(), event.getValues());
        }
        return map;
    }

    /// Gives the values that the index stored for the event of an extracted row, found by its id.
    ///
    /// @param values       The extracted row.
    /// @param storedValues The values the index stored, by the id of each event, or null if not read.
    /// @param fieldIndex   The positions of the row's fields.
    /// @return The stored values, or null if the row has no id or the event isn't known, as when the pipeline
    /// doesn't give the id.
    static Val[] storedOf(final Val[] values, final Map<Long, Val[]> storedValues, final FieldIndex fieldIndex) {
        if (storedValues == null) {
            return null;
        }
        final Integer eventIdPos = fieldIndex.getPos(IndexConstants.EVENT_ID);
        final Val eventId = eventIdPos == null || eventIdPos >= values.length
                ? null
                : values[eventIdPos];
        return eventId != null && eventId.type().isNumber()
                ? storedValues.get(eventId.toLong())
                : null;
    }

    /// Gives each field that Stroom checks and that a row has no value of the value the index stored, and no value
    /// at all if the index stores the field and has none there. Where the stored values aren't known, a field the
    /// row has no value of stays missing, so that the row is kept unchecked and counted, and not left out.
    ///
    /// @param values        The row, which is changed.
    /// @param stored        The values the index stored for the row's event, or null if not known.
    /// @param checkedFields The fields that Stroom checks.
    /// @return The row.
    static Val[] withStored(final Val[] values, final Val[] stored, final List<CheckedField> checkedFields) {
        if (checkedFields.isEmpty() || stored == null) {
            return values;
        }
        for (final CheckedField field : checkedFields) {
            final int pos = field.pos();
            if (pos < values.length && values[pos] == null) {
                if (pos < stored.length && stored[pos] != null) {
                    values[pos] = stored[pos];
                } else if (field.stored()) {
                    values[pos] = ValNull.INSTANCE;
                }
            }
        }
        return values;
    }

    // The first field that Stroom checks that a row has no value of, or null if it has them all.
    private CheckedField missing(final Val[] values) {
        for (final CheckedField field : checkedFields) {
            if (field.pos() >= values.length || values[field.pos()] == null) {
                return field;
            }
        }
        return null;
    }

    private PipelineData getPipelineData(final DocRef pipelineRef) {
        return pipelineDataMap.computeIfAbsent(pipelineRef, ignored -> {
            // Check the pipelineRef is not our 'NULL SELECTION'
            if (DocRefUtil.isNullSelection(pipelineRef)) {
                throw new ExtractionException("Extraction is enabled, but no extraction pipeline is configured.");
            }

            // Get the translation that will be used to display results.
            final PipelineDoc pipelineDoc = securityContext.useAsReadResult(() ->
                    pipelineStore.readDocument(pipelineRef));
            if (pipelineDoc == null) {
                throw new ExtractionException("Unable to find result pipeline: " + pipelineRef);
            }

            // Create the parser.
            return pipelineDataCache.get(pipelineDoc);
        });
    }


    // --------------------------------------------------------------------------------


    private record Receiver(FieldIndex fieldIndex, ValuesConsumer valuesConsumer) {

    }


    // --------------------------------------------------------------------------------


    // A field that Stroom checks, its position in a row, and whether the index stores it.
    record CheckedField(String name, int pos, boolean stored) {

    }
}
