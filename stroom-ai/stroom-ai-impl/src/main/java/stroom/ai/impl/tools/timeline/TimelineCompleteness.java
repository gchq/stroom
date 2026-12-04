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

import stroom.ai.impl.tools.timeline.EventXmlClassifier.Route;
import stroom.ai.impl.tools.timeline.TimelineFields.Origin;
import stroom.ai.impl.tools.timeline.TimelineRun.SourceNote;
import stroom.ai.impl.tools.workspace.GanttChartTool;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// Whether a timeline is whole, worked out in code (decided by the user 2026-11-27): past a threshold it is
/// incomplete, its result leads with "Incomplete: ..." saying what is missing and how to complete it, its charts'
/// titles say so, and its snapshot ([TimelineSnapshot]) carries the reasons for whatever is made from it later (a
/// skill's findings: their confidence at most medium, their `why` naming it), so a partial answer never reads as a
/// whole one. Incomplete where:
///
/// - **unclassified**: at least [#UNCLASSIFIED_SHARE] of its events were classified by no route (shown as bare
///   actions of their source);
/// - **user guessed**: a source's user field was found by a guess (a field convention or the index's
///   documentation), not by the call, a skill, an AGENTS doc, an index plan or the user;
/// - **reading cut short**: reading stopped at the events cap (or a role's cap), or at the time limit, so events of
///   the period weren't read.
final class TimelineCompleteness {

    /// The share of a timeline's events unclassified from which it is incomplete: a quarter.
    static final double UNCLASSIFIED_SHARE = 0.25;
    /// What a chart's title has added when its timeline is incomplete.
    static final String TITLE_MARK = GanttChartTool.INCOMPLETE_NOTE;
    /// What the result's lead starts with.
    static final String LEAD = "Incomplete: ";

    private TimelineCompleteness() {
        // Static only.
    }

    /// @param run The run.
    /// @return Why it is incomplete, each with how to complete it; empty if it is whole.
    static List<String> reasons(final TimelineRun run) {
        return reasons(run.classification().routes(), run.names(), run.notes(),
                TimelineResult.endedEarly(run.read()));
    }

    /// Why a timeline is incomplete.
    ///
    /// @param routes      Each source's events (by its place) by how they were classified.
    /// @param names       Each source's name, by its place.
    /// @param notes       Each index considered, with where its user field came from.
    /// @param endedEarly  Why reading ended early ([TimelineResult#endedEarly]), or null if it didn't.
    /// @return Why it is incomplete, each with how to complete it, in the order above; empty if it is whole.
    static List<String> reasons(final Map<Integer, Map<Route, Integer>> routes,
                                final List<String> names,
                                final List<SourceNote> notes,
                                final String endedEarly) {
        final List<String> reasons = new ArrayList<>();
        NullSafe.consume(unclassified(NullSafe.map(routes), NullSafe.list(names)), reasons::add);
        for (final SourceNote note : NullSafe.list(notes)) {
            if (note.leftOut() == null && note.userField() != null && guessed(note.userFrom())) {
                reasons.add(note.name() + "'s user field " + note.userField() + " was found by " + note.userFrom()
                            + ", a guess no one has confirmed: confirm it with a ## Fields line in the AGENTS doc "
                            + "where the index is (fields_lines_to_offer has it), or give sources [{index, user}]");
            }
        }
        if (NullSafe.isNonBlankString(endedEarly)) {
            reasons.add("not every event of the period was read (" + strip(endedEarly) + ")");
        }
        return List.copyOf(reasons);
    }

    /// @param reasons Why a timeline is incomplete.
    /// @return The result's lead, e.g. `Incomplete: ... .`, or null if it is whole.
    static String lead(final List<String> reasons) {
        return NullSafe.isEmptyCollection(reasons)
                ? null
                : LEAD + String.join("; ", reasons) + ".";
    }

    /// @param title   A chart's title.
    /// @param reasons Why its timeline is incomplete; empty if it is whole.
    /// @return The title, marked where the timeline is incomplete.
    static String title(final String title, final List<String> reasons) {
        return NullSafe.isEmptyCollection(reasons) || title == null || title.endsWith(TITLE_MARK)
                ? title
                : title + TITLE_MARK;
    }

    /// @param from Where a user field came from, as [TimelineFields.Found#from] says it.
    /// @return True if it was a guess: a field convention, or the index's documentation (not its Field mapping
    /// table's From column, which says where the field comes from).
    static boolean guessed(final String from) {
        return from != null && (from.startsWith(Origin.CONVENTION.description())
                                || from.startsWith(Origin.DOCUMENTATION.description()));
    }

    // At least a quarter of the events classified by no route: the sources with any, the most first.
    private static String unclassified(final Map<Integer, Map<Route, Integer>> routes, final List<String> names) {
        long total = 0;
        long none = 0;
        final List<long[]> bySource = new ArrayList<>();
        for (final Map.Entry<Integer, Map<Route, Integer>> source : routes.entrySet()) {
            final long all = source.getValue().values().stream().mapToLong(Integer::longValue).sum();
            final long unclassified = source.getValue().getOrDefault(Route.NONE, 0);
            total += all;
            none += unclassified;
            if (unclassified > 0) {
                bySource.add(new long[]{source.getKey(), unclassified});
            }
        }
        if (total == 0 || none < UNCLASSIFIED_SHARE * total) {
            return null;
        }
        bySource.sort((a, b) -> Long.compare(b[1], a[1]));
        final List<String> named = bySource.stream()
                .map(source -> name(names, (int) source[0]) + " " + source[1])
                .toList();
        return none + " of " + total + " events (" + Math.round(100.0 * none / total) + "%) weren't classified ("
               + String.join(", ", named) + "), so they show only as their source's actions: give their types' "
               + "roles (## Event types lines in the AGENTS doc where the index is, or roles in the call)";
    }

    private static String name(final List<String> names, final int source) {
        return source >= 0 && source < names.size()
                ? names.get(source)
                : "source " + (source + 1);
    }

    // A sentence without its full stop, starting in lower case, to be part of another.
    private static String strip(final String sentence) {
        final String trimmed = sentence.strip();
        final String withoutStop = trimmed.endsWith(".")
                ? trimmed.substring(0, trimmed.length() - 1)
                : trimmed;
        return withoutStop.isEmpty()
                ? withoutStop
                : Character.toLowerCase(withoutStop.charAt(0)) + withoutStop.substring(1);
    }
}
