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

package stroom.search.solr.shared;

import stroom.query.api.datasource.FieldType;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class TestSolrNativeTypes {

    /// Solr's own types give the types of the values Solr gives, and a type a schema names for itself none.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "plong|LONG",
            "plongs|LONG",
            "tlong|LONG",
            "long|LONG",
            "pint|INTEGER",
            "int|INTEGER",
            "pfloat|FLOAT",
            "pdouble|DOUBLE",
            "pdate|DATE",
            "pdates|DATE",
            "tdate|DATE",
            "boolean|BOOLEAN",
            "booleans|BOOLEAN",
            "string|TEXT",
            "strings|TEXT",
            "text_general|TEXT",
            "text_en|TEXT",
            "PLong|LONG",
            "binary|",
            "location|",
            "point|",
            "myType|",
            "|"})
    void fieldType(final String nativeType, final FieldType fieldType) {
        assertThat(SolrNativeTypes.fieldType(nativeType)).isEqualTo(fieldType);
    }
}
