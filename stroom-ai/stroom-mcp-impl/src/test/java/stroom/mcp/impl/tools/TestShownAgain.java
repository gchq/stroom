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

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolSession;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestShownAgain {

    @Test
    void theReasonGivesTheTimePassedAndTheCallToMake() {
        assertThat(ShownAgain.why(250_000L, 90_000L, "tool confirm=true", false))
                .isEqualTo("Shown again: 4 min 10 s passed since it was shown, more than 90 s; show it and call tool "
                           + "confirm=true straight after, in the same turn. ");
    }

    @Test
    void inTheChatTheReasonLeavesTheShowingToTheChatAndSaysToCallNow() {
        // Seen twice in chat 220: the agent ended its turn after the table (decided by the user 2026-12-11).
        assertThat(ShownAgain.why(250_000L, 90_000L, "tool confirm=true", true))
                .isEqualTo("Shown again: 4 min 10 s passed since it was shown, more than 90 s; call tool "
                           + "confirm=true now, in this same turn, before replying. ");
    }

    @Test
    void aChatThatKnowsWhereItStandsDecidesByWhatWasSaidAndAnMcpClientByTime() {
        final ChatTalk talk = new ChatTalk();
        final ToolCallContext chat = ToolCallContext.builder(ToolSession.chat(1)).chatPlace(talk).build();
        final Map<String, Object> mark = ShownAgain.placeOf(chat);
        assertThat(mark).containsEntry(ShownAgain.CHAT, "1").containsKey(ShownAgain.PLACE);

        assertThat(ShownAgain.quietInChat(chat, mark.get(ShownAgain.CHAT), mark.get(ShownAgain.PLACE), "c"))
                .contains(true);
        // Shown in another chat, or with no place (over /mcp): not right above the form.
        assertThat(ShownAgain.quietInChat(chat, "2", mark.get(ShownAgain.PLACE), "c")).contains(false);
        assertThat(ShownAgain.quietInChat(chat, null, null, "c")).contains(false);
        talk.userAsks();
        assertThat(ShownAgain.quietInChat(chat, mark.get(ShownAgain.CHAT), mark.get(ShownAgain.PLACE), "c"))
                .contains(false);

        final ToolCallContext mcp = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"))).build();
        assertThat(ShownAgain.placeOf(mcp)).isEmpty();
        assertThat(ShownAgain.quietInChat(mcp, null, null, "c")).isEmpty();
        assertThat(ShownAgain.notRepliedInChat(mcp, null, null)).isFalse();
    }

    @Test
    void aFormAnsweredInTheChatWaitsForAReply() {
        final ChatTalk talk = new ChatTalk();
        final ToolCallContext chat = ToolCallContext.builder(ToolSession.chat(1)).chatPlace(talk).build();
        final Map<String, Object> mark = ShownAgain.placeOf(chat);
        talk.anotherCall();
        assertThat(ShownAgain.notRepliedInChat(chat, mark.get(ShownAgain.CHAT), mark.get(ShownAgain.PLACE)))
                .isTrue();
        talk.agentReplies();
        assertThat(ShownAgain.notRepliedInChat(chat, mark.get(ShownAgain.CHAT), mark.get(ShownAgain.PLACE)))
                .isFalse();
    }

    // The rule every table shown before its form keeps: in view up to 90 s after it was shown, and late after.
    @Test
    void aTableIsFreshUpTo90SecondsAndLateAfter() {
        assertThat(ShownAgain.fresh(1_000L, 91_000L)).isTrue();
        assertThat(ShownAgain.late(1_000L, 91_000L)).isEmpty();
        assertThat(ShownAgain.fresh(1_000L, 91_001L)).isFalse();
        assertThat(ShownAgain.late(1_000L, 251_000L)).contains(250_000L);
    }

    @Test
    void durationsAreReadable() {
        assertThat(ShownAgain.duration(0L)).isEqualTo("0 s");
        assertThat(ShownAgain.duration(45_400L)).isEqualTo("45 s");
        assertThat(ShownAgain.duration(90_001L)).isEqualTo("1 min 30 s");
        assertThat(ShownAgain.duration(300_000L)).isEqualTo("5 min");
        assertThat(ShownAgain.duration(3_900_000L)).isEqualTo("1 h 5 min");
        assertThat(ShownAgain.duration(7_319_000L)).isEqualTo("2 h 1 min");
        assertThat(ShownAgain.duration(-5L)).isEqualTo("0 s");
    }
}
