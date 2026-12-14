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
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Record field names holding white space along the whole path to an index (decided by the user 2026-12-13), with
/// the REAL tools on a real Stroom and Elasticsearch: a CSV sample whose headings are spaced, padded and
/// double-spaced is uploaded, its Data Splitter built and saved, its translation drafted and saved, and processed
/// into Events whose Data names hold spaces; an index is planned for those Data under names holding spaces (given
/// padded and double-spaced, planned normalised), its indexing pipeline made and the Events processed into it, in
/// Elasticsearch and in Lucene; and each is searched with search_events by those names, given padded and
/// double-spaced, the right event's values coming back.
///
/// The Elasticsearch node is [ElasticTestNode]'s (`STROOM_TEST_ELASTIC_URL`): skipped without one unless
/// `STROOM_TEST_ELASTIC_REQUIRED=true`. What the test made there is removed after it.
@SuppressWarnings("unchecked")
class TestE2eSpacedFieldNamesIndexedPipeline extends AbstractE2eTest {

    private static final String STAMP = Long.toString(System.currentTimeMillis(), 36);
    private static final String FIXTURE_TEMPLATE = "E2E Events to Elasticsearch (spaced names)";
    private static final String FIXTURE_CLUSTER = "E2E Live Elasticsearch (spaced names)";
    // Headings spaced (Host Name), padded ( Src IP ,  Zone Name ) and double-spaced (User  Name, Session  Id).
    private static final String CSV = "time,Host Name, Src IP ,User  Name,action,Session  Id, Zone Name \n"
                                      + "2026-10-01T10:00:00Z,gw01,10.0.0.1,alice,login,s1,red\n"
                                      + "2026-10-01T10:01:00Z,gw02,10.0.0.2,bob,login,s2,blue\n"
                                      + "2026-10-01T10:02:00Z,gw03,10.0.0.3,carol,login,s3,red\n";
    private static final String SESSION_SOURCE = "EventDetail/Authenticate/Data[@Name='Session Id']/@Value";
    private static final String ZONE_SOURCE = "EventDetail/Authenticate/Data[@Name='Zone Name']/@Value";
    private static final String FROM = "2026-10-01T00:00:00.000Z";
    private static final String TO = "2026-10-02T00:00:00.000Z";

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
    void spacedRecordFieldNamesAreTranslatedIndexedAndSearchedByTheirNamesHoweverSpaced() {
        node = ElasticTestNode.getOrSkip();
        final String build = "spaced-index-" + STAMP;
        final String feed = "SPACED-INDEX-" + STAMP.toUpperCase(Locale.ROOT);
        final Translated translated = translated(build, feed);

        // The Events' Data names hold their spaces, normalised.
        assertThat(translated.events()).hasSize(3);
        assertThat(translated.events()).extracting(event -> data(event, "Session Id"))
                .containsExactly("s1", "s2", "s3");
        assertThat(translated.events()).extracting(event -> data(event, "Zone Name"))
                .containsExactly("red", "blue", "red");
        assertThat(translated.events()).extracting(event -> textAt(event, "EventSource/User/Id"))
                .containsExactly("alice", "bob", "carol");

        final String elastic = elasticIndexed(build, translated);
        assertFoundBySpacedNames("elasticsearch", elastic);

        final String lucene = luceneIndexed(build, translated);
        assertFoundBySpacedNames("lucene", lucene);
    }

    // --------------------------------------------------------------------------------

    // The sample uploaded, its Data Splitter saved, its translation drafted, saved and processed into Events.
    private Translated translated(final String build, final String feed) {
        createFeed(build, feed);
        final List<Long> streams = List.of(upload(feed, CSV));
        surveyed(build, feed, streams);
        final Map<String, Object> splitter = agreed("build_data_splitter", args("stream_ids", streams,
                "save_as", feed + "-DS", "build", build));
        dump("build_data_splitter", splitter.get("stroom_check"));
        assertThat(splitter).doesNotContainKey("not_saved");
        final String converter = (String) map(splitter, "saved").get("uuid");

        final Map<String, Object> draft = agreed("draft_translation_mapping", args("stream_ids", streams,
                "build", build, "schema_version", VERSION, "system_name", "E2E", "environment", "Test"));
        dump("draft_translation_mapping notes", draft.get("notes"));
        assertThat(draft).doesNotContainKey("name_clashes");
        final Map<String, Object> mapping = new LinkedHashMap<>(map(draft, "mapping"));
        assertThat(commonFields(mapping)).containsEntry("EventSource/Device/HostName", "Host Name")
                .containsEntry("EventSource/Client/IPAddress", "Src IP")
                .containsEntry("EventSource/User/Id", "User Name");
        mapping.put("events", List.of(logon(Map.of("Session Id", "Session Id", "Zone Name", "Zone Name"))));

        surveyAndCatalogue(build);
        final Map<String, Object> built = agreed("build_translation_xslt", args("mapping", timeChosen(mapping),
                "stream_ids", streams, "build", build, "name", feed + "-Events", "schema_version", VERSION,
                "event_source_choices", CHAT_GENERATOR));
        assertThat(built.get("ok")).as("built: %s", built.get("problems")).isEqualTo(true);
        final String xslt = (String) map(built, "saved").get("uuid");
        final String pipeline = (String) createPipeline(build, feed + "-Events", templateUuid("translation",
                        "Event Data (Text)"), docProperty("translationFilter", "xslt", xslt, "XSLT"),
                docProperty("dsParser", "textConverter", converter, "TextConverter")).get("uuid");
        final Map<String, Object> stepped = stepSample(pipeline, streams);
        assertThat(stepped.get("verdict")).as("stepped: %s", stepped.get("groups")).isEqualTo("clean");
        final Map<String, Object> done = process(pipeline, streams);
        dump("wait_for_processing", done);
        assertThat(done).as("processed with no error: %s", done.get("problems")).containsEntry("gate", "pass");
        final List<Long> events = ids(list(done, "streams").getFirst(), "events");
        assertThat(events).hasSize(1);
        return new Translated(pipeline, events.getFirst(), children(parse(storedText(events.getFirst()))
                .getDocumentElement(), "Event"));
    }

    // The Events indexed into Elasticsearch: the plan's spaced names given padded and double-spaced; the Elastic
    // Index doc's UUID.
    private String elasticIndexed(final String build, final Translated translated) {
        final String index = "e2e-spaced-" + STAMP + "-v1";
        indices.add(index);
        final DocRef cluster = liveElasticCluster(node, FIXTURE_CLUSTER);
        final String template = elasticEventsTemplate(FIXTURE_TEMPLATE,
                "Fixture for TestE2eSpacedFieldNamesIndexedPipeline");
        final Map<String, Object> plan = planned("elasticsearch", index, "ecs", translated);

        final String xslt = uuidOf(client.json("save_xslt", args("build", build, "name", index + "-XSLT",
                "index_plan", plan)));
        final String pipeline = uuidOf(agreed("create_indexing_pipeline", args("build", build,
                "name", index + " - Indexing", "template_uuid", template, "xslt_uuid", xslt, "index_name", index,
                "cluster_uuid", cluster.getUuid())));
        final Map<String, Object> stepped = stepSample(pipeline, List.of(translated.eventsStream()));
        assertThat(stepped).as("stepped clean: %s", stepped.get("groups")).containsEntry("verdict", "clean");
        final Map<String, Object> proposed = agreed("propose_index_template", args("pipeline_uuid", pipeline,
                "plan", plan, "events_stream_ids", List.of(translated.eventsStream()), "without_example", true));
        assertThat(proposed).containsEntry("agreed", true);
        final String indexTemplate = applyDevTools(node, (String) proposed.get("dev_tools"));
        if (indexTemplate != null) {
            indexTemplates.add(indexTemplate);
        }
        final String indexDoc = uuidOf(agreed("create_index_doc", args("build", build, "backend",
                "elasticsearch", "name", index, "time_field", plan.get("time_field"), "index_name", index,
                "cluster_uuid", cluster.getUuid())));

        indexed(pipeline, translated);
        node.refresh(index);
        assertThat(node.count(index, null)).as("the index holds the 3 events").isEqualTo(3);
        return indexDoc;
    }

    // The Events indexed into a Lucene index doc made with the plan's fields; its UUID.
    private String luceneIndexed(final String build, final Translated translated) {
        final String name = "E2E-SPACED-" + STAMP.toUpperCase(Locale.ROOT) + "-INDEX";
        final Map<String, Object> plan = planned("lucene", name, "stroom-flat", translated);
        final Map<String, Object> index = agreed("create_index_doc", args("build", build, "backend", "lucene",
                "name", name, "time_field", plan.get("time_field")));
        dump("create_index_doc", index);
        final String xslt = uuidOf(client.json("save_xslt", args("build", build, "name", name + "-XSLT",
                "index_plan", plan)));
        final String pipeline = uuidOf(agreed("create_indexing_pipeline", args("build", build,
                "name", name + " - Indexing", "template_uuid", templateUuid("indexing", "Indexing"),
                "xslt_uuid", xslt, "index_uuid", uuidOf(index))));
        final Map<String, Object> stepped = stepSample(pipeline, List.of(translated.eventsStream()));
        assertThat(stepped).as("stepped clean: %s", stepped.get("groups")).containsEntry("verdict", "clean");
        indexed(pipeline, translated);
        return uuidOf(index);
    }

    // The index's plan, its two Data fields named with spaces given padded and double-spaced.
    private Map<String, Object> planned(final String backend,
                                        final String index,
                                        final String convention,
                                        final Translated translated) {
        final Map<String, Object> drafted = agreed("draft_index_mapping", args("backend", backend,
                "index_name", index, "events_stream_ids", List.of(translated.eventsStream()),
                "convention", convention, "without_example", true, "extra_fields", List.of(
                        Map.of("name", "  Session   Id", "type", "keyword", "source", SESSION_SOURCE),
                        Map.of("name", " Zone  Name ", "type", "keyword", "source", ZONE_SOURCE))));
        dump("draft_index_mapping " + backend, drafted);
        final Map<String, Object> plan = map(drafted, "plan");
        // Planned normalised (decided by the user 2026-12-13).
        assertThat(list(plan, "fields")).as(backend).anySatisfy(field -> assertThat(field)
                .containsEntry("name", "Session Id").containsEntry("source", SESSION_SOURCE));
        assertThat(list(plan, "fields")).as(backend).anySatisfy(field -> assertThat(field)
                .containsEntry("name", "Zone Name").containsEntry("source", ZONE_SOURCE));
        return plan;
    }

    // The Events stream processed by the indexing pipeline, with no Error stream.
    private void indexed(final String pipeline, final Translated translated) {
        final Map<String, Object> started = agreed("create_processor_filter", args("pipeline_uuid", pipeline,
                "stream_ids", List.of(translated.eventsStream()), "source_pipeline_uuid", translated.pipeline()));
        processAll();
        flushIndexShards();
        final Map<String, Object> done = client.json("wait_for_processing", args("pipeline_uuid", pipeline,
                "stream_ids", List.of(translated.eventsStream()), "expect_events", false, "filter_id",
                started.get("filter_id"), "timeout_seconds", 10));
        assertThat(done).as("indexed with no Error stream: %s", done.get("streams")).containsEntry("gate", "pass");
    }

    // search_events by the spaced names, each given padded or double-spaced: the right event's values come back.
    private void assertFoundBySpacedNames(final String backend, final String indexDoc) {
        final Map<String, Object> bySession = json("search_events", args("index", indexDoc, "where",
                List.of(Map.of("field", "  Session   Id ", "value", "s2")), "fields", List.of(" Zone  Name ",
                        "Session  Id"), "time_from", FROM, "time_to", TO));
        dump("search_events " + backend, bySession);
        assertThat(((Number) bySession.get("total")).longValue()).as(backend).isEqualTo(1L);
        final String hits = jsonOf(bySession.get("hits"));
        assertThat(hits).as(backend).contains("blue").contains("s2").doesNotContain("red")
                .doesNotContain("\"Zone Name\":\"Zone Name\"");

        final Map<String, Object> byZone = json("search_events", args("index", indexDoc, "where",
                List.of(Map.of("field", "Zone  Name", "value", "red")), "fields", List.of("Session Id"),
                "time_from", FROM, "time_to", TO));
        dump("search_events " + backend, byZone);
        assertThat(((Number) byZone.get("total")).longValue()).as(backend).isEqualTo(2L);
        assertThat(jsonOf(byZone.get("hits"))).as(backend).contains("s1").contains("s3").doesNotContain("s2");
    }

    // A logon for each login, each field given carried as Data under the name given.
    private static Map<String, Object> logon(final Map<String, String> data) {
        final List<Map<String, Object>> fields = new ArrayList<>(List.of(
                Map.of("path", "EventDetail/TypeId", "value", "Logon"),
                Map.of("path", "EventDetail/Authenticate/Action", "value", "Logon"),
                Map.of("path", "EventDetail/Authenticate/User/Id", "value", "e2e")));
        data.forEach((name, field) -> fields.add(Map.of("path", "EventDetail/Authenticate/Data", "data_name", name,
                "field", field)));
        return Map.of("name", "logon", "when", List.of(Map.of("field", "action", "equals", "login")),
                "fields", fields);
    }

    // The common entries that read a field: the element to the field.
    private static Map<String, String> commonFields(final Map<String, Object> mapping) {
        final Map<String, String> out = new LinkedHashMap<>();
        list(mapping, "common").stream().filter(entry -> entry.get("field") != null)
                .forEach(entry -> out.put(String.valueOf(entry.get("path")), String.valueOf(entry.get("field"))));
        return out;
    }

    // The Value of an Event's Data of that name, or null.
    private static String data(final Element event, final String name) {
        return descendants(event, "Data").stream()
                .filter(each -> name.equals(each.getAttribute("Name")))
                .map(each -> each.getAttribute("Value"))
                .findFirst()
                .orElse(null);
    }


    // --------------------------------------------------------------------------------


    // The translation pipeline, the Events stream it wrote, and its Events.
    private record Translated(String pipeline, long eventsStream, List<Element> events) {

    }
}
