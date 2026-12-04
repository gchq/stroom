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

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// For tests that long work stops promptly part way, from either of the call's stops ([ToolDeadline]): the chat's
/// Stop (the run's stop flag) and an MCP client's cancel (the serving thread interrupted). Each signal is given
/// after the work has checked for a stop a number of times, so the stop lands mid-phase, not at its start.
public final class StopSignals {

    private StopSignals() {
        // Static only.
    }

    /// Asserts that work ends as stopped at its next check once the run's stop flag is set, after it has checked
    /// `checks` times.
    ///
    /// @param checks How many checks the work makes before the stop.
    /// @param work   The work.
    public static void assertStopsOnRunStop(final int checks, final Supplier<?> work) {
        final AtomicInteger asked = new AtomicInteger();
        final BooleanSupplier stop = () -> asked.incrementAndGet() > checks;
        assertThatThrownBy(() -> ToolDeadline.stoppable(stop, work))
                .isInstanceOf(TaskTerminatedException.class);
        // It checked past the start, and stopped at the first check after the flag was set.
        assertThat(asked.get()).isEqualTo(checks + 1);
    }

    /// Asserts that work ends as stopped at its next check once the thread is interrupted (as an MCP client's cancel
    /// interrupts it), after it has checked `checks` times.
    ///
    /// @param checks How many checks the work makes before the interrupt.
    /// @param work   The work.
    public static void assertStopsOnInterrupt(final int checks, final Supplier<?> work) {
        final AtomicInteger asked = new AtomicInteger();
        // Counts the checks through a stop flag that is never set, interrupting the thread at the last.
        final BooleanSupplier counting = () -> {
            if (asked.incrementAndGet() == checks) {
                Thread.currentThread().interrupt();
            }
            return false;
        };
        try {
            assertThatThrownBy(() -> ToolDeadline.stoppable(counting, work))
                    .isInstanceOf(TaskTerminatedException.class);
            // The interrupt was seen by the next check, before the flag was asked again.
            assertThat(asked.get()).isEqualTo(checks);
        } finally {
            Thread.interrupted();
        }
    }

    /// Asserts both: work ends as stopped part way from the run's stop flag and from an interrupt.
    ///
    /// @param checks How many checks the work makes before each stop.
    /// @param work   Makes the work, afresh for each stop.
    public static void assertStopsOnEither(final int checks, final Supplier<Supplier<?>> work) {
        assertStopsOnRunStop(checks, work.get());
        assertStopsOnInterrupt(checks, work.get());
    }

    /// Asserts that work checks for a stop as it goes (at least twice), and ends as stopped half way through its
    /// checks from the run's stop flag and from an interrupt.
    ///
    /// @param work Makes the work, afresh for each run of it.
    public static void assertStopsMidway(final Supplier<Supplier<?>> work) {
        final int total = checksMade(work.get());
        assertThat(total).as("checks for a stop").isGreaterThanOrEqualTo(2);
        assertStopsOnEither(total / 2, work);
    }

    /// @param work The work.
    /// @return How many times it checks for a stop when it runs to the end.
    public static int checksMade(final Supplier<?> work) {
        final AtomicInteger asked = new AtomicInteger();
        ToolDeadline.stoppable(() -> {
            asked.incrementAndGet();
            return false;
        }, work);
        return asked.get();
    }
}
