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

/// Shows doubles and floats as JavaScript and JSON do: the shortest digits that are the value, with an exponent if its
/// size is below 0.000001 or from 1e21 up, as in `0.1`, `5`, `-0.000001`, `1e-7` and `-1e+300`.
final class NumberText {

    private static final BigDecimal SMALLEST_PLAIN = new BigDecimal("0.000001");
    private static final BigDecimal LARGEST_PLAIN = new BigDecimal("1e21");

    private NumberText() {
    }

    /// Shows a double.
    ///
    /// @param value The double.
    /// @return The text, or null if it is NaN or infinite, as no value is.
    static String show(final double value) {
        return Double.isFinite(value)
                ? show(new BigDecimal(Double.toString(value)))
                : null;
    }

    /// Shows a float, by the shortest digits that are the float, so that the float 0.1 is `0.1`.
    ///
    /// @param value The float.
    /// @return The text, or null if it is NaN or infinite, as no value is.
    static String show(final float value) {
        return Float.isFinite(value)
                ? show(new BigDecimal(Float.toString(value)))
                : null;
    }

    private static String show(final BigDecimal shortest) {
        if (shortest.signum() == 0) {
            // Negative zero is zero too.
            return "0";
        }
        final BigDecimal number = shortest.stripTrailingZeros();
        final BigDecimal size = number.abs();
        if (size.compareTo(SMALLEST_PLAIN) >= 0 && size.compareTo(LARGEST_PLAIN) < 0) {
            return number.toPlainString();
        }
        final String digits = number.unscaledValue().abs().toString();
        final int exponent = digits.length() - 1 - number.scale();
        final StringBuilder sb = new StringBuilder();
        if (number.signum() < 0) {
            sb.append('-');
        }
        sb.append(digits.charAt(0));
        if (digits.length() > 1) {
            sb.append('.').append(digits, 1, digits.length());
        }
        sb.append('e').append(exponent < 0
                ? '-'
                : '+').append(Math.abs(exponent));
        return sb.toString();
    }
}
