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

package stroom.pipeline.refdata.store.offheapstore.databases;

import stroom.lmdb.AbstractLmdbDb;
import stroom.lmdb.EntryConsumer;
import stroom.lmdb.LmdbTxn;
import stroom.lmdb.PutOutcome;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.RefDataValue;
import stroom.pipeline.refdata.store.StagingValue;
import stroom.pipeline.refdata.store.ValueStoreHashAlgorithm;
import stroom.pipeline.refdata.store.offheapstore.RefDataLmdbEnv;
import stroom.pipeline.refdata.store.offheapstore.ValueStoreKey;
import stroom.pipeline.refdata.store.offheapstore.serdes.GenericRefDataValueSerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.ValueStoreKeySerde;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import com.google.common.base.Preconditions;
import com.google.inject.assistedinject.Assisted;
import jakarta.inject.Inject;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.KeyRange;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.util.Optional;

/// Holds each distinct value once, keyed by its hash and an id to tell apart values whose hashes
/// collide.
///
/// <pre>{@code
/// < hashCode ><id> => <value bytes>
/// }</pre>
public class ValueStoreDb extends AbstractLmdbDb<ValueStoreKey, RefDataValue> {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ValueStoreDb.class);

    public static final String DB_NAME = "ValueStore";

    private final ValueStoreKeySerde keySerde;
    private final GenericRefDataValueSerde valueSerde;
    private final ValueStoreHashAlgorithm valueStoreHashAlgorithm;

    @Inject
    public ValueStoreDb(@Assisted final RefDataLmdbEnv lmdbEnvironment,
                        final ValueStoreKeySerde keySerde,
                        final GenericRefDataValueSerde valueSerde,
                        final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        super(lmdbEnvironment.getEnvironment(), keySerde, valueSerde, DB_NAME);
        this.keySerde = keySerde;
        this.valueSerde = valueSerde;
        this.valueStoreHashAlgorithm = valueStoreHashAlgorithm;
        lmdbEnvironment.registerDatabases(this);
    }

    public ValueStoreHashAlgorithm getValueStoreHashAlgorithm() {
        return valueStoreHashAlgorithm;
    }

    /// @param txn                The transaction.
    /// @param valueStoreKeyBytes A serialised [ValueStoreKey], which must have an entry.
    /// @param newRefDataValue    A value.
    /// @return Whether the stored value is the same as the new one.
    public boolean areValuesEqual(final LmdbTxn txn,
                                  final MemorySegment valueStoreKeyBytes,
                                  final StagingValue newRefDataValue) {
        final long currentValueHashCode = ValueStoreKeySerde.extractValueHashCode(valueStoreKeyBytes);
        final long newValueHashCode = newRefDataValue.getValueHashCode();
        if (currentValueHashCode != newValueHashCode) {
            return false;
        } else {
            // Hashes match, so compare the values to be sure
            final MemorySegment currentValueBytes = getAsBytes(txn, valueStoreKeyBytes)
                    .orElseThrow(() -> new RuntimeException("The value should exist at this point"));
            final boolean areValuesEqual = Segments.contentEquals(
                    currentValueBytes, newRefDataValue.getValueBytes());
            if (!areValuesEqual) {
                LOGGER.debug("Hash collision");
            }
            return areValuesEqual;
        }
    }

    /// Gets the key of the value, putting the value with a new key if it is not already in the
    /// store.
    ///
    /// @param writeTxn              The write transaction.
    /// @param refDataValue          The value.
    /// @param allocator             Where the returned key goes.
    /// @param onExistingEntryAction Called if the value is already in the store.
    /// @param onNewEntryAction      Called if the value is new.
    /// @return The value's key, in memory from the allocator.
    public MemorySegment getOrCreateKey(final LmdbTxn writeTxn,
                                        final StagingValue refDataValue,
                                        final SegmentAllocator allocator,
                                        final EntryConsumer onExistingEntryAction,
                                        final EntryConsumer onNewEntryAction) {
        Preconditions.checkArgument(!writeTxn.isReadOnly(), "A write transaction is required");
        LOGGER.trace("getOrCreate called for refDataValue: {}", refDataValue);

        final MemorySegment valueBytes = refDataValue.getValueBytes();
        LOGGER.trace(() -> LogUtil.message("valueBytes: {}", Segments.info(valueBytes)));

        // Every key with the value's hash, holding the lowest id to start with
        final MemorySegment keyBytes = keySerde.write(allocator, ValueStoreKey.lowestKey(
                refDataValue.getValueHashCode()));
        final MemorySegment hashPrefix = ValueStoreKeySerde.getValueHashCodeSlice(keyBytes);

        boolean isValueInDb = false;
        boolean foundAnyEntry = false;
        int valuesCount = 0;
        short firstUnusedKeyId = -1;
        short firstUsedKeyId = -1;

        // Keys with the same hash are in id order. Look for our value amongst them, noting the
        // first gap in the ids in case we need a new one.
        try (final CursorIterable entries = iterate(writeTxn, KeyRange.prefix(hashPrefix))) {
            short lastKeyId = -1;
            for (final KeyVal entry : entries) {
                valuesCount++;
                final MemorySegment valueFromDb = entry.val();
                final MemorySegment keyFromDb = entry.key();
                final short thisKeyId = ValueStoreKeySerde.extractId(keyFromDb);

                if (firstUsedKeyId == -1) {
                    firstUsedKeyId = thisKeyId;
                }
                if (firstUnusedKeyId == -1 && firstUsedKeyId > ValueStoreKey.MIN_UNIQUE_ID) {
                    // The lowest id is free
                    firstUnusedKeyId = ValueStoreKey.MIN_UNIQUE_ID;
                } else if (firstUnusedKeyId == -1 && lastKeyId != -1) {
                    if (thisKeyId <= lastKeyId) {
                        throw new RuntimeException(LogUtil.message(
                                "thisKeyId [{}] should be greater than lastId [{}]", thisKeyId, lastKeyId));
                    }
                    if ((thisKeyId - lastKeyId) > 1) {
                        firstUnusedKeyId = (short) (lastKeyId + 1);
                    }
                }
                lastKeyId = thisKeyId;
                foundAnyEntry = true;

                // Keep the last key seen, as either our value's key or the one to go after
                MemorySegment.copy(keyFromDb, 0, keyBytes, 0, keyBytes.byteSize());

                if (Segments.contentEquals(valueBytes, valueFromDb)) {
                    isValueInDb = true;
                    LOGGER.trace("Found our value so incrementing its ref count and breaking out");
                    onExistingEntryAction.accept(writeTxn, keyFromDb, valueFromDb);
                    break;
                } else {
                    LOGGER.trace("Values are not equal, keep looking");
                }
            }
        }
        final int finalValuesCount = valuesCount;
        final boolean finalIsValueInDb = isValueInDb;
        LOGGER.trace(() -> LogUtil.message("isValueInMap: {}, valuesCount {}", finalIsValueInDb, finalValuesCount));

        if (isValueInDb) {
            LOGGER.trace("Found value");
        } else {
            if (!foundAnyEntry) {
                LOGGER.trace("no existing entry for this valueHashCode so use first uniqueId");
            } else if (firstUnusedKeyId != -1) {
                // Use the first gap in the ids
                ValueStoreKeySerde.updateId(keyBytes, firstUnusedKeyId);
            } else {
                // No gaps, so go after the last id
                ValueStoreKeySerde.incrementId(keyBytes);
            }
            final PutOutcome putOutcome = put(writeTxn, keyBytes, valueBytes, false);
            onNewEntryAction.accept(writeTxn, keyBytes, valueBytes);
            if (!putOutcome.isSuccess()) {
                throw new RuntimeException(LogUtil.message("Put failed for key: {}, value {}",
                        Segments.info(keyBytes),
                        Segments.info(valueBytes)));
            }
        }
        return keyBytes;
    }

    /// @param txn      The transaction.
    /// @param keyBytes A serialised [ValueStoreKey].
    /// @param typeId   The value's type.
    /// @return The value, whose bytes belong to LMDB, if there is one.
    public Optional<RefDataValue> get(final LmdbTxn txn,
                                      final MemorySegment keyBytes,
                                      final byte typeId) {
        return getAsBytes(txn, keyBytes)
                .map(valueBytes -> valueSerde.read(valueBytes, typeId));
    }

    public interface Factory {

        ValueStoreDb create(final RefDataLmdbEnv lmdbEnvironment);
    }
}
