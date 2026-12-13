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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.sample.JsonFieldNames;
import stroom.ai.impl.tools.sample.SplitterDryRun;

import java.util.ArrayList;
import java.util.List;

/// How the XSLT reads the fields of a clash ([RawName]): fields whose names normalise alike in the records, each
/// read by its own spelling rather than by the normalised name, which would read them all.
///
/// - JSON: a field the mapping names by its raw key reads that key exactly (`*[@key=' user ']`); the one under the
///   normalised name reads the key normalised, but none of the others' spellings
///   (`*[normalize-space(@key)='user'][not(@key = (' user '))]`), whichever of them the records spell exactly.
/// - Data Splitter: Stroom writes a data element's name trimmed, so two names alike once trimmed (` Host Name ` and
///   `Host Name`) are two data elements of one name: each is read by its place among them, in the order the
///   mapping's `raw_names` give them (the records' order, as the draft writes them): `data[@name='Host Name'][2]`.
///   Others read their names as written (`data[@name='Host  Name']`).
final class RawNames {

    private RawNames() {
        // Static only.
    }

    /// @param mapping   A mapping.
    /// @param fieldName One of its fields.
    /// @return How the XSLT reads it where it is one of a clash the mapping's `raw_names` name; else null (read by
    /// its normalised name).
    static String read(final TranslationMapping mapping, final String fieldName) {
        if (mapping.rawNames().isEmpty() || fieldName == null) {
            return null;
        }
        final boolean json = "json".equals(mapping.input());
        if (!json && !"data_splitter".equals(mapping.input())) {
            return null;
        }
        final RawName own = mapping.rawNames().stream().filter(raw -> raw.field().equals(fieldName)).findFirst()
                .orElse(null);
        final String normal = own == null
                ? fieldName
                : normalised(own.raw(), json);
        final List<RawName> clash = mapping.rawNames().stream()
                .filter(raw -> normalised(raw.raw(), json).equals(normal))
                .toList();
        if (clash.isEmpty()) {
            return null;
        }
        return json
                ? jsonRead(own, normal, clash)
                : dataRead(own, normal, clash);
    }

    private static String normalised(final String raw, final boolean json) {
        return json
                ? FieldNames.normaliseJson(raw)
                : FieldNames.normalise(raw);
    }

    // A JSON key of a clash: its own spelling exactly; the field under the normalised name (spelt so, or by none of
    // the others' spellings) normalised but none of the others'.
    private static String jsonRead(final RawName own, final String normal, final List<RawName> clash) {
        final List<String> normalKeys = JsonFieldNames.keys(normal);
        final List<String> steps = new ArrayList<>();
        for (int n = 0; n < normalKeys.size() - 1; n++) {
            steps.add(XPathText.jsonKeyStep(normalKeys.get(n)));
        }
        final String leaf = normalKeys.getLast();
        if (own != null && !own.raw().equals(normal)) {
            steps.add(XPathText.exactJsonKeyStep(JsonFieldNames.keys(own.raw()).getLast()));
        } else {
            final List<String> others = clash.stream()
                    .map(RawName::raw)
                    .filter(raw -> !raw.equals(normal))
                    .map(raw -> XPathText.literal(JsonFieldNames.keys(raw).getLast()))
                    .distinct()
                    .toList();
            steps.add(XPathText.jsonKeyStep(leaf) + (others.isEmpty()
                    ? ""
                    : "[not(@key = (" + String.join(", ", others) + "))]"));
        }
        return String.join("/", steps);
    }

    // A Data Splitter name of a clash: its name as Stroom writes it (trimmed), by its place among the clash's names
    // written alike.
    private static String dataRead(final RawName own, final String normal, final List<RawName> clash) {
        final String raw = own == null
                ? normal
                : own.raw();
        final String written = SplitterDryRun.asWritten(raw);
        final List<RawName> alike = clash.stream()
                .filter(each -> SplitterDryRun.asWritten(each.raw()).equals(written))
                .toList();
        final int place = alike.stream().map(RawName::raw).toList().indexOf(raw);
        return XPathText.exactDataStep(written) + (alike.size() > 1 && place >= 0
                ? "[" + (place + 1) + "]"
                : "") + "/@value";
    }
}
