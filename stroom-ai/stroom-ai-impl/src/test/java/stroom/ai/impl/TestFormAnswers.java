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

import stroom.ai.impl.ElicitationRecord.Status;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestFormAnswers {

    /// The line of [#groupForm] answered with ExchangeOnline and MicrosoftTeams, called Messaging.
    static final String GROUP_LINE = "Source type group (record_source_types): Source types to put in the group = "
                                     + "ExchangeOnline, MicrosoftTeams; What is the group called? = Messaging";

    @Test
    void aFormsLineGivesItsTitleTheToolAndEachQuestionsTitleWithTheAnswer() {
        assertThat(FormAnswers.line(groupForm(Status.ACCEPTED, groupAnswer("Messaging"), "call-2#form:group-1a")))
                .isEqualTo(GROUP_LINE);
    }

    @Test
    void anOptionIsGivenByItsTitleAndAYesOrNoAsSuch() {
        final Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("a1", Map.of("type", "string", "title", "How should it be kept?",
                "oneOf", List.of(Map.of("const", "keep", "title", "Keep as written"),
                        Map.of("const", "drop", "title", "Leave out"))));
        properties.put("ok", Map.of("type", "boolean", "title", "Promote it?"));
        final ElicitationRecord form = new ElicitationRecord(ElicitationRecord.KIND, Status.ACCEPTED, "Stroom AI",
                "draft_translation_mapping", "Stand-in values\nThe values below look like placeholders.",
                Map.of("type", "object", "properties", properties), 0L, Map.of("a1", "drop", "ok", true), "c#form:x");

        // With no title of its own, the form is named by the first line of what it says.
        assertThat(FormAnswers.line(form)).isEqualTo("Stand-in values (draft_translation_mapping): How should it be "
                                                     + "kept? = Leave out; Promote it? = yes");
    }

    @Test
    void aDeclinedFormIsSaidBrieflyAndOneNotAnsweredIsLeftOut() {
        final List<AiChatMessage> messages = List.of(
                message(1, AiMessageType.USER_MESSAGE, "onboard it"),
                form(2, groupForm(Status.DECLINED, null, "call-1#form:group-1a")),
                form(3, groupForm(Status.CANCELLED, null, "call-2#form:group-1a")),
                form(4, groupForm(Status.SUPERSEDED, null, "call-3#form:group-1a")),
                form(5, groupForm(Status.PENDING, null, "call-4#form:group-1a")));

        final FormAnswers answers = FormAnswers.of(messages);

        assertThat(answers.forCall("call-1")).containsExactly("Source type group (record_source_types): declined");
        assertThat(answers.forCall("call-2")).isEmpty();
        assertThat(answers.forCall("call-3")).isEmpty();
        assertThat(answers.forCall("call-4")).isEmpty();
    }

    @Test
    void aLongFreeTextAnswerIsCutAtItsCapSayingWhereTheWholeIs() {
        final String corrections = "x".repeat(1_500);
        final ElicitationRecord form = groupForm(Status.ACCEPTED, groupAnswer(corrections), "c#form:g");

        final String line = FormAnswers.line(form);

        assertThat(line).contains("What is the group called? = " + "x".repeat(FormAnswers.VALUE_MAX_CHARS) + "… [cut "
                                  + "at 1,000 of 1,500 characters: read_turn shows the whole answer]")
                .doesNotContain("x".repeat(FormAnswers.VALUE_MAX_CHARS + 1));
        // An answer at the cap is kept whole, and read_turn gives the whole of a longer one.
        assertThat(FormAnswers.line(groupForm(Status.ACCEPTED, groupAnswer("y".repeat(1_000)), "c")))
                .endsWith("= " + "y".repeat(1_000));
        assertThat(FormAnswers.line(form, Integer.MAX_VALUE)).endsWith("= " + corrections);
    }

    @Test
    void theAnswersAreOfTheLatestQuestionsTurnByTheCallThatAskedThem() {
        final List<AiChatMessage> messages = List.of(
                message(1, AiMessageType.USER_MESSAGE, "earlier question"),
                form(2, groupForm(Status.ACCEPTED, groupAnswer("Old"), "call-2#form:group-1a")),
                message(3, AiMessageType.USER_MESSAGE, "onboard it"),
                form(4, groupForm(Status.ACCEPTED, groupAnswer("Messaging"), "call-2#form:group-1a")),
                // A form asked again by the call made again is one answer.
                form(5, groupForm(Status.ACCEPTED, groupAnswer("Messaging"), "call-2#form:group-1a")),
                // An MCP server's form has no call id: it is the call's made last before it.
                call(6, "call-7", "mcp_tool"),
                form(7, new ElicitationRecord(ElicitationRecord.KIND, Status.ACCEPTED, "server", "mcp_tool",
                        "Go ahead?", Map.of("type", "object", "properties", Map.of("go", Map.of("type", "boolean",
                        "title", "Go ahead?"))), 0L, Map.of("go", false), null)));

        final FormAnswers answers = FormAnswers.of(messages);

        assertThat(answers.forCall("call-2")).containsExactly(GROUP_LINE);
        assertThat(answers.forCall("call-7")).containsExactly("Go ahead? (mcp_tool): Go ahead? = no");
        assertThat(answers.forCall("call-9")).isEmpty();
        assertThat(FormAnswers.needsCalls(messages)).isTrue();
        assertThat(FormAnswers.needsCalls(messages.subList(0, 5))).isFalse();
    }

    /// @param status  Where the form got to.
    /// @param content The answer, or null.
    /// @param callId  The form's id.
    /// @return record_source_types' form for a source type group.
    static ElicitationRecord groupForm(final Status status, final Map<String, Object> content, final String callId) {
        final Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("picked", Map.of("type", "array", "title", "Source types to put in the group",
                "items", Map.of("type", "string", "anyOf", List.of(
                        Map.of("const", "ExchangeOnline", "title", "ExchangeOnline"),
                        Map.of("const", "MicrosoftTeams", "title", "MicrosoftTeams"),
                        Map.of("const", "SharePoint", "title", "SharePoint")))));
        properties.put("text", Map.of("type", "string", "title", "What is the group called?"));
        final Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("title", "Source type group");
        schema.put("properties", properties);
        return new ElicitationRecord(ElicitationRecord.KIND, status, "Stroom AI", "record_source_types",
                "Which source types go in the group?", schema, 0L, content, callId);
    }

    /// @param name The group's name.
    /// @return An answer to [#groupForm]: ExchangeOnline and MicrosoftTeams, and the name.
    static Map<String, Object> groupAnswer(final String name) {
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("picked", List.of("ExchangeOnline", "MicrosoftTeams"));
        answer.put("text", name);
        return answer;
    }

    /// @param id   The message's id.
    /// @param form The form.
    /// @return The form as stored.
    static AiChatMessage form(final int id, final ElicitationRecord form) {
        return message(id, AiMessageType.ELICITATION, JsonUtil.writeValueAsString(form, false));
    }

    private static AiChatMessage call(final int id, final String callId, final String tool) {
        return message(id, AiMessageType.TOOL_CALL, JsonUtil.writeValueAsString(
                new ToolCallRecord(callId, tool, "{}", null), false));
    }

    /// @param id   The message's id.
    /// @param type Its type.
    /// @param text Its text.
    /// @return The message, in chat 1.
    static AiChatMessage message(final int id, final AiMessageType type, final String text) {
        return new AiChatMessage(id, 1, 0L, type, null, text, 1, null);
    }
}
