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

import org.jooq.exception.DataAccessException;
import org.jooq.exception.IntegrityConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransactionRollbackException;
import java.sql.SQLTransientConnectionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFaultyIndexShardDao {

    private final MockIndexShardDao store = new MockIndexShardDao();
    private final FaultyIndexShardDao faultyDao = new FaultyIndexShardDao(store);
    private final IndexShardDao dao = faultyDao.dao();
    private IndexShard shard;

    @BeforeEach
    void setUp() {
        shard = store.create(new IndexShardKey("index", AllPartition.INSTANCE), ShardNodes.sharedVolume(1),
                "node", "version");
    }

    @AfterEach
    void tearDown() {
        faultyDao.clear();
    }

    @Test
    void testPassesThrough() {
        assertThat(dao.fetch(shard.getId())).contains(shard);
    }

    @Test
    void testMethodFault_beforeTheCall() {
        faultyDao.method("setStatus").failNext(1, FaultyIndexShardDao::lockWaitTimeout);

        assertThatThrownBy(() -> dao.setStatus(shard.getId(), IndexShardStatus.OPENING))
                .isInstanceOf(DataAccessException.class);

        assertThat(store.fetch(shard.getId()).orElseThrow().getStatus()).isNotEqualTo(IndexShardStatus.OPENING);
        assertThat(dao.setStatus(shard.getId(), IndexShardStatus.OPENING)).isTrue();
    }

    @Test
    void testMethodAfterFault_workDoneButAnswerLost() {
        faultyDao.methodAfter("setStatus").failNext(1, FaultyIndexShardDao::connectionLost);

        assertThatThrownBy(() -> dao.setStatus(shard.getId(), IndexShardStatus.OPENING))
                .isInstanceOf(DataAccessException.class);

        assertThat(store.fetch(shard.getId()).orElseThrow().getStatus()).isEqualTo(IndexShardStatus.OPENING);
    }

    @Test
    void testAllFault_appliesToEveryMethod() {
        faultyDao.all().fail(FaultyIndexShardDao::databaseUnreachable);

        assertThatThrownBy(() -> dao.fetch(shard.getId())).hasCauseInstanceOf(SQLTransientConnectionException.class);
        assertThatThrownBy(() -> dao.isLeased(shard.getId()))
                .hasCauseInstanceOf(SQLTransientConnectionException.class);

        faultyDao.clear();
        assertThat(dao.fetch(shard.getId())).isPresent();
    }

    @Test
    void testUnknownMethod() {
        assertThatThrownBy(() -> faultyDao.method("noSuchMethod")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> faultyDao.methodAfter("noSuchMethod"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testProxyEquality() {
        assertThat(dao).isEqualTo(dao);
        assertThat(dao).isNotEqualTo(new FaultyIndexShardDao(store).dao());
        assertThat(dao.hashCode()).isEqualTo(dao.hashCode());
    }

    @Test
    void testErrorShapes() {
        assertThat(FaultyIndexShardDao.answeredError())
                .isInstanceOf(IntegrityConstraintViolationException.class)
                .cause()
                .isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(1062));
        assertThat(FaultyIndexShardDao.lockWaitTimeout().getCause())
                .isInstanceOfSatisfying(SQLTransactionRollbackException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(1205));
        assertThat(FaultyIndexShardDao.deadlock().getCause())
                .isInstanceOfSatisfying(SQLTransactionRollbackException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(1213));
        assertThat(FaultyIndexShardDao.connectionLost().getCause())
                .isInstanceOfSatisfying(SQLRecoverableException.class, e ->
                        assertThat(e.getSQLState()).isEqualTo("08S01"));
        assertThat(FaultyIndexShardDao.databaseUnreachable())
                .isNotInstanceOf(DataAccessException.class)
                .cause()
                .isInstanceOfSatisfying(SQLTransientConnectionException.class, e ->
                        assertThat(e.getSQLState()).isNull());
    }
}
