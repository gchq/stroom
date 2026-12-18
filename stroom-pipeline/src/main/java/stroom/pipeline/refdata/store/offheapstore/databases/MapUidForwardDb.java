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
import stroom.lmdb.LmdbTxn;
import stroom.lmdb.PutOutcome;
import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.MapDefinition;
import stroom.pipeline.refdata.store.RefStreamDefinition;
import stroom.pipeline.refdata.store.offheapstore.RefDataLmdbEnv;
import stroom.pipeline.refdata.store.offheapstore.UID;
import stroom.pipeline.refdata.store.offheapstore.serdes.MapDefinitionSerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.UIDSerde;
import stroom.util.logging.LogUtil;

import com.google.inject.assistedinject.Assisted;
import jakarta.inject.Inject;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.KeyRange;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/// Maps a [MapDefinition] to its [UID].
public class MapUidForwardDb extends AbstractLmdbDb<MapDefinition, UID> {

    public static final String DB_NAME = "MapUidForward";

    @Inject
    public MapUidForwardDb(@Assisted final RefDataLmdbEnv lmdbEnvironment,
                           final MapDefinitionSerde keySerde,
                           final UIDSerde valueSerde) {
        super(lmdbEnvironment.getEnvironment(), keySerde, valueSerde, DB_NAME);
        lmdbEnvironment.registerDatabases(this);
    }

    /// @param txn      The transaction.
    /// @param keyBytes A serialised [MapDefinition].
    /// @return The UID's bytes, owned by LMDB, if there is one.
    public Optional<MemorySegment> getUID(final LmdbTxn txn, final MemorySegment keyBytes) {
        return getAsBytes(txn, keyBytes);
    }

    /// @param writeTxn           The write transaction.
    /// @param mapDefinitionBytes A serialised [MapDefinition], which must not be in the database.
    /// @param uidBytes           A serialised [UID].
    public void putForwardEntry(final LmdbTxn writeTxn,
                                final MemorySegment mapDefinitionBytes,
                                final MemorySegment uidBytes) {
        final PutOutcome putOutcome = put(writeTxn, mapDefinitionBytes, uidBytes, false);
        if (!putOutcome.isSuccess()) {
            throw new RuntimeException(LogUtil.message("Failed to put mapDefinition {}, uid {}",
                    Segments.info(mapDefinitionBytes),
                    Segments.info(uidBytes)));
        }
    }

    /// @param readTxn             The transaction.
    /// @param refStreamDefinition A stream.
    /// @return The UID of the first map of the stream, if it has any.
    public Optional<UID> getNextMapDefinition(final LmdbTxn readTxn,
                                              final RefStreamDefinition refStreamDefinition) {
        try (final Scratch.Frame frame = readTxn.frame()) {
            final KeyRange range = streamPrefixRange(frame, refStreamDefinition);
            try (final CursorIterable cursorIterable = iterate(readTxn, range)) {
                final Iterator<KeyVal> iterator = cursorIterable.iterator();
                if (iterator.hasNext()) {
                    return Optional.of(UID.read(iterator.next().val(), 0));
                } else {
                    return Optional.empty();
                }
            }
        }
    }

    /// @param readTxn             The transaction.
    /// @param refStreamDefinition A stream.
    /// @return The definitions of every map of the stream, in key order.
    public List<MapDefinition> getMapDefinitions(final LmdbTxn readTxn,
                                                 final RefStreamDefinition refStreamDefinition) {
        final List<MapDefinition> mapDefinitions = new ArrayList<>();
        try (final Scratch.Frame frame = readTxn.frame()) {
            forEachEntryAsBytes(readTxn, streamPrefixRange(frame, refStreamDefinition), (key, val) ->
                    mapDefinitions.add(deserializeKey(key)));
        }
        return mapDefinitions;
    }

    private KeyRange streamPrefixRange(final Scratch.Frame frame,
                                       final RefStreamDefinition refStreamDefinition) {
        // With no map name the key holds only the refStreamDefinition part, so it is the prefix of
        // every map of the stream
        final MapDefinition mapDefinitionWithNoMapName = new MapDefinition(refStreamDefinition);
        return KeyRange.prefix(serializeKey(frame, mapDefinitionWithNoMapName));
    }

    public interface Factory {

        MapUidForwardDb create(final RefDataLmdbEnv lmdbEnvironment);
    }
}
