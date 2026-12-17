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

import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestShownAgain {

    @Test
    void theReasonGivesTheTimePassedAndTheCallToMake() {
        assertThat(ShownAgain.why(250_000L, 90_000L, "tool confirm=true"))
                .isEqualTo("Shown again: 4 min 10 s passed since it was shown, more than 90 s; show it and call tool "
                           + "confirm=true straight after, in the same turn. ");
    }

    @Test
    void aChatThatShowsTablesShowsOneByItsCallAndDigestAndAnMcpClientShowsNone() {
        final List<String> shown = new ArrayList<>();
        final UserQuestions chatUser = new UserQuestions() {
            @Override
            public boolean canAsk() {
                return true;
            }

            @Override
            public ElicitResult ask(final String toolName,
                                    final String callId,
                                    final String intro,
                                    final Map<String, Object> form) {
                throw new AssertionError("Not asked");
            }

            @Override
            public boolean canShow() {
                return true;
            }

            @Override
            public boolean show(final String toolName,
                                final String callId,
                                final String key,
                                final String markdown) {
                shown.add(toolName + " " + callId + " " + key + " " + markdown);
                return true;
            }
        };
        final ToolCallContext chat = ToolCallContext.builder(ToolSession.chat(1)).userQuestions(chatUser).build();
        final ToolCall call = new ToolCall("c1", "tool", "{}");

        assertThat(ShownAgain.shownInChat(call, chat, "| a |")).isTrue();
        assertThat(shown).containsExactly("tool c1 table-" + Consent.reviewId("| a |") + " | a |");

        final ToolCallContext mcp = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"))).build();
        assertThat(ShownAgain.shownInChat(call, mcp, "| a |")).isFalse();
    }

    @Test
    void aMarkKnowsWhereTheChatStoodAndAnMcpClientHasNone() {
        final ChatTalk talk = new ChatTalk();
        final ToolCallContext chat = ToolCallContext.builder(ToolSession.chat(1)).chatPlace(talk).build();
        assertThat(ShownAgain.placeOf(chat)).containsEntry(ShownAgain.CHAT, "1").containsKey(ShownAgain.PLACE);

        final ToolCallContext mcp = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"))).build();
        assertThat(ShownAgain.placeOf(mcp)).isEmpty();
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
    void askingGivesTheShortMessageWhereTheDetailIsShownAndTheLongOneElsewhere() {
        // Decided by the user 2026-12-17: form wording short, supporting detail in the chat before the form.
        final ToolCall call = new ToolCall("c1", "tool", "{}");
        final BuildToolCalls.FormUser chatUser = BuildToolCalls.user(Map.of()).showingTables();
        final ToolCallContext chat = chatUser.chatContext();

        final ShownAgain.Asking shown = ShownAgain.asking(call, chat, null, null, null, "| detail |", 0L, "",
                "Short?", "Long, with the detail?");
        assertThat(shown.message()).isEqualTo("Short?");
        assertThat(shown.showsFirst()).isFalse();
        assertThat(chatUser.chat()).containsExactly("table: | detail |");
        // No detail: the long message, nothing shown.
        assertThat(ShownAgain.asking(call, chat, null, null, null, "", 0L, "", "Short?", "Long?").message())
                .isEqualTo("Long?");
        // A client over /mcp with no build to mark it shown in: the long message.
        final BuildToolCalls.FormUser mcpUser = BuildToolCalls.user(Map.of());
        assertThat(ShownAgain.asking(call, mcpUser.context(), null, null, null, "| detail |", 0L, "", "Short?",
                "Long?").message()).isEqualTo("Long?");
    }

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
