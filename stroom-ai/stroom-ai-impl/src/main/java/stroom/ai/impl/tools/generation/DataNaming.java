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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.sample.JsonFieldNames;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/// What a mapping's fields are, as far as naming their Data goes ([DataNames#itemName(String, DataNaming)]): which
/// are keys of JSON (the JSON input's own, or JSON a field holds, `json_fields`), their dots separating keys, and the
/// field holding each one's JSON, or the JSON object wrapping it (`wrapper_fields`).
///
/// @param jsonInput     Whether the records are JSON (input `json`): a field held by no json_fields is a path of keys
///                      from the record's top.
/// @param jsonFields    The mapping's json_fields: fields holding JSON text.
/// @param xmlFields     The mapping's xml_fields: fields holding XML text (a path into one is XML, not JSON, where it
///                      is held more closely than by any json_fields).
/// @param wrapperFields The mapping's wrapper_fields: JSON objects wrapping the source's own fields (decided by the
///                      user 2026-12-07), its keys named from below the object as a key of held JSON is named from
///                      below its holder. For naming only: the keys are read as any other key of JSON is.
/// @param join          How a path's keys are joined into one Name (`data_name_join`, decided by the user 2026-12-07:
///                      the source's own key style); [DataNameJoin#UNDERSCORE] for null.
public record DataNaming(boolean jsonInput, List<String> jsonFields, List<String> xmlFields,
                         List<String> wrapperFields, DataNameJoin join) {

    /// The mapping key naming the JSON objects that wrap the source's own fields.
    public static final String WRAPPER_FIELDS = "wrapper_fields";

    /// No field a key of JSON: every Data named as [DataNames#itemName(String)] names it.
    public static final DataNaming NONE = new DataNaming(false, List.of(), List.of());

    // A JSON key in brackets and quotes, its doubled quotes included.
    private static final Pattern BRACKETED = Pattern.compile("\\['(?:[^']|'')*']");
    // What a key of JSON outside brackets never holds: a path into XML's steps, a predicate. An '@' is a key's own
    // (`@timestamp`, `event.@version`): an attribute is a path's step, after a slash or in a predicate.
    private static final Pattern NOT_JSON = Pattern.compile("[/\\[\\]]");

    /// Copies the lists, null as empty.
    public DataNaming {
        jsonFields = copy(jsonFields);
        xmlFields = copy(xmlFields);
        wrapperFields = copy(wrapperFields);
        join = join == null
                ? DataNameJoin.UNDERSCORE
                : join;
    }

    /// A mapping's fields' naming with no wrapper_fields.
    ///
    /// @param jsonInput  Whether the records are JSON.
    /// @param jsonFields The mapping's json_fields.
    /// @param xmlFields  The mapping's xml_fields.
    public DataNaming(final boolean jsonInput, final List<String> jsonFields, final List<String> xmlFields) {
        this(jsonInput, jsonFields, xmlFields, List.of(), DataNameJoin.UNDERSCORE);
    }

    /// A mapping's fields' naming, its keys joined with underscores.
    ///
    /// @param jsonInput     Whether the records are JSON.
    /// @param jsonFields    The mapping's json_fields.
    /// @param xmlFields     The mapping's xml_fields.
    /// @param wrapperFields The mapping's wrapper_fields.
    public DataNaming(final boolean jsonInput,
                      final List<String> jsonFields,
                      final List<String> xmlFields,
                      final List<String> wrapperFields) {
        this(jsonInput, jsonFields, xmlFields, wrapperFields, DataNameJoin.UNDERSCORE);
    }

    /// @param mapping A mapping, or null.
    /// @return Its fields' naming; [#NONE] for null.
    public static DataNaming of(final TranslationMapping mapping) {
        if (mapping == null) {
            return NONE;
        }
        return new DataNaming("json".equals(mapping.input()), mapping.jsonFields(), mapping.xmlFields(),
                mapping.wrapperFields(), mapping.dataNameJoin());
    }

    /// @param mapping A mapping as JSON-like values (its `input`, `json_fields`, `xml_fields`, `wrapper_fields` and
    ///                `data_name_join` read), or null.
    /// @return Its fields' naming; [#NONE] for null.
    public static DataNaming of(final Map<String, ?> mapping) {
        if (mapping == null) {
            return NONE;
        }
        return new DataNaming("json".equals(mapping.get("input")), JsonValues.strings(mapping.get("json_fields")),
                JsonValues.strings(mapping.get("xml_fields")), JsonValues.strings(mapping.get(WRAPPER_FIELDS)),
                DataNameJoin.of(mapping.get(DataNameJoin.KEY)));
    }

    /// @param field A field's name, as the mapping reads it.
    /// @return Its keys below the field holding its JSON or the object wrapping it (`user`, `name` of
    /// `event.user.name` where `event` holds JSON, or is one of the wrapper_fields; of nested holders, below the
    /// innermost); from the record's top for the JSON input's own fields. Null where the field isn't a key of JSON
    /// (a Data Splitter's field, a path into XML).
    public List<String> keysBelowHolder(final String field) {
        if (!jsonKey(field)) {
            return null;
        }
        final String holder = innermost(MappingFacts.heldJsonField(jsonFields, field),
                MappingFacts.heldJsonField(wrapperFields, field));
        return JsonFieldNames.keys(holder == null
                ? field
                : JsonFieldNames.below(holder, field));
    }

    /// @param field A field's name, as the mapping reads it.
    /// @return Its keys from the record's top, the holding field's included (`event`, `user`, `name`); null where
    /// the field isn't a key of JSON.
    public List<String> keys(final String field) {
        return jsonKey(field)
                ? JsonFieldNames.keys(field)
                : null;
    }

    /// @param field A field's name.
    /// @return Whether it reads as keys of JSON: no slash or predicate outside a bracketed key (an '@' in a dotted
    /// key is the key's own).
    public static boolean jsonPath(final String field) {
        return field != null && !NOT_JSON.matcher(BRACKETED.matcher(field).replaceAll("")).find();
    }

    // The longer (inner) of two holders of a field, either null.
    private static String innermost(final String held, final String wrapper) {
        if (held == null) {
            return wrapper;
        }
        return wrapper != null && wrapper.length() > held.length()
                ? wrapper
                : held;
    }

    private static List<String> copy(final List<String> list) {
        return list == null
                ? List.of()
                : List.copyOf(list);
    }

    // Whether a field is a key of JSON: held by json_fields more closely than by xml_fields, or the JSON input's own
    // and no path into XML (no slash, no predicate; an '@' in a dotted key is the key's own).
    private boolean jsonKey(final String field) {
        if (field == null || field.isEmpty()) {
            return false;
        }
        final MappingFacts.HeldField held = MappingFacts.heldField(jsonFields, xmlFields, field);
        if (held != null) {
            return !held.xml() && jsonPath(field);
        }
        return jsonInput && jsonPath(field);
    }
}
