/*
 * Copyright 2016-2025 Crown Copyright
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
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

@Singleton
public class IndexShardWriterCacheImpl implements IndexShardWriterCache {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardWriterCacheImpl.class);

    private static final ThreadPool THREAD_POOL = new ThreadPoolImpl("Index Shard Writer Cache", 3);

    private final NodeInfo nodeInfo;
    private final LuceneIndexDocCache luceneIndexDocCache;
    private final IndexShardDao indexShardDao;
    private final StroomCache<Long, IndexShardWriter> cache;
    // The writers that are open or still closing, by shard id. Change it only while holding the shard's lock.
    private final Map<Long, IndexShardWriter> openShards = new ConcurrentHashMap<>();
    // One lock per shard, so opening and closing a shard never holds a lock shared with other shards.
    // An entry only lives while a thread is using it, so the map does not grow with every shard ever opened.
    private final Map<Long, ShardLock> shardLocks = new ConcurrentHashMap<>();
    // The writers with a close queued or running, so a writer is never queued to close twice at once.
    private final Set<IndexShardWriter> closingWriters = ConcurrentHashMap.newKeySet();
    // The shards with a flush that flushAll() started and that has not ended yet.
    private final Set<Long> flushingShardIds = ConcurrentHashMap.newKeySet();
    // Open writers the cache didn't hold at the last sweep. Compared by identity, as writers don't
    // override equals. Only touched by sweep(), which is synchronized.
    private Set<IndexShardWriter> notInCacheAtLastSweep = Set.of();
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
                (k, v) -> close(k, v, executor));

    }

    @Override
    public Optional<IndexShardWriter> getIfPresent(final long indexShardId) {
        return cache.getIfPresent(indexShardId);
    }

    @Override
    public IndexShardWriter getOrOpenWriter(final long indexShardId) {
        return cache.getIfPresent(indexShardId)
                .orElseGet(() -> open(indexShardId));
    }

    /// Open a writer for the shard and put it in the cache.
    ///
    /// This runs outside the cache's own locks, as opening reads the database and the shard's files, which
    /// can be slow, and the cache's locks are shared with other shards. It never waits on this shard either:
    /// if another thread holds the shard's lock, to open or close it, the shard is reported busy, and the
    /// caller can come back later or use another shard.
    ///
    /// @param indexShardId The id of the index shard.
    /// @return A writer for the index shard.
    private IndexShardWriter open(final long indexShardId) {
        final ShardLock shardLock = acquireShardLock(indexShardId);
        try {
            if (!shardLock.lock.tryLock()) {
                throw busy(indexShardId);
            }
            try {
                // Another thread may have opened it since we looked.
                final Optional<IndexShardWriter> cached = cache.getIfPresent(indexShardId);
                if (cached.isPresent()) {
                    return cached.get();
                }
                final IndexShardWriter previous = openShards.get(indexShardId);
                if (previous != null) {
                    // The earlier writer has left the cache, so its close is queued or running. Make sure of
                    // that, as the shard can't open again until the close has finished.
                    close(indexShardId, previous, executor);
                    throw busy(indexShardId);
                }
                final IndexShardWriter writer = openWriter(indexShardId);
                openShards.put(indexShardId, writer);
                cache.put(indexShardId, writer);
                return writer;
            } finally {
                shardLock.lock.unlock();
            }
        } finally {
            releaseShardLock(indexShardId, shardLock);
        }
    }

    private static IndexShardBusyException busy(final long indexShardId) {
        return new IndexShardBusyException(LogUtil.message(
                "Unable to open index shard {} yet as it is locked while another writer for it opens or closes",
                indexShardId));
    }

    private ShardLock acquireShardLock(final long indexShardId) {
        return shardLocks.compute(indexShardId, (k, v) -> {
            final ShardLock shardLock = v != null
                    ? v
                    : new ShardLock();
            shardLock.users++;
            return shardLock;
        });
    }

    private void releaseShardLock(final long indexShardId, final ShardLock shardLock) {
        shardLocks.computeIfPresent(indexShardId, (k, v) -> {
            v.users--;
            return v.users == 0
                    ? null
                    : v;
        });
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
        // An interrupt would make the database calls here fail and leave the shard CLOSING, so hold it back
        // until they are done.
        final AtomicBoolean interrupted = new AtomicBoolean(Thread.interrupted());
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
                    // The writer sets the interrupt again once it has closed, so clear it for the reset.
                    if (Thread.interrupted()) {
                        interrupted.set(true);
                    }
                    // Update the shard status.
                    indexShardDao.reset(indexShardId);
                }
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
            } finally {
                if (interrupted.get()) {
                    Thread.currentThread().interrupt();
                }
            }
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
    /// It waits for the flushes no longer than {@link IndexWriterConfig#getFlushTimeout()}.
    @Override
    public void flushAll() {
        LOGGER.logDurationIfDebugEnabled(() -> {
            // Use the open writers rather than the cache's keys, as a cache rebuild drops the old cache
            // without closing its writers, and they must still be committed.
            final Set<Long> openWritersIdSet = new HashSet<>(openShards.keySet());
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
            } else if (!countDownLatch.await(flushTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                // The flushes carry on, so nothing is lost, and a commit of a large shard can be slow.
                LOGGER.warn(() -> LogUtil.message(
                        "Gave up waiting for index shard(s) {} to flush after {}. These flushes are still " +
                        "running, and later flushes of these shards are skipped until they finish. " +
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

    /// Whether a flush of the shard started by {@link #flushAll()} has not ended yet. Used by tests.
    ///
    /// @param indexShardId The id of the index shard.
    /// @return True if the shard has a flush that is still running.
    boolean isFlushing(final long indexShardId) {
        return flushingShardIds.contains(indexShardId);
    }

    /// This is called by the lifecycle service and remove writers that are past their TTL, TTI or LRU
    /// items that exceed the capacity. It also closes open writers the cache no longer holds.
    @Override
    public synchronized void sweep() {
        LOGGER.logDurationIfDebugEnabled(() -> {
            cache.evictExpiredElements();
            closeWritersLeftByCache();
        }, "sweep()");
    }

    /// Close open writers that the cache no longer holds and that aren't already closing.
    ///
    /// A cache rebuild, after its config changes, drops the old cache without telling its removal listener,
    /// so its writers would otherwise stay open, ignoring the cache's limits, until shutdown. A writer is
    /// briefly open but not yet in the cache while it is being opened, so one is only closed once two
    /// sweeps in a row have found it outside the cache.
    private void closeWritersLeftByCache() {
        // Read the cache's values rather than look each writer up, as a lookup counts as a use, and would stop
        // idle writers ever expiring.
        final Set<IndexShardWriter> inCache = Collections.newSetFromMap(new IdentityHashMap<>());
        inCache.addAll(cache.values());
        final Set<IndexShardWriter> notInCache = Collections.newSetFromMap(new IdentityHashMap<>());
        openShards.forEach((indexShardId, indexShardWriter) -> {
            if (!inCache.contains(indexShardWriter) && !closingWriters.contains(indexShardWriter)) {
                if (notInCacheAtLastSweep.contains(indexShardWriter)) {
                    LOGGER.info("Closing index shard {} writer as the writer cache no longer holds it",
                            indexShardId);
                    close(indexShardId, indexShardWriter, executor);
                } else {
                    notInCache.add(indexShardWriter);
                }
            }
        });
        notInCacheAtLastSweep = notInCache;
    }

    @Override
    public boolean close(final IndexShardWriter indexShardWriter) {
        final long indexShardId = indexShardWriter.getIndexShardId();
        // Whether this is the shard's open writer, whether or not the cache still holds it, for example after a
        // cache rebuild. If not, it was stale: it has already been closed or replaced, or its close has started.
        final boolean current = openShards.get(indexShardId) == indexShardWriter
                                && !closingWriters.contains(indexShardWriter);
        // Only remove this writer. The caller may hold an old writer while the cache has a newer one, and a
        // conditional remove leaves that one's expiry times alone.
        cache.remove(indexShardId, indexShardWriter);
        // The removal listener may run later, so queue the close now. That stops flushAll() flushing this
        // writer in the meantime. Only this writer: a newer one for the shard may already be in the cache.
        close(indexShardId, indexShardWriter, executor);
        cache.evictExpiredElements();
        return current;
    }

    @Override
    public void delete(final long indexShardId) {
        indexShardDao.logicalDelete(indexShardId);
        LOGGER.debug(() -> "Deleted " + indexShardId);
        cache.invalidate(indexShardId);
        // Close the shard's writer now, whether or not the cache still held it.
        close(indexShardId, null, executor);
        cache.evictExpiredElements();
    }

    @Override
    public boolean isOpen(final long indexShardId) {
        return openShards.containsKey(indexShardId);
    }

    private CompletableFuture<Void> flush(final long indexShardId,
                                          final Executor executor) {
        return securityContext.asProcessingUserResult(() -> {
            final Runnable runnable = taskContextFactory.context(
                    "Flushing writer",
                    TerminateHandlerFactory.NOOP_FACTORY,
                    taskContext -> {
                        final IndexShardWriter indexShardWriter = openShards.get(indexShardId);
                        // A writer that is closing is committed by its close.
                        if (indexShardWriter != null && !closingWriters.contains(indexShardWriter)) {
                            try {
                                taskContext.info(() ->
                                        "Flushing writer for index shard " + indexShardWriter);

                                // Flush the shard.
                                indexShardWriter.flush();
                            } catch (final RuntimeException e) {
                                LOGGER.error(e::getMessage, e);
                            }
                        }
                    });
            return CompletableFuture
                    .runAsync(runnable, executor);
        });
    }

    private void close(final long indexShardId,
                       final IndexShardWriter indexShardWriter,
                       final Executor executor) {
        final IndexShardWriter writerToClose = indexShardWriter != null
                ? indexShardWriter
                : openShards.get(indexShardId);
        if (writerToClose == null || !closingWriters.add(writerToClose)) {
            // Nothing to close, or its close is already queued or running.
            return;
        }
        securityContext.asProcessingUser(() -> {
            try {
                // Close the shard.
                final Runnable supplier = taskContextFactory.context(
                        "Closing writer",
                        TerminateHandlerFactory.NOOP_FACTORY,
                        taskContext -> {
                            taskContext.info(() -> "Closing writer for index shard " +
                                                   indexShardId);
                            closeIfStillOpen(indexShardId, writerToClose);
                        });
                CompletableFuture
                        .runAsync(
                                supplier,
                                executor)
                        .whenComplete((r, t) -> {
                            closingWriters.remove(writerToClose);
                            if (t != null) {
                                LOGGER.error(t::getMessage, t);
                            }
                        });
            } catch (final Exception e) {
                closingWriters.remove(writerToClose);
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
                    // A cache rebuild drops the old cache without closing its writers, so clearing the cache
                    // doesn't reach them. Close every writer still open. A writer already closing isn't
                    // closed twice.
                    openShards.forEach((indexShardId, indexShardWriter) ->
                            close(indexShardId, indexShardWriter, this.executor));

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
        final long startNanos = System.nanoTime();

        while (!openShards.isEmpty()) {
            if (hasLimit && System.nanoTime() - startNanos >= shutdownTimeout.toNanos()) {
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
                    ? Math.max(1, Math.min(500, shutdownTimeout.toMillis()))
                    : 500);
        }
    }

    /// Close a writer that has left the cache, if an earlier close has not already done so.
    private void closeIfStillOpen(final long indexShardId,
                                  final IndexShardWriter indexShardWriter) {
        final ShardLock shardLock = acquireShardLock(indexShardId);
        try {
            shardLock.lock.lock();
            try {
                if (openShards.get(indexShardId) == indexShardWriter) {
                    closeWriter(indexShardWriter);
                    openShards.remove(indexShardId, indexShardWriter);
                }
            } finally {
                shardLock.lock.unlock();
            }
        } finally {
            releaseShardLock(indexShardId, shardLock);
        }
    }

    private void clean(final IndexShard indexShard) {
        try {
            LOGGER.info(() -> "Changing shard status to closed (" + indexShard + ")");
            indexShardDao.reset(indexShard.getId());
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


    // --------------------------------------------------------------------------------


    private static final class ShardLock {

        private final ReentrantLock lock = new ReentrantLock();
        // The threads using this lock. Only read or changed inside the shardLocks map's compute methods.
        private int users;
    }
}
