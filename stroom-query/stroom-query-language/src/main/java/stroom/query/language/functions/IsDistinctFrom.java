/*
 * Copyright 2026 Crown Copyright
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
import java.time.ZoneId;
import java.util.function.Supplier;

/// `a is distinct from b`: as `!=`, but true or false for nulls, with two nulls the same.
@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = IsDistinctFrom.NAME,
        commonCategory = FunctionCategory.LOGIC,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the values are not equal, or only one of them is null.",
        signatures = @FunctionSignature(
                description = "Tests whether two values differ, as '!=' does, but with a null the same as a null "
                              + "and different from any value, so that it is never null. It is written "
                              + "a is distinct from b, and a is not distinct from b is its opposite.",
                args = {
                        @FunctionArg(
                                name = "arg1",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "arg2",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class)}))
class IsDistinctFrom extends AbstractManyChildFunction {

    static final String NAME = "isDistinctFrom";

    private final Supplier<ZoneId> zone;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, in whose time zone a date is compared with a datetime.
    /// @param name              The name the function is called by.
    public IsDistinctFrom(final ExpressionContext expressionContext, final String name) {
        super(name, 2, 2);
        zone = new QueryZone(expressionContext);
    }

    // Values of different kinds are refused when compiled, as for '!='.
    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        StaticTypes.checkComparable(params, false);
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, zone);
    }

    @Override
    public void appendString(final StringBuilder sb) {
        appendParam(sb, params[0]);
        sb.append(" is distinct from ");
        appendParam(sb, params[1]);
    }


    // --------------------------------------------------------------------------------


    // An error in either is the result, the first first. Two nulls are the same, and a null differs from a value.
    private static final class Gen extends AbstractManyChildGenerator {

        private final Supplier<ZoneId> zone;

        Gen(final Generator[] childGenerators, final Supplier<ZoneId> zone) {
            super(childGenerators);
            this.zone = zone;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val a = childGenerators[0].eval(storedValues, childDataSupplier);
            final Val b = childGenerators[1].eval(storedValues, childDataSupplier);
            if (a.type().isError()) {
                return a;
            } else if (b.type().isError()) {
                return b;
            } else if (a.type().isNull() || b.type().isNull()) {
                return ValBoolean.create(a.type().isNull() != b.type().isNull());
            }
            final Val equal = Compare.equal(a, b, zone);
            return equal.type().isError()
                    ? equal
                    : ValBoolean.create(!equal.toBoolean());
        }
    }
}
