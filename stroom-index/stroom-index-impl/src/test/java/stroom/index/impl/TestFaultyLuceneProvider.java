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
import stroom.index.shared.IndexShard;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFaultyLuceneProvider {

    private static final IndexShard SHARD = IndexShard.builder()
            .id(1L)
            .volume(ShardNodes.sharedVolume(1))
            .build();

    private final FaultyLuceneProvider lucene = new FaultyLuceneProvider(Mockito.mock(IndexShardDao.class));

    @AfterEach
    void tearDown() {
        lucene.clear();
    }

    @Test
    void testOneWriterPerShardOnANode() {
        final LuceneProvider node = lucene.forNode("node");
        final IndexShardWriter first = node.createIndexShardWriter(SHARD, 10, new FileCalls());

        assertThatThrownBy(() -> node.createIndexShardWriter(SHARD, 10, new FileCalls()))
                .isInstanceOf(UncheckedLockObtainException.class);

        first.close();
        assertThat(node.createIndexShardWriter(SHARD, 10, new FileCalls())).isNotSameAs(first);
    }

    @Test
    void testOtherNodesAreNotLockedOut() {
        lucene.forNode("nodeA").createIndexShardWriter(SHARD, 10, new FileCalls());

        assertThat(lucene.forNode("nodeB").createIndexShardWriter(SHARD, 10, new FileCalls())).isNotNull();
        assertThat(lucene.writers(SHARD.getId())).hasSize(2);
    }

    @Test
    void testBrokenWriterLetsGoOfLock() {
        final LuceneProvider node = lucene.forNode("node");
        final FaultyShardWriter writer = (FaultyShardWriter) node.createIndexShardWriter(SHARD, 10, new FileCalls());
        writer.breakOnAddFailure(false);
        lucene.shard(SHARD.getId()).get(Op.ADD).failNext(1, () -> new IllegalStateException("broken"));
        assertThatThrownBy(() -> writer.addDocument(ShardNodes.document())).hasMessage("broken");

        assertThat(node.createIndexShardWriter(SHARD, 10, new FileCalls())).isNotSameAs(writer);
    }

    @Test
    void testFailedOpenLetsGoOfLock() {
        final LuceneProvider node = lucene.forNode("node");
        lucene.shard(SHARD.getId()).get(Op.OPEN).failNext(1, () -> new IllegalStateException("no disk"));

        assertThatThrownBy(() -> node.createIndexShardWriter(SHARD, 10, new FileCalls())).hasMessage("no disk");

        assertThat(node.createIndexShardWriter(SHARD, 10, new FileCalls())).isNotNull();
        assertThat(lucene.writers(SHARD.getId())).hasSize(1);
    }

    @Test
    void testCommittedDocumentsOutliveWriter() {
        final LuceneProvider node = lucene.forNode("node");
        final IndexShardWriter first = node.createIndexShardWriter(SHARD, 10, new FileCalls());
        first.addDocument(ShardNodes.document());
        first.close();

        final IndexShardWriter second = node.createIndexShardWriter(SHARD, 10, new FileCalls());

        assertThat(second.getDocumentCount()).isOne();
        assertThat(lucene.committedCount(SHARD.getId())).isOne();
    }
}
