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

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestTurnSteps {

    private final List<AiChatMessage> turn = new ArrayList<>();

    @Test
    void responsesThatSayNothingAreEachAStepOfTheirOwn() {
        // Three responses that say nothing must not be given as one step, with three calls.
        call("a", null, "r1");
        result("a");
        call("b", null, "r2");
        result("b");
        call("c", null, "r3");
        result("c");

        assertThat(describe(TurnSteps.of(turn, false).beforeFirstWaiting())).containsExactly(
                "AI [a]", "RESULT a", "AI [b]", "RESULT b", "AI [c]", "RESULT c");
    }

    @Test
    void aResponsesCallsAreOneStepWithWhatItSaid() {
        call("a", "Checking both feeds.", "r1");
        call("b", "Checking both feeds.", "r1");
        result("a");
        result("b");
        // The same words said again, in a response of its own.
        call("c", "Checking both feeds.", "r2");
        result("c");

        assertThat(describe(TurnSteps.of(turn, false).beforeFirstWaiting())).containsExactly(
                "AI 'Checking both feeds.' [a, b]", "RESULT a", "RESULT b",
                "AI 'Checking both feeds.' [c]", "RESULT c");
    }

    @Test
    void aStepWaitingForTheUserIsGivenWholeOnceItsCallsAreFinished() {
        call("a", null, "r1");
        result("a");
        // The first call is waiting for approval, the second has run.
        call("b", "Creating the feed.", "r2");
        call("c", "Creating the feed.", "r2");
        result("c");
        steer("Leave it disabled.");
        final TurnSteps steps = TurnSteps.of(turn, false);

        assertThat(steps.waiting())
                .extracting(call -> call.record().callId())
                .containsExactly("b");
        assertThat(describe(steps.beforeFirstWaiting())).containsExactly("AI [a]", "RESULT a");
        // In the order the model made the calls, and then what the user added after them.
        assertThat(describe(steps.fromFirstWaiting(Map.of("b", "done")))).containsExactly(
                "AI 'Creating the feed.' [b, c]", "RESULT b", "RESULT c",
                "USER " + McpAgentChat.STEER_PREFIX + "Leave it disabled.");
        // Not finished (e.g. a run without tools): the call is left out.
        assertThat(describe(steps.fromFirstWaiting(Map.of()))).containsExactly(
                "AI 'Creating the feed.' [c]", "RESULT c",
                "USER " + McpAgentChat.STEER_PREFIX + "Leave it disabled.");
    }

    @Test
    void anEarlierTurnIsGivenWithOnlyItsAnsweredCalls() {
        call("a", null, "r1");
        call("b", null, "r1");
        result("b");
        call("c", null, "r2");

        assertThat(describe(TurnSteps.of(turn, true).answeredOnly())).containsExactly("AI [b]", "RESULT b");
    }

    @Test
    void callsStoredBeforeTheirResponseWasRecordedAreGroupedByWhatWasSaid() {
        // Rows stored before the response id was kept, read back from JSON without one.
        turn.add(message(AiMessageType.TOOL_CALL,
                "{\"callId\":\"a\",\"tool\":\"t\",\"arguments\":\"{}\",\"rationale\":\"Checking.\"}"));
        turn.add(message(AiMessageType.TOOL_CALL,
                "{\"callId\":\"b\",\"tool\":\"t\",\"arguments\":\"{}\",\"rationale\":\"Checking.\"}"));
        turn.add(message(AiMessageType.TOOL_CALL, "{\"callId\":\"c\",\"tool\":\"t\",\"arguments\":\"{}\"}"));
        turn.add(message(AiMessageType.TOOL_CALL, "{\"callId\":\"d\",\"tool\":\"t\",\"arguments\":\"{}\"}"));
        result("a");
        result("b");
        result("c");
        result("d");
        // A call stored since, which is a step of its own.
        call("e", null, "r1");
        result("e");

        assertThat(JsonUtil.readValue(turn.getFirst().getMessage(), ToolCallRecord.class).responseId()).isNull();
        assertThat(describe(TurnSteps.of(turn, false).beforeFirstWaiting())).containsExactly(
                "AI 'Checking.' [a, b]", "RESULT a", "RESULT b",
                "AI [c, d]", "RESULT c", "RESULT d",
                "AI [e]", "RESULT e");
    }

    @Test
    void whatTheModelSaidIsGivenAsItSaidIt() {
        // Some models send a line break before their calls.
        call("a", "\n\n", "r1");
        result("a");
        call("b", "", "r2");
        result("b");

        final List<ChatMessage> messages = TurnSteps.of(turn, false).beforeFirstWaiting();

        assertThat(((AiMessage) messages.get(0)).text()).isEqualTo("\n\n");
        assertThat(((AiMessage) messages.get(2)).text()).isNull();
    }

    @Test
    void aTableTheUserWasShownIsNotGivenAgain() {
        call("a", null, "r1");
        turn.add(message(AiMessageType.TOOL_RESULT, new ToolResultRecord("a", "t", false,
                "{\"status\":\"needs_showing\",\"table\":\"| x |\",\"hint\":\"Show it.\"}", null, 10, 1, null)));

        final List<ChatMessage> messages = TurnSteps.of(turn, false).beforeFirstWaiting();

        assertThat(((ToolExecutionResultMessage) messages.get(1)).text()).doesNotContain("| x |");
    }

    private void call(final String callId, final String said, final String responseId) {
        turn.add(message(AiMessageType.TOOL_CALL, new ToolCallRecord(callId, "t", "{}", said, responseId)));
    }

    private void result(final String callId) {
        turn.add(message(AiMessageType.TOOL_RESULT, new ToolResultRecord(callId, "t", false, "result " + callId,
                null, 8, 1, null)));
    }

    private void steer(final String text) {
        turn.add(message(AiMessageType.STEER_MESSAGE, text));
    }

    private AiChatMessage message(final AiMessageType type, final Object record) {
        return message(type, JsonUtil.writeValueAsString(record, false));
    }

    private AiChatMessage message(final AiMessageType type, final String text) {
        return new AiChatMessage(turn.size() + 2, 1, 0L, type, null, text, 1, null);
    }

    // Each message in a line: a step's text and call ids, a result's call id, or the user's text.
    private static List<String> describe(final List<ChatMessage> messages) {
        return messages.stream()
                .map(message -> switch (message) {
                    case final AiMessage ai -> "AI " + (ai.text() != null
                            ? "'" + ai.text() + "' "
                            : "") + ai.toolExecutionRequests().stream()
                            .map(ToolExecutionRequest::id)
                            .toList();
                    case final ToolExecutionResultMessage result -> "RESULT " + result.id();
                    case final UserMessage user -> "USER " + user.singleText();
                    default -> message.toString();
                })
                .toList();
    }
}
