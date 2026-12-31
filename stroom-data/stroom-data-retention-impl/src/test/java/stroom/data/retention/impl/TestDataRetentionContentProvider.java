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

package stroom.data.retention.impl;

import stroom.data.retention.shared.DataRetentionRule;
import stroom.data.retention.shared.DataRetentionRules;
import stroom.meta.shared.MetaFields;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.check.SavedQueryContent;
import stroom.util.shared.time.TimeUnit;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestDataRetentionContentProvider {

    /// Each rule's expression is given, with the stream store as its data source.
    @Test
    void testRules() {
        final ExpressionOperator expression = ExpressionOperator.builder().build();
        final DataRetentionRulesService service = Mockito.mock(DataRetentionRulesService.class);
        Mockito.when(service.get()).thenReturn(Optional.of(DataRetentionRules.builder()
                .uuid("rules")
                .rules(List.of(new DataRetentionRule(1, 0L, "Keep", true, expression, 1, null, true)))
                .build()));

        final List<SavedQueryContent> contents = new ArrayList<>();
        new DataRetentionContentProvider(service).forEach(contents::add);

        assertThat(contents).singleElement().satisfies(content -> {
            assertThat(content.doc().getType()).isEqualTo(DataRetentionRules.TYPE);
            assertThat(content.doc().getUuid()).isEqualTo("rules");
            assertThat(content.part()).isEqualTo("rule 1 'Keep'");
            assertThat(content.tree()).isEqualTo(expression);
            assertThat(content.dataSource()).isEqualTo(MetaFields.STREAM_STORE_DOC_REF);
        });
        Mockito.verify(service, Mockito.never()).writeDocument(Mockito.any());
    }

    /// Rules whose expressions are fixed are saved with the rest of each rule as it was.
    @Test
    void testRewrite() {
        final ExpressionOperator fixed = ExpressionOperator.builder().op(Op.OR).build();
        final DataRetentionRulesService service = Mockito.mock(DataRetentionRulesService.class);
        Mockito.when(service.get()).thenReturn(Optional.of(DataRetentionRules.builder()
                .uuid("rules")
                .rules(List.of(new DataRetentionRule(1, 5L, "Keep", true, ExpressionOperator.builder().build(), 3,
                        TimeUnit.WEEKS, false)))
                .build()));

        new DataRetentionContentProvider(service).rewrite(content -> content.withTree(fixed));

        final ArgumentCaptor<DataRetentionRules> saved = ArgumentCaptor.forClass(DataRetentionRules.class);
        Mockito.verify(service).writeDocument(saved.capture());
        assertThat(saved.getValue().getUuid()).isEqualTo("rules");
        assertThat(saved.getValue().getRules()).singleElement().isEqualTo(new DataRetentionRule(1, 5L, "Keep", true,
                fixed, 3, TimeUnit.WEEKS, false));
    }

    /// If there are no rules yet, nothing is given and none are made.
    @Test
    void testNoRules() {
        final DataRetentionRulesService service = Mockito.mock(DataRetentionRulesService.class);
        Mockito.when(service.get()).thenReturn(Optional.empty());

        final List<SavedQueryContent> contents = new ArrayList<>();
        new DataRetentionContentProvider(service).forEach(contents::add);

        assertThat(contents).isEmpty();
        Mockito.verify(service, Mockito.never()).getOrCreate();
    }
}
