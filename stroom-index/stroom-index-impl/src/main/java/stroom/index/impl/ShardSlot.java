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
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.nio.channels.ClosedByInterruptException;
import java.util.Optional;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.LongSupplier;

/// The one owner of a shard's writer on this node (D1). It holds the shard's state, the writer while there is
/// one, and the number of uses of it under way, all behind one short lock. The slow work, opening the writer,
/// running a use and closing the writer, is done outside the lock.
///
/// A use opens the writer if need be. A close waits for the uses under way, and no new use starts once it
/// has begun, so a writer is never closed under an add. A close runs once however many ask for it, and the
/// shard stays [State#CLOSING] until the close has been recorded, as until then it is not known what the
/// writer had.
///
/// Never ask for a close from within a use of the same slot, as the close would wait for that use.
class ShardSlot {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ShardSlot.class);

    private final long indexShardId;
    private final WriterLifecycle lifecycle;
    private final LongSupplier clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();

    // All guarded by lock.
    private State state = State.CLOSED;
    private IndexShardWriter writer;
    // Whether the writer, or the one whose close is to be recorded, holds the shard's lease.
    private boolean leased;
    private int users;
    // Counts the opens, so that those waiting for one can tell whether the one they waited for failed.
    private long openCount;
    private long failedOpen = -1;
    private Throwable openFailure;
    // A closed writer whose close has still to be recorded.
    private IndexShardWriter unrecordedClose;
    private boolean recording;
    private long lastUsedMs;
    private long lastFlushedMs;
    // Set once the slot has been taken out of the map, after which it is never used again.
    private boolean retired;

    /// Creates a slot for a shard, with no writer.
    ///
    /// @param indexShardId The id of the shard.
    /// @param lifecycle    Opens, closes and records the closes of the shard's writers.
    /// @param clock        Gives the time in epoch milliseconds.
    ShardSlot(final long indexShardId,
              final WriterLifecycle lifecycle,
              final LongSupplier clock) {
        this.indexShardId = indexShardId;
        this.lifecycle = lifecycle;
        this.clock = clock;
        this.lastUsedMs = clock.getAsLong();
    }

    /// @return The id of the shard.
    long getIndexShardId() {
        return indexShardId;
    }

    /// @return The state of the shard on this node.
    State getState() {
        lock.lock();
        try {
            return state;
        } finally {
            lock.unlock();
        }
    }

    /// Runs an action with the shard's writer, opening it first if it is closed. The use counts as activity,
    /// so it keeps the writer from being closed as idle.
    ///
    /// @param action What to do with the writer.
    /// @param <T>    What the action gives.
    /// @return What the action gave.
    /// @throws ShardBusyException      If the writer is closing, or its close has still to be recorded.
    /// @throws ShardBrokenException    If the shard is broken.
    /// @throws TaskTerminatedException If the task is stopped while waiting for another thread's open.
    /// @throws SlotRetiredException    If the slot has been retired, so the caller must get a new one.
    <T> T use(final Function<IndexShardWriter, T> action) {
        final IndexShardWriter inUse = startUse();
        try {
            return action.apply(inUse);
        } finally {
            endUse(true);
        }
    }

    /// Runs an action with the shard's writer if it is open, without opening it and without counting as
    /// activity. Used to flush, which must not keep an idle writer open. The writer is not closed meanwhile.
    ///
    /// @param action What to do with the writer.
    /// @param <T>    What the action gives.
    /// @return What the action gave, or empty if the writer is not open.
    <T> Optional<T> useIfOpen(final Function<IndexShardWriter, T> action) {
        final IndexShardWriter inUse;
        lock.lock();
        try {
            if (state != State.OPEN) {
                return Optional.empty();
            }
            users++;
            inUse = writer;
        } finally {
            lock.unlock();
        }
        try {
            return Optional.ofNullable(action.apply(inUse));
        } finally {
            endUse(false);
        }
    }

    /// Opens the writer if the shard has none, for a caller that wants it only briefly, e.g. to commit the
    /// shard once. Not a use: opening it does not count as activity, and it may be closed at any time.
    ///
    /// @return The writer this call opened, or empty if the shard has a writer already, or is closing or
    /// broken, or is being opened by another thread.
    /// @throws SlotRetiredException If the slot has been retired, so the caller must get a new one.
    Optional<IndexShardWriter> openIfClosed() {
        lock.lock();
        try {
            if (retired) {
                throw new SlotRetiredException();
            }
            if (state != State.CLOSED) {
                return Optional.empty();
            }
            open();
            return Optional.of(writer);
        } finally {
            lock.unlock();
        }
    }

    /// Gives the writer for a search to read from, if it is open. A search is not a use (R5): it neither
    /// keeps the writer open nor holds up its close, and copes with the writer closing under it.
    ///
    /// @return The writer, or empty if it is not open.
    Optional<IndexShardWriter> writerForSearch() {
        lock.lock();
        try {
            return state == State.OPEN
                    ? Optional.of(writer)
                    : Optional.empty();
        } finally {
            lock.unlock();
        }
    }

    /// Records that the writer has been flushed, for the sweep to know how old its last commit is.
    ///
    /// @param flushStartMs When the flush began, in epoch milliseconds. Documents added after then may not be
    ///                     in the commit.
    void flushed(final long flushStartMs) {
        lock.lock();
        try {
            lastFlushedMs = Math.max(lastFlushedMs, flushStartMs);
        } finally {
            lock.unlock();
        }
    }

    /// @return True if the writer is open and has been used since its last flush began.
    boolean hasUnflushedUse() {
        lock.lock();
        try {
            return state == State.OPEN && lastUsedMs >= lastFlushedMs;
        } finally {
            lock.unlock();
        }
    }

    /// Runs an action while the shard has no writer, keeping one from being opened meanwhile, e.g. to prune
    /// the commits a closed shard has replaced. Uses that come meanwhile wait for it, as for an open.
    ///
    /// @param action What to do.
    /// @return False if the action was not run, as the shard has a writer, or is closing or broken.
    boolean runWhileClosed(final Runnable action) {
        lock.lock();
        try {
            if (state != State.CLOSED || retired) {
                return false;
            }
            openCount++;
            state = State.OPENING;
        } finally {
            lock.unlock();
        }
        try {
            action.run();
        } finally {
            lock.lock();
            try {
                state = State.CLOSED;
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }
        return true;
    }

    /// Takes the slot out of use for good if the shard has no writer, no close to record and nothing under
    /// way, so that it can be dropped from the map. A use that finds the slot retired gets a new one.
    ///
    /// @return True if the slot is now retired.
    boolean retire() {
        lock.lock();
        try {
            // A broken slot too, once its close is recorded: the shard is marked in the database, which keeps
            // a new slot from opening it, and the map need not hold it for good.
            final boolean ended = state == State.CLOSED
                                  || (state == State.BROKEN && unrecordedClose == null && !recording);
            if (ended && users == 0) {
                retired = true;
            }
            return retired;
        } finally {
            lock.unlock();
        }
    }

    /// @return True if the shard has a writer, open, opening or closing, as opposed to a close that is only
    /// waiting to be recorded.
    boolean hasWriter() {
        lock.lock();
        try {
            return state == State.OPEN
                   || state == State.OPENING
                   || (state == State.CLOSING && unrecordedClose == null);
        } finally {
            lock.unlock();
        }
    }

    /// @return True if the writer has closed but its close has still to be recorded.
    boolean hasUnrecordedClose() {
        lock.lock();
        try {
            return unrecordedClose != null;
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

    /// Closes the writer, once the uses under way have ended, and records the close. Does nothing unless the
    /// writer is open, so a close asked for twice runs once. If the close can't be recorded the shard stays
    /// [State#CLOSING] until [#retryRecordClose()] records it. The shard is [State#BROKEN] once closed if the
    /// writer found it unusable, e.g. corrupt, which its close marks in the database too.
    ///
    /// @return True if this call closed the writer.
    boolean close() {
        return close(null);
    }

    /// Closes the writer as [#close()] does, but only if it is the given one. A caller that found a
    /// writer unusable may have had it for some time, and the shard may since have been opened again, in which
    /// case the new writer is left alone.
    ///
    /// @param expected The writer to close.
    /// @return True if this call closed the writer.
    boolean closeIfCurrent(final IndexShardWriter expected) {
        return close(expected);
    }

    private boolean close(final IndexShardWriter expected) {
        final IndexShardWriter closing;
        final boolean closingLeased;
        lock.lock();
        try {
            if (state != State.OPEN || (expected != null && writer != expected)) {
                return false;
            }
            state = State.CLOSING;
            changed.signalAll();
            // Not interruptible: a close that has begun must end, or the writer would stay open with no owner.
            while (users > 0) {
                changed.awaitUninterruptibly();
            }
            closing = writer;
            closingLeased = leased;
            writer = null;
        } finally {
            lock.unlock();
        }

        LOGGER.debug("Closing the writer of index shard {}", indexShardId);
        try {
            lifecycle.close(closing, closingLeased);
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Error closing the writer of index shard {}", indexShardId), e);
        } finally {
            // Even after an Error, or the slot would stay CLOSING with nothing to record and never be usable.
            lock.lock();
            try {
                unrecordedClose = closing;
                recording = true;
            } finally {
                lock.unlock();
            }
            // Broken if the writer found the shard itself unusable, e.g. corrupt, as it was used or closed.
            record(closing, closingLeased, isCorrupt(closing));
        }
        return true;
    }

    /// Tries again to record a close that could not be recorded before. Does nothing if there is none, or if
    /// another thread is recording it.
    ///
    /// @return True if the slot has no close left to record.
    boolean retryRecordClose() {
        final IndexShardWriter closed;
        final boolean closedLeased;
        final boolean broken;
        lock.lock();
        try {
            if (unrecordedClose == null) {
                return true;
            }
            if (recording) {
                return false;
            }
            closed = unrecordedClose;
            closedLeased = leased;
            broken = state == State.BROKEN;
            // Under the same lock as the check, so that no two threads record the same close. A second record
            // would find the writer gone and give up a lease that a new writer may by then hold.
            recording = true;
        } finally {
            lock.unlock();
        }
        return record(closed, closedLeased, broken);
    }

    @Override
    public String toString() {
        return "ShardSlot{" + indexShardId + ", " + getState() + "}";
    }

    private IndexShardWriter startUse() {
        lock.lock();
        try {
            while (true) {
                if (retired) {
                    throw new SlotRetiredException();
                }
                switch (state) {
                    case OPEN -> {
                        users++;
                        lastUsedMs = clock.getAsLong();
                        return writer;
                    }
                    case CLOSING -> throw new ShardBusyException("Unable to use index shard " + indexShardId
                                                                 + " as its writer is closing");
                    case BROKEN -> throw new ShardBrokenException("Unable to use index shard " + indexShardId
                                                                  + " as it is broken");
                    case OPENING -> awaitOpen();
                    case CLOSED -> open();
                }
            }
        } finally {
            lock.unlock();
        }
    }

    // Called holding the lock, which is let go while the writer opens.
    private void open() {
        final long thisOpen = ++openCount;
        state = State.OPENING;
        OpenedWriter opened = null;
        Throwable failure = null;
        lock.unlock();
        try {
            opened = lifecycle.open(indexShardId);
        } catch (final Throwable e) {
            // Errors too, or the slot would stay OPENING and every use would wait on it for good.
            failure = e;
        } finally {
            lock.lock();
        }
        if (failure != null) {
            // A shard found unusable at open, e.g. corrupt, is never opened again.
            state = failure instanceof ShardBrokenException
                    ? State.BROKEN
                    : State.CLOSED;
            failedOpen = thisOpen;
            openFailure = failure;
            changed.signalAll();
            throw asUnchecked(failure);
        }
        writer = opened.writer();
        leased = opened.leased();
        state = State.OPEN;
        lastFlushedMs = clock.getAsLong();
        changed.signalAll();
    }

    // Called holding the lock. Waits for another thread's open to end, and fails as it did.
    private void awaitOpen() {
        final long awaited = openCount;
        try {
            while (state == State.OPENING) {
                changed.await();
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TaskTerminatedException();
        }
        // Unless another open has succeeded since.
        if (state != State.OPEN && failedOpen == awaited && !isStopOfOpener(openFailure)) {
            throw asUnchecked(openFailure);
        }
        // Otherwise the caller looks again, and opens the writer itself if it is still closed.
    }

    // A stop of the opener's own task says nothing about the shard, so the threads waiting for its open try
    // the open themselves rather than fail as stopped too.
    private static boolean isStopOfOpener(final Throwable failure) {
        Throwable cause = failure;
        while (cause != null) {
            if (cause instanceof TaskTerminatedException
                || cause instanceof InterruptedException
                || cause instanceof ClosedByInterruptException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private RuntimeException asUnchecked(final Throwable failure) {
        if (failure instanceof final RuntimeException runtimeException) {
            return runtimeException;
        } else if (failure instanceof final Error error) {
            throw error;
        }
        return new IndexException("Unable to open index shard " + indexShardId, failure);
    }

    private void endUse(final boolean activity) {
        lock.lock();
        try {
            users--;
            if (activity) {
                lastUsedMs = clock.getAsLong();
            }
            if (users == 0) {
                changed.signalAll();
            }
        } finally {
            lock.unlock();
        }
    }

    private boolean isCorrupt(final IndexShardWriter closed) {
        try {
            return closed.getCorruptReason() != null;
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            return false;
        }
    }

    // The caller has set recording, holding the lock, so that only one thread records a close at a time.
    private boolean record(final IndexShardWriter closed, final boolean closedLeased, final boolean broken) {
        boolean recorded = false;
        try {
            recorded = lifecycle.recordClose(closed, closedLeased);
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Unable to record the close of index shard {}", indexShardId), e);
        } finally {
            lock.lock();
            try {
                recording = false;
                if (recorded) {
                    unrecordedClose = null;
                }
                // Broken whether or not the close is recorded, as a broken shard is never opened again.
                if (broken) {
                    state = State.BROKEN;
                } else if (recorded) {
                    state = State.CLOSED;
                }
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }
        if (!recorded) {
            LOGGER.debug("The close of index shard {} is still to be recorded", indexShardId);
        }
        return recorded;
    }


    // --------------------------------------------------------------------------------


    /// Thrown by a use of a slot that has been retired. The slot map then gives the caller a new slot.
    static class SlotRetiredException extends RuntimeException {

        SlotRetiredException() {
            super(null, null, false, false);
        }
    }


    // --------------------------------------------------------------------------------


    /// The state of a shard on this node (D2).
    enum State {
        /// No writer. A use opens one.
        CLOSED,
        /// A writer is being opened. Uses wait for it.
        OPENING,
        /// The writer is open, and uses go ahead.
        OPEN,
        /// The writer is closing, or its close has still to be recorded. Uses are refused as busy.
        CLOSING,
        /// The shard is corrupt and is never opened again.
        BROKEN
    }


    // --------------------------------------------------------------------------------


    /// What a slot needs done to open and close a shard's writer.
    interface WriterLifecycle {

        /// Opens a writer for the shard, recording it as open.
        ///
        /// @param indexShardId The id of the shard.
        /// @return The writer, and whether it holds the shard's lease.
        OpenedWriter open(long indexShardId);

        /// Closes the writer itself. The close is recorded afterwards by
        /// [#recordClose(IndexShardWriter, boolean)].
        ///
        /// @param writer The writer to close.
        /// @param leased True if the writer held the shard's lease.
        void close(IndexShardWriter writer, boolean leased);

        /// Records that the writer has closed, and what it had made safe, giving up its lease if it held one.
        ///
        /// @param writer The closed writer.
        /// @param leased True if the writer held the shard's lease.
        /// @return False if it could not be recorded for now, e.g. as the database could not be reached.
        boolean recordClose(IndexShardWriter writer, boolean leased);
    }


    // --------------------------------------------------------------------------------


    /// A writer just opened for a shard.
    ///
    /// @param writer The writer.
    /// @param leased True if it holds the shard's lease, as the shard is on a shared volume.
    record OpenedWriter(IndexShardWriter writer, boolean leased) {

    }
}
