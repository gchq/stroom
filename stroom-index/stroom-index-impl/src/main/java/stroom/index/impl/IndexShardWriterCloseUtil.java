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

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/// Helpers for closing index shard writers.
public final class IndexShardWriterCloseUtil {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardWriterCloseUtil.class);

    static final Duration DEFAULT_WARN_INTERVAL = Duration.ofMinutes(1);
    private static final long MAX_SLEEP_MS = 1_000;

    private IndexShardWriterCloseUtil() {
        // Static helpers only.
    }

    /// Wait for documents that are still being added to a writer to finish, so the writer can be closed.
    ///
    /// Lucene must not close a writer while documents are being added to it, so there is no time limit,
    /// and an interrupt does not end the wait either. A warning is logged every minute while the wait goes
    /// on, so a stuck close can be seen.
    ///
    /// The thread's interrupt flag is cleared, because Lucene's close writes through interruptible file
    /// channels and would fail with it set. The caller must set the flag again, with
    /// `Thread.currentThread().interrupt()`, once it has finished closing, if this returns true.
    ///
    /// @param adding The number of documents being added to the writer right now.
    /// @param writer The writer being closed, used only in log messages.
    /// @return True if the thread was interrupted, before or during the wait.
    public static boolean waitForAddsToFinish(final AtomicInteger adding,
                                              final Object writer) {
        return waitForAddsToFinish(adding, writer, DEFAULT_WARN_INTERVAL);
    }

    /// As {@link #waitForAddsToFinish(AtomicInteger, Object)}, with the time between warnings given.
    ///
    /// @param adding       The number of documents being added to the writer right now.
    /// @param writer       The writer being closed, used only in log messages.
    /// @param warnInterval How often to log a warning while the wait goes on.
    /// @return True if the thread was interrupted, before or during the wait.
    static boolean waitForAddsToFinish(final AtomicInteger adding,
                                       final Object writer,
                                       final Duration warnInterval) {
        Objects.requireNonNull(adding);
        Objects.requireNonNull(warnInterval);
        final long startNanos = System.nanoTime();
        long nextWarnNanos = startNanos + warnInterval.toNanos();
        // Clear any interrupt now, so it can't make the close fail.
        boolean interrupted = Thread.interrupted();

        while (adding.get() > 0) {
            final long nowNanos = System.nanoTime();
            if (nowNanos - nextWarnNanos >= 0) {
                final Duration waited = Duration.ofNanos(nowNanos - startNanos);
                LOGGER.warn(() -> LogUtil.message(
                        "Closing {} has waited {} for {} document(s) still being added to it",
                        writer,
                        waited,
                        adding.get()));
                nextWarnNanos = nowNanos + warnInterval.toNanos();
            } else {
                LOGGER.debug(() -> LogUtil.message(
                        "Waiting for {} docs to finish being added before we can close {}",
                        adding.get(),
                        writer));
            }

            try {
                Thread.sleep(Math.min(MAX_SLEEP_MS, Math.max(1, warnInterval.toMillis())));
            } catch (final InterruptedException e) {
                // Closing now would lose the documents being added, so keep waiting.
                LOGGER.debug(() -> "Interrupted waiting for docs to be added, still waiting. " + writer);
                interrupted = true;
            }
        }
        return interrupted;
    }
}
