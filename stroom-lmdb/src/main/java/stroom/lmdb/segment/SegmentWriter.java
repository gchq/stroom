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

import java.io.OutputStream;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/// Writes values one after another into memory from a [SegmentAllocator], usually a [Scratch]
/// frame, in place of filling and flipping a `ByteBuffer`. Multi-byte values are big-endian, as
/// Stroom stores them. The writer grows as needed by allocating a larger segment and copying what it
/// has written; the smaller one is left to the allocator. [#toSegment()] gives what was written.
public final class SegmentWriter {

    private static final long MIN_CAPACITY = 16;

    private final SegmentAllocator allocator;
    private MemorySegment segment;
    private long offset;

    /// @param allocator       Where the writer's memory comes from.
    /// @param initialCapacity How many bytes to allocate at first.
    public SegmentWriter(final SegmentAllocator allocator, final long initialCapacity) {
        this.allocator = Objects.requireNonNull(allocator);
        this.segment = allocator.allocate(Math.max(initialCapacity, MIN_CAPACITY));
    }

    /// @return How many bytes have been written.
    public long offset() {
        return offset;
    }

    /// @param value The byte to write.
    /// @return This writer.
    public SegmentWriter writeByte(final byte value) {
        ensure(Byte.BYTES).set(ValueLayout.JAVA_BYTE, offset, value);
        offset += Byte.BYTES;
        return this;
    }

    /// @param value The short to write, big-endian.
    /// @return This writer.
    public SegmentWriter writeShort(final short value) {
        ensure(Short.BYTES).set(Segments.BE_SHORT, offset, value);
        offset += Short.BYTES;
        return this;
    }

    /// @param value The int to write, big-endian.
    /// @return This writer.
    public SegmentWriter writeInt(final int value) {
        ensure(Integer.BYTES).set(Segments.BE_INT, offset, value);
        offset += Integer.BYTES;
        return this;
    }

    /// @param value The long to write, big-endian.
    /// @return This writer.
    public SegmentWriter writeLong(final long value) {
        ensure(Long.BYTES).set(Segments.BE_LONG, offset, value);
        offset += Long.BYTES;
        return this;
    }

    /// Writes a float as its raw IEEE 754 bits, big-endian, as [java.nio.ByteBuffer#putFloat] does.
    ///
    /// @param value The float.
    /// @return This writer.
    public SegmentWriter writeFloat(final float value) {
        return writeInt(Float.floatToRawIntBits(value));
    }

    /// Writes a double as its raw IEEE 754 bits, big-endian, as [java.nio.ByteBuffer#putDouble] does.
    ///
    /// @param value The double.
    /// @return This writer.
    public SegmentWriter writeDouble(final double value) {
        return writeLong(Double.doubleToRawLongBits(value));
    }

    /// Writes an unsigned big-endian number of 0 to 8 bytes, as [stroom.lmdb.serde.UnsignedBytes]
    /// does.
    ///
    /// @param value  The number, not negative and small enough to fit.
    /// @param length How many bytes to use.
    /// @return This writer.
    public SegmentWriter writeUnsigned(final long value, final int length) {
        Segments.putUnsigned(ensure(length), offset, length, value);
        offset += length;
        return this;
    }

    /// @param bytes The bytes to write.
    /// @return This writer.
    public SegmentWriter writeBytes(final byte[] bytes) {
        return writeBytes(bytes, 0, bytes.length);
    }

    /// @param bytes  The bytes to write from.
    /// @param from   The index of the first byte to write.
    /// @param length How many bytes to write.
    /// @return This writer.
    public SegmentWriter writeBytes(final byte[] bytes, final int from, final int length) {
        MemorySegment.copy(bytes, from, ensure(length), ValueLayout.JAVA_BYTE, offset, length);
        offset += length;
        return this;
    }

    /// @param source The bytes to write.
    /// @return This writer.
    public SegmentWriter writeBytes(final MemorySegment source) {
        final long length = source.byteSize();
        MemorySegment.copy(source, 0, ensure(length), offset, length);
        offset += length;
        return this;
    }

    /// @param string The string to write as UTF-8, without a length or terminator.
    /// @return This writer.
    public SegmentWriter writeUtf8(final String string) {
        return writeBytes(string.getBytes(StandardCharsets.UTF_8));
    }

    /// Writes over an int already written.
    ///
    /// @param at    Where the int starts.
    /// @param value The int, big-endian.
    /// @return This writer.
    public SegmentWriter putInt(final long at, final int value) {
        Objects.checkFromIndexSize(at, Integer.BYTES, offset);
        segment.set(Segments.BE_INT, at, value);
        return this;
    }

    /// Writes over a long already written.
    ///
    /// @param at    Where the long starts.
    /// @param value The long, big-endian.
    /// @return This writer.
    public SegmentWriter putLong(final long at, final long value) {
        Objects.checkFromIndexSize(at, Long.BYTES, offset);
        segment.set(Segments.BE_LONG, at, value);
        return this;
    }

    /// @return The bytes written so far, sharing the writer's memory. Later writes may move to new
    /// memory, so take this once writing is done.
    public MemorySegment toSegment() {
        return segment.asSlice(0, offset);
    }

    /// @return A stream whose bytes this writer writes, e.g. for Kryo's `Output`.
    public OutputStream asOutputStream() {
        return new OutputStream() {
            @Override
            public void write(final int b) {
                writeByte((byte) b);
            }

            @Override
            public void write(final byte[] bytes, final int from, final int length) {
                Objects.checkFromIndexSize(from, length, bytes.length);
                writeBytes(bytes, from, length);
            }
        };
    }

    private MemorySegment ensure(final long length) {
        final long needed = offset + length;
        if (needed > segment.byteSize()) {
            final MemorySegment larger = allocator.allocate(Math.max(needed, segment.byteSize() * 2));
            MemorySegment.copy(segment, 0, larger, 0, offset);
            segment = larger;
        }
        return segment;
    }

    @Override
    public String toString() {
        return "SegmentWriter{offset=" + offset + ", capacity=" + segment.byteSize() + '}';
    }
}
