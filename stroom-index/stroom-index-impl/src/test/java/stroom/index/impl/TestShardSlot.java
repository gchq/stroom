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

import stroom.index.impl.ShardSlot.OpenResult;
import stroom.index.impl.ShardSlot.Operation;
import stroom.index.impl.ShardSlot.Record;
import stroom.index.impl.ShardSlot.SlotRetiredException;
import stroom.index.impl.ShardSlot.State;
import stroom.index.impl.WriterFaults.Op;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// The slot's states, operations and records (D2, D4), with each cell of the request table.
@Timeout(60)
class TestShardSlot {

    private static final long SHARD_ID = 42;
    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final IndexShard SHARD = IndexShard.builder()
            .id(SHARD_ID)
            .volume(ShardNodes.sharedVolume(1))
            .build();

    private final AtomicLong nowMs = new AtomicLong(1_000_000);
    private final FaultyLuceneProvider lucene = new FaultyLuceneProvider(Mockito.mock(IndexShardDao.class));
    private TestOperations operations;
    private ShardSlot slot;

    @BeforeEach
    void setUp() {
        operations = new TestOperations();
        slot = new ShardSlot(SHARD_ID, operations, nowMs::get);
    }

    @AfterEach
    void tearDown() {
        lucene.clear();
        operations.release();
    }

    // CLOSED, nothing running.

    @Test
    void testClosed_useAsksForOpenAndAnswersBusy() {
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);

        awaitState(State.OPEN);
        assertThat(operations.opens.get()).isOne();
        assertThat(slot.use(Function.identity())).isSameAs(writer(0));
    }

    @Test
    void testClosed_flushSucceedsWithNothingToCommit() {
        assertThat(slot.requestFlush()).isCompletedWithValue(true);
        assertThat(operations.opens.get()).isZero();
    }

    @Test
    void testClosed_closeDoesNothing() {
        assertThat(slot.requestClose()).isCompletedWithValue(true);
        assertThat(operations.closes).isEmpty();
    }

    @Test
    void testClosed_pruneRunsOnAThreadOfItsOwn() {
        final AtomicReference<Thread> prunedOn = new AtomicReference<>();
        assertThat(slot.requestPrune(() -> {
            prunedOn.set(Thread.currentThread());
            return null;
        })).isTrue();

        awaitIdle();
        assertThat(prunedOn.get()).isNotNull().isNotSameAs(Thread.currentThread());
    }

    // An open running.

    @Test
    void testOpenRunning_useIsBusy() {
        final CountDownLatch gate = operations.holdOpen();
        startOpen();

        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        gate.countDown();
        awaitState(State.OPEN);
        assertThat(operations.opens.get()).isOne();
    }

    @Test
    void testOpenRunning_flushSucceedsAtOnce() {
        final CountDownLatch gate = operations.holdOpen();
        startOpen();

        assertThat(slot.requestFlush()).isCompletedWithValue(true);
        gate.countDown();
    }

    @Test
    void testOpenRunning_closeWaitsAndClosesWhatOpens() throws Exception {
        final CountDownLatch gate = operations.holdOpen();
        startOpen();

        final CompletableFuture<Boolean> close = slot.requestClose();
        assertThat(close).isNotDone();
        assertThat(slot.getWaiting()).isEqualTo(Operation.CLOSE);
        gate.countDown();

        assertThat(close.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        assertThat(operations.closes).hasSize(1);
    }

    @Test
    void testOpenRunning_closeOfAFailedOpenHasNothingToClose() throws Exception {
        final CountDownLatch gate = operations.holdOpen();
        operations.openResults.add(() -> OpenResult.failed(new IndexException("no disk"), null, null));
        startOpen();

        final CompletableFuture<Boolean> close = slot.requestClose();
        gate.countDown();

        assertThat(close.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(operations.closes).isEmpty();
    }

    @Test
    void testOpenRunning_pruneDoesNothing() {
        final CountDownLatch gate = operations.holdOpen();
        startOpen();

        assertThat(slot.requestPrune(() -> null)).isFalse();
        gate.countDown();
    }

    // OPEN, nothing running.

    @Test
    void testOpen_useGoesAheadAndCountsAsAWrite() {
        openSlot();
        nowMs.addAndGet(5_000);

        slot.use(Function.identity());

        assertThat(slot.getLastUsedMs()).isEqualTo(nowMs.get());
    }

    @Test
    void testOpen_flushRunsAlongsideUses() throws Exception {
        openSlot();
        slot.use(writer -> {
            writer.addDocument(ShardNodes.document());
            return null;
        });
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();

        final CompletableFuture<Boolean> flushed = slot.requestFlush();
        flush.awaitInFlight(1);
        assertThat(slot.getRunning()).isEqualTo(Operation.FLUSH);
        // A flush never makes the slot busy.
        slot.use(Function.identity());

        flush.release();
        assertThat(flushed.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(lucene.committedCount(SHARD_ID)).isOne();
    }

    @Test
    void testOpen_closeCommitsAndRecords() throws Exception {
        openSlot();
        slot.use(writer -> {
            writer.addDocument(ShardNodes.document());
            return null;
        });

        assertThat(slot.requestClose().get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        assertThat(lucene.committedCount(SHARD_ID)).isOne();
        assertThat(operations.records).containsExactly("the close");
    }

    @Test
    void testOpen_pruneDoesNothing() {
        openSlot();

        assertThat(slot.requestPrune(() -> null)).isFalse();
    }

    // OPEN, a flush running.

    @Test
    void testFlushRunning_oneMoreFlushWaits() throws Exception {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        final CompletableFuture<Boolean> first = slot.requestFlush();
        flush.awaitInFlight(1);

        final CompletableFuture<Boolean> second = slot.requestFlush();
        final CompletableFuture<Boolean> third = slot.requestFlush();

        assertThat(third).isSameAs(second);
        assertThat(slot.getWaiting()).isEqualTo(Operation.FLUSH);
        flush.release();
        assertThat(first.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(second.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(flush.getCalls()).isEqualTo(2);
    }

    @Test
    void testFlushRunning_closeTakesThePlaceOfAWaitingFlush() throws Exception {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);
        final CompletableFuture<Boolean> waitingFlush = slot.requestFlush();

        final CompletableFuture<Boolean> close = slot.requestClose();

        assertThat(close).isSameAs(waitingFlush);
        assertThat(slot.getWaiting()).isEqualTo(Operation.CLOSE);
        // A close waiting makes the slot busy.
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        flush.release();
        assertThat(close.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(flush.getCalls()).isOne();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testFlushRunning_pruneDoesNothing() {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);

        assertThat(slot.requestPrune(() -> null)).isFalse();
    }

    // A close running or waiting.

    @Test
    void testCloseRunning_useIsBusyAndFlushWaitsForTheClose() throws Exception {
        openSlot();
        final Fault close = lucene.shard(SHARD_ID).get(Op.CLOSE);
        close.hang();
        final CompletableFuture<Boolean> closing = slot.requestClose();
        close.awaitInFlight(1);

        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        assertThat(slot.requestFlush()).isSameAs(closing);
        assertThat(slot.requestClose()).isSameAs(closing);
        assertThat(slot.requestPrune(() -> null)).isFalse();
        // A search does not read a writer that is closing.
        assertThat(slot.writerForSearch()).isEmpty();

        close.release();
        assertThat(closing.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void testCloseRunning_waitsForUsesUnderWay() throws Exception {
        openSlot();
        final CountDownLatch inUse = new CountDownLatch(1);
        final CountDownLatch endUse = new CountDownLatch(1);
        final CompletableFuture<Void> use = CompletableFuture.runAsync(() -> slot.use(writer -> {
            inUse.countDown();
            await(endUse);
            return null;
        }));
        await(inUse);

        final CompletableFuture<Boolean> close = slot.requestClose();
        Thread.sleep(100);
        assertThat(close).isNotDone();
        assertThat(operations.closes).isEmpty();

        endUse.countDown();
        use.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        assertThat(close.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void testFailedClose_rollsBackAndIsRecorded() throws Exception {
        openSlot();
        slot.use(writer -> {
            writer.addDocument(ShardNodes.document());
            return null;
        });
        lucene.shard(SHARD_ID).get(Op.CLOSE).fail(() -> new IllegalStateException("No space left on device"));

        // Not committed, as it rolled back.
        assertThat(slot.requestClose().get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();

        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        assertThat(lucene.committedCount(SHARD_ID)).isZero();
        assertThat(operations.records).containsExactly("the close");
    }

    // A prune running.

    @Test
    void testPruneRunning_otherRequests() throws Exception {
        final CountDownLatch inPrune = new CountDownLatch(1);
        final CountDownLatch endPrune = new CountDownLatch(1);
        assertThat(slot.requestPrune(() -> {
            inPrune.countDown();
            await(endPrune);
            return null;
        })).isTrue();
        await(inPrune);

        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        assertThat(slot.requestFlush()).isCompletedWithValue(true);
        assertThat(slot.requestClose()).isCompletedWithValue(true);
        assertThat(slot.requestPrune(() -> null)).isFalse();
        assertThat(slot.hasWriter()).isTrue();

        endPrune.countDown();
        awaitIdle();
        assertThat(operations.opens.get()).isZero();
    }

    @Test
    void testPrune_itsRecordIsWrittenByTheSlotOnThePrunesThread() {
        final AtomicReference<Thread> prunedOn = new AtomicReference<>();
        final AtomicReference<Thread> recordedOn = new AtomicReference<>();
        assertThat(slot.requestPrune(() -> {
            prunedOn.set(Thread.currentThread());
            return new Record("the end of a prune", () -> recordedOn.set(Thread.currentThread()));
        })).isTrue();

        awaitIdle();
        assertThat(recordedOn.get()).isNotNull().isSameAs(prunedOn.get());
    }

    @Test
    void testPrune_failsWithAnError_slotIsFreeAgain() {
        assertThat(slot.requestPrune(() -> {
            throw new OutOfMemoryError("pruning");
        })).isTrue();

        awaitIdle();
        assertThat(slot.requestPrune(() -> null)).isTrue();
        awaitIdle();
    }

    @Test
    void testPrune_retiredSlot_isNotStarted() {
        assertThat(slot.retire()).isTrue();

        assertThat(slot.requestPrune(() -> {
            throw new AssertionError("Not pruned");
        })).isFalse();
    }

    // A record running.

    @Test
    void testRecordRunning_otherRequests() {
        final CountDownLatch gate = operations.holdRecords();
        openSlot();
        final CompletableFuture<Boolean> close = slot.requestClose();
        awaitRunning(Operation.RECORD);

        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        // The close is still to be recorded, so a flush and another close wait for it.
        assertThat(slot.requestFlush()).isSameAs(close);
        assertThat(slot.requestClose()).isSameAs(close);
        assertThat(slot.requestPrune(() -> null)).isFalse();
        // The writer's files are no longer used.
        assertThat(slot.hasWriter()).isFalse();
        assertThat(slot.hasRecord()).isTrue();

        gate.countDown();
        awaitIdle();
        assertThat(close).isCompletedWithValue(true);
    }

    @Test
    void testRecordOfAFailedOpen_flushAndCloseHaveNothingToDo() {
        final CountDownLatch gate = operations.holdRecords();
        operations.openResults.add(() -> OpenResult.failed(new IndexException("no disk"),
                operations.record("the undoing of the open"), null));
        startOpen();
        awaitRunning(Operation.RECORD);

        assertThat(slot.requestFlush()).isCompletedWithValue(true);
        assertThat(slot.requestClose()).isCompletedWithValue(true);
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);

        gate.countDown();
        awaitIdle();
        assertThat(operations.records).containsExactly("the undoing of the open");
    }

    // Offers.

    @Test
    void testOffer_droppedIfUsedBeforeItRuns() throws Exception {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);
        final long lastUsedMs = slot.getLastUsedMs();
        final CompletableFuture<Boolean> offer = slot.offerClose(lastUsedMs);

        // An offer doesn't make the slot busy.
        nowMs.addAndGet(1_000);
        slot.use(Function.identity());

        flush.release();
        // A flush takes its place, so its caller still gets a commit.
        assertThat(offer.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(slot.getState()).isEqualTo(State.OPEN);
        assertThat(flush.getCalls()).isEqualTo(2);
    }

    @Test
    void testOffer_flushJoinedItThenItWasDropped_flushRunsInItsPlace() throws Exception {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);
        // A use under way, so the offer below is not dropped as it is made.
        final CountDownLatch inUse = new CountDownLatch(1);
        final CountDownLatch endUse = new CountDownLatch(1);
        final CompletableFuture<Void> use = CompletableFuture.runAsync(() -> slot.use(writer -> {
            inUse.countDown();
            await(endUse);
            return null;
        }));
        await(inUse);
        final CompletableFuture<Boolean> offer = slot.offerClose(slot.getLastUsedMs());
        final CompletableFuture<Boolean> flushed = slot.requestFlush();
        nowMs.addAndGet(1_000);
        endUse.countDown();
        use.join();

        flush.release();

        // The offer no longer applies, as the slot was used since, so the flush that joined it commits.
        assertThat(flushed).isSameAs(offer);
        assertThat(flushed.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(flush.getCalls()).isEqualTo(2);
        assertThat(slot.getState()).isEqualTo(State.OPEN);
    }

    @Test
    void testOffer_flushJoinedItThenItWasDroppedAwaitingItsPermit_flushRunsInItsPlace() {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);
        // The flush under way keeps the permit it has, and the offer behind it finds none free.
        operations.commitPermits = takenPermits(1);
        final CompletableFuture<Boolean> offer = slot.offerClose(slot.getLastUsedMs());
        final CompletableFuture<Boolean> flushed = slot.requestFlush();
        assertThat(flushed).isSameAs(offer);

        flush.release();
        // The offer still applies, so it starts, and waits for its permit.
        waitFor(() -> slot.getRunning() == Operation.CLOSE && slot.getPermitWaitSinceMs() != null);
        // A use drops it, and the flush that joined it runs in its place.
        slot.use(Function.identity());
        operations.commitPermits.release();

        assertThat(flushed).succeedsWithin(WAIT).isEqualTo(true);
        assertThat(flush.getCalls()).isEqualTo(2);
        assertThat(slot.getState()).isEqualTo(State.OPEN);
        waitFor(() -> operations.commitPermits.getFree() == 1);
    }

    @Test
    void testOffer_closesAnIdleWriter() throws Exception {
        openSlot();

        assertThat(slot.offerClose(slot.getLastUsedMs()).get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testOffer_writerUsedSinceItWasJudgedIdle_leftOpen() throws Exception {
        openSlot();
        final long lastUsedMs = slot.getLastUsedMs();
        nowMs.addAndGet(1_000);
        slot.use(Function.identity());

        assertThat(slot.offerClose(lastUsedMs).get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();

        assertThat(slot.getState()).isEqualTo(State.OPEN);
    }

    @Test
    void testCloseIfCurrent_otherWriterLeftOpen() throws Exception {
        openSlot();
        final IndexShardWriter first = slot.use(Function.identity());
        slot.requestClose().get(WAIT.toSeconds(), TimeUnit.SECONDS);
        openSlot();

        assertThat(slot.requestCloseIfCurrent(first).get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();

        assertThat(slot.getState()).isEqualTo(State.OPEN);
    }

    @Test
    void testConditionalCloseWaiting_closeThatMustHappenTakesItsPlace() throws Exception {
        final CountDownLatch gate = operations.holdOpen();
        startOpen();
        // E.g. a close for a lost lease that the writer being opened claims again, then the shard is deleted.
        final CompletableFuture<Boolean> lostLease = slot.requestRollbackUnless(() -> true);

        final CompletableFuture<Boolean> delete = slot.requestClose();

        assertThat(delete).isSameAs(lostLease);
        gate.countDown();
        // Still a rollback, which commits nothing, but no longer one the writer's claim can keep.
        assertThat(delete.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testRollbackUnless_keptWriterLeftOpen() throws Exception {
        openSlot();

        assertThat(slot.requestRollbackUnless(() -> true).get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();

        assertThat(slot.getState()).isEqualTo(State.OPEN);
    }

    // The last open.

    @Test
    void testFailedOpen_givenToUsesForASecond() {
        final IndexException noDisk = new IndexException("no disk");
        operations.openResults.add(() -> OpenResult.failed(noDisk, null, null));
        startOpen();
        awaitIdle();

        // A volume that fails is tried once a second, not on every retry.
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> slot.use(Function.identity())).isSameAs(noDisk);
        }
        assertThat(operations.opens.get()).isOne();

        nowMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        awaitState(State.OPEN);
        assertThat(operations.opens.get()).isEqualTo(2);
    }

    @Test
    void testCorruptAtOpen_busyThenOpenedOnceMoreBeforeItIsMarked() {
        final ShardCorruptException corrupt = new ShardCorruptException("checksum failed");
        operations.openResults.add(() -> OpenResult.failed(corrupt,
                operations.record("the undoing of the open"), operations.record("the marking as corrupt")));
        operations.openResults.add(() -> OpenResult.failed(corrupt,
                operations.record("the undoing of the open"), operations.record("the marking as corrupt")));
        startOpen();
        awaitIdle();

        // The first answers busy, and the slot is kept for the second.
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        assertThat(slot.retire()).isFalse();
        assertThat(operations.records).containsExactly("the undoing of the open");

        nowMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        awaitIdle();

        assertThat(operations.records).containsExactly("the undoing of the open", "the marking as corrupt");
        assertThatThrownBy(() -> slot.use(Function.identity())).isSameAs(corrupt);
        assertThat(slot.retire()).isTrue();
    }

    @Test
    void testCorruptOnlyAtTheFirstOpen_openedAndNotMarked() {
        operations.openResults.add(() -> OpenResult.failed(new ShardCorruptException("read failed"),
                null, operations.record("the marking as corrupt")));
        startOpen();
        awaitIdle();
        nowMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());

        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);

        awaitState(State.OPEN);
        assertThat(operations.records).isEmpty();
    }

    @Test
    void testErrorDuringOpen_failsTheOpenAndItsUndoIsWritten() {
        final OutOfMemoryError error = new OutOfMemoryError("Java heap space");
        operations.openResults.add(() -> OpenResult.failed(error, operations.record("the undoing of the open"),
                null));
        startOpen();
        awaitIdle();

        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        assertThat(operations.records).containsExactly("the undoing of the open");
        assertThatThrownBy(() -> slot.use(Function.identity()))
                .isInstanceOf(IndexException.class)
                .hasCause(error);
    }

    @Test
    void testOpenThatThrows_leavesTheSlotUsable() {
        operations.openResults.add(() -> {
            throw new StackOverflowError();
        });
        startOpen();
        awaitIdle();

        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        nowMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        awaitState(State.OPEN);
    }

    // Records.

    @Test
    void testRecord_triedAgainUntilTheDatabaseAnswers() {
        operations.recordFailures.add(FaultyIndexShardDao.connectionLost());
        operations.recordFailures.add(FaultyIndexShardDao.lockWaitTimeout());
        openSlot();

        slot.requestClose();

        awaitIdle();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        assertThat(operations.recordTries.get()).isEqualTo(3);
    }

    @Test
    void testRecord_noAnswerStormMakesNothingReplaceable() {
        for (int i = 0; i < 100; i++) {
            operations.recordFailures.add(i % 2 == 0
                    ? FaultyIndexShardDao.lockWaitTimeout()
                    : FaultyIndexShardDao.deadlock());
        }
        openSlot();

        slot.requestClose();

        awaitIdle();
        assertThat(operations.recordTries.get()).isEqualTo(101);
        assertThat(slot.isReplaceable(System.nanoTime(), Duration.ofSeconds(30), Duration.ofMinutes(10))).isFalse();
    }

    @Test
    void testRecord_tenAnsweredErrorsInARow_replaceableAndGoesOn() {
        for (int i = 0; i < ShardSlot.ANSWERED_ERRORS_TO_REPLACE; i++) {
            operations.recordFailures.add(FaultyIndexShardDao.answeredError());
        }
        openSlot();

        slot.requestClose();

        waitFor(() -> slot.isReplaceable(System.nanoTime(), Duration.ofSeconds(30), Duration.ofMinutes(10)));
        assertThat(slot.getRunning()).isEqualTo(Operation.RECORD);
        // It goes on, once a minute, until it succeeds.
        slot.retryRecordNow();
        awaitIdle();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        assertThat(slot.isReplaceable(System.nanoTime(), Duration.ofSeconds(30), Duration.ofMinutes(10))).isFalse();
    }

    @Test
    void testRecord_abandonedAtShutdown() {
        final CountDownLatch gate = operations.holdRecords();
        gate.countDown();
        for (int i = 0; i < 1_000; i++) {
            operations.recordFailures.add(FaultyIndexShardDao.connectionLost());
        }
        operations.setRecordWaits(Duration.ofMinutes(1), Duration.ofMinutes(1));
        openSlot();
        final CompletableFuture<Boolean> close = slot.requestClose();
        awaitRunning(Operation.RECORD);

        slot.abandonRecord();

        // Its thread ends, with the slot left as it is, to be reset at the next start.
        waitFor(() -> operations.runningThreads.get() == 0);
        assertThat(slot.hasRecord()).isTrue();
        // A caller waiting for the close is told it did not commit, rather than wait for good.
        assertThat(close).isCompletedWithValue(false);
    }

    @Test
    void testCloseQueuedBehindAFlush_seenAsAboutToFreeTheWriter() throws Exception {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        final CompletableFuture<Boolean> flushed = slot.requestFlush();
        flush.awaitInFlight(1);

        // An offer may be dropped, so it is not counted.
        slot.offerClose(slot.getLastUsedMs());
        assertThat(slot.isCloseQueued()).isFalse();
        final CompletableFuture<Boolean> closed = slot.requestClose();
        assertThat(slot.isCloseQueued()).isTrue();

        flush.release();
        assertThat(flushed.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(closed.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(slot.isCloseQueued()).isFalse();
    }

    // Busy, hung and replaceable.

    @Test
    void testHung_fileCallInFlightPastItsLimit() {
        openSlot();
        final Fault add = lucene.shard(SHARD_ID).get(Op.ADD);
        add.hang();
        final CompletableFuture<Void> use = CompletableFuture.runAsync(() -> slot.use(writer -> {
            writer.addDocument(ShardNodes.document());
            return null;
        }));
        add.awaitInFlight(1);

        final long nowNanos = System.nanoTime();
        assertThat(slot.isHung(nowNanos, Duration.ofMinutes(1), Duration.ofMinutes(1))).isFalse();
        assertThat(slot.isHung(nowNanos + Duration.ofMinutes(2).toNanos(), Duration.ofMinutes(1),
                Duration.ofHours(1))).isTrue();
        assertThat(slot.isReplaceable(nowNanos + Duration.ofMinutes(2).toNanos(), Duration.ofMinutes(1),
                Duration.ofHours(1))).isTrue();

        add.release();
        use.join();
    }

    @Test
    void testHung_anOpensFileCallsCount_beforeTheSlotHasAWriter() {
        final Fault open = lucene.shard(SHARD_ID).get(Op.OPEN);
        open.hang();
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
        open.awaitInFlight(1);

        final long laterNanos = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        assertThat(slot.isHung(laterNanos, Duration.ofMinutes(1), Duration.ofHours(1))).isTrue();

        open.release();
        awaitState(State.OPEN);
        assertThat(slot.isHung(laterNanos, Duration.ofMinutes(1), Duration.ofHours(1))).isFalse();
    }

    @Test
    void testHung_aCloseQueuedBehindAHungFlushIsPartOfTheHang() {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);
        final CompletableFuture<Boolean> close = slot.requestClose();

        assertThat(slot.getWaiting()).isEqualTo(Operation.CLOSE);
        final long laterNanos = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        assertThat(slot.isHung(laterNanos, Duration.ofMinutes(1), Duration.ofMinutes(1))).isTrue();
        assertThat(slot.getOldestFileCall().sync()).isTrue();

        flush.release();
        assertThat(close).succeedsWithin(WAIT);
    }

    @Test
    void testHung_syncHasTheLongerLimit() {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);

        final long laterNanos = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        // A slow commit within flushTimeout is not hung.
        assertThat(slot.isHung(laterNanos, Duration.ofMinutes(1), Duration.ofMinutes(10))).isFalse();
        assertThat(slot.isHung(laterNanos, Duration.ofMinutes(1), Duration.ofMinutes(1))).isTrue();

        flush.release();
    }

    // Permits.

    @Test
    void testOpen_waitsForAWriterPermit_isNeverHung_andStartsWhenOneIsReleased() {
        operations.writerPermits = takenPermits(1);

        startOpen();

        assertThat(slot.isOpenAwaitingPermit()).isTrue();
        assertThat(slot.getPermitWaitSinceMs()).isEqualTo(nowMs.get());
        assertThat(operations.writerPermitWaits).hasValue(1);
        assertThat(operations.opens).hasValue(0);
        // A wait for a permit is never hung, however long.
        assertThat(slot.isHung(System.nanoTime() + Duration.ofDays(1).toNanos(), Duration.ofSeconds(1),
                Duration.ofSeconds(1))).isFalse();
        assertThatThrownBy(() -> slot.use(Function.identity()))
                .isInstanceOf(ShardBusyException.class)
                .hasMessageContaining("writer permit")
                .satisfies(e -> assertThat(((ShardBusyException) e).isAwaitingPermit()).isTrue());

        operations.writerPermits.release();
        awaitState(State.OPEN);
        assertThat(slot.getPermitWaitSinceMs()).isNull();
        // Held by the open writer.
        assertThat(operations.writerPermits.getFree()).isZero();
    }

    @Test
    void testWriterPermit_heldUntilTheCloseIsRecorded() {
        operations.writerPermits = new Permits(1);
        openSlot();
        assertThat(operations.writerPermits.getFree()).isZero();
        final CountDownLatch records = operations.holdRecords();

        final CompletableFuture<Boolean> close = slot.requestClose();
        awaitRunning(Operation.RECORD);
        assertThat(operations.writerPermits.getFree()).isZero();
        records.countDown();

        assertThat(close).succeedsWithin(WAIT).isEqualTo(true);
        waitFor(() -> operations.writerPermits.getFree() == 1);
    }

    @Test
    void testWriterPermit_givenBackWhenTheOpenFails() {
        operations.writerPermits = new Permits(1);
        operations.openResults.add(() -> OpenResult.failed(new IndexException("disk failing"), null, null));

        startOpen();

        awaitIdle();
        waitFor(() -> operations.writerPermits.getFree() == 1);
    }

    @Test
    void testCloseOfAnOpenWaitingForAPermit_nothingIsOpened_andThePermitIsPassedOn() {
        operations.writerPermits = takenPermits(1);
        startOpen();

        assertThat(slot.requestClose()).isCompletedWithValue(true);
        assertThat(slot.getRunning()).isNull();

        // Given to the dropped open, which gives it straight back.
        operations.writerPermits.release();
        waitFor(() -> operations.writerPermits.getFree() == 1);
        assertThat(operations.opens).hasValue(0);
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testConditionalCloseOfAnOpenWaitingForAPermit_openGoesOn() {
        operations.writerPermits = takenPermits(1);
        startOpen();

        // E.g. a late close of a writer closed before this open was asked for, or one that its keep says to
        // leave, which must not cancel the open.
        assertThat(slot.requestCloseIfCurrent(Mockito.mock(IndexShardWriter.class))).isCompletedWithValue(false);
        assertThat(slot.requestRollbackUnless(() -> true)).isCompletedWithValue(false);
        assertThat(slot.getRunning()).isEqualTo(Operation.OPEN);

        operations.writerPermits.release();
        awaitState(State.OPEN);
        assertThat(operations.opens).hasValue(1);
    }

    @Test
    void testUnwantedOpen_droppedOnlyOnceNoUseHasAskedForItWithinTheWait() {
        operations.writerPermits = takenPermits(1);
        startOpen();
        nowMs.addAndGet(Duration.ofSeconds(20).toMillis());
        // Asked for again by a use, which answers busy.
        startOpen();

        assertThat(slot.dropUnwantedOpen(nowMs.get() + Duration.ofSeconds(30).toMillis(),
                Duration.ofSeconds(30))).isFalse();
        assertThat(slot.dropUnwantedOpen(nowMs.get() + Duration.ofSeconds(30).toMillis() + 1,
                Duration.ofSeconds(30))).isTrue();

        assertThat(slot.getRunning()).isNull();
        operations.writerPermits.release();
        waitFor(() -> operations.writerPermits.getFree() == 1);
        assertThat(operations.opens).hasValue(0);
    }

    @Test
    void testCloseWaitingForACommitPermit_useIsBusyAwaitingAPermit() {
        openSlot();
        operations.commitPermits = takenPermits(1);
        final CompletableFuture<Boolean> close = slot.requestClose();

        // So that a document waits up to flushTimeout for it, as other closes on its volume go first.
        assertThatThrownBy(() -> slot.use(Function.identity()))
                .isInstanceOf(ShardBusyException.class)
                .satisfies(e -> assertThat(((ShardBusyException) e).isAwaitingPermit()).isTrue());

        operations.commitPermits.release();
        assertThat(close).succeedsWithin(WAIT).isEqualTo(true);
    }

    @Test
    void testFacts_stateDocumentCountAndReplaceable() {
        assertThat(slot.getFacts(System.nanoTime(), Duration.ofSeconds(1), Duration.ofSeconds(1)))
                .isEqualTo(new SlotFacts(State.CLOSED, null, false));
        openSlot();
        slot.use(writer -> {
            writer.addDocument(ShardNodes.document());
            return null;
        });

        // The writer's own count, which the database only has once it commits.
        final SlotFacts facts = slot.getFacts(System.nanoTime(), Duration.ofSeconds(1), Duration.ofSeconds(1));
        assertThat(facts.state()).isEqualTo(State.OPEN);
        assertThat(facts.documentCount()).isOne();
        assertThat(facts.replaceable()).isFalse();
    }

    @Test
    void testFlushWaitingForACommitPermit_closeTakesItsPlace_committingOnce() {
        openSlot();
        operations.commitPermits = takenPermits(1);
        final CompletableFuture<Boolean> flush = slot.requestFlush();
        assertThat(slot.getPermitWaitSinceMs()).isNotNull();
        // A flush waiting for its permit makes no use busy.
        slot.use(Function.identity());
        final CompletableFuture<Boolean> close = slot.requestClose();

        operations.commitPermits.release();

        assertThat(close).succeedsWithin(WAIT).isEqualTo(true);
        assertThat(flush).succeedsWithin(WAIT).isEqualTo(true);
        assertThat(lucene.shard(SHARD_ID).get(Op.FLUSH).getCalls()).isZero();
        assertThat(operations.rollbacks).containsExactly(false);
        waitFor(() -> operations.commitPermits.getFree() == 1);
    }

    @Test
    void testRollbackWhileAFlushWaitsForACommitPermit_startsAtOnce() {
        openSlot();
        operations.commitPermits = takenPermits(1);
        final CompletableFuture<Boolean> flush = slot.requestFlush();

        final CompletableFuture<Boolean> rollback = slot.requestRollback();

        assertThat(rollback).succeedsWithin(WAIT).isEqualTo(false);
        // The flush's callers get the rollback's result.
        assertThat(flush).succeedsWithin(WAIT).isEqualTo(false);
        assertThat(operations.rollbacks).containsExactly(true);
        operations.commitPermits.release();
        waitFor(() -> operations.commitPermits.getFree() == 1);
    }

    @Test
    void testRollbackWhileACloseWaitsForACommitPermit_takesItsPlaceAtOnce() {
        openSlot();
        operations.commitPermits = takenPermits(1);
        final CompletableFuture<Boolean> close = slot.requestClose();

        final CompletableFuture<Boolean> rollback = slot.requestRollback();

        assertThat(rollback).isSameAs(close);
        assertThat(rollback).succeedsWithin(WAIT).isEqualTo(false);
        assertThat(operations.rollbacks).containsExactly(true);
        operations.commitPermits.release();
        waitFor(() -> operations.commitPermits.getFree() == 1);
    }

    @Test
    void testRollbackWhileAFlushWaitsForACommitPermitWithACloseBehindIt_startsAtOnce() {
        openSlot();
        operations.commitPermits = takenPermits(1);
        final CompletableFuture<Boolean> flush = slot.requestFlush();
        final CompletableFuture<Boolean> close = slot.requestClose();

        final CompletableFuture<Boolean> rollback = slot.requestRollback();

        assertThat(rollback).isSameAs(close);
        assertThat(rollback).succeedsWithin(WAIT).isEqualTo(false);
        assertThat(flush).succeedsWithin(WAIT).isEqualTo(false);
        assertThat(operations.rollbacks).containsExactly(true);
        operations.commitPermits.release();
        waitFor(() -> operations.commitPermits.getFree() == 1);
    }

    @Test
    void testCloseOfAReplacedWriter_leavesAnOfferWaitingForItsPermitAsItIs() {
        openSlot();
        operations.commitPermits = takenPermits(1);
        slot.offerClose(slot.getLastUsedMs());
        final IndexShardWriter other = Mockito.mock(IndexShardWriter.class);

        slot.requestCloseIfCurrent(other);

        // Still an offer, so a use drops it.
        slot.use(Function.identity());
        operations.commitPermits.release();
        waitFor(() -> operations.commitPermits.getFree() == 1);
        assertThat(operations.closes).isEmpty();
    }

    @Test
    void testOffer_leavesAnOpenWaitingForAPermit() {
        operations.writerPermits = takenPermits(1);
        startOpen();

        assertThat(slot.offerClose(slot.getLastUsedMs())).isCompletedWithValue(false);

        assertThat(slot.isOpenAwaitingPermit()).isTrue();
        operations.writerPermits.release();
        awaitState(State.OPEN);
    }

    @Test
    void testOfferWaitingForACommitPermit_droppedByAUse() {
        openSlot();
        operations.commitPermits = takenPermits(1);
        final CompletableFuture<Boolean> offer = slot.offerClose(slot.getLastUsedMs());
        assertThat(slot.getPermitWaitSinceMs()).isNotNull();

        slot.use(Function.identity());

        assertThat(offer).isCompletedWithValue(false);
        assertThat(slot.getRunning()).isNull();
        operations.commitPermits.release();
        waitFor(() -> operations.commitPermits.getFree() == 1);
        assertThat(slot.getState()).isEqualTo(State.OPEN);
        assertThat(operations.closes).isEmpty();
    }

    @Test
    void testOfferWaitingForACommitPermit_flushAskedMeanwhileRunsIfItIsDropped() {
        openSlot();
        operations.commitPermits = takenPermits(1);
        slot.offerClose(slot.getLastUsedMs());
        final CompletableFuture<Boolean> flush = slot.requestFlush();

        slot.use(Function.identity());
        operations.commitPermits.release();

        assertThat(flush).succeedsWithin(WAIT).isEqualTo(true);
        assertThat(slot.getState()).isEqualTo(State.OPEN);
    }

    @Test
    void testUntrustedLease_useIsANodeError() {
        openSlot();
        operations.leaseUntrusted.set(true);

        assertThatThrownBy(() -> slot.use(Function.identity()))
                .isInstanceOf(IndexException.class)
                .isNotInstanceOf(ShardBusyException.class)
                .hasMessageContaining("too old to trust");
    }

    // Purges.

    @Test
    void testPurgeDuringACommit_answersBusy() {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);
        final AtomicBoolean purged = new AtomicBoolean();

        assertThatThrownBy(() -> slot.use(writer -> {
            slot.purge(() -> purged.set(true));
            return null;
        })).isInstanceOf(ShardBusyException.class);

        assertThat(purged).isFalse();
        flush.release();
    }

    @Test
    void testCommit_waitsForAPurgeUnderWay() throws Exception {
        openSlot();
        final CountDownLatch inPurge = new CountDownLatch(1);
        final CountDownLatch endPurge = new CountDownLatch(1);
        final CompletableFuture<Void> purge = CompletableFuture.runAsync(() -> slot.use(writer -> {
            slot.purge(() -> {
                inPurge.countDown();
                await(endPurge);
            });
            return null;
        }));
        await(inPurge);
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);

        final CompletableFuture<Boolean> flushed = slot.requestFlush();
        assertThat(slot.getRunning()).isEqualTo(Operation.FLUSH);
        Thread.sleep(100);
        assertThat(flush.getCalls()).isZero();

        endPurge.countDown();
        purge.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        assertThat(flushed.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(flush.getCalls()).isOne();
    }

    // Flushes.

    @Test
    void testFlush_failureLeavesTheSlotOpen() throws Exception {
        openSlot();
        lucene.shard(SHARD_ID).get(Op.FLUSH).failNext(1, () -> new IllegalStateException("disk full"));

        assertThat(slot.requestFlush().get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();

        assertThat(slot.getState()).isEqualTo(State.OPEN);
        assertThat(slot.getRunning()).isNull();
    }

    @Test
    void testFlush_writerLeftUnusableIsClosed() throws Exception {
        openSlot();
        final FaultyShardWriter writer = writer(0);
        writer.setLeaseCheck("instance", () -> false);

        slot.requestFlush().get(WAIT.toSeconds(), TimeUnit.SECONDS);

        awaitState(State.CLOSED);
        assertThat(operations.closes).containsExactly(writer);
    }

    // Retiring.

    @Test
    void testRetire_onlyWhenClosedAndIdle() {
        openSlot();
        assertThat(slot.retire()).isFalse();
        slot.requestClose().join();

        assertThat(slot.retire()).isTrue();
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(SlotRetiredException.class);
    }

    // Kinds of close.

    @Test
    void testRollback_takesThePlaceOfAWaitingCommit() throws Exception {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);
        final CompletableFuture<Boolean> close = slot.requestClose();

        // E.g. the shard was deleted while its close waited.
        final CompletableFuture<Boolean> rollback = slot.requestRollback();

        assertThat(rollback).isSameAs(close);
        flush.release();
        assertThat(rollback.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();
        assertThat(operations.rollbacks).containsExactly(true);
        assertThat(writer(0).isRolledBack()).isTrue();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testRollback_waitingRollbackKeptWhenACommitIsAsked() throws Exception {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);
        final CompletableFuture<Boolean> rollback = slot.requestRollback();

        final CompletableFuture<Boolean> close = slot.requestClose();

        assertThat(close).isSameAs(rollback);
        flush.release();
        assertThat(close.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();
        assertThat(operations.rollbacks).containsExactly(true);
    }

    @Test
    void testRollback_discardsWhatWasNotCommittedAndIsRecorded() throws Exception {
        openSlot();
        slot.use(writer -> {
            writer.addDocument(ShardNodes.document());
            return null;
        });

        assertThat(slot.requestRollback().get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();

        assertThat(writer(0).getDocumentCount()).isZero();
        assertThat(operations.records).containsExactly("the close");
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testRollback_ofAClosedSlotHasNothingToDo() {
        assertThat(slot.requestRollback()).isCompletedWithValue(true);
        assertThat(operations.closes).isEmpty();
    }

    @Test
    void testUntrustedLease_offerDroppedAndOtherClosesRollBack() throws Exception {
        openSlot();
        operations.leaseUntrusted.set(true);

        // Its commit would be refused, so the writer is left as it is.
        assertThat(slot.offerClose(slot.getLastUsedMs()).get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();
        assertThat(slot.getState()).isEqualTo(State.OPEN);

        assertThat(slot.requestClose().get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();
        assertThat(operations.rollbacks).containsExactly(true);
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testStopping_usesRefused() {
        openSlot();
        operations.stopping.set(true);

        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(NodeStoppingException.class);
        assertThatThrownBy(() -> slot.useWithoutWriting(Function.identity()))
                .isInstanceOf(NodeStoppingException.class);
    }

    @Test
    void testStopping_closedSlotNotOpened() {
        operations.stopping.set(true);

        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(NodeStoppingException.class);
        assertThat(operations.opens.get()).isZero();
    }

    @Test
    void testUseWithoutWriting_doesNotCountAsAWrite() throws Exception {
        openSlot();
        final long lastUsedMs = slot.getLastUsedMs();
        nowMs.addAndGet(5_000);

        slot.useWithoutWriting(Function.identity());

        assertThat(slot.getLastUsedMs()).isEqualTo(lastUsedMs);
        // So a close offered afterwards still finds it idle.
        assertThat(slot.offerClose(lastUsedMs).get(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    // The second look.

    @Test
    void testCorruptFoundByTheWriter_secondLookFindsIt_marked() throws Exception {
        final FaultyShardWriter corrupt = corruptOnAdd(false);

        assertThat(slot.requestCloseIfCurrent(corrupt).get(WAIT.toSeconds(), TimeUnit.SECONDS)).isFalse();

        assertThat(operations.corruptReasons).containsExactly("checksum failed");
        assertThat(operations.records).containsExactly("the close, marking corrupt");
    }

    @Test
    void testCorruptFoundByTheWriter_secondLookClears_notMarkedAndKeptForAnHour() throws Exception {
        final FaultyShardWriter corrupt = corruptOnAdd(true);

        slot.requestCloseIfCurrent(corrupt).get(WAIT.toSeconds(), TimeUnit.SECONDS);

        assertThat(operations.corruptReasons).containsOnlyNulls();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        // Kept, so that a second clearance within the hour is seen.
        assertThat(slot.retire()).isFalse();
        nowMs.addAndGet(ShardSlot.CLEARANCE_KEPT.toMillis());
        assertThat(slot.retire()).isTrue();
    }

    @Test
    void testCorruptFoundByTheWriter_secondClearanceWithinTheHour_marked() throws Exception {
        slot.requestCloseIfCurrent(corruptOnAdd(true)).get(WAIT.toSeconds(), TimeUnit.SECONDS);
        nowMs.addAndGet(ShardSlot.CLEARANCE_KEPT.toMillis() - 1);

        slot.requestCloseIfCurrent(corruptOnAdd(true)).get(WAIT.toSeconds(), TimeUnit.SECONDS);

        assertThat(operations.corruptReasons).hasSize(2);
        assertThat(operations.corruptReasons.get(0)).isNull();
        assertThat(operations.corruptReasons.get(1)).contains("checksum failed");
    }

    @Test
    void testCorruptFoundByTheWriter_clearancesMoreThanAnHourApart_notMarked() throws Exception {
        slot.requestCloseIfCurrent(corruptOnAdd(true)).get(WAIT.toSeconds(), TimeUnit.SECONDS);
        nowMs.addAndGet(ShardSlot.CLEARANCE_KEPT.toMillis());

        slot.requestCloseIfCurrent(corruptOnAdd(true)).get(WAIT.toSeconds(), TimeUnit.SECONDS);

        assertThat(operations.corruptReasons).containsOnlyNulls();
    }

    @Test
    void testHung_fortySecondCommitIsNotHung() {
        openSlot();
        final Fault flush = lucene.shard(SHARD_ID).get(Op.FLUSH);
        flush.hang();
        slot.requestFlush();
        flush.awaitInFlight(1);

        // A flush alone, slow but within flushTimeout, is not hung, though longer than busyShardWait.
        final long laterNanos = System.nanoTime() + Duration.ofSeconds(40).toNanos();
        assertThat(slot.isHung(laterNanos, ActiveShards.DEFAULT_BUSY_SHARD_WAIT,
                IndexWriterConfig.DEFAULT_FLUSH_TIMEOUT.getDuration())).isFalse();
        assertThat(slot.isReplaceable(laterNanos, ActiveShards.DEFAULT_BUSY_SHARD_WAIT,
                IndexWriterConfig.DEFAULT_FLUSH_TIMEOUT.getDuration())).isFalse();

        flush.release();
    }

    // Opens the slot and has its writer find the shard corrupt as a document is added, as Lucene does.
    private FaultyShardWriter corruptOnAdd(final boolean secondLookClears) {
        openSlot();
        final FaultyShardWriter corrupt = (FaultyShardWriter) slot.use(Function.identity());
        corrupt.breakOnAddFailure(true);
        if (secondLookClears) {
            corrupt.secondLookClears();
        }
        lucene.shard(SHARD_ID).get(Op.ADD).failNext(1, () -> new IllegalStateException("checksum failed"));
        assertThatThrownBy(() -> slot.use(writer -> {
            writer.addDocument(ShardNodes.document());
            return null;
        })).hasMessage("checksum failed");
        assertThat(corrupt.getCorruptReason()).isEqualTo("checksum failed");
        return corrupt;
    }

    // Permits all of which are held elsewhere, so that the next asked for waits.
    private static Permits takenPermits(final int capacity) {
        final Permits permits = new Permits(capacity);
        for (int i = 0; i < capacity; i++) {
            assertThat(permits.acquireOrWait(() -> {
            })).isTrue();
        }
        return permits;
    }

    private void openSlot() {
        if (slot.getState() == State.CLOSED) {
            startOpen();
        }
        awaitState(State.OPEN);
        awaitIdle();
    }

    private void startOpen() {
        assertThatThrownBy(() -> slot.use(Function.identity())).isInstanceOf(ShardBusyException.class);
    }

    private FaultyShardWriter writer(final int index) {
        return lucene.writers(SHARD_ID).get(index);
    }

    private void awaitState(final State state) {
        waitFor(() -> slot.getState() == state && slot.getRunning() == null);
    }

    private void awaitRunning(final Operation operation) {
        waitFor(() -> slot.getRunning() == operation);
    }

    private void awaitIdle() {
        waitFor(() -> slot.getRunning() == null && slot.getWaiting() == null);
    }

    private static void waitFor(final BooleanSupplier condition) {
        final long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting");
            }
            Thread.onSpinWait();
            try {
                Thread.sleep(1);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    private static void await(final CountDownLatch latch) {
        try {
            if (!latch.await(WAIT.toSeconds(), TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting");
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }


    // --------------------------------------------------------------------------------


    // Opens faulty writers, records into a list, and runs each operation on a thread of its own, as the slot
    // map does.
    private final class TestOperations implements ShardSlot.Operations {

        private final AtomicInteger opens = new AtomicInteger();
        private final List<IndexShardWriter> closes = Collections.synchronizedList(new ArrayList<>());
        private final List<String> records = Collections.synchronizedList(new ArrayList<>());
        private final ConcurrentLinkedDeque<Supplier<OpenResult>> openResults = new ConcurrentLinkedDeque<>();
        private final ConcurrentLinkedDeque<RuntimeException> recordFailures = new ConcurrentLinkedDeque<>();
        private final AtomicInteger recordTries = new AtomicInteger();
        private final AtomicInteger runningThreads = new AtomicInteger();
        private final AtomicBoolean leaseUntrusted = new AtomicBoolean();
        private final AtomicBoolean stopping = new AtomicBoolean();
        private final List<Boolean> rollbacks = Collections.synchronizedList(new ArrayList<>());
        private final List<String> corruptReasons = Collections.synchronizedList(new ArrayList<>());
        private volatile CountDownLatch openGate = new CountDownLatch(0);
        private volatile CountDownLatch recordGate = new CountDownLatch(0);
        private volatile Duration firstRecordWait = Duration.ofMillis(1);
        private volatile Duration longestRecordWait = Duration.ofMillis(5);
        private volatile Permits writerPermits = new Permits(1000);
        private volatile Permits commitPermits = new Permits(1000);
        private final AtomicInteger writerPermitWaits = new AtomicInteger();

        CountDownLatch holdOpen() {
            openGate = new CountDownLatch(1);
            return openGate;
        }

        CountDownLatch holdRecords() {
            recordGate = new CountDownLatch(1);
            return recordGate;
        }

        void setRecordWaits(final Duration first, final Duration longest) {
            firstRecordWait = first;
            longestRecordWait = longest;
        }

        void release() {
            openGate.countDown();
            recordGate.countDown();
            recordFailures.clear();
            slot.abandonRecord();
        }

        Record record(final String description) {
            return new Record(description, () -> {
                recordTries.incrementAndGet();
                TestShardSlot.await(recordGate);
                final RuntimeException failure = recordFailures.poll();
                if (failure != null) {
                    throw failure;
                }
                records.add(description);
            });
        }

        @Override
        public OpenResult open(final long indexShardId, final FileCalls fileCalls) {
            opens.incrementAndGet();
            TestShardSlot.await(openGate);
            final Supplier<OpenResult> result = openResults.poll();
            if (result != null) {
                return result.get();
            }
            return OpenResult.opened(lucene.forNode("node").createIndexShardWriter(SHARD, 100, fileCalls), true, null);
        }

        @Override
        public void close(final IndexShardWriter writer, final boolean leased, final boolean rollback) {
            closes.add(writer);
            rollbacks.add(rollback);
            if (rollback) {
                writer.rollback();
            } else {
                writer.close();
            }
        }

        @Override
        public Record recordClose(final IndexShardWriter writer, final boolean leased, final String corruptReason) {
            corruptReasons.add(corruptReason);
            return record(corruptReason == null
                    ? "the close"
                    : "the close, marking corrupt");
        }

        @Override
        public boolean isStopping() {
            return stopping.get();
        }

        @Override
        public boolean isLeaseUntrusted(final long indexShardId) {
            return leaseUntrusted.get();
        }

        @Override
        public void start(final String name, final Runnable work) {
            runningThreads.incrementAndGet();
            final Thread thread = new Thread(() -> {
                try {
                    work.run();
                } finally {
                    runningThreads.decrementAndGet();
                }
            }, name);
            thread.setDaemon(true);
            thread.start();
        }

        @Override
        public Permits getWriterPermits() {
            return writerPermits;
        }

        @Override
        public Permits getCommitPermits(final Integer volumeId) {
            return commitPermits;
        }

        @Override
        public void onWaitingForWriterPermit() {
            writerPermitWaits.incrementAndGet();
        }

        @Override
        public Duration getFirstRecordWait() {
            return firstRecordWait;
        }

        @Override
        public Duration getLongestRecordWait() {
            return longestRecordWait;
        }
    }
}
