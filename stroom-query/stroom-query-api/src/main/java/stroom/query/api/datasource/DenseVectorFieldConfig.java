/*
 * Copyright 2025 Crown Copyright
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

import stroom.docref.DocRef;
import stroom.docref.HasDisplayValue;
import stroom.util.shared.AbstractBuilder;
import stroom.util.shared.NullSafe;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Objects;

@JsonInclude(Include.NON_NULL)
public class DenseVectorFieldConfig {

    public static final Float DEFAULT_RERANK_SCORE_MINIMUM = 0.8f;
    private static final RerankModelType DEFAULT_RERANK_MODEL_TYPE = RerankModelType.OPEN_AI;
    /// The most rows sent to the rerank model in one call. A larger saved batch size is sent in
    /// calls of this size, as a long reply from a chat model is more likely to be broken.
    public static final int MAX_RERANK_BATCH_SIZE = 200;
    private static final int DEFAULT_RERANK_BATCH_SIZE = 50;
    private static final String SIMILARITY_THRESHOLD_MESSAGE =
            "The similarity threshold must be a number from 0 to 1, or blank for none.";
    private static final String MAXIMUM_INNER_PRODUCT_MESSAGE =
            "A similarity threshold cannot be used with maximum inner product, as its scores are not "
            + "limited to 0 to 1. Leave the threshold blank, or use another similarity function.";

    @JsonProperty
    private final DocRef embeddingModelRef;
    @JsonProperty
    private final VectorSimilarityFunctionType vectorSimilarityFunction;

    // The maximum size of the segment, defined in tokens.
    @JsonProperty
    private final int segmentSize;

    // The maximum size of the overlap, defined in tokens. Only full sentences are considered for the overlap.
    @JsonProperty
    private final int overlapSize;

    // The number of nearest neighbours to gather when querying
    @JsonProperty
    private final int nearestNeighbourCount;


    @JsonProperty
    private final DocRef rerankModelRef;
    @JsonProperty
    private final RerankModelType rerankModelType;
    @JsonProperty
    private final int rerankBatchSize;
    @JsonProperty
    private final Float rerankScoreMinimum;

    // The lowest similarity score, from 0 to 1, at which a row counts as similar to a vector term's
    // text, or null for none. Vector terms can only be negated when this is set.
    @JsonProperty
    private final Float similarityThreshold;

    @SuppressWarnings("checkstyle:LineLength")
    @JsonCreator
    public DenseVectorFieldConfig(@JsonProperty("embeddingModelRef") final DocRef embeddingModelRef,
                                  @JsonProperty("vectorSimilarityFunction") final VectorSimilarityFunctionType vectorSimilarityFunction,
                                  @JsonProperty("segmentSize") final Integer segmentSize,
                                  @JsonProperty("overlapSize") final Integer overlapSize,
                                  @JsonProperty("nearestNeighbourCount") final Integer nearestNeighbourCount,
                                  @JsonProperty("rerankModelRef") final DocRef rerankModelRef,
                                  @JsonProperty("rerankModelType") final RerankModelType rerankModelType,
                                  @JsonProperty("rerankBatchSize") final Integer rerankBatchSize,
                                  @JsonProperty("rerankScoreMinimum") final Float rerankScoreMinimum,
                                  @JsonProperty("similarityThreshold") final Float similarityThreshold) {
        this.embeddingModelRef = embeddingModelRef;
        this.vectorSimilarityFunction = vectorSimilarityFunction;
        this.segmentSize = Objects.requireNonNullElse(segmentSize, 0);
        this.nearestNeighbourCount = Objects.requireNonNullElse(nearestNeighbourCount, 0);
        this.overlapSize = Objects.requireNonNullElse(overlapSize, 0);
        this.rerankModelRef = rerankModelRef;
        this.rerankModelType = Objects.requireNonNullElse(rerankModelType, DEFAULT_RERANK_MODEL_TYPE);
        this.rerankBatchSize = Objects.requireNonNullElse(rerankBatchSize, DEFAULT_RERANK_BATCH_SIZE);
        this.rerankScoreMinimum = Objects.requireNonNullElse(rerankScoreMinimum, DEFAULT_RERANK_SCORE_MINIMUM);
        this.similarityThreshold = similarityThreshold;
    }

    /// Reads a similarity threshold as typed in a settings box.
    ///
    /// @param text The text typed, which may be `null` or blank.
    /// @return The threshold, or `null` if the text is blank, meaning no threshold.
    /// @throws IllegalArgumentException if the text is not a number from 0 to 1.
    public static Float parseSimilarityThreshold(final String text) {
        if (NullSafe.isBlankString(text)) {
            return null;
        }
        // Checked as a double, so the browser, which does not round to float precision, and the server
        // refuse the same values.
        final double threshold;
        try {
            threshold = Double.parseDouble(text.trim());
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException(SIMILARITY_THRESHOLD_MESSAGE);
        }
        if (!isValidSimilarityThreshold(threshold)) {
            throw new IllegalArgumentException(SIMILARITY_THRESHOLD_MESSAGE);
        }
        return (float) threshold;
    }

    /// Checks a similarity threshold that has been saved, as it may not have come through a settings box.
    ///
    /// @param threshold The threshold, or `null` for none.
    /// @param similarityFunction The field's similarity function, or `null` if it is not known.
    /// @return Why the threshold cannot be used, or `null` if it can be, or if there is none.
    public static String checkSimilarityThreshold(final Float threshold,
                                                  final VectorSimilarityFunctionType similarityFunction) {
        if (threshold == null) {
            return null;
        }
        if (!isValidSimilarityThreshold(threshold)) {
            return SIMILARITY_THRESHOLD_MESSAGE;
        }
        if (VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT.equals(similarityFunction)) {
            return MAXIMUM_INNER_PRODUCT_MESSAGE;
        }
        return null;
    }

    /// Checks a similarity threshold as typed in a settings box, for the box to say why it cannot be kept.
    ///
    /// @param text               The text typed, which may be `null` or blank for no threshold.
    /// @param similarityFunction The field's similarity function, or `null` if it is not known.
    /// @return Why the threshold cannot be used, or `null` if it can be, or if there is none.
    public static String checkSimilarityThresholdText(final String text,
                                                      final VectorSimilarityFunctionType similarityFunction) {
        try {
            return checkSimilarityThreshold(parseSimilarityThreshold(text), similarityFunction);
        } catch (final IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static boolean isValidSimilarityThreshold(final double threshold) {
        // NaN fails both comparisons.
        return threshold >= 0 && threshold <= 1;
    }

    public DocRef getEmbeddingModelRef() {
        return embeddingModelRef;
    }

    public VectorSimilarityFunctionType getVectorSimilarityFunction() {
        return vectorSimilarityFunction;
    }

    public int getSegmentSize() {
        return segmentSize;
    }

    public int getOverlapSize() {
        return overlapSize;
    }

    public int getNearestNeighbourCount() {
        return nearestNeighbourCount;
    }

    public DocRef getRerankModelRef() {
        return rerankModelRef;
    }

    public RerankModelType getRerankModelType() {
        return rerankModelType;
    }

    public int getRerankBatchSize() {
        return rerankBatchSize;
    }

    public Float getRerankScoreMinimum() {
        return rerankScoreMinimum;
    }

    /// @return The lowest similarity score, from 0 to 1, at which a row counts as similar to a vector
    /// term's text, or `null` if no threshold is set.
    public Float getSimilarityThreshold() {
        return similarityThreshold;
    }

    @Override
    public boolean equals(final Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final DenseVectorFieldConfig that = (DenseVectorFieldConfig) o;
        return segmentSize == that.segmentSize &&
               overlapSize == that.overlapSize &&
               nearestNeighbourCount == that.nearestNeighbourCount &&
               Objects.equals(embeddingModelRef, that.embeddingModelRef) &&
               vectorSimilarityFunction == that.vectorSimilarityFunction &&
               Objects.equals(rerankModelRef, that.rerankModelRef) &&
               rerankModelType == that.rerankModelType &&
               rerankBatchSize == that.rerankBatchSize &&
               Objects.equals(rerankScoreMinimum, that.rerankScoreMinimum) &&
               Objects.equals(similarityThreshold, that.similarityThreshold);
    }

    @Override
    public int hashCode() {
        return Objects.hash(embeddingModelRef,
                vectorSimilarityFunction,
                segmentSize,
                overlapSize,
                nearestNeighbourCount,
                rerankModelRef,
                rerankModelType,
                rerankBatchSize,
                rerankScoreMinimum,
                similarityThreshold);
    }

    @Override
    public String toString() {
        return "DenseVectorFieldConfig{" +
               "embeddingModelRef=" + embeddingModelRef +
               ", vectorSimilarityFunction=" + vectorSimilarityFunction +
               ", segmentSize=" + segmentSize +
               ", overlapSize=" + overlapSize +
               ", nearestNeighbourCount=" + nearestNeighbourCount +
               ", rerankModelRef=" + rerankModelRef +
               ", rerankModelType=" + rerankModelType +
               ", rerankBatchSize=" + rerankBatchSize +
               ", rerankScoreMinimum=" + rerankScoreMinimum +
               ", similarityThreshold=" + similarityThreshold +
               '}';
    }

    public enum VectorSimilarityFunctionType implements HasDisplayValue {

        /**
         * Euclidean distance
         */
        EUCLIDEAN("Euclidean distance"),

        /**
         * Dot product. NOTE: this similarity is intended as an optimized way to perform cosine
         * similarity. In order to use it, all vectors must be normalized, including both document and
         * query vectors. Using dot product with vectors that are not normalized can result in errors or
         * poor search results. Floating point vectors must be normalized to be of unit length, while byte
         * vectors should simply all have the same norm.
         */
        DOT_PRODUCT("Dot product"),

        /**
         * Cosine similarity. NOTE: the preferred way to perform cosine similarity is to normalize all
         * vectors to unit length, and instead use DOT_PRODUCT. You
         * should only use this function if you need to preserve the original vectors and cannot normalize
         * them in advance. The similarity score is normalised to assure it is positive.
         */
        COSINE("Cosine similarity"),

        /**
         * Maximum inner product. This is like DOT_PRODUCT, but does not
         * require normalization of the inputs. Should be used when the embedding vectors store useful
         * information within the vector magnitude
         */
        MAXIMUM_INNER_PRODUCT("Maximum inner product");

        private final String displayValue;

        VectorSimilarityFunctionType(final String displayValue) {
            this.displayValue = displayValue;
        }

        @Override
        public String getDisplayValue() {
            return displayValue;
        }
    }

    public enum RerankModelType implements HasDisplayValue {
        JINA("Jina"),
        COHERE("Cohere"),
        OPEN_AI("Open AI");

        private final String displayValue;

        RerankModelType(final String displayValue) {
            this.displayValue = displayValue;
        }

        @Override
        public String getDisplayValue() {
            return displayValue;
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder copy() {
        return new Builder(this);
    }

    public static final class Builder extends AbstractBuilder<DenseVectorFieldConfig, DenseVectorFieldConfig.Builder> {

        private DocRef embeddingModelRef;
        private VectorSimilarityFunctionType vectorSimilarityFunction = VectorSimilarityFunctionType.DOT_PRODUCT;
        private int segmentSize = 2000;
        private int overlapSize = 200;
        private int nearestNeighbourCount = 10;
        private DocRef rerankModelRef;
        private RerankModelType rerankModelType = RerankModelType.OPEN_AI;
        private int rerankBatchSize = DEFAULT_RERANK_BATCH_SIZE;
        private Float rerankScoreMinimum = DEFAULT_RERANK_SCORE_MINIMUM;
        private Float similarityThreshold;

        private Builder() {
        }

        public Builder(final DenseVectorFieldConfig config) {
            this.embeddingModelRef = config.embeddingModelRef;
            this.vectorSimilarityFunction = config.vectorSimilarityFunction;
            this.segmentSize = config.segmentSize;
            this.overlapSize = config.overlapSize;
            this.nearestNeighbourCount = config.nearestNeighbourCount;
            this.rerankModelRef = config.rerankModelRef;
            this.rerankModelType = config.rerankModelType;
            this.rerankBatchSize = config.rerankBatchSize;
            this.rerankScoreMinimum = config.rerankScoreMinimum;
            this.similarityThreshold = config.similarityThreshold;
        }

        public Builder embeddingModelRef(final DocRef embeddingModelRef) {
            this.embeddingModelRef = embeddingModelRef;
            return self();
        }

        public Builder vectorSimilarityFunction(final VectorSimilarityFunctionType vectorSimilarityFunction) {
            this.vectorSimilarityFunction = vectorSimilarityFunction;
            return self();
        }

        public Builder segmentSize(final int segmentSize) {
            this.segmentSize = segmentSize;
            return self();
        }

        public Builder overlapSize(final int overlapSize) {
            this.overlapSize = overlapSize;
            return self();
        }

        public Builder nearestNeighbourCount(final int nearestNeighbourCount) {
            this.nearestNeighbourCount = nearestNeighbourCount;
            return self();
        }

        public Builder rerankModelRef(final DocRef rerankModelRef) {
            this.rerankModelRef = rerankModelRef;
            return self();
        }

        public Builder rerankModelType(final RerankModelType rerankModelType) {
            this.rerankModelType = rerankModelType;
            return self();
        }

        public Builder rerankBatchSize(final int rerankBatchSize) {
            this.rerankBatchSize = rerankBatchSize;
            return self();
        }

        public Builder rerankScoreMinimum(final Float rerankScoreMinimum) {
            this.rerankScoreMinimum = rerankScoreMinimum;
            return self();
        }

        /// @param similarityThreshold The lowest similarity score, from 0 to 1, at which a row counts as
        ///                            similar to a vector term's text, or `null` for none.
        /// @return This builder.
        public Builder similarityThreshold(final Float similarityThreshold) {
            this.similarityThreshold = similarityThreshold;
            return self();
        }

        @Override
        protected Builder self() {
            return this;
        }

        public DenseVectorFieldConfig build() {
            return new DenseVectorFieldConfig(
                    embeddingModelRef,
                    vectorSimilarityFunction,
                    segmentSize,
                    overlapSize,
                    nearestNeighbourCount,
                    rerankModelRef,
                    rerankModelType,
                    rerankBatchSize,
                    rerankScoreMinimum,
                    similarityThreshold);
        }
    }
}
