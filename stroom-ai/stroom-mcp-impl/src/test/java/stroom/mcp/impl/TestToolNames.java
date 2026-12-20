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

package stroom.mcp.impl;

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolName;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class TestToolNames {

    // The names MCP allows a tool, at their longest.
    private static final int MCP_NAME_LIMIT = 64;

    @Test
    void everyToolIsNamedAsItsEntryInTheRegistry() {
        // A definition named otherwise than its ToolName would be called by a name nothing else refers to.
        final List<StroomTool> tools = new EveryTool().tools();

        assertThat(tools).allSatisfy(tool -> {
            assertThat(tool).isInstanceOf(AbstractBuiltInTool.class);
            assertThat(tool.definition().name())
                    .as(tool.getClass().getSimpleName())
                    .isEqualTo(((AbstractBuiltInTool) tool).toolName().id());
        });
    }

    @Test
    void everyEntryIsTheNameOfExactlyOneBoundTool() {
        // An entry no tool has would let code name a tool that isn't there; one two tools share, a clash.
        final List<ToolName> named = new EveryTool().tools().stream()
                .map(tool -> ((AbstractBuiltInTool) tool).toolName())
                .toList();

        assertThat(named).doesNotHaveDuplicates();
        assertThat(named).containsExactlyInAnyOrder(ToolName.values());
    }

    @Test
    void everyNameIsSnakeCaseWithinTheMcpLimit() {
        assertThat(Arrays.stream(ToolName.values()).map(ToolName::id))
                .doesNotHaveDuplicates()
                .allSatisfy(id -> assertThat(id)
                        .matches("[a-z][a-z0-9]*(_[a-z0-9]+)*")
                        .hasSizeLessThanOrEqualTo(MCP_NAME_LIMIT));
    }

    @Test
    void everyEntryIsTheUpperCaseOfItsName() {
        // So the entry a reader sees in code is the name the agent calls.
        assertThat(Arrays.stream(ToolName.values())
                .collect(Collectors.toMap(Function.identity(), ToolName::id)))
                .allSatisfy((entry, id) -> assertThat(entry.name()).isEqualTo(id.toUpperCase()));
    }
}
