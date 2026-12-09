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
import stroom.query.api.datasource.QueryField;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/// A part of something saved that the grammar of StroomQL reads when it is used: a query, an expression, the date
/// terms of an expression tree, or the ends of a time range. The checker of StroomQL reads each, to list what no
/// longer reads.
///
/// @param doc        What it is saved in, as a document, or a processor filter, with its name.
/// @param part       Where it is in what it is saved in, in words, as `Table 'Events', column 'Count'`, or null
///                   if it is the whole of it.
/// @param kind       What it is.
/// @param text       The query or the expression, or the query whose data source the tree's terms are of, or
///                   null.
/// @param tree       The expression tree, or null.
/// @param dataSource The data source whose fields the tree's terms are of, or null if the fields are given.
/// @param fields     The fields that the tree's terms are of, or null if they are those of the data source.
/// @param timeRange  The time range, or null.
/// @param queryRef   The query document whose query's data source the tree's terms are of, or null.
public record SavedQueryContent(DocRef doc,
                                String part,
                                Kind kind,
                                String text,
                                ExpressionOperator tree,
                                DocRef dataSource,
                                List<QueryField> fields,
                                TimeRange timeRange,
                                DocRef queryRef) {

    /// Makes the content of a query of StroomQL.
    ///
    /// @param doc   What it is saved in.
    /// @param part  Where it is in what it is saved in, or null.
    /// @param query The query.
    /// @return The content.
    public static SavedQueryContent query(final DocRef doc, final String part, final String query) {
        return new SavedQueryContent(Objects.requireNonNull(doc), part, Kind.QUERY, query, null, null, null, null,
                null);
    }

    /// Makes the content of an expression, as the column of a table has.
    ///
    /// @param doc        What it is saved in.
    /// @param part       Where it is in what it is saved in, or null.
    /// @param expression The expression.
    /// @return The content.
    public static SavedQueryContent expression(final DocRef doc, final String part, final String expression) {
        return expression(doc, part, expression, null);
    }

    /// Makes the content of an expression whose fields are those of a data source, as the column of a dashboard
    /// table whose query has a data source has. The checker compiles it with the types that the data source
    /// declares for its fields.
    ///
    /// @param doc        What it is saved in.
    /// @param part       Where it is in what it is saved in, or null.
    /// @param expression The expression.
    /// @param dataSource The data source, or null if it isn't known, when no field has a type.
    /// @return The content.
    public static SavedQueryContent expression(final DocRef doc,
                                               final String part,
                                               final String expression,
                                               final DocRef dataSource) {
        return new SavedQueryContent(Objects.requireNonNull(doc), part, Kind.EXPRESSION, expression, null,
                dataSource, null, null, null);
    }

    /// Makes the content of an expression tree whose terms are of the fields of a data source.
    ///
    /// @param doc        What it is saved in.
    /// @param part       Where it is in what it is saved in, or null.
    /// @param tree       The expression tree.
    /// @param dataSource The data source, or null if it isn't known, when no term can be told to be a date term.
    /// @return The content.
    public static SavedQueryContent tree(final DocRef doc,
                                         final String part,
                                         final ExpressionOperator tree,
                                         final DocRef dataSource) {
        return new SavedQueryContent(Objects.requireNonNull(doc), part, Kind.EXPRESSION_TREE, null, tree, dataSource,
                null, null, null);
    }

    /// Makes the content of an expression tree whose terms are of the fields of the data source of a query, as the
    /// selection handlers of an embedded query are. The checker works out the data source from the query.
    ///
    /// @param doc      What it is saved in.
    /// @param part     Where it is in what it is saved in, or null.
    /// @param tree     The expression tree.
    /// @param query    The query, or null if it is that of the query document.
    /// @param queryRef The query document whose query it is, or null if the query is given.
    /// @return The content.
    public static SavedQueryContent treeOfQuery(final DocRef doc,
                                                final String part,
                                                final ExpressionOperator tree,
                                                final String query,
                                                final DocRef queryRef) {
        return new SavedQueryContent(Objects.requireNonNull(doc), part, Kind.EXPRESSION_TREE, query, tree, null,
                null, null, queryRef);
    }

    /// Makes the content of an expression tree whose terms are of fields that are given.
    ///
    /// @param doc    What it is saved in.
    /// @param part   Where it is in what it is saved in, or null.
    /// @param tree   The expression tree.
    /// @param fields The fields.
    /// @return The content.
    public static SavedQueryContent tree(final DocRef doc,
                                         final String part,
                                         final ExpressionOperator tree,
                                         final List<QueryField> fields) {
        return new SavedQueryContent(Objects.requireNonNull(doc), part, Kind.EXPRESSION_TREE, null, tree, null,
                List.copyOf(fields), null, null);
    }

    /// Makes the content of a time range, whose ends are date terms.
    ///
    /// @param doc       What it is saved in.
    /// @param part      Where it is in what it is saved in, or null.
    /// @param timeRange The time range.
    /// @return The content.
    public static SavedQueryContent timeRange(final DocRef doc, final String part, final TimeRange timeRange) {
        return new SavedQueryContent(Objects.requireNonNull(doc), part, Kind.TIME_RANGE, null, null, null, null,
                timeRange, null);
    }

    /// Makes the content of something saved that couldn't be read, as its document is broken or was deleted while
    /// it was checked, so that it is listed and the rest are still checked.
    ///
    /// @param doc    What couldn't be read.
    /// @param reason Why.
    /// @return The content.
    public static SavedQueryContent unreadable(final DocRef doc, final String reason) {
        return new SavedQueryContent(Objects.requireNonNull(doc), null, Kind.UNREADABLE, reason, null, null, null,
                null, null);
    }

    /// Gives the parts of a saved query of StroomQL, as a query document, an analytic rule or a report saves one: the
    /// query, its time range, and the conditional formatting rules and selection filter of its table.
    ///
    /// @param doc             What it is saved in.
    /// @param prefix          Where it is in what it is saved in, in words, or null if it is the whole of it.
    /// @param query           The query, or null.
    /// @param timeRange       The time range, or null.
    /// @param columns         The columns of its table, or null.
    /// @param rules           The conditional formatting rules of its table, or null.
    /// @param selectionFilter The selection filter of its table, or null.
    /// @param consumer        Takes each part.
    public static void queryParts(final DocRef doc,
                                  final String prefix,
                                  final String query,
                                  final TimeRange timeRange,
                                  final List<Column> columns,
                                  final List<ConditionalFormattingRule> rules,
                                  final ExpressionOperator selectionFilter,
                                  final Consumer<SavedQueryContent> consumer) {
        if (query != null) {
            consumer.accept(query(doc, prefix, query));
        }
        if (timeRange != null) {
            consumer.accept(timeRange(doc, within(prefix, "time range"), timeRange));
        }
        formattingRules(doc, prefix, rules, columns, consumer);
        if (selectionFilter != null) {
            consumer.accept(tree(doc, within(prefix, "selection filter"), selectionFilter, columnFields(columns)));
        }
    }

    // A part within another, as `Query 'q', time range`.
    private static String within(final String prefix, final String part) {
        return prefix == null
                ? part
                : prefix + ", " + part;
    }

    /// Gives the expression tree of each conditional formatting rule of a table, whose terms are of its columns. A
    /// column with the Date Time format is taken as a date, as its rules' terms are of dates.
    ///
    /// @param doc      What the table is saved in.
    /// @param table    The table, in words, as `Table 'Events'`, or null if it is the only one.
    /// @param rules    The rules, or null.
    /// @param columns  The columns of the table, or null.
    /// @param consumer Takes the tree of each rule.
    public static void formattingRules(final DocRef doc,
                                       final String table,
                                       final List<ConditionalFormattingRule> rules,
                                       final List<Column> columns,
                                       final Consumer<SavedQueryContent> consumer) {
        if (rules == null || rules.isEmpty()) {
            return;
        }
        final List<QueryField> fields = columnFields(columns);
        int number = 1;
        for (final ConditionalFormattingRule rule : rules) {
            if (rule != null && rule.isEnabled() && rule.getExpression() != null) {
                consumer.accept(tree(doc, within(table, "conditional formatting rule " + number),
                        rule.getExpression(), fields));
            }
            number++;
        }
    }

    /// Gives the columns of a table as the fields that the terms of its conditional formatting rules and its
    /// selection filter are of. A column with the Date Time format is a date, and any other is text.
    ///
    /// @param columns The columns, or null.
    /// @return The fields.
    public static List<QueryField> columnFields(final List<Column> columns) {
        final List<QueryField> fields = new ArrayList<>();
        for (final Column column : columns == null
                ? List.<Column>of()
                : columns) {
            if (column != null && column.getName() != null) {
                final boolean date = column.getFormat() != null
                                     && Format.Type.DATE_TIME.equals(column.getFormat().getType());
                fields.add(date
                        ? QueryField.createDate(column.getName())
                        : QueryField.createText(column.getName()));
            }
        }
        return fields;
    }

    /// What a part of something saved is.
    public enum Kind {
        /// A query of StroomQL.
        QUERY,
        /// An expression, as the column of a table has.
        EXPRESSION,
        /// An expression tree, whose date terms are read by the grammar.
        EXPRESSION_TREE,
        /// A time range, whose ends are date terms.
        TIME_RANGE,
        /// Something saved that couldn't be read, so wasn't checked, with why as its text.
        UNREADABLE
    }
}
