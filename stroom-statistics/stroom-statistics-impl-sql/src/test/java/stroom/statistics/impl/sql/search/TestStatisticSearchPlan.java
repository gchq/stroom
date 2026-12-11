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

package stroom.statistics.impl.sql.search;

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.ConditionSet;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.IndexSearchPlan.Kind;
import stroom.statistics.impl.sql.shared.StatisticStoreDoc;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestStatisticSearchPlan {

    private static final String TAG = "user";
    private static final List<QueryField> FIELDS = List.of(
            QueryField.builder()
                    .fldName(StatisticStoreDoc.FIELD_NAME_DATE_TIME)
                    .fldType(FieldType.DATE)
                    .conditionSet(ConditionSet.STAT_DATE)
                    .queryable(true)
                    .build(),
            QueryField.builder()
                    .fldName(TAG)
                    .fldType(FieldType.TEXT)
                    .conditionSet(ConditionSet.STAT_TEXT)
                    .queryable(true)
                    .build(),
            QueryField.createLong(StatisticStoreDoc.FIELD_NAME_COUNT, false));
    private static final ExpressionTerm TIME = ExpressionTerm.builder()
            .field(StatisticStoreDoc.FIELD_NAME_DATE_TIME)
            .condition(Condition.GREATER_THAN)
            .value("2020-01-01T00:00:00.000Z")
            .build();

    // A typed tag is narrowed, as the database ignores case, and its != is left to Stroom.
    @Test
    void typedTagsAreNarrowedOrChecked() {
        final IndexSearchPlan plan = plan(and(TIME));

        assertThat(plan.kind(typed(TAG, Condition.EQUALS, "'jbloggs'"))).isEqualTo(Kind.NARROWED);
        assertThat(plan.kind(typed(TAG, Condition.IN, "('a', 'b,c')"))).isEqualTo(Kind.NARROWED);
        assertThat(plan.kind(typed(TAG, Condition.NOT_EQUALS, "'jbloggs'"))).isEqualTo(Kind.CHECKED);
        assertThat(plan.kind(typed(TAG, Condition.EQUALS, "5"))).isEqualTo(Kind.CHECKED);
        assertThat(plan.kind(ExpressionTerm.builder().field(TAG).condition(Condition.EQUALS).value("a").build()))
                .isEqualTo(Kind.EXACT);
    }

    // A typed time is exact where every row must pass it, which bounds the search, and is checked elsewhere; an
    // untyped one bounds the search wherever it is, as it always has.
    @Test
    void timeIsExactOnlyWhereItBoundsTheSearch() {
        final ExpressionTerm tag = typed(TAG, Condition.EQUALS, "'a'");
        final ExpressionTerm otherTime = ExpressionTerm.builder()
                .field(StatisticStoreDoc.FIELD_NAME_DATE_TIME)
                .condition(Condition.LESS_THAN)
                .literal("2021-01-01T00:00:00.000Z")
                .build();
        final ExpressionOperator or = ExpressionOperator.builder().op(Op.OR).addTerm(otherTime).addTerm(tag).build();
        final IndexSearchPlan plan = plan(and(TIME, or));

        assertThat(plan.kind(TIME)).isEqualTo(Kind.EXACT);
        assertThat(plan.kind(otherTime)).isEqualTo(Kind.CHECKED);
        assertThat(plan.kind(otherTime.copy().literal(null).value("2021-01-01T00:00:00.000Z").build()))
                .isEqualTo(Kind.EXACT);
        assertThat(plan.searchedOrEvery(and(TIME, or))).isEqualTo(and(TIME));
    }

    // A count, which the key doesn't hold, and a condition item are left to Stroom.
    @Test
    void countsAndConditionItemsAreChecked() {
        final ExpressionTerm count = typed(StatisticStoreDoc.FIELD_NAME_COUNT, Condition.GREATER_THAN, "5");
        final ExpressionCondition item = ExpressionCondition.builder()
                .expression(TAG + " =~ 'A'")
                .fields(List.of(TAG))
                .build();
        final IndexSearchPlan plan = plan(and(TIME, count, item));

        assertThat(plan.kind(count)).isEqualTo(Kind.CHECKED);
        // Untyped terms are read as they were.
        assertThat(plan.kind(ExpressionTerm.builder()
                .field(StatisticStoreDoc.FIELD_NAME_COUNT)
                .condition(Condition.GREATER_THAN)
                .value("5")
                .build())).isEqualTo(Kind.EXACT);
        assertThat(plan.kind(ExpressionTerm.builder()
                .field(StatisticStoreDoc.FIELD_NAME_DATE_TIME)
                .condition(Condition.IN_DICTIONARY)
                .value("x")
                .build())).isEqualTo(Kind.EXACT);
        // A name with spaces isn't the time to the criteria, so Stroom checks it rather than the database searching
        // it as a tag.
        assertThat(plan.kind(typed(StatisticStoreDoc.FIELD_NAME_DATE_TIME + " ", Condition.LESS_THAN,
                "2021-01-01T00:00:00.000Z"))).isEqualTo(Kind.CHECKED);
        assertThat(plan.searchedOrEvery(and(TIME, count, item))).isEqualTo(and(TIME));
    }

    private static IndexSearchPlan plan(final ExpressionOperator where) {
        return StatisticSearchPlan.create(FIELDS, where);
    }

    private static ExpressionTerm typed(final String field, final Condition condition, final String literal) {
        return ExpressionTerm.builder().field(field).condition(condition).literal(literal).build();
    }

    private static ExpressionOperator and(final ExpressionItem... items) {
        return ExpressionOperator.builder().children(List.of(items)).build();
    }
}
