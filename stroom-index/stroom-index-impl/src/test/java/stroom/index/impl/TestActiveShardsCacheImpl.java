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

import stroom.cache.api.CacheManager;
import stroom.cache.api.LoadingStroomCache;
import stroom.index.mock.MockIndexShardCreator;
import stroom.index.mock.MockIndexShardDao;
import stroom.index.shared.AllPartition;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.LuceneIndexDoc;
import stroom.node.mock.MockNodeInfo;
import stroom.security.mock.MockSecurityContext;

import com.codahale.metrics.health.HealthCheck;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

class TestActiveShardsCacheImpl {

    @TempDir
    Path tempDir;

    @Test
    void testIsChanged_onlyBySettingsTheShardsWereChosenWith() {
        final MockIndexShardDao indexShardDao = new MockIndexShardDao();
        final ActiveShards activeShards = new ActiveShards(new MockNodeInfo(),
                Mockito.mock(IndexShardWriterCache.class), indexShardDao,
                new MockIndexShardCreator(() -> tempDir, indexShardDao), 2, 100,
                new IndexShardKey("index-uuid", AllPartition.INSTANCE));
        final LuceneIndexDoc unchanged = LuceneIndexDoc.builder()
                .uuid("index-uuid")
                .shardsPerPartition(2)
                .maxDocsPerShard(100)
                .description("A new description")
                .build();

        assertThat(ActiveShardsCacheImpl.isChanged(activeShards, unchanged)).isFalse();
        assertThat(ActiveShardsCacheImpl.isChanged(activeShards,
                unchanged.copy().shardsPerPartition(3).build())).isTrue();
        assertThat(ActiveShardsCacheImpl.isChanged(activeShards,
                unchanged.copy().maxDocsPerShard(200).build())).isTrue();
    }

    @Test
    void testHealth_partitionsThatCantHaveShardsMade_listedButHealthy() {
        final ActiveShards limited = Mockito.mock(ActiveShards.class);
        Mockito.when(limited.describeLimitReached())
                .thenReturn(Optional.of(new ActiveShards.LimitReached("has 4 shards, the most allowed", true)));
        final ActiveShards fine = Mockito.mock(ActiveShards.class);
        Mockito.when(fine.describeLimitReached()).thenReturn(Optional.empty());
        final IndexShardKey limitedKey = new IndexShardKey("limited", AllPartition.INSTANCE);
        final Map<IndexShardKey, ActiveShards> partitions = Map.of(
                limitedKey, limited,
                new IndexShardKey("fine", AllPartition.INSTANCE), fine);
        final ActiveShardsCacheImpl cache = createCache(partitions);

        final HealthCheck.Result health = cache.getHealth();

        // Healthy, as a probe that restarts the node for it would not fix its cause.
        assertThat(health.isHealthy()).isTrue();
        assertThat(health.getMessage()).contains("1 index partition(s) can't have the new shards");
        assertThat(health.getDetails().get("partitions"))
                .isEqualTo(Map.of(limitedKey.toString(), "has 4 shards, the most allowed"));
    }

    @Test
    void testHealth_partitionGoingOnWithFewerShards_listedButHealthy() {
        final ActiveShards fewer = Mockito.mock(ActiveShards.class);
        Mockito.when(fewer.describeLimitReached())
                .thenReturn(Optional.of(new ActiveShards.LimitReached(
                        "has 1 usable shards of the 2, so it goes on with fewer", false)));
        final IndexShardKey fewerKey = new IndexShardKey("fewer", AllPartition.INSTANCE);

        final HealthCheck.Result health = createCache(Map.of(fewerKey, fewer)).getHealth();

        assertThat(health.isHealthy()).isTrue();
        assertThat(health.getMessage()).contains("1 index partition(s) go on with fewer shards");
        assertThat(health.getDetails().get("partitions"))
                .isEqualTo(Map.of(fewerKey.toString(), "has 1 usable shards of the 2, so it goes on with fewer"));
    }

    @Test
    void testHealth_healthyWhileEveryPartitionCanHaveShardsMade() {
        final ActiveShards fine = Mockito.mock(ActiveShards.class);
        Mockito.when(fine.describeLimitReached()).thenReturn(Optional.empty());

        assertThat(createCache(Map.of(new IndexShardKey("fine", AllPartition.INSTANCE), fine)).getHealth()
                .isHealthy()).isTrue();
    }

    @Test
    void testChooseAgain_onlyThePartitionAsked() {
        final ActiveShards asked = Mockito.mock(ActiveShards.class);
        final ActiveShards otherIndex = Mockito.mock(ActiveShards.class);
        final ActiveShardsCacheImpl cache = createCache(Map.of(
                new IndexShardKey("asked", AllPartition.INSTANCE), asked,
                new IndexShardKey("other", AllPartition.INSTANCE), otherIndex));

        cache.chooseAgain("asked", AllPartition.INSTANCE.getLabel());

        Mockito.verify(asked).chooseAgain();
        Mockito.verify(otherIndex, Mockito.never()).chooseAgain();
    }

    @SuppressWarnings("unchecked")
    private ActiveShardsCacheImpl createCache(final Map<IndexShardKey, ActiveShards> partitions) {
        final LoadingStroomCache<IndexShardKey, ActiveShards> loadingCache = Mockito.mock(LoadingStroomCache.class);
        Mockito.doAnswer(invocation -> {
            partitions.forEach(invocation.<BiConsumer<IndexShardKey, ActiveShards>>getArgument(0));
            return null;
        }).when(loadingCache).forEach(any());
        final CacheManager cacheManager = Mockito.mock(CacheManager.class);
        Mockito.when(cacheManager.<IndexShardKey, ActiveShards>createLoadingCache(any(), any(), any()))
                .thenReturn(loadingCache);
        return new ActiveShardsCacheImpl(Mockito.mock(IndexShardWriterCache.class), new MockNodeInfo(),
                new MockIndexShardDao(), new MockIndexShardCreator(() -> tempDir, new MockIndexShardDao()),
                Mockito.mock(LuceneIndexDocCache.class), cacheManager, IndexWriterConfig::new,
                MockSecurityContext.getInstance());
    }
}
