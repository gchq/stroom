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

package stroom.ai.impl.tools.skills;

import stroom.ai.impl.tools.ToolTables;
import stroom.ai.impl.workspace.Findings;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.TableEngine;
import stroom.ai.impl.workspace.TableEngine.Format;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/// The findings of a `run_skill` run: each person's run's `skill-findings.csv` rows (the findings convention,
/// [Findings]), gathered into one `skill-findings.csv` once every person has run, and a `summary.csv` with a row per
/// person: how their run went, their findings, and the findings by indicator. A run that didn't reach everyone
/// (stopped, or at the time limit) writes no gathered file, so what it found is never read as the whole run's;
/// each person's own file is kept as their run wrote it.
final class SkillRunFindings {

    /// The summary's columns.
    static final List<String> SUMMARY_COLUMNS = List.of("person", "status", "findings", "by_indicator", "detail");
    /// The summary file's name.
    static final String SUMMARY_FILE = "summary.csv";

    private SkillRunFindings() {
        // Static only.
    }

    /// @param workspace The workspace.
    /// @param path      A findings file (already kept to the convention, as a `skill-findings.csv` is written).
    /// @param person    The person whose run wrote it, for a row that doesn't say.
    /// @param skill     The skill, for a row that doesn't say.
    /// @return Its rows, in the convention's column order.
    /// @throws Findings.NotKept if it doesn't keep to the convention.
    static List<List<String>> read(final SessionWorkspace workspace,
                                   final WorkspacePath path,
                                   final String person,
                                   final String skill) {
        final TableEngine.Result table = TableEngine.run(workspace.localFile(path), Format.forPath(path),
                new TableEngine.Query(List.of(), List.of(), List.of(), List.of(), false, false, List.of(), null));
        Findings.check(table.columns(), table.rows());
        final List<Integer> order = new ArrayList<>();
        for (final String column : Findings.COLUMNS) {
            order.add(index(table.columns(), column));
        }
        final List<List<String>> rows = new ArrayList<>();
        for (final List<String> row : table.rows()) {
            rows.add(inOrder(row, order, person, skill));
        }
        return rows;
    }

    /// @param rows   A person's findings, in the convention's column order.
    /// @param person The person.
    /// @param status How their run went.
    /// @param detail What the summary says of it, or null.
    /// @return Their summary row.
    static List<String> summaryRow(final List<List<String>> rows,
                                   final String person,
                                   final String status,
                                   final String detail) {
        final Map<String, Integer> byIndicator = new LinkedHashMap<>();
        for (final List<String> row : rows) {
            byIndicator.merge(NullSafe.string(row.getFirst()).strip(), 1, Integer::sum);
        }
        final List<String> counts = byIndicator.entrySet().stream()
                .map(entry -> entry.getKey() + " " + entry.getValue())
                .toList();
        return List.of(person, status, String.valueOf(rows.size()), String.join("; ", counts),
                NullSafe.string(detail).replaceAll("\\s+", " ").strip());
    }

    /// Writes the gathered findings, checked against the convention.
    ///
    /// @param workspace The workspace.
    /// @param path      Where, a `skill-findings.csv`.
    /// @param rows      Every person's findings, in the convention's column order.
    static void writeGathered(final SessionWorkspace workspace,
                              final WorkspacePath path,
                              final List<List<String>> rows) {
        Findings.check(Findings.COLUMNS, rows);
        ToolTables.write(workspace, path, Findings.COLUMNS, rows, null);
    }

    /// Writes the summary.
    ///
    /// @param workspace The workspace.
    /// @param path      Where.
    /// @param rows      A row per person ([#summaryRow]).
    static void writeSummary(final SessionWorkspace workspace,
                             final WorkspacePath path,
                             final List<List<String>> rows) {
        ToolTables.write(workspace, path, SUMMARY_COLUMNS, rows, null);
    }

    /// @param person A person.
    /// @return A folder name for their run's files: lower case letters, digits, `.`, `_` and `-` only.
    static String folderName(final String person) {
        final String name = NullSafe.string(person).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("^[-.]+|-+$", "");
        return name.isEmpty()
                ? "person"
                : name.substring(0, Math.min(name.length(), 60));
    }

    private static List<String> inOrder(final List<String> row,
                                        final List<Integer> order,
                                        final String person,
                                        final String skill) {
        final List<String> result = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            final int at = order.get(i);
            String value = at >= 0 && at < row.size()
                    ? NullSafe.string(row.get(at))
                    : "";
            if (value.isBlank() && "person".equals(Findings.COLUMNS.get(i))) {
                value = person;
            } else if (value.isBlank() && "skill".equals(Findings.COLUMNS.get(i))) {
                value = skill;
            }
            result.add(value);
        }
        return result;
    }

    private static int index(final List<String> columns, final String column) {
        for (int i = 0; i < columns.size(); i++) {
            if (column.equalsIgnoreCase(NullSafe.string(columns.get(i)).strip())) {
                return i;
            }
        }
        return -1;
    }
}
