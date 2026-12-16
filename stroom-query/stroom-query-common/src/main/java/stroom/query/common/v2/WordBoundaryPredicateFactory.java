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

package stroom.query.common.v2;

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// Makes the predicate of the word boundary match type, `?`, where each capital letter, or a digit after a letter,
/// starts a word, so `?MFN` finds `MY_FEED_NAME`, `my.feed.name` and `myFeedName`. Words are parted by spaces,
/// `_`, `-`, `.`, brackets, and the change of case of camel case.
public final class WordBoundaryPredicateFactory {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(WordBoundaryPredicateFactory.class);

    // Treat brackets as word separators, e.g. "Events (XML)"
    private static final Pattern SEPARATOR_CHAR_CLASS = Pattern.compile("[ _\\-()\\[\\].]");

    // Matches a whole string that is lowerCamelCase or UpperCamelCase
    private static final Pattern CAMEL_CASE_PATTERN = Pattern.compile(
            "^([A-Z]+)?[a-z0-9]+(?:(?:\\d)|(?:[A-Z0-9]+[a-z0-9]+))*(?:[A-Z]+)?$");

    // camelCase detection is only meaningful for a single word-group token (the parts between separators),
    // which are short in practice. Bounding the length that CAMEL_CASE_PATTERN is applied to keeps its work
    // linear and removes any chance of pathological backtracking on a long hostile token.
    private static final int MAX_CAMEL_CASE_TOKEN_LENGTH = 100;

    // Matches positions in (C|c)amelCase to split into individual words
    private static final Pattern CAMEL_CASE_SPLIT_PATTERN = Pattern.compile(
            "((?<=[a-z])(?=[A-Z])|(?<=[0-9])(?=[A-Z])|(?<=[a-zA-Z])(?=[0-9])| |\\.)");
    private static final Pattern CAMEL_CASE_ABBREVIATIONS_PATTERN = Pattern.compile("([A-Z]+)([A-Z][a-z0-9])");

    private WordBoundaryPredicateFactory() {
        // Static methods only
    }

    /// Makes the predicate of a word boundary match.
    ///
    /// @param userInput The value typed after `?`, e.g. `MFN`.
    /// @return The predicate, which is false of null.
    public static Predicate<String> create(final String userInput) {
        final Predicate<String> separatorPredicate = createSeparatedPredicate(userInput);
        return stringUnderTest -> {
            if (stringUnderTest == null) {
                return false;
            }
            // First split the string being tested on the separators, then see if any of the
            // parts are camel case and if so add spaces to split the camel case parts.
            // e.g. stroom.someProp.maxFileSize => "stroom some prop max file size"
            // This allows us to deal with strings that are a mix of delimited and camel case.
            final String cleanedString = Arrays.stream(SEPARATOR_CHAR_CLASS.split(stringUnderTest))
                    .map(WordBoundaryPredicateFactory::splitCamelCase)
                    .collect(Collectors.joining(" "));
            LOGGER.trace("cleaned stringUnderTest [{}] => [{}]", stringUnderTest, cleanedString);
            return separatorPredicate.test(cleanedString);
        };
    }

    // Puts spaces between the words of a camel case string, e.g. SQLScript => "SQL Script"
    private static String splitCamelCase(final String str) {
        if (str.length() <= MAX_CAMEL_CASE_TOKEN_LENGTH && CAMEL_CASE_PATTERN.matcher(str).matches()) {
            final String abbreviationsSplit = CAMEL_CASE_ABBREVIATIONS_PATTERN
                    .matcher(str)
                    .replaceAll("$1 $2");
            return CAMEL_CASE_SPLIT_PATTERN
                    .matcher(abbreviationsSplit)
                    .replaceAll(" ");
        } else {
            return str;
        }
    }

    // An upper case letter, or a digit after a letter, starts a word; any other character continues one. The words
    // typed are found in order, each at the start of a word of the text, other than a first that doesn't start a
    // word, which may be anywhere. Each is found at the first place it can be, which is never worse for those after
    // it, so the text is read once, rather than by a regular expression, which could try every way of skipping words
    // before failing.
    private static Predicate<String> createSeparatedPredicate(final String userInput) {
        final List<String> parts = new ArrayList<>();
        boolean firstStartsAWord = false;
        final StringBuilder part = new StringBuilder();
        char lastChr = 0;
        for (int i = 0; i < userInput.length(); i++) {
            final char chr = userInput.charAt(i);
            if (Character.isUpperCase(chr)
                || (Character.isDigit(chr) && Character.isLetter(lastChr))) {
                if (i == 0) {
                    firstStartsAWord = true;
                } else if (!part.isEmpty()) {
                    parts.add(part.toString());
                    part.setLength(0);
                }
            }
            part.append(chr);
            lastChr = chr;
        }
        if (!part.isEmpty()) {
            parts.add(part.toString());
        }
        final boolean anchorFirst = firstStartsAWord;
        LOGGER.trace("Using word parts: {}, first starts a word: {}", parts, anchorFirst);
        return text -> matches(text, parts, anchorFirst);
    }

    private static boolean matches(final String text, final List<String> parts, final boolean anchorFirst) {
        int pos = 0;
        for (int partIndex = 0; partIndex < parts.size(); partIndex++) {
            final String part = parts.get(partIndex);
            final int found;
            if (partIndex == 0) {
                found = anchorFirst
                        ? find(text, part, 0, true)
                        : indexOfIgnoreCase(text, part, 0);
            } else {
                // A later part needs at least one separator after the end of the one before
                found = find(text, part, pos + 1, true);
            }
            if (found < 0) {
                return false;
            }
            pos = found + part.length();
        }
        return true;
    }

    // The first index from `from` where the part is, ignoring case, at the start of a word, i.e. at the start of the
    // text or after a character that isn't a letter, digit or underscore
    private static int find(final String text, final String part, final int from, final boolean atWordStart) {
        for (int i = from; i + part.length() <= text.length(); i++) {
            if ((!atWordStart || i == 0 || isSeparator(text.charAt(i - 1)))
                && text.regionMatches(true, i, part, 0, part.length())) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfIgnoreCase(final String text, final String part, final int from) {
        return find(text, part, from, false);
    }

    // As `\W` of a regular expression
    private static boolean isSeparator(final char chr) {
        return !((chr >= 'a' && chr <= 'z')
                 || (chr >= 'A' && chr <= 'Z')
                 || (chr >= '0' && chr <= '9')
                 || chr == '_');
    }
}
