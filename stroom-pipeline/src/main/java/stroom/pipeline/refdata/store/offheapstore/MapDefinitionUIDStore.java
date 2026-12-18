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
import stroom.pipeline.refdata.store.MapDefinition;
import stroom.pipeline.refdata.store.RefStreamDefinition;
import stroom.pipeline.refdata.store.offheapstore.databases.MapUidForwardDb;
import stroom.pipeline.refdata.store.offheapstore.databases.MapUidReverseDb;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import com.google.common.base.Preconditions;
import com.google.inject.assistedinject.Assisted;
import jakarta.inject.Inject;
import org.lmdbjava.KeyRange;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// A facade over [MapUidForwardDb] and [MapUidReverseDb], which must be changed together: each
/// [MapDefinition] has a [UID], and each UID its definition.
public class MapDefinitionUIDStore {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(MapDefinitionUIDStore.class);

    private final MapUidForwardDb mapUidForwardDb;
    private final MapUidReverseDb mapUidReverseDb;
    private final RefDataLmdbEnv lmdbEnv;

    @Inject
    MapDefinitionUIDStore(@Assisted final RefDataLmdbEnv lmdbEnv,
                          final MapUidForwardDb mapUidForwardDb,
                          final MapUidReverseDb mapUidReverseDb) {
        this.lmdbEnv = lmdbEnv;
        this.mapUidForwardDb = mapUidForwardDb;
        this.mapUidReverseDb = mapUidReverseDb;
    }

    /// @param mapDefinition A map.
    /// @return Its UID, if it has one, read in a new read transaction.
    Optional<UID> getUid(final MapDefinition mapDefinition) {
        return lmdbEnv.getWithReadTxn(txn ->
                getUid(txn, mapDefinition));
    }

    /// @param txn           The transaction.
    /// @param mapDefinition A map.
    /// @return Its UID, if it has one.
    Optional<UID> getUid(final LmdbTxn txn, final MapDefinition mapDefinition) {
        return mapUidForwardDb.get(txn, mapDefinition);
    }

    boolean exists(final MapDefinition mapDefinition) {
        return mapUidForwardDb.exists(mapDefinition);
    }

    /// @param writeTxn      The write transaction.
    /// @param mapDefinition A map.
    /// @return Its UID, created if it has none.
    UID getOrCreateUid(final LmdbTxn writeTxn,
                       final MapDefinition mapDefinition) {
        Preconditions.checkArgument(!writeTxn.isReadOnly(), "Must be a write transaction");

        try (final Scratch.Frame frame = writeTxn.frame()) {
            final MemorySegment mapDefinitionBytes = mapUidForwardDb.serializeKey(frame, mapDefinition);
            return mapUidForwardDb.getAsBytes(writeTxn, mapDefinitionBytes)
                    .map(uidBytes -> {
                        LOGGER.trace(() ->
                                LogUtil.message("Found existing UID {}", Segments.info(uidBytes)));
                        return UID.read(uidBytes, 0);
                    })
                    .orElseGet(() ->
                            createForwardReversePair(writeTxn, mapDefinitionBytes));
        }
    }

    /// @param mapDefinition A map.
    /// @return Its UID, created if it has none, in a new write transaction.
    UID getOrCreateUid(final MapDefinition mapDefinition) {
        return lmdbEnv.getWithWriteTxn(writeTxn ->
                getOrCreateUid(writeTxn, mapDefinition));
    }

    Optional<UID> get(final LmdbTxn txn, final MapDefinition mapDefinition) {
        return mapUidForwardDb.get(txn, mapDefinition);
    }

    Optional<MapDefinition> get(final LmdbTxn txn, final UID mapUid) {
        return mapUidReverseDb.get(txn, mapUid);
    }

    /// @return How many maps there are.
    public long getEntryCount() {
        final long entryCountForward = mapUidForwardDb.getEntryCount();
        final long entryCountReverse = mapUidReverseDb.getEntryCount();

        if (entryCountForward != entryCountReverse) {
            throw new RuntimeException(LogUtil.message("Entry counts don't match, forward {}, reverse {}",
                    entryCountForward, entryCountReverse));
        }
        return entryCountForward;
    }

    /// @param readTxn             The transaction.
    /// @param refStreamDefinition A stream.
    /// @return The UID of the stream's first map, if it has any.
    Optional<UID> getNextMapDefinition(final LmdbTxn readTxn,
                                       final RefStreamDefinition refStreamDefinition) {
        return mapUidForwardDb.getNextMapDefinition(readTxn, refStreamDefinition);
    }

    /// Deletes the map's forward and reverse entries.
    ///
    /// @param writeTxn The write transaction.
    /// @param mapUid   The map, which must exist.
    void deletePair(final LmdbTxn writeTxn,
                    final UID mapUid) {
        LOGGER.trace("deletePair({})", mapUid);
        try (final Scratch.Frame frame = writeTxn.frame()) {
            final MemorySegment uidBytes = mapUidReverseDb.serializeKey(frame, mapUid);
            final MemorySegment lmdbMapDefinitionBytes = mapUidReverseDb.getAsBytes(writeTxn, uidBytes)
                    .orElseThrow(() -> new RuntimeException(LogUtil.message(
                            "No entry exists for mapUid {}", mapUid)));
            // Copy it as a delete may change the page it is on
            final MemorySegment mapDefinitionBytes = frame.allocate(lmdbMapDefinitionBytes.byteSize());
            MemorySegment.copy(lmdbMapDefinitionBytes, 0, mapDefinitionBytes, 0, mapDefinitionBytes.byteSize());

            mapUidForwardDb.delete(writeTxn, mapDefinitionBytes);
            mapUidReverseDb.delete(writeTxn, uidBytes);
        }
    }

    void forEach(final LmdbTxn txn,
                 final Consumer<Entry<MapDefinition, UID>> entryConsumer) {
        mapUidForwardDb.forEachEntry(txn, KeyRange.all(), entryConsumer);
    }

    private UID createForwardReversePair(final LmdbTxn writeTxn,
                                         final MemorySegment mapDefinitionBytes) {
        LOGGER.trace(() -> LogUtil.message("Creating UID mappings for mapDefinition {}",
                Segments.info(mapDefinitionBytes)));

        final UID mapUid = mapUidReverseDb.getNextUid(writeTxn);
        try (final Scratch.Frame frame = writeTxn.frame()) {
            final MemorySegment uidBytes = mapUidReverseDb.serializeKey(frame, mapUid);
            mapUidReverseDb.putReverseEntry(writeTxn, uidBytes, mapDefinitionBytes);
            mapUidForwardDb.putForwardEntry(writeTxn, mapDefinitionBytes, uidBytes);
        }
        LOGGER.trace("Created UID mapping for {}", mapUid);
        return mapUid;
    }

    /// @param txn            The transaction.
    /// @param keyRange       The keys to visit.
    /// @param streamFunction Maps the stream of maps and UIDs to a result.
    /// @param <T>            The type of the result.
    /// @return The result.
    public <T> T streamEntries(final LmdbTxn txn,
                               final KeyRange keyRange,
                               final Function<Stream<Entry<MapDefinition, UID>>, T> streamFunction) {
        return mapUidForwardDb.streamEntries(txn, keyRange, streamFunction);
    }

    /// @param readTxn             The transaction.
    /// @param refStreamDefinition A stream.
    /// @return The names of the stream's maps.
    public Set<String> getMapNames(final LmdbTxn readTxn,
                                   final RefStreamDefinition refStreamDefinition) {
        return mapUidForwardDb.getMapDefinitions(readTxn, refStreamDefinition)
                .stream()
                .map(MapDefinition::getMapName)
                .collect(Collectors.toSet());
    }

    /// @param readTxn             The transaction.
    /// @param refStreamDefinition A stream.
    /// @return The stream's maps.
    public List<MapDefinition> getMapDefinitions(final LmdbTxn readTxn,
                                                 final RefStreamDefinition refStreamDefinition) {
        return mapUidForwardDb.getMapDefinitions(readTxn, refStreamDefinition);
    }

    public interface Factory {

        MapDefinitionUIDStore create(final RefDataLmdbEnv lmdbEnvironment);
    }
}
