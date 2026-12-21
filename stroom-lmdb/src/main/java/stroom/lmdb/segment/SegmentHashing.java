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

import net.openhft.hashing.Access;
import net.openhft.hashing.LongHashFunction;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;

/// xxHash of a [MemorySegment]'s bytes, giving the same hashes as zero-allocation-hashing gives for
/// the same bytes in a `byte[]` or `ByteBuffer`. The bytes are read through the segment's checked
/// accessors, never by raw address, so this works on segments LMDB returns with lmdbjava's checks on,
/// where `LongHashFunction.hashBytes(ByteBuffer)` on a view of one throws.
public final class SegmentHashing {

    private static final LongHashFunction XX = LongHashFunction.xx();
    private static final LongHashFunction XX3 = LongHashFunction.xx3();
    private static final Access<MemorySegment> NATIVE = nativeAccess();

    private SegmentHashing() {
        // Static methods only.
    }

    /// @param segment The bytes to hash.
    /// @return Their XXH64 hash with seed 0, as `LongHashFunction.xx()` gives.
    public static long xx(final MemorySegment segment) {
        return XX.hash(segment, NATIVE, 0, segment.byteSize());
    }

    /// @param segment The bytes to hash.
    /// @return Their XXH3 64-bit hash with seed 0, as `LongHashFunction.xx3()` gives.
    public static long xx3(final MemorySegment segment) {
        return XX3.hash(segment, NATIVE, 0, segment.byteSize());
    }

    /// The access for the platform's byte order.
    ///
    /// @return [LittleEndianAccess#INSTANCE] or [BigEndianAccess#INSTANCE].
    private static Access<MemorySegment> nativeAccess() {
        return ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
                ? LittleEndianAccess.INSTANCE
                : BigEndianAccess.INSTANCE;
    }

    // The layouts are static constants, one class for each byte order, so that the JIT folds each
    // access to a plain load. Layouts held in instance fields are not constants to the JIT, and every
    // read then goes through the generic var handle path with its layout and alignment checks.

    /// Reads a segment little-endian.
    private static final class LittleEndianAccess extends Access<MemorySegment> {

        static final LittleEndianAccess INSTANCE = new LittleEndianAccess();

        private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED
                .withOrder(ByteOrder.LITTLE_ENDIAN);
        private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED
                .withOrder(ByteOrder.LITTLE_ENDIAN);
        private static final ValueLayout.OfShort SHORT = ValueLayout.JAVA_SHORT_UNALIGNED
                .withOrder(ByteOrder.LITTLE_ENDIAN);

        @Override
        public long getLong(final MemorySegment input, final long offset) {
            return input.get(LONG, offset);
        }

        @Override
        public long getUnsignedInt(final MemorySegment input, final long offset) {
            return Integer.toUnsignedLong(input.get(INT, offset));
        }

        @Override
        public int getInt(final MemorySegment input, final long offset) {
            return input.get(INT, offset);
        }

        @Override
        public int getUnsignedShort(final MemorySegment input, final long offset) {
            return Short.toUnsignedInt(input.get(SHORT, offset));
        }

        @Override
        public int getShort(final MemorySegment input, final long offset) {
            return input.get(SHORT, offset);
        }

        @Override
        public int getUnsignedByte(final MemorySegment input, final long offset) {
            return Byte.toUnsignedInt(input.get(ValueLayout.JAVA_BYTE, offset));
        }

        @Override
        public int getByte(final MemorySegment input, final long offset) {
            return input.get(ValueLayout.JAVA_BYTE, offset);
        }

        @Override
        public ByteOrder byteOrder(final MemorySegment input) {
            return ByteOrder.LITTLE_ENDIAN;
        }

        @Override
        protected Access<MemorySegment> reverseAccess() {
            return BigEndianAccess.INSTANCE;
        }
    }

    /// Reads a segment big-endian.
    private static final class BigEndianAccess extends Access<MemorySegment> {

        static final BigEndianAccess INSTANCE = new BigEndianAccess();

        private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED
                .withOrder(ByteOrder.BIG_ENDIAN);
        private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED
                .withOrder(ByteOrder.BIG_ENDIAN);
        private static final ValueLayout.OfShort SHORT = ValueLayout.JAVA_SHORT_UNALIGNED
                .withOrder(ByteOrder.BIG_ENDIAN);

        @Override
        public long getLong(final MemorySegment input, final long offset) {
            return input.get(LONG, offset);
        }

        @Override
        public long getUnsignedInt(final MemorySegment input, final long offset) {
            return Integer.toUnsignedLong(input.get(INT, offset));
        }

        @Override
        public int getInt(final MemorySegment input, final long offset) {
            return input.get(INT, offset);
        }

        @Override
        public int getUnsignedShort(final MemorySegment input, final long offset) {
            return Short.toUnsignedInt(input.get(SHORT, offset));
        }

        @Override
        public int getShort(final MemorySegment input, final long offset) {
            return input.get(SHORT, offset);
        }

        @Override
        public int getUnsignedByte(final MemorySegment input, final long offset) {
            return Byte.toUnsignedInt(input.get(ValueLayout.JAVA_BYTE, offset));
        }

        @Override
        public int getByte(final MemorySegment input, final long offset) {
            return input.get(ValueLayout.JAVA_BYTE, offset);
        }

        @Override
        public ByteOrder byteOrder(final MemorySegment input) {
            return ByteOrder.BIG_ENDIAN;
        }

        @Override
        protected Access<MemorySegment> reverseAccess() {
            return LittleEndianAccess.INSTANCE;
        }
    }
}
