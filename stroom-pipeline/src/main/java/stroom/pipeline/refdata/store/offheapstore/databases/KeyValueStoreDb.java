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
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.offheapstore.KeyValueStoreKey;
import stroom.pipeline.refdata.store.offheapstore.RefDataLmdbEnv;
import stroom.pipeline.refdata.store.offheapstore.UID;
import stroom.pipeline.refdata.store.offheapstore.ValueStoreKey;
import stroom.pipeline.refdata.store.offheapstore.serdes.KeyValueStoreKeySerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.ValueStoreKeySerde;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import com.google.inject.assistedinject.Assisted;
import jakarta.inject.Inject;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.KeyRange;

import java.lang.foreign.MemorySegment;
import java.util.Iterator;
import java.util.Optional;
import java.util.function.BiConsumer;

/// Maps a map's key to the key of its value in the value store.
///
/// <pre>{@code
/// < mapUid ><key (Kryo string)> => < hashCode ><id>
/// }</pre>
public class KeyValueStoreDb
        extends AbstractLmdbDb<KeyValueStoreKey, ValueStoreKey>
        implements EntryStoreDb<KeyValueStoreKey> {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(KeyValueStoreDb.class);

    public static final String DB_NAME = "KeyValueStore";

    private final KeyValueStoreKeySerde keySerde;

    @Inject
    KeyValueStoreDb(@Assisted final RefDataLmdbEnv lmdbEnvironment,
                    final KeyValueStoreKeySerde keySerde,
                    final ValueStoreKeySerde valueSerde) {
        super(lmdbEnvironment.getEnvironment(), keySerde, valueSerde, DB_NAME);
        this.keySerde = keySerde;
        lmdbEnvironment.registerDatabases(this);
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

        KeyValueStoreDb create(final RefDataLmdbEnv lmdbEnvironment);
    }
}
