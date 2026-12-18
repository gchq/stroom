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

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.Optional;
import java.util.function.Function;

/// A [Serde] for keys, which can also make a key for a lookup without writing to any lookup tables.
///
/// @param <T> The type of the keys.
public interface KeySerde<T> extends Serde<T> {

    /// Makes the bytes of a key to look up, without adding to any lookup tables it uses.
    ///
    /// @param txn      The transaction.
    /// @param value    The key.
    /// @param function Receives the bytes, a heap segment, or empty if the key cannot be in the store
    ///                 because a lookup table does not hold it.
    /// @param <R>      The type of the result.
    /// @return What the function returns.
    <R> R toKeyForGet(Txn txn, T value, Function<Optional<MemorySegment>, R> function);
}
