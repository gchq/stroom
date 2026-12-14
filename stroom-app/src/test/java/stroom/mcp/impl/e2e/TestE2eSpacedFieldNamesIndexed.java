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
import stroom.mcp.impl.McpTestClient;
import stroom.meta.api.MetaProperties;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Status;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.json.JsonUtil;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// Record field names holding white space through the survey, then searched in an index (decided by the user
/// 2026-12-13), with the REAL tools on a real Stroom and Elasticsearch: an aggregated feed whose source type field is
/// a padded, double-spaced JSON key, surveyed and its source types recorded under the field's normalised name; and
/// an index whose fields' names hold spaces (as Data names of spaced record fields index), searched with
/// search_events and with sequence_query, whose review query selects the spaced fields by reference, so each row
/// holds their values, not their names as text.
///
/// The node is [ElasticTestNode]'s (`STROOM_TEST_ELASTIC_URL`): skipped without one unless
/// `STROOM_TEST_ELASTIC_REQUIRED=true`. The index made there is removed after the test.
@SuppressWarnings("unchecked")
class TestE2eSpacedFieldNamesIndexed extends AbstractE2eTest {

    private static final String STAMP = String.valueOf(System.currentTimeMillis() % 100_000);
    private static final String T0 = "2026-01-01T10:00:";
    private static final String BODY = """
            {"settings": {"number_of_shards": 1, "number_of_replicas": 0},
             "mappings": {"properties": {
               "event time": {"type": "date"}, "User Name": {"type": "keyword"}, "Host Name": {"type": "keyword"},
               "Event Action": {"type": "keyword"}, "StreamId": {"type": "long"}, "EventId": {"type": "long"}}}}""";
    private static final Pattern RESULTS_PATH = Pattern.compile("The results are in (\\S+\\.md)\\.");

    @Inject
    private ElasticIndexStore elasticIndexStore;
    @Inject
    private MetaService metaService;

    private ElasticTestNode node;
    private String indexName;

    @AfterEach
    void removeTheIndex() {
        if (node != null && indexName != null) {
            node.deleteIndices(indexName);
        }
    }

    @Test
    void anAggregatedFeedsSpacedSourceTypeFieldIsSurveyedAndItsSourceTypesRecorded() {
        final String build = "spaced-sources-" + STAMP;
        final String feed = "SPACED-SOURCES-" + STAMP;
        createFeed(build, feed);
        final StringBuilder lines = new StringBuilder();
        for (int n = 0; n < 40; n++) {
            final boolean auth = n % 2 == 0;
            lines.append("{\"time\": \"2026-10-01T10:").append(String.format("%02d", n)).append(":00Z\", ")
                    .append("\" source  type \": \"").append(auth
                            ? "Auth"
                            : "Mail").append("\", \"user\": \"u").append(n).append("\", \"action\": \"")
                    .append(auth
                            ? "login"
                            : "send").append("\"}\n");
        }
        upload(feed, lines.toString());

        // The user names the field as they see it, its padding and its run of spaces their own: read normalised.
        final Map<String, Object> surveyed = json("survey_feed", args("feed", feed, "build", build,
                "source_type_field", "  source   type"));
        dump("survey_feed", surveyed.get("source_types"));
        final Map<String, Object> sources = map(surveyed, "source_types");
        assertThat(sources).containsEntry("field", "source type");
        assertThat(map(sources, "records_read_by_value")).containsOnlyKeys("Auth", "Mail");

        final Map<String, Object> shown = json("record_source_types", args("build", build, "feed", feed));
        assertThat(shown).containsEntry("status", "needs_review").containsEntry("field", "source type");
        final Map<String, Object> written = json("record_source_types", args("build", build, "feed", feed,
                "reviewed", shown.get("review_id"), "group", "Spaced sources"));
        dump("record_source_types", written);
        assertThat(list(written, "rows")).extracting(row -> row.get("name")).containsExactlyInAnyOrder("Auth",
                "Mail");
        assertThat(list(written, "rows")).extracting(row -> row.get("match")).containsExactlyInAnyOrder("= Auth",
                "= Mail");
    }

    @Test
    void spacedIndexFieldsAreSearchedAndAReviewQueryReadsTheirValues() {
        node = ElasticTestNode.getOrSkip();
        indexName = ElasticTestNode.createIndexName("spaced-names");
        final long stream = stream();
        node.createIndex(indexName, BODY);
        final ArrayNode events = JsonUtil.getMapper().createArrayNode();
        events.add(event(stream, 1, "00", "alice", "H1", "Fail"));
        events.add(event(stream, 2, "10", "alice", "H1", "Ok"));
        events.add(event(stream, 3, "00", "bob", "H2", "Ok"));
        node.bulkIndex(indexName, events);
        final DocRef cluster = liveElasticCluster(node, "E2E spaced names cluster " + indexName);
        final DocRef index = elasticIndex("E2E spaced names " + indexName, cluster);

        // A field named with its spaces padded or doubled: read as the index names it.
        final Map<String, Object> found = json("search_events", args("index", index.getUuid(), "where",
                List.of(Map.of("field", " User  Name ", "value", "alice")), "fields", List.of("Host  Name",
                        "Event Action"), "time_from", "2026-01-01T00:00:00.000Z", "time_to",
                "2026-01-02T00:00:00.000Z"));
        dump("search_events", found);
        assertThat(((Number) found.get("total")).longValue()).isEqualTo(2L);
        assertThat(jsonOf(found.get("hits"))).contains("H1").contains("Fail").contains("Ok")
                .doesNotContain("\"Host Name\":\"Host Name\"");

        // A failure then a success by the same user: the review query selects the spaced fields by reference.
        final Map<String, Object> sequence = json("sequence_query", args("maxspan", "1m",
                "time_from", "2026-01-01T00:00:00.000Z", "time_to", "2026-01-02T00:00:00.000Z",
                "steps", List.of(
                        Map.of("index", index.getUuid(), "by", List.of("User Name"), "fields", List.of("Host Name"),
                                "where", List.of(Map.of("field", "Event Action", "value", "Fail"))),
                        Map.of("index", index.getUuid(), "by", List.of("User Name"),
                                "where", List.of(Map.of("field", "Event Action", "value", "Ok"))))));
        dump("sequence_query", sequence);
        assertThat((List<Map<String, Object>>) sequence.get("entities")).extracting(entity -> entity.get("keys"))
                .containsExactly(List.of("alice"));
        final Map<String, Object> review = ((List<Map<String, Object>>) sequence.get("review_queries")).getFirst();
        final String query = (String) review.get("query");
        assertThat(query).contains("sort by ${event time}").contains("${User Name}")
                .doesNotContain("\"User Name\"");
        final List<Map<String, String>> rows = stroomQlRows(query);
        assertThat(rows).hasSize(2);
        assertThat(rows).extracting(row -> row.get("User Name")).containsOnly("alice");
        assertThat(rows).extracting(row -> row.get("event time")).doesNotContain("event time");
    }

    // Each row a StroomQL query gives through run_stroomql, by its columns.
    private List<Map<String, String>> stroomQlRows(final String query) {
        final String text = McpTestClient.text(client.call("run_stroomql", args("query", query)));
        final Matcher matcher = RESULTS_PATH.matcher(text);
        assertThat(matcher.find()).as("run_stroomql wrote its results: %s", text).isTrue();
        final String file = McpTestClient.text(client.call("read_file", args("path", matcher.group(1),
                "count", 1_000)));
        final List<Map<String, String>> rows = new ArrayList<>();
        List<String> header = null;
        for (final String line : file.split("\n")) {
            final int tab = line.indexOf('\t');
            final String row = tab < 0
                    ? line
                    : line.substring(tab + 1);
            if (!row.startsWith("|") || row.startsWith("| ---") || row.startsWith("|---")) {
                continue;
            }
            final List<String> cells = new ArrayList<>();
            for (final String cell : row.substring(1, row.lastIndexOf('|')).split("\\|")) {
                cells.add(cell.strip());
            }
            if (header == null) {
                header = cells;
            } else {
                final Map<String, String> byColumn = new LinkedHashMap<>();
                for (int i = 0; i < header.size() && i < cells.size(); i++) {
                    byColumn.put(header.get(i), cells.get(i));
                }
                rows.add(byColumn);
            }
        }
        assertThat(header).as("run_stroomql's table: %s", file).isNotNull();
        dump("run_stroomql rows", rows);
        return rows;
    }

    private long stream() {
        final List<Long> id = new ArrayList<>();
        asUser(admin, () -> id.add(metaService.create(MetaProperties.builder()
                .feedName("SPACED-E2E-" + Long.toHexString(System.nanoTime()).toUpperCase(Locale.ROOT))
                .typeName(StreamTypeNames.EVENTS)
                .createMs(Instant.now().toEpochMilli())
                .build(), Status.UNLOCKED).getId()));
        return id.getFirst();
    }

    private static ObjectNode event(final long stream,
                                    final long eventId,
                                    final String second,
                                    final String user,
                                    final String host,
                                    final String action) {
        final ObjectNode event = JsonUtil.getMapper().createObjectNode();
        event.put("_id", "e" + eventId);
        event.put("event time", T0 + second + "Z");
        event.put("User Name", user);
        event.put("Host Name", host);
        event.put("Event Action", action);
        event.put("StreamId", stream);
        event.put("EventId", eventId);
        return event;
    }

    private DocRef elasticIndex(final String name, final DocRef cluster) {
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, name, templateFolder());
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField("event time")
                .build()));
        return created.getDocRef();
    }
}
