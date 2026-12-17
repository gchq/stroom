/*
 * Copyright 2021 Crown Copyright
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
import stroom.query.api.DateTimeSettings;
import stroom.query.language.functions.SortOrder;
import stroom.query.language.functions.Val;

import java.time.ZoneId;
import java.util.Comparator;
import java.util.Objects;
import java.util.function.Function;

/// Makes the comparator that a sort of a column puts its values in order with.
public class ComparatorFactory {

    private ComparatorFactory() {
    }

    /// Makes the comparator of a column's sort: each value is read as the column's format reads it, as its filters
    /// do, and then put in [SortOrder], where nulls, and values that the format can't read, are first and errors
    /// last. Text is put in order with case as it is if the column's sort says so, and otherwise ignoring it, as
    /// sorts saved before a sort could say always have.
    ///
    /// @param column           The column.
    /// @param dateTimeSettings The time zone of the table, or null for UTC.
    /// @return The comparator, ascending.
    public static Comparator<Val> create(final Column column, final DateTimeSettings dateTimeSettings) {
        final ColumnSort columnSort = createColumnSort(column, dateTimeSettings);
        return (a, b) -> columnSort.order().compare(
                columnSort.sortValue().apply(a),
                columnSort.sortValue().apply(b));
    }

    /// Makes the parts of a column's sort, as [#create(Column, DateTimeSettings)] puts them together, so that a
    /// sort of many rows can read each value once rather than at each comparison.
    ///
    /// @param column           The column.
    /// @param dateTimeSettings The time zone of the table, or null for UTC.
    /// @return What a sort reads of each value, and the order of what it reads, ascending.
    public static ColumnSort createColumnSort(final Column column, final DateTimeSettings dateTimeSettings) {
        Objects.requireNonNull(column);
        final Function<Val, Val> sortValue = ColumnConditions.sortValue(column, dateTimeSettings);
        final ZoneId zone = ColumnConditions.sortZone(dateTimeSettings);
        final boolean caseSensitive = column.getSort() != null && column.getSort().isCaseSensitive();
        return new ColumnSort(sortValue, SortOrder.of(() -> zone, caseSensitive));
    }

    /// The parts of a column's sort.
    ///
    /// @param sortValue Reads a value of the column as the sort compares it.
    /// @param order     Puts what is read in order, ascending.
    public record ColumnSort(Function<Val, Val> sortValue, Comparator<Val> order) {

    }
}
