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
import stroom.mcp.impl.McpTestClient;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticIndexDoc;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A person's other accounts over `/mcp` on a real Stroom and Elasticsearch, in a flat Elastic Index read by logon id
/// (no person id), its AGENTS doc giving the site's `## Fields` (`run as:` among them) and `## Accounts`
/// (`- any domain: admin {user}_a`, `- never: svc_*`): activity_timeline links the admin account by the rule and an
/// account the person ran as by the elevation, each in lanes of its own, and leaves out an account holding their name
/// on another desk (a name match alone); compare_activity compares the admin account against its own baseline, its
/// findings under the person naming it; the population screen finds an account used from two people's hosts the same
/// days (shared) and an admin account of no one (an orphan).
@SuppressWarnings("unchecked")
class TestE2eAccounts extends AbstractE2eTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eAccounts.class);
    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 5, 4);
    private static final LocalDate LAST_DAY = LocalDate.of(2026, 5, 29);
    private static final String ADMIN_LINE = "'- any domain: admin {user}_a' (the AGENTS doc in ";

    @Inject
    private ElasticIndexStore elasticIndexStore;

    private ElasticTestNode node;
    private String indexName;
    private int id;

    @BeforeEach
    void setUpNode() {
        node = ElasticTestNode.getOrSkip();
        indexName = ElasticTestNode.createIndexName("accounts");
    }

    @AfterEach
    void removeTheIndex() {
        if (node != null && indexName != null) {
            node.deleteIndices(indexName);
        }
    }

    @Test
    void aPersonsOtherAccountsAreLinkedShownApartAndTheAccountsOfNoOneAreFound() {
        final ExplorerNode folder = folder("System/E2E Accounts " + Long.toHexString(System.nanoTime()));
        final DocRef index = elasticIndex(folder);
        documentationDoc(folder, "AGENTS", """
                # Staff activity

                ## Fields
                - user: Login
                - host: Workstation
                - run as: RunAs

                ## Accounts
                - any domain: admin {user}_a
                - never: svc_*
                """);

        // The timeline of the last day: the admin account linked by the rule, the account run as by the elevation,
        // each in lanes of its own; the name match on another desk left out.
        final Map<String, Object> timeline = json("activity_timeline", args("entity", "jsmith", "sources",
                List.of(index.getName()), "time_from", LAST_DAY.atStartOfDay(ZONE).toOffsetDateTime().toString(),
                "time_to", LAST_DAY.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime().toString(), "time_zone",
                ZONE.getId()));
        LOGGER.info(() -> "activity_timeline: " + JsonUtil.writeValueAsString(timeline, true));
        final Map<String, Object> found = map(timeline, "other_accounts_found");
        assertThat(list(found, "linked")).anySatisfy(one -> {
            assertThat(one).containsEntry("account", "jsmith_a").containsEntry("label", "admin");
            assertThat(String.valueOf(one.get("by"))).contains(ADMIN_LINE);
            assertThat(one).doesNotContainKey("worth_a_look");
        });
        assertThat(list(found, "linked")).anySatisfy(one -> assertThat(one).containsEntry("account", "ops7")
                .containsEntry("by", "1 event(s) naming both (one ran as the other)"));
        assertThat(list(found, "not_linked")).anySatisfy(one -> {
            assertThat(one).containsEntry("account", "jsmith1");
            assertThat(String.valueOf(one.get("by"))).startsWith("a name match alone");
        });
        final String events = read("/outputs/timelines/jsmith/events.csv");
        assertThat(events).contains(",ws-js (admin jsmith_a),", ",srv-01 (ops7),", ",ws-js,")
                .doesNotContain("ws-j1");

        // The admin account given in the call itself (eval case 124): still linked by the rule, in lanes of its own.
        final Map<String, Object> given = json("activity_timeline", args("entity", "jsmith", "logon_ids",
                List.of("jsmith_a"), "sources", List.of(index.getName()), "time_from",
                LAST_DAY.atStartOfDay(ZONE).toOffsetDateTime().toString(), "time_to",
                LAST_DAY.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime().toString(), "time_zone", ZONE.getId()));
        LOGGER.info(() -> "activity_timeline, the admin account given: " + JsonUtil.writeValueAsString(given, true));
        assertThat(list(map(given, "other_accounts_found"), "linked")).anySatisfy(one -> {
            assertThat(one).containsEntry("account", "jsmith_a").containsEntry("label", "admin");
            assertThat(String.valueOf(one.get("by"))).contains(ADMIN_LINE);
        });
        assertThat(read("/outputs/timelines/jsmith/events.csv")).contains(",ws-js (admin jsmith_a),", ",ws-js,");

        // The comparison: the admin account against its own baseline, its findings under the person naming it.
        final Map<String, Object> compare = json("compare_activity", args("logon_ids", List.of("jsmith"), "sources",
                List.of(index.getUuid()), "window_from", WINDOW_FROM.toString(), "window_to", LAST_DAY.toString(),
                "baseline_from", FROM.toString(), "time_zone", ZONE.getId(), "peers", false));
        LOGGER.info(() -> "compare_activity: " + JsonUtil.writeValueAsString(compare, true));
        // The account run as, linked by the timeline's evidence and kept for the session, is compared too.
        assertThat(list(compare, "sources")).extracting(source -> source.get("values")).first()
                .isEqualTo(List.of("jsmith"));
        assertThat(list(compare, "sources")).extracting(source -> source.get("values")).contains(
                List.of("jsmith_a"), List.of("ops7"));
        final String named = index.getName() + " (jsmith_a)";
        assertThat(String.valueOf(compare.get("notes"))).contains("jsmith_a: linked to jsmith (admin), by the line "
                                                                  + ADMIN_LINE, "its findings under '" + named + "'");
        assertThat(list(compare, "findings")).anySatisfy(finding -> assertThat(finding)
                .containsEntry("source", named));

        // The screen: the duty account shared by two people's desks, the admin account of no one an orphan, the
        // service account (a never: line's) left out of the people ranked and never an orphan.
        final CallToolResult screened = client.call("compare_activity", args("scope", "population", "sources",
                List.of(index.getUuid()), "window_from", WINDOW_FROM.toString(), "window_to", LAST_DAY.toString(),
                "baseline_from", FROM.toString(), "time_zone", ZONE.getId()));
        LOGGER.info(() -> "population screen: " + McpTestClient.text(screened));
        assertThat(screened.isError()).as(McpTestClient.text(screened)).isFalse();
        final List<String> findings = read("/outputs/compare/population/baseline-departures.csv").lines().toList();
        assertThat(findings).filteredOn(line -> line.contains("account:shared")).singleElement().asString()
                .startsWith("duty,").contains("the hosts of 2 people (adoe, bkim)");
        assertThat(findings).filteredOn(line -> line.contains("account:orphan")).extracting(line ->
                line.substring(0, line.indexOf(','))).containsExactly("gone_a");
        assertThat(McpTestClient.text(screened)).contains("1 account(s) a never: line names (a service's, shared, "
                                                          + "scanner or machine account) left out of the people "
                                                          + "ranked: svc_backup.");
    }

    // A few months of working days in an index by logon id alone, in its own folder: jsmith at their desk, their
    // admin account there (far busier in the window), someone else's account holding their name at another desk,
    // two colleagues at theirs, a duty account at both colleagues' desks the same days in the window, an admin
    // account of no one and a service account on a server, and on the last day an account jsmith ran as.
    private DocRef elasticIndex(final ExplorerNode folder) {
        node.createIndex(indexName, """
                {"mappings": {"properties": {
                  "EventTime": {"type": "date"},
                  "Login": {"type": "keyword"},
                  "Workstation": {"type": "keyword"},
                  "Action": {"type": "keyword"},
                  "RunAs": {"type": "keyword"}}}}""");
        final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
        for (LocalDate date = FROM; !date.isAfter(LAST_DAY); date = date.plusDays(1)) {
            add(batch, date, 2, 5, "svc_backup", "srv-01", "Backup", null);
            if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
                continue;
            }
            final boolean inWindow = !date.isBefore(WINDOW_FROM);
            for (int hour = 9; hour < 17; hour++) {
                add(batch, date, hour, 5, "jsmith", "ws-js", "View", null);
                add(batch, date, hour, 10, "adoe", "ws-ad", "View", null);
                add(batch, date, hour, 15, "bkim", "ws-bk", "View", null);
            }
            for (int hour = 11; hour < (inWindow
                    ? 16
                    : 12); hour++) {
                add(batch, date, hour, 20, "jsmith_a", "ws-js", "Admin", null);
            }
            add(batch, date, 13, 35, "jsmith1", "ws-j1", "View", null);
            add(batch, date, 22, 5, "gone_a", "srv-01", "Admin", null);
            // On three days a week: each desk stays its person's.
            if (inWindow && date.getDayOfWeek() != DayOfWeek.TUESDAY && date.getDayOfWeek() != DayOfWeek.THURSDAY) {
                add(batch, date, 12, 30, "duty", "ws-ad", "Admin", null);
                add(batch, date, 14, 30, "duty", "ws-bk", "Admin", null);
            }
        }
        add(batch, LAST_DAY, 10, 35, "jsmith", "ws-js", "RunAs", "ops7");
        add(batch, LAST_DAY, 10, 40, "ops7", "srv-01", "Admin", null);
        node.bulkIndex(indexName, batch);
        final DocRef cluster = liveElasticCluster(node, "E2E accounts cluster " + indexName);
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, "Staff accounts " + indexName, folder);
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField("EventTime")
                .build()));
        return created.getDocRef();
    }

    private void add(final ArrayNode batch,
                     final LocalDate date,
                     final int hour,
                     final int minute,
                     final String login,
                     final String host,
                     final String action,
                     final String runAs) {
        final ObjectNode doc = batch.addObject();
        doc.put("_id", String.valueOf(id++));
        doc.put("EventTime", date.atStartOfDay(ZONE).plusHours(hour).plusMinutes(minute).toInstant().toString());
        doc.put("Login", login);
        doc.put("Workstation", host);
        doc.put("Action", action);
        if (runAs != null) {
            doc.put("RunAs", runAs);
        }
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
