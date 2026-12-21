/*
 * Copyright 2016 Crown Copyright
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

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Sum.NAME,
        commonReturnType = Val.class,
        commonReturnDescription = "Sum of all values. Whole numbers give a long, exactly, and one that is out of "
                                  + "range is an error. A decimal with a decimal or a whole number gives a decimal, "
                                  + "and a double with any number gives a double. Durations give a duration.",
        signatures = {
                @FunctionSignature(
                        category = FunctionCategory.AGGREGATE,
                        description = "Determines the sum of the value of expression across all grouped records. " +
                                      "Nulls are ignored and a boolean gives an error.",
                        args = @FunctionArg(
                                name = "expression",
                                description = "Grouped field or the result of another function",
                                argType = {ValNumber.class, ValDate.class, ValDateTime.class, ValDuration.class,
                                        ValPeriod.class})),
                @FunctionSignature(
                        category = FunctionCategory.MATHEMATICS,
                        description = "Determines the sum of all the arguments. " +
                                      "Nulls are ignored and a boolean gives an error.",
                        args = @FunctionArg(
                                name = "arg",
                                description = "Field, the result of another function or a constant.",
                                argType = {ValNumber.class, ValDate.class, ValDateTime.class, ValDuration.class,
                                        ValPeriod.class},
                                isVarargs = true,
                                minVarargsCount = 2))
        })
class Sum extends AbstractAggregateFunction {

    static final String NAME = "sum";

    private final Calc calc;

    public Sum(final ExpressionContext expressionContext, final String name) {
        this(expressionContext, name, new Calc(expressionContext));
    }

    private Sum(final ExpressionContext expressionContext, final String name, final Calc calc) {
        super(expressionContext, name, calc);
        this.calc = calc;
    }

    // What its values add up to, worked out for a value of each type, as for '+'. A sum of
    // one value is of the values of a column, so has their type. Any type if the type of a value isn't known, or if
    // the values can't be added, which is an error for the row.
    @Override
    Type resultType() {
        Val result = null;
        for (final Param param : params) {
            final Val sample = StaticTypes.sample(StaticTypes.of(param));
            if (sample == null) {
                return null;
            }
            try {
                result = result == null
                        ? sample
                        : calc.calc(result, sample);
            } catch (final RuntimeException e) {
                return null;
            }
        }
        return result == null || result.type().isError()
                ? null
                : StaticTypes.of(result);
    }

    // --------------------------------------------------------------------------------


    private static final class Calc extends Add.Calc {

        private Calc(final ExpressionContext expressionContext) {
            super(new QueryZone(expressionContext));
        }

        @Override
        Val calc(final Val current, final Val value) {
            // As for the + operator, a boolean is not a number, and nor is a date, an IP address, a list or JSON.
            // Text is still allowed as it may hold a number.
            if (Type.BOOLEAN.equals(value.type())
                || Type.DATE.equals(value.type())
                || Type.IP.equals(value.type())
                || Type.LIST.equals(value.type())
                || Type.JSON.equals(value.type())) {
                return current.type().isError()
                        ? current
                        : NumericFunction.getResultForNonNumber(value);
            }
            return super.calc(current, value);
        }
    }
}
