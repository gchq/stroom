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

package stroom.index.lucene;

import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexField;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.SearchRequest;
import stroom.query.language.functions.ValString;
import stroom.search.extraction.FieldValue;
import stroom.search.impl.SearchConfig;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestLuceneMemoryIndex {

    private static final ExpressionCondition USER_IS_BOB = ExpressionCondition.builder()
            .expression("lowerCase(UserId) = 'bob'")
            .fields(List.of("UserId"))
            .build();

    @Test
    void conditionItemIsWorkedOutForEachEventBesideTheTermsThatLuceneSearches() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addTerm(ExpressionTerm.equals("Feed", "A"))
                .addItem(USER_IS_BOB)
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "BOB"))).isTrue();
        assertThat(index.match(rule, event("A", "jo"))).isFalse();
        assertThat(index.match(rule, event("B", "BOB"))).isFalse();
    }

    @Test
    void ruleOfOnlyAConditionItemMatches() {
        final SearchRequest rule = rule(ExpressionOperator.builder().addItem(USER_IS_BOB).build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "Bob"))).isTrue();
        assertThat(index.match(rule, event("A", "jo"))).isFalse();
    }

    @Test
    void conditionItemIsInTheLogicAroundIt() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(ExpressionTerm.equals("Feed", "A"))
                .addOperator(ExpressionOperator.builder().op(Op.NOT).addItem(USER_IS_BOB).build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "BOB"))).isTrue();
        assertThat(index.match(rule, event("B", "jo"))).isTrue();
        assertThat(index.match(rule, event("B", "BOB"))).isFalse();
    }

    private static LuceneMemoryIndex index() {
        return new LuceneMemoryIndex(
                new SearchExpressionQueryBuilderFactory(null, SearchConfig::new, () -> null),
                FieldFactory::new);
    }

    private static SearchRequest rule(final ExpressionOperator expression) {
        return new SearchRequest(
                null,
                new QueryKey("rule"),
                Query.builder().dataSource(new DocRef("Index", "index")).expression(expression).build(),
                List.of(),
                DateTimeSettings.builder().build(),
                false);
    }

    private static List<FieldValue> event(final String feed, final String userId) {
        return List.of(
                new FieldValue(LuceneIndexField.createField("Feed"), ValString.create(feed)),
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create(userId)));
    }

    @Test
    void conditionItemThatUsesNoFieldIsWorkedOut() {
        final SearchRequest never = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("1 = 2").build())
                .build());
        final SearchRequest always = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("1 = 1").build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(never, event("A", "bob"))).isFalse();
        assertThat(index().match(always, event("A", "bob"))).isTrue();
    }

    @Test
    void valueThatCouldNotBeReadIsNull() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("UserId is null")
                        .fields(List.of("UserId"))
                        .build())
                .build());
        final List<FieldValue> event = List.of(
                new FieldValue(LuceneIndexField.createField("Feed"), ValString.create("A")),
                new FieldValue(LuceneIndexField.createField("UserId"), null));

        assertThat(index().match(rule, event)).isTrue();
    }

    @Test
    void conditionSeesTheFirstValueOfAFieldThatTheEventHasMoreThanOnce() {
        final SearchRequest rule = rule(ExpressionOperator.builder().addItem(USER_IS_BOB).build());
        final List<FieldValue> event = List.of(
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create("bob")),
                new FieldValue(LuceneIndexField.createField("UserId"), ValString.create("jo")));

        assertThat(index().match(rule, event)).isTrue();
    }

    @Test
    void conditionThatCanNotBeReadMatchesNoEvent() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("UserId = = 'a'")
                        .fields(List.of("UserId"))
                        .build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "a"))).isFalse();
        assertThat(index.match(rule, event("A", "a"))).isFalse();
    }

    @Test
    void partWithNoConditionCanMatchAnEventWithNothingIndexed() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("1 = 1").build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(ExpressionTerm.equals("Feed", "X"))
                        .build())
                .build());

        assertThat(index().match(rule, List.of())).isTrue();
    }

    @Test
    void conditionIsGivenTheFieldsThatItsTextUses() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("lowerCase(UserId) = 'bob'").build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("A", "BOB"))).isTrue();
        assertThat(index.match(rule, event("A", "jo"))).isFalse();
    }

    @Test
    void notOfSeveralChildrenMatchesWhereNoneOfThemDoes() {
        final SearchRequest rule = rule(ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(ExpressionTerm.equals("Feed", "A"))
                        .addItem(USER_IS_BOB)
                        .build())
                .build());
        final LuceneMemoryIndex index = index();

        assertThat(index.match(rule, event("B", "jo"))).isTrue();
        assertThat(index.match(rule, event("A", "jo"))).isFalse();
        assertThat(index.match(rule, event("B", "bob"))).isFalse();
    }
}
