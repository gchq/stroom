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

import stroom.cache.api.CacheManager;
import stroom.cache.api.LoadingStroomCache;
import stroom.docref.DocRef;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.LuceneIndexDoc;
import stroom.node.api.NodeInfo;
import stroom.security.api.SecurityContext;
import stroom.util.HasHealthCheck;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import com.codahale.metrics.health.HealthCheck;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

@Singleton
public class ActiveShardsCacheImpl implements ActiveShardsCache, HasHealthCheck {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ActiveShardsCacheImpl.class);

    private static final String CACHE_NAME = "Active Index Shard Cache";

    private final NodeInfo nodeInfo;
    private final IndexShardWriterCache indexShardWriterCache;
    private final IndexShardDao indexShardDao;
    private final IndexShardCreator indexShardCreator;
    private final LuceneIndexDocCache luceneIndexDocCache;
    private final SecurityContext securityContext;
    private final Provider<IndexWriterConfig> indexWriterConfigProvider;

    private final LoadingStroomCache<IndexShardKey, ActiveShards> cache;

    @Inject
    ActiveShardsCacheImpl(final IndexShardWriterCache indexShardWriterCache,
                          final NodeInfo nodeInfo,
                          final IndexShardDao indexShardDao,
                          final IndexShardCreator indexShardCreator,
                          final LuceneIndexDocCache luceneIndexDocCache,
                          final CacheManager cacheManager,
                          final Provider<IndexWriterConfig> indexWriterConfigProvider,
                          final SecurityContext securityContext) {
        this.indexShardWriterCache = indexShardWriterCache;
        this.nodeInfo = nodeInfo;
        this.indexShardDao = indexShardDao;
        this.indexShardCreator = indexShardCreator;
        this.luceneIndexDocCache = luceneIndexDocCache;
        this.securityContext = securityContext;
        this.indexWriterConfigProvider = indexWriterConfigProvider;

        cache = cacheManager.createLoadingCache(
                CACHE_NAME,
                () -> indexWriterConfigProvider.get().getActiveShardCache(),
                this::create);
    }

    @Override
    public ActiveShards get(final IndexShardKey indexShardKey) {
        return cache.get(indexShardKey);
    }

    @Override
    public void invalidate(final String indexUuid) {
        cache.invalidateEntries((indexShardKey, activeShards) -> indexShardKey.getIndexUuid().equals(indexUuid));
    }

    @Override
    public void invalidateIfChanged(final LuceneIndexDoc luceneIndexDoc) {
        cache.invalidateEntries((indexShardKey, activeShards) ->
                indexShardKey.getIndexUuid().equals(luceneIndexDoc.getUuid())
                && isChanged(activeShards, luceneIndexDoc));
    }

    /// @param activeShards   The shards in use for a partition.
    /// @param luceneIndexDoc The index, as it now is.
    /// @return True if the settings they were chosen with have changed.
    static boolean isChanged(final ActiveShards activeShards, final LuceneIndexDoc luceneIndexDoc) {
        return !Objects.equals(activeShards.getShardsPerPartition(), luceneIndexDoc.getShardsPerPartition())
               || !Objects.equals(activeShards.getMaxDocsPerShard(), luceneIndexDoc.getMaxDocsPerShard());
    }

    @Override
    public void clear() {
        cache.clear();
    }

    @Override
    public void chooseAgain(final String indexUuid, final String partition) {
        cache.forEach((indexShardKey, activeShards) -> {
            if (indexShardKey.getIndexUuid().equals(indexUuid)
                && Objects.equals(indexShardKey.getPartition().getLabel(), partition)) {
                activeShards.chooseAgain();
            }
        });
    }

    /// The health of indexing into this node's partitions: unhealthy while any partition can't have a shard made
    /// that it needs, as it is at its cap or past its allowance for field type clashes, so that its tasks fail
    /// and are tried again until an operator fixes the cause, naming each with its CORRUPT shards to delete.
    ///
    /// @return The result.
    @Override
    public HealthCheck.Result getHealth() {
        final Map<String, String> limited = new TreeMap<>();
        cache.forEach((indexShardKey, activeShards) -> activeShards.describeLimitReached()
                .ifPresent(reason -> limited.put(indexShardKey.toString(), reason)));
        final HealthCheck.ResultBuilder builder = HealthCheck.Result.builder();
        if (limited.isEmpty()) {
            builder.healthy();
        } else {
            builder.unhealthy()
                    .withMessage(limited.size() + " index partition(s) can't have the new shards they need made, so "
                                 + "their tasks fail and are tried again until the cause is fixed");
        }
        return builder
                .withDetail("partitions", limited)
                .build();
    }

    private ActiveShards create(final IndexShardKey indexShardKey) {
        return securityContext.asProcessingUserResult(() -> {
            // Get the index fields.
            final LuceneIndexDoc luceneIndexDoc = luceneIndexDocCache.get(
                    new DocRef(LuceneIndexDoc.TYPE, indexShardKey.getIndexUuid()));
            if (luceneIndexDoc == null) {
                throw new IndexException("Unable to find index with UUID: " + indexShardKey.getIndexUuid());
            }

            LOGGER.debug("Creating ActiveShards for node: {}, indexShardKey: {}", nodeInfo, indexShardKey);
            return new ActiveShards(
                    nodeInfo,
                    indexShardWriterCache,
                    indexShardDao,
                    indexShardCreator,
                    luceneIndexDoc.getShardsPerPartition(),
                    luceneIndexDoc.getMaxDocsPerShard(),
                    indexShardKey,
                    ActiveShards.DEFAULT_BUSY_SHARD_WAIT,
                    // A document waits up to this for a shard whose open or close waits for a permit.
                    indexWriterConfigProvider.get().getFlushTimeout().getDuration(),
                    ActiveShards.DEFAULT_SHARD_LIST_REFRESH,
                    System::currentTimeMillis);
        });
    }
}
