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

package stroom.search.elastic.shared;

import stroom.query.api.datasource.FieldType;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestElasticNativeTypes {

    // An object, and a flattened field, which holds an object whole as keywords, are JSON.
    @Test
    void objectsAreJson() throws UnsupportedTypeException {
        assertThat(ElasticNativeTypes.fromNativeType("user", "object")).isEqualTo(FieldType.JSON);
        assertThat(ElasticNativeTypes.fromNativeType("labels", "flattened")).isEqualTo(FieldType.JSON);
        assertThat(ElasticNativeTypes.fromNativeType("user", "nested")).isEqualTo(FieldType.NESTED);
    }

    @Test
    void anUnsupportedTypeIsRefused() {
        assertThatThrownBy(() -> ElasticNativeTypes.fromNativeType("where", "geo_point"))
                .isInstanceOf(UnsupportedTypeException.class)
                .hasMessage("Field 'where' has an unsupported mapping type 'geo_point'");
    }
}
