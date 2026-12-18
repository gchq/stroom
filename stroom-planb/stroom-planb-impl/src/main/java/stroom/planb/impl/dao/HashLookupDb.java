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
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.lmdb2.LmdbKeySequence;
import stroom.planb.impl.serde.hash.Hash;
import stroom.planb.impl.serde.hash.HashClashCount;
import stroom.planb.impl.serde.hash.HashFactory;

import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.KeyRange;
import org.lmdbjava.PutFlags;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class HashLookupDb {

    private final String name;
    private final Dbi dbi;
    private final LmdbKeySequence lmdbKeySequence;
    private final HashFactory hashFactory;
    private final HashClashCount hashClashCount;

    public HashLookupDb(final PlanBEnv env,
                        final HashFactory hashFactory,
                        final HashClashCount hashClashCount,
                        final String name) {
        this.name = name;
        this.hashFactory = hashFactory;
        this.hashClashCount = hashClashCount;
        lmdbKeySequence = new LmdbKeySequence();
        dbi = env.openDbi(name + "-hash", DbiFlags.MDB_CREATE);
    }

    public String getName() {
        return name;
    }

    /// @param readTxn The transaction.
    /// @param hashKey The bytes of a hash key.
    /// @return The value stored under it, which may be LMDB's own memory.
    /// @throws IllegalStateException If there is no such key.
    public MemorySegment getValue(final Txn readTxn,
                                  final MemorySegment hashKey) {
        final MemorySegment value = dbi.get(readTxn, hashKey);
        if (value == null) {
            final Hash hash = hashFactory.create(hashKey);
            throw new IllegalStateException("Unable to find value for hash: " + hash);
        }
        return value;
    }

    /// Finds the hash key of a value without adding it.
    ///
    /// @param readTxn    The transaction.
    /// @param bytes      The value.
    /// @param idConsumer Receives the hash key, or empty if the value is not stored.
    /// @param <R>        The type of the result.
    /// @return What the consumer returns.
    public <R> R get(final Txn readTxn,
                     final byte[] bytes,
                     final Function<Optional<MemorySegment>, R> idConsumer) {
        return get(readTxn, MemorySegment.ofArray(bytes), idConsumer);
    }

    /// Finds the hash key of a value without adding it.
    ///
    /// @param readTxn    The transaction.
    /// @param value      The value.
    /// @param idConsumer Receives the hash key, which may be LMDB's own memory, or empty if the value
    ///                   is not stored.
    /// @param <R>        The type of the result.
    /// @return What the consumer returns.
    public <R> R get(final Txn readTxn,
                     final MemorySegment value,
                     final Function<Optional<MemorySegment>, R> idConsumer) {
        final MemorySegment hashKey = hashKey(value);

        // First try to get direct.
        final MemorySegment stored = dbi.get(readTxn, hashKey);
        if (stored != null && Segments.contentEquals(stored, value)) {
            return idConsumer.apply(Optional.of(hashKey));
        } else {
            // We didn't manage to get directly then search for the key.
            return lmdbKeySequence.find(
                    dbi,
                    readTxn,
                    hashKey,
                    value,
                    val -> Segments.contentEquals(val, value),
                    match -> idConsumer.apply(Optional.ofNullable(match.foundKey())));
        }
    }

    /// Finds the hash key of a value, adding the value if it is not stored.
    ///
    /// @param writeTxn   The write transaction.
    /// @param bytes      The value.
    /// @param idConsumer Receives the hash key, in a heap segment, so it outlasts later puts.
    /// @param <R>        The type of the result.
    /// @return What the consumer returns.
    public <R> R put(final Txn writeTxn,
                     final byte[] bytes,
                     final Function<MemorySegment, R> idConsumer) {
        return put(writeTxn, MemorySegment.ofArray(bytes), idConsumer);
    }

    /// Finds the hash key of a value, adding the value if it is not stored.
    ///
    /// @param writeTxn   The write transaction.
    /// @param value      The value.
    /// @param idConsumer Receives the hash key, in a heap segment, so it outlasts later puts.
    /// @param <R>        The type of the result.
    /// @return What the consumer returns.
    public <R> R put(final Txn writeTxn,
                     final MemorySegment value,
                     final Function<MemorySegment, R> idConsumer) {
        final MemorySegment hashKey = hashKey(value);

        // See if we can find the existing KV pair.
        return lmdbKeySequence.find(
                dbi,
                writeTxn,
                hashKey,
                value,
                val -> Segments.contentEquals(val, value),
                match -> {
                    final MemorySegment foundKey = match.foundKey();
                    if (foundKey == null) {
                        // If there is 0 sequence number then just put.
                        if (match.nextSequenceNumber() == 0) {
                            if (!dbi.put(writeTxn, hashKey, value, PutFlags.MDB_NOOVERWRITE)) {
                                throw new RuntimeException("Unable to put");
                            }
                            return idConsumer.apply(hashKey);
                        }

                        // If we didn't find the item then insert it with a new sequence number.
                        return putAtNewSequenceNumber(
                                writeTxn,
                                hashKey,
                                value,
                                match.nextSequenceNumber(),
                                idConsumer);
                    }

                    return idConsumer.apply(Segments.heapCopy(foundKey));
                });
    }

    private MemorySegment hashKey(final MemorySegment value) {
        final Hash hash = hashFactory.create(value);
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, hash.len());
        hash.write(writer);
        return writer.toSegment();
    }

    private <R> R putAtNewSequenceNumber(final Txn writeTxn,
                                         final MemorySegment hashKey,
                                         final MemorySegment value,
                                         final long sequenceNumber,
                                         final Function<MemorySegment, R> idConsumer) {
        // We must have had a hash clash here because we didn't find a row for the key even
        // though the db contains the key hash.
        hashClashCount.increment();

        final MemorySegment sequenceKey = lmdbKeySequence.addSequenceNumber(
                hashKey,
                hashFactory.hashLength(),
                sequenceNumber,
                Segments.HEAP_ALLOCATOR);
        if (!dbi.put(writeTxn, sequenceKey, value, PutFlags.MDB_NOOVERWRITE)) {
            throw new RuntimeException("Unable to put at sequence " + sequenceNumber);
        }
        return idConsumer.apply(sequenceKey);
    }

    /// @param readTxn     The transaction.
    /// @param keyConsumer Receives each hash key, LMDB's own memory valid until the next step.
    public void forEachHash(final Txn readTxn, final Consumer<MemorySegment> keyConsumer) {
        LmdbIteration.forEach(readTxn, dbi, KeyRange.all(), (key, val) -> keyConsumer.accept(key));
    }

    /// @param writeTxn The write transaction.
    /// @param key      The hash key to delete.
    public void deleteByHash(final Txn writeTxn, final MemorySegment key) {
        dbi.delete(writeTxn, key);
    }
}
