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

package stroom.index.impl;

import stroom.docref.DocRef;
import stroom.index.impl.ShardSlot.OpenedWriter;
import stroom.index.impl.ShardSlot.SlotRetiredException;
import stroom.index.impl.ShardSlot.State;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/// The shard slots of this node, one for each shard it writes to or has lately written to (D1). Each slot owns
/// its shard's writer. This class opens, closes and records the closes of writers for the slots, and runs the
/// sweep that flushes and closes them (D4).
@Singleton
public class IndexShardWriterCacheImpl implements IndexShardWriterCache {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardWriterCacheImpl.class);

    private static final ThreadPool THREAD_POOL = new ThreadPoolImpl("Index Shard Writer Cache", 3);
    // How soon a close that could not be recorded is first tried again, doubling up to the longest wait.
    private static final long CLOSE_RETRY_FIRST_WAIT_MS = 1_000;
    private static final long CLOSE_RETRY_LONGEST_WAIT_MS = 60_000;
    // How long shutdown waits for the closes whose recording is being tried again.
    private static final Duration SHUTDOWN_PENDING_CLOSE_WAIT = Duration.ofMinutes(1);
    // The most closed shards to remove replaced commits from in one run.
    private static final int PRUNE_BATCH_SIZE = 100;

    // Marks a flush that is queued but has not begun.
    private static final long FLUSH_QUEUED = Long.MIN_VALUE;

    private final NodeInfo nodeInfo;
    private final LuceneIndexDocCache luceneIndexDocCache;
    private final IndexShardDao indexShardDao;
    private final Map<Long, ShardSlot> slots = new ConcurrentHashMap<>();
    // When each flush under way began, or FLUSH_QUEUED for one that has not begun, by shard.
    private final Map<Long, Long> flushStartMs = new ConcurrentHashMap<>();
    // The shards found corrupt whose closes were given up, with the reasons, until they are marked.
    private final Map<Long, String> corruptShardsToMark = new ConcurrentHashMap<>();
    // Shards whose background flush found a flush already under way, which may have begun before the latest
    // documents, so another follows it.
    private final Set<Long> flushAgainShardIds = ConcurrentHashMap.newKeySet();
    // The shards whose closes could not be recorded, which are being tried again.
    private final Set<Long> failingCloseShardIds = ConcurrentHashMap.newKeySet();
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
    private final LongSupplier clock;
    // Tries again soon to record closes the database could not take, as a shard is busy until its close is
    // recorded, and indexing replaces a shard that stays busy for long. The sweep tries them too.
    private final ScheduledExecutorService closeRetryExecutor = Executors.newSingleThreadScheduledExecutor(
            runnable -> {
                final Thread thread = new Thread(runnable, "Index Shard Close Retry");
                thread.setDaemon(true);
                return thread;
            });
    // Removes replaced commits from closed shards, apart from the sweep, as it reads and deletes files on shared
    // volumes, which can hang, and the sweep must go on flushing and closing writers meanwhile. Not on the pool
    // that flushes and closes run on, as a hung prune would hold one of its few threads.
    private final ExecutorService pruneExecutor = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "Index Shard Prune");
        thread.setDaemon(true);
        return thread;
    });
    // Set while a prune is queued or running, so that no more than one is.
    private final AtomicBoolean pruning = new AtomicBoolean();
    // Set while a close of the least used writers, queued as a writer opened, has still to run.
    private final AtomicBoolean limitingOpenWriters = new AtomicBoolean();
    // What the slots call on to open and close writers. Not exposed, as only a slot may do so.
    private final ShardSlot.WriterLifecycle lifecycle = new ShardSlot.WriterLifecycle() {
        @Override
        public OpenedWriter open(final long indexShardId) {
            return openForSlot(indexShardId);
        }

        @Override
        public void close(final IndexShardWriter writer, final boolean leased) {
            closeWriter(writer, leased);
        }

        @Override
        public boolean recordClose(final IndexShardWriter writer, final boolean leased) {
            return recordWriterClose(writer, leased);
        }
    };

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
                                     final IndexShardLeases indexShardLeases,
                                     final IndexShardCommitRecorder commitRecorder) {
        this(nodeInfo,
                indexWriterConfigProvider,
                luceneIndexDocCache,
                indexShardDao,
                executorProvider,
                taskContextFactory,
                securityContext,
                pathCreator,
                luceneProviderFactoryProvider,
                indexShardLeases,
                commitRecorder,
                System::currentTimeMillis);
    }

    /// Creates the slot map with the given clock, for tests of the sweep.
    ///
    /// @param nodeInfo                      This node.
    /// @param indexWriterConfigProvider     The writer settings.
    /// @param luceneIndexDocCache           The indexes.
    /// @param indexShardDao                 The shards.
    /// @param executorProvider              Gives the pool that flushes and closes run on.
    /// @param taskContextFactory            Makes the contexts flushes and closes run in.
    /// @param securityContext               Runs work as the processing user.
    /// @param pathCreator                   Finds the shards' directories.
    /// @param luceneProviderFactoryProvider Makes writers for each Lucene version.
    /// @param indexShardLeases              The leases this node holds on shards on shared volumes.
    /// @param commitRecorder                Records what each writer has committed.
    /// @param clock                         Gives the time in epoch milliseconds.
    IndexShardWriterCacheImpl(final NodeInfo nodeInfo,
                              final Provider<IndexWriterConfig> indexWriterConfigProvider,
                              final LuceneIndexDocCache luceneIndexDocCache,
                              final IndexShardDao indexShardDao,
                              final ExecutorProvider executorProvider,
                              final TaskContextFactory taskContextFactory,
                              final SecurityContext securityContext,
                              final PathCreator pathCreator,
                              final Provider<LuceneProviderFactory> luceneProviderFactoryProvider,
                              final IndexShardLeases indexShardLeases,
                              final IndexShardCommitRecorder commitRecorder,
                              final LongSupplier clock) {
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
        this.clock = clock;

        // A shard whose lease has gone must not be written to again. Closing its writer discards what it has
        // not committed, as the writer finds the lease is no longer held.
        indexShardLeases.setLostLeaseHandler(this::onLostLease);
    }

    // Called on the thread that renews leases, which must not wait for a close, so the writer is closed on
    // another thread.
    private void onLostLease(final long indexShardId) {
        runInBackground("Closing writer", () -> dropWriterOfLostLease(indexShardId));
    }

    /// Closes the writer of a shard whose lease has been lost. If the lease is held again by then, the writer
    /// is a new one with a lease of its own, and is left alone.
    ///
    /// @param indexShardId The id of the shard.
    void dropWriterOfLostLease(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        if (slot != null && !indexShardLeases.isHeld(indexShardId)) {
            // Checked again once any open under way has ended, as the writer it opens has a lease of its own.
            slot.closeUnless(() -> indexShardLeases.isHeld(indexShardId));
        }
    }

    @Override
    public Optional<IndexShardWriter> getIfPresent(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        return slot == null
                ? Optional.empty()
                : slot.writerForSearch();
    }

    @Override
    public <T> T withWriter(final long indexShardId, final Function<IndexShardWriter, T> action) {
        while (true) {
            final ShardSlot slot = slots.computeIfAbsent(indexShardId, this::createSlot);
            try {
                return slot.use(action);
            } catch (final SlotRetiredException e) {
                // The sweep dropped it from the map just now. A new one takes its place.
                slots.remove(indexShardId, slot);
            }
        }
    }

    @Override
    public boolean hasWriter(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        return slot != null && slot.hasWriter();
    }

    @Override
    public boolean commit(final long indexShardId) {
        while (true) {
            final ShardSlot slot = slots.computeIfAbsent(indexShardId, this::createSlot);
            final Optional<IndexShardWriter> opened;
            // Read before the open, which is not a use, so that a use since shows.
            final long lastUsedMs = slot.getLastUsedMs();
            try {
                opened = slot.openIfClosed();
            } catch (final SlotRetiredException e) {
                // The sweep dropped it from the map just now. A new one takes its place.
                slots.remove(indexShardId, slot);
                continue;
            }
            // A writer being opened by another thread is not waited for. Its own flushes commit the shard.
            try {
                return flush(slot);
            } finally {
                // Left open if indexing has started to use it meanwhile.
                opened.ifPresent(writer -> slot.closeIfIdle(writer, lastUsedMs));
            }
        }
    }

    private ShardSlot createSlot(final long indexShardId) {
        return new ShardSlot(indexShardId, lifecycle, clock);
    }

    /// @param indexShardId The id of the shard.
    /// @return True if this node has a slot for the shard, i.e. has not forgotten it.
    boolean hasSlot(final long indexShardId) {
        return slots.containsKey(indexShardId);
    }

    /// @param indexShardId The id of the shard.
    /// @return The state of the shard on this node, CLOSED if it has no slot.
    @Override
    public State getSlotState(final long indexShardId) {
        return getState(indexShardId);
    }

    /// @param indexShardId The shard.
    /// @return The state of its slot, which is closed if it has none.
    State getState(final long indexShardId) {
        return NullSafe.getOrElse(slots.get(indexShardId), ShardSlot::getState, State.CLOSED);
    }

    private OpenedWriter openForSlot(final long indexShardId) {
        if (stopping) {
            throw stoppingException(indexShardId);
        }
        final OpenedWriter opened = openWriter(indexShardId);
        if (stopping) {
            // Shutdown began while it was being opened, and may already have closed every writer it knows of,
            // so this one must not be left open.
            try {
                closeWriter(opened.writer(), opened.leased());
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
            }
            try {
                recordWriterClose(opened.writer(), opened.leased());
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
            } finally {
                // No slot holds this close, so no retry would clear it, and a later close of the shard would
                // take its failure as its own.
                failingCloseShardIds.remove(indexShardId);
            }
            throw stoppingException(indexShardId);
        }
        limitOpenWriters();
        return opened;
    }

    // Called as each writer opens, so that the most open writers is kept to between sweeps too, as the cache
    // this replaced did. Otherwise a burst of opens, e.g. reprocessing across many partitions, could hold far
    // more writers, each with its own buffer, than the limit allows until the next sweep.
    private void limitOpenWriters() {
        final int maxOpenWriters = indexWriterConfigProvider.get().getMaxOpenWriters();
        // The writer being opened is not OPEN yet, so the limit is reached if as many others are.
        if (countSlots(slot -> slot.getState() == State.OPEN) >= maxOpenWriters
            && limitingOpenWriters.compareAndSet(false, true)) {
            closeLeastUsedInBackground(null);
        }
    }

    // Called having set limitingOpenWriters, so that one thread at a time closes writers to keep to the limit.
    // Given the writers the sweep found open, leaving out the idle ones it is closing, it closes those over the
    // limit once. Otherwise it counts the writers open or being opened, and goes on until within the limit, as
    // writers that were being opened as it began, whose opens started no closer of their own, may since be
    // open.
    private void closeLeastUsedInBackground(final List<ShardSlot> sweptOpen) {
        final boolean queued = runInBackground("Closing least used writers", () -> {
            try {
                final int maxOpenWriters = indexWriterConfigProvider.get().getMaxOpenWriters();
                if (sweptOpen != null) {
                    closeLeastUsed(sweptOpen, sweptOpen.size(), maxOpenWriters);
                } else {
                    boolean keptToLimit;
                    do {
                        final int openCount = (int) countSlots(slot -> slot.getState() == State.OPEN
                                                                 || slot.getState() == State.OPENING);
                        final int excess = openCount - maxOpenWriters;
                        keptToLimit = closeLeastUsed(findOpenSlots(), openCount, maxOpenWriters) >= excess;
                        // Again while it closed some, in case more have opened meanwhile.
                    } while (keptToLimit && countSlots(slot -> slot.getState() == State.OPEN) > maxOpenWriters);
                }
            } finally {
                limitingOpenWriters.set(false);
            }
        });
        if (!queued) {
            limitingOpenWriters.set(false);
        }
    }

    private List<ShardSlot> findOpenSlots() {
        return slots.values()
                .stream()
                .filter(slot -> slot.getState() == State.OPEN)
                .toList();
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

    // A shard that can never be written to is broken, rather than a failure of this node, so that it is not
    // tried again and again.
    private void checkUsable(final IndexShard indexShard) {
        final long indexShardId = indexShard.getId();
        if (IndexShardStatus.CORRUPT.equals(indexShard.getStatus())) {
            throw new ShardBrokenException("Unable to open index shard " + indexShardId
                                           + " for writing as it is marked as corrupt");
        }
        final String corruptReason = corruptShardsToMark.get(indexShardId);
        if (corruptReason != null) {
            throw new ShardBrokenException("Unable to open index shard " + indexShardId
                                           + " for writing as it was found to be corrupt: " + corruptReason);
        }
        try {
            LuceneVersionUtil.getLuceneVersion(indexShard.getIndexVersion());
        } catch (final RuntimeException e) {
            // Not marked as corrupt, as it may have been written by a newer version of Stroom, e.g. on another
            // node of a cluster being upgraded, which can still write to it.
            throw new ShardBrokenException("Unable to open index shard " + indexShardId + " as its Lucene "
                                           + "version, " + indexShard.getIndexVersion() + ", is unknown", e);
        }
        if (!isWritable(indexShard)) {
            throw new ShardBrokenException("Unable to open index shard " + indexShardId + " for writing as its "
                                           + "Lucene version, " + indexShard.getIndexVersion() + ", is only read");
        }
    }

    // Only its own node can reach a shard on a local volume. Another node's is refused, so that the shard leaves
    // this node's working set and is replaced without counting, as nothing is wrong with it.
    private void checkReachable(final IndexShard indexShard) {
        final String thisNodeName = nodeInfo.getThisNodeName();
        if (!isOnSharedVolume(indexShard) && !Objects.equals(thisNodeName, indexShard.getNodeName())) {
            throw new ShardOfAnotherNodeException("Unable to open index shard " + indexShard.getId()
                                                  + " on node " + thisNodeName
                                                  + " as it is on a local volume of node "
                                                  + indexShard.getNodeName());
        }
    }

    // Marks a shard found unusable at open as corrupt, giving up the lease this process holds on it, if any.
    private void markCorrupt(final long indexShardId,
                             final String leaseInstanceId,
                             final ShardCorruptException corrupt) {
        LOGGER.error(() -> LogUtil.message("Marking index shard {} as corrupt: {}",
                indexShardId, corrupt.getMessage()), corrupt);
        if (!indexShardDao.markCorrupt(indexShardId, leaseInstanceId, corrupt.getMessage())) {
            LOGGER.warn("Unable to mark index shard {} as corrupt, as it has been deleted or another process "
                        + "holds its lease", indexShardId);
        }
    }

    private OpenedWriter openWriter(final long indexShardId) {
        LOGGER.debug(() -> "Opening " + indexShardId);
        return securityContext.asProcessingUserResult(() -> {
            final Optional<IndexShard> optional = indexShardDao.fetch(indexShardId);
            if (optional.isEmpty() || IndexShardStatus.DELETED.equals(optional.get().getStatus())) {
                // Gone, so it is never written to again.
                throw new ShardDeletedException("Unable to open index shard " + indexShardId
                                                + " as it has been deleted");
            }

            // Get the index fields.
            final IndexShard indexShard = optional.get();
            checkUsable(indexShard);
            checkReachable(indexShard);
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
            }
            try {
                if (!leased && !indexShardDao.setStatus(indexShardId, IndexShardStatus.OPENING)) {
                    // E.g. still marked as open after a restart, until it is reset, so it is waited for.
                    throw new ShardBusyException("Unable to set the status of index shard " + indexShardId
                                                 + " to OPENING as it is not closed");
                }

                final LuceneVersion luceneVersion = LuceneVersionUtil
                        .getLuceneVersion(indexShard.getIndexVersion());
                final LuceneProvider luceneProvider = luceneProviderFactoryProvider.get().get(luceneVersion);
                final IndexShardWriter writer = createWriterCheckedTwice(
                        luceneProvider,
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
                        throw new ShardDeletedException("Unable to mark index shard " + indexShardId
                                                        + " as open as it is no longer being opened, e.g. as "
                                                        + "it has been deleted");
                    }
                    LOGGER.debug(() -> LogUtil.message("Opened {} in {}ms",
                            indexShardId, System.currentTimeMillis() - writer.getCreationTime()));
                } catch (final RuntimeException e) {
                    // Nothing else has this writer. Left open it would keep Lucene's lock on the shard, so
                    // this process could not open it again.
                    writer.close();
                    throw e;
                }

                return new OpenedWriter(writer, leased);

            } catch (final RuntimeException e) {
                if (isNew && e instanceof ShardBrokenException) {
                    try {
                        // A new shard that is itself unusable is deleted at once. One that failed to open for
                        // a reason that is not its own, e.g. a volume that can't be written to or the
                        // database, is kept and set back to closed, to be tried again, so that a fault every
                        // new shard would meet does not make a new shard for every try.
                        LOGGER.error(() -> "Deleting new index shard because (" + e + ")", e);
                        try {
                            indexShardDao.logicalDelete(indexShardId, indexShardLeases.getInstanceId());
                        } finally {
                            if (leased) {
                                indexShardLeases.release(indexShardId, null);
                            }
                        }
                    } catch (final RuntimeException e2) {
                        LOGGER.error(() -> "Unable to delete new index shard (" + e2.getMessage() + ")", e2);
                    }

                } else if (e instanceof final ShardCorruptException corrupt) {
                    try {
                        markCorrupt(indexShardId, leased
                                ? indexShardLeases.getInstanceId()
                                : null, corrupt);
                        if (leased) {
                            // Given up in the same update.
                            indexShardLeases.forget(indexShardId);
                        }
                    } catch (final RuntimeException e2) {
                        LOGGER.error(() -> "Unable to mark index shard " + indexShardId + " as corrupt ("
                                           + e2.getMessage() + ")", e2);
                        resetOrReleaseQuietly(indexShardId, leased);
                    }
                } else {
                    // Something went wrong so set the shard state back to closed.
                    LOGGER.error(() -> "Error opening index shard " + indexShardId, e);
                    resetOrReleaseQuietly(indexShardId, leased);
                }

                throw e;
            }
        });
    }

    // A shard found corrupt is opened once more before it is taken to be, as a read that failed for a moment,
    // e.g. of a network volume, can look the same, and a shard marked as corrupt is never written to again.
    private IndexShardWriter createWriterCheckedTwice(final LuceneProvider luceneProvider,
                                                      final IndexShard indexShard,
                                                      final int maxDocsPerShard) {
        try {
            return luceneProvider.createIndexShardWriter(indexShard, maxDocsPerShard);
        } catch (final ShardCorruptException e) {
            LOGGER.warn(() -> LogUtil.message("Index shard {} was found to be corrupt, so it is being opened "
                                              + "again to check: {}", indexShard.getId(), e.getMessage()));
            return luceneProvider.createIndexShardWriter(indexShard, maxDocsPerShard);
        }
    }

    private void closeWriter(final IndexShardWriter indexShardWriter, final boolean leased) {
        final long indexShardId = indexShardWriter.getIndexShardId();
        securityContext.asProcessingUser(() -> {
            LOGGER.debug(() -> "Closing " + indexShardId);
            // Set the status of the shard to closing so it won't be used again immediately. Not if the shard's
            // lease has been lost, as the shard may by now have been taken from this node and be another
            // node's to set the status of. The update checks the lease too, as this process may pause after
            // the check here for long enough to lose it.
            if (!leased || indexShardLeases.isHeld(indexShardId)) {
                try {
                    indexShardDao.markClosing(indexShardId, indexShardLeases.getInstanceId());
                } catch (final RuntimeException e) {
                    // The writer is closed all the same.
                    LOGGER.error("Unable to mark index shard {} as closing", indexShardId, e);
                }
            }
            indexShardWriter.close();
        });
    }

    // Records the close, and if it was clean what it made safe, all in one transaction, and gives up the lease
    // if there is one so that any node may write to the shard next. If the database can't be reached the slot
    // stays CLOSING, and the sweep tries again.
    private boolean recordWriterClose(final IndexShardWriter indexShardWriter, final boolean leased) {
        final long indexShardId = indexShardWriter.getIndexShardId();
        return securityContext.asProcessingUserResult(() -> {
            if (indexShardWriter.getWriterId() == null) {
                resetOrRelease(indexShardId, getPruneCommitsDelayMs(indexShardWriter), leased);
                return true;
            }
            final PendingClose close = new PendingClose(
                    indexShardId,
                    indexShardWriter.getWriterId(),
                    leased,
                    leased
                            ? indexShardLeases.getInstanceId()
                            : null,
                    getPruneCommitsDelayMs(indexShardWriter),
                    indexShardWriter.isClosedCleanly(),
                    indexShardWriter.getCorruptReason());
            if (tryCloseInDatabase(close)) {
                failingCloseShardIds.remove(indexShardId);
                return true;
            }
            if (failingCloseShardIds.add(indexShardId)) {
                scheduleCloseRetry(indexShardId, CLOSE_RETRY_FIRST_WAIT_MS);
            }
            // Tried for as long as the lease lasts, however long it is set to be (R7). Once it has lapsed
            // another node can take the shard, and what the writer had is counted as lost. A shard on a local
            // volume has no lease to lapse, so its close is tried until it is recorded.
            if (leased && !indexShardLeases.isHeld(indexShardId)) {
                giveUpClose(close);
                failingCloseShardIds.remove(indexShardId);
                return true;
            }
            return false;
        });
    }

    private void scheduleCloseRetry(final long indexShardId, final long waitMs) {
        try {
            closeRetryExecutor.schedule(() -> {
                try {
                    final ShardSlot slot = slots.get(indexShardId);
                    if (slot != null && !slot.retryRecordClose() && slot.hasUnrecordedClose()) {
                        scheduleCloseRetry(indexShardId, Math.min(waitMs * 2, CLOSE_RETRY_LONGEST_WAIT_MS));
                    }
                } catch (final RuntimeException e) {
                    LOGGER.error(e::getMessage, e);
                }
            }, waitMs, TimeUnit.MILLISECONDS);
        } catch (final RuntimeException e) {
            // E.g. after shutdown. The sweep, or the next start, deals with it.
            LOGGER.debug(() -> LogUtil.message("Unable to schedule another try at recording the close of "
                                               + "index shard {}: {}", indexShardId, LogUtil.exceptionMessage(e)));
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
                    close.clean(),
                    close.corruptReason());
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Unable to record the close of index shard {}. Will try again: {}",
                    indexShardId, LogUtil.exceptionMessage(e)), e);
            return false;
        }

        if (result.isPresent()) {
            if (close.corruptReason() != null) {
                LOGGER.error(() -> LogUtil.message("Marked index shard {} as corrupt: {}",
                        indexShardId, close.corruptReason()));
            }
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
        if (close.corruptReason() != null) {
            // Marked by the sweep once the database can be reached, and not opened here meanwhile.
            corruptShardsToMark.put(close.indexShardId(), close.corruptReason());
        }
        // No longer renewed, so the lease lapses, the shard is taken and its rows are found to be lost.
        indexShardLeases.forget(close.indexShardId());
    }

    // Marks the corrupt shards whose closes could not be recorded. A shard is marked once its lease is this
    // process's or no one's, e.g. once the lease has lapsed. Another process holding it finds the corruption
    // itself.
    private void markGivenUpCorruptShards() {
        corruptShardsToMark.forEach((indexShardId, reason) -> {
            try {
                if (indexShardDao.markCorrupt(indexShardId, indexShardLeases.getInstanceId(), reason)) {
                    LOGGER.error(() -> LogUtil.message("Marked index shard {} as corrupt: {}", indexShardId, reason));
                    corruptShardsToMark.remove(indexShardId);
                } else if (indexShardDao.fetch(indexShardId)
                        .map(IndexShard::getStatus)
                        .filter(status -> status != IndexShardStatus.DELETED && status != IndexShardStatus.CORRUPT)
                        .isEmpty()) {
                    // Gone, or already marked, e.g. by the process that held it.
                    corruptShardsToMark.remove(indexShardId);
                }
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Unable to mark index shard {} as corrupt yet: {}",
                        indexShardId, LogUtil.exceptionMessage(e)));
            }
        });
    }

    private static boolean isOnSharedVolume(final IndexShard indexShard) {
        return NullSafe.test(indexShard.getVolume(), IndexVolume::isShared);
    }

    // Marks a shard as closed. A shard on a local volume is simply reset. One on a shared volume has its
    // lease given up in the same update, and only if this process still holds it.
    private void resetOrReleaseQuietly(final long indexShardId, final boolean leased) {
        try {
            resetOrRelease(indexShardId, null, leased);
        } catch (final RuntimeException e) {
            LOGGER.error(() -> "Unable to reset index shard (" + e.getMessage() + ")", e);
        }
    }

    private void resetOrRelease(final long indexShardId, final Long pruneCommitsDelayMs, final boolean leased) {
        if (leased) {
            indexShardLeases.release(indexShardId, pruneCommitsDelayMs);
        } else {
            indexShardDao.reset(indexShardId);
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
        // Held by the slot, so that this node does not open a writer for the shard meanwhile. If it has one
        // open, that writer prunes the shard itself.
        slots.computeIfAbsent(indexShardId, this::createSlot).runWhileClosed(() -> {
            // The shard is unleased, so any node may prune it, but only one at a time, and not while
            // another node is writing to it. Holding the lease ensures both. If it can't be claimed
            // another node is pruning it or has opened it, and the writer it opens will do the job.
            if (!indexShardLeases.claim(indexShardId)) {
                return;
            }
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
        });
    }

    @Override
    public void flush(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        if (slot != null) {
            LOGGER.debug(() -> "Flush index shard " + indexShardId);
            flush(slot);
        }
    }

    @Override
    public void flushInBackground(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        if (slot == null || slot.getState() != State.OPEN) {
            return;
        }
        if (flushStartMs.putIfAbsent(indexShardId, FLUSH_QUEUED) != null) {
            // The flush under way may have begun before the latest documents were added, so another follows
            // it. It may have ended just now, before it could see this, so try once more to start one.
            flushAgainShardIds.add(indexShardId);
            if (flushStartMs.putIfAbsent(indexShardId, FLUSH_QUEUED) != null) {
                return;
            }
            flushAgainShardIds.remove(indexShardId);
        }
        final boolean queued = runInBackground("Flushing writer", () -> {
            try {
                // Timed from now, as it may have waited behind other work, e.g. closes.
                flushStartMs.put(indexShardId, clock.getAsLong());
                flush(slot);
            } finally {
                endFlush(indexShardId);
            }
        });
        if (!queued) {
            endFlush(indexShardId);
        }
    }

    // Called when any background flush of a shard ends, however it ends. Starts the one asked for while it ran.
    private void endFlush(final long indexShardId) {
        flushStartMs.remove(indexShardId);
        if (flushAgainShardIds.remove(indexShardId)) {
            flushInBackground(indexShardId);
        }
    }

    // Flushes the writer if it is open, without counting as a use. A writer that the flush finds unusable can
    // take no more documents, so it is closed.
    // Says whether the writer was open to flush.
    private boolean flush(final ShardSlot slot) {
        final long startMs = clock.getAsLong();
        final AtomicReference<IndexShardWriter> unusable = new AtomicReference<>();
        try {
            return slot.useIfOpen(writer -> {
                try {
                    writer.flush();
                    if (!writer.isLastFlushFailed()) {
                        // Otherwise the sweep tries again, as the documents are still not committed.
                        slot.flushed(startMs);
                    }
                } finally {
                    if (writer.isUnusable()) {
                        unusable.set(writer);
                    }
                }
                return Boolean.TRUE;
            }).isPresent();
        } finally {
            final IndexShardWriter writer = unusable.get();
            if (writer != null) {
                runInBackground("Closing writer", () -> slot.closeIfCurrent(writer));
            }
        }
    }

    /// @return True if shutdown has begun.
    boolean isStopping() {
        return stopping;
    }

    /// @param indexShardId The id of the index shard.
    /// @return True if a background flush of it is running or queued.
    boolean isFlushing(final long indexShardId) {
        return flushStartMs.containsKey(indexShardId);
    }

    /// Run every minute by the job Index Writer Cache Sweep (D4). For each shard of this node it:
    ///
    /// - tries again to record a close that could not be recorded;
    /// - closes a writer that has been idle for `idleClose`;
    /// - flushes a writer that has been used since its last flush, once it has been idle for `idleFlush` or
    ///   its last commit is `maxCommitAge` old;
    /// - forgets a shard with no writer, or a broken one once it has been broken for `idleClose`.
    ///
    /// It then closes the writers used least lately if more than `maxOpenWriters` are open, warns of flushes
    /// that have run for longer than `flushTimeout`, and starts a prune of the replaced commits of closed
    /// shards in the background, unless the last has still to finish.
    @Override
    public void sweep() {
        final IndexWriterConfig config = indexWriterConfigProvider.get();
        final long nowMs = clock.getAsLong();
        final long idleFlushMs = config.getIdleFlush().toMillis();
        final long idleCloseMs = config.getIdleClose().toMillis();
        final long maxCommitAgeMs = config.getMaxCommitAge().toMillis();
        final List<ShardSlot> open = new ArrayList<>();

        slots.forEach((indexShardId, slot) -> {
            if (slot.hasUnrecordedClose()) {
                slot.retryRecordClose();
            } else if (slot.getState() == State.OPEN) {
                final long idleMs = nowMs - slot.getLastUsedMs();
                if (idleMs >= idleCloseMs) {
                    LOGGER.debug("Closing index shard {} as it has been idle for {}ms", indexShardId, idleMs);
                    final long lastUsedMs = nowMs - idleMs;
                    // Left open if used meanwhile, e.g. by a document that arrived as the sweep ran.
                    runInBackground("Closing writer", () -> slot.closeIfIdle(lastUsedMs));
                } else {
                    open.add(slot);
                    if (slot.hasUnflushedUse()
                        && (idleMs >= idleFlushMs || nowMs - slot.getLastFlushedMs() >= maxCommitAgeMs)) {
                        flushInBackground(indexShardId);
                    }
                }
            } else if (slot.getState() == State.CLOSED || slot.getState() == State.BROKEN) {
                // A broken slot is kept for a while, as it keeps the working sets from taking its shard, which
                // may not be marked as corrupt, e.g. if its Lucene version is unknown, or marking it failed.
                slots.computeIfPresent(indexShardId, (k, v) -> v == slot && slot.retire(nowMs - idleCloseMs)
                        ? null
                        : v);
            }
        });

        if (open.size() > config.getMaxOpenWriters() && limitingOpenWriters.compareAndSet(false, true)) {
            closeLeastUsedInBackground(open);
        }
        markGivenUpCorruptShards();
        warnOfSlowFlushes(config.getFlushTimeout(), nowMs);
        pruneInBackground();
    }

    // Starts a prune of replaced commits, unless one is already queued or running, e.g. as it has hung on a
    // volume that can't be reached.
    private void pruneInBackground() {
        if (!pruning.compareAndSet(false, true)) {
            LOGGER.debug("Not pruning replaced commits as an earlier prune has still to finish");
            return;
        }
        try {
            pruneExecutor.execute(() -> {
                try {
                    LOGGER.logDurationIfDebugEnabled(
                            (Runnable) this::pruneReplacedCommits,
                            "pruneReplacedCommits()");
                } finally {
                    pruning.set(false);
                }
            });
        } catch (final RejectedExecutionException e) {
            // After shutdown.
            pruning.set(false);
            LOGGER.debug("Not pruning replaced commits as this node is stopping");
        }
    }

    // Closes the writers used least lately, of the given open ones not in use, until no more than the most
    // allowed are open. A writer in use is never closed to keep to the limit, which is exceeded instead, with a
    // warning. Says how many it closed.
    private int closeLeastUsed(final List<ShardSlot> open, final int openCount, final int maxOpenWriters) {
        final int excess = openCount - maxOpenWriters;
        int closed = 0;
        if (excess > 0) {
            LOGGER.debug("Closing {} writers as more than {} are open", excess, maxOpenWriters);
            // Sorted on a copy of when each was last used, as uses change it meanwhile, and a sort whose
            // order changes under it may fail.
            final List<LastUse> leastUsedFirst = open.stream()
                    .map(slot -> new LastUse(slot, slot.getLastUsedMs()))
                    .sorted(Comparator.comparingLong(LastUse::lastUsedMs))
                    .toList();
            for (final LastUse lastUse : leastUsedFirst) {
                if (closed >= excess) {
                    break;
                }
                if (lastUse.slot().closeIfIdle(lastUse.lastUsedMs())) {
                    closed++;
                }
            }
            if (closed < excess) {
                final int stillOpen = openCount - closed;
                LOGGER.warn("{} index shard writers are open, more than the most allowed of {}, as the others are "
                            + "in use. Configure this with property stroom.index.writer.maxOpenWriters",
                        stillOpen, maxOpenWriters);
            }
        }
        return closed;
    }

    private void warnOfSlowFlushes(final StroomDuration flushTimeout, final long nowMs) {
        // Zero or negative means no limit.
        if (flushTimeout.isZero() || flushTimeout.getDuration().isNegative()) {
            return;
        }
        final long limitMs = flushTimeout.toMillis();
        final List<Long> slow = flushStartMs.entrySet()
                .stream()
                .filter(entry -> entry.getValue() != FLUSH_QUEUED && nowMs - entry.getValue() >= limitMs)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
        if (!slow.isEmpty()) {
            // The flushes carry on, so nothing is lost, and a commit of a large shard can be slow.
            LOGGER.warn(() -> LogUtil.message(
                    "Index shard(s) {} have been flushing for longer than {}. Later flushes of these shards " +
                    "are skipped until they finish. Configure this with property " +
                    "stroom.index.writer.flushTimeout",
                    slow,
                    flushTimeout));
        }
    }

    @Override
    public boolean delete(final long indexShardId) {
        if (indexShardDao.logicalDelete(indexShardId, indexShardLeases.getInstanceId())) {
            LOGGER.debug("Deleted {}", indexShardId);
            final ShardSlot slot = slots.get(indexShardId);
            if (slot != null) {
                runInBackground("Closing writer", () -> slot.close());
            }
            return true;
        } else if (indexShardDao.isLeased(indexShardId)) {
            // Another node is writing to it, and would not know it had been deleted.
            LOGGER.info("Index shard {} not deleted as another node holds the lease on it", indexShardId);
        } else {
            LOGGER.debug("Index shard {} not deleted as it no longer exists", indexShardId);
        }
        return false;
    }

    @Override
    public void closeIfCurrent(final IndexShardWriter indexShardWriter) {
        final ShardSlot slot = slots.get(indexShardWriter.getIndexShardId());
        if (slot != null) {
            runInBackground("Closing writer", () -> slot.closeIfCurrent(indexShardWriter));
        }
    }

    // Runs work on the pool, as the processing user. Returns false if it could not be queued.
    private boolean runInBackground(final String taskName, final Runnable work) {
        try {
            final Runnable runnable = securityContext.asProcessingUserResult(() -> taskContextFactory.context(
                    taskName,
                    TerminateHandlerFactory.NOOP_FACTORY,
                    taskContext -> {
                        try {
                            work.run();
                        } catch (final RuntimeException e) {
                            LOGGER.error(e::getMessage, e);
                        }
                    }));
            executor.execute(runnable);
            return true;
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Unable to start '{}': {}", taskName, LogUtil.exceptionMessage(e)),
                    e);
            return false;
        }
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

    @Override
    public synchronized void closeAll() {
        securityContext.asProcessingUser(() -> {
            LOGGER.info(() -> "Closing all index shard writers");
            try {
                closeAllAndWait();
            } catch (final UncheckedInterruptedException e) {
                LOGGER.error(e::getMessage, e);
                // Continue to interrupt this thread.
                Thread.currentThread().interrupt();
            }
        });
    }

    @Override
    public synchronized void shutdown() {
        securityContext.asProcessingUser(() -> {
            LOGGER.info(() -> "Index shard writer cache shutdown");
            stopping = true;
            LOGGER.logDurationIfDebugEnabled(() -> {
                try {
                    closeAllAndWait();
                    closeRetryExecutor.shutdownNow();
                    pruneExecutor.shutdownNow();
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

    // Closes every writer, waiting for them for no longer than the shutdown timeout, and for the closes that
    // can't be recorded for a while.
    private void closeAllAndWait() {
        // Close every writer. One being opened is closed by its open, which sees that this node is
        // stopping.
        slots.values().forEach(slot -> runInBackground("Closing writer", () -> slot.close()));

        // Report on closing progress. Closes whose recording is being tried again are waited for only
        // a while, as the database may be down for longer.
        final long giveUpPendingAtMs = System.currentTimeMillis() + SHUTDOWN_PENDING_CLOSE_WAIT.toMillis();
        if (countSlots(ShardSlot::hasWriter) > 0 || countSlots(ShardSlot::hasUnrecordedClose) > 0) {
            // Create a scheduled executor for us to continually log index shard writer action progress.
            try (final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor()) {
                // Start logging action progress.
                executor.scheduleAtFixedRate(() ->
                                LOGGER.info(() -> "Waiting for "
                                                  + countSlots(ShardSlot::hasWriter)
                                                  + " index shards to close and the closes of "
                                                  + countSlots(ShardSlot::hasUnrecordedClose)
                                                  + " to be recorded"),
                        10,
                        10,
                        TimeUnit.SECONDS);

                waitForWritersToClose(giveUpPendingAtMs);
                // Shut down the progress logging executor.
                executor.shutdown();
            }
        }
        final List<Long> unrecorded = findSlots(ShardSlot::hasUnrecordedClose);
        if (!unrecorded.isEmpty()) {
            // The shards stay marked open, so the node resets them as it starts, and what their
            // writers had is then found to be lost and indexed again.
            LOGGER.warn(() -> LogUtil.message("Gave up recording the close of index shards {} as the "
                                              + "database could not be reached", unrecorded));
        }
    }

    private long countSlots(final Predicate<ShardSlot> predicate) {
        return slots.values().stream().filter(predicate).count();
    }

    private List<Long> findSlots(final Predicate<ShardSlot> predicate) {
        return slots.values()
                .stream()
                .filter(predicate)
                .map(ShardSlot::getIndexShardId)
                .sorted()
                .toList();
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
        long nextRetryMs = 0;

        while (countSlots(ShardSlot::hasWriter) > 0
               || (countSlots(ShardSlot::hasUnrecordedClose) > 0
                   && System.currentTimeMillis() < giveUpPendingAtMs)) {
            if (countSlots(ShardSlot::hasWriter) > 0 && hasLimit && System.nanoTime() - startNanos >= limitNanos) {
                LOGGER.error(() -> LogUtil.message(
                        "Gave up waiting for index shard(s) {} to close after {}. Documents added to them " +
                        "since their last flush may be lost. Their status is reset when this node next " +
                        "starts. Configure this with property " +
                        "stroom.index.writer.shutdownTimeout",
                        findSlots(ShardSlot::hasWriter),
                        shutdownTimeout));
                return;
            }
            if (System.currentTimeMillis() >= nextRetryMs) {
                // A writer whose open was ending as the closes were asked for is open now, and its open may
                // not have seen that the node is stopping, so it is asked to close again.
                slots.values().forEach(slot -> {
                    if (slot.getState() == State.OPEN) {
                        runInBackground("Closing writer", () -> slot.close());
                    }
                });
                // The sweep no longer runs, so the closes that could not be recorded are tried again here.
                slots.values().forEach(ShardSlot::retryRecordClose);
                nextRetryMs = System.currentTimeMillis() + 1_000;
            }
            ThreadUtil.sleep(hasLimit
                    ? Math.max(1, Math.min(100, TimeUnit.NANOSECONDS.toMillis(limitNanos)))
                    : 100);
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


    // A slot, with when it was last used as it was when the sweep looked.
    private record LastUse(ShardSlot slot, long lastUsedMs) {

    }


    // --------------------------------------------------------------------------------


    // A writer's close to be recorded, with all that is needed to record it.
    private record PendingClose(long indexShardId,
                                String writerId,
                                boolean leased,
                                String leaseInstanceId,
                                Long pruneCommitsDelayMs,
                                boolean clean,
                                String corruptReason) {

    }
}
