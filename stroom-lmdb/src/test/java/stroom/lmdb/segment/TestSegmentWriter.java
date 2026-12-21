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

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSegmentWriter {

    @Test
    void testWritesSameBytesAsByteBuffer() {
        final ByteBuffer expected = ByteBuffer.allocate(100);
        expected.put((byte) -3)
                .putShort((short) -12345)
                .putInt(0x01020304)
                .putLong(-0x0102030405060708L)
                .put("héllo".getBytes(StandardCharsets.UTF_8))
                .put(new byte[]{9, 8, 7});
        expected.flip();

        try (final Arena arena = Arena.ofConfined()) {
            final SegmentWriter writer = new SegmentWriter(arena, 4);
            writer.writeByte((byte) -3)
                    .writeShort((short) -12345)
                    .writeInt(0x01020304)
                    .writeLong(-0x0102030405060708L)
                    .writeUtf8("héllo")
                    .writeBytes(MemorySegment.ofArray(new byte[]{9, 8, 7}));

            assertThat(writer.toSegment().asByteBuffer())
                    .isEqualTo(expected);
            assertThat(writer.offset())
                    .isEqualTo(expected.remaining());
        }
    }

    @Test
    void testFloatsAndDoublesMatchByteBuffer() {
        final float[] floats = {0F, -0F, 1.5F, -7.25F, Float.MIN_VALUE, Float.MAX_VALUE, Float.NaN,
                Float.intBitsToFloat(0x7fc00001), Float.NEGATIVE_INFINITY};
        final double[] doubles = {0D, -0D, 2.125D, -11.5D, Double.MIN_VALUE, Double.MAX_VALUE, Double.NaN,
                Double.longBitsToDouble(0x7ff8000000000001L), Double.POSITIVE_INFINITY};
        final ByteBuffer expected = ByteBuffer.allocate(floats.length * Float.BYTES + doubles.length * Double.BYTES);
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, 4);
        for (int i = 0; i < floats.length; i++) {
            expected.putFloat(floats[i]).putDouble(doubles[i]);
            writer.writeFloat(floats[i]).writeDouble(doubles[i]);
        }
        expected.flip();

        assertThat(Segments.toBytes(writer.toSegment()))
                .isEqualTo(expected.array());

        final SegmentReader reader = new SegmentReader(writer.toSegment());
        for (int i = 0; i < floats.length; i++) {
            assertThat(Float.floatToRawIntBits(reader.readFloat()))
                    .isEqualTo(Float.floatToRawIntBits(floats[i]));
            assertThat(Double.doubleToRawLongBits(reader.readDouble()))
                    .isEqualTo(Double.doubleToRawLongBits(doubles[i]));
        }
        assertThat(reader.hasRemaining())
                .isFalse();
    }

    @Test
    void testGrowsKeepingWhatWasWritten() {
        try (final Arena arena = Arena.ofConfined()) {
            final SegmentWriter writer = new SegmentWriter(arena, 1);
            for (int i = 0; i < 1_000; i++) {
                writer.writeInt(i);
            }
            final SegmentReader reader = new SegmentReader(writer.toSegment());
            for (int i = 0; i < 1_000; i++) {
                assertThat(reader.readInt())
                        .isEqualTo(i);
            }
            assertThat(reader.hasRemaining())
                    .isFalse();
        }
    }

    @Test
    void testPutOverwrites() {
        try (final Arena arena = Arena.ofConfined()) {
            final SegmentWriter writer = new SegmentWriter(arena, 16);
            writer.writeInt(0).writeLong(0).writeByte((byte) 1);
            writer.putInt(0, 7).putLong(4, 9L);

            final SegmentReader reader = new SegmentReader(writer.toSegment());
            assertThat(reader.readInt())
                    .isEqualTo(7);
            assertThat(reader.readLong())
                    .isEqualTo(9L);
            assertThat(reader.readByte())
                    .isEqualTo((byte) 1);

            // Only what has been written can be overwritten
            assertThatThrownBy(() -> writer.putInt(10, 1))
                    .isInstanceOf(IndexOutOfBoundsException.class);
        }
    }

    @Test
    void testWriteUnsigned() {
        try (final Arena arena = Arena.ofConfined()) {
            final SegmentWriter writer = new SegmentWriter(arena, 1);
            writer.writeUnsigned(0x010203, 3).writeUnsigned(0, 0).writeUnsigned(255, 1);

            assertThat(Segments.toBytes(writer.toSegment()))
                    .containsExactly(1, 2, 3, 0xFF);
            assertThatThrownBy(() -> writer.writeUnsigned(256, 1))
                    .isInstanceOf(IllegalArgumentException.class);
            // A failed write writes nothing
            assertThat(writer.offset())
                    .isEqualTo(4);
        }
    }

    @Test
    void testOutputStream() throws IOException {
        try (final Arena arena = Arena.ofConfined()) {
            final SegmentWriter writer = new SegmentWriter(arena, 2);
            try (final OutputStream outputStream = writer.asOutputStream()) {
                outputStream.write(1);
                outputStream.write(new byte[]{9, 2, 3, 4, 9}, 1, 3);
                assertThatThrownBy(() -> outputStream.write(new byte[2], 1, 2))
                        .isInstanceOf(IndexOutOfBoundsException.class);
            }

            assertThat(Segments.toBytes(writer.toSegment()))
                    .containsExactly(1, 2, 3, 4);
        }
    }

    @Test
    void testEmpty() {
        try (final Arena arena = Arena.ofConfined()) {
            final SegmentWriter writer = new SegmentWriter(arena, 0);

            assertThat(writer.toSegment().byteSize())
                    .isZero();
        }
    }
}
