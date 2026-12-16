/*
 * Copyright 2016-2025 Crown Copyright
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

import stroom.ai.api.SimpleTokenCountEstimator;
import stroom.index.shared.LuceneIndexField;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.index.VectorSimilarityFunction;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

public class DenseVectorFieldCreator {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DenseVectorFieldCreator.class);

    private final LuceneIndexField luceneIndexField;
    private final int segmentSize;
    private final int overlapSize;
    private final EmbeddingModel embeddingModel;
    private final VectorSimilarityFunction vectorSimilarityFunction;
    private final SimpleTokenCountEstimator estimator = new SimpleTokenCountEstimator();

    public DenseVectorFieldCreator(final LuceneIndexField luceneIndexField,
                                   final int segmentSize,
                                   final int overlapSize,
                                   final EmbeddingModel embeddingModel,
                                   final VectorSimilarityFunction vectorSimilarityFunction) {
        this.luceneIndexField = luceneIndexField;
        this.segmentSize = segmentSize;
        this.overlapSize = overlapSize;
        this.embeddingModel = embeddingModel;
        this.vectorSimilarityFunction = vectorSimilarityFunction;
    }

    /// Makes the vector field for a text. A text longer than one segment is split into segments, each
    /// is embedded, and the row gets the average of their vectors, as Lucene allows only one vector per
    /// field in a row.
    ///
    /// @param value The text.
    /// @return The vector field, or no fields if the text could not be embedded.
    public Collection<Field> getFields(final String value) {
        try {
            LOGGER.trace("getFields for {}", value);
            final List<TextSegment> segments = DocumentSplitters
                    .recursive(
                            segmentSize,
                            overlapSize,
                            estimator)
                    .split(Document.from(value));
            LOGGER.debug("About to get vectors for {} segments", segments.size());
            final List<float[]> segmentVectors = segments.stream()
                    .map(segment -> {
                        LOGGER.trace("Getting vectors for {}", segment.text());
                        return embeddingModel.embed(segment).content().vector();
                    })
                    .toList();
            if (segmentVectors.isEmpty()) {
                return Collections.emptyList();
            }
            return List.of(new KnnFloatVectorField(
                    luceneIndexField.getFldName(),
                    combineSegmentVectors(segmentVectors, vectorSimilarityFunction),
                    vectorSimilarityFunction));
        } catch (final Exception e) {
            // For now we are just going to log errors to the logger rather than disturbing the indexing process.
            LOGGER.error(e::getMessage, e);
        }
        return Collections.emptyList();
    }

    /// Combines the vectors of a text's segments into the one vector that Lucene allows for the field
    /// in a row. It is their average, so it stands for the whole text. For cosine and dot product, it is
    /// made unit length again, as dot product needs unit vectors and an average of unit vectors is
    /// shorter.
    ///
    /// @param segmentVectors     The vector of each segment, all the same length. At least one.
    /// @param similarityFunction The field's similarity function.
    /// @return The combined vector. A single segment's vector is returned as it is.
    static float[] combineSegmentVectors(final List<float[]> segmentVectors,
                                         final VectorSimilarityFunction similarityFunction) {
        if (segmentVectors.size() == 1) {
            return segmentVectors.getFirst();
        }
        final int dimensions = segmentVectors.getFirst().length;
        final float[] combined = new float[dimensions];
        for (final float[] vector : segmentVectors) {
            if (vector.length != dimensions) {
                throw new IllegalArgumentException("The embedding model gave vectors of " + dimensions
                                                   + " and " + vector.length + " dimensions for one text");
            }
            for (int i = 0; i < dimensions; i++) {
                combined[i] += vector[i];
            }
        }
        for (int i = 0; i < dimensions; i++) {
            combined[i] /= segmentVectors.size();
        }
        if (VectorSimilarityFunction.COSINE.equals(similarityFunction)
            || VectorSimilarityFunction.DOT_PRODUCT.equals(similarityFunction)) {
            double sumOfSquares = 0;
            for (final float component : combined) {
                sumOfSquares += component * component;
            }
            if (sumOfSquares == 0) {
                // Segments that point in opposite directions cancel out, and a zero vector cannot be
                // indexed for these functions, so the first segment stands for the text.
                return segmentVectors.getFirst();
            }
            final double length = Math.sqrt(sumOfSquares);
            for (int i = 0; i < dimensions; i++) {
                combined[i] = (float) (combined[i] / length);
            }
        }
        return combined;
    }
}
