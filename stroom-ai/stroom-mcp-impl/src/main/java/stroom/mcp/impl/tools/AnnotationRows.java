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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.workspace.TableTool;
import stroom.ai.impl.workspace.Findings;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.TableEngine;
import stroom.ai.impl.workspace.TableEngine.Format;
import stroom.ai.impl.workspace.TableEngine.Query;
import stroom.ai.impl.workspace.TableEngine.Result;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.annotation.shared.AnnotationTable;
import stroom.annotation.shared.EventId;
import stroom.index.shared.IndexConstants;
import stroom.query.api.SpecialColumns;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The rows of a table in the chat's workspace (a query's or search's results, a `current_results` snapshot, a
/// timeline's CSVs, a skill's `skill-findings.csv`) picked for an annotation's table entry, as `table` picks them
/// (`where`, `select`, `limit`), with the events they give to link.
///
/// The columns keep the table's own names, never renamed, in the order picked. Each row's events are read from the
/// whole row, whatever columns are picked, as a dashboard's "add to annotation" reads them: its `StreamId` and
/// `EventId` columns (or Stroom's reserved ones), an `EventIdList`, or a findings row's `evidence`. Its times (ISO
/// 8601, with their zone) are stored as the user sees them ([AnnotationTimes]).
final class AnnotationRows {

    /// The most rows a table entry holds.
    static final int MAX_ROWS = 500;
    /// The most columns a table entry holds.
    static final int MAX_COLUMNS = 50;
    /// The most events linked in a call.
    static final int MAX_EVENTS = 1_000;

    private AnnotationRows() {
        // Static only.
    }

    /// Picks the rows.
    ///
    /// @param workspace The chat's workspace.
    /// @param path      The table.
    /// @param where     The conditions every row meets, as `table` takes them, or null.
    /// @param select    The columns, in order, or empty for every one.
    /// @param limit     The most rows, or null.
    /// @param times     How the user sees times.
    /// @return The rows picked.
    /// @throws ToolRefusal for a table that can't be read, or a column it hasn't.
    static Picked pick(final SessionWorkspace workspace,
                       final WorkspacePath path,
                       final Object where,
                       final List<String> select,
                       final Integer limit,
                       final AnnotationTimes times) {
        final int most = limit == null || limit <= 0
                ? MAX_ROWS
                : Math.min(limit, MAX_ROWS);
        final Map<String, Object> args = new LinkedHashMap<>();
        if (where != null) {
            args.put("where", where);
        }
        args.put("limit", most);
        final Result result;
        try {
            final Query query = TableTool.query(args, List::of);
            result = TableEngine.run(workspace.localFile(path), Format.forPath(path), query);
        } catch (final WorkspaceException e) {
            throw new ToolRefusal("The rows of " + path + " can't be picked: " + e.getMessage());
        }
        final List<Integer> picked = columns(result.columns(), select, path);
        final int columnsCut = Math.max(0, picked.size() - MAX_COLUMNS);
        final List<Integer> kept = picked.subList(0, Math.min(picked.size(), MAX_COLUMNS));
        final List<String> names = kept.stream().map(result.columns()::get).toList();
        final List<List<String>> rows = new ArrayList<>();
        final Set<EventId> events = new LinkedHashSet<>();
        int withoutEvents = 0;
        for (final List<String> row : result.rows()) {
            final List<EventId> given = events(result.columns(), row);
            if (given.isEmpty()) {
                withoutEvents++;
            }
            events.addAll(given);
            rows.add(kept.stream().map(index -> times.cell(cell(row, index))).toList());
        }
        final List<EventId> linked = new ArrayList<>(events);
        final int eventsCut = Math.max(0, linked.size() - MAX_EVENTS);
        return new Picked(path.toString(), names, rows, result.rowsMatched(),
                (int) Math.max(0, result.rowsMatched() - rows.size()), columnsCut,
                List.copyOf(linked.subList(0, Math.min(linked.size(), MAX_EVENTS))), withoutEvents, eventsCut,
                hasEventColumns(result.columns()));
    }

    // The indexes of the columns picked, in order: each named one (the table's own name, matched in any case), or
    // every one.
    private static List<Integer> columns(final List<String> columns, final List<String> select,
                                         final WorkspacePath path) {
        final List<Integer> picked = new ArrayList<>();
        if (NullSafe.isEmptyCollection(select)) {
            for (int i = 0; i < columns.size(); i++) {
                picked.add(i);
            }
            return picked;
        }
        for (final String name : select) {
            final int index = index(columns, name);
            if (index < 0) {
                throw new ToolRefusal(path + " has no column '" + name + "'; its columns are "
                                      + String.join(", ", columns) + ".");
            }
            if (!picked.contains(index)) {
                picked.add(index);
            }
        }
        return picked;
    }

    /// @param columns A table's columns.
    /// @param row     One of its rows.
    /// @return The events it gives, in order.
    static List<EventId> events(final List<String> columns, final List<String> row) {
        final List<EventId> events = new ArrayList<>();
        final Long streamId = number(cell(row, index(columns, IndexConstants.STREAM_ID,
                SpecialColumns.RESERVED_STREAM_ID)));
        final Long eventId = number(cell(row, index(columns, IndexConstants.EVENT_ID,
                SpecialColumns.RESERVED_EVENT_ID)));
        if (streamId != null && eventId != null) {
            events.add(new EventId(streamId, eventId));
        }
        final String list = cell(row, index(columns, "EventIdList"));
        if (list != null) {
            EventId.parseList(list, events);
        }
        final String evidence = cell(row, index(columns, Findings.EVIDENCE));
        if (evidence != null) {
            Findings.events(evidence).stream()
                    .map(EventId::parse)
                    .filter(event -> event != null && !events.contains(event))
                    .forEach(events::add);
        }
        return events;
    }

    // True if the table has columns that give events.
    private static boolean hasEventColumns(final List<String> columns) {
        return (index(columns, IndexConstants.STREAM_ID, SpecialColumns.RESERVED_STREAM_ID) >= 0
                && index(columns, IndexConstants.EVENT_ID, SpecialColumns.RESERVED_EVENT_ID) >= 0)
               || index(columns, "EventIdList") >= 0
               || index(columns, Findings.EVIDENCE) >= 0;
    }

    private static int index(final List<String> columns, final String... names) {
        for (final String name : names) {
            for (int i = 0; i < columns.size(); i++) {
                if (NullSafe.string(columns.get(i)).strip().equalsIgnoreCase(NullSafe.string(name).strip())) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String cell(final List<String> row, final int index) {
        return index < 0 || index >= row.size()
                ? null
                : row.get(index);
    }

    private static Long number(final String cell) {
        try {
            return cell == null || cell.isBlank()
                    ? null
                    : Long.parseLong(cell.strip());
        } catch (final NumberFormatException e) {
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// The rows picked.
    ///
    /// @param path            The table they are from.
    /// @param columns         The columns picked, as the table names them, in order.
    /// @param rows            The rows, a cell per column, times as the user sees them.
    /// @param matched         How many of the table's rows met the conditions.
    /// @param rowsCut         How many of those aren't in the entry (past the limit or [#MAX_ROWS]).
    /// @param columnsCut      How many columns picked aren't in the entry (past [#MAX_COLUMNS]).
    /// @param events          The events the rows give, each once, in order, at most [#MAX_EVENTS].
    /// @param withoutEvents   How many rows give no event.
    /// @param eventsCut       How many events past [#MAX_EVENTS] aren't linked.
    /// @param hasEventColumns True if the table has columns that give events.
    record Picked(String path,
                  List<String> columns,
                  List<List<String>> rows,
                  long matched,
                  int rowsCut,
                  int columnsCut,
                  List<EventId> events,
                  int withoutEvents,
                  int eventsCut,
                  boolean hasEventColumns) {

        /// @return The rows as Stroom's table entry holds them.
        AnnotationTable table() {
            return new AnnotationTable(columns, rows);
        }
    }
}
