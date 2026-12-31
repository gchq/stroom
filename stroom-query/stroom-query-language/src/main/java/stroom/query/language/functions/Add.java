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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
                "datetime, duration or period. A duration, e.g. 2h or 1d, is exact time, and is added to a " +
                "datetime with no time zone, so Time + 1d is 24 hours later. A period, e.g. P1D or P1M, is a step " +
                "of the calendar: it is added to a datetime on the clock of the time zone of the query, as " +
                "addPeriod() does, so Time + P1D keeps the local time when the clocks change, and to a date on " +
                "its own days. The duration or the period can be on either side. A date and a duration are " +
                "refused, as are a number with any of them, and a period with a duration. Lists are joined, as in " +
                "['a'] + ['b'], and their values must be of one type." +
                " " + NumericFunction.TYPES_HELP,
        signatures = @FunctionSignature(
                args = @FunctionArg(
                        name = "arg",
                        description = "Field, the result of another function or a constant.",
                        argType = {ValNumber.class, ValString.class, ValDate.class, ValDateTime.class,
                                ValDuration.class, ValPeriod.class, ValList.class},
                        isVarargs = true,
                        minVarargsCount = 2)))
class Add extends NumericFunction {

    static final String NAME = "add";
    static final String ALIAS = "+";

    // Text is joined only to text.
    private static final String MIXED = "'+' joins text only to text. Use concat(), which joins values of any type, "
                                        + "or cast the text, as in toLong(x)";

    // A list is joined only to a list.
    private static final String NOT_LISTS = "'+' joins a list only to a list. Write a value in one to add it, as in "
                                            + "x + [y]";

    private final Calculator calculator;
    private final Supplier<ZoneId> zone;

    public Add(final ExpressionContext expressionContext, final String name) {
        super(name, 2, Integer.MAX_VALUE);
        calculator = Calc.create(expressionContext);
        zone = new QueryZone(expressionContext);
    }

    // Text and other values are refused together even when the type of another value isn't known, which the check of
    // NumericFunction leaves to the query.
    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        boolean text = false;
        boolean list = false;
        boolean other = false;
        for (final Param param : params) {
            final Type type = StaticTypes.valueOf(param);
            if (type != null) {
                text |= type == Type.STRING;
                list |= type == Type.LIST;
                other |= type != Type.STRING && type != Type.LIST;
            }
        }
        if (list && (text || other)) {
            throw new ParseException(NOT_LISTS, 0);
        } else if (text && other) {
            throw new ParseException(MIXED, 0);
        }
        checkConstantLists(params);
    }

    // Constant lists, as ['a'] + [1], are joined when the expression is compiled, so that one that can't be is
    // refused then.
    private void checkConstantLists(final Param[] params) throws ParseException {
        boolean anyList = false;
        final Generator[] constants = new Generator[params.length];
        for (int i = 0; i < params.length; i++) {
            if (!(params[i] instanceof final Val val)) {
                return;
            }
            anyList |= val instanceof ValList;
            constants[i] = new StaticValueGen(val);
        }
        if (anyList && createGenerator(constants).eval(null, null) instanceof final ValErr error) {
            throw new ParseException(error.getMessage(), 0);
        }
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, getCalculator(), zone);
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
        private final Supplier<ZoneId> zone;

        Gen(final Generator[] childGenerators, final Calculator calculator, final Supplier<ZoneId> zone) {
            super(childGenerators);
            this.calculator = calculator;
            this.zone = zone;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            boolean text = false;
            boolean list = false;
            boolean other = false;
            boolean hasNull = false;
            final Val[] vals = new Val[childGenerators.length];
            for (int i = 0; i < vals.length; i++) {
                final Val val = childGenerators[i].eval(storedValues, childDataSupplier);
                if (val.type().isError()) {
                    return val;
                } else if (val instanceof ValString) {
                    text = true;
                } else if (val instanceof ValList) {
                    list = true;
                } else if (val.type().isValue()) {
                    other = true;
                } else {
                    hasNull = true;
                }

                vals[i] = val;
            }

            if (list) {
                return join(vals, text || other, hasNull);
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

        // Lists are joined, into a list whose values are of one type, and null is null
        private Val join(final Val[] vals, final boolean notLists, final boolean hasNull) {
            if (notLists) {
                return ValErr.create(NOT_LISTS);
            } else if (hasNull) {
                return ValNull.INSTANCE;
            }
            final List<Val> joined = new ArrayList<>();
            for (final Val val : vals) {
                joined.addAll(((ValList) val).getValues());
            }
            final Val[] values = joined.toArray(new Val[0]);
            final ValErr error = OneType.fitAll(null, values);
            return error != null
                    ? error
                    : ValList.ofAny(Arrays.asList(values));
        }
    }
}
