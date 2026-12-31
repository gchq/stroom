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

import stroom.index.shared.IndexException;

/// Thrown when a shard's writer can't be opened for now, though nothing is wrong with the shard, e.g. as
/// another node holds its lease or the close of its last writer has still to be recorded. The shard is worth
/// waiting for, so it is not a reason to make a new shard.
public class ShardBusyException extends IndexException {

    private final boolean awaitingPermit;

    /// Creates the exception.
    ///
    /// @param message What happened.
    public ShardBusyException(final String message) {
        this(message, false);
    }

    /// Creates the exception.
    ///
    /// @param message        What happened.
    /// @param awaitingPermit Whether the shard is busy as its open or close waits for a permit, which may take
    ///                       up to `flushTimeout` while other writers close (D4).
    public ShardBusyException(final String message, final boolean awaitingPermit) {
        super(message);
        this.awaitingPermit = awaitingPermit;
    }

    /// @return True if the shard is busy as its open or close waits for a permit.
    public boolean isAwaitingPermit() {
        return awaitingPermit;
    }
}
