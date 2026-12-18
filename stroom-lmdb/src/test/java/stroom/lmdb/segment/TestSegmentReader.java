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

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSegmentReader {

    @Test
    void testReadsWhatByteBufferWrote() {
        final ByteBuffer byteBuffer = ByteBuffer.allocate(100);
        byteBuffer.put((byte) -3)
                .putShort((short) -12345)
                .putInt(0x01020304)
                .putLong(-0x0102030405060708L)
                .put(new byte[]{0, 1, 2})
                .put(new byte[]{5, 6})
                .put("wörld".getBytes(StandardCharsets.UTF_8));
        byteBuffer.flip();

        final SegmentReader reader = new SegmentReader(MemorySegment.ofBuffer(byteBuffer));
        assertThat(reader.readByte())
                .isEqualTo((byte) -3);
        assertThat(reader.readShort())
                .isEqualTo((short) -12345);
        assertThat(reader.readInt())
                .isEqualTo(0x01020304);
        assertThat(reader.readLong())
                .isEqualTo(-0x0102030405060708L);
        assertThat(reader.readUnsigned(3))
                .isEqualTo(0x0102);
        assertThat(reader.readBytes(2))
                .containsExactly(5, 6);
        assertThat(reader.readUtf8Rest())
                .isEqualTo("wörld");
        assertThat(reader.hasRemaining())
                .isFalse();
    }

    @Test
    void testOffsetAndSlices() {
        final SegmentReader reader = new SegmentReader(MemorySegment.ofArray(new byte[]{1, 2, 3, 4, 5}));
        reader.skip(1);

        final MemorySegment slice = reader.readSlice(2);
        assertThat(Segments.toBytes(slice))
                .containsExactly(2, 3);
        assertThat(reader.offset())
                .isEqualTo(3);
        assertThat(reader.remaining())
                .isEqualTo(2);
        assertThat(Segments.toBytes(reader.readRest()))
                .containsExactly(4, 5);

        reader.offset(0);
        assertThat(reader.readByte())
                .isEqualTo((byte) 1);
        // The end is a valid offset, past it is not
        reader.offset(5);
        assertThatThrownBy(() -> reader.offset(6))
                .isInstanceOf(IndexOutOfBoundsException.class);
    }

    @Test
    void testReadPastEndFailsWithoutMoving() {
        final SegmentReader reader = new SegmentReader(MemorySegment.ofArray(new byte[3]));

        assertThatThrownBy(reader::readInt)
                .isInstanceOf(IndexOutOfBoundsException.class);
        assertThat(reader.offset())
                .isZero();
    }

    @Test
    void testReadAfterArenaClosedFails() {
        final SegmentReader reader;
        try (final Arena arena = Arena.ofConfined()) {
            reader = new SegmentReader(arena.allocate(8));
            assertThat(reader.readLong())
                    .isZero();
            reader.offset(0);
        }

        assertThatThrownBy(reader::readLong)
                .isInstanceOf(IllegalStateException.class);
    }
}
