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
        name = Multiply.NAME,
        aliases = Multiply.ALIAS,
        commonCategory = FunctionCategory.MATHEMATICS,
        commonReturnType = Val.class,
        commonReturnDescription = "The value of arg1 multiplied by arg2.",
        commonDescription = "The value of arg1 multiplied by arg2. If more than two arguments are supplied then " +
                "it will multiply by each argument in turn, e.g. multiply(10, 5, 2) returns 100. Can be expressed as " +
                "'${field1}*${field2}'. A duration can be multiplied by a number, and is rounded to the " +
                "nanosecond. A period is multiplied by a whole number only, each of its parts, so 3 * P1M3D is " +
                "P3M9D. The duration or the period can be on either side." +
                " " + NumericFunction.TYPES_HELP,
        signatures = @FunctionSignature(
                args = @FunctionArg(
                        name = "arg",
                        description = "Field, the result of another function or a constant.",
                        argType = {ValNumber.class, ValDuration.class, ValPeriod.class},
                        isVarargs = true,
                        minVarargsCount = 2)))
class Multiply extends NumericFunction {

    static final String NAME = "*";
    static final String ALIAS = "multiply";
    private static final Calc CALC = new Calc();

    public Multiply(final String name) {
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
                final Val result = DateArithmetic.multiply(current, value);
                return result != null
                        ? result
                        : super.calc(current, value);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }

        @Override
        double op(final double cur, final double val) {
            return cur * val;
        }

        @Override
        Val longOp(final long cur, final long val) {
            return ValLong.create(Math.multiplyExact(cur, val));
        }

        @Override
        BigDecimal decimalOp(final BigDecimal cur, final BigDecimal val) {
            return cur.multiply(val);
        }

        @Override
        String symbol() {
            return "*";
        }
    }
}
