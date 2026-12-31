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

import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransactionRollbackException;
import java.sql.SQLTransientConnectionException;
import java.util.Set;

/// Tells a database that gave no answer from one that answered with an error (D4). A record goes on trying
/// for as long as the database gives no answer, as the row is still this node's to change. An answered error
/// counts towards making the slot replaceable, as trying again may never cure it.
final class DatabaseErrors {

    // MySQL's lock wait timeout and deadlock, which mean the row was busy rather than that the change is wrong,
    // and its refusals to write while read only, as a primary is while a cluster fails over to another, after
    // which the change is taken.
    private static final Set<Integer> BUSY_ERROR_CODES = Set.of(1205, 1213, 1290, 1836);

    private DatabaseErrors() {
    }

    /// Says whether a failure means that the database gave no answer: a lock wait timeout, a deadlock, a
    /// refusal to write while read only, a lost connection or no connection to be had.
    ///
    /// @param failure The failure, as thrown by a DAO.
    /// @return True if it is no answer, false if the database answered with an error, or the failure is not
    /// of the database at all.
    static boolean isNoAnswer(final Throwable failure) {
        Throwable cause = failure;
        // Bounded, in case a chain of causes loops.
        for (int depth = 0; cause != null && depth < 20; depth++) {
            if (cause instanceof final SQLException sqlException && isNoAnswer(sqlException)) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private static boolean isNoAnswer(final SQLException e) {
        if (e instanceof SQLTransientConnectionException
            || e instanceof SQLNonTransientConnectionException
            || e instanceof SQLRecoverableException) {
            return true;
        }
        if (e instanceof SQLTransactionRollbackException || BUSY_ERROR_CODES.contains(e.getErrorCode())) {
            return true;
        }
        // SQL state class 08 is a connection exception.
        final String sqlState = e.getSQLState();
        return sqlState != null && sqlState.startsWith("08");
    }
}
