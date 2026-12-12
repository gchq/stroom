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

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// A headerless delimited feed of 150 columns built and processed end to end (reported 2026-12-02: an ERP feed of
/// about 150 fields). The Data Splitter schema allows at most 100 children in an element, so a data element a column
/// can't be written: the converter writes the cells unnamed, by position, the source notes' column list names the
/// columns it documents, the draft names the rest by their place, and the translation reads each at its place. The
/// sample is surveyed, its converter saved, its translation drafted, catalogued, built, stepped and processed, with
/// the REAL tools on a real Stroom.
@SuppressWarnings("unchecked")
class TestE2eWideColumns extends AbstractE2eTest {

    private static final String STAMP = String.valueOf(System.currentTimeMillis() % 100_000);
    private static final int COLUMNS = 150;
    private static final int RECORDS = 20;

    @Test
    void aHeaderlessFeedOfMoreThanAHundredColumnsIsReadByPosition() {
        final String build = "wide-columns-" + STAMP;
        final String feed = "WIDE-COLUMNS-" + STAMP;
        createFeed(build, feed);
        final long raw = upload(feed, sample());
        final List<Long> streams = List.of(raw);
        surveyed(build, feed, streams);
        agreed("record_source_notes", args("build", build, "source", "ERP", "summary", "The ERP audit trail.",
                "fields", List.of(
                        Map.of("field", "event_time", "meaning", "When it happened", "column", 1),
                        Map.of("field", "host", "meaning", "The ERP server", "column", 2),
                        Map.of("field", "user", "meaning", "The user", "column", 3),
                        Map.of("field", "action", "meaning", "What was done", "column", 4))));

        // The converter: inferred positional, past 100 columns, and saved.
        final Map<String, Object> splitter = agreed("build_data_splitter", args("stream_ids", streams,
                "save_as", feed + "-DS", "build", build));
        dump("build_data_splitter", summary(splitter));
        assertThat((Map<String, Object>) splitter.get("spec")).containsEntry("positional", true);
        assertThat(map(splitter, "stroom_check")).containsEntry("matches", true);
        assertThat(splitter).doesNotContainKey("not_saved");
        final String converter = (String) map(splitter, "saved").get("uuid");

        // The translation: the notes' names for the columns they give, col<n> for the others.
        final String xslt = translation(build, feed, streams);
        final String pipeline = (String) createPipeline(build, feed + "-Events",
                templateUuid("translation", "Event Data (Text)"),
                docProperty("dsParser", "textConverter", converter, "TextConverter"),
                docProperty("translationFilter", "xslt", xslt, "XSLT")).get("uuid");
        final Map<String, Object> stepped = stepSample(pipeline, streams);
        assertThat(stepped.get("verdict")).as("stepped: %s", stepped.get("groups")).isEqualTo("clean");
        final String first = translationOutput(pipeline, raw, 0);
        assertThat(first).contains("<Id>user0</Id>").contains("<HostName>erp00</HostName>")
                .contains("Name=\"col150\" Value=\"v150-0\"").contains("Name=\"col57\" Value=\"v57-0\"");

        // Processed: every record an event, no error.
        final Map<String, Object> started = agreed("create_processor_filter", args("pipeline_uuid", pipeline,
                "stream_ids", streams));
        processAll();
        final Map<String, Object> done = json("wait_for_processing", args("pipeline_uuid", pipeline,
                "stream_ids", streams, "filter_id", started.get("filter_id"), "timeout_seconds", 30));
        dump("wait_for_processing", done);
        assertThat(done).as("no record lost, no error: %s", done.get("problems")).containsEntry("gate", "pass");
        final Map<String, Object> errors = json("summarise_streams", args("stream_ids", streams, "kind", "errors"));
        assertThat(JsonUtil.writeValueAsString(errors, false)).doesNotContainPattern("\"(blocking|review)\":[1-9]");
    }

    // RECORDS headerless lines of COLUMNS pipe-delimited cells: a time, a host, a user, login or logout, then v<n>.
    private static String sample() {
        final StringBuilder text = new StringBuilder();
        for (int n = 0; n < RECORDS; n++) {
            final int row = n;
            text.append("2026-10-01T10:").append(String.format("%02d", n)).append(":00Z|erp0").append(n % 2)
                    .append("|user").append(n).append('|').append(n % 3 == 0
                            ? "logout"
                            : "login")
                    .append('|')
                    .append(IntStream.rangeClosed(5, COLUMNS).mapToObj(c -> "v" + c + "-" + row)
                            .collect(Collectors.joining("|")))
                    .append('\n');
        }
        return text.toString();
    }

    // A logon or logoff per record, the user and the last column carried.
    private String translation(final String build, final String feed, final List<Long> streams) {
        final Map<String, Object> draft = json("draft_translation_mapping", args("stream_ids", streams,
                "build", build, "schema_version", VERSION, "system_name", "E2E", "environment", "Test"));
        dump("draft_translation_mapping notes", draft.get("notes"));
        final Map<String, Object> mapping = new LinkedHashMap<>((Map<String, Object>) draft.get("mapping"));
        final List<String> columns = (List<String>) mapping.get("columns");
        assertThat(columns).as("the notes' names, then each column's place").hasSize(COLUMNS)
                .startsWith("event_time", "host", "user", "action", "col5").endsWith("col150");
        final List<Map<String, Object>> common = new ArrayList<>();
        for (final Map<String, Object> entry : (List<Map<String, Object>>) mapping.get("common")) {
            final String path = String.valueOf(entry.get("path"));
            if (!"EventSource/User/Id".equals(path) && !path.startsWith("EventSource/Device")) {
                common.add(entry);
            }
        }
        common.add(Map.of("path", "EventSource/User/Id", "field", "user"));
        common.add(Map.of("path", "EventSource/Device/HostName", "field", "host"));
        mapping.put("common", common);
        mapping.put("events", List.of(event("logon", "login", "Logon"), event("logoff", "logout", "Logoff")));
        mapping.put("ignored_fields", columns.subList(4, COLUMNS));
        surveyAndCatalogue(build);
        final Map<String, Object> built = agreed("build_translation_xslt", args("mapping", mapping,
                "stream_ids", streams, "build", build, "name", feed + "-Events", "schema_version", VERSION,
                "event_source_choices", CHAT_GENERATOR));
        assertThat(built.get("ok")).as("built: %s", built.get("problems")).isEqualTo(true);
        final String code = (String) built.get("xslt");
        if (code != null) {
            assertThat(code).contains("data[3]/@value");
        }
        return (String) map(built, "saved").get("uuid");
    }

    private static Map<String, Object> event(final String name, final String action, final String typeId) {
        return Map.of("name", name,
                "when", List.of(Map.of("field", "action", "equals", action)),
                "fields", List.of(
                        Map.of("path", "EventDetail/TypeId", "value", typeId),
                        Map.of("path", "EventDetail/Authenticate/Action", "value", typeId),
                        Map.of("path", "EventDetail/Authenticate/User/Id", "field", "user"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "col57", "field", "col57"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "col150", "field", "col150")));
    }

    // A result without its records, to log.
    private static Map<String, Object> summary(final Map<String, Object> result) {
        final Map<String, Object> summary = new LinkedHashMap<>(result);
        summary.remove("first_records");
        summary.remove("converter");
        summary.remove("fields");
        return summary;
    }
}
