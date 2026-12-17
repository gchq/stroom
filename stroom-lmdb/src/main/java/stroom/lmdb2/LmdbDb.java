/*
 * Copyright 2024 Crown Copyright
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

package stroom.lmdb2;

import stroom.bytebuffer.ByteBufferUtils;
import stroom.lmdb.LmdbIteration;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlagSet;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.PutFlagSet;
import org.lmdbjava.Txn;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;


public class LmdbDb {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LmdbDb.class);
    private static final Charset DB_NAME_CHARSET = StandardCharsets.UTF_8;

    private final Env<ByteBuffer> env;
    private final Dbi<ByteBuffer> dbi;
    private final String name;
    private final Set<DbiFlags> dbiFlags;
    private final LmdbErrorHandler errorHandler;

    public LmdbDb(final Env<ByteBuffer> env,
                  final String name,
                  final Set<DbiFlags> dbiFlags,
                  final LmdbErrorHandler errorHandler) {
        this.env = env;
        this.name = name;
        this.dbiFlags = dbiFlags;
        this.errorHandler = errorHandler;

        try {
            dbi = env.dbiBuilder()
                    .name(convertDbName(name))
                    .defaultComparator()
                    .flags(DbiFlagSet.of(dbiFlags))
                    .open();
        } catch (final RuntimeException e) {
            errorHandler.error(e);
            throw e;
        }
    }

    /// Puts an entry with no put flags, overwriting any existing value for the key.
    ///
    /// @param writeTxn The write transaction.
    /// @param key      The key.
    /// @param val      The value.
    /// @return True if the entry was put.
    public boolean put(final WriteTxn writeTxn,
                       final ByteBuffer key,
                       final ByteBuffer val) {
        return put(writeTxn, key, val, PutFlagSet.empty());
    }

    /// Puts an entry with the supplied put flags.
    ///
    /// @param writeTxn The write transaction.
    /// @param key      The key.
    /// @param val      The value.
    /// @param flags    The put flags, e.g. a single [org.lmdbjava.PutFlags] value.
    /// @return True if the entry was put. False if `MDB_NOOVERWRITE` found an existing key,
    /// `MDB_NODUPDATA` found an existing key/value pair, or, with `MDB_APPEND`, the key was not
    /// after the last key in the database.
    public boolean put(final WriteTxn writeTxn,
                       final ByteBuffer key,
                       final ByteBuffer val,
                       final PutFlagSet flags) {
        try {
            return dbi.put(writeTxn.get(), key, val, flags);
        } catch (final RuntimeException e) {
            try {
                final String msg = LogUtil.message(
                        "Error putting key:\n{}\nval {}\nflags {}",
                        ByteBufferUtils.byteBufferInfo(key),
                        ByteBufferUtils.byteBufferInfo(val),
                        flags);
                error(msg, e);
            } catch (final RuntimeException e2) {
                error(e);
            }
            throw e;
        }
    }

    public ByteBuffer get(final AbstractTxn txn, final ByteBuffer key) {
        try {
            return dbi.get(txn.get(), key);
        } catch (final RuntimeException e) {
            try {
                final String msg = LogUtil.message("Error getting key: {}", ByteBufferUtils.byteBufferInfo(key));
                error(msg, e);
            } catch (final RuntimeException e2) {
                error(e);
            }
            throw e;
        }
    }

    private void read(final Consumer<Txn<ByteBuffer>> consumer) {
        try (final Txn<ByteBuffer> txn = env.txnRead()) {
            consumer.accept(txn);
        } catch (final RuntimeException e) {
            error(e);
            throw e;
        }
    }

    private <R> R readResult(final Function<Txn<ByteBuffer>, R> function) {
        try (final Txn<ByteBuffer> txn = env.txnRead()) {
            return function.apply(txn);
        } catch (final RuntimeException e) {
            error(e);
            throw e;
        }
    }

    public <R> R iterateResult(final AbstractTxn txn,
                               final KeyRange<ByteBuffer> keyRange,
                               final Function<Iterator<KeyVal<ByteBuffer>>, R> iteratorConsumer) {
        try (final CursorIterable<ByteBuffer> iterable = dbi.iterate(txn.get(), keyRange)) {
            try {
                final Iterator<KeyVal<ByteBuffer>> iterator = LmdbIteration.iterator(iterable);
                return iteratorConsumer.apply(iterator);
            } catch (final Throwable e) {
                error(e);
            }
        } catch (final Throwable e) {
            error(e);
        }
        return null;
    }

    public void iterate(final AbstractTxn txn,
                        final Consumer<Iterator<KeyVal<ByteBuffer>>> iteratorConsumer) {
        iterate(txn, KeyRange.all(), iteratorConsumer);
    }

    public void iterate(final AbstractTxn txn,
                        final KeyRange<ByteBuffer> keyRange,
                        final Consumer<Iterator<KeyVal<ByteBuffer>>> iteratorConsumer) {
        try (final CursorIterable<ByteBuffer> iterable = dbi.iterate(txn.get(), keyRange)) {
            try {
                final Iterator<KeyVal<ByteBuffer>> iterator = LmdbIteration.iterator(iterable);
                iteratorConsumer.accept(iterator);
            } catch (final Throwable e) {
                error(e);
            }
        } catch (final Throwable e) {
            error(e);
        }
    }

    /// Streams every entry, in key order. See [#stream(AbstractTxn, KeyRange)].
    ///
    /// @param txn The transaction to read in.
    /// @return The entries; close the stream before the transaction ends.
    public Stream<KeyVal<ByteBuffer>> stream(final AbstractTxn txn) {
        return stream(txn, KeyRange.all());
    }

    /// Streams the entries in a range, in range order, checking for thread interruption before each.
    ///
    /// The stream holds a cursor, so close it, e.g. with try-with-resources, before the transaction
    /// ends: lmdbjava throws when a read-only cursor is closed after its transaction. Each [KeyVal]
    /// is reused for the next entry.
    ///
    /// @param txn      The transaction to read in.
    /// @param keyRange The range of keys to read.
    /// @return The entries.
    public Stream<KeyVal<ByteBuffer>> stream(final AbstractTxn txn,
                                             final KeyRange<ByteBuffer> keyRange) {
        return LmdbIteration.stream(txn.get(), dbi, keyRange);
    }

    public boolean delete(final WriteTxn txn, final ByteBuffer key) {
        try {
            return dbi.delete(txn.get(), key);
        } catch (final RuntimeException e) {
            try {
                final String msg = LogUtil.message("Error deleting entry with key: {}",
                        ByteBufferUtils.byteBufferInfo(key));
                error(msg, e);
            } catch (final RuntimeException e2) {
                error(e);
            }
            throw e;
        }
    }

    public boolean delete(final WriteTxn txn, final ByteBuffer key, final ByteBuffer value) {
        try {
            return dbi.delete(txn.get(), key, value);
        } catch (final RuntimeException e) {
            try {
                final String msg = LogUtil.message(
                        "Error deleting entry with key:\n{}\nval {}",
                        ByteBufferUtils.byteBufferInfo(key),
                        ByteBufferUtils.byteBufferInfo(value));
                error(msg, e);
            } catch (final RuntimeException e2) {
                error(e);
            }
            throw e;
        }
    }

    public long count(final ReadTxn txn) {
        return dbi.stat(txn.get()).entries;
    }

    public long count() {
        return readResult(txn -> dbi.stat(txn).entries);
    }

    public void drop(final WriteTxn writeTxn) {
        try {
            dbi.drop(writeTxn.get());
        } catch (final RuntimeException e) {
            error(e);
            throw e;
        }
    }

    private void error(final Throwable e) {
        LOGGER.debug(e::getMessage, e);
        errorHandler.error(e);
    }

    private void error(final String msg, final Throwable e) {
        LOGGER.debug(msg, e);
        errorHandler.error(e);
    }

    public Dbi<ByteBuffer> getDbi() {
        return dbi;
    }

    @Override
    public String toString() {
        return "LmdbDb{" +
               "env=" + env +
               ", name='" + name + '\'' +
               ", dbiFlags=" + dbiFlags +
               '}';
    }

    /**
     * Converts a DB name {@link String} into byte[] form.
     * Null safe to allow for the un-named DB.
     */
    static byte[] convertDbName(final String dbName) {
        return NullSafe.get(dbName, str -> str.getBytes(DB_NAME_CHARSET));
//        if (dbName == null) {
//            return new byte[0];
//        } else {
//            return dbName.getBytes(DB_NAME_CHARSET);
//        }
    }

    /**
     * Converts a DB name byte[] into {@link String} form.
     * Null safe to allow for the un-named DB.
     */
    static String convertDbName(final byte[] dbNameBytes) {
        return NullSafe.get(dbNameBytes, bytes -> new String(bytes, DB_NAME_CHARSET));
    }
}
