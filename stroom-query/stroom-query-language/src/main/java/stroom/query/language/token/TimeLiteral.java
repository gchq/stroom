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

package stroom.query.language.token;

import stroom.query.language.types.TextReader;
import stroom.util.shared.time.SimpleDuration;
import stroom.util.shared.time.TimeUnit;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The one reader of time literals such as `30m` and `1M`, so that the same text means the same thing
/// in an expression, in a `where` term or time range, in a `window` clause and in the `within` clause of
/// a join.
///
/// Unit letters are case-sensitive: `m` is a minute and `M` or `mon` is a month. `us` is a microsecond. An exact unit,
/// from a nanosecond to an hour, can have a fraction, as in `1.5h`, which is held in the largest unit that it is a
/// whole number of, as `90m`.
public final class TimeLiteral {

    /// A regular expression for one literal, with no capturing groups. The digits are possessive, as a
    /// unit never starts with a digit, which saves backtracking into a long run of digits with no unit.
    public static final String REGEX = "\\d++(?:\\.\\d++)?(?:ns|us|ms|s|mon|m|h|d|w|M|y)";

    /// A regular expression for a literal of one or more numbers and units, such as `1d2h`, with no
    /// capturing groups.
    public static final String COMPOUND_REGEX = "(?:" + REGEX + ")+";

    private static final Pattern PART_PATTERN = Pattern.compile("(\\d++(?:\\.\\d++)?)([A-Za-z]++)");
    // Parts with spaces around them but not inside them.
    private static final Pattern SPACED_PATTERN =
            Pattern.compile("\\s*+-?\\s*+(?:\\d++(?:\\.\\d++)?[A-Za-z]++\\s*+)++");
    private static final Pattern WHITESPACE = Pattern.compile("\\s");
    private static final String UNITS_MESSAGE = "Use ns, us, ms, s, m, h, d, w, M or mon (month) or y";
    private static final String MICROSECONDS = "us";
    private static final String MONTHS = "mon";
    private static final BigDecimal NANOS_PER_MICRO = BigDecimal.valueOf(TextReader.unitNanos(MICROSECONDS));
    // The exact units, largest first, that a fraction is held in.
    private static final List<TimeUnit> EXACT_UNITS = List.of(
            TimeUnit.HOURS, TimeUnit.MINUTES, TimeUnit.SECONDS, TimeUnit.MILLISECONDS, TimeUnit.NANOSECONDS);
    private static final long DAYS_PER_WEEK = 7L;

    private TimeLiteral() {
    }

    /// Reads a literal of one number and one unit, such as `30m`.
    ///
    /// @param text The text of the literal.
    /// @return The number and unit.
    /// @throws DateTimeException If the text is not one number and one known unit. The message is fit
    ///                           to show the query's author.
    public static SimpleDuration parse(final String text) {
        final List<SimpleDuration> parts = parseCompound(text);
        if (parts.size() != 1) {
            throw new DateTimeException("'" + text + "' is not one number and one unit, such as 1d");
        }
        return parts.getFirst();
    }

    /// Reads a literal of one or more numbers and units, such as `1d2h`.
    ///
    /// @param text The text of the literal.
    /// @return The numbers and units, in the order they are written.
    /// @throws DateTimeException If any part of the text is not a number and a known unit. The message
    ///                           is fit to show the query's author.
    public static List<SimpleDuration> parseCompound(final String text) {
        Objects.requireNonNull(text, "Text is null");
        final String trimmed = text.trim();
        final List<SimpleDuration> parts = new ArrayList<>();
        final Matcher matcher = PART_PATTERN.matcher(trimmed);
        int end = 0;
        while (matcher.find() && matcher.start() == end) {
            parts.add(createPart(trimmed, matcher.group(1), matcher.group(2)));
            end = matcher.end();
        }
        if (parts.isEmpty() || end != trimmed.length()) {
            throw new DateTimeException("'" + text + "' is not a number and a unit, such as 1d");
        }
        return parts;
    }

    private static SimpleDuration createPart(final String text, final String number, final String unit) {
        final TimeUnit timeUnit = switch (unit) {
            case MICROSECONDS -> TimeUnit.NANOSECONDS;
            case MONTHS -> TimeUnit.MONTHS;
            default -> TimeUnit.fromShortForm(unit);
        };
        if (timeUnit == null) {
            throw new DateTimeException("Unknown unit '" + unit + "' in '" + text + "'. " + UNITS_MESSAGE);
        }
        final BigDecimal amount = MICROSECONDS.equals(unit)
                ? new BigDecimal(number).multiply(NANOS_PER_MICRO)
                : new BigDecimal(number);
        try {
            if (amount.stripTrailingZeros().scale() <= 0) {
                return new SimpleDuration(amount.longValueExact(), timeUnit);
            }
            if (!EXACT_UNITS.contains(timeUnit)) {
                throw new DateTimeException("'" + number + unit + "' in '" + text + "' can't have a fraction, as days, "
                                            + "weeks, months and years follow the calendar");
            }
            final BigDecimal nanos = amount.multiply(BigDecimal.valueOf(exactNanos(timeUnit)));
            if (nanos.stripTrailingZeros().scale() > 0) {
                throw new DateTimeException("'" + number + unit + "' in '" + text + "' has a fraction of a "
                                            + "nanosecond");
            }
            return inLargestUnit(nanos.toBigIntegerExact());
        } catch (final ArithmeticException e) {
            throw new DateTimeException("The number in '" + text + "' is too large", e);
        }
    }

    // A literal as it would be written: one held in nanoseconds, as a microsecond or a fraction is, in the largest
    // unit that is at most it, so that `1.5ms` isn't shown as `1500000ns`.
    private static String written(final SimpleDuration literal) {
        if (!TimeUnit.NANOSECONDS.equals(literal.getTimeUnit())) {
            return literal.toString();
        }
        final BigDecimal nanos = BigDecimal.valueOf(literal.getTime());
        for (final String unit : List.of("ms", MICROSECONDS)) {
            final BigDecimal unitNanos = BigDecimal.valueOf(TextReader.unitNanos(unit));
            if (nanos.abs().compareTo(unitNanos) >= 0) {
                return nanos.divide(unitNanos).stripTrailingZeros().toPlainString() + unit;
            }
        }
        return literal.getTime() + TimeUnit.NANOSECONDS.getShortForm();
    }

    private static SimpleDuration inLargestUnit(final BigInteger nanos) {
        for (final TimeUnit timeUnit : EXACT_UNITS) {
            final BigInteger[] quotientAndRemainder = nanos.divideAndRemainder(
                    BigInteger.valueOf(exactNanos(timeUnit)));
            if (quotientAndRemainder[1].signum() == 0) {
                return new SimpleDuration(quotientAndRemainder[0].longValueExact(), timeUnit);
            }
        }
        throw new IllegalStateException("Every whole number of nanoseconds is one");
    }

    private static long exactNanos(final TimeUnit timeUnit) {
        return TextReader.unitNanos(timeUnit.getShortForm());
    }

    /// Tells whether a literal is an amount of calendar time, so is a period and not a duration.
    ///
    /// @param literal The literal.
    /// @return True if the literal is in days, weeks, months or years.
    public static boolean isPeriod(final SimpleDuration literal) {
        return switch (literal.getTimeUnit()) {
            case DAYS, WEEKS, MONTHS, YEARS -> true;
            case NANOSECONDS, MILLISECONDS, SECONDS, MINUTES, HOURS -> false;
        };
    }

    /// Gets the period that a literal means.
    ///
    /// @param literal The literal.
    /// @return The period.
    /// @throws DateTimeException If the literal is not in days, weeks, months or years, or is too long. The
    ///                           message is fit to show the query's author.
    public static Period toPeriod(final SimpleDuration literal) {
        try {
            final int amount = Math.toIntExact(literal.getTime());
            return switch (literal.getTimeUnit()) {
                case DAYS -> Period.ofDays(amount);
                case WEEKS -> Period.ofWeeks(amount);
                case MONTHS -> Period.ofMonths(amount);
                case YEARS -> Period.ofYears(amount);
                case NANOSECONDS, MILLISECONDS, SECONDS, MINUTES, HOURS -> throw new DateTimeException(
                        "'" + written(literal) + "' is not a period");
            };
        } catch (final ArithmeticException e) {
            throw new DateTimeException("'" + written(literal) + "' is too long", e);
        }
    }

    /// Writes a period as one literal.
    ///
    /// @param period The period.
    /// @return The literal, such as `3M`, or `null` if the period needs more than one unit.
    public static String formatPeriod(final Period period) {
        if (period.getYears() == 0 && period.getMonths() == 0) {
            return period.getDays() + TimeUnit.DAYS.getShortForm();
        } else if (period.getYears() == 0 && period.getDays() == 0) {
            return period.getMonths() + TimeUnit.MONTHS.getShortForm();
        } else if (period.getMonths() == 0 && period.getDays() == 0) {
            return period.getYears() + TimeUnit.YEARS.getShortForm();
        }
        return null;
    }

    /// Writes a length as one literal, in the largest unit up to hours that is exact. Days are not used, as
    /// not every day is 24 hours long.
    ///
    /// @param duration The length, to the nanosecond.
    /// @return The literal, such as `90m` or `1500us`.
    public static String formatExact(final Duration duration) {
        final BigInteger nanos = toNanos(duration);
        if (nanos.signum() == 0) {
            return "0" + TimeUnit.MILLISECONDS.getShortForm();
        }
        for (final String unit : List.of("h", "m", "s", "ms", MICROSECONDS, "ns")) {
            final BigInteger[] quotientAndRemainder = nanos.divideAndRemainder(
                    BigInteger.valueOf(TextReader.unitNanos(unit)));
            if (quotientAndRemainder[1].signum() == 0) {
                return quotientAndRemainder[0] + unit;
            }
        }
        throw new IllegalStateException("Every whole number of nanoseconds is one");
    }

    /// Writes a length exactly, with each unit from days down to nanoseconds that it needs.
    ///
    /// @param duration The length, to the nanosecond.
    /// @return The length, such as `1d2h30m`, `-12h` or `1ms500us`.
    public static String formatCompound(final Duration duration) {
        final BigInteger nanos = toNanos(duration);
        if (nanos.signum() == 0) {
            return "0" + TimeUnit.MILLISECONDS.getShortForm();
        }
        final StringBuilder sb = new StringBuilder();
        if (nanos.signum() < 0) {
            sb.append('-');
        }
        BigInteger remainder = nanos.abs();
        for (final String unit : List.of("d", "h", "m", "s", "ms", MICROSECONDS, "ns")) {
            final BigInteger[] quotientAndRemainder = remainder.divideAndRemainder(
                    BigInteger.valueOf(TextReader.unitNanos(unit)));
            if (quotientAndRemainder[0].signum() != 0) {
                sb.append(quotientAndRemainder[0]).append(unit);
            }
            remainder = quotientAndRemainder[1];
        }
        return sb.toString();
    }

    /// Writes a length as a clock, in the way of Kusto: days and a point only if there are any, then hours, minutes
    /// and seconds of two digits, then a fraction of a second only if there is one, of 3, 6 or 9 digits as it needs,
    /// as a datetime is shown, where Kusto's has 7. [TextReader#readDuration(String)] reads it.
    ///
    /// @param duration The length, to the nanosecond.
    /// @return The length, such as `1.02:30:00`, `02:30:00` or `-00:00:01.500`.
    public static String formatClock(final Duration duration) {
        final BigInteger nanos = toNanos(duration);
        final BigInteger[] secondsAndNanos = nanos.abs().divideAndRemainder(
                BigInteger.valueOf(TextReader.unitNanos("s")));
        final BigInteger[] daysAndSeconds = secondsAndNanos[0].divideAndRemainder(
                BigInteger.valueOf(TextReader.unitNanos("d") / TextReader.unitNanos("s")));
        final int seconds = daysAndSeconds[1].intValueExact();
        final int nano = secondsAndNanos[1].intValueExact();
        final StringBuilder sb = new StringBuilder();
        if (nanos.signum() < 0) {
            sb.append('-');
        }
        if (daysAndSeconds[0].signum() != 0) {
            sb.append(daysAndSeconds[0]).append('.');
        }
        sb.append(String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60));
        if (nano != 0) {
            final int nanosPerMicro = (int) TextReader.unitNanos(MICROSECONDS);
            final int nanosPerMilli = (int) TextReader.unitNanos("ms");
            if (nano % nanosPerMilli == 0) {
                sb.append(String.format(Locale.ROOT, ".%03d", nano / nanosPerMilli));
            } else if (nano % nanosPerMicro == 0) {
                sb.append(String.format(Locale.ROOT, ".%06d", nano / nanosPerMicro));
            } else {
                sb.append(String.format(Locale.ROOT, ".%09d", nano));
            }
        }
        return sb.toString();
    }

    private static BigInteger toNanos(final Duration duration) {
        return BigInteger.valueOf(duration.getSeconds())
                .multiply(BigInteger.valueOf(TextReader.unitNanos("s")))
                .add(BigInteger.valueOf(duration.getNano()));
    }

    /// Reads a length written by [#formatCompound(Duration)], which may also have spaces between its parts.
    ///
    /// @param text The text.
    /// @return The length, to the nanosecond.
    /// @throws DateTimeException If any part of the text has no exact length. The message is fit to show the
    ///                           query's author.
    public static Duration parseCompoundDuration(final String text) {
        if (!SPACED_PATTERN.matcher(text).matches()) {
            throw new DateTimeException("'" + text + "' is not a number and a unit, such as 1d");
        }
        final String compact = WHITESPACE.matcher(text).replaceAll("");
        final boolean negative = compact.startsWith("-");
        Duration total = Duration.ZERO;
        try {
            for (final SimpleDuration part : parseCompound(negative
                    ? compact.substring(1)
                    : compact)) {
                total = total.plus(toExactDuration(part));
            }
        } catch (final ArithmeticException e) {
            throw new DateTimeException("'" + text + "' is too long", e);
        }
        return negative
                ? total.negated()
                : total;
    }

    /// Gets the exact length of a literal, with a day as 24 hours and a week as 7 of those days.
    ///
    /// @param literal The literal.
    /// @return The length, to the nanosecond.
    /// @throws DateTimeException If the literal has no exact length, because it is in months or years, or is too
    ///                           long. The message is fit to show the query's author.
    public static Duration toExactDuration(final SimpleDuration literal) {
        final long time = literal.getTime();
        try {
            return switch (literal.getTimeUnit()) {
                case NANOSECONDS -> Duration.ofNanos(time);
                case MILLISECONDS -> Duration.ofMillis(time);
                case SECONDS -> Duration.ofSeconds(time);
                case MINUTES -> Duration.ofMinutes(time);
                case HOURS -> Duration.ofHours(time);
                case DAYS -> Duration.ofDays(time);
                case WEEKS -> Duration.ofDays(Math.multiplyExact(time, DAYS_PER_WEEK));
                case MONTHS, YEARS -> throw new DateTimeException("'" + written(literal) + "' can't be used as a "
                                                                  + "duration, as months and years vary in "
                                                                  + "length");
            };
        } catch (final ArithmeticException e) {
            throw new DateTimeException("'" + written(literal) + "' is too long", e);
        }
    }
}
