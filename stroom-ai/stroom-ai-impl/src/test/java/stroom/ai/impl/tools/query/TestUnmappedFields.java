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

package stroom.ai.impl.tools.query;

import stroom.ai.api.ElasticDocumentPages;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.PermissionException;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// An Elastic Index's fields whose Elasticsearch type Stroom doesn't map, as describe_data_source lists them.
class TestUnmappedFields {

    private static final DocRef INDEX = new DocRef(ElasticIndexDoc.TYPE, "index-uuid", "Index");

    private final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
    private final UnmappedFields unmappedFields = new UnmappedFields(() -> documents);

    @Test
    void theFieldsStroomListsAndBlankEntriesAreLeftOut() {
        final Map<String, String> read = new HashMap<>();
        read.put("Location", "geo_point");
        read.put("STATUS", "geo_shape");
        read.put("", "binary");
        read.put("Blob", "");
        read.put(null, "binary");
        Mockito.when(documents.unmappedFields(INDEX)).thenReturn(read);

        assertThat(unmappedFields.of(INDEX, Arrays.asList("Status", null)))
                .containsExactly(Map.entry("Location", "geo_point"));
        assertThat(unmappedFields.of(INDEX, null)).containsOnlyKeys("Location", "STATUS");
    }

    @Test
    void nothingIsReadOfAnythingButAnElasticIndexAndNothingIsSaidWhereTheMappingCantBeRead() {
        assertThat(unmappedFields.of(null, List.of())).isEmpty();
        assertThat(unmappedFields.of(new DocRef("Index", "lucene-uuid", "Lucene"), List.of())).isEmpty();
        Mockito.verifyNoInteractions(documents);

        Mockito.when(documents.unmappedFields(INDEX)).thenThrow(new PermissionException(null, "no"));
        assertThat(unmappedFields.of(INDEX, List.of())).isEmpty();
        Mockito.reset(documents);
        Mockito.when(documents.unmappedFields(INDEX)).thenReturn(null);
        assertThat(unmappedFields.of(INDEX, List.of())).isEmpty();
    }

    @Test
    void eachTypeSaysWhetherEsqlReadsIt() {
        assertThat(UnmappedFields.esqlReading("geo_point", true)).isEqualTo("esql_query's pipeline reads it");
        assertThat(UnmappedFields.esqlReading("token_count", true)).isEqualTo("esql_query's pipeline reads it");
        assertThat(UnmappedFields.esqlReading("flattened", true))
                .isEqualTo("esql_query's pipeline reads it whole, as one object (not its keys as columns)");
        assertThat(UnmappedFields.esqlReading("binary", true)).isEqualTo("not readable by ES|QL either");
        assertThat(UnmappedFields.esqlReading("ip_range", false)).isEqualTo("not readable by ES|QL either");
        // ES|QL can't be used: it isn't named.
        assertThat(UnmappedFields.esqlReading("geo_point", false)).isNull();
        // A type not known here: nothing said either way.
        assertThat(UnmappedFields.esqlReading("some_new_type", true)).isNull();
    }

    @Test
    void theGroupIsCappedAndEmptyForNoFields() {
        assertThat(UnmappedFields.note(Map.of(), true)).isEmpty();
        assertThat(UnmappedFields.note(null, true)).isEmpty();
        assertThat(UnmappedFields.note(Map.of("Odd", "some_new_type"), true)).endsWith("\n- Odd (some_new_type)\n");

        final Map<String, String> many = new LinkedHashMap<>();
        IntStream.range(0, UnmappedFields.MAX_LISTED + 5).forEach(i -> many.put("f" + i, "binary"));
        final String note = UnmappedFields.note(many, true);
        assertThat(note).contains("(" + (UnmappedFields.MAX_LISTED + 5) + "):")
                .contains("- f" + (UnmappedFields.MAX_LISTED - 1) + " (binary)")
                .doesNotContain("- f" + UnmappedFields.MAX_LISTED + " ")
                .endsWith("(and 5 more)\n");
    }
}
