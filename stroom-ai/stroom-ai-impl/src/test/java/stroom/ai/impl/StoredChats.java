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
import stroom.util.shared.NullSafe;

import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/// Has a mocked [AiDao] read a chat's messages from a list, as [stroom.ai.impl.dao.AiDaoImpl] reads them from the
/// database: in full, without their text, or only those chosen.
final class StoredChats {

    private StoredChats() {
        // Static only.
    }

    /// @param aiDao   A mock.
    /// @param chatId  The chat.
    /// @param history The chat's messages, in order.
    static void stub(final AiDao aiDao, final int chatId, final List<AiChatMessage> history) {
        stub(aiDao, id -> id == chatId, () -> history);
    }

    /// @param aiDao   A mock.
    /// @param chatId  The chat.
    /// @param history The chat's messages as they stand when read, in order.
    static void stub(final AiDao aiDao, final int chatId, final Supplier<List<AiChatMessage>> history) {
        stub(aiDao, id -> id == chatId, history);
    }

    /// @param aiDao   A mock.
    /// @param history The messages as they stand when read, in order, of whichever chat is asked for.
    static void stubAnyChat(final AiDao aiDao, final Supplier<List<AiChatMessage>> history) {
        stub(aiDao, id -> true, history);
    }

    private static void stub(final AiDao aiDao,
                             final IntPredicate chat,
                             final Supplier<List<AiChatMessage>> history) {
        Mockito.when(aiDao.getMessages(intThat(chat))).thenAnswer(invocation -> history.get());
        Mockito.when(aiDao.getMessageHeads(intThat(chat))).thenAnswer(invocation -> heads(history.get()));
        Mockito.when(aiDao.getMessagesById(intThat(chat), ArgumentMatchers.any()))
                .thenAnswer(invocation -> {
                    final Set<Integer> ids = new HashSet<>(NullSafe.collection(
                            invocation.<Collection<Integer>>getArgument(1)));
                    return history.get().stream()
                            .filter(message -> ids.contains(message.getId()))
                            .toList();
                });
        Mockito.when(aiDao.getMessagesOfTypes(intThat(chat), ArgumentMatchers.any()))
                .thenAnswer(invocation -> {
                    final Set<AiMessageType> types = NullSafe.set(invocation.getArgument(1));
                    return history.get().stream()
                            .filter(message -> types.contains(message.getMessageType()))
                            .toList();
                });
        Mockito.when(aiDao.getLatestMessageId(intThat(chat))).thenAnswer(invocation -> history.get().stream()
                .mapToInt(AiChatMessage::getId)
                .max()
                .orElse(0));
        Mockito.when(aiDao.getLatestQuestionId(intThat(chat)))
                .thenAnswer(invocation -> latestQuestionId(history.get()));
        Mockito.when(aiDao.getLatestQuestionOnwards(intThat(chat))).thenAnswer(invocation -> {
            final List<AiChatMessage> messages = history.get();
            final int questionId = latestQuestionId(messages);
            return messages.stream()
                    .filter(message -> message.getId() >= questionId)
                    .toList();
        });
    }

    private static int intThat(final IntPredicate chat) {
        return ArgumentMatchers.intThat(chat::test);
    }

    /// @param history A chat's messages, in order.
    /// @return The messages without their text, as [AiDao#getMessageHeads(int)] gives them.
    static List<AiChatMessage> heads(final List<AiChatMessage> history) {
        return history.stream()
                .map(message -> new AiChatMessage(message.getId(), message.getChatId(), message.getCreateTimeMs(),
                        message.getMessageType(), message.getAttachmentId(), null, message.getTurnId(),
                        message.getTokenCount() != null
                                ? message.getTokenCount()
                                : NullSafe.string(message.getMessage()).length() / 4))
                .toList();
    }

    private static int latestQuestionId(final List<AiChatMessage> history) {
        return history.stream()
                .filter(message -> message.getMessageType() == AiMessageType.USER_MESSAGE)
                .mapToInt(AiChatMessage::getId)
                .max()
                .orElse(0);
    }
}
