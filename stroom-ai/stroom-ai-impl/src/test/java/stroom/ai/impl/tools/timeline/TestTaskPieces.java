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
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Item;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Named;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Placement;
import stroom.ai.impl.tools.timeline.ThematicSpans.Levels;
import stroom.ai.impl.tools.timeline.ThematicSpans.Unit;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.ai.impl.tools.timeline.TimelineSpans.Kind;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.ai.impl.tools.timeline.TimelineTables.ActivityRow;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestTaskPieces {

    private static final long CAP_MS = 30 * 60_000L;
    private static final String SHARED = "code: sharing fs01 engineering";

    private final List<Span> spans = new ArrayList<>();
    private final Map<String, Placement> sessions = new LinkedHashMap<>();
    private final Map<String, Event> events = new LinkedHashMap<>();

    @Test
    void aTaskOfSpansInSeveralThemesIsATaskATheirPieceEachWithinIt() {
        // Chat 202's m43 (2026-11-30): spans grouped in code by the folder they share, of four themes, placed in the
        // theme most were in (a5) and under that theme's piece covering the task's start; none did on its day, so it
        // named the piece three days before.
        span("a5", "2026-10-09T03:35", "2026-10-09T04:27", "LedgerTest.java");
        final List<String> members = List.of(
                span("a3", "2026-10-12T00:53", "2026-10-12T01:10", "Ledger redesign.docx"),
                span("a3", "2026-10-12T01:10", "2026-10-12T02:00", "Ledger redesign.docx"),
                span("a4", "2026-10-12T03:29", "2026-10-12T04:00", "PaymentService.java"),
                span("a4", "2026-10-12T04:00", "2026-10-12T04:20", "PaymentService.java"),
                span("a5", "2026-10-12T04:20", "2026-10-12T04:40", "LedgerTest.java"),
                span("a5", "2026-10-12T04:45", "2026-10-12T05:00", "LedgerTest.java"),
                // One span alone in its theme: a task of none, under its theme's piece directly.
                span("a6", "2026-10-12T05:01", "2026-10-12T05:04", "build.gradle"),
                span("a5", "2026-10-12T05:05", "2026-10-12T05:30", "LedgerTest.java"));
        final Unit task = task("m1", members, "View/Update fs01 engineering (16 events)");

        final Levels fitted = fitted(task, Map.of());

        assertThat(fitted.units()).extracting(Unit::id, Unit::spans).containsExactly(
                tuple("m1", List.of("s2", "s3")),
                tuple("m1_2", List.of("s4", "s5")),
                tuple("m1_3", List.of("s6", "s7", "s9")));
        assertWithinTheirThemesPieces(fitted);
        // Each part code labelled by its own events, as a span is, not by what the whole task shared.
        assertThat(fitted.units()).extracting(Unit::label).containsExactly(
                "View Ledger redesign.docx (4 events)", "View PaymentService.java (4 events)",
                "View LedgerTest.java (6 events)");
        assertThat(fitted.units()).extracting(Unit::how).containsOnly(SHARED);
    }

    @Test
    void aTaskOverrunningItsThemesPieceIsCutWhereTheThemeIs() {
        // Chat 202's m63: the theme's spans past the idle cap apart, the task joining them through another theme's.
        final List<String> members = List.of(
                span("a5", "2026-10-15T10:00", "2026-10-15T10:20", "LedgerTest.java"),
                span("a5", "2026-10-15T10:20", "2026-10-15T10:40", "LedgerTest.java"),
                span("a3", "2026-10-15T10:40", "2026-10-15T11:30", "Ledger redesign.docx"),
                span("a3", "2026-10-15T11:30", "2026-10-15T11:50", "Ledger redesign.docx"),
                span("a5", "2026-10-15T11:55", "2026-10-15T12:10", "LedgerTest.java"),
                span("a5", "2026-10-15T12:10", "2026-10-15T12:30", "LedgerTest.java"));
        final Unit task = task("m1", members, "View/Update fs01 engineering (12 events)");

        final Levels fitted = fitted(task, Map.of());

        assertThat(fitted.units()).extracting(Unit::id, Unit::spans).containsExactly(
                tuple("m1", List.of("s1", "s2")),
                tuple("m1_2", List.of("s3", "s4")),
                tuple("m1_3", List.of("s5", "s6")));
        assertWithinTheirThemesPieces(fitted);
    }

    @Test
    void aNamedTasksPartsKeepItsNameAndATaskInOnePieceIsAsItWas() {
        final List<String> split = List.of(
                span("a3", "2026-10-16T09:00", "2026-10-16T09:10", "Ledger redesign.docx"),
                span("a3", "2026-10-16T09:10", "2026-10-16T09:20", "Ledger redesign.docx"),
                span("a4", "2026-10-16T09:20", "2026-10-16T09:30", "PaymentService.java"),
                span("a4", "2026-10-16T09:30", "2026-10-16T09:40", "PaymentService.java"));
        final List<String> whole = List.of(
                span("a5", "2026-10-16T14:00", "2026-10-16T14:10", "LedgerTest.java"),
                span("a5", "2026-10-16T14:10", "2026-10-16T14:20", "LedgerTest.java"));
        final Unit named = task("m1", split, "Revise the ledger design");
        final Unit inOne = task("m2", whole, "View LedgerTest.java (4 events)");

        final Levels fitted = TaskPieces.fitted(new Levels(List.of(named, inOne), 0, 0, null), Map.of("m1",
                        new Named("Revise the ledger design", null)), characterised(), spans, events,
                EventLabels.PLAIN, CAP_MS, ZoneOffset.UTC, TimelineTables.Cut.DAY);

        assertThat(fitted.units()).extracting(Unit::id, Unit::label).containsExactly(
                tuple("m1", "Revise the ledger design"),
                tuple("m1_2", "Revise the ledger design"),
                tuple("m2", "View LedgerTest.java (4 events)"));
        assertThat(fitted.units().getLast()).isSameAs(inOne);
        assertWithinTheirThemesPieces(fitted);
    }

    @Test
    void aTasksSpansInNoThemeStayTogetherInNoTheme() {
        final List<String> members = List.of(
                span("a3", "2026-10-16T09:00", "2026-10-16T09:10", "Ledger redesign.docx"),
                span("a3", "2026-10-16T09:10", "2026-10-16T09:20", "Ledger redesign.docx"),
                span(null, "2026-10-16T09:20", "2026-10-16T09:30", "notes.txt"),
                span(null, "2026-10-16T09:30", "2026-10-16T09:40", "notes.txt"));

        final Levels fitted = fitted(task("m1", members, "View/Update fs01 engineering (8 events)"), Map.of());

        assertThat(fitted.units()).extracting(Unit::id, Unit::spans).containsExactly(
                tuple("m1", List.of("s1", "s2")),
                tuple("m1_2", List.of("s3", "s4")));
    }

    @Test
    void aRunOfEventsInTwoThemesIsARunATheme() {
        // A run's events (messages, commands) placed as items of two themes.
        final List<Item> items = new ArrayList<>();
        final Map<String, Placement> placed = new LinkedHashMap<>();
        final List<String> ids = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            final String id = "e" + (i + 1);
            final long time = at("2026-10-20T14:0" + i);
            final String theme = i < 3
                    ? "a7"
                    : "a8";
            items.add(new Item(id, "command " + i, time, "ws-01", "Endpoint", null, null));
            placed.put(id, new Placement(id, theme, "model", "high", null));
            events.put(id, new Event(time, 0, id, Role.ACTION, "run", "ws-01", "powershell.exe", null, null, null,
                    "command " + i, null, null));
            ids.add(id);
        }
        final Characterised characterised = new Characterised(List.of(activity("a7"), activity("a8")), Map.of(),
                placed, items, Map.of(), 6, 1, 0, 0, List.of(), null);
        final Unit run = new Unit("r1", Unit.RUN, "ws-01", at("2026-10-20T14:00"), at("2026-10-20T14:05"),
                "6 Endpoint events", "code: a run by host within the idle cap", List.of(), ids, null, null);

        final Levels fitted = TaskPieces.fitted(new Levels(List.of(run), 0, 0, null), Map.of(), characterised,
                List.of(), events, EventLabels.PLAIN, CAP_MS, ZoneOffset.UTC, TimelineTables.Cut.DAY);

        assertThat(fitted.units()).extracting(Unit::id, Unit::eventIds, Unit::start, Unit::end).containsExactly(
                tuple("r1", List.of("e1", "e2", "e3"), at("2026-10-20T14:00"), at("2026-10-20T14:02")),
                tuple("r1_2", List.of("e4", "e5", "e6"), at("2026-10-20T14:03"), at("2026-10-20T14:05")));
    }

    // Every task's members in one theme, and its time within that theme's piece covering its start, as the levels
    // table names it its parent.
    private void assertWithinTheirThemesPieces(final Levels levels) {
        final List<ActivityRow> rows = TimelineTables.rollUp(spans, characterised(), Map.of(), CAP_MS,
                ZoneOffset.UTC, TimelineTables.Cut.DAY);
        final TimelineTables.Pieces pieces = TimelineTables.Pieces.of(rows);
        for (final Unit unit : levels.units()) {
            final List<String> themes = unit.spans().stream()
                    .map(id -> sessions.get(id).activity())
                    .distinct()
                    .toList();
            assertThat(themes).as("the themes of %s", unit.id()).hasSize(1);
            final String piece = pieces.covering(themes.getFirst(), unit.start());
            final ActivityRow parent = rows.stream()
                    .filter(row -> pieces.idOf(row).equals(piece))
                    .findFirst()
                    .orElseThrow();
            assertThat(parent.start()).as("the start of %s's parent %s", unit.id(), piece)
                    .isLessThanOrEqualTo(unit.start());
            assertThat(parent.end()).as("the end of %s's parent %s", unit.id(), piece)
                    .isGreaterThanOrEqualTo(unit.end());
        }
    }

    private Levels fitted(final Unit task, final Map<String, Named> names) {
        return TaskPieces.fitted(new Levels(List.of(task), 0, 0, null), names, characterised(), spans, events,
                EventLabels.PLAIN, CAP_MS, ZoneOffset.UTC, TimelineTables.Cut.DAY);
    }

    private Characterised characterised() {
        return new Characterised(List.of(activity("a3"), activity("a4"), activity("a5"), activity("a6")), sessions,
                Map.of(), List.of(), Map.of(), 0, 0, 0, 0, List.of(), null);
    }

    // A task code grouped of some spans, placed in no theme yet.
    private Unit task(final String id, final List<String> members, final String label) {
        final List<Span> its = spans.stream().filter(span -> members.contains(span.id())).toList();
        return new Unit(id, Unit.SPANS, "ws-01", its.getFirst().start(), its.stream().mapToLong(Span::end).max()
                .orElseThrow(), label, SHARED, members, List.of(), null, null);
    }

    // A span of two events viewing a file in \\fs01\engineering, placed in a theme (none for null); its id.
    private String span(final String theme, final String start, final String end, final String file) {
        final int number = spans.size() + 1;
        final List<String> ids = List.of("s" + number + "e1", "s" + number + "e2");
        for (final String id : ids) {
            events.put(id, new Event(at(start), 0, id, Role.ACTION, "view", "ws-01", "explorer.exe", file, null,
                    null, null, null, null));
        }
        spans.add(new Span(number, Kind.ACTIVITY, at(start), at(end), "explorer.exe", "ws-01", "ws-01", "Endpoint",
                ids, "by: activity", "", false, Map.of(), "", null, null, null));
        if (theme != null) {
            sessions.put("s" + number, new Placement("s" + number, theme, ActivityCharacterisation.BY_ARTIFACT, null,
                    null));
        }
        return "s" + number;
    }

    private static Activity activity(final String id) {
        return new Activity(id, id, List.of(), List.of(), List.of(), List.of(), 0, 0, 0, false, List.of());
    }

    private static long at(final String time) {
        return Instant.parse(time + ":00Z").toEpochMilli();
    }
}
