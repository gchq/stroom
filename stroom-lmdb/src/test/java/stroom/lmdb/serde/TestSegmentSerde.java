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

package stroom.lmdb.serde;

import stroom.lmdb.UnSortedDupKey;
import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;
import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The [SegmentSerde] side of each shared serde must write exactly the bytes its [Serde] side
/// writes, so stores written before still read.
class TestSegmentSerde {

    @Test
    void testIntegerSerde() {
        assertSameBytes(new IntegerSerde(), List.of(0, 1, -1, Integer.MIN_VALUE, Integer.MAX_VALUE));
    }

    @Test
    void testLongSerde() {
        assertSameBytes(new LongSerde(), List.of(0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE));
    }

    @Test
    void testStringSerde() {
        assertSameBytes(new StringSerde(), List.of("", "a", "héllo wörld", "日本語", "x".repeat(5_000)));
    }

    @Test
    void testUnsignedLongSerde() {
        for (int length = 1; length <= 8; length++) {
            final UnsignedBytes unsignedBytes = UnsignedBytesInstances.ofLength(length);
            assertSameBytes(
                    new UnsignedLongSerde(length),
                    List.of(UnsignedLong.of(0, length),
                            UnsignedLong.of(1, length),
                            UnsignedLong.of(unsignedBytes.getMaxVal(), length)));
        }
    }

    @Test
    void testUnsignedLongSerdeRejectsTooBig() {
        final UnsignedLongSerde serde = new UnsignedLongSerde(2);
        try (final Scratch scratch = new Scratch();
                final Scratch.Frame frame = scratch.frame()) {
            assertThatThrownBy(() -> serde.write(frame, new UnsignedLong(0x10000, 3)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("exceeds max value");
        }
    }

    @Test
    void testUnSortedDupKeySerde() {
        final UnSortedDupKey.UnsortedDupKeyFactory<String> factory = UnSortedDupKey.createFactory(String.class, 4);
        assertSameBytes(
                new UnSortedDupKeySerde<>(new StringSerde(), 4),
                List.of(factory.createUnsortedKey("foo"),
                        factory.createUnsortedKey(""),
                        factory.createUnsortedKey("bär")));
    }

    @Test
    void testUnSortedDupKeySerdeNeedsSegmentKeySerde() {
        final Serde<String> byteBufferOnly = Serde.usingNativeOrder(new StringSerde());
        final UnSortedDupKeySerde<String> serde = new UnSortedDupKeySerde<>(byteBufferOnly, 4);
        final UnSortedDupKey<String> key = UnSortedDupKey.createFactory(String.class, 4).createUnsortedKey("foo");
        try (final Scratch scratch = new Scratch();
                final Scratch.Frame frame = scratch.frame()) {
            assertThatThrownBy(() -> serde.write(frame, key))
                    .isInstanceOf(UnsupportedOperationException.class)
                    .hasMessageContaining("SegmentSerde");
        }
    }

    @Test
    void testKryoSerde() {
        assertSameBytes(new NameAndCountSerde(), List.of("", "short", "längere", "y".repeat(1_000)));
    }

    @Test
    void testSerdesCompose() {
        // Fixed-length values can be written one after another and read back in order
        final IntegerSerde integerSerde = new IntegerSerde();
        final LongSerde longSerde = new LongSerde();
        final StringSerde stringSerde = new StringSerde();
        try (final Scratch scratch = new Scratch();
                final Scratch.Frame frame = scratch.frame()) {
            final SegmentWriter writer = frame.writer(4);
            integerSerde.write(writer, 7);
            longSerde.write(writer, 8L);
            stringSerde.write(writer, "rest");

            final SegmentReader reader = new SegmentReader(writer.toSegment());
            assertThat(integerSerde.read(reader))
                    .isEqualTo(7);
            assertThat(longSerde.read(reader))
                    .isEqualTo(8L);
            assertThat(stringSerde.read(reader))
                    .isEqualTo("rest");
            assertThat(reader.hasRemaining())
                    .isFalse();
        }
    }

    private static <T, S extends Serde<T> & SegmentSerde<T>> void assertSameBytes(final S serde,
                                                                                 final List<T> values) {
        try (final Scratch scratch = new Scratch(16)) {
            for (final T value : values) {
                final ByteBuffer byteBuffer = ByteBuffer.allocate(Math.max(serde.getBufferCapacity(), 20_000));
                serde.serialize(byteBuffer, value);
                final byte[] expected = new byte[byteBuffer.remaining()];
                byteBuffer.duplicate().get(expected);

                try (final Scratch.Frame frame = scratch.frame()) {
                    final MemorySegment segment = serde.write(frame, value);

                    assertThat(Segments.toBytes(segment))
                            .as("bytes of %s", value)
                            .isEqualTo(expected);
                    assertThat(serde.read(segment))
                            .isEqualTo(value);
                    // Each side reads what the other wrote
                    assertThat(serde.read(MemorySegment.ofArray(expected)))
                            .isEqualTo(value);
                    assertThat(serde.deserialize(ByteBuffer.wrap(Segments.toBytes(segment))))
                            .isEqualTo(value);
                }
            }
        }
    }

    private static final class NameAndCountSerde extends AbstractKryoSerde<String> {

        @Override
        public void write(final Output output, final String value) {
            output.writeString(value);
            output.writeVarLong(value.length(), true);
        }

        @Override
        public String read(final Input input) {
            final String value = input.readString();
            assertThat(input.readVarLong(true))
                    .isEqualTo(value.length());
            return value;
        }
    }
}
