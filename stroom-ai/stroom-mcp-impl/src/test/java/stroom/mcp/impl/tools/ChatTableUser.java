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

package stroom.mcp.impl.tools;

import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/// The user of Stroom AI's chat, for the tools' tests, as the chat is since 2026-12-16: a table a tool shows is put
/// in the chat right above the form it asks next, once for the call; a form stops the call (the run waits for the
/// user), and the chat makes the same call again once the user has answered, the form's answer then found by its id.
/// What the chat shows, tables and forms, is kept in order.
final class ChatTableUser implements UserQuestions {

    /// A table, as kept in [#chat()], before its first line.
    static final String TABLE = "table: ";
    /// A form, as kept in [#chat()], before its message.
    static final String FORM = "form: ";
    // The most times a call is made again in one run of [#run].
    private static final int MAX_CALLS = 30;

    private final BiFunction<String, Map<String, Object>, Map<String, Object>> answering;
    private final List<String> chat = new ArrayList<>();
    private final List<String> tables = new ArrayList<>();
    private final Set<String> shown = new HashSet<>();
    private final Map<String, Map<String, Object>> answers = new LinkedHashMap<>();
    private String waiting;
    private String waitingMessage;
    private Map<String, Object> waitingForm;

    /// @param answering The user's answer to a form: its content, from its message and schema.
    ChatTableUser(final BiFunction<String, Map<String, Object>, Map<String, Object>> answering) {
        this.answering = answering;
    }

    /// @return A user who answers every form with the content given.
    static ChatTableUser answering(final Map<String, Object> content) {
        return new ChatTableUser((message, form) -> content);
    }

    /// @return A user who accepts each form's suggestion: its fields' first answer offered, else true; a box shown
    /// by another answer left out.
    static ChatTableUser suggesting() {
        return new ChatTableUser((message, form) -> {
            final Map<String, Object> content = new LinkedHashMap<>();
            if (form.get("properties") instanceof final Map<?, ?> properties) {
                properties.forEach((name, field) -> {
                    final Map<?, ?> map = (Map<?, ?>) field;
                    final List<String> offered = FormFields.offered(map);
                    if (map.containsKey(Consent.TYPED_FOR)) {
                        return;
                    }
                    content.put(String.valueOf(name), offered != null && !offered.isEmpty()
                            ? offered.getFirst()
                            : map.get("examples") instanceof final List<?> examples && !examples.isEmpty()
                                    ? examples.getFirst()
                                    : Boolean.TRUE);
                });
            }
            return content;
        });
    }

    /// @return The context of a call in the chat, with no workspace.
    ToolCallContext context() {
        return ToolCallContext.builder(ToolSession.chat(1)).userQuestions(this).build();
    }

    /// Makes a call as the chat makes it: again, with the same id and arguments, each time a form stops it, once the
    /// user has answered the form, until it gives its result.
    ///
    /// @param call     The call.
    /// @param running  Makes the call in a context.
    /// @param contexts Gives the call's context, a new one each time the call is made, as the chat does.
    /// @return The call's result.
    ToolResult run(final ToolCall call,
                   final BiFunction<ToolCall, ToolCallContext, ToolResult> running,
                   final Supplier<ToolCallContext> contexts) {
        for (int i = 0; i < MAX_CALLS; i++) {
            try {
                return running.apply(call, contexts.get());
            } catch (final AiChatRunManager.WaitingForUserException e) {
                answerWaiting();
            }
        }
        throw new AssertionError("Still asking after " + MAX_CALLS + " calls: " + chat);
    }

    /// @return What the chat showed, in order: each table's first line after [#TABLE], each form's message after
    /// [#FORM].
    List<String> chat() {
        return chat;
    }

    /// @return The tables shown, whole, in order.
    List<String> tables() {
        return tables;
    }

    /// @return The forms' messages, in order.
    List<String> forms() {
        return chat.stream()
                .filter(said -> said.startsWith(FORM))
                .map(said -> said.substring(FORM.length()))
                .toList();
    }

    @Override
    public boolean canAsk() {
        return true;
    }

    @Override
    public boolean canShow() {
        return true;
    }

    @Override
    public boolean show(final String toolName, final String callId, final String key, final String markdown) {
        if (shown.add(UserQuestions.formCallId(callId, key))) {
            chat.add(TABLE + markdown.lines().findFirst().orElse(""));
            tables.add(markdown);
        }
        return true;
    }

    @Override
    public ElicitResult ask(final String toolName,
                            final String callId,
                            final String intro,
                            final Map<String, Object> form) {
        final Map<String, Object> answer = answers.get(callId);
        if (answer != null) {
            return new ElicitResult(ElicitResult.Action.ACCEPT, answer);
        }
        // A form still waiting is shown once, however often the call stops for it.
        if (!callId.equals(waiting)) {
            chat.add(FORM + intro);
        }
        waiting = callId;
        waitingMessage = intro;
        waitingForm = form;
        throw new AiChatRunManager.WaitingForUserException("Waiting for the user");
    }

    // The user answers the form the call stopped for.
    private void answerWaiting() {
        if (waiting == null) {
            throw new AssertionError("Stopped for no form");
        }
        answers.put(waiting, answering.apply(waitingMessage, waitingForm));
        waiting = null;
    }
}
