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

import stroom.docref.DocRef;
import stroom.docstore.api.DocumentNotFoundException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.LuceneIndexDoc;
import stroom.node.mock.MockNodeInfo;
import stroom.security.mock.MockSecurityContext;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;

class TestIndexShardManager {

    @Mock
    private IndexStore indexStore;
    @Mock
    private IndexShardDao indexShardDao;
    @Mock
    private IndexShardWriterCache indexShardWriterCache;
    @Mock
    private IndexShardResponsibility indexShardResponsibility;
    @Mock
    private IndexVolumeDao indexVolumeDao;
    @Mock
    private ActiveShardsCache activeShardsCache;

    private IndexShardManager indexShardManager;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this).close();
        Mockito.when(indexShardResponsibility.createTest()).thenReturn(shard -> true);
        Mockito.when(indexVolumeDao.getAll()).thenReturn(List.of());
        indexShardManager = new IndexShardManager(
                indexStore,
                indexShardDao,
                indexShardWriterCache,
                new MockNodeInfo(),
                Runnable::run,
                new SimpleTaskContextFactory(),
                MockSecurityContext.getInstance(),
                null,
                () -> Runnable::run,
                indexShardResponsibility,
                indexVolumeDao,
                () -> activeShardsCache);
    }

    @Test
    void testCheckRetention_shardOfAnIndexThatIsGone_deletedAndItsPartitionChosenAgain() {
        givenShards(shard(1, "gone"), shard(2, "missing"));
        Mockito.when(indexStore.readDocument(new DocRef(LuceneIndexDoc.TYPE, "gone"))).thenReturn(null);
        Mockito.when(indexStore.readDocument(new DocRef(LuceneIndexDoc.TYPE, "missing")))
                .thenThrow(new DocumentNotFoundException(new DocRef(LuceneIndexDoc.TYPE, "missing")));
        Mockito.when(indexShardWriterCache.delete(anyLong())).thenReturn(true);

        indexShardManager.checkRetention();

        // So that e.g. a partition at its cap can make a shard at once rather than at its next refresh.
        Mockito.verify(activeShardsCache).chooseAgain("gone", "all");
        Mockito.verify(activeShardsCache).chooseAgain("missing", "all");
    }

    @Test
    void testCheckRetention_shardNotDeleted_partitionNotChosenAgain() {
        givenShards(shard(1, "gone"));
        Mockito.when(indexStore.readDocument(any())).thenReturn(null);
        // E.g. another node is writing to it.
        Mockito.when(indexShardWriterCache.delete(anyLong())).thenReturn(false);

        indexShardManager.checkRetention();

        Mockito.verify(indexShardWriterCache).delete(1);
        Mockito.verify(activeShardsCache, Mockito.never()).chooseAgain(any(), any());
    }

    private void givenShards(final IndexShard... shards) {
        Mockito.when(indexShardDao.find(any())).thenReturn(ResultPage.createUnboundedList(List.of(shards)));
    }

    private static IndexShard shard(final long id, final String indexUuid) {
        return IndexShard
                .builder()
                .id(id)
                .indexUuid(indexUuid)
                .partition("all")
                .nodeName(new MockNodeInfo().getThisNodeName())
                .status(IndexShardStatus.CLOSED)
                .build();
    }
}
