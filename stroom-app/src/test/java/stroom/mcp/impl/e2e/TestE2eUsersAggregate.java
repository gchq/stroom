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
import stroom.search.elastic.ElasticTestNode;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Every user an event names, indexed once each by login name (asked for by the user): Events holding several users
/// (the sender as the event's user and the Send's source, recipients and copies), each with a login name, an email
/// address and an organisation, indexed into Elasticsearch through an indexing pipeline whose plan has a `users`
/// field of objects made distinct by `Id`. Driving the REAL tools on a real Stroom and Elasticsearch: the plan, the
/// documents stepped, the template built from it and applied, indexing, and the searches through Stroom and in
/// Elasticsearch.
///
/// The node is [ElasticTestNode]'s (`STROOM_TEST_ELASTIC_URL`): skipped without one unless
/// `STROOM_TEST_ELASTIC_REQUIRED=true`. What the test made there is removed after it.
@SuppressWarnings("unchecked")
class TestE2eUsersAggregate extends AbstractE2eTest {

    private static final String FIXTURE_TEMPLATE = "E2E Events to Elasticsearch (users)";
    private static final String FIXTURE_CLUSTER = "E2E Live Elasticsearch (users)";
    private static final String STAMP = Long.toString(System.currentTimeMillis(), 36);
    // Emails sent: the sender, the recipient and a copy, each a login, an email address and an organisation.
    private static final String SAMPLE = """
            time,from,from_email,from_org,to,to_email,to_org,cc,cc_email,cc_org
            2026-10-01T09:00:00,alice,alice@ex.org,Finance,bob,bob@ex.org,Sales,alice,alice@ex.org,Finance
            2026-10-01T09:05:00,bob,bob@ex.org,Sales,carol,carol@ex.org,Legal,dave,dave@ex.org,Ops
            2026-10-01T09:10:00,carol,carol@ex.org,Legal,carol,carol@ex.org,Legal,,,
            """;
    // The translation: the sender as the event's user and the Send's source, the recipient and any copy as its
    // destinations. The same user is named more than once in an event.
    private static final String XSLT = """
            <?xml version="1.1" encoding="UTF-8"?>
            <xsl:stylesheet xpath-default-namespace="records:2" xmlns="event-logging:3" xmlns:stroom="stroom"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                version="3.0">
              <xsl:template match="records">
                <Events xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd" Version="4.1.0">
                  <xsl:apply-templates />
                </Events>
              </xsl:template>
              <xsl:template match="record">
                <Event>
                  <EventTime><TimeCreated><xsl:value-of select="stroom:format-date(data[@name='time']/@value,
                      'yyyy-MM-dd''T''HH:mm:ss')" /></TimeCreated></EventTime>
                  <EventSource>
                    <System><Name>E2E</Name><Environment>Dev</Environment></System>
                    <Generator>e2e-mail</Generator>
                    <Device><HostName>mail01</HostName></Device>
                    <xsl:call-template name="user"><xsl:with-param name="who" select="'from'" /></xsl:call-template>
                  </EventSource>
                  <EventDetail>
                    <TypeId>Email-Send</TypeId>
                    <Description>Email sent</Description>
                    <Send>
                      <Source>
                        <xsl:call-template name="user"><xsl:with-param name="who" select="'from'" /></xsl:call-template>
                      </Source>
                      <Destination>
                        <xsl:call-template name="user"><xsl:with-param name="who" select="'to'" /></xsl:call-template>
                        <xsl:if test="normalize-space(data[@name='cc']/@value)">
                          <xsl:call-template name="user"><xsl:with-param name="who" select="'cc'" /></xsl:call-template>
                        </xsl:if>
                      </Destination>
                    </Send>
                  </EventDetail>
                </Event>
              </xsl:template>
              <xsl:template name="user">
                <xsl:param name="who" />
                <User>
                  <Id><xsl:value-of select="data[@name=$who]/@value" /></Id>
                  <EmailAddress><xsl:value-of select="data[@name=concat($who, '_email')]/@value" /></EmailAddress>
                  <UserDetails><Organisation><xsl:value-of select="data[@name=concat($who, '_org')]/@value" />
                  </Organisation></UserDetails>
                </User>
              </xsl:template>
            </xsl:stylesheet>
            """;
    // The users field: every user the event names, once each by login name.
    private static final Map<String, Object> USERS = obj("name", "users", "type", "object",
            "source", "EventSource/User | EventDetail//User", "distinct_by", "Id",
            "description", "Every user the event names, once each by login name",
            "items", List.of(obj("name", "login", "type", "keyword", "source", "Id"),
                    obj("name", "email", "type", "keyword", "source", "EmailAddress"),
                    obj("name", "organisation", "type", "keyword", "source", "UserDetails/Organisation")));

    private ElasticTestNode node;
    private final List<String> indices = new ArrayList<>();
    private final List<String> indexTemplates = new ArrayList<>();

    @BeforeEach
    void setUpNode() {
        node = ElasticTestNode.getOrSkip();
    }

    @AfterEach
    void removeWhatWasIndexed() {
        if (node == null) {
            return;
        }
        for (final String index : indices) {
            node.request("DELETE", "/_data_stream/" + index, null);
            node.deleteIndices(index + "*");
        }
        indexTemplates.forEach(node::deleteIndexTemplate);
    }

    @Test
    void everyUserAnEventNamesIsIndexedOnceByLoginName() {
        final Onboarded mail = onboard(new Case("users-" + STAMP, "Event Data (Text)", SAMPLE, CSV_SPLITTER, XSLT));
        final String index = "e2e-users-" + STAMP + "-v1";
        indices.add(index);
        final DocRef cluster = liveCluster();
        final String template = eventsTemplate();

        // The plan: the ids, the time, and the users field of objects.
        final Map<String, Object> plan = obj("backend", "elasticsearch", "index_name", index,
                "time_field", "@timestamp", "fields", List.of(
                        obj("name", "StreamId", "type", "id", "source", "@StreamId"),
                        obj("name", "EventId", "type", "id", "source", "@EventId"),
                        obj("name", "@timestamp", "type", "date", "source", "EventTime/TimeCreated"),
                        obj("name", "event.code", "type", "keyword", "source", "EventDetail/TypeId"),
                        USERS));
        final String xslt = uuidOf(client.json("save_xslt", args("build", mail.build(), "name", index + "-XSLT",
                "index_plan", plan)));
        assertThat(readXslt(xslt).getData()).as("the users written by grouping each event's users by login")
                .contains("<xsl:for-each-group", "group-by=\"Id\"");
        final String pipeline = uuidOf(agreed("create_indexing_pipeline", args("build", mail.build(),
                "name", index + " - Indexing", "template_uuid", template, "xslt_uuid", xslt, "index_name", index,
                "cluster_uuid", cluster.getUuid())));
        final Map<String, Object> stepped = stepSample(pipeline, List.of(mail.events()));
        assertThat(stepped).as("stepped clean: %s", stepped.get("groups")).containsEntry("verdict", "clean");

        // The documents: each user once, by login, in the order first named, with their email and organisation.
        final String first = compactXml(stepOutput(pipeline, mail.events(), 0, "xsltFilter"));
        assertThat(first).contains("<array key=\"users\"><map><string key=\"login\">alice</string>"
                                   + "<string key=\"email\">alice@ex.org</string>"
                                   + "<string key=\"organisation\">Finance</string></map>"
                                   + "<map><string key=\"login\">bob</string>"
                                   + "<string key=\"email\">bob@ex.org</string>"
                                   + "<string key=\"organisation\">Sales</string></map></array>");
        assertThat(first.split("<string key=\"login\">alice</string>", -1)).as("alice named three times, once")
                .hasSize(2);
        assertThat(compactXml(stepOutput(pipeline, mail.events(), 2, "xsltFilter")))
                .as("carol sending to herself: one user").contains("<array key=\"users\"><map><string key=\"login\">"
                                                                  + "carol</string>")
                .doesNotContain("</map><map><string key=\"login\">carol");

        // The template built from the plan: the users an object of its items; agreed, then applied by the admin.
        final Map<String, Object> agreedTemplate = agreed("propose_index_template", args("pipeline_uuid", pipeline,
                "plan", plan, "events_stream_ids", List.of(mail.events()), "without_example", true));
        assertThat(agreedTemplate).containsEntry("agreed", true);
        final Map<String, Object> properties = map(map(map(map(agreedTemplate, "template"), "template"),
                "mappings"), "properties");
        // Each a planned keyword, so ignore_above 8191 (decided by the user 2026-12-03).
        final Map<String, Object> keyword = obj("type", "keyword", "ignore_above", 8191);
        assertThat(map(properties, "users")).as("users mapped as an object of its items")
                .isEqualTo(obj("properties", obj("login", keyword, "email", keyword, "organisation", keyword)));
        apply((String) agreedTemplate.get("dev_tools"));

        // Indexed, and searched in Elasticsearch: each event once per user it names.
        final Map<String, Object> started = agreed("create_processor_filter", args("pipeline_uuid", pipeline,
                "stream_ids", List.of(mail.events()), "source_pipeline_uuid", mail.pipelineUuid()));
        processAll();
        final Map<String, Object> done = client.json("wait_for_processing", args("pipeline_uuid", pipeline,
                "stream_ids", List.of(mail.events()), "expect_events", false, "filter_id", started.get("filter_id"),
                "timeout_seconds", 10));
        assertThat(done).as("indexed with no Error stream: %s", done.get("streams")).containsEntry("gate", "pass");
        node.refresh(index);
        assertThat(node.count(index, null)).as("the index holds the 3 events").isEqualTo(3);
        assertThat(List.of(term("alice"), term("bob"), term("carol"), term("dave"))).as("events naming each user")
                .containsExactly(1L, 2L, 2L, 1L);
        assertThat(node.count(index, "{\"term\": {\"users.organisation\": \"Ops\"}}")).isEqualTo(1);
        final Map<String, Object> source = map(JsonUtil.readValue(node.search(index,
                "{\"query\": {\"term\": {\"users.login\": \"dave\"}}}").toString(), Map.class), "hits");
        final Map<String, Object> hit = map(((List<Map<String, Object>>) source.get("hits")).getFirst(), "_source");
        assertThat((List<Map<String, Object>>) hit.get("users")).as("the document's users, as indexed")
                .extracting(user -> user.get("login")).containsExactly("bob", "carol", "dave");

        // A cluster whose connection test fails is refused before any doc is made, naming those that pass (seen in
        // chat 177: the doc made on ES_PROD, then its test failed, and nothing could move it).
        final DocRef unreachable = elasticCluster(FIXTURE_CLUSTER + " (unreachable)", "http://localhost:1");
        assertThat(refusal("create_index_doc", args("build", mail.build(), "backend", "elasticsearch", "name", index,
                "time_field", "@timestamp", "index_name", index, "cluster_uuid", unreachable.getUuid())))
                .contains("Stroom's connection test of cluster '" + unreachable.getName() + "' failed")
                .contains("'" + cluster.getName() + "' (cluster_uuid=" + cluster.getUuid() + ")");

        // Searched through Stroom, each hit traced to its record; every field the pipeline writes in the index.
        final String indexDoc = uuidOf(agreed("create_index_doc", args("build", mail.build(), "backend",
                "elasticsearch", "name", index, "time_field", "@timestamp", "index_name", index, "cluster_uuid",
                cluster.getUuid())));
        final Map<String, Object> verified = agreed("verify_index", args("build", mail.build(), "index_uuid",
                indexDoc, "backend", "elasticsearch", "stream_ids", List.of(mail.events()), "expected_documents", 3,
                "fields", List.of("StreamId", "EventId", "@timestamp", "users.login"), "pipeline_uuid", pipeline,
                "searches", List.of(
                        obj("field", "users.login", "condition", "EQUALS", "value", "bob", "expected", 2),
                        obj("field", "users.email", "condition", "EQUALS", "value", "dave@ex.org",
                                "expected", 1),
                        obj("field", "users.organisation", "condition", "EQUALS", "value", "Legal",
                                "expected", 2))));
        final List<Map<String, Object>> checks = list(verified, "checks");
        assertThat(checks).as("every check passes: %s", checks).allSatisfy(check ->
                assertThat(check).containsEntry("pass", true));

        // Named again with another cluster, the build's own doc moves to it, with the pipeline writing to it.
        final DocRef second = liveElasticCluster(node, FIXTURE_CLUSTER + " (second)");
        final Map<String, Object> moved = agreed("create_index_doc", args("build", mail.build(), "backend",
                "elasticsearch", "name", index, "time_field", "@timestamp", "index_name", index, "cluster_uuid",
                second.getUuid()));
        assertThat(moved).as("the doc moved: %s", moved).containsEntry("uuid", indexDoc)
                .containsEntry("changed", "cluster from '" + cluster.getName() + "' to '" + second.getName() + "'");
        assertThat(String.valueOf(moved.get("pipelines_changed"))).contains(index + " - Indexing");

        // Documented: the users' items as fields of the index.
        final Map<String, Object> written = agreed("write_documentation", args("build", mail.build(),
                "pipeline_uuid", pipeline, "markdown", "## Purpose and data\n\nEmails sent, by the users each names."
                                                      + "\n", "change", "Created", "stream_ids",
                List.of(mail.events())));
        assertThat(String.valueOf(written.get("field_mapping"))).contains("users.login", "users.email",
                "users.organisation");
        // What reprocessing does, from the pipeline's indexing filter, never a document id scheme (seen in chat 177:
        // "The document _id is <StreamId>-<EventId>").
        assertThat(String.valueOf(written.get("field_mapping")))
                .contains("Stroom writes each document as a bulk `create` with no id")
                .contains("A reprocess processor filter first deletes the index's documents of each stream");
    }

    @Test
    void anIndexThatAlreadyHoldsDocumentsStopsTheFirstRunUntilItIsDropped() {
        // Seen in testing: a build's first run went into a data stream of the same name that already held
        // documents, found only by verify_index's counts, and the agent went on to hand-write the XSLT.
        final Onboarded mail = onboard(new Case("exists-" + STAMP, "Event Data (Text)", SAMPLE, CSV_SPLITTER,
                XSLT));
        final String index = "e2e-exists-" + STAMP + "-v1";
        indices.add(index);
        final DocRef cluster = liveElasticCluster(node, FIXTURE_CLUSTER + " (existing)");
        final String template = elasticEventsTemplate(FIXTURE_TEMPLATE + " (existing)",
                "Fixture for TestE2eUsersAggregate");
        // Something else's data stream of that name, holding a document.
        final String foreign = "e2e-foreign-" + STAMP;
        assertThat(node.request("PUT", "/_index_template/" + foreign, "{\"index_patterns\": [\"" + index + "\"], "
                                                                     + "\"priority\": 1000, \"data_stream\": {}}")
                .isSuccess()).isTrue();
        indexTemplates.add(foreign);
        assertThat(node.request("POST", "/" + index + "/_doc?refresh=true",
                "{\"@timestamp\": \"2026-01-01T00:00:00Z\", \"message\": \"not the build's\"}").isSuccess())
                .isTrue();

        final Map<String, Object> plan = obj("backend", "elasticsearch", "index_name", index,
                "time_field", "@timestamp", "fields", List.of(
                        obj("name", "StreamId", "type", "id", "source", "@StreamId"),
                        obj("name", "EventId", "type", "id", "source", "@EventId"),
                        obj("name", "@timestamp", "type", "date", "source", "EventTime/TimeCreated")));
        final String xslt = uuidOf(client.json("save_xslt", args("build", mail.build(), "name", index + "-XSLT",
                "index_plan", plan)));
        final String pipeline = uuidOf(agreed("create_indexing_pipeline", args("build", mail.build(),
                "name", index + " - Indexing", "template_uuid", template, "xslt_uuid", xslt, "index_name", index,
                "cluster_uuid", cluster.getUuid())));
        assertThat(stepSample(pipeline, List.of(mail.events()))).containsEntry("verdict", "clean");

        // Said while the template is agreed, so another name can be chosen.
        final Map<String, Object> agreedTemplate = agreed("propose_index_template", args("pipeline_uuid", pipeline,
                "plan", plan, "events_stream_ids", List.of(mail.events()), "without_example", true));
        assertThat(agreedTemplate).containsEntry("agreed", true);
        assertThat(String.valueOf(agreedTemplate.get("existing_index")))
                .contains("'" + index + "' already exists on cluster " + FIXTURE_CLUSTER + " (existing) (a data "
                          + "stream), holding 1 document(s)");
        apply((String) agreedTemplate.get("dev_tools"));

        // The first run stops before anything is asked or processed, with the drop for the admin.
        final Map<String, Object> filterArgs = args("pipeline_uuid", pipeline, "stream_ids",
                List.of(mail.events()), "source_pipeline_uuid", mail.pipelineUuid());
        final Map<String, Object> stopped = client.json("create_processor_filter", filterArgs);
        dump("create_processor_filter index_exists", stopped);
        assertThat(stopped).containsEntry("status", "index_exists").containsEntry("exists_as", "a data stream")
                .containsEntry("documents", 1L).doesNotContainKey("filter_id");
        assertThat(String.valueOf(stopped.get("hint"))).contains("don't change the translation or its XSLT");
        final List<Map<String, Object>> actions = list(stopped, "user_actions");
        assertThat(actions).extracting(action -> action.get("request"))
                .containsExactly("DELETE _data_stream/" + index);

        // Said dropped too soon: checked, still stopped.
        final Map<String, Object> early = new LinkedHashMap<>(filterArgs);
        early.put("index_dropped", true);
        assertThat(client.json("create_processor_filter", early)).containsEntry("status", "index_exists");

        // Dropped by the admin (and its template, which would make it again): indexed, counted.
        assertThat(node.request("DELETE", "/_data_stream/" + index, null).isSuccess()).isTrue();
        node.deleteIndexTemplate(foreign);
        final Map<String, Object> started = agreed("create_processor_filter", early);
        assertThat(started).containsEntry("enabled", true);
        processAll();
        final Map<String, Object> done = client.json("wait_for_processing", args("pipeline_uuid", pipeline,
                "stream_ids", List.of(mail.events()), "expect_events", false, "filter_id", started.get("filter_id"),
                "timeout_seconds", 10));
        assertThat(done).as("indexed with no Error stream: %s", done.get("streams")).containsEntry("gate", "pass");
        node.refresh(index);
        assertThat(node.count(index, null)).as("only the build's 3 events").isEqualTo(3);
    }

    private long term(final String login) {
        return node.count("e2e-users-" + STAMP + "-v1", "{\"term\": {\"users.login\": \"" + login + "\"}}");
    }

    // An indexing template reading Events into Elasticsearch, as the live one is.
    private String eventsTemplate() {
        return elasticEventsTemplate(FIXTURE_TEMPLATE, "Fixture for TestE2eUsersAggregate");
    }

    // The Elastic Cluster doc for the test node.
    private DocRef liveCluster() {
        return liveElasticCluster(node, FIXTURE_CLUSTER);
    }

    // The cluster admin applies a Dev Tools request the user was given.
    private void apply(final String devTools) {
        final String indexTemplate = applyDevTools(node, devTools);
        if (indexTemplate != null) {
            indexTemplates.add(indexTemplate);
        }
    }

    private static String compactXml(final String xml) {
        return xml.replaceAll(">\\s+<", "><").strip();
    }

    private static Map<String, Object> obj(final Object... keysAndValues) {
        final Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            out.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return out;
    }
}
