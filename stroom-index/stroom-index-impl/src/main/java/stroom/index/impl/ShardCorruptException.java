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

/// Thrown when a shard is found to be unusable because of what is in it, e.g. Lucene finds its index corrupt,
/// or the data it should hold has gone. The shard is marked as corrupt, with this exception's message as the
/// reason, and is never written to again.
public class ShardCorruptException extends ShardBrokenException {

    /// Creates the exception.
    ///
    /// @param message What is wrong with the shard, which is kept as the reason it is corrupt.
    public ShardCorruptException(final String message) {
        super(message);
    }

    /// Creates the exception.
    ///
    /// @param message What is wrong with the shard, which is kept as the reason it is corrupt.
    /// @param cause   What found it, e.g. Lucene's exception.
    public ShardCorruptException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
