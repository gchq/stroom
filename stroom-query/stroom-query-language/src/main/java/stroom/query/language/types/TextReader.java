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

import com.google.common.net.InetAddresses;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetAddress;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The one reader of text for each type, as "Reading text" in `stroom-query-language/docs/types-and-comparisons.md`
/// has it. Casts and data sources that have text read it with these.
///
/// Text is trimmed first, and blank text is null. Text that can't be read, or whose value is out of range, is null:
/// these never throw for what the text holds.
public final class TextReader {

    /// The longest that a decimal can be, in digits, and the most of them that can be after the point.
    public static final int DECIMAL_DIGITS = 38;

    /// The earliest datetime, at the start of year 1.
    public static final Instant MIN_DATE_TIME = Instant.parse("0001-01-01T00:00:00Z");
    /// The latest datetime, at the end of year 9999.
    public static final Instant MAX_DATE_TIME = Instant.parse("9999-12-31T23:59:59.999999999Z");
    /// The longest duration, which is the difference of any two datetimes.
    public static final Duration MAX_DURATION = Duration.between(MIN_DATE_TIME, MAX_DATE_TIME);

    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");
    // The longest exponent that is read, past which no long, double or decimal is anything but zero or too large.
    private static final int MAX_EXPONENT_DIGITS = 4;
    private static final Pattern EXPONENT = Pattern.compile("[eE][+-]?(\\d+)$");
    private static final int MAX_LONG_DIGITS = 19;

    private static final Pattern DATE = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})");
    private static final Pattern DATE_TIME = Pattern.compile(
            "(\\d{4})-(\\d{2})-(\\d{2})"
            + "(?:[Tt](\\d{2}):(\\d{2})(?::(\\d{2})(?:\\.(\\d+))?)?"
            + "([Zz]|[+-]\\d{2}(?::?\\d{2})?)?)?");
    private static final int NANO_DIGITS = 9;

    private static final Pattern DURATION_PARTS = Pattern.compile(
            "([+-])?\\s*((?:\\d+(?:\\.\\d+)?(?:ns|us|ms|s|m|h|d|w)\\s*)+)");
    private static final Pattern DURATION_PART = Pattern.compile("(\\d+)(?:\\.(\\d+))?(ns|us|ms|s|m|h|d|w)");
    private static final Pattern CLOCK = Pattern.compile(
            "([+-])?(?:(\\d+)\\.)?(\\d{1,2}):(\\d{2})(?::(\\d{2})(?:\\.(\\d+))?)?");
    private static final Pattern PERIOD_PARTS = Pattern.compile(
            "([+-])?\\s*((?:\\d+(?:mon|d|w|M|y)\\s*)+)");
    private static final Pattern PERIOD_PART = Pattern.compile("(\\d+)(mon|d|w|M|y)");

    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    private static final int HOURS_PER_DAY = 24;
    private static final int MINUTES_PER_HOUR = 60;
    private static final int SECONDS_PER_MINUTE = 60;
    private static final int MONTHS_PER_YEAR = 12;
    private static final int DAYS_PER_WEEK = 7;

    private TextReader() {
    }

    /// Reads a long: an optional sign and a decimal number, with an optional fraction and exponent, whose value is
    /// whole, such as `+5`, `005`, `5.0` and `1e3`.
    ///
    /// @param text The text.
    /// @return The long, or `null` if the text isn't one or is out of range.
    public static Long readLong(final String text) {
        final BigDecimal decimal = readNumber(text);
        if (decimal == null || decimal.signum() == 0) {
            return decimal == null
                    ? null
                    : 0L;
        }
        final BigDecimal whole = decimal.stripTrailingZeros();
        if (whole.scale() > 0 || whole.precision() - whole.scale() > MAX_LONG_DIGITS) {
            return null;
        }
        try {
            return whole.longValueExact();
        } catch (final ArithmeticException e) {
            return null;
        }
    }

    /// Reads a double: an optional sign and a decimal number, with an optional fraction and exponent, as the nearest
    /// double, such as `5.7`, `.5` and `1.5E-3`.
    ///
    /// @param text The text.
    /// @return The double, or `null` if the text isn't one, or is too large or too small for one that isn't zero.
    public static Double readDouble(final String text) {
        final BigDecimal decimal = readNumber(text);
        if (decimal == null) {
            return null;
        } else if (decimal.signum() == 0) {
            // One form of zero.
            return 0.0;
        }
        final double value = decimal.doubleValue();
        return Double.isInfinite(value) || value == 0
                ? null
                : value;
    }

    /// Reads a decimal, as a double is read but exactly, in its one form, with no zeros at its end.
    ///
    /// @param text The text.
    /// @return The decimal, or `null` if the text isn't one or it doesn't fit 38 digits, of which up to 38 can be
    ///         after the point.
    public static BigDecimal readDecimal(final String text) {
        final BigDecimal decimal = readNumber(text);
        return decimal == null
                ? null
                : toDecimal(decimal);
    }

    /// Makes a decimal of its one form, with no zeros at its end and no negative scale.
    ///
    /// @param decimal The decimal.
    /// @return The decimal, or `null` if it doesn't fit 38 digits, of which up to 38 can be after the point.
    public static BigDecimal toDecimal(final BigDecimal decimal) {
        if (decimal.signum() == 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal stripped = decimal.stripTrailingZeros();
        if (stripped.precision() - stripped.scale() > DECIMAL_DIGITS) {
            return null;
        }
        if (stripped.scale() < 0) {
            stripped = stripped.setScale(0);
        }
        return Math.max(stripped.precision(), stripped.scale()) > DECIMAL_DIGITS
                ? null
                : stripped;
    }

    /// Reads a boolean: `true` or `false` in any case, or `1` or `0`.
    ///
    /// @param text The text.
    /// @return The boolean, or `null` if the text isn't one.
    public static Boolean readBoolean(final String text) {
        final String trimmed = trim(text);
        if (trimmed == null) {
            return null;
        } else if ("true".equalsIgnoreCase(trimmed) || "1".equals(trimmed)) {
            return Boolean.TRUE;
        } else if ("false".equalsIgnoreCase(trimmed) || "0".equals(trimmed)) {
            return Boolean.FALSE;
        }
        return null;
    }

    /// Reads a date, such as `2024-07-01`.
    ///
    /// @param text The text.
    /// @return The date, or `null` if the text isn't one, or it is a day that its month doesn't have, or a year
    ///         before 1.
    public static LocalDate readDate(final String text) {
        final String trimmed = trim(text);
        if (trimmed == null) {
            return null;
        }
        final Matcher matcher = DATE.matcher(trimmed);
        return matcher.matches()
                ? date(matcher)
                : null;
    }

    /// Tells whether milliseconds since the epoch are a datetime: in the years 1 to 9999. A limit outside them, such
    /// as `Long.MAX_VALUE` for no limit, can't be written as a date term, and excludes nothing.
    ///
    /// @param epochMillis Milliseconds since 1970-01-01T00:00:00Z.
    /// @return `true` if they are in the years 1 to 9999.
    public static boolean isDateTimeMillis(final long epochMillis) {
        return epochMillis >= MIN_DATE_TIME.toEpochMilli() && epochMillis <= MAX_DATE_TIME.toEpochMilli();
    }

    /// Reads a datetime in UTC, if the text has no offset.
    ///
    /// @param text The text.
    /// @return The datetime, or `null` if the text isn't one.
    /// @see #readDateTime(String, ZoneId)
    public static Instant readDateTime(final String text) {
        return readDateTime(text, ZoneOffset.UTC);
    }

    /// Reads a datetime: ISO 8601 with a 4 digit year and an optional time, with a `T` or `t` before it, and an
    /// optional offset, `Z`, `z`, `+01:00`, `+0100` or `+01`. A fraction of a second can have any number of digits,
    /// and those past the ninth are cut off. With no time it is midnight, and `24:00` is the midnight that ends the
    /// day. A time that the clocks skip moves on by the length of the gap, and one that happens twice is the first.
    ///
    /// @param text The text.
    /// @param zone The time zone of text that has no offset.
    /// @return The datetime, or `null` if the text isn't one, or it is a day or time that doesn't exist, or is
    ///         outside the years 1 to 9999.
    public static Instant readDateTime(final String text, final ZoneId zone) {
        return readDateTime(text, () -> zone);
    }

    /// Reads a datetime, as [#readDateTime(String, ZoneId)] does, asking for the time zone only if the text has no
    /// offset, so that text with one can be read whatever the time zone is.
    ///
    /// @param text The text.
    /// @param zone Gets the time zone of text that has no offset.
    /// @return The datetime, or `null` if the text isn't one, or it is a day or time that doesn't exist, or is
    ///         outside the years 1 to 9999.
    public static Instant readDateTime(final String text, final Supplier<ZoneId> zone) {
        final String trimmed = trim(text);
        if (trimmed == null) {
            return null;
        }
        final Matcher matcher = DATE_TIME.matcher(trimmed);
        if (!matcher.matches()) {
            return null;
        }
        final LocalDate date = date(matcher);
        if (date == null) {
            return null;
        }
        try {
            final LocalDateTime local = matcher.group(4) == null
                    ? date.atStartOfDay()
                    : localDateTime(date, matcher);
            if (local == null) {
                return null;
            }
            final String offset = matcher.group(8);
            final Instant instant = offset == null
                    ? ZonedDateTime.ofLocal(local, zone.get(), null).toInstant()
                    : local.toInstant(offset(offset));
            return inRange(instant)
                    ? instant
                    : null;
        } catch (final DateTimeException | ArithmeticException e) {
            return null;
        }
    }

    /// Reads a duration: numbers and units, `ns`, `us`, `ms`, `s`, `m`, `h`, `d` and `w`, with a day as 24 hours, such
    /// as `1h30m`, `1.5h` and `- 1d 2h`, or ISO 8601, such as `PT1H30M`, or a clock, with a sign and days and a
    /// fraction if it has them, such as `1.02:30:00` and `-00:00:01.5`. Digits of a fraction past a nanosecond are
    /// cut off.
    ///
    /// @param text The text.
    /// @return The duration, or `null` if the text isn't one or it is longer than the difference of any two
    ///         datetimes.
    public static Duration readDuration(final String text) {
        final String trimmed = trim(text);
        if (trimmed == null) {
            return null;
        }
        try {
            final Duration duration;
            final Matcher parts = DURATION_PARTS.matcher(trimmed);
            final Matcher clock = CLOCK.matcher(trimmed);
            if (parts.matches()) {
                duration = durationParts(parts.group(1), parts.group(2));
            } else if (clock.matches()) {
                duration = clock(clock);
            } else if (isIso(trimmed)) {
                duration = Duration.parse(trimmed);
            } else {
                return null;
            }
            return duration == null || duration.abs().compareTo(MAX_DURATION) > 0
                    ? null
                    : duration;
        } catch (final DateTimeParseException | ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    /// Reads a period: whole numbers and units, `d`, `w`, `M` or `mon`, and `y`, with a sign, such as `1y2M` and
    /// `-3mon`, or ISO 8601, such as `P1Y2M3D`. A year is 12 months and a week is 7 days.
    ///
    /// @param text The text.
    /// @return The period, in months and days, or `null` if the text isn't one or is too long.
    public static Period readPeriod(final String text) {
        final String trimmed = trim(text);
        if (trimmed == null) {
            return null;
        }
        try {
            final Matcher parts = PERIOD_PARTS.matcher(trimmed);
            final Period period;
            if (parts.matches()) {
                period = periodParts(parts.group(1), parts.group(2));
            } else if (isIso(trimmed)) {
                period = Period.parse(trimmed);
            } else {
                return null;
            }
            return Period.of(0, Math.toIntExact(period.toTotalMonths()), period.getDays());
        } catch (final DateTimeParseException | ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    /// Reads an IP address: IPv4 or IPv6, in any of its usual forms. An IPv4 address in an IPv6 form is IPv4. No name
    /// is ever looked up. An IPv6 address with a zone, such as `fe80::1%eth0`, isn't read, as the zone is an interface
    /// of the machine that it was written on.
    ///
    /// @param text The text.
    /// @return The address, or `null` if the text isn't one.
    public static InetAddress readIp(final String text) {
        final String trimmed = trim(text);
        if (trimmed == null || trimmed.indexOf('%') >= 0 || !InetAddresses.isInetAddress(trimmed)) {
            return null;
        }
        final InetAddress address = InetAddresses.forString(trimmed);
        // An IPv4 address in IPv6, such as ::ffff:10.0.0.1, is the IPv4 one.
        return InetAddresses.isMappedIPv4Address(trimmed)
                ? InetAddresses.getCoercedIPv4Address(address)
                : address;
    }

    private static String trim(final String text) {
        if (text == null) {
            return null;
        }
        final String trimmed = text.strip();
        return trimmed.isEmpty()
                ? null
                : trimmed;
    }

    private static BigDecimal readNumber(final String text) {
        final String trimmed = trim(text);
        if (trimmed == null || !NUMBER.matcher(trimmed).matches()) {
            return null;
        }
        // An exponent so long would make a number that no type holds, and one that is slow to make.
        final Matcher exponent = EXPONENT.matcher(trimmed);
        if (exponent.find() && exponent.group(1).replaceFirst("^0+", "").length() > MAX_EXPONENT_DIGITS) {
            return null;
        }
        try {
            return new BigDecimal(trimmed);
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private static LocalDate date(final Matcher matcher) {
        final int year = Integer.parseInt(matcher.group(1));
        if (year < 1) {
            return null;
        }
        try {
            return LocalDate.of(year, Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)));
        } catch (final DateTimeException e) {
            return null;
        }
    }

    private static LocalDateTime localDateTime(final LocalDate date, final Matcher matcher) {
        final int hour = Integer.parseInt(matcher.group(4));
        final int minute = Integer.parseInt(matcher.group(5));
        final int second = matcher.group(6) == null
                ? 0
                : Integer.parseInt(matcher.group(6));
        final int nano = nanos(matcher.group(7));
        if (hour == HOURS_PER_DAY) {
            // The midnight that ends the day.
            return minute == 0 && second == 0 && nano == 0
                    ? date.plusDays(1).atStartOfDay()
                    : null;
        }
        return LocalDateTime.of(date, LocalTime.of(hour, minute, second, nano));
    }

    // The nanoseconds of the digits of a fraction, cut off past the ninth.
    private static int nanos(final String fraction) {
        if (fraction == null) {
            return 0;
        }
        final String nineDigits = fraction.length() > NANO_DIGITS
                ? fraction.substring(0, NANO_DIGITS)
                : (fraction + "000000000").substring(0, NANO_DIGITS);
        return Integer.parseInt(nineDigits);
    }

    private static ZoneOffset offset(final String offset) {
        if ("Z".equalsIgnoreCase(offset)) {
            return ZoneOffset.UTC;
        }
        final int sign = offset.charAt(0) == '-'
                ? -1
                : 1;
        final String digits = offset.substring(1).replace(":", "");
        final int hours = Integer.parseInt(digits.substring(0, 2));
        final int minutes = digits.length() > 2
                ? Integer.parseInt(digits.substring(2))
                : 0;
        return ZoneOffset.ofHoursMinutes(sign * hours, sign * minutes);
    }

    private static boolean inRange(final Instant instant) {
        return !instant.isBefore(MIN_DATE_TIME) && !instant.isAfter(MAX_DATE_TIME);
    }

    private static boolean isIso(final String text) {
        final String unsigned = text.startsWith("-") || text.startsWith("+")
                ? text.substring(1)
                : text;
        return unsigned.toUpperCase(Locale.ROOT).startsWith("P");
    }

    private static Duration durationParts(final String sign, final String text) {
        final Matcher part = DURATION_PART.matcher(text);
        BigInteger nanos = BigInteger.ZERO;
        while (part.find()) {
            final BigInteger unit = BigInteger.valueOf(unitNanos(part.group(3)));
            nanos = nanos.add(new BigInteger(part.group(1)).multiply(unit));
            if (part.group(2) != null) {
                // The fraction's nanoseconds, cut off towards zero.
                final BigDecimal fraction = new BigDecimal("0." + part.group(2));
                nanos = nanos.add(fraction.multiply(new BigDecimal(unit)).toBigInteger());
            }
        }
        return duration("-".equals(sign)
                ? nanos.negate()
                : nanos);
    }

    /// Gets the length of a unit of a duration, the one table of them that the readers of durations share.
    ///
    /// @param unit The unit: `ns`, `us`, `ms`, `s`, `m`, `h`, or `d` or `w`, which are 24 hours and 7 of those days.
    /// @return The length of the unit in nanoseconds.
    /// @throws IllegalArgumentException If it isn't a unit of a duration.
    public static long unitNanos(final String unit) {
        return switch (unit) {
            case "ns" -> 1L;
            case "us" -> 1_000L;
            case "ms" -> 1_000_000L;
            case "s" -> NANOS_PER_SECOND;
            case "m" -> SECONDS_PER_MINUTE * NANOS_PER_SECOND;
            case "h" -> MINUTES_PER_HOUR * SECONDS_PER_MINUTE * NANOS_PER_SECOND;
            case "d" -> HOURS_PER_DAY * MINUTES_PER_HOUR * SECONDS_PER_MINUTE * NANOS_PER_SECOND;
            case "w" -> DAYS_PER_WEEK * HOURS_PER_DAY * MINUTES_PER_HOUR * SECONDS_PER_MINUTE * NANOS_PER_SECOND;
            default -> throw new IllegalArgumentException("Unknown unit '" + unit + "'");
        };
    }

    private static Duration clock(final Matcher matcher) {
        final long days = matcher.group(2) == null
                ? 0
                : Long.parseLong(matcher.group(2));
        final int hours = Integer.parseInt(matcher.group(3));
        final int minutes = Integer.parseInt(matcher.group(4));
        final int seconds = matcher.group(5) == null
                ? 0
                : Integer.parseInt(matcher.group(5));
        if (hours >= HOURS_PER_DAY || minutes >= MINUTES_PER_HOUR || seconds >= SECONDS_PER_MINUTE) {
            return null;
        }
        final Duration duration = Duration.ofDays(days)
                .plusHours(hours)
                .plusMinutes(minutes)
                .plusSeconds(seconds)
                .plusNanos(nanos(matcher.group(6)));
        return "-".equals(matcher.group(1))
                ? duration.negated()
                : duration;
    }

    private static Duration duration(final BigInteger nanos) {
        final BigInteger[] secondsAndNanos = nanos.divideAndRemainder(BigInteger.valueOf(NANOS_PER_SECOND));
        return Duration.ofSeconds(secondsAndNanos[0].longValueExact(), secondsAndNanos[1].longValueExact());
    }

    private static Period periodParts(final String sign, final String text) {
        final Matcher part = PERIOD_PART.matcher(text);
        long months = 0;
        long days = 0;
        while (part.find()) {
            final long amount = Long.parseLong(part.group(1));
            switch (part.group(2)) {
                case "d" -> days = Math.addExact(days, amount);
                case "w" -> days = Math.addExact(days, Math.multiplyExact(amount, DAYS_PER_WEEK));
                case "M", "mon" -> months = Math.addExact(months, amount);
                case "y" -> months = Math.addExact(months, Math.multiplyExact(amount, MONTHS_PER_YEAR));
                default -> throw new IllegalArgumentException("Unknown unit '" + part.group(2) + "'");
            }
        }
        final Period period = Period.of(0, Math.toIntExact(months), Math.toIntExact(days));
        return "-".equals(sign)
                ? period.negated()
                : period;
    }
}
