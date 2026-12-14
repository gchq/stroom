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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.ToolTables;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.TableEngine;
import stroom.ai.impl.workspace.TableEngine.Format;
import stroom.ai.impl.workspace.TableEngine.Query;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.shared.NullSafe;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/// A timeline's chart redrawn for some of its themes or tasks (`themes`, `tasks`), from the tables its last run
/// saved in the timeline's folder, with no new scan and no model calls (chat 200, 2026-11-29: "make that software
/// development" was answered with gantt_chart over themes.csv, which lost the levels, the week rows, the series'
/// colours and the events' links).
///
/// The saved tables are reused only where they are of the same run the call asks for: the folder's
/// `timeline.json` ([TimelineSnapshot]) names the same entity, the call's period (where it gives one; else the
/// run's) starts and ends at the same instants as the run's, the call's sources (where it names any) are the run's
/// by name, the run found the themes, and its `levels.csv` has rows. Anything else is refused, saying which.
///
/// The themes or tasks are matched by id or label: exactly, else ignoring case, else refused listing those there
/// are. The levels table keeps the rows of the themes chosen (every level) and of the tasks chosen with all below
/// them and the theme pieces they are in (so the chart still opens at the themes); the spans table keeps the spans
/// of the themes and tasks chosen. Both are written beside the run's, so a bar's events are still listed from its
/// `events.csv`.
final class TimelineRedraw {

    /// The argument naming the themes to redraw the chart for.
    static final String THEMES_ARG = "themes";
    /// The argument naming the tasks to redraw the chart for.
    static final String TASKS_ARG = "tasks";
    /// The start of a redrawn levels table's name.
    static final String LEVELS_PREFIX = "levels-only-";
    /// The start of a redrawn spans table's name.
    static final String SPANS_PREFIX = "spans-only-";
    // The most themes or tasks a refusal lists.
    private static final int LISTED = 30;
    // The longest name made of the ids chosen before a hash stands for them.
    private static final int MAX_KEY_CHARS = 40;
    private static final String THEME_LEVEL = String.valueOf(ThematicSpans.THEMES);
    private static final String TASK_LEVEL = String.valueOf(ThematicSpans.MERGED);

    private TimelineRedraw() {
        // Static only.
    }

    /// @param args The call's arguments.
    /// @return The themes and tasks it names to redraw the chart for (each a JSON array, or one string).
    static Asked asked(final Map<?, ?> args) {
        return new Asked(strings(args.get(THEMES_ARG)), strings(args.get(TASKS_ARG)));
    }

    /// Checks the folder's saved run is the one the call asks for.
    ///
    /// @param snapshot The folder's `timeline.json`, or empty if it has none.
    /// @param entity   The call's entity.
    /// @param fromMs   The call's period's start, or null where it gives none.
    /// @param toMs     The call's period's end, or null where it gives none.
    /// @param sources  The call's sources by name; empty where it names none.
    /// @return The snapshot, where it is.
    /// @throws WorkspaceException saying why its tables can't be reused, if it isn't.
    static TimelineSnapshot sameRun(final Optional<TimelineSnapshot> snapshot,
                                    final String entity,
                                    final Long fromMs,
                                    final Long toMs,
                                    final List<String> sources) {
        final String again = " Build it first: call activity_timeline without " + THEMES_ARG + " or " + TASKS_ARG
                             + " (with characterise), then redraw.";
        final TimelineSnapshot saved = snapshot.orElseThrow(() -> new WorkspaceException("No timeline of "
                                                                                          + entity + " is saved in "
                                                                                          + "this chat." + again));
        if (!saved.entity().equalsIgnoreCase(NullSafe.trim(entity))) {
            throw new WorkspaceException("The saved timeline is of " + saved.entity() + ", not " + entity + "."
                                         + again);
        }
        if ((fromMs != null && fromMs != saved.fromMs()) || (toMs != null && toMs != saved.toMs())) {
            throw new WorkspaceException("The saved timeline of " + saved.entity() + " is of "
                                         + Instant.ofEpochMilli(saved.fromMs()) + " to "
                                         + Instant.ofEpochMilli(saved.toMs()) + ", not the period asked for: give "
                                         + "its period, or leave time_from and time_to out." + again);
        }
        // The sources it read, each of them, and of the rest only those it left out (one with no events of the
        // entity, say), so the first call's sources are its sources again (the headless round of 2026-11-30).
        final Set<String> asked = lowered(sources);
        final Set<String> mayName = lowered(saved.sources());
        mayName.addAll(lowered(saved.leftOut()));
        if (!sources.isEmpty() && (!asked.containsAll(lowered(saved.sources())) || !mayName.containsAll(asked))) {
            throw new WorkspaceException("The saved timeline of " + saved.entity() + " read "
                                         + String.join(", ", saved.sources()) + (saved.leftOut().isEmpty()
                    ? ""
                    : " (and left out " + String.join(", ", saved.leftOut()) + ")") + ", not "
                                         + String.join(", ", sources) + ": give its sources, or leave sources out."
                                         + again);
        }
        if (!saved.characterised()) {
            throw new WorkspaceException("The saved timeline of " + saved.entity() + " has no themes." + again);
        }
        return saved;
    }

    /// Writes the levels and spans tables restricted to the themes and tasks asked for.
    ///
    /// @param workspace The chat's workspace.
    /// @param folder    The timeline's folder.
    /// @param asked     The themes and tasks asked for.
    /// @return The tables written, with what was chosen and its figures.
    /// @throws WorkspaceException if the run's levels table has no rows, or a theme or task asked for isn't in it.
    static Restricted restrict(final SessionWorkspace workspace, final String folder, final Asked asked) {
        final WorkspacePath levelsPath = WorkspacePath.parse(folder + ActivityTimelineTool.LEVELS_FILE);
        final TableEngine.Result levels = read(workspace, levelsPath);
        if (levels == null || levels.rows().isEmpty()) {
            throw new WorkspaceException("The saved timeline has no " + ActivityTimelineTool.LEVELS_FILE + " rows to "
                                         + "redraw: build it with characterise first.");
        }
        final List<String> columns = levels.columns();
        final int idAt = columns.indexOf("id");
        final int levelAt = columns.indexOf("level");
        final int parentAt = columns.indexOf("parent");
        final int themeAt = columns.indexOf("theme");
        final int themeLabelAt = columns.indexOf("theme_label");
        final int barLabelAt = columns.indexOf("bar_label");
        // The themes (by id, with their labels) and the tasks (by id, with their bars' labels), in the table's order.
        final Map<String, String> themes = new LinkedHashMap<>();
        final Map<String, String> tasks = new LinkedHashMap<>();
        for (final List<String> row : levels.rows()) {
            final String theme = cell(row, themeAt);
            if (THEME_LEVEL.equals(cell(row, levelAt)) && theme.startsWith("a")) {
                themes.putIfAbsent(theme, cell(row, themeLabelAt));
            } else if (TASK_LEVEL.equals(cell(row, levelAt))) {
                tasks.putIfAbsent(cell(row, idAt), cell(row, barLabelAt));
            }
        }
        final List<String> themeIds = match(asked.themes(), themes, "theme", folder
                                                                            + ActivityTimelineTool.THEMES_FILE);
        final List<String> taskIds = match(asked.tasks(), tasks, "task", levelsPath.toString());

        // Each task chosen, its parts past a cut where it is in no theme (`t5_2`), all below them, and the theme
        // pieces holding the tasks.
        final Set<String> underTasks = new LinkedHashSet<>(taskIds);
        for (final List<String> row : levels.rows()) {
            final String id = cell(row, idAt);
            final int part = id.lastIndexOf('_');
            if (TASK_LEVEL.equals(cell(row, levelAt)) && cell(row, themeAt).isEmpty() && part > 0
                && taskIds.contains(id.substring(0, part))) {
                underTasks.add(id);
            }
        }
        boolean grew = true;
        while (grew) {
            grew = false;
            for (final List<String> row : levels.rows()) {
                if (underTasks.contains(cell(row, parentAt)) && underTasks.add(cell(row, idAt))) {
                    grew = true;
                }
            }
        }
        final Set<String> pieces = new LinkedHashSet<>();
        for (final List<String> row : levels.rows()) {
            if (taskIds.contains(cell(row, idAt))) {
                NullSafe.consumeNonBlankString(cell(row, parentAt), pieces::add);
            }
        }
        final Set<String> themeSet = Set.copyOf(themeIds);
        final Set<String> keptIds = new HashSet<>();
        for (final List<String> row : levels.rows()) {
            if (themeSet.contains(cell(row, themeAt)) || underTasks.contains(cell(row, idAt))
                || pieces.contains(cell(row, idAt))) {
                keptIds.add(cell(row, idAt));
            }
        }
        // Every row's parent too, and its parent's, so no row of the file names a parent it hasn't (found in the
        // invariants audit of 2026-11-30: a span of a theme under a task of another was left without its parent).
        final Map<String, String> parents = new HashMap<>();
        levels.rows().forEach(row -> parents.putIfAbsent(cell(row, idAt), cell(row, parentAt)));
        for (final String id : List.copyOf(keptIds)) {
            String parent = parents.get(id);
            while (NullSafe.isNonBlankString(parent) && parents.containsKey(parent) && keptIds.add(parent)) {
                parent = parents.get(parent);
            }
        }
        final List<List<String>> levelRows = levels.rows().stream()
                .filter(row -> keptIds.contains(cell(row, idAt)))
                .toList();

        final String key = key(themeIds, taskIds);
        final String sourceDoc = workspace.sourceDocUuid(levelsPath);
        final WorkspacePath levelsOut = WorkspacePath.parse(folder + LEVELS_PREFIX + key + ".csv");
        ToolTables.write(workspace, levelsOut, columns, levelRows, sourceDoc);

        final WorkspacePath spansPath = WorkspacePath.parse(folder + ActivityTimelineTool.SPANS_FILE);
        final TableEngine.Result spans = read(workspace, spansPath);
        WorkspacePath spansOut = null;
        int spanRows = 0;
        if (spans != null) {
            final int spanAt = spans.columns().indexOf("span");
            final int spanThemeAt = spans.columns().indexOf("theme");
            final Predicate<List<String>> kept = row -> themeSet.contains(cell(row, spanThemeAt))
                                                        || underTasks.contains(cell(row, spanAt));
            final List<List<String>> rows = spans.rows().stream().filter(kept).toList();
            if (!rows.isEmpty()) {
                spansOut = WorkspacePath.parse(folder + SPANS_PREFIX + key + ".csv");
                ToolTables.write(workspace, spansOut, spans.columns(), rows, workspace.sourceDocUuid(spansPath));
                spanRows = rows.size();
            }
        }

        final List<Task> chosenTasks = new ArrayList<>();
        for (final List<String> row : levelRows) {
            if (taskIds.contains(cell(row, idAt)) && TASK_LEVEL.equals(cell(row, levelAt))) {
                chosenTasks.add(new Task(cell(row, idAt), cell(row, barLabelAt), cell(row, themeLabelAt),
                        cell(row, columns.indexOf("active_minutes")), cell(row, columns.indexOf("events")),
                        millis(cell(row, columns.indexOf("start"))), millis(cell(row, columns.indexOf("end")))));
            }
        }
        return new Restricted(themeIds.stream().map(id -> id + " \"" + themes.get(id) + "\"").toList(),
                chosenTasks, figures(workspace, folder, themeSet), levelsOut, levelRows.size(), spansOut, spanRows);
    }

    /// @param workspace The chat's workspace.
    /// @param folder    A timeline's folder.
    /// @return The tables redrawn for some themes or tasks there ([#LEVELS_PREFIX], [#SPANS_PREFIX]), which a new
    /// run removes, so none of an older run's is read beside its own.
    static List<WorkspacePath> redrawn(final SessionWorkspace workspace, final String folder) {
        final WorkspacePath dir = WorkspacePath.parse(folder);
        return workspace.list(dir).stream()
                .map(ChatWorkspace.Entry::path)
                .filter(path -> path.path().startsWith(folder) && !path.path().substring(folder.length())
                        .contains("/"))
                .filter(path -> {
                    final String name = path.path().substring(folder.length());
                    return (name.startsWith(LEVELS_PREFIX) || name.startsWith(SPANS_PREFIX)) && name.endsWith(".csv");
                })
                .toList();
    }

    /// @param saved      The run whose tables were reused.
    /// @param restricted The tables redrawn.
    /// @param view       The view asked for.
    /// @param charts     The gantt_chart arguments of each table's chart (the levels' first), as the timeline's
    ///                   result gives them.
    /// @param readyChart The first chart, as gantt_chart's result gives it, or null if it wasn't drawn.
    /// @param zone       The zone its times are said in.
    /// @return The chat's result.
    static String markdown(final TimelineSnapshot saved,
                           final Restricted restricted,
                           final TimelineRun.View view,
                           final List<Map<String, Object>> charts,
                           final String readyChart,
                           final ToolTimeZone zone) {
        final StringBuilder sb = new StringBuilder();
        NullSafe.consume(TimelineCompleteness.lead(saved.incomplete()), lead -> sb.append(lead).append("\n\n"));
        sb.append("Activity timeline of ").append(saved.entity()).append(", ")
                .append(zone.format(Instant.ofEpochMilli(saved.fromMs()))).append(" to ")
                .append(zone.format(Instant.ofEpochMilli(saved.toMs()))).append(", redrawn for ")
                .append(chosen(restricted)).append(" only, from the tables its last run saved (built ")
                .append(saved.builtShown()).append("; the same entity, period and sources): no new scan and no "
                                                     + "model calls.\n");
        sb.append("\nTables: ").append(restricted.levels()).append(" (").append(restricted.levelRows())
                .append(" row(s) of ").append(ActivityTimelineTool.LEVELS_FILE).append(": every level of them)");
        if (restricted.spans() != null) {
            sb.append(", ").append(restricted.spans()).append(" (").append(restricted.spanRows())
                    .append(" span(s) of ").append(ActivityTimelineTool.SPANS_FILE).append(")");
        }
        sb.append(". A bar's events are those of the run's ").append(ActivityTimelineTool.EVENTS_FILE).append(".\n");
        if (!restricted.figures().isEmpty()) {
            sb.append("\nThe themes' own figures (times in ").append(zone.id()).append("):\n");
            ThemeFigures.lines(restricted.figures(), zone).forEach(line -> sb.append("- ").append(line)
                    .append('\n'));
        }
        if (!restricted.tasks().isEmpty()) {
            sb.append("\nThe tasks (times in ").append(zone.id()).append("):\n");
            restricted.tasks().forEach(task -> sb.append("- ").append(line(task, zone)).append('\n'));
        }
        final List<Map<String, Object>> others = readyChart == null
                ? charts
                : charts.subList(1, charts.size());
        sb.append("\nView '").append(view.argName()).append("': ");
        if (readyChart != null) {
            sb.append("the chart of ").append(charts.getFirst().get("path"))
                    .append(" is drawn ready for your reply, its marker at the end of this result");
        }
        if (!others.isEmpty()) {
            sb.append(readyChart == null
                    ? "draw it"
                    : "; draw the other").append(" in the chat with gantt_chart:");
            for (final Map<String, Object> chart : others) {
                sb.append(" path ").append(chart.get("path")).append(", start start, end end, label ")
                        .append(chart.get("label")).append(", lane ").append(chart.get("lane"))
                        .append(", start_event start_event, end_event end_event, title '").append(chart.get("title"))
                        .append("'");
            }
        } else if (readyChart == null) {
            sb.append("nothing of them to draw");
        }
        sb.append(".\n\n").append(zone.stated(saved.fromMs(), saved.toMs())).append(" The tables' times are UTC.");
        if (readyChart != null) {
            sb.append("\n\nThe chart of ").append(charts.getFirst().get("path")).append(":\n").append(readyChart);
        }
        return sb.toString();
    }

    /// @param saved      The run whose tables were reused.
    /// @param restricted The tables redrawn.
    /// @param charts     The gantt_chart arguments of each table's chart.
    /// @param zone       The zone its times are said in.
    /// @return The JSON result.
    static Map<String, Object> structured(final TimelineSnapshot saved,
                                          final Restricted restricted,
                                          final List<Map<String, Object>> charts,
                                          final ToolTimeZone zone) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("entity", saved.entity());
        map.put("from", zone.format(Instant.ofEpochMilli(saved.fromMs())));
        map.put("to", zone.format(Instant.ofEpochMilli(saved.toMs())));
        map.put("redrawn_for", chosen(restricted));
        map.put("from_run_built", saved.builtShown());
        map.put("new_scan", false);
        map.put("model_calls", 0);
        final Map<String, Object> files = new LinkedHashMap<>();
        files.put("levels", restricted.levels().toString());
        NullSafe.consume(restricted.spans(), spans -> files.put("spans", spans.toString()));
        map.put("files", files);
        final List<Map<String, Object>> themes = new ArrayList<>();
        for (final ThemeFigures.Figure figure : restricted.figures()) {
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", figure.id());
            one.put("label", figure.label());
            one.putAll(ThemeFigures.structured(figure, zone));
            themes.add(one);
        }
        map.put("themes", themes);
        map.put("tasks", restricted.tasks().stream().map(task -> line(task, zone)).toList());
        map.put("gantt_charts", charts);
        map.putAll(zone.structured());
        return map;
    }

    // What the chart was redrawn for, e.g. `theme(s) a3 "Ledger tests"; task(s) m2 "View build agent"`.
    private static String chosen(final Restricted restricted) {
        final List<String> parts = new ArrayList<>();
        if (!restricted.themes().isEmpty()) {
            parts.add("theme(s) " + String.join(", ", restricted.themes()));
        }
        if (!restricted.tasks().isEmpty()) {
            parts.add("task(s) " + String.join(", ", restricted.tasks().stream()
                    .map(task -> task.id() + " \"" + task.label() + "\"").toList()));
        }
        return String.join("; ", parts);
    }

    /// @param task A task chosen.
    /// @param zone The zone its times are said in.
    /// @return Its figures in a line, e.g. `m2 "View fs01 engineering (19 events)", in "Monitor build agent
    /// runs": 41.2 active minutes, 19 event(s), 2026-10-01T09:46:28+10:00 to 2026-10-01T13:03:00+10:00`.
    static String line(final Task task, final ToolTimeZone zone) {
        return task.id() + " \"" + task.label() + "\"" + (task.theme().isEmpty()
                ? ""
                : ", in \"" + task.theme() + "\"") + ": " + (task.activeMinutes().isEmpty()
                ? ""
                : task.activeMinutes() + " active minutes, ") + NullSafe.nonBlankStringElse(task.events(), "0")
               + " event(s)" + (task.start() == null || task.end() == null
                ? ""
                : ", " + zone.format(Instant.ofEpochMilli(task.start())) + " to "
                  + zone.format(Instant.ofEpochMilli(task.end())));
    }

    // The ids of the themes or tasks asked for: each matched by its id or label exactly, else ignoring case; one
    // matching none refused, listing them.
    private static List<String> match(final List<String> asked,
                                      final Map<String, String> known,
                                      final String what,
                                      final String table) {
        final Set<String> ids = new LinkedHashSet<>();
        final List<String> unmatched = new ArrayList<>();
        for (final String name : asked) {
            final List<String> exact = known.entrySet().stream()
                    .filter(entry -> entry.getKey().equals(name) || entry.getValue().equals(name))
                    .map(Map.Entry::getKey)
                    .toList();
            final List<String> found = exact.isEmpty()
                    ? known.entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase(name) || entry.getValue().equalsIgnoreCase(name))
                    .map(Map.Entry::getKey)
                    .toList()
                    : exact;
            if (found.isEmpty()) {
                unmatched.add(name);
            }
            ids.addAll(found);
        }
        if (!unmatched.isEmpty()) {
            final List<String> listed = known.entrySet().stream()
                    .limit(LISTED)
                    .map(entry -> entry.getKey() + " \"" + entry.getValue() + "\"")
                    .toList();
            throw new WorkspaceException("No " + what + " of the saved timeline is "
                                         + String.join(", ", unmatched.stream().map(name -> "'" + name + "'")
                    .toList()) + " (matched by id or label, exactly, else ignoring case). Its " + what + "s: "
                                         + (listed.isEmpty()
                    ? "none"
                    : String.join(", ", listed)) + (known.size() > listed.size()
                    ? ", and " + (known.size() - listed.size()) + " more in " + table
                    : "") + ".");
        }
        return List.copyOf(ids);
    }

    // The chosen themes' own figures, from the run's themes.csv and events.csv, as its result gave them.
    private static List<ThemeFigures.Figure> figures(final SessionWorkspace workspace,
                                                     final String folder,
                                                     final Set<String> themeIds) {
        if (themeIds.isEmpty()) {
            return List.of();
        }
        final TableEngine.Result themes = read(workspace, WorkspacePath.parse(folder
                                                                              + ActivityTimelineTool.THEMES_FILE));
        final TableEngine.Result events = read(workspace, WorkspacePath.parse(folder
                                                                              + ActivityTimelineTool.EVENTS_FILE));
        if (themes == null) {
            return List.of();
        }
        return ThemeFigures.of(themes.columns(), themes.rows(), events == null
                        ? List.of()
                        : events.columns(), events == null
                        ? List.of()
                        : events.rows()).stream()
                .filter(figure -> themeIds.contains(figure.id()))
                .toList();
    }

    // A table of the folder, or null if there is none.
    private static TableEngine.Result read(final SessionWorkspace workspace, final WorkspacePath path) {
        if (workspace.find(path).isEmpty()) {
            return null;
        }
        return TableEngine.run(workspace.localFile(path), Format.forPath(path),
                new Query(List.of(), List.of(), List.of(), List.of(), false, false, List.of(), null));
    }

    /// @param themeIds The themes chosen.
    /// @param taskIds  The tasks chosen.
    /// @return The redrawn tables' names' key: the ids chosen, joined with `-`; past 40 characters the first
    /// three and a hash of them all.
    static String key(final List<String> themeIds, final List<String> taskIds) {
        final List<String> ids = new ArrayList<>(themeIds);
        ids.addAll(taskIds);
        final String joined = String.join("-", ids).replaceAll("[^A-Za-z0-9_-]", "_");
        if (joined.length() <= MAX_KEY_CHARS) {
            return joined;
        }
        try {
            final byte[] hash = MessageDigest.getInstance("SHA-256").digest(joined.getBytes(StandardCharsets.UTF_8));
            return String.join("-", ids.subList(0, 3)).replaceAll("[^A-Za-z0-9_-]", "_") + "-"
                   + HexFormat.of().formatHex(hash).substring(0, 8);
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> strings(final Object value) {
        final List<String> items = new ArrayList<>();
        if (value instanceof final List<?> list) {
            list.stream().filter(Objects::nonNull).forEach(item -> items.add(String.valueOf(item)));
        } else if (value != null) {
            items.add(String.valueOf(value));
        }
        return items.stream().map(String::strip).filter(item -> !item.isEmpty()).distinct().toList();
    }

    private static Set<String> lowered(final List<String> values) {
        final Set<String> lowered = new LinkedHashSet<>();
        NullSafe.list(values).forEach(value -> lowered.add(value.strip().toLowerCase(Locale.ROOT)));
        return lowered;
    }

    private static String cell(final List<String> row, final int column) {
        return column < 0 || column >= row.size()
                ? ""
                : NullSafe.trim(row.get(column));
    }

    private static Long millis(final String time) {
        if (time.isEmpty()) {
            return null;
        }
        try {
            return Instant.parse(time).toEpochMilli();
        } catch (final DateTimeParseException e) {
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// The themes and tasks a call asks the chart to be redrawn for.
    ///
    /// @param themes The themes, by id or label.
    /// @param tasks  The tasks, by id or label.
    record Asked(List<String> themes, List<String> tasks) {

        /// @return True if it names any.
        boolean any() {
            return !themes.isEmpty() || !tasks.isEmpty();
        }
    }


    // --------------------------------------------------------------------------------


    /// A task chosen, as its row of the levels table gives it.
    ///
    /// @param id            Its id, e.g. `m2`.
    /// @param label         Its bar's label.
    /// @param theme         Its theme's label, or empty.
    /// @param activeMinutes Its active minutes, as the table writes them, or empty.
    /// @param events        How many events it holds, as the table writes it.
    /// @param start         Its start, in epoch milliseconds, or null.
    /// @param end           Its end, in epoch milliseconds, or null.
    record Task(String id, String label, String theme, String activeMinutes, String events, Long start, Long end) {

    }


    // --------------------------------------------------------------------------------


    /// The tables redrawn for some themes or tasks.
    ///
    /// @param themes    The themes chosen, each as `<id> "<label>"`.
    /// @param tasks     The tasks chosen.
    /// @param figures   The themes' own figures.
    /// @param levels    The levels table written.
    /// @param levelRows Its rows.
    /// @param spans     The spans table written, or null if none of the spans is of them.
    /// @param spanRows  Its rows.
    record Restricted(List<String> themes,
                      List<Task> tasks,
                      List<ThemeFigures.Figure> figures,
                      WorkspacePath levels,
                      int levelRows,
                      WorkspacePath spans,
                      int spanRows) {

    }
}
