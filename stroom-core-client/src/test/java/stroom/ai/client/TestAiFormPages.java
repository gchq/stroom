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

package stroom.ai.client;

import stroom.ai.client.AiElicitationForm.Choice;
import stroom.ai.client.AiElicitationForm.Field;
import stroom.ai.client.AiFormPages.Question;
import stroom.ai.client.AiFormPages.ReviewLine;
import stroom.ai.client.AiFormPages.TabState;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestAiFormPages {

    private static final Field NAME = choice("a1", "System/Name", true, "acme-fw",
            AiElicitationForm.choice("acme-fw", "Acme Firewall", "Seen in 412 records", "records", "AcmeFW"),
            AiElicitationForm.choice("acme", "Acme", null, "header", null),
            AiElicitationForm.choice("other", "Type my own", null, null, null));
    private static final Field NAME_TYPED = typed("a1_typed", "Your own name", "a1", "other");
    private static final Field ENVIRONMENT = choice("a2", "Environment", false, null,
            AiElicitationForm.choice("prod", "Production", null, null, null),
            AiElicitationForm.choice("test", "Test", null, null, null));

    @Test
    void aOneOfChoiceKeepsItsDescriptionSourceAndShownValue() {
        final Choice choice = AiElicitationForm.choice("acme-fw", "Acme Firewall", "Seen in 412 records",
                "records", "AcmeFW");

        assertThat(choice).isEqualTo(new Choice("acme-fw", "Acme Firewall", "Seen in 412 records", "Records",
                "AcmeFW"));
    }

    @Test
    void aChoiceWithoutExtrasIsShownByItsValue() {
        assertThat(AiElicitationForm.choice("4.1.0", null, " ", null, ""))
                .isEqualTo(new Choice("4.1.0", "4.1.0", null, null, null));
        // A shown value the label already says isn't repeated.
        assertThat(AiElicitationForm.choice("x", "Acme", null, null, "Acme").shownValue()).isNull();
    }

    @Test
    void onlyKnownSourcesAreTagged() {
        assertThat(AiElicitationForm.sourceTag("records")).isEqualTo("Records");
        assertThat(AiElicitationForm.sourceTag(" Header ")).isEqualTo("Header");
        assertThat(AiElicitationForm.sourceTag("SUGGESTED")).isEqualTo("Suggested");
        assertThat(AiElicitationForm.sourceTag("guess")).isNull();
        assertThat(AiElicitationForm.sourceTag(null)).isNull();
    }

    @Test
    void aTypedForWithoutAFieldIsIgnored() {
        assertThat(AiElicitationForm.typedFor(null, List.of("other"))).isNull();
        assertThat(AiElicitationForm.typedFor(" ", List.of("other"))).isNull();
        assertThat(AiElicitationForm.typedFor("a1", List.of("other")))
                .isEqualTo(new AiElicitationForm.TypedFor("a1", List.of("other"), null));
    }

    @Test
    void aTypedBoxIsAskedOnItsChoicesPage() {
        final List<Question> questions = AiFormPages.questions(List.of(NAME, NAME_TYPED, ENVIRONMENT));

        assertThat(questions).containsExactly(new Question(NAME, NAME_TYPED), new Question(ENVIRONMENT, null));
    }

    @Test
    void aTypedBoxForAChoiceNotInTheFormIsAQuestionOfItsOwn() {
        final Field orphan = typed("b_typed", "Other", "b", "other");
        final Field several = new Field("c", "Several", null, "array", null, false, true,
                List.of(AiElicitationForm.choice("x", null, null, null, null)), List.of(), false, null);
        final Field forSeveral = typed("c_typed", "Other", "c", "x");

        assertThat(AiFormPages.questions(List.of(orphan, several, forSeveral))).containsExactly(
                new Question(orphan, null), new Question(several, null), new Question(forSeveral, null));
    }

    @Test
    void onlyTheListedOptionsRevealTheTypedBox() {
        final Question question = new Question(NAME, NAME_TYPED);

        assertThat(AiFormPages.revealsTyped(question, "other")).isTrue();
        assertThat(AiFormPages.revealsTyped(question, "acme")).isFalse();
        assertThat(AiFormPages.revealsTyped(question, null)).isFalse();
        assertThat(AiFormPages.revealsTyped(new Question(ENVIRONMENT, null), "prod")).isFalse();
    }

    @Test
    void aSingleChoiceOfOneIsAskedWithButtons() {
        // Decided by the user (2026-12-15, chat 222): a single question's choice of one is buttons, sent on a click.
        assertThat(AiFormPages.asOptionButtons(AiFormPages.questions(List.of(ENVIRONMENT)))).isTrue();
        assertThat(AiFormPages.asOptionButtons(AiFormPages.questions(List.of(NAME, NAME_TYPED)))).isTrue();
        // The agent's question with suggested answers too.
        final Field suggested = new Field("q1", "Which zone?", null, "string", null, true, false,
                List.of(AiElicitationForm.choice("UTC", null, null, null, null)), List.of(), true, null);
        assertThat(AiFormPages.asOptionButtons(AiFormPages.questions(List.of(suggested)))).isTrue();
        // Two questions or more are paged with radio buttons; a long list, a choice of several, a tick box and a
        // box for text are as before.
        assertThat(AiFormPages.asOptionButtons(AiFormPages.questions(List.of(NAME, ENVIRONMENT)))).isFalse();
        assertThat(AiFormPages.asOptionButtons(AiFormPages.questions(List.of(choiceOf(9))))).isFalse();
        final Field several = new Field("c", "Several", null, "array", null, false, true,
                List.of(AiElicitationForm.choice("x", null, null, null, null)), List.of(), false, null);
        assertThat(AiFormPages.asOptionButtons(AiFormPages.questions(List.of(several)))).isFalse();
        final Field flag = new Field("f", "Flag", null, "boolean", null, false, false, List.of(), List.of(), false,
                null);
        assertThat(AiFormPages.asOptionButtons(AiFormPages.questions(List.of(flag)))).isFalse();
        assertThat(AiFormPages.asOptionButtons(AiFormPages.questions(List.of(
                AiElicitationForm.Field.text("t", "Notes", null, false))))).isFalse();
        assertThat(AiFormPages.asOptionButtons(List.of())).isFalse();
    }

    @Test
    void aChosenOptionIsSentOnceItsTypedTextIsGiven() {
        final Question question = new Question(NAME, NAME_TYPED);

        assertThat(AiFormPages.canSendChosen(question, "acme", "")).isTrue();
        assertThat(AiFormPages.canSendChosen(question, "other", "My name")).isTrue();
        // The option needs its typed text, and an option must be chosen.
        assertThat(AiFormPages.canSendChosen(question, "other", " ")).isFalse();
        assertThat(AiFormPages.canSendChosen(question, "", "My name")).isFalse();
        assertThat(AiFormPages.canSendChosen(question, null, null)).isFalse();
    }

    @Test
    void upToEightOptionsAreBoxesAndMoreADropDownList() {
        assertThat(AiFormPages.asOptionBoxes(choiceOf(8))).isTrue();
        assertThat(AiFormPages.asOptionBoxes(choiceOf(9))).isFalse();
        // A choice of several, and suggested answers, are always boxes; free text never.
        final Field several = new Field("s", "S", null, "array", null, false, true, choicesOf(20), List.of(), false,
                null);
        final Field suggested = new Field("q", "Q", null, "string", null, false, false, choicesOf(12), List.of(),
                true, null);
        assertThat(AiFormPages.asOptionBoxes(several)).isTrue();
        assertThat(AiFormPages.asOptionBoxes(suggested)).isTrue();
        assertThat(AiFormPages.asOptionBoxes(Field.text("t", "T", null, false))).isFalse();
    }

    @Test
    void twoQuestionsArePagedUnlessAllAreText() {
        assertThat(AiFormPages.asPages(List.of(NAME, NAME_TYPED, ENVIRONMENT))).isTrue();
        assertThat(AiFormPages.asPages(List.of(NAME, Field.text("notes", "Notes", null, false)))).isTrue();
        // A choice and its typed box are one question.
        assertThat(AiFormPages.asPages(List.of(NAME, NAME_TYPED))).isFalse();
        // An approval's details to edit: one page.
        assertThat(AiFormPages.asPages(List.of(Field.text("name", "Name", null, false),
                Field.text("when", "When", "date", false)))).isFalse();
        assertThat(AiFormPages.asPages(List.of())).isFalse();
    }

    @Test
    void onlyAPagesFirstClickedAnswerMovesOn() {
        assertThat(AiFormPages.autoAdvance(false, true, false, false)).isTrue();
        // On revisit, the selection changes but the page stays.
        assertThat(AiFormPages.autoAdvance(true, true, false, false)).isFalse();
        // Chosen with the keyboard, a choice of several, or an option that shows the typed box: stays.
        assertThat(AiFormPages.autoAdvance(false, false, false, false)).isFalse();
        assertThat(AiFormPages.autoAdvance(false, true, true, false)).isFalse();
        assertThat(AiFormPages.autoAdvance(false, true, false, true)).isFalse();
    }

    @Test
    void aTabShowsCurrentThenAnsweredThenProposed() {
        assertThat(AiFormPages.tabState(true, true, true)).isEqualTo(TabState.CURRENT);
        assertThat(AiFormPages.tabState(false, true, true)).isEqualTo(TabState.ANSWERED);
        assertThat(AiFormPages.tabState(false, false, true)).isEqualTo(TabState.PROPOSED);
        assertThat(AiFormPages.tabState(false, false, false)).isEqualTo(TabState.NOT_VISITED);
        assertThat(TabState.PROPOSED.getClassName()).isEqualTo("ai-form-tab--proposed");
        assertThat(TabState.NOT_VISITED.getClassName()).isEqualTo("ai-form-tab--not-visited");
    }

    @Test
    void theProposalIsWhatAPageStartsWith() {
        final List<Question> questions = AiFormPages.questions(List.of(NAME, NAME_TYPED, ENVIRONMENT));
        final Map<String, List<String>> answers = AiFormPages.initialAnswers(questions);

        assertThat(answers).containsEntry("a1", List.of("acme-fw"))
                .containsEntry("a1_typed", List.of(""))
                .containsEntry("a2", List.of(""));
        assertThat(AiFormPages.isProposed(questions.get(0), answers)).isTrue();
        assertThat(AiFormPages.isProposed(questions.get(1), answers)).isFalse();
        // Changed, it is no longer the proposal.
        answers.put("a1", List.of("acme"));
        assertThat(AiFormPages.isProposed(questions.get(0), answers)).isFalse();
    }

    @Test
    void aLongRequiredListStartsOnItsFirstOptionAsABrowserShowsIt() {
        final Field required = choiceOf(9);

        assertThat(AiFormPages.initialAnswer(required)).containsExactly("v0");
        assertThat(AiFormPages.initialAnswer(choiceOf(3))).containsExactly("");
    }

    @Test
    void submitWaitsForEveryRequiredAnswerAndAnUntouchedProposalCounts() {
        final Field required = choice("a3", "Version", true, null,
                AiElicitationForm.choice("1", null, null, null, null),
                AiElicitationForm.choice("2", null, null, null, null));
        final List<Question> questions = AiFormPages.questions(List.of(NAME, NAME_TYPED, ENVIRONMENT, required));
        final Map<String, List<String>> answers = new HashMap<>(AiFormPages.initialAnswers(questions));

        // a1's proposal counts; a2 isn't required; a3 has no answer.
        assertThat(AiFormPages.canSubmit(questions, answers)).isFalse();
        answers.put("a3", List.of("2"));
        assertThat(AiFormPages.canSubmit(questions, answers)).isTrue();
        // The option that shows the typed box needs text in it.
        answers.put("a1", List.of("other"));
        assertThat(AiFormPages.canSubmit(questions, answers)).isFalse();
        answers.put("a1_typed", List.of("  "));
        assertThat(AiFormPages.canSubmit(questions, answers)).isFalse();
        answers.put("a1_typed", List.of("Acme Edge"));
        assertThat(AiFormPages.canSubmit(questions, answers)).isTrue();
    }

    @Test
    void reviewLinesShowEachTitleAndAnswer() {
        final Field flag = new Field("f", "Create the feed?", null, "boolean", null, false, false, List.of(),
                List.of(), false, null);
        final Field several = new Field("s", "Fields", null, "array", null, false, true,
                List.of(AiElicitationForm.choice("x", "Ex", null, null, null),
                        AiElicitationForm.choice("y", "Why", null, null, null)), List.of(), false, null);
        final List<Question> questions = AiFormPages.questions(List.of(NAME, NAME_TYPED, ENVIRONMENT, flag,
                several));
        final Map<String, List<String>> answers = new HashMap<>(AiFormPages.initialAnswers(questions));
        answers.put("a1", List.of("other"));
        answers.put("a1_typed", List.of("Acme Edge"));
        answers.put("f", List.of("true"));
        answers.put("s", List.of("x", "y"));

        assertThat(AiFormPages.reviewLines(questions, answers)).containsExactly(
                new ReviewLine(0, "System/Name", "Type my own: Acme Edge", true, null),
                new ReviewLine(1, "Environment", AiFormPages.NO_ANSWER, false, null),
                new ReviewLine(2, "Create the feed?", "Yes", true, null),
                new ReviewLine(3, "Fields", "Ex, Why", true, null));

        answers.put("a1", List.of("acme-fw"));
        answers.put("s", List.of());
        final List<ReviewLine> lines = AiFormPages.reviewLines(questions, answers);
        assertThat(lines.get(0).answer()).isEqualTo("Acme Firewall");
        assertThat(lines.get(3).answer()).isEqualTo("None");
    }

    @Test
    void aTypedBoxNamingItsRequiredOptionsIsOptionalForTheRest() {
        // An EventSource fallback: a record field shows an optional fallback box; "Another value" needs text.
        final Field source = choice("e1", "Device/HostName", true, "field",
                AiElicitationForm.choice("field", "Record field host", null, "records", null),
                AiElicitationForm.choice("another", "Another value", null, null, null));
        final Field fallback = new Field("e1_typed", "Fallback", null, "string", null, false, false, List.of(),
                List.of(), false, AiElicitationForm.typedFor("e1", List.of("field", "another"), List.of("another")));
        final List<Question> questions = AiFormPages.questions(List.of(source, fallback));
        final Map<String, List<String>> answers = new HashMap<>(AiFormPages.initialAnswers(questions));

        assertThat(AiFormPages.revealsTyped(questions.get(0), "field")).isTrue();
        assertThat(AiFormPages.typedTextRequired(questions.get(0), "field")).isFalse();
        assertThat(AiFormPages.typedTextRequired(questions.get(0), "another")).isTrue();
        // A blank fallback is no fallback: the form may be sent, and Review shows the source alone.
        assertThat(AiFormPages.canSubmit(questions, answers)).isTrue();
        assertThat(AiFormPages.reviewLines(questions, answers).get(0).answer()).isEqualTo("Record field host");
        answers.put("e1_typed", List.of("unknown-host"));
        assertThat(AiFormPages.reviewLines(questions, answers).get(0).answer())
                .isEqualTo("Record field host: unknown-host");
        // "Another value" needs its text.
        answers.put("e1", List.of("another"));
        answers.put("e1_typed", List.of(""));
        assertThat(AiFormPages.canSubmit(questions, answers)).isFalse();
        answers.put("e1_typed", List.of("fw01"));
        assertThat(AiFormPages.canSubmit(questions, answers)).isTrue();
    }

    @Test
    void aChoiceOfWhatTheTypedValueIsForIsAskedOnItsChoicesPageAndShownInReview() {
        // Device's question (decided by the user 2026-12-14): one "Another value", which shows the typed box and a
        // choice of which of Device's values it is.
        final Field device = choice("a1", "Device", true, "suggestion",
                AiElicitationForm.choice("suggestion", "Device/Name: 'Shop cloud' (suggested)", null, "suggested",
                        "Shop cloud"),
                AiElicitationForm.choice("another", "Another value", null, null, null));
        final Field typed = new Field("a1_typed", "Type the value", null, "string", null, false, false, List.of(),
                List.of(), false, AiElicitationForm.typedFor("a1", List.of("another")));
        final Field target = new Field("a1_element", "Which Device value it is", null, "string", null, false,
                false, List.of(AiElicitationForm.choice("Device/HostName", "HostName", null, null, null),
                AiElicitationForm.choice("Device/Name", "Name", null, null, null)), List.of("Device/HostName"), false,
                AiElicitationForm.typedFor("a1", List.of("another"), List.of("another")));

        final List<Question> questions = AiFormPages.questions(List.of(device, typed, target, ENVIRONMENT));

        assertThat(questions).containsExactly(new Question(device, typed, target), new Question(ENVIRONMENT, null));
        assertThat(AiFormPages.revealsTarget(questions.get(0), "another")).isTrue();
        assertThat(AiFormPages.revealsTarget(questions.get(0), "suggestion")).isFalse();
        assertThat(AiFormPages.revealsTarget(questions.get(1), "prod")).isFalse();
        final Map<String, List<String>> answers = new HashMap<>(AiFormPages.initialAnswers(questions));
        assertThat(answers).containsEntry("a1_element", List.of("Device/HostName"));
        assertThat(AiFormPages.reviewLines(questions, answers).get(0).answer())
                .isEqualTo("Device/Name: 'Shop cloud' (suggested)");

        answers.put("a1", List.of("another"));
        answers.put("a1_element", List.of("Device/Name"));
        assertThat(AiFormPages.canSubmit(List.of(questions.get(0)), answers)).isFalse();
        answers.put("a1_typed", List.of("Office 365"));
        assertThat(AiFormPages.canSubmit(List.of(questions.get(0)), answers)).isTrue();
        assertThat(AiFormPages.reviewLines(questions, answers).get(0).answer())
                .isEqualTo("Another value (Name): Office 365");
    }

    @Test
    void aChoiceOfWhatTheTypedValueIsForWhoseChoiceIsNotInTheFormIsAQuestionOfItsOwn() {
        final Field orphan = new Field("b_element", "Which value", null, "string", null, false, false,
                List.of(AiElicitationForm.choice("x", null, null, null, null)), List.of(), false,
                AiElicitationForm.typedFor("b", List.of("another")));

        assertThat(AiFormPages.questions(List.of(orphan, ENVIRONMENT))).containsExactly(new Question(orphan, null),
                new Question(ENVIRONMENT, null));
    }

    @Test
    void theFirstEmptyRequiredBoxIsFoundAQuestionAtATime() {
        // Decided by the user 2026-12-16: Submit, Next and Send stay clickable; a required box left empty is found
        // and marked, its page shown, rather than the button greyed out.
        final Field note = Field.text("n1", "Note", null, false);
        final Field optionalNote = new Field("n2", "Comment", null, "string", null, false, false, List.of(),
                List.of(), false, null);
        final Field source = choice("e1", "Environment", true, "header",
                AiElicitationForm.choice("header", "Header 'Environment'; 1 of 2 parts lack it", null, "header",
                        null),
                AiElicitationForm.choice("whole", "Header 'Other'", null, "header", null),
                AiElicitationForm.choice("another", "Another value", null, null, null));
        final Field fallback = new Field("e1_typed", "Fallback", null, "string", null, false, false, List.of(),
                List.of(), false, AiElicitationForm.typedFor("e1", List.of("header", "whole", "another"),
                List.of("header", "another")));
        final List<Question> questions = AiFormPages.questions(List.of(note, optionalNote, source, fallback));
        final Map<String, List<String>> answers = new HashMap<>(AiFormPages.initialAnswers(questions));

        // A required text field left empty is the first; an optional one never is.
        assertThat(AiFormPages.emptyRequiredBox(questions.get(0), answers)).isEqualTo("n1");
        assertThat(AiFormPages.emptyRequiredBox(questions.get(1), answers)).isNull();
        assertThat(AiFormPages.firstEmptyRequiredBox(questions, answers)).isEqualTo(0);
        answers.put("n1", List.of(" Shop "));
        // The chosen option's fallback is required (its source lacks in some parts): its box.
        assertThat(AiFormPages.emptyRequiredBox(questions.get(2), answers)).isEqualTo("e1_typed");
        assertThat(AiFormPages.firstEmptyRequiredBox(questions, answers)).isEqualTo(2);
        answers.put("e1_typed", List.of("  "));
        assertThat(AiFormPages.firstEmptyRequiredBox(questions, answers)).isEqualTo(2);
        answers.put("e1_typed", List.of("Production"));
        assertThat(AiFormPages.firstEmptyRequiredBox(questions, answers)).isEqualTo(-1);
        // Another option, whose fallback is optional: nothing needed.
        answers.put("e1", List.of("whole"));
        answers.put("e1_typed", List.of(""));
        assertThat(AiFormPages.emptyRequiredBox(questions.get(2), answers)).isNull();
        assertThat(AiFormPages.firstEmptyRequiredBox(questions, answers)).isEqualTo(-1);
    }

    @Test
    void withoutRequiredForEveryRevealingOptionNeedsText() {
        assertThat(AiElicitationForm.typedFor("a1", List.of("x", "y")).requiresText("y")).isTrue();
        assertThat(AiElicitationForm.typedFor("a1", List.of("x", "y"), List.of("y")).requiresText("x")).isFalse();
        assertThat(AiElicitationForm.typedFor("a1", List.of("x", "y"), List.of("y")).requiresText("z")).isFalse();
    }

    static Field choice(final String name,
                        final String title,
                        final boolean required,
                        final String proposal,
                        final Choice... choices) {
        return new Field(name, title, null, "string", null, required, false, List.of(choices),
                proposal != null
                        ? List.of(proposal)
                        : List.of(), false, null);
    }

    static Field typed(final String name, final String title, final String parent, final String... options) {
        return new Field(name, title, null, "string", null, false, false, List.of(), List.of(), false,
                AiElicitationForm.typedFor(parent, List.of(options)));
    }

    private static Field choiceOf(final int count) {
        return new Field("c", "C", null, "string", null, true, false, choicesOf(count), List.of(), false, null);
    }

    private static List<Choice> choicesOf(final int count) {
        final List<Choice> choices = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            choices.add(AiElicitationForm.choice("v" + i, null, null, null, null));
        }
        return choices;
    }
}
