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

package stroom.ai.impl.tools;

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/// A call's progress passed on at most once an interval: a report within the interval of the last one sent is held,
/// and the latest held is sent once the interval is up, so the last thing a call said is always shown, never a count
/// it has moved on from (seen in chat 197: "Read the Events XML of 40616 of 40616 event(s)" stayed on screen through
/// the steps after it, as what they said came within the interval and was dropped). Nothing is sent once closed.
public final class ThrottledProgress implements ToolProgress, AutoCloseable {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ThrottledProgress.class);

    // Sends the held reports of every call, on one daemon thread.
    private static final ScheduledExecutorService HELD = Executors.newSingleThreadScheduledExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "Tool call held progress");
        thread.setDaemon(true);
        return thread;
    });

    private final ToolProgress target;
    private final long intervalMs;
    private final LongSupplier clock;
    private final ScheduledExecutorService scheduler;
    private long sentMs = Long.MIN_VALUE;
    private String held;
    private boolean scheduled;
    private boolean closed;

    /// @param target     Where the reports go.
    /// @param intervalMs The least time between two reports sent, in milliseconds.
    /// @param clock      The time now, in milliseconds (for tests).
    /// @param scheduler  Sends a held report once the interval is up (for tests).
    ThrottledProgress(final ToolProgress target,
                      final long intervalMs,
                      final LongSupplier clock,
                      final ScheduledExecutorService scheduler) {
        this.target = Objects.requireNonNullElse(target, ToolProgress.NONE);
        this.intervalMs = Math.max(0, intervalMs);
        this.clock = clock;
        this.scheduler = scheduler;
    }

    /// @param target     Where the reports go.
    /// @param intervalMs The least time between two reports sent, in milliseconds.
    /// @return A progress that sends to the target at most once the interval, the latest report last.
    public static ThrottledProgress of(final ToolProgress target, final long intervalMs) {
        return new ThrottledProgress(target, intervalMs, System::currentTimeMillis, HELD);
    }

    /// Sends the message now if the interval since the last one sent is up; else holds it (in place of any held
    /// before) to be sent when it is.
    ///
    /// @param message How the call is getting on.
    @Override
    public synchronized void report(final String message) {
        if (closed || message == null) {
            return;
        }
        final long nowMs = clock.getAsLong();
        final long sinceMs = nowMs - sentMs;
        if (sentMs == Long.MIN_VALUE || sinceMs >= intervalMs) {
            held = null;
            send(message, nowMs);
            return;
        }
        held = message;
        if (!scheduled) {
            scheduled = true;
            scheduler.schedule(this::sendHeld, intervalMs - sinceMs, TimeUnit.MILLISECONDS);
        }
    }

    /// Sends nothing more, a report held included: for the end of the call.
    @Override
    public synchronized void close() {
        closed = true;
        held = null;
    }

    // The latest held report, once the interval is up.
    private synchronized void sendHeld() {
        scheduled = false;
        if (closed || held == null) {
            return;
        }
        final String message = held;
        held = null;
        send(message, clock.getAsLong());
    }

    // Sent with the lock held, so the reports go in the order they were made; never fails the call.
    private void send(final String message, final long nowMs) {
        sentMs = nowMs;
        try {
            target.report(message);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Progress not sent ({}): {}", message, e.getMessage()), e);
        }
    }
}
