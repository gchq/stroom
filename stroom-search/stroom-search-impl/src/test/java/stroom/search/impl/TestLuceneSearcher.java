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

package stroom.search.impl;

import stroom.index.shared.LuceneIndexField;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.functions.FieldIndex;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestLuceneSearcher {

    private static final IndexField GROUPS = LuceneIndexField.builder()
            .fldName("Groups")
            .fldType(FieldType.TEXT)
            .stored(true)
            .build();

    // The field cache can be older than the query's types, which its expressions were checked against.
    @Test
    void aStoredFieldHasManyValuesAsTheQuerysTypesSay() {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldTypes(List.of(QueryField.createText("Groups").copy().manyValues(true).build()));

        final IndexField marked = LuceneSearcher.withManyValuesOf(fieldIndex, GROUPS);
        assertThat(marked.isManyValues()).isTrue();
        assertThat(marked.getFldName()).isEqualTo("Groups");
        assertThat(marked.isStored()).isTrue();

        final FieldIndex unmarking = new FieldIndex();
        unmarking.setFieldTypes(List.of(QueryField.createText("Groups")));
        assertThat(LuceneSearcher.withManyValuesOf(unmarking, marked).isManyValues()).isFalse();
    }

    @Test
    void aStoredFieldIsKeptWhereTheyAgreeOrTheQueryHasNoType() {
        assertThat(LuceneSearcher.withManyValuesOf(new FieldIndex(), GROUPS)).isSameAs(GROUPS);

        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldTypes(List.of(QueryField.createText("Groups")));
        assertThat(LuceneSearcher.withManyValuesOf(fieldIndex, GROUPS)).isSameAs(GROUPS);
    }
}
