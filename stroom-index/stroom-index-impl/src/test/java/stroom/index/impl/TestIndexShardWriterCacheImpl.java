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
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneVersionUtil;
import stroom.node.api.NodeInfo;
import stroom.security.mock.MockSecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.task.shared.ThreadPool;
import stroom.util.io.PathCreator;
import stroom.util.time.StroomDuration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestIndexShardWriterCacheImpl {

    // Long enough that a flushAll() that hangs fails the test rather than passing by luck.
    private static final Duration HANG_LIMIT = Duration.ofSeconds(10);

    @Mock
    private NodeInfo nodeInfo;
    @Mock
    private LuceneIndexDocCache luceneIndexDocCache;
    @Mock
    private IndexShardDao indexShardDao;
    @Mock
    private ExecutorProvider executorProvider;
    @Mock
    private PathCreator pathCreator;
    @Mock
    private LuceneProviderFactory luceneProviderFactory;
    @Mock
    private CacheManager cacheManager;
    @Mock
    private StroomCache<Long, IndexShardWriter> cache;

    @Mock
    private LuceneProvider luceneProvider;

    // Stands in for the cache's entries.
    private final Map<Long, IndexShardWriter> writers = new ConcurrentHashMap<>();
    // The writers the mock Lucene provider hands out, by shard id, in the order they were opened.
    private final Map<Long, List<CountingWriter>> openedWriters = new ConcurrentHashMap<>();
    private Function<Long, CountingWriter> writerFactory = CountingWriter::new;
    private BiConsumer<Long, IndexShardWriter> removalListener;
    private ExecutorService executorService;
    private final AtomicInteger pendingTasks = new AtomicInteger();
    private IndexWriterConfig indexWriterConfig;
    private IndexShardWriterCacheImpl indexShardWriterCache;

    @BeforeEach
    void setUp() {
        // Unbounded, like the executors ExecutorProvider gives out.
        executorService = Executors.newCachedThreadPool();
        // Count tasks still to finish, so tests can wait for the cache's background closes.
        final Executor countingExecutor = command -> {
            pendingTasks.incrementAndGet();
            executorService.execute(() -> {
                try {
                    command.run();
                } finally {
                    pendingTasks.decrementAndGet();
                }
            });
        };
        when(executorProvider.get(any(ThreadPool.class))).thenReturn(countingExecutor);
        doAnswer(invocation -> {
            removalListener = invocation.getArgument(2);
            return cache;
        }).when(cacheManager).create(anyString(), any(), any());
        when(cache.keySet()).thenAnswer(invocation -> writers.keySet());
        when(cache.values()).thenAnswer(invocation -> writers.values());
        when(cache.getIfPresent(anyLong())).thenAnswer(invocation ->
                Optional.ofNullable(writers.get(invocation.<Long>getArgument(0))));
        when(cache.get(anyLong(), any())).thenAnswer(invocation -> {
            final long indexShardId = invocation.<Long>getArgument(0);
            final IndexShardWriter existing = writers.get(indexShardId);
            if (existing != null) {
                return existing;
            }
            final Function<Long, IndexShardWriter> loader = invocation.getArgument(1);
            final IndexShardWriter loaded = loader.apply(indexShardId);
            writers.put(indexShardId, loaded);
            return loaded;
        });
        doAnswer(invocation -> {
            evict(invocation.<Long>getArgument(0));
            return null;
        }).when(cache).invalidate(anyLong());
        doAnswer(invocation -> {
            writers.put(invocation.<Long>getArgument(0), invocation.getArgument(1));
            return null;
        }).when(cache).put(anyLong(), any());
        when(cache.remove(anyLong(), any())).thenAnswer(invocation -> {
            final long indexShardId = invocation.<Long>getArgument(0);
            final IndexShardWriter writer = invocation.getArgument(1);
            if (writers.remove(indexShardId, writer)) {
                removalListener.accept(indexShardId, writer);
                return true;
            }
            return false;
        });
        when(cache.compute(anyLong(), any())).thenAnswer(invocation -> {
            final long indexShardId = invocation.<Long>getArgument(0);
            final BiFunction<Long, IndexShardWriter, IndexShardWriter> remapping = invocation.getArgument(1);
            final IndexShardWriter existing = writers.get(indexShardId);
            final IndexShardWriter result = remapping.apply(indexShardId, existing);
            if (result != null) {
                writers.put(indexShardId, result);
            } else if (existing != null) {
                evict(indexShardId);
            }
            return result;
        });
        doAnswer(invocation -> {
            writers.keySet().forEach(this::evict);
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
        when(luceneProvider.createIndexShardWriter(any(), anyInt())).thenAnswer(invocation -> {
            final long indexShardId = invocation.<IndexShard>getArgument(0).getId();
            final CountingWriter writer = writerFactory.apply(indexShardId);
            openedWriters.computeIfAbsent(indexShardId, k -> new CopyOnWriteArrayList<>()).add(writer);
            return writer;
        });

        indexWriterConfig = new IndexWriterConfig();

        indexShardWriterCache = new IndexShardWriterCacheImpl(
                nodeInfo,
                () -> indexWriterConfig,
                luceneIndexDocCache,
                indexShardDao,
                executorProvider,
                new SimpleTaskContextFactory(),
                new MockSecurityContext(),
                pathCreator,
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

    @Test
    void testEviction_closesWriter() {
        final IndexShardWriter writer = indexShardWriterCache.getOrOpenWriter(1);

        indexShardWriterCache.close(writer);

        waitFor(() -> openedWriter(1, 0).closeCount.get() == 1);
        // Shutdown has nothing left to wait for.
        assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);
    }

    @Test
    void testEvictionStuckBehindFlushDoesNotBlockOtherShards() {
        // Before #6226 the close of an evicted writer ran inside openShards.compute(), so while it waited on a
        // stuck flush it held a map lock that other shards' opens and closes need too.
        indexWriterConfig = config(StroomDuration.ofMillis(200), StroomDuration.ofMillis(200));
        writerFactory = indexShardId -> indexShardId == 1
                ? new BlockingWriter(indexShardId)
                : new CountingWriter(indexShardId);
        final BlockingWriter stuckWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);

        try {
            assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
            waitFor(() -> stuckWriter.flushCount.get() == 1);
            // The close task now waits for the stuck flush.
            indexShardWriterCache.close(stuckWriter);

            // Enough shards that some share a map bin with shard 1.
            final CompletableFuture<Void> opens = CompletableFuture.runAsync(() -> {
                for (long indexShardId = 2; indexShardId <= 100; indexShardId++) {
                    indexShardWriterCache.getOrOpenWriter(indexShardId);
                }
            });
            assertThat(opens).succeedsWithin(HANG_LIMIT);
            assertThat(stuckWriter.closeCount.get())
                    .isZero();
        } finally {
            stuckWriter.release.countDown();
        }

        waitFor(() -> stuckWriter.closeCount.get() == 1);
    }

    @Test
    void testReopenWhileEarlierWriterStuckInFlushFailsFast() {
        indexWriterConfig = config(StroomDuration.ofMillis(200), StroomDuration.ofMillis(200));
        writerFactory = BlockingWriter::new;
        final BlockingWriter stuckWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);

        try {
            assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
            waitFor(() -> stuckWriter.flushCount.get() == 1);
            indexShardWriterCache.close(stuckWriter);

            // The caller is told at once, so it can move on to another shard, rather than hang.
            final CompletableFuture<IndexShardWriter> reopen = CompletableFuture.supplyAsync(() ->
                    indexShardWriterCache.getOrOpenWriter(1));
            assertThat(reopen).failsWithin(HANG_LIMIT)
                    .withThrowableOfType(ExecutionException.class)
                    .withCauseInstanceOf(IndexException.class);
        } finally {
            stuckWriter.release.countDown();
        }

        // Once the flush ends the earlier writer closes, and the shard opens again.
        waitFor(() -> stuckWriter.closeCount.get() == 1);
        waitFor(() -> !isFlushing(stuckWriter));
        writerFactory = CountingWriter::new;
        assertThat(indexShardWriterCache.getOrOpenWriter(1))
                .isNotSameAs(stuckWriter);
    }

    @Test
    void testShutdownGivesUpOnStuckClose() {
        // Before #6226 shutdown waited forever for every writer to close.
        indexWriterConfig = config(StroomDuration.ofMillis(200), StroomDuration.ofMillis(200));
        writerFactory = indexShardId -> indexShardId == 1
                ? new BlockingWriter(indexShardId)
                : new CountingWriter(indexShardId);
        final BlockingWriter stuckWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);
        indexShardWriterCache.getOrOpenWriter(2);

        try {
            assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
            waitFor(() -> stuckWriter.flushCount.get() == 1);

            assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);

            // The other shard still closed.
            waitFor(() -> openedWriter(2, 0).closeCount.get() == 1);
        } finally {
            stuckWriter.release.countDown();
        }
    }

    @Test
    void testShutdownWaitsWithoutLimitWhenZero() {
        indexWriterConfig = config(StroomDuration.ofMillis(200), StroomDuration.ZERO);
        writerFactory = BlockingWriter::new;
        final BlockingWriter slowWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);

        final CompletableFuture<Void> shutdown;
        try {
            assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
            waitFor(() -> slowWriter.flushCount.get() == 1);

            shutdown = shutdownAsync();
            assertThat(shutdown).failsWithin(Duration.ofMillis(300));
        } finally {
            slowWriter.release.countDown();
        }

        assertThat(shutdown).succeedsWithin(HANG_LIMIT);
        assertThat(slowWriter.closeCount.get())
                .isEqualTo(1);
    }

    @Test
    void testReopenWhileEarlierWriterStuckInDirectFlushFailsFast() {
        // A flush started by flush(id), as the UI's flush action does, is not one flushAll() knows about.
        // Reopening must still not wait on it, as that would happen inside the cache's map lock.
        writerFactory = BlockingWriter::new;
        final BlockingWriter stuckWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);
        final CompletableFuture<Void> directFlush = CompletableFuture.runAsync(() ->
                indexShardWriterCache.flush(1));

        try {
            waitFor(() -> stuckWriter.flushCount.get() == 1);
            // The close task now holds the shard's lock while it waits for the stuck flush.
            indexShardWriterCache.close(stuckWriter);

            final CompletableFuture<IndexShardWriter> reopen = CompletableFuture.supplyAsync(() ->
                    indexShardWriterCache.getOrOpenWriter(1));
            assertThat(reopen).failsWithin(HANG_LIMIT)
                    .withThrowableOfType(ExecutionException.class)
                    .withCauseInstanceOf(IndexShardBusyException.class);
        } finally {
            stuckWriter.release.countDown();
        }

        assertThat(directFlush).succeedsWithin(HANG_LIMIT);
        waitFor(() -> stuckWriter.closeCount.get() == 1);
    }

    @Test
    void testReopenBeforeEvictionCloseRunsReportsBusyThenOpens() {
        final IndexShardWriter first = indexShardWriterCache.getOrOpenWriter(1);
        // The cache drops the entry, but its close has not been called yet.
        writers.remove(1L);

        // Opening again can't wait for the earlier writer to close, so it reports the shard busy, and makes
        // sure that writer is being closed.
        assertThatThrownBy(() -> indexShardWriterCache.getOrOpenWriter(1))
                .isInstanceOf(IndexShardBusyException.class);
        waitFor(() -> openedWriter(1, 0).closeCount.get() == 1);
        waitFor(() -> pendingTasks.get() == 0);

        final IndexShardWriter second = indexShardWriterCache.getOrOpenWriter(1);
        assertThat(second)
                .isNotSameAs(first);

        // The late close for the first writer must not close the second one, or the first one again.
        removalListener.accept(1L, first);
        waitFor(() -> pendingTasks.get() == 0);
        assertThat(openedWriter(1, 0).closeCount.get())
                .isEqualTo(1);
        assertThat(openedWriter(1, 1).closeCount.get())
                .isZero();

        assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);
        assertThat(openedWriter(1, 1).closeCount.get())
                .isEqualTo(1);
    }

    @Test
    void testFlushAll_flushesWriterDroppedByCacheRebuild() {
        // A cache rebuild, after its config changes, swaps in a new cache without closing the old one's
        // writers. Before #6226 flushAll() only flushed the cache's keys, so those writers were never committed.
        final IndexShardWriter writer = indexShardWriterCache.getOrOpenWriter(1);
        dropCacheWithoutClosing();

        assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);

        assertThat(openedWriter(1, 0).flushCount.get())
                .isEqualTo(1);
        assertThat(writer)
                .isSameAs(openedWriter(1, 0));
    }

    @Test
    void testFlushAll_doesNotFlushWriterBeingClosed() {
        // A writer being closed is committed by its close, so flushAll() leaves it alone.
        writerFactory = BlockingWriter::new;
        final BlockingWriter stuckWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);
        final CompletableFuture<Void> directFlush = CompletableFuture.runAsync(() ->
                indexShardWriterCache.flush(1));
        try {
            waitFor(() -> stuckWriter.flushCount.get() == 1);
            // The close is queued behind the stuck flush.
            indexShardWriterCache.close(stuckWriter);
            indexWriterConfig = configWithFlushTimeout(StroomDuration.ofMillis(200));

            assertThat(flushAllAsync()).succeedsWithin(HANG_LIMIT);
            // The flush job's flush of this shard ends without touching the writer. Had it called flush(),
            // it would still be blocked behind the stuck direct flush.
            waitFor(() -> !isFlushing(stuckWriter));
            assertThat(stuckWriter.flushCount.get())
                    .isEqualTo(1);
        } finally {
            stuckWriter.release.countDown();
        }

        assertThat(directFlush).succeedsWithin(HANG_LIMIT);
        waitFor(() -> stuckWriter.closeCount.get() == 1);
    }

    @Test
    void testCloseOfStaleWriterLeavesNewerWriterOpen() {
        // Before #6226 closing a writer invalidated whatever the cache held for its shard, so a caller holding
        // an old writer evicted and closed the newer one.
        final IndexShardWriter first = indexShardWriterCache.getOrOpenWriter(1);
        assertThat(indexShardWriterCache.close(first))
                .isTrue();
        waitFor(() -> openedWriter(1, 0).closeCount.get() == 1);
        waitFor(() -> pendingTasks.get() == 0);
        final IndexShardWriter second = indexShardWriterCache.getOrOpenWriter(1);

        assertThat(indexShardWriterCache.close(first))
                .isFalse();
        waitFor(() -> pendingTasks.get() == 0);

        assertThat(openedWriter(1, 1).closeCount.get())
                .isZero();
        assertThat(indexShardWriterCache.getIfPresent(1))
                .containsSame(second);
    }

    @Test
    void testOpenRunsOutsideCacheLoad() {
        // Before #6226 the writer was opened inside the cache's load, which holds a lock that other shards
        // share, so a slow open blocked them.
        final IndexShardWriter writer = indexShardWriterCache.getOrOpenWriter(1);

        Mockito.verify(cache, Mockito.never()).get(anyLong(), any());
        assertThat(indexShardWriterCache.getIfPresent(1))
                .containsSame(writer);
        assertThat(indexShardWriterCache.getOrOpenWriter(1))
                .isSameAs(writer);
    }

    @Test
    void testShardOpeningElsewhereIsBusy() throws InterruptedException {
        // A second open of a shard that another thread is opening doesn't wait for it.
        final CountDownLatch opening = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        writerFactory = indexShardId -> {
            opening.countDown();
            try {
                release.await();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new CountingWriter(indexShardId);
        };
        final CompletableFuture<IndexShardWriter> firstOpen = CompletableFuture.supplyAsync(() ->
                indexShardWriterCache.getOrOpenWriter(1));
        try {
            assertThat(opening.await(HANG_LIMIT.toMillis(), TimeUnit.MILLISECONDS))
                    .isTrue();
            assertThatThrownBy(() -> indexShardWriterCache.getOrOpenWriter(1))
                    .isInstanceOf(IndexShardBusyException.class);
        } finally {
            release.countDown();
        }
        assertThat(firstOpen).succeedsWithin(HANG_LIMIT);
    }

    @Test
    void testCloseOfWriterWhoseCloseHasStartedIsStale() {
        // A writer whose close has already started is on its way out, so a failure on it must not drop its
        // healthy shard.
        writerFactory = BlockingWriter::new;
        final BlockingWriter stuckWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);
        final CompletableFuture<Void> directFlush = CompletableFuture.runAsync(() ->
                indexShardWriterCache.flush(1));
        try {
            waitFor(() -> stuckWriter.flushCount.get() == 1);
            // The first close is for the shard's open writer, and its close then waits behind the flush.
            assertThat(indexShardWriterCache.close(stuckWriter))
                    .isTrue();
            assertThat(indexShardWriterCache.close(stuckWriter))
                    .isFalse();
        } finally {
            stuckWriter.release.countDown();
        }
        assertThat(directFlush).succeedsWithin(HANG_LIMIT);
        waitFor(() -> stuckWriter.closeCount.get() == 1);
    }

    @Test
    void testCloseRemovesOnlyItsOwnWriterWithoutComputing() {
        // compute() counts as a write to the entry it leaves, which would reset a newer writer's expiry.
        final IndexShardWriter writer = indexShardWriterCache.getOrOpenWriter(1);

        indexShardWriterCache.close(writer);

        Mockito.verify(cache, Mockito.never()).compute(anyLong(), any());
        Mockito.verify(cache).remove(1L, writer);
    }

    @Test
    void testCloseOfWriterDroppedByCacheRebuildReportsCurrent() {
        // A writer a cache rebuild left behind is still the shard's open writer, so a failure on it must drop
        // the shard, rather than be taken as a stale writer.
        final IndexShardWriter writer = indexShardWriterCache.getOrOpenWriter(1);
        dropCacheWithoutClosing();

        assertThat(indexShardWriterCache.close(writer))
                .isTrue();
        waitFor(() -> openedWriter(1, 0).closeCount.get() == 1);
    }

    @Test
    void testSweepClosesWriterDroppedByCacheRebuild() {
        // Before #6226 a writer dropped by a cache rebuild stayed open until shutdown.
        indexShardWriterCache.getOrOpenWriter(1);
        dropCacheWithoutClosing();

        // A writer is briefly outside the cache while it opens, so the first sweep only notes it.
        indexShardWriterCache.sweep();
        waitFor(() -> pendingTasks.get() == 0);
        assertThat(openedWriter(1, 0).closeCount.get())
                .isZero();

        indexShardWriterCache.sweep();
        waitFor(() -> openedWriter(1, 0).closeCount.get() == 1);
        waitFor(() -> !indexShardWriterCache.isOpen(1));
    }

    @Test
    void testSweepLeavesWritersInCacheOpen() {
        indexShardWriterCache.getOrOpenWriter(1);
        Mockito.clearInvocations(cache);

        indexShardWriterCache.sweep();
        indexShardWriterCache.sweep();
        waitFor(() -> pendingTasks.get() == 0);

        // Looking a writer up counts as a use, which would stop idle writers ever expiring.
        Mockito.verify(cache, Mockito.never()).getIfPresent(anyLong());
        Mockito.verify(cache, Mockito.never()).get(anyLong());
        Mockito.verify(cache, Mockito.never()).get(anyLong(), any());

        assertThat(openedWriter(1, 0).closeCount.get())
                .isZero();
        assertThat(indexShardWriterCache.isOpen(1))
                .isTrue();
    }

    @Test
    void testDeleteClosesWriterDroppedByCacheRebuild() {
        // Before #6226 delete() only reached writers in the cache, so a dropped writer stayed open on a
        // deleted shard, and the flush job kept committing into it.
        indexShardWriterCache.getOrOpenWriter(1);
        dropCacheWithoutClosing();

        indexShardWriterCache.delete(1);

        waitFor(() -> openedWriter(1, 0).closeCount.get() == 1);
        waitFor(() -> !indexShardWriterCache.isOpen(1));
    }

    @Test
    void testIsOpenWhileWriterStillClosing() {
        // Shard files must not be deleted from disk while a writer that has left the cache is closing.
        writerFactory = BlockingWriter::new;
        final BlockingWriter stuckWriter = (BlockingWriter) indexShardWriterCache.getOrOpenWriter(1);
        final CompletableFuture<Void> directFlush = CompletableFuture.runAsync(() ->
                indexShardWriterCache.flush(1));
        try {
            waitFor(() -> stuckWriter.flushCount.get() == 1);
            indexShardWriterCache.close(stuckWriter);

            assertThat(indexShardWriterCache.getIfPresent(1))
                    .isEmpty();
            assertThat(indexShardWriterCache.isOpen(1))
                    .isTrue();
        } finally {
            stuckWriter.release.countDown();
        }

        assertThat(directFlush).succeedsWithin(HANG_LIMIT);
        waitFor(() -> !indexShardWriterCache.isOpen(1));
    }

    @Test
    void testShardResetRunsWithoutInterrupt() {
        // The Lucene writers set the interrupt flag again once they have closed. Before #6226 the shard's
        // status reset then ran with it set, and could fail, leaving the shard CLOSING.
        final AtomicBoolean interruptedDuringReset = new AtomicBoolean(false);
        final CountDownLatch reset = new CountDownLatch(1);
        doAnswer(invocation -> {
            interruptedDuringReset.set(Thread.currentThread().isInterrupted());
            reset.countDown();
            return null;
        }).when(indexShardDao).reset(anyLong());
        writerFactory = indexShardId -> new CountingWriter(indexShardId) {
            @Override
            public synchronized void close() {
                super.close();
                Thread.currentThread().interrupt();
            }
        };
        final IndexShardWriter writer = indexShardWriterCache.getOrOpenWriter(1);

        indexShardWriterCache.close(writer);

        waitFor(() -> reset.getCount() == 0);
        assertThat(interruptedDuringReset.get())
                .isFalse();
    }

    @Test
    void testShutdownClosesWriterDroppedByCacheRebuild() {
        // Before #6226 clearing the cache at shutdown didn't reach writers dropped by a cache rebuild, so
        // shutdown waited for them forever.
        indexWriterConfig = config(StroomDuration.ofMillis(200), StroomDuration.ZERO);
        indexShardWriterCache.getOrOpenWriter(1);
        dropCacheWithoutClosing();

        assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);
        assertThat(openedWriter(1, 0).closeCount.get())
                .isEqualTo(1);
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

    private CompletableFuture<Void> shutdownAsync() {
        return CompletableFuture.runAsync(indexShardWriterCache::shutdown);
    }

    /// Stand in for a cache rebuild, which drops the old cache's entries without telling the removal listener.
    private void dropCacheWithoutClosing() {
        writers.clear();
    }

    private void evict(final long indexShardId) {
        final IndexShardWriter removed = writers.remove(indexShardId);
        if (removed != null) {
            removalListener.accept(indexShardId, removed);
        }
    }

    private CountingWriter openedWriter(final long indexShardId, final int index) {
        return openedWriters.get(indexShardId).get(index);
    }

    private void addWriters(final CountingWriter... indexShardWriters) {
        // Open them through the cache, as flushAll() works on the writers the cache has opened.
        final Map<Long, CountingWriter> writersById = new ConcurrentHashMap<>();
        for (final CountingWriter indexShardWriter : indexShardWriters) {
            writersById.put(indexShardWriter.getIndexShardId(), indexShardWriter);
        }
        writerFactory = writersById::get;
        for (final CountingWriter indexShardWriter : indexShardWriters) {
            indexShardWriterCache.getOrOpenWriter(indexShardWriter.getIndexShardId());
        }
        writerFactory = CountingWriter::new;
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
                flushTimeout,
                shutdownTimeout,
                null);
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
