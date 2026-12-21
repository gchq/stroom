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

import java.util.function.Predicate;

/// `a =~ b`, where the text is the same, ignoring case, and `a !~ b`, where it isn't.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = EqualsIgnoringCase.NAME,
        operator = true,
        aliases = {EqualsIgnoringCase.NOT},
        commonCategory = FunctionCategory.STRING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the text is the same, ignoring case.",
        signatures = @FunctionSignature(
                description = "Written a =~ b. Tests that two texts are the same, ignoring case. a !~ b tests that "
                              + "they aren't.",
                args = {
                        @FunctionArg(
                                name = "text",
                                description = "The text to test.",
                                argType = ValString.class),
                        @FunctionArg(
                                name = "pattern",
                                description = "The other text.",
                                argType = ValString.class)}))
class EqualsIgnoringCase extends AbstractTextOperator {

    static final String NAME = "=~";
    static final String NOT = "!~";

    private final boolean not;

    public EqualsIgnoringCase(final String name) {
        super(name, true);
        not = NOT.equals(name);
    }

    @Override
    Predicate<String> createTest(final String pattern, final boolean ignoreCase) {
        return text -> text.equalsIgnoreCase(pattern) != not;
    }
}
