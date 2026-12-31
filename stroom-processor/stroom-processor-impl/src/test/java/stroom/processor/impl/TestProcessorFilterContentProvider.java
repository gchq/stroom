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
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.TimeRange;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContent.Kind;
import stroom.security.api.SecurityContext;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

class TestProcessorFilterContentProvider {

    /// Each filter that isn't deleted gives its expression and time range. A filter that names no data source is of
    /// the stream store.
    @Test
    void testFilters() {
        final ExpressionOperator expression = ExpressionOperator.builder().build();
        final DocRef index = new DocRef("Index", "i1", "Events");
        final TimeRange timeRange = new TimeRange("t", "startOfDay()", null);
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
        final ProcessorFilterDependencies dependencies = Mockito.mock(ProcessorFilterDependencies.class);
        new ProcessorFilterContentProvider(dao, securityContext(), () -> dependencies).forEach(contents::add);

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
        Mockito.verify(dao, Mockito.never()).update(Mockito.any());
        Mockito.verifyNoInteractions(dependencies);
    }

    /// A filter whose expression or time range is fixed is saved with the rest of it as it was, its run-as user
    /// too, though it has none, its audit stamped and its dependencies kept, and one that is left as it was isn't
    /// saved.
    @Test
    void testRewrite() {
        final ExpressionOperator expression = ExpressionOperator.builder().build();
        final ExpressionOperator fixed = ExpressionOperator.builder().op(Op.OR).build();
        final TimeRange timeRange = new TimeRange("t", "'2024-01-01T00:00:00Z'", null);
        final TimeRange fixedTimeRange = new TimeRange("t", "2024-01-01T00:00:00Z", null);
        final ProcessorFilter changed = ProcessorFilter.builder()
                .id(7)
                .uuid("f7")
                .priority(5)
                .queryData(QueryData.builder().expression(expression).timeRange(timeRange).build())
                .build();
        final ProcessorFilter unchanged = ProcessorFilter.builder()
                .id(8)
                .uuid("f8")
                .queryData(QueryData.builder().expression(fixed).build())
                .build();
        final ProcessorFilterDao dao = Mockito.mock(ProcessorFilterDao.class);
        Mockito.when(dao.find(Mockito.any(ExpressionCriteria.class)))
                .thenReturn(ResultPage.createUnboundedList(List.of(changed, unchanged)));
        final ProcessorFilter afterSave = changed.copy().version(2).build();
        Mockito.when(dao.update(Mockito.any())).thenReturn(afterSave);
        final ProcessorFilterDependencies dependencies = Mockito.mock(ProcessorFilterDependencies.class);

        final UnaryOperator<SavedQueryContent> fix = content -> switch (content.kind()) {
            case EXPRESSION_TREE -> content.withTree(fixed);
            case TIME_RANGE -> content.withTimeRange(fixedTimeRange);
            default -> content;
        };

        new ProcessorFilterContentProvider(dao, securityContext(), () -> dependencies).rewrite(fix);

        final ArgumentCaptor<ProcessorFilter> saved = ArgumentCaptor.forClass(ProcessorFilter.class);
        Mockito.verify(dao).update(saved.capture());
        Mockito.verify(dependencies).update(afterSave);
        Mockito.verifyNoMoreInteractions(dependencies);
        assertThat(saved.getValue().getUuid()).isEqualTo("f7");
        assertThat(saved.getValue().getPriority()).isEqualTo(5);
        assertThat(saved.getValue().getRunAsUser()).isNull();
        assertThat(saved.getValue().getUpdateUser()).isEqualTo("Processing user");
        assertThat(saved.getValue().getQueryData().getExpression()).isEqualTo(fixed);
        assertThat(saved.getValue().getQueryData().getTimeRange()).isEqualTo(fixedTimeRange);
    }

    /// A filter that can't be saved, as it was changed by someone else, is given as unsaved, and the rest are still
    /// saved.
    @Test
    void testRewriteUnsaved() {
        final ExpressionOperator fixed = ExpressionOperator.builder().op(Op.OR).build();
        final ProcessorFilter first = ProcessorFilter.builder().id(7).uuid("f7")
                .queryData(QueryData.builder().expression(ExpressionOperator.builder().build()).build())
                .build();
        final ProcessorFilter second = ProcessorFilter.builder().id(8).uuid("f8")
                .queryData(QueryData.builder().expression(ExpressionOperator.builder().build()).build())
                .build();
        final ProcessorFilterDao dao = Mockito.mock(ProcessorFilterDao.class);
        Mockito.when(dao.find(Mockito.any(ExpressionCriteria.class)))
                .thenReturn(ResultPage.createUnboundedList(List.of(first, second)));
        Mockito.when(dao.update(Mockito.argThat(filter -> "f7".equals(filter.getUuid()))))
                .thenThrow(new RuntimeException("Changed by someone else"));
        final ProcessorFilterDependencies dependencies = Mockito.mock(ProcessorFilterDependencies.class);
        final List<SavedQueryContent> contents = new ArrayList<>();

        new ProcessorFilterContentProvider(dao, securityContext(), () -> dependencies).rewrite(content -> {
            contents.add(content);
            return content.kind() == Kind.EXPRESSION_TREE
                    ? content.withTree(fixed)
                    : content;
        });

        assertThat(contents).extracting(SavedQueryContent::kind)
                .containsExactly(Kind.EXPRESSION_TREE, Kind.UNSAVED, Kind.EXPRESSION_TREE);
        assertThat(contents.get(1).text()).isEqualTo("Changed by someone else");
        Mockito.verify(dao, Mockito.times(2)).update(Mockito.any());
        Mockito.verify(dependencies).update(Mockito.any());
    }

    private static SecurityContext securityContext() {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.getUserIdentityForAudit()).thenReturn("Processing user");
        return securityContext;
    }
}
