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
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Multi-valued fields and arrays of objects over `/mcp` on a real Stroom and Elasticsearch (decided by the user
/// 2026-11-27), on a small index of mail events holding an ordinary object array (`Attachments`, flattened by
/// Elasticsearch) and a nested one (`Recipients`): describe_data_source groups each array's leaves and says whether
/// it keeps their pairing; a search naming two leaves of the ordinary array matches across objects and is warned,
/// while one of the nested array matches within one object (Stroom's search makes it a nested query); the timeline
/// keeps every recipient (joined, counted), draws a mail in each recipient's lane, and writes the attachments whole
/// to events.jsonl, which table explodes to a row an attachment. Its geo_point and flattened fields, of types Stroom
/// doesn't map, are listed apart by describe_data_source (and its field= lookup) and read by esql_query.
@SuppressWarnings("unchecked")
class TestE2eObjectArrays extends AbstractE2eTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eObjectArrays.class);
    private static final ZoneId ZONE = ZoneId.of("UTC");
    private static final LocalDate DAY = LocalDate.of(2026, 5, 12);

    @Inject
    private ElasticIndexStore elasticIndexStore;
    @Inject
    private MetaService metaService;

    private ElasticTestNode node;
    private final List<String> indexNames = new ArrayList<>();
    private long eventId;

    @BeforeEach
    void setUpNode() {
        node = ElasticTestNode.getOrSkip();
    }

    @AfterEach
    void removeTheIndexes() {
        if (node != null) {
            indexNames.forEach(node::deleteIndices);
        }
    }

    @Test
    void arraysOfObjectsAreDescribedWarnedPairedWhereNestedAndKeptWholeByTheTimeline() {
        final ExplorerNode folder = folder("System/E2E Object arrays " + Long.toHexString(System.nanoTime()));
        final DocRef mail = mailIndex(folder);
        documentationDoc(folder, "AGENTS", """
                # Mail

                ## Fields
                - user: Login
                - host: Workstation
                """);

        // Each array grouped with its leaves, saying whether it keeps their pairing.
        final String described = McpTestClient.text(client.call("describe_data_source", args("data_source",
                mail.getUuid())));
        LOGGER.info(() -> "describe_data_source: " + described);
        assertThat(described).contains("- Recipients: nested (conditions on its leaves joined by AND match within "
                                       + "one object): Name, Type")
                .contains("- Attachments: an ordinary object array, flattened (conditions on two of its leaves may "
                          + "match different objects; Events XML keeps each object whole): Name, Scanned");
        // Fields of a type Stroom doesn't map (decided by the user 2026-11-27): listed apart, with their type.
        assertThat(described).contains("Not searchable by StroomQL (search_events, run_stroomql, dashboards), as "
                                       + "Stroom doesn't map their Elasticsearch type (2):\n"
                                       + "- Headers (flattened): esql_query's pipeline reads it whole, as one "
                                       + "object (not its keys as columns)\n"
                                       + "- SentFrom (geo_point): esql_query's pipeline reads it")
                .doesNotContain("- SentFrom (KEYWORD")
                .doesNotContain("- Headers.");
        final String sentFrom = McpTestClient.text(client.call("describe_data_source", args("data_source",
                mail.getUuid(), "field", "SentFrom")));
        LOGGER.info(() -> "describe_data_source field=SentFrom: " + sentFrom);
        assertThat(sentFrom).contains("Field: SentFrom (Elasticsearch type geo_point)")
                .contains("- queryable: no: not searchable by StroomQL")
                .contains("- esql_query's pipeline reads it");
        // And esql_query reads both, as said.
        final Map<String, Object> read = json("esql_query", args("index", mail.getUuid(), "pipeline",
                "| WHERE Subject == \"Lunch\" | KEEP SentFrom, Headers"));
        LOGGER.info(() -> "esql_query unmapped: " + JsonUtil.writeValueAsString(read, true));
        assertThat(String.valueOf(read.get("rows"))).contains("POINT (", "x-mailer");

        // The ordinary array: a.pdf (clean) and b.exe (infected) in one mail match a.pdf AND infected, warned.
        final Map<String, Object> flattened = json("search_events", args("index", mail.getUuid(), "where",
                List.of(Map.of("field", "Attachments.Name", "value", "a.pdf"),
                        Map.of("field", "Attachments.Scanned", "value", "infected"))));
        LOGGER.info(() -> "search_events flattened: " + JsonUtil.writeValueAsString(flattened, true));
        assertThat(((Number) flattened.get("total")).longValue()).isEqualTo(1L);
        assertThat(String.valueOf(flattened.get("arrays_of_objects"))).contains("Attachments.Name and "
                                                                                + "Attachments.Scanned are leaves of "
                                                                                + "Attachments", "may match "
                                                                                                 + "different "
                                                                                                 + "objects");
        // The nested array: bob as the bcc is only the second mail's (the first had bob as to, ann as bcc).
        final Map<String, Object> nested = json("search_events", args("index", mail.getUuid(), "where",
                List.of(Map.of("field", "Recipients.Name", "value", "bob"),
                        Map.of("field", "Recipients.Type", "value", "bcc"))));
        LOGGER.info(() -> "search_events nested: " + JsonUtil.writeValueAsString(nested, true));
        assertThat(((Number) nested.get("total")).longValue()).isEqualTo(1L);
        assertThat(String.valueOf(nested.get("arrays_of_objects"))).contains("nested field Recipients",
                "match within one object");
        // run_stroomql says the same of the ordinary array.
        final String queried = McpTestClient.text(client.call("run_stroomql", args("query",
                "from \"" + mail.getName() + "\" where Attachments.Name = \"a.pdf\" and Attachments.Scanned = "
                + "\"infected\" select Subject")));
        LOGGER.info(() -> "run_stroomql: " + queried);
        assertThat(queried).contains("Arrays of objects: Attachments.Name and Attachments.Scanned are leaves of "
                                     + "Attachments");

        // The timeline: every recipient kept (joined, counted), each mail in each recipient's lane, the
        // attachments whole in events.jsonl.
        final Map<String, Object> timeline = json("activity_timeline", args("entity", "pat", "sources",
                List.of(mail.getName()), "timeFrom", DAY.atStartOfDay(ZONE).toOffsetDateTime().toString(), "timeTo",
                DAY.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime().toString(), "timeZone", ZONE.getId(),
                "keepFields", List.of("Recipients.Name", "Attachments"), "lanes", "Recipients.Name"));
        LOGGER.info(() -> "activity_timeline: " + JsonUtil.writeValueAsString(timeline, true));
        final Map<String, Object> kept = map(timeline, "kept_fields");
        assertThat(String.valueOf(kept.get("multi_valued"))).contains("Recipients.Name is multi-valued");
        assertThat(map(kept, "whole")).containsEntry("fields", List.of("Attachments"))
                .containsEntry("file", "events.jsonl");
        final String folderPath = "/outputs/timelines/pat/";
        final List<Map<String, String>> events = csv(read(folderPath + "events.csv"));
        assertThat(events).anySatisfy(row -> {
            assertThat(row.get("Recipients.Name")).contains("bob", "ann", " | ");
            assertThat(row.get("Recipients.Name_count")).isEqualTo("2");
        });
        final List<Map<String, String>> spans = csv(read(folderPath + "spans.csv")).stream()
                .filter(row -> "actor".equals(row.get("role")) && !"period".equals(row.get("kind")))
                .toList();
        assertThat(spans).extracting(row -> row.get("lane")).contains("bob", "ann");
        final Map<String, Integer> rowsBySpan = new LinkedHashMap<>();
        spans.forEach(row -> rowsBySpan.merge(row.get("span"), 1, Integer::sum));
        assertThat(rowsBySpan.values()).anySatisfy(count -> assertThat(count).isGreaterThan(1));
        final String jsonl = read(folderPath + "events.jsonl");
        assertThat(jsonl.lines()).hasSize(3).anySatisfy(line -> assertThat(line)
                .contains("\"Attachments\":[{\"Name\":\"a.pdf\",\"Scanned\":\"clean\"},{\"Name\":\"b.exe\","
                          + "\"Scanned\":\"infected\"}]"));

        // table explodes the attachments: a row each, keyed by the mail's StreamId and EventId.
        final String exploded = McpTestClient.text(client.call("table", args("path", folderPath + "events.jsonl",
                "explode", "Attachments[*]", "where", List.of(Map.of("column", "Scanned", "op", "=", "value",
                        "infected")), "select", List.of("EventId", "Name"))));
        LOGGER.info(() -> "table explode: " + exploded);
        assertThat(exploded).contains("a row an object at Attachments[*]", "1 of 3 rows matched", "| 1 | b.exe |");
    }

    // Three mails of pat's: the first to bob with ann in bcc, a clean a.pdf and an infected b.exe attached; the
    // second to bob in bcc with a clean c.doc; the third to carol with nothing attached.
    private DocRef mailIndex(final ExplorerNode folder) {
        final String indexName = ElasticTestNode.createIndexName("object-arrays");
        indexNames.add(indexName);
        node.createIndex(indexName, """
                {"mappings": {"properties": {
                  "EventTime": {"type": "date"},
                  "StreamId": {"type": "long"},
                  "EventId": {"type": "long"},
                  "Login": {"type": "keyword"},
                  "Workstation": {"type": "keyword"},
                  "Action": {"type": "keyword"},
                  "Subject": {"type": "keyword"},
                  "Recipients": {"type": "nested", "properties": {
                    "Name": {"type": "keyword"},
                    "Type": {"type": "keyword"}}},
                  "Attachments": {"properties": {
                    "Name": {"type": "keyword"},
                    "Scanned": {"type": "keyword"}}},
                  "SentFrom": {"type": "geo_point"},
                  "Headers": {"type": "flattened"}}}}""");
        final long stream = asUser(admin, () -> metaService.create(MetaProperties.builder()
                .feedName("OBJECT-ARRAYS-E2E-" + Long.toHexString(System.nanoTime()).toUpperCase(Locale.ROOT))
                .typeName(StreamTypeNames.EVENTS)
                .createMs(Instant.now().toEpochMilli())
                .build(), Status.UNLOCKED).getId());
        final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
        mail(batch, stream, 9, "Q3 plan", List.of("bob", "to", "ann", "bcc"), List.of("a.pdf", "clean", "b.exe",
                "infected"));
        mail(batch, stream, 10, "Re: Q3 plan", List.of("bob", "bcc"), List.of("c.doc", "clean"));
        mail(batch, stream, 11, "Lunch", List.of("carol", "to"), List.of());
        node.bulkIndex(indexName, batch);
        final DocRef cluster = liveElasticCluster(node, "E2E object arrays cluster " + indexName);
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, "Mail " + indexName, folder);
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField("EventTime")
                .build()));
        return created.getDocRef();
    }

    // A mail sent by pat: its recipients and attachments given as name, then type or scan, pairs.
    private void mail(final ArrayNode batch,
                      final long stream,
                      final int hour,
                      final String subject,
                      final List<String> recipients,
                      final List<String> attachments) {
        final ObjectNode doc = batch.addObject();
        final long id = ++eventId;
        doc.put("_id", String.valueOf(id));
        doc.put("EventTime", DAY.atStartOfDay(ZONE).plusHours(hour).toInstant().toString());
        doc.put("StreamId", stream);
        doc.put("EventId", id);
        doc.put("Login", "pat");
        doc.put("Workstation", "ws-01");
        doc.put("Action", "Send");
        doc.put("Subject", subject);
        doc.put("SentFrom", "POINT (151.2 -33.8)");
        doc.putObject("Headers").put("x-mailer", "e2e");
        final ArrayNode to = doc.putArray("Recipients");
        for (int i = 0; i < recipients.size(); i += 2) {
            to.addObject().put("Name", recipients.get(i)).put("Type", recipients.get(i + 1));
        }
        if (!attachments.isEmpty()) {
            final ArrayNode attached = doc.putArray("Attachments");
            for (int i = 0; i < attachments.size(); i += 2) {
                attached.addObject().put("Name", attachments.get(i)).put("Scanned", attachments.get(i + 1));
            }
        }
    }

    // A CSV table as rows by column (no cell here holds a line break).
    private static List<Map<String, String>> csv(final String text) {
        final List<String> lines = text.lines().toList();
        final List<String> header = cells(lines.getFirst());
        final List<Map<String, String>> rows = new ArrayList<>();
        for (final String line : lines.subList(1, lines.size())) {
            final List<String> cells = cells(line);
            final Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) {
                row.put(header.get(i), i < cells.size()
                        ? cells.get(i)
                        : "");
            }
            rows.add(row);
        }
        return rows;
    }

    // A CSV line's cells, a quoted cell's doubled quotes undone.
    private static List<String> cells(final String line) {
        final List<String> cells = new ArrayList<>();
        final StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            final char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    cell.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                cells.add(cell.toString());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        cells.add(cell.toString());
        return cells;
    }

    // A workspace file of the session, read a page at a time as an agent would, without its line numbers.
    private String read(final String path) {
        final StringBuilder sb = new StringBuilder();
        int start = 1;
        while (true) {
            final String page = McpTestClient.text(client.call("read_file", Map.of("path", path,
                    "startLine", start, "lineCount", 500)));
            int last = -1;
            for (final String line : page.split("\n")) {
                final int tab = line.indexOf('\t');
                if (tab > 0 && line.substring(0, tab).strip().matches("\\d+")) {
                    last = Integer.parseInt(line.substring(0, tab).strip());
                    sb.append(line.substring(tab + 1)).append('\n');
                }
            }
            if (last < start) {
                return sb.toString();
            }
            start = last + 1;
        }
    }
}
