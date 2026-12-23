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
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticIndexDoc;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The Elasticsearch index steps' own forms, walked through the REAL tools on a real Stroom and Elasticsearch:
///
/// * create_index_doc offers the next free version of the index name: `<base>-v1` already on the cluster, it
///   makes `<base>-v2` and says why;
/// * a stand-in for none left out where the user was asked about it (the host name) is kept in another field it
///   wasn't found in when the plan was drafted: a catch-all event's code `Unknown`, from a later stream, is
///   indexed;
/// * verify_index given no columns makes its dashboard with the plan's own (time, event code, host, ...), and a
///   re-run keeps them.
///
/// The node is [ElasticTestNode]'s (`STROOM_TEST_ELASTIC_URL`): skipped without one unless
/// `STROOM_TEST_ELASTIC_REQUIRED=true`. What the test made there is removed after it.
@SuppressWarnings("unchecked")
class TestE2eElasticIndexForms extends AbstractE2eTest {

    private static final String STAMP = Long.toString(System.currentTimeMillis(), 36);
    // Two hosts unknown; no event of an unknown kind in the sample the plan is drafted from.
    private static final String SAMPLE = """
            time,user,host,ip,result
            2026-09-28T10:00:00,alice,ws01,10.0.0.1,ok
            2026-09-28T10:05:00,bob,Unknown,10.0.0.2,fail
            2026-09-28T10:07:30,carol,Unknown,10.0.0.3,ok
            """;
    // A later stream: an event the translation can't tell the kind of, its code 'Unknown'.
    private static final String LATER = """
            time,user,host,ip,result
            2026-09-28T11:00:00,dave,ws04,10.0.0.4,odd
            """;
    private static final String XSLT = CSV_XSLT.replace("<TypeId>Logon</TypeId>",
            "<TypeId><xsl:value-of select=\"if (data[@name='result']/@value = 'odd') then 'Unknown' else "
            + "'Logon'\" /></TypeId>");

    @Inject
    private ElasticIndexStore elasticIndexStore;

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
            node.request("DELETE", "/_data_stream/" + index + "*", null);
            node.deleteIndices(index + "*");
        }
        indexTemplates.forEach(node::deleteIndexTemplate);
    }

    @Test
    void theIndexStepsAskTheirOwnQuestionsAndKeepAStandInToTheFieldsItWasAskedAbout() {
        assertThat(XSLT).contains("then 'Unknown'");
        final Onboarded source = onboard(new Case("idxforms-" + STAMP, "Event Data (Text)", SAMPLE, CSV_SPLITTER,
                XSLT));
        final String base = "e2e-idxforms-" + STAMP;
        indices.add(base);
        final String taken = base + "-v1";
        final String free = base + "-v2";
        node.createIndex(taken, "{}");
        final DocRef cluster = liveElasticCluster(node, "E2E Live Elasticsearch (index forms)");
        final String template = elasticEventsTemplate("E2E Events to Elasticsearch (index forms)",
                "Fixture for TestE2eElasticIndexForms");
        final List<Long> sample = List.of(source.events());

        // The plan, drafted from the sample: 'Unknown' put to the user for the host name, the recommended answer
        // (leave it out) taken.
        final Map<String, Object> plan = map(agreed("draft_index_mapping", args("backend", "elasticsearch",
                "index_name", taken, "convention", "ecs", "events_stream_ids", sample, "without_example", true)),
                "plan");
        dump("draft_index_mapping", plan);
        final String codeField = fieldFrom(plan, "EventDetail/TypeId");
        final String hostField = fieldFrom(plan, "EventSource/Device/HostName");
        assertThat(list(plan, "stand_in_fields")).singleElement().satisfies(scope ->
                assertThat(scope).containsEntry("value", "Unknown")
                        .containsEntry("fields", List.of(hostField)));

        // The index doc: v1 is on the cluster, so the form offers v2, and says why.
        final Map<String, Object> made = agreed("create_index_doc", args("build", source.build(), "backend",
                "elasticsearch", "name", source.feed() + " Index", "time_field", "@timestamp", "index_name", taken,
                "cluster_uuid", cluster.getUuid()));
        dump("create_index_doc", made);
        assertThat(made).containsEntry("index name", free);
        assertThat(String.valueOf(made.get("index_version"))).startsWith("v2, the next free version: v1 is in use")
                .contains(taken);
        final String indexDoc = uuidOf(made);
        assertThat(asUser(admin, () -> elasticIndexStore.readDocument(new DocRef(ElasticIndexDoc.TYPE, indexDoc)))
                .getIndexName()).isEqualTo(free);

        // Indexed from the plan carried to v2: the sample and the later stream with its catch-all event.
        final Map<String, Object> carried = map(json("draft_index_mapping", args("backend", "elasticsearch",
                "index_name", free, "convention", "ecs", "events_stream_ids", sample, "without_example", true)),
                "plan");
        final String indexXslt = uuidOf(json("save_xslt", args("build", source.build(), "name",
                source.feed() + "-Indexing", "index_plan", carried)));
        final String indexing = uuidOf(agreed("create_indexing_pipeline", args("build", source.build(),
                "name", source.feed() + "-Indexing", "template_uuid", template, "xslt_uuid", indexXslt,
                "index_name", free, "cluster_uuid", cluster.getUuid())));
        final Map<String, Object> agreedTemplate = agreed("propose_index_template", args("pipeline_uuid", indexing,
                "plan", carried, "events_stream_ids", sample, "without_example", true));
        final String indexTemplate = applyDevTools(node, (String) agreedTemplate.get("dev_tools"));
        if (indexTemplate != null) {
            indexTemplates.add(indexTemplate);
        }
        final long laterRaw = upload(source.feed(), LATER);
        agreed("create_processor_filter", args("pipeline_uuid", source.pipelineUuid(), "stream_ids",
                List.of(laterRaw)));
        processAll();
        final Map<String, Object> translated = json("wait_for_processing", args("pipeline_uuid",
                source.pipelineUuid(), "stream_ids", List.of(laterRaw), "timeout_seconds", 10));
        assertThat(translated).as("translated: %s", translated.get("streams")).containsEntry("gate", "pass");
        final long laterEvents = number(((List<?>) list(translated, "streams").getFirst().get("events"))
                .getFirst());
        final List<Long> events = List.of(source.events(), laterEvents);
        assertThat(stepSample(indexing, events)).containsEntry("verdict", "clean");
        final Map<String, Object> started = agreed("create_processor_filter", args("pipeline_uuid", indexing,
                "stream_ids", events, "source_pipeline_uuid", source.pipelineUuid()));
        processAll();
        final Map<String, Object> done = json("wait_for_processing", args("pipeline_uuid", indexing, "stream_ids",
                events, "expect_events", false, "filter_id", started.get("filter_id"), "timeout_seconds", 10));
        assertThat(done).as("indexed: %s", done.get("streams")).containsEntry("gate", "pass");
        node.refresh(free);
        assertThat(node.count(free, null)).isEqualTo(4);
        // The catch-all's code kept; the hosts the user left out, left out.
        assertThat(node.count(free, "{\"term\": {\"" + codeField + "\": \"Unknown\"}}")).isEqualTo(1);
        assertThat(node.count(free, "{\"term\": {\"" + hostField + "\": \"Unknown\"}}")).isZero();
        assertThat(node.count(free, "{\"term\": {\"" + hostField + "\": \"ws04\"}}")).isEqualTo(1);

        // verify_index with no columns given: the plan's own, ticked in its form.
        final int before = client.forms().size();
        final Map<String, Object> verified = agreed("verify_index", args("build", source.build(), "index_uuid",
                indexDoc, "backend", "elasticsearch", "stream_ids", events, "expected_documents", 4,
                "pipeline_uuid", indexing));
        dump("verify_index", verified);
        assertThat(list(verified, "checks")).allSatisfy(check -> assertThat(check).containsEntry("pass", true));
        final List<String> columns = strings(map(verified, "dashboard"), "columns");
        assertThat(columns).contains("@timestamp", codeField, hostField);
        assertThat(formsText(formsSince(before))).contains(codeField, hostField);

        // Run again: the columns the user chose stand, not asked again.
        final int asked = client.forms().size();
        final Map<String, Object> again = agreed("verify_index", args("build", source.build(), "index_uuid",
                indexDoc, "backend", "elasticsearch", "stream_ids", events, "expected_documents", 4,
                "pipeline_uuid", indexing));
        assertThat(strings(map(again, "dashboard"), "columns")).isEqualTo(columns);
        assertThat(formsText(formsSince(asked))).doesNotContain("Dashboard columns");
    }

    // The plan's field read from an Events path.
    private static String fieldFrom(final Map<String, Object> plan, final String source) {
        return list(plan, "fields").stream()
                .filter(field -> source.equals(field.get("source")))
                .map(field -> (String) field.get("name"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No field from " + source + ": " + plan.get("fields")));
    }
}
