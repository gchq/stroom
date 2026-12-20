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

import stroom.ai.impl.tools.ToolName;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The names a timeline's levels, views, tables and columns had before they were renamed (the tiers
/// are themes, tasks, activities and events, from the broadest), each with its new name, so a
/// skill naming an old one is pointed at the new (check_skill). The old argument values are still read as the new
/// ([TimelineRun.View#named], [TimelineLanes#parse], [TimelineDataConnection#table]), so such a skill keeps working
/// until it is changed.
///
/// No column took over another's old name: the level-1 id and label (`activity`, `activity_label`) are `theme` and
/// `theme_label`; the level-2 membership (`merged`) is `task`, as is its kind in the levels table. No view value
/// changed meaning: `activities` names the levels view, as it always did; `detail` and `actions` the spans view.
public final class TimelineOldNames {

    /// The tables' old file names, each with its new one.
    public static final Map<String, String> FILES = linked(
            "activities.csv", ActivityTimelineTool.THEMES_FILE,
            "activity-levels.csv", ActivityTimelineTool.LEVELS_FILE,
            "activity-items.csv", ActivityTimelineTool.THEME_ITEMS_FILE);
    /// The tables' old column names, each with its new one.
    public static final Map<String, String> COLUMNS = linked(
            "activity_label", "theme_label",
            "activity", "theme",
            "merged", "task");

    // activity_timeline's old view and lanes values; propose_timeline_dashboard's old table.
    private static final Map<String, String> VIEWS = linked(
            "activities", TimelineRun.View.LEVELS.argName(),
            "detail", TimelineRun.View.SPANS.argName(),
            "actions", TimelineRun.View.SPANS.argName());
    private static final Map<String, String> LANES = linked(TimelineLanes.OLD_THEME, TimelineLanes.THEME);
    private static final Map<String, String> TABLES = linked(TimelineDataConnection.OLD_LEVELS,
            TimelineDataConnection.LEVELS);
    // The timeline's folder, and its tables' names (old and new), where a call naming one reads a timeline table.
    private static final Set<String> TIMELINE_FILES = Set.of(ActivityTimelineTool.SESSIONS_FILE,
            ActivityTimelineTool.SPANS_FILE, ActivityTimelineTool.ACTIONS_FILE, ActivityTimelineTool.EVENTS_FILE,
            ActivityTimelineTool.THEMES_FILE, ActivityTimelineTool.LEVELS_FILE, ActivityTimelineTool.THEME_ITEMS_FILE,
            "activities.csv", "activity-levels.csv", "activity-items.csv");
    private static final Pattern FILE = Pattern.compile("(?<![\\w.-])(activities|activity-levels|activity-items)"
                                                        + "\\.csv\\b");
    private static final Pattern OLD_LABEL = Pattern.compile("\\bactivity_label\\b");
    // The old level-1 id column and level-2 membership column (also the level-2 kind), as a value naming one:
    // `activity` or `merged` alone, or `${activity}` or `${merged}` in an expression.
    private static final Pattern OLD_ID = Pattern.compile("(activity|merged)|.*\\$\\{(activity|merged)}.*",
            Pattern.DOTALL);

    private TimelineOldNames() {
        // Static only.
    }

    /// The old names a call's arguments use: activity_timeline's `view` and `lanes`, propose_timeline_dashboard's
    /// `table`, and, in any call, an old table's file name, the old label column, or an old id column in a call
    /// that reads a timeline table (a value `activity` or `merged`, or `${activity}` or `${merged}` in an
    /// expression; `merged` also the old kind of a task in the levels table).
    ///
    /// @param tool      The tool called.
    /// @param arguments Its arguments, or null.
    /// @return What it names by an old name, each once, in the order found.
    public static List<Renamed> inCall(final String tool, final Map<String, Object> arguments) {
        final Map<String, Object> args = NullSafe.map(arguments);
        final Set<Renamed> found = new LinkedHashSet<>();
        if (ToolName.ACTIVITY_TIMELINE.id().equals(tool)) {
            value(args, ActivityTimelineTool.VIEW_ARG, VIEWS, found);
            value(args, ActivityTimelineTool.LANES_ARG, LANES, found);
        } else if (ToolName.PROPOSE_TIMELINE_DASHBOARD.id().equals(tool)) {
            value(args, ProposeTimelineDashboardTool.TABLE_ARG, TABLES, found);
        }
        final List<String> texts = new ArrayList<>();
        strings(args, texts);
        final boolean readsTable = texts.stream().anyMatch(TimelineOldNames::namesTimelineTable);
        for (final String text : texts) {
            found.addAll(inText(text));
            final Matcher id = OLD_ID.matcher(text.strip());
            if (readsTable && id.matches() && !ToolName.ACTIVITY_TIMELINE.id().equals(tool)) {
                final String old = id.group(1) != null
                        ? id.group(1)
                        : id.group(2);
                found.add(new Renamed("column", old, COLUMNS.get(old)));
            }
        }
        return List.copyOf(found);
    }

    /// The old names a step's text uses: an old table's file name, or the old label column.
    ///
    /// @param text A step's text (or any of a skill's).
    /// @return What it names by an old name, each once, in the order found.
    public static List<Renamed> inText(final String text) {
        final Set<Renamed> found = new LinkedHashSet<>();
        final Matcher file = FILE.matcher(NullSafe.string(text));
        while (file.find()) {
            final String old = file.group();
            found.add(new Renamed("table", old, FILES.get(old)));
        }
        if (OLD_LABEL.matcher(NullSafe.string(text)).find()) {
            found.add(new Renamed("column", "activity_label", COLUMNS.get("activity_label")));
        }
        return List.copyOf(found);
    }

    /// A call's arguments with the old `view`, `lanes` and `table` values given their new names, as the tools read
    /// them, for checking against the tools' parameters.
    ///
    /// @param tool      The tool called.
    /// @param arguments Its arguments, or null.
    /// @return The arguments with those values renamed (the same map where there are none).
    public static Map<String, Object> normalised(final String tool, final Map<String, Object> arguments) {
        if (arguments == null) {
            return null;
        } else if (ToolName.ACTIVITY_TIMELINE.id().equals(tool)) {
            return renamed(renamed(arguments, ActivityTimelineTool.VIEW_ARG, VIEWS), ActivityTimelineTool.LANES_ARG,
                    LANES);
        } else if (ToolName.PROPOSE_TIMELINE_DASHBOARD.id().equals(tool)) {
            return renamed(arguments, ProposeTimelineDashboardTool.TABLE_ARG, TABLES);
        }
        return arguments;
    }

    // The argument's old value, where it is one.
    private static void value(final Map<String, Object> args,
                              final String key,
                              final Map<String, String> renames,
                              final Set<Renamed> found) {
        if (args.get(key) instanceof final String given) {
            final String old = given.strip().toLowerCase(Locale.ROOT);
            NullSafe.consume(renames.get(old), now -> found.add(new Renamed(key, old, now)));
        }
    }

    private static Map<String, Object> renamed(final Map<String, Object> arguments,
                                               final String key,
                                               final Map<String, String> renames) {
        if (!(arguments.get(key) instanceof final String given)) {
            return arguments;
        }
        final String now = renames.get(given.strip().toLowerCase(Locale.ROOT));
        if (now == null) {
            return arguments;
        }
        final Map<String, Object> out = new LinkedHashMap<>(arguments);
        out.put(key, now);
        return out;
    }

    // True if a text names a timeline's table: its folder, or one of its files.
    private static boolean namesTimelineTable(final String text) {
        return text.contains(ActivityTimelineTool.FOLDER)
               || TIMELINE_FILES.stream().anyMatch(text::contains);
    }

    // Every string in a value, depth first.
    private static void strings(final Object value, final List<String> out) {
        switch (value) {
            case final String text -> out.add(text);
            case final Map<?, ?> map -> map.values().forEach(one -> strings(one, out));
            case final List<?> list -> list.forEach(one -> strings(one, out));
            case null, default -> {
                // Nothing to read.
            }
        }
    }

    private static Map<String, String> linked(final String... pairs) {
        final Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return Collections.unmodifiableMap(map);
    }


    // --------------------------------------------------------------------------------


    /// A name a skill uses that has been renamed.
    ///
    /// @param what What it names: an argument (`view`, `lanes`, `table`), a `table` (a file) or a `column`.
    /// @param old  Its old name.
    /// @param now  Its new name.
    public record Renamed(String what, String old, String now) {

    }
}
