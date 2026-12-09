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

package stroom.query.common.v2;

import stroom.docref.DocRef;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.functions.Type;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TestDataSourceFieldTypes {

    private static final DocRef INDEX = new DocRef("Index", "index-1", "Events");
    private static final List<QueryField> FIELDS = List.of(QueryField.createText("UserId"));

    private final DataSourceProviderRegistry registry = Mockito.mock(DataSourceProviderRegistry.class);
    private final AtomicLong nanos = new AtomicLong();
    private final DataSourceFieldTypes fieldTypes = new DataSourceFieldTypes(() -> registry, nanos::get);

    /// The fields of a data source are found once, and found again once they have been kept long enough.
    @Test
    void keptForAShortTime() {
        when(registry.getFieldInfo(any())).thenReturn(ResultPage.createUnboundedList(FIELDS));

        assertThat(fieldTypes.fieldsOf(INDEX)).isEqualTo(FIELDS);
        nanos.addAndGet(DataSourceFieldTypes.KEEP_FOR.toNanos() - 1);
        assertThat(fieldTypes.fieldsOf(INDEX)).isEqualTo(FIELDS);
        verify(registry, times(1)).getFieldInfo(any());

        nanos.addAndGet(1);
        assertThat(fieldTypes.fieldsOf(INDEX)).isEqualTo(FIELDS);
        verify(registry, times(2)).getFieldInfo(any());
    }

    /// A data source whose fields can't be found has none, so its fields aren't checked, and there are none
    /// without a data source.
    @Test
    void noFields() {
        when(registry.getFieldInfo(any())).thenThrow(new RuntimeException("No such index"));

        assertThat(fieldTypes.fieldsOf(INDEX)).isEmpty();
        assertThat(fieldTypes.fieldsOf(null)).isEmpty();
        assertThat(fieldTypes.fieldIndexOf(null).getType("UserId")).isNull();
    }

    /// A field index has the types of the fields.
    @Test
    void fieldIndexHasTheTypes() {
        when(registry.getFieldInfo(any())).thenReturn(ResultPage.createUnboundedList(FIELDS));

        assertThat(fieldTypes.fieldIndexOf(INDEX).getType("UserId")).isEqualTo(Type.STRING);
    }
}
