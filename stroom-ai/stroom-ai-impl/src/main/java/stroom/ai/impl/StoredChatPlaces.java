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

import stroom.ai.impl.tools.ChatPlace;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/// The [ChatPlace] of a call in a Stroom AI chat, read from the chat's stored messages: a place is the id of the
/// chat's latest message, and what was said since one is read from the messages stored after it (their heads, and
/// the text of the tool calls among them only).
@Singleton
public class StoredChatPlaces {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StoredChatPlaces.class);

    // What the user says in the chat: a question, or a message steering the run (picked up or not yet).
    private static final Set<AiMessageType> FROM_THE_USER = Set.of(AiMessageType.USER_MESSAGE,
            AiMessageType.STEER_MESSAGE, AiMessageType.QUEUED_STEER_MESSAGE, AiMessageType.SEND_NOW_STEER_MESSAGE);
    // What the agent writes to the user.
    private static final Set<AiMessageType> TO_THE_USER = Set.of(AiMessageType.AI_RESPONSE,
            AiMessageType.INTERIM_RESPONSE);
    // Where one of the model's steps ends and the next begins.
    private static final Set<AiMessageType> STEP_MESSAGES = Set.of(AiMessageType.TOOL_CALL,
            AiMessageType.TOOL_RESULT);

    private final AiDao aiDao;

    /// @param aiDao The chats' messages.
    @Inject
    public StoredChatPlaces(final AiDao aiDao) {
        this.aiDao = aiDao;
    }

    /// @param chatId A chat.
    /// @return The place of a call in it.
    public ChatPlace forChat(final int chatId) {
        return new ChatPlace() {
            @Override
            public OptionalLong now() {
                return OptionalLong.of(aiDao.getLatestMessageId(chatId));
            }

            @Override
            public boolean quietSince(final long since, final String callId) {
                return quiet(chatId, since, callId);
            }

            @Override
            public boolean repliedSince(final long since) {
                return after(chatId, since).stream()
                        .anyMatch(message -> TO_THE_USER.contains(message.getMessageType()));
            }

            @Override
            public boolean userSpokeSince(final long since) {
                return after(chatId, since).stream()
                        .anyMatch(message -> FROM_THE_USER.contains(message.getMessageType()));
            }
        };
    }

    // True if nothing was said in the chat after a place but what the model wrote alongside the step making the call.
    private boolean quiet(final int chatId, final long since, final String callId) {
        final List<AiChatMessage> after = after(chatId, since);
        if (after.stream().anyMatch(message -> FROM_THE_USER.contains(message.getMessageType()))) {
            return false;
        }
        final List<AiChatMessage> calls = toolCalls(chatId, after);
        final Optional<AiChatMessage> call = currentCall(calls, callId);
        final int callAt = call.map(AiChatMessage::getId).orElse(Integer.MAX_VALUE);
        final int stepStart = call.map(found -> stepStart(calls, found)).orElse(Integer.MAX_VALUE);
        // The last message of the steps before this call's: an interim reply after it is the one shown with this
        // call's step.
        final int stepsBefore = after.stream()
                .filter(message -> message.getId() < stepStart
                                   && STEP_MESSAGES.contains(message.getMessageType()))
                .mapToInt(AiChatMessage::getId)
                .max()
                .orElse((int) since);
        final boolean said = after.stream()
                .filter(message -> message.getId() < callAt)
                .anyMatch(message -> switch (message.getMessageType()) {
                    case AI_RESPONSE, ELICITATION -> true;
                    case INTERIM_RESPONSE -> message.getId() < stepsBefore || message.getId() > stepStart;
                    default -> false;
                });
        LOGGER.debug(() -> "Chat " + chatId + " since message " + since + " (call " + callId + " at " + callAt
                           + ", its step from " + stepStart + "): " + (said
                ? "something said"
                : "quiet"));
        return !said;
    }

    // The chat's messages after a place, heads only, in order.
    private List<AiChatMessage> after(final int chatId, final long since) {
        return aiDao.getMessageHeads(chatId).stream()
                .filter(message -> message.getId() > since)
                .toList();
    }

    // The TOOL_CALL message of the call asking, among the calls: the latest with its id, else the latest of all (the
    // call running).
    private static Optional<AiChatMessage> currentCall(final List<AiChatMessage> calls, final String callId) {
        return calls.stream()
                .filter(message -> callId != null && read(message)
                        .map(record -> callId.equals(record.callId()))
                        .orElse(false))
                .reduce((first, second) -> second)
                .or(() -> calls.isEmpty()
                        ? Optional.empty()
                        : Optional.of(calls.getLast()));
    }

    // The first TOOL_CALL message of the model's step that made a call (the calls of a step share its response's
    // id); the call's own where its step isn't recorded.
    private static int stepStart(final List<AiChatMessage> calls, final AiChatMessage call) {
        final String responseId = read(call).map(ToolCallRecord::responseId).orElse(null);
        if (responseId == null) {
            return call.getId();
        }
        return calls.stream()
                .filter(message -> read(message)
                        .map(record -> Objects.equals(responseId, record.responseId()))
                        .orElse(false))
                .mapToInt(AiChatMessage::getId)
                .min()
                .orElse(call.getId());
    }

    // The tool calls among the messages, with their text, in order.
    private List<AiChatMessage> toolCalls(final int chatId, final List<AiChatMessage> after) {
        final List<Integer> ids = after.stream()
                .filter(message -> message.getMessageType() == AiMessageType.TOOL_CALL)
                .map(AiChatMessage::getId)
                .toList();
        return ids.isEmpty()
                ? List.of()
                : aiDao.getMessagesById(chatId, ids);
    }

    private static Optional<ToolCallRecord> read(final AiChatMessage message) {
        try {
            return Optional.ofNullable(JsonUtil.readValue(message.getMessage(), ToolCallRecord.class));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }
}
