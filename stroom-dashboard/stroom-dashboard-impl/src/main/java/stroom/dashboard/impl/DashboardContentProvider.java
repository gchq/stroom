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
import stroom.dashboard.shared.EmbeddedQueryComponentSettings;
import stroom.dashboard.shared.QueryComponentSettings;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.dashboard.shared.TableFilterComponentSettings;
import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.ConditionalFormattingRule;
import stroom.query.api.datasource.QueryField;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContentProvider;
import stroom.query.shared.QueryDoc;
import stroom.query.shared.QueryTablePreferences;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.function.Consumer;

/// Gives the checker of StroomQL what each dashboard saves that the grammar reads: its time range, the expression
/// of each query pane, the expression of each column of each table, the conditional formatting rules and selection
/// handlers of each table and table filter, and the query and table rules of each embedded query.
public class DashboardContentProvider implements SavedQueryContentProvider {

    private final DashboardStore dashboardStore;

    /// @param dashboardStore The dashboards.
    @Inject
    public DashboardContentProvider(final DashboardStore dashboardStore) {
        this.dashboardStore = dashboardStore;
    }

    @Override
    public void forEach(final Consumer<SavedQueryContent> consumer) {
        SavedQueryContentProvider.forEachDoc(dashboardStore.list(), dashboardStore::readDocument, (docRef, doc) -> {
            if (doc.getDashboardConfig() != null) {
                forEach(docRef, doc.getDashboardConfig(), consumer);
            }
        }, consumer);
    }

    /// Gives what one dashboard saves.
    ///
    /// @param docRef   The dashboard.
    /// @param config   What it saves.
    /// @param consumer Takes each part.
    static void forEach(final DocRef docRef,
                        final DashboardConfig config,
                        final Consumer<SavedQueryContent> consumer) {
        if (config.getTimeRange() != null) {
            consumer.accept(SavedQueryContent.timeRange(docRef, "time range", config.getTimeRange()));
        }
        final List<ComponentConfig> components = NullSafe.list(config.getComponents());
        final Map<String, ComponentConfig> componentsById = new HashMap<>();
        for (final ComponentConfig component : components) {
            if (component != null && component.getId() != null) {
                componentsById.put(component.getId(), component);
            }
        }
        for (final ComponentConfig component : components) {
            if (component != null) {
                forEach(docRef, component, componentsById, consumer);
            }
        }
    }

    private static void forEach(final DocRef docRef,
                                final ComponentConfig component,
                                final Map<String, ComponentConfig> componentsById,
                                final Consumer<SavedQueryContent> consumer) {
        final String pane = describe(component);
        switch (component.getSettings()) {
            case final QueryComponentSettings query -> {
                if (query.getExpression() != null) {
                    consumer.accept(SavedQueryContent.tree(docRef, pane + ", expression", query.getExpression(),
                            query.getDataSource()));
                }
                selectionHandlers(docRef, pane + ", selection handler", query.getSelectionQuery(),
                        query.getDataSource(), consumer);
            }
            case final TableComponentSettings table -> {
                final List<Column> columns = NullSafe.list(table.getColumns());
                // The columns are compiled with the types of the fields of the data source of the table's query.
                final DocRef dataSource = NullSafe.get(componentsById.get(table.getQueryId()),
                        ComponentConfig::getSettings,
                        settings -> settings instanceof final QueryComponentSettings query
                                ? query.getDataSource()
                                : null);
                for (final Column column : columns) {
                    if (column != null && !NullSafe.isBlankString(column.getExpression())) {
                        consumer.accept(SavedQueryContent.expression(docRef,
                                pane + ", column '" + column.getName() + "'", column.getExpression(), dataSource));
                    }
                }
                SavedQueryContent.formattingRules(docRef, pane, table.getConditionalFormattingRules(), columns,
                        consumer);
                selectionHandlers(docRef, pane + ", selection handler", table.getSelectionFilter(),
                        SavedQueryContent.columnFields(columns), consumer);
            }
            case final EmbeddedQueryComponentSettings embedded -> {
                final QueryTablePreferences preferences = embedded.getQueryTablePreferences();
                final List<Column> columns = NullSafe.get(preferences, QueryTablePreferences::getColumns);
                final QueryDoc queryDoc = embedded.getEmbeddedQueryDoc();
                if (!Boolean.TRUE.equals(embedded.getReference()) && queryDoc != null) {
                    // A query that is referred to is checked as the query document it is.
                    SavedQueryContent.queryParts(docRef, pane, queryDoc.getQuery(), queryDoc.getTimeRange(),
                            null, null, null, consumer);
                }
                SavedQueryContent.formattingRules(docRef, pane,
                        NullSafe.get(preferences, QueryTablePreferences::getConditionalFormattingRules), columns,
                        consumer);
                if (NullSafe.get(preferences, QueryTablePreferences::getSelectionFilter) != null) {
                    consumer.accept(SavedQueryContent.tree(docRef, pane + ", selection filter",
                            preferences.getSelectionFilter(), SavedQueryContent.columnFields(columns)));
                }
                // The selection handlers that filter the table by what is selected in other panes, as against the
                // table's own selection filter above.
                selectionHandlers(docRef, pane + ", selection handler", embedded.getSelectionFilter(),
                        SavedQueryContent.columnFields(columns), consumer);
                // The selection handlers that change the query by what is selected in other panes, whose terms are
                // of the query's data source, which the checker works out from the query.
                final String query = Boolean.TRUE.equals(embedded.getReference())
                        ? null
                        : NullSafe.get(queryDoc, QueryDoc::getQuery);
                final DocRef queryRef = Boolean.TRUE.equals(embedded.getReference())
                        ? embedded.getQueryRef()
                        : null;
                int number = 1;
                for (final ComponentSelectionHandler handler : NullSafe.list(embedded.getSelectionQuery())) {
                    if (isUsed(handler) && (query != null || queryRef != null)) {
                        consumer.accept(SavedQueryContent.treeOfQuery(docRef,
                                pane + ", query selection handler " + number, handler.getExpression(), query,
                                queryRef));
                    }
                    number++;
                }
            }
            case final TableFilterComponentSettings filter -> {
                final List<Column> columns = columnsOf(componentsById.get(filter.getTableId()));
                for (final Entry<String, List<ConditionalFormattingRule>> entry
                        : NullSafe.map(filter.getConditionalFormattingRules()).entrySet()) {
                    final List<Column> column = columns.stream()
                            .filter(col -> col != null && entry.getKey() != null && entry.getKey().equals(col.getId()))
                            .toList();
                    // The rules are kept by the column's id, which its author doesn't see, so its name is given.
                    final String columnName = column.isEmpty() || column.getFirst().getName() == null
                            ? entry.getKey()
                            : column.getFirst().getName();
                    SavedQueryContent.formattingRules(docRef,
                            pane + ", column '" + columnName + "'", entry.getValue(), column, consumer);
                }
            }
            case null, default -> {
                // Nothing the grammar reads.
            }
        }
    }

    private static void selectionHandlers(final DocRef docRef,
                                          final String part,
                                          final List<ComponentSelectionHandler> handlers,
                                          final DocRef dataSource,
                                          final Consumer<SavedQueryContent> consumer) {
        int number = 1;
        for (final ComponentSelectionHandler handler : NullSafe.list(handlers)) {
            if (isUsed(handler)) {
                consumer.accept(SavedQueryContent.tree(docRef, part + " " + number, handler.getExpression(),
                        dataSource));
            }
            number++;
        }
    }

    private static void selectionHandlers(final DocRef docRef,
                                          final String part,
                                          final List<ComponentSelectionHandler> handlers,
                                          final List<QueryField> fields,
                                          final Consumer<SavedQueryContent> consumer) {
        int number = 1;
        for (final ComponentSelectionHandler handler : NullSafe.list(handlers)) {
            if (isUsed(handler)) {
                consumer.accept(SavedQueryContent.tree(docRef, part + " " + number, handler.getExpression(),
                        fields));
            }
            number++;
        }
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
}
