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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.SideCallAnswers;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Reads the JSON in a side call's answer as a model gives it, with or without a schema: in a code fence, with prose
/// around it, or escaped. A text holding none is null, never an empty answer, so that the side call is asked again
/// rather than its unreadable answer taken (and kept) as one that says nothing.
final class SideCallJson {

    // A list of rows of a key and a value, each a string: a strict schema has no keys of the model's own choosing.
    private static final String ROWS = """
            {"type": "array", "items": {"type": "object", "properties": {"%s": {"type": "string"}, \
            "%s": {"type": "string"}}, "required": ["%s", "%s"], "additionalProperties": false}}""";
    private static final Pattern JSON_OBJECT = Pattern.compile("\\{[\\s\\S]*}");
    private static final Pattern JSON_ARRAY = Pattern.compile("\\[[\\s\\S]*]");

    private SideCallJson() {
        // Static only.
    }

    /// @param text A side call's answer (null for none).
    /// @return The first JSON object in it, to the last closing brace; null where it has none or it can't be read.
    static Map<String, Object> object(final String text) {
        final Matcher matcher = JSON_OBJECT.matcher(SideCallAnswers.json(text));
        if (!matcher.find()) {
            return null;
        }
        try {
            final Map<?, ?> read = JsonUtil.readValue(matcher.group(), Map.class);
            if (read == null) {
                return null;
            }
            final Map<String, Object> out = new LinkedHashMap<>();
            read.forEach((key, value) -> out.put(String.valueOf(key), value));
            return out;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// @param text A side call's answer (null for none).
    /// @return The first JSON array in it, to the last closing bracket; null where it has none or it can't be read.
    static List<?> array(final String text) {
        final Matcher matcher = JSON_ARRAY.matcher(SideCallAnswers.json(text));
        if (!matcher.find()) {
            return null;
        }
        try {
            return JsonUtil.readValue(matcher.group(), List.class);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// @param key   The rows' key's name, e.g. "value".
    /// @param value The rows' value's name, e.g. "to".
    /// @return The JSON schema of a list of rows of the two, each a string.
    static String rowsSchema(final String key, final String value) {
        return ROWS.formatted(key, value, key, value);
    }

    /// Reads rows of a key and a value into a map, as a schema asks for them (`[{"value": "Success", "to": "true"}]`);
    /// an object of them (`{"Success": true}`, as a model may answer without a schema) is read as it is. The values
    /// are strings, as a placement takes them (a model answers true for "true"); a row with no key is left out.
    ///
    /// @param given The rows, or an object.
    /// @param key   The rows' key's name.
    /// @param value The rows' value's name.
    /// @return The map, in order; null where it is neither rows nor an object.
    static Map<String, String> rows(final Object given, final String key, final String value) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (given instanceof final Map<?, ?> map) {
            map.forEach((from, to) -> out.put(String.valueOf(from), String.valueOf(to)));
            return out;
        }
        if (!(given instanceof final List<?> list)) {
            return null;
        }
        for (final Object item : list) {
            if (item instanceof final Map<?, ?> row && row.get(key) != null
                && !NullSafe.isBlankString(String.valueOf(row.get(key)))) {
                out.putIfAbsent(String.valueOf(row.get(key)), String.valueOf(row.get(value)));
            }
        }
        return out;
    }
}
