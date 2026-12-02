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

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDataNames {

    @Test
    void aDataIsNamedByTheItemItsFieldHolds() {
        assertThat(DataNames.itemName("EventData/Data[@Name='TargetUserName']")).isEqualTo("TargetUserName");
        assertThat(DataNames.itemName("event.EventData/EventData/Data[@Name=\"LogonType\"]")).isEqualTo("LogonType");
        assertThat(DataNames.itemName("System/Provider/@Name")).isEqualTo("Name");
        assertThat(DataNames.itemName("Root/Op/@*:kind")).isEqualTo("kind");
        assertThat(DataNames.itemName("payload//User")).isEqualTo("User");
        assertThat(DataNames.itemName("*:Root/*:Msg")).isEqualTo("Msg");
        // A name and a JSON key are names already.
        assertThat(DataNames.itemName("payload.op")).isEqualTo("payload.op");
        assertThat(DataNames.itemName("src_ip")).isEqualTo("src_ip");
        assertThat(DataNames.itemName(null)).isNull();
        assertThat(DataNames.itemName("labels['app.kubernetes.io/name']")).isEqualTo("app.kubernetes.io/name");
        // A key value no name holds as it is.
        assertThat(DataNames.itemName("EventData/Data[@Name='a/b']")).isEqualTo("a_b");
    }

    @Test
    void itemsNamedAlikeAreToldApartByTheStepsBeforeThem() {
        final Map<String, String> names = DataNames.itemNames(List.of("Root/User", "Root/Target/User", "Root/Ip",
                "payload.op"));

        assertThat(names).containsEntry("Root/User", "Root.User").containsEntry("Root/Target/User", "Target.User")
                .containsEntry("Root/Ip", "Ip").containsEntry("payload.op", "payload.op");
    }

    @Test
    void anItemsNameDropsItsLeadingUnderscores() {
        // Stroom's Elasticsearch indexing drops any key starting with _ (decided by the user 2026-12-02).
        assertThat(DataNames.itemName("_type")).isEqualTo("type");
        assertThat(DataNames.itemName("__meta_")).isEqualTo("meta_");
        assertThat(DataNames.itemName("payload/_source/@_id")).isEqualTo("id");
        assertThat(DataNames.itemName("labels['_hidden']")).isEqualTo("hidden");
        assertThat(DataNames.itemName("EventData/Data[@Name='_Level']")).isEqualTo("Level");
        // A name of underscores only keeps a safe one.
        assertThat(DataNames.itemName("_")).isEqualTo("unnamed");
        assertThat(DataNames.itemName("___")).isEqualTo("unnamed");
    }

    @Test
    void itemsNamedAlikeOnceTheirUnderscoresAreDroppedAreToldApart() {
        final Map<String, String> names = DataNames.itemNames(List.of("_id", "id", "Root/_x", "Other/x", "_",
                "__"));

        // By the steps before them where they differ; else the one named so already keeps it and the others are
        // numbered in order.
        assertThat(names).containsEntry("id", "id").containsEntry("_id", "id_2")
                .containsEntry("Root/_x", "Root.x").containsEntry("Other/x", "Other.x")
                .containsEntry("_", "unnamed").containsEntry("__", "unnamed_2");
    }

    @Test
    void aDataNameDropsItsLeadingUnderscoresOnly() {
        assertThat(DataNames.dataName("_type")).isEqualTo("type");
        assertThat(DataNames.dataName("__type_")).isEqualTo("type_");
        assertThat(DataNames.dataName("a_b")).isEqualTo("a_b");
        assertThat(DataNames.dataName("_")).isEqualTo(DataNames.UNNAMED);
        assertThat(DataNames.dataName("")).isEmpty();
        assertThat(DataNames.dataName(null)).isNull();
    }

    @Test
    void aNameDroppingMakesLikeAnotherOfItsElementIsNumbered() {
        final List<String> names = List.of("_type", "type", "__", "_", "_type", "__type", "unnamed_x");

        assertThat(List.of(0, 1, 2, 3, 4, 5, 6).stream().map(at -> DataNames.inElement(names, at)).toList())
                // The name already so keeps it; each other source name numbered in order, the same one alike.
                .containsExactly("type_2", "type", "unnamed", "unnamed_2", "type_2", "type_3", "unnamed_x");
        assertThat(DataNames.inElement(List.of("_a"), 0)).isEqualTo("a");
    }

    @Test
    void theNoteSaysWhichNamesWereChanged() {
        final Map<String, Object> mapping = Map.of("events", List.of(Map.of("fields", List.of(
                Map.of("path", "EventDetail/Data", "data_name", "_type", "field", "x"),
                Map.of("path", "EventDetail/Data", "data_name", "index", "field", "_index"),
                Map.of("path", "EventDetail/Data", "data_name", "kept", "field", "kept"),
                Map.of("path", "EventDetail/Data", "data_name", "a", "data_parent", "_meta", "field", "a")))),
                "pairs", List.of(Map.of("field", "body", "style", "equals", "keys", List.of("_rule", "user"))));

        final String note = DataNames.renamedNote(mapping);

        assertThat(note).contains("without leading underscores").contains("'_type' -> 'type'")
                .contains("'_index' -> 'index'").contains("'_meta' -> 'meta'").contains("'_rule' -> 'rule'")
                .doesNotContain("kept").doesNotContain("user");
        assertThat(DataNames.renamedNote(Map.of("events", List.of()))).isNull();
        assertThat(DataNames.renamedNote(null)).isNull();
    }

    @Test
    void theMappingDropsADataNamesLeadingUnderscores() {
        final Map<String, Object> mapping = Map.of("input", "json", "events", List.of(Map.of(
                "name", "logon", "fields", List.of(
                        Map.of("path", "EventTime/TimeCreated", "field", "time"),
                        Map.of("path", "EventDetail/TypeId", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Action", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "_type", "field", "_type"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "type", "field", "type"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "_level", "field", "_level"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "__", "field", "x")))));

        final TranslationMapping parsed = TranslationMapping.fromJson(mapping);

        assertThat(parsed.events().getFirst().fields().stream()
                .filter(entry -> entry.dataName() != null)
                .map(FieldMapping::dataName)
                .toList()).containsExactly("type_2", "type", "level", "unnamed");
    }

    @Test
    void aSelectorLikeDataNameIsRefusedWithTheItemsName() {
        for (final String selector : List.of("EventData/Data/@Name", "@Name", "Data[@Name='X']", "count(x)", "a*",
                "payload//User")) {
            assertThat(DataNames.selectorLike(selector)).as(selector).isTrue();
        }
        assertThat(DataNames.selectorLike("TargetUserName")).isFalse();
        assertThat(DataNames.selectorLike("payload.op")).isFalse();
        assertThat(DataNames.problem("EventDetail/Authenticate/Data", "EventData/Data[@Name='TargetUserName']",
                "EventData/Data[@Name='TargetUserName']"))
                .contains("reads like a path or selector").contains("'TargetUserName'");
        assertThat(DataNames.problem("EventDetail/Authenticate/Data", "TargetUserName", null)).isNull();
        // A JSON key its field names in brackets is the key's own spelling, not a selector.
        assertThat(DataNames.problem("EventDetail/Authenticate/Data", "app.kubernetes.io/name",
                "labels['app.kubernetes.io/name']")).isNull();
        assertThat(DataNames.problem("EventDetail/Authenticate/Data", "app.kubernetes.io/name", "labels.app"))
                .isNotNull();
    }

    @Test
    void theMappingRefusesASelectorLikeDataName() {
        final Map<String, Object> mapping = Map.of("input", "xml", "record", "Event", "events", List.of(Map.of(
                "name", "logon", "fields", List.of(
                        Map.of("path", "EventTime/TimeCreated", "field", "System/TimeCreated/@SystemTime"),
                        Map.of("path", "EventDetail/TypeId", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Action", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "EventData/Data/@Name",
                                "field", "EventData/Data/@Name")))));

        assertThatThrownBy(() -> TranslationMapping.fromJson(mapping))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("data_name 'EventData/Data/@Name' reads like a path or selector")
                .hasMessageContaining("data_name 'Name'");
    }
}
