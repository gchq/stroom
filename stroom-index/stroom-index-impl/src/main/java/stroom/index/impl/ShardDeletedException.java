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

/// Thrown when a shard is found to have been deleted, so it is never written to again. Unlike other broken
/// shards, nothing is wrong, so the shard that takes its place is not counted against the most that may be
/// made for its partition.
public class ShardDeletedException extends ShardBrokenException {

    /// Creates the exception.
    ///
    /// @param message Which shard has been deleted.
    public ShardDeletedException(final String message) {
        super(message);
    }
}
