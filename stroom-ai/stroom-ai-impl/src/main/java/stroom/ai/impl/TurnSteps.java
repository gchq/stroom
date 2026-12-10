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

import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/// The model's steps in answering a question, rebuilt from the chat's stored rows as the model made them, for a run
/// carrying on with the question (e.g. once the user has filled in a form or approved a call): each of the model's
/// responses with tool calls is one assistant message, with what it said and all the calls it made, followed by
/// the calls' results in the order it made them. Anything the user added as it worked (a message steering the run,
/// a list pasted in one) is given where it came.
///
/// A model server that keeps what it has read (e.g. llama.cpp's prompt cache) reads only what is new, so long as
/// the steps are given as they were sent before the run stopped. Given in any other shape (seen: responses that
/// said nothing merged into one message, and a response's waiting calls given in messages of their own), the
/// server read the whole turn again after each form.
///
/// The calls of a response are told apart by the response's id ([ToolCallRecord#responseId()]). Calls stored
/// before it was recorded are put with the calls before them that the model said the same thing with.
final class TurnSteps {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TurnSteps.class);

    private final List<Part> parts;

    private TurnSteps(final List<Part> parts) {
        this.parts = parts;
    }

    /// @param turn      The messages of a turn after its question, in order.
    /// @param laterTurn True if the turn is an earlier one being carried on, whose steering messages' pasted lists
    ///                  are given as notes of where they were saved ([PastedLists#abbreviate]); false for the turn
    ///                  being answered, whose are given in full.
    /// @return The turn's steps, and what the user added, in order.
    static TurnSteps of(final List<AiChatMessage> turn, final boolean laterTurn) {
        final Map<String, ToolResultRecord> results = new HashMap<>();
        for (final AiChatMessage message : turn) {
            if (message.getMessageType() == AiMessageType.TOOL_RESULT) {
                final ToolResultRecord result = readRecord(message, ToolResultRecord.class);
                if (result != null) {
                    results.put(result.callId(), result);
                }
            }
        }
        // Where the lists pasted in the next steering message were saved.
        final List<String> pastedPaths = new ArrayList<>();
        final List<Part> parts = new ArrayList<>();
        Step step = null;
        for (final AiChatMessage message : turn) {
            switch (message.getMessageType()) {
                case STEER_MESSAGE -> {
                    step = null;
                    parts.add(new Added(new UserMessage(McpAgentChat.steerText(message, laterTurn
                            ? PastedLists.abbreviate(message.getMessage(), pastedPaths)
                            : message.getMessage()))));
                    pastedPaths.clear();
                }
                case ATTACHMENT -> {
                    // A list pasted in a message that steered the run, saved before it.
                    if (message.getAttachmentId() != null
                        && NullSafe.string(message.getMessage()).startsWith(PastedLists.DESCRIPTION)) {
                        final String path = AskStroomAIService.attachmentPath(message.getAttachmentId());
                        pastedPaths.add(path);
                        step = null;
                        parts.add(new Added(new UserMessage(McpAgentChat.ATTACHED_WHILE_WORKING
                                                            + PastedLists.savedNote(message.getMessage(), path))));
                    }
                }
                case TOOL_CALL -> {
                    final ToolCallRecord record = readRecord(message, ToolCallRecord.class);
                    if (record != null) {
                        final Call call = new Call(message, record, results.get(record.callId()));
                        if (step == null || !step.madeWith(record)) {
                            step = new Step(new ArrayList<>());
                            parts.add(step);
                        }
                        step.calls().add(call);
                    }
                }
                default -> {
                    // Nothing else is sent.
                }
            }
        }
        return new TurnSteps(parts);
    }

    /// @return For the turn being answered: its steps, and what the user added, in order, up to the first step with
    /// a call that has no result (waiting for the user, e.g. for their approval or a form's answers). That step, and
    /// all that follows it, are left for the run carrying on to give once it has finished the waiting calls (see
    /// [#fromFirstWaiting(Map)]), so the turn is given in the order it was stored.
    List<ChatMessage> beforeFirstWaiting() {
        return messages(parts.subList(0, firstWaiting()), Map.of());
    }

    /// @param laterResults What the model is given for calls that have no stored result, by call id: those finished
    ///                     by the run carrying on.
    /// @return The first step with a call that has no stored result, and all that follows it, in order. A call
    /// with no result, stored or later, is left out of its step, and a step with none of its calls left is left out.
    List<ChatMessage> fromFirstWaiting(final Map<String, String> laterResults) {
        return messages(parts.subList(firstWaiting(), parts.size()), laterResults);
    }

    /// @return For an earlier turn: its steps with only the calls that have results (a step none of whose calls
    /// has one is left out), and what the user added, in order. Its calls without results were never finished.
    List<ChatMessage> answeredOnly() {
        return messages(parts, Map.of());
    }

    /// @return The calls with no stored result (waiting for the user, or cut short as the run stopped), in order.
    List<Call> waiting() {
        return parts.stream()
                .flatMap(part -> part instanceof final Step step
                        ? step.calls().stream()
                        : Stream.empty())
                .filter(call -> call.result() == null)
                .toList();
    }

    // The index of the first step with a call that has no stored result, or the number of parts if there is none.
    private int firstWaiting() {
        for (int i = 0; i < parts.size(); i++) {
            if (parts.get(i) instanceof final Step step
                && step.calls().stream().anyMatch(call -> call.result() == null)) {
                return i;
            }
        }
        return parts.size();
    }

    private static List<ChatMessage> messages(final List<Part> parts, final Map<String, String> laterResults) {
        final List<ChatMessage> messages = new ArrayList<>();
        for (final Part part : parts) {
            switch (part) {
                case final Added added -> messages.add(added.message());
                case final Step step -> messages.addAll(step.messages(laterResults));
            }
        }
        return messages;
    }

    private static <T> T readRecord(final AiChatMessage message, final Class<T> type) {
        try {
            return JsonUtil.readValue(message.getMessage(), type);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read message " + message.getId(), e);
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// Something in a turn: a step of the model's, or something the user added.
    private sealed interface Part permits Added, Step {

    }


    // --------------------------------------------------------------------------------


    /// Something the user added as the model worked, as it is given to the model.
    ///
    /// @param message The message.
    private record Added(ChatMessage message) implements Part {

    }


    // --------------------------------------------------------------------------------


    /// One of the model's responses with tool calls.
    ///
    /// @param calls The calls it made, in order.
    private record Step(List<Call> calls) implements Part {

        /// @param record A call stored after this step's calls.
        /// @return True if the model made it in this step: it has this step's response id, or, stored before the
        /// response was recorded, it has none and the model said the same thing with it.
        private boolean madeWith(final ToolCallRecord record) {
            final ToolCallRecord last = calls.getLast().record();
            if (last.responseId() != null || record.responseId() != null) {
                return Objects.equals(last.responseId(), record.responseId());
            }
            return Objects.equals(last.rationale(), record.rationale());
        }

        /// @param laterResults What the model is given for calls that have no stored result, by call id.
        /// @return The step as the model made it: what it said with all its calls, then their results in order. A
        /// call with no result, stored or later, is left out; a step with none of its calls left gives nothing.
        private List<ChatMessage> messages(final Map<String, String> laterResults) {
            final List<ToolExecutionRequest> requests = new ArrayList<>();
            final List<String> results = new ArrayList<>();
            for (final Call call : calls) {
                // A table the chat showed the user isn't the model's to repeat (ToolOutputs.forModel).
                final String result = call.result() != null
                        ? ToolOutputs.forModel(NullSafe.string(call.result().text()))
                        : laterResults.get(call.record().callId());
                if (result != null) {
                    requests.add(call.request());
                    results.add(result);
                }
            }
            if (requests.isEmpty()) {
                return List.of();
            }
            // As the model said it, so the step is given as it was sent: only empty text is left out, as a model
            // that says nothing may send that as empty text.
            final String said = calls.getFirst().record().rationale();
            final List<ChatMessage> messages = new ArrayList<>();
            messages.add(NullSafe.isEmptyString(said)
                    ? AiMessage.from(requests)
                    : AiMessage.from(said, requests));
            for (int i = 0; i < requests.size(); i++) {
                messages.add(ToolExecutionResultMessage.from(requests.get(i), results.get(i)));
            }
            return messages;
        }
    }


    // --------------------------------------------------------------------------------


    /// A tool call of a step.
    ///
    /// @param message The stored TOOL_CALL message.
    /// @param record  The call, as stored.
    /// @param result  Its stored result, or null if it has none.
    record Call(AiChatMessage message, ToolCallRecord record, ToolResultRecord result) {

        /// @return The call as the model made it.
        ToolExecutionRequest request() {
            return ToolExecutionRequest.builder()
                    .id(record.callId())
                    .name(record.tool())
                    .arguments(record.arguments())
                    .build();
        }
    }
}
