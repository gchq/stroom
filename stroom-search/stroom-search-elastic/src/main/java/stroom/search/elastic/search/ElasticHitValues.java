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

import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.FieldValues;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;

import co.elastic.clients.json.JsonData;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/// Makes the values of a hit's fields as a search gives them. A field that a hit can have many values of gives a
/// list of them all, and any other its first, with a warning once in the search of each field that had more.
final class ElasticHitValues {

    private final FieldIndex fieldIndex;
    private final Set<String> dateFieldNames;
    private final Set<String> ipFieldNames;
    private final Set<String> manyValuesFieldNames;
    // True the first time it is given a field's name in the search, so that each is warned of once.
    private final Predicate<String> firstWarning;
    private final ErrorConsumer errorConsumer;

    /// @param fieldIndex           The fields of the search, with the types its expressions were checked against.
    /// @param dateFieldNames       The names of the fields of dates.
    /// @param ipFieldNames         The names of the fields of IP addresses.
    /// @param manyValuesFieldNames The names of the fields that the index says can have many values.
    /// @param firstWarning         True the first time it is given a field's name in the search.
    /// @param errorConsumer        Where to warn of a field that had more than one value where it can't, or null
    ///                             for nowhere.
    ElasticHitValues(final FieldIndex fieldIndex,
                     final Set<String> dateFieldNames,
                     final Set<String> ipFieldNames,
                     final Set<String> manyValuesFieldNames,
                     final Predicate<String> firstWarning,
                     final ErrorConsumer errorConsumer) {
        this.fieldIndex = fieldIndex;
        this.dateFieldNames = dateFieldNames;
        this.ipFieldNames = ipFieldNames;
        this.manyValuesFieldNames = manyValuesFieldNames;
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

    /// @return The names of the fields of dates.
    Set<String> getDateFieldNames() {
        return dateFieldNames;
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
