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
import stroom.lmdb.LmdbEnv.BatchingWriteTxn;
import stroom.lmdb.LmdbTxn;
import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.offheapstore.RangeStoreKey;
import stroom.pipeline.refdata.store.offheapstore.RefDataLmdbEnv;
import stroom.pipeline.refdata.store.offheapstore.UID;
import stroom.pipeline.refdata.store.offheapstore.ValueStoreKey;
import stroom.pipeline.refdata.store.offheapstore.serdes.RangeStoreKeySerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.RangeStoreKeySerde.CompareResult;
import stroom.pipeline.refdata.store.offheapstore.serdes.ValueStoreKeySerde;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.Range;

import com.google.inject.assistedinject.Assisted;
import jakarta.inject.Inject;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.KeyRange;

import java.lang.foreign.MemorySegment;
import java.util.Iterator;
import java.util.Optional;
import java.util.function.BiConsumer;

/// Maps a map's range to the key of its value in the value store.
///
/// <pre>{@code
/// < mapUid ><rangeFromInc><rangeToExc> => < hashCode ><id>
/// }</pre>
///
/// Ranges of a map must not overlap.
public class RangeStoreDb
        extends AbstractLmdbDb<RangeStoreKey, ValueStoreKey>
        implements EntryStoreDb<RangeStoreKey> {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RangeStoreDb.class);

    public static final String DB_NAME = "RangeStore";

    private final RangeStoreKeySerde keySerde;
    private final ValueStoreKeySerde valueSerde;

    @Inject
    public RangeStoreDb(@Assisted final RefDataLmdbEnv lmdbEnvironment,
                        final RangeStoreKeySerde keySerde,
                        final ValueStoreKeySerde valueSerde) {
        super(lmdbEnvironment.getEnvironment(), keySerde, valueSerde, DB_NAME);
        this.keySerde = keySerde;
        this.valueSerde = valueSerde;
        lmdbEnvironment.registerDatabases(this);
    }

    /// @param txn              The transaction.
    /// @param mapDefinitionUid The map.
    /// @param key              The key to find the range of.
    /// @return The value store key of the range holding the key, if there is one.
    public Optional<ValueStoreKey> get(final LmdbTxn txn,
                                       final UID mapDefinitionUid,
                                       final long key) {
        return getAsBytes(txn, mapDefinitionUid, key)
                .map(valueSerde::read);
    }

    /// @param txn              The transaction.
    /// @param mapDefinitionUid The map.
    /// @param key              The key to find the range of.
    /// @return The bytes, owned by LMDB, of the value store key of the range holding the key, if
    /// there is one.
    public Optional<MemorySegment> getAsBytes(final LmdbTxn txn,
                                              final UID mapDefinitionUid,
                                              final long key) {
        LOGGER.trace(() -> "get called for " + mapDefinitionUid + ", key " + key);

        // We want the range with the highest start at or below the key, so scan backwards from the
        // key with the highest possible end. The first entry found is the only candidate.
        try (final Scratch.Frame frame = txn.frame()) {
            final RangeStoreKey startRangeStoreKey = new RangeStoreKey(
                    mapDefinitionUid, new Range<>(key, Long.MAX_VALUE));
            final KeyRange keyRange = KeyRange.builder()
                    .reverse()
                    .startInclusive(serializeKey(frame, startRangeStoreKey))
                    .build();
            LOGGER.trace(() -> "Using startRangeStoreKey [" + startRangeStoreKey + "]");

            try (final CursorIterable cursorIterable = iterate(txn, keyRange)) {
                final Iterator<KeyVal> iterator = cursorIterable.iterator();
                if (iterator.hasNext()) {
                    final KeyVal keyVal = iterator.next();
                    final MemorySegment keyBytes = keyVal.key();
                    final CompareResult compareResult = RangeStoreKeySerde.isKeyInRange(
                            keyBytes, mapDefinitionUid, key);
                    LOGGER.trace(() -> LogUtil.message("keyBytes {}, compareResult {}",
                            Segments.info(keyBytes), compareResult));
                    if (CompareResult.IN_RANGE.equals(compareResult)) {
                        LOGGER.trace(() -> "key " + key + " is in the range, found the required value");
                        return Optional.of(keyVal.val());
                    }
                }
            }
        }
        LOGGER.trace(() -> "Value not found for " + mapDefinitionUid + ", key " + key);
        return Optional.empty();
    }

    /// @param txn              The transaction.
    /// @param mapDefinitionUid The map.
    /// @return Whether the map has any entries.
    public boolean containsMapDefinition(final LmdbTxn txn, final UID mapDefinitionUid) {
        LOGGER.trace(() -> "containsMapDefinition called for " + mapDefinitionUid);
        try (final CursorIterable cursorIterable = iterate(txn, KeyRange.prefix(mapDefinitionUid.toSegment()))) {
            return cursorIterable.iterator().hasNext();
        }
    }

    /// Deletes every entry of the map, in batches, committing after each full batch and at the end.
    ///
    /// @param batchingWriteTxn The batching write transaction.
    /// @param mapUid           The map whose entries to delete.
    /// @param entryConsumer    Receives each entry before it is deleted.
    public void deleteMapEntries(final BatchingWriteTxn batchingWriteTxn,
                                 final UID mapUid,
                                 final EntryConsumer entryConsumer) {
        LOGGER.debug("deleteMapEntries(..., {}, ...)", mapUid);
        final MemorySegment mapPrefix = mapUid.toSegment();
        final KeyRange singleMapUidKeyRange = KeyRange.prefix(mapPrefix);
        boolean isComplete = false;
        int totalCount = 0;

        // We need the outer loop as the inner loop may reach batch full state part way through
        // and break out. After the inner loop we commit the txn, so the iterable has to be re-created.
        while (!isComplete) {
            boolean foundMatchingEntry = false;
            final LmdbTxn writeTxn = batchingWriteTxn.getTxn();
            try (final CursorIterable cursorIterable = iterate(writeTxn, singleMapUidKeyRange)) {
                boolean didBreakOutEarly = false;
                int batchCount = 0;
                final Iterator<KeyVal> iterator = cursorIterable.iterator();
                while (iterator.hasNext()) {
                    final KeyVal keyVal = iterator.next();
                    LOGGER.trace(() -> LogUtil.message("Entry {} {}",
                            Segments.info(keyVal.key()),
                            Segments.info(keyVal.val())));
                    foundMatchingEntry = true;
                    // Pass the found kv pair from this entry to the consumer.
                    // Consumer MUST not hold on to the key/value references as they can change
                    // once the cursor is closed or moves position
                    entryConsumer.accept(writeTxn, keyVal.key(), keyVal.val());
                    iterator.remove();
                    batchCount++;
                    // Can't use batchingWriteTxn.commitIfRequired() as the commit would close
                    // the txn which then causes an error in the cursorIterable auto close
                    if (batchingWriteTxn.incrementBatchCount()) {
                        didBreakOutEarly = true;
                        break;
                    }
                }
                if (foundMatchingEntry) {
                    isComplete = !didBreakOutEarly;
                    totalCount += batchCount;
                    LOGGER.debug("Deleted {} {} entries this iteration, total deleted: {}",
                            batchCount, DB_NAME, totalCount);
                } else {
                    isComplete = true;
                }
            }
            if (foundMatchingEntry) {
                // Force the commit as we either have a full batch or we have finished.
                // We may now have a partial purge committed, but we are still under write
                // lock so no other threads can purge or load and there is a lock on the
                // ref stream.
                LOGGER.debug("Committing, totalCount {}", totalCount);
                batchingWriteTxn.commit();
            } else {
                LOGGER.debug("No entry found since last commit, not committing, totalCount {}",
                        totalCount);
            }
        }
    }

    /// @param mapUid  The map.
    /// @param readTxn The transaction.
    /// @return How many entries the map has.
    public long getEntryCount(final UID mapUid, final LmdbTxn readTxn) {
        long cnt = 0;
        try (final CursorIterable cursorIterable = iterate(readTxn, KeyRange.prefix(mapUid.toSegment()))) {
            for (final KeyVal ignored : cursorIterable) {
                cnt++;
            }
        }
        return cnt;
    }

    /// Passes the raw bytes of each entry of the map, in key order, to the consumer.
    ///
    /// @param txn              The transaction to read in.
    /// @param mapUid           The map whose entries to visit.
    /// @param keyValueConsumer Receives each key and value. They belong to LMDB and are only valid
    ///                         during the call, so copy them to keep them.
    public void forEachEntryAsBytes(final LmdbTxn txn,
                                    final UID mapUid,
                                    final BiConsumer<MemorySegment, MemorySegment> keyValueConsumer) {
        forEachEntryAsBytes(txn, KeyRange.prefix(mapUid.toSegment()), keyValueConsumer);
    }

    @Override
    public Optional<UID> getMaxUid(final LmdbTxn txn) {
        try (final CursorIterable iterable = iterate(txn, KeyRange.allBackward())) {
            final Iterator<KeyVal> iterator = iterable.iterator();
            if (iterator.hasNext()) {
                return Optional.of(keySerde.extractUid(iterator.next().key()));
            } else {
                return Optional.empty();
            }
        }
    }

    public interface Factory {

        RangeStoreDb create(final RefDataLmdbEnv lmdbEnvironment);
    }
}
