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

package stroom.ai.impl.workspace;

import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestToolDeadline {

    @Test
    void timeWaitingForTheUserDoesNotUseUpTheLimit() {
        // An MCP call's form waits for up to the form timeout: the call keeps the time it had left.
        final String result = ToolDeadline.run(Duration.ofMillis(300), () -> {
            ToolDeadline.paused(() -> sleep(500));
            ToolDeadline.check();
            assertThat(ToolDeadline.remaining()).hasValueSatisfying(left ->
                    assertThat(left).isPositive());
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
    }

    @Test
    void aPauseInsideAnInnerLimitPushesBackTheOuterOneToo() {
        final String result = ToolDeadline.run(Duration.ofMillis(300), () -> {
            ToolDeadline.run(Duration.ofHours(1), () -> ToolDeadline.paused(() -> sleep(500)));
            ToolDeadline.check();
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
    }

    @Test
    void workingTimeStillCounts() {
        assertThatThrownBy(() -> ToolDeadline.run(Duration.ofMillis(100), () -> {
            ToolDeadline.paused(() -> sleep(10));
            sleep(300);
            ToolDeadline.check();
            return "not reached";
        })).isInstanceOf(ToolTimeoutException.class);
    }

    @Test
    void aPauseWithNoLimitInForceDoesNothing() {
        assertThat(ToolDeadline.paused(() -> "ok")).isEqualTo("ok");
        assertThat(ToolDeadline.remaining()).isEmpty();
    }

    @Test
    void theChatsStopIsSeenByCheckAsAStopAndTheTimeLimitStillAsATimeout() {
        final AtomicBoolean stopped = new AtomicBoolean();

        assertThatThrownBy(() -> ToolDeadline.stoppable(stopped::get, () -> {
            ToolDeadline.check();
            stopped.set(true);
            ToolDeadline.check();
            return "not reached";
        })).isInstanceOf(TaskTerminatedException.class);
        assertThatThrownBy(() -> ToolDeadline.stoppable(() -> false, () -> ToolDeadline.run(Duration.ofMillis(10),
                () -> {
                    sleep(100);
                    ToolDeadline.check();
                    return "not reached";
                }))).isInstanceOf(ToolTimeoutException.class);
        // Once the work is done the thread is no longer stopped.
        ToolDeadline.check();
        assertThat(ToolDeadline.stopRequested()).isFalse();
    }

    @Test
    void anInterruptIsAStopForCheckStopAndStillATimeoutForCheck() {
        try {
            Thread.currentThread().interrupt();
            assertThat(ToolDeadline.stopRequested()).isTrue();
            assertThatThrownBy(ToolDeadline::checkStop).isInstanceOf(TaskTerminatedException.class);
            // The MCP tools that take a cancel as a ToolTimeoutException keep doing so.
            assertThatThrownBy(ToolDeadline::check).isInstanceOf(ToolTimeoutException.class);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void checkStopLeavesTheTimeLimitToTheWork() {
        final String result = ToolDeadline.run(Duration.ofMillis(10), () -> {
            sleep(100);
            ToolDeadline.checkStop();
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
    }

    @Test
    void aStopWithinAStopKeepsTheOuterOne() {
        final AtomicBoolean outer = new AtomicBoolean();

        assertThatThrownBy(() -> ToolDeadline.stoppable(outer::get, () -> ToolDeadline.stoppable(() -> false,
                () -> {
                    outer.set(true);
                    ToolDeadline.checkStop();
                    return "not reached";
                }))).isInstanceOf(TaskTerminatedException.class);
    }

    @Test
    void workHandedToAnotherThreadSeesTheCallersStopAndItsInterrupt() throws Exception {
        final AtomicBoolean stopped = new AtomicBoolean();
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            // The chat's Stop, set after the work is handed over.
            final Callable<String> stoppedLater = ToolDeadline.stoppable(stopped::get, () ->
                    ToolDeadline.carried(() -> {
                        ToolDeadline.checkStop();
                        stopped.set(true);
                        ToolDeadline.check();
                        return "not reached";
                    }));
            assertThatThrownBy(() -> pool.submit(stoppedLater).get())
                    .hasCauseInstanceOf(TaskTerminatedException.class);

            // An MCP client's cancel interrupts the serving thread, not the worker.
            final CountDownLatch started = new CountDownLatch(1);
            final Callable<String> cancelled = ToolDeadline.carried(() -> {
                started.countDown();
                while (true) {
                    ToolDeadline.checkStop();
                    Thread.onSpinWait();
                }
            });
            final Future<String> future = pool.submit(cancelled);
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
            Thread.currentThread().interrupt();
            final long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (!future.isDone() && System.nanoTime() < until) {
                Thread.onSpinWait();
            }
            Thread.interrupted();
            assertThatThrownBy(future::get).hasCauseInstanceOf(TaskTerminatedException.class);

            // The worker's own state is as it was once the work is done.
            assertThat(pool.submit(ToolDeadline::stopRequested).get()).isFalse();
        } finally {
            Thread.interrupted();
            pool.shutdownNow();
        }
    }

    private static String sleep(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "slept";
    }
}
