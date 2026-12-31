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

package stroom.search.solr.shared;

import stroom.query.api.datasource.FieldType;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestSolrIndexField {

    // A Solr field has no setting of many values, so its JSON has none and exported content is as it was before
    // there was one.
    @Test
    void aFieldIsWrittenWithoutManyValues() {
        final SolrIndexField field = SolrIndexField.builder()
                .fldName("User")
                .fldType(FieldType.TEXT)
                .build();

        final String json = JsonUtil.writeValueAsString(field);

        assertThat(json).doesNotContain("manyValues");
        assertThat(JsonUtil.readValue(json, SolrIndexField.class)).isEqualTo(field);
    }

    // Content that was exported with the property, by a version that wrote it, is still read.
    @Test
    void aFieldWrittenWithManyValuesIsRead() {
        final SolrIndexField read = JsonUtil.readValue(
                "{\"fldName\": \"User\", \"fldType\": \"TEXT\", \"manyValues\": false}",
                SolrIndexField.class);

        assertThat(read.getFldName()).isEqualTo("User");
        assertThat(read.isManyValues()).isFalse();
    }
}
