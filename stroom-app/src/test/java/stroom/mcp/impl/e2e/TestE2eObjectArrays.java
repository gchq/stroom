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
        // Its where takes them where ES|QL can compare them (decided by the user 2026-11-27), as a WHERE first in
        // the pipeline, beside a listed field's filter.
        final Map<String, Object> present = json("esql_query", args("index", mail.getUuid(), "pipeline",
                "| STATS n = COUNT(*)", "where", List.of(Map.of("field", "SentFrom", "condition", "IS_NOT_NULL"),
                        Map.of("field", "Subject", "value", "Lunch"))));
        LOGGER.info(() -> "esql_query where unmapped: " + JsonUtil.writeValueAsString(present, true));
        assertThat(String.valueOf(present.get("query"))).contains("| WHERE SentFrom IS NOT NULL");
        assertThat(String.valueOf(present.get("rows"))).isEqualTo("[[1]]");
        assertThat(McpTestClient.text(client.call("esql_query", args("index", mail.getUuid(), "pipeline",
                "| STATS n = COUNT(*)", "where", List.of(Map.of("field", "SentFrom", "value", "x"))))))
                .contains("ST_ functions");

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
            assertThat(row.get("Recipients.Name")).isEqualTo("bob, ann");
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

    @Test
    void twoLevelsOfNestingAndANestedArrayInsideAnOrdinaryOneAreSearchedPairedAndKept() {
        final ExplorerNode folder = folder("System/E2E Nested arrays " + Long.toHexString(System.nanoTime()));
        final DocRef access = accessIndex(folder);
        documentationDoc(folder, "AGENTS", """
                # Access

                ## Fields
                - user: Login
                - host: Workstation
                """);

        // describe_data_source: each array with its own leaves, at both levels, nested or not.
        final String described = McpTestClient.text(client.call("describe_data_source", args("data_source",
                access.getUuid())));
        LOGGER.info(() -> "describe_data_source: " + described);
        final String nestedSaid = ": nested (conditions on its leaves joined by AND match within one object): ";
        final String flattenedSaid = ": an ordinary object array, flattened (conditions on two of its leaves may "
                                     + "match different objects; Events XML keeps each object whole): ";
        assertThat(described).contains("- Resources" + nestedSaid + "Name\n",
                "- Resources.Grants" + nestedSaid + "Role, User\n",
                "- Folders" + flattenedSaid + "Path\n",
                "- Folders.Acl" + nestedSaid + "Role, User\n",
                "- Devices" + flattenedSaid + "Host\n",
                "- Devices.Ports" + flattenedSaid + "Number, Proto\n");

        // Stroom's search gives a multi-valued leaf as one cell, its values joined with ", " unescaped (so "x, y"
        // reads as two values), in the order the fields API gives them: the source's, a repeated value kept.
        final Map<String, Object> cells = json("search_events", args("index", access.getUuid(), "where",
                List.of(Map.of("field", "Subject", "value", "first")), "fields", List.of("Tags",
                        "Resources.Grants.User", "Folders.Acl.User", "Devices.Ports.Number")));
        LOGGER.info(() -> "search_events cells: " + JsonUtil.writeValueAsString(cells, true));
        assertThat(list(cells, "hits")).singleElement().satisfies(hit -> assertThat(hit)
                .containsEntry("Tags", "red, x, y, p | q, blue")
                .containsEntry("Resources.Grants.User", "bob, ann, ann")
                .containsEntry("Folders.Acl.User", "bob, ann")
                .containsEntry("Devices.Ports.Number", "22, 53, 80"));
        assertThat(cells).doesNotContainKey("columns_left_out");
        // A ninth column isn't shown, and is said.
        final Map<String, Object> nine = json("search_events", args("index", access.getUuid(), "where",
                List.of(Map.of("field", "Subject", "value", "first")), "fields", List.of("Tags",
                        "Resources.Grants.User", "Folders.Acl.User", "Devices.Ports.Number", "Devices.Host")));
        assertThat(list(nine, "hits")).singleElement().satisfies(hit -> assertThat(hit)
                .doesNotContainKey("Devices.Host"));
        assertThat(nine.get("columns_left_out")).asString().startsWith("Not shown: Devices.Host (")
                .contains("run_stroomql");

        // Two levels of nesting: paired within one grant, and a grant within its resource.
        final Map<String, Object> inOneGrant = search(access, "Resources.Grants.Role", "read",
                "Resources.Grants.User", "bob");
        assertThat(subjects(inOneGrant)).containsExactly("second");
        assertThat(strings(inOneGrant, "arrays_of_objects")).singleElement().asString()
                .contains("leaves of the nested field Resources.Grants", "match within one object");
        final Map<String, Object> acrossLevels = search(access, "Resources.Name", "r2", "Resources.Grants.User",
                "bob");
        assertThat(((Number) acrossLevels.get("total")).longValue()).isZero();
        assertThat(strings(acrossLevels, "arrays_of_objects")).singleElement().asString()
                .contains("leaves of the nested field Resources:");
        final Map<String, Object> resourceAndGrant = search(access, "Resources.Name", "r1", "Resources.Grants.User",
                "ann");
        assertThat(subjects(resourceAndGrant)).containsExactly("first");
        assertThat(list(resourceAndGrant, "hits")).singleElement().satisfies(hit -> assertThat(hit)
                .containsEntry("Resources.Name", "r1, r2"));

        // A nested array inside an ordinary one: paired within one Acl entry, but a folder's path and an entry of
        // its Acl may be different folders' (the folders are flattened): matched, and warned.
        final Map<String, Object> inOneEntry = search(access, "Folders.Acl.Role", "owner", "Folders.Acl.User",
                "ann");
        assertThat(((Number) inOneEntry.get("total")).longValue()).isZero();
        assertThat(strings(inOneEntry, "arrays_of_objects")).singleElement().asString()
                .contains("leaves of the nested field Folders.Acl");
        final Map<String, Object> acrossFolders = search(access, "Folders.Path", "/b", "Folders.Acl.User", "bob");
        assertThat(subjects(acrossFolders)).containsExactly("first");
        assertThat(list(acrossFolders, "hits")).singleElement().satisfies(hit -> assertThat(hit)
                .containsEntry("Folders.Path", "/a, /b")
                .containsEntry("Folders.Acl.User", "bob, ann"));
        assertThat(strings(acrossFolders, "arrays_of_objects")).singleElement().asString()
                .startsWith("Folders.Path and Folders.Acl.User are leaves of Folders, an ordinary object array "
                            + "Elasticsearch flattens: they may match different objects");

        // An ordinary array inside an ordinary one: matched across ports and across devices, warned at each level.
        final Map<String, Object> acrossPorts = search(access, "Devices.Ports.Number", "22", "Devices.Ports.Proto",
                "udp");
        // The first event has 22/tcp and 53/udp: a false positive, as Elasticsearch flattens the ports.
        assertThat(subjects(acrossPorts)).containsExactly("second", "first");
        assertThat(list(acrossPorts, "hits")).filteredOn(hit -> "first".equals(hit.get("Subject")))
                .singleElement().satisfies(hit -> assertThat(hit)
                        .containsEntry("Devices.Ports.Number", "22, 53, 80")
                        .containsEntry("Devices.Ports.Proto", "tcp, udp, tcp"));
        assertThat(strings(acrossPorts, "arrays_of_objects")).singleElement().asString()
                .startsWith("Devices.Ports.Number and Devices.Ports.Proto are leaves of Devices.Ports, an ordinary "
                            + "object array");
        final Map<String, Object> acrossDevices = search(access, "Devices.Host", "h2", "Devices.Ports.Number", "22");
        assertThat(subjects(acrossDevices)).containsExactly("first");
        assertThat(strings(acrossDevices, "arrays_of_objects")).singleElement().asString()
                .startsWith("Devices.Host and Devices.Ports.Number are leaves of Devices, an ordinary object array");

        // run_stroomql: the same cells as Stroom gives them, and the same warning.
        final String queried = McpTestClient.text(client.call("run_stroomql", args("query",
                "from \"" + access.getName() + "\" where Devices.Ports.Number = \"22\" and Devices.Ports.Proto = "
                + "\"udp\" select Subject, Tags, Resources.Grants.User, Folders.Acl.User, Devices.Ports.Number")));
        LOGGER.info(() -> "run_stroomql: " + queried);
        assertThat(queried).contains("| first | red, x, y, p \\| q, blue | bob, ann, ann | bob, ann | 22, 53, 80 |",
                        "| second | green | bob | carol | 22 |")
                .contains("Arrays of objects: Devices.Ports.Number and Devices.Ports.Proto are leaves of "
                          + "Devices.Ports");

        // The timeline: every value of each kept leaf (two levels down, nested in ordinary, ordinary in ordinary)
        // joined with ", ", a comma in a value escaped, and counted; lanes by a two-level leaf; the two-level array
        // whole in events.jsonl.
        final Map<String, Object> timeline = json("activity_timeline", args("entity", "pat", "sources",
                List.of(access.getName()), "timeFrom", DAY.atStartOfDay(ZONE).toOffsetDateTime().toString(), "timeTo",
                DAY.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime().toString(), "timeZone", ZONE.getId(),
                "keepFields", List.of("Tags", "Resources.Grants.User", "Folders.Acl.User", "Devices.Ports.Number",
                        "Resources"), "lanes", "Resources.Grants.User"));
        LOGGER.info(() -> "activity_timeline: " + JsonUtil.writeValueAsString(timeline, true));
        final Map<String, Object> kept = map(timeline, "kept_fields");
        assertThat(strings(kept, "multi_valued")).hasSize(4).allSatisfy(note -> assertThat(note)
                .contains("joined with ', ' in its cell (a comma in a value written \\,",
                        "Elasticsearch gives a document's own order, a repeated value kept"));
        assertThat(map(kept, "whole")).containsEntry("fields", List.of("Resources"));
        final String folderPath = "/outputs/timelines/pat/";
        final List<Map<String, String>> events = csv(read(folderPath + "events.csv"));
        assertThat(events).hasSize(3);
        assertThat(events.getFirst())
                .containsEntry("Tags", "red, x\\, y, p | q, blue").containsEntry("Tags_count", "4")
                .containsEntry("Resources.Grants.User", "bob, ann, ann")
                .containsEntry("Resources.Grants.User_count", "3")
                .containsEntry("Folders.Acl.User", "bob, ann").containsEntry("Folders.Acl.User_count", "2")
                .containsEntry("Devices.Ports.Number", "22, 53, 80")
                .containsEntry("Devices.Ports.Number_count", "3");
        assertThat(events.get(1)).containsEntry("Tags", "green").containsEntry("Tags_count", "1");
        assertThat(events.get(2)).containsEntry("Tags", "").containsEntry("Tags_count", "0");
        // The first event's span drawn in bob's lane and ann's, once each though ann holds two grants.
        final List<Map<String, String>> spans = csv(read(folderPath + "spans.csv"));
        assertThat(spans).extracting(row -> row.get("span") + " " + row.get("lane"))
                .containsExactlyInAnyOrder("s1 ann", "s1 bob", "s2 bob", "s3 (no Resources.Grants.User)");
        assertThat(read(folderPath + "events.jsonl").lines()).hasSize(3).first().asString()
                .contains("\"Resources\":[{\"Name\":\"r1\",\"Grants\":[{\"Role\":\"admin\",\"User\":\"bob\"},"
                          + "{\"Role\":\"read\",\"User\":\"ann\"}]},{\"Name\":\"r2\",\"Grants\":[{\"Role\":"
                          + "\"admin\",\"User\":\"ann\"}]}]");

        // table explodes the inner array, each grant carrying its resource's name; split undoes a joined cell.
        final String exploded = McpTestClient.text(client.call("table", args("path", folderPath + "events.jsonl",
                "explode", "Resources[*].Grants[*]", "with", List.of("Resources[*].Name"))));
        LOGGER.info(() -> "table explode: " + exploded);
        assertThat(exploded).contains("Read 3 JSON line(s) as 4 row(s), a row an object at Resources[*].Grants[*]",
                "| StreamId | EventId | Resources[*].Name | Role | User |", "| 1 | r1 | admin | bob |",
                "| 1 | r1 | read | ann |", "| 1 | r2 | admin | ann |", "| 2 | r3 | read | bob |");
        final String split = McpTestClient.text(client.call("table", args("path", folderPath + "events.csv",
                "split", Map.of("column", "Tags"), "select", List.of("EventId", "Tags"))));
        LOGGER.info(() -> "table split: " + split);
        assertThat(split).contains("Split Tags a row a value: 3 row(s) made 5 row(s) (1 had none, so made no row).",
                        "| 1 | x, y |", "| 1 | p \\| q |", "| 2 | green |")
                .doesNotContain("may not be joined");
    }

    // A search of the index for two conditions joined by AND, showing each hit's Subject.
    private Map<String, Object> search(final DocRef index,
                                       final String field,
                                       final String value,
                                       final String otherField,
                                       final String otherValue) {
        final Map<String, Object> found = json("search_events", args("index", index.getUuid(), "where",
                List.of(Map.of("field", field, "value", value), Map.of("field", otherField, "value", otherValue)),
                "fields", List.of("Subject")));
        LOGGER.info(() -> "search_events " + field + "=" + value + " AND " + otherField + "=" + otherValue + ": "
                          + JsonUtil.writeValueAsString(found, true));
        return found;
    }

    // The Subject of each hit, newest first.
    private static List<String> subjects(final Map<String, Object> found) {
        return list(found, "hits").stream().map(hit -> String.valueOf(hit.get("Subject"))).toList();
    }

    // Three access events of pat's. Resources (nested) hold Grants (nested): two levels of nesting. Folders (an
    // ordinary object array) hold Acl (nested). Devices (ordinary) hold Ports (ordinary). Tags is a multi-valued
    // keyword, one value holding a comma and one a bar.
    private DocRef accessIndex(final ExplorerNode folder) {
        final String indexName = ElasticTestNode.createIndexName("nested-arrays");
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
                  "Tags": {"type": "keyword"},
                  "Resources": {"type": "nested", "properties": {
                    "Name": {"type": "keyword"},
                    "Grants": {"type": "nested", "properties": {
                      "Role": {"type": "keyword"},
                      "User": {"type": "keyword"}}}}},
                  "Folders": {"properties": {
                    "Path": {"type": "keyword"},
                    "Acl": {"type": "nested", "properties": {
                      "Role": {"type": "keyword"},
                      "User": {"type": "keyword"}}}}},
                  "Devices": {"properties": {
                    "Host": {"type": "keyword"},
                    "Ports": {"properties": {
                      "Number": {"type": "keyword"},
                      "Proto": {"type": "keyword"}}}}}}}}""");
        final long stream = asUser(admin, () -> metaService.create(MetaProperties.builder()
                .feedName("NESTED-ARRAYS-E2E-" + Long.toHexString(System.nanoTime()).toUpperCase(Locale.ROOT))
                .typeName(StreamTypeNames.EVENTS)
                .createMs(Instant.now().toEpochMilli())
                .build(), Status.UNLOCKED).getId());
        final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
        final ObjectNode first = access(batch, stream, 9, "first");
        first.putArray("Tags").add("red").add("x, y").add("p | q").add("blue");
        final ArrayNode resources = first.putArray("Resources");
        grants(resources.addObject().put("Name", "r1"), "admin", "bob", "read", "ann");
        grants(resources.addObject().put("Name", "r2"), "admin", "ann");
        final ArrayNode folders = first.putArray("Folders");
        acl(folders.addObject().put("Path", "/a"), "owner", "bob");
        acl(folders.addObject().put("Path", "/b"), "read", "ann");
        final ArrayNode devices = first.putArray("Devices");
        ports(devices.addObject().put("Host", "h1"), "22", "tcp", "53", "udp");
        ports(devices.addObject().put("Host", "h2"), "80", "tcp");
        final ObjectNode second = access(batch, stream, 10, "second");
        second.putArray("Tags").add("green");
        grants(second.putArray("Resources").addObject().put("Name", "r3"), "read", "bob");
        acl(second.putArray("Folders").addObject().put("Path", "/c"), "owner", "carol");
        ports(second.putArray("Devices").addObject().put("Host", "h3"), "22", "udp");
        access(batch, stream, 11, "third");
        node.bulkIndex(indexName, batch);
        final DocRef cluster = liveElasticCluster(node, "E2E nested arrays cluster " + indexName);
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, "Access " + indexName, folder);
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField("EventTime")
                .build()));
        return created.getDocRef();
    }

    // An access event by pat, its arrays added by the caller.
    private ObjectNode access(final ArrayNode batch, final long stream, final int hour, final String subject) {
        final ObjectNode doc = batch.addObject();
        final long id = ++eventId;
        doc.put("_id", String.valueOf(id));
        doc.put("EventTime", DAY.atStartOfDay(ZONE).plusHours(hour).toInstant().toString());
        doc.put("StreamId", stream);
        doc.put("EventId", id);
        doc.put("Login", "pat");
        doc.put("Workstation", "ws-01");
        doc.put("Action", "Access");
        doc.put("Subject", subject);
        return doc;
    }

    // A resource's grants, given as role, then user, pairs.
    private static void grants(final ObjectNode resource, final String... pairs) {
        final ArrayNode grants = resource.putArray("Grants");
        for (int i = 0; i < pairs.length; i += 2) {
            grants.addObject().put("Role", pairs[i]).put("User", pairs[i + 1]);
        }
    }

    // A folder's access control entries, given as role, then user, pairs.
    private static void acl(final ObjectNode folder, final String... pairs) {
        final ArrayNode acl = folder.putArray("Acl");
        for (int i = 0; i < pairs.length; i += 2) {
            acl.addObject().put("Role", pairs[i]).put("User", pairs[i + 1]);
        }
    }

    // A device's open ports, given as number, then protocol, pairs.
    private static void ports(final ObjectNode device, final String... pairs) {
        final ArrayNode ports = device.putArray("Ports");
        for (int i = 0; i < pairs.length; i += 2) {
            ports.addObject().put("Number", pairs[i]).put("Proto", pairs[i + 1]);
        }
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
