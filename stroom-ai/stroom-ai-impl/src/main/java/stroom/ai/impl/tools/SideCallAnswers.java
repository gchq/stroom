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

import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// What the side calls' compact answers share ([ModelSideCalls]): an entry given as an array of its values in a
/// set order rather than an object repeating its keys (decided by the user, 2026-11-28: fewer output tokens), read
/// back into the keyed form the tools check (an object, as a model may still answer, kept as it is); and a reason
/// cut to a few words; and an answer whose JSON was given escaped, read as the JSON it holds.
public final class SideCallAnswers {

    /// The most words a reason keeps (the instructions ask for at most this many, and code cuts the rest).
    public static final int MAX_REASON_WORDS = 8;
    /// The JSON schema of an answer that is an object of one list of arrays of strings, `{"<key>": [[...], ...]}`.
    private static final String ROWS_SCHEMA = """
            {"type": "object", "properties": {"%s": {"type": "array", "items": {"type": "array", \
            "items": {"type": "string"}}}}, "required": ["%s"], "additionalProperties": false}""";
    /// The JSON schema of an answer that is an object of arrays of strings by key, `{"<id>": [...], ...}`.
    public static final String KEYED_ROWS_SCHEMA = """
            {"type": "object", "additionalProperties": {"type": "array", "items": {"type": "string"}}}""";
    /// The JSON schema of an answer that is an object of strings by key, `{"<id>": "...", ...}`.
    public static final String KEYED_STRINGS_SCHEMA = """
            {"type": "object", "additionalProperties": {"type": "string"}}""";

    /// The most times an answer's escapes are undone: an answer escaped more often isn't taken for JSON.
    private static final int MAX_UNESCAPES = 3;

    private SideCallAnswers() {
        // Static only.
    }

    /// An answer's text as the JSON in it can be read. A model may give its JSON escaped, as a JSON string's
    /// content would be (`{\"answers\": [[\"r1\", ...]]}`), or give a whole JSON string holding it
    /// (`"{\"answers\": ...}"`): such a text is given with its escapes undone (`\"`, `\\`, `\n` and the rest of
    /// a JSON string's), as often as it was escaped. Any other text is given as it is, so a caller reads it, or
    /// fails to, as before. A text is taken as escaped when its first JSON object or array opens with an escaped
    /// quote, which JSON never does, so an answer cut off by its tokens is still read as far as it goes.
    ///
    /// @param text The answer's text (null for none).
    /// @return The text, unescaped if it was escaped; empty for null.
    public static String json(final String text) {
        String answer = NullSafe.string(text).strip();
        for (int i = 0; i < MAX_UNESCAPES; i++) {
            final String unescaped = quoted(answer);
            if (unescaped != null) {
                answer = unescaped.strip();
            } else if (escaped(answer)) {
                answer = unescape(answer).strip();
            } else {
                return answer;
            }
        }
        return answer;
    }

    // The string a whole answer that is a JSON string holds, if it holds an object or an array; else null.
    private static String quoted(final String answer) {
        if (answer.length() < 2 || answer.charAt(0) != '"' || answer.charAt(answer.length() - 1) != '"') {
            return null;
        }
        try {
            final String held = JsonUtil.readValue(answer, String.class);
            final String strippedHeld = NullSafe.string(held).strip();
            return strippedHeld.startsWith("{") || strippedHeld.startsWith("[")
                    ? held
                    : null;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    // Whether the answer's first object or array opens with backslashes and a quote (past any brackets opening with
    // it), as an escaped JSON text's does and a JSON text's never can.
    private static boolean escaped(final String answer) {
        int i = 0;
        while (i < answer.length() && answer.charAt(i) != '{' && answer.charAt(i) != '[') {
            i++;
        }
        while (i < answer.length() && (answer.charAt(i) == '{' || answer.charAt(i) == '['
                                       || Character.isWhitespace(answer.charAt(i)))) {
            i++;
        }
        if (i >= answer.length() || answer.charAt(i) != '\\') {
            return false;
        }
        while (i < answer.length() && answer.charAt(i) == '\\') {
            i++;
        }
        return i < answer.length() && answer.charAt(i) == '"';
    }

    // The text with a JSON string's escapes undone; a backslash before anything else (or at the end) is kept.
    private static String unescape(final String text) {
        final StringBuilder sb = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            final char c = text.charAt(i);
            if (c != '\\' || i + 1 >= text.length()) {
                sb.append(c);
                i++;
                continue;
            }
            final char next = text.charAt(i + 1);
            switch (next) {
                case '"', '\\', '/' -> sb.append(next);
                case 'n' -> sb.append('\n');
                case 't' -> sb.append('\t');
                case 'r' -> sb.append('\r');
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'u' -> {
                    final String hex = i + 6 <= text.length()
                            ? text.substring(i + 2, i + 6)
                            : "";
                    if (hex.matches("[0-9A-Fa-f]{4}")) {
                        sb.append((char) Integer.parseInt(hex, 16));
                        i += 6;
                        continue;
                    }
                    sb.append(c).append(next);
                }
                default -> sb.append(c).append(next);
            }
            i += 2;
        }
        return sb.toString();
    }

    /// @param key The answer's one key.
    /// @return The JSON schema of an answer that is an object holding one list of arrays of strings under the key.
    public static String rowsSchema(final String key) {
        return ROWS_SCHEMA.formatted(key, key);
    }

    /// Reads an entry of a compact answer into its keyed form: an array's values by the keys in order (extra
    /// values left out, missing ones absent); an object (the form a model may still answer in) as it is.
    ///
    /// @param entry The entry.
    /// @param keys  The keys of an array's values, in order.
    /// @return The entry by key; null if it is neither an array nor an object.
    public static Map<String, Object> keyed(final Object entry, final List<String> keys) {
        if (entry instanceof final Map<?, ?> map) {
            final Map<String, Object> keyed = new LinkedHashMap<>();
            map.forEach((key, value) -> keyed.put(String.valueOf(key), value));
            return keyed;
        }
        if (entry instanceof final List<?> list) {
            final Map<String, Object> keyed = new LinkedHashMap<>();
            for (int i = 0; i < Math.min(list.size(), keys.size()); i++) {
                if (list.get(i) != null) {
                    keyed.put(keys.get(i), list.get(i));
                }
            }
            return keyed;
        }
        return null;
    }

    /// Cuts a reason to [#MAX_REASON_WORDS] words, its white space made single, an ellipsis marking a cut.
    ///
    /// @param reason The reason as given (any value; null for none).
    /// @return The reason; empty for none.
    public static String reason(final Object reason) {
        if (reason == null) {
            return "";
        }
        final String text = String.valueOf(reason).replaceAll("\\s+", " ").strip();
        if (text.isEmpty()) {
            return "";
        }
        final String[] words = text.split(" ");
        if (words.length <= MAX_REASON_WORDS) {
            return text;
        }
        return String.join(" ", List.of(words).subList(0, MAX_REASON_WORDS)) + "…";
    }
}
