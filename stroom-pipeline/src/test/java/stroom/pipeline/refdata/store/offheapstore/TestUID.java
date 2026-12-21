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

package stroom.pipeline.refdata.store.offheapstore;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;

import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestUID {

    private static final Logger LOGGER = LoggerFactory.getLogger(TestUID.class);

    private static final long MAX_VALUE = 0xFFFF_FFFFL;

    @Test
    void incrementUid() {
        final UID uid1 = UID.ofBytes(0, 0, 0, 1);
        LOGGER.info("uid1 {}", uid1);
        final UID uid2 = UID.ofBytes(0, 0, 0, 2);
        LOGGER.info("uid2 {}", uid2);

        assertThat(uid1.next())
                .isEqualTo(uid2);
        // UIDs are values, so next() leaves the original as it was
        assertThat(uid1.getValue())
                .isEqualTo(1);
    }

    @Test
    void incrementUid_carries() {
        assertThat(UID.ofBytes(0, 0, 0, 0xFF).next())
                .isEqualTo(UID.ofBytes(0, 0, 1, 0));
        assertThat(UID.ofBytes(0, 0xFF, 0xFF, 0xFF).next())
                .isEqualTo(UID.ofBytes(1, 0, 0, 0));
    }

    @Test
    void incrementUid_overflow() {
        final UID maxUid = UID.of(MAX_VALUE);
        assertThat(maxUid)
                .isEqualTo(UID.ofBytes(0xFF, 0xFF, 0xFF, 0xFF));
        assertThatThrownBy(maxUid::next)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void testOf_outOfRange() {
        assertThatThrownBy(() -> UID.of(-1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UID.of(MAX_VALUE + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UID.ofBytes(0, 0, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testEquals() {
        final UID uid1 = UID.ofBytes(0, 0, 0, 5);
        final UID uid2 = UID.of(5);

        LOGGER.info("uid1: {}", uid1);
        LOGGER.info("uid2: {}", uid2);

        assertThat(uid2)
                .isEqualTo(uid1);
        assertThat(uid2.hashCode())
                .isEqualTo(uid1.hashCode());
        assertThat(uid2.toBytes())
                .isEqualTo(uid1.toBytes());
    }

    @Test
    void testReadAtOffset() {
        final UID uid1 = UID.ofBytes(0, 0, 0, 5);

        // Read from bytes that do not start at the beginning of the segment
        final MemorySegment segment = MemorySegment.ofArray(new byte[]{9, 9, 0, 0, 0, 5, 9});
        final UID uid2 = UID.read(segment, 2);

        assertThat(uid2)
                .isEqualTo(uid1);
        assertThat(UID.read(new SegmentReader(segment).skip(2)))
                .isEqualTo(uid1);
    }

    @Test
    void testWriteAndRead() {
        final UID uid1 = UID.ofBytes(1, 2, 3, 4);
        try (final Arena arena = Arena.ofConfined()) {
            final MemorySegment segment = arena.allocate(10);
            uid1.write(segment, 3);
            assertThat(Segments.toBytes(segment.asSlice(3, UID.length())))
                    .containsExactly(1, 2, 3, 4);
            assertThat(UID.read(segment, 3))
                    .isEqualTo(uid1);
        }

        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR, 1);
        uid1.write(writer);
        final MemorySegment written = writer.toSegment();
        assertThat(Segments.contentEquals(written, uid1.toSegment()))
                .isTrue();
        assertThat(UID.read(new SegmentReader(written)))
                .isEqualTo(uid1);
    }

    @Test
    void minimumUid() {
        final UID uid1 = UID.ofBytes(0, 0, 0, 0);
        final UID uid2 = UID.of(0);
        final UID uid3 = UID.MIN_VALUE;

        assertThat(uid2)
                .isEqualTo(uid1);
        assertThat(uid3)
                .isEqualTo(uid2);
    }

    @Test
    void testBytesAreBigEndian() {
        final UID uid = UID.of(0x01020304L);
        assertThat(uid.toBytes())
                .containsExactly(1, 2, 3, 4);
        assertThat(uid)
                .isEqualTo(UID.ofBytes(1, 2, 3, 4));
    }

    @Test
    void testCompare_equal() {
        final UID uid1 = UID.of(42);
        final UID uid2 = UID.of(42);
        assertThat(uid1.compareTo(uid2))
                .isEqualTo(0);
    }

    @Test
    void testCompare_lessThan() {
        final UID uid1 = UID.of(41);
        final UID uid2 = UID.of(42);
        assertThat(uid1.compareTo(uid2))
                .isLessThan(0);
    }

    @Test
    void testCompare_greaterThan() {
        final UID uid1 = UID.of(43);
        final UID uid2 = UID.of(42);
        assertThat(uid1.compareTo(uid2))
                .isGreaterThan(0);
    }

    @Test
    void testCompare_matchesByteOrder() {
        // Ids above 2^31 must still sort after smaller ones, as their bytes do in LMDB
        final UID small = UID.of(1);
        final UID large = UID.of(MAX_VALUE);
        assertThat(small.compareTo(large))
                .isLessThan(0);
        assertThat(Segments.compare(small.toSegment(), large.toSegment()))
                .isLessThan(0);
    }
}
