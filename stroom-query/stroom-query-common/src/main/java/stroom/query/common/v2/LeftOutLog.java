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

package stroom.query.common.v2;

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/// Logs the rows and values that are left out because they were an error, where they aren't part of a search that
/// can report them, as for a retention rule, a receipt rule, a processor filter or the store of a streaming rule.
/// The first of each reason is logged as a warning, and then, once every ten minutes, how many more there were, so
/// that a rule that is wrong for every row doesn't fill the log.
public final class LeftOutLog {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LeftOutLog.class);

    /// How often a condition's count is logged after its first error.
    static final Duration INTERVAL = Duration.ofMinutes(10);
    // The most reasons that are remembered, past which they are forgotten and logged again, so that conditions
    // made afresh, as with a time in them, can't use up the memory.
    private static final int MAX_REASONS = 1_000;

    private static final LeftOutLog INSTANCE = new LeftOutLog(System::currentTimeMillis);

    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    LeftOutLog(final LongSupplier clock) {
        this.clock = clock;
    }

    /// Logs a row or value that is left out because it was an error.
    ///
    /// @param reason  What was left out, and why, as `Rows left out as the condition 'Count = 5' was an error`.
    /// @param message The message of the error.
    public static void add(final String reason, final String message) {
        INSTANCE.log(reason, message);
    }

    /// Logs a row or value that is left out, if it is the first for the reason or ten minutes have passed since the
    /// last was logged, and otherwise counts it.
    ///
    /// @param reason  What was left out, and why.
    /// @param message The message of the error.
    /// @return The message logged, or null if it was only counted.
    String log(final String reason, final String message) {
        if (states.size() >= MAX_REASONS && !states.containsKey(reason)) {
            states.clear();
        }
        final long now = clock.getAsLong();
        final String[] logged = new String[1];
        states.compute(reason, (k, state) -> {
            if (state == null) {
                logged[0] = reason + ": " + message;
                return new State(now, 0);
            } else if (now - state.loggedMs >= INTERVAL.toMillis()) {
                logged[0] = reason + " in the last ten minutes: " + (state.count + 1) + ", the last: " + message;
                return new State(now, 0);
            }
            return new State(state.loggedMs, state.count + 1);
        });
        if (logged[0] != null) {
            LOGGER.warn(logged[0]);
        }
        return logged[0];
    }

    private record State(long loggedMs, long count) {

    }
}
