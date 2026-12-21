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

package stroom.planb.impl.dao;

import stroom.lmdb.LmdbIteration;
import stroom.lmdb.segment.Segments;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class UidLookupDb {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UidLookupDb.class);

    private static final MemorySegment MAX_ID_KEY = MemorySegment.ofArray(new byte[]{0}).asReadOnly();

    private final String name;
    private final Dbi keyToUidDbi;
    private final Dbi uidToKeyDbi;
    private final Dbi infoDbi;
    private long maxId;
    private final UnsignedBytesFactory unsignedBytesFactory;

    public UidLookupDb(final PlanBEnv env,
                       final String name) {
        this(env, name, new VariableUnsignedBytesFactory());
    }

    public UidLookupDb(final PlanBEnv env,
                       final String name,
                       final UnsignedBytesFactory unsignedBytesFactory) {
        this.name = name;
        this.unsignedBytesFactory = unsignedBytesFactory;
        keyToUidDbi = env.openDbi(name + "-keyToUid", DbiFlags.MDB_CREATE);
        uidToKeyDbi = env.openDbi(name + "-uidToKey", DbiFlags.MDB_CREATE);
        infoDbi = env.openDbi(name + "-info", DbiFlags.MDB_CREATE);
        maxId = env.read(this::readMaxId);
    }

    public String getName() {
        return name;
    }

    private long readMaxId(final Txn txn) {
        long id = 0;
        try {
            final MemorySegment value = infoDbi.get(txn, MAX_ID_KEY);
            if (value != null) {
                id = value.get(Segments.BE_LONG, 0);
            }
        } catch (final Exception e) {
            LOGGER.debug(e::getMessage, e);
        }
        return id;
    }

    private void writeMaxId(final Txn txn, final long id) {
        final MemorySegment value = MemorySegment.ofArray(new byte[Long.BYTES]);
        value.set(Segments.BE_LONG, 0, id);
        infoDbi.put(txn, MAX_ID_KEY, value);
    }

    /// @param readTxn The transaction.
    /// @param uid     The bytes of a UID.
    /// @return The value the UID stands for, which may be LMDB's own memory.
    /// @throws IllegalStateException If there is no such UID.
    public MemorySegment getValue(final Txn readTxn,
                                  final MemorySegment uid) {
        final MemorySegment value = uidToKeyDbi.get(readTxn, uid);
        if (value == null) {
            throw new IllegalStateException("Unable to find value for UID: " + segmentToUid(uid));
        }
        return value;
    }

    /// @param readTxn The transaction.
    /// @param uid     A UID.
    /// @return The value the UID stands for, which may be LMDB's own memory.
    /// @throws IllegalStateException If there is no such UID.
    public MemorySegment getValue(final Txn readTxn,
                                  final long uid) {
        final MemorySegment value = uidToKeyDbi.get(readTxn, uidToSegment(uid));
        if (value == null) {
            throw new IllegalStateException("Unable to find value for UID: " + uid);
        }
        return value;
    }

    /// @param uid A UID.
    /// @return Its bytes as stored, in a heap segment.
    public MemorySegment uidToSegment(final long uid) {
        final UnsignedBytes unsignedBytes = unsignedBytesFactory.forValue(uid);
        final MemorySegment segment = MemorySegment.ofArray(new byte[unsignedBytes.length()]);
        Segments.putUnsigned(segment, 0, unsignedBytes.length(), uid);
        return segment;
    }

    private long segmentToUid(final MemorySegment segment) {
        final UnsignedBytes unsignedBytes = unsignedBytesFactory.ofLength(Math.toIntExact(segment.byteSize()));
        return Segments.getUnsigned(segment, 0, unsignedBytes.length());
    }

    /// Finds the UID of a value without adding it.
    ///
    /// @param readTxn    The transaction.
    /// @param value      The value.
    /// @param idConsumer Receives the UID's bytes, which may be LMDB's own memory, or empty if the
    ///                   value has none.
    /// @param <R>        The type of the result.
    /// @return What the consumer returns.
    public <R> R get(final Txn readTxn,
                     final MemorySegment value,
                     final Function<Optional<MemorySegment>, R> idConsumer) {
        final MemorySegment uid = keyToUidDbi.get(readTxn, value);
        return idConsumer.apply(Optional.ofNullable(uid));
    }

    /// Finds the UID of a value, adding the value if it has none.
    ///
    /// @param writeTxn   The write transaction.
    /// @param value      The value.
    /// @param idConsumer Receives the UID's bytes, in a heap segment, so they outlast later puts.
    /// @param <R>        The type of the result.
    /// @return What the consumer returns.
    public <R> R put(final Txn writeTxn,
                     final MemorySegment value,
                     final Function<MemorySegment, R> idConsumer) {
        KeyLength.check(value, Db.MAX_KEY_LENGTH);

        // See if we already have this key.
        final MemorySegment existingUid = keyToUidDbi.get(writeTxn, value);
        if (existingUid != null) {
            return idConsumer.apply(Segments.heapCopy(existingUid));

        } else {
            final long uid = ++maxId;
            final MemorySegment uidSegment = uidToSegment(uid);
            keyToUidDbi.put(writeTxn, value, uidSegment);
            uidToKeyDbi.put(writeTxn, uidSegment, value);
            writeMaxId(writeTxn, maxId);
            return idConsumer.apply(uidSegment);
        }
    }

    /// @param readTxn     The transaction.
    /// @param uidConsumer Receives the bytes of each UID, LMDB's own memory valid until the next step.
    public void forEachUid(final Txn readTxn, final Consumer<MemorySegment> uidConsumer) {
        LmdbIteration.forEach(readTxn, uidToKeyDbi, KeyRange.all(), (key, val) -> uidConsumer.accept(key));
    }

    /// Deletes a UID and the value it stands for.
    ///
    /// @param writeTxn The write transaction.
    /// @param uid      The bytes of the UID.
    public void deleteByUid(final Txn writeTxn, final MemorySegment uid) {
        // Copy the value, as it is LMDB's own memory, which the first delete may change.
        final MemorySegment value = Segments.heapCopy(uidToKeyDbi.get(writeTxn, uid));
        keyToUidDbi.delete(writeTxn, value);
        uidToKeyDbi.delete(writeTxn, uid);
    }

    public interface UnsignedBytesFactory {

        UnsignedBytes ofLength(int length);

        UnsignedBytes forValue(long value);
    }

    public static class VariableUnsignedBytesFactory implements UnsignedBytesFactory {

        @Override
        public UnsignedBytes ofLength(final int length) {
            return UnsignedBytesInstances.ofLength(length);
        }

        @Override
        public UnsignedBytes forValue(final long value) {
            return UnsignedBytesInstances.forValue(value);
        }
    }

    public static class StaticUnsignedBytesFactory implements UnsignedBytesFactory {

        private final UnsignedBytes unsignedBytes;

        public StaticUnsignedBytesFactory(final UnsignedBytes unsignedBytes) {
            this.unsignedBytes = unsignedBytes;
        }

        @Override
        public UnsignedBytes ofLength(final int length) {
            return unsignedBytes;
        }

        @Override
        public UnsignedBytes forValue(final long value) {
            return unsignedBytes;
        }
    }
}
