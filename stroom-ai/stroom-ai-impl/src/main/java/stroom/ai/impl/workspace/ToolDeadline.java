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

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/// A time limit on a tool call, for work that could otherwise run for a very long time (e.g. a search with a
/// pattern that backtracks badly, or a large table step), and the call's stop. Both are held per thread;
/// long-running code calls {@link #check()} as it goes, and pattern matching checks it through
/// [DeadlineCharSequence].
///
/// A call is stopped in one of two ways, both seen by [#check()] and [#checkStop()]: the chat's Stop sets its run's
/// stop flag (held per thread by [#stoppable(BooleanSupplier, Supplier)] where a built-in tool's call starts in a
/// chat run), interrupting nothing; an MCP client's cancel interrupts the thread serving the call. Work handed to
/// another thread is wrapped by [#carried(Callable)] so it sees both too.
///
/// Time spent waiting for the user (see [#paused(Supplier)]) doesn't count against a limit: the limits are kept in
/// the thread's working time, the time since its first limit was set less the time it has spent paused.
public final class ToolDeadline {

    private static final ThreadLocal<Long> DEADLINE_NANOS = new ThreadLocal<>();
    // How long the thread has spent paused, in nanoseconds, while it has had a limit.
    private static final ThreadLocal<Long> PAUSED_NANOS = new ThreadLocal<>();
    // True once the call the thread works on has been stopped (the chat's Stop), if it can be.
    private static final ThreadLocal<BooleanSupplier> STOP = new ThreadLocal<>();

    private ToolDeadline() {
        // Static only.
    }

    /// Does some work with a time limit. A limit already in force (e.g. for a pipeline of tool steps) is kept if
    /// it is sooner.
    ///
    /// @param limit The time limit.
    /// @param work  The work.
    /// @param <T>   The type of the result.
    /// @return The result.
    /// @throws ToolTimeoutException if the work runs past the limit.
    public static <T> T run(final Duration limit, final Supplier<T> work) {
        final Long previous = DEADLINE_NANOS.get();
        if (previous == null) {
            PAUSED_NANOS.set(0L);
        }
        final long deadline = workingNanos() + limit.toNanos();
        DEADLINE_NANOS.set(previous != null && previous - deadline < 0
                ? previous
                : deadline);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                DEADLINE_NANOS.remove();
                PAUSED_NANOS.remove();
            } else {
                DEADLINE_NANOS.set(previous);
            }
        }
    }

    /// Does some work that waits for the user (e.g. a form they fill in), so that the time it takes doesn't count
    /// against the time limits in force: they are pushed back by as long as it took.
    ///
    /// @param work The work.
    /// @param <T>  The type of the result.
    /// @return The result.
    public static <T> T paused(final Supplier<T> work) {
        final long start = System.nanoTime();
        try {
            return work.get();
        } finally {
            final Long paused = PAUSED_NANOS.get();
            if (paused != null) {
                PAUSED_NANOS.set(paused + (System.nanoTime() - start));
            }
        }
    }

    /// Does some work that stops when it is asked to (the chat's Stop): [#check()] and [#checkStop()] then throw
    /// [TaskTerminatedException]. A stop already in force (e.g. the run's, for a call within it) is kept as well.
    ///
    /// @param stopped True once the work is to stop.
    /// @param work    The work.
    /// @param <T>     The type of the result.
    /// @return The result.
    public static <T> T stoppable(final BooleanSupplier stopped, final Supplier<T> work) {
        final BooleanSupplier previous = STOP.get();
        STOP.set(previous == null
                ? stopped
                : () -> previous.getAsBoolean() || stopped.getAsBoolean());
        try {
            return work.get();
        } finally {
            if (previous == null) {
                STOP.remove();
            } else {
                STOP.set(previous);
            }
        }
    }

    /// Wraps work to be run on another thread (a pool's worker, a virtual thread) so that it sees the stops of the
    /// call this thread works on: the stop flag in force here, and this thread's interrupt (an MCP client's
    /// cancel), each seen there as a stop. The time limit isn't carried: a worker keeps to the limit it is given.
    ///
    /// @param work The work.
    /// @param <T>  The type of its result.
    /// @return The work, to run on the other thread.
    public static <T> Callable<T> carried(final Callable<T> work) {
        final BooleanSupplier stop = STOP.get();
        final Thread caller = Thread.currentThread();
        final BooleanSupplier stopped = () -> caller.isInterrupted() || (stop != null && stop.getAsBoolean());
        return () -> {
            final BooleanSupplier previous = STOP.get();
            STOP.set(stopped);
            try {
                return work.call();
            } finally {
                if (previous == null) {
                    STOP.remove();
                } else {
                    STOP.set(previous);
                }
            }
        };
    }

    /// @return True once the call this thread works on has been stopped: by the chat's Stop (the stop flag in force,
    /// see [#stoppable(BooleanSupplier, Supplier)]) or by an interrupt (an MCP client's cancel).
    public static boolean stopRequested() {
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        final BooleanSupplier stop = STOP.get();
        return stop != null && stop.getAsBoolean();
    }

    /// A cheap check of the call's stop alone, for long in-memory loops (an event, a person or an iteration at a
    /// time) whose time is the call's own business: unlike [#check()] it doesn't look at the time limit.
    ///
    /// @throws TaskTerminatedException if the call has been stopped (see [#stopRequested()]).
    public static void checkStop() {
        if (stopRequested()) {
            throw new TaskTerminatedException();
        }
    }

    /// @throws TaskTerminatedException if the call has been stopped by the chat's Stop (the stop flag in force).
    /// @throws ToolTimeoutException    if the current work has run past its time limit, or the thread has been
    ///                                 interrupted (e.g. an MCP client cancelled the call).
    public static void check() {
        final BooleanSupplier stop = STOP.get();
        if (stop != null && stop.getAsBoolean()) {
            throw new TaskTerminatedException();
        }
        final Long deadline = DEADLINE_NANOS.get();
        if (deadline != null && workingNanos() - deadline > 0) {
            throw new ToolTimeoutException();
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new ToolTimeoutException();
        }
    }

    /// @return How long the current work has left before its time limit (zero once past it), or empty if it has
    /// no time limit.
    public static Optional<Duration> remaining() {
        final Long deadline = DEADLINE_NANOS.get();
        if (deadline == null) {
            return Optional.empty();
        }
        return Optional.of(Duration.ofNanos(Math.max(0L, deadline - workingNanos())));
    }

    // The time now, less the time the thread has spent paused.
    private static long workingNanos() {
        final Long paused = PAUSED_NANOS.get();
        return System.nanoTime() - (paused == null
                ? 0L
                : paused);
    }
}
