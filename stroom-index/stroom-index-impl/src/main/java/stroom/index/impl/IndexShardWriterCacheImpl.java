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
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Singleton
public class IndexShardWriterCacheImpl implements IndexShardWriterCache {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardWriterCacheImpl.class);

    private static final ThreadPool THREAD_POOL = new ThreadPoolImpl("Index Shard Writer Cache", 3);
    // How long a close keeps trying to reach the database before it gives up.
    private static final Duration CLOSE_RETRY_LIMIT = Duration.ofMinutes(5);
    // How long shutdown waits for the closes whose recording is being tried again.
    private static final Duration SHUTDOWN_PENDING_CLOSE_WAIT = Duration.ofMinutes(1);
    // The most closed shards to remove replaced commits from in one run.
    private static final int PRUNE_BATCH_SIZE = 100;

    private final NodeInfo nodeInfo;
    private final LuceneIndexDocCache luceneIndexDocCache;
    private final IndexShardDao indexShardDao;
    private final StroomCache<Long, IndexShardWriter> cache;
    private final Map<Long, IndexShardWriter> openShards = new ConcurrentHashMap<>();
    // The writers removed from the cache whose closes are queued but have not yet run.
    private final Set<IndexShardWriter> queuedCloses = ConcurrentHashMap.newKeySet();
    // The shards with a flush, from flushAll() or a background flush, that has not ended yet.
    private final Set<Long> flushingShardIds = ConcurrentHashMap.newKeySet();
    // Shards whose background flush found a flush already under way, which may have begun before the latest
    // documents, so another follows it.
    private final Set<Long> flushAgainShardIds = ConcurrentHashMap.newKeySet();
    // Set once shutdown begins, after which no writer is opened. Tasks that shutdown gave up waiting for may
    // still be running, and a writer they opened would be left open with its lease no longer renewed.
    private volatile boolean stopping;
    private final Executor executor;
    private final TaskContextFactory taskContextFactory;
    private final SecurityContext securityContext;
    private final PathCreator pathCreator;
    private final Provider<LuceneProviderFactory> luceneProviderFactoryProvider;
    private final Provider<IndexWriterConfig> indexWriterConfigProvider;
    private final IndexShardLeases indexShardLeases;
    private final IndexShardCommitRecorder commitRecorder;
    // The open shards that are on shared volumes, which this node holds a lease on while it writes to them.
    private final Set<Long> leasedShards = ConcurrentHashMap.newKeySet();
    // The shards whose last writer has closed but whose close could not yet be recorded, which are not opened
    // again until it has been.
    private final Map<Long, PendingClose> pendingCloses = new ConcurrentHashMap<>();
    // Tries again to record closes, outside the lock for each shard, so that waiting for the database holds
    // nothing else up.
    private final ScheduledExecutorService closeRetryExecutor = Executors.newSingleThreadScheduledExecutor(
            runnable -> {
                final Thread thread = new Thread(runnable, "Index Shard Close Retry");
                thread.setDaemon(true);
                return thread;
            });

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
                                     final CacheManager cacheManager,
                                     final IndexShardLeases indexShardLeases,
                                     final IndexShardCommitRecorder commitRecorder) {
        this.nodeInfo = nodeInfo;
        this.indexWriterConfigProvider = indexWriterConfigProvider;
        this.luceneIndexDocCache = luceneIndexDocCache;
        this.indexShardDao = indexShardDao;
        this.executor = executorProvider.get(THREAD_POOL);
        this.taskContextFactory = taskContextFactory;
        this.securityContext = securityContext;
        this.pathCreator = pathCreator;
        this.luceneProviderFactoryProvider = luceneProviderFactoryProvider;
        this.indexShardLeases = indexShardLeases;
        this.commitRecorder = commitRecorder;

        cache = cacheManager.create(
                "Index Shard Writer Cache",
                () -> indexWriterConfigProvider.get().getIndexShardWriterCache(),
                (k, v) -> close(v, executor));

        // A shard whose lease has gone must not be written to again. Dropping its writer closes it, and
        // the writer discards what it has not committed when it finds the lease is no longer held.
        indexShardLeases.setLostLeaseHandler(this::onLostLease);
    }

    // Called on the thread that renews leases, which must not wait for a shard to open, so the writer is
    // dropped on another thread.
    private void onLostLease(final long indexShardId) {
        CompletableFuture
                .runAsync(() -> dropWriterOfLostLease(indexShardId), executor)
                .whenComplete((r, t) -> {
                    if (t != null) {
                        LOGGER.error("Error closing index shard {} after losing its lease", indexShardId, t);
                    }
                });
    }

    /// Drops the writer of a shard whose lease has been lost, which closes it. Done under the cache's lock
    /// for the shard, so it waits for a writer being opened. If the lease is held again by then, the writer
    /// in the cache is a new one with a lease of its own, and is left alone.
    ///
    /// @param indexShardId The id of the shard.
    void dropWriterOfLostLease(final long indexShardId) {
        cache.compute(indexShardId, (k, v) -> v == null || indexShardLeases.isHeld(indexShardId)
                ? v
                : null);
        cache.evictExpiredElements();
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
        if (stopping) {
            throw stoppingException(indexShardId);
        }
        final AtomicReference<RuntimeException> failure = new AtomicReference<>();
        final IndexShardWriter writer = openShards.compute(indexShardId, (k, v) -> {
            if (v != null) {
                closeWriter(v);
            }
            try {
                final IndexShardWriter opened = openWriter(indexShardId);
                if (stopping) {
                    // Shutdown began while it was being opened, and may already have closed every writer it
                    // knows of, so this one must not be left open.
                    closeWriter(opened);
                    throw stoppingException(indexShardId);
                }
                return opened;
            } catch (final RuntimeException e) {
                // The old writer has been closed, so it must not stay in the map to be closed again
                // later, when the shard may be another node's.
                failure.set(e);
                return null;
            }
        });
        if (failure.get() != null) {
            throw failure.get();
        }
        return writer;
    }

    private static NodeStoppingException stoppingException(final long indexShardId) {
        return new NodeStoppingException("Unable to open index shard " + indexShardId + " as this node is stopping");
    }

    // Shards of older Lucene versions, e.g. 5.5.3, are only read. Nothing writes, purges or prunes them, as
    // only shards of the current version are ever written to by tasks.
    private static boolean isWritable(final IndexShard indexShard) {
        try {
            return LuceneVersionUtil.CURRENT_LUCENE_VERSION.equals(
                    LuceneVersionUtil.getLuceneVersion(indexShard.getIndexVersion()));
        } catch (final RuntimeException e) {
            // A version that is not supported at all.
            return false;
        }
    }

    private static void checkWritable(final IndexShard indexShard) {
        if (!isWritable(indexShard)) {
            throw new IndexException("Unable to open index shard " + indexShard.getId() + " for writing as its "
                                     + "Lucene version, " + indexShard.getIndexVersion() + ", is only read");
        }
    }

    private IndexShardWriter openWriter(final long indexShardId) {
        LOGGER.debug(() -> "Opening " + indexShardId);
        if (pendingCloses.containsKey(indexShardId)) {
            // Its last writer's close has still to be recorded, so it is not yet known what that writer had.
            throw new ShardBusyException("Unable to open index shard " + indexShardId
                                         + " as the close of its last writer has still to be recorded");
        }

        return securityContext.asProcessingUserResult(() -> {
            final Optional<IndexShard> optional = indexShardDao.fetch(indexShardId);
            if (optional.isEmpty()) {
                throw new IndexException("Unable to find index shard with id = " + indexShardId);
            }

            // Get the index fields.
            final IndexShard indexShard = optional.get();
            checkWritable(indexShard);
            final LuceneIndexDoc luceneIndexDoc = luceneIndexDocCache.get(new DocRef(LuceneIndexDoc.TYPE,
                    indexShard.getIndexUuid()));

            // Mark the index shard as opening.
            final boolean isNew = IndexShardStatus.NEW.equals(indexShard.getStatus());
            // Any node may write to a shard on a shared volume, so this node must first claim its lease,
            // which also marks it as opening. Done outside the try block as a shard that another node holds
            // is not this node's to reset or delete.
            final boolean leased = isOnSharedVolume(indexShard);
            if (leased) {
                if (!indexShardLeases.claim(indexShardId)) {
                    throw new ShardBusyException("Unable to claim the lease on index shard " + indexShardId
                                                 + " as it is not closed or another node holds it");
                }
                leasedShards.add(indexShardId);
            }
            try {
                if (!leased && !indexShardDao.setStatus(indexShardId, IndexShardStatus.OPENING)) {
                    throw new IndexException("Unable to set index shard status to OPENING");
                }

                final LuceneVersion luceneVersion = LuceneVersionUtil
                        .getLuceneVersion(indexShard.getIndexVersion());
                final LuceneProvider luceneProvider = luceneProviderFactoryProvider.get().get(luceneVersion);
                final IndexShardWriter writer = luceneProvider.createIndexShardWriter(
                        indexShard,
                        luceneIndexDoc.getMaxDocsPerShard());
                try {
                    if (leased) {
                        writer.setLeaseCheck(
                                indexShardLeases.getInstanceId(),
                                indexShardLeases.leaseCheck(indexShardId));
                    }

                    // Each opening has an id of its own, recorded on the shard and on every row of the tasks that
                    // write to it, so that it can be told whether the documents they gave it were committed.
                    final String writerId = UUID.randomUUID().toString();
                    writer.setWriterId(writerId);
                    writer.setCommitListener(commitRecorder.createListener(indexShardId, writer));

                    // We have opened the index so update the DB object.
                    if (!indexShardDao.markOpen(indexShardId, writerId)) {
                        throw new IndexException("Unable to mark index shard " + indexShardId
                                                 + " as open as it is no longer being opened");
                    }
                    LOGGER.debug(() -> LogUtil.message("Opened {} in {}ms",
                            indexShardId, System.currentTimeMillis() - writer.getCreationTime()));
                } catch (final RuntimeException e) {
                    // Nothing else has this writer. Left open it would keep Lucene's lock on the shard, so
                    // this process could not open it again.
                    writer.close();
                    throw e;
                }

                return writer;

            } catch (final RuntimeException e) {
                if (isNew) {
                    try {
                        // If this was a new shard then delete it immediately.
                        LOGGER.error(() -> "Deleting new index shard because (" + e + ")", e);
                        try {
                            indexShardDao.logicalDelete(indexShardId, indexShardLeases.getInstanceId());
                        } finally {
                            releaseLease(indexShardId, null);
                        }
                    } catch (final RuntimeException e2) {
                        LOGGER.error(() -> "Unable to delete new index shard (" + e2.getMessage() + ")", e2);
                    }

                } else {
                    try {
                        // Something went wrong so set the shard state back to closed.
                        LOGGER.error(() -> "Error opening index shard " + indexShardId, e);
                        resetOrRelease(indexShardId, null);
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
                    // from the map. Not if the shard's lease has been lost, as the shard may by now have
                    // been taken from this node and be another node's to set the status of. The update
                    // checks the lease too, as this process may pause after the check here for long enough
                    // to lose it.
                    if (!leasedShards.contains(indexShardId) || indexShardLeases.isHeld(indexShardId)) {
                        try {
                            indexShardDao.markClosing(indexShardId, indexShardLeases.getInstanceId());
                        } catch (final RuntimeException e) {
                            // The writer is closed all the same.
                            LOGGER.error("Unable to mark index shard {} as closing", indexShardId, e);
                        }
                    }

                    // Close the shard.
                    indexShardWriter.close();

                } finally {
                    // Update the shard status, and give up the lease if there is one so that any node may
                    // write to the shard next.
                    if (indexShardWriter.getWriterId() == null) {
                        resetOrRelease(indexShardId, getPruneCommitsDelayMs(indexShardWriter));
                    } else {
                        closeInDatabase(indexShardWriter);
                    }
                }
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
            }
        });
    }

    // Records the close, and if it was clean what it made safe, all in one transaction. Tried once here, under
    // the lock for the shard. If the database can't be reached it is tried again later, outside that lock, and
    // the shard is not opened again meanwhile. If it can't be reached for long enough the close is given up,
    // and the lease with it: what the writer had is then counted as lost and indexed again.
    private void closeInDatabase(final IndexShardWriter indexShardWriter) {
        final long indexShardId = indexShardWriter.getIndexShardId();
        final boolean leased = leasedShards.contains(indexShardId);
        final PendingClose close = new PendingClose(
                indexShardId,
                indexShardWriter.getWriterId(),
                leased,
                leased
                        ? indexShardLeases.getInstanceId()
                        : null,
                getPruneCommitsDelayMs(indexShardWriter),
                indexShardWriter.isClosedCleanly(),
                System.currentTimeMillis() + CLOSE_RETRY_LIMIT.toMillis());
        if (!tryCloseInDatabase(close)) {
            pendingCloses.put(indexShardId, close);
            scheduleCloseRetry(close, 1_000);
        }
    }

    private void scheduleCloseRetry(final PendingClose close, final long waitMs) {
        try {
            closeRetryExecutor.schedule(() -> securityContext.asProcessingUser(() -> {
                if (tryCloseInDatabase(close)) {
                    pendingCloses.remove(close.indexShardId(), close);
                } else if (System.currentTimeMillis() + waitMs > close.giveUpAtMs()) {
                    giveUpClose(close);
                    pendingCloses.remove(close.indexShardId(), close);
                } else {
                    scheduleCloseRetry(close, Math.min(waitMs * 2, 60_000));
                }
            }), waitMs, TimeUnit.MILLISECONDS);
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Unable to try again to record the close of index shard {}",
                    close.indexShardId()), e);
            giveUpClose(close);
            pendingCloses.remove(close.indexShardId(), close);
        }
    }

    // Returns false if the database could not be reached.
    private boolean tryCloseInDatabase(final PendingClose close) {
        final long indexShardId = close.indexShardId();
        final Optional<Set<Long>> result;
        try {
            result = indexShardDao.closeWriter(
                    indexShardId,
                    close.writerId(),
                    close.leaseInstanceId(),
                    close.pruneCommitsDelayMs(),
                    close.clean());
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Unable to record the close of index shard {}. Will try again: {}",
                    indexShardId, LogUtil.exceptionMessage(e)), e);
            return false;
        }

        if (close.leased()) {
            leasedShards.remove(indexShardId);
        }
        if (result.isPresent()) {
            if (close.leased()) {
                indexShardLeases.forget(indexShardId);
            }
            try {
                commitRecorder.closed(result.get());
            } catch (final RuntimeException e) {
                // The job Index Shard Stream Recovery completes them once they have been held for 15 minutes.
                LOGGER.error("Unable to complete the tasks that index shard {} had committed", indexShardId, e);
            }
        } else {
            // The shard no longer has this writer, e.g. as it was taken over, so the rows its writer had are
            // counted as lost. Any lease this process still holds on it is given up as before.
            LOGGER.debug("Close of index shard {} not recorded as its writer has gone", indexShardId);
            if (close.leased()) {
                indexShardLeases.release(indexShardId, close.pruneCommitsDelayMs());
            }
        }
        return true;
    }

    private void giveUpClose(final PendingClose close) {
        LOGGER.error(() -> LogUtil.message("Gave up recording the close of index shard {}. What its writer " +
                                           "had not committed before will be indexed again.", close.indexShardId()));
        if (close.leased()) {
            leasedShards.remove(close.indexShardId());
            // No longer renewed, so the lease lapses, the shard is taken and its rows are found to be lost.
            indexShardLeases.forget(close.indexShardId());
        }
    }

    private static boolean isOnSharedVolume(final IndexShard indexShard) {
        return NullSafe.test(indexShard.getVolume(), IndexVolume::isShared);
    }

    // Marks a shard as closed. A shard on a local volume is simply reset. One on a shared volume has its
    // lease given up in the same update, and only if this process still holds it.
    private void resetOrRelease(final long indexShardId, final Long pruneCommitsDelayMs) {
        if (leasedShards.contains(indexShardId)) {
            releaseLease(indexShardId, pruneCommitsDelayMs);
        } else {
            indexShardDao.reset(indexShardId);
        }
    }

    private void releaseLease(final long indexShardId, final Long pruneCommitsDelayMs) {
        if (leasedShards.remove(indexShardId)) {
            indexShardLeases.release(indexShardId, pruneCommitsDelayMs);
        }
    }

    // A writer that closes while still keeping commits it has replaced leaves them in the shard. They must
    // stay for as long as a reader on another node might be using them, after which they can be removed.
    private Long getPruneCommitsDelayMs(final IndexShardWriter indexShardWriter) {
        return indexShardWriter.hasReplacedCommits()
                ? indexWriterConfigProvider.get().getReplacedCommitRetention().toMillis()
                : null;
    }

    /// Removes the replaced commits left in closed shards on shared volumes once they have been kept for
    /// long enough. A closed shard has no writer to remove them, and a full shard may never have one again,
    /// so without this their files would stay on disk for good.
    void pruneReplacedCommits() {
        securityContext.asProcessingUser(() -> {
            try {
                for (final IndexShard indexShard : indexShardDao.findShardsWithCommitsToPrune(PRUNE_BATCH_SIZE)) {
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
        if (!isWritable(indexShard)) {
            // Only read, so nothing has written to it to leave replaced commits.
            indexShardDao.clearPruneCommitsTime(indexShardId);
            return;
        }
        // Under the same lock as opening and closing a writer for the shard.
        openShards.compute(indexShardId, (k, openWriter) -> {
            // The shard is unleased, so any node may prune it, but only one at a time, and not while
            // another node is writing to it. Holding the lease ensures both. If it can't be claimed
            // another node is pruning it or has opened it, and the writer it opens will do the job.
            if (openWriter == null && indexShardLeases.claim(indexShardId)) {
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
                        writer.setLeaseCheck(
                                indexShardLeases.getInstanceId(),
                                indexShardLeases.leaseCheck(indexShardId));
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
                    indexShardLeases.release(indexShardId, pruneCommitsDelayMs);
                }
            }
            return openWriter;
        });
    }

    @Override
    public void flush(final long indexShardId) {
        // Quietly, as a flush is not a use, and counting it as one would keep an idle writer open for ever.
        final Optional<IndexShardWriter> optional = cache.getIfPresentQuietly(indexShardId);
        optional.ifPresent(indexShardWriter -> {
            LOGGER.debug(() -> "Flush index shard " + indexShardId);
            flush(indexShardWriter);
        });
    }

    @Override
    public void flushInBackground(final long indexShardId) {
        if (cache.getIfPresentQuietly(indexShardId).isEmpty()) {
            return;
        }
        if (!flushingShardIds.add(indexShardId)) {
            // The flush under way may have begun before the latest documents were added, so another follows
            // it. It may have ended just now, before it could see this, so try once more to start one.
            flushAgainShardIds.add(indexShardId);
            if (!flushingShardIds.add(indexShardId)) {
                return;
            }
            flushAgainShardIds.remove(indexShardId);
        }
        try {
            flush(indexShardId, executor).whenComplete((result, throwable) -> {
                if (throwable != null) {
                    LOGGER.error(throwable::getMessage, throwable);
                }
                endFlush(indexShardId);
            });
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
            endFlush(indexShardId);
        }
    }

    // Called when any flush of a shard ends, however it ends. Starts the one asked for while it ran.
    private void endFlush(final long indexShardId) {
        flushingShardIds.remove(indexShardId);
        if (flushAgainShardIds.remove(indexShardId)) {
            flushInBackground(indexShardId);
        }
    }

    private void flush(final IndexShardWriter indexShardWriter) {
        try {
            indexShardWriter.flush();
        } finally {
            // An unusable writer can take no more documents, so it is closed now rather than left until it
            // expires.
            if (indexShardWriter.isUnusable()) {
                close(indexShardWriter);
            }
        }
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
                        // A flush is still running, from an earlier run or the end of a pipeline run. It may have
                        // begun before the latest documents, so another follows it once it ends. If it is stuck,
                        // the wait below says so.
                        LOGGER.debug("Index shard {} will be flushed again once its flush under way ends",
                                indexShardId);
                        flushAgainShardIds.add(indexShardId);
                        if (flushingShardIds.add(indexShardId)) {
                            // It ended just now, before it could see the request.
                            flushAgainShardIds.remove(indexShardId);
                            endFlush(indexShardId);
                        }
                        countDownLatch.countDown();
                    } else {
                        pendingShardIds.add(indexShardId);
                        final Runnable onFlushEnd = () -> {
                            endFlush(indexShardId);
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

    /// Whether a flush of the shard, from [#flushAll()] or a background flush, has not ended yet.
    ///
    /// @param indexShardId The id of the index shard.
    /// @return True if the shard has a flush that is running or queued.
    boolean isStopping() {
        return stopping;
    }

    /// @param indexShardId The id of the index shard.
    /// @return True if a flush of it is running or queued.
    boolean isFlushing(final long indexShardId) {
        return flushingShardIds.contains(indexShardId);
    }

    /**
     * This is called by the lifecycle service and remove writers that are past their TTL, TTI or LRU
     * items that exceed the capacity.
     */
    @Override
    public void sweep() {
        // Before evicting, as the cache reports what it evicts on another thread, so writers it has just
        // evicted would look like orphans.
        LOGGER.logDurationIfDebugEnabled(
                this::closeOrphanedWriters,
                "closeOrphanedWriters()");
        LOGGER.logDurationIfDebugEnabled(
                cache::evictExpiredElements,
                "sweep()");
        LOGGER.logDurationIfDebugEnabled(
                (Runnable) this::pruneReplacedCommits,
                "pruneReplacedCommits()");
    }

    /// Closes the open writers that the cache no longer holds. The cache is replaced when its settings are
    /// changed, and the writers in the old one are never removed from it, so nothing else would flush or
    /// close them, and shutting down would wait for them for ever.
    void closeOrphanedWriters() {
        // Iterating the cache does not count as using its entries.
        final Map<Long, IndexShardWriter> cached = new HashMap<>();
        cache.forEach(cached::put);
        openShards.forEach((indexShardId, writer) -> {
            if (cached.get(indexShardId) != writer && !queuedCloses.contains(writer)) {
                // Under the cache's lock for the shard, as the writer may be one that is still being opened.
                final AtomicBoolean orphaned = new AtomicBoolean();
                cache.compute(indexShardId, (k, v) -> {
                    orphaned.set(v != writer);
                    return v;
                });
                if (orphaned.get()) {
                    LOGGER.info("Closing the writer of index shard {}, which the writer cache no longer holds",
                            indexShardId);
                    close(writer, executor);
                }
            }
        });
    }

    @Override
    public void close(final IndexShardWriter indexShardWriter) {
        // The caller may have had this writer for some time, so the shard may since have been opened again.
        cache.compute(indexShardWriter.getIndexShardId(), (k, v) -> v == indexShardWriter
                ? null
                : v);
        cache.evictExpiredElements();
    }

    @Override
    public boolean delete(final long indexShardId) {
        if (indexShardDao.logicalDelete(indexShardId, indexShardLeases.getInstanceId())) {
            LOGGER.debug("Deleted {}", indexShardId);
            cache.invalidate(indexShardId);
            cache.evictExpiredElements();
            return true;
        } else if (indexShardDao.isLeased(indexShardId)) {
            // Another node is writing to it, and would not know it had been deleted.
            LOGGER.info("Index shard {} not deleted as another node holds the lease on it", indexShardId);
        } else {
            LOGGER.debug("Index shard {} not deleted as it no longer exists", indexShardId);
        }
        return false;
    }

    private CompletableFuture<Void> flush(final long indexShardId,
                                          final Executor executor) {
        return securityContext.asProcessingUserResult(() -> {
            final Runnable runnable = taskContextFactory.context(
                    "Flushing writer",
                    TerminateHandlerFactory.NOOP_FACTORY,
                    // Quietly, as a flush is not a use, and counting it as one would keep an idle writer open
                    // for ever.
                    taskContext -> cache.getIfPresentQuietly(indexShardId).ifPresent(indexShardWriter -> {
                        try {
                            taskContext.info(() ->
                                    "Flushing writer for index shard " + indexShardWriter);

                            // Flush the shard.
                            flush(indexShardWriter);
                        } catch (final RuntimeException e) {
                            LOGGER.error(e::getMessage, e);
                        }
                    }));
            return CompletableFuture
                    .runAsync(runnable, executor);
        });
    }

    private void close(final IndexShardWriter indexShardWriter,
                       final Executor executor) {
        final long indexShardId = indexShardWriter.getIndexShardId();
        queuedCloses.add(indexShardWriter);
        securityContext.asProcessingUser(() -> {
            try {
                // Close the shard.
                final Runnable supplier = taskContextFactory.context(
                        "Closing writer",
                        TerminateHandlerFactory.NOOP_FACTORY,
                        taskContext -> {
                            taskContext.info(() -> "Closing writer for index shard " +
                                                   indexShardId);
                            queuedCloses.remove(indexShardWriter);
                            openShards.compute(indexShardId, (k, v) -> {
                                if (v != indexShardWriter) {
                                    // The shard was opened again before this ran, which closed the old
                                    // writer. The new one is in use.
                                    return v;
                                }
                                closeWriter(v);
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
                // Not queued, so left for the orphan check to close.
                queuedCloses.remove(indexShardWriter);
                LOGGER.error(e::getMessage, e);
            }
        });
    }

    synchronized void startup() {
        securityContext.asProcessingUser(() -> {
            LOGGER.info(() -> "Index shard writer cache startup");
            stopping = false;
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
                // A shard deleted while it was open is not reset above, as it stays deleted, but the lease
                // the earlier process held on it would stop its files ever being deleted.
                try {
                    indexShardDao.clearLeasesOfUnusableShardsAfterRestart(
                            nodeInfo.getThisNodeName(),
                            indexShardLeases.getInstanceId());
                } catch (final RuntimeException e) {
                    LOGGER.error(e::getMessage, e);
                }
            }, "Index shard writer cache startup");
        });
    }

    public synchronized void shutdown() {
        securityContext.asProcessingUser(() -> {
            LOGGER.info(() -> "Index shard writer cache shutdown");
            stopping = true;
            LOGGER.logDurationIfDebugEnabled(() -> {
                try {
                    // Close any remaining writers, those the cache holds and any it no longer does.
                    closeOrphanedWriters();
                    cache.clear();

                    // Report on closing progress. Closes whose recording is being tried again are waited for only
                    // a while, as the database may be down for longer.
                    final long giveUpPendingAtMs = System.currentTimeMillis() + SHUTDOWN_PENDING_CLOSE_WAIT.toMillis();
                    if (!openShards.isEmpty() || !pendingCloses.isEmpty()) {
                        // Create a scheduled executor for us to continually log index shard writer action progress.
                        try (final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor()) {
                            // Start logging action progress.
                            executor.scheduleAtFixedRate(() ->
                                            LOGGER.info(() -> "Waiting for " + openShards.size()
                                                              + " index shards to close and the closes of "
                                                              + pendingCloses.size() + " to be recorded"),
                                    10,
                                    10,
                                    TimeUnit.SECONDS);

                            waitForWritersToClose(giveUpPendingAtMs);
                            // Shut down the progress logging executor.
                            executor.shutdown();
                        }
                    }
                    closeRetryExecutor.shutdownNow();
                    if (!pendingCloses.isEmpty()) {
                        // The shards stay marked open, so the node resets them as it starts, and what their
                        // writers had is then found to be lost and indexed again.
                        LOGGER.warn(() -> LogUtil.message("Gave up recording the close of index shards {} as the "
                                                          + "database could not be reached",
                                new TreeSet<>(pendingCloses.keySet())));
                    }
                    // Every writer has closed and given up its lease, so there is nothing left to renew.
                    // Renewal must carry on until then or a slow close could lose its lease part way.
                    indexShardLeases.stop();
                } catch (final UncheckedInterruptedException e) {
                    LOGGER.error(e::getMessage, e);
                    // Continue to interrupt this thread.
                    Thread.currentThread().interrupt();
                }
            }, "Index shard writer cache shutdown");
        });
    }

    /// Waits for the open writers to close, but no longer than [IndexWriterConfig#getShutdownTimeout()],
    /// and for the closes whose recording is being tried again, but only until the given time.
    ///
    /// @param giveUpPendingAtMs When to stop waiting for closes to be recorded, in epoch milliseconds.
    private void waitForWritersToClose(final long giveUpPendingAtMs) {
        final StroomDuration shutdownTimeout = NullSafe.getOrElse(
                indexWriterConfigProvider.get(),
                IndexWriterConfig::getShutdownTimeout,
                StroomDuration.ZERO);
        // Zero or negative means wait without limit.
        final boolean hasLimit = !shutdownTimeout.isZero() && !shutdownTimeout.getDuration().isNegative();
        final long limitNanos = toNanosCapped(shutdownTimeout);
        final long startNanos = System.nanoTime();

        while (!openShards.isEmpty()
               || (!pendingCloses.isEmpty() && System.currentTimeMillis() < giveUpPendingAtMs)) {
            if (!openShards.isEmpty() && hasLimit && System.nanoTime() - startNanos >= limitNanos) {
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
            // Clears any lease an earlier process on this node held on the shard.
            indexShardDao.resetAfterRestart(
                    indexShard.getId(),
                    nodeInfo.getThisNodeName(),
                    indexShardLeases.getInstanceId(),
                    pruneCommitsDelayMs);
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


    // A writer's close that is still to be recorded, with all that is needed to record it.
    private record PendingClose(long indexShardId,
                                String writerId,
                                boolean leased,
                                String leaseInstanceId,
                                Long pruneCommitsDelayMs,
                                boolean clean,
                                long giveUpAtMs) {

    }
}
