/*
 * Copyright 2016-2025 Crown Copyright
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
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeUseState;
import stroom.index.shared.LuceneVersionUtil;
import stroom.node.mock.MockNodeInfo;
import stroom.util.time.StroomDuration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.verification.VerificationMode;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

@ExtendWith(MockitoExtension.class)
class TestActiveShards {

    @TempDir
    static Path tempDir;

    MockIndexShardDao indexShardDao = new MockIndexShardDao();
    MockNodeInfo nodeInfo = new MockNodeInfo();
    MockIndexShardCreator indexShardCreator = new MockIndexShardCreator(() -> tempDir, indexShardDao);
    IndexShardKey indexShardKey = new IndexShardKey(UUID.randomUUID().toString(), AllPartition.INSTANCE);

    @Mock
    IndexShardWriterCache indexShardWriterCache;
    @Mock
    IndexShardWriter myIndexShardWriter;
    @Mock
    IndexShardWriter anotherIndexShardWriter;

    @BeforeEach
    void setup() {
    }

    private static final IndexVolume.Builder FULL = IndexVolume.builder().bytesUsed(1000L).bytesTotal(1000L);
    private static final IndexVolume.Builder NOT_FULL = IndexVolume.builder().bytesUsed(0L).bytesTotal(1000L);

    public static Stream<Arguments> activeShards() {
        return Stream.of(
                // document will be added existing active shards with space
                Arguments.of(IndexShardStatus.NEW, NOT_FULL, VolumeUseState.ACTIVE, 0, 1),
                Arguments.of(IndexShardStatus.OPEN, NOT_FULL, VolumeUseState.ACTIVE, 0, 1),
                Arguments.of(IndexShardStatus.OPEN, NOT_FULL, VolumeUseState.ACTIVE, 0, 1),
                Arguments.of(IndexShardStatus.CLOSED, NOT_FULL, VolumeUseState.ACTIVE, 0, 1),
                Arguments.of(IndexShardStatus.CLOSING, NOT_FULL, VolumeUseState.ACTIVE, 0, 1)
        );
    }

    @ParameterizedTest
    @MethodSource("activeShards")
    void testAddDocumentToExistingShard(
            final IndexShardStatus status, final IndexVolume.Builder indexVolumeBuilder,
            final VolumeUseState volumeUseState, final int documentCount, final int maxDocsPerShard) {
        runTest(status, indexVolumeBuilder, volumeUseState, documentCount, maxDocsPerShard, times(1));
    }

    public static Stream<Arguments> notActiveShards() {
        return Stream.of(
                // document will not be added to existing corrupt/deleted, full or non-active shards
                Arguments.of(IndexShardStatus.CORRUPT, FULL, VolumeUseState.CLOSED, 1, 1),
                Arguments.of(IndexShardStatus.NEW, NOT_FULL, VolumeUseState.CLOSED, 0, 1),
                Arguments.of(IndexShardStatus.NEW, FULL, VolumeUseState.ACTIVE, 0, 1),
                Arguments.of(IndexShardStatus.NEW, NOT_FULL, VolumeUseState.ACTIVE, 1, 1),
                Arguments.of(IndexShardStatus.CORRUPT, NOT_FULL, VolumeUseState.ACTIVE, 0, 1),
                Arguments.of(IndexShardStatus.DELETED, NOT_FULL, VolumeUseState.ACTIVE, 0, 1),
                Arguments.of(IndexShardStatus.NEW, NOT_FULL, VolumeUseState.INACTIVE, 0, 1),
                Arguments.of(IndexShardStatus.NEW, NOT_FULL, VolumeUseState.CLOSED, 0, 1)
        );
    }

    @ParameterizedTest
    @MethodSource("notActiveShards")
    void testDoNotAddDocumentToExistingShard(
            final IndexShardStatus status, final IndexVolume.Builder indexVolumeBuilder,
            final VolumeUseState volumeUseState, final int documentCount, final int maxDocsPerShard) {
        runTest(status, indexVolumeBuilder, volumeUseState, documentCount, maxDocsPerShard, never());
    }

    void runTest(
            final IndexShardStatus status,
            final IndexVolume.Builder indexVolumeBuilder,
            final VolumeUseState volumeUseState,
            final int documentCount,
            final int maxDocsPerShard,
            final VerificationMode isDocumentAdded) {
        // given we have an existing shard
        final IndexVolume indexVolume = indexVolumeBuilder.state(volumeUseState).build();
        final IndexShard myIndexShard = indexShardDao.create(
                indexShardKey,
                indexVolume,
                nodeInfo.getThisNodeName(),
                LuceneVersionUtil.CURRENT_LUCENE_VERSION.getDisplayValue());
        indexShardDao.setStatus(myIndexShard.getId(), status);
        indexShardDao.update(myIndexShard.getId(), documentCount, 0L, 0L, 0L);

        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(myIndexShard.getId()))
                .thenReturn(myIndexShardWriter);

        // when we get the active shards
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, maxDocsPerShard, indexShardKey);
        // and add a document
        activeShards.addDocument(new IndexDocument());

        // then verify whether the document is added to the associated shard writer or not
        Mockito.verify(myIndexShardWriter, isDocumentAdded).addDocument(any());
    }

    @Test
    void testBusyShardIsWaitedForNotReplaced() {
        // Before #6226 a shard that could not open right away was dropped and a new shard started.
        final IndexShard myIndexShard = createShard();
        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(myIndexShard.getId()))
                .thenThrow(new IndexShardBusyException("busy"))
                .thenThrow(new IndexShardBusyException("busy"))
                .thenReturn(myIndexShardWriter);

        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 10, indexShardKey, () -> StroomDuration.ofSeconds(10));
        activeShards.addDocument(new IndexDocument());

        Mockito.verify(myIndexShardWriter, times(1)).addDocument(any());
        Mockito.verify(anotherIndexShardWriter, never()).addDocument(any());
    }

    @Test
    void testStaleWriterFailureKeepsShard() {
        // Before #6226 a failure on a writer the cache had already replaced dropped the shard, although
        // the shard was fine, and a new part filled shard was started.
        final IndexShard myIndexShard = createShard();
        final IndexShardWriter staleWriter = Mockito.mock(IndexShardWriter.class);
        Mockito.doThrow(new IndexException("closed")).when(staleWriter).addDocument(any());
        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(myIndexShard.getId()))
                .thenReturn(staleWriter)
                .thenReturn(myIndexShardWriter);
        // The cache no longer held the stale writer.
        Mockito.when(indexShardWriterCache.close(staleWriter)).thenReturn(false);

        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 10, indexShardKey);
        activeShards.addDocument(new IndexDocument());

        Mockito.verify(myIndexShardWriter, times(1)).addDocument(any());
        Mockito.verify(anotherIndexShardWriter, never()).addDocument(any());
    }

    @Test
    void testFailedCurrentWriterDropsShard() {
        final IndexShard myIndexShard = createShard();
        Mockito.doThrow(new IndexException("closed")).when(myIndexShardWriter).addDocument(any());
        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(myIndexShard.getId()))
                .thenReturn(myIndexShardWriter);
        Mockito.when(indexShardWriterCache.close(myIndexShardWriter)).thenReturn(true);

        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 10, indexShardKey);
        activeShards.addDocument(new IndexDocument());

        // The broken shard is dropped and a new shard takes the document.
        Mockito.verify(indexShardWriterCache).close(myIndexShardWriter);
        Mockito.verify(anotherIndexShardWriter, times(1)).addDocument(any());
    }

    @Test
    void testShardBusyTooLongIsBypassed() {
        final IndexShard myIndexShard = createShard();
        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.lenient().when(indexShardWriterCache.getOrOpenWriter(myIndexShard.getId()))
                .thenThrow(new IndexShardBusyException("busy"));

        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 10, indexShardKey, () -> StroomDuration.ofMillis(200));
        activeShards.addDocument(new IndexDocument());

        // Once the wait is over a new shard takes the document.
        Mockito.verify(myIndexShardWriter, never()).addDocument(any());
        Mockito.verify(anotherIndexShardWriter, times(1)).addDocument(any());

        // The busy shard is no longer used, so later documents don't wait for it again.
        Mockito.clearInvocations(indexShardWriterCache);
        // Several documents, as each starts at a different shard in turn.
        final long startNanos = System.nanoTime();
        for (int i = 0; i < 4; i++) {
            activeShards.addDocument(new IndexDocument());
        }
        assertThat(Duration.ofNanos(System.nanoTime() - startNanos))
                .isLessThan(Duration.ofMillis(200));
        Mockito.verify(indexShardWriterCache, never()).getOrOpenWriter(myIndexShard.getId());
        Mockito.verify(anotherIndexShardWriter, times(5)).addDocument(any());
    }

    private IndexShard createShard() {
        final IndexShard indexShard = indexShardDao.create(
                indexShardKey,
                NOT_FULL.state(VolumeUseState.ACTIVE).build(),
                nodeInfo.getThisNodeName(),
                LuceneVersionUtil.CURRENT_LUCENE_VERSION.getDisplayValue());
        indexShardDao.setStatus(indexShard.getId(), IndexShardStatus.CLOSED);
        return indexShard;
    }
}
