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

import stroom.ai.impl.tools.sample.ToolJson;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// The draft's EventSource/Generator (decided by the user 2026-12-02, from the schema: the application, service or OS
// entity that generated the event, a namespace for its type ids, which may differ per record): a field named as one
// whose values read as such names, never a component inside an application; otherwise a constant.
class TestDraftGenerator extends DraftFixtures {

    private static final String GENERATOR = "EventSource/Generator";

    @Test
    void windowsEventTableSourceIsTheGeneratorVaryingPerRecord() {
        final Map<String, Object> draft = DraftMapping.draft(List.of(windowsEventTable()), "Windows", "Windows",
                "Test", null, null, null);

        assertThat(common(draft).get(GENERATOR)).containsEntry("field", "Source").doesNotContainKey("value");
        // Not also said to be an address that isn't one.
        assertThat(notes(draft)).noneMatch(note -> note.contains("'Source' is named as"));
    }

    @Test
    void aCodeFieldWrittenAsTheGeneratorIsNotCopiedAsData() {
        // The catalogue recognises each type by Source and EventID: Source, the Generator, keeps that part of the
        // vendor's code; EventID is written as Data.
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(
                confirmed("Change-ServiceState", "Process", "Source", "Service Control Manager", "7036"),
                confirmed("Logon-Failed", "Authenticate", "Source", "MSSQLSERVER", "18456")), true);

        final Map<String, Object> draft = DraftMapping.draft(List.of(windowsEventTable()), "Windows", "Windows",
                "Test", notes, DetailCheck.of(SCHEMA), null);

        assertThat(common(draft).get(GENERATOR)).containsEntry("field", "Source");
        assertThat(rules(draft)).containsKey("change_service_state");
        assertThat(dataNames(rules(draft).get("change_service_state"))).contains("EventID").doesNotContain("Source");
        assertThat(dataNames(rules(draft).get("logon_failed"))).contains("EventID").doesNotContain("Source");
    }

    @Test
    void theSourceTypeFieldIsNeverTheGenerator() {
        final Map<String, Object> notes = TestCatalogueTranslation.notes(List.of(
                confirmed("Change-ServiceState", "Process", "Source", "Service Control Manager", "7036")), true);
        notes.put("scope", Map.of("source_type_field", "Source", "source_types", List.of("Service Control Manager")));

        final Map<String, Object> draft = DraftMapping.draft(List.of(windowsEventTable()), "Windows", "Windows",
                "Test", notes, DetailCheck.of(SCHEMA), null);

        assertThat(common(draft).get(GENERATOR)).containsEntry("value", "Windows").doesNotContainKey("field");
    }

    @Test
    void windowsProviderNameIsTheGeneratorVaryingPerRecord() {
        final List<String> providers = List.of("Microsoft-Windows-Sysmon", "Microsoft-Windows-Security-Auditing");
        final StringBuilder xml = new StringBuilder("<Events>");
        for (int i = 0; i < 12; i++) {
            xml.append("<Event><System><Provider Name=\"").append(providers.get(i % 2))
                    .append("\"/><EventID>").append(i % 2 == 0
                            ? "1"
                            : "4624")
                    .append("</EventID><TimeCreated SystemTime=\"2026-11-20T08:%02d:00.000Z\"/>".formatted(i))
                    .append("<Computer>ws-0412.corp.example.org</Computer></System><EventData>")
                    .append("<Data Name=\"Image\">C:\\Windows\\explorer.exe</Data></EventData></Event>");
        }
        xml.append("</Events>");

        final Map<String, Object> draft = DraftMapping.draft(List.of(xml.toString()), "Windows", "Windows", "Test",
                null, null, null);

        assertThat(common(draft).get(GENERATOR)).containsEntry("field", "System/Provider/@Name")
                .doesNotContainKey("value");
    }

    @Test
    void sshdProgramIsTheGenerator() {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("TimeGenerated", "2026-11-20T08:%02d:00Z".formatted(i));
            record.put("HostName", "edge01");
            record.put("ProcessName", "sshd");
            record.put("SyslogMessage", "Accepted publickey for user%d from 10.1.2.%d port 5%03d ssh2"
                    .formatted(i % 3, i, i));
            lines.add(ToolJson.dumps(record));
        }

        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", lines) + "\n"), "Edge",
                "Edge", "Test", null, null, null);

        assertThat(common(draft).get(GENERATOR)).containsEntry("field", "ProcessName");
    }

    @Test
    void aProcessPathIsNotTheGenerator() {
        // A process's path (Windows' ProcessName) names the program run, not what logged the event.
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("TimeGenerated", "2026-11-20T08:%02d:00Z".formatted(i));
            record.put("Computer", "ws-0412");
            record.put("ProcessName", i % 2 == 0
                    ? "C:\\Windows\\explorer.exe"
                    : "C:\\Windows\\System32\\svchost.exe");
            record.put("EventID", "4688");
            lines.add(ToolJson.dumps(record));
        }

        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", lines) + "\n"), "Windows",
                "Windows", "Test", null, null, null);

        assertThat(common(draft).get(GENERATOR)).containsEntry("value", "Windows").doesNotContainKey("field");
        assertThat(notes(draft)).anyMatch(note -> note.startsWith("'ProcessName' would be " + GENERATOR
                                                                  + " by its name, but"));
        // Its values are no component's names: nothing said of where one belongs.
        assertThat(notes(draft)).noneMatch(note -> note.contains(DraftMapping.COMPONENT_HOME));
    }

    @Test
    void aLog4jLoggerClassPathIsDataNotTheGenerator() {
        final List<String> loggers = List.of("com.example.ledger.audit.AuditLogger",
                "com.example.ledger.pay.GatewayClient", "com.example.ledger.sync.SyncJob");
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("timestamp", "2026-11-20T08:%02d:00Z".formatted(i));
            record.put("level", "INFO");
            record.put("logger", loggers.get(i % loggers.size()));
            record.put("thread", "worker-" + i % 2);
            record.put("message", "Payment " + i + " sent");
            lines.add(ToolJson.dumps(record));
        }

        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", lines) + "\n"), "Ledger",
                "Ledger", "Test", null, null, null);

        assertThat(common(draft).get(GENERATOR)).containsEntry("value", "Ledger").doesNotContainKey("field");
        assertThat(notes(draft)).anyMatch(note -> note.startsWith("'logger' would be " + GENERATOR + " by its name")
                                                  && note.contains("classes' paths")
                                                  && note.endsWith(DraftMapping.COMPONENT_HOME));
        // Decided by the user 2026-12-06: the note says where a component's name belongs; the agent places it
        // there, and the draft's own default stays Data of the action element.
        assertThat(DraftMapping.COMPONENT_HOME).contains("EventSource/System/Data", "EventSource/Device/Data");
        assertThat(rules(draft).values()).allSatisfy(rule -> assertThat(dataNames(rule)).contains("logger"));

    }

    @Test
    void aNetScalerStyleModuleIsNotChosen() {
        final List<String> modules = List.of("SSLVPN", "AAA", "TCP");
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-11-20T08:%02d:00Z".formatted(i));
            record.put("host", "ns01");
            record.put("module", modules.get(i % modules.size()));
            record.put("event", i % 2 == 0
                    ? "LOGIN"
                    : "LOGOUT");
            record.put("user", "user" + i % 4);
            lines.add(ToolJson.dumps(record));
        }

        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", lines) + "\n"), "NetScaler",
                "NetScaler", "Test", null, null, null);

        assertThat(common(draft).get(GENERATOR)).containsEntry("value", "NetScaler").doesNotContainKey("field");
    }

    @Test
    void aNamedFieldOfManyDifferentValuesIsNotTheGenerator() {
        // Every record a different 'application' (a window title, say): no namespace of type ids.
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-11-20T08:%02d:00Z".formatted(i));
            record.put("host", "ws1");
            record.put("application", "Report " + (char) ('A' + i));
            lines.add(ToolJson.dumps(record));
        }

        final Map<String, Object> draft = DraftMapping.draft(List.of(String.join("\n", lines) + "\n"), "Desktop",
                "Desktop", "Test", null, null, null);

        assertThat(common(draft).get(GENERATOR)).containsEntry("value", "Desktop");
        assertThat(notes(draft)).anyMatch(note -> note.startsWith("'application' would be " + GENERATOR));
    }

    // A Log Analytics Event table's records: four sources, each with its own event id.
    private static String windowsEventTable() {
        final List<String> sources = List.of("Service Control Manager", "MSSQLSERVER", "Application Error",
                "Microsoft-Windows-DNS-Client");
        final List<String> ids = List.of("7036", "18456", "1000", "1014");
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("TimeGenerated", "2026-11-20T08:%02d:41.081Z".formatted(i));
            record.put("Computer", "fs02.corp.example.org");
            record.put("EventLog", "System");
            record.put("Source", sources.get(i % sources.size()));
            record.put("EventID", ids.get(i % ids.size()));
            record.put("RenderedDescription", "The service entered the running state.");
            lines.add(ToolJson.dumps(record));
        }
        return String.join("\n", lines) + "\n";
    }

    // A confirmed event type recognised by two fields' values.
    private static Map<String, Object> confirmed(final String typeId,
                                                 final String detail,
                                                 final String field,
                                                 final String value,
                                                 final String eventId) {
        final Map<String, Object> type = TestCatalogueTranslation.type(typeId, typeId, detail, null, null,
                TestCatalogueTranslation.way(TestCatalogueTranslation.eq(field, value),
                        TestCatalogueTranslation.eq("EventID", eventId)));
        type.put("actor", null);
        type.put("basis", "user_confirmed");
        return type;
    }
}
