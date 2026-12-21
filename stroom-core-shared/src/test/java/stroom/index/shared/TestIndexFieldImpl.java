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

package stroom.index.shared;

import stroom.query.api.datasource.FieldType;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestIndexFieldImpl {

    @Test
    void aFieldWithManyValuesSurvivesBeingSent() {
        final IndexFieldImpl field = IndexFieldImpl.builder()
                .fldName("Groups")
                .fldType(FieldType.TEXT)
                .manyValues(true)
                .build();

        final String json = JsonUtil.writeValueAsString(field);
        final IndexFieldImpl deserialised = JsonUtil.readValue(json, IndexFieldImpl.class);

        assertThat(json).contains("\"manyValues\" : true");
        assertThat(deserialised.isManyValues()).isTrue();
        assertThat(deserialised).isEqualTo(field);
    }

    // A field without many values is written as it was before there were any, so that exported content is unchanged.
    @Test
    void aFieldWithoutManyValuesIsWrittenAsBefore() {
        final IndexFieldImpl field = IndexFieldImpl.builder()
                .fldName("User")
                .build();

        assertThat(JsonUtil.writeValueAsString(field)).doesNotContain("manyValues");
        final IndexFieldImpl read = JsonUtil.readValue("{\"fldName\": \"User\", \"manyValues\": false}",
                IndexFieldImpl.class);
        assertThat(read.isManyValues()).isFalse();
        assertThat(read.getManyValues()).isNull();
    }

    @Test
    void aLuceneIndexFieldKeepsManyValues() {
        final IndexFieldImpl field = IndexFieldImpl.builder()
                .fldName("Groups")
                .manyValues(true)
                .build();

        final LuceneIndexField luceneField = LuceneIndexField.fromIndexField(field);
        final String json = JsonUtil.writeValueAsString(luceneField);

        assertThat(luceneField.isManyValues()).isTrue();
        assertThat(JsonUtil.readValue(json, LuceneIndexField.class).isManyValues()).isTrue();
        assertThat(new IndexFieldImpl.Builder(luceneField).build().isManyValues()).isTrue();
    }
}
