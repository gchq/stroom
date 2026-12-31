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

package stroom.query.api;

import stroom.query.api.Sort.SortDirection;
import stroom.query.api.Sort.SortNulls;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestSort {

    // A sort saved before case and nulls could be given ignores case and puts nulls where its direction does.
    @Test
    void sortSavedBeforeIgnoresCase() {
        final Sort sort = JsonUtil.readValue("{\"order\":1,\"direction\":\"DESCENDING\"}", Sort.class);

        assertThat(sort).isEqualTo(new Sort(1, SortDirection.DESCENDING));
        assertThat(sort.getCaseSensitive()).isNull();
        assertThat(sort.isCaseSensitive()).isFalse();
        assertThat(sort.getNulls()).isNull();
        assertThat(sort.isNullsFirst()).isFalse();
        assertThat(JsonUtil.writeValueAsString(sort)).doesNotContain("caseSensitive").doesNotContain("nulls");
    }

    @Test
    void jsonRoundTrip() {
        final Sort sort = Sort.builder()
                .order(0)
                .direction(SortDirection.ASCENDING)
                .caseSensitive(true)
                .nulls(SortNulls.LAST)
                .build();
        final Sort fromJson = JsonUtil.readValue(JsonUtil.writeValueAsString(sort), Sort.class);

        assertThat(fromJson).isEqualTo(sort);
        assertThat(fromJson.copy().build()).isEqualTo(sort);
        assertThat(fromJson).isNotEqualTo(sort.copy().caseSensitive(null).build());
        assertThat(fromJson).isNotEqualTo(sort.copy().nulls(null).build());
    }

    // Nulls are first ascending and last descending, unless the sort says where they go.
    @Test
    void nullsFirst() {
        assertThat(new Sort(0, SortDirection.ASCENDING).isNullsFirst()).isTrue();
        assertThat(new Sort(0, null).isNullsFirst()).isTrue();
        assertThat(new Sort(0, SortDirection.DESCENDING).isNullsFirst()).isFalse();
        assertThat(new Sort(0, SortDirection.ASCENDING, null, SortNulls.LAST).isNullsFirst()).isFalse();
        assertThat(new Sort(0, SortDirection.DESCENDING, null, SortNulls.FIRST).isNullsFirst()).isTrue();
    }
}
