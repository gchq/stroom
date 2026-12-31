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

package stroom.query.api;

import java.util.Locale;
import java.util.Set;

/// How a name is written in StroomQL, for code that writes queries, such as the browser, which can't use the
/// grammar of StroomQL itself.
public final class StroomQLNames {

    /// The words that are keywords of StroomQL, in lower case, which a name is never written as. Keywords ignore
    /// case. A test checks that these are the keywords that the grammar has.
    public static final Set<String> KEYWORDS = Set.of(
            "true", "false", "null", "and", "or", "not", "between", "is", "distinct", "from",
            "where", "filter", "eval", "expand", "select", "sort", "group", "by", "having", "limit", "window",
            "show",
            "join", "on", "as",
            "like", "in", "matches", "regex", "contains", "contains_cs", "starts", "ends", "with", "with_cs",
            "startswith", "startswith_cs", "endswith", "endswith_cs", "has", "has_cs");

    private StroomQLNames() {
        // Utility class.
    }

    /// Whether a name can be written in a query, as one can unless it is empty or has `}` or a line break in it.
    ///
    /// @param name The name.
    /// @return Whether the name can be written by [#format].
    public static boolean canFormat(final String name) {
        return name != null
               && !name.isEmpty()
               && name.indexOf('}') == -1
               && name.indexOf('\r') == -1
               && name.indexOf('\n') == -1;
    }

    /// Writes a name as StroomQL reads it: as it is if it is a word that isn't a keyword and hasn't the shape of a
    /// period or of an ISO 8601 duration, as `EventTime`, and otherwise in `${…}`, as `${Event Time}`, `${Group}` or
    /// `${P1D}`.
    ///
    /// @param name The name, which must be one that [#canFormat] allows.
    /// @return The name as it is written in a query.
    /// @throws IllegalArgumentException If the name can't be written in a query.
    public static String format(final String name) {
        if (!canFormat(name)) {
            throw new IllegalArgumentException("The name '" + name + "' can't be written in a query");
        } else if (isWord(name) && !KEYWORDS.contains(name.toLowerCase(Locale.ROOT)) && !isIsoShape(name)) {
            return name;
        }
        return "${" + name + "}";
    }

    /// Whether a word has the shape of a period, or of an ISO 8601 duration, in any case, as `P1D`, `p1d`, `PT1H` and
    /// `P1DT2H` have. A bare word of that shape is never a name, so a field with such a name is written `${P1D}`.
    ///
    /// @param name The word.
    /// @return Whether it has the shape.
    static boolean isIsoShape(final String name) {
        if (name.length() < 3 || Character.toUpperCase(name.charAt(0)) != 'P') {
            return false;
        }
        final String upper = name.toUpperCase(Locale.ROOT);
        final int time = upper.indexOf('T');
        final String datePart = time < 0
                ? upper.substring(1)
                : upper.substring(1, time);
        final String timePart = time < 0
                ? ""
                : upper.substring(time + 1);
        if (datePart.isEmpty() && timePart.isEmpty()) {
            return false;
        }
        return isParts(datePart, "YMWD") && isParts(timePart, "HMS");
    }

    // Whether text is nothing, or numbers each with one of some letters after it, as 1Y2M is of YMWD.
    private static boolean isParts(final String text, final String letters) {
        int i = 0;
        while (i < text.length()) {
            final int digits = i;
            // An underscore can part the digits of a number, as in P1_000D.
            while (i < text.length() && (isDigit(text, i)
                                         || (text.charAt(i) == '_' && i > digits && isDigit(text, i + 1)))) {
                i++;
            }
            if (i == digits || i == text.length() || letters.indexOf(text.charAt(i)) < 0) {
                return false;
            }
            i++;
        }
        return true;
    }

    private static boolean isDigit(final String text, final int index) {
        return index < text.length() && text.charAt(index) >= '0' && text.charAt(index) <= '9';
    }

    // Whether text is a letter or an underscore followed by letters, digits and underscores, as a bare name is.
    private static boolean isWord(final String text) {
        if (text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            final boolean letter = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
            if (!letter && (i == 0 || c < '0' || c > '9')) {
                return false;
            }
        }
        return true;
    }
}
