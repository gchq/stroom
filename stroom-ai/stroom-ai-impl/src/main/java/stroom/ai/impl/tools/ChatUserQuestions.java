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

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Provider;

import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/// Asks the user of a Stroom AI chat questions as a form in the chat ([McpElicitations]), as long as they are
/// watching it: while they are away (an unattended run) nothing is asked.
///
/// One is made for each tool call, so it can tell whether the call asked the run to stop.
public final class ChatUserQuestions implements UserQuestions {

    private final int chatId;
    private final Provider<McpElicitations> elicitationsProvider;
    private final Provider<AiChatRunManager> runManagerProvider;
    private volatile AiChatRunManager.WaitingForUserException waitingForUser;
    // What a call with no id showed already: it waits for its forms' answers, so is never made again.
    private final Set<String> shownWithoutId = new HashSet<>();

    /// @param chatId               The chat.
    /// @param elicitationsProvider Shows forms in the chat and waits for the answers.
    /// @param runManagerProvider   Knows whether the user is watching the chat.
    public ChatUserQuestions(final int chatId,
                             final Provider<McpElicitations> elicitationsProvider,
                             final Provider<AiChatRunManager> runManagerProvider) {
        this.chatId = chatId;
        this.elicitationsProvider = Objects.requireNonNull(elicitationsProvider, "elicitationsProvider");
        this.runManagerProvider = Objects.requireNonNull(runManagerProvider, "runManagerProvider");
    }

    /// @return False while the user is away from the chat (an unattended run).
    @Override
    public boolean canAsk() {
        return !runManagerProvider.get().isUnattended(chatId);
    }

    /// Asks the user questions as a form in the chat. Asked in a tool call, the run stops until they answer, however
    /// long they take, and the call is made again then, and given the answer (see [McpElicitations#askUser]).
    ///
    /// @param toolName The tool asking, which says how the questions are shown.
    /// @param callId   The id of the tool call asking, or null if it has none (it then waits for the answer).
    /// @param intro    What the questions are for.
    /// @param form     The questions, as an MCP form's schema.
    /// @return The user's answer, or a decline or cancel if the form can't be shown (asked with no call id), the user
    /// sent a message instead, or the run is stopped.
    /// @throws AiChatRunManager.WaitingForUserException if the run is to stop until the user answers.
    /// @throws ToolRefusal if the form, asked in a tool call, can never be shown (e.g. it is too large).
    @Override
    public ElicitResult ask(final String toolName,
                            final String callId,
                            final String intro,
                            final Map<String, Object> form) {
        try {
            // In sentence case, its labels bold, as every form in the chat reads (FormText).
            return elicitationsProvider.get().askUser(chatId, toolName, callId, FormText.forChat(intro), form);
        } catch (final AiChatRunManager.WaitingForUserException e) {
            waitingForUser = e;
            throw e;
        }
    }

    /// Shows the user a table in the chat as it is, right above the form the call asks next, once for the call (see
    /// [McpElicitations#showTable]); nothing while the user is away from the chat (an unattended run), where no form
    /// can follow it either.
    ///
    /// @param toolName The tool showing it.
    /// @param callId   The id of the tool call showing it, or null if it has none.
    /// @param key      What tells it apart from anything else the call shows.
    /// @param markdown The table.
    /// @return True if it is in the chat now; false while the user is away.
    @Override
    public boolean canShow() {
        return canAsk();
    }

    @Override
    public boolean show(final String toolName, final String callId, final String key, final String markdown) {
        if (!canShow()) {
            return false;
        }
        if (callId == null) {
            synchronized (shownWithoutId) {
                if (shownWithoutId.add(key)) {
                    elicitationsProvider.get().showTable(chatId, toolName, null, markdown);
                }
            }
            return true;
        }
        elicitationsProvider.get().showTable(chatId, toolName, UserQuestions.formCallId(callId, key), markdown);
        return true;
    }

    @Override
    public Optional<AiChatRunManager.WaitingForUserException> waitingForUser() {
        return Optional.ofNullable(waitingForUser);
    }

    @Override
    public Optional<McpElicitations.ReviewedCall> reviewedCallPending() {
        return elicitationsProvider.get().reviewedCallPending(chatId);
    }
}
