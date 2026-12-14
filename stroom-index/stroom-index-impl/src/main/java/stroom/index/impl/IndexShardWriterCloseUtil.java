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

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.time.StroomDuration;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/// Helpers for closing index shard writers.
public final class IndexShardWriterCloseUtil {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardWriterCloseUtil.class);

    private static final long MAX_SLEEP_MS = 1_000;

    private IndexShardWriterCloseUtil() {
        // Static helpers only.
    }

    /// Wait for documents that are still being added to a writer to finish, so the writer can be closed.
    ///
    /// The wait ends early if the thread is interrupted, leaving the interrupt flag set.
    ///
    /// @param adding  The number of documents being added to the writer right now.
    /// @param timeout The longest to wait. Zero, or null, means wait without limit.
    /// @param writer  The writer being closed, used only in log messages.
    /// @return True if no documents are still being added, false if the wait timed out or was interrupted.
    public static boolean waitForAddsToFinish(final AtomicInteger adding,
                                              final StroomDuration timeout,
                                              final Object writer) {
        Objects.requireNonNull(adding);
        final boolean hasTimeout = timeout != null && !timeout.isZero();
        final long startNanos = System.nanoTime();

        while (adding.get() > 0) {
            final long remainingMs;
            if (hasTimeout) {
                final Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
                remainingMs = timeout.getDuration().minus(elapsed).toMillis();
                if (remainingMs <= 0) {
                    LOGGER.error(() -> LogUtil.message(
                            "Closing {} while {} document(s) are still being added, having waited {} for them " +
                            "to finish. Configure this with property stroom.index.writer.closeTimeout",
                            writer,
                            adding.get(),
                            timeout));
                    return false;
                }
            } else {
                remainingMs = MAX_SLEEP_MS;
            }

            LOGGER.debug(() -> LogUtil.message(
                    "Waiting for {} docs to finish being added before we can close {}",
                    adding.get(),
                    writer));
            try {
                Thread.sleep(Math.min(MAX_SLEEP_MS, remainingMs));
            } catch (final InterruptedException e) {
                LOGGER.debug(() -> "Interrupted waiting for docs to be added. " + writer);
                // Keep the interrupt for the caller.
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }
}
