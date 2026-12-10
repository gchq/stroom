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
import stroom.ai.impl.tools.instructions.MemoryTool;
import stroom.ai.shared.AiToolCategory;

import dev.langchain4j.agent.tool.ToolExecutionRequest;

import java.util.Optional;
import java.util.Set;

/// The tools a chat's run offers only for their calls that only read: in a read-only mode (Ask or Plan), a built-in
/// tool with some calls that only read (memory's list and read), and under a read-only tool policy, the tools of its
/// category. Their other calls are refused.
final class ReadOnlyCalls {

    static final String CALL_REFUSAL = "Not run: in Ask and Plan modes only calls that cannot change anything "
                                       + "are made, and this call would change something. Tell the user, who can "
                                       + "switch the chat to Agent mode.";

    private ReadOnlyCalls() {
    }

    /// @param readOnlyMode True if the chat is in a read-only mode.
    /// @param builtInTools The built-in tools.
    /// @param toolRequest  The call.
    /// @return Why the chat's mode doesn't allow the call, or null if it does (or it isn't a built-in tool's).
    static String callRefusal(final boolean readOnlyMode,
                              final BuiltInTools builtInTools,
                              final ToolExecutionRequest toolRequest) {
        if (!readOnlyMode
            || builtInTools.category(toolRequest.name()).isEmpty()
            || builtInTools.isReadOnlyCall(toolRequest.name(), toolRequest.arguments())) {
            return null;
        }
        return CALL_REFUSAL;
    }

    /// Makes what a system prompt says about memory match the memory tool as a run offers it: not at all, only for
    /// reading (in a read-only mode, or under a read-only tool policy), or for reading and changing.
    ///
    /// @param systemPrompt The system prompt.
    /// @param offered      The names of the built-in tools the run offers.
    /// @param readOnlyMode True if the chat is in a read-only mode.
    /// @param grants       What the user's tool policies grant.
    /// @param builtInTools The built-in tools.
    /// @return The system prompt, with the guidance on memory to match.
    static String withMemoryGuidance(final String systemPrompt,
                                     final Set<String> offered,
                                     final boolean readOnlyMode,
                                     final ToolGrants grants,
                                     final BuiltInTools builtInTools) {
        final boolean canRead = offered.contains(MemoryTool.NAME);
        final boolean canChange = canRead
                                  && !readOnlyMode
                                  && builtInTools.category(MemoryTool.NAME)
                                          .map(category -> grants.allowsCall(category, false))
                                          .orElse(true);
        return AiMemoryService.withGuidanceFor(systemPrompt, canRead, canChange);
    }

    /// @return Why the user's tool policies don't allow the call, or null if they do (or it isn't one of Stroom's
    /// tools or a server's, e.g. a tool that turns on a group).
    static String policyRefusal(final ToolGrants grants,
                                final BuiltInTools builtInTools,
                                final McpToolset toolset,
                                final ToolExecutionRequest toolRequest) {
        final String name = toolRequest.name();
        final AiToolCategory category;
        final boolean readOnlyCall;
        final Optional<AiToolCategory> builtInCategory = builtInTools.category(name);
        if (builtInCategory.isPresent()) {
            category = builtInCategory.get();
            readOnlyCall = builtInTools.isReadOnlyCall(name, toolRequest.arguments());
        } else if (toolset != null && toolset.toolInfo(name).isPresent()) {
            category = toolset.category(name);
            readOnlyCall = toolset.isReadOnly(name);
        } else {
            return null;
        }
        if (grants.allowsCall(category, readOnlyCall)) {
            return null;
        }
        return grants.access(category).isPresent()
                ? "Not run: the user's tool policies allow the " + category.getDisplayValue() + " tools only for "
                  + "calls that cannot change anything, and this call would change something. Tell the user, who "
                  + "can ask an administrator for a policy that grants read and write."
                : "Not run: the user's tool policies don't allow " + category.getDisplayValue() + " tools.";
    }
}
