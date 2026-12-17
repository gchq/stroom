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

/// A call to a shard's files that has not yet returned, made by a writer, an open, a prune, a second look or a
/// search through the slot's directory, from which the slot sees that its work has hung (D2). Only file calls
/// are timed, as the database work and waits around them can be slow while the volume is healthy.
///
/// @param sync       True for a sync, which may take up to `flushTimeout`, false for a read or a write, which
///                   may take up to `busyShardWait`.
/// @param startNanos When the call was made, on [System#nanoTime()].
public record FileCall(boolean sync, long startNanos) {

    /// Says whether the call has been in flight for longer than its limit.
    ///
    /// @param nowNanos       The time now, on [System#nanoTime()].
    /// @param readWriteLimit The limit for a read or a write.
    /// @param syncLimit      The limit for a sync.
    /// @return True if it has hung.
    public boolean isHung(final long nowNanos, final Duration readWriteLimit, final Duration syncLimit) {
        final Duration limit = sync
                ? syncLimit
                : readWriteLimit;
        return nowNanos - startNanos > limit.toNanos();
    }
}
