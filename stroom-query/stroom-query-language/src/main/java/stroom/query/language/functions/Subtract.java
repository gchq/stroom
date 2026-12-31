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
import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Subtract.NAME,
        aliases = Subtract.ALIAS,
        commonCategory = FunctionCategory.MATHEMATICS,
        commonReturnType = Val.class,
        commonReturnDescription = "The result of subtracting each argument from the last argument or result of the " +
                "last subtraction.",
        commonDescription = "Subtracts arg2 from arg1. Minimum of two arguments. If more than two arguments are " +
                "supplied then each argument is subtracted from the previous result, e.g. subtract(10, 5, 2) " +
                "returns 3. Can be expressed as '${field1}-${field2}'. A datetime minus a datetime is a duration, " +
                "the exact time between them, and a date minus a date is a period of days. A duration, e.g. 2h, " +
                "is taken from a datetime exactly, and a period, e.g. P1D or P1M, from a datetime on the clock of " +
                "the time zone of the query, as addPeriod() does, and from a date on its own days. A date and a " +
                "duration are refused, and so are a date with a datetime: write Time - startOfDay(Day) or " +
                "date(Time) - Day. Text is not a date: write a day as date('2024-07-03')." +
                " " + NumericFunction.TYPES_HELP,
        signatures = @FunctionSignature(
                args = @FunctionArg(
                        name = "arg",
                        description = "Field, the result of another function or a constant.",
                        argType = {ValNumber.class, ValDate.class, ValDateTime.class, ValDuration.class,
                                ValPeriod.class},
                        isVarargs = true,
                        minVarargsCount = 2)))
class Subtract extends NumericFunction {

    static final String NAME = "-";
    static final String ALIAS = "subtract";

    private final Calculator calculator;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, such as the time zone of the query.
    /// @param name              The name the function was called by.
    public Subtract(final ExpressionContext expressionContext, final String name) {
        super(name, 2, Integer.MAX_VALUE);
        calculator = new Calc(expressionContext);
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, getCalculator());
    }

    @Override
    protected Calculator getCalculator() {
        return calculator;
    }

    private static final class Calc extends Calculator {

        private final Supplier<ZoneId> zone;

        private Calc(final ExpressionContext expressionContext) {
            zone = new QueryZone(expressionContext);
        }

        @Override
        Val calc(final Val current, final Val value) {
            if (!current.type().isValue() || !value.type().isValue()) {
                return super.calc(current, value);
            }
            try {
                final Val result = DateArithmetic.subtract(current, value, zone);
                return result != null
                        ? result
                        : super.calc(current, value);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }

        @Override
        double op(final double cur, final double val) {
            return cur - val;
        }

        @Override
        Val longOp(final long cur, final long val) {
            return ValLong.create(Math.subtractExact(cur, val));
        }

        @Override
        BigDecimal decimalOp(final BigDecimal cur, final BigDecimal val) {
            return cur.subtract(val);
        }

        @Override
        String symbol() {
            return "-";
        }
    }
}
