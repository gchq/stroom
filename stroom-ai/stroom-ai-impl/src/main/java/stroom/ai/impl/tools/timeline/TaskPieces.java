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

import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Characterised;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Named;
import stroom.ai.impl.tools.timeline.ThematicSpans.Levels;
import stroom.ai.impl.tools.timeline.ThematicSpans.Unit;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.util.shared.NullSafe;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// The tasks (the levels view's middle level) fitted to their themes' pieces, so a task's bar lies within its
/// theme's (found in chat 202, 2026-11-30: 23 of 48 tasks ran outside the theme piece named as their parent).
///
/// Code groups a task's spans by what they share (a folder, a term) before any theme is found, so one task could
/// hold spans of several themes, and run past its theme's pieces, cut at midnight (or Monday's) and by the idle cap;
/// it was placed in the theme most of its spans were in, under that theme's piece covering its start, else the last
/// piece before it (another day's). Each task is now cut where its members' themes are: its spans (a run's events)
/// grouped by their own theme and that theme's piece covering their start, each group a task of its own under that
/// piece. A group too small to be a task alone (one span; a run's fewer than [ThematicSpans#MIN_RUN] events) is none:
/// its spans sit under their theme's piece directly, as a span in no task does. Members in no theme stay together, a
/// task in no theme.
final class TaskPieces {

    private TaskPieces() {
        // Static only.
    }

    /// @param levels        The middle level, labelled as shown ([CodeLabels#themes]).
    /// @param names         The model's names of the tasks grouped in code, by their ids.
    /// @param characterised The characterisation placing the spans and items in themes, or null.
    /// @param spans         Every span of the timeline (the themes' pieces are rolled up from them, as the tables'
    ///                      are).
    /// @param byId          Every event of the timeline, by id.
    /// @param labels        How events and spans are labelled.
    /// @param capMs         The idle cap.
    /// @param zone          The user's zone.
    /// @param cut           Where the themes' rows are cut ([TimelineTables.Cut#of]).
    /// @return It with each task holding members of more than one theme piece cut into a task a piece: the first
    /// (in time) keeping its id, the rest numbered after it (`m4_2`); a part of a task code labelled, and the model
    /// didn't name, labelled by its own events, as a span is; the rest as they were.
    static Levels fitted(final Levels levels,
                         final Map<String, Named> names,
                         final Characterised characterised,
                         final List<Span> spans,
                         final Map<String, Event> byId,
                         final EventLabels labels,
                         final long capMs,
                         final ZoneId zone,
                         final TimelineTables.Cut cut) {
        if (levels == null || characterised == null || levels.units().isEmpty()) {
            return levels;
        }
        final TimelineTables.Pieces pieces = TimelineTables.Pieces.of(TimelineTables.rollUp(NullSafe.list(spans),
                characterised, Map.of(), capMs, zone, cut), cut.byHost());
        final Map<String, Span> spansById = new HashMap<>();
        final Map<String, String> spanThemes = new HashMap<>();
        final Map<String, String> eventThemes = new HashMap<>();
        // Each span's and event's theme as the tables' membership has them: a span's own, an event's its first
        // span's, else its item's.
        for (final Span span : NullSafe.list(spans)) {
            spansById.put(span.id(), span);
            final String theme = TimelineTables.activityOf(characterised, span);
            if (theme.startsWith("a")) {
                spanThemes.put(span.id(), theme);
                span.eventIds().forEach(id -> eventThemes.putIfAbsent(id, theme));
            }
        }
        characterised.items().forEach((id, placement) -> {
            final String theme = NullSafe.get(placement, ActivityCharacterisation.Placement::activity);
            if (NullSafe.string(theme).startsWith("a")) {
                eventThemes.putIfAbsent(id, theme);
            }
        });
        final List<Unit> out = new ArrayList<>();
        boolean changed = false;
        for (final Unit unit : levels.units()) {
            ToolDeadline.checkStop();
            final List<Part> parts = Unit.RUN.equals(unit.kind())
                    ? runParts(unit, byId, eventThemes, pieces)
                    : spanParts(unit, spansById, spanThemes, pieces);
            if (parts.size() < 2) {
                out.add(unit);
                continue;
            }
            changed = true;
            final boolean relabelled = ThematicSpans.isCoded(unit) && !NullSafe.map(names).containsKey(unit.id());
            final List<Part> kept = parts.stream()
                    .filter(part -> part.size() >= (Unit.RUN.equals(unit.kind())
                            ? ThematicSpans.MIN_RUN
                            : 2))
                    .sorted(Comparator.comparingLong(Part::start))
                    .toList();
            for (int i = 0; i < kept.size(); i++) {
                final Part part = kept.get(i);
                final String label = relabelled
                        ? labels.span(part.events(spansById, byId))
                        : null;
                out.add(new Unit(i == 0
                        ? unit.id()
                        : unit.id() + "_" + (i + 1), unit.kind(), pieces.byHost()
                        ? part.lane()
                        : unit.lane(), part.start(), part.end(),
                        NullSafe.isBlankString(label)
                                ? unit.label()
                                : label, unit.how(), part.spans(), part.eventIds(), unit.activity(),
                        unit.activityLabel(), unit.reason(), unit.action()));
            }
        }
        if (!changed) {
            return levels;
        }
        out.sort(Comparator.comparingLong(Unit::start).thenComparing(Unit::id));
        return new Levels(out, levels.calls(), levels.rejected(), levels.note(), levels.asked(), levels.left());
    }

    // A task's spans grouped by their theme's piece covering their start (those in no theme together), in time
    // order; the task's events (where it holds any of its own) with the spans holding them.
    private static List<Part> spanParts(final Unit unit,
                                        final Map<String, Span> spansById,
                                        final Map<String, String> spanThemes,
                                        final TimelineTables.Pieces pieces) {
        final Map<String, List<Span>> byPiece = new LinkedHashMap<>();
        unit.spans().stream()
                .map(spansById::get)
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingLong(Span::start))
                .forEach(span -> byPiece.computeIfAbsent(pieceOf(pieces, spanThemes.get(span.id()), span.lane(),
                        span.start()), piece -> new ArrayList<>()).add(span));
        final List<Part> parts = new ArrayList<>();
        for (final List<Span> members : byPiece.values()) {
            final Set<String> ids = new HashSet<>();
            final Set<String> events = new HashSet<>();
            members.forEach(span -> {
                ids.add(span.id());
                events.addAll(span.eventIds());
            });
            parts.add(new Part(members.stream().mapToLong(Span::start).min().orElse(unit.start()),
                    members.stream().mapToLong(Span::end).max().orElse(unit.end()),
                    unit.spans().stream().filter(ids::contains).toList(),
                    unit.eventIds().stream().filter(events::contains).toList(), members.size(),
                    members.getFirst().lane()));
        }
        return parts;
    }

    // A run's events grouped by their theme's piece covering their time (those in no theme together), in time
    // order.
    private static List<Part> runParts(final Unit unit,
                                       final Map<String, Event> byId,
                                       final Map<String, String> eventThemes,
                                       final TimelineTables.Pieces pieces) {
        final Map<String, List<Event>> byPiece = new LinkedHashMap<>();
        unit.eventIds().stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingLong(Event::time))
                .forEach(event -> byPiece.computeIfAbsent(pieceOf(pieces, eventThemes.get(event.id()),
                        laneOf(event, unit), event.time()), piece -> new ArrayList<>()).add(event));
        final List<Part> parts = new ArrayList<>();
        for (final List<Event> members : byPiece.values()) {
            parts.add(new Part(members.getFirst().time(), members.getLast().time(), List.of(),
                    members.stream().map(Event::id).toList(), members.size(), laneOf(members.getFirst(), unit)));
        }
        return parts;
    }

    // The theme's piece covering a time, by id (by host, its piece on the lane); empty for no theme (by host, the
    // lane, so members in no theme are a part a host).
    private static String pieceOf(final TimelineTables.Pieces pieces,
                                  final String theme,
                                  final String lane,
                                  final long time) {
        if (NullSafe.isBlankString(theme)) {
            return pieces.byHost()
                    ? "\u0000" + NullSafe.string(lane)
                    : "";
        }
        return pieces.covering(theme, lane, time);
    }

    // A run's event's lane: its host, else the run's.
    private static String laneOf(final Event event, final Unit unit) {
        return NullSafe.nonBlankStringElse(event.host(), unit.lane());
    }


    // --------------------------------------------------------------------------------


    // A part of a task: its time, its spans' ids (a run's none), its events' ids (a run's; a task of spans those of
    // its own its spans hold), how many members it has and its first member's lane (host, else source).
    private record Part(long start, long end, List<String> spans, List<String> eventIds, int size, String lane) {

        // Its events: a run's, else its spans'.
        List<Event> events(final Map<String, Span> spansById, final Map<String, Event> byId) {
            final List<String> ids = spans.isEmpty()
                    ? eventIds
                    : spans.stream()
                            .map(spansById::get)
                            .filter(Objects::nonNull)
                            .flatMap(span -> span.eventIds().stream())
                            .toList();
            return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
        }
    }
}
