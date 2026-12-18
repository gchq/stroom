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
import stroom.lmdb.KeyConsumer;
import stroom.lmdb.LmdbTxn;
import stroom.lmdb.PutOutcome;
import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.StagingValue;
import stroom.pipeline.refdata.store.offheapstore.RefDataLmdbEnv;
import stroom.pipeline.refdata.store.offheapstore.ValueStoreKey;
import stroom.pipeline.refdata.store.offheapstore.ValueStoreMeta;
import stroom.pipeline.refdata.store.offheapstore.serdes.ValueStoreKeySerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.ValueStoreMetaSerde;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import com.google.inject.assistedinject.Assisted;
import jakarta.inject.Inject;
import org.lmdbjava.Cursor;
import org.lmdbjava.GetOp;
import org.lmdbjava.PutFlags;

import java.lang.foreign.MemorySegment;
import java.util.OptionalInt;

/// Holds the type and reference count of each value in the value store.
///
/// <pre>{@code
/// < hashCode ><id> => <typeId><referenceCount>
/// }</pre>
public class ValueStoreMetaDb extends AbstractLmdbDb<ValueStoreKey, ValueStoreMeta> {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ValueStoreMetaDb.class);

    private static final String DB_NAME = "ValueStoreMeta";

    private final ValueStoreMetaSerde valueSerde;

    @Inject
    public ValueStoreMetaDb(@Assisted final RefDataLmdbEnv lmdbEnvironment,
                            final ValueStoreKeySerde keySerde,
                            final ValueStoreMetaSerde valueSerde) {
        super(lmdbEnvironment.getEnvironment(), keySerde, valueSerde, DB_NAME);
        this.valueSerde = valueSerde;
        lmdbEnvironment.registerDatabases(this);
    }

    /// @param txn      The transaction.
    /// @param keyBytes A serialised [ValueStoreKey].
    /// @return The value's type, or null if there is no entry.
    public Byte getTypeId(final LmdbTxn txn, final MemorySegment keyBytes) {
        return getAsBytes(txn, keyBytes)
                .map(valueSerde::extractTypeId)
                .orElse(null);
    }

    /// @param txn      The transaction.
    /// @param keyBytes A serialised [ValueStoreKey].
    /// @return The value's reference count, if there is an entry.
    public OptionalInt getReferenceCount(final LmdbTxn txn, final MemorySegment keyBytes) {
        return getAsBytes(txn, keyBytes)
                .map(valueBytes -> OptionalInt.of(valueSerde.extractReferenceCount(valueBytes)))
                .orElseGet(OptionalInt::empty);
    }

    /// Creates the entry for a new value, with a reference count of one.
    ///
    /// @param writeTxn     The write transaction.
    /// @param keyBytes     A serialised [ValueStoreKey], which must not have an entry.
    /// @param refDataValue The value.
    public void createMetaEntryForValue(final LmdbTxn writeTxn,
                                        final MemorySegment keyBytes,
                                        final StagingValue refDataValue) {
        try (final Scratch.Frame frame = writeTxn.frame()) {
            final MemorySegment valueBytes = serializeValue(frame, new ValueStoreMeta(refDataValue.getTypeId()));
            final PutOutcome putOutcome = put(writeTxn, keyBytes, valueBytes, false);
            if (!putOutcome.isSuccess()) {
                throw new RuntimeException(LogUtil.message(
                        "Put failed for key [{}], value [{}], may be an entry already",
                        Segments.info(keyBytes),
                        refDataValue));
            }
        }
    }

    /// @param writeTxn The write transaction.
    /// @param keyBytes A serialised [ValueStoreKey], which must have an entry.
    public void incrementReferenceCount(final LmdbTxn writeTxn, final MemorySegment keyBytes) {
        final MemorySegment currValueBytes = getAsBytes(writeTxn, keyBytes)
                .orElseThrow(() -> new RuntimeException(LogUtil.message(
                        "Key {} not found in DB", Segments.info(keyBytes))));
        try (final Scratch.Frame frame = writeTxn.frame()) {
            final MemorySegment newValueBytes = valueSerde.cloneAndIncrementRefCount(currValueBytes, frame);
            final PutOutcome putOutcome = put(writeTxn, keyBytes, newValueBytes, true);
            if (!putOutcome.isSuccess()) {
                throw new RuntimeException(LogUtil.message("Put failed for key {}", Segments.info(keyBytes)));
            }
        }
    }

    /// Takes one reference off the value, deleting its entry if it was the last.
    ///
    /// @param writeTxn       The write transaction.
    /// @param keyBytes       A serialised [ValueStoreKey].
    /// @param onDeleteAction Called with the key if the entry is deleted.
    /// @return True if the entry was deleted or not found.
    public boolean deReferenceOrDeleteValue(final LmdbTxn writeTxn,
                                            final MemorySegment keyBytes,
                                            final KeyConsumer onDeleteAction) {
        LOGGER.trace(() -> LogUtil.message("deReferenceValue({}, {})", writeTxn, Segments.info(keyBytes)));

        try (final Cursor cursor = getLmdbDbi().openCursor(writeTxn.txn());
                final Scratch.Frame frame = writeTxn.frame()) {
            final boolean isFound = cursor.get(keyBytes, GetOp.MDB_SET_KEY);
            if (isFound) {
                final MemorySegment valueBytes = cursor.val();
                if (valueSerde.isLastReference(valueBytes)) {
                    LOGGER.trace(() -> LogUtil.message(
                            "Ref count is zero, deleting entry for key {}", Segments.info(keyBytes)));
                    cursor.delete();
                    onDeleteAction.accept(writeTxn, keyBytes);
                    return true;
                } else {
                    final MemorySegment newValueBytes = valueSerde.cloneAndDecrementRefCount(valueBytes, frame);
                    LOGGER.trace(() -> LogUtil.message(
                            "Updating entry ref count to {} for key {}",
                            valueSerde.extractReferenceCount(newValueBytes),
                            Segments.info(keyBytes)));
                    cursor.put(cursor.key(), newValueBytes, PutFlags.MDB_CURRENT);
                    return false;
                }
            } else {
                LOGGER.warn(() -> "Expected to find a valueStoreMetaDb entry found with key: "
                                  + Segments.info(keyBytes));
                return true;
            }
        }
    }

    public interface Factory {

        ValueStoreMetaDb create(final RefDataLmdbEnv lmdbEnvironment);
    }
}
