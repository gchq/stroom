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
import stroom.dashboard.shared.ComponentSettings;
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
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.QueryField;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContent.QueryParts;
import stroom.query.check.SavedQueryContentProvider;
import stroom.query.shared.QueryDoc;
import stroom.query.shared.QueryTablePreferences;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.function.UnaryOperator;

/// Gives the checker of StroomQL what each dashboard saves that the grammar reads, and saves it again when the
/// checker fixes it: its time range, the expression of each query pane, the expression of each column of each
/// table, the conditional formatting rules and selection handlers of each table and table filter, and the query and
/// table rules of each embedded query.
public class DashboardContentProvider implements SavedQueryContentProvider {

    private final DashboardStore dashboardStore;

    /// @param dashboardStore The dashboards.
    @Inject
    public DashboardContentProvider(final DashboardStore dashboardStore) {
        this.dashboardStore = dashboardStore;
    }

    @Override
    public void rewrite(final UnaryOperator<SavedQueryContent> rewriter) {
        SavedQueryContentProvider.rewriteDocs(dashboardStore.list(), dashboardStore::readDocument,
                DashboardContentProvider::rewrite, dashboardStore::writeDocument, rewriter);
    }

    private static DashboardDoc rewrite(final DocRef docRef,
                                        final DashboardDoc doc,
                                        final UnaryOperator<SavedQueryContent> rewriter) {
        if (doc.getDashboardConfig() == null) {
            return doc;
        }
        final DashboardConfig config = rewrite(docRef, doc.getDashboardConfig(), rewriter);
        return config == doc.getDashboardConfig()
                ? doc
                : doc.copy().dashboardConfig(config).build();
    }

    /// Gives what one dashboard saves to a rewriter.
    ///
    /// @param docRef   The dashboard.
    /// @param config   What it saves.
    /// @param rewriter Takes each part, and gives it as it is to be saved.
    /// @return What it saves as it is to be saved, which is `config` itself if no part changed.
    static DashboardConfig rewrite(final DocRef docRef,
                                   final DashboardConfig config,
                                   final UnaryOperator<SavedQueryContent> rewriter) {
        final TimeRange timeRange = config.getTimeRange() == null
                ? null
                : rewriter.apply(SavedQueryContent.timeRange(docRef, "time range", config.getTimeRange()))
                        .timeRange();
        final List<ComponentConfig> components = config.getComponents();
        final Map<String, ComponentConfig> componentsById = new HashMap<>();
        for (final ComponentConfig component : NullSafe.list(components)) {
            if (component != null && component.getId() != null) {
                componentsById.put(component.getId(), component);
            }
        }
        final List<ComponentConfig> rewritten = new ArrayList<>();
        boolean changed = false;
        for (final ComponentConfig component : NullSafe.list(components)) {
            final ComponentSettings settings = component == null
                    ? null
                    : rewrite(docRef, component, componentsById, rewriter);
            if (component == null || settings == component.getSettings()) {
                rewritten.add(component);
            } else {
                rewritten.add(component.copy().settings(settings).build());
                changed = true;
            }
        }
        if (!changed && Objects.equals(timeRange, config.getTimeRange())) {
            return config;
        }
        return config.copy()
                .timeRange(timeRange)
                .components(changed
                        ? rewritten
                        : components)
                .build();
    }

    // The settings of a pane as they are to be saved, which are its own if no part changed.
    private static ComponentSettings rewrite(final DocRef docRef,
                                             final ComponentConfig component,
                                             final Map<String, ComponentConfig> componentsById,
                                             final UnaryOperator<SavedQueryContent> rewriter) {
        final String pane = describe(component);
        return switch (component.getSettings()) {
            case final QueryComponentSettings query -> rewrite(docRef, pane, query, rewriter);
            case final TableComponentSettings table -> rewrite(docRef, pane, table, componentsById, rewriter);
            case final EmbeddedQueryComponentSettings embedded -> rewrite(docRef, pane, embedded, rewriter);
            case final TableFilterComponentSettings filter -> rewrite(docRef, pane, filter, componentsById,
                    rewriter);
            case null, default -> component.getSettings();
        };
    }

    private static ComponentSettings rewrite(final DocRef docRef,
                                             final String pane,
                                             final QueryComponentSettings query,
                                             final UnaryOperator<SavedQueryContent> rewriter) {
        final ExpressionOperator expression = query.getExpression() == null
                ? null
                : rewriter.apply(SavedQueryContent.tree(docRef, pane + ", expression", query.getExpression(),
                        query.getDataSource())).tree();
        final List<ComponentSelectionHandler> handlers = selectionHandlers(query.getSelectionQuery(),
                (number, handler) -> SavedQueryContent.tree(docRef, pane + ", selection handler " + number,
                        handler.getExpression(), query.getDataSource()), rewriter);
        if (Objects.equals(expression, query.getExpression()) && handlers == query.getSelectionQuery()) {
            return query;
        }
        return query.copy().expression(expression).selectionQuery(handlers).build();
    }

    private static ComponentSettings rewrite(final DocRef docRef,
                                             final String pane,
                                             final TableComponentSettings table,
                                             final Map<String, ComponentConfig> componentsById,
                                             final UnaryOperator<SavedQueryContent> rewriter) {
        final List<Column> columns = NullSafe.list(table.getColumns());
        // The columns are compiled with the types of the fields of the data source of the table's query.
        final DocRef dataSource = NullSafe.get(componentsById.get(table.getQueryId()),
                ComponentConfig::getSettings,
                settings -> settings instanceof final QueryComponentSettings query
                        ? query.getDataSource()
                        : null);
        final List<Column> rewrittenColumns = new ArrayList<>();
        boolean columnsChanged = false;
        for (final Column column : columns) {
            if (column != null && !NullSafe.isBlankString(column.getExpression())) {
                final String expression = rewriter.apply(SavedQueryContent.expression(docRef,
                        pane + ", column '" + column.getName() + "'", column.getExpression(), dataSource)).text();
                if (Objects.equals(expression, column.getExpression())) {
                    rewrittenColumns.add(column);
                } else {
                    rewrittenColumns.add(column.copy().expression(expression).build());
                    columnsChanged = true;
                }
            } else {
                rewrittenColumns.add(column);
            }
        }
        final List<ConditionalFormattingRule> rules = SavedQueryContent.rewriteFormattingRules(docRef, pane,
                table.getConditionalFormattingRules(), columns, rewriter);
        final List<QueryField> fields = SavedQueryContent.columnFields(columns);
        final List<ComponentSelectionHandler> handlers = selectionHandlers(table.getSelectionFilter(),
                (number, handler) -> SavedQueryContent.tree(docRef, pane + ", selection handler " + number,
                        handler.getExpression(), fields), rewriter);
        if (!columnsChanged && rules == table.getConditionalFormattingRules()
            && handlers == table.getSelectionFilter()) {
            return table;
        }
        return table.copy()
                .columns(columnsChanged
                        ? rewrittenColumns
                        : table.getColumns())
                .conditionalFormattingRules(rules)
                .selectionFilter(handlers)
                .build();
    }

    private static ComponentSettings rewrite(final DocRef docRef,
                                             final String pane,
                                             final EmbeddedQueryComponentSettings embedded,
                                             final UnaryOperator<SavedQueryContent> rewriter) {
        final QueryTablePreferences preferences = embedded.getQueryTablePreferences();
        final List<Column> columns = NullSafe.get(preferences, QueryTablePreferences::getColumns);
        final boolean reference = Boolean.TRUE.equals(embedded.getReference());
        final QueryDoc queryDoc = embedded.getEmbeddedQueryDoc();
        QueryDoc rewrittenQueryDoc = queryDoc;
        if (!reference && queryDoc != null) {
            // A query that is referred to is checked and fixed as the query document it is.
            final QueryParts parts = new QueryParts(queryDoc.getQuery(), queryDoc.getTimeRange(), null, null, null);
            final QueryParts rewritten = SavedQueryContent.rewriteQueryParts(docRef, pane, parts, rewriter);
            if (rewritten != parts) {
                rewrittenQueryDoc = queryDoc.copy()
                        .query(rewritten.query())
                        .timeRange(rewritten.timeRange())
                        .build();
            }
        }
        final List<ConditionalFormattingRule> rules = SavedQueryContent.rewriteFormattingRules(docRef, pane,
                NullSafe.get(preferences, QueryTablePreferences::getConditionalFormattingRules), columns,
                rewriter);
        final ExpressionOperator filter = NullSafe.get(preferences, QueryTablePreferences::getSelectionFilter);
        final ExpressionOperator rewrittenFilter = filter == null
                ? null
                : rewriter.apply(SavedQueryContent.tree(docRef, pane + ", selection filter", filter,
                        SavedQueryContent.columnFields(columns))).tree();
        // The selection handlers that filter the table by what is selected in other panes, as against the table's
        // own selection filter above.
        final List<QueryField> fields = SavedQueryContent.columnFields(columns);
        final List<ComponentSelectionHandler> handlers = selectionHandlers(embedded.getSelectionFilter(),
                (number, handler) -> SavedQueryContent.tree(docRef, pane + ", selection handler " + number,
                        handler.getExpression(), fields), rewriter);
        // The selection handlers that change the query by what is selected in other panes, whose terms are of the
        // query's data source, which the checker works out from the query, as it was saved.
        final String query = reference
                ? null
                : NullSafe.get(queryDoc, QueryDoc::getQuery);
        final DocRef queryRef = reference
                ? embedded.getQueryRef()
                : null;
        final List<ComponentSelectionHandler> queryHandlers = query == null && queryRef == null
                ? embedded.getSelectionQuery()
                : selectionHandlers(embedded.getSelectionQuery(),
                        (number, handler) -> SavedQueryContent.treeOfQuery(docRef,
                                pane + ", query selection handler " + number, handler.getExpression(), query,
                                queryRef), rewriter);

        final boolean preferencesChanged = rules != NullSafe.get(preferences,
                QueryTablePreferences::getConditionalFormattingRules)
                                           || !Objects.equals(rewrittenFilter, filter);
        if (rewrittenQueryDoc == queryDoc && !preferencesChanged && handlers == embedded.getSelectionFilter()
            && queryHandlers == embedded.getSelectionQuery()) {
            return embedded;
        }
        return embedded.copy()
                .embeddedQueryDoc(rewrittenQueryDoc)
                .queryTablePreferences(preferencesChanged
                        ? preferences.copy().conditionalFormattingRules(rules).selectionFilter(rewrittenFilter).build()
                        : preferences)
                .selectionFilter(handlers)
                .selectionQuery(queryHandlers)
                .build();
    }

    private static ComponentSettings rewrite(final DocRef docRef,
                                             final String pane,
                                             final TableFilterComponentSettings filter,
                                             final Map<String, ComponentConfig> componentsById,
                                             final UnaryOperator<SavedQueryContent> rewriter) {
        final Map<String, List<ConditionalFormattingRule>> rulesByColumn = filter.getConditionalFormattingRules();
        if (rulesByColumn == null || rulesByColumn.isEmpty()) {
            return filter;
        }
        final List<Column> columns = columnsOf(componentsById.get(filter.getTableId()));
        final Map<String, List<ConditionalFormattingRule>> rewritten = new LinkedHashMap<>();
        boolean changed = false;
        for (final Entry<String, List<ConditionalFormattingRule>> entry : rulesByColumn.entrySet()) {
            final List<Column> column = columns.stream()
                    .filter(col -> col != null && entry.getKey() != null && entry.getKey().equals(col.getId()))
                    .toList();
            // The rules are kept by the column's id, which its author doesn't see, so its name is given.
            final String columnName = column.isEmpty() || column.getFirst().getName() == null
                    ? entry.getKey()
                    : column.getFirst().getName();
            final List<ConditionalFormattingRule> rules = SavedQueryContent.rewriteFormattingRules(docRef,
                    pane + ", column '" + columnName + "'", entry.getValue(), column, rewriter);
            rewritten.put(entry.getKey(), rules);
            changed |= rules != entry.getValue();
        }
        return changed
                ? filter.copy().conditionalFormattingRules(rewritten).build()
                : filter;
    }

    // Gives each selection handler that is used to a rewriter, and gives the handlers as they are to be saved, which
    // are `handlers` itself if none changed.
    private static List<ComponentSelectionHandler> selectionHandlers(
            final List<ComponentSelectionHandler> handlers,
            final HandlerContent content,
            final UnaryOperator<SavedQueryContent> rewriter) {
        if (handlers == null) {
            return null;
        }
        final List<ComponentSelectionHandler> rewritten = new ArrayList<>();
        boolean changed = false;
        int number = 1;
        for (final ComponentSelectionHandler handler : handlers) {
            if (isUsed(handler)) {
                final ExpressionOperator expression = rewriter.apply(content.of(number, handler)).tree();
                if (Objects.equals(expression, handler.getExpression())) {
                    rewritten.add(handler);
                } else {
                    rewritten.add(handler.copy().expression(expression).build());
                    changed = true;
                }
            } else {
                rewritten.add(handler);
            }
            number++;
        }
        return changed
                ? rewritten
                : handlers;
    }

    // Whether a selection handler is used: one that is disabled isn't, so isn't checked, as a disabled term isn't.
    private static boolean isUsed(final ComponentSelectionHandler handler) {
        return handler != null && handler.isEnabled() && handler.getExpression() != null;
    }

    // The columns of the table that a table filter filters, which is a table pane's or an embedded query's.
    private static List<Column> columnsOf(final ComponentConfig component) {
        if (component == null) {
            return List.of();
        }
        return switch (component.getSettings()) {
            case final TableComponentSettings table -> NullSafe.list(table.getColumns());
            case final EmbeddedQueryComponentSettings embedded -> NullSafe.list(
                    NullSafe.get(embedded.getQueryTablePreferences(), QueryTablePreferences::getColumns));
            case null, default -> List.of();
        };
    }

    private static String describe(final ComponentConfig component) {
        return "Pane '" + (component.getName() != null
                ? component.getName()
                : component.getId()) + "'";
    }

    // Makes the content of a selection handler, numbered by its place among all the handlers.
    @FunctionalInterface
    private interface HandlerContent {

        SavedQueryContent of(int number, ComponentSelectionHandler handler);
    }
}
