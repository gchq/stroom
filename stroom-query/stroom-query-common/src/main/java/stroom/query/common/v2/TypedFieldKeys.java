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
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValIp;
import stroom.query.language.token.InTermsUtil;
import stroom.query.language.types.FieldValueReader;
import stroom.query.language.types.TextReader;
import stroom.util.shared.NullSafe;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/// The keys by which a Lucene index holds and finds values of the field types that "What a source declares" in
/// `types-and-comparisons.md` gives fields, shared by every Lucene module that writes shards, and by which Stroom
/// finds days and IP addresses in rows it holds, so that each finds the same rows:
///
/// - a duration is a long of nanoseconds, so one of more than about 292 years has no key and is not stored;
/// - a day is an int of days since 1970, found by the milliseconds of its midnight in UTC, so that a term of a
///   datetime compares a day as a column of datetimes held it before the column had days;
/// - an IP address is its 16 bytes, an IPv4 address mapped into IPv6 as Lucene's own `InetAddressPoint` holds it;
/// - a decimal is the nearest double, which can only narrow, and its exact text is stored for Stroom's check.
///
/// A key of each type is ordered as the values are, so each condition of a term is a set of ranges of keys.
public final class TypedFieldKeys {

    // The longest and the least duration that there is, and that an index holds as nanoseconds in 64 bits.
    private static final Duration LONGEST_DURATION = Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L);
    private static final Duration LEAST_DURATION = LONGEST_DURATION.negated();
    private static final Duration LONGEST_KEY = Duration.ofNanos(Long.MAX_VALUE);
    private static final Duration LEAST_KEY = Duration.ofNanos(Long.MIN_VALUE);

    /// Durations, as they are, to the nanosecond, by which Stroom finds them in rows that it holds, which can be
    /// longer than an index holds. An index finds them by [#durationTermKeys].
    public static final KeyType<Duration> DURATION = new KeyType<>(
            true,
            null,
            TypedFieldKeys::readDuration,
            Comparator.naturalOrder(),
            key -> key.compareTo(LONGEST_DURATION) >= 0
                    ? null
                    : key.plusNanos(1),
            key -> key.compareTo(LEAST_DURATION) <= 0
                    ? null
                    : key.minusNanos(1));

    /// Decimals, as the nearest doubles, which are not exact, so a condition is widened to take in every decimal
    /// that might meet it.
    public static final KeyType<Double> DECIMAL = new KeyType<Double>(
            false,
            null,
            text -> readDecimal(text).doubleValue(),
            Comparator.naturalOrder(),
            key -> null,
            key -> null);

    /// IP addresses, as 16 bytes. A network in CIDR notation, as `192.168.1.0/24`, is the range of its addresses
    /// for `=`, `!=` and `in`.
    public static final KeyType<byte[]> IP_ADDRESS = new KeyType<>(
            true,
            TypedFieldKeys::readIpRange,
            text -> ipKey(ValIp.create(read(text, TextReader.readIp(text), "an IP address"))),
            Arrays::compareUnsigned,
            TypedFieldKeys::nextIpKey,
            TypedFieldKeys::previousIpKey);

    private static final Set<Condition> KEY_CONDITIONS = EnumSet.of(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN,
            Condition.IN_DICTIONARY);
    private static final int IP_KEY_BYTES = 16;
    private static final int IPV4_BYTES = 4;
    private static final long NANOS_PER_MILLI = 1_000_000L;
    private static final long MILLIS_PER_DAY = 86_400_000L;
    private static final int IPV4_IN_IPV6_BITS = 96;
    private static final HexFormat HEX = HexFormat.of();

    private TypedFieldKeys() {
        // Only static.
    }

    /// Says whether a type of field is one whose keys are made here.
    ///
    /// @param fieldType The type of the field.
    /// @return True if it is a duration, a decimal, a day or an IP address.
    public static boolean handles(final FieldType fieldType) {
        return FieldValueReader.reads(fieldType);
    }

    /// Makes the key type of days, whose keys are the milliseconds of each day's midnight in UTC. A value that is a
    /// date is its midnight; a value that isn't is read by the given reader, as a date and time expression whose
    /// instant is compared with each day's midnight, as a column of datetimes held a day before it had days, so
    /// that a time range ending at `now()` takes in today.
    ///
    /// @param dateTimeReader Reads a date and time expression as its milliseconds since 1970, or throws
    ///                       [IllegalArgumentException].
    /// @return The key type, of milliseconds since 1970.
    public static KeyType<Long> days(final Function<String, Long> dateTimeReader) {
        return new KeyType<Long>(
                true,
                null,
                text -> {
                    final LocalDate date = TextReader.readDate(text);
                    return date != null
                            ? date.toEpochDay() * MILLIS_PER_DAY
                            : readDateTime(dateTimeReader, text);
                },
                Comparator.naturalOrder(),
                key -> key == Long.MAX_VALUE
                        ? null
                        : key + 1,
                key -> key == Long.MIN_VALUE
                        ? null
                        : key - 1);
    }

    /// Gives the range of days, as days since 1970, whose midnights in UTC are in a range of the keys of
    /// [#days], for an index that holds days.
    ///
    /// @param range The range of milliseconds.
    /// @return The range of days, or null if no day's midnight is in it.
    public static KeyRange<Integer> dayRange(final KeyRange<Long> range) {
        final long lower = range.lower() == null
                ? Integer.MIN_VALUE
                : Math.max(Integer.MIN_VALUE, Math.ceilDiv(range.lower(), MILLIS_PER_DAY));
        final long upper = range.upper() == null
                ? Integer.MAX_VALUE
                : Math.min(Integer.MAX_VALUE, Math.floorDiv(range.upper(), MILLIS_PER_DAY));
        return lower > upper
                ? null
                : new KeyRange<>((int) lower, (int) upper);
    }

    /// Gives the ranges of days of the keys a term finds, as [#dayRange] gives them, leaving out ranges that hold
    /// no day.
    ///
    /// @param termKeys The keys of [#days] that a term finds.
    /// @return The ranges of days since 1970.
    public static TermKeys<Integer> dayRanges(final TermKeys<Long> termKeys) {
        final List<KeyRange<Integer>> ranges = new ArrayList<>(termKeys.ranges().size());
        for (final KeyRange<Long> range : termKeys.ranges()) {
            final KeyRange<Integer> days = dayRange(range);
            if (days != null) {
                ranges.add(days);
            }
        }
        return new TermKeys<>(ranges, termKeys.negated());
    }

    /// Says whether a condition is one that finds by keys. Others, as `contains`, match the text of a value.
    ///
    /// @param condition The condition of a term.
    /// @return True if it is `=`, `!=`, `>`, `>=`, `<`, `<=`, `between`, `in` or `in dictionary`.
    public static boolean findsByKeys(final Condition condition) {
        return KEY_CONDITIONS.contains(condition);
    }

    /// Splits the value of a term into the values its condition is given, in the same way wherever the term is
    /// searched: `between` and `in` split a day's value as date terms are split, keeping commas in brackets, and a
    /// duration's only at commas, as a duration can have spaces, and the others' at commas and, for `in`, spaces.
    ///
    /// @param fieldType The type of the term's field.
    /// @param condition The term's condition, which isn't `in dictionary`.
    /// @param value     The term's value.
    /// @return The values.
    public static List<String> termValues(final FieldType fieldType,
                                          final Condition condition,
                                          final String value) {
        if (!Condition.IN.equals(condition) && !Condition.BETWEEN.equals(condition)) {
            return List.of(value);
        }
        if (FieldType.DAY.equals(fieldType)) {
            return List.of(DateExpressionParser.splitValues(value));
        }
        if (FieldType.DURATION.equals(fieldType) || Condition.BETWEEN.equals(condition)) {
            return Arrays.stream(value.split(","))
                    .map(String::trim)
                    .filter(text -> !text.isEmpty())
                    .toList();
        }
        return InTermsUtil.getInTerms(value);
    }

    /// Gives the key of a duration.
    ///
    /// @param val The value.
    /// @return The nanoseconds, or null if it isn't a duration, or is one of more than about 292 years, whose
    ///         nanoseconds don't fit 64 bits, so that an index doesn't store it.
    public static Long durationKey(final Val val) {
        if (val instanceof final ValDuration duration && holdsDuration(duration.toDuration())) {
            return duration.toDuration().toNanos();
        }
        return null;
    }

    /// Tells whether an index can hold a duration, which it holds as nanoseconds in 64 bits.
    ///
    /// @param duration The duration.
    /// @return False if it is more than about 292 years either way.
    public static boolean holdsDuration(final Duration duration) {
        try {
            duration.toNanos();
            return true;
        } catch (final ArithmeticException e) {
            return false;
        }
    }

    /// Gives the key of a duration for an index of one event in memory, which only narrows what Stroom then
    /// checks, and is not a store: a duration that no index can hold is held at the limit of the keys, so that
    /// the event is still found by a term that it meets.
    ///
    /// @param val The value.
    /// @return The nanoseconds, the limit of 64 bits for a longer duration, or null if it isn't a duration.
    public static Long durationOrderKey(final Val val) {
        if (val instanceof final ValDuration duration) {
            return saturatedNanos(duration.toDuration());
        }
        return null;
    }

    /// Gives a duration as the key by which Stroom finds it in rows that it holds.
    ///
    /// @param val The value.
    /// @return The duration, or null if it isn't one.
    public static Duration durationValue(final Val val) {
        if (val instanceof final ValDuration duration) {
            return duration.toDuration();
        }
        return null;
    }

    /// Gives the ranges of keys of an index that a term of a field of durations finds. A value of the term that
    /// is longer than an index holds is beyond every key, so `=` and `in` of it find nothing, `!=` finds every
    /// row, and an ordering against it is right for every key.
    ///
    /// @param condition The term's condition.
    /// @param values    The term's values, as [#termKeys] takes them.
    /// @return The ranges.
    /// @throws IllegalArgumentException As [#termKeys] throws it.
    public static TermKeys<Long> durationTermKeys(final Condition condition, final List<String> values) {
        final TermKeys<Duration> exact = termKeys(DURATION, condition, values);
        final List<KeyRange<Long>> ranges = new ArrayList<>(exact.ranges().size());
        for (final KeyRange<Duration> range : exact.ranges()) {
            final Duration lower = range.lower();
            final Duration upper = range.upper();
            final boolean beyondEveryKey = (lower != null && lower.compareTo(LONGEST_KEY) > 0)
                                           || (upper != null && upper.compareTo(LEAST_KEY) < 0);
            if (!beyondEveryKey) {
                // An end that is beyond the keys on the other side takes in every key on that side.
                ranges.add(new KeyRange<>(
                        NullSafe.get(lower, TypedFieldKeys::saturatedNanos),
                        NullSafe.get(upper, TypedFieldKeys::saturatedNanos)));
            }
        }
        return new TermKeys<>(ranges, exact.negated());
    }

    /// Says whether a term of a field of durations has a value at or beyond the limit of the keys of an index.
    /// Where the keys are those of [#durationOrderKey], a key at the limit may be of a longer duration, so the
    /// keys can't tell whether a row meets such a term, and Stroom must check it.
    ///
    /// @param condition The term's condition.
    /// @param values    The term's values, as [#termKeys] takes them.
    /// @return True if a value is about 292 years or more either way. False if a value can't be read, which the
    ///         search of the term reports.
    public static boolean isAtOrBeyondDurationKeys(final Condition condition, final List<String> values) {
        try {
            return termKeys(DURATION, condition, values).ranges().stream().anyMatch(range ->
                    isAtOrBeyondKeys(range.lower()) || isAtOrBeyondKeys(range.upper()));
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean isAtOrBeyondKeys(final Duration duration) {
        return duration != null
               && (duration.compareTo(LONGEST_KEY) >= 0 || duration.compareTo(LEAST_KEY) <= 0);
    }

    /// Gives the key of a day.
    ///
    /// @param val The value.
    /// @return The days since 1970, or null if it isn't a day.
    public static Integer dayKey(final Val val) {
        if (val instanceof final ValDate day) {
            return day.getEpochDay();
        }
        return null;
    }

    /// Gives the key of a day for the key type of [#days].
    ///
    /// @param val The value.
    /// @return The milliseconds of its midnight in UTC, or null if it isn't a day.
    public static Long dayMillisKey(final Val val) {
        if (val instanceof final ValDate day) {
            return day.getEpochDay() * MILLIS_PER_DAY;
        }
        return null;
    }

    /// Gives the key of an IP address.
    ///
    /// @param val The value.
    /// @return The 16 bytes, or null if it isn't an IP address.
    public static byte[] ipKey(final Val val) {
        if (val instanceof final ValIp ip) {
            final byte[] bytes = ip.getBytes();
            if (bytes.length == IP_KEY_BYTES) {
                return bytes;
            }
            // An IPv4 address mapped into IPv6, ::ffff:a.b.c.d, as Lucene's InetAddressPoint holds it.
            final byte[] key = new byte[IP_KEY_BYTES];
            key[10] = (byte) 0xff;
            key[11] = (byte) 0xff;
            System.arraycopy(bytes, 0, key, IP_KEY_BYTES - IPV4_BYTES, IPV4_BYTES);
            return key;
        }
        return null;
    }

    /// Gives the key of a decimal.
    ///
    /// @param val The value.
    /// @return The nearest double, or null if it isn't a decimal.
    public static Double decimalKey(final Val val) {
        if (val instanceof final ValDecimal decimal) {
            return decimal.getValue().doubleValue();
        }
        return null;
    }

    /// Gives the value of a stored duration key.
    ///
    /// @param nanos The nanoseconds.
    /// @return The duration.
    public static Val durationOf(final long nanos) {
        return ValDuration.create(Duration.ofNanos(nanos));
    }

    /// Gives the value of a stored day key.
    ///
    /// @param epochDay The days since 1970.
    /// @return The day.
    public static Val dayOf(final int epochDay) {
        return ValDate.create(LocalDate.ofEpochDay(epochDay));
    }

    /// Gives the value of a stored IP address key, an IPv4 address mapped into IPv6 being given as IPv4.
    ///
    /// @param key The 16 bytes.
    /// @return The address.
    public static Val ipOf(final byte[] key) {
        return ValIp.create(key);
    }

    /// Writes an IP address key as 32 hexadecimal digits, which sort as the addresses do, for an index that holds
    /// addresses as terms.
    ///
    /// @param key The 16 bytes.
    /// @return The digits.
    public static String toHex(final byte[] key) {
        return HEX.formatHex(key);
    }

    /// Reads an IP address key written by [#toHex].
    ///
    /// @param hex The 32 hexadecimal digits.
    /// @return The 16 bytes.
    public static byte[] fromHex(final String hex) {
        return HEX.parseHex(hex);
    }

    /// Gives the ranges of keys that a term finds. A term of a type whose keys are not exact finds every key that
    /// might meet it, so Stroom must check the values it finds.
    ///
    /// @param keyType   The type of keys.
    /// @param condition The term's condition.
    /// @param values    The term's values: two for [Condition#BETWEEN], any number for [Condition#IN] and
    ///                  [Condition#IN_DICTIONARY], and one for the others.
    /// @param <K>       The type of a key.
    /// @return The ranges.
    /// @throws IllegalArgumentException If a value can't be read, the condition isn't one of a number, or there are
    ///                                  the wrong number of values.
    public static <K> TermKeys<K> termKeys(final KeyType<K> keyType,
                                           final Condition condition,
                                           final List<String> values) {
        return switch (condition) {
            case EQUALS -> new TermKeys<>(List.of(keyType.readRange(one(values))), false);
            case NOT_EQUALS -> keyType.exact()
                    ? new TermKeys<>(List.of(keyType.readRange(one(values))), true)
                    // A key that is not exact can't tell which values differ, so every row is found.
                    : new TermKeys<>(List.of(), true);
            case GREATER_THAN -> {
                final K key = keyType.read(one(values));
                final K lower = keyType.exact()
                        ? keyType.next().apply(key)
                        : key;
                yield new TermKeys<>(lower == null
                        ? List.of()
                        : List.of(new KeyRange<>(lower, null)), false);
            }
            case GREATER_THAN_OR_EQUAL_TO -> new TermKeys<>(List.of(new KeyRange<>(keyType.read(one(values)), null)),
                    false);
            case LESS_THAN -> {
                final K key = keyType.read(one(values));
                final K upper = keyType.exact()
                        ? keyType.previous().apply(key)
                        : key;
                yield new TermKeys<>(upper == null
                        ? List.of()
                        : List.of(new KeyRange<>(null, upper)), false);
            }
            case LESS_THAN_OR_EQUAL_TO -> new TermKeys<>(List.of(new KeyRange<>(null, keyType.read(one(values)))),
                    false);
            case BETWEEN -> {
                if (values.size() != 2) {
                    throw new IllegalArgumentException("2 values are needed for between");
                }
                final K lower = keyType.read(values.get(0));
                final K upper = keyType.read(values.get(1));
                if (keyType.comparator().compare(lower, upper) > 0) {
                    throw new IllegalArgumentException("The first value of between must not be more than the second");
                }
                yield new TermKeys<>(List.of(new KeyRange<>(lower, upper)), false);
            }
            case IN, IN_DICTIONARY -> {
                final List<KeyRange<K>> ranges = new ArrayList<>(values.size());
                for (final String value : values) {
                    ranges.add(keyType.readRange(value));
                }
                yield new TermKeys<>(ranges, false);
            }
            default -> throw new IllegalArgumentException("The condition '" + condition.getDisplayValue()
                                                          + "' isn't one of these values");
        };
    }

    // A date and time expression that can't be read is refused as any value is.
    private static long readDateTime(final Function<String, Long> dateTimeReader, final String text) {
        try {
            return dateTimeReader.apply(text);
        } catch (final IllegalArgumentException e) {
            throw e;
        } catch (final RuntimeException e) {
            throw new IllegalArgumentException("'" + text + "' can't be read as a day: " + e.getMessage(), e);
        }
    }

    // A network in CIDR notation is the range of its addresses, and anything else one address.
    private static KeyRange<byte[]> readIpRange(final String text) {
        final int slash = text.indexOf('/');
        if (slash < 0) {
            return single(IP_ADDRESS.read(text));
        }
        final String address = text.substring(0, slash).trim();
        final ValIp ip = ValIp.create(read(text, TextReader.readIp(address), "an IP address"));
        final Long bits = TextReader.readLong(text.substring(slash + 1).trim());
        final boolean ipv4 = ip.getBytes().length == IPV4_BYTES;
        final int maxBits = ipv4
                ? 32
                : 128;
        if (bits == null || bits < 0 || bits > maxBits) {
            throw new IllegalArgumentException("'" + text + "' can't be read as a network, as its prefix must be a "
                                               + "number of bits from 0 to " + maxBits);
        }
        // The bits of the network are kept and the rest cleared for the first address and set for the last.
        final int networkBits = (int) (ipv4
                ? IPV4_IN_IPV6_BITS + bits
                : bits);
        final byte[] first = ipKey(ip);
        final byte[] last = first.clone();
        for (int bit = networkBits; bit < IP_KEY_BYTES * 8; bit++) {
            final int mask = 0x80 >>> (bit % 8);
            first[bit / 8] = (byte) (first[bit / 8] & ~mask);
            last[bit / 8] = (byte) (last[bit / 8] | mask);
        }
        return new KeyRange<>(first, last);
    }

    private static <K> KeyRange<K> single(final K key) {
        return new KeyRange<>(key, key);
    }

    private static String one(final List<String> values) {
        if (values.size() != 1) {
            throw new IllegalArgumentException("1 value is needed, not " + values.size());
        }
        return values.getFirst();
    }

    // A whole number is a number of milliseconds, as an untyped value of a term of a field of durations was read
    // before the field had durations.
    private static Duration readDuration(final String text) {
        final Long millis = TextReader.readLong(text);
        if (millis != null) {
            return Duration.ofMillis(millis);
        }
        return read(text, TextReader.readDuration(text), "a duration");
    }

    private static BigDecimal readDecimal(final String text) {
        return read(text, TextReader.readDecimal(text), "a decimal");
    }

    private static <T> T read(final String text, final T value, final String type) {
        if (value == null) {
            throw new IllegalArgumentException("'" + text + "' can't be read as " + type);
        }
        return value;
    }

    private static long saturatedNanos(final Duration duration) {
        try {
            return duration.toNanos();
        } catch (final ArithmeticException e) {
            return duration.isNegative()
                    ? Long.MIN_VALUE
                    : Long.MAX_VALUE;
        }
    }

    private static byte[] nextIpKey(final byte[] key) {
        final byte[] next = key.clone();
        for (int i = next.length - 1; i >= 0; i--) {
            next[i]++;
            if (next[i] != 0) {
                return next;
            }
        }
        // It was the last address.
        return null;
    }

    private static byte[] previousIpKey(final byte[] key) {
        final byte[] previous = key.clone();
        for (int i = previous.length - 1; i >= 0; i--) {
            previous[i]--;
            if (previous[i] != (byte) 0xff) {
                return previous;
            }
        }
        // It was the first address.
        return null;
    }


    // --------------------------------------------------------------------------------


    /// A type of key.
    ///
    /// @param exact      True if a key is the value exactly, and false if it can only narrow.
    /// @param ranger     Reads the text of a term's value of `=`, `!=` or `in` as a range of keys, as a network of
    ///                   addresses, or null if each is one key.
    /// @param reader     Reads the text of a term's value as a key, or throws [IllegalArgumentException].
    /// @param comparator Orders keys as their values are ordered.
    /// @param next       Gives the key after one, or null if it is the last.
    /// @param previous   Gives the key before one, or null if it is the first.
    /// @param <K>        The type of a key.
    public record KeyType<K>(boolean exact,
                             Function<String, KeyRange<K>> ranger,
                             Function<String, K> reader,
                             Comparator<K> comparator,
                             Function<K, K> next,
                             Function<K, K> previous) {

        /// Reads the text of a term's value as a key.
        ///
        /// @param text The text.
        /// @return The key.
        /// @throws IllegalArgumentException If it can't be read.
        public K read(final String text) {
            if (text == null) {
                throw new IllegalArgumentException("A value is needed");
            }
            return reader.apply(text.trim());
        }

        /// Reads the text of a term's value of `=`, `!=` or `in` as the range of keys it finds.
        ///
        /// @param text The text.
        /// @return The range.
        /// @throws IllegalArgumentException If it can't be read.
        public KeyRange<K> readRange(final String text) {
            if (ranger == null || text == null) {
                return single(read(text));
            }
            return ranger.apply(text.trim());
        }
    }


    // --------------------------------------------------------------------------------


    /// A range of keys.
    ///
    /// @param lower The first key, or null for no first.
    /// @param upper The last key, or null for no last.
    /// @param <K>   The type of a key.
    public record KeyRange<K>(K lower, K upper) {

    }


    // --------------------------------------------------------------------------------


    /// The keys that a term finds.
    ///
    /// @param ranges  The ranges of keys, any of which is found; none finds nothing.
    /// @param negated True if a term finds every row whose key is not in the ranges.
    /// @param <K>     The type of a key.
    public record TermKeys<K>(List<KeyRange<K>> ranges, boolean negated) {

    }
}
