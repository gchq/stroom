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

package stroom.index.lucene;

import stroom.index.shared.LuceneIndexField;
import stroom.query.api.datasource.FieldType;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.FloatVectorValues;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class TestDenseVectorFieldCreator {

    private static final String FIELD = "vec";
    // Many times the segment size used below, so the text is split into several segments.
    private static final String LONG_TEXT = "One two three four five six seven eight nine ten. ".repeat(20);

    @Test
    void testLongTextIsIndexedAsOneVector() throws IOException {
        // Lucene refuses a row with more than one vector for a field, so each segment cannot have its own.
        final EmbeddingModel embeddingModel = embeddingModel(new float[]{0.6F, 0.8F});
        final Collection<Field> fields = creator(embeddingModel, VectorSimilarityFunction.DOT_PRODUCT)
                .getFields(LONG_TEXT);

        assertThat(fields)
                .singleElement()
                .isInstanceOf(KnnFloatVectorField.class);
        Mockito.verify(embeddingModel, Mockito.atLeast(2)).embed(Mockito.any(TextSegment.class));

        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            try (final IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
                final Document document = new Document();
                fields.forEach(document::add);
                writer.addDocument(document);
            }
            try (final DirectoryReader reader = DirectoryReader.open(directory)) {
                final FloatVectorValues values = reader.leaves().getFirst().reader().getFloatVectorValues(FIELD);
                assertThat(values.size())
                        .isOne();
                assertThat(values.vectorValue(0))
                        .containsExactly(new float[]{0.6F, 0.8F}, within(1e-6F));
            }
        }
    }

    @Test
    void testShortTextIsEmbeddedOnce() {
        final EmbeddingModel embeddingModel = embeddingModel(new float[]{1F, 0F});
        final Collection<Field> fields = creator(embeddingModel, VectorSimilarityFunction.COSINE)
                .getFields("A short text.");

        assertThat(fields)
                .hasSize(1);
        Mockito.verify(embeddingModel, Mockito.times(1)).embed(Mockito.any(TextSegment.class));
    }

    @Test
    void testFailedEmbeddingGivesNoFields() {
        final EmbeddingModel embeddingModel = Mockito.mock(EmbeddingModel.class);
        Mockito.when(embeddingModel.embed(Mockito.any(TextSegment.class)))
                .thenThrow(new IllegalStateException("Model unavailable"));

        assertThat(creator(embeddingModel, VectorSimilarityFunction.COSINE).getFields(LONG_TEXT))
                .isEmpty();
    }

    @Test
    void testOneSegmentVectorIsKeptAsItIs() {
        final float[] vector = {3F, 4F};

        assertThat(DenseVectorFieldCreator.combineSegmentVectors(List.of(vector),
                VectorSimilarityFunction.DOT_PRODUCT))
                .isSameAs(vector);
    }

    @Test
    void testSegmentVectorsAreAveragedAndMadeUnitLengthForDotProduct() {
        final float[] combined = DenseVectorFieldCreator.combineSegmentVectors(
                List.of(new float[]{1F, 0F}, new float[]{0F, 1F}),
                VectorSimilarityFunction.DOT_PRODUCT);

        final float component = (float) Math.sqrt(0.5);
        assertThat(combined)
                .containsExactly(new float[]{component, component}, within(1e-6F));
    }

    @Test
    void testSegmentVectorsAreAveragedAndMadeUnitLengthForCosine() {
        final float[] combined = DenseVectorFieldCreator.combineSegmentVectors(
                List.of(new float[]{2F, 0F}, new float[]{0F, 2F}),
                VectorSimilarityFunction.COSINE);

        final float component = (float) Math.sqrt(0.5);
        assertThat(combined)
                .containsExactly(new float[]{component, component}, within(1e-6F));
    }

    @Test
    void testSegmentVectorsAreOnlyAveragedForEuclidean() {
        // Its scores depend on the vectors' lengths, so the average is kept as it is.
        final float[] combined = DenseVectorFieldCreator.combineSegmentVectors(
                List.of(new float[]{1F, 0F}, new float[]{3F, 2F}),
                VectorSimilarityFunction.EUCLIDEAN);

        assertThat(combined)
                .containsExactly(new float[]{2F, 1F}, within(1e-6F));
    }

    @Test
    void testOppositeSegmentVectorsKeepTheFirst() {
        // Their average is a zero vector, which cannot be indexed for dot product or cosine.
        final float[] first = {1F, 0F};

        assertThat(DenseVectorFieldCreator.combineSegmentVectors(
                List.of(first, new float[]{-1F, 0F}),
                VectorSimilarityFunction.DOT_PRODUCT))
                .isSameAs(first);
    }

    @Test
    void testSegmentVectorsOfDifferentLengthsGiveNoFields() {
        final EmbeddingModel embeddingModel = Mockito.mock(EmbeddingModel.class);
        Mockito.when(embeddingModel.embed(Mockito.any(TextSegment.class)))
                .thenReturn(Response.from(Embedding.from(new float[]{1F, 0F})))
                .thenReturn(Response.from(Embedding.from(new float[]{1F, 0F, 0F})));

        assertThat(creator(embeddingModel, VectorSimilarityFunction.EUCLIDEAN).getFields(LONG_TEXT))
                .isEmpty();
    }

    private static DenseVectorFieldCreator creator(final EmbeddingModel embeddingModel,
                                                   final VectorSimilarityFunction similarityFunction) {
        final LuceneIndexField field = LuceneIndexField.builder()
                .fldName(FIELD)
                .fldType(FieldType.DENSE_VECTOR)
                .build();
        return new DenseVectorFieldCreator(field, 20, 0, embeddingModel, similarityFunction);
    }

    private static EmbeddingModel embeddingModel(final float[] vector) {
        final EmbeddingModel embeddingModel = Mockito.mock(EmbeddingModel.class);
        Mockito.when(embeddingModel.embed(Mockito.any(TextSegment.class)))
                .thenReturn(Response.from(Embedding.from(vector)));
        return embeddingModel;
    }
}
