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

package stroom.query.api.datasource;

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestQueryField {

    @Test
    void testSerialisation_queryOptionSet() {
        final QueryField field = QueryField.builder()
                .fldName("user.name")
                .fldType(FieldType.KEYWORD)
                .queryOptionSet(QueryOptionSetFixtures.SET_A)
                .build();

        final String json = JsonUtil.writeValueAsString(field, false);
        // The definitions travel with the field, so the UI needs no knowledge of the data source
        assertThat(json)
                .contains("\"queryOptionSet\":{\"definitions\":[{\"id\":\"toggle\"");

        final QueryField field2 = JsonUtil.readValue(json, QueryField.class);
        assertThat(field2.getQueryOptionSet())
                .isEqualTo(QueryOptionSetFixtures.SET_A);
        assertThat(field2.copy().build().getQueryOptionSet())
                .isEqualTo(QueryOptionSetFixtures.SET_A);
    }

    @Test
    void newTypesHaveFactories() {
        assertThat(QueryField.createDuration("d").getFldType()).isEqualTo(FieldType.DURATION);
        assertThat(QueryField.createDuration("d").getConditionSet()).isEqualTo(ConditionSet.DEFAULT_NUMERIC);
        assertThat(QueryField.createDecimal("d").getFldType()).isEqualTo(FieldType.DECIMAL);
        assertThat(QueryField.createDecimal("d").getConditionSet()).isEqualTo(ConditionSet.DEFAULT_NUMERIC);
        assertThat(QueryField.createDay("d").getFldType()).isEqualTo(FieldType.DAY);
        assertThat(QueryField.createDay("d").getConditionSet()).isEqualTo(ConditionSet.DEFAULT_DATE);
        assertThat(QueryField.createDay("d", false).queryable()).isFalse();
        assertThat(QueryField.createDuration("d").queryable()).isTrue();
    }

    // A duration, decimal or day is compared as a number or a date is, in Stroom and in Solr and Elasticsearch.
    @Test
    void newTypesHaveConditions() {
        assertThat(ConditionSet.getDefault(FieldType.DURATION)).isEqualTo(ConditionSet.DEFAULT_NUMERIC);
        assertThat(ConditionSet.getDefault(FieldType.DECIMAL)).isEqualTo(ConditionSet.DEFAULT_NUMERIC);
        assertThat(ConditionSet.getDefault(FieldType.DAY)).isEqualTo(ConditionSet.DEFAULT_DATE);
        assertThat(ConditionSet.getSolr(FieldType.DURATION)).isEqualTo(ConditionSet.SOLR_NUMERIC);
        assertThat(ConditionSet.getSolr(FieldType.DECIMAL)).isEqualTo(ConditionSet.SOLR_NUMERIC);
        assertThat(ConditionSet.getSolr(FieldType.DAY)).isEqualTo(ConditionSet.SOLR_DATE);
        assertThat(ConditionSet.getUiDefaultConditions(FieldType.DURATION)).isEqualTo(ConditionSet.UI_NUMERIC);
        assertThat(ConditionSet.getUiDefaultConditions(FieldType.DECIMAL)).isEqualTo(ConditionSet.UI_NUMERIC);
        assertThat(ConditionSet.getUiDefaultConditions(FieldType.DAY)).isEqualTo(ConditionSet.UI_DATE);
    }

    // A field saved with a type's old name reads as the type.
    @Test
    void legacyTypeNamesAreRead() {
        for (final String json : new String[]{"Duration", "Decimal", "Day"}) {
            final QueryField field = JsonUtil.readValue(
                    "{\"type\":\"" + json + "\",\"name\":\"f\"}", QueryField.class);
            assertThat(field.getFldType().getTypeName()).isEqualTo(json);
        }
    }

    @Test
    void testSerialisation_noQueryOptionSet() {
        final QueryField field = QueryField.createKeyword("user.name");

        final String json = JsonUtil.writeValueAsString(field, false);
        assertThat(json)
                .doesNotContain("queryOptionSet");
        assertThat(JsonUtil.readValue(json, QueryField.class).getQueryOptionSet())
                .isNull();
    }
}
