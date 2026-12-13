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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// How a form's fields are asked: as questions, one to a page, each a field with, for a choice, the box to type a
/// value in that its options may show. What each page and its tab show, when choosing an answer moves on, and when
/// the form may be submitted. No browser here, so all of it can be tested.
final class AiFormPages {

    /// The most options a choice of one shows as boxes to click; a longer list is a drop-down list.
    static final int MAX_OPTION_BOXES = 8;

    /// What the Review page shows for a question without an answer.
    static final String NO_ANSWER = "No answer";

    private AiFormPages() {
        // Static only.
    }

    /// @param fields A form's fields.
    /// @return The questions they ask, in order: each field, with a box to type a value in asked on the page of the
    /// choice it belongs to (a box whose choice isn't a choice of one in the form is a question of its own).
    static List<Question> questions(final List<AiElicitationForm.Field> fields) {
        final Map<String, AiElicitationForm.Field> typedBoxes = new HashMap<>();
        for (final AiElicitationForm.Field field : fields) {
            final AiElicitationForm.TypedFor typedFor = field.getTypedFor();
            if (typedFor != null && !typedBoxes.containsKey(typedFor.field()) && hasChoiceOfOne(fields,
                    typedFor.field())) {
                typedBoxes.put(typedFor.field(), field);
            }
        }
        final List<Question> questions = new ArrayList<>();
        for (final AiElicitationForm.Field field : fields) {
            if (!typedBoxes.containsValue(field)) {
                questions.add(new Question(field, typedBoxes.get(field.getName())));
            }
        }
        return questions;
    }

    private static boolean hasChoiceOfOne(final List<AiElicitationForm.Field> fields, final String name) {
        return fields.stream().anyMatch(field -> field.getName().equals(name)
                                                 && field.getTypedFor() == null
                                                 && isChoiceOfOne(field));
    }

    /// @param field A field.
    /// @return True for a choice of one of a list of options, not counting suggested answers.
    static boolean isChoiceOfOne(final AiElicitationForm.Field field) {
        return !field.isMulti() && !field.isCustom() && !field.getValues().isEmpty();
    }

    /// @param field A field.
    /// @return True if its options are shown as boxes to click (a choice of several, suggested answers, or a choice
    /// of one of up to [#MAX_OPTION_BOXES]), false for a drop-down list (a longer choice of one) or a field without
    /// options.
    static boolean asOptionBoxes(final AiElicitationForm.Field field) {
        if (field.getValues().isEmpty()) {
            return false;
        }
        return field.isMulti() || field.isCustom() || field.getValues().size() <= MAX_OPTION_BOXES;
    }

    /// @param fields A form's fields.
    /// @return True if the form is asked a question to a page: two questions or more, unless every one is a box for
    /// text (e.g. the details of an approval to edit, shown as one page as before).
    static boolean asPages(final List<AiElicitationForm.Field> fields) {
        final List<Question> questions = questions(fields);
        return questions.size() > 1 && !questions.stream().allMatch(question -> isFreeText(question.field()));
    }

    /// @param field A field.
    /// @return True for a box to type text in, with nothing to choose.
    static boolean isFreeText(final AiElicitationForm.Field field) {
        return field.getValues().isEmpty() && !field.isFlag() && !field.isMulti() && !field.isCustom();
    }

    /// @param question A question.
    /// @param value    The option chosen.
    /// @return True if the option shows the question's box to type a value in.
    static boolean revealsTyped(final Question question, final String value) {
        return question.typed() != null
               && value != null
               && question.typed().getTypedFor().options().contains(value);
    }

    /// Whether choosing an option moves on to the next page: only for the first answer given on a page, chosen by
    /// a click, of a choice of one, and not of an option that shows a box to type in (the user types, then moves
    /// on).
    ///
    /// @param answeredBefore True if the page has been answered before (a choice made, or passed with Next).
    /// @param byPointer      True if the option was clicked, false if chosen with the keyboard.
    /// @param multi          True for a choice of several.
    /// @param revealsTyped   True if the option shows a box to type in.
    /// @return True to move on.
    static boolean autoAdvance(final boolean answeredBefore,
                               final boolean byPointer,
                               final boolean multi,
                               final boolean revealsTyped) {
        return !answeredBefore && byPointer && !multi && !revealsTyped;
    }

    /// @param current  True for the page being shown.
    /// @param answered True if the page has been answered (a choice made, or passed with Next).
    /// @param proposed True if the page holds the server's proposal, untouched.
    /// @return What the page's tab shows.
    static TabState tabState(final boolean current, final boolean answered, final boolean proposed) {
        if (current) {
            return TabState.CURRENT;
        } else if (answered) {
            return TabState.ANSWERED;
        } else if (proposed) {
            return TabState.PROPOSED;
        }
        return TabState.NOT_VISITED;
    }

    /// @param questions A form's questions.
    /// @return What each field holds before the user does anything, by name: the server's proposal, as the page
    /// shows it.
    static Map<String, List<String>> initialAnswers(final List<Question> questions) {
        final Map<String, List<String>> answers = new LinkedHashMap<>();
        for (final Question question : questions) {
            final AiElicitationForm.Field field = question.field();
            answers.put(field.getName(), initialAnswer(field));
            if (question.typed() != null) {
                answers.put(question.typed().getName(), initialAnswer(question.typed()));
            }
        }
        return answers;
    }

    /// @param field A field.
    /// @return What it holds before the user does anything: the server's proposal if it is one of its options (or
    /// for text, any), else nothing; a tick box is ticked or not; a drop-down list for an answer that must be given
    /// shows its first option, as a browser does.
    static List<String> initialAnswer(final AiElicitationForm.Field field) {
        if (field.isMulti()) {
            return field.getDefaults().stream().filter(field.getValues()::contains).toList();
        } else if (field.isFlag()) {
            return List.of(String.valueOf("true".equals(field.getDefault())));
        } else if (field.getValues().isEmpty()) {
            return List.of(field.getDefault() != null
                    ? field.getDefault()
                    : "");
        } else if (field.getValues().contains(field.getDefault())) {
            return List.of(field.getDefault());
        } else if (!asOptionBoxes(field) && field.isRequired()) {
            return List.of(field.getValues().get(0));
        }
        return List.of("");
    }

    /// @param question A question.
    /// @param answers  What each field holds, by name.
    /// @return True if the question holds the server's proposal: an answer the server suggested.
    static boolean isProposed(final Question question, final Map<String, List<String>> answers) {
        final AiElicitationForm.Field field = question.field();
        final List<String> answer = answerOf(answers, field);
        if (field.getDefaults().isEmpty()) {
            return false;
        } else if (field.isMulti()) {
            return answer.size() == field.getDefaults().size() && answer.containsAll(field.getDefaults());
        }
        return answer.size() == 1 && answer.get(0).equals(field.getDefault());
    }

    /// @param question A question.
    /// @param answers  What each field holds, by name.
    /// @return True if the question has an answer: a choice of several and a tick box always do; anything else
    /// once it holds a value (a proposal counts), and its box to type in, if its option shows it, once that holds
    /// text.
    static boolean hasAnswer(final Question question, final Map<String, List<String>> answers) {
        final AiElicitationForm.Field field = question.field();
        final String value = single(answerOf(answers, field));
        if (!field.isMulti() && !field.isFlag() && value.isBlank()) {
            return false;
        }
        return !revealsTyped(question, value) || !single(answerOf(answers, question.typed())).isBlank();
    }

    /// @param questions A form's questions.
    /// @param answers   What each field holds, by name.
    /// @return True if the form may be submitted: each question that must be answered is, and every box to type in
    /// that an option has shown holds text.
    static boolean canSubmit(final List<Question> questions, final Map<String, List<String>> answers) {
        for (final Question question : questions) {
            final AiElicitationForm.Field field = question.field();
            final String value = single(answerOf(answers, field));
            final boolean needed = field.isRequired() || revealsTyped(question, value);
            if (needed && !hasAnswer(question, answers)) {
                return false;
            }
        }
        return true;
    }

    /// @param questions A form's questions.
    /// @param answers   What each field holds, by name.
    /// @return A line for each question for the Review page: its title and the answer given, as shown.
    static List<ReviewLine> reviewLines(final List<Question> questions, final Map<String, List<String>> answers) {
        final List<ReviewLine> lines = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) {
            final Question question = questions.get(i);
            final boolean answered = hasAnswer(question, answers);
            lines.add(new ReviewLine(i, question.field().getTitle(), shownAnswer(question, answers), answered));
        }
        return lines;
    }

    /// @param question A question.
    /// @param answers  What each field holds, by name.
    /// @return The answer given, as shown: an option by its label, a tick box as Yes or No, a choice of several as
    /// its labels, with the text typed in its box to type in after the option that shows it; "No answer" if none.
    static String shownAnswer(final Question question, final Map<String, List<String>> answers) {
        final AiElicitationForm.Field field = question.field();
        final List<String> answer = answerOf(answers, field);
        if (field.isFlag()) {
            return "true".equals(single(answer))
                    ? "Yes"
                    : "No";
        } else if (field.isMulti()) {
            return answer.isEmpty()
                    ? "None"
                    : String.join(", ", answer.stream().map(value -> label(field, value)).toList());
        }
        final String value = single(answer);
        if (value.isBlank()) {
            return NO_ANSWER;
        }
        final String shown = label(field, value);
        if (revealsTyped(question, value)) {
            final String typed = single(answerOf(answers, question.typed()));
            return typed.isBlank()
                    ? shown
                    : shown + ": " + typed;
        }
        return shown;
    }

    private static String label(final AiElicitationForm.Field field, final String value) {
        final int index = field.getValues().indexOf(value);
        return index >= 0
                ? field.getLabels().get(index)
                : value;
    }

    private static List<String> answerOf(final Map<String, List<String>> answers,
                                         final AiElicitationForm.Field field) {
        final List<String> answer = field != null
                ? answers.get(field.getName())
                : null;
        return answer != null
                ? answer
                : List.of();
    }

    private static String single(final List<String> answer) {
        return answer.isEmpty() || answer.get(0) == null
                ? ""
                : answer.get(0);
    }


    // --------------------------------------------------------------------------------


    /// A question, asked on a page of its own.
    ///
    /// @param field The field it asks for.
    /// @param typed For a choice, the box to type a value in that some of its options show, or null.
    record Question(AiElicitationForm.Field field, AiElicitationForm.Field typed) {

    }


    // --------------------------------------------------------------------------------


    /// A line of the Review page.
    ///
    /// @param page     The question's page, to go back to.
    /// @param title    The question's title.
    /// @param answer   The answer given, as shown.
    /// @param answered True if the question has an answer.
    record ReviewLine(int page, String title, String answer, boolean answered) {

    }


    // --------------------------------------------------------------------------------


    /// What a page's tab shows.
    enum TabState {
        /// Answered: a tick.
        ANSWERED("✓"),
        /// Holding the server's proposal, untouched: a muted tick.
        PROPOSED("✓"),
        /// The page being shown: a dot.
        CURRENT("●"),
        /// Not answered: a circle.
        NOT_VISITED("○");

        private final String mark;

        TabState(final String mark) {
            this.mark = mark;
        }

        /// @return The mark the tab shows.
        String getMark() {
            return mark;
        }

        /// @return The class name for the tab.
        String getClassName() {
            return "ai-form-tab--" + name().toLowerCase().replace('_', '-');
        }
    }
}
