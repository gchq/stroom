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

package stroom.ai.impl;

import stroom.ai.impl.memory.AiMemoryService;
import stroom.ai.impl.tools.BuiltInTools;
import stroom.ai.shared.AiToolAccess;
import stroom.ai.shared.AiToolCategory;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestReadOnlyCalls {

    private static final String PROMPT = "system\n\n" + AiMemoryService.GUIDANCE + "\n\n### User memory\n- x";
    private static final String READ = "{\"command\":\"read\",\"path\":\"/memories/a.md\"}";
    private static final String WRITE = "{\"command\":\"write\",\"path\":\"/memories/a.md\",\"content\":\"x\"}";

    private final BuiltInTools builtInTools = Mockito.mock(BuiltInTools.class);

    @BeforeEach
    void setUp() {
        Mockito.when(builtInTools.category("memory")).thenReturn(Optional.of(AiToolCategory.CORE));
        Mockito.when(builtInTools.category("a_server_tool")).thenReturn(Optional.empty());
        Mockito.when(builtInTools.isReadOnlyCall("memory", READ)).thenReturn(true);
        Mockito.when(builtInTools.isReadOnlyCall("memory", WRITE)).thenReturn(false);
    }

    @Test
    void aCallThatChangesSomethingIsRefusedOnlyInAReadOnlyMode() {
        assertThat(ReadOnlyCalls.callRefusal(true, builtInTools, call("memory", WRITE)))
                .isEqualTo(ReadOnlyCalls.CALL_REFUSAL);
        assertThat(ReadOnlyCalls.callRefusal(true, builtInTools, call("memory", READ))).isNull();
        assertThat(ReadOnlyCalls.callRefusal(false, builtInTools, call("memory", WRITE))).isNull();
        // A server's tool is offered in a read-only mode only if it only reads, so isn't refused here.
        assertThat(ReadOnlyCalls.callRefusal(true, builtInTools, call("a_server_tool", "{}"))).isNull();
    }

    @Test
    void theMemoryGuidanceMatchesTheToolAsOffered() {
        final Set<String> withMemory = Set.of("memory", "ls");

        assertThat(ReadOnlyCalls.withMemoryGuidance(PROMPT, withMemory, false, ToolGrants.all(), builtInTools))
                .isEqualTo(PROMPT);
        // Ask or Plan mode.
        assertThat(ReadOnlyCalls.withMemoryGuidance(PROMPT, withMemory, true, ToolGrants.all(), builtInTools))
                .contains(AiMemoryService.READ_ONLY_GUIDANCE)
                .doesNotContain("plan.md")
                .endsWith("### User memory\n- x");
        // A tool policy that grants memory's category only for reading.
        final ToolGrants readOnlyCore = new ToolGrants(Map.of(AiToolCategory.CORE, AiToolAccess.READ_ONLY));
        assertThat(ReadOnlyCalls.withMemoryGuidance(PROMPT, withMemory, false, readOnlyCore, builtInTools))
                .contains(AiMemoryService.READ_ONLY_GUIDANCE);
        // Not offered at all (e.g. a policy that doesn't grant its category).
        assertThat(ReadOnlyCalls.withMemoryGuidance(PROMPT, Set.of("ls"), false, ToolGrants.all(), builtInTools))
                .contains(AiMemoryService.NOTES_GUIDANCE)
                .doesNotContain("memory tool");
    }

    private static ToolExecutionRequest call(final String name, final String arguments) {
        return ToolExecutionRequest.builder()
                .id("1")
                .name(name)
                .arguments(arguments)
                .build();
    }
}
