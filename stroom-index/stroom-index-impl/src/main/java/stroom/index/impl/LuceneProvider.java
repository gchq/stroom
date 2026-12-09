/*
 * Copyright 2023 Crown Copyright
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

import stroom.docref.DocRef;
import stroom.index.shared.IndexShard;
import stroom.index.shared.LuceneVersion;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.QueryKey;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;

public interface LuceneProvider {

    LuceneShardSearcher createLuceneShardSearcher(DocRef indexDocRef,
                                                  IndexFieldCache indexFieldCache,
                                                  ExpressionOperator expression,
                                                  DateTimeSettings dateTimeSettings,
                                                  QueryKey queryKey);

    HighlightProvider createHighlightProvider();

    /// Makes the plan of what an index searches exactly, what it narrows, which Stroom checks, and what it leaves to
    /// Stroom's check alone.
    ///
    /// @param indexDocRef     The index.
    /// @param indexFieldCache The fields of the index.
    /// @return The plan.
    IndexSearchPlan createSearchPlan(DocRef indexDocRef, IndexFieldCache indexFieldCache);

    IndexShardWriter createIndexShardWriter(IndexShard indexShard,
                                            int maxDocumentCount);

    IndexSystemInfoProvider getIndexSystemInfoProvider();

    LuceneVersion getLuceneVersion();
}
