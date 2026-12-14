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

package stroom.ai.impl.tools.instructions;

import stroom.ai.impl.memory.AiMemoryService;
import stroom.ai.impl.memory.MemoryPath;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.shared.AiToolCategory;

import jakarta.inject.Inject;

import java.util.List;
import java.util.OptionalInt;

/**
 * {@code memory} - lists, reads and changes the agent's memory: the user's own memory, loaded into every chat,
 * and the chat's own memory. See {@link AiMemoryService} for the limits and when a change needs approval.
 */
public class MemoryTool extends AbstractBuiltInTool {

    /// The tool's name.
    public static final String NAME = "memory";
    static final String COMMAND_ARG = "command";
    static final String PATH_ARG = "path";
    static final String CONTENT_ARG = "content";
    static final String OLD_TEXT_ARG = "old_text";
    static final String NEW_TEXT_ARG = "new_text";
    static final String VERSION_ARG = "version";

    private final AiMemoryService memoryService;

    /// @param memoryService Reads and changes the user's and the chat's memory.
    @Inject
    public MemoryTool(final AiMemoryService memoryService) {
        this.memoryService = memoryService;
    }

    @Override
    public boolean isChatOnly() {
        // Memory is the chat agent's own.
        return true;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CORE;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("Lists, reads and changes your memory. " + MemoryPath.USER_PREFIX + "<name> is the "
                             + "user's memory, loaded into every chat (keep it short; the user sees, and may need "
                             + "to approve, every change). " + MemoryPath.CHAT_PREFIX + "<name> is this chat's "
                             + "memory, e.g. plan.md and notes.md, which survives the chat being compacted. "
                             + "Commands: list; read (path); write (path, content, and the version you read if "
                             + "it exists) to create or replace; append (path, content); replace (path, old_text, "
                             + "new_text) where old_text appears exactly once; delete (path, version).")
                .parameters(ObjectSchema.builder()
                        .addEnumProperty(COMMAND_ARG,
                                List.of("list", "read", "write", "append", "replace", "delete"),
                                "What to do.")
                        .addStringProperty(PATH_ARG, "The memory's path, e.g. " + MemoryPath.CHAT_PREFIX
                                                     + "notes.md.")
                        .addStringProperty(CONTENT_ARG, "The content to write or append.")
                        .addStringProperty(OLD_TEXT_ARG, "For replace: the text to replace.")
                        .addStringProperty(NEW_TEXT_ARG, "For replace: the text to replace it with.")
                        .addIntegerProperty(VERSION_ARG, "For write (of existing memory) and delete: the version "
                                                         + "you last read.")
                        .required(COMMAND_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall request, final ToolCallContext context) {
        // Memories are held for the chat and its user.
        final OptionalInt chatId = context.session().chatId();
        if (chatId.isEmpty()) {
            return ToolResult.text(onlyInAChat(NAME));
        }
        final String command = stringArg(request, COMMAND_ARG);
        final String path = stringArg(request, PATH_ARG);
        final String text = switch (command == null
                ? ""
                : command) {
            case "list" -> memoryService.list(chatId.getAsInt());
            case "read" -> memoryService.read(chatId.getAsInt(), path);
            case "write" -> memoryService.write(chatId.getAsInt(), path, rawArg(request, CONTENT_ARG),
                    intArg(request, VERSION_ARG));
            case "append" -> memoryService.append(chatId.getAsInt(), path, rawArg(request, CONTENT_ARG));
            case "replace" -> memoryService.replace(chatId.getAsInt(), path, rawArg(request, OLD_TEXT_ARG),
                    rawArg(request, NEW_TEXT_ARG));
            case "delete" -> memoryService.delete(chatId.getAsInt(), path, intArg(request, VERSION_ARG));
            default -> "Error: the command must be one of list, read, write, append, replace or delete.";
        };
        return ToolResult.text(text);
    }

    @Override
    public boolean changesNeedApprovalAfterUntrustedContent() {
        // A change to the user's memory, which outlives the chat, is put to the user by the memory service once the
        // chat has read untrusted content (ToolConsentGate.lastingChangeApprovalReason), so it isn't asked about
        // twice; the chat's session memory stays in the chat.
        return false;
    }

    @Override
    public boolean readsUntrustedContent() {
        // Memory can hold what the agent copied from tool output (e.g. figures in the chat's notes.md), but the
        // results it copied from stay in the chat's history, where they taint the chat themselves; and a change to
        // the user's memory, which reaches later chats, needs the user's approval once the chat has read untrusted
        // content. So reading memory brings in nothing untrusted that the chat doesn't already hold.
        return false;
    }

    /// @return False. Some of its commands change memory.
    @Override
    public boolean isReadOnly() {
        return false;
    }

    /// @return True: `list` and `read` change nothing, so a read-only tool policy still offers it.
    @Override
    public boolean hasReadOnlyCalls() {
        return true;
    }

    /// @return True for `list` and `read`, which change nothing; false for the other commands, and for a call
    /// whose command can't be read, so that it is treated as a change.
    @Override
    public boolean isReadOnly(final ToolCall call) {
        final String command = stringArg(call, COMMAND_ARG);
        return "list".equals(command) || "read".equals(command);
    }
}
