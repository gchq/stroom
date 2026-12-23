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

package stroom.proxy.repo;

import stroom.test.common.TestUtil;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class TestParallelExecutor {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestParallelExecutor.class);

    @Test
    void startStop() throws Exception {
        final int taskCount = 10;

        final BlockingQueue<Integer> inputQueue = new LinkedBlockingQueue<>();
        final BlockingQueue<Integer> outputQueue = new LinkedBlockingQueue<>();
        for (int i = 0; i < taskCount; i++) {
            inputQueue.add(i);
        }
        final Supplier<Runnable> taskSupplier = () -> {
            return () -> {
                try {
                    final Integer item = inputQueue.take();
                    outputQueue.add(item);
                    LOGGER.debug("item: {}, inputQueue.size: {}, outputQueue.size: {}",
                            item, inputQueue.size(), outputQueue.size());
                } catch (final InterruptedException e) {
                    throw new UncheckedInterruptedException(e);
                }
            };
        };

        final ParallelExecutor parallelExecutor = new ParallelExecutor(
                "test-thread", taskSupplier, 4);

        assertThat(parallelExecutor.isStopped())
                .isTrue();
        assertThat(parallelExecutor.isPaused())
                .isFalse();

        parallelExecutor.start();

        assertThat(parallelExecutor.isStopped())
                .isFalse();
        assertThat(parallelExecutor.isPaused())
                .isFalse();

        TestUtil.waitForIt(
                outputQueue::size,
                taskCount,
                "output queue size to reach " + taskCount);

        parallelExecutor.stop();

        TestUtil.waitForIt(
                parallelExecutor::isStopped,
                true,
                "isStopped==true");

        assertThat(parallelExecutor.isStopped())
                .isTrue();
        assertThat(parallelExecutor.isPaused())
                .isFalse();
    }

    @Test
    void pause() throws Exception {
        final int taskCount = 50;
        final int threadCount = 4;
        final GatedTasks tasks = new GatedTasks(taskCount);
        final ParallelExecutor parallelExecutor = new ParallelExecutor(
                "test-thread", tasks::createTask, threadCount);

        assertThat(parallelExecutor.isStopped())
                .isTrue();
        assertThat(parallelExecutor.isPaused())
                .isFalse();

        parallelExecutor.start();

        assertThat(parallelExecutor.isStopped())
                .isFalse();
        assertThat(parallelExecutor.isPaused())
                .isFalse();

        // Every thread is now in a task, held at the gate
        tasks.awaitStarted(threadCount);

        // Do it twice to make sure it is happy with that
        LOGGER.debug("Pausing ----------------------------------------------------------------");
        parallelExecutor.pause();
        parallelExecutor.pause();

        assertThat(parallelExecutor.isPaused())
                .isTrue();

        // The running tasks finish, but no thread starts another while paused
        tasks.openGate();
        tasks.awaitFinished(threadCount);
        ThreadUtil.sleep(100);
        assertThat(tasks.getStartedCount())
                .isEqualTo(threadCount);

        LOGGER.debug("Resuming ----------------------------------------------------------------");
        // Do it twice to make sure it is happy with that
        parallelExecutor.resume();
        parallelExecutor.resume();

        // Pause/resume again
        parallelExecutor.pause();
        parallelExecutor.resume();

        tasks.awaitFinished(taskCount);

        parallelExecutor.stop();

        assertThat(parallelExecutor.isStopped())
                .isTrue();
        assertThat(parallelExecutor.isPaused())
                .isFalse();
    }

    @Test
    void stopWhilePaused() throws Exception {
        final int taskCount = 50;
        final int threadCount = 4;
        final GatedTasks tasks = new GatedTasks(taskCount);
        final ParallelExecutor parallelExecutor = new ParallelExecutor(
                "test-thread", tasks::createTask, threadCount);

        parallelExecutor.start();

        assertThat(parallelExecutor.isStopped())
                .isFalse();
        assertThat(parallelExecutor.isPaused())
                .isFalse();

        // Every thread is now in a task, held at the gate
        tasks.awaitStarted(threadCount);

        LOGGER.debug("Pausing ----------------------------------------------------------------");
        parallelExecutor.pause();

        // stop() interrupts the tasks waiting at the gate
        parallelExecutor.stop();

        assertThat(parallelExecutor.isStopped())
                .isTrue();
        assertThat(parallelExecutor.isPaused())
                .isFalse(); // Un-paused by calling stop
        assertThat(tasks.getFinishedCount())
                .isZero();
    }

    /**
     * Pins the deadlock fixed in {@link ParallelExecutor#stop()}.
     * <p>
     * stop() used to be synchronized, so it held this object's monitor for the whole of its wait for the
     * worker threads to terminate. A worker finishing its task takes the same monitor in run()'s finally
     * block, so it could never finish, so the wait never ended - and because the wait was one day long, the
     * result was a hang rather than a failure. Verified against the old code, where the probe below times
     * out.
     * </p>
     * <p>
     * The probe acquires the monitor rather than calling a synchronized method, so that it proves the lock
     * is free without changing the executor's state.
     * </p>
     */
    @Test
    void stopDoesNotHoldTheLockWhileAwaitingTermination() throws Exception {
        final CountDownLatch taskRunning = new CountDownLatch(1);
        final AtomicBoolean letTaskFinish = new AtomicBoolean(false);

        // A task that ignores interruption, so stop() has something real to wait for.
        final Supplier<Runnable> taskSupplier = () -> () -> {
            taskRunning.countDown();
            while (!letTaskFinish.get()) {
                try {
                    Thread.sleep(10);
                } catch (final InterruptedException e) {
                    // Deliberately swallowed - see above.
                }
            }
        };

        final ParallelExecutor parallelExecutor = new ParallelExecutor("test-thread", taskSupplier, 1);
        final ExecutorService helpers = Executors.newFixedThreadPool(2);
        try {
            parallelExecutor.start();
            assertThat(taskRunning.await(20, TimeUnit.SECONDS))
                    .withFailMessage("task should have started")
                    .isTrue();

            final Future<?> stopping = helpers.submit(() -> {
                parallelExecutor.stop();
                return null;
            });

            // Give stop() time to reach its wait, then check the monitor is obtainable.
            ThreadUtil.sleep(500);
            final Future<?> probe = helpers.submit(() -> {
                synchronized (parallelExecutor) {
                    return null;
                }
            });

            probe.get(10, TimeUnit.SECONDS);

            letTaskFinish.set(true);
            stopping.get(60, TimeUnit.SECONDS);
            assertThat(parallelExecutor.isStopped())
                    .isTrue();
        } finally {
            letTaskFinish.set(true);
            helpers.shutdownNow();
        }
    }

    // Tasks that each take an item from a queue once the test opens a gate, and count how many
    // have started and finished.
    private static class GatedTasks {

        private final BlockingQueue<Integer> inputQueue = new LinkedBlockingQueue<>();
        private final CountDownLatch gate = new CountDownLatch(1);
        private final AtomicInteger startedCount = new AtomicInteger();
        private final AtomicInteger finishedCount = new AtomicInteger();

        private GatedTasks(final int taskCount) {
            for (int i = 0; i < taskCount; i++) {
                inputQueue.add(i);
            }
        }

        private Runnable createTask() {
            return () -> {
                startedCount.incrementAndGet();
                try {
                    gate.await();
                    final Integer item = inputQueue.take();
                    finishedCount.incrementAndGet();
                    LOGGER.debug("item: {}, finishedCount: {}", item, finishedCount);
                } catch (final InterruptedException e) {
                    throw new UncheckedInterruptedException(e);
                }
            };
        }

        private void openGate() {
            gate.countDown();
        }

        private int getStartedCount() {
            return startedCount.get();
        }

        private int getFinishedCount() {
            return finishedCount.get();
        }

        private void awaitStarted(final int count) {
            TestUtil.waitForIt(
                    () -> startedCount.get() >= count,
                    true,
                    () -> "started count to reach " + count,
                    Duration.ofSeconds(20),
                    Duration.ofMillis(10),
                    Duration.ofSeconds(1));
        }

        private void awaitFinished(final int count) {
            TestUtil.waitForIt(
                    finishedCount::get,
                    count,
                    () -> "finished count to reach " + count,
                    Duration.ofSeconds(20),
                    Duration.ofMillis(10),
                    Duration.ofSeconds(1));
        }
    }
}
