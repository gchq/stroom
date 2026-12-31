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

package stroom.index.lucene553;

import stroom.docref.DocRef;
import stroom.index.impl.FileCalls;
import stroom.index.impl.HighlightProvider;
import stroom.index.impl.IndexShardWriter;
import stroom.index.impl.IndexSystemInfoProvider;
import stroom.index.impl.LuceneProvider;
import stroom.index.impl.LuceneShardSearcher;
import stroom.index.shared.IndexShard;
import stroom.index.shared.LuceneVersion;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.QueryKey;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
class Lucene553Provider implements LuceneProvider {

    private final Lucene553HighlightProvider highlightProvider;
    private final Lucene553ShardSearcherFactory shardSearcherFactory;
    private final Lucene553SystemInfoProvider systemInfoProvider;
    private final Lucene553IndexShardWriterFactory indexShardWriterFactory;

    @Inject
    Lucene553Provider(final Lucene553HighlightProvider highlightProvider,
                      final Lucene553ShardSearcherFactory shardSearcherFactory,
                      final Lucene553SystemInfoProvider systemInfoProvider,
                      final Lucene553IndexShardWriterFactory indexShardWriterFactory) {
        this.highlightProvider = highlightProvider;
        this.shardSearcherFactory = shardSearcherFactory;
        this.systemInfoProvider = systemInfoProvider;
        this.indexShardWriterFactory = indexShardWriterFactory;
    }

    @Override
    public LuceneShardSearcher createLuceneShardSearcher(final DocRef indexDocRef,
                                                         final IndexFieldCache indexFieldCache,
                                                         final ExpressionOperator expression,
                                                         final DateTimeSettings dateTimeSettings,
                                                         final QueryKey queryKey) {
        return shardSearcherFactory.create(
                indexDocRef,
                indexFieldCache,
                expression,
                dateTimeSettings,
                queryKey);
    }

    @Override
    public IndexSearchPlan createSearchPlan(final DocRef indexDocRef, final IndexFieldCache indexFieldCache) {
        return IndexSearchPlan.create(field -> indexFieldCache.get(indexDocRef, field),
                SearchExpressionQueryBuilder::analysesToWords,
                SearchExpressionQueryBuilder::hasTest);
    }

    @Override
    public HighlightProvider createHighlightProvider() {
        return highlightProvider;
    }

    @Override
    public IndexShardWriter createIndexShardWriter(final IndexShard indexShard,
                                                   final int maxDocumentCount,
                                                   final FileCalls fileCalls) {
        // Shards of this version are only read, so no slot writes to them or times their file calls.
        return indexShardWriterFactory.create(
                indexShard,
                maxDocumentCount);
    }

    @Override
    public IndexSystemInfoProvider getIndexSystemInfoProvider() {
        return systemInfoProvider;
    }

    @Override
    public LuceneVersion getLuceneVersion() {
        return LuceneVersion.LUCENE_5_5_3;
    }
}
