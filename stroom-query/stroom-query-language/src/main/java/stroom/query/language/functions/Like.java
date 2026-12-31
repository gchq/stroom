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

/// `a like b`, where the whole of the text matches the pattern, in which `%` is any characters and `_` is one, and a
/// backslash makes the character after it an ordinary one. Case matters, and `like~` ignores it.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = Like.NAME,
        operator = true,
        aliases = {Like.TILDE},
        commonCategory = FunctionCategory.STRING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the whole text matches the pattern.",
        signatures = @FunctionSignature(
                description = "Written a like b. Tests that the whole of the text matches a pattern, in which % is "
                              + "any characters and _ is any one, and a backslash makes the character after it an "
                              + "ordinary one. Case matters. a like~ b ignores case.",
                args = {
                        @FunctionArg(
                                name = "text",
                                description = "The text to test.",
                                argType = ValString.class),
                        @FunctionArg(
                                name = "pattern",
                                description = "The pattern.",
                                argType = ValString.class)}))
class Like extends AbstractTextOperator {

    static final String NAME = "like";
    static final String TILDE = "like~";

    public Like(final String name) {
        super(name, name.endsWith("~"));
    }

    @Override
    Predicate<String> createTest(final String pattern, final boolean ignoreCase) {
        final Pattern regex = Pattern.compile(toRegex(pattern), ignoreCase
                ? Pattern.DOTALL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
                : Pattern.DOTALL);
        return text -> regex.matcher(text).matches();
    }

    /// Makes a regular expression of a pattern of `like`.
    ///
    /// @param pattern The pattern.
    /// @return The regular expression.
    static String toRegex(final String pattern) {
        final StringBuilder regex = new StringBuilder();
        final StringBuilder plain = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            final char c = pattern.charAt(i);
            if (c == '\\' && i + 1 < pattern.length()) {
                i++;
                plain.append(pattern.charAt(i));
            } else if (c == '%' || c == '_') {
                appendPlain(regex, plain);
                regex.append(c == '%'
                        ? ".*"
                        : ".");
            } else {
                plain.append(c);
            }
        }
        appendPlain(regex, plain);
        return regex.toString();
    }

    private static void appendPlain(final StringBuilder regex, final StringBuilder plain) {
        if (!plain.isEmpty()) {
            regex.append(Pattern.quote(plain.toString()));
            plain.setLength(0);
        }
    }
}
