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
import stroom.query.language.types.TextReading;
import stroom.util.shared.time.SimpleDuration;
import stroom.util.shared.time.TimeUnit;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Period;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The one reader of the literals of a duration, such as `1h30m`, and of a period, such as `P1M`, as "Writing values"
/// in `stroom-query-language/docs/types-and-comparisons.md` has them, so that the same text means the same thing in
/// an expression, in a `window` clause and in the `within` clause of a join. It also says what to write in place of
/// a word that has the shape of a literal and is refused, such as `1M`, `1.5h` and `PT1H`, and writes the literals.
///
/// A literal is what [TextReader] reads as text, but for two things: `_` can be between two digits, and a number
/// can't start with a zero and another digit.
public final class TimeLiteral {

    private static final Pattern PART = Pattern.compile("(\\d[\\d_]*)(?:\\.(\\d[\\d_]*))?([A-Za-z]+)");
    private static final Pattern LEADING_ZERO = Pattern.compile("(?<![\\d.])0+(?=\\d)");
    private static final Pattern SIGNED_PERIOD_PART = Pattern.compile("\\d+[YMWD]");
    private static final Pattern ISO_TIME_PART = Pattern.compile("[Tt].*");
    private static final Pattern SIZE_PERIOD = Pattern.compile("P(\\d+)([YMWD])");
    private static final Pattern SIZE_DURATION = Pattern.compile("(\\d+)(ns|us|ms|s|m|h|d|w)");
    private static final Pattern SIZE_PERIOD_PARTS = Pattern.compile("P(?:\\d+[YMWD])+");
    private static final Pattern SIZE_DURATION_UNITS = Pattern.compile("(?:\\d+(?:ns|us|ms|s|m|h|d|w))+");
    private static final String MONTHS = "mon";
    private static final long NANOS_PER_MICRO = TextReader.unitNanos("us");

    private TimeLiteral() {
    }

    /// Reads the literal of a duration, such as `90m`, `1h30m` and `1_000ms`.
    ///
    /// @param literal The literal, which is whole numbers and units in lower case.
    /// @return The duration.
    /// @throws DateTimeException If its units are not the largest first and each once, or it is out of range. The
    ///                           message is fit to show the query's author.
    public static Duration readDuration(final String literal) {
        Objects.requireNonNull(literal, "Literal is null");
        final TextReading<Duration> reading = TextReader.duration(literal.replace("_", ""));
        if (reading.value() == null) {
            throw new DateTimeException(Objects.requireNonNullElse(reading.reason(),
                    "'" + literal + "' is not a duration"));
        }
        return reading.value();
    }

    /// Reads the literal of a period, such as `P1D`, `P3M` and `P1Y2M3D`.
    ///
    /// @param literal The literal, which is `P` and whole numbers with parts in upper case.
    /// @return The period, in months and days.
    /// @throws DateTimeException If its parts are not in the order `Y`, `M`, `W`, `D` and each once, or it is out
    ///                           of range. The message is fit to show the query's author.
    public static Period readPeriod(final String literal) {
        Objects.requireNonNull(literal, "Literal is null");
        final TextReading<Period> reading = TextReader.period(literal.replace("_", ""));
        if (reading.value() == null) {
            throw new DateTimeException(Objects.requireNonNullElse(reading.reason(),
                    "'" + literal + "' is not a period"));
        }
        return reading.value();
    }

    /// Says why a word with the shape of a duration is refused, and what to write: one with a fraction, a unit in
    /// upper case, an old unit of months or years, or a number that starts with a zero, such as `1.5h`, `1H`, `1M`,
    /// `3mon`, `1y` and `007s`.
    ///
    /// @param text The word.
    /// @return The message, which is fit to show the query's author.
    public static String refuseDuration(final String text) {
        final Matcher part = PART.matcher(text);
        final StringBuilder lower = new StringBuilder();
        final StringBuilder period = new StringBuilder("P");
        final StringBuilder duration = new StringBuilder();
        boolean isPeriod = true;
        boolean hasPeriodPart = false;
        boolean hasFraction = false;
        boolean hasUpper = false;
        BigDecimal nanos = BigDecimal.ZERO;
        boolean exact = true;
        while (part.find()) {
            final String number = part.group(1).replace("_", "");
            final String fraction = part.group(2) == null
                    ? null
                    : part.group(2).replace("_", "");
            final String unit = part.group(3);
            hasFraction |= fraction != null;
            final String periodPart = periodPart(unit);
            final String lowerUnit = unit.toLowerCase(Locale.ROOT);
            hasPeriodPart |= periodPart != null;
            if (periodPart != null && fraction == null) {
                period.append(new BigInteger(number)).append(periodPart);
            } else {
                isPeriod = false;
                duration.append(new BigInteger(number)).append(lowerUnit);
            }
            hasUpper |= !unit.equals(lowerUnit);
            lower.append(new BigInteger(number)).append(lowerUnit);
            try {
                nanos = nanos.add(new BigDecimal(fraction == null
                        ? number
                        : number + "." + fraction).multiply(BigDecimal.valueOf(TextReader.unitNanos(lowerUnit))));
            } catch (final IllegalArgumentException e) {
                exact = false;
            }
        }
        if (isPeriod) {
            return periodHint(text, period.toString());
        } else if (hasPeriodPart && !hasFraction) {
            // The lower case of a month is a minute, which may be what is meant.
            if (text.contains("M")) {
                return "'" + text + "' is refused, as M is the month of a period, and a minute is m. Write " + lower
                       + " for minutes, or " + duration + " + " + period + " for months";
            }
            return "'" + text + "' is refused, as it has units of a duration and a month or a year, which are of a "
                   + "period. Write them apart, as in " + duration + " + " + period;
        }
        final String written = !hasPeriodPart && exact && nanos.stripTrailingZeros().scale() <= 0
                ? written(nanos.toBigIntegerExact())
                : null;
        if (hasFraction) {
            return "'" + text + "' has a fraction, and the number of each unit of a duration is whole"
                   + (written == null
                    ? ""
                    : ". Write " + written);
        } else if (hasUpper) {
            return "'" + text + "' has a unit in upper case, and the units of a duration are in lower case. Write "
                   + (written == null
                    ? lower
                    : written);
        } else if (LEADING_ZERO.matcher(text).find()) {
            return "A number can't start with 0 and another digit, as in '" + text + "'"
                   + (written == null
                    ? ""
                    : ". Write " + written);
        }
        return "'" + text + "' is not a duration, whose units are w, d, h, m, s, ms, us and ns";
    }

    // The part of a period that an old unit of the calendar is: M, or mon in any case, for a month, and y or Y
    // for a year.
    private static String periodPart(final String unit) {
        if (MONTHS.equalsIgnoreCase(unit)) {
            return "M";
        }
        return switch (unit) {
            case "M" -> "M";
            case "y", "Y" -> "Y";
            default -> null;
        };
    }

    private static String periodHint(final String text, final String period) {
        if (text.endsWith("M")) {
            return "'" + text + "' is refused, as M is the month of a period, which is written " + period
                   + ". A minute is m, as in " + text.toLowerCase(Locale.ROOT);
        } else if (text.toLowerCase(Locale.ROOT).endsWith(MONTHS)) {
            return "'" + text + "' is refused, as a month is of a period, which is written " + period;
        }
        return "'" + text + "' is refused, as a duration has no unit for a year. A period has, and is written "
               + period;
    }

    private static String written(final BigInteger nanos) {
        try {
            final BigInteger[] secondsAndNanos = nanos.divideAndRemainder(
                    BigInteger.valueOf(TextReader.unitNanos("s")));
            return formatCompound(Duration.ofSeconds(secondsAndNanos[0].longValueExact(),
                    secondsAndNanos[1].longValueExact()));
        } catch (final ArithmeticException e) {
            return null;
        }
    }

    /// Says why a word with the shape of ISO 8601 that is not the literal of a period is refused, and what to
    /// write: the time form, a time part, lower case, or a number that starts with a zero, such as `PT1H`, `P1DT2H`,
    /// `p1d` and `P01D`.
    ///
    /// @param text The word.
    /// @return The message, which is fit to show the query's author.
    public static String refusePeriod(final String text) {
        final String upper = text.toUpperCase(Locale.ROOT);
        final boolean hasTime = upper.indexOf('T') >= 0;
        if (upper.startsWith("PT")) {
            final Duration duration = TextReader.readDuration(upper);
            return "'" + text + "' is refused, as ISO 8601 is not a literal of a duration"
                   + (duration == null
                    ? ". Write its hours, minutes and seconds in the short form, as in 1h30m"
                    : ". Write " + formatCompound(duration))
                   + ". As text it is read: parseDuration('" + upper + "')";
        } else if (hasTime) {
            final String datePart = ISO_TIME_PART.matcher(upper).replaceFirst("");
            final Duration timePart = TextReader.readDuration("P" + upper.substring(upper.indexOf('T')));
            return "'" + text + "' is refused, as a period has no time part. Add each to the date or the datetime"
                   + (timePart == null
                    ? ", as in Time + P1D + 2h"
                    : ", as in Time + " + datePart + " + " + formatCompound(timePart));
        }
        final Period period = TextReader.readPeriod(upper);
        if (period == null) {
            return "'" + text + "' is not a period, which is P and whole numbers with the parts Y, M, W and D, in "
                   + "that order, as in P1Y2M3D";
        } else if (!text.equals(upper)) {
            return "'" + text + "' is refused, as a period is written in upper case. Write "
                   + LEADING_ZERO.matcher(upper).replaceAll("")
                   + ". A field with this name is written ${" + text + "}";
        }
        return "A number can't start with 0 and another digit, as in '" + text + "'. Write "
               + LEADING_ZERO.matcher(text).replaceAll("");
    }

    /// Whether a word is a part of a period that is written with no `P`, such as the `3D` of `P1M-3D`.
    ///
    /// @param word The word that comes straight after a period and a sign.
    /// @return True if it is a whole number and one of `Y`, `M`, `W` and `D` in upper case.
    public static boolean isPeriodPart(final String word) {
        return SIGNED_PERIOD_PART.matcher(word).matches();
    }

    /// Says why a period with a sign inside it is refused, and what to write, as for `P1M-3D`.
    ///
    /// @param period The literal of a period, such as `P1M`.
    /// @param sign   The sign that comes straight after it, `-` or `+`.
    /// @param next   The word that comes straight after the sign, such as `3D`.
    /// @return The message, which is fit to show the query's author.
    public static String refuseSignInside(final String period, final String sign, final String next) {
        final String both = period + sign + next;
        return "'" + both + "' is refused, as a literal of a period has no sign inside it. Write " + period + " "
               + sign + " P" + next + ", or its years, months and days, as in period(0, 1, -3)";
    }

    /// Reads the size, the advance or the offset of a `window`, or the size of a join's `within`. Until windows
    /// count by the rules of rounding, a size is a period of one part, `P1D`, `P2W`, `P1M` or `P1Y`, which is counted
    /// by its unit of the calendar, or a duration of one unit of hours or less, such as `1h` or `30m`. A duration of
    /// days or weeks, `1d` or `1w`, is refused, with the period to write, so that nothing keeps the meaning of a
    /// local day under a spelling that is 24 hours.
    ///
    /// @param text The text of the size.
    /// @return The number and its unit.
    /// @throws DateTimeException If the text is not such a size. The message is fit to show the query's author.
    public static SimpleDuration parseSize(final String text) {
        Objects.requireNonNull(text, "Text is null");
        final String trimmed = text.trim().replace("_", "");
        try {
            final Matcher period = SIZE_PERIOD.matcher(trimmed);
            if (period.matches()) {
                final TimeUnit timeUnit = switch (period.group(2)) {
                    case "Y" -> TimeUnit.YEARS;
                    case "M" -> TimeUnit.MONTHS;
                    case "W" -> TimeUnit.WEEKS;
                    default -> TimeUnit.DAYS;
                };
                return new SimpleDuration(Long.parseLong(period.group(1)), timeUnit);
            }
            final Matcher duration = SIZE_DURATION.matcher(trimmed);
            if (duration.matches()) {
                final long amount = Long.parseLong(duration.group(1));
                return switch (duration.group(2)) {
                    case "d" -> throw new DateTimeException("'" + trimmed + "' is a duration of days, which a "
                                                            + "size can't yet be. Write the period P" + amount
                                                            + "D, for days of the calendar");
                    case "w" -> throw new DateTimeException("'" + trimmed + "' is a duration of weeks, which a "
                                                            + "size can't yet be. Write the period P" + amount
                                                            + "W, for weeks of the calendar");
                    case "h" -> new SimpleDuration(amount, TimeUnit.HOURS);
                    case "m" -> new SimpleDuration(amount, TimeUnit.MINUTES);
                    case "s" -> new SimpleDuration(amount, TimeUnit.SECONDS);
                    case "ms" -> new SimpleDuration(amount, TimeUnit.MILLISECONDS);
                    case "us" -> new SimpleDuration(Math.multiplyExact(amount, NANOS_PER_MICRO),
                            TimeUnit.NANOSECONDS);
                    default -> new SimpleDuration(amount, TimeUnit.NANOSECONDS);
                };
            }
        } catch (final NumberFormatException | ArithmeticException e) {
            throw new DateTimeException("The number in '" + text + "' is too large", e);
        }
        if (SIZE_PERIOD_PARTS.matcher(trimmed).matches()) {
            throw new DateTimeException("'" + trimmed + "' has more than one part, which a size can't yet have. "
                                        + "Write a period of one part, such as P1D, P1W, P1M or P1Y");
        } else if (SIZE_DURATION_UNITS.matcher(trimmed).matches()) {
            throw new DateTimeException("'" + trimmed + "' has more than one unit, which a size can't yet have. "
                                        + "Write a duration of one unit, such as 90m");
        }
        throw new DateTimeException("'" + text + "' is not a period, such as P1D, or a duration of hours or less, "
                                    + "such as 1h or 30m");
    }

    /// Writes the size of a window or a `within` as [#parseSize(String)] reads it.
    ///
    /// @param size The number and its unit.
    /// @return The text, such as `P1D` or `30m`.
    public static String formatSize(final SimpleDuration size) {
        return switch (size.getTimeUnit()) {
            case YEARS -> "P" + size.getTime() + "Y";
            case MONTHS -> "P" + size.getTime() + "M";
            case WEEKS -> "P" + size.getTime() + "W";
            case DAYS -> "P" + size.getTime() + "D";
            case HOURS, MINUTES, SECONDS, MILLISECONDS, NANOSECONDS -> size.getTime() + size.getTimeUnit()
                    .getShortForm();
        };
    }

    /// Gets the period of a size that is one.
    ///
    /// @param size The size of a window or a `within`, as [#parseSize(String)] gives it.
    /// @return The period.
    /// @throws DateTimeException If the size is not in days, weeks, months or years, or is too long. The message is
    ///                           fit to show the query's author.
    public static Period toPeriod(final SimpleDuration size) {
        try {
            final int amount = Math.toIntExact(size.getTime());
            return switch (size.getTimeUnit()) {
                case DAYS -> Period.ofDays(amount);
                case WEEKS -> Period.ofWeeks(amount);
                case MONTHS -> Period.ofMonths(amount);
                case YEARS -> Period.ofYears(amount);
                case NANOSECONDS, MILLISECONDS, SECONDS, MINUTES, HOURS -> throw new DateTimeException(
                        "'" + formatSize(size) + "' is not a period");
            };
        } catch (final ArithmeticException e) {
            throw new DateTimeException("'" + formatSize(size) + "' is too long", e);
        }
    }

    /// Tells whether a size is an amount of calendar time, so is a period and not a duration.
    ///
    /// @param size The size of a window or a `within`.
    /// @return True if the size is in days, weeks, months or years.
    public static boolean isPeriod(final SimpleDuration size) {
        return switch (size.getTimeUnit()) {
            case DAYS, WEEKS, MONTHS, YEARS -> true;
            case NANOSECONDS, MILLISECONDS, SECONDS, MINUTES, HOURS -> false;
        };
    }

    /// Gets the exact length of a size, with a day as 24 hours and a week as 7 of those days.
    ///
    /// @param size The size of a window or a `within`.
    /// @return The length, to the nanosecond.
    /// @throws DateTimeException If the size has no exact length, because it is in months or years, or is too
    ///                           long. The message is fit to show the query's author.
    public static Duration toExactDuration(final SimpleDuration size) {
        final long time = size.getTime();
        try {
            return switch (size.getTimeUnit()) {
                case NANOSECONDS -> Duration.ofNanos(time);
                case MILLISECONDS -> Duration.ofMillis(time);
                case SECONDS -> Duration.ofSeconds(time);
                case MINUTES -> Duration.ofMinutes(time);
                case HOURS -> Duration.ofHours(time);
                case DAYS -> Duration.ofDays(time);
                case WEEKS -> Duration.ofDays(Math.multiplyExact(time, 7L));
                case MONTHS, YEARS -> throw new DateTimeException("'" + formatSize(size) + "' can't be used as a "
                                                                  + "duration, as months and years vary in "
                                                                  + "length");
            };
        } catch (final ArithmeticException e) {
            throw new DateTimeException("'" + formatSize(size) + "' is too long", e);
        }
    }

    /// Writes a period as its literal, with whole years taken out of its months, and no weeks.
    ///
    /// @param period The period.
    /// @return The literal, such as `P3M`, `P1Y2M3D` or, with its sign, which is an operator, `-P1M`, or `null` if
    ///         the months and the days of the period differ in sign, as no literal has a sign inside it.
    public static String formatPeriod(final Period period) {
        final long months = period.toTotalMonths();
        final long days = period.getDays();
        return months < 0 && days > 0 || months > 0 && days < 0
                ? null
                : TextReader.formatPeriod(period);
    }

    /// Writes a period as StroomQL that makes it: its literal, or `period(0, months, days)` for one whose months and
    /// days differ in sign, which has no literal.
    ///
    /// @param period The period.
    /// @return The StroomQL, such as `P1Y2M3D`, `-P1M` or `period(0, 1, -3)`.
    public static String formatPeriodExpression(final Period period) {
        final String literal = formatPeriod(period);
        return literal != null
                ? literal
                : "period(0, " + period.toTotalMonths() + ", " + period.getDays() + ")";
    }

    /// Writes a length exactly, in the short form that a literal of a duration has, with each unit from days down
    /// to nanoseconds that it needs.
    ///
    /// @param duration The length, to the nanosecond.
    /// @return The length, such as `1d2h30m`, `-12h` or `1ms500us`. A length of nothing is `0s`.
    public static String formatCompound(final Duration duration) {
        return TextReader.formatDuration(duration);
    }

    /// Writes a length as a clock, in the way of Kusto: days and a point only if there are any, then hours, minutes
    /// and seconds of two digits, then a fraction of a second only if there is one, of 3, 6 or 9 digits as it needs,
    /// as a datetime is shown, where Kusto's has 7.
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
            final int nanosPerMicro = (int) NANOS_PER_MICRO;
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
}
