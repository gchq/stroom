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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamSummaries;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/// Audit of 2026-12-13: survey_feed's source type field and draft_index_mapping's field names where the records'
/// field names (and so the Events' Data names) hold white space.
class TestSpacedNameSurveyAndIndex {

    private final IndexingWorld world = new IndexingWorld();

    @Test
    @Disabled("gh-5848 spaced field names: SurveyFeedTool.spellingOf drops every space, so 'Host Name' and "
              + "'HostName' are one field")
    void aSourceTypeFieldDifferingOnlyInItsSpacesIsAnotherField() {
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("Host Name", Map.of("field", "Host Name"))).isFalse();
        assertThat(SurveyFeedTool.sourceTypeFieldChanged("Host Name", Map.of("field", "HostName"))).isTrue();
    }

    @Test
    @Disabled("gh-5848 spaced field names: SourceTypeReadings.spelt takes the first field equal ignoring case, "
              + "before one spelt exactly")
    void aSourceTypeFieldGivenAsTheRecordsSpellItIsThatFieldOverOneOfAnotherCase() {
        final List<Map<String, Object>> records = List.of(ordered("Src IP", "1", "src ip", "2", " user ", "a",
                "user", "b"));

        assertThat(SourceTypeReadings.spelt(" user ", records, "arg")).hasValue(" user ");
        assertThat(SourceTypeReadings.spelt("user", records, "arg")).hasValue("user");
        assertThat(SourceTypeReadings.spelt("Src IP", records, "arg")).hasValue("Src IP");
        // Seen: 'Src IP', the records' first field equal to it ignoring case.
        assertThat(SourceTypeReadings.spelt("src ip", records, "arg")).hasValue("src ip");
    }

    @Test
    void aNestedSourceTypeFieldHoldingSpacesIsSpeltAsOneWithoutSpacesIs() {
        final List<Map<String, Object>> plain = RecordSplitter.split("{\"device\": {\"kind\": \"a\"}}\n"
                                                                     + "{\"device\": {\"kind\": \"b\"}}\n").parsed();
        final List<Map<String, Object>> spaced = RecordSplitter.split(
                "{\"device info\": {\"event kind\": \"a\"}}\n{\"device info\": {\"event kind\": \"b\"}}\n").parsed();

        final Optional<String> plainSpelt = SourceTypeReadings.spelt("device.kind", plain, "arg");

        assertThat(SourceTypeReadings.spelt("device info.event kind", spaced, "arg"))
                .isEqualTo(plainSpelt.map(name -> name.replace("device", "device info").replace("kind", "event kind")));
    }

    @Test
    void dataNamesHoldingSpacesAreIndexedUnderTheConventionsNames() {
        world.processing.stream(1, "FW", "Events", null, null);
        world.summarised(StreamSummaries.summariseEventRecords(List.of(events("a"), events("b"), events("c")), 200));

        final Map<String, String> ecs = names(draft(Map.of("convention", "ecs", "without_example", true)));
        final Map<String, String> flat = names(draft(Map.of("backend", "lucene", "convention", "stroom-flat")));

        final String strong = "EventDetail/Authenticate/Data[@Name='Strong Auth']/Data[@Name='Method Type']/@Value";
        assertThat(ecs).containsEntry("EventDetail/Authenticate/Data[@Name='user agent original']/@Value",
                "user_agent.original").containsEntry(strong, "spaced.strong_auth.method_type");
        assertThat(flat).containsEntry(strong, "StrongAuthMethodType");
        assertThat(ecs.values()).noneMatch(name -> name.contains(" "));
        assertThat(flat.values()).noneMatch(name -> name.contains(" "));
    }

    @Test
    void anAgentsIndexFieldNameHoldingSpacesIsPlannedAndRenderedAsGiven() {
        world.processing.stream(1, "FW", "Events", null, null);
        world.summarised(StreamSummaries.summariseEventRecords(List.of(events("a"), events("b")), 200));
        final List<Map<String, Object>> extra = List.of(
                ordered("name", "Session Id", "type", "keyword", "source",
                        "EventDetail/Authenticate/Data[@Name='Session Id']/@Value"),
                ordered("name", " Pad ", "type", "keyword", "source",
                        "EventDetail/Authenticate/Data[@Name=' user ']/@Value"));

        for (final String backend : List.of("lucene", "elasticsearch")) {
            final Map<String, Object> result = draft(Map.of("backend", backend, "convention", "stroom-flat",
                    "without_example", true, "extra_fields", extra));

            // Nothing refuses or says anything of the spaces: the names go to the index as they are.
            assertThat(names(result)).as(backend).containsValues("Session Id", " Pad ");
            assertThat(result.get("problems")).as(backend).isEqualTo(List.of());
            assertThat(ToolJson.dumps(result.get("rendered"))).as(backend).contains("\"Session Id\"")
                    .contains("\" Pad \"");
        }
    }

    // --------------------------------------------------------------------------------


    private Map<String, Object> draft(final Map<String, Object> arguments) {
        final Map<String, Object> all = new LinkedHashMap<>();
        all.put("backend", "elasticsearch");
        all.put("index_name", "spaced-v1");
        all.put("events_stream_ids", List.of(1));
        all.putAll(arguments);
        final Function<String, Map<String, Object>> yes = question -> Map.of("value", true);
        final ToolCallContext agreeing = world.forms(yes);
        final ToolResult result = world.draftTool().execute(BuildToolCalls.call(DraftIndexMappingTool.NAME,
                ToolJson.dumps(all)), agreeing);
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> names(final Map<String, Object> result) {
        final Map<String, String> names = new LinkedHashMap<>();
        for (final Map<String, Object> field : JsonValues.maps(((Map<String, Object>) result.get("plan"))
                .get("fields"))) {
            names.put(String.valueOf(field.get("source")), String.valueOf(field.get("name")));
        }
        return names;
    }

    // An Authenticate event whose Data are named with spaces, padded, and nested under a spaced name.
    private static String events(final String v) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>2026-11-20T08:16:49.863Z"
               + "</TimeCreated></EventTime><EventSource><System><Name>App</Name></System><Device><HostName>h"
               + "</HostName></Device></EventSource>"
               + "<EventDetail><TypeId>Logon</TypeId><Authenticate><Action>Logon</Action><User><Id>u</Id></User>"
               + "<Data Name=\"Session Id\" Value=\"s" + v + "\"/><Data Name=\" user \" Value=\"p" + v + "\"/>"
               + "<Data Name=\"user agent original\" Value=\"ua" + v + "\"/>"
               + "<Data Name=\"Strong Auth\"><Data Name=\"Method Type\" Value=\"6\"/>"
               + "<Data Name=\"Is Default\" Value=\"true\"/></Data>"
               + "</Authenticate></EventDetail></Event></Events>";
    }

    @SuppressWarnings("unchecked")
    private static <V> Map<String, V> ordered(final Object... pairs) {
        final Map<String, V> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (V) pairs[i + 1]);
        }
        return map;
    }
}
