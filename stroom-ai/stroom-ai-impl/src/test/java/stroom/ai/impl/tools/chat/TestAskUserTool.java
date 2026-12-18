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

package stroom.ai.impl.tools.chat;

import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.ChatToolCallContexts;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.workspace.ChatWorkspace;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult.Action;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAskUserTool {

    private static final int CHAT_ID = 7;
    private static final String ARGUMENTS = """
            {"intro": "A few decisions before I save the translation",
             "questions": [
               {"question": "Which action element for tweets?", "label": "Tweet action",
                "options": ["Unknown, with the fields as Data", "Create"],
                "recommended": "Unknown, with the fields as Data"},
               {"question": "Which schema version?", "label": "Schema version", "options": ["3.4.2", "3.2.3"],
                "recommended": "3.4.2", "allow_custom": false}]}""";

    private final McpElicitations elicitations = Mockito.mock(McpElicitations.class);
    private final AiChatRunManager runManager = Mockito.mock(AiChatRunManager.class);
    private final AskUserTool tool = new AskUserTool();

    @Test
    void theQuestionsAreAskedAsAFormAndTheAnswersGoToTheModel() {
        Mockito.when(elicitations.askUser(Mockito.eq(CHAT_ID), Mockito.eq("ask_user"), Mockito.any(),
                        Mockito.anyString(), Mockito.any()))
                .thenReturn(new ElicitResult(Action.ACCEPT,
                        Map.of("q1", "Another tweet action", "q1_typed", " A Social element, if there is one ",
                                "q2", "3.4.2"), null));

        final String result = run(ARGUMENTS);

        @SuppressWarnings("unchecked") final ArgumentCaptor<Map<String, Object>> form =
                ArgumentCaptor.forClass(Map.class);
        // With the call's id, so the run can stop until the user answers, and carry on from the call.
        Mockito.verify(elicitations).askUser(Mockito.eq(CHAT_ID), Mockito.eq("ask_user"), Mockito.eq("1"),
                Mockito.eq("A few decisions before I save the translation"), form.capture());
        @SuppressWarnings("unchecked") final Map<String, Map<String, Object>> properties =
                (Map<String, Map<String, Object>>) form.getValue().get("properties");
        // Options the user may add to end in another answer, which shows a box for it (decided by the user
        // 2026-12-18, from chat 243: never a box standing alone under the options); ones they can't are the only
        // answers allowed.
        assertThat(properties.get("q1"))
                .containsEntry("title", "Tweet action")
                .containsEntry("oneOf", List.of(
                        Map.of("const", "Unknown, with the fields as Data", "title",
                                "Unknown, with the fields as Data"),
                        Map.of("const", "Create", "title", "Create"),
                        Map.of("const", "Another tweet action", "title", "Another tweet action")))
                .containsEntry("default", "Unknown, with the fields as Data")
                .doesNotContainKey("examples")
                .doesNotContainKey("x-stroom-placeholder")
                .doesNotContainKey("enum");
        assertThat(properties.get("q1_typed"))
                .containsEntry("type", "string")
                .containsEntry("x-stroom-typed-for", Map.of("field", "q1", "options", List.of("Another tweet action")))
                .containsEntry("x-stroom-placeholder", "Another tweet action");
        assertThat(properties).doesNotContainKey("q2_typed");
        assertThat(properties.get("q2"))
                .containsEntry("enum", List.of("3.4.2", "3.2.3"))
                .doesNotContainKey("examples");
        assertThat(form.getValue().get("required")).isEqualTo(List.of("q1", "q2"));

        assertThat(result).isEqualTo("""
                The user answered:
                - Which action element for tweets?
                  A Social element, if there is one (in their own words)
                - Which schema version?
                  3.4.2""");
    }

    @Test
    void declinedOrUnansweredQuestionsSaySo() {
        Mockito.when(elicitations.askUser(Mockito.anyInt(), Mockito.anyString(), Mockito.any(),
                Mockito.anyString(), Mockito.any())).thenReturn(new ElicitResult(Action.DECLINE, null, null));
        assertThat(run(ARGUMENTS)).contains("chose not to answer");

        Mockito.when(elicitations.askUser(Mockito.anyInt(), Mockito.anyString(), Mockito.any(),
                Mockito.anyString(), Mockito.any())).thenReturn(new ElicitResult(Action.CANCEL, null, null));
        assertThat(run(ARGUMENTS)).contains("were not answered").contains("Don't carry on as if they had");
    }

    @Test
    void questionsPutAsideByAMessageTellTheAgentToReplyToIt() {
        // The message comes before the re-made call's result in the agent's context, so it is quoted, not said to
        // follow.
        Mockito.when(elicitations.askUser(Mockito.anyInt(), Mockito.anyString(), Mockito.any(),
                Mockito.anyString(), Mockito.any())).thenReturn(new ElicitResult(Action.CANCEL, null,
                Map.of(McpElicitations.SENT_INSTEAD, "Why do you need to know?")));

        assertThat(run(ARGUMENTS)).contains("sent a message instead", "\"Why do you need to know?\"",
                        "Reply to their message first", "Don't call ask_user again")
                .doesNotContain("which follows");
    }

    @Test
    void anAbsentUserIsNotAsked() {
        Mockito.when(runManager.isUnattended(CHAT_ID)).thenReturn(true);

        assertThat(run(ARGUMENTS)).startsWith("Not asked: the user isn't watching");
        Mockito.verifyNoInteractions(elicitations);
    }

    @Test
    void badQuestionsAreRefused() {
        assertThat(run("{\"questions\": []}")).startsWith("Error: Give the questions as a list of at least one.");
        assertThat(run("{\"questions\": [{\"options\": [\"a\"]}]}")).contains("needs its question");
        assertThat(run("{\"questions\": [{\"question\": \"Which?\", \"allow_custom\": false}]}"))
                .contains("needs options");
        assertThatThrownBy(() -> AskUserTool.questions("{\"questions\": [" + "{\"question\": \"Q\"},".repeat(8)
                                                       + "{\"question\": \"Q\"}]}"))
                .hasMessageContaining("at most 8");
        Mockito.verifyNoInteractions(elicitations);
    }

    @Test
    void anOverLongOptionLabelIsRefusedRatherThanCut() {
        final String longLabel = "Use the existing feed and add a second translation for the new format "
                                 + "x".repeat(AskUserTool.MAX_OPTION_LABEL_CHARS);
        final String question = "{\"questions\": [{\"question\": \"Which?\", \"options\": [\"" + longLabel
                                + "\", \"New feed\"], \"recommended\": \"" + longLabel + "\"}]}";

        assertThat(run(question))
                .startsWith("Error: The option 'Use the existing feed")
                .contains("may be at most " + AskUserTool.MAX_OPTION_LABEL_CHARS)
                .contains("put the detail in its description")
                .contains("nothing was asked");
        Mockito.verifyNoInteractions(elicitations);
    }

    @Test
    void anOverLongOptionDescriptionIsRefusedRatherThanCut() {
        final String question = "{\"questions\": [{\"question\": \"Which?\", \"options\": [{\"label\": \"A\", "
                                + "\"description\": \"" + "d".repeat(AskUserTool.MAX_OPTION_DESCRIPTION_CHARS + 1)
                                + "\"}, \"B\"]}]}";

        assertThat(run(question))
                .startsWith("Error: An option's description may be at most "
                            + AskUserTool.MAX_OPTION_DESCRIPTION_CHARS);
        Mockito.verifyNoInteractions(elicitations);
    }

    @Test
    void optionsAtTheirLimitsAreKeptWholeAndTheRecommendedOneMatches() {
        final String label = "L".repeat(AskUserTool.MAX_OPTION_LABEL_CHARS);
        final String description = "d".repeat(AskUserTool.MAX_OPTION_DESCRIPTION_CHARS);
        final List<AskUserTool.Question> questions = AskUserTool.questions(
                "{\"questions\": [{\"question\": \"Which?\", \"options\": [{\"label\": \"" + label
                + "\", \"description\": \"" + description + "\"}, \"B\"], \"recommended\": \"" + label
                + "\"}]}");

        assertThat(questions.getFirst().options()).containsExactly(label, "B");
        assertThat(questions.getFirst().optionDescriptions()).containsExactly(description, "");
        assertThat(questions.getFirst().recommended()).isEqualTo(label);
    }

    @Test
    void questionsTooLargeForOneFormAreRefusedWithTheLimitsSoTheyCanBeAskedShorter() {
        // Each question and option within its own limit, but 8 questions of 6 long options, with what each means,
        // come to more than one form can show; and the intro has no limit of its own.
        final String option = "{\"label\": \"%d" + "o".repeat(AskUserTool.MAX_OPTION_LABEL_CHARS - 1) + "\", "
                              + "\"description\": \"" + "d".repeat(AskUserTool.MAX_OPTION_DESCRIPTION_CHARS)
                              + "\"}";
        final String options = String.join(", ", IntStream.range(0, AskUserTool.MAX_OPTIONS)
                .mapToObj(i -> option.formatted(i)).toList());
        final String question = "{\"question\": \"" + "q".repeat(AskUserTool.MAX_QUESTION_CHARS) + "\", "
                                + "\"label\": \"Q\", \"options\": [" + options + "]}";
        final String tooMany = "{\"questions\": [" + String.join(", ", Collections.nCopies(
                AskUserTool.MAX_QUESTIONS, question)) + "]}";
        final String longIntro = "{\"intro\": \"" + "i".repeat(3_000) + "\", "
                                 + "\"questions\": [{\"question\": \"Which?\"}]}";

        assertThat(run(tooMany)).startsWith("Error: These questions can't be shown in one form, as its form is too "
                                            + "large")
                .contains("at most 16000 characters together")
                .contains("Ask fewer questions at a time, or make them shorter, and call again");
        assertThat(run(longIntro)).contains("as its message is too long").contains("The intro may be at most 2000");
        Mockito.verifyNoInteractions(elicitations);
    }

    @Test
    void aRecommendationThatIsNotAnOptionIsLeftOut() {
        final List<AskUserTool.Question> questions = AskUserTool.questions(
                "{\"questions\": [{\"question\": \"Which?\", \"options\": [\"a\", \"a\", \" b \"], "
                + "\"recommended\": \"c\"}]}");

        assertThat(questions).singleElement().satisfies(question -> {
            assertThat(question.options()).containsExactly("a", "b");
            assertThat(question.recommended()).isNull();
            assertThat(question.allowCustom()).isTrue();
        });
        assertThat(AskUserTool.form(questions).toString()).doesNotContain("default");
    }

    @Test
    void optionsGivenWithWhatTheyMeanAreShownByTheirLabels() {
        // As a model gave them, though it is asked for text: shown as "{label=4.1.0, description=...}" before.
        final List<AskUserTool.Question> questions = AskUserTool.questions("""
                {"questions": [{"question": "Which event-logging version?",
                  "options": [{"label": "4.1.0", "description": "Newest this Stroom holds."},
                              {"label": "4.0.2"},
                              "3.x"],
                  "recommended": "4.1.0"}]}""");

        assertThat(questions).singleElement().satisfies(question -> {
            assertThat(question.options()).containsExactly("4.1.0", "4.0.2", "3.x");
            assertThat(question.optionDescriptions()).containsExactly("Newest this Stroom holds.", "", "");
            assertThat(question.recommended()).isEqualTo("4.1.0");
        });
        @SuppressWarnings("unchecked") final Map<String, Map<String, Object>> properties =
                (Map<String, Map<String, Object>>) AskUserTool.form(questions).get("properties");
        assertThat(properties.get("q1"))
                .containsEntry("optionDescriptions", List.of("Newest this Stroom holds.", "", "", ""));
        assertThat((List<?>) properties.get("q1").get("oneOf")).hasSize(4);
    }

    @Test
    void optionsWithoutDescriptionsGiveNone() {
        final List<AskUserTool.Question> questions = AskUserTool.questions(
                "{\"questions\": [{\"question\": \"Which?\", \"options\": [\"a\", {\"value\": \"b\"}, {}]}]}");

        assertThat(questions).singleElement()
                .satisfies(question -> assertThat(question.options()).containsExactly("a", "b"));
        assertThat(AskUserTool.form(questions).toString()).doesNotContain("optionDescriptions");
    }

    @Test
    void eachQuestionsLabelIsItsTabAndTheQuestionIsAskedUnderIt() {
        // Chat 232: the ECS index plan's questions, up to 200 characters, were their own tabs' labels, cut short.
        final List<AskUserTool.Question> questions = AskUserTool.questions(ARGUMENTS);

        @SuppressWarnings("unchecked") final Map<String, Map<String, Object>> properties =
                (Map<String, Map<String, Object>>) AskUserTool.form(questions).get("properties");
        assertThat(properties.get("q1"))
                .containsEntry("title", "Tweet action")
                .containsEntry("description", "Which action element for tweets?");
        assertThat(properties.get("q2"))
                .containsEntry("title", "Schema version")
                .containsEntry("description", "Which schema version?");
    }

    @Test
    void aBoxForTheUsersOwnWordsHasAPlaceholder() {
        // Decided by the user 2026-12-18: a placeholder on every text box, what it is for where there is no example.
        final List<AskUserTool.Question> questions = AskUserTool.questions("""
                {"questions": [{"label": "Free", "question": "Anything else?"},
                  {"label": "Own", "question": "Which?", "options": ["a", "b"]},
                  {"label": "Fixed", "question": "Which one?", "options": ["a", "b"], "allow_custom": false}]}""");

        @SuppressWarnings("unchecked") final Map<String, Map<String, Object>> properties =
                (Map<String, Map<String, Object>>) AskUserTool.form(questions).get("properties");
        assertThat(properties.get("q1")).containsEntry("x-stroom-placeholder", "Your answer");
        // Never "Your own answer", which says nothing of what the answer is for (chat 243).
        assertThat(properties.get("q2")).doesNotContainKey("x-stroom-placeholder");
        assertThat(properties.get("q2_typed")).containsEntry("x-stroom-placeholder", "Another own");
        assertThat(properties.get("q3")).doesNotContainKey("x-stroom-placeholder");
        assertThat(properties).doesNotContainKey("q3_typed");
        // A single question without a label: another answer.
        @SuppressWarnings("unchecked") final Map<String, Map<String, Object>> single =
                (Map<String, Map<String, Object>>) AskUserTool.form(AskUserTool.questions(
                        "{\"questions\": [{\"question\": \"Which?\", \"options\": [\"a\"]}]}")).get("properties");
        assertThat(single.get("q1_typed")).containsEntry("x-stroom-placeholder", "Another answer");
    }

    @Test
    void aQuestionsOwnPlaceholderIsItsBoxsExampleBeforeWhatItIsFor() {
        // Agreed with the user 2026-12-18, from chat 243: ask_user is where the model writes the form, so its
        // question may give the box's example, e.g. a valid index name, never "Your own answer".
        final List<AskUserTool.Question> questions = AskUserTool.questions("""
                {"questions": [{"label": "Index name", "question": "Which index name?",
                  "options": ["azure-audit-v1.0 (as drafted)", "stroom-ecs-azure-audit-v1"],
                  "placeholder": " stroom-ecs-azure-messaging-v1 "},
                  {"label": "Notes", "question": "Anything else?", "placeholder": "Skip the test feeds"},
                  {"label": "Plain", "question": "Which?", "options": ["a"]}]}""");

        @SuppressWarnings("unchecked") final Map<String, Map<String, Object>> properties =
                (Map<String, Map<String, Object>>) AskUserTool.form(questions).get("properties");
        assertThat(properties.get("q1_typed"))
                .containsEntry("x-stroom-placeholder", "stroom-ecs-azure-messaging-v1 (another index name)");
        assertThat(properties.get("q2")).containsEntry("x-stroom-placeholder", "Skip the test feeds (your answer)");
        assertThat(properties.get("q3_typed")).containsEntry("x-stroom-placeholder", "Another plain");
        // Its schema says so in one line.
        assertThat(tool.definition().toString()).contains("placeholder");
        // Refused rather than cut, as an option's label is.
        assertThatThrownBy(() -> AskUserTool.questions("{\"questions\": [{\"question\": \"Which?\", "
                                                       + "\"placeholder\": \"" + "x".repeat(121) + "\"}]}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("placeholder");
    }

    @Test
    void anOptionChosenIsTheAnswerAndTheBoxsTextOnlyWithAnotherAnswer() {
        final List<AskUserTool.Question> questions = AskUserTool.questions(ARGUMENTS);

        // Text left in the box after choosing an option is not the answer; a client sending the user's words as the
        // choice itself still gives them.
        assertThat(AskUserTool.answers(questions, Map.of("q1", "Create", "q1_typed", "stale", "q2", "3.4.2")))
                .contains("  Create\n").doesNotContain("stale");
        assertThat(AskUserTool.answers(questions, Map.of("q1", "Something else", "q2", "3.4.2")))
                .contains("Something else (in their own words)");
        // Another answer chosen with an empty box: no answer.
        assertThat(AskUserTool.answers(questions, Map.of("q1", "Another tweet action", "q2", "3.4.2")))
                .contains("(no answer)").doesNotContain("Another tweet action");
    }

    @Test
    void aSingleQuestionNeedsNoLabel() {
        final List<AskUserTool.Question> questions = AskUserTool.questions(
                "{\"questions\": [{\"question\": \"Which environment is it?\", \"options\": [\"Production\"]}]}");

        @SuppressWarnings("unchecked") final Map<String, Map<String, Object>> properties =
                (Map<String, Map<String, Object>>) AskUserTool.form(questions).get("properties");
        assertThat(properties.get("q1"))
                .containsEntry("title", "Which environment is it?")
                .doesNotContainKey("description");
    }

    @Test
    void questionsWithoutLabelsAreRefusedWhenThereAreTwoOrMore() {
        final String unlabelled = """
                {"questions": [{"question": "Should Send/Source/User also feed user.target?", "label": "Target user",
                                "options": ["Yes", "No"]},
                               {"question": "Is the field plan as drafted acceptable?", "options": ["Yes", "No"]}]}""";

        assertThat(run(unlabelled))
                .startsWith("Error: ")
                .contains("'Is the field plan as drafted acceptable?' has no label")
                .contains("under " + AskUserTool.MAX_QUESTION_LABEL_CHARS + " characters")
                .contains("nothing was asked");
        Mockito.verifyNoInteractions(elicitations);
    }

    @Test
    void anOverLongQuestionLabelIsRefusedRatherThanCut() {
        final String label = "L".repeat(AskUserTool.MAX_QUESTION_LABEL_CHARS + 1);
        final String overLong = "{\"questions\": [{\"question\": \"Which?\", \"label\": \"" + label
                                + "\", \"options\": [\"a\"]}]}";

        assertThat(run(overLong))
                .startsWith("Error: The label '" + label + "'")
                .contains("may be at most " + AskUserTool.MAX_QUESTION_LABEL_CHARS)
                .contains("nothing was asked");
        assertThat(AskUserTool.questions(overLong.replace(label, label.substring(1))).getFirst().label())
                .hasSize(AskUserTool.MAX_QUESTION_LABEL_CHARS);
        Mockito.verifyNoInteractions(elicitations);
    }

    @Test
    void whileATablesReviewedCallIsStillToMakeNothingIsAskedAndTheCallIsNamed() {
        // Seen in chat 238: record_source_types gave its table to review (needs_review), whose reviewed call's form
        // asks the user which source types go in the group; the agent asked them itself first, with buttons, and
        // the form asked again. Decided by the user 2026-12-17: refused, no form shown.
        Mockito.when(elicitations.reviewedCallPending(CHAT_ID)).thenReturn(Optional.of(
                new McpElicitations.ReviewedCall("record_source_types", "5f2c9a1b7d3e")));

        final String result = run(ARGUMENTS);

        assertThat(result).isEqualTo("Not asked: first call record_source_types again with reviewed='5f2c9a1b7d3e', "
                                     + "as its hint says: its form asks the user. Don't ask them yourself.");
        Mockito.verify(elicitations, Mockito.never()).askUser(Mockito.anyInt(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any());
    }

    private String run(final String arguments) {
        return tool.execute(new ToolCall("1", "ask_user", arguments),
                new ChatToolCallContexts(Mockito.mock(ChatWorkspace.class), () -> elicitations,
                        () -> runManager).forChat(CHAT_ID)).text();
    }
}
