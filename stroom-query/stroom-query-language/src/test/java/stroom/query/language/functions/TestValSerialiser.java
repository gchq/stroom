/*
 * Copyright 2024 Crown Copyright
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

package stroom.query.language.functions;

import stroom.bytebuffer.ByteBufferUtils;
import stroom.query.language.functions.ValSerialiser.Serialiser;
import stroom.query.language.functions.ref.KryoDataReader;
import stroom.query.language.functions.ref.KryoDataWriter;
import stroom.query.language.types.TextReader;
import stroom.test.common.TestUtil;
import stroom.util.date.DateUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import com.esotericsoftware.kryo.io.ByteBufferInput;
import com.esotericsoftware.kryo.unsafe.UnsafeByteBufferOutput;
import com.google.common.net.InetAddresses;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValSerialiser {

    private static ValDecimal decimal(final String text) {
        return ValDecimal.create(new BigDecimal(text));
    }

    private static ValIp ip(final String text) {
        return ValIp.create(InetAddresses.forString(text));
    }

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestValSerialiser.class);

    @TestFactory
    Stream<DynamicTest> testSerDeSer() {
        final long nowMs = System.currentTimeMillis();
        final String nowDateStr = DateUtil.createNormalDateTimeString(nowMs + 10);

        return TestUtil.buildDynamicTestStream()
                .withInputAndOutputType(Val.class)
                .withTestFunction(testCase -> {
                    final Val inputVal = testCase.getInput();
                    // Serialise then de-serialise so we can compare input to output

                    final ByteBuffer byteBuffer;
                    try (final UnsafeByteBufferOutput output = new UnsafeByteBufferOutput(200)) {
                        try (final KryoDataWriter writer = new KryoDataWriter(output)) {
                            ValSerialiser.write(writer, inputVal);
                        }
                        byteBuffer = output.getByteBuffer();
                    }

                    byteBuffer.flip();
                    LOGGER.debug("byteBuffer: {}", ByteBufferUtils.byteBufferToHex(byteBuffer));

                    try (final KryoDataReader input = new KryoDataReader(new ByteBufferInput(byteBuffer))) {
                        return ValSerialiser.read(input);
                    }

                })
                .withSimpleEqualityAssertion()
                .addCase(ValNull.INSTANCE, ValNull.INSTANCE)
                .addCase(ValBoolean.TRUE, ValBoolean.TRUE)
                .addCase(ValBoolean.FALSE, ValBoolean.FALSE)
                .addCase(ValFloat.create(-1.23F), ValFloat.create(-1.23F))
                .addCase(ValFloat.create(0), ValFloat.create(0))
                .addCase(ValFloat.create(1.23F), ValFloat.create(1.23F))
                .addCase(ValDouble.create(-1.23D), ValDouble.create(-1.23D))
                .addCase(ValDouble.create(1.23D), ValDouble.create(1.23D))
                .addCase(ValInteger.create(-123), ValInteger.create(-123))
                .addCase(ValInteger.create(123), ValInteger.create(123))
                .addCase(ValLong.create(-123L), ValLong.create(-123L))
                .addCase(ValLong.create(123L), ValLong.create(123L))
                .addCase(ValDateTime.create(nowMs), ValDateTime.create(nowMs))
                .addCase(ValDateTime.create(nowDateStr), ValDateTime.create(nowDateStr))
                .addCase(ValString.create("hello world!"), ValString.create("hello world!"))
                .addCase(ValString.create(""), ValString.EMPTY)
                .addCase(ValErr.create("Bad things happened"), ValErr.create("Bad things happened"))
                .addCase(ValDuration.create(123), ValDuration.create(123))
                .addCase(ValPeriod.create(1, -2, 3), ValPeriod.create(1, -2, 3))
                .addCase(decimal("0.1"), decimal("0.1"))
                .addCase(decimal("-123.45"), decimal("-123.45"))
                .addCase(decimal("1e37"), decimal("1e37"))
                .addCase(decimal("0.00000000000000000000000000000000000001"),
                        decimal("0.00000000000000000000000000000000000001"))
                .addCase(decimal("-99999999999999999999999999999999999999"),
                        decimal("-99999999999999999999999999999999999999"))
                .addCase(decimal("0"), decimal("0"))
                .addCase(ip("10.0.0.1"), ip("10.0.0.1"))
                .addCase(ValDate.create(LocalDate.of(2024, 7, 1)), ValDate.create(LocalDate.of(2024, 7, 1)))
                .addCase(ValDate.create(ValDate.MIN), ValDate.create(ValDate.MIN))
                .addCase(ValDate.create(ValDate.MAX), ValDate.create(ValDate.MAX))
                .addCase(ip("255.255.255.255"), ip("255.255.255.255"))
                .addCase(ip("2001:db8::1"), ip("2001:db8::1"))
                .addCase(ValList.create(Type.STRING, List.of(ValString.create("a"), ValNull.INSTANCE)),
                        ValList.create(Type.STRING, List.of(ValString.create("a"), ValNull.INSTANCE)))
                .addCase(ValList.create(Type.LONG, List.of()), ValList.create(Type.LONG, List.of()))
                .addCase(ValList.ofAny(List.of(ValLong.create(1), ip("10.0.0.1"))),
                        ValList.ofAny(List.of(ValLong.create(1), ip("10.0.0.1"))))
                .addCase(ValJson.parse("{\"a\":[1,1.10]}"), ValJson.parse("{\"a\":[1,1.10]}"))
                .withNameFunction(testCase ->
                        testCase.getInput().getClass().getSimpleName()
                                + "(" + testCase.getInput().toString() + ")")
                .build();
    }

    @Test
    void testWriteArrayReadArray() {
        final long nowMs = System.currentTimeMillis();
        final String nowDateStr = DateUtil.createNormalDateTimeString(nowMs + 10);

        final List<Val> vals = List.of(
                ValNull.INSTANCE,
                ValBoolean.TRUE,
                ValBoolean.FALSE,
                ValFloat.create(-1.23F),
                ValFloat.create(0),
                ValFloat.create(1.23F),
                ValDouble.create(-1.23D),
                ValDouble.create(1.23D),
                ValInteger.create(-123),
                ValInteger.create(123),
                ValLong.create(-123L), ValLong.create(123L), ValDateTime.create(nowMs),
                ValDateTime.create(nowDateStr),
                ValString.create("hello world!"),
                ValString.create(""),
                ValErr.create("Bad things happened"),
                ValDuration.create(123));

        final Val[] valArr = vals.toArray(Val.EMPTY_VALUES);

        // Serialise then de-serialise so we can compare input to output
        final ByteBuffer byteBuffer;
        try (final UnsafeByteBufferOutput output = new UnsafeByteBufferOutput(200)) {
            try (final KryoDataWriter writer = new KryoDataWriter(output)) {
                ValSerialiser.writeArray(writer, valArr);
                byteBuffer = output.getByteBuffer();
            }
        }

        byteBuffer.flip();
        LOGGER.info("byteBuffer: {}", ByteBufferUtils.byteBufferToHex(byteBuffer));

        try (final KryoDataReader reader = new KryoDataReader(new ByteBufferInput(byteBuffer))) {
            final Val[] outputVals = ValSerialiser.readArray(reader);

            assertThat(outputVals)
                    .containsExactly(valArr);
        }
    }

    // One of whole milliseconds is stored as it always was, so that its bytes and their hash are as they were.
    @Test
    void datetimesAndDurationsToTheNanosecond() {
        final ValDateTime millis = ValDateTime.create(Instant.parse("2024-07-01T10:00:00.123Z"));
        final ValDateTime nanos = ValDateTime.create(Instant.parse("2024-07-01T10:00:00.123456789Z"));
        final ValDateTime before1970 = ValDateTime.create(Instant.parse("1969-12-31T23:59:59.999999999Z"));
        final ValDuration negative = ValDuration.create(Duration.ofNanos(-1_500_000L));

        assertThat(write(millis)).hasSize(1 + Long.BYTES).startsWith(Type.DATETIME.getId());
        assertThat(write(ValDuration.create(5L))).hasSize(1 + Long.BYTES).startsWith(Type.DURATION.getId());
        assertThat(write(nanos)).hasSize(1 + 9)
                .startsWith(ValSerialiser.DATETIME_WITH_NANOS_ID);
        assertThat(write(negative)).hasSize(1 + DurationBytes.LONG_FORM_LENGTH)
                .startsWith(ValSerialiser.DURATION_LONG_FORM_ID);
        for (final Val val : List.of(millis, nanos, before1970, negative, ValDuration.create(Duration.ofNanos(1L)))) {
            assertThat(read(write(val))).isEqualTo(val);
        }
    }

    // The bytes of a duration of whole milliseconds are those that were always stored: the id of its type, 10, and
    // its milliseconds, as Kryo writes a long. Worked out by hand, and not by this code.
    @Test
    void durationOfWholeMillisecondsKeepsItsOldBytes() {
        assertThat(Type.DURATION.getId()).isEqualTo((byte) 10);
        assertThat(write(ValDuration.create(5L))).isEqualTo(HexFormat.of().parseHex("0a0500000000000000"));
        assertThat(write(ValDuration.create(-1L))).isEqualTo(HexFormat.of().parseHex("0affffffffffffffff"));
        assertThat(write(ValDuration.create(Duration.ofHours(1))))
                .isEqualTo(HexFormat.of().parseHex("0a80ee360000000000"));
        assertThat(write(ValDuration.create(Long.MAX_VALUE))).isEqualTo(HexFormat.of().parseHex("0affffffffffffff7f"));
        assertThat(write(ValDuration.create(Long.MIN_VALUE))).isEqualTo(HexFormat.of().parseHex("0a0000000000000080"));
        // Old bytes are read as they were, and every number of milliseconds is a duration.
        for (final long millis : new long[]{0L, 5L, -1L, 3_600_000L, Long.MAX_VALUE, Long.MIN_VALUE}) {
            final byte[] bytes = new byte[1 + Long.BYTES];
            bytes[0] = 10;
            ByteBuffer.wrap(bytes, 1, Long.BYTES).order(ByteOrder.LITTLE_ENDIAN).putLong(millis);
            assertThat(read(bytes)).isEqualTo(ValDuration.create(millis));
            assertThat(write(ValDuration.create(millis))).isEqualTo(bytes);
        }
    }

    // Any other duration is the byte 65, 8 bytes of whole seconds and 4 of nanoseconds, the most significant first.
    @Test
    void durationInTheLongForm() {
        assertThat(ValSerialiser.DURATION_LONG_FORM_ID).isEqualTo((byte) 65);
        assertThat(write(ValDuration.create(Duration.ofNanos(1L))))
                .isEqualTo(HexFormat.of().parseHex("41000000000000000000000001"));
        assertThat(write(ValDuration.create(Duration.ofNanos(-1_500_000L))))
                .isEqualTo(HexFormat.of().parseHex("41ffffffffffffffff3b83e6a0"));
        assertThat(write(ValDuration.create(TextReader.MAX_DURATION)))
                .isEqualTo(HexFormat.of().parseHex("417fffffffffffffff3b9ac9ff"));
        for (final Duration duration : List.of(
                Duration.ofNanos(1L),
                Duration.ofNanos(-1L),
                Duration.ofSeconds(5, 1_000L),
                Duration.ofMillis(Long.MAX_VALUE).plusMillis(1),
                Duration.ofMillis(Long.MIN_VALUE).minusMillis(1),
                Duration.ofMillis(Long.MAX_VALUE).plusNanos(1),
                TextReader.MAX_DURATION,
                TextReader.MAX_DURATION.negated())) {
            final byte[] bytes = write(ValDuration.create(duration));
            assertThat(bytes).hasSize(1 + 12).startsWith((byte) 65);
            assertThat(read(bytes)).isEqualTo(ValDuration.create(duration));
        }
    }

    // A duration has one form: the long form is never written for one that fits the short one.
    @Test
    void longFormIsNeverWrittenForADurationThatFitsTheShortOne() {
        for (final Duration duration : List.of(
                Duration.ZERO,
                Duration.ofMillis(1),
                Duration.ofMillis(-1),
                Duration.ofDays(1),
                Duration.ofHours(24),
                Duration.ofDays(106_751_991_167L),
                Duration.ofMillis(Long.MAX_VALUE),
                Duration.ofMillis(Long.MIN_VALUE))) {
            assertThat(write(ValDuration.create(duration))).hasSize(1 + Long.BYTES).startsWith((byte) 10);
            assertThatThrownBy(() -> DurationBytes.toLongForm(duration))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        // 1d and 24h are one duration, so the same bytes.
        assertThat(write(ValDuration.create(Duration.ofDays(1)))).isEqualTo(write(ValDuration.create(86_400_000L)));
    }

    // A long form that could not have been written is an error for that value, and never a wrong duration.
    @Test
    void longFormWithNanosecondsThatAreNotOfASecond() {
        final Val val = read(HexFormat.of().parseHex("4100000000000000003b9aca00"));
        assertThat(val).isInstanceOf(ValErr.class);
        assertThat(read(HexFormat.of().parseHex("41800000000000000000000000"))).isInstanceOf(ValErr.class);
    }

    // The type numbers that were stored before, to 13, and those of the new types, 14 to 19, never change.
    @Test
    void typeNumbersArePinned() {
        assertThat(Stream.of(Type.values()).map(type -> type.name() + "=" + type.getId()))
                .containsExactly("NULL=0", "BOOLEAN=1", "FLOAT=2", "DOUBLE=3", "INTEGER=4", "LONG=5", "DATETIME=6",
                        "STRING=7", "ERR=9", "DURATION=10", "BYTE=11", "SHORT=12", "XML=13", "PERIOD=14",
                        "DECIMAL=15", "IP=16", "DATE=17", "LIST=18", "JSON=19");
    }

    // What was stored before the range was set is read as an error for that value, and the rest is still read.
    @Test
    void storedValuesOutsideTheRange() {
        final byte[] bytes = new byte[1 + Long.BYTES];
        bytes[0] = Type.DATETIME.getId();
        ByteBuffer.wrap(bytes, 1, Long.BYTES).order(ByteOrder.LITTLE_ENDIAN).putLong(Long.MAX_VALUE);
        final Val val = read(bytes);
        assertThat(val).isInstanceOf(ValErr.class);
        assertThat(val.toString()).contains("is not in the years 1 to 9999");
    }

    private static byte[] write(final Val val) {
        try (final UnsafeByteBufferOutput output = new UnsafeByteBufferOutput(64)) {
            try (final KryoDataWriter writer = new KryoDataWriter(output)) {
                ValSerialiser.write(writer, val);
            }
            final ByteBuffer byteBuffer = output.getByteBuffer();
            byteBuffer.flip();
            final byte[] bytes = new byte[byteBuffer.remaining()];
            byteBuffer.get(bytes);
            return bytes;
        }
    }

    private static Val read(final byte[] bytes) {
        try (final KryoDataReader reader = new KryoDataReader(new ByteBufferInput(ByteBuffer.wrap(bytes)))) {
            return ValSerialiser.read(reader);
        }
    }

    @Test
    void ensureAllSerialisers() {
        for (final Type type : Type.values()) {
            final Serialiser serialiser = ValSerialiser.getSerialiser(type.getId());
            assertThat(serialiser)
                    .withFailMessage(() -> "No serialiser for type " + type)
                    .isNotNull();
        }

    }
}
