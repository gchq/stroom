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

package stroom.search.impl;

import stroom.docref.DocRef;
import stroom.index.impl.IndexShardDao;
import stroom.index.impl.IndexShardSearchConfig;
import stroom.index.impl.IndexStore;
import stroom.index.impl.LuceneProviderFactory;
import stroom.index.impl.LuceneShardSearcher;
import stroom.index.shared.IndexShard;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneIndexField;
import stroom.index.shared.LuceneVersion;
import stroom.index.shared.LuceneVersionUtil;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.SearchProgressLog;
import stroom.query.common.v2.SearchProgressLog.SearchPhase;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.FieldValues;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.search.extraction.StoredDataQueue;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskTerminatedException;
import stroom.task.api.TerminateHandlerFactory;
import stroom.task.api.ThreadPoolImpl;
import stroom.task.shared.ThreadPool;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

public class LuceneSearcher {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LuceneSearcher.class);
    private static final long BUILD_WAIT_SECONDS = 1;
    static final String INTERRUPTED_MESSAGE = "Index shard search was interrupted, so some shards were not searched";

    public static final ThreadPool INDEX_SHARD_SEARCH_THREAD_POOL = new ThreadPoolImpl("Search Index Shard");

    private final IndexStore indexStore;
    private final ExecutorProvider executorProvider;
    private final IndexShardSearchConfig indexShardSearchConfig;
    private final IndexShardDao indexShardDao;
    private final LuceneProviderFactory luceneProviderFactory;
    private final IndexFieldCache indexFieldCache;
    private final TaskContextFactory taskContextFactory;


    // The build of one searcher per Lucene version, giving empty if the query failed to build, so a
    // query is only built, and a failure only reported, once.
    private final Map<LuceneVersion, FutureTask<Optional<LuceneShardSearcher>>> searcherMap =
            new ConcurrentHashMap<>();

    @Inject
    LuceneSearcher(final IndexStore indexStore,
                   final ExecutorProvider executorProvider,
                   final IndexShardSearchConfig indexShardSearchConfig,
                   final IndexShardDao indexShardDao,
                   final LuceneProviderFactory luceneProviderFactory,
                   final IndexFieldCache indexFieldCache,
                   final TaskContextFactory taskContextFactory) {
        this.indexStore = indexStore;
        this.executorProvider = executorProvider;
        this.indexShardSearchConfig = indexShardSearchConfig;
        this.indexShardDao = indexShardDao;
        this.luceneProviderFactory = luceneProviderFactory;
        this.indexFieldCache = indexFieldCache;
        this.taskContextFactory = taskContextFactory;
    }

    /// Makes the plan of what an index searches exactly, what it narrows, and what it leaves to Stroom's check.
    ///
    /// @param indexDocRef The index.
    /// @return The plan.
    public IndexSearchPlan createSearchPlan(final DocRef indexDocRef) {
        return luceneProviderFactory
                .get(LuceneVersionUtil.CURRENT_LUCENE_VERSION)
                .createSearchPlan(indexDocRef, indexFieldCache);
    }

    @SuppressWarnings("unchecked")
    public CompletableFuture<Void> search(final NodeSearchTask task,
                                          final ExpressionOperator expression,
                                          final FieldIndex fieldIndex,
                                          final TaskContext parentContext,
                                          final LongAdder hitCount,
                                          final StoredDataQueue storedDataQueue,
                                          final ErrorConsumer errorConsumer) {
        SearchProgressLog.increment(task.getKey(), SearchPhase.INDEX_SHARD_SEARCH_FACTORY_SEARCH);

        // Reload the index.
        final LuceneIndexDoc index = indexStore.readDocument(task.getQuery().getDataSource());

        // Make sure we have a search index.
        if (index == null) {
            throw new SearchException("Search index has not been set");
        }

        final IndexField[] storedFields = new IndexField[fieldIndex.size()];
        final Set<String> fieldsToLoad = new HashSet<>();
        for (int i = 0; i < storedFields.length; i++) {
            final String fieldName = fieldIndex.getField(i);
            if (fieldName != null) {
                final IndexField indexField = indexFieldCache.get(task.getQuery().getDataSource(), fieldName);
                if (indexField != null && indexField.isStored()) {
                    storedFields[i] = withManyValuesOf(fieldIndex, indexField);
                    fieldsToLoad.add(indexField.getFldName());
                }
            }
        }

        // Get the stored fields that search is hoping to use.
        if (storedFields.length == 0) {
            throw new SearchException("No stored fields have been requested");
        }

        final int threadCount = indexShardSearchConfig.getMaxThreadsPerTask();
        final CompletableFuture<Void>[] futures = new CompletableFuture[threadCount];
        final Executor executor = executorProvider.get(INDEX_SHARD_SEARCH_THREAD_POOL);

        if (!task.getShards().isEmpty()) {
//            final IndexShardQueryFactory queryFactory = createIndexShardQueryFactory(
//                    task, expression, indexFieldsMap, errorConsumer);

            // Create a queue of shards to search.
            final ShardIdQueue shardIdQueue = new ShardIdQueue(task.getShards());
            final AtomicInteger shardNo = new AtomicInteger();
            for (int i = 0; i < threadCount; i++) {
                futures[i] = CompletableFuture.runAsync(() -> taskContextFactory
                        .childContext(parentContext,
                                "Search Index Shard",
                                TerminateHandlerFactory.NOOP_FACTORY,
                                taskContext -> {
                                    boolean complete = false;
                                    // Stop if the thread was interrupted, as then every other shard
                                    // would fail the same way. A shard search that is interrupted
                                    // may return normally with the flag set.
                                    while (!complete
                                           && !taskContext.isTerminated()
                                           && !Thread.currentThread().isInterrupted()) {
                                        try {
                                            taskContext.reset();
                                            taskContext.info(() -> "Waiting for index shard...");
                                            final Long shardId = shardIdQueue.next();
                                            if (shardId != null) {
                                                final Optional<IndexShard> optionalIndexShard = indexShardDao.fetch(
                                                        shardId);
                                                if (optionalIndexShard.isEmpty()) {
                                                    throw new SearchException("Unable to find index shard with id = " +
                                                            shardId);
                                                }

                                                final IndexShard indexShard = optionalIndexShard.get();
                                                final LuceneVersion luceneVersion = LuceneVersionUtil
                                                        .getLuceneVersion(indexShard.getIndexVersion());
                                                final Optional<LuceneShardSearcher> optionalSearcher =
                                                        getShardSearcher(
                                                                luceneVersion,
                                                                task,
                                                                expression,
                                                                taskContext,
                                                                errorConsumer);

                                                // If the query failed to build then the error has
                                                // already been reported, so skip the shard.
                                                if (optionalSearcher.isEmpty()) {
                                                    continue;
                                                }

                                                optionalSearcher.get().searchShard(
                                                        taskContext,
                                                        indexShard,
                                                        storedFields,
                                                        fieldsToLoad,
                                                        hitCount,
                                                        shardNo.incrementAndGet(),
                                                        task.getShards().size(),
                                                        storedDataQueue,
                                                        errorConsumer);
                                            } else {
                                                complete = true;
                                            }
                                        } catch (final TaskTerminatedException
                                                       | UncheckedInterruptedException e) {
                                            // Building the query can also be interrupted without a stop.
                                            if (!taskContext.isTerminated()) {
                                                errorConsumer.add(() -> INTERRUPTED_MESSAGE);
                                            }
                                            throw e;
                                        } catch (final RuntimeException e) {
                                            // Report the error, as nothing reads the outcome of this
                                            // async task, and go on to the next shard.
                                            LOGGER.error(e::getMessage, e);
                                            errorConsumer.add(e);
                                        }
                                    }
                                    // An interruption that is not a stop leaves shards unsearched,
                                    // so the results are not complete.
                                    if (!complete && !taskContext.isTerminated()) {
                                        errorConsumer.add(() -> INTERRUPTED_MESSAGE);
                                    }
                                }).run(), executor);
            }
        }

        // When we complete the index shard search tell the stored data queue we are complete.
        return CompletableFuture.allOf(futures).whenCompleteAsync((r, t) ->
                taskContextFactory.childContext(parentContext,
                        "Search Index Shard",
                        TerminateHandlerFactory.NOOP_FACTORY,
                        taskContext -> {
                            taskContext.info(() -> "Complete stored data queue");
                            LOGGER.debug("Complete stored data queue");
                            storedDataQueue.complete();
                        }).run(), executor);
    }

    /// Gives a stored field as having many values or not as the query's field index says. The query's expressions
    /// were checked against its types, which can be newer than the field kept in the field cache, so where they
    /// differ, the field index's types win.
    ///
    /// @param fieldIndex The field index of the query.
    /// @param indexField The field, as the field cache has it.
    /// @return The field, or a copy of it with the field index's idea of whether it has many values.
    static IndexField withManyValuesOf(final FieldIndex fieldIndex, final IndexField indexField) {
        final boolean manyValues = FieldValues.isManyValues(fieldIndex,
                indexField.getFldName(),
                indexField.isManyValues());
        return manyValues == indexField.isManyValues()
                ? indexField
                : LuceneIndexField.fromIndexField(indexField).copy().manyValues(manyValues).build();
    }

    /// Gets the searcher for a Lucene version, building it on this thread if no other thread has
    /// started to. Building can take a while, as vector terms call the embedding model, so a thread
    /// that waits for another's build checks every second whether the search has been stopped.
    ///
    /// @return The searcher, or empty if the query failed to build, which has been reported.
    /// @throws TaskTerminatedException if the search was stopped, here or while building.
    Optional<LuceneShardSearcher> getShardSearcher(final LuceneVersion luceneVersion,
                                                   final NodeSearchTask task,
                                                   final ExpressionOperator expression,
                                                   final TaskContext taskContext,
                                                   final ErrorConsumer errorConsumer) {
        final FutureTask<Optional<LuceneShardSearcher>> newBuild = new FutureTask<>(() ->
                createShardSearcher(luceneVersion, task, expression, errorConsumer));
        final FutureTask<Optional<LuceneShardSearcher>> existingBuild =
                searcherMap.putIfAbsent(luceneVersion, newBuild);
        final FutureTask<Optional<LuceneShardSearcher>> build;
        if (existingBuild == null) {
            build = newBuild;
            build.run();
        } else {
            build = existingBuild;
        }

        while (true) {
            try {
                return build.get(BUILD_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (final TimeoutException e) {
                if (taskContext.isTerminated()) {
                    throw new TaskTerminatedException();
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new UncheckedInterruptedException(e);
            } catch (final ExecutionException e) {
                // A build fails like this when it was stopped, or on an Error such as a
                // StackOverflowError from a very deep expression; other failures give empty.
                if (e.getCause() instanceof final RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new RuntimeException(e.getCause());
            }
        }
    }

    private Optional<LuceneShardSearcher> createShardSearcher(final LuceneVersion luceneVersion,
                                                              final NodeSearchTask task,
                                                              final ExpressionOperator expression,
                                                              final ErrorConsumer errorConsumer) {
        try {
            final LuceneShardSearcher luceneShardSearcher = luceneProviderFactory.get(luceneVersion)
                    .createLuceneShardSearcher(
                            task.getQuery().getDataSource(),
                            indexFieldCache,
                            expression,
                            task.getDateTimeSettings(),
                            task.getKey());
            return Optional.of(luceneShardSearcher);
        } catch (final TaskTerminatedException | UncheckedInterruptedException e) {
            // The search was stopped, which is not an error.
            throw e;
        } catch (final SearchException e) {
            // A query the user can correct, such as a refused vector term.
            LOGGER.debug(e::getMessage, e);
            errorConsumer.add(e);
            return Optional.empty();
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
            errorConsumer.add(e);
            return Optional.empty();
        }
    }
}
