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

import stroom.ai.impl.ElicitationSchema;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolSchema.StringSchema;
import stroom.ai.shared.AiToolCategory;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

/// Lets the agent ask the user the questions it needs answered to carry on, rather than listing them at the end of
/// its answer and stopping: the chat shows them one at a time, each with answers to click (the recommended one
/// first) and, unless the agent says otherwise, a box for the user's own answer. The run waits for the answers,
/// which are the tool's result. It changes nothing in Stroom.
public class AskUserTool extends AbstractBuiltInTool {

    static final String NAME = "ask_user";
    static final String INTRO_ARG = "intro";
    static final String QUESTIONS_ARG = "questions";
    static final String QUESTION = "question";
    static final String QUESTION_LABEL = "label";
    static final String OPTIONS = "options";
    static final String RECOMMENDED = "recommended";
    static final String ALLOW_CUSTOM = "allow_custom";
    static final String PLACEHOLDER = "placeholder";
    // An option the model gives as an object rather than as text, e.g. {"label": "Create", "description": "..."}.
    static final String OPTION_LABEL = "label";
    static final String OPTION_DESCRIPTION = "description";
    // Not part of an MCP form's schema: what each option means, shown under it. Only Stroom AI's chat reads it.
    static final String OPTION_DESCRIPTIONS = "optionDescriptions";
    /// A box's mark naming the option of a question that shows it, as Stroom's MCP server's forms mark theirs.
    static final String TYPED_FOR = "x-stroom-typed-for";
    /// What a question's box for the user's own answer is keyed by, after the question's key.
    static final String TYPED_SUFFIX = "_typed";
    private static final List<String> OPTION_LABEL_KEYS = List.of(OPTION_LABEL, "value", "title", "name");
    static final int MAX_QUESTIONS = 8;
    static final int MAX_OPTIONS = 6;
    static final int MAX_QUESTION_CHARS = 500;
    /// The longest a question's label, its tab's title, may be.
    static final int MAX_QUESTION_LABEL_CHARS = 30;
    /// The longest an option's label may be. A longer one is refused rather than cut (a cut label reads wrongly,
    /// and no longer matches the answer recommended), and the model told to put the detail in its description.
    static final int MAX_OPTION_LABEL_CHARS = 120;
    /// The label length the model is asked to keep under.
    static final int SHORT_OPTION_LABEL_CHARS = 80;
    /// The longest an option's description may be. A longer one is refused rather than cut.
    static final int MAX_OPTION_DESCRIPTION_CHARS = 500;
    private static final int MAX_ANSWER_CHARS = 2_000;
    private static final String DEFAULT_INTRO = "Some questions before I carry on";

    /// Makes the tool, which needs nothing injected.
    @Inject
    public AskUserTool() {
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CORE;
    }

    @Override
    public ToolDefinition definition() {
        final ObjectSchema question = ObjectSchema.builder()
                .addStringProperty(QUESTION, "The question, on its own, e.g. 'Which environment is it?'.")
                .addStringProperty(QUESTION_LABEL, "The question's tab: a summary in 1 to 4 words, under "
                                                   + MAX_QUESTION_LABEL_CHARS + " characters, e.g. 'Environment'. "
                                                   + "Needed when you ask 2 or more questions.")
                .addProperty(OPTIONS, ArraySchema.builder()
                        .items(StringSchema.builder().build())
                        .description("Sensible answers to choose from (2 to " + MAX_OPTIONS + "), the best "
                                     + "first. Each is a short label, under " + SHORT_OPTION_LABEL_CHARS
                                     + " characters, e.g. 'Production'. Put any detail in the option's "
                                     + "description, by giving the option as {\"label\": \"...\", "
                                     + "\"description\": \"...\"}, not in the label.")
                        .build())
                .addStringProperty(RECOMMENDED, "The answer you recommend: one of the options.")
                .addBooleanProperty(ALLOW_CUSTOM, "True (the default) if the user may type their own answer; "
                                                  + "false if only the options make sense.")
                .addStringProperty(PLACEHOLDER, "An example of the user's own answer, shown in its empty box, "
                                                + "e.g. 'acme-proxy-v1'.")
                .required(QUESTION, OPTIONS)
                .build();
        return ToolDefinition.builder()
                .name(NAME)
                .description("Asks the user the questions you need answered before you carry on, and waits for "
                             + "the answers. The user sees them one at a time, with your options to click and "
                             + "a last one to type their own answer. Use it rather than listing questions in your "
                             + "answer whenever you need decisions to continue. Ask only what you can't sensibly "
                             + "decide yourself, at most " + MAX_QUESTIONS + " at a time.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(INTRO_ARG, "What the questions are for, in a line, e.g. 'A few "
                                                      + "decisions before I save the translation'.")
                        .addProperty(QUESTIONS_ARG, ArraySchema.builder().items(question)
                                .description("The questions, in the order to ask them.").build())
                        .required(QUESTIONS_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall request, final ToolCallContext context) {
        final List<Question> questions;
        try {
            questions = questions(request.arguments());
        } catch (final IllegalArgumentException e) {
            return ToolResult.text("Error: " + e.getMessage());
        }
        if (!context.userQuestions().canAsk()) {
            return ToolResult.text(
                    "Not asked: the user isn't watching this chat. Put the questions in your answer instead, with "
                    + "what you recommend.");
        }
        final String intro = NullSafe.nonBlankStringElse(NullSafe.trim(stringArg(request, INTRO_ARG)),
                DEFAULT_INTRO);
        final Map<String, Object> form = form(questions);
        // Each question and option is short enough, but together, or with a long intro, they may not fit in one
        // form: the agent is told, so it asks again shorter, rather than that it can't be asked at all.
        final String problem = ElicitationSchema.check(intro, form);
        if (problem != null) {
            return ToolResult.text("Error: " + tooLarge(problem));
        }
        final Optional<McpElicitations.ReviewedCall> pending = context.userQuestions().reviewedCallPending();
        if (pending.isPresent()) {
            // Its form asks the user (decided by the user 2026-12-17; seen in chat 238: asked first with ask_user,
            // then again by record_source_types' own form).
            return ToolResult.text("Not asked: first call " + pending.get().tool() + " again with reviewed='"
                                   + pending.get().reviewId() + "', as its hint says: its form asks the user. "
                                   + "Don't ask them yourself.");
        }
        // In a chat, the run stops until the user answers, and the call is made again then, with the answer.
        final ElicitResult result = context.userQuestions().ask(NAME, request.id(), intro, form);
        final String text = switch (result.action()) {
            case ACCEPT -> answers(questions, NullSafe.map(result.content()));
            case DECLINE -> "The user chose not to answer these questions. Don't ask them again now: carry on with "
                            + "what you recommended if you can, saying what you assumed, or stop and say what "
                            + "you need.";
            case CANCEL -> McpElicitations.sentInstead(result)
                    .map(sent -> McpElicitations.sentInsteadText(intro, NAME, sent,
                            "Don't carry on as if they had answered these questions."))
                    .orElse("The questions were not answered (the user stopped the chat, or didn't answer in "
                            + "time). Don't carry on as if they had.");
        };
        return ToolResult.text(text);
    }

    @Override
    public boolean readsUntrustedContent() {
        // What the user answers.
        return false;
    }

    /// @param problem Why the form can't be shown.
    /// @return What the agent is told: the limits, and to ask again shorter.
    static String tooLarge(final String problem) {
        return "These questions can't be shown in one form, as " + problem + ". The intro may be at most "
               + ElicitationSchema.MAX_MESSAGE_CHARS + " characters, and the questions, their options and the "
               + "options' descriptions at most " + ElicitationSchema.MAX_SCHEMA_CHARS + " characters together. "
               + "Ask fewer questions at a time, or make them shorter, and call again; nothing was asked.";
    }

    /// @return The questions in the arguments, checked.
    /// @throws IllegalArgumentException if they aren't a list of questions, each with options.
    static List<Question> questions(final String arguments) {
        final Object given;
        try {
            given = JsonUtil.readValue(arguments, Map.class).get(QUESTIONS_ARG);
        } catch (final RuntimeException e) {
            throw new IllegalArgumentException("Give the questions as a list.");
        }
        if (!(given instanceof final List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("Give the questions as a list of at least one.");
        }
        if (list.size() > MAX_QUESTIONS) {
            throw new IllegalArgumentException("Ask at most " + MAX_QUESTIONS + " questions at a time.");
        }
        final List<Question> questions = new ArrayList<>();
        for (final Object item : list) {
            if (!(item instanceof final Map<?, ?> map) || !(map.get(QUESTION) instanceof final String text)
                || text.isBlank()) {
                throw new IllegalArgumentException("Each question needs its question.");
            }
            if (text.length() > MAX_QUESTION_CHARS) {
                throw new IllegalArgumentException("A question may be at most " + MAX_QUESTION_CHARS
                                                   + " characters.");
            }
            final List<String> options = new ArrayList<>();
            final List<String> descriptions = new ArrayList<>();
            if (map.get(OPTIONS) instanceof final List<?> given2) {
                for (final Object option : given2) {
                    final String value = checkedLabel(optionLabel(option));
                    if (!value.isEmpty() && !options.contains(value)) {
                        options.add(value);
                        descriptions.add(checkedDescription(optionDescription(option)));
                    }
                }
            }
            final boolean allowCustom = !Boolean.FALSE.equals(map.get(ALLOW_CUSTOM));
            if (options.isEmpty() && !allowCustom) {
                throw new IllegalArgumentException("A question the user can't answer in their own words needs "
                                                   + "options.");
            }
            if (options.size() > MAX_OPTIONS) {
                throw new IllegalArgumentException("Give at most " + MAX_OPTIONS + " options for a question.");
            }
            final String recommended = map.get(RECOMMENDED) instanceof final String value
                                       && options.contains(value.strip())
                    ? value.strip()
                    : null;
            questions.add(new Question(text.strip(), checkedQuestionLabel(map.get(QUESTION_LABEL)), options,
                    descriptions, recommended, allowCustom, checkedPlaceholder(map.get(PLACEHOLDER))));
        }
        if (questions.size() > 1) {
            // Each question's page has a tab, titled by its label.
            questions.stream().filter(question -> question.label() == null).findFirst().ifPresent(question -> {
                throw new IllegalArgumentException("The question '" + question.text() + "' has no label. With 2 or "
                                                   + "more questions, give each a label, its tab: a summary in 1 to "
                                                   + "4 words, under " + MAX_QUESTION_LABEL_CHARS + " characters, "
                                                   + "e.g. 'Environment'. Then call again; nothing was asked.");
            });
        }
        return questions;
    }

    /// @return The question's label, trimmed, or null if none was given.
    /// @throws IllegalArgumentException if it is too long: refused rather than cut, as a cut label reads wrongly.
    private static String checkedQuestionLabel(final Object given) {
        final String value = given instanceof final String text
                ? text.strip()
                : "";
        if (value.length() > MAX_QUESTION_LABEL_CHARS) {
            throw new IllegalArgumentException("The label '" + value + "' is " + value.length() + " characters "
                                               + "long, but a question's label may be at most "
                                               + MAX_QUESTION_LABEL_CHARS + ". Give a summary in 1 to 4 words, "
                                               + "then call again; nothing was asked.");
        }
        return value.isEmpty()
                ? null
                : value;
    }

    /// @return The question's example of the user's own answer, trimmed, or null if none was given.
    /// @throws IllegalArgumentException if it is too long: refused rather than cut, as an option's label is.
    private static String checkedPlaceholder(final Object given) {
        final String value = given instanceof final String text
                ? text.strip()
                : "";
        if (value.length() > MAX_OPTION_LABEL_CHARS) {
            throw new IllegalArgumentException("A question's placeholder may be at most " + MAX_OPTION_LABEL_CHARS
                                               + " characters (one is " + value.length() + "). Give a short "
                                               + "example of an answer, then call again; nothing was asked.");
        }
        return value.isEmpty()
                ? null
                : value;
    }

    /// @return An option's text. Models are asked for text, but some give an object with a label and a
    /// description, as an MCP form's titled choices have.
    private static String optionLabel(final Object option) {
        if (option instanceof final Map<?, ?> map) {
            for (final String key : OPTION_LABEL_KEYS) {
                if (map.get(key) instanceof final String label && !label.isBlank()) {
                    return label;
                }
            }
            return "";
        }
        return option == null
                ? ""
                : String.valueOf(option);
    }

    /// @return What an option given as an object says it means, or an empty string.
    private static String optionDescription(final Object option) {
        return option instanceof final Map<?, ?> map && map.get(OPTION_DESCRIPTION) instanceof final String text
                ? text
                : "";
    }

    /// @return The option's label, trimmed.
    /// @throws IllegalArgumentException if it is too long, telling the model to give a short label instead.
    private static String checkedLabel(final String text) {
        final String value = NullSafe.trim(text);
        if (value.length() > MAX_OPTION_LABEL_CHARS) {
            throw new IllegalArgumentException("The option '" + value.substring(0, SHORT_OPTION_LABEL_CHARS)
                                               + "...' is " + value.length() + " characters long, but an option's "
                                               + "label may be at most " + MAX_OPTION_LABEL_CHARS + ". Give each "
                                               + "option a short label (under " + SHORT_OPTION_LABEL_CHARS
                                               + " characters) and put the detail in its description, as "
                                               + "{\"label\": \"...\", \"description\": \"...\"}, then call "
                                               + "again; nothing was asked.");
        }
        return value;
    }

    /// @return The option's description, trimmed.
    /// @throws IllegalArgumentException if it is too long.
    private static String checkedDescription(final String text) {
        final String value = NullSafe.trim(text);
        if (value.length() > MAX_OPTION_DESCRIPTION_CHARS) {
            throw new IllegalArgumentException("An option's description may be at most "
                                               + MAX_OPTION_DESCRIPTION_CHARS + " characters (one is "
                                               + value.length() + "). Make it shorter, or put the detail in your "
                                               + "answer, then call again; nothing was asked.");
        }
        return value;
    }

    /// @return The questions as a form: a text field per question, titled by its label (its tab) with the question
    /// as its description, or else by the question; whose suggested answers are its examples (or the only answers
    /// allowed, if the user can't give their own), with the recommended one as its default.
    static Map<String, Object> form(final List<Question> questions) {
        final Map<String, Object> properties = new LinkedHashMap<>();
        for (int i = 0; i < questions.size(); i++) {
            final Question question = questions.get(i);
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("type", "string");
            if (question.label() != null) {
                field.put("title", question.label());
                field.put("description", question.text());
            } else {
                field.put("title", question.text());
            }
            final boolean ownAnswerOption = !question.options().isEmpty() && question.allowCustom();
            if (question.options().isEmpty()) {
                FormPlaceholders.put(field, FormPlaceholders.of(question.placeholder(), "your answer"));
            } else if (ownAnswerOption) {
                // The user's own answer reached by a last option, which shows its box (decided by the user
                // 2026-12-18, from chat 243: never a box standing alone under the options).
                final List<String> options = new ArrayList<>(question.options());
                options.add(question.another());
                field.put("oneOf", options.stream().map(AskUserTool::option).toList());
                putDescriptions(field, question, true);
            } else {
                field.put("enum", question.options());
                putDescriptions(field, question, false);
            }
            if (question.recommended() != null) {
                field.put("default", question.recommended());
            }
            field.put("maxLength", MAX_ANSWER_CHARS);
            properties.put(fieldName(i), field);
            if (ownAnswerOption) {
                properties.put(fieldName(i) + TYPED_SUFFIX, typedBox(fieldName(i), question));
            }
        }
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        form.put("properties", properties);
        form.put("required", IntStream.range(0, questions.size()).mapToObj(AskUserTool::fieldName).toList());
        return form;
    }

    // What each option means, shown under it, if the agent explained any; none for another answer.
    private static void putDescriptions(final Map<String, Object> field,
                                        final Question question,
                                        final boolean another) {
        if (question.optionDescriptions().stream().anyMatch(description -> !description.isEmpty())) {
            final List<String> descriptions = new ArrayList<>(question.optionDescriptions());
            if (another) {
                descriptions.add("");
            }
            field.put(OPTION_DESCRIPTIONS, descriptions);
        }
    }

    // The box for the user's own answer, shown when its question's last option, another answer, is chosen, and
    // needing text then.
    private static Map<String, Object> typedBox(final String fieldName, final Question question) {
        final Map<String, Object> typed = new LinkedHashMap<>();
        typed.put("type", "string");
        typed.put("title", question.another());
        // The agent's example of the user's own answer, if it gave one (agreed with the user 2026-12-18, from chat
        // 243: an index name's box without a valid name), then what the box is for.
        FormPlaceholders.put(typed, FormPlaceholders.of(question.placeholder(),
                FormPlaceholders.purposeOf(question.another())));
        typed.put("maxLength", MAX_ANSWER_CHARS);
        // In order, as the chat's golden runs show it.
        final Map<String, Object> typedFor = new LinkedHashMap<>();
        typedFor.put("field", fieldName);
        typedFor.put("options", List.of(question.another()));
        typed.put(TYPED_FOR, typedFor);
        return typed;
    }

    // An option of a question's choice, its label its value.
    private static Map<String, Object> option(final String label) {
        final Map<String, Object> option = new LinkedHashMap<>();
        option.put("const", label);
        option.put("title", label);
        return option;
    }

    /// @return The answers, as the model is given them.
    static String answers(final List<Question> questions, final Map<String, Object> content) {
        final StringBuilder sb = new StringBuilder("The user answered:");
        for (int i = 0; i < questions.size(); i++) {
            final Question question = questions.get(i);
            final String answer = answer(question, content, fieldName(i));
            sb.append("\n- ").append(question.text()).append("\n  ");
            if (answer.isEmpty()) {
                sb.append("(no answer)");
            } else {
                sb.append(answer);
                if (!question.options().contains(answer)) {
                    sb.append(" (in their own words)");
                }
            }
        }
        return sb.toString();
    }

    // A question's answer: the option chosen, or the box's text where another answer was chosen (or nothing chosen
    // and text typed). A client showing the question as a box may send the user's own words as the choice itself.
    private static String answer(final Question question, final Map<String, Object> content, final String name) {
        final String chosen = NullSafe.trim(NullSafe.get(content.get(name), String::valueOf));
        final String typed = NullSafe.trim(NullSafe.get(content.get(name + TYPED_SUFFIX), String::valueOf));
        return chosen.isEmpty() || (question.allowCustom() && chosen.equals(question.another()))
                ? typed
                : chosen;
    }

    private static String fieldName(final int index) {
        return "q" + (index + 1);
    }


    // --------------------------------------------------------------------------------


    /// A question for the user.
    ///
    /// @param text               The question.
    /// @param label              Its tab's title, a summary of it, or null if none was given.
    /// @param options            Answers to choose from.
    /// @param optionDescriptions What each answer means, an empty string for one the agent didn't explain.
    /// @param recommended        The answer the agent recommends, or null.
    /// @param allowCustom        True if the user may give their own answer.
    /// @param placeholder        The agent's example of the user's own answer, or null.
    record Question(String text,
                    String label,
                    List<String> options,
                    List<String> optionDescriptions,
                    String recommended,
                    boolean allowCustom,
                    String placeholder) {

        /// @return The last option, showing the box for the user's own answer: "Another" and the question's label,
        /// e.g. `Another index name`, or `Another answer` for a question without one.
        String another() {
            return "Another " + (label == null
                    ? "answer"
                    : FormPlaceholders.purposeOf(label));
        }
    }
}
