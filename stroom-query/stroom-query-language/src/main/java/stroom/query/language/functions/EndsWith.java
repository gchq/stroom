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

/// `a ends with b`, which ignores case, and `a ends with_cs b`, where it matters. Kusto's `endswith` and `endswith_cs`
/// mean the same.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = EndsWith.NAME,
        operator = true,
        aliases = {EndsWith.CS, EndsWith.KUSTO, EndsWith.KUSTO_CS},
        commonCategory = FunctionCategory.STRING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the text ends with the pattern.",
        signatures = @FunctionSignature(
                description = "Written a ends with b. Tests that the text ends with other text, ignoring case. a "
                              + "ends with_cs b matches case. Kusto's endswith and endswith_cs are the same.",
                args = {
                        @FunctionArg(
                                name = "text",
                                description = "The text to test.",
                                argType = ValString.class),
                        @FunctionArg(
                                name = "pattern",
                                description = "The text to look for.",
                                argType = ValString.class)}))
class EndsWith extends AbstractTextOperator {

    static final String NAME = "ends with";
    static final String CS = "ends with_cs";
    static final String KUSTO = "endswith";
    static final String KUSTO_CS = "endswith_cs";

    public EndsWith(final String name) {
        super(name, !lower(name).endsWith("_cs"));
    }

    @Override
    Predicate<String> createTest(final String pattern, final boolean ignoreCase) {
        if (ignoreCase) {
            final String lowerPattern = lower(pattern);
            return text -> lower(text).endsWith(lowerPattern);
        }
        return text -> text.endsWith(pattern);
    }
}
