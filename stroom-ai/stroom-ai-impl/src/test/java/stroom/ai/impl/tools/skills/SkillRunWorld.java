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

package stroom.ai.impl.tools.skills;

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.CurrentToolGrants;
import stroom.ai.impl.ToolConsent;
import stroom.ai.impl.ToolConsentGate;
import stroom.ai.impl.ToolGrants;
import stroom.ai.impl.tools.BuiltInTools;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCallGuard;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.ChatWorkspace.Entry;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;

import org.mockito.Mockito;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;

/// A world for testing `run_skill` and its steps' calls: an in-memory workspace for one chat, fake tools of
/// Stroom's own (registered as built-in tools), the user's tool policies, the chat's consent rules and the audit
/// log as mocks.
final class SkillRunWorld {

    static final int CHAT_ID = 7;

    final Path dir;
    final Map<String, String> files = new TreeMap<>();
    final ChatWorkspace chatWorkspace;
    final CurrentToolGrants grants = Mockito.mock(CurrentToolGrants.class);
    final ToolConsentGate consentGate = Mockito.mock(ToolConsentGate.class);
    final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    final List<String> calls = new ArrayList<>();
    final List<StroomTool> tools = new ArrayList<>();
    BuiltInTools builtInTools;

    SkillRunWorld(final Path dir) {
        this.dir = dir;
        this.chatWorkspace = memoryWorkspace();
        Mockito.when(grants.forCurrentUser()).thenReturn(ToolGrants.all());
        Mockito.when(consentGate.checkCall(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.anyBoolean())).thenReturn(ToolConsent.Verdict.RUN);
    }

    /// @param name     The tool's name.
    /// @param readOnly True if it only reads.
    /// @param work     What it does.
    /// @return This world.
    SkillRunWorld tool(final String name,
                       final boolean readOnly,
                       final BiFunction<ToolCall, ToolCallContext, ToolResult> work) {
        tools.add(new FakeTool(name, readOnly, false, work));
        builtInTools = null;
        return this;
    }

    /// @param name The tool's name, one only for the chat.
    /// @return This world.
    SkillRunWorld chatOnlyTool(final String name) {
        tools.add(new FakeTool(name, true, true, (call, context) -> ToolResult.text("ran")));
        builtInTools = null;
        return this;
    }

    /// @return The step calls, through this world's tools and mocks.
    SkillStepCalls stepCalls() {
        return new SkillStepCalls(this::builtIns, () -> auditLog, new ToolCallGuard(), grants, consentGate);
    }

    BuiltInTools builtIns() {
        if (builtInTools == null) {
            builtInTools = new BuiltInTools(Set.copyOf(tools), ToolCalls.chatContexts(chatWorkspace));
        }
        return builtInTools;
    }

    /// @return A session workspace of the chat.
    SessionWorkspace workspace() {
        return new SessionWorkspace(chatWorkspace, CHAT_ID);
    }

    /// @return The context of a call over MCP, with the chat's workspace, where no form can be shown.
    ToolCallContext mcp() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .workspace(workspace())
                .build();
    }

    /// @param path    A workspace file's path.
    /// @param content Its content.
    void put(final String path, final String content) {
        files.put(WorkspacePath.parse(path).path(), content);
    }

    /// @param prefix A path's start.
    /// @return The files whose path starts with it.
    List<String> filesUnder(final String prefix) {
        return files.keySet().stream().filter(path -> path.startsWith(prefix)).toList();
    }

    // A workspace held in the map of files.
    private ChatWorkspace memoryWorkspace() {
        final ChatWorkspace workspace = Mockito.mock(ChatWorkspace.class);
        Mockito.when(workspace.write(Mockito.anyInt(), Mockito.any(WorkspacePath.class), Mockito.any(String.class),
                Mockito.nullable(String.class))).thenAnswer(invocation -> {
                    files.put(invocation.<WorkspacePath>getArgument(1).path(), invocation.getArgument(2));
                    return 1;
                });
        Mockito.when(workspace.write(Mockito.anyInt(), Mockito.any(WorkspacePath.class), Mockito.any(Path.class),
                Mockito.nullable(String.class))).thenAnswer(invocation -> {
                    files.put(invocation.<WorkspacePath>getArgument(1).path(),
                            Files.readString(invocation.getArgument(2), StandardCharsets.UTF_8));
                    return 1;
                });
        Mockito.when(workspace.find(Mockito.anyInt(), Mockito.any(WorkspacePath.class))).thenAnswer(invocation ->
                files.containsKey(invocation.<WorkspacePath>getArgument(1).path())
                        ? Optional.of(1)
                        : Optional.empty());
        Mockito.when(workspace.list(Mockito.anyInt(), Mockito.any(WorkspacePath.class))).thenAnswer(invocation -> {
            final WorkspacePath under = invocation.getArgument(1);
            return files.entrySet().stream()
                    .filter(file -> under.contains(WorkspacePath.parse(file.getKey())))
                    .map(file -> new Entry(WorkspacePath.parse(file.getKey()), file.getValue().length(), null))
                    .toList();
        });
        Mockito.when(workspace.localFile(Mockito.anyInt(), Mockito.any(WorkspacePath.class))).thenAnswer(
                invocation -> {
                    final Path file = Files.createTempFile(dir, "file", ".tmp");
                    Files.writeString(file, files.get(invocation.<WorkspacePath>getArgument(1).path()),
                            StandardCharsets.UTF_8);
                    return file;
                });
        Mockito.when(workspace.readLines(Mockito.anyInt(), Mockito.any(WorkspacePath.class), Mockito.anyLong(),
                Mockito.anyInt())).thenAnswer(invocation -> files.get(invocation.<WorkspacePath>getArgument(1)
                        .path()).lines().skip(invocation.<Long>getArgument(2)).limit(invocation.<Integer>getArgument(3))
                .toList());
        Mockito.when(workspace.tempFile()).thenAnswer(invocation -> {
            try {
                return Files.createTempFile(dir, "temp", ".tmp");
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        return workspace;
    }


    // --------------------------------------------------------------------------------


    // One of Stroom's own tools, faked: every argument a string it declares, so the guard keeps them.
    private final class FakeTool implements StroomTool {

        private final String name;
        private final boolean readOnly;
        private final boolean chatOnly;
        private final BiFunction<ToolCall, ToolCallContext, ToolResult> work;

        private FakeTool(final String name,
                         final boolean readOnly,
                         final boolean chatOnly,
                         final BiFunction<ToolCall, ToolCallContext, ToolResult> work) {
            this.name = name;
            this.readOnly = readOnly;
            this.chatOnly = chatOnly;
            this.work = work;
        }

        @Override
        public ToolDefinition definition() {
            return ToolDefinition.builder()
                    .name(name)
                    .description("A fake " + name + ".")
                    .parameters(ObjectSchema.builder()
                            .addStringProperty("index", "An index.")
                            .addStringProperty("person", "A person.")
                            .addStringProperty("days", "Days.")
                            .addStringProperty("path", "A path.")
                            .build())
                    .build();
        }

        @Override
        public ToolResult execute(final ToolCall call, final ToolCallContext context) {
            calls.add(name + " " + call.arguments());
            return work.apply(call, context);
        }

        @Override
        public AiToolCategory category() {
            return AiToolCategory.SEARCH;
        }

        @Override
        public boolean isReadOnly() {
            return readOnly;
        }

        @Override
        public boolean isChatOnly() {
            return chatOnly;
        }
    }
}
