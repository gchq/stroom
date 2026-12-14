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

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// An identity source over `/mcp` on a real Stroom and Elasticsearch (decided by the user 2026-11-27): an activity
/// index read by logon id, and the accounts each person holds in an Elastic Index with nested accounts (named by the
/// AGENTS doc's `- identity:` line), in a flat Elastic Index (one document an account, read by ES|QL) and in a Lucene
/// index (read by Stroom's search), the last two given for one call. activity_timeline links an account the person
/// holds whatever its name, and leaves out an account of the admin rule's shape another person holds (worth a look);
/// compare_activity compares the held account against its own baseline; the population screen groups a person's
/// accounts under them and finds the orphans: only an account of the admin shape the source doesn't hold (a
/// privileged account of a person whose status reads 'Terminated' is still theirs: no one is taken to have left),
/// never the service account. check_instructions resolves the line, offers it written in full, and says a line still
/// giving the removed `status` option is a problem.
@SuppressWarnings("unchecked")
class TestE2eIdentitySource extends AbstractE2eTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eIdentitySource.class);
    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 5, 4);
    private static final LocalDate LAST_DAY = LocalDate.of(2026, 5, 29);

    @Inject
    private ElasticIndexStore elasticIndexStore;
    @Inject
    private IndexStore indexStore;
    @Inject
    private Indexer indexer;
    @Inject
    private SecurityContext securityContext;
    @Inject
    private MetaService metaService;

    private ElasticTestNode node;
    private final List<String> indexNames = new ArrayList<>();
    private int id;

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
    void aNestedIdentitySourceNamedByTheAgentsDocLinksGroupsAndFindsOrphans() {
        final ExplorerNode folder = folder("System/E2E Identity " + Long.toHexString(System.nanoTime()));
        final DocRef activity = activityIndex(folder);
        final DocRef people = nestedIdentityIndex(folder);
        final String identityLine = "- identity: Elastic Index " + people.getName() + " {" + people.getUuid()
                                    + "}, person Persona.Id, accounts Persona.Accounts.Name, privileged "
                                    + "Persona.Accounts.Privileged";
        documentationDoc(folder, "AGENTS", """
                # Staff activity

                ## Fields
                - user: Login
                - host: Workstation

                ## Accounts
                - any domain: admin {user}_a
                - never: svc_*
                %s
                """.formatted(identityLine));

        // The timeline: ops-js linked by the source (no name in common); jsmith_a, of the admin shape, is P2's.
        final Map<String, Object> timeline = json("activity_timeline", args("entity", "jsmith", "sources",
                List.of(activity.getName()), "time_from", LAST_DAY.atStartOfDay(ZONE).toOffsetDateTime().toString(),
                "time_to", LAST_DAY.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime().toString(), "time_zone",
                ZONE.getId()));
        LOGGER.info(() -> "activity_timeline: " + JsonUtil.writeValueAsString(timeline, true));
        final Map<String, Object> found = map(timeline, "other_accounts_found");
        assertThat(list(found, "linked")).anySatisfy(one -> {
            assertThat(one).containsEntry("account", "ops-js").containsEntry("label", "privileged");
            assertThat(String.valueOf(one.get("by"))).contains("the identity source", "held by person P1");
        });
        assertThat(list(found, "not_linked")).anySatisfy(one -> {
            assertThat(one).containsEntry("account", "jsmith_a");
            assertThat(String.valueOf(one.get("by"))).contains("held by person P2, not P1");
        });
        assertThat(read("/outputs/timelines/jsmith/events.csv")).contains(",srv-02 (privileged ops-js),")
                .doesNotContain("(jsmith_a)");

        // ops-js given in the call itself (eval case 125): still linked by the source, in lanes of its own.
        final Map<String, Object> given = json("activity_timeline", args("entity", "jsmith", "logon_ids",
                List.of("ops-js"), "sources", List.of(activity.getName()), "time_from",
                LAST_DAY.atStartOfDay(ZONE).toOffsetDateTime().toString(), "time_to",
                LAST_DAY.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime().toString(), "time_zone", ZONE.getId()));
        LOGGER.info(() -> "activity_timeline, ops-js given: " + JsonUtil.writeValueAsString(given, true));
        assertThat(list(map(given, "other_accounts_found"), "linked")).anySatisfy(one -> {
            assertThat(one).containsEntry("account", "ops-js").containsEntry("label", "privileged");
            assertThat(String.valueOf(one.get("by"))).contains("the identity source", "held by person P1");
        });
        assertThat(read("/outputs/timelines/jsmith/events.csv")).contains(",srv-02 (privileged ops-js),");

        // The comparison: ops-js against its own baseline, its findings under the person.
        final Map<String, Object> compare = json("compare_activity", args("logon_ids", List.of("jsmith"), "sources",
                List.of(activity.getUuid()), "window_from", WINDOW_FROM.toString(), "window_to", LAST_DAY.toString(),
                "baseline_from", FROM.toString(), "time_zone", ZONE.getId(), "peers", false));
        LOGGER.info(() -> "compare_activity: " + JsonUtil.writeValueAsString(compare, true));
        assertThat(list(compare, "sources")).extracting(source -> source.get("values")).contains(List.of("ops-js"));
        assertThat(String.valueOf(compare.get("notes"))).contains("ops-js: linked to jsmith (privileged), by the "
                                                                  + "identity source");

        // The screen: jsmith's accounts grouped under P1; only the admin account the source doesn't hold is an
        // orphan (P3's privileged account is P3's, whatever their status); the service account never is.
        final CallToolResult screened = client.call("compare_activity", args("scope", "population", "sources",
                List.of(activity.getUuid()), "window_from", WINDOW_FROM.toString(), "window_to", LAST_DAY.toString(),
                "baseline_from", FROM.toString(), "time_zone", ZONE.getId()));
        LOGGER.info(() -> "population screen: " + McpTestClient.text(screened));
        assertThat(screened.isError()).as(McpTestClient.text(screened)).isFalse();
        assertThat(McpTestClient.text(screened)).contains("P1 (jsmith, ops-js)");
        final List<String> findings = read("/outputs/compare/population/baseline-departures.csv").lines().toList();
        assertThat(findings).filteredOn(line -> line.contains("account:orphan")).extracting(line ->
                line.substring(0, line.indexOf(','))).containsExactly("nobody_a");
        assertThat(findings).noneMatch(line -> line.contains("who has left"));

        // check_instructions resolves the line; one written without its type and uuid is offered in full.
        final String checked = McpTestClient.text(client.call("check_instructions", Map.of("folder",
                folder.getDocRef().getUuid(), "markdown", "## Accounts\n- identity: " + people.getName()
                                                         + ", person Persona.Id, accounts Persona.Accounts.Name\n")));
        LOGGER.info(() -> "check_instructions: " + checked);
        assertThat(checked).contains("identity_source", "- identity: Elastic Index " + people.getName() + " {"
                                                        + people.getUuid() + "}, person Persona.Id, accounts "
                                                        + "Persona.Accounts.Name");

        // A line still giving the removed status option is a problem to fix, not read without it.
        final String withStatus = McpTestClient.text(client.call("check_instructions", Map.of("folder",
                folder.getDocRef().getUuid(), "markdown", "## Accounts\n" + identityLine + ", status "
                                                         + "Persona.Status\n")));
        LOGGER.info(() -> "check_instructions with status: " + withStatus);
        assertThat(withStatus).contains("unknown_accounts_line", "'status Persona.Status' option was removed");
    }

    @Test
    void aFlatElasticOrLuceneIdentitySourceGivenForOneCallLinksTheAccountsThePersonHolds() {
        final ExplorerNode folder = folder("System/E2E Identity flat " + Long.toHexString(System.nanoTime()));
        final DocRef activity = activityIndex(folder);
        documentationDoc(folder, "AGENTS", """
                # Staff activity

                ## Fields
                - user: Login
                - host: Workstation
                """);
        final DocRef flat = flatIdentityIndex(folder);
        final DocRef lucene = luceneIdentityIndex();

        for (final String line : List.of("Elastic Index " + flat.getName() + " {" + flat.getUuid() + "}, person "
                                         + "PersonId, accounts Login",
                "Lucene Index " + lucene.getName() + " {" + lucene.getUuid() + "}, person PersonId, accounts "
                + "Login")) {
            final Map<String, Object> timeline = json("activity_timeline", args("entity", "jsmith", "sources",
                    List.of(activity.getName()), "time_from", LAST_DAY.atStartOfDay(ZONE).toOffsetDateTime()
                            .toString(), "time_to", LAST_DAY.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime()
                            .toString(), "time_zone", ZONE.getId(), "identity", line));
            LOGGER.info(() -> "activity_timeline with " + line + ": " + JsonUtil.writeValueAsString(timeline,
                    true));
            final Map<String, Object> found = map(timeline, "other_accounts_found");
            assertThat(list(found, "linked")).as(line).anySatisfy(one -> {
                assertThat(one).containsEntry("account", "ops-js");
                assertThat(String.valueOf(one.get("by"))).contains("held by person P1");
            });
            assertThat(list(found, "not_linked")).as(line).anySatisfy(one -> assertThat(one)
                    .containsEntry("account", "jsmith_a"));
        }

        // With no line, the indexes are looked at for one to offer only when the user asks ("find").
        final Map<String, Object> unasked = json("compare_activity", args("logon_ids", List.of("jsmith"), "sources",
                List.of(activity.getUuid()), "window_from", WINDOW_FROM.toString(), "window_to", LAST_DAY.toString(),
                "baseline_from", FROM.toString(), "time_zone", ZONE.getId(), "peers", false));
        assertThat(String.valueOf(unasked.get("notes"))).doesNotContain("No ## Accounts identity line");
        final Map<String, Object> asked = json("compare_activity", args("logon_ids", List.of("jsmith"), "sources",
                List.of(activity.getUuid()), "window_from", WINDOW_FROM.toString(), "window_to", LAST_DAY.toString(),
                "baseline_from", FROM.toString(), "time_zone", ZONE.getId(), "peers", false, "identity", "find"));
        LOGGER.info(() -> "compare_activity identity find: " + asked.get("notes"));
        assertThat(String.valueOf(asked.get("notes"))).contains("No ## Accounts identity line names an identity "
                                                                + "source");
    }

    // A few months of working days in an index by logon id alone: jsmith at their desk, ops-js (theirs by the
    // source) on a server, jsmith_a (of the admin shape, but another person's by the source) at another desk, two
    // colleagues at theirs, the privileged account of a person whose status reads 'Terminated' and an admin account
    // no one holds on a server in the window, and a service account.
    private DocRef activityIndex(final ExplorerNode folder) {
        final String indexName = ElasticTestNode.createIndexName("identity-activity");
        indexNames.add(indexName);
        node.createIndex(indexName, """
                {"mappings": {"properties": {
                  "EventTime": {"type": "date"},
                  "Login": {"type": "keyword"},
                  "Workstation": {"type": "keyword"},
                  "Action": {"type": "keyword"}}}}""");
        final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
        for (LocalDate date = FROM; !date.isAfter(LAST_DAY); date = date.plusDays(1)) {
            add(batch, date, 2, 5, "svc_backup", "srv-01", "Backup");
            if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
                continue;
            }
            final boolean inWindow = !date.isBefore(WINDOW_FROM);
            for (int hour = 9; hour < 17; hour++) {
                add(batch, date, hour, 5, "jsmith", "ws-js", "View");
                add(batch, date, hour, 10, "adoe", "ws-ad", "View");
                add(batch, date, hour, 15, "bkim", "ws-bk", "View");
            }
            add(batch, date, 11, 20, "ops-js", "srv-02", "Admin");
            add(batch, date, 13, 35, "jsmith_a", "ws-ad", "Admin");
            if (inWindow) {
                add(batch, date, 22, 5, "gone_ops", "srv-01", "Admin");
                add(batch, date, 23, 5, "nobody_a", "srv-01", "Admin");
            }
        }
        node.bulkIndex(indexName, batch);
        return elasticIndex(folder, "Staff activity " + indexName, indexName, "EventTime");
    }

    // A document a person, their accounts nested, each with whether it is privileged; P3's status reads
    // 'Terminated' (a field the line doesn't name: the tools don't read it).
    private DocRef nestedIdentityIndex(final ExplorerNode folder) {
        final String indexName = ElasticTestNode.createIndexName("identity-nested");
        indexNames.add(indexName);
        node.createIndex(indexName, """
                {"mappings": {"properties": {
                  "Updated": {"type": "date"},
                  "Persona": {"properties": {
                    "Id": {"type": "keyword"},
                    "Status": {"type": "keyword"},
                    "Accounts": {"type": "nested", "properties": {
                      "Name": {"type": "keyword"},
                      "Privileged": {"type": "boolean"}}}}}}}}""");
        final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
        person(batch, "P1", "Active", "jsmith", "+ops-js");
        person(batch, "P2", "Active", "adoe", "+jsmith_a");
        person(batch, "P3", "Terminated", "gone", "+gone_ops");
        person(batch, "P4", "Active", "bkim");
        node.bulkIndex(indexName, batch);
        return elasticIndex(folder, "Identities " + indexName, indexName, "Updated");
    }

    // One document an account, with its person id.
    private DocRef flatIdentityIndex(final ExplorerNode folder) {
        final String indexName = ElasticTestNode.createIndexName("identity-flat");
        indexNames.add(indexName);
        node.createIndex(indexName, """
                {"mappings": {"properties": {
                  "Updated": {"type": "date"},
                  "PersonId": {"type": "keyword"},
                  "Login": {"type": "keyword"}}}}""");
        final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
        for (final String[] row : rows()) {
            final ObjectNode doc = batch.addObject();
            doc.put("_id", String.valueOf(id++));
            doc.put("Updated", LAST_DAY.atStartOfDay(ZONE).toInstant().toString());
            doc.put("PersonId", row[0]);
            doc.put("Login", row[1]);
        }
        node.bulkIndex(indexName, batch);
        return elasticIndex(folder, "Accounts flat " + indexName, indexName, "Updated");
    }

    // The same, in a Lucene index read by Stroom's search.
    private DocRef luceneIdentityIndex() {
        final String name = "E2E identity lucene " + Long.toHexString(System.nanoTime());
        final ExplorerNode created = create(LuceneIndexDoc.TYPE, name, templateFolder());
        final LuceneIndexField streamId = LuceneIndexField.createIdField("StreamId");
        final LuceneIndexField eventId = LuceneIndexField.createIdField("EventId");
        final LuceneIndexField personId = keyword("PersonId");
        final LuceneIndexField login = keyword("Login");
        final LuceneIndexField updated = LuceneIndexField.builder().fldName("Updated").fldType(FieldType.DATE)
                .analyzerType(AnalyzerType.ALPHA_NUMERIC).indexed(true).stored(true).build();
        final LuceneIndexDoc doc = asUser(admin, () -> {
            indexStore.writeDocument(indexStore.readDocument(created.getDocRef()).copy()
                    .fields(List.of(streamId, eventId, updated, personId, login))
                    .timeField("Updated")
                    .volumeGroupName("Default Volume Group")
                    .build());
            return indexStore.readDocument(created.getDocRef());
        });
        final IndexShardKey key = IndexShardKey.createKey(doc);
        // A real Events stream: Stroom's search drops the hits of streams it doesn't hold.
        final long stream = asUser(admin, () -> metaService.create(MetaProperties.builder()
                .feedName("IDENTITY-E2E-" + Long.toHexString(System.nanoTime()).toUpperCase(Locale.ROOT))
                .typeName(StreamTypeNames.EVENTS)
                .createMs(Instant.now().toEpochMilli())
                .build(), Status.UNLOCKED).getId());
        securityContext.asProcessingUser(() -> {
            final List<String[]> rows = rows();
            for (int i = 0; i < rows.size(); i++) {
                final IndexDocument document = new IndexDocument();
                document.add(new FieldValue(streamId, ValLong.create(stream)));
                document.add(new FieldValue(eventId, ValLong.create(i + 1)));
                document.add(new FieldValue(updated, ValDate.create(LAST_DAY.atStartOfDay(ZONE).toInstant()
                        .toEpochMilli())));
                document.add(new FieldValue(personId, ValString.create(rows.get(i)[0])));
                document.add(new FieldValue(login, ValString.create(rows.get(i)[1])));
                indexer.addDocument(key, document);
            }
        });
        flushIndexShards();
        return created.getDocRef();
    }

    private static List<String[]> rows() {
        return List.of(new String[]{"P1", "jsmith"}, new String[]{"P1", "ops-js"}, new String[]{"P2", "adoe"},
                new String[]{"P2", "jsmith_a"}, new String[]{"P4", "bkim"});
    }

    private static LuceneIndexField keyword(final String name) {
        return LuceneIndexField.builder().fldName(name).fldType(FieldType.TEXT).analyzerType(AnalyzerType.KEYWORD)
                .caseSensitive(true).indexed(true).stored(true).build();
    }

    private DocRef elasticIndex(final ExplorerNode folder,
                                final String name,
                                final String indexName,
                                final String timeField) {
        final DocRef cluster = liveElasticCluster(node, "E2E identity cluster " + indexName);
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, name, folder);
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField(timeField)
                .build()));
        return created.getDocRef();
    }

    // A person's document: each account, privileged where written with a leading +.
    private void person(final ArrayNode batch, final String personId, final String status, final String... accounts) {
        final ObjectNode doc = batch.addObject();
        doc.put("_id", personId);
        doc.put("Updated", LAST_DAY.atStartOfDay(ZONE).toInstant().toString());
        final ObjectNode persona = doc.putObject("Persona");
        persona.put("Id", personId);
        persona.put("Status", status);
        final ArrayNode held = persona.putArray("Accounts");
        for (final String account : accounts) {
            final ObjectNode one = held.addObject();
            one.put("Name", account.startsWith("+")
                    ? account.substring(1)
                    : account);
            one.put("Privileged", account.startsWith("+"));
        }
    }

    private void add(final ArrayNode batch,
                     final LocalDate date,
                     final int hour,
                     final int minute,
                     final String login,
                     final String host,
                     final String action) {
        final ObjectNode doc = batch.addObject();
        doc.put("_id", String.valueOf(id++));
        doc.put("EventTime", date.atStartOfDay(ZONE).plusHours(hour).plusMinutes(minute).toInstant().toString());
        doc.put("Login", login);
        doc.put("Workstation", host);
        doc.put("Action", action);
    }

    // A workspace file of the session, read a page at a time as an agent would, without its line numbers.
    private String read(final String path) {
        final StringBuilder sb = new StringBuilder();
        int start = 1;
        while (true) {
            final String page = McpTestClient.text(client.call("read_file", Map.of("path", path,
                    "start_line", start, "line_count", 500)));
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
