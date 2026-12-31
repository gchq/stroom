/*
 * Copyright 2025 Crown Copyright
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

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = InRange.NAME,
        commonCategory = FunctionCategory.LOGIC,
        commonDescription = "Returns true if the value is between the lower and upper bounds, inclusive, as " +
                "'<=' compares them, so they must be of one kind. It is null if any of them is null.",
        commonReturnType = ValBoolean.class,
        signatures = @FunctionSignature(
                description = "Returns true if the value is between lower and upper (inclusive), as '<=' " +
                              "compares them, so they must be of one kind. It is null if any of them is null.",
                args = {
                        @FunctionArg(name = "value", argType = Val.class, description = "The value to test."),
                        @FunctionArg(name = "lower", argType = Val.class, description = "The lower bound."),
                        @FunctionArg(name = "upper", argType = Val.class, description = "The upper bound.")
                }
        )
)
public class InRange extends AbstractManyChildFunction {

    static final String NAME = "inRange";

    private final Supplier<ZoneId> zone;

    public InRange(final ExpressionContext expressionContext, final String name) {
        super(name, 3, 3);
        zone = new QueryZone(expressionContext);
    }

    // Values of different kinds, or that have no order, and a written null, are refused when compiled.
    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        StaticTypes.checkNotComparedWithNull(params);
        StaticTypes.checkComparable(params, true);
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, zone);
    }


    // --------------------------------------------------------------------------------


    // The first error of the three is the result, then null if any is null, then an error if they are of different
    // kinds, whose types weren't known when the expression was compiled, as '<=' gives.
    private static final class Gen extends AbstractManyChildGenerator {

        private final Supplier<ZoneId> zone;

        Gen(final Generator[] childGenerators, final Supplier<ZoneId> zone) {
            super(childGenerators);
            this.zone = zone;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val value = childGenerators[0].eval(storedValues, childDataSupplier);
            final Val lower = childGenerators[1].eval(storedValues, childDataSupplier);
            final Val upper = childGenerators[2].eval(storedValues, childDataSupplier);
            for (final Val val : new Val[]{value, lower, upper}) {
                if (val.type().isError()) {
                    return val;
                }
            }
            Val notComparable = Compare.notComparable(value, lower, true);
            if (notComparable == null) {
                notComparable = Compare.notComparable(value, upper, true);
            }
            if (notComparable == null) {
                notComparable = Compare.notComparable(lower, upper, true);
            }
            if (notComparable != null) {
                return notComparable;
            }
            try {
                return ValBoolean.create(Compare.order(value, lower, zone) >= 0
                                         && Compare.order(value, upper, zone) <= 0);
            } catch (final DateTimeException e) {
                // The time zone of the query, that a date is compared with a datetime in, can't be used.
                return ValErr.create(e.getMessage());
            }
        }
    }
}
