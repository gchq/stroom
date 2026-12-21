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

package stroom.index.impl.dao;

import stroom.index.impl.IndexShardPurge;
import stroom.index.impl.IndexShardPurgeDao;
import stroom.index.impl.db.IndexDbModule;
import stroom.index.shared.IndexShard.IndexShardStatus;

import com.google.inject.Guice;
import com.google.inject.Injector;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestIndexShardPurgeDaoImpl {

    private static final long STREAM = 100;
    private static final long TASK = 10;
    private static final String WRITER_A = "writerA";
    private static final String WRITER_B = "writerB";

    @Inject
    private IndexShardPurgeDao purgeDao;
    @Inject
    private IndexShardFixtures shards;

    @TempDir
    private Path tempDir;

    @BeforeEach
    void beforeEach() {
        final Injector injector = Guice.createInjector(
                new IndexDbModule(),
                new IndexDaoModule(),
                new TestModule());
        injector.injectMembers(this);
    }

    @Test
    void testRequest_twoTasksOfOneStream_areTwoPurges() {
        final long shard = shards.createCommittedShard(tempDir);

        // Two tasks that indexed the same stream, e.g. as it was reprocessed. Each purge deletes only what its
        // own task indexed.
        purgeDao.request(shard, TASK + 1, STREAM);
        purgeDao.request(shard, TASK, STREAM);

        final IndexShardPurge purge = purgeDao.fetch(shard, TASK).orElseThrow();
        assertThat(purge.isWaiting()).isTrue();
        assertThat(purge.taskId()).isEqualTo(TASK);
        assertThat(purge.streamId()).isEqualTo(STREAM);
        assertThat(purge.createTimeMs()).isPositive();
        assertThat(purgeDao.findByShard(shard))
                .extracting(IndexShardPurge::taskId, IndexShardPurge::streamId)
                .containsExactly(tuple(TASK, STREAM), tuple(TASK + 1, STREAM));
    }

    @Test
    void testRequest_againAfterDeletion_waitsAgain() {
        final long shard = shards.createCommittedShard(tempDir);
        purgeDao.request(shard, TASK, STREAM);
        final IndexShardPurge first = purgeDao.fetch(shard, TASK).orElseThrow();
        final IndexShardPurge deleted = purgeDao.markDeleted(first, WRITER_A).orElseThrow();

        purgeDao.request(shard, TASK, STREAM);

        final IndexShardPurge again = purgeDao.fetch(shard, TASK).orElseThrow();
        assertThat(again.isWaiting()).isTrue();
        assertThat(again.version()).isGreaterThan(deleted.version());
        // Still as old as when it was first asked for.
        assertThat(again.createTimeMs()).isEqualTo(first.createTimeMs());
    }

    @Test
    void testMarkDeleted_onlyIfUnchangedAndWaiting() {
        final long shard = shards.createCommittedShard(tempDir);
        purgeDao.request(shard, TASK, STREAM);
        final IndexShardPurge waiting = purgeDao.fetch(shard, TASK).orElseThrow();

        final IndexShardPurge deleted = purgeDao.markDeleted(waiting, WRITER_A).orElseThrow();

        assertThat(deleted.writerId()).isEqualTo(WRITER_A);
        assertThat(purgeDao.fetch(shard, TASK)).contains(deleted);
        // Another writer, with what it read before, can't mark it too.
        assertThat(purgeDao.markDeleted(waiting, WRITER_B)).isEmpty();
        // Nor can anyone while it is deleted and not committed.
        assertThat(purgeDao.markDeleted(deleted, WRITER_B)).isEmpty();
        assertThat(purgeDao.fetch(shard, TASK)).contains(deleted);
    }

    @Test
    void testResetLost() {
        final long shard = shards.createCommittedShard(tempDir);
        shards.setWriter(shard, WRITER_A);
        purgeDao.request(shard, TASK, STREAM);
        purgeDao.request(shard, TASK + 1, STREAM);
        // Deleted by a writer that has since gone, so never committed.
        purgeDao.markDeleted(purgeDao.fetch(shard, TASK).orElseThrow(), WRITER_B).orElseThrow();
        final IndexShardPurge byWriter = purgeDao.markDeleted(
                purgeDao.fetch(shard, TASK + 1).orElseThrow(), WRITER_A).orElseThrow();

        assertThat(purgeDao.resetLost()).isGreaterThanOrEqualTo(1);

        assertThat(purgeDao.fetch(shard, TASK).orElseThrow().isWaiting()).isTrue();
        assertThat(purgeDao.fetch(shard, TASK + 1)).contains(byWriter);

        // And all of them once nothing has the shard open.
        shards.setWriter(shard, null);
        purgeDao.resetLost();
        assertThat(purgeDao.fetch(shard, TASK + 1).orElseThrow().isWaiting()).isTrue();
    }

    @Test
    void testFindShardsToSweep() {
        final long waiting = shards.createCommittedShard(tempDir);
        purgeDao.request(waiting, TASK, STREAM);
        final long open = shards.createCommittedShard(tempDir);
        purgeDao.request(open, TASK, STREAM);
        shards.setWriter(open, WRITER_A);
        final long purgeUnderWay = shards.createCommittedShard(tempDir);
        purgeDao.request(purgeUnderWay, TASK, STREAM);
        purgeDao.markDeleted(purgeDao.fetch(purgeUnderWay, TASK).orElseThrow(), WRITER_A);
        final long corrupt = shards.createCommittedShard(tempDir);
        purgeDao.request(corrupt, TASK, STREAM);
        shards.setStatus(corrupt, IndexShardStatus.CORRUPT);
        final long none = shards.createCommittedShard(tempDir);

        assertThat(purgeDao.findShardsToSweep(Integer.MAX_VALUE))
                .contains(waiting)
                .doesNotContain(open, purgeUnderWay, corrupt, none);
    }

    @Test
    void testDeleteForUnusableShards() {
        final long kept = shards.createCommittedShard(tempDir);
        purgeDao.request(kept, TASK, STREAM);
        final long deleted = shards.createCommittedShard(tempDir);
        purgeDao.request(deleted, TASK, STREAM);
        shards.setStatus(deleted, IndexShardStatus.DELETED);
        final long corrupt = shards.createCommittedShard(tempDir);
        purgeDao.request(corrupt, TASK, STREAM);
        shards.setStatus(corrupt, IndexShardStatus.CORRUPT);
        final long neverOpened = shards.createCommittedShard(tempDir);
        purgeDao.request(neverOpened, TASK, STREAM);
        shards.clearCommitTime(neverOpened);
        shards.setStatus(neverOpened, IndexShardStatus.NEW);
        // No commit recorded, but its node may have died after committing and before recording it, so it may
        // hold documents that the purge must remove.
        final long noCommitRecorded = shards.createCommittedShard(tempDir);
        purgeDao.request(noCommitRecorded, TASK, STREAM);
        shards.clearCommitTime(noCommitRecorded);
        // And one that is open, whatever it has committed.
        final long open = shards.createCommittedShard(tempDir);
        purgeDao.request(open, TASK, STREAM);
        shards.clearCommitTime(open);
        shards.setWriter(open, WRITER_A);

        assertThat(purgeDao.deleteForUnusableShards()).isGreaterThanOrEqualTo(3);

        assertThat(purgeDao.findByShard(kept)).hasSize(1);
        assertThat(purgeDao.findByShard(noCommitRecorded)).hasSize(1);
        assertThat(purgeDao.findByShard(open)).hasSize(1);
        assertThat(purgeDao.findByShard(deleted)).isEmpty();
        assertThat(purgeDao.findByShard(corrupt)).isEmpty();
        assertThat(purgeDao.findByShard(neverOpened)).isEmpty();
    }

    @Test
    void testCountAndOldest() {
        final long shard = shards.createCommittedShard(tempDir);
        final long countBefore = purgeDao.count();
        purgeDao.request(shard, TASK, STREAM);

        assertThat(purgeDao.count()).isEqualTo(countBefore + 1);
        assertThat(purgeDao.findOldestCreateTimeMs().orElseThrow())
                .isLessThanOrEqualTo(purgeDao.fetch(shard, TASK).orElseThrow().createTimeMs());
    }
}
