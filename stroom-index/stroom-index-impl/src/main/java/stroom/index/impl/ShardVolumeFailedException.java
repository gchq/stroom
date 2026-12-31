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

/// Thrown when a shard with no documents, e.g. one just made, can't be opened as its volume can't be read or
/// written, e.g. as it is not mounted. With nothing in it to keep, the shard leaves its partition's chosen
/// shards at fault, so that the next shard made avoids its volume, and it still counts towards the most that
/// may be made, so a volume that stays broken can't make shards without end. It is not marked corrupt, as the
/// shard itself may be fine once its volume is back.
public class ShardVolumeFailedException extends ShardBrokenException {

    /// Creates the exception.
    ///
    /// @param message Which shard, and why.
    /// @param cause   The failure of its volume.
    public ShardVolumeFailedException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
