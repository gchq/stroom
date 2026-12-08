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

package stroom.processor.impl;

import stroom.docref.DocRef;
import stroom.entity.shared.ExpressionCriteria;
import stroom.meta.shared.MetaFields;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.TimeRange;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContent.Kind;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestProcessorFilterContentProvider {

    /// Each filter that isn't deleted gives its expression and time range. A filter that names no data source is of
    /// the stream store.
    @Test
    void testFilters() {
        final ExpressionOperator expression = ExpressionOperator.builder().build();
        final DocRef index = new DocRef("Index", "i1", "Events");
        final TimeRange timeRange = new TimeRange("t", "day()", null);
        final ProcessorFilter streamFilter = ProcessorFilter.builder()
                .id(7)
                .uuid("f7")
                .pipelineName("Pipe")
                .queryData(QueryData.builder().expression(expression).timeRange(timeRange).build())
                .build();
        final ProcessorFilter indexFilter = ProcessorFilter.builder()
                .id(8)
                .uuid("f8")
                .pipelineUuid("p8")
                .queryData(QueryData.builder().dataSource(index).expression(expression).build())
                .build();
        final ProcessorFilter noQuery = ProcessorFilter.builder().id(9).uuid("f9").build();
        final ProcessorFilterDao dao = Mockito.mock(ProcessorFilterDao.class);
        Mockito.when(dao.find(Mockito.any(ExpressionCriteria.class)))
                .thenReturn(ResultPage.createUnboundedList(List.of(streamFilter, indexFilter, noQuery)));

        final List<SavedQueryContent> contents = new ArrayList<>();
        new ProcessorFilterContentProvider(dao).forEach(contents::add);

        assertThat(contents).extracting(SavedQueryContent::kind)
                .containsExactly(Kind.EXPRESSION_TREE, Kind.TIME_RANGE, Kind.EXPRESSION_TREE);
        assertThat(contents.getFirst().doc().getType()).isEqualTo(ProcessorFilter.ENTITY_TYPE);
        assertThat(contents.getFirst().doc().getUuid()).isEqualTo("f7");
        assertThat(contents.getFirst().doc().getName()).isEqualTo("Filter 7 of Pipe");
        assertThat(contents.getFirst().dataSource()).isEqualTo(MetaFields.STREAM_STORE_DOC_REF);
        assertThat(contents.get(1).timeRange()).isEqualTo(timeRange);
        assertThat(contents.get(2).doc().getName()).isEqualTo("Filter 8 of pipeline p8");
        assertThat(contents.get(2).dataSource()).isEqualTo(index);

        // Only filters that aren't deleted are asked for.
        final ArgumentCaptor<ExpressionCriteria> criteria = ArgumentCaptor.forClass(ExpressionCriteria.class);
        Mockito.verify(dao).find(criteria.capture());
        assertThat(criteria.getValue().getExpression().toString()).contains("Deleted");
    }
}
