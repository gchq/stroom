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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Duration;
import java.time.Period;
import java.util.Comparator;
import java.util.Objects;

/// An amount of calendar time in months and days, each of which can be negative. A year is held as 12 months.
/// Unlike a [ValDuration] its length depends on the date and time zone that it is added to.
///
/// A period is not a number, so has no numeric value. A period of only days can stand in for a duration of that many
/// 24 hours, and [#toMillis()] gives its milliseconds, for code that stores them. A period with months or years has
/// no fixed length, so never can.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValPeriod implements Val {

    // The average lengths of the Gregorian calendar, in millionths of a day so that they are exact.
    private static final long MICRO_DAYS_PER_MONTH = 30_436_875L;
    private static final long MICRO_DAYS_PER_DAY = 1_000_000L;
    private static final double MILLIS_PER_MICRO_DAY = 86.4D;

    // Sorts by estimated length. Periods are only equal if both fields are, so two of the same estimated length
    // still have an order.
    static final Comparator<ValPeriod> PERIOD_COMPARATOR = Comparator
            .comparingLong(ValPeriod::getEstimatedMicroDays)
            .thenComparingInt(val -> val.months)
            .thenComparingInt(val -> val.days);
    private static final Comparator<Val> COMPARATOR = ValComparators.asGenericComparator(
            ValPeriod.class, Comparator.comparing(val -> (ValPeriod) val, PERIOD_COMPARATOR));

    public static final Type TYPE = Type.PERIOD;

    private static final int MONTHS_PER_YEAR = 12;

    @JsonProperty
    private final int months;
    @JsonProperty
    private final int days;

    @JsonCreator
    private ValPeriod(@JsonProperty("months") final Integer months,
                      @JsonProperty("days") final Integer days) {
        this.months = Objects.requireNonNullElse(months, 0);
        this.days = Objects.requireNonNullElse(days, 0);
    }

    /// Creates a period.
    ///
    /// @param years  The years, which are held as 12 months each.
    /// @param months The months.
    /// @param days   The days.
    /// @return The period.
    /// @throws ArithmeticException If there are too many months to hold.
    public static ValPeriod create(final int years, final int months, final int days) {
        return new ValPeriod(Math.addExact(Math.multiplyExact(years, MONTHS_PER_YEAR), months), days);
    }

    /// Creates a period.
    ///
    /// @param period The years, months and days of the period. The years are held as 12 months each.
    /// @return The period.
    /// @throws ArithmeticException If there are too many months to hold.
    public static ValPeriod create(final Period period) {
        Objects.requireNonNull(period);
        return create(period.getYears(), period.getMonths(), period.getDays());
    }

    /// Gets the period.
    ///
    /// @return The period, with its months as years and months, as `P1Y2M` and not `P14M`.
    public Period toPeriod() {
        return Period.of(0, months, days).normalized();
    }

    /// Gets the months, which include the years at 12 months each.
    ///
    /// @return The months, which can be negative.
    @JsonIgnore
    public int getMonths() {
        return months;
    }

    /// Gets the days.
    ///
    /// @return The days, which can be negative.
    @JsonIgnore
    public int getDays() {
        return days;
    }

    /// Tells whether the period can stand in for a duration.
    ///
    /// @return True if the period has no months.
    public boolean hasOnlyDays() {
        return months == 0;
    }

    /// Estimates the length of the period, for sorting it among other lengths of time.
    ///
    /// @return The length in milliseconds. This is exact if the period has no years or months.
    public double estimateMillis() {
        return hasOnlyDays()
                ? (double) toMillis()
                : getEstimatedMicroDays() * MILLIS_PER_MICRO_DAY;
    }

    private long getEstimatedMicroDays() {
        return months * MICRO_DAYS_PER_MONTH + days * MICRO_DAYS_PER_DAY;
    }

    // A period is not a number, so has no numeric value, as a duration and a datetime have none.
    @Override
    public Integer toInteger() {
        return null;
    }

    @Override
    public Long toLong() {
        return null;
    }

    @Override
    public Float toFloat() {
        return null;
    }

    @Override
    public Double toDouble() {
        return null;
    }

    @Override
    public Boolean toBoolean() {
        return null;
    }

    @Override
    public String toString() {
        return toPeriod().toString();
    }

    @Override
    public void appendString(final StringBuilder sb) {
        // This is read again when an expression is compiled from its text, so is one literal if it can be, which is
        // in years if the months are whole years.
        final String literal = TimeLiteral.formatPeriod(months % MONTHS_PER_YEAR == 0
                ? Period.of(months / MONTHS_PER_YEAR, 0, days)
                : Period.of(0, months, days));
        if (literal != null) {
            sb.append(literal);
        } else {
            sb.append(ParsePeriod.NAME).append("('").append(this).append("')");
        }
    }

    @Override
    public Type type() {
        return TYPE;
    }

    @Override
    public boolean hasNumericValue() {
        return false;
    }

    /// Gets the milliseconds of a period of only days, each of which is 24 hours.
    ///
    /// @return The milliseconds, or `null` if the period has months, which have no fixed length.
    public Long toMillis() {
        return hasOnlyDays()
                ? Long.valueOf(Duration.ofDays(days).toMillis())
                : null;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ValPeriod that = (ValPeriod) o;
        return months == that.months && days == that.days;
    }

    @Override
    public int hashCode() {
        return Objects.hash(months, days);
    }

    @Override
    public Comparator<Val> getDefaultComparator(final boolean isCaseSensitive) {
        return COMPARATOR;
    }

    @Override
    public Object unwrap() {
        return toString();
    }
}
