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

package stroom.query.language.types;

import stroom.query.language.cases.CaseTable;
import stroom.query.language.cases.CaseTable.Case;

import com.google.common.net.InetAddresses;
import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TestTextReader {

    @TestFactory
    Stream<DynamicTest> reading() {
        return CaseTable.read("reading.md")
                .stream()
                .map(c -> DynamicTest.dynamicTest(c.name() + " as " + c.get("Type"), () -> test(c)));
    }

    @Test
    void nothingToRead() {
        assertThat(TextReader.readLong(null)).isNull();
        assertThat(TextReader.readDouble(null)).isNull();
        assertThat(TextReader.readDecimal(null)).isNull();
        assertThat(TextReader.readBoolean(null)).isNull();
        assertThat(TextReader.readDate(null)).isNull();
        assertThat(TextReader.readDateTime(null)).isNull();
        assertThat(TextReader.readDuration(null)).isNull();
        assertThat(TextReader.readPeriod(null)).isNull();
        assertThat(TextReader.readIp(null)).isNull();
    }

    // Each value has one form, so that values that are equal are stored and grouped as one.
    @Test
    void oneFormOfEachValue() {
        assertThat(TextReader.readDecimal("1.50")).isEqualTo(TextReader.readDecimal("1.5")).hasToString("1.5");
        assertThat(TextReader.readDecimal("15e-1").scale()).isEqualTo(1);
        assertThat(TextReader.readDecimal("1e3").scale()).isZero();
        assertThat(TextReader.readDecimal("-0.0")).isSameAs(BigDecimal.ZERO);
        assertThat(Double.doubleToRawLongBits(TextReader.readDouble("-0"))).isEqualTo(Double.doubleToRawLongBits(0.0));
        assertThat(TextReader.readIp("::ffff:10.0.0.1")).isEqualTo(TextReader.readIp("10.0.0.1"));
    }

    // Whole seconds in 64 bits and the nanoseconds of a second, either way.
    @Test
    void longestDurationIsAbout292BillionYears() {
        assertThat(TextReader.MAX_DURATION).isEqualTo(Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L));
        assertThat(TextReader.readDuration("9223372036854775807s999ms999us999ns"))
                .isEqualTo(TextReader.MAX_DURATION);
        assertThat(TextReader.readDuration("-9223372036854775807s999ms999us999ns"))
                .isEqualTo(TextReader.MAX_DURATION.negated());
        assertThat(TextReader.readDuration("9223372036854775808s")).isNull();
        assertThat(TextReader.readDuration("-9223372036854775808s")).isNull();
        assertThat(TextReader.duration("9223372036854775808s").reason())
                .isEqualTo("'9223372036854775808s' is out of range, as a duration is at most about 292 billion "
                           + "years either way");
        final long days = TextReader.MAX_DURATION.toDays();
        assertThat(TextReader.readDuration(days + "d")).isEqualTo(Duration.ofDays(days));
        assertThat(TextReader.readDuration("-" + days + "d")).isEqualTo(Duration.ofDays(-days));
        assertThat(TextReader.readDuration((days + 1) + "d")).isNull();
        assertThat(TextReader.isDurationInRange(Duration.ofSeconds(Long.MIN_VALUE))).isFalse();
        assertThat(TextReader.isDurationInRange(Duration.ofSeconds(Long.MIN_VALUE, 1))).isTrue();
    }

    // Long.MAX_VALUE means no limit to callers, and is no datetime, so its date term is left out.
    @Test
    void datetimeMillisAreTheYears1To9999() {
        assertThat(TextReader.isDateTimeMillis(0L)).isTrue();
        assertThat(TextReader.isDateTimeMillis(TextReader.MIN_DATE_TIME.toEpochMilli())).isTrue();
        assertThat(TextReader.isDateTimeMillis(TextReader.MIN_DATE_TIME.toEpochMilli() - 1)).isFalse();
        assertThat(TextReader.isDateTimeMillis(TextReader.MAX_DATE_TIME.toEpochMilli())).isTrue();
        assertThat(TextReader.isDateTimeMillis(TextReader.MAX_DATE_TIME.toEpochMilli() + 1)).isFalse();
        assertThat(TextReader.isDateTimeMillis(Long.MAX_VALUE)).isFalse();
        assertThat(TextReader.isDateTimeMillis(Long.MIN_VALUE)).isFalse();
    }

    // A long run of digits is read quickly, and is too large for every type.
    @Test
    void longRunOfDigits() {
        final String digits = "9".repeat(100_000);
        assertThat(TextReader.readLong(digits)).isNull();
        assertThat(TextReader.readDouble(digits)).isNull();
        assertThat(TextReader.readDecimal(digits)).isNull();
        assertThat(TextReader.readDuration(digits + "s")).isNull();
        assertThat(TextReader.readPeriod(digits + "d")).isNull();
    }

    private static void test(final Case c) {
        c.requireNoZone();
        Assumptions.assumeThat(c.isDue()).as(c.due()).isTrue();
        final String[] type = c.get("Type").split(" ");
        final String text = c.get("Text");
        final Object value = switch (type[0]) {
            case "long" -> TextReader.readLong(text);
            case "double" -> TextReader.readDouble(text);
            case "decimal" -> {
                final BigDecimal decimal = TextReader.readDecimal(text);
                yield decimal == null
                        ? null
                        : decimal.toPlainString();
            }
            case "boolean" -> TextReader.readBoolean(text);
            case "date" -> TextReader.readDate(text);
            case "datetime" -> {
                final Instant instant = type.length > 1
                        ? TextReader.readDateTime(text, ZoneId.of(type[1]))
                        : TextReader.readDateTime(text);
                yield instant;
            }
            case "duration" -> TextReader.readDuration(text);
            case "period" -> TextReader.readPeriod(text);
            case "ip" -> {
                final InetAddress address = TextReader.readIp(text);
                yield address == null
                        ? null
                        : InetAddresses.toAddrString(address);
            }
            default -> throw new IllegalArgumentException(c.where() + ": Unknown type " + type[0]);
        };
        assertThat(Objects.toString(value))
                .as("%s: '%s' read as %s", c.where(), text, c.get("Type"))
                .isEqualTo(c.get("Gives"));
    }
}
