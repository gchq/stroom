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

package stroom.pipeline.refdata.store.offheapstore;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;

import com.google.common.base.Preconditions;
import jakarta.validation.constraints.NotNull;

import java.lang.foreign.MemorySegment;
import java.util.HexFormat;

/// A unique id for a map definition, stored as [#UID_ARRAY_LENGTH] unsigned big-endian bytes, so
/// ids sort in LMDB in numeric order. A plain value: it holds no memory of its own.
public final class UID implements Comparable<UID> {

    public static final int UID_ARRAY_LENGTH = 4;
    public static final UnsignedBytes UNSIGNED_BYTES = UnsignedBytesInstances.ofLength(UID_ARRAY_LENGTH);

    /// The lowest id.
    public static final UID MIN_VALUE = new UID(0);

    private static final HexFormat HEX = HexFormat.of();

    private final long value;

    private UID(final long value) {
        this.value = value;
    }

    /// @param value The id, from 0 to 2^32 - 1.
    /// @return The id.
    public static UID of(final long value) {
        if (value < 0 || value > UNSIGNED_BYTES.getMaxVal()) {
            throw new IllegalArgumentException(
                    "UID must be from 0 to " + UNSIGNED_BYTES.getMaxVal() + ", not " + value);
        }
        return new UID(value);
    }

    /// @param byteValues The id's [#UID_ARRAY_LENGTH] bytes, most significant first.
    /// @return The id.
    public static UID ofBytes(final int... byteValues) {
        Preconditions.checkArgument(byteValues.length == UID_ARRAY_LENGTH);
        long value = 0;
        for (final int byteValue : byteValues) {
            value = (value << 8) | (byteValue & 0xFF);
        }
        return new UID(value);
    }

    /// @param segment Bytes holding an id.
    /// @param offset  Where the id starts.
    /// @return The id.
    public static UID read(final MemorySegment segment, final long offset) {
        return new UID(Segments.getUnsigned(segment, offset, UID_ARRAY_LENGTH));
    }

    /// @param reader Where to read the id. The reader is left after it.
    /// @return The id.
    public static UID read(final SegmentReader reader) {
        return new UID(reader.readUnsigned(UID_ARRAY_LENGTH));
    }

    /// @return The number of bytes an id takes.
    public static int length() {
        return UID_ARRAY_LENGTH;
    }

    /// @return The id as a number.
    public long getValue() {
        return value;
    }

    /// @return The id after this one.
    public UID next() {
        if (value >= UNSIGNED_BYTES.getMaxVal()) {
            throw new IllegalStateException("Can't increment UID " + value + " without overflowing");
        }
        return new UID(value + 1);
    }

    /// @param writer Where to write the id's bytes.
    public void write(final SegmentWriter writer) {
        writer.writeUnsigned(value, UID_ARRAY_LENGTH);
    }

    /// @param segment Where to write the id's bytes.
    /// @param offset  Where they start.
    public void write(final MemorySegment segment, final long offset) {
        Segments.putUnsigned(segment, offset, UID_ARRAY_LENGTH, value);
    }

    /// @return A new array of the id's bytes.
    public byte[] toBytes() {
        return UNSIGNED_BYTES.toBytes(value);
    }

    /// @return A new heap segment of the id's bytes.
    public MemorySegment toSegment() {
        return MemorySegment.ofArray(toBytes());
    }

    @Override
    public String toString() {
        return HEX.formatHex(toBytes()) + " (" + value + ")";
    }

    @Override
    public boolean equals(final Object o) {
        return this == o || (o instanceof final UID uid && value == uid.value);
    }

    @Override
    public int hashCode() {
        return Long.hashCode(value);
    }

    @Override
    public int compareTo(@NotNull final UID other) {
        return Long.compare(value, other.value);
    }
}
