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

import org.apache.lucene.document.Document;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.MultiReader;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.search.DoubleValues;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class TestBoundedVectorSimilarityValuesSource {

    private static final String FIELD = "vec";
    private static final float[] QUERY_VECTOR = {1F, 0F};

    @Test
    void testEachSegmentIsScoredWithItsOwnFunction() throws IOException {
        // Two shards searched together, as one query is shared by the shards of a search, whose
        // fields were indexed with different similarity functions.
        try (final ByteBuffersDirectory cosine = new ByteBuffersDirectory();
                final ByteBuffersDirectory euclidean = new ByteBuffersDirectory()) {
            index(cosine, new float[]{0.6F, 0.8F}, VectorSimilarityFunction.COSINE);
            index(euclidean, new float[]{0F, 1F}, VectorSimilarityFunction.EUCLIDEAN);

            final BoundedVectorSimilarityValuesSource source =
                    new BoundedVectorSimilarityValuesSource(QUERY_VECTOR, FIELD);
            final int hashCodeBefore = source.hashCode();

            try (final MultiReader reader = new MultiReader(
                    DirectoryReader.open(cosine),
                    DirectoryReader.open(euclidean))) {
                final List<Double> scores = new ArrayList<>();
                for (final LeafReaderContext leaf : reader.leaves()) {
                    final DoubleValues values = source.getValues(leaf, null);
                    assertThat(values.advanceExact(0))
                            .isTrue();
                    scores.add(values.doubleValue());
                }

                // Cosine (1 + 0.6) / 2, then Euclidean 1 / (1 + 2).
                assertThat(scores)
                        .satisfiesExactly(
                                score -> assertThat(score).isCloseTo(0.8, within(1E-6)),
                                score -> assertThat(score).isCloseTo(1.0 / 3.0, within(1E-6)));
            }

            // Searching does not change the source, so it stays the same key in a query cache.
            assertThat(source.hashCode())
                    .isEqualTo(hashCodeBefore);
            assertThat(source)
                    .isEqualTo(new BoundedVectorSimilarityValuesSource(QUERY_VECTOR, FIELD));
        }
    }

    @Test
    void testSegmentWithoutTheFieldHasNoValues() throws IOException {
        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            index(directory, new float[]{1F, 0F}, VectorSimilarityFunction.COSINE);

            final BoundedVectorSimilarityValuesSource source =
                    new BoundedVectorSimilarityValuesSource(QUERY_VECTOR, "other");
            try (final DirectoryReader reader = DirectoryReader.open(directory)) {
                assertThat(source.getValues(reader.leaves().getFirst(), null).advanceExact(0))
                        .isFalse();
            }
        }
    }

    @Test
    void testEqualityFollowsTheFieldAndVector() {
        final BoundedVectorSimilarityValuesSource source =
                new BoundedVectorSimilarityValuesSource(QUERY_VECTOR, FIELD);

        assertThat(source)
                .isEqualTo(new BoundedVectorSimilarityValuesSource(new float[]{1F, 0F}, FIELD))
                .hasSameHashCodeAs(new BoundedVectorSimilarityValuesSource(new float[]{1F, 0F}, FIELD))
                .isNotEqualTo(new BoundedVectorSimilarityValuesSource(new float[]{0F, 1F}, FIELD))
                .isNotEqualTo(new BoundedVectorSimilarityValuesSource(QUERY_VECTOR, "other"));
    }

    private static void index(final ByteBuffersDirectory directory,
                              final float[] vector,
                              final VectorSimilarityFunction function) throws IOException {
        try (final IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
            final Document document = new Document();
            document.add(new KnnFloatVectorField(FIELD, vector, function));
            writer.addDocument(document);
        }
    }
}
