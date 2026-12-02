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
import stroom.mcp.impl.McpTestClient;
import stroom.search.elastic.ElasticTestNode;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Nested Data indexed into Elasticsearch (decided by the user, 2026-12-02): eval case 134's
/// StrongAuthenticationMethod, a structured old/new value written as a Data per item (Lane 11), whose names are the
/// same in each event, drafted as a field per name, its items pooled; and name/value items whose names vary between
/// events, drafted as one object Elasticsearch maps dynamically (decided by the user, 2026-12-02, replacing a
/// flattened field): each name a field of its own as it first arrives, a number typed long, a value a later event
/// gives a name of another type dropped (listed in that document's `_ignored`) rather than the document refused. The
/// real tools on a real Stroom and Elasticsearch: drafted, the indexing XSLT generated, the template proposed and
/// applied, the events indexed, the nested values searched in Elasticsearch and through Stroom (search_events and
/// esql_query on the Elastic Index doc, which lists the names mapped dynamically).
///
/// The node is [ElasticTestNode]'s (`STROOM_TEST_ELASTIC_URL`): skipped without one unless
/// `STROOM_TEST_ELASTIC_REQUIRED=true`. What the test made there is removed after it.
@SuppressWarnings("unchecked")
class TestE2eNestedDataIndexing extends AbstractE2eTest {

    private static final String FIXTURE_TEMPLATE = "E2E Events to Elasticsearch (nested Data)";
    private static final String FIXTURE_CLUSTER = "E2E Live Elasticsearch (nested Data)";
    private static final String STAMP = Long.toString(System.currentTimeMillis(), 36);
    // Each user's methods (MethodType, the first the default), and one detail whose name differs from user to user,
    // with its version: kim's Browser version is text where ari's, first, was a number.
    private static final String SAMPLE = """
            time,user,methods,detail,value,version
            2026-11-20T08:16:49,ari,6;7,Browser,Firefox,128
            2026-11-20T08:17:27,eli,6,Device,Laptop,2
            2026-11-20T08:18:02,sam,3;7;6,Os,Windows,11
            2026-11-20T08:19:40,kim,6,Browser,Chrome,beta
            """;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    // Written by hand as Lane 11 writes a structured new value: a list of objects a Data per position (1-based),
    // name/value items a Data per name.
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
                  <xsl:variable name="time" select="data[@name='time']/@value" />
                  <EventTime><TimeCreated><xsl:value-of
                      select="stroom:format-date($time, 'yyyy-MM-dd''T''HH:mm:ss')" /></TimeCreated></EventTime>
                  <EventSource>
                    <System><Name>Directory</Name><Environment>Dev</Environment></System>
                    <Generator>e2e-translation</Generator>
                    <Device><HostName>dir01</HostName></Device>
                    <User><Id>admin</Id></User>
                  </EventSource>
                  <EventDetail>
                    <TypeId>Update user</TypeId>
                    <Description>User updated</Description>
                    <Update>
                      <After>
                        <User>
                          <Id><xsl:value-of select="data[@name='user']/@value" /></Id>
                          <Data Name="StrongAuthenticationMethod">
                            <xsl:for-each select="tokenize(data[@name='methods']/@value, ';')">
                              <Data Name="{position()}">
                                <Data Name="MethodType" Value="{.}" />
                                <Data Name="Default" Value="{position() = 1}" />
                              </Data>
                            </xsl:for-each>
                          </Data>
                          <Data Name="AdditionalDetails">
                            <Data Name="UserType" Value="Member" />
                            <Data Name="MethodType" Value="{tokenize(data[@name='methods']/@value, ';')[1]}" />
                            <Data Name="{data[@name='detail']/@value}" Value="{data[@name='value']/@value}" />
                            <Data Name="{data[@name='detail']/@value}Version" Value="{data[@name='version']/@value}" />
                          </Data>
                        </User>
                      </After>
                    </Update>
                  </EventDetail>
                </Event>
              </xsl:template>
            </xsl:stylesheet>""";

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
    void nestedDataIsDraftedIndexedAndItsNestedValuesSearched() {
        final Onboarded users = onboard(new Case("nested-" + STAMP, "Event Data (Text)", SAMPLE, CSV_SPLITTER,
                XSLT));
        final String index = "e2e-nested-" + STAMP + "-v1";
        indices.add(index);
        final DocRef cluster = liveElasticCluster(node, FIXTURE_CLUSTER);
        final String template = elasticEventsTemplate(FIXTURE_TEMPLATE, "Fixture for TestE2eNestedDataIndexing");

        // Drafted from the Events: the fixed names a field each, the varying ones one object mapped dynamically.
        final Map<String, Object> drafted = agreed("draft_index_mapping", args("backend", "elasticsearch",
                "index_name", index, "events_stream_ids", List.of(users.events()), "convention", "ecs",
                "without_example", true));
        dump("draft_index_mapping", drafted);
        final Map<String, Object> plan = map(drafted, "plan");
        final List<Map<String, Object>> fields = list(plan, "fields");
        final String methodType = nameReading(fields,
                "EventDetail/Update/After/User/Data[@Name='StrongAuthenticationMethod']/Data/"
                + "Data[@Name='MethodType']/@Value");
        final Map<String, Object> details = fields.stream()
                .filter(field -> "EventDetail/Update/After/User/Data[@Name='AdditionalDetails']"
                        .equals(field.get("source")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no field of AdditionalDetails in " + fields));
        assertThat(details).containsEntry("type", "dynamic");
        assertThat((List<Object>) drafted.get("nested_data")).hasSize(2);
        assertThat(drafted).doesNotContainKeys("data_sources", "fields_not_in_sample");
        assertThat((List<Object>) drafted.get("populated_paths_not_mapped")).noneMatch(path -> String.valueOf(path)
                .contains("/Data"));

        final String xslt = uuidOf(client.json("save_xslt", args("build", users.build(), "name", index + "-XSLT",
                "index_plan", plan)));
        final String pipeline = uuidOf(agreed("create_indexing_pipeline", args("build", users.build(),
                "name", index + " - Indexing", "template_uuid", template, "xslt_uuid", xslt, "index_name", index,
                "cluster_uuid", cluster.getUuid())));
        final Map<String, Object> stepped = stepSample(pipeline, List.of(users.events()));
        assertThat(stepped).as("stepped clean: %s", stepped.get("groups")).containsEntry("verdict", "clean");

        // The template maps the varying names' object dynamically, with the two guards, and the check says so.
        final Map<String, Object> agreedTemplate = agreed("propose_index_template", args("pipeline_uuid", pipeline,
                "plan", plan, "events_stream_ids", List.of(users.events()), "without_example", true));
        assertThat(agreedTemplate).containsEntry("agreed", true);
        assertThat(String.valueOf(agreedTemplate.get("template"))).contains("dynamic=true", "subobjects=false",
                "ignore_malformed=true", "ignore_dynamic_beyond_limit=true").doesNotContain("flattened");
        assertThat(String.valueOf(agreedTemplate)).contains("mapped dynamically")
                .contains("ignore_dynamic_beyond_limit are set");
        apply((String) agreedTemplate.get("dev_tools"));
        final String indexDoc = uuidOf(agreed("create_index_doc", args("build", users.build(), "backend",
                "elasticsearch", "name", index, "time_field", "@timestamp", "index_name", index, "cluster_uuid",
                cluster.getUuid())));

        final Map<String, Object> started = agreed("create_processor_filter", args("pipeline_uuid", pipeline,
                "stream_ids", List.of(users.events()), "source_pipeline_uuid", users.pipelineUuid()));
        processAll();
        final Map<String, Object> done = client.json("wait_for_processing", args("pipeline_uuid", pipeline,
                "stream_ids", List.of(users.events()), "expect_events", false, "filter_id",
                started.get("filter_id"), "timeout_seconds", 10));
        assertThat(done).as("indexed with no Error stream: %s", done.get("streams")).containsEntry("gate", "pass");
        node.refresh(index);
        assertThat(node.count(index, null)).as("the index holds the 4 events, kim's too").isEqualTo(4);

        // A fixed name's nested value searched: MethodType 7 is in two users' lists, at whichever position.
        assertThat(node.count(index, "{\"term\": {\"" + methodType + "\": \"7\"}}")).isEqualTo(2);
        assertThat(node.count(index, "{\"term\": {\"" + methodType + "\": \"3\"}}")).isEqualTo(1);
        // The varying names, each a field of its own, typed as it first arrived: numbers long.
        final String dynamic = String.valueOf(details.get("name"));
        assertThat(mappedType(index, dynamic + ".MethodType")).isEqualTo("long");
        assertThat(mappedType(index, dynamic + ".BrowserVersion")).isEqualTo("long");
        assertThat(mappedType(index, dynamic + ".Browser")).isEqualTo("keyword");
        assertThat(node.count(index, "{\"term\": {\"" + dynamic + ".Device\": \"Laptop\"}}")).isEqualTo(1);
        assertThat(node.count(index, "{\"term\": {\"" + dynamic + ".UserType\": \"Member\"}}")).isEqualTo(4);
        assertThat(node.count(index, "{\"range\": {\"" + dynamic + ".MethodType\": {\"gte\": 6}}}")).isEqualTo(3);
        // kim's Browser version, text where the name is long, is dropped and listed in _ignored; the document and
        // its other names are kept.
        assertThat(ignored(index)).containsExactly(List.of(dynamic + ".BrowserVersion"));
        assertThat(node.count(index, "{\"term\": {\"" + dynamic + ".Browser\": \"Chrome\"}}")).isEqualTo(1);
        assertThat(node.count(index, "{\"range\": {\"" + dynamic + ".BrowserVersion\": {\"gte\": 100}}}"))
                .isEqualTo(1);

        // Through Stroom: the Elastic Index doc lists the names mapped dynamically (read from the index's mapping
        // as it is now), and search_events and esql_query read them.
        final String described = McpTestClient.text(client.call("describe_data_source", args("data_source",
                indexDoc)));
        dump("describe_data_source", Map.of("text", described));
        assertThat(described).contains(dynamic + ".MethodType", dynamic + ".BrowserVersion", dynamic + ".Device");
        final Map<String, Object> found = json("search_events", args("index", indexDoc, "where",
                List.of(Map.of("field", dynamic + ".Device", "value", "Laptop"))));
        dump("search_events", found);
        assertThat(((Number) found.get("total")).longValue()).isEqualTo(1L);
        final Map<String, Object> esql = json("esql_query", args("index", indexDoc, "pipeline",
                "| WHERE `" + dynamic + ".MethodType` >= 6 | STATS n = COUNT(*), versions = COUNT(`" + dynamic
                + ".BrowserVersion`)"));
        dump("esql_query", esql);
        assertThat(String.valueOf(esql.get("rows"))).isEqualTo("[[3, 1]]");

        // verify_index reads _ignored through Stroom (Elastic Index doc's reader): kim's Browser version dropped in
        // one of the 4 documents, a type clash below the dynamic object, said with its fix; not a failure, as the
        // plan doesn't name the field and the other documents hold it.
        final Map<String, Object> verified = agreed("verify_index", args("build", users.build(), "index_uuid",
                indexDoc, "backend", "elasticsearch", "stream_ids", List.of(users.events()), "expected_documents", 4,
                "fields", List.of("@timestamp", methodType), "pipeline_uuid", pipeline));
        dump("verify_index", verified);
        final Map<String, Object> dropped = map(verified, "dropped_fields");
        assertThat(List.of(((Number) dropped.get("documents")).longValue(),
                ((Number) dropped.get("documents_dropping")).longValue())).containsExactly(4L, 1L);
        assertThat(dropped).doesNotContainKey("blocking");
        final List<Map<String, Object>> droppedFields = list(dropped, "fields");
        assertThat(droppedFields).hasSize(1);
        assertThat(droppedFields.getFirst()).containsEntry("field", dynamic + ".BrowserVersion");
        assertThat(((Number) droppedFields.getFirst().get("documents")).longValue()).isEqualTo(1L);
        assertThat(String.valueOf(droppedFields.getFirst().get("why"))).contains("A type clash", "as long",
                "a name below " + dynamic);
        assertThat(list(verified, "checks")).noneMatch(check -> String.valueOf(check.get("check"))
                .contains("dropped by Elasticsearch"));
    }

    // The type Elasticsearch mapped a field as.
    private String mappedType(final String index, final String field) {
        final ElasticTestNode.Response response = node.request("GET", "/" + index + "/_mapping/field/" + field, null);
        assertThat(response.isSuccess()).as("mapping of %s: %s", field, response.body()).isTrue();
        final List<String> types = new ArrayList<>();
        read(response.body()).forEach(backing -> backing.path("mappings").forEach(mapping -> mapping.path("mapping")
                .forEach(spec -> types.add(spec.path("type").asString()))));
        assertThat(types).as("%s mapped in %s", field, response.body()).hasSize(1);
        return types.getFirst();
    }

    // The fields Elasticsearch left unindexed in each document that has any (_ignored).
    private List<List<String>> ignored(final String index) {
        final ElasticTestNode.Response response = node.request("POST", "/" + index + "/_search",
                "{\"query\": {\"exists\": {\"field\": \"_ignored\"}}, \"fields\": [\"_ignored\"], \"_source\": false}");
        assertThat(response.isSuccess()).as("_ignored of %s: %s", index, response.body()).isTrue();
        final List<List<String>> out = new ArrayList<>();
        read(response.body()).path("hits").path("hits").forEach(hit -> {
            final List<String> fields = new ArrayList<>();
            hit.path("_ignored").forEach(field -> fields.add(field.asString()));
            out.add(fields);
        });
        return out;
    }

    private static JsonNode read(final String json) {
        try {
            return MAPPER.readTree(json);
        } catch (final RuntimeException e) {
            throw new AssertionError("not JSON: " + json, e);
        }
    }

    private static String nameReading(final List<Map<String, Object>> fields, final String source) {
        return fields.stream()
                .filter(field -> source.equals(field.get("source")))
                .map(field -> String.valueOf(field.get("name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no field reads " + source + " in " + fields));
    }

    // The cluster admin applies a Dev Tools request the user was given.
    private void apply(final String devTools) {
        final String indexTemplate = applyDevTools(node, devTools);
        if (indexTemplate != null) {
            indexTemplates.add(indexTemplate);
        }
    }
}
