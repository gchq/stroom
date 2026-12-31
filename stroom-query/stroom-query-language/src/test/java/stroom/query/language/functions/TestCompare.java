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

package stroom.query.language.functions;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class TestCompare {

    private static final Supplier<ZoneId> LONDON = () -> ZoneId.of("Europe/London");

    // Numbers are compared by their exact values, whatever their types, with no tolerance.
    @Test
    void numbersAreExact() {
        assertThat(equal(ValLong.create(5), ValDouble.create(5.0))).isEqualTo(ValBoolean.TRUE);
        assertThat(equal(ValDecimal.create(new BigDecimal("0.1")), ValDouble.create(0.1))).isEqualTo(ValBoolean.FALSE);
        assertThat(equal(ValDouble.create(-0.0), ValLong.create(0))).isEqualTo(ValBoolean.TRUE);
        assertThat(equal(ValDouble.create(0.1 + 0.2), ValDouble.create(0.3))).isEqualTo(ValBoolean.FALSE);
        // A float is the double of its shortest text.
        assertThat(equal(ValFloat.create(1.1f), ValDouble.create(1.1))).isEqualTo(ValBoolean.TRUE);
        assertThat(equal(ValFloat.create(0.1f), ValDouble.create(0.1))).isEqualTo(ValBoolean.TRUE);
        assertThat(equal(ValFloat.create(0.1f), ValDecimal.create(new BigDecimal("0.1")))).isEqualTo(ValBoolean.FALSE);
        // A long past the doubles that are exact is still told apart from its neighbour.
        assertThat(equal(ValLong.create(9_007_199_254_740_993L), ValDouble.create(9_007_199_254_740_992.0)))
                .isEqualTo(ValBoolean.FALSE);
        assertThat(Compare.compareNumbers(ValLong.create(1), ValDecimal.create(new BigDecimal("1.5")))).isNegative();
        assertThat(Compare.compareNumbers(ValDouble.create(Double.POSITIVE_INFINITY), ValLong.create(Long.MAX_VALUE)))
                .isPositive();
    }

    // Text is in the order of its code points, which is not that of Java's chars past the first plane.
    @Test
    void textIsByCodePoint() {
        assertThat(Compare.compareText("10", "9")).isNegative();
        assertThat(Compare.compareText("Z", "a")).isNegative();
        assertThat(Compare.compareText("a", "ab")).isNegative();
        assertThat(Compare.compareText("ab", "ab")).isZero();
        final String emoji = new String(Character.toChars(0x1F600));
        assertThat(Compare.compareText(emoji, "�")).isPositive();
        assertThat(emoji.compareTo("�")).isNegative();
    }

    // A date with a datetime is its midnight in the time zone of the query.
    @Test
    void dateIsMidnightInTheQueryZone() {
        final ValDate date = ValDate.create(LocalDate.parse("2024-07-01"));
        assertThat(equal(date, ValDateTime.create(Instant.parse("2024-06-30T23:00:00Z")))).isEqualTo(ValBoolean.TRUE);
        assertThat(equal(date, ValDateTime.create(Instant.parse("2024-07-01T00:00:00Z")))).isEqualTo(ValBoolean.FALSE);
        assertThat(Compare.order(date, ValDateTime.create(Instant.parse("2024-07-01T00:00:00Z")), LONDON))
                .isNegative();
    }

    // A period is equal to another with the same months and days, and has no order.
    @Test
    void periodsAreEqualByMonthsAndDays() {
        assertThat(equal(ValPeriod.create(1, 0, 0), ValPeriod.create(0, 12, 0))).isEqualTo(ValBoolean.TRUE);
        assertThat(equal(ValPeriod.create(0, 1, 0), ValPeriod.create(0, 0, 30))).isEqualTo(ValBoolean.FALSE);
        assertThat(Compare.notComparable(ValPeriod.create(0, 1, 0), ValPeriod.create(0, 2, 0), true).toString())
                .contains("A period has no order");
        assertThat(equal(ValPeriod.create(0, 0, 14), ValPeriod.create(Period.ofWeeks(2)))).isEqualTo(ValBoolean.TRUE);
        assertThat(Compare.notComparable(ValPeriod.create(0, 0, 1), ValPeriod.create(0, 0, 2), true).toString())
                .contains("daysBetween()");
        // No period is compared with a duration, of days or of months, for equality or for order.
        for (final ValPeriod period : List.of(ValPeriod.create(0, 0, 1), ValPeriod.create(0, 1, 0))) {
            for (final boolean ordering : new boolean[]{false, true}) {
                assertThat(Compare.notComparable(period, ValDuration.create(86_400_000L), ordering).toString())
                        .contains("A period has no fixed length");
                assertThat(Compare.notComparable(ValDuration.create(86_400_000L), period, ordering).toString())
                        .contains("A period has no fixed length");
            }
        }
        assertThat(equal(ValPeriod.create(0, 0, 1), ValDuration.create(86_400_000L)).type().isError()).isTrue();
        // A day of a duration is 24 hours.
        assertThat(equal(ValDuration.create(Duration.ofDays(1)), ValDuration.create(86_400_000L)))
                .isEqualTo(ValBoolean.TRUE);
    }

    // A time zone of the query that can't be used is an error for the row, not one that ends the search.
    @Test
    void anUnusableZoneIsAnError() {
        final Supplier<ZoneId> unusable = () -> {
            throw new DateTimeException("Unknown time zone 'Mars/Base'");
        };
        final Val equal = Compare.equal(ValDate.create(LocalDate.parse("2024-07-01")),
                ValDateTime.create(Instant.parse("2024-06-30T23:00:00Z")), unusable);
        assertThat(equal.type().isError()).isTrue();
        assertThat(equal.toString()).contains("Mars/Base");
    }

    // An IPv4 address mapped to IPv6 is the IPv4 address, and IPv4 comes before IPv6.
    @Test
    void ipAddressesAreByAddress() throws UnknownHostException {
        final ValIp v4 = ValIp.create(InetAddress.getByName("10.0.0.1"));
        final ValIp mapped = ValIp.create(InetAddress.getByName("::ffff:10.0.0.1"));
        final ValIp v6 = ValIp.create(InetAddress.getByName("::1"));
        assertThat(equal(v4, mapped)).isEqualTo(ValBoolean.TRUE);
        assertThat(Compare.order(v4, v6, LONDON)).isNegative();
    }

    // An error comes first, the first first, then a null, then values of two kinds, or with no order, are an error.
    @Test
    void errorsThenNullsThenKinds() {
        final ValErr first = ValErr.create("first");
        final ValErr second = ValErr.create("second");
        assertThat(Compare.notComparable(first, second, false)).isEqualTo(first);
        assertThat(Compare.notComparable(ValNull.INSTANCE, second, false)).isEqualTo(second);
        assertThat(Compare.notComparable(ValNull.INSTANCE, ValLong.create(1), false)).isEqualTo(ValNull.INSTANCE);
        assertThat(Compare.notComparable(ValString.create("5"), ValLong.create(5), false).toString())
                .contains("Can't compare a string and a long. Cast the text, as in toLong(x)");
        assertThat(Compare.notComparable(ValBoolean.TRUE, ValBoolean.FALSE, true).toString())
                .contains("A value of type boolean has no order");
        assertThat(Compare.notComparable(ValBoolean.TRUE, ValBoolean.FALSE, false)).isNull();
        assertThat(equal(ValBoolean.TRUE, ValBoolean.TRUE)).isEqualTo(ValBoolean.TRUE);
    }

    private static Val equal(final Val a, final Val b) {
        return Compare.equal(a, b, LONDON);
    }
}
