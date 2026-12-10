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
import stroom.ai.impl.tools.catalogue.Catalogue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Where each source field was placed, kept beside a feed's field dictionary, and offered first to its later source
/// type groups: by the draft, for a field the dictionary doesn't place.
class TestFieldPlacements {

    @Test
    void aGroupsConfirmedPlacementsReplaceItsOwnTheOtherGroupsKept() {
        final List<Map<String, Object>> kept = List.of(
                placement("user", "EventDetail/Authenticate/User/Id", "Security"),
                placement("host", "EventSource/Device/HostName", "Security", "Integration"),
                placement("old", "EventDetail/Send/Subject", "Integration"));

        final List<Map<String, Object>> updated = FieldPlacements.updated(kept, "Integration", catalogue(
                type("Send-Message", "confirmed", "Send", List.of(Map.of("path", "Source/User/Id", "field",
                        "user"))),
                type("Send-Draft", "proposed", "Send", List.of(Map.of("path", "Subject", "field", "subject")))));

        assertThat(updated).extracting(entry -> entry.get("field") + " " + entry.get("path") + " "
                                                 + entry.get("groups"))
                .containsExactly("user EventDetail/Authenticate/User/Id [Security]",
                        "host EventSource/Device/HostName [Security]",
                        "user EventDetail/Send/Source/User/Id [Integration]");
        // A feed of no groups is kept under one name; no catalogue leaves only the other groups'.
        assertThat(FieldPlacements.updated(null, null, catalogue(type("Send-Message", "confirmed", "Send",
                List.of(Map.of("path", "Subject", "field", "subject"))))))
                .singleElement().satisfies(entry -> assertThat(entry.get("groups"))
                        .isEqualTo(List.of(FieldPlacements.NO_GROUP)));
        assertThat(FieldPlacements.updated(kept, "Security", null)).extracting(entry -> entry.get("field"))
                .containsExactly("host", "old");
    }

    @Test
    void theOtherGroupsPlacementsAreOfferedForTheRecordsFieldsOnly() {
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put(GroupCatalogues.VIEW_GROUP, "Integration");
        notes.put(FieldPlacements.KEY, List.of(
                placement("user", "EventDetail/Authenticate/User/Id", "Security"),
                placement("user", "EventSource/User/Id", "Security"),
                placement("subject", "EventDetail/Send/Subject", "Integration")));

        assertThat(FieldPlacements.offered(notes, List.of("user", "subject", "other")))
                .containsExactly(Map.entry("user", List.of("EventDetail/Authenticate/User/Id",
                        "EventSource/User/Id")));
        assertThat(FieldPlacements.offered(notes, List.of("other"))).isEmpty();
        assertThat(FieldPlacements.offered(Map.of(), null)).isEmpty();
        assertThat(FieldPlacements.table(notes)).contains("## Where fields are placed",
                "| user | EventSource/User/Id | Security |");
        assertThat(FieldPlacements.table(Map.of())).isEmpty();
    }

    @Test
    void theDraftPlacesAFieldWhereAnotherGroupPlacedItUnlessTheDictionaryPlacesIt() {
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put(GroupCatalogues.VIEW_GROUP, "Integration");
        notes.put("fields", List.of(Map.of("field", "host", "meaning", "The host",
                "event_logging_path", "EventSource/Device/Name")));
        notes.put(FieldPlacements.KEY, List.of(
                placement("client", "EventSource/Client/Name", "Security"),
                placement("host", "EventSource/Device/HostName", "Security"),
                placement("own", "EventSource/Device/IPAddress", "Integration")));
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", new ArrayList<>(List.of(
                new LinkedHashMap<>(Map.of("path", "EventSource/Client/Name", "field", "app")))));

        final Map<String, Object> applied = SourceNotes.applyToDraft(mapping, List.of("client", "host", "own",
                "app"), Map.of(), notes, null);

        // The path is the draft's guess for another field already: left to it, not offered over it.
        assertThat(JsonValues.maps(mapping.get("common"))).extracting(entry -> entry.get("field") + " "
                                                                          + entry.get("path"))
                .containsExactly("app EventSource/Client/Name", "host EventSource/Device/Name");
        assertThat(JsonValues.strings(applied.get("fields"))).containsExactly("host -> EventSource/Device/Name");

        mapping.put("common", new ArrayList<>());
        final Map<String, Object> offered = SourceNotes.applyToDraft(mapping, List.of("client", "own"), Map.of(),
                notes, null);
        assertThat(JsonValues.strings(offered.get("fields")))
                .containsExactly("client -> EventSource/Client/Name (as another source type group placed it)");
    }

    @Test
    void aCataloguedDraftsRuleTakesAnotherGroupsPlacementUnlessItsEventTypeReadsTheField() {
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put(GroupCatalogues.VIEW_GROUP, "Integration");
        notes.put(FieldPlacements.KEY, List.of(placement("user", "EventDetail/Authenticate/User/Id", "Security")));
        notes.put(SourceNotes.EVENT_TYPES, List.of(
                type("Authenticate-Logon", "confirmed", "Authenticate", List.of()),
                type("Authenticate-Logoff", "confirmed", "Authenticate", List.of(Map.of("path", "User/Name",
                        "field", "user")))));
        notes.put(SourceNotes.CATCH_ALL, Map.of("status", "confirmed"));
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "json");
        mapping.put("common", new ArrayList<>());

        SourceNotes.applyToDraft(mapping, List.of("action", "user"), Map.of("action", List.of(
                "Authenticate-Logon", "Authenticate-Logoff"), "user", List.of("jo")), notes, null);

        final Map<String, List<String>> written = new LinkedHashMap<>();
        JsonValues.maps(mapping.get("events")).forEach(rule -> written.put(String.valueOf(rule.get("name")),
                JsonValues.maps(rule.get("fields")).stream()
                        .filter(field -> "user".equals(field.get("field")))
                        .map(field -> String.valueOf(field.get("path")))
                        .toList()));
        assertThat(written).containsEntry("authenticate_logon", List.of("EventDetail/Authenticate/User/Id"))
                .containsEntry("authenticate_logoff", List.of("EventDetail/Authenticate/User/Name"));
        assertThat(mapping.toString()).doesNotContain(FieldPlacements.OFFERED);
    }

    private static Map<String, Object> placement(final String field, final String path, final String... groups) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("field", field);
        out.put("path", path);
        out.put("groups", List.of(groups));
        return out;
    }

    private static Catalogue catalogue(final Map<?, ?>... types) {
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put(SourceNotes.EVENT_TYPES, List.of(types));
        return SourceNotes.catalogue(notes);
    }

    private static Map<String, Object> type(final String typeId,
                                            final String status,
                                            final String detail,
                                            final List<Map<String, Object>> placements) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("event_detail", detail);
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", typeId)))));
        type.put("status", status);
        type.put("placements", placements);
        return type;
    }
}
