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

import stroom.query.language.types.ClockReading;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Supplier;

/// The arithmetic of dates, datetimes, durations and periods, as "Arithmetic" in
/// `stroom-query-language/docs/types-and-comparisons.md` has it.
///
/// A duration is exact time, so is added to a datetime on the timeline, with no time zone. A period is a step of
/// the calendar, so is added to a datetime on the clock of a time zone, as [#addPeriod] does, and to a date on its
/// own days. A period never stands in for a duration, nor a duration for a period, and a number has no unit, so is
/// never a length of time.
///
/// Each operation returns `null` if it has no rule for the two values, so they are treated as numbers, and
/// throws a [DateTimeException] or an [ArithmeticException], with a message fit to show the query's author,
/// if the values can't be used together.
final class DateArithmetic {

    private static final BigDecimal NANOS_PER_MILLI = BigDecimal.valueOf(1_000_000L);
    private static final BigDecimal NANOS_PER_SECOND = BigDecimal.valueOf(1_000_000_000L);
    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final String MIXED = "Can't mix a duration and a period, as a period follows the calendar and "
                                        + "has no fixed length. Add each to a date or a datetime in turn, as in "
                                        + "Time + P1D + 2h";
    /// Why a total or a function that needs an order can't take a period.
    static final String NO_ORDER = "A period has no order, as it has no fixed length, so has no least and no "
                                   + "greatest. To compare a count of days, use daysBetween()";
    /// What a period that holds too much says.
    static final String DATETIME_OUT_OF_RANGE = "The datetime is out of range, as it is not in the years 1 to 9999";
    static final String PERIOD_OUT_OF_RANGE = "The period is out of range, as a period holds at most 2147483647 "
                                              + "months and as many days";
    // What a date with a duration could mean.
    private static final String DATE_AND_DURATION = ", as a date has no time of day. The next day is Day + P1D, a "
                                                    + "time on that day is atTime(Day, 9h), and time that has "
                                                    + "passed since the start of the day is startOfDay(Day) + 9h";
    // What a date with a datetime could mean.
    private static final String DATE_AND_DATETIME = ". The time since the start of the day is "
                                                    + "Time - startOfDay(Day), which is a duration, and the days "
                                                    + "between them are date(Time) - Day, which is a period";

    private DateArithmetic() {
        // Static methods only.
    }

    /// Adds two values.
    ///
    /// @param left  The first value.
    /// @param right The value to add to it.
    /// @param zone  Gets the time zone on whose clock a period is added to a datetime.
    /// @return The sum, or `null` if there is no rule for the two types.
    static Val add(final Val left, final Val right, final Supplier<ZoneId> zone) {
        if (!isTime(left) && !isTime(right)) {
            return null;
        } else if (!isTime(left) || !isTime(right)) {
            final Val time = isTime(left)
                    ? left
                    : right;
            final Val other = time == left
                    ? right
                    : left;
            if (other.type().isNumber()) {
                throw new DateTimeException("Can't add " + Casts.lowerArticle(time.type()) + " and "
                                            + Casts.lowerArticle(other.type()) + numberAdvice(time, "Add"));
            }
            // Text and the like are left to the calculator, which says that they aren't numbers.
            return null;
        }
        // A duration or a period can be on either side.
        final Val first = isPoint(right) && !isPoint(left)
                ? right
                : left;
        final Val second = first == left
                ? right
                : left;
        if (isPoint(first) && isPoint(second)) {
            throw new DateTimeException("Can't add " + Casts.lowerArticle(first.type()) + " to "
                                        + Casts.lowerArticle(second.type()) + ". The time between two of them is "
                                        + "one less the other, as in End - Start");
        } else if (first instanceof final ValDate date) {
            if (second instanceof final ValPeriod period) {
                return ValDate.create(addPeriod(date.getDate(), period.toPeriod()));
            }
            throw new DateTimeException("Can't add a date and a duration" + DATE_AND_DURATION);
        } else if (first instanceof final ValDateTime dateTime) {
            return second instanceof final ValPeriod period
                    ? ValDateTime.create(addPeriod(dateTime.toInstant(), period.toPeriod(), zone.get()))
                    : ValDateTime.create(addDuration(dateTime.toInstant(), toDuration(second)));
        } else if (first instanceof final ValPeriod period1 && second instanceof final ValPeriod period2) {
            return periodInRange(() -> ValPeriod.create(period1.toPeriod().plus(period2.toPeriod())));
        } else if (isDuration(first) && isDuration(second)) {
            return ValDuration.create(inRange(() -> toDuration(first).plus(toDuration(second))));
        }
        throw new DateTimeException(MIXED);
    }

    /// Moves a datetime by a period on the clock of a time zone, as "Calendar steps" has it: the years and months
    /// are added to the reading of the local clock, where a day that the month doesn't have becomes its last day,
    /// then the days, and the result is made an instant once.
    ///
    /// @param instant The datetime.
    /// @param period  The period, with its signs.
    /// @param zone    The time zone of the clock.
    /// @return The datetime that is the period later.
    /// @throws DateTimeException If the result is beyond any date.
    static Instant addPeriod(final Instant instant, final Period period, final ZoneId zone) {
        final ZonedDateTime before = instant.atZone(zone);
        final LocalDateTime local = before.toLocalDateTime()
                .plusMonths(period.toTotalMonths())
                .plusDays(period.getDays());
        return ClockReading.stepped(local, zone, before.getOffset());
    }

    /// Moves a date by a period on its own days: the years and months are added, where a day that the month
    /// doesn't have becomes its last day, and then the days.
    ///
    /// @param date   The date.
    /// @param period The period, with its signs.
    /// @return The date that is the period later.
    /// @throws DateTimeException If the result is beyond any date.
    static LocalDate addPeriod(final LocalDate date, final Period period) {
        return date.plusMonths(period.toTotalMonths()).plusDays(period.getDays());
    }

    // A datetime that is exactly a duration later. One that is beyond any instant is out of range.
    private static Instant addDuration(final Instant instant, final Duration duration) {
        try {
            return instant.plus(duration);
        } catch (final DateTimeException | ArithmeticException e) {
            throw new ArithmeticException(DATETIME_OUT_OF_RANGE);
        }
    }

    // What to write in place of a number beside a time, as a number has no unit.
    private static String numberAdvice(final Val time, final String verb) {
        final String advice = switch (time.type()) {
            case DATE -> verb + " a period, as in P5D";
            case DATETIME -> verb + " a duration, as in 5s or 5000ms, or a period, as in P5D";
            case PERIOD -> "Write a period, as in P5D";
            default -> "Give it one, as in 5s or 5000ms";
        };
        return ", as a number has no unit. " + advice;
    }

    // A sum or a difference that is too long for a duration is an error, and never wraps.
    private static Duration inRange(final Supplier<Duration> result) {
        try {
            return result.get();
        } catch (final ArithmeticException e) {
            throw new ArithmeticException(ValDuration.OUT_OF_RANGE);
        }
    }

    // A period with more months or days than it holds is an error, and never wraps.
    private static <T> T periodInRange(final Supplier<T> result) {
        try {
            return result.get();
        } catch (final ArithmeticException e) {
            throw new ArithmeticException(PERIOD_OUT_OF_RANGE);
        }
    }

    /// Subtracts one value from another.
    ///
    /// @param left  The value to subtract from.
    /// @param right The value to subtract.
    /// @param zone  Gets the time zone on whose clock a period is taken from a datetime.
    /// @return The difference, or `null` if there is no rule for the two types.
    static Val subtract(final Val left, final Val right, final Supplier<ZoneId> zone) {
        if (!isTime(left) && !isTime(right)) {
            return null;
        } else if (isTime(left) && right.type().isNumber()) {
            throw new DateTimeException("Can't subtract " + Casts.lowerArticle(right.type()) + " from "
                                        + Casts.lowerArticle(left.type()) + numberAdvice(left, "Subtract"));
        } else if (left.type().isNumber() && isTime(right)) {
            throw new DateTimeException("Can't subtract " + Casts.lowerArticle(right.type()) + " from "
                                        + Casts.lowerArticle(left.type()) + ", as a number has no unit");
        } else if (!isTime(left) || !isTime(right)) {
            return null;
        }
        if (isDuration(left) && right instanceof ValDate) {
            // A date less a duration is refused too, so there is nothing to turn round.
            throw new DateTimeException("Can't subtract a date from a duration" + DATE_AND_DURATION);
        } else if (isAmount(left) && isPoint(right)) {
            throw new DateTimeException("Can't subtract " + Casts.lowerArticle(right.type()) + " from "
                                        + Casts.lowerArticle(left.type()) + ". Turn it round, as in "
                                        + (right instanceof ValDate
                    ? "Day - P1D"
                    : isDuration(left)
                            ? "Time - 1h"
                            : "Time - P1D"));
        } else if (left instanceof final ValDate date1 && right instanceof final ValDate date2) {
            // A period of days only, and never of months, so that d1 + (d2 - d1) is always d2.
            return ValPeriod.create(0, 0, Math.toIntExact(
                    ChronoUnit.DAYS.between(date2.getDate(), date1.getDate())));
        } else if (left instanceof final ValDateTime dateTime1 && right instanceof final ValDateTime dateTime2) {
            return ValDuration.create(Duration.between(dateTime2.toInstant(), dateTime1.toInstant()));
        } else if (isPoint(left) && isPoint(right)) {
            throw new DateTimeException("Can't subtract " + Casts.lowerArticle(right.type()) + " from "
                                        + Casts.lowerArticle(left.type()) + DATE_AND_DATETIME);
        } else if (left instanceof final ValDate date) {
            if (right instanceof final ValPeriod period) {
                return ValDate.create(addPeriod(date.getDate(), negated(period)));
            }
            throw new DateTimeException("Can't subtract a duration from a date" + DATE_AND_DURATION);
        } else if (left instanceof final ValDateTime dateTime) {
            return right instanceof final ValPeriod period
                    ? ValDateTime.create(addPeriod(dateTime.toInstant(), negated(period), zone.get()))
                    : ValDateTime.create(addDuration(dateTime.toInstant(), inRange(() -> toDuration(right).negated())));
        } else if (left instanceof final ValPeriod period1 && right instanceof final ValPeriod period2) {
            return periodInRange(() -> ValPeriod.create(period1.toPeriod().minus(period2.toPeriod())));
        } else if (isDuration(left) && isDuration(right)) {
            return ValDuration.create(inRange(() -> toDuration(left).minus(toDuration(right))));
        }
        throw new DateTimeException(MIXED);
    }

    // Taking a period away negates each of its parts and adds.
    private static Period negated(final ValPeriod period) {
        return periodInRange(() -> period.toPeriod().negated());
    }

    /// Multiplies two values.
    ///
    /// @param left  The first value.
    /// @param right The value to multiply it by.
    /// @return The product, or `null` if there is no rule for the two types.
    static Val multiply(final Val left, final Val right) {
        if (!isTime(left) && !isTime(right)) {
            return null;
        } else if (isPoint(left) || isPoint(right)) {
            throw new DateTimeException("Can't multiply " + Casts.lowerArticle((isPoint(left)
                    ? left
                    : right).type()));
        } else if (isAmount(left) && isAmount(right)) {
            throw new DateTimeException("Can't multiply " + Casts.lowerArticle(left.type()) + " by "
                                        + Casts.lowerArticle(right.type())
                                        + ". A duration or a period is multiplied by a number, as in 2 * 1h");
        }
        // The duration or the period can be on either side.
        final Val amount = isAmount(left)
                ? left
                : right;
        final Val number = amount == left
                ? right
                : left;
        if (!number.type().isNumber()) {
            return null;
        }
        return amount instanceof final ValPeriod period
                ? multiply(period, number)
                : ValDuration.create(ofNanos(toNanos(toDuration(amount)).multiply(toDecimal(number))));
    }

    private static Val multiply(final ValPeriod period, final Val number) {
        final BigDecimal value = toDecimal(number);
        if (value.stripTrailingZeros().scale() > 0) {
            throw new DateTimeException("A period is multiplied by a whole number only, which " + number
                                        + " is not");
        }
        final int count;
        try {
            count = value.intValueExact();
        } catch (final ArithmeticException e) {
            throw new ArithmeticException(PERIOD_OUT_OF_RANGE);
        }
        return periodInRange(() -> ValPeriod.create(period.toPeriod().multipliedBy(count)));
    }

    /// Divides one value by another.
    ///
    /// @param left  The value to divide.
    /// @param right The value to divide it by.
    /// @return The result, or `null` if there is no rule for the two types.
    static Val divide(final Val left, final Val right) {
        if (!isTime(left) && !isTime(right)) {
            return null;
        } else if (isPoint(left) || isPoint(right)) {
            final Val point = isPoint(left)
                    ? left
                    : right;
            throw new DateTimeException("Can't divide " + (point == left
                    ? ""
                    : "by ") + Casts.lowerArticle(point.type())
                                        + (point instanceof ValDateTime
                    ? ". Its time since 1970 is sinceEpoch(x), which is a duration, so its milliseconds are "
                      + "sinceEpoch(x) / 1ms"
                    : ""));
        } else if (isPeriod(left) || isPeriod(right)) {
            throw new DateTimeException("A period is not divided, and nothing is divided by one, as it has no "
                                        + "fixed length. The days between two dates are daysBetween(a, b)");
        } else if (isDuration(left) && isDuration(right)) {
            // One length of time goes into another a number of times, and by none follows the rule of numbers.
            final BigDecimal divisor = toNanos(toDuration(right));
            if (divisor.signum() == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            return ValDouble.create(toNanos(toDuration(left)).divide(divisor, MathContext.DECIMAL128)
                    .doubleValue());
        } else if (isDuration(left)) {
            if (!right.type().isNumber()) {
                return null;
            }
            final BigDecimal divisor = toDecimal(right);
            if (divisor.signum() == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            return ValDuration.create(ofNanos(toNanos(toDuration(left)).divide(divisor, MathContext.DECIMAL128)));
        } else if (left.type().isNumber()) {
            throw new DateTimeException("Can't divide " + Casts.lowerArticle(left.type()) + " by a duration. "
                                        + "A duration is divided by a number, as in 1h / 2, or by a duration, "
                                        + "as in Elapsed / 1h");
        }
        return null;
    }

    /// Gets the remainder of dividing one value by another.
    ///
    /// @param left  The value to divide.
    /// @param right The value to divide it by.
    /// @return The remainder, or `null` if there is no rule for the two types.
    static Val modulo(final Val left, final Val right) {
        if (!left.type().isValue() || !right.type().isValue() || (!isTime(left) && !isTime(right))) {
            return null;
        } else if (isDuration(left) && right.type().isNumber()) {
            throw new DateTimeException("Can't take the remainder of a duration divided by "
                                        + Casts.lowerArticle(right.type()) + ", as a number has no unit. Give it "
                                        + "one, as in Elapsed % (n * 1ms)");
        } else if ((isTime(left) && !isTime(right) && !right.type().isNumber())
                   || (isTime(right) && !isTime(left) && !left.type().isNumber())) {
            return null;
        } else if (!isDuration(left) || !isDuration(right)) {
            throw new DateTimeException("Can't take the remainder of " + Casts.lowerArticle(left.type())
                                        + " divided by "
                                        + Casts.lowerArticle(right.type()) + ". Both must be durations");
        }
        final BigDecimal divisorNanos = toNanos(toDuration(right));
        if (divisorNanos.signum() == 0) {
            throw new ArithmeticException("Can't divide by zero");
        }
        // The remainder has the sign of the dividend, as `%` of numbers does.
        return ValDuration.create(ofNanos(toNanos(toDuration(left)).remainder(divisorNanos)));
    }

    /// Gets the average of some values from their total.
    ///
    /// @param total    The total of the values, which is not null or an error. A total of whole numbers is a decimal,
    ///                 so that it can't overflow.
    /// @param count    The number of values, which is not zero.
    /// @param decimals True if any of the values is a decimal, as the average is then a decimal, and a double if not.
    /// @return A duration if the total is a duration, otherwise a number, or `null` if the total is not a number,
    ///         as a period is not.
    static Val average(final Val total, final long count, final boolean decimals) {
        if (isPeriod(total)) {
            return null;
        } else if (isDuration(total)) {
            return ValDuration.create(ofNanos(toNanos(toDuration(total))
                    .divide(BigDecimal.valueOf(count), MathContext.DECIMAL128)));
        }
        if (total instanceof final ValDecimal decimal) {
            // A decimal, to 38 digits, and whole numbers, whose total is kept as a decimal, a double.
            final BigDecimal mean = decimal.getValue().divide(BigDecimal.valueOf(count), Calculator.DECIMAL_CONTEXT);
            return decimals
                    ? ValDecimal.create(Calculator.toDecimal(mean))
                    : ValDouble.create(mean.doubleValue());
        }
        final Double number = total.toDouble();
        return number == null
                ? null
                : ValDouble.create(number / count);
    }

    /// Gets the mean of datetimes from the mean of some of them and that of others, to the nanosecond, so that their
    /// total is never needed, which would soon go past any datetime.
    ///
    /// @param mean      The mean of those so far, or null if there are none.
    /// @param count     How many there are so far.
    /// @param other     The mean of the others.
    /// @param otherCount How many others there are.
    /// @return The mean of them all, or an error if the mean so far is not of datetimes.
    static Val mean(final Val mean, final long count, final ValDateTime other, final long otherCount) {
        if (mean.type().isError()) {
            return mean;
        }
        if (count == 0 || !mean.type().isValue()) {
            return other;
        }
        if (!(mean instanceof final ValDateTime dateTime)) {
            return ValErr.create("Can't average a datetime and " + Casts.lowerArticle(mean.type()));
        }
        final BigDecimal nanos = toEpochNanos(dateTime);
        final BigDecimal shift = toEpochNanos(other).subtract(nanos)
                .multiply(BigDecimal.valueOf(otherCount))
                .divide(BigDecimal.valueOf(count + otherCount), MathContext.DECIMAL128);
        final BigInteger[] secondsAndNanos = nanos.add(shift).setScale(0, RoundingMode.HALF_UP).toBigIntegerExact()
                .divideAndRemainder(NANOS_PER_SECOND.toBigIntegerExact());
        return ValDateTime.create(Instant.ofEpochSecond(secondsAndNanos[0].longValueExact(),
                secondsAndNanos[1].longValue()));
    }

    /// Adds values to what an average holds: the mean of datetimes, or the total of anything else.
    ///
    /// @param calculator The calculator that totals values that aren't datetimes.
    /// @param held       What the average holds so far.
    /// @param heldCount  The number of values averaged in what it holds.
    /// @param other      The values to add, a single value or what another average holds.
    /// @param otherCount The number of values averaged in them.
    /// @return What the average holds with them, or an error if a datetime is mixed with something else.
    static Val addToAverage(final Calculator calculator,
                            final Val held,
                            final long heldCount,
                            final Val other,
                            final long otherCount) {
        if (held.type().isError()) {
            return held;
        } else if (other.type().isError()) {
            return other;
        } else if (other instanceof final ValDateTime dateTime) {
            return mean(held, heldCount, dateTime, otherCount);
        } else if (other instanceof ValDate
                   || other instanceof ValIp
                   || other instanceof ValList
                   || other instanceof ValJson) {
            // Before the mix with a datetime, so that the error is the same whatever it is merged with.
            return ValErr.create("Can't average " + Casts.lowerArticle(other.type()));
        } else if (held instanceof ValDateTime && otherCount > 0 && isAveraged(other)) {
            return ValErr.create("Can't average a datetime and " + Casts.lowerArticle(other.type()));
        } else if (isWhole(other) && (isWhole(held) || held instanceof ValDecimal || !held.type().isValue())) {
            // Whole numbers are totalled exactly as a decimal, so that a total past the largest long isn't an error
            // when the average fits.
            return calculator.calc(held, ValDecimal.create(BigDecimal.valueOf(other.toLong())));
        }
        return calculator.calc(held, other);
    }

    /// Tells whether an average of a value is a decimal: that of a decimal is, and of other numbers isn't.
    ///
    /// @param val A value, or what another average holds.
    /// @return True if it is a decimal.
    static boolean isDecimal(final Val val) {
        return val instanceof ValDecimal;
    }

    private static boolean isWhole(final Val val) {
        return val instanceof ValLong || val instanceof ValInteger || val instanceof ValShort || val instanceof ValByte;
    }

    /// Tells whether an average counts a value: a number, a datetime, a duration or a period does, but a null, or
    /// text, isn't averaged, as text is only read as a number by a cast. A date or an IP address is counted, so that
    /// it is refused rather than passed over.
    ///
    /// @param val The value.
    /// @return True if it is averaged.
    static boolean isAveraged(final Val val) {
        return isTime(val)
               || val instanceof ValDate
               || val instanceof ValIp
               || (val.type().isValue() && !(val instanceof ValString) && val.toDouble() != null);
    }

    private static BigDecimal toEpochNanos(final ValDateTime dateTime) {
        final Instant instant = dateTime.toInstant();
        return BigDecimal.valueOf(instant.getEpochSecond()).multiply(NANOS_PER_SECOND)
                .add(BigDecimal.valueOf(instant.getNano()));
    }

    /// Gets a value as a number for a statistic such as a standard deviation: a duration as its milliseconds, with
    /// any part of one, or a number as it is.
    ///
    /// @param val The value.
    /// @return The number, or null if it isn't one, as a datetime and a period aren't.
    static Double toStatistic(final Val val) {
        if (val instanceof final ValDuration duration) {
            return toNanos(duration.toDuration()).divide(NANOS_PER_MILLI, MathContext.DECIMAL64).doubleValue();
        }
        // Text is only read as a number by a cast, so is left out, as a datetime is.
        return val.type().isNumber()
                ? val.toDouble()
                : null;
    }

    /// Gets the standard deviation of some values, as a duration if that is what they are.
    ///
    /// @param values      The values as numbers.
    /// @param hasDuration Whether any of them is a duration.
    /// @return A duration or a number.
    static Val standardDeviation(final List<Double> values, final boolean hasDuration) {
        final double result = Statistics.standardDeviation(values.toArray(new Double[0]));
        if (!hasDuration) {
            return ValDouble.create(result);
        }
        try {
            return createDuration(result);
        } catch (final ArithmeticException e) {
            return ValErr.create(e.getMessage());
        }
    }

    /// Changes the sign of a value.
    ///
    /// @param val The value.
    /// @return The negated value, or `null` if there is no rule for its type.
    static Val negate(final Val val) {
        if (val instanceof final ValPeriod period) {
            return ValPeriod.create(negated(period));
        } else if (val instanceof final ValDuration duration) {
            return ValDuration.create(inRange(() -> duration.toDuration().negated()));
        } else if (isPoint(val)) {
            throw new DateTimeException(Casts.article(val.type()) + " can't be negated");
        }
        return null;
    }

    /// Gets a value that can be put in order with others, which a period can't.
    ///
    /// @param val The value.
    /// @return The value, or an error for a period, which has no order.
    static Val toOrdered(final Val val) {
        return isPeriod(val)
                ? ValErr.create(NO_ORDER)
                : val;
    }

    // The exact length of a duration.
    private static Duration toDuration(final Val val) {
        return ((ValDuration) val).toDuration();
    }

    // A number exactly: a double as its shortest text, as other exact arithmetic reads it.
    private static BigDecimal toDecimal(final Val val) {
        if (val instanceof final ValDecimal decimal) {
            return decimal.getValue();
        } else if (val instanceof final ValFloat number) {
            // A float is the number of its shortest text, so 0.7 is 0.7 and not the double nearest to the float.
            checkNumber(number.toDouble(), val, val, "*");
            return new BigDecimal(Float.toString(number.toFloat()));
        } else if (val instanceof ValDouble || val.hasFractionalPart()) {
            // Also a whole double, which can be too large for a long.
            return new BigDecimal(Double.toString(checkNumber(val.toDouble(), val, val, "*")));
        }
        final Long number = val.toLong();
        if (number == null) {
            throw new ArithmeticException("'" + val + "' is not a number");
        }
        return BigDecimal.valueOf(number);
    }

    private static BigDecimal toNanos(final Duration duration) {
        return BigDecimal.valueOf(duration.getSeconds()).multiply(NANOS_PER_SECOND)
                .add(BigDecimal.valueOf(duration.getNano()));
    }

    // To the nearest nanosecond. A tie goes up, towards plus infinity, so half a nanosecond less than none is none.
    private static Duration ofNanos(final BigDecimal nanos) {
        final BigInteger[] secondsAndNanos = nanos.add(HALF).setScale(0, RoundingMode.FLOOR).toBigIntegerExact()
                .divideAndRemainder(NANOS_PER_SECOND.toBigIntegerExact());
        try {
            return Duration.ofSeconds(secondsAndNanos[0].longValueExact(), secondsAndNanos[1].longValueExact());
        } catch (final ArithmeticException e) {
            throw new ArithmeticException(ValDuration.OUT_OF_RANGE);
        }
    }

    private static Val createDuration(final double millis) {
        if (Double.isNaN(millis) || Double.isInfinite(millis)) {
            throw new ArithmeticException("The duration is too long or not a number");
        }
        return ValDuration.create(ofNanos(new BigDecimal(millis).multiply(NANOS_PER_MILLI)));
    }

    private static double checkNumber(final double result,
                                      final Val left,
                                      final Val right,
                                      final String operator) {
        if (Double.isNaN(result) || Double.isInfinite(result)) {
            throw notANumber(left, right, operator);
        }
        return result;
    }

    private static ArithmeticException notANumber(final Val left, final Val right, final String operator) {
        return new ArithmeticException("Result of " + left + " " + operator + " " + right + " is not a number");
    }

    // A date, a datetime, a duration or a period.
    private static boolean isTime(final Val val) {
        return isPoint(val) || isAmount(val);
    }

    // A date or a datetime, which is a place in time and not a length of it.
    private static boolean isPoint(final Val val) {
        return val instanceof ValDate || val instanceof ValDateTime;
    }

    private static boolean isDuration(final Val val) {
        return Type.DURATION.equals(val.type());
    }

    private static boolean isPeriod(final Val val) {
        return Type.PERIOD.equals(val.type());
    }

    /// Tells whether a value is a length of time.
    ///
    /// @param val The value.
    /// @return True if it is a duration or a period.
    static boolean isAmount(final Val val) {
        return isDuration(val) || isPeriod(val);
    }
}
