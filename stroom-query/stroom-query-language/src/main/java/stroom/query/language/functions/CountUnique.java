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
import stroom.query.language.functions.ref.ValListReference;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import java.text.ParseException;
import java.util.List;
import java.util.function.Supplier;

@Deprecated // Use countDistinct() or dcount()
@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = CountUnique.NAME,
        commonCategory = FunctionCategory.AGGREGATE,
        commonReturnType = ValInteger.class,
        commonReturnDescription = "The number of unique values",
        signatures = @FunctionSignature(
                category = FunctionCategory.AGGREGATE,
                description = "Deprecated, use " + CountDistinct.NAME + " or " + DCount.NAME + " instead as they " +
                        "are far quicker and take less space if there are many unique values. Don't change an " +
                        "existing table builder rule to use either, as they can't read the values that it has " +
                        "stored. Make the change in a copy of the rule instead. Determines the number of unique " +
                        "values across all grouped records.",
                args = @FunctionArg(
                        name = "values",
                        description = "Grouped field or the result of another function",
                        argType = Val.class)))
class CountUnique extends AbstractFunction implements AggregateFunction {

    static final String NAME = "countUnique";

    private Generator gen;
    private Function function;
    private ValListReference valListReference;
    private final ExpressionContext expressionContext;

    public CountUnique(final String name) {
        this(null, name);
    }

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, whose counts of what the search leaves out the
    ///                          errors this leaves out are added to, or null.
    /// @param name              The name the function was called by.
    public CountUnique(final ExpressionContext expressionContext, final String name) {
        super(name, 1, 1);
        this.expressionContext = expressionContext;
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);

        final Param param = params[0];
        if (param instanceof Function) {
            function = (Function) param;

            if (function.hasAggregate()) {
                throw new ParseException(name + " cannot be applied to aggregating function", 0);
            }

        } else {
            /*
             * Optimise replacement of static input in case user does something
             * stupid.
             */
            gen = new StaticValueGen(ValInteger.create(1));
        }
    }

    @Override
    public void addValueReferences(final ValueReferenceIndex valueReferenceIndex) {
        valListReference = valueReferenceIndex.addValList(name);
        super.addValueReferences(valueReferenceIndex);
    }

    @Override
    public Generator createGenerator() {
        if (gen != null) {
            return gen;
        }

        final Generator childGenerator = function.createGenerator();
        return new Gen(childGenerator, valListReference, ErrorsLeftOut.of(expressionContext, this));
    }

    @Override
    public boolean isAggregate() {
        return true;
    }

    @Override
    public boolean hasAggregate() {
        return isAggregate();
    }

    @Override
    public boolean requiresChildData() {
        if (function != null) {
            return function.requiresChildData();
        }
        return super.requiresChildData();
    }

    private static final class Gen extends AbstractSingleChildGenerator {

        private final ValListReference valListReference;
        private final ErrorsLeftOut errors;

        Gen(final Generator childGenerator,
            final ValListReference valListReference,
            final ErrorsLeftOut errors) {
            super(childGenerator);
            this.errors = errors;
            this.valListReference = valListReference;
        }

        @Override
        public void set(final Val[] values, final StoredValues storedValues) {
            childGenerator.set(values, storedValues);
            final Val val = childGenerator.eval(storedValues, null);
            errors.leaveOut(values, val);
            if (val.type().isValue()) {
                final List<Val> list = valListReference.get(storedValues);
                if (!list.contains(val)) {
                    list.add(val);
                    valListReference.set(storedValues, list);
                }
            }
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final List<Val> list = valListReference.get(storedValues);
            return ValInteger.create(list.size());
        }

        @Override
        public void merge(final StoredValues existingValues, final StoredValues newValues) {
            final List<Val> existingList = valListReference.get(existingValues);
            final List<Val> newList = valListReference.get(newValues);
            boolean changed = false;
            for (final Val value : newList) {
                if (!existingList.contains(value)) {
                    existingList.add(value);
                    changed = true;
                }
            }
            if (changed) {
                valListReference.set(existingValues, existingList);
            }
            super.merge(existingValues, newValues);
        }
    }
}
