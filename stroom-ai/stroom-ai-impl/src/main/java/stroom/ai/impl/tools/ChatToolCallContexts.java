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

package stroom.ai.impl.tools;

import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.StoredChatPlaces;
import stroom.ai.impl.tools.time.ChatBrowserZones;
import stroom.ai.impl.tools.time.PreferredTimeZones;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

/// Makes the [ToolCallContext] of a tool call in a Stroom AI chat: the chat's session, its workspace, questions
/// asked as a form in the chat, the chat's limits ([ChatSessionLimits]), and the agent run the call is part of.
@Singleton
public class ChatToolCallContexts {

    private final ChatWorkspace workspace;
    private final ToolSessionLimits sessionLimits;
    private final Provider<McpElicitations> elicitationsProvider;
    private final Provider<AiChatRunManager> runManagerProvider;
    private ChatBrowserZones browserZones;
    private PreferredTimeZones preferredTimeZones;
    private ModelSideCalls.ForChat sideCalls;
    private StoredChatPlaces chatPlaces;

    /// @param workspace            The workspaces of the chats.
    /// @param elicitationsProvider Shows forms in the chat and waits for the answers.
    /// @param runManagerProvider   Knows whether the user is watching a chat.
    @Inject
    public ChatToolCallContexts(final ChatWorkspace workspace,
                                final Provider<McpElicitations> elicitationsProvider,
                                final Provider<AiChatRunManager> runManagerProvider) {
        this.workspace = workspace;
        this.sessionLimits = new ChatSessionLimits(workspace);
        this.elicitationsProvider = elicitationsProvider;
        this.runManagerProvider = runManagerProvider;
    }

    /// @param browserZones The time zone of the browser each chat was last asked from.
    @Inject
    public void setBrowserZones(final ChatBrowserZones browserZones) {
        this.browserZones = browserZones;
    }

    /// @param preferredTimeZones Reads the user's Stroom time zone preference, the tools' default zone. Optional:
    ///                           it needs Stroom's user preferences, which a module of the tools alone (e.g. in a
    ///                           test) doesn't have, so its chats' tools don't know the preference (UTC, said).
    @com.google.inject.Inject(optional = true)
    public void setPreferredTimeZones(final PreferredTimeZones preferredTimeZones) {
        this.preferredTimeZones = preferredTimeZones;
    }

    /// @param sideCalls Makes a run's side calls to the chat's model (see [ModelSideCalls]). Optional: bound beside
    ///                  the chat's model client, which a module of the tools alone (e.g. in a test) doesn't have, so
    ///                  its chats' tools have no side calls.
    @com.google.inject.Inject(optional = true)
    void setSideCalls(final ModelSideCalls.ForChat sideCalls) {
        this.sideCalls = sideCalls;
    }

    /// @param chatPlaces Reads where a chat stands at a call from its stored messages (see [ChatPlace]). Optional:
    ///                   it needs the chats' store, which a module of the tools alone (e.g. in a test) doesn't
    ///                   have, so its chats' tools have [ChatPlace#NONE].
    @com.google.inject.Inject(optional = true)
    public void setChatPlaces(final StoredChatPlaces chatPlaces) {
        this.chatPlaces = chatPlaces;
    }

    /// @param chatId The chat the call is made in.
    /// @return The context of a call in the chat, part of the agent run this thread is working on, if any (see
    /// [ToolRunContext#current()]).
    public ToolCallContext forChat(final int chatId) {
        final ToolSession session = ToolSession.chat(chatId);
        final ToolRunContext run = ToolRunContext.current().orElse(null);
        return ToolCallContext.builder(session)
                .workspace(new SessionWorkspace(workspace, chatId))
                .userQuestions(new ChatUserQuestions(chatId, elicitationsProvider, runManagerProvider))
                // The session's limits, including its time limit.
                .limits(sessionLimits.forSession(session))
                .runContext(run)
                // The run's working line, while the call runs (chat 197: a built-in tool's progress went nowhere).
                .progress(run == null
                        ? null
                        : message -> run.progress().report(message))
                .sideCalls(run == null || sideCalls == null
                        ? ModelSideCalls.NONE
                        : sideCalls.forRun(chatId, run))
                .localZoneId(browserZones == null
                        ? null
                        : browserZones.get(chatId))
                // Read as the run's user, who the call is made for on this thread.
                .preferredTimeZone(preferredTimeZones == null
                        ? null
                        : preferredTimeZones.forCurrentUser())
                .chatPlace(chatPlaces == null
                        ? null
                        : chatPlaces.forChat(chatId))
                .build();
    }

    /// The zone the chat's own lines show times in, outside a tool call (e.g. a button's details, the chat's
    /// download): the user's Stroom time zone preference, as a tool call without `time_zone` has it.
    ///
    /// @param chatId The chat.
    /// @return The zone, read as the current user.
    public ToolTimeZone timeZone(final int chatId) {
        return UserTimeZones.preference(ToolCallContext.builder(ToolSession.chat(chatId))
                .localZoneId(browserZones == null
                        ? null
                        : browserZones.get(chatId))
                .preferredTimeZone(preferredTimeZones == null
                        ? null
                        : preferredTimeZones.forCurrentUser())
                .build());
    }

    /// @param memoryId The memory id langchain4j gives a tool executor: the chat's id, in a chat.
    /// @return The context of a call in the chat, or null if the memory id isn't a chat's.
    public ToolCallContext forMemoryId(final Object memoryId) {
        return memoryId instanceof final Integer chatId
                ? forChat(chatId)
                : null;
    }
}
