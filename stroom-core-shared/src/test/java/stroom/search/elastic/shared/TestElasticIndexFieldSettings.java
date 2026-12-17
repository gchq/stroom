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

package stroom.search.elastic.shared;

import stroom.query.api.datasource.FieldType;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestElasticIndexFieldSettings {

    @Test
    void manyValuesSurvivesBeingSentAndIsNotADefault() {
        final ElasticIndexFieldSettings settings = ElasticIndexFieldSettings.builder("Tags")
                .manyValues(true)
                .build();

        final String json = JsonUtil.writeValueAsString(settings);
        final ElasticIndexFieldSettings read = JsonUtil.readValue(json, ElasticIndexFieldSettings.class);

        assertThat(json).contains("\"manyValues\" : true");
        assertThat(read).isEqualTo(settings);
        assertThat(read.isManyValues()).isTrue();
        assertThat(settings.isDefault()).isFalse();
        assertThat(settings.copy().manyValues(false).build().isDefault()).isTrue();
    }

    // Settings without many values are written as they were before there were any, so that exported content is
    // unchanged, and false is read as none.
    @Test
    void settingsWithoutManyValuesAreWrittenAsBefore() {
        final ElasticIndexFieldSettings settings = ElasticIndexFieldSettings.builder("Host")
                .enabled(false)
                .build();

        assertThat(JsonUtil.writeValueAsString(settings)).doesNotContain("manyValues");
        final ElasticIndexFieldSettings read = JsonUtil.readValue(
                "{\"fieldName\": \"Host\", \"manyValues\": false}", ElasticIndexFieldSettings.class);
        assertThat(read.isManyValues()).isFalse();
        assertThat(read.getManyValues()).isNull();
        assertThat(read.isDefault()).isTrue();
    }

    // A field of the mapping is stored without it, as the field's settings say it when the field is searched.
    @Test
    void aFieldOfTheMappingHasManyValuesOnlyWhenSet() {
        final ElasticIndexField field = ElasticIndexField.builder()
                .fldName("Tags")
                .fldType(FieldType.KEYWORD)
                .build();
        final ElasticIndexField many = field.copy().manyValues(true).build();

        assertThat(JsonUtil.writeValueAsString(field)).doesNotContain("manyValues");
        assertThat(field.isManyValues()).isFalse();
        assertThat(many.isManyValues()).isTrue();
        assertThat(many).isNotEqualTo(field);
        assertThat(JsonUtil.readValue(JsonUtil.writeValueAsString(many), ElasticIndexField.class)).isEqualTo(many);
    }
}
