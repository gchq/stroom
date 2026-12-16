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

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestElasticIndexDoc {

    @Test
    void testNoVectorSimilarityThresholdByDefault() {
        final ElasticIndexDoc doc = ElasticIndexDoc.builder().uuid("uuid-1").name("index").build();

        assertThat(doc.getVectorSimilarityThreshold())
                .isNull();
        assertThat(JsonUtil.writeValueAsString(doc))
                .doesNotContain("vectorSimilarityThreshold");
    }

    @Test
    void testVectorSimilarityThresholdIsKeptThroughJsonAndCopy() {
        final ElasticIndexDoc doc = ElasticIndexDoc.builder()
                .uuid("uuid-1")
                .name("index")
                .vectorSimilarityThreshold(0.7F)
                .build();

        final ElasticIndexDoc read = JsonUtil.readValue(JsonUtil.writeValueAsString(doc), ElasticIndexDoc.class);

        assertThat(read.getVectorSimilarityThreshold())
                .isEqualTo(0.7F);
        assertThat(read)
                .isEqualTo(doc);
        assertThat(read.copy().build().getVectorSimilarityThreshold())
                .isEqualTo(0.7F);
    }

    @Test
    void testDifferentThresholdsAreNotEqual() {
        final ElasticIndexDoc doc = ElasticIndexDoc.builder().uuid("uuid-1").name("index").build();

        assertThat(doc.copy().vectorSimilarityThreshold(0.7F).build())
                .isNotEqualTo(doc);
    }
}
