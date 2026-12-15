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

import stroom.widget.util.client.ElementUtil;
import stroom.widget.util.client.HtmlBuilder;

import com.google.gwt.dom.client.Element;
import com.google.gwt.dom.client.InputElement;
import com.google.gwt.dom.client.NodeList;
import com.google.gwt.dom.client.TextAreaElement;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/// Moves through a form's pages in the browser (from [AiElicitationCard#appendPages]): choosing an option, Back,
/// Next, a tab, the user's own answer, and the Review page, keeping each page's tab and the Review page's lines up
/// to date. What to do is decided by [AiFormPages]; this only reads and changes the page.
final class AiFormPager {

    private AiFormPager() {
        // Static only.
    }

    /// @param within An element of a form.
    /// @return The form, or null if the element isn't in one.
    static Element form(final Element within) {
        return ElementUtil.findParent(within, element -> hasClass(element, AiElicitationCard.FORM_CLASS), 14);
    }

    /// @param within An element of a form's page.
    /// @return The page, or null if the element isn't on one.
    static Element page(final Element within) {
        return ElementUtil.findParent(within, element -> element.hasAttribute(AiElicitationCard.PAGE_ATTRIBUTE), 10);
    }

    /// @param within An element.
    /// @return The option's box it is in, or null if none.
    static Element optionBox(final Element within) {
        return ElementUtil.findParent(within, element -> hasClass(element, AiElicitationCard.OPTION_CLASS), 5);
    }

    /// @param form A form.
    /// @return True if it is asked a page to a question, with tabs and a Review page.
    static boolean isPaged(final Element form) {
        return form != null && hasClass(form, AiElicitationCard.PAGED_CLASS);
    }

    /// @param form A form.
    /// @return True for questions answered by a click (the agent's, or a server's of suggested answers).
    static boolean isQuestions(final Element form) {
        return form != null && "true".equals(form.getAttribute(AiElicitationCard.QUESTIONS_ATTRIBUTE));
    }

    /// @param form A form.
    /// @return True if it is a single question whose options are buttons sending the answer.
    static boolean hasOptionButtons(final Element form) {
        return form != null && hasClass(form, AiElicitationCard.BUTTONS_CLASS);
    }

    /// An option's button clicked, of a single question whose options are buttons: held as the answer and shown as
    /// chosen, with its box to type a value in shown if it calls for one, else hidden.
    ///
    /// @param button The option's button.
    /// @return What to do next: send the answer, or, for an option that calls for a typed value, stay with the box
    /// to type in focused.
    static Step chooseButton(final Element button) {
        final Element page = page(button);
        if (page == null) {
            return Step.STAY;
        }
        final String value = button.getAttribute(AiElicitationCard.OPTION_ATTRIBUTE);
        setChosen(page, value);
        // A choice replaces the user's own answer, if they gave one.
        setOwnAnswer(page, "");
        final NodeList<Element> buttons = page.getElementsByTagName("button");
        for (int i = 0; i < buttons.getLength(); i++) {
            final Element each = buttons.getItem(i);
            if (hasClass(each, AiElicitationCard.OPTION_BUTTON_CLASS)) {
                setClass(each, AiElicitationCard.CHOSEN_CLASS, each.equals(button));
            }
        }
        final boolean reveals = button.hasAttribute(AiElicitationCard.REVEALS_ATTRIBUTE);
        showTyped(page, reveals, value);
        if (reveals) {
            focusTyped(page);
            return Step.STAY;
        }
        return Step.SUBMIT;
    }

    /// Whether a single question whose options are buttons may be sent with its box to type in's Send button (or
    /// Enter): an option chosen, and the box holding text if the option needs it. If not, the box is focused.
    ///
    /// @param within    An element of the question's page.
    /// @param questions The form's questions.
    /// @return True to send it.
    static boolean canSendChosen(final Element within, final List<AiFormPages.Question> questions) {
        final Element page = page(within);
        if (page == null || questions.size() != 1) {
            return false;
        }
        final Element typed = typedBox(page);
        final String text = typed != null
                ? TextAreaElement.as(typed).getValue()
                : "";
        if (AiFormPages.canSendChosen(questions.get(0), chosen(page), text)) {
            return true;
        }
        focusTyped(page);
        return false;
    }

    /// An option chosen: shown as chosen, with its choice's box to type a value in shown or hidden, and the page
    /// counted as answered.
    ///
    /// @param box       The option's box.
    /// @param byPointer True if it was clicked, false if chosen with the keyboard (e.g. Space or an arrow key).
    /// @param questions The form's questions.
    /// @return What to do next: move on after the first answer to a page, by a click, of a choice of one without
    /// a box to type in; send the answer if the form is a single question answered by a click; else nothing.
    static Step choose(final Element box, final boolean byPointer, final List<AiFormPages.Question> questions) {
        final Element page = page(box);
        final InputElement input = mark(box);
        if (page == null || input == null) {
            return Step.STAY;
        }
        final boolean multi = "checkbox".equals(input.getType());
        // A choice replaces the user's own answer, if they gave one.
        if (!multi) {
            setOwnAnswer(page, "");
        }
        final boolean reveals = syncPage(page);
        final boolean answeredBefore = hasClass(page, AiElicitationCard.ANSWERED_CLASS);
        page.addClassName(AiElicitationCard.ANSWERED_CLASS);
        final Element form = form(page);
        refreshTabs(form, questions);
        if (!AiFormPages.autoAdvance(answeredBefore, byPointer, multi, reveals)) {
            if (reveals && byPointer) {
                focusTyped(page);
            }
            return Step.STAY;
        }
        return isPaged(form)
                ? Step.NEXT
                : isQuestions(form)
                        ? Step.SUBMIT
                        : Step.STAY;
    }

    /// The user's own answer to a question, given with Enter or Send: held for sending, any option chosen cleared.
    ///
    /// @param within An element of the question's page.
    /// @param answer The answer.
    /// @return What to do next: move on, or send it if the form is a single question.
    static Step ownAnswer(final Element within, final String answer) {
        final Element page = page(within);
        if (page == null) {
            return Step.STAY;
        }
        setOwnAnswer(page, answer);
        final NodeList<Element> inputs = page.getElementsByTagName("input");
        for (int i = 0; i < inputs.getLength(); i++) {
            if (hasClass(inputs.getItem(i), AiElicitationCard.MARK_CLASS)) {
                InputElement.as(inputs.getItem(i)).setChecked(false);
            }
        }
        syncPage(page);
        page.addClassName(AiElicitationCard.ANSWERED_CLASS);
        return isPaged(form(page))
                ? Step.NEXT
                : Step.SUBMIT;
    }

    /// Shows a form's next page (the Review page after the last question), counting the page left as answered.
    ///
    /// @param within    An element of the page.
    /// @param questions The form's questions.
    static void next(final Element within, final List<AiFormPages.Question> questions) {
        final Element page = page(within);
        if (page == null) {
            return;
        }
        page.addClassName(AiElicitationCard.ANSWERED_CLASS);
        show(form(page), pageNumber(page) + 1, questions);
    }

    /// Shows a form's page before the one an element is on.
    ///
    /// @param within    An element of the page.
    /// @param questions The form's questions.
    static void back(final Element within, final List<AiFormPages.Question> questions) {
        final Element page = page(within);
        if (page != null && pageNumber(page) > 0) {
            show(form(page), pageNumber(page) - 1, questions);
        }
    }

    /// Shows a form's page, its tab marked as current and the rest as they stand, with the focus on its answer
    /// (or on the Review page, its Submit button).
    ///
    /// @param form      The form.
    /// @param number    The page's position, the Review page last.
    /// @param questions The form's questions.
    static void show(final Element form, final int number, final List<AiFormPages.Question> questions) {
        if (form == null) {
            return;
        }
        Element shown = null;
        for (final Element page : pages(form)) {
            if (pageNumber(page) == number) {
                page.removeClassName(AiElicitationCard.LATER_CLASS);
                shown = page;
            } else {
                page.addClassName(AiElicitationCard.LATER_CLASS);
            }
        }
        if (shown == null) {
            return;
        }
        if (hasClass(shown, AiElicitationCard.REVIEW_CLASS)) {
            form.addClassName(AiElicitationCard.REVIEWED_CLASS);
            refreshReview(form, shown, questions);
        }
        refreshTabs(form, questions);
        focusFirst(shown);
    }

    /// Brings an option's page up to date after a change the browser made itself (e.g. an arrow key moving a radio
    /// button): the chosen options, and its box to type in.
    ///
    /// @param within    An element of the page.
    /// @param questions The form's questions.
    static void changed(final Element within, final List<AiFormPages.Question> questions) {
        final Element page = page(within);
        // A single question's option buttons hold their choice themselves: its box to type in isn't a radio
        // button's to show or hide.
        if (page != null && !hasOptionButtons(form(page))) {
            syncPage(page);
            refreshTabs(form(page), questions);
        }
    }

    /// @param within An element of a form's page.
    /// @return What the page's box for the user's own answer holds, trimmed, or blank if it has none.
    static String unsentOwnAnswer(final Element within) {
        final Element page = page(within);
        final Element box = page != null
                ? ElementUtil.findChild(page, element -> hasClass(element, AiElicitationCard.CUSTOM_ANSWER_CLASS))
                : null;
        return box != null
                ? TextAreaElement.as(box).getValue().trim()
                : "";
    }

    /// @param within An element.
    /// @return The page's number, or -1 if the element isn't on a page.
    static int pageNumber(final Element within) {
        final Element page = page(within);
        try {
            return page != null
                    ? Integer.parseInt(page.getAttribute(AiElicitationCard.PAGE_ATTRIBUTE))
                    : -1;
        } catch (final NumberFormatException e) {
            return -1;
        }
    }

    // Each chosen option's box shown as chosen, and the page's box to type in, and its choice of what the typed value
    // is for, shown if a chosen option calls for it. Returns true if the box is shown.
    private static boolean syncPage(final Element page) {
        boolean reveals = false;
        String chosen = null;
        final NodeList<Element> labels = page.getElementsByTagName("label");
        for (int i = 0; i < labels.getLength(); i++) {
            final Element box = labels.getItem(i);
            final InputElement input = mark(box);
            if (input == null || !hasClass(box, AiElicitationCard.OPTION_CLASS)) {
                continue;
            }
            if (input.isChecked()) {
                box.addClassName(AiElicitationCard.CHOSEN_CLASS);
                reveals = reveals || input.hasAttribute(AiElicitationCard.REVEALS_ATTRIBUTE);
                chosen = input.getValue();
            } else {
                box.removeClassName(AiElicitationCard.CHOSEN_CLASS);
            }
        }
        showTyped(page, reveals, chosen);
        return reveals;
    }

    // The page's box to type in shown if the chosen option calls for it, and its choice of what the typed value is
    // for shown if the option is one it lists.
    private static void showTyped(final Element page, final boolean reveals, final String chosen) {
        final Element typed = ElementUtil.findChild(page, element ->
                hasClass(element, AiElicitationCard.TYPED_CLASS));
        if (typed != null) {
            setClass(typed, AiElicitationCard.TYPED_HIDDEN_CLASS, !reveals);
        }
        final Element target = ElementUtil.findChild(page, element ->
                hasClass(element, AiElicitationCard.TARGET_CLASS));
        if (target != null) {
            final List<String> revealedBy = Arrays.asList(target.getAttribute(
                    AiElicitationCard.REVEALED_BY_ATTRIBUTE).split("\n"));
            setClass(target, AiElicitationCard.TYPED_HIDDEN_CLASS, chosen == null || !revealedBy.contains(chosen));
        }
    }

    private static void refreshTabs(final Element form, final List<AiFormPages.Question> questions) {
        if (!isPaged(form)) {
            return;
        }
        final Map<String, List<String>> answers = AiElicitationCard.answers(form, new ArrayList<>());
        // A set still needing a value is marked on its tabs once Review has shown it.
        final List<String> unmet = hasClass(form, AiElicitationCard.REVIEWED_CLASS)
                ? AiFormPages.unmetSets(questions, answers)
                : List.of();
        int current = -1;
        for (final Element page : pages(form)) {
            if (!hasClass(page, AiElicitationCard.LATER_CLASS)) {
                current = pageNumber(page);
            }
        }
        final NodeList<Element> buttons = form.getElementsByTagName("button");
        for (int i = 0; i < buttons.getLength(); i++) {
            final Element tab = buttons.getItem(i);
            if (!hasClass(tab, AiElicitationCard.TAB_CLASS)) {
                continue;
            }
            final int number = Integer.parseInt(tab.getAttribute(AiElicitationCard.TAB_ATTRIBUTE));
            tab.setAttribute("aria-selected", String.valueOf(number == current));
            if (number >= questions.size()) {
                // The Review tab.
                setClass(tab, "ai-form-tab--current", number == current);
                continue;
            }
            final Element page = pageAt(form, number);
            final AiFormPages.TabState state = AiFormPages.tabState(number == current,
                    page != null && hasClass(page, AiElicitationCard.ANSWERED_CLASS),
                    AiFormPages.isProposed(questions.get(number), answers));
            for (final AiFormPages.TabState each : AiFormPages.TabState.values()) {
                setClass(tab, each.getClassName(), each == state);
            }
            final String set = questions.get(number).field().getAtLeastOne();
            setClass(tab, AiElicitationCard.TAB_WARNING_CLASS, set != null && unmet.contains(set));
            final Element mark = ElementUtil.findChild(tab, element ->
                    hasClass(element, AiElicitationCard.TAB_MARK_CLASS));
            if (mark != null) {
                mark.setInnerText(state.getMark());
            }
        }
    }

    // The Review page's lines as the answers now stand, and its Submit button enabled once the form may be sent.
    private static void refreshReview(final Element form,
                                      final Element review,
                                      final List<AiFormPages.Question> questions) {
        final Map<String, List<String>> answers = AiElicitationCard.answers(form, new ArrayList<>());
        final Element lines = ElementUtil.findChild(review, element ->
                hasClass(element, AiElicitationCard.REVIEW_LINES_CLASS));
        if (lines != null) {
            final HtmlBuilder hb = new HtmlBuilder();
            AiElicitationCard.appendReviewLines(hb, questions, answers);
            lines.setInnerSafeHtml(hb.toSafeHtml());
        }
        final boolean canSubmit = AiFormPages.canSubmit(questions, answers);
        final NodeList<Element> buttons = review.getElementsByTagName("button");
        for (int i = 0; i < buttons.getLength(); i++) {
            final Element button = buttons.getItem(i);
            if (hasClass(button, AiElicitationCard.SUBMIT_CLASS)) {
                button.setPropertyBoolean("disabled", !canSubmit);
                button.setTitle(canSubmit
                        ? "Send these answers"
                        : "Answer each question marked * first, and give each set that needs one a value");
            }
        }
    }

    private static void focusFirst(final Element page) {
        if (hasClass(page, AiElicitationCard.REVIEW_CLASS)) {
            final NodeList<Element> buttons = page.getElementsByTagName("button");
            for (int i = 0; i < buttons.getLength(); i++) {
                if (hasClass(buttons.getItem(i), AiElicitationCard.SUBMIT_CLASS)) {
                    buttons.getItem(i).focus();
                    return;
                }
            }
            return;
        }
        // The chosen option, else the first, else the first box to type in.
        Element first = null;
        final NodeList<Element> inputs = page.getElementsByTagName("input");
        for (int i = 0; i < inputs.getLength(); i++) {
            final Element input = inputs.getItem(i);
            if (hasClass(input, AiElicitationCard.MARK_CLASS)) {
                if (InputElement.as(input).isChecked()) {
                    input.focus();
                    return;
                }
                first = first != null
                        ? first
                        : input;
            }
        }
        if (first == null) {
            first = ElementUtil.findChild(page, element ->
                    ("textarea".equalsIgnoreCase(element.getTagName())
                     || "select".equalsIgnoreCase(element.getTagName())
                     || ("input".equalsIgnoreCase(element.getTagName())
                         && !"hidden".equals(element.getAttribute("type"))))
                    && !isInHiddenTyped(element));
        }
        if (first != null) {
            first.focus();
        }
    }

    private static void focusTyped(final Element page) {
        final Element box = typedBox(page);
        if (box != null) {
            box.focus();
        }
    }

    // The page's box to type a value in, or null if it has none.
    private static Element typedBox(final Element page) {
        final Element typed = ElementUtil.findChild(page, element ->
                hasClass(element, AiElicitationCard.TYPED_CLASS));
        return typed != null
                ? ElementUtil.findChild(typed, element -> "textarea".equalsIgnoreCase(element.getTagName()))
                : null;
    }

    // The option chosen with a button, or blank.
    private static String chosen(final Element page) {
        final NodeList<Element> inputs = page.getElementsByTagName("input");
        for (int i = 0; i < inputs.getLength(); i++) {
            final Element input = inputs.getItem(i);
            if (AiElicitationCard.CHOSEN.equals(input.getAttribute(AiElicitationCard.KIND_ATTRIBUTE))) {
                return InputElement.as(input).getValue();
            }
        }
        return "";
    }

    private static void setChosen(final Element page, final String value) {
        final NodeList<Element> inputs = page.getElementsByTagName("input");
        for (int i = 0; i < inputs.getLength(); i++) {
            final Element input = inputs.getItem(i);
            if (AiElicitationCard.CHOSEN.equals(input.getAttribute(AiElicitationCard.KIND_ATTRIBUTE))) {
                InputElement.as(input).setValue(value);
            }
        }
    }

    private static boolean isInHiddenTyped(final Element element) {
        return ElementUtil.findParent(element, parent ->
                hasClass(parent, AiElicitationCard.TYPED_HIDDEN_CLASS), 3) != null;
    }

    private static void setOwnAnswer(final Element page, final String answer) {
        final NodeList<Element> inputs = page.getElementsByTagName("input");
        for (int i = 0; i < inputs.getLength(); i++) {
            final Element input = inputs.getItem(i);
            if (AiElicitationCard.OWN.equals(input.getAttribute(AiElicitationCard.KIND_ATTRIBUTE))) {
                InputElement.as(input).setValue(answer);
            }
        }
    }

    /// @param box An option's box.
    /// @return Its radio button or tick box, or null if it has none.
    static InputElement mark(final Element box) {
        final Element input = ElementUtil.findChild(box, element ->
                hasClass(element, AiElicitationCard.MARK_CLASS));
        return input != null
                ? InputElement.as(input)
                : null;
    }

    private static List<Element> pages(final Element form) {
        final List<Element> pages = new ArrayList<>();
        for (Element child = form.getFirstChildElement(); child != null; child = child.getNextSiblingElement()) {
            if (child.hasAttribute(AiElicitationCard.PAGE_ATTRIBUTE)) {
                pages.add(child);
            }
        }
        return pages;
    }

    private static Element pageAt(final Element form, final int number) {
        for (final Element page : pages(form)) {
            if (String.valueOf(number).equals(page.getAttribute(AiElicitationCard.PAGE_ATTRIBUTE))) {
                return page;
            }
        }
        return null;
    }

    private static void setClass(final Element element, final String className, final boolean on) {
        if (on) {
            element.addClassName(className);
        } else {
            element.removeClassName(className);
        }
    }

    // Read from the class attribute: an SVG element's className isn't a string in the browser.
    private static boolean hasClass(final Element element, final String className) {
        final String classes = ElementUtil.getClassName(element);
        return classes != null && (" " + classes + " ").contains(" " + className + " ");
    }


    // --------------------------------------------------------------------------------


    /// What to do after an answer.
    enum Step {
        /// Stay on the page.
        STAY,
        /// Show the next page.
        NEXT,
        /// Send the form's answers.
        SUBMIT
    }
}
