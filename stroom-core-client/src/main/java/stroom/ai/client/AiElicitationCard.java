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

import stroom.svg.shared.SvgImage;
import stroom.util.shared.NullSafe;
import stroom.widget.util.client.HtmlBuilder;
import stroom.widget.util.client.HtmlBuilder.Attribute;

import com.google.gwt.dom.client.Element;
import com.google.gwt.dom.client.InputElement;
import com.google.gwt.dom.client.NodeList;
import com.google.gwt.dom.client.SelectElement;
import com.google.gwt.dom.client.TextAreaElement;
import com.google.gwt.json.client.JSONArray;
import com.google.gwt.json.client.JSONBoolean;
import com.google.gwt.json.client.JSONObject;
import com.google.gwt.json.client.JSONParser;
import com.google.gwt.json.client.JSONString;
import com.google.gwt.json.client.JSONValue;
import com.google.gwt.safehtml.shared.SafeHtml;
import com.google.gwt.safehtml.shared.SafeHtmlUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/// The fields of a form an MCP tool asked the user to fill in (MCP elicitation), shown in the chat's card for it:
/// a text box for text and numbers, a list for a choice of one, and tick boxes for true/false and for a choice of
/// several. The server's message is shown as Markdown, sanitised as the chat's answers are; everything else it wrote
/// is shown as text, never as HTML.
final class AiElicitationCard {

    /// On each input: the name of the field it is for.
    static final String FIELD_ATTRIBUTE = "data-form-field";
    /// On each input: how to read it (text, choice, flag or several).
    static final String KIND_ATTRIBUTE = "data-form-kind";
    /// On each answer to click: the answer.
    static final String OPTION_ATTRIBUTE = "data-question-option";
    /// On each Back button.
    static final String BACK_ATTRIBUTE = "data-question-back";
    /// On the Send button beside the box for the user's own answer.
    static final String SEND_ATTRIBUTE = "data-question-send";
    /// The class of a question.
    static final String QUESTION_CLASS = "ai-question";
    /// The class of the box for the user's own answer.
    static final String CUSTOM_ANSWER_CLASS = "ai-question-custom";
    /// The class of a question not being shown.
    static final String LATER_CLASS = "ai-question--later";

    /// The class of a form's questions.
    static final String FORM_CLASS = "ai-form";
    /// On a form of two questions or more, asked a page each.
    static final String PAGED_CLASS = "ai-form--paged";
    /// On a form: true for questions answered by a click.
    static final String QUESTIONS_ATTRIBUTE = "data-form-questions";
    /// On each page: its position, the Review page last.
    static final String PAGE_ATTRIBUTE = "data-form-page";
    /// On each tab, and each line of the Review page: the page it shows.
    static final String TAB_ATTRIBUTE = "data-form-tab";
    /// The class of a tab.
    static final String TAB_CLASS = "ai-form-tab";
    /// On a tab of an "at least one of" set none of whose questions gives a value, once Review has been shown.
    static final String TAB_WARNING_CLASS = "ai-form-tab--warning";
    /// On a form whose Review page has been shown.
    static final String REVIEWED_CLASS = "ai-form--reviewed";
    /// The class of a tab's mark.
    static final String TAB_MARK_CLASS = "ai-form-tab-mark";
    /// On each Next button.
    static final String NEXT_ATTRIBUTE = "data-form-next";
    /// The class of a page's Back and Next buttons' row.
    static final String NAV_CLASS = "ai-form-nav";
    /// The class of the arrow on a Back or Next button.
    static final String NAV_ICON_CLASS = "ai-form-nav-icon";
    /// The class of the Review page.
    static final String REVIEW_CLASS = "ai-form-review";
    /// The class of the Review page's lines.
    static final String REVIEW_LINES_CLASS = "ai-form-review-lines";
    /// On a page that has been answered: a choice made, or passed with Next.
    static final String ANSWERED_CLASS = "ai-form-page--answered";
    /// The class of an option's box.
    static final String OPTION_CLASS = "ai-form-option";
    /// On a form of a single question asking a choice of one, whose options are buttons sending the answer.
    static final String BUTTONS_CLASS = "ai-form--buttons";
    /// The class of an option's button, on a form of [#BUTTONS_CLASS].
    static final String OPTION_BUTTON_CLASS = "ai-form-option-button";
    /// On the Send button of the box to type a value in, on a form of [#BUTTONS_CLASS].
    static final String TYPED_SEND_ATTRIBUTE = "data-form-typed-send";
    /// The class of an option's radio button or tick box.
    static final String MARK_CLASS = "ai-form-mark";
    /// On an option chosen.
    static final String CHOSEN_CLASS = "ai-question-option--chosen";
    /// The class of a box to type a value in that belongs to a choice.
    static final String TYPED_CLASS = "ai-form-typed";
    /// On a box that may be required: the id of the "Required" message under it.
    static final String REQUIRED_MESSAGE_ATTRIBUTE = "data-required-message";
    /// The "Required" message under a required box left empty.
    static final String REQUIRED_MESSAGE_CLASS = "ai-form-required";
    /// The "Required" message while its box isn't marked.
    static final String REQUIRED_HIDDEN_CLASS = "ai-form-required--hidden";
    /// A required box left empty, marked when the user tried to send or move on: a red border.
    static final String INVALID_CLASS = "ai-form-input--invalid";
    /// A page's tab while a box of its page is marked.
    static final String TAB_INVALID_CLASS = "ai-form-tab--invalid";
    /// The attribute naming the form a button answers.
    static final String ELICITATION_ATTRIBUTE = "data-elicitation-id";
    /// The attribute naming what a button does to a form (ACCEPT or DECLINE).
    static final String ELICITATION_ACTION_ATTRIBUTE = "data-elicitation-action";
    /// On a box to type a value in while no option chosen calls for it.
    static final String TYPED_HIDDEN_CLASS = "ai-form-typed--hidden";
    /// On an option that shows its choice's box to type a value in.
    static final String REVEALS_ATTRIBUTE = "data-reveals-typed";
    /// The class of a choice of what a page's typed value is for (e.g. which of a device's values), hidden as its
    /// box to type in is ([#TYPED_HIDDEN_CLASS]) while no option chosen calls for it.
    static final String TARGET_CLASS = "ai-form-target";
    /// On such a choice: the options that show it, a line each.
    static final String REVEALED_BY_ATTRIBUTE = "data-revealed-by";
    /// The class of a page's heading, over the question its field's description asks.
    static final String PAGE_TITLE_CLASS = "ai-form-page-title";
    /// The class of the question a field's description asks.
    static final String PAGE_QUESTION_CLASS = "ai-form-page-question";
    /// The class of the Submit button on the Review page.
    static final String SUBMIT_CLASS = "ai-form-submit";
    /// The kind of the hidden input holding the user's own answer to a question.
    static final String OWN = "own";

    private static final SafeHtml INPUT = SafeHtmlUtils.fromSafeConstant("input");
    private static final SafeHtml TEXTAREA = SafeHtmlUtils.fromSafeConstant("textarea");
    /// On a box for free text: it starts one line high and grows with each line the user adds, to five, then
    /// scrolls (asked for by the user).
    static final String GROWING_CLASS = "ai-textarea-grow";
    private static final SafeHtml SELECT = SafeHtmlUtils.fromSafeConstant("select");
    private static final SafeHtml OPTION = SafeHtmlUtils.fromSafeConstant("option");
    private static final SafeHtml LABEL = SafeHtmlUtils.fromSafeConstant("label");
    private static final SafeHtml BUTTON = SafeHtmlUtils.fromSafeConstant("button");
    static final String TEXT = "text";
    static final String CHOICE = "choice";
    static final String FLAG = "flag";
    static final String SEVERAL = "several";
    /// The kind of the hidden input holding the option chosen with a button, on a form of [#BUTTONS_CLASS].
    static final String CHOSEN = "chosen";

    private AiElicitationCard() {
        // Static only.
    }

    /// Whether a server's form is asked as questions, one at a time, each answered with a suggested answer (a
    /// button) or in the user's own words: when every field suggests its answers. Seen: classify_kinds' "Accept
    /// all 3, or type your amendments" shown as a bare text box, with no button to accept and no blank answer
    /// allowed.
    ///
    /// @param fields The form's fields.
    /// @return True when there are fields and each suggests answers.
    static boolean asQuestions(final List<AiElicitationForm.Field> fields) {
        return !fields.isEmpty() && fields.stream().allMatch(AiElicitationForm.Field::isCustom);
    }

    /// @param fields A form's fields, from [AiElicitationForm#fields(String)].
    /// @return The form's one field if it is a single yes or no question, to answer with Yes and No buttons rather
    /// than a form, or null if the form has other fields.
    static AiElicitationForm.Field yesNoQuestion(final List<AiElicitationForm.Field> fields) {
        if (fields.size() != 1) {
            return null;
        }
        final AiElicitationForm.Field field = fields.get(0);
        return "boolean".equals(field.getType()) && !field.isMulti()
                ? field
                : null;
    }

    /// Adds what a yes or no question says beyond the form's message: its title, if it isn't the message's first
    /// line, and its description.
    ///
    /// @param hb       Where to add it.
    /// @param field    The question, from [#yesNoQuestion(List)].
    /// @param message  The form's message, already shown.
    static void appendYesNoQuestion(final HtmlBuilder hb,
                                    final AiElicitationForm.Field field,
                                    final String message) {
        if (field.getTitle() != null && !field.getTitle().equals(firstLine(message, null))) {
            hb.div(field.getTitle(), Attribute.className("ai-elicitation-label"));
        }
        if (field.getDescription() != null) {
            hb.div(field.getDescription(), Attribute.className("ai-elicitation-description"));
        }
    }

    /// Adds the form's fields.
    ///
    /// @param hb     Where to add them.
    /// @param fields The form's fields, from [AiElicitationForm#fields(String)].
    static void appendFields(final HtmlBuilder hb, final List<AiElicitationForm.Field> fields, final String formId) {
        if (fields.isEmpty()) {
            return;
        }
        hb.div(form -> {
            for (final AiElicitationForm.Field field : fields) {
                form.div(row -> appendField(row, field, formId), Attribute.className("ai-elicitation-field"));
            }
        }, Attribute.className("ai-elicitation-form"));
    }

    private static void appendField(final HtmlBuilder row, final AiElicitationForm.Field field, final String formId) {
        final String required = field.isRequired()
                ? " *"
                : "";
        final boolean flag = "boolean".equals(field.getType()) && !field.isMulti();
        // A tick box has its title as its own label.
        if (!flag) {
            row.div(field.getTitle() + required, Attribute.className("ai-elicitation-label"));
        }
        if (field.getDescription() != null) {
            row.div(field.getDescription(), Attribute.className("ai-elicitation-description"));
        }
        if (flag) {
            checkBox(row, field.getTitle() + required, field, FLAG, "true", "true".equals(field.getDefault()));
        } else {
            appendInput(row, field, formId);
        }
    }

    // A field's input: tick boxes for a choice of several, a drop-down list for a choice of one, and a box for text.
    private static void appendInput(final HtmlBuilder row, final AiElicitationForm.Field field, final String formId) {
        if (field.isMulti()) {
            for (final int i : recommendedFirst(field.getValues(), field.getDefaults())) {
                checkBox(row, field.getLabels().get(i), field, SEVERAL, field.getValues().get(i),
                        field.getDefaults().contains(field.getValues().get(i)));
            }
        } else if (!field.getValues().isEmpty() && !field.isCustom()) {
            row.elem(select -> {
                if (!field.isRequired()) {
                    select.elem("", OPTION, new Attribute("value", ""));
                }
                for (final int i : recommendedFirst(field.getValues(), field.getDefaults())) {
                    final String value = field.getValues().get(i);
                    if (value.equals(field.getDefault())) {
                        select.elem(field.getLabels().get(i), OPTION, new Attribute("value", value),
                                new Attribute("selected", "selected"));
                    } else {
                        select.elem(field.getLabels().get(i), OPTION, new Attribute("value", value));
                    }
                }
            }, SELECT, Attribute.className("allow-focus ai-elicitation-input"),
                    new Attribute(FIELD_ATTRIBUTE, field.getName()),
                    new Attribute(KIND_ATTRIBUTE, CHOICE));
        } else if (NullSafe.isBlankString(field.getFormat())) {
            // Free text: several lines if the user wants (Shift+Enter).
            final List<Attribute> attributes = new ArrayList<>(List.of(
                    Attribute.className("allow-focus ai-elicitation-input " + GROWING_CLASS),
                    new Attribute("rows", "1"),
                    new Attribute("placeholder", placeholder(field)),
                    new Attribute(FIELD_ATTRIBUTE, field.getName()),
                    new Attribute(KIND_ATTRIBUTE, TEXT)));
            if (field.isRequired()) {
                attributes.add(new Attribute(REQUIRED_MESSAGE_ATTRIBUTE,
                        AiFormPages.requiredMessageId(formId, field.getName())));
            }
            row.elem(NullSafe.string(field.getDefault()), TEXTAREA, attributes.toArray(new Attribute[0]));
            appendRequiredMessage(row, field, formId);
        } else {
            final List<Attribute> attributes = new ArrayList<>(List.of(
                    Attribute.className("allow-focus ai-elicitation-input"),
                    new Attribute("type", "text"),
                    new Attribute("value", NullSafe.string(field.getDefault())),
                    new Attribute("placeholder", placeholder(field)),
                    new Attribute(FIELD_ATTRIBUTE, field.getName()),
                    new Attribute(KIND_ATTRIBUTE, TEXT)));
            if (field.isRequired()) {
                attributes.add(new Attribute(REQUIRED_MESSAGE_ATTRIBUTE,
                        AiFormPages.requiredMessageId(formId, field.getName())));
            }
            row.elem(INPUT, attributes.toArray(new Attribute[0]));
            appendRequiredMessage(row, field, formId);
        }
    }

    // The "Required" message under a required text field, hidden until the field is marked.
    private static void appendRequiredMessage(final HtmlBuilder row,
                                              final AiElicitationForm.Field field,
                                              final String formId) {
        if (field.isRequired()) {
            appendRequiredMessage(row, AiFormPages.requiredMessageId(formId, field.getName()));
        }
    }

    // A "Required" message, hidden until its box is marked.
    private static void appendRequiredMessage(final HtmlBuilder row, final String id) {
        row.div(AiFormPages.REQUIRED, Attribute.className(REQUIRED_MESSAGE_CLASS + " " + REQUIRED_HIDDEN_CLASS),
                Attribute.id(id));
    }

    private static void checkBox(final HtmlBuilder row,
                                 final String label,
                                 final AiElicitationForm.Field field,
                                 final String kind,
                                 final String value,
                                 final boolean checked) {
        // The label holds its box, so clicking the text ticks it.
        row.elem(box -> {
            final List<Attribute> attributes = new ArrayList<>(List.of(Attribute.className("allow-focus"),
                    new Attribute("type", "checkbox"),
                    new Attribute("value", value),
                    new Attribute(FIELD_ATTRIBUTE, field.getName()),
                    new Attribute(KIND_ATTRIBUTE, kind)));
            if (checked) {
                attributes.add(new Attribute("checked", "checked"));
            }
            box.elem(INPUT, attributes.toArray(new Attribute[0]));
            box.span(label);
        }, LABEL, Attribute.className("ai-elicitation-check"));
    }

    // What a text field shows while empty: the server's placeholder (an example, then what it is for), else its
    // format's.
    private static String placeholder(final AiElicitationForm.Field field) {
        return NullSafe.isNonBlankString(field.getPlaceholder())
                ? field.getPlaceholder()
                : placeholder(field.getFormat());
    }

    private static String placeholder(final String format) {
        if ("date".equals(format)) {
            return "YYYY-MM-DD";
        } else if ("date-time".equals(format)) {
            return "YYYY-MM-DDThh:mm:ssZ";
        } else if ("email".equals(format)) {
            return "name@example.com";
        }
        return "";
    }

    /// Adds a form's questions, one to a page: a page's options as boxes to click (a choice of one, with its box to
    /// type a value in shown under them while a chosen option calls for it), tick boxes in the same boxes for a
    /// choice of several, a drop-down list for a long choice of one, and a box for text. With two questions or
    /// more, a row of tabs above, one to each question and a last for Review, Back and Next on each page, and the
    /// form's Submit on the Review page, which lists each answer. A single question asking a choice of one has its
    /// options as buttons instead, a click sending the answer, or, for an option that calls for a typed value,
    /// showing its box to type in with a Send button (decided by the user, 2026-12-15, from chat 222). Stroom AI's
    /// agent's questions (its ask_user tool) also have a box for the user's own answer, sent with Enter or the Send
    /// button beside it.
    ///
    /// @param hb           Where to add them.
    /// @param fields       The form's fields.
    /// @param formId       What tells this form apart from others in the chat (its message's id), for its radio
    ///                     buttons' groups.
    /// @param asQuestions  True for questions answered by a click (the agent's, or a server's form of suggested
    ///                     answers): with one question, choosing an answer sends it.
    /// @param message      What the card already shows of the form's message (the message, or its first line as
    ///                     the card's title), or null. A single question whose title says the same has no heading
    ///                     of its own, so the question isn't shown twice.
    /// @param submitButton Adds the Submit button to the Review page, or null with one question.
    static void appendPages(final HtmlBuilder hb,
                            final List<AiElicitationForm.Field> fields,
                            final String formId,
                            final boolean asQuestions,
                            final String message,
                            final Consumer<HtmlBuilder> submitButton) {
        final List<AiFormPages.Question> questions = AiFormPages.questions(fields);
        final boolean paged = questions.size() > 1;
        final boolean buttons = AiFormPages.asOptionButtons(questions);
        final Map<String, List<String>> answers = AiFormPages.initialAnswers(questions);
        hb.div(form -> {
            if (paged) {
                appendTabs(form, questions, answers);
            }
            for (int i = 0; i < questions.size(); i++) {
                appendPage(form, questions.get(i), i, questions.size(), formId, asQuestions, paged
                        ? null
                        : message, buttons);
            }
            if (paged) {
                form.div(review -> {
                    review.div("Review your answers", Attribute.className("ai-question-text"));
                    review.div(lines -> appendReviewLines(lines, questions, answers),
                            Attribute.className(REVIEW_LINES_CLASS));
                    review.div(nav -> {
                        appendBackButton(nav);
                        if (submitButton != null) {
                            submitButton.accept(nav);
                        }
                    }, Attribute.className(NAV_CLASS));
                }, Attribute.className(QUESTION_CLASS + " " + REVIEW_CLASS + " " + LATER_CLASS),
                        new Attribute(PAGE_ATTRIBUTE, String.valueOf(questions.size())));
            }
        }, Attribute.className(FORM_CLASS + (paged
                        ? " " + PAGED_CLASS
                        : "") + (buttons
                        ? " " + BUTTONS_CLASS
                        : "")),
                new Attribute(QUESTIONS_ATTRIBUTE, String.valueOf(asQuestions)));
    }

    private static void appendTabs(final HtmlBuilder form,
                                   final List<AiFormPages.Question> questions,
                                   final Map<String, List<String>> answers) {
        form.div(tabs -> {
            for (int i = 0; i < questions.size(); i++) {
                final AiFormPages.Question question = questions.get(i);
                final AiFormPages.TabState state = AiFormPages.tabState(i == 0, false,
                        AiFormPages.isProposed(question, answers));
                appendTab(tabs, i, question.field().getTitle(), state);
            }
            appendTab(tabs, questions.size(), "Review", null);
        }, Attribute.className("ai-form-tabs"), new Attribute("role", "tablist"));
    }

    private static void appendTab(final HtmlBuilder tabs,
                                  final int page,
                                  final String title,
                                  final AiFormPages.TabState state) {
        tabs.elem(tab -> {
            tab.span(state != null
                            ? state.getMark()
                            : "",
                    Attribute.className(TAB_MARK_CLASS), new Attribute("aria-hidden", "true"));
            tab.span(title, Attribute.className("ai-form-tab-title"));
        }, BUTTON, Attribute.className("allow-focus " + TAB_CLASS + (state != null
                        ? " " + state.getClassName()
                        : " ai-form-tab--review")),
                new Attribute("role", "tab"),
                new Attribute("aria-selected", String.valueOf(state == AiFormPages.TabState.CURRENT)),
                Attribute.title(title),
                new Attribute(TAB_ATTRIBUTE, String.valueOf(page)));
    }

    /// Adds the lines of the Review page: each question's title and its answer, a line each, clicked to go back to
    /// its page.
    ///
    /// @param hb        Where to add them.
    /// @param questions The form's questions.
    /// @param answers   What each field holds, by name.
    static void appendReviewLines(final HtmlBuilder hb,
                                  final List<AiFormPages.Question> questions,
                                  final Map<String, List<String>> answers) {
        for (final AiFormPages.ReviewLine line : AiFormPages.reviewLines(questions, answers)) {
            hb.elem(button -> {
                button.span(line.title(), Attribute.className("ai-form-review-title"));
                button.span(answer -> {
                    answer.span(line.answer(), Attribute.className("ai-form-review-answer" + (line.answered()
                            ? ""
                            : " ai-form-review-answer--missing")));
                    if (line.note() != null) {
                        answer.span(line.note(), Attribute.className("ai-form-review-note"));
                    }
                }, Attribute.className("ai-form-review-value"));
            }, BUTTON, Attribute.className("allow-focus ai-form-review-line" + (line.note() != null
                            ? " ai-form-review-line--needed"
                            : "")),
                    Attribute.title("Change this answer"),
                    new Attribute(TAB_ATTRIBUTE, String.valueOf(line.page())));
        }
    }

    private static void appendPage(final HtmlBuilder form,
                                   final AiFormPages.Question question,
                                   final int index,
                                   final int count,
                                   final String formId,
                                   final boolean asQuestions,
                                   final String message,
                                   final boolean buttons) {
        final AiElicitationForm.Field field = question.field();
        form.div(page -> {
            appendPageHeading(page, field, asQuestions, message);
            if (buttons) {
                appendOptionButtons(page, question);
            } else if (AiFormPages.asOptionBoxes(field)) {
                appendOptionBoxes(page, question, formId);
            } else if (field.isFlag()) {
                page.div(options -> optionBox(options, field, "checkbox", FLAG, "true", "Yes", null,
                                "true".equals(field.getDefault()), false, false, null),
                        Attribute.className("ai-question-options"));
            } else {
                appendInput(page, field, formId);
            }
            if (question.target() != null) {
                appendTarget(page, question);
            }
            if (question.typed() != null) {
                appendTypedBox(page, question, buttons, formId);
            }
            if (field.isCustom() || (asQuestions && field.getValues().isEmpty())) {
                appendOwnAnswer(page, field);
            }
            if (count > 1) {
                page.div(nav -> {
                    if (index > 0) {
                        appendBackButton(nav);
                    }
                    // Next on the last question's page too, though it shows the Review page (decided by the user,
                    // 2026-12-15, from chat 222).
                    appendNextButton(nav);
                }, Attribute.className(NAV_CLASS));
            }
        }, Attribute.className(QUESTION_CLASS + (index == 0
                        ? ""
                        : " " + LATER_CLASS)),
                new Attribute(PAGE_ATTRIBUTE, String.valueOf(index)));
    }

    // Back: a left arrow before its text.
    private static void appendBackButton(final HtmlBuilder nav) {
        nav.elem(button -> {
            appendNavIcon(button, SvgImage.ARROW_LEFT);
            button.span("Back");
        }, BUTTON, Attribute.className("allow-focus ai-form-nav-button ai-form-nav-button--back"),
                new Attribute(BACK_ATTRIBUTE, "true"));
    }

    // Next: a right arrow at its right end.
    private static void appendNextButton(final HtmlBuilder nav) {
        nav.elem(button -> {
            button.span("Next");
            appendNavIcon(button, SvgImage.ARROW_RIGHT);
        }, BUTTON, Attribute.className("allow-focus ai-form-nav-button ai-form-nav-button--next"),
                new Attribute(NEXT_ATTRIBUTE, "true"));
    }

    /// Adds a form's Submit button, beside the Review page's Back or, for a single question, beside Decline: styled
    /// as the Next button, with a tick before its text (decided by the user, 2026-12-16: it had the approval
    /// buttons' style, unlike Back and Next).
    ///
    /// @param nav        Where the button goes: the Review page's row of Back and Next buttons, or the footer.
    /// @param attributes The button's own attributes: the form it sends and its action.
    static void appendSubmitButton(final HtmlBuilder nav, final List<Attribute> attributes) {
        final List<Attribute> all = new ArrayList<>();
        all.add(Attribute.className("allow-focus ai-form-nav-button ai-form-nav-button--next " + SUBMIT_CLASS));
        all.addAll(attributes);
        nav.elem(button -> {
            appendNavIcon(button, SvgImage.OK);
            button.span("Submit");
        }, BUTTON, all.toArray(new Attribute[0]));
    }

    /// @param formId The form's id.
    /// @return The Submit button's own attributes: the form it sends and its action, never disabled (decided by the
    /// user 2026-12-16: a required box left empty is marked when it is clicked, rather than the button greyed out).
    static List<Attribute> submitAttributes(final String formId) {
        return List.of(new Attribute(ELICITATION_ATTRIBUTE, formId),
                new Attribute(ELICITATION_ACTION_ATTRIBUTE, "ACCEPT"),
                Attribute.title("Send these answers"));
    }

    /// Adds a form's Decline button (or its Skip these questions): styled as Back and Next, in red, with a cross
    /// before its text (decided by the user, 2026-12-16).
    ///
    /// @param footer     Where the button goes.
    /// @param label      Its text.
    /// @param attributes The button's own attributes: the form it declines and its action.
    static void appendDeclineButton(final HtmlBuilder footer, final String label, final List<Attribute> attributes) {
        final List<Attribute> all = new ArrayList<>();
        all.add(Attribute.className("allow-focus ai-form-nav-button ai-form-nav-button--decline"));
        all.addAll(attributes);
        footer.elem(button -> {
            appendNavIcon(button, SvgImage.CANCEL);
            button.span(label);
        }, BUTTON, all.toArray(new Attribute[0]));
    }

    private static void appendNavIcon(final HtmlBuilder button, final SvgImage image) {
        button.span(icon -> icon.appendTrustedString(image.getSvg()),
                Attribute.className("svg-image " + image.getClassName() + " " + NAV_ICON_CLASS),
                new Attribute("aria-hidden", "true"));
    }

    /// Adds a page's heading: a field's title (its tab's label) as the question, or, when the field has a
    /// description, the title as a heading over the description, which then asks the question. A title that says
    /// the same as the form's message, already shown, is left out (seen in chat 222: a server's question shown as
    /// its message, then again as its field's title with " *").
    ///
    /// @param page        Where to add it.
    /// @param field       The page's field.
    /// @param asQuestions True for the agent's questions, which mark none as required.
    /// @param message     What the card already shows of the form's message, or null.
    static void appendPageHeading(final HtmlBuilder page,
                                  final AiElicitationForm.Field field,
                                  final boolean asQuestions,
                                  final String message) {
        final boolean repeatsMessage = saysTheSame(field.getTitle(), message);
        final String title = field.getTitle() + (field.isRequired() && !asQuestions
                ? " *"
                : "");
        if (NullSafe.isBlankString(field.getDescription())) {
            if (!repeatsMessage) {
                page.div(title, Attribute.className("ai-question-text"));
            }
        } else {
            if (!repeatsMessage) {
                page.div(title, Attribute.className(PAGE_TITLE_CLASS));
            }
            page.div(field.getDescription(), Attribute.className("ai-question-text " + PAGE_QUESTION_CLASS));
        }
    }

    /// @param title   A field's title.
    /// @param message A form's message, or null.
    /// @return True if the title says the same as the message's first line, ignoring Markdown marks, spaces, a
    /// trailing '?' and a required mark (" *"); a title cut short with "…" (as the Stroom MCP server cuts a long
    /// question to be its field's title) says the same if the line starts with what it keeps.
    static boolean saysTheSame(final String title, final String message) {
        final String titleText = comparable(firstLine(title, null));
        final String messageText = comparable(firstLine(message, null));
        if (titleText == null || messageText == null || titleText.isEmpty()) {
            return false;
        }
        if (titleText.endsWith("…")) {
            final String kept = comparable(titleText.substring(0, titleText.length() - 1));
            return !kept.isEmpty() && messageText.startsWith(kept);
        }
        return titleText.equals(messageText);
    }

    // A line as compared: without Markdown's emphasis and code marks, its spaces as one, and without a trailing '?'.
    private static String comparable(final String text) {
        if (text == null) {
            return null;
        }
        final String plain = text.replaceAll("[*_`]", "")
                .replaceAll("\\s+", " ")
                .trim();
        return plain.endsWith("?")
                ? plain.substring(0, plain.length() - 1).trim()
                : plain;
    }

    private static void appendOptionBoxes(final HtmlBuilder page,
                                          final AiFormPages.Question question,
                                          final String formId) {
        final AiElicitationForm.Field field = question.field();
        final List<String> chosen = AiFormPages.initialAnswer(field);
        final String group = "ai-form-" + formId + "-" + field.getName();
        page.div(options -> {
            for (final int i : recommendedFirst(field.getValues(), field.getDefaults())) {
                final AiElicitationForm.Choice choice = field.getChoices().get(i);
                final boolean recommended = field.getDefaults().contains(choice.value());
                optionBox(options, field, field.isMulti()
                                ? "checkbox"
                                : "radio",
                        field.isMulti()
                                ? SEVERAL
                                : CHOICE,
                        choice.value(), choice.label(), choice,
                        chosen.contains(choice.value()), recommended,
                        AiFormPages.revealsTyped(question, choice.value()),
                        field.isMulti()
                                ? null
                                : group);
            }
        }, Attribute.className("ai-question-options"), new Attribute("role", field.isMulti()
                ? "group"
                : "radiogroup"), new Attribute("aria-label", field.getTitle()));
    }

    // An option: an outlined box holding its themed radio button or tick box (the browser's own, drawn by CSS, so
    // the keyboard and screen readers work as for any), its label, what it means, the bare value it stands for,
    // where that came from, and Recommended if it is the server's proposal. The box is the input's label, so a
    // click anywhere on it chooses it.
    private static void optionBox(final HtmlBuilder options,
                                  final AiElicitationForm.Field field,
                                  final String inputType,
                                  final String kind,
                                  final String value,
                                  final String label,
                                  final AiElicitationForm.Choice choice,
                                  final boolean checked,
                                  final boolean recommended,
                                  final boolean revealsTyped,
                                  final String group) {
        options.elem(box -> {
            final List<Attribute> attributes = new ArrayList<>(List.of(
                    Attribute.className("allow-focus " + MARK_CLASS),
                    new Attribute("type", inputType),
                    new Attribute("value", value),
                    new Attribute(FIELD_ATTRIBUTE, field.getName()),
                    new Attribute(KIND_ATTRIBUTE, kind),
                    new Attribute(OPTION_ATTRIBUTE, value)));
            if (group != null) {
                attributes.add(new Attribute("name", group));
            }
            if (checked) {
                attributes.add(new Attribute("checked", "checked"));
            }
            if (revealsTyped) {
                attributes.add(new Attribute(REVEALS_ATTRIBUTE, "true"));
            }
            box.elem(INPUT, attributes.toArray(new Attribute[0]));
            appendOptionText(box, label, choice, recommended);
        }, LABEL, Attribute.className("ai-question-option " + OPTION_CLASS
                                      + (recommended
                ? " ai-question-option--recommended"
                : "")
                                      + (checked
                ? " " + CHOSEN_CLASS
                : "")));
    }

    // What an option says: its label, the bare value it stands for, where that came from, what it means, and
    // Recommended if it is the server's proposal.
    private static void appendOptionText(final HtmlBuilder box,
                                         final String label,
                                         final AiElicitationForm.Choice choice,
                                         final boolean recommended) {
        box.span(text -> {
            text.span(line -> {
                line.span(label, Attribute.className("ai-question-option-label"));
                if (choice != null && choice.shownValue() != null) {
                    line.span(choice.shownValue(), Attribute.className("ai-form-chip"));
                }
                if (choice != null && choice.source() != null) {
                    line.span(choice.source(), Attribute.className("ai-form-source"));
                }
            }, Attribute.className("ai-form-option-line"));
            if (choice != null && choice.description() != null) {
                text.span(choice.description(), Attribute.className("ai-question-option-description"));
            }
        }, Attribute.className("ai-question-option-text"));
        if (recommended) {
            box.span("Recommended", Attribute.className("ai-question-recommended"));
        }
    }

    // A single question's choice of one as buttons, one to an option, a click sending it (or, for an option that
    // calls for a typed value, showing its box to type in), and the hidden input holding the option chosen. The
    // option chosen to start with is the server's proposal where its box to type in starts shown, else none.
    private static void appendOptionButtons(final HtmlBuilder page, final AiFormPages.Question question) {
        final AiElicitationForm.Field field = question.field();
        final String chosen = AiFormPages.revealsTyped(question, field.getDefault())
                              && field.getValues().contains(field.getDefault())
                ? field.getDefault()
                : "";
        page.div(options -> {
            for (final int i : recommendedFirst(field.getValues(), field.getDefaults())) {
                final AiElicitationForm.Choice choice = field.getChoices().get(i);
                final boolean recommended = field.getDefaults().contains(choice.value());
                final List<Attribute> attributes = new ArrayList<>(List.of(
                        Attribute.className("allow-focus ai-question-option " + OPTION_BUTTON_CLASS
                                            + (recommended
                                ? " ai-question-option--recommended"
                                : "")
                                            + (chosen.equals(choice.value())
                                ? " " + CHOSEN_CLASS
                                : "")),
                        new Attribute("type", "button"),
                        new Attribute(OPTION_ATTRIBUTE, choice.value())));
                if (AiFormPages.revealsTyped(question, choice.value())) {
                    attributes.add(new Attribute(REVEALS_ATTRIBUTE, "true"));
                }
                options.elem(button -> appendOptionText(button, choice.label(), choice, recommended), BUTTON,
                        attributes.toArray(new Attribute[0]));
            }
        }, Attribute.className("ai-question-options"), new Attribute("role", "group"),
                new Attribute("aria-label", field.getTitle()));
        page.elem(INPUT, new Attribute("type", "hidden"),
                new Attribute("value", chosen),
                new Attribute(FIELD_ATTRIBUTE, field.getName()),
                new Attribute(KIND_ATTRIBUTE, CHOSEN));
    }

    // The box to type a value in that belongs to a choice: under its options, hidden unless the chosen option
    // calls for it. A single question's options as buttons send the value typed with a Send button on a row of its
    // own under it.
    private static void appendTypedBox(final HtmlBuilder page,
                                       final AiFormPages.Question question,
                                       final boolean sendButton,
                                       final String formId) {
        final AiElicitationForm.Field typed = question.typed();
        final boolean shown = AiFormPages.revealsTyped(question, question.field().getDefault())
                              && question.field().getValues().contains(question.field().getDefault());
        page.div(box -> {
            box.div(typed.getTitle(), Attribute.className("ai-elicitation-label"));
            if (typed.getDescription() != null) {
                box.div(typed.getDescription(), Attribute.className("ai-elicitation-description"));
            }
            // Required for some options at least (another value), its "Required" message under it.
            final String messageId = AiFormPages.requiredMessageId(formId, typed.getName());
            box.elem(NullSafe.string(typed.getDefault()), TEXTAREA,
                    Attribute.className("allow-focus ai-elicitation-input " + GROWING_CLASS),
                    new Attribute("rows", "1"),
                    new Attribute("placeholder", placeholder(typed)),
                    new Attribute("aria-label", typed.getTitle()),
                    new Attribute(FIELD_ATTRIBUTE, typed.getName()),
                    new Attribute(KIND_ATTRIBUTE, TEXT),
                    new Attribute(REQUIRED_MESSAGE_ATTRIBUTE, messageId));
            appendRequiredMessage(box, messageId);
            if (sendButton) {
                // On a row of its own as Back and Next are, styled as Next with its right arrow (decided by the
                // user, 2026-12-16, from chat 230: it sat at the far right).
                box.div(nav -> nav.elem(button -> {
                    button.span("Send");
                    appendNavIcon(button, SvgImage.ARROW_RIGHT);
                }, BUTTON, Attribute.className("allow-focus ai-form-nav-button ai-form-nav-button--next"),
                        new Attribute("title", "Send this answer (Enter)"),
                        new Attribute(TYPED_SEND_ATTRIBUTE, "true")), Attribute.className(NAV_CLASS));
            }
        }, Attribute.className(TYPED_CLASS + (shown
                ? ""
                : " " + TYPED_HIDDEN_CLASS)));
    }

    // The choice of what a value typed in the page's box is for (e.g. which of a device's values), a drop-down list
    // its proposal starts on: over the box, hidden unless the chosen option is one it lists.
    private static void appendTarget(final HtmlBuilder page, final AiFormPages.Question question) {
        final AiElicitationForm.Field target = question.target();
        final boolean shown = AiFormPages.revealsTarget(question, question.field().getDefault())
                              && question.field().getValues().contains(question.field().getDefault());
        final String chosen = AiFormPages.initialAnswer(target).get(0);
        page.div(box -> {
            box.div(target.getTitle(), Attribute.className("ai-elicitation-label"));
            box.elem(select -> {
                for (int i = 0; i < target.getValues().size(); i++) {
                    final String value = target.getValues().get(i);
                    if (value.equals(chosen)) {
                        select.elem(target.getLabels().get(i), OPTION, new Attribute("value", value),
                                new Attribute("selected", "selected"));
                    } else {
                        select.elem(target.getLabels().get(i), OPTION, new Attribute("value", value));
                    }
                }
            }, SELECT, Attribute.className("allow-focus ai-elicitation-input"),
                    new Attribute("aria-label", target.getTitle()),
                    new Attribute(FIELD_ATTRIBUTE, target.getName()),
                    new Attribute(KIND_ATTRIBUTE, CHOICE));
        }, Attribute.className(TARGET_CLASS + (shown
                        ? ""
                        : " " + TYPED_HIDDEN_CLASS)),
                new Attribute(REVEALED_BY_ATTRIBUTE, String.join("\n", target.getTypedFor().options())));
    }

    // The user's own answer to a question, sent with Enter or the Send button beside it, held for sending in a
    // hidden input that, once it holds an answer, is sent rather than an option.
    private static void appendOwnAnswer(final HtmlBuilder page, final AiElicitationForm.Field field) {
        page.div(custom -> {
            custom.elem("", TEXTAREA, Attribute.className("allow-focus ai-elicitation-input "
                                                          + CUSTOM_ANSWER_CLASS + " "
                                                          + GROWING_CLASS),
                    new Attribute("rows", "1"),
                    new Attribute("placeholder", NullSafe.isNonBlankString(field.getPlaceholder())
                            ? field.getPlaceholder()
                            : field.getValues().isEmpty()
                                    ? "Type your answer"
                                    : "Or type your own answer"));
            custom.elem("Send", BUTTON,
                    Attribute.className("allow-focus ai-question-send"),
                    new Attribute("title", "Send this answer (Enter)"),
                    new Attribute(SEND_ATTRIBUTE, "true"));
        }, Attribute.className("ai-question-custom-row"));
        page.elem(INPUT, new Attribute("type", "hidden"),
                new Attribute(FIELD_ATTRIBUTE, field.getName()),
                new Attribute(KIND_ATTRIBUTE, OWN));
    }

    /// @param values      A field's options.
    /// @param recommended The options recommended (the field's default, or defaults).
    /// @return The positions of the options in the order to show them: those recommended first, then the rest, each
    /// in the order given.
    static List<Integer> recommendedFirst(final List<String> values, final List<String> recommended) {
        final List<Integer> order = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            if (recommended.contains(values.get(i))) {
                order.add(i);
            }
        }
        for (int i = 0; i < values.size(); i++) {
            if (!recommended.contains(values.get(i))) {
                order.add(i);
            }
        }
        return order;
    }

    /// @param title  The form's own title (Stroom AI's own tools give each form one), or null if it has none.
    /// @param server The server asking.
    /// @return The heading of a waiting form's card: its own title, else that the server needs the user's input
    /// (decided by the user 2026-12-17, from chat 232: every card read "Stroom AI needs your input", which a form's
    /// look says already).
    static String heading(final String title, final String server) {
        return NullSafe.isBlankString(title)
                ? server + " needs your input"
                : title.strip();
    }

    /// @param message  What the server said.
    /// @param fallback What to use if it says nothing.
    /// @return Its first line with text in it, without Markdown heading or emphasis marks, e.g. "Records to
    /// translate as Unknown events" from `**Records to translate as Unknown events**`.
    static String firstLine(final String message, final String fallback) {
        if (message != null) {
            for (final String line : message.split("\n")) {
                // A link's text alone: the line is shown as plain text (a title).
                final String text = line.trim()
                        .replaceAll("\\[([^\\]]*)\\]\\([^)\\s]*\\)", "$1")
                        .replaceAll("^#+\\s*", "")
                        .replaceAll("^[*_]+|[*_]+$", "")
                        .trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return fallback;
    }

    /// @param message What the server said, as Markdown or plain text.
    /// @return The message as Markdown that keeps the server's line breaks: a line followed by another line of
    /// the same paragraph ends with a hard break, as plain text would show it. Fenced code, lists, tables, quotes and
    /// headings are left as they are.
    static String messageMarkdown(final String message) {
        if (message == null) {
            return "";
        }
        final String[] lines = message.replace("\r\n", "\n").split("\n", -1);
        final StringBuilder sb = new StringBuilder();
        boolean inFence = false;
        for (int i = 0; i < lines.length; i++) {
            final String line = lines[i];
            final boolean fence = isFence(line);
            if (fence) {
                inFence = !inFence;
            }
            sb.append(line);
            if (i < lines.length - 1) {
                final boolean breakHere = !inFence
                                          && !fence
                                          && !line.trim().isEmpty()
                                          && !line.trim().startsWith("|")
                                          && !line.trim().startsWith("#")
                                          && !startsBlock(lines[i + 1]);
                sb.append(breakHere
                        ? "  \n"
                        : "\n");
            }
        }
        return sb.toString();
    }

    private static boolean isFence(final String line) {
        final String text = line.trim();
        return text.startsWith("```") || text.startsWith("~~~");
    }

    // Whether a line starts something of its own, so the line before it needs no break.
    private static boolean startsBlock(final String line) {
        final String text = line.trim();
        return text.isEmpty()
               || isFence(line)
               || text.startsWith("#")
               || text.startsWith(">")
               || text.startsWith("|")
               || text.matches("^([-*+]|\\d+[.)])(\\s.*)?$")
               || text.matches("^([-*_]\\s*){3,}$");
    }

    /// Adds what the user answered: each field they gave a value, by its title, with a choice shown by its label
    /// and true/false as Yes/No.
    ///
    /// @param hb        Where to add it.
    /// @param json      An answered ELICITATION message, with its answer as `content`.
    /// @param cardTitle The title shown on the card, or null. A single field that asks the same isn't repeated.
    /// @return True if there was an answer to show.
    static boolean appendAnswer(final HtmlBuilder hb, final String json, final String cardTitle) {
        final List<String[]> rows = answerRows(json);
        if (rows.isEmpty()) {
            return false;
        }
        hb.div(answer -> {
            if (rows.size() == 1 && isCardTitle(rows.get(0)[0], cardTitle)) {
                // The card's title already asks the question, so just the answer.
                answer.div(rows.get(0)[1], Attribute.className("ai-elicitation-answer-value"));
                return;
            }
            for (final String[] row : rows) {
                if (row[0].endsWith("?")) {
                    // A question: its answer below it.
                    answer.div(row[0], Attribute.className("ai-elicitation-answer-title"));
                    answer.div(row[1], Attribute.className("ai-elicitation-answer-value"));
                } else {
                    answer.div(line -> {
                        line.span(row[0] + ": ", Attribute.className("ai-elicitation-answer-title"));
                        line.span(row[1]);
                    });
                }
            }
        }, Attribute.className("ai-elicitation-answer"));
        return true;
    }

    /// @param fieldTitle A field's title.
    /// @param cardTitle  The title shown on the card, or null if there is none.
    /// @return True if the field's title says the same as the card's, ignoring Markdown marks and spaces, so
    /// showing it again would repeat it.
    static boolean isCardTitle(final String fieldTitle, final String cardTitle) {
        return cardTitle != null && cardTitle.equals(firstLine(fieldTitle, null));
    }

    /// @param json     An answered ELICITATION message, with its answer as `content`.
    /// @param question What the form asks, for a field without a title of its own.
    /// @return Each question the user answered and their answer, a line each, e.g. "Question: Which schema
    /// version?" then "Answer: 4.1.0", or null if there is no answer to show.
    static String answerText(final String json, final String question) {
        final List<String> lines = new ArrayList<>();
        for (final String[] row : answerRows(json)) {
            lines.add(AiChatOverview.QUESTION_LABEL + (NullSafe.isNonBlankString(row[0])
                    ? row[0]
                    : question));
            lines.add(AiChatOverview.ANSWER_LABEL + row[1]);
        }
        return lines.isEmpty()
                ? null
                : String.join("\n", lines);
    }

    // Each field the user gave a value, as its title and the value shown.
    private static List<String[]> answerRows(final String json) {
        final List<String[]> rows = new ArrayList<>();
        final JSONObject content;
        try {
            final JSONValue value = JSONParser.parseStrict(json).isObject().get("content");
            content = value != null
                    ? value.isObject()
                    : null;
        } catch (final RuntimeException e) {
            return rows;
        }
        if (content == null) {
            return rows;
        }
        for (final AiElicitationForm.Field field : AiElicitationForm.fields(json)) {
            final String shown = shown(field, content.get(field.getName()));
            if (shown != null) {
                rows.add(new String[]{field.getTitle(), shown});
            }
        }
        return rows;
    }

    private static String shown(final AiElicitationForm.Field field, final JSONValue value) {
        if (value == null || value.isNull() != null) {
            return null;
        }
        if (value.isBoolean() != null) {
            return value.isBoolean().booleanValue()
                    ? "Yes"
                    : "No";
        }
        if (value.isArray() != null) {
            final List<String> labels = new ArrayList<>();
            for (int i = 0; i < value.isArray().size(); i++) {
                labels.add(label(field, text(value.isArray().get(i))));
            }
            return labels.isEmpty()
                    ? null
                    : String.join(", ", labels);
        }
        final String text = text(value);
        return text.isEmpty()
                ? null
                : label(field, text);
    }

    private static String text(final JSONValue value) {
        return value.isString() != null
                ? value.isString().stringValue()
                : value.toString();
    }

    private static String label(final AiElicitationForm.Field field, final String value) {
        final int index = field.getValues().indexOf(value);
        return index >= 0
                ? field.getLabels().get(index)
                : value;
    }

    /// @param json   A waiting ELICITATION message.
    /// @param status Its new status.
    /// @param values For an accepted form, what the user entered (from [#values(Element)]), or null.
    /// @return The message as answered, with the answer as `content`, so it can be shown before the server's
    /// copy is fetched.
    static String answered(final String json, final String status, final Map<String, String> values) {
        try {
            final JSONObject message = JSONParser.parseStrict(json).isObject();
            message.put("status", new JSONString(status));
            if (values != null) {
                final JSONObject content = new JSONObject();
                for (final AiElicitationForm.Field field : AiElicitationForm.fields(json)) {
                    final String value = values.get(field.getName());
                    if (value == null) {
                        continue;
                    }
                    if (field.isMulti()) {
                        content.put(field.getName(), JSONParser.parseStrict(value));
                    } else if ("boolean".equals(field.getType())) {
                        content.put(field.getName(), JSONBoolean.getInstance(Boolean.parseBoolean(value)));
                    } else {
                        content.put(field.getName(), new JSONString(value));
                    }
                }
                message.put("content", content);
            }
            return message.toString();
        } catch (final RuntimeException e) {
            return AiToolMessages.withStatus(json, status);
        }
    }

    /// Reads what the user has entered in a card's form.
    ///
    /// @param card The card's element.
    /// @return Each field's value as text, by name: a choice of several as a JSON list.
    static Map<String, String> values(final Element card) {
        final Map<String, String> values = new HashMap<>();
        final List<String> several = new ArrayList<>();
        final Map<String, List<String>> answers = answers(card, several);
        answers.forEach((name, answer) -> {
            if (several.contains(name)) {
                final JSONArray chosen = new JSONArray();
                for (final String value : answer) {
                    chosen.set(chosen.size(), new JSONString(value));
                }
                values.put(name, chosen.toString());
            } else {
                values.put(name, answer.isEmpty()
                        ? ""
                        : answer.get(0));
            }
        });
        return values;
    }

    /// Reads what the user has entered in a card's form.
    ///
    /// @param card    The card's element.
    /// @param several Where to add the name of each choice of several.
    /// @return Each field's values, by name: one for anything but a choice of several. A choice of one with
    /// nothing chosen (with a radio button or a button) is blank, the user's own answer to a question is taken over
    /// the option chosen, and a box to type a value in that no chosen option shows is blank.
    static Map<String, List<String>> answers(final Element card, final List<String> several) {
        final Map<String, List<String>> answers = new HashMap<>();
        final Map<String, String> own = new HashMap<>();
        final NodeList<Element> inputs = card.getElementsByTagName("input");
        for (int i = 0; i < inputs.getLength(); i++) {
            final InputElement input = InputElement.as(inputs.getItem(i));
            final String name = input.getAttribute(FIELD_ATTRIBUTE);
            final String kind = input.getAttribute(KIND_ATTRIBUTE);
            if (name == null || name.isEmpty()) {
                continue;
            }
            if (TEXT.equals(kind)) {
                answers.put(name, List.of(input.getValue()));
            } else if (FLAG.equals(kind)) {
                answers.put(name, List.of(String.valueOf(input.isChecked())));
            } else if (CHOICE.equals(kind)) {
                if (input.isChecked()) {
                    answers.put(name, List.of(input.getValue()));
                } else {
                    answers.putIfAbsent(name, List.of(""));
                }
            } else if (CHOSEN.equals(kind)) {
                answers.put(name, List.of(input.getValue()));
            } else if (OWN.equals(kind)) {
                own.put(name, input.getValue());
            } else if (SEVERAL.equals(kind)) {
                if (!several.contains(name)) {
                    several.add(name);
                }
                final List<String> chosen = new ArrayList<>(answers.getOrDefault(name, List.of()));
                if (input.isChecked()) {
                    chosen.add(input.getValue());
                }
                answers.put(name, chosen);
            }
        }
        own.forEach((name, answer) -> {
            if (!answer.isEmpty()) {
                answers.put(name, List.of(answer));
            } else {
                answers.putIfAbsent(name, List.of(""));
            }
        });
        final NodeList<Element> areas = card.getElementsByTagName("textarea");
        for (int i = 0; i < areas.getLength(); i++) {
            final TextAreaElement area = TextAreaElement.as(areas.getItem(i));
            final String name = area.getAttribute(FIELD_ATTRIBUTE);
            if (name != null && !name.isEmpty() && TEXT.equals(area.getAttribute(KIND_ATTRIBUTE))) {
                final Element parent = area.getParentElement();
                final boolean hidden = parent != null && parent.hasClassName(TYPED_HIDDEN_CLASS);
                answers.put(name, List.of(hidden
                        ? ""
                        : area.getValue()));
            }
        }
        final NodeList<Element> selects = card.getElementsByTagName("select");
        for (int i = 0; i < selects.getLength(); i++) {
            final SelectElement select = SelectElement.as(selects.getItem(i));
            final String name = select.getAttribute(FIELD_ATTRIBUTE);
            if (name != null && !name.isEmpty()) {
                answers.put(name, List.of(select.getValue()));
            }
        }
        return answers;
    }
}
