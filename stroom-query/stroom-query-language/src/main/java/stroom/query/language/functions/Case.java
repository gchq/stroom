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

import java.math.BigDecimal;
import java.text.ParseException;
import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Case.NAME,
        commonCategory = FunctionCategory.LOGIC,
        commonReturnType = Val.class,
        commonReturnDescription = "One of the result arguments, if matched, or the value of the otherwise " +
                "argument if no match is found.",
        signatures = @FunctionSignature(
                description = "Similar to a switch statement. The arguments are split into 3 parts: " +
                        "the input value to compare, pairs of test values with their respective output values " +
                        "and a default result if no matches are found. It must always have an even number " +
                        "of arguments and can have any number of test/result pairs. Only the tests up to the " +
                        "one that matches, and the result that is given, are worked out. " + OneType.HELP,
                args = {
                        @FunctionArg(
                                name = "input",
                                description = "The input value to compare against.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "test1",
                                description = "A test value to compare against the input value.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "result1",
                                description = "The result of the function if test1 matches.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "testN",
                                description = "A test value to compare against the input value.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "resultN",
                                description = "The result of the function if testN matches.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "otherwise",
                                description = "The result of the function if none of the test arguments match.",
                                argType = Val.class)}))
class Case extends AbstractManyChildFunction {

    static final String NAME = "case";
    private final Supplier<ZoneId> zone;
    private Generator gen;
    private boolean simple;
    private OneType oneType;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, whose time zone a date widens to a datetime in.
    /// @param name              The name the function was called by.
    public Case(final ExpressionContext expressionContext, final String name) {
        super(name, 4, Integer.MAX_VALUE);
        zone = new QueryZone(expressionContext);
    }

    @Override
    public void setParams(final Param[] given) throws ParseException {
        if (given.length % 2 == 1) {
            throw new ParseException("Expected to get an even number of arguments of '" + name + "' function", 0);
        }
        // The results and the otherwise value are of one type, and the tests are only compared with the input.
        final Param[] params = given.clone();
        if (params.length >= 4) {
            final Param[] results = new Param[params.length / 2];
            for (int i = 2, j = 0; i < params.length; i += 2, j++) {
                results[j] = params[i];
            }
            results[results.length - 1] = params[params.length - 1];
            oneType = OneType.of(name, results, zone);
            for (int i = 2; i < params.length; i += 2) {
                params[i] = oneType.fitConstant(params[i]);
            }
            params[params.length - 1] = oneType.fitConstant(params[params.length - 1]);
        }
        super.setParams(params);

        simple = true;
        for (final Param param : params) {
            if (!(param instanceof Val)) {
                simple = false;
                break;
            }
        }

        if (simple) {
            final Val input = (Val) params[0];

            Val newValue = (Val) params[params.length - 1];
            for (int i = 1; i < params.length - 1; i += 2) {
                if (isSameValue(input, (Val) params[i])) {
                    newValue = (Val) params[i + 1];
                    break;
                }
            }

            gen = new StaticValueGen(newValue);
        }
    }

    // The one type of the results and of what is given otherwise.
    @Override
    Type resultType() {
        if (params.length < 4) {
            return null;
        }
        final Param[] results = new Param[params.length / 2];
        for (int i = 2, j = 0; i < params.length; i += 2, j++) {
            results[j] = params[i];
        }
        results[results.length - 1] = params[params.length - 1];
        return OneType.staticType(results);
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

    // A test is `=` with the input, under which numbers are the same exact value whatever their types, as `=` is
    // from stage 4, so the double 1 matches the long 1 written in the expression. Other values are compared as they
    // are until stage 4.
    private static boolean isSameValue(final Val input, final Val test) {
        if (input.type().isNumber() && test.type().isNumber()) {
            final BigDecimal left = toExact(input);
            final BigDecimal right = toExact(test);
            return left != null && right != null && left.compareTo(right) == 0;
        }
        return input.equals(test);
    }

    private static BigDecimal toExact(final Val number) {
        if (number instanceof final ValDecimal decimal) {
            return decimal.getValue();
        } else if (number instanceof ValDouble || number instanceof ValFloat) {
            final double value = number.toDouble();
            return Double.isFinite(value)
                    ? new BigDecimal(value)
                    : null;
        }
        return BigDecimal.valueOf(number.toLong());
    }

    private static final class Gen extends AbstractManyChildGenerator {

        private final OneType oneType;

        Gen(final Generator[] childGenerators, final OneType oneType) {
            super(childGenerators);
            this.oneType = oneType;
        }

        // Only the tests up to the one that matches, and the one result that is given, are worked out.
        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val val = childGenerators[0].eval(storedValues, childDataSupplier);
            if (!val.type().isValue()) {
                return val;
            }

            try {
                int result = childGenerators.length - 1;
                for (int i = 1; i < childGenerators.length - 1; i += 2) {
                    final Val testValue = childGenerators[i].eval(storedValues, childDataSupplier);
                    if (!testValue.type().isValue()) {
                        return ValErr.wrap(testValue);
                    }
                    if (isSameValue(val, testValue)) {
                        result = i + 1;
                        break;
                    }
                }

                final Val newVal = childGenerators[result].eval(storedValues, childDataSupplier);
                if (!newVal.type().isNull() && !newVal.type().isValue()) {
                    return ValErr.wrap(newVal);
                }
                return oneType.fit(newVal);

            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
