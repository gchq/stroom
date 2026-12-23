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
import org.jooq.exception.IntegrityConstraintViolationException;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransactionRollbackException;
import java.sql.SQLTransientConnectionException;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// Wraps a shard DAO, e.g. [stroom.index.mock.MockIndexShardDao], so that any of its methods fails, hangs or is
/// slow on demand, by method name. A fault applies either before the call, when the database does nothing, or
/// after it, when the database has done the work but the caller never hears so, as when a connection is lost
/// before the reply arrives. Its errors are made the way MySQL gives them through jOOQ and Stroom's connection
/// pool, so that code telling an answered error from no answer is tested against what it would meet.
final class FaultyIndexShardDao implements InvocationHandler {

    private final IndexShardDao delegate;
    private final IndexShardDao proxy;
    private final Map<String, Fault> faults = new ConcurrentHashMap<>();
    private final Map<String, Fault> afterFaults = new ConcurrentHashMap<>();
    // One fault for every method, applied before the method's own, e.g. for the database being down.
    private final Fault all = new Fault();

    /// @param delegate The DAO that does the work when no fault stops it.
    FaultyIndexShardDao(final IndexShardDao delegate) {
        this.delegate = delegate;
        this.proxy = (IndexShardDao) Proxy.newProxyInstance(
                IndexShardDao.class.getClassLoader(),
                new Class<?>[]{IndexShardDao.class},
                this);
    }

    /// @return The DAO to give the code under test.
    IndexShardDao dao() {
        return proxy;
    }

    /// @param methodName The name of a method of [IndexShardDao], which covers all its overloads.
    /// @return The method's fault, applied before the database does anything.
    /// @throws IllegalArgumentException If the DAO has no method of that name.
    Fault method(final String methodName) {
        return faults.computeIfAbsent(checkMethod(methodName), name -> new Fault());
    }

    /// @param methodName The name of a method of [IndexShardDao], which covers all its overloads.
    /// @return The method's fault applied after the database has done the work, whose answer is then lost.
    /// @throws IllegalArgumentException If the DAO has no method of that name.
    Fault methodAfter(final String methodName) {
        return afterFaults.computeIfAbsent(checkMethod(methodName), name -> new Fault());
    }

    /// @return The fault applied to every method.
    Fault all() {
        return all;
    }

    /// Lets every call through, and lets hung calls go on.
    void clear() {
        all.clear();
        faults.values().forEach(Fault::clear);
        afterFaults.values().forEach(Fault::clear);
    }

    @Override
    public Object invoke(final Object proxy, final Method method, final Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            return switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> "FaultyIndexShardDao(" + delegate + ")";
            };
        }
        all.apply();
        apply(faults, method);
        final Object result;
        try {
            result = method.invoke(delegate, args);
        } catch (final InvocationTargetException e) {
            throw e.getCause();
        }
        apply(afterFaults, method);
        return result;
    }

    /// @return An error the database answered, e.g. a broken constraint, which trying again won't cure. jOOQ
    /// gives its own subclass for SQL state class 23.
    static DataAccessException answeredError() {
        final SQLException cause = new SQLIntegrityConstraintViolationException(
                "Duplicate entry '1' for key 'PRIMARY'", "23000", 1062);
        return new IntegrityConstraintViolationException(message(cause), cause);
    }

    /// @return A lock-wait timeout, which is no answer: the row was busy.
    static DataAccessException lockWaitTimeout() {
        return wrap(new SQLTransactionRollbackException(
                "Lock wait timeout exceeded; try restarting transaction", "40001", 1205));
    }

    /// @return A deadlock, which is no answer: the transaction was chosen to give way.
    static DataAccessException deadlock() {
        return wrap(new SQLTransactionRollbackException(
                "Deadlock found when trying to get lock; try restarting transaction", "40001", 1213));
    }

    /// @return A connection lost during a statement, which is no answer: the statement may or may not have been
    /// done. MySQL's driver gives a `CommunicationsException`, which is an [SQLRecoverableException].
    static DataAccessException connectionLost() {
        return wrap(new SQLRecoverableException("Communications link failure", "08S01", 0));
    }

    /// @return No connection to be had from the pool, as when the database is down, which is no answer. The
    /// pool gives an [SQLTransientConnectionException] with no SQL state, which Stroom's `JooqUtil` wraps in a
    /// plain [RuntimeException], not a [DataAccessException].
    static RuntimeException databaseUnreachable() {
        final SQLException cause = new SQLTransientConnectionException(
                "stroom - Connection is not available, request timed out after 30000ms.");
        return new RuntimeException(cause.getMessage(), cause);
    }

    // As jOOQ wraps every SQLException it meets.
    private static DataAccessException wrap(final SQLException e) {
        return new DataAccessException(message(e), e);
    }

    private static String message(final SQLException e) {
        return "SQL [update index_shard ...]; " + e.getMessage();
    }

    private static void apply(final Map<String, Fault> faults, final Method method) {
        final Fault fault = faults.get(method.getName());
        if (fault != null) {
            fault.apply();
        }
    }

    private static String checkMethod(final String methodName) {
        final boolean known = Arrays.stream(IndexShardDao.class.getMethods())
                .anyMatch(method -> method.getName().equals(methodName));
        if (!known) {
            throw new IllegalArgumentException("IndexShardDao has no method " + methodName);
        }
        return methodName;
    }
}
