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

package stroom.search.solr;

import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.search.solr.shared.SolrIndexField;
import stroom.search.solr.shared.SolrNativeTypes;

import java.util.Locale;

/// How Solr holds the values of a field, from the type its schema gives it, which Stroom's type of the field
/// doesn't say: a Stroom date may be a Solr date or a number of milliseconds, and a number may be whole or not.
/// Solr's types are read by [SolrNativeTypes#fieldType(String)]; a type it doesn't know, as one a schema names for
/// itself, is searched and indexed as it was before Stroom read Solr's types.
public final class SolrFieldStorage {

    private SolrFieldStorage() {
        // Static methods only.
    }

    /// Says whether a field is of Solr's `string` type, which holds each value whole, as it is.
    ///
    /// @param indexField The field.
    /// @return Whether it is.
    public static boolean isString(final IndexField indexField) {
        final String nativeType = nativeType(indexField);
        return nativeType != null
               && ("string".equals(nativeType.trim().toLowerCase(Locale.ROOT))
                   || "strings".equals(nativeType.trim().toLowerCase(Locale.ROOT)));
    }

    /// Says whether each value of a field is one term of Solr's index, as a string, a number, a date or a boolean
    /// is, and not the words that an analyser makes of it, which may be none.
    ///
    /// @param indexField The field.
    /// @return Whether it is.
    public static boolean hasWholeValues(final IndexField indexField) {
        final FieldType type = SolrNativeTypes.fieldType(nativeType(indexField));
        return isString(indexField) || (type != null && type != FieldType.TEXT);
    }

    /// Says whether a Stroom date field is held as a Solr date, written as `2024-01-01T00:00:00Z`, rather than as a
    /// number of milliseconds, as one of a Solr type that isn't known is.
    ///
    /// @param indexField The field.
    /// @return Whether it is.
    public static boolean isSolrDate(final IndexField indexField) {
        return SolrNativeTypes.fieldType(nativeType(indexField)) == FieldType.DATE;
    }

    /// Says whether a number field holds numbers that may have a fraction, as Solr's float and double types do, or,
    /// for a field of a Solr type that isn't known, whether Stroom says it is a float or a double.
    ///
    /// @param indexField The field.
    /// @return Whether it does.
    public static boolean isDecimal(final IndexField indexField) {
        final FieldType type = SolrNativeTypes.fieldType(nativeType(indexField));
        final FieldType decimalOrNot = type == null
                ? indexField.getFldType()
                : type;
        return FieldType.FLOAT.equals(decimalOrNot) || FieldType.DOUBLE.equals(decimalOrNot);
    }

    /// Says whether a field is indexed without the positions of its words, so Solr can't search it for a phrase.
    ///
    /// @param indexField The field.
    /// @return Whether it is.
    public static boolean omitsPositions(final IndexField indexField) {
        return indexField instanceof final SolrIndexField solrIndexField
               && (solrIndexField.isOmitPositions() || solrIndexField.isOmitTermFreqAndPositions());
    }

    private static String nativeType(final IndexField indexField) {
        return indexField instanceof final SolrIndexField solrIndexField
                ? solrIndexField.getNativeType()
                : null;
    }
}
