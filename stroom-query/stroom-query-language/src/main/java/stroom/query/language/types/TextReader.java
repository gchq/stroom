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
import java.time.Month;
import java.time.Period;
import java.time.Year;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The one reader of text for each type, as "Reading text" in `stroom-query-language/docs/types-and-comparisons.md`
/// has it. Casts and data sources that have text read it with these.
///
/// Text is trimmed first, and blank text is null. Text that can't be read, or whose value is out of range, is bad
/// text. The readers of a date, a datetime, a duration and a period give the reason, as a [TextReading], and the
/// methods named `read…` give null for bad text. None throws for what the text holds.
public final class TextReader {

    /// The longest that a decimal can be, in digits, and the most of them that can be after the point.
    public static final int DECIMAL_DIGITS = 38;

    /// The earliest datetime, at the start of year 1.
    public static final Instant MIN_DATE_TIME = Instant.parse("0001-01-01T00:00:00Z");
    /// The latest datetime, at the end of year 9999.
    public static final Instant MAX_DATE_TIME = Instant.parse("9999-12-31T23:59:59.999999999Z");
    /// The longest duration, which is whole seconds in 64 bits and the nanoseconds of a second beside them, about
    /// 292 billion years. A duration is as long either way, so the shortest is this negated.
    public static final Duration MAX_DURATION = Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L);
    /// What a message says of a duration that is out of range.
    public static final String DURATION_RANGE = "a duration is at most about 292 billion years either way";

    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");
    // The longest exponent that is read, past which no long, double or decimal is anything but zero or too large.
    private static final int MAX_EXPONENT_DIGITS = 4;
    private static final Pattern EXPONENT = Pattern.compile("[eE][+-]?(\\d+)$");
    private static final int MAX_LONG_DIGITS = 19;

    private static final Pattern DATE = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})");
    private static final String OFFSET = "[Zz]|[+-]\\d{2}(?::?\\d{2}(?::?\\d{2})?)?";
    private static final Pattern DATE_TIME = Pattern.compile(
            "(\\d{4})-(\\d{2})-(\\d{2})"
            + "[Tt ](\\d{2}):(\\d{2})(?::(\\d{2})(?:\\.(\\d+))?)?"
            + "(" + OFFSET + ")?"
            + "(?:\\[([^\\]]*)])?");
    private static final Pattern ZONE_OFFSET = Pattern.compile("(?:UTC|GMT|UT)?(" + OFFSET + ")");
    // The basic form, week dates, ordinal dates and an hour alone, which are read only with a pattern.
    private static final Pattern BASIC_DATE_TIME = Pattern.compile(
            "\\d{8}(?:[Tt]\\d{2,6}(?:[.,]\\d+)?(?:[Zz]|[+-]\\d{2,4})?)?"
            + "|\\d{4}-?[Ww]\\d{2}(?:-?\\d)?.*"
            + "|\\d{4}-?\\d{3}(?:[Tt].*)?"
            + "|[Tt]\\d{2}.*"
            + "|\\d{4}-\\d{2}-\\d{2}[Tt]\\d{2}");
    private static final int NANO_DIGITS = 9;
    private static final int DATE_LENGTH = 10;
    private static final int MAX_OFFSET_HOURS = 18;
    private static final int LEAP_SECOND = 60;

    // The units of a duration, the largest first, as the short form has them.
    private static final List<String> DURATION_UNITS = List.of("w", "d", "h", "m", "s", "ms", "us", "ns");
    private static final Pattern SHORT_DURATION = Pattern.compile("([+-])?((?:\\d+(?:ns|us|ms|s|m|h|d|w))+)");
    private static final Pattern SHORT_DURATION_PART = Pattern.compile("(\\d+)(ns|us|ms|s|m|h|d|w)");
    private static final Pattern ISO_DURATION = Pattern.compile(
            "([+-])?PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)(?:\\.(\\d{1,9}))?S)?");
    private static final Pattern ISO_PERIOD = Pattern.compile(
            "([+-])?P(?:([+-]?\\d+)Y)?(?:([+-]?\\d+)M)?(?:([+-]?\\d+)W)?(?:([+-]?\\d+)D)?");
    // Text with the shape of ISO 8601, with a date part, a time part or both, in any case.
    private static final Pattern ISO_SHAPE = Pattern.compile("[+-]?[Pp][-+\\d.,YyMmWwDdTtHhSs]*");
    private static final Pattern ANY_SHORT = Pattern.compile("[+-]?\\s*(?:\\d+(?:[.,]\\d+)?\\s*[A-Za-z]+\\s*)+");
    private static final Pattern CLOCK = Pattern.compile(
            "[+-]?(?:\\d+\\.)?\\d{1,2}:\\d{2}(?::\\d{2}(?:[.,]\\d+)?)?");
    private static final Pattern PLAIN_NUMBER = Pattern.compile(
            "[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");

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
    /// @return The date, or `null` if the text is blank or is bad text.
    /// @see #date(String)
    public static LocalDate readDate(final String text) {
        return date(text).value();
    }

    /// Reads a date: `YYYY-MM-DD` only. Text with a time, a sign, the year 0000, a year and a month alone, and a day
    /// that the calendar doesn't have are bad text.
    ///
    /// @param text The text.
    /// @return The date, nothing for blank text, or the reason that the text is bad.
    public static TextReading<LocalDate> date(final String text) {
        final String trimmed = trim(text);
        if (trimmed == null) {
            return TextReading.blank();
        }
        final Matcher matcher = DATE.matcher(trimmed);
        if (matcher.matches()) {
            return localDate(trimmed, matcher);
        } else if (DATE_TIME.matcher(trimmed).matches()) {
            return TextReading.bad("'" + trimmed + "' has a time, so is not a date. A date is written as "
                                   + trimmed.substring(0, DATE_LENGTH));
        }
        return TextReading.bad("'" + trimmed + "' is not a date, which is written as 2024-07-01");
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
    /// @return The datetime, or `null` if the text is blank or is bad text.
    /// @see #dateTime(String, Supplier)
    public static Instant readDateTime(final String text) {
        return readDateTime(text, ZoneOffset.UTC);
    }

    /// Reads a datetime, in a time zone if the text has no offset.
    ///
    /// @param text The text.
    /// @param zone The time zone of text that has no offset.
    /// @return The datetime, or `null` if the text is blank or is bad text.
    /// @see #dateTime(String, Supplier)
    public static Instant readDateTime(final String text, final ZoneId zone) {
        return readDateTime(text, () -> zone);
    }

    /// Reads a datetime, asking for the time zone only if the text has no offset and no zone of its own, so that
    /// text with one can be read whatever the time zone is.
    ///
    /// @param text The text.
    /// @param zone Gets the time zone of text that has no offset.
    /// @return The datetime, or `null` if the text is blank or is bad text, or the time zone can't be got.
    /// @see #dateTime(String, Supplier)
    public static Instant readDateTime(final String text, final Supplier<ZoneId> zone) {
        try {
            return dateTime(text, zone).value();
        } catch (final DateTimeException e) {
            return null;
        }
    }

    /// Reads a datetime, or the text of a date as the start of that day, which is how constant text that is compared
    /// with a field of datetimes is read.
    ///
    /// @param text The text.
    /// @param zone Gets the time zone of text that has no offset.
    /// @return The datetime, nothing for blank text, or the reason that the text is bad.
    /// @throws DateTimeException If the time zone is needed and can't be got.
    public static TextReading<Instant> dateTimeOrStartOfDay(final String text, final Supplier<ZoneId> zone) {
        final String trimmed = trim(text);
        if (trimmed != null && DATE.matcher(trimmed).matches()) {
            final TextReading<LocalDate> date = date(trimmed);
            if (date.isBad()) {
                return TextReading.bad(date.reason());
            }
            return inRange(trimmed, ClockReading.of(date.value().atStartOfDay(), zone.get()).instant(), null);
        }
        return dateTime(text, zone);
    }

    /// Reads a datetime in the one form of ISO 8601 that is read: `YYYY-MM-DD`, then `T` or one space, then
    /// `hh:mm[:ss[.f]]`, then an offset and a zone in brackets if it has them, as
    /// `2024-07-01T09:30:00.250+01:00[Europe/Paris]`. The fraction is of 1 to 9 digits. An offset is `Z`, or a sign
    /// with hours, with hours and minutes, or with hours, minutes and seconds, with or without colons. A second of 60
    /// is second 0 of the next minute. Text with no offset and no zone is the reading of a clock, which
    /// [ClockReading] makes an instant.
    ///
    /// Date-only text, an hour of 24, a fraction of more than 9 digits, a comma, a day that the calendar doesn't
    /// have, an offset that its zone doesn't have at that time and the other forms of ISO 8601 are bad text.
    ///
    /// @param text The text.
    /// @param zone Gets the time zone of text that has no offset and no zone of its own.
    /// @return The datetime, nothing for blank text, or the reason that the text is bad. A reading of a clock that
    ///         is skipped or happens twice has a note that says so.
    /// @throws DateTimeException If the time zone is needed and can't be got.
    public static TextReading<Instant> dateTime(final String text, final Supplier<ZoneId> zone) {
        final String trimmed = trim(text);
        if (trimmed == null) {
            return TextReading.blank();
        }
        final Matcher matcher = DATE_TIME.matcher(trimmed);
        if (!matcher.matches()) {
            return TextReading.bad(notDateTime(trimmed));
        }
        final TextReading<LocalDate> date = localDate(trimmed, matcher);
        if (date.isBad()) {
            return TextReading.bad(date.reason());
        }
        final TextReading<LocalDateTime> local = localDateTime(trimmed, date.value(), matcher);
        if (local.isBad()) {
            return TextReading.bad(local.reason());
        }
        final String offsetText = matcher.group(8);
        final String zoneText = matcher.group(9);
        final ZoneOffset offset = offsetText == null
                ? null
                : offset(offsetText);
        if (offsetText != null && offset == null) {
            return TextReading.bad("'" + trimmed + "' has an offset that there isn't. An offset is at most 18 "
                                   + "hours");
        }
        final ZoneId ownZone = zoneText == null
                ? null
                : dataZone(zoneText);
        if (zoneText != null && ownZone == null) {
            return TextReading.bad("'" + trimmed + "' names the time zone '" + zoneText + "', which isn't one");
        }
        if (offset != null) {
            final Instant instant = local.value().toInstant(offset);
            if (ownZone != null && !ownZone.getRules().getOffset(instant).equals(offset)) {
                return TextReading.bad("'" + trimmed + "' has the offset " + offsetText + ", which " + zoneText
                                       + " doesn't have at that time");
            }
            return inRange(trimmed, instant, null);
        }
        final ClockReading reading = ClockReading.of(local.value(), ownZone != null
                ? ownZone
                : zone.get());
        return inRange(trimmed, reading.instant(), reading.hint());
    }

    /// Reads a duration.
    ///
    /// @param text The text.
    /// @return The duration, or `null` if the text is blank or is bad text.
    /// @see #duration(String)
    public static Duration readDuration(final String text) {
        return duration(text).value();
    }

    /// Reads a duration: the short form, as a literal is written, `1h30m`, with whole numbers and the units `w`,
    /// `d`, `h`, `m`, `s`, `ms`, `us` and `ns` in lower case, the largest first and each once, or the time form of
    /// ISO 8601 in upper case, `PT1H30M`, whose seconds alone can have a fraction, of 1 to 9 digits. Each can have
    /// one `-` or `+` before it. A day is 24 hours and a week 7 of them. Zeros before a number are read.
    ///
    /// @param text The text.
    /// @return The duration, nothing for blank text, or the reason that the text is bad, as it is if it is longer
    ///         than about 292 billion years.
    public static TextReading<Duration> duration(final String text) {
        final String trimmed = trim(text);
        if (trimmed == null) {
            return TextReading.blank();
        }
        try {
            final Matcher shortForm = SHORT_DURATION.matcher(trimmed);
            if (shortForm.matches()) {
                return shortDuration(trimmed, shortForm);
            }
            final Matcher iso = ISO_DURATION.matcher(trimmed);
            if (iso.matches() && (iso.group(2) != null || iso.group(3) != null || iso.group(4) != null)) {
                final BigInteger nanos = new BigInteger(group(iso, 2)).multiply(BigInteger.valueOf(unitNanos("h")))
                        .add(new BigInteger(group(iso, 3)).multiply(BigInteger.valueOf(unitNanos("m"))))
                        .add(new BigInteger(group(iso, 4)).multiply(BigInteger.valueOf(NANOS_PER_SECOND)))
                        .add(BigInteger.valueOf(nanos(iso.group(5))));
                return durationInRange(trimmed, signed(iso.group(1), nanos));
            }
            return TextReading.bad(notDuration(trimmed));
        } catch (final ArithmeticException | NumberFormatException e) {
            return TextReading.bad(tooLong(trimmed));
        }
    }

    /// Reads a period.
    ///
    /// @param text The text.
    /// @return The period, in months and days, or `null` if the text is blank or is bad text.
    /// @see #period(String)
    public static Period readPeriod(final String text) {
        return period(text).value();
    }

    /// Reads a period: the date form of ISO 8601 in upper case, as a literal is written, `P1Y2M3D` and `P2W`, with
    /// a sign before it, `-P1M`, or in the mixed form, with a sign on any part, `P1M-3D`, but never both. The parts
    /// are added, with a year as 12 months and a week as 7 days. Zeros before a number are read.
    ///
    /// @param text The text.
    /// @return The period, in months and days, nothing for blank text, or the reason that the text is bad, as it is
    ///         if it has more months or days than a period holds.
    public static TextReading<Period> period(final String text) {
        final String trimmed = trim(text);
        if (trimmed == null) {
            return TextReading.blank();
        }
        final Matcher iso = ISO_PERIOD.matcher(trimmed);
        if (!iso.matches() || trimmed.endsWith("P")) {
            return TextReading.bad(notPeriod(trimmed));
        }
        final boolean signInside = trimmed.indexOf('-', 1) > 0 || trimmed.indexOf('+', 1) > 0;
        if (iso.group(1) != null && signInside) {
            return TextReading.bad("'" + trimmed + "' has a sign before it and a sign inside it, which could mean two "
                                   + "things. Write the sign of each part, as in P1M-3D, or one sign before it");
        }
        try {
            final long months = Math.addExact(
                    Math.multiplyExact(Long.parseLong(group(iso, 2)), MONTHS_PER_YEAR),
                    Long.parseLong(group(iso, 3)));
            final long days = Math.addExact(
                    Math.multiplyExact(Long.parseLong(group(iso, 4)), DAYS_PER_WEEK),
                    Long.parseLong(group(iso, 5)));
            final Period period = Period.of(0, Math.toIntExact(months), Math.toIntExact(days));
            return TextReading.of("-".equals(iso.group(1))
                    ? Period.of(0, Math.negateExact(period.getMonths()), Math.negateExact(period.getDays()))
                    : period);
        } catch (final ArithmeticException | NumberFormatException e) {
            return TextReading.bad("'" + trimmed + "' has more months or days than a period holds");
        }
    }

    /// Writes a duration in the short form, from days down, with no weeks, as `1h30m`, `1d2h30m` and `7d`, and with
    /// a `-` before a negative one. It is the form that a literal of a duration is written in, and that
    /// [#duration(String)] reads.
    ///
    /// @param duration The duration.
    /// @return The short form. A duration of nothing is `0s`.
    public static String formatDuration(final Duration duration) {
        final BigInteger nanos = BigInteger.valueOf(duration.getSeconds())
                .multiply(BigInteger.valueOf(NANOS_PER_SECOND))
                .add(BigInteger.valueOf(duration.getNano()));
        return shortForm(nanos);
    }

    /// Writes a period in the date form of ISO 8601, with whole years taken out of its months, and no weeks, as
    /// `P1Y2M3D` and `P14D`, and with a `-` before a negative one. A period of mixed signs is in the mixed form,
    /// `P1M-3D`, which [#period(String)] reads and a literal can't be.
    ///
    /// @param period The period.
    /// @return The text. A period of nothing is `P0D`.
    public static String formatPeriod(final Period period) {
        final long months = period.toTotalMonths();
        final long days = period.getDays();
        if (months == 0 && days == 0) {
            return "P0D";
        }
        final boolean mixed = months < 0 && days > 0 || months > 0 && days < 0;
        final boolean negative = !mixed && (months < 0 || days < 0);
        final StringBuilder sb = new StringBuilder();
        if (negative) {
            sb.append('-');
        }
        sb.append('P');
        final long shownMonths = negative
                ? -months
                : months;
        final long shownDays = negative
                ? -days
                : days;
        if (shownMonths / MONTHS_PER_YEAR != 0) {
            sb.append(shownMonths / MONTHS_PER_YEAR).append('Y');
        }
        if (shownMonths % MONTHS_PER_YEAR != 0) {
            sb.append(shownMonths % MONTHS_PER_YEAR).append('M');
        }
        if (shownDays != 0) {
            sb.append(shownDays).append('D');
        }
        return sb.toString();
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

    private static TextReading<LocalDate> localDate(final String text, final Matcher matcher) {
        final int year = Integer.parseInt(matcher.group(1));
        final int month = Integer.parseInt(matcher.group(2));
        final int day = Integer.parseInt(matcher.group(3));
        final String written = matcher.group(1) + "-" + matcher.group(2) + "-" + matcher.group(3);
        if (year < 1) {
            return TextReading.bad("'" + text + "' is in the year 0000, which is not a year. Years are from 0001 to "
                                   + "9999");
        } else if (month < 1 || month > MONTHS_PER_YEAR) {
            return TextReading.bad("'" + text + "' has the month " + matcher.group(2) + ", which is not a month");
        }
        final int daysInMonth = Month.of(month).length(Year.isLeap(year));
        if (day < 1 || day > daysInMonth) {
            return TextReading.bad("'" + written + "' is not a day that the calendar has, as that month has "
                                   + daysInMonth + " days");
        }
        return TextReading.of(LocalDate.of(year, month, day));
    }

    private static TextReading<LocalDateTime> localDateTime(final String text,
                                                            final LocalDate date,
                                                            final Matcher matcher) {
        final int hour = Integer.parseInt(matcher.group(4));
        final int minute = Integer.parseInt(matcher.group(5));
        final int second = matcher.group(6) == null
                ? 0
                : Integer.parseInt(matcher.group(6));
        final String fraction = matcher.group(7);
        if (hour == HOURS_PER_DAY) {
            return TextReading.bad("'" + text + "' has an hour of 24, which is not read. Write the next day's 00:00, "
                                   + "as " + date.plusDays(1) + "T00:00");
        } else if (hour > HOURS_PER_DAY || minute >= MINUTES_PER_HOUR || second > LEAP_SECOND) {
            return TextReading.bad("'" + text + "' has a time that the clock doesn't have");
        } else if (fraction != null && fraction.length() > NANO_DIGITS) {
            return TextReading.bad("'" + text + "' has more than 9 digits of a fraction of a second");
        }
        // A second of 60 is second 0 of the next minute, with its fraction kept, as leap seconds aren't counted.
        final LocalDateTime local = second == LEAP_SECOND
                ? LocalDateTime.of(date, LocalTime.of(hour, minute, second - 1, nanos(fraction))).plusSeconds(1)
                : LocalDateTime.of(date, LocalTime.of(hour, minute, second, nanos(fraction)));
        return TextReading.of(local);
    }

    // Says why text that hasn't the form of a datetime isn't one.
    private static String notDateTime(final String text) {
        if (DATE.matcher(text).matches()) {
            return "'" + text + "' is a date with no time, so is not a datetime. The start of that day is "
                   + "startOfDay(date('" + text + "'))";
        } else if (text.indexOf(',') >= 0 && DATE_TIME.matcher(text.replace(',', '.')).matches()) {
            return "'" + text + "' has a comma in its fraction of a second. Write a point";
        } else if (DATE_TIME.matcher(text.replaceFirst(" {2,}", " ")).matches()) {
            return "'" + text + "' has more than one space between its date and its time";
        } else if (BASIC_DATE_TIME.matcher(text).matches()) {
            return "'" + text + "' is in a form of ISO 8601 that is not read. The form that is read is as "
                   + "2024-07-01T09:30:00Z, and any other is read with a pattern";
        }
        return "'" + text + "' is not a datetime, which is written as 2024-07-01T09:30:00Z, with its date, a T, "
               + "its hours and minutes, and its seconds and offset if it has them";
    }

    // The nanoseconds of the digits of a fraction of a second, of which there are at most 9.
    private static int nanos(final String fraction) {
        return fraction == null
                ? 0
                : Integer.parseInt((fraction + "000000000").substring(0, NANO_DIGITS));
    }

    // An offset, or null if it is more than 18 hours or has minutes or seconds that there aren't. A zero offset with
    // a minus sign is UTC.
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
                ? Integer.parseInt(digits.substring(2, 4))
                : 0;
        final int seconds = digits.length() > 4
                ? Integer.parseInt(digits.substring(4, 6))
                : 0;
        if (hours > MAX_OFFSET_HOURS
            || minutes >= MINUTES_PER_HOUR
            || seconds >= SECONDS_PER_MINUTE
            || hours == MAX_OFFSET_HOURS && (minutes != 0 || seconds != 0)) {
            return null;
        }
        return ZoneOffset.ofHoursMinutesSeconds(sign * hours, sign * minutes, sign * seconds);
    }

    /// Reads a time zone that is data, as one written in brackets after a datetime, read by `{zone}` in a pattern or
    /// held in a field. Data can't be corrected, so it is read more widely than a zone that the author of a query
    /// writes, which [ZoneReader#written(String)] reads: it is an id of the tz database, spelled exactly, `Z`, or an
    /// offset in any form that the reader of datetimes takes, alone or after `UTC`, `GMT` or `UT`.
    ///
    /// @param zone The text of the zone, with no white space around it.
    /// @return The zone, or `null` if the text is none of them.
    public static ZoneId dataZone(final String zone) {
        if ("Z".equals(zone)) {
            return ZoneOffset.UTC;
        }
        final Matcher offset = ZONE_OFFSET.matcher(zone);
        if (offset.matches()) {
            return offset(offset.group(1));
        }
        return ZoneId.getAvailableZoneIds().contains(zone)
                ? ZoneId.of(zone)
                : null;
    }

    // The range is tested on the instant in UTC, after the offset is applied.
    private static TextReading<Instant> inRange(final String text, final Instant instant, final String note) {
        return instant.isBefore(MIN_DATE_TIME) || instant.isAfter(MAX_DATE_TIME)
                ? TextReading.bad("'" + text + "' is not in the years 1 to 9999, in UTC")
                : TextReading.of(instant, note);
    }

    private static String group(final Matcher matcher, final int group) {
        return matcher.group(group) == null
                ? "0"
                : matcher.group(group);
    }

    private static TextReading<Duration> shortDuration(final String text, final Matcher shortForm) {
        final Matcher part = SHORT_DURATION_PART.matcher(shortForm.group(2));
        BigInteger nanos = BigInteger.ZERO;
        int lastUnit = -1;
        boolean inOrder = true;
        while (part.find()) {
            final int unit = DURATION_UNITS.indexOf(part.group(2));
            inOrder &= unit > lastUnit;
            lastUnit = unit;
            nanos = nanos.add(new BigInteger(part.group(1)).multiply(BigInteger.valueOf(unitNanos(part.group(2)))));
        }
        if (!inOrder) {
            return TextReading.bad("The units of '" + text + "' are not with the largest first and each once. Write "
                                   + shortForm(signed(shortForm.group(1), nanos)));
        }
        return durationInRange(text, signed(shortForm.group(1), nanos));
    }

    private static BigInteger signed(final String sign, final BigInteger nanos) {
        return "-".equals(sign)
                ? nanos.negate()
                : nanos;
    }

    private static TextReading<Duration> durationInRange(final String text, final BigInteger nanos) {
        final BigInteger[] secondsAndNanos = nanos.divideAndRemainder(BigInteger.valueOf(NANOS_PER_SECOND));
        if (secondsAndNanos[0].bitLength() >= Long.SIZE) {
            return TextReading.bad(tooLong(text));
        }
        final Duration duration = Duration.ofSeconds(secondsAndNanos[0].longValueExact(),
                secondsAndNanos[1].longValueExact());
        return isDurationInRange(duration)
                ? TextReading.of(duration)
                : TextReading.bad(tooLong(text));
    }

    /// Tells whether a duration is one that the language has: no longer than [#MAX_DURATION] either way, so that
    /// every duration can be negated.
    ///
    /// @param duration A duration.
    /// @return False only for the one duration of `java.time` that is a nanosecond longer than the longest negated.
    public static boolean isDurationInRange(final Duration duration) {
        return duration.getSeconds() != Long.MIN_VALUE || duration.getNano() != 0;
    }

    private static String tooLong(final String text) {
        return "'" + text + "' is out of range, as " + DURATION_RANGE;
    }

    // The short form of a number of nanoseconds, from days down.
    private static String shortForm(final BigInteger nanos) {
        if (nanos.signum() == 0) {
            return "0s";
        }
        final StringBuilder sb = new StringBuilder();
        if (nanos.signum() < 0) {
            sb.append('-');
        }
        BigInteger remainder = nanos.abs();
        for (final String unit : DURATION_UNITS.subList(1, DURATION_UNITS.size())) {
            final BigInteger[] quotientAndRemainder = remainder.divideAndRemainder(
                    BigInteger.valueOf(unitNanos(unit)));
            if (quotientAndRemainder[0].signum() != 0) {
                sb.append(quotientAndRemainder[0]).append(unit);
            }
            remainder = quotientAndRemainder[1];
        }
        return sb.toString();
    }

    // Says why text that hasn't the form of a duration isn't one.
    private static String notDuration(final String text) {
        if (PLAIN_NUMBER.matcher(text).matches()) {
            return "'" + text + "' is a number with no unit, so is not a duration. Write its unit, as in " + text
                   + "ms";
        } else if (CLOCK.matcher(text).matches()) {
            return "'" + text + "' is a clock, which is not read as a duration. Write it as hours, minutes and "
                   + "seconds, as in 1h30m";
        } else if (ISO_SHAPE.matcher(text).matches()) {
            return notIsoDuration(text);
        } else if (ANY_SHORT.matcher(text).matches()) {
            return notShortDuration(text);
        }
        return "'" + text + "' is not a duration, which is written as 1h30m or PT1H30M";
    }

    private static String notIsoDuration(final String text) {
        final String unsigned = text.startsWith("-") || text.startsWith("+")
                ? text.substring(1)
                : text;
        if (!text.equals(text.toUpperCase(Locale.ROOT))) {
            return "'" + text + "' is ISO 8601 in lower case, which is not read. Write it in upper case, as "
                   + text.toUpperCase(Locale.ROOT);
        } else if (text.indexOf(',') >= 0) {
            return "'" + text + "' has a comma. A fraction of a second is after a point, as in PT0.5S";
        } else if (unsigned.length() > 1 && unsigned.charAt(1) != 'T') {
            return "'" + text + "' has a date part, so is a period and not a duration. A duration of 24 hours is "
                   + "PT24H or 1d, and a period is read by parsePeriod()";
        } else if (unsigned.indexOf('-') >= 0 || unsigned.indexOf('+') >= 0) {
            return "'" + text + "' has a sign inside it. Write one sign before it, as in -PT1H";
        }
        return "'" + text + "' is not a duration in the time form of ISO 8601, which has hours, minutes and "
               + "seconds in that order, as PT1H30M, and a fraction of up to 9 digits only of its seconds";
    }

    private static String notShortDuration(final String text) {
        if (text.chars().anyMatch(Character::isWhitespace)) {
            return "'" + text + "' has a space in it. A duration is written with none, as in 1h30m";
        } else if (text.indexOf('.') >= 0 || text.indexOf(',') >= 0) {
            return "'" + text + "' has a fraction. The number of each unit is whole, as in 1h30m for an hour and a "
                   + "half";
        } else if (SHORT_DURATION.matcher(text.toLowerCase(Locale.ROOT)).matches()) {
            return "'" + text + "' has a unit in upper case. The units of a duration are in lower case: w, d, h, "
                   + "m, s, ms, us and ns";
        }
        return "'" + text + "' has a unit that a duration doesn't have. Its units are w, d, h, m, s, ms, us and "
               + "ns, and months and years are of a period, as P1M";
    }

    // Says why text that hasn't the form of a period isn't one.
    private static String notPeriod(final String text) {
        if (ANY_SHORT.matcher(text).matches()) {
            return "'" + text + "' is in the short form, which is of a duration and is read by parseDuration(). A "
                   + "period is written in ISO 8601, as P1D, P1M or P1Y2M3D";
        } else if (!ISO_SHAPE.matcher(text).matches()) {
            return "'" + text + "' is not a period, which is written in ISO 8601, as P1Y2M3D";
        } else if (!text.equals(text.toUpperCase(Locale.ROOT))) {
            return "'" + text + "' is ISO 8601 in lower case, which is not read. Write it in upper case, as "
                   + text.toUpperCase(Locale.ROOT);
        } else if (text.indexOf('T') >= 0) {
            return "'" + text + "' has a time part, so is not a period. A period has years, months, weeks and "
                   + "days, and hours, minutes and seconds are a duration, which parseDuration() reads";
        } else if (text.indexOf('.') >= 0 || text.indexOf(',') >= 0) {
            return "'" + text + "' has a fraction. The number of each part of a period is whole";
        }
        return "'" + text + "' is not a period, whose parts are Y, M, W and D, in that order and each once, as "
               + "P1Y2M3D";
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
}
