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

package stroom.search.elastic.search;

import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.FieldValues;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValJson;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;

import co.elastic.clients.json.JsonData;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/// Makes the values of a hit's fields as a search gives them. A field that a hit can have many values of gives a
/// list of them all, and any other its first, with a warning once in the search of each field that had more. A JSON
/// field, as an `object` or `flattened` field, gives its JSON from the hit's source, as Elasticsearch's fields hold
/// only an object's leaves.
final class ElasticHitValues {

    private final FieldIndex fieldIndex;
    private final Set<String> dateFieldNames;
    private final Set<String> ipFieldNames;
    private final Set<String> manyValuesFieldNames;
    private final Set<String> jsonFieldNames;
    // True the first time it is given a field's name in the search, so that each is warned of once.
    private final Predicate<String> firstWarning;
    private final ErrorConsumer errorConsumer;

    /// @param fieldIndex           The fields of the search, with the types its expressions were checked against.
    /// @param dateFieldNames       The names of the fields of dates.
    /// @param ipFieldNames         The names of the fields of IP addresses.
    /// @param manyValuesFieldNames The names of the fields that the index says can have many values.
    /// @param jsonFieldNames       The names of the fields of JSON.
    /// @param firstWarning         True the first time it is given a field's name in the search.
    /// @param errorConsumer        Where to warn of a field that had more than one value where it can't, or null
    ///                             for nowhere.
    ElasticHitValues(final FieldIndex fieldIndex,
                     final Set<String> dateFieldNames,
                     final Set<String> ipFieldNames,
                     final Set<String> manyValuesFieldNames,
                     final Set<String> jsonFieldNames,
                     final Predicate<String> firstWarning,
                     final ErrorConsumer errorConsumer) {
        this.fieldIndex = fieldIndex;
        this.dateFieldNames = dateFieldNames;
        this.ipFieldNames = ipFieldNames;
        this.manyValuesFieldNames = manyValuesFieldNames;
        this.jsonFieldNames = jsonFieldNames;
        this.firstWarning = firstWarning;
        this.errorConsumer = errorConsumer;
    }

    /// Makes the values of the hits of a search of an index.
    ///
    /// @param elasticIndex  The index.
    /// @param fieldIndex    The fields of the search.
    /// @param queryParams   The search's query, which knows the fields that it has warned of.
    /// @param errorConsumer Where to warn, or null for nowhere.
    /// @return The values of the search's hits.
    static ElasticHitValues of(final ElasticIndexDoc elasticIndex,
                               final FieldIndex fieldIndex,
                               final ElasticQueryParams queryParams,
                               final ErrorConsumer errorConsumer) {
        return new ElasticHitValues(fieldIndex,
                ElasticSearchTaskHandler.getDateFieldNames(elasticIndex),
                ElasticSearchTaskHandler.getIpFieldNames(elasticIndex),
                getManyValuesFieldNames(elasticIndex),
                getJsonFieldNames(elasticIndex),
                queryParams::firstWarningOf,
                errorConsumer);
    }

    /// Gives the names of the fields of an index that a search gives as lists.
    ///
    /// @param elasticIndex The index.
    /// @return The names.
    static Set<String> getManyValuesFieldNames(final ElasticIndexDoc elasticIndex) {
        return NullSafe.list(elasticIndex.getFields())
                .stream()
                .filter(field -> ElasticSearchProvider.isManyValues(elasticIndex, field))
                .map(field -> field.getFldName())
                .collect(Collectors.toSet());
    }

    /// Gives the names of the fields of an index that hold JSON.
    ///
    /// @param elasticIndex The index.
    /// @return The names.
    static Set<String> getJsonFieldNames(final ElasticIndexDoc elasticIndex) {
        return NullSafe.list(elasticIndex.getFields())
                .stream()
                .filter(field -> FieldType.JSON.equals(field.getFldType()))
                .map(field -> field.getFldName())
                .collect(Collectors.toSet());
    }

    /// @return The names of the fields of dates.
    Set<String> getDateFieldNames() {
        return dateFieldNames;
    }

    /// @param fieldName The name of a field.
    /// @return True if the field holds JSON, which comes from the hit's source.
    boolean isJson(final String fieldName) {
        return jsonFieldNames.contains(fieldName);
    }

    /// Gives the JSON of a field from a hit's source. A name with dots is found whether the source holds its parts
    /// as objects, as one name, or any mix of the two. Once the path crosses an array, the value is an array with
    /// an element for each of its elements, null where one has no value, so it has the same shape in every hit.
    ///
    /// @param source    The hit's source, which holds only the JSON fields the search asked for, or null for none.
    /// @param fieldName The name of the field.
    /// @return The JSON, or a Java null if the hit has none, or an error if it can't be read.
    static Val jsonOf(final ObjectNode source, final String fieldName) {
        if (source == null) {
            return null;
        }
        final JsonNode found = find(source, fieldName);
        if (found == null || found.isNull()) {
            return null;
        }
        try {
            return ValJson.parse(found.toString());
        } catch (final RuntimeException e) {
            return ValErr.create("The JSON of field '" + fieldName + "' can't be read: " + e.getMessage());
        }
    }

    // The value at a path of names, or a Java null if there is none. An object may hold the whole of the path as
    // one name, the parts of what it holds as names that start with the path and a dot, or the path's first parts
    // as one name, in any split of them.
    private static JsonNode find(final JsonNode node, final String path) {
        if (node.isArray()) {
            final ArrayNode values = JsonNodeFactory.instance.arrayNode();
            boolean any = false;
            for (int i = 0; i < node.size(); i++) {
                final JsonNode value = find(node.get(i), path);
                any = any || value != null;
                values.add(value == null
                        ? JsonNodeFactory.instance.nullNode()
                        : value);
            }
            return any
                    ? values
                    : null;
        } else if (!node.isObject()) {
            return null;
        }
        final JsonNode whole = node.get(path);
        final ObjectNode dotted = dottedPartsOf((ObjectNode) node, path);
        if (whole != null) {
            if (dotted != null && whole.isObject()) {
                final ObjectNode merged = (ObjectNode) whole.deepCopy();
                merge(merged, dotted);
                return merged;
            }
            return whole;
        } else if (dotted != null) {
            return dotted;
        }
        int dot = path.lastIndexOf('.');
        while (dot > 0) {
            final JsonNode part = node.get(path.substring(0, dot));
            if (part != null) {
                final JsonNode value = find(part, path.substring(dot + 1));
                if (value != null) {
                    return value;
                }
            }
            dot = path.lastIndexOf('.', dot - 1);
        }
        return null;
    }

    // The names of an object that start with the path and a dot, as an object of what follows, or null if none do.
    private static ObjectNode dottedPartsOf(final ObjectNode object, final String path) {
        final String prefix = path + ".";
        ObjectNode parts = null;
        for (final Map.Entry<String, JsonNode> entry : object.properties()) {
            if (entry.getKey().startsWith(prefix) && entry.getKey().length() > prefix.length()) {
                if (parts == null) {
                    parts = JsonNodeFactory.instance.objectNode();
                }
                put(parts, entry.getKey().substring(prefix.length()), entry.getValue().deepCopy());
            }
        }
        return parts;
    }

    // Puts a value at a path of names with dots, as objects, keeping the rest as one name where a part isn't one.
    private static void put(final ObjectNode object, final String path, final JsonNode value) {
        final int dot = path.indexOf('.');
        if (dot > 0) {
            final JsonNode child = object.get(path.substring(0, dot));
            if (child == null) {
                final ObjectNode created = object.putObject(path.substring(0, dot));
                put(created, path.substring(dot + 1), value);
                return;
            } else if (child.isObject()) {
                put((ObjectNode) child, path.substring(dot + 1), value);
                return;
            }
        }
        final JsonNode existing = object.get(path);
        if (existing != null && existing.isObject() && value.isObject()) {
            merge((ObjectNode) existing, (ObjectNode) value);
        } else {
            object.set(path, value);
        }
    }

    // Puts the names of one object into another, merging the objects that both have.
    private static void merge(final ObjectNode target, final ObjectNode source) {
        for (final Map.Entry<String, JsonNode> entry : source.properties()) {
            final JsonNode existing = target.get(entry.getKey());
            if (existing != null && existing.isObject() && entry.getValue().isObject()) {
                merge((ObjectNode) existing, (ObjectNode) entry.getValue());
            } else {
                target.set(entry.getKey(), entry.getValue());
            }
        }
    }

    /// Gives every value of a field of a hit, as Stroom reads it, for the check.
    ///
    /// @param hit       The fields of the hit.
    /// @param fieldName The name of the field.
    /// @return The values, empty if it has none.
    List<Val> valuesOf(final Map<String, JsonData> hit, final String fieldName) {
        return ElasticSearchTaskHandler.valuesOf(hit, fieldName, dateFieldNames, ipFieldNames);
    }

    /// Gives the value of a field of a hit, as its row has it.
    ///
    /// @param hit       The fields of the hit.
    /// @param fieldName The name of the field.
    /// @return A list of the values of a field that can have many, even of one, or else the first value, or a Java
    ///         null if the hit has none.
    Val valueOf(final Map<String, JsonData> hit, final String fieldName) {
        final List<Val> values = valuesOf(hit, fieldName);
        if (values.isEmpty()) {
            return null;
        }
        final boolean set = manyValuesFieldNames.contains(fieldName);
        if (FieldValues.isManyValues(fieldIndex, fieldName, set)) {
            return FieldValues.of(values, true);
        }
        if (values.size() > 1 && errorConsumer != null && firstWarning.test(fieldName)) {
            errorConsumer.add(Severity.WARNING, () -> FieldValues.tooManyMessage(fieldName, set));
        }
        return values.getFirst();
    }
}
