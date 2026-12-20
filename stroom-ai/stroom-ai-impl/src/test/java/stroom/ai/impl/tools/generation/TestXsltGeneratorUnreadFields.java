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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The fields of a record no rule reads, logged by the generated XSLT (decided by the user 2026-12-15: every field
/// left out of the Events is flagged): a record's own fields read by their own names, not by a name a nested read
/// shares; the keys of held JSON; a Data Splitter record's nested data, and data holding only data.
class TestXsltGeneratorUnreadFields extends XsltRuns {

    private static final String JSON_HEAD = "<array xmlns=\"http://www.w3.org/2013/XSL/json\"><map>"
                                            + "<string key=\"time\">2026-09-28T10:00:00.000Z</string>"
                                            + "<string key=\"host\">h</string>";
    private static final String JSON_TAIL = "</map></array>";
    private static final String DATA_HEAD = "<records xmlns=\"records:2\"><record>"
                                            + "<data name=\"time\" value=\"2026-09-28T10:00:00.000Z\"/>"
                                            + "<data name=\"action\" value=\"x\"/>";
    private static final String DATA_TAIL = "</record></records>";
    private static final String HELD_XML = "&lt;msg&gt;&lt;sender&gt;a@example.org&lt;/sender&gt;&lt;/msg&gt;";

    @Test
    void aRecordsOwnFieldIsUnreadThoughANestedReadSharesItsName() {
        // Probe of 2026-12-15: Role and NewFlag at the top were taken as read as Actor.Role was, every key name any
        // template read counting as the record's own.
        final List<String> logged = run(jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "uid", "field": "Actor.Id"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "Role", "field": "Actor.Role"}"""))),
                JSON_HEAD + "<string key=\"Operation\">Set</string><map key=\"Actor\"><string key=\"Id\">u1</string>"
                + "<string key=\"Role\">admin</string><string key=\"NewFlag\">x</string></map>"
                + "<map key=\"Extra\"><number key=\"A\">1</number></map>"
                + "<string key=\"Role\">top-level-role</string><string key=\"NewFlag\">top</string>"
                + JSON_TAIL);

        assertThat(logged).containsExactlyInAnyOrder("Extra", "Role", "NewFlag", "Actor.NewFlag");
    }

    @Test
    void aRecordsOwnFieldIsUnreadThoughAKeyOfHeldJsonSharesItsName() {
        // A key of the JSON Payload holds read (Payload.user) reads no user of the record's own.
        final List<String> logged = run(jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "uid", "field": "Payload.user"}""")),
                        "json_fields", List.of("Payload")),
                JSON_HEAD + "<string key=\"Operation\">Set</string>"
                + "<string key=\"Payload\">{\"user\":\"u1\"}</string><string key=\"user\">top</string>"
                + JSON_TAIL);

        assertThat(logged).containsExactly("user");
    }

    @Test
    void aDataSplitterRecordsOwnFieldIsUnreadThoughANestedReadSharesItsName() {
        // Probe of 2026-12-15: pid at the top was taken as read as SYSCALL/pid was.
        final List<String> logged = run(dataMapping(), DATA_HEAD
                + "<data name=\"SYSCALL\" value=\"hdr\"><data name=\"exe\" value=\"/bin/sh\"/>"
                + "<data name=\"pid\" value=\"42\"/></data>"
                + "<data name=\"pid\" value=\"top-pid\"/>" + DATA_TAIL);

        assertThat(logged).containsExactly("pid");
    }

    @Test
    void fieldsEveryRuleReadsAreNotLogged() {
        assertThat(run(jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "uid", "field": "Actor.Id"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "Role", "field": "Role"}"""))),
                JSON_HEAD + "<string key=\"Operation\">Set</string><map key=\"Actor\"><string key=\"Id\">u1</string>"
                + "</map><string key=\"Role\">r</string>" + JSON_TAIL)).isEmpty();
        assertThat(run(dataMapping(), DATA_HEAD
                + "<data name=\"SYSCALL\" value=\"hdr\"><data name=\"exe\" value=\"/bin/sh\"/>"
                + "<data name=\"pid\" value=\"42\"/></data>" + DATA_TAIL)).isEmpty();
    }

    @Test
    void keysOfHeldJsonNoRuleReadsAreLoggedByTheirPaths() {
        // Probe of 2026-12-15: the keys of the JSON Payload holds that no rule read were never logged.
        final List<String> logged = run(heldPayloadMapping("Payload.user", "Payload"),
                JSON_HEAD + "<string key=\"Operation\">Set</string>"
                + "<string key=\"Payload\">{\"user\":\"u1\",\"unreadHeld\":\"x\",\"obj\":{\"a\":1},"
                + "\"list\":[{\"b\":2}],\"empty\":\"\"}</string>"
                + JSON_TAIL);

        assertThat(logged).containsExactlyInAnyOrder("Payload.unreadHeld", "Payload.obj.a", "Payload.list.b");
    }

    @Test
    void heldJsonInAnObjectIsReadInPartNotLoggedWhole() {
        // Probe of 2026-12-15: event.Payload, read in part (event.Payload.user), was logged as no rule's.
        final List<String> logged = run(jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "uid",
                                 "field": "event.Payload.user"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "k", "field": "event.Kind"}""")),
                        "json_fields", List.of("event.Payload")),
                JSON_HEAD + "<string key=\"Operation\">Set</string><map key=\"event\"><string key=\"Kind\">k</string>"
                + "<string key=\"Payload\">{\"user\":\"u1\",\"unreadHeld\":\"x\"}</string>"
                + "<string key=\"Sibling\">s</string></map>"
                + JSON_TAIL);

        assertThat(logged).containsExactlyInAnyOrder("event.Payload.unreadHeld", "event.Sibling");
    }

    @Test
    void keysOfJsonAnXpathReadsWithJsonToXmlAreCheckedToo() {
        final List<String> logged = run(jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "uid",
                                 "xpath": "json-to-xml(*[@key='message'])/*/*[@key='user']"}"""))),
                JSON_HEAD + "<string key=\"Operation\">Set</string>"
                + "<string key=\"message\">{\"user\":\"u1\",\"extra\":\"x\"}</string>"
                + JSON_TAIL);

        assertThat(logged).containsExactly("message.extra");
    }

    @Test
    void aKeyReadInPartThatHoldsNoJsonIsLoggedWhole() {
        // Payload.user read, but Payload holds plain text: nothing reads it.
        assertThat(run(heldPayloadMapping("Payload.user", "Payload"), JSON_HEAD
                + "<string key=\"Operation\">Set</string><string key=\"Payload\">not json</string>" + JSON_TAIL))
                .containsExactly("Payload");
    }

    @Test
    void aKeyOfHeldJsonIsLoggedOnceAStream() {
        final String record = "<map><string key=\"time\">2026-09-28T10:00:00.000Z</string>"
                              + "<string key=\"host\">h</string><string key=\"Operation\">Set</string>"
                              + "<string key=\"Payload\">{\"user\":\"u1\",\"unreadHeld\":\"%s\"%s}</string></map>";
        final List<String> logged = run(heldPayloadMapping("Payload.user", "Payload"),
                "<array xmlns=\"http://www.w3.org/2013/XSL/json\">" + record.formatted("x", "")
                + record.formatted("y", ",\"later\":\"z\"") + "</array>");

        assertThat(logged).containsExactly("Payload.unreadHeld", "Payload.later");
    }

    @Test
    void heldJsonEveryKeyOfWhichIsReadLogsNothing() {
        assertThat(run(heldPayloadMapping("Payload.user", "Payload"), JSON_HEAD
                + "<string key=\"Operation\">Set</string><string key=\"Payload\">{\"user\":\"u1\"}</string>"
                + JSON_TAIL)).isEmpty();
        // Read whole: none of its keys is checked.
        assertThat(run(heldPayloadMapping("Payload", "Payload"), JSON_HEAD
                + "<string key=\"Operation\">Set</string><string key=\"Payload\">{\"user\":\"u1\",\"x\":1}</string>"
                + JSON_TAIL)).isEmpty();
        // Ignored, the same.
        assertThat(run(jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "uid", "field": "Payload.user"}""")),
                        "json_fields", List.of("Payload"), "ignored_fields", List.of("Payload.x")), JSON_HEAD
                + "<string key=\"Operation\">Set</string><string key=\"Payload\">{\"user\":\"u1\",\"x\":1}</string>"
                + JSON_TAIL)).isEmpty();
    }

    @Test
    void nestedDataNoRuleReadsIsLoggedByItsPath() {
        // Probe of 2026-12-15: with SYSCALL/exe and SYSCALL/pid read, SYSCALL/uid was never logged.
        final List<String> logged = run(dataMapping(), DATA_HEAD
                + "<data name=\"SYSCALL\" value=\"hdr\"><data name=\"exe\" value=\"/bin/sh\"/>"
                + "<data name=\"pid\" value=\"42\"/><data name=\"uid\" value=\"0\"/>"
                + "<data name=\"blank\" value=\" \"/></data>" + DATA_TAIL);

        assertThat(logged).containsExactly("SYSCALL/uid");
    }

    @Test
    void dataHoldingOnlyDataIsLoggedWhenNoRuleReadsIt() {
        // Probe of 2026-12-15: grp, with no value of its own, was never logged, its data with it.
        final List<String> logged = run(dataMapping(), DATA_HEAD
                + "<data name=\"SYSCALL\"><data name=\"exe\" value=\"/bin/sh\"/>"
                + "<data name=\"pid\" value=\"42\"/><data name=\"sub\"><data name=\"x\" value=\"1\"/></data>"
                + "<data name=\"mid\" value=\"m\"><data name=\"y\" value=\"2\"/></data></data>"
                + "<data name=\"grp\"><data name=\"inner\" value=\"i\"/></data>"
                + "<data name=\"grp2\" value=\"g\"><data name=\"inner2\" value=\"i2\"/></data>"
                + "<data name=\"empty\"><data name=\"none\" value=\"\"/></data>" + DATA_TAIL);

        assertThat(logged).containsExactlyInAnyOrder("grp", "grp2", "SYSCALL/sub/x", "SYSCALL/mid",
                "SYSCALL/mid/y");
    }

    @Test
    void aDataNameASlashedNameStartsWithIsLoggedWhenItHoldsNoData() {
        // src/ip is a CSV heading's one name; src, a column of its own, is read by no rule.
        final List<String> logged = run(mapping(with("common", BASE.subList(0, 5), "events", List.of(unknown(List.of(
                entry("""
                        {"path": "EventDetail/TypeId", "field": "action"}"""),
                entry("""
                        {"path": "EventDetail/Unknown/Data", "data_name": "ip", "field": "src/ip"}""")))))),
                DATA_HEAD + "<data name=\"src/ip\" value=\"192.0.2.1\"/><data name=\"src\" value=\"s\"/>"
                + DATA_TAIL);

        assertThat(logged).containsExactly("src");
    }

    @Test
    void keysOfJsonADataSplitterFieldHoldsAreChecked() {
        final List<String> logged = run(mapping(with("common", BASE.subList(0, 5), "json_fields", List.of("json"),
                        "events", List.of(unknown(List.of(
                                entry("""
                                        {"path": "EventDetail/TypeId", "field": "action"}"""),
                                entry("""
                                        {"path": "EventDetail/Unknown/Data", "data_name": "user",
                                         "field": "json.user"}""")))))),
                DATA_HEAD + "<data name=\"json\" value=\"{&quot;user&quot;:&quot;u&quot;,&quot;extra&quot;:1}\"/>"
                + DATA_TAIL);

        assertThat(logged).containsExactly("json.extra");
    }

    @Test
    void xmlADataSplitterFieldHoldsReadByItsNodesIsNotLogged() {
        // External report of 2026-12-20: a CSV column held as XML (xml_fields), read through its nodes
        // (payload/msg/sender), was logged as read by no rule, so a correct parse got an Error stream.
        final String payload = "&lt;msg&gt;&lt;sender&gt;alice@example.org&lt;/sender&gt;"
                               + "&lt;subj&gt;Status&lt;/subj&gt;&lt;/msg&gt;";
        assertThat(run(heldXmlDataMapping(), DATA_HEAD + "<data name=\"payload\" value=\"" + payload + "\"/>"
                + DATA_TAIL)).isEmpty();
    }

    @Test
    void xmlADataSplitterFieldHoldsIsLoggedWhenNoRuleReadsBelowIt() {
        // Declared in xml_fields but read by no rule: the column itself is logged.
        final List<String> logged = run(mapping(with("common", BASE.subList(0, 5), "xml_fields", List.of("payload"),
                        "events", List.of(unknown(List.of(
                                entry("""
                                        {"path": "EventDetail/TypeId", "field": "action"}"""),
                                entry("""
                                        {"path": "EventDetail/Unknown/Data", "data_name": "a",
                                         "field": "action"}""")))))),
                DATA_HEAD + "<data name=\"payload\" value=\"&lt;msg&gt;&lt;subj&gt;s&lt;/subj&gt;&lt;/msg&gt;\"/>"
                + DATA_TAIL);

        assertThat(logged).containsExactly("payload");
    }

    @Test
    void xmlADataSplitterFieldHoldsThatIsNotXmlIsLoggedWhole() {
        // Decided by the user 2026-12-20: as held JSON that isn't JSON is, nothing can read it.
        assertThat(run(heldXmlDataMapping(), DATA_HEAD + "<data name=\"payload\" value=\"not xml\"/>" + DATA_TAIL))
                .containsExactly("payload");
    }

    @Test
    void xmlNestedDataHoldsReadByItsNodesIsNotLogged() {
        assertThat(run(mapping(with("common", BASE.subList(0, 5), "xml_fields", List.of("grp/payload"),
                        "events", List.of(unknown(List.of(
                                entry("""
                                        {"path": "EventDetail/TypeId", "field": "action"}"""),
                                entry("""
                                        {"path": "EventDetail/Unknown/Data", "data_name": "from",
                                         "field": "grp/payload/msg/sender"}"""),
                                entry("""
                                        {"path": "EventDetail/Unknown/Data", "data_name": "other",
                                         "field": "grp/other"}""")))))),
                DATA_HEAD + "<data name=\"grp\"><data name=\"payload\" value=\"" + HELD_XML + "\"/>"
                + "<data name=\"other\" value=\"o\"/></data>" + DATA_TAIL)).isEmpty();
    }

    @Test
    void xmlAJsonRecordsFieldHoldsIsLoggedOnlyWhenItIsNotXml() {
        final TranslationMapping mapping = jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "from",
                                 "field": "Payload/msg/sender"}""")),
                "xml_fields", List.of("Payload"));

        assertThat(run(mapping, JSON_HEAD + "<string key=\"Operation\">Set</string>"
                + "<string key=\"Payload\">" + HELD_XML + "</string>" + JSON_TAIL)).isEmpty();
        assertThat(run(mapping, JSON_HEAD + "<string key=\"Operation\">Set</string>"
                + "<string key=\"Payload\">not xml</string>" + JSON_TAIL)).containsExactly("Payload");
    }

    @Test
    void xmlAKeyOfHeldJsonHoldsReadByItsNodesIsNotLogged() {
        // Probe of 2026-12-20: Payload.xml, read as Payload.xml/msg/sender, was logged as read by no rule.
        final TranslationMapping mapping = jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "uid", "field": "Payload.user"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "from",
                                 "field": "Payload.xml/msg/sender"}""")),
                "json_fields", List.of("Payload"), "xml_fields", List.of("Payload.xml"));
        final String payload = "{\"user\":\"u1\",\"xml\":\"&lt;msg&gt;&lt;sender&gt;a&lt;/sender&gt;&lt;/msg&gt;\""
                               + ",\"extra\":\"x\"}";

        assertThat(run(mapping, JSON_HEAD + "<string key=\"Operation\">Set</string><string key=\"Payload\">"
                + payload + "</string>" + JSON_TAIL)).containsExactly("Payload.extra");
    }

    @Test
    void xmlAKeyOfJsonADataSplitterFieldHoldsReadByItsNodesIsNotLogged() {
        // Probe of 2026-12-20: json.payload, read as json.payload/msg/sender, was logged as read by no rule.
        final List<String> logged = run(mapping(with("common", BASE.subList(0, 5), "json_fields", List.of("json"),
                        "xml_fields", List.of("json.payload"),
                        "events", List.of(unknown(List.of(
                                entry("""
                                        {"path": "EventDetail/TypeId", "field": "action"}"""),
                                entry("""
                                        {"path": "EventDetail/Unknown/Data", "data_name": "user",
                                         "field": "json.user"}"""),
                                entry("""
                                        {"path": "EventDetail/Unknown/Data", "data_name": "from",
                                         "field": "json.payload/msg/sender"}""")))))),
                DATA_HEAD + "<data name=\"json\" value=\"{&quot;user&quot;:&quot;u&quot;,&quot;payload&quot;:"
                + "&quot;&lt;msg&gt;&lt;sender&gt;a&lt;/sender&gt;&lt;/msg&gt;&quot;}\"/>" + DATA_TAIL);

        assertThat(logged).isEmpty();
    }

    @Test
    void nothingIsLoggedWithLogUnmappedFieldsOff() {
        assertThat(run(jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "uid", "field": "Payload.user"}""")),
                        "json_fields", List.of("Payload"), "log_unmapped_fields", false), JSON_HEAD
                + "<string key=\"Operation\">Set</string><string key=\"Payload\">{\"user\":\"u1\",\"x\":1}</string>"
                + "<string key=\"Other\">o</string>" + JSON_TAIL)).isEmpty();
    }

    // Reads Operation and the field, Payload holding JSON.
    private static TranslationMapping heldPayloadMapping(final String field, final String held) {
        return jsonMapping(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "Operation"}"""),
                        entry("{\"path\": \"EventDetail/Unknown/Data\", \"data_name\": \"uid\", \"field\": \""
                              + field + "\"}")),
                "json_fields", List.of(held));
    }

    // The records, translated by the mapping: the fields logged as unread, by name.
    private static List<String> run(final TranslationMapping mapping, final String xml) {
        final XsltGenerator.Generated result = XsltGenerator.generate(mapping, SCHEMA, "4.1.0");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();
        final List<String> logged = new ArrayList<>();
        final XmlElement events = transform(result.xslt(), xml, Map.of(), logged);
        assertThat(children(events, "Event")).isNotEmpty();
        return logged.stream()
                .filter(line -> line.contains(XsltGenerator.UNREAD_FIELD))
                .map(line -> line.substring(line.indexOf(XsltGenerator.UNREAD_FIELD)
                                            + XsltGenerator.UNREAD_FIELD.length(),
                        line.indexOf(XsltGenerator.UNREAD_FIELD_END)))
                .toList();
    }

    private static TranslationMapping jsonMapping(final List<Map<String, Object>> fields, final Object... extra) {
        final List<Object> overrides = new ArrayList<>(List.of("input", "json", "common",
                plus(BASE.subList(0, 4), entry("""
                        {"path": "EventSource/Device/HostName", "field": "host"}""")),
                "events", List.of(unknown(fields))));
        overrides.addAll(List.of(extra));
        return mapping(with(overrides.toArray()));
    }

    // Reads action, and payload's sender and subj, payload holding XML.
    private static TranslationMapping heldXmlDataMapping() {
        return mapping(with("common", BASE.subList(0, 5), "xml_fields", List.of("payload"),
                "events", List.of(unknown(List.of(
                        entry("""
                                {"path": "EventDetail/TypeId", "field": "action"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "from",
                                 "field": "payload/msg/sender"}"""),
                        entry("""
                                {"path": "EventDetail/Unknown/Data", "data_name": "subject",
                                 "field": "payload/msg/subj"}"""))))));
    }

    // Reads action, SYSCALL/exe and SYSCALL/pid.
    private static TranslationMapping dataMapping() {
        return mapping(with("common", BASE.subList(0, 5), "events", List.of(unknown(List.of(
                entry("""
                        {"path": "EventDetail/TypeId", "field": "action"}"""),
                entry("""
                        {"path": "EventDetail/Unknown/Data", "data_name": "exe", "field": "SYSCALL/exe"}"""),
                entry("""
                        {"path": "EventDetail/Unknown/Data", "data_name": "pid", "field": "SYSCALL/pid"}"""))))));
    }

    private static Map<String, Object> unknown(final List<?> fields) {
        final Map<String, Object> rule = rule("r", List.of(), fields);
        rule.put("allow_unknown", "test");
        return rule;
    }

    private static Map<String, Object> entry(final String text) {
        return json(text);
    }
}
