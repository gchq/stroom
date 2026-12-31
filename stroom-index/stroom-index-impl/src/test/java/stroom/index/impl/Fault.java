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

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/// A fault that a test switches on for one kind of call, e.g. a writer's flush or one method of the DAO, so that
/// the call fails, hangs or is slow on demand. Every call goes through [#apply()], which does what the fault is
/// set to.
///
/// A hang or delay ignores interrupts, as writer IO does, so a hung call goes on until [#release()] or
/// [#clear()], which also cut a delay short. Tests that hang calls must clear their faults when they end, or the
/// hung threads outlive them. A hang that is never released fails its call with an [AssertionError] after two
/// minutes, so that a mistake can't stall the build.
final class Fault {

    private static final Duration DEFAULT_WAIT = Duration.ofSeconds(10);
    private static final Duration HANG_LIMIT = Duration.ofMinutes(2);

    private Mode mode = Mode.PASS;
    private Supplier<? extends RuntimeException> failure;
    private Duration delay = Duration.ZERO;
    // How many more calls the fault applies to before it passes again, or -1 for every call.
    private int remaining = -1;
    private CountDownLatch release = new CountDownLatch(0);
    private int calls;
    private int inFlight;

    /// Lets every call through, and lets hung or delayed calls go on.
    synchronized void clear() {
        set(Mode.PASS, -1);
        release.countDown();
        notifyAll();
    }

    /// Makes every call fail.
    ///
    /// @param failure Makes the exception each call fails with.
    synchronized void fail(final Supplier<? extends RuntimeException> failure) {
        failNext(-1, failure);
    }

    /// Makes the next calls fail, after which calls pass again.
    ///
    /// @param times   How many calls fail, at least one, or -1 for every call.
    /// @param failure Makes the exception each call fails with.
    /// @throws IllegalArgumentException If times is neither -1 nor more than zero.
    synchronized void failNext(final int times, final Supplier<? extends RuntimeException> failure) {
        if (times != -1 && times < 1) {
            throw new IllegalArgumentException("times must be -1 or more than zero: " + times);
        }
        this.failure = failure;
        set(Mode.FAIL, times);
    }

    /// Makes every call hang until [#release()] or [#clear()].
    synchronized void hang() {
        armRelease();
        set(Mode.HANG, -1);
    }

    /// Lets the calls hung or delayed so far go on, and lets later calls through.
    synchronized void release() {
        clear();
    }

    /// Makes every call take this long before it goes on, unless [#release()] or [#clear()] is called first.
    ///
    /// @param delay How long each call is held up.
    synchronized void delay(final Duration delay) {
        armRelease();
        this.delay = delay;
        set(Mode.DELAY, -1);
    }

    /// Does what the fault is set to. Called by the faulty object at the start of each call.
    ///
    /// @throws RuntimeException The failure the fault is set to make.
    void apply() {
        final Mode applied;
        final Supplier<? extends RuntimeException> appliedFailure;
        final Duration appliedDelay;
        final CountDownLatch appliedRelease;
        synchronized (this) {
            calls++;
            inFlight++;
            notifyAll();
            applied = mode;
            appliedFailure = failure;
            appliedDelay = delay;
            appliedRelease = release;
            if (remaining > 0 && --remaining == 0) {
                set(Mode.PASS, -1);
            }
        }
        try {
            switch (applied) {
                case PASS -> {
                    // Nothing is wrong.
                }
                case FAIL -> throw appliedFailure.get();
                case HANG -> {
                    if (!awaitUninterruptibly(appliedRelease, HANG_LIMIT)) {
                        throw new AssertionError("A call was hung for longer than " + HANG_LIMIT
                                                 + " without being released");
                    }
                }
                case DELAY -> awaitUninterruptibly(appliedRelease, appliedDelay);
            }
        } finally {
            synchronized (this) {
                inFlight--;
                notifyAll();
            }
        }
    }

    /// @return How many calls have been made.
    synchronized int getCalls() {
        return calls;
    }

    /// @return How many calls are under way, e.g. hung.
    synchronized int getInFlight() {
        return inFlight;
    }

    /// Waits until at least this many calls are under way, e.g. hung.
    ///
    /// @param count How many.
    /// @throws AssertionError If they are not under way within 10 seconds.
    void awaitInFlight(final int count) {
        awaitInFlight(count, DEFAULT_WAIT);
    }

    /// Waits until at least this many calls are under way, e.g. hung.
    ///
    /// @param count How many.
    /// @param wait  How long to wait for them.
    /// @throws AssertionError If they are not under way in time.
    void awaitInFlight(final int count, final Duration wait) {
        awaitCondition(() -> inFlight >= count, wait, "Expected " + count + " calls under way");
    }

    /// Waits until at least this many calls have been made.
    ///
    /// @param count How many.
    /// @throws AssertionError If they have not been made within 10 seconds.
    void awaitCalls(final int count) {
        awaitCondition(() -> calls >= count, DEFAULT_WAIT, "Expected " + count + " calls");
    }

    private synchronized void awaitCondition(final Condition condition, final Duration wait, final String message) {
        final long deadline = System.nanoTime() + wait.toNanos();
        while (!condition.holds()) {
            final long left = deadline - System.nanoTime();
            if (left <= 0) {
                throw new AssertionError(message + ", but there were " + calls + " calls and " + inFlight
                                         + " under way");
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, left);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting", e);
            }
        }
    }

    private void set(final Mode mode, final int times) {
        this.mode = mode;
        this.remaining = times;
    }

    // A new latch for the calls hung or delayed from now on, unless they already have one.
    private void armRelease() {
        if (release.getCount() == 0) {
            release = new CountDownLatch(1);
        }
    }

    // Writer IO can't be interrupted, so neither can a hung or delayed call. The interrupt is kept for
    // afterwards. Returns true if released, false if the time ran out.
    private static boolean awaitUninterruptibly(final CountDownLatch latch, final Duration duration) {
        final long deadline = System.nanoTime() + duration.toNanos();
        boolean interrupted = false;
        boolean released = false;
        try {
            long left = duration.toNanos();
            while (!released && left > 0) {
                try {
                    released = latch.await(left, TimeUnit.NANOSECONDS);
                } catch (final InterruptedException e) {
                    interrupted = true;
                }
                left = deadline - System.nanoTime();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return released;
    }


    // --------------------------------------------------------------------------------


    private enum Mode {
        PASS,
        FAIL,
        HANG,
        DELAY
    }

    @FunctionalInterface
    private interface Condition {

        boolean holds();
    }
}
