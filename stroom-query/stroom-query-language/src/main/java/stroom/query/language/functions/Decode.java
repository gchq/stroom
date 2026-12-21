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
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Decode.NAME,
        commonCategory = FunctionCategory.STRING,
        commonReturnType = ValString.class,
        commonReturnDescription = "One of the result arguments, if matched, or the value of the otherwise " +
                                  "argument if no match is found.",
        signatures = @FunctionSignature(
                description = "Similar to a switch/case statement. The arguments are split into 3 parts: " +
                              "the input value to test, pairs of regex patterns with their respective output values " +
                              "and a default result if no matches are found. It must always have an even number " +
                              "of arguments and can have any number of pattern/result pairs. Result values in the " +
                              "format '$n' can be used to return the appropriate capture group values from the regex.",
                args = {
                        @FunctionArg(
                                name = "input",
                                description = "The input string to test the regex patterns against.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "pattern1",
                                description = "A regex pattern to test against the input string.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "result1",
                                description = "The result of the function if test1 matches.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "patternN",
                                description = "A regex pattern to test against the input string.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "resultN",
                                description = "The result of the function if testN matches.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "otherwise",
                                description = "The result of the function if none of the test arguments match.",
                                argType = Val.class)}))
class Decode extends AbstractManyChildFunction {

    static final String NAME = "decode";
    private Generator gen;
    private boolean simple;

    public Decode(final String name) {
        super(name, 4, Integer.MAX_VALUE);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);

        if (params.length % 2 == 1) {
            throw new ParseException("Expected to get an even number of arguments of '" + name + "' function", 0);
        }

        // See if this is a static computation.
        simple = true;
        for (final Param param : params) {
            if (!(param instanceof final Val val) || !val.type().isValue()) {
                // A null or an error is given by each row, as it is for a field.
                simple = false;
                break;
            }
        }

        if (simple) {
            // Static computation.
            final String value = params[0].toString();

            String newValue = params[params.length - 1].toString();
            for (int i = 1; i < params.length - 1; i += 2) {
                final String regex = params[i].toString();
                if (regex.isEmpty()) {
                    throw new ParseException(
                            "An empty regex has been defined for argument of '" + name + "' function", 0);
                }

                final Pattern pattern = PatternCache.get(regex);
                final Matcher matcher = pattern.matcher(value);
                if (matcher.matches()) {
                    final String returnValue = params[i + 1].toString();
                    if (returnValue.startsWith("$")) {
                        try {
                            final int index = Integer.parseInt(returnValue.substring(1));
                            newValue = matcher.group(index);
                        } catch (final NumberFormatException | IllegalStateException | IndexOutOfBoundsException ex) {
                            throw new ParseException("Unable to get capture group " + returnValue + " from regex", 0);
                        }
                    } else {
                        newValue = returnValue;
                    }
                    break;
                }
            }

            gen = new StaticValueGen(ValString.create(newValue));

        } else {
            for (int i = 1; i < params.length - 1; i += 2) {
                if (params[i] instanceof final Val regexVal && regexVal.type().isValue()) {
                    // Test regex is valid.
                    final String regex = params[i].toString();
                    if (regex.isEmpty()) {
                        throw new ParseException(
                                "An empty regex has been defined for argument of '" + name + "' function", 0);
                    }
                    PatternCache.get(regex);
                }
            }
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
        return new Gen(childGenerators);
    }

    @Override
    public boolean hasAggregate() {
        if (simple) {
            return false;
        }
        return super.hasAggregate();
    }


    // --------------------------------------------------------------------------------


    private static final class Gen extends AbstractManyChildGenerator {

        Gen(final Generator[] childGenerators) {
            super(childGenerators);
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            // As case() does, only the patterns up to the one that matches, and the one result that is given, are
            // worked out. A null input or pattern matches nothing, and a null result is null.
            final Val val = childGenerators[0].eval(storedValues, childDataSupplier);
            if (val.type().isError()) {
                return val;
            }

            try {
                for (int i = 1; i < childGenerators.length - 1 && val.type().isValue(); i += 2) {
                    final Val valRegex = childGenerators[i].eval(storedValues, childDataSupplier);
                    if (valRegex.type().isError()) {
                        return valRegex;
                    } else if (valRegex.type().isNull()) {
                        continue;
                    }

                    final String regex = valRegex.toString();
                    if (regex.isEmpty()) {
                        return ValErr.create("Empty regex");
                    }

                    final Pattern pattern = PatternCache.get(regex);
                    final Matcher matcher = pattern.matcher(val.toString());
                    if (matcher.matches()) {
                        return result(childGenerators[i + 1].eval(storedValues, childDataSupplier), matcher);
                    }
                }
                return result(childGenerators[childGenerators.length - 1].eval(storedValues, childDataSupplier),
                        null);

            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }

        // The text of a result, or a group of the match that it names, as $1.
        private static Val result(final Val newVal, final Matcher matcher) {
            if (!newVal.type().isValue()) {
                return newVal;
            }
            final String returnValue = newVal.toString();
            if (matcher != null && returnValue.startsWith("$")) {
                try {
                    final String group = matcher.group(Integer.parseInt(returnValue.substring(1)));
                    return group == null
                            ? ValNull.INSTANCE
                            : ValString.create(group);
                } catch (final NumberFormatException | IllegalStateException | IndexOutOfBoundsException ex) {
                    return ValErr.create("Unable to get capture group " + returnValue + " from regex");
                }
            }
            return ValString.create(returnValue);
        }
    }
}
