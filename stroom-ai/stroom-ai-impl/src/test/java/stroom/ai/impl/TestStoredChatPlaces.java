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
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestStoredChatPlaces {

    private static final int CHAT = 7;

    private final List<AiChatMessage> messages = new ArrayList<>();
    private final ChatPlace place = places().forChat(CHAT);

    @Test
    void nothingSaidSinceIsQuiet() {
        call("table", "r1");
        final long shown = place.now().orElseThrow();
        result();
        call("form", "r2");

        assertThat(place.quietSince(shown, "form")).isTrue();
        assertThat(place.repliedSince(shown)).isFalse();
    }

    @Test
    void theInterimReplyOfTheCallsOwnStepIsNoInterruption() {
        call("table", "r1");
        final long shown = place.now().orElseThrow();
        result();
        store(AiMessageType.INTERIM_RESPONSE, "Now the form.");
        call("form", "r2");

        assertThat(place.quietSince(shown, "form")).isTrue();
        // Still written to the user, right above the form.
        assertThat(place.repliedSince(shown)).isTrue();
    }

    @Test
    void theInterimReplyOfTheCallsOwnStepIsNoInterruptionForItsSecondCall() {
        call("table", "r1");
        final long shown = place.now().orElseThrow();
        result();
        store(AiMessageType.INTERIM_RESPONSE, "Checking, then the form.");
        call("check", "r2");
        result();
        call("form", "r2");

        assertThat(place.quietSince(shown, "form")).isTrue();
    }

    @Test
    void anInterimReplyOfAnEarlierStepIsSaidBetween() {
        call("table", "r1");
        final long shown = place.now().orElseThrow();
        result();
        store(AiMessageType.INTERIM_RESPONSE, "Let me look at something else.");
        call("read", "r2");
        result();
        call("form", "r3");

        assertThat(place.quietSince(shown, "form")).isFalse();
    }

    @Test
    void otherCallsWithNothingSaidAreQuiet() {
        call("table", "r1");
        final long shown = place.now().orElseThrow();
        result();
        call("read", "r2");
        result();
        call("form", "r3");

        assertThat(place.quietSince(shown, "form")).isTrue();
    }

    @Test
    void anAnswerAndANewQuestionAreSaidBetween() {
        call("table", "r1");
        final long shown = place.now().orElseThrow();
        result();
        store(AiMessageType.AI_RESPONSE, "The form will ask you.");
        store(AiMessageType.USER_MESSAGE, "show the form");
        call("form", "r2");

        assertThat(place.quietSince(shown, "form")).isFalse();
        assertThat(place.repliedSince(shown)).isTrue();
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
    void aSteerOrAnotherFormIsSaidBetween() {
        call("table", "r1");
        final long shown = place.now().orElseThrow();
        result();
        store(AiMessageType.QUEUED_STEER_MESSAGE, "wait");
        call("form", "r2");
        assertThat(place.quietSince(shown, "form")).isFalse();

        messages.clear();
        call("table", "r1");
        final long shownAgain = place.now().orElseThrow();
        store(AiMessageType.ELICITATION, "{}");
        result();
        call("form", "r2");
        assertThat(place.quietSince(shownAgain, "form")).isFalse();
    }

    @Test
    void aTableAndItsFormInOneStepAreQuiet() {
        store(AiMessageType.INTERIM_RESPONSE, "The set, then its form.");
        call("table", "r1");
        final long shown = place.now().orElseThrow();
        result();
        call("form", "r1");

        assertThat(place.quietSince(shown, "form")).isTrue();
    }

    @Test
    void noPlaceIsNeverQuiet() {
        assertThat(ChatPlace.NONE.now()).isEmpty();
        assertThat(ChatPlace.NONE.quietSince(0, "form")).isFalse();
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
        Mockito.when(aiDao.getMessagesById(Mockito.eq(CHAT), Mockito.any())).thenAnswer(invocation -> {
            final Collection<Integer> ids = invocation.getArgument(1);
            return messages.stream().filter(message -> ids.contains(message.getId())).toList();
        });
        return new StoredChatPlaces(aiDao);
    }
}
