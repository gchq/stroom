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

import stroom.ai.impl.tools.NulDelimitedFixtures;
import stroom.ai.impl.tools.sample.SourceTypeFields;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A feed of NUL-separated audit lines (an ERP audit feed's shape, 2026-12-04), its streams' first parts of a record or
/// two, onboarded end to end: survey, catalogue, the inferred Data Splitter, pipeline, stepping, processing and
/// check_events. Seen: a first part of one record, read alone, had its NULs taken out and its fields run together
/// (in the catalogue's evidence and the inferred spec), was read as a header (the survey a record short), and
/// messages holding " - " and quotes were said to run on into the next field, holding indexing.
@SuppressWarnings("unchecked")
class TestE2eNulDelimitedFeed extends AbstractE2eTest {

    private static final String BUILD = "e2e-nul";
    private static final String FEED = "E2E-NUL-AUDIT";
    // A record's fields run together, as a part read alone gave them.
    private static final String RUN_TOGETHER = "20261201000000sapprd00";

    @Test
    void aNulDelimitedFeedIsOnboardedItsFieldsKeptApart() {
        createFeed(BUILD, FEED);
        final long first = storeParts(FEED, parts(List.of(1, 200, 200, 200, 200), true));
        final long second = storeParts(FEED, parts(List.of(200, 200, 200, 200, 200), false));
        final long third = storeParts(FEED, parts(List.of(2, 200, 200, 200, 200), true));
        final List<Long> raw = List.of(first, second, third);

        // ### The survey reads every record, the first parts' too, its fields apart.
        // One source: its audit class is no source type (the aggregated flow is not what this checks).
        final Map<String, Object> survey = json("survey_feed", args("feed", FEED, "build", BUILD, "stream_ids", raw,
                "source_type_field", SourceTypeFields.NOT_AGGREGATED));
        dump("survey_feed", survey);
        assertThat(list(survey, "per_stream")).extracting(stream -> stream.get("records"))
                .containsExactly(801L, 1000L, 802L);
        assertThat(jsonOf(survey)).doesNotContain(RUN_TOGETHER);

        // ### The catalogue's evidence: the fields apart; proposed by the audit class.
        final Map<String, Object> listed = json(CATALOGUE, args("build", BUILD, "stream_ids", raw));
        dump("listed", listed);
        assertThat(jsonOf(map(listed, "evidence"))).doesNotContain(RUN_TOGETHER).contains("col10");
        final Map<String, Object> logon = withKeys(eventType("Authenticate-Logon", "Authenticate", "high",
                when("col10", "equals", "Logon")), "action", "Logon", "actor", "col5");
        assertThat(proposed(BUILD, raw, List.of(logon))).containsEntry("status", "checked");
        confirmedCatalogue(BUILD);

        // ### The Data Splitter inferred over all the streams: NUL read as its sentinel, no header, no quote.
        final Map<String, Object> splitter = agreed("build_data_splitter", args("stream_ids", raw, "build", BUILD,
                "save_as", FEED + "-DS"));
        dump("build_data_splitter", splitter);
        assertThat(map(splitter, "spec")).containsEntry("delimiter", "␀").doesNotContainKey("quote")
                .doesNotContainEntry("header", true);
        assertThat(map(splitter, "stroom_check")).containsEntry("matches", true).containsEntry("records", 2603);
        assertThat(splitter).containsKey("saved");
        assertThat(list(splitter, "readers")).singleElement().satisfies(reader -> assertThat(reader)
                .containsEntry("find", "\\u0000").containsEntry("replacement", "\\u2400"));

        // ### Translated, stepped clean and processed.
        final Map<String, Object> draft = agreed("draft_translation_mapping", args("stream_ids", raw, "build", BUILD,
                "source_name", "ERP audit", "system_name", "ERP", "environment", "Test", "splitter",
                splitter.get("spec")));
        dump("draft_translation_mapping", draft);
        final Map<String, Object> saved = agreed("build_translation_xslt", args("build", BUILD, "name",
                FEED + "-XSLT", "feeds", List.of(FEED), "schema_version", VERSION, "stream_ids", raw, "splitter",
                splitter.get("spec"), "mapping", withDevice(timeChosen(map(draft, "mapping")))));
        assertThat(saved).as("saved: %s", saved.get("problems")).containsEntry("ok", true);
        final String pipeline = uuidOf(agreed("create_pipeline", args("build", BUILD, "name", FEED + "-Events",
                "template_uuid", templateUuid("translation", "Event Data (Text)"), "readers",
                splitter.get("readers"), "set_properties", List.of(docProperty("dsParser", "textConverter",
                        (String) map(splitter, "saved").get("uuid"), "TextConverter")))));
        final Map<String, Object> stepped = stepSample(pipeline, raw);
        dump("step_sample", stepped);
        assertThat(stepped).containsEntry("verdict", "clean");
        final List<Long> events = new ArrayList<>();
        list(process(pipeline, raw), "streams").forEach(stream -> events.addAll(ids(stream, "events")));
        assertThat(events).hasSize(3);

        // ### The events hold their fields apart, messages holding " - " and quotes whole, and check_events passes
        // them: such a message is its record's own field, not a value run on into the next.
        final StringBuilder written = new StringBuilder();
        events.forEach(stream -> written.append(storedText(stream)));
        assertThat(written.toString()).doesNotContain(RUN_TOGETHER)
                .contains("<Data Name=\"col14\" Value=\"SE16&amp;&amp;0\"/>")
                .contains("started - variant \"DEFAULT\", 3 lines");
        final Map<String, Object> checked = json("check_events", args("stream_ids", events));
        dump("check_events", checked);
        assertThat(checked).containsEntry("ok", true);
    }

    // The drafted mapping with the device named (the records name no host; the schema requires one), and the
    // uncatalogued records' message kept whole as their description.
    private static Map<String, Object> withDevice(final Map<String, Object> mapping) {
        final Map<String, Object> out = new LinkedHashMap<>(mapping);
        final List<Object> common = new ArrayList<>((List<Object>) out.getOrDefault("common", List.of()));
        common.removeIf(entry -> String.valueOf(entry).contains("EventSource/Device")
                                 || String.valueOf(entry).contains("EventSource/Server"));
        common.add(Map.of("path", "EventSource/Device/HostName", "value", "erp01"));
        out.put("common", common);
        final List<Object> rules = new ArrayList<>();
        for (final Object rule : (List<Object>) out.getOrDefault("events", List.of())) {
            final Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) rule);
            final List<Object> fields = new ArrayList<>((List<Object>) copy.getOrDefault("fields", List.of()));
            fields.removeIf(entry -> String.valueOf(entry).contains("EventSource/Device")
                                     || String.valueOf(entry).contains("EventSource/Server"));
            if (Boolean.TRUE.equals(copy.get("catch_all"))) {
                // The uncatalogued records' message whole, as the user may well want it: some hold " - " and quotes.
                fields.removeIf(entry -> String.valueOf(entry).contains("EventDetail/Description"));
                fields.add(Map.of("path", "EventDetail/Description", "field", "col15"));
            }
            copy.put("fields", fields);
            rules.add(copy);
        }
        out.put("events", rules);
        return out;
    }

    // A stream's parts, each of so many records; with odd, its first part's records hold the odd message.
    private static List<Map.Entry<Map<String, String>, String>> parts(final List<Integer> counts, final boolean odd) {
        final List<Map.Entry<Map<String, String>, String>> parts = new ArrayList<>();
        for (int part = 0; part < counts.size(); part++) {
            parts.add(Map.entry(new LinkedHashMap<>(Map.of("Feed", FEED)), NulDelimitedFixtures.part(part,
                    counts.get(part), odd && part == 0)));
        }
        return parts;
    }
}
