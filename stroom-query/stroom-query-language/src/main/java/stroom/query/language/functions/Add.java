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

import stroom.query.language.functions.ref.StoredValues;

import java.math.BigDecimal;
import java.text.ParseException;
import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Add.NAME,
        aliases = Add.ALIAS,
        commonCategory = FunctionCategory.MATHEMATICS,
        commonReturnType = Val.class,
        commonReturnDescription = "The sum of all values",
        commonDescription = "Adds the value of all arguments together. Minimum of two arguments. Can be expressed as " +
                "'${field1}+${field2}'. Text is joined to text, and to nothing else: 'a' + 5 is refused, as text " +
                "is only read as a number by a cast such as toLong(x), and concat() joins values of any type. " +
                "Returns null if any argument is null, or an error if any argument is not a number, date, " +
                "datetime, duration or period. A duration, e.g. 2h, or a period, e.g. 1d or 1M, can be added to " +
                "a date. A period is added on the calendar in the time zone of the query, so adding 1d keeps the " +
                "local time when the clocks change, and adding 24h does not." +
                " " + NumericFunction.TYPES_HELP,
        signatures = @FunctionSignature(
                args = @FunctionArg(
                        name = "arg",
                        description = "Field, the result of another function or a constant.",
                        argType = {ValNumber.class, ValString.class, ValDate.class, ValDateTime.class,
                                ValDuration.class, ValPeriod.class},
                        isVarargs = true,
                        minVarargsCount = 2)))
class Add extends NumericFunction {

    static final String NAME = "add";
    static final String ALIAS = "+";

    // Text is joined only to text.
    private static final String MIXED = "'+' joins text only to text. Use concat(), which joins values of any type, "
                                        + "or cast the text, as in toLong(x)";

    private final Calculator calculator;

    public Add(final ExpressionContext expressionContext, final String name) {
        super(name, 2, Integer.MAX_VALUE);
        calculator = Calc.create(expressionContext);
    }

    // Text and other values are refused together even when the type of another value isn't known, which the check of
    // NumericFunction leaves to the query.
    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        boolean text = false;
        boolean other = false;
        for (final Param param : params) {
            final Type type = StaticTypes.valueOf(param);
            if (type != null) {
                text |= type == Type.STRING;
                other |= type != Type.STRING;
            }
        }
        if (text && other) {
            throw new ParseException(MIXED, 0);
        }
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, getCalculator());
    }

    @Override
    protected Calculator getCalculator() {
        return calculator;
    }

    static class Calc extends Calculator {

        private final Supplier<ZoneId> zone;

        /// Makes a calculator.
        ///
        /// @param zone Gets the time zone that periods are added in.
        Calc(final Supplier<ZoneId> zone) {
            this.zone = zone;
        }

        /// Creates a calculator for an expression that adds values together.
        ///
        /// @param expressionContext The context of the expression, whose time zone periods are added in.
        /// @return The calculator.
        static Calc create(final ExpressionContext expressionContext) {
            return new Calc(new QueryZone(expressionContext));
        }

        /// Creates a calculator for a function that totals the values of a column. Datetimes are not totalled: an
        /// average of them is kept as their mean.
        ///
        /// @param expressionContext The context of the expression, whose time zone periods are added in.
        /// @return The calculator.
        static Calc createForSum(final ExpressionContext expressionContext) {
            return create(expressionContext);
        }

        @Override
        Val calc(final Val current, final Val value) {
            if (!current.type().isValue() || !value.type().isValue()) {
                return super.calc(current, value);
            }
            try {
                final Val result = DateArithmetic.add(current, value, zone);
                return result != null
                        ? result
                        : super.calc(current, value);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }

        @Override
        double op(final double cur, final double val) {
            return cur + val;
        }

        @Override
        Val longOp(final long cur, final long val) {
            return ValLong.create(Math.addExact(cur, val));
        }

        @Override
        BigDecimal decimalOp(final BigDecimal cur, final BigDecimal val) {
            return cur.add(val);
        }

        @Override
        String symbol() {
            return "+";
        }
    }

    private static final class Gen extends AbstractManyChildGenerator {

        private final Calculator calculator;

        Gen(final Generator[] childGenerators, final Calculator calculator) {
            super(childGenerators);
            this.calculator = calculator;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            boolean text = false;
            boolean other = false;
            boolean hasNull = false;
            final Val[] vals = new Val[childGenerators.length];
            for (int i = 0; i < vals.length; i++) {
                final Val val = childGenerators[i].eval(storedValues, childDataSupplier);
                if (val.type().isError()) {
                    return val;
                } else if (val instanceof ValString) {
                    text = true;
                } else if (val.type().isValue()) {
                    other = true;
                } else {
                    hasNull = true;
                }

                vals[i] = val;
            }

            // Text is joined to text, and null is null, as concat() is for leaving nulls out.
            if (text) {
                if (other) {
                    return ValErr.create(MIXED);
                } else if (hasNull) {
                    return ValNull.INSTANCE;
                }
                final StringBuilder sb = new StringBuilder();
                for (final Val val : vals) {
                    sb.append(val);
                }
                return ValString.create(sb.toString());
            }

            return calculate(vals, calculator);
        }
    }
}
