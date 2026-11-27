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

import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.sequence.InMemoryKeyStreams;
import stroom.ai.impl.tools.timeline.EventChains;
import stroom.ai.impl.tools.timeline.EventChains.Chain;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/// A population screen's staging chain counts from a skill's `## Event chains` ([ScreenChains]): a day pre-filter
/// from each person's event types a day, then their steps' events read in order, counted a day.
class TestScreenChains {

    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate DAY = LocalDate.of(2026, 5, 13);
    private static final DocRef ENDPOINT = new DocRef(ElasticIndexDoc.TYPE, "endpoint-uuid", "Endpoint");
    private static final ScreenRoles.TypeFields TYPED = new ScreenRoles.TypeFields("event.action", null, null);
    private static final Chain STAGING = EventChains.parse(
            "- Endpoint: chain collect -> package -> upload within 1h").chains().getFirst();
    private static final String FEATURE = STAGING.feature();

    private final InMemoryKeyStreams streams = new InMemoryKeyStreams();
    private final List<Map<String, String>> rows = new ArrayList<>();
    private List<Map<String, Object>> events;

    @BeforeEach
    void setUp() {
        events = streams.add(ENDPOINT, "@timestamp", Map.of("@timestamp", "date", "user.id", "keyword",
                "event.action", "keyword"));
    }

    @Test
    void chainsInOrderWithinTheWindowAreCountedADayAndOthersAreNot() {
        // In order twice in the day: two chains.
        add("inorder", "collect", "10:00", "package", "10:20", "upload", "10:40",
                "collect", "14:00", "package", "14:10", "upload", "14:50");
        // Every step in the day, but the last before the first: ruled out by the day's times, never read.
        add("reversed", "upload", "09:00", "package", "09:10", "collect", "09:20");
        // Past the day's pre-filter (its times allow an order) but no chain in order within the hour.
        add("scattered", "collect", "09:00", "upload", "09:10", "package", "09:30", "collect", "12:00",
                "upload", "13:00");
        // In order, but over the hour: ruled out by the day's times too.
        add("slow", "collect", "09:00", "package", "09:30", "upload", "10:30");
        add("other", "browse", "09:00");

        final ScreenChains.Counts counts = ScreenChains.count(List.of(STAGING), read(), people(), streams);

        assertThat(counts.features("inorder")).containsOnlyKeys(FEATURE);
        assertThat(counts.features("inorder").get(FEATURE)).containsExactly(Map.entry(DAY, 2.0));
        for (final String person : List.of("reversed", "scattered", "slow", "other", "never seen")) {
            // Counted, none: the feature is there, every day 0.
            assertThat(counts.features(person)).as(person).containsOnlyKeys(FEATURE);
            assertThat(counts.features(person).get(FEATURE)).as(person).isEmpty();
        }
        // Only those past the pre-filter were read.
        assertThat(streams.scanned()).singleElement().satisfies(side -> assertThat(side.terms().getFirst())
                .containsExactlyInAnyOrder("inorder", "scattered"));
        assertThat(counts.notes()).singleElement().asString()
                .startsWith("Endpoint: the skill's chains (Endpoint: chain collect -> package -> upload within 1h) "
                            + "counted a day for everyone screened, a daily feature each: a day's event types ruled "
                            + "them out for all but 2 people, whose steps' events were read in order (");
    }

    @Test
    void aChainRunningPastMidnightIsCountedOnItsFirstDay() {
        add("late", "collect", "23:40", "package", "23:50");
        events.add(event("late", "upload", DAY.plusDays(1), "00:20"));
        rows.add(row("late", DAY.plusDays(1), "upload", "00:20", "00:20"));

        final ScreenChains.Counts counts = ScreenChains.count(List.of(STAGING), read(), people(), streams);

        assertThat(counts.features("late").get(FEATURE)).containsExactly(Map.entry(DAY, 1.0));
    }

    @Test
    void theDayPreFilterNeedsEveryStepInAnOrderItsTimesAllow() {
        final List<Map<String, String>> inOrder = List.of(own(DAY, "collect", "10:00", "10:00"),
                own(DAY, "package", "10:20", "10:20"), own(DAY, "upload", "10:40", "10:40"));
        final List<Map<String, String>> reversed = List.of(own(DAY, "collect", "10:40", "10:40"),
                own(DAY, "package", "10:20", "10:20"), own(DAY, "upload", "10:00", "10:00"));
        final List<Map<String, String>> missing = List.of(own(DAY, "collect", "10:00", "10:00"),
                own(DAY, "upload", "10:40", "10:40"));
        final List<Map<String, String>> tooFar = List.of(own(DAY, "collect", "08:00", "08:00"),
                own(DAY, "package", "10:20", "10:20"), own(DAY, "upload", "10:40", "10:40"));
        final List<Map<String, String>> broken = List.of(own(null, "collect", "10:00", "10:00"),
                own(DAY, "package", "not a time", "10:20"));

        assertThat(days(inOrder)).containsExactly(DAY);
        assertThat(days(reversed)).isEmpty();
        assertThat(days(missing)).isEmpty();
        assertThat(days(tooFar)).isEmpty();
        assertThat(days(broken)).isEmpty();
        assertThat(days(List.of())).isEmpty();
    }

    @Test
    void aSkillWithoutChainsGivesNoFeatureAndASourceThatCantBeScannedIsSaid() {
        add("inorder", "collect", "10:00", "package", "10:20", "upload", "10:40");

        // No chain for the source (none in the skill, or another source's): nothing counted, nothing said.
        assertThat(ScreenChains.forSource(List.of(), "Endpoint")).isEmpty();
        assertThat(ScreenChains.forSource(List.of(STAGING), "Proxy")).isEmpty();
        assertThat(ScreenChains.forSource(List.of(STAGING, STAGING), "endpoint")).containsExactly(STAGING);
        assertThat(ScreenChains.Counts.NONE.features("inorder")).isEmpty();
        assertThat(ScreenChains.Counts.NONE.notes()).isEmpty();

        // No Elasticsearch to scan, or no event types to read: not counted, and said.
        final ScreenChains.Counts noScan = ScreenChains.count(List.of(STAGING), read(), people(), null);
        final ScreenChains.Counts untyped = ScreenChains.count(List.of(STAGING), read(
                new ScreenRoles.TypeFields(null, null, null), Instant.now().plusSeconds(60)), people(), streams);

        assertThat(noScan.features("inorder")).isEmpty();
        assertThat(noScan.notes()).singleElement().asString().contains("aren't counted: counting a chain in order "
                                                                       + "reads each of its events");
        assertThat(untyped.features("inorder")).isEmpty();
        assertThat(untyped.notes()).singleElement().asString().contains("has no event type field");
        assertThat(streams.scanned()).isEmpty();
    }

    @Test
    void peopleWhoseEventsWerentAllReadHaveNoChainFeatureRatherThanTooFew() {
        add("inorder", "collect", "10:00", "package", "10:20", "upload", "10:40");
        add("again", "collect", "10:00", "package", "10:20", "upload", "10:40");

        // The time limit already past: the scan reads nothing.
        final ScreenChains.Counts counts = ScreenChains.count(List.of(STAGING), read(TYPED, Instant.now()
                .minusSeconds(1)), people(), streams);

        assertThat(counts.features("inorder")).isEmpty();
        assertThat(counts.features("again")).isEmpty();
        // Someone the pre-filter ruled out is still counted: none.
        assertThat(counts.features("other")).containsOnlyKeys(FEATURE);
        assertThat(counts.notes()).singleElement().asString()
                .contains("2 of them have no chain feature, as not all their events were read (2 not reached (the "
                          + "time limit)): again, inorder.");
    }

    @Test
    void aStepMatchesItsTypeIgnoringCaseOrTheSchemasElementAndAction() {
        final ScreenRoles.TypeFields schema = new ScreenRoles.TypeFields(null, "Element", "Action");

        assertThat(ScreenChains.matches("Upload", TYPED, List.of("upload"))).isTrue();
        assertThat(ScreenChains.matches("Upload", TYPED, List.of("download"))).isFalse();
        assertThat(ScreenChains.matches("Upload", TYPED, List.of())).isFalse();
        assertThat(ScreenChains.matches("Process/Create", schema, List.of("Process", "Create"))).isTrue();
        assertThat(ScreenChains.matches("Process/Create", schema, List.of("Process", "Terminate"))).isFalse();
        assertThat(ScreenChains.matches("Process/Create", schema, List.of("Process"))).isFalse();
        assertThat(ScreenChains.matches("Process", schema, List.of("process", "Terminate"))).isTrue();
        assertThat(ScreenChains.isChain(FEATURE)).isTrue();
        assertThat(ScreenChains.isChain("events")).isFalse();
        assertThat(ActivityScoring.label(FEATURE))
                .isEqualTo("Chains completed (collect -> package -> upload within 1h)");
        assertThat(ScoringProfile.group(FEATURE)).isEqualTo("volume");
    }

    // A person's events on DAY, given as type then local time pairs, both as the index holds them and as the day's
    // aggregate by type gives them.
    private void add(final String person, final String... typesAndTimes) {
        final Map<String, String[]> byType = new LinkedHashMap<>();
        for (int i = 0; i < typesAndTimes.length; i += 2) {
            final String type = typesAndTimes[i];
            final String time = typesAndTimes[i + 1];
            events.add(event(person, type, DAY, time));
            byType.merge(type, new String[]{time, time}, (a, b) -> new String[]{a[0].compareTo(b[0]) <= 0
                    ? a[0]
                    : b[0], a[1].compareTo(b[1]) >= 0
                    ? a[1]
                    : b[1]});
        }
        byType.forEach((type, times) -> rows.add(row(person, DAY, type, times[0], times[1])));
    }

    private static Map<String, Object> event(final String person,
                                             final String type,
                                             final LocalDate date,
                                             final String time) {
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("@timestamp", instant(date, time).toEpochMilli());
        event.put("user.id", person);
        event.put("event.action", type);
        return event;
    }

    // A row of the aggregate by person (g0), the day and the type.
    private static Map<String, String> row(final String person,
                                           final LocalDate date,
                                           final String type,
                                           final String first,
                                           final String last) {
        final Map<String, String> row = new LinkedHashMap<>();
        row.put(AggregateQuery.groupColumn(0), person);
        row.put(AggregateQuery.BUCKET_COLUMN, date.toString());
        row.put(AggregateQuery.groupColumn(1), type);
        row.put(ActivityProfiles.EVENTS, "1");
        row.put(ActivityProfiles.FIRST, instant(date, first).toString());
        row.put(ActivityProfiles.LAST, instant(date, last).toString());
        return row;
    }

    // A row of one person's aggregate (the person taken out), as the pre-filter reads it.
    private static Map<String, String> own(final LocalDate date,
                                           final String type,
                                           final String first,
                                           final String last) {
        final Map<String, String> row = new TreeMap<>();
        if (date != null) {
            row.put(AggregateQuery.BUCKET_COLUMN, date.toString());
        }
        row.put(AggregateQuery.groupColumn(0), type);
        row.put(ActivityProfiles.FIRST, first.contains(":") && first.length() == 5
                ? instant(DAY, first).toString()
                : first);
        row.put(ActivityProfiles.LAST, instant(DAY, last).toString());
        return row;
    }

    private static SortedSet<LocalDate> days(final List<Map<String, String>> own) {
        return ScreenChains.candidateDays(List.of(STAGING), TYPED, own, ZONE);
    }

    private static Instant instant(final LocalDate date, final String time) {
        return date.atTime(LocalTime.parse(time)).atZone(ZONE).toInstant();
    }

    private PopulationScreen.People people() {
        final Map<String, Table> tables = new LinkedHashMap<>();
        tables.put(ScreenChains.AGGREGATE, new Table(rows, false, 1, List.of(), null));
        return PopulationScreen.people(tables);
    }

    private static ScreenChains.Read read() {
        return read(TYPED, Instant.now().plusSeconds(60));
    }

    private static ScreenChains.Read read(final ScreenRoles.TypeFields types, final Instant deadline) {
        return new ScreenChains.Read("Endpoint", ENDPOINT, true, "user.id", types, Map.of(),
                DAY.minusDays(30).atStartOfDay(ZONE).toInstant(), DAY.plusDays(5).atStartOfDay(ZONE).toInstant(),
                ZONE, deadline, () -> false);
    }
}
