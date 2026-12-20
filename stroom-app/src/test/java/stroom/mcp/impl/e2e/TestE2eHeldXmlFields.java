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

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A delimited column holding XML (`xml_fields`), read through its nodes, built, stepped and processed end to end
/// with the REAL tools on a real Stroom (an external report of 2026-12-20: the generated XSLT logged "No rule reads
/// field payload" for the column, so stepping counted every record with an error and processing wrote an Error stream
/// beside the valid Events).
@SuppressWarnings("unchecked")
class TestE2eHeldXmlFields extends AbstractE2eTest {

    private static final String STAMP = String.valueOf(System.currentTimeMillis() % 100_000);
    // The report's sample: a CSV with a heading, its third column an XML document.
    private static final String CSV = """
            ts,host,payload
            1700000000000,relay-a,<msg><sender>alice@example.org</sender><rcpt>bob@example.org</rcpt>\
            <subj>Status</subj></msg>
            1700000060000,relay-b,<msg><sender>carol@example.org</sender><rcpt>dave@example.org</rcpt>\
            <subj>Agenda</subj></msg>
            """;

    @Test
    void aColumnHoldingXmlReadThroughItsNodesStepsCleanAndProcessesWithNoErrorStream() {
        final String build = "held-xml-" + STAMP;
        final String feed = "HELD-XML-" + STAMP;
        createFeed(build, feed);
        final List<Long> streams = List.of(upload(feed, CSV));
        surveyed(build, feed, streams);
        final Map<String, Object> splitter = agreed("build_data_splitter", args("stream_ids", streams,
                "save_as", feed + "-DS", "build", build, "spec", args("kind", "delimited", "header", true)));
        assertThat(splitter).doesNotContainKey("not_saved");
        final String converter = (String) map(splitter, "saved").get("uuid");

        final Map<String, Object> draft = agreed("draft_translation_mapping", args("stream_ids", streams,
                "build", build, "schema_version", VERSION, "system_name", "E2E", "environment", "Test",
                "splitter", args("kind", "delimited", "header", true)));
        final Map<String, Object> mapping = new LinkedHashMap<>(map(draft, "mapping"));
        // payload read only through its nodes, as the report's mapping reads it: nothing reads it whole.
        mapping.put("common", list(mapping, "common").stream()
                .filter(entry -> !String.valueOf(entry.get("field")).startsWith("payload"))
                .toList());
        mapping.put("xml_fields", List.of("payload"));
        mapping.put("events", List.of(Map.of("name", "email_received", "fields", List.of(
                Map.of("path", "EventDetail/TypeId", "value", "Email-Received"),
                Map.of("path", "EventDetail/Receive/Source/User/EmailAddress", "field", "payload/msg/sender"),
                Map.of("path", "EventDetail/Receive/Destination/User/EmailAddress", "field", "payload/msg/rcpt"),
                Map.of("path", "EventDetail/Receive/Payload/Email/Subject", "field", "payload/msg/subj")))));
        dump("mapping", mapping);

        surveyAndCatalogue(build);
        final Map<String, Object> built = agreed("build_translation_xslt", args("mapping", timeChosen(mapping),
                "stream_ids", streams, "build", build, "name", feed + "-Events", "schema_version", VERSION,
                "event_source_choices", CHAT_GENERATOR));
        assertThat(built.get("ok")).as("built: %s", built.get("problems")).isEqualTo(true);
        final String xslt = (String) map(built, "saved").get("uuid");
        final List<Map<String, Object>> properties = new ArrayList<>();
        properties.add(docProperty("translationFilter", "xslt", xslt, "XSLT"));
        properties.add(docProperty("dsParser", "textConverter", converter, "TextConverter"));
        final String pipeline = (String) createPipeline(build, feed + "-Events", templateUuid("translation",
                "Event Data (Text)"), properties.toArray(Map[]::new)).get("uuid");

        // Stepped: no record with an error. Before, records_with_errors was 2 (the unread-field WARNING, a benign
        // group, so the verdict was clean all the same).
        final Map<String, Object> stepped = stepSample(pipeline, streams);
        dump("step_sample", stepped);
        assertThat(stepped.get("verdict")).as("stepped: %s", stepped.get("groups")).isEqualTo("clean");
        assertThat(number(stepped.get("records_with_errors"))).as("stepped: %s", stepped.get("groups")).isZero();

        // Processed: the Events, and no Error stream beside them.
        final Map<String, Object> done = process(pipeline, streams);
        dump("wait_for_processing", done);
        assertThat(done).as("processed with no error: %s", done.get("problems")).containsEntry("gate", "pass");
        final Map<String, Object> processed = list(done, "streams").getFirst();
        assertThat(ids(processed, "errors")).as("no Error stream: %s", processed).isEmpty();
        final List<Long> events = ids(processed, "events");
        assertThat(events).hasSize(1);
        final List<Element> written = children(parse(storedText(events.getFirst())).getDocumentElement(), "Event");
        assertThat(written).extracting(event -> textAt(event, "EventDetail/Receive/Source/User/EmailAddress"))
                .containsExactly("alice@example.org", "carol@example.org");
        assertThat(written).extracting(event -> textAt(event, "EventDetail/Receive/Payload/Email/Subject"))
                .containsExactly("Status", "Agenda");
    }
}
