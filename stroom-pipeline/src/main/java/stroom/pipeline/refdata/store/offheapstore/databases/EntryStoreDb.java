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

package stroom.pipeline.refdata.store.offheapstore.databases;

import stroom.lmdb.LmdbTxn;
import stroom.lmdb.PutOutcome;
import stroom.lmdb.segment.Scratch;
import stroom.pipeline.refdata.store.offheapstore.UID;

import java.lang.foreign.MemorySegment;
import java.util.Optional;

/// A database of entries, keyed by map and key or range, whose values are value store keys.
///
/// @param <K> The type of the key.
public interface EntryStoreDb<K> {

    /// @param frame Where the bytes go.
    /// @param key   The key.
    /// @return The key's bytes.
    MemorySegment serializeKey(Scratch.Frame frame, K key);

    /// @param writeTxn          The write transaction.
    /// @param keyBytes          The key's bytes.
    /// @param valueBytes        The value's bytes.
    /// @param overwriteExisting Whether to replace an existing entry with the same key.
    /// @param isAppending       Whether the key is known to go after every other.
    /// @return What happened.
    PutOutcome put(LmdbTxn writeTxn,
                   MemorySegment keyBytes,
                   MemorySegment valueBytes,
                   boolean overwriteExisting,
                   boolean isAppending);

    /// @param writeTxn The write transaction.
    /// @param keyBytes The key's bytes.
    /// @return Whether an entry was deleted.
    boolean delete(LmdbTxn writeTxn, MemorySegment keyBytes);

    /// @param txn      The transaction.
    /// @param keyBytes The key's bytes.
    /// @return The value's bytes, owned by LMDB, if there is an entry.
    Optional<MemorySegment> getAsBytes(LmdbTxn txn, MemorySegment keyBytes);

    /// @param txn The transaction.
    /// @return The highest map UID in the database, if it has any entries.
    Optional<UID> getMaxUid(LmdbTxn txn);
}
