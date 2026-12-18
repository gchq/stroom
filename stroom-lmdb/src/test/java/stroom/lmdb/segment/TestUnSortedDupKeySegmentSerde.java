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

import stroom.lmdb.UnSortedDupKey;
import stroom.lmdb.UnSortedDupKey.UnsortedDupKeyFactory;
import stroom.lmdb.serde.StringSerde;
import stroom.lmdb.serde.UnSortedDupKeySerde;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.lmdb.serde.UnsignedLong;

import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.assertThat;

class TestUnSortedDupKeySegmentSerde {

    private static final int ID_BYTE_LENGTH = 4;

    @Test
    void testRoundTrip() {
        final UnSortedDupKeySegmentSerde<String> serde = new UnSortedDupKeySegmentSerde<>(
                new StringSerde(), ID_BYTE_LENGTH);
        final UnsortedDupKeyFactory<String> keyFactory = UnSortedDupKey.createFactory(
                String.class, ID_BYTE_LENGTH);
        final UnSortedDupKey<String> key1 = keyFactory.createUnsortedKey("foo");
        final UnSortedDupKey<String> key2 = keyFactory.createUnsortedKey("foo");

        final MemorySegment bytes1 = serde.write(Segments.HEAP_ALLOCATOR, key1);
        final MemorySegment bytes2 = serde.write(Segments.HEAP_ALLOCATOR, key2);

        assertThat(bytes1.byteSize())
                .isEqualTo("foo".length() + ID_BYTE_LENGTH);
        assertThat(serde.read(bytes1))
                .isEqualTo(key1);
        assertThat(serde.read(bytes2))
                .isEqualTo(key2);
        // Same key, different ids, so different bytes that sort in the order they were made
        assertThat(Segments.compare(bytes1, bytes2))
                .isNegative();
    }

    @Test
    void testDefaultIdLength() {
        final UnSortedDupKeySegmentSerde<String> serde = new UnSortedDupKeySegmentSerde<>(new StringSerde());
        final UnSortedDupKey<String> key = UnSortedDupKey.createFactory(String.class)
                .createUnsortedKey("bar");

        final MemorySegment bytes = serde.write(Segments.HEAP_ALLOCATOR, key);

        assertThat(bytes.byteSize())
                .isEqualTo("bar".length() + UnSortedDupKey.DEFAULT_ID_BYTE_LENGTH);
        assertThat(serde.read(bytes))
                .isEqualTo(key);
    }

    @Test
    void testEmptyKeyAndMaxId() {
        final UnSortedDupKeySegmentSerde<String> serde = new UnSortedDupKeySegmentSerde<>(
                new StringSerde(), ID_BYTE_LENGTH);
        final long maxId = UnsignedBytesInstances.ofLength(ID_BYTE_LENGTH).getMaxVal();
        final UnSortedDupKey<String> key = new UnSortedDupKey<>("", UnsignedLong.of(maxId, ID_BYTE_LENGTH));

        final MemorySegment bytes = serde.write(Segments.HEAP_ALLOCATOR, key);

        assertThat(bytes.byteSize())
                .isEqualTo(ID_BYTE_LENGTH);
        final UnSortedDupKey<String> read = serde.read(bytes);
        assertThat(read.getKey())
                .isEmpty();
        assertThat(read.getId())
                .isEqualTo(maxId);
    }

    @Test
    void testSameBytesAsByteBufferSerde() {
        final UnSortedDupKeySegmentSerde<String> segmentSerde = new UnSortedDupKeySegmentSerde<>(
                new StringSerde(), ID_BYTE_LENGTH);
        final UnSortedDupKeySerde<String> bufferSerde = new UnSortedDupKeySerde<>(
                new StringSerde(), ID_BYTE_LENGTH);
        final UnSortedDupKey<String> key = UnSortedDupKey.createFactory(String.class, ID_BYTE_LENGTH)
                .createUnsortedKey("some key");

        final ByteBuffer byteBuffer = ByteBuffer.allocate(100);
        bufferSerde.serialize(byteBuffer, key);

        assertThat(Segments.contentEquals(
                segmentSerde.write(Segments.HEAP_ALLOCATOR, key),
                MemorySegment.ofBuffer(byteBuffer)))
                .isTrue();
    }
}
