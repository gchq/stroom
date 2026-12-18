/*
 * Copyright 2018 Crown Copyright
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

package stroom.pipeline.refdata.store.offheapstore;

import stroom.lmdb.LmdbTxn;
import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.RefDataValue;
import stroom.pipeline.refdata.store.StagingValue;
import stroom.pipeline.refdata.store.ValueStoreHashAlgorithm;
import stroom.pipeline.refdata.store.offheapstore.databases.ValueStoreDb;
import stroom.pipeline.refdata.store.offheapstore.databases.ValueStoreMetaDb;
import stroom.util.logging.LogUtil;

import com.google.inject.assistedinject.Assisted;
import jakarta.inject.Inject;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.util.Optional;
import java.util.OptionalInt;

/// A facade over [ValueStoreDb] and [ValueStoreMetaDb], which must be changed together: each value
/// is held once, with a type and a count of the entries referring to it.
public class ValueStore {

    private final RefDataLmdbEnv lmdbEnv;
    private final ValueStoreDb valueStoreDb;
    private final ValueStoreMetaDb valueStoreMetaDb;

    @Inject
    ValueStore(@Assisted final RefDataLmdbEnv lmdbEnv,
               final ValueStoreDb valueStoreDb,
               final ValueStoreMetaDb valueStoreMetaDb) {
        this.lmdbEnv = lmdbEnv;
        this.valueStoreDb = valueStoreDb;
        this.valueStoreMetaDb = valueStoreMetaDb;
    }

    /// Gets the key of the value, adding the value if it is new, and adds a reference to it.
    ///
    /// @param writeTxn     The write transaction.
    /// @param allocator    Where the returned key goes.
    /// @param stagingValue The value.
    /// @return The value's key.
    MemorySegment getOrCreateKey(final LmdbTxn writeTxn,
                                 final SegmentAllocator allocator,
                                 final StagingValue stagingValue) {
        return valueStoreDb.getOrCreateKey(
                writeTxn,
                stagingValue,
                allocator,
                (txn, keyBytes, valueBytes) ->
                        valueStoreMetaDb.incrementReferenceCount(txn, keyBytes),
                (txn, keyBytes, valueBytes) ->
                        valueStoreMetaDb.createMetaEntryForValue(txn, keyBytes, stagingValue));
    }

    /// @param txn           The transaction.
    /// @param valueStoreKey The value's key.
    /// @return The value, whose bytes belong to LMDB, if there is one.
    public Optional<RefDataValue> get(final LmdbTxn txn,
                                      final ValueStoreKey valueStoreKey) {
        try (final Scratch.Frame frame = txn.frame()) {
            return get(txn, valueStoreDb.serializeKey(frame, valueStoreKey));
        }
    }

    /// @param txn                The transaction.
    /// @param valueStoreKeyBytes The value's key.
    /// @return The value's bytes, owned by LMDB, if there is one.
    public Optional<MemorySegment> getAsBytes(final LmdbTxn txn,
                                              final MemorySegment valueStoreKeyBytes) {
        return valueStoreDb.getAsBytes(txn, valueStoreKeyBytes);
    }

    /// @param txn                The transaction.
    /// @param valueStoreKeyBytes The value's key.
    /// @return The value, whose bytes belong to LMDB, if there is one.
    public Optional<RefDataValue> get(final LmdbTxn txn,
                                      final MemorySegment valueStoreKeyBytes) {
        // Lookup the type so we know how to read the value
        final Byte optTypeId = valueStoreMetaDb.getTypeId(txn, valueStoreKeyBytes);
        if (optTypeId != null) {
            final Optional<RefDataValue> optRefDataValue = valueStoreDb.get(txn, valueStoreKeyBytes, optTypeId);
            if (optRefDataValue.isEmpty()) {
                throw new RuntimeException("Value should have associated meta record, data likely corrupt");
            }
            return optRefDataValue;
        } else {
            return Optional.empty();
        }
    }

    /// @param txn      The transaction.
    /// @param keyBytes The value's key.
    /// @return How many entries refer to the value, if there is one.
    public OptionalInt getReferenceCount(final LmdbTxn txn,
                                         final MemorySegment keyBytes) {
        return valueStoreMetaDb.getReferenceCount(txn, keyBytes);
    }

    /// @param txn           The transaction.
    /// @param valueStoreKey The value's key.
    /// @return How many entries refer to the value, if there is one.
    public OptionalInt getReferenceCount(final LmdbTxn txn,
                                         final ValueStoreKey valueStoreKey) {
        try (final Scratch.Frame frame = txn.frame()) {
            return valueStoreMetaDb.getReferenceCount(txn, valueStoreDb.serializeKey(frame, valueStoreKey));
        }
    }

    /// @param txn      The transaction.
    /// @param keyBytes The value's key.
    /// @return The value's type, or null if there is no value.
    public Byte getTypeId(final LmdbTxn txn,
                          final MemorySegment keyBytes) {
        return valueStoreMetaDb.getTypeId(txn, keyBytes);
    }

    boolean areValuesEqual(final LmdbTxn txn,
                           final MemorySegment valueStoreKeyBytes,
                           final StagingValue stagingValue) {
        return valueStoreDb.areValuesEqual(txn, valueStoreKeyBytes, stagingValue);
    }

    /// Takes a reference off the value, deleting it if it was the last.
    ///
    /// @param writeTxn           The write transaction.
    /// @param valueStoreKeyBytes The value's key.
    /// @return True if the value was deleted or not found.
    boolean deReferenceOrDeleteValue(final LmdbTxn writeTxn,
                                     final MemorySegment valueStoreKeyBytes) {
        return valueStoreMetaDb.deReferenceOrDeleteValue(
                writeTxn,
                valueStoreKeyBytes,
                (writeTxn2, keyBytes) -> {
                    try {
                        valueStoreDb.delete(writeTxn2, keyBytes);
                    } catch (final Exception e) {
                        throw new RuntimeException(LogUtil.message(
                                "Error deleting value entry for value key: {}",
                                Segments.info(keyBytes)), e);
                    }
                });
    }

    /// @param txn                The transaction.
    /// @param valueStoreKeyBytes The value's key.
    /// @return The value's type and bytes, owned by LMDB, if there is one.
    Optional<TypedSegment> getTypedValueBytes(final LmdbTxn txn,
                                              final MemorySegment valueStoreKeyBytes) {
        final Byte optTypeId = valueStoreMetaDb.getTypeId(txn, valueStoreKeyBytes);
        if (optTypeId != null) {
            final MemorySegment valueBytes = valueStoreDb.getAsBytes(txn, valueStoreKeyBytes)
                    .orElseThrow(() -> new RuntimeException(
                            "If we have a meta entry we should also have a value entry, data may be corrupted"));
            return Optional.of(new TypedSegment(optTypeId, valueBytes));
        } else {
            return Optional.empty();
        }
    }

    ValueStoreHashAlgorithm getValueStoreHashAlgorithm() {
        return valueStoreDb.getValueStoreHashAlgorithm();
    }

    long getEntryCount() {
        return valueStoreMetaDb.getEntryCount();
    }

    /// @param txn The transaction.
    /// @return How many values there are.
    public long getEntryCount(final LmdbTxn txn) {
        return valueStoreMetaDb.getEntryCount(txn);
    }

    public interface Factory {

        ValueStore create(final RefDataLmdbEnv lmdbEnvironment);
    }
}
