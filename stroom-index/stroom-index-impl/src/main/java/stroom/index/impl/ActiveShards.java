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
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeUseState;
import stroom.node.api.NodeInfo;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/// The shards of one index partition that this node writes to, chosen from facts (D6): the database's rows of
/// the partition's shards, and this node's slots for them. Only the last choice is kept: the partition's
/// usable shards, ranked, of which the first `shardsPerPartition` are written to. Nothing else is remembered,
/// e.g. which shards left or were made for a field type clash, so making this object again loses nothing.
public class ActiveShards {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ActiveShards.class);

    // How many of the latest failures a document that no shard would take reports.
    private static final int MAX_RECENT_FAILURES = 5;

    /// How often the shards to write to are chosen again, e.g. to wind a partition with extra shards back
    /// down.
    static final Duration DEFAULT_SHARD_LIST_REFRESH = Duration.ofMinutes(1);

    /// How long a use of a writer, or a read or write of a shard's files, may take before the slot has hung.
    /// A document waits twice this for busy shards, so that a slot that has hung can still be replaced for it.
    static final Duration DEFAULT_BUSY_SHARD_WAIT = Duration.ofSeconds(30);

    /// The most counted shards a partition may have, as a multiple of `shardsPerPartition`, past which no new
    /// shard is made for it, so that a fault that every new shard meets can't fill it with shards (D6).
    static final int CAP_MULTIPLE = 2;

    /// The most counted shards a partition may have, as a multiple of `shardsPerPartition`, past which no
    /// shard is made for a field type clash.
    static final int CLASH_ALLOWANCE_MULTIPLE = 4;

    /// How long a shard marked as corrupt counts towards the cap, so that a fault that breaks every new shard
    /// is held to the cap a day, and an old corruption never stops a partition.
    static final Duration CORRUPT_COUNTED_FOR = Duration.ofDays(1);

    // The least time between choices made as a chosen shard left, so that a shard that stays unusable can't
    // make every document choose again.
    static final Duration LEAST_CHOICE_INTERVAL = Duration.ofSeconds(1);
    // How often a partition that can't have a shard made that it needs is warned of, and how long one that
    // was past its clash allowance is reported as such.
    static final Duration LIMIT_WARNING_INTERVAL = Duration.ofHours(1);

    // How long to wait between tries while every shard is busy.
    private static final Duration BUSY_RETRY_INTERVAL = Duration.ofMillis(100);
    // How long a shard that left at fault, e.g. as its volume failed as it opened, is kept out of the chosen
    // shards, so that it isn't chosen again from its row, which may still say it is fine, at each choice.
    static final Duration LEFT_AT_FAULT_HOLD = Duration.ofMinutes(1);
    // How long a thread with no shard left to write to waits for the one making a shard before it goes on.
    private static final Duration MAKING_LOCK_WAIT = Duration.ofMillis(100);

    private final NodeInfo nodeInfo;
    private final IndexShardWriterCache indexShardWriterCache;
    private final IndexShardDao indexShardDao;
    private final IndexShardCreator indexShardCreator;
    private final IndexShardKey indexShardKey;
    // Held by the one thread making a shard of the partition, for a top up or a field type clash.
    private final ReentrantLock makingLock = new ReentrantLock();
    private final Integer shardsPerPartition;
    private final Integer maxDocsPerShard;
    private final AtomicInteger sequence = new AtomicInteger();
    private final Duration busyShardWait;
    private final Duration permitWait;
    private final Duration shardListRefresh;
    private final LongSupplier clock;
    private final AtomicBoolean choosing = new AtomicBoolean();
    // The latest failures that took shards out of use, oldest first. Guarded by itself.
    private final Deque<String> recentFailures = new ArrayDeque<>();
    // The shards made since the latest choice began, which its query may not have seen. Guarded by this object.
    private final Map<Long, IndexShard> madeSinceChoice = new LinkedHashMap<>();
    // Guarded by this object. Shards made for a field type clash whose document is not yet in them, kept out
    // of the chosen set so that no document of the old type can fix their field types first.
    private final Set<Long> heldBack = new HashSet<>();
    // When each shard that lately left at fault left, so that it is kept out of the chosen shards for a while.
    private final Map<Long, Long> leftAtFaultMs = new ConcurrentHashMap<>();
    // When a choice was last tried, whether or not its query worked.
    private volatile long choiceTriedMs;
    // A chosen shard has left, so the shards are chosen again soon.
    private volatile boolean choiceWanted;
    // The number of the choice that could not be topped up, so that it is not tried again for every document.
    private volatile long topUpFailedNumber = -1;
    // Why the last top up made no shard, for the failure of a document that no shard took, while the choice
    // it was made for, topUpFailedNumber, is still the last.
    private volatile String topUpRefusal;
    // When the chosen shards' slots were last checked for having become replaceable.
    private volatile long replaceableCheckedMs;
    // When warnings last said the partition is at its cap, past its clash allowance, or going on with fewer
    // shards than it writes to at once, each logged at most once an hour.
    private final AtomicLong capWarnedMs = new AtomicLong(Long.MIN_VALUE);
    private final AtomicLong clashWarnedMs = new AtomicLong(Long.MIN_VALUE);
    private final AtomicLong shortfallWarnedMs = new AtomicLong(Long.MIN_VALUE);
    // The volumes of shards that left at fault, e.g. corrupt, with when, so that new shards avoid them for a
    // day, as they do volumes with a shard marked CORRUPT, even before the database says so. Guarded by this.
    private final Map<Integer, Long> faultVolumesMs = new HashMap<>();
    // When a document of a static index was last failed as the partition was past its clash allowance, or null.
    private volatile Long clashAllowanceReachedMs;
    // The last choice. Replaced, never changed, under this object.
    private volatile Choice choice;

    /// Chooses the shards of a partition to write to.
    ///
    /// @param nodeInfo              This node.
    /// @param indexShardWriterCache The slots of the shards this node writes to.
    /// @param indexShardDao         Finds the partition's shards.
    /// @param indexShardCreator     Makes new shards.
    /// @param shardsPerPartition    How many shards the partition is written to at once.
    /// @param maxDocsPerShard       How many documents a shard can hold.
    /// @param indexShardKey         The index and partition.
    /// @throws RuntimeException If the partition's shards can't be found, e.g. as the database is down.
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
                DEFAULT_BUSY_SHARD_WAIT.multipliedBy(2),
                DEFAULT_SHARD_LIST_REFRESH,
                System::currentTimeMillis);
    }

    /// Chooses the shards of a partition to write to, with the given waits.
    ///
    /// @param nodeInfo              This node.
    /// @param indexShardWriterCache The slots of the shards this node writes to.
    /// @param indexShardDao         Finds the partition's shards.
    /// @param indexShardCreator     Makes new shards.
    /// @param shardsPerPartition    How many shards the partition is written to at once.
    /// @param maxDocsPerShard       How many documents a shard can hold.
    /// @param indexShardKey         The index and partition.
    /// @param busyShardWait         Half how long a document waits for busy shards before it fails.
    /// @param permitWait            How long a document waits for busy shards while one of them waits for a
    ///                              permit, `flushTimeout`, if longer than twice `busyShardWait`. Zero or
    ///                              negative means without limit.
    /// @param shardListRefresh      How often the shards to write to are chosen again.
    /// @param clock                 The time now, in epoch milliseconds.
    /// @throws RuntimeException If the partition's shards can't be found, e.g. as the database is down.
    ActiveShards(final NodeInfo nodeInfo,
                 final IndexShardWriterCache indexShardWriterCache,
                 final IndexShardDao indexShardDao,
                 final IndexShardCreator indexShardCreator,
                 final Integer shardsPerPartition,
                 final Integer maxDocsPerShard,
                 final IndexShardKey indexShardKey,
                 final Duration busyShardWait,
                 final Duration permitWait,
                 final Duration shardListRefresh,
                 final LongSupplier clock) {
        this.nodeInfo = nodeInfo;
        this.indexShardWriterCache = indexShardWriterCache;
        this.indexShardDao = indexShardDao;
        this.indexShardCreator = indexShardCreator;
        this.shardsPerPartition = shardsPerPartition;
        this.maxDocsPerShard = maxDocsPerShard;
        this.indexShardKey = indexShardKey;
        this.busyShardWait = busyShardWait;
        this.permitWait = permitWait;
        this.shardListRefresh = shardListRefresh;
        this.clock = clock;
        if (shardsPerPartition == null || shardsPerPartition < 1) {
            // No shard would ever be chosen, so every document would wait and fail.
            throw new IndexException(LogUtil.message("Unable to write to {} as its index has {} shards per "
                                                     + "partition, fewer than one", indexShardKey,
                    shardsPerPartition));
        }
        if (maxDocsPerShard == null || maxDocsPerShard < 1) {
            // Every shard would be full at once, and full shards don't count towards the cap.
            throw new IndexException(LogUtil.message("Unable to write to {} as its index allows {} documents per "
                                                     + "shard, fewer than one", indexShardKey, maxDocsPerShard));
        }

        // With no earlier choice to keep, a failed query fails the document as a node error.
        choiceTriedMs = clock.getAsLong();
        final List<IndexShard> found = findShards();
        synchronized (this) {
            choice = choose(found, null);
        }
    }

    /// Adds a document to one of the shards, with no tracking of the run.
    ///
    /// @param document The document.
    public void addDocument(final IndexDocument document) {
        addDocument(document, IndexRunTracker.NONE);
    }

    /// Adds a document to one of the chosen shards, making a shard if too few are left and the cap allows.
    ///
    /// @param document The document.
    /// @param tracker  Told of the shard and writer the document goes to, before and after it is added.
    /// @throws DocumentRefusedException     If the document can't be indexed because of what is in it.
    /// @throws DocumentBrokeWriterException If adding the document broke the writer it was added to.
    /// @throws RunStoppedException          If the run adding it must add nothing more.
    /// @throws IndexException               If no shard took it, e.g. as the partition is at its cap, which
    ///                                      fails the task as a node error.
    public void addDocument(final IndexDocument document, final IndexRunTracker tracker) {
        Choice seen = getChoice();
        if (isTopUpDue(seen)) {
            // Too few usable shards are left to write to, so one is made, within the cap.
            topUp(seen);
            seen = choice;
        }
        // Tried once first, as nearly every document goes to the first shard tried.
        if (tryChosen(document, tracker, seen).outcome() != Attempt.ADDED) {
            LOGGER.debug("Trying again");
            addDocumentWithRetries(document, tracker);
        }
    }

    /// Has the shards chosen again soon, e.g. as one of the partition's shards has been deleted on this node, so
    /// that a partition at its cap can make a shard at once rather than wait for the next refresh.
    public void chooseAgain() {
        choiceWanted = true;
    }

    // Tries the chosen shards again, acting on each outcome, until one takes the document or the wait is over.
    // No lock is held while adding or waiting, so that a document waiting, or one whose add is slow, holds up
    // no other document of the partition.
    private void addDocumentWithRetries(final IndexDocument document, final IndexRunTracker tracker) {
        // A shard made for this document's field type clash, which it tries first until it is in it.
        ClashOutcome madeForClash = null;
        // The unchosen shards that refused it for a clash, which it doesn't try again.
        final Set<Long> clashedIds = new HashSet<>();
        final long startMs = clock.getAsLong();
        try {
            while (true) {
                if (madeForClash != null) {
                    final IndexShard made = madeForClash.madeShard();
                    final Tries tries = new Tries();
                    if (tryShard(document, tracker, made, tries)) {
                        takeInClashShard(made, madeForClash.refuserId());
                        madeForClash = null;
                        return;
                    }
                    throwIfMadeShardRefused(made.getId(), tries);
                    if (tries.anyBusy) {
                        // E.g. still opening.
                        waitOrFail(startMs, tries);
                        continue;
                    }
                    // It left, e.g. its volume failed, so the document goes on as any other.
                    releaseClashShard(made);
                    madeForClash = null;
                }
                final Choice seen = getChoice();
                final Tries tries = tryChosen(document, tracker, seen);
                if (tries.outcome() == Attempt.ADDED) {
                    return;
                }
                if (tries.outcome() == Attempt.CLASHED) {
                    final ClashOutcome clash = resolveClash(document, tracker, seen, tries, clashedIds);
                    if (clash.added()) {
                        return;
                    }
                    if (clash.madeShard() != null) {
                        madeForClash = clash;
                        continue;
                    }
                } else if (topUp(seen)) {
                    // A shard was made, or the choice moved on: its shards are tried at once.
                    continue;
                }
                if (seen != choice) {
                    // E.g. a shard left: the shards chosen in its place are tried before waiting.
                    continue;
                }
                waitOrFail(startMs, tries);
            }
        } finally {
            if (madeForClash != null) {
                // The document failed, or its task was stopped, before it went in: the shard becomes an
                // ordinary candidate.
                releaseClashShard(madeForClash.madeShard());
            }
        }
    }

    // While no shard took the document and none could be made, tries again every 100ms, for twice the busy
    // wait in all, or for flushTimeout while a busy shard waits for a permit, without limit if that is zero or
    // negative. Past that the document fails as a node error, so that its task is run again later. It fails at
    // once if waiting can't help: no shard is left to write to, none is busy, and the partition is at its cap
    // by a choice made since the last shard left.
    private void waitOrFail(final long startMs, final Tries tries) {
        final boolean unlimited = tries.anyAwaitingPermit && (permitWait.isZero() || permitWait.isNegative());
        final long waitMs = tries.anyAwaitingPermit
                ? Math.max(permitWait.toMillis(), busyShardWait.toMillis() * 2)
                : busyShardWait.toMillis() * 2;
        final long waitedMs = clock.getAsLong() - startMs;
        if (isHopeless(tries) || (!unlimited && waitedMs >= waitMs)) {
            final String refusal = topUpRefusal;
            throw new IndexException(LogUtil.message("Unable to add a document to any shard of {} within {}. {}{}{}{}",
                    indexShardKey,
                    Duration.ofMillis(Math.min(waitedMs, waitMs)),
                    NullSafe.getOrElse(tries.lastBusy, busy -> "Last busy: " + busy.getMessage() + ". ", ""),
                    topUpFailedNumber == choice.number() && refusal != null
                            ? refusal + " "
                            : "",
                    makingLock.isLocked()
                            ? "A new shard is still being made, e.g. as the database is slow. "
                            : "",
                    describeRecentFailures()));
        }
        try {
            Thread.sleep(BUSY_RETRY_INTERVAL.toMillis());
        } catch (final InterruptedException e) {
            // The task has been stopped.
            Thread.currentThread().interrupt();
            throw new TaskTerminatedException();
        }
    }

    // Nothing could take the document however long it waited: no shard is chosen, none is busy or being made,
    // no shard made for a field type clash is still to take in its document and join the chosen shards, no
    // choice is being made or due, e.g. as a shard left, or as one kept out after leaving at fault may be
    // tried again, and the partition is at its cap.
    private boolean isHopeless(final Tries tries) {
        final Choice seen = choice;
        final boolean clashShardWaiting;
        synchronized (this) {
            clashShardWaiting = !heldBack.isEmpty();
        }
        return !tries.anyBusy
               && !clashShardWaiting
               && !choiceWanted
               && !choosing.get()
               && !isHoldOverSinceChoice(clock.getAsLong())
               && !makingLock.isLocked()
               && seen.chosen().isEmpty()
               && seen.counted() >= shardsPerPartition * CAP_MULTIPLE
               // Last, so that a choice made since it was read is seen.
               && seen == choice;
    }

    // Whether a shard kept out of the chosen shards after leaving at fault has been out for LEFT_AT_FAULT_HOLD
    // since the shards were last chosen, so that they are chosen again to try it, rather than wait for the
    // refresh.
    private boolean isHoldOverSinceChoice(final long nowMs) {
        final long holdMs = LEFT_AT_FAULT_HOLD.toMillis();
        final long choiceMs = choiceTriedMs;
        return leftAtFaultMs.values()
                .stream()
                .anyMatch(leftMs -> leftMs + holdMs <= nowMs && leftMs + holdMs > choiceMs);
    }

    // A field type clash with a shard made for this document, e.g. as other documents of the old type have
    // gone into it meanwhile, is not tried in yet another shard.
    private static void throwIfMadeShardRefused(final long madeForClash, final Tries tries) {
        final RuntimeException refusal = tries.clashes.get(madeForClash);
        if (refusal != null) {
            // Even the new shard refused it, so no more shards are made for it.
            throw new DocumentRefusedException("Unable to index a document: " + refusal.getMessage(), refusal);
        }
    }

    // Tries each chosen shard in turn, starting from the next in rotation, and acts on each outcome as D3's
    // table says. A failure of the document or of this node rather than of a shard is thrown, so that no
    // shard is made for it.
    private Tries tryChosen(final IndexDocument document, final IndexRunTracker tracker, final Choice seen) {
        final Tries tries = new Tries();
        final List<IndexShard> chosen = seen.chosen();
        if (chosen.isEmpty()) {
            return tries;
        }
        final int rem = Math.abs(sequence.getAndIncrement() % chosen.size());
        for (int n = 0; n < chosen.size(); n++) {
            final IndexShard indexShard = chosen.get((rem + n) % chosen.size());
            if (tryShard(document, tracker, indexShard, tries)) {
                tries.added = true;
                return tries;
            }
        }
        return tries;
    }

    // Adds the document to one shard, and acts on how it went, as ShardAdds decided. True if it was added.
    private boolean tryShard(final IndexDocument document,
                             final IndexRunTracker tracker,
                             final IndexShard indexShard,
                             final Tries tries) {
        final ShardAddResult result = indexShardWriterCache.addDocument(indexShard.getId(), document, tracker);
        switch (result.outcome()) {
            case ADDED -> {
                return true;
            }
            case BUSY -> {
                if (getSlotFacts(indexShard.getId()).replaceable()) {
                    // Its work has hung, or its record keeps failing, so another takes its place. It still
                    // counts towards the cap, unless its volume is suspect.
                    leave(indexShard, result.failure(), !isOnSuspectVolume(indexShard), false);
                } else {
                    // Nothing is wrong with the shard, so it is kept and waited for.
                    tries.anyBusy = true;
                    tries.lastBusy = result.failure();
                    tries.anyAwaitingPermit |= result.awaitingPermit();
                }
            }
            // The shard can take nothing more, e.g. it is full, deleted or another node's. Only a shard at
            // fault, e.g. broken, still counts towards the cap.
            case LEAVES -> leave(indexShard, result.failure(), result.shardAtFault(), result.shardAtFault());
            // The type of a field has changed since the shard was made, which another shard may take.
            case FIELD_TYPE_CLASH -> tries.clashes.put(indexShard.getId(), result.failure());
            // The document can't be indexed, or broke the writer, or this node has failed: no other shard would
            // do better, so no shard is made for it, and the document fails.
            case REFUSED, BROKE_WRITER, NODE_ERROR -> throw result.failure();
        }
        return false;
    }

    // When every chosen shard refused the document for a field type clash, the other usable shards are tried,
    // skipping busy ones. One that takes it swaps places with the chosen shard that refused it, so that later
    // documents of the new type go to it first. If none takes it and none is busy, a shard is made for the
    // clash, outside the cap, within the allowance. Past that, a document of a static index fails as a node
    // error, while a dynamic index's is refused, as its documents could otherwise make shards without end.
    private ClashOutcome resolveClash(final IndexDocument document,
                                      final IndexRunTracker tracker,
                                      final Choice seen,
                                      final Tries tries,
                                      final Set<Long> clashedIds) {
        final long refuserId = tries.clashes.keySet().iterator().next();
        for (final IndexShard candidate : seen.candidates()) {
            final long candidateId = candidate.getId();
            if (!seen.isChosen(candidateId) && !clashedIds.contains(candidateId)) {
                if (tryShard(document, tracker, candidate, tries)) {
                    swap(refuserId, candidate);
                    return ClashOutcome.ADDED;
                }
                if (tries.clashes.containsKey(candidateId)) {
                    // Not tried again while this document waits, e.g. for a busy shard.
                    clashedIds.add(candidateId);
                }
            }
        }
        if (tries.anyBusy) {
            // The busy one may take it, so it is waited for.
            return ClashOutcome.NONE;
        }
        return makeClashShard(seen, refuserId, document, tries);
    }

    private ClashOutcome makeClashShard(final Choice seen,
                                        final long refuserId,
                                        final IndexDocument document,
                                        final Tries tries) {
        if (!tryLockMaking(seen)) {
            // Another shard is being made, which this document tries once it is there.
            return ClashOutcome.NONE;
        }
        try {
            synchronized (this) {
                if (seen != choice) {
                    // The shards chosen since are tried first.
                    return ClashOutcome.NONE;
                }
                final int allowance = shardsPerPartition * CLASH_ALLOWANCE_MULTIPLE;
                if (choice.counted() >= allowance) {
                    final String message = LogUtil.message("Unable to add a document to {} as the type of one of "
                                                           + "its fields has changed, and the partition has {} "
                                                           + "shards, the most that field type clashes may make: {}",
                            indexShardKey, choice.counted(), tries.clashes.get(refuserId).getMessage());
                    if (document.hasDynamicFields()) {
                        // Its fields' types come from the documents, so changes would make shards without end.
                        throw new DocumentRefusedException(message, tries.clashes.get(refuserId));
                    }
                    // Fails the task, which is tried again until an operator changes the index or deletes shards.
                    clashAllowanceReachedMs = clock.getAsLong();
                    warnHourly(clashWarnedMs, message + ". Its tasks fail and are tried again until the index is "
                                              + "changed or shards are deleted");
                    throw new IndexException(message, tries.clashes.get(refuserId));
                }
            }
            final IndexShard indexShard = createShard(seen);
            synchronized (this) {
                clashAllowanceReachedMs = null;
                // Held back until the document is in it, when it takes the place of the shard that refused.
                addMadeShard(indexShard, true);
            }
            return new ClashOutcome(false, indexShard, refuserId);
        } finally {
            makingLock.unlock();
        }
    }

    // A shard that took a document the chosen shard refused takes its place in the chosen set.
    private synchronized void swap(final long refuserId, final IndexShard taker) {
        // A shard made for another document's clash that took this one has a document of the new type.
        heldBack.remove(taker.getId());
        if (!choice.isChosen(refuserId)
            || choice.isChosen(taker.getId())
            || !containsId(choice.candidates(), taker.getId())) {
            // E.g. a choice made meanwhile found the shard unusable.
            return;
        }
        final List<IndexShard> chosen = new ArrayList<>(choice.chosen());
        chosen.replaceAll(shard -> shard.getId() == refuserId
                ? taker
                : shard);
        LOGGER.debug(() -> LogUtil.message("Index shard {} of {} takes the place of {} for a field type clash",
                taker.getId(), indexShardKey, refuserId));
        choice = choice.next(choice.candidates(), chosen, choice.counted());
    }

    // A shard made for a field type clash, now holding the document it was made for, takes the place of the
    // chosen shard that refused it, or joins the chosen set if it has room, e.g. as the refuser has left.
    private synchronized void takeInClashShard(final IndexShard made, final long refuserId) {
        final long madeId = made.getId();
        heldBack.remove(madeId);
        if (choice.isChosen(madeId) || !containsId(choice.candidates(), madeId)) {
            // E.g. another document of its type swapped it in, or a choice made meanwhile found it unusable.
            return;
        }
        final List<IndexShard> chosen = new ArrayList<>(choice.chosen());
        if (choice.isChosen(refuserId)) {
            chosen.replaceAll(shard -> shard.getId() == refuserId
                    ? made
                    : shard);
        } else if (chosen.size() < shardsPerPartition) {
            chosen.add(made);
        } else {
            // A candidate, which later clashing documents find, and swap in.
            return;
        }
        LOGGER.debug(() -> LogUtil.message("Index shard {} of {} takes the place of {} for a field type clash",
                madeId, indexShardKey, refuserId));
        choice = choice.next(choice.candidates(), chosen, choice.counted());
    }

    // A shard made for a field type clash whose document never went in, e.g. as its task was stopped, becomes
    // an ordinary candidate.
    private synchronized void releaseClashShard(final IndexShard made) {
        heldBack.remove(made.getId());
    }

    // Takes a shard out of the chosen set at once, puts the next usable shard in its place, and chooses again
    // soon, from the facts. Until then the count for the cap leaves out a shard that no longer counts, e.g. as
    // it is full or deleted, so that its replacement can be made at once, and the volume of a shard at fault,
    // e.g. corrupt, is avoided by the next shard made, as the database may not yet say it is corrupt. A shard
    // at fault is also kept out of the chosen shards for LEFT_AT_FAULT_HOLD, as its row may still say it is
    // fine, e.g. one whose volume failed as it opened.
    private synchronized void leave(final IndexShard indexShard,
                                    final RuntimeException failure,
                                    final boolean stillCounted,
                                    final boolean atFault) {
        LOGGER.debug(() -> LogUtil.message("Index shard {} of {} leaves the chosen shards: {}",
                indexShard.getId(), indexShardKey, failure.getMessage()));
        recordFailure(indexShard, failure);
        choiceWanted = true;
        final long id = indexShard.getId();
        final long nowMs = clock.getAsLong();
        if (atFault) {
            leftAtFaultMs.put(id, nowMs);
        }
        if (!containsId(choice.candidates(), id) && !choice.isChosen(id)) {
            return;
        }
        final List<IndexShard> candidates = new ArrayList<>(choice.candidates());
        candidates.removeIf(shard -> shard.getId() == id);
        final List<IndexShard> chosen = new ArrayList<>(choice.chosen());
        chosen.removeIf(shard -> shard.getId() == id);
        for (final IndexShard candidate : candidates) {
            if (chosen.size() < shardsPerPartition
                && !containsId(chosen, candidate.getId())
                && !heldBack.contains(candidate.getId())
                && !hasLatelyLeftAtFault(candidate.getId(), nowMs)) {
                chosen.add(candidate);
            }
        }
        final Set<Integer> corruptVolumeIds = new HashSet<>(choice.corruptVolumeIds());
        final Integer volumeId = NullSafe.get(indexShard.getVolume(), IndexVolume::getId);
        if (atFault && volumeId != null) {
            corruptVolumeIds.add(volumeId);
            faultVolumesMs.put(volumeId, nowMs);
        }
        // A shard the choice didn't count, e.g. on a volume already suspect, is not taken off the count.
        choice = choice.next(candidates, chosen, stillCounted || choice.uncountedIds().contains(id)
                ? choice.counted()
                : Math.max(0, choice.counted() - 1), corruptVolumeIds);
    }

    // Whether fewer than shardsPerPartition usable shards are left to write to, and a top up has not already
    // failed for this choice, unless none is left, when each document tries again, e.g. for a volume to have
    // room.
    private boolean isTopUpDue(final Choice seen) {
        return seen.chosen().size() < shardsPerPartition
               && (topUpFailedNumber != seen.number() || seen.chosen().isEmpty());
    }

    // Makes a shard when fewer than shardsPerPartition usable shards are left to choose, within the cap. True if
    // a shard was made, or the choice has moved on since the caller saw it. One shard is made at a time, by the
    // thread that holds the making lock, and the database calls of making it are made without holding this
    // object, so that a call that hangs holds up no other document: they go on with the shards that are left,
    // or wait for the one being made.
    private boolean topUp(final Choice seen) {
        if (seen != choice) {
            return true;
        }
        if (!isTopUpDue(seen)) {
            return false;
        }
        if (!tryLockMaking(seen)) {
            return false;
        }
        try {
            synchronized (this) {
                if (seen != choice) {
                    return true;
                }
                if (!isTopUpDue(choice)) {
                    return false;
                }
                final int cap = shardsPerPartition * CAP_MULTIPLE;
                if (choice.counted() >= cap) {
                    topUpRefusal = LogUtil.message("No new shard is made for {} as it has {} shards, the most "
                                                   + "allowed.", indexShardKey, choice.counted());
                    topUpFailedNumber = choice.number();
                    warnHourly(capWarnedMs, LogUtil.message("{} has {} usable shards to write to of the {} it "
                                                            + "writes to at once, and no new shard is made, as it "
                                                            + "has {} shards, the most allowed. {} {}",
                            indexShardKey, choice.chosen().size(), shardsPerPartition, choice.counted(),
                            choice.chosen().isEmpty()
                                    ? "Its tasks fail and are tried again until shards are deleted."
                                    : "It goes on with fewer until shards are deleted.",
                            describeRecentFailures()));
                    return false;
                }
            }
            final IndexShard indexShard;
            try {
                indexShard = createShard(seen);
            } catch (final RuntimeException e) {
                topUpFailedNumber = seen.number();
                final Choice now = choice;
                if (now.chosen().isEmpty()) {
                    // E.g. no volume has room, which every shard would meet: a node error.
                    throw e;
                }
                // The chosen shards that are left go on taking documents.
                topUpRefusal = "Unable to make a new shard: " + e.getMessage();
                // At most once an hour, as e.g. a hung volume does this to every partition of its group.
                warnHourly(shortfallWarnedMs, LogUtil.message("Going on with {} of the {} shards of {} written to "
                                                              + "at once, as a new shard could not be made: {}",
                        now.chosen().size(), shardsPerPartition, indexShardKey, LogUtil.exceptionMessage(e)));
                return false;
            }
            synchronized (this) {
                topUpRefusal = null;
                addMadeShard(indexShard, false);
            }
            return true;
        } finally {
            makingLock.unlock();
        }
    }

    // Called holding this object. Adds a shard just made to the candidates and counts it, unless a choice made
    // since its row was written has it, and counted it, already. A choice made while it was made may have
    // counted more shards than the cap check saw, so the cap may be passed by this one shard, which is accepted
    // as each make is checked against it. A shard made for a field type clash is held back from the chosen set
    // until its document is in it; any other joins the set if it has room, e.g. not refilled while it was made.
    // Kept for the next choice too, whose query may not see it.
    private void addMadeShard(final IndexShard indexShard, final boolean forClash) {
        final long id = indexShard.getId();
        madeSinceChoice.put(id, indexShard);
        // E.g. a choice made while it was made loaded its row, and counted it, and it may have left since.
        final boolean known = choice.loadedIds().contains(id) || containsId(choice.candidates(), id);
        final List<IndexShard> chosen = new ArrayList<>(choice.chosen());
        if (forClash) {
            heldBack.add(id);
            // E.g. a choice made after its row was written, and before now, chose it.
            chosen.removeIf(shard -> shard.getId() == id);
        } else if (!containsId(chosen, id) && chosen.size() < shardsPerPartition) {
            chosen.add(indexShard);
        }
        choice = choice.next(
                known
                        ? choice.candidates()
                        : append(choice.candidates(), indexShard),
                chosen,
                known
                        ? choice.counted()
                        : choice.counted() + 1);
    }

    // Takes the lock for making a shard if no other thread holds it. With shards left to write to it doesn't
    // wait, so that a database call that hangs holds up no document; with none left it waits briefly, as the
    // document has nowhere else to go. One that can't take it goes on, and tries the shard made once it is there.
    private boolean tryLockMaking(final Choice seen) {
        if (!seen.chosen().isEmpty()) {
            return makingLock.tryLock();
        }
        try {
            return makingLock.tryLock(MAKING_LOCK_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (final InterruptedException e) {
            // The task has been stopped.
            Thread.currentThread().interrupt();
            throw new TaskTerminatedException();
        }
    }

    // The last choice, chosen again first by one thread every shardListRefresh, or soon after a chosen shard
    // left. Other threads carry on with the last choice meanwhile. A query that fails keeps the last choice.
    private Choice getChoice() {
        final long nowMs = clock.getAsLong();
        if (nowMs - replaceableCheckedMs >= LEAST_CHOICE_INTERVAL.toMillis()) {
            replaceableCheckedMs = nowMs;
            leaveIfReplaceable();
        }
        final long sinceMs = nowMs - choiceTriedMs;
        if ((sinceMs >= shardListRefresh.toMillis()
             || (choiceWanted && sinceMs >= LEAST_CHOICE_INTERVAL.toMillis())
             || isHoldOverSinceChoice(nowMs))
            && choosing.compareAndSet(false, true)) {
            final boolean wanted = choiceWanted;
            try {
                choiceTriedMs = nowMs;
                choiceWanted = false;
                final List<IndexShard> found = findShards();
                synchronized (this) {
                    choice = choose(found, choice);
                }
            } catch (final RuntimeException e) {
                // Tried again at the next refresh, not for every document, e.g. while the database is down, or
                // in a second if a shard had left.
                if (wanted) {
                    choiceWanted = true;
                }
                LOGGER.error(() -> LogUtil.message("Unable to choose the shards of {} again, so the last choice "
                                                   + "is kept: {}", indexShardKey, LogUtil.exceptionMessage(e)), e);
            } finally {
                choosing.set(false);
            }
        }
        return choice;
    }

    // A chosen shard whose slot's work has hung, or whose record keeps failing, leaves at once, whether or not a
    // document has found it busy, e.g. as a hung flush doesn't stop uses of its writer.
    private void leaveIfReplaceable() {
        for (final IndexShard indexShard : choice.chosen()) {
            if (getSlotFacts(indexShard.getId()).replaceable()) {
                // Still counted, unless its volume is suspect, as a hung call makes it.
                leave(indexShard, new ShardBusyException("Index shard " + indexShard.getId() + " has hung, or its "
                                                         + "record keeps failing"), !isOnSuspectVolume(indexShard),
                        false);
            }
        }
    }

    private Set<Integer> getSuspectVolumeIds() {
        return Objects.requireNonNullElse(indexShardWriterCache.getSuspectVolumeIds(), Set.of());
    }

    private boolean isOnSuspectVolume(final IndexShard indexShard) {
        final Integer volumeId = NullSafe.get(indexShard.getVolume(), IndexVolume::getId);
        return volumeId != null && getSuspectVolumeIds().contains(volumeId);
    }

    // Logs at most once an hour for the partition, as each of its tasks would.
    private void warnHourly(final AtomicLong warnedMs, final String message) {
        final long nowMs = clock.getAsLong();
        final long lastMs = warnedMs.get();
        if ((lastMs == Long.MIN_VALUE || nowMs - lastMs >= LIMIT_WARNING_INTERVAL.toMillis())
            && warnedMs.compareAndSet(lastMs, nowMs)) {
            LOGGER.warn(message);
        }
    }

    private SlotFacts getSlotFacts(final long indexShardId) {
        return Objects.requireNonNullElse(indexShardWriterCache.getSlotFacts(indexShardId), SlotFacts.NONE);
    }

    private List<IndexShard> findShards() {
        return NullSafe.list(indexShardDao.findShardsToChoose(
                indexShardKey.getIndexUuid(),
                indexShardKey.getPartition().getLabel(),
                nodeInfo.getThisNodeName()));
    }

    // Called holding this object. Works out the usable shards, ranked, and how many count towards the cap,
    // from the rows found and the slots. Shards made since the query began are kept, as it may not have seen
    // them. Usable shards are ranked: those already chosen first, then those open on this node, then local
    // shards with most room, and shared shards by a hash of node and shard, so nodes try different ones first.
    private Choice choose(final List<IndexShard> found, final Choice previous) {
        final long nowMs = clock.getAsLong();
        final Map<Long, IndexShard> shards = new LinkedHashMap<>();
        found.forEach(indexShard -> shards.put(indexShard.getId(), indexShard));
        madeSinceChoice.values().forEach(indexShard -> shards.putIfAbsent(indexShard.getId(), indexShard));
        madeSinceChoice.clear();

        final Map<Long, Integer> previousRank = new HashMap<>();
        if (previous != null) {
            final List<IndexShard> previouslyChosen = previous.chosen();
            for (int i = 0; i < previouslyChosen.size(); i++) {
                previousRank.put(previouslyChosen.get(i).getId(), i);
            }
        }

        final Map<Long, SlotFacts> facts = new HashMap<>();
        final Map<Long, Integer> documentCounts = new HashMap<>();
        final List<IndexShard> usable = new ArrayList<>();
        final Set<Integer> suspectVolumeIds = getSuspectVolumeIds();
        final Set<Integer> corruptVolumeIds = new HashSet<>();
        final List<Long> corruptShardIds = new ArrayList<>();
        for (final IndexShard indexShard : shards.values()) {
            if (indexShard.getStatus() == IndexShardStatus.CORRUPT) {
                corruptShardIds.add(indexShard.getId());
                final Integer volumeId = NullSafe.get(indexShard.getVolume(), IndexVolume::getId);
                if (isRecentlyCorrupt(indexShard, nowMs) && volumeId != null) {
                    corruptVolumeIds.add(volumeId);
                }
            }
        }
        // And those of shards that left at fault, which the rows may not yet show as CORRUPT.
        faultVolumesMs.values().removeIf(faultMs -> nowMs - faultMs >= CORRUPT_COUNTED_FOR.toMillis());
        corruptVolumeIds.addAll(faultVolumesMs.keySet());
        int counted = 0;
        final Set<Long> uncountedIds = new HashSet<>();
        for (final IndexShard indexShard : shards.values()) {
            final SlotFacts slotFacts = getSlotFacts(indexShard.getId());
            facts.put(indexShard.getId(), slotFacts);
            final int documentCount = Math.max(indexShard.getDocumentCount(),
                    Objects.requireNonNullElse(slotFacts.documentCount(), 0));
            documentCounts.put(indexShard.getId(), documentCount);
            if (isCounted(indexShard, documentCount, nowMs, suspectVolumeIds)) {
                counted++;
            } else {
                uncountedIds.add(indexShard.getId());
            }
            if (isUsable(indexShard, documentCount, slotFacts)) {
                usable.add(indexShard);
            } else {
                LOGGER.debug(() -> LogUtil.message("Index shard {} of {} is not usable, with status: {}, "
                                                   + "documents: {}, slot: {}",
                        indexShard.getId(), indexShardKey, indexShard.getStatus(), documentCount, slotFacts));
            }
        }

        final String thisNodeName = nodeInfo.getThisNodeName();
        usable.sort(Comparator
                .comparingInt((IndexShard indexShard) ->
                        previousRank.getOrDefault(indexShard.getId(), Integer.MAX_VALUE))
                .thenComparing(indexShard -> facts.get(indexShard.getId()).state() != State.OPEN)
                .thenComparing(IndexShardUtil::isOnSharedVolume)
                .thenComparingLong(indexShard -> IndexShardUtil.isOnSharedVolume(indexShard)
                        ? shuffleKey(thisNodeName, indexShard.getId())
                        : documentCounts.get(indexShard.getId())));
        // A shard held back for a clash whose document is not yet in it is left for that document to take in,
        // and one that lately left at fault is tried again only once it has been out for a while.
        leftAtFaultMs.values().removeIf(leftMs -> nowMs - leftMs >= LEFT_AT_FAULT_HOLD.toMillis());
        final List<IndexShard> chosen = usable.stream()
                .filter(indexShard -> !heldBack.contains(indexShard.getId()))
                .filter(indexShard -> !hasLatelyLeftAtFault(indexShard.getId(), nowMs))
                .limit(shardsPerPartition)
                .toList();
        final long number = previous == null
                ? 0
                : previous.number() + 1;
        final Choice made = new Choice(number, List.copyOf(usable), chosen, counted, Set.copyOf(corruptVolumeIds),
                List.copyOf(corruptShardIds), Set.copyOf(shards.keySet()), Set.copyOf(uncountedIds));
        LOGGER.debug(() -> LogUtil.message("Chose shards {} of {}, from {} usable, with {} counted",
                idsOf(chosen), indexShardKey, usable.size(), made.counted()));
        return made;
    }

    private boolean hasLatelyLeftAtFault(final long id, final long nowMs) {
        final Long leftMs = leftAtFaultMs.get(id);
        return leftMs != null && nowMs - leftMs < LEFT_AT_FAULT_HOLD.toMillis();
    }

    // Whether a shard can take documents: of the current Lucene version, on a volume in use with room, not
    // full, not corrupt or deleted, and its slot not replaceable. One with an operation running is usable, so
    // that a document waits for it rather than make another. The query found only shards this node could write.
    private boolean isUsable(final IndexShard indexShard, final int documentCount, final SlotFacts slotFacts) {
        final IndexShardStatus status = indexShard.getStatus();
        return status != IndexShardStatus.CORRUPT
               && status != IndexShardStatus.DELETED
               && IndexShardUtil.isCurrentVersion(indexShard)
               && isVolumeUsable(indexShard.getVolume())
               && documentCount < maxDocsPerShard
               && !slotFacts.replaceable();
    }

    // Whether a shard counts towards the cap: of the current Lucene version, on a volume in use with room that
    // is not suspect, not full, and not corrupt or marked so less than a day ago. Shards of another version, on
    // a volume that is full, not in use or suspect, or held by another node, don't count, so that e.g. volumes
    // filling or a hanging volume never stop a partition.
    private boolean isCounted(final IndexShard indexShard,
                              final int documentCount,
                              final long nowMs,
                              final Set<Integer> suspectVolumeIds) {
        return IndexShardUtil.isCurrentVersion(indexShard)
               && isVolumeUsable(indexShard.getVolume())
               && !suspectVolumeIds.contains(indexShard.getVolume().getId())
               && documentCount < maxDocsPerShard
               && (indexShard.getStatus() != IndexShardStatus.CORRUPT || isRecentlyCorrupt(indexShard, nowMs));
    }

    // A shard marked by hand has no time, so counts as marked long ago.
    private static boolean isRecentlyCorrupt(final IndexShard indexShard, final long nowMs) {
        final Long corruptTimeMs = indexShard.getCorruptTimeMs();
        return corruptTimeMs != null && nowMs - corruptTimeMs < CORRUPT_COUNTED_FOR.toMillis();
    }

    private static boolean isVolumeUsable(final IndexVolume volume) {
        return volume != null
               && VolumeUseState.ACTIVE.equals(volume.getState())
               && !volume.getCapacityInfo().isFull();
    }

    private IndexShard createShard(final Choice seen) {
        final String thisNodeName = nodeInfo.getThisNodeName();
        LOGGER.debug("Creating shard for key {} on {}", indexShardKey, thisNodeName);
        // Not on a suspect volume, nor one on which a shard of the partition was lately found corrupt while
        // another can take it.
        return indexShardCreator.createIndexShard(indexShardKey, thisNodeName, getSuspectVolumeIds(),
                seen.corruptVolumeIds());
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

    /// Says why the partition can't have a shard made that it needs, for the health check: it is at its cap with
    /// too few usable shards, or a document of a static index was lately past the allowance for field type
    /// clashes. Names the partition's CORRUPT shards, which an operator deletes once the cause is fixed. Reads
    /// the database only for a partition whose last choice reached a limit, so that the check stays cheap
    /// however many partitions are cached.
    ///
    /// @return Why, and whether its tasks fail, or empty if a shard can be made.
    Optional<LimitReached> describeLimitReached() {
        final Long clashMs = clashAllowanceReachedMs;
        final boolean clashed = clashMs != null && clock.getAsLong() - clashMs < LIMIT_WARNING_INTERVAL.toMillis();
        if (!clashed && !isAtCapWithTooFew(choice)) {
            return Optional.empty();
        }
        // Chosen again if due, as a partition that has stopped getting documents would otherwise keep the
        // facts of its last document, e.g. after an operator deletes its shards.
        final Choice seen = getChoice();
        final List<String> reasons = new ArrayList<>();
        final boolean atCap = isAtCapWithTooFew(seen);
        if (atCap) {
            reasons.add(LogUtil.message("has {} usable shards of the {} it writes to at once, and {} shards, the "
                                        + "most allowed, so {}", seen.chosen().size(), shardsPerPartition,
                    seen.counted(), seen.chosen().isEmpty()
                            ? "its tasks fail"
                            : "it goes on with fewer"));
        }
        if (clashed) {
            reasons.add(LogUtil.message("has had more field type clashes than its {} shards allow, so the tasks "
                                        + "of documents of a new type fail",
                    shardsPerPartition * CLASH_ALLOWANCE_MULTIPLE));
        }
        if (reasons.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new LimitReached(String.join(" and ", reasons)
                                            + (seen.corruptShardIds().isEmpty()
                ? ""
                : ". Its CORRUPT shards, to delete once the cause is fixed: " + seen.corruptShardIds()),
                clashed || (atCap && seen.chosen().isEmpty())));
    }

    private boolean isAtCapWithTooFew(final Choice seen) {
        return seen.chosen().size() < shardsPerPartition && seen.counted() >= shardsPerPartition * CAP_MULTIPLE;
    }

    /// @return The ids of the shards chosen to write to, in the order they were ranked.
    List<Long> getChosenShardIds() {
        return idsOf(choice.chosen());
    }

    private static List<Long> idsOf(final List<IndexShard> indexShards) {
        return indexShards.stream().map(IndexShard::getId).toList();
    }

    private static boolean containsId(final List<IndexShard> indexShards, final long id) {
        return indexShards.stream().anyMatch(indexShard -> indexShard.getId() == id);
    }

    private static List<IndexShard> append(final List<IndexShard> indexShards, final IndexShard indexShard) {
        final List<IndexShard> list = new ArrayList<>(indexShards);
        list.add(indexShard);
        return List.copyOf(list);
    }


    // --------------------------------------------------------------------------------


    // How trying the chosen shards went.
    private enum Attempt {
        ADDED,
        // Every shard that took part refused the document for a field type clash.
        CLASHED,
        // A shard is busy, and worth waiting for.
        BUSY,
        // No chosen shard is left, or none took part.
        NONE
    }


    // --------------------------------------------------------------------------------


    // What came of trying the chosen shards with a document, gathered as each is tried.
    private static final class Tries {

        private boolean added;
        private boolean anyBusy;
        private boolean anyAwaitingPermit;
        private RuntimeException lastBusy;
        // The shards that refused the document for a field type clash, in the order they were tried.
        private final Map<Long, RuntimeException> clashes = new LinkedHashMap<>();

        private Attempt outcome() {
            if (added) {
                return Attempt.ADDED;
            }
            if (anyBusy) {
                // A busy shard may be the one that would take it, so it is waited for.
                return Attempt.BUSY;
            }
            return clashes.isEmpty()
                    ? Attempt.NONE
                    : Attempt.CLASHED;
        }
    }


    // --------------------------------------------------------------------------------


    // What came of a field type clash: the document was added, or a shard was made for it, or neither, e.g. as
    // a shard that might take it is busy.
    private record ClashOutcome(boolean added, IndexShard madeShard, Long refuserId) {

        private static final ClashOutcome ADDED = new ClashOutcome(true, null, null);
        private static final ClashOutcome NONE = new ClashOutcome(false, null, null);
    }


    // --------------------------------------------------------------------------------


    // One choice of the partition's shards: the usable shards, ranked, the first of which are written to, how
    // many shards count towards the cap, the volumes on which a shard of the partition was lately found
    // corrupt, which new shards avoid, the CORRUPT shards, for the health check, and the ids of every shard
    // its query loaded, usable or not, and of those it didn't count. Each change makes a new choice with the
    // next number.
    private record Choice(long number,
                          List<IndexShard> candidates,
                          List<IndexShard> chosen,
                          int counted,
                          Set<Integer> corruptVolumeIds,
                          List<Long> corruptShardIds,
                          Set<Long> loadedIds,
                          Set<Long> uncountedIds) {

        private boolean isChosen(final long id) {
            return containsId(chosen, id);
        }

        private Choice next(final List<IndexShard> candidates, final List<IndexShard> chosen, final int counted) {
            return next(candidates, chosen, counted, corruptVolumeIds);
        }

        private Choice next(final List<IndexShard> candidates,
                            final List<IndexShard> chosen,
                            final int counted,
                            final Set<Integer> corruptVolumeIds) {
            return new Choice(number + 1, List.copyOf(candidates), List.copyOf(chosen), counted,
                    Set.copyOf(corruptVolumeIds), corruptShardIds, loadedIds, uncountedIds);
        }
    }


    // --------------------------------------------------------------------------------


    /// Why a partition can't have a shard made that it needs.
    ///
    /// @param reason    Why, naming its CORRUPT shards.
    /// @param tasksFail True if its tasks fail until the cause is fixed, false if it goes on with fewer shards.
    record LimitReached(String reason, boolean tasksFail) {

    }
}
