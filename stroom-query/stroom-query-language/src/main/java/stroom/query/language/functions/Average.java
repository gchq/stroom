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

import stroom.query.language.functions.ref.CountReference;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValReference;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Average.NAME,
        aliases = Average.ALIAS,
        commonReturnType = Val.class,
        commonReturnDescription = "The average (mean) of all the values. The average of durations is a duration.",
        signatures = {
                @FunctionSignature(
                        category = FunctionCategory.AGGREGATE,
                        description = "Determines the average (mean) value across all grouped records.",
                        args = @FunctionArg(
                                name = "values",
                                description = "Grouped field or the result of another function",
                                argType = {ValNumber.class, ValDuration.class, ValPeriod.class, ValDateTime.class})),
                @FunctionSignature(
                        category = FunctionCategory.MATHEMATICS,
                        subCategories = "Statistical",
                        description = "Determines the average (mean) value of all arguments.",
                        args = @FunctionArg(
                                name = "value",
                                description = "Field, the result of another function or a constant.",
                                argType = {ValNumber.class, ValDuration.class, ValPeriod.class, ValDateTime.class},
                                isVarargs = true,
                                minVarargsCount = 2))})
class Average extends AbstractManyChildFunction implements AggregateFunction {

    static final String NAME = "average";
    static final String ALIAS = "mean";
    private final ExpressionContext expressionContext;
    private final Add.Calc calculator;

    private ValReference valReference;
    private CountReference countReference;
    private CountReference decimalCountReference;

    public Average(final ExpressionContext expressionContext, final String name) {
        super(name, 1, Integer.MAX_VALUE);
        this.expressionContext = expressionContext;
        calculator = Add.Calc.createForSum(expressionContext);
    }

    @Override
    public void addValueReferences(final ValueReferenceIndex valueReferenceIndex) {
        valReference = valueReferenceIndex.addValue("average - sum");
        countReference = valueReferenceIndex.addCount("average - count");
        decimalCountReference = valueReferenceIndex.addCount("average - decimal count");
        super.addValueReferences(valueReferenceIndex);
    }

    // The average of whole numbers is a double, and of anything else the same type.
    @Override
    Type resultType() {
        final Type type = StaticTypes.of(params[0]);
        return type == Type.LONG
                ? Type.DOUBLE
                : type;
    }

    @Override
    public Generator createGenerator() {
        // If we only have a single param then we are operating in aggregate
        // mode.
        if (isAggregate()) {
            final Generator childGenerator = functions[0].createGenerator();
            return new AverageGen(childGenerator, calculator, valReference, countReference, decimalCountReference,
                    ErrorsLeftOut.of(expressionContext, this));
        }

        return super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, calculator);
    }

    @Override
    public boolean isAggregate() {
        return functions.length == 1;
    }

    private static final class AverageGen extends AbstractSingleChildGenerator {

        private final Calculator calculator;

        private final ValReference valReference;
        private final CountReference countReference;
        private final CountReference decimalCountReference;
        private final ErrorsLeftOut errors;

        AverageGen(final Generator childGenerator,
                   final Calculator calculator,
                   final ValReference valReference,
                   final CountReference countReference,
                   final CountReference decimalCountReference,
                   final ErrorsLeftOut errors) {
            super(childGenerator);
            this.errors = errors;
            this.calculator = calculator;
            this.valReference = valReference;
            this.countReference = countReference;
            this.decimalCountReference = decimalCountReference;
        }

        // Datetimes are kept as their mean, as a total of them soon goes past any datetime. Other values are kept as
        // their total, which is divided by the count at the end.
        @Override
        public void set(final Val[] values, final StoredValues storedValues) {
            childGenerator.set(values, storedValues);
            final Val current = valReference.get(storedValues);
            final Val value = childGenerator.eval(storedValues, null);
            if (errors.leaveOut(values, value)) {
                // An error in a row's value is left out, so that one bad row doesn't spoil the average.
                return;
            }
            valReference.set(storedValues,
                    DateArithmetic.addToAverage(calculator, current, countReference.get(storedValues), value, 1));
            // A null, or text, isn't averaged, so isn't counted either.
            if (DateArithmetic.isAveraged(value)) {
                countReference.increment(storedValues);
            }
            if (DateArithmetic.isDecimal(value)) {
                decimalCountReference.increment(storedValues);
            }
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val current = valReference.get(storedValues);
            final long count = countReference.get(storedValues);
            if (current.type().isError()) {
                return current;
            } else if (!current.type().isValue()) {
                return ValNull.INSTANCE;
            } else if (current instanceof ValDateTime) {
                return current;
            }
            final Val average = count == 0
                    ? null
                    : DateArithmetic.average(current, count, decimalCountReference.get(storedValues) > 0);
            return average != null
                    ? average
                    : ValErr.create("Can't average " + Casts.lowerArticle(current.type()));
        }

        @Override
        public void merge(final StoredValues existingValues, final StoredValues newValues) {
            final Val current = valReference.get(existingValues);
            final Val other = valReference.get(newValues);
            valReference.set(existingValues, DateArithmetic.addToAverage(calculator, current,
                    countReference.get(existingValues), other, countReference.get(newValues)));
            countReference.add(existingValues, countReference.get(newValues));
            decimalCountReference.add(existingValues, decimalCountReference.get(newValues));

            super.merge(existingValues, newValues);
        }
    }

    private static final class Gen extends AbstractManyChildGenerator {

        private final Calculator calculator;

        Gen(final Generator[] generators,
            final Calculator calculator) {
            super(generators);
            this.calculator = calculator;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            Val value = ValNull.INSTANCE;
            long count = 0;
            boolean decimals = false;
            for (final Generator gen : childGenerators) {
                final Val val = gen.eval(storedValues, childDataSupplier);
                if (val.type().isError()) {
                    return val;
                } else if (val.type().isNull()) {
                    // Nulls are left out, as they are of a group.
                    continue;
                } else if (val instanceof ValString) {
                    // Text is only read as a number by a cast.
                    return ValErr.create(ArgTypes.notTaken(NAME, val, "a number", "toDouble"));
                }
                value = DateArithmetic.addToAverage(calculator, value, count, val, 1);
                if (DateArithmetic.isAveraged(val)) {
                    count++;
                }
                decimals |= DateArithmetic.isDecimal(val);
            }
            if (!value.type().isValue() || value instanceof ValDateTime) {
                return value;
            }
            final Val average = DateArithmetic.average(value, count, decimals);
            if (average != null) {
                return average;
            }
            return Type.PERIOD.equals(value.type())
                    ? ValErr.create("Can't average " + Casts.lowerArticle(value.type()))
                    : value;
        }
    }
}
