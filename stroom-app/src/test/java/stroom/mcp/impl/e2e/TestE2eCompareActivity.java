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

package stroom.mcp.impl.e2e;

import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerNode;
import stroom.index.impl.IndexDocument;
import stroom.index.impl.IndexStore;
import stroom.index.impl.Indexer;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneIndexField;
import stroom.mcp.impl.McpTestClient;
import stroom.meta.api.MetaProperties;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Status;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.extraction.FieldValue;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;

/// `compare_activity` over `/mcp` on a real Stroom and Elasticsearch: one person's working days over 21 weeks among
/// colleagues and an always-on service account, their events quadrupling and three new destinations a day from a
/// known date; the same events in an Elastic Index (aggregated by ES|QL) and a Lucene index (by StroomQL), so both
/// query languages' aggregates are run as the tool writes them. Each finds the step within a few days of its date,
/// counts the new values, and both give the same daily profile. Peers need the people's Event XML, which the
/// timeline dataset generator writes; they are left out here (the index has no stream XML to read).
@SuppressWarnings("unchecked")
class TestE2eCompareActivity extends AbstractE2eTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eCompareActivity.class);
    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 5, 4);
    private static final LocalDate WINDOW_TO = LocalDate.of(2026, 6, 1);
    private static final LocalDate STEP = LocalDate.of(2026, 5, 11);
    private static final List<String> USUAL = List.of("intranet.example", "mail.example", "wiki.example");
    private static final int NEW_A_DAY = 3;

    @Inject
    private ElasticIndexStore elasticIndexStore;
    @Inject
    private IndexStore indexStore;
    @Inject
    private Indexer indexer;
    @Inject
    private MetaService metaService;
    @Inject
    private SecurityContext securityContext;

    private ElasticTestNode node;
    private String indexName;
    private String emptyName;

    @BeforeEach
    void setUpNode() {
        node = ElasticTestNode.getOrSkip();
        indexName = ElasticTestNode.createIndexName("compare-activity");
    }

    @AfterEach
    void removeTheIndex() {
        if (node != null && indexName != null) {
            node.deleteIndices(indexName);
        }
        if (node != null && emptyName != null) {
            node.deleteIndices(emptyName);
        }
    }

    @Test
    void theDefaultSourcesHoldingNoDocumentsInThePeriodAreLeftOutSayingWhy() {
        // Seen in user testing (2026-11-27): indexes holding no data at all were offered as sources.
        final DocRef held = elasticIndex(events(), stream());
        emptyName = ElasticTestNode.createIndexName("compare-activity-empty");
        node.createIndex(emptyName, """
                {"mappings": {"properties": {
                  "@timestamp": {"type": "date"},
                  "user": {"properties": {"id": {"type": "keyword"}}}}}}""");
        final DocRef cluster = liveElasticCluster(node, "E2E compare empty cluster " + emptyName);
        final ExplorerNode empty = create(ElasticIndexDoc.TYPE, "E2E compare empty " + emptyName, templateFolder());
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(empty.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(emptyName)
                .timeField("@timestamp")
                .build()));
        final ExplorerNode lucene = create(LuceneIndexDoc.TYPE, "E2E compare lucene empty", templateFolder());

        final Map<String, Object> result = json("compare_activity", args("person", "p1", "person_field", "user.id",
                "breadth_fields", List.of("destination.domain"), "window_from", WINDOW_FROM.toString(), "window_to",
                WINDOW_TO.minusDays(1).toString(), "baseline_from", FROM.toString(), "time_zone", ZONE.getId(),
                "peers", false));
        LOGGER.info(() -> "compare_activity, empty defaults: " + JsonUtil.writeValueAsString(result, true));

        final List<Map<String, Object>> sources = (List<Map<String, Object>>) result.get("sources");
        final Map<String, Object> byName = new TreeMap<>();
        sources.forEach(source -> byName.put(String.valueOf(source.get("index")), source.get("left_out")));
        assertThat(byName).containsEntry(held.getName(), null)
                .containsEntry(empty.getDocRef().getName(), "no documents in the period")
                .containsEntry(lucene.getDocRef().getName(), "no shards");
        assertThat((List<Map<String, Object>>) result.get("findings")).isNotEmpty();
    }

    @Test
    void aStepAndNewValuesAreFoundByBothQueryLanguagesAlike() {
        final List<Event> events = events();
        final long stream = stream();
        final DocRef elastic = elasticIndex(events, stream);
        final DocRef lucene = luceneIndex(events, stream);

        // Each call writes the same person's files: each is read before the next call.
        final Map<String, Object> viaEsql = compare(elastic, "user.id", "destination.domain");
        final Map<String, String> esqlDays = eventsByDay(viaEsql);
        final String esqlValues = file(viaEsql, 3);
        final Map<String, Object> viaStroomQl = compare(lucene, "UserId", "Destination");
        final Map<String, String> stroomQlDays = eventsByDay(viaStroomQl);
        final String stroomQlValues = file(viaStroomQl, 3);
        for (final Map<String, Object> result : List.of(viaEsql, viaStroomQl)) {
            LOGGER.info(() -> "compare_activity: " + JsonUtil.writeValueAsString(result, true));
            final List<Map<String, Object>> findings = (List<Map<String, Object>>) result.get("findings");
            assertThat(findings).as("findings").anySatisfy(finding -> {
                assertThat(finding).containsEntry("kind", "change").containsEntry("feature", "events");
                assertThat(Math.abs(ChronoUnit.DAYS.between(LocalDate.parse(String.valueOf(finding.get("window"))),
                        STEP))).isLessThanOrEqualTo(3);
            });
            assertThat(findings).anySatisfy(finding -> assertThat(String.valueOf(finding.get("feature")))
                    .startsWith("new:"));
            assertThat(String.valueOf(result.get("note"))).contains("never a conclusion about the person");
            assertThat((List<String>) result.get("flagged_days")).isNotEmpty();
        }
        assertThat(esqlDays).hasSize((int) ChronoUnit.DAYS.between(FROM, WINDOW_TO));
        assertThat(stroomQlDays).isEqualTo(esqlDays);
        // The planted numbers, by day in the person's zone: 2 an hour for 8 hours, 8 an hour from the step.
        assertThat(esqlDays).containsEntry("2026-05-08", "16").containsEntry("2026-05-12", String.valueOf(64
                                                                                                          + NEW_A_DAY))
                .containsEntry("2026-05-09", "0");
        assertThat(esqlValues).contains("destination.domain,48,45,0,new-2026-05-11-0.example; ");
        assertThat(stroomQlValues).contains("Destination,48,45,0,new-2026-05-11-0.example; ");
        // Each finding's workings in the JSON; explained on request from what the comparison scored.
        assertThat((List<Map<String, Object>>) viaStroomQl.get("findings")).anySatisfy(finding ->
                assertThat((Map<String, Object>) finding.get("workings")).containsKeys("baseline", "median",
                        "robust_z", "threshold", "guards"));
        final Map<String, Object> explained = json("compare_activity", args("person", "p1", "explain",
                Map.of("feature", "events")));
        LOGGER.info(() -> "compare_activity explain: " + JsonUtil.writeValueAsString(explained, true));
        assertThat(explained).containsEntry("feature", "events").containsEntry("flagged", true);
        assertThat((List<String>) explained.get("steps")).anySatisfy(step -> assertThat(step)
                .startsWith("Baseline: ")).anySatisfy(step -> assertThat(step).startsWith("Flagged: "));
    }

    @Test
    void aSkillsScoringIsAppliedAndNamedAndExplainUsesItsThreshold() {
        final DocRef elastic = elasticIndex(events(), stream());
        final ExplorerNode folder = folder("System/E2E Scoring " + Long.toHexString(System.nanoTime()));
        documentationDoc(folder, "SKILLS", """
                # Breadth review

                Reviews a person's breadth and new values only.

                ## Steps

                1. Compare:
                   ```json
                   {"tool": "compare_activity", "arguments": {"skill": "Breadth review", "person": "{person}"}}
                   ```

                ## Scoring

                - features: breadth, novelty
                - threshold: 4
                - quiet runs: off
                """);
        try {
            final Map<String, Object> result = json("compare_activity", args("skill", "Breadth review", "person",
                    "p1", "person_field", "user.id", "sources", List.of(elastic.getUuid()), "breadth_fields",
                    List.of("destination.domain"), "window_from", WINDOW_FROM.toString(), "window_to",
                    WINDOW_TO.minusDays(1).toString(), "baseline_from", FROM.toString(), "time_zone", ZONE.getId(),
                    "peers", false));
            LOGGER.info(() -> "compare_activity under a skill: " + JsonUtil.writeValueAsString(result, true));

            final List<Map<String, Object>> findings = (List<Map<String, Object>>) result.get("findings");
            // Volume isn't scored: the step in events is no finding; the new destinations are.
            assertThat(findings).noneSatisfy(finding -> assertThat(finding).containsEntry("feature", "events"));
            assertThat(findings).anySatisfy(finding -> assertThat(String.valueOf(finding.get("feature")))
                    .startsWith("new:"));
            final Map<String, Object> scoring = (Map<String, Object>) result.get("scoring");
            assertThat(scoring).containsEntry("profile", "the skill 'Breadth review'").containsEntry("threshold",
                    4.0);
            assertThat(String.valueOf(scoring.get("line"))).contains("threshold 4, not 3.5")
                    .contains("the guards always apply");
            assertThat(String.valueOf(result.get("notes"))).contains("Scoring line left out: '- quiet runs: off' "
                                                                     + "would change a guard");
            final Map<String, Object> explained = json("compare_activity", args("person", "p1", "explain",
                    Map.of("feature", "events")));
            assertThat(explained).containsEntry("flagged", false);
            assertThat((List<String>) explained.get("steps")).anySatisfy(step -> assertThat(step)
                    .contains("isn't scored under this profile")).anySatisfy(step -> assertThat(step)
                    .contains("the threshold of 4"));
        } finally {
            delete(folder.getDocRef());
        }
    }

    @Test
    void aSkillsWorkingHoursAreScoredAsTheEventsOutsideThemAndExplained() {
        final DocRef elastic = elasticIndex(events(), stream());
        final ExplorerNode folder = folder("System/E2E Working hours " + Long.toHexString(System.nanoTime()));
        documentationDoc(folder, "SKILLS", """
                # Hours review

                Reviews a person's hours only.

                ## Steps

                1. Compare:
                   ```json
                   {"tool": "compare_activity", "arguments": {"skill": "Hours review", "person": "{person}"}}
                   ```

                ## Scoring

                - features: rhythm
                - working hours: Mon-Fri 09:00-13:00
                """);
        try {
            final Map<String, Object> result = json("compare_activity", args("skill", "Hours review", "person",
                    "p1", "person_field", "user.id", "sources", List.of(elastic.getUuid()), "window_from",
                    WINDOW_FROM.toString(), "window_to", WINDOW_TO.minusDays(1).toString(), "baseline_from",
                    FROM.toString(), "time_zone", ZONE.getId(), "peers", false));
            LOGGER.info(() -> "compare_activity with working hours: " + JsonUtil.writeValueAsString(result, true));

            // p1 works 09:00-17:00 local: 2 events an hour from 13:00 outside the hours, 8 from the step.
            final List<Map<String, Object>> findings = (List<Map<String, Object>>) result.get("findings");
            assertThat(findings).anySatisfy(finding -> assertThat(finding).containsEntry("feature",
                    "outside_working_hours"));
            assertThat(String.valueOf(((Map<String, Object>) result.get("scoring")).get("line")))
                    .contains("events outside working hours Mon-Fri 09:00-13:00 scored as rhythm");
            final Map<String, Object> explained = json("compare_activity", args("person", "p1", "explain",
                    Map.of("feature", "outside_working_hours")));
            LOGGER.info(() -> "compare_activity explain: " + JsonUtil.writeValueAsString(explained, true));
            assertThat(explained).containsEntry("feature", "outside_working_hours").containsEntry("flagged", true);
            assertThat((List<String>) explained.get("steps")).anySatisfy(step -> assertThat(step)
                    .startsWith("Baseline: ").contains("8"));

            // A time not on the hour is counted to the minute: of p1's two events an hour (at :05 and :30), the
            // one at 13:30 is outside hours to 13:20, which by the hour alone (13:00-14:00 starts inside) it isn't.
            final ExplorerNode fineFolder = folder("System/E2E Working hours to the minute "
                                                   + Long.toHexString(System.nanoTime()));
            documentationDoc(fineFolder, "SKILLS", """
                    # Hours to the minute

                    Reviews a person's hours only.

                    ## Steps

                    1. Compare:
                       ```json
                       {"tool": "compare_activity", "arguments": {"skill": "Hours to the minute", "person": \
                    "{person}"}}
                       ```

                    ## Scoring

                    - features: rhythm
                    - working hours: Mon-Fri 09:00-13:20
                    """);
            try {
                final Map<String, Object> fine = json("compare_activity", args("skill", "Hours to the minute",
                        "person", "p1", "person_field", "user.id", "sources", List.of(elastic.getUuid()),
                        "window_from", WINDOW_FROM.toString(), "window_to", WINDOW_TO.minusDays(1).toString(),
                        "baseline_from", FROM.toString(), "time_zone", ZONE.getId(), "peers", false));
                LOGGER.info(() -> "compare_activity with working hours to the minute: "
                                  + JsonUtil.writeValueAsString(fine, true));
                assertThat(String.valueOf(((Map<String, Object>) fine.get("scoring")).get("line")))
                        .contains("events outside working hours Mon-Fri 09:00-13:20 scored as rhythm, the hours of "
                                  + "13:20 counted to the minute");
                final Map<String, Object> fineExplained = json("compare_activity", args("person", "p1", "explain",
                        Map.of("feature", "outside_working_hours")));
                LOGGER.info(() -> "compare_activity explain to the minute: "
                                  + JsonUtil.writeValueAsString(fineExplained, true));
                // 13:30, then 14:00-17:00's six: seven a weekday before the step, 35 a week, 5 a day (by the hour
                // alone six a weekday, 4.29 a day).
                assertThat(fineExplained).containsEntry("flagged", true);
                assertThat((List<String>) fineExplained.get("steps")).anySatisfy(step -> assertThat(step)
                        .startsWith("Baseline: ").contains(" 5;").doesNotContain("4.29"));
            } finally {
                delete(fineFolder.getDocRef());
            }

            // In a zone whose offset isn't a whole number of hours (Adelaide, half an hour behind Sydney, UTC+09:30
            // and +10:30 either side of daylight saving's end on 5 April) the hourly aggregate's hours start at half
            // past, so a time on the hour is counted to the minute too: p1's events there are at :35 and :00, 08:35
            // to 16:00; of them, 13:00 is outside hours to 13:00, which by the hour alone (12:30-13:30 starts
            // inside) it isn't.
            final ExplorerNode halfFolder = folder("System/E2E Working hours half hour zone "
                                                   + Long.toHexString(System.nanoTime()));
            documentationDoc(halfFolder, "SKILLS", """
                    # Hours in Adelaide

                    Reviews a person's hours only.

                    ## Steps

                    1. Compare:
                       ```json
                       {"tool": "compare_activity", "arguments": {"skill": "Hours in Adelaide", "person": \
                    "{person}"}}
                       ```

                    ## Scoring

                    - features: rhythm
                    - working hours: Mon-Fri 08:00-13:00
                    """);
            try {
                final Map<String, Object> half = json("compare_activity", args("skill", "Hours in Adelaide",
                        "person", "p1", "person_field", "user.id", "sources", List.of(elastic.getUuid()),
                        "window_from", WINDOW_FROM.toString(), "window_to", WINDOW_TO.minusDays(1).toString(),
                        "baseline_from", FROM.toString(), "time_zone", "Australia/Adelaide", "peers", false));
                LOGGER.info(() -> "compare_activity with working hours in a half hour zone: "
                                  + JsonUtil.writeValueAsString(half, true));
                assertThat(String.valueOf(half.get("notes"))).doesNotContain("offset from UTC");
                final Map<String, Object> halfExplained = json("compare_activity", args("person", "p1", "explain",
                        Map.of("feature", "outside_working_hours")));
                LOGGER.info(() -> "compare_activity explain in a half hour zone: "
                                  + JsonUtil.writeValueAsString(halfExplained, true));
                // 13:00, then 13:35-16:00's six: seven a weekday before the step, 35 a week, 5 a day (by the hour
                // alone six a weekday, 4.29 a day).
                assertThat(halfExplained).containsEntry("flagged", true);
                assertThat((List<String>) halfExplained.get("steps")).anySatisfy(step -> assertThat(step)
                        .startsWith("Baseline: ").contains(" 5;").doesNotContain("4.29"));
            } finally {
                delete(halfFolder.getDocRef());
            }
        } finally {
            delete(folder.getDocRef());
        }
    }

    @Test
    void aFeedJoiningTheSourceMidPeriodIsNoChangePointAndEachFeedsDaysAreListed() {
        // Everyone's events (the person's too) quadruple when a second feed joins the source: its laptops' events.
        final long desktops = stream("CMP-DESKTOPS");
        final long laptops = stream("CMP-LAPTOPS");
        final List<Event> events = new ArrayList<>();
        final List<Long> streams = new ArrayList<>();
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
                continue;
            }
            for (final String person : List.of("p1", "other0", "other1", "other2", "other3", "other4")) {
                for (int hour = 9; hour < 17; hour++) {
                    for (int i = 0; i < 2; i++) {
                        events.add(new Event(at(date, hour, 5 + 25 * i), person, USUAL.get((hour + i) % 3)));
                        streams.add(desktops);
                    }
                    if (!date.isBefore(STEP)) {
                        for (int i = 0; i < 6; i++) {
                            events.add(new Event(at(date, hour, 3 + 9 * i), person, USUAL.get((hour + i) % 3)));
                            streams.add(laptops);
                        }
                    }
                }
            }
        }
        final DocRef elastic = elasticIndex(events, streams::get);

        final Map<String, Object> result = compare(elastic, "user.id", "destination.domain");
        LOGGER.info(() -> "compare_activity, a feed joining: " + JsonUtil.writeValueAsString(result, true));

        final List<Map<String, Object>> findings = (List<Map<String, Object>>) result.get("findings");
        assertThat(findings).noneSatisfy(finding -> assertThat(finding).containsEntry("kind", "change")
                .containsEntry("feature", "events"));
        final String notes = String.valueOf(result.get("notes"));
        assertThat(notes).contains("feeds (by StreamId, each stream's feed from its meta): ")
                // The last weekday before the window's end.
                .contains(feedOf(desktops) + " " + FROM + " to " + WINDOW_TO.minusDays(3))
                .contains(feedOf(laptops) + " " + STEP + " to " + WINDOW_TO.minusDays(3))
                .contains("not scored, as feed " + feedOf(laptops) + " joined the source on " + STEP);
    }

    @Test
    void aFieldHeldOnlyFromMidPeriodIsNoWeekFindingRisingFromNothing() {
        // Decided by the user (2026-11-25): no one's events hold a destination before the step (a reprocessed
        // range's start, say), the person's activity the same throughout; distinct destinations rising from 0 there
        // is no finding, its weeks scored only over the days it is held, and the note says from when.
        final List<Event> events = new ArrayList<>();
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
                continue;
            }
            final boolean held = !date.isBefore(STEP);
            for (final String person : List.of("p1", "other0", "other1", "other2", "other3", "other4")) {
                for (int hour = 9; hour < 17; hour++) {
                    for (int i = 0; i < 2; i++) {
                        events.add(new Event(at(date, hour, 5 + 25 * i), person, held
                                ? USUAL.get((hour + i) % 3)
                                : null));
                    }
                }
            }
        }
        final DocRef elastic = elasticIndex(events, stream());

        final Map<String, Object> result = compare(elastic, "user.id", "destination.domain");
        LOGGER.info(() -> "compare_activity, a field held from mid-period: " + JsonUtil.writeValueAsString(result,
                true));

        final List<Map<String, Object>> findings = (List<Map<String, Object>>) result.get("findings");
        assertThat(findings).noneSatisfy(finding -> assertThat(String.valueOf(finding.get("feature")))
                .endsWith("destination.domain"));
        assertThat(String.valueOf(result.get("notes"))).contains("destination.domain is held only from " + STEP,
                "findings are scored only over the days it is held");
    }

    private Map<String, Object> compare(final DocRef index, final String personField, final String breadthField) {
        return json("compare_activity", args("person", "p1", "person_field", personField, "sources",
                List.of(index.getUuid()), "breadth_fields", List.of(breadthField), "window_from",
                WINDOW_FROM.toString(), "window_to", WINDOW_TO.minusDays(1).toString(), "baseline_from",
                FROM.toString(), "time_zone", ZONE.getId(), "peers", false));
    }

    // The profile's events column by date.
    private Map<String, String> eventsByDay(final Map<String, Object> result) {
        final Map<String, String> days = new TreeMap<>();
        final String profile = file(result, 0);
        List<String> header = null;
        for (final String line : profile.split("\n")) {
            // read_file numbers each line ("    12<TAB>...") under a heading line.
            final int tab = line.indexOf('\t');
            if (tab < 0) {
                continue;
            }
            final String row = line.substring(tab + 1);
            final List<String> cells = List.of(row.split(",", -1));
            if (header == null) {
                header = cells;
                continue;
            }
            if (cells.size() == header.size()) {
                days.put(cells.get(header.indexOf("date")), cells.get(header.indexOf("events")));
            }
        }
        return days;
    }

    private String file(final Map<String, Object> result, final int index) {
        final String path = ((List<String>) result.get("files")).get(index);
        return McpTestClient.text(client.call("read_file", args("path", path, "line_count", 1_000)));
    }

    // --------------------------------------------------------------------------------
    // The events

    private static List<Event> events() {
        final List<Event> events = new ArrayList<>();
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            final boolean weekday = date.getDayOfWeek() != DayOfWeek.SATURDAY
                                    && date.getDayOfWeek() != DayOfWeek.SUNDAY;
            for (int hour = 0; hour < 24; hour++) {
                events.add(new Event(at(date, hour, 0), "svc", "updates.example"));
            }
            if (!weekday) {
                continue;
            }
            for (int person = 0; person < 5; person++) {
                for (int hour = 9; hour < 17; hour++) {
                    events.add(new Event(at(date, hour, 10), "other" + person, USUAL.get(person % 3)));
                    events.add(new Event(at(date, hour, 40), "other" + person, USUAL.get((person + 1) % 3)));
                }
            }
            final int perHour = date.isBefore(STEP)
                    ? 2
                    : 8;
            for (int hour = 9; hour < 17; hour++) {
                for (int i = 0; i < perHour; i++) {
                    events.add(new Event(at(date, hour, 5 + 50 * i / perHour), "p1",
                            USUAL.get((hour + i) % 3)));
                }
            }
            if (!date.isBefore(STEP)) {
                for (int i = 0; i < NEW_A_DAY; i++) {
                    events.add(new Event(at(date, 12, 55), "p1", "new-" + date + "-" + i + ".example"));
                }
            }
        }
        return events;
    }

    private static Instant at(final LocalDate date, final int hour, final int minute) {
        return date.atStartOfDay(ZONE).plusHours(hour).plusMinutes(minute).toInstant();
    }

    private DocRef elasticIndex(final List<Event> events, final long stream) {
        return elasticIndex(events, i -> stream);
    }

    // The events in an Elastic Index, each with the stream given for its place.
    private DocRef elasticIndex(final List<Event> events, final IntFunction<Long> streamOf) {
        node.createIndex(indexName, """
                {"mappings": {"properties": {
                  "@timestamp": {"type": "date"},
                  "user": {"properties": {"id": {"type": "keyword"}}},
                  "destination": {"properties": {"domain": {"type": "keyword"}}},
                  "StreamId": {"type": "long"},
                  "EventId": {"type": "long"}}}}""");
        for (int from = 0; from < events.size(); from += 5_000) {
            final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
            for (int i = from; i < Math.min(events.size(), from + 5_000); i++) {
                final Event event = events.get(i);
                final ObjectNode doc = JsonUtil.getMapper().createObjectNode();
                doc.put("_id", String.valueOf(i));
                doc.put("@timestamp", event.time().toString());
                doc.putObject("user").put("id", event.person());
                if (event.destination() != null) {
                    doc.putObject("destination").put("domain", event.destination());
                }
                doc.put("StreamId", streamOf.apply(i));
                doc.put("EventId", i + 1);
                batch.add(doc);
            }
            node.bulkIndex(indexName, batch);
        }
        final DocRef cluster = liveElasticCluster(node, "E2E compare cluster " + indexName);
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, "E2E compare " + indexName, templateFolder());
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField("@timestamp")
                .build()));
        return created.getDocRef();
    }

    private DocRef luceneIndex(final List<Event> events, final long stream) {
        final String name = "E2E compare lucene " + Long.toHexString(System.nanoTime());
        final ExplorerNode created = create(LuceneIndexDoc.TYPE, name, templateFolder());
        final LuceneIndexField streamId = LuceneIndexField.createIdField("StreamId");
        final LuceneIndexField eventId = LuceneIndexField.createIdField("EventId");
        final LuceneIndexField eventTime = LuceneIndexField.builder().fldName("EventTime").fldType(FieldType.DATE)
                .analyzerType(AnalyzerType.ALPHA_NUMERIC).indexed(true).stored(true).build();
        final LuceneIndexField userId = keyword("UserId");
        final LuceneIndexField destination = keyword("Destination");
        final LuceneIndexDoc doc = asUser(admin, () -> {
            indexStore.writeDocument(indexStore.readDocument(created.getDocRef()).copy()
                    .fields(List.of(streamId, eventId, eventTime, userId, destination))
                    .timeField("EventTime")
                    .volumeGroupName("Default Volume Group")
                    .build());
            return indexStore.readDocument(created.getDocRef());
        });
        final IndexShardKey key = IndexShardKey.createKey(doc);
        securityContext.asProcessingUser(() -> {
            for (int i = 0; i < events.size(); i++) {
                final Event event = events.get(i);
                final IndexDocument document = new IndexDocument();
                document.add(new FieldValue(streamId, ValLong.create(stream)));
                document.add(new FieldValue(eventId, ValLong.create(i + 1)));
                document.add(new FieldValue(eventTime, ValDate.create(event.time().toEpochMilli())));
                document.add(new FieldValue(userId, ValString.create(event.person())));
                document.add(new FieldValue(destination, ValString.create(event.destination())));
                indexer.addDocument(key, document);
            }
        });
        flushIndexShards();
        return created.getDocRef();
    }

    private static LuceneIndexField keyword(final String name) {
        return LuceneIndexField.builder().fldName(name).fldType(FieldType.TEXT).analyzerType(AnalyzerType.KEYWORD)
                .caseSensitive(true).indexed(true).stored(true).build();
    }

    private long stream() {
        return stream("COMPARE-E2E");
    }

    // A stream of a feed of its own, named from the prefix.
    private long stream(final String prefix) {
        final List<Long> id = new ArrayList<>();
        final String feed = prefix + "-" + Long.toHexString(System.nanoTime()).toUpperCase(Locale.ROOT);
        asUser(admin, () -> id.add(metaService.create(MetaProperties.builder()
                .feedName(feed)
                .typeName(StreamTypeNames.EVENTS)
                .createMs(Instant.now().toEpochMilli())
                .build(), Status.UNLOCKED).getId()));
        return id.getFirst();
    }


    // The feed of a stream made here.
    private String feedOf(final long stream) {
        return asUser(admin, () -> metaService.getMeta(stream).getFeedName());
    }


    // --------------------------------------------------------------------------------


    /// One event.
    ///
    /// @param time        Its time.
    /// @param person      Its person id.
    /// @param destination Its destination, or null where the event holds none.
    private record Event(Instant time, String person, String destination) {

    }
}
