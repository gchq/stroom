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
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemasWorld;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;

/// A list's shape is its field's, whatever holds it (decided by the user 2026-12-01): repeat, for_each and pairs over
/// JSON held as text (a key of it, or the array the text is, double encoded too), over held XML and over the XML
/// input, drafted and written as the record's own are. Each case is drafted from a sample, generated and run with
/// Saxon over its first record (the 2026-12-01 probe 1201D: each held case wrote nothing, or one value).
class TestXsltGeneratorHeldLists {

    private static final EventSchema SCHEMA = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);
    private static final int RECORDS = 8;

    @Test
    void aNameValueListHeldAsTextIsWrittenAPairAData() {
        final IntFunction<Object> list = n -> List.of(pair("UserId", "user" + n), pair("ClientIP", "10.0.0." + n),
                pair("Operation", "op" + (n % 3)));
        final List<String> expected = List.of("UserId=user0", "ClientIP=10.0.0.0", "Operation=op0");

        // Before: nothing written (held text read as the record's own array), or the mapping refused.
        assertThat(written(held(list::apply, false))).containsAll(expected);
        assertThat(written(held(n -> Map.of("Parameters", list.apply(n)), false))).containsAll(expected);
        assertThat(written(held(list::apply, true))).containsAll(expected);
    }

    @Test
    void anArrayHeldAsTextIsWrittenAsTheRecordsOwnIs() {
        assertThat(written(held(n -> List.of("t" + n, "u" + n), false))).contains("payload=t0", "payload=u0");
        assertThat(written(held(n -> List.of(Map.of("user", "a" + n), Map.of("user", "b" + n)), false)))
                .contains("user=a0", "user=b0");
    }

    @Test
    void xmlSiblingsNoAttributeTellsApartAreEachWritten() {
        final IntFunction<String> group = n -> "<Group><Name>g" + n + "</Name><Member>a" + n + "</Member>"
                                               + "<Member>b" + n + "</Member></Group>";
        final List<String> held = new ArrayList<>();
        final StringBuilder records = new StringBuilder("<Records>");
        for (int n = 0; n < RECORDS; n++) {
            held.add(ToolJson.dumps(record(n, group.apply(n))));
            records.append("<Rec><id>").append(n).append("</id><time>").append(time(n)).append("</time><action>")
                    .append(action(n)).append("</action>").append(group.apply(n)).append("</Rec>");
        }
        records.append("</Records>");

        // Before: the first Member only.
        assertThat(written(held)).contains("Member=a0", "Member=b0");
        assertThat(written(List.of(records.toString()))).contains("Member=a0", "Member=b0");
    }

    @Test
    void aRepeatOverJsonAnExtractionTakesFromAnElementWritesEveryValue() {
        // Eval 139 (2026-12-01): the topics array of JSON an element held, taken out by an extraction from an xpath,
        // written as its first topic only.
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "xml_fragments");
        mapping.put("xml_namespace", "urn:s");
        mapping.put("record", "Envelope");
        mapping.put("extract", List.of(Map.of("xpath", "Body/*:Prefs/*:Json", "regex", "^(.+)$", "names",
                List.of("preferences"), "flags", "s")));
        mapping.put("json_fields", List.of("preferences"));
        mapping.put("common", List.of(Map.of("path", "EventTime/TimeCreated", "meta", "ReceivedTime",
                        "time_format", "yyyy-MM-dd'T'HH:mm:ss.SSSX"),
                Map.of("path", "EventSource/System/Name", "value", "S"),
                Map.of("path", "EventSource/System/Environment", "value", "E"),
                Map.of("path", "EventSource/Generator", "value", "G"),
                Map.of("path", "EventSource/Device/Name", "value", "d")));
        mapping.put("events", List.of(Map.of("name", "prefs", "fields", List.of(
                Map.of("path", "EventDetail/TypeId", "value", "Update-Prefs"),
                Map.of("path", "EventDetail/Update/After/Object/Type", "value", "Prefs"),
                Map.of("path", "EventDetail/Update/After/Object/Data", "data_name", "topic",
                        "field", "preferences.topics", "repeat", true)))));
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(mapping),
                SCHEMA, "4.1.0");
        final String input = "<records xmlns=\"records:2\"><Envelope xmlns=\"urn:s\"><Body><c:Prefs "
                             + "xmlns:c=\"urn:c\"><c:Json>{\"topics\":[\"security\",\"billing\"]}</c:Json>"
                             + "</c:Prefs></Body></Envelope></records>";

        final List<String> out = new ArrayList<>();
        data(XsltRuns.transform(generated.xslt(), input), out);

        assertThat(out).containsExactly("topic=security", "topic=billing");
    }

    @Test
    void aRepeatOverJsonAnElementHoldsWritesEveryValue() {
        // Eval 139 (Haiku, 2026-12-01): json_fields naming the element itself, as the draft gives it (no extraction).
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "xml_fragments");
        mapping.put("xml_namespace", "urn:s");
        mapping.put("record", "Envelope");
        mapping.put("json_fields", List.of("Body/*:Prefs/*:Json"));
        mapping.put("common", List.of(Map.of("path", "EventTime/TimeCreated", "meta", "ReceivedTime",
                        "time_format", "yyyy-MM-dd'T'HH:mm:ss.SSSX"),
                Map.of("path", "EventSource/System/Name", "value", "S"),
                Map.of("path", "EventSource/System/Environment", "value", "E"),
                Map.of("path", "EventSource/Generator", "value", "G"),
                Map.of("path", "EventSource/Device/Name", "value", "d")));
        mapping.put("events", List.of(Map.of("name", "prefs", "fields", List.of(
                Map.of("path", "EventDetail/TypeId", "value", "Update-Prefs"),
                Map.of("path", "EventDetail/Update/After/Object/Type", "value", "Prefs"),
                Map.of("path", "EventDetail/Update/After/Object/Data", "data_name", "channel",
                        "field", "Body/*:Prefs/*:Json.channel"),
                Map.of("path", "EventDetail/Update/After/Object/Data", "data_name", "topic",
                        "field", "Body/*:Prefs/*:Json.topics", "repeat", true)))));
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(mapping),
                SCHEMA, "4.1.0");
        final String input = "<records xmlns=\"records:2\"><Envelope xmlns=\"urn:s\"><Body><c:Prefs "
                             + "xmlns:c=\"urn:c\"><c:Json>{\"channel\":\"email\",\"topics\":[\"security\","
                             + "\"billing\"]}</c:Json></c:Prefs></Body></Envelope></records>";

        final List<String> out = new ArrayList<>();
        data(XsltRuns.transform(generated.xslt(), input), out);

        assertThat(out).containsExactly("channel=email", "topic=security", "topic=billing");
    }

    @Test
    void elementsInANamespaceOtherThanTheRecordsAreRead() {
        // Probe X6 (2026-12-01): the record in no namespace, its Root in another; drafted as Root/User, which the
        // XSLT (reading the record's namespace by default) read as nothing while the tools read it by local name.
        final StringBuilder records = new StringBuilder("<Records>");
        for (int n = 0; n < RECORDS; n++) {
            records.append("<Rec><id>").append(n).append("</id><time>").append(time(n)).append("</time><action>")
                    .append(action(n)).append("</action><a:Root xmlns:a=\"urn:x\"><a:Op>op").append(n % 3)
                    .append("</a:Op><a:Code>c").append(n % 2).append("</a:Code></a:Root></Rec>");
        }
        records.append("</Records>");

        assertThat(written(List.of(records.toString()))).contains("Op=op0", "Code=c0");
    }

    @Test
    void anXmlNameValueListIsWrittenAPairADataHeldOrNot() {
        // Decision 1 (2026-12-01): XML element lists of names and values, by shape: a name attribute and a value
        // attribute, or its text. Before: a Data per name the sample showed, each by its keyed path.
        final IntFunction<String> items = n -> "<Items><Item Name=\"UserId\" Value=\"user" + n + "\"/>"
                                               + "<Item Name=\"Operation\" Value=\"op" + (n % 3) + "\"/>"
                                               + "<Item Name=\"Zone" + n + "\" Value=\"z" + n + "\"/></Items>";
        final IntFunction<String> data = n -> "<EventData><Data Name=\"UserId\">user" + n + "</Data>"
                                              + "<Data Name=\"Operation\">op" + (n % 3) + "</Data></EventData>";

        for (final IntFunction<String> list : List.of(items, data)) {
            final List<String> held = new ArrayList<>();
            final StringBuilder records = new StringBuilder("<Records>");
            for (int n = 0; n < RECORDS; n++) {
                held.add(ToolJson.dumps(record(n, list.apply(n))));
                records.append("<Rec><id>").append(n).append("</id><time>").append(time(n))
                        .append("</time><action>").append(action(n)).append("</action>").append(list.apply(n))
                        .append("</Rec>");
            }
            records.append("</Records>");
            for (final List<String> sample : List.of(held, List.of(records.toString()))) {
                final List<String> out = written(sample);
                // Every pair, those the sample showed once too; a pair placed by its key written there only.
                assertThat(out).contains("Operation=op0");
                assertThat(out).noneMatch(value -> value.startsWith("UserId="));
                if (list == items) {
                    assertThat(out).contains("Zone0=z0");
                }
            }
        }
    }

    // The Data the first record's Event holds, Name=Value, the sample drafted, decided and generated.
    static List<String> written(final List<String> sample) {
        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", sample)), "Probe", "Probe",
                "Test", null, null, null);
        final Map<String, Object> mapping = decided(JsonValues.map(draft.get("mapping")));
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(mapping),
                SCHEMA, "4.1.0");
        assertThat(generated.problems()).isEmpty();
        final String first = sample.getFirst();
        final String input = first.startsWith("<Records>")
                ? first.substring(0, first.indexOf("</Rec>") + "</Rec>".length()) + "</Records>"
                : TestLocalCheckJsonParity.stroomXml(sample.subList(0, 1));
        final List<String> out = new ArrayList<>();
        data(XsltRuns.transform(generated.xslt(), input), out);
        return out;
    }

    private static void data(final XmlElement element, final List<String> out) {
        if ("Data".equals(element.localName()) && element.get("Value") != null) {
            out.add(element.get("Name") + "=" + element.get("Value"));
        }
        for (final XmlNode child : element.children()) {
            if (child instanceof final XmlElement inner) {
                data(inner, out);
            }
        }
    }

    // The draft as a build would decide it: Unknown kept, and a device given where an action element needs one.
    private static Map<String, Object> decided(final Map<String, Object> mapping) {
        final Map<String, Object> out = new LinkedHashMap<>(mapping);
        final List<Object> common = new ArrayList<>(JsonValues.listOrEmpty(mapping.get("common")));
        common.add(new LinkedHashMap<>(Map.of("path", "EventSource/Device/HostName", "value", "host")));
        out.put("common", common);
        final List<Object> events = new ArrayList<>();
        for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
            final Map<String, Object> kept = new LinkedHashMap<>(rule);
            kept.put("allow_unknown", "kept for the test");
            final List<Object> fields = new ArrayList<>(JsonValues.maps(rule.get("fields")));
            JsonValues.maps(rule.get("fields")).stream()
                    .map(field -> String.valueOf(field.get("path")))
                    .filter(path -> path.endsWith("/Action"))
                    .findFirst()
                    .map(path -> path.substring(0, path.length() - "/Action".length()))
                    .filter(action -> JsonValues.maps(rule.get("fields")).stream()
                            .noneMatch(field -> String.valueOf(field.get("path")).startsWith(action + "/User/")))
                    .ifPresent(action -> fields.add(new LinkedHashMap<>(Map.of("path",
                            action + "/Device/HostName", "value", "host"))));
            kept.put("fields", fields);
            events.add(kept);
        }
        out.put("events", events);
        return out;
    }

    // JSON lines whose payload holds the value as JSON text, encoded once or twice.
    private static List<String> held(final IntFunction<Object> payload, final boolean twice) {
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < RECORDS; n++) {
            final String text = ToolJson.dumps(payload.apply(n));
            lines.add(ToolJson.dumps(record(n, twice
                    ? ToolJson.dumps(text)
                    : text)));
        }
        return lines;
    }

    private static Map<String, Object> record(final int n, final Object payload) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(n));
        out.put("time", time(n));
        out.put("action", action(n));
        out.put("payload", payload);
        return out;
    }

    private static Map<String, Object> pair(final String name, final String value) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("Name", name);
        out.put("Value", value);
        return out;
    }

    private static String time(final int n) {
        return "2026-11-20T10:0" + n + ":00Z";
    }

    private static String action(final int n) {
        return n % 2 == 0
                ? "login"
                : "logout";
    }
}
