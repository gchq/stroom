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
import stroom.index.mock.MockIndexShardDao;
import stroom.index.shared.LuceneIndexDoc;
import stroom.node.mock.MockNodeInfo;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.any;

@ExtendWith(MockitoExtension.class)
class TestIndexConfigCacheEntityEventHandler {

    private static final DocRef INDEX = new DocRef(LuceneIndexDoc.TYPE, "index-uuid");

    @Mock
    private LuceneIndexDocCacheImpl luceneIndexDocCache;
    @Mock
    private IndexShardWriterCache indexShardWriterCache;
    @Mock
    private ActiveShardsCache activeShardsCache;

    private IndexConfigCacheEntityEventHandler handler;

    @BeforeEach
    void setUp() {
        handler = new IndexConfigCacheEntityEventHandler(new MockNodeInfo(), luceneIndexDocCache,
                new MockIndexShardDao(), indexShardWriterCache, activeShardsCache);
    }

    @Test
    void testIndexUpdated_shardsInUseChosenAgainIfTheirSettingsChanged() {
        final LuceneIndexDoc index = LuceneIndexDoc.builder().uuid(INDEX.getUuid()).build();
        Mockito.when(luceneIndexDocCache.get(INDEX)).thenReturn(index);

        handler.onChange(new EntityEvent(INDEX, EntityAction.UPDATE));

        Mockito.verify(activeShardsCache).invalidateIfChanged(index);
        Mockito.verify(activeShardsCache, Mockito.never()).invalidate(any());
    }

    @Test
    void testIndexUpdatedButUnreadable_shardsInUseChosenAgain() {
        Mockito.when(luceneIndexDocCache.get(INDEX)).thenThrow(new RuntimeException("no database"));

        handler.onChange(new EntityEvent(INDEX, EntityAction.UPDATE));

        Mockito.verify(activeShardsCache).invalidate(INDEX.getUuid());
    }

    @Test
    void testIndexDeleted_shardsInUseDropped() {
        handler.onChange(new EntityEvent(INDEX, EntityAction.DELETE));

        Mockito.verify(activeShardsCache).invalidate(INDEX.getUuid());
    }

    @Test
    void testCachesCleared_shardsInUseDroppedForEveryIndex() {
        handler.onChange(new EntityEvent(INDEX, EntityAction.CLEAR_CACHE));

        Mockito.verify(activeShardsCache).clear();
    }
}
