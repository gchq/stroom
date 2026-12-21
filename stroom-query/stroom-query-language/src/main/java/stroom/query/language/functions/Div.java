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

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Div.NAME,
        commonCategory = FunctionCategory.MATHEMATICS,
        commonReturnType = ValNumber.class,
        commonReturnDescription = "The whole number of times that the divisor goes into the dividend.",
        commonDescription = "Divides one number by another and drops the fraction, towards zero, so div(7, 2) is 3 " +
                            "and div(-7, 2) is -3. Longs give a long, exactly, a decimal a decimal and a double a " +
                            "double. With %, a = div(a, b) * b + a % b. Dividing by zero is an error. Use / for a " +
                            "division that keeps the fraction.",
        signatures = @FunctionSignature(
                args = {
                        @FunctionArg(
                                name = "dividend",
                                description = "The number to divide.",
                                argType = ValNumber.class),
                        @FunctionArg(
                                name = "divisor",
                                description = "The number to divide it by.",
                                argType = ValNumber.class)}))
class Div extends NumericFunction {

    static final String NAME = "div";
    private static final Calc CALC = new Calc();

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public Div(final String name) {
        super(name, 2, 2);
    }

    @Override
    protected Calculator getCalculator() {
        return CALC;
    }

    // --------------------------------------------------------------------------------

    private static final class Calc extends Calculator {

        @Override
        Val calc(final Val current, final Val value) {
            // A datetime, duration or period has no whole division.
            if (current.type().isValue() && value.type().isValue()
                && !(current.type().isNumber() && value.type().isNumber())) {
                return ValErr.create("Can't divide " + Casts.lowerArticle(current.type()) + " by "
                                     + Casts.lowerArticle(value.type()) + " with div(), which is for numbers");
            }
            return super.calc(current, value);
        }

        @Override
        double op(final double cur, final double val) {
            if (val == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            // From the remainder, so that a = div(a, b) * b + a % b: 1.0 / 0.1 rounds up to 10, but 1.0 % 0.1 is
            // 0.0999..., so the whole quotient is 9.
            return Math.rint((cur - cur % val) / val);
        }

        @Override
        Val longOp(final long cur, final long val) {
            if (val == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            // Only the smallest long divided by -1 is out of range.
            return ValLong.create(Math.divideExact(cur, val));
        }

        @Override
        BigDecimal decimalOp(final BigDecimal cur, final BigDecimal val) {
            if (val.signum() == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            return cur.divideToIntegralValue(val);
        }

        @Override
        String symbol() {
            return "div";
        }
    }
}
