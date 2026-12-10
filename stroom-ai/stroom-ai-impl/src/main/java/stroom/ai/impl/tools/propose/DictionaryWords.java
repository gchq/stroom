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

package stroom.ai.impl.tools.propose;

import stroom.ai.impl.downloads.DownloadConversion;
import stroom.ai.impl.downloads.DownloadNames;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.TableEngine;
import stroom.ai.impl.workspace.TableEngine.Format;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/// The words of a dictionary proposed from a column of a table in the chat's workspace, read in code so the model
/// never copies them: each value trimmed, blank ones and repeats dropped, the rest kept in the table's order. A value
/// holding a line break can't be one word of a dictionary (a word a line), so it is left out too. Each dropped value
/// is counted, so the result can say how many.
final class DictionaryWords {

    private DictionaryWords() {
        // Static only.
    }

    /// Reads a column's values as a dictionary's words.
    ///
    /// @param workspace The chat's workspace.
    /// @param path      The table: a .csv or .tsv file, or a file that is one Markdown table, in any area the
    ///                  agent may read.
    /// @param column    The column, as the table names it (in any case).
    /// @return The words, with what was dropped.
    /// @throws WorkspaceException if there is no such file, it isn't a table, or the table has no such column.
    static Words read(final SessionWorkspace workspace, final WorkspacePath path, final String column) {
        if (column == null || column.isBlank()) {
            throw new WorkspaceException("Give the column whose values are the words.");
        }
        if (workspace.find(path).isEmpty()) {
            throw new WorkspaceException("There is no file at " + path + ".");
        }
        final Path file = workspace.localFile(path);
        final String extension = DownloadNames.extensionOf(path.path());
        final boolean delimited = "csv".equals(extension) || "tsv".equals(extension);
        if (!delimited && !("md".equals(extension) && DownloadConversion.isOnlyOneMarkdownTable(file))) {
            throw new WorkspaceException(path + " is not a table (a .csv or .tsv file, or a .md file that is only "
                                         + "one Markdown table), so its words can't be read. Write the values to "
                                         + "a table first, e.g. with the table tool's out.");
        }
        final TableEngine.Result result = TableEngine.run(file, Format.forPath(path),
                new TableEngine.Query(List.of(column), List.of(), List.of(), List.of(), false, false, List.of(),
                        null));
        final List<String> values = new ArrayList<>(result.rows().size());
        for (final List<String> row : result.rows()) {
            values.add(row.isEmpty()
                    ? ""
                    : row.getFirst());
        }
        return clean(result.columns().getFirst(), values);
    }

    /// Cleans a column's values into a dictionary's words.
    ///
    /// @param column The column's name, as the table has it.
    /// @param values The values, in order.
    /// @return The words: trimmed, without blanks, repeats or values holding a line break, in order.
    static Words clean(final String column, final List<String> values) {
        final Set<String> words = new LinkedHashSet<>();
        int blank = 0;
        int duplicates = 0;
        int multiLine = 0;
        for (final String value : values) {
            final String word = value == null
                    ? ""
                    : value.strip();
            if (word.isEmpty()) {
                blank++;
            } else if (word.indexOf('\n') >= 0 || word.indexOf('\r') >= 0) {
                multiLine++;
            } else if (!words.add(word)) {
                duplicates++;
            }
        }
        return new Words(column, List.copyOf(words), values.size(), blank, duplicates, multiLine);
    }


    // --------------------------------------------------------------------------------


    /// A column's values as a dictionary's words.
    ///
    /// @param column     The column, as the table names it.
    /// @param words      The words, in the table's order.
    /// @param rows       How many rows the table has.
    /// @param blank      How many blank values were dropped.
    /// @param duplicates How many repeats of a word were dropped.
    /// @param multiLine  How many values holding a line break were dropped.
    record Words(String column, List<String> words, int rows, int blank, int duplicates, int multiLine) {

        /// @return The words as a Dictionary holds them: one a line.
        String text() {
            return String.join("\n", words) + "\n";
        }

        /// @return What was dropped, e.g. "2 blank values and 3 repeats dropped", or empty if nothing was.
        String dropped() {
            final List<String> parts = new ArrayList<>();
            if (blank > 0) {
                parts.add(blank + " blank value" + plural(blank));
            }
            if (duplicates > 0) {
                parts.add(duplicates + " repeat" + plural(duplicates));
            }
            if (multiLine > 0) {
                parts.add(multiLine + " value" + plural(multiLine) + " holding a line break");
            }
            return parts.isEmpty()
                    ? ""
                    : String.join(", ", parts) + " dropped";
        }

        /// @param count How many words to give.
        /// @return The first words, quoted and separated by commas, with "…" if there are more.
        String first(final int count) {
            final List<String> quoted = new ArrayList<>();
            for (final String word : words.subList(0, Math.min(count, words.size()))) {
                quoted.add("'" + word + "'");
            }
            return String.join(", ", quoted) + (words.size() > count
                    ? ", …"
                    : "");
        }

        private static String plural(final int count) {
            return count == 1
                    ? ""
                    : "s";
        }
    }
}
