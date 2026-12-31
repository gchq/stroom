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
        name = Divide.NAME,
        aliases = Divide.ALIAS,
        commonCategory = FunctionCategory.MATHEMATICS,
        commonReturnType = Val.class,
        commonReturnDescription = "The value of arg1 divided by arg2.",
        commonDescription = "The value of arg1 divided by arg2. If more than two arguments are supplied then " +
                "it will divide by each argument in turn, e.g. divide(1000, 10, 5, 2) returns 10. " +
                "Can be expressed as '${field1}/${field2}'. A duration divided by a number is a duration, rounded " +
                "to the nanosecond, and a duration divided by a duration is a number, e.g. '${elapsed}/1h' is a " +
                "number of hours. A period is not divided, and nothing is divided by one." +
                " Longs give a double, so 5 / 2 is 2.5: use div() for whole division. A decimal with a decimal " +
                "or a whole number gives a decimal, to 38 digits.",
        signatures = @FunctionSignature(
                args = @FunctionArg(
                        name = "arg",
                        description = "Field, the result of another function or a constant.",
                        argType = {ValNumber.class, ValDuration.class},
                        isVarargs = true,
                        minVarargsCount = 2)))
class Divide extends NumericFunction {

    static final String NAME = "/";
    static final String ALIAS = "divide";
    private static final Calc CALC = new Calc();

    public Divide(final String name) {
        super(name, 2, Integer.MAX_VALUE);
    }

    @Override
    protected Calculator getCalculator() {
        return CALC;
    }

    static class Calc extends Calculator {

        @Override
        Val calc(final Val current, final Val value) {
            if (!current.type().isValue() || !value.type().isValue()) {
                return super.calc(current, value);
            }
            try {
                final Val result = DateArithmetic.divide(current, value);
                return result != null
                        ? result
                        : super.calc(current, value);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }

        // Longs give a double, so 5 / 2 is 2.5. div() is whole division.
        @Override
        double op(final double cur, final double val) {
            if (val == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            return cur / val;
        }

        @Override
        BigDecimal decimalOp(final BigDecimal cur, final BigDecimal val) {
            if (val.signum() == 0) {
                throw new ArithmeticException("Can't divide by zero");
            }
            return cur.divide(val, DECIMAL_CONTEXT);
        }

        @Override
        String symbol() {
            return "/";
        }
    }
}
