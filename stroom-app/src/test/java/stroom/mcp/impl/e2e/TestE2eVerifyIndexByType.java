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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// verify_index on a mixed feed, on Elasticsearch (ECS) and Lucene (stroom-flat): failed logons with their client,
/// successful logons, network denies, deletes, and one rare event type past the events read. The planned fields
/// are checked by event type over the events read and tabled for every document of the stream, the rare type
/// flagged as not among the events read.
@SuppressWarnings("unchecked")
class TestE2eVerifyIndexByType extends AbstractE2eTest {

    private static final String STAMP = Long.toString(System.currentTimeMillis(), 36);
    private static final int ROWS = 3000;
    private static final int RARE_AT = 1500;
    private static final String RARE_TYPE = "Process-Execute";
    // verify_index's presence check, and the key of its table.
    private static final String PRESENCE = "each planned field present in the events read as the Events hold it, by "
                                           + "event type";
    private static final String BY_TYPE = "by_type";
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
                <xsl:variable name="t" select="string(data[@name='type']/@value)" />
                <Event>
                  <EventTime>
                    <TimeCreated>
                      <xsl:value-of
                          select="stroom:format-date(data[@name='time']/@value, 'yyyy-MM-dd''T''HH:mm:ss')" />
                    </TimeCreated>
                  </EventTime>
                  <EventSource>
                    <System><Name>Mixed</Name><Environment>Dev</Environment></System>
                    <Generator>e2e-index-side</Generator>
                    <Device><HostName>gw1</HostName></Device>
                    <xsl:if test="string(data[@name='client']/@value) != ''">
                      <Client><IPAddress><xsl:value-of select="data[@name='client']/@value" /></IPAddress></Client>
                    </xsl:if>
                    <xsl:if test="$t = ('logon', 'delete', 'process')">
                      <User><Id><xsl:value-of select="data[@name='user']/@value" /></Id></User>
                    </xsl:if>
                  </EventSource>
                  <EventDetail>
                    <xsl:choose>
                      <xsl:when test="$t = 'logon-failed'">
                        <TypeId>Logon-Failed</TypeId>
                        <Authenticate>
                          <Action>Logon</Action>
                          <User><Id><xsl:value-of select="data[@name='user']/@value" /></Id></User>
                          <Outcome>
                            <Success>false</Success>
                            <Reason><xsl:value-of select="data[@name='reason']/@value" /></Reason>
                          </Outcome>
                        </Authenticate>
                      </xsl:when>
                      <xsl:when test="$t = 'logon'">
                        <TypeId>Logon</TypeId>
                        <Authenticate>
                          <Action>Logon</Action>
                          <User><Id><xsl:value-of select="data[@name='user']/@value" /></Id></User>
                        </Authenticate>
                      </xsl:when>
                      <xsl:when test="$t = 'deny'">
                        <TypeId>Deny-TCP</TypeId>
                        <Network>
                          <Deny>
                            <Source>
                              <Device><IPAddress><xsl:value-of select="data[@name='src']/@value" /></IPAddress></Device>
                              <TransportProtocol>TCP</TransportProtocol>
                              <Port><xsl:value-of select="data[@name='sport']/@value" /></Port>
                            </Source>
                            <Destination>
                              <Device><IPAddress><xsl:value-of select="data[@name='dst']/@value" /></IPAddress></Device>
                              <Port><xsl:value-of select="data[@name='dport']/@value" /></Port>
                            </Destination>
                            <Outcome>
                              <Success>false</Success>
                              <Description><xsl:value-of select="data[@name='desc']/@value" /></Description>
                            </Outcome>
                          </Deny>
                        </Network>
                      </xsl:when>
                      <xsl:when test="$t = 'delete'">
                        <TypeId>Delete-File</TypeId>
                        <Delete>
                          <File><Path><xsl:value-of select="data[@name='path']/@value" /></Path></File>
                          <Outcome>
                            <Success>false</Success>
                            <Description><xsl:value-of select="data[@name='desc']/@value" /></Description>
                          </Outcome>
                        </Delete>
                      </xsl:when>
                      <xsl:otherwise>
                        <TypeId>Process-Execute</TypeId>
                        <Process>
                          <Action>Execute</Action>
                          <Type>Application</Type>
                          <Command><xsl:value-of select="data[@name='path']/@value" /></Command>
                        </Process>
                      </xsl:otherwise>
                    </xsl:choose>
                  </EventDetail>
                </Event>
              </xsl:template>
            </xsl:stylesheet>""";

    private ElasticTestNode node;
    private final List<String> indices = new ArrayList<>();
    private final List<String> indexTemplates = new ArrayList<>();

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
    void elasticsearchCountsTheFieldsByEventTypeWithEsql() {
        node = ElasticTestNode.getOrSkip();
        final Onboarded mixed = onboard(new Case("vbtes-" + STAMP, "Event Data (Text)", sample(), CSV_SPLITTER,
                XSLT));
        final long events = mixed.events();
        final String index = "e2e-vbt-" + STAMP + "-v1";
        indices.add(index);
        final DocRef cluster = liveElasticCluster(node, "E2E Live ES (by type)");
        final String template = elasticEventsTemplate("E2E Events to ES (by type)", "verify by type");
        final Map<String, Object> plan = map(agreed("draft_index_mapping", args("backend", "elasticsearch",
                "index_name", index, "events_stream_ids", List.of(events), "convention", "ecs",
                "without_example", true)), "plan");
        final String xslt = uuidOf(client.json("save_xslt", args("build", mixed.build(), "name", index + "-XSLT",
                "index_plan", plan)));
        final String pipeline = uuidOf(agreed("create_indexing_pipeline", args("build", mixed.build(),
                "name", index + " - Indexing", "template_uuid", template, "xslt_uuid", xslt, "index_name", index,
                "cluster_uuid", cluster.getUuid())));
        assertThat(stepSample(pipeline, List.of(events)).get("verdict")).isEqualTo("clean");
        final Map<String, Object> agreedTemplate = agreed("propose_index_template", args("pipeline_uuid", pipeline,
                "plan", plan, "events_stream_ids", List.of(events), "without_example", true));
        final String put = applyDevTools(node, (String) agreedTemplate.get("dev_tools"));
        if (put != null) {
            indexTemplates.add(put);
        }
        final String indexDoc = uuidOf(agreed("create_index_doc", args("build", mixed.build(), "backend",
                "elasticsearch", "name", index, "time_field", "@timestamp", "index_name", index, "cluster_uuid",
                cluster.getUuid())));
        final Map<String, Object> started = agreed("create_processor_filter", args("pipeline_uuid", pipeline,
                "stream_ids", List.of(events), "source_pipeline_uuid", mixed.pipelineUuid()));
        processAll();
        client.json("wait_for_processing", args("pipeline_uuid", pipeline, "stream_ids", List.of(events),
                "expect_events", false, "filter_id", started.get("filter_id"), "timeout_seconds", 30));
        node.refresh(index);

        final Map<String, Object> verified = agreed("verify_index", args("build", mixed.build(), "index_uuid",
                indexDoc, "backend", "elasticsearch", "stream_ids", List.of(events), "pipeline_uuid", pipeline));

        assertByType(verified, events, "event.code", "by Elasticsearch (ES|QL)");
    }

    @Test
    void luceneCountsTheFieldsByEventTypeWithOneGroupedSearch() {
        final Onboarded mixed = onboard(new Case("vbtlu-" + STAMP, "Event Data (Text)", sample(), CSV_SPLITTER,
                XSLT));
        final long events = mixed.events();
        final String indexName = "E2E-VBT-" + STAMP.toUpperCase() + "-V1";
        final Map<String, Object> plan = map(client.json("draft_index_mapping", Map.of("backend", "lucene",
                "index_name", indexName, "convention", "stroom-flat", "events_stream_ids", List.of(events))), "plan");
        final Map<String, Object> index = agreed("create_index_doc", Map.of("build", mixed.build(), "backend",
                "lucene", "name", indexName, "time_field", plan.get("time_field")));
        final String xsltUuid = uuidOf(client.json("save_xslt", Map.of("build", mixed.build(),
                "name", indexName + "-XSLT", "index_plan", plan)));
        final String pipelineUuid = uuidOf(agreed("create_indexing_pipeline", Map.of("build", mixed.build(),
                "name", indexName + " - Indexing", "template_uuid", templateUuid("indexing", "Indexing"),
                "xslt_uuid", xsltUuid, "index_uuid", uuidOf(index))));
        assertThat(stepSample(pipelineUuid, List.of(events)).get("verdict")).isEqualTo("clean");
        agreed("create_processor_filter", Map.of("pipeline_uuid", pipelineUuid, "stream_ids", List.of(events),
                "source_pipeline_uuid", mixed.pipelineUuid()));
        processAll();
        flushIndexShards();
        client.json("wait_for_processing", Map.of("pipeline_uuid", pipelineUuid, "stream_ids", List.of(events),
                "expect_events", false, "timeout_seconds", 30));

        final Map<String, Object> verified = agreed("verify_index", args("build", mixed.build(), "index_uuid",
                uuidOf(index), "backend", "lucene", "stream_ids", List.of(events), "pipeline_uuid", pipelineUuid));

        assertByType(verified, events, "TypeId", "by Stroom");
    }

    // The presence check passed over the events read, and the table of every document shows each type, the rare one
    // past the events read flagged.
    private static void assertByType(final Map<String, Object> verified,
                                     final long events,
                                     final String typeField,
                                     final String counted) {
        final Map<String, Object> presence = ((List<Map<String, Object>>) verified.get("checks")).stream()
                .filter(check -> PRESENCE.equals(check.get("check")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no presence check in " + verified));
        assertThat(presence).as(String.valueOf(presence)).containsEntry("pass", true)
                .containsEntry("counted", counted).containsEntry("types", 4);
        final Map<String, Object> byType = (Map<String, Object>) verified.get(BY_TYPE);
        assertThat(byType).as(String.valueOf(byType)).containsEntry("type_field", typeField)
                .containsEntry("counted", counted + ", every document of streams [" + events + "]");
        assertThat(String.valueOf(byType.get("table")))
                .contains("| (documents) | 1,199 | 900 | 600 | 300 | 1 |")
                .contains(RARE_TYPE);
        assertThat((List<String>) byType.get("flags")).anySatisfy(flag -> assertThat(flag)
                .startsWith("Event types not among the events read")
                .endsWith(RARE_TYPE + " (1)"));
        assertThat(verified.get("passed")).as(String.valueOf(verified.get("checks"))).isEqualTo(true);
    }

    private static String sample() {
        final StringBuilder sb = new StringBuilder("time,type,user,client,src,sport,dst,dport,path,reason,desc\n");
        final LocalDateTime start = LocalDateTime.of(2026, 11, 20, 8, 0, 0);
        final DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
        final String[] users = {"alice", "bob", "carol", "dave"};
        for (int i = 0; i < ROWS; i++) {
            final String time = start.plusSeconds(i).format(format);
            final String user = i == 2222 ? "eve" : users[i % users.length];
            final String row;
            if (i == RARE_AT) {
                row = String.join(",", time, "process", "mallory", "", "", "", "", "", "/usr/bin/nc", "", "");
            } else {
                switch (i % 10) {
                    case 0, 1, 2, 3 -> row = String.join(",", time, "logon-failed", user, "10.0.0." + (i % 50 + 1),
                            "", "", "", "", "", i == 2500 ? "AccountLocked" : "IncorrectPassword", "");
                    case 4, 5, 6 -> row = String.join(",", time, "logon", user, "10.0.1." + (i % 50 + 1), "", "", "",
                            "", "", "", "");
                    case 7, 8 -> row = String.join(",", time, "deny", "", "", "192.168.1." + (i % 20 + 1),
                            String.valueOf(40000 + i % 100), "8.8.8.8", i == 2777 ? "4444" : "53", "", "",
                            "blocked by policy");
                    default -> row = String.join(",", time, "delete", user, "", "", "", "", "", "/tmp/f" + (i % 5),
                            "", "access denied");
                }
            }
            sb.append(row).append('\n');
        }
        return sb.toString();
    }
}
