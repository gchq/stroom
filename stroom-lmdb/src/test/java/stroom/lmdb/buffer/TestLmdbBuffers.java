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

package stroom.lmdb.buffer;

import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.assertj.core.api.Assertions.assertThat;

class TestLmdbBuffers {

    @Test
    void segmentIsTheRemainingBytesAndSharesMemory() {
        final ByteBuffer buffer = ByteBuffer.allocateDirect(8);
        buffer.put(new byte[]{1, 2, 3, 4, 5});
        buffer.flip().position(1);

        final MemorySegment segment = LmdbBuffers.segment(buffer);

        assertThat(segment.byteSize()).isEqualTo(4);
        assertThat(segment.isNative()).isTrue();
        assertThat(segment.toArray(ValueLayout.JAVA_BYTE)).containsExactly(2, 3, 4, 5);
        // Shared, not copied.
        buffer.put(1, (byte) 9);
        assertThat(segment.get(ValueLayout.JAVA_BYTE, 0)).isEqualTo((byte) 9);
    }

    @Test
    void segmentSizeIsFixedWhenMade() {
        final ByteBuffer buffer = ByteBuffer.allocateDirect(8);
        buffer.put(new byte[]{1, 2}).flip();

        final MemorySegment segment = LmdbBuffers.segment(buffer);
        buffer.limit(8);

        assertThat(segment.byteSize()).isEqualTo(2);
    }

    @Test
    void segmentOfAHeapBuffer() {
        final MemorySegment segment = LmdbBuffers.segment(ByteBuffer.wrap(new byte[]{1, 2}));

        assertThat(segment.isNative()).isFalse();
        assertThat(segment.byteSize()).isEqualTo(2);
    }

    @Test
    void bufferIsBigEndianAndSharesMemory() {
        try (final Arena arena = Arena.ofConfined()) {
            final MemorySegment segment = arena.allocate(4);

            final ByteBuffer buffer = LmdbBuffers.buffer(segment);

            assertThat(buffer.order()).isEqualTo(ByteOrder.BIG_ENDIAN);
            assertThat(buffer.isDirect()).isTrue();
            assertThat(buffer.remaining()).isEqualTo(4);
            segment.set(ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN), 0, 42);
            assertThat(buffer.getInt(0)).isEqualTo(42);
        }
    }

    @Test
    void bufferOfReadOnlySegmentIsReadOnly() {
        try (final Arena arena = Arena.ofConfined()) {
            assertThat(LmdbBuffers.buffer(arena.allocate(1).asReadOnly()).isReadOnly()).isTrue();
        }
    }

    @Test
    void bufferOfNullIsNull() {
        assertThat(LmdbBuffers.buffer(null)).isNull();
    }
}
