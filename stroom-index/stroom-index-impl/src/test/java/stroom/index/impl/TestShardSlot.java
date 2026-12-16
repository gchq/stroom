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

import stroom.index.impl.ShardSlot.State;
import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestShardSlot {

    private static final long SHARD_ID = 42;
    private static final Duration HANG_LIMIT = Duration.ofSeconds(10);

    private final AtomicLong nowMs = new AtomicLong(1_000);
    private TestLifecycle lifecycle;
    private ShardSlot slot;

    @BeforeEach
    void setUp() {
        lifecycle = new TestLifecycle();
        slot = new ShardSlot(SHARD_ID, lifecycle, nowMs::get);
    }

    @Test
    void testUse_opensOnceAndKeepsWriter() {
        final IndexShardWriter first = slot.use(writer -> writer);
        final IndexShardWriter second = slot.use(writer -> writer);

        assertThat(second).isSameAs(first);
        assertThat(lifecycle.opens.get()).isOne();
        assertThat(slot.getState()).isEqualTo(State.OPEN);
    }

    @Test
    void testUse_recordsActivity() {
        slot.use(writer -> null);
        nowMs.set(5_000);
        slot.use(writer -> null);

        assertThat(slot.getLastUsedMs()).isEqualTo(5_000);
    }

    @Test
    void testUseIfOpen_doesNotOpenOrCountAsActivity() {
        assertThat(slot.useIfOpen(writer -> "flushed")).isEmpty();
        assertThat(lifecycle.opens.get()).isZero();

        slot.use(writer -> null);
        nowMs.set(5_000);
        assertThat(slot.useIfOpen(writer -> "flushed")).contains("flushed");
        assertThat(slot.getLastUsedMs()).isEqualTo(1_000);
    }

    @Test
    void testWriterForSearch_onlyWhenOpen() {
        assertThat(slot.writerForSearch()).isEmpty();
        final IndexShardWriter opened = slot.use(writer -> writer);
        assertThat(slot.writerForSearch()).contains(opened);

        slot.close();
        assertThat(slot.writerForSearch()).isEmpty();
    }

    @Test
    void testOpenFails_slotStaysClosedAndNextUseTriesAgain() {
        lifecycle.failOpen.set(true);
        assertThatThrownBy(() -> slot.use(writer -> null))
                .hasMessage("open failed");
        assertThat(slot.getState()).isEqualTo(State.CLOSED);

        lifecycle.failOpen.set(false);
        slot.use(writer -> null);
        assertThat(slot.getState()).isEqualTo(State.OPEN);
        assertThat(lifecycle.opens.get()).isEqualTo(2);
    }

    @Test
    void testUsesWaitingForAnOpen_shareItsWriter() throws Exception {
        lifecycle.holdOpen();
        final CompletableFuture<IndexShardWriter> opener = CompletableFuture.supplyAsync(() ->
                slot.use(writer -> writer));
        assertThat(lifecycle.opening.await(10, TimeUnit.SECONDS)).isTrue();
        final CompletableFuture<IndexShardWriter> waiter = CompletableFuture.supplyAsync(() ->
                slot.use(writer -> writer));
        waitFor(() -> slot.getState() == State.OPENING && !waiter.isDone());

        lifecycle.releaseOpen();

        assertThat(opener).succeedsWithin(HANG_LIMIT);
        assertThat(waiter).succeedsWithin(HANG_LIMIT);
        assertThat(waiter.get()).isSameAs(opener.get());
        assertThat(lifecycle.opens.get()).isOne();
    }

    @Test
    void testUsesWaitingForAnOpenThatFails_failAsItDid() throws Exception {
        lifecycle.holdOpen();
        lifecycle.failOpen.set(true);
        final CompletableFuture<Object> opener = CompletableFuture.supplyAsync(() -> slot.use(writer -> null));
        assertThat(lifecycle.opening.await(10, TimeUnit.SECONDS)).isTrue();
        final CompletableFuture<Object> waiter = CompletableFuture.supplyAsync(() -> slot.use(writer -> null));
        Thread.sleep(100);

        lifecycle.releaseOpen();

        assertThat(waiter).failsWithin(HANG_LIMIT)
                .withThrowableOfType(ExecutionException.class)
                .havingCause()
                .withMessage("open failed");
        // Not opened again by the waiter, which would try a failing open once per waiting document.
        assertThat(lifecycle.opens.get()).isOne();
        assertThat(opener).failsWithin(HANG_LIMIT);
    }

    @Test
    void testOpenerStoppedMidOpen_waiterOpensItself() throws Exception {
        lifecycle.holdOpen();
        lifecycle.terminateOpen.set(true);
        final CompletableFuture<Object> opener = CompletableFuture.supplyAsync(() -> slot.use(writer -> null));
        assertThat(lifecycle.opening.await(10, TimeUnit.SECONDS)).isTrue();
        final CompletableFuture<Object> waiter = CompletableFuture.supplyAsync(() -> slot.use(writer -> "used"));
        Thread.sleep(100);

        lifecycle.releaseOpen();

        // The opener's task was stopped, not the waiter's, so the waiter must not fail as stopped too.
        assertThat(opener).failsWithin(HANG_LIMIT)
                .withThrowableOfType(ExecutionException.class)
                .havingCause()
                .isInstanceOf(TaskTerminatedException.class);
        assertThat(waiter).succeedsWithin(HANG_LIMIT).isEqualTo("used");
        assertThat(lifecycle.opens.get()).isEqualTo(2);
    }

    @Test
    void testOpenFindsTheShardBroken_slotBrokenAndNotOpenedAgain() {
        lifecycle.brokenOnOpen.set(true);

        assertThatThrownBy(() -> slot.use(writer -> null)).isInstanceOf(ShardBrokenException.class);

        assertThat(slot.getState()).isEqualTo(State.BROKEN);
        assertThatThrownBy(() -> slot.use(writer -> null)).isInstanceOf(ShardBrokenException.class);
        assertThat(lifecycle.opens.get()).isOne();
    }

    @Test
    void testCloseOfAWriterThatFoundTheShardCorrupt_slotBroken() {
        lifecycle.corruptWriters.set(true);
        slot.use(writer -> null);

        slot.close();

        assertThat(lifecycle.records.get()).isOne();
        assertThat(slot.getState()).isEqualTo(State.BROKEN);
        assertThatThrownBy(() -> slot.use(writer -> null)).isInstanceOf(ShardBrokenException.class);
        assertThat(lifecycle.opens.get()).isOne();
    }

    @Test
    void testCloseOfAWriterThatFoundTheShardCorrupt_notRecorded_brokenAndRetried() {
        lifecycle.corruptWriters.set(true);
        slot.use(writer -> null);
        lifecycle.failRecord.set(true);

        slot.close();
        assertThat(slot.getState()).isEqualTo(State.BROKEN);

        lifecycle.failRecord.set(false);
        assertThat(slot.retryRecordClose()).isTrue();
        assertThat(slot.getState()).isEqualTo(State.BROKEN);
    }

    @Test
    void testRetire_brokenSlot_onlyOnceItsCloseIsRecorded() {
        lifecycle.corruptWriters.set(true);
        lifecycle.failRecord.set(true);
        slot.use(writer -> null);
        slot.close();

        // Its close must still be recorded, which marks the shard as corrupt.
        assertThat(slot.retire(nowMs.get())).isFalse();

        lifecycle.failRecord.set(false);
        slot.retryRecordClose();
        assertThat(slot.retire(nowMs.get())).isTrue();
    }

    @Test
    void testRetire_brokenSlot_onlyOnceBrokenForLongEnough() {
        lifecycle.corruptWriters.set(true);
        slot.use(writer -> null);
        nowMs.set(5_000);
        slot.close();
        assertThat(slot.getState()).isEqualTo(State.BROKEN);

        // It keeps the shard from being opened again meanwhile.
        assertThat(slot.retire(4_999)).isFalse();
        assertThat(slot.retire(5_000)).isTrue();
    }

    @Test
    void testOpenIfClosed_opensOnlyAClosedShard() {
        final long lastUsedMs = slot.getLastUsedMs();
        nowMs.addAndGet(1_000);

        final IndexShardWriter opened = slot.openIfClosed().orElseThrow();
        assertThat(slot.getState()).isEqualTo(State.OPEN);
        // Not a use, so it is not counted as activity.
        assertThat(slot.getLastUsedMs()).isEqualTo(lastUsedMs);

        // Open already, so this call did not open it, and must not close it.
        assertThat(slot.openIfClosed()).isEmpty();
        assertThat(slot.<IndexShardWriter>use(writer -> writer)).isSameAs(opened);
    }

    @Test
    void testInterruptedWhileWaitingForAnOpen_taskTerminated() throws Exception {
        lifecycle.holdOpen();
        final CompletableFuture<Object> opener = CompletableFuture.supplyAsync(() -> slot.use(writer -> null));
        assertThat(lifecycle.opening.await(10, TimeUnit.SECONDS)).isTrue();

        final AtomicBoolean terminated = new AtomicBoolean();
        final Thread waiter = new Thread(() -> {
            try {
                slot.use(writer -> null);
            } catch (final TaskTerminatedException e) {
                terminated.set(true);
            }
        });
        waiter.start();
        // A wait with a limit.
        waitFor(() -> waiter.getState() == Thread.State.TIMED_WAITING);
        waiter.interrupt();
        waiter.join(HANG_LIMIT.toMillis());

        assertThat(terminated).isTrue();
        lifecycle.releaseOpen();
        assertThat(opener).succeedsWithin(HANG_LIMIT);
    }

    @Test
    void testUseWhileAnOpenIsStuck_busyAfterAWhile() throws Exception {
        lifecycle.holdOpen();
        final CompletableFuture<Object> opener = CompletableFuture.supplyAsync(() -> slot.use(writer -> null));
        assertThat(lifecycle.opening.await(10, TimeUnit.SECONDS)).isTrue();

        // E.g. on a volume that has stopped answering, which would otherwise hold up every use of the shard.
        final long startNs = System.nanoTime();
        assertThatThrownBy(() -> slot.use(writer -> null)).isInstanceOf(ShardBusyException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - startNs)).isGreaterThanOrEqualTo(ShardSlot.OPEN_WAIT);

        lifecycle.releaseOpen();
        assertThat(opener).succeedsWithin(HANG_LIMIT);
    }

    @Test
    void testCloseWhileOpening_writerClosedOnceOpen() throws Exception {
        lifecycle.holdOpen();
        final CompletableFuture<Object> opener = CompletableFuture.supplyAsync(() -> slot.use(writer -> null));
        assertThat(lifecycle.opening.await(10, TimeUnit.SECONDS)).isTrue();
        // E.g. the shard was deleted as it opened.
        final CompletableFuture<Boolean> close = CompletableFuture.supplyAsync(slot::close);
        Thread.sleep(100);
        assertThat(close).isNotDone();

        lifecycle.releaseOpen();

        assertThat(opener).succeedsWithin(HANG_LIMIT);
        assertThat(close).succeedsWithin(HANG_LIMIT).isEqualTo(true);
        assertThat(lifecycle.closes.get()).isOne();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testCloseIfIdle_usedSince_leftOpen() {
        slot.use(writer -> null);
        final long lastUsedMs = slot.getLastUsedMs();
        nowMs.addAndGet(1_000);
        slot.use(writer -> null);

        assertThat(slot.closeIfIdle(lastUsedMs)).isFalse();
        assertThat(slot.getState()).isEqualTo(State.OPEN);

        assertThat(slot.closeIfIdle(slot.getLastUsedMs())).isTrue();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testCloseIfIdle_inUse_leftOpen() throws Exception {
        final CountDownLatch inUse = new CountDownLatch(1);
        final CountDownLatch endUse = new CountDownLatch(1);
        final CompletableFuture<Object> use = CompletableFuture.supplyAsync(() -> slot.use(writer -> {
            inUse.countDown();
            await(endUse);
            return null;
        }));
        assertThat(inUse.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(slot.closeIfIdle(slot.getLastUsedMs())).isFalse();

        endUse.countDown();
        assertThat(use).succeedsWithin(HANG_LIMIT);
        assertThat(slot.getState()).isEqualTo(State.OPEN);
    }

    @Test
    void testClose_waitsForUsesUnderWay() throws Exception {
        slot.use(writer -> null);
        final CountDownLatch inUse = new CountDownLatch(1);
        final CountDownLatch endUse = new CountDownLatch(1);
        final CompletableFuture<Object> use = CompletableFuture.supplyAsync(() -> slot.use(writer -> {
            inUse.countDown();
            await(endUse);
            return null;
        }));
        assertThat(inUse.await(10, TimeUnit.SECONDS)).isTrue();

        final CompletableFuture<Boolean> close = CompletableFuture.supplyAsync(() -> slot.close());
        waitFor(() -> slot.getState() == State.CLOSING);
        Thread.sleep(100);
        // The writer must not be closed under the add.
        assertThat(lifecycle.closes.get()).isZero();
        assertThat(close).isNotDone();

        endUse.countDown();
        assertThat(use).succeedsWithin(HANG_LIMIT);
        assertThat(close).succeedsWithin(HANG_LIMIT);
        assertThat(close.get()).isTrue();
        assertThat(lifecycle.closes.get()).isOne();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testUseWhileClosing_refusedAsBusy() throws Exception {
        slot.use(writer -> null);
        final CountDownLatch endUse = new CountDownLatch(1);
        final CountDownLatch inUse = new CountDownLatch(1);
        final CompletableFuture<Object> use = CompletableFuture.supplyAsync(() -> slot.use(writer -> {
            inUse.countDown();
            await(endUse);
            return null;
        }));
        assertThat(inUse.await(10, TimeUnit.SECONDS)).isTrue();
        final CompletableFuture<Boolean> close = CompletableFuture.supplyAsync(() -> slot.close());
        waitFor(() -> slot.getState() == State.CLOSING);

        assertThatThrownBy(() -> slot.use(writer -> null))
                .isInstanceOf(ShardBusyException.class);
        // Nor is a flush started on a writer that is closing.
        assertThat(slot.useIfOpen(writer -> "flushed")).isEmpty();

        endUse.countDown();
        assertThat(use).succeedsWithin(HANG_LIMIT);
        assertThat(close).succeedsWithin(HANG_LIMIT);
    }

    @Test
    void testClose_runsOnce() throws Exception {
        slot.use(writer -> null);
        lifecycle.holdClose();
        final CompletableFuture<Boolean> first = CompletableFuture.supplyAsync(() -> slot.close());
        assertThat(lifecycle.closing.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(slot.close()).isFalse();

        lifecycle.releaseClose();
        assertThat(first).succeedsWithin(HANG_LIMIT);
        assertThat(slot.close()).isFalse();
        assertThat(lifecycle.closes.get()).isOne();
        assertThat(lifecycle.records.get()).isOne();
    }

    @Test
    void testCloseIfCurrent_writerReplacedSince_newOneLeftOpen() {
        final IndexShardWriter old = slot.use(writer -> writer);
        slot.close();
        final IndexShardWriter current = slot.use(writer -> writer);

        assertThat(slot.closeIfCurrent(old)).isFalse();
        assertThat(slot.writerForSearch()).contains(current);

        assertThat(slot.closeIfCurrent(current)).isTrue();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testClose_whenNotOpen_doesNothing() {
        assertThat(slot.close()).isFalse();
        assertThat(lifecycle.closes.get()).isZero();
    }

    @Test
    void testCloseNotRecorded_staysClosingUntilRetrySucceeds() {
        final IndexShardWriter opened = slot.use(writer -> writer);
        lifecycle.failRecord.set(true);

        assertThat(slot.close()).isTrue();
        assertThat(slot.getState()).isEqualTo(State.CLOSING);
        assertThat(slot.retire(nowMs.get())).isFalse();
        // Not opened again until it is known what the last writer had.
        assertThatThrownBy(() -> slot.use(writer -> null))
                .isInstanceOf(ShardBusyException.class);

        assertThat(slot.retryRecordClose()).isFalse();
        assertThat(slot.getState()).isEqualTo(State.CLOSING);

        lifecycle.failRecord.set(false);
        assertThat(slot.retryRecordClose()).isTrue();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        assertThat(lifecycle.lastRecorded).isSameAs(opened);

        // Nothing left to record.
        assertThat(slot.retryRecordClose()).isTrue();
        assertThat(lifecycle.records.get()).isEqualTo(3);
    }

    @Test
    void testOpenThrowsError_slotIsNotLeftOpening() {
        lifecycle.errorOnOpen.set(true);
        assertThatThrownBy(() -> slot.use(writer -> null))
                .isInstanceOf(AssertionError.class);

        // Left OPENING, every use would wait for good.
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
        lifecycle.errorOnOpen.set(false);
        slot.use(writer -> null);
        assertThat(slot.getState()).isEqualTo(State.OPEN);
    }

    @Test
    void testCloseThrowsError_closeIsStillRecorded() {
        slot.use(writer -> null);
        lifecycle.errorOnClose.set(true);

        assertThatThrownBy(() -> slot.close())
                .isInstanceOf(AssertionError.class);

        assertThat(lifecycle.records.get()).isOne();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testRetryRecordClose_twoThreadsAtOnce_recordedOnce() throws Exception {
        slot.use(writer -> null);
        lifecycle.failRecord.set(true);
        slot.close();
        lifecycle.failRecord.set(false);
        lifecycle.holdRecord();

        final CompletableFuture<Boolean> first = CompletableFuture.supplyAsync(slot::retryRecordClose);
        assertThat(lifecycle.recordingNow.await(10, TimeUnit.SECONDS)).isTrue();
        // Recording a close twice would give up a lease that a new writer may by then hold.
        assertThat(slot.retryRecordClose()).isFalse();

        lifecycle.releaseRecord();
        assertThat(first).succeedsWithin(HANG_LIMIT);
        assertThat(lifecycle.records.get()).isEqualTo(2);
    }

    @Test
    void testLeasedWriter_closedAndRecordedAsLeased() {
        lifecycle.leasedWriters.set(true);
        slot.use(writer -> null);
        lifecycle.failRecord.set(true);
        slot.close();
        assertThat(lifecycle.closedLeased).isTrue();
        assertThat(lifecycle.recordedLeased).isTrue();

        // Still known when the record is tried again, so the lease is given up with it.
        lifecycle.recordedLeased = false;
        lifecycle.failRecord.set(false);
        slot.retryRecordClose();
        assertThat(lifecycle.recordedLeased).isTrue();
    }

    @Test
    void testRecordThrows_treatedAsNotRecorded() {
        slot.use(writer -> null);
        lifecycle.throwOnRecord.set(true);

        slot.close();

        assertThat(slot.getState()).isEqualTo(State.CLOSING);
    }

    @Test
    void testCloseThrows_stillRecorded() {
        slot.use(writer -> null);
        lifecycle.throwOnClose.set(true);

        slot.close();

        assertThat(lifecycle.records.get()).isOne();
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testOpen_setsLastFlushedAndFlushedUpdatesIt() {
        nowMs.set(2_000);
        slot.use(writer -> null);
        assertThat(slot.getLastFlushedMs()).isEqualTo(2_000);

        assertThat(slot.hasUnflushedUse()).isTrue();

        nowMs.set(3_000);
        slot.flushed(2_500);
        assertThat(slot.getLastFlushedMs()).isEqualTo(2_500);
        assertThat(slot.hasUnflushedUse()).isFalse();

        // A flush that began earlier does not move it back.
        slot.flushed(2_200);
        assertThat(slot.getLastFlushedMs()).isEqualTo(2_500);

        // Used after the flush began, so not all of it may be in the commit.
        slot.use(writer -> null);
        assertThat(slot.hasUnflushedUse()).isTrue();
    }

    @Test
    void testRetire_onlyWhenClosedAndUnused() {
        slot.use(writer -> null);
        assertThat(slot.retire(nowMs.get())).isFalse();

        slot.close();
        assertThat(slot.retire(nowMs.get())).isTrue();

        assertThatThrownBy(() -> slot.use(writer -> null))
                .isInstanceOf(ShardSlot.SlotRetiredException.class);
        assertThat(lifecycle.opens.get()).isOne();
    }

    @Test
    void testRunWhileClosed_usesWaitForIt() throws Exception {
        final CountDownLatch running = new CountDownLatch(1);
        final CountDownLatch carryOn = new CountDownLatch(1);
        final CompletableFuture<Boolean> prune = CompletableFuture.supplyAsync(() -> slot.runWhileClosed(() -> {
            running.countDown();
            await(carryOn);
        }));
        assertThat(running.await(10, TimeUnit.SECONDS)).isTrue();

        final CompletableFuture<Object> use = CompletableFuture.supplyAsync(() -> slot.use(writer -> null));
        Thread.sleep(100);
        // Not opened under the prune.
        assertThat(lifecycle.opens.get()).isZero();
        assertThat(slot.retire(nowMs.get())).isFalse();

        carryOn.countDown();
        assertThat(prune).succeedsWithin(HANG_LIMIT);
        assertThat(prune.get()).isTrue();
        assertThat(use).succeedsWithin(HANG_LIMIT);
        assertThat(lifecycle.opens.get()).isOne();
    }

    @Test
    void testRunWhileClosed_notRunWhileOpen() {
        slot.use(writer -> null);
        final AtomicBoolean ran = new AtomicBoolean();

        assertThat(slot.runWhileClosed(() -> ran.set(true))).isFalse();

        assertThat(ran).isFalse();
    }

    @Test
    void testHasWriterAndUnrecordedClose() {
        assertThat(slot.hasWriter()).isFalse();
        slot.use(writer -> null);
        assertThat(slot.hasWriter()).isTrue();

        lifecycle.failRecord.set(true);
        slot.close();
        assertThat(slot.hasWriter()).isFalse();
        assertThat(slot.hasUnrecordedClose()).isTrue();

        lifecycle.failRecord.set(false);
        slot.retryRecordClose();
        assertThat(slot.hasUnrecordedClose()).isFalse();
    }

    @Test
    void testUseThrows_useEndsSoCloseIsNotHeldUp() {
        slot.use(writer -> null);
        assertThatThrownBy(() -> slot.use(writer -> {
            throw new IllegalStateException("bad document");
        })).hasMessage("bad document");

        assertThat(CompletableFuture.supplyAsync(() -> slot.close())).succeedsWithin(HANG_LIMIT);
        assertThat(slot.getState()).isEqualTo(State.CLOSED);
    }

    @Test
    void testReopenAfterClose_newWriter() {
        final IndexShardWriter first = slot.use(writer -> writer);
        slot.close();
        final IndexShardWriter second = slot.use(writer -> writer);

        assertThat(second).isNotSameAs(first);
        assertThat(lifecycle.opens.get()).isEqualTo(2);
    }

    private static void await(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private static void waitFor(final BooleanSupplier condition) {
        final long giveUpAt = System.currentTimeMillis() + HANG_LIMIT.toMillis();
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > giveUpAt) {
                throw new AssertionError("Gave up waiting");
            }
            try {
                Thread.sleep(5);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }
    }


    // --------------------------------------------------------------------------------


    private static class TestLifecycle implements ShardSlot.WriterLifecycle {

        private final AtomicInteger opens = new AtomicInteger();
        private final AtomicInteger closes = new AtomicInteger();
        private final AtomicInteger records = new AtomicInteger();
        private final AtomicBoolean failOpen = new AtomicBoolean();
        private final AtomicBoolean failRecord = new AtomicBoolean();
        private final AtomicBoolean throwOnRecord = new AtomicBoolean();
        private final AtomicBoolean throwOnClose = new AtomicBoolean();
        private final AtomicBoolean errorOnOpen = new AtomicBoolean();
        private final AtomicBoolean terminateOpen = new AtomicBoolean();
        private final AtomicBoolean brokenOnOpen = new AtomicBoolean();
        private final AtomicBoolean corruptWriters = new AtomicBoolean();
        private final AtomicBoolean leasedWriters = new AtomicBoolean();
        private volatile boolean closedLeased;
        private volatile boolean recordedLeased;
        private final AtomicBoolean errorOnClose = new AtomicBoolean();
        private final CountDownLatch recordingNow = new CountDownLatch(1);
        private volatile CountDownLatch recordRelease;
        private final CountDownLatch opening = new CountDownLatch(1);
        private final CountDownLatch closing = new CountDownLatch(1);
        private volatile CountDownLatch openRelease;
        private volatile CountDownLatch closeRelease;
        private volatile IndexShardWriter lastRecorded;

        void holdOpen() {
            openRelease = new CountDownLatch(1);
        }

        void releaseOpen() {
            openRelease.countDown();
        }

        void holdRecord() {
            recordRelease = new CountDownLatch(1);
        }

        void releaseRecord() {
            recordRelease.countDown();
        }

        void holdClose() {
            closeRelease = new CountDownLatch(1);
        }

        void releaseClose() {
            closeRelease.countDown();
        }

        @Override
        public ShardSlot.OpenedWriter open(final long indexShardId) {
            opens.incrementAndGet();
            opening.countDown();
            Optional.ofNullable(openRelease).ifPresent(TestShardSlot::await);
            if (failOpen.get()) {
                throw new IllegalStateException("open failed");
            }
            if (errorOnOpen.get()) {
                throw new AssertionError("open error");
            }
            if (terminateOpen.getAndSet(false)) {
                throw new TaskTerminatedException();
            }
            if (brokenOnOpen.get()) {
                throw new ShardCorruptException("corrupt");
            }
            final IndexShardWriter writer = Mockito.mock(IndexShardWriter.class);
            if (corruptWriters.get()) {
                Mockito.when(writer.getCorruptReason()).thenReturn("corrupt");
            }
            return new ShardSlot.OpenedWriter(writer, leasedWriters.get());
        }

        @Override
        public void close(final IndexShardWriter writer, final boolean leased) {
            closedLeased = leased;
            closes.incrementAndGet();
            closing.countDown();
            Optional.ofNullable(closeRelease).ifPresent(TestShardSlot::await);
            if (throwOnClose.get()) {
                throw new IllegalStateException("close failed");
            }
            if (errorOnClose.get()) {
                throw new AssertionError("close error");
            }
        }

        @Override
        public boolean recordClose(final IndexShardWriter writer, final boolean leased) {
            recordedLeased = leased;
            records.incrementAndGet();
            lastRecorded = writer;
            final CountDownLatch release = recordRelease;
            if (release != null) {
                recordingNow.countDown();
                TestShardSlot.await(release);
            }
            if (throwOnRecord.get()) {
                throw new IllegalStateException("database down");
            }
            return !failRecord.get();
        }
    }
}
