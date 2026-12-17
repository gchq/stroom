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

import stroom.index.shared.IndexException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/// The one owner of a shard's writer on this node (D1, D2). A slot rests [State#CLOSED], with no writer, or
/// [State#OPEN], with one, and runs at most one [Operation] at a time, with at most one more waiting behind it.
/// A short lock guards only the state, the operations and the uses under way; all slow work runs after it is
/// released, on a thread the slot map starts for it.
///
/// A use never waits. It goes ahead while the slot is OPEN with nothing running but a flush, and otherwise
/// answers busy at once, asking for an open first if the slot is CLOSED with nothing running. A use of a
/// CLOSED slot within [#LAST_OPEN_KEPT] of an open that failed gets that open's failure, so a failing volume is
/// tried once a second, not on every retry.
///
/// Every database write that must follow the slot's work, a close's record, undoing a failed open, and giving
/// up a prune's lease, is a record: the slot's own operation, tried again until the database answers. While
/// the database gives no answer it is tried for ever. After [#ANSWERED_ERRORS_TO_REPLACE] answered errors in a
/// row the slot is replaceable, and the record goes on once a minute.
///
/// Never ask for a close from within a use of the same slot and wait for it, as the close waits for that use.
final class ShardSlot {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ShardSlot.class);

    /// How long the result of an open that failed is given to uses, rather than asking for another open.
    static final Duration LAST_OPEN_KEPT = Duration.ofSeconds(1);
    /// How many answered database errors in a row make a slot whose record keeps failing replaceable.
    static final int ANSWERED_ERRORS_TO_REPLACE = 10;
    // How long a record waits between tries once the slot is replaceable.
    private static final Duration REPLACEABLE_RECORD_WAIT = Duration.ofMinutes(1);
    /// How long a second look that cleared the shard is remembered: a shard found corrupt again within it is
    /// marked, as something keeps damaging it (D3).
    static final Duration CLEARANCE_KEPT = Duration.ofHours(1);

    private final long indexShardId;
    private final Operations operations;
    private final LongSupplier clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    // The calls to the shard's files in flight, made by any writer the slot has made, from which a hang is seen.
    private final FileCalls fileCalls = new FileCalls();

    // All guarded by lock.
    private State state = State.CLOSED;
    // The writer while OPEN, kept while it is closed and its close recorded, so that a hang can be seen.
    private IndexShardWriter writer;
    // Whether the writer holds the shard's lease.
    private boolean leased;
    private int users;
    // The uses that are deleting documents, which a commit waits for before it starts.
    private int purges;
    private Operation running;
    private long runningSinceMs;
    // The request waiting behind the running operation, if any.
    private Request waiting;
    // What a caller waiting for the open under way gets: whether it opened.
    private CompletableFuture<Boolean> openResult;
    // What a caller waiting for the flush under way gets: whether it committed.
    private CompletableFuture<Boolean> flushResult;
    // What a caller waiting for the close under way, from its start until it is recorded, gets: whether it
    // committed.
    private CompletableFuture<Boolean> closeResult;
    // The failure of the last open, and when it ended.
    private Throwable lastOpenFailure;
    private long lastOpenEndMs;
    // Set when the last open found the shard corrupt, which is opened once more before it is marked.
    private boolean corruptOnce;
    // When a second look last found the shard sound after its writer found it corrupt, or null.
    private Long lastClearedMs;
    // How many answered errors in a row the record under way has had.
    private int answeredErrors;
    // Set to make a record waiting between tries try again at once, e.g. at shutdown.
    private boolean retryRecordNow;
    // Set to make records stop trying, once shutdown has given up waiting for them.
    private boolean abandonRecords;
    private long lastUsedMs;
    private long lastFlushedMs;
    // Set once the slot has been taken out of the map, after which it is never used again.
    private boolean retired;

    /// Creates a slot for a shard, with no writer.
    ///
    /// @param indexShardId The id of the shard.
    /// @param operations   Does the slot's work: opens, closes, records and starts threads.
    /// @param clock        Gives the time in epoch milliseconds.
    ShardSlot(final long indexShardId,
              final Operations operations,
              final LongSupplier clock) {
        this.indexShardId = indexShardId;
        this.operations = operations;
        this.clock = clock;
        this.lastUsedMs = clock.getAsLong();
    }

    /// @return The id of the shard.
    long getIndexShardId() {
        return indexShardId;
    }

    /// @return Where the writers the slot makes record their calls to the shard's files while in flight, which
    /// the work the slot runs gives to each writer it makes, e.g. a prune's.
    FileCalls getFileCalls() {
        return fileCalls;
    }

    /// @return The state of the shard on this node. A slot whose writer is closing is OPEN until its close is
    /// recorded.
    State getState() {
        lock.lock();
        try {
            return state;
        } finally {
            lock.unlock();
        }
    }

    /// @return The operation running, or null if there is none.
    Operation getRunning() {
        lock.lock();
        try {
            return running;
        } finally {
            lock.unlock();
        }
    }

    /// @return When the operation running began, in epoch milliseconds, or 0 if none is running.
    long getRunningSinceMs() {
        lock.lock();
        try {
            return running == null
                    ? 0
                    : runningSinceMs;
        } finally {
            lock.unlock();
        }
    }

    /// @return The operation waiting behind the running one, or null if there is none.
    Operation getWaiting() {
        lock.lock();
        try {
            return waiting == null
                    ? null
                    : waiting.operation();
        } finally {
            lock.unlock();
        }
    }

    /// Runs an action with the shard's writer. The use goes ahead only while the slot is OPEN with no operation
    /// running but a flush, and counts as a write for the idle timer. It never waits.
    ///
    /// @param action What to do with the writer.
    /// @param <T>    What the action gives.
    /// @return What the action gave.
    /// @throws ShardBusyException   If the slot is busy, including when this use has asked for its open.
    /// @throws IndexException       If this node's lease on the shard is too old to trust, as renewals fail.
    /// @throws SlotRetiredException If the slot has been retired, so the caller must get a new one.
    /// @throws RuntimeException     The failure of an open that failed less than [#LAST_OPEN_KEPT] ago.
    <T> T use(final Function<IndexShardWriter, T> action) {
        return use(action, true);
    }

    /// Runs an action with the shard's writer as [#use(Function)] does, but not counting as a write for the idle
    /// timer, e.g. the sweep's purge, after which the writer may be closed at once (D3).
    ///
    /// @param action What to do with the writer.
    /// @param <T>    What the action gives.
    /// @return What the action gave.
    /// @throws ShardBusyException   If the slot is busy, including when this use has asked for its open.
    /// @throws IndexException       If this node's lease on the shard is too old to trust, as renewals fail.
    /// @throws SlotRetiredException If the slot has been retired, so the caller must get a new one.
    /// @throws RuntimeException     The failure of an open that failed less than [#LAST_OPEN_KEPT] ago.
    <T> T useWithoutWriting(final Function<IndexShardWriter, T> action) {
        return use(action, false);
    }

    private <T> T use(final Function<IndexShardWriter, T> action, final boolean write) {
        final IndexShardWriter inUse = startUse(write);
        try {
            return action.apply(inUse);
        } finally {
            endUse(write);
        }
    }

    /// Deletes documents from within a use, e.g. a task's purge before it writes. A purge answers busy while a
    /// commit holds the writer, rather than wait for the writer's lock behind it, and a commit waits for the
    /// purges under way before it starts.
    ///
    /// @param purge The deletion.
    /// @throws ShardBusyException If a commit holds the writer, or the slot is not open.
    void purge(final Runnable purge) {
        lock.lock();
        try {
            if (state != State.OPEN || running == Operation.FLUSH || running == Operation.CLOSE) {
                throw new ShardBusyException("Unable to purge index shard " + indexShardId
                                             + " as its writer is committing");
            }
            purges++;
        } finally {
            lock.unlock();
        }
        try {
            purge.run();
        } finally {
            lock.lock();
            try {
                purges--;
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    /// Gives the writer for a search to read from, if the slot is OPEN and not closing. A search is not a use:
    /// it neither keeps the writer open nor holds up its close, and copes with the writer closing under it.
    ///
    /// @return The writer, or empty if it is not open.
    Optional<IndexShardWriter> writerForSearch() {
        lock.lock();
        try {
            return state == State.OPEN && closeResult == null
                    ? Optional.ofNullable(writer)
                    : Optional.empty();
        } finally {
            lock.unlock();
        }
    }

    /// Asks for the writer to be opened, if the slot is CLOSED with nothing running or waiting, for a caller
    /// that wants it briefly, e.g. to commit the shard once. Not a use, so it does not count as a write.
    ///
    /// @return Completes with true once the writer is open, false if it could not be opened, or at once with
    /// true if it is open already and false if the slot is busy.
    CompletableFuture<Boolean> requestOpen() {
        lock.lock();
        try {
            if (retired) {
                return CompletableFuture.completedFuture(false);
            }
            if (state == State.OPEN && running == null && waiting == null) {
                return CompletableFuture.completedFuture(true);
            }
            if (running == Operation.OPEN) {
                return openResult;
            }
            if (state != State.CLOSED || running != null || waiting != null || isLastOpenKept()) {
                return CompletableFuture.completedFuture(false);
            }
            return startOpen();
        } finally {
            lock.unlock();
        }
    }

    /// Asks for a flush, which commits what has been added. Flushes run alongside uses, and never make the
    /// slot busy. One more waits behind a flush that is running.
    ///
    /// @return Completes with true once committed, or with nothing to commit, and false if the commit failed.
    /// While a close is running or waiting, completes with the close: true if it commits.
    CompletableFuture<Boolean> requestFlush() {
        lock.lock();
        try {
            if (closeResult != null) {
                return closeResult;
            }
            if (waiting != null) {
                // A close waiting stands in for a flush; a flush waiting is shared. A close that may yet be
                // dropped is told that a flush joined it, so that it flushes instead if it is.
                if (waiting.operation() == Operation.CLOSE && !waiting.flushJoined()) {
                    waiting = new Request(Operation.CLOSE, waiting.close(), waiting.result(), true);
                }
                return waiting.result();
            }
            if (state != State.OPEN) {
                // Nothing to commit, whatever is running.
                return CompletableFuture.completedFuture(true);
            }
            if (running == null) {
                return startFlush();
            }
            // A flush running, which may have begun before the latest documents.
            waiting = new Request(Operation.FLUSH, null, new CompletableFuture<>(), false);
            return waiting.result();
        } finally {
            lock.unlock();
        }
    }

    /// Asks for the writer to be closed, which commits unless the writer has lost its lease or found its shard
    /// unusable. The close makes the slot busy from now, waits for the uses under way, and takes the place of a
    /// flush waiting. A close asked for while an open runs closes what it opens.
    ///
    /// @return Completes with true once closed with a commit and recorded, false if not committed, and at once
    /// with true if there is nothing to close.
    CompletableFuture<Boolean> requestClose() {
        return requestClose(new Close(null, null, null, false));
    }

    /// Asks for the writer to be closed without a commit, e.g. as its shard has been deleted. A rollback takes
    /// the place of any close waiting that would commit. Otherwise as [#requestClose()].
    ///
    /// @return Completes with false once rolled back and recorded, and at once with true if there is nothing
    /// to close. Completes with the result of a close already running, which may commit.
    CompletableFuture<Boolean> requestRollback() {
        return requestClose(new Close(null, null, null, true));
    }

    /// Asks for the writer to be closed as [#requestClose()] does, but only if it is still the given one, e.g. a
    /// writer a caller found unusable, which may have been replaced since.
    ///
    /// @param expected The writer to close.
    /// @return As [#requestClose()]. Completes with false if the writer is no longer the slot's.
    CompletableFuture<Boolean> requestCloseIfCurrent(final IndexShardWriter expected) {
        return requestClose(new Close(expected, null, null, false));
    }

    /// Asks for the writer to be closed as [#requestClose()] does, unless the given test says to keep it once
    /// the close is about to run, e.g. a close for a lost lease that a writer opened since has claimed again.
    ///
    /// @param keep Says whether to keep the writer, checked holding the slot's lock, so it must be quick.
    /// @return As [#requestClose()]. Completes with false if the writer was kept.
    CompletableFuture<Boolean> requestCloseUnless(final BooleanSupplier keep) {
        return requestClose(new Close(null, null, keep, false));
    }

    /// Offers a close of an idle writer: one not in use and not used since the given time, which the caller
    /// read with [#getLastUsedMs()] when it judged the writer idle. An offer does not make the slot busy, and
    /// is dropped if the slot is used before it runs.
    ///
    /// @param expected   The writer to close, or null for whichever is open.
    /// @param lastUsedMs When the writer was last used, as the caller found it.
    /// @return As [#requestClose()]. Completes with false if the offer was dropped as it came to run. One
    ///         dropped while waiting behind a flush is replaced by a flush, whose result it gives.
    CompletableFuture<Boolean> offerClose(final IndexShardWriter expected, final long lastUsedMs) {
        return requestClose(new Close(expected, lastUsedMs, null, false));
    }

    private CompletableFuture<Boolean> requestClose(final Close close) {
        lock.lock();
        try {
            if (closeResult != null) {
                // The same close.
                return closeResult;
            }
            if (waiting != null && waiting.operation() == Operation.CLOSE) {
                if ((waiting.close().isOffer() && !close.isOffer())
                    || (close.isUnconditional() && !waiting.close().isUnconditional())
                    || (close.rollback() && !waiting.close().rollback())) {
                    // A close that must happen takes the place of one that may not, e.g. an offer, which may be
                    // dropped, or a close for a lost lease, which a writer that claims the lease again keeps.
                    // A rollback takes the place of a close that would commit, e.g. into a deleted shard.
                    waiting = new Request(Operation.CLOSE, close.rollback() || !waiting.close().rollback()
                            ? close
                            : close.withRollback(), waiting.result(), waiting.flushJoined());
                }
                return waiting.result();
            }
            if (running == Operation.OPEN) {
                // Closes what the open opens.
                waiting = new Request(Operation.CLOSE, close, new CompletableFuture<>(), false);
                return waiting.result();
            }
            if (state != State.OPEN) {
                // Nothing to close, whatever is running.
                return CompletableFuture.completedFuture(true);
            }
            if (running == Operation.FLUSH) {
                // In place of a flush waiting, whose caller then gets the close's result.
                final CompletableFuture<Boolean> result = waiting == null
                        ? new CompletableFuture<>()
                        : waiting.result();
                waiting = new Request(Operation.CLOSE, close, result, waiting != null);
                return result;
            }
            return startClose(close, new CompletableFuture<>(), false);
        } finally {
            lock.unlock();
        }
    }

    /// Asks for a prune of the commits a closed shard has replaced, which runs on a thread of its own, but only
    /// if the slot is CLOSED with nothing running or waiting: a prune never waits. Uses meanwhile are busy. The
    /// work gives the record to write once it is done, e.g. giving up the lease it claimed, which the slot then
    /// writes as its own operation, on the same thread.
    ///
    /// @param work The prune, which gives its record, or null if it has none.
    /// @return False if the prune was not started, as the slot is open or busy.
    boolean requestPrune(final Supplier<Record> work) {
        lock.lock();
        try {
            if (retired || state != State.CLOSED || running != null || waiting != null) {
                return false;
            }
            setRunning(Operation.PRUNE);
            start("Pruning index shard " + indexShardId, () -> runPrune(work));
            return true;
        } finally {
            lock.unlock();
        }
    }

    private void runPrune(final Supplier<Record> work) {
        Record record = null;
        try {
            record = work.get();
        } catch (final RuntimeException | Error e) {
            LOGGER.error(() -> LogUtil.message("Error pruning index shard {}", indexShardId), e);
        } finally {
            lock.lock();
            try {
                if (record == null) {
                    endOperation();
                } else {
                    startRecord(record, null);
                }
            } finally {
                lock.unlock();
            }
        }
    }

    /// Takes the slot out of use for good if it is CLOSED with nothing running, waiting or in use, and no call
    /// to its files in flight, e.g. a search's read that has hung, so that it can be dropped from the map. A
    /// slot whose shard was found corrupt at its last open is kept, as it is opened once more before it is
    /// marked, and so is one whose second look cleared its shard within [#CLEARANCE_KEPT], so that a second
    /// clearance is seen. A use that finds the slot retired gets a new one.
    ///
    /// @return True if the slot is now retired.
    boolean retire() {
        lock.lock();
        try {
            if (state == State.CLOSED && running == null && waiting == null && users == 0 && !corruptOnce
                && !isClearanceKept() && fileCalls.getOldest() == null) {
                retired = true;
            }
            return retired;
        } finally {
            lock.unlock();
        }
    }

    /// @return True if the shard's files are in use here: a writer open, or being opened, flushed, closed or
    /// pruned. A close that is only being recorded no longer uses them.
    boolean hasWriter() {
        lock.lock();
        try {
            return (state == State.OPEN && running != Operation.RECORD)
                   || running == Operation.OPEN
                   || running == Operation.PRUNE;
        } finally {
            lock.unlock();
        }
    }

    /// @return True if a record is running, i.e. a database write that must follow the slot's work.
    boolean hasRecord() {
        lock.lock();
        try {
            return running == Operation.RECORD;
        } finally {
            lock.unlock();
        }
    }

    /// @return True while a use of the writer is under way.
    boolean isInUse() {
        lock.lock();
        try {
            return users > 0;
        } finally {
            lock.unlock();
        }
    }

    /// Says whether a use would answer busy: an open, a close other than an offer, a prune or a record running,
    /// or a close other than an offer waiting. A flush never makes the slot busy, nor does a CLOSED slot with
    /// nothing running, as a use would ask for its open.
    ///
    /// @return True if busy.
    boolean isBusy() {
        lock.lock();
        try {
            return isBusyLocked();
        } finally {
            lock.unlock();
        }
    }

    /// Says whether the slot's work has hung: one of the calls to the shard's files made by a writer it made,
    /// for an open, a use, a flush, a close, a second look, a prune or a search, has been in flight for longer
    /// than its limit. Whatever waits behind it on this slot is part of the hang (D2).
    ///
    /// @param nowNanos       The time now, on [System#nanoTime()].
    /// @param readWriteLimit How long a read or a write may take, `busyShardWait`.
    /// @param syncLimit      How long a sync may take, `flushTimeout`.
    /// @return True if hung.
    boolean isHung(final long nowNanos, final Duration readWriteLimit, final Duration syncLimit) {
        final FileCall call = fileCalls.getOldest();
        return call != null && call.isHung(nowNanos, readWriteLimit, syncLimit);
    }

    /// @return The call to the shard's files that has been in flight the longest, or null if none is.
    FileCall getOldestFileCall() {
        return fileCalls.getOldest();
    }

    /// Says whether the working set may drop the slot: its work has hung, or its record has failed with
    /// [#ANSWERED_ERRORS_TO_REPLACE] answered database errors in a row.
    ///
    /// @param nowNanos       The time now, on [System#nanoTime()].
    /// @param readWriteLimit How long a read or a write may take, `busyShardWait`.
    /// @param syncLimit      How long a sync may take, `flushTimeout`.
    /// @return True if replaceable.
    boolean isReplaceable(final long nowNanos, final Duration readWriteLimit, final Duration syncLimit) {
        lock.lock();
        try {
            if (answeredErrors >= ANSWERED_ERRORS_TO_REPLACE) {
                return true;
            }
        } finally {
            lock.unlock();
        }
        return isHung(nowNanos, readWriteLimit, syncLimit);
    }

    /// Makes a record waiting between tries try again at once, e.g. at shutdown.
    void retryRecordNow() {
        lock.lock();
        try {
            // Only for a record running, so that a later one still waits before its first retry.
            retryRecordNow = running == Operation.RECORD;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /// Makes a record stop trying, once shutdown has given up waiting for it. The shard's row is then reset
    /// when this node next starts.
    void abandonRecord() {
        lock.lock();
        try {
            abandonRecords = true;
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /// @return When the writer was last used, in epoch milliseconds.
    long getLastUsedMs() {
        lock.lock();
        try {
            return lastUsedMs;
        } finally {
            lock.unlock();
        }
    }

    /// @return When the writer was last flushed or opened, in epoch milliseconds.
    long getLastFlushedMs() {
        lock.lock();
        try {
            return lastFlushedMs;
        } finally {
            lock.unlock();
        }
    }

    /// @return True if the writer is open and has been used since its last flush began.
    boolean hasUnflushedUse() {
        lock.lock();
        try {
            return state == State.OPEN && closeResult == null && lastUsedMs >= lastFlushedMs;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public String toString() {
        lock.lock();
        try {
            return "ShardSlot{" + indexShardId + ", " + state
                   + (running == null
                    ? ""
                    : ", " + running)
                   + (waiting == null
                    ? ""
                    : ", then " + waiting.operation())
                   + "}";
        } finally {
            lock.unlock();
        }
    }

    private IndexShardWriter startUse(final boolean write) {
        lock.lock();
        try {
            if (retired) {
                throw new SlotRetiredException();
            }
            if (operations.isStopping()) {
                // Ends the run, as this node is closing every writer.
                throw new NodeStoppingException("Unable to use index shard " + indexShardId
                                                + " as this node is stopping");
            }
            if (state == State.OPEN && (running == null || running == Operation.FLUSH) && !isCloseWaiting()) {
                if (leased && operations.isLeaseUntrusted(indexShardId)) {
                    // The database is the fault, not the shard, so the task fails rather than the shard leave.
                    throw new IndexException("Unable to use index shard " + indexShardId + " as this node's lease "
                                             + "on it is too old to trust while its renewals fail");
                }
                if (waiting != null && waiting.operation() == Operation.CLOSE) {
                    // An offer, dropped as the slot is used.
                    dropWaitingOffer();
                }
                users++;
                if (write) {
                    lastUsedMs = clock.getAsLong();
                }
                return writer;
            }
            if (state == State.CLOSED && running == null && waiting == null) {
                if (isLastOpenKept()) {
                    if (corruptOnce) {
                        throw new ShardBusyException("Unable to use index shard " + indexShardId
                                                     + " as it is to be opened again to check whether it is "
                                                     + "corrupt");
                    }
                    throw asUnchecked(lastOpenFailure);
                }
                startOpen();
                throw new ShardBusyException("Unable to use index shard " + indexShardId
                                             + " as its writer is being opened");
            }
            throw new ShardBusyException("Unable to use index shard " + indexShardId + " as it is busy: " + this);
        } finally {
            lock.unlock();
        }
    }

    private void endUse(final boolean write) {
        lock.lock();
        try {
            users--;
            if (write) {
                lastUsedMs = clock.getAsLong();
            }
            if (users == 0) {
                changed.signalAll();
            }
        } finally {
            lock.unlock();
        }
    }

    // Called holding the lock. Whether the last open failed less than LAST_OPEN_KEPT ago.
    private boolean isLastOpenKept() {
        return lastOpenFailure != null && clock.getAsLong() - lastOpenEndMs < LAST_OPEN_KEPT.toMillis();
    }

    // Called holding the lock.
    private boolean isBusyLocked() {
        return running == Operation.OPEN
               || running == Operation.CLOSE
               || running == Operation.PRUNE
               || running == Operation.RECORD
               || isCloseWaiting();
    }

    // Called holding the lock. A close other than an offer waiting.
    private boolean isCloseWaiting() {
        return waiting != null && waiting.operation() == Operation.CLOSE && !waiting.close().isOffer();
    }

    // Called holding the lock. A flush takes the offer's place, as a caller waiting for the offer may have been
    // waiting for a flush it stood in for.
    private void dropWaitingOffer() {
        LOGGER.debug("Dropped the offered close of index shard {} as it is in use", indexShardId);
        waiting = new Request(Operation.FLUSH, null, waiting.result(), false);
    }

    // Called holding the lock.
    private void setRunning(final Operation operation) {
        running = operation;
        runningSinceMs = clock.getAsLong();
        changed.signalAll();
    }

    // Called holding the lock. Ends the running operation and starts what waits behind it.
    private void endOperation() {
        running = null;
        changed.signalAll();
        final Request next = waiting;
        if (next == null) {
            return;
        }
        waiting = null;
        if (next.operation() == Operation.CLOSE) {
            if (state == State.OPEN) {
                startClose(next.close(), next.result(), next.flushJoined());
            } else {
                // Nothing was opened to close.
                next.result().complete(true);
            }
        } else if (state == State.OPEN) {
            startFlush().whenComplete((flushed, e) -> next.result().complete(Boolean.TRUE.equals(flushed)));
        } else {
            next.result().complete(true);
        }
    }

    // Called holding the lock.
    private CompletableFuture<Boolean> startOpen() {
        setRunning(Operation.OPEN);
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
        openResult = result;
        start("Opening index shard " + indexShardId, () -> runOpen(result));
        return result;
    }

    private void runOpen(final CompletableFuture<Boolean> result) {
        final OpenResult opened = openQuietly();
        lock.lock();
        try {
            lastOpenEndMs = clock.getAsLong();
            openResult = null;
            if (opened.writer() != null) {
                writer = opened.writer();
                leased = opened.leased();
                state = State.OPEN;
                lastFlushedMs = clock.getAsLong();
                lastOpenFailure = null;
                corruptOnce = false;
                answeredErrors = 0;
                result.complete(true);
                endOperation();
                return;
            }
            lastOpenFailure = opened.failure();
            final Record record;
            if (opened.markCorrupt() != null && corruptOnce) {
                // Corrupt at two opens a second apart, so not a read that failed for a moment.
                corruptOnce = false;
                record = opened.markCorrupt();
            } else {
                corruptOnce = opened.markCorrupt() != null;
                record = opened.undo();
            }
            LOGGER.debug(() -> LogUtil.message("Unable to open index shard {}: {}",
                    indexShardId, LogUtil.exceptionMessage(opened.failure())));
            result.complete(false);
            if (record != null) {
                startRecord(record, null);
            } else {
                endOperation();
            }
        } finally {
            lock.unlock();
        }
        if (opened.failure() instanceof Error) {
            LOGGER.error(() -> LogUtil.message("Error opening index shard {}", indexShardId), opened.failure());
        }
    }

    // The record of a close. If it can't be made, it is made on each try instead, so that the slot still goes on
    // to record the close.
    private Record recordCloseQuietly(final IndexShardWriter closing,
                                      final boolean closingLeased,
                                      final String corruptReason) {
        try {
            return operations.recordClose(closing, closingLeased, corruptReason);
        } catch (final RuntimeException | Error e) {
            LOGGER.error(() -> LogUtil.message("Error making the record of the close of index shard {}",
                    indexShardId), e);
            return new Record("the close", () -> operations.recordClose(closing, closingLeased, corruptReason)
                    .action()
                    .run());
        }
    }

    // Called holding the lock, once the writer has closed. Says why the shard is to be marked corrupt, or null.
    // A writer that found the shard corrupt took a second look at its files as it closed (D3). If that found
    // the corruption, the shard is corrupt. If not, the shard may be chosen again, but a second clearance
    // within the hour marks it, as something keeps damaging it.
    private String judgeCorruption(final IndexShardWriter closing) {
        final String corruptReason = getQuietly(closing::getCorruptReason);
        if (corruptReason != null) {
            return corruptReason;
        }
        final String cleared = getQuietly(closing::getClearedCorruption);
        if (cleared == null) {
            return null;
        }
        if (isClearanceKept()) {
            LOGGER.error(() -> LogUtil.message("Index shard {} was found corrupt again within {} of a second look "
                                               + "that did not find it, so it is marked as corrupt: {}",
                    indexShardId, CLEARANCE_KEPT, cleared));
            lastClearedMs = null;
            return "Found corrupt twice within " + CLEARANCE_KEPT + ", though a second look did not find it: "
                   + cleared;
        }
        lastClearedMs = clock.getAsLong();
        return null;
    }

    // Called holding the lock.
    private boolean isClearanceKept() {
        return lastClearedMs != null && clock.getAsLong() - lastClearedMs < CLEARANCE_KEPT.toMillis();
    }

    private String getQuietly(final Supplier<String> supplier) {
        try {
            return supplier.get();
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Error reading the state of the writer of index shard {}",
                    indexShardId), e);
            return null;
        }
    }

    private OpenResult openQuietly() {
        try {
            return operations.open(indexShardId, fileCalls);
        } catch (final RuntimeException | Error e) {
            // The slot map gives its failures as results. Anything else leaves nothing to undo that it knows of.
            return OpenResult.failed(e, null, null);
        }
    }

    // Called holding the lock.
    private CompletableFuture<Boolean> startFlush() {
        setRunning(Operation.FLUSH);
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
        flushResult = result;
        final IndexShardWriter flushing = writer;
        start("Flushing index shard " + indexShardId, () -> runFlush(flushing, result));
        return result;
    }

    private void runFlush(final IndexShardWriter flushing, final CompletableFuture<Boolean> result) {
        boolean committed = false;
        final long startMs;
        lock.lock();
        try {
            // A purge under way holds the writer's lock, which the commit would otherwise wait behind.
            while (purges > 0) {
                changed.awaitUninterruptibly();
            }
            startMs = clock.getAsLong();
        } finally {
            lock.unlock();
        }
        try {
            flushing.flush();
            committed = !flushing.isLastFlushFailed();
        } catch (final RuntimeException | Error e) {
            LOGGER.error(() -> LogUtil.message("Error flushing index shard {}", indexShardId), e);
        } finally {
            lock.lock();
            try {
                flushResult = null;
                if (committed) {
                    lastFlushedMs = Math.max(lastFlushedMs, startMs);
                }
                if (isUnusable(flushing) && !isCloseWaiting()) {
                    // E.g. a tragic error in the commit. It can take no more documents, so it is closed, in place
                    // of a flush or an offer waiting, whose caller gets the close's result.
                    waiting = new Request(Operation.CLOSE, new Close(flushing, null, null, false), waiting == null
                            ? new CompletableFuture<>()
                            : waiting.result(), waiting != null);
                }
                result.complete(committed);
                endOperation();
            } finally {
                lock.unlock();
            }
        }
    }

    // Called holding the lock, with the slot OPEN.
    // flushJoined: a flush was asked for while the close waited, and shares its result, so if the close no
    // longer applies the flush runs in its place.
    private CompletableFuture<Boolean> startClose(final Close close,
                                                  final CompletableFuture<Boolean> result,
                                                  final boolean flushJoined) {
        // An offer is dropped while the lease is too old to trust, as its commit would be refused (D4).
        if (!close.applies(writer, users, lastUsedMs)
            || (close.isOffer() && leased && operations.isLeaseUntrusted(indexShardId))) {
            LOGGER.debug("Not closing index shard {} as the close no longer applies", indexShardId);
            if (flushJoined) {
                startFlush().whenComplete((flushed, e) -> result.complete(Boolean.TRUE.equals(flushed)));
            } else {
                result.complete(false);
                endOperation();
            }
            return result;
        }
        setRunning(Operation.CLOSE);
        closeResult = result;
        start("Closing index shard " + indexShardId, () -> runClose(close, result));
        return result;
    }

    private void runClose(final Close close, final CompletableFuture<Boolean> result) {
        final IndexShardWriter closing;
        final boolean closingLeased;
        lock.lock();
        try {
            // No new use starts once a close runs. Not interruptible, as a close that has begun must end.
            while (users > 0) {
                changed.awaitUninterruptibly();
            }
            closing = writer;
            closingLeased = leased;
        } finally {
            lock.unlock();
        }
        // Rolled back, not committed, while the lease is too old to trust, as another node may by now have the
        // shard (D4).
        final boolean rollback = close.rollback() || (closingLeased && operations.isLeaseUntrusted(indexShardId));
        try {
            operations.close(closing, closingLeased, rollback);
        } catch (final RuntimeException | Error e) {
            // A writer's close rolls back what it can't commit, so the slot goes on to record it.
            LOGGER.error(() -> LogUtil.message("Error closing the writer of index shard {}", indexShardId), e);
        } finally {
            lock.lock();
            try {
                final String corruptReason = judgeCorruption(closing);
                startRecord(recordCloseQuietly(closing, closingLeased, corruptReason), () -> {
                    // Called holding the lock once the close is recorded.
                    writer = null;
                    leased = false;
                    state = State.CLOSED;
                    closeResult = null;
                    result.complete(isClosedCleanly(closing));
                });
            } finally {
                lock.unlock();
            }
        }
    }

    // Called holding the lock. The record runs on a thread of its own, unless the caller is already the
    // operation's own thread, as for a close or an open.
    private void startRecord(final Record record, final Runnable onRecorded) {
        // A close's, an open's or a prune's record goes on on its thread.
        final boolean sameThread = running == Operation.CLOSE
                                   || running == Operation.OPEN
                                   || running == Operation.PRUNE;
        setRunning(Operation.RECORD);
        if (sameThread) {
            lock.unlock();
            try {
                runRecord(record, onRecorded);
            } finally {
                lock.lock();
            }
        } else {
            start("Recording index shard " + indexShardId, () -> runRecord(record, onRecorded));
        }
    }

    private void runRecord(final Record record, final Runnable onRecorded) {
        long waitMs = operations.getFirstRecordWait().toMillis();
        while (true) {
            Throwable failure = null;
            try {
                record.action().run();
            } catch (final RuntimeException | Error e) {
                failure = e;
            }
            lock.lock();
            try {
                if (failure == null) {
                    if (answeredErrors >= ANSWERED_ERRORS_TO_REPLACE) {
                        LOGGER.info("Recorded {} of index shard {} at last", record.description(), indexShardId);
                    }
                    answeredErrors = 0;
                    if (onRecorded != null) {
                        onRecorded.run();
                    }
                    endOperation();
                    return;
                }
                final boolean noAnswer = DatabaseErrors.isNoAnswer(failure);
                if (!noAnswer) {
                    answeredErrors++;
                }
                logRecordFailure(record, failure, noAnswer);
                if (abandonRecords) {
                    LOGGER.warn("Gave up recording {} of index shard {} as this node is stopping. Its row is "
                                + "reset when this node next starts", record.description(), indexShardId);
                    // Left running, as nothing more can be done with the slot. A caller waiting for the close is
                    // told it did not commit, rather than wait for good.
                    if (closeResult != null) {
                        closeResult.complete(false);
                    }
                    return;
                }
                final long thisWaitMs = answeredErrors >= ANSWERED_ERRORS_TO_REPLACE
                        ? REPLACEABLE_RECORD_WAIT.toMillis()
                        : withSpread(waitMs);
                awaitRetry(thisWaitMs);
                waitMs = Math.min(waitMs * 2, operations.getLongestRecordWait().toMillis());
            } finally {
                lock.unlock();
            }
        }
    }

    // Called holding the lock.
    private void logRecordFailure(final Record record, final Throwable failure, final boolean noAnswer) {
        if (noAnswer) {
            LOGGER.warn(() -> LogUtil.message("Unable to record {} of index shard {} as the database gave no "
                                              + "answer. Will try again: {}",
                    record.description(), indexShardId, LogUtil.exceptionMessage(failure)));
        } else if (answeredErrors == ANSWERED_ERRORS_TO_REPLACE) {
            LOGGER.error(() -> LogUtil.message("Unable to record {} of index shard {} after {} errors in a row, "
                                               + "so it is replaced in the shards being written to. Will try "
                                               + "again every {}: {}",
                    record.description(), indexShardId, ANSWERED_ERRORS_TO_REPLACE, REPLACEABLE_RECORD_WAIT,
                    LogUtil.exceptionMessage(failure)), failure);
        } else {
            LOGGER.error(() -> LogUtil.message("Unable to record {} of index shard {}. Will try again: {}",
                    record.description(), indexShardId, LogUtil.exceptionMessage(failure)), failure);
        }
    }

    // Called holding the lock. Waits between tries, unless told to try again at once.
    private void awaitRetry(final long waitMs) {
        long remainingNs = TimeUnit.MILLISECONDS.toNanos(waitMs);
        boolean interrupted = false;
        while (remainingNs > 0 && !retryRecordNow && !abandonRecords) {
            try {
                remainingNs = changed.awaitNanos(remainingNs);
            } catch (final InterruptedException e) {
                // A record must be written, so it goes on.
                interrupted = true;
            }
        }
        retryRecordNow = false;
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    // Spread by up to a quarter either way, so that many slots failing together don't try again together.
    private static long withSpread(final long waitMs) {
        final long spread = waitMs / 4;
        return spread <= 0
                ? waitMs
                : waitMs - spread + ThreadLocalRandom.current().nextLong(2 * spread + 1);
    }

    // Called holding the lock, which is let go while the work starts.
    private void start(final String name, final Runnable work) {
        lock.unlock();
        try {
            operations.start(name, work);
        } finally {
            lock.lock();
        }
    }

    private static boolean isUnusable(final IndexShardWriter writer) {
        try {
            return writer.isUnusable();
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            return true;
        }
    }

    private static boolean isClosedCleanly(final IndexShardWriter writer) {
        try {
            return writer.isClosedCleanly();
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            return false;
        }
    }

    private RuntimeException asUnchecked(final Throwable failure) {
        if (failure instanceof final RuntimeException runtimeException) {
            return runtimeException;
        }
        return new IndexException("Unable to open index shard " + indexShardId, failure);
    }


    // --------------------------------------------------------------------------------


    /// Thrown by a use of a slot that has been retired. The slot map then gives the caller a new slot.
    static class SlotRetiredException extends RuntimeException {

        /// Creates the exception, with no message or stack trace, as it is only ever caught.
        SlotRetiredException() {
            super(null, null, false, false);
        }
    }


    // --------------------------------------------------------------------------------


    /// The state a slot rests in (D2).
    enum State {
        /// No writer. A use asks for an open.
        CLOSED,
        /// A writer is open. It stays OPEN while it is closed, until its close is recorded.
        OPEN
    }


    // --------------------------------------------------------------------------------


    /// The slow work of a slot, of which it runs one at a time (D2).
    enum Operation {
        /// Opening the writer, which claims the lease on a shared volume.
        OPEN,
        /// Committing what has been added.
        FLUSH,
        /// Closing the writer, which commits or rolls back, after which its close is recorded.
        CLOSE,
        /// Removing the commits a closed shard has replaced.
        PRUNE,
        /// A database write that must follow the slot's work.
        RECORD
    }


    // --------------------------------------------------------------------------------


    /// What a slot needs the slot map to do for it.
    interface Operations {

        /// Opens a writer for the shard, recording it as open, and claiming the lease on a shared volume. Never
        /// throws: any failure, an Error included, is given as the result, with the record that undoes what was
        /// done, after rolling back any writer that was made.
        ///
        /// @param indexShardId The id of the shard.
        /// @param fileCalls    Where the writer records its calls to the shard's files while in flight.
        /// @return The writer, or the failure.
        OpenResult open(long indexShardId, FileCalls fileCalls);

        /// Closes the writer itself, which commits, or rolls back if it can't. Its close is recorded afterwards.
        ///
        /// @param writer   The writer to close.
        /// @param leased   True if the writer held the shard's lease.
        /// @param rollback True to close without a commit, e.g. as the shard has been deleted.
        void close(IndexShardWriter writer, boolean leased, boolean rollback);

        /// Makes the record of a writer's close, which gives up its lease if it held one.
        ///
        /// @param writer        The closed writer.
        /// @param leased        True if the writer held the shard's lease.
        /// @param corruptReason Why the shard is to be marked corrupt, or null if it is not.
        /// @return The record.
        Record recordClose(IndexShardWriter writer, boolean leased, String corruptReason);

        /// @return True once this node is stopping, after which uses are refused.
        boolean isStopping();

        /// Says whether this node's lease on the shard is too old to trust, as renewals have failed, as opposed
        /// to held, or known to be lost.
        ///
        /// @param indexShardId The id of the shard.
        /// @return True if too old to trust.
        boolean isLeaseUntrusted(long indexShardId);

        /// Starts work on a thread of its own.
        ///
        /// @param name What the work is, for the thread and the task list.
        /// @param work The work.
        void start(String name, Runnable work);

        /// @return How long a record waits after its first failure, doubled after each.
        Duration getFirstRecordWait();

        /// @return The longest a record waits between tries.
        Duration getLongestRecordWait();
    }


    // --------------------------------------------------------------------------------


    /// A database write that must follow a slot's work.
    ///
    /// @param description What is recorded, for the log, e.g. "the close".
    /// @param action      The write, which throws if it did not happen.
    record Record(String description, Runnable action) {

    }


    // --------------------------------------------------------------------------------


    /// The result of an open: the writer, or the failure with what undoes it.
    ///
    /// @param writer      The writer, or null if the open failed.
    /// @param leased      True if the writer holds the shard's lease.
    /// @param failure     Why the open failed, or null.
    /// @param undo        The record that undoes what a failed open did, e.g. giving up the lease, or null.
    /// @param markCorrupt For a shard found corrupt, the record that marks it so, written if it is found
    ///                    corrupt again at the next open; otherwise null.
    record OpenResult(IndexShardWriter writer,
                      boolean leased,
                      Throwable failure,
                      Record undo,
                      Record markCorrupt) {

        /// @param writer The writer.
        /// @param leased True if it holds the shard's lease.
        /// @return An open that succeeded.
        static OpenResult opened(final IndexShardWriter writer, final boolean leased) {
            return new OpenResult(writer, leased, null, null, null);
        }

        /// @param failure     Why it failed.
        /// @param undo        What undoes it, or null.
        /// @param markCorrupt What marks the shard corrupt, or null if it was not found corrupt.
        /// @return An open that failed.
        static OpenResult failed(final Throwable failure, final Record undo, final Record markCorrupt) {
            return new OpenResult(null, false, failure, undo, markCorrupt);
        }
    }


    // --------------------------------------------------------------------------------


    // A close asked for, and what it depends on when it comes to run.
    private record Close(IndexShardWriter expected, Long idleSinceMs, BooleanSupplier keep, boolean rollback) {

        /// @return The same close, without a commit.
        Close withRollback() {
            return new Close(expected, idleSinceMs, keep, true);
        }

        /// @return True if the close may be dropped, as it is of an idle writer.
        boolean isOffer() {
            return idleSinceMs != null;
        }

        /// @return True if the close always happens, whatever the writer.
        boolean isUnconditional() {
            return expected == null && idleSinceMs == null && keep == null;
        }

        /// @param current    The slot's writer.
        /// @param users      The uses under way.
        /// @param lastUsedMs When the writer was last used.
        /// @return True if the close is to be made.
        boolean applies(final IndexShardWriter current, final int users, final long lastUsedMs) {
            if (expected != null && expected != current) {
                return false;
            }
            if (keep != null && keep.getAsBoolean()) {
                return false;
            }
            return idleSinceMs == null || (users == 0 && lastUsedMs == idleSinceMs);
        }
    }


    // --------------------------------------------------------------------------------


    // A request waiting behind the running operation.
    // flushJoined: for a close, whether a flush was asked for while it waited and shares its result.
    private record Request(Operation operation,
                           Close close,
                           CompletableFuture<Boolean> result,
                           boolean flushJoined) {

    }
}
