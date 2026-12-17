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
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeType;
import stroom.index.shared.IndexVolume.VolumeUseState;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneIndexField;
import stroom.index.shared.LuceneVersionUtil;
import stroom.query.language.functions.ValString;
import stroom.search.extraction.FieldValue;
import stroom.security.mock.MockSecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.task.shared.ThreadPool;
import stroom.util.io.SimplePathCreator;

import jakarta.inject.Provider;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.LockSupport;

import static org.mockito.ArgumentMatchers.any;

/// Several nodes that write shards through one database and one set of volumes, each with its own slot map
/// and its own leases, as nodes of a cluster do. The database is a [MockIndexShardDao] behind a
/// [FaultyIndexShardDao], and every writer is a [FaultyShardWriter], so that a test can make the database or
/// any shard or volume fail, hang or be slow on demand.
///
/// Close it as the test ends: that lets all hung work go on, then shuts every node down, which closes its
/// writers, gives up its leases and stops its threads.
final class ShardNodes implements AutoCloseable {

    /// The index every shard made here belongs to.
    static final String INDEX_UUID = "index";
    private static final Duration STATUS_WAIT = Duration.ofSeconds(10);

    private final MockIndexShardDao store = new MockIndexShardDao();
    private final FaultyIndexShardDao dao = new FaultyIndexShardDao(store);
    private final FaultyLuceneProvider lucene = new FaultyLuceneProvider(dao.dao());
    private final Provider<IndexWriterConfig> config;
    private final Path tempDir;
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        final Thread thread = new Thread(runnable, "Shard node work");
        // A hung piece of work must not keep the test JVM from exiting.
        thread.setDaemon(true);
        return thread;
    });
    private final List<Node> nodes = new ArrayList<>();

    /// @param tempDir Where the nodes' shard directories go.
    /// @param config  The writer settings every node uses.
    ShardNodes(final Path tempDir, final Provider<IndexWriterConfig> config) {
        this.tempDir = tempDir;
        this.config = config;
    }

    /// Adds a node with its own slot map and leases.
    ///
    /// @param name The node's name.
    /// @return The node.
    synchronized Node addNode(final String name) {
        final IndexShardLeases leases = new IndexShardLeases(dao.dao(), () -> name, config);
        final LuceneIndexDocCache luceneIndexDocCache = Mockito.mock(LuceneIndexDocCache.class);
        Mockito.when(luceneIndexDocCache.get(any())).thenReturn(LuceneIndexDoc.builder()
                .uuid(INDEX_UUID)
                .name(INDEX_UUID)
                .build());
        final LuceneProviderFactory luceneProviderFactory = new LuceneProviderFactory(Set.of(lucene.forNode(name)));
        final IndexShardWriterCacheImpl writerCache = new IndexShardWriterCacheImpl(
                () -> name,
                config,
                luceneIndexDocCache,
                dao.dao(),
                new SharedExecutorProvider(executor),
                new SimpleTaskContextFactory(),
                MockSecurityContext.getInstance(),
                new SimplePathCreator(() -> tempDir, () -> tempDir),
                () -> luceneProviderFactory,
                leases,
                Mockito.mock(IndexShardCommitRecorder.class));
        final Node node = new Node(name, leases, writerCache);
        nodes.add(node);
        return node;
    }

    /// Makes a shard of the index's one partition, closed and empty.
    ///
    /// @param nodeName The node that owns it, which is the only one that can reach it on a local volume.
    /// @param volume   Its volume.
    /// @return The shard.
    IndexShard createShard(final String nodeName, final IndexVolume volume) {
        final IndexShard created = store.create(
                new IndexShardKey(INDEX_UUID, AllPartition.INSTANCE),
                volume,
                nodeName,
                LuceneVersionUtil.getCurrentVersion());
        store.setStatus(created.getId(), IndexShardStatus.CLOSED);
        return store.fetch(created.getId()).orElseThrow();
    }

    /// @return A document with one field, which a writer adds, unlike one with no fields.
    static IndexDocument document() {
        final IndexDocument document = new IndexDocument();
        document.add(new FieldValue(LuceneIndexField.createField("test"), ValString.create("test")));
        return document;
    }

    /// Adds a document to a shard on a node, as indexing does. The first use of a closed shard asks for its
    /// open and answers busy, so once that open has ended it is tried once more, which gives the open's
    /// result: added, or the failure of the open.
    ///
    /// @param node  The node.
    /// @param shard The shard.
    /// @return How the add went.
    static AddOutcome add(final Node node, final IndexShard shard) {
        final AddOutcome first = addOnce(node, shard);
        final ShardSlot slot = node.writerCache().getSlot(shard.getId());
        if (first != AddOutcome.BUSY || slot == null) {
            return first;
        }
        final long deadline = System.nanoTime() + STATUS_WAIT.toNanos();
        while (slot.getRunning() == ShardSlot.Operation.OPEN || slot.getRunning() == ShardSlot.Operation.RECORD) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Index shard " + shard.getId() + " is still being opened: " + slot);
            }
            LockSupport.parkNanos(Duration.ofMillis(1).toNanos());
        }
        return addOnce(node, shard);
    }

    private static AddOutcome addOnce(final Node node, final IndexShard shard) {
        return node.writerCache()
                .addDocument(shard.getId(), document(), IndexRunTracker.NONE)
                .outcome();
    }

    /// Waits until a shard's row has a status, e.g. for a close that runs in the background.
    ///
    /// @param indexShardId The shard.
    /// @param status       The status to wait for.
    /// @throws AssertionError If the row does not have it within 10 seconds.
    void awaitStatus(final long indexShardId, final IndexShardStatus status) {
        final long deadline = System.nanoTime() + STATUS_WAIT.toNanos();
        IndexShardStatus current = statusOf(indexShardId);
        while (current != status) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Expected index shard " + indexShardId + " to be " + status
                                         + " but it is " + current);
            }
            LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
            current = statusOf(indexShardId);
        }
    }

    /// @param id The volume's id, by which [FaultyLuceneProvider#volume(int)] finds its faults.
    /// @return A shared volume, which every node can reach.
    static IndexVolume sharedVolume(final int id) {
        return volume(id, null, VolumeType.SHARED);
    }

    /// @param id       The volume's id, by which [FaultyLuceneProvider#volume(int)] finds its faults.
    /// @param nodeName The node the volume belongs to.
    /// @return A local volume, which only its node can reach.
    static IndexVolume localVolume(final int id, final String nodeName) {
        return volume(id, nodeName, VolumeType.LOCAL);
    }

    /// @return The database, through which its faults are set.
    FaultyIndexShardDao dao() {
        return dao;
    }

    /// @return The database without its faults, e.g. to read a shard's row whatever a test has broken.
    MockIndexShardDao store() {
        return store;
    }

    /// @return The writers, through which the faults of shards and volumes are set.
    FaultyLuceneProvider lucene() {
        return lucene;
    }

    @Override
    public synchronized void close() {
        lucene.clear();
        dao.clear();
        try {
            // Each node closes its writers, gives up its leases and stops its threads, as on shutdown. One that
            // fails to shut down doesn't stop the others.
            final List<RuntimeException> failures = new ArrayList<>();
            for (final Node node : nodes) {
                try {
                    node.writerCache().shutdown();
                } catch (final RuntimeException e) {
                    failures.add(e);
                }
            }
            if (!failures.isEmpty()) {
                final AssertionError error = new AssertionError("Nodes failed to shut down");
                failures.forEach(error::addSuppressed);
                throw error;
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private IndexShardStatus statusOf(final long indexShardId) {
        return store.fetch(indexShardId).map(IndexShard::getStatus).orElse(null);
    }

    private static IndexVolume volume(final int id, final String nodeName, final VolumeType volumeType) {
        return IndexVolume.builder()
                .id(id)
                .nodeName(nodeName)
                .path("volume" + id)
                .volumeType(volumeType)
                .state(VolumeUseState.ACTIVE)
                .bytesUsed(0L)
                .bytesTotal(1_000_000L)
                .build();
    }


    // --------------------------------------------------------------------------------


    /// One node: its slot map and its leases.
    ///
    /// @param name        The node's name.
    /// @param leases      The leases it holds.
    /// @param writerCache Its slot map.
    record Node(String name, IndexShardLeases leases, IndexShardWriterCacheImpl writerCache) {

    }

    // Gives every pool of every node the one executor, whose threads are made as they are needed, so that no
    // piece of background work waits for another.
    private record SharedExecutorProvider(Executor executor) implements ExecutorProvider {

        @Override
        public Executor get(final ThreadPool threadPool) {
            return executor;
        }

        @Override
        public Executor get() {
            return executor;
        }
    }
}
