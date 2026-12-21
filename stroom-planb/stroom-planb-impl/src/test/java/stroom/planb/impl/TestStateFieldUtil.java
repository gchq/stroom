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

package stroom.planb.impl;

import stroom.planb.shared.KeyType;
import stroom.planb.shared.PlanBDoc;
import stroom.planb.shared.StateKeySchema;
import stroom.planb.shared.StateSettings;
import stroom.planb.shared.StateType;
import stroom.planb.shared.StateValueSchema;
import stroom.planb.shared.StateValueType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestStateFieldUtil {

    /// The key of a store has the type of its schema's keys, and a key that can be of any type, as one of a
    /// variable schema or a lookup table, is of any type.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "BOOLEAN|BOOLEAN",
            "BYTE|INTEGER",
            "SHORT|INTEGER",
            "INT|INTEGER",
            "LONG|LONG",
            "FLOAT|FLOAT",
            "DOUBLE|DOUBLE",
            "STRING|TEXT",
            "UID_LOOKUP|ANY",
            "HASH_LOOKUP|ANY",
            "VARIABLE|ANY",
            "TAGS|ANY"})
    void keyType(final KeyType keyType, final FieldType fieldType) {
        assertThat(StateFieldUtil.keyType(new StateKeySchema.Builder().keyType(keyType).build())).isEqualTo(fieldType);
    }

    /// The value of a store has the type of its schema's values, as its key has.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "BOOLEAN|BOOLEAN",
            "INT|INTEGER",
            "LONG|LONG",
            "DOUBLE|DOUBLE",
            "STRING|TEXT",
            "UID_LOOKUP|ANY",
            "VARIABLE|ANY"})
    void valueType(final StateValueType valueType, final FieldType fieldType) {
        assertThat(StateFieldUtil.valueType(new StateValueSchema.Builder().stateValueType(valueType).build()))
                .isEqualTo(fieldType);
    }

    /// A store with no schema can hold values of any type.
    @Test
    void noSchema() {
        assertThat(StateFieldUtil.keyType(null)).isEqualTo(FieldType.ANY);
        assertThat(StateFieldUtil.valueType(null)).isEqualTo(FieldType.ANY);
    }

    /// The fields of a store have the types of its schema, and the others keep theirs.
    @Test
    void fieldsOfAStore() {
        final PlanBDoc doc = PlanBDoc.builder()
                .uuid("uuid")
                .name("store")
                .stateType(StateType.STATE)
                .settings(new StateSettings.Builder()
                        .keySchema(new StateKeySchema.Builder().keyType(KeyType.LONG).build())
                        .valueSchema(new StateValueSchema.Builder().stateValueType(StateValueType.VARIABLE).build())
                        .build())
                .build();
        final Map<String, QueryField> fields = StateFieldUtil.getFieldMap(doc);
        assertThat(fields.get("Key").getFldType()).isEqualTo(FieldType.LONG);
        assertThat(fields.get("Key").queryable()).isTrue();
        assertThat(fields.get("Value").getFldType()).isEqualTo(FieldType.ANY);
        assertThat(fields.get("ValueType").getFldType()).isEqualTo(FieldType.TEXT);
        assertThat(StateFieldUtil.getQueryableFields(doc)).extracting(QueryField::getFldName)
                .containsExactly("Key", "ValueType", "Value");
    }
}
