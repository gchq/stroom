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

package stroom.index.impl;

import stroom.docref.DocRef;
import stroom.index.shared.AddField;
import stroom.index.shared.IndexConstants;
import stroom.index.shared.IndexFieldImpl;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.UpdateField;
import stroom.query.api.datasource.FieldType;
import stroom.security.mock.MockSecurityContext;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;

class TestIndexFieldServiceImpl {

    private static final DocRef INDEX = new DocRef(LuceneIndexDoc.TYPE, "index");

    private final IndexFieldDao indexFieldDao = Mockito.mock(IndexFieldDao.class);
    private final IndexFieldServiceImpl service = new IndexFieldServiceImpl(
            indexFieldDao,
            () -> Mockito.mock(IndexStore.class),
            new MockSecurityContext());

    @ParameterizedTest
    @ValueSource(strings = {IndexConstants.INTERNAL_STREAM_ID, IndexConstants.INTERNAL_TASK_ID})
    void testAddField_reservedName_isRefused(final String name) {
        assertThatThrownBy(() -> service.addField(new AddField(INDEX, field(name))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reserved");

        Mockito.verify(indexFieldDao, Mockito.never()).addField(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {IndexConstants.INTERNAL_STREAM_ID, IndexConstants.INTERNAL_TASK_ID})
    void testUpdateField_toAReservedName_isRefused(final String name) {
        assertThatThrownBy(() -> service.updateField(
                new UpdateField(INDEX, "Old", field(name))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reserved");

        Mockito.verify(indexFieldDao, Mockito.never()).updateField(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {IndexConstants.STREAM_ID, "__stream_id", "Task_Id"})
    void testAddField_otherNames_areAdded(final String name) {
        assertThat(service.addField(new AddField(INDEX, field(name)))).isTrue();

        Mockito.verify(indexFieldDao).addField(any());
    }

    private static IndexFieldImpl field(final String name) {
        return IndexFieldImpl.builder().fldName(name).fldType(FieldType.ID).build();
    }
}
