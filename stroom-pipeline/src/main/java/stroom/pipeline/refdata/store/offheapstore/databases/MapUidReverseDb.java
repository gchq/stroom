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
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.MapDefinition;
import stroom.pipeline.refdata.store.offheapstore.RefDataLmdbEnv;
import stroom.pipeline.refdata.store.offheapstore.UID;
import stroom.pipeline.refdata.store.offheapstore.serdes.MapDefinitionSerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.UIDSerde;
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

/// Maps a [UID] back to its [MapDefinition].
public class MapUidReverseDb extends AbstractLmdbDb<UID, MapDefinition> {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(MapUidReverseDb.class);

    public static final String DB_NAME = "MapUidBackward";

    @Inject
    public MapUidReverseDb(@Assisted final RefDataLmdbEnv lmdbEnvironment,
                           final UIDSerde keySerde,
                           final MapDefinitionSerde valueSerde) {
        super(lmdbEnvironment.getEnvironment(), keySerde, valueSerde, DB_NAME);
        lmdbEnvironment.registerDatabases(this);
    }

    /// @param txn The transaction.
    /// @return One more than the highest UID in the database, or the lowest UID if it is empty.
    public UID getNextUid(final LmdbTxn txn) {
        // scan backwards over all entries to find the first (i.e. highest) key
        try (final CursorIterable cursorIterable = iterate(txn, KeyRange.allBackward())) {
            final Iterator<KeyVal> iterator = cursorIterable.iterator();
            if (iterator.hasNext()) {
                final MemorySegment highestUidBytes = iterator.next().key();
                LOGGER.trace(() -> LogUtil.message("highestKey: {}", Segments.info(highestUidBytes)));
                return UID.read(highestUidBytes, 0).next();
            } else {
                return UID.MIN_VALUE;
            }
        }
    }

    /// @param writeTxn           The write transaction.
    /// @param uidBytes           A serialised [UID], which must not be in the database.
    /// @param mapDefinitionBytes A serialised [MapDefinition].
    public void putReverseEntry(final LmdbTxn writeTxn,
                                final MemorySegment uidBytes,
                                final MemorySegment mapDefinitionBytes) {
        final PutOutcome putOutcome = put(writeTxn, uidBytes, mapDefinitionBytes, false);
        if (!putOutcome.isSuccess()) {
            throw new RuntimeException(LogUtil.message("Failed to put mapDefinition {}, uid {}",
                    Segments.info(mapDefinitionBytes),
                    Segments.info(uidBytes)));
        }
    }

    public interface Factory {

        MapUidReverseDb create(final RefDataLmdbEnv lmdbEnvironment);
    }
}
