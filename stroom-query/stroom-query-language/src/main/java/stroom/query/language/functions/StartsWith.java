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

/// `a starts with b`, which ignores case, and `a starts with_cs b`, where it matters. Kusto's `startswith` and
/// `startswith_cs` mean the same.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = StartsWith.NAME,
        operator = true,
        aliases = {StartsWith.CS, StartsWith.KUSTO, StartsWith.KUSTO_CS},
        commonCategory = FunctionCategory.STRING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the text begins with the pattern.",
        signatures = @FunctionSignature(
                description = "Written a starts with b. Tests that the text begins with other text, ignoring case. "
                              + "a starts with_cs b matches case. Kusto's startswith and startswith_cs are the "
                              + "same.",
                args = {
                        @FunctionArg(
                                name = "text",
                                description = "The text to test.",
                                argType = ValString.class),
                        @FunctionArg(
                                name = "pattern",
                                description = "The text to look for.",
                                argType = ValString.class)}))
class StartsWith extends AbstractTextOperator {

    static final String NAME = "starts with";
    static final String CS = "starts with_cs";
    static final String KUSTO = "startswith";
    static final String KUSTO_CS = "startswith_cs";

    public StartsWith(final String name) {
        super(name, !lower(name).endsWith("_cs"));
    }

    @Override
    Predicate<String> createTest(final String pattern, final boolean ignoreCase) {
        if (ignoreCase) {
            final String lowerPattern = lower(pattern);
            return text -> lower(text).startsWith(lowerPattern);
        }
        return text -> text.startsWith(pattern);
    }
}
