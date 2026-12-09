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

package stroom.ai.impl.tools.validation;

import stroom.ai.impl.tools.ToolRefusal;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// What an event-logging element takes, from the schema: Qwen in VS Code spent twelve minutes writing PowerShell to
/// read the action elements and their children out of the XSD.
class TestEventElements {

    private final HeldSchemas held = new HeldSchemasWorld()
            .hold("file://event-logging-v4.1.0.xsd", "event-logging:3", HeldSchemasWorld.XSD_4_1_0)
            .heldSchemas();

    @Test
    @SuppressWarnings("unchecked")
    void testDescribeEventElementSaysWhatAnElementTakes() {
        final Map<String, Object> detail = EventElements.describe(held, "EventDetail", null, null);
        assertThat(detail.get("path")).isEqualTo("Event/EventDetail");
        assertThat(detail.get("schema_version")).isEqualTo("4.1.0");
        final Map<String, Object> actions = ((List<Map<String, Object>>) detail.get("choices")).stream()
                .filter(choice -> ((List<String>) choice.get("one_of")).contains("Authenticate"))
                .findFirst()
                .orElseThrow();
        assertThat(actions.get("one_required")).isEqualTo(true);
        assertThat((List<String>) actions.get("one_of")).contains("Process", "Unknown", "Network");

        final Map<String, Map<String, Object>> process = children(EventElements.describe(held,
                "EventDetail/Process", null, null));
        assertThat(process.get("Action").get("required")).isEqualTo(true);
        assertThat((List<String>) process.get("Action").get("values")).contains("Execute");
        assertThat(process.get("Type").get("values")).isEqualTo(List.of("OS", "Service", "Application"));
        assertThat(process.get("Command").get("required")).isEqualTo(true);

        final Map<String, Object> leaf = EventElements.describe(held, "EventDetail/Authenticate/Action", null, null);
        assertThat(leaf.get("path")).isEqualTo("Event/EventDetail/Authenticate/Action");
        assertThat((List<String>) leaf.get("values")).contains("Logon");
        assertThat(leaf.get("type")).isEqualTo("string");

        assertThatThrownBy(() -> EventElements.describe(held, "EventDetail/Acess", null, null))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("has no child 'Acess'");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testAChoiceWhoseMembersMayBeMixedIsAnyOf() {
        final Map<String, Object> view = EventElements.describe(held, "EventDetail/View", null, null);
        final Map<String, Object> objects = ((List<Map<String, Object>>) view.get("choices")).getFirst();
        assertThat(objects).doesNotContainKey("one_of");
        assertThat((List<String>) objects.get("any_of")).contains("Object", "Folder");
        assertThat(objects.get("one_required")).isEqualTo(true);
        assertThat(children(view).get("Folder").get("repeatable")).isEqualTo(true);
        assertThat(children(view).get("Outcome")).doesNotContainKey("repeatable");

        final Map<String, Object> network = EventElements.describe(held, "EventDetail/Network", null, null);
        final Map<String, Object> actions = ((List<Map<String, Object>>) network.get("choices")).getFirst();
        assertThat((List<String>) actions.get("one_of")).contains("Connect", "Close");
        assertThat(actions).doesNotContainKey("any_of");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testABranchOfSeveralMembersIsListedAsOne() {
        final Map<String, Object> location = EventElements.describe(held, "EventSource/Device/Location", null,
                null);
        final Map<String, Object> choice = ((List<Map<String, Object>>) location.get("choices")).getFirst();
        assertThat((List<Object>) choice.get("one_of")).containsExactly("Desk", List.of("Rack", "Position"));
        assertThat(choice.get("one_required")).isEqualTo(false);
        // Neither of Rack and Position is required where the branch is taken.
        assertThat(children(location).get("Rack")).doesNotContainKey("required_in_branch");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testAMemberRequiredWithinItsBranchIsSaid() throws Exception {
        final String xsd;
        try (InputStream in = TestEventElements.class.getResourceAsStream(
                "/stroom/ai/impl/tools/generation/event-logging-v3.4.2.xsd")) {
            xsd = new String(Objects.requireNonNull(in).readAllBytes(),
                    StandardCharsets.UTF_8);
        }
        final Map<String, Object> source = EventElements.describe(EventSchema.parse(xsd), "EventSource", "3.4.2");
        final Map<String, Object> choice = ((List<Map<String, Object>>) source.get("choices")).getFirst();
        assertThat((List<Object>) choice.get("one_of")).containsExactly(List.of("Device", "Client", "Server"),
                "Door");
        assertThat(choice.get("one_required")).isEqualTo(true);
        final Map<String, Map<String, Object>> children = children(source);
        assertThat(children.get("Device")).containsEntry("required_in_branch", true).doesNotContainKey("required");
        assertThat(children.get("Client")).doesNotContainKey("required_in_branch");
        // Door is a branch of its own: required where chosen goes without saying.
        assertThat(children.get("Door")).doesNotContainKey("required_in_branch");
    }

    @Test
    void testTheVersionChosenForTheBuildIsUsedWhereNoneIsGiven() {
        assertThatThrownBy(() -> EventElements.describe(held, "EventDetail", null, "3.5.2"))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("Stroom has no XML schema 'file://event-logging-v3.5.2.xsd'");
        assertThat(EventElements.describe(held, "EventDetail", "4.1.0", "3.5.2").get("schema_version"))
                .isEqualTo("4.1.0");
    }

    @Test
    void testAnElementsDescriptionIsTheFirstSentenceOfItsDocumentation() {
        final Map<String, Object> user = EventElements.describe(held, "EventSource/User", null, null);
        assertThat((String) user.get("description")).isNotEmpty().endsWith(".");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> children(final Map<String, Object> described) {
        final Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        for (final Map<String, Object> child : (List<Map<String, Object>>) described.get("children")) {
            byName.put((String) child.get("name"), child);
        }
        return byName;
    }
}
