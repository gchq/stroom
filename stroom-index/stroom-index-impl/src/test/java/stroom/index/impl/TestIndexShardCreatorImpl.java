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

import stroom.index.mock.MockIndexShardDao;
import stroom.index.shared.AllPartition;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.LuceneIndexDoc;
import stroom.security.mock.MockSecurityContext;
import stroom.util.io.SimplePathCreator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

class TestIndexShardCreatorImpl {

    @TempDir
    Path tempDir;

    @Test
    void testVolumeMissing_shardStillMadeAndNoDirectoryMade() {
        // A volume that can't be reached, which the open finds, rather than the making of the shard, which a
        // volume that hangs would hold up.
        final IndexVolume volume = IndexVolume.builder().id(1).path("missing").build();
        final LuceneIndexDocCache luceneIndexDocCache = Mockito.mock(LuceneIndexDocCache.class);
        Mockito.when(luceneIndexDocCache.get(any())).thenReturn(LuceneIndexDoc.builder()
                .uuid("index")
                .name("index")
                .volumeGroupName("group")
                .build());
        final IndexVolumeService indexVolumeService = Mockito.mock(IndexVolumeService.class);
        Mockito.when(indexVolumeService.selectVolume(eq("group"), eq("node"), eq(Set.of(2)), eq(Set.of(3))))
                .thenReturn(volume);
        final IndexShardCreatorImpl creator = new IndexShardCreatorImpl(luceneIndexDocCache,
                new MockIndexShardDao(), indexVolumeService, new SimplePathCreator(() -> tempDir, () -> tempDir),
                MockSecurityContext.getInstance());

        final IndexShard indexShard = creator.createIndexShard(new IndexShardKey("index", AllPartition.INSTANCE),
                "node", Set.of(2), Set.of(3));

        assertThat(indexShard.getVolume().getId()).isEqualTo(1);
        assertThat(Files.exists(tempDir.resolve("missing"))).isFalse();
    }
}
