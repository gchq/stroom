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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.MappingError;
import stroom.ai.impl.tools.generation.ModelReader;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A way of recognising an event type given in another form: the refusal shows the way it would be (otherwise a
/// local model may make the same wrong call up to 8 times when told only "Input should be a valid dictionary or
/// instance of Way").
class TestWay {

    @Test
    void aConditionsTextIsRefusedWithTheWayItWouldBe() {
        assertThat(refused("evt=logon")).isEqualTo("Input should be a valid dictionary or instance of Way: "
                                                   + Way.SHAPE + ": \"evt=logon\" is {\"when\": [{\"field\": "
                                                   + "\"evt\", \"equals\": \"logon\"}]}");
    }

    @Test
    void aConditionGivenAsAWayIsRefusedWithTheWayItWouldBe() {
        // Read as a way, it had no when, so no conditions: refused only as a way with none.
        assertThat(refused(condition("field", "evt", "equals", "logon")))
                .startsWith("A condition is given where a way is wanted: " + Way.SHAPE)
                .endsWith(" is {\"when\": [{\"field\": \"evt\", \"equals\": \"logon\"}]}");
    }

    @Test
    void aListOfConditionsIsRefusedWithTheWayItWouldBe() {
        assertThat(refused(List.of("evt=logon", condition("field", "user", "present", true))))
                .endsWith(" is {\"when\": [{\"field\": \"evt\", \"equals\": \"logon\"}, {\"field\": \"user\", "
                          + "\"present\": true}]}");
    }

    @Test
    void aValueThatCantBeToldIsRefusedWithTheShapeOnly() {
        assertThat(refused("logon events")).endsWith(": " + Way.SHAPE);
        assertThat(refused(7)).endsWith(": " + Way.SHAPE);
        assertThat(refused(List.of())).endsWith(": " + Way.SHAPE);
    }

    @Test
    void aWayIsStillRead() {
        final ModelReader reader = new ModelReader();

        assertThat(Way.read(reader, Map.of("when", List.of(Map.of("field", "evt", "equals", "logon"))), List.of()))
                .isNotNull();
        assertThat(reader.errors()).isEmpty();
    }

    @Test
    void theExampleIsRecognisedByTheFieldTheCatalogueUsesMost() {
        final List<EventType> types = List.of(
                type("Logon-User", way(equalsTo("evt", "logon"))),
                type("Logoff-User", way(equalsTo("evt", "logoff"), equalsTo("app", "x"))));

        assertThat(Way.example(types)).isEqualTo("recognised_by: [{\"when\": [{\"field\": \"evt\", \"equals\": "
                                                 + "\"<a value its records have>\"}]}]");
        assertThat(Way.example(List.of())).isEqualTo("recognised_by: [{\"when\": [{\"field\": \"<field>\", "
                                                     + "\"equals\": \"<a value its records have>\"}]}]");
    }

    private static String refused(final Object input) {
        final ModelReader reader = new ModelReader();

        assertThat(Way.read(reader, input, List.of())).isNull();
        return reader.errors().stream().map(MappingError::message).findFirst().orElseThrow();
    }

    // A condition's keys in the order given.
    private static Map<String, Object> condition(final String key, final Object value, final String test,
                                                 final Object testValue) {
        final Map<String, Object> condition = new LinkedHashMap<>();
        condition.put(key, value);
        condition.put(test, testValue);
        return condition;
    }

    private static EventType type(final String typeId, final Way... ways) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId)
                .eventDetail("Authenticate")
                .recognisedBy(List.of(ways))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
    }

    private static Way way(final Condition... conditions) {
        return new Way(List.of(conditions), List.of());
    }

    private static Condition equalsTo(final String field, final String value) {
        return Condition.fromJson(Map.of("field", field, "equals", value));
    }
}
