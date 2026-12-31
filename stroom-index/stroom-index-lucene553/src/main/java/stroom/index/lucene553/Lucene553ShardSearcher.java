/*
 * Copyright 2016 Crown Copyright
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

package stroom.index.lucene553;

import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.index.impl.IndexShardSearchConfig;
import stroom.index.impl.IndexShardWriter;
import stroom.index.impl.IndexShardWriterCache;
import stroom.index.impl.LuceneShardSearcher;
import stroom.index.lucene553.SearchExpressionQueryBuilder.SearchExpressionQuery;
import stroom.index.shared.IndexShard;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.QueryKey;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.SearchProgressLog;
import stroom.query.common.v2.SearchProgressLog.SearchPhase;
import stroom.query.language.functions.FieldValues;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.search.impl.SearchException;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskTerminatedException;
import stroom.task.api.TerminateHandlerFactory;
import stroom.task.api.ThreadPoolImpl;
import stroom.task.shared.ThreadPool;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.io.PathCreator;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.Severity;

import org.apache.lucene553.document.Document;
import org.apache.lucene553.index.IndexWriter;
import org.apache.lucene553.index.IndexableField;
import org.apache.lucene553.search.IndexSearcher;
import org.apache.lucene553.search.Query;
import org.apache.lucene553.search.SearcherManager;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

class Lucene553ShardSearcher implements LuceneShardSearcher {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(Lucene553ShardSearcher.class);

    public static final ThreadPool THREAD_POOL = new ThreadPoolImpl("Search Index Shard");

    private final IndexShardWriterCache indexShardWriterCache;
    private final IndexShardSearchConfig shardConfig;
    private final Executor executor;
    private final TaskContextFactory taskContextFactory;
    private final PathCreator pathCreator;

    private final QueryKey queryKey;
    private final Query query;
    // The fields that this search has warned had more than one value where they can't, so it warns once of each.
    private final Set<String> fieldsWarnedOfManyValues = ConcurrentHashMap.newKeySet();

    Lucene553ShardSearcher(final IndexShardWriterCache indexShardWriterCache,
                           final IndexShardSearchConfig shardConfig,
                           final ExecutorProvider executorProvider,
                           final TaskContextFactory taskContextFactory,
                           final PathCreator pathCreator,
                           final DocRef indexDocRef,
                           final IndexFieldCache indexFieldCache,
                           final ExpressionOperator expression,
                           final WordListProvider dictionaryStore,
                           final int maxBooleanClauseCount,
                           final DateTimeSettings dateTimeSettings,
                           final QueryKey queryKey) {
        this.queryKey = queryKey;
        this.indexShardWriterCache = indexShardWriterCache;
        this.shardConfig = shardConfig;
        this.executor = executorProvider.get(THREAD_POOL);
        this.taskContextFactory = taskContextFactory;
        this.pathCreator = pathCreator;

        final SearchExpressionQueryBuilder searchExpressionQueryBuilder = new SearchExpressionQueryBuilder(
                indexDocRef,
                indexFieldCache,
                dictionaryStore,
                maxBooleanClauseCount,
                dateTimeSettings);
        final SearchExpressionQuery searchExpressionQuery = searchExpressionQueryBuilder.buildQuery(expression);
        query = searchExpressionQuery.getQuery();

        // Make sure the query was created successfully.
        if (query == null) {
            throw new SearchException("Failed to build Lucene query given expression");
        } else {
            LOGGER.debug(() -> "Lucene Query is " + query);
        }
    }

    @Override
    public void searchShard(final TaskContext taskContext,
                            final IndexShard indexShard,
                            final IndexField[] storedFields,
                            final Set<String> fieldsToLoad,
                            final LongAdder hitCount,
                            final int shardNumber,
                            final int shardTotal,
                            final ValuesConsumer valuesConsumer,
                            final ErrorConsumer errorConsumer) {
        IndexShardSearcher indexShardSearcher = null;
        try {
            if (!taskContext.isTerminated()) {
                taskContext.reset();
                taskContext.info(() ->
                        "Searching shard " + shardNumber + " of " + shardTotal +
                                " (id=" + indexShard.getId() + ")", LOGGER);

                final IndexWriter indexWriter = getWriter(indexShard.getId());

                indexShardSearcher = new IndexShardSearcher(indexShard, indexWriter, pathCreator);

                // Start searching.
                searchShard(
                        taskContext,
                        storedFields,
                        fieldsToLoad,
                        hitCount,
                        indexShardSearcher,
                        valuesConsumer,
                        errorConsumer);
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            error(errorConsumer, e);

        } finally {
            if (indexShardSearcher != null) {
                taskContext.info(() -> "Closing searcher for index shard " + indexShard.getId(), LOGGER);
                indexShardSearcher.destroy();
            }
        }
    }

    private IndexWriter getWriter(final Long indexShardId) {
        IndexWriter indexWriter = null;

        // Load the current index shard.
        final Optional<IndexShardWriter> optional = indexShardWriterCache.getIfPresent(indexShardId);
        if (optional.isPresent() && optional.get() instanceof final Lucene553IndexShardWriter writer) {
            indexWriter = writer.getWriter();
        }

        return indexWriter;
    }

    private void searchShard(final TaskContext parentContext,
                             final IndexField[] storedFields,
                             final Set<String> fieldsToLoad,
                             final LongAdder hitCount,
                             final IndexShardSearcher indexShardSearcher,
                             final ValuesConsumer valuesConsumer,
                             final ErrorConsumer errorConsumer) {
        SearchProgressLog.increment(queryKey, SearchPhase.INDEX_SHARD_SEARCH_TASK_HANDLER_SEARCH_SHARD);

        // Get the index shard that this searcher uses.
        final IndexShard indexShard = indexShardSearcher.getIndexShard();

        // If there is an error building the query then it will be null here.
        if (query != null) {
            final int maxDocIdQueueSize = shardConfig.getMaxDocIdQueueSize();
            LOGGER.debug(() -> "Creating docIdStore with size " + maxDocIdQueueSize);
            final DocIdQueue docIdQueue = new DocIdQueue(maxDocIdQueueSize);
            // Set once this thread stops reading the queue, before the searcher is released.
            final AtomicBoolean stopped = new AtomicBoolean();
            try {
                final SearcherManager searcherManager = indexShardSearcher.getSearcherManager();
                final IndexSearcher searcher = searcherManager.acquire();
                try {
                    final Runnable runnable = taskContextFactory.childContext(
                            parentContext,
                            "Index Searcher",
                            TerminateHandlerFactory.NOOP_FACTORY,
                            taskContext -> {
                                try {
                                    LOGGER.logDurationIfDebugEnabled(() -> {
                                        try {
                                            // Create a collector.
                                            final IndexShardHitCollector collector = new IndexShardHitCollector(
                                                    taskContext,
                                                    queryKey,
                                                    indexShard,
                                                    query,
                                                    docIdQueue,
                                                    hitCount);

                                            searcher.search(query, collector);

                                            LOGGER.debug("Shard search complete. {}, query term [{}]",
                                                    collector,
                                                    query);

                                        } catch (final TaskTerminatedException e) {
                                            // Expected error on early completion.
                                            LOGGER.trace(e::getMessage, e);
                                            docIdQueue.terminate();
                                        } catch (final IOException | RuntimeException e) {
                                            if (stopped.get() || isInterruption(e)) {
                                                // The search was stopped, or the searcher was
                                                // released under it when this thread left early.
                                                LOGGER.debug(e::getMessage, e);
                                            } else {
                                                // Report the error, as nothing reads the outcome
                                                // of this async task.
                                                error(errorConsumer, e);
                                            }
                                        }
                                    }, () -> "searcher.search()");
                                } finally {
                                    docIdQueue.complete();
                                }
                            });
                    // Start searching async.
                    CompletableFuture.runAsync(runnable, executor);

                    // Start converting found docIds into stored data values
                    boolean done = false;
                    while (!done) {
                        // Uncomment this to slow searches down in dev
//                            ThreadUtil.sleepAtLeastIgnoreInterrupts(1_000);

                        if (parentContext.isTerminated()) {
                            // We are terminating so terminate the queue.
                            docIdQueue.terminate();
                            done = true;

                        } else {
                            // Take the next item.
                            // When we get null we are done.
                            final Integer docId = docIdQueue.take();
                            if (docId == null) {
                                done = true;
                            } else {
                                try {
                                    // If we have a doc id then retrieve the stored data for it.
                                    SearchProgressLog.increment(queryKey,
                                            SearchPhase.INDEX_SHARD_SEARCH_TASK_HANDLER_DOC_ID_STORE_TAKE);
                                    getStoredData(
                                            storedFields,
                                            fieldsToLoad,
                                            valuesConsumer,
                                            searcher,
                                            docId,
                                            errorConsumer);
                                } catch (final RuntimeException e) {
                                    error(errorConsumer, e);
                                }
                            }
                        }
                    }

                } finally {
                    // If we leave early, e.g. on interrupt, make sure the async search is not left
                    // waiting to put into a full queue.
                    stopped.set(true);
                    docIdQueue.terminate();
                    searcherManager.release(searcher);
                }
            } catch (final RuntimeException | IOException e) {
                error(errorConsumer, e);
            }
        }
    }

    /**
     * This method takes a list of document id's and extracts the stored fields
     * that are required for data display. In some cases such as batch search we
     * only want to get stream and event ids, in these cases no values are
     * retrieved, only stream and event ids.
     */
    private void getStoredData(final IndexField[] storedFields,
                               final Set<String> fieldsToLoad,
                               final ValuesConsumer valuesConsumer,
                               final IndexSearcher searcher,
                               final int docId,
                               final ErrorConsumer errorConsumer) {
        try {
            SearchProgressLog.increment(queryKey, SearchPhase.INDEX_SHARD_SEARCH_TASK_HANDLER_GET_STORED_DATA);
            final Val[] values = new Val[storedFields.length];
            final Document document = searcher.getIndexReader().document(docId, fieldsToLoad);

            for (int i = 0; i < storedFields.length; i++) {
                final IndexField storedField = storedFields[i];

                // If the field is null then it isn't stored.
                if (storedField != null) {
                    final IndexableField[] indexableFields = document.getFields(storedField.getFldName());

                    // If the field is not in fact stored then there are none here.
                    if (indexableFields.length > 0) {
                        try {
                            values[i] = storedValue(storedField, indexableFields, errorConsumer);
                        } catch (final RuntimeException e) {
                            error(errorConsumer, e);
                        }
                    }
                }
            }

            valuesConsumer.accept(Val.of(values));
        } catch (final UncheckedInterruptedException e) {
            throw e;
        } catch (final IOException | RuntimeException e) {
            error(errorConsumer, e);
        }
    }

    // The value of a stored field: a list of all its values if it can have many, or else its first, warning once of a
    // field with more.
    private Val storedValue(final IndexField storedField,
                            final IndexableField[] indexableFields,
                            final ErrorConsumer errorConsumer) {
        if (!storedField.isManyValues()) {
            if (indexableFields.length > 1
                && errorConsumer != null
                && fieldsWarnedOfManyValues.add(storedField.getFldName())) {
                errorConsumer.add(Severity.WARNING, () -> FieldValues.tooManyMessage(storedField.getFldName()));
            }
            return FieldFactory.convertValue(storedField, indexableFields[0]);
        }
        final List<Val> values = new ArrayList<>(indexableFields.length);
        for (final IndexableField indexableField : indexableFields) {
            values.add(FieldFactory.convertValue(storedField, indexableField));
        }
        return FieldValues.of(values, true);
    }

    /// @return `true` if the thread was interrupted, or the exception was caused by an interruption,
    /// as happens when a search is stopped.
    private static boolean isInterruption(final Throwable throwable) {
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        Throwable cause = throwable;
        while (cause != null) {
            if (cause instanceof InterruptedException
                || cause instanceof InterruptedIOException
                || cause instanceof ClosedByInterruptException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private void error(final ErrorConsumer errorConsumer,
                       final Throwable t) {
        if (!(t instanceof UncheckedInterruptedException)) {
            if (errorConsumer == null) {
                LOGGER.error(t::getMessage, t);
            } else {
                errorConsumer.add(t);
            }
        }
    }
}
