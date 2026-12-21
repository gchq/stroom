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

    /// Reads the check or fix that is running.
    ///
    /// @return What is running, or empty if nothing is noted as running.
    Optional<RunningCheck> readRunning();

    /// Notes what is running, replacing what was.
    ///
    /// @param running What is running.
    void writeRunning(RunningCheck running);

    /// Notes that nothing is running.
    void clearRunning();

    /// A check or fix that is running.
    ///
    /// @param user         Who started it, as shown.
    /// @param startTimeMs  When it started.
    /// @param info         What it is doing.
    /// @param updateTimeMs When `info` was last written, so that one stopped by its node's end can be told.
    record RunningCheck(String user, long startTimeMs, String info, long updateTimeMs) {

    }
}
