/*
 * Copyright 2024 Crown Copyright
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

package stroom.query.common.v2;

import stroom.query.api.Column;
import stroom.query.api.ColumnFilter;
import stroom.query.api.ColumnValueSelection;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.Token;
import stroom.query.api.token.TokenException;
import stroom.query.api.token.TokenType;
import stroom.query.language.filter.FilterReader;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.Values;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;

/// The filters of the columns of a table: the box below a column's heading, and the ticks of its values, as
/// `types-and-comparisons.md` gives them. A row is shown only if every filter matches it.
public final class RowValueFilter {

    private RowValueFilter() {
    }

    /// Whether a table can show any rows, which it can't if a column shows only the values that are ticked and none
    /// are.
    ///
    /// @param columns The columns of the table.
    /// @return False if a column's ticks hide every row.
    public static boolean matches(final List<Column> columns) {
        return columns
                .stream()
                .map(Column::getColumnValueSelection)
                .filter(selection -> selection != null && !selection.isInvert())
                .noneMatch(selection -> !selection.isNoValue() && NullSafe.isEmptyCollection(selection.getValues()));
    }

    /// Builds the test of the filters of the columns of a table.
    ///
    /// @param columns                    The columns of the table, as the rows have their values.
    /// @param dateTimeSettings           The time zone of the table and the time that `now()` is.
    /// @param expressionPredicateFactory Works out what a column filter has no match type for.
    /// @return The test, or empty if no column has a filter.
    /// @throws TokenException At the first mistake in the filter of a column.
    public static Optional<Predicate<Values>> create(final List<Column> columns,
                                                     final DateTimeSettings dateTimeSettings,
                                                     final ExpressionPredicateFactory expressionPredicateFactory) {
        return create(columns, dateTimeSettings, expressionPredicateFactory, null);
    }

    /// Builds the test of the filters of the columns of a table, where a column whose filter has a mistake is told
    /// of and leaves no row shown.
    ///
    /// @param columns                    The columns of the table, as the rows have their values.
    /// @param dateTimeSettings           The time zone of the table and the time that `now()` is.
    /// @param expressionPredicateFactory Works out what a column filter has no match type for.
    /// @param mistakes                   Is told of the id of each column whose filter has a mistake, and the
    ///                                   mistake, or null to throw it.
    /// @return The test, or empty if no column has a filter.
    /// @throws TokenException At the first mistake in the filter of a column, if mistakes is null.
    public static Optional<Predicate<Values>> create(final List<Column> columns,
                                                     final DateTimeSettings dateTimeSettings,
                                                     final ExpressionPredicateFactory expressionPredicateFactory,
                                                     final BiConsumer<String, TokenException> mistakes) {
        final List<Predicate<Values>> filters = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            final Column column = columns.get(i);
            final ColumnFilter columnFilter = column.getColumnFilter();
            if (columnFilter != null && columnFilter.isEnabled()) {
                try {
                    box(column, columnFilter.getFilter(), columns, dateTimeSettings, expressionPredicateFactory)
                            .ifPresent(filters::add);
                } catch (final TokenException e) {
                    if (mistakes == null) {
                        throw e;
                    }
                    mistakes.accept(column.getId(), e);
                    filters.add(values -> false);
                }
            }

            final ColumnValueSelection selection = column.getColumnValueSelection();
            if (selection != null && selection.isEnabled()) {
                filters.add(ticks(i, selection, ColumnConditions.shownText(column, dateTimeSettings)));
            }
        }
        if (filters.isEmpty()) {
            return Optional.empty();
        } else if (filters.size() == 1) {
            return Optional.of(filters.getFirst());
        }
        return Optional.of(values -> {
            for (final Predicate<Values> filter : filters) {
                if (!filter.test(values)) {
                    return false;
                }
            }
            return true;
        });
    }

    // The box, whose terms are read as text and then by the column's format, so a person can type what they see.
    private static Optional<Predicate<Values>> box(final Column column,
                                                   final String text,
                                                   final List<Column> columns,
                                                   final DateTimeSettings dateTimeSettings,
                                                   final ExpressionPredicateFactory expressionPredicateFactory) {
        final Optional<ExpressionOperator> expression = FilterReader.readColumnFilter(
                text, QueryField.createUiText(column.getId()));
        if (expression.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(ColumnConditions.createColumnFilter(
                    expression.get(), columns, dateTimeSettings, expressionPredicateFactory));
        } catch (final IllegalArgumentException e) {
            // A mistake that is found when the terms are worked out is of the whole filter.
            final char[] chars = text.toCharArray();
            throw new TokenException(
                    new Token(TokenType.UNKNOWN, chars, 0, Math.max(0, chars.length - 1)), e.getMessage());
        }
    }

    // The ticks, which match the text that the column shows of a value exactly, or, as ticks saved before 8.0 did,
    // the text of the value with no format. A tick of no value matches a row that has none.
    private static Predicate<Values> ticks(final int index,
                                           final ColumnValueSelection selection,
                                           final Function<Val, String> shownText) {
        final Set<String> ticked = NullSafe.set(selection.getValues());
        final boolean invert = selection.isInvert();
        // A row shows where any value of it is ticked, each value of a list having a tick of its own.
        return values -> {
            for (final Val value : ColumnConditions.tickValuesOf(values.getValue(index))) {
                final String shown = shownText.apply(value);
                final boolean selected = shown == null
                        ? selection.isNoValue()
                        : ticked.contains(shown) || ticked.contains(value.toString());
                if (selected != invert) {
                    return true;
                }
            }
            return false;
        };
    }
}
