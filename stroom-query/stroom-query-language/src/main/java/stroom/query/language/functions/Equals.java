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

import java.util.Objects;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Equals.NAME,
        aliases = {Equals.ALIAS, Equals.SHORT_ALIAS},
        commonCategory = FunctionCategory.LOGIC,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the two values are equal even if the types are not.",
        signatures = @FunctionSignature(
                description = "Tests the equality of two values. It will attempt to convert the parameters " +
                        "to the type of the first parameter, e.g. equals(123, \"123\") returns true.",
                args = {
                        @FunctionArg(
                                name = "arg1",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "arg2",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class)}))
class Equals extends AbstractEqualityFunction {

    static final String NAME = "=";
    static final String ALIAS = "equals";
    static final String SHORT_ALIAS = "eq";
    private static final EqualsEvaluator EVALUATOR = new EqualsEvaluator();

    public Equals(final String name) {
        super(name, NAME);
    }

    /// Compares two values as `=` does, with its checks of what can be compared.
    ///
    /// @param a A value, which is not an error.
    /// @param b Another, which is not an error.
    /// @return True or false, or an error if they can't be compared.
    static Val equal(final Val a, final Val b) {
        final Val first = DateArithmetic.readPeriodFor(b, a);
        final Val second = DateArithmetic.readPeriodFor(first, b);
        final ValErr notComparable = DateArithmetic.checkEquality(first, second);
        return notComparable != null
                ? notComparable
                : EVALUATOR.evaluate(first, second);
    }

    @Override
    Evaluator createEvaluator() {
        return EVALUATOR;
    }

    @Override
    boolean isOrdering() {
        return false;
    }


    // --------------------------------------------------------------------------------


    private static class EqualsEvaluator extends Evaluator {

        @Override
        protected Val evaluate(final Val a, final Val b) {
            if (Objects.equals(a, b)) {
                return ValBoolean.TRUE;
            }

            final int compareResult = ValComparators.GENERIC_CASE_SENSITIVE_COMPARATOR.compare(a, b);
            return compareResult == 0
                    ? ValBoolean.TRUE
                    : ValBoolean.FALSE;
        }
    }
}
