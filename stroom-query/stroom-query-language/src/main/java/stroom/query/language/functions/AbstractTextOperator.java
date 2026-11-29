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
import java.util.Locale;
import java.util.function.Predicate;
import java.util.function.Supplier;

/// A text operator, such as `like` and `starts with`, of text and a pattern, which are both text. Its name says
/// whether it ignores case: those that end with `~` do, as do `contains`, `starts with` and `ends with`, unless they
/// end with `_cs`. Either being null gives null, as a comparison with null does.
abstract class AbstractTextOperator extends AbstractManyChildFunction {

    private final boolean ignoreCase;
    private boolean usingOperator;
    private Predicate<String> constantTest;
    private Val constantResult;

    AbstractTextOperator(final String name, final boolean ignoreCase) {
        super(name, 2, 2);
        this.ignoreCase = ignoreCase;
    }

    /// Makes a test of text, for a pattern.
    ///
    /// @param pattern    The pattern, as it is written.
    /// @param ignoreCase Whether case is ignored.
    /// @return The test.
    /// @throws IllegalArgumentException If the pattern can't be one. The message is fit to show the user.
    abstract Predicate<String> createTest(String pattern, boolean ignoreCase);

    /// Says that this was written as an operator, as in `a like b`, rather than called as a function, so that its
    /// text is written as it was.
    void setUsingOperator() {
        usingOperator = true;
    }

    /// Lowers the case of text, for a test that ignores case.
    ///
    /// @param text The text.
    /// @return The text in lower case.
    static String lower(final String text) {
        return text.toLowerCase(Locale.ROOT);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        if (params[1] instanceof final Val pattern) {
            if (pattern.type().isValue()) {
                // A pattern that is written is made once, and refused here if it can't be one.
                try {
                    constantTest = createTest(pattern.toString(), ignoreCase);
                } catch (final IllegalArgumentException e) {
                    throw new ParseException(e.getMessage(), 0);
                }
                if (params[0] instanceof final Val text) {
                    constantResult = test(text, constantTest);
                }
            } else if (params[0] instanceof final Val text) {
                // A null or an error, of the text first.
                constantResult = text.type().isValue()
                        ? pattern
                        : text;
            }
        }
    }

    @Override
    public Generator createGenerator() {
        return constantResult != null
                ? new StaticValueFunction(constantResult).createGenerator()
                : super.createGenerator();
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        return new Gen(childGenerators, this);
    }

    @Override
    public boolean hasAggregate() {
        return constantResult == null && super.hasAggregate();
    }

    @Override
    public void appendString(final StringBuilder sb) {
        if (usingOperator) {
            appendParam(sb, params[0]);
            sb.append(' ').append(name).append(' ');
            appendParam(sb, params[1]);
        } else {
            super.appendString(sb);
        }
    }

    private Val test(final Val text, final Predicate<String> test) {
        if (!text.type().isValue()) {
            return text;
        } else if (!(text instanceof ValString)) {
            return ValErr.create(ArgTypes.notTaken(name, text, "a string", "toString"));
        }
        return ValBoolean.create(test.test(text.toString()));
    }

    private Val eval(final Val text, final Val pattern) {
        if (constantTest != null) {
            return test(text, constantTest);
        } else if (!text.type().isValue()) {
            return text;
        } else if (!pattern.type().isValue()) {
            return pattern;
        } else if (!(pattern instanceof ValString)) {
            return ValErr.create(ArgTypes.notTaken(name, pattern, "a string", "toString"));
        }
        try {
            return test(text, createTest(pattern.toString(), ignoreCase));
        } catch (final IllegalArgumentException e) {
            return ValErr.create(e.getMessage());
        }
    }


    // --------------------------------------------------------------------------------


    private static final class Gen extends AbstractManyChildGenerator {

        private final AbstractTextOperator operator;

        Gen(final Generator[] childGenerators, final AbstractTextOperator operator) {
            super(childGenerators);
            this.operator = operator;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val text = childGenerators[0].eval(storedValues, childDataSupplier);
            final Val pattern = childGenerators[1].eval(storedValues, childDataSupplier);
            return operator.eval(text, pattern);
        }
    }
}
