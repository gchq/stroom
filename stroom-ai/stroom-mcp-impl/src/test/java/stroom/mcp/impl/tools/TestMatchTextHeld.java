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

import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.draft.CheckedRecords;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The codes a confirmed event type's records are recognised by within a longer text, held by no event of them: a
/// vendor header (`default SSLVPN LOGIN 58735 0`) a splitter leaves unread in `body`, every rule testing it.
class TestMatchTextHeld {

    private static final List<Object> RECORDS = List.of(
            record("default SSLVPN LOGIN 58735 0 : Context alice@corp - SessionId: 12 - User alice "
                   + "- Client_ip 10.0.0.1"),
            record("default SSLVPN LOGIN 58736 0 : Context bob@corp - SessionId: 13 - User bob "
                   + "- Client_ip 10.0.0.2"),
            record("default SSLVPN TCPCONNSTAT 58737 0 : Context bob@corp - SessionId: 13 - User bob "
                   + "- Client_ip 10.0.0.2"),
            record("default AAA LOGIN_FAILED 58738 0 : User carol - Client_ip 10.0.0.3"));

    private static final String PAIRS = """
            "pairs": [{"field": "body", "style": "dashed", "keys": ["Context", "SessionId", "User", "Client_ip"]}]""";

    // As the 142a draft read them: the header in body, never split out, every rule testing it.
    private static final String RULES = """
            [{"name": "logon", "when": [{"field": "body", "contains": "SSLVPN LOGIN"}],
              "fields": [{"path": "EventDetail/TypeId", "value": "Create-SSLVPNSession"},
                         {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                         {"path": "EventDetail/Authenticate/User/Id", "field": "User"}]%s},
             {"name": "tcp", "when": [{"field": "body", "contains": "SSLVPN TCPCONNSTAT"}],
              "fields": [{"path": "EventDetail/TypeId", "value": "Permit-TCP"},
                         {"path": "EventDetail/Network/Permit/Source/Device/IPAddress", "field": "Client_ip"}]%s},
             {"name": "failed", "when": [{"field": "body", "matches": "AAA\\\\s+LOGIN_FAILED"}],
              "fields": [{"path": "EventDetail/TypeId", "value": "Logon-Failed"},
                         {"path": "EventDetail/Authenticate/Action", "value": "Logon"}]%s},
             {"name": "uncatalogued", "catch_all": true,
              "fields": [{"path": "EventDetail/TypeId", "value": "Unknown"}]}]""";

    private static final String CATALOGUE = """
            {"event_types": [
              {"type_id": "Create-SSLVPNSession", "event_detail": "Authenticate", "action": "Logon",
               "status": "confirmed", "recognised_by": [{"when": [{"field": "body", "contains": "SSLVPN LOGIN"}]}]},
              {"type_id": "Permit-TCP", "event_detail": "Network/Permit", "status": "confirmed",
               "recognised_by": [{"when": [{"field": "body", "contains": "SSLVPN TCPCONNSTAT"}]}]},
              {"type_id": "Logon-Failed", "event_detail": "Authenticate", "action": "Logon", "status": "confirmed",
               "recognised_by": [{"when": [{"field": "body", "matches": "AAA\\\\s+LOGIN_FAILED"}]}]}],
             "catch_all": {"status": "confirmed"}}""";

    // The header's module and event split out of body.
    private static final String HEADER = """
            "extract": [{"field": "body", "regex": "^default (\\\\S+) (\\\\S+) ", "names": ["module", "event"]}]""";

    @Test
    void theHeadersCodesNoEventHoldsAreAProblemNamingTheRuleCodesAndField() {
        final List<String> problems = MatchTextHeld.problems(checked(mapping("", "", "", "")), catalogue(CATALOGUE),
                null);

        assertThat(problems).containsExactly(
                "[logon] the catalogue recognises its records by 'SSLVPN', 'LOGIN' in 'body', which no event of "
                + "them holds: read that part of 'body' into a field of its own (e.g. an extract splitting its "
                + "header) and write it as Data",
                "[tcp] the catalogue recognises its records by 'SSLVPN', 'TCPCONNSTAT' in 'body', which no event of "
                + "them holds: read that part of 'body' into a field of its own (e.g. an extract splitting its "
                + "header) and write it as Data",
                "[failed] the catalogue recognises its records by 'AAA', 'LOGIN_FAILED' in 'body', which no event of "
                + "them holds: read that part of 'body' into a field of its own (e.g. an extract splitting its "
                + "header) and write it as Data");
    }

    @Test
    void theHeaderSplitAndKeptAsDataHoldsEveryCode() {
        final String data = ", \"data\": [\"module\", \"event\"]";

        assertThat(MatchTextHeld.problems(checked(mapping(HEADER, data, data, data)), catalogue(CATALOGUE), null))
                .isEmpty();
    }

    @Test
    void onlyTheCodesNoEventHoldsAreNamed() {
        final String event = ", \"data\": [\"event\"]";

        assertThat(MatchTextHeld.problems(checked(mapping(HEADER, event, event, event)), catalogue(CATALOGUE), null))
                .containsExactly(
                        "[logon] the catalogue recognises its records by 'SSLVPN' in 'body', which no event of them "
                        + "holds: read that part of 'body' into a field of its own (e.g. an extract splitting its "
                        + "header) and write it as Data",
                        "[tcp] the catalogue recognises its records by 'SSLVPN' in 'body', which no event of them "
                        + "holds: read that part of 'body' into a field of its own (e.g. an extract splitting its "
                        + "header) and write it as Data",
                        "[failed] the catalogue recognises its records by 'AAA' in 'body', which no event of them "
                        + "holds: read that part of 'body' into a field of its own (e.g. an extract splitting its "
                        + "header) and write it as Data");
    }

    @Test
    void theTextWrittenWholeHoldsItsCodes() {
        assertThat(MatchTextHeld.problems(checked(TranslationMapping.fromJson(JsonUtil.readValue("""
                {"input": "json", %s, "common": [{"path": "EventDetail/Description", "field": "body"}],
                 "events": %s}""".formatted(PAIRS, RULES.formatted("", "", "")), Map.class))),
                catalogue(CATALOGUE), null)).isEmpty();
    }

    @Test
    void aFixedValueNamingTheCodeAsAWordHoldsIt() {
        // The TypeId Logon-SSLVPN says SSLVPN, searchable; Create-SSLVPNSession does not.
        final String typeId = "\"value\": \"Create-SSLVPNSession\"}";

        assertThat(MatchTextHeld.problems(checked(TranslationMapping.fromJson(JsonUtil.readValue("""
                {"input": "json", %s, "events": %s}""".formatted(PAIRS, RULES.replace(typeId,
                "\"value\": \"Logon-SSLVPN\"}").formatted("", "", "")), Map.class))), catalogue(CATALOGUE),
                null)).first().asString().startsWith("[logon] the catalogue recognises its records by 'LOGIN' in");
    }

    @Test
    void proseACatalogueMatchesByIsNotAskedFor() {
        final List<Object> records = List.of(Map.of("message", "Accepted password for alice from 10.0.0.1"));
        final TranslationMapping mapping = TranslationMapping.fromJson(JsonUtil.readValue("""
                {"input": "json",
                 "extract": [{"field": "message", "regex": "for (\\\\S+) from", "names": ["user"]}],
                 "events": [{"name": "logon", "when": [{"field": "message", "contains": "Accepted password"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "user"}]}]}""",
                Map.class));
        final Catalogue catalogue = catalogue("""
                {"event_types": [{"type_id": "Logon", "event_detail": "Authenticate", "action": "Logon",
                  "status": "confirmed",
                  "recognised_by": [{"when": [{"field": "message", "contains": "Accepted password"}]}]}]}""");

        assertThat(MatchTextHeld.problems(CheckedRecords.of(mapping, records), catalogue, null)).isEmpty();
    }

    @Test
    void equalsTestsNotTestsUnconfirmedTypesAndTheCatchAllAreLeftOut() {
        final TranslationMapping mapping = mapping("", "", "", "");
        // An equals test of a field of its own is VendorCodeKept's.
        assertThat(MatchTextHeld.problems(checked(mapping), catalogue("""
                {"event_types": [{"type_id": "Create-SSLVPNSession", "event_detail": "Authenticate", "action": "Logon",
                  "status": "confirmed", "recognised_by": [{"when": [{"field": "body",
                  "equals": "default SSLVPN LOGIN 58735 0 : Context alice@corp - SessionId: 12 - User alice - \
                Client_ip 10.0.0.1"}]}]}]}"""), null)).isEmpty();
        assertThat(MatchTextHeld.problems(checked(mapping), catalogue("""
                {"event_types": [{"type_id": "Create-SSLVPNSession", "event_detail": "Authenticate", "action": "Logon",
                  "status": "proposed",
                  "recognised_by": [{"when": [{"field": "body", "contains": "SSLVPN LOGIN"}]}]}]}"""), null))
                .isEmpty();
        // The AAA records go to the catch-all here: not this check's.
        assertThat(MatchTextHeld.problems(checked(TranslationMapping.fromJson(JsonUtil.readValue("""
                {"input": "json", %s, "events": [{"name": "uncatalogued", "catch_all": true,
                  "fields": [{"path": "EventDetail/TypeId", "value": "Unknown"}]}]}""".formatted(PAIRS),
                Map.class))), catalogue(CATALOGUE), null)).isEmpty();
    }

    @Test
    void theSampleCheckRefusesTheMappingForThem() {
        final String sample = RECORDS.stream().map(ToolJson::dumps)
                .reduce("", (all, line) -> all + line + "\n");
        final String time = """
                "common": [{"path": "EventTime/TimeCreated", "value": "2026-10-01T00:00:00.000Z"}]""";

        final Map<String, Object> refused = MappingSampleCheck.check(TranslationMapping.fromJson(JsonUtil.readValue("""
                {"input": "json", "json_layout": "lines", %s, %s, "events": %s}""".formatted(PAIRS, time,
                RULES.formatted("", "", "")), Map.class)), List.of(sample), null, TranslationWorld.SCHEMA, false,
                Clock.systemUTC(), catalogue(CATALOGUE), null);
        final String data = ", \"data\": [\"module\", \"event\"]";
        final Map<String, Object> passed = MappingSampleCheck.check(TranslationMapping.fromJson(JsonUtil.readValue("""
                {"input": "json", "json_layout": "lines", %s, %s, %s, "events": %s}""".formatted(PAIRS, HEADER, time,
                RULES.formatted(data, data, data)), Map.class)), List.of(sample), null, TranslationWorld.SCHEMA,
                false, Clock.systemUTC(), catalogue(CATALOGUE), null);

        assertThat(problems(refused)).anySatisfy(problem -> assertThat(problem)
                .startsWith("[logon] the catalogue recognises its records by 'SSLVPN', 'LOGIN' in 'body'"));
        assertThat(problems(passed)).noneSatisfy(problem -> assertThat(problem)
                .contains("the catalogue recognises its records by"));
    }

    @Test
    void codesAreTheTestedTextsCodeLikeWords() {
        assertThat(MatchTextHeld.codes("SSLVPN LOGIN")).containsExactly("SSLVPN", "LOGIN");
        assertThat(MatchTextHeld.codes("[LOGIN]")).containsExactly("LOGIN");
        assertThat(MatchTextHeld.codes("AAA\\s+LOGIN_FAILED")).containsExactly("AAA", "LOGIN_FAILED");
        assertThat(MatchTextHeld.codes("EventID 4625")).containsExactly("4625");
        assertThat(MatchTextHeld.codes("Accepted password")).isEmpty();
        assertThat(MatchTextHeld.codes("SSLVPN Message")).containsExactly("SSLVPN");
        assertThat(MatchTextHeld.codes("ID \\d{1,3} ok")).isEmpty();
        assertThat(MatchTextHeld.codes(null)).isEmpty();
    }

    private static TranslationMapping mapping(final String extract,
                                              final String logon,
                                              final String tcp,
                                              final String failed) {
        return TranslationMapping.fromJson(JsonUtil.readValue("""
                {"input": "json", %s%s, "events": %s}""".formatted(PAIRS, extract.isEmpty()
                ? ""
                : ", " + extract, RULES.formatted(logon, tcp, failed)), Map.class));
    }

    private static CheckedRecords checked(final TranslationMapping mapping) {
        return CheckedRecords.of(mapping, RECORDS);
    }

    private static Catalogue catalogue(final String json) {
        return Catalogue.fromJson(JsonUtil.readValue(json, Map.class));
    }

    @SuppressWarnings("unchecked")
    private static List<String> problems(final Map<String, Object> checked) {
        return (List<String>) checked.get("problems");
    }

    private static Map<String, Object> record(final String body) {
        return Map.of("body", body);
    }
}
