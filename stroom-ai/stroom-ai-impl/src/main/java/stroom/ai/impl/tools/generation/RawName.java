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

import java.util.List;
import java.util.Map;

/// A record field read by its name exactly as the records spell it (a translation mapping's `raw_names`, decided by
/// the user 2026-12-13): where two of a record's names normalise alike (JSON keys `" user "` and `"user"`, CSV
/// headings `Host Name` and ` Host Name `), each is read by its own spelling, under the name the mapping gives it (the
/// normalised name, or the one the user renamed it to). Every other field is read by its normalised name
/// ([XPathText#fieldText(String, String)]).
///
/// @param field The field's name in the mapping, normalised ([FieldNames]).
/// @param raw   Its name as the records spell it: a JSON field's keys from the top, dotted ([stroom.ai.impl.tools
///              .sample.JsonFieldNames]), or a Data Splitter's data element's name.
public record RawName(String field, String raw) {

    /// The mapping's field normalised.
    public RawName {
        field = FieldNames.normalise(field);
    }

    /// Reads one from JSON-like values: lax types, every error collected.
    ///
    /// @param reader The reader, collecting the errors.
    /// @param input  The value given.
    /// @param loc    Where it is.
    /// @return It, or null (with the errors noted) if it doesn't validate.
    static RawName read(final ModelReader reader, final Object input, final List<Object> loc) {
        final ModelReader.Fields fields = reader.fields(input, loc, "RawName");
        if (fields == null) {
            return null;
        }
        final RawName name = new RawName(fields.requiredString("field"), fields.requiredString("raw"));
        if (fields.ok() && (name.field().isEmpty() || name.raw().isEmpty())) {
            fields.valueError("raw_names: a field and its raw name are both needed");
        }
        return fields.ok()
                ? name
                : null;
    }

    /// @param mode How to write it.
    /// @return It as JSON.
    public Map<String, Object> toJson(final DumpMode mode) {
        return mode.builder()
                .put("field", field, null)
                .put("raw", raw, null)
                .build();
    }
}
