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

package stroom.ai.impl.tools;

import stroom.util.shared.NullSafe;

import java.util.Map;

/// The placeholder a form's text box shows while empty (decided by the user 2026-12-18, from chat 240): a clear
/// example first, then what the box is for in brackets, e.g. `Office 365 Management Activity API v1.0 (written where
/// the Version header is missing)`; just what it is for, in sentence case, where there is no sensible example, e.g.
/// `Your answer`. One short line of plain text. Put on the box's property under [#KEY], a Stroom key Stroom AI's chat
/// shows as the box's placeholder; a client over /mcp has none, so the box's title says what it is for too.
public final class FormPlaceholders {

    /// The Stroom key on a text box's property holding its placeholder.
    public static final String KEY = "x-stroom-placeholder";

    // The most of an example shown before it is cut.
    private static final int EXAMPLE_CHARS = 48;
    private static final String TYPE = "Type ";

    private FormPlaceholders() {
        // Static only.
    }

    /// @param example A clear example of what to type, or null (or blank) for none.
    /// @param purpose What the box is for, in lower case where it follows an example, e.g. `the system's name`.
    /// @return The placeholder: `<example> (<purpose>)`, or the purpose alone in sentence case.
    public static String of(final String example, final String purpose) {
        final String what = NullSafe.string(purpose).strip();
        if (NullSafe.isBlankString(example)) {
            return capitalised(what);
        }
        final String shown = cut(example.strip().replaceAll("\\s+", " "));
        return what.isEmpty()
                ? shown
                : shown + " (" + lowerFirst(what) + ")";
    }

    /// @param title A text box's title saying what to type, e.g. `Type another generator`.
    /// @return What the box is for, from the title, e.g. `another generator`: its leading "Type " dropped.
    public static String purposeOf(final String title) {
        final String text = NullSafe.string(title).strip();
        return lowerFirst(text.startsWith(TYPE)
                ? text.substring(TYPE.length())
                : text);
    }

    /// Puts a placeholder on a text box's property, unless it is blank.
    ///
    /// @param field       The text box's property, changed in place.
    /// @param placeholder The placeholder, or null.
    public static void put(final Map<String, Object> field, final String placeholder) {
        if (NullSafe.isNonBlankString(placeholder)) {
            field.put(KEY, placeholder.strip());
        }
    }

    private static String cut(final String text) {
        return text.length() <= EXAMPLE_CHARS
                ? text
                : text.substring(0, EXAMPLE_CHARS) + "...";
    }

    // The text with its first letter lower case, unless its first word is a name or code (a capital after it, a
    // digit, or a quote), e.g. "the folder", but "EventSource", "Device/Name", "'Contoso'".
    private static String lowerFirst(final String text) {
        if (text.length() < 2 || !Character.isUpperCase(text.charAt(0)) || !Character.isLowerCase(text.charAt(1))) {
            return text;
        }
        final int space = text.indexOf(' ');
        final String word = space < 0
                ? text
                : text.substring(0, space);
        if (!word.chars().skip(1).allMatch(Character::isLowerCase)) {
            return text;
        }
        return Character.toLowerCase(text.charAt(0)) + text.substring(1);
    }

    private static String capitalised(final String text) {
        return text.isEmpty()
                ? text
                : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
