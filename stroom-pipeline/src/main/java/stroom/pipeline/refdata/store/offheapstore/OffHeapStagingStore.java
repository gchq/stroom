/*
 * Copyright 2023 Crown Copyright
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

import stroom.lmdb.AbstractLmdbDb;
import stroom.lmdb.LmdbEnv;
import stroom.lmdb.LmdbEnv.BatchingWriteTxn;
import stroom.lmdb.LmdbTxn;
import stroom.lmdb.PutOutcome;
import stroom.lmdb.UnSortedDupKey;
import stroom.lmdb.UnSortedDupKey.UnsortedDupKeyFactory;
import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.MapDefinition;
import stroom.pipeline.refdata.store.StagingValue;
import stroom.pipeline.refdata.store.offheapstore.databases.KeyValueStagingDb;
import stroom.pipeline.refdata.store.offheapstore.databases.RangeValueStagingDb;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.Range;

import org.lmdbjava.KeyRange;

import java.lang.foreign.MemorySegment;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A transient store to load the ref entries from a single stream into. The purpose of this is to
 * isolate the loading of data into the main ref store from all the XML processing work in the pipeline,
 * with the aim of doing the least work possible inside the main ref store write txn. Also, as the entries
 * in this store are in the same key order as the main store we can transfer them into the main store
 * in sorted key order which can speed up the load significantly.
 */
public class OffHeapStagingStore implements AutoCloseable {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(OffHeapStagingStore.class);

    private final LmdbEnv stagingLmdbEnv;
    private final KeyValueStagingDb keyValueStagingDb;
    private final RangeValueStagingDb rangeValueStagingDb;
    private final MapDefinitionUIDStore mapDefinitionUIDStore;
    private final Map<MapDefinition, UID> mapDefinitionToUIDMap = new HashMap<>();
    private final Map<UID, MapDefinition> uidToMapDefinitionMap = new HashMap<>();
    private final BatchingWriteTxn batchingWriteTxn;
    private final UnsortedDupKeyFactory<KeyValueStoreKey> keyValueStoreKeyFactory;
    private final UnsortedDupKeyFactory<RangeStoreKey> rangeStoreKeyFactory;
    private boolean isComplete = false;

    OffHeapStagingStore(final LmdbEnv stagingLmdbEnv,
                        final KeyValueStagingDb keyValueStagingDb,
                        final RangeValueStagingDb rangeValueStagingDb,
                        final MapDefinitionUIDStore mapDefinitionUIDStore) {
        this.stagingLmdbEnv = stagingLmdbEnv;
        this.keyValueStagingDb = keyValueStagingDb;
        this.rangeValueStagingDb = rangeValueStagingDb;
        this.mapDefinitionUIDStore = mapDefinitionUIDStore;

        // A batch size of 0 means it commits only when told to
        batchingWriteTxn = stagingLmdbEnv.openBatchingWriteTxn(0);

        // Use default byte length of 4 which gives us 4billion ids.
        keyValueStoreKeyFactory = UnSortedDupKey.createFactory(KeyValueStoreKey.class);
        rangeStoreKeyFactory = UnSortedDupKey.createFactory(RangeStoreKey.class);
    }

    /// Puts a key/value entry.
    ///
    /// @param mapDefinition The map.
    /// @param key           The key.
    /// @param stagingValue  The value.
    void put(final MapDefinition mapDefinition,
             final String key,
             final StagingValue stagingValue) {
        LOGGER.trace("put({}, {}, {}", mapDefinition, key, stagingValue);
        Objects.requireNonNull(mapDefinition);
        Objects.requireNonNull(key);
        checkComplete();

        // Get (or create) the UID from the main ref store to save us having to do this
        // later in the main ref store write txn
        final UID mapUid = getOrCreateUid(mapDefinition);
        final KeyValueStoreKey keyValueStoreKey = new KeyValueStoreKey(mapUid, key);
        final UnSortedDupKey<KeyValueStoreKey> wrappedKey = keyValueStoreKeyFactory.createUnsortedKey(keyValueStoreKey);
        doPut(wrappedKey, stagingValue, keyValueStagingDb);
    }

    /// Puts a range/value entry.
    ///
    /// @param mapDefinition The map.
    /// @param keyRange      The range.
    /// @param stagingValue  The value.
    void put(final MapDefinition mapDefinition,
             final Range<Long> keyRange,
             final StagingValue stagingValue) {
        LOGGER.trace("put({}, {}, {}", mapDefinition, keyRange, stagingValue);
        Objects.requireNonNull(mapDefinition);
        Objects.requireNonNull(keyRange);
        checkComplete();

        // Get (or create) the UID from the main ref store to save us having to do this
        // later in the main ref store write txn
        final UID mapUid = getOrCreateUid(mapDefinition);
        final RangeStoreKey rangeStoreKey = new RangeStoreKey(mapUid, keyRange);
        final UnSortedDupKey<RangeStoreKey> wrappedKey = rangeStoreKeyFactory.createUnsortedKey(rangeStoreKey);
        doPut(wrappedKey, stagingValue, rangeValueStagingDb);
    }

    private <K> void doPut(final K key,
                           final StagingValue stagingValue,
                           final AbstractLmdbDb<K, ?> stagingDb) {
        final MemorySegment valueBytes = stagingValue.getFullBytes();
        batchingWriteTxn.processBatchItem(writeTxn -> {
            // The batch may commit, which ends the txn and frees its scratch, so the key's bytes
            // live only for the put
            try (final Scratch.Frame frame = writeTxn.frame()) {
                putToStagingDb(writeTxn, stagingDb, stagingDb.serializeKey(frame, key), valueBytes);
            }
        });
    }

    private void putToStagingDb(final LmdbTxn writeTxn,
                                final AbstractLmdbDb<?, ?> stagingDb,
                                final MemorySegment keyBytes,
                                final MemorySegment valueBytes) {
        // Put directly without all the get/put stuff to determine what was there before. The keys
        // are unique, so any dups in the source data are kept as separate entries.
        try {
            final PutOutcome putOutcome = stagingDb.put(writeTxn, keyBytes, valueBytes, false, false);
            if (!putOutcome.isSuccess()) {
                throw new RuntimeException(LogUtil.message("Unsuccessful putOutcome {} putting entry to {}",
                        putOutcome, stagingDb.getDbName()));
            }
        } catch (final Exception e) {
            throw new RuntimeException(LogUtil.message("""
                            Error putting entry to staging store (db: {}): {}
                            keyBytes: {},
                            valueBytes: {}""",
                    stagingDb.getDbName(),
                    e.getMessage(),
                    Segments.info(keyBytes),
                    Segments.info(valueBytes)), e);
        }
    }

    /**
     * Call this when all puts have been carried out.
     */
    void completeLoad() {
        batchingWriteTxn.commit();
        batchingWriteTxn.close();
        isComplete = true;
    }

    /// Passes each key/value entry, in key order, to the consumer. The values' bytes belong to
    /// LMDB and are only valid during the call.
    ///
    /// @param entryStreamConsumer Receives each entry.
    void forEachKeyValueEntry(final Consumer<Entry<KeyValueStoreKey, StagingValue>> entryStreamConsumer) {
        stagingLmdbEnv.doWithReadTxn(readTxn ->
                keyValueStagingDb.forEachEntry(readTxn, KeyRange.all(), stagingEntry -> {
                    final KeyValueStoreKey key = stagingEntry.getKey().getKey();
                    final StagingValue stagingValue = stagingEntry.getValue();
                    entryStreamConsumer.accept(Map.entry(key, stagingValue));
                }));
    }

    /// Passes each range/value entry, in key order, to the consumer. The values' bytes belong to
    /// LMDB and are only valid during the call.
    ///
    /// @param entryStreamConsumer Receives each entry.
    void forEachRangeValueEntry(final Consumer<Entry<RangeStoreKey, StagingValue>> entryStreamConsumer) {
        stagingLmdbEnv.doWithReadTxn(readTxn ->
                rangeValueStagingDb.forEachEntry(readTxn, KeyRange.all(), stagingEntry -> {
                    final RangeStoreKey key = stagingEntry.getKey().getKey();
                    final StagingValue stagingValue = stagingEntry.getValue();
                    entryStreamConsumer.accept(Map.entry(key, stagingValue));
                }));
    }

    /// @param logEntryConsumer Receives a line for each entry of the store.
    public void logAllContents(final Consumer<String> logEntryConsumer) {
        Stream.of(keyValueStagingDb, rangeValueStagingDb)
                .forEach(lmdbDb ->
                        lmdbDb.logDatabaseContents(logEntryConsumer));
    }

    private void checkComplete() {
        if (isComplete) {
            throw new RuntimeException(LogUtil.message("OffHeapStagingStore is in a completed state"));
        }
    }

    private UID getOrCreateUid(final MapDefinition mapDefinition) {
        // get the UID for this mapDefinition, and as we should only have a handful of mapDefinitions
        // per loader it makes sense to cache the MapDefinition=>UID mappings on heap for quicker access.
        final UID uid = mapDefinitionToUIDMap.computeIfAbsent(mapDefinition, mapDef -> {
            LOGGER.trace("MapDefinition not found in local cache so getting it from the store, {}", mapDefinition);
            final UID uidFromStore = mapDefinitionUIDStore.getOrCreateUid(mapDef);
            // Add the reverse mapping
            uidToMapDefinitionMap.put(uidFromStore, mapDef);
            return uidFromStore;
        });
        LOGGER.trace("Using mapUid {} for {}", uid, mapDefinition);
        return uid;
    }

    @Override
    public void close() throws Exception {
        if (!batchingWriteTxn.isClosed()) {
            closeAndSwallow(batchingWriteTxn, "batchingWriteTxn");
        }
        stagingLmdbEnv.close();
        LOGGER.debug(() -> "Deleting reference data staging store from " + stagingLmdbEnv.getLocalDir());
        stagingLmdbEnv.delete();
    }

    List<String> getStagedMapNames() {
        return mapDefinitionToUIDMap.keySet()
                .stream()
                .map(MapDefinition::getMapName)
                .collect(Collectors.toList());
    }

    Set<UID> getStagedUids() {
        return new HashSet<>(mapDefinitionToUIDMap.values());
    }

    private void closeAndSwallow(final AutoCloseable autoCloseable, final String name) {
        if (autoCloseable != null) {
            try {
                autoCloseable.close();
            } catch (final Exception e) {
                LOGGER.error("Error closing {}: {}", name, e.getMessage(), e);
            }
        } else {
            LOGGER.debug("{} is null", name);
        }
    }

    MapDefinition getMapDefinition(final UID uid) {
        // If we know the uid then the mapping should already be in the map
        final MapDefinition mapDefinition = uidToMapDefinitionMap.get(uid);
        return Objects.requireNonNull(mapDefinition, () -> "We should have a mapDefinition for UID " + uid);
    }

    long getSizeOnDisk() {
        return stagingLmdbEnv.getSizeOnDisk();
    }
}
