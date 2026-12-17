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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/// Gives the values that a group is keyed by, where values of more than one kind meet, as in a column of `any`:
/// numbers that are equal are one group, whatever their types. The unique counts count values by the same forms.
public final class GroupValues {

    private static final BigDecimal MIN_LONG = BigDecimal.valueOf(Long.MIN_VALUE);
    private static final BigDecimal MAX_LONG = BigDecimal.valueOf(Long.MAX_VALUE);

    private GroupValues() {
        // Static methods only.
    }

    /// Gives the form of a value that a group is keyed by: a whole number that fits a long is a long, any other
    /// number is a decimal of its exact value if that fits a decimal, and a list is of the key forms of its values.
    /// A double that doesn't fit, as one that is not finite, and any other value, is as it is.
    ///
    /// @param value A value, or null.
    /// @return Its key form.
    public static Val keyForm(final Val value) {
        return switch (value) {
            case null -> null;
            case final ValLong ignored -> value;
            case final ValList list -> keyFormOfList(list);
            case final ValNumber ignored -> keyFormOfNumber(value);
            default -> value;
        };
    }

    private static Val keyFormOfNumber(final Val number) {
        final BigDecimal exact = exactly(number);
        if (exact == null) {
            return number;
        }
        final BigDecimal stripped = exact.signum() == 0
                ? BigDecimal.ZERO
                : exact.stripTrailingZeros();
        if (stripped.scale() <= 0 && stripped.compareTo(MIN_LONG) >= 0 && stripped.compareTo(MAX_LONG) <= 0) {
            return ValLong.create(stripped.longValueExact());
        }
        // A double too long for a decimal, as most that aren't whole are, stays a double, which no decimal equals
        final BigDecimal decimal = TextReader.toDecimal(stripped);
        if (decimal != null && decimal.compareTo(stripped) == 0) {
            return ValDecimal.create(decimal);
        }
        // A float is the double of its shortest text, as a sort compares it
        return number instanceof ValDouble
                ? number
                : ValDouble.create(stripped.doubleValue());
    }

    // The exact value of a number, as a sort compares it, or null for a double that is not finite.
    private static BigDecimal exactly(final Val number) {
        return switch (number) {
            case final ValDecimal decimal -> decimal.getValue();
            case final ValFloat ignored -> Float.isFinite(number.toDouble().floatValue())
                    ? new BigDecimal(Double.parseDouble(Float.toString(number.toDouble().floatValue())))
                    : null;
            case final ValDouble ignored -> Double.isFinite(number.toDouble())
                    ? new BigDecimal(number.toDouble())
                    : null;
            default -> BigDecimal.valueOf(number.toLong());
        };
    }

    private static Val keyFormOfList(final ValList list) {
        final List<Val> values = new ArrayList<>(list.size());
        boolean changed = false;
        for (final Val each : list.getValues()) {
            final Val keyForm = keyForm(each);
            changed |= keyForm != each;
            values.add(keyForm);
        }
        return changed
                ? ValList.ofAny(values)
                : list;
    }
}
