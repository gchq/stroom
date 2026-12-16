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
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValIp;
import stroom.query.language.functions.ValJson;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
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
