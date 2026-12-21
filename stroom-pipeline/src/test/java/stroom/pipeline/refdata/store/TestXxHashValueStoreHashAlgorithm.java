/*
 * Copyright 2020 Crown Copyright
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

package stroom.pipeline.refdata.store;

import net.openhft.hashing.LongHashFunction;
import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class TestXxHashValueStoreHashAlgorithm {

    @Test
    void testHashing() {

        final String input = "Lorem ipsum dolor sit amet, consectetur adipiscing elit," +
                " sed do eiusmod tempor incididunt ut labore et dolore magna aliqua.";

        final ValueStoreHashAlgorithm valueStoreHashAlgorithm = new XxHashValueStoreHashAlgorithm();

        final long hash1a = valueStoreHashAlgorithm.hash(input);
        final long hash1b = valueStoreHashAlgorithm.hash(input);

        assertThat(hash1b).isEqualTo(hash1a);

        final MemorySegment segment = MemorySegment.ofArray(input.getBytes(StandardCharsets.UTF_8));

        final long hash2a = valueStoreHashAlgorithm.hash(segment);
        final long hash2b = valueStoreHashAlgorithm.hash(segment);

        assertThat(hash2b).isEqualTo(hash2a);
        assertThat(hash2a).isEqualTo(hash1a);
    }

    @Test
    void testDirectVsHeap() {
        final byte[] bytes = "foo".getBytes(StandardCharsets.UTF_8);
        final ValueStoreHashAlgorithm valueStoreHashAlgorithm = new XxHashValueStoreHashAlgorithm();
        try (final Arena arena = Arena.ofConfined()) {
            final MemorySegment direct = arena.allocate(bytes.length);
            direct.copyFrom(MemorySegment.ofArray(bytes));
            final MemorySegment heap = MemorySegment.ofArray(bytes);

            // Same hash for native and heap memory
            assertThat(valueStoreHashAlgorithm.hash(direct))
                    .isEqualTo(valueStoreHashAlgorithm.hash(heap));
        }
    }

    @Test
    void testDirectVsHeap_empty() {
        final ValueStoreHashAlgorithm valueStoreHashAlgorithm = new XxHashValueStoreHashAlgorithm();
        try (final Arena arena = Arena.ofConfined()) {
            final MemorySegment direct = arena.allocate(0);
            final MemorySegment heap = MemorySegment.ofArray(new byte[0]);

            // Same hash for native and heap memory
            assertThat(valueStoreHashAlgorithm.hash(direct))
                    .isEqualTo(valueStoreHashAlgorithm.hash(heap))
                    .isEqualTo(LongHashFunction.xx().hashVoid());
        }
    }

    /**
     * Reference stores persist these hashes, so they must stay the same as {@link LongHashFunction#xx()}
     * gives for the same bytes, whatever memory the bytes are in and wherever they start in it.
     */
    @Test
    void testSameHashesAsLongHashFunction() {
        final ValueStoreHashAlgorithm valueStoreHashAlgorithm = new XxHashValueStoreHashAlgorithm();
        final Random random = new Random(1234L);
        try (final Arena arena = Arena.ofConfined()) {
            for (int len = 1; len <= 100; len++) {
                final byte[] bytes = new byte[len];
                random.nextBytes(bytes);
                final long expected = LongHashFunction.xx().hashBytes(bytes);

                // A slice that does not start at the beginning of its memory, so is not aligned
                final MemorySegment direct = arena.allocate(len + 3).asSlice(3, len);
                direct.copyFrom(MemorySegment.ofArray(bytes));
                final MemorySegment heap = MemorySegment.ofArray(new byte[len + 5]).asSlice(5, len);
                heap.copyFrom(MemorySegment.ofArray(bytes));

                assertThat(valueStoreHashAlgorithm.hash(direct))
                        .isEqualTo(expected);
                assertThat(valueStoreHashAlgorithm.hash(heap))
                        .isEqualTo(expected);
            }
        }
    }
}
