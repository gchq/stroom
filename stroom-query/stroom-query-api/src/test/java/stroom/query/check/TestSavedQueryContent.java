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

package stroom.query.check;

import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.ConditionalFormattingRule;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Format;
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.check.SavedQueryContent.Kind;
import stroom.query.check.SavedQueryContent.QueryParts;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

class TestSavedQueryContent {

    private static final DocRef DOC = new DocRef("Query", "uuid", "My query");
    private static final ExpressionOperator TREE = ExpressionOperator.builder().build();
    private static final ExpressionOperator FIXED = ExpressionOperator.builder()
            .addTerm(ExpressionTerm.builder().field("Time").condition(Condition.EQUALS).value("2024-01-01").build())
            .build();

    /// A Date Time column is a date field, and any other column, or one with no format, is text. Columns with no
    /// name are left out.
    @Test
    void testColumnFields() {
        final List<QueryField> fields = SavedQueryContent.columnFields(Arrays.asList(
                Column.builder().id("1").name("Time").format(Format.DATE_TIME).build(),
                Column.builder().id("2").name("Count").format(Format.NUMBER).build(),
                Column.builder().id("3").name("User").build(),
                Column.builder().id("4").build(),
                null));
        assertThat(fields).extracting(QueryField::getFldName).containsExactly("Time", "Count", "User");
        assertThat(fields).extracting(QueryField::getFldType)
                .containsExactly(FieldType.DATE, FieldType.TEXT, FieldType.TEXT);
        assertThat(SavedQueryContent.columnFields(null)).isEmpty();
    }

    /// Each rule that is enabled and has an expression is given, numbered by its place among all the rules. A
    /// disabled rule isn't used, so isn't given, as a disabled term isn't read. Rules that aren't changed are given
    /// back as they were.
    @Test
    void testFormattingRules() {
        final List<SavedQueryContent> contents = new ArrayList<>();
        final List<ConditionalFormattingRule> rules = Arrays.asList(
                ConditionalFormattingRule.builder().id("a").expression(TREE).enabled(true).build(),
                null,
                ConditionalFormattingRule.builder().id("c").expression(TREE).enabled(true).build(),
                ConditionalFormattingRule.builder().id("d").expression(TREE).enabled(false).build());
        assertThat(SavedQueryContent.rewriteFormattingRules(DOC, "Pane 'T'", rules,
                List.of(Column.builder().id("1").name("Time").format(Format.DATE_TIME).build()),
                collect(contents))).isSameAs(rules);
        assertThat(contents).extracting(SavedQueryContent::part)
                .containsExactly("Pane 'T', conditional formatting rule 1", "Pane 'T', conditional formatting rule 3");
        assertThat(contents.getFirst().kind()).isEqualTo(Kind.EXPRESSION_TREE);
        assertThat(contents.getFirst().fields()).extracting(QueryField::getFldType).containsExactly(FieldType.DATE);

        final List<SavedQueryContent> none = new ArrayList<>();
        assertThat(SavedQueryContent.rewriteFormattingRules(DOC, null, null, null, collect(none))).isNull();
        assertThat(none).isEmpty();
    }

    /// A rule whose tree is changed is given back with that tree, and the rest as they were.
    @Test
    void testFormattingRuleRewritten() {
        final ConditionalFormattingRule first = ConditionalFormattingRule.builder().id("a").expression(TREE)
                .enabled(true).build();
        final ConditionalFormattingRule second = ConditionalFormattingRule.builder().id("b").expression(TREE)
                .enabled(true).build();

        final List<ConditionalFormattingRule> rewritten = SavedQueryContent.rewriteFormattingRules(DOC, null,
                List.of(first, second), null, content -> "conditional formatting rule 2".equals(content.part())
                        ? content.withTree(FIXED)
                        : content);

        assertThat(rewritten).hasSize(2);
        assertThat(rewritten.getFirst()).isSameAs(first);
        assertThat(rewritten.get(1).getId()).isEqualTo("b");
        assertThat(rewritten.get(1).getExpression()).isEqualTo(FIXED);
    }

    /// A saved query gives its query, time range, rules and selection filter, each saying where it is.
    @Test
    void testQueryParts() {
        final List<SavedQueryContent> contents = new ArrayList<>();
        final QueryParts parts = new QueryParts("from x select y", new TimeRange("r", "day()", "now()"),
                List.of(Column.builder().id("1").name("Time").format(Format.DATE_TIME).build()),
                List.of(ConditionalFormattingRule.builder().id("a").expression(TREE).enabled(true).build()),
                TREE);
        assertThat(SavedQueryContent.rewriteQueryParts(DOC, null, parts, collect(contents))).isSameAs(parts);
        assertThat(contents).extracting(SavedQueryContent::kind)
                .containsExactly(Kind.QUERY, Kind.TIME_RANGE, Kind.EXPRESSION_TREE, Kind.EXPRESSION_TREE);
        assertThat(contents).extracting(SavedQueryContent::part)
                .containsExactly(null, "time range", "conditional formatting rule 1", "selection filter");
        assertThat(contents.get(3).fields()).extracting(QueryField::getFldName).containsExactly("Time");

        final List<SavedQueryContent> within = new ArrayList<>();
        SavedQueryContent.rewriteQueryParts(DOC, "Pane 'Q'", new QueryParts("from x select y",
                new TimeRange("r", "day()", null), null, null, null), collect(within));
        assertThat(within).extracting(SavedQueryContent::part).containsExactly("Pane 'Q'", "Pane 'Q', time range");

        final List<SavedQueryContent> nothing = new ArrayList<>();
        SavedQueryContent.rewriteQueryParts(DOC, null, new QueryParts(null, null, null, null, null),
                collect(nothing));
        assertThat(nothing).isEmpty();
    }

    /// The parts of a saved query that are changed are given back changed, and the rest as they were.
    @Test
    void testQueryPartsRewritten() {
        final TimeRange timeRange = new TimeRange("r", "'2024-01-01T00:00:00Z'", null);
        final QueryParts parts = new QueryParts("from x select y", timeRange, null, null, TREE);

        final QueryParts rewritten = SavedQueryContent.rewriteQueryParts(DOC, null, parts, content -> switch (
                content.kind()) {
            case QUERY -> content.withText("from x select z");
            case EXPRESSION_TREE -> content.withTree(FIXED);
            default -> content;
        });

        assertThat(rewritten).isEqualTo(new QueryParts("from x select z", timeRange, null, null, FIXED));
    }

    /// Each kind keeps what it is made with, and no more.
    @Test
    void testKinds() {
        final DocRef dataSource = new DocRef("Index", "i", "Events");
        assertThat(SavedQueryContent.query(DOC, "p", "q"))
                .isEqualTo(new SavedQueryContent(DOC, "p", Kind.QUERY, "q", null, null, null, null, null));
        assertThat(SavedQueryContent.expression(DOC, "p", "e"))
                .isEqualTo(new SavedQueryContent(DOC, "p", Kind.EXPRESSION, "e", null, null, null, null, null));
        assertThat(SavedQueryContent.tree(DOC, "p", TREE, dataSource))
                .isEqualTo(new SavedQueryContent(DOC, "p", Kind.EXPRESSION_TREE, null, TREE, dataSource, null, null,
                        null));
        final DocRef queryRef = new DocRef("Query", "q", "Q");
        assertThat(SavedQueryContent.treeOfQuery(DOC, "p", TREE, "from x select y", queryRef))
                .isEqualTo(new SavedQueryContent(DOC, "p", Kind.EXPRESSION_TREE, "from x select y", TREE, null, null,
                        null, queryRef));
        final TimeRange timeRange = new TimeRange("r", "a", "b");
        assertThat(SavedQueryContent.timeRange(DOC, "p", timeRange))
                .isEqualTo(new SavedQueryContent(DOC, "p", Kind.TIME_RANGE, null, null, null, null, timeRange, null));
        assertThat(SavedQueryContent.unsaved(DOC, "Changed"))
                .isEqualTo(new SavedQueryContent(DOC, null, Kind.UNSAVED, "Changed", null, null, null, null, null));
    }

    /// Each with method changes only what it names.
    @Test
    void testWith() {
        final SavedQueryContent tree = SavedQueryContent.tree(DOC, "p", TREE, new DocRef("Index", "i", "Events"));
        assertThat(tree.withTree(FIXED))
                .isEqualTo(new SavedQueryContent(DOC, "p", Kind.EXPRESSION_TREE, null, FIXED, tree.dataSource(), null,
                        null, null));
        assertThat(SavedQueryContent.query(DOC, "p", "q").withText("r").text()).isEqualTo("r");
        final TimeRange timeRange = new TimeRange("r", "a", "b");
        assertThat(SavedQueryContent.timeRange(DOC, "p", new TimeRange("r", "x", "y")).withTimeRange(timeRange))
                .isEqualTo(SavedQueryContent.timeRange(DOC, "p", timeRange));
    }

    // Takes each part into the list, and gives it back as it was.
    private static UnaryOperator<SavedQueryContent> collect(final List<SavedQueryContent> contents) {
        return content -> {
            contents.add(content);
            return content;
        };
    }
}
