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

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/// `a has b` or `has(a, b)`, which find words and ignore case, and `a has_cs b`, where case matters, as in Kusto. A
/// word is a run of letters and digits, with the marks that combine with them, and every word of the pattern must be
/// one of the words of the text; words in double quotes in the pattern are a phrase, which must be there in that
/// order, one after another.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = Has.NAME,
        aliases = {Has.CS},
        commonCategory = FunctionCategory.STRING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the text has every word of the pattern.",
        signatures = @FunctionSignature(
                description = "Written a has b, or has(a, b). Tests that the text has every word of the pattern, "
                              + "anywhere, ignoring case, so 'Failed login' has 'LOGIN failed' is true and 'login' "
                              + "has 'log' is false. A word is a run of letters and digits. Words in double quotes "
                              + "are a phrase, which must be there in that order, as in a has '\"failed login\"'. "
                              + "a has_cs b matches case.",
                args = {
                        @FunctionArg(
                                name = "text",
                                description = "The text to test.",
                                argType = ValString.class),
                        @FunctionArg(
                                name = "pattern",
                                description = "The words to look for.",
                                argType = ValString.class)}))
class Has extends AbstractTextOperator {

    static final String NAME = "has";
    static final String CS = "has_cs";

    /// Makes the operator of a name.
    ///
    /// @param name `has`, which ignores case, or `has_cs`, where it matters.
    public Has(final String name) {
        super(name, !lower(name).endsWith("_cs"));
    }

    @Override
    Predicate<String> createTest(final String pattern, final boolean ignoreCase) {
        final List<List<String>> phrases = phrases(pattern, ignoreCase);
        return text -> {
            final List<String> words = words(text, ignoreCase);
            for (final List<String> phrase : phrases) {
                if (Collections.indexOfSubList(words, phrase) == -1) {
                    return false;
                }
            }
            return true;
        };
    }

    /// Splits text into its words, the runs of letters and digits in it, with the marks that combine with them, as
    /// an accent written after its letter. The text is composed first, so that a letter and its accent are one
    /// character however they were written.
    ///
    /// @param text       The text.
    /// @param ignoreCase Whether each character of a word is lowered, on its own, so that `İ` is `i`.
    /// @return The words, in order.
    static List<String> words(final String text, final boolean ignoreCase) {
        final String composed = Normalizer.normalize(text, Normalizer.Form.NFC);
        final List<String> words = new ArrayList<>();
        final StringBuilder word = new StringBuilder();
        int i = 0;
        while (i < composed.length()) {
            final int codePoint = composed.codePointAt(i);
            if (isPartOfAWord(codePoint)) {
                word.appendCodePoint(ignoreCase
                        ? Character.toLowerCase(codePoint)
                        : codePoint);
            } else if (!word.isEmpty()) {
                words.add(word.toString());
                word.setLength(0);
            }
            i += Character.charCount(codePoint);
        }
        if (!word.isEmpty()) {
            words.add(word.toString());
        }
        return words;
    }

    // A letter, a digit or a mark that combines with one, as an accent or a vowel sign.
    private static boolean isPartOfAWord(final int codePoint) {
        if (Character.isLetterOrDigit(codePoint)) {
            return true;
        }
        final int type = Character.getType(codePoint);
        return type == Character.NON_SPACING_MARK
               || type == Character.COMBINING_SPACING_MARK
               || type == Character.ENCLOSING_MARK;
    }

    // The phrases of a pattern: each word outside double quotes is a phrase of its own, and the words inside a pair
    // are one.
    private static List<List<String>> phrases(final String pattern, final boolean ignoreCase) {
        final List<List<String>> phrases = new ArrayList<>();
        final String[] parts = pattern.split("\"", -1);
        if (parts.length % 2 == 0) {
            throw new IllegalArgumentException("The pattern of " + NAME + " has a double quote with no other to "
                                               + "end its phrase");
        }
        for (int i = 0; i < parts.length; i++) {
            final List<String> words = words(parts[i], ignoreCase);
            if (i % 2 == 1) {
                if (!words.isEmpty()) {
                    phrases.add(words);
                }
            } else {
                for (final String word : words) {
                    phrases.add(List.of(word));
                }
            }
        }
        if (phrases.isEmpty()) {
            throw new IllegalArgumentException("The pattern of " + NAME + " has no word, which is a run of letters "
                                               + "and digits");
        }
        return phrases;
    }
}
