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

package stroom.receive.rules.impl;

import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.datasource.QueryField;
import stroom.query.check.SavedQueryContent;
import stroom.receive.rules.shared.ReceiveAction;
import stroom.receive.rules.shared.ReceiveDataRule;
import stroom.receive.rules.shared.ReceiveDataRules;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestReceiveDataRulesContentProvider {

    /// Each rule's expression is given, with the fields that the rules document gives itself.
    @Test
    void testRules() {
        final DocRef docRef = new DocRef(ReceiveDataRules.TYPE, "rules", "Rules");
        final ExpressionOperator expression = ExpressionOperator.builder().build();
        final QueryField received = QueryField.createDate("ReceivedTime");
        final ReceiveDataRuleSetStore store = Mockito.mock(ReceiveDataRuleSetStore.class);
        Mockito.when(store.list()).thenReturn(List.of(docRef));
        Mockito.when(store.readDocument(docRef)).thenReturn(ReceiveDataRules.builder()
                .uuid("rules")
                .fields(List.of(received))
                .rules(List.of(new ReceiveDataRule(2, 0L, "Drop old", true, expression, ReceiveAction.DROP)))
                .build());

        final List<SavedQueryContent> contents = new ArrayList<>();
        new ReceiveDataRulesContentProvider(store).forEach(contents::add);

        assertThat(contents).containsExactly(
                SavedQueryContent.tree(docRef, "rule 2 'Drop old'", expression, List.of(received)));
        Mockito.verify(store, Mockito.never()).getOrCreate();
        Mockito.verify(store, Mockito.never()).writeDocument(Mockito.any());
    }

    /// Rules whose expressions are fixed are saved with the rest of them as they were, and a rule that is left as
    /// it was is kept as it was.
    @Test
    void testRewrite() {
        final DocRef docRef = new DocRef(ReceiveDataRules.TYPE, "rules", "Rules");
        final ExpressionOperator expression = ExpressionOperator.builder().build();
        final ExpressionOperator fixed = ExpressionOperator.builder().op(Op.OR).build();
        final ReceiveDataRule kept = new ReceiveDataRule(1, 0L, "Keep", true, fixed, ReceiveAction.RECEIVE);
        final ReceiveDataRuleSetStore store = Mockito.mock(ReceiveDataRuleSetStore.class);
        Mockito.when(store.list()).thenReturn(List.of(docRef));
        Mockito.when(store.readDocument(docRef)).thenReturn(ReceiveDataRules.builder()
                .uuid("rules")
                .rules(List.of(kept, new ReceiveDataRule(2, 0L, "Drop old", true, expression, ReceiveAction.DROP)))
                .build());

        new ReceiveDataRulesContentProvider(store).rewrite(content -> content.withTree(fixed));

        final ArgumentCaptor<ReceiveDataRules> saved = ArgumentCaptor.forClass(ReceiveDataRules.class);
        Mockito.verify(store).writeDocument(saved.capture());
        assertThat(saved.getValue().getUuid()).isEqualTo("rules");
        assertThat(saved.getValue().getRules()).hasSize(2);
        assertThat(saved.getValue().getRules().getFirst()).isSameAs(kept);
        assertThat(saved.getValue().getRules().get(1).getName()).isEqualTo("Drop old");
        assertThat(saved.getValue().getRules().get(1).getAction()).isEqualTo(ReceiveAction.DROP);
        assertThat(saved.getValue().getRules().get(1).getExpression()).isEqualTo(fixed);
    }
}
