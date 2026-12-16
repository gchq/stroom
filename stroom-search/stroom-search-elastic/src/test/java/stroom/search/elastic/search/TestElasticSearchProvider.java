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

import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;

import co.elastic.clients.elasticsearch._types.mapping.DenseVectorElementType;
import co.elastic.clients.elasticsearch._types.mapping.DenseVectorProperty;
import co.elastic.clients.elasticsearch._types.mapping.DenseVectorSimilarity;
import co.elastic.clients.elasticsearch._types.mapping.FieldMapping;
import co.elastic.clients.elasticsearch._types.mapping.Property;
import co.elastic.clients.elasticsearch._types.mapping.TypeMapping;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestElasticSearchProvider {

    @ParameterizedTest
    @CsvSource({
            "Cosine, COSINE",
            "DotProduct, DOT_PRODUCT",
            "L2Norm, EUCLIDEAN",
            "MaxInnerProduct, MAXIMUM_INNER_PRODUCT"
    })
    void testSimilarityFunctionIsReadFromTheMapping(final String similarity,
                                                    final VectorSimilarityFunctionType expected) {
        final DenseVectorSimilarity mappingSimilarity = DenseVectorSimilarity.valueOf(similarity);
        final DenseVectorFieldConfig config = ElasticSearchProvider.getDenseVectorFieldConfig(
                vectorMapping(DenseVectorProperty.of(d -> d.similarity(mappingSimilarity))));

        assertThat(config.getVectorSimilarityFunction())
                .isEqualTo(expected);
    }

    @Test
    void testFloatVectorsWithNoSimilarityUseCosine() {
        final DenseVectorFieldConfig config = ElasticSearchProvider.getDenseVectorFieldConfig(
                vectorMapping(DenseVectorProperty.of(d -> d.elementType(DenseVectorElementType.Float))));

        assertThat(config.getVectorSimilarityFunction())
                .isEqualTo(VectorSimilarityFunctionType.COSINE);
    }

    @Test
    void testByteVectorsHaveNoSimilarityFunction() {
        // Their scores are not worked out as for float vectors, so a threshold cannot be used.
        final DenseVectorFieldConfig config = ElasticSearchProvider.getDenseVectorFieldConfig(
                vectorMapping(DenseVectorProperty.of(d -> d
                        .elementType(DenseVectorElementType.Byte)
                        .similarity(DenseVectorSimilarity.Cosine))));

        assertThat(config)
                .isNotNull();
        assertThat(config.getVectorSimilarityFunction())
                .isNull();
    }

    @Test
    void testOtherFieldsHaveNoVectorSettings() {
        final FieldMapping keyword = FieldMapping.of(f -> f
                .fullName("feed")
                .mapping("feed", Property.of(p -> p.keyword(k -> k))));

        assertThat(ElasticSearchProvider.getDenseVectorFieldConfig(keyword))
                .isNull();
        assertThat(ElasticSearchProvider.getDenseVectorFieldConfig(null))
                .isNull();
    }

    @Test
    void testVectorFieldScoredDifferentlyByMatchedIndicesHasNoSimilarityFunction() {
        // An index pattern matching an old index of cosine vectors and a new one of dot product vectors.
        final ElasticSearchProvider.FlattenedMappings flattened = ElasticSearchProvider.flattenMappings(List.of(
                indexMapping(DenseVectorSimilarity.Cosine),
                indexMapping(DenseVectorSimilarity.DotProduct)));

        assertThat(flattened.mixedVectorFields())
                .containsExactly("doc.vec");
        assertThat(ElasticSearchProvider.getDenseVectorFieldConfig(flattened.fields().get("doc.vec"), true)
                .getVectorSimilarityFunction())
                .isNull();
        // The first index's mapping is still kept, so the field can be searched.
        assertThat(flattened.fields())
                .containsKeys("doc", "doc.vec", "feed");
    }

    @Test
    void testVectorFieldScoredAlikeByMatchedIndicesIsNotMixed() {
        // No similarity on float vectors is cosine, so these score alike.
        final ElasticSearchProvider.FlattenedMappings flattened = ElasticSearchProvider.flattenMappings(List.of(
                indexMapping(DenseVectorSimilarity.Cosine),
                indexMapping(null)));

        assertThat(flattened.mixedVectorFields())
                .isEmpty();
    }

    @Test
    void testVectorFieldsOfDifferentElementTypesAreMixed() {
        final TypeMapping floats = TypeMapping.of(t -> t.properties("vec", Property.of(p -> p.denseVector(d -> d
                .elementType(DenseVectorElementType.Float)))));
        final TypeMapping bytes = TypeMapping.of(t -> t.properties("vec", Property.of(p -> p.denseVector(d -> d
                .elementType(DenseVectorElementType.Byte)))));

        assertThat(ElasticSearchProvider.flattenMappings(List.of(floats, bytes)).mixedVectorFields())
                .containsExactly("vec");
    }

    @Test
    void testFieldThatIsAVectorInOnlyOneIndexIsMixed() {
        final TypeMapping vector = TypeMapping.of(t -> t.properties("vec", Property.of(p -> p.denseVector(d -> d))));
        final TypeMapping number = TypeMapping.of(t -> t.properties("vec", Property.of(p -> p.float_(f -> f))));

        assertThat(ElasticSearchProvider.flattenMappings(List.of(vector, number)).mixedVectorFields())
                .containsExactly("vec");
        assertThat(ElasticSearchProvider.flattenMappings(List.of(number, vector)).mixedVectorFields())
                .containsExactly("vec");
    }

    @Test
    void testMixedFieldIsFoundWhateverTheCaseOfItsName() {
        final TypeMapping first = TypeMapping.of(t -> t.properties("Vec", Property.of(p -> p.denseVector(d -> d
                .similarity(DenseVectorSimilarity.Cosine)))));
        final TypeMapping second = TypeMapping.of(t -> t.properties("vec", Property.of(p -> p.denseVector(d -> d
                .similarity(DenseVectorSimilarity.L2Norm)))));

        final ElasticSearchProvider.FlattenedMappings flattened =
                ElasticSearchProvider.flattenMappings(List.of(first, second));
        assertThat(flattened.fields())
                .containsOnlyKeys("Vec");
        assertThat(flattened.mixedVectorFields())
                .contains("Vec");
    }

    private static TypeMapping indexMapping(final DenseVectorSimilarity similarity) {
        return TypeMapping.of(t -> t
                .properties("feed", Property.of(p -> p.keyword(k -> k)))
                .properties("doc", Property.of(p -> p.nested(n -> n
                        .properties("vec", Property.of(v -> v.denseVector(d -> {
                            if (similarity != null) {
                                d.similarity(similarity);
                            }
                            return d;
                        })))))));
    }

    private static FieldMapping vectorMapping(final DenseVectorProperty property) {
        return FieldMapping.of(f -> f
                .fullName("vec")
                .mapping("vec", Property.of(p -> p.denseVector(property))));
    }
}
