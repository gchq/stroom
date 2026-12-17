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
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.stream.Collectors;

public class ColumnMap {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ColumnMap.class);

    private final Map<Column, Column> newColumnToOriginalColumnMap;
    // Create inverse map.
    private final Map<Column, Column> originalColumnToNewColumnMap;

    public ColumnMap(final List<Column> originalColumns,
                     final List<Column> newColumns) {
        // Map new columns to original columns as close as we can.
        final Map<Column, Column> newColumnToOriginalColumnMap = new HashMap<>();
        List<Column> remaining = newColumns;

        // Try equality.
        if (!remaining.isEmpty()) {
            final List<Column> list = remaining;
            remaining = new ArrayList<>();
            for (final Column newColumn : list) {
                final Column originalColumn = findExactEquals(originalColumns, newColumn);
                if (originalColumn != null) {
                    newColumnToOriginalColumnMap.putIfAbsent(newColumn, originalColumn);
                } else {
                    remaining.add(newColumn);
                }
            }
        }
        // Try id.
        if (!remaining.isEmpty()) {
            final List<Column> list = remaining;
            remaining = new ArrayList<>();
            for (final Column newColumn : list) {
                final Column originalColumn = findIdEquals(originalColumns, newColumn);
                if (originalColumn != null) {
                    newColumnToOriginalColumnMap.putIfAbsent(newColumn, originalColumn);
                } else {
                    remaining.add(newColumn);
                }
            }
        }
        // Try expression.
        if (!remaining.isEmpty()) {
            final List<Column> list = remaining;
            remaining = new ArrayList<>();
            for (final Column newColumn : list) {
                final Column originalColumn = findExpressionEquals(originalColumns, newColumn);
                if (originalColumn != null) {
                    newColumnToOriginalColumnMap.putIfAbsent(newColumn, originalColumn);
                } else {
                    remaining.add(newColumn);
                }
            }
        }

        // Validate mappings.
        // Check that the request doesn't contain any new structural data columns that are not present in the stored
        // data.
        for (final Column column : newColumns) {
            final Column originalColumn = newColumnToOriginalColumnMap.get(column);
            LOGGER.debug(() -> "Column mapping " + column + " -> " + originalColumn);

            // See if this is an important column for data structure.
            if (isStructuralDataColumn(column)) {
                // Important column for data structure.
                // Check it exists in the requested column set.
                if (originalColumn == null) {
                    throw new RuntimeException("Grouped column '" +
                                               column.getName() +
                                               "' missing from original query.\n" +
                                               "Please revert change or run a new query.");
                }
            }
        }

        this.newColumnToOriginalColumnMap = newColumnToOriginalColumnMap;
        originalColumnToNewColumnMap = newColumnToOriginalColumnMap
                .entrySet()
                .stream()
                .collect(Collectors.toMap(Entry::getValue, Entry::getKey, (map1, map2) -> map1));

        // Check that the request contains all of the same columns that affect the data structure of the stored data.
        for (final Column originalColumn : originalColumns) {
            // See if this is an important column for data structure.
            if (isStructuralDataColumn(originalColumn)) {
                // Important column for data structure.
                // Check it exists in the requested column set.
                final Column newColumn = originalColumnToNewColumnMap.get(originalColumn);
                if (newColumn == null) {
                    throw new RuntimeException("Grouped column '" +
                                               originalColumn.getName() +
                                               "' missing from request.\n" +
                                               "Please revert change or run a new query.");
                }
            }
        }
    }

    private Column findExactEquals(final List<Column> originalColumns,
                                   final Column newColumn) {
        for (final Column originalColumn : originalColumns) {
            if (Objects.equals(newColumn, originalColumn)) {
                return originalColumn;
            }
        }
        return null;
    }

    private Column findIdEquals(final List<Column> originalColumns,
                                final Column newColumn) {
        for (final Column originalColumn : originalColumns) {
            if (Objects.equals(newColumn.getId(), originalColumn.getId()) &&
                Objects.equals(newColumn.getExpression(), originalColumn.getExpression()) &&
                Objects.equals(newColumn.getFilter(), originalColumn.getFilter()) &&
                Objects.equals(newColumn.getGroup(), originalColumn.getGroup())) {
                return originalColumn;
            }
        }
        return null;
    }

    private Column findExpressionEquals(final List<Column> originalColumns,
                                        final Column newColumn) {
        for (final Column originalColumn : originalColumns) {
            if (Objects.equals(newColumn.getExpression(), originalColumn.getExpression()) &&
                Objects.equals(newColumn.getFilter(), originalColumn.getFilter()) &&
                Objects.equals(newColumn.getGroup(), originalColumn.getGroup())) {
                return originalColumn;
            }
        }
        return null;
    }

    /**
     * A column affects the structure of the stored data by either filtering the incoming data with include/exclude
     * rules or by grouping the data.
     *
     * @param column The column to test to see if it is structural.
     * @return True if the column is structural, false otherwise.
     */
    private boolean isStructuralDataColumn(final Column column) {
        return hasFilter(column) || (column.getGroup() != null && column.getGroup() >= 0);
    }

    /**
     * Test to see if a column has a pre-storage value filter
     *
     * @param column The column to test.
     * @return True if a filter exists, false otherwise.
     */
    private boolean hasFilter(final Column column) {
        return column.getFilter() != null && (
                (column.getFilter().getIncludes() != null &&
                 !column.getFilter().getIncludes().isBlank()) ||
                (column.getFilter().getExcludes() != null &&
                 !column.getFilter().getExcludes().isBlank()) ||
                (column.getFilter().getIncludeDictionaries() != null &&
                 !column.getFilter().getIncludeDictionaries().isEmpty()) ||
                (column.getFilter().getExcludeDictionaries() != null &&
                 !column.getFilter().getExcludeDictionaries().isEmpty())
            );
    }

    public Column getNewColumnFromOriginalColumn(final Column originalColumn) {
        return originalColumnToNewColumnMap.get(originalColumn);
    }

    /// Gets the stored column that a column asked for is read from.
    ///
    /// @param newColumn A column asked for.
    /// @return The stored column it is read from, or null if it matches none.
    public Column getOriginalColumnFromNewColumn(final Column newColumn) {
        return newColumnToOriginalColumnMap.get(newColumn);
    }
}
