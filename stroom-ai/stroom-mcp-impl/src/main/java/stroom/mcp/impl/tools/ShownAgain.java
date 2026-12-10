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

package stroom.mcp.impl.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// Why a table the user was shown is shown again, as it is, before its confirmation form: the confirming call
/// started longer after the table was shown than its form may follow it. Said in the result (decided with the user
/// 2026-12-07: an explanation, no fallback; seen in an external /mcp onboarding, where the agent took the same
/// table shown again and again for forms not round-tripping in its client).
final class ShownAgain {

    /// How long a table shown stays in view for the form that follows it: past it, the table is shown again first.
    static final long SHOWN_FRESH_MS = 90_000;

    private static final long MS_A_SECOND = 1_000L;
    private static final long SECONDS_A_MINUTE = 60L;
    private static final long SECONDS_AN_HOUR = 3_600L;

    private ShownAgain() {
        // Static methods only.
    }

    /// @param shownAtMs When the table was shown, in epoch milliseconds (stamped just before its result returned).
    /// @param startedMs When the call that would ask the form started, before its own work.
    /// @return True if the table was shown within [#SHOWN_FRESH_MS] of the call's start, however long its work takes.
    static boolean fresh(final long shownAtMs, final long startedMs) {
        return startedMs - shownAtMs <= SHOWN_FRESH_MS;
    }

    /// @param shownAtMs When the table was shown, in epoch milliseconds.
    /// @param startedMs When the call that would ask the form started.
    /// @return How long before the call's start the table was shown, where that was longer ago than
    /// [#SHOWN_FRESH_MS]; else empty.
    static Optional<Long> late(final long shownAtMs, final long startedMs) {
        final long elapsed = startedMs - shownAtMs;
        return elapsed > SHOWN_FRESH_MS
                ? Optional.of(elapsed)
                : Optional.empty();
    }

    /// @param elapsedMs   The time from the table's showing to the confirming call's start, in milliseconds.
    /// @param freshMs     The most that time may be for the form to follow, in milliseconds.
    /// @param confirm     The confirming call to make again, e.g. `catalogue_event_types build=X confirm=true`.
    /// @param shownByChat Whether Stroom AI's chat shows the table itself (its hint then says what to call).
    /// @return One sentence, ending in a space, saying why the table is shown again, e.g. `Shown again: 4 min 10 s
    /// passed since it was shown, more than 90 s; show it and call X straight after, in the same turn. `
    static String why(final long elapsedMs, final long freshMs, final String confirm, final boolean shownByChat) {
        final String why = "Shown again: " + duration(elapsedMs) + " passed since it was shown, more than "
                           + freshMs / MS_A_SECOND + " s";
        return shownByChat
                ? why + ". "
                : why + "; show it and call " + confirm + " straight after, in the same turn. ";
    }

    /// @param ms A duration in milliseconds.
    /// @return It readably, to the second (to the minute from an hour), e.g. `4 min 10 s`, `45 s`, `1 h 5 min`.
    static String duration(final long ms) {
        final long seconds = Math.max(0L, Math.round((double) ms / MS_A_SECOND));
        final long hours = seconds / SECONDS_AN_HOUR;
        final long minutes = seconds % SECONDS_AN_HOUR / SECONDS_A_MINUTE;
        final long rest = seconds % SECONDS_A_MINUTE;
        final List<String> parts = new ArrayList<>();
        if (hours > 0) {
            parts.add(hours + " h");
        }
        if (minutes > 0) {
            parts.add(minutes + " min");
        }
        if (hours == 0 && (rest > 0 || parts.isEmpty())) {
            parts.add(rest + " s");
        }
        return String.join(" ", parts);
    }
}
