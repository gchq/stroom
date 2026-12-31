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

package stroom.query.common.v2;

import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.TypedFieldKeys.KeyRange;
import stroom.query.common.v2.TypedFieldKeys.TermKeys;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValIp;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestTypedFieldKeys {

    private static final long DAY = 86_400_000L;

    private static final long HOUR_NANOS = Duration.ofHours(1).toNanos();

    @Test
    void handlesOnlyTheNewTypes() {
        assertThat(TypedFieldKeys.handles(FieldType.DURATION)).isTrue();
        assertThat(TypedFieldKeys.handles(FieldType.DECIMAL)).isTrue();
        assertThat(TypedFieldKeys.handles(FieldType.DAY)).isTrue();
        assertThat(TypedFieldKeys.handles(FieldType.IPV4_ADDRESS)).isTrue();
        assertThat(TypedFieldKeys.handles(FieldType.DATE)).isFalse();
        assertThat(TypedFieldKeys.handles(FieldType.LONG)).isFalse();
        assertThat(TypedFieldKeys.handles(FieldType.TEXT)).isFalse();
    }

    @Test
    void durationKeyIsNanoseconds() {
        assertThat(TypedFieldKeys.durationKey(ValDuration.create(Duration.ofHours(1).plusNanos(5))))
                .isEqualTo(HOUR_NANOS + 5);
        assertThat(TypedFieldKeys.durationKey(ValDuration.create(Duration.ofNanos(-1500))))
                .isEqualTo(-1500L);
        assertThat(TypedFieldKeys.durationOf(HOUR_NANOS + 5))
                .isEqualTo(ValDuration.create(Duration.ofHours(1).plusNanos(5)));
    }

    // A duration longer than a long of nanoseconds holds, about 292 years, has no key, so is not stored as the
    // limit, which would be another duration.
    @Test
    void longDurationHasNoKey() {
        final Duration longest = Duration.ofNanos(Long.MAX_VALUE);
        final Duration least = Duration.ofNanos(Long.MIN_VALUE);
        assertThat(TypedFieldKeys.durationKey(ValDuration.create(longest))).isEqualTo(Long.MAX_VALUE);
        assertThat(TypedFieldKeys.durationKey(ValDuration.create(least))).isEqualTo(Long.MIN_VALUE);
        assertThat(TypedFieldKeys.holdsDuration(longest)).isTrue();
        assertThat(TypedFieldKeys.holdsDuration(least)).isTrue();
        for (final Duration duration : List.of(longest.plusNanos(1), least.minusNanos(1),
                Duration.ofDays(400 * 365L), Duration.ofDays(-400 * 365L),
                Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L), Duration.ofSeconds(-Long.MAX_VALUE))) {
            assertThat(TypedFieldKeys.durationKey(ValDuration.create(duration))).as(duration.toString()).isNull();
            assertThat(TypedFieldKeys.holdsDuration(duration)).as(duration.toString()).isFalse();
        }
    }

    // A value of a term that is longer than an index holds is beyond every key: nothing is equal to it, everything
    // differs from it, and every key is on one side of it.
    @Test
    void termOfADurationThatNoIndexHoldsIsBeyondEveryKey() {
        final TermKeys<Long> nothing = new TermKeys<>(List.of(), false);
        final TermKeys<Long> everything = new TermKeys<>(List.of(new KeyRange<>(null, Long.MAX_VALUE)), false);
        final TermKeys<Long> everythingFrom = new TermKeys<>(List.of(new KeyRange<>(Long.MIN_VALUE, null)), false);
        assertThat(durations(Condition.EQUALS, "109500d")).isEqualTo(nothing);
        assertThat(durations(Condition.EQUALS, "-109500d")).isEqualTo(nothing);
        assertThat(durations(Condition.IN, "109500d", "1h"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(HOUR_NANOS, HOUR_NANOS)), false));
        assertThat(durations(Condition.NOT_EQUALS, "109500d")).isEqualTo(new TermKeys<>(List.of(), true));
        assertThat(durations(Condition.GREATER_THAN, "109500d")).isEqualTo(nothing);
        assertThat(durations(Condition.GREATER_THAN_OR_EQUAL_TO, "109500d")).isEqualTo(nothing);
        assertThat(durations(Condition.LESS_THAN, "109500d")).isEqualTo(everything);
        assertThat(durations(Condition.LESS_THAN_OR_EQUAL_TO, "109500d")).isEqualTo(everything);
        assertThat(durations(Condition.LESS_THAN, "-109500d")).isEqualTo(nothing);
        assertThat(durations(Condition.GREATER_THAN, "-109500d")).isEqualTo(everythingFrom);
        assertThat(durations(Condition.BETWEEN, "109500d", "146000d")).isEqualTo(nothing);
        assertThat(durations(Condition.BETWEEN, "1h", "146000d"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(HOUR_NANOS, Long.MAX_VALUE)), false));
        // The longest key is a duration that an index holds, so is found, and is less than a longer one.
        assertThat(durations(Condition.EQUALS, "9223372036854775807ns"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(Long.MAX_VALUE, Long.MAX_VALUE)), false));
        assertThat(durations(Condition.GREATER_THAN, "9223372036854775807ns")).isEqualTo(nothing);
        assertThat(TypedFieldKeys.isAtOrBeyondDurationKeys(Condition.EQUALS, List.of("109500d"))).isTrue();
        assertThat(TypedFieldKeys.isAtOrBeyondDurationKeys(Condition.EQUALS, List.of("9223372036854775807ns")))
                .isTrue();
        assertThat(TypedFieldKeys.isAtOrBeyondDurationKeys(Condition.IN, List.of("1h", "-109500d"))).isTrue();
        assertThat(TypedFieldKeys.isAtOrBeyondDurationKeys(Condition.GREATER_THAN, List.of("1h"))).isFalse();
        assertThat(TypedFieldKeys.isAtOrBeyondDurationKeys(Condition.EQUALS, List.of("an hour"))).isFalse();
    }

    // Stroom finds durations in rows that it holds as they are, so two that are longer than an index holds are
    // still two durations.
    @Test
    void durationsOfRowsAreExactHoweverLong() {
        final TermKeys<Duration> equal = TypedFieldKeys.termKeys(TypedFieldKeys.DURATION, Condition.EQUALS,
                List.of("109500d"));
        assertThat(equal).isEqualTo(new TermKeys<>(
                List.of(new KeyRange<>(Duration.ofDays(109_500), Duration.ofDays(109_500))), false));
        assertThat(TypedFieldKeys.durationValue(ValDuration.create(Duration.ofDays(146_000))))
                .isEqualTo(Duration.ofDays(146_000));
        assertThat(TypedFieldKeys.durationValue(ValPeriod.create(0, 0, 1))).isNull();
        assertThat(TypedFieldKeys.termKeys(TypedFieldKeys.DURATION, Condition.GREATER_THAN,
                List.of("9223372036854775807s999ms999us999ns")).ranges()).isEmpty();
        assertThat(TypedFieldKeys.termKeys(TypedFieldKeys.DURATION, Condition.EQUALS, List.of("1500")))
                .isEqualTo(new TermKeys<>(
                        List.of(new KeyRange<>(Duration.ofMillis(1_500), Duration.ofMillis(1_500))), false));
    }

    // The index of one event in memory holds a longer duration at the limit of the keys.
    @Test
    void longDurationIsInOrderAtTheLimit() {
        assertThat(TypedFieldKeys.durationOrderKey(ValDuration.create(Duration.ofDays(400 * 365L))))
                .isEqualTo(Long.MAX_VALUE);
        assertThat(TypedFieldKeys.durationOrderKey(ValDuration.create(Duration.ofDays(-400 * 365L))))
                .isEqualTo(Long.MIN_VALUE);
        assertThat(TypedFieldKeys.durationOrderKey(ValDuration.create(Duration.ofNanos(5)))).isEqualTo(5);
    }

    // A period has no fixed length, so has no key of a duration.
    @Test
    void periodHasNoDurationKey() {
        assertThat(TypedFieldKeys.durationKey(ValPeriod.create(0, 0, 1))).isNull();
        assertThat(TypedFieldKeys.durationOrderKey(ValPeriod.create(0, 0, 1))).isNull();
    }

    @Test
    void dayKeyIsDaysSince1970() {
        assertThat(TypedFieldKeys.dayKey(ValDate.create(LocalDate.of(1970, 1, 2)))).isEqualTo(1);
        assertThat(TypedFieldKeys.dayKey(ValDate.create(LocalDate.of(1969, 12, 31)))).isEqualTo(-1);
        assertThat(TypedFieldKeys.dayOf(20_000)).isEqualTo(ValDate.create(LocalDate.ofEpochDay(20_000)));
    }

    @Test
    void ipv4KeyIsMappedIntoIpv6() throws UnknownHostException {
        final byte[] key = TypedFieldKeys.ipKey(ValIp.create(InetAddress.getByName("10.0.0.1")));

        assertThat(TypedFieldKeys.toHex(key)).isEqualTo("00000000000000000000ffff0a000001");
        // And is given back as IPv4.
        assertThat(TypedFieldKeys.ipOf(key)).hasToString("10.0.0.1");
    }

    @Test
    void ipv6KeyIsItsBytes() throws UnknownHostException {
        final byte[] key = TypedFieldKeys.ipKey(ValIp.create(InetAddress.getByName("2001:db8::1")));

        assertThat(TypedFieldKeys.toHex(key)).isEqualTo("20010db8000000000000000000000001");
        assertThat(TypedFieldKeys.ipOf(TypedFieldKeys.fromHex(TypedFieldKeys.toHex(key))))
                .hasToString("2001:db8::1");
    }

    @Test
    void decimalKeyIsTheNearestDouble() {
        assertThat(TypedFieldKeys.decimalKey(ValDecimal.create(new BigDecimal("0.30000000000000000001"))))
                .isEqualTo(0.3);
    }

    // A value of another type has no key, so no field is made of it.
    @Test
    void valueOfAnotherTypeHasNoKey() {
        assertThat(TypedFieldKeys.durationKey(ValLong.create(5))).isNull();
        assertThat(TypedFieldKeys.dayKey(ValString.create("2026-01-01"))).isNull();
        assertThat(TypedFieldKeys.ipKey(ValString.create("10.0.0.1"))).isNull();
        assertThat(TypedFieldKeys.decimalKey(ValLong.create(5))).isNull();
        assertThat(TypedFieldKeys.durationKey(null)).isNull();
    }

    @Test
    void equalsIsOneKey() {
        assertThat(durations(Condition.EQUALS, "1h"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(HOUR_NANOS, HOUR_NANOS)), false));
    }

    // An untyped whole number of a term of a field of durations is milliseconds, as before the field had durations.
    @Test
    void wholeNumberOfADurationIsMilliseconds() {
        assertThat(durations(Condition.EQUALS, "1500"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(1_500_000_000L, 1_500_000_000L)), false));
    }

    @Test
    void notEqualsOfAnExactKeyIsNegated() {
        assertThat(durations(Condition.NOT_EQUALS, "1h"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(HOUR_NANOS, HOUR_NANOS)), true));
    }

    @Test
    void greaterAndLessThanOfAnExactKeyLeaveOutTheKey() {
        assertThat(durations(Condition.GREATER_THAN, "1h"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(HOUR_NANOS + 1, null)), false));
        assertThat(durations(Condition.GREATER_THAN_OR_EQUAL_TO, "1h"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(HOUR_NANOS, null)), false));
        assertThat(durations(Condition.LESS_THAN, "1h"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(null, HOUR_NANOS - 1)), false));
        assertThat(durations(Condition.LESS_THAN_OR_EQUAL_TO, "1h"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(null, HOUR_NANOS)), false));
    }

    // Nothing is more than the last key or less than the first.
    @Test
    void nothingIsPastTheEnds() {
        final TermKeys<byte[]> afterLast = TypedFieldKeys.termKeys(TypedFieldKeys.IP_ADDRESS,
                Condition.GREATER_THAN, List.of("ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"));
        final TermKeys<byte[]> beforeFirst = TypedFieldKeys.termKeys(TypedFieldKeys.IP_ADDRESS,
                Condition.LESS_THAN, List.of("::"));

        assertThat(afterLast.ranges()).isEmpty();
        assertThat(afterLast.negated()).isFalse();
        assertThat(beforeFirst.ranges()).isEmpty();
    }

    @Test
    void nextAndPreviousIpAddressCarry() {
        final KeyRange<byte[]> after = TypedFieldKeys.termKeys(TypedFieldKeys.IP_ADDRESS,
                Condition.GREATER_THAN, List.of("10.0.0.255")).ranges().getFirst();
        final KeyRange<byte[]> before = TypedFieldKeys.termKeys(TypedFieldKeys.IP_ADDRESS,
                Condition.LESS_THAN, List.of("10.0.1.0")).ranges().getFirst();

        assertThat(TypedFieldKeys.toHex(after.lower())).isEqualTo("00000000000000000000ffff0a000100");
        assertThat(TypedFieldKeys.toHex(before.upper())).isEqualTo("00000000000000000000ffff0a0000ff");
    }

    @Test
    void betweenIsOneRange() {
        assertThat(durations(Condition.BETWEEN, "1s", "1h"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(1_000_000_000L, HOUR_NANOS)), false));
        assertThat(durations(Condition.BETWEEN, "1h", "1h"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(HOUR_NANOS, HOUR_NANOS)), false));
    }

    @Test
    void inIsOneKeyForEachValue() {
        assertThat(durations(Condition.IN, "1s", "1h"))
                .isEqualTo(new TermKeys<>(List.of(
                        new KeyRange<>(1_000_000_000L, 1_000_000_000L),
                        new KeyRange<>(HOUR_NANOS, HOUR_NANOS)), false));
    }

    // A decimal is held as the nearest double, which can only narrow, so a term takes in every decimal that might
    // meet it, and Stroom checks the values it finds.
    @Test
    void decimalTermsTakeInEveryDecimalThatMightMeetThem() {
        assertThat(decimals(Condition.GREATER_THAN, "0.1"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(0.1, null)), false));
        assertThat(decimals(Condition.LESS_THAN, "0.1"))
                .isEqualTo(new TermKeys<>(List.of(new KeyRange<>(null, 0.1)), false));
        // Every row, as which differ can't be told.
        assertThat(decimals(Condition.NOT_EQUALS, "0.1"))
                .isEqualTo(new TermKeys<>(List.of(), true));
    }

    @Test
    void dayIsReadAsADateOrElseByTheReaderOfDatetimes() {
        final TypedFieldKeys.KeyType<Long> days = TypedFieldKeys.days(text -> {
            if ("now()".equals(text)) {
                return 2 * DAY + 1;
            }
            throw new IllegalArgumentException("Not a datetime");
        });

        // A date is its midnight in UTC, and a datetime its instant.
        assertThat(TypedFieldKeys.termKeys(days, Condition.EQUALS, List.of("1970-01-02")).ranges())
                .containsExactly(new KeyRange<>(DAY, DAY));
        assertThat(TypedFieldKeys.termKeys(days, Condition.EQUALS, List.of("now()")).ranges())
                .containsExactly(new KeyRange<>(2 * DAY + 1, 2 * DAY + 1));
        assertThatThrownBy(() -> TypedFieldKeys.termKeys(days, Condition.EQUALS, List.of("soon")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // A day is compared with a datetime by its midnight in UTC, as a column of datetimes held a day before it had
    // days, so a time range that ends at now takes in today.
    @Test
    void dayIsComparedWithADatetimeByItsMidnight() {
        final long now = 2 * DAY + 1;
        final TypedFieldKeys.KeyType<Long> days = TypedFieldKeys.days(text -> now);

        // Today, day 2, began before now.
        assertThat(dayRanges(days, Condition.LESS_THAN, "now()"))
                .containsExactly(new KeyRange<>(Integer.MIN_VALUE, 2));
        assertThat(dayRanges(days, Condition.GREATER_THAN_OR_EQUAL_TO, "now()"))
                .containsExactly(new KeyRange<>(3, Integer.MAX_VALUE));
        assertThat(dayRanges(days, Condition.GREATER_THAN, "now()"))
                .containsExactly(new KeyRange<>(3, Integer.MAX_VALUE));
        assertThat(dayRanges(days, Condition.LESS_THAN_OR_EQUAL_TO, "now()"))
                .containsExactly(new KeyRange<>(Integer.MIN_VALUE, 2));
        // No day begins at now.
        assertThat(dayRanges(days, Condition.EQUALS, "now()")).isEmpty();
        // A date is that day.
        assertThat(dayRanges(days, Condition.LESS_THAN, "1970-01-03"))
                .containsExactly(new KeyRange<>(Integer.MIN_VALUE, 1));
        assertThat(dayRanges(days, Condition.BETWEEN, "1970-01-02", "1970-01-03"))
                .containsExactly(new KeyRange<>(1, 2));
        assertThat(TypedFieldKeys.dayMillisKey(ValDate.create(LocalDate.of(1970, 1, 3)))).isEqualTo(2 * DAY);
    }

    // A network in CIDR notation is the range of its addresses.
    @Test
    void networkIsTheRangeOfItsAddresses() {
        assertThat(ipRanges(Condition.EQUALS, "192.168.1.0/24"))
                .containsExactly("192.168.1.0-192.168.1.255");
        // The bits of the host are cleared.
        assertThat(ipRanges(Condition.EQUALS, "192.168.1.7/24"))
                .containsExactly("192.168.1.0-192.168.1.255");
        assertThat(ipRanges(Condition.NOT_EQUALS, "10.0.0.0/8"))
                .containsExactly("10.0.0.0-10.255.255.255");
        assertThat(ips(Condition.NOT_EQUALS, "10.0.0.0/8").negated()).isTrue();
        assertThat(ipRanges(Condition.IN, "10.0.0.0/8", "192.168.1.1"))
                .containsExactly("10.0.0.0-10.255.255.255", "192.168.1.1-192.168.1.1");
        assertThat(ipRanges(Condition.EQUALS, "2001:db8::/32"))
                .containsExactly("2001:db8::-2001:db8:ffff:ffff:ffff:ffff:ffff:ffff");
        assertThat(ipRanges(Condition.EQUALS, "10.1.2.3/32"))
                .containsExactly("10.1.2.3-10.1.2.3");
        assertThat(ipRanges(Condition.EQUALS, "10.1.2.3/0"))
                .containsExactly("0.0.0.0-255.255.255.255");
        assertThatThrownBy(() -> ips(Condition.EQUALS, "10.0.0.0/33"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("from 0 to 32");
        assertThatThrownBy(() -> ips(Condition.EQUALS, "10.0.0.0/x"))
                .isInstanceOf(IllegalArgumentException.class);
        // A network is not one address to compare with.
        assertThatThrownBy(() -> ips(Condition.GREATER_THAN, "10.0.0.0/8"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void valueThatCantBeReadIsRefused() {
        assertThatThrownBy(() -> durations(Condition.EQUALS, "an hour"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'an hour' can't be read as a duration");
        assertThatThrownBy(() -> decimals(Condition.EQUALS, "1e5x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("as a decimal");
        assertThatThrownBy(() -> TypedFieldKeys.termKeys(TypedFieldKeys.IP_ADDRESS, Condition.EQUALS,
                List.of("10.0.0.256")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("as an IP address");
    }

    @Test
    void wrongNumberOfValuesIsRefused() {
        assertThatThrownBy(() -> durations(Condition.BETWEEN, "1h"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2 values");
        assertThatThrownBy(() -> durations(Condition.EQUALS, "1h", "2h"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1 value");
    }

    @Test
    void betweenBackwardsIsRefused() {
        assertThatThrownBy(() -> durations(Condition.BETWEEN, "1h", "1s"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be more than");
    }

    @Test
    void conditionOfTextIsRefused() {
        assertThatThrownBy(() -> durations(Condition.CONTAINS, "1h"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("isn't one of these values");
    }

    @Test
    void conditionsOfTextDontFindByKeys() {
        assertThat(TypedFieldKeys.findsByKeys(Condition.EQUALS)).isTrue();
        assertThat(TypedFieldKeys.findsByKeys(Condition.IN_DICTIONARY)).isTrue();
        assertThat(TypedFieldKeys.findsByKeys(Condition.CONTAINS)).isFalse();
        assertThat(TypedFieldKeys.findsByKeys(Condition.MATCHES_REGEX)).isFalse();
    }

    // A day's values are split as date terms are, keeping the parts of an expression together.
    @Test
    void dayValuesAreSplitAsDateTerms() {
        assertThat(TypedFieldKeys.termValues(FieldType.DAY, Condition.BETWEEN, "startOfDay() - 1d, startOfDay()"))
                .containsExactly("startOfDay() - 1d", "startOfDay()");
        assertThat(TypedFieldKeys.termValues(FieldType.DAY, Condition.IN, "2026-01-01, 2026-01-02"))
                .containsExactly("2026-01-01", "2026-01-02");
    }

    // A duration can have spaces, so its values are split only at commas.
    @Test
    void durationValuesAreSplitAtCommas() {
        assertThat(TypedFieldKeys.termValues(FieldType.DURATION, Condition.IN, "1h 30m, 2h"))
                .containsExactly("1h 30m", "2h");
        assertThat(TypedFieldKeys.termValues(FieldType.DURATION, Condition.BETWEEN, "1 h, 2 h"))
                .containsExactly("1 h", "2 h");
    }

    @Test
    void otherValuesAreSplitAtCommasAndSpacesForIn() {
        assertThat(TypedFieldKeys.termValues(FieldType.IPV4_ADDRESS, Condition.IN, "10.0.0.1 10.0.0.2,10.0.0.3"))
                .containsExactly("10.0.0.1", "10.0.0.2", "10.0.0.3");
        assertThat(TypedFieldKeys.termValues(FieldType.DECIMAL, Condition.BETWEEN, "1.5,2.5"))
                .containsExactly("1.5", "2.5");
        assertThat(TypedFieldKeys.termValues(FieldType.DECIMAL, Condition.EQUALS, "1.5, 2.5"))
                .containsExactly("1.5, 2.5");
    }

    // An expression that can't be read is refused as any value is, whatever the reader of datetimes throws.
    @Test
    void dayExpressionThatCantBeReadIsRefused() {
        final TypedFieldKeys.KeyType<Long> days = TypedFieldKeys.days(text -> {
            throw new DateTimeException("Bad expression");
        });

        assertThatThrownBy(() -> TypedFieldKeys.termKeys(days, Condition.EQUALS, List.of("startOfDay() +")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'startOfDay() +' can't be read as a day: Bad expression");
    }

    private static List<KeyRange<Integer>> dayRanges(final TypedFieldKeys.KeyType<Long> days,
                                                     final Condition condition,
                                                     final String... values) {
        return TypedFieldKeys.dayRanges(TypedFieldKeys.termKeys(days, condition, List.of(values))).ranges();
    }

    private static TermKeys<byte[]> ips(final Condition condition, final String... values) {
        return TypedFieldKeys.termKeys(TypedFieldKeys.IP_ADDRESS, condition, List.of(values));
    }

    private static List<String> ipRanges(final Condition condition, final String... values) {
        return ips(condition, values).ranges()
                .stream()
                .map(range -> TypedFieldKeys.ipOf(range.lower()) + "-" + TypedFieldKeys.ipOf(range.upper()))
                .toList();
    }

    private static TermKeys<Long> durations(final Condition condition, final String... values) {
        return TypedFieldKeys.durationTermKeys(condition, List.of(values));
    }

    private static TermKeys<Double> decimals(final Condition condition, final String... values) {
        return TypedFieldKeys.termKeys(TypedFieldKeys.DECIMAL, condition, List.of(values));
    }
}
