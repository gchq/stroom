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
import stroom.index.shared.LuceneVersion;
import stroom.index.shared.LuceneVersionUtil;
import stroom.node.api.NodeInfo;
import stroom.node.mock.MockNodeInfo;
import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.time.StroomDuration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atMost;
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
    // Moved on by tests, on top of the real clock, so that waits still pass.
    final AtomicLong clockOffsetMs = new AtomicLong();
    // For the tests of field type clashes: each shard's writer, and the type of the field that it holds.
    final Map<Long, IndexShardWriter> typedWriters = new ConcurrentHashMap<>();
    final Map<Long, String> shardTypes = new ConcurrentHashMap<>();
    final Map<Long, AtomicInteger> typedAdds = new ConcurrentHashMap<>();
    volatile String documentType = "a";
    // A thread's own document type, if set, in place of documentType.
    final ThreadLocal<String> threadType = new ThreadLocal<>();

    @BeforeEach
    void setup() {
        Mockito.lenient().when(indexShardWriterCache.withWriter(anyLong(), any())).thenAnswer(invocation ->
                invocation.<Function<IndexShardWriter, Object>>getArgument(1)
                        .apply(writers.getOrOpenWriter(invocation.<Long>getArgument(0))));
        // The slot's own decision on how an add went, made through the mocked uses above.
        Mockito.lenient().when(indexShardWriterCache.addDocument(anyLong(), any(), any())).thenCallRealMethod();
        indexShardDao.setClock(this::now);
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
        Mockito.when(indexShardWriterCache.getSlotFacts(anyLong())).thenReturn(SlotFacts.NONE);
        Mockito.when(indexShardWriterCache.getSlotFacts(open)).thenReturn(new SlotFacts(State.OPEN, null, false));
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
    void testAtTheCapWithNoShardLeft_documentFailsWithoutWaiting() {
        // Every new shard's volume fails as it opens, so each leaves, until no more may be made.
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenThrow(new ShardVolumeFailedException(
                "volume failed", new UncheckedIOException(new IOException("Volume path not found"))));
        // Long enough that a document that waits it out fails the test.
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, Duration.ofSeconds(30), Duration.ofSeconds(60),
                ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);

        for (int i = 0; i < 3; i++) {
            assertThat(CompletableFuture.runAsync(() -> assertThatThrownBy(() ->
                            activeShards.addDocument(new IndexDocument()))
                            .isInstanceOf(IndexException.class)
                            .hasMessageContaining("the most allowed", "volume failed")))
                    .succeedsWithin(Duration.ofSeconds(10));
        }
        assertThat(countShards()).isEqualTo(2);
    }

    @Test
    void testClashShardStillToTakeItsDocument_otherDocumentsWaitForIt() {
        createTypedActiveShards(1);
        // Long enough that only failing at once fails the test.
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, Duration.ofSeconds(5), Duration.ofSeconds(10),
                ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        addTyped(activeShards, "a");
        final AtomicBoolean firstBroken = new AtomicBoolean();
        final AtomicBoolean clashShardOpen = new AtomicBoolean();
        final CountDownLatch clashShardOpening = new CountDownLatch(1);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            final long id = invocation.<Long>getArgument(0);
            if (id == 1L && firstBroken.get()) {
                throw new ShardBrokenException("unreadable index");
            }
            if (id == 2L && !clashShardOpen.get()) {
                clashShardOpening.countDown();
                throw new ShardBusyException("opening");
            }
            return typedWriters.get(id);
        });
        final CompletableFuture<Void> maker = CompletableFuture.runAsync(() -> {
            threadType.set("b");
            activeShards.addDocument(new IndexDocument());
        });
        awaitLatch(clashShardOpening);
        // The old shard breaks, which leaves the partition at its cap with only the shard made for the clash,
        // held back for its document, which opens two seconds later.
        firstBroken.set(true);
        CompletableFuture.runAsync(() -> {
            ThreadUtil.sleep(2_000);
            clashShardOpen.set(true);
        });

        addTyped(activeShards, "b");

        assertThat(maker).succeedsWithin(Duration.ofSeconds(10));
        assertThat(typedAdds(2)).isEqualTo(2);
        assertThat(countShards()).isEqualTo(2);
    }

    @Test
    void testChoiceBeingMadeAtTheCap_documentWaitsForIt() {
        final MockIndexShardDao dao = Mockito.spy(new MockIndexShardDao());
        final AtomicBoolean broken = new AtomicBoolean(true);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (broken.get()) {
                dao.markCorrupt(invocation.<Long>getArgument(0), null, "checksum failed");
                throw new ShardBrokenException("marked as corrupt");
            }
            return anotherIndexShardWriter;
        });
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, dao,
                new MockIndexShardCreator(() -> tempDir, dao), 1, 100, indexShardKey, Duration.ofSeconds(5),
                Duration.ofSeconds(10), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        // Every new shard is found corrupt, until no more may be made.
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument())).isInstanceOf(IndexException.class);
        // An operator deletes them, and the shards are chosen again by a query that is slow.
        broken.set(false);
        dao.setStatus(1L, IndexShardStatus.DELETED);
        dao.setStatus(2L, IndexShardStatus.DELETED);
        final CountDownLatch inQuery = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        Mockito.doAnswer(invocation -> {
            inQuery.countDown();
            awaitLatch(release);
            return invocation.callRealMethod();
        }).doCallRealMethod().when(dao).findShardsToChoose(any(), any(), any());
        activeShards.chooseAgain();
        clockOffsetMs.addAndGet(ActiveShards.LEAST_CHOICE_INTERVAL.toMillis());
        final CompletableFuture<Void> chooser = CompletableFuture.runAsync(() ->
                activeShards.addDocument(new IndexDocument()));
        awaitLatch(inQuery);

        final CompletableFuture<Void> other = CompletableFuture.runAsync(() ->
                activeShards.addDocument(new IndexDocument()));

        // It waits for the choice being made, rather than fail on the one it replaces.
        ThreadUtil.sleep(300);
        assertThat(other).isNotDone();
        release.countDown();
        assertThat(chooser).succeedsWithin(Duration.ofSeconds(10));
        assertThat(other).succeedsWithin(Duration.ofSeconds(10));
        Mockito.verify(anotherIndexShardWriter, times(2)).addDocument(any());
    }

    @Test
    void testShardsOutAfterTheirVolumeFailed_triedAgainOnceTheirTimeOutEnds() {
        final AtomicBoolean volumeFailed = new AtomicBoolean(true);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (volumeFailed.get()) {
                throw new ShardVolumeFailedException("volume failed",
                        new UncheckedIOException(new IOException("Volume path not found")));
            }
            return anotherIndexShardWriter;
        });
        // A refresh far later than their time out, so only its end has the shards chosen again, and a busy wait
        // long enough that the first document fails only once nothing could take it.
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, Duration.ofSeconds(5), Duration.ofSeconds(10),
                Duration.ofHours(1), this::now);
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument())).isInstanceOf(IndexException.class);
        assertThat(countShards()).isEqualTo(2);
        // The volume is back.
        volumeFailed.set(false);
        clockOffsetMs.addAndGet(ActiveShards.LEFT_AT_FAULT_HOLD.toMillis());

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(countShards()).isEqualTo(2);
    }

    @Test
    void testRepeatedCorruption_heldToTheCapADay() {
        // Each new shard is found corrupt as it opens, which marks it so.
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            indexShardDao.markCorrupt(invocation.<Long>getArgument(0), null, "checksum failed");
            throw new ShardBrokenException("marked as corrupt");
        });
        final ActiveShards activeShards = createActiveShards();
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("the most allowed");
        assertThat(countShards()).isEqualTo(2);
        // Listed by the health check, naming the CORRUPT shards to delete once the cause is fixed, once the
        // shards are next chosen from the database.
        assertThat(activeShards.describeLimitReached()).hasValueSatisfying(limit -> assertThat(limit.reason())
                .contains("the most allowed"));
        clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.toMillis());
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument())).isInstanceOf(IndexException.class);
        assertThat(activeShards.describeLimitReached()).hasValueSatisfying(limit -> assertThat(limit.reason())
                .contains("the most allowed", "its tasks fail", "CORRUPT shards", "[1, 2]"));
        clockOffsetMs.addAndGet(-ActiveShards.DEFAULT_SHARD_LIST_REFRESH.toMillis());

        // Made again, e.g. as the index changed, it makes no more while they were marked within the day.
        clockOffsetMs.addAndGet(Duration.ofHours(23).toMillis());
        final ActiveShards again = createActiveShards();
        assertThatThrownBy(() -> again.addDocument(new IndexDocument())).isInstanceOf(IndexException.class);
        assertThat(countShards()).isEqualTo(2);

        // A day after they were marked they no longer count, so as many again may be made.
        clockOffsetMs.addAndGet(Duration.ofHours(2).toMillis());
        final ActiveShards later = createActiveShards();
        assertThatThrownBy(() -> later.addDocument(new IndexDocument())).isInstanceOf(IndexException.class);
        assertThat(countShards()).isEqualTo(4);
    }

    @Test
    void testCorruptShards_countTowardsTheCapForADayOnly() {
        // Marked by hand, with no time, and marked more than a day ago: neither counts.
        final long byHand = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        indexShardDao.setStatus(byHand, IndexShardStatus.CORRUPT);
        indexShardDao.setClock(() -> now() - Duration.ofHours(25).toMillis());
        indexShardDao.markCorrupt(createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10), null, "old");
        indexShardDao.setClock(this::now);
        // Marked an hour ago, which counts, as does the healthy shard.
        indexShardDao.setClock(() -> now() - Duration.ofHours(1).toMillis());
        indexShardDao.markCorrupt(createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10), null, "recent");
        indexShardDao.setClock(this::now);
        final long healthy = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        Mockito.when(writers.getOrOpenWriter(healthy)).thenThrow(new ShardBrokenException("unreadable index"));
        Mockito.when(writers.getOrOpenWriter(Mockito.longThat(id -> id != healthy)))
                .thenReturn(anotherIndexShardWriter);

        // At the cap of two counted shards, so none is made in place of the one that broke.
        assertThatThrownBy(() -> createActiveShards().addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("the most allowed");
        assertThat(countShards()).isEqualTo(4);

        // Once the recent one is a day old, a shard is made in its place.
        clockOffsetMs.addAndGet(Duration.ofHours(24).toMillis());
        createActiveShards().addDocument(new IndexDocument());
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(countShards()).isEqualTo(5);
    }

    @Test
    void testLastChoiceExpiringWithClashShards_clashShardStaysChosen() {
        final ActiveShards activeShards = createTypedActiveShards(1);
        addTyped(activeShards, "a");
        addTyped(activeShards, "b");
        assertThat(countShards()).isEqualTo(2);

        // Chosen again from the facts, which say nothing of clashes: the shards chosen last come first.
        clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.multipliedBy(2).toMillis());
        Mockito.clearInvocations(typedWriters.get(1L));
        addTyped(activeShards, "b");

        // Dropped, it would only have another made for the next such document, or be swapped back in by it.
        assertThat(countShards()).isEqualTo(2);
        assertThat(typedAdds(2)).isEqualTo(2);
        assertThat(activeShards.getChosenShardIds()).containsExactly(2L);
        Mockito.verify(typedWriters.get(1L), never()).addDocument(any());
    }

    @Test
    void testManyClashingDocumentsWithinAMinute_oneShardMade() {
        final ActiveShards activeShards = createTypedActiveShards(1);
        addTyped(activeShards, "a");

        for (int i = 0; i < 50; i++) {
            addTyped(activeShards, "b");
        }

        assertThat(countShards()).isEqualTo(2);
        assertThat(typedAdds(2)).isEqualTo(50);
    }

    @Test
    void testTypesAlternating_shardsSwapRatherThanMore() {
        final ActiveShards activeShards = createTypedActiveShards(1);

        for (int i = 0; i < 20; i++) {
            addTyped(activeShards, i % 2 == 0
                    ? "a"
                    : "b");
        }

        // The shard that took a document the chosen one refused swaps places with it.
        assertThat(countShards()).isEqualTo(2);
        assertThat(typedAdds(1)).isEqualTo(10);
        assertThat(typedAdds(2)).isEqualTo(10);
    }

    @Test
    void testClashShardBeingOpenedForItsDocument_documentsOfTheOldTypeGoToTheOldShard() throws Exception {
        final ActiveShards activeShards = createTypedActiveShards(1);
        addTyped(activeShards, "a");
        final CountDownLatch makerAtClashShard = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        // The clash shard's open is slow for the document it was made for.
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            final long id = invocation.<Long>getArgument(0);
            if (id == 2L && "b".equals(threadType.get()) && makerAtClashShard.getCount() > 0) {
                makerAtClashShard.countDown();
                awaitLatch(release);
            }
            return typedWriters.get(id);
        });
        final CompletableFuture<Void> maker = CompletableFuture.runAsync(() -> {
            threadType.set("b");
            activeShards.addDocument(new IndexDocument());
        });
        awaitLatch(makerAtClashShard);

        // Meanwhile, other threads go on with the old type.
        for (int i = 0; i < 5; i++) {
            addTyped(activeShards, "a");
        }
        release.countDown();

        // None of them fixed the new shard's type before its document was in it, so it isn't refused.
        assertThat(maker).succeedsWithin(Duration.ofSeconds(10));
        assertThat(typedAdds(1)).isEqualTo(6);
        assertThat(typedAdds(2)).isOne();
        assertThat(shardTypes.get(2L)).isEqualTo("b");
        assertThat(activeShards.getChosenShardIds()).containsExactly(2L);
        assertThat(countShards()).isEqualTo(2);
    }

    @Test
    void testCandidateThatClashed_notTriedAgainWhileTheDocumentWaits() {
        // Chosen first as it has the most room, then the other two, of which the third is busy at first.
        final long chosen = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 0);
        final long clashing = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 1);
        final long busy = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 2);
        shardTypes.put(chosen, "a");
        shardTypes.put(clashing, "a");
        final ActiveShards activeShards = createTypedActiveShards(1);
        final AtomicInteger busyOpens = new AtomicInteger();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            final long id = invocation.<Long>getArgument(0);
            if (id == busy && busyOpens.getAndIncrement() == 0) {
                throw new ShardBusyException("opening");
            }
            return typedWriters.get(id);
        });

        addTyped(activeShards, "b");

        assertThat(typedAdds(busy)).isOne();
        Mockito.verify(typedWriters.get(clashing), times(1)).addDocument(any());
        assertThat(countShards()).isEqualTo(3);
    }

    @Test
    void testShardThatTookAClashingDocument_swapsIntoTheChosenSet() {
        final ActiveShards activeShards = createTypedActiveShards(1);
        addTyped(activeShards, "a");
        addTyped(activeShards, "b");

        for (int i = 0; i < 10; i++) {
            addTyped(activeShards, "a");
        }

        // The first shard took the first such document in place of the clash shard, so the rest go straight
        // to it, rather than each be refused by the clash shard first. The clash shard took one document, and
        // refused the first of these twice, on its first try and on its next.
        assertThat(typedAdds(1)).isEqualTo(11);
        Mockito.verify(typedWriters.get(2L), times(3)).addDocument(any());
        assertThat(activeShards.getChosenShardIds()).containsExactly(1L);
    }

    @Test
    void testSecondTypeChangeAtTheCap_clashShardStillMade() {
        final ActiveShards activeShards = createTypedActiveShards(1);
        addTyped(activeShards, "a");
        addTyped(activeShards, "b");
        // Two counted shards, the cap for one shard written to at once.
        assertThat(countShards()).isEqualTo(2);

        // Clash shards are made outside the cap, within the allowance.
        addTyped(activeShards, "c");

        assertThat(countShards()).isEqualTo(3);
        assertThat(typedAdds(3)).isOne();
    }

    @Test
    void testClashAllowanceOnAStaticIndex_taskFails() {
        final ActiveShards activeShards = createTypedActiveShards(1);
        for (final String type : List.of("a", "b", "c", "d")) {
            addTyped(activeShards, type);
        }
        assertThat(countShards()).isEqualTo(4);

        // The index's own fields have changed type too often: a node error, so the task is run again later.
        documentType = "e";
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class)
                .isNotInstanceOf(DocumentRefusedException.class)
                .hasMessageContaining("most that field type clashes may make");
        assertThat(countShards()).isEqualTo(4);
        // Listed by the health check, as its tasks fail until an operator changes the index.
        assertThat(activeShards.describeLimitReached())
                .hasValueSatisfying(limit -> assertThat(limit.reason()).contains("field type clashes"));
    }

    @Test
    void testClashAllowanceOnADynamicIndex_documentRefused() {
        final ActiveShards activeShards = createTypedActiveShards(1);
        for (final String type : List.of("a", "b", "c", "d")) {
            addTyped(activeShards, type);
        }

        // Types that come from the documents could change for ever, so the document is refused and skipped.
        documentType = "e";
        final IndexDocument document = new IndexDocument();
        document.setDynamicFields(true);
        assertThatThrownBy(() -> activeShards.addDocument(document))
                .isInstanceOf(DocumentRefusedException.class)
                .hasMessageContaining("most that field type clashes may make");
        assertThat(countShards()).isEqualTo(4);

        // The types it had before still go to their shards.
        addTyped(activeShards, "a");
        assertThat(typedAdds(1)).isEqualTo(2);
        // Its documents are refused, not its tasks failed, so the health check doesn't list it.
        assertThat(activeShards.describeLimitReached()).isEmpty();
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
    void testCapReached_neitherChosenAgainNorTriedForEveryDocument() {
        final MockIndexShardDao dao = Mockito.spy(new MockIndexShardDao());
        final MockIndexShardCreator creator = Mockito.spy(new MockIndexShardCreator(() -> tempDir, dao));
        final long good = createShard(dao, VolumeType.LOCAL, nodeInfo.getThisNodeName(), 0);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, dao, creator, 2, 100,
                indexShardKey, Duration.ofMillis(300), Duration.ofMillis(600),
                ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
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
        assertThat(countShards(dao)).isEqualTo(4);
        Mockito.clearInvocations(dao, creator);

        for (int i = 0; i < 20; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        // At most once, a second after the broken shards left, and still at the cap.
        Mockito.verify(dao, atMost(1)).findShardsToChoose(any(), any(), any());
        Mockito.verify(creator, never()).createIndexShard(any(), any(), any(), any());
        Mockito.verify(anotherIndexShardWriter, times(30)).addDocument(any());
    }

    @Test
    void testPermitWaitOfZero_documentWaitsWithoutLimit() {
        createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final AtomicInteger calls = new AtomicInteger();
        // Busy waiting for a permit for well past twice the busy wait, then free.
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() <= 12) {
                throw new ShardBusyException("waiting for a commit permit", true);
            }
            return anotherIndexShardWriter;
        });
        // A flushTimeout of zero means no limit, as it does for the writer's own waits.
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, Duration.ofMillis(300), Duration.ZERO,
                ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(countShards()).isOne();
    }

    @Test
    void testChosenShardHungButNotBusy_leavesWithinASecond() {
        final long hung = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final AtomicBoolean hungNow = new AtomicBoolean();
        Mockito.when(indexShardWriterCache.getSlotFacts(anyLong())).thenAnswer(invocation ->
                invocation.<Long>getArgument(0) == hung
                        ? new SlotFacts(State.OPEN, null, hungNow.get())
                        : SlotFacts.NONE);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();
        activeShards.addDocument(new IndexDocument());
        // Its flush has hung, which doesn't stop uses of its writer, so no document finds it busy.
        hungNow.set(true);
        clockOffsetMs.addAndGet(ActiveShards.LEAST_CHOICE_INTERVAL.toMillis());

        activeShards.addDocument(new IndexDocument());

        assertThat(activeShards.getChosenShardIds()).doesNotContain(hung);
        assertThat(countShards()).isEqualTo(2);
        Mockito.verify(writers, times(1)).getOrOpenWriter(hung);
    }

    @Test
    void testChoiceQueryFailsAfterAShardLeft_triedAgainWithinASecond() {
        final MockIndexShardDao dao = Mockito.spy(new MockIndexShardDao());
        final long full = createShard(dao, VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, dao,
                new MockIndexShardCreator(() -> tempDir, dao), 1, 100, indexShardKey, Duration.ofMillis(300),
                Duration.ofMillis(600), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == full) {
                throw new ShardFullException("Shard is full");
            }
            return anotherIndexShardWriter;
        });
        activeShards.addDocument(new IndexDocument());
        Mockito.doThrow(new RuntimeException("Lock wait timeout exceeded"))
                .doCallRealMethod()
                .when(dao).findShardsToChoose(any(), any(), any());
        Mockito.clearInvocations(dao);

        clockOffsetMs.addAndGet(ActiveShards.LEAST_CHOICE_INTERVAL.toMillis());
        activeShards.addDocument(new IndexDocument());
        clockOffsetMs.addAndGet(ActiveShards.LEAST_CHOICE_INTERVAL.toMillis());
        activeShards.addDocument(new IndexDocument());

        // The wish to choose again outlives the failed query, rather than wait for the refresh.
        Mockito.verify(dao, times(2)).findShardsToChoose(any(), any(), any());
    }

    @Test
    void testFewerThanOneDocumentPerShard_refused() {
        assertThatThrownBy(() -> new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                new MockIndexShardCreator(() -> tempDir, indexShardDao), 1, 0, indexShardKey, Duration.ofMillis(300),
                Duration.ofMillis(600), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("fewer than one");
    }

    @Test
    void testShardsOnASuspectVolume_notCountedSoAReplacementIsMadeElsewhere() {
        // At the cap: a shard whose open has hung, and one marked corrupt today, both on volume 1.
        final long hung = createShard(1, nodeInfo.getThisNodeName());
        indexShardDao.markCorrupt(createShard(1, nodeInfo.getThisNodeName()), null, "checksum failed");
        Mockito.when(indexShardWriterCache.getSlotFacts(anyLong())).thenAnswer(invocation ->
                invocation.<Long>getArgument(0) == hung
                        ? new SlotFacts(State.CLOSED, null, true)
                        : SlotFacts.NONE);
        Mockito.when(indexShardWriterCache.getSuspectVolumeIds()).thenReturn(Set.of(1));
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        final MockIndexShardCreator creator = Mockito.spy(new MockIndexShardCreator(() -> tempDir, indexShardDao));
        final ActiveShards activeShards = createActiveShards(creator);

        activeShards.addDocument(new IndexDocument());

        // Neither counts, as the volume is suspect, so the replacement is made, on another volume.
        assertThat(countShards()).isEqualTo(3);
        Mockito.verify(creator).createIndexShard(any(), any(), eq(Set.of(1)), any());
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(activeShards.describeLimitReached()).isEmpty();
    }

    @Test
    void testUncountedShardLeaves_countUnchangedSoTheCapStillHolds() {
        // At the cap: two shards marked corrupt today on volume 2, and the chosen shard on volume 1, which is
        // suspect, so it was never counted.
        indexShardDao.markCorrupt(createShard(2, nodeInfo.getThisNodeName()), null, "checksum failed");
        indexShardDao.markCorrupt(createShard(2, nodeInfo.getThisNodeName()), null, "checksum failed");
        final long chosen = createShard(1, nodeInfo.getThisNodeName());
        final AtomicBoolean hungNow = new AtomicBoolean();
        Mockito.when(indexShardWriterCache.getSlotFacts(anyLong())).thenAnswer(invocation ->
                invocation.<Long>getArgument(0) == chosen && hungNow.get()
                        ? new SlotFacts(State.OPEN, null, true)
                        : SlotFacts.NONE);
        Mockito.when(indexShardWriterCache.getSuspectVolumeIds()).thenReturn(Set.of(1));
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (hungNow.get()) {
                throw new ShardBusyException("a flush is running");
            }
            return anotherIndexShardWriter;
        });
        final ActiveShards activeShards = createActiveShards(new MockIndexShardCreator(() -> tempDir,
                indexShardDao));
        activeShards.addDocument(new IndexDocument());
        hungNow.set(true);

        // Its leaving takes nothing off the count, so no shard is made past the cap before the shards are next
        // chosen, which counts again from the facts.
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("the most allowed");
        assertThat(countShards()).isEqualTo(3);
    }

    @Test
    void testChosenAgainWhenAsked_aDeletedShardIsSeenBeforeTheRefresh() {
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            indexShardDao.markCorrupt(invocation.<Long>getArgument(0), null, "checksum failed");
            throw new ShardBrokenException("marked as corrupt");
        });
        final ActiveShards activeShards = createActiveShards();
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument())).isInstanceOf(IndexException.class);
        // Chosen again after the shards left, which still finds the partition at its cap.
        clockOffsetMs.addAndGet(ActiveShards.LEAST_CHOICE_INTERVAL.toMillis());
        assertThat(activeShards.describeLimitReached()).isPresent();

        // Deleted on this node, which asks for the shards to be chosen again, well before the next refresh.
        indexShardDao.setStatus(1L, IndexShardStatus.DELETED);
        indexShardDao.setStatus(2L, IndexShardStatus.DELETED);
        activeShards.chooseAgain();
        clockOffsetMs.addAndGet(ActiveShards.LEAST_CHOICE_INTERVAL.toMillis());

        assertThat(activeShards.describeLimitReached()).isEmpty();
    }

    @Test
    void testManyThreadsOnAnEmptyPartition_exactlyShardsPerPartitionMade() throws Exception {
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                new MockIndexShardCreator(() -> tempDir, indexShardDao), 3, 1000, indexShardKey,
                Duration.ofMillis(300), Duration.ofMillis(600), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        final CountDownLatch start = new CountDownLatch(1);
        final List<CompletableFuture<Void>> threads = new ArrayList<>();
        for (int t = 0; t < 20; t++) {
            threads.add(CompletableFuture.runAsync(() -> {
                awaitLatch(start);
                for (int i = 0; i < 10; i++) {
                    activeShards.addDocument(new IndexDocument());
                }
            }, Executors.newVirtualThreadPerTaskExecutor()));
        }
        start.countDown();

        assertThat(CompletableFuture.allOf(threads.toArray(new CompletableFuture[0])))
                .succeedsWithin(Duration.ofSeconds(30));
        assertThat(countShards()).isEqualTo(3);
        Mockito.verify(anotherIndexShardWriter, times(200)).addDocument(any());
    }

    @Test
    void testShardsPerPartitionBelowOne_refused() {
        assertThatThrownBy(() -> new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                new MockIndexShardCreator(() -> tempDir, indexShardDao), 0, 100, indexShardKey,
                Duration.ofMillis(300), Duration.ofMillis(600), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("shards per partition, fewer than one");
    }

    @Test
    void testCorruptShardsDeleted_partitionNoLongerListedWithoutAnotherDocument() {
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            indexShardDao.markCorrupt(invocation.<Long>getArgument(0), null, "checksum failed");
            throw new ShardBrokenException("marked as corrupt");
        });
        final ActiveShards activeShards = createActiveShards();
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument())).isInstanceOf(IndexException.class);
        assertThat(activeShards.describeLimitReached()).isPresent();

        // An operator deletes them once the cause is fixed, and no document comes meanwhile.
        indexShardDao.setStatus(1L, IndexShardStatus.DELETED);
        indexShardDao.setStatus(2L, IndexShardStatus.DELETED);
        clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.toMillis());

        assertThat(activeShards.describeLimitReached()).isEmpty();
    }

    @Test
    void testHealthOfAPartitionWithNoLimitReached_readsNoDatabase() {
        final MockIndexShardDao dao = Mockito.spy(new MockIndexShardDao());
        createShard(dao, VolumeType.LOCAL, nodeInfo.getThisNodeName(), 0);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, dao,
                new MockIndexShardCreator(() -> tempDir, dao), 1, 100, indexShardKey, Duration.ofMillis(300),
                Duration.ofMillis(600), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        activeShards.addDocument(new IndexDocument());
        Mockito.clearInvocations(dao);
        // Due to be chosen again, which the health check leaves to the next document.
        clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.toMillis());

        assertThat(activeShards.describeLimitReached()).isEmpty();

        Mockito.verify(dao, never()).findShardsToChoose(any(), any(), any());
    }

    @Test
    void testAtTheCapWithSomeUsableShards_goesOnWithFewerAndTasksDontFail() {
        final MockIndexShardDao dao = Mockito.spy(new MockIndexShardDao());
        final MockIndexShardCreator creator = new MockIndexShardCreator(() -> tempDir, dao);
        final long good = createShard(dao, VolumeType.LOCAL, nodeInfo.getThisNodeName(), 0);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, dao, creator, 2, 100,
                indexShardKey, Duration.ofMillis(300), Duration.ofMillis(600),
                ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == good) {
                return anotherIndexShardWriter;
            }
            throw new ShardBrokenException("unreadable index");
        });
        for (int i = 0; i < 10; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        assertThat(activeShards.describeLimitReached()).hasValueSatisfying(limit -> {
            assertThat(limit.reason()).contains("it goes on with fewer");
            assertThat(limit.tasksFail()).isFalse();
        });
    }

    @Test
    void testShardOnASuspectVolumeHangs_noLongerCountedAsItLeaves() {
        // At the cap: the chosen shard, and one marked corrupt today on the same volume.
        final long chosen = createShard(1, nodeInfo.getThisNodeName());
        indexShardDao.markCorrupt(createShard(1, nodeInfo.getThisNodeName()), null, "checksum failed");
        final AtomicBoolean hungNow = new AtomicBoolean();
        Mockito.when(indexShardWriterCache.getSlotFacts(anyLong())).thenAnswer(invocation ->
                invocation.<Long>getArgument(0) == chosen && hungNow.get()
                        ? new SlotFacts(State.OPEN, null, true)
                        : SlotFacts.NONE);
        Mockito.when(indexShardWriterCache.getSuspectVolumeIds()).thenAnswer(invocation -> hungNow.get()
                ? Set.of(1)
                : Set.of());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == chosen && hungNow.get()) {
                throw new ShardBusyException("a flush is running");
            }
            return anotherIndexShardWriter;
        });
        final MockIndexShardCreator creator = Mockito.spy(new MockIndexShardCreator(() -> tempDir, indexShardDao));
        final ActiveShards activeShards = createActiveShards(creator);
        activeShards.addDocument(new IndexDocument());
        hungNow.set(true);

        // At once, rather than refused at the cap until the shards are next chosen, which fails the document.
        activeShards.addDocument(new IndexDocument());

        Mockito.verify(creator).createIndexShard(any(), any(), eq(Set.of(1)), any());
        Mockito.verify(anotherIndexShardWriter, times(2)).addDocument(any());
    }

    @Test
    void testShardFoundCorrupt_itsReplacementAvoidsItsVolume() {
        createShard(3, nodeInfo.getThisNodeName());
        // Found corrupt as it opens, before the database says so.
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == 1L) {
                throw new ShardBrokenException("unreadable index");
            }
            return anotherIndexShardWriter;
        });
        final MockIndexShardCreator creator = Mockito.spy(new MockIndexShardCreator(() -> tempDir, indexShardDao));
        final ActiveShards activeShards = createActiveShards(creator);

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(creator).createIndexShard(any(), any(), any(), eq(Set.of(3)));
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
    }

    @Test
    void testShardsMarkedCorrupt_theirVolumesAvoidedForADay() {
        indexShardDao.markCorrupt(createShard(4, nodeInfo.getThisNodeName()), null, "today");
        indexShardDao.setClock(() -> now() - Duration.ofHours(25).toMillis());
        indexShardDao.markCorrupt(createShard(5, nodeInfo.getThisNodeName()), null, "two days ago");
        indexShardDao.setClock(this::now);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        final MockIndexShardCreator creator = Mockito.spy(new MockIndexShardCreator(() -> tempDir, indexShardDao));
        final ActiveShards activeShards = createActiveShards(creator);

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(creator).createIndexShard(any(), any(), any(), eq(Set.of(4)));
    }

    @Test
    void testShardBeingMade_otherDocumentsGoOnToTheShardsLeft() throws Exception {
        createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        final CountDownLatch making = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        // Its database call hangs, e.g. on a lock wait.
        final IndexShardCreator hanging = new IndexShardCreator() {
            @Override
            public IndexShard createIndexShard(final IndexShardKey key,
                                               final String ownerNodeName,
                                               final Set<Integer> suspectVolumeIds,
                                               final Set<Integer> avoidedVolumeIds) {
                making.countDown();
                awaitLatch(release);
                return indexShardCreator.createIndexShard(key, ownerNodeName, suspectVolumeIds, avoidedVolumeIds);
            }

            @Override
            public void setIndexVersion(final LuceneVersion indexVersion) {
            }
        };
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao, hanging,
                2, 100, indexShardKey, Duration.ofMillis(300), Duration.ofMillis(600),
                ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        final CompletableFuture<Void> maker = CompletableFuture.runAsync(() ->
                activeShards.addDocument(new IndexDocument()));
        assertThat(making.await(10, TimeUnit.SECONDS)).isTrue();

        try {
            // Not held up by the shard being made, not even briefly: each goes to the shard that is left. Twenty
            // waits of 100ms for the lock would take 2s, more than the time allowed, which leaves room for a slow
            // host.
            final long startNanos = System.nanoTime();
            assertThat(CompletableFuture.runAsync(() -> {
                for (int i = 0; i < 20; i++) {
                    activeShards.addDocument(new IndexDocument());
                }
            })).succeedsWithin(Duration.ofSeconds(5));
            assertThat(Duration.ofNanos(System.nanoTime() - startNanos)).isLessThan(Duration.ofMillis(1500));
        } finally {
            release.countDown();
        }
        assertThat(maker).succeedsWithin(Duration.ofSeconds(10));
        assertThat(countShards()).isEqualTo(2);
        Mockito.verify(anotherIndexShardWriter, times(21)).addDocument(any());
    }

    @Test
    void testSlowAddToOneShard_holdsUpNoOtherDocument() throws Exception {
        final long first = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final long second = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 20);
        final CountDownLatch slowAddStarted = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final IndexShardWriter slowWriter = Mockito.mock(IndexShardWriter.class);
        Mockito.doAnswer(invocation -> {
            slowAddStarted.countDown();
            awaitLatch(release);
            return null;
        }).when(slowWriter).addDocument(any());
        final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
        // The slow thread finds both shards busy at first, then gets into the first, whose add is slow. The
        // other finds both busy at first too, then the second free.
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            final long id = invocation.<Long>getArgument(0);
            final String thread = Thread.currentThread().getName();
            final int call = calls.computeIfAbsent(thread + id, k -> new AtomicInteger()).incrementAndGet();
            if (thread.equals("slow")) {
                if (id == first && call > 1) {
                    return slowWriter;
                }
                throw new ShardBusyException("busy");
            }
            if (id == second && call > 1) {
                return anotherIndexShardWriter;
            }
            throw new ShardBusyException("busy");
        });
        final ActiveShards activeShards = createActiveShards(2);
        final Thread slow = new Thread(() -> activeShards.addDocument(new IndexDocument()), "slow");
        slow.setDaemon(true);
        slow.start();
        assertThat(slowAddStarted.await(10, TimeUnit.SECONDS)).isTrue();

        try {
            assertThat(CompletableFuture.runAsync(() -> activeShards.addDocument(new IndexDocument())))
                    .succeedsWithin(Duration.ofSeconds(5));
            Mockito.verify(anotherIndexShardWriter).addDocument(any());
        } finally {
            release.countDown();
        }
        slow.join(Duration.ofSeconds(10));
        assertThat(slow.isAlive()).isFalse();
    }

    @Test
    void testDatabaseOutage_lastChoiceKeptAndNoShardMade() {
        final MockIndexShardDao dao = Mockito.spy(new MockIndexShardDao());
        createShard(dao, VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, dao,
                new MockIndexShardCreator(() -> tempDir, dao), 1, 100, indexShardKey, Duration.ofMillis(300),
                Duration.ofMillis(600), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.doThrow(new RuntimeException("Communications link failure"))
                .when(dao).findShardsToChoose(any(), any(), any());
        clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.multipliedBy(2).toMillis());
        Mockito.clearInvocations(dao);

        for (int i = 0; i < 20; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        // Tried again at the next refresh, not for every document, while the shard chosen last takes them.
        Mockito.verify(dao, times(1)).findShardsToChoose(any(), any(), any());
        Mockito.verify(anotherIndexShardWriter, times(20)).addDocument(any());

        // The slot can't reach the database either, which fails the task as a node error, and makes no shard.
        Mockito.reset(writers);
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenThrow(new IndexException("Unable to claim the lease: Communications link failure"));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                    .isInstanceOf(IndexException.class)
                    .hasMessageContaining("Communications link failure");
        }

        // The database returns.
        Mockito.doCallRealMethod().when(dao).findShardsToChoose(any(), any(), any());
        Mockito.reset(writers);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.multipliedBy(2).toMillis());
        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter, times(21)).addDocument(any());
        assertThat(countShards(dao)).isOne();
    }

    @Test
    void testQueryFailsWithNoLastChoice_nodeError() {
        final MockIndexShardDao dao = Mockito.spy(new MockIndexShardDao());
        Mockito.doThrow(new RuntimeException("Communications link failure"))
                .when(dao).findShardsToChoose(any(), any(), any());

        assertThatThrownBy(() -> new ActiveShards(nodeInfo, indexShardWriterCache, dao,
                new MockIndexShardCreator(() -> tempDir, dao), 1, 100, indexShardKey))
                .hasMessageContaining("Communications link failure");
        assertThat(countShards(dao)).isZero();
    }

    @Test
    void testShardMadeWhileAChoiceQueryRuns_keptByThatChoice() throws Exception {
        final CountDownLatch queryRan = new CountDownLatch(1);
        final CountDownLatch shardMade = new CountDownLatch(1);
        final AtomicBoolean blockQuery = new AtomicBoolean();
        // Not a spy, whose answer would hold the store's lock as it waits.
        final MockIndexShardDao dao = new MockIndexShardDao() {
            @Override
            public List<IndexShard> findShardsToChoose(final String indexUuid,
                                                       final String partitionLabel,
                                                       final String nodeName) {
                final List<IndexShard> found = super.findShardsToChoose(indexUuid, partitionLabel, nodeName);
                if (blockQuery.getAndSet(false)) {
                    queryRan.countDown();
                    try {
                        assertThat(shardMade.await(10, TimeUnit.SECONDS)).isTrue();
                    } catch (final InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }
                return found;
            }
        };
        final long full = createShard(dao, VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, dao,
                new MockIndexShardCreator(() -> tempDir, dao), 1, 100, indexShardKey, Duration.ofMillis(300),
                Duration.ofMillis(600), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        Mockito.doThrow(new ShardFullException("Shard is full")).when(myIndexShardWriter).addDocument(any());
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation ->
                invocation.<Long>getArgument(0) == full
                        ? myIndexShardWriter
                        : anotherIndexShardWriter);
        blockQuery.set(true);
        clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.multipliedBy(2).toMillis());

        // One thread chooses again, while another finds the shard full and makes one in its place.
        final Thread chooser = new Thread(() -> activeShards.addDocument(new IndexDocument()));
        chooser.start();
        assertThat(queryRan.await(10, TimeUnit.SECONDS)).isTrue();
        activeShards.addDocument(new IndexDocument());
        shardMade.countDown();
        chooser.join(10_000);
        assertThat(chooser.isAlive()).isFalse();

        // The choice whose query could not see the new shard kept it, rather than make another.
        assertThat(countShards(dao)).isEqualTo(2);
        Mockito.verify(anotherIndexShardWriter, times(2)).addDocument(any());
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
    void testShardBusyForLongerThanTheWait_documentFailsAndNoShardIsMade() {
        createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final ActiveShards activeShards = createActiveShards();
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenThrow(new ShardBusyException("another node holds the lease"));
        final long startMs = System.currentTimeMillis();

        // A node error, so that the task is run again later.
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class)
                .isNotInstanceOf(ShardBusyException.class)
                .hasMessageContaining(indexShardKey.toString())
                .hasMessageContaining("another node holds the lease");

        // Waited for twice the busy wait, so that a slot that hangs could be replaced meanwhile.
        assertThat(System.currentTimeMillis() - startMs).isGreaterThanOrEqualTo(600);
        // A busy shard is no reason for another (#834).
        assertThat(countShards()).isOne();
    }

    @Test
    void testShardWaitingForAPermit_waitedForUpToTheLongerWait() {
        createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final ActiveShards activeShards = new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao,
                indexShardCreator, 1, 100, indexShardKey, Duration.ofMillis(100), Duration.ofSeconds(5),
                ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
        final AtomicInteger opens = new AtomicInteger();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (opens.incrementAndGet() <= 8) {
                // For longer than twice the busy wait, while other writers close.
                throw new ShardBusyException("its open is waiting for a writer permit", true);
            }
            return anotherIndexShardWriter;
        });

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(countShards()).isOne();
    }

    @Test
    void testChosenShardBecomesReplaceable_anotherTakesItsPlace() {
        final long hung = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final AtomicBoolean hungNow = new AtomicBoolean();
        Mockito.when(indexShardWriterCache.getSlotFacts(anyLong())).thenAnswer(invocation ->
                invocation.<Long>getArgument(0) == hung
                        ? new SlotFacts(State.OPEN, null, hungNow.get())
                        : SlotFacts.NONE);
        final ActiveShards activeShards = createActiveShards();
        assertThat(activeShards.getChosenShardIds()).containsExactly(hung);
        // Its flush has hung, which keeps it busy.
        hungNow.set(true);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == hung) {
                throw new ShardBusyException("a flush is running");
            }
            return anotherIndexShardWriter;
        });
        final long startMs = System.currentTimeMillis();

        activeShards.addDocument(new IndexDocument());

        // Replaced at once, rather than waited for.
        assertThat(System.currentTimeMillis() - startMs).isLessThan(600);
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(countShards()).isEqualTo(2);
        assertThat(activeShards.getChosenShardIds()).doesNotContain(hung);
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
        final long brokenShardId = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final ActiveShards activeShards = createActiveShards();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        Mockito.when(writers.getOrOpenWriter(brokenShardId)).thenThrow(new ShardBrokenException("deleted"));

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(countShards()).isEqualTo(2);
    }

    @Test
    void testWriterFindsTheShardCorrupt_closedForASecondLookAndKept() {
        Mockito.doThrow(new IllegalStateException("tragic")).when(myIndexShardWriter).addDocument(any());
        Mockito.when(myIndexShardWriter.isUnusable()).thenReturn(true);
        Mockito.when(myIndexShardWriter.getCorruptReason()).thenReturn("checksum failed");
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenReturn(myIndexShardWriter)
                .thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        // Busy while its close takes a second look (D3), which here clears it, so the document goes to the
        // writer opened again, and no shard is made in its place.
        Mockito.verify(indexShardWriterCache).closeIfCurrent(myIndexShardWriter);
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(1);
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
        final long good = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 0);
        final ActiveShards activeShards = createActiveShards(2);
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (invocation.<Long>getArgument(0) == good) {
                return anotherIndexShardWriter;
            }
            throw new ShardBrokenException("unreadable index");
        });

        for (int i = 0; i < 10; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        // Four counted shards, twice the number written to at once, after which the healthy shard takes every
        // document.
        Mockito.verify(anotherIndexShardWriter, times(10)).addDocument(any());
        assertThat(countShards()).isEqualTo(4);
    }

    @Test
    void testCapThroughALongFault_neverMoreShards() {
        // Every new shard breaks at its open, e.g. as its volume can't be read, and the shards are chosen
        // again many times meanwhile.
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenThrow(new ShardBrokenException("unreadable index"));
        final ActiveShards activeShards = createActiveShards(2);

        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                    .isInstanceOf(IndexException.class)
                    .hasMessageContaining("the most allowed");
            clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.multipliedBy(2).toMillis());
        }

        assertThat(countShards()).isEqualTo(4);
    }

    @Test
    void testFullShardBeforeItsCommit_neitherChosenNorCounted() {
        // Their writers hold as many documents as a shard may, while the database, written at a commit, says
        // fewer.
        final long full = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final long alsoFull = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        Mockito.when(indexShardWriterCache.getSlotFacts(anyLong())).thenAnswer(invocation -> {
            final long id = invocation.<Long>getArgument(0);
            return id == full || id == alsoFull
                    ? new SlotFacts(State.OPEN, 100, false)
                    : SlotFacts.NONE;
        });
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);

        createActiveShards().addDocument(new IndexDocument());

        // Neither is tried, and as neither counts, a shard is made, although two counted would be the cap.
        Mockito.verify(writers, never()).getOrOpenWriter(full);
        Mockito.verify(writers, never()).getOrOpenWriter(alsoFull);
        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(countShards()).isEqualTo(3);
    }

    @Test
    void testShardsOnAFullVolume_notCountedSoShardsAreMade() {
        // A volume that has filled, twice the cap's worth of shards on it.
        for (int i = 0; i < 4; i++) {
            final IndexShard indexShard = indexShardDao.create(indexShardKey,
                    FULL.state(VolumeUseState.ACTIVE).build(), nodeInfo.getThisNodeName(),
                    LuceneVersionUtil.CURRENT_LUCENE_VERSION.getDisplayValue());
            indexShardDao.setStatus(indexShard.getId(), IndexShardStatus.CLOSED);
        }
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);

        createActiveShards().addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(countShards()).isEqualTo(5);
    }

    @Test
    void testExtraOpenShards_windDownAcrossAChoice() {
        for (int i = 0; i < 3; i++) {
            createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10 * (3 - i));
        }
        // All open here, e.g. made for field type clashes before the node restarted.
        Mockito.when(indexShardWriterCache.getSlotFacts(anyLong())).thenReturn(new SlotFacts(State.OPEN, null,
                false));
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();
        for (int i = 0; i < 10; i++) {
            activeShards.addDocument(new IndexDocument());
        }
        // Its commit says it now has the least room of them, which would rank it last were it not chosen.
        final long chosen = activeShards.getChosenShardIds().getFirst();
        indexShardDao.update(chosen, 50, null, null, null, null);

        clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.multipliedBy(2).toMillis());
        for (int i = 0; i < 10; i++) {
            activeShards.addDocument(new IndexDocument());
        }

        // Only the shard chosen first gets documents, so the others close as they idle.
        final ArgumentCaptor<Long> shardIdCaptor = ArgumentCaptor.forClass(Long.class);
        Mockito.verify(writers, times(20)).getOrOpenWriter(shardIdCaptor.capture());
        assertThat(new HashSet<>(shardIdCaptor.getAllValues())).hasSize(1);
        assertThat(countShards()).isEqualTo(3);
    }

    @Test
    void testNodeDiesMidPrune_extraShardWindsDown() {
        final IndexVolume sharedVolume = IndexVolume.builder()
                .bytesUsed(0L)
                .bytesTotal(1000L)
                .state(VolumeUseState.ACTIVE)
                .volumeType(VolumeType.SHARED)
                .build();
        final IndexShard pruned = indexShardDao.create(indexShardKey, sharedVolume, "otherNode",
                LuceneVersionUtil.CURRENT_LUCENE_VERSION.getDisplayValue());
        // Written to and closed once.
        indexShardDao.setStatus(pruned.getId(), IndexShardStatus.OPENING);
        indexShardDao.setStatus(pruned.getId(), IndexShardStatus.CLOSED);
        // Another node holds it to prune it, and then dies.
        assertThat(indexShardDao.claimPruneLease(pruned.getId(), "otherNode", "otherInstance", 60_000)).isTrue();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        // Held elsewhere, it is neither usable nor counted here, so this node makes one rather than wait.
        activeShards.addDocument(new IndexDocument());
        assertThat(countShards()).isEqualTo(2);
        final List<Long> chosen = activeShards.getChosenShardIds();
        assertThat(chosen).doesNotContain(pruned.getId());

        // Its lease lapses: the shard is free again, but the one chosen last stays chosen.
        assertThat(indexShardDao.releaseLease(pruned.getId(), "otherInstance", null)).isTrue();
        clockOffsetMs.addAndGet(ActiveShards.DEFAULT_SHARD_LIST_REFRESH.multipliedBy(2).toMillis());
        activeShards.addDocument(new IndexDocument());

        assertThat(activeShards.getChosenShardIds()).isEqualTo(chosen);
        Mockito.verify(writers, never()).getOrOpenWriter(pruned.getId());
        assertThat(countShards()).isEqualTo(2);
    }

    @Test
    void testShardOfAnotherNode_leavesAndAnotherShardTakesDocument() {
        final long otherNodes = createShard(VolumeType.LOCAL, nodeInfo.getThisNodeName(), 10);
        final ActiveShards activeShards = createActiveShards();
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

        Mockito.verify(writers, times(1)).getOrOpenWriter(otherNodes);
        Mockito.verify(anotherIndexShardWriter, times(2)).addDocument(any());
        assertThat(countShards()).isEqualTo(2);
    }

    @Test
    void testNewShardsKeepBreaking_capReachedAndDocumentFailsSayingWhy() {
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenThrow(new ShardBrokenException("unreadable index"));
        final ActiveShards activeShards = createActiveShards();

        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining(indexShardKey.toString())
                .hasMessageContaining("the most allowed")
                .hasMessageContaining("unreadable index");

        // Two counted shards, twice the number written to at once.
        assertThat(countShards()).isEqualTo(2);
        assertThatThrownBy(() -> activeShards.addDocument(new IndexDocument()))
                .isInstanceOf(IndexException.class);
        assertThat(countShards()).isEqualTo(2);
    }

    @Test
    void testDeletedShards_replacedWithoutCountingAgainstTheCap() {
        final AtomicInteger opens = new AtomicInteger();
        Mockito.when(writers.getOrOpenWriter(anyLong())).thenAnswer(invocation -> {
            if (opens.incrementAndGet() <= 3) {
                // Deleted meanwhile, e.g. by a user.
                indexShardDao.setStatus(invocation.<Long>getArgument(0), IndexShardStatus.DELETED);
                throw new ShardDeletedException("deleted");
            }
            return anotherIndexShardWriter;
        });
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(countShards()).isEqualTo(4);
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
    void testShardNotClosedForAWhile_waitedForAndNoShardIsMade() {
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenThrow(new ShardBusyException("not closed"))
                .thenThrow(new ShardBusyException("not closed"))
                .thenReturn(anotherIndexShardWriter);
        final ActiveShards activeShards = createActiveShards();

        activeShards.addDocument(new IndexDocument());

        Mockito.verify(anotherIndexShardWriter).addDocument(any());
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isOne();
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

    // The time now, which tests move on.
    private long now() {
        return System.currentTimeMillis() + clockOffsetMs.get();
    }

    // Waits 300ms for busy shards, twice over, so that tests don't wait long.
    private ActiveShards createActiveShards(final int shardsPerPartition) {
        return new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao, indexShardCreator,
                shardsPerPartition, 100, indexShardKey, Duration.ofMillis(300), Duration.ofMillis(600),
                ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
    }

    // Each shard's writer takes documents of one type only: that of the first document it is given.
    private ActiveShards createTypedActiveShards(final int shardsPerPartition) {
        for (long id = 1; id <= 10; id++) {
            final long shardId = id;
            final IndexShardWriter writer = Mockito.mock(IndexShardWriter.class);
            final IllegalArgumentException clash = new IllegalArgumentException("cannot change field type");
            Mockito.lenient().when(writer.isFieldTypeClash(clash)).thenReturn(true);
            Mockito.lenient().doAnswer(invocation -> {
                final String type = Objects.requireNonNullElse(threadType.get(), documentType);
                if (!shardTypes.computeIfAbsent(shardId, k -> type).equals(type)) {
                    throw clash;
                }
                typedAdds.computeIfAbsent(shardId, k -> new AtomicInteger()).incrementAndGet();
                return null;
            }).when(writer).addDocument(any());
            typedWriters.put(shardId, writer);
        }
        Mockito.when(writers.getOrOpenWriter(anyLong()))
                .thenAnswer(invocation -> typedWriters.get(invocation.<Long>getArgument(0)));
        return createActiveShards(shardsPerPartition);
    }

    private int typedAdds(final long indexShardId) {
        return typedAdds.getOrDefault(indexShardId, new AtomicInteger()).get();
    }

    private void addTyped(final ActiveShards activeShards, final String type) {
        documentType = type;
        activeShards.addDocument(new IndexDocument());
    }

    private int countShards() {
        return countShards(indexShardDao);
    }

    private static int countShards(final MockIndexShardDao dao) {
        return dao.find(FindIndexShardCriteria.matchAll()).size();
    }

    // A closed shard with room, of the given node, on a volume of the given type.
    private long createShard(final VolumeType volumeType, final String nodeName, final int documentCount) {
        return createShard(indexShardDao, volumeType, nodeName, documentCount);
    }

    private long createShard(final MockIndexShardDao dao,
                             final VolumeType volumeType,
                             final String nodeName,
                             final int documentCount) {
        final IndexVolume volume = IndexVolume.builder()
                .bytesUsed(0L)
                .bytesTotal(1000L)
                .state(VolumeUseState.ACTIVE)
                .volumeType(volumeType)
                .build();
        final IndexShard indexShard = dao.create(indexShardKey, volume, nodeName,
                LuceneVersionUtil.CURRENT_LUCENE_VERSION.getDisplayValue());
        dao.setStatus(indexShard.getId(), IndexShardStatus.CLOSED);
        dao.update(indexShard.getId(), documentCount, null, null, null, null);
        return indexShard.getId();
    }

    private ActiveShards createActiveShards() {
        return createActiveShards(1);
    }

    private ActiveShards createActiveShards(final IndexShardCreator creator) {
        return new ActiveShards(nodeInfo, indexShardWriterCache, indexShardDao, creator, 1, 100, indexShardKey,
                Duration.ofMillis(300), Duration.ofMillis(600), ActiveShards.DEFAULT_SHARD_LIST_REFRESH, this::now);
    }

    private static void awaitLatch(final CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    // A closed, empty shard on a local volume with an id, by which the volume choice knows it.
    private long createShard(final int volumeId, final String nodeName) {
        final IndexVolume volume = IndexVolume.builder()
                .id(volumeId)
                .bytesUsed(0L)
                .bytesTotal(1000L)
                .state(VolumeUseState.ACTIVE)
                .volumeType(VolumeType.LOCAL)
                .build();
        final IndexShard indexShard = indexShardDao.create(indexShardKey, volume, nodeName,
                LuceneVersionUtil.CURRENT_LUCENE_VERSION.getDisplayValue());
        indexShardDao.setStatus(indexShard.getId(), IndexShardStatus.CLOSED);
        return indexShard.getId();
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


    @Nested
    class OnNodes {

        private final IndexShardKey partition = new IndexShardKey(ShardNodes.INDEX_UUID, AllPartition.INSTANCE);
        private final AtomicReference<IndexWriterConfig> config = new AtomicReference<>(new IndexWriterConfig());
        private ShardNodes shardNodes;

        @BeforeEach
        void setUpNodes() {
            shardNodes = new ShardNodes(tempDir, config::get);
        }

        @AfterEach
        void tearDownNodes() {
            shardNodes.close();
        }

        @Test
        void testHungSharedVolume_replacementGoesToAnotherVolume() {
            // So that the hung sync is seen within the test.
            config.set(withFlushTimeout(StroomDuration.ofMillis(200)));
            final ShardNodes.Node node = shardNodes.addNode("nodeA");
            // With the shard written to, the cap of 2 is reached while the shards of volume 1 count. On a volume
            // of its own, as new shards avoid the volume of one marked corrupt today.
            final IndexShard corrupt = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(3));
            shardNodes.store().markCorrupt(corrupt.getId(), null, "checksum failed");
            final ActiveShards activeShards = activeShardsOn(node, ShardNodes.sharedVolume(1),
                    ShardNodes.sharedVolume(2));
            activeShards.addDocument(ShardNodes.document());
            final long first = activeShards.getChosenShardIds().getFirst();
            assertThat(volumeOf(first)).isEqualTo(1);
            final Fault flush = shardNodes.lucene().volume(1).get(WriterFaults.Op.FLUSH);
            flush.hang();
            try {
                node.writerCache().flushInBackground(first);
                flush.awaitInFlight(1);
                awaitTrue(() -> node.writerCache().getSuspectVolumeIds().contains(1));
                clockOffsetMs.addAndGet(ActiveShards.LEAST_CHOICE_INTERVAL.toMillis());

                activeShards.addDocument(ShardNodes.document());

                // The hung shard leaves, and its volume, being suspect, neither counts its shards nor gets the
                // next shard.
                final long replacement = activeShards.getChosenShardIds().getFirst();
                assertThat(replacement).isNotEqualTo(first);
                assertThat(volumeOf(replacement)).isEqualTo(2);
                assertThat(countShards(shardNodes.store())).isEqualTo(3);
            } finally {
                flush.release();
            }
        }

        @Test
        void testThreeNodesOnOneSharedPartition_eachWritesAShardOfItsOwn() {
            final IndexVolume volume = ShardNodes.sharedVolume(1);
            final List<ActiveShards> nodes = Stream.of("nodeA", "nodeB", "nodeC")
                    .map(name -> activeShardsOn(shardNodes.addNode(name), volume))
                    .toList();

            for (int round = 0; round < 5; round++) {
                for (final ActiveShards activeShards : nodes) {
                    activeShards.addDocument(ShardNodes.document());
                }
            }

            // Each holds the lease on the shard it writes, which the others neither use nor count, so each made
            // one of its own, and no more.
            final Set<Long> written = new HashSet<>();
            nodes.forEach(activeShards -> written.addAll(activeShards.getChosenShardIds()));
            assertThat(written).hasSize(3);
            assertThat(countShards(shardNodes.store())).isEqualTo(3);
        }

        @Test
        void testLeaseClaimedByAnotherNodeAfterTheChoice_shardLeavesAndAnotherIsMade() {
            final IndexVolume volume = ShardNodes.sharedVolume(1);
            final IndexShard shared = shardNodes.createShard("nodeA", volume);
            final ActiveShards nodeA = activeShardsOn(shardNodes.addNode("nodeA"), volume);
            final ActiveShards nodeB = activeShardsOn(shardNodes.addNode("nodeB"), volume);
            assertThat(nodeB.getChosenShardIds()).containsExactly(shared.getId());

            // Node A claims the lease first.
            nodeA.addDocument(ShardNodes.document());

            // Node B can't write the shard, so it leaves at once, uncounted, and node B makes its own, rather
            // than wait for the next refresh and fail the document.
            nodeB.addDocument(ShardNodes.document());
            assertThat(nodeB.getChosenShardIds()).hasSize(1).doesNotContain(shared.getId());
            assertThat(countShards(shardNodes.store())).isEqualTo(2);
        }

        // Makes new shards on the first of the volumes the volume choice leaves, as IndexVolumeServiceImpl does.
        private ActiveShards activeShardsOn(final ShardNodes.Node node, final IndexVolume... volumes) {
            final IndexShardCreator creator = new IndexShardCreator() {
                @Override
                public IndexShard createIndexShard(final IndexShardKey indexShardKey,
                                                   final String ownerNodeName,
                                                   final Set<Integer> suspectVolumeIds,
                                                   final Set<Integer> avoidedVolumeIds) {
                    final List<IndexVolume> left = IndexVolumeServiceImpl.keepOffSuspectAndAvoided(
                            List.of(volumes), suspectVolumeIds, avoidedVolumeIds);
                    if (left.isEmpty()) {
                        throw new IndexException("Every volume is suspect");
                    }
                    return shardNodes.store().create(indexShardKey, left.getFirst(), ownerNodeName,
                            LuceneVersionUtil.getCurrentVersion());
                }

                @Override
                public void setIndexVersion(final LuceneVersion indexVersion) {
                }
            };
            return new ActiveShards(node::name, node.writerCache(), shardNodes.dao().dao(), creator, 1, 1000,
                    partition, Duration.ofMillis(300), Duration.ofMillis(600),
                    ActiveShards.DEFAULT_SHARD_LIST_REFRESH, TestActiveShards.this::now);
        }

        private int volumeOf(final long indexShardId) {
            return shardNodes.store().fetch(indexShardId).orElseThrow().getVolume().getId();
        }

        private IndexWriterConfig withFlushTimeout(final StroomDuration flushTimeout) {
            return new IndexWriterConfig(null, StroomDuration.ZERO, null, null, null, null, flushTimeout, null, null,
                    null, null, null);
        }

        private void awaitTrue(final BooleanSupplier condition) {
            final long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (!condition.getAsBoolean()) {
                assertThat(System.nanoTime()).as("Condition not met within 10s").isLessThan(deadline);
                ThreadUtil.sleep(10);
            }
        }
    }
}
