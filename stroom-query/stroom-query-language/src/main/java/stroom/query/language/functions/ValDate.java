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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.Objects;

/// A day, in no time zone, from 0001-01-01 to 9999-12-31. It isn't a number, and it is an instant only in a time
/// zone, so is a [ValDateTime] only by a cast.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValDate implements Val {

    public static final Type TYPE = Type.DATE;

    /// The first day there can be.
    public static final LocalDate MIN = LocalDate.of(1, 1, 1);
    /// The last day there can be.
    public static final LocalDate MAX = LocalDate.of(9999, 12, 31);

    private static final Comparator<Val> COMPARATOR = ValComparators.asGenericComparator(
            ValDate.class, ValComparators.AS_DATE_COMPARATOR);

    @JsonProperty
    private final int epochDay;
    @JsonIgnore
    private final LocalDate date;

    @JsonCreator
    private ValDate(@JsonProperty("epochDay") final Integer epochDay) {
        // As other values that hold a number, nothing is its zero, 1970-01-01.
        this.epochDay = Objects.requireNonNullElse(epochDay, 0);
        this.date = inRange(LocalDate.ofEpochDay(this.epochDay));
    }

    private static LocalDate inRange(final LocalDate date) {
        Objects.requireNonNull(date, "Date is null");
        if (date.isBefore(MIN) || date.isAfter(MAX)) {
            throw new ArithmeticException("The date " + date + " is not in the years 1 to 9999");
        }
        return date;
    }

    /// Creates a day.
    ///
    /// @param date The day.
    /// @return The day.
    /// @throws ArithmeticException If it is before 0001-01-01 or after 9999-12-31.
    public static ValDate create(final LocalDate date) {
        return new ValDate(Math.toIntExact(inRange(date).toEpochDay()));
    }

    /// Creates a day of the days since 1970-01-01, as it is stored.
    ///
    /// @param epochDay The days since 1970-01-01, which are negative before it.
    /// @return The day.
    /// @throws ArithmeticException If it is before 0001-01-01 or after 9999-12-31.
    public static ValDate ofEpochDay(final long epochDay) {
        return create(LocalDate.ofEpochDay(epochDay));
    }

    /// Gets the day.
    ///
    /// @return The day.
    @JsonIgnore
    public LocalDate getDate() {
        return date;
    }

    /// Gets the days since 1970-01-01, as it is stored.
    ///
    /// @return The days, which are negative before 1970.
    public int getEpochDay() {
        return epochDay;
    }

    @Override
    public String toString() {
        return date.toString();
    }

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
    public void appendString(final StringBuilder sb) {
        // This is read again when an expression is compiled from its text. There is no literal of a date.
        sb.append(DateFunction.NAME).append("('").append(this).append("')");
    }

    @Override
    public Type type() {
        return TYPE;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        return date.equals(((ValDate) o).date);
    }

    @Override
    public int hashCode() {
        return date.hashCode();
    }

    @Override
    public Comparator<Val> getDefaultComparator(final boolean isCaseSensitive) {
        return COMPARATOR;
    }

    @Override
    public Object unwrap() {
        return date;
    }
}
