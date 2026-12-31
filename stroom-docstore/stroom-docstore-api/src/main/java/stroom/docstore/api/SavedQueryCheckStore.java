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

package stroom.docstore.api;

import java.util.Optional;
import java.util.function.UnaryOperator;

/// Keeps the last result of the check of what is saved for StroomQL, and the check or fix that is running, if one
/// is, so that every node shows the same and the result is kept through a restart.
public interface SavedQueryCheckStore {

    /// Reads the last result.
    ///
    /// @return The last result, as it was written, or empty if no check has been kept.
    Optional<String> readResult();

    /// Replaces the last result.
    ///
    /// @param result The result.
    void writeResult(String result);

    /// Changes the last result in one transaction, holding its row while it does, so that two changes made at
    /// once don't lose either.
    ///
    /// @param update Given the last result, or null if none has been kept, and gives the new one.
    void updateResult(UnaryOperator<String> update);

    /// Reads the check or fix that is running.
    ///
    /// @return What is running, or empty if nothing is noted as running.
    Optional<RunningCheck> readRunning();

    /// Notes that a check or fix is running, unless another is: nothing is noted as running, or what is noted
    /// was last updated at or before `staleBeforeMs`, when its node is taken to have ended.
    ///
    /// @param running       What is starting.
    /// @param staleBeforeMs The time at or before which what is noted is taken to have ended.
    /// @return Whether it was noted, so may run.
    boolean claimRunning(RunningCheck running, long staleBeforeMs);

    /// Notes what a check or fix that is running is doing, if it is still the one noted.
    ///
    /// @param running What it is doing, with the start time it was claimed with.
    void updateRunning(RunningCheck running);

    /// Notes that a check or fix has ended, if it is still the one noted.
    ///
    /// @param startTimeMs The start time it was claimed with.
    void clearRunning(long startTimeMs);

    /// A check or fix that is running.
    ///
    /// @param user         Who started it, as shown.
    /// @param startTimeMs  When it started, which tells it from another.
    /// @param info         What it is doing.
    /// @param updateTimeMs When `info` was last written, so that one stopped by its node's end can be told.
    record RunningCheck(String user, long startTimeMs, String info, long updateTimeMs) {

    }
}
