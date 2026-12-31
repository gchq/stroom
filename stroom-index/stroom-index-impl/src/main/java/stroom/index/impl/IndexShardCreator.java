/*
 * Copyright 2024 Crown Copyright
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

import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.LuceneVersion;

import java.util.Set;

public interface IndexShardCreator {

    /// Makes a new shard, on a volume chosen as [#createIndexShard(IndexShardKey, String, Set, Set)] does with no
    /// volumes suspect or avoided.
    ///
    /// @param indexShardKey The index and partition.
    /// @param ownerNodeName The node that will own the shard.
    /// @return The new shard.
    default IndexShard createIndexShard(final IndexShardKey indexShardKey, final String ownerNodeName) {
        return createIndexShard(indexShardKey, ownerNodeName, Set.of(), Set.of());
    }

    /// Makes a new shard, on a volume that is not suspect, and not one to avoid while another of its kind can
    /// take it (D6, D7).
    ///
    /// @param indexShardKey    The index and partition.
    /// @param ownerNodeName    The node that will own the shard.
    /// @param suspectVolumeIds The volumes that get no new shards, as work on them has hung.
    /// @param avoidedVolumeIds The volumes that get the shard only if no other of their kind can, e.g. those on
    ///                         which a shard of the partition was marked CORRUPT in the last day.
    /// @return The new shard.
    IndexShard createIndexShard(IndexShardKey indexShardKey,
                                String ownerNodeName,
                                Set<Integer> suspectVolumeIds,
                                Set<Integer> avoidedVolumeIds);

    /**
     * Set the Lucene version we want to create index shards for.
     *
     * @param indexVersion
     */
    void setIndexVersion(LuceneVersion indexVersion);
}
