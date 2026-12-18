/*
 * Copyright 2016 Crown Copyright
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

package stroom.lmdb;

import java.lang.foreign.MemorySegment;

/// Passes behaviour into methods that work on LMDB database entries.
@FunctionalInterface
public interface EntryConsumer {

    /// Accepts the key and value of an entry. They belong to LMDB, so must not be changed or used
    /// after the call.
    ///
    /// @param txn        The current transaction.
    /// @param keyBytes   The entry's key.
    /// @param valueBytes The entry's value.
    void accept(LmdbTxn txn, MemorySegment keyBytes, MemorySegment valueBytes);

    /// @return A consumer that does nothing.
    static EntryConsumer doNothingConsumer() {
        return (txn, keyBytes, valueBytes) -> {
        };
    }
}
