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
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/// How a tool asks the user questions in its session and waits for the answers: a form in the chat for Stroom
/// AI's chat (see `McpElicitations`), and an MCP elicitation later.
public interface UserQuestions {

    /// For a session in which the user can't be asked anything.
    UserQuestions NONE = new UserQuestions() {
        @Override
        public boolean canAsk() {
            return false;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            return new ElicitResult(ElicitResult.Action.DECLINE, null);
        }
    };

    /// What separates a tool call's id from a form's key in the id of one of several forms the call asks.
    String FORM_SEPARATOR = "#form:";

    /// The key of a form's title in its schema: a short name for the form, e.g. `Promote the build`, which Stroom AI's
    /// chat shows as the heading of the form's card (rather than every card headed "Stroom AI needs your input"). Not
    /// part of an MCP form's schema: an MCP client is sent the form without it ([#untitled]).
    String FORM_TITLE = "title";

    /// @return False if the user can't be asked now, e.g. as they aren't watching the chat (an unattended run).
    boolean canAsk();

    /// Asks the user questions, and gives their answer. In a chat, the run may stop while the questions wait (see
    /// [ChatUserQuestions]), and carry on by making the same call again, when it is given the answer.
    ///
    /// @param toolName The tool asking, which says how the questions are shown.
    /// @param callId   The id of the tool call asking, or null if it has none.
    /// @param intro    What the questions are for.
    /// @param form     The questions, as an MCP form's schema.
    /// @return The user's answer, or a decline or cancel if the form can't be shown, the user didn't answer (e.g.
    /// sent a message instead), or the run is stopped.
    /// @throws stroom.ai.impl.AiChatRunManager.WaitingForUserException if the run is to stop until the user
    ///                                                                 answers.
    /// @throws ToolRefusal if the form can never be shown (e.g. it is too large), so the user isn't asked.
    ElicitResult ask(String toolName, String callId, String intro, Map<String, Object> form);

    /// @return True if [#show] shows the user anything now: in Stroom AI's chat, while the user is watching it.
    /// Where it does, a tool shows its table and asks its form in one call; elsewhere it gives the table in its
    /// result, for the agent to show before calling again for the form.
    default boolean canShow() {
        return false;
    }

    /// Shows the user something in their chat as it is (a table, as Markdown), right above the form the call asks next
    /// ([#ask]), so the two always arrive together in one call (an agent given the table in a result may end its turn
    /// before calling again for its form). Shown once for the call: the chat making the call again with a form's
    /// answer, or the call asking a form again, doesn't show it again.
    ///
    /// Only Stroom AI's chat, while the user is watching it, shows anything; elsewhere (e.g. an MCP client, whose
    /// agent shows a table itself) nothing is shown and false is given, and the tool gives the table in its result
    /// instead.
    ///
    /// @param toolName The tool showing it.
    /// @param callId   The id of the tool call showing it, or null if it has none.
    /// @param key      What tells it apart from anything else the call shows, the same each time the call shows it,
    ///                 e.g. `table-1a2b3c`.
    /// @param markdown What is shown.
    /// @return True if it is in the chat now (shown, or shown already by this call); false if nothing can be shown
    /// here, so the tool's result is to carry it.
    default boolean show(final String toolName, final String callId, final String key, final String markdown) {
        return false;
    }

    /// @return The call a `needs_review` result earlier in the chat's current turn asks for next (the tool again,
    /// with `reviewed=<its review_id>`), while it hasn't been made: its form asks the user, so nothing else asks
    /// them first ([McpElicitations#reviewedCallPending]). Empty where none is pending, and outside Stroom AI's chat.
    default Optional<McpElicitations.ReviewedCall> reviewedCallPending() {
        return Optional.empty();
    }

    /// @return The stop [#ask] asked of the run, to wait for the user's answer, if it did: the run is to stop even if
    /// the tool that asked gave a result instead, e.g. from a catch-all that took the stop for a failure.
    default Optional<AiChatRunManager.WaitingForUserException> waitingForUser() {
        return Optional.empty();
    }

    /// @param markdown Content shown above a form: a table, a confirmation's details.
    /// @return It starting with a Markdown heading ([ShownHeadings#headed]): its own, or the form's title where this
    /// asks forms under one ([TitledUserQuestions]).
    default String headed(final String markdown) {
        return ShownHeadings.headed(null, markdown);
    }

    /// Keeps the result stopping the call to show a form's detail first ([NeedsShowing]), for the call to return it
    /// even if the tool that threw it gave a result of its own instead, e.g. from a catch-all that took it for a
    /// failure. Only a client over /mcp keeps it: Stroom AI's chat shows the detail itself, in the same call.
    ///
    /// @param showing The stop.
    default void showingFirst(final NeedsShowing showing) {
        // Nothing kept by default.
    }

    /// @return The stop kept by [#showingFirst], if the call made one.
    default Optional<NeedsShowing> shownFirst() {
        return Optional.empty();
    }

    /// The id to ask one of several forms of a tool call with. In a chat, the call is made again once a form is
    /// answered, and each form it asks is told apart by its id: a call asking a confirmation and then a choice
    /// gets the confirmation's answer again, then asks the choice.
    ///
    /// @param callId The tool call's id, or null if it has none.
    /// @param key    The form's key, the same each time the call asks it, e.g. `confirmation-1a2b3c`.
    /// @return The form's id, or null if the call has none.
    static String formCallId(final String callId, final String key) {
        return callId == null
                ? null
                : callId + FORM_SEPARATOR + key;
    }

    /// @param form  The questions, as an MCP form's schema.
    /// @param title The form's title ([#FORM_TITLE]), or null for none.
    /// @return The questions with their form's title; as they are where no title is given.
    static Map<String, Object> titled(final Map<String, Object> form, final String title) {
        if (form == null || NullSafe.isBlankString(title)) {
            return form;
        }
        final Map<String, Object> titled = new LinkedHashMap<>(form);
        titled.put(FORM_TITLE, title.strip());
        return titled;
    }

    /// @param form The questions, as an MCP form's schema, with or without a title.
    /// @return The questions without their form's title ([#FORM_TITLE]), as an MCP client is sent them.
    static Map<String, Object> untitled(final Map<String, Object> form) {
        if (form == null || !form.containsKey(FORM_TITLE)) {
            return form;
        }
        final Map<String, Object> untitled = new LinkedHashMap<>(form);
        untitled.remove(FORM_TITLE);
        return untitled;
    }

    /// @param formCallId A form's id, from [#formCallId], or a tool call's own id.
    /// @return The id of the tool call that asked it.
    static String toolCallId(final String formCallId) {
        final int at = formCallId.indexOf(FORM_SEPARATOR);
        return at < 0
                ? formCallId
                : formCallId.substring(0, at);
    }
}
