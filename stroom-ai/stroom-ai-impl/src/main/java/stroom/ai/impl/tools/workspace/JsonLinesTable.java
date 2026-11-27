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

import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A JSON Lines file (`.jsonl`, `.ndjson`: an object a line, such as the timeline's `events.jsonl`) read as a table
/// for the `table` tool (decided by the user 2026-11-27): a row a line, its values flattened to columns by their
/// dotted paths; or, with `explode`, a row an object of an array at a path (`resources[*].grants[*]`), carrying the
/// line's own values (e.g. StreamId and EventId), the named ancestor fields (`with`, e.g. `resources[*].name`: the
/// name of the resource holding that grant) and the object's leaves. An array of values is joined in its cell; one
/// holding objects is its JSON. At most [#MAX_ROWS] rows are made, the rest said.
public final class JsonLinesTable {

    /// The most rows made.
    public static final int MAX_ROWS = 200_000;
    /// What joins an array's values in a cell.
    static final String VALUE_JOIN = " | ";
    // A path's step: a name, then [*] where it is an array.
    private static final Pattern STEP = Pattern.compile("([^.\\[\\]]+)(\\[\\*])?");

    private JsonLinesTable() {
        // Static only.
    }

    /// @param name A file's name.
    /// @return True if it is JSON Lines, by its extension.
    public static boolean isJsonLines(final String name) {
        final String lower = NullSafe.string(name).toLowerCase(Locale.ROOT);
        return lower.endsWith(".jsonl") || lower.endsWith(".ndjson");
    }

    /// Reads a JSON Lines file as a table.
    ///
    /// @param file    The file.
    /// @param explode The array path to make a row of each object of, or null for a row a line.
    /// @param with    The ancestor (or line) fields each exploded row carries, as paths.
    /// @param maxRows The most rows made.
    /// @return The table.
    /// @throws WorkspaceException if a path isn't one, or `with` is given without `explode`.
    public static Table read(final Path file, final String explode, final List<String> with, final int maxRows) {
        final List<Step> steps = NullSafe.isBlankString(explode)
                ? List.of()
                : parse(explode, "explode");
        final List<String> carried = NullSafe.list(with);
        if (steps.isEmpty() && !carried.isEmpty()) {
            throw new WorkspaceException("with names the fields an exploded row carries: give explode too.");
        }
        final List<List<Step>> withSteps = new ArrayList<>();
        for (final String path : carried) {
            withSteps.add(parse(path, "with"));
        }
        final List<Map<String, String>> rows = new ArrayList<>();
        final Set<String> columns = new LinkedHashSet<>();
        long lines = 0;
        long unreadable = 0;
        long without = 0;
        boolean cut = false;
        try (final BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String text;
            while ((text = reader.readLine()) != null) {
                if (text.isBlank()) {
                    continue;
                }
                if (rows.size() >= maxRows) {
                    cut = true;
                    break;
                }
                lines++;
                ToolDeadline.check();
                final Map<String, Object> line = object(text);
                if (line == null) {
                    unreadable++;
                } else if (steps.isEmpty()) {
                    final Map<String, String> row = new LinkedHashMap<>();
                    flatten("", line, row);
                    columns.addAll(row.keySet());
                    rows.add(row);
                } else {
                    final List<List<Object>> chains = new ArrayList<>();
                    walk(line, steps, 0, new ArrayList<>(), chains);
                    if (chains.isEmpty()) {
                        without++;
                    }
                    for (final List<Object> chain : chains) {
                        if (rows.size() >= maxRows) {
                            cut = true;
                            break;
                        }
                        final Map<String, String> row = row(line, chain, steps, carried, withSteps);
                        columns.addAll(row.keySet());
                        rows.add(row);
                    }
                    if (cut) {
                        break;
                    }
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        final List<String> header = List.copyOf(columns);
        final List<List<String>> table = new ArrayList<>(rows.size());
        for (final Map<String, String> row : rows) {
            final List<String> cells = new ArrayList<>(header.size());
            header.forEach(column -> cells.add(row.getOrDefault(column, "")));
            table.add(cells);
        }
        return new Table(header, table, lines, unreadable, without, cut, explode, maxRows);
    }

    /// Reads a path.
    ///
    /// @param path A path, e.g. `resources[*].grants[*]`.
    /// @param arg  The argument it was given in, for an error.
    /// @return Its steps.
    /// @throws WorkspaceException if it isn't a path of names.
    static List<Step> parse(final String path, final String arg) {
        final List<Step> steps = new ArrayList<>();
        final String text = NullSafe.string(path).strip();
        for (final String part : text.split("\\.", -1)) {
            final Matcher matcher = STEP.matcher(part);
            if (!matcher.matches()) {
                throw new WorkspaceException(arg + " '" + path + "' isn't a path: give names joined by '.', an "
                                             + "array as name[*], e.g. resources[*].grants[*].");
            }
            steps.add(new Step(matcher.group(1), matcher.group(2) != null));
        }
        return steps;
    }

    // A line's object, or null for one that isn't an object.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(final String text) {
        try {
            final Object value = JsonUtil.readValue(text, Object.class);
            return value instanceof final Map<?, ?> map
                    ? (Map<String, Object>) map
                    : null;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    // Each chain of values from the line along the steps: an array's items each (with [*] or without), the last the
    // row's object.
    private static void walk(final Object value,
                             final List<Step> steps,
                             final int depth,
                             final List<Object> chain,
                             final List<List<Object>> out) {
        if (depth == steps.size()) {
            out.add(List.copyOf(chain));
            return;
        }
        if (!(value instanceof final Map<?, ?> map)) {
            return;
        }
        final Object child = map.get(steps.get(depth).name());
        if (child == null) {
            return;
        }
        final List<?> items = child instanceof final List<?> list
                ? list
                : List.of(child);
        for (final Object item : items) {
            if (item == null) {
                continue;
            }
            chain.add(item);
            walk(item, steps, depth + 1, chain, out);
            chain.removeLast();
        }
    }

    // A row of an exploded object: the line's own values, the ancestor fields named, then the object's leaves.
    private static Map<String, String> row(final Map<String, Object> line,
                                           final List<Object> chain,
                                           final List<Step> steps,
                                           final List<String> carried,
                                           final List<List<Step>> withSteps) {
        final Map<String, String> row = new LinkedHashMap<>();
        line.forEach((key, value) -> {
            if (!(value instanceof Map<?, ?>) && !(value instanceof List<?>)) {
                row.put(key, cell(value));
            }
        });
        for (int i = 0; i < carried.size(); i++) {
            final List<Step> path = withSteps.get(i);
            int shared = 0;
            while (shared < path.size() && shared < steps.size()
                   && path.get(shared).name().equals(steps.get(shared).name())) {
                shared++;
            }
            final Object base = shared == 0
                    ? line
                    : chain.get(shared - 1);
            final List<Object> found = new ArrayList<>();
            gather(base, path.subList(shared, path.size()), found);
            row.put(carried.get(i), String.join(VALUE_JOIN, found.stream().map(JsonLinesTable::cell).toList()));
        }
        final Object last = chain.getLast();
        final Map<String, String> leaves = new LinkedHashMap<>();
        if (last instanceof final Map<?, ?> map) {
            flatten("", map, leaves);
        } else {
            leaves.put("value", cell(last));
        }
        final String prefix = steps.getLast().name() + ".";
        leaves.forEach((name, value) -> row.put(row.containsKey(name)
                ? prefix + name
                : name, value));
        return row;
    }

    // The values at a path from a value: an array's items each.
    private static void gather(final Object value, final List<Step> path, final List<Object> out) {
        if (value instanceof final List<?> list) {
            list.forEach(item -> gather(item, path, out));
            return;
        }
        if (path.isEmpty()) {
            if (value != null) {
                out.add(value);
            }
            return;
        }
        if (value instanceof final Map<?, ?> map) {
            gather(map.get(path.getFirst().name()), path.subList(1, path.size()), out);
        }
    }

    // An object's leaves by their dotted paths: an array of values joined, one holding objects as its JSON.
    private static void flatten(final String prefix, final Map<?, ?> map, final Map<String, String> out) {
        map.forEach((key, value) -> {
            final String name = prefix.isEmpty()
                    ? String.valueOf(key)
                    : prefix + "." + key;
            if (value instanceof final Map<?, ?> child) {
                flatten(name, child, out);
            } else {
                out.put(name, cell(value));
            }
        });
    }

    private static String cell(final Object value) {
        if (value == null) {
            return "";
        } else if (value instanceof final List<?> list) {
            if (list.stream().anyMatch(item -> item instanceof Map<?, ?> || item instanceof List<?>)) {
                return JsonUtil.writeValueAsString(list, false);
            }
            return String.join(VALUE_JOIN, list.stream().map(JsonLinesTable::cell).toList());
        } else if (value instanceof Map<?, ?>) {
            return JsonUtil.writeValueAsString(value, false);
        } else if (value instanceof final Double number && number == Math.rint(number) && !number.isInfinite()) {
            return String.valueOf(number.longValue());
        }
        return String.valueOf(value);
    }


    // --------------------------------------------------------------------------------


    /// A step of a path.
    ///
    /// @param name  The field's name.
    /// @param array True if written as an array (`name[*]`); an array is walked item by item either way.
    record Step(String name, boolean array) {

    }


    // --------------------------------------------------------------------------------


    /// A JSON Lines file as a table.
    ///
    /// @param columns    The columns, in the order first met.
    /// @param rows       The rows, a cell a column.
    /// @param lines      The lines read.
    /// @param unreadable The lines that weren't a JSON object.
    /// @param without    The lines with nothing at the explode path.
    /// @param cut        True if more rows would have been made than the cap.
    /// @param explode    The explode path, or null.
    /// @param maxRows    The cap.
    public record Table(List<String> columns,
                        List<List<String>> rows,
                        long lines,
                        long unreadable,
                        long without,
                        boolean cut,
                        String explode,
                        int maxRows) {

        /// @return What a result says of how the rows were made.
        public String said() {
            final StringBuilder sb = new StringBuilder("Read ").append(lines).append(" JSON line(s) as ")
                    .append(rows.size()).append(" row(s)");
            if (NullSafe.isNonBlankString(explode)) {
                sb.append(", a row an object at ").append(explode);
                if (without > 0) {
                    sb.append(" (").append(without).append(" line(s) had none)");
                }
            }
            sb.append('.');
            if (unreadable > 0) {
                sb.append(' ').append(unreadable).append(" line(s) weren't a JSON object, so made no row.");
            }
            if (cut) {
                sb.append(" Only the first ").append(maxRows).append(" rows were made: filter the lines first, or "
                                                                     + "explode less.");
            }
            return sb.toString();
        }
    }
}
