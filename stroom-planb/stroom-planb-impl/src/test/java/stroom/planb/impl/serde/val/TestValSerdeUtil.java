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

package stroom.planb.impl.serde.val;

import stroom.bytebuffer.impl6.ByteBufferFactoryImpl;
import stroom.bytebuffer.impl6.ByteBuffers;
import stroom.query.language.functions.DurationBytes;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValIp;
import stroom.query.language.functions.ValJson;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestValSerdeUtil {

    private final ByteBuffers byteBuffers = new ByteBuffers(new ByteBufferFactoryImpl());

    @Test
    void timesAreReadAsTheyAreWritten() {
        final List<Val> values = List.of(
                ValDateTime.create(1234L),
                ValDuration.create(-1234L),
                ValPeriod.create(1, -2, 3),
                ValPeriod.create(0, 0, Integer.MAX_VALUE));

        for (final Val value : values) {
            final Val read = ValSerdeUtil.write(value, byteBuffers, ValSerdeUtil::read);
            assertThat(read).isEqualTo(value);
        }
    }

    // A duration of whole milliseconds that fit 64 bits keeps the bytes it always had: the type and the milliseconds.
    @Test
    void wholeMillisecondDurationKeepsItsOldBytes() {
        assertThat(hex(ValDuration.create(1_000L))).isEqualTo("0a00000000000003e8");
        assertThat(hex(ValDuration.create(-1234L))).isEqualTo("0afffffffffffffb2e");
        assertThat(hex(ValDuration.create(0L))).isEqualTo("0a0000000000000000");
        assertThat(hex(ValDuration.create(Long.MAX_VALUE))).isEqualTo("0a7fffffffffffffff");
        assertThat(hex(ValDuration.create(Long.MIN_VALUE))).isEqualTo("0a8000000000000000");
        assertThat(read("0a00000000000003e8")).isEqualTo(ValDuration.create(1_000L));
    }

    // Any other duration is in the long form, which is the same bytes in every store: a marker, whole seconds and
    // the nanoseconds of the second.
    @Test
    void otherDurationsAreInTheLongForm() {
        final Duration longest = Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L);
        assertThat(hex(ValDuration.create(Duration.ofNanos(-1_500_000L)))).isEqualTo("41ffffffffffffffff3b83e6a0");
        assertThat(hex(ValDuration.create(Duration.ofNanos(1L)))).isEqualTo("41000000000000000000000001");
        assertThat(hex(ValDuration.create(longest))).isEqualTo("417fffffffffffffff3b9ac9ff");
        assertThat(hex(ValDuration.create(longest.negated()))).isEqualTo("41800000000000000000000001");
        // Whole milliseconds, but more of them than 64 bits hold.
        assertThat(hex(ValDuration.create(Duration.ofMillis(Long.MAX_VALUE).plusMillis(1))))
                .isEqualTo("410020c49ba5e353f730291a00");
        for (final Duration duration : List.of(Duration.ofNanos(-1_500_000L), Duration.ofNanos(1L), longest,
                longest.negated(), Duration.ofMillis(Long.MAX_VALUE).plusMillis(1),
                Duration.ofMillis(Long.MIN_VALUE).minusNanos(1))) {
            final ValDuration value = ValDuration.create(duration);
            assertThat(hex(value))
                    .isEqualTo("41" + HexFormat.of().formatHex(DurationBytes.toLongForm(duration)));
            assertThat(ValSerdeUtil.write(value, byteBuffers, ValSerdeUtil::read)).isEqualTo(value);
        }
    }

    // The long form is never written for a duration that fits the old one, so each duration has one stored form.
    @Test
    void longFormIsNeverWrittenForADurationThatFits() {
        for (final long millis : new long[]{0, 1, -1, 999, 1_000, -86_400_000L, Long.MAX_VALUE, Long.MIN_VALUE}) {
            assertThat(hex(ValDuration.create(Duration.ofMillis(millis)))).as(String.valueOf(millis)).startsWith("0a");
        }
    }

    // Bytes of the long form that aren't a duration are read as an error, and not thrown.
    @Test
    void badLongFormIsAnError() {
        assertThat(read("41000000000000000040000000")).isInstanceOf(ValErr.class);
        assertThat(read("41800000000000000000000000")).isInstanceOf(ValErr.class);
    }

    private String hex(final Val value) {
        return ValSerdeUtil.write(value, byteBuffers, byteBuffer -> {
            final byte[] bytes = new byte[byteBuffer.remaining()];
            byteBuffer.duplicate().get(bytes);
            return HexFormat.of().formatHex(bytes);
        });
    }

    private static Val read(final String hex) {
        return ValSerdeUtil.read(ByteBuffer.wrap(HexFormat.of().parseHex(hex)));
    }

    @Test
    void decimalsAndIpAddressesAreReadAsTheyAreWritten() {
        final List<Val> values = List.of(
                ValDecimal.create(new BigDecimal("0.1")),
                ValDecimal.create(new BigDecimal("-12345678901234567890123456789012345678")),
                ValDecimal.create(new BigDecimal("0.00000000000000000000000000000000000001")),
                ValDecimal.create(BigDecimal.ZERO),
                ValIp.create(new byte[]{10, 0, 0, 1}),
                ValDate.create(LocalDate.of(2024, 7, 1)),
                ValDate.create(LocalDate.of(1, 1, 1)),
                ValDateTime.create(Instant.parse("2024-07-01T10:00:00.123456789Z")),
                ValDateTime.create(Instant.parse("1969-12-31T23:59:59.999999999Z")),
                ValDuration.create(Duration.ofNanos(-1_500_000L)),
                ValDuration.create(Duration.ofNanos(1L)),
                ValIp.create(new byte[]{0x20, 0x01, 0x0d, (byte) 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1}));

        for (final Val value : values) {
            final Val read = ValSerdeUtil.write(value, byteBuffers, ValSerdeUtil::read);
            assertThat(read).isEqualTo(value);
        }
    }

    @Test
    void listsAndJsonAreReadAsTheyAreWritten() {
        final List<Val> values = List.of(
                ValList.create(Type.STRING, List.of(ValString.create("a"), ValNull.INSTANCE)),
                ValList.create(Type.LONG, List.of()),
                ValList.ofAny(List.of(ValLong.create(1), ValString.create("b"),
                        ValList.create(Type.DOUBLE, List.of(ValDouble.create(2.5))))),
                ValJson.parse("{\"a\": [1, 1.10, true], \"b\": \"x\"}"),
                ValJson.parse("\"text\""));

        for (final Val value : values) {
            final Val read = ValSerdeUtil.write(value, byteBuffers, ValSerdeUtil::read);
            assertThat(read).isEqualTo(value);
        }
    }
}
