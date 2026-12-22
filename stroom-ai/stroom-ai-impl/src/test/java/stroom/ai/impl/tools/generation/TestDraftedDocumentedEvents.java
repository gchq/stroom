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

/// An event type kept from the vendor's documentation that no sampled record has (Windows Security's 1102, the audit
/// log cleared, its fields in UserData/LogFileCleared in another namespace), drafted from the catalogue and run on a
/// record of it held back from the sample: the fields the documentation has are read, unchecked by the sample.
class TestDraftedDocumentedEvents extends XsltRuns {

    private static final String NS = "http://schemas.microsoft.com/win/2004/08/events/event";
    private static final String EVENTLOG_NS = "http://manifests.microsoft.com/win/2004/08/windows/eventlog";
    private static final String HEAD = "<Event xmlns=\"" + NS + "\"><System><Provider "
                                       + "Name=\"Microsoft-Windows-Security-Auditing\"/><EventID>";
    private static final String SAMPLE = String.join("\n",
            event("4624", "2026-10-02T08:00:00.1234567Z",
                    data("TargetUserName", "alice") + data("TargetDomainName", "CORP") + data("LogonType", "2")),
            event("4625", "2026-10-02T08:03:12.0000000Z",
                    data("TargetUserName", "bob") + data("TargetDomainName", "CORP") + data("LogonType", "10")),
            event("4634", "2026-10-02T10:00:00.0000000Z",
                    data("TargetUserName", "alice") + data("TargetDomainName", "CORP") + data("LogonType", "2")));
    private static final String CLEARED = "<Event xmlns=\"" + NS + "\"><System><Provider "
            + "Name=\"Microsoft-Windows-Eventlog\"/><EventID>1102</EventID><TimeCreated "
            + "SystemTime=\"2026-10-02T11:20:00.0200000Z\"/><Channel>Security</Channel><Computer>dc01.corp.example.org"
            + "</Computer></System><UserData><LogFileCleared xmlns=\"" + EVENTLOG_NS + "\"><SubjectUserSid>S-1-5-21-1"
            + "</SubjectUserSid><SubjectUserName>dadmin</SubjectUserName><SubjectDomainName>CONTOSO"
            + "</SubjectDomainName><SubjectLogonId>0x55cd1d</SubjectLogonId></LogFileCleared></UserData></Event>";
    // The vendor's documentation of 1102 as kept with the build: a field list and an example event.
    private static final String DOCUMENT = "1102: the audit log was cleared.\n\nExample:\n\n"
            + CLEARED.replace("dadmin", "Administrator").replace("CONTOSO", "WIN-EXAMPLE") + "\n";

    @Test
    void anActorAndPlacementsByTheDocumentedFieldsAreRead() {
        final Map<String, Object> draft = draft(List.of(
                        place("Object/Type", "value", "Event log"),
                        place("EventSource/User/Domain", "field", "UserData/LogFileCleared/SubjectDomainName")),
                "UserData/LogFileCleared/SubjectUserName", List.of());

        final XmlElement cleared = clearedEvent(draft);

        assertThat(text(cleared, "EventSource/User/Id")).isEqualTo("dadmin");
        assertThat(text(cleared, "EventSource/User/Domain")).isEqualTo("CONTOSO");
        assertThat(text(cleared, "EventDetail/TypeId")).isEqualTo("Clear-AuditLog");
        assertThat(notes(draft)).anySatisfy(note -> assertThat(note)
                .contains("unchecked by the sample", "Clear-AuditLog", "UserData/LogFileCleared/SubjectUserName"));
    }

    @Test
    void aFieldNamedAsTheDocumentationsDictionaryNamesItIsReadAtItsPathInTheExample() {
        final Map<String, Object> draft = draft(List.of(place("Object/Type", "value", "Event log")),
                "SubjectUserName", List.of(Map.of("field", "SubjectUserName", "meaning", "Who cleared the log")));

        assertThat(text(clearedEvent(draft), "EventSource/User/Id")).isEqualTo("dadmin");
    }

    @Test
    void anXpathPlacementInEventSourceWinsOverTheCommonEntryForItsTypesRule() {
        final Map<String, Object> draft = draft(List.of(
                        place("Object/Type", "value", "Event log"),
                        place("EventSource/User/Id", "xpath", "UserData/*:LogFileCleared/*:SubjectUserName")),
                null, List.of());

        assertThat(text(clearedEvent(draft), "EventSource/User/Id")).isEqualTo("dadmin");
        // The sampled types keep the common entry's user.
        final XmlElement events = run(draft);
        assertThat(text(children(events, "Event").getFirst(), "EventSource/User/Id")).isEqualTo("alice");
    }

    @Test
    void aFieldTheDocumentationHasntStaysLeftOutAndSaid() {
        final Map<String, Object> draft = draft(List.of(place("Object/Type", "value", "Event log")),
                "UserData/LogFileCleared/ClearedBy", List.of());

        assertThat(text(clearedEvent(draft), "EventSource/User/Id")).isNotEqualTo("dadmin");
        assertThat(notes(draft)).anySatisfy(note -> assertThat(note)
                .contains("actor 'UserData/LogFileCleared/ClearedBy' isn't a field of the records"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> draft(final List<Map<String, Object>> placements,
                                             final String actor,
                                             final List<Map<String, Object>> dictionary) {
        final List<Map<String, Object>> types = new ArrayList<>(List.of(
                type("Authenticate-Logon", "Authenticate", "Logon", "4624", "EventData/Data[@Name='TargetUserName']",
                        List.of()),
                type("Authenticate-FailedLogon", "Authenticate", "Logon", "4625",
                        "EventData/Data[@Name='TargetUserName']", List.of()),
                type("Authenticate-Logoff", "Authenticate", "Logoff", "4634", "EventData/Data[@Name='TargetUserName']",
                        List.of()),
                type("Clear-AuditLog", "Delete", null, "1102", actor, placements)));
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("source", "Windows Security");
        notes.put("fields", new ArrayList<>(dictionary));
        notes.put("event_types", types);
        notes.put("catch_all", Map.of("status", "confirmed"));
        notes.put("document_texts", List.of(DOCUMENT));
        return DraftMapping.draft(List.of(SAMPLE), "Windows Security", "Active Directory", "Eval", notes, null, null);
    }

    // The draft's translation run over the sample with the held-back 1102 last, its events checked against the
    // schema.
    @SuppressWarnings("unchecked")
    private static XmlElement run(final Map<String, Object> draft) {
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(
                (Map<String, Object>) draft.get("mapping")), SCHEMA, "4.1.0");
        assertThat(generated.problems()).isEmpty();
        final String wrapped = "<Events xmlns=\"" + NS + "\">" + SAMPLE.replace(" xmlns=\"" + NS + "\"", "")
                               + CLEARED.replaceFirst(" xmlns=\"" + NS + "\"", "") + "</Events>";
        final List<String> logged = new ArrayList<>();
        final XmlElement events = transform(generated.xslt(), wrapped, Map.of(), logged);
        assertThat(invalid(events, XSD)).isEmpty();
        return events;
    }

    private static XmlElement clearedEvent(final Map<String, Object> draft) {
        final List<XmlElement> all = children(run(draft), "Event");
        assertThat(all).hasSize(4);
        return all.getLast();
    }

    private static List<String> notes(final Map<String, Object> draft) {
        return JsonValues.strings(draft.get("notes"));
    }

    private static String event(final String id, final String time, final String data) {
        return HEAD + id + "</EventID><TimeCreated SystemTime=\"" + time + "\"/><Channel>Security</Channel>"
               + "<Computer>dc01.corp.example.org</Computer></System><EventData>" + data + "</EventData></Event>";
    }

    private static String data(final String name, final String value) {
        return "<Data Name=\"" + name + "\">" + value + "</Data>";
    }

    private static Map<String, Object> place(final String path, final String key, final String value) {
        final Map<String, Object> placement = new LinkedHashMap<>();
        placement.put("path", path);
        placement.put(key, value);
        return placement;
    }

    private static Map<String, Object> type(final String typeId,
                                            final String detail,
                                            final String action,
                                            final String code,
                                            final String actor,
                                            final List<Map<String, Object>> placements) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("title", typeId);
        type.put("event_detail", detail);
        if (action != null) {
            type.put("action", action);
        }
        if (actor != null) {
            type.put("actor", actor);
        }
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "System/EventID", "equals", code)),
                "names", List.of())));
        if (!placements.isEmpty()) {
            type.put("placements", placements);
        }
        type.put("basis", "documentation");
        type.put("confidence", "high");
        type.put("status", "confirmed");
        return type;
    }
}
