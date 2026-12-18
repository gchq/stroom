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

import net.openhft.hashing.LongHashFunction;
import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSegmentHashing {

    // Reference data stores persist these hashes, so they must never change
    @Test
    void testSameHashesAsByteArrayAndByteBuffer() {
        final Random random = new Random(123);
        try (final Arena arena = Arena.ofConfined()) {
            // Every length up to past the hash functions' block sizes, then some longer ones
            for (int length = 0; length < 2_100; length = length < 300 ? length + 1 : length + 97) {
                final byte[] bytes = new byte[length];
                random.nextBytes(bytes);
                final MemorySegment nativeSegment = arena.allocate(length);
                MemorySegment.copy(bytes, 0, nativeSegment, ValueLayout.JAVA_BYTE, 0, length);
                final ByteBuffer directBuffer = ByteBuffer.allocateDirect(length).put(bytes).flip();

                final long xx = LongHashFunction.xx().hashBytes(bytes);
                final long xx3 = LongHashFunction.xx3().hashBytes(bytes);

                assertThat(LongHashFunction.xx().hashBytes(directBuffer))
                        .isEqualTo(xx);
                assertThat(SegmentHashing.xx(nativeSegment))
                        .as("xx length %s", length)
                        .isEqualTo(xx);
                assertThat(SegmentHashing.xx(MemorySegment.ofArray(bytes)))
                        .isEqualTo(xx);
                assertThat(SegmentHashing.xx3(nativeSegment))
                        .as("xx3 length %s", length)
                        .isEqualTo(xx3);
                assertThat(SegmentHashing.xx3(MemorySegment.ofArray(bytes)))
                        .isEqualTo(xx3);
            }
        }
    }

    @Test
    void testHashesSliceOnly() {
        final byte[] bytes = {9, 9, 1, 2, 3, 4, 5, 9};
        final byte[] middle = {1, 2, 3, 4, 5};

        assertThat(SegmentHashing.xx(MemorySegment.ofArray(bytes).asSlice(2, 5)))
                .isEqualTo(LongHashFunction.xx().hashBytes(middle));
    }

    @Test
    void testHashesReadOnlySegment() {
        final byte[] bytes = {1, 2, 3, 4, 5, 6, 7, 8, 9};

        assertThat(SegmentHashing.xx(MemorySegment.ofArray(bytes).asReadOnly()))
                .isEqualTo(LongHashFunction.xx().hashBytes(bytes));
    }

    @Test
    void testHashAfterArenaClosedFails() {
        final MemorySegment segment;
        try (final Arena arena = Arena.ofConfined()) {
            segment = arena.allocate(16);
        }

        assertThatThrownBy(() -> SegmentHashing.xx(segment))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void testSharedArenaSegment() {
        // A ByteBuffer view of a closeable shared arena's memory cannot be hashed by address
        try (final Arena arena = Arena.ofShared()) {
            final MemorySegment segment = arena.allocate(32);
            segment.fill((byte) 7);
            final byte[] bytes = segment.toArray(ValueLayout.JAVA_BYTE);

            assertThatThrownBy(() -> LongHashFunction.xx().hashBytes(segment.asByteBuffer()))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThat(SegmentHashing.xx(segment))
                    .isEqualTo(LongHashFunction.xx().hashBytes(bytes));
        }
    }
}
