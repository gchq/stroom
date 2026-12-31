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

import stroom.query.language.token.TimeLiteral;
import stroom.query.language.types.ClockReading;
import stroom.query.language.types.TextReader;

import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneOffsetTransition;
import java.util.function.LongFunction;
import java.util.regex.Pattern;

/// The one engine that counts the multiples of a size, to the nanosecond, as "Rounding" in
/// `stroom-query-language/docs/types-and-comparisons.md` has it.
///
/// A size that is a duration knows no calendar and no time zone, so its multiples are counted on the timeline, from
/// Monday 1970-01-05T00:00Z. A size that is a period follows the calendar, so its multiples are counted on the
/// local calendar of a time zone: days and weeks from Monday 5 January 1970, and months and years from January
/// 1970. An origin is the value that multiples are counted from instead.
///
/// On the local calendar each multiple is one instant, which [ClockReading#multiple] decides: one that the clocks
/// skip is the moment of the change, and one that happens twice is the earlier.
final class TimeRounder {

    /// The Monday that the multiples of a duration are counted from on the timeline.
    static final Instant MONDAY = Instant.parse("1970-01-05T00:00:00Z");

    // The Monday that days and weeks of the calendar are counted from.
    private static final LocalDate FIRST_MONDAY = LocalDate.of(1970, 1, 5);
    private static final Pattern NUMBER_PATTERN =
            Pattern.compile("[+-]?(?:\\d++(?:\\.\\d*+)?|\\.\\d++)(?:[eE][+-]?\\d{1,3})?");
    private static final BigInteger NANOS_PER_SECOND = BigInteger.valueOf(1_000_000_000L);
    private static final long NANOS_PER_DAY = Duration.ofDays(1).toNanos();
    private static final BigInteger TWO = BigInteger.valueOf(2);

    private TimeRounder() {
        // Static methods only.
    }

    /// Checks a size that is a duration, which is more than zero. There is no smallest size.
    ///
    /// @param size The size.
    /// @throws IllegalArgumentException If it is zero or negative. The message is fit to show the query's author.
    static void checkSize(final Duration size) {
        if (size.isZero() || size.isNegative()) {
            throw new IllegalArgumentException("Can't round to " + TimeLiteral.formatCompound(size)
                                               + " - a size must be more than zero");
        }
    }

    /// Checks a size that is a period, which has exactly one of its months and its days not zero, and positive.
    ///
    /// @param size The size.
    /// @throws IllegalArgumentException If it is not such a period. The message is fit to show the query's author.
    static void checkSize(final Period size) {
        final long months = size.toTotalMonths();
        final int days = size.getDays();
        if (months < 0 || days < 0 || (months == 0 && days == 0)) {
            throw new IllegalArgumentException("Can't round to " + TimeLiteral.formatPeriod(size)
                                               + " - a size must be more than zero");
        } else if (months > 0 && days > 0) {
            throw new IllegalArgumentException("Can't round to " + TimeLiteral.formatPeriod(size)
                                               + " - a size that is a period has months or days, and not both, "
                                               + "as P1M or P1D");
        }
    }

    /// Checks the size and the start of buckets on the local clock.
    ///
    /// @param name  The name of the function, for the message.
    /// @param size  The size, which is a positive duration that divides 24 hours.
    /// @param start The start, which is from `0s` up to, and not including, `24h`.
    /// @throws IllegalArgumentException If either is outside its limits. The message is fit to show the query's
    ///                                  author.
    static void checkClock(final String name, final Duration size, final Duration start) {
        if (size.isZero() || size.isNegative() || size.compareTo(Duration.ofDays(1)) > 0
            || NANOS_PER_DAY % size.toNanos() != 0) {
            throw new IllegalArgumentException("The size of '" + name + "' is a positive duration that divides 24 "
                                               + "hours, as 15m, 90m or 8h, which "
                                               + TimeLiteral.formatCompound(size) + " is not. Real time is counted "
                                               + "by floor(x, size)");
        } else if (start.isNegative() || start.compareTo(Duration.ofDays(1)) >= 0) {
            throw new IllegalArgumentException("The start of '" + name + "' is a duration from 0s up to, and not "
                                               + "including, 24h, which " + TimeLiteral.formatCompound(start)
                                               + " is not");
        }
    }

    /// Tells whether text is a plain number, with no unit.
    ///
    /// @param text The text.
    /// @return True if it is.
    static boolean isNumber(final String text) {
        return NUMBER_PATTERN.matcher(text).matches();
    }

    /// Moves a datetime onto a multiple of a duration, counted on the timeline.
    ///
    /// @param mode   Which multiple to move it to.
    /// @param value  The datetime.
    /// @param size   The size, which is more than zero.
    /// @param origin The instant that multiples are counted from, or `null` for [#MONDAY].
    /// @return The multiple.
    /// @throws IllegalArgumentException If the size is not more than zero.
    /// @throws ArithmeticException      If the multiple is beyond any instant.
    static Instant onTimeline(final Mode mode, final Instant value, final Duration size, final Instant origin) {
        checkSize(size);
        final Instant start = origin == null
                ? MONDAY
                : origin;
        final BigInteger rounded = round(mode, toNanos(Duration.between(start, value)), toNanos(size));
        final BigInteger[] secondsAndNanos = rounded.divideAndRemainder(NANOS_PER_SECOND);
        try {
            return start.plusSeconds(secondsAndNanos[0].longValueExact()).plusNanos(secondsAndNanos[1].longValue());
        } catch (final DateTimeException | ArithmeticException e) {
            // The multiple of a huge size is beyond any instant, which is said as it is for arithmetic.
            throw new ArithmeticException(DateArithmetic.DATETIME_OUT_OF_RANGE);
        }
    }

    /// Moves a duration onto a multiple of a duration.
    ///
    /// @param mode   Which multiple to move it to: the floor is towards minus infinity.
    /// @param value  The duration.
    /// @param size   The size, which is more than zero.
    /// @param origin The duration that multiples are counted from, or `null` for zero.
    /// @return The multiple.
    /// @throws IllegalArgumentException If the size is not more than zero.
    /// @throws ArithmeticException      If the multiple is out of the range of a duration.
    static Duration ofDuration(final Mode mode, final Duration value, final Duration size, final Duration origin) {
        checkSize(size);
        final BigInteger start = origin == null
                ? BigInteger.ZERO
                : toNanos(origin);
        final BigInteger rounded = round(mode, toNanos(value).subtract(start), toNanos(size)).add(start);
        final BigInteger[] secondsAndNanos = rounded.divideAndRemainder(NANOS_PER_SECOND);
        if (secondsAndNanos[0].bitLength() > Long.SIZE - 1) {
            throw new ArithmeticException(ValDuration.OUT_OF_RANGE);
        }
        final Duration result = Duration.ofSeconds(secondsAndNanos[0].longValue(), secondsAndNanos[1].longValue());
        if (!TextReader.isDurationInRange(result)) {
            throw new ArithmeticException(ValDuration.OUT_OF_RANGE);
        }
        return result;
    }

    /// Moves a datetime onto a multiple of a period, counted on the local calendar of a time zone. Each multiple is
    /// the origin with a whole number of the size added, clamped on its own, and is one instant.
    ///
    /// @param mode   Which multiple to move it to. The nearest is by real time.
    /// @param value  The datetime.
    /// @param size   The size, which has months or days, and not both.
    /// @param origin The reading of the local clock that multiples are counted from, or `null` for midnight on
    ///               Monday 5 January 1970 for days, and on 1 January 1970 for months.
    /// @param zone   The time zone of the calendar.
    /// @return The multiple.
    /// @throws IllegalArgumentException If the size is not one.
    static Instant onCalendar(final Mode mode,
                              final Instant value,
                              final Period size,
                              final LocalDateTime origin,
                              final ZoneId zone) {
        checkSize(size);
        final long months = size.toTotalMonths();
        final int days = size.getDays();
        final LocalDateTime start = origin != null
                ? origin
                : defaultOrigin(months).atStartOfDay();
        final LongFunction<Instant> multiples = months > 0
                ? units -> ClockReading.multiple(start.plusMonths(Math.multiplyExact(units, months)), zone)
                : units -> ClockReading.multiple(start.plusDays(Math.multiplyExact(units, (long) days)), zone);
        final LocalDateTime local = LocalDateTime.ofInstant(value, zone);
        long units = months > 0
                ? Math.floorDiv(ChronoUnit.MONTHS.between(start, local), months)
                : Math.floorDiv(ChronoUnit.DAYS.between(start, local), (long) days);
        // The count can be a unit out before the origin, where a month is too short for the day of the origin, and
        // where the clocks change.
        while (multiples.apply(units).isAfter(value)) {
            units--;
        }
        // Two multiples are one instant where the clocks skip all of the time between them.
        while (!multiples.apply(units + 1).isAfter(value)) {
            units++;
        }
        final Instant floor = multiples.apply(units);
        if (mode == Mode.FLOOR || floor.equals(value)) {
            return floor;
        }
        final Instant ceiling = multiples.apply(units + 1);
        if (mode == Mode.CEILING) {
            return ceiling;
        }
        // The nearer by real time, and up at a tie.
        return Duration.between(floor, value).compareTo(Duration.between(value, ceiling)) < 0
                ? floor
                : ceiling;
    }

    /// Moves a date onto a multiple of a period, counted on its own days, with no time zone.
    ///
    /// @param mode   Which multiple to move it to. The nearest is by days.
    /// @param value  The date.
    /// @param size   The size, which has months or days, and not both.
    /// @param origin The date that multiples are counted from, or `null` for Monday 5 January 1970 for days, and
    ///               1 January 1970 for months.
    /// @return The multiple.
    /// @throws IllegalArgumentException If the size is not one.
    static LocalDate onCalendar(final Mode mode, final LocalDate value, final Period size, final LocalDate origin) {
        checkSize(size);
        final long months = size.toTotalMonths();
        final int days = size.getDays();
        final LocalDate start = origin != null
                ? origin
                : defaultOrigin(months);
        final LongFunction<LocalDate> multiples = months > 0
                ? units -> start.plusMonths(Math.multiplyExact(units, months))
                : units -> start.plusDays(Math.multiplyExact(units, (long) days));
        long units = months > 0
                ? Math.floorDiv(ChronoUnit.MONTHS.between(start, value), months)
                : Math.floorDiv(ChronoUnit.DAYS.between(start, value), (long) days);
        while (multiples.apply(units).isAfter(value)) {
            units--;
        }
        while (!multiples.apply(units + 1).isAfter(value)) {
            units++;
        }
        final LocalDate floor = multiples.apply(units);
        if (mode == Mode.FLOOR || floor.equals(value)) {
            return floor;
        }
        final LocalDate ceiling = multiples.apply(units + 1);
        if (mode == Mode.CEILING) {
            return ceiling;
        }
        return ChronoUnit.DAYS.between(floor, value) < ChronoUnit.DAYS.between(value, ceiling)
                ? floor
                : ceiling;
    }

    /// Moves a datetime onto a boundary that is counted by readings of the local clock: the start and every reading
    /// that is a whole number of the size from it, the same on every day. Each boundary is one instant.
    ///
    /// @param mode  [Mode#FLOOR] for the last boundary at or before the datetime, or [Mode#CEILING] for the first
    ///              at or after it.
    /// @param name  The name of the function, for a message.
    /// @param value The datetime.
    /// @param size  The size, which is a positive duration that divides 24 hours.
    /// @param start The first boundary of a day, from `0s` up to, and not including, `24h`.
    /// @param zone  The time zone of the clock.
    /// @return The boundary.
    /// @throws IllegalArgumentException If the size or the start is outside its limits.
    static Instant onClock(final Mode mode,
                           final String name,
                           final Instant value,
                           final Duration size,
                           final Duration start,
                           final ZoneId zone) {
        checkClock(name, size, start);
        final long sizeNanos = size.toNanos();
        final long startNanos = start.toNanos();
        final LocalDateTime local = LocalDateTime.ofInstant(value, zone);
        // In the second pass of readings that happen twice, every boundary among them was in the first pass, so the
        // last boundary at or before the value is the last of those, and the first at or after it is the first
        // after the readings that repeat.
        final ZoneOffsetTransition previous = zone.getRules().previousTransition(value.plusNanos(1));
        final boolean secondPass = previous != null
                                   && previous.isOverlap()
                                   && local.isBefore(previous.getDateTimeBefore());
        final LocalDateTime floorFrom = secondPass
                ? previous.getDateTimeBefore().minusNanos(1)
                : local;
        final Instant floor = ClockReading.multiple(clockFloor(floorFrom, sizeNanos, startNanos), zone);
        // A boundary that the clocks skip is the moment of the change, so a value can be on a boundary when its
        // own reading is not one.
        if (mode == Mode.FLOOR || floor.equals(value)) {
            return floor;
        }
        final LocalDateTime from = secondPass
                ? previous.getDateTimeBefore()
                : local;
        final LocalDateTime localFloor = clockFloor(from, sizeNanos, startNanos);
        return ClockReading.multiple(localFloor.equals(from)
                ? localFloor
                : localFloor.plusNanos(sizeNanos), zone);
    }

    // The last boundary of the local clock at or before a reading of it.
    private static LocalDateTime clockFloor(final LocalDateTime local, final long sizeNanos, final long startNanos) {
        final long sinceStart = local.toLocalTime().toNanoOfDay() - startNanos;
        // Before the start of its day, a reading is past a boundary of the day before, as the size divides a day.
        return local.minusNanos(Math.floorMod(sinceStart, sizeNanos));
    }

    private static LocalDate defaultOrigin(final long months) {
        return months > 0
                ? LocalDate.EPOCH
                : FIRST_MONDAY;
    }

    // The multiple of a size that a count of nanoseconds is moved to. A tie goes up, towards plus infinity.
    private static BigInteger round(final Mode mode, final BigInteger nanos, final BigInteger size) {
        // The remainder is never negative.
        final BigInteger remainder = nanos.mod(size);
        final BigInteger floor = nanos.subtract(remainder);
        if (remainder.signum() == 0 || mode == Mode.FLOOR) {
            return floor;
        } else if (mode == Mode.CEILING) {
            return floor.add(size);
        }
        return remainder.multiply(TWO).compareTo(size) < 0
                ? floor
                : floor.add(size);
    }

    private static BigInteger toNanos(final Duration duration) {
        return BigInteger.valueOf(duration.getSeconds()).multiply(NANOS_PER_SECOND)
                .add(BigInteger.valueOf(duration.getNano()));
    }


    // --------------------------------------------------------------------------------


    /// Which multiple a value is moved to.
    enum Mode {
        /// The multiple at or before the value.
        FLOOR,
        /// The multiple at or after the value.
        CEILING,
        /// The nearest multiple, or the later if two are as near as each other.
        ROUND
    }
}
