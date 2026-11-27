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

import jakarta.inject.Singleton;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/// The runs of processor tasks that are indexing on this node, so that a run that has been replaced can be
/// stopped before what it wrote is purged. A run that is never taken out, e.g. as its pipeline failed, goes
/// once nothing else refers to it.
@Singleton
public class IndexRunRegistry {

    private final Set<TaskIndexRunTracker> runs = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));

    /// Adds a run that has started, unless the same run of the task is already here, which happens only when a
    /// pipeline has more than one indexing filter. Two trackers of one run would share its rows, and either
    /// could remove a row the other relies on.
    ///
    /// @param run The run.
    /// @return False if the same run of the task was already here, so the run was not added.
    boolean add(final TaskIndexRunTracker run) {
        synchronized (runs) {
            final boolean present = runs.stream()
                    .anyMatch(other -> other.getTaskId() == run.getTaskId() && other.getRun() == run.getRun());
            if (present) {
                return false;
            }
            runs.add(run);
            return true;
        }
    }

    /// Takes out the run of a task that has ended.
    ///
    /// @param taskId The id of the task.
    /// @param run    The task's run count for the run.
    void remove(final long taskId, final int run) {
        runs.removeIf(tracker -> tracker.getTaskId() == taskId && tracker.getRun() == run);
    }

    /// Finds the runs of a task that have written to a shard.
    ///
    /// @param indexShardId The id of the shard.
    /// @param taskId       The id of the task.
    /// @return The runs.
    List<TaskIndexRunTracker> findWriting(final long indexShardId, final long taskId) {
        synchronized (runs) {
            return runs.stream()
                    .filter(run -> run.getTaskId() == taskId && run.hasWrittenTo(indexShardId))
                    .toList();
        }
    }
}
