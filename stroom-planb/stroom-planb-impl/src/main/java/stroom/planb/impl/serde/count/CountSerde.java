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

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;

import java.lang.foreign.MemorySegment;

/// Writes and reads the counts held for one time entry of a count value.
///
/// @param <T> The type of a count.
public interface CountSerde<T> {

    /// Writes a first value at an offset.
    ///
    /// @param segment The value being built, writable.
    /// @param offset  Where the entry starts.
    /// @param value   The value.
    void put(MemorySegment segment, long offset, long value);

    /// Adds a value to the entry at an offset.
    ///
    /// @param segment The value being built, writable.
    /// @param offset  Where the entry starts.
    /// @param value   The value to add.
    void add(MemorySegment segment, long offset, long value);

    /// @param reader Where to read the entry from, at its offset.
    /// @return The entry.
    T get(SegmentReader reader);

    /// @param reader Where to read the entry from, at its offset.
    /// @return The entry's single value.
    long getVal(SegmentReader reader);

    /// Merges the next entry of two values into the next entry of an output.
    ///
    /// @param reader1 The first value, at the entry's offset.
    /// @param reader2 The second value, at the entry's offset.
    /// @param output  Where to write the merged entry, at its offset.
    void merge(SegmentReader reader1,
               SegmentReader reader2,
               SegmentWriter output);

    /// @return The number of bytes that the count serde occupies
    int length();
}
