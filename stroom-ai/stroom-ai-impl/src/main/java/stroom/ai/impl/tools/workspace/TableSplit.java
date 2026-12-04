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

package stroom.ai.impl.tools.workspace;

import stroom.ai.impl.workspace.WorkspaceException;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;

/// `table`'s split step (decided by the user 2026-11-27): a row a value of a column holding several values
/// ([JoinedValues], as the activity timeline writes a multi-valued field), each value unescaped, the row's other
/// cells kept; a row whose cell is empty makes none. Where the table has the column's `<column>_count` (as the
/// timeline's `events.csv` does), a row whose values don't number its count is said.
final class TableSplit {

    /// The suffix of a column counting another's values.
    static final String COUNT_SUFFIX = "_count";

    private TableSplit() {
        // Static only.
    }

    /// Splits a table's rows a value of a column.
    ///
    /// @param columns The table's columns.
    /// @param rows    Its rows.
    /// @param column  The column to split.
    /// @param into    The column the values go in: a new column, after the split one, or null (or the column's own
    ///                name) for the column itself.
    /// @param maxRows The most rows to make.
    /// @return The split table, and what was done.
    /// @throws WorkspaceException if the table has no such column, or into names another column it has.
    static Split split(final List<String> columns,
                       final List<List<String>> rows,
                       final String column,
                       final String into,
                       final int maxRows) {
        final int at = columns.indexOf(column);
        if (at < 0) {
            throw new WorkspaceException("split.column '" + column + "' isn't a column of the table; its columns "
                                         + "are " + String.join(", ", columns) + ".");
        }
        final boolean inPlace = NullSafe.isBlankString(into) || into.equals(column);
        if (!inPlace && columns.contains(into)) {
            throw new WorkspaceException("split.into '" + into + "' is a column of the table already: name a new "
                                         + "column, or leave it out to split " + column + " in place.");
        }
        final List<String> outColumns = new ArrayList<>(columns);
        if (!inPlace) {
            outColumns.add(at + 1, into);
        }
        final int countAt = columns.indexOf(column + COUNT_SUFFIX);
        final List<List<String>> out = new ArrayList<>();
        int none = 0;
        int miscounted = 0;
        boolean cut = false;
        for (final List<String> row : rows) {
            final String cell = at < row.size()
                    ? row.get(at)
                    : "";
            final List<String> values = JoinedValues.split(cell);
            if (countAt >= 0 && countAt < row.size() && !String.valueOf(values.size()).equals(row.get(countAt))) {
                miscounted++;
            }
            if (values.isEmpty()) {
                none++;
                continue;
            }
            for (final String value : values) {
                if (out.size() >= maxRows) {
                    cut = true;
                    break;
                }
                final List<String> made = new ArrayList<>(row);
                while (made.size() < columns.size()) {
                    made.add("");
                }
                if (inPlace) {
                    made.set(at, value);
                } else {
                    made.add(at + 1, value);
                }
                out.add(made);
            }
            if (cut) {
                break;
            }
        }
        final StringBuilder said = new StringBuilder("Split ").append(column).append(" a row a value: ")
                .append(rows.size()).append(" row(s) made ").append(out.size()).append(" row(s)");
        if (none > 0) {
            said.append(" (").append(none).append(" had none, so made no row)");
        }
        said.append('.');
        if (cut) {
            said.append(" Only the first ").append(maxRows).append(" rows were made: narrow the table first.");
        }
        if (miscounted > 0) {
            said.append(' ').append(miscounted).append(" row(s) held a number of values other than their ")
                    .append(column).append(COUNT_SUFFIX).append(", so ").append(column).append(" may not be "
                                                                                      + "joined as split reads it "
                                                                                      + "(values joined with ', ', "
                                                                                      + "a comma in one written \\,).");
        }
        return new Split(outColumns, out, said.toString(), cut);
    }


    // --------------------------------------------------------------------------------


    /// A split table.
    ///
    /// @param columns Its columns.
    /// @param rows    Its rows.
    /// @param said    What was done.
    /// @param cut     True if the rows were capped.
    record Split(List<String> columns, List<List<String>> rows, String said, boolean cut) {

    }
}
