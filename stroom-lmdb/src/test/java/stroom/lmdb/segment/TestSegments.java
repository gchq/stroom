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

import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;

import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSegments {

    @Test
    void testUnsignedMatchesUnsignedBytes() {
        final Random random = new Random(42);
        for (int length = 1; length <= 8; length++) {
            final UnsignedBytes unsignedBytes = UnsignedBytesInstances.ofLength(length);
            final long[] values = {0, 1, unsignedBytes.getMaxVal(), unsignedBytes.getMaxVal() - 1,
                    Math.floorMod(random.nextLong(), unsignedBytes.getMaxVal())};
            for (final long value : values) {
                final byte[] expected = unsignedBytes.toBytes(value);
                final MemorySegment segment = MemorySegment.ofArray(new byte[length]);
                Segments.putUnsigned(segment, 0, length, value);

                assertThat(Segments.toBytes(segment))
                        .isEqualTo(expected);
                assertThat(Segments.getUnsigned(segment, 0, length))
                        .isEqualTo(value);
                assertThat(unsignedBytes.get(segment, 0))
                        .isEqualTo(value);
            }
        }
    }

    @Test
    void testUnsignedBytesPutOnSegment() {
        final UnsignedBytes unsignedBytes = UnsignedBytesInstances.ofLength(3);
        final MemorySegment segment = MemorySegment.ofArray(new byte[5]);
        unsignedBytes.put(segment, 1, 0x0A0B0C);

        assertThat(Segments.toBytes(segment))
                .containsExactly(0, 0x0A, 0x0B, 0x0C, 0);
        assertThatThrownBy(() -> unsignedBytes.put(segment, 0, unsignedBytes.getMaxVal() + 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testPutUnsignedRejectsBadValues() {
        final MemorySegment segment = MemorySegment.ofArray(new byte[8]);

        assertThatThrownBy(() -> Segments.putUnsigned(segment, 0, 2, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Negative");
        assertThatThrownBy(() -> Segments.putUnsigned(segment, 0, 8, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Negative");
        assertThatThrownBy(() -> Segments.putUnsigned(segment, 0, 2, 0x10000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not fit");
        assertThatThrownBy(() -> Segments.putUnsigned(segment, 0, 9, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Segments.getUnsigned(segment, 0, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testZeroLengthUnsigned() {
        final MemorySegment segment = MemorySegment.ofArray(new byte[0]);
        Segments.putUnsigned(segment, 0, 0, 0);

        assertThat(Segments.getUnsigned(segment, 0, 0))
                .isZero();
    }

    @Test
    void testCompareMatchesUnsignedArrayOrder() {
        final Random random = new Random(7);
        for (int i = 0; i < 2_000; i++) {
            final byte[] a = randomBytes(random);
            final byte[] b = random.nextInt(4) == 0
                    ? Arrays.copyOf(a, random.nextInt(a.length + 2))
                    : randomBytes(random);

            assertThat(Integer.signum(Segments.compare(MemorySegment.ofArray(a), MemorySegment.ofArray(b))))
                    .as("%s vs %s", Arrays.toString(a), Arrays.toString(b))
                    .isEqualTo(Integer.signum(Arrays.compareUnsigned(a, b)));
        }
    }

    @Test
    void testCompareHighBytesAreGreater() {
        final MemorySegment low = MemorySegment.ofArray(new byte[]{0x7F});
        final MemorySegment high = MemorySegment.ofArray(new byte[]{(byte) 0x80});

        assertThat(Segments.compare(low, high))
                .isNegative();
        assertThat(Segments.compare(high, low))
                .isPositive();
    }

    @Test
    void testStartsWith() {
        final MemorySegment segment = MemorySegment.ofArray(new byte[]{1, 2, 3});

        assertThat(Segments.startsWith(segment, MemorySegment.ofArray(new byte[]{1, 2})))
                .isTrue();
        assertThat(Segments.startsWith(segment, MemorySegment.ofArray(new byte[]{1, 2, 3})))
                .isTrue();
        assertThat(Segments.startsWith(segment, MemorySegment.ofArray(new byte[0])))
                .isTrue();
        assertThat(Segments.startsWith(segment, MemorySegment.ofArray(new byte[]{1, 3})))
                .isFalse();
        assertThat(Segments.startsWith(segment, MemorySegment.ofArray(new byte[]{1, 2, 3, 4})))
                .isFalse();
    }

    @Test
    void testContentEquals() {
        assertThat(Segments.contentEquals(null, null))
                .isTrue();
        assertThat(Segments.contentEquals(MemorySegment.ofArray(new byte[1]), null))
                .isFalse();
        assertThat(Segments.contentEquals(
                MemorySegment.ofArray(new byte[]{1, 2}),
                MemorySegment.ofArray(new byte[]{1, 2})))
                .isTrue();
        assertThat(Segments.contentEquals(
                MemorySegment.ofArray(new byte[]{1, 2}),
                MemorySegment.ofArray(new byte[]{1})))
                .isFalse();
    }

    @Test
    void testInfo() {
        assertThat(Segments.info(null))
                .isEqualTo("null");
        assertThat(Segments.info(MemorySegment.ofArray(new byte[]{0x0A, (byte) 0xFF})))
                .isEqualTo("2 bytes [0aff]");
        assertThat(Segments.info(MemorySegment.ofArray(new byte[100])))
                .startsWith("100 bytes [")
                .endsWith("...]");
    }

    @Test
    void testHeapAllocator() {
        final MemorySegment segment = Segments.HEAP_ALLOCATOR.allocate(10);
        assertThat(segment.byteSize())
                .isEqualTo(10);
        assertThat(segment.isNative())
                .isFalse();
        assertThat(Segments.HEAP_ALLOCATOR.allocate(0).byteSize())
                .isZero();
        // Byte aligned requests are fine, anything more is refused
        assertThat(Segments.HEAP_ALLOCATOR.allocate(3, 1).byteSize())
                .isEqualTo(3);
        assertThatThrownBy(() -> Segments.HEAP_ALLOCATOR.allocate(8, 8))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testHeapCopy() {
        try (final Arena arena = Arena.ofConfined()) {
            final MemorySegment source = arena.allocate(3);
            source.copyFrom(MemorySegment.ofArray(new byte[]{1, 2, 3}));

            final MemorySegment copy = Segments.heapCopy(source);

            assertThat(copy.isNative())
                    .isFalse();
            assertThat(Segments.toBytes(copy))
                    .containsExactly(1, 2, 3);

            // Changing the source leaves the copy as it was
            source.fill((byte) 9);
            assertThat(Segments.toBytes(copy))
                    .containsExactly(1, 2, 3);
        }
        assertThat(Segments.heapCopy(MemorySegment.ofArray(new byte[0])).byteSize())
                .isZero();
    }

    private static byte[] randomBytes(final Random random) {
        final byte[] bytes = new byte[random.nextInt(6)];
        random.nextBytes(bytes);
        return bytes;
    }
}
