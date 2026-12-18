/*
 * Copyright 2025 Crown Copyright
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

package stroom.planb.impl.dao.trace;

import stroom.lmdb.LmdbIteration;
import stroom.planb.impl.dao.AbstractDb;
import stroom.planb.impl.dao.HashClashCommitRunnable;
import stroom.planb.impl.dao.LmdbWriter;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.shared.StateSettings;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.EntryConsumer;
import org.lmdbjava.KeyRange;
import org.lmdbjava.PutFlagSet;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.function.Function;

public class PathwaysDb implements AutoCloseable {

    protected static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AbstractDb.class);

    protected final PlanBEnv env;
    protected final SimpleDb processingStatus;
    protected final SimpleDb pathways;

    private PathwaysDb(final PlanBEnv env) {
        this.env = env;

        // Two plain key/value DBIs, created on first open. Unlike AbstractDb there is no stored schema
        // to read back and validate, because neither key nor value goes through a versioned serde.
        processingStatus = new SimpleDb(
                env,
                env.openDbi("processing-status", DbiFlags.MDB_CREATE),
                PutFlagSet.empty());
        pathways = new SimpleDb(
                env,
                env.openDbi("pathways", DbiFlags.MDB_CREATE),
                PutFlagSet.empty());
    }

    public SimpleDb getProcessingStatus() {
        return processingStatus;
    }

    public SimpleDb getPathways() {
        return pathways;
    }

    public LmdbWriter createWriter() {
        return env.createWriter();
    }

    /**
     * Closes the LMDB environment. Must be called before the directory the env lives in is
     * deleted, and after any writers created from this instance have been closed.
     */
    @Override
    public void close() {
        env.close();
    }

    public static PathwaysDb create(final Path path,
                                    final boolean readOnly) {
        final StateSettings settings = new StateSettings.Builder().build();
        final HashClashCommitRunnable hashClashCommitRunnable = new HashClashCommitRunnable();
        final PlanBEnv env = new PlanBEnv(path,
                settings.getMaxStoreSize(),
                20,
                readOnly,
                hashClashCommitRunnable);
        try {
            return new PathwaysDb(env);
        } catch (final RuntimeException e) {
            // Close the env if we get any exceptions to prevent them staying open.
            try {
                env.close();
            } catch (final Exception e2) {
                LOGGER.debug(LogUtil.message("message={}", e.getMessage()), e);
            }
            throw e;
        }
    }


    public static class SimpleDb {

        private final PlanBEnv env;
        private final Dbi dbi;
        private final PutFlagSet putFlags;

        public SimpleDb(final PlanBEnv env,
                        final Dbi dbi,
                        final PutFlagSet putFlags) {
            this.env = env;
            this.dbi = dbi;
            this.putFlags = putFlags;
        }

        public void insert(final LmdbWriter writer, final MemorySegment key, final MemorySegment value) {
            final Txn writeTxn = writer.getWriteTxn();
            dbi.put(writeTxn, key, value, putFlags);
            writer.tryCommit();
        }

        public void iterate(final EntryConsumer consumer) {
            env.read(txn -> {
                iterate(txn, consumer);
                return null;
            });
        }

        public void iterate(final Txn txn,
                            final EntryConsumer consumer) {
            LmdbIteration.forEach(txn, dbi, KeyRange.all(), consumer);
        }

        /// @param txn           The transaction.
        /// @param key           The key.
        /// @param valueFunction Receives the value, LMDB's own memory valid only within the call, or null.
        /// @param <R>           The type of the result.
        /// @return What the function returns.
        public <R> R get(final Txn txn,
                         final MemorySegment key,
                         final Function<MemorySegment, R> valueFunction) {
            return valueFunction.apply(dbi.get(txn, key));
        }

        /// @param key           The key.
        /// @param valueFunction Receives the value, LMDB's own memory valid only within the call, or null.
        /// @param <R>           The type of the result.
        /// @return What the function returns.
        public <R> R get(final MemorySegment key,
                         final Function<MemorySegment, R> valueFunction) {
            return env.read(readTxn -> get(readTxn, key, valueFunction));
        }
    }
}
