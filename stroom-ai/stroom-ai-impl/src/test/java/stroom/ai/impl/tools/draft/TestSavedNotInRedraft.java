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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.generation.MappingChanges;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestSavedNotInRedraft {

    // A mapping as a redraft writes it: a pairs entry over 'body', an extract, two rules.
    private static final String REDRAFT = """
            {"input": "data_splitter",
             "pairs": [{"field": "body", "style": "dashed", "keys": ["User", "Client_ip"]}],
             "extract": [{"field": "Destination", "regex": "^(.+):([0-9]+)$",
                          "names": ["Destination.address", "Destination.port"]}],
             "common": [{"path": "EventSource/System/Name", "value": "NetScaler"}],
             "events": [{"name": "Logon", "when": [{"field": "event", "equals": "LOGIN"}],
                         "fields": [{"path": "EventDetail/Authenticate/User/Id", "field": "User"}],
                         "data": ["Client_ip"]},
                        {"name": "Other", "fields": [{"path": "EventDetail/Unknown/Data", "field": "body",
                                                      "data_name": "body"}]}]}
            """;

    @Test
    void aPairsKeyAddedByChangesIsNamedWithTheEntryThatPutsItBack() {
        // The saved mapping is the redraft with a key added to its pairs entry by changes= (changes.pairs replaces the
        // entry reading the same text in the same style); a redraft from the records again lacks it.
        final Map<String, Object> saved = MappingChanges.applyChanges(redraft(), Map.of("pairs", List.of(Map.of(
                "field", "body", "style", "dashed", "keys", List.of("User", "Client_ip", "Failure_reason"))))).merged();

        final Map<String, Object> section = SavedNotInRedraft.of(saved, redraft(), false).orElseThrow();

        assertThat(JsonValues.strings(section.get("missing")))
                .containsExactly("pairs key ['Failure_reason'] over 'body'");
        assertThat(JsonValues.map(section.get("changes"))).isEqualTo(Map.of("pairs", List.of(Map.of("field", "body",
                "style", "dashed", "keys", List.of("User", "Client_ip", "Failure_reason")))));
        assertThat((String) section.get("how")).contains("save the redraft", "build_translation_xslt changes=");
    }

    @Test
    void nothingMissingGivesNoSection() {
        assertThat(SavedNotInRedraft.of(redraft(), redraft(), true)).isEmpty();
        // No saved mapping: nothing to compare.
        assertThat(SavedNotInRedraft.of(null, redraft(), true)).isEmpty();
    }

    @Test
    void aKeyInBothIsNotListed() {
        // The redraft reads the saved key too, and one of its own the saved entry lacks: neither is listed.
        final Map<String, Object> saved = redraft();
        final Map<String, Object> redraft = MappingChanges.applyChanges(redraft(), Map.of("pairs", List.of(Map.of(
                "field", "body", "style", "dashed", "keys", List.of("User", "Client_ip", "Browser"))))).merged();

        assertThat(SavedNotInRedraft.of(saved, redraft, false)).isEmpty();
    }

    @Test
    void severalMissingAreEachListed() {
        final Map<String, Object> saved = MappingChanges.applyChanges(redraft(), Map.of(
                "pairs", List.of(
                        Map.of("field", "body", "style", "dashed", "keys", List.of("User", "Client_ip",
                                "Failure_reason", "Browser")),
                        Map.of("field", "body", "style", "dashed_quoted", "keys", List.of("Start_time"),
                                "names", Map.of("Start_time", "start"))),
                "extract", List.of(Map.of("field", "Vserver", "regex", "^(.+):([0-9]+)$", "names",
                        List.of("Vserver.address", "Vserver.port"))),
                "events", List.of(
                        Map.of("name", "Logon", "fields", List.of(Map.of("path",
                                "EventDetail/Authenticate/Outcome/Description", "field", "Failure_reason")),
                                "data", List.of("Client_ip", "Browser")),
                        Map.of("name", "Logoff", "when", List.of(Map.of("field", "event", "equals", "LOGOUT")),
                                "fields", List.of(Map.of("path", "EventDetail/Authenticate/User/Id",
                                        "field", "User")))),
                "common", List.of(Map.of("path", "EventSource/Device/Name", "field", "host")))).merged();

        final Map<String, Object> section = SavedNotInRedraft.of(saved, redraft(), true).orElseThrow();

        assertThat(JsonValues.strings(section.get("missing"))).containsExactly(
                "pairs keys ['Failure_reason', 'Browser'] over 'body'",
                "pairs key ['Start_time'] over 'body'",
                "extract ['Vserver.address', 'Vserver.port'] from 'Vserver'",
                "field 'Failure_reason' at EventDetail/Authenticate/Outcome/Description in rule 'Logon'",
                "field ['Browser'] as Data in rule 'Logon'",
                "rule 'Logoff'",
                "field 'host' at EventSource/Device/Name in common");
        final Map<String, Object> changes = JsonValues.map(section.get("changes"));
        // The redraft's entry with the keys it lacks; an entry the redraft has none of for its style, whole.
        assertThat(JsonValues.maps(changes.get("pairs"))).containsExactly(
                Map.of("field", "body", "style", "dashed", "keys", List.of("User", "Client_ip", "Failure_reason",
                        "Browser")),
                Map.of("field", "body", "style", "dashed_quoted", "keys", List.of("Start_time"), "names",
                        Map.of("Start_time", "start")));
        assertThat(JsonValues.maps(changes.get("extract"))).extracting(entry -> entry.get("field"))
                .containsExactly("Vserver");
        // A rule's data list is replaced whole by changes.events: the redraft's own kept.
        final List<Map<String, Object>> events = JsonValues.maps(changes.get("events"));
        assertThat(events).hasSize(2);
        assertThat(events.get(0)).containsEntry("name", "Logon")
                .containsEntry("data", List.of("Client_ip", "Browser"))
                .containsEntry("fields", List.of(Map.of("path", "EventDetail/Authenticate/Outcome/Description",
                        "field", "Failure_reason")));
        assertThat(events.get(1)).containsEntry("name", "Logoff");
        assertThat(JsonValues.maps(changes.get("common"))).containsExactly(Map.of("path", "EventSource/Device/Name",
                "field", "host"));
    }

    @Test
    void rulesAreComparedOnlyWhereTheRedraftKeepsTheirNames() {
        // A plain redraft names its rules afresh: a saved rule of another name is not said to be missing.
        final Map<String, Object> saved = MappingChanges.applyChanges(redraft(), Map.of("events", List.of(Map.of(
                "name", "Logoff", "when", List.of(Map.of("field", "event", "equals", "LOGOUT")), "fields",
                List.of(Map.of("path", "EventDetail/Authenticate/User/Id", "field", "User")))))).merged();

        assertThat(SavedNotInRedraft.of(saved, redraft(), false)).isEmpty();
        assertThat(SavedNotInRedraft.of(saved, redraft(), true).map(section -> section.get("missing")))
                .isEqualTo(Optional.of(List.of("rule 'Logoff'")));
    }

    @Test
    void aFieldTheRedraftWritesElsewhereOrOnlyTestsIsNotAPlacementLost() {
        // The saved rule writes 'User' to another path: the redraft writes it too, so it is not lost. A field the
        // redraft only tests in a condition ('event') is lost where the saved mapping wrote it.
        final Map<String, Object> saved = MappingChanges.applyChanges(redraft(), Map.of("events", List.of(Map.of(
                "name", "Logon", "fields", List.of(
                        Map.of("path", "EventDetail/Authenticate/Outcome/Description", "field", "User"),
                        Map.of("path", "EventDetail/Authenticate/Action", "field", "event")))))).merged();

        assertThat(SavedNotInRedraft.of(saved, redraft(), false).map(section -> section.get("missing")))
                .isEqualTo(Optional.of(List.of("field 'event' at EventDetail/Authenticate/Action in rule 'Logon'")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> redraft() {
        return JsonUtil.readValue(REDRAFT, Map.class);
    }
}
