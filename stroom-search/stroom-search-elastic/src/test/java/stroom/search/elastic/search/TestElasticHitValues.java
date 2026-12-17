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
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.Severity;

import co.elastic.clients.json.JsonData;
import jakarta.json.Json;
import jakarta.json.JsonReader;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestElasticHitValues {

    private final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();

    @Test
    void aFieldWithManyValuesGivesAListEvenOfOne() {
        final ElasticHitValues hitValues = hitValues(fieldIndex("tags"), Set.of("tags"), new ElasticQueryParams());

        assertThat(hitValues.valueOf(fields("""
                {"tags": ["a", "b"]}"""), "tags"))
                .isEqualTo(ValList.ofAny(List.of(ValString.create("a"), ValString.create("b"))));
        assertThat(hitValues.valueOf(fields("""
                {"tags": ["a"]}"""), "tags"))
                .isEqualTo(ValList.ofAny(List.of(ValString.create("a"))));
        assertThat(hitValues.valueOf(fields("{}"), "tags")).isNull();
        assertThat(errorConsumer.getErrorMessages()).isEmpty();
    }

    // A search's slices share its query, so a field is warned of once in the search.
    @Test
    void anotherFieldGivesItsFirstAndIsWarnedOfOnceInTheSearch() {
        final ElasticQueryParams queryParams = new ElasticQueryParams();
        final Map<String, JsonData> fields = fields("""
                {"host": ["h1", "h2"]}""");
        for (int slice = 0; slice < 3; slice++) {
            final ElasticHitValues hitValues = hitValues(fieldIndex("host"), Set.of(), queryParams);
            assertThat(hitValues.valueOf(fields, "host")).isEqualTo(ValString.create("h1"));
            assertThat(hitValues.valueOf(fields, "missing")).isNull();
        }

        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getSeverity, ErrorMessage::getMessage)
                .containsExactly(tuple(Severity.WARNING,
                        "The field 'host' had more than one value, but only its first is used. Set the field as "
                        + "having many values to have them all as a list"));
    }

    // The query's types were read before the field was set as having many, so the user need only run it again.
    @Test
    void aFieldSetSinceTheQuerysTypesWereReadSaysToRunItAgain() {
        final FieldIndex fieldIndex = fieldIndex("host");
        fieldIndex.setFieldTypes(List.of(QueryField.createText("host")));
        final ElasticHitValues hitValues = hitValues(fieldIndex, Set.of("host"), new ElasticQueryParams());

        assertThat(hitValues.valueOf(fields("""
                {"host": ["h1", "h2"]}"""), "host"))
                .isEqualTo(ValString.create("h1"));
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .singleElement()
                .asString()
                .contains("set as having many values after the query's field types were read")
                .contains("run the query again");
    }

    // A value no type can hold is an error of the field, not of the hit, so the hit's other fields are kept.
    @Test
    void aValueNoTypeCanHoldIsAnError() {
        final ElasticHitValues hitValues = hitValues(fieldIndex("big", "small"), Set.of(), new ElasticQueryParams());
        final Map<String, JsonData> fields = fields("""
                {"big": [18446744073709551615], "small": [3]}""");

        assertThat(hitValues.valueOf(fields, "big")).isInstanceOf(ValErr.class);
        assertThat(hitValues.valueOf(fields, "small")).isEqualTo(ValLong.create(3));
    }

    // A dense vector is an array of numbers, so is always a list. A multi-field has the values of the field it
    // belongs to, so has its setting. A virtual field's settings aren't those of the mapped field of its name.
    @Test
    void getManyValuesFieldNames() {
        final ElasticIndexDoc index = ElasticIndexDoc.builder()
                .uuid("uuid")
                .name("index")
                .fields(List.of(field("tags", FieldType.TEXT, null),
                        field("tags.keyword", FieldType.KEYWORD, "tags"),
                        field("vector", FieldType.DENSE_VECTOR, null),
                        field("host", FieldType.TEXT, null),
                        field("host.keyword", FieldType.KEYWORD, "host"),
                        field("clash", FieldType.KEYWORD, null)))
                .fieldSettings(List.of(
                        ElasticIndexFieldSettings.builder("tags").manyValues(true).build(),
                        ElasticIndexFieldSettings.builder("host").manyValues(false).build(),
                        ElasticIndexFieldSettings.builder("clash").manyValues(true)
                                .virtualGroups(List.of()).build()))
                .build();

        assertThat(ElasticHitValues.getManyValuesFieldNames(index))
                .containsExactlyInAnyOrder("tags", "tags.keyword", "vector");
    }

    private ElasticHitValues hitValues(final FieldIndex fieldIndex,
                                       final Set<String> manyValuesFieldNames,
                                       final ElasticQueryParams queryParams) {
        return new ElasticHitValues(fieldIndex, Set.of(), Set.of(), manyValuesFieldNames,
                queryParams::firstWarningOf, errorConsumer);
    }

    private static FieldIndex fieldIndex(final String... fieldNames) {
        final FieldIndex fieldIndex = new FieldIndex();
        for (final String fieldName : fieldNames) {
            fieldIndex.create(fieldName);
        }
        return fieldIndex;
    }

    private static ElasticIndexField field(final String name, final FieldType type, final String multiFieldParent) {
        return ElasticIndexField.builder()
                .fldName(name)
                .fldType(type)
                .multiFieldParent(multiFieldParent)
                .build();
    }

    private static Map<String, JsonData> fields(final String json) {
        final Map<String, JsonData> fields = new HashMap<>();
        try (final JsonReader reader = Json.createReader(new StringReader(json))) {
            reader.readObject().forEach((key, value) -> fields.put(key, JsonData.of(value)));
        }
        return fields;
    }
}
