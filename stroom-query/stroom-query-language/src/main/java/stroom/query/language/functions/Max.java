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

import java.text.ParseException;
import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Max.NAME,
        commonReturnType = Val.class,
        commonReturnDescription = "The largest value of all values.",
        signatures = {
                @FunctionSignature(
                        category = FunctionCategory.AGGREGATE,
                        description = "Determines the maximum value across all grouped records.",
                        args = @FunctionArg(
                                name = "values",
                                description = "Grouped field or the result of another function",
                                argType = Val.class)),
                @FunctionSignature(
                        category = FunctionCategory.MATHEMATICS,
                        description = "Determines the maximum value from all the arguments. Nulls are left out, and " +
                                      "the result is null only if every value is. " + OneType.HELP,
                        args = @FunctionArg(
                                name = "arg",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class,
                                isVarargs = true,
                                minVarargsCount = 2))
        })
class Max extends AbstractAggregateFunction {

    static final String NAME = "max";

    private final Supplier<ZoneId> zone;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, whose time zone a date widens to a datetime in.
    /// @param name              The name the function was called by.
    public Max(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, new Calc());
        zone = new QueryZone(expressionContext);
    }

    // Constants given as arguments are of one type, and a whole number written in the expression is a long.
    @Override
    public void setParams(final Param[] given) throws ParseException {
        if (given.length < 2) {
            super.setParams(given);
            return;
        }
        final OneType oneType = OneType.of(name, given, zone);
        final Param[] params = new Param[given.length];
        for (int i = 0; i < given.length; i++) {
            params[i] = oneType.fitConstant(given[i]);
        }
        super.setParams(params);
    }

    // The values of a row given as arguments are of one type. Those of a column, which has one type, are as they are.
    @Override
    ValErr prepare(final Val[] vals) {
        return OneType.fitAll(name, vals, zone);
    }


    // The one type of what it is given, or for a column the type of the column.
    @Override
    Type resultType() {
        return OneType.staticType(params);
    }

    // --------------------------------------------------------------------------------


    static class Calc extends Calculator {

        @Override
        Val calc(final Val current, final Val nextValue) {
            try {
                final Val value = DateArithmetic.toOrdered(nextValue);
                if (value.type().isError() ||
                        current.type().isNull()) {
                    return value;
                } else if (current.type().isError() || value.type().isNull()) {
                    // A null sorts after everything else, but it is not the largest value.
                    return current;
                }

                if (ValComparators.GENERIC_CASE_SENSITIVE_COMPARATOR.compare(current, value) < 0) {
                    return value;
                }
                return current;

            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
