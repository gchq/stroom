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
import org.apache.lucene.search.FullPrecisionFloatVectorSimilarityValuesSource;

import java.io.IOException;

/// The 0 to 1 similarity score of each row's vector against a query vector, for comparing with a
/// similarity threshold. Each segment scores with the similarity function it was indexed with, which
/// may not be the field's current one if the function was changed without rebuilding the index. A
/// segment indexed with maximum inner product is refused, as its scores are not limited to 0 to 1, so
/// a threshold would keep or drop the wrong rows.
class BoundedVectorSimilarityValuesSource extends FullPrecisionFloatVectorSimilarityValuesSource {

    private final String fieldName;

    /// @param queryVector The vector to score each row's vector against.
    /// @param fieldName   The Lucene name of the vector field.
    BoundedVectorSimilarityValuesSource(final float[] queryVector,
                                        final String fieldName) {
        super(queryVector, fieldName);
        this.fieldName = fieldName;
    }

    /// @throws SearchException if the segment holds the field's vectors indexed with maximum inner
    /// product.
    @Override
    public DoubleValues getValues(final LeafReaderContext ctx,
                                  final DoubleValues scores) throws IOException {
        final FieldInfo fieldInfo = ctx.reader().getFieldInfos().fieldInfo(fieldName);
        if (fieldInfo != null
            && fieldInfo.hasVectorValues()
            && VectorSimilarityFunction.MAXIMUM_INNER_PRODUCT.equals(fieldInfo.getVectorSimilarityFunction())) {
            throw new SearchException("Vector field '" + fieldName + "' was indexed with maximum inner product, "
                                      + "whose scores are not limited to 0 to 1, so its similarity threshold "
                                      + "cannot be used. Rebuild the index after changing the similarity "
                                      + "function, or leave the threshold blank.");
        }
        return super.getValues(ctx, scores);
    }
}
