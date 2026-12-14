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

import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerNode;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticIndexDoc;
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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/// Two Elastic Index docs over overlapping indices on one cluster, a narrow one naming one index and a wide one a
/// pattern covering it and another, as an Exchange Online doc and a combined Email doc might: the timeline,
/// compare_activity and the population screen read the wide one only, saying the narrow one was read there.
@SuppressWarnings("unchecked")
class TestE2eOverlappingSources extends AbstractE2eTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eOverlappingSources.class);
    private static final LocalDate FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 5, 4);
    private static final LocalDate WINDOW_TO = LocalDate.of(2026, 6, 1);
    private static final List<String> PEOPLE = List.of("p1", "p2", "p3", "p4");

    @Inject
    private ElasticIndexStore elasticIndexStore;

    private ElasticTestNode node;
    private String prefix;
    private DocRef narrow;
    private DocRef wide;

    @BeforeEach
    void seed() {
        node = ElasticTestNode.getOrSkip();
        prefix = ElasticTestNode.createIndexName("overlap");
        index(prefix + "-exchange", "mail.example", 1L);
        index(prefix + "-proxy", "intranet.example", 2L);
        final DocRef cluster = liveElasticCluster(node, "E2E overlap cluster " + prefix);
        narrow = doc("E2E overlap narrow " + prefix, prefix + "-exchange", cluster);
        wide = doc("E2E overlap wide " + prefix, prefix + "-*", cluster);
    }

    @AfterEach
    void removeTheIndices() {
        if (node != null && prefix != null) {
            node.deleteIndices(prefix + "-*");
        }
    }

    @Test
    void theTimelineReadsTheWiderDocOnceSayingTheNarrowerWasReadThere() {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("entity", "p1");
        arguments.put("time_from", "2026-05-11T00:00:00Z");
        arguments.put("time_to", "2026-05-16T00:00:00Z");
        arguments.put("time_zone", "UTC");
        arguments.put("user_field", "user.id");
        arguments.put("sources", List.of(narrow.getName(), wide.getName()));

        final Map<String, Object> result = json("activity_timeline", arguments);
        LOGGER.info(() -> "activity_timeline, overlapping sources: " + JsonUtil.writeValueAsString(result, true));

        assertThat((List<Map<String, Object>>) result.get("sources")).extracting(source -> source.get("index"))
                .containsExactly(wide.getName());
        assertThat((List<Map<String, Object>>) result.get("left_out")).singleElement().satisfies(left ->
                assertThat(left).containsEntry("index", narrow.getName()).containsEntry("why", "its indices are "
                                                                                               + "all among those of "
                                                                                               + wide.getName()
                                                                                               + ", read once "
                                                                                               + "there"));
        // Both indices' events read once: the wide doc's.
        assertThat(((Number) result.get("events_read")).longValue()).isEqualTo(2L * 5 * 8);
    }

    @Test
    void compareActivityReadsTheWiderDocOnceSayingTheNarrowerWasReadThere() {
        final Map<String, Object> result = json("compare_activity", args("person", "p1", "person_field", "user.id",
                "breadth_fields", List.of("destination.domain"), "window_from", WINDOW_FROM.toString(), "window_to",
                WINDOW_TO.minusDays(1).toString(), "baseline_from", FROM.toString(), "time_zone", "UTC",
                "peers", false, "sources", List.of(narrow.getName(), wide.getName())));
        LOGGER.info(() -> "compare_activity, overlapping sources: " + JsonUtil.writeValueAsString(result, true));

        assertThat(leftOut(result)).containsEntry(wide.getName(), null)
                .containsEntry(narrow.getName(), "its indices are all among those of " + wide.getName()
                                                 + ", read once there");
    }

    @Test
    void thePopulationScreenReadsTheWiderDocOnce() {
        final Map<String, Object> result = json("compare_activity", args("scope", "population", "window_from",
                WINDOW_FROM.toString(), "window_to", WINDOW_TO.minusDays(1).toString(), "baseline_from",
                FROM.toString(), "time_zone", "UTC", "person_field", "user.id", "sources", List.of(narrow.getName(),
                        wide.getName())));
        LOGGER.info(() -> "population screen, overlapping sources: " + JsonUtil.writeValueAsString(result, true));

        assertThat(leftOut(result)).containsEntry(wide.getName(), null)
                .containsEntry(narrow.getName(), "its indices are all among those of " + wide.getName()
                                                 + ", read once there");
    }

    // Each source's name and why it was left out (null where it was read).
    private static Map<String, Object> leftOut(final Map<String, Object> result) {
        final Map<String, Object> byName = new TreeMap<>();
        ((List<Map<String, Object>>) result.get("sources")).forEach(source ->
                byName.put(String.valueOf(source.get("index")), source.get("left_out")));
        return byName;
    }

    // An index of every person's weekday events, hourly from 09:00 to 16:00, to one destination, of one stream.
    private void index(final String name, final String destination, final long stream) {
        node.createIndex(name, """
                {"settings": {"number_of_shards": 1, "number_of_replicas": 0},
                 "mappings": {"properties": {
                  "@timestamp": {"type": "date"},
                  "user": {"properties": {"id": {"type": "keyword"}}},
                  "destination": {"properties": {"domain": {"type": "keyword"}}},
                  "StreamId": {"type": "long"},
                  "EventId": {"type": "long"}}}}""");
        final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
        long id = 0;
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
                continue;
            }
            for (final String person : PEOPLE) {
                for (int hour = 9; hour < 17; hour++) {
                    id++;
                    final ObjectNode doc = batch.addObject();
                    doc.put("_id", String.valueOf(id));
                    doc.put("@timestamp", date.atTime(hour, 15).toInstant(ZoneOffset.UTC).toString());
                    doc.putObject("user").put("id", person);
                    doc.putObject("destination").put("domain", destination);
                    doc.put("StreamId", stream);
                    doc.put("EventId", id);
                }
            }
        }
        node.bulkIndex(name, batch);
    }

    private DocRef doc(final String name, final String indexName, final DocRef cluster) {
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, name, templateFolder());
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField("@timestamp")
                .build()));
        return created.getDocRef();
    }
}
