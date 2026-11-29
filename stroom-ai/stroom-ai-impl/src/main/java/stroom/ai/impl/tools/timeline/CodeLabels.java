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

import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Activity;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Characterised;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Named;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Placement;
import stroom.ai.impl.tools.timeline.ThematicSpans.Levels;
import stroom.ai.impl.tools.timeline.ThematicSpans.Unit;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/// The labels code gives the activities view's broader levels where the model named none (Quick effort, the budget
/// spent, or its names unreadable), action-oriented as a span's are ([EventLabels#span]) rather than an artifact's
/// path (asked for by the user 2026-11-29, seen in chat 197: activities and themes titled
/// `\\fs01\engineering\mail.pst`). A theme or run code grouped is labelled by its events' commonest actions and
/// what they share, with its count, e.g. `View/Edit ledger redesign (50 events)` ([EventLabels#theme]). An activity
/// is labelled by its main children (its themes and runs, the most events first), e.g. `Build agent, Run tests +2`,
/// within [TimelineSpans#MAX_LABEL_CHARS]; one with none by its spans' events, as a span is. The model's names, and
/// the analyst's, always win.
final class CodeLabels {

    // A label's count of events, as EventLabels#counted gives it.
    private static final Pattern COUNT = Pattern.compile("\\s*\\(\\d+ events?\\)$");
    // Between the children listed, and before how many more there are.
    private static final String SEPARATOR = ", ";
    private static final String MORE = " +";

    private CodeLabels() {
        // Static only.
    }

    /// @param levels The middle level, the model's names applied ([Levels#named]).
    /// @param names  The model's names of the themes grouped in code, by their ids.
    /// @param labels How events and spans are labelled.
    /// @param spans  The finest spans, by id.
    /// @param byId   Every event of the timeline, by id.
    /// @return It with each thematic span or run that code grouped and the model didn't name labelled by its
    /// events; the rest as they were.
    static Levels themes(final Levels levels,
                         final Map<String, Named> names,
                         final EventLabels labels,
                         final Map<String, Span> spans,
                         final Map<String, Event> byId) {
        final List<Unit> out = new ArrayList<>();
        boolean changed = false;
        for (final Unit unit : levels.units()) {
            if (!ThematicSpans.isCoded(unit) || NullSafe.map(names).containsKey(unit.id())) {
                out.add(unit);
                continue;
            }
            final String label = labels.theme(eventsOf(unit, spans, byId), unit.label());
            if (label == null) {
                out.add(unit);
            } else {
                out.add(unit.named(label, null));
                changed = true;
            }
        }
        return changed
                ? new Levels(out, levels.calls(), levels.rejected(), levels.note(), levels.asked(), levels.left())
                : levels;
    }

    /// @param characterised The characterisation.
    /// @param levels        The middle level, labelled as shown ([#themes]).
    /// @param spans         The finest spans.
    /// @param byId          Every event of the timeline, by id.
    /// @param labels        How events and spans are labelled.
    /// @return It with each activity labelled from its evidence (not named by the model or the analyst) labelled
    /// by its main children ([#listed]), else by its spans' events; the rest as they were.
    static Characterised activities(final Characterised characterised,
                                    final Levels levels,
                                    final List<Span> spans,
                                    final Map<String, Event> byId,
                                    final EventLabels labels) {
        if (characterised == null || characterised.named() == null) {
            return characterised;
        }
        // Each event's activity, and each activity's spans, as the tables' membership has them.
        final Map<String, String> eventActivity = new HashMap<>();
        final Map<String, List<Span>> spansOf = new LinkedHashMap<>();
        final Map<String, String> spanActivity = new HashMap<>();
        for (final Span span : NullSafe.list(spans)) {
            final String activity = TimelineTables.activityOf(characterised, span);
            if (NullSafe.string(activity).startsWith("a")) {
                spanActivity.put(span.id(), activity);
                spansOf.computeIfAbsent(activity, a -> new ArrayList<>()).add(span);
                span.eventIds().forEach(id -> eventActivity.putIfAbsent(id, activity));
            }
        }
        characterised.items().forEach((id, placement) -> {
            final String activity = NullSafe.get(placement, Placement::activity);
            if (NullSafe.string(activity).startsWith("a")) {
                eventActivity.putIfAbsent(id, activity);
            }
        });
        final Map<String, Span> spansById = new HashMap<>();
        NullSafe.list(spans).forEach(span -> spansById.put(span.id(), span));
        final Map<String, List<Unit>> children = new LinkedHashMap<>();
        for (final Unit unit : levels.units()) {
            final Map<String, Integer> votes = new LinkedHashMap<>();
            if (Unit.RUN.equals(unit.kind())) {
                unit.eventIds().forEach(id -> NullSafe.consume(eventActivity.get(id), activity ->
                        votes.merge(activity, 1, Integer::sum)));
            } else {
                unit.spans().forEach(id -> NullSafe.consume(spanActivity.get(id), activity ->
                        votes.merge(activity, 1, Integer::sum)));
            }
            votes.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .map(Map.Entry::getKey)
                    .ifPresent(activity -> children.computeIfAbsent(activity, a -> new ArrayList<>()).add(unit));
        }
        final List<Activity> out = new ArrayList<>();
        boolean changed = false;
        for (final Activity activity : characterised.activities()) {
            if (characterised.isNamed(activity.id())) {
                out.add(activity);
                continue;
            }
            final List<Unit> its = new ArrayList<>(children.getOrDefault(activity.id(), List.of()));
            its.sort(Comparator.comparingInt((Unit unit) -> eventsOf(unit, spansById, byId).size()).reversed());
            final String label = its.isEmpty()
                    ? labels.span(spansOf.getOrDefault(activity.id(), List.of()).stream()
                    .flatMap(span -> span.eventIds().stream())
                    .map(byId::get)
                    .filter(Objects::nonNull)
                    .toList(), activity.label())
                    : listed(its.stream().map(Unit::label).toList());
            if (NullSafe.isBlankString(label)) {
                out.add(activity);
            } else {
                out.add(activity.labelled(label));
                changed = true;
            }
        }
        return changed
                ? characterised.withActivities(out)
                : characterised;
    }

    /// @param labels Children's labels, the most events first.
    /// @return Them listed, each once and without its count of events, as many as fit in
    /// [TimelineSpans#MAX_LABEL_CHARS] with how many more there are, e.g. `Build agent, Run tests +2`; the first cut
    /// from the middle where it alone doesn't fit; empty for none.
    static String listed(final List<String> labels) {
        final Set<String> distinct = new LinkedHashSet<>();
        for (final String label : NullSafe.list(labels)) {
            final String bare = COUNT.matcher(NullSafe.string(label)).replaceFirst("").strip();
            if (!bare.isEmpty() && distinct.stream().noneMatch(bare::equalsIgnoreCase)) {
                distinct.add(bare);
            }
        }
        final List<String> all = new ArrayList<>(distinct);
        if (all.isEmpty()) {
            return "";
        }
        final int max = TimelineSpans.MAX_LABEL_CHARS;
        final StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (final String label : all) {
            final int left = all.size() - shown - 1;
            final String more = left > 0
                    ? MORE + left
                    : "";
            final int length = sb.length() + (shown == 0
                    ? 0
                    : SEPARATOR.length()) + label.length() + more.length();
            if (length > max) {
                break;
            }
            if (shown > 0) {
                sb.append(SEPARATOR);
            }
            sb.append(label);
            shown++;
        }
        if (shown == 0) {
            final String more = all.size() > 1
                    ? MORE + (all.size() - 1)
                    : "";
            return EventLabels.cutMiddle(all.getFirst(), max - more.length()) + more;
        }
        return shown < all.size()
                ? sb + MORE + (all.size() - shown)
                : sb.toString();
    }

    // A unit's events: a run's own, else its spans'.
    private static List<Event> eventsOf(final Unit unit, final Map<String, Span> spans, final Map<String, Event> byId) {
        final List<String> ids = Unit.RUN.equals(unit.kind())
                ? unit.eventIds()
                : unit.spans().stream()
                        .map(spans::get)
                        .filter(Objects::nonNull)
                        .flatMap(span -> span.eventIds().stream())
                        .toList();
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }
}
