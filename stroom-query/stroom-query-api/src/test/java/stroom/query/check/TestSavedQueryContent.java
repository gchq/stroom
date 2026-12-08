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
import stroom.query.api.Format;
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.check.SavedQueryContent.Kind;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestSavedQueryContent {

    private static final DocRef DOC = new DocRef("Query", "uuid", "My query");
    private static final ExpressionOperator TREE = ExpressionOperator.builder().build();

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
    /// disabled rule isn't used, so isn't given, as a disabled term isn't read.
    @Test
    void testFormattingRules() {
        final List<SavedQueryContent> contents = new ArrayList<>();
        SavedQueryContent.formattingRules(DOC, "Pane 'T'", Arrays.asList(
                        ConditionalFormattingRule.builder().id("a").expression(TREE).enabled(true).build(),
                        null,
                        ConditionalFormattingRule.builder().id("c").expression(TREE).enabled(true).build(),
                        ConditionalFormattingRule.builder().id("d").expression(TREE).enabled(false).build()),
                List.of(Column.builder().id("1").name("Time").format(Format.DATE_TIME).build()),
                contents::add);
        assertThat(contents).extracting(SavedQueryContent::part)
                .containsExactly("Pane 'T', conditional formatting rule 1", "Pane 'T', conditional formatting rule 3");
        assertThat(contents.getFirst().kind()).isEqualTo(Kind.EXPRESSION_TREE);
        assertThat(contents.getFirst().fields()).extracting(QueryField::getFldType).containsExactly(FieldType.DATE);

        final List<SavedQueryContent> none = new ArrayList<>();
        SavedQueryContent.formattingRules(DOC, null, null, null, none::add);
        assertThat(none).isEmpty();
    }

    /// A saved query gives its query, time range, rules and selection filter, each saying where it is.
    @Test
    void testQueryParts() {
        final List<SavedQueryContent> contents = new ArrayList<>();
        SavedQueryContent.queryParts(DOC, null, "from x select y", new TimeRange("r", "day()", "now()"),
                List.of(Column.builder().id("1").name("Time").format(Format.DATE_TIME).build()),
                List.of(ConditionalFormattingRule.builder().id("a").expression(TREE).enabled(true).build()),
                TREE,
                contents::add);
        assertThat(contents).extracting(SavedQueryContent::kind)
                .containsExactly(Kind.QUERY, Kind.TIME_RANGE, Kind.EXPRESSION_TREE, Kind.EXPRESSION_TREE);
        assertThat(contents).extracting(SavedQueryContent::part)
                .containsExactly(null, "time range", "conditional formatting rule 1", "selection filter");
        assertThat(contents.get(3).fields()).extracting(QueryField::getFldName).containsExactly("Time");

        final List<SavedQueryContent> within = new ArrayList<>();
        SavedQueryContent.queryParts(DOC, "Pane 'Q'", "from x select y", new TimeRange("r", "day()", null),
                null, null, null, within::add);
        assertThat(within).extracting(SavedQueryContent::part).containsExactly("Pane 'Q'", "Pane 'Q', time range");

        final List<SavedQueryContent> nothing = new ArrayList<>();
        SavedQueryContent.queryParts(DOC, null, null, null, null, null, null, nothing::add);
        assertThat(nothing).isEmpty();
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
    }
}
