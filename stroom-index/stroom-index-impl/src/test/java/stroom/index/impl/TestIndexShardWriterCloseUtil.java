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

import stroom.util.time.StroomDuration;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class TestIndexShardWriterCloseUtil {

    private static final Duration HANG_LIMIT = Duration.ofSeconds(10);

    @Test
    void testNothingBeingAdded() {
        final AtomicInteger adding = new AtomicInteger(0);

        assertThat(IndexShardWriterCloseUtil.waitForAddsToFinish(adding, StroomDuration.ofMinutes(1), "writer"))
                .isTrue();
    }

    @Test
    void testStuckAddTimesOut() {
        // Before #6226 close() waited here forever while holding the writer's lock.
        final AtomicInteger adding = new AtomicInteger(1);

        final CompletableFuture<Boolean> future = CompletableFuture.supplyAsync(() ->
                IndexShardWriterCloseUtil.waitForAddsToFinish(adding, StroomDuration.ofMillis(200), "writer"));

        assertThat(future).succeedsWithin(HANG_LIMIT)
                .isEqualTo(false);
    }

    @Test
    void testAddFinishingEndsWait() {
        final AtomicInteger adding = new AtomicInteger(1);

        final CompletableFuture<Boolean> future = CompletableFuture.supplyAsync(() ->
                IndexShardWriterCloseUtil.waitForAddsToFinish(adding, StroomDuration.ofMinutes(1), "writer"));
        adding.decrementAndGet();

        assertThat(future).succeedsWithin(HANG_LIMIT)
                .isEqualTo(true);
    }

    @Test
    void testZeroTimeoutWaitsWithoutLimit() {
        final AtomicInteger adding = new AtomicInteger(1);

        final CompletableFuture<Boolean> future = CompletableFuture.supplyAsync(() ->
                IndexShardWriterCloseUtil.waitForAddsToFinish(adding, StroomDuration.ZERO, "writer"));

        assertThat(future).failsWithin(Duration.ofMillis(300));
        adding.decrementAndGet();
        assertThat(future).succeedsWithin(HANG_LIMIT)
                .isEqualTo(true);
    }

    @Test
    void testNullTimeoutWaitsWithoutLimit() {
        final AtomicInteger adding = new AtomicInteger(1);

        final CompletableFuture<Boolean> future = CompletableFuture.supplyAsync(() ->
                IndexShardWriterCloseUtil.waitForAddsToFinish(adding, null, "writer"));

        assertThat(future).failsWithin(Duration.ofMillis(300));
        adding.decrementAndGet();
        assertThat(future).succeedsWithin(HANG_LIMIT)
                .isEqualTo(true);
    }

    @Test
    void testInterruptEndsWait() throws InterruptedException {
        final AtomicInteger adding = new AtomicInteger(1);
        final AtomicBoolean result = new AtomicBoolean(true);
        final AtomicBoolean interruptKept = new AtomicBoolean(false);

        final Thread thread = new Thread(() -> {
            result.set(IndexShardWriterCloseUtil.waitForAddsToFinish(adding, StroomDuration.ZERO, "writer"));
            interruptKept.set(Thread.currentThread().isInterrupted());
        });
        thread.start();
        thread.interrupt();
        thread.join(HANG_LIMIT.toMillis());

        assertThat(thread.isAlive())
                .isFalse();
        assertThat(result.get())
                .isFalse();
        assertThat(interruptKept.get())
                .isTrue();
    }
}
