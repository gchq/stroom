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
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeType;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneVersionUtil;
import stroom.node.api.NodeInfo;
import stroom.security.mock.MockSecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.task.shared.ThreadPool;
import stroom.util.io.SimplePathCreator;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestIndexShardWriterCacheImpl {

    // Long enough that a flushAll() that hangs fails the test rather than passing by luck.
    private static final Duration HANG_LIMIT = Duration.ofSeconds(10);
    private static final long SHARD = 1;

    @Mock
    private NodeInfo nodeInfo;
    @Mock
    private LuceneIndexDocCache luceneIndexDocCache;
    @Mock
    private IndexShardDao indexShardDao;
    @Mock
    private ExecutorProvider executorProvider;
    @Mock
    private LuceneProviderFactory luceneProviderFactory;
    @Mock
    private CacheManager cacheManager;
    @Mock
    private StroomCache<Long, IndexShardWriter> cache;

    private final Map<Long, IndexShardWriter> writers = new ConcurrentHashMap<>();
    private ExecutorService executorService;
    private IndexWriterConfig indexWriterConfig;
    @Mock
    private LuceneProvider luceneProvider;
    @Mock
    private IndexShardWriter firstWriter;
    @Mock
    private IndexShardWriter secondWriter;
    private BiConsumer<Long, IndexShardWriter> removalListener;
    private Function<Long, CountingWriter> writerFactory = CountingWriter::new;
    private IndexShardWriterCacheImpl indexShardWriterCache;

    @BeforeEach
    void setUp(@TempDir final Path tempDir) {
        executorService = Executors.newFixedThreadPool(3);
        when(executorProvider.get(any(ThreadPool.class))).thenReturn(executorService);
        doAnswer(invocation -> {
            removalListener = invocation.getArgument(2);
            return cache;
        }).when(cacheManager).create(anyString(), any(), any());
        when(cache.get(anyLong(), any())).thenAnswer(invocation -> {
            final long indexShardId = invocation.<Long>getArgument(0);
            final Function<Long, IndexShardWriter> loader = invocation.getArgument(1);
            return writers.computeIfAbsent(indexShardId, loader);
        });
        doAnswer(invocation -> {
            writers.keySet().forEach(indexShardId -> {
                final IndexShardWriter removed = writers.remove(indexShardId);
                if (removed != null) {
                    removalListener.accept(indexShardId, removed);
                }
            });
            return null;
        }).when(cache).clear();
        when(indexShardDao.fetch(anyLong())).thenAnswer(invocation -> Optional.of(IndexShard.builder()
                .id(invocation.<Long>getArgument(0))
                .indexUuid("index-uuid")
                .indexVersion(LuceneVersionUtil.getCurrentVersion())
                .status(IndexShardStatus.CLOSED)
                .build()));
        when(indexShardDao.setStatus(anyLong(), any())).thenReturn(true);
        when(luceneIndexDocCache.get(any())).thenReturn(LuceneIndexDoc.builder()
                .uuid("index-uuid")
                .maxDocsPerShard(1000)
                .build());
        when(luceneProviderFactory.get(any())).thenReturn(luceneProvider);
        when(luceneProvider.createIndexShardWriter(any(), anyInt())).thenAnswer(invocation ->
                writerFactory.apply(invocation.<IndexShard>getArgument(0).getId()));
        when(cache.keySet()).thenAnswer(invocation -> writers.keySet());
        when(cache.getIfPresent(anyLong())).thenAnswer(invocation ->
                Optional.ofNullable(writers.get(invocation.<Long>getArgument(0))));
        when(nodeInfo.getThisNodeName()).thenReturn("node1");
        when(firstWriter.getIndexShardId()).thenReturn(SHARD);
        when(secondWriter.getIndexShardId()).thenReturn(SHARD);
        indexWriterConfig = new IndexWriterConfig();

        indexShardWriterCache = new IndexShardWriterCacheImpl(
                nodeInfo,
                () -> indexWriterConfig,
                luceneIndexDocCache,
                indexShardDao,
                executorProvider,
                new SimpleTaskContextFactory(),
                new MockSecurityContext(),
                new SimplePathCreator(() -> tempDir, () -> tempDir),
                () -> luceneProviderFactory,
                cacheManager);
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
    void testFlushAll_skipsShardStillFlushingFromEarlierRun() {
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

        // Once the earlier flush ends fully, the shard is flushed again.
        waitFor(() -> !isFlushing(stuckWriter));
        indexWriterConfig = configWithFlushTimeout(StroomDuration.ZERO);
        assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
        assertThat(stuckWriter.flushCount.get())
                .isEqualTo(2);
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

    private CompletableFuture<Void> flushAllAsync() {
        // Run on its own thread so a hang fails the assertion instead of the whole test run.
        return CompletableFuture.runAsync(indexShardWriterCache::flushAll);
    }

    private boolean isFlushing(final IndexShardWriter indexShardWriter) {
        return indexShardWriterCache.isFlushing(indexShardWriter.getIndexShardId());
    }

    private static void waitFor(final BooleanSupplier condition) {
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

    @Test
    void testReopenFails_oldWriterIsOnlyClosedOnce() {
        doReturn(firstWriter)
                .doThrow(new RuntimeException("no volume"))
                .doReturn(secondWriter)
                .when(luceneProvider).createIndexShardWriter(any(), anyInt());
        assertThat(indexShardWriterCache.getOrOpenWriter(SHARD)).isSameAs(firstWriter);

        // As when the old writer has been evicted but is not closed yet.
        writers.clear();
        assertThatThrownBy(() -> indexShardWriterCache.getOrOpenWriter(SHARD)).hasMessage("no volume");
        assertThat(indexShardWriterCache.getOrOpenWriter(SHARD)).isSameAs(secondWriter);

        verify(firstWriter, times(1)).close();
        verify(secondWriter, never()).close();
    }

    @Test
    void testReopenFails_shardCanStillBePruned() {
        doReturn(firstWriter)
                .doThrow(new RuntimeException("no volume"))
                .doReturn(secondWriter)
                .when(luceneProvider).createIndexShardWriter(any(), anyInt());
        when(indexShardDao.findShardsWithCommitsToPrune(anyString(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));
        indexShardWriterCache.getOrOpenWriter(SHARD);
        writers.clear();
        assertThatThrownBy(() -> indexShardWriterCache.getOrOpenWriter(SHARD)).hasMessage("no volume");

        indexShardWriterCache.pruneReplacedCommits();

        verify(secondWriter).pruneReplacedCommits();
        verify(secondWriter).close();
        verify(indexShardDao).clearPruneCommitsTime(SHARD);
    }

    @Test
    void testPrune_failureIsTriedAgainLater() {
        doReturn(firstWriter).when(luceneProvider).createIndexShardWriter(any(), anyInt());
        when(indexShardDao.findShardsWithCommitsToPrune(anyString(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));
        doThrow(new RuntimeException("cannot delete")).when(firstWriter).pruneReplacedCommits();

        indexShardWriterCache.pruneReplacedCommits();

        verify(firstWriter).close();
        verify(indexShardDao, never()).clearPruneCommitsTime(anyLong());
        verify(indexShardDao).reset(SHARD, getRetentionMs());
    }

    @Test
    void testPrune_shardThatCanNoLongerBeOpenedIsLeftAlone() {
        // It has been deleted since it was found.
        when(indexShardDao.setStatus(SHARD, IndexShardStatus.OPENING)).thenReturn(false);
        when(indexShardDao.findShardsWithCommitsToPrune(anyString(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));

        indexShardWriterCache.pruneReplacedCommits();

        verify(luceneProvider, never()).createIndexShardWriter(any(), anyInt());
        verify(indexShardDao, never()).reset(anyLong(), any());
    }

    @Test
    void testStartup_shardLeftOpenOnASharedVolumeHasItsReplacedCommitsKeptThenPruned() {
        // Its writer never closed, so nothing recorded what it was keeping for readers on other nodes. A
        // time recorded by an earlier close must not be used either.
        when(indexShardDao.find(any()))
                .thenReturn(ResultPage.createUnboundedList(List.of(createShard(VolumeType.SHARED))));

        indexShardWriterCache.startup();

        verify(indexShardDao).reset(SHARD, getRetentionMs());
    }

    @Test
    void testStartup_shardLeftOpenOnALocalVolumeHasNothingToPrune() {
        when(indexShardDao.find(any()))
                .thenReturn(ResultPage.createUnboundedList(List.of(createShard(VolumeType.LOCAL))));

        indexShardWriterCache.startup();

        verify(indexShardDao).reset(SHARD, null);
    }

    private long getRetentionMs() {
        return indexWriterConfig.getReplacedCommitRetention().toMillis();
    }

    private static IndexShard createShard(final VolumeType volumeType) {
        return IndexShard
                .builder()
                .id(SHARD)
                .indexUuid("index-uuid")
                .partition("all")
                .status(IndexShardStatus.CLOSED)
                .volume(IndexVolume.builder().path("volume").volumeType(volumeType).build())
                .indexVersion(LuceneVersionUtil.getCurrentVersion())
                .build();
    }

    private CompletableFuture<Void> shutdownAsync() {
        // Run on its own thread so a hang fails the assertion instead of the whole test run.
        return CompletableFuture.runAsync(indexShardWriterCache::shutdown);
    }

    private void addWriters(final IndexShardWriter... indexShardWriters) {
        for (final IndexShardWriter indexShardWriter : indexShardWriters) {
            writers.put(indexShardWriter.getIndexShardId(), indexShardWriter);
        }
    }

    private static IndexWriterConfig configWithFlushTimeout(final StroomDuration flushTimeout) {
        return config(flushTimeout, null);
    }

    private static IndexWriterConfig config(final StroomDuration flushTimeout,
                                            final StroomDuration shutdownTimeout) {
        return new IndexWriterConfig(
                null,
                null,
                null,
                StroomDuration.ZERO,
                null,
                flushTimeout,
                shutdownTimeout);
    }

    // --------------------------------------------------------------------------------

    private static class CountingWriter implements IndexShardWriter {

        private final long indexShardId;
        final AtomicInteger flushCount = new AtomicInteger();
        final AtomicInteger closeCount = new AtomicInteger();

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
