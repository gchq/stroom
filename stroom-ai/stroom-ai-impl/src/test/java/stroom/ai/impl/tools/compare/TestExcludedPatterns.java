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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.tools.compare.ActivityProfiles.Fields;
import stroom.ai.impl.tools.compare.ActivityProfiles.Scope;
import stroom.ai.impl.tools.compare.ActivityScoring.Scored;
import stroom.ai.impl.tools.compare.ActivityScoring.SourceData;
import stroom.ai.impl.tools.compare.ActivityScoring.Spec;
import stroom.ai.impl.tools.compare.ActivityScoring.Unit;
import stroom.ai.impl.tools.compare.AggregateQuery.Kind;
import stroom.ai.impl.tools.compare.AggregateQuery.Metric;
import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.instructions.InstructionRules.ExclusionRule;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// Exclusions watched: each excluded pattern's own days aggregated and scored as any other feature, so one that
/// departs from its own baseline is a finding, never hidden by the exclusion.
class TestExcludedPatterns {

    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 5, 4);
    private static final LocalDate WINDOW_TO = LocalDate.of(2026, 6, 1);
    private static final LocalDate STEP = LocalDate.of(2026, 5, 11);
    private static final Scope SCOPE = new Scope(CompareFixtures.PERSON_FIELD, List.of("p1"));
    private static final ExclusionRule PREFIX = new ExclusionRule("Beacon", "https://telemetry.example.net/*",
            "/Security");
    private static final ExclusionRule EXACT = new ExclusionRule("View", "https://news.example.org/ping",
            "/Security");
    private static final Instant START = FROM.atStartOfDay(ZONE).toInstant();
    private static final Instant END = WINDOW_TO.atStartOfDay(ZONE).toInstant();

    @Test
    void aLineIsOneAggregateByDayAndTypeAtItsObjectOrUnderItsPrefix() {
        final ExcludedPatterns.Plan plan = ExcludedPatterns.plan(List.of(target(List.of(PREFIX, EXACT))), START,
                END);

        assertThat(plan.notes()).isEmpty();
        final AggregateQuery prefix = plan.queries().getFirst();
        assertThat(prefix.prefixes()).containsExactly(Map.entry("url.full", "https://telemetry.example.net/"));
        assertThat(prefix.filters()).containsOnlyKeys(CompareFixtures.PERSON_FIELD);
        assertThat(prefix.groups()).containsExactly("event.code");
        assertThat(prefix.metrics()).extracting(Metric::kind).containsExactly(Kind.COUNT, Kind.DISTINCT,
                Kind.MIN_TIME, Kind.MAX_TIME);
        final AggregateQuery exact = plan.queries().get(1);
        assertThat(exact.prefixes()).isEmpty();
        assertThat(exact.filters()).containsEntry("url.full", List.of("https://news.example.org/ping"));
        assertThat(exact.metrics()).extracting(Metric::kind).containsExactly(Kind.COUNT, Kind.MIN_TIME,
                Kind.MAX_TIME);
        assertThat(AggregateText.esql(prefix, null)).contains("STARTS_WITH(`url.full`, "
                                                              + "\"https://telemetry.example.net/\")");
    }

    @Test
    void aSourceWithNoTypeOrObjectFieldOrTooManyLinesSaysWhatIsntWatched() {
        final List<ExclusionRule> many = IntStream.range(0, ExcludedPatterns.MAX_LINES + 2)
                .mapToObj(i -> new ExclusionRule("View", "https://x.example/" + i, "/"))
                .toList();

        final ExcludedPatterns.Plan plan = ExcludedPatterns.plan(List.of(
                new ExcludedPatterns.Target(CompareFixtures.SOURCE, SCOPE, List.of(PREFIX), null, "url.full"),
                new ExcludedPatterns.Target(CompareFixtures.SOURCE, SCOPE, List.of(PREFIX), "event.code", null),
                target(many), target(List.of())), START, END);

        assertThat(plan.notes()).containsExactly(
                "Proxy: its ## Exclusions lines aren't watched: it has no event type field to count them by.",
                "Proxy: its ## Exclusions lines aren't watched: it has no object field to count them by.",
                "Proxy: only the first 10 of its 12 ## Exclusions lines are watched.");
        assertThat(plan.watched()).hasSize(ExcludedPatterns.MAX_LINES).allMatch(watched -> watched.source() == 2);
        assertThat(ExcludedPatterns.plan(null, START, END).watched()).isEmpty();
    }

    @Test
    void aLinesRowsOfItsTypeWhateverTheCaseAreItsDailyFeatures() {
        final Table table = new Table(List.of(
                row("2026-05-12", "beacon", "30", "4", "2026-05-11T22:00:00Z", "2026-05-12T07:00:00Z"),
                row("2026-05-12", "BEACON", "10", "2", "2026-05-11T21:30:00Z", "2026-05-12T06:00:00Z"),
                row("2026-05-12", "View", "99", "9", "2026-05-11T20:00:00Z", "2026-05-12T09:00:00Z"),
                row("not a date", "Beacon", "5", "1", "", ""),
                row("2026-05-13", "Beacon", "x", "", "", "garbled")), false, 1, List.of(), "q");

        final Map<String, SortedMap<LocalDate, Double>> features = ExcludedPatterns.features(PREFIX, table, ZONE);

        final String name = "Beacon: https://telemetry.example.net/*";
        assertThat(features).containsOnlyKeys(ExcludedPatterns.EVENTS + name, ExcludedPatterns.OBJECTS + name,
                ExcludedPatterns.FIRST + name, ExcludedPatterns.LAST + name);
        final LocalDate day = LocalDate.of(2026, 5, 12);
        assertThat(features.get(ExcludedPatterns.EVENTS + name)).containsEntry(day, 40.0)
                .containsEntry(LocalDate.of(2026, 5, 13), 0.0);
        assertThat(features.get(ExcludedPatterns.OBJECTS + name)).containsEntry(day, 6.0);
        // 21:30 UTC is 07:30 in Sydney (AEST in May); 07:00 UTC is 17:00. The day with no times has none.
        assertThat(features.get(ExcludedPatterns.FIRST + name)).containsExactly(Map.entry(day, 450.0));
        assertThat(features.get(ExcludedPatterns.LAST + name)).containsExactly(Map.entry(day, 1_020.0));
        assertThat(ExcludedPatterns.features(EXACT, table, ZoneOffset.UTC)).doesNotContainKey(
                ExcludedPatterns.OBJECTS + "View: https://news.example.org/ping");
    }

    @Test
    void aBurstOfAnExcludedPatternIsAFindingOfItsOwnAndItsHoursAreScoredOnlyOnItsDays() {
        final CompareFixtures fixtures = new CompareFixtures(ZONE);
        for (int i = 0; i < 10; i++) {
            fixtures.workdays("other" + i, FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of());
        }
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            fixtures.hours("svc", date, 0, 24, 1, Map.of());
        }
        fixtures.workdays("p1", FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of());
        // The beacon: two an hour at one URL until the step, then twenty an hour at many.
        fixtures.workdays("p1", FROM, WINDOW_TO, 9, 17, date -> date.isBefore(STEP)
                ? 2
                : 20, date -> Map.of("event.code", "Beacon", "url.full", "https://telemetry.example.net/"
                                                                        + (date.isBefore(STEP)
                ? "ping"
                : date.toString())));
        final ExcludedPatterns.Plan plan = ExcludedPatterns.plan(List.of(target(List.of(PREFIX))), START, END);
        final List<Table> tables = fixtures.aggregates().run(plan.queries(), fixtures.context());
        final SourceData data = fixtures.data("p1", new Fields(List.of(), List.of()), FROM, WINDOW_TO, List.of());
        final List<String> notes = new ArrayList<>();

        final SourceData watched = ExcludedPatterns.apply(plan, tables, List.of(data), ZONE, notes).getFirst();
        final Scored scored = ActivityScoring.score(new Spec(FROM, WINDOW_FROM, WINDOW_FROM, WINDOW_TO, Unit.WEEK,
                List.of(), ZONE), watched);

        assertThat(notes).isEmpty();
        final String name = "Beacon: https://telemetry.example.net/*";
        assertThat(scored.findings()).anySatisfy(finding -> {
            assertThat(finding.feature()).isEqualTo(ExcludedPatterns.EVENTS + name);
            assertThat(finding.evidence()).contains("Events left out by the excluded pattern '" + name + "'");
            assertThat(finding.alternative()).contains("which the timeline leaves out");
        });
        // A weekend has no beacon, so no first time: absent, not midnight.
        assertThat(scored.features().get(ExcludedPatterns.FIRST + name)).doesNotContainKey(LocalDate.of(2026, 5,
                9));
        assertThat(scored.features().get(ExcludedPatterns.EVENTS + name)).containsEntry(LocalDate.of(2026, 5, 9),
                0.0);
    }

    @Test
    void aCutShortAggregateIsSaidAndWordingNamesTheLine() {
        final ExcludedPatterns.Plan plan = ExcludedPatterns.plan(List.of(target(List.of(EXACT))), START, END);
        final SourceData data = new SourceData("Proxy", "by person id", new Fields(List.of(), List.of()),
                new TreeMap<>(), new TreeMap<>(), Map.of(), Set.of(),
                new TreeMap<>(), null);
        final List<String> notes = new ArrayList<>();

        ExcludedPatterns.apply(plan, List.of(new Table(List.of(), true, 1, List.of(), "q")), List.of(data), ZONE,
                notes);

        assertThat(notes).containsExactly("Proxy: the excluded pattern 'View: https://news.example.org/ping' was cut "
                                          + "short at 10000 rows a month: approximate.");
        assertThat(ExcludedPatterns.label(ExcludedPatterns.OBJECTS + "a: b*")).isEqualTo(
                "Distinct objects under the excluded pattern 'a: b*'");
        assertThat(ExcludedPatterns.label(ExcludedPatterns.LAST + "a: b")).startsWith("Last event of the day");
        assertThat(ExcludedPatterns.alternative(ExcludedPatterns.EVENTS + "a: b", -1)).contains("no longer matches");
        assertThat(ExcludedPatterns.minimum(ExcludedPatterns.EVENTS + "a: b")).isEqualTo(10);
        assertThat(ExcludedPatterns.minimum(ExcludedPatterns.OBJECTS + "a: b")).isEqualTo(1);
        assertThat(ExcludedPatterns.isExcluded("events")).isFalse();
        assertThat(ExcludedPatterns.isExcluded(null)).isFalse();
    }

    private static ExcludedPatterns.Target target(final List<ExclusionRule> lines) {
        return new ExcludedPatterns.Target(CompareFixtures.SOURCE, SCOPE, lines, "event.code", "url.full");
    }

    private static Map<String, String> row(final String day,
                                           final String type,
                                           final String events,
                                           final String objects,
                                           final String first,
                                           final String last) {
        return Map.of(AggregateQuery.BUCKET_COLUMN, day, AggregateQuery.groupColumn(0), type, "events", events,
                "objects", objects, "first", first, "last", last);
    }
}
