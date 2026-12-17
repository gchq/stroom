/*
 * Copyright 2025 Crown Copyright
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

import stroom.index.impl.ShardSlot.State;
import stroom.index.mock.MockIndexShardCreator;
import stroom.index.mock.MockIndexShardDao;
import stroom.index.shared.AllPartition;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeType;
import stroom.index.shared.IndexVolume.VolumeUseState;
import stroom.index.shared.LuceneVersionUtil;
import stroom.node.api.NodeInfo;
import stroom.node.mock.MockNodeInfo;
import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.verification.VerificationMode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
    // Gives the writer each use of the cache runs with.
    @Mock
    WriterSource writers;

    @BeforeEach
    void setup() {
        Mockito.lenient().when(indexShardWriterCache.withWriter(anyLong(), any())).thenAnswer(invocation ->
                invocation.<Function<IndexShardWriter, Object>>getArgument(1)
                        .apply(writers.getOrOpenWriter(invocation.<Long>getArgument(0))));
        // The slot's own decision on how an add went, made through the mocked uses above.
        Mockito.lenient().when(indexShardWriterCache.addDocument(anyLong(), any(), any())).thenCallRealMethod();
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

    @Test
    void testShardsOfThisNodeOnASharedVolume_onlyAsManyAsNeededAreTaken() {
        // Closed shards with room on a shared volume, that this node wrote or pruned last.
        final IndexVolume sharedVolume = IndexVolume.builder()
                .bytesUsed(0L)
                .bytesTotal(1000L)
                .state(VolumeUseState.ACTIVE)
                .volumeType(VolumeType.SHARED)
                .build();
        for (int i = 0; i < 5; i++) {
            final IndexShard indexShard = indexShardDao.create(
                    indexShardKey,
                    sharedVolume,
                    nodeInfo.getThisNodeName(),
                    LuceneVersionUtil.CURRENT_LUCENE_VERSION.getDisplayValue());
            indexShardDao.setStatus(indexShard.getId(), IndexShardStatus.CLOSED);
        }
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);

        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 2, 100, indexShardKey);
        for (int i = 0; i < 20; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        // Pruning a shard makes it this node's, so a node that pruned many would otherwise hold them all.
        final ArgumentCaptor<Long> shardIdCaptor = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(writers, times(20)).getOrOpenWriter(shardIdCaptor.capture());
        assertThat(new HashSet<>(shardIdCaptor.getAllValues())).hasSize(2);
    }

    @Test
    void testShardsOfOtherNodesOnASharedVolume_onlyAsManyAsNeededAreTaken() {
        // Closed shards with room, left on a shared volume by a node that has gone.
        final IndexVolume sharedVolume = IndexVolume.builder()
                .bytesUsed(0L)
                .bytesTotal(1000L)
                .state(VolumeUseState.ACTIVE)
                .volumeType(VolumeType.SHARED)
                .build();
        final Set<Long> otherNodesShardIds = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            final IndexShard indexShard = indexShardDao.create(
                    indexShardKey,
                    sharedVolume,
                    "otherNode",
                    LuceneVersionUtil.CURRENT_LUCENE_VERSION.getDisplayValue());
            indexShardDao.setStatus(indexShard.getId(), IndexShardStatus.CLOSED);
            otherNodesShardIds.add(indexShard.getId());
        }
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);

        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 2, 100, indexShardKey);
        for (int i = 0; i < 20; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        // Two shards were wanted, so two of the five are written to. The rest are left for other nodes,
        // and no new shard is created.
        final ArgumentCaptor<Long> shardIdCaptor = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(writers, times(20)).getOrOpenWriter(shardIdCaptor.capture());
        final Set<Long> usedShardIds = new HashSet<>(shardIdCaptor.getAllValues());
        assertThat(usedShardIds).hasSize(2);
        assertThat(otherNodesShardIds).containsAll(usedShardIds);
    }

    @Test
    void testWriterFoundToBeUnusable_isClosedAndItsShardOpenedAgain() {
        // Lucene closed the first writer after an error, so it fails every document it is given.
        Mockito.doThrow(new IllegalStateException("this IndexWriter is closed"))
                .when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isUnusable()).thenReturn(true);
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenReturn(myIndexShardWriter)
                .thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(indexShardWriterCache).closeIfCurrent(myIndexShardWriter);
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        // There is nothing wrong with the shard, so it is used again and no other is created.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testDocumentBreaksAUsableWriter_isNotTriedAgain() {
        // Lucene closes its writer after an error it can't recover from, here caused by the document.
        final IllegalStateException tragicEvent = new IllegalStateException("tragic event");
        Mockito.when(myIndexShardWriter.isUnusable()).thenReturn(true);
        Mockito.when(myIndexShardWriter.isBrokenBy(tragicEvent)).thenReturn(true);
        Mockito.doThrow(tragicEvent).when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        // Not merely refused, which would be skipped.
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(DocumentBrokeWriterException.class)
                .isNotInstanceOf(DocumentRefusedException.class)
                .hasMessageContaining("tragic event");

        // Tried in one writer only. Tried in others it would break each of them in turn.
        Mockito.verify(myIndexShardWriter, times(1)).addDocument(any());
        Mockito.verify(writers, times(1)).getOrOpenWriter(anyLong());
        Mockito.verify(indexShardWriterCache).closeIfCurrent(myIndexShardWriter);
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testWriterClosedByAnotherThreadWhileAdding_documentIsAddedElsewhere() {
        // Usable until the document is given to it, when another thread closes it, e.g. as its lease was
        // lost. The document did not break it.
        final AtomicBoolean closed = new AtomicBoolean();
        Mockito.when(myIndexShardWriter.isUnusable()).thenAnswer(invocation -> closed.get());
        Mockito.doAnswer(invocation -> {
            closed.set(true);
            throw new IllegalStateException("this IndexWriter is closed");
        }).when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenReturn(myIndexShardWriter)
                .thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(indexShardWriterCache).closeIfCurrent(myIndexShardWriter);
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
    }

    @Test
    void testDocumentRefusedForWhatIsInIt_noShardIsMadeForIt() {
        // Lucene refuses the document for an immense term, but its writer is fine. The shard has documents.
        final IllegalArgumentException immenseTerm = new IllegalArgumentException("immense term");
        Mockito.doThrow(immenseTerm).when(myIndexShardWriter).addDocument(any());
        Mockito.lenient().when(myIndexShardWriter.getDocumentCount()).thenReturn(10);
        Mockito.when(myIndexShardWriter.isFieldTypeClash(immenseTerm)).thenReturn(false);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                    .isInstanceOf(DocumentRefusedException.class)
                    .hasMessageContaining("immense term");
        }

        // No shard would take it, so none is made however many such documents come, and the writer stays in
        // use.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
        Mockito.verify(indexShardWriterCache, never()).closeIfCurrent(any());
    }

    @Test
    void testFieldTypeClashAlsoWithTheNewShard_noMoreShardsAreMade() {
        // The new shard also clashes, e.g. as documents of the old type went into it meanwhile.
        final IllegalArgumentException clash = new IllegalArgumentException("cannot change field");
        Mockito.doThrow(clash).when(myIndexShardWriter).addDocument(any());
        Mockito.doThrow(clash).when(anotherIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isFieldTypeClash(clash)).thenReturn(true);
        Mockito.when(anotherIndexShardWriter.isFieldTypeClash(clash)).thenReturn(true);
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenAnswer(invocation -> invocation.<Long>getArgument(0) == 1L
                        ? myIndexShardWriter
                        : anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(DocumentRefusedException.class)
                .hasMessageContaining("cannot change field");

        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
        Mockito.verify(indexShardWriterCache, never()).closeIfCurrent(any());
    }

    @Test
    void testFieldTypeClashWithAShardEmptiedByAPurge_goesToANewShard() {
        // Every stream has been purged from the shard, so it has no documents, but it keeps the old field types.
        final IllegalArgumentException clash = new IllegalArgumentException("cannot change field");
        Mockito.doThrow(clash).when(myIndexShardWriter).addDocument(any());
        Mockito.lenient().when(myIndexShardWriter.getDocumentCount()).thenReturn(0);
        Mockito.when(myIndexShardWriter.isFieldTypeClash(clash)).thenReturn(true);
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenAnswer(invocation -> invocation.<Long>getArgument(0) == 1L
                        ? myIndexShardWriter
                        : anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testPurgeBeforeWritingFindsTheLeaseLost_shardKeptAndOpenedAgain() {
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenReturn(myIndexShardWriter)
                .thenReturn(anotherIndexShardWriter);
        final IndexRunTracker tracker = Mockito.mock(IndexRunTracker.class);
        Mockito.doThrow(new IndexException("no longer holds the lease"))
                .when(tracker).beforeAdd(anyLong(), Mockito.eq(myIndexShardWriter));
        Mockito.when(myIndexShardWriter.isLeaseLost()).thenReturn(true);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument(), tracker);

        Mockito.verify(indexShardWriterCache).closeIfCurrent(myIndexShardWriter);
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        // The shard is fine, and is written to again once its lease can be claimed, rather than replaced.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testPurgeBeforeWritingFailsWithTheLeaseHeld_taskFailsAndWriterKept() {
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final IndexRunTracker tracker = Mockito.mock(IndexRunTracker.class);
        final IndexException purgeFailed = new IndexException("Unable to delete the documents",
                new IllegalStateException("merge failed"));
        Mockito.doThrow(purgeFailed).when(tracker).beforeAdd(anyLong(), Mockito.eq(myIndexShardWriter));
        final ActiveShards activeShards = createActiveShards();

        // Not taken for a lost lease, which would close the writer for every document, then replace the shard.
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument(), tracker)).isSameAs(purgeFailed);

        Mockito.verify(indexShardWriterCache, never()).closeIfCurrent(any());
        Mockito.verify(writers, times(1)).getOrOpenWriter(anyLong());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testPurgeBeforeWritingMeetsAnIoFailure_taskFailsAndShardKept() {
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final IndexRunTracker tracker = Mockito.mock(IndexRunTracker.class);
        final IndexException purgeFailed = new IndexException("Unable to delete the documents",
                new IOException("read failed"));
        Mockito.doThrow(purgeFailed).when(tracker).beforeAdd(anyLong(), Mockito.eq(myIndexShardWriter));
        final ActiveShards activeShards = createActiveShards();

        // Not taken for a lost lease, which would wait, then replace the shard.
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument(), tracker)).isSameAs(purgeFailed);

        Mockito.verify(writers, times(1)).getOrOpenWriter(anyLong());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testExtraLocalShards_windBackDownToShardsPerPartition() {
        final Set<Long> shardIds = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            shardIds.add(createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), i));
        }
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);

        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 2, 100, indexShardKey);
        for (int i = 0; i < 20; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        // Only the working set gets documents, so the rest are left to be searched, and no shard is made.
        final ArgumentCaptor<Long> shardIdCaptor = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(writers, times(20)).getOrOpenWriter(shardIdCaptor.capture());
        assertThat(new HashSet<>(shardIdCaptor.getAllValues())).hasSize(2);
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(5);
    }

    @Test
    void testLocalShards_mostRoomFirst() {
        createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 50);
        final long mostRoom = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 30);
        Mockito.when(writers.getOrOpenWriter(mostRoom)).thenReturn(anotherIndexShardWriter);

        createActiveShards().addDocument(new IndexDocument());

        Mockito.verify(writers).getOrOpenWriter(mostRoom);
    }

    @Test
    void testOpenShard_preferredToOneWithMoreRoom() {
        createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final long open = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 50);
        Mockito.when(indexShardWriterCache.getSlotState(anyLong())).thenReturn(State.CLOSED);
        Mockito.when(indexShardWriterCache.getSlotState(open)).thenReturn(State.OPEN);
        Mockito.when(writers.getOrOpenWriter(open)).thenReturn(anotherIndexShardWriter);

        createActiveShards().addDocument(new IndexDocument());

        Mockito.verify(writers).getOrOpenWriter(open);
    }

    @Test
    void testClashShardBusy_waitedForRatherThanAnotherMade() {
        final IllegalArgumentException clash = new IllegalArgumentException("Inconsistency of field data");
        Mockito.doThrow(clash).when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isFieldTypeClash(clash)).thenReturn(true);
        final AtomicInteger busyTimes = new AtomicInteger();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == 1L) {
                return myIndexShardWriter;
            }
            if (busyTimes.getAndDecrement() > 0) {
                // E.g. closing as it was idle.
                throw new ShardBusyException("closing");
            }
            return anotherIndexShardWriter;
        });
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey);
        activeShards.addDocument(new IndexDocument());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);

        busyTimes.set(3);
        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter, times(2)).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testInterruptedWhileLuceneWaits_taskStoppedNotDocumentRefused() {
        // As Lucene's ThreadInterruptedException carries it, e.g. from waiting for flushes to catch up.
        Mockito.doThrow(new RuntimeException(new InterruptedException()))
                .when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        try {
            assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                    .isInstanceOf(TaskTerminatedException.class);
            // Lucene cleared it, so it is set again for the task to see.
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void testWorkingSetMadeAgain_newShardsStillCapped() {
        final Set<Long> broken = ConcurrentHashMap.newKeySet();
        Mockito.lenient().when(indexShardWriterCache.getSlotState(anyLong())).thenAnswer(invocation ->
                broken.contains(invocation.<Long>getArgument(0))
                        ? State.BROKEN
                        : State.CLOSED);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            broken.add(invocation.getArgument(0));
            throw new ShardBrokenException("unreadable index");
        });
        final NewShardHistory history = new NewShardHistory();
        final ActiveShards first = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, ActiveShards.DEFAULT_BUSY_SHARD_WAIT,
                ActiveShards.DEFAULT_NEW_SHARD_WINDOW, ActiveShards.DEFAULT_SHARD_LIST_REFRESH, history);
        // The first shard, and the one most that may be made in the window, both break.
        assertThatThrownBy(() -> first.addDocument(new IndexDocument())).isInstanceOf(IndexException.class);
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);

        // E.g. as the index changed, or it aged out of its cache.
        assertThatThrownBy(() -> new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, ActiveShards.DEFAULT_BUSY_SHARD_WAIT,
                ActiveShards.DEFAULT_NEW_SHARD_WINDOW, ActiveShards.DEFAULT_SHARD_LIST_REFRESH, history))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("the most allowed");

        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testShardBroken_passedOverButOneBeingOpenedOrClosedIsUsed() {
        final long broken = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final long closing = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 20);
        createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 30);
        Mockito.when(indexShardWriterCache.getSlotState(anyLong())).thenReturn(State.CLOSED);
        Mockito.when(indexShardWriterCache.getSlotState(broken)).thenReturn(State.BROKEN);
        Mockito.when(indexShardWriterCache.getSlotState(closing)).thenReturn(State.CLOSING);
        Mockito.when(writers.getOrOpenWriter(closing)).thenReturn(anotherIndexShardWriter);

        // E.g. closed by the sweep as it was idle, which is waited for rather than another shard made.
        createActiveShards().addDocument(new IndexDocument());

        Mockito.verify(writers, times(1)).getOrOpenWriter(anyLong());
        Mockito.verify(writers).getOrOpenWriter(closing);
    }

    @Test
    void testShardMadeForAFieldTypeClash_keptByTheReload() throws InterruptedException {
        final IllegalArgumentException clash = new IllegalArgumentException("Inconsistency of field data");
        Mockito.doThrow(clash).when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isFieldTypeClash(clash)).thenReturn(true);
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenAnswer(invocation -> invocation.<Long>getArgument(0) == 1L
                        ? myIndexShardWriter
                        : anotherIndexShardWriter);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, ActiveShards.DEFAULT_BUSY_SHARD_WAIT,
                ActiveShards.DEFAULT_NEW_SHARD_WINDOW, Duration.ofMillis(200), new NewShardHistory());
        activeShards.addDocument(new IndexDocument());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);

        Thread.sleep(300);
        activeShards.addDocument(new IndexDocument());

        // Dropped, it would only have another made for the next such document.
        Mockito.verify(anotherIndexShardWriter, times(2)).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testLeaseLostWhileAdding_shardIsBusyNotADiskFailure() {
        // Lucene's lock refuses a new file once the lease has gone.
        Mockito.doThrow(new UncheckedIOException(new IOException("The lease is no longer held")))
                .when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isUnusable()).thenReturn(true);
        Mockito.when(myIndexShardWriter.isLeaseLost()).thenReturn(true);
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenReturn(myIndexShardWriter)
                .thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(indexShardWriterCache).closeIfCurrent(myIndexShardWriter);
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testTopUpFailed_notTriedAgainForEveryDocument() {
        final MockIndexShardDao dao = Mockito.spy(new MockIndexShardDao());
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, dao,
                new MockIndexShardCreator(() -> tempDir, dao), 2, 100, indexShardKey);
        final long good = dao.find(FindIndexShardCriteria.matchAll()).getValues().stream()
                .mapToLong(IndexShard::getId).min().orElseThrow();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == good) {
                return anotherIndexShardWriter;
            }
            throw new ShardBrokenException("unreadable index");
        });
        // Every new shard breaks, until no more may be made.
        for (int i = 0; i < 10; i++) {
            activeShards.addDocument(new IndexDocument());
        }
        assertThat(dao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(4);
        Mockito.clearInvocations(dao);

        for (int i = 0; i < 20; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        Mockito.verify(dao, Mockito.never()).find(any());
        Mockito.verify(anotherIndexShardWriter, times(30)).addDocument(any());
    }

    @Test
    void testReloadFailed_notTriedAgainForEveryDocument() throws InterruptedException {
        final MockIndexShardDao dao = Mockito.spy(new MockIndexShardDao());
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, dao,
                new MockIndexShardCreator(() -> tempDir, dao), 1, 100, indexShardKey,
                ActiveShards.DEFAULT_BUSY_SHARD_WAIT, ActiveShards.DEFAULT_NEW_SHARD_WINDOW, Duration.ofMillis(200),
                new NewShardHistory());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.doThrow(new RuntimeException("no database")).when(dao).find(any());
        Mockito.clearInvocations(dao);
        Thread.sleep(300);

        for (int i = 0; i < 20; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        // Tried again at the next refresh, while the shards in use take the documents.
        Mockito.verify(dao, times(1)).find(any());
        Mockito.verify(anotherIndexShardWriter, times(20)).addDocument(any());
    }

    @Test
    void testShardFull_toppedUpWithAnExistingShardBeforeMakingOne() {
        final long first = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final long second = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 20);
        Mockito.doThrow(new ShardFullException("Shard is full")).when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(first)).thenReturn(myIndexShardWriter);
        Mockito.when(writers.getOrOpenWriter(second)).thenReturn(anotherIndexShardWriter);

        createActiveShards().addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testBusyShardReplaced_usedAgainAfterTheNextReload() throws InterruptedException {
        final long busy = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, Duration.ofMillis(300),
                ActiveShards.DEFAULT_NEW_SHARD_WINDOW, Duration.ofMillis(500), new NewShardHistory());
        final AtomicBoolean busyNow = new AtomicBoolean(true);
        final AtomicBoolean replacementFull = new AtomicBoolean();
        Mockito.lenient().doAnswer(invocation -> {
            if (replacementFull.get()) {
                throw new ShardFullException("Shard is full");
            }
            return null;
        }).when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) != busy) {
                return myIndexShardWriter;
            }
            if (busyNow.get()) {
                throw new ShardBusyException("held by another node");
            }
            return anotherIndexShardWriter;
        });
        // Waited for, then replaced.
        activeShards.addDocument(new IndexDocument());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);

        // Once reloaded, the busy shard may be used again, rather than another made.
        busyNow.set(false);
        Thread.sleep(600);
        replacementFull.set(true);
        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testSharedShards_nodesTryDifferentOnesFirst() {
        for (int i = 0; i < 20; i++) {
            createShard(VolumeType.SHARED, "otherNode", 0);
        }
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);

        final Set<Long> firstChoices = new HashSet<>();
        for (int node = 0; node < 5; node++) {
            final NodeInfo otherNodeInfo = Mockito.mock(NodeInfo.class);
            Mockito.when(otherNodeInfo.getThisNodeName()).thenReturn("node" + node);
            final ActiveShards activeShards = new ActiveShards(otherNodeInfo, indexShardWriterCache,
                    indexShardDao, indexShardCreator, 1, 100, indexShardKey);
            activeShards.addDocument(new IndexDocument());
            final ArgumentCaptor<Long> shardIdCaptor = ArgumentCaptor.forClass(Long.class);
            Mockito.verify(writers, Mockito.atLeastOnce()).getOrOpenWriter(shardIdCaptor.capture());
            firstChoices.add(shardIdCaptor.getValue());
        }

        // So that they don't all try to claim the same shard.
        assertThat(firstChoices).hasSizeGreaterThan(1);
    }

    @Test
    void testShardBroken_replaced() {
        final ActiveShards activeShards = createActiveShards();
        final long brokenShardId = indexShardDao.find(FindIndexShardCriteria.matchAll()).getFirst().getId();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.when(writers.getOrOpenWriter(brokenShardId)).thenThrow(new ShardBrokenException("deleted"));

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testWriterFindsTheShardCorrupt_closedAndShardReplaced() {
        Mockito.doThrow(new IllegalStateException("tragic")).when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isUnusable()).thenReturn(true);
        Mockito.when(myIndexShardWriter.getCorruptReason()).thenReturn("checksum failed");
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenReturn(myIndexShardWriter)
                .thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        // Closing it marks the shard as corrupt, and the document goes to a new shard.
        Mockito.verify(indexShardWriterCache).closeIfCurrent(myIndexShardWriter);
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testNodeError_taskFailsAndShardKept() {
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenThrow(new UncheckedIOException(new IOException("volume unreadable")));
        final ActiveShards activeShards = createActiveShards();

        // Every shard would meet it, so the task fails and is run again, rather than make a shard.
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(UncheckedIOException.class);

        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
        Mockito.verify(writers, Mockito.times(1)).getOrOpenWriter(anyLong());
    }

    @Test
    void testWriterBrokenByAnIoFailure_taskFailsUncountedAndShardKept() {
        final RuntimeException diskFull = new IllegalStateException("tragic", new IOException("disk full"));
        Mockito.doThrow(diskFull).when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isUnusable()).thenReturn(true);
        // As the Lucene writer says of an IO exception, which it throws wrapped.
        Mockito.lenient().when(myIndexShardWriter.isBrokenBy(diskFull)).thenReturn(false);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        // No fault of the document's, so not one that counts against the task.
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isSameAs(diskFull)
                .isNotInstanceOf(DocumentBrokeWriterException.class);

        Mockito.verify(indexShardWriterCache).closeIfCurrent(myIndexShardWriter);
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testIoFailureOfAUsableWriter_taskFailsAndDocumentNotRefused() {
        final RuntimeException ioFailure = new UncheckedIOException(new IOException("read failed"));
        Mockito.doThrow(ioFailure).when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isSameAs(ioFailure);

        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testCapReachedWithShardsLeft_documentsGoToThem() {
        final ActiveShards activeShards = createActiveShards(2);
        final List<IndexShard> start = indexShardDao.find(FindIndexShardCriteria.matchAll()).getValues();
        final long good = start.stream().mapToLong(IndexShard::getId).min().orElseThrow();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == good) {
                return anotherIndexShardWriter;
            }
            throw new ShardBrokenException("unreadable index");
        });

        for (int i = 0; i < 10; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        // Two to start with and two replacements, after which the healthy shard takes every document.
        Mockito.verify(anotherIndexShardWriter, times(10)).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(4);
    }

    @Test
    void testCapReachedPartWayThroughTopUp_shardsMadeAreKept() {
        final ActiveShards activeShards = createActiveShards(2);
        final long good = indexShardDao.find(FindIndexShardCriteria.matchAll()).getValues().stream()
                .mapToLong(IndexShard::getId).max().orElseThrow();
        final AtomicBoolean goodIsFull = new AtomicBoolean();
        Mockito.doAnswer(invocation -> {
            if (goodIsFull.get()) {
                throw new ShardFullException("Shard is full");
            }
            return null;
        }).when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            final long id = invocation.<Long>getArgument(0);
            if (id == good) {
                return myIndexShardWriter;
            }
            if (id <= good + 2) {
                // The other shard to start with, and the two replacements that fill the window.
                throw new ShardBrokenException("unreadable index");
            }
            return anotherIndexShardWriter;
        });
        for (int i = 0; i < 3; i++) {
            activeShards.addDocument(new IndexDocument());
        }
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(4);

        // The full shard's replacement is made without counting, and the next is past the cap.
        goodIsFull.set(true);
        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(5);
    }

    @Test
    void testShardFoundFullByTwoThreads_onlyOneReplacementUncounted() throws Exception {
        final CyclicBarrier bothAdding = new CyclicBarrier(2);
        final AtomicInteger adds = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (adds.incrementAndGet() <= 2) {
                bothAdding.await(5, TimeUnit.SECONDS);
                throw new ShardFullException("Shard is full");
            }
            return null;
        }).when(myIndexShardWriter).addDocument(any());
        final ActiveShards activeShards = createActiveShards();
        final long first = indexShardDao.find(FindIndexShardCriteria.matchAll()).getFirst().getId();
        final Set<Long> broken = ConcurrentHashMap.newKeySet();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            final long id = invocation.<Long>getArgument(0);
            if (broken.contains(id) || id > first + 1) {
                throw new ShardBrokenException("unreadable index");
            }
            return id == first
                    ? myIndexShardWriter
                    : anotherIndexShardWriter;
        });
        final ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            final Future<?> a = executor.submit(() -> activeShards.addDocument(new IndexDocument()));
            final Future<?> b = executor.submit(() -> activeShards.addDocument(new IndexDocument()));
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);

        // The full shard was replaced once, so its credit is used up, and the next replacement is counted.
        broken.add(first + 1);
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class);
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(3);
    }

    @Test
    void testShardOfAnotherNode_leavesAndAnotherShardTakesDocument() {
        final ActiveShards activeShards = createActiveShards();
        final long otherNodes = indexShardDao.find(FindIndexShardCriteria.matchAll()).getFirst().getId();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == otherNodes) {
                throw new ShardOfAnotherNodeException("on a local volume of node B");
            }
            return anotherIndexShardWriter;
        });

        // The shard leaves, as this node can never write to it, and the document goes to the one that takes
        // its place.
        activeShards.addDocument(new IndexDocument());
        activeShards.addDocument(new IndexDocument());

        // Replaced without counting, as nothing is wrong with it.
        Mockito.verify(writers, times(1)).getOrOpenWriter(otherNodes);
        Mockito.verify(anotherIndexShardWriter, times(2)).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testShardOfAnotherNode_replacedWithoutCounting() {
        final ActiveShards activeShards = createActiveShards();
        final long otherNodes = indexShardDao.find(FindIndexShardCriteria.matchAll()).getFirst().getId();
        // The shard made in place of another node's shard is full, which is no fault either, and only one
        // counted shard may be made in the window, as one is written to at once. Both replacements are made
        // only if neither is counted.
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            final long id = invocation.<Long>getArgument(0);
            if (id == otherNodes) {
                throw new ShardOfAnotherNodeException("on a local volume of node B");
            }
            if (id == otherNodes + 1) {
                throw new ShardFullException("full");
            }
            return anotherIndexShardWriter;
        });

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(3);
    }

    @Test
    void testNewShardsKeepBreaking_capReachedAndDocumentFailsSayingWhy() {
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenThrow(new ShardBrokenException("unreadable index"));
        final ActiveShards activeShards = createActiveShards();

        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining(indexShardKey.toString())
                .hasMessageContaining("unreadable index");

        // One shard to start with, and only one more in the window, as one is written to at once.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class);
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testNewShardWindowPassed_shardsCanBeMadeAgain() throws InterruptedException {
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, ActiveShards.DEFAULT_BUSY_SHARD_WAIT,
                Duration.ofMillis(200), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, new NewShardHistory());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenThrow(new ShardBrokenException("unreadable index"));
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument())).isInstanceOf(IndexException.class);
        Mockito.reset(writers);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);

        Thread.sleep(300);
        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
    }

    @Test
    void testDeletedShards_replacedWithoutCountingAgainstTheCap() {
        final AtomicInteger opens = new AtomicInteger();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (opens.incrementAndGet() <= 3) {
                throw new ShardDeletedException("deleted");
            }
            return anotherIndexShardWriter;
        });
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(4);
    }

    @Test
    void testFullShards_replacedWithoutCountingAgainstTheCap() {
        final AtomicInteger adds = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (adds.incrementAndGet() <= 3) {
                throw new ShardFullException("Shard is full");
            }
            return null;
        }).when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        // Filling shards is no fault, so however many fill they are replaced.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(4);
    }

    @Test
    void testClashShardFull_noCreditLeftToPassTheCap() {
        final IllegalArgumentException clash = new IllegalArgumentException("cannot change field");
        Mockito.doThrow(clash).when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isFieldTypeClash(clash)).thenReturn(true);
        final AtomicInteger clashAdds = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (clashAdds.incrementAndGet() == 2) {
                throw new ShardFullException("Shard is full");
            }
            return null;
        }).when(anotherIndexShardWriter).addDocument(any());
        final AtomicBoolean allBroken = new AtomicBoolean();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (allBroken.get()) {
                throw new ShardBrokenException("unreadable index");
            }
            return invocation.<Long>getArgument(0) == 1L
                    ? myIndexShardWriter
                    : anotherIndexShardWriter;
        });
        final ActiveShards activeShards = createActiveShards();
        activeShards.addDocument(new IndexDocument());
        // The clash shard fills, and another is made for the field's new type.
        activeShards.addDocument(new IndexDocument());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(3);

        allBroken.set(true);
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("the most allowed");

        // Only the one new shard that may be made in the window, as one is written to at once.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(4);
    }

    @Test
    void testDocumentRefusedByAShardWhoseFieldTypeHasChanged_goesToANewShard() {
        // The existing shard holds a field of a type that has since changed.
        final IllegalArgumentException clash = new IllegalArgumentException("Inconsistency of field data");
        Mockito.doThrow(clash).when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isFieldTypeClash(clash)).thenReturn(true);
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenAnswer(invocation -> invocation.<Long>getArgument(0) == 1L
                        ? myIndexShardWriter
                        : anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testLeaseHeldByAnotherNodeForAWhile_waitedForAndNoShardIsMade() {
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenThrow(new ShardBusyException("another node holds the lease"))
                .thenThrow(new ShardBusyException("another node holds the lease"))
                .thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testWaitForTheLockLongerThanTheBusyWait_busyShardStillWaitedFor() throws Exception {
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, Duration.ofMillis(300),
                ActiveShards.DEFAULT_NEW_SHARD_WINDOW, ActiveShards.DEFAULT_SHARD_LIST_REFRESH, new NewShardHistory());
        final CountDownLatch firstHoldsLock = new CountDownLatch(1);
        final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            final String thread = Thread.currentThread().getName();
            final int call = calls.computeIfAbsent(thread, k -> new AtomicInteger()).incrementAndGet();
            if (thread.equals("first") && call == 2) {
                // Under the lock, e.g. a slow open of a shard, for longer than the busy wait.
                firstHoldsLock.countDown();
                Thread.sleep(600);
                return myIndexShardWriter;
            } else if (call <= 2) {
                throw new ShardBusyException("closing");
            }
            return myIndexShardWriter;
        });
        final Thread first = new Thread(() -> activeShards.addDocument(new IndexDocument()), "first");
        final Thread second = new Thread(() -> activeShards.addDocument(new IndexDocument()), "second");

        first.start();
        assertThat(firstHoldsLock.await(10, TimeUnit.SECONDS)).isTrue();
        second.start();
        first.join(10_000);
        second.join(10_000);

        // The second waited 600ms for the lock, which is not time spent waiting for the busy shard.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
        Mockito.verify(myIndexShardWriter, Mockito.times(2)).addDocument(any());
    }

    @Test
    void testShardBusyForLongerThanTheWait_newShardIsMade() {
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, Duration.ofMillis(300),
                ActiveShards.DEFAULT_NEW_SHARD_WINDOW, ActiveShards.DEFAULT_SHARD_LIST_REFRESH, new NewShardHistory());
        final long busyShardId = indexShardDao.find(FindIndexShardCriteria.matchAll()).getFirst().getId();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.when(writers.getOrOpenWriter(busyShardId))
                .thenThrow(new ShardBusyException("another node holds the lease"));
        final long startMs = System.currentTimeMillis();

        activeShards.addDocument(new IndexDocument());

        // A shard that stays busy must not stop the partition for good.
        assertThat(System.currentTimeMillis() - startMs).isGreaterThanOrEqualTo(300);
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);

        // It is replaced, rather than tried again for every later document.
        Mockito.clearInvocations(writers);
        activeShards.addDocument(new IndexDocument());
        Mockito.verify(writers, never()).getOrOpenWriter(busyShardId);
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
    }

    @Test
    void testTaskStoppedWhileWaitingForAnOpen_shardKeptAndNoneMade() {
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenThrow(new TaskTerminatedException());
        final ActiveShards activeShards = createActiveShards();

        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(TaskTerminatedException.class);

        // The shard is fine, so it is neither dropped nor replaced.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
        Mockito.doReturn(myIndexShardWriter).when(writers).getOrOpenWriter(anyLong());
        activeShards.addDocument(new IndexDocument());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testNodeStopping_noShardIsMade() {
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenThrow(new NodeStoppingException("stopping"));
        final ActiveShards activeShards = createActiveShards();

        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(NodeStoppingException.class);

        // Before, each try made a new shard, which also failed to open.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testRunTrackingFails_shardStaysInUse() {
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final IndexRunTracker tracker = Mockito.mock(IndexRunTracker.class);
        Mockito.doThrow(new RuntimeException("lock wait timeout")).when(tracker).beforeAdd(anyLong(), any());
        final ActiveShards activeShards = createActiveShards();

        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument(), tracker))
                .isInstanceOf(IndexRunTrackingException.class)
                .hasMessageContaining("lock wait timeout");

        Mockito.verify(myIndexShardWriter, never()).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
    }

    @Test
    void testRefusedByAnOldShardOnly_isNotTheDocumentsFault() {
        // The old shard holds a field of a type that has since changed, and no new shard can be opened.
        final IllegalArgumentException clash = new IllegalArgumentException("Inconsistency of field data");
        Mockito.doThrow(clash).when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isFieldTypeClash(clash)).thenReturn(true);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == 1L) {
                return myIndexShardWriter;
            }
            throw new IndexException("Unable to claim the lease");
        });
        final ActiveShards activeShards = createActiveShards();

        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class)
                .isNotInstanceOf(DocumentRefusedException.class);
    }

    @Test
    void testRunTracker_toldOfEachDocumentAroundTheAdd() {
        Mockito.when(myIndexShardWriter.getWriterId()).thenReturn("writer");
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final IndexRunTracker tracker = Mockito.mock(IndexRunTracker.class);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument(), tracker);

        final InOrder inOrder = Mockito.inOrder(tracker, myIndexShardWriter);
        inOrder.verify(tracker).beforeAdd(anyLong(), Mockito.eq(myIndexShardWriter));
        inOrder.verify(myIndexShardWriter).addDocument(any());
        inOrder.verify(tracker).added(anyLong(), Mockito.eq("writer"));
    }

    @Test
    void testRunTracker_shardFull_toldTheAddFailed() {
        Mockito.when(myIndexShardWriter.getWriterId()).thenReturn("writer");
        Mockito.doThrow(new ShardFullException("full")).when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenReturn(myIndexShardWriter)
                .thenReturn(anotherIndexShardWriter);
        final IndexRunTracker tracker = Mockito.mock(IndexRunTracker.class);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument(), tracker);

        Mockito.verify(tracker).addFailed(anyLong(), Mockito.eq("writer"));
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
    }

    @Test
    void testRunTracker_runStopped_documentIsNotAdded() {
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(myIndexShardWriter);
        final IndexRunTracker tracker = Mockito.mock(IndexRunTracker.class);
        Mockito.doThrow(new RunStoppedException("replaced")).when(tracker).beforeAdd(anyLong(), any());
        final ActiveShards activeShards = createActiveShards();

        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument(), tracker))
                .isInstanceOf(RunStoppedException.class);

        Mockito.verify(myIndexShardWriter, never()).addDocument(any());
        Mockito.verify(indexShardWriterCache, never()).closeIfCurrent(any());
    }

    private ActiveShards createActiveShards(final int shardsPerPartition) {
        return new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao, indexShardCreator,
                shardsPerPartition, 100, indexShardKey, Duration.ofMillis(300),
                ActiveShards.DEFAULT_NEW_SHARD_WINDOW, ActiveShards.DEFAULT_SHARD_LIST_REFRESH, new NewShardHistory());
    }

    // A closed shard with room, of the given node, on a volume of the given type.
    private long createShard(final VolumeType volumeType, final String nodeName, final int documentCount) {
        final IndexVolume volume = IndexVolume.builder()
                .bytesUsed(0L)
                .bytesTotal(1000L)
                .state(VolumeUseState.ACTIVE)
                .volumeType(volumeType)
                .build();
        final IndexShard indexShard = indexShardDao.create(indexShardKey, volume, nodeName,
                LuceneVersionUtil.CURRENT_LUCENE_VERSION.getDisplayValue());
        indexShardDao.setStatus(indexShard.getId(), IndexShardStatus.CLOSED);
        indexShardDao.update(indexShard.getId(), documentCount, null, null, null, null);
        return indexShard.getId();
    }

    private ActiveShards createActiveShards() {
        return new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey);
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
        indexShardDao.update(myIndexShard.getId(), documentCount, 0L, 0L, 0L, null);

        Mockito.lenient().when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.lenient().when(writers.getOrOpenWriter(myIndexShard.getId()))
                .thenReturn(myIndexShardWriter);

        // when we get the active shards
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, maxDocsPerShard, indexShardKey);
        // and add a document
        activeShards.addDocument(new IndexDocument());

        // then verify whether the document is added to the associated shard writer or not
        Mockito.verify(myIndexShardWriter, isDocumentAdded).addDocument(any());
    }


    // --------------------------------------------------------------------------------


    // Stands in for the opening of a shard's writer by a use of the writer cache.
    interface WriterSource {

        IndexShardWriter getOrOpenWriter(long indexShardId);
    }
}
