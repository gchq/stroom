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

import java.text.ParseException;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.function.Supplier;

abstract class AbstractEqualityFunction extends AbstractManyChildFunction {

    private static final ValErr CHILD_ERROR = ValErr.create("Error evaluating child generator");

    private final boolean usingOperator;
    private final Supplier<ZoneId> zone;

    AbstractEqualityFunction(final ExpressionContext expressionContext, final String name, final String operator) {
        super(name, 2, 2);
        usingOperator = operator.equals(name);
        zone = new QueryZone(expressionContext);
    }

    // Values of different kinds, or that have no order when it is asked for, and a written null, are refused when
    // compiled.
    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        StaticTypes.checkNotComparedWithNull(params);
        StaticTypes.checkComparable(params, isOrdering());
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, this);
    }

    /// Tests two values that can be compared, as [Compare] does.
    ///
    /// @param a    A value, which is not null or an error.
    /// @param b    Another, of the same kind.
    /// @param zone The time zone of the query, in which a date is compared with a datetime.
    /// @return The result of the comparison.
    abstract boolean test(Val a, Val b, Supplier<ZoneId> zone);

    /// Tells whether the function tests which value is the greater, rather than whether they are equal.
    ///
    /// @return True if it does.
    boolean isOrdering() {
        return true;
    }

    @Override
    public void appendString(final StringBuilder sb) {
        if (usingOperator) {
            appendParams(sb);
        } else {
            super.appendString(sb);
        }
    }

    @Override
    protected void appendParams(final StringBuilder sb) {
        if (usingOperator) {
            if (params != null) {
                for (int i = 0; i < params.length; i++) {
                    final Param param = params[i];
                    appendParam(sb, param);
                    if (i < params.length - 1) {
                        sb.append(name);
                    }
                }
            }
        } else {
            super.appendParams(sb);
        }
    }


    // --------------------------------------------------------------------------------


    // An error in either value is the result, the first first, and then a null in either, so that both are always
    // worked out. Values of two kinds, whose types weren't known when the expression was compiled, are an error.
    private static final class Gen extends AbstractManyChildGenerator {

        private final AbstractEqualityFunction function;

        Gen(final Generator[] childGenerators, final AbstractEqualityFunction function) {
            super(childGenerators);
            this.function = function;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val[] values = new Val[childGenerators.length];

            for (int i = 0; i < childGenerators.length; i++) {
                final Val val;
                try {
                    val = childGenerators[i].eval(storedValues, childDataSupplier);
                } catch (final RuntimeException e) {
                    return CHILD_ERROR;
                }

                values[i] = val;
            }

            final Val notComparable = Compare.notComparable(values[0], values[1], function.isOrdering());
            if (notComparable != null) {
                return notComparable;
            }
            try {
                return ValBoolean.create(function.test(values[0], values[1], function.zone));
            } catch (final DateTimeException e) {
                // The time zone of the query, that a date is compared with a datetime in, can't be used.
                return ValErr.create(e.getMessage());
            }
        }
    }
}
