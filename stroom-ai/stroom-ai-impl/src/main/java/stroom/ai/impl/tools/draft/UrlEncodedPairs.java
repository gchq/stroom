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
import stroom.ai.impl.tools.generation.KeyValuePairs;
import stroom.ai.impl.tools.generation.Pairs;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// Key/value pairs joined by `&` (a form body or a query string, `name=Alice+Smith&email=alice%40example.org`) are
/// URL-encoded by the format's own rules, so the draft reads each such pair's value decoded (decided by the user
/// 2026-12-03): every pairs entry reading them (style `ampersands`) is given `transform: url_decode` (Stroom's
/// `decode-url`: `%XX` as its byte, `+` as a space), unless it has a transform (`none` keeps the values as written).
/// Format-level knowledge only: the pairs' style, as the draft reads them.
final class UrlEncodedPairs {

    private UrlEncodedPairs() {
        // Static only.
    }

    /// Gives each pairs entry reading pairs joined by `&` the transform, and says so in a note.
    ///
    /// @param mapping The draft's mapping: its pairs entries are given the transform.
    /// @param notes   The draft's notes, added to.
    static void decode(final Map<String, Object> mapping, final List<String> notes) {
        final List<String> given = new ArrayList<>();
        for (final Map<String, Object> entry : JsonValues.maps(mapping.get("pairs"))) {
            if (Pairs.JOINED.get('&').equals(entry.get("style")) && !JsonValues.truthy(entry.get("transform"))) {
                entry.put("transform", Pairs.URL_DECODE);
                given.addAll(KeyValuePairs.fromJson(entry).fieldNames());
            }
        }
        if (given.isEmpty()) {
            return;
        }
        notes.add(ToolText.repr(given) + " are pairs joined by '&', URL-encoded as a form or query string: the draft "
                  + "reads them with transform " + Pairs.URL_DECODE + " (Stroom's decode-url: %XX as its "
                  + "character, + as a space). To keep them as written, give their pairs entry transform none.");
    }
}
