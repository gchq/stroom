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
import stroom.query.language.types.TextReader;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Period;
import java.util.Comparator;
import java.util.Objects;

/// An amount of calendar time in months and days, each of which can be negative. A year is held as 12 months, and a
/// week as 7 days. Unlike a [ValDuration] its length depends on the date and time zone that it is added to, so it is
/// never a duration, and a duration is never one: `P1D` is a day of the calendar, and `24h` is exact time.
///
/// A period is not a number, so has no numeric value. It has no fixed length, so has no order: two periods are only
/// the same or not, by their months and their days. A sort still has a place for it, by its months and then its days.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValPeriod implements Val {

    // The place of a period in a sort, by months and then days, which is not an order of length.
    static final Comparator<ValPeriod> PERIOD_COMPARATOR = Comparator
            .comparingInt((ValPeriod val) -> val.months)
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

    // The date form of ISO 8601, as its literal is written, with whole years taken out of its months.
    @Override
    public String toString() {
        return TextReader.formatPeriod(Period.of(0, months, days));
    }

    @Override
    public void appendString(final StringBuilder sb) {
        // This is read again when an expression is compiled from its text, so is its literal, as in P1Y2M3D, with
        // its sign, which is an operator, before it. One of mixed signs has no literal, so is made from numbers.
        sb.append(TimeLiteral.formatPeriodExpression(Period.of(0, months, days)));
    }

    @Override
    public Type type() {
        return TYPE;
    }

    @Override
    public boolean hasNumericValue() {
        return false;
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
