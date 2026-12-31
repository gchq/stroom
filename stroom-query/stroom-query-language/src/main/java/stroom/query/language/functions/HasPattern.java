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

/// The pattern of `has`: words, which must each be a whole word of the text, and phrases in double quotes, whose
/// words must be there in that order, one after another. Stroom splits text into words as [#words] does; an index
/// splits the parts of a pattern with the analyser of its field.
public final class HasPattern {

    /// The name of the operator, and of the function, that ignores case.
    public static final String NAME = "has";
    /// The name of the operator, and of the function, where case matters.
    public static final String CS = "has_cs";

    private static final String QUOTE = "\"";

    private final String pattern;
    private final List<Part> parts;

    private HasPattern(final String pattern, final List<Part> parts) {
        this.pattern = pattern;
        this.parts = parts;
    }

    /// Reads a pattern.
    ///
    /// @param pattern The pattern, as `failed "user login"`.
    /// @return The pattern.
    /// @throws IllegalArgumentException If a double quote has no other to end its phrase, or the pattern has no
    ///                                  word.
    public static HasPattern of(final String pattern) {
        final String[] texts = pattern.split(QUOTE, -1);
        if (texts.length % 2 == 0) {
            throw new IllegalArgumentException("The pattern of " + NAME + " has a double quote with no other to end "
                                               + "its phrase");
        }
        final List<Part> parts = new ArrayList<>();
        boolean anyWord = false;
        for (int i = 0; i < texts.length; i++) {
            if (!texts[i].isBlank()) {
                parts.add(new Part(texts[i], i % 2 == 1));
                anyWord |= !words(texts[i], false).isEmpty();
            }
        }
        if (!anyWord) {
            throw new IllegalArgumentException("The pattern of " + NAME + " has no word, which is a run of letters "
                                               + "and digits");
        }
        return new HasPattern(pattern, List.copyOf(parts));
    }

    /// @return The pattern as it was written.
    public String getPattern() {
        return pattern;
    }

    /// @return The parts of the pattern, in order: the text between phrases, whose words are each found on their
    /// own, and the phrases, without their quotes.
    public List<Part> getParts() {
        return parts;
    }

    /// Makes the test of text, which is true if every word of the pattern is a word of the text, and every phrase is
    /// there, in order.
    ///
    /// @param ignoreCase Whether case is ignored.
    /// @return The test.
    public Predicate<String> test(final boolean ignoreCase) {
        final List<List<String>> phrases = new ArrayList<>();
        for (final Part part : parts) {
            final List<String> words = words(part.text(), ignoreCase);
            if (part.phrase()) {
                if (!words.isEmpty()) {
                    phrases.add(words);
                }
            } else {
                words.forEach(word -> phrases.add(List.of(word)));
            }
        }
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
    public static List<String> words(final String text, final boolean ignoreCase) {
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

    @Override
    public String toString() {
        return pattern;
    }


    // --------------------------------------------------------------------------------


    /// A part of a pattern.
    ///
    /// @param text   The text of the part, without quotes.
    /// @param phrase Whether it was in double quotes, so is a phrase.
    public record Part(String text, boolean phrase) {

    }
}
