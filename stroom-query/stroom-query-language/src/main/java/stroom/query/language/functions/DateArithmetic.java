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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Supplier;

/// The arithmetic of dates, durations and periods.
///
/// Durations are added on the instant line and periods on the local line of a time zone, as `java.time` does.
/// A period of only days stands in for a duration of that many 24 hours where the other value is a duration
/// or a number.
///
/// Each operation returns `null` if it has no rule for the two values, so they are treated as numbers, and
/// throws a [DateTimeException] or an [ArithmeticException], with a message fit to show the query's author,
/// if the values can't be used together.
final class DateArithmetic {

    private static final BigDecimal NANOS_PER_MILLI = BigDecimal.valueOf(1_000_000L);
    private static final BigDecimal NANOS_PER_SECOND = BigDecimal.valueOf(1_000_000_000L);
    private static final String MIXED = "Can't mix a duration and a period, as a period follows the calendar. Add "
                                        + "each to a date, or use toDuration() for days of 24 hours";

    private DateArithmetic() {
        // Static methods only.
    }

    /// Adds two values.
    ///
    /// @param left  The first value.
    /// @param right The value to add to it.
    /// @param zone  Gets the time zone that periods are added in.
    /// @return The sum, or `null` if there is no rule for the two types.
    static Val add(final Val left, final Val right, final Supplier<ZoneId> zone) {
        if (isDay(left) || isDay(right)) {
            return addToDay(left, right, zone);
        } else if (isNotNumeric(left) || isNotNumeric(right)) {
            return null;
        }
        refuseNumber(left, right, "add");
        refuseMix(left, right);
        if (isDate(left) && isDate(right)) {
            throw new DateTimeException("Can't add a date to a date");
        } else if (isDate(left) && right instanceof final ValPeriod period) {
            return shift(left, period.toPeriod(), zone);
        } else if (left instanceof final ValPeriod period && isDate(right)) {
            return shift(right, period.toPeriod(), zone);
        } else if (left instanceof final ValPeriod period1 && right instanceof final ValPeriod period2) {
            return ValPeriod.create(period1.toPeriod().plus(period2.toPeriod()));
        }
        return addNumbers(left, right);
    }

    // A number has no unit, so is not a length of time or a date: `1h + 5` is refused, and `5s` says what it means.
    private static void refuseNumber(final Val left, final Val right, final String operation) {
        final Val time = isTime(left)
                ? left
                : right;
        final Val other = time == left
                ? right
                : left;
        if (isTime(time) && !isTime(other)) {
            throw new DateTimeException("Can't " + operation + " " + Casts.lowerArticle(time.type()) + " and "
                                        + Casts.lowerArticle(other.type())
                                        + ", as a number has no unit. Give it one, as in "
                                        + "5s, or use fromEpoch() for a date");
        }
    }

    // A period follows the calendar and a duration doesn't, so they don't add: toDuration(1d) says a day is 24 hours.
    private static void refuseMix(final Val left, final Val right) {
        if ((isPeriod(left) && isDuration(right)) || (isDuration(left) && isPeriod(right))) {
            throw new DateTimeException(MIXED);
        }
    }

    private static boolean isTime(final Val val) {
        return isDate(val) || isAmount(val);
    }

    private static Val addNumbers(final Val left, final Val right) {
        if (isDate(left) && isDuration(right)) {
            return ValDateTime.create(toInstant(left).plus(toDuration(right)));
        } else if (isDuration(left) && isDate(right)) {
            return ValDateTime.create(toInstant(right).plus(toDuration(left)));
        } else if (isDuration(left) || isDuration(right)) {
            return ValDuration.create(toDuration(left).plus(toDuration(right)));
        }
        return null;
    }

    /// Subtracts one value from another.
    ///
    /// @param left  The value to subtract from.
    /// @param right The value to subtract.
    /// @param zone  Gets the time zone that periods are subtracted in.
    /// @return The difference, or `null` if there is no rule for the two types.
    static Val subtract(final Val left, final Val right, final Supplier<ZoneId> zone) {
        if (isDay(left) || isDay(right)) {
            return subtractWithDay(left, right, zone);
        } else if (isNotNumeric(left) || isNotNumeric(right)) {
            return null;
        }
        refuseNumber(left, right, "subtract");
        if (isDate(left) && right instanceof final ValPeriod period) {
            return shift(left, period.toPeriod().negated(), zone);
        } else if ((isPeriod(left) || isDuration(left)) && isDate(right)) {
            throw new DateTimeException("Can't subtract a date from " + Casts.lowerArticle(left.type()));
        }
        refuseMix(left, right);
        if (left instanceof final ValPeriod period1 && right instanceof final ValPeriod period2) {
            return ValPeriod.create(period1.toPeriod().minus(period2.toPeriod()));
        }
        return subtractNumbers(left, right);
    }

    private static Val subtractNumbers(final Val left, final Val right) {
        if (isDate(left) && isDate(right)) {
            return ValDuration.create(Duration.between(toInstant(right), toInstant(left)));
        } else if (isDate(left) && isDuration(right)) {
            return ValDateTime.create(toInstant(left).minus(toDuration(right)));
        } else if (isDuration(left) || isDuration(right)) {
            return ValDuration.create(toDuration(left).minus(toDuration(right)));
        }
        return null;
    }

    /// Multiplies two values.
    ///
    /// @param left  The first value.
    /// @param right The value to multiply it by.
    /// @return The product, or `null` if there is no rule for the two types.
    static Val multiply(final Val left, final Val right) {
        if (isDate(left) || isDate(right) || isDay(left) || isDay(right)) {
            throw new DateTimeException("Can't multiply "
                                        + Casts.lowerArticle((isDate(left) || isDay(left)
                                                ? left
                                                : right).type()));
        } else if (isAmount(left) && isAmount(right)) {
            throw new DateTimeException("Can't multiply " + Casts.lowerArticle(left.type()) + " by "
                                        + Casts.lowerArticle(right.type()));
        } else if (left instanceof final ValPeriod period) {
            return multiply(period, right);
        } else if (right instanceof final ValPeriod period) {
            return multiply(period, left);
        } else if (isDuration(left)) {
            return multiplyDuration(left, right);
        } else if (isDuration(right)) {
            return multiplyDuration(right, left);
        }
        return null;
    }

    private static Val multiply(final ValPeriod period, final Val number) {
        final Double value = number.toDouble();
        if (value == null || value != Math.rint(value)) {
            throw new DateTimeException("A period can only be multiplied by a whole number");
        }
        return ValPeriod.create(period.toPeriod().multipliedBy(toInt(value)));
    }

    private static Val multiplyDuration(final Val duration, final Val number) {
        return ValDuration.create(ofNanos(toNanos(toDuration(duration)).multiply(toDecimal(number))));
    }

    /// Divides one value by another.
    ///
    /// @param left  The value to divide.
    /// @param right The value to divide it by.
    /// @return The result, or `null` if there is no rule for the two types.
    static Val divide(final Val left, final Val right) {
        if (isDate(right) || isDay(right)) {
            throw new DateTimeException("Can't divide by " + Casts.lowerArticle(right.type()));
        } else if (isDate(left) || isDay(left)) {
            throw new DateTimeException("Can't divide " + Casts.lowerArticle(left.type())
                                        + ". Use toEpoch() for its time since 1970 as a number");
        } else if (isPeriod(left) && !isAmount(right)) {
            throw new DateTimeException("Can't divide a period by a number");
        } else if (isPeriod(left) || isPeriod(right)) {
            throw new DateTimeException("Can't divide by a period, as its length depends on the date it is added to");
        } else if (isDuration(right) && !isDuration(left)) {
            throw new DateTimeException("Can't divide " + Casts.lowerArticle(left.type()) + " by a duration");
        } else if (isAmount(left) && isAmount(right)) {
            // One length of time goes into another a number of times.
            final BigDecimal divisor = toNanos(toDuration(toFixed(right, left)));
            if (divisor.signum() == 0) {
                throw notANumber(left, right, "/");
            }
            return ValDouble.create(toNanos(toDuration(toFixed(left, right))).divide(divisor, MathContext.DECIMAL64)
                    .doubleValue());
        } else if (isDuration(left)) {
            final BigDecimal divisor = toDecimal(right);
            if (divisor.signum() == 0) {
                throw notANumber(left, right, "/");
            }
            return ValDuration.create(ofNanos(toNanos(toDuration(left)).divide(divisor, MathContext.DECIMAL128)));
        }
        return null;
    }

    /// Gets the remainder of dividing one value by another.
    ///
    /// @param left  The value to divide.
    /// @param right The value to divide it by.
    /// @return The remainder, or `null` if there is no rule for the two types.
    static Val modulo(final Val left, final Val right) {
        if ((isDay(left) && right.type().isValue()) || (isDay(right) && left.type().isValue())) {
            throw new DateTimeException("Can't take the remainder of " + Casts.lowerArticle(left.type())
                                        + " divided by "
                                        + Casts.lowerArticle(right.type()) + ". Both must be durations");
        } else if (isNotNumeric(left) || isNotNumeric(right) || (!isTime(left) && !isTime(right))) {
            return null;
        } else if (!isDuration(left) || !isDuration(right)) {
            throw new DateTimeException("Can't take the remainder of " + Casts.lowerArticle(left.type())
                                        + " divided by "
                                        + Casts.lowerArticle(right.type()) + ". Both must be durations");
        }
        final Val dividend = left;
        final Val divisor = right;
        final BigDecimal divisorNanos = toNanos(toDuration(divisor));
        if (divisorNanos.signum() == 0) {
            throw notANumber(dividend, divisor, "%");
        }
        // The remainder has the sign of the dividend, as `%` of numbers does.
        return ValDuration.create(ofNanos(toNanos(toDuration(dividend)).remainder(divisorNanos)));
    }

    /// Gets the average of some values from their total.
    ///
    /// @param total    The total of the values, which is not null or an error. A total of whole numbers is a decimal,
    ///                 so that it can't overflow.
    /// @param count    The number of values, which is not zero.
    /// @param decimals True if any of the values is a decimal, as the average is then a decimal, and a double if not.
    /// @return A duration if the total is a duration or a period of only days, otherwise a number, or `null` if the
    ///         total is not a number.
    static Val average(final Val total, final long count, final boolean decimals) {
        if (total instanceof final ValPeriod period && !period.hasOnlyDays()) {
            return null;
        } else if (isAmount(total)) {
            return ValDuration.create(ofNanos(toNanos(toDuration(toFixed(total, total)))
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
        } else if (other instanceof ValDate || other instanceof ValIp) {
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

    /// Gets a value as a number for a statistic such as a standard deviation: a duration or a period of days as its
    /// milliseconds, with any part of one, or a number as it is.
    ///
    /// @param val The value.
    /// @return The number, or null if it isn't one, as a datetime isn't.
    static Double toStatistic(final Val val) {
        if (val instanceof final ValDuration duration) {
            return toNanos(duration.toDuration()).divide(NANOS_PER_MILLI, MathContext.DECIMAL64).doubleValue();
        } else if (val instanceof final ValPeriod period) {
            return period.hasOnlyDays()
                    ? Double.valueOf(Duration.ofDays(period.getDays()).toMillis())
                    : null;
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
            return ValPeriod.create(period.toPeriod().negated());
        } else if (isDuration(val)) {
            return ValDuration.create(toDuration(val).negated());
        }
        return null;
    }

    /// Checks that it makes sense to test whether two values are equal.
    ///
    /// @param left  The first value.
    /// @param right The second value.
    /// @return An error, or `null` if they can be tested.
    static ValErr checkEquality(final Val left, final Val right) {
        if (left instanceof final ValPeriod period) {
            return checkEquality(period, right);
        } else if (right instanceof final ValPeriod period) {
            return checkEquality(period, left);
        }
        return null;
    }

    private static ValErr checkEquality(final ValPeriod period, final Val other) {
        if (isDate(other)) {
            return ValErr.create("Can't compare a date and a period");
        } else if (!period.hasOnlyDays() && (other.type().isNumber() || isDuration(other))) {
            return ValErr.create("Can't compare " + Casts.lowerArticle(other.type())
                                 + " and a period of months or years");
        }
        return null;
    }

    /// Checks that it makes sense to test which of two values is the greater.
    ///
    /// @param left  The first value.
    /// @param right The second value.
    /// @return An error, or `null` if they can be tested, or if either is null as then there is nothing to test.
    static ValErr checkOrder(final Val left, final Val right) {
        if (left.type().isNull() || right.type().isNull()) {
            return null;
        } else if (hasNoOrder(left) || hasNoOrder(right)) {
            return noOrder();
        }
        return checkEquality(left, right);
    }

    /// Gets a value that can be put in order with others. A period of only days becomes a duration.
    ///
    /// @param val The value.
    /// @return The value to use, or an error for a period of months or years.
    static Val toOrdered(final Val val) {
        if (hasNoOrder(val)) {
            return noOrder();
        }
        return val instanceof final ValPeriod period
                ? ValDuration.create(Duration.ofDays(period.getDays()))
                : val;
    }

    /// Reads text that is compared with a period, so that `1M` is equal to `'1M'` as well as to `'P1M'`.
    ///
    /// @param other The value that it is compared with.
    /// @param val   The value.
    /// @return A period if it is text of one and the other value is a period, otherwise the value.
    static Val readPeriodFor(final Val other, final Val val) {
        return other instanceof ValPeriod
               && val instanceof ValString
               && ValPeriodUtil.parsePeriod(val) instanceof final ValPeriod period
                ? period
                : val;
    }

    private static boolean hasNoOrder(final Val val) {
        return val instanceof final ValPeriod period && !period.hasOnlyDays();
    }

    private static ValErr noOrder() {
        return ValErr.create("A period of months or years can't be compared, as its length depends on the date it "
                             + "is added to");
    }

    // A value as it is, or a period of only days as a duration.
    private static Val toFixed(final Val val, final Val other) {
        if (val instanceof final ValPeriod period) {
            if (!period.hasOnlyDays()) {
                throw new DateTimeException(isDuration(other)
                        ? MIXED
                        : "A period of months or years can't be used as a number");
            }
            return ValDuration.create(Duration.ofDays(period.getDays()));
        }
        return val;
    }

    // A day and a period give a day, and a day and a duration a datetime, from midnight in the time zone of the
    // query. Text, which isn't a day or a length of time, is left to the calculator.
    private static Val addToDay(final Val left, final Val right, final Supplier<ZoneId> zone) {
        final Val day = isDay(left)
                ? left
                : right;
        final Val other = day == left
                ? right
                : left;
        if (other instanceof final ValPeriod period) {
            return ValDate.create(((ValDate) day).getDate().plus(period.toPeriod()));
        } else if (isDuration(other)) {
            return ValDateTime.create(midnight(day, zone).plus(toDuration(other)));
        } else if (isDay(other) || isDate(other)) {
            throw new DateTimeException("Can't add " + Casts.lowerArticle(other.type()) + " to a date");
        } else if (other.toDouble() != null) {
            throw refuseNumberWithDay("Can't add a date and " + Casts.lowerArticle(other.type()));
        }
        return null;
    }

    // A day less a period is a day, less a duration a datetime, and less a day a period of days. A day and a datetime
    // are a duration apart, from midnight in the time zone of the query.
    private static Val subtractWithDay(final Val left, final Val right, final Supplier<ZoneId> zone) {
        if (isDay(left) && right instanceof final ValPeriod period) {
            return ValDate.create(((ValDate) left).getDate().minus(period.toPeriod()));
        } else if (isDay(left) && isDuration(right)) {
            return ValDateTime.create(midnight(left, zone).minus(toDuration(right)));
        } else if (isDay(left) && isDay(right)) {
            return ValPeriod.create(Period.ofDays(Math.toIntExact(
                    ChronoUnit.DAYS.between(((ValDate) right).getDate(), ((ValDate) left).getDate()))));
        } else if (isDay(left) && isDate(right)) {
            return ValDuration.create(Duration.between(toInstant(right), midnight(left, zone)));
        } else if (isDate(left) && isDay(right)) {
            return ValDuration.create(Duration.between(midnight(right, zone), toInstant(left)));
        } else if (isDay(right) && (isAmount(left) || left.toDouble() != null)) {
            throw new DateTimeException("Can't subtract a date from " + Casts.lowerArticle(left.type()));
        } else if (isDay(left) && right.toDouble() != null) {
            throw refuseNumberWithDay("Can't subtract " + Casts.lowerArticle(right.type()) + " from a date");
        }
        return null;
    }

    private static DateTimeException refuseNumberWithDay(final String refusal) {
        return new DateTimeException(refusal + ", as a number has no unit. Give it one, as in 5d");
    }

    private static Instant midnight(final Val day, final Supplier<ZoneId> zone) {
        return ((ValDate) day).getDate().atStartOfDay(zone.get()).toInstant();
    }

    private static boolean isDay(final Val val) {
        return val instanceof ValDate;
    }

    private static Val shift(final Val date, final Period period, final Supplier<ZoneId> zone) {
        final ZonedDateTime zonedDateTime = toInstant(date).atZone(zone.get());
        return ValDateTime.create(zonedDateTime.plus(period).toInstant());
    }

    private static Instant toInstant(final Val date) {
        return ((ValDateTime) date).toInstant();
    }

    // The exact length of a duration, or of a number of milliseconds, which can have a fraction.
    private static Duration toDuration(final Val val) {
        return val instanceof final ValDuration duration
                ? duration.toDuration()
                : ofNanos(toDecimal(val).multiply(NANOS_PER_MILLI));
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

    // To the nearest nanosecond.
    private static Duration ofNanos(final BigDecimal nanos) {
        final BigInteger[] secondsAndNanos = nanos.setScale(0, RoundingMode.HALF_UP).toBigIntegerExact()
                .divideAndRemainder(NANOS_PER_SECOND.toBigIntegerExact());
        try {
            return Duration.ofSeconds(secondsAndNanos[0].longValueExact(), secondsAndNanos[1].longValueExact());
        } catch (final ArithmeticException e) {
            throw new ArithmeticException("The duration is too long");
        }
    }

    // A value such as text that can't be used as a number.
    private static boolean isNotNumeric(final Val val) {
        return !isTime(val) && val.toDouble() == null;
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

    private static int toInt(final double value) {
        if (Math.abs(value) > Integer.MAX_VALUE) {
            throw new ArithmeticException("The period is too long");
        }
        return (int) value;
    }

    private static boolean isDate(final Val val) {
        return Type.DATETIME.equals(val.type());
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
