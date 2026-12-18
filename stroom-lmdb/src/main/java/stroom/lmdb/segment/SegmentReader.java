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
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/// Reads a [MemorySegment] from start to end, keeping its own offset in place of a `ByteBuffer`'s
/// position. Multi-byte values are big-endian, as Stroom stores them, and need no alignment. Each
/// read is checked against the segment's bounds and, for a segment LMDB returned, against its
/// transaction still being open.
public final class SegmentReader {

    private final MemorySegment segment;
    private long offset;

    /// @param segment The segment to read, from its start.
    public SegmentReader(final MemorySegment segment) {
        this.segment = Objects.requireNonNull(segment);
    }

    /// @return The segment being read.
    public MemorySegment segment() {
        return segment;
    }

    /// @return The offset of the next byte to read.
    public long offset() {
        return offset;
    }

    /// @param offset The offset of the next byte to read, from 0 to the segment's size.
    /// @return This reader.
    public SegmentReader offset(final long offset) {
        Objects.checkIndex(offset, segment.byteSize() + 1);
        this.offset = offset;
        return this;
    }

    /// @return How many bytes are left to read.
    public long remaining() {
        return segment.byteSize() - offset;
    }

    /// @return Whether any bytes are left to read.
    public boolean hasRemaining() {
        return offset < segment.byteSize();
    }

    /// @param count How many bytes to skip.
    /// @return This reader.
    public SegmentReader skip(final long count) {
        return offset(offset + count);
    }

    /// @return The next byte.
    public byte readByte() {
        final byte value = segment.get(ValueLayout.JAVA_BYTE, offset);
        offset += Byte.BYTES;
        return value;
    }

    /// @return The next two bytes as a big-endian short.
    public short readShort() {
        final short value = segment.get(Segments.BE_SHORT, offset);
        offset += Short.BYTES;
        return value;
    }

    /// @return The next four bytes as a big-endian int.
    public int readInt() {
        final int value = segment.get(Segments.BE_INT, offset);
        offset += Integer.BYTES;
        return value;
    }

    /// @return The next eight bytes as a big-endian long.
    public long readLong() {
        final long value = segment.get(Segments.BE_LONG, offset);
        offset += Long.BYTES;
        return value;
    }

    /// @return The next four bytes as a big-endian float, as [java.nio.ByteBuffer#getFloat] reads it.
    public float readFloat() {
        return Float.intBitsToFloat(readInt());
    }

    /// @return The next eight bytes as a big-endian double, as [java.nio.ByteBuffer#getDouble] reads it.
    public double readDouble() {
        return Double.longBitsToDouble(readLong());
    }

    /// Reads an unsigned big-endian number of 0 to 8 bytes, as
    /// [stroom.lmdb.serde.UnsignedBytes] writes them.
    ///
    /// @param length How many bytes it takes.
    /// @return The number.
    public long readUnsigned(final int length) {
        final long value = Segments.getUnsigned(segment, offset, length);
        offset += length;
        return value;
    }

    /// @param length How many bytes to read.
    /// @return A copy of the next bytes.
    public byte[] readBytes(final int length) {
        // MemorySegment.toArray looks up the layout's class name on every call, which shows in profiles.
        final byte[] bytes = new byte[length];
        MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, offset, bytes, 0, length);
        offset += length;
        return bytes;
    }

    /// @param length How many bytes to read.
    /// @return The next bytes, sharing the segment's memory and lifetime.
    public MemorySegment readSlice(final long length) {
        final MemorySegment slice = segment.asSlice(offset, length);
        offset += length;
        return slice;
    }

    /// @return The bytes left, sharing the segment's memory and lifetime. The reader is then at
    /// the end.
    public MemorySegment readRest() {
        return readSlice(remaining());
    }

    /// @param length How many bytes the string takes.
    /// @return The next bytes decoded as UTF-8.
    public String readUtf8(final int length) {
        return new String(readBytes(length), StandardCharsets.UTF_8);
    }

    /// @return The bytes left decoded as UTF-8. The reader is then at the end.
    public String readUtf8Rest() {
        return readUtf8(Math.toIntExact(remaining()));
    }

    @Override
    public String toString() {
        return "SegmentReader{offset=" + offset + ", size=" + segment.byteSize() + '}';
    }
}
