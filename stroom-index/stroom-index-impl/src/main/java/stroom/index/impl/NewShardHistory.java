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

import stroom.index.shared.IndexShardKey;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/// When this node made each counted new shard of each partition, in the window that limits how many are made.
/// Kept apart from the shards in use for a partition, which are made again whenever they are dropped, e.g. as
/// the index changes or as they age out of their cache, so that doing so does not start the window again.
class NewShardHistory {

    private final Map<IndexShardKey, Deque<Long>> madeMs = new HashMap<>();

    /// Records a new shard of a partition, unless as many as allowed have been made in the window.
    ///
    /// @param indexShardKey The index and partition.
    /// @param nowMs         The time now, in epoch milliseconds.
    /// @param window        The window in which at most `max` shards are made.
    /// @param max           The most shards that may be made in the window.
    /// @return True if the shard may be made, and has been recorded.
    synchronized boolean tryRecord(final IndexShardKey indexShardKey,
                                   final long nowMs,
                                   final Duration window,
                                   final int max) {
        forgetOlderThan(nowMs - window.toMillis());
        final Deque<Long> times = madeMs.computeIfAbsent(indexShardKey, k -> new ArrayDeque<>());
        if (times.size() >= max) {
            return false;
        }
        times.addLast(nowMs);
        return true;
    }

    /// @param indexShardKey The index and partition.
    /// @param nowMs         The time now, in epoch milliseconds.
    /// @param window        The window.
    /// @return How many shards of the partition are recorded as made in the window.
    synchronized int count(final IndexShardKey indexShardKey, final long nowMs, final Duration window) {
        forgetOlderThan(nowMs - window.toMillis());
        final Deque<Long> times = madeMs.get(indexShardKey);
        return times == null
                ? 0
                : times.size();
    }

    // Partitions with nothing left in the window are dropped, so that e.g. daily partitions are not kept for
    // good. New shards are rare, so going through them all each time costs little.
    private void forgetOlderThan(final long oldestMs) {
        madeMs.values().removeIf(times -> {
            while (!times.isEmpty() && times.peekFirst() <= oldestMs) {
                times.removeFirst();
            }
            return times.isEmpty();
        });
    }
}
