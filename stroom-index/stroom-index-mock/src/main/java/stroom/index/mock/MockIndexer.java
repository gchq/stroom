/*
 * Copyright 2019 Crown Copyright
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

package stroom.index.mock;

import stroom.index.impl.DocumentRefusedException;
import stroom.index.impl.IndexDocument;
import stroom.index.impl.IndexRunTracker;
import stroom.index.impl.IndexShardCreator;
import stroom.index.impl.IndexShardWriterCache;
import stroom.index.impl.Indexer;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShardKey;

import jakarta.inject.Inject;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MockIndexer implements Indexer {

    /// A document with this value in any field is refused, as when Lucene will not take a document because of
    /// what is in it.
    public static final String REFUSED_VALUE = "refused by Lucene";

    private final IndexShardCreator indexShardCreator;
    private final IndexShardWriterCache indexShardWriterCache;
    private final Map<IndexShardKey, IndexShard> indexShardMap = new ConcurrentHashMap<>();

    @Inject
    public MockIndexer(final IndexShardCreator indexShardCreator,
                       final IndexShardWriterCache indexShardWriterCache) {
        this.indexShardCreator = indexShardCreator;
        this.indexShardWriterCache = indexShardWriterCache;
    }

    @Override
    public void addDocument(final IndexShardKey key, final IndexDocument document) {
        addDocument(key, document, IndexRunTracker.NONE);
    }

    /// Adds the document to the partition's one shard, telling the run which shard it went to, as a real
    /// add does.
    @Override
    public void addDocument(final IndexShardKey key, final IndexDocument document, final IndexRunTracker tracker) {
        if (document.getValues()
                .stream()
                .anyMatch(fieldValue -> REFUSED_VALUE.equals(fieldValue.value().toString()))) {
            throw new DocumentRefusedException("Unable to index a document: it is " + REFUSED_VALUE, null);
        }
        final IndexShard indexShard = indexShardMap.computeIfAbsent(key, k ->
                indexShardCreator.createIndexShard(k, null));
        indexShardWriterCache.withWriter(indexShard.getId(), indexShardWriter -> {
            tracker.beforeAdd(indexShard.getId(), indexShardWriter);
            indexShardWriter.addDocument(document);
            tracker.added(indexShard.getId(), indexShardWriter.getWriterId());
            return null;
        });
    }
}
