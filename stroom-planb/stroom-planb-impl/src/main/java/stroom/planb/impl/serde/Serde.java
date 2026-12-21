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

package stroom.planb.impl.serde;

import stroom.planb.impl.dao.LmdbWriter;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UsedLookupsRecorder;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.function.Consumer;

/// Writes values to, and reads them from, the bytes of LMDB keys or values.
///
/// Serdes write to heap segments, which lmdbjava copies into its own memory for each put or get, so
/// what they write stays valid for as long as anything holds it. What they read may be LMDB's own
/// memory, valid only until the transaction ends or, in a write transaction, the next put or delete.
///
/// @param <T> The type of the values.
public interface Serde<T> {

    UsedLookupsRecorder USED_LOOKUPS_RECORDER = new UsedLookupsRecorder() {
        @Override
        public void recordUsed(final LmdbWriter writer, final MemorySegment segment) {
        }

        @Override
        public void deleteUnused(final Txn readTxn, final LmdbWriter writer) {
        }
    };

    /// Serialises a value, writing to any lookup tables it uses.
    ///
    /// @param txn      The transaction, a write transaction if the serde uses lookups.
    /// @param value    The value.
    /// @param consumer Receives the bytes, a heap segment.
    void write(Txn txn, T value, Consumer<MemorySegment> consumer);

    /// Deserialises a value.
    ///
    /// @param txn     The transaction, to read any lookup tables with.
    /// @param segment The bytes, all of which belong to the value.
    /// @return The value.
    T read(Txn txn, MemorySegment segment);

    /// @param segment The bytes of a value.
    /// @return Whether the value refers to a lookup table.
    default boolean usesLookup(final MemorySegment segment) {
        return false;
    }

    /// @param env The env of the store.
    /// @return The recorder of which lookups are in use, for deleting the rest.
    default UsedLookupsRecorder getUsedLookupsRecorder(final PlanBEnv env) {
        return USED_LOOKUPS_RECORDER;
    }
}
