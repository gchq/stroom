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

package stroom.ai.impl.tools.timeline;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// An answer of entries by key, as a side call's strict schema asks for it: a list of rows under one key, each row's
/// first value its key (`{"codes": [["4624", "active", ""], ...]}`), since a strict schema can't have an object of
/// free keys. Read into the entries by key the tools check, an answer given as such an object (as a model asked
/// without the schema may still give it) read as it is.
final class KeyedRows {

    private KeyedRows() {
        // Static only.
    }

    /// Reads an answer's entries by their keys.
    ///
    /// @param json The answer's JSON object.
    /// @param key  The key its rows are under.
    /// @return Each row's values after its first (a list), by its first; where the answer is no such list of rows,
    /// its own entries, their keys as text. A row that isn't a list with a first value is left out.
    static Map<String, Object> read(final Map<?, ?> json, final String key) {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (json == null) {
            return out;
        }
        if (json.size() == 1 && json.get(key) instanceof final List<?> rows && isRows(rows)) {
            for (final Object row : rows) {
                if (row instanceof final List<?> values && !values.isEmpty() && values.getFirst() != null) {
                    out.put(String.valueOf(values.getFirst()), List.copyOf(values.subList(1, values.size()).stream()
                            .map(value -> value == null
                                    ? ""
                                    : value)
                            .toList()));
                }
            }
            return out;
        }
        json.forEach((entryKey, value) -> out.put(String.valueOf(entryKey), value));
        return out;
    }

    // True if the list is empty or its first value is a list: rows, not an entry's own list of values.
    private static boolean isRows(final List<?> list) {
        return list.isEmpty() || list.getFirst() instanceof List;
    }
}
