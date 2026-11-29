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

import stroom.ai.api.AiService;
import stroom.ai.impl.tools.timeline.SpanEvents;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventsRequest;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/// The events a bar of a chat's chart is made of (asked for by the user 2026-11-29, chat 197: a bar's count of
/// events opens a table of them), read from the chat's workspace: the chart's table and the timeline's events table
/// beside it ([SpanEvents]). Only the chat's owner may read them, and only while they may still use what the files
/// came from (the workspace's own check of each file's source).
public class AiSpanEventsService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AiSpanEventsService.class);

    private final AiService aiService;
    private final ChatWorkspace workspace;

    /// @param aiService Checks the chat is the user's.
    /// @param workspace The chats' workspaces.
    @Inject
    AiSpanEventsService(final AiService aiService, final ChatWorkspace workspace) {
        this.aiService = aiService;
        this.workspace = workspace;
    }

    /// @param request The chat, the chart's table and the bar's id.
    /// @return The bar's events, in time order, at most [SpanEvents#MAX_EVENTS]; none, saying why, where the table
    /// or its events table isn't in the chat's workspace.
    public AiSpanEvents getSpanEvents(final GetAiSpanEventsRequest request) {
        final int chatId = request.getChatId();
        aiService.verifyOwnership(chatId);
        final WorkspacePath table;
        final WorkspacePath events;
        try {
            table = WorkspacePath.parse(NullSafe.string(request.getTable()));
            events = eventsBeside(table);
        } catch (final WorkspaceException e) {
            return new AiSpanEvents(List.of(), 0, "The chart's table isn't a workspace file: " + e.getMessage());
        }
        if (workspace.find(chatId, table).isEmpty()) {
            return new AiSpanEvents(List.of(), 0, "The chart's table " + table.path()
                                                  + " is no longer in the chat's workspace.");
        } else if (workspace.find(chatId, events).isEmpty()) {
            return new AiSpanEvents(List.of(), 0, "There is no events table beside " + table.path()
                                                  + ", so the bar's events can't be listed.");
        }
        try (final Reader tableReader = Files.newBufferedReader(workspace.localFile(chatId, table),
                StandardCharsets.UTF_8);
                final Reader eventsReader = Files.newBufferedReader(workspace.localFile(chatId, events),
                        StandardCharsets.UTF_8)) {
            return SpanEvents.read(tableReader, eventsReader, request.getId(), SpanEvents.MAX_EVENTS);
        } catch (final IOException e) {
            LOGGER.debug(() -> "Unable to read the events of " + request.getId() + " in " + table.path(), e);
            throw new UncheckedIOException(e);
        }
    }

    // The timeline's events table, beside the chart's table.
    private static WorkspacePath eventsBeside(final WorkspacePath table) {
        final String path = table.path();
        final int slash = path.lastIndexOf('/');
        return WorkspacePath.parse(path.substring(0, slash + 1) + SpanEvents.EVENTS_FILE);
    }
}
