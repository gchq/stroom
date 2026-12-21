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
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.HexFormat;

/// Layouts and helpers for the [MemorySegment]s Stroom stores in LMDB.
public final class Segments {

    /// A big-endian short at any offset.
    public static final ValueLayout.OfShort BE_SHORT =
            ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
    /// A big-endian int at any offset.
    public static final ValueLayout.OfInt BE_INT =
            ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);
    /// A big-endian long at any offset.
    public static final ValueLayout.OfLong BE_LONG =
            ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);

    /// Allocates byte-aligned segments on the heap, which the garbage collector frees.
    public static final SegmentAllocator HEAP_ALLOCATOR = (byteSize, byteAlignment) -> {
        if (byteAlignment > 1) {
            throw new IllegalArgumentException("Heap segments are only byte aligned, not " + byteAlignment);
        }
        return MemorySegment.ofArray(new byte[Math.toIntExact(byteSize)]);
    };

    private static final int MAX_HEX_BYTES = 64;
    private static final HexFormat HEX = HexFormat.of();

    private Segments() {
        // Static methods only.
    }

    /// Reads an unsigned big-endian number of 0 to 8 bytes.
    ///
    /// @param segment The segment.
    /// @param offset  Where the number starts.
    /// @param length  How many bytes it takes.
    /// @return The number.
    public static long getUnsigned(final MemorySegment segment, final long offset, final int length) {
        checkUnsignedLength(length);
        long value = 0;
        for (int i = 0; i < length; i++) {
            value = (value << 8) | (segment.get(ValueLayout.JAVA_BYTE, offset + i) & 0xFF);
        }
        return value;
    }

    /// Writes an unsigned big-endian number of 0 to 8 bytes.
    ///
    /// @param segment The segment.
    /// @param offset  Where to write it.
    /// @param length  How many bytes to use.
    /// @param value   The number, not negative and small enough to fit in `length` bytes.
    public static void putUnsigned(final MemorySegment segment,
                                   final long offset,
                                   final int length,
                                   final long value) {
        checkUnsignedLength(length);
        if (value < 0) {
            throw new IllegalArgumentException("Negative values are not permitted: " + value);
        }
        if (length < Long.BYTES && (value >>> (length * 8)) != 0) {
            throw new IllegalArgumentException("Value " + value + " does not fit in " + length + " unsigned bytes");
        }
        for (int i = 0; i < length; i++) {
            final int shift = (length - i - 1) * 8;
            segment.set(ValueLayout.JAVA_BYTE, offset + i, (byte) (value >>> shift));
        }
    }

    /// Compares two segments as LMDB's default order does: unsigned bytes, then shorter first.
    ///
    /// @param a A segment.
    /// @param b Another segment.
    /// @return Negative, zero or positive as `a` sorts before, with or after `b`.
    public static int compare(final MemorySegment a, final MemorySegment b) {
        final long mismatch = a.mismatch(b);
        if (mismatch == -1) {
            return 0;
        }
        if (mismatch == a.byteSize()) {
            return -1;
        }
        if (mismatch == b.byteSize()) {
            return 1;
        }
        return Integer.compare(
                a.get(ValueLayout.JAVA_BYTE, mismatch) & 0xFF,
                b.get(ValueLayout.JAVA_BYTE, mismatch) & 0xFF);
    }

    /// @param segment A segment.
    /// @param prefix  A prefix.
    /// @return Whether the segment starts with the prefix.
    public static boolean startsWith(final MemorySegment segment, final MemorySegment prefix) {
        final long mismatch = segment.mismatch(prefix);
        return mismatch == -1 || mismatch == prefix.byteSize();
    }

    /// @param a A segment, or null.
    /// @param b Another segment, or null.
    /// @return Whether both hold the same bytes, or are both null.
    public static boolean contentEquals(final MemorySegment a, final MemorySegment b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.mismatch(b) == -1;
    }

    /// @param segment A segment.
    /// @return A copy of its bytes.
    public static byte[] toBytes(final MemorySegment segment) {
        // MemorySegment.toArray looks up the layout's class name on every call, which shows in profiles.
        final byte[] bytes = new byte[Math.toIntExact(segment.byteSize())];
        MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, 0, bytes, 0, bytes.length);
        return bytes;
    }

    /// @param segment A segment.
    /// @return A copy of it on the heap, independent of its memory and lifetime.
    public static MemorySegment heapCopy(final MemorySegment segment) {
        return MemorySegment.ofArray(toBytes(segment));
    }

    /// @param segment A segment, or null.
    /// @return Its size and up to its first 64 bytes in hex, for logging.
    public static String info(final MemorySegment segment) {
        if (segment == null) {
            return "null";
        }
        final long size = segment.byteSize();
        final byte[] bytes = segment.asSlice(0, Math.min(size, MAX_HEX_BYTES)).toArray(ValueLayout.JAVA_BYTE);
        return size + " bytes [" + HEX.formatHex(bytes) + (size > MAX_HEX_BYTES
                ? "...]"
                : "]");
    }

    private static void checkUnsignedLength(final int length) {
        if (length < 0 || length > Long.BYTES) {
            throw new IllegalArgumentException("Unsigned length must be 0 to 8, not " + length);
        }
    }
}
