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

import stroom.query.language.types.TextReader;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.Objects;

/// An exact decimal of up to 38 digits, of which up to 38 can be after the point. Each value has one form, with no
/// zeros at its end, so that values that are equal are stored and grouped as one.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValDecimal implements ValNumber {

    public static final Type TYPE = Type.DECIMAL;

    private static final Comparator<Val> COMPARATOR = ValComparators.asGenericComparator(
            ValDecimal.class, ValComparators.AS_DECIMAL_COMPARATOR);

    @JsonProperty
    private final BigDecimal value;

    @JsonCreator
    private ValDecimal(@JsonProperty("value") final BigDecimal value) {
        this.value = toDecimal(Objects.requireNonNullElse(value, BigDecimal.ZERO));
    }

    /// Creates a decimal.
    ///
    /// @param value The value, in any form.
    /// @return The decimal, in its one form.
    /// @throws ArithmeticException If it doesn't fit 38 digits, of which up to 38 can be after the point.
    public static ValDecimal create(final BigDecimal value) {
        return new ValDecimal(value);
    }

    private static BigDecimal toDecimal(final BigDecimal value) {
        if (value == null) {
            return null;
        }
        final BigDecimal decimal = TextReader.toDecimal(value);
        if (decimal == null) {
            throw new ArithmeticException("The decimal " + value.toPlainString() + " doesn't fit 38 digits");
        }
        return decimal;
    }

    /// Gets the decimal.
    ///
    /// @return The value.
    public BigDecimal getValue() {
        return value;
    }

    // The fraction is dropped towards zero, and a value that doesn't fit is null and never wrapped.
    @Override
    public Integer toInteger() {
        try {
            return value.setScale(0, RoundingMode.DOWN).intValueExact();
        } catch (final ArithmeticException e) {
            return null;
        }
    }

    // The fraction is dropped towards zero, and a value that doesn't fit is null and never wrapped.
    @Override
    public Long toLong() {
        try {
            return value.setScale(0, RoundingMode.DOWN).longValueExact();
        } catch (final ArithmeticException e) {
            return null;
        }
    }

    @Override
    public Float toFloat() {
        return value.floatValue();
    }

    @Override
    public Double toDouble() {
        return value.doubleValue();
    }

    @Override
    public Boolean toBoolean() {
        return value.signum() != 0;
    }

    @Override
    public String toString() {
        return value.toPlainString();
    }

    @Override
    public Number toNumber() {
        return value;
    }

    @Override
    public boolean hasFractionalPart() {
        return value.scale() > 0;
    }

    @Override
    public void appendString(final StringBuilder sb) {
        // There is no literal of a decimal, so it is written as a cast of its text.
        sb.append("toDecimal('").append(this).append("')");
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
        // Each value has one form, so this is the same as comparing them.
        return value.equals(((ValDecimal) o).value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public Comparator<Val> getDefaultComparator(final boolean isCaseSensitive) {
        return COMPARATOR;
    }

    @Override
    public Object unwrap() {
        return value;
    }
}
