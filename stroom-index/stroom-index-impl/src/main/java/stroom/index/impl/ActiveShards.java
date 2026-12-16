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

import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeUseState;
import stroom.index.shared.LuceneVersion;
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
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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

    /// How long a document waits for busy shards before they are replaced.
    static final Duration DEFAULT_BUSY_SHARD_WAIT = Duration.ofSeconds(30);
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
    // When each shard made in the window was made, oldest first. Guarded by this object.
    private final Deque<Long> newShardTimesMs = new ArrayDeque<>();
    // How many shards have left use for no fault, i.e. full or deleted, and have still to be replaced. Their
    // replacements are not counted against the most that may be made. Guarded by this object.
    private int uncountedReplacements;
    // The latest failures that took shards out of use, oldest first. Guarded by itself.
    private final Deque<String> recentFailures = new ArrayDeque<>();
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
                DEFAULT_NEW_SHARD_WINDOW);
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
    ActiveShards(final NodeInfo nodeInfo,
                 final IndexShardWriterCache indexShardWriterCache,
                 final IndexShardDao indexShardDao,
                 final IndexShardCreator indexShardCreator,
                 final Integer shardsPerPartition,
                 final Integer maxDocsPerShard,
                 final IndexShardKey indexShardKey,
                 final Duration busyShardWait,
                 final Duration newShardWindow) {
        this.busyShardWait = busyShardWait;
        this.newShardWindow = newShardWindow;
        this.nodeInfo = nodeInfo;
        this.indexShardWriterCache = indexShardWriterCache;
        this.indexShardDao = indexShardDao;
        this.indexShardCreator = indexShardCreator;
        this.shardsPerPartition = shardsPerPartition;
        this.maxDocsPerShard = maxDocsPerShard;
        this.indexShardKey = indexShardKey;

        indexShards = new ArrayList<>();
        indexShards.addAll(getExistingShards(indexShardKey));
        // The shards the partition starts with are not counted against the most that may be made.
        ensureShards(false);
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
        lock.lock();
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
                    // A shard made for a field type clash is not counted, as it is made at most once for the
                    // document.
                    newShardId = addActiveShard(indexShardKey, refusals.isEmpty());
                    attempt++;
                }
            }

            if (!success) {
                throwIfNewShardRefused(newShardId, refusals);
                throw new IndexException(LogUtil.message("Unable to add a document to any shard of {}. {}",
                        indexShardKey, describeRecentFailures()));
            }
        } finally {
            lock.unlock();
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
        } finally {
            lock.lock();
        }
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

    // Tries each shard in turn, starting from the next in rotation. Says BUSY if every shard was busy, as only
    // then is it worth waiting rather than making a new shard. A shard whose writer refuses the document, while
    // staying usable, is passed over and the refusal kept. A failure of this node rather than of a shard, e.g.
    // a volume or the database, is thrown, so that the task fails and is run again, and no shard is made for
    // it.
    private AddOutcome addDocument(final IndexDocument document,
                                   final IndexRunTracker tracker,
                                   final Map<Long, RuntimeException> refusals) {
        final List<IndexShard> indexShards = getIndexShards();
        final int offset = sequence.getAndIncrement();
        final int rem = Math.abs(offset % indexShards.size());

        boolean onlyBusy = true;
        for (int n = 0; n < indexShards.size(); n++) {
            final IndexShard indexShard = indexShards.get((rem + n) % indexShards.size());
            final AddOutcome outcome = addDocument(document, tracker, refusals, indexShard);
            if (outcome == AddOutcome.ADDED) {
                return AddOutcome.ADDED;
            }
            onlyBusy &= outcome == AddOutcome.BUSY;
        }
        return onlyBusy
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
            removeActiveShard(indexShard, e instanceof ShardFullException || e instanceof ShardDeletedException);
            return AddOutcome.FAILED;
        } catch (final ShardOfAnotherNodeException e) {
            // This node can never write to it, so it is no longer tried. The shard itself is fine, so the one
            // that takes its place is not counted. The task fails, as it would for any failure of this node.
            LOGGER.debug(e::getMessage, e);
            removeActiveShard(indexShard, true);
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
            if (indexShardWriter.isUnusable()) {
                toClose.set(indexShardWriter);
            }
            if (isIoFailure(e)) {
                // E.g. a disk that is failing, met by the purge, which is no fault of the shard's. The shard is
                // kept and the task fails, to be run again.
                LOGGER.error(e::getMessage, e);
                throw e;
            }
            // The purge before writing found that the writer has lost its lease on the shard. The shard is
            // fine, and is opened again once the lease can be claimed.
            LOGGER.debug(e::getMessage, e);
            toClose.set(indexShardWriter);
            markBusy(indexShard);
            return AddOutcome.BUSY;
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
                return AddOutcome.FAILED;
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

    private List<IndexShard> getIndexShards() {
        List<IndexShard> indexShards = this.indexShards;

        if (indexShards.size() < shardsPerPartition) {
            indexShards = ensureShards(true);
        }
        return indexShards;
    }

    private synchronized List<IndexShard> ensureShards(final boolean counted) {
        LOGGER.debug(() -> LogUtil.message(
                "ensureShards, indexShards size before: {}", NullSafe.size(indexShards)));
        final List<IndexShard> list = new ArrayList<>(indexShards);
        try {
            while (list.size() < shardsPerPartition) {
                list.add(createNewShard(indexShardKey, counted));
            }
        } catch (final RuntimeException e) {
            if (list.isEmpty()) {
                throw e;
            }
            // E.g. the most shards that may be made have been, while there are shards that can still take
            // documents.
            LOGGER.debug(() -> LogUtil.message("Going on with {} shards of {}: {}",
                    list.size(), indexShardKey, LogUtil.exceptionMessage(e)));
        } finally {
            // Including those made before a failure, which would otherwise never be used.
            indexShards = list;
        }
        LOGGER.debug(() -> LogUtil.message(
                "ensureShards, indexShards size after: {}", NullSafe.size(indexShards)));
        return list;
    }

    private synchronized long addActiveShard(final IndexShardKey indexShardKey, final boolean counted) {
        LOGGER.debug("Adding shard for key {}", indexShardKey);
        final IndexShard indexShard = createNewShard(indexShardKey, counted);
        final List<IndexShard> list = new ArrayList<>(indexShards);
        list.add(indexShard);
        indexShards = list;
        return indexShard.getId();
    }

    // Takes a shard out of use. A shard that left for no fault is replaced without counting against the most
    // that may be made, once only however many threads find it so.
    private synchronized void removeActiveShard(final IndexShard indexShard, final boolean uncounted) {
        final List<IndexShard> list = new ArrayList<>(indexShards);
        final boolean removed = list.remove(indexShard);
        indexShards = list;
        busyUntilMs.remove(indexShard.getId());
        if (removed && uncounted) {
            uncountedReplacements++;
        }
    }

    private synchronized void removeBusyShards() {
        for (final IndexShard indexShard : indexShards) {
            if (busyUntilMs.containsKey(indexShard.getId())) {
                LOGGER.info(() -> LogUtil.message("Index shard {} of {} has been busy for longer than {}, so it "
                                                  + "is no longer used", indexShard.getId(), indexShardKey,
                        busyShardWait));
                removeActiveShard(indexShard, false);
            }
        }
    }

    /**
     * Finds existing shards for the specified key.
     */
    private List<IndexShard> getExistingShards(final IndexShardKey indexShardKey) {
        // Get all index shards that are owned by this node.
        final FindIndexShardCriteria criteria = FindIndexShardCriteria.matchAll();
        criteria.getNodeNameSet().add(nodeInfo.getThisNodeName());
        criteria.getIndexUuidSet().add(indexShardKey.getIndexUuid());
        criteria.getPartition().setString(indexShardKey.getPartition().getLabel());

        final List<IndexShard> indexShards = new ArrayList<>();
        final ResultPage<IndexShard> indexShardResultPage = indexShardDao.find(criteria);
        LOGGER.debug(() -> LogUtil.message(
                "getExistingShards(), found {} un-filtered shards, maxDocsPerShard: {}",
                NullSafe.getOrElse(indexShardResultPage, ResultPage::size, 0),
                maxDocsPerShard));

        // A closed shard on a shared volume belongs to no node, so use one that has room, whichever node
        // wrote it, before creating another. Otherwise every restart and scale-up would add shards. The
        // shard only becomes this node's when its lease is claimed on opening it, which another node may
        // do first.
        final Map<Long, IndexShard> candidates = new LinkedHashMap<>();
        indexShardResultPage.getValues().forEach(indexShard -> candidates.put(indexShard.getId(), indexShard));
        final Set<Long> ownShardIds = Set.copyOf(candidates.keySet());
        NullSafe.list(indexShardDao.findUnleasedShardsOnSharedVolumes(
                        indexShardKey.getIndexUuid(),
                        indexShardKey.getPartition().getLabel()))
                .forEach(indexShard -> candidates.putIfAbsent(indexShard.getId(), indexShard));

        for (final IndexShard indexShard : candidates.values()) {
            // Look for non deleted, non-full, non-corrupt index shards.
            final IndexShardStatus status = indexShard.getStatus();
            final boolean isVolumeFull = indexShard.getVolume().getCapacityInfo().isFull();
            final VolumeUseState volumeUseState = indexShard.getVolume().getState();

            // Get the lucene version for the shard.
            LuceneVersion luceneVersion = null;
            try {
                luceneVersion = LuceneVersionUtil.getLuceneVersion(indexShard.getIndexVersion());
            } catch (final RuntimeException e) {
                // Ignore not supported version exception.
                LOGGER.debug(e::getMessage, e);
            }

            // Take no more shards on shared volumes than are needed to make up the number wanted. Every shard
            // in the list gets opened, so taking them all would have one node hold every closed shard of the
            // partition and leave the other nodes to create new ones. That goes for the ones this node wrote
            // too, which are tried first, as a node becomes the node of every shared shard it claims, if
            // only to prune it. Only this node can write to its shards on local volumes, so it takes them all.
            final boolean onSharedVolume = NullSafe.test(indexShard.getVolume(), IndexVolume::isShared);
            final boolean wanted = (ownShardIds.contains(indexShard.getId()) && !onSharedVolume)
                                   || indexShards.size() < shardsPerPartition;

            if (wanted
                && status != null
                && REQUIRED_SHARD_STATES.contains(status)
                && indexShard.getDocumentCount() < maxDocsPerShard
                && !isVolumeFull
                && VolumeUseState.ACTIVE.equals(volumeUseState)
                && LuceneVersionUtil.CURRENT_LUCENE_VERSION.equals(luceneVersion)) {
                indexShards.add(indexShard);
            } else {
                LOGGER.debug(() -> LogUtil.message(
                        "Ignoring shard {} with status: {}, docCount: {}, isVolumeFull: {}, volumeUseStata: {}",
                        indexShard.getId(), status, indexShard.getDocumentCount(), isVolumeFull, volumeUseState));
            }
        }
        LOGGER.debug(() -> LogUtil.message(
                "getExistingShards(), indexShards size: {}", NullSafe.size(indexShards)));
        return indexShards;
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
        final long nowMs = System.currentTimeMillis();
        while (!newShardTimesMs.isEmpty() && nowMs - newShardTimesMs.peekFirst() >= newShardWindow.toMillis()) {
            newShardTimesMs.removeFirst();
        }
        if (newShardTimesMs.size() >= shardsPerPartition) {
            throw new IndexException(LogUtil.message(
                    "Unable to add a document to {} as {} new shards have been made for it in the last {}, the "
                    + "most allowed. {}",
                    indexShardKey, newShardTimesMs.size(), newShardWindow, describeRecentFailures()));
        }
        final IndexShard indexShard = createShard(indexShardKey);
        newShardTimesMs.addLast(nowMs);
        return indexShard;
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
        FAILED
    }
}
