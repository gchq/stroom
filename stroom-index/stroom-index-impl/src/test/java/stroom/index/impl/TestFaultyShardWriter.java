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

import stroom.index.impl.WriterFaults.Op;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexVolume;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;

class TestFaultyShardWriter {

    private static final long SHARD = 1;

    private final IndexShardDao indexShardDao = Mockito.mock(IndexShardDao.class);
    private final FaultyLuceneProvider lucene = new FaultyLuceneProvider(indexShardDao);

    @AfterEach
    void tearDown() {
        lucene.clear();
    }

    @Test
    void testFlush_commitsAndRecordsCount() {
        final FaultyShardWriter writer = open(ShardNodes.sharedVolume(1), 10);
        writer.setLeaseCheck("instance", () -> true);
        writer.addDocument(ShardNodes.document());

        writer.flush();

        assertThat(lucene.committedCount(SHARD)).isEqualTo(1);
        assertThat(writer.getUncommittedCount()).isZero();
        assertThat(writer.hasReplacedCommits()).isTrue();
        Mockito.verify(indexShardDao).update(eq(SHARD), eq(1), any(), any(), any(), eq("instance"));
    }

    @Test
    void testFlush_failureIsNotThrown() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 10);
        writer.addDocument(ShardNodes.document());
        lucene.shard(SHARD).get(Op.FLUSH).failNext(1, () -> new IllegalStateException("disk full"));

        writer.flush();

        assertThat(writer.isLastFlushFailed()).isTrue();
        assertThat(writer.getUncommittedCount()).isOne();
        assertThat(writer.isUnusable()).isFalse();
        Mockito.verify(indexShardDao, Mockito.never()).update(anyLong(), any(), any(), any(), any(), any());

        writer.flush();
        assertThat(writer.isLastFlushFailed()).isFalse();
        assertThat(lucene.committedCount(SHARD)).isOne();
    }

    @Test
    void testFlush_leaseGoneDiscardsAndCloses() {
        final AtomicBoolean held = new AtomicBoolean(true);
        final FaultyShardWriter writer = open(ShardNodes.sharedVolume(1), 10);
        writer.setLeaseCheck("instance", held::get);
        writer.addDocument(ShardNodes.document());
        held.set(false);

        writer.flush();

        assertThat(writer.isLastFlushFailed()).isFalse();
        assertThat(writer.isUnusable()).isTrue();
        assertThat(writer.isClosed()).isTrue();
        assertThat(writer.getDocumentCount()).isZero();
        assertThat(lucene.committedCount(SHARD)).isZero();
        // The lease stays lost even if a late renewal makes it look held again.
        held.set(true);
        assertThat(writer.isLeaseLost()).isTrue();
        Mockito.verify(indexShardDao, Mockito.never()).update(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void testFlush_closedWriterDoesNothing() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 10);
        writer.close();
        final Fault flush = lucene.shard(SHARD).get(Op.FLUSH);

        writer.flush();

        assertThat(flush.getCalls()).isZero();
    }

    @Test
    void testClose_commitsCleanly() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 10);
        writer.addDocument(ShardNodes.document());

        writer.close();

        assertThat(writer.isClosedCleanly()).isTrue();
        assertThat(writer.isUnusable()).isTrue();
        assertThat(lucene.committedCount(SHARD)).isOne();
    }

    @Test
    void testClose_failureRollsBackWithoutThrowing() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 10);
        writer.addDocument(ShardNodes.document());
        lucene.shard(SHARD).get(Op.CLOSE).fail(() -> new IllegalStateException("disk gone"));

        writer.close();

        assertThat(writer.isClosed()).isTrue();
        assertThat(writer.isClosedCleanly()).isFalse();
        assertThat(lucene.committedCount(SHARD)).isZero();
    }

    @Test
    void testClose_withoutLeaseDiscards() {
        final FaultyShardWriter writer = open(ShardNodes.sharedVolume(1), 10);
        writer.addDocument(ShardNodes.document());
        writer.setLeaseCheck("instance", () -> false);

        writer.close();

        assertThat(writer.isClosedCleanly()).isFalse();
        assertThat(writer.isLeaseLost()).isTrue();
        assertThat(writer.getDocumentCount()).isZero();
        Mockito.verify(indexShardDao, Mockito.never()).update(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void testClose_corruptWriterIsNotClean() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 10);
        writer.addDocument(ShardNodes.document());
        writer.breakOnAddFailure(true);
        lucene.shard(SHARD).get(Op.ADD).failNext(1, () -> new IllegalStateException("checksum failed"));
        assertThatThrownBy(() -> writer.addDocument(ShardNodes.document())).hasMessage("checksum failed");

        writer.close();

        assertThat(writer.getCorruptReason()).isEqualTo("checksum failed");
        assertThat(writer.isClosedCleanly()).isFalse();
        assertThat(lucene.committedCount(SHARD)).isZero();
    }

    @Test
    void testAdd_breakingFailure() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 10);
        writer.breakOnAddFailure(false);
        final RuntimeException failure = new IllegalArgumentException("too many terms");
        lucene.shard(SHARD).get(Op.ADD).failNext(1, () -> failure);

        assertThatThrownBy(() -> writer.addDocument(ShardNodes.document())).isSameAs(failure);

        assertThat(writer.isBrokenBy(failure)).isTrue();
        assertThat(writer.isUnusable()).isTrue();
        assertThat(writer.getCorruptReason()).isNull();
        // Later adds fail with an exception of their own.
        assertThatThrownBy(() -> writer.addDocument(ShardNodes.document()))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(e -> assertThat(writer.isBrokenBy(e)).isFalse());
    }

    @Test
    void testAdd_failureThatDoesNotBreak() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 10);
        final RuntimeException failure = new IllegalStateException("slow disk");
        lucene.shard(SHARD).get(Op.ADD).failNext(1, () -> failure);

        assertThatThrownBy(() -> writer.addDocument(ShardNodes.document())).isSameAs(failure);

        assertThat(writer.isBrokenBy(failure)).isFalse();
        assertThat(writer.isUnusable()).isFalse();
        assertThat(writer.getDocumentCount()).isZero();
    }

    @Test
    void testAdd_refusedOnceLeaseNotHeld() {
        final AtomicBoolean held = new AtomicBoolean(false);
        final FaultyShardWriter writer = open(ShardNodes.sharedVolume(1), 10);
        writer.setLeaseCheck("instance", held::get);

        assertThatThrownBy(() -> writer.addDocument(ShardNodes.document())).isInstanceOf(IndexException.class);
        assertThat(writer.isLeaseLost()).isTrue();
        // An add does not latch the lease as lost, as only a commit or close does.
        held.set(true);
        assertThat(writer.isLeaseLost()).isFalse();
        writer.addDocument(ShardNodes.document());
    }

    @Test
    void testAdd_fullShardBeforeFileWork() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 1);
        writer.addDocument(ShardNodes.document());
        final Fault add = lucene.shard(SHARD).get(Op.ADD);

        assertThatThrownBy(() -> writer.addDocument(ShardNodes.document())).isInstanceOf(ShardFullException.class);
        assertThat(add.getCalls()).isOne();
        assertThat(writer.getDocumentCount()).isOne();
    }

    @Test
    void testAdd_documentWithoutFieldsIsNotAdded() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 10);

        writer.addDocument(new IndexDocument());

        assertThat(writer.getDocumentCount()).isZero();
    }

    @Test
    void testDeleteTaskDocuments_refusedWhenClosed() {
        final FaultyShardWriter writer = open(ShardNodes.localVolume(1, "node"), 10);
        writer.deleteTaskDocuments(1, 2);
        writer.close();

        assertThatThrownBy(() -> writer.deleteTaskDocuments(1, 2)).isInstanceOf(IndexException.class);
    }

    @Test
    void testPrune_onlyWhileOpenOnSharedVolume() {
        final FaultyShardWriter writer = open(ShardNodes.sharedVolume(1), 10);
        writer.addDocument(ShardNodes.document());
        writer.flush();
        assertThat(writer.hasReplacedCommits()).isTrue();

        writer.pruneReplacedCommits();
        assertThat(writer.hasReplacedCommits()).isFalse();

        writer.close();
        final Fault prune = lucene.shard(SHARD).get(Op.PRUNE);
        writer.pruneReplacedCommits();
        assertThat(prune.getCalls()).isOne();
    }

    @Test
    void testVolumeFaultAppliesBeforeShardFault() {
        final FaultyShardWriter writer = open(ShardNodes.sharedVolume(3), 10);
        lucene.volume(3).get(Op.ADD).failNext(1, () -> new IllegalStateException("volume"));
        lucene.shard(SHARD).get(Op.ADD).failNext(1, () -> new IllegalStateException("shard"));

        assertThatThrownBy(() -> writer.addDocument(ShardNodes.document())).hasMessage("volume");
        assertThatThrownBy(() -> writer.addDocument(ShardNodes.document())).hasMessage("shard");
        writer.addDocument(ShardNodes.document());
    }

    private FaultyShardWriter open(final IndexVolume volume, final int maxDocumentCount) {
        final IndexShard shard = IndexShard.builder().id(SHARD).volume(volume).build();
        return (FaultyShardWriter) lucene.forNode("node")
                .createIndexShardWriter(shard, maxDocumentCount, new FileCalls());
    }
}
