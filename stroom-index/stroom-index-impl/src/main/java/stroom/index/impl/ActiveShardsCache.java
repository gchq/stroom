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

public interface ActiveShardsCache {

    ActiveShards get(IndexShardKey indexShardKey);

    /// Drops the shards in use for every partition of an index, e.g. as its settings have changed, so that
    /// they are loaded again with the new settings when next used.
    ///
    /// @param indexUuid The index.
    void invalidate(String indexUuid);

    /// Drops the shards in use for every partition of every index.
    void clear();
}
