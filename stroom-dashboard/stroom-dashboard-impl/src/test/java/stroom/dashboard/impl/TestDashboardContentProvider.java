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

package stroom.dashboard.impl;

import stroom.dashboard.shared.ComponentConfig;
import stroom.dashboard.shared.ComponentSelectionHandler;
import stroom.dashboard.shared.DashboardConfig;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.EmbeddedQueryComponentSettings;
import stroom.dashboard.shared.QueryComponentSettings;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.dashboard.shared.TableFilterComponentSettings;
import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.ConditionalFormattingRule;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.Format;
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContent.Kind;
import stroom.query.shared.QueryDoc;
import stroom.query.shared.QueryTablePreferences;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestDashboardContentProvider {

    private static final DocRef DASHBOARD = new DocRef(DashboardDoc.TYPE, "d1", "My dashboard");
    private static final DocRef INDEX = new DocRef("Index", "i1", "Events");
    private static final ExpressionOperator TREE = ExpressionOperator.builder().build();
    private static final DocRef QUERY_REF = new DocRef(QueryDoc.TYPE, "q1", "Saved query");
    private static final Column TIME = Column.builder().id("c1").name("Time").format(Format.DATE_TIME).build();
    private static final Column COUNT = Column.builder().id("c2").name("Count").expression("count()").build();

    /// The time range and each query pane's expression and selection handlers are given, with the pane's data
    /// source.
    @Test
    void testQueryPane() {
        final List<SavedQueryContent> contents = contents(DashboardConfig.builder()
                .timeRange(new TimeRange("r", "day()", null))
                .components(List.of(ComponentConfig.builder()
                        .type("query")
                        .id("q1")
                        .name("Query")
                        .settings(QueryComponentSettings.builder()
                                .dataSource(INDEX)
                                .expression(TREE)
                                .selectionQuery(List.of(handler()))
                                .build())
                        .build()))
                .build());
        assertThat(contents).extracting(SavedQueryContent::part).containsExactly(
                "time range",
                "Pane 'Query', expression",
                "Pane 'Query', selection handler 1");
        assertThat(contents).extracting(SavedQueryContent::kind)
                .containsExactly(Kind.TIME_RANGE, Kind.EXPRESSION_TREE, Kind.EXPRESSION_TREE);
        assertThat(contents.get(1).dataSource()).isEqualTo(INDEX);
        assertThat(contents.get(2).dataSource()).isEqualTo(INDEX);
    }

    /// A table gives each column expression, its formatting rules and its selection handlers, whose terms are of
    /// its columns. A pane with no name is called by its id. A disabled handler isn't used, so isn't given.
    @Test
    void testTable() {
        final List<SavedQueryContent> contents = contents(DashboardConfig.builder()
                .components(List.of(ComponentConfig.builder()
                        .type("table")
                        .id("t1")
                        .settings(TableComponentSettings.builder()
                                .columns(List.of(TIME, COUNT))
                                .conditionalFormattingRules(List.of(rule()))
                                .selectionFilter(List.of(handler(), handler().copy().enabled(false).build()))
                                .build())
                        .build()))
                .build());
        assertThat(contents).extracting(SavedQueryContent::part).containsExactly(
                "Pane 't1', column 'Count'",
                "Pane 't1', conditional formatting rule 1",
                "Pane 't1', selection handler 1");
        assertThat(contents.getFirst().text()).isEqualTo("count()");
        assertThat(contents.get(1).fields()).extracting(QueryField::getFldType)
                .containsExactly(FieldType.DATE, FieldType.TEXT);
        assertThat(contents.get(2).fields()).extracting(QueryField::getFldName).containsExactly("Time", "Count");
    }

    /// The columns of a table are given with the data source of the table's query, so that they are compiled with
    /// the types of its fields, and a table with no query gives them with none.
    @Test
    void testTableColumnsHaveTheDataSourceOfTheQuery() {
        final List<SavedQueryContent> contents = contents(DashboardConfig.builder()
                .components(List.of(
                        ComponentConfig.builder()
                                .type("query")
                                .id("q1")
                                .settings(QueryComponentSettings.builder().dataSource(INDEX).build())
                                .build(),
                        ComponentConfig.builder()
                                .type("table")
                                .id("t1")
                                .settings(TableComponentSettings.builder().queryId("q1").columns(List.of(COUNT))
                                        .build())
                                .build(),
                        ComponentConfig.builder()
                                .type("table")
                                .id("t2")
                                .settings(TableComponentSettings.builder().queryId("missing").columns(List.of(COUNT))
                                        .build())
                                .build()))
                .build());
        assertThat(contents).filteredOn(content -> content.kind() == Kind.EXPRESSION)
                .extracting(SavedQueryContent::part, SavedQueryContent::dataSource)
                .containsExactly(
                        tuple("Pane 't1', column 'Count'", INDEX),
                        tuple("Pane 't2', column 'Count'", null));
    }

    /// An embedded query gives its query and time range, unless it refers to a query document, which is checked on
    /// its own, and its table's rules, selection filter and selection handlers either way. Its query selection
    /// handlers are of its query's data source, of its own query or of the query document it refers to.
    @Test
    void testEmbeddedQuery() {
        final QueryDoc queryDoc = QueryDoc.builder()
                .uuid("e1")
                .query("from Events select Time")
                .timeRange(new TimeRange("r", "day()", null))
                .build();
        final QueryTablePreferences preferences = QueryTablePreferences.builder()
                .columns(List.of(TIME))
                .conditionalFormattingRules(List.of(rule()))
                .selectionFilter(TREE)
                .build();
        final EmbeddedQueryComponentSettings.Builder settings = EmbeddedQueryComponentSettings.builder()
                .embeddedQueryDoc(queryDoc)
                .queryTablePreferences(preferences)
                .selectionFilter(List.of(handler()))
                .queryRef(QUERY_REF)
                .selectionQuery(List.of(handler()));

        final List<SavedQueryContent> embedded = contents(config("Embedded", settings.reference(false).build()));
        assertThat(embedded).extracting(SavedQueryContent::part).containsExactly(
                "Pane 'Embedded'",
                "Pane 'Embedded', time range",
                "Pane 'Embedded', conditional formatting rule 1",
                "Pane 'Embedded', selection filter",
                "Pane 'Embedded', selection handler 1",
                "Pane 'Embedded', query selection handler 1");
        assertThat(embedded.getFirst().text()).isEqualTo("from Events select Time");
        assertThat(embedded.getLast().text()).isEqualTo("from Events select Time");
        assertThat(embedded.getLast().queryRef()).isNull();

        final List<SavedQueryContent> referred = contents(config("Embedded", settings.reference(true).build()));
        assertThat(referred).extracting(SavedQueryContent::kind).doesNotContain(Kind.QUERY, Kind.TIME_RANGE);
        assertThat(referred).hasSize(4);
        assertThat(referred.getLast().text()).isNull();
        assertThat(referred.getLast().queryRef()).isEqualTo(QUERY_REF);
    }

    /// A table filter gives the rules of each column, whose terms are of that column of its table.
    @Test
    void testTableFilter() {
        final ComponentConfig table = ComponentConfig.builder()
                .type("table")
                .id("t1")
                .name("Table")
                .settings(TableComponentSettings.builder().columns(List.of(TIME, COUNT)).build())
                .build();
        final ComponentConfig filter = ComponentConfig.builder()
                .type("tableFilter")
                .id("f1")
                .name("Filter")
                .settings(TableFilterComponentSettings.builder()
                        .tableId("t1")
                        .conditionalFormattingRules(Map.of("c1", List.of(rule())))
                        .build())
                .build();
        final List<SavedQueryContent> contents = contents(DashboardConfig.builder()
                .components(List.of(table, filter))
                .build());
        final List<SavedQueryContent> filterContents = contents.stream()
                .filter(content -> content.part().startsWith("Pane 'Filter'"))
                .toList();
        assertThat(filterContents).singleElement()
                .extracting(SavedQueryContent::part)
                .isEqualTo("Pane 'Filter', column 'Time', conditional formatting rule 1");
        assertThat(filterContents.getFirst().fields()).extracting(QueryField::getFldName).containsExactly("Time");
        assertThat(filterContents.getFirst().fields()).extracting(QueryField::getFldType)
                .containsExactly(FieldType.DATE);
    }

    /// A table filter can filter the table of an embedded query, whose columns its rules are of.
    @Test
    void testTableFilterOfEmbeddedQuery() {
        final ComponentConfig embedded = ComponentConfig.builder()
                .type("embedded-query")
                .id("e1")
                .name("Embedded")
                .settings(EmbeddedQueryComponentSettings.builder()
                        .reference(true)
                        .queryTablePreferences(QueryTablePreferences.builder().columns(List.of(TIME)).build())
                        .build())
                .build();
        final ComponentConfig filter = ComponentConfig.builder()
                .type("tableFilter")
                .id("f1")
                .name("Filter")
                .settings(TableFilterComponentSettings.builder()
                        .tableId("e1")
                        .conditionalFormattingRules(Map.of("c1", List.of(rule())))
                        .build())
                .build();
        final List<SavedQueryContent> contents = contents(DashboardConfig.builder()
                .components(List.of(embedded, filter))
                .build());
        assertThat(contents).singleElement().satisfies(content -> {
            assertThat(content.part()).isEqualTo("Pane 'Filter', column 'Time', conditional formatting rule 1");
            assertThat(content.fields()).extracting(QueryField::getFldType).containsExactly(FieldType.DATE);
        });
    }

    /// Each dashboard in the store is read. One that can't be read is given as unreadable, and those after it are
    /// still read.
    @Test
    void testStore() {
        final DashboardStore store = Mockito.mock(DashboardStore.class);
        final DocRef broken = new DocRef(DashboardDoc.TYPE, "d0", "Broken");
        final DocRef missing = new DocRef(DashboardDoc.TYPE, "d2", "Missing");
        Mockito.when(store.list()).thenReturn(List.of(broken, DASHBOARD, missing));
        Mockito.when(store.readDocument(broken)).thenThrow(new RuntimeException("Unexpected character"));
        Mockito.when(store.readDocument(DASHBOARD)).thenReturn(DashboardDoc.builder()
                .uuid("d1")
                .dashboardConfig(DashboardConfig.builder().timeRange(new TimeRange("r", "day()", null)).build())
                .build());
        Mockito.when(store.readDocument(missing)).thenReturn(null);
        final List<SavedQueryContent> contents = new ArrayList<>();
        new DashboardContentProvider(store).forEach(contents::add);
        assertThat(contents).extracting(SavedQueryContent::doc).containsExactly(broken, DASHBOARD);
        assertThat(contents.getFirst().kind()).isEqualTo(Kind.UNREADABLE);
        assertThat(contents.getFirst().text()).isEqualTo("Unexpected character");
    }

    /// Every part of a dashboard that is fixed is saved fixed, in its place, with the rest of each pane as it was.
    @Test
    void testRewriteEveryPart() {
        final ExpressionOperator fixed = DashboardFixes.TREE;
        final TimeRange fixedTimeRange = DashboardFixes.TIME_RANGE;
        final ComponentConfig query = ComponentConfig.builder()
                .type("query")
                .id("q1")
                .name("Query")
                .settings(QueryComponentSettings.builder()
                        .dataSource(INDEX)
                        .expression(TREE)
                        .selectionQuery(List.of(handler()))
                        .build())
                .build();
        final ComponentConfig table = ComponentConfig.builder()
                .type("table")
                .id("t1")
                .name("Table")
                .settings(TableComponentSettings.builder()
                        .queryId("q1")
                        .columns(List.of(TIME, COUNT))
                        .conditionalFormattingRules(List.of(rule()))
                        .selectionFilter(List.of(handler()))
                        .build())
                .build();
        final ComponentConfig embedded = ComponentConfig.builder()
                .type("embedded-query")
                .id("e1")
                .name("Embedded")
                .settings(EmbeddedQueryComponentSettings.builder()
                        .reference(false)
                        .embeddedQueryDoc(QueryDoc.builder()
                                .uuid("e1")
                                .query("from Events select Time")
                                .timeRange(new TimeRange("r", "day()", null))
                                .build())
                        .queryTablePreferences(QueryTablePreferences.builder()
                                .columns(List.of(TIME))
                                .conditionalFormattingRules(List.of(rule()))
                                .selectionFilter(TREE)
                                .build())
                        .selectionFilter(List.of(handler()))
                        .selectionQuery(List.of(handler()))
                        .build())
                .build();
        final ComponentConfig filter = ComponentConfig.builder()
                .type("tableFilter")
                .id("f1")
                .name("Filter")
                .settings(TableFilterComponentSettings.builder()
                        .tableId("t1")
                        .conditionalFormattingRules(Map.of("c1", List.of(rule())))
                        .build())
                .build();
        final DashboardConfig config = DashboardConfig.builder()
                .timeRange(new TimeRange("r", "day()", null))
                .components(List.of(query, table, embedded, filter))
                .build();

        final DashboardConfig rewritten = DashboardContentProvider.rewrite(DASHBOARD, config, DashboardFixes::fix);

        assertThat(rewritten.getTimeRange()).isEqualTo(fixedTimeRange);
        assertThat(rewritten.getComponents()).extracting(ComponentConfig::getName)
                .containsExactly("Query", "Table", "Embedded", "Filter");
        final QueryComponentSettings querySettings = (QueryComponentSettings) rewritten.getComponents().getFirst()
                .getSettings();
        assertThat(querySettings.getDataSource()).isEqualTo(INDEX);
        assertThat(querySettings.getExpression()).isEqualTo(fixed);
        assertThat(querySettings.getSelectionQuery()).extracting(ComponentSelectionHandler::getExpression)
                .containsExactly(fixed);

        final TableComponentSettings tableSettings = (TableComponentSettings) rewritten.getComponents().get(1)
                .getSettings();
        assertThat(tableSettings.getQueryId()).isEqualTo("q1");
        assertThat(tableSettings.getColumns()).extracting(Column::getId, Column::getExpression)
                .containsExactly(tuple("c1", null), tuple("c2", "fixed count()"));
        assertThat(tableSettings.getConditionalFormattingRules()).extracting(ConditionalFormattingRule::getExpression)
                .containsExactly(fixed);
        assertThat(tableSettings.getSelectionFilter()).extracting(ComponentSelectionHandler::getExpression)
                .containsExactly(fixed);

        final EmbeddedQueryComponentSettings embeddedSettings = (EmbeddedQueryComponentSettings) rewritten
                .getComponents().get(2).getSettings();
        assertThat(embeddedSettings.getEmbeddedQueryDoc().getUuid()).isEqualTo("e1");
        assertThat(embeddedSettings.getEmbeddedQueryDoc().getQuery()).isEqualTo("fixed from Events select Time");
        assertThat(embeddedSettings.getEmbeddedQueryDoc().getTimeRange()).isEqualTo(fixedTimeRange);
        assertThat(embeddedSettings.getQueryTablePreferences().getColumns()).containsExactly(TIME);
        assertThat(embeddedSettings.getQueryTablePreferences().getConditionalFormattingRules())
                .extracting(ConditionalFormattingRule::getExpression)
                .containsExactly(fixed);
        assertThat(embeddedSettings.getQueryTablePreferences().getSelectionFilter()).isEqualTo(fixed);
        assertThat(embeddedSettings.getSelectionFilter()).extracting(ComponentSelectionHandler::getExpression)
                .containsExactly(fixed);
        assertThat(embeddedSettings.getSelectionQuery()).extracting(ComponentSelectionHandler::getExpression)
                .containsExactly(fixed);

        final TableFilterComponentSettings filterSettings = (TableFilterComponentSettings) rewritten.getComponents()
                .get(3).getSettings();
        assertThat(filterSettings.getTableId()).isEqualTo("t1");
        assertThat(filterSettings.getConditionalFormattingRules().get("c1"))
                .extracting(ConditionalFormattingRule::getExpression)
                .containsExactly(fixed);
    }

    /// Only a dashboard whose parts are fixed is saved, and one left as it was isn't.
    @Test
    void testStoreRewrite() {
        final DashboardStore store = Mockito.mock(DashboardStore.class);
        final DocRef other = new DocRef(DashboardDoc.TYPE, "d2", "Other");
        Mockito.when(store.list()).thenReturn(List.of(DASHBOARD, other));
        Mockito.when(store.readDocument(DASHBOARD)).thenReturn(DashboardDoc.builder()
                .uuid("d1")
                .dashboardConfig(DashboardConfig.builder().timeRange(new TimeRange("r", "'x'", null)).build())
                .build());
        Mockito.when(store.readDocument(other)).thenReturn(DashboardDoc.builder()
                .uuid("d2")
                .dashboardConfig(DashboardConfig.builder().timeRange(new TimeRange("r", "day()", null)).build())
                .build());
        final TimeRange fixed = new TimeRange("r", "x", null);

        new DashboardContentProvider(store).rewrite(content -> "'x'".equals(content.timeRange().getFrom())
                ? content.withTimeRange(fixed)
                : content);

        final ArgumentCaptor<DashboardDoc> saved = ArgumentCaptor.forClass(DashboardDoc.class);
        Mockito.verify(store).writeDocument(saved.capture());
        assertThat(saved.getValue().getUuid()).isEqualTo("d1");
        assertThat(saved.getValue().getDashboardConfig().getTimeRange()).isEqualTo(fixed);
    }

    private static DashboardConfig config(final String name, final EmbeddedQueryComponentSettings settings) {
        return DashboardConfig.builder()
                .components(List.of(ComponentConfig.builder()
                        .type("embedded-query")
                        .id("e1")
                        .name(name)
                        .settings(settings)
                        .build()))
                .build();
    }

    private static ComponentSelectionHandler handler() {
        return ComponentSelectionHandler.builder().id("h1").expression(TREE).enabled(true).build();
    }

    private static ConditionalFormattingRule rule() {
        return ConditionalFormattingRule.builder().id("r1").expression(TREE).enabled(true).build();
    }

    private static List<SavedQueryContent> contents(final DashboardConfig config) {
        final List<SavedQueryContent> contents = new ArrayList<>();
        assertThat(DashboardContentProvider.rewrite(DASHBOARD, config, content -> {
            contents.add(content);
            return content;
        })).isSameAs(config);
        return contents;
    }

    /// Gives each part of a dashboard back fixed, in a way that shows it was.
    private static final class DashboardFixes {

        static final ExpressionOperator TREE = ExpressionOperator.builder().op(Op.OR).build();
        static final TimeRange TIME_RANGE = new TimeRange("r", "day() - 1d", null);

        static SavedQueryContent fix(final SavedQueryContent content) {
            return switch (content.kind()) {
                case QUERY, EXPRESSION -> content.withText("fixed " + content.text());
                case EXPRESSION_TREE -> content.withTree(TREE);
                case TIME_RANGE -> content.withTimeRange(TIME_RANGE);
                default -> content;
            };
        }
    }
}
