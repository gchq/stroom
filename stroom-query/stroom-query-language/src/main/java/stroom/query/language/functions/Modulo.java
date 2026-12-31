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

import java.math.BigDecimal;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Modulo.NAME,
        aliases = {
                Modulo.ALIAS1,
                Modulo.ALIAS2},
        commonCategory = FunctionCategory.MATHEMATICS,
        commonReturnType = Val.class,
        signatures = @FunctionSignature(
                description = "Calculates the modulus after dividing the dividend by the divisor. If more than one " +
                        "divisor is provided then the each subsequent divisor will be used to calculate the modulus " +
                        "using the previous result as the dividend, e.g. " + Modulo.ALIAS2 + "(100, 30, 4) " +
                        "returns 2, i.e. (100 % 30) % 4. The remainder of a duration divided by a duration is a " +
                        "duration, with the sign of the first, e.g. 100m % 1h is 40m. A duration with a number " +
                        "is refused: give the number a unit, as in Elapsed % (n * 1ms).",
                returnDescription = "The remainder (modulus) after dividing the dividend by the divisor." +
                        " The result has the sign of the number before it, so a = div(a, b) * b + a % b. " +
                        NumericFunction.TYPES_HELP,
                args = {
                        @FunctionArg(
                                name = "dividend",
                                description = "The number or duration to divide by the divisor.",
                                argType = {ValNumber.class, ValDuration.class}),
                        @FunctionArg(
                                name = "divisor",
                                description = "The number or duration to divide the dividend by.",
                                argType = {ValNumber.class, ValDuration.class},
                                isVarargs = true,
                                minVarargsCount = 1)
                }))
class Modulo extends NumericFunction {

    static final String NAME = "%";
    static final String ALIAS1 = "mod";
    static final String ALIAS2 = "modulo";
    private static final Calc CALC = new Calc();

    public Modulo(final String name) {
        super(name, 2, Integer.MAX_VALUE);
    }

    @Override
    protected Calculator getCalculator() {
        return CALC;
    }

    static class Calc extends Calculator {

        @Override
        Val calc(final Val current, final Val value) {
            try {
                final Val result = DateArithmetic.modulo(current, value);
                return result != null
                        ? result
                        : super.calc(current, value);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }

        // The sign of the number before it, so that a = div(a, b) * b + a % b.
        @Override
        double op(final double cur, final double val) {
            if (val == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            return cur % val;
        }

        @Override
        Val longOp(final long cur, final long val) {
            if (val == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            return ValLong.create(cur % val);
        }

        @Override
        BigDecimal decimalOp(final BigDecimal cur, final BigDecimal val) {
            if (val.signum() == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            return cur.remainder(val);
        }

        @Override
        String symbol() {
            return "%";
        }
    }
}
