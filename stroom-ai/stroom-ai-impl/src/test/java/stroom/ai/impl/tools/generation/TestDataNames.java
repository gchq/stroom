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
