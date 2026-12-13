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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The events the XSLT generated from a draft writes (run with plain Saxon here, Stroom's format-date standing in
/// as the time itself).
class TestDraftedEvents extends XsltRuns {

    private static final String FW_JSON = """
            {"timestamp":"2026-10-01T09:00:12+10:00","device":"FW-EDGE-01","event_type":"TRAFFIC","severity":"INFO",\
            "src_ip":"192.0.2.10","src_port":54321,"dst_ip":"198.51.100.20","dst_port":443,"protocol":"TCP",\
            "action":"ALLOW","rule_id":1001,"bytes_sent":1520,"bytes_received":8450,"username":"",\
            "message":"Outbound HTTPS connection allowed"}
            {"timestamp":"2026-10-01T09:01:00+10:00","device":"FW-EDGE-01","event_type":"LOGIN","severity":"INFO",\
            "src_ip":"192.0.2.11","src_port":1,"dst_ip":"198.51.100.1","dst_port":22,"protocol":"TCP",\
            "action":"ALLOW","rule_id":7,"bytes_sent":0,"bytes_received":0,"username":"alice",\
            "message":"Admin login"}
            """;

    @SuppressWarnings("unchecked")
    private static Map<String, Object> decided(final Map<String, Object> draft) {
        final Map<String, Object> mapping = new LinkedHashMap<>((Map<String, Object>) draft.get("mapping"));
        final List<Object> events = new ArrayList<>();
        for (final Object item : (List<Object>) mapping.get("events")) {
            final Map<String, Object> rule = new LinkedHashMap<>((Map<String, Object>) item);
            if (((List<Map<String, Object>>) rule.get("fields")).stream()
                    .anyMatch(f -> ((String) f.get("path")).contains("/Unknown/"))) {
                rule.put("allow_unknown", "kept unknown for the test");
            }
            events.add(rule);
        }
        mapping.put("events", events);
        return mapping;
    }

    // OData keys (an Azure Log Analytics feed's): the record's own, and those of the objects in its list.
    private static final String ODATA_JSON = """
            {"TimeGenerated":"2026-10-01T09:00:12Z","OperationName":"Add member","@odata.id":"r1","a/b":"s1",\
            "value":[{"@odata.id":"rows(1)","@odata.type":"#Row","Target@odata.type":"#User","Target":"alice",\
            "d(e)":"z1"}]}
            {"TimeGenerated":"2026-10-01T09:01:12Z","OperationName":"Remove member","@odata.id":"r2","a/b":"s2",\
            "value":[{"@odata.id":"rows(2)","@odata.type":"#Row","Target@odata.type":"#User","Target":"bob",\
            "d(e)":"z2"}]}
            """;

    private static final String ODATA_RECORD = """
            <map xmlns="http://www.w3.org/2013/XSL/json"><map>
            <string key="TimeGenerated">2026-10-01T09:00:12Z</string>
            <string key="OperationName">Add member</string><string key="@odata.id">r1</string>
            <string key="a/b">s1</string>
            <array key="value"><map><string key="@odata.id">rows(1)</string><string key="@odata.type">#Row</string>
            <string key="Target@odata.type">#User</string><string key="Target">alice</string>
            <string key="d(e)">z1</string></map></array>
            </map></map>""";

    @Test
    void keysHoldingCharactersANameMayNotHoldAreReadByTheirOwnSpelling() {
        // Decided by the user 2026-12-09: each Data named with the key's refused characters underscores, its value
        // still read by the key as spelt (*[normalize-space(@key)='@odata.id']).
        final Map<String, Object> mapping = decided(DraftMapping.draft(Map.of("law.jsonl", ODATA_JSON),
                "Log Analytics", "LAW", "Prod", null, null, null));
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.add(Map.of("path", "EventSource/Device/HostName", "value", "law"));
        mapping.put("common", common);
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(mapping), SCHEMA,
                "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
        assertThat(result.xslt()).contains("*[normalize-space(@key)='@odata.id']", "*[normalize-space(@key)='Targe"
                + "t@odata.type']");

        final List<String> logged = new ArrayList<>();
        final XmlElement events = transform(result.xslt(), ODATA_RECORD, Map.of(), logged);

        assertThat(invalid(events, XSD)).isEmpty();
        // Every key read, none reported read by no rule.
        assertThat(logged).noneSatisfy(line -> assertThat(line).contains(XsltGenerator.UNREAD_FIELD));
        final List<String> data = new ArrayList<>();
        children(events, "Event").forEach(event -> collectData(event, data));
        assertThat(data).contains("odata.id=r1", "a_b=s1",
                "value{odata.id=rows(1), odata.type=#Row, Target_odata.type=#User, Target=alice, d_e=z1}");
    }

    // A record whose list items' keys and a dotted key's object's keys are each read but one.
    private static final String UNREAD_JSON = """
            {"TimeGenerated":"2026-10-01T09:00:12Z","OperationName":"Add","x.y":{"c":"1","d":"2"},\
            "value":[{"@odata.id":"rows(1)","@odata.type":"#Row","Target":"alice"}]}
            {"TimeGenerated":"2026-10-01T09:01:12Z","OperationName":"Del","x.y":{"c":"3","d":"4"},\
            "value":[{"@odata.id":"rows(2)","@odata.type":"#Row","Target":"bob"}]}
            """;

    private static final String UNREAD_RECORD = """
            <map xmlns="http://www.w3.org/2013/XSL/json"><map>
            <string key="TimeGenerated">2026-10-01T09:00:12Z</string><string key="OperationName">Add</string>
            <map key="x.y"><string key="c">1</string><string key="d">2</string></map>
            <array key="value"><map><string key="@odata.id">rows(1)</string><string key="@odata.type">#Row</string>
            <string key="Target">alice</string></map></array>
            </map></map>""";

    @Test
    void aNestedFieldNoRuleReadsIsReportedAsTheMappingSpellsIt() {
        // Before: the check compared the mapping's spellings (value.['@odata.id']) with the record's keys joined by
        // dots (value.@odata.id), so every bracketed nested key read was reported unread, and a dotted record key
        // holding an object was cut at its dot ('[''x').
        final Map<String, Object> mapping = decided(DraftMapping.draft(Map.of("law.jsonl", UNREAD_JSON),
                "Log Analytics", "LAW", "Prod", null, null, null));
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.add(Map.of("path", "EventSource/Device/HostName", "value", "law"));
        mapping.put("common", common);
        leaveOut(mapping, List.of("['@odata.type']", "['x.y'].d"));
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(mapping), SCHEMA,
                "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
        assertThat(result.xslt()).doesNotContain("'[''x'");

        final List<String> logged = new ArrayList<>();
        transform(result.xslt(), UNREAD_RECORD, Map.of(), logged);

        assertThat(logged).filteredOn(line -> line.contains(XsltGenerator.UNREAD_FIELD))
                .extracting(line -> line.substring(line.indexOf(XsltGenerator.UNREAD_FIELD)
                                                   + XsltGenerator.UNREAD_FIELD.length(),
                        line.indexOf(XsltGenerator.UNREAD_FIELD_END)))
                .containsExactlyInAnyOrder("value['@odata.type']", "['x.y'].d");
    }

    // Every Data entry (at any depth) reading one of the fields taken out.
    private static void leaveOut(final Object json, final List<String> fields) {
        if (json instanceof final Map<?, ?> map) {
            map.values().forEach(value -> leaveOut(value, fields));
            if (map.get("fields") instanceof final List<?> list) {
                final List<Object> kept = new ArrayList<>(list);
                kept.removeIf(entry -> entry instanceof final Map<?, ?> data
                                       && data.get("field") instanceof final String field && fields.contains(field));
                @SuppressWarnings("unchecked")
                final Map<String, Object> writable = (Map<String, Object>) map;
                writable.put("fields", kept);
            }
        } else if (json instanceof final List<?> list) {
            list.forEach(value -> leaveOut(value, fields));
        }
    }

    // Every Data tree below an element, as TestListChange writes them.
    private static void collectData(final XmlElement in, final List<String> out) {
        out.addAll(TestListChange.dataTrees(in));
        in.childElements().stream()
                .filter(child -> !"Data".equals(child.localName()))
                .forEach(child -> collectData(child, out));
    }

    @Test
    void theDraftsEventsComeOutRight() {
        final Map<String, Object> mapping = decided(DraftMapping.draft(Map.of("fw.jsonl", FW_JSON),
                "FortiOS firewall", null, null, null, null, null));
        mapping.put("unmatched", "skip");
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(mapping), SCHEMA,
                "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
        final String xml = "<map xmlns=\"http://www.w3.org/2013/XSL/json\"><map><string key=\"timestamp\">"
                           + "2026-10-01T09:01:00.000Z</string><string key=\"device\">FW</string><string "
                           + "key=\"event_type\">LOGIN</string><string key=\"username\">alice</string><string "
                           + "key=\"src_ip\">192.0.2.11</string><string key=\"protocol\">TCP</string></map></map>";
        final XmlElement events = transform(result.xslt().replace("stroom:format-date(", "string(")
                .replace(", 'yyyy-MM-dd''T''HH:mm:ssXXX')", ")"), xml);
        assertThat(invalid(events, XSD)).isEmpty();
        assertThat(text(descendant(events, "Authenticate"), "User/Id")).isEqualTo("alice");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theKeyValuePairsOfATextFieldComeOutAsTheirFields() {
        final Map<String, Object> drafts = json(resource("/stroom/ai/impl/tools/draft/draft_cases.json")
                .replaceFirst("^\\[", "{\"all\": [") + "}");
        final Map<String, Object> audit = ((List<Map<String, Object>>) drafts.get("all")).stream()
                .filter(entry -> "test audit".equals(entry.get("name")))
                .findFirst()
                .orElseThrow();
        final String text = ((Map<String, String>) audit.get("samples")).get("audit.xml");
        final Map<String, Object> mapping = decided(DraftMapping.draft(audit.get("samples"), "Secret Server",
                "Secret Server", "Prod", null, null, null));
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(mapping), SCHEMA,
                "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
        final XmlElement events = transform(result.xslt().replace("stroom:format-date(", "string(")
                .replace(", 'yyyy-MM-dd''T''HH:mm:ss.SSSX')", ")"), "<Events>" + text + "</Events>");
        assertThat(invalid(events, XSD)).isEmpty();
        final List<XmlElement> all = children(events, "Event");
        assertThat(all).hasSize(5);
        final XmlElement first = all.get(0);
        assertThat(text(first, "EventSource/Client/IPAddress")).isEqualTo("192.0.2.45");
        assertThat(text(descendant(first, "Authenticate"), "Action")).isEqualTo("Logon");
        assertThat(text(all.get(1), "EventSource/SessionId")).isEqualTo("6399");
        final Map<String, String> values = new LinkedHashMap<>();
        all.get(3).iterElements(EVT, "Data").forEach(d -> values.put(d.get("Name"), d.get("Value")));
        // A dash inside a value stays (only one before another key parts them), and a value stops before (Item
        // Id: ...).
        // By User acted: the event's user; the user named (acted on) is Data.
        assertThat(text(all.get(3), "EventSource/User/Id")).isEqualTo("domain.com\\riley.chen");
        // Each Data named by its key as the text spells it (decision 11, 2026-12-01).
        assertThat(values).containsEntry("Secret", "Firewall - Edge Admin")
                .containsEntry("User", "domain.com\\Chen, Riley")
                .containsEntry("Item Id", "224")
                .containsEntry("Action", "View");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aKeyGivenTwiceInOneTextComesOutBothTimes() {
        // Decided by the user 2026-12-02 (eval case 136): uid, then uid_2, the XSLT reading them as the draft did.
        final StringBuilder lines = new StringBuilder();
        for (int n = 0; n < 4; n++) {
            lines.append("{\"time\": \"2026-11-20T10:0").append(n)
                    .append(":00.000Z\", \"msg\": \"pam_unix(sshd:session): session opened for user u").append(n)
                    .append("(uid=110").append(n).append(") by (uid=0)\"}\n");
        }
        final Map<String, Object> mapping = decided(DraftMapping.draft(Map.of("auth.jsonl", lines.toString()),
                "sshd", "Auth", "Prod", null, null, null));
        mapping.put("unmatched", "skip");
        // The host the agent would give.
        final List<Object> common = new ArrayList<>((List<Object>) mapping.get("common"));
        common.add(Map.of("path", "EventSource/Device/HostName", "value", "host-1"));
        mapping.put("common", common);
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(mapping), SCHEMA,
                "4.1.0");
        assertThat(result.problems()).as(String.valueOf(mapping)).isEmpty();
        final String xml = "<map xmlns=\"http://www.w3.org/2013/XSL/json\"><map><string key=\"time\">"
                           + "2026-11-20T10:00:00.000Z</string><string key=\"msg\">pam_unix(sshd:session): session "
                           + "opened for user u0(uid=1100) by (uid=0)</string></map></map>";
        final XmlElement events = transform(result.xslt().replace("stroom:format-date(", "string(")
                .replace(", 'yyyy-MM-dd''T''HH:mm:ss.SSSX')", ")"), xml);
        assertThat(invalid(events, XSD)).isEmpty();
        assertThat(text(events, "Event/EventSource/User/Id")).isEqualTo("1100");
        final Map<String, String> values = new LinkedHashMap<>();
        events.iterElements(EVT, "Data").forEach(d -> values.put(d.get("Name"), d.get("Value")));
        assertThat(values).containsEntry("uid_2", "0");
    }

    @Test
    @SuppressWarnings("unchecked")
    void keysWithAnApostropheOrLettersNotAsciiComeOutAsTheirFields() {
        // A key's word may hold an apostrophe inside it and letters not ASCII (decided by the user 2026-12-09): the
        // XSLT's string literals quote the key, and its one pass reads the value the draft read.
        final StringBuilder lines = new StringBuilder();
        for (int n = 0; n < 4; n++) {
            lines.append("{\"time\": \"2026-11-20T10:0").append(n).append(":00.000Z\", \"msg\": \"ViewedBy: u")
                    .append(n).append(", CaseID: T-").append(n).append(", Author's ID: A").append(n)
                    .append(", Nom d'hôte: srv").append(n).append("\"}\n");
        }
        final Map<String, Object> mapping = decided(DraftMapping.draft(Map.of("case.jsonl", lines.toString()),
                "Cases", "Cases", "Prod", null, null, null));
        mapping.put("unmatched", "skip");
        final List<Object> common = new ArrayList<>((List<Object>) mapping.get("common"));
        common.add(Map.of("path", "EventSource/Device/HostName", "value", "host-1"));
        mapping.put("common", common);
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(mapping), SCHEMA,
                "4.1.0");
        assertThat(result.problems()).as(String.valueOf(mapping)).isEmpty();
        final String xml = "<map xmlns=\"http://www.w3.org/2013/XSL/json\"><map><string key=\"time\">"
                           + "2026-11-20T10:00:00.000Z</string><string key=\"msg\">ViewedBy: u0, CaseID: T-0, "
                           + "Author's ID: A0, Nom d'hôte: srv0</string></map></map>";
        final XmlElement events = transform(result.xslt().replace("stroom:format-date(", "string(")
                .replace(", 'yyyy-MM-dd''T''HH:mm:ss.SSSX')", ")"), xml);
        assertThat(invalid(events, XSD)).isEmpty();
        final Map<String, String> values = new LinkedHashMap<>();
        events.iterElements(EVT, "Data").forEach(d -> values.put(d.get("Name"), d.get("Value")));
        assertThat(values).containsEntry("Author's ID", "A0").containsEntry("Nom d'hôte", "srv0")
                .containsEntry("CaseID", "T-0");
    }

    @Test
    void aSyslogLinesPairsHeldTwoLevelsDownComeOutFromItsMessage() {
        // A probe's records (2026-12-08): JSON whose message holds JSON whose msg is mostly a syslog line with pairs,
        // a quarter plain text. The XSLT reads the pairs from the line's message, as the draft did, not the header's
        // `CaseAudit: ` as a pair swallowing user; a plain value is read as it was, its words the description.
        final List<XmlElement> all = heldSyslogLineEvents(4);

        assertThat(all).hasSize(12);
        final XmlElement first = all.get(0);
        assertThat(text(first, "EventSource/User/Id")).isEqualTo("alice");
        assertThat(text(first, "EventSource/Device/HostName")).isEqualTo("app00");
        assertThat(text(first, "EventDetail/TypeId")).isEqualTo("assign");
        final Map<String, String> values = new LinkedHashMap<>();
        first.iterElements(EVT, "Data").forEach(d -> values.put(d.get("Name"), d.get("Value")));
        assertThat(values).containsEntry("case", "C-0").doesNotContainKey("CaseAudit");
        assertThat(text(all.get(1), "EventSource/User/Id")).isEqualTo("bob");
        assertThat(text(all.get(1), "EventDetail/TypeId")).isEqualTo("close");
        // The plain value: its words the event's description, and the wrapper's host its host.
        final XmlElement plain = all.get(3);
        assertThat(text(plain, "EventDetail/Description")).isEqualTo("Heartbeat ok, 3 ms since last check");
        assertThat(text(plain, "EventSource/Device/HostName")).isEqualTo("relay");
        assertThat(find(plain, "EventSource/User")).isNull();
    }

    @Test
    void aFieldMostlyOfSyslogLinesKeepsItsPlainValuesWhole() {
        // Five in six values syslog lines (at least four in five, so read as a syslog line's field): the header is
        // optional all the same, so a plain value is its message whole and its words are in the event, not lost
        // (lane H's probe, 2026-12-08).
        final List<XmlElement> all = heldSyslogLineEvents(6);

        assertThat(all).hasSize(12);
        final XmlElement first = all.get(0);
        assertThat(text(first, "EventSource/User/Id")).isEqualTo("alice");
        assertThat(text(first, "EventSource/Device/HostName")).isEqualTo("app00");
        assertThat(text(first, "EventDetail/TypeId")).isEqualTo("assign");
        final XmlElement plain = all.get(3);
        assertThat(text(plain, "EventDetail/Description")).isEqualTo("Heartbeat ok, 3 ms since last check");
        assertThat(text(plain, "EventSource/Device/HostName")).isEqualTo("relay");
        assertThat(find(plain, "EventSource/User")).isNull();
        assertThat(text(all.get(9), "EventDetail/Description")).isEqualTo("Heartbeat ok, 9 ms since last check");
    }

    @Test
    void aFieldWhollyOfSyslogLinesIsReadAsBefore() {
        // Every value a syslog line: each line's header and pairs are read as they always were.
        final List<XmlElement> all = heldSyslogLineEvents(0);

        assertThat(all).hasSize(12);
        for (int i = 0; i < 12; i++) {
            final XmlElement event = all.get(i);
            assertThat(text(event, "EventSource/User/Id")).isEqualTo(List.of("alice", "bob").get(i % 2));
            assertThat(text(event, "EventSource/Device/HostName")).isEqualTo("app0" + (i % 3));
            assertThat(text(event, "EventDetail/TypeId")).isEqualTo(List.of("assign", "close").get(i % 2));
            final Map<String, String> values = new LinkedHashMap<>();
            event.iterElements(EVT, "Data").forEach(d -> values.put(d.get("Name"), d.get("Value")));
            assertThat(values).containsEntry("case", "C-" + i).doesNotContainKey("CaseAudit");
        }
    }

    // The events the XSLT drafted from twelve JSON records writes, each record's message JSON whose msg is a syslog
    // line with pairs, but for one in every given (at the fourth) that is plain text (none if 0).
    private List<XmlElement> heldSyslogLineEvents(final int every) {
        final List<String> msgs = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            msgs.add(every > 0 && i % every == 3
                    ? "Heartbeat ok, " + i + " ms since last check"
                    : "<13>Dec  8 10:00:0" + i % 10 + " app0" + (i % 3) + " CaseAudit: user="
                      + List.of("alice", "bob").get(i % 2) + " case=C-" + i + " action="
                      + List.of("assign", "close").get(i % 2));
        }
        final StringBuilder lines = new StringBuilder();
        final StringBuilder xml = new StringBuilder("<map xmlns=\"http://www.w3.org/2013/XSL/json\">");
        for (final String msg : msgs) {
            final String message = "{\"level\": \"INFO\", \"msg\": \"" + msg + "\"}";
            lines.append("{\"host\": \"relay\", \"message\": \"").append(message.replace("\"", "\\\""))
                    .append("\"}\n");
            xml.append("<map><string key=\"host\">relay</string><string key=\"message\">")
                    .append(message.replace("<", "&lt;")).append("</string></map>");
        }
        xml.append("</map>");
        final Map<String, Object> mapping = decided(DraftMapping.draft(Map.of("held.jsonl", lines.toString()),
                "Case audit", "Cases", "Prod", null, null, null));
        mapping.put("unmatched", "skip");
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(mapping), SCHEMA,
                "4.1.0");
        assertThat(result.problems()).as(String.valueOf(mapping)).isEmpty();
        return children(transform(result.xslt(), xml.toString()), "Event");
    }
}
