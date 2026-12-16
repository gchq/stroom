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

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestStoredChatPlaces {

    private static final int CHAT = 7;

    private final List<AiChatMessage> messages = new ArrayList<>();
    private final ChatPlace place = places().forChat(CHAT);

    @Test
    void nothingWrittenSinceIsNoReply() {
        call("form", "r1");
        final long answered = place.now().orElseThrow();
        result();
        call("read", "r2");

        assertThat(place.repliedSince(answered)).isFalse();
    }

    @Test
    void anInterimReplyIsAReply() {
        call("form", "r1");
        final long answered = place.now().orElseThrow();
        result();
        store(AiMessageType.INTERIM_RESPONSE, "Here is what that event type means.");
        call("form", "r2");

        assertThat(place.repliedSince(answered)).isTrue();
    }

    @Test
    void anAnswerIsAReply() {
        call("form", "r1");
        final long answered = place.now().orElseThrow();
        result();
        store(AiMessageType.AI_RESPONSE, "The form will ask you.");

        assertThat(place.repliedSince(answered)).isTrue();
    }

    @Test
    void aTableShownAboveAFormIsNoReply() {
        call("form", "r1");
        final long answered = place.now().orElseThrow();
        store(AiMessageType.SHOWN_TABLE, "{}");
        store(AiMessageType.ELICITATION, "{}");

        assertThat(place.repliedSince(answered)).isFalse();
        assertThat(place.userSpokeSince(answered)).isFalse();
    }

    @Test
    void theUserSpeaksSinceOnlyWithAMessageOfTheirOwn() {
        call("form", "r1");
        final long asked = place.now().orElseThrow();
        result();
        store(AiMessageType.AI_RESPONSE, "You declined the form.");
        assertThat(place.userSpokeSince(asked)).isFalse();

        store(AiMessageType.STEER_MESSAGE, "Call it Web shop");
        assertThat(place.userSpokeSince(asked)).isTrue();
        assertThat(ChatPlace.NONE.userSpokeSince(asked)).isFalse();
    }

    @Test
    void noPlaceHasNoReply() {
        assertThat(ChatPlace.NONE.now()).isEmpty();
        assertThat(ChatPlace.NONE.repliedSince(0)).isFalse();
    }

    private void call(final String callId, final String responseId) {
        store(AiMessageType.TOOL_CALL, JsonUtil.writeValueAsString(new ToolCallRecord(callId, "tool", "{}", null,
                responseId), false));
    }

    private void result() {
        store(AiMessageType.TOOL_RESULT, "{}");
    }

    private void store(final AiMessageType type, final String text) {
        messages.add(new AiChatMessage(messages.size() + 1, CHAT, 0L, type, null, text, 1, null));
    }

    private StoredChatPlaces places() {
        final AiDao aiDao = Mockito.mock(AiDao.class);
        Mockito.when(aiDao.getLatestMessageId(CHAT)).thenAnswer(invocation -> messages.size());
        Mockito.when(aiDao.getMessageHeads(CHAT)).thenAnswer(invocation -> messages.stream()
                .map(message -> new AiChatMessage(message.getId(), CHAT, 0L, message.getMessageType(), null, null, 1,
                        null))
                .toList());
        return new StoredChatPlaces(aiDao);
    }
}
