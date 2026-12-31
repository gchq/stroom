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

import stroom.index.shared.IndexShardKey;
import stroom.index.shared.LuceneIndexDoc;

public interface ActiveShardsCache {

    ActiveShards get(IndexShardKey indexShardKey);

    /// Drops the shards in use for every partition of an index, e.g. as its settings have changed, so that
    /// they are loaded again with the new settings when next used.
    ///
    /// @param indexUuid The index.
    void invalidate(String indexUuid);

    /// Drops the shards in use for the partitions of an index whose settings for them have changed, e.g.
    /// shards per partition or the most documents per shard, so that they are chosen again with the new ones.
    /// Others are kept, with what they know, e.g. which shards have been found full.
    ///
    /// @param luceneIndexDoc The index, as it now is.
    void invalidateIfChanged(LuceneIndexDoc luceneIndexDoc);

    /// Drops the shards in use for every partition of every index.
    void clear();

    /// Has the shards of a partition chosen again soon, if it is in use, e.g. as one of its shards has been
    /// deleted.
    ///
    /// @param indexUuid The index.
    /// @param partition The partition's name.
    default void chooseAgain(final String indexUuid, final String partition) {
        // Nothing is in use.
    }
}
