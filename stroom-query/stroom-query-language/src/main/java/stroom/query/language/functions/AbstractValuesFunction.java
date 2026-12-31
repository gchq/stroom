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
import java.util.function.Supplier;

/// A function that is worked out from the values of its arguments, all together. Where they are all constants it is
/// worked out once, when the expression is compiled, and an error is reported then.
abstract class AbstractValuesFunction extends AbstractManyChildFunction {

    private Val constant;

    /// Creates the function.
    ///
    /// @param name      The name the function was called by.
    /// @param minParams The fewest arguments that it takes.
    /// @param maxParams The most arguments that it takes.
    AbstractValuesFunction(final String name, final int minParams, final int maxParams) {
        super(name, minParams, maxParams);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        check(params);
        final Val[] vals = new Val[params.length];
        for (int i = 0; i < params.length; i++) {
            if (!(params[i] instanceof final Val val)) {
                return;
            }
            vals[i] = val;
        }
        try {
            constant = apply(vals);
        } catch (final RuntimeException e) {
            throw new ParseException(e.getMessage(), 0);
        }
        if (constant instanceof final ValErr error) {
            throw new ParseException(error.getMessage(), 0);
        }
    }

    /// Checks the arguments when the expression is compiled, as their types where they are known.
    ///
    /// @param params The arguments.
    /// @throws ParseException If they can't be used.
    void check(final Param[] params) throws ParseException {
        // Nothing to check by default.
    }

    /// Works out the function.
    ///
    /// @param vals The values of the arguments.
    /// @return The result.
    abstract Val apply(Val[] vals);

    @Override
    public Generator createGenerator() {
        return constant != null
                ? new StaticValueGen(constant)
                : super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, this);
    }

    @Override
    public boolean hasAggregate() {
        return constant == null && super.hasAggregate();
    }


    // --------------------------------------------------------------------------------


    private static final class Gen extends AbstractManyChildGenerator {

        private final AbstractValuesFunction function;

        Gen(final Generator[] childGenerators, final AbstractValuesFunction function) {
            super(childGenerators);
            this.function = function;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val[] vals = new Val[childGenerators.length];
            for (int i = 0; i < vals.length; i++) {
                vals[i] = childGenerators[i].eval(storedValues, childDataSupplier);
            }
            try {
                return function.apply(vals);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
