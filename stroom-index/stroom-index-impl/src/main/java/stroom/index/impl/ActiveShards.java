/*
 * Copyright 2025 Crown Copyright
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

import stroom.index.impl.ShardSlot.State;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeUseState;
import stroom.index.shared.LuceneVersionUtil;
import stroom.node.api.NodeInfo;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

public class ActiveShards {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ActiveShards.class);

    // All shards are CLOSED on boot, but if this cache is cleared or items age off
    // then we may shards in other states.
    private static final EnumSet<IndexShardStatus> REQUIRED_SHARD_STATES = EnumSet.of(
            IndexShardStatus.NEW,
            IndexShardStatus.OPEN,
            IndexShardStatus.OPENING,
            IndexShardStatus.CLOSED,
            IndexShardStatus.CLOSING);

    private static final int MAX_ATTEMPTS = 10;
    // How many of the latest failures a document that no shard would take reports.
    private static final int MAX_RECENT_FAILURES = 5;

    /// The window in which at most as many shards are made for a partition as are written to at once.
    static final Duration DEFAULT_NEW_SHARD_WINDOW = Duration.ofMinutes(10);

    /// How often the shards to write to are loaded again, e.g. to wind a partition with extra shards back
    /// down.
    static final Duration DEFAULT_SHARD_LIST_REFRESH = Duration.ofMinutes(1);

    /// How long a document waits for busy shards before they are replaced.
    static final Duration DEFAULT_BUSY_SHARD_WAIT = Duration.ofSeconds(30);
    // How long a working set that could not be topped up is used as it is before another try.
    private static final Duration TOP_UP_RETRY_INTERVAL = Duration.ofSeconds(10);
    // How long to wait between tries while every shard is busy, and how long a busy shard is passed over.
    private static final Duration BUSY_RETRY_INTERVAL = Duration.ofMillis(100);

    private final NodeInfo nodeInfo;
    private final IndexShardWriterCache indexShardWriterCache;
    private final IndexShardDao indexShardDao;
    private final IndexShardCreator indexShardCreator;
    private final IndexShardKey indexShardKey;
    private final ReentrantLock lock = new ReentrantLock();
    private final Integer shardsPerPartition;
    private final Integer maxDocsPerShard;
    private final AtomicInteger sequence = new AtomicInteger();
    private final Duration busyShardWait;
    // The shards found busy, and until when they are passed over, so that e.g. a lease another node holds is
    // not tried for every document.
    private final Map<Long, Long> busyUntilMs = new ConcurrentHashMap<>();
    private final Duration newShardWindow;
    // When each counted shard of the partition was made, in the window, kept by this node for every partition.
    private final NewShardHistory newShardHistory;
    // How many shards have left use for no fault, i.e. full or deleted, and have still to be replaced. Their
    // replacements are not counted against the most that may be made. Guarded by this object.
    private int uncountedReplacements;
    // The latest failures that took shards out of use, oldest first. Guarded by itself.
    private final Deque<String> recentFailures = new ArrayDeque<>();
    private final Duration shardListRefresh;
    // The shards taken out of the working set for good, e.g. as they are full or broken.
    private final Set<Long> excludedShardIds = ConcurrentHashMap.newKeySet();
    // The shards taken out of the working set as they were busy for too long, until the next reload.
    private final Set<Long> busyShardIds = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean reloading = new AtomicBoolean();
    // The shards made for documents with a field whose type has changed, kept in the working set beyond the
    // number written to at once.
    private final Set<Long> clashShardIds = ConcurrentHashMap.newKeySet();
    // When the working set last failed to be topped up, or 0. Written under this object.
    private volatile long topUpFailedMs;
    private volatile long loadedMs;
    // The working set: the shards written to, at most as many as are written to at once, but for a shard made
    // for a document with a field whose type has changed.
    private volatile List<IndexShard> indexShards;

    public ActiveShards(final NodeInfo nodeInfo,
                        final IndexShardWriterCache indexShardWriterCache,
                        final IndexShardDao indexShardDao,
                        final IndexShardCreator indexShardCreator,
                        final Integer shardsPerPartition,
                        final Integer maxDocsPerShard,
                        final IndexShardKey indexShardKey) {
        this(nodeInfo,
                indexShardWriterCache,
                indexShardDao,
                indexShardCreator,
                shardsPerPartition,
                maxDocsPerShard,
                indexShardKey,
                DEFAULT_BUSY_SHARD_WAIT,
                DEFAULT_NEW_SHARD_WINDOW,
                DEFAULT_SHARD_LIST_REFRESH,
                new NewShardHistory());
    }

    /// Creates the shards in use for a partition, with the given wait for busy shards.
    ///
    /// @param nodeInfo              This node.
    /// @param indexShardWriterCache Opens the shards' writers.
    /// @param indexShardDao         Finds the partition's shards.
    /// @param indexShardCreator     Makes new shards.
    /// @param shardsPerPartition    How many shards the partition is written to at once.
    /// @param maxDocsPerShard       How many documents a shard can hold.
    /// @param indexShardKey         The index and partition.
    /// @param busyShardWait         How long a document waits for busy shards before they are replaced.
    /// @param newShardWindow        The window in which at most `shardsPerPartition` shards are made.
    /// @param shardListRefresh      How often the shards to write to are loaded again.
    /// @param newShardHistory       When this node made new shards of each partition, which outlives this
    ///                              object.
    ActiveShards(final NodeInfo nodeInfo,
                 final IndexShardWriterCache indexShardWriterCache,
                 final IndexShardDao indexShardDao,
                 final IndexShardCreator indexShardCreator,
                 final Integer shardsPerPartition,
                 final Integer maxDocsPerShard,
                 final IndexShardKey indexShardKey,
                 final Duration busyShardWait,
                 final Duration newShardWindow,
                 final Duration shardListRefresh,
                 final NewShardHistory newShardHistory) {
        this.busyShardWait = busyShardWait;
        this.newShardHistory = newShardHistory;
        this.newShardWindow = newShardWindow;
        this.nodeInfo = nodeInfo;
        this.indexShardWriterCache = indexShardWriterCache;
        this.indexShardDao = indexShardDao;
        this.indexShardCreator = indexShardCreator;
        this.shardsPerPartition = shardsPerPartition;
        this.maxDocsPerShard = maxDocsPerShard;
        this.indexShardKey = indexShardKey;

        this.shardListRefresh = shardListRefresh;

        final List<IndexShard> found = findShards(Set.of());
        indexShards = new ArrayList<>(found.subList(0, Math.min(shardsPerPartition, found.size())));
        loadedMs = System.currentTimeMillis();
        // The shards a partition starts with are not counted against the most that may be made, unless shards
        // have been made for it in the window, e.g. as its shards keep breaking and this object is made again,
        // so that making it again does not let more be made.
        ensureShards(newShardHistory.count(indexShardKey, System.currentTimeMillis(), newShardWindow) > 0);
    }

    public void addDocument(final IndexDocument document) {
        addDocument(document, IndexRunTracker.NONE);
    }

    /// Adds a document to one of the shards.
    ///
    /// @param document The document.
    /// @param tracker  Told of the shard and writer the document goes to, before and after it is added.
    /// @throws DocumentRefusedException     If the document can't be indexed because of what is in it.
    /// @throws DocumentBrokeWriterException If adding the document broke the writer it was added to.
    /// @throws RunStoppedException          If the run adding it must add nothing more.
    public void addDocument(final IndexDocument document, final IndexRunTracker tracker) {
        // Try and add the document silently without locking.
        final AddOutcome outcome = addDocument(document, tracker, new HashMap<>());

        // Attempt under lock if we failed to add.
        if (outcome != AddOutcome.ADDED) {
            LOGGER.debug("Trying again under lock");
            // If we failed then try under lock to make sure we get a new writer.
            addDocumentUnderLock(document, tracker);
        }
    }

    private void addDocumentUnderLock(final IndexDocument document, final IndexRunTracker tracker) {
        boolean success = false;
        Long newShardId = null;
        // The shards that refused the document while their writers stayed usable, in the latest attempt.
        final Map<Long, RuntimeException> refusals = new HashMap<>();
        // Interruptible, so that a task waiting behind another thread's add, e.g. one opening a shard on a
        // volume that has stopped answering, can still be stopped.
        lockInterruptibly();
        try {
            // Taken once the lock is held, so that time spent waiting for it, e.g. behind another thread
            // opening a shard, is not taken from the wait for busy shards.
            final long busyDeadlineMs = System.currentTimeMillis() + busyShardWait.toMillis();
            int attempt = 0;
            while (!success && attempt < MAX_ATTEMPTS) {
                refusals.clear();
                final AddOutcome outcome = addDocument(document, tracker, refusals);
                success = outcome == AddOutcome.ADDED;
                if (outcome == AddOutcome.BUSY && System.currentTimeMillis() < busyDeadlineMs) {
                    // Every shard is busy, e.g. as its writer is closing or another node holds its lease. A new
                    // shard would stay in the partition for good, so wait for one of them instead.
                    waitForBusyShards();
                } else if (outcome == AddOutcome.BUSY) {
                    // Still busy after the wait. The busy shards are taken out of use, and new ones take their
                    // places, so that a shard another node holds is not tried for ever.
                    removeBusyShards();
                    attempt++;
                } else if (!success) {
                    throwIfNewShardRefused(newShardId, refusals);
                    // A shard was full or broken, and has left the shards in use, or refused the document as it
                    // holds a field of a type that has since been changed. A new shard takes the document,
                    // within the most that may be made for the partition.
                    if (refusals.isEmpty()) {
                        // A shard left the working set, which the next try tops up.
                        newShardId = null;
                    } else {
                        // A shard made for a field type clash is not counted, as it is made at most once for
                        // the document.
                        newShardId = addActiveShard(indexShardKey, false);
                    }
                    attempt++;
                }
            }

            if (!success) {
                throwIfNewShardRefused(newShardId, refusals);
                throw new IndexException(LogUtil.message("Unable to add a document to any shard of {}. {}",
                        indexShardKey, describeRecentFailures()));
            }
        } finally {
            // Not held if the task was stopped while waiting to take it back.
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void lockInterruptibly() {
        try {
            lock.lockInterruptibly();
        } catch (final InterruptedException e) {
            // The task has been stopped.
            Thread.currentThread().interrupt();
            throw new TaskTerminatedException();
        }
    }

    // Waits without holding the lock, so that other documents of the partition can be added meanwhile.
    private void waitForBusyShards() {
        lock.unlock();
        try {
            Thread.sleep(BUSY_RETRY_INTERVAL.toMillis());
        } catch (final InterruptedException e) {
            // The task has been stopped.
            Thread.currentThread().interrupt();
            throw new TaskTerminatedException();
        }
        lockInterruptibly();
    }

    // A field type clash with a shard made for this document, e.g. as other documents of the old type have
    // gone into it meanwhile, is not tried in yet another shard.
    private static void throwIfNewShardRefused(final Long newShardId, final Map<Long, RuntimeException> refusals) {
        final RuntimeException refusal = newShardId == null
                ? null
                : refusals.get(newShardId);
        if (refusal != null) {
            // Even the new shard refused it, so no more shards are made for it.
            throw new DocumentRefusedException("Unable to index a document: " + refusal.getMessage(), refusal);
        }
    }

    // Tries each shard in turn, starting from the next in rotation. Says BUSY if every shard was busy, or busy
    // or refused the document for a field type clash, as only then is it worth waiting rather than making a
    // new shard: a busy shard may be the one made for the clash. A shard whose writer refuses the document, while
    // staying usable, is passed over and the refusal kept. A failure of this node rather than of a shard, e.g.
    // a volume or the database, is thrown, so that the task fails and is run again, and no shard is made for
    // it.
    private AddOutcome addDocument(final IndexDocument document,
                                   final IndexRunTracker tracker,
                                   final Map<Long, RuntimeException> refusals) {
        final List<IndexShard> indexShards = getIndexShards();
        final int offset = sequence.getAndIncrement();
        final int rem = Math.abs(offset % indexShards.size());

        boolean anyBusy = false;
        boolean anyFailed = false;
        for (int n = 0; n < indexShards.size(); n++) {
            final IndexShard indexShard = indexShards.get((rem + n) % indexShards.size());
            final AddOutcome outcome = addDocument(document, tracker, refusals, indexShard);
            switch (outcome) {
                case ADDED -> {
                    return AddOutcome.ADDED;
                }
                case BUSY -> anyBusy = true;
                case FAILED -> anyFailed = true;
                case REFUSED -> {
                    // Kept in refusals.
                }
            }
        }
        // A shard that left the working set is replaced at once, while a refusal waits for busy shards.
        return anyBusy && !anyFailed
                ? AddOutcome.BUSY
                : AddOutcome.FAILED;
    }

    private AddOutcome addDocument(final IndexDocument document,
                                   final IndexRunTracker tracker,
                                   final Map<Long, RuntimeException> refusals,
                                   final IndexShard indexShard) {
        if (isBusy(indexShard)) {
            return AddOutcome.BUSY;
        }
        try {
            final AtomicReference<IndexShardWriter> toClose = new AtomicReference<>();
            try {
                return indexShardWriterCache.withWriter(indexShard.getId(), indexShardWriter ->
                        addToWriter(document, tracker, refusals, indexShard, indexShardWriter, toClose));
            } finally {
                // Closed once the use has ended, as the close waits for the uses under way.
                final IndexShardWriter unusable = toClose.get();
                if (unusable != null) {
                    indexShardWriterCache.closeIfCurrent(unusable);
                }
            }
        } catch (final DocumentRefusedException
                       | DocumentBrokeWriterException
                       | RunStoppedException
                       | IndexRunTrackingException
                       | NodeStoppingException
                       | TaskTerminatedException e) {
            // Nothing is wrong with the shard, e.g. the task was stopped while waiting for another's open.
            throw e;
        } catch (final ShardBusyException | UncheckedLockObtainException e) {
            // Nothing is wrong with the shard, e.g. another node holds its lease, so it is kept and waited for.
            LOGGER.debug(e::getMessage, e);
            markBusy(indexShard);
            return AddOutcome.BUSY;
        } catch (final ShardBrokenException | ShardFullException e) {
            // The shard can take nothing more, so another takes its place.
            LOGGER.debug(e::getMessage, e);
            recordFailure(indexShard, e);
            // No fault if full or deleted, so the shard that takes its place is not counted against the most
            // that may be made.
            removeActiveShard(indexShard, e instanceof ShardFullException || e instanceof ShardDeletedException,
                    false);
            return AddOutcome.FAILED;
        } catch (final ShardOfAnotherNodeException e) {
            // This node can never write to it, so it is no longer tried. The shard itself is fine, so the one
            // that takes its place is not counted. The task fails, as it would for any failure of this node.
            LOGGER.debug(e::getMessage, e);
            removeActiveShard(indexShard, true, false);
            throw e;
        } catch (final RuntimeException e) {
            // A failure of this node, e.g. a volume that can't be read or a database that can't be reached,
            // which every shard would meet. The shard is kept.
            LOGGER.debug(e::getMessage, e);
            throw e;
        }
    }

    // Adds the document within a use of the shard's writer. A writer found to be unusable is put in toClose, to
    // be closed once the use has ended.
    private AddOutcome addToWriter(final IndexDocument document,
                                   final IndexRunTracker tracker,
                                   final Map<Long, RuntimeException> refusals,
                                   final IndexShard indexShard,
                                   final IndexShardWriter indexShardWriter,
                                   final AtomicReference<IndexShardWriter> toClose) {
        // Recorded first, so that the shard never holds documents of the run that the record does not
        // know about. The tracker puts back what it saved if this fails.
        try {
            beforeAdd(tracker, indexShard, indexShardWriter);
        } catch (final RunStoppedException | DocumentRefusedException e) {
            throw e;
        } catch (final IndexException e) {
            if (indexShardWriter.isLeaseLost()) {
                // The purge before writing found that the writer has lost its lease on the shard. The shard is
                // fine, and is opened again once the lease can be claimed.
                LOGGER.debug(e::getMessage, e);
                toClose.set(indexShardWriter);
                markBusy(indexShard);
                return AddOutcome.BUSY;
            }
            if (indexShardWriter.isUnusable()) {
                toClose.set(indexShardWriter);
            }
            // E.g. a disk that is failing, met by the purge, which is no fault of the shard's. The shard is kept
            // and the task fails, to be run again.
            LOGGER.error(e::getMessage, e);
            throw e;
        }
        try {
            indexShardWriter.addDocument(document);
            tracker.added(indexShard.getId(), indexShardWriter.getWriterId());
            return AddOutcome.ADDED;

        } catch (final ShardFullException e) {
            tracker.addFailed(indexShard.getId(), indexShardWriter.getWriterId());
            // Closed, as nothing more can be added to it.
            toClose.set(indexShardWriter);
            throw e;

        } catch (final IndexException e) {
            // The writer has lost its lease on the shard, which is fine, and is opened again once the lease can
            // be claimed.
            LOGGER.debug(e::getMessage, e);
            tracker.addFailed(indexShard.getId(), indexShardWriter.getWriterId());
            toClose.set(indexShardWriter);
            markBusy(indexShard);
            return AddOutcome.BUSY;

        } catch (final RuntimeException e) {
            tracker.addFailed(indexShard.getId(), indexShardWriter.getWriterId());
            final boolean unusable = indexShardWriter.isUnusable();
            if (isInterrupt(e)) {
                // The task was stopped while Lucene waited, e.g. for a flush to catch up. Nothing is wrong
                // with the document or the shard.
                if (unusable) {
                    toClose.set(indexShardWriter);
                }
                Thread.currentThread().interrupt();
                throw new TaskTerminatedException();
            }
            if (unusable) {
                // Close it or it would be used again for every document.
                toClose.set(indexShardWriter);
                final String corruptReason = indexShardWriter.getCorruptReason();
                if (corruptReason != null) {
                    // The shard itself is unusable. Closing the writer marks it as corrupt, and another shard
                    // takes its place.
                    throw new ShardCorruptException("Index shard " + indexShard.getId() + " is corrupt: "
                                                    + corruptReason, e);
                }
            }
            if (indexShardWriter.isLeaseLost()) {
                // Lucene was refused a file as the lease had gone, which is no failure of the disk. The shard
                // is fine, and is opened again once the lease can be claimed.
                LOGGER.debug(e::getMessage, e);
                toClose.set(indexShardWriter);
                markBusy(indexShard);
                return AddOutcome.BUSY;
            }
            if (isIoFailure(e)) {
                // E.g. a disk that is failing or full, which is no fault of the shard's or the document's. The
                // shard is kept and the task fails, to be run again.
                LOGGER.error(e::getMessage, e);
                throw e;
            }
            if (!unusable) {
                // Lucene refused the document and its writer is fine.
                LOGGER.debug(e::getMessage, e);
                if (!indexShardWriter.isFieldTypeClash(e)) {
                    // The fault is in the document, so no other shard would take it either, and none is
                    // made for it.
                    throw new DocumentRefusedException("Unable to index a document: " + e.getMessage(), e);
                }
                // The type of a field has changed since the shard was made, which another shard may take.
                refusals.put(indexShard.getId(), e);
                return AddOutcome.REFUSED;
            }
            if (!indexShardWriter.isBrokenBy(e)) {
                // Unusable for some other reason, e.g. it has lost its lease. The shard is fine, and is opened
                // again.
                LOGGER.debug(e::getMessage, e);
                markBusy(indexShard);
                return AddOutcome.BUSY;
            }
            // The document itself broke the writer. It would break every other writer it was tried in, so it
            // is not tried again. The shard itself may be fine, so it is kept and opened again.
            LOGGER.error(e::getMessage, e);
            throw new DocumentBrokeWriterException(indexShard.getId(), e);
        }
    }

    // A failure to read or write a file, e.g. of a full or failing disk, which no document or shard is to
    // blame for.
    // Lucene's ThreadInterruptedException carries the InterruptedException, which also cleared the flag.
    private static boolean isInterrupt(final Throwable e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof InterruptedException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private static boolean isIoFailure(final Throwable e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof IOException || cause instanceof UncheckedIOException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    // Kept for the message of a document that no shard would take, so that it says why.
    private void recordFailure(final IndexShard indexShard, final RuntimeException e) {
        synchronized (recentFailures) {
            recentFailures.addLast("index shard " + indexShard.getId() + ": " + e.getMessage());
            while (recentFailures.size() > MAX_RECENT_FAILURES) {
                recentFailures.removeFirst();
            }
        }
    }

    private String describeRecentFailures() {
        synchronized (recentFailures) {
            return recentFailures.isEmpty()
                    ? "No shard failed."
                    : "Recent failures: " + String.join("; ", recentFailures);
        }
    }

    private boolean isBusy(final IndexShard indexShard) {
        final Long untilMs = busyUntilMs.get(indexShard.getId());
        if (untilMs == null) {
            return false;
        }
        if (System.currentTimeMillis() >= untilMs) {
            busyUntilMs.remove(indexShard.getId(), untilMs);
            return false;
        }
        return true;
    }

    private void markBusy(final IndexShard indexShard) {
        busyUntilMs.put(indexShard.getId(), System.currentTimeMillis() + BUSY_RETRY_INTERVAL.toMillis());
    }

    // Failing to record that the run is writing to the shard is no fault of the shard's, so it is not taken out
    // of use, and nothing is added to it.
    private static void beforeAdd(final IndexRunTracker tracker,
                                  final IndexShard indexShard,
                                  final IndexShardWriter indexShardWriter) {
        try {
            tracker.beforeAdd(indexShard.getId(), indexShardWriter);
        } catch (final IndexException e) {
            // Includes a stop of the run.
            throw e;
        } catch (final RuntimeException e) {
            throw new IndexRunTrackingException("Unable to record that index shard " + indexShard.getId()
                                                + " is being written to: " + e.getMessage(), e);
        }
    }

    // The working set, reloaded once it is older than the refresh, and topped up if short.
    private List<IndexShard> getIndexShards() {
        if (System.currentTimeMillis() - loadedMs >= shardListRefresh.toMillis()
            && reloading.compareAndSet(false, true)) {
            // One thread reloads, while the others go on with the working set as it is.
            try {
                reload();
            } catch (final RuntimeException e) {
                // Tried again at the next refresh, not for every document, e.g. while the database is down.
                loadedMs = System.currentTimeMillis();
                LOGGER.error(() -> LogUtil.message("Unable to reload the shards of {}: {}",
                        indexShardKey, LogUtil.exceptionMessage(e)), e);
            } finally {
                reloading.set(false);
            }
        }
        final List<IndexShard> list = indexShards;
        if (list.size() >= shardsPerPartition
            || (!list.isEmpty() && System.currentTimeMillis() - topUpFailedMs < TOP_UP_RETRY_INTERVAL.toMillis())) {
            // A top up that failed, e.g. as the most shards that may be made have been, is not tried again for
            // every document while there are shards to write to.
            return list;
        }
        return ensureShards(true);
    }

    // Loads the working set again from the database, e.g. to take in shards that other nodes have left on a
    // shared volume, or to wind a partition with extra shards back down. The shards found busy may be tried
    // again.
    private void reload() {
        // Queried outside the lock, so that adds go on meanwhile, and then merged with what changed since.
        final Set<Long> queried = idsOf(indexShards);
        final List<IndexShard> found = findShards(queried);
        synchronized (this) {
            busyShardIds.clear();
            final Set<Long> foundIds = idsOf(found);
            final List<IndexShard> list = new ArrayList<>();
            int counted = 0;
            for (final IndexShard indexShard : indexShards) {
                final long id = indexShard.getId();
                // Added since the query, which could not have seen it.
                final boolean addedSince = !queried.contains(id) && !foundIds.contains(id);
                if (clashShardIds.contains(id)) {
                    // Kept beyond the number written to at once, as documents with the field's new type need
                    // it, and dropping it would only have another made for them.
                    list.add(indexShard);
                } else if (addedSince) {
                    list.add(indexShard);
                    counted++;
                }
            }
            final Set<Long> kept = idsOf(list);
            for (final IndexShard indexShard : found) {
                final long id = indexShard.getId();
                // Not one taken out of the working set since the query.
                if (counted < shardsPerPartition
                    && !kept.contains(id)
                    && !excludedShardIds.contains(id)
                    && !clashShardIds.contains(id)) {
                    list.add(indexShard);
                    counted++;
                    if (!queried.contains(id) && uncountedReplacements > 0) {
                        // It takes the place of a shard that left for no fault.
                        uncountedReplacements--;
                    }
                }
            }
            LOGGER.debug(() -> LogUtil.message("Reloaded the shards of {}: {}", indexShardKey, idsOf(list)));
            indexShards = list;
            loadedMs = System.currentTimeMillis();
        }
    }

    private static Set<Long> idsOf(final List<IndexShard> indexShards) {
        final Set<Long> ids = new HashSet<>();
        indexShards.forEach(indexShard -> ids.add(indexShard.getId()));
        return ids;
    }

    // Tops the working set up to the number written to at once, first with shards that exist, then with new
    // ones, within the most that may be made. A failure with shards left goes on with them.
    private synchronized List<IndexShard> ensureShards(final boolean counted) {
        final List<IndexShard> list = new ArrayList<>(indexShards);
        try {
            if (list.size() < shardsPerPartition) {
                final Set<Long> inUse = idsOf(list);
                for (final IndexShard indexShard : findShards(Set.of())) {
                    if (list.size() < shardsPerPartition && !inUse.contains(indexShard.getId())) {
                        list.add(indexShard);
                        if (uncountedReplacements > 0) {
                            // It takes the place of a shard that left for no fault.
                            uncountedReplacements--;
                        }
                    }
                }
            }
            while (list.size() < shardsPerPartition) {
                list.add(createNewShard(indexShardKey, counted));
            }
            topUpFailedMs = 0;
        } catch (final RuntimeException e) {
            if (list.isEmpty()) {
                throw e;
            }
            // E.g. the most shards that may be made have been, while there are shards that can still take
            // documents.
            topUpFailedMs = System.currentTimeMillis();
            LOGGER.debug(() -> LogUtil.message("Going on with {} shards of {}: {}",
                    list.size(), indexShardKey, LogUtil.exceptionMessage(e)));
        } finally {
            // Including those made before a failure, which would otherwise never be used.
            indexShards = list;
        }
        return list;
    }

    // Makes a shard beyond the working set, for a document that the shards in it refused as the type of one
    // of its fields has changed.
    private synchronized long addActiveShard(final IndexShardKey indexShardKey, final boolean counted) {
        LOGGER.debug("Adding shard for key {}", indexShardKey);
        final IndexShard indexShard = createNewShard(indexShardKey, counted);
        final List<IndexShard> list = new ArrayList<>(indexShards);
        list.add(indexShard);
        indexShards = list;
        clashShardIds.add(indexShard.getId());
        return indexShard.getId();
    }

    // Takes a shard out of the working set, and keeps it out: for good, e.g. if it is full or broken, or until
    // the next reload if it was only busy. A shard that left for no fault is replaced without counting against
    // the most that may be made, once only however many threads find it so.
    private synchronized void removeActiveShard(final IndexShard indexShard,
                                                final boolean uncounted,
                                                final boolean untilReload) {
        final List<IndexShard> list = new ArrayList<>(indexShards);
        // By id, as a reload may have replaced the object since the caller took it.
        final boolean removed = list.removeIf(shard -> shard.getId().equals(indexShard.getId()));
        indexShards = list;
        busyUntilMs.remove(indexShard.getId());
        final boolean clash = clashShardIds.remove(indexShard.getId());
        // A shard has left, so the working set is topped up at once.
        topUpFailedMs = 0;
        if (untilReload) {
            busyShardIds.add(indexShard.getId());
        } else {
            excludedShardIds.add(indexShard.getId());
        }
        // Not a shard made for a field type clash, which leaves no place in the working set to fill, and whose
        // replacement is made uncounted anyway. Left unused, its credit would let a later shard past the cap.
        if (removed && uncounted && !clash) {
            uncountedReplacements++;
        }
    }

    private synchronized void removeBusyShards() {
        for (final IndexShard indexShard : indexShards) {
            if (busyUntilMs.containsKey(indexShard.getId())) {
                LOGGER.info(() -> LogUtil.message("Index shard {} of {} has been busy for longer than {}, so it "
                                                  + "is no longer used", indexShard.getId(), indexShardKey,
                        busyShardWait));
                removeActiveShard(indexShard, false, true);
            }
        }
    }

    // Finds the shards of the partition that can take documents, best first. They are this node's shards, and
    // closed shards that no node holds on shared volumes, as a closed shard on a shared volume belongs to no
    // node. Using those before making more stops every restart and scale-up adding shards. Shards in the
    // working set, and those already open, come first, then this node's local shards with most room. Shared
    // shards are ordered by a hash of this node and the shard, so that nodes try different ones first, and do
    // not all try to claim the same one.
    private List<IndexShard> findShards(final Set<Long> inWorkingSet) {
        final FindIndexShardCriteria criteria = FindIndexShardCriteria.matchAll();
        criteria.getNodeNameSet().add(nodeInfo.getThisNodeName());
        criteria.getIndexUuidSet().add(indexShardKey.getIndexUuid());
        criteria.getPartition().setString(indexShardKey.getPartition().getLabel());

        final Map<Long, IndexShard> candidates = new LinkedHashMap<>();
        NullSafe.list(NullSafe.get(indexShardDao.find(criteria), ResultPage::getValues))
                .forEach(indexShard -> candidates.put(indexShard.getId(), indexShard));
        NullSafe.list(indexShardDao.findUnleasedShardsOnSharedVolumes(
                        indexShardKey.getIndexUuid(),
                        indexShardKey.getPartition().getLabel()))
                .forEach(indexShard -> candidates.putIfAbsent(indexShard.getId(), indexShard));

        final List<IndexShard> usable = new ArrayList<>();
        for (final IndexShard indexShard : candidates.values()) {
            if (isUsable(indexShard)) {
                usable.add(indexShard);
            }
        }
        final String thisNodeName = nodeInfo.getThisNodeName();
        usable.sort(Comparator
                .comparing((IndexShard indexShard) -> !inWorkingSet.contains(indexShard.getId())
                                                      && getSlotState(indexShard) != State.OPEN)
                .thenComparing(ActiveShards::isOnSharedVolume)
                .thenComparingLong(indexShard -> isOnSharedVolume(indexShard)
                        ? shuffleKey(thisNodeName, indexShard.getId())
                        : NullSafe.getOrElse(indexShard, IndexShard::getDocumentCount, 0)));
        LOGGER.debug(() -> LogUtil.message("Found {} usable shards of {} out of {}",
                usable.size(), indexShardKey, candidates.size()));
        return usable;
    }

    // Whether the shard can take documents: not deleted, full or corrupt, nor taken out of the working set, on
    // a volume in use with room, of the current version, and not found broken by this node. One being opened
    // or closed here is usable: an add waits for it, as for any busy shard, rather than make another.
    private boolean isUsable(final IndexShard indexShard) {
        final IndexShardStatus status = indexShard.getStatus();
        final IndexVolume volume = indexShard.getVolume();
        final State state = getSlotState(indexShard);
        final boolean usable = status != null
                               && REQUIRED_SHARD_STATES.contains(status)
                               && NullSafe.getOrElse(indexShard, IndexShard::getDocumentCount, 0)
                                  < maxDocsPerShard
                               && volume != null
                               && !volume.getCapacityInfo().isFull()
                               && VolumeUseState.ACTIVE.equals(volume.getState())
                               && isCurrentVersion(indexShard)
                               && !excludedShardIds.contains(indexShard.getId())
                               && !busyShardIds.contains(indexShard.getId())
                               && state != State.BROKEN;
        if (!usable) {
            LOGGER.debug(() -> LogUtil.message("Ignoring shard {} with status: {}, docCount: {}, slot: {}",
                    indexShard.getId(), status, indexShard.getDocumentCount(), state));
        }
        return usable;
    }

    private State getSlotState(final IndexShard indexShard) {
        return Objects.requireNonNullElse(indexShardWriterCache.getSlotState(indexShard.getId()), State.CLOSED);
    }

    // The same for a node and shard every time, but in a different order of shards for each node. The bits
    // are mixed as in MurmurHash3's finaliser, as a plain hash would order shards alike for every node.
    private static long shuffleKey(final String nodeName, final long shardId) {
        long key = nodeName.hashCode() * 0x9E3779B97F4A7C15L + shardId;
        key = (key ^ (key >>> 33)) * 0xFF51AFD7ED558CCDL;
        key = (key ^ (key >>> 33)) * 0xC4CEB9FE1A85EC53L;
        return key ^ (key >>> 33);
    }

    /// @return How many shards of the partition are written to at once.
    Integer getShardsPerPartition() {
        return shardsPerPartition;
    }

    /// @return How many documents a shard of the partition can hold.
    Integer getMaxDocsPerShard() {
        return maxDocsPerShard;
    }

    private static boolean isOnSharedVolume(final IndexShard indexShard) {
        return NullSafe.test(indexShard.getVolume(), IndexVolume::isShared);
    }

    private static boolean isCurrentVersion(final IndexShard indexShard) {
        try {
            return LuceneVersionUtil.CURRENT_LUCENE_VERSION.equals(
                    LuceneVersionUtil.getLuceneVersion(indexShard.getIndexVersion()));
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            return false;
        }
    }

    // The only place a shard is made. Other than the shards the partition starts with, those made for a field
    // type clash, and those that take the places of full or deleted shards, at most as many shards as are
    // written to at once are made for the partition in each window, so that a fault that every new shard meets,
    // or one that keeps recurring, can't fill the partition with shards that stay for good. Past that the
    // document fails, with the reasons.
    private synchronized IndexShard createNewShard(final IndexShardKey indexShardKey, final boolean counted) {
        if (!counted) {
            return createShard(indexShardKey);
        }
        if (uncountedReplacements > 0) {
            uncountedReplacements--;
            return createShard(indexShardKey);
        }
        if (!newShardHistory.tryRecord(indexShardKey, System.currentTimeMillis(), newShardWindow,
                shardsPerPartition)) {
            throw new IndexException(LogUtil.message(
                    "Unable to add a document to {} as {} new shards have been made for it in the last {}, the "
                    + "most allowed. {}",
                    indexShardKey, shardsPerPartition, newShardWindow,
                    describeRecentFailures()));
        }
        // Counted before it is made, as a shard whose making fails part way may still be left.
        return createShard(indexShardKey);
    }

    private IndexShard createShard(final IndexShardKey indexShardKey) {
        final String thisNodeName = nodeInfo.getThisNodeName();
        LOGGER.debug("Creating shard for key {} on {}", indexShardKey, thisNodeName);
        return indexShardCreator.createIndexShard(indexShardKey, thisNodeName);
    }


    // --------------------------------------------------------------------------------


    // How an attempt to add a document to a shard, or to any of the shards, went.
    private enum AddOutcome {
        ADDED,
        // Nothing is wrong with the shard, which is worth waiting for.
        BUSY,
        // The shard refused the document as the type of a field has changed since it was made.
        REFUSED,
        FAILED
    }
}
