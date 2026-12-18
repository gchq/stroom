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

package stroom.planb.impl.dao;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;

/// Records which lookup table entries are in use while a store is condensed or trimmed, then deletes
/// the rest.
public interface UsedLookupsRecorder {

    /// @param writer  The writer.
    /// @param segment The bytes of a key or value that may refer to a lookup.
    void recordUsed(LmdbWriter writer, MemorySegment segment);

    /// Deletes the lookup table entries that were not recorded as used.
    ///
    /// @param readTxn A read transaction to find the entries with.
    /// @param writer  The writer to delete them with.
    void deleteUnused(Txn readTxn, LmdbWriter writer);
}
