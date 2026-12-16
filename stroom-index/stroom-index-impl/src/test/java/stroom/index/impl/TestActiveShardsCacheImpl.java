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

import stroom.index.mock.MockIndexShardCreator;
import stroom.index.mock.MockIndexShardDao;
import stroom.index.shared.AllPartition;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.LuceneIndexDoc;
import stroom.node.mock.MockNodeInfo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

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
}
