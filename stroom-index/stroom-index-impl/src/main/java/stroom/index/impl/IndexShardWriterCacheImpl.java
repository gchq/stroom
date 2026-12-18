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
import stroom.index.impl.ShardSlot.OpenResult;
import stroom.index.impl.ShardSlot.Operation;
import stroom.index.impl.ShardSlot.Record;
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
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TerminateHandlerFactory;
import stroom.util.HasHealthCheck;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.io.PathCreator;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import com.codahale.metrics.health.HealthCheck;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/// The shard slots of this node, one for each shard it writes to or has lately written to (D1). Each slot owns
/// its shard's writer. This class opens, closes and records the closes of writers for the slots, and runs the
/// sweep that flushes and closes them (D4).
@Singleton
public class IndexShardWriterCacheImpl implements IndexShardWriterCache, HasHealthCheck {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardWriterCacheImpl.class);

    // How soon a record that failed is first tried again, doubling up to the longest wait (D4).
    private static final Duration RECORD_FIRST_WAIT = Duration.ofSeconds(1);
    private static final Duration RECORD_LONGEST_WAIT = Duration.ofMinutes(1);
    // How long shutdown waits for the records still being tried.
    private static final Duration SHUTDOWN_RECORD_WAIT = Duration.ofMinutes(1);
    // The most closed shards due to have their replaced commits removed that one sweep finds.
    private static final int PRUNE_BATCH_SIZE = 1000;
    // How long a purge in one run waits before it tries a busy shard again.
    private static final Duration PURGE_RETRY_WAIT = Duration.ofMillis(100);
    // How often the sweep warns of a slot whose work has hung: a little under the job's one minute, so that a
    // sweep that starts a moment early still warns.
    private static final Duration HANG_WARNING_INTERVAL = Duration.ofSeconds(55);
    // The shortest time since the last sweep that is late, whatever maxCommitAge is, as the job runs every
    // minute.
    private static final Duration MIN_SWEEP_LATENESS = Duration.ofMinutes(2);
    // How many flushes and closes may commit at once on each volume, so that a node with hundreds of open
    // writers doesn't flood a volume, and a volume that hangs holds up only its own shards (D4).
    static final int COMMIT_PERMITS_PER_VOLUME = 8;
    // How often the warnings that the most writers are open are given.
    private static final Duration CEILING_WARNING_INTERVAL = Duration.ofMinutes(10);
    // Set while a slot's operation runs on the thread that asked for it, as no thread could be started.
    private static final ThreadLocal<Boolean> RUNNING_REFUSED_WORK = ThreadLocal.withInitial(() -> false);

    private final NodeInfo nodeInfo;
    private final LuceneIndexDocCache luceneIndexDocCache;
    private final IndexShardDao indexShardDao;
    private final Map<Long, ShardSlot> slots = new ConcurrentHashMap<>();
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
    private volatile Duration firstRecordWait = RECORD_FIRST_WAIT;
    private volatile Duration longestRecordWait = RECORD_LONGEST_WAIT;
    private volatile Duration shutdownRecordWait = SHUTDOWN_RECORD_WAIT;
    // Guards the prunes due and the volumes pruning.
    private final Object pruneLock = new Object();
    // The closed shards the last sweep found due to be pruned, by volume, in the order to try them. Replaced by
    // each sweep whose query succeeds.
    private Map<Integer, Deque<IndexShard>> duePrunes = new HashMap<>();
    // The volumes with a prune running, of which there is at most one each, so that a volume that hangs holds up
    // only its own prunes (D5).
    private final Set<Integer> pruningVolumes = new HashSet<>();
    // The volumes last found suspect, so that a warning is logged as each becomes so. Guarded by itself.
    private final Set<Integer> suspectVolumeIds = new HashSet<>();
    // When the sweep last ran, so that a sweep that has stopped running is seen, e.g. as its job is disabled.
    private volatile long lastSweepMs;
    // When the sweep last warned that each shard's work has hung, so that it warns at most once a minute each.
    private final Map<Long, Long> hangWarnedMs = new ConcurrentHashMap<>();
    // When the sweep last warned that each shard's operation has waited too long for a permit.
    private final Map<Long, Long> permitWaitWarnedMs = new ConcurrentHashMap<>();
    // The writer permits, twice maxOpenWriters, which hold the ceiling on open writers (D4).
    private final Permits writerPermits;
    // Each volume's commit permits, by volume id, with -1 for a volume not known.
    private final Map<Integer, Permits> commitPermits = new ConcurrentHashMap<>();
    // The asks for closes to make way for opens waiting for a writer permit, while one thread makes them.
    private final AtomicInteger ceilingCloseAsks = new AtomicInteger();
    // When the warnings that the most writers are open were last given.
    private final AtomicLong ceilingWarnedMs = new AtomicLong(Long.MIN_VALUE / 2);
    private final AtomicLong overLimitWarnedMs = new AtomicLong(Long.MIN_VALUE / 2);
    // Set while a close of the least used writers, queued as a writer opened, has still to run.
    private final AtomicBoolean limitingOpenWriters = new AtomicBoolean();
    // What the slots call on to do their work. Not exposed, as only a slot may do so.
    private final ShardSlot.Operations operations = new ShardSlot.Operations() {
        @Override
        public OpenResult open(final long indexShardId, final FileCalls fileCalls) {
            return openForSlot(indexShardId, fileCalls);
        }

        @Override
        public void close(final IndexShardWriter writer, final boolean leased, final boolean rollback) {
            closeWriter(writer, leased, rollback);
        }

        @Override
        public Record recordClose(final IndexShardWriter writer, final boolean leased, final String corruptReason) {
            return recordWriterClose(writer, leased, corruptReason);
        }

        @Override
        public boolean isStopping() {
            return stopping;
        }

        @Override
        public boolean isLeaseUntrusted(final long indexShardId) {
            return indexShardLeases.isUntrusted(indexShardId);
        }

        @Override
        public void start(final String name, final Runnable work) {
            startOperation(name, work);
        }

        @Override
        public Permits getWriterPermits() {
            return writerPermits;
        }

        @Override
        public Permits getCommitPermits(final Integer volumeId) {
            return IndexShardWriterCacheImpl.this.getCommitPermits(volumeId);
        }

        @Override
        public void onWaitingForWriterPermit() {
            warnAtCeiling();
            askCeilingCloses();
        }

        @Override
        public Duration getFirstRecordWait() {
            return firstRecordWait;
        }

        @Override
        public Duration getLongestRecordWait() {
            return longestRecordWait;
        }
    };

    @Inject
    public IndexShardWriterCacheImpl(final NodeInfo nodeInfo,
                                     final Provider<IndexWriterConfig> indexWriterConfigProvider,
                                     final LuceneIndexDocCache luceneIndexDocCache,
                                     final IndexShardDao indexShardDao,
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
                IndexShardWriterCacheImpl::startDaemonThread,
                taskContextFactory,
                securityContext,
                pathCreator,
                luceneProviderFactoryProvider,
                indexShardLeases,
                commitRecorder,
                System::currentTimeMillis);
    }

    /// Creates the slot map with the given way to start operations and clock, for tests.
    ///
    /// @param nodeInfo                      This node.
    /// @param indexWriterConfigProvider     The writer settings.
    /// @param luceneIndexDocCache           The indexes.
    /// @param indexShardDao                 The shards.
    /// @param executor                      Starts each of the slots' operations on a thread of its own.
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
                              final Executor executor,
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
        this.executor = executor;
        this.taskContextFactory = taskContextFactory;
        this.securityContext = securityContext;
        this.pathCreator = pathCreator;
        this.luceneProviderFactoryProvider = luceneProviderFactoryProvider;
        this.indexShardLeases = indexShardLeases;
        this.commitRecorder = commitRecorder;
        this.clock = clock;
        this.lastSweepMs = clock.getAsLong();
        this.writerPermits = new Permits(getWriterPermitCount(indexWriterConfigProvider.get()));

        // A shard whose lease has gone must not be written to again. Closing its writer discards what it has
        // not committed, as the writer finds the lease is no longer held.
        indexShardLeases.setLostLeaseHandler(this::onLostLease);
    }

    // Called on the thread that renews leases, which must not wait for a close. Asking the slot to close never
    // waits, as the close runs as the slot's own operation.
    private void onLostLease(final long indexShardId) {
        dropWriterOfLostLease(indexShardId);
    }

    /// Closes the writer of a shard whose lease has been lost. If the lease is held again by then, the writer
    /// is a new one with a lease of its own, and is left alone.
    ///
    /// @param indexShardId The id of the shard.
    void dropWriterOfLostLease(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        if (slot != null && !indexShardLeases.isHeld(indexShardId)) {
            // Checked again once any open under way has ended, as the writer it opens has a lease of its own.
            // A rollback, as nothing may be committed without the lease, so it needs no commit permit and takes
            // the place of a commit waiting for one (D8).
            slot.requestRollbackUnless(() -> indexShardLeases.isHeld(indexShardId));
        }
    }

    /// Sets how long records wait between tries, for tests that make the database fail many times.
    ///
    /// @param first   How long after the first failure.
    /// @param longest The longest wait, which the wait doubles up to.
    void setRecordWaits(final Duration first, final Duration longest) {
        this.firstRecordWait = first;
        this.longestRecordWait = longest;
    }

    /// @return The writer permits, which hold the ceiling on open writers, for tests.
    Permits getWriterPermits() {
        return writerPermits;
    }

    /// @param volumeId The volume, or null for a shard whose volume is not known.
    /// @return The permits to commit to the shards of a volume, made if there are none yet, for tests.
    Permits getCommitPermits(final Integer volumeId) {
        return commitPermits.computeIfAbsent(volumeId == null
                ? -1
                : volumeId, k -> new Permits(COMMIT_PERMITS_PER_VOLUME));
    }

    /// Sets how long shutdown waits for records once every writer has closed, for tests.
    ///
    /// @param shutdownRecordWait How long.
    void setShutdownRecordWait(final Duration shutdownRecordWait) {
        this.shutdownRecordWait = shutdownRecordWait;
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
    public void runPurge(final long indexShardId, final Runnable purge) {
        final ShardSlot slot = slots.get(indexShardId);
        if (slot == null) {
            throw new ShardBusyException("Unable to purge index shard " + indexShardId + " as it is not open");
        }
        slot.purge(purge);
    }

    @Override
    public boolean commit(final long indexShardId) {
        final ShardSlot slot = slots.computeIfAbsent(indexShardId, this::createSlot);
        // Read before the open, which is not a use, so that a use since shows.
        final long lastUsedMs = slot.getLastUsedMs();
        // Only an open the commit starts itself is closed again. One under way was asked for by a use, which is
        // about to use the writer.
        final boolean openedHere = slot.getState() == State.CLOSED && slot.getRunning() == null;
        // An open under way is waited for too, as until it ends a flush has nothing to commit, and the waiting
        // purges the commit makes would not be made.
        if (slot.getState() == State.CLOSED && !awaitResult(slot.requestOpen(), "the open")) {
            // Busy, e.g. being pruned or its close recorded, or the open failed. Tried again later.
            return false;
        }
        try {
            return awaitResult(slot.requestFlush(), "the commit");
        } finally {
            if (openedHere) {
                // Left open if indexing has started to use it meanwhile.
                slot.offerClose(null, lastUsedMs);
            }
        }
    }

    @Override
    public boolean purgeInOneRun(final long indexShardId,
                                 final Consumer<IndexShardWriter> purge,
                                 final Duration busyWait) {
        final long deadlineNanos = System.nanoTime() + busyWait.toNanos();
        while (true) {
            final ShardSlot slot = slots.computeIfAbsent(indexShardId, this::createSlot);
            // Read before the use, which does not count as a write, so that only a write since keeps it open.
            final long lastUsedMs = slot.getLastUsedMs();
            boolean retry = false;
            try {
                slot.useWithoutWriting(writer -> {
                    // Recorded as an uncommitted change, so that the sweep flushes it if the close below is
                    // dropped.
                    slot.purge(() -> purge.accept(writer));
                    return null;
                });
                return true;
            } catch (final SlotRetiredException e) {
                slots.remove(indexShardId, slot);
                retry = true;
            } catch (final ShardBusyException e) {
                // E.g. its open, asked for by the use, is under way.
                if (System.nanoTime() - deadlineNanos >= 0) {
                    LOGGER.debug(() -> LogUtil.message("Gave up purging index shard {} as it stayed busy: {}",
                            indexShardId, e.getMessage()));
                    return false;
                }
                retry = true;
                try {
                    Thread.sleep(PURGE_RETRY_WAIT);
                } catch (final InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    retry = false;
                    return false;
                }
            } finally {
                if (!retry) {
                    // Whether it purged or gave up, a writer opened for it is not left holding the shard. Dropped
                    // if the shard has been written to since, and does nothing to a closed slot.
                    slot.offerClose(null, lastUsedMs);
                }
            }
        }
    }

    // Waits for an operation's result for up to flushTimeout. False if it failed or took longer.
    private boolean awaitResult(final CompletableFuture<Boolean> result, final String what) {
        final StroomDuration flushTimeout = indexWriterConfigProvider.get().getFlushTimeout();
        try {
            return flushTimeout.isZero() || flushTimeout.getDuration().isNegative()
                    ? Boolean.TRUE.equals(result.get())
                    : Boolean.TRUE.equals(result.get(toNanosCapped(flushTimeout), TimeUnit.NANOSECONDS));
        } catch (final TimeoutException e) {
            LOGGER.warn("Gave up waiting for {} of an index shard after {}. It carries on. Configure this with "
                        + "property stroom.index.writer.flushTimeout", what, flushTimeout);
            return false;
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UncheckedInterruptedException(e);
        } catch (final ExecutionException e) {
            LOGGER.error(e::getMessage, e);
            return false;
        }
    }

    private ShardSlot createSlot(final long indexShardId) {
        return new ShardSlot(indexShardId, operations, clock);
    }

    /// @param indexShardId The id of the shard.
    /// @return True if this node has a slot for the shard, i.e. has not forgotten it.
    boolean hasSlot(final long indexShardId) {
        return slots.containsKey(indexShardId);
    }

    @Override
    public SlotFacts getSlotFacts(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        if (slot == null) {
            return SlotFacts.NONE;
        }
        return slot.getFacts(System.nanoTime(),
                ActiveShards.DEFAULT_BUSY_SHARD_WAIT,
                getSyncLimit(indexWriterConfigProvider.get()));
    }

    /// @param indexShardId The shard.
    /// @return The state of its slot, which is closed if it has none.
    State getState(final long indexShardId) {
        return NullSafe.getOrElse(slots.get(indexShardId), ShardSlot::getState, State.CLOSED);
    }

    private OpenResult openForSlot(final long indexShardId, final FileCalls fileCalls) {
        if (stopping) {
            return OpenResult.failed(stoppingException(indexShardId), null, null);
        }
        final OpenResult opened = openWriter(indexShardId, fileCalls);
        if (opened.writer() == null) {
            return opened;
        }
        if (stopping) {
            // Shutdown began while it was being opened, and may already have asked every slot to close, so
            // this one must not be left open. Its close is recorded as the undoing of the open.
            try {
                closeWriter(opened.writer(), opened.leased(), false);
            } catch (final RuntimeException | Error e) {
                LOGGER.error(e::getMessage, e);
            }
            return OpenResult.failed(stoppingException(indexShardId),
                    recordWriterClose(opened.writer(), opened.leased(), null),
                    null);
        }
        try {
            limitOpenWriters();
        } catch (final RuntimeException | Error e) {
            // The writer is open, and must be given to the slot, which alone can close it.
            LOGGER.error(e::getMessage, e);
        }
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
                // Each slot is offered a close once, as an offer dropped as the writer is in use would otherwise
                // be offered again and again while over the limit.
                final Set<ShardSlot> offered = new HashSet<>();
                if (sweptOpen != null) {
                    closeLeastUsed(sweptOpen, sweptOpen.size(), maxOpenWriters, offered);
                } else {
                    boolean again;
                    do {
                        final int openCount = (int) countSlots(slot ->
                                (slot.getState() == State.OPEN && !isClosing(slot))
                                || slot.getRunning() == Operation.OPEN);
                        // Again while it closed some, in case more have opened meanwhile.
                        again = openCount > maxOpenWriters
                                && closeLeastUsed(findOpenSlots(), openCount, maxOpenWriters, offered) > 0;
                    } while (again);
                }
            } finally {
                limitingOpenWriters.set(false);
            }
        });
        if (!queued) {
            limitingOpenWriters.set(false);
        }
    }

    // The open slots not already asked to close.
    private List<ShardSlot> findOpenSlots() {
        return slots.values()
                .stream()
                .filter(slot -> slot.getState() == State.OPEN && !isClosing(slot))
                .toList();
    }

    private static boolean isClosing(final ShardSlot slot) {
        return slot.getRunning() == Operation.CLOSE || slot.getWaiting() == Operation.CLOSE;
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

    // A lease held by another node means this node can't write the shard, so it leaves this node's chosen
    // shards without counting (D8). One that is only not closed, e.g. this node's row left OPEN, is waited for.
    private RuntimeException claimRefused(final long indexShardId) {
        if (indexShardDao.isLeased(indexShardId)) {
            return new ShardOfAnotherNodeException("Unable to claim the lease on index shard " + indexShardId
                                                   + " as another node holds it");
        }
        return new ShardBusyException("Unable to claim the lease on index shard " + indexShardId
                                      + " as it is not closed");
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

    // Opens a writer, claiming the lease on a shared volume, or setting the status to OPENING on a local one.
    // Never throws: a failure, an Error included, closes any writer that was made, and is given with the record
    // that undoes what was done in the database.
    private OpenResult openWriter(final long indexShardId, final FileCalls fileCalls) {
        LOGGER.debug(() -> "Opening " + indexShardId);
        return securityContext.asProcessingUserResult(() -> {
            boolean leased = false;
            // Set once the row has been changed, so that a failure must undo it.
            boolean changed = false;
            boolean empty = false;
            IndexShardWriter writer = null;
            try {
                final Optional<IndexShard> optional = indexShardDao.fetch(indexShardId);
                if (optional.isEmpty() || IndexShardStatus.DELETED.equals(optional.get().getStatus())) {
                    // Gone, so it is never written to again.
                    throw new ShardDeletedException("Unable to open index shard " + indexShardId
                                                    + " as it has been deleted");
                }

                final IndexShard indexShard = optional.get();
                // Before any file is touched, so that a call that hangs makes the volume suspect.
                fileCalls.setVolumeId(NullSafe.get(indexShard.getVolume(), IndexVolume::getId));
                checkUsable(indexShard);
                checkReachable(indexShard);
                final LuceneIndexDoc luceneIndexDoc = luceneIndexDocCache.get(new DocRef(LuceneIndexDoc.TYPE,
                        indexShard.getIndexUuid()));

                // E.g. a new shard. Still so at its second look, once the first open's undo has set it closed.
                empty = indexShard.getDocumentCount() == 0;
                // Any node may write to a shard on a shared volume, so this node must first claim its lease,
                // which also marks it as opening.
                leased = isOnSharedVolume(indexShard);
                // Set before the change, as one that throws, e.g. as the connection was lost, may have been made,
                // so it is undone too. Undoing one that wasn't made changes nothing, as the undo only changes a
                // row this process has open or holds the lease on.
                changed = true;
                if (leased) {
                    if (!indexShardLeases.claim(indexShardId)) {
                        changed = false;
                        throw claimRefused(indexShardId);
                    }
                } else if (!indexShardDao.setStatus(indexShardId, IndexShardStatus.OPENING)) {
                    changed = false;
                    // E.g. still marked as open after a restart, until it is reset, so it is waited for.
                    throw new ShardBusyException("Unable to set the status of index shard " + indexShardId
                                                 + " to OPENING as it is not closed");
                }

                final LuceneVersion luceneVersion = LuceneVersionUtil
                        .getLuceneVersion(indexShard.getIndexVersion());
                final LuceneProvider luceneProvider = luceneProviderFactoryProvider.get().get(luceneVersion);
                if (leased) {
                    fileCalls.setLeaseHeld(indexShardLeases.leaseCheck(indexShardId));
                }
                writer = luceneProvider.createIndexShardWriter(
                        indexShard, luceneIndexDoc.getMaxDocsPerShard(), fileCalls);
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

                if (!indexShardDao.markOpen(indexShardId, writerId, leased
                        ? indexShardLeases.getInstanceId()
                        : null)) {
                    throw new ShardDeletedException("Unable to mark index shard " + indexShardId
                                                    + " as open as it is no longer being opened, e.g. as "
                                                    + "it has been deleted or its lease has been lost");
                }
                final long openedMs = writer.getCreationTime();
                LOGGER.debug(() -> LogUtil.message("Opened {} in {}ms",
                        indexShardId, System.currentTimeMillis() - openedMs));
                return OpenResult.opened(writer, leased, NullSafe.get(indexShard.getVolume(), IndexVolume::getId));

            } catch (final RuntimeException | Error e) {
                if (writer != null) {
                    // Nothing else has this writer. Left open it would keep Lucene's lock on the shard, so this
                    // process could not open it again. Nothing has been added to it.
                    closeQuietly(writer);
                }
                if (!(e instanceof ShardBusyException)) {
                    LOGGER.error(() -> "Error opening index shard " + indexShardId, e);
                }
                if (!changed) {
                    return OpenResult.failed(e, null, null);
                }
                return OpenResult.failed(e,
                        undoOpen(indexShardId, leased),
                        isUnusable(e, empty)
                                ? markCorrupt(indexShardId, leased, e)
                                : null);
            }
        });
    }

    // The record that undoes a failed open, setting the shard back to closed, or giving up its lease.
    private Record undoOpen(final long indexShardId, final boolean leased) {
        return new Record("the undoing of the open", () -> resetOrRelease(indexShardId, null, leased));
    }

    // Says whether a failed open found the shard itself unusable, so that it is marked CORRUPT once a second
    // open finds it so too: a shard Lucene found corrupt, or a new shard, i.e. one with no documents, that is
    // broken, which is marked rather than deleted so that it counts towards the most shards the partition may
    // have (D6). One that failed to open for a reason that is not its own, e.g. a volume that can't be written
    // to or the database, is only set back to closed, to be tried again, so that a fault every new shard would
    // meet does not make a new shard for every try. One deleted meanwhile is left as it is.
    private static boolean isUnusable(final Throwable failure, final boolean empty) {
        return failure instanceof ShardCorruptException
               || (empty && failure instanceof ShardBrokenException && !(failure instanceof ShardDeletedException));
    }

    // The record that marks a shard found unusable at open as corrupt, giving up the lease this process holds
    // on it, if any, in the same update.
    private Record markCorrupt(final long indexShardId,
                               final boolean leased,
                               final Throwable corrupt) {
        return new Record("the marking as corrupt", () -> {
            LOGGER.error(() -> LogUtil.message("Marking index shard {} as corrupt: {}",
                    indexShardId, corrupt.getMessage()), corrupt);
            final String leaseInstanceId = leased
                    ? indexShardLeases.getInstanceId()
                    : null;
            if (leased) {
                // So that a renewal while the update gives up the lease does not take it for lost.
                indexShardLeases.markReleasing(indexShardId);
            }
            if (!indexShardDao.markCorrupt(indexShardId, leaseInstanceId, corrupt.getMessage())) {
                LOGGER.warn("Unable to mark index shard {} as corrupt, as it has been deleted or another process "
                            + "holds its lease", indexShardId);
                if (leased) {
                    indexShardLeases.release(indexShardId, null);
                }
            } else if (leased) {
                // Given up in the same update.
                indexShardLeases.forget(indexShardId);
            }
        });
    }

    private static void closeQuietly(final IndexShardWriter writer) {
        try {
            writer.close();
        } catch (final RuntimeException | Error e) {
            LOGGER.error(e::getMessage, e);
        }
    }

    private void closeWriter(final IndexShardWriter indexShardWriter,
                             final boolean leased,
                             final boolean rollback) {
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
                    // The writer is closed all the same, and its record writes the result.
                    LOGGER.error("Unable to mark index shard {} as closing", indexShardId, e);
                }
            }
            if (rollback) {
                LOGGER.debug(() -> "Rolling back " + indexShardId);
                indexShardWriter.rollback();
            } else {
                indexShardWriter.close();
            }
        });
    }

    // The record of a close: what it made safe, all in one transaction, giving up the lease if there is one so
    // that any node may write to the shard next. The slot tries it until the database answers (D4).
    // corruptReason, if not null, marks the shard as corrupt, as its slot judged from the writer's second look.
    private Record recordWriterClose(final IndexShardWriter indexShardWriter,
                                     final boolean leased,
                                     final String corruptReason) {
        final long indexShardId = indexShardWriter.getIndexShardId();
        // Read once, now that the writer is closed.
        final Long pruneCommitsDelayMs = getPruneCommitsDelayMs(indexShardWriter);
        final String writerId = indexShardWriter.getWriterId();
        final boolean clean = indexShardWriter.isClosedCleanly();
        return new Record("the close", () -> securityContext.asProcessingUser(() -> {
            if (writerId == null) {
                resetOrRelease(indexShardId, pruneCommitsDelayMs, leased);
                return;
            }
            if (leased) {
                // So that a renewal while the update gives up the lease does not take it for lost.
                indexShardLeases.markReleasing(indexShardId);
            }
            final Optional<Set<Long>> result = indexShardDao.closeWriter(
                    indexShardId,
                    writerId,
                    leased
                            ? indexShardLeases.getInstanceId()
                            : null,
                    pruneCommitsDelayMs,
                    clean,
                    corruptReason);
            if (result.isPresent()) {
                if (corruptReason != null) {
                    LOGGER.error(() -> LogUtil.message("Marked index shard {} as corrupt: {}",
                            indexShardId, corruptReason));
                }
                if (leased) {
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
                if (leased) {
                    indexShardLeases.release(indexShardId, pruneCommitsDelayMs);
                }
            }
        }));
    }

    private static boolean isOnSharedVolume(final IndexShard indexShard) {
        return NullSafe.test(indexShard.getVolume(), IndexVolume::isShared);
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

    // Finds the closed shards whose replaced commits are due to be pruned, and starts a prune on each volume
    // that has none running. Skipped if the query fails, leaving the shards found by the last sweep.
    private void startPrunes() {
        if (stopping) {
            return;
        }
        final List<IndexShard> due;
        try {
            due = indexShardDao.findShardsWithCommitsToPrune(nodeInfo.getThisNodeName(), PRUNE_BATCH_SIZE);
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message(
                    "Unable to find the index shards whose replaced commits are due to be pruned: {}",
                    LogUtil.exceptionMessage(e)), e);
            return;
        }
        final Map<Integer, Deque<IndexShard>> byVolume = new HashMap<>();
        for (final IndexShard indexShard : due) {
            byVolume.computeIfAbsent(indexShard.getVolume().getId(), k -> new ArrayDeque<>()).add(indexShard);
        }
        // A copy, as a prune whose claim fails takes its volume out of the map, on another thread or this one.
        final List<Integer> volumeIds;
        synchronized (pruneLock) {
            duePrunes = byVolume;
            volumeIds = new ArrayList<>(byVolume.keySet());
        }
        volumeIds.forEach(this::startNextPrune);
    }

    // Starts the prune of the next shard due on a volume, unless one is running there already. A shard whose
    // slot is open or busy is passed over, as a prune never waits. A prune that ends starts the next, so that
    // pruning keeps pace between sweeps.
    private void startNextPrune(final Integer volumeId) {
        synchronized (pruneLock) {
            if (stopping || !pruningVolumes.add(volumeId)) {
                return;
            }
        }
        while (true) {
            final IndexShard next;
            synchronized (pruneLock) {
                final Deque<IndexShard> queue = duePrunes.get(volumeId);
                next = stopping || queue == null
                        ? null
                        : queue.poll();
                if (next == null) {
                    pruningVolumes.remove(volumeId);
                    return;
                }
            }
            final boolean started;
            try {
                started = startPrune(next, volumeId);
            } catch (final RuntimeException | Error e) {
                // E.g. no thread could be made. The volume is free for the next sweep to try again.
                synchronized (pruneLock) {
                    pruningVolumes.remove(volumeId);
                }
                throw e;
            }
            if (started) {
                return;
            }
        }
    }

    // Asks the shard's slot for a prune. Says whether it started. If the shard has a writer open here, that
    // writer prunes the shard itself.
    private boolean startPrune(final IndexShard indexShard, final Integer volumeId) {
        final ShardSlot slot = slots.computeIfAbsent(indexShard.getId(), this::createSlot);
        return slot.requestPrune(() -> {
            try {
                return pruneReplacedCommits(indexShard, volumeId, slot.getFileCalls());
            } finally {
                // The volume is free for its next prune, while this one's record is written.
                synchronized (pruneLock) {
                    pruningVolumes.remove(volumeId);
                }
                // Not if the prune ran on the caller's thread, as the pool refused it: the next would nest in
                // this one, and the volume's prunes would all run on the sweep's thread. The next sweep goes on.
                if (!RUNNING_REFUSED_WORK.get()) {
                    startNextPrune(volumeId);
                }
            }
        });
    }

    // Removes the replaced commits left in a closed shard on a shared volume once they have been kept for long
    // enough. A closed shard has no writer to remove them, and a full shard may never have one again, so
    // without this their files would stay on disk for good. Run as the slot's prune, and gives its record.
    private Record pruneReplacedCommits(final IndexShard indexShard,
                                        final Integer volumeId,
                                        final FileCalls fileCalls) {
        final long indexShardId = indexShard.getId();
        fileCalls.setVolumeId(volumeId);
        if (stopping) {
            // Shutdown may already have stopped waiting for slots and renewing leases, so no lease is claimed.
            return null;
        }
        if (!isWritable(indexShard)) {
            // Only read, so nothing has written to it to leave replaced commits.
            return new Record("the end of a prune", () -> indexShardDao.clearPruneCommitsTime(indexShardId, null));
        }
        // Any node may prune the shard, but only one at a time, and not while another node is writing to it.
        // Holding the lease ensures both. If it can't be claimed another node is pruning it or has opened it,
        // and the writer it opens will do the job.
        final boolean claimed;
        try {
            claimed = indexShardLeases.claimForPrune(indexShardId);
        } catch (final RuntimeException e) {
            // The database can't be reached, so the volume's other claims would fail too. The next sweep tries
            // again.
            synchronized (pruneLock) {
                duePrunes.remove(volumeId);
            }
            LOGGER.error(() -> "Unable to claim the lease on index shard " + indexShardId
                               + " to prune its replaced commits", e);
            // The claim may have been made, so it is given up, which changes nothing if it wasn't (D8).
            return new Record("the undoing of a prune's claim",
                    () -> indexShardLeases.release(indexShardId, null));
        }
        if (!claimed) {
            return null;
        }
        Long pruneCommitsDelayMs = null;
        boolean pruned = false;
        try {
            final LuceneIndexDoc luceneIndexDoc = luceneIndexDocCache.get(
                    new DocRef(LuceneIndexDoc.TYPE, indexShard.getIndexUuid()));
            final LuceneVersion luceneVersion = LuceneVersionUtil
                    .getLuceneVersion(indexShard.getIndexVersion());
            fileCalls.setLeaseHeld(indexShardLeases.leaseCheck(indexShardId));
            final IndexShardWriter writer = luceneProviderFactoryProvider.get()
                    .get(luceneVersion)
                    .createIndexShardWriter(indexShard, luceneIndexDoc.getMaxDocsPerShard(), fileCalls);
            try {
                writer.setLeaseCheck(
                        indexShardLeases.getInstanceId(),
                        indexShardLeases.leaseCheck(indexShardId));
                writer.pruneReplacedCommits();
            } finally {
                writer.close();
                pruneCommitsDelayMs = getPruneCommitsDelayMs(writer);
            }
            pruned = true;
            LOGGER.debug(() -> "Pruned replaced commits of index shard " + indexShardId);
        } catch (final RuntimeException | Error e) {
            LOGGER.error(() -> "Error pruning replaced commits of index shard " + indexShardId, e);
            // Try again later rather than on every run, so that a shard that can't be pruned
            // does not hold up the others.
            pruneCommitsDelayMs = indexWriterConfigProvider.get().getReplacedCommitRetention().toMillis();
        }
        final Long delayMs = pruneCommitsDelayMs;
        final boolean clear = pruned && delayMs == null;
        return new Record("the end of a prune", () -> {
            if (clear) {
                // Only while the lease is still this process's, so that a time set since by a writer another
                // node opened once the lease was lost is kept.
                indexShardDao.clearPruneCommitsTime(indexShardId, indexShardLeases.getInstanceId());
            }
            indexShardLeases.release(indexShardId, delayMs);
        });
    }

    @Override
    public boolean flush(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        if (slot == null) {
            // Nothing open here to commit.
            return true;
        }
        LOGGER.debug(() -> "Flush index shard " + indexShardId);
        return awaitResult(slot.requestFlush(), "the flush");
    }

    @Override
    public void flushInBackground(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        if (slot != null) {
            // One more waits behind a flush under way, which may have begun before the latest documents.
            slot.requestFlush();
        }
    }

    /// @return True if shutdown has begun.
    boolean isStopping() {
        return stopping;
    }

    /// @param indexShardId The id of the index shard.
    /// @return True if a flush of it is running or waiting.
    boolean isFlushing(final long indexShardId) {
        final ShardSlot slot = slots.get(indexShardId);
        return slot != null
               && (slot.getRunning() == Operation.FLUSH || slot.getWaiting() == Operation.FLUSH);
    }

    /// @param indexShardId The id of the index shard.
    /// @return The shard's slot, or null if this node has none, for tests.
    ShardSlot getSlot(final long indexShardId) {
        return slots.get(indexShardId);
    }

    /// Run every minute by the job Index Writer Cache Sweep (D5). For each shard of this node it:
    ///
    /// - offers a close of a writer that has been idle for `idleClose`;
    /// - flushes a writer that has been used since its last flush, once it has been idle for `idleFlush` or
    ///   its last commit is `maxCommitAge` old;
    /// - forgets a shard with no writer and nothing running.
    ///
    /// It then closes the writers used least lately if more than `maxOpenWriters` are open, and warns, at most
    /// once a minute each, of shards whose work has hung (D4). Its only database call is the query for the
    /// closed shards whose replaced commits are due to be pruned. It starts a prune of the first of them on
    /// each volume with none running, and each prune that ends starts the next on its volume. It warns if it
    /// last ran longer than `maxCommitAge` ago, as commits then wait on its schedule.
    @Override
    public void sweep() {
        final IndexWriterConfig config = indexWriterConfigProvider.get();
        final long nowMs = clock.getAsLong();
        final long idleFlushMs = config.getIdleFlush().toMillis();
        final long idleCloseMs = config.getIdleClose().toMillis();
        final long maxCommitAgeMs = config.getMaxCommitAge().toMillis();
        final List<ShardSlot> open = new ArrayList<>();

        describeLateSweep(Duration.ofMillis(Math.max(0, nowMs - lastSweepMs)), config).ifPresent(LOGGER::warn);

        slots.forEach((indexShardId, slot) -> {
            if (slot.getState() == State.OPEN) {
                final long lastUsedMs = slot.getLastUsedMs();
                final long idleMs = nowMs - lastUsedMs;
                if (idleMs >= idleCloseMs) {
                    LOGGER.debug("Closing index shard {} as it has been idle for {}ms", indexShardId, idleMs);
                    // Dropped if used meanwhile, e.g. by a document that arrived as the sweep ran.
                    slot.offerClose(null, lastUsedMs);
                } else {
                    open.add(slot);
                    if (slot.hasUnflushedUse()
                        && (idleMs >= idleFlushMs || nowMs - slot.getLastFlushedMs() >= maxCommitAgeMs)) {
                        slot.requestFlush();
                    }
                }
            } else if (!slot.openAgainIfCorruptOnce()) {
                slots.computeIfPresent(indexShardId, (k, v) -> v == slot && slot.retire()
                        ? null
                        : v);
            }
        });

        if (open.size() > config.getMaxOpenWriters() && limitingOpenWriters.compareAndSet(false, true)) {
            closeLeastUsedInBackground(open);
        }
        writerPermits.setCapacity(getWriterPermitCount(config));
        dropUnwantedOpens(nowMs);
        // Asked again, in case none qualified when the opens began to wait, or the closes haven't started.
        closeForWaitingOpens(config);
        warnOfHungWork(config, nowMs);
        // Also clears the volumes whose hung calls have returned, and says so.
        getSuspectVolumeIds();
        warnOfLongPermitWaits(config, nowMs);
        startPrunes();
        // Only once the sweep has done its work, so that one that fails each time is still seen to be late.
        lastSweepMs = nowMs;
    }

    private static int getWriterPermitCount(final IndexWriterConfig config) {
        return 2 * Math.max(1, config.getMaxOpenWriters());
    }

    // Drops the opens waiting for a writer permit that no use has asked for within busyShardWait.
    private void dropUnwantedOpens(final long nowMs) {
        slots.values().forEach(slot -> slot.dropUnwantedOpen(nowMs, ActiveShards.DEFAULT_BUSY_SHARD_WAIT));
    }

    // Warns, at most every ten minutes, that opens wait for a writer permit, as twice maxOpenWriters are open.
    private void warnAtCeiling() {
        final long nowMs = clock.getAsLong();
        final long warnedMs = ceilingWarnedMs.get();
        if (nowMs - warnedMs >= CEILING_WARNING_INTERVAL.toMillis() || warnedMs > nowMs) {
            if (ceilingWarnedMs.compareAndSet(warnedMs, nowMs)) {
                LOGGER.warn("Index shard writers are waiting to open as {} are open, twice the property "
                            + "stroom.index.writer.maxOpenWriters. Each waiting open closes the writer used least "
                            + "lately. Raise maxOpenWriters if this node has the memory for more writers",
                        writerPermits.getCapacity());
            }
        }
    }

    // Has one thread at a time ask for the closes, so that many opens waiting at once don't each scan the slots
    // on a thread of their own. Asked once an open has to wait, without the slot's lock.
    private void askCeilingCloses() {
        if (ceilingCloseAsks.getAndIncrement() == 0) {
            final boolean queued = runInBackground("Closing index shard writers for waiting opens", () -> {
                boolean done = false;
                try {
                    do {
                        try {
                            closeForWaitingOpens(indexWriterConfigProvider.get());
                        } catch (final RuntimeException e) {
                            LOGGER.error(e::getMessage, e);
                        }
                    } while (ceilingCloseAsks.decrementAndGet() > 0);
                    done = true;
                } finally {
                    if (!done) {
                        // E.g. an Error, after which the next waiting open starts the closes again.
                        ceilingCloseAsks.set(0);
                    }
                }
            });
            if (!queued) {
                ceilingCloseAsks.set(0);
            }
        }
    }

    // Asks for one close of an open writer for each open waiting for a writer permit, less the closes already
    // asked for, so that each waiting open closes one writer (D4). The writer used least lately with no uses is
    // closed, whatever its idle time, leaving out those whose work has hung, those on a suspect volume and those
    // on a volume with no free commit permit, so that a hung volume's idle writers don't take the closes. The
    // close is not an offer, so it isn't dropped if the writer is used.
    private void closeForWaitingOpens(final IndexWriterConfig config) {
        final long waitingOpens = countSlots(ShardSlot::isOpenAwaitingPermit);
        if (waitingOpens == 0) {
            return;
        }
        final long nowNanos = System.nanoTime();
        final Duration syncLimit = getSyncLimit(config);
        // The closes that have started and not hung, those being recorded, and those queued behind work that
        // has not hung, will free a writer soon. Those that wait for a permit, offers, which may be dropped, and
        // hung ones are not counted.
        long needed = waitingOpens - countSlots(slot -> (slot.isCloseUnderWay() || slot.isCloseQueued())
                                                        && !slot.isHung(nowNanos,
                ActiveShards.DEFAULT_BUSY_SHARD_WAIT,
                syncLimit));
        if (needed <= 0) {
            return;
        }
        final Set<Integer> suspectVolumeIds = getSuspectVolumeIds();
        final List<LastUse> leastUsedFirst = slots.values()
                .stream()
                .filter(slot -> slot.getState() == State.OPEN
                                && slot.getRunning() != Operation.RECORD
                                && !isClosing(slot)
                                && !slot.isInUse()
                                && !slot.isHung(nowNanos, ActiveShards.DEFAULT_BUSY_SHARD_WAIT, syncLimit)
                                && !isOnSuspectVolume(slot, suspectVolumeIds)
                                && hasFreeCommitPermit(slot))
                .map(slot -> new LastUse(slot, slot.getLastUsedMs()))
                .sorted(Comparator.comparingLong(LastUse::lastUsedMs))
                .toList();
        for (final LastUse lastUse : leastUsedFirst) {
            if (needed <= 0) {
                break;
            }
            LOGGER.debug("Closing index shard {} to make way for an open waiting for a writer permit",
                    lastUse.slot().getIndexShardId());
            lastUse.slot().requestClose();
            needed--;
        }
    }

    private static boolean isOnSuspectVolume(final ShardSlot slot, final Set<Integer> suspectVolumeIds) {
        final Integer volumeId = slot.getVolumeId();
        return volumeId != null && suspectVolumeIds.contains(volumeId);
    }

    private boolean hasFreeCommitPermit(final ShardSlot slot) {
        final Integer volumeId = slot.getVolumeId();
        final Permits permits = commitPermits.get(volumeId == null
                ? -1
                : volumeId);
        return permits == null || permits.getFree() > 0;
    }

    // Warns, at most once a minute for each shard, of an operation that has waited for a permit for longer than
    // maxCommitAge, as the permits are then held by work that is slow or has hung.
    private void warnOfLongPermitWaits(final IndexWriterConfig config, final long nowMs) {
        final long limitMs = config.getMaxCommitAge().toMillis();
        permitWaitWarnedMs.keySet().retainAll(slots.keySet());
        slots.forEach((indexShardId, slot) -> {
            final Long sinceMs = slot.getPermitWaitSinceMs();
            if (sinceMs == null || nowMs - sinceMs <= limitMs) {
                permitWaitWarnedMs.remove(indexShardId);
                return;
            }
            final Long warnedMs = permitWaitWarnedMs.get(indexShardId);
            if (warnedMs == null || warnedMs > nowMs || nowMs - warnedMs >= HANG_WARNING_INTERVAL.toMillis()) {
                permitWaitWarnedMs.put(indexShardId, nowMs);
                LOGGER.warn(() -> LogUtil.message("{} of index shard {} has waited {} for a permit, longer than "
                                                  + "maxCommitAge {}, as the permits are held by work that is "
                                                  + "slow or has hung",
                        slot.getRunning(), indexShardId, Duration.ofMillis(nowMs - sinceMs),
                        config.getMaxCommitAge()));
            }
        });
    }

    // Warns, at most once a minute for each shard, of work that has hung: a call to the shard's files in flight
    // for longer than its limit, naming what is running and what waits behind it (D4).
    private void warnOfHungWork(final IndexWriterConfig config, final long nowMs) {
        final long nowNanos = System.nanoTime();
        final Duration syncLimit = getSyncLimit(config);
        hangWarnedMs.keySet().retainAll(slots.keySet());
        slots.forEach((indexShardId, slot) -> {
            final FileCall call = slot.getOldestFileCall();
            if (call == null || !call.isHung(nowNanos, ActiveShards.DEFAULT_BUSY_SHARD_WAIT, syncLimit)) {
                hangWarnedMs.remove(indexShardId);
                return;
            }
            final Long warnedMs = hangWarnedMs.get(indexShardId);
            // Also warns if the clock has gone back since.
            if (warnedMs == null || warnedMs > nowMs || nowMs - warnedMs >= HANG_WARNING_INTERVAL.toMillis()) {
                hangWarnedMs.put(indexShardId, nowMs);
                LOGGER.warn(() -> LogUtil.message("The work of index shard {} has hung: {}. Nothing is cut "
                                                  + "short, as a writer's calls can't be interrupted. If the call "
                                                  + "never returns, e.g. as the volume can't be reached, restart "
                                                  + "this node",
                        indexShardId, describeHang(slot, call, nowNanos, nowMs)));
            }
        });
    }

    /// Says which volumes are suspect on this node: those on which a slot has a call to its shard's files in
    /// flight for longer than its limit, `busyShardWait` for a read or write and `flushTimeout` for a sync (D7).
    /// Slow work made of short calls never makes a volume suspect. Warns as a volume becomes suspect, and logs
    /// as it stops being so.
    ///
    /// @return The ids of the suspect volumes.
    @Override
    public Set<Integer> getSuspectVolumeIds() {
        final Duration syncLimit = getSyncLimit(indexWriterConfigProvider.get());
        final Map<Integer, Long> hungShardIds = new TreeMap<>();
        // Looked at under the lock, so that a caller that looked earlier can't undo what a later one found.
        synchronized (suspectVolumeIds) {
            final long nowNanos = System.nanoTime();
            slots.forEach((indexShardId, slot) -> {
                final Integer volumeId = slot.getFileCalls().getVolumeId();
                final FileCall call = slot.getOldestFileCall();
                if (volumeId != null
                    && call != null
                    && call.isHung(nowNanos, ActiveShards.DEFAULT_BUSY_SHARD_WAIT, syncLimit)) {
                    hungShardIds.putIfAbsent(volumeId, indexShardId);
                }
            });
            hungShardIds.forEach((volumeId, indexShardId) -> {
                if (suspectVolumeIds.add(volumeId)) {
                    LOGGER.warn(() -> LogUtil.message("Index volume {} is suspect, as the work of index shard {} "
                                                      + "on it has hung, so no new shards are made on it until "
                                                      + "the work returns", volumeId, indexShardId));
                }
            });
            suspectVolumeIds.removeIf(volumeId -> {
                if (hungShardIds.containsKey(volumeId)) {
                    return false;
                }
                LOGGER.info("Index volume {} is no longer suspect, as no work on it has hung", volumeId);
                return true;
            });
        }
        return Set.copyOf(hungShardIds.keySet());
    }

    /// Says that the sweep is late, for its warning: the time since it last did its work is longer than
    /// `maxCommitAge`, or two runs of its job if that is longer, while a writer is open, as only then do commits
    /// wait on its schedule. A node with no writers open may have the job disabled.
    ///
    /// @param sinceLastSweep How long since the sweep last did its work.
    /// @param config         The writer settings.
    /// @return The warning, naming the limit passed, or empty if the sweep is not late.
    Optional<String> describeLateSweep(final Duration sinceLastSweep, final IndexWriterConfig config) {
        if (!isSweepLate(sinceLastSweep, config)) {
            return Optional.empty();
        }
        return Optional.of(LogUtil.message("The index writer cache sweep last ran {} ago, longer than {}, so open "
                                           + "writers may have waited that long to be committed. The job Index "
                                           + "Writer Cache Sweep is expected to run every minute",
                sinceLastSweep, getSweepLateness(config)));
    }

    private boolean isSweepLate(final Duration sinceLastSweep, final IndexWriterConfig config) {
        return sinceLastSweep.compareTo(getSweepLateness(config)) > 0
               && slots.values().stream().anyMatch(slot -> slot.getState() == State.OPEN);
    }

    // maxCommitAge, or two runs of the job if that is longer.
    private static Duration getSweepLateness(final IndexWriterConfig config) {
        return config.getMaxCommitAge().getDuration().compareTo(MIN_SWEEP_LATENESS) > 0
                ? config.getMaxCommitAge().getDuration()
                : MIN_SWEEP_LATENESS;
    }

    // How long a sync may take before it has hung: flushTimeout, which is no limit if zero or negative.
    private static Duration getSyncLimit(final IndexWriterConfig config) {
        final StroomDuration flushTimeout = config.getFlushTimeout();
        return flushTimeout.isZero() || flushTimeout.getDuration().isNegative()
                ? Duration.ofNanos(Long.MAX_VALUE)
                : flushTimeout.getDuration();
    }

    // E.g. "a sync of its files in flight for PT6M, while a FLUSH has run for PT6M, with a CLOSE waiting".
    private static String describeHang(final ShardSlot slot,
                                       final FileCall call,
                                       final long nowNanos,
                                       final long nowMs) {
        final Operation running = slot.getRunning();
        final Operation waiting = slot.getWaiting();
        return (call.sync()
                ? "a sync"
                : "a read or write")
               + " of its files in flight for " + Duration.ofNanos(nowNanos - call.startNanos())
               + (running == null
                ? ", outside any operation, e.g. in a use or a search"
                : ", while " + articleFor(running) + " " + running + " has run for "
                  + Duration.ofMillis(Math.max(0, nowMs - slot.getRunningSinceMs())))
               + (waiting == null
                ? ""
                : ", with " + articleFor(waiting) + " " + waiting + " waiting behind it");
    }

    private static String articleFor(final Operation operation) {
        return operation == Operation.OPEN
                ? "an"
                : "a";
    }

    /// The health of this node's shard writers: unhealthy while any shard's work has hung, naming each with
    /// what is running and what waits behind it, so that an operator can restart the node, while any shard's
    /// operation has waited for a permit for longer than `maxCommitAge`, or while the
    /// sweep has not run for longer than `maxCommitAge`, e.g. as its job is disabled.
    ///
    /// @return The result.
    @Override
    public HealthCheck.Result getHealth() {
        final IndexWriterConfig config = indexWriterConfigProvider.get();
        final long nowMs = clock.getAsLong();
        final long nowNanos = System.nanoTime();
        final Duration syncLimit = getSyncLimit(config);
        final Map<Long, String> hung = new TreeMap<>();
        slots.forEach((indexShardId, slot) -> {
            final FileCall call = slot.getOldestFileCall();
            if (call != null && call.isHung(nowNanos, ActiveShards.DEFAULT_BUSY_SHARD_WAIT, syncLimit)) {
                hung.put(indexShardId, describeHang(slot, call, nowNanos, nowMs));
            }
        });
        final Map<Long, String> waitingLong = new TreeMap<>();
        final long maxCommitAgeMs = config.getMaxCommitAge().toMillis();
        slots.forEach((indexShardId, slot) -> {
            final Long sinceMs = slot.getPermitWaitSinceMs();
            if (sinceMs != null && nowMs - sinceMs > maxCommitAgeMs) {
                waitingLong.put(indexShardId, slot.getRunning() + " has waited "
                                              + Duration.ofMillis(nowMs - sinceMs) + " for a permit");
            }
        });
        final Duration sinceLastSweep = Duration.ofMillis(Math.max(0, nowMs - lastSweepMs));
        final boolean sweepLate = isSweepLate(sinceLastSweep, config);
        final Set<Integer> suspect = new TreeSet<>(getSuspectVolumeIds());

        final HealthCheck.ResultBuilder builder = HealthCheck.Result.builder();
        if (hung.isEmpty() && waitingLong.isEmpty() && !sweepLate) {
            builder.healthy();
        } else {
            builder.unhealthy();
            final List<String> problems = new ArrayList<>();
            if (!hung.isEmpty()) {
                problems.add("The work of " + hung.size() + " index shard(s) has hung, so no new shards are "
                             + "made on index volume(s) " + suspect + ". Restart this node if it never ends");
            }
            if (!waitingLong.isEmpty()) {
                problems.add("The work of " + waitingLong.size() + " index shard(s) has waited longer than "
                             + config.getMaxCommitAge() + " for a permit, held by work that is slow or has hung");
            }
            if (sweepLate) {
                problems.add("The job Index Writer Cache Sweep has not run for " + sinceLastSweep
                             + ", so open writers are not committed or closed when they should be");
            }
            builder.withMessage(String.join(". ", problems));
        }
        return builder
                .withDetail("hungShards", hung)
                .withDetail("suspectVolumes", suspect)
                .withDetail("shardsWaitingLongForPermits", waitingLong)
                .withDetail("sinceLastSweep", sinceLastSweep.toString())
                .build();
    }

    // Asks the writers used least lately, of the given open ones not in use, to close, until no more than the
    // most allowed are open. A writer in use is never closed to keep to the limit, which is exceeded instead,
    // with a warning. The closes are offers, which are not waited for, so this never waits on work queued
    // behind it. Says how many it asked to close.
    private int closeLeastUsed(final List<ShardSlot> open,
                               final int openCount,
                               final int maxOpenWriters,
                               final Set<ShardSlot> offered) {
        final int excess = openCount - maxOpenWriters;
        int closed = 0;
        if (excess > 0) {
            LOGGER.debug("Closing {} writers as more than {} are open", excess, maxOpenWriters);
            final long nowMs = clock.getAsLong();
            // Only a writer with no writes for idleFlush is closed, so that writers in active use don't close
            // and open again in turn (D5).
            final long idleFlushMs = indexWriterConfigProvider.get().getIdleFlush().toMillis();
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
                final ShardSlot slot = lastUse.slot();
                if (nowMs - lastUse.lastUsedMs() < idleFlushMs) {
                    // The rest were used later still.
                    break;
                }
                if (!slot.isInUse() && !isClosing(slot) && offered.add(slot)) {
                    // Dropped if used meanwhile, to be closed by a later sweep if still over the limit.
                    slot.offerClose(null, lastUse.lastUsedMs());
                    closed++;
                }
            }
            final long warnedMs = overLimitWarnedMs.get();
            if (closed < excess
                && (nowMs - warnedMs >= CEILING_WARNING_INTERVAL.toMillis() || warnedMs > nowMs)
                && overLimitWarnedMs.compareAndSet(warnedMs, nowMs)) {
                final int stillOpen = openCount - closed;
                LOGGER.warn("{} index shard writers are open, more than the most allowed of {}, as the others have "
                            + "been written to within {}. Configure this with property "
                            + "stroom.index.writer.maxOpenWriters",
                        stillOpen, maxOpenWriters, Duration.ofMillis(idleFlushMs));
            }
        }
        return closed;
    }

    @Override
    public boolean delete(final long indexShardId) {
        if (indexShardDao.logicalDelete(indexShardId, indexShardLeases.getInstanceId())) {
            LOGGER.debug("Deleted {}", indexShardId);
            final ShardSlot slot = slots.get(indexShardId);
            if (slot != null) {
                // Rolled back, as nothing more is to be committed to a deleted shard.
                slot.requestRollback();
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
            slot.requestCloseIfCurrent(indexShardWriter);
        }
    }

    // Each operation runs on a platform thread of its own, a daemon, started once it holds its permits, so that
    // a hung one ties up only its own shard and can't keep the JVM from exiting (D9).
    static void startDaemonThread(final Runnable work) {
        Thread.ofPlatform()
                .daemon()
                .name("Index shard writer operation")
                .start(work);
    }

    // Starts a slot's operation in the background. If it can't be started, it runs on this thread, as an
    // operation that never runs would leave its slot busy for good.
    private void startOperation(final String name, final Runnable work) {
        if (!runInBackground(name, work)) {
            final boolean outer = RUNNING_REFUSED_WORK.get();
            RUNNING_REFUSED_WORK.set(true);
            try {
                work.run();
            } finally {
                RUNNING_REFUSED_WORK.set(outer);
            }
        }
    }

    // Runs work on a thread of its own, as the processing user, registered with the task manager so that it
    // shows on the server tasks screen. Returns false if it could not be started.
    private boolean runInBackground(final String taskName, final Runnable work) {
        // Set once the work begins, so that a failure of the work itself, where it runs on this thread, is not
        // taken for a failure to start it.
        final AtomicBoolean began = new AtomicBoolean();
        try {
            final Runnable runnable = securityContext.asProcessingUserResult(() -> taskContextFactory.context(
                    taskName,
                    TerminateHandlerFactory.NOOP_FACTORY,
                    taskContext -> {
                        began.set(true);
                        try {
                            work.run();
                        } catch (final RuntimeException e) {
                            LOGGER.error(e::getMessage, e);
                        }
                    }));
            executor.execute(runnable);
            return true;
        } catch (final RuntimeException | OutOfMemoryError e) {
            // E.g. no native thread could be made.
            if (began.get()) {
                throw e;
            }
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
                // A shard the earlier process was pruning is closed, and one deleted while it was open stays
                // deleted, so neither is reset above, but the lease that process held on it would keep other
                // nodes from it, or stop its files ever being deleted, until it lapsed.
                try {
                    indexShardDao.clearLeasesOfClosedShardsAfterRestart(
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
                closeAllAndWait(false);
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
                    closeAllAndWait(true);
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

    // Closes every writer, waiting for them for no longer than the shutdown timeout, and for the records that
    // can't be written for a while. At shutdown, the records still not written are then given up.
    private void closeAllAndWait(final boolean abandonRecords) {
        // A writer being opened is closed by its open, which sees that this node is stopping, or by the close
        // that waits behind the open.
        slots.values().forEach(ShardSlot::requestClose);

        // Report on closing progress. Records are waited for only a while, as the database may be down for
        // longer.
        if (countSlots(ShardSlot::hasWriter) > 0 || countSlots(ShardSlot::hasRecord) > 0) {
            // Create a scheduled executor for us to continually log index shard writer action progress.
            try (final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor()) {
                // Start logging action progress.
                executor.scheduleAtFixedRate(() ->
                                LOGGER.info(() -> "Waiting for "
                                                  + countSlots(ShardSlot::hasWriter)
                                                  + " index shards to close and the records of "
                                                  + countSlots(ShardSlot::hasRecord)
                                                  + " to be written"),
                        10,
                        10,
                        TimeUnit.SECONDS);

                waitForWritersToClose();
                // Shut down the progress logging executor.
                executor.shutdown();
            }
        }
        final List<Long> unrecorded = findSlots(ShardSlot::hasRecord);
        if (!unrecorded.isEmpty()) {
            // The shards stay marked open, so the node resets them as it starts, and what their
            // writers had is then found to be lost and indexed again.
            LOGGER.warn(() -> LogUtil.message("Gave up waiting to record index shards {} as the "
                                              + "database could not be written", unrecorded));
            if (abandonRecords) {
                slots.values().forEach(ShardSlot::abandonRecord);
            }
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

    // Waits for the open writers to close, but no longer than IndexWriterConfig#getShutdownTimeout(), and for
    // the records still being tried, but only for shutdownRecordWait after the last writer has closed, so
    // that the record of a slow close still gets its time.
    private void waitForWritersToClose() {
        final StroomDuration shutdownTimeout = NullSafe.getOrElse(
                indexWriterConfigProvider.get(),
                IndexWriterConfig::getShutdownTimeout,
                StroomDuration.ZERO);
        // Zero or negative means wait without limit.
        final boolean hasLimit = !shutdownTimeout.isZero() && !shutdownTimeout.getDuration().isNegative();
        final long limitNanos = toNanosCapped(shutdownTimeout);
        final long startNanos = System.nanoTime();
        long nextRetryMs = 0;
        long giveUpRecordsAtMs = System.currentTimeMillis() + shutdownRecordWait.toMillis();

        while (countSlots(ShardSlot::hasWriter) > 0
               || (countSlots(ShardSlot::hasRecord) > 0
                   && System.currentTimeMillis() < giveUpRecordsAtMs)) {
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
            if (countSlots(ShardSlot::hasWriter) > 0) {
                giveUpRecordsAtMs = System.currentTimeMillis() + shutdownRecordWait.toMillis();
            }
            if (System.currentTimeMillis() >= nextRetryMs) {
                // A writer whose open was ending as the closes were asked for is open now, and its open may
                // not have seen that the node is stopping, so it is asked to close again.
                slots.values().forEach(slot -> {
                    if (slot.getState() == State.OPEN || slot.isOpenAwaitingPermit()) {
                        slot.requestClose();
                    }
                });
                // The sweep no longer runs, so the records waiting between tries try again now.
                slots.values().forEach(ShardSlot::retryRecordNow);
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

}
