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

import stroom.index.impl.ShardSlot.Operation;
import stroom.index.impl.ShardSlot.State;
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
import stroom.task.api.SimpleTaskContextFactory;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.io.PathCreator;
import stroom.util.io.SimplePathCreator;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import com.codahale.metrics.health.HealthCheck;
import jakarta.inject.Provider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;

import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;

// A hang fails its test rather than the whole run.
@Timeout(60)
class TestIndexShardWriterCacheImpl {

    // Writers are only closed for the open-writer limit once they have had no writes for this long (D5).
    private static final long IDLE_FLUSH_MS = new IndexWriterConfig().getIdleFlush().toMillis();

    private static final long SHARD = 1;
    private static final String INSTANCE_ID = "instance";
    // Long enough that a hang fails the test rather than passing by luck.
    private static final Duration HANG_LIMIT = Duration.ofSeconds(10);

    @Mock
    private IndexShardDao indexShardDao;
    @Mock
    private LuceneIndexDocCache luceneIndexDocCache;
    @Mock
    private LuceneProvider luceneProvider;
    // Starts each slot operation; at once on the caller's thread unless a test says otherwise.
    private Executor executor = Runnable::run;
    @Mock
    private IndexShardWriter firstWriter;
    @Mock
    private IndexShardWriter secondWriter;
    @Mock
    private IndexShardLeases indexShardLeases;
    @Mock
    private IndexShardCommitRecorder commitRecorder;

    private final AtomicLong clockMs = new AtomicLong(1_000_000);
    private PathCreator pathCreator;
    private IndexShardWriterCacheImpl writerCache;

    @BeforeEach
    void setUp(@TempDir final Path tempDir) throws Exception {
        MockitoAnnotations.openMocks(this).close();
        pathCreator = new SimplePathCreator(() -> tempDir, () -> tempDir);

        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.SHARED)));
        Mockito.when(indexShardDao.setStatus(anyLong(), any())).thenReturn(true);
        Mockito.when(indexShardDao.markOpen(anyLong(), any(), any())).thenReturn(true);
        Mockito.when(indexShardDao.closeWriter(anyLong(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(Optional.of(Set.of()));
        Mockito.when(luceneIndexDocCache.get(any())).thenReturn(LuceneIndexDoc
                .builder()
                .uuid("index")
                .name("index")
                .build());
        Mockito.when(luceneProvider.getLuceneVersion()).thenReturn(LuceneVersionUtil.CURRENT_LUCENE_VERSION);
        Mockito.when(firstWriter.getIndexShardId()).thenReturn(SHARD);
        Mockito.when(secondWriter.getIndexShardId()).thenReturn(SHARD);
        Mockito.when(indexShardLeases.claim(anyLong())).thenReturn(true);
        Mockito.when(indexShardLeases.claimForPrune(anyLong())).thenReturn(true);
        Mockito.when(indexShardLeases.leaseCheck(anyLong())).thenReturn(() -> true);
        Mockito.when(indexShardLeases.getInstanceId()).thenReturn(INSTANCE_ID);
        // Work queued in the background runs at once.
        executor = (Runnable::run);

        writerCache = createWriterCache(IndexWriterConfig::new, clockMs::get);
    }

    private IndexShardWriterCacheImpl createWriterCache(final Provider<IndexWriterConfig> config,
                                                        final LongSupplier clock) {
        final LuceneProviderFactory luceneProviderFactory = new LuceneProviderFactory(Set.of(luceneProvider));
        final IndexShardWriterCacheImpl cache = new IndexShardWriterCacheImpl(
                new MockNodeInfo(),
                config,
                luceneIndexDocCache,
                indexShardDao,
                executor,
                new SimpleTaskContextFactory(),
                MockSecurityContext.getInstance(),
                pathCreator,
                () -> luceneProviderFactory,
                indexShardLeases,
                commitRecorder,
                clock);
        // So that records the database fails are soon tried again.
        cache.setRecordWaits(Duration.ofMillis(1), Duration.ofMillis(5));
        return cache;
    }

    @Test
    void testPurgeInOneRun_closedShard_openedPurgedAndClosedAgain() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        final List<IndexShardWriter> purgedIn = new ArrayList<>();

        assertThat(writerCache.purgeInOneRun(SHARD, purgedIn::add, HANG_LIMIT)).isTrue();

        // The use retried once its open had ended, then the close offered after it committed the purge and gave
        // up the lease.
        assertThat(purgedIn).containsExactly(firstWriter);
        Mockito.verify(firstWriter).close();
        assertThat(writerCache.getState(SHARD)).isEqualTo(State.CLOSED);
    }

    @Test
    void testPurgeInOneRun_writtenToMeanwhile_leftOpen() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);

        assertThat(writerCache.purgeInOneRun(SHARD, writer -> {
            clockMs.addAndGet(1_000);
            writerCache.withWriter(SHARD, Function.identity());
        }, HANG_LIMIT)).isTrue();

        Mockito.verify(firstWriter, Mockito.never()).close();
        assertThat(writerCache.getState(SHARD)).isEqualTo(State.OPEN);
    }

    @Test
    void testPurgeInOneRun_purgeFails_writerOpenedForItIsStillOfferedAClose() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);

        assertThatThrownBy(() -> writerCache.purgeInOneRun(SHARD, writer -> {
            throw new RuntimeException("database unreachable");
        }, HANG_LIMIT)).hasMessage("database unreachable");

        // Not left holding the shard's lease until the idle close.
        Mockito.verify(firstWriter).close();
        assertThat(writerCache.getState(SHARD)).isEqualTo(State.CLOSED);
    }

    @Test
    void testPurgeInOneRun_staysBusy_givesUp() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new ShardBusyException("held by another node"));

        assertThat(writerCache.purgeInOneRun(SHARD, writer -> {
            throw new AssertionError("Not purged");
        }, Duration.ofMillis(300))).isFalse();
    }

    @Test
    void testFlush_flushFails_saysItWasNotCommitted() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        open(writerCache, SHARD);
        Mockito.when(firstWriter.isLastFlushFailed()).thenReturn(true);

        // So that the purges are known to be still waiting.
        assertThat(writerCache.flush(SHARD)).isFalse();
    }

    @Test
    void testSearch_writerOnlyWhileOpen_notAUse_soAnIdleCloseGoesAhead() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        assertThat(writerCache.getIfPresent(SHARD)).isEmpty();
        open(writerCache, SHARD);
        final long lastUsedMs = writerCache.getSlot(SHARD).getLastUsedMs();
        clockMs.addAndGet(5_000);

        assertThat(writerCache.getIfPresent(SHARD)).contains(firstWriter);

        // The search holds no use, so an idle close doesn't wait for it, and the search keeps its reader.
        assertThat(writerCache.getSlot(SHARD).getLastUsedMs()).isEqualTo(lastUsedMs);
        assertThat(writerCache.getSlot(SHARD).offerClose(lastUsedMs)).succeedsWithin(HANG_LIMIT);
        Mockito.verify(firstWriter).close();
        assertThat(writerCache.getIfPresent(SHARD)).isEmpty();
    }

    @Test
    void testReopenFails_oldWriterIsOnlyClosedOnce() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenReturn(firstWriter)
                .thenThrow(new RuntimeException("no volume"))
                .thenReturn(secondWriter);
        assertThat(open(writerCache, SHARD)).isSameAs(firstWriter);
        writerCache.closeIfCurrent(firstWriter);

        assertThatThrownBy(() -> open(writerCache, SHARD)).hasMessage("no volume");
        clockMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());
        assertThat(open(writerCache, SHARD)).isSameAs(secondWriter);

        Mockito.verify(firstWriter, Mockito.times(1)).close();
        Mockito.verify(secondWriter, Mockito.never()).close();
    }

    @Test
    void testReopenFails_shardCanStillBePruned() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenReturn(firstWriter)
                .thenThrow(new RuntimeException("no volume"))
                .thenReturn(secondWriter);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));
        open(writerCache, SHARD);
        writerCache.closeIfCurrent(firstWriter);
        assertThatThrownBy(() -> open(writerCache, SHARD)).hasMessage("no volume");

        writerCache.sweep();

        Mockito.verify(secondWriter).pruneReplacedCommits();
        Mockito.verify(secondWriter).close();
        // Only while this process still holds the lease it pruned under.
        Mockito.verify(indexShardDao).clearPruneCommitsTime(SHARD, INSTANCE_ID);
    }

    @Test
    void testPrune_failureIsTriedAgainLater() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));
        Mockito.doThrow(new RuntimeException("cannot delete")).when(firstWriter).pruneReplacedCommits();

        writerCache.sweep();

        Mockito.verify(firstWriter).close();
        Mockito.verify(indexShardDao, Mockito.never()).clearPruneCommitsTime(anyLong(), any());
        Mockito.verify(indexShardLeases).release(SHARD, getRetentionMs());
    }

    @Test
    void testPrune_claimFailsWithItsAnswerLost_claimIsUndone() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));
        // E.g. the connection was lost after the claim was made.
        Mockito.when(indexShardLeases.claimForPrune(SHARD)).thenThrow(new RuntimeException("connection lost"));

        writerCache.sweep();

        Mockito.verify(firstWriter, Mockito.never()).pruneReplacedCommits();
        // Given up, without a delay, so that the prune time is kept for the next sweep.
        Mockito.verify(indexShardLeases).release(SHARD, null);
    }

    @Test
    void testPrune_leaseCheckedFromTheStartOfTheWritersOpen() {
        final BooleanSupplier leaseCheck = () -> true;
        Mockito.when(indexShardLeases.leaseCheck(SHARD)).thenReturn(leaseCheck);
        final List<BooleanSupplier> checksAtCreation = new ArrayList<>();
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenAnswer(invocation -> {
            checksAtCreation.add(invocation.<FileCalls>getArgument(2).getLeaseHeld());
            return firstWriter;
        });
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));

        writerCache.sweep();

        assertThat(checksAtCreation).containsExactly(leaseCheck);
    }

    @Test
    void testOpen_leaseCheckedFromTheStartOfTheWritersOpen_andRowMarkedOpenOnlyUnderTheLease() {
        final BooleanSupplier leaseCheck = () -> true;
        Mockito.when(indexShardLeases.leaseCheck(SHARD)).thenReturn(leaseCheck);
        final List<BooleanSupplier> checksAtCreation = new ArrayList<>();
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenAnswer(invocation -> {
            checksAtCreation.add(invocation.<FileCalls>getArgument(2).getLeaseHeld());
            return firstWriter;
        });

        open(writerCache, SHARD);

        // Lucene deletes files it finds in no commit as it opens, which another node's writer may have written.
        assertThat(checksAtCreation).containsExactly(leaseCheck);
        Mockito.verify(indexShardDao).markOpen(eq(SHARD), any(), eq(INSTANCE_ID));
    }

    @Test
    void testOpen_localShard_rowMarkedOpenOnlyWithNoLease() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.LOCAL)));
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);

        open(writerCache, SHARD);

        Mockito.verify(indexShardDao).markOpen(eq(SHARD), any(), isNull());
    }

    @Test
    void testOpen_lostLeaseBeforeTheRowIsMarkedOpen_openUndone() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        // Another node took the shard while the open was slow.
        Mockito.when(indexShardDao.markOpen(anyLong(), any(), any())).thenReturn(false);

        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardBrokenException.class);

        Mockito.verify(firstWriter).close();
    }

    @Test
    void testOpen_errorAsTheLimitIsKept_writerStillGivenToItsSlot() {
        final AtomicBoolean failLimit = new AtomicBoolean();
        final IndexWriterConfig config = Mockito.spy(new IndexWriterConfig());
        Mockito.doAnswer(invocation -> {
            if (failLimit.getAndSet(false)) {
                throw new StackOverflowError("for the test");
            }
            return invocation.callRealMethod();
        }).when(config).getMaxOpenWriters();
        final IndexShardWriterCacheImpl writerCache = createWriterCache(() -> config, clockMs::get);
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenAnswer(invocation -> {
            failLimit.set(true);
            return firstWriter;
        });

        assertThat(open(writerCache, SHARD)).isSameAs(firstWriter);

        // Open, in its slot, which alone can close it, rather than lost open.
        assertThat(writerCache.getSlot(SHARD).getState()).isEqualTo(State.OPEN);
        Mockito.verify(firstWriter, Mockito.never()).close();
        writerCache.getSlot(SHARD).requestClose();
        waitFor(() -> writerCache.getSlot(SHARD).getState() == State.CLOSED);
        Mockito.verify(firstWriter).close();
    }

    @Test
    void testSweep_dropsAnOpenWaitingForAPermitThatNoUseHasAskedForSince() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        final Permits writerPermits = writerCache.getWriterPermits();
        final int capacity = writerPermits.getCapacity();
        for (int i = 0; i < capacity; i++) {
            assertThat(writerPermits.acquireOrWait(() -> {
            })).isTrue();
        }
        assertThatThrownBy(() -> writerCache.withWriter(SHARD, Function.identity()))
                .isInstanceOf(ShardBusyException.class);
        final ShardSlot slot = writerCache.getSlot(SHARD);
        assertThat(slot.isOpenAwaitingPermit()).isTrue();

        writerCache.sweep();
        assertThat(slot.isOpenAwaitingPermit()).isTrue();
        clockMs.addAndGet(ActiveShards.DEFAULT_BUSY_SHARD_WAIT.toMillis() + 1);
        writerCache.sweep();

        // Nothing is opened, so no writer is closed for it, and no lease held.
        assertThat(slot.isOpenAwaitingPermit()).isFalse();
        for (int i = 0; i < capacity; i++) {
            writerPermits.release();
        }
        waitFor(() -> writerPermits.getFree() == capacity);
        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt(), any());
    }

    @Test
    void testPrune_claimsALeaseThatLeavesTheShardClosed_notAnOpensLease() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));

        writerCache.sweep();

        Mockito.verify(indexShardLeases).claimForPrune(SHARD);
        Mockito.verify(indexShardLeases, Mockito.never()).claim(anyLong());
        // The query is for this node, so that nodes try the shards in orders of their own.
        Mockito.verify(indexShardDao).findShardsWithCommitsToPrune(eq(new MockNodeInfo().getThisNodeName()),
                anyInt());
        Mockito.verify(firstWriter).pruneReplacedCommits();
        Mockito.verify(indexShardLeases).release(SHARD, null);
    }

    @Test
    void testPrune_queryFails_sweepGoesOn() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        open(writerCache, SHARD);
        clockMs.addAndGet(new IndexWriterConfig().getIdleClose().toMillis());
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenThrow(new RuntimeException("database unreachable"));

        writerCache.sweep();

        Mockito.verify(firstWriter).close();
    }

    @Test
    void testPrune_poolRefusesIt_runsHereWithoutStartingTheNext() {
        executor = (runnable -> {
            throw new RejectedExecutionException("full");
        });
        final IndexShardWriterCacheImpl cache = createWriterCache(IndexWriterConfig::new, clockMs::get);
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(1, VolumeType.SHARED), createShard(2, VolumeType.SHARED)))
                .thenReturn(List.of(createShard(2, VolumeType.SHARED)));

        cache.sweep();

        // The rest of the volume's prunes would otherwise each nest in the last, all on the sweep's thread.
        Mockito.verify(indexShardLeases).claimForPrune(1);
        Mockito.verify(indexShardLeases, Mockito.never()).claimForPrune(2);
        // The next sweep goes on with them.
        cache.sweep();
        Mockito.verify(indexShardLeases).claimForPrune(2);
    }

    @Test
    void testPrune_noThreadCouldBeMade_volumeIsPrunedAgainByTheNextSweep() {
        final AtomicBoolean fail = new AtomicBoolean(true);
        executor = (runnable -> {
            if (fail.getAndSet(false)) {
                throw new OutOfMemoryError("unable to create native thread");
            }
            runnable.run();
        });
        final IndexShardWriterCacheImpl cache = createWriterCache(IndexWriterConfig::new, clockMs::get);
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(1, VolumeType.SHARED)))
                .thenReturn(List.of(createShard(2, VolumeType.SHARED)));

        // Runs on the sweep's thread instead, and starts no more of the volume's prunes on it.
        cache.sweep();
        Mockito.verify(indexShardLeases).claimForPrune(1);
        Mockito.verify(indexShardLeases, Mockito.never()).claimForPrune(2);
        cache.sweep();

        // The volume was not left marked as pruning.
        Mockito.verify(indexShardLeases).claimForPrune(2);
    }

    @Test
    void testHealth_sweepNotRunForLongerThanMaxCommitAge_withAWriterOpen_reportedButHealthy() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        open(writerCache, 1);
        assertThat(writerCache.getHealth().getMessage()).isNull();

        // E.g. its job is disabled.
        clockMs.addAndGet(new IndexWriterConfig().getMaxCommitAge().toMillis() + 1);

        // Reported, but healthy, as a probe that restarts the node for it would not make the job run.
        final HealthCheck.Result health = writerCache.getHealth();
        assertThat(health.isHealthy()).isTrue();
        assertThat(health.getMessage()).contains("Index Writer Cache Sweep");
        writerCache.sweep();
        assertThat(writerCache.getHealth().getMessage()).isNull();
    }

    @Test
    void testLateSweep_withAWriterOpen_warnsNamingTheLimit() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        open(writerCache, 1);
        final IndexWriterConfig config = new IndexWriterConfig();
        final Duration maxCommitAge = config.getMaxCommitAge().getDuration();

        assertThat(writerCache.describeLateSweep(maxCommitAge, config)).isEmpty();
        assertThat(writerCache.describeLateSweep(maxCommitAge.plusSeconds(1), config))
                .hasValueSatisfying(warning -> assertThat(warning)
                        .contains("Index Writer Cache Sweep", "longer than " + maxCommitAge));
    }

    @Test
    void testLateSweep_maxCommitAgeShorterThanTwoRuns_warnsOnlyPastTwoRuns() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        open(writerCache, 1);
        final IndexWriterConfig config = config(null, null, null, null, StroomDuration.ofSeconds(30), null);

        // One run of a job a little late is not late.
        assertThat(writerCache.describeLateSweep(Duration.ofSeconds(90), config)).isEmpty();
        assertThat(writerCache.describeLateSweep(Duration.ofMinutes(3), config))
                .hasValueSatisfying(warning -> assertThat(warning).contains("longer than PT2M"));
    }

    @Test
    void testLateSweep_withNoWriterOpen_noWarning() {
        // E.g. a node that doesn't index, with the job disabled.
        assertThat(writerCache.describeLateSweep(Duration.ofDays(1), new IndexWriterConfig())).isEmpty();
    }

    @Test
    void testHealth_sweepNotRun_withNoWriterOpen_isHealthy() {
        // E.g. a node that doesn't index, with the job disabled.
        clockMs.addAndGet(Duration.ofDays(1).toMillis());

        assertThat(writerCache.getHealth().isHealthy()).isTrue();
    }

    @Test
    void testOperationThreads_areDaemons_soAHungOneCantKeepTheJvmFromExiting() throws Exception {
        final CompletableFuture<Boolean> daemon = new CompletableFuture<>();

        IndexShardWriterCacheImpl.startDaemonThread(() -> daemon.complete(Thread.currentThread().isDaemon()));

        assertThat(daemon.get(10, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void testPrune_afterShutdown_noneStarted() {
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));
        writerCache.shutdown();

        writerCache.sweep();

        Mockito.verify(indexShardDao, Mockito.never()).findShardsWithCommitsToPrune(any(), anyInt());
        Mockito.verify(indexShardLeases, Mockito.never()).claimForPrune(anyLong());
    }

    @Test
    void testPrune_shardThatCanNoLongerBeClaimedIsLeftAlone() {
        // Another node has opened it, or it has been deleted, since it was found.
        Mockito.when(indexShardLeases.claimForPrune(SHARD)).thenReturn(false);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));

        writerCache.sweep();

        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt(), any());
        Mockito.verify(indexShardLeases, Mockito.never()).release(anyLong(), any());
    }

    @Test
    void testPrune_shardOpenHere_isLeftToItsWriter() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        open(writerCache, SHARD);
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)));
        Mockito.clearInvocations(indexShardLeases, luceneProvider);

        writerCache.sweep();

        Mockito.verify(indexShardLeases, Mockito.never()).claimForPrune(anyLong());
        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt(), any());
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
        // Also the leases of the shards it was pruning, and of those it had open that were deleted meanwhile.
        Mockito.verify(indexShardDao).clearLeasesOfClosedShardsAfterRestart(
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

        assertThatThrownBy(() -> open(writerCache, SHARD)).hasMessageContaining("is only read");

        // Not claimed, opened or marked as opening.
        Mockito.verify(indexShardLeases, Mockito.never()).claim(anyLong());
        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt(), any());
    }

    @Test
    void testOpen_corruptIndex_openedOnceMoreThenMarkedCorrupt() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new ShardCorruptException("checksum failed"));
        Mockito.when(indexShardDao.markCorrupt(anyLong(), any(), any())).thenReturn(true);

        // The first answers busy, as the shard is opened once more before it is marked.
        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardBusyException.class);
        Mockito.verify(indexShardDao, Mockito.never()).markCorrupt(anyLong(), any(), any());
        Mockito.verify(indexShardLeases).release(SHARD, null);

        clockMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());
        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardCorruptException.class);

        // Marked in the same update that gives up the lease, so no other node claims it meanwhile.
        Mockito.verify(indexShardDao).markCorrupt(SHARD, INSTANCE_ID, "checksum failed");
        Mockito.verify(indexShardLeases).forget(SHARD);
        Mockito.verify(indexShardLeases, Mockito.times(1)).release(anyLong(), any());
        // Not tried again for every document.
        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardCorruptException.class);
        Mockito.verify(luceneProvider, Mockito.times(2)).createIndexShardWriter(any(), anyInt(), any());
    }

    @Test
    void testOpen_corruptIndex_openedOnceMoreWithoutAUse() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new ShardCorruptException("checksum failed"));
        Mockito.when(indexShardDao.markCorrupt(anyLong(), any(), any())).thenReturn(true);
        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardBusyException.class);
        clockMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());

        // No document comes, but the slot asks for the second open itself, here at the sweep.
        writerCache.sweep();

        Mockito.verify(indexShardDao, Mockito.timeout(HANG_LIMIT.toMillis()))
                .markCorrupt(SHARD, INSTANCE_ID, "checksum failed");
        Mockito.verify(luceneProvider, Mockito.times(2)).createIndexShardWriter(any(), anyInt(), any());
    }

    @Test
    void testOpen_corruptOnlyAtTheFirstOpen_openedAndNotMarked() {
        // E.g. a read of a network volume that failed for a moment.
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new ShardCorruptException("checksum failed"))
                .thenReturn(firstWriter);

        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardBusyException.class);
        clockMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());
        assertThat(open(writerCache, SHARD)).isSameAs(firstWriter);

        Mockito.verify(indexShardDao, Mockito.never()).markCorrupt(anyLong(), any(), any());
        assertThat(writerCache.getState(SHARD)).isEqualTo(State.OPEN);
    }

    @Test
    void testOpen_anotherNodesLocalShard_refusedWithoutTouchingIt() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.LOCAL)
                .copy()
                .nodeName("another-node")
                .build()));

        // Only that node can reach its files. Failing here fails the task, so no shard is made for it.
        assertThatThrownBy(() -> open(writerCache, SHARD))
                .isInstanceOf(IndexException.class)
                .isNotInstanceOf(ShardBusyException.class)
                .isNotInstanceOf(ShardBrokenException.class)
                .hasMessageContaining("another-node");

        Mockito.verify(indexShardDao, Mockito.never()).setStatus(anyLong(), any());
        Mockito.verify(indexShardDao, Mockito.never()).reset(anyLong());
        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt(), any());
        assertThat(writerCache.getState(SHARD)).isEqualTo(State.CLOSED);
    }

    @Test
    void testOpen_thisNodesLocalShard_opened() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.LOCAL)
                .copy()
                .nodeName(new MockNodeInfo().getThisNodeName())
                .build()));
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);

        assertThat(open(writerCache, SHARD)).isSameAs(firstWriter);
    }

    @Test
    void testOpen_deletedShard_brokenNotANodeFailure() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.SHARED)
                .copy()
                .status(IndexShardStatus.DELETED)
                .build()));

        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardBrokenException.class);
        Mockito.verify(indexShardDao, Mockito.never()).markCorrupt(anyLong(), any(), any());
    }

    @Test
    void testOpen_localShardNotClosed_busy() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.LOCAL)
                .copy()
                .nodeName(new MockNodeInfo().getThisNodeName())
                .build()));
        Mockito.when(indexShardDao.setStatus(SHARD, IndexShardStatus.OPENING)).thenReturn(false);

        // E.g. still marked as open after a restart, which is waited for rather than replaced at once.
        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardBusyException.class);
    }

    @Test
    void testOpen_failureOutsideTheShard_notMarkedCorrupt() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new UncheckedIOException(new IOException("disk failing")));

        // An empty shard, so it leaves at fault, keeping its volume's failure as the cause.
        assertThatThrownBy(() -> open(writerCache, SHARD))
                .isInstanceOf(ShardVolumeFailedException.class)
                .hasCauseInstanceOf(UncheckedIOException.class);

        // E.g. a failing disk, which would otherwise mark every shard on it as corrupt.
        Mockito.verify(indexShardDao, Mockito.never()).markCorrupt(anyLong(), any(), any());
        Mockito.verify(indexShardLeases).release(SHARD, null);
        assertThat(writerCache.getState(SHARD)).isEqualTo(State.CLOSED);
    }

    @Test
    void testOpen_unknownLuceneVersion_brokenButNotMarkedCorrupt() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.SHARED)
                .copy()
                .indexVersion("99.0.1")
                .build()));

        // E.g. written by a newer node of a cluster being upgraded, which can still write to it.
        assertThatThrownBy(() -> open(writerCache, SHARD))
                .isInstanceOf(ShardBrokenException.class)
                .isNotInstanceOf(ShardCorruptException.class)
                .hasMessageContaining("99.0.1");

        Mockito.verify(indexShardDao, Mockito.never()).markCorrupt(anyLong(), any(), any());
        Mockito.verify(indexShardLeases, Mockito.never()).claim(anyLong());
        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt(), any());
    }

    @Test
    void testOpen_shardMarkedCorrupt_brokenWithoutBeingMarkedAgain() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.SHARED)
                .copy()
                .status(IndexShardStatus.CORRUPT)
                .build()));

        assertThatThrownBy(() -> open(writerCache, SHARD))
                .isInstanceOf(ShardBrokenException.class)
                .isNotInstanceOf(ShardCorruptException.class);

        Mockito.verify(indexShardDao, Mockito.never()).markCorrupt(anyLong(), any(), any());
        Mockito.verify(indexShardLeases, Mockito.never()).claim(anyLong());
    }

    @Test
    void testClose_writerFoundTheShardCorrupt_recordedAsCorrupt() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        Mockito.when(firstWriter.getWriterId()).thenReturn("writer");
        open(writerCache, SHARD);
        // E.g. Lucene found a segment corrupt as it merged.
        Mockito.when(firstWriter.getCorruptReason()).thenReturn("checksum failed");

        writerCache.closeIfCurrent(firstWriter);

        // The database keeps it from being opened again.
        Mockito.verify(indexShardDao).closeWriter(
                eq(SHARD), eq("writer"), eq(INSTANCE_ID), any(), anyBoolean(), eq("checksum failed"));
        assertThat(writerCache.getState(SHARD)).isEqualTo(State.CLOSED);
    }

    @Test
    void testPrune_shardOfAnOlderLuceneVersion_isNotOpenedButNoLongerLookedAt() {
        Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                .thenReturn(List.of(createShard(VolumeType.SHARED)
                        .copy()
                        .indexVersion(LuceneVersion.LUCENE_5_5_3.getDisplayValue())
                        .build()));

        writerCache.sweep();

        Mockito.verify(indexShardLeases, Mockito.never()).claimForPrune(anyLong());
        Mockito.verify(luceneProvider, Mockito.never()).createIndexShardWriter(any(), anyInt(), any());
        // Only while no process holds its lease.
        Mockito.verify(indexShardDao).clearPruneCommitsTime(SHARD, null);
    }

    @Test
    void testOpenNewShard_unusable_markedCorruptNotDeleted() {
        // NEW at first, then set back to closed by the first open's undo, still with no documents.
        Mockito.when(indexShardDao.fetch(anyLong()))
                .thenReturn(Optional.of(createShard(VolumeType.SHARED)
                        .copy()
                        .status(IndexShardStatus.NEW)
                        .documentCount(0)
                        .build()))
                .thenReturn(Optional.of(createShard(VolumeType.SHARED)
                        .copy()
                        .documentCount(0)
                        .build()));
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new ShardBrokenException("unreadable index"));
        Mockito.when(indexShardDao.markCorrupt(anyLong(), any(), any())).thenReturn(true);

        // A second look first, as for any shard found unusable.
        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardBusyException.class);
        Mockito.verify(indexShardLeases).release(SHARD, null);
        clockMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());
        assertThatThrownBy(() -> open(writerCache, SHARD)).hasMessage("unreadable index");

        // Kept, so that it counts towards the most shards the partition may have, rather than a new one being
        // made for every try.
        Mockito.verify(indexShardDao).markCorrupt(SHARD, INSTANCE_ID, "unreadable index");
        Mockito.verify(indexShardDao, Mockito.never()).logicalDelete(anyLong(), any());
    }

    @Test
    void testOpen_claimThrowsAfterItMayHaveLanded_undone() {
        Mockito.when(indexShardLeases.claim(SHARD)).thenThrow(new RuntimeException("connection lost"));

        assertThatThrownBy(() -> open(writerCache, SHARD)).hasMessage("connection lost");

        // Kept, a claim that landed would hold the shard from every node until this process stopped.
        Mockito.verify(indexShardLeases).release(SHARD, null);
    }

    @Test
    void testOpen_statusWriteThrowsAfterItMayHaveLanded_undone() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.LOCAL)));
        Mockito.when(indexShardDao.setStatus(SHARD, IndexShardStatus.OPENING))
                .thenThrow(new RuntimeException("connection lost"));

        assertThatThrownBy(() -> open(writerCache, SHARD)).hasMessage("connection lost");

        Mockito.verify(indexShardDao).reset(SHARD);
    }

    @Test
    void testOpenNewShard_volumeFails_leavesAtFaultAndKept() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.LOCAL)
                .copy()
                .status(IndexShardStatus.NEW)
                .build()));
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new IndexException("Unable to create directories for new index"));

        // A broken shard, so it leaves at fault and its volume is avoided, rather than fail every document of
        // its partition as a fault of this node.
        assertThatThrownBy(() -> open(writerCache, SHARD))
                .isInstanceOf(ShardVolumeFailedException.class)
                .hasMessageContaining("Unable to create directories");

        // Deleted, it would have another made for every try while the volume can't be written to.
        Mockito.verify(indexShardDao, Mockito.never()).logicalDelete(anyLong(), any());
        Mockito.verify(indexShardDao).reset(SHARD);
    }

    @Test
    void testOpenNewShard_volumeNotFound_leavesAtFaultAndIsNeverMarkedCorrupt() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new UncheckedIOException(new IOException("Volume path not found: volume")));
        Mockito.when(indexShardDao.markCorrupt(anyLong(), any(), any())).thenReturn(true);

        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardVolumeFailedException.class);
        clockMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());
        assertThatThrownBy(() -> open(writerCache, SHARD)).isInstanceOf(ShardVolumeFailedException.class);

        // The shard may be fine once its volume is back.
        Mockito.verify(indexShardDao, Mockito.never()).markCorrupt(anyLong(), any(), any());
    }

    @Test
    void testOpenNewShard_leaseLostAsItOpens_notTakenForAVolumeFailure() {
        // Lucene's lock refuses to change a file once the lease has gone, with a plain IOException.
        Mockito.when(indexShardLeases.leaseCheck(SHARD)).thenReturn(() -> false);
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new UncheckedIOException(new IOException("The lease on the index shard is no longer held")));

        // Its volume is fine, so it isn't avoided, nor the shard put out of use.
        assertThatThrownBy(() -> open(writerCache, SHARD))
                .isInstanceOf(UncheckedIOException.class)
                .isNotInstanceOf(ShardBrokenException.class);
        Mockito.verify(indexShardLeases).release(SHARD, null);
    }

    @Test
    void testOpenShardWithDocuments_volumeFails_failsAsAFaultOfThisNode() {
        Mockito.when(indexShardDao.fetch(anyLong())).thenReturn(Optional.of(createShard(VolumeType.LOCAL)
                .copy()
                .documentCount(10)
                .build()));
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any()))
                .thenThrow(new UncheckedIOException(new IOException("Input/output error")));

        // Kept, as its documents are only reached through it.
        assertThatThrownBy(() -> open(writerCache, SHARD))
                .isInstanceOf(UncheckedIOException.class)
                .isNotInstanceOf(ShardBrokenException.class);
        Mockito.verify(indexShardDao).reset(SHARD);
    }

    @Test
    void testDelete_shardAnotherNodeHoldsIsLeftOpenThere() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        open(writerCache, SHARD);
        Mockito.when(indexShardDao.logicalDelete(SHARD, INSTANCE_ID)).thenReturn(false);
        Mockito.when(indexShardDao.isLeased(SHARD)).thenReturn(true);

        // Reported as not deleted, so it isn't counted as if it had been.
        assertThat(writerCache.delete(SHARD)).isFalse();

        Mockito.verify(firstWriter, Mockito.never()).close();
    }

    @Test
    void testDelete_rollsBackThisNodesWriter() {
        Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenReturn(firstWriter);
        open(writerCache, SHARD);
        Mockito.when(indexShardDao.logicalDelete(SHARD, INSTANCE_ID)).thenReturn(true);

        assertThat(writerCache.delete(SHARD)).isTrue();

        // Nothing more is committed to a deleted shard.
        Mockito.verify(firstWriter, Mockito.timeout(HANG_LIMIT.toMillis())).rollback();
        Mockito.verify(firstWriter, Mockito.never()).close();
    }

    // The first use of a closed shard asks for its open and answers busy, so it is used again once the open
    // has ended, which gives the open's failure, if any.
    private static IndexShardWriter open(final IndexShardWriterCacheImpl cache, final long indexShardId) {
        try {
            return cache.withWriter(indexShardId, Function.identity());
        } catch (final ShardBusyException e) {
            final ShardSlot slot = cache.getSlot(indexShardId);
            if (slot == null) {
                throw e;
            }
            waitFor(() -> slot.getRunning() != Operation.OPEN && slot.getRunning() != Operation.RECORD);
        }
        return cache.withWriter(indexShardId, Function.identity());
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
                .nodeName(new MockNodeInfo().getThisNodeName())
                .status(IndexShardStatus.CLOSED)
                .volume(IndexVolume.builder().path("volume").volumeType(volumeType).build())
                .indexVersion(LuceneVersionUtil.getCurrentVersion())
                .build();
    }

    private static IndexWriterConfig config(final StroomDuration flushTimeout,
                                            final StroomDuration shutdownTimeout,
                                            final StroomDuration idleFlush,
                                            final StroomDuration idleClose,
                                            final StroomDuration maxCommitAge,
                                            final Integer maxOpenWriters) {
        return new IndexWriterConfig(
                null,
                StroomDuration.ZERO,
                null,
                null,
                null,
                null,
                flushTimeout,
                shutdownTimeout,
                idleFlush,
                idleClose,
                maxCommitAge,
                maxOpenWriters);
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

    // Whether a flush of the shard is running or waiting.
    private static boolean isFlushing(final IndexShardWriterCacheImpl cache, final long indexShardId) {
        final ShardSlot slot = cache.getSlot(indexShardId);
        return slot != null
               && (slot.getRunning() == Operation.FLUSH || slot.getWaiting() == Operation.FLUSH);
    }


    // --------------------------------------------------------------------------------


    /// Tests whose closes and flushes are queued until a test runs them, with a clock the test sets.
    @Nested
    class WithQueuedWork {

        private final LinkedBlockingQueue<Runnable> queuedTasks = new LinkedBlockingQueue<>();
        // Every writer that has been opened, in order.
        private final List<IndexShardWriter> writers = new ArrayList<>();
        // The writers that have been found to be unusable.
        private final Set<IndexShardWriter> unusable = ConcurrentHashMap.newKeySet();
        private final AtomicReference<IndexWriterConfig> config = new AtomicReference<>(new IndexWriterConfig());
        private final AtomicLong nowMs = new AtomicLong(1_000_000);

        private volatile VolumeType volumeType;
        private IndexShardWriterCacheImpl queuedWriterCache;
        private LongConsumer lostLeaseHandler;

        @BeforeEach
        void setUp() {
            volumeType = VolumeType.LOCAL;
            Mockito.when(indexShardDao.fetch(anyLong())).thenAnswer(invocation ->
                    Optional.of(createShard(invocation.getArgument(0), volumeType)));
            Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenAnswer(invocation ->
                    createWriter(invocation.<IndexShard>getArgument(0).getId()));
            executor = (queuedTasks::add);

            queuedWriterCache = createWriterCache(config::get, nowMs::get);

            final ArgumentCaptor<LongConsumer> handlerCaptor = ArgumentCaptor.forClass(LongConsumer.class);
            Mockito.verify(indexShardLeases, Mockito.atLeastOnce()).setLostLeaseHandler(handlerCaptor.capture());
            lostLeaseHandler = handlerCaptor.getValue();
        }

        // As the outer open, running the open that the first use queued.
        private IndexShardWriter open(final IndexShardWriterCacheImpl cache, final long indexShardId) {
            try {
                return cache.withWriter(indexShardId, Function.identity());
            } catch (final ShardBusyException e) {
                final ShardSlot slot = cache.getSlot(indexShardId);
                if (slot == null) {
                    throw e;
                }
                // Other work, e.g. a limiter queued by an earlier open, may be queued before it.
                while (slot.getRunning() == Operation.OPEN) {
                    try {
                        runQueuedTask();
                    } catch (final InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(ie);
                    }
                }
            }
            return cache.withWriter(indexShardId, Function.identity());
        }

        // Flushes an open shard on another thread, running the given number of queued operations it waits for.
        private boolean flush(final long indexShardId, final int operations) throws Exception {
            final CompletableFuture<Boolean> result = CompletableFuture.supplyAsync(() ->
                    queuedWriterCache.flush(indexShardId));
            for (int i = 0; i < operations; i++) {
                runQueuedTask();
            }
            return result.get(HANG_LIMIT.toSeconds(), TimeUnit.SECONDS);
        }

        @Test
        void testClose() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);

            queuedWriterCache.closeIfCurrent(writer);
            runQueuedTask();

            Mockito.verify(writer).close();
            assertThat(queuedWriterCache.getIfPresent(SHARD)).isEmpty();
            assertThat(queuedWriterCache.getState(SHARD)).isEqualTo(State.CLOSED);
            // Only if the lease is still this process's, or the shard has none.
            Mockito.verify(indexShardDao).markClosing(SHARD, INSTANCE_ID);
            verifyClosedInDatabase();
        }

        @Test
        void testClose_markingAsClosingFails_writerIsStillClosed() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            Mockito.when(indexShardDao.markClosing(SHARD, INSTANCE_ID))
                    .thenThrow(new RuntimeException("no database"));

            queuedWriterCache.closeIfCurrent(writer);
            runQueuedTask();

            // Left open, it would keep Lucene's lock while the shard was recorded as closed.
            Mockito.verify(writer).close();
            verifyClosedInDatabase();
        }

        @Test
        void testClose_writerAlreadyReplaced_newWriterStaysOpen() throws InterruptedException {
            // Two threads find that the same writer can't be used.
            final IndexShardWriter oldWriter = open(queuedWriterCache, SHARD);
            queuedWriterCache.closeIfCurrent(oldWriter);
            queuedWriterCache.closeIfCurrent(oldWriter);
            runQueuedTask();
            final IndexShardWriter newWriter = open(queuedWriterCache, SHARD);

            // The second asked for the same close.
            assertNothingQueued();

            assertThat(queuedWriterCache.getIfPresent(SHARD)).containsSame(newWriter);
            Mockito.verify(oldWriter).close();
            Mockito.verify(newWriter, Mockito.never()).close();
        }

        @Test
        void testFlush_usableWriterStaysOpen() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);

            queuedWriterCache.flushInBackground(SHARD);
            runQueuedTask();

            Mockito.verify(writer).flush();
            assertNothingQueued();
            assertThat(queuedWriterCache.getIfPresent(SHARD)).containsSame(writer);
        }

        @Test
        void testFlush_noWriter_doesNotOpenOne() {
            queuedWriterCache.flush(SHARD);

            assertThat(writers).isEmpty();
        }

        @Test
        void testFlush_writerFoundToBeUnusableIsClosed() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            becomeUnusableWhenFlushed(writer, null);

            queuedWriterCache.flushInBackground(SHARD);
            runQueuedTask();
            runQueuedTask();

            assertThat(queuedWriterCache.getIfPresent(SHARD)).isEmpty();
            Mockito.verify(writer).close();
            verifyClosedInDatabase();
        }

        @Test
        void testFlush_failureNotCommittedAndUnusableWriterIsStillClosed() throws Exception {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            becomeUnusableWhenFlushed(writer, new IllegalStateException("cannot flush"));

            assertThat(flush(SHARD, 1)).isFalse();
            runQueuedTask();

            Mockito.verify(writer).close();
        }

        @Test
        void testOpen_statusCannotBeSet_writerIsClosed() {
            Mockito.when(indexShardDao.markOpen(eq(SHARD), any(), any()))
                    .thenThrow(new RuntimeException("no database"))
                    .thenReturn(true);

            assertThatThrownBy(() -> open(queuedWriterCache, SHARD)).hasMessage("no database");

            // Nothing has the writer, so nothing else could close it.
            assertThat(writers).hasSize(1);
            Mockito.verify(writers.getFirst()).close();
            assertThat(queuedWriterCache.getIfPresent(SHARD)).isEmpty();

            // The shard can be opened once the database is back, after the last open's second.
            nowMs.addAndGet(ShardSlot.LAST_OPEN_KEPT.toMillis());
            assertThat(open(queuedWriterCache, SHARD)).isSameAs(writers.getLast());
            assertThat(writers).hasSize(2);
            Mockito.verify(writers.getLast(), Mockito.never()).close();
        }

        @Test
        void testLostLease_writerIsRolledBackOnAnotherThread() throws InterruptedException {
            volumeType = VolumeType.SHARED;
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            Mockito.when(indexShardLeases.isHeld(SHARD)).thenReturn(false);

            // Called on the thread that renews leases, which must not wait for anything. It only asks for the
            // rollback, which runs on another thread, as nothing may be committed without the lease.
            lostLeaseHandler.accept(SHARD);
            assertThat(queuedWriterCache.getSlot(SHARD).getRunning()).isEqualTo(Operation.CLOSE);
            Mockito.verify(writer, Mockito.never()).rollback();

            runQueuedTask();

            assertThat(queuedWriterCache.getIfPresent(SHARD)).isEmpty();
            Mockito.verify(writer).rollback();
            Mockito.verify(writer, Mockito.never()).close();
        }

        @Test
        void testLostLease_shardClaimedAgainSince_newWriterIsLeftAlone() throws InterruptedException {
            volumeType = VolumeType.SHARED;
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            // The writer the lease was lost under has already gone, and this one holds a new lease.
            Mockito.when(indexShardLeases.isHeld(SHARD)).thenReturn(true);

            queuedWriterCache.dropWriterOfLostLease(SHARD);

            assertNothingQueued();
            assertThat(queuedWriterCache.getIfPresent(SHARD)).containsSame(writer);
            Mockito.verify(writer, Mockito.never()).close();
        }

        @Test
        void testLostLease_shardBeingOpenedWithANewLease_newWriterIsLeftAlone() throws Exception {
            volumeType = VolumeType.SHARED;
            final CountDownLatch opening = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            Mockito.doAnswer(invocation -> {
                opening.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                return createWriter(invocation.<IndexShard>getArgument(0).getId());
            }).when(luceneProvider).createIndexShardWriter(any(), anyInt(), any());
            final AtomicBoolean held = new AtomicBoolean();
            Mockito.when(indexShardLeases.isHeld(SHARD)).thenAnswer(invocation -> held.get());
            final CompletableFuture<IndexShardWriter> opener = CompletableFuture.supplyAsync(() ->
                    open(queuedWriterCache, SHARD));
            assertThat(opening.await(10, TimeUnit.SECONDS)).isTrue();

            // The old writer's lease was lost, and the open under way has not yet claimed a new one.
            final CompletableFuture<Void> drop = CompletableFuture.runAsync(() ->
                    queuedWriterCache.dropWriterOfLostLease(SHARD));
            // The rollback waits behind the open, checking the lease once the open has ended.
            waitFor(() -> queuedWriterCache.getSlot(SHARD).getWaiting() == Operation.CLOSE);
            held.set(true);
            release.countDown();

            assertThat(opener).succeedsWithin(HANG_LIMIT);
            assertThat(drop).succeedsWithin(HANG_LIMIT);
            Mockito.verify(writers.getFirst(), Mockito.never()).close();
            Mockito.verify(writers.getFirst(), Mockito.never()).rollback();
            assertThat(queuedWriterCache.getState(SHARD)).isEqualTo(State.OPEN);
        }

        @Test
        void testOpen_overTheLimitWhileOthersOpen_onlyTheIdleWriterClosed() throws Exception {
            config.set(config(null, null, null, null, null, 1));
            open(queuedWriterCache, 1);
            final Map<Long, CountDownLatch> releases = new ConcurrentHashMap<>();
            final Map<Long, CountDownLatch> openings = new ConcurrentHashMap<>();
            for (long id = 2; id <= 3; id++) {
                releases.put(id, new CountDownLatch(1));
                openings.put(id, new CountDownLatch(1));
            }
            Mockito.doAnswer(invocation -> {
                final long id = invocation.<IndexShard>getArgument(0).getId();
                openings.get(id).countDown();
                assertThat(releases.get(id).await(10, TimeUnit.SECONDS)).isTrue();
                return createWriter(id);
            }).when(luceneProvider).createIndexShardWriter(any(), anyInt(), any());
            nowMs.addAndGet(IDLE_FLUSH_MS);
            assertThatThrownBy(() -> queuedWriterCache.withWriter(2, Function.identity()))
                    .isInstanceOf(ShardBusyException.class);
            assertThatThrownBy(() -> queuedWriterCache.withWriter(3, Function.identity()))
                    .isInstanceOf(ShardBusyException.class);
            final CompletableFuture<Void> second = CompletableFuture.runAsync(takeQueuedTask());
            final CompletableFuture<Void> third = CompletableFuture.runAsync(takeQueuedTask());
            assertThat(openings.get(2L).await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(openings.get(3L).await(10, TimeUnit.SECONDS)).isTrue();

            // The second opens, and starts a closer while the third is still being opened.
            releases.get(2L).countDown();
            assertThat(second).succeedsWithin(HANG_LIMIT);
            runQueuedTask();
            releases.get(3L).countDown();
            assertThat(third).succeedsWithin(HANG_LIMIT);
            // The closes it asked for, and any closer the third started.
            runAllQueuedTasks();

            // Only the first had no writes for idleFlush, so the others stay open past the limit (D5).
            assertThat(queuedWriterCache.getState(1)).isEqualTo(State.CLOSED);
            assertThat(queuedWriterCache.getState(2)).isEqualTo(State.OPEN);
            assertThat(queuedWriterCache.getState(3)).isEqualTo(State.OPEN);
        }

        @Test
        void testOpen_eachOpeningHasAWriterIdOfItsOwn() throws InterruptedException {
            final IndexShardWriter first = open(queuedWriterCache, SHARD);
            queuedWriterCache.closeIfCurrent(first);
            runQueuedTask();
            final IndexShardWriter second = open(queuedWriterCache, SHARD);

            assertThat(first.getWriterId()).isNotNull();
            assertThat(second.getWriterId()).isNotNull().isNotEqualTo(first.getWriterId());
            final String firstWriterId = first.getWriterId();
            final String secondWriterId = second.getWriterId();
            Mockito.verify(indexShardDao).markOpen(eq(SHARD), eq(firstWriterId), any());
            Mockito.verify(indexShardDao).markOpen(eq(SHARD), eq(secondWriterId), any());
            Mockito.verify(commitRecorder).createListener(SHARD, first);
        }

        @Test
        void testOpen_shardDeletedMeanwhile_writerIsClosed() {
            Mockito.when(indexShardDao.markOpen(eq(SHARD), any(), any())).thenReturn(false);

            assertThatThrownBy(() -> open(queuedWriterCache, SHARD))
                    .hasMessageContaining("no longer being opened");

            Mockito.verify(writers.getFirst()).close();
        }

        @Test
        void testClose_cleanClose_recordsItAndCompletesTasks() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            final String writerId = writer.getWriterId();
            Mockito.when(writer.isClosedCleanly()).thenReturn(true);
            Mockito.when(indexShardDao.closeWriter(eq(SHARD), eq(writerId), any(), any(), eq(true), isNull()))
                    .thenReturn(Optional.of(Set.of(7L)));

            queuedWriterCache.closeIfCurrent(writer);
            runQueuedTask();

            Mockito.verify(indexShardDao).closeWriter(SHARD, writerId, null, null, true, null);
            Mockito.verify(commitRecorder).closed(Set.of(7L));
            Mockito.verify(indexShardDao, Mockito.never()).reset(anyLong());
        }

        @Test
        void testClose_shardTakenOverMeanwhile_leaseIsGivenUpAsBefore() throws InterruptedException {
            volumeType = VolumeType.SHARED;
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            Mockito.when(indexShardDao.closeWriter(anyLong(), any(), any(), any(), anyBoolean(), any()))
                    .thenReturn(Optional.empty());

            queuedWriterCache.closeIfCurrent(writer);
            runQueuedTask();

            Mockito.verify(indexShardDao).closeWriter(SHARD, writer.getWriterId(), INSTANCE_ID, null, false, null);
            Mockito.verify(indexShardLeases).release(SHARD, null);
            Mockito.verify(commitRecorder, Mockito.never()).closed(any());
        }

        @Test
        void testClose_databaseUnavailable_isTriedAgain() throws InterruptedException {
            volumeType = VolumeType.SHARED;
            Mockito.when(indexShardLeases.isHeld(SHARD)).thenReturn(true);
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            final String writerId = writer.getWriterId();
            Mockito.when(indexShardDao.closeWriter(anyLong(), any(), any(), any(), anyBoolean(), any()))
                    .thenThrow(new RuntimeException("no database"))
                    .thenReturn(Optional.of(Set.of()));

            queuedWriterCache.closeIfCurrent(writer);
            // The slot tries the record again itself.
            runQueuedTask();

            Mockito.verify(indexShardDao, Mockito.times(2))
                    .closeWriter(SHARD, writerId, INSTANCE_ID, null, false, null);
            // The lease was given up by the close, in the same transaction.
            Mockito.verify(indexShardLeases).forget(SHARD);
            Mockito.verify(indexShardLeases, Mockito.never()).release(anyLong(), any());
            assertThat(open(queuedWriterCache, SHARD)).isSameAs(writers.getLast());
            assertThat(writers).hasSize(2);
        }

        @Test
        void testClose_databaseUnavailableBriefly_triedAgainWithinSeconds() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            Mockito.when(indexShardDao.closeWriter(anyLong(), any(), any(), any(), anyBoolean(), any()))
                    .thenThrow(new RuntimeException("no database"))
                    .thenReturn(Optional.of(Set.of()));

            queuedWriterCache.closeIfCurrent(writer);
            runQueuedTask();

            // Not left for the sweep, a minute away, as indexing replaces a shard busy for 30 seconds.
            waitFor(() -> queuedWriterCache.getState(SHARD) == State.CLOSED);
        }

        @Test
        void testOpen_overTheLimit_leastUsedClosedWithoutWaitingForTheSweep() throws InterruptedException {
            config.set(config(null, null, null, null, null, 2));
            open(queuedWriterCache, 1);
            nowMs.addAndGet(IDLE_FLUSH_MS);
            open(queuedWriterCache, 2);
            nowMs.addAndGet(IDLE_FLUSH_MS);
            open(queuedWriterCache, 3);

            // No sweep: the open itself queued the close of the least used writer.
            runQueuedTask();
            runQueuedTask();
            assertThat(queuedWriterCache.getState(1)).isEqualTo(State.CLOSED);
            assertThat(queuedWriterCache.getState(2)).isEqualTo(State.OPEN);
            assertThat(queuedWriterCache.getState(3)).isEqualTo(State.OPEN);
        }

        @Test
        void testFlush_openShard_committedAndLeftOpen() throws Exception {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);

            assertThat(flush(SHARD, 1)).isTrue();

            Mockito.verify(writer).flush();
            // Opened by an indexing task, so left open for it.
            assertThat(queuedWriterCache.getState(SHARD)).isEqualTo(State.OPEN);
        }

        @Test
        void testHasWriter_trueWhileAWriterIsClosing() throws Exception {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            final CountDownLatch closing = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            Mockito.doAnswer(invocation -> {
                closing.countDown();
                release.await();
                return null;
            }).when(writer).close();
            queuedWriterCache.closeIfCurrent(writer);
            final CompletableFuture<Void> close = CompletableFuture.runAsync(takeQueuedTask());
            assertThat(closing.await(10, TimeUnit.SECONDS)).isTrue();

            // Its files may still be being committed to, so they must not be deleted.
            assertThat(queuedWriterCache.getIfPresent(SHARD)).isEmpty();
            assertThat(queuedWriterCache.hasWriter(SHARD)).isTrue();

            release.countDown();
            assertThat(close).succeedsWithin(HANG_LIMIT);
            waitFor(() -> !queuedWriterCache.hasWriter(SHARD));
        }

        @Test
        void testSweep_manyWritersInUse_closesThoseOverTheLimit() throws InterruptedException {
            config.set(config(null, null, null, null, null, 1));
            for (long id = 1; id <= 40; id++) {
                open(queuedWriterCache, id);
            }
            // In use throughout the sweep, changing when each was last used as it sorts them.
            final AtomicBoolean using = new AtomicBoolean(true);
            final CompletableFuture<Void> uses = CompletableFuture.runAsync(() -> {
                while (using.get()) {
                    for (long id = 1; id <= 40; id++) {
                        nowMs.incrementAndGet();
                        try {
                            queuedWriterCache.withWriter(id, Function.identity());
                        } catch (final ShardBusyException e) {
                            // Being closed to keep to the limit.
                        }
                    }
                }
            });
            try {
                for (int i = 0; i < 20; i++) {
                    queuedWriterCache.sweep();
                }
            } finally {
                using.set(false);
            }
            assertThat(uses).succeedsWithin(HANG_LIMIT);
            assertThat(queuedTasks).isNotEmpty();
        }

        @Test
        void testClose_databaseFailingForLong_recordNeverGivenUpAndShardReplaceable() throws Exception {
            volumeType = VolumeType.SHARED;
            final AtomicBoolean answering = new AtomicBoolean();
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            Mockito.when(indexShardDao.closeWriter(anyLong(), any(), any(), any(), anyBoolean(), any()))
                    .thenAnswer(invocation -> {
                        if (!answering.get()) {
                            throw new RuntimeException("no database");
                        }
                        return Optional.of(Set.of());
                    });
            queuedWriterCache.closeIfCurrent(writer);
            final CompletableFuture<Void> close = CompletableFuture.runAsync(takeQueuedTask());
            final ShardSlot slot = queuedWriterCache.getSlot(SHARD);

            // Ten answered errors in a row make it replaceable, so indexing uses another shard.
            waitFor(() -> slot.isReplaceable(System.nanoTime(), Duration.ofMinutes(1), Duration.ofMinutes(1)));
            assertThatThrownBy(() -> queuedWriterCache.withWriter(SHARD, Function.identity()))
                    .isInstanceOf(ShardBusyException.class);
            // Nothing is given up while it is not known what the last writer had (R7).
            nowMs.addAndGet(Duration.ofHours(1).toMillis());
            queuedWriterCache.sweep();
            Mockito.verify(indexShardLeases, Mockito.never()).forget(SHARD);
            Mockito.verify(indexShardLeases, Mockito.never()).release(anyLong(), any());

            answering.set(true);
            slot.retryRecordNow();
            assertThat(close).succeedsWithin(HANG_LIMIT);
            assertThat(queuedWriterCache.getState(SHARD)).isEqualTo(State.CLOSED);
            Mockito.verify(indexShardLeases).forget(SHARD);
        }

        @Test
        void testSweep_idleWriterIsClosed() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);

            nowMs.addAndGet(new IndexWriterConfig().getIdleClose().toMillis() - 1);
            queuedWriterCache.sweep();
            // Used since it was opened, so first it is flushed.
            runQueuedTask();
            Mockito.verify(writer).flush();
            assertNothingQueued();

            nowMs.addAndGet(1);
            queuedWriterCache.sweep();
            runQueuedTask();

            Mockito.verify(writer).close();
            assertThat(queuedWriterCache.getState(SHARD)).isEqualTo(State.CLOSED);
        }

        @Test
        void testOpen_overTheLimit_writersInUseOrWrittenLatelyNotClosed() throws Exception {
            config.set(config(null, null, null, null, null, 1));
            open(queuedWriterCache, 1);
            final CountDownLatch inUse = new CountDownLatch(1);
            final CountDownLatch endUse = new CountDownLatch(1);
            final CompletableFuture<Object> use = CompletableFuture.supplyAsync(() ->
                    queuedWriterCache.withWriter(1, writer -> {
                        inUse.countDown();
                        try {
                            return endUse.await(10, TimeUnit.SECONDS);
                        } catch (final InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                    }));
            assertThat(inUse.await(10, TimeUnit.SECONDS)).isTrue();
            nowMs.addAndGet(IDLE_FLUSH_MS);
            open(queuedWriterCache, 2);

            // The first is idle but in use, and the other was written to just now, so neither is closed, and
            // the limit is passed with a warning.
            runQueuedTask();
            assertNothingQueued();
            assertThat(queuedWriterCache.getState(1)).isEqualTo(State.OPEN);
            assertThat(queuedWriterCache.getState(2)).isEqualTo(State.OPEN);

            endUse.countDown();
            assertThat(use).succeedsWithin(HANG_LIMIT);
        }

        @Test
        void testDelete_whileOpening_writerClosedOnceOpen() throws Exception {
            final CountDownLatch opening = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            Mockito.doAnswer(invocation -> {
                opening.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                return createWriter(invocation.<IndexShard>getArgument(0).getId());
            }).when(luceneProvider).createIndexShardWriter(any(), anyInt(), any());
            assertThatThrownBy(() -> queuedWriterCache.withWriter(SHARD, Function.identity()))
                    .isInstanceOf(ShardBusyException.class);
            final CompletableFuture<Void> opener = CompletableFuture.runAsync(takeQueuedTask());
            assertThat(opening.await(10, TimeUnit.SECONDS)).isTrue();
            Mockito.when(indexShardDao.logicalDelete(SHARD, INSTANCE_ID)).thenReturn(true);

            assertThat(queuedWriterCache.delete(SHARD)).isTrue();
            release.countDown();

            assertThat(opener).succeedsWithin(HANG_LIMIT);
            // The close waited behind the open.
            runQueuedTask();
            // Left open, it would take documents into the deleted shard. Rolled back, not committed.
            Mockito.verify(writers.getFirst()).rollback();
            Mockito.verify(writers.getFirst(), Mockito.never()).close();
        }

        @Test
        void testSweep_flushesDoNotKeepIdleWriterOpen() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);

            // Flushes are not uses. Before #6179 each counted as one, so an idle writer never closed.
            for (int i = 0; i < 10; i++) {
                nowMs.addAndGet(Duration.ofMinutes(5).toMillis());
                queuedWriterCache.flushInBackground(SHARD);
                runQueuedTask();
            }
            queuedWriterCache.sweep();
            runQueuedTask();

            Mockito.verify(writer).close();
        }

        @Test
        void testSweep_writerIdleSinceUse_isFlushedOnce() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);

            nowMs.addAndGet(new IndexWriterConfig().getIdleFlush().toMillis());
            queuedWriterCache.sweep();
            runQueuedTask();
            Mockito.verify(writer).flush();

            // Nothing has been added since, so there is nothing to commit.
            nowMs.addAndGet(new IndexWriterConfig().getIdleFlush().toMillis());
            queuedWriterCache.sweep();
            assertNothingQueued();
        }

        @Test
        void testSweep_flushFailedToCommit_flushedAgainAtTheNextSweep() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            Mockito.when(writer.isLastFlushFailed()).thenReturn(true);

            nowMs.addAndGet(new IndexWriterConfig().getIdleFlush().toMillis());
            queuedWriterCache.sweep();
            runQueuedTask();

            // Still not committed, so not left until the writer closes.
            Mockito.when(writer.isLastFlushFailed()).thenReturn(false);
            nowMs.addAndGet(60_000);
            queuedWriterCache.sweep();
            runQueuedTask();
            Mockito.verify(writer, Mockito.times(2)).flush();

            nowMs.addAndGet(60_000);
            queuedWriterCache.sweep();
            assertNothingQueued();
        }

        @Test
        void testSweep_writerInUse_isFlushedOnceItsCommitIsOld() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            final long maxCommitAgeMs = new IndexWriterConfig().getMaxCommitAge().toMillis();

            // Used every minute, so never idle.
            for (long ms = 60_000; ms < maxCommitAgeMs; ms += 60_000) {
                nowMs.addAndGet(60_000);
                queuedWriterCache.withWriter(SHARD, Function.identity());
                queuedWriterCache.sweep();
            }
            assertNothingQueued();

            nowMs.addAndGet(60_000);
            queuedWriterCache.withWriter(SHARD, Function.identity());
            queuedWriterCache.sweep();
            runQueuedTask();

            Mockito.verify(writer).flush();
        }

        @Test
        void testSweep_moreWritersOpenThanAllowed_leastUsedAreClosed() throws InterruptedException {
            final IndexShardWriter first = open(queuedWriterCache, 1);
            nowMs.addAndGet(IDLE_FLUSH_MS);
            final IndexShardWriter second = open(queuedWriterCache, 2);
            nowMs.addAndGet(IDLE_FLUSH_MS);
            final IndexShardWriter third = open(queuedWriterCache, 3);
            nowMs.addAndGet(IDLE_FLUSH_MS);
            // Used again, so now the most lately used.
            queuedWriterCache.withWriter(1, Function.identity());
            // Lowered after the opens, which would otherwise keep to it themselves.
            config.set(config(null, null, null, null, null, 2));

            queuedWriterCache.sweep();
            // The flushes of the idle writers, the closer, and the close it asked for.
            runAllQueuedTasks();

            Mockito.verify(second).close();
            Mockito.verify(first, Mockito.never()).close();
            Mockito.verify(third, Mockito.never()).close();
        }

        @Test
        void testSweep_prunesOneShardAtATimeOnAVolume_eachStartsTheNext() throws InterruptedException {
            Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                    .thenReturn(List.of(dueShard(2, 1), dueShard(1, 1)));

            queuedWriterCache.sweep();

            // The first in the query's order, and nothing else until it ends.
            final Runnable first = takeQueuedTask();
            assertNothingQueued();
            first.run();
            Mockito.verify(indexShardLeases).claimForPrune(2);
            Mockito.verify(indexShardLeases, Mockito.never()).claimForPrune(1);
            // Its end started the next, without waiting for a sweep.
            runQueuedTask();
            assertNothingQueued();
            Mockito.verify(indexShardLeases).claimForPrune(1);
            Mockito.verify(indexShardLeases).release(2, null);
            Mockito.verify(indexShardLeases).release(1, null);
        }

        @Test
        void testSweep_pruneHangsOnOneVolume_anotherVolumePrunes_andTheSweepGoesOn() throws InterruptedException {
            Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                    .thenReturn(List.of(dueShard(1, 1), dueShard(2, 2)))
                    .thenReturn(List.of(dueShard(3, 1), dueShard(4, 2)));
            queuedWriterCache.sweep();
            // E.g. the prune of shard 1 on a shared volume that can't be reached.
            final Runnable hungPrune = takeQueuedTask();
            final Runnable otherVolumesPrune = takeQueuedTask();
            assertNothingQueued();

            // A sweep starts no other prune on either volume while each has one running, and still closes
            // idle writers.
            final IndexShardWriter writer = open(queuedWriterCache, 5);
            nowMs.addAndGet(new IndexWriterConfig().getIdleClose().toMillis());
            queuedWriterCache.sweep();
            runQueuedTask();
            Mockito.verify(writer).close();
            assertNothingQueued();

            // The other volume goes on to the shard the latest sweep found.
            otherVolumesPrune.run();
            runQueuedTask();
            assertNothingQueued();
            Mockito.verify(indexShardLeases).claimForPrune(2);
            Mockito.verify(indexShardLeases).claimForPrune(4);
            Mockito.verify(indexShardLeases, Mockito.never()).claimForPrune(3);

            // Once the hung prune ends, its volume goes on too.
            hungPrune.run();
            runQueuedTask();
            assertNothingQueued();
            Mockito.verify(indexShardLeases).claimForPrune(3);
        }

        @Test
        void testSweep_shardOpenHere_passedOverForTheNextOnItsVolume() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, 1);
            Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                    .thenReturn(List.of(dueShard(1, 1), dueShard(2, 1)));

            queuedWriterCache.sweep();
            runQueuedTask();
            assertNothingQueued();

            // Its writer sees to its own commits.
            Mockito.verify(indexShardLeases, Mockito.never()).claimForPrune(1);
            Mockito.verify(indexShardLeases).claimForPrune(2);
            Mockito.verify(writer, Mockito.never()).pruneReplacedCommits();
        }

        @Test
        void testSweep_pruneClaimFails_volumesOtherShardsWaitForTheNextSweep() throws InterruptedException {
            Mockito.when(indexShardDao.findShardsWithCommitsToPrune(any(), anyInt()))
                    .thenReturn(List.of(dueShard(1, 1), dueShard(2, 1)));
            Mockito.when(indexShardLeases.claimForPrune(anyLong()))
                    .thenThrow(new RuntimeException("database unreachable"))
                    .thenReturn(true);

            queuedWriterCache.sweep();
            runQueuedTask();

            // The database is down, so each claim would fail in turn.
            assertNothingQueued();
            Mockito.verify(indexShardLeases, Mockito.never()).claimForPrune(2);

            queuedWriterCache.sweep();
            runQueuedTask();
            runQueuedTask();
            assertNothingQueued();
            Mockito.verify(indexShardLeases, Mockito.times(2)).claimForPrune(1);
            Mockito.verify(indexShardLeases).claimForPrune(2);
        }

        // A shard on a shared volume, due to be pruned.
        private IndexShard dueShard(final long id, final int volumeId) {
            final IndexShard indexShard = createShard(id, VolumeType.SHARED);
            return indexShard.copy()
                    .volume(indexShard.getVolume().copy().id(volumeId).build())
                    .build();
        }

        @Test
        void testSweep_closedShardIsForgottenAndCanBeOpenedAgain() throws InterruptedException {
            final IndexShardWriter writer = open(queuedWriterCache, SHARD);
            queuedWriterCache.closeIfCurrent(writer);
            runQueuedTask();
            assertThat(queuedWriterCache.getSlot(SHARD)).isNotNull();

            queuedWriterCache.sweep();

            assertThat(queuedWriterCache.getSlot(SHARD)).isNull();
            assertThat(open(queuedWriterCache, SHARD)).isSameAs(writers.getLast());
            assertThat(writers).hasSize(2);
        }

        private void verifyClosedInDatabase() {
            Mockito.verify(indexShardDao).closeWriter(eq(SHARD), any(), isNull(), any(), anyBoolean(), any());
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

        private Runnable takeQueuedTask() throws InterruptedException {
            final Runnable task = queuedTasks.poll(10, TimeUnit.SECONDS);
            assertThat(task).isNotNull();
            return task;
        }

        private void runAllQueuedTasks() throws InterruptedException {
            Runnable task;
            while ((task = queuedTasks.poll(200, TimeUnit.MILLISECONDS)) != null) {
                task.run();
            }
        }

        private void assertNothingQueued() throws InterruptedException {
            assertThat(queuedTasks.poll(200, TimeUnit.MILLISECONDS)).isNull();
        }
    }


    // --------------------------------------------------------------------------------


    /// Tests of background flushes and of the limits on how long shutting down waits, with flushes and closes
    /// run on a real thread pool.
    @Nested
    class FlushesAndShutdown {

        private final Map<Long, CountingWriter> writers = new ConcurrentHashMap<>();
        private ExecutorService executorService;
        private IndexWriterConfig indexWriterConfig;
        private Function<Long, CountingWriter> writerFactory = CountingWriter::new;
        private IndexShardWriterCacheImpl indexShardWriterCache;

        @BeforeEach
        void setUp() {
            executorService = Executors.newFixedThreadPool(3);
            executor = (executorService);
            Mockito.when(indexShardDao.fetch(anyLong())).thenAnswer(invocation ->
                    Optional.of(createShard(invocation.<Long>getArgument(0), VolumeType.LOCAL)));
            Mockito.when(luceneProvider.createIndexShardWriter(any(), anyInt(), any())).thenAnswer(invocation -> {
                final long indexShardId = invocation.<IndexShard>getArgument(0).getId();
                final CountingWriter writer = writerFactory.apply(indexShardId);
                writers.put(indexShardId, writer);
                return writer;
            });
            indexWriterConfig = new IndexWriterConfig();

            indexShardWriterCache = createWriterCache(() -> indexWriterConfig, clockMs::get);
        }

        @AfterEach
        void tearDown() throws InterruptedException {
            executorService.shutdownNow();
            assertThat(executorService.awaitTermination(10, TimeUnit.SECONDS))
                    .isTrue();
        }

        @Test
        void testFlushInBackground_doesNotWait() {
            writerFactory = BlockingWriter::new;
            final BlockingWriter stuckWriter = (BlockingWriter) open(indexShardWriterCache, 1);

            try {
                // A step that ends must not wait behind a slow commit.
                assertThat(CompletableFuture.runAsync(() -> indexShardWriterCache.flushInBackground(1)))
                        .succeedsWithin(HANG_LIMIT);
                waitFor(() -> stuckWriter.flushCount.get() == 1);
                assertThat(isFlushing(indexShardWriterCache, 1)).isTrue();
            } finally {
                stuckWriter.release.countDown();
            }

            waitFor(() -> !isFlushing(indexShardWriterCache, 1));
            assertThat(stuckWriter.flushCount.get())
                    .isEqualTo(1);
        }

        @Test
        void testFlushInBackground_flushUnderWay_anotherFollowsIt() {
            writerFactory = BlockingWriter::new;
            final BlockingWriter stuckWriter = (BlockingWriter) open(indexShardWriterCache, 1);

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
            waitFor(() -> !isFlushing(indexShardWriterCache, 1));
            assertThat(stuckWriter.flushCount.get())
                    .isEqualTo(2);
        }

        @Test
        void testFlushInBackground_flushThrowingError_shardNotLeftMarkedAsFlushing() {
            writerFactory = indexShardId -> new CountingWriter(indexShardId) {
                @Override
                public void flush() {
                    super.flush();
                    throw new Error("Flush failed");
                }
            };
            final CountingWriter failingWriter = (CountingWriter) open(indexShardWriterCache, 1);

            indexShardWriterCache.flushInBackground(1);
            waitFor(() -> failingWriter.flushCount.get() == 1);
            waitFor(() -> !isFlushing(indexShardWriterCache, 1));

            // So the next one flushes it again.
            indexShardWriterCache.flushInBackground(1);
            waitFor(() -> failingWriter.flushCount.get() == 2);
        }

        @Test
        void testFlushInBackground_noWriter_doesNothing() {
            indexShardWriterCache.flushInBackground(1);

            assertThat(isFlushing(indexShardWriterCache, 1)).isFalse();
            assertThat(writers).isEmpty();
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
                    open(indexShardWriterCache, 1));
            assertThat(opening.await(10, TimeUnit.SECONDS)).isTrue();

            final CompletableFuture<Void> shutdown = shutdownAsync();
            waitFor(() -> indexShardWriterCache.isStopping());
            carryOn.countDown();

            // A writer opened after shutdown began would be left open with its lease no longer renewed.
            assertThat(open).failsWithin(HANG_LIMIT)
                    .withThrowableOfType(ExecutionException.class)
                    .withCauseInstanceOf(NodeStoppingException.class);
            assertThat(shutdown).succeedsWithin(HANG_LIMIT);
            assertThat(writers.get(1L).closeCount.get()).isOne();
        }

        @Test
        void testCloseAllWhileOpening_writerIsClosedOnceOpen() throws InterruptedException {
            final CountDownLatch opening = new CountDownLatch(1);
            final CountDownLatch carryOn = new CountDownLatch(1);
            writerFactory = indexShardId -> {
                opening.countDown();
                try {
                    carryOn.await();
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new CountingWriter(indexShardId);
            };
            assertThatThrownBy(() -> indexShardWriterCache.withWriter(1, Function.identity()))
                    .isInstanceOf(ShardBusyException.class);
            assertThat(opening.await(10, TimeUnit.SECONDS)).isTrue();

            // The close waits behind the open.
            final CompletableFuture<Void> closeAll = CompletableFuture.runAsync(indexShardWriterCache::closeAll);
            Thread.sleep(200);
            carryOn.countDown();

            assertThat(closeAll).succeedsWithin(HANG_LIMIT);
            assertThat(writers.get(1L).closeCount.get()).isOne();
        }

        @Test
        void testCloseAll_writersClosedAndCanBeOpenedAgain() {
            final CountingWriter writer = (CountingWriter) open(indexShardWriterCache, 1);

            assertThat(CompletableFuture.runAsync(indexShardWriterCache::closeAll)).succeedsWithin(HANG_LIMIT);

            assertThat(writer.closeCount.get()).isOne();
            // Unlike after shutdown, e.g. between tests.
            assertThat(open(indexShardWriterCache, 1)).isNotSameAs(writer);
            Mockito.verify(indexShardLeases, Mockito.never()).stop();
        }

        @Test
        void testOpenAfterShutdown_refused() {
            assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);

            // A task that shutdown gave up waiting for must not open a writer, as nothing would close it.
            assertThatThrownBy(() -> open(indexShardWriterCache, 1))
                    .isInstanceOf(IndexException.class)
                    .hasMessageContaining("stopping");
            assertThat(writers).isEmpty();
        }

        @Test
        void testShutdownClosesWriters() {
            final CountingWriter writer = (CountingWriter) open(indexShardWriterCache, 1);

            assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);

            assertThat(writer.closeCount.get())
                    .isEqualTo(1);
        }

        @Test
        void testShutdown_slowClose_itsRecordStillGetsItsWait() {
            indexShardWriterCache.setShutdownRecordWait(Duration.ofMillis(400));
            writerFactory = id -> new CountingWriter(id) {
                @Override
                public synchronized void close() {
                    // A close longer than the record wait.
                    ThreadUtil.sleep(800);
                    super.close();
                }
            };
            open(indexShardWriterCache, 1);
            // The database fails the close's first try after 250ms, longer than shutdown's checks are apart
            // but within the record wait.
            final AtomicInteger tries = new AtomicInteger();
            final AtomicBoolean recorded = new AtomicBoolean();
            Mockito.when(indexShardDao.closeWriter(anyLong(), any(), any(), any(), anyBoolean(), any()))
                    .thenAnswer(invocation -> {
                        if (tries.incrementAndGet() == 1) {
                            ThreadUtil.sleep(250);
                            throw new RuntimeException("database unreachable");
                        }
                        recorded.set(true);
                        return Optional.of(Set.of());
                    });

            assertThat(shutdownAsync()).succeedsWithin(HANG_LIMIT);

            // Not given up as soon as the slow close ended.
            assertThat(tries.get()).isEqualTo(2);
            assertThat(recorded).isTrue();
        }

        @Test
        void testShutdownGivesUpOnStuckClose() {
            // Before #6226 shutdown waited forever for every writer to close.
            indexWriterConfig = config(null, StroomDuration.ofMillis(200), null, null, null, null);
            writerFactory = BlockingWriter::new;
            final BlockingWriter stuckWriter = (BlockingWriter) open(indexShardWriterCache, 1);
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
            indexWriterConfig = config(null, StroomDuration.ZERO, null, null, null, null);
            writerFactory = BlockingWriter::new;
            final BlockingWriter slowWriter = (BlockingWriter) open(indexShardWriterCache, 1);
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
            indexWriterConfig = config(null, StroomDuration.parse("PT9999999999H"), null, null, null, null);
            writerFactory = BlockingWriter::new;
            final BlockingWriter slowWriter = (BlockingWriter) open(indexShardWriterCache, 1);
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
        void testAddsWhileClosing_writerIsNotClosedUnderAnAdd() throws InterruptedException {
            final CountingWriter writer = (CountingWriter) open(indexShardWriterCache, 1);
            final CountDownLatch adding = new CountDownLatch(1);
            final CountDownLatch endAdd = new CountDownLatch(1);
            final CompletableFuture<Object> add = CompletableFuture.supplyAsync(() ->
                    indexShardWriterCache.withWriter(1, w -> {
                        adding.countDown();
                        try {
                            endAdd.await();
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        // Closed under the add, this would fail.
                        assertThat(((CountingWriter) w).closeCount.get()).isZero();
                        return null;
                    }));
            assertThat(adding.await(10, TimeUnit.SECONDS)).isTrue();

            indexShardWriterCache.closeIfCurrent(writer);
            waitFor(() -> indexShardWriterCache.getSlot(1).getRunning() == Operation.CLOSE);
            Thread.sleep(100);
            assertThat(writer.closeCount.get()).isZero();

            endAdd.countDown();
            assertThat(add).succeedsWithin(HANG_LIMIT);
            waitFor(() -> writer.closeCount.get() == 1);
        }

        private CompletableFuture<Void> shutdownAsync() {
            // Run on its own thread so a hang fails the assertion instead of the whole test run.
            return CompletableFuture.runAsync(indexShardWriterCache::shutdown);
        }
    }


    // --------------------------------------------------------------------------------


    /// Tests of the slots of several nodes, against a database, writers and volumes that fail (D2, D4).
    @Nested
    class WithFaults {

        // So that a lease is too old to trust within a test.
        private static final StroomDuration SHORT_LEASE = StroomDuration.ofSeconds(1);

        private final AtomicReference<IndexWriterConfig> faultConfig = new AtomicReference<>(new IndexWriterConfig());
        private ShardNodes shardNodes;
        private ShardNodes.Node nodeA;

        @BeforeEach
        void setUp(@TempDir final Path tempDir) {
            shardNodes = new ShardNodes(tempDir, faultConfig::get);
            nodeA = shardNodes.addNode("nodeA");
            // So that records the database fails are soon tried again.
            nodeA.writerCache().setRecordWaits(Duration.ofMillis(1), Duration.ofMillis(5));
        }

        @AfterEach
        void tearDown() {
            shardNodes.close();
        }

        @Test
        void testHealth_hungFlushWithACloseQueuedBehindIt_isListedUntilItReturns() {
            // So that the hung sync is seen within the test.
            faultConfig.set(config(StroomDuration.ofMillis(200), null, null, null, null, null));
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
            final IndexShardWriterCacheImpl writerCache = nodeA.writerCache();
            final Fault flush = shardNodes.lucene().shard(shard.getId()).get(WriterFaults.Op.FLUSH);
            flush.hang();
            writerCache.flushInBackground(shard.getId());
            flush.awaitInFlight(1);
            writerCache.closeIfCurrent(writerCache.getIfPresent(shard.getId()).orElseThrow());

            waitFor(() -> !writerCache.getHealth().isHealthy());
            final HealthCheck.Result health = writerCache.getHealth();
            assertThat(health.getMessage()).contains("has hung");
            @SuppressWarnings("unchecked") final Map<Long, String> hungShards =
                    (Map<Long, String>) health.getDetails().get("hungShards");
            assertThat(hungShards).containsOnlyKeys(shard.getId());
            assertThat(hungShards.get(shard.getId()))
                    .contains("a sync of its files", "FLUSH has run", "CLOSE waiting");

            flush.release();
            waitFor(() -> writerCache.getSlot(shard.getId()).getState() == State.CLOSED);
            assertThat(writerCache.getHealth().isHealthy()).isTrue();
        }

        @Test
        void testHungClosesOnOneVolume_dontHoldUpAnother() {
            final List<IndexShard> volume1 = new ArrayList<>();
            for (int i = 0; i <= IndexShardWriterCacheImpl.COMMIT_PERMITS_PER_VOLUME; i++) {
                final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
                assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
                volume1.add(shard);
            }
            final IndexShard onVolume2 = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(2));
            assertThat(ShardNodes.add(nodeA, onVolume2)).isEqualTo(AddOutcome.ADDED);
            final Fault close = shardNodes.lucene().volume(1).get(WriterFaults.Op.CLOSE);
            close.hang();

            volume1.forEach(shard -> nodeA.writerCache().getSlot(shard.getId()).requestClose());
            close.awaitInFlight(IndexShardWriterCacheImpl.COMMIT_PERMITS_PER_VOLUME);
            // The last waits for one of the volume's commit permits.
            waitFor(() -> volume1.stream()
                    .anyMatch(shard -> nodeA.writerCache().getSlot(shard.getId()).getPermitWaitSinceMs() != null));
            final CompletableFuture<Boolean> otherClose = nodeA.writerCache().getSlot(onVolume2.getId())
                    .requestClose();

            assertThat(otherClose).succeedsWithin(Duration.ofSeconds(10)).isEqualTo(true);
            shardNodes.awaitStatus(onVolume2.getId(), IndexShardStatus.CLOSED);

            close.release();
            volume1.forEach(shard -> shardNodes.awaitStatus(shard.getId(), IndexShardStatus.CLOSED));
        }

        @Test
        void testCeiling_eachWaitingOpenClosesOneWriter_leastRecentlyWrittenFirst() {
            // Big enough that the limiter's offers don't close writers, so only the ceiling does.
            faultConfig.set(config(null, null, null, null, null, 50));
            final IndexShardWriterCacheImpl writerCache = nodeA.writerCache();
            writerCache.sweep();
            final Permits writerPermits = writerCache.getWriterPermits();
            // All but three are held elsewhere.
            for (int i = 0; i < writerPermits.getCapacity() - 3; i++) {
                assertThat(writerPermits.acquireOrWait(() -> {
                })).isTrue();
            }
            final List<IndexShard> shards = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                shards.add(shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1)));
            }

            for (final IndexShard shard : shards) {
                assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
                // Each write is later than the last, as the closes go by when each writer was last written.
                ThreadUtil.sleep(2);
            }

            // Seven opens waited, and each closed one writer: the seven written least lately.
            for (int i = 0; i < 7; i++) {
                shardNodes.awaitStatus(shards.get(i).getId(), IndexShardStatus.CLOSED);
            }
            for (int i = 7; i < 10; i++) {
                assertThat(writerCache.getSlot(shards.get(i).getId()).getState()).isEqualTo(State.OPEN);
            }
            assertThat(writerPermits.getFree()).isZero();
        }

        @Test
        void testCeilingClose_passesOverAWriterJustOpenedForADocumentStillToBeAdded() {
            // Big enough that the limiter's offers don't close writers, so only the ceiling does.
            faultConfig.set(config(null, null, null, null, null, 50));
            final IndexShardWriterCacheImpl writerCache = nodeA.writerCache();
            writerCache.sweep();
            final Permits writerPermits = writerCache.getWriterPermits();
            for (int i = 0; i < writerPermits.getCapacity() - 2; i++) {
                assertThat(writerPermits.acquireOrWait(() -> {
                })).isTrue();
            }
            final IndexShard reopened = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            final IndexShard written = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            final IndexShard waiting = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            // Written, then closed, so its slot keeps when it was last written.
            assertThat(ShardNodes.add(nodeA, reopened)).isEqualTo(AddOutcome.ADDED);
            assertThat(writerCache.getSlot(reopened.getId()).requestClose()).succeedsWithin(Duration.ofSeconds(10));
            ThreadUtil.sleep(2);
            assertThat(ShardNodes.add(nodeA, written)).isEqualTo(AddOutcome.ADDED);
            // Opened again for a document that has yet to retry its add.
            assertThat(nodeA.writerCache().addDocument(reopened.getId(), ShardNodes.document(), IndexRunTracker.NONE)
                    .outcome()).isEqualTo(AddOutcome.BUSY);
            waitFor(() -> writerCache.getSlot(reopened.getId()).getState() == State.OPEN);

            assertThat(ShardNodes.add(nodeA, waiting)).isEqualTo(AddOutcome.ADDED);

            // The writer written least lately is the one just opened, which has not had its document yet.
            shardNodes.awaitStatus(written.getId(), IndexShardStatus.CLOSED);
            assertThat(writerCache.getSlot(reopened.getId()).getState()).isEqualTo(State.OPEN);
        }

        @Test
        void testHungFlush_makesItsVolumeSuspectUntilItReturns() {
            // So that the hung sync is seen within the test.
            faultConfig.set(config(StroomDuration.ofMillis(200), null, null, null, null, null));
            final IndexShardWriterCacheImpl writerCache = nodeA.writerCache();
            final IndexShard hung = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            final IndexShard other = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(2));
            assertThat(ShardNodes.add(nodeA, hung)).isEqualTo(AddOutcome.ADDED);
            assertThat(ShardNodes.add(nodeA, other)).isEqualTo(AddOutcome.ADDED);
            final Fault flush = shardNodes.lucene().volume(1).get(WriterFaults.Op.FLUSH);
            flush.hang();
            writerCache.flushInBackground(hung.getId());
            flush.awaitInFlight(1);

            waitFor(() -> writerCache.getSuspectVolumeIds().equals(Set.of(1)));
            assertThat(writerCache.getHealth().getDetails().get("suspectVolumes")).isEqualTo(Set.of(1));

            flush.release();
            waitFor(() -> writerCache.getSuspectVolumeIds().isEmpty());
        }

        @Test
        void testSlowCloseWithinItsLimit_makesNoVolumeSuspect() {
            // Well above the close's time, so that a pause of the test can't make it hung.
            faultConfig.set(config(StroomDuration.ofSeconds(5), null, null, null, null, null));
            final IndexShardWriterCacheImpl writerCache = nodeA.writerCache();
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
            final Fault close = shardNodes.lucene().volume(1).get(WriterFaults.Op.CLOSE);
            close.delay(Duration.ofMillis(200));

            writerCache.closeIfCurrent(writerCache.getIfPresent(shard.getId()).orElseThrow());

            close.awaitInFlight(1);
            // Looked at until the close ends: slow, but never hung, so never suspect.
            final long deadline = System.nanoTime() + HANG_LIMIT.toNanos();
            while (writerCache.getSlot(shard.getId()).getState() != State.CLOSED) {
                assertThat(writerCache.getSuspectVolumeIds()).isEmpty();
                assertThat(System.nanoTime()).isLessThan(deadline);
                ThreadUtil.sleep(10);
            }
        }

        @Test
        void testHungOpen_knowsItsVolume() {
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(3));
            final Fault open = shardNodes.lucene().volume(3).get(WriterFaults.Op.OPEN);
            open.hang();

            assertThat(nodeA.writerCache().addDocument(shard.getId(), ShardNodes.document(), IndexRunTracker.NONE)
                    .outcome()).isEqualTo(AddOutcome.BUSY);

            // Known before its first file call, so a hang there makes the volume suspect.
            open.awaitInFlight(1);
            assertThat(nodeA.writerCache().getSlot(shard.getId()).getFileCalls().getVolumeId()).isEqualTo(3);
            open.release();
        }

        @Test
        void testCeilingClose_passesOverAWriterWhoseWorkHasHung() {
            // So that the hung sync is seen within the test.
            faultConfig.set(config(StroomDuration.ofMillis(200), null, null, null, null, 50));
            final IndexShardWriterCacheImpl writerCache = nodeA.writerCache();
            writerCache.sweep();
            final Permits writerPermits = writerCache.getWriterPermits();
            for (int i = 0; i < writerPermits.getCapacity() - 2; i++) {
                assertThat(writerPermits.acquireOrWait(() -> {
                })).isTrue();
            }
            final IndexShard hung = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            final IndexShard idle = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(2));
            final IndexShard waiting = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(2));
            assertThat(ShardNodes.add(nodeA, hung)).isEqualTo(AddOutcome.ADDED);
            ThreadUtil.sleep(2);
            assertThat(ShardNodes.add(nodeA, idle)).isEqualTo(AddOutcome.ADDED);
            final Fault flush = shardNodes.lucene().volume(1).get(WriterFaults.Op.FLUSH);
            flush.hang();
            writerCache.flushInBackground(hung.getId());
            flush.awaitInFlight(1);
            waitFor(() -> writerCache.getSlot(hung.getId()).isHung(
                    System.nanoTime(), ActiveShards.DEFAULT_BUSY_SHARD_WAIT, Duration.ofMillis(200)));

            // The hung writer was written least lately, but the idle one is closed for the open.
            assertThat(ShardNodes.add(nodeA, waiting)).isEqualTo(AddOutcome.ADDED);

            shardNodes.awaitStatus(idle.getId(), IndexShardStatus.CLOSED);
            assertThat(writerCache.getSlot(hung.getId()).getState()).isEqualTo(State.OPEN);
            flush.release();
        }

        @Test
        void testLockWaitStorm_nothingHungReplaceableOrMarkedCorrupt() {
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
            final ShardSlot slot = nodeA.writerCache().getSlot(shard.getId());
            // The database gives no answer, rather than an error, many times over.
            final Fault closeWriter = shardNodes.dao().method("closeWriter");
            closeWriter.failNext(50, () -> closeWriter.getCalls() % 2 == 0
                    ? FaultyIndexShardDao.lockWaitTimeout()
                    : FaultyIndexShardDao.deadlock());
            final AtomicBoolean replaceable = new AtomicBoolean();

            nodeA.writerCache().closeIfCurrent(nodeA.writerCache().getIfPresent(shard.getId()).orElseThrow());
            waitFor(() -> {
                replaceable.compareAndSet(false, slot.isReplaceable(
                        System.nanoTime(), Duration.ofSeconds(30), Duration.ofMinutes(10)));
                return !slot.hasRecord() && slot.getState() == State.CLOSED;
            });

            assertThat(replaceable).isFalse();
            assertThat(closeWriter.getCalls()).isEqualTo(51);
            assertThat(shardNodes.store().fetch(shard.getId()).orElseThrow().getStatus())
                    .isEqualTo(IndexShardStatus.CLOSED);
            assertThat(shardNodes.lucene().committedCount(shard.getId())).isOne();
        }

        @Test
        void testFailingVolume_openedOnceASecond() {
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.localVolume(1, "nodeA"));
            final Fault open = shardNodes.lucene().volume(1).get(WriterFaults.Op.OPEN);
            open.fail(() -> new UncheckedIOException(new IOException("disk failing")));

            // As indexing tries again every 100ms while it waits.
            final long untilNanos = System.nanoTime() + Duration.ofMillis(500).toNanos();
            while (System.nanoTime() < untilNanos) {
                assertThat(ShardNodes.add(nodeA, shard)).isNotEqualTo(AddOutcome.ADDED);
            }
            assertThat(open.getCalls()).isOne();

            // Tried again once the last open's failure is a second old.
            waitFor(() -> {
                ShardNodes.add(nodeA, shard);
                return open.getCalls() == 2;
            });
        }

        @Test
        void testUntrustedLease_duringAnOutage_nodeErrors() {
            faultConfig.set(new IndexWriterConfig(null, null, null, SHORT_LEASE, null, null, null, null,
                    null, null, null, null));
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
            // Renewals fail, so the lease grows too old to trust, though nothing says another node has it.
            shardNodes.dao().method("renewLeases").fail(FaultyIndexShardDao::databaseUnreachable);

            waitFor(() -> nodeA.leases().isUntrusted(shard.getId()));

            // A failure of this node, so the task fails rather than the shard leave the working set.
            final ShardAddResult result = nodeA.writerCache()
                    .addDocument(shard.getId(), ShardNodes.document(), IndexRunTracker.NONE);
            assertThat(result.outcome()).isEqualTo(AddOutcome.NODE_ERROR);
            assertThat(result.failure()).hasMessageContaining("too old to trust");
        }

        @Test
        void testUntrustedLease_flushSkippedKeepingItsDocuments() {
            faultConfig.set(new IndexWriterConfig(null, null, null, SHORT_LEASE, null, null, null, null,
                    null, null, null, null));
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
            shardNodes.dao().method("renewLeases").fail(FaultyIndexShardDao::databaseUnreachable);
            waitFor(() -> nodeA.leases().isUntrusted(shard.getId()));

            // Its commit would be refused, and roll back what the writer holds, so it isn't tried.
            assertThat(nodeA.writerCache().flush(shard.getId())).isFalse();

            assertThat(shardNodes.lucene().shard(shard.getId()).get(WriterFaults.Op.FLUSH).getCalls()).isZero();
            assertThat(nodeA.writerCache().getSlot(shard.getId()).getState()).isEqualTo(State.OPEN);
        }

        @Test
        void testFailedFlush_reportedUnfinished() {
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
            shardNodes.lucene().shard(shard.getId()).get(WriterFaults.Op.FLUSH)
                    .fail(() -> new UncheckedIOException(new IOException("No space left on device")));

            // So that the shard manager's Flush action counts it as an error.
            assertThat(nodeA.writerCache().flush(shard.getId())).isFalse();
        }

        @Test
        void testOfferWhileAnOpenRuns_droppedSoTheWriterOpenedIsKept() {
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            final Fault open = shardNodes.lucene().shard(shard.getId()).get(WriterFaults.Op.OPEN);
            open.hang();
            // A document asks for the open, which hangs.
            final CompletableFuture<AddOutcome> added = CompletableFuture.supplyAsync(() ->
                    ShardNodes.add(nodeA, shard));
            open.awaitInFlight(1);
            final ShardSlot slot = nodeA.writerCache().getSlot(shard.getId());

            // E.g. the purge sweep giving up as the open took too long, while a document waits for it.
            final CompletableFuture<Boolean> offer = slot.offerClose(slot.getLastUsedMs());
            assertThat(offer).isCompletedWithValue(false);

            open.release();
            assertThat(added).succeedsWithin(HANG_LIMIT);
            waitFor(() -> slot.getRunning() == null);
            assertThat(slot.getState()).isEqualTo(State.OPEN);
        }

        @Test
        void testOfferGetsItsPermitWhileTheLeaseIsUntrusted_droppedKeepingTheDocuments() {
            faultConfig.set(new IndexWriterConfig(null, null, null, SHORT_LEASE, null, null, null, null,
                    null, null, null, null));
            final List<IndexShard> volume1 = new ArrayList<>();
            for (int i = 0; i < IndexShardWriterCacheImpl.COMMIT_PERMITS_PER_VOLUME; i++) {
                final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
                assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
                volume1.add(shard);
            }
            final IndexShard idle = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, idle)).isEqualTo(AddOutcome.ADDED);
            final Fault close = shardNodes.lucene().volume(1).get(WriterFaults.Op.CLOSE);
            close.hang();
            // Every commit permit of the volume is held by a close that has hung.
            volume1.forEach(shard -> nodeA.writerCache().getSlot(shard.getId()).requestClose());
            close.awaitInFlight(IndexShardWriterCacheImpl.COMMIT_PERMITS_PER_VOLUME);
            final ShardSlot slot = nodeA.writerCache().getSlot(idle.getId());
            final CompletableFuture<Boolean> offer = slot.offerClose(slot.getLastUsedMs());
            waitFor(() -> slot.getPermitWaitSinceMs() != null);
            shardNodes.dao().method("renewLeases").fail(FaultyIndexShardDao::databaseUnreachable);
            waitFor(() -> nodeA.leases().isUntrusted(idle.getId()));

            close.release();

            assertThat(offer).succeedsWithin(HANG_LIMIT).isEqualTo(false);
            assertThat(slot.getState()).isEqualTo(State.OPEN);
            assertThat(shardNodes.lucene().shard(idle.getId()).get(WriterFaults.Op.CLOSE).getCalls()).isZero();
        }

        @Test
        void testPurgeOnly_flushedByTheSweep() {
            // Every writer is idle at once, so the sweep flushes each with changes to commit.
            faultConfig.set(config(null, null, StroomDuration.ofMillis(1), null, null, null));
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
            ThreadUtil.sleep(5);
            assertThat(nodeA.writerCache().flush(shard.getId())).isTrue();
            final Fault flush = shardNodes.lucene().shard(shard.getId()).get(WriterFaults.Op.FLUSH);
            assertThat(flush.getCalls()).isOne();
            ThreadUtil.sleep(5);

            // E.g. a task's purge before it writes, whose deletes are not a write, so no use marks them.
            nodeA.writerCache().runPurge(shard.getId(), () -> {
            });
            nodeA.writerCache().sweep();

            waitFor(() -> flush.getCalls() == 2);
        }

        @Test
        void testCeilingClose_passesOverAWriterOnASuspectVolume() {
            // So that the hung sync is seen within the test.
            faultConfig.set(config(StroomDuration.ofMillis(200), null, null, null, null, 50));
            final IndexShardWriterCacheImpl writerCache = nodeA.writerCache();
            writerCache.sweep();
            final Permits writerPermits = writerCache.getWriterPermits();
            for (int i = 0; i < writerPermits.getCapacity() - 3; i++) {
                assertThat(writerPermits.acquireOrWait(() -> {
                })).isTrue();
            }
            final IndexShard onSuspect = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            final IndexShard hung = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            final IndexShard idle = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(2));
            final IndexShard waiting = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(2));
            assertThat(ShardNodes.add(nodeA, onSuspect)).isEqualTo(AddOutcome.ADDED);
            ThreadUtil.sleep(2);
            assertThat(ShardNodes.add(nodeA, hung)).isEqualTo(AddOutcome.ADDED);
            ThreadUtil.sleep(2);
            assertThat(ShardNodes.add(nodeA, idle)).isEqualTo(AddOutcome.ADDED);
            final Fault flush = shardNodes.lucene().shard(hung.getId()).get(WriterFaults.Op.FLUSH);
            flush.hang();
            writerCache.flushInBackground(hung.getId());
            flush.awaitInFlight(1);
            waitFor(() -> writerCache.getSuspectVolumeIds().contains(1));

            // The writer on the suspect volume was written least lately, but its close could hang too, so the
            // one on the other volume is closed for the open.
            assertThat(ShardNodes.add(nodeA, waiting)).isEqualTo(AddOutcome.ADDED);

            shardNodes.awaitStatus(idle.getId(), IndexShardStatus.CLOSED);
            assertThat(writerCache.getSlot(onSuspect.getId()).getState()).isEqualTo(State.OPEN);
            flush.release();
        }

        @Test
        void testCeilingClose_passesOverAWriterWhoseVolumeHasNoFreeCommitPermit() {
            final IndexShardWriterCacheImpl writerCache = nodeA.writerCache();
            writerCache.sweep();
            final Permits writerPermits = writerCache.getWriterPermits();
            for (int i = 0; i < writerPermits.getCapacity() - 2; i++) {
                assertThat(writerPermits.acquireOrWait(() -> {
                })).isTrue();
            }
            final IndexShard onBusyVolume = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            final IndexShard idle = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(2));
            final IndexShard waiting = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(2));
            assertThat(ShardNodes.add(nodeA, onBusyVolume)).isEqualTo(AddOutcome.ADDED);
            ThreadUtil.sleep(2);
            assertThat(ShardNodes.add(nodeA, idle)).isEqualTo(AddOutcome.ADDED);
            // E.g. every commit permit of the volume is held by work that is slow.
            final Permits volume1 = writerCache.getCommitPermits(1);
            final int volume1Capacity = volume1.getCapacity();
            for (int i = 0; i < volume1Capacity; i++) {
                assertThat(volume1.acquireOrWait(() -> {
                })).isTrue();
            }

            // The writer on the busy volume was written least lately, but its close would wait for a permit, so
            // the one on the other volume is closed for the open.
            assertThat(ShardNodes.add(nodeA, waiting)).isEqualTo(AddOutcome.ADDED);

            shardNodes.awaitStatus(idle.getId(), IndexShardStatus.CLOSED);
            assertThat(writerCache.getSlot(onBusyVolume.getId()).getState()).isEqualTo(State.OPEN);
            for (int i = 0; i < volume1Capacity; i++) {
                volume1.release();
            }
        }

        @Test
        void testHealth_workWaitingLongForACommitPermit_isListed() {
            faultConfig.set(config(null, null, null, null, StroomDuration.ofMillis(100), null));
            final List<IndexShard> volume1 = new ArrayList<>();
            for (int i = 0; i <= IndexShardWriterCacheImpl.COMMIT_PERMITS_PER_VOLUME; i++) {
                final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
                assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
                volume1.add(shard);
            }
            final Fault close = shardNodes.lucene().volume(1).get(WriterFaults.Op.CLOSE);
            close.hang();

            volume1.forEach(shard -> nodeA.writerCache().getSlot(shard.getId()).requestClose());
            close.awaitInFlight(IndexShardWriterCacheImpl.COMMIT_PERMITS_PER_VOLUME);
            final IndexShard waiting = volume1.stream()
                    .filter(shard -> {
                        waitFor(() -> volume1.stream().anyMatch(other ->
                                nodeA.writerCache().getSlot(other.getId()).getPermitWaitSinceMs() != null));
                        return nodeA.writerCache().getSlot(shard.getId()).getPermitWaitSinceMs() != null;
                    })
                    .findFirst()
                    .orElseThrow();
            ThreadUtil.sleep(200);

            final HealthCheck.Result health = nodeA.writerCache().getHealth();
            // Reported, but healthy, as a probe that restarts the node for it would not end the wait's cause.
            assertThat(health.isHealthy()).isTrue();
            assertThat(health.getMessage()).contains("for a permit");
            @SuppressWarnings("unchecked") final Map<Long, ?> waitingLong =
                    (Map<Long, ?>) health.getDetails().get("shardsWaitingLongForPermits");
            assertThat(waitingLong).containsOnlyKeys(waiting.getId());

            close.release();
            volume1.forEach(shard -> shardNodes.awaitStatus(shard.getId(), IndexShardStatus.CLOSED));
        }

        @Test
        void testFailedClose_rolledBackAndRecorded() {
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
            shardNodes.lucene().shard(shard.getId()).get(WriterFaults.Op.CLOSE)
                    .fail(() -> new UncheckedIOException(new IOException("No space left on device")));

            nodeA.writerCache().closeIfCurrent(nodeA.writerCache().getIfPresent(shard.getId()).orElseThrow());
            final ShardSlot slot = nodeA.writerCache().getSlot(shard.getId());
            waitFor(() -> !slot.hasRecord() && slot.getState() == State.CLOSED);

            // Nothing committed, so what the writer had is indexed again. The shard is fine.
            assertThat(shardNodes.lucene().committedCount(shard.getId())).isZero();
            final IndexShard closed = shardNodes.store().fetch(shard.getId()).orElseThrow();
            assertThat(closed.getStatus()).isEqualTo(IndexShardStatus.CLOSED);
            assertThat(closed.getDocumentCount()).isZero();
        }

        @Test
        void testPurgeDuringACommit_answersBusy() {
            final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
            assertThat(ShardNodes.add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
            final Fault flush = shardNodes.lucene().shard(shard.getId()).get(WriterFaults.Op.FLUSH);
            flush.hang();
            nodeA.writerCache().flushInBackground(shard.getId());
            flush.awaitInFlight(1);
            final AtomicBoolean purged = new AtomicBoolean();

            // Rather than wait for the writer's lock behind the commit, so the document tries another shard.
            assertThatThrownBy(() -> nodeA.writerCache().withWriter(shard.getId(), writer -> {
                nodeA.writerCache().runPurge(shard.getId(), () -> purged.set(true));
                return null;
            })).isInstanceOf(ShardBusyException.class);

            assertThat(purged).isFalse();
            flush.release();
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
            }
        }
    }
}
