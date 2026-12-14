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

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestIndexShardWriterCloseUtil {

    private static final Duration HANG_LIMIT = Duration.ofSeconds(10);

    @Test
    void testNothingBeingAdded() {
        final AtomicInteger adding = new AtomicInteger(0);

        assertThat(CompletableFuture.runAsync(() ->
                IndexShardWriterCloseUtil.waitForAddsToFinish(adding, "writer")))
                .succeedsWithin(HANG_LIMIT);
    }

    @Test
    void testAddFinishingEndsWait() {
        final AtomicInteger adding = new AtomicInteger(1);

        final CompletableFuture<Void> future = CompletableFuture.runAsync(() ->
                IndexShardWriterCloseUtil.waitForAddsToFinish(adding, "writer"));
        adding.decrementAndGet();

        assertThat(future).succeedsWithin(HANG_LIMIT);
    }

    @Test
    void testKeepsWaitingPastWarnings() {
        // Lucene must not close while docs are being added, so warnings never end the wait.
        final AtomicInteger adding = new AtomicInteger(1);

        final CompletableFuture<Void> future = CompletableFuture.runAsync(() ->
                IndexShardWriterCloseUtil.waitForAddsToFinish(adding, "writer", Duration.ofMillis(20)));

        assertThat(future).failsWithin(Duration.ofMillis(300));
        adding.decrementAndGet();
        assertThat(future).succeedsWithin(HANG_LIMIT);
    }

    @Test
    void testInterruptDoesNotEndWait() throws InterruptedException {
        // An interrupt must not let the writer close while a doc is still being added.
        final AtomicInteger adding = new AtomicInteger(1);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicBoolean interruptKept = new AtomicBoolean(false);

        final Thread thread = new Thread(() -> {
            IndexShardWriterCloseUtil.waitForAddsToFinish(adding, "writer");
            interruptKept.set(Thread.currentThread().isInterrupted());
            finished.set(true);
        });
        thread.start();
        thread.interrupt();

        // Still waiting after the interrupt.
        thread.join(300);
        assertThat(finished.get())
                .isFalse();

        adding.decrementAndGet();
        thread.join(HANG_LIMIT.toMillis());
        assertThat(finished.get())
                .isTrue();
        assertThat(interruptKept.get())
                .isTrue();
    }

    @Test
    void testNullAddingRejected() {
        assertThatThrownBy(() -> IndexShardWriterCloseUtil.waitForAddsToFinish(null, "writer"))
                .isInstanceOf(NullPointerException.class);
    }
}
