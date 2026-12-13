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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.draft.CheckedRecords;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.draft.RuleFill;
import stroom.ai.impl.tools.sample.SplitterDryRun;
import stroom.ai.impl.tools.sample.SplitterSpec;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// Record fields whose names hold spaces (asked by the user 2026-12-13), read through the real reading paths: a JSON
/// key `"Host Name"`, a nested `{"device info": {"host name": ...}}` and a key with spaces at its ends, read by the
/// JSON parser path; a CSV heading `Host Name` and ` Pad Name `, read by the Data Splitter (header row) path. For
/// each: the name the draft gives it, the sample fill the EventSource form counts gaps from (`RuleFill.values`), and
/// the XSLT the generator writes from an EventSource answer's entry (`field` or `any_of`, and `default`, as
/// `EventSourceForm.Answer.entry` writes them), run on a record with the field filled and one with it empty.
class TestSpacedFieldNames extends XsltRuns {

    private static final String HOST_NAME = "EventSource/Device/HostName";
    private static final String FALLBACK = "unknown";
    private static final String JSON = """
            {"time": "2026-10-01T10:00:00.000Z", "Host Name": "web01", "device info": {"host name": "dev01"}, \
            " Pad Name ": "pad01", "action": "login", "user": "alice"}
            {"time": "2026-10-01T10:01:00.000Z", "Host Name": "", "device info": {"host name": ""}, \
            " Pad Name ": "", "action": "logout", "user": "bob"}
            """;
    private static final String CSV = """
            time,Host Name, Pad Name ,action,user
            2026-10-01T10:00:00.000Z,web01,pad01,login,alice
            2026-10-01T10:01:00.000Z,,,logout,bob
            """;

    @Test
    void jsonKeysWithSpacesAreNamedAsTheyAreSpeltCountedAndRead() {
        // The draft names each key with its white space normalised (decided by the user 2026-12-13), a nested key
        // dotted: ' Pad Name ' is 'Pad Name', and the XSLT reads the key normalised, so the parser's padded key is
        // read under it.
        assertThat(fieldsOf(DraftMapping.draft(Map.of("s.json", JSON), "App", "App", "Prod", null, null, null)))
                .contains("Host Name", "device info.host name", "Pad Name")
                .doesNotContain(" Pad Name ");
        final Map<String, String> filled = Map.of("Host Name", "web01", "device info.host name", "dev01",
                "Pad Name", "pad01");
        filled.forEach((field, value) -> {
            final TranslationMapping mapping = mapping("json", Map.of("path", HOST_NAME, "field", field, "default",
                    FALLBACK));
            assertThat(RuleFill.values(CheckedRecords.of(mapping, LocalCheck.sampleRecords(mapping, List.of(JSON),
                    null).records()), field)).hasValue(Arrays.asList(value, null));
            assertThat(hostNames(mapping, jsonRecords())).as(field).containsExactly(value, FALLBACK);
        });
        assertThat(generated(mapping("json", Map.of("path", HOST_NAME, "field", "device info.host name"))).xslt())
                .contains("*[normalize-space(@key)='device info']/*[normalize-space(@key)='host name']");
        // Several fields tried in turn.
        assertThat(hostNames(mapping("json", Map.of("path", HOST_NAME, "any_of", List.of("Host Name",
                "device info.host name"), "default", FALLBACK)), jsonRecords())).containsExactly("web01", FALLBACK);
    }

    @Test
    void csvHeadingsWithSpacesAreNamedAsDataSplitterWritesThemCountedAndRead() {
        final SplitterSpec spec = SplitterDryRun.inferSpec(CSV).spec();
        final SplitterDryRun.DryRun dryRun = SplitterDryRun.dryRun(spec, CSV);
        // Data Splitter trims a heading's ends (as Stroom's DS3Parser does), so ' Pad Name ' is named 'Pad Name' by
        // the draft, the sample read and the XSLT alike.
        assertThat(dryRun.records().getFirst()).containsKeys("Host Name", "Pad Name");
        assertThat(fieldsOf(DraftMapping.draft(Map.of("s.csv", CSV), "App", "App", "Prod", null, null, spec)))
                .contains("Host Name", "Pad Name")
                .doesNotContain(" Pad Name ");
        final Map<String, String> filled = Map.of("Host Name", "web01", "Pad Name", "pad01");
        filled.forEach((field, value) -> {
            final TranslationMapping mapping = mapping("data_splitter", Map.of("path", HOST_NAME, "field", field,
                    "default", FALLBACK));
            assertThat(RuleFill.values(CheckedRecords.of(mapping, LocalCheck.sampleRecords(mapping, List.of(CSV),
                    spec).records()), field)).hasValue(Arrays.asList(value, null));
            assertThat(hostNames(mapping, csvRecords(dryRun))).as(field).containsExactly(value, FALLBACK);
        });
        assertThat(generated(mapping("data_splitter", Map.of("path", HOST_NAME, "field", "Host Name"))).xslt())
                .contains("data[normalize-space(@name)='Host Name']/@value");
        assertThat(hostNames(mapping("data_splitter", Map.of("path", HOST_NAME, "any_of", List.of("Host Name",
                "Pad Name"), "default", FALLBACK)), csvRecords(dryRun))).containsExactly("web01", FALLBACK);
    }

    // Every record field a drafted mapping reads.
    @SuppressWarnings("unchecked")
    private static Set<String> fieldsOf(final Map<String, Object> drafted) {
        final Map<String, Object> mapping = (Map<String, Object>) drafted.get("mapping");
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        final Set<String> out = new LinkedHashSet<>();
        entries.forEach(entry -> {
            if (entry.get("field") != null) {
                out.add(String.valueOf(entry.get("field")));
            }
            out.addAll(JsonValues.strings(entry.get("any_of")));
        });
        return out;
    }

    private static TranslationMapping mapping(final String input, final Map<String, Object> hostName) {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", input);
        if ("json".equals(input)) {
            mapping.put("json_layout", "lines");
        }
        mapping.put("common", List.of(
                Map.of("path", "EventTime/TimeCreated", "field", "time"),
                Map.of("path", "EventSource/System/Name", "value", "App"),
                Map.of("path", "EventSource/System/Environment", "value", "Prod"),
                Map.of("path", "EventSource/Generator", "value", "app"),
                hostName));
        mapping.put("events", List.of(Map.of("name", "all", "allow_unknown", "a test", "fields", List.of(
                Map.of("path", "EventDetail/TypeId", "field", "action"),
                Map.of("path", "EventDetail/Unknown/Data", "data_name", "user", "field", "user")))));
        return TranslationMapping.fromJson(mapping);
    }

    private static XsltGenerator.Generated generated(final TranslationMapping mapping) {
        final XsltGenerator.Generated generated = XsltGenerator.generate(mapping, GenerationFixtures.SCHEMA,
                "4.1.0");
        assertThat(generated.problems()).isEmpty();
        return generated;
    }

    private static List<String> hostNames(final TranslationMapping mapping, final String records) {
        final String xslt = generated(mapping).xslt();
        final XmlElement events = transform(xslt, records, Map.of(), new ArrayList<>());
        assertThat(invalid(events, GenerationFixtures.XSD)).as(xslt).isEmpty();
        return children(events, "Event").stream().map(event -> text(event, HOST_NAME)).toList();
    }

    // The JSON lines as Stroom's JSON parser writes them: a map a record.
    private static String jsonRecords() {
        return "<map xmlns=\"http://www.w3.org/2013/XSL/json\">"
               + jsonRecord("2026-10-01T10:00:00.000Z", "web01", "dev01", "pad01", "login", "alice")
               + jsonRecord("2026-10-01T10:01:00.000Z", "", "", "", "logout", "bob")
               + "</map>";
    }

    private static String jsonRecord(final String time,
                                     final String host,
                                     final String device,
                                     final String pad,
                                     final String action,
                                     final String user) {
        return "<map><string key=\"time\">" + time + "</string><string key=\"Host Name\">" + host + "</string>"
               + "<map key=\"device info\"><string key=\"host name\">" + device + "</string></map>"
               + "<string key=\" Pad Name \">" + pad + "</string><string key=\"action\">" + action + "</string>"
               + "<string key=\"user\">" + user + "</string></map>";
    }

    // The records the Data Splitter writes, as records:2.
    private static String csvRecords(final SplitterDryRun.DryRun dryRun) {
        final StringBuilder out = new StringBuilder("<records xmlns=\"records:2\">");
        for (final Map<String, String> record : dryRun.records()) {
            out.append("<record>");
            record.forEach((name, value) -> out.append("<data name=\"").append(name).append("\" value=\"")
                    .append(value).append("\"/>"));
            out.append("</record>");
        }
        return out.append("</records>").toString();
    }
}
