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

import stroom.search.impl.SearchException;

import org.apache.lucene.index.FieldInfo;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.search.DoubleValues;
import org.apache.lucene.search.DoubleValuesSource;
import org.apache.lucene.search.FullPrecisionFloatVectorSimilarityValuesSource;
import org.apache.lucene.search.IndexSearcher;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

/// The 0 to 1 similarity score of each row's vector against a query vector, for comparing with a
/// similarity threshold. Each segment scores with the similarity function it was indexed with, which
/// may not be the field's current one if the function was changed without rebuilding the index. A
/// segment indexed with maximum inner product is refused, as its scores are not limited to 0 to 1, so
/// a threshold would keep or drop the wrong rows.
///
/// The function is read from each segment every time, rather than left to
/// [FullPrecisionFloatVectorSimilarityValuesSource], which keeps the first segment's function for all
/// that follow. One query is shared by the shards searched at the same time, so this source never
/// changes once made.
final class BoundedVectorSimilarityValuesSource extends DoubleValuesSource {

    private final float[] queryVector;
    private final String fieldName;

    /// @param queryVector The vector to score each row's vector against.
    /// @param fieldName   The Lucene name of the vector field.
    BoundedVectorSimilarityValuesSource(final float[] queryVector,
                                        final String fieldName) {
        this.queryVector = Objects.requireNonNull(queryVector);
        this.fieldName = Objects.requireNonNull(fieldName);
    }

    /// @return The scores of the segment's rows, or none if the segment has no vectors for the field.
    /// @throws SearchException if the segment holds the field's vectors indexed with maximum inner
    /// product.
    @Override
    public DoubleValues getValues(final LeafReaderContext ctx,
                                  final DoubleValues scores) throws IOException {
        final FieldInfo fieldInfo = ctx.reader().getFieldInfos().fieldInfo(fieldName);
        if (fieldInfo == null || !fieldInfo.hasVectorValues()) {
            return DoubleValues.EMPTY;
        }
        final VectorSimilarityFunction similarityFunction = fieldInfo.getVectorSimilarityFunction();
        if (VectorSimilarityFunction.MAXIMUM_INNER_PRODUCT.equals(similarityFunction)) {
            throw new SearchException("Vector field '" + fieldName + "' was indexed with maximum inner product, "
                                      + "whose scores are not limited to 0 to 1, so its similarity threshold "
                                      + "cannot be used. Rebuild the index after changing the similarity "
                                      + "function, or leave the threshold blank.");
        }
        // A new source for each segment, given the segment's function, so nothing is kept between segments.
        return new FullPrecisionFloatVectorSimilarityValuesSource(queryVector, fieldName, similarityFunction)
                .getValues(ctx, scores);
    }

    @Override
    public boolean needsScores() {
        return false;
    }

    @Override
    public DoubleValuesSource rewrite(final IndexSearcher searcher) {
        return this;
    }

    @Override
    public boolean isCacheable(final LeafReaderContext ctx) {
        // Caching would work out the score of every row in the segment, not only of the rows the rest
        // of the query keeps, which is the work a negated vector term must avoid.
        return false;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof final BoundedVectorSimilarityValuesSource that)) {
            return false;
        }
        return fieldName.equals(that.fieldName) && Arrays.equals(queryVector, that.queryVector);
    }

    @Override
    public int hashCode() {
        return 31 * fieldName.hashCode() + Arrays.hashCode(queryVector);
    }

    @Override
    public String toString() {
        return "BoundedVectorSimilarityValuesSource(" + fieldName + ", " + Arrays.toString(queryVector) + ")";
    }
}
