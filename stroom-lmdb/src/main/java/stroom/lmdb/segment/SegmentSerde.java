/*
 * Copyright 2026 Crown Copyright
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

package stroom.lmdb.segment;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;

/// Converts values to and from the bytes Stroom stores in LMDB, as [MemorySegment]s. Replaces
/// `stroom.lmdb.serde.Serde`, whose `ByteBuffer`s need filling and flipping: a writer and reader
/// keep their own offsets instead. The bytes must be the same as the `ByteBuffer` serde wrote, so
/// stores written before still read.
///
/// @param <T> The type of value.
public interface SegmentSerde<T> {

    /// How many bytes a writer allocates at first, unless a serde says otherwise.
    long DEFAULT_INITIAL_CAPACITY = 64;

    /// Writes the value after whatever the writer has written already.
    ///
    /// @param writer Where to write.
    /// @param value  The value.
    void write(SegmentWriter writer, T value);

    /// Reads a value from the reader's offset, leaving the reader after it.
    ///
    /// @param reader Where to read.
    /// @return The value.
    T read(SegmentReader reader);

    /// @param segment The bytes of one value.
    /// @return The value.
    default T read(final MemorySegment segment) {
        return read(new SegmentReader(segment));
    }

    /// @param allocator Where the bytes go, usually a [Scratch.Frame].
    /// @param value     The value.
    /// @return The value's bytes.
    default MemorySegment write(final SegmentAllocator allocator, final T value) {
        final SegmentWriter writer = new SegmentWriter(allocator, initialCapacity());
        write(writer, value);
        return writer.toSegment();
    }

    /// @return How many bytes to allocate at first for one value, ideally enough for most.
    default long initialCapacity() {
        return DEFAULT_INITIAL_CAPACITY;
    }
}
