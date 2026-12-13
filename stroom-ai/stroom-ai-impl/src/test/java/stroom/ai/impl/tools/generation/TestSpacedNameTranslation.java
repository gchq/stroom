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
import stroom.ai.impl.tools.draft.NameClashes;
import stroom.ai.impl.tools.draft.SplitterXml;
import stroom.ai.impl.tools.sample.SplitterDryRun;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.StroomSplitterRun;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.pipeline.xml.converter.ds3.ConfigFilter;
import stroom.pipeline.xml.converter.ds3.DS3Parser;
import stroom.pipeline.xml.converter.ds3.RootFactory;
import stroom.pipeline.xml.converter.ds3.ref.VarMap;
import stroom.pipeline.xml.converter.json.JSONParserFactory;

import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.Serializer;
import org.junit.jupiter.api.Test;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamResult;

import static org.assertj.core.api.Assertions.assertThat;

/// Audit of 2026-12-13: record field names holding white space (a JSON key `host name`, nested or padded, a CSV
/// heading `Host Name`), drafted, generated and run by Saxon over the records as Stroom's own parsers present them.
class TestSpacedNameTranslation extends XsltRuns {

    private static final SplitterSpec CSV = SplitterSpec.builder("delimited").delimiter(",").header(true)
            .quote("\"").build();

    @Test
    void jsonKeysHoldingSpacesAreDraftedAndWrittenAsTheirOwnData() {
        final List<String> records = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-10-01T08:0" + i + ":00Z");
            record.put("action", "login");
            record.put("host name", "gw0" + i);
            record.put("device info", Map.of("host name", "dev0" + i));
            record.put(" user ", "padded" + i);
            record.put("user", "plain" + i);
            record.put("Src IP", "10.0.0.1");
            record.put("src ip", "10.0.0.2");
            records.add(ToolJson.dumps(record));
        }
        final String json = "[" + String.join(",", records) + "]";
        final Map<String, Object> draft = DraftMapping.draft(List.of(json), "App", "App", "Test", null, null, null);
        // Names normalised (decided by the user 2026-12-13): ' user ' clashes with 'user', so is read apart under a
        // proposed name, 'user_2', the user's to change.
        assertThat(JsonValues.strings(draft.get("fields_seen"))).as("the names the draft shows the agent")
                .contains("host name", "device info.host name", "user", "user_2", "Src IP", "src ip")
                .doesNotContain(" user ");

        final Map<String, Object> mapping = ready(mapOf(draft.get("mapping")));
        final XmlElement event = events(mapping, json).getFirst();

        // 'host name' is the device's host (its home found with the space read as '_'); each other key its own
        // Data, keys differing only in case apart, the padded one under its proposed name.
        assertThat(text(find(event, "EventSource/Device"), "HostName")).as(XmlSerialiser.toXml(event))
                .isEqualTo("gw00");
        // A nested key's Data by its path, joined by '_' (decided by the user 2026-12-06), its own spaces kept.
        assertThat(values(event, "device info_host name")).as(ToolJson.dumps(mapping)).containsExactly("dev00");
        assertThat(values(event, "user_2")).containsExactly("padded0");
        assertThat(text(find(event, "EventSource/User"), "Id")).isEqualTo("plain0");
        assertThat(text(find(event, "EventSource/Client"), "IPAddress")).isEqualTo("10.0.0.1");
        assertThat(values(event, "src ip")).containsExactly("10.0.0.2");
    }

    @Test
    void csvHeadingsHoldingSpacesAreReadAsStroomTrimsThemAndWrittenAsTheirOwnData() {
        final String csv = "time,Host Name, Src IP ,src ip,User\n"
                           + "2026-10-01T08:00:00Z,gw01,10.0.0.1,10.0.0.2,alice\n"
                           + "2026-10-01T08:01:00Z,gw02,10.0.0.1,10.0.0.2,bob\n";
        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SplitterXml.converter(CSV), csv);
        // Stroom trims a padded heading; the dry run reads it alike.
        assertThat(stroom.records().getFirst()).containsOnlyKeys("time", "Host Name", "Src IP", "src ip", "User");
        assertThat(SplitterDryRun.dryRun(CSV, csv).records()).isEqualTo(stroom.records());
        final Map<String, Object> draft = DraftMapping.draft(List.of(csv), "App", "App", "Test", null, null, null);

        final XmlElement event = children(transform(generate(ready(mapOf(draft.get("mapping")))),
                recordsXml(stroom.records())), "Event").getFirst();

        // Each found its home with its space read as '_': the device's host and the client's address.
        assertThat(text(find(event, "EventSource/Device"), "HostName")).as(XmlSerialiser.toXml(event))
                .isEqualTo("gw01");
        assertThat(text(find(event, "EventSource/Client"), "IPAddress")).isEqualTo("10.0.0.1");
        assertThat(values(event, "src ip")).containsExactly("10.0.0.2");
    }

    @Test
    void spacedFieldsInAHandWrittenMappingAreReadByEveryKindOfEntry() {
        final String json = "[{\"time\":\"2026-10-01T08:00:00Z\",\"Event Type\":\"login\",\" user \":\"alice\","
                            + "\"device info\":{\"host name\":\"dev01\"},\"tag list\":[{\"tag name\":\"a\"},"
                            + "{\"tag name\":\"b\"}]},"
                            + "{\"time\":\"2026-10-01T08:01:00Z\",\"Event Type\":\"other\",\" user \":\"bob\","
                            + "\"device info\":{\"host name\":\"dev02\"},\"tag list\":[]}]";
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "json");
        mapping.put("unmatched", "skip");
        mapping.put("common", json("""
                [{"path": "EventTime/TimeCreated", "field": "time"},
                 {"path": "EventSource/System/Name", "value": "App"},
                 {"path": "EventSource/System/Environment", "value": "Dev"},
                 {"path": "EventSource/Generator", "value": "app"},
                 {"path": "EventSource/Device/HostName", "field": "device info.host name"},
                 {"path": "EventSource/User/Id", "field": " user "}]"""));
        mapping.put("events", List.of(rule("logon", List.of(equalsCondition("Event Type", "login")), json("""
                [{"path": "EventDetail/TypeId", "field": "Event Type"},
                 {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                 {"path": "EventDetail/Authenticate/User/Id", "any_of": ["no such", " user "]},
                 {"path": "EventDetail/Authenticate/Data", "data_name": "Tags", "for_each": {"array": "tag list"},
                  "fields": [{"path": "Data", "data_name": "Tag", "field": "tag name"}]}]""")),
                rule("other", List.of(), json("""
                        [{"path": "EventDetail/TypeId", "field": "Event Type"},
                         {"path": "EventDetail/Unknown/Data", "data_name": "user", "field": " user "}]"""))));

        final List<XmlElement> events = children(transform(generate(mapping), stroomXml(json)), "Event");

        final XmlElement logon = events.getFirst();
        assertThat(text(descendant(logon, "Device"), "HostName")).as(XmlSerialiser.toXml(logon)).isEqualTo("dev01");
        assertThat(text(find(logon, "EventSource/User"), "Id")).isEqualTo("alice");
        assertThat(text(find(logon, "EventDetail/Authenticate/User"), "Id")).isEqualTo("alice");
        assertThat(values(logon, "Tag")).containsExactly("a", "b");
        assertThat(descendant(events.get(1), "Unknown")).as(XmlSerialiser.toXml(events.get(1))).isNotNull();
        assertThat(values(events.get(1), "user")).containsExactly("bob");
    }

    @Test
    void aSpacedFieldNameFindsTheHomeItsUnspacedSpellingFinds() {
        final Map<String, Object> spaced = draftOf("Event Type", "User Name", "Src IP", "Host Name");
        final Map<String, Object> snake = draftOf("event_type", "user_name", "src_ip", "host_name");

        // Found for snake case: the user, the client's address, the host and the kind of event.
        assertThat(commonFields(snake)).containsEntry("EventSource/User/Id", "user_name")
                .containsEntry("EventSource/Client/IPAddress", "src_ip")
                .containsEntry("EventSource/Device/HostName", "host_name");
        assertThat(ruleNames(snake)).contains("login", "logout");
        // The same fields spelt with a space: each left as Unknown Data, every record one 'other' event.
        assertThat(commonFields(spaced)).containsEntry("EventSource/User/Id", "User Name")
                .containsEntry("EventSource/Client/IPAddress", "Src IP")
                .containsEntry("EventSource/Device/HostName", "Host Name");
        assertThat(ruleNames(spaced)).contains("login", "logout");
    }

    @Test
    void twoCsvHeadingsAlikeOnceTrimmedKeepBothValues() {
        final String csv = "time,Host Name, Host Name ,User\n2026-10-01T08:00:00Z,a,b,u1\n"
                           + "2026-10-01T08:01:00Z,a2,b2,u2\n";
        final Map<String, Object> draft = DraftMapping.draft(List.of(csv), "App", "App", "Test", null, null, null);
        // The converter's $heading$ writes a data element a column: Stroom writes both, named alike once trimmed.
        final String records = "<records xmlns=\"records:2\"><record>"
                               + "<data name=\"time\" value=\"2026-10-01T08:00:00Z\"/>"
                               + "<data name=\"Host Name\" value=\"a\"/><data name=\"Host Name\" value=\"b\"/>"
                               + "<data name=\"User\" value=\"u1\"/></record></records>";

        final XmlElement event = children(transform(generate(ready(mapOf(draft.get("mapping")))), records), "Event")
                .getFirst();

        // Seen: one Data 'Host Name' of 'a'; 'b' is in no element, and nothing says so.
        assertThat(String.valueOf(draft.get("notes")) + XmlSerialiser.toXml(event)).as(ToolJson.dumps(draft))
                .contains("\"b\"");
    }

    @Test
    void aRegexNameWithLeadingOrTrailingSpacesIsReadAsStroomWritesIt() {
        final SplitterSpec spec = SplitterSpec.builder("regex").pattern("^(\\S+) (\\S+) (\\S+) (.*)$")
                .names(List.of("time", "host name", " user ", "message")).build();
        final String text = "2026-10-01T08:00:00Z gw01 alice hello world\n2026-10-01T08:01:00Z gw02 bob bye now\n";
        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SplitterXml.converter(spec), text);
        // An inner space is kept by both; the padding only by the dry run.
        assertThat(stroom.records().getFirst()).containsEntry("host name", "gw01").containsEntry("user", "alice");
        assertThat(SplitterDryRun.dryRun(spec, text).records().getFirst()).containsEntry("host name", "gw01");

        final Map<String, Object> draft = DraftMapping.draft(List.of(text), "App", "App", "Test", null, null, spec);
        final XmlElement event = children(transform(generate(ready(mapOf(draft.get("mapping")))),
                recordsXml(stroom.records())), "Event").getFirst();

        assertThat(XmlSerialiser.toXml(event)).as(ToolJson.dumps(draft)).contains("alice");
        assertThat(SplitterDryRun.dryRun(spec, text).records()).as("the dry run against Stroom")
                .isEqualTo(stroom.records());
    }

    @Test
    void keyValueKeysHoldingSpacesAreReadWhole() {
        final String text = "Host Name=gw01, User Id=alice, Src IP=10.0.0.1\n"
                            + "Host Name=gw02, User Id=bob, Src IP=10.0.0.2\n";
        final SplitterSpec spec = SplitterSpec.builder("key_value").delimiter(", ").build();
        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SplitterXml.converter(spec), text);
        final Map<String, Object> draft = DraftMapping.draft(List.of(text), "App", "App", "Test", null, null, null);

        // Seen: Stroom reads no record ("Expressions failed to match all of the content"); the draft infers a
        // one-word prefix field and a key=value body, its first key 'Name' ('Host' left in the prefix).
        assertThat(stroom.records()).as(stroom.records() + " " + stroom.errors())
                .contains(Map.of("Host Name", "gw01", "User Id", "alice", "Src IP", "10.0.0.1"));
        assertThat(SplitterDryRun.dryRun(spec, text).records()).isEqualTo(stroom.records());
        assertThat(JsonValues.strings(draft.get("fields_seen"))).as(ToolJson.dumps(draft))
                .contains("Host Name", "User Id", "Src IP")
                .doesNotContain("Name", "Id", "IP");
    }

    @Test
    void aJsonKeyPaddedOrSpacedAloneIsReadByItsNormalisedName() {
        final String json = "[{\"time\":\"2026-10-01T08:00:00Z\",\" user \":\"alice\",\"Src  IP\":\"10.0.0.1\","
                            + "\"device info\":{\" host name \":\"dev01\"}},"
                            + "{\"time\":\"2026-10-01T08:01:00Z\",\" user \":\"bob\",\"Src  IP\":\"10.0.0.2\","
                            + "\"device info\":{\" host name \":\"dev02\"}}]";
        final Map<String, Object> draft = DraftMapping.draft(List.of(json), "App", "App", "Test", null, null, null);
        final Map<String, String> common = commonFields(mapOf(draft.get("mapping")));

        // Each read and placed by its normalised name, as the user's, the client's address and the device's host.
        assertThat(common).containsEntry("EventSource/User/Id", "user")
                .containsEntry("EventSource/Client/IPAddress", "Src IP")
                .containsEntry("EventSource/Device/HostName", "device info.host name");
        assertThat(draft).doesNotContainKey(NameClashes.CLASHES);
        final String xslt = generate(ready(mapOf(draft.get("mapping"))));
        assertThat(xslt).contains("*[normalize-space(@key)='user']");
        final XmlElement event = children(transform(xslt, stroomXml(json)), "Event").getFirst();
        assertThat(text(find(event, "EventSource/User"), "Id")).as(XmlSerialiser.toXml(event)).isEqualTo("alice");
        assertThat(text(find(event, "EventSource/Client"), "IPAddress")).isEqualTo("10.0.0.1");
        assertThat(text(find(event, "EventSource/Device"), "HostName")).isEqualTo("dev01");
    }

    @Test
    void aJsonClashIsReadApartEachByItsOwnSpellingUnderTheUsersName() {
        final String json = "[{\"time\":\"2026-10-01T08:00:00Z\",\"action\":\"login\",\" user \":\"padded\","
                            + "\"user\":\"plain\"},{\"time\":\"2026-10-01T08:01:00Z\",\"action\":\"login\","
                            + "\"user\":\"plain2\",\" user \":\"padded2\"}]";
        final Map<String, Object> notes = Map.of(NameClashes.FIELD_RENAMES, Map.of(" user ", "user padded"));

        final Map<String, Object> draft = DraftMapping.draft(List.of(json), "App", "App", "Test", notes, null, null);

        assertThat(JsonValues.maps(draft.get(NameClashes.CLASHES))).singleElement().satisfies(clash -> assertThat(
                clash).containsEntry("field", " user ").containsEntry("read_as", "user padded")
                .containsEntry("renamed_by_user", true));
        final Map<String, Object> mapping = ready(mapOf(draft.get("mapping")));
        assertThat(JsonValues.maps(mapping.get(TranslationMapping.RAW_NAMES))).containsExactly(
                Map.of("field", "user padded", "raw", " user "), Map.of("field", "user", "raw", "user"));
        final String xslt = generate(mapping);
        assertThat(xslt).contains("*[@key=' user ']")
                .contains("*[normalize-space(@key)='user'][not(@key = (' user '))]");
        final List<XmlElement> events = children(transform(xslt, stroomXml(json)), "Event");
        // Each value under its own field, whichever order the record's keys come in: 'user' the event's user.
        assertThat(values(events.getFirst(), "user padded")).as(xslt).containsExactly("padded");
        assertThat(text(find(events.getFirst(), "EventSource/User"), "Id")).isEqualTo("plain");
        assertThat(values(events.get(1), "user padded")).containsExactly("padded2");
        assertThat(text(find(events.get(1), "EventSource/User"), "Id")).isEqualTo("plain2");
    }

    @Test
    void csvHeadingsAlikeOnceTrimmedAreReadByTheirPlaces() {
        final String csv = "time,Host Name, Host Name ,User\n2026-10-01T08:00:00Z,a,b,u1\n";
        final Map<String, Object> draft = DraftMapping.draft(List.of(csv), "App", "App", "Test", null, null, null);
        final Map<String, Object> mapping = ready(mapOf(draft.get("mapping")));

        assertThat(JsonValues.maps(mapping.get(TranslationMapping.RAW_NAMES))).containsExactly(
                Map.of("field", "Host Name", "raw", "Host Name"), Map.of("field", "Host Name_2", "raw", " Host Name "));
        assertThat(generate(mapping)).contains("data[@name='Host Name'][1]/@value")
                .contains("data[@name='Host Name'][2]/@value");
    }

    @Test
    void csvHeadingsAlikeOnceNormalisedReadWithASavedConverterAreAskedAndKeepBothValues() {
        // Asked by the user 2026-12-13: with a Data Splitter saved, the draft reads the records with it (Stroom's own
        // parser), not with a spec's dry run.
        final String converter = SplitterXml.converter(CSV);
        final SplitterSpec saved = SplitterSpec.ofConverter(converter);
        for (final String spelling : List.of(" Host Name ", "Host  Name")) {
            final String csv = "time,Host Name," + spelling + ",User\n"
                               + "2026-10-01T08:00:00Z,first-host,second-host,u1\n"
                               + "2026-10-01T08:01:00Z,first-host2,second-host2,u2\n";

            // The save's sample check reads the records as the draft does: alike with the spec or the converter.
            assertThat(SplitterDryRun.dryRun(saved, csv).records()).as(spelling)
                    .isEqualTo(SplitterDryRun.dryRun(CSV, csv).records());

            final Map<String, Object> draft = DraftMapping.draft(List.of(csv), "App", "App", "Test", null, null,
                    saved);

            assertThat(JsonValues.maps(draft.get(NameClashes.CLASHES))).as(spelling + ": " + ToolJson.dumps(draft))
                    .isNotEmpty();
            final Map<String, Object> mapping = ready(mapOf(draft.get("mapping")));
            final XmlElement event = children(transform(generate(mapping), stroomXml(converter, csv)), "Event")
                    .getFirst();
            assertThat(XmlSerialiser.toXml(event)).as(spelling + ": " + ToolJson.dumps(mapping))
                    .contains("first-host").contains("second-host");
        }
    }

    @Test
    void aHeadingGivenTwiceReadWithASavedConverterKeepsEachValueAsARepeat() {
        final String csv = "time,a,a\n2026-10-01T08:00:00Z,1,2\n";
        final SplitterSpec saved = SplitterSpec.ofConverter(SplitterXml.converter(CSV));

        final SplitterDryRun.DryRun run = SplitterDryRun.dryRun(saved, csv);

        // Not a clash: one name, given twice; each value kept, as the spec's dry run keeps them.
        assertThat(run.records()).containsExactly(Map.of("time", "2026-10-01T08:00:00Z", "a", "1"));
        assertThat(run.repeatsOf(0)).isEqualTo(Map.of("a", List.of("1", "2")));
        assertThat(SplitterDryRun.dryRun(CSV, csv).repeatsOf(0)).isEqualTo(run.repeatsOf(0));
    }

    @Test
    void regexNamesPaddedOrSpacedAreNamedNormalisedAndAClashOfThemKeptApart() {
        final SplitterSpec spec = SplitterSpec.builder("regex").pattern("^(\\S+) (\\S+) (\\S+) (.*)$")
                .names(List.of("time", "Host  Name", " user ", "message")).build();
        assertThat(spec.names()).containsExactly("time", "Host Name", "user", "message");
        final SplitterSpec clash = SplitterSpec.builder("regex").pattern("^(\\S+) (\\S+) (\\S+) (.*)$")
                .names(List.of("time", "user", " user ", "message")).build();
        assertThat(clash.names()).containsExactly("time", "user", " user ", "message");
        final String text = "2026-10-01T08:00:00Z alice bob hello\n";

        final Map<String, Object> draft = DraftMapping.draft(List.of(text), "App", "App", "Test", null, null, clash);
        final Map<String, Object> mapping = ready(mapOf(draft.get("mapping")));
        // Stroom writes both under 'user' (it trims a name): each read by its place.
        final String records = "<records xmlns=\"records:2\"><record>"
                               + "<data name=\"time\" value=\"2026-10-01T08:00:00Z\"/>"
                               + "<data name=\"user\" value=\"alice\"/><data name=\"user\" value=\"bob\"/>"
                               + "<data name=\"message\" value=\"hello\"/></record></records>";
        final XmlElement event = children(transform(generate(mapping), records), "Event").getFirst();

        assertThat(String.valueOf(draft.get("notes"))).contains("user_2");
        assertThat(XmlSerialiser.toXml(event)).as(ToolJson.dumps(mapping)).contains("alice").contains("bob");
    }

    // --------------------------------------------------------------------------------


    // A JSON array of three records, keyed by the given names: the kind of event, a user, an address and a host.
    private static Map<String, Object> draftOf(final String kind, final String user, final String ip,
                                               final String host) {
        final List<String> records = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-10-01T08:0" + i + ":00Z");
            record.put(kind, i == 2
                    ? "logout"
                    : "login");
            record.put(user, "alice" + i);
            record.put(ip, "10.0.0." + i);
            record.put(host, "gw0" + i);
            records.add(ToolJson.dumps(record));
        }
        return mapOf(DraftMapping.draft(List.of("[" + String.join(",", records) + "]"), "App", "App", "Test", null,
                null, null).get("mapping"));
    }

    private static Map<String, String> commonFields(final Map<String, Object> mapping) {
        final Map<String, String> out = new LinkedHashMap<>();
        JsonValues.maps(mapping.get("common")).stream()
                .filter(entry -> entry.get("field") != null)
                .forEach(entry -> out.put(String.valueOf(entry.get("path")), String.valueOf(entry.get("field"))));
        return out;
    }

    private static List<String> ruleNames(final Map<String, Object> mapping) {
        return JsonValues.maps(mapping.get("events")).stream().map(rule -> String.valueOf(rule.get("name"))).toList();
    }

    // The draft made ready to build: a host given where the draft found none, Unknown kept.
    private static Map<String, Object> ready(final Map<String, Object> drafted) {
        final Map<String, Object> mapping = new LinkedHashMap<>(drafted);
        final List<Object> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        if (!commonFields(drafted).containsKey("EventSource/Device/HostName")) {
            common.add(Map.of("path", "EventSource/Device/HostName", "value", "h1"));
        }
        mapping.put("common", common);
        final List<Object> rules = new ArrayList<>();
        for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
            final Map<String, Object> kept = new LinkedHashMap<>(rule);
            final List<Object> fields = new ArrayList<>(JsonValues.maps(rule.get("fields")));
            if (String.valueOf(fields).contains("Authenticate")) {
                fields.add(Map.of("path", "EventDetail/Authenticate/User/Id", "value", "u"));
            } else {
                kept.put("allow_unknown", "kept for the audit");
            }
            kept.put("fields", fields);
            rules.add(kept);
        }
        mapping.put("events", rules);
        return mapping;
    }

    private static String generate(final Map<String, Object> mapping) {
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(mapping),
                SCHEMA, "4.1.0");
        assertThat(generated.ok()).as(String.valueOf(generated.problems())).isTrue();
        return generated.xslt();
    }

    private static List<XmlElement> events(final Map<String, Object> mapping, final String json) {
        return children(transform(generate(mapping), stroomXml(json)), "Event");
    }

    private static List<String> values(final XmlElement event, final String name) {
        return having(event, EVT, "Data", "Name", name).stream().map(found -> found.get("Value")).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(final Object value) {
        return (Map<String, Object>) value;
    }

    // Records as Stroom's Data Splitter writes them, from its run's records.
    private static String recordsXml(final List<Map<String, String>> records) {
        final StringBuilder out = new StringBuilder("<records xmlns=\"records:2\">");
        for (final Map<String, String> record : records) {
            out.append("<record>");
            record.forEach((name, value) -> out.append("<data name=\"").append(name).append("\" value=\"")
                    .append(value).append("\"/>"));
            out.append("</record>");
        }
        return out.append("</records>").toString();
    }

    // The records as Stroom's Data Splitter writes them from a converter.
    private static String stroomXml(final String converter, final String sample) {
        try {
            final RootFactory factory = new RootFactory();
            final SAXParserFactory parserFactory = SAXParserFactory.newInstance();
            parserFactory.setNamespaceAware(true);
            final XMLReader configReader = parserFactory.newSAXParser().getXMLReader();
            configReader.setContentHandler(new ConfigFilter(factory));
            configReader.parse(new InputSource(new StringReader(converter)));
            factory.compile();
            final DS3Parser parser = new DS3Parser(factory.newInstance(new VarMap()), RootFactory.MIN_BUFFER_SIZE,
                    factory.getBufferSize());
            final StringWriter out = new StringWriter();
            final Serializer serializer = new Processor(false).newSerializer(out);
            serializer.setOutputProperty(Serializer.Property.VERSION, "1.1");
            parser.setContentHandler(serializer.getContentHandler());
            parser.parse(new InputSource(new StringReader(sample)));
            return out.toString();
        } catch (final Exception e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    // JSON as XML, as Stroom's JSON reader writes it.
    private static String stroomXml(final String json) {
        try {
            final StringWriter out = new StringWriter();
            TransformerFactory.newInstance().newTransformer().transform(new SAXSource(new JSONParserFactory()
                    .getParser(), new InputSource(new StringReader(json))), new StreamResult(out));
            return out.toString();
        } catch (final TransformerException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }
}
