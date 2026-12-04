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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.Pairs;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Key/value pairs joined by `&` (a form body or a query string, `name=Alice+Smith&email=alice%40example.org`) are
/// URL-encoded by the format's own rules, so the draft reads each such pair's value decoded (decided by the user
/// 2026-12-03): every entry reading one is given `transform: url_decode` (Stroom's `decode-url`: `%XX` as its byte,
/// `+` as a space), unless it has a transform (`none` keeps the value as written) or a time format. Format-level
/// knowledge only: the pairs' style, as the draft reads them ([Pairs#readsAmpersands]).
final class UrlEncodedPairs {

    private UrlEncodedPairs() {
        // Static only.
    }

    /// Gives each entry reading a pair joined by `&` the transform, and says so in a note.
    ///
    /// @param mapping The draft's mapping: its extract entries say which fields are such pairs; its common entries
    ///                and its rules' fields are given the transform.
    /// @param notes   The draft's notes, added to.
    static void decode(final Map<String, Object> mapping, final List<String> notes) {
        final Set<String> encoded = new LinkedHashSet<>();
        for (final Map<String, Object> extract : JsonValues.maps(mapping.get("extract"))) {
            if (Pairs.readsAmpersands(ToolText.str(extract.get("regex")))) {
                encoded.addAll(JsonValues.strings(extract.get("names")));
            }
        }
        encoded.remove("");
        if (encoded.isEmpty()) {
            return;
        }
        final List<String> given = transform(mapping, encoded);
        if (given.isEmpty()) {
            return;
        }
        notes.add(ToolText.repr(given) + " are pairs joined by '&', URL-encoded as a form or query string: the draft "
                  + "reads them with transform " + Pairs.URL_DECODE + " (Stroom's decode-url: %XX as its "
                  + "character, + as a space). To keep one as written, give its entry transform none.");
    }

    // Each entry reading one of the fields given the transform, unless it has one or a time format: the fields so
    // read, in the order first read.
    private static List<String> transform(final Map<String, Object> mapping, final Set<String> fields) {
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        final Set<String> given = new LinkedHashSet<>();
        for (final Map<String, Object> entry : entries) {
            final Object field = entry.get("field");
            if (field instanceof final String name && fields.contains(name)
                && !JsonValues.truthy(entry.get("transform")) && !JsonValues.truthy(entry.get("time_format"))) {
                entry.put("transform", Pairs.URL_DECODE);
                given.add(name);
            }
        }
        return List.copyOf(given);
    }
}
