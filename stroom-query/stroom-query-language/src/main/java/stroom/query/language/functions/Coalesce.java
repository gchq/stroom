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

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Coalesce.NAME,
        commonCategory = FunctionCategory.LOGIC,
        commonReturnType = Val.class,
        commonReturnDescription = "The first value that is not null, or null if every value is.",
        signatures = @FunctionSignature(
                description = "Gives the first of its values that is not null, as in SQL and Kusto: " +
                              "coalesce(Name, Id, 'unknown'). The values after it aren't worked out, so can't be " +
                              "an error, and an error before it is that error. " + OneType.HELP,
                args = @FunctionArg(
                        name = "value",
                        description = "Field, the result of another function or a constant.",
                        argType = Val.class,
                        isVarargs = true,
                        minVarargsCount = 2)))
class Coalesce extends AbstractManyChildFunction {

    static final String NAME = "coalesce";
    private final Supplier<ZoneId> zone;
    private OneType oneType;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, whose time zone a date widens to a datetime in.
    /// @param name              The name the function was called by.
    public Coalesce(final ExpressionContext expressionContext, final String name) {
        super(name, 2, Integer.MAX_VALUE);
        zone = new QueryZone(expressionContext);
    }

    @Override
    public void setParams(final Param[] given) throws ParseException {
        oneType = OneType.of(name, given, zone);
        final Param[] params = new Param[given.length];
        for (int i = 0; i < given.length; i++) {
            params[i] = oneType.fitConstant(given[i]);
        }
        super.setParams(params);
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, oneType);
    }

    // The one type of what it is given, or for a column the type of the column.
    @Override
    Type resultType() {
        return OneType.staticType(params);
    }

    private static final class Gen extends AbstractManyChildGenerator {

        private final OneType oneType;

        Gen(final Generator[] childGenerators, final OneType oneType) {
            super(childGenerators);
            this.oneType = oneType;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            for (final Generator generator : childGenerators) {
                final Val val = generator.eval(storedValues, childDataSupplier);
                if (!val.type().isNull()) {
                    return oneType.fit(val);
                }
            }
            return ValNull.INSTANCE;
        }
    }
}
