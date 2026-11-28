/*
 * Copyright 2020 Crown Copyright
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
import java.math.MathContext;
import java.math.RoundingMode;

/// Works out arithmetic on two values. Numbers are worked out by their types:
///
/// - Two whole numbers give a long, exactly, by [#longOp(long, long)], and one that is out of range is an error. An
///   operator that has no long result, such as `/`, gives a double.
/// - A decimal with a decimal or a whole number gives a decimal, by [#decimalOp(BigDecimal, BigDecimal)], rounded to
///   38 digits if it needs more, and one that doesn't fit is an error.
/// - A double with any number gives a double, and a result that is out of range or not a number is an error.
///
/// A narrower number is only a way to store a long or a double, and a float is the double of its shortest text.
abstract class Calculator {

    /// The precision of a decimal: 38 digits, rounded half to even.
    static final MathContext DECIMAL_CONTEXT = new MathContext(TextReader.DECIMAL_DIGITS, RoundingMode.HALF_EVEN);

    /// Rounds a decimal result to 38 digits, of which up to 38 are after the point, half to even.
    ///
    /// @param result The exact result.
    /// @return The decimal, or `null` if its whole part needs more than 38 digits.
    static BigDecimal toDecimal(final BigDecimal result) {
        final BigDecimal rounded = result.round(DECIMAL_CONTEXT);
        return TextReader.toDecimal(rounded.scale() > TextReader.DECIMAL_DIGITS
                ? rounded.setScale(TextReader.DECIMAL_DIGITS, RoundingMode.HALF_EVEN)
                : rounded);
    }

    Val calc(final Val current, final Val value) {
        try {
            if (value instanceof ValString && !current.type().isError()) {
                // Only a total of a column gets here with text, as the operators refuse it. Text is only read as a
                // number by a cast, so is left out, as the values that aren't numbers are left out of an aggregate.
                return current;
            } else if (value.type().isError() ||
                       current.type().isNull()) {
                return value;
            } else if (current.type().isError()) {
                return current;
            }

            if (isNumber(current) && isNumber(value)) {
                return numbers(current, value);
            }

            final Double cur = current.toDouble();
            final Double val = value.toDouble();
            if (val == null && !isTime(value)) {
                return current;
            }
            if (cur == null && !isTime(current)) {
                return value;
            }
            if (cur == null || val == null) {
                return ValErr.create(notANumber(cur == null
                        ? current
                        : value));
            }
            return ValDouble.create(finite(op(cur, val)));

        } catch (final RuntimeException e) {
            return ValErr.create(e.getMessage());
        }
    }

    private Val numbers(final Val current, final Val value) {
        if (isWhole(current) && isWhole(value)) {
            try {
                final Val result = longOp(current.toLong(), value.toLong());
                if (result != null) {
                    return result;
                }
            } catch (final ArithmeticException e) {
                // Math's exact methods say only "long overflow".
                return ValErr.create("long overflow".equals(e.getMessage())
                        ? "The result of " + current + " " + symbol() + " " + value + " is out of the range of a long"
                        : e.getMessage());
            }
        } else if (!isDouble(current) && !isDouble(value)) {
            final BigDecimal result = decimalOp(toDecimal(current), toDecimal(value));
            if (result != null) {
                final BigDecimal decimal = toDecimal(result);
                if (decimal == null) {
                    return ValErr.create("The result of " + current + " " + symbol() + " " + value
                                         + " doesn't fit a decimal");
                }
                return ValDecimal.create(decimal);
            }
        }
        return ValDouble.create(finite(op(toDouble(current), toDouble(value))));
    }

    /// Works out the operator on two doubles.
    ///
    /// @param cur The value so far.
    /// @param val The next value.
    /// @return The result, which is an error if it isn't finite.
    double op(final double cur, final double val) {
        return cur;
    }

    /// Works out the operator on two longs, exactly.
    ///
    /// @param cur The value so far.
    /// @param val The next value.
    /// @return The result, or `null` if the operator gives a double for longs.
    /// @throws ArithmeticException If the result is out of the range of a long, or can't be worked out.
    Val longOp(final long cur, final long val) {
        return null;
    }

    /// Works out the operator on two decimals, exactly, or to 38 digits.
    ///
    /// @param cur The value so far.
    /// @param val The next value.
    /// @return The result, or `null` if the operator gives a double for decimals.
    /// @throws ArithmeticException If the result can't be worked out.
    BigDecimal decimalOp(final BigDecimal cur, final BigDecimal val) {
        return null;
    }

    /// Gets the symbol of the operator, for an error.
    ///
    /// @return The symbol.
    String symbol() {
        return "and";
    }

    // A long or a double whose type says it is a number, and not text that may be read as one.
    private static boolean isNumber(final Val val) {
        return val.type().isNumber();
    }

    private static boolean isWhole(final Val val) {
        return val instanceof ValLong || val instanceof ValInteger || val instanceof ValShort || val instanceof ValByte;
    }

    private static boolean isDouble(final Val val) {
        return val instanceof ValDouble || val instanceof ValFloat;
    }

    private static BigDecimal toDecimal(final Val val) {
        return val instanceof final ValDecimal decimal
                ? decimal.getValue()
                : BigDecimal.valueOf(val.toLong());
    }

    // A float is the double of its shortest text, so that the float 0.1 is the double 0.1.
    private static double toDouble(final Val val) {
        return val instanceof final ValFloat number
                ? Double.parseDouble(Float.toString(number.toFloat()))
                : val.toDouble();
    }

    private static double finite(final double result) {
        if (Double.isNaN(result)) {
            throw new ArithmeticException("The result is not a number");
        } else if (Double.isInfinite(result)) {
            throw new ArithmeticException("The result is out of the range of a double");
        }
        return result;
    }

    private static String notANumber(final Val val) {
        return switch (val.type()) {
            case DATE -> "A date is not a number";
            case DATETIME -> "A datetime is not a number";
            case DURATION -> "A duration is not a number";
            default -> "A period is not a number";
        };
    }

    // Not a number, but has arithmetic of its own.
    private static boolean isTime(final Val val) {
        return Type.PERIOD.equals(val.type())
               || Type.DURATION.equals(val.type())
               || Type.DATETIME.equals(val.type())
               || Type.DATE.equals(val.type());
    }
}
