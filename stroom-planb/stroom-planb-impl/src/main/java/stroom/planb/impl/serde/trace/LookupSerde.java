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

package stroom.planb.impl.serde.trace;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.planb.impl.dao.LmdbWriter;
import stroom.planb.impl.dao.PlanBEnv;

import org.lmdbjava.Txn;


/// Stores byte arrays either directly or through a lookup table, in a fixed or variable number of bytes.
/// Stores byte arrays either directly or through a lookup table, as one field among others in a value.
public interface LookupSerde {

    /// @param key The bytes to store.
    /// @return How many bytes storing them takes.
    int getStorageLength(byte[] key);

    /// @param txn    The transaction.
    /// @param reader Where to read the stored form from, at its offset; it is moved past it.
    /// @return The bytes it stands for.
    byte[] read(Txn txn, SegmentReader reader);

    /// @param txn    The transaction, a write transaction if lookups are used.
    /// @param key    The bytes to store.
    /// @param writer Where to write the stored form, at its offset.
    void write(Txn txn, byte[] key, SegmentWriter writer);

    /// @param reader Where to read the stored form from, at its offset; it is moved past it.
    /// @return Whether it refers to a lookup table.
    boolean usesLookup(SegmentReader reader);

    /// @param env The env of the store.
    /// @return The recorder of which lookups are in use.
    LookupsRecorder getLookupsRecorder(PlanBEnv env);

    /// Records the lookups that stored fields use, then deletes the rest.
    interface LookupsRecorder {

        /// @param writer The writer.
        /// @param reader Where to read a stored field from, at its offset; it is moved past it.
        void recordUsed(LmdbWriter writer, SegmentReader reader);

        /// Deletes the lookups that were not recorded as used.
        ///
        /// @param readTxn A read transaction to find them with.
        /// @param writer  The writer to delete them with.
        void deleteUnused(Txn readTxn, LmdbWriter writer);
    }
}
