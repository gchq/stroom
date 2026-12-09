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

import stroom.query.language.functions.ref.DoubleListReference;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Variance.NAME,
        commonCategory = FunctionCategory.AGGREGATE,
        commonReturnType = ValDouble.class,
        commonReturnDescription = "The variance of all the values. The variance of durations, or of periods of " +
                                  "days, is a number of milliseconds squared.",
        signatures = {
                @FunctionSignature(
                        category = FunctionCategory.AGGREGATE,
                        description = "Determines the variance value across all grouped records.",
                        args = @FunctionArg(
                                name = "values",
                                description = "Grouped field or the result of another function",
                                argType = {ValNumber.class, ValDuration.class, ValPeriod.class})),
                @FunctionSignature(
                        category = FunctionCategory.MATHEMATICS,
                        subCategories = "Statistical",
                        description = "Determines the variance value from all the arguments.",
                        args = @FunctionArg(
                                name = "value",
                                description = "Field, the result of another function or a constant.",
                                argType = {ValNumber.class, ValDuration.class, ValPeriod.class},
                                isVarargs = true,
                                minVarargsCount = 2))})
class Variance extends AbstractManyChildFunction implements AggregateFunction {

    static final String NAME = "variance";

    private final ExpressionContext expressionContext;
    private DoubleListReference doubleListReference;

    public Variance(final String name) {
        this(null, name);
    }

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, whose counts of what the search leaves out the
    ///                          errors this leaves out are added to, or null.
    /// @param name              The name the function was called by.
    public Variance(final ExpressionContext expressionContext, final String name) {
        super(name, 1, Integer.MAX_VALUE);
        this.expressionContext = expressionContext;
    }

    @Override
    public void addValueReferences(final ValueReferenceIndex valueReferenceIndex) {
        doubleListReference = valueReferenceIndex.addDoubleList(name);
        super.addValueReferences(valueReferenceIndex);
    }


    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);

        for (final Function function : functions) {
            if (function.hasAggregate()) {
                throw new ParseException("Inner param of '" + name + "' cannot be an aggregating function", 0);
            }
        }
    }

    @Override
    public Generator createGenerator() {
        // If we only have a single param then we are operating in aggregate
        // mode.
        if (isAggregate()) {
            final Generator childGenerator = functions[0].createGenerator();
            return new AggregateGen(childGenerator, doubleListReference, ErrorsLeftOut.of(expressionContext, this));
        }

        return super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators);
    }

    @Override
    public boolean isAggregate() {
        return functions.length == 1;
    }

    private static final class AggregateGen extends AbstractSingleChildGenerator {

        private final DoubleListReference doubleListReference;
        private final ErrorsLeftOut errors;

        AggregateGen(final Generator childGenerator,
                     final DoubleListReference doubleListReference,
                     final ErrorsLeftOut errors) {
            super(childGenerator);
            this.errors = errors;
            this.doubleListReference = doubleListReference;
        }

        @Override
        public void set(final Val[] values, final StoredValues storedValues) {
            childGenerator.set(values, storedValues);

            final List<Double> list = doubleListReference.get(storedValues);
            // A duration, or a period of days, is its milliseconds. Text is only read as a number by a cast, so is
            // left out, as values that are not numbers are.
            final Val val = childGenerator.eval(storedValues, null);
            errors.leaveOut(values, val);
            final Double d = DateArithmetic.toStatistic(val);
            if (d != null) {
                list.add(d);
                doubleListReference.set(storedValues, list);
            }
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final List<Double> list = doubleListReference.get(storedValues);
            if (list.size() == 0) {
                return ValNull.INSTANCE;
            }

            // Isolate list.
            final Double[] arr = list.toArray(new Double[0]);

            // calculate variance
            return ValDouble.create(Statistics.variance(arr));
        }

        @Override
        public void merge(final StoredValues existingValues, final StoredValues newValues) {
            final List<Double> existingList = doubleListReference.get(existingValues);
            final List<Double> newList = doubleListReference.get(newValues);
            if (newList.size() > 0) {
                existingList.addAll(newList);
                doubleListReference.set(existingValues, existingList);
            }
            super.merge(existingValues, newValues);
        }
    }

    private static final class Gen extends AbstractManyChildGenerator {

        Gen(final Generator[] generators) {
            super(generators);
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final List<Double> list = new ArrayList<>(childGenerators.length);
            for (final Generator gen : childGenerators) {
                final Val val = gen.eval(storedValues, childDataSupplier);
                if (val.type().isError()) {
                    return val;
                } else if (val.type().isNull()) {
                    // Nulls are left out, as they are of a group.
                    continue;
                } else if (val instanceof ValString) {
                    return ValErr.create(ArgTypes.notTaken(NAME, val, "a number", "toDouble"));
                }
                final Double value = DateArithmetic.toStatistic(val);
                if (value != null) {
                    list.add(value);
                }
            }

            if (list.size() == 0) {
                return ValNull.INSTANCE;
            }

            // Isolate list.
            final Double[] arr = list.toArray(new Double[0]);

            // calculate variance
            return ValDouble.create(Statistics.variance(arr));
        }
    }
}
