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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// What the side calls' compact answers share ([ModelSideCalls]): an entry given as an array of its values in a
/// set order rather than an object repeating its keys (decided by the user, 2026-11-28: fewer output tokens), read
/// back into the keyed form the tools check (an object, as a model may still answer, kept as it is); and a reason
/// cut to a few words.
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

    private SideCallAnswers() {
        // Static only.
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
