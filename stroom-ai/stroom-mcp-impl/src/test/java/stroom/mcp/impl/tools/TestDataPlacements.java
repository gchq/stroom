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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.validation.EventSchema;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The fields a draft carries as Data, beside the schema elements that could hold them. Seen in testing: Netskope's
/// Network/Connect events carried a city, coordinates, a rule name, a URL, an HTTP method and a status code as Data
/// until the user asked for them to be mapped.
class TestDataPlacements {

    private static final EventSchema SCHEMA = schema();

    @Test
    void eachRulesDataIsListedBesideTheElementsOfEventSourceAndItsAction() {
        final Map<String, Object> mapping = Map.of(
                "common", List.of(Map.of("path", "EventSource/Device/Data", "data_name", "city", "field", "city")),
                "events", List.of(
                        Map.of("name", "connect", "fields", List.of(
                                // Every rule writes its TypeId first (found in review: taken as the action).
                                Map.of("path", "EventDetail/TypeId", "value", "Connect"),
                                Map.of("path", "EventDetail/Network/Network/Destination/HostName", "field", "host"),
                                Map.of("path", "EventDetail/Network/Network/Data", "data_name", "url", "field",
                                        "url"),
                                Map.of("path", "EventDetail/Network/Network/Data", "data_name", "status", "field",
                                        "status"))),
                        Map.of("name", "other", "fields", List.of(
                                Map.of("path", "EventDetail/Unknown/Data", "data_name", "x", "field", "x")))));

        final Map<String, Object> placement = DataPlacements.of(mapping, SCHEMA);

        assertThat(JsonValues.strings(placement.get("event_source"))).anySatisfy(path -> assertThat(path)
                .endsWith("Location/City")).noneSatisfy(path -> assertThat(path).endsWith("Data"));
        final List<Map<String, Object>> rules = JsonValues.maps(placement.get("rules"));
        // The rule writing Unknown has nothing to place (2026-12-14).
        assertThat(rules).extracting(rule -> (Object) rule.get("rules")).containsExactly(List.of("common"),
                List.of("connect"));
        assertThat(rules.get(0)).doesNotContainKey("action");
        assertThat(rules.get(1)).containsEntry("data", List.of("url", "status")).containsEntry("action", "Network");
        final Map<String, Object> elements = JsonValues.map(placement.get("action_elements"));
        assertThat(elements).containsOnlyKeys("Network");
        assertThat(JsonValues.strings(elements.get("Network"))).isNotEmpty()
                .noneSatisfy(path -> assertThat(path).endsWith("Data"));
    }

    // Decided by the user 2026-12-14: the compact data lists (MappingCompaction) were never read, so a flat source's
    // fields kept as Data were next to never offered (3 of some 300 a rule).
    @Test
    void theFieldsARulesCompactDataListKeepsAsDataAreOffered() {
        final Map<String, Object> mapping = Map.of("events", List.of(Map.of("name", "logon",
                "fields", List.of(Map.of("path", "EventDetail/TypeId", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Action", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "DevicePropertiesOS", "field",
                                "DeviceProperties.OS")),
                "data", List.of("ClientIP", "UserAgent"))));

        final List<Map<String, Object>> rules = JsonValues.maps(DataPlacements.of(mapping, SCHEMA).get("rules"));

        assertThat(rules).singleElement().satisfies(rule -> assertThat(rule.get("data"))
                .isEqualTo(List.of("DevicePropertiesOS", "ClientIP", "UserAgent")));
    }

    @Test
    void rulesKeepingTheSameDataAsTheSameActionElementShareOneEntryAndTheCatchAllIsLeftOut() {
        final Map<String, Object> mapping = Map.of("events", List.of(
                rule("one", "a", "b"), rule("two", "a", "b"), rule("three", "c"),
                Map.of("name", "uncatalogued", "catch_all", true, "fields", List.of(
                        Map.of("path", "EventDetail/TypeId", "value", "Unknown"),
                        Map.of("path", "EventDetail/Process/Data", "data_name", "z", "field", "z")))));

        final List<Map<String, Object>> rules = JsonValues.maps(DataPlacements.of(mapping, SCHEMA).get("rules"));

        assertThat(rules).containsExactly(
                Map.of("rules", List.of("one", "two"), "action", "Process", "data", List.of("a", "b")),
                Map.of("rules", List.of("three"), "action", "Process", "data", List.of("c")));
    }

    // Decided 2026-12-15 (Haiku eval case 141): for View, Delete and Move, the first 80 leaves were the first object's
    // classification, groups, permissions, tags and the objects it holds, so Folder, File and Email never showed.
    @ParameterizedTest
    @CsvSource({"View,", "Delete,", "Move,Source/"})
    void theActionsOwnObjectsAreListedBeforeWhatDecoratesThem(final String action, final String side) {
        final String at = side == null
                ? ""
                : side;
        final Map<String, Object> mapping = Map.of("events", List.of(Map.of("name", "it",
                "fields", List.of(Map.of("path", "EventDetail/TypeId", "value", "it"),
                        Map.of("path", "EventDetail/" + action + "/" + at + "File/Path", "field", "path"),
                        Map.of("path", "EventDetail/" + action + "/Data", "data_name", "folder", "field",
                                "folder")))));

        final List<String> elements = JsonValues.strings(JsonValues.map(DataPlacements.of(mapping, SCHEMA)
                .get("action_elements")).get(action));

        assertThat(elements).hasSizeLessThanOrEqualTo(80)
                .contains(at + "Folder/Path", at + "File/Path", at + "Email/Subject")
                .noneSatisfy(path -> assertThat(path).endsWith("Data"));
        // The objects' own leaves first, what decorates them (their classification, an Email's From...) after.
        final int firstShared = firstIndex(elements, "/Classification/");
        assertThat(elements.indexOf(at + "Folder/Path")).isLessThan(firstShared < 0
                ? elements.size()
                : firstShared);
    }

    // Decided by the user 2026-12-15: View's 18 object types each listed the same base leaves (Type, Id, Name...), so
    // User and Object, and Move's Destination, fell past the 80. The leaves every object type holds by the same
    // relative path are listed once, under a * step, and each object type lists only its own.
    @ParameterizedTest
    @CsvSource({"View,,true", "Move,Source/,true", "Move,Destination/,false"})
    void theLeavesEveryObjectTypeHoldsAreListedOnceSoTheLaterObjectTypesFit(final String action,
                                                                             final String side,
                                                                             final boolean ownLeavesFit) {
        final String at = side == null
                ? ""
                : side;
        final Map<String, Object> placement = DataPlacements.of(dataOf(action), SCHEMA);
        final List<String> elements = JsonValues.strings(JsonValues.map(placement.get("action_elements"))
                .get(action));

        assertThat(elements).hasSizeLessThanOrEqualTo(80)
                .contains(at + "*/Id", at + "*/Name", at + "*/Description")
                .doesNotContain(at + "Folder/Id", at + "User/Id", at + "Object/Id")
                .doesNotHaveDuplicates();
        // Each object type the * stands for is named, Object (with no leaves of its own) and User among them.
        final Map<String, Object> types = JsonValues.map(JsonValues.map(placement.get("object_types")).get(action));
        assertThat(JsonValues.strings(types.get(at + "*"))).contains("Folder", "File", "Email", "User", "Object");
        assertThat(placement).containsEntry("each_object", DataPlacements.EACH_OBJECT_NOTE);
        if (ownLeavesFit) {
            // Listed where the first object type is, the shared ones before each object type's own.
            assertThat(elements).contains(at + "Folder/Path", at + "Email/Subject", at + "User/EmailAddress");
            assertThat(elements.indexOf(at + "*/Id")).isLessThan(elements.indexOf(at + "Folder/Path"));
        }
    }

    @Test
    void aRootWithoutObjectTypesListsNoStarStep() {
        final Map<String, Object> placement = DataPlacements.of(dataOf("Authenticate"), SCHEMA);

        assertThat(JsonValues.strings(placement.get("event_source"))).isNotEmpty()
                .noneSatisfy(path -> assertThat(path).contains("*"));
        assertThat(JsonValues.strings(JsonValues.map(placement.get("action_elements")).get("Authenticate")))
                .isNotEmpty()
                .noneSatisfy(path -> assertThat(path).contains("*"));
        assertThat(placement).doesNotContainKeys("object_types", "each_object");
    }

    // A draft's page (draft_translation_mapping event_types=, 2026-12-15) leaves out EventSource's elements, the same
    // for every event type; the object types its * steps stand for go with them (found merging it with the shared
    // leaves, which name EventSource as a root of object_types).
    @Test
    void withoutEventSourceLeavesOutItsElementsAndTheirObjectTypes() {
        final Map<String, Object> placement = new LinkedHashMap<>();
        placement.put("event_source", List.of("Device/HostName", "*/Id"));
        placement.put("action_elements", Map.of("View", List.of("*/Id")));
        placement.put("object_types", Map.of("EventSource", Map.of("*", List.of("Device")),
                "View", Map.of("*", List.of("Folder", "File"))));
        placement.put("each_object", DataPlacements.EACH_OBJECT_NOTE);
        placement.put("rules", List.of(Map.of("rules", List.of("view"))));

        final Map<String, Object> page = DataPlacements.withoutEventSource(placement);

        assertThat(page).doesNotContainKey("event_source")
                .containsEntry("each_object", DataPlacements.EACH_OBJECT_NOTE)
                .containsEntry("action_elements", placement.get("action_elements"))
                .containsEntry("rules", placement.get("rules"));
        assertThat(JsonValues.map(page.get("object_types"))).containsOnlyKeys("View");
        // The placement given is left as it was.
        assertThat(placement).containsKey("event_source");
    }

    @Test
    void withoutEventSourceDropsTheObjectTypesNoteWhereOnlyEventSourceHadObjectTypes() {
        final Map<String, Object> placement = new LinkedHashMap<>();
        placement.put("event_source", List.of("*/Id"));
        placement.put("action_elements", Map.of("Authenticate", List.of("User/Id")));
        placement.put("object_types", Map.of("EventSource", Map.of("*", List.of("Device"))));
        placement.put("each_object", DataPlacements.EACH_OBJECT_NOTE);
        placement.put("rules", List.of(Map.of("rules", List.of("logon"))));

        assertThat(DataPlacements.withoutEventSource(placement))
                .doesNotContainKeys("event_source", "object_types", "each_object")
                .containsKeys("action_elements", "rules");
    }

    @Test
    void withoutEventSourceOfAPlacementWithoutObjectTypesAddsNone() {
        final Map<String, Object> placement = new LinkedHashMap<>();
        placement.put("event_source", List.of("Device/HostName"));
        placement.put("rules", List.of(Map.of("rules", List.of("logon"))));

        assertThat(DataPlacements.withoutEventSource(placement)).containsOnlyKeys("rules");
    }

    @Test
    void aDraftCarryingNoDataNeedsNoPlacing() {
        final Map<String, Object> mapping = Map.of("common", List.of(), "events", List.of(Map.of("name", "logon",
                "fields", List.of(Map.of("path", "EventDetail/Authenticate/Action", "value", "Logon")))));

        assertThat(DataPlacements.of(mapping, SCHEMA)).isEmpty();
    }

    private static int firstIndex(final List<String> paths, final String part) {
        for (int i = 0; i < paths.size(); i++) {
            if (paths.get(i).contains(part)) {
                return i;
            }
        }
        return -1;
    }

    private static EventSchema schema() {
        try (final InputStream in = TestDataPlacements.class.getResourceAsStream("event-logging-v4.1.0.xsd")) {
            return EventSchema.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // A rule keeping a field as Data of an action element.
    private static Map<String, Object> dataOf(final String action) {
        return Map.of("events", List.of(Map.of("name", "it",
                "fields", List.of(Map.of("path", "EventDetail/TypeId", "value", "it"),
                        Map.of("path", "EventDetail/" + action + "/Data", "data_name", "user", "field", "user")))));
    }

    // A rule writing Process, its fields kept as Data in its compact data list.
    private static Map<String, Object> rule(final String name, final String... data) {
        return Map.of("name", name, "fields", List.of(Map.of("path", "EventDetail/TypeId", "value", name),
                Map.of("path", "EventDetail/Process/Action", "value", "Execute")), "data", List.of(data));
    }
}
