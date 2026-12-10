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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.ToolText;

import java.util.regex.Pattern;

/// A survey example's long free-text values cut to a short prefix, so a survey document doesn't copy whole message
/// bodies (mail, chat) beyond the feed's own permissions (asked for by the user, 2026-12-05: seen in chat 211, every
/// Teams message's and mail's body copied into the survey document). The record stays whole in its stream, where
/// its location says; a tool that needs it reads the stream.
///
/// Only a JSON record's string values are cut, the rest of its text as it is (its keys, numbers and spacing): a
/// value of free text longer than [#LONGEST] characters, its words (markup aside) at least [#MIN_WORDS]. Structured
/// data a string holds (JSON, syslog, key=value pairs, XML that is mostly markup, as [HeldText] reads them) is kept
/// whole: source types and kinds of event may be read from it (key=value text only where its pairs are more than one
/// in five of its words). A kind value is never cut: a record is signed by a value of at most 60 characters
/// ([Shapes]).
public final class ExampleValues {

    /// The longest a free-text value is kept whole.
    public static final int LONGEST = 60;
    /// The characters of a cut value kept.
    public static final int PREFIX = 24;
    // The fewest words that make a value free text rather than a code or a name.
    private static final int MIN_WORDS = 6;
    // The words a pair of key=value text that is prose has at least.
    private static final int PROSE_WORDS_A_PAIR = 5;
    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private ExampleValues() {
        // Static only.
    }

    /// @param text A record's text, or null.
    /// @return It with each long free-text value of a JSON record cut to its first [#PREFIX] characters and a marker
    /// saying how long it was (`… [cut from 412 characters]`), and how many were cut; any other record as it is.
    public static Cut cut(final String text) {
        if (text == null || !text.stripLeading().startsWith("{")) {
            return new Cut(text, 0);
        }
        try {
            ToolJson.loads(text);
        } catch (final ToolJson.JsonDecodeException e) {
            return new Cut(text, 0);
        }
        final StringBuilder out = new StringBuilder(text.length());
        int cut = 0;
        int at = 0;
        while (at < text.length()) {
            final char c = text.charAt(at);
            if (c != '"') {
                out.append(c);
                at++;
                continue;
            }
            final ToolJson.Decoded string = ToolJson.rawDecode(text, at);
            final int end = string.end();
            if (!isKey(text, end) && string.value() instanceof final String value && freeText(value)) {
                out.append(ToolJson.dumps(ToolText.head(value, PREFIX) + "… [cut from " + ToolText.len(value)
                                          + " characters]", -1, false));
                cut++;
            } else {
                out.append(text, at, end);
            }
            at = end;
        }
        return new Cut(out.toString(), cut);
    }

    /// @param value A string value.
    /// @return True if it is free text past [#LONGEST] characters: not structured data ([HeldText]), and at least
    /// [#MIN_WORDS] words once any markup is taken out, which is most of it.
    public static boolean freeText(final String value) {
        if (value == null || ToolText.len(value) <= LONGEST) {
            return false;
        }
        final String stripped = value.strip();
        final String format = HeldText.parse(stripped).format();
        if (HeldText.JSON.equals(format) || HeldText.SYSLOG.equals(format)) {
            return false;
        }
        if (stripped.startsWith("<")) {
            // Markup: free text where its words are most of it (a message body in HTML), not where its elements are
            // (an XML document).
            final String words = TAG.matcher(stripped).replaceAll(" ").strip();
            return words.length() * 2 >= stripped.length() && wordsIn(words) >= MIN_WORDS;
        }
        final int words = wordsIn(stripped);
        // Pairs among many more words are prose that happens to hold a `word: ` or two (a mail body's "Rollback
        // plan: ..."), not key=value data, whose pairs are most of its words.
        return words >= MIN_WORDS && (!HeldText.KEY_VALUE.equals(format)
                                      || words >= PROSE_WORDS_A_PAIR * HeldText.pairs(stripped));
    }

    private static int wordsIn(final String text) {
        return text.isEmpty()
                ? 0
                : WHITESPACE.split(text).length;
    }

    // Whether the string ending here is an object's key: the next character but white space is a colon.
    private static boolean isKey(final String text, final int end) {
        int at = end;
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) {
            at++;
        }
        return at < text.length() && text.charAt(at) == ':';
    }


    // --------------------------------------------------------------------------------


    /// A record's text with its long free-text values cut.
    ///
    /// @param text   The text.
    /// @param values How many values were cut.
    public record Cut(String text, int values) {

    }
}
