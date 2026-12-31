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
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/// `a matches regex b`, where a match of the regular expression is anywhere in the text, unless it has `^` or `$`.
/// Case matters, and `matches regex~` ignores it.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = MatchesRegex.NAME,
        operator = true,
        aliases = {MatchesRegex.TILDE},
        commonCategory = FunctionCategory.STRING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the regular expression matches anywhere in the text.",
        signatures = @FunctionSignature(
                description = "Written a matches regex b. Tests for a match of a regular expression anywhere in the "
                              + "text, unless it has ^ or $. Case matters. a matches regex~ b ignores case.",
                args = {
                        @FunctionArg(
                                name = "text",
                                description = "The text to test.",
                                argType = ValString.class),
                        @FunctionArg(
                                name = "pattern",
                                description = "The regular expression.",
                                argType = ValString.class)}))
class MatchesRegex extends AbstractTextOperator {

    static final String NAME = "matches regex";
    static final String TILDE = "matches regex~";

    public MatchesRegex(final String name) {
        super(name, name.endsWith("~"));
    }

    @Override
    Predicate<String> createTest(final String pattern, final boolean ignoreCase) {
        final Pattern regex;
        try {
            regex = PatternCache.get(ignoreCase
                    ? "(?iu)" + pattern
                    : pattern);
        } catch (final PatternSyntaxException e) {
            throw new IllegalArgumentException("'" + pattern + "' is not a regular expression: "
                                               + e.getDescription(), e);
        }
        return text -> regex.matcher(text).find();
    }
}
