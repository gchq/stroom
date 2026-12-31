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
import stroom.query.language.functions.ref.ValReference;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import java.util.function.Supplier;

abstract class AbstractAggregateFunction extends AbstractManyChildFunction implements AggregateFunction {

    private final ExpressionContext expressionContext;
    private final Calculator calculator;
    private ValReference valReference;

    AbstractAggregateFunction(final ExpressionContext expressionContext,
                              final String name,
                              final Calculator calculator) {
        super(name, 1, Integer.MAX_VALUE);
        this.expressionContext = expressionContext;
        this.calculator = calculator;
    }

    @Override
    public void addValueReferences(final ValueReferenceIndex valueReferenceIndex) {
        valReference = valueReferenceIndex.addValue(name);
        super.addValueReferences(valueReferenceIndex);
    }

    @Override
    public Generator createGenerator() {
        // If we only have a single param then we are operating in aggregate
        // mode.
        if (isAggregate()) {
            final Generator childGenerator = functions[0].createGenerator();
            return new AggregateGen(childGenerator, calculator, valReference,
                    ErrorsLeftOut.of(expressionContext, this));
        }

        return super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, calculator, this);
    }

    /// Prepares the values of a row that are given as arguments, rather than those of a column, before they are worked
    /// out.
    ///
    /// @param vals The values, which can be changed.
    /// @return An error for the row, or `null` if they can be worked out.
    ValErr prepare(final Val[] vals) {
        return null;
    }

    @Override
    public boolean isAggregate() {
        return functions.length == 1;
    }

    private static final class AggregateGen extends AbstractSingleChildGenerator {

        private final Calculator calculator;
        private final ValReference valReference;
        private final ErrorsLeftOut errors;

        AggregateGen(final Generator childGenerator,
                     final Calculator calculator,
                     final ValReference valReference,
                     final ErrorsLeftOut errors) {
            super(childGenerator);
            this.errors = errors;
            this.calculator = calculator;
            this.valReference = valReference;
        }

        @Override
        public void set(final Val[] values, final StoredValues storedValues) {
            childGenerator.set(values, storedValues);
            final Val value = childGenerator.eval(storedValues, null);
            if (errors.leaveOut(values, value)) {
                // An error in a row's value is left out, so that one bad row doesn't spoil the total. An error of
                // the total itself, as a sum that is out of range, is kept.
                return;
            }
            final Val current = valReference.get(storedValues);
            valReference.set(storedValues, calculator.calc(current, value));
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            return valReference.get(storedValues);
        }

        @Override
        public void merge(final StoredValues existingValues, final StoredValues newValues) {
            Val current = valReference.get(existingValues);
            current = calculator.calc(current, valReference.get(newValues));
            valReference.set(existingValues, current);
            super.merge(existingValues, newValues);
        }
    }

    private static final class Gen extends AbstractManyChildGenerator {

        private final Calculator calculator;
        private final AbstractAggregateFunction function;

        Gen(final Generator[] childGenerators,
            final Calculator calculator,
            final AbstractAggregateFunction function) {
            super(childGenerators);
            this.calculator = calculator;
            this.function = function;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val[] vals = new Val[childGenerators.length];
            for (int i = 0; i < vals.length; i++) {
                vals[i] = childGenerators[i].eval(storedValues, childDataSupplier);
            }
            final ValErr error = function.prepare(vals);
            if (error != null) {
                return error;
            }
            Val value = ValNull.INSTANCE;
            for (final Val val : vals) {
                value = calculator.calc(value, val);
            }
            return value;
        }
    }
}
