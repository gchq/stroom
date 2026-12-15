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

package stroom.index.impl;

import stroom.cache.api.CacheManager;
import stroom.cache.api.StroomCache;
import stroom.docref.DocRef;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneVersion;
import stroom.index.shared.LuceneVersionUtil;
import stroom.node.api.NodeInfo;
import stroom.security.api.SecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TerminateHandlerFactory;
import stroom.task.api.ThreadPoolImpl;
import stroom.task.shared.ThreadPool;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.io.PathCreator;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Singleton
public class IndexShardWriterCacheImpl implements IndexShardWriterCache {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardWriterCacheImpl.class);

    private static final ThreadPool THREAD_POOL = new ThreadPoolImpl("Index Shard Writer Cache", 3);
    // The most closed shards to remove replaced commits from in one run.
    private static final int PRUNE_BATCH_SIZE = 100;

    private final NodeInfo nodeInfo;
    private final LuceneIndexDocCache luceneIndexDocCache;
    private final IndexShardDao indexShardDao;
    private final StroomCache<Long, IndexShardWriter> cache;
    private final Map<Long, IndexShardWriter> openShards = new ConcurrentHashMap<>();
    // The shards with a flush that flushAll() started and that has not ended yet.
    private final Set<Long> flushingShardIds = ConcurrentHashMap.newKeySet();
    private final Provider<IndexWriterConfig> indexWriterConfigProvider;
    private final Executor executor;
    private final TaskContextFactory taskContextFactory;
    private final SecurityContext securityContext;
    private final PathCreator pathCreator;
    private final Provider<LuceneProviderFactory> luceneProviderFactoryProvider;

    @Inject
    public IndexShardWriterCacheImpl(final NodeInfo nodeInfo,
                                     final Provider<IndexWriterConfig> indexWriterConfigProvider,
                                     final LuceneIndexDocCache luceneIndexDocCache,
                                     final IndexShardDao indexShardDao,
                                     final ExecutorProvider executorProvider,
                                     final TaskContextFactory taskContextFactory,
                                     final SecurityContext securityContext,
                                     final PathCreator pathCreator,
                                     final Provider<LuceneProviderFactory> luceneProviderFactoryProvider,
                                     final CacheManager cacheManager) {
        this.nodeInfo = nodeInfo;
        this.indexWriterConfigProvider = indexWriterConfigProvider;
        this.luceneIndexDocCache = luceneIndexDocCache;
        this.indexShardDao = indexShardDao;
        this.executor = executorProvider.get(THREAD_POOL);
        this.taskContextFactory = taskContextFactory;
        this.securityContext = securityContext;
        this.pathCreator = pathCreator;
        this.luceneProviderFactoryProvider = luceneProviderFactoryProvider;

        cache = cacheManager.create(
                "Index Shard Writer Cache",
                () -> indexWriterConfigProvider.get().getIndexShardWriterCache(),
                (k, v) -> close(k, executor));

    }

    @Override
    public Optional<IndexShardWriter> getIfPresent(final long indexShardId) {
        return cache.getIfPresent(indexShardId);
    }

    @Override
    public IndexShardWriter getOrOpenWriter(final long indexShardId) {
        return cache.get(indexShardId, this::open);
    }

    /**
     * @param indexShardId The id of the index shard.
     * @return A writer for the index shard.
     */
    private IndexShardWriter open(final long indexShardId) {
        final AtomicReference<RuntimeException> failure = new AtomicReference<>();
        final IndexShardWriter writer = openShards.compute(indexShardId, (k, v) -> {
            if (v != null) {
                closeWriter(v);
            }
            try {
                return openWriter(indexShardId);
            } catch (final RuntimeException e) {
                // The old writer has been closed, so it must not stay in the map to be closed again later.
                failure.set(e);
                return null;
            }
        });
        if (failure.get() != null) {
            throw failure.get();
        }
        return writer;
    }

    private IndexShardWriter openWriter(final long indexShardId) {
        LOGGER.debug(() -> "Opening " + indexShardId);

        return securityContext.asProcessingUserResult(() -> {
            final Optional<IndexShard> optional = indexShardDao.fetch(indexShardId);
            if (optional.isEmpty()) {
                throw new IndexException("Unable to find index shard with id = " + indexShardId);
            }

            // Get the index fields.
            final IndexShard indexShard = optional.get();
            final LuceneIndexDoc luceneIndexDoc = luceneIndexDocCache.get(new DocRef(LuceneIndexDoc.TYPE,
                    indexShard.getIndexUuid()));

            // Mark the index shard as opening.
            final boolean isNew = IndexShardStatus.NEW.equals(indexShard.getStatus());
            try {
                if (!indexShardDao.setStatus(indexShardId, IndexShardStatus.OPENING)) {
                    throw new IndexException("Unable to set index shard status to OPENING");
                }

                final LuceneVersion luceneVersion = LuceneVersionUtil
                        .getLuceneVersion(indexShard.getIndexVersion());
                final LuceneProvider luceneProvider = luceneProviderFactoryProvider.get().get(luceneVersion);
                final IndexShardWriter writer = luceneProvider.createIndexShardWriter(
                        indexShard,
                        luceneIndexDoc.getMaxDocsPerShard());

                // We have opened the index so update the DB object.
                if (indexShardDao.setStatus(indexShardId, IndexShardStatus.OPEN)) {
                    // Output some debug.
                    LOGGER.debug(() ->
                            "Opened " + indexShardId + " in " +
                            (System.currentTimeMillis() - writer.getCreationTime()) + "ms");
                }

                return writer;

            } catch (final RuntimeException e) {
                if (isNew) {
                    try {
                        // If this was a new shard then delete it immediately.
                        LOGGER.error(() -> "Deleting new index shard because (" + e + ")", e);
                        indexShardDao.logicalDelete(indexShardId);
                    } catch (final RuntimeException e2) {
                        LOGGER.error(() -> "Unable to delete new index shard (" + e2.getMessage() + ")", e2);
                    }

                } else {
                    try {
                        // Something went wrong so set the shard state back to closed.
                        LOGGER.error(() -> "Error opening index shard " + indexShardId, e);
                        indexShardDao.reset(indexShardId);
                    } catch (final RuntimeException e2) {
                        LOGGER.error(() -> "Unable to reset index shard (" + e2.getMessage() + ")", e2);
                    }
                }

                throw e;
            }
        });
    }

    private void closeWriter(final IndexShardWriter indexShardWriter) {
        final long indexShardId = indexShardWriter.getIndexShardId();
        securityContext.asProcessingUser(() -> {
            try {
                try {
                    LOGGER.debug(() ->
                            "Closing " + indexShardId);
                    LOGGER.trace(() ->
                            "Closing " + indexShardId);

                    // Set the status of the shard to closing so it won't be used again immediately when removed
                    // from the map.
                    indexShardDao.setStatus(indexShardId, IndexShardStatus.CLOSING);

                    // Close the shard.
                    indexShardWriter.close();

                } finally {
                    // Update the shard status.
                    indexShardDao.reset(indexShardId, getPruneCommitsDelayMs(indexShardWriter));
                }
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
            }
        });
    }

    // A writer that closes while still keeping commits it has replaced leaves them in the shard. They must
    // stay for as long as a reader on another node might be using them, after which they can be removed.
    private Long getPruneCommitsDelayMs(final IndexShardWriter indexShardWriter) {
        return indexShardWriter.hasReplacedCommits()
                ? indexWriterConfigProvider.get().getReplacedCommitRetention().toMillis()
                : null;
    }

    /// Removes the replaced commits left in the closed shards this node owns on shared volumes once they
    /// have been kept for long enough. A closed shard has no writer to remove them, and a full shard may
    /// never have one again, so without this their files would stay on disk for good.
    void pruneReplacedCommits() {
        securityContext.asProcessingUser(() -> {
            try {
                for (final IndexShard indexShard : indexShardDao.findShardsWithCommitsToPrune(
                        nodeInfo.getThisNodeName(), PRUNE_BATCH_SIZE)) {
                    if (Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    pruneReplacedCommits(indexShard);
                }
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
            }
        });
    }

    private void pruneReplacedCommits(final IndexShard indexShard) {
        final long indexShardId = indexShard.getId();
        // Under the same lock as opening and closing a writer for the shard.
        openShards.compute(indexShardId, (k, openWriter) -> {
            // Not if the shard has been opened or deleted since it was found. A writer that has it open will
            // see to its own commits.
            if (openWriter == null && indexShardDao.setStatus(indexShardId, IndexShardStatus.OPENING)) {
                Long pruneCommitsDelayMs = null;
                try {
                    final LuceneIndexDoc luceneIndexDoc = luceneIndexDocCache.get(
                            new DocRef(LuceneIndexDoc.TYPE, indexShard.getIndexUuid()));
                    final LuceneVersion luceneVersion = LuceneVersionUtil
                            .getLuceneVersion(indexShard.getIndexVersion());
                    final IndexShardWriter writer = luceneProviderFactoryProvider.get()
                            .get(luceneVersion)
                            .createIndexShardWriter(indexShard, luceneIndexDoc.getMaxDocsPerShard());
                    try {
                        writer.pruneReplacedCommits();
                    } finally {
                        writer.close();
                        pruneCommitsDelayMs = getPruneCommitsDelayMs(writer);
                    }
                    if (pruneCommitsDelayMs == null) {
                        indexShardDao.clearPruneCommitsTime(indexShardId);
                    }
                    LOGGER.debug(() -> "Pruned replaced commits of index shard " + indexShardId);
                } catch (final RuntimeException e) {
                    LOGGER.error(() -> "Error pruning replaced commits of index shard " + indexShardId, e);
                    // Try again later rather than on every run, so that a shard that can't be pruned
                    // does not hold up the others.
                    pruneCommitsDelayMs = indexWriterConfigProvider.get().getReplacedCommitRetention().toMillis();
                } finally {
                    indexShardDao.reset(indexShardId, pruneCommitsDelayMs);
                }
            }
            return openWriter;
        });
    }

    @Override
    public void flush(final long indexShardId) {
        final Optional<IndexShardWriter> optional = cache.getIfPresent(indexShardId);
        optional.ifPresent(indexShardWriter -> {
            LOGGER.debug(() -> "Flush index shard " + indexShardId);
            indexShardWriter.flush();
        });
    }

    /// This is called by the lifecycle service and will call flush on all open writers.
    /// It waits for the flushes no longer than [IndexWriterConfig#getFlushTimeout()].
    @Override
    public void flushAll() {
        LOGGER.logDurationIfDebugEnabled(() -> {
            final Set<Long> openWritersIdSet = new HashSet<>(cache.keySet());
            if (!openWritersIdSet.isEmpty()) {
                // The shards this run is waiting on, removed as each flush ends, however it ends.
                final Set<Long> pendingShardIds = ConcurrentHashMap.newKeySet();
                final CountDownLatch countDownLatch = new CountDownLatch(openWritersIdSet.size());
                openWritersIdSet.forEach(indexShardId -> {
                    if (!flushingShardIds.add(indexShardId)) {
                        // A flush from an earlier run has not finished, so don't queue another behind it.
                        LOGGER.warn("Not flushing index shard {} as an earlier flush of it has not finished",
                                indexShardId);
                        countDownLatch.countDown();
                    } else {
                        pendingShardIds.add(indexShardId);
                        final Runnable onFlushEnd = () -> {
                            flushingShardIds.remove(indexShardId);
                            pendingShardIds.remove(indexShardId);
                            countDownLatch.countDown();
                        };
                        try {
                            flush(indexShardId, executor).whenComplete((result, throwable) -> {
                                if (throwable != null) {
                                    LOGGER.error(throwable::getMessage, throwable);
                                }
                                onFlushEnd.run();
                            });
                        } catch (final RuntimeException e) {
                            LOGGER.error(e::getMessage, e);
                            onFlushEnd.run();
                        }
                    }
                });
                awaitFlushes(countDownLatch, pendingShardIds);
            }
        }, "flushAll()");
    }

    private void awaitFlushes(final CountDownLatch countDownLatch,
                              final Set<Long> pendingShardIds) {
        final StroomDuration flushTimeout = NullSafe.getOrElse(
                indexWriterConfigProvider.get(),
                IndexWriterConfig::getFlushTimeout,
                StroomDuration.ZERO);
        try {
            // Zero or negative means wait without limit.
            if (flushTimeout.isZero() || flushTimeout.getDuration().isNegative()) {
                countDownLatch.await();
            } else if (!countDownLatch.await(toNanosCapped(flushTimeout), TimeUnit.NANOSECONDS)) {
                // The flushes carry on, so nothing is lost, and a commit of a large shard can be slow.
                LOGGER.warn(() -> LogUtil.message(
                        "Gave up waiting for index shard(s) {} to flush after {}. These flushes are still " +
                        "running or queued, and later flushes of these shards are skipped until they finish. " +
                        "Configure this with property stroom.index.writer.flushTimeout",
                        pendingShardIds.stream().sorted().toList(),
                        flushTimeout));
            }
        } catch (final InterruptedException e) {
            LOGGER.trace(e::getMessage, e);
            // Continue to interrupt this thread.
            Thread.currentThread().interrupt();
        }
    }

    /// Whether a flush of the shard started by {@link #flushAll()} has not ended yet.
    ///
    /// @param indexShardId The id of the index shard.
    /// @return True if the shard has a flush that is running or queued.
    boolean isFlushing(final long indexShardId) {
        return flushingShardIds.contains(indexShardId);
    }

    /**
     * This is called by the lifecycle service and remove writers that are past their TTL, TTI or LRU
     * items that exceed the capacity.
     */
    @Override
    public void sweep() {
        LOGGER.logDurationIfDebugEnabled(
                cache::evictExpiredElements,
                "sweep()");
        LOGGER.logDurationIfDebugEnabled(
                (Runnable) this::pruneReplacedCommits,
                "pruneReplacedCommits()");
    }

    @Override
    public void close(final IndexShardWriter indexShardWriter) {
        cache.invalidate(indexShardWriter.getIndexShardId());
        cache.evictExpiredElements();
    }

    @Override
    public void delete(final long indexShardId) {
        indexShardDao.logicalDelete(indexShardId);
        LOGGER.debug(() -> "Deleted " + indexShardId);
        cache.invalidate(indexShardId);
        cache.evictExpiredElements();
    }

    private CompletableFuture<Void> flush(final long indexShardId,
                                          final Executor executor) {
        return securityContext.asProcessingUserResult(() -> {
            final Runnable runnable = taskContextFactory.context(
                    "Flushing writer",
                    TerminateHandlerFactory.NOOP_FACTORY,
                    taskContext -> cache.getIfPresent(indexShardId).ifPresent(indexShardWriter -> {
                        try {
                            taskContext.info(() ->
                                    "Flushing writer for index shard " + indexShardWriter);

                            // Flush the shard.
                            indexShardWriter.flush();
                        } catch (final RuntimeException e) {
                            LOGGER.error(e::getMessage, e);
                        }
                    }));
            return CompletableFuture
                    .runAsync(runnable, executor);
        });
    }

    private void close(final long indexShardId,
                       final Executor executor) {
        securityContext.asProcessingUser(() -> {
            try {
                // Close the shard.
                final Runnable supplier = taskContextFactory.context(
                        "Closing writer",
                        TerminateHandlerFactory.NOOP_FACTORY,
                        taskContext -> {
                            taskContext.info(() -> "Closing writer for index shard " +
                                                   indexShardId);
                            openShards.compute(indexShardId, (k, v) -> {
                                if (v != null) {
                                    closeWriter(v);
                                }
                                return null;
                            });
                        });
                CompletableFuture
                        .runAsync(
                                supplier,
                                executor)
                        .whenComplete((r, t) -> {
                            if (t != null) {
                                LOGGER.error(t::getMessage, t);
                            }
                        });
            } catch (final Exception e) {
                LOGGER.error(e::getMessage, e);
            }
        });
    }

    synchronized void startup() {
        securityContext.asProcessingUser(() -> {
            LOGGER.info(() -> "Index shard writer cache startup");
            LOGGER.logDurationIfDebugEnabled(() -> {
                // Make sure all open shards are marked as closed.
                final FindIndexShardCriteria criteria = FindIndexShardCriteria.matchAll();
                criteria.getNodeNameSet().add(nodeInfo.getThisNodeName());
                criteria.getIndexShardStatusSet().add(IndexShardStatus.OPEN);
                criteria.getIndexShardStatusSet().add(IndexShardStatus.OPENING);
                criteria.getIndexShardStatusSet().add(IndexShardStatus.CLOSING);
                final ResultPage<IndexShard> indexShardResultPage = indexShardDao.find(criteria);
                for (final IndexShard indexShard : indexShardResultPage.getValues()) {
                    clean(indexShard);
                }
            }, "Index shard writer cache startup");
        });
    }

    public synchronized void shutdown() {
        securityContext.asProcessingUser(() -> {
            LOGGER.info(() -> "Index shard writer cache shutdown");
            LOGGER.logDurationIfDebugEnabled(() -> {
                try {
                    // Close any remaining writers.
                    cache.clear();

                    // Report on closing progress.
                    if (!openShards.isEmpty()) {
                        // Create a scheduled executor for us to continually log index shard writer action progress.
                        try (final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor()) {
                            // Start logging action progress.
                            executor.scheduleAtFixedRate(() ->
                                            LOGGER.info(() ->
                                                    "Waiting for " + openShards.size() + " index shards to close"),
                                    10,
                                    10,
                                    TimeUnit.SECONDS);

                            waitForOpenShardsToClose();
                            // Shut down the progress logging executor.
                            executor.shutdown();
                        }
                    }
                } catch (final UncheckedInterruptedException e) {
                    LOGGER.error(e::getMessage, e);
                    // Continue to interrupt this thread.
                    Thread.currentThread().interrupt();
                }
            }, "Index shard writer cache shutdown");
        });
    }

    private void waitForOpenShardsToClose() {
        final StroomDuration shutdownTimeout = NullSafe.getOrElse(
                indexWriterConfigProvider.get(),
                IndexWriterConfig::getShutdownTimeout,
                StroomDuration.ZERO);
        // Zero or negative means wait without limit.
        final boolean hasLimit = !shutdownTimeout.isZero() && !shutdownTimeout.getDuration().isNegative();
        final long limitNanos = toNanosCapped(shutdownTimeout);
        final long startNanos = System.nanoTime();

        while (!openShards.isEmpty()) {
            if (hasLimit && System.nanoTime() - startNanos >= limitNanos) {
                LOGGER.error(() -> LogUtil.message(
                        "Gave up waiting for index shard(s) {} to close after {}. Documents added to them " +
                        "since their last flush may be lost. Their status is reset when this node next " +
                        "starts. Configure this with property " +
                        "stroom.index.writer.shutdownTimeout",
                        openShards.keySet().stream().sorted().toList(),
                        shutdownTimeout));
                return;
            }
            ThreadUtil.sleep(hasLimit
                    ? Math.max(1, Math.min(500, TimeUnit.NANOSECONDS.toMillis(limitNanos)))
                    : 500);
        }
    }

    // A duration too long for a long of nanoseconds, about 292 years, is as good as no limit.
    private static long toNanosCapped(final StroomDuration duration) {
        try {
            return duration.getDuration().toNanos();
        } catch (final ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    private void clean(final IndexShard indexShard) {
        try {
            LOGGER.info(() -> "Changing shard status to closed (" + indexShard + ")");
            // The writer that left the shard open may have been keeping commits it had replaced, which nothing
            // will have recorded. Any time that is recorded is from an earlier close, so is too soon.
            final Long pruneCommitsDelayMs = NullSafe.test(indexShard.getVolume(), IndexVolume::isShared)
                    ? indexWriterConfigProvider.get().getReplacedCommitRetention().toMillis()
                    : null;
            indexShardDao.reset(indexShard.getId(), pruneCommitsDelayMs);
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
        }

        try {
            LOGGER.info(() -> "Clearing any lingering locks (" + indexShard + ")");
            final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
            deleteLockFiles(dir);
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
        }
    }

    /**
     * Remove any lingering lock files in an index shard directory. These lock files can be left behind if the JVM
     * terminates abnormally and need to be removed when the system restarts.
     *
     * @param dir The directory to remove lock files from.
     */
    @Deprecated // Should no longer be needed if the new ShardLockFactory works ok
    private void deleteLockFiles(final Path dir) {
        // Delete any lingering lock files from previous uses of the index shard.
        if (Files.isDirectory(dir)) {
            try (final DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.lock")) {
                stream.forEach(file -> {
                    try {
                        Files.deleteIfExists(file);
                    } catch (final IOException e) {
                        LOGGER.error(e::getMessage, e);
                    }
                });
            } catch (final IOException e) {
                LOGGER.error(e::getMessage, e);
            }
        }
    }
}
