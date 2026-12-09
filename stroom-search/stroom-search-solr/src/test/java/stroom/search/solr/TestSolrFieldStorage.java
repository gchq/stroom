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
import stroom.search.solr.shared.SolrIndexField;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestSolrFieldStorage {

    // Only Solr's string type holds each value whole as text.
    @Test
    void stringIsOnlySolrsStringType() {
        assertThat(SolrFieldStorage.isString(field(FieldType.KEYWORD, "string"))).isTrue();
        assertThat(SolrFieldStorage.isString(field(FieldType.KEYWORD, " Strings "))).isTrue();
        assertThat(SolrFieldStorage.isString(field(FieldType.TEXT, "text_general"))).isFalse();
        assertThat(SolrFieldStorage.isString(field(FieldType.KEYWORD, null))).isFalse();
    }

    // A string, number, date or boolean is one term, and analysed text, or a type that isn't known, may not be.
    @Test
    void wholeValuesAreThoseOfSolrsKnownTypesButText() {
        assertThat(SolrFieldStorage.hasWholeValues(field(FieldType.KEYWORD, "string"))).isTrue();
        assertThat(SolrFieldStorage.hasWholeValues(field(FieldType.LONG, "plongs"))).isTrue();
        assertThat(SolrFieldStorage.hasWholeValues(field(FieldType.DATE, "tdate"))).isTrue();
        assertThat(SolrFieldStorage.hasWholeValues(field(FieldType.TEXT, "text_en"))).isFalse();
        assertThat(SolrFieldStorage.hasWholeValues(field(FieldType.TEXT, "my_type"))).isFalse();
    }

    // A date is a Solr date only if Solr's type says so, and is otherwise milliseconds, as it was before Stroom read
    // Solr's types, as for a type a schema names for itself.
    @Test
    void aDateIsASolrDateOnlyOfSolrsDateType() {
        assertThat(SolrFieldStorage.isSolrDate(field(FieldType.DATE, "pdate"))).isTrue();
        assertThat(SolrFieldStorage.isSolrDate(field(FieldType.DATE, "pdates"))).isTrue();
        assertThat(SolrFieldStorage.isSolrDate(field(FieldType.DATE, "plong"))).isFalse();
        assertThat(SolrFieldStorage.isSolrDate(field(FieldType.DATE, "epoch_ms"))).isFalse();
        assertThat(SolrFieldStorage.isSolrDate(field(FieldType.DATE, null))).isFalse();
    }

    // A number with a fraction is held by Solr's float and double types, or for a type that isn't known, by Stroom's.
    @Test
    void aDecimalIsBySolrsTypeOrElseStroomsType() {
        assertThat(SolrFieldStorage.isDecimal(field(FieldType.DOUBLE, "pdouble"))).isTrue();
        assertThat(SolrFieldStorage.isDecimal(field(FieldType.LONG, "pfloat"))).isTrue();
        assertThat(SolrFieldStorage.isDecimal(field(FieldType.DOUBLE, "plong"))).isFalse();
        assertThat(SolrFieldStorage.isDecimal(field(FieldType.FLOAT, null))).isTrue();
        assertThat(SolrFieldStorage.isDecimal(field(FieldType.INTEGER, "point_type"))).isFalse();
    }

    // A field indexed without the positions of its words can't be searched for a phrase.
    @Test
    void positionsAreOmittedByEitherSetting() {
        assertThat(SolrFieldStorage.omitsPositions(SolrIndexField.builder().fldName("f").omitPositions(true).build()))
                .isTrue();
        assertThat(SolrFieldStorage.omitsPositions(SolrIndexField.builder()
                .fldName("f")
                .omitTermFreqAndPositions(true)
                .build())).isTrue();
        assertThat(SolrFieldStorage.omitsPositions(field(FieldType.TEXT, "text_general"))).isFalse();
    }

    private static SolrIndexField field(final FieldType type, final String nativeType) {
        return SolrIndexField.builder().fldName("f").fldType(type).nativeType(nativeType).build();
    }
}
