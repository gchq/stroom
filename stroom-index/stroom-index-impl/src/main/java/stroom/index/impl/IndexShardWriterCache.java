/*
 * Copyright 2016-2025 Crown Copyright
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

import java.util.Optional;

public interface IndexShardWriterCache {

    Optional<IndexShardWriter> getIfPresent(long indexShardId);

    /// Get the open writer for an index shard, opening one if there isn't one.
    ///
    /// This never waits for an earlier writer of the shard to close. If the shard is busy, for example
    /// while its earlier writer is still closing, it throws {@link IndexShardBusyException} straight away.
    /// Callers should try again later or use another shard. It may wait while another thread opens the
    /// same shard.
    ///
    /// @param indexShardId The id of the index shard.
    /// @return The open writer for the shard.
    /// @throws IndexShardBusyException If the shard can't be opened yet because it is busy.
    IndexShardWriter getOrOpenWriter(long indexShardId);

    /// Whether the index shard has a writer that is open or still closing, so its files are in use.
    ///
    /// This includes writers the cache no longer holds, such as one whose close is queued or running.
    ///
    /// @param indexShardId The id of the index shard.
    /// @return True if the shard's files are in use by a writer.
    boolean isOpen(long indexShardId);

    void flush(long indexShardId);

    void flushAll();

    void delete(long indexShardId);

    void sweep();

    /// Close a writer and remove it from the cache, if the cache still holds that writer.
    ///
    /// A newer writer the cache holds for the same shard is left alone.
    ///
    /// @param indexShardWriter The writer to close.
    /// @return True if this was the shard's open writer, even if the cache no longer held it. False if it was
    /// stale, as it had already been closed or replaced.
    boolean close(IndexShardWriter indexShardWriter);

    void shutdown();
}
