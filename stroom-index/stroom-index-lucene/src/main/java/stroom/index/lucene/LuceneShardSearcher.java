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

package stroom.index.lucene;

import stroom.ai.api.AiService;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.index.impl.IndexShardSearchConfig;
import stroom.index.impl.IndexShardWriter;
import stroom.index.impl.IndexShardWriterCache;
import stroom.index.lucene.SearchExpressionQueryBuilder.SearchExpressionQuery;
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

import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexableField;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.QueryVisitor;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.SearcherManager;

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

class LuceneShardSearcher implements stroom.index.impl.LuceneShardSearcher {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LuceneShardSearcher.class);

    public static final ThreadPool THREAD_POOL = new ThreadPoolImpl("Search Index Shard");

    private final IndexShardWriterCache indexShardWriterCache;
    private final IndexShardSearchConfig shardConfig;
    private final Executor executor;
    private final TaskContextFactory taskContextFactory;
    private final PathCreator pathCreator;
    private final FieldFactory fieldFactory;

    private final QueryKey queryKey;
    private final Query query;
    // The fields that this search has warned had more than one value where they can't, so it warns once of each.
    private final Set<String> fieldsWarnedOfManyValues = ConcurrentHashMap.newKeySet();
    private final ScoreMode scoreMode;

    LuceneShardSearcher(final IndexShardWriterCache indexShardWriterCache,
                        final IndexShardSearchConfig shardConfig,
                        final ExecutorProvider executorProvider,
                        final TaskContextFactory taskContextFactory,
                        final PathCreator pathCreator,
                        final DocRef indexDocRef,
                        final IndexFieldCache indexFieldCache,
                        final ExpressionOperator expression,
                        final WordListProvider dictionaryStore,
                        final DateTimeSettings dateTimeSettings,
                        final QueryKey queryKey,
                        final AiService aiService,
                        final FieldFactory fieldFactory) {
        this.queryKey = queryKey;
        this.indexShardWriterCache = indexShardWriterCache;
        this.shardConfig = shardConfig;
        this.executor = executorProvider.get(THREAD_POOL);
        this.taskContextFactory = taskContextFactory;
        this.pathCreator = pathCreator;
        this.fieldFactory = fieldFactory;

        final SearchExpressionQueryBuilder searchExpressionQueryBuilder = new SearchExpressionQueryBuilder(
                indexDocRef,
                indexFieldCache,
                dictionaryStore,
                dateTimeSettings,
                aiService)
                .maxVectorSimilarityChecks(shardConfig.getMaxVectorSimilarityChecks());
        final SearchExpressionQuery searchExpressionQuery = searchExpressionQueryBuilder.buildQuery(expression);
        query = searchExpressionQuery.getQuery();

        // Make sure the query was created successfully.
        if (query == null) {
            throw new SearchException("Failed to build Lucene query given expression");
        } else {
            LOGGER.debug(() -> "Lucene Query is " + query);
        }

        // A vector search must score its hits so the nearest neighbours can be found.
        scoreMode = hasKnnQuery(query)
                ? ScoreMode.TOP_SCORES
                : ScoreMode.COMPLETE_NO_SCORES;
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
                searchIndex(
                        taskContext,
                        indexShardSearcher.getIndexShard(),
                        indexShardSearcher.getSearcherManager(),
                        storedFields,
                        fieldsToLoad,
                        hitCount,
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
        if (optional.isPresent() && optional.get() instanceof final LuceneIndexShardWriter writer) {
            indexWriter = writer.getWriter();
        }

        return indexWriter;
    }

    /// Searches one index with the query and passes the stored values of each matching document to
    /// `valuesConsumer`. Any error, including one thrown while Lucene runs the query, is given to
    /// `errorConsumer` rather than being thrown.
    ///
    /// @param parentContext   The task context of the shard search.
    /// @param indexShard      The shard being searched, used for logging and progress.
    /// @param searcherManager Supplies the searcher for the index.
    /// @param storedFields    The fields to return, in the order the values are returned.
    ///                        An entry is `null` if that field is not stored.
    /// @param fieldsToLoad    The names of the stored fields to load.
    /// @param hitCount        Counts the hits across all shards.
    /// @param valuesConsumer  Receives the values of each matching document.
    /// @param errorConsumer   Receives any error.
    void searchIndex(final TaskContext parentContext,
                     final IndexShard indexShard,
                     final SearcherManager searcherManager,
                     final IndexField[] storedFields,
                     final Set<String> fieldsToLoad,
                     final LongAdder hitCount,
                     final ValuesConsumer valuesConsumer,
                     final ErrorConsumer errorConsumer) {
        SearchProgressLog.increment(queryKey, SearchPhase.INDEX_SHARD_SEARCH_TASK_HANDLER_SEARCH_SHARD);

        // If there is an error building the query then it will be null here.
        if (query != null) {
            final int maxDocIdQueueSize = shardConfig.getMaxDocIdQueueSize();
            LOGGER.debug(() -> "Creating docIdStore with size " + maxDocIdQueueSize);
            final DocIdQueue docIdQueue = new DocIdQueue(maxDocIdQueueSize);
            // Set once this thread stops reading the queue, before the searcher is released.
            final AtomicBoolean stopped = new AtomicBoolean();
            try {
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
                                            // Create a collector manager.
                                            final IndexShardHitCollectorManager manager =
                                                    new IndexShardHitCollectorManager(
                                                            taskContext,
                                                            queryKey,
                                                            indexShard,
                                                            query,
                                                            docIdQueue,
                                                            hitCount,
                                                            scoreMode);

                                            // Search.
                                            searcher.search(query, manager);

                                            LOGGER.debug("Shard search complete. {}, query term [{}]",
                                                    manager,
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
                                    getStoredData(storedFields,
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

    /// Tells whether the query holds a kNN vector query anywhere that is not negated. A search that
    /// does must score its hits, so the nearest neighbours can be found. A query may hold more than one,
    /// e.g. an OR of two vector terms.
    ///
    /// @param query The query to look in.
    /// @return `true` if the query holds a [KnnFloatVectorQuery].
    static boolean hasKnnQuery(final Query query) {
        final AtomicBoolean found = new AtomicBoolean();
        query.visit(new QueryVisitor() {
            @Override
            public void visitLeaf(final Query leaf) {
                if (leaf instanceof KnnFloatVectorQuery) {
                    found.set(true);
                }
            }
        });
        return found.get();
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
            final Document document = searcher.storedFields().document(docId, fieldsToLoad);

            for (int i = 0; i < storedFields.length; i++) {
                final IndexField storedField = storedFields[i];

                // If the field is null then it isn't stored.
                if (storedField != null) {
                    final IndexableField[] indexableFields = document.getFields(storedField.getFldName());

                    // If the field is not in fact stored then there are none here.
                    if (indexableFields.length > 0) {
                        try {
                            values[i] = storedValue(fieldFactory, storedField, indexableFields,
                                    fieldsWarnedOfManyValues, errorConsumer);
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

    /// Gives the value of a stored field of a document: a list of all its values if it can have many, or else its
    /// first, warning once of a field with more.
    ///
    /// @param fieldFactory    Reads each stored value.
    /// @param storedField     The field.
    /// @param indexableFields The document's stored values of the field, at least one.
    /// @param warnedFields    The fields already warned of, to which this one is added when it is warned of.
    /// @param errorConsumer   Where the warning goes, or null for nowhere.
    /// @return The value.
    static Val storedValue(final FieldFactory fieldFactory,
                           final IndexField storedField,
                           final IndexableField[] indexableFields,
                           final Set<String> warnedFields,
                           final ErrorConsumer errorConsumer) {
        if (!storedField.isManyValues()) {
            if (indexableFields.length > 1
                && errorConsumer != null
                && warnedFields.add(storedField.getFldName())) {
                errorConsumer.add(Severity.WARNING, () -> FieldValues.tooManyMessage(storedField.getFldName()));
            }
            return fieldFactory.convertValue(storedField, indexableFields[0]);
        }
        final List<Val> values = new ArrayList<>(indexableFields.length);
        for (final IndexableField indexableField : indexableFields) {
            values.add(fieldFactory.convertValue(storedField, indexableField));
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
