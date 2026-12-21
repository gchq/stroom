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

import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransactionRollbackException;
import java.sql.SQLTransientConnectionException;

import static org.assertj.core.api.Assertions.assertThat;

class TestDatabaseErrors {

    @Test
    void testNoAnswer_connectionLostOrNotToBeHad() {
        assertThat(DatabaseErrors.isNoAnswer(wrapped(new SQLTransientConnectionException("no connection"))))
                .isTrue();
        assertThat(DatabaseErrors.isNoAnswer(wrapped(new SQLNonTransientConnectionException("closed")))).isTrue();
        assertThat(DatabaseErrors.isNoAnswer(wrapped(new SQLException("link failure", "08S01")))).isTrue();
    }

    @Test
    void testNoAnswer_rowBusy() {
        assertThat(DatabaseErrors.isNoAnswer(wrapped(new SQLException("lock wait", "HY000", 1205)))).isTrue();
        assertThat(DatabaseErrors.isNoAnswer(wrapped(new SQLTransactionRollbackException("deadlock")))).isTrue();
    }

    @Test
    void testNoAnswer_readOnlyWhileFailingOver() {
        // The old primary of a cluster refuses writes until the connection moves to the new one.
        assertThat(DatabaseErrors.isNoAnswer(wrapped(new SQLException(
                "The MySQL server is running with the --read-only option", "HY000", 1290)))).isTrue();
        assertThat(DatabaseErrors.isNoAnswer(wrapped(new SQLException(
                "Running in read-only mode", "HY000", 1836)))).isTrue();
    }

    @Test
    void testAnswered_errorsThatTryingAgainMayNeverCure() {
        assertThat(DatabaseErrors.isNoAnswer(wrapped(new SQLIntegrityConstraintViolationException(
                "duplicate", "23000", 1062)))).isFalse();
        assertThat(DatabaseErrors.isNoAnswer(wrapped(new SQLException("unknown column", "42S22", 1054))))
                .isFalse();
    }

    @Test
    void testNotOfTheDatabase_notNoAnswer() {
        assertThat(DatabaseErrors.isNoAnswer(new IllegalStateException("bug"))).isFalse();
        assertThat(DatabaseErrors.isNoAnswer(null)).isFalse();
    }

    @Test
    void testCauseChainThatLoops_answersWithoutHanging() {
        final RuntimeException first = new RuntimeException("first");
        final RuntimeException second = new RuntimeException("second", first);
        first.initCause(second);

        assertThat(DatabaseErrors.isNoAnswer(first)).isFalse();
    }

    // As a DAO throws it.
    private static RuntimeException wrapped(final SQLException e) {
        return new DataAccessException("SQL failed", e);
    }
}
