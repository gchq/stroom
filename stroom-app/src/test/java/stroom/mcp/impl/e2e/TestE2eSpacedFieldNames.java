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

import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/// Record field names holding white space, built and processed end to end with the REAL tools on a real Stroom
/// (decided by the user 2026-12-13): every name is read with its white space normalised (trimmed, runs made one
/// space), so a padded or spaced name finds its event-logging home and its value; two names alike once normalised
/// are asked of the user, who renames one (both values then in the Events) or stops (nothing drafted).
@SuppressWarnings("unchecked")
class TestE2eSpacedFieldNames extends AbstractE2eTest {

    private static final String STAMP = String.valueOf(System.currentTimeMillis() % 100_000);
    private static final String CLASH_FORM = "These record fields are one name once spaces are tidied";
    private static final String STOP = "Stop: draft nothing";

    // JSON keys nested, padded and double-spaced.
    private static final String SPACED_JSON = """
            {"time": "2026-10-01T10:00:00Z", "action": "login", " user ": "alice", "Src  IP": "10.0.0.1", \
            "device info": {"host name": "gw01"}, "Session   Id": "s1"}
            {"time": "2026-10-01T10:01:00Z", "action": "login", " user ": "bob", "Src  IP": "10.0.0.2", \
            "device info": {"host name": "gw02"}, "Session   Id": "s2"}
            """;
    // A padded key and the same key unpadded, in either order.
    private static final String CLASH_JSON = """
            {"time": "2026-10-01T10:00:00Z", "action": "login", "user": "alice", " user ": "carol", "host": "gw01"}
            {"time": "2026-10-01T10:01:00Z", "action": "login", " user ": "dave", "user": "bob", "host": "gw02"}
            """;

    @Test
    void jsonKeysPaddedSpacedOrNestedFindTheirHomesAndEveryValueIsInTheEvents() {
        final String build = "spaced-json-" + STAMP;
        final String feed = "SPACED-JSON-" + STAMP;
        final List<Long> streams = uploaded(build, feed, SPACED_JSON);

        final Map<String, Object> draft = drafted(build, streams);
        final Map<String, Object> mapping = new LinkedHashMap<>(map(draft, "mapping"));
        assertThat(commonFields(mapping)).containsEntry("EventSource/User/Id", "user")
                .containsEntry("EventSource/Client/IPAddress", "Src IP")
                .containsEntry("EventSource/Device/HostName", "device info.host name");
        assertThat(draft).doesNotContainKey("name_clashes");
        mapping.put("events", List.of(logon(Map.of("Session Id", "Session Id"))));

        final List<Element> events = processedEvents(build, feed, streams, mapping, "Event Data (JSON)", null);
        assertThat(events).hasSize(2);
        assertThat(events).extracting(event -> textAt(event, "EventSource/User/Id")).containsExactly("alice", "bob");
        assertThat(events).extracting(event -> textAt(event, "EventSource/Client/IPAddress"))
                .containsExactly("10.0.0.1", "10.0.0.2");
        assertThat(events).extracting(event -> textAt(event, "EventSource/Device/HostName"))
                .containsExactly("gw01", "gw02");
        assertThat(events).extracting(event -> data(event, "Session Id")).containsExactly("s1", "s2");
    }

    @Test
    void aJsonClashIsAskedRenamedAndBothValuesAreInTheEvents() {
        final String build = "clash-json-" + STAMP;
        final String feed = "CLASH-JSON-" + STAMP;
        final List<Long> streams = uploaded(build, feed, CLASH_JSON);
        final int before = client.forms().size();

        // The user takes the name proposed: ' user ' read as 'user_2'.
        final Map<String, Object> draft = drafted(build, streams);
        assertThat(formsText(formsSince(before))).contains(CLASH_FORM, "Rename ' user ' to 'user_2'", STOP);
        final Map<String, Object> mapping = new LinkedHashMap<>(map(draft, "mapping"));
        assertThat(list(mapping, "raw_names")).containsExactlyInAnyOrder(Map.of("field", "user", "raw", "user"),
                Map.of("field", "user_2", "raw", " user "));
        assertThat(commonFields(mapping)).containsEntry("EventSource/User/Id", "user");
        mapping.put("events", List.of(logon(Map.of("padded user", "user_2"))));

        final List<Element> events = processedEvents(build, feed, streams, mapping, "Event Data (JSON)", null);
        assertThat(events).extracting(event -> textAt(event, "EventSource/User/Id")).containsExactly("alice", "bob");
        assertThat(events).extracting(event -> data(event, "padded user")).containsExactly("carol", "dave");

        // Drafted again for the build: the name kept, nothing asked.
        final int again = client.forms().size();
        drafted(build, streams);
        assertThat(formsText(formsSince(again))).doesNotContain(CLASH_FORM);
    }

    @Test
    void aJsonClashTheUserStopsAtDraftsNothing() {
        final String build = "clash-stop-" + STAMP;
        final String feed = "CLASH-STOP-" + STAMP;
        final List<Long> streams = uploaded(build, feed, CLASH_JSON);
        final Function<ElicitFormRequest, ElicitResult> answering = client.answering();
        client.answeringWith(choosing(STOP));
        try {
            final String refused = refusal("draft_translation_mapping", args("stream_ids", streams, "build", build,
                    "schema_version", VERSION, "system_name", "E2E", "environment", "Test"));
            assertThat(refused).contains("The user chose to stop: nothing was drafted", "' user '");
        } finally {
            client.answeringWith(answering);
        }
    }

    @Test
    void csvHeadingsPaddedOrSpacedAndAClashAreReadThroughTheDataSplitter() {
        final String build = "spaced-csv-" + STAMP;
        final String feed = "SPACED-CSV-" + STAMP;
        final String csv = "time,Host Name, Src IP ,User  Name,action,Zone,Zone  Name,Zone Name\n"
                           + "2026-10-01T10:00:00Z,gw01,10.0.0.1,alice,login,red,inner,outer\n"
                           + "2026-10-01T10:01:00Z,gw02,10.0.0.2,bob,login,blue,inner2,outer2\n";
        final List<Long> streams = uploaded(build, feed, csv);
        final Map<String, Object> splitter = agreed("build_data_splitter", args("stream_ids", streams,
                "save_as", feed + "-DS", "build", build));
        dump("build_data_splitter", splitter.get("stroom_check"));
        assertThat(splitter).doesNotContainKey("not_saved");
        final String converter = (String) map(splitter, "saved").get("uuid");
        final int before = client.forms().size();

        final Map<String, Object> draft = drafted(build, streams);
        // 'Zone  Name' and 'Zone Name' are one name once normalised: asked, 'Zone  Name' read as 'Zone Name_2'.
        assertThat(formsText(formsSince(before))).contains(CLASH_FORM, "'Zone  Name'");
        final Map<String, Object> mapping = new LinkedHashMap<>(map(draft, "mapping"));
        assertThat(commonFields(mapping)).containsEntry("EventSource/Device/HostName", "Host Name")
                .containsEntry("EventSource/Client/IPAddress", "Src IP")
                .containsEntry("EventSource/User/Id", "User Name");
        mapping.put("events", List.of(logon(Map.of("Zone", "Zone", "Zone Name", "Zone Name", "Zone Name 2",
                "Zone Name_2"))));

        final List<Element> events = processedEvents(build, feed, streams, mapping, "Event Data (Text)", converter);
        assertThat(events).extracting(event -> textAt(event, "EventSource/Device/HostName"))
                .containsExactly("gw01", "gw02");
        assertThat(events).extracting(event -> textAt(event, "EventSource/Client/IPAddress"))
                .containsExactly("10.0.0.1", "10.0.0.2");
        assertThat(events).extracting(event -> textAt(event, "EventSource/User/Id")).containsExactly("alice", "bob");
        assertThat(events).extracting(event -> data(event, "Zone")).containsExactly("red", "blue");
        assertThat(events).extracting(event -> data(event, "Zone Name")).containsExactly("outer", "outer2");
        assertThat(events).extracting(event -> data(event, "Zone Name 2")).containsExactly("inner", "inner2");
    }

    @Test
    void keyValueKeysHoldingSpacesAreReadByStroomAndTheDraftAlike() {
        final String build = "spaced-kv-" + STAMP;
        final String feed = "SPACED-KV-" + STAMP;
        final String text = "Host Name=gw01, User Id=alice, Src IP=10.0.0.1, action=login, Event Time=2026-10-01"
                            + "T10:00:00Z\n"
                            + "Host Name=gw02, User Id=bob, Src IP=10.0.0.2, action=login, Event Time=2026-10-01"
                            + "T10:01:00Z\n";
        final List<Long> streams = uploaded(build, feed, text);
        final Map<String, Object> splitter = agreed("build_data_splitter", args("stream_ids", streams,
                "save_as", feed + "-DS", "build", build));
        dump("build_data_splitter", splitter.get("spec"));
        assertThat(map(splitter, "stroom_check")).containsEntry("matches", true);
        assertThat(splitter).doesNotContainKey("not_saved");
        final String converter = (String) map(splitter, "saved").get("uuid");

        final Map<String, Object> mapping = new LinkedHashMap<>(map(drafted(build, streams), "mapping"));
        assertThat(commonFields(mapping)).containsEntry("EventSource/Device/HostName", "Host Name")
                .containsEntry("EventSource/Client/IPAddress", "Src IP")
                .containsEntry("EventSource/User/Id", "User Id");
        mapping.put("events", List.of(logon(Map.of())));

        final List<Element> events = processedEvents(build, feed, streams, mapping, "Event Data (Text)", converter);
        assertThat(events).extracting(event -> textAt(event, "EventSource/Device/HostName"))
                .containsExactly("gw01", "gw02");
        assertThat(events).extracting(event -> textAt(event, "EventSource/User/Id")).containsExactly("alice", "bob");
        assertThat(events).extracting(event -> textAt(event, "EventSource/Client/IPAddress"))
                .containsExactly("10.0.0.1", "10.0.0.2");
    }

    @Test
    void regexNamesPaddedOrSpacedAreWrittenNormalisedAndRead() {
        final String build = "spaced-regex-" + STAMP;
        final String feed = "SPACED-REGEX-" + STAMP;
        final String text = "2026-10-01T10:00:00Z gw01 alice login all well\n"
                            + "2026-10-01T10:01:00Z gw02 bob login fine too\n";
        final List<Long> streams = uploaded(build, feed, text);
        final Map<String, Object> spec = args("kind", "regex", "pattern", "^(\\S+) (\\S+) (\\S+) (\\S+) (.*)$",
                "names", List.of("time", " Host  Name ", " user ", "action", "Free  Text"));
        final Map<String, Object> splitter = agreed("build_data_splitter", args("stream_ids", streams,
                "spec", spec, "save_as", feed + "-DS", "build", build));
        assertThat(map(splitter, "stroom_check")).containsEntry("matches", true);
        assertThat(String.valueOf(splitter.get("converter"))).contains("name=\"Host Name\"", "name=\"user\"",
                "name=\"Free Text\"");
        final String converter = (String) map(splitter, "saved").get("uuid");

        final Map<String, Object> mapping = new LinkedHashMap<>(map(drafted(build, streams, spec), "mapping"));
        assertThat(commonFields(mapping)).containsEntry("EventSource/Device/HostName", "Host Name")
                .containsEntry("EventSource/User/Id", "user");
        mapping.put("events", List.of(logon(Map.of("Free Text", "Free Text"))));

        final List<Element> events = processedEvents(build, feed, streams, mapping, "Event Data (Text)", converter);
        assertThat(events).extracting(event -> textAt(event, "EventSource/Device/HostName"))
                .containsExactly("gw01", "gw02");
        assertThat(events).extracting(event -> textAt(event, "EventSource/User/Id")).containsExactly("alice", "bob");
        assertThat(events).extracting(event -> data(event, "Free Text")).containsExactly("all well", "fine too");
    }

    // --------------------------------------------------------------------------------

    private List<Long> uploaded(final String build, final String feed, final String text) {
        createFeed(build, feed);
        final List<Long> streams = List.of(upload(feed, text));
        surveyed(build, feed, streams);
        return streams;
    }

    private Map<String, Object> drafted(final String build, final List<Long> streams) {
        return drafted(build, streams, null);
    }

    private Map<String, Object> drafted(final String build, final List<Long> streams, final Map<String, Object> spec) {
        final Map<String, Object> draft = agreed("draft_translation_mapping", args("stream_ids", streams,
                "build", build, "schema_version", VERSION, "system_name", "E2E", "environment", "Test",
                "splitter", spec));
        dump("draft_translation_mapping notes", draft.get("notes"));
        return draft;
    }

    // The mapping saved, a pipeline made with it (and the converter, for text), stepped clean and processed: the
    // Events written.
    private List<Element> processedEvents(final String build,
                                          final String feed,
                                          final List<Long> streams,
                                          final Map<String, Object> mapping,
                                          final String template,
                                          final String converter) {
        surveyAndCatalogue(build);
        final Map<String, Object> built = agreed("build_translation_xslt", args("mapping", timeChosen(mapping),
                "stream_ids", streams, "build", build, "name", feed + "-Events", "schema_version", VERSION,
                "event_source_choices", CHAT_GENERATOR));
        assertThat(built.get("ok")).as("built: %s", built.get("problems")).isEqualTo(true);
        final String xslt = (String) map(built, "saved").get("uuid");
        final List<Map<String, Object>> properties = new ArrayList<>();
        properties.add(docProperty("translationFilter", "xslt", xslt, "XSLT"));
        if (converter != null) {
            properties.add(docProperty("dsParser", "textConverter", converter, "TextConverter"));
        }
        final String pipeline = (String) createPipeline(build, feed + "-Events", templateUuid("translation",
                template), properties.toArray(Map[]::new)).get("uuid");
        final Map<String, Object> stepped = stepSample(pipeline, streams);
        assertThat(stepped.get("verdict")).as("stepped: %s", stepped.get("groups")).isEqualTo("clean");
        final Map<String, Object> done = process(pipeline, streams);
        dump("wait_for_processing", done);
        assertThat(done).as("processed with no error: %s", done.get("problems")).containsEntry("gate", "pass");
        final List<Long> events = ids(list(done, "streams").getFirst(), "events");
        assertThat(events).hasSize(1);
        return children(parse(storedText(events.getFirst())).getDocumentElement(), "Event");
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
}
