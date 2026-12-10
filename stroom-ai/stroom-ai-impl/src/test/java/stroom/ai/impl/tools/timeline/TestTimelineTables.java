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
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Placement;
import stroom.ai.impl.tools.timeline.TimelineSpans.Kind;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.ai.impl.tools.timeline.TimelineTables.ActivityRow;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestTimelineTables {

    private static final long CAP_MS = 30 * 60_000L;

    @Test
    void anActivityOfLooseItemsAloneHasARowSpanningItsItemsTimes() {
        // Eval case 115: a chat thread's messages placed in an activity of their own, in no span of it; beside an
        // activity of a focus session.
        final Activity chat = activity("a1", List.of());
        final Activity report = activity("a2", List.of("report.docx"));
        final List<Item> items = List.of(item("e1", "Can you cover the weekend on-call rota?", "10:00"),
                item("e2", "I'm on call Saturday already", "10:03"),
                item("e3", "Rota updated", "10:07"),
                // Past the idle cap: another interval of the same activity.
                item("e4", "Thanks, rota sorted", "12:00"));
        final Map<String, Placement> placed = new LinkedHashMap<>();
        items.forEach(item -> placed.put(item.id(), new Placement(item.id(), "a1", "model", "high", null)));
        final Characterised characterised = new Characterised(List.of(chat, report), Map.of("s1",
                new Placement("s1", "a2", ActivityCharacterisation.BY_ARTIFACT, null, null)), placed, items, Map.of(),
                4, 1, 0, 0, List.of(), null);
        final List<Span> spans = List.of(new Span(1, Kind.FOCUS, at("14:00"), at("15:00"), "report.docx",
                "ws-01", "ws-01", "Endpoint", List.of(), "test", "", false, Map.of(), "", null, null, null));

        final List<ActivityRow> rows = TimelineTables.rollUp(spans, characterised, Map.of("a1", "Weekend on-call rota",
                "a2", "Report"), CAP_MS, ZoneOffset.UTC);

        // Its two intervals, from the first item's time to the last's, labelled like the other activity, its
        // evidence its items' text where it has no artifacts.
        assertThat(rows).filteredOn(row -> "a1".equals(row.activity()))
                .extracting(ActivityRow::start, ActivityRow::end)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(at("10:00"), at("10:07")),
                        org.assertj.core.groups.Tuple.tuple(at("12:00"), at("12:00")));
        assertThat(rows).filteredOn(row -> "a1".equals(row.activity())).first().satisfies(row -> {
            assertThat(row.label()).isEqualTo("Weekend on-call rota");
            assertThat(row.barLabel()).isEqualTo("Weekend on-call rota");
            assertThat(row.marker()).isFalse();
            assertThat(row.spans()).isEmpty();
            assertThat(row.lanes()).containsExactly("ws-01");
            assertThat(row.evidence()).containsExactly("Can you cover the weekend on-call rota?",
                    "I'm on call Saturday already", "Rota updated");
        });
        // The other activity's row as it was.
        assertThat(rows).filteredOn(row -> "a2".equals(row.activity())).singleElement()
                .satisfies(row -> assertThat(row.spans()).containsExactly("s1"));
    }

    @Test
    void anActivityOfSpansTakesNoRowForItsLooseItems() {
        // An activity with a session and a message: its row is its span's, as before.
        final Activity report = activity("a1", List.of("report.docx"));
        final List<Item> items = List.of(item("e1", "sent the report", "16:30"));
        final Map<String, Placement> sessions = Map.of("s1", new Placement("s1", "a1",
                ActivityCharacterisation.BY_ARTIFACT, null, null));
        final Map<String, Placement> placed = Map.of("e1", new Placement("e1", "a1",
                ActivityCharacterisation.BY_TERMS, null, null));
        final Characterised characterised = new Characterised(List.of(report), sessions, placed, items, Map.of(), 0,
                0, 0, 0, List.of(), null);
        final List<Span> spans = List.of(new Span(1, Kind.FOCUS, at("14:00"), at("15:00"), "report.docx",
                "ws-01", "ws-01", "Endpoint", List.of(), "test", "", false, Map.of(), "", null, null, null));

        final List<ActivityRow> rows = TimelineTables.rollUp(spans, characterised, Map.of(), CAP_MS,
                ZoneOffset.UTC);

        assertThat(rows).singleElement().satisfies(row -> assertThat(row.spans()).containsExactly("s1"));
    }

    @Test
    void aLooseItemsIntervalOverMidnightIsARowADay() {
        final Activity chat = activity("a1", List.of());
        final List<Item> items = List.of(new Item("e1", "late", Instant.parse("2026-11-19T23:50:00Z").toEpochMilli(),
                        "ws-01", "Messages", null, null),
                new Item("e2", "later", Instant.parse("2026-11-20T00:10:00Z").toEpochMilli(), null, "Messages", null,
                        null));
        final Characterised characterised = new Characterised(List.of(chat), Map.of(), Map.of("e1",
                new Placement("e1", "a1", "model", null, null), "e2", new Placement("e2", "a1", "model", null, null)),
                items, Map.of(), 2, 1, 0, 0, List.of(), null);

        final List<ActivityRow> rows = TimelineTables.rollUp(List.of(), characterised, Map.of(), CAP_MS,
                ZoneOffset.UTC);

        assertThat(rows).extracting(row -> row.day().toString(), ActivityRow::lanes)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("2026-11-19", List.of("ws-01")),
                        org.assertj.core.groups.Tuple.tuple("2026-11-20", List.of("Messages")));
    }

    @Test
    void aRowAWeekIsCutAtMondaysMidnightOnlyAndOneContinuousLaneNowhere() {
        // 2026-11-15 is a Sunday: an interval from 23:50 to 00:10 crosses into the Monday's week.
        final Characterised overMonday = looseActivity("2026-11-15T23:50:00Z", "2026-11-16T00:10:00Z");
        final Characterised overWednesday = looseActivity("2026-11-17T23:50:00Z", "2026-11-18T00:10:00Z");

        assertThat(TimelineTables.rollUp(List.of(), overMonday, Map.of(), CAP_MS, ZoneOffset.UTC,
                TimelineTables.Cut.WEEK)).extracting(row -> row.day().toString())
                .containsExactly("2026-11-15", "2026-11-16");
        assertThat(TimelineTables.rollUp(List.of(), overWednesday, Map.of(), CAP_MS, ZoneOffset.UTC,
                TimelineTables.Cut.WEEK)).extracting(row -> row.day().toString()).containsExactly("2026-11-17");
        assertThat(TimelineTables.rollUp(List.of(), overMonday, Map.of(), CAP_MS, ZoneOffset.UTC,
                TimelineTables.Cut.NONE)).singleElement().satisfies(row -> {
                    assertThat(row.start()).isEqualTo(Instant.parse("2026-11-15T23:50:00Z").toEpochMilli());
                    assertThat(row.end()).isEqualTo(Instant.parse("2026-11-16T00:10:00Z").toEpochMilli());
                });
        assertThat(TimelineTables.rollUp(List.of(), overWednesday, Map.of(), CAP_MS, ZoneOffset.UTC,
                TimelineTables.Cut.DAY)).hasSize(2);
    }

    @Test
    void theCutFollowsTheLanes() {
        final TimelineRun.Period week = new TimelineRun.Period(Instant.parse("2026-11-09T00:00:00Z").toEpochMilli(),
                Instant.parse("2026-11-16T00:00:00Z").toEpochMilli(), null);
        final TimelineRun.Period month = new TimelineRun.Period(Instant.parse("2026-11-01T00:00:00Z").toEpochMilli(),
                Instant.parse("2026-11-16T00:00:00Z").toEpochMilli(), null);

        assertThat(TimelineTables.Cut.of(null, week)).isEqualTo(TimelineTables.Cut.DAY);
        assertThat(TimelineTables.Cut.of(null, month)).isEqualTo(TimelineTables.Cut.WEEK);
        assertThat(TimelineTables.Cut.of("combined", month)).isEqualTo(TimelineTables.Cut.NONE);
        assertThat(TimelineTables.Cut.of("combined", week)).isEqualTo(TimelineTables.Cut.NONE);
        assertThat(TimelineTables.Cut.of("theme", week)).isEqualTo(TimelineTables.Cut.NONE);
        // As an older Stroom named lanes by theme.
        assertThat(TimelineTables.Cut.of("activity", week)).isEqualTo(TimelineTables.Cut.NONE);
    }

    // One theme of two loose items, at the times given.
    private static Characterised looseActivity(final String first, final String second) {
        final List<Item> items = List.of(new Item("e1", "late", Instant.parse(first).toEpochMilli(), "ws-01",
                "Messages", null, null), new Item("e2", "later", Instant.parse(second).toEpochMilli(), "ws-01",
                "Messages", null, null));
        return new Characterised(List.of(activity("a1", List.of())), Map.of(), Map.of("e1",
                new Placement("e1", "a1", "model", null, null), "e2", new Placement("e2", "a1", "model", null, null)),
                items, Map.of(), 2, 1, 0, 0, List.of(), null);
    }

    private static Activity activity(final String id, final List<String> artifacts) {
        return new Activity(id, id, artifacts, List.of(), List.of(), List.of(), 0, 0, 0, false, List.of());
    }

    private static Item item(final String id, final String text, final String time) {
        return new Item(id, text, at(time), "ws-01", "Messages", null, null);
    }

    @Test
    void howARowWasMadeIsSaidInPlainWordsForItsTooltipTheModelsReasonFirst() {
        assertThat(TimelineTables.described("mail.pst accounts for all active time", "characterisation"))
                .isEqualTo("mail.pst accounts for all active time");
        assertThat(TimelineTables.described("", "code: sharing pull request"))
                .isEqualTo("Grouped in code: spans sharing pull request");
        assertThat(TimelineTables.described(null, "code: a run by host within the idle cap"))
                .isEqualTo("Grouped in code: events by host, each within the idle cap of the one before");
        assertThat(TimelineTables.described(null, "code: every event of the run has one text signature"))
                .isEqualTo("Grouped in code: every event of the run has the same text pattern");
        assertThat(TimelineTables.described(null, "model (high): example.com.au"))
                .isEqualTo("Grouped by the model (high confidence): example.com.au");
        assertThat(TimelineTables.described(null, "pair Focus-Window to Unfocus-Window (inferred)"))
                .isEqualTo("From Focus-Window to Unfocus-Window, a pair inferred from the events");
        assertThat(TimelineTables.described(null, "pair Process/Execute to Process/Terminate (schema)"))
                .isEqualTo("From Process/Execute to Process/Terminate, a pair the event schema defines");
        assertThat(TimelineTables.described(null, "by: activity"))
                .isEqualTo("Actions in one place, none further apart than the idle cap");
        assertThat(TimelineTables.described(null, "focus")).isEqualTo("A window in focus");
        assertThat(TimelineTables.described(null, "characterisation")).isEqualTo("Named by the model from its events");
        assertThat(TimelineTables.described(null, "event of the run")).isEqualTo("One event of the run");
        // Anything else as it is.
        assertThat(TimelineTables.described(null, "something new")).isEqualTo("something new");
        assertThat(TimelineTables.described(null, null)).isEmpty();
    }

    @Test
    void aThemeDrawnInPiecesHasEachPieceLabelledByItsOwnChildren() {
        // Decided by the user 2026-11-29: a theme drawn as a bar a day is labelled, each day, by that day's
        // children (as its tooltip's Contains lists them, the most events first), not the whole theme's.
        final List<List<String>> rows = List.of(
                level("a1", "1", "", "a1", "Build agent, Review PR +2", "0"),
                level("a1_2", "1", "", "a1", "Build agent, Review PR +2", "0"),
                level("m1", "2", "a1", "a1", "Build agent (10 events)", "10"),
                level("s3", "3", "a1", "a1", "Edit notes (12 events)", "12"),
                level("m2", "2", "a1_2", "a1", "Review PR (5 events)", "5"),
                level("r1", "2", "a1_2", "a1", "Run tests", "7"),
                level("s9", "3", "m2", "a1", "View PR (5 events)", "5"),
                // Named by the model: the same on every day.
                level("a2", "1", "", "a2", "Quarterly report", "0"),
                level("a2_2", "1", "", "a2", "Quarterly report", "0"),
                level("m3", "2", "a2_2", "a2", "Edit report (4 events)", "4"),
                // One piece: labelled by the whole theme's children already.
                level("a3", "1", "", "a3", "Plan sprint", "0"),
                level("m4", "2", "a3", "a3", "Edit plan (3 events)", "3"),
                // A piece with no children, nor events of its own, keeps its label.
                level("a4", "1", "", "a4", "Read mail", "0"),
                level("a4_2", "1", "", "a4", "Read mail", "0"),
                // A piece with no children is labelled by its own events, as an activity's bar is (decided by the
                // user 2026-11-29: it kept the whole theme's label while its tooltip's Contains was empty); one
                // with children by them.
                level("a5", "1", "", "a5", "Browse chrome and related sites +7", "0"),
                level("a5_2", "1", "", "a5", "Browse chrome and related sites +7", "0"),
                level("m5", "2", "a5_2", "a5", "Browse org chart (6 events)", "6"),
                // A named theme's piece with no children keeps its name.
                level("a2_3", "1", "", "a2", "Quarterly report", "0"));
        final Map<String, String> ownLabels = Map.of("a5", "View/Download Finance portal (5 events)", "a5_2",
                "Browse intranet (6 events)", "a2_3", "Edit report (2 events)");

        final List<List<String>> labelled = TimelineTables.piecesLabelled(rows, theme -> !"a2".equals(theme),
                ownLabels::get);

        assertThat(labelled).extracting(row -> row.getFirst(), row -> barLabel(row)).containsExactly(
                tuple("a1", "Edit notes, Build agent"), tuple("a1_2", "Run tests, Review PR"),
                tuple("m1", "Build agent (10 events)"), tuple("s3", "Edit notes (12 events)"),
                tuple("m2", "Review PR (5 events)"), tuple("r1", "Run tests"), tuple("s9", "View PR (5 events)"),
                tuple("a2", "Quarterly report"), tuple("a2_2", "Quarterly report"),
                tuple("m3", "Edit report (4 events)"), tuple("a3", "Plan sprint"),
                tuple("m4", "Edit plan (3 events)"), tuple("a4", "Read mail"), tuple("a4_2", "Read mail"),
                tuple("a5", "View/Download Finance portal (5 events)"), tuple("a5_2", "Browse org chart"),
                tuple("m5", "Browse org chart (6 events)"), tuple("a2_3", "Quarterly report"));
    }

    @Test
    void aPeriodsRowCountsTheEventsDuringItAndAPieceThoseInItsTime() {
        // Decided by the user 2026-11-29: a period's bar counts the events its events table lists (those naming it
        // in their periods), a piece of it drawn a day at a time those in the piece's time; other rows none.
        final Map<String, List<Long>> during = Map.of("pr1", List.of(at("09:00"), at("12:00"), at("23:30")));
        final List<List<String>> spans = List.of(List.of("pr1", "x"), List.of("s1", "y"));
        final List<List<String>> pieces = List.of(
                List.of("pr1", "pr1", "2026-11-19T09:00:00Z", "2026-11-19T12:00:00Z"),
                List.of("pr1_2", "pr1", "2026-11-19T12:00:01Z", "2026-11-19T23:59:59Z"),
                List.of("a1", "a1", "2026-11-19T09:00:00Z", "2026-11-19T12:00:00Z"));

        assertThat(TimelineTables.withDuring(spans, 0, -1, -1, during)).containsExactly(
                List.of("pr1", "x", "3"), List.of("s1", "y", ""));
        assertThat(TimelineTables.withDuring(pieces, 1, 2, 3, during)).extracting(List::getLast)
                .containsExactly("2", "1", "");
        assertThat(TimelineTables.withDuring(spans, 0, -1, -1, Map.of())).extracting(List::getLast)
                .containsExactly("", "");
    }

    @Test
    void piecesSharingACutsInstantGiveItToTheLaterPiece() {
        // The invariants audit (2026-11-30): a period cut at midnight ends where its next piece starts; an event at
        // that instant was counted in both (and the earlier test's pieces sidestepped it, a second apart).
        final Map<String, List<Long>> during = Map.of("pr1", List.of(at("09:00"), at("12:00"), at("23:30")));
        final List<List<String>> pieces = List.of(
                List.of("pr1", "pr1", "2026-11-19T09:00:00Z", "2026-11-19T12:00:00Z"),
                List.of("pr1_2", "pr1", "2026-11-19T12:00:00Z", "2026-11-19T23:30:00Z"));

        assertThat(TimelineTables.withDuring(pieces, 1, 2, 3, during)).extracting(List::getLast)
                .containsExactly("1", "2");

        // A child starting at the cut is under the later piece; one in neither under the last before it.
        final List<ActivityRow> rows = List.of(piece("a1", "2026-11-19T22:00:00Z", "2026-11-20T00:00:00Z"),
                piece("a1", "2026-11-20T00:00:00Z", "2026-11-20T01:00:00Z"),
                piece("a1", "2026-11-20T05:00:00Z", "2026-11-20T06:00:00Z"));
        final TimelineTables.Pieces of = TimelineTables.Pieces.of(rows);
        assertThat(of.covering("a1", Instant.parse("2026-11-20T00:00:00Z").toEpochMilli())).isEqualTo("a1_2");
        assertThat(of.covering("a1", Instant.parse("2026-11-19T23:59:00Z").toEpochMilli())).isEqualTo("a1");
        // The end of a piece the next doesn't start at is its own.
        assertThat(of.covering("a1", Instant.parse("2026-11-20T01:00:00Z").toEpochMilli())).isEqualTo("a1_2");
        assertThat(of.covering("a1", Instant.parse("2026-11-20T03:00:00Z").toEpochMilli())).isEqualTo("a1_2");
        assertThat(of.piece("a1_3").start()).isEqualTo(Instant.parse("2026-11-20T05:00:00Z").toEpochMilli());
        assertThat(of.piece("a9")).isNull();
    }

    @Test
    void cutsFollowTheClockAcrossDaylightSavingAndEachWeeksPiecesAreLabelledByItsMonday() {
        // Australia/Sydney's clocks went back an hour on 2026-04-05 and forward on 2026-10-04: a day's cut is its
        // midnight there (23 or 25 hours on), a week's its Monday's, and a piece's week column is the week it is
        // drawn in.
        final ZoneId sydney = ZoneId.of("Australia/Sydney");
        for (final String[] day : new String[][]{{"2026-04-04T12:00:00+11:00", "2026-04-05T00:00+11:00",
                "2026-04-06T00:00+10:00"}, {"2026-10-03T12:00:00+10:00", "2026-10-04T00:00+10:00",
                "2026-10-05T00:00+11:00"}}) {
            final long noon = OffsetDateTime.parse(day[0]).toInstant().toEpochMilli();
            final long midnight = OffsetDateTime.parse(day[1] + ":00").toInstant().toEpochMilli();
            final long next = OffsetDateTime.parse(day[2] + ":00").toInstant().toEpochMilli();
            assertThat(TimelineTables.Cut.DAY.next(noon, sydney)).isEqualTo(midnight);
            assertThat(TimelineTables.Cut.DAY.next(midnight, sydney)).isEqualTo(next);
            assertThat(next - midnight).isNotEqualTo(24 * 3_600_000L);
        }
        // Weeks over both changes: each piece within one week, labelled by its own Monday.
        for (final String from : List.of("2026-03-30T00:00:00+11:00", "2026-09-28T00:00:00+10:00")) {
            long at = OffsetDateTime.parse(from).toInstant().toEpochMilli();
            for (int week = 0; week < 3; week++) {
                final long to = TimelineTables.Cut.WEEK.next(at, sydney);
                final ZonedDateTime monday = Instant.ofEpochMilli(to).atZone(sydney);
                assertThat(monday.getDayOfWeek()).isEqualTo(DayOfWeek.MONDAY);
                assertThat(monday.toLocalTime()).isEqualTo(LocalTime.MIDNIGHT);
                assertThat(TimelineWindow.week(at, sydney)).isEqualTo(TimelineWindow.week(to - 1, sydney))
                        .isNotEqualTo(TimelineWindow.week(to, sydney));
                at = to;
            }
        }
    }

    // A level-1 row of an activity, from its start to its end.
    private static ActivityRow piece(final String activity, final String start, final String end) {
        final long from = Instant.parse(start).toEpochMilli();
        final long to = Instant.parse(end).toEpochMilli();
        return new ActivityRow(activity, activity, Instant.ofEpochMilli(from).atZone(ZoneOffset.UTC).toLocalDate(),
                from, to, to - from, List.of(), Map.of(), List.of(), List.of(), null, null, activity, false, null,
                null);
    }

    // A row of the levels table with the columns the labelling reads; the rest empty.
    private static List<String> level(final String id,
                                      final String level,
                                      final String parent,
                                      final String theme,
                                      final String barLabel,
                                      final String events) {
        final Map<String, String> values = Map.of("id", id, "level", level, "parent", parent, "theme", theme,
                "bar_label", barLabel, "events", events);
        return TimelineTables.LEVEL_COLUMNS.stream().map(column -> values.getOrDefault(column, "")).toList();
    }

    private static String barLabel(final List<String> row) {
        return row.get(TimelineTables.LEVEL_COLUMNS.indexOf("bar_label"));
    }

    private static long at(final String time) {
        return Instant.parse("2026-11-19T" + time + ":00Z").toEpochMilli();
    }
}
