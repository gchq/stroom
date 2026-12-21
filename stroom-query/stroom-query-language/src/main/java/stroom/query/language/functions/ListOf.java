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
import java.util.Arrays;
import java.util.function.Supplier;

/// A list written in an expression, as `['a', 'b']`. Its values are of one type, with the widening of arithmetic, or
/// null, as the branches of `if()` are, and a value of a row that doesn't fit the others is an error for the row.
@ArchitecturalFunction
class ListOf extends AbstractManyChildFunction {

    private final Supplier<ZoneId> zone;
    private OneType oneType;
    private Val constant;

    /// Creates the list.
    ///
    /// @param expressionContext The context, whose time zone a date widens to a datetime in.
    ListOf(final ExpressionContext expressionContext) {
        super("", 0, Integer.MAX_VALUE);
        zone = new QueryZone(expressionContext);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        oneType = OneType.of(null, params, zone);
        final Param[] fitted = new Param[params.length];
        boolean allConstant = true;
        for (int i = 0; i < params.length; i++) {
            fitted[i] = oneType.fitConstant(params[i]);
            if (fitted[i] instanceof final ValErr error) {
                throw new ParseException(error.getMessage(), 0);
            }
            allConstant &= fitted[i] instanceof Val;
        }
        super.setParams(fitted);
        if (allConstant) {
            constant = ValList.ofAny(Arrays.asList(Arrays.copyOf(fitted, fitted.length, Val[].class)));
        }
    }

    /// Gets the list, if its values are all constants.
    ///
    /// @return The list, or `null` if a value isn't a constant.
    Val constant() {
        return constant;
    }

    /// Gets the values as they are written, widened to the one type where they are constants.
    ///
    /// @return The values.
    Param[] values() {
        return params;
    }

    @Override
    Type resultType() {
        return Type.LIST;
    }

    @Override
    public Generator createGenerator() {
        return constant != null
                ? new StaticValueGen(constant)
                : super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, zone);
    }

    @Override
    public boolean hasAggregate() {
        return constant == null && super.hasAggregate();
    }

    @Override
    public void appendString(final StringBuilder sb) {
        sb.append('[');
        appendParams(sb);
        sb.append(']');
    }


    // --------------------------------------------------------------------------------


    private static final class Gen extends AbstractManyChildGenerator {

        private final Supplier<ZoneId> zone;

        Gen(final Generator[] childGenerators, final Supplier<ZoneId> zone) {
            super(childGenerators);
            this.zone = zone;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val[] vals = new Val[childGenerators.length];
            for (int i = 0; i < vals.length; i++) {
                vals[i] = childGenerators[i].eval(storedValues, childDataSupplier);
            }
            final ValErr error = OneType.fitAll(null, vals, zone);
            if (error != null) {
                return error;
            }
            return ValList.ofAny(Arrays.asList(vals));
        }
    }
}
