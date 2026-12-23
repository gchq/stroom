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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFault {

    private final Fault fault = new Fault();

    @AfterEach
    void tearDown() {
        fault.clear();
    }

    @Test
    void testPassesByDefault() {
        fault.apply();
        fault.apply();

        assertThat(fault.getCalls()).isEqualTo(2);
        assertThat(fault.getInFlight()).isZero();
    }

    @Test
    void testFail_everyCall() {
        fault.fail(() -> new IllegalStateException("broken"));

        assertThatThrownBy(fault::apply).hasMessage("broken");
        assertThatThrownBy(fault::apply).hasMessage("broken");
        assertThat(fault.getInFlight()).isZero();
    }

    @Test
    void testFailNext_passesAfterwards() {
        fault.failNext(2, () -> new IllegalStateException("broken"));

        assertThatThrownBy(fault::apply).hasMessage("broken");
        assertThatThrownBy(fault::apply).hasMessage("broken");
        fault.apply();
        assertThat(fault.getCalls()).isEqualTo(3);
    }

    @Test
    void testHang_goesOnWhenReleased() throws Exception {
        fault.hang();
        final CompletableFuture<Void> call = CompletableFuture.runAsync(fault::apply);
        fault.awaitInFlight(1);

        assertThat(call).isNotDone();
        fault.release();

        call.get(10, TimeUnit.SECONDS);
        assertThat(fault.getInFlight()).isZero();
        // Later calls pass.
        fault.apply();
    }

    @Test
    void testHang_ignoresInterruptsButKeepsThem() throws Exception {
        fault.hang();
        final CompletableFuture<Boolean> interrupted = new CompletableFuture<>();
        final Thread thread = new Thread(() -> {
            fault.apply();
            interrupted.complete(Thread.currentThread().isInterrupted());
        });
        thread.start();
        fault.awaitInFlight(1);

        thread.interrupt();
        // Still hung after the interrupt.
        thread.join(200);
        assertThat(thread.isAlive()).isTrue();

        fault.clear();
        assertThat(interrupted.get(10, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void testFailNext_refusesNoCalls() {
        assertThatThrownBy(() -> fault.failNext(0, IllegalStateException::new))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fault.failNext(-2, IllegalStateException::new))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testDelay_cutShortByClear() throws Exception {
        fault.delay(Duration.ofMinutes(5));
        final CompletableFuture<Void> call = CompletableFuture.runAsync(fault::apply);
        fault.awaitInFlight(1);

        fault.clear();

        call.get(10, TimeUnit.SECONDS);
    }

    @Test
    void testHang_afterFailNextHangsEveryCall() throws Exception {
        fault.failNext(1, () -> new IllegalStateException("broken"));
        fault.hang();
        final CompletableFuture<Void> first = CompletableFuture.runAsync(fault::apply);
        final CompletableFuture<Void> second = CompletableFuture.runAsync(fault::apply);

        fault.awaitInFlight(2);
        fault.release();

        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);
    }

    @Test
    void testDelay_holdsUpEachCall() {
        fault.delay(Duration.ofMillis(100));

        final long startNs = System.nanoTime();
        fault.apply();

        assertThat(Duration.ofNanos(System.nanoTime() - startNs)).isGreaterThanOrEqualTo(Duration.ofMillis(100));
    }

    @Test
    void testAwaitCalls_failsIfNotMade() {
        fault.apply();

        fault.awaitCalls(1);
        assertThatThrownBy(() -> fault.awaitInFlight(1, Duration.ofMillis(100)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Expected 1 calls under way");
    }
}
