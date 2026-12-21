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

import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDenseVectorFieldConfig {

    @Test
    void testNoSimilarityThresholdByDefault() {
        final DenseVectorFieldConfig config = DenseVectorFieldConfig.builder().build();

        assertThat(config.getSimilarityThreshold())
                .isNull();
    }

    @Test
    void testSimilarityThresholdIsKeptThroughJson() {
        final DenseVectorFieldConfig config = DenseVectorFieldConfig.builder()
                .similarityThreshold(0.85F)
                .build();

        final String json = JsonUtil.writeValueAsString(config);
        final DenseVectorFieldConfig read = JsonUtil.readValue(json, DenseVectorFieldConfig.class);

        assertThat(read.getSimilarityThreshold())
                .isEqualTo(0.85F);
        assertThat(read)
                .isEqualTo(config);
        assertThat(read.copy().build().getSimilarityThreshold())
                .isEqualTo(0.85F);
    }

    @Test
    void testNoSimilarityThresholdIsLeftOutOfJson() {
        final String json = JsonUtil.writeValueAsString(DenseVectorFieldConfig.builder().build());

        assertThat(json)
                .doesNotContain("similarityThreshold");
    }

    @Test
    void testConfigSavedBeforeTheThresholdHasNone() {
        final DenseVectorFieldConfig read = JsonUtil.readValue("""
                {"nearestNeighbourCount": 10, "rerankScoreMinimum": 0.8}""", DenseVectorFieldConfig.class);

        assertThat(read.getSimilarityThreshold())
                .isNull();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void testBlankSimilarityThresholdIsNone(final String text) {
        assertThat(DenseVectorFieldConfig.parseSimilarityThreshold(text))
                .isNull();
    }

    @Test
    void testSimilarityThresholdIsRead() {
        assertThat(DenseVectorFieldConfig.parseSimilarityThreshold(" 0.75 "))
                .isEqualTo(0.75F);
        assertThat(DenseVectorFieldConfig.parseSimilarityThreshold("0"))
                .isEqualTo(0F);
        assertThat(DenseVectorFieldConfig.parseSimilarityThreshold("1"))
                .isEqualTo(1F);
    }

    @Test
    void testSavedThresholdInRangeCanBeUsed() {
        assertThat(DenseVectorFieldConfig.checkSimilarityThreshold(0.8F, VectorSimilarityFunctionType.COSINE))
                .isNull();
        assertThat(DenseVectorFieldConfig.checkSimilarityThreshold(0.8F, null))
                .isNull();
        assertThat(DenseVectorFieldConfig.checkSimilarityThreshold(null,
                VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(floats = {-0.1F, 1.01F, 80F, Float.NaN})
    void testSavedThresholdOutsideZeroToOneCannotBeUsed(final float threshold) {
        // A saved value may have come from an import or the API, not the settings box.
        assertThat(DenseVectorFieldConfig.checkSimilarityThreshold(threshold, VectorSimilarityFunctionType.COSINE))
                .isEqualTo("The similarity threshold must be a number from 0 to 1, or blank for none.");
    }

    @Test
    void testThresholdCannotBeUsedWithMaximumInnerProduct() {
        // Maximum inner product scores go above 1, so a threshold from 0 to 1 would let most rows through.
        assertThat(DenseVectorFieldConfig.checkSimilarityThreshold(0.8F,
                VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT))
                .startsWith("A similarity threshold cannot be used with maximum inner product");
    }

    @Test
    void testTypedThresholdIsChecked() {
        assertThat(DenseVectorFieldConfig.checkSimilarityThresholdText(" ", VectorSimilarityFunctionType.COSINE))
                .isNull();
        assertThat(DenseVectorFieldConfig.checkSimilarityThresholdText("0.8", VectorSimilarityFunctionType.COSINE))
                .isNull();
        assertThat(DenseVectorFieldConfig.checkSimilarityThresholdText("abc", VectorSimilarityFunctionType.COSINE))
                .isEqualTo("The similarity threshold must be a number from 0 to 1, or blank for none.");
        assertThat(DenseVectorFieldConfig.checkSimilarityThresholdText("0.8",
                VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT))
                .startsWith("A similarity threshold cannot be used with maximum inner product");
        // Blank is no threshold, which any function can have
        assertThat(DenseVectorFieldConfig.checkSimilarityThresholdText("",
                VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"-0.1", "1.01", "1.00000001", "80", "high", "NaN", "Infinity"})
    void testSimilarityThresholdOutsideZeroToOneIsRefused(final String text) {
        assertThatThrownBy(() -> DenseVectorFieldConfig.parseSimilarityThreshold(text))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The similarity threshold must be a number from 0 to 1, or blank for none.");
    }
}
