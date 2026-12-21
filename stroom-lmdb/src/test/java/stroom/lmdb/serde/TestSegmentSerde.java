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

import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Each shared serde must write exactly the bytes the old ByteBuffer serdes wrote, so stores written
/// before still read.
class TestSegmentSerde {

    @Test
    void testIntegerSerde() {
        assertBytes(new IntegerSerde(),
                List.of(0, 1, -1, Integer.MIN_VALUE, Integer.MAX_VALUE),
                value -> ByteBuffer.allocate(Integer.BYTES).putInt(value).array());
    }

    @Test
    void testLongSerde() {
        assertBytes(new LongSerde(),
                List.of(0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE),
                value -> ByteBuffer.allocate(Long.BYTES).putLong(value).array());
    }

    @Test
    void testStringSerde() {
        assertBytes(new StringSerde(),
                List.of("", "a", "héllo wörld", "日本語", "x".repeat(5_000)),
                value -> value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void testUnsignedLongSerde() {
        for (int length = 1; length <= 8; length++) {
            final UnsignedBytes unsignedBytes = UnsignedBytesInstances.ofLength(length);
            assertBytes(
                    new UnsignedLongSerde(length),
                    List.of(UnsignedLong.of(0, length),
                            UnsignedLong.of(1, length),
                            UnsignedLong.of(unsignedBytes.getMaxVal(), length)),
                    value -> bigEndian(value.getValue(), unsignedBytes.length()));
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
    void testKryoSerde() {
        final NameAndCountSerde serde = new NameAndCountSerde();
        assertBytes(serde,
                List.of("", "short", "längere", "y".repeat(1_000)),
                value -> {
                    // What the old serde wrote: a Kryo Output over a stream
                    final ByteArrayOutputStream stream = new ByteArrayOutputStream();
                    try (final Output output = new Output(stream)) {
                        serde.write(output, value);
                    }
                    return stream.toByteArray();
                });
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

    private static <T> void assertBytes(final SegmentSerde<T> serde,
                                        final List<T> values,
                                        final Function<T, byte[]> expectedBytesFunc) {
        try (final Scratch scratch = new Scratch(16)) {
            for (final T value : values) {
                final byte[] expected = expectedBytesFunc.apply(value);
                try (final Scratch.Frame frame = scratch.frame()) {
                    final MemorySegment segment = serde.write(frame, value);

                    assertThat(Segments.toBytes(segment))
                            .as("bytes of %s", value)
                            .isEqualTo(expected);
                    assertThat(serde.read(segment))
                            .isEqualTo(value);
                    assertThat(serde.read(MemorySegment.ofArray(expected)))
                            .isEqualTo(value);
                }
            }
        }
    }

    private static byte[] bigEndian(final long value, final int length) {
        final byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (value >>> (8 * (length - 1 - i)));
        }
        return bytes;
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
