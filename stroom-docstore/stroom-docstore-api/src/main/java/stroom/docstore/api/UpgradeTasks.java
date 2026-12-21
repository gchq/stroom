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

/// The tasks that are due to run once after an upgrade, such as fixing what is saved when the rules that read it
/// change. A migration of the database notes that a task is due, and the task notes that it is done when it has run,
/// so that it runs once, on the first node to start.
public interface UpgradeTasks {

    /// Whether a task is due to run.
    ///
    /// @param name The name of the task.
    /// @return Whether it is due.
    boolean isDue(String name);

    /// Notes that a task has run, so is no longer due.
    ///
    /// @param name The name of the task.
    void done(String name);
}
