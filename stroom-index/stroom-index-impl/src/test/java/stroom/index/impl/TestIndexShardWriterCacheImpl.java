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
import stroom.cache.api.StroomCache;
import stroom.cache.impl.CacheManagerImpl;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeType;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneVersion;
import stroom.index.shared.LuceneVersionUtil;
import stroom.node.mock.MockNodeInfo;
import stroom.security.mock.MockSecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.util.cache.CacheConfig;
import stroom.util.io.PathCreator;
import stroom.util.io.SimplePathCreator;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;

class TestIndexShardWriterCacheImpl {

    private static final long SHARD = 1;
    private static final String INSTANCE_ID = "instance";

    @Mock
    private IndexShardDao indexShardDao;
    @Mock
    private LuceneIndexDocCache luceneIndexDocCache;
    @Mock
    private LuceneProvider luceneProvider;
    @Mock
    private ExecutorProvider executorProvider;
    @Mock
    private CacheManager cacheManager;
    @Mock
    private StroomCache<Object, Object> cache;
    @Mock
    private IndexShardWriter firstWriter;
    @Mock
    private IndexShardWriter secondWriter;
    @Mock
    private IndexShardLeases indexShardLeases;
    @Mock
    private IndexShardCommitRecorder commitRecorder;

    private IndexShardWriterCacheImpl writerCache;

    @BeforeEach
    void setUp(@TempDir final Path tempDir) throws Exception {
        MockitoAnnotations.openMocks(this).close();
        final PathCreator pathCreator = new SimplePathCreator(() -> tempDir, () -> tempDir);

        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.SHARED)));
        Mockito.when(indexShardDao.setStatus(anyLong(), any())).thenReturn(true);
        Mockito.when(indexShardDao.markOpen(anyLong(), any())).thenReturn(true);
        Mockito.when(indexShardDao.closeWriter(anyLong(), any(), any(), any(), anyBoolean()))
                .thenReturn(Optional.of(Set.of()));
        Mockito.when(luceneIndexDocCache.get(any())).thenReturn(LuceneIndexDoc
                .builder()
                .uuid("index")
                .name("index")
                .build());
        Mockito.when(luceneProvider.getLuceneVersion()).thenReturn(LuceneVersionUtil.CURRENT_LUCENE_VERSION);
        Mockito.when(firstWriter.getIndexShardId()).thenReturn(SHARD);
        Mockito.when(secondWriter.getIndexShardId()).thenReturn(SHARD);
        // Always asks for a new writer, as when the old one has been evicted but is not closed yet.
        Mockito.when(cache.get(any(), any())).thenAnswer(invocation ->
                invocation.<Function<Object, Object>>getArgument(1).apply(invocation.getArgument(0)));
        Mockito.when(cacheManager.create(anyString(), any(), any())).thenReturn(cache);
        Mockito.when(indexShardLeases.claim(anyLong())).thenReturn(true);
        Mockito.when(indexShardLeases.leaseCheck(anyLong())).thenReturn(() -> true);
        Mockito.when(indexShardLeases.getInstanceId()).thenReturn(INSTANCE_ID);

        final LuceneProviderFactory luceneProviderFactory = new LuceneProviderFactory(Set.of(luceneProvider));
        writerCache = new IndexShardWriterCacheImpl(
                new MockNodeInfo(),
                IndexWriterConfig::new,
                luceneIndexDocCache,
                indexShardDao,
                executorProvider,
                new SimpleTaskContextFactory(),
                MockSecurityContext.getInstance(),
                pathCreator,
                () -> luceneProviderFactory,
                cacheManager,
                indexShardLeases,
                commitRecorder);
    }

    @Test
    void testReopenFails_oldWriterIsOnlyClosedOnce() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt()))
                .thenReturn(firstWriter)
                .thenThrow(new RuntimeException("no volume"))
                .thenReturn(secondWriter);
        assertThat(writerCache.getOrOpenWriter(SHARD)).isSameAs(firstWriter);

        assertThatThrownBy(() -> writerCache.getOrOpenWriter(SHARD)).hasMessage("no volume");
        assertThat(writerCache.getOrOpenWriter(SHARD)).isSameAs(secondWriter);

        Mockito.verify(firstWriter, Mockito.times(1)).close();
        Mockito.verify(secondWriter, Mockito.never()).close();
    }

    @Test
    void testReopenFails_shardCanStillBePruned() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt()))
                .thenReturn(firstWriter)
                .thenThrow(new RuntimeException("no volume"))
                .thenReturn(secondWriter);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));
        writerCache.getOrOpenWriter(SHARD);
        assertThatThrownBy(() -> writerCache.getOrOpenWriter(SHARD)).hasMessage("no volume");

        writerCache.pruneReplacedCommits();

        Mockito.verify(secondWriter).pruneReplacedCommits();
        Mockito.verify(secondWriter).close();
        Mockito.verify(indexShardDao).clearPruneCommitsTime(SHARD);
    }

    @Test
    void testPrune_failureIsTriedAgainLater() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt())).thenReturn(firstWriter);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));
        Mockito.doThrow(new RuntimeException("cannot delete")).when(firstWriter).pruneReplacedCommits();

        writerCache.pruneReplacedCommits();

        Mockito.verify(firstWriter).close();
        Mockito.verify(indexShardDao, Mockito.never()).clearPruneCommitsTime(anyLong());
        Mockito.verify(indexShardLeases).release(SHARD, getRetentionMs());
    }

    @Test
    void testPrune_shardThatCanNoLongerBeClaimedIsLeftAlone() {
        // Another node has opened it, or it has been deleted, since it was found.
        Mockito.when(indexShardLeases.claim(SHARD)).thenReturn(false);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));

        writerCache.pruneReplacedCommits();

        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt());
        Mockito.verify(indexShardLeases, Mockito.never()).release(anyLong(), any());
    }

    @Test
    void testStartup_shardLeftOpenOnASharedVolumeHasItsReplacedCommitsKeptThenPruned() {
        // Its writer never closed, so nothing recorded what it was keeping for readers on other nodes. A
        // time recorded by an earlier close must not be used either.
        Mockito.when(indexShardDao.find(any()))
                .thenReturn(ResultPage.createUnboundedList(List.of(createShard(VolumeType.SHARED))));

        writerCache.startup();

        Mockito.verify(indexShardDao).resetAfterRestart(
                SHARD, new MockNodeInfo().getThisNodeName(), INSTANCE_ID, getRetentionMs());
        // Also the leases of the shards it had open that were deleted meanwhile.
        Mockito.verify(indexShardDao).clearLeasesOfUnusableShardsAfterRestart(
                new MockNodeInfo().getThisNodeName(), INSTANCE_ID);
    }

    @Test
    void testStartup_shardLeftOpenOnALocalVolumeHasNothingToPrune() {
        Mockito.when(indexShardDao.find(any()))
                .thenReturn(ResultPage.createUnboundedList(List.of(createShard(VolumeType.LOCAL))));

        writerCache.startup();

        Mockito.verify(indexShardDao).resetAfterRestart(
                SHARD, new MockNodeInfo().getThisNodeName(), INSTANCE_ID, null);
    }

    @Test
    void testOpen_shardOfAnOlderLuceneVersion_isOnlyRead() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.SHARED)
                .copy()
                .indexVersion(LuceneVersion.LUCENE_5_5_3.getDisplayValue())
                .build()));

        assertThatThrownBy(() -> writerCache.getOrOpenWriter(SHARD)).hasMessageContaining("is only read");

        // Not claimed, opened or marked as opening.
        Mockito.verify(indexShardLeases, Mockito.never()).claim(anyLong());
        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt());
    }

    @Test
    void testPrune_shardOfAnOlderLuceneVersion_isNotOpenedButNoLongerLookedAt() {
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)
                        .copy()
                        .indexVersion(LuceneVersion.LUCENE_5_5_3.getDisplayValue())
                        .build()));

        writerCache.pruneReplacedCommits();

        Mockito.verify(indexShardLeases, Mockito.never()).claim(anyLong());
        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt());
        Mockito.verify(indexShardDao).clearPruneCommitsTime(SHARD);
    }

    @Test
    void testOpenNewShard_deleteFails_leaseIsStillGivenUp() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.SHARED)
                .copy()
                .status(IndexShardStatus.NEW)
                .build()));
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt()))
                .thenThrow(new RuntimeException("no volume"));
        Mockito.doThrow(new RuntimeException("no database")).when(indexShardDao).logicalDelete(SHARD, INSTANCE_ID);

        assertThatThrownBy(() -> writerCache.getOrOpenWriter(SHARD)).hasMessage("no volume");

        // Kept, the lease would leave the shard unusable by any node until this process stopped.
        Mockito.verify(indexShardLeases).release(SHARD, null);
    }

    @Test
    void testDelete_shardAnotherNodeHoldsIsLeftOpenThere() {
        Mockito.when(indexShardDao.logicalDelete(SHARD, INSTANCE_ID)).thenReturn(false);
        Mockito.when(indexShardDao.isLeased(SHARD)).thenReturn(true);

        // Reported as not deleted, so it isn't counted as if it had been.
        assertThat(writerCache.delete(SHARD)).isFalse();

        Mockito.verify(cache, Mockito.never()).invalidate(any());
    }

    @Test
    void testDelete_closesThisNodesWriter() {
        Mockito.when(indexShardDao.logicalDelete(SHARD, INSTANCE_ID)).thenReturn(true);

        assertThat(writerCache.delete(SHARD)).isTrue();

        Mockito.verify(cache).invalidate(SHARD);
    }

    private static long getRetentionMs() {
        return new IndexWriterConfig().getReplacedCommitRetention().toMillis();
    }

    private static IndexShard createShard(final VolumeType volumeType) {
        return createShard(SHARD, volumeType);
    }

    private static IndexShard createShard(final long id, final VolumeType volumeType) {
        return IndexShard
                .builder()
                .id(id)
                .indexUuid("index")
                .partition("all")
                .status(IndexShardStatus.CLOSED)
                .volume(IndexVolume.builder().path("volume").volumeType(volumeType).build())
                .indexVersion(LuceneVersionUtil.getCurrentVersion())
                .build();
    }


    // --------------------------------------------------------------------------------


    /// Tests against a real cache, whose closes and flushes are queued until a test runs them.
    @Nested
    class WithRealCache {

        private static final String WRITER_CACHE_NAME = "Index Shard Writer Cache";

        private final LinkedBlockingQueue<Runnable> queuedTasks = new LinkedBlockingQueue<>();
        // Every writer that has been opened, in order.
        private final List<IndexShardWriter> writers = new ArrayList<>();
        // The writers that have been found to be unusable.
        private final Set<IndexShardWriter> unusable = ConcurrentHashMap.newKeySet();
        private final AtomicReference<IndexWriterConfig> config = new AtomicReference<>(new IndexWriterConfig());

        private CacheManagerImpl realCacheManager;
        private volatile VolumeType volumeType;
        private IndexShardWriterCacheImpl realWriterCache;
        private LongConsumer lostLeaseHandler;

        @BeforeEach
        void setUp() {
            realCacheManager = new CacheManagerImpl();
            volumeType = VolumeType.LOCAL;
            Mockito.when(indexShardDao.fetch(anyLong())).thenAnswer(invocation ->
                    Optional.of(createShard(invocation.getArgument(0), volumeType)));
            Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt())).thenAnswer(invocation ->
                    createWriter(invocation.<IndexShard>getArgument(0).getId()));
            Mockito.when(executorProvider.get(any())).thenReturn(queuedTasks::add);

            realWriterCache = new IndexShardWriterCacheImpl(
                    new MockNodeInfo(),
                    config::get,
                    luceneIndexDocCache,
                    indexShardDao,
                    executorProvider,
                    new SimpleTaskContextFactory(),
                    MockSecurityContext.getInstance(),
                    null,
                    () -> new LuceneProviderFactory(Set.of(luceneProvider)),
                    realCacheManager,
                    indexShardLeases,
                    commitRecorder);

            final ArgumentCaptor<LongConsumer> handlerCaptor = ArgumentCaptor.forClass(LongConsumer.class);
            Mockito.verify(indexShardLeases, Mockito.atLeastOnce()).setLostLeaseHandler(handlerCaptor.capture());
            lostLeaseHandler = handlerCaptor.getValue();
        }

        @AfterEach
        void tearDown() {
            realCacheManager.close();
        }

        @Test
        void testClose() throws InterruptedException {
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);

            realWriterCache.close(writer);
            runQueuedTask();

            Mockito.verify(writer).close();
            assertThat(realWriterCache.getIfPresent(SHARD)).isEmpty();
            // Only if the lease is still this process's, or the shard has none.
            Mockito.verify(indexShardDao).markClosing(SHARD, INSTANCE_ID);
            verifyClosedInDatabase();
        }

        @Test
        void testClose_markingAsClosingFails_writerIsStillClosed() throws InterruptedException {
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            Mockito.when(indexShardDao.markClosing(SHARD, INSTANCE_ID))
                    .thenThrow(new RuntimeException("no database"));

            realWriterCache.close(writer);
            runQueuedTask();

            // Left open, it would keep Lucene's lock while the shard was recorded as closed.
            Mockito.verify(writer).close();
            verifyClosedInDatabase();
        }

        @Test
        void testClose_shardOpenedAgainFirst_newWriterIsLeftOpen() throws InterruptedException {
            final IndexShardWriter oldWriter = realWriterCache.getOrOpenWriter(SHARD);
            realWriterCache.close(oldWriter);
            final Runnable queuedClose = takeQueuedTask();

            // Opening the shard again closes the old writer without waiting for the close that is queued.
            final IndexShardWriter newWriter = realWriterCache.getOrOpenWriter(SHARD);
            assertThat(newWriter).isNotSameAs(oldWriter);
            Mockito.verify(oldWriter).close();

            queuedClose.run();

            Mockito.verify(newWriter, Mockito.never()).close();
            Mockito.verify(oldWriter).close();
            assertThat(realWriterCache.getOrOpenWriter(SHARD)).isSameAs(newWriter);
            verifyClosedInDatabase();

            // The new writer can still be closed in its turn.
            realWriterCache.close(newWriter);
            runQueuedTask();
            Mockito.verify(newWriter).close();
        }

        @Test
        void testClose_writerAlreadyReplaced_newWriterStaysInUse() throws InterruptedException {
            // Two threads find that the same writer can't be used.
            final IndexShardWriter oldWriter = realWriterCache.getOrOpenWriter(SHARD);
            realWriterCache.close(oldWriter);
            runQueuedTask();
            final IndexShardWriter newWriter = realWriterCache.getOrOpenWriter(SHARD);

            realWriterCache.close(oldWriter);

            assertNothingQueued();
            assertThat(realWriterCache.getIfPresent(SHARD)).containsSame(newWriter);
            Mockito.verify(newWriter, Mockito.never()).close();
        }

        @Test
        void testFlush_doesNotKeepIdleWriterOpen() throws InterruptedException {
            config.set(new IndexWriterConfig(
                    null,
                    CacheConfig.builder()
                            .maximumSize(100L)
                            .expireAfterAccess(StroomDuration.ofMillis(500))
                            .build(),
                    null,
                    StroomDuration.ZERO,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
            realCacheManager.getCache(WRITER_CACHE_NAME).rebuild();
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);

            // The flush job runs much more often than writers expire. Before #6179 each flush counted as a
            // use, so an idle writer never expired.
            for (int i = 0; i < 20; i++) {
                realWriterCache.flush(SHARD);
                Thread.sleep(50);
            }
            realCacheManager.getCache(WRITER_CACHE_NAME).evictExpiredElements();

            // The expired writer's close is queued by the cache's removal listener, on another thread.
            final Runnable close = queuedTasks.poll(10, TimeUnit.SECONDS);
            assertThat(close).isNotNull();
            close.run();
            Mockito.verify(writer).close();
            assertThat(realWriterCache.getIfPresent(SHARD)).isEmpty();
        }

        @Test
        void testFlush_usableWriterStaysOpen() throws InterruptedException {
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);

            realWriterCache.flush(SHARD);

            Mockito.verify(writer).flush();
            assertNothingQueued();
            assertThat(realWriterCache.getIfPresent(SHARD)).containsSame(writer);
        }

        @Test
        void testFlush_writerFoundToBeUnusableIsClosed() throws InterruptedException {
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            becomeUnusableWhenFlushed(writer, null);

            realWriterCache.flush(SHARD);
            runQueuedTask();

            assertThat(realWriterCache.getIfPresent(SHARD)).isEmpty();
            Mockito.verify(writer).close();
            verifyClosedInDatabase();
        }

        @Test
        void testFlushAll_writerFoundToBeUnusableIsClosed() throws InterruptedException {
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            final IndexShardWriter otherWriter = realWriterCache.getOrOpenWriter(SHARD + 1);
            becomeUnusableWhenFlushed(writer, null);

            // Waits for its flushes, so it must have a thread of its own.
            final Thread flushThread = new Thread(realWriterCache::flushAll);
            flushThread.start();
            // A flush for each shard, and the close that one of them leads to.
            runQueuedTask();
            runQueuedTask();
            runQueuedTask();
            flushThread.join();

            assertNothingQueued();
            assertThat(realWriterCache.getIfPresent(SHARD)).isEmpty();
            Mockito.verify(writer).close();
            assertThat(realWriterCache.getIfPresent(SHARD + 1)).isPresent();
            Mockito.verify(otherWriter, Mockito.never()).close();
        }

        @Test
        void testFlush_failureIsThrownAndUnusableWriterIsStillClosed() throws InterruptedException {
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            becomeUnusableWhenFlushed(writer, new IllegalStateException("cannot flush"));

            assertThatThrownBy(() -> realWriterCache.flush(SHARD)).hasMessage("cannot flush");
            runQueuedTask();

            Mockito.verify(writer).close();
        }

        @Test
        void testOpen_statusCannotBeSet_writerIsClosed() {
            Mockito.when(indexShardDao.markOpen(eq(SHARD), any()))
                    .thenThrow(new RuntimeException("no database"))
                    .thenReturn(true);

            assertThatThrownBy(() -> realWriterCache.getOrOpenWriter(SHARD)).hasMessage("no database");

            // Nothing has the writer, so nothing else could close it.
            assertThat(writers).hasSize(1);
            Mockito.verify(writers.getFirst()).close();
            assertThat(realWriterCache.getIfPresent(SHARD)).isEmpty();

            // The shard can be opened once the database is back.
            assertThat(realWriterCache.getOrOpenWriter(SHARD)).isSameAs(writers.getLast());
            assertThat(writers).hasSize(2);
            Mockito.verify(writers.getLast(), Mockito.never()).close();
        }

        @Test
        void testLostLease_writerIsDroppedOnAnotherThread() throws InterruptedException {
            volumeType = VolumeType.SHARED;
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            Mockito.when(indexShardLeases.isHeld(SHARD)).thenReturn(false);

            // Called on the thread that renews leases, which must not wait for anything.
            lostLeaseHandler.accept(SHARD);
            assertThat(realWriterCache.getIfPresent(SHARD)).containsSame(writer);

            // Dropping the writer, then closing it.
            runQueuedTask();
            runQueuedTask();

            assertThat(realWriterCache.getIfPresent(SHARD)).isEmpty();
            Mockito.verify(writer).close();
        }

        @Test
        void testLostLease_shardClaimedAgainSince_newWriterIsLeftAlone() throws InterruptedException {
            volumeType = VolumeType.SHARED;
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            // The writer the lease was lost under has already gone, and this one holds a new lease.
            Mockito.when(indexShardLeases.isHeld(SHARD)).thenReturn(true);

            realWriterCache.dropWriterOfLostLease(SHARD);

            assertNothingQueued();
            assertThat(realWriterCache.getIfPresent(SHARD)).containsSame(writer);
            Mockito.verify(writer, Mockito.never()).close();
        }

        @Test
        void testSettingsChanged_writersOfTheOldCacheAreClosed() throws InterruptedException {
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            config.set(new IndexWriterConfig(
                    null,
                    CacheConfig.builder().maximumSize(50L).build(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
            realCacheManager.getCache("Index Shard Writer Cache").rebuild();
            assertThat(realWriterCache.getIfPresent(SHARD)).isEmpty();

            realWriterCache.closeOrphanedWriters();
            runQueuedTask();

            Mockito.verify(writer).close();
            verifyClosedInDatabase();

            // A writer that the new cache holds is left alone.
            final IndexShardWriter newWriter = realWriterCache.getOrOpenWriter(SHARD);
            realWriterCache.closeOrphanedWriters();
            assertNothingQueued();
            Mockito.verify(newWriter, Mockito.never()).close();
        }

        @Test
        void testOrphanCheck_writerWhoseCloseIsQueuedIsLeftToIt() throws InterruptedException {
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            realWriterCache.close(writer);
            final Runnable queuedClose = takeQueuedTask();

            realWriterCache.closeOrphanedWriters();

            // Only the close that was already queued.
            assertNothingQueued();
            queuedClose.run();
            Mockito.verify(writer).close();
        }

        @Test
        void testOpen_eachOpeningHasAWriterIdOfItsOwn() throws InterruptedException {
            final IndexShardWriter first = realWriterCache.getOrOpenWriter(SHARD);
            realWriterCache.close(first);
            runQueuedTask();
            final IndexShardWriter second = realWriterCache.getOrOpenWriter(SHARD);

            assertThat(first.getWriterId()).isNotNull();
            assertThat(second.getWriterId()).isNotNull().isNotEqualTo(first.getWriterId());
            Mockito.verify(indexShardDao).markOpen(SHARD, first.getWriterId());
            Mockito.verify(indexShardDao).markOpen(SHARD, second.getWriterId());
            Mockito.verify(commitRecorder).createListener(SHARD, first);
        }

        @Test
        void testOpen_shardDeletedMeanwhile_writerIsClosed() {
            Mockito.when(indexShardDao.markOpen(eq(SHARD), any())).thenReturn(false);

            assertThatThrownBy(() -> realWriterCache.getOrOpenWriter(SHARD))
                    .hasMessageContaining("no longer being opened");

            Mockito.verify(writers.getFirst()).close();
        }

        @Test
        void testClose_cleanClose_recordsItAndCompletesTasks() throws InterruptedException {
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            final String writerId = writer.getWriterId();
            Mockito.when(writer.isClosedCleanly()).thenReturn(true);
            Mockito.when(indexShardDao.closeWriter(eq(SHARD), eq(writerId), any(), any(), eq(true)))
                    .thenReturn(Optional.of(Set.of(7L)));

            realWriterCache.close(writer);
            runQueuedTask();

            Mockito.verify(indexShardDao).closeWriter(SHARD, writerId, null, null, true);
            Mockito.verify(commitRecorder).closed(Set.of(7L));
            Mockito.verify(indexShardDao, Mockito.never()).reset(anyLong());
        }

        @Test
        void testClose_shardTakenOverMeanwhile_leaseIsGivenUpAsBefore() throws InterruptedException {
            volumeType = VolumeType.SHARED;
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            Mockito.when(indexShardDao.closeWriter(anyLong(), any(), any(), any(), anyBoolean()))
                    .thenReturn(Optional.empty());

            realWriterCache.close(writer);
            runQueuedTask();

            Mockito.verify(indexShardDao).closeWriter(SHARD, writer.getWriterId(), INSTANCE_ID, null, false);
            Mockito.verify(indexShardLeases).release(SHARD, null);
            Mockito.verify(commitRecorder, Mockito.never()).closed(any());
        }

        @Test
        void testClose_databaseUnavailable_isTriedAgain() throws InterruptedException {
            volumeType = VolumeType.SHARED;
            final IndexShardWriter writer = realWriterCache.getOrOpenWriter(SHARD);
            final String writerId = writer.getWriterId();
            final CountDownLatch databaseBack = new CountDownLatch(1);
            Mockito.when(indexShardDao.closeWriter(anyLong(), any(), any(), any(), anyBoolean()))
                    .thenThrow(new RuntimeException("no database"))
                    .thenAnswer(invocation -> {
                        databaseBack.await();
                        return Optional.of(Set.of());
                    });

            realWriterCache.close(writer);
            runQueuedTask();

            // Tried again later, outside the lock for the shard, which is not opened again meanwhile.
            assertThatThrownBy(() -> realWriterCache.getOrOpenWriter(SHARD))
                    .hasMessageContaining("has still to be recorded");
            databaseBack.countDown();
            Mockito.verify(indexShardDao, Mockito.timeout(10_000).times(2))
                    .closeWriter(SHARD, writerId, INSTANCE_ID, null, false);
            // The lease was given up by the close, in the same transaction.
            Mockito.verify(indexShardLeases, Mockito.timeout(10_000)).forget(SHARD);
            Mockito.verify(indexShardLeases, Mockito.never()).release(anyLong(), any());
            // And the shard can be opened again.
            for (int i = 0; i < 100 && writers.size() < 2; i++) {
                try {
                    realWriterCache.getOrOpenWriter(SHARD);
                } catch (final RuntimeException e) {
                    Thread.sleep(100);
                }
            }
            assertThat(writers).hasSize(2);
        }

        private void verifyClosedInDatabase() {
            Mockito.verify(indexShardDao).closeWriter(eq(SHARD), any(), isNull(), any(), anyBoolean());
        }

        private IndexShardWriter createWriter(final long indexShardId) {
            final IndexShardWriter writer = Mockito.mock(IndexShardWriter.class);
            Mockito.when(writer.getIndexShardId()).thenReturn(indexShardId);
            final AtomicReference<String> writerId = new AtomicReference<>();
            Mockito.doAnswer(invocation -> {
                writerId.set(invocation.getArgument(0));
                return null;
            }).when(writer).setWriterId(any());
            Mockito.when(writer.getWriterId()).thenAnswer(invocation -> writerId.get());
            Mockito.when(writer.isUnusable()).thenAnswer(invocation -> unusable.contains(writer));
            writers.add(writer);
            return writer;
        }

        // The writer is found to be unusable by its next flush, which then throws the failure if there is one.
        private void becomeUnusableWhenFlushed(final IndexShardWriter writer, final RuntimeException failure) {
            Mockito.doAnswer(invocation -> {
                unusable.add(writer);
                if (failure != null) {
                    throw failure;
                }
                return null;
            }).when(writer).flush();
        }

        private void runQueuedTask() throws InterruptedException {
            takeQueuedTask().run();
        }

        // Closes are queued by another thread, as that is how the cache reports what it has removed.
        private Runnable takeQueuedTask() throws InterruptedException {
            final Runnable task = queuedTasks.poll(10, TimeUnit.SECONDS);
            assertThat(task).isNotNull();
            return task;
        }

        private void assertNothingQueued() throws InterruptedException {
            assertThat(queuedTasks.poll(500, TimeUnit.MILLISECONDS)).isNull();
        }
    }

    /// Tests of the limits on how long flushing every writer and shutting down wait, against a cache that
    /// runs its flushes and closes on a real thread pool.
    @Nested
    class FlushAndShutdownTimeouts {

        // Long enough that a flushAll() that hangs fails the test rather than passing by luck.
        private static final Duration HANG_LIMIT = Duration.ofSeconds(10);

        private final Map<Long, IndexShardWriter> writers = new ConcurrentHashMap<>();
        private ExecutorService executorService;
        private IndexWriterConfig indexWriterConfig;
        private BiConsumer<Object, Object> removalListener;
        private Function<Long, CountingWriter> writerFactory = CountingWriter::new;
        private IndexShardWriterCacheImpl indexShardWriterCache;

        @BeforeEach
        void setUp(@TempDir final Path tempDir) {
            executorService = Executors.newFixedThreadPool(3);
            Mockito.when(executorProvider.get(any())).thenReturn(executorService);
            Mockito.doAnswer(invocation -> {
                removalListener = invocation.getArgument(2);
                return cache;
            }).when(cacheManager).create(anyString(), any(), any());
            // Not when(), which would call the answer the outer set up with no arguments.
            Mockito.doAnswer(invocation -> {
                final long indexShardId = invocation.<Long>getArgument(0);
                final Function<Object, Object> loader = invocation.getArgument(1);
                return writers.computeIfAbsent(indexShardId, id -> (IndexShardWriter) loader.apply(id));
            }).when(cache).get(any(), any());
            Mockito.doAnswer(invocation -> {
                writers.keySet().forEach(indexShardId -> {
                    final IndexShardWriter removed = writers.remove(indexShardId);
                    if (removed != null) {
                        removalListener.accept(indexShardId, removed);
                    }
                });
                return null;
            }).when(cache).clear();
            Mockito.doAnswer(invocation -> {
                final BiConsumer<Object, Object> consumer = invocation.getArgument(0);
                writers.forEach(consumer);
                return null;
            }).when(cache).forEach(any());
            Mockito.when(cache.keySet()).thenAnswer(invocation -> Set.copyOf(writers.keySet()));
            Mockito.when(cache.getIfPresentQuietly(any())).thenAnswer(invocation ->
                    Optional.ofNullable(writers.get(invocation.<Long>getArgument(0))));
            Mockito.when(cache.getIfPresent(any())).thenAnswer(invocation ->
                    Optional.ofNullable(writers.get(invocation.<Long>getArgument(0))));
            Mockito.when(indexShardDao.fetch(anyLong())).thenAnswer(invocation ->
                    Optional.of(createShard(invocation.<Long>getArgument(0), VolumeType.LOCAL)));
            Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt())).thenAnswer(invocation ->
                    writerFactory.apply(invocation.<IndexShard>getArgument(0).getId()));
            indexWriterConfig = new IndexWriterConfig();

            indexShardWriterCache = new IndexShardWriterCacheImpl(
                    new MockNodeInfo(),
                    () -> indexWriterConfig,
                    luceneIndexDocCache,
                    indexShardDao,
                    executorProvider,
                    new SimpleTaskContextFactory(),
                    MockSecurityContext.getInstance(),
                    new SimplePathCreator(() -> tempDir, () -> tempDir),
                    () -> new LuceneProviderFactory(Set.of(luceneProvider)),
                    cacheManager,
                    indexShardLeases,
                    commitRecorder);
        }

        @AfterEach
        void tearDown() throws InterruptedException {
            executorService.shutdownNow();
            assertThat(executorService.awaitTermination(10, TimeUnit.SECONDS))
                    .isTrue();
        }

        @Test
        void testFlushAll_flushesEveryWriter() {
            final CountingWriter writer1 = new CountingWriter(1);
            final CountingWriter writer2 = new CountingWriter(2);
            addWriters(writer1, writer2);

            assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);

            assertThat(writer1.flushCount.get())
                    .isEqualTo(1);
            assertThat(writer2.flushCount.get())
                    .isEqualTo(1);
        }

        @Test
        void testFlushAll_noWriters() {
            assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
        }

        @Test
        void testFlushAll_flushThrowingErrorDoesNotHang() {
            // An Error gets past the RuntimeException catch in the flush task, so the flush's future fails.
            // Before #6226 that left the latch above zero and flushAll() waited forever.
            indexWriterConfig = configWithFlushTimeout(StroomDuration.ZERO);
            final CountingWriter failingWriter = new CountingWriter(1) {
                @Override
                public void flush() {
                    super.flush();
                    throw new Error("Flush failed");
                }
            };
            final CountingWriter goodWriter = new CountingWriter(2);
            addWriters(failingWriter, goodWriter);

            assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);

            assertThat(failingWriter.flushCount.get())
                    .isEqualTo(1);
            assertThat(goodWriter.flushCount.get())
                    .isEqualTo(1);

            // The failed shard is not left marked as flushing, so the next run flushes it again.
            assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
            assertThat(failingWriter.flushCount.get())
                    .isEqualTo(2);
        }

        @Test
        void testFlushAll_stuckFlushTimesOut() {
            indexWriterConfig = configWithFlushTimeout(StroomDuration.ofMillis(200));
            final BlockingWriter stuckWriter = new BlockingWriter(1);
            final CountingWriter goodWriter = new CountingWriter(2);
            addWriters(stuckWriter, goodWriter);

            try {
                assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);

                // flushAll() gives up after 200ms, so the flushes may still be starting on a slow machine.
                waitFor(() -> stuckWriter.flushCount.get() == 1);
                waitFor(() -> goodWriter.flushCount.get() == 1);
            } finally {
                stuckWriter.release.countDown();
            }
        }

        @Test
        void testFlushAll_shardStillFlushingFromEarlierRun_flushedAgainOnceItEnds() {
            indexWriterConfig = configWithFlushTimeout(StroomDuration.ofMillis(200));
            final BlockingWriter stuckWriter = new BlockingWriter(1);
            final CountingWriter goodWriter = new CountingWriter(2);
            addWriters(stuckWriter, goodWriter);

            try {
                assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
                waitFor(() -> stuckWriter.flushCount.get() == 1);
                // Let the good shard's flush end fully, so the next run does not skip it.
                waitFor(() -> !isFlushing(goodWriter));

                assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
                waitFor(() -> goodWriter.flushCount.get() == 2);

                // The stuck shard is not queued again behind its own unfinished flush.
                assertThat(stuckWriter.flushCount.get())
                        .isEqualTo(1);
            } finally {
                stuckWriter.release.countDown();
            }

            // Once the earlier flush ends, the shard is flushed again, as it may have begun before the latest
            // documents.
            waitFor(() -> stuckWriter.flushCount.get() == 2);
            waitFor(() -> !isFlushing(stuckWriter));
            assertThat(stuckWriter.flushCount.get())
                    .isEqualTo(2);
        }

        @Test
        void testFlushInBackground_doesNotWait() {
            final BlockingWriter stuckWriter = new BlockingWriter(1);
            addWriters(stuckWriter);

            try {
                // A step that ends must not wait behind a slow commit.
                assertThat(CompletableFuture.runAsync(() -> indexShardWriterCache.flushInBackground(1)))
                        .succeedsWithin(HANG_LIMIT);
                waitFor(() -> stuckWriter.flushCount.get() == 1);
                assertThat(isFlushing(stuckWriter)).isTrue();
            } finally {
                stuckWriter.release.countDown();
            }

            waitFor(() -> !isFlushing(stuckWriter));
            assertThat(stuckWriter.flushCount.get())
                    .isEqualTo(1);
        }

        @Test
        void testFlushInBackground_flushUnderWay_anotherFollowsIt() {
            final BlockingWriter stuckWriter = new BlockingWriter(1);
            addWriters(stuckWriter);

            try {
                indexShardWriterCache.flushInBackground(1);
                waitFor(() -> stuckWriter.flushCount.get() == 1);

                // More documents are added after the flush under way began, and then committed.
                indexShardWriterCache.flushInBackground(1);
                indexShardWriterCache.flushInBackground(1);
            } finally {
                stuckWriter.release.countDown();
            }

            // One more flush, not one for each request.
            waitFor(() -> stuckWriter.flushCount.get() == 2);
            waitFor(() -> !isFlushing(stuckWriter));
            assertThat(stuckWriter.flushCount.get())
                    .isEqualTo(2);
        }

        @Test
        void testShutdownWhileOpening_writerIsClosed() throws InterruptedException {
            final CountDownLatch opening = new CountDownLatch(1);
            final CountDownLatch carryOn = new CountDownLatch(1);
            writerFactory = indexShardId -> {
                opening.countDown();
                try {
                    // Stand in for a slow lease claim or Lucene open.
                    carryOn.await();
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new CountingWriter(indexShardId);
            };
            final CompletableFuture<IndexShardWriter> open = CompletableFuture.supplyAsync(() ->
                    indexShardWriterCache.getOrOpenWriter(1));
            assertThat(opening.await(10, TimeUnit.SECONDS)).isTrue();

            final CompletableFuture<Void> shutdown = shutdownAsync();
            waitFor(() -> isStopping());
            carryOn.countDown();

            // A writer opened after shutdown began would be left open with its lease no longer renewed.
            assertThat(open).failsWithin(HANG_LIMIT)
                    .withThrowableOfType(ExecutionException.class)
                    .withCauseInstanceOf(NodeStoppingException.class);
            assertThat(shutdown).succeedsWithin(HANG_LIMIT);
        }

        @Test
        void testOpenAfterShutdown_refused() {
            assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);

            // A task that shutdown gave up waiting for must not open a writer, as nothing would close it.
            assertThatThrownBy(() -> indexShardWriterCache.getOrOpenWriter(1))
                    .isInstanceOf(IndexException.class)
                    .hasMessageContaining("stopping");
            assertThat(writers).isEmpty();
        }

        @Test
        void testFlushInBackground_noWriter_doesNothing() {
            indexShardWriterCache.flushInBackground(1);

            assertThat(isFlushing(new CountingWriter(1))).isFalse();
            assertThat(writers).isEmpty();
        }

        @Test
        void testFlushAll_zeroTimeoutWaitsForFlushesToFinish() {
            indexWriterConfig = configWithFlushTimeout(StroomDuration.ZERO);
            final BlockingWriter slowWriter = new BlockingWriter(1);
            addWriters(slowWriter);

            final CompletableFuture<Void> future = flushAllAsync();
            try {
                // Still waiting, as there is no limit.
                assertThat(future).failsWithin(Duration.ofMillis(300));
            } finally {
                slowWriter.release.countDown();
            }

            assertThat(future).succeedsWithin(HANG_LIMIT);
            assertThat(slowWriter.finished.getCount())
                    .isZero();
        }

        @Test
        void testFlushAll_negativeTimeoutWaitsWithoutLimit() {
            indexWriterConfig = configWithFlushTimeout(StroomDuration.ofMinutes(-1));
            final BlockingWriter slowWriter = new BlockingWriter(1);
            addWriters(slowWriter);

            final CompletableFuture<Void> future = flushAllAsync();
            try {
                // A negative timeout must not give up at once.
                assertThat(future).failsWithin(Duration.ofMillis(300));
            } finally {
                slowWriter.release.countDown();
            }

            assertThat(future).succeedsWithin(HANG_LIMIT);
        }

        @Test
        void testShutdownClosesWriters() {
            final IndexShardWriter writer = indexShardWriterCache.getOrOpenWriter(1);

            assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);

            assertThat(((CountingWriter) writer).closeCount.get())
                    .isEqualTo(1);
        }

        @Test
        void testShutdownGivesUpOnStuckClose() {
            // Before #6226 shutdown waited forever for every writer to close.
            indexWriterConfig = config(StroomDuration.ofMillis(200), StroomDuration.ofMillis(200));
            writerFactory = BlockingWriter::new;
            final BlockingWriter stuckWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);
            // A flush that never ends holds the writer, so its close can't run.
            final CompletableFuture<Void> stuckFlush = CompletableFuture.runAsync(() ->
                    indexShardWriterCache.flush(1));
            try {
                waitFor(() -> stuckWriter.flushCount.get() == 1);

                assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);
                assertThat(stuckWriter.closeCount.get())
                        .isZero();
            } finally {
                stuckWriter.release.countDown();
            }
            assertThat(stuckFlush).succeedsWithin(HANG_LIMIT);
            waitFor(() -> stuckWriter.closeCount.get() == 1);
        }

        @Test
        void testShutdownWaitsWithoutLimitWhenZero() {
            indexWriterConfig = config(StroomDuration.ofMillis(200), StroomDuration.ZERO);
            writerFactory = BlockingWriter::new;
            final BlockingWriter slowWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);
            final CompletableFuture<Void> slowFlush = CompletableFuture.runAsync(() ->
                    indexShardWriterCache.flush(1));

            final CompletableFuture<Void> shutdown;
            try {
                waitFor(() -> slowWriter.flushCount.get() == 1);

                shutdown = shutdownAsync();
                // Still waiting, as there is no limit.
                assertThat(shutdown).failsWithin(Duration.ofMillis(300));
            } finally {
                slowWriter.release.countDown();
            }

            assertThat(slowFlush).succeedsWithin(HANG_LIMIT);
            assertThat(shutdown).succeedsWithin(HANG_LIMIT);
            assertThat(slowWriter.closeCount.get())
                    .isEqualTo(1);
        }

        @Test
        void testShutdownWaitsWithHugeTimeout() throws InterruptedException {
            // A timeout too long for a long of nanoseconds once made shutdown throw instead of waiting.
            indexWriterConfig = config(StroomDuration.ofMillis(200), StroomDuration.parse("PT9999999999H"));
            writerFactory = BlockingWriter::new;
            final BlockingWriter slowWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);
            final CompletableFuture<Void> slowFlush = CompletableFuture.runAsync(() ->
                    indexShardWriterCache.flush(1));

            final CompletableFuture<Void> shutdown;
            try {
                waitFor(() -> slowWriter.flushCount.get() == 1);

                shutdown = shutdownAsync();
                Thread.sleep(300);
                assertThat(shutdown).isNotDone();
            } finally {
                slowWriter.release.countDown();
            }

            assertThat(slowFlush).succeedsWithin(HANG_LIMIT);
            assertThat(shutdown).succeedsWithin(HANG_LIMIT);
            assertThat(slowWriter.closeCount.get())
                    .isEqualTo(1);
        }

        private CompletableFuture<Void> flushAllAsync() {
            // Run on its own thread so a hang fails the assertion instead of the whole test run.
            return CompletableFuture.runAsync(indexShardWriterCache::flushAll);
        }

        private CompletableFuture<Void> shutdownAsync() {
            // Run on its own thread so a hang fails the assertion instead of the whole test run.
            return CompletableFuture.runAsync(indexShardWriterCache::shutdown);
        }

        private boolean isStopping() {
            return indexShardWriterCache.isStopping();
        }

        private boolean isFlushing(final IndexShardWriter indexShardWriter) {
            return indexShardWriterCache.isFlushing(indexShardWriter.getIndexShardId());
        }

        private void waitFor(final BooleanSupplier condition) {
            final long deadline = System.nanoTime() + HANG_LIMIT.toNanos();
            while (!condition.getAsBoolean()) {
                assertThat(System.nanoTime())
                        .as("Condition not met within %s", HANG_LIMIT)
                        .isLessThan(deadline);
                try {
                    Thread.sleep(10);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            }
        }

        private void addWriters(final IndexShardWriter... indexShardWriters) {
            for (final IndexShardWriter indexShardWriter : indexShardWriters) {
                writers.put(indexShardWriter.getIndexShardId(), indexShardWriter);
            }
        }

        private IndexWriterConfig configWithFlushTimeout(final StroomDuration flushTimeout) {
            return config(flushTimeout, null);
        }

        private IndexWriterConfig config(final StroomDuration flushTimeout,
                                         final StroomDuration shutdownTimeout) {
            return new IndexWriterConfig(
                    null,
                    null,
                    null,
                    StroomDuration.ZERO,
                    null,
                    null,
                    null,
                    null,
                    flushTimeout,
                    shutdownTimeout);
        }
    }


    // --------------------------------------------------------------------------------


    private static class CountingWriter implements IndexShardWriter {

        private final long indexShardId;
        final AtomicInteger flushCount = new AtomicInteger();
        final AtomicInteger closeCount = new AtomicInteger();
        private volatile String writerId;

        CountingWriter(final long indexShardId) {
            this.indexShardId = indexShardId;
        }

        @Override
        public void addDocument(final IndexDocument document) {
            // Not used.
        }

        @Override
        public synchronized void flush() {
            flushCount.incrementAndGet();
        }

        @Override
        public synchronized void close() {
            closeCount.incrementAndGet();
        }

        @Override
        public long getIndexShardId() {
            return indexShardId;
        }

        @Override
        public long getCreationTime() {
            return 0;
        }

        @Override
        public String getWriterId() {
            return writerId;
        }

        @Override
        public void setWriterId(final String writerId) {
            this.writerId = writerId;
        }

        @Override
        public void setMaxDocumentCount(final int maxDocumentCount) {
            // Not used.
        }

        @Override
        public int getDocumentCount() {
            return 0;
        }
    }


    // --------------------------------------------------------------------------------


    private static class BlockingWriter extends CountingWriter {

        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);

        BlockingWriter(final long indexShardId) {
            super(indexShardId);
        }

        @Override
        public synchronized void flush() {
            super.flush();
            try {
                // Stand in for a flush stuck on a lock or on IO.
                release.await();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                finished.countDown();
            }
        }
    }
}
