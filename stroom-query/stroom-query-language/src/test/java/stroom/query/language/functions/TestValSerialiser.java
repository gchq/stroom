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
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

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
        assertThat(write(negative)).hasSize(1 + 8)
                .startsWith(ValSerialiser.DURATION_WITH_NANOS_ID);
        for (final Val val : List.of(millis, nanos, before1970, negative, ValDuration.create(Duration.ofNanos(1L)))) {
            assertThat(read(write(val))).isEqualTo(val);
        }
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
