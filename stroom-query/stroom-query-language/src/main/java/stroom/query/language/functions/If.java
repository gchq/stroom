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
import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = If.NAME,
        commonCategory = FunctionCategory.LOGIC,
        commonReturnType = Val.class,
        commonReturnDescription = "If condition is true, the value of the 2nd parameter else the value of the 3rd " +
                "parameter, of the one type of both.",
        signatures = @FunctionSignature(
                description = "Tests if the 1st parameter is true and if so returns parameter 2 else it returns " +
                        "parameter 3, as it does if the 1st is null. Only the one it returns is worked out. " +
                OneType.HELP,
                args = {
                        @FunctionArg(
                                name = "condition",
                                description = "A field, function or constant that evaluates to a boolean.",
                                argType = ValBoolean.class),
                        @FunctionArg(
                                name = "valueIfTrue",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "valueIfFalse",
                                description = "Field, the result of another function or a constant.",
                                argType = Val.class)}))
class If extends AbstractManyChildFunction {

    static final String NAME = "if";
    private final Supplier<ZoneId> zone;
    private Generator gen;
    private boolean simple;
    private OneType oneType;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, whose time zone a date widens to a datetime in.
    /// @param name              The name the function was called by.
    public If(final ExpressionContext expressionContext, final String name) {
        super(name, 3, 3);
        zone = new QueryZone(expressionContext);
    }

    @Override
    public void setParams(final Param[] given) throws ParseException {
        Param[] params = given;
        if (params.length == 3) {
            oneType = OneType.of(name, new Param[]{params[1], params[2]}, zone);
            params = new Param[]{params[0], oneType.fitConstant(params[1]), oneType.fitConstant(params[2])};
        }
        super.setParams(params);

        // See if this is a static computation.
        simple = true;
        for (final Param param : params) {
            if (!(param instanceof Val)) {
                simple = false;
                break;
            }
        }

        if (params[0] instanceof final Val val && val.type().isValue()) {
            final Boolean condition = val.toBoolean();
            if (condition == null) {
                throw new ParseException("Expecting a condition for first argument of '" + name + "' function", 0);
            }
        }

        if (simple) {
            // Static computation, in which a null condition gives the third.
            final Boolean condition = ((Val) params[0]).toBoolean();
            gen = new StaticValueGen((Val) (Boolean.TRUE.equals(condition)
                    ? params[1]
                    : params[2]));
        }
    }

    @Override
    public Generator createGenerator() {
        if (gen != null) {
            return gen;
        }
        return super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, oneType);
    }

    @Override
    public boolean hasAggregate() {
        if (simple) {
            return false;
        }
        return super.hasAggregate();
    }

    private static final class Gen extends AbstractManyChildGenerator {

        private final OneType oneType;

        Gen(final Generator[] childGenerators, final OneType oneType) {
            super(childGenerators);
            this.oneType = oneType;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val val = childGenerators[0].eval(storedValues, childDataSupplier);
            if (val.type().isError()) {
                return val;
            } else if (val.type().isNull()) {
                // A null condition isn't true, so gives the third.
                return oneType.fit(childGenerators[2].eval(storedValues, childDataSupplier));
            }

            try {
                final Boolean condition = val.toBoolean();
                if (condition == null) {
                    return ValErr.create("Expecting a condition");
                }
                // Only the branch that is given is worked out.
                return oneType.fit(childGenerators[condition
                        ? 1
                        : 2].eval(storedValues, childDataSupplier));
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
