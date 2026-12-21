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

import stroom.index.impl.ShardNodes.Node;
import stroom.index.impl.WriterFaults.Op;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.assertj.core.api.Assertions.assertThat;

// Tests of the harness's nodes, so that the tests that use them can trust what they do.
class TestShardNodes {

    private ShardNodes shardNodes;
    private Node nodeA;
    private Node nodeB;

    @BeforeEach
    void setUp(@TempDir final Path tempDir) {
        shardNodes = new ShardNodes(tempDir, IndexWriterConfig::new);
        nodeA = shardNodes.addNode("nodeA");
        nodeB = shardNodes.addNode("nodeB");
    }

    @AfterEach
    void tearDown() {
        shardNodes.close();
    }

    @Test
    void testNodesHaveTheirOwnInstanceIds() {
        assertThat(nodeA.leases().getInstanceId()).isNotEqualTo(nodeB.leases().getInstanceId());
    }

    @Test
    void testSharedShard_oneNodeWritesAtATime() {
        final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));

        assertThat(add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
        assertThat(add(nodeB, shard)).isNotEqualTo(AddOutcome.ADDED);

        closeWriter(nodeA, shard);
        shardNodes.awaitStatus(shard.getId(), IndexShardStatus.CLOSED);
        assertThat(shardNodes.lucene().committedCount(shard.getId())).isOne();
        assertThat(shardNodes.store().fetch(shard.getId()).orElseThrow().getDocumentCount()).isOne();

        // nodeB's open that found the lease held is given for a second.
        waitOutLastOpen();
        assertThat(add(nodeB, shard)).isEqualTo(AddOutcome.ADDED);
        assertThat(shardNodes.lucene().writers(shard.getId())).hasSize(2);
    }

    @Test
    void testShardFault_failsOpenOnce() {
        final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.localVolume(1, "nodeA"));
        shardNodes.lucene().shard(shard.getId()).get(Op.OPEN).failNext(1, () -> new RuntimeException("no disk"));

        assertThat(add(nodeA, shard)).isNotEqualTo(AddOutcome.ADDED);
        // The open's failure is given for a second, then the shard is opened again.
        waitOutLastOpen();
        assertThat(add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
    }

    @Test
    void testVolumeFault_hangsFlushUntilReleased() throws Exception {
        final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(7));
        assertThat(add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
        final Fault flush = shardNodes.lucene().volume(7).get(Op.FLUSH);
        flush.hang();

        final CompletableFuture<Void> flushing = CompletableFuture.runAsync(() ->
                nodeA.writerCache().flush(shard.getId()));
        flush.awaitInFlight(1);
        assertThat(flushing).isNotDone();
        assertThat(shardNodes.lucene().committedCount(shard.getId())).isZero();

        flush.release();
        flushing.get(10, TimeUnit.SECONDS);
        assertThat(shardNodes.lucene().committedCount(shard.getId())).isOne();
    }

    @Test
    void testDaoFault_metByNodes() {
        final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
        shardNodes.dao().method("claimLease").failNext(1, FaultyIndexShardDao::connectionLost);

        assertThat(add(nodeA, shard)).isNotEqualTo(AddOutcome.ADDED);
        waitOutLastOpen();
        assertThat(add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
    }

    @Test
    void testClose_releasesHungWork() throws Exception {
        final IndexShard shard = shardNodes.createShard("nodeA", ShardNodes.sharedVolume(1));
        assertThat(add(nodeA, shard)).isEqualTo(AddOutcome.ADDED);
        final Fault flush = shardNodes.lucene().shard(shard.getId()).get(Op.FLUSH);
        flush.hang();
        final CompletableFuture<Void> flushing = CompletableFuture.runAsync(() ->
                nodeA.writerCache().flush(shard.getId()));
        flush.awaitInFlight(1);

        shardNodes.close();

        flushing.get(10, TimeUnit.SECONDS);
        assertThat(shardNodes.store().fetch(shard.getId()).orElseThrow().getStatus())
                .isEqualTo(IndexShardStatus.CLOSED);
    }

    private static AddOutcome add(final Node node, final IndexShard shard) {
        return ShardNodes.add(node, shard);
    }

    // Parks until the time has passed, as a park may return early.
    private static void waitOutLastOpen() {
        final long deadlineNanos = System.nanoTime() + ShardSlot.LAST_OPEN_KEPT.plusMillis(50).toNanos();
        long leftNanos = deadlineNanos - System.nanoTime();
        while (leftNanos > 0) {
            LockSupport.parkNanos(leftNanos);
            leftNanos = deadlineNanos - System.nanoTime();
        }
    }

    private static void closeWriter(final Node node, final IndexShard shard) {
        node.writerCache().getIfPresent(shard.getId()).ifPresent(node.writerCache()::closeIfCurrent);
    }
}
