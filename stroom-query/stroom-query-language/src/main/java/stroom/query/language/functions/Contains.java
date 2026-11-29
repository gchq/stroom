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

/// `a contains b` or `contains(a, b)`, which ignore case, and `a contains_cs b`, where it matters, as in Kusto.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = Contains.NAME,
        aliases = {Contains.CS},
        commonCategory = FunctionCategory.STRING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the text contains the pattern.",
        signatures = @FunctionSignature(
                description = "Written a contains b, or contains(a, b). Tests that the text contains other text, "
                              + "ignoring case. a contains_cs b matches case.",
                args = {
                        @FunctionArg(
                                name = "text",
                                description = "The text to test.",
                                argType = ValString.class),
                        @FunctionArg(
                                name = "pattern",
                                description = "The text to look for.",
                                argType = ValString.class)}))
class Contains extends AbstractTextOperator {

    static final String NAME = "contains";
    static final String CS = "contains_cs";

    public Contains(final String name) {
        super(name, !lower(name).endsWith("_cs"));
    }

    @Override
    Predicate<String> createTest(final String pattern, final boolean ignoreCase) {
        if (ignoreCase) {
            final String lowerPattern = lower(pattern);
            return text -> lower(text).contains(lowerPattern);
        }
        return text -> text.contains(pattern);
    }
}
