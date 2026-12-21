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

package stroom.planb.impl.serde.count;

import stroom.planb.impl.serde.temporalkey.TemporalKey;
import stroom.query.language.functions.Values;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

/// Writes and reads values that hold a count for each time entry in a period, followed by the insert time.
///
/// @param <T> The type of a count.
public interface CountValuesSerde<T> {

    /// @param instant  The time of the value.
    /// @param value    The value.
    /// @param consumer Receives the new stored value, a heap segment.
    void newSingleValue(Instant instant,
                        long value,
                        Consumer<MemorySegment> consumer);

    /// @param existing The stored value to add to, which is not changed.
    /// @param instant  The time of the value.
    /// @param value    The value.
    /// @param consumer Receives the new stored value, a heap segment.
    void addSingleValue(MemorySegment existing,
                        Instant instant,
                        long value,
                        Consumer<MemorySegment> consumer);

    /// @param source      One stored value.
    /// @param destination Another stored value.
    /// @param consumer    Receives the merged value, a heap segment.
    void merge(MemorySegment source,
               MemorySegment destination,
               Consumer<MemorySegment> consumer);

    /// @param segment A stored value.
    /// @return The time it was last written.
    Instant readInsertTime(MemorySegment segment);

    /// @param instant A time.
    /// @param segment A stored value.
    /// @return The value for the entry holding the time.
    Long getVal(Instant instant,
                MemorySegment segment);

    /// @param key           The key of the stored value.
    /// @param segment       The stored value.
    /// @param valConverters Convert each entry to output values.
    /// @param consumer      Receives the values of each entry.
    void getValues(TemporalKey key,
                   MemorySegment segment,
                   List<ValConverter<T>> valConverters,
                   Consumer<Values> consumer);
}
