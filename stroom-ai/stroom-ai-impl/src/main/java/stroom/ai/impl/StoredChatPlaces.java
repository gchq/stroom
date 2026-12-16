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

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.OptionalLong;
import java.util.Set;

/// The [ChatPlace] of a call in a Stroom AI chat, read from the chat's stored messages: a place is the id of the
/// chat's latest message, and what was said since one is read from the heads of the messages stored after it.
@Singleton
public class StoredChatPlaces {

    // What the user says in the chat: a question, or a message steering the run (picked up or not yet).
    private static final Set<AiMessageType> FROM_THE_USER = Set.of(AiMessageType.USER_MESSAGE,
            AiMessageType.STEER_MESSAGE, AiMessageType.QUEUED_STEER_MESSAGE, AiMessageType.SEND_NOW_STEER_MESSAGE);
    // What the agent writes to the user.
    private static final Set<AiMessageType> TO_THE_USER = Set.of(AiMessageType.AI_RESPONSE,
            AiMessageType.INTERIM_RESPONSE);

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

    // The chat's messages after a place, heads only, in order.
    private List<AiChatMessage> after(final int chatId, final long since) {
        return aiDao.getMessageHeads(chatId).stream()
                .filter(message -> message.getId() > since)
                .toList();
    }
}
