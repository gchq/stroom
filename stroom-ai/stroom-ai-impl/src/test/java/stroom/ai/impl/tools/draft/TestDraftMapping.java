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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.GoldenFiles;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.NulDelimitedFixtures;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.DataNameJoin;
import stroom.ai.impl.tools.generation.DataNames;
import stroom.ai.impl.tools.generation.Extraction;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.KeyValuePairs;
import stroom.ai.impl.tools.generation.MappingCompaction;
import stroom.ai.impl.tools.generation.Pairs;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.sample.SplitterDryRun;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/// A starting mapping drafted from the sample.
class TestDraftMapping extends DraftFixtures {

    /// A firewall's JSON lines: a TRAFFIC record and a LOGIN.
    static final String FW_JSON = """
            {"timestamp":"2026-10-01T09:00:12+10:00","device":"FW-EDGE-01","event_type":"TRAFFIC","severity":"INFO",\
            "src_ip":"192.0.2.10","src_port":54321,"dst_ip":"198.51.100.20","dst_port":443,"protocol":"TCP",\
            "action":"ALLOW","rule_id":1001,"bytes_sent":1520,"bytes_received":8450,"username":"",\
            "message":"Outbound HTTPS connection allowed"}
            {"timestamp":"2026-10-01T09:01:00+10:00","device":"FW-EDGE-01","event_type":"LOGIN","severity":"INFO",\
            "src_ip":"192.0.2.11","src_port":1,"dst_ip":"198.51.100.1","dst_port":22,"protocol":"TCP",\
            "action":"ALLOW","rule_id":7,"bytes_sent":0,"bytes_received":0,"username":"alice",\
            "message":"Admin login"}
            """;
    // Audit records whose 'event' wraps 'properties', which holds most of its fields: a chain of two.
    private static final String CHAINED_AUDIT = """
            {"Time":"2026-12-07T01:00:00Z","Op":"Read","event":{"Workload":"Exchange","Site":"A",\
            "properties":{"ApplicationId":"app1","User":{"Id":"u1"},"Client":"OWA","Result":"Ok","Agent":"x"}}}
            {"Time":"2026-12-07T01:00:01Z","Op":"Write","event":{"Workload":"SharePoint","Site":"B",\
            "properties":{"ApplicationId":"app2","User":{"Id":"u2"},"Client":"Web","Result":"Ok","Agent":"y"}}}
            """;
    /// Audit records (synthetic) whose `event` object wraps each workload's own fields.
    static final String WRAPPED_AUDIT = """
            {"CreationTime":"2026-12-07T01:00:00","Id":"a1","Operation":"MailItemsAccessed","Workload":"Exchange",\
            "UserId":"ann@example.com","event":{"MailboxOwnerUPN":"ann@example.com","LogonType":"0",\
            "Item":{"Attachments":"report.pdf","Subject":"Hello"},"ClientInfoString":"Client=OWA"}}
            {"CreationTime":"2026-12-07T01:05:00","Id":"a2","Operation":"FileAccessed","Workload":"SharePoint",\
            "UserId":"bob@example.com","event":{"SiteUrl":"https://example.com/sites/a","SourceFileName":"a.docx",\
            "ItemType":"File","ListId":"l1"}}
            {"CreationTime":"2026-12-07T01:06:00","Id":"a3","Operation":"MailItemsAccessed","Workload":"Exchange",\
            "UserId":"cat@example.com","event":{"MailboxOwnerUPN":"cat@example.com","LogonType":"1",\
            "Item":{"Attachments":"","Subject":"Re"},"ClientInfoString":"Client=REST"}}
            """;
    /// A firewall's CSV: TRAFFIC, SYSTEM and ADMIN records.
    static final String FIREWALL_CSV = """
            timestamp,device,event_type,severity,src_ip,src_port,dst_ip,dst_port,protocol,action,rule_id,username,\
            message
            2026-10-01T09:00:12+10:00,FW-EDGE-01,TRAFFIC,INFO,192.0.2.10,54321,198.51.100.20,443,TCP,ALLOW,1001,,\
            Outbound HTTPS allowed
            2026-10-01T09:01:05+10:00,FW-EDGE-01,TRAFFIC,WARNING,203.0.113.45,49822,192.0.2.25,22,UDP,DENY,2003,,\
            Inbound SSH blocked
            2026-10-01T09:10:03+10:00,FW-EDGE-01,SYSTEM,INFO,,,,,N/A,START,,,Firewall logging service started
            2026-10-01T09:10:30+10:00,FW-EDGE-01,SYSTEM,INFO,,,,,N/A,CONFIG_SAVED,,,Configuration saved
            2026-10-01T09:11:15+10:00,FW-EDGE-01,ADMIN,INFO,192.0.2.100,,,,HTTPS,LOGIN_SUCCESS,,admin,\
            Administrator logged in
            2026-10-01T09:12:02+10:00,FW-EDGE-01,ADMIN,WARNING,203.0.113.90,,,,HTTPS,LOGIN_FAILED,,admin,\
            Failed administrator login
            2026-10-01T09:16:08+10:00,FW-EDGE-01,ADMIN,INFO,192.0.2.100,,,,HTTPS,LOGOUT,,admin,\
            Administrator logged out
            2026-10-01T09:17:00+10:00,FW-EDGE-01,ADMIN,NOTICE,192.0.2.100,,,,HTTPS,CONFIG_CHANGE,,admin,\
            Policy 12 changed
            """;
    // The drafts the generator's tests start from, a golden file.
    private static final String DRAFTS = "/stroom/ai/impl/tools/generation/drafts.json";
    // The draft reply's firewall sample.
    private static final String REPLY_SAMPLE = """
            timestamp,device,event_type,severity,src_ip,src_port,dst_ip,dst_port,protocol,action,rule_id,bytes_sent,\
            bytes_received,username,message
            2026-10-01T09:00:12+10:00,FW1,TRAFFIC,INFO,192.0.2.10,54321,198.51.100.20,443,TCP,ALLOW,1001,1520,8450,,ok
            2026-10-01T09:01:05+10:00,FW1,TRAFFIC,WARNING,203.0.113.45,49822,192.0.2.25,22,TCP,DENY,2003,0,0,,blocked
            2026-10-01T09:10:00+10:00,FW1,ADMIN,INFO,192.0.2.5,50000,192.0.2.1,443,HTTPS,LOGIN_SUCCESS,0,0,0,admin,in
            2026-10-01T09:20:00+10:00,FW1,SYSTEM,WARNING,,,,,N/A,HIGH_CPU,0,0,0,,CPU over 85 percent
            """;
    // Codes that mean nothing without the vendor's documentation.
    private static final String NOTES_SAMPLE = """
            ts,host,evt,usr,src,res
            2026-10-01T08:00:00Z,dc01,4624,alice,10.0.0.1,0x0
            2026-10-01T08:05:00Z,dc01,4625,bob,10.0.0.2,0xC000006A
            2026-10-01T08:10:00Z,dc01,4634,alice,10.0.0.1,0x0
            2026-10-01T08:12:00Z,dc01,9999,carol,10.0.0.3,0x0
            """;

    @Test
    void aFieldIsPlacedByItsNameOnlyWhereTheBuildsSchemaVersionHasTheElement() {
        final String sample = """
                {"CreationTime":"2026-12-01T10:00:00Z","Operation":"Send","UserId":"alice@example.com",\
                "ClientIP":"10.0.0.1","SessionId":"a1b2c3d4-0001"}
                {"CreationTime":"2026-12-01T10:05:00Z","Operation":"Send","UserId":"bob@example.com",\
                "ClientIP":"10.0.0.2","SessionId":"a1b2c3d4-0002"}
                """;

        // Event-logging 3.5.2 has no EventSource/SessionId: the session id stays Data, and the draft generates.
        final Map<String, Object> older = DraftFixtures.mappingOf(DraftMapping.draft(sample, "Exchange", "Exchange",
                "Test", null, DetailCheck.elementsOf(DraftFixtures.SCHEMA_352), null));
        assertThat(paths(older, "SessionId")).as("%s", older).doesNotContain("EventSource/SessionId")
                .anySatisfy(path -> assertThat(path).endsWith("/Data"));
        assertThat(generate(decided(older), DraftFixtures.SCHEMA_352, "3.5.2").problems())
                .noneSatisfy(problem -> assertThat(problem).contains("SessionId"));

        // 4.1.0 has it.
        final Map<String, Object> newer = DraftFixtures.mappingOf(DraftMapping.draft(sample, "Exchange", "Exchange",
                "Test", null, DetailCheck.elementsOf(DraftFixtures.SCHEMA), null));
        assertThat(paths(newer, "SessionId")).containsExactly("EventSource/SessionId");
    }

    // The paths of a mapping's entries, common and each rule's, that read a field.
    private static List<String> paths(final Map<String, Object> mapping, final String field) {
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        return entries.stream()
                .filter(entry -> field.equals(entry.get("field")))
                .map(entry -> (String) entry.get("path"))
                .distinct()
                .toList();
    }

    @Test
    void aFieldOnlyARecordOrTwoHoldIsWrittenByTheRuleTakingThemHoweverLongTheSample() {
        // A draft from a sample longer than a dry run reads (its records spread over the lines) must still write a rule
        // reading a field only records near the head hold, or processing logs it as read by no rule.
        final Map<String, Object> draft = draft(List.of(rareFieldsSample()), "Mail gateway", "Mail Gateway", "Test");

        assertThat(JsonValues.strings(draft.get("fields_seen"))).contains(RARE_DELIVER_FIELD, RARE_REJECT_FIELD);
        final Map<String, Map<String, Object>> rules = rules(draft);
        assertThat(rules).containsKeys("deliver", "reject");
        assertThat(dataNames(rules.get("deliver"))).contains(RARE_DELIVER_FIELD).doesNotContain(RARE_REJECT_FIELD);
        assertThat(dataNames(rules.get("reject"))).contains(RARE_REJECT_FIELD).doesNotContain(RARE_DELIVER_FIELD);
    }

    // Audit records whose `event` object wraps each workload's own fields would otherwise name their Data
    // event_Item_Attachments. Where the user says it only wraps them (wrapper_fields), its keys' Data are named from
    // below it; unsaid, from the whole path. The records' keys are TitleCase, so a path's keys are concatenated.
    @Test
    void aWrapperTheUserMarksNamesItsKeysDataFromBelowIt() {
        final Map<String, Object> wrapped = wrappedDraft(List.of("event"));

        assertThat(JsonValues.strings(mappingOf(wrapped).get("wrapper_fields"))).containsExactly("event");
        assertThat(mappingOf(wrapped)).containsEntry("data_name_join", "concatenate");
        assertThat(dataNamesByField(mappingOf(wrapped)))
                .containsEntry("event.Item.Attachments", Set.of("ItemAttachments"))
                .containsEntry("event.MailboxOwnerUPN", Set.of("MailboxOwnerUPN"))
                .containsEntry("event.SiteUrl", Set.of("SiteUrl"));
        assertThat(wrapped).doesNotContainKey(DraftMapping.WRAPPER_CANDIDATE);

        final Map<String, Object> unmarked = wrappedDraft(List.of());

        assertThat(mappingOf(unmarked)).doesNotContainKey("wrapper_fields");
        assertThat(dataNamesByField(mappingOf(unmarked)))
                .containsEntry("event.Item.Attachments", Set.of("eventItemAttachments"))
                .containsEntry("event.MailboxOwnerUPN", Set.of("eventMailboxOwnerUPN"));
    }

    // The draft finds an object holding most of the records' fields, for the user to say whether it only wraps them; it
    // never marks one itself.
    @Test
    void anObjectHoldingMostOfTheRecordsFieldsIsACandidateWrapper() {
        assertThat(wrappedDraft(List.of()).get(DraftMapping.WRAPPER_CANDIDATE)).isEqualTo(Map.of(
                "object", "event", "holds", 9, "fields", 14, "chain", List.of("event"), "chain_holds", List.of(9),
                "examples", List.of(
                        Map.of("field", "event.Item.Attachments", "names", List.of("ItemAttachments",
                                "eventItemAttachments"), "below", "ItemAttachments", "whole", "eventItemAttachments"),
                        Map.of("field", "event.MailboxOwnerUPN", "names", List.of("MailboxOwnerUPN",
                                "eventMailboxOwnerUPN"), "below", "MailboxOwnerUPN", "whole",
                                "eventMailboxOwnerUPN"))));
        assertThat(notes(wrappedDraft(List.of()))).noneMatch(note -> note.contains("wrapper_fields"));
        // An object holding a few of many fields isn't.
        assertThat(draft(List.of("""
                {"time":"2026-12-07T01:00:00Z","host":"h1","user":"ann","action":"read","bytes":"10",\
                "geo":{"country":"AU","city":"Canberra"}}
                """), "App")).doesNotContainKey(DraftMapping.WRAPPER_CANDIDATE);
    }

    // Wrappers form a chain, each inside the one before, put to the user as one proposal. 'properties' holds most of
    // the fields in 'event', so it joins; 'User' holds few of those in 'properties', so it doesn't.
    @Test
    void aChainOfWrappersIsFoundEachInsideTheOneBefore() {
        final Map<String, Object> candidate = JsonValues.mapOrEmpty(wrappedDraft(CHAINED_AUDIT, List.of())
                .get(DraftMapping.WRAPPER_CANDIDATE));

        assertThat(candidate).containsEntry("object", "event").containsEntry("fields", 9)
                .containsEntry("chain", List.of("event", "event.properties"))
                .containsEntry("chain_holds", List.of(7, 5));
        // One example nested below the innermost first, so the user sees inner objects keep their names; then one
        // directly in it, and one directly in the outermost. Each named with each choice, then as now.
        assertThat(JsonValues.maps(candidate.get("examples"))).extracting(example -> example.get("field"),
                example -> example.get("names")).containsExactly(
                tuple("event.properties.User.Id", List.of("UserId", "propertiesUserId", "eventPropertiesUserId")),
                tuple("event.properties.ApplicationId", List.of("ApplicationId", "propertiesApplicationId",
                        "eventPropertiesApplicationId")),
                tuple("event.Workload", List.of("Workload", "Workload", "eventWorkload")));
    }

    // A wrapper inside a wrapper: its keys named from below the innermost given.
    @Test
    void aNestedWrapperNamesItsKeysFromBelowTheInnermost() {
        assertThat(dataNamesByField(mappingOf(wrappedDraft(CHAINED_AUDIT, List.of("event", "event.properties")))))
                .containsEntry("event.properties.ApplicationId", Set.of("ApplicationId"))
                .containsEntry("event.properties.Agent", Set.of("Agent"))
                .containsEntry("event.Workload", Set.of("Workload"));
        assertThat(dataNamesByField(mappingOf(wrappedDraft(CHAINED_AUDIT, List.of("event")))))
                .containsEntry("event.properties.ApplicationId", Set.of("propertiesApplicationId"))
                .containsEntry("event.properties.Agent", Set.of("propertiesAgent"));
    }

    // The chain stops at 3 objects, however deep the objects holding most of the fields go.
    @Test
    void theChainStopsAtThree() {
        final String deep = """
                {"Time":"2026-12-07T01:00:00Z","a":{"b":{"c":{"d":{"One":"1","Two":"2","Three":"3"}}}}}
                {"Time":"2026-12-07T01:00:01Z","a":{"b":{"c":{"d":{"One":"4","Two":"5","Three":"6"}}}}}
                """;
        assertThat(JsonValues.mapOrEmpty(wrappedDraft(deep, List.of()).get(DraftMapping.WRAPPER_CANDIDATE)))
                .containsEntry("chain", List.of("a", "a.b", "a.b.c"));
    }

    // Below a field holding JSON text the keys are named from below it already: the chain starts inside it.
    @Test
    void aChainStartsBelowAFieldHoldingJsonText() {
        final String held = """
                {"time":"2026-12-07T01:00:00Z","message":"{\\"event\\":{\\"user\\":\\"ann\\",\\"op\\":\\"read\\",\
                \\"ip\\":\\"1\\"},\\"x\\":\\"1\\"}"}
                {"time":"2026-12-07T01:00:01Z","message":"{\\"event\\":{\\"user\\":\\"bob\\",\\"op\\":\\"read\\",\
                \\"ip\\":\\"2\\"},\\"x\\":\\"2\\"}"}
                """;
        final Map<String, Object> draft = wrappedDraft(held, List.of());
        assertThat(JsonValues.strings(mappingOf(draft).get("json_fields"))).contains("message");
        assertThat(JsonValues.mapOrEmpty(draft.get(DraftMapping.WRAPPER_CANDIDATE)))
                .containsEntry("chain", List.of("message.event"));
    }

    // A wrapper the build kept that the records hold no object of (the sample changed) is left out.
    @Test
    void aWrapperThatIsNoObjectOfTheRecordsIsLeftOut() {
        assertThat(mappingOf(wrappedDraft(List.of("Workload")))).doesNotContainKey("wrapper_fields");
        assertThat(mappingOf(wrappedDraft(List.of("evnt")))).doesNotContainKey("wrapper_fields");
        final String held = """
                {"time":"2026-12-07T01:00:00Z","message":"{\\"user\\":\\"ann\\",\\"op\\":\\"read\\"}"}
                {"time":"2026-12-07T01:00:01Z","message":"{\\"user\\":\\"bob\\",\\"op\\":\\"write\\"}"}
                {"time":"2026-12-07T01:00:02Z","message":"{\\"user\\":\\"cat\\",\\"op\\":\\"read\\"}"}
                """;
        assertThat(mappingOf(wrappedDraft(held, List.of("message")))).doesNotContainKey("wrapper_fields");
    }

    // A JSON path's keys joined in the records' own key style, kept in the mapping; the build's join wins over the
    // sample's.
    @Test
    void aPathsKeysAreJoinedInTheRecordsOwnKeyStyle() {
        final String camel = """
                {"eventTime":"2026-12-07T01:00:00Z","userName":"ann","actionType":"read",\
                "source":{"ipAddress":"192.0.2.1","ruleName":"a"}}
                {"eventTime":"2026-12-07T01:00:01Z","userName":"bob","actionType":"write",\
                "source":{"ipAddress":"192.0.2.2","ruleName":"b"}}
                """;
        final Map<String, Object> camelDraft = wrappedDraft(camel, List.of());
        assertThat(mappingOf(camelDraft)).containsEntry("data_name_join", "concatenate");
        assertThat(dataNamesByField(mappingOf(camelDraft)).values().stream().flatMap(Set::stream))
                .contains("sourceRuleName").doesNotContain("source_ruleName");

        final String snake = """
                {"event_time":"2026-12-07T01:00:00Z","user_name":"ann","action_type":"read",\
                "source":{"ip_address":"192.0.2.1","rule_name":"a"}}
                {"event_time":"2026-12-07T01:00:01Z","user_name":"bob","action_type":"write",\
                "source":{"ip_address":"192.0.2.2","rule_name":"b"}}
                """;
        final Map<String, Object> snakeDraft = wrappedDraft(snake, List.of());
        assertThat(mappingOf(snakeDraft)).doesNotContainKey("data_name_join");
        assertThat(dataNamesByField(mappingOf(snakeDraft)).values().stream().flatMap(Set::stream))
                .contains("source_rule_name");

        final Map<String, String> named = Map.of("a.json", camel);
        final Map<String, Object> pinned = DraftMapping.draft(named, DraftMapping.records(named, null, null), "App",
                null, null, null, null, PairMatches.create(), Map.of(), List.of(), DataNameJoin.UNDERSCORE);
        assertThat(mappingOf(pinned)).doesNotContainKey("data_name_join");
        assertThat(dataNamesByField(mappingOf(pinned)).values().stream().flatMap(Set::stream))
                .contains("source_ruleName");
    }

    // Synthetic records: an audit record's own fields, and `event` wrapping each workload's.
    private static Map<String, Object> wrappedDraft(final List<String> wrappers) {
        return wrappedDraft(WRAPPED_AUDIT, wrappers);
    }

    private static Map<String, Object> wrappedDraft(final String text, final List<String> wrappers) {
        final Map<String, String> named = Map.of("audit.json", text);
        return DraftMapping.draft(named, DraftMapping.records(named, null, null), "Audit", null, null, null, null,
                PairMatches.create(), Map.of(), wrappers, null);
    }

    // Each field read as Data anywhere in a mapping, with the Names its Data take.
    private static Map<String, Set<String>> dataNamesByField(final Map<String, Object> mapping) {
        final Map<String, Set<String>> out = new LinkedHashMap<>();
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        entries.stream()
                .filter(entry -> entry.get("data_name") != null && entry.get("field") != null)
                .forEach(entry -> out.computeIfAbsent(String.valueOf(entry.get("field")), key -> new LinkedHashSet<>())
                        .add(String.valueOf(entry.get("data_name"))));
        return out;
    }

    /// @param samples The samples.
    /// @param source  The source's name.
    /// @return Their draft, with no system name or environment given.
    static Map<String, Object> draft(final Object samples, final String source) {
        return DraftMapping.draft(samples, source, null, null, null, null, null);
    }

    /// @param samples     The samples.
    /// @param source      The source's name.
    /// @param system      The system name.
    /// @param environment The environment.
    /// @return Their draft.
    static Map<String, Object> draft(final Object samples, final String source, final String system,
                                     final String environment) {
        return DraftMapping.draft(samples, source, system, environment, null, null, null);
    }

    /// @param mapping A mapping's JSON.
    /// @param schema  The schema.
    /// @param version Its version.
    /// @return What the generator makes of it.
    static XsltGenerator.Generated generate(final Map<String, Object> mapping, final EventSchema schema,
                                            final String version) {
        return XsltGenerator.generate(TranslationMapping.fromJson(mapping), schema, version);
    }

    /// @param mapping A draft's mapping.
    /// @return The draft as an agent leaves it once its placeholder kinds are decided; here, kept as
    /// Unknown on purpose.
    static Map<String, Object> decided(final Map<String, Object> mapping) {
        final Map<String, Object> out = new LinkedHashMap<>(mapping);
        final List<Map<String, Object>> events = new ArrayList<>();
        for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
            if (JsonValues.maps(rule.get("fields")).stream()
                    .anyMatch(f -> ((String) f.get("path")).contains("/Unknown/"))) {
                final Map<String, Object> kept = new LinkedHashMap<>(rule);
                kept.put("allow_unknown", "kept unknown for the test");
                events.add(kept);
            } else {
                events.add(rule);
            }
        }
        out.put("events", events);
        return out;
    }

    @Test
    void aModelsJsonLinesSampleStartingWithAByteOrderMarkIsReadWhole() {
        // A text sent by a model keeps the file's byte order mark (a stream's is dropped as it is read), so it is
        // dropped here too; otherwise the first line, read as JSON, is not JSON.
        final Map<String, Object> draft = draft(List.of("\ufeff{\"user\": \"a\", \"action\": \"login\"}\n"
                                                        + "{\"user\": \"b\", \"action\": \"logout\"}\n"), "Acme");

        assertThat(draft).containsEntry("format", "json lines").containsEntry("records", 2)
                .containsEntry("kinds", List.of("login", "logout"));
    }

    @Test
    void aNilValueInAnyCaseNamesNoKind() {
        // NULL and N/A say a field holds nothing, as null and n/a do: the profiler reads them so in any case.
        final StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            lines.append("{\"user\": \"a").append(i).append("\", \"action\": \"login\"}\n")
                    .append("{\"user\": \"b").append(i).append("\", \"action\": \"logout\"}\n")
                    .append("{\"user\": \"c").append(i).append("\", \"action\": \"NULL\"}\n")
                    .append("{\"user\": \"d").append(i).append("\", \"action\": \"N/A\"}\n");
        }

        final Map<String, Object> draft = draft(List.of(lines.toString()), "Acme");

        assertThat(draft).containsEntry("kinds", List.of("login", "logout"));
        assertThat(rules(draft).keySet()).containsExactlyInAnyOrder("login", "logout", "other");
    }

    @Test
    void aJsonRecordHoldingARawControlCharacterIsDraftedAsStroomsParserReadsIt() {
        // Stroom's parser takes the characters XML 1.0 can't hold out first (StroomInput.asParsed), as the profiler
        // does, and so does the draft: a raw form feed inside a string isn't JSON, so a line read as it is would have
        // its record left out.
        final String lines = "{\"user\": \"a\f1\", \"action\": \"login\"}\n"
                             + "{\"user\": \"b\", \"action\": \"log\u0007out\"}\n";

        final List<Map<String, Object>> records = DraftMapping.records(Map.of("s", lines), null).records();

        assertThat(records).extracting(record -> record.get("user")).containsExactly("a1", "b");
        assertThat(records).extracting(record -> record.get("action")).containsExactly("login", "logout");
        final List<Map<String, Object>> array = DraftMapping.records(Map.of("s", "[" + lines.strip()
                .replace("}\n{", "},\n{") + "]"), null).records();
        assertThat(array).extracting(record -> record.get("user")).containsExactly("a1", "b");
    }

    @Test
    void textsOfDifferentFormatsAreDraftedTogetherAndSaidToBe() {
        // Read together, but said: a part of another format read by the first's reading gives rules that match nothing.
        final Map<String, String> samples = new LinkedHashMap<>();
        samples.put("stream 7", "{\"user\": \"a\", \"action\": \"login\"}\n{\"user\": \"b\", \"action\": "
                                + "\"logout\"}\n");
        samples.put("stream 8 part 1", "user=c action=login\nuser=d action=logout\n");

        final Map<String, Object> draft = draft(samples, "Acme");

        assertThat(String.valueOf(draft.get("notes"))).contains("The texts are not one format: stream 7 is json "
                                                                + "lines, stream 8 part 1 is ", "draft each "
                                                                                                + "format's texts "
                                                                                                + "apart");
    }

    @Test
    void aMessageSomeOfWhoseValuesHoldPairsOrJsonIsNotKeptWholeAsTheDescriptionWhereTheirPartsAreRead() {
        // The Description holds the prose the parts leave over, never the whole body: a note saying to keep the message
        // as the Description in every rule must not have the rules reading an audit line's pairs and a request's JSON
        // write the message whole beside them.
        final Map<String, Object> drafted = draft(List.of("""
                {"time": "2026-10-02T09:00:00Z", "logger": "pay", "message": "Gateway call timed out"}
                {"time": "2026-10-02T09:01:00Z", "logger": "web", "message": "request completed {\\"path\\": \\"/a\\"}"}
                {"time": "2026-10-02T09:02:00Z", "logger": "au", "message": "AUDIT action=login result=ok account=a1"}
                {"time": "2026-10-02T09:03:00Z", "logger": "sync", "message": "Scheduled sync finished"}
                {"time": "2026-10-02T09:04:00Z", "logger": "pay", "message": "Gateway call refused"}
                """), "Ledger");

        assertThat(common(drafted).get("EventDetail/Description")).isEqualTo(map("path", "EventDetail/Description",
                "field", "message"));
        assertThat(notes(drafted)).noneMatch(note -> note.contains("keep it there in every rule"))
                .anySatisfy(note -> assertThat(note).isEqualTo("'message' reads as each event's message, so it is "
                        + "EventDetail/Description, the event's own description, rather than an object's Description "
                        + "or a Data entry. Some of its values hold key/value pairs or JSON (e.g. 'request completed "
                        + "{\"path\": \"/a\"}'): where a rule reads those parts, its Description is the prose they "
                        + "leave over (an extract group), else the event type's description, never the whole "
                        + "message."));
    }

    @Test
    void theNotesSayWhereTheEventsMessageGoes() {
        // The message (a CEF msg, a ticket's comment) goes in the event's own Description, not a Document's Description
        // or a Data entry.
        final Map<String, Object> withMsg = draft(List.of("""
                {"time": "2026-10-02T09:00:00Z", "user": "jdoe", "action": "login", "msg": "SAML login"}
                {"time": "2026-10-02T09:45:00Z", "user": "jdoe", "action": "logout", "msg": "Session ended"}
                """), "Gateway");
        final Map<String, Object> withComment = draft(List.of("""
                {"time": "2026-10-02T09:00:00Z", "agent": "jdoe", "action": "create", "comment": "Printer offline"}
                {"time": "2026-10-02T09:45:00Z", "agent": "jdoe", "action": "close", "comment": "Resolved"}
                """), "Helpdesk");

        assertThat(common(withMsg).get("EventDetail/Description")).isEqualTo(map("path", "EventDetail/Description",
                "field", "msg"));
        assertThat(notes(withMsg)).contains("'msg' reads as each event's message, so it is EventDetail/Description, "
                                            + "the event's own description: keep it there in every rule, rather "
                                            + "than in an object's Description or a Data entry.");
        assertThat(notes(withComment)).contains("'comment' reads as free text written about each event: if it says "
                                                + "what happened, map it to EventDetail/Description, the event's own "
                                                + "description, rather than to an object's Description or a Data "
                                                + "entry.");
    }

    @Test
    void theDraftIsAValidMappingWithTheObviousHomesAndARulePerKind() {
        final Map<String, Object> draft = draft(Map.of("fw.jsonl", FW_JSON), "FortiOS firewall");
        final Map<String, Object> m = mappingOf(draft);
        assertThat(List.of(m.get("input"), m.get("json_layout"))).isEqualTo(List.of("json", "lines"));
        final Map<String, Map<String, Object>> byPath = common(draft);
        assertThat(byPath.get("EventTime/TimeCreated")).isEqualTo(map("path", "EventTime/TimeCreated", "field",
                "timestamp", "time_format", "yyyy-MM-dd'T'HH:mm:ssXXX"));
        assertThat(byPath.get("EventSource/Device/HostName").get("field")).isEqualTo("device");
        assertThat(byPath.get("EventSource/Client/IPAddress").get("field")).isEqualTo("src_ip");
        assertThat(byPath.get("EventSource/Client/Port").get("field")).isEqualTo("src_port");
        assertThat(byPath.get("EventSource/Server/IPAddress").get("field")).isEqualTo("dst_ip");
        assertThat(byPath.get("EventSource/Server/Port").get("field")).isEqualTo("dst_port");
        assertThat(byPath.get("EventSource/User/Id").get("field")).isEqualTo("username");
        assertThat(byPath.get("EventDetail/TypeId").get("field")).isEqualTo("event_type");
        assertThat(byPath.get("EventDetail/Description").get("field")).isEqualTo("message");
        // The source's name is the generator's; the system's name is the user's to give (never taken from the source
        // unasked).
        assertThat(byPath.get("EventSource/System/Name").get("value"))
                .isEqualTo(DraftMapping.SYSTEM_NAME_PLACEHOLDER);
        assertThat(byPath.get("EventSource/Generator").get("value")).isEqualTo("FortiOS firewall");
        // TRAFFIC's records are connections allowed between addresses: Network/Permit, not an Unknown placeholder.
        assertThat(draft.get("kinds")).isEqualTo(List.of("TRAFFIC", "LOGIN"));
        assertThat(rules(draft).keySet()).containsExactly("traffic_permitted", "login", "other");
        final Map<String, Object> permitted = rules(draft).get("traffic_permitted");
        assertThat(permitted.get("when")).isEqualTo(json("""
                [{"field": "event_type", "equals": "TRAFFIC"}, {"field": "action", "equals": "ALLOW"}]"""));
        assertThat(JsonValues.maps(permitted.get("fields")))
                .contains(map("path", "EventDetail/Network/Permit/Destination/Port", "field", "dst_port"))
                .contains(map("path", "EventDetail/Network/Permit/Data", "data_name", "rule_id", "field", "rule_id"));
        final List<Map<String, Object>> login = JsonValues.maps(rules(draft).get("login").get("fields"));
        assertThat(login).contains(map("path", "EventDetail/Authenticate/Action", "value", "Logon"))
                .contains(map("path", "EventDetail/Authenticate/User/Id", "field", "username"));
        assertThat(notes(draft)).anyMatch(n -> n.startsWith("Drafted from the sample's values")
                                               && n.contains("Network/Permit for action ALLOW"));
        // Every kind has its action element: the note says so, rather than asking for Unknown placeholders to be
        // replaced.
        assertThat(notes(draft)).anyMatch(n -> n.contains("each with its action element"))
                .anyMatch(n -> n.contains("Environment"));
        // As drafted it generates (no kind is left Unknown), and once decided too.
        assertThat(generate(m, SCHEMA, "4.1.0").ok()).isTrue();
        final Map<String, Object> skipped = decided(m);
        skipped.put("unmatched", "skip");
        final XsltGenerator.Generated result = generate(skipped, SCHEMA, "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
    }

    @Test
    void aJsonArraysKindIsToldByItsItemsNotItsJsonText() {
        // ECS's event.category: a rule must not test event_type equals '["LOGIN"]', the array's JSON text, which no
        // record's items ever are.
        final String sample = """
                {"timestamp":"2026-10-01T09:00:12Z","event_type":["LOGIN"],"username":"alice","message":"in"}
                {"timestamp":"2026-10-01T09:01:12Z","event_type":["LOGIN"],"username":"bob","message":"in"}
                {"timestamp":"2026-10-01T09:02:12Z","event_type":["FILE","DELETE"],"username":"bob","message":"rm"}
                """;
        final Map<String, Object> draft = draft(Map.of("a.jsonl", sample), "App");
        final List<Object> whens = JsonValues.maps(mappingOf(draft).get("events")).stream()
                .map(rule -> rule.get("when"))
                .filter(JsonValues::truthy)
                .toList();
        assertThat(whens).contains((Object) json("""
                [{"field": "event_type", "equals": "LOGIN"}]"""));
        assertThat(whens).contains((Object) json("""
                [{"field": "event_type", "equals": "FILE"}, {"field": "event_type", "equals": "DELETE"}]"""));
        assertThat(ToolJson.dumps(whens)).doesNotContain("[\\\"");
    }

    @Test
    void theEnvironmentGivenIsTheDrafts() {
        // draft_translation_mapping's environment, from the field inventory test.
        final Map<String, Object> drafted = DraftMapping.draft(Map.of("fw.jsonl", FW_JSON), "FortiOS firewall", null,
                "Prod", null, null, null);
        assertThat(JsonValues.maps(mappingOf(drafted).get("common")).get(2).get("value")).isEqualTo("Prod");
        assertThat(generate(mappingOf(drafted), SCHEMA, "4.1.0").ok()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void columnsReadByPositionAreNamedFromTheColumnListElseByPlace() {
        // An ERP feed of about 150 headerless columns, written unnamed by position. The draft names a column from the
        // source notes' column list where it gives one, else col<n>: never a guess.
        final String sample = IntStream.rangeClosed(1, 3).mapToObj(row -> "2026-10-01T10:0" + row + ":00Z|erp0"
                + row + "|user" + row + "|" + IntStream.rangeClosed(4, 150).mapToObj(n -> "v" + n)
                .collect(Collectors.joining("|"))).collect(Collectors.joining("\n", "", "\n"));
        final Map<String, Object> notes = map("fields", List.of(
                map("field", "event_time", "meaning", "When the event happened", "column", 1),
                map("field", "host", "meaning", "The ERP host", "column", "2"),
                map("field", "not_a_column", "meaning", "Has no column")));

        final Map<String, Object> draft = DraftMapping.draft(List.of(sample), "ERP", null, null, notes, null, null);

        assertThat((Map<String, Object>) draft.get("splitter")).containsEntry("positional", true);
        final Map<String, Object> mapping = mappingOf(draft);
        final List<String> columns = JsonValues.strings(mapping.get("columns"));
        assertThat(columns).hasSize(150).startsWith("event_time", "host", "col3", "col4").endsWith("col150");
        assertThat(common(draft).get("EventTime/TimeCreated").get("field")).isEqualTo("event_time");
        assertThat(notes(draft)).anyMatch(note -> note.startsWith("The Data Splitter writes the cells unnamed"));
        final XsltGenerator.Generated generated = generate(mapping, SCHEMA, "4.1.0");
        assertThat(generated.problems()).isEmpty();
        assertThat(generated.xslt()).contains("data[1]/@value").doesNotContain("@name='event_time'");
        // Without the notes, every column is named by its place.
        assertThat(JsonValues.strings(mappingOf(DraftMapping.draft(List.of(sample), "ERP", null, null, null, null,
                null)).get("columns"))).startsWith("col1", "col2", "col3");
    }

    @Test
    void textFormatsComeWithTheirSplitterAndNaiveTimesGetAZoneNote() {
        final String kv = """
                date=2026-10-01 time=10:00:00 devname="fw01" srcip=10.0.0.1 dstip=203.0.113.5 dstport=443 \
                action="accept" logid=0000000013
                date=2026-10-01 time=10:00:05 devname="fw01" srcip=10.0.0.2 dstip=203.0.113.6 dstport=80 \
                action="deny" logid=0000000013
                """;
        final Map<String, Object> draft = draft(List.of(kv), "FortiOS");
        assertThat(mappingOf(draft).get("input")).isEqualTo("data_splitter");
        assertThat(((Map<?, ?>) draft.get("splitter")).get("kind")).isEqualTo("key_value");
        final Map<String, Map<String, Object>> byPath = common(draft);
        assertThat(byPath.get("EventSource/Device/HostName").get("field")).isEqualTo("devname");
        assertThat(byPath.get("EventSource/Client/IPAddress").get("field")).isEqualTo("srcip");
        assertThat(byPath.get("EventSource/Server/Port").get("field")).isEqualTo("dstport");
        assertThat(byPath.get("EventDetail/TypeId").get("field")).isEqualTo("action");
        assertThat(draft.get("kinds")).isEqualTo(List.of("accept", "deny"));
        // FortiOS splits date= and time=: the draft joins them, with no zone assumed (the user says it).
        assertThat(byPath.get("EventTime/TimeCreated")).isEqualTo(map("path", "EventTime/TimeCreated",
                "xpath", "concat(data[normalize-space(@name)='date']/@value, ' ', data[normalize-space(@name)='tim"
                        + "e']/@value)",
                "time_format", "yyyy-MM-dd HH:mm:ss"));
        assertThat(notes(draft)).anyMatch(n -> n.contains("'date' and 'time' are joined")
                                               && n.contains("the user's to say"));
        // accept and deny between addresses are Network/Permit and Network/Deny, so nothing is left to decide.
        assertThat(rules(draft).keySet()).containsExactly("permitted", "denied", "other");
        assertThat(generate(mappingOf(draft), SCHEMA, "4.1.0").ok()).isTrue();
    }

    @Test
    void timesTheEventTimeLeavesUnreadAreIgnoredWhenItIsInEveryRecord() {
        // A proxy's CSV has date and time columns and a precise x-cs-timestamp; EventTime is read from x-cs-timestamp,
        // so date and time are ignored rather than logged by processing as fields no rule reads.
        final String csv = """
                date,time,x-cs-timestamp,host,c-ip,cs-host
                2026-11-09,10:00:00,2026-11-09T10:00:00.123Z,proxy01,10.0.0.1,example.com
                2026-11-09,10:00:05,2026-11-09T10:00:05.456Z,proxy01,10.0.0.2,example.org
                2026-11-09,10:00:09,2026-11-09T10:00:09.789Z,proxy01,10.0.0.3,example.net
                """;
        final Map<String, Object> draft = draft(Map.of("proxy.csv", csv), "Proxy", "Proxy", "Prod");
        assertThat(common(draft).get("EventTime/TimeCreated").get("field")).isEqualTo("x-cs-timestamp");
        assertThat(mappingOf(draft).get("ignored_fields")).isEqualTo(List.of("date", "time"));
        assertThat(JsonValues.strings(draft.get("unmapped_fields"))).doesNotContain("date", "time");
        assertThat(notes(draft)).anyMatch(n -> n.contains("ignored_fields") && n.contains("'date'")
                                               && n.contains("'time'"));
        final XsltGenerator.Generated generated = generate(mappingOf(draft), SCHEMA, "4.1.0");
        assertThat(generated.ok()).as(String.valueOf(generated.problems())).isTrue();
    }

    @Test
    void timesAreNotIgnoredWhereTheEventTimeIsMissingFromSomeRecords() {
        final String csv = """
                date,time,x-cs-timestamp,c-ip,cs-host
                2026-11-09,10:00:00,2026-11-09T10:00:00.123Z,10.0.0.1,example.com
                2026-11-09,10:00:05,,10.0.0.2,example.org
                2026-11-09,10:00:09,2026-11-09T10:00:09.789Z,10.0.0.3,example.net
                2026-11-09,10:00:12,2026-11-09T10:00:12.789Z,10.0.0.4,example.net
                """;
        final Map<String, Object> draft = draft(Map.of("proxy.csv", csv), "Proxy", "Proxy", "Prod");
        assertThat(mappingOf(draft)).doesNotContainKey("ignored_fields");
    }

    @Test
    void aFirewallsTrafficAndAdminRecordsAreDraftedWithTheirActionElements() {
        // Otherwise the draft leaves every kind Unknown, and the agent, finding Network's and Authenticate's structure
        // hard, gives up and asks the user to accept traffic and admin as Unknown.
        final Map<String, Object> draft = draft(Map.of("fw.csv", FIREWALL_CSV), "Firewall", "FW", "Prod");
        final Map<String, Map<String, Object>> rules = rules(draft);
        // Kinds most common first.
        assertThat(rules.keySet()).containsExactly("admin_logon", "admin_logoff", "admin_config_change",
                "traffic_permitted", "traffic_denied", "system_config_change", "system_service", "other");
        assertThat(fields(rules.get("traffic_permitted")).keySet()).contains(
                "EventDetail/Network/Permit/Source/Device/IPAddress", "EventDetail/Network/Permit/Destination/Port");
        assertThat(fields(rules.get("traffic_denied")).keySet()).contains("EventDetail/Network/Deny/Source/Port");
        final Map<String, Object> protocol = fields(rules.get("traffic_denied"))
                .get("EventDetail/Network/Deny/Source/TransportProtocol");
        // The values it takes.
        assertThat(protocol.get("map")).isEqualTo(map("TCP", "TCP", "UDP", "UDP"));
        assertThat(protocol.get("default")).isEqualTo("Other");
        assertThat(fields(rules.get("admin_logon")).get("EventDetail/Authenticate/Outcome/Success").get("map"))
                .isEqualTo(map("LOGIN_SUCCESS", "true", "LOGIN_FAILED", "false"));
        assertThat(JsonValues.maps(rules.get("admin_logoff").get("fields")))
                .contains(map("path", "EventDetail/Authenticate/Action", "value", "Logoff"));
        assertThat(fields(rules.get("admin_config_change")).keySet())
                .contains("EventDetail/Update/After/Configuration/Type");
        // The logging service's START is a service starting (Process); no kind is left Unknown, and all of it
        // validates.
        final Map<String, Map<String, Object>> service = fields(rules.get("system_service"));
        assertThat(service.get("EventDetail/Process/Action").get("map")).isEqualTo(map("START", "Startup"));
        assertThat(service.get("EventDetail/Process/Type").get("value")).isEqualTo("Service");
        assertThat(generate(mappingOf(draft), SCHEMA_352, "3.5.2").problems()).isEmpty();
    }

    @Test
    void fieldsWithNoElementAreDraftedAsDataOnTheSideTheyName() {
        // A connection broker's CONNECT and DISCONNECT records, with fields the schema has no element for.
        @SuppressWarnings("unchecked")
        final String sample = ((List<String>) samples("21_csv_connections_odd_fields (excerpt)"))
                .getFirst();
        final Map<String, Object> draft = draft(Map.of("broker.csv", sample), "Connection Broker", "Broker", "Eval");
        final Map<String, Map<String, Object>> rules = rules(draft);
        // The kinds are themselves the actions.
        assertThat(rules.keySet()).containsExactly("connected", "closed", "other");
        final Set<List<Object>> connect = pathsAndNames(rules.get("connected"));
        assertThat(connect).contains(
                pathAndName("EventDetail/Network/Connect/Destination/Port", null),
                pathAndName("EventDetail/Network/Connect/Destination/Device/IPAddress", null),
                pathAndName("EventDetail/Network/Connect/Destination/Data", "destination_key"),
                pathAndName("EventDetail/Network/Connect/Destination/Data", "destination_zone"),
                pathAndName("EventDetail/Network/Connect/Source/Data", "source_zone"),
                pathAndName("EventDetail/Network/Connect/Data", "tls_ja3"));
        assertThat(pathsAndNames(rules.get("closed")))
                .contains(pathAndName("EventDetail/Network/Close/Destination/Data", "destination_key"));
        assertThat(JsonValues.maps(mappingOf(draft).get("common")))
                .contains(map("path", "EventSource/Device/HostName", "field", "sensor"));
        // No kind is Unknown, and it generates as drafted.
        assertThat(generate(mappingOf(draft), SCHEMA, "4.1.0").ok()).isTrue();
    }

    private static Set<List<Object>> pathsAndNames(final Map<String, Object> rule) {
        final Set<List<Object>> out = new HashSet<>();
        JsonValues.maps(rule.get("fields")).forEach(f -> out.add(pathAndName((String) f.get("path"),
                (String) f.get("data_name"))));
        return out;
    }

    private static List<Object> pathAndName(final String path, final String name) {
        final List<Object> out = new ArrayList<>();
        out.add(path);
        out.add(name);
        return out;
    }

    @Test
    void healthAndStateRecordsAreDraftedAsAlerts() {
        // The firewall sample of a VS Code run: CPU and VPN tunnel records were left Unknown by the draft; the agent
        // made them Alert itself, taking two rounds over Alert/Type (it tried 'Firewall').
        final String sample = """
                timestamp,device,event_type,severity,src_ip,dst_ip,action,message
                2026-10-01T09:00:00Z,FW1,SYSTEM,WARNING,,,HIGH_CPU,CPU over 85 percent
                2026-10-01T09:01:00Z,FW1,SYSTEM,ERROR,,,VPN_TUNNEL_DOWN,Tunnel branch-01 down
                2026-10-01T09:02:00Z,FW1,SYSTEM,INFO,,,VPN_TUNNEL_UP,Tunnel branch-01 restored
                2026-10-01T09:03:00Z,FW1,SYSTEM,INFO,,,START,Logging service started
                """;
        final Map<String, Object> draft = draft(Map.of("fw.csv", sample), "FW", "FW", "Prod");
        final Map<String, Map<String, Object>> rules = rules(draft);
        final Map<String, Map<String, Object>> alert = fields(rules.get("system_alert"));
        assertThat(JsonValues.maps(rules.get("system_alert").get("when")).getLast()).isEqualTo(map("field", "action",
                "one_of", List.of("HIGH_CPU", "VPN_TUNNEL_DOWN", "VPN_TUNNEL_UP")));
        assertThat(alert.get("EventDetail/Alert/Type").get("map")).isEqualTo(map("HIGH_CPU", "Other",
                "VPN_TUNNEL_DOWN", "Network", "VPN_TUNNEL_UP", "Network"));
        final Map<?, ?> severity = (Map<?, ?>) alert.get("EventDetail/Alert/Severity").get("map");
        assertThat(List.of(severity.get("WARNING"), severity.get("ERROR"), severity.get("INFO")))
                .isEqualTo(List.of("Minor", "Major", "Info"));
        // A word the sample lacks, written as the sample writes them.
        assertThat(severity.get("CRITICAL")).isEqualTo("Critical");
        assertThat(rules).containsKey("system_service");
        assertThat(rules.values()).noneMatch(r -> JsonValues.truthy(r.get("when")) && JsonValues.maps(r.get("fields"))
                .stream().anyMatch(f -> ((String) f.get("path")).startsWith("EventDetail/Unknown")));
        assertThat(generate(mappingOf(draft), SCHEMA_352, "3.5.2").problems()).isEmpty();
    }

    @Test
    void recordsThatEachRunACommandAreDraftedAsProcessWithTheAccountRunAs() {
        // Sudo lines, with no field naming kinds, would otherwise be drafted as Unknown and made Authorise.
        final String sudo = """
                <85>Sep 28 14:00:01 web02 sudo:    grace : TTY=pts/0 ; PWD=/home/grace ; USER=root ; \
                COMMAND=/usr/bin/systemctl restart nginx
                <85>Sep 28 14:10:44 web02 sudo:    henry : TTY=pts/1 ; PWD=/var/www ; USER=www-data ; \
                COMMAND=/usr/bin/git pull
                """;
        final SplitterSpec splitter = specOf("""
                {"kind": "syslog", "body": {"kind": "regex",
                 "pattern": "^\\\\s*(\\\\S+) : TTY=(\\\\S+) ; PWD=(\\\\S+) ; USER=(\\\\S+) ; COMMAND=(.*)$",
                 "names": ["user", "tty", "pwd", "run_as", "command"]}}""");
        final Map<String, Object> draft = DraftMapping.draft(List.of(sudo), "sudo", "Web", "Prod", null, null,
                splitter);
        final Map<String, Object> m = mappingOf(draft);
        assertThat(JsonValues.maps(m.get("common"))).contains(map("path", "EventSource/RunAs/Id", "field", "run_as"));
        assertThat(rules(draft).keySet()).containsExactly("command");
        assertThat(rules(draft).get("command")).doesNotContainKey("when");
        final Map<String, Map<String, Object>> fields = fields(rules(draft).get("command"));
        assertThat(fields.get("EventDetail/Process/Command")).isEqualTo(map("path", "EventDetail/Process/Command",
                "field", "command"));
        assertThat(fields.get("EventDetail/Process/Action").get("value")).isEqualTo("Execute");
        assertThat(notes(draft)).anyMatch(n -> n.startsWith("Every record runs a command ('command')")
                                               && n.contains("RunAs"))
                .noneMatch(n -> n.startsWith("No field tells the event types apart"));
        assertThat(generate(m, SCHEMA, "4.1.0").problems()).isEmpty();
        assertThat(generate(m, SCHEMA_352, "3.5.2").problems()).isEmpty();
    }

    @Test
    void aBodyTheSplittersRegexReadsIsNotReadAgainForPairs() {
        // The splitter's body regex reads the sudo message's TTY, PWD, USER and COMMAND as tty, pwd, run_as and
        // command; the draft must not read the message for its key=value pairs again, writing each value twice (tty and
        // TTY_2).
        final String sudo = """
                <85>Sep 28 14:00:01 web02 sudo:    grace : TTY=pts/0 ; PWD=/home/grace ; USER=root ; \
                COMMAND=/usr/bin/systemctl restart nginx
                <85>Sep 28 14:10:44 web02 sudo:    henry : TTY=pts/1 ; PWD=/var/www ; USER=www-data ; \
                COMMAND=/usr/bin/git pull
                <85>Sep  8 09:03:07 web03 sudo:    grace : TTY=pts/0 ; PWD=/root ; USER=root ; \
                COMMAND=/usr/bin/apt-get upgrade
                """;
        final SplitterSpec splitter = specOf("""
                {"kind": "syslog", "rfc": "rfc3164", "body": {"kind": "regex",
                 "pattern": "^\\\\s*(\\\\S+)\\\\s*:\\\\s*TTY=(\\\\S+)\\\\s*;\\\\s*PWD=(\\\\S+)\
                \\\\s*;\\\\s*USER=(\\\\S+)\\\\s*;\\\\s*COMMAND=(.*)$",
                 "names": ["user", "tty", "pwd", "run_as", "command"]}}""");
        final Map<String, Object> draft = DraftMapping.draft(List.of(sudo), "sudo", "sudo", "Prod", null, null,
                splitter);
        final Map<String, Object> mapping = mappingOf(draft);

        assertThat(mapping).doesNotContainKey("extract").doesNotContainKey("pairs");
        assertThat(JsonValues.strings(draft.get("fields_seen"))).contains("tty", "pwd", "run_as", "command")
                .noneMatch(field -> field.endsWith("_2"));
        assertThat(String.valueOf(mapping)).doesNotContain("_2").doesNotContain("field=message");
        // Nor written whole beside its parts (DESIGN.md decision 15).
        assertThat(notes(draft)).noneMatch(note -> note.startsWith("'message' holds key/value pairs"))
                .anyMatch(note -> note.startsWith("'message' is the text the splitter's body reads into fields"));
        assertThat(generate(mapping, SCHEMA, "4.1.0").problems()).isEmpty();
    }

    @Test
    void aBodyTheSavedDataSplitterReadsIsNotReadAgainForPairs() {
        // catalogue_event_types reading the build's saved Data Splitter (its XML, no spec) must not list every record
        // shape with TTY_2, PWD_2, USER_2 and COMMAND_2 beside the body's tty, pwd, run_as and command.
        final String sudo = """
                <85>Sep 28 14:00:01 web02 sudo:    grace : TTY=pts/0 ; PWD=/home/grace ; USER=root ; \
                COMMAND=/usr/bin/systemctl restart nginx
                <85>Sep 28 14:10:44 web02 sudo:    henry : TTY=pts/1 ; PWD=/var/www ; USER=www-data ; \
                COMMAND=/usr/bin/git pull
                <85>Sep  8 09:03:07 web03 sudo:    grace : TTY=pts/0 ; PWD=/root ; USER=root ; \
                COMMAND=/usr/bin/apt-get upgrade
                """;
        final Map<String, Object> draft = DraftMapping.draft(List.of(sudo), "sudo", "sudo", "Prod", null, null,
                SplitterSpec.ofConverter(resource("sudo-body-splitter.xml")));

        assertThat(JsonValues.strings(draft.get("fields_seen"))).contains("tty", "pwd", "run_as", "command")
                .noneMatch(field -> field.endsWith("_2"));
        assertThat(String.valueOf(mappingOf(draft))).doesNotContain("_2").doesNotContain("field=message");
        assertThat(notes(draft))
                .anyMatch(note -> note.startsWith("'message' is the text the splitter's body reads into fields"));
    }

    @Test
    void pairsARegexBodyLeavesUnreadAreStillReadFromItsText() {
        // The body's regex reads only the user: the action= pair is in no field of the record, so the message is
        // still read for its pairs.
        final String text = IntStream.range(0, 4)
                .mapToObj(r -> "<22>Nov 10 10:00:0" + r + " host01 app[123]: user=u" + r + " action=login"
                               + " port=" + (4000 + r))
                .collect(Collectors.joining("\n"));
        final SplitterSpec splitter = specOf("""
                {"kind": "syslog", "rfc": "rfc3164", "body": {"kind": "regex",
                 "pattern": "^user=(\\\\S+) .*$", "names": ["who"]}}""");
        final Map<String, Object> draft = DraftMapping.draft(List.of(text), "App", "App", "Prod", null, null,
                splitter);

        assertThat(JsonValues.strings(draft.get("fields_seen"))).contains("who", "action", "port");
        assertThat(notes(draft)).noneMatch(note -> note.contains("the splitter's body reads into fields"));
    }

    @Test
    void theDeviceAnEventHappenedAtIsDraftedFromTheFieldNamingIt() {
        // A door controller's door must not be left as Data, with the sender's address (stroom:meta('RemoteAddress'))
        // as the device; nor a NAC's switch and the joining device's MAC put elsewhere.
        final String badges = """
                <?xml version="1.0" encoding="UTF-8"?>
                <records>
                <record><when>2026-10-02T07:58:00Z</when><holder>alice</holder><door>Main entrance</door>\
                <granted>true</granted></record>
                </records>
                """;
        final Map<String, Object> draft = draft(List.of(badges), "Doors", "Doors", "Prod");
        assertThat(common(draft).get("EventSource/Device/Name").get("field")).isEqualTo("door");
        assertThat(common(draft).get("EventSource/User/Id").get("field")).isEqualTo("holder");
        assertThat(notes(draft)).noneMatch(n -> n.startsWith("No host field"));
        final String nac = """
                {"time": "2026-10-02T12:00:00Z", "switch": "sw-core-01", "mac": "00:1A:2B:3C:4D:5E", \
                "ip": "10.4.0.21", "user": "alice"}
                {"time": "2026-10-02T12:00:30Z", "switch": "sw-core-01", "mac": "00:1A:2B:3C:4D:5F", \
                "ip": "10.4.0.22", "user": "bob"}
                """;
        final Map<String, Map<String, Object>> nacCommon = common(draft(List.of(nac), "NAC", "NAC", "Prod"));
        assertThat(nacCommon.get("EventSource/Device/HostName").get("field")).isEqualTo("switch");
        assertThat(nacCommon.get("EventSource/Device/MACAddress").get("field")).isEqualTo("mac");
        for (final String sample : List.of(badges, nac)) {
            assertThat(generate(mappingOf(draft(List.of(sample), "S", "S", "Prod")), SCHEMA, "4.1.0")
                    .problems()).isEmpty();
        }
        // With nothing naming the device, the note says what the device is, and the sender's address comes last.
        final Map<String, Object> plain = draft(List.of("{\"time\": \"2026-10-02T12:00:00Z\", \"user\": \"alice\"}\n"),
                "S", "S", "Prod");
        // It also says the schema requires one (rather than offering the user "Leave it empty").
        assertThat(notes(plain)).anyMatch(n -> n.startsWith("No host field was recognised: EventSource/Device is the "
                                                            + "device where the event happened")
                                               && n.contains("the schema requires it")
                                               && n.contains("never offer to leave it out"));
    }

    @Test
    void theNoHostNotePairsEachKindOfDeviceWithItsElementAHostsNameFirstWithWhatTheSchemaSays() {
        // Otherwise a host is put in Device/Name, which the note names first with the kinds unpaired.
        final Map<String, Object> plain = draft(List.of("{\"time\": \"2026-10-02T12:00:00Z\", \"user\": \"alice\"}\n"),
                "S", "S", "Prod");
        final String note = notes(plain).stream().filter(n -> n.startsWith(DraftMapping.NO_HOST_NOTE)).findFirst()
                .orElseThrow();
        assertThat(note).isEqualTo(DraftMapping.noHostNote(path -> ""))
                .contains("Map a host's name (a server, an appliance, a gateway) to Device/HostName, its address to "
                          + "Device/IPAddress; Device/Name for something named rather than a network host (a door, "
                          + "a reader, a cloud service); or a constant; stroom:meta('RemoteAddress')")
                .doesNotContain("The schema says");
        assertThat(note.indexOf("Device/HostName")).isLessThan(note.indexOf("Device/Name"));
        // The user's Device answer would otherwise be lost on redraft (the draft takes no Device argument).
        assertThat(note).endsWith("names none. The user's answer goes to build_translation_xslt in changes= as a "
                                  + "common entry, e.g. {\"common\":[{\"path\":\"EventSource/Device/Name\","
                                  + "\"value\":\"<it>\"}]}: a redraft keeps it only where the feed's common "
                                  + "module holds it (a group of an aggregated feed); otherwise send it again.");

        // What the build's schema says of HostName and Name, read from the schema, as write_documentation gives it.
        DraftMapping.withSchemaSays(plain, path -> SCHEMA.describe(SCHEMA.resolve(path)));
        assertThat(notes(plain)).filteredOn(n -> n.startsWith(DraftMapping.NO_HOST_NOTE)).singleElement()
                .asString()
                .endsWith("otherwise send it again. The schema says Device/HostName: 'The network host name of the "
                          + "device, e.g. someserver.somenet.org.uk.'; Device/Name: \"A descriptive name of the "
                          + "device, e.g. 'Sun Fire X4600', 'HP LaserJet 4+'.\".");
        // A schema that says nothing of them (or can't be read): the note as it was; other notes untouched.
        final Map<String, Object> again = draft(List.of("{\"time\": \"2026-10-02T12:00:00Z\", \"user\": \"alice\"}\n"),
                "S", "S", "Prod");
        final List<String> before = notes(again);
        DraftMapping.withSchemaSays(again, path -> "");
        assertThat(notes(again)).isEqualTo(before);
        // A draft with no notes is left alone.
        final Map<String, Object> none = new LinkedHashMap<>();
        DraftMapping.withSchemaSays(none, path -> "said");
        assertThat(none).isEmpty();
    }

    @Test
    void theNoTimestampNoteIsSaidOnlyWhenNoTimeWasMapped() {
        // The note must not hang on the time zone test, or a draft that mapped EventTime says no timestamp was
        // recognised.
        final Map<String, Object> timed = draft(Map.of("fw.jsonl", FW_JSON), "FW", "FW", "Prod");
        assertThat(common(timed)).containsKey("EventTime/TimeCreated");
        assertThat(notes(timed)).noneMatch(n -> n.startsWith("No timestamp field was recognised"));
        final Map<String, Object> untimed = draft(List.of("""
                {"user": "alice", "action": "login"}
                {"user": "bob", "action": "logout"}
                """), "S", "S", "Prod");
        assertThat(notes(untimed)).anyMatch(n -> n.startsWith("No timestamp field was recognised"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void keyValuePairsInATextFieldAreDraftedAsFieldsOfTheirOwn() {
        // Otherwise survey_feed finds the pairs (kv:Action=Login, Event=User) but the draft carries the text whole as
        // one Data, and the agent makes dozens of describe_document calls and extractions by hand.
        final Map<String, Object> draft = DraftMapping.draft(samples("test audit"), "Secret Server",
                "Secret Server", "Prod", null, null, null);
        final Map<String, Object> m = mappingOf(draft);
        final List<Map<String, Object>> pairs = JsonValues.maps(m.get("pairs"));
        // Named as the text spells each key.
        assertThat(fieldsOf(pairs)).containsExactly("User", "Event", "Action", "By_User", "Item_Id",
                "Source_IP", "Session_Id", "Client", "Secret", "Secret_Id");
        assertThat(pairs).allMatch(e -> "EventData/Data".equals(e.get("field")));
        assertThat(notes(draft)).anyMatch(n -> n.startsWith("'EventData/Data' holds key/value pairs: 10 keys"));
        // The kinds come from the text's pairs, not from an EventID that is 1000 in every record.
        assertThat(common(draft).get("EventDetail/TypeId").get("field")).isEqualTo("Event");
        assertThat(draft.get("kinds")).isEqualTo(List.of("User", "Secret"));
        assertThat(common(draft).get("EventSource/Client/IPAddress").get("field")).isEqualTo("Source_IP");
        final Map<String, Object> logon = rules(draft).get("user_logon");
        assertThat(logon.get("when")).isEqualTo(json("""
                [{"field": "Event", "equals": "User"}, {"field": "Action", "one_of": ["Login", "Login Failed"]}]"""));
        final List<Object> data = JsonValues.maps(logon.get("fields")).stream()
                .filter(f -> ((String) f.get("path")).endsWith("/Data"))
                .map(f -> f.get("field"))
                .toList();
        // By User acted (EventSource/User); the user acted on is left as Data for the agent to place.
        assertThat(common(draft).get("EventSource/User/Id").get("field")).isEqualTo("By_User");
        assertThat(data).contains("User", "Client").doesNotContain("EventData/Data");
        final XsltGenerator.Generated result = generate(decided(m), SCHEMA, "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
        // The text read once a record into a map of its pairs, each key looked up in it as the text writes it.
        final String xslt = result.xslt();
        assertThat(xslt.split("<xsl:function name=\"mcp:pairs\"", -1)).hasSize(2);
        assertThat(xslt).contains("_pairs('Source IP')[1]");
    }

    @Test
    void theDraftsKeptAsAFixtureAreTheDraftsMadeNow() {
        // The generator's tests of what it does with a draft (TestMappingDrafts, TestPairs) start from drafts kept as
        // a golden file: the drafts made now, and the first compacted, with the file's other inputs kept as they are.
        final Map<String, Object> kept = json(resource(DRAFTS));
        kept.put("fw", mappingOf(draft(Map.of("fw.csv", REPLY_SAMPLE), "FW", "FW", "Prod")));
        kept.put("firewall_logs_20", mappingOf(draft(samples("test firewall logs 20"), "Firewall Logs")));
        final Map<String, Object> fortigate = mappingOf(draft(samples("test fortigate"), "Fortigate"));
        kept.put("fortigate", fortigate);
        kept.put("shapes", mappingOf(DraftMapping.draft(samples("test shapes"), "App", "App", "Prod", null, null,
                null)));
        kept.put("fortigate_compact_rules", MappingCompaction.compactRules(fortigate));
        GoldenFiles.assertResourceMatches(DRAFTS, ToolJson.dumps(kept, 1));
    }

    @Test
    void theSessionsDraftFitsTheClientInline() {
        // Copilot saved a 10.6 KB draft to a file; the agent read 100 of its 502 lines and wrote its own mapping.
        final Map<String, Object> draft = draft(samples("test firewall logs 20"), "Firewall Logs");
        draft.put("mapping", MappingCompaction.compactRules(mappingOf(draft)));
        final XsltGenerator.Generated checked = generate(mappingOf(draft), SCHEMA_352, "3.5.2");
        final List<String> warnings = MappingCompaction.grouped(checked.warnings());
        draft.put("schema_check", map("ok", checked.ok(), "problems", MappingCompaction.grouped(checked.problems()),
                "warnings", warnings.subList(0, Math.min(6, warnings.size()))));
        assertThat(ToolJson.dumpsCompact(draft).length()).isLessThan(8000);
    }

    @Test
    void theDraftReadsAKeyValueTextsKeysThroughPairsEntries() {
        final Map<String, Object> drafted = MappingCompaction.compactRules(mappingOf(draft(
                samples("test fortigate"), "Fortigate")));
        final List<Map<String, Object>> pairs = JsonValues.maps(drafted.get("pairs"));
        assertThat(pairs).isNotEmpty();
        final List<String> keys = new ArrayList<>();
        pairs.forEach(p -> keys.addAll(strings(p.get("keys"))));
        assertThat(keys).containsExactly("logid", "type", "action", "srcip", "dstip", "msg", "user");
        // Each key read in one pass: the mixed style (no style given) for a Fortigate body's quoted and plain pairs.
        assertThat(pairs).extracting(p -> p.get("style")).containsOnlyNulls();
        assertThat(TranslationMapping.fromJson(drafted).extract()).filteredOn(Extraction::isPairs)
                .hasSize(pairs.size());
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(final Object value) {
        return (List<String>) value;
    }

    // The fields pairs entries give, in order.
    private static List<String> fieldsOf(final List<Map<String, Object>> pairs) {
        final List<String> out = new ArrayList<>();
        pairs.forEach(entry -> out.addAll(KeyValuePairs.fromJson(entry).fieldNames()));
        return out;
    }

    @Test
    void aSamplesRefusalSaysWhy() {
        assertThatThrownBy(() -> draft(List.of(42), "S")).isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("a sample is the file's text, not int");
    }

    // Drafts of the formats sources send.

    private static Map<String, Map<String, Object>> formatRules(final String name) {
        return rules(draft(List.of(format(name)), ""));
    }

    @Test
    void cefNamesTheKindWithItsHeadersName() {
        assertThat(formatRules("cef").keySet()).contains("user_logged_in_logon", "user_logged_out_logoff",
                "login_failed");
    }

    @Test
    void cefsNameIsTakenForTheKindOverAnActThatSaysWhatWasDone() {
        // NetScaler's CEF: split by its name, not by act (blocked or not).
        final String text = String.join("\n",
                "CEF:0|Citrix|NetScaler|NS13.1|APPFW|APPFW_SQL|6|src=10.0.0.1 act=blocked",
                "CEF:0|Citrix|NetScaler|NS13.1|APPFW|APPFW_XSS|6|src=10.0.0.2 act=not blocked",
                "CEF:0|Citrix|NetScaler|NS13.1|APPFW|APPFW_STARTURL|6|src=10.0.0.3 act=transformed",
                "CEF:0|Citrix|NetScaler|NS13.1|APPFW|APPFW_SQL|6|src=10.0.0.4 act=not blocked") + "\n";
        final Map<String, Map<String, Object>> rules = rules(draft(List.of(text), ""));
        assertThat(rules.keySet()).contains("appfw_sql", "appfw_xss", "appfw_starturl")
                .doesNotContain("blocked", "not_blocked");
    }

    @Test
    void cefsNameTheSameInEveryRecordLeavesTheKindToAnotherField() {
        final String text = String.join("\n",
                "CEF:0|Acme|Gateway|2.1|100|Access|3|suser=alice act=login",
                "CEF:0|Acme|Gateway|2.1|100|Access|3|suser=bob act=logout",
                "CEF:0|Acme|Gateway|2.1|100|Access|3|suser=carol act=login") + "\n";
        assertThat(rules(draft(List.of(text), "")).keySet()).contains("login", "logout");
    }

    @Test
    void aDoubledQuoteStaysDoubledAsInStroomAndTheDraftUnescapesIt() {
        final Map<String, Object> message = JsonValues.maps(mappingOf(draft(List.of(format(
                "csv_quoted")), "")).get("common")).stream()
                .filter(f -> "message".equals(f.get("field")))
                .findFirst()
                .orElseThrow();
        assertThat(message.get("transform")).isEqualTo("unescape_quotes");
    }

    @Test
    void aKeyValueQuoteEscapedWithABackslashStaysEscapedAsInStroomAndTheDraftUnescapesIt() {
        // Key=value values quoted with backslash escapes (\" and \\) are read whole by the converter but keep their
        // backslashes, so without unescaping the events would say 'say \"hi\"'.
        final String text = String.join("\n",
                "ts=2026-11-18T10:00:00Z user=alice msg=\"say \\\"hi\\\" from C:\\\\temp\" action=login",
                "ts=2026-11-18T10:01:00Z user=bob msg=\"plain words\" action=logout",
                "ts=2026-11-18T10:02:00Z user=carol msg=\"no escapes\" action=login") + "\n";
        final Map<String, Object> drafted = draft(List.of(text), "");
        final Map<String, Object> message = JsonValues.maps(mappingOf(drafted).get("common")).stream()
                .filter(f -> "msg".equals(f.get("field")))
                .findFirst()
                .orElseThrow();
        assertThat(message.get("transform")).isEqualTo("unescape_backslashes");
        assertThat(String.valueOf(drafted.get("notes"))).contains("unescape_backslashes");
        // Fields with no escape are left alone.
        assertThat(JsonValues.maps(mappingOf(drafted).get("common")).stream()
                .filter(f -> "user".equals(f.get("field"))).findFirst().orElseThrow()).doesNotContainKey("transform");
    }

    @Test
    void aSyslogBodysKeyValueQuoteEscapedWithABackslashIsUnescapedToo() {
        // The splitter a syslog header with a key_value body, msg="say \"hi\"": with no transform on msg, the events
        // would say 'say \"hi\"'.
        final String text = String.join("\n",
                "<134>1 2026-10-02T11:00:00.000Z wf01 webfilter 2211 - - user=alice action=allow msg=\"ok\"",
                "<134>1 2026-10-02T11:01:00.000Z wf01 webfilter 2211 - - user=bob action=block "
                + "msg=\"say \\\"hi\\\" to phishing\"",
                "<134>1 2026-10-02T11:02:00.000Z wf01 webfilter 2211 - - user=carol action=block "
                + "msg=\"saved to C:\\\\temp\"") + "\n";
        final SplitterSpec splitter = specOf("""
                {"kind": "syslog", "rfc": "rfc5424", "body": {"kind": "key_value", "quote": "\\""}}""");
        final Map<String, Object> drafted = DraftMapping.draft(List.of(text), "Web filter", "Web filter", "Prod",
                null, null, splitter);
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mappingOf(drafted).get("common")));
        JsonValues.maps(mappingOf(drafted).get("events")).forEach(rule -> entries.addAll(JsonValues.maps(
                rule.get("fields"))));
        assertThat(entries).filteredOn(entry -> "msg".equals(entry.get("field"))).isNotEmpty()
                .allSatisfy(entry -> assertThat(entry.get("transform")).isEqualTo("unescape_backslashes"));
        assertThat(entries).filteredOn(entry -> "user".equals(entry.get("field"))).isNotEmpty()
                .allSatisfy(entry -> assertThat(entry).doesNotContainKey("transform"));
        assertThat(String.valueOf(drafted.get("notes"))).contains("['msg'] hold quotes escaped with a backslash");
    }

    @Test
    void aSyslogBodysCsvDoubledQuoteIsUnescapedButNotTheHeadersFields() {
        // A delimited spec nested in a splitter spec (here a syslog header's body) was passed over: only a top-level
        // one had its doubled quotes read with unescape_quotes, so the events said 'say ""hi""'.
        final String text = String.join("\n",
                "<134>1 2026-10-02T11:00:00.000Z wf01 webfilter 2211 - - alice,allow,\"ok\"",
                "<134>1 2026-10-02T11:01:00.000Z wf01 webfilter 2211 - - bob,block,\"say \"\"hi\"\" to phishing\"",
                "<134>1 2026-10-02T11:02:00.000Z wf01 webfilter 2211 - - carol,block,\"quoted \"\"x\"\"\"") + "\n";
        final SplitterSpec splitter = specOf("""
                {"kind": "syslog", "rfc": "rfc5424", "body": {"kind": "delimited", "quote": "\\"",
                 "header": ["user", "action", "msg"]}}""");
        final Map<String, Object> drafted = DraftMapping.draft(List.of(text), "Web filter", "Web filter", "Prod",
                null, null, splitter);

        final List<Map<String, Object>> entries = draftedEntries(drafted);
        assertThat(entries).filteredOn(entry -> "msg".equals(entry.get("field"))).isNotEmpty()
                .allSatisfy(entry -> assertThat(entry.get("transform")).isEqualTo("unescape_quotes"));
        assertThat(entries).filteredOn(entry -> entry.get("transform") != null)
                .allSatisfy(entry -> assertThat(entry.get("field")).isEqualTo("msg"));
        assertThat(String.valueOf(drafted.get("notes"))).contains("['msg'] hold doubled quotes");
    }

    @Test
    void anAlternativesPartsBodysCsvDoubledQuoteIsUnescaped() {
        // The delimited spec two deep: an alternatives part's syslog header's body.
        final String text = String.join("\n",
                "<134>1 2026-10-02T11:00:00.000Z wf01 webfilter 2211 - - alice,allow,\"say \"\"hi\"\"\"",
                "PLAIN bob block",
                "<134>1 2026-10-02T11:01:00.000Z wf01 webfilter 2211 - - carol,block,\"ok\"") + "\n";
        final SplitterSpec splitter = specOf("""
                {"kind": "alternatives", "variant_field": "format",
                 "parts": [{"kind": "syslog", "rfc": "rfc5424", "variant": "syslog",
                            "body": {"kind": "delimited", "quote": "\\"", "header": ["user", "action", "msg"]}},
                           {"kind": "regex", "variant": "plain", "pattern": "^PLAIN (\\\\S+) (\\\\S+)$",
                            "names": ["user", "action"]}]}""");
        final Map<String, Object> drafted = DraftMapping.draft(List.of(text), "Web filter", "Web filter", "Prod",
                null, null, splitter);

        assertThat(draftedEntries(drafted)).filteredOn(entry -> "msg".equals(entry.get("field"))).isNotEmpty()
                .allSatisfy(entry -> assertThat(entry.get("transform")).isEqualTo("unescape_quotes"));
        assertThat(draftedEntries(drafted)).filteredOn(entry -> "user".equals(entry.get("field"))).isNotEmpty()
                .allSatisfy(entry -> assertThat(entry).doesNotContainKey("transform"));
    }

    @Test
    void syslogNilValuesAreLeftOutAndNeverNameTheKind() {
        final Map<String, Object> drafted = draft(List.of(format("syslog5424_kv")), "");
        assertThat(mappingOf(drafted).get("nil_values")).isEqualTo(List.of("-"));
        // Not msgid's '-'.
        assertThat(rules(drafted).keySet()).containsExactlyInAnyOrder("permitted", "denied", "other");
        assertThat(JsonValues.maps(rules(drafted).get("permitted").get("fields"))).anyMatch(f ->
                ((String) f.get("path")).endsWith("Network/Permit/Source/Device/IPAddress") && "src".equals(f.get(
                        "field")));
        assertThat(generate(mappingOf(drafted), SCHEMA, "4.1.0").xslt())
                .contains("[not(normalize-space(.) = ('-'))]");
    }

    @Test
    void theDraftReadsAttributesNestedKeysWindowsEventDataAndTheAgentsSplitter() {
        // action="login" on an element.
        assertThat(formatRules("xml_attributes").keySet()).containsExactlyInAnyOrder("login", "logout", "other");
        // user.name is user_name.
        assertThat(JsonValues.maps(mappingOf(draft(List.of(format("json_lines")), "")).get("common")))
                .contains(map("path", "EventSource/User/Id", "field", "user.name"));
        // Windows events: a rule for each event id, its EventData read by Name. What an id means isn't known here (the
        // tools hold no one source's handling): it comes from the agent, the user's documentation
        // (theDraftFollowsTheDocumentationAndGenerates) and the user.
        final Map<String, Map<String, Object>> windows = formatRules("xml_fragments_ns");
        assertThat(windows).containsKeys("4624", "4634");
        assertThat(String.valueOf(windows.get("4624"))).contains("data_name=EventID")
                .doesNotContain("EventData/Data/@Name").doesNotContain("EventDetail/Authenticate");
        assertThat(String.valueOf(mappingOf(draft(List.of(format("xml_fragments_ns")), "")).get("common")))
                .contains("field=EventData/Data[@Name='TargetUserName']");
        final SplitterSpec named = SplitterSpec.builder("delimited").header(List.of("time", "user", "src_ip",
                "action")).build();
        assertThat(rules(DraftMapping.draft(List.of(format("csv_noheader")), "", null, null, null, null,
                named)).keySet()).containsExactlyInAnyOrder("login", "logout", "other");
        // A real array isn't JSON text.
        assertThat(mappingOf(draft(List.of(format("json_array_nested")), "")))
                .doesNotContainKey("json_fields");
    }

    // Windows Event XML held in a JSON string (an aggregated feed's source type, Azure Log Analytics), drafted as the
    // same events read standalone are.
    private static String heldWindowsEvents() {
        final List<String> ids = List.of("4624", "4688", "4624", "4688", "4624", "4688");
        return IntStream.range(0, ids.size()).mapToObj(n -> {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("TimeGenerated", "2026-11-20T10:0" + n + ":00Z");
            record.put("Computer", "pc" + n);
            record.put("EventID", ids.get(n));
            record.put("EventData", "4624".equals(ids.get(n))
                    ? "<EventData xmlns=\"http://schemas.microsoft.com/win/2004/08/events/event\">"
                      + "<Data Name=\"SubjectUserSid\">S-1-5-18</Data><Data Name=\"TargetUserName\">u" + n
                      + "</Data><Data Name=\"LogonType\">3</Data></EventData>"
                    : "<EventData xmlns=\"http://schemas.microsoft.com/win/2004/08/events/event\">"
                      + "<Data Name=\"SubjectUserSid\">S-1-5-18</Data><Data Name=\"NewProcessName\">cmd"
                      + n + ".exe</Data></EventData>");
            return ToolJson.dumps(Map.of("event", record));
        }).collect(Collectors.joining("\n"));
    }

    // Every Data entry of the mapping: each rule's and common's.
    private static List<Map<String, Object>> dataEntries(final Map<String, Object> mapping) {
        final List<Map<String, Object>> out = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> out.addAll(JsonValues.maps(rule.get("fields"))));
        return out.stream().filter(entry -> entry.get("data_name") != null).toList();
    }

    @Test
    void heldWindowsEventDataIsDraftedByEachItemsNameNeverASelector() {
        // Before: data_name 'event.EventData/EventData/Data' and 'event.EventData/EventData/Data/@Name', the first
        // Data's value and Name for every Data.
        final Map<String, Object> mapping = mappingOf(DraftMapping.draft(List.of(heldWindowsEvents()), "Windows",
                "Windows", "Test", null, null, null));

        assertThat(mapping.get("xml_fields")).isEqualTo(List.of("event.EventData"));
        assertThat(dataEntries(mapping)).extracting(entry -> entry.get("data_name"))
                .noneMatch(name -> DataNames.selectorLike((String) name));
        assertThat(String.valueOf(mapping)).doesNotContain("event.EventData/EventData/Data/@Name")
                .doesNotContain("field=event.EventData/EventData/Data,").doesNotContain("event.EventData//Data");
        // A Data per pair of the Data list, each named by its Name.
        assertThat(pairs(mapping)).contains(Map.of("list", "event.EventData/EventData/Data", "name_key", "@Name",
                "value_key", "."));
        // The user's name read by its Name too, into the user's element.
        assertThat(String.valueOf(mapping)).contains("field=event.EventData/EventData/Data[@Name='TargetUserName']");
        // And it generates: no data_name refused.
        assertThat(generate(decided(mapping), SCHEMA, "4.1.0").problems()).isEmpty();
    }

    @Test
    void windowsEventsHeldAndStandaloneDraftTheSameFieldsBarTheFieldBeforeThem() {
        final String held = heldWindowsEvents();
        final StringBuilder standalone = new StringBuilder("<Events>");
        for (final Map<String, Object> line : JsonValues.maps(ToolText.splitlines(held).stream()
                .map(ToolJson::loads).map(value -> ((Map<?, ?>) value).get("event")).toList())) {
            standalone.append("<Event xmlns=\"http://schemas.microsoft.com/win/2004/08/events/event\"><System>"
                              + "<EventID>").append(line.get("EventID")).append("</EventID><Computer>")
                    .append(line.get("Computer")).append("</Computer><TimeCreated SystemTime=\"")
                    .append(line.get("TimeGenerated")).append("\"/></System>").append(line.get("EventData"))
                    .append("</Event>");
        }
        standalone.append("</Events>");

        final Map<String, Object> heldMapping = mappingOf(DraftMapping.draft(List.of(held), "Windows", "Windows",
                "Test", null, null, null));
        final Map<String, Object> nativeMapping = mappingOf(DraftMapping.draft(List.of(standalone.toString()),
                "Windows", "Windows", "Test", null, null, null));

        // The EventData read alike: a Data per pair of one list, no stray EventData/Data/@Name (before: standalone
        // keyed by the literal Name and added EventData/Data/@Name; held read first values under plain paths).
        assertThat(String.valueOf(nativeMapping)).doesNotContain("EventData/Data/@Name");
        assertThat(pairs(nativeMapping)).containsExactly(Map.of("list", "EventData/Data", "name_key", "@Name",
                "value_key", "."));
        assertThat(pairs(heldMapping)).containsExactly(Map.of("list", "event.EventData/EventData/Data",
                "name_key", "@Name", "value_key", "."));
    }

    // The distinct pairs (a Data per pair's) of the mapping's entries.
    private static Set<Object> pairs(final Map<String, Object> mapping) {
        final Set<Object> out = new LinkedHashSet<>();
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        entries.stream().filter(entry -> entry.get("pair") != null).forEach(entry -> out.add(entry.get("pair")));
        return out;
    }

    @Test
    void eachNodeOfAHeldBodyIsDraftedOnceByItsOnePath() {
        // A body's //p and /div/p: one path a node, not each written as Data.
        final String lines = Stream.of("alice", "bob", "carol")
                .map(user -> ToolJson.dumps(Map.of("time", "2026-11-20T10:00:00Z", "user", user, "event",
                        Map.of("Body", Map.of("Content", "<audit><actor id=\"" + user + "\"><name>" + user
                                                         + "</name></actor><target><path>/a</path><name>doc</name>"
                                                         + "</target></audit>")))))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> draft = DraftMapping.draft(List.of(lines), "Audit", null, null, null, null, null);
        final Map<String, Object> mapping = mappingOf(draft);

        assertThat(mapping.get("xml_fields")).isEqualTo(List.of("event.Body.Content"));
        assertThat(dataEntries(mapping)).extracting(entry -> (String) entry.get("field"))
                .doesNotHaveDuplicates().noneMatch(name -> name.contains("//"))
                .contains("event.Body.Content/audit/actor/name", "event.Body.Content/audit/actor/@id");
        // Two items of one name told apart by the step before them.
        assertThat(dataEntries(mapping)).extracting(entry -> entry.get("data_name"))
                .contains("actor.name", "target.name", "id", "path");
    }

    @Test
    void eachTimeHeldInXmlIsATimeCandidateOnce() {
        final String lines = Stream.of(0, 1, 2)
                .map(n -> ToolJson.dumps(Map.of("user", "u" + n, "event", Map.of("Body", Map.of("Content",
                        "<audit><ts>2026-11-20T10:0" + n + ":00Z</ts><logged_at>2026-11-20T11:0" + n
                        + ":30Z</logged_at></audit>")))))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> draft = DraftMapping.draft(List.of(lines), "Audit", null, null, null, null, null);

        final List<Map<String, Object>> candidates = JsonValues.maps(draft.get(DraftMapping.TIME_CANDIDATES));
        assertThat(candidates).singleElement().satisfies(candidate -> assertThat(JsonValues.maps(
                candidate.get("fields")).stream().map(field -> field.get("field")).toList())
                .containsExactlyInAnyOrder("event.Body.Content/audit/ts", "event.Body.Content/audit/logged_at"));
    }

    @Test
    void xmlFragmentsWithNoSingleRootHeldInAFieldAreDraftedAsHeldXml() {
        // Before: XML fragments (Azure SharePoint's EventData) held in a field were one Data value of their text.
        final String lines = IntStream.range(0, 4)
                .mapToObj(n -> ToolJson.dumps(Map.of("id", String.valueOf(n), "time", "2026-11-20T10:0" + n + ":00Z",
                        "payload", "<UserId>user" + n + "</UserId><ClientIP>10.0.0." + n + "</ClientIP>"
                                   + "<Operation>op" + (n % 2) + "</Operation>")))
                .collect(Collectors.joining("\n"));
        final String prose = IntStream.range(0, 4)
                .mapToObj(n -> ToolJson.dumps(Map.of("id", String.valueOf(n), "time", "2026-11-20T10:0" + n + ":00Z",
                        "payload", "<b>Note</b> the user " + n + " logged in")))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> mapping = mappingOf(DraftMapping.draft(List.of(lines), "App", null, null, null,
                null, null));

        assertThat(mapping.get("xml_fields")).isEqualTo(List.of("payload"));
        assertThat(String.valueOf(mapping)).contains("field=payload/Operation").doesNotContain("field=payload}");
        // Markup in prose is no held XML.
        assertThat(mappingOf(DraftMapping.draft(List.of(prose), "App", null, null, null, null, null)))
                .doesNotContainKey("xml_fields");
    }

    @Test
    void jsonHeldInAnElementOfHeldXmlIsDraftedThroughBoth() {
        // Before: the held XML's element holding JSON stayed one Data value (json_fields were looked for first).
        final String lines = IntStream.range(0, 4)
                .mapToObj(n -> ToolJson.dumps(Map.of("id", String.valueOf(n), "time", "2026-11-20T10:0" + n + ":00Z",
                        "payload", "<Rec><Kind>k" + (n % 2) + "</Kind><Body>"
                                   + ToolJson.dumps(Map.of("user", "user" + n, "ip", "10.0.0." + n))
                                           .replace("\"", "&quot;") + "</Body></Rec>")))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> mapping = mappingOf(DraftMapping.draft(List.of(lines), "App", null, null, null,
                null, null));

        assertThat(mapping.get("xml_fields")).isEqualTo(List.of("payload"));
        assertThat(mapping.get("json_fields")).isEqualTo(List.of("payload/Rec/Body"));
        assertThat(String.valueOf(mapping)).contains("payload/Rec/Body.user").contains("payload/Rec/Body.ip");
    }

    @Test
    void anArrayInJsonAnXmlRecordsElementHoldsIsRepeated() {
        // XML records whose element holds JSON with an array (topics): its key is drafted with repeat, as a JSON
        // record's own array is; drafted as one Data, without repeat, the XSLT would run the array's values together
        // ('securitybilling').
        final String records = IntStream.range(0, 4)
                .mapToObj(n -> "<Envelope xmlns=\"urn:s\"><Body><c:Prefs xmlns:c=\"urn:c\"><c:Customer>C" + n
                               + "</c:Customer><c:Json>" + ToolJson.dumps(Map.of("channel", "email", "topics",
                        List.of("security", "billing" + n))) + "</c:Json></c:Prefs></Body></Envelope>")
                .collect(Collectors.joining("\n"));

        final Map<String, Object> mapping = mappingOf(DraftMapping.draft(List.of(records), "App", null, null, null,
                null, null));

        assertThat(JsonValues.strings(mapping.get("json_fields"))).containsExactly("Body/*:Prefs/*:Json");
        assertThat(entriesReading(mapping, "Body/*:Prefs/*:Json.topics"))
                .isNotEmpty()
                .allSatisfy(entry -> assertThat(entry).containsEntry("repeat", true));
        assertThat(entriesReading(mapping, "Body/*:Prefs/*:Json.channel"))
                .isNotEmpty()
                .allSatisfy(entry -> assertThat(entry).doesNotContainKey("repeat"));
    }

    @Test
    void aFieldHoldingEachRecordsOwnIdIsTheEventId() {
        // A field holding each record's own id (_ItemId) is inferred as the event's id, not left as Data.
        final String lines = IntStream.range(0, 5)
                .mapToObj(n -> ToolJson.dumps(Map.of("time", "2026-11-20T10:0" + n + ":00Z", "action", "login",
                        "user", "u" + n, "_ItemId", "5f0c" + n + "a1e-77b2-4c1d-9e0a-0000000000" + n,
                        "EventID", "4624")))
                .collect(Collectors.joining("\n"));
        final String twoIds = IntStream.range(0, 5)
                .mapToObj(n -> ToolJson.dumps(Map.of("time", "2026-11-20T10:0" + n + ":00Z", "action", "login",
                        "recordId", "10000000" + n, "requestId", "r-2000000" + n)))
                .collect(Collectors.joining("\n"));

        assertThat(JsonValues.maps(mappingOf(draft(List.of(lines), "")).get("common")))
                .contains(map("path", "EventSource/EventId", "field", "_ItemId"));
        // A code every record of a kind shares is no id.
        assertThat(String.valueOf(mappingOf(draft(List.of(lines), "")).get("common")))
                .doesNotContain("field=EventID");
        // Several candidates: named for the agent, none chosen.
        final Map<String, Object> drafted = draft(List.of(twoIds), "");
        assertThat(String.valueOf(mappingOf(drafted).get("common"))).doesNotContain("EventSource/EventId");
        assertThat(DraftFixtures.notes(drafted)).anyMatch(note -> note.contains("the record's own id")
                                                                && note.contains("'recordId'"));
    }

    @Test
    void aFieldNamedForAnAddressIsPlacedThereOnlyWhenItHoldsAddresses() {
        // Before: placed by its name alone (a host name in src failed the schema's IP pattern).
        final String lines = IntStream.range(0, 4)
                .mapToObj(n -> ToolJson.dumps(Map.of("time", "2026-11-20T10:0" + n + ":00Z", "action", "login",
                        "src", "host" + n + ".corp.example", "client_ip", "10.0.0." + n)))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> drafted = draft(List.of(lines), "");

        assertThat(String.valueOf(mappingOf(drafted).get("common")))
                .contains("path=EventSource/Client/IPAddress, field=client_ip").doesNotContain("field=src}");
        assertThat(DraftFixtures.notes(drafted)).anyMatch(note -> note.startsWith("Worth a look: 'src'")
                                                                && note.contains("aren't IP addresses"));
    }

    @Test
    void aFieldNamedForAnAddressHoldingAddressesWithPortsIsSplitByAnExtract() {
        // Addresses with ports would be refused as IP addresses; the draft splits them as it reads a text's pairs, into
        // the address and the port.
        final String lines = IntStream.range(0, 4)
                .mapToObj(n -> ToolJson.dumps(Map.of("time", "2026-11-20T10:0" + n + ":00Z", "action", "login",
                        "src", "10.0.0." + n + ":5040" + n)))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> drafted = draft(List.of(lines), "");

        final Map<String, Object> mapping = mappingOf(drafted);
        assertThat(JsonValues.maps(mapping.get("extract"))).contains(map("field", "src", "regex", "^(.+):(\\d+)$",
                "names", List.of("src.address", "src.port")));
        assertThat(JsonValues.maps(mapping.get("common")))
                .contains(map("path", "EventSource/Client/IPAddress", "field", "src.address"),
                        map("path", "EventSource/Client/Port", "field", "src.port"));
        assertThat(DraftFixtures.notes(drafted)).anyMatch(note -> note.startsWith("'src' holds an address and a "
                                                                                + "port"))
                .noneMatch(note -> note.startsWith("Worth a look: 'src'"));
        // The sample check finds both parts as the schema takes them, and the generator takes them (the sample's
        // other gaps, a host and a user, aside).
        final List<Object> records = new ArrayList<>(DraftMapping.records(Map.of("s", lines), null).records());
        assertThat(LocalCheck.checkSchemaValues(mapping(mapping), records, SCHEMA)).isEmpty();
        assertThat(generate(mapping, SCHEMA, "4.1.0").problems()).noneMatch(problem -> problem.contains("src")
                                                                                    || problem.contains("Client"));
    }

    @Test
    void aFieldNamedForAnAddressHoldingSomeValuesWithoutAPortIsOnlyNoted() {
        final String lines = IntStream.range(0, 4)
                .mapToObj(n -> ToolJson.dumps(Map.of("time", "2026-11-20T10:0" + n + ":00Z", "action", "login",
                        "src", n == 0
                                ? "gateway"
                                : "10.0.0." + n + ":5040" + n)))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> drafted = draft(List.of(lines), "");

        assertThat(mappingOf(drafted)).doesNotContainKey("extract");
        assertThat(DraftFixtures.notes(drafted)).anyMatch(note -> note.startsWith("Worth a look: 'src'")
                                                                && note.contains("aren't IP addresses"));
    }

    @Test
    void aKeyGivenTwiceInOneTextIsReadBothTimesNumbered() {
        // sshd's "user gus.pereira(uid=1106) by (uid=0)": one uid extract reads only the first, and the second would be
        // lost; so uid, then uid_2.
        final String lines = IntStream.range(0, 4)
                .mapToObj(n -> ToolJson.dumps(Map.of("time", "2026-11-20T10:0" + n + ":00Z", "msg",
                        "pam_unix(sshd:session): session opened for user u" + n + "(uid=110" + n + ") by (uid=0)")))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> drafted = draft(List.of(lines), "");

        final List<Map<String, Object>> pairs = JsonValues.maps(mappingOf(drafted).get("pairs"));
        // The second time listed as uid#2, its field uid_2.
        assertThat(pairs).extracting(entry -> entry.get("keys")).anySatisfy(keys -> assertThat(strings(keys))
                .containsSubsequence("uid", "uid#2"));
        assertThat(fieldsOf(pairs)).contains("uid", "uid_2");
        // Each time a field of the records, as the XSLT reads it, and Data named by the key and the number.
        final List<Map<String, Object>> records = DraftMapping.records(Map.of("s", lines), null).records();
        DraftMapping.withPairEntries(records, pairs);
        assertThat(records.getFirst()).containsEntry("uid", "1100").containsEntry("uid_2", "0");
        // The first a user's id by its name, the second Data.
        assertThat(JsonValues.maps(mappingOf(drafted).get("common")))
                .contains(map("path", "EventSource/User/Id", "field", "uid"));
        assertThat(dataNames(rules(drafted).get("other"))).contains("uid_2");
    }

    @Test
    void aKeyGivenThreeTimesInOneTextIsReadEachTime() {
        final String lines = IntStream.range(0, 4)
                .mapToObj(n -> ToolJson.dumps(Map.of("time", "2026-11-20T10:0" + n + ":00Z", "msg",
                        "src=10.0.0." + n + " hop=a" + n + " hop=b" + n + " hop=c" + n + " dst=10.0.1." + n)))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> drafted = draft(List.of(lines), "");

        final List<Map<String, Object>> pairs = JsonValues.maps(mappingOf(drafted).get("pairs"));
        assertThat(fieldsOf(pairs)).contains("hop", "hop_2", "hop_3");
        final List<Map<String, Object>> records = DraftMapping.records(Map.of("s", lines), null).records();
        DraftMapping.withPairEntries(records, pairs);
        assertThat(records.get(2)).containsEntry("hop", "a2").containsEntry("hop_2", "b2")
                .containsEntry("hop_3", "c2");
    }

    @Test
    void aKeyGivenOnceInEachTextIsNotNumbered() {
        final String lines = IntStream.range(0, 4)
                .mapToObj(n -> ToolJson.dumps(Map.of("time", "2026-11-20T10:0" + n + ":00Z", "msg",
                        "user=u" + n + " uid=110" + n + " tty=pts" + n)))
                .collect(Collectors.joining("\n"));

        final Map<String, Object> drafted = draft(List.of(lines), "");

        assertThat(fieldsOf(JsonValues.maps(mappingOf(drafted).get("pairs")))).contains("uid")
                .noneMatch(name -> name.contains("_2"));
    }

    @Test
    void theRuleForTheRestAlwaysHasAnActionElement() {
        // Every field mapped already would otherwise leave the catch-all with nothing, and fail the whole mapping.
        for (final String name : List.of("csv_quoted", "json_lines", "xml_records")) {
            assertThat(JsonValues.maps(formatRules(name).get("other").get("fields")))
                    .anyMatch(f -> ((String) f.get("path")).startsWith("EventDetail/Unknown/"));
        }
    }

    @Test
    void aDraftBeforeAnyCatalogueFlagsItsRuleForTheRestAsTheCatchAll() {
        // The draft's last rule writes Unknown for the records no other rule takes; it is flagged as the catch-all, so
        // Caught by is logged from it as the catalogue's catch-all's is (the Contracts: never by inference).
        final Map<String, Object> draft = draft(Map.of("fw.csv", REPLY_SAMPLE), "FW", "FW", "Prod");
        final List<Map<String, Object>> rules = JsonValues.maps(mappingOf(draft).get("events"));

        assertThat(rules.getLast()).containsEntry("name", "other").containsEntry("catch_all", true)
                .doesNotContainKey("when");
        assertThat(rules.subList(0, rules.size() - 1)).noneMatch(rule -> rule.containsKey("catch_all"));
        assertThat(TranslationMapping.parse(mappingOf(draft)).events().getLast().catchAll()).isTrue();
    }

    // Drafts of record shapes, sample profiles, times and stream meta.

    @Test
    void everyShapeIsReadAndJsonHeldInAFieldIsReadInside() {
        final Map<String, Object> draft = DraftMapping.draft(samples("test shapes"), "App", "App",
                "Prod", null, null, null);
        final Map<String, Object> mapping = mappingOf(draft);
        final Map<String, Map<String, Object>> common = common(draft);
        assertThat(mapping.get("json_fields")).isEqualTo(List.of("message"));
        assertThat(common.get("EventTime/TimeCreated").get("any_of")).isEqualTo(List.of("timestamp", "@timestamp"));
        assertThat(common.get("EventDetail/TypeId").get("any_of")).isEqualTo(List.of("event_type",
                "message.event_type"));
        assertThat(common.get("EventSource/User/Id").get("any_of")).isEqualTo(List.of("user", "message.user"));
        // The JSON text itself isn't written into an element.
        assertThat(common).doesNotContainKey("EventDetail/Description");
        assertThat(rules(draft).keySet()).contains("login", "logout", "user_authentication_check", "password_change");
        assertThat(notes(draft)).anyMatch(n -> n.contains("2 shapes"))
                .anyMatch(n -> n.contains("'message' holds JSON"));
        // The local checks read the held keys as the XSLT does.
        final TranslationMapping model = TranslationMapping.fromJson(mapping);
        @SuppressWarnings("unchecked")
        final List<String> texts = new ArrayList<>(((Map<String, String>) samples("test shapes"))
                .values());
        final List<Object> records = LocalCheck.sampleRecords(model, texts, null).records();
        assertThat(records.stream().map(r -> LocalCheck.ruleOf(model, r, null)).toList()).containsExactly("login",
                "login", "logout", "user_authentication_check", "user_authentication_check", "password_change");
        assertThat(XsltGenerator.generate(model, SCHEMA_352, "3.5.2").ok()).isTrue();
    }

    @Test
    void aRecordsOwnArrayStaysOutOfJsonFieldsBesideHeldJson() {
        // Beside a field holding JSON text, the records' own arrays of objects (event.Parameters, a name/value list)
        // must not be taken for arrays held as text and put in json_fields, or the catalogue's pair over
        // event.Parameters is refused as not a list of a JSON input's records.
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            lines.add(ToolJson.dumps(Map.of("Operation", "New-InboxRule", "UserId", "u" + n,
                    "event", Map.of("Parameters", List.of(Map.of("Name", "Name", "Value", "rule " + n),
                            Map.of("Name", "MoveToFolder", "Value", "Archive"))),
                    "Extra", ToolJson.dumps(Map.of("client", "c" + n, "build", "b" + n)))));
        }
        final Map<String, Object> mapping = mappingOf(DraftMapping.draft(String.join("\n", lines), "App", "App",
                "Prod", null, null, null));

        assertThat(JsonValues.strings(mapping.get("json_fields"))).containsExactly("Extra");
    }

    @Test
    void aMessageHoldingJsonInAFewRecordsIsReadAsHeldJson() {
        // A log's message holds JSON in its rare security records and text in the rest; JSON isn't the message's
        // commonest type, yet it must be in json_fields, or the security records' keys are never fields. Three records
        // (or one in twenty) holding JSON objects are enough; the text stays mapped.
        final Map<String, Object> threeOfSixHundred = mappingOf(DraftMapping.draft(heldMessageLog(600, 3), "App",
                "App", "Prod", null, null, null));
        final Map<String, Object> oneOfTen = mappingOf(DraftMapping.draft(heldMessageLog(9, 1), "App", "App",
                "Prod", null, null, null));
        final Map<String, Object> twoOfSixHundred = mappingOf(DraftMapping.draft(heldMessageLog(600, 2), "App",
                "App", "Prod", null, null, null));

        assertThat(JsonValues.strings(threeOfSixHundred.get("json_fields"))).containsExactly("event.message");
        assertThat(JsonValues.strings(oneOfTen.get("json_fields"))).containsExactly("event.message");
        assertThat(twoOfSixHundred).doesNotContainKey("json_fields");
        // The text records read no keys: the security records' keys are fields, and the message's text is kept.
        final TranslationMapping model = TranslationMapping.fromJson(threeOfSixHundred);
        final List<Object> records = LocalCheck.sampleRecords(model, List.of(heldMessageLog(600, 3)), null)
                .records();
        assertThat(records.stream().filter(r -> LocalCheck.valueOf(r, "event.message.actionName") != null)
                .count()).isEqualTo(3);
        assertThat(ToolJson.dumps(threeOfSixHundred.get("common"))).contains("\"event.message\"");
    }

    // A JSON array of log records: `text` application records whose message is text, then `json` security records
    // whose message is JSON text.
    private static String heldMessageLog(final int text, final int json) {
        final List<Object> records = new ArrayList<>();
        for (int n = 0; n < text + json; n++) {
            final boolean security = n >= text;
            final Map<String, Object> event = new LinkedHashMap<>();
            event.put("logger_name", security
                    ? "web.security.SecurityEventLogger"
                    : "app.Logger" + (n % 30));
            event.put("level", n % 7 == 0
                    ? "WARN"
                    : "INFO");
            event.put("message", security
                    ? ToolJson.dumps(Map.of("actionName", "View case", "userId", "user" + n))
                    : "Step " + n + " of the flow completed in " + n + " ms");
            records.add(Map.of("time", "2026-12-04T10:00:00.000Z", "event", event));
        }
        return ToolJson.dumps(records);
    }

    @Test
    void oneShapeDraftsAsBefore() {
        final Map<String, Object> draft = DraftMapping.draft(samples("test one shape"), "App", "App",
                "Prod", null, null, null);
        assertThat(common(draft).get("EventTime/TimeCreated").get("field")).isEqualTo("timestamp");
        assertThat(mappingOf(draft)).doesNotContainKey("json_fields");
        assertThat(common(draft).get("EventDetail/TypeId").get("field")).isEqualTo("event_type");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDocumentReadOnlyToItsHeadDraftsAndChecksFromItsRecords() {
        final List<String> head = (List<String>) samples("test tweets head");
        final Map<String, Object> draft = draft(head, "Twitter");
        assertThat(mappingOf(draft).get("input")).isEqualTo("xml");
        assertThat(mappingOf(draft).get("record")).isEqualTo("tweet");
        final LocalCheck.SampleRecords records = LocalCheck.sampleRecords(TranslationMapping.fromJson(
                mappingOf(draft)), head.getFirst(), null);
        assertThat(records.records()).hasSize(30);
        assertThat(records.note()).isNull();
    }

    private static Map<String, Object> timeEntry(final Map<String, Object> draft) {
        return common(draft).get("EventTime/TimeCreated");
    }

    @Test
    void w3cFieldNamesWithParenthesesAreFieldsTheMappingReads() {
        // A W3C extended log's columns cs(Referer), rs(Content-Type) and cs(User-Agent) are input fields, not refused
        // by the draft's own mapping as expressions.
        final String w3c = """
                #Software: SGOS 6.7.5.12
                #Fields: date time c-ip cs-username s-ip sc-status cs(Referer) rs(Content-Type) cs(User-Agent)
                2026-10-11 08:00:00 10.0.0.1 alice 10.9.0.1 200 - text/html "Mozilla/5.0 (X11)"
                2026-10-11 08:00:01 10.0.0.2 bob 10.9.0.1 403 https://example.com/ text/html curl/8.0
                2026-10-11 08:00:02 10.0.0.3 carol 10.9.0.1 200 - application/json "Mozilla/5.0 (X11)"
                """;
        final Map<String, Object> drafted = draft(w3c, "Proxy", "Proxy", "Test");
        final Map<String, Object> mapping = decided(DraftFixtures.mappingOf(drafted));
        // The device the log names nowhere, as the agent gives it.
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.add(map("path", "EventSource/Device/HostName", "value", "proxy01"));
        mapping.put("common", common);
        final TranslationMapping model = TranslationMapping.fromJson(mapping);

        assertThat(model.everyEntry()).extracting(FieldMapping::field)
                .contains("cs(Referer)", "rs(Content-Type)", "cs(User-Agent)");
        final XsltGenerator.Generated generated = XsltGenerator.generate(model, DraftFixtures.SCHEMA, "4.1.0");
        assertThat(generated.problems()).isEmpty();
        assertThat(generated.xslt()).contains("'cs(User-Agent)'", "'rs(Content-Type)'");
        final List<Object> records = new ArrayList<>(LocalCheck.sampleRecords(model, w3c,
                SplitterSpec.fromMap(JsonValues.map(drafted.get("splitter")))).records());
        assertThat(records).hasSize(3);
        final Map<String, Object> checked = LocalCheck.checkMapping(model, records);
        assertThat(JsonValues.strings(checked.get("problems"))).isEmpty();
        assertThat(JsonValues.strings(checked.get("warnings"))).noneMatch(warning -> warning.contains("cs("));

        // A name written so that no record has (a made-up function's call) is refused by the sample check.
        common.add(map("path", "EventSource/User/Name", "field", "lower(cs-username)"));
        mapping.put("common", common);
        final TranslationMapping madeUp = TranslationMapping.fromJson(mapping);
        assertThat(JsonValues.strings(LocalCheck.checkMapping(madeUp, records).get("problems"))).singleElement()
                .asString().startsWith("field 'lower(cs-username)' (used for EventSource/User/Name) is in none of "
                                       + "the 3 sample records, so it is an expression, not an input field");
    }

    @Test
    void theMorePreciseTimeIsDraftedAndAClocksFractionKept() {
        final String w3c = """
                #Software: SGOS 7.3
                #Fields: date time x-timestamp-unix c-ip cs-username sc-status
                2026-10-11 08:00:00 1791712800.123 10.0.0.1 alice 200
                2026-10-11 08:00:01 1791712801.456 10.0.0.2 bob 403
                """;
        assertThat(timeEntry(draft(w3c, ""))).isEqualTo(map("path", "EventTime/TimeCreated", "field",
                "x-timestamp-unix", "time_format", "epoch_s"));
        final Map<String, Object> entry = timeEntry(draft("""
                date,time,user,action
                2026-10-11,08:00:00.123,alice,login
                2026-10-11,08:00:01.456,bob,logout
                """, ""));
        assertThat(entry.get("time_format")).isEqualTo("yyyy-MM-dd HH:mm:ss.SSS");
        assertThat((String) entry.get("xpath")).contains("concat(");
        // Without fractions anywhere, the date and time columns are joined as before.
        assertThat(timeEntry(draft("date,time,user\n2026-10-11,08:00:00,alice\n2026-10-11,08:00:01,bob\n", ""))
                .get("time_format")).isEqualTo("yyyy-MM-dd HH:mm:ss");
    }

    @Test
    void aZoneTheSourceNamesIsKeptWithTheEvent() {
        final Map<String, Object> draft = draft("""
                {"ts": "2026-10-01T18:00:00.123 Australia/Sydney", "user": "alice"}
                {"ts": "2026-10-01T18:01:00.456 Australia/Sydney", "user": "bob"}
                """, "");
        assertThat((String) timeEntry(draft).get("time_format")).endsWith(" VV");
        assertThat(timeEntry(draft)).doesNotContainKey("timezone");
        assertThat(JsonValues.maps(mappingOf(draft).get("common")))
                .contains(map("path", "EventSource/Device/Location/TimeZoneName", "field", "time_zone"));
        final Map<String, Object> extract = JsonValues.maps(mappingOf(draft).get("extract")).getFirst();
        assertThat(extract.get("names")).isEqualTo(List.of("time_zone"));
        assertThat(extract.get("field")).isEqualTo("ts");
        // A field of zone names, beside zone-less times.
        final Map<String, Object> zones = draft("""
                time,tz,user
                2026-10-01 18:00:00,Australia/Sydney,alice
                2026-10-01 18:01:00,Europe/London,bob
                """, "");
        assertThat(JsonValues.maps(mappingOf(zones).get("common")))
                .contains(map("path", "EventSource/Device/Location/TimeZoneName", "field", "tz"));
    }

    // Drafts that follow source notes.

    private static final String NOTES = """
            {"source": "Acme directory",
             "fields": [
              {"field": "evt", "meaning": "Event id"},
              {"field": "usr", "meaning": "Account name", "event_logging_path": "EventSource/User/Id"},
              {"field": "src", "meaning": "Workstation address", "event_logging_path": "EventSource/Client/IPAddress"},
              {"field": "res", "meaning": "Status code",
               "values": {"0x0": "success", "0xC000006A": "failed: bad password"}}],
             "events": [
              {"event": "4624", "description": "An account logged on", "event_detail": "Authenticate",
               "type_id": "Logon", "field": "evt", "value": "4624", "action": "Logon", "success": true},
              {"event": "4625", "description": "An account failed to log on", "event_detail": "Authenticate",
               "type_id": "Logon failed", "field": "evt", "value": "4625", "action": "Logon", "success": false},
              {"event": "4634", "description": "An account logged off", "event_detail": "Authenticate",
               "type_id": "Logoff", "field": "evt", "value": "4634", "action": "Logoff"},
              {"event": "4648", "description": "A logon with explicit credentials", "event_detail": "Authenticate",
               "type_id": "Explicit logon", "field": "evt", "value": "4648", "action": "Logon"}]}""";

    @Test
    @SuppressWarnings("unchecked")
    void theDraftFollowsTheDocumentationAndTheCatalogueAndGenerates() {
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(
                documented("Authenticate-Logon", "An account logged on", "Logon", "true", "4624"),
                documented("Authenticate-LogonFailed", "An account failed to log on", "Logon", "false", "4625"),
                documented("Authenticate-Logoff", "An account logged off", "Logoff", null, "4634"),
                documented("Authenticate-Explicit", "A logon with explicit credentials", "Logon", null, "4648")),
                true);
        notes.put("fields", ((Map<String, Object>) json(NOTES)).get("fields"));
        final Map<String, Object> draft = DraftMapping.draft(NOTES_SAMPLE, "Acme directory", "Acme", "Eval",
                notes, null, null);
        final Map<String, Map<String, Object>> common = common(draft);
        assertThat(common.get("EventSource/User/Id").get("field")).isEqualTo("usr");
        assertThat(common.get("EventSource/Client/IPAddress").get("field")).isEqualTo("src");
        final Map<String, Map<String, Object>> rules = rules(draft);
        final Map<String, Map<String, Object>> failed = fields(rules.get("authenticate_logon_failed"));
        assertThat(rules.get("authenticate_logon_failed").get("when"))
                .isEqualTo(json("[{\"field\": \"evt\", \"equals\": \"4625\"}]"));
        assertThat(failed.get("EventDetail/TypeId").get("value")).isEqualTo("Authenticate-LogonFailed");
        assertThat(failed.get("EventDetail/Authenticate/Action").get("value")).isEqualTo("Logon");
        assertThat(failed.get("EventDetail/Authenticate/Outcome/Success").get("value")).isEqualTo("false");
        assertThat(failed.get("EventDetail/Description").get("value")).isEqualTo("An account failed to log on");
        assertThat(fields(rules.get("authenticate_logoff")).get("EventDetail/Authenticate/Action").get("value"))
                .isEqualTo("Logoff");
        // Documented, though the sample has none.
        assertThat(rules).containsKey("authenticate_explicit");
        final Map<String, Object> applied = (Map<String, Object>) draft.get("source_notes");
        assertThat(applied.get("not_in_sample")).isEqualTo(List.of("Authenticate-Explicit"));
        assertThat(applied.get("uncatalogued")).isEqualTo(1);
        assertThat(notes(draft).getFirst()).startsWith("Drafted from the source documentation");
        assertThat(notes(draft)).anyMatch(n -> n.startsWith("1 sampled record(s) no event type recognises"));
        final XsltGenerator.Generated checked = generate(mappingOf(draft), SCHEMA, "4.1.0");
        assertThat(checked.ok()).as("%s", checked.problems()).isTrue();
    }

    // A documented event type, told by its evt code.
    private static Map<String, Object> documented(final String typeId,
                                                  final String description,
                                                  final String action,
                                                  final String success,
                                                  final String code) {
        final Map<String, Object> type = TestCatalogueTranslation.type(typeId, typeId, "Authenticate", action,
                success, TestCatalogueTranslation.way(TestCatalogueTranslation.eq("evt", code)));
        type.put("description", description);
        return type;
    }

    // An event type the user confirmed, told by a field's value.
    private static Map<String, Object> confirmed(final String typeId,
                                                 final String detail,
                                                 final String action,
                                                 final String field,
                                                 final String value) {
        final Map<String, Object> type = TestCatalogueTranslation.type(typeId, typeId, detail, action, null,
                TestCatalogueTranslation.way(TestCatalogueTranslation.eq(field, value)));
        type.put("actor", null);
        type.put("basis", "user_confirmed");
        return type;
    }

    @Test
    void whoActedAndWhatWasActedOnAreDraftedWhereTheCatalogueSays() {
        // An event type's actor is its event's user, and what it was done to its action
        // element's object, so an action element without an Action (Delete, Create) isn't left empty.
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            lines.add("ts=2026-11-06T09:%02d:00Z evt=%s subject=admin%d target=user%d host=dc01".formatted(i,
                    i % 2 == 0
                            ? "4720"
                            : "4726", i % 3, i));
        }
        final Map<String, Object> created = confirmed("Create-Account", "Create", null, "evt", "4720");
        final Map<String, Object> deletedType = confirmed("Delete-Account", "Delete", null, "evt", "4726");
        for (final Map<String, Object> type : List.of(created, deletedType)) {
            type.put("actor", "subject");
            type.put("affected", "target");
            type.put("affected_as", "User/Id");
        }
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(created, deletedType), true);
        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", lines) + "\n"), "Directory",
                "Directory", "Test", notes, DetailCheck.of(SCHEMA), null);
        final Map<String, Map<String, Object>> deleted = fields(rules(draft).get("delete_account"));
        assertThat(deleted.get("EventSource/User/Id").get("field")).isEqualTo("subject");
        assertThat(deleted.get("EventDetail/Delete/User/Id").get("field")).isEqualTo("target");
        assertThat(fields(rules(draft).get("create_account")).get("EventDetail/Create/User/Id").get("field"))
                .isEqualTo("target");
        final XsltGenerator.Generated checked = generate(mappingOf(draft), SCHEMA, "4.1.0");
        assertThat(checked.problems()).noneMatch(problem -> problem.contains("needs one of"));
    }

    @Test
    void anEventTypeKeepsWhatTheSamplesRuleReadAndItsOwnMessage() {
        // A catalogue rule that writes one fixed description over each record's message, and whose actor is a label
        // rather than a field, leaves the event's user empty.
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            lines.add("ts=2026-11-06T09:%02d:00Z action=%s user=user%d src=10.0.0.%d msg=\"said %d\"".formatted(i,
                    i % 2 == 0
                            ? "login"
                            : "logout", i % 3, i, i));
        }
        final Map<String, Object> login = confirmed("Authenticate-Logon", "Authenticate", "Logon", "action", "login");
        login.put("description", "A user logged on");
        login.put("actor", "By User");
        final Map<String, Object> logout = confirmed("Authenticate-Logoff", "Authenticate", "Logoff", "action",
                "logout");
        logout.put("description", "A user logged off");
        logout.put("actor", "src");
        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", lines) + "\n"), "App", "App",
                "Test", TestCatalogueTranslation.notes(List.of(login, logout), true),
                DetailCheck.of(SCHEMA), null);
        final Map<String, Map<String, Object>> logon = fields(rules(draft).get("authenticate_logon"));
        assertThat(logon).doesNotContainKey("EventDetail/Description");
        assertThat(common(draft).get("EventDetail/Description").get("field")).isEqualTo("msg");
        assertThat(logon.get("EventDetail/Authenticate/Action").get("value")).isEqualTo("Logon");
        // Neither a label nor an address is the event's user: the common mapping stands.
        assertThat(logon).doesNotContainKey("EventSource/User/Id");
        assertThat(fields(rules(draft).get("authenticate_logoff"))).doesNotContainKey("EventSource/User/Id");
        assertThat(notes(draft)).anyMatch(note -> note.contains("Authenticate-Logon: actor 'By User' isn't a field "
                                                                + "of the records")
                                                  && note.contains("Authenticate-Logoff: actor 'src' holds addresses"));
    }

    // An endpoint log (`<time> <host> <program>[<pid>]: evt=... key=value`): 'app', the window a focus event names,
    // must not be drafted as EventSource/Generator for every event type, as only the focus events hold it: the schema
    // requires Generator, so every other event would leave it out.
    @Test
    void aGeneratorFieldEmptyInEveryRecordOfAnEventTypeIsNotDraftedAsTheGenerator() {
        // The records as the build's Data Splitter reads the lines: time, prefix2 (the host), prefix3, then the pairs.
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            final String head = "{\"time\": \"2025-11-01T10:%02d:00.000+11:00\", \"prefix2\": \"ws-epillai\", "
                                .formatted(i) + "\"prefix3\": \"deskwatch[1180]:\", ";
            lines.add(head + switch (i % 3) {
                case 0 -> "\"evt\": \"logon\", \"user\": \"epillai\"}";
                case 1 -> "\"evt\": \"focus.in\", \"user\": \"epillai\", \"app\": \"Code.exe\", "
                          + "\"hwnd\": \"0xe9c71e\"}";
                default -> "\"evt\": \"proc.start\", \"user\": \"epillai\", \"pid\": \"2228%d\"}".formatted(i);
            });
        }
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(
                confirmed("Logon-User", "Authenticate", "Logon", "evt", "logon"),
                confirmed("Focus-Window", "View", null, "evt", "focus.in"),
                confirmed("Start-Process", "Process", "Execute", "evt", "proc.start")), true);

        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", lines) + "\n"),
                "Endpoint logs", "deskwatch", "Test", notes, DetailCheck.of(SCHEMA),
                null);

        // The draft's constant stands, and the note says why; 'app' stays with the rule whose records hold it.
        assertThat(common(draft).get("EventSource/Generator")).containsEntry("value", "Endpoint logs")
                .doesNotContainKey("field");
        assertThat(notes(draft)).anyMatch(note -> note.startsWith("'app' would be EventSource/Generator by its "
                                                                  + "name, but is empty in every sample record of 2 "
                                                                  + "of the 3 event types (Logon-User, "
                                                                  + "Start-Process)"));
        assertThat(dataNames(rules(draft).get("focus_window"))).contains("app");
        assertThat(dataNames(rules(draft).get("logon_user"))).doesNotContain("app");
    }

    @Test
    void aGeneratorFieldFilledInEveryEventTypeIsStillDraftedAsTheGenerator() {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            lines.add("ts=2026-11-06T09:%02d:00Z app=agent evt=%s user=user%d".formatted(i, i % 2 == 0
                    ? "logon"
                    : "logoff", i % 3));
        }
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(
                confirmed("Logon-User", "Authenticate", "Logon", "evt", "logon"),
                confirmed("Logoff-User", "Authenticate", "Logoff", "evt", "logoff")), true);

        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", lines) + "\n"), "App",
                "App", "Test", notes, DetailCheck.of(SCHEMA), null);

        assertThat(common(draft).get("EventSource/Generator")).containsEntry("field", "app");
        assertThat(notes(draft)).noneMatch(note -> note.contains("would be EventSource/Generator"));
    }

    @Test
    void anAffectedObjectIsCheckedAgainstTheActionElement() {
        assertThatThrownBy(() -> SourceNotes.affectedPath(SCHEMA, "Network/Permit", "Destination"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("name its leaf, one of Destination/")
                .hasMessageContaining("Destination/Device/IPAddress");
        assertThat(SourceNotes.affectedPath(SCHEMA, "Delete", "User")).isEqualTo("User/Id");
        assertThat(SourceNotes.affectedPath(SCHEMA, "Delete", "User/Name")).isEqualTo("User/Name");
        assertThatThrownBy(() -> SourceNotes.affectedPath(SCHEMA, "Delete", "Mailbox"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("affected_as 'Mailbox' isn't under Delete, which holds");
    }

    @Test
    void withoutNotesTheDraftGuessesAsBefore() {
        final Map<String, Object> draft = draft(NOTES_SAMPLE, "Acme directory", "Acme", "Eval");
        assertThat(draft.get("source_notes")).isNull();
        final Map<String, Object> rule = rules(draft).get("4625");
        assertThat(rule == null || JsonValues.maps(rule.get("fields")).stream()
                .noneMatch(f -> "EventDetail/Authenticate/Action".equals(f.get("path")))).isTrue();
    }

    private static Set<String> networkElements(final Map<String, Object> rule) {
        final Set<String> out = new HashSet<>();
        JsonValues.maps(rule.get("fields")).stream()
                .map(f -> (String) f.get("path"))
                .filter(path -> path.startsWith("EventDetail/Network/"))
                .forEach(path -> out.add(path.split("/")[2]));
        return out;
    }

    // Helpers drafted from.

    @Test
    void pairsInATextAreReadAsTheXsltReadsThem() {
        final Map<String, List<String>> values = new LinkedHashMap<>();
        values.put("msg", List.of("user=alice action=\"log in\" src=10.0.0.1", "user=bob action=\"log out\""));
        values.put("user", List.of("alice"));
        final Map<String, DraftMapping.PairEntries> found = DraftMapping.pairEntries(values, Set.of());
        assertThat(found.keySet()).containsExactly("msg");
        final List<Map<String, Object>> entries = found.get("msg").entries();
        // The key's name is taken: user_2. One pass reads them all, quoted and plain: the mixed style.
        assertThat(found.get("msg").fields()).containsExactly("user_2", "action", "src");
        assertThat(entries).containsExactly(map("field", "msg", "keys", List.of("user", "action", "src"), "names",
                Map.of("user", "user_2")));
        assertThat(found.get("msg").coverage()).isEqualTo(1.0);
        final List<Map<String, Object>> records = new ArrayList<>(List.of(
                new LinkedHashMap<>(map("msg", values.get("msg").getFirst()))));
        DraftMapping.withPairEntries(records, entries);
        assertThat(records.getFirst()).containsEntry("user_2", "alice").containsEntry("action", "log in")
                .containsEntry("src", "10.0.0.1");
        // Text without pairs in most values isn't read for them.
        assertThat(DraftMapping.pairEntries(Map.of("msg", List.of("a=1 b=2", "plain", "text")), Set.of()))
                .isEmpty();
        assertThat(DraftMapping.pairEntries(Map.of("msg", values.get("msg")), Set.of("msg"))).isEmpty();
    }

    @Test
    void textInsideAQuotedValueStaysThatValue() {
        // A mail gateway's subject lines ("[EXT] Invoice: due", "ref=123 status=paid") must not be read as keys of the
        // text holding them, nor their words listed by classify_kinds as fields a kind reads.
        final List<String> bodies = new ArrayList<>();
        for (final String subject : List.of("Hello", "ref=123 status=paid", "[EXT] Invoice: due",
                "Re: lunch; Agenda: menu", "Totals: a=1, b=2", "it's 'done' (code=7)")) {
            bodies.add("id=\"q1\"; subject=\"" + subject + "\"; sender=\"ann@example.com\"");
            bodies.add("id=\"q2\"; subject=\"" + subject + "\"; sender=\"bob@example.com\"");
        }
        final Map<String, DraftMapping.PairEntries> found = DraftMapping.pairEntries(Map.of("msg", bodies),
                Set.of());

        assertThat(found.get("msg").fields()).containsExactly("id", "subject", "sender");
        final List<Map<String, Object>> records = new ArrayList<>(List.of(
                new LinkedHashMap<>(map("msg", bodies.get(2)))));
        DraftMapping.withPairEntries(records, found.get("msg").entries());
        assertThat(records.getFirst()).containsEntry("subject", "ref=123 status=paid");
    }

    @Test
    void pairsTheFormatHoldsInsideAQuotedValueAreStillRead() {
        // auditd's msg holds the event's own pairs in most records: they are fields, not the value's text (its
        // first, after the quote, as before: the splitter's single_quotes reads auditd's msg whole).
        final List<String> bodies = List.of(
                "type=USER_LOGIN pid=1 msg=\"op=login acct=alice res=success\"",
                "type=USER_LOGIN pid=2 msg=\"op=login acct=bob res=failed\"",
                "type=USER_END pid=3 msg='op=logout acct=carol res=success'",
                "type=USER_END pid=4 msg=\"session closed\"");
        final Map<String, DraftMapping.PairEntries> found = DraftMapping.pairEntries(Map.of("msg", bodies),
                Set.of());

        assertThat(found.get("msg").fields()).contains("acct", "res");
    }

    @Test
    void aSyslogBodysPairsAreReadOnceThoughItsSubjectsHoldPairs() {
        // A mail gateway's syslog key=value body, read into fields by the splitter, must not be read again for pairs
        // because words in its quoted subjects aren't fields, nor those words listed by classify_kinds as fields a kind
        // reads.
        final StringBuilder sample = new StringBuilder();
        // A few of them like pairs: too few for the subject to be read for pairs itself.
        final List<String> subjects = List.of("Hello", "Weekly report", "Lunch?", "Test email",
                "ref=123 status=paid", "[EXT] Invoice: due", "Re: lunch; Agenda: menu");
        for (int i = 0; i < 21; i++) {
            sample.append("Nov  9 00:01:%02d mx1.example.com gw 2026-11-09 00:00:%02d.974126 [10300%02d] [info] [%s] "
                            .formatted(i, i, i, i % 2 == 0
                                    ? "Deliver"
                                    : "Trap"))
                    .append("id=\"q%02d\"; subject=\"%s\"; sender=\"ann@example.com\"\n"
                            .formatted(i, subjects.get(i % subjects.size())));
        }
        final SplitterSpec spec = SplitterDryRun.inferSpec(sample.toString()).spec();
        final Map<String, Object> draft = DraftMapping.draft(List.of(sample.toString()), "Mail gateway", null, null,
                null, null, spec);

        @SuppressWarnings("unchecked") final Map<String, Object> mapping = (Map<String, Object>) draft.get("mapping");
        assertThat(JsonValues.maps(mapping.get("extract"))).as("%s", mapping.get("extract")).isEmpty();
    }

    @Test
    void pairsASpacedDashPartsAreReadAsFieldsTheirQuotesOff() {
        // A gateway's bodies written "Key value - Key value", which would otherwise be read by some 25 extract entries
        // the agent writes by hand, one over-capturing every logout's method.
        final Map<String, List<String>> values = new LinkedHashMap<>();
        values.put("body", List.of(
                "Context grace@203.0.113.9 - SessionId: 2639 - User grace - Client_ip 203.0.113.33 - Nat_ip "
                + "\"Mapped Ip\" - Vserver 192.0.2.10:443 - Browser_type \"Citrix Workspace App 2409\"",
                "Context dave@203.0.113.12 - SessionId: 2640 - User dave - Client_ip 203.0.113.40 - Nat_ip "
                + "\"Mapped Ip\" - Vserver 192.0.2.10:443 - Browser_type \"Citrix Workspace App 2409\"",
                "Context erin@203.0.113.15 - SessionId: 2641 - User erin - Client_ip 203.0.113.51 - LogoutMethod "
                + "\"IdleTimeout\" - Group(s) \"Staff\"",
                "Context frank@203.0.113.16 - SessionId: 2642 - User frank - Client_ip 203.0.113.52 - LogoutMethod "
                + "\"Explicit\" - Group(s) \"Staff - North\" - Duration 00:10:02"));
        final Map<String, DraftMapping.PairEntries> found = DraftMapping.pairEntries(values, Set.of());
        assertThat(found.keySet()).containsExactly("body");
        final List<Map<String, Object>> extracts = found.get("body").entries();
        final List<Map<String, Object>> records = new ArrayList<>(List.of(
                new LinkedHashMap<>(map("body", values.get("body").getFirst())),
                new LinkedHashMap<>(map("body", values.get("body").get(2))),
                new LinkedHashMap<>(map("body", values.get("body").getLast()))));
        DraftMapping.withPairEntries(records, extracts);
        assertThat(records.getFirst()).containsEntry("User", "grace").containsEntry("Client_ip", "203.0.113.33")
                .containsEntry("Nat_ip", "Mapped Ip").containsEntry("Vserver", "192.0.2.10:443")
                .containsEntry("Browser_type", "Citrix Workspace App 2409").containsEntry("SessionId", "2639");
        // Each value to its own dash: not the rest of the text (otherwise a logout's method is read as
        // '"IdleTimeout" - Group(s) "Staff"').
        assertThat(records.get(1)).containsEntry("LogoutMethod", "IdleTimeout")
                .containsEntry("Group_s", "Staff");
        // A quoted value to its closing quote: a spaced dash inside it is the value's, not the next pair's.
        assertThat(records.getLast()).containsEntry("Group_s", "Staff - North").containsEntry("Duration", "00:10:02")
                .containsEntry("User", "frank");
        // One spaced dash is as likely prose: not read for pairs.
        assertThat(DraftMapping.pairEntries(Map.of("msg", List.of("Backup done - all good", "Restore done - "
                                                                                             + "partly", "x")),
                Set.of())).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aMailLogsRecipientsReachTheMappingOnceAndWhole() {
        // A mail gateway's syslog key=value lines. The splitter reads the pairs, and the draft must not read its
        // message for them again (every key twice, a list cut at its first comma).
        for (final String separator : List.of(",", "; ")) {
            final String text = IntStream.range(0, 4)
                    .mapToObj(r -> "<22>Nov 10 10:00:0" + r + " mail01 mailgw[123]: id=q" + r
                                   + " from=alice@example.org recipients=" + IntStream.range(0, 300)
                                           .mapToObj(n -> "u" + n + "@example.org")
                                           .collect(Collectors.joining(separator)) + " subject=\"Hi there\" size=5")
                    .collect(Collectors.joining("\n"));
            final Map<String, Object> draft = draft(Map.of("mail.log", text), "Mail");
            final Map<String, Object> mapping = mappingOf(draft);

            assertThat(mapping).as(separator).doesNotContainKey("extract");
            // A list: a Data a recipient (ListFields), split on its separator.
            assertThat(String.valueOf(mapping)).contains("data_name=recipients, for_each={split=recipients, on="
                                                         + separator.strip() + "}")
                    .doesNotContain("recipients_2").doesNotContain("data_name=words");
            assertThat((List<String>) draft.get("notes")).anySatisfy(note -> assertThat(note)
                    .startsWith("'message' is the text the splitter read its key/value pairs from"));
        }
    }

    @Test
    void aMailsSubjectLineIsNotTheEventsUser() {
        // A mail log's subject must not be drafted as EventSource/User/Id.
        final String text = IntStream.range(0, 6)
                .mapToObj(r -> "time=2026-11-10T09:00:0" + r + "Z host=mx01 from=alice@example.org"
                               + " rcpt=bob@example.org subject=\"" + (r % 2 == 0
                        ? "Q3 report"
                        : "Invoice " + r) + "\" size=5")
                .collect(Collectors.joining("\n"));
        final Map<String, Object> mapping = mappingOf(draft(Map.of("mail.log", text), "Mail"));

        assertThat(String.valueOf(mapping)).doesNotContain("path=EventSource/User/Id, field=subject");
    }

    @Test
    void aMessagesOwnIdIsNotTheKindsOfEvent() {
        // A mail log's msgid (a different value in every record) must not be drafted as EventDetail/TypeId, a rule a
        // message, over its action.
        final String text = IntStream.range(0, 6)
                .mapToObj(r -> "time=2026-11-10T09:00:0" + r + "Z host=mx01 msgid=<" + r + "@mx01> action="
                               + (r % 2 == 0
                        ? "deliver"
                        : "reject") + " size=5")
                .collect(Collectors.joining("\n"));
        final Map<String, Object> draft = draft(Map.of("mail.log", text), "Mail");

        assertThat(common(draft).get("EventDetail/TypeId").get("field")).isEqualTo("action");
        assertThat(rules(draft).keySet()).contains("deliver", "reject");
    }

    @Test
    void aSubjectHoldingAccountsIsTheEventsUser() {
        // In an access log the subject is who acted.
        final String text = IntStream.range(0, 6)
                .mapToObj(r -> "time=2026-11-10T09:00:0" + r + "Z host=dc01 subject=CORP\\\\user" + r
                               + " action=logon")
                .collect(Collectors.joining("\n"));
        final Map<String, Object> mapping = mappingOf(draft(Map.of("access.log", text), "Access"));

        assertThat(String.valueOf(mapping)).contains("path=EventSource/User/Id, field=subject");
    }

    @Test
    void aPairNamedLikeAHeaderFieldIsStillReadFromTheMessage() {
        // The splitter's record holds the header's time, not the message's time= pair: reading the message again
        // is the only way to reach that pair, so the text isn't taken as read already.
        final String text = IntStream.range(0, 4)
                .mapToObj(r -> "<22>Nov 10 10:00:0" + r + " host01 app[123]: time=2026-11-10T09:00:0" + r
                               + "Z user=alice action=login")
                .collect(Collectors.joining("\n"));
        final Map<String, Object> draft = draft(Map.of("app.log", text), "App");

        assertThat(String.valueOf(mappingOf(draft))).contains("time_2");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aKeyGivenOnceAValueIsWrittenForEachValue() {
        // The splitter writes each rcpt= as a data element of its own; the dry run's record keeps the first, and
        // the draft's Data entry writes them all.
        final String text = IntStream.range(0, 4)
                .mapToObj(r -> "<22>Nov 10 10:00:0" + r + " mail01 mailgw[123]: id=q" + r
                               + " from=alice@example.org rcpt=a" + r + "@example.org rcpt=b" + r
                               + "@example.org rcpt=c" + r + "@example.org subject=\"rcpt=x rcpt=y\" size=5")
                .collect(Collectors.joining("\n"));
        final Map<String, Object> draft = draft(Map.of("mail.log", text), "Mail");
        final List<Map<String, Object>> fields = new ArrayList<>(JsonValues.maps(((Map<String, Object>) JsonValues
                .maps(mappingOf(draft).get("events")).getFirst()).get("fields")));

        assertThat(fields).filteredOn(field -> "rcpt".equals(field.get("field"))).singleElement()
                .satisfies(field -> assertThat(field).containsEntry("data_name", "rcpt").containsEntry("repeat",
                        true));
        // A key given once is read once.
        assertThat(fields).filteredOn(field -> "from".equals(field.get("field"))).singleElement()
                .satisfies(field -> assertThat(field).doesNotContainKey("repeat"));
        assertThat((List<String>) draft.get("notes")).anySatisfy(note -> assertThat(note)
                .startsWith("'rcpt' is given more than once in a record"));
    }

    @Test
    void aListInAPairsValueIsReadWhole() {
        // recipients=a@y,b@y must not be read as its first address from a text field's pairs.
        final Map<String, List<String>> values = Map.of("msg", List.of(
                "from=alice@example.org recipients=a@example.org,b@example.org action=sent",
                "from=bob@example.org recipients=c@example.org,d@example.org;e@example.org action=sent",
                "from=carl@example.org recipients=f@example.org action=held",
                "a=1,b=2 from=dan@example.org recipients=g@example.org"));
        final List<Map<String, Object>> entries = DraftMapping.pairEntries(values, Set.of()).get("msg").entries();
        final List<Map<String, Object>> records = new ArrayList<>();
        values.get("msg").forEach(value -> records.add(new LinkedHashMap<>(map("msg", value))));
        DraftMapping.withPairEntries(records, entries);

        assertThat(records).extracting(record -> record.get("recipients")).containsExactly(
                "a@example.org,b@example.org", "c@example.org,d@example.org;e@example.org", "f@example.org",
                "g@example.org");
        // Pairs parted by a comma are still two pairs.
        assertThat(records.getLast()).containsEntry("a", "1").containsEntry("b", "2");
        assertThat(entries).anySatisfy(entry -> assertThat(entry).containsEntry("style", "listed")
                .containsEntry("keys", List.of("recipients")));
    }

    @Test
    void aQuoteLeftOpenInADashedPairIsReadToTheNextSpacedDash() {
        // A browser's name with its quote never closed must not be read as nothing, or (a quoted value later in the
        // text) to that value's opening quote.
        final String open = "Context john.smith@example.com - User john.smith@example.com - Client_ip 123.0.0.123 "
                            + "- Browser_type \"Mozilla/5.0 (Windows NT 10.0; Win64; x64) - SSLVPN_client_type "
                            + "Clientless";
        final String quotedLater = open + " - Group(s) \"N/A\"";
        final String balanced = "Context ann@example.com - User ann@example.com - Client_ip 10.0.0.9 - Browser_type "
                                + "\"Edge 120\" - SSLVPN_client_type Agent - Group(s) \"Staff - North\"";
        for (final List<String> body : List.of(List.of(open, open), List.of(quotedLater, quotedLater),
                List.of(open, balanced, quotedLater))) {
            final Map<String, DraftMapping.PairEntries> found = DraftMapping.pairEntries(Map.of("body", body),
                    Set.of());
            final List<Map<String, Object>> records = new ArrayList<>();
            body.forEach(text -> records.add(new LinkedHashMap<>(map("body", text))));
            DraftMapping.withPairEntries(records, found.get("body").entries());

            assertThat(records.getFirst())
                    .containsEntry("Browser_type", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .containsEntry("SSLVPN_client_type", "Clientless")
                    .containsEntry("Client_ip", "123.0.0.123");
            if (body.size() == 3) {
                // A balanced quote is still read to its closing quote, a spaced dash inside it kept.
                assertThat(records.get(1)).containsEntry("Browser_type", "Edge 120")
                        .containsEntry("Group_s", "Staff - North");
                assertThat(records.getLast()).containsEntry("Group_s", "N/A")
                        .containsEntry("SSLVPN_client_type", "Clientless");
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachRulesDataIsWhatItsOwnRecordsHold() {
        // Otherwise every SecretServer rule is given the same dozens of Data entries (a logon's checkout_id and
        // old_role among them), which the agent keeps beside the elements it then maps them to.
        final String sample = """
                {"ts": "2026-09-28T11:00:00Z", "event": "User", "user": "pat", "mfa_method": "totp"}
                {"ts": "2026-09-28T11:01:00Z", "event": "User", "user": "sam", "mfa_method": "sms"}
                {"ts": "2026-09-28T11:02:00Z", "event": "Secret", "user": "pat", "secret_id": "10023"}
                {"ts": "2026-09-28T11:03:00Z", "event": "Secret", "user": "sam", "secret_id": "10024"}
                """;
        final Map<String, Object> mapping = mappingOf(draft(Map.of("s.json", sample), "Vault"));
        final Map<String, List<String>> data = new LinkedHashMap<>();
        for (final Object rule : (List<Object>) mapping.get("events")) {
            final Map<String, Object> drafted = (Map<String, Object>) rule;
            data.put((String) drafted.get("name"), ((List<Map<String, Object>>) drafted.get("fields")).stream()
                    .filter(field -> field.containsKey("data_name"))
                    .map(field -> (String) field.get("data_name"))
                    .toList());
        }

        assertThat(data.get("user")).contains("mfa_method").doesNotContain("secret_id");
        assertThat(data.get("secret")).contains("secret_id").doesNotContain("mfa_method");
    }

    @Test
    void aSampleWithNoTextGivesNoDraft() {
        assertThatThrownBy(() -> DraftMapping.records(Map.of(), null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anEventTypesRuleCarriesAsDataOnlyTheFieldsItsOwnRecordsHold() {
        // Otherwise every NetScaler rule is given every key any NetScaler message holds (a logon's Data its ICA
        // application, an SNMP trap's cpu), and the documentation lists them "not in the sample".
        final StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            lines.append("time=2026-11-06T09:00:0%dZ action=login user=u%d session=s%d\n".formatted(i, i, i));
            lines.append("time=2026-11-06T09:01:0%dZ action=print printer=p%d pages=%d\n".formatted(i, i, i + 1));
        }
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(
                confirmed("Authenticate-Logon", "Authenticate", "Logon", "action", "login"),
                confirmed("Print-Document", "Print", null, "action", "print")), true);

        final Map<String, Map<String, Object>> rules = rules(DraftMapping.draft(List.of(lines.toString()), "App",
                null, null, notes, null, null));

        assertThat(dataNames(rules.get("authenticate_logon"))).doesNotContain("printer", "pages")
                .contains("action");
        assertThat(dataNames(rules.get("print_document"))).doesNotContain("session").contains("printer", "pages");
    }

    // The draft's common entries and its rules' fields.
    private static List<Map<String, Object>> draftedEntries(final Map<String, Object> drafted) {
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mappingOf(drafted).get("common")));
        JsonValues.maps(mappingOf(drafted).get("events")).forEach(rule -> entries.addAll(JsonValues.maps(
                rule.get("fields"))));
        return entries;
    }

    // The mapping's entries (common and every rule's) that read a field.
    private static List<Map<String, Object>> entriesReading(final Map<String, Object> mapping, final String field) {
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        return entries.stream().filter(entry -> field.equals(entry.get("field"))).toList();
    }

    @Test
    void aShortFirstTextIsReadAsTheOthersItsFieldsSeparate() {
        // Otherwise the spec inferred from the first text, a one-record part, reads its NUL-separated fields run
        // together as col1 and splits its message at the commas.
        final Map<String, String> named = new LinkedHashMap<>();
        named.put("stream 1", NulDelimitedFixtures.part(0, 1, true));
        named.put("stream 2", NulDelimitedFixtures.part(1, 200, false));
        named.put("stream 3", NulDelimitedFixtures.part(0, 2, true));

        final DraftMapping.Records records = DraftMapping.records(named, null);

        assertThat(records.records()).hasSize(203).allSatisfy(record -> assertThat(record).hasSize(15));
        assertThat(records.records().getFirst()).containsEntry("col1", "20261201")
                .containsValue(NulDelimitedFixtures.ODD_MESSAGE);
        assertThat(records.spec().delimiter()).isEqualTo("␀");
    }
}
