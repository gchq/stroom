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

package stroom.searchable.impl;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.Coprocessors;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValuesConsumer;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// A store searches each term it can exactly, and Stroom checks each row it finds for the rest of the `where`.
class TestSearchableSearchProvider {

    private static final IndexSearchPlan PLAN = IndexSearchPlan.exactTerms(List.of(
            QueryField.createText("Name"),
            QueryField.createText("Node")));
    private static final ExpressionTerm NODE = ExpressionTerm.builder()
            .field("Node")
            .condition(Condition.EQUALS)
            .literal("'a'")
            .build();
    private static final ExpressionCondition NAME_IGNORING_CASE = ExpressionCondition.builder()
            .expression("Name =~ 'APPLE'")
            .build();

    // The store is given only the parts it searches, every row if none.
    @Test
    void theStoreSearchesOnlyWhatItCan() {
        assertThat(SearchableSearchProvider.searched(PLAN, and(NODE, NAME_IGNORING_CASE))).isEqualTo(and(NODE));
        assertThat(SearchableSearchProvider.searched(PLAN, and(NAME_IGNORING_CASE)))
                .isEqualTo(ExpressionOperator.builder().build());
        assertThat(SearchableSearchProvider.searched(PLAN, null)).isNull();
    }

    // Each row the store finds is checked for the rest, whose fields are added to the field index.
    @Test
    void eachRowIsCheckedForTheRest() {
        final FieldIndex fieldIndex = new FieldIndex();
        final List<Val[]> rows = new ArrayList<>();
        final Coprocessors coprocessors = coprocessors(fieldIndex, rows);

        final ValuesConsumer consumer = SearchableSearchProvider.checked(PLAN,
                and(NODE, NAME_IGNORING_CASE),
                coprocessors,
                DateTimeSettings.builder().build());
        final int name = fieldIndex.getPos("Name");
        consumer.accept(row(fieldIndex.size(), name, "Apple"));
        consumer.accept(row(fieldIndex.size(), name, "Pear"));

        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()[name]).isEqualTo(ValString.create("Apple"));
    }

    // A `where` that the store searches whole gives the rows straight on.
    @Test
    void noCheckForWhatTheStoreSearchesWhole() {
        final Coprocessors coprocessors = coprocessors(new FieldIndex(), new ArrayList<>());

        assertThat(SearchableSearchProvider.checked(PLAN, and(NODE), coprocessors, DateTimeSettings.builder().build()))
                .isSameAs(coprocessors);
    }

    private static Coprocessors coprocessors(final FieldIndex fieldIndex, final List<Val[]> rows) {
        final Coprocessors coprocessors = mock(Coprocessors.class);
        when(coprocessors.getFieldIndex()).thenReturn(fieldIndex);
        when(coprocessors.getExpressionContext()).thenReturn(ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder().build())
                .build());
        doAnswer(invocation -> rows.add(invocation.getArgument(0))).when(coprocessors).accept(any());
        return coprocessors;
    }

    private static Val[] row(final int size, final int pos, final String value) {
        final Val[] values = new Val[size];
        values[pos] = ValString.create(value);
        return values;
    }

    private static ExpressionOperator and(final ExpressionItem... items) {
        return ExpressionOperator.builder().children(List.of(items)).build();
    }
}
