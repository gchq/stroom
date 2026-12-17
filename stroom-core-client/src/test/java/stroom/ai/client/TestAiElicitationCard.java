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

import stroom.widget.util.client.HtmlBuilder;
import stroom.widget.util.client.HtmlBuilder.Attribute;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestAiElicitationCard {

    private static final AiElicitationForm.Field NAME = TestAiFormPages.choice("a1", "System/Name", true,
            "acme-fw",
            AiElicitationForm.choice("acme-fw", "Acme Firewall", "Seen in 412 records", "records", "AcmeFW"),
            AiElicitationForm.choice("acme", "Acme", null, "header", null),
            AiElicitationForm.choice("other", "Type my own", null, null, null));
    private static final AiElicitationForm.Field NAME_TYPED = TestAiFormPages.typed("a1_typed", "Your own name",
            "a1", "other");
    private static final AiElicitationForm.Field ENVIRONMENT = TestAiFormPages.choice("a2", "Environment", false,
            null,
            AiElicitationForm.choice("prod", "Production", null, null, null),
            AiElicitationForm.choice("test", "Test", null, null, null));
    private static final AiElicitationForm.Field HOST = new AiElicitationForm.Field("d1", "Device/HostName", null,
            "string", null, true, false, List.of(AiElicitationForm.choice("host", "Record field host", null,
                    "records", null), AiElicitationForm.choice("leave-out", "Leave this out", null, null, null)),
            List.of("leave-out"), false, null, "Device", "leave-out");
    private static final AiElicitationForm.Field IP = new AiElicitationForm.Field("d2", "Device/IPAddress", null,
            "string", null, true, false, List.of(AiElicitationForm.choice("ip", "Record field ip", null,
                    "records", null), AiElicitationForm.choice("leave-out", "Leave this out", null, null, null)),
            List.of("leave-out"), false, null, "Device", "leave-out");

    @Test
    void aWaitingFormsCardIsHeadedByItsOwnTitleElseByWhoNeedsTheUsersInput() {
        // Chat 232: every card read "Stroom AI needs your input"; Stroom AI's own forms name themselves.
        assertThat(AiElicitationCard.heading("Promote the build", "Stroom AI")).isEqualTo("Promote the build");
        assertThat(AiElicitationCard.heading(" Index template ", "Stroom AI")).isEqualTo("Index template");
        // Another server's form has no title of its own.
        assertThat(AiElicitationCard.heading(null, "github")).isEqualTo("github needs your input");
        assertThat(AiElicitationCard.heading(" ", "github")).isEqualTo("github needs your input");
    }

    @Test
    void theTitleIsTheQuestionsFirstLine() {
        assertThat(AiElicitationCard.firstLine("""
                **Records to translate as Unknown events**

                An Unknown event says what happened isn't known.""", "A form"))
                .isEqualTo("Records to translate as Unknown events");
        assertThat(AiElicitationCard.firstLine("\n## Create the feed?\nIt will receive data.", "A form"))
                .isEqualTo("Create the feed?");
        assertThat(AiElicitationCard.firstLine("Which pipeline name?", "A form")).isEqualTo("Which pipeline name?");
        // A link's text alone, as the title is plain text.
        assertThat(AiElicitationCard.firstLine("Reprocess with '[Twitter-Events-V1.1](?action=open-doc&docType="
                                               + "Pipeline&docUuid=p)'\n- streams: 1", "A form"))
                .isEqualTo("Reprocess with 'Twitter-Events-V1.1'");
    }

    @Test
    void aFieldThatAsksWhatTheCardsTitleAsksIsNotRepeated() {
        final String title = AiElicitationCard.firstLine("""
                **How should the new index's fields be named?**

                Choose a convention.""", "A form");
        assertThat(AiElicitationCard.isCardTitle("How should the new index's fields be named?", title)).isTrue();
        assertThat(AiElicitationCard.isCardTitle("**How should the new index's fields be named?** ", title))
                .isTrue();
        assertThat(AiElicitationCard.isCardTitle("Which cluster?", title)).isFalse();
        assertThat(AiElicitationCard.isCardTitle("Which cluster?", null)).isFalse();
        assertThat(AiElicitationCard.isCardTitle(null, title)).isFalse();
    }

    @Test
    void theMessageKeepsItsLineBreaksAsMarkdown() {
        assertThat(AiElicitationCard.messageMarkdown("Line one\nLine two")).isEqualTo("Line one  \nLine two");
        assertThat(AiElicitationCard.messageMarkdown("Line one\r\nLine two")).isEqualTo("Line one  \nLine two");
        assertThat(AiElicitationCard.messageMarkdown(null)).isEmpty();
        assertThat(AiElicitationCard.messageMarkdown("")).isEmpty();
    }

    @Test
    void theMessagesListsCodeAndTablesAreLeftAsTheyAre() {
        // As the Stroom MCP server writes a confirmation: a summary, then its details as a list.
        final String confirmation = """
                Use Elasticsearch index template 'ecs-acme-v2'

                - index template: ecs-acme-v2
                - applies to: ecs-acme-* (priority 200)
                1. first
                2) second
                * starred
                + plus""";
        assertThat(AiElicitationCard.messageMarkdown(confirmation)).isEqualTo(confirmation);

        final String code = """
                The template:
                ```json
                {
                  "index_patterns": ["ecs-acme-*"]
                }
                ```
                ~~~
                a
                b
                ~~~
                | a | b |
                | --- | --- |
                | 1 | 2 |
                > quoted
                # Heading
                Title
                ---""";
        assertThat(AiElicitationCard.messageMarkdown(code)).isEqualTo(code);
    }

    @Test
    void aParagraphInsideAListKeepsItsBreaks() {
        assertThat(AiElicitationCard.messageMarkdown("- notes: one\n  two\n- next"))
                .isEqualTo("- notes: one  \n  two\n- next");
        // Text straight after code keeps its break.
        assertThat(AiElicitationCard.messageMarkdown("```\nx\n```\nAfter\nmore"))
                .isEqualTo("```\nx\n```\nAfter  \nmore");
    }

    @Test
    void withoutAQuestionTheFallbackIsUsed() {
        assertThat(AiElicitationCard.firstLine(null, "A form from fastmcp")).isEqualTo("A form from fastmcp");
        assertThat(AiElicitationCard.firstLine(" \n** **\n", "A form from fastmcp")).isEqualTo("A form from fastmcp");
    }

    @Test
    void aFormWhoseEveryFieldSuggestsItsAnswersIsAskedAsQuestions() {
        // Seen: classify_kinds' accept-or-amend question shown as a bare text box, with no button to accept.
        final AiElicitationForm.Field suggested = AiElicitationForm.Field.text("answer", "Accept all 3, or type your "
                                                                                         + "amendments", null, true);
        final AiElicitationForm.Field plain = AiElicitationForm.Field.text("text", "Notes", null, false);
        assertThat(AiElicitationCard.asQuestions(List.of(suggested))).isTrue();
        assertThat(AiElicitationCard.asQuestions(List.of(suggested, suggested))).isTrue();
        // A form with a plain field is a form of fields, as before; and no fields, no questions.
        assertThat(AiElicitationCard.asQuestions(List.of(suggested, plain))).isFalse();
        assertThat(AiElicitationCard.asQuestions(List.of(plain))).isFalse();
        assertThat(AiElicitationCard.asQuestions(List.of())).isFalse();
    }

    @Test
    void theRecommendedOptionsComeFirst() {
        final List<String> values = List.of("3.x", "4.0.2", "4.1.0", "5.0");

        assertThat(AiElicitationCard.recommendedFirst(values, List.of("4.1.0"))).containsExactly(2, 0, 1, 3);
        // Several, as for a choice of several: in the order given.
        assertThat(AiElicitationCard.recommendedFirst(values, List.of("5.0", "4.0.2"))).containsExactly(1, 3, 0, 2);
        // None recommended, or one that isn't an option: as given.
        assertThat(AiElicitationCard.recommendedFirst(values, List.of())).containsExactly(0, 1, 2, 3);
        assertThat(AiElicitationCard.recommendedFirst(values, List.of("6"))).containsExactly(0, 1, 2, 3);
    }

    @Test
    void aBoxForFreeTextGrowsWithItsLinesAndAFormattedOneStaysOneLine() {
        // Asked for by the user: a free-text answer may run to several lines (Shift+Enter), starting one line high.
        final HtmlBuilder fields = new HtmlBuilder();
        AiElicitationCard.appendFields(fields, List.of(
                AiElicitationForm.Field.text("text", "Corrections, if any", null, false),
                AiElicitationForm.Field.text("when", "When", "date", false)), "7");
        final String html = fields.toSafeHtml().asString();
        assertThat(html).contains("<textarea class=\"allow-focus ai-elicitation-input ai-textarea-grow\" rows=\"1\"")
                .contains("<input class=\"allow-focus ai-elicitation-input\" type=\"text\"");

        final HtmlBuilder questions = new HtmlBuilder();
        AiElicitationCard.appendPages(questions, List.of(AiElicitationForm.Field.text("q1", "Which zone?", null,
                true)), "7", true, null, null);
        assertThat(questions.toSafeHtml().asString())
                .contains("ai-question-custom ai-textarea-grow\" rows=\"1\" placeholder=\"Type your answer\"");
    }

    @Test
    void eachTextBoxShowsTheServersPlaceholderElseItsOwn() {
        // Decided by the user 2026-12-18: a placeholder on every text box, an example then what it is for.
        final HtmlBuilder fields = new HtmlBuilder();
        AiElicitationCard.appendFields(fields, List.of(
                AiElicitationForm.Field.text("text", "Corrections", null, false)
                        .withPlaceholder("Rename Send-Send to Send-Mail (your changes)"),
                AiElicitationForm.Field.text("when", "When", "date", false)), "7");
        assertThat(fields.toSafeHtml().asString())
                .contains("placeholder=\"Rename Send-Send to Send-Mail (your changes)\"")
                .contains("placeholder=\"YYYY-MM-DD\"");

        // A choice's typed box.
        assertThat(pages(List.of(NAME, NAME_TYPED.withPlaceholder("Acme Firewall (the system name)"), ENVIRONMENT)))
                .contains("rows=\"1\" placeholder=\"Acme Firewall (the system name)\" aria-label=\"Your own name\"");

        // A question's own answer.
        final HtmlBuilder questions = new HtmlBuilder();
        AiElicitationCard.appendPages(questions, List.of(AiElicitationForm.Field.text("q1", "Which zone?", null,
                true).withPlaceholder("Australia/Sydney (the zone)")), "7", true, null, null);
        assertThat(questions.toSafeHtml().asString()).contains("placeholder=\"Australia/Sydney (the zone)\"")
                .doesNotContain("Type your answer");
    }

    @Test
    void aPagedFormHasATabForEachQuestionAndReview() {
        final String html = pages(List.of(NAME, NAME_TYPED, ENVIRONMENT));

        // One tab per question (the typed box is on its choice's page), then Review; the first is current, the
        // proposal's untouched tabs are muted ticks.
        assertThat(count(html, "role=\"tab\"")).isEqualTo(3);
        assertThat(html).contains("ai-form-tab ai-form-tab--current\" role=\"tab\" aria-selected=\"true\" "
                                  + "title=\"System/Name\" data-form-tab=\"0\"")
                .contains("ai-form-tab--not-visited\" role=\"tab\" aria-selected=\"false\" "
                          + "title=\"Environment\" data-form-tab=\"1\"")
                .contains("title=\"Review\" data-form-tab=\"2\"")
                .contains("<span class=\"ai-form-tab-title\">System/Name</span>");
        // Pages: the first shown, the rest and Review later; Back and Next/Review on each; Submit on Review.
        assertThat(html).contains("class=\"ai-question\" data-form-page=\"0\"")
                .contains("class=\"ai-question ai-question--later\" data-form-page=\"1\"")
                .contains("class=\"ai-question ai-form-review ai-question--later\" data-form-page=\"2\"")
                .contains("<span>Next</span>")
                .contains("SUBMIT");
        // The Review page's lines, from the proposal.
        assertThat(html).contains("<span class=\"ai-form-review-title\">System/Name</span>"
                                  + "<span class=\"ai-form-review-value\">"
                                  + "<span class=\"ai-form-review-answer\">Acme Firewall</span></span>");
    }

    @Test
    void backAndNextCarryArrows() {
        final String html = pages(List.of(NAME, NAME_TYPED, ENVIRONMENT));

        // Decided by the user (2026-12-15, chat 222): a left arrow before Back's text, a right arrow at Next's end.
        assertThat(html).contains("<button class=\"allow-focus ai-form-nav-button ai-form-nav-button--back\" "
                                  + "data-question-back=\"true\"><span class=\"svg-image svg-image__arrow-left "
                                  + "ai-form-nav-icon\" aria-hidden=\"true\"><svg")
                .contains("</svg> \n</span><span>Back</span></button>")
                .contains("<button class=\"allow-focus ai-form-nav-button ai-form-nav-button--next\" "
                          + "data-form-next=\"true\"><span>Next</span><span class=\"svg-image "
                          + "svg-image__arrow-right ai-form-nav-icon\" aria-hidden=\"true\"><svg");
        // Each page's Next, and Back on each page after the first and on Review.
        assertThat(count(html, "svg-image__arrow-right")).isEqualTo(2);
        assertThat(count(html, "svg-image__arrow-left")).isEqualTo(2);
    }

    @Test
    void submitIsANavButtonWithATickBeforeItsText() {
        final HtmlBuilder nav = new HtmlBuilder();
        AiElicitationCard.appendSubmitButton(nav, List.of(new Attribute("data-elicitation", "7"),
                new Attribute("disabled", "disabled")));
        final String html = nav.toSafeHtml().asString();

        // Decided by the user (2026-12-16): styled as Back and Next, not as the approval buttons, with a tick at
        // its left.
        assertThat(html).startsWith("<button class=\"allow-focus ai-form-nav-button ai-form-nav-button--next "
                                    + AiElicitationCard.SUBMIT_CLASS + "\" data-elicitation=\"7\" "
                                    + "disabled=\"disabled\"><span class=\"svg-image svg-image__ok "
                                    + "ai-form-nav-icon\" aria-hidden=\"true\"><svg")
                .endsWith("<span>Submit</span></button>")
                .doesNotContain("ai-approval-button");
    }

    @Test
    void declineIsANavButtonWithACrossBeforeItsText() {
        final HtmlBuilder footer = new HtmlBuilder();
        AiElicitationCard.appendDeclineButton(footer, "Skip these questions",
                List.of(new Attribute("data-elicitation", "7")));
        final String html = footer.toSafeHtml().asString();

        // Decided by the user (2026-12-16): Decline (and Skip these questions) styled as Back and Next, with a
        // cross at its left.
        assertThat(html).startsWith("<button class=\"allow-focus ai-form-nav-button ai-form-nav-button--decline\" "
                                    + "data-elicitation=\"7\"><span class=\"svg-image svg-image__cancel "
                                    + "ai-form-nav-icon\" aria-hidden=\"true\"><svg")
                .endsWith("<span>Skip these questions</span></button>")
                .doesNotContain("ai-approval-button");
    }

    @Test
    void theLastQuestionsPageSaysNextToo() {
        final String html = pages(List.of(NAME, NAME_TYPED, ENVIRONMENT));

        // Seen in chat 222: the last page's button said Review; it still shows the Review page, whose tab keeps
        // its name.
        assertThat(html).doesNotContain("<span>Review</span>")
                .doesNotContain(">Review</button>")
                .contains("<span class=\"ai-form-tab-title\">Review</span>");
        final int lastPage = html.indexOf("data-form-page=\"1\"");
        final int reviewPage = html.indexOf("data-form-page=\"2\"");
        assertThat(html.substring(lastPage, reviewPage)).contains("data-form-next=\"true\"><span>Next</span>");
    }

    @Test
    void optionsAreThemedRadioButtonsSendingTheirConst() {
        final String html = pages(List.of(NAME, NAME_TYPED, ENVIRONMENT));

        // Sent as today: the field's name and the option's const.
        assertThat(html).contains("<input class=\"allow-focus ai-form-mark\" type=\"radio\" value=\"acme-fw\" "
                                  + "data-form-field=\"a1\" data-form-kind=\"choice\" "
                                  + "data-question-option=\"acme-fw\" name=\"ai-form-7-a1\" checked=\"checked\">")
                .contains("value=\"other\" data-form-field=\"a1\" data-form-kind=\"choice\" "
                          + "data-question-option=\"other\" name=\"ai-form-7-a1\" data-reveals-typed=\"true\">");
        // The proposal is chosen and recommended, with its chip, source and description.
        assertThat(html).contains("ai-question-option ai-form-option ai-question-option--recommended "
                                  + "ai-question-option--chosen")
                .contains("<span class=\"ai-form-chip\">AcmeFW</span><span class=\"ai-form-source\">Records"
                          + "</span>")
                .contains("<span class=\"ai-question-option-description\">Seen in 412 records</span>")
                .contains(">Recommended</span>")
                .doesNotContain("<select");
        // The typed box, sent as a1_typed, is hidden as the proposal doesn't call for it.
        assertThat(html).contains("<div class=\"ai-form-typed ai-form-typed--hidden\">")
                .contains("data-form-field=\"a1_typed\" data-form-kind=\"text\"");
    }

    @Test
    void theTypedBoxShowsWhenTheProposalCallsForIt() {
        final AiElicitationForm.Field proposingOwn = TestAiFormPages.choice("a1", "System/Name", true, "other",
                AiElicitationForm.choice("acme", null, null, null, null),
                AiElicitationForm.choice("other", "Type my own", null, null, null));

        assertThat(pages(List.of(proposingOwn, NAME_TYPED))).contains("<div class=\"ai-form-typed\">");
    }

    @Test
    void aBoxThatMayBeRequiredCarriesItsHiddenRequiredMessage() {
        // Decided by the user 2026-12-16: a required box left empty turns red with "Required" under it, described by
        // it (aria-describedby), the message hidden until then.
        final String html = pages(List.of(NAME, NAME_TYPED, ENVIRONMENT));
        final String id = AiFormPages.requiredMessageId("7", "a1_typed");

        assertThat(id).isEqualTo("ai-form-7-a1_typed-required");
        assertThat(html).contains("data-form-field=\"a1_typed\" data-form-kind=\"text\" "
                                  + AiElicitationCard.REQUIRED_MESSAGE_ATTRIBUTE + "=\"" + id + "\"")
                .contains("<div class=\"" + AiElicitationCard.REQUIRED_MESSAGE_CLASS + " "
                          + AiElicitationCard.REQUIRED_HIDDEN_CLASS + "\" id=\"" + id + "\">"
                          + AiFormPages.REQUIRED + "</div>");
        // A required text field too, an optional one not.
        final HtmlBuilder fields = new HtmlBuilder();
        AiElicitationCard.appendFields(fields, List.of(AiElicitationForm.Field.text("t1", "Name", null, false),
                new AiElicitationForm.Field("t2", "Comment", null, "string", null, false, false, List.of(),
                        List.of(), false, null)), "8");
        assertThat(fields.toSafeHtml().asString())
                .contains("id=\"" + AiFormPages.requiredMessageId("8", "t1") + "\"")
                .doesNotContain(AiFormPages.requiredMessageId("8", "t2"));
    }

    @Test
    void submitIsNeverGreyedOut() {
        // Decided by the user 2026-12-16: Submit stays clickable, the empty required box marked when clicked.
        final HtmlBuilder nav = new HtmlBuilder();
        AiElicitationCard.appendSubmitButton(nav, AiElicitationCard.submitAttributes("7"));

        assertThat(nav.toSafeHtml().asString()).contains("data-elicitation-id=\"7\"",
                "data-elicitation-action=\"ACCEPT\"", "title=\"Send these answers\"").doesNotContain("disabled");
    }

    @Test
    void aLongListIsADropDownList() {
        final AiElicitationForm.Choice[] choices = new AiElicitationForm.Choice[9];
        for (int i = 0; i < choices.length; i++) {
            choices[i] = AiElicitationForm.choice("v" + i, null, null, null, null);
        }
        final String html = pages(List.of(TestAiFormPages.choice("long", "Long", true, null, choices),
                ENVIRONMENT));

        assertThat(html).contains("<select class=\"allow-focus ai-elicitation-input\" data-form-field=\"long\" "
                                  + "data-form-kind=\"choice\">");
    }

    @Test
    void aSingleQuestionHasNoTabsNorReview() {
        final String html = pages(List.of(NAME, NAME_TYPED));

        assertThat(html).doesNotContain("role=\"tab\"")
                .doesNotContain("ai-form-review")
                .doesNotContain("data-form-next")
                .doesNotContain("SUBMIT")
                .contains("class=\"ai-form ai-form--buttons\" data-form-questions=\"false\"");
    }

    @Test
    void aSingleChoiceOfOneIsButtonsWithNoRadioNorSubmit() {
        // Seen in chat 222: the server's "Does the field 'event' only wrap the source's own fields?" (one required
        // choice of two) showed radio buttons, Submit and Decline; decided by the user (2026-12-15): two buttons.
        final AiElicitationForm.Field wraps = TestAiFormPages.choice("choice",
                "Does the field 'event' only wrap the source's own fields?", true, null,
                AiElicitationForm.choice("Yes, it only wraps them", null, null, null, null),
                AiElicitationForm.choice("No, it has fields of its own", null, null, null, null));
        final String html = pages(List.of(wraps));

        assertThat(html).contains("class=\"ai-form ai-form--buttons\"")
                .contains("<button class=\"allow-focus ai-question-option ai-form-option-button\" type=\"button\" "
                          + "data-question-option=\"Yes, it only wraps them\"><span class=\"ai-question-option-text"
                          + "\"><span class=\"ai-form-option-line\"><span class=\"ai-question-option-label\">Yes, "
                          + "it only wraps them</span></span></span></button>")
                .contains("data-question-option=\"No, it has fields of its own\"")
                .contains("<input type=\"hidden\" value=\"\" data-form-field=\"choice\" "
                          + "data-form-kind=\"chosen\">")
                .doesNotContain("type=\"radio\"")
                .doesNotContain("ai-form-mark")
                .doesNotContain("SUBMIT")
                .doesNotContain("data-form-typed-send");
    }

    @Test
    void anOptionButtonKeepsItsChipSourceDescriptionAndRecommended() {
        final String html = pages(List.of(NAME, NAME_TYPED));

        assertThat(html).contains("<button class=\"allow-focus ai-question-option ai-form-option-button "
                                  + "ai-question-option--recommended\" type=\"button\" "
                                  + "data-question-option=\"acme-fw\">")
                .contains("<span class=\"ai-form-chip\">AcmeFW</span><span class=\"ai-form-source\">Records"
                          + "</span>")
                .contains("<span class=\"ai-question-option-description\">Seen in 412 records</span>")
                .contains(">Recommended</span></button>")
                .doesNotContain("type=\"radio\"");
    }

    @Test
    void anOptionButtonThatCallsForATypedValueShowsItsBoxWithSend() {
        final String html = pages(List.of(NAME, NAME_TYPED));

        // The option shows the box rather than sending at once; the box has its own Send.
        assertThat(html).contains("data-question-option=\"other\" data-reveals-typed=\"true\">")
                .doesNotContain("data-question-option=\"acme\" data-reveals-typed")
                .contains("<div class=\"ai-form-typed ai-form-typed--hidden\">")
                .contains("data-form-field=\"a1_typed\" data-form-kind=\"text\" "
                          + AiElicitationCard.REQUIRED_MESSAGE_ATTRIBUTE + "=\"ai-form-7-a1_typed-required\">"
                          + "</textarea><div class=\"" + AiElicitationCard.REQUIRED_MESSAGE_CLASS + " "
                          + AiElicitationCard.REQUIRED_HIDDEN_CLASS + "\" id=\"ai-form-7-a1_typed-required\">"
                          + AiFormPages.REQUIRED + "</div><div class=\"" + AiElicitationCard.NAV_CLASS
                          + "\"><button class=\"allow-focus ai-form-nav-button ai-form-nav-button--next\" "
                          + "title=\"Send this answer (Enter)\" "
                          + AiElicitationCard.TYPED_SEND_ATTRIBUTE + "=\"true\"><span>Send</span><span "
                          + "class=\"svg-image svg-image__arrow-right ai-form-nav-icon\" aria-hidden=\"true\"><svg")
                .contains("</svg> \n</span></button></div></div>")
                // Decided by the user (2026-12-16, chat 230): on a row of its own as Back and Next are, styled as Next,
                // not at the far right; no Next of its own, so the presenter takes it as a Send.
                .doesNotContain("ai-form-typed-actions", "ai-question-send", AiElicitationCard.NEXT_ATTRIBUTE);

        // Proposed by the server: chosen, with its box shown, ready to send.
        final AiElicitationForm.Field proposingOwn = TestAiFormPages.choice("a1", "System/Name", true, "other",
                AiElicitationForm.choice("acme", null, null, null, null),
                AiElicitationForm.choice("other", "Type my own", null, null, null));
        assertThat(pages(List.of(proposingOwn, NAME_TYPED)))
                .contains("ai-question-option--recommended ai-question-option--chosen\" type=\"button\" "
                          + "data-question-option=\"other\"")
                .contains("<input type=\"hidden\" value=\"other\" data-form-field=\"a1\" "
                          + "data-form-kind=\"chosen\">")
                .contains("<div class=\"ai-form-typed\">");
    }

    @Test
    void theAgentsSingleQuestionIsButtonsWithItsOwnAnswerBox() {
        final AiElicitationForm.Field zone = new AiElicitationForm.Field("q1", "Which zone?", null, "string",
                null, true, false, List.of(AiElicitationForm.choice("UTC", null, "Logs say Z", null, null),
                AiElicitationForm.choice("Local", null, null, null, null)), List.of("UTC"), true, null);
        final HtmlBuilder hb = new HtmlBuilder();
        AiElicitationCard.appendPages(hb, List.of(zone), "9", true, null, null);

        assertThat(hb.toSafeHtml().asString()).contains("class=\"ai-form ai-form--buttons\" "
                                                        + "data-form-questions=\"true\"")
                .contains("data-question-option=\"UTC\"")
                .contains("placeholder=\"Or type your own answer\"")
                .contains("data-form-kind=\"own\"")
                .doesNotContain("type=\"radio\"");
    }

    @Test
    void otherSingleQuestionsAreAsBefore() {
        // A choice of several keeps its tick boxes, a long list its drop-down list, a box for text its box.
        final AiElicitationForm.Field several = new AiElicitationForm.Field("s", "Fields", null, "array", null,
                false, true, List.of(AiElicitationForm.choice("x", "Ex", null, null, null)), List.of("x"), false,
                null);
        assertThat(pages(List.of(several))).contains("type=\"checkbox\"")
                .doesNotContain("ai-form--buttons")
                .doesNotContain("ai-form-option-button");
        final AiElicitationForm.Choice[] choices = new AiElicitationForm.Choice[9];
        for (int i = 0; i < choices.length; i++) {
            choices[i] = AiElicitationForm.choice("v" + i, null, null, null, null);
        }
        assertThat(pages(List.of(TestAiFormPages.choice("long", "Long", true, null, choices))))
                .contains("<select")
                .doesNotContain("ai-form--buttons");
        assertThat(pages(List.of(AiElicitationForm.Field.text("t", "Notes", null, false))))
                .contains("<textarea")
                .doesNotContain("ai-form--buttons");
    }

    @Test
    void aPagedFormKeepsItsRadioButtons() {
        final String html = pages(List.of(NAME, NAME_TYPED, ENVIRONMENT));

        assertThat(html).contains("type=\"radio\"")
                .doesNotContain("ai-form--buttons")
                .doesNotContain("ai-form-option-button")
                .doesNotContain("data-form-typed-send")
                .doesNotContain("data-form-kind=\"chosen\"");
    }

    @Test
    void aSeveralChoiceHasThemedTickBoxes() {
        final AiElicitationForm.Field several = new AiElicitationForm.Field("s", "Fields", null, "array", null,
                false, true, List.of(AiElicitationForm.choice("x", "Ex", null, null, null)), List.of("x"), false,
                null);

        assertThat(pages(List.of(several, ENVIRONMENT)))
                .contains("<input class=\"allow-focus ai-form-mark\" type=\"checkbox\" value=\"x\" "
                          + "data-form-field=\"s\" data-form-kind=\"several\" data-question-option=\"x\" "
                          + "checked=\"checked\">")
                .contains("role=\"group\"");
    }

    @Test
    void aPageWithADescriptionAsksItUnderItsTitle() {
        final AiElicitationForm.Field described = new AiElicitationForm.Field("a2", "Environment",
                "Which environment do these records come from? It sets the feed's name.", "string", null, false,
                false, ENVIRONMENT.getChoices(), List.of(), false, null);
        final String html = pages(List.of(NAME, described));

        // The title is the heading (and the tab's and Review line's label); the description asks the question.
        assertThat(html).contains("<div class=\"ai-form-page-title\">Environment</div>"
                                  + "<div class=\"ai-question-text ai-form-page-question\">Which environment do "
                                  + "these records come from? It sets the feed&#39;s name.</div>")
                .contains("<span class=\"ai-form-tab-title\">Environment</span>")
                .contains("<span class=\"ai-form-review-title\">Environment</span>");
        // Without a description, the title is the question, as before.
        assertThat(html).contains("<div class=\"ai-question-text\">System/Name *</div>");
    }

    @Test
    void aHeadingThatRepeatsTheMessageIsLeftOut() {
        // Seen in chat 222: the server's question as its message, then again as its field's title with " *".
        final String question = "Some times have no time zone or offset. Which zone does the source write them in?";
        final AiElicitationForm.Field zone = TestAiFormPages.choice("choice", question, true, null,
                AiElicitationForm.choice("UTC", null, null, null, null),
                AiElicitationForm.choice("Europe/London", null, null, null, null));

        assertThat(onePage(List.of(zone), question)).doesNotContain(">" + question)
                .doesNotContain("ai-question-text")
                .contains("data-question-option=\"UTC\"");
        // Markdown marks, spaces, a trailing '?' and a title cut short don't make it different.
        assertThat(AiElicitationCard.saysTheSame(question, "**" + question + "**\n\nMore detail.")).isTrue();
        assertThat(AiElicitationCard.saysTheSame("Which  zone *", "Which zone?")).isTrue();
        assertThat(AiElicitationCard.saysTheSame("Some times have no time zone…", question)).isTrue();
        // With a description, the description still asks the question.
        final AiElicitationForm.Field described = new AiElicitationForm.Field("choice", question, "Pick the zone.",
                "string", null, true, false, zone.getChoices(), List.of(), false, null);
        assertThat(onePage(List.of(described), question))
                .doesNotContain("ai-form-page-title")
                .contains("<div class=\"ai-question-text ai-form-page-question\">Pick the zone.</div>");
    }

    @Test
    void aHeadingThatAsksSomethingElseIsKept() {
        final AiElicitationForm.Field zone = TestAiFormPages.choice("choice", "Which zone?", true, null,
                AiElicitationForm.choice("UTC", null, null, null, null));

        assertThat(onePage(List.of(zone), "Some times have no time zone or offset."))
                .contains("<div class=\"ai-question-text\">Which zone? *</div>");
        assertThat(onePage(List.of(zone), null)).contains("<div class=\"ai-question-text\">Which zone? *</div>");
        assertThat(AiElicitationCard.saysTheSame("Which zone?", "Which zone is it?")).isFalse();
        assertThat(AiElicitationCard.saysTheSame("Which…", "Where is it?")).isFalse();
        assertThat(AiElicitationCard.saysTheSame("Which zone?", null)).isFalse();
        assertThat(AiElicitationCard.saysTheSame(null, "Which zone?")).isFalse();
        // A paged form's pages keep their headings: each is its page's question.
        final HtmlBuilder hb = new HtmlBuilder();
        AiElicitationCard.appendPages(hb, List.of(zone, ENVIRONMENT), "7", false, "Which zone?",
                nav -> nav.span("SUBMIT"));
        assertThat(hb.toSafeHtml().asString()).contains("<div class=\"ai-question-text\">Which zone? *</div>");
    }

    @Test
    void theAgentsQuestionsArePagedWithTheirOwnAnswerBox() {
        final AiElicitationForm.Field zone = new AiElicitationForm.Field("q1", "Which zone?", null, "string",
                null, false, false, List.of(AiElicitationForm.choice("UTC", null, "Logs say Z", null, null)),
                List.of("UTC"), true, null);
        final HtmlBuilder hb = new HtmlBuilder();
        AiElicitationCard.appendPages(hb, List.of(zone, AiElicitationForm.Field.text("q2", "Anything else?", null,
                true)), "9", true, null, nav -> nav.span("SUBMIT"));
        final String html = hb.toSafeHtml().asString();

        assertThat(html).contains("data-form-questions=\"true\"")
                .contains("placeholder=\"Or type your own answer\"")
                .contains("<input type=\"hidden\" data-form-field=\"q1\" data-form-kind=\"own\">")
                .contains("Logs say Z")
                // No * on the agent's questions.
                .contains("<div class=\"ai-question-text\">Which zone?</div>")
                .contains("data-form-tab=\"2\"");
    }

    @Test
    void anAtLeastOneSetAllLeftOutBlocksSubmitWithANoteOnItsLines() {
        final List<AiFormPages.Question> questions = AiFormPages.questions(List.of(HOST, IP, ENVIRONMENT));
        final Map<String, List<String>> answers = new HashMap<>(AiFormPages.initialAnswers(questions));

        // Both Device questions left out: Submit waits, and their Review lines say why.
        assertThat(AiFormPages.unmetSets(questions, answers)).containsExactly("Device");
        assertThat(AiFormPages.canSubmit(questions, answers)).isFalse();
        final List<AiFormPages.ReviewLine> lines = AiFormPages.reviewLines(questions, answers);
        assertThat(lines.get(0)).isEqualTo(new AiFormPages.ReviewLine(0, "Device/HostName", AiFormPages.LEFT_OUT,
                true, "At least one Device value is needed"));
        assertThat(lines.get(1).note()).isEqualTo("At least one Device value is needed");
        assertThat(lines.get(2).note()).isNull();
        final HtmlBuilder hb = new HtmlBuilder();
        AiElicitationCard.appendReviewLines(hb, questions, answers);
        assertThat(hb.toSafeHtml().asString())
                .contains("ai-form-review-line ai-form-review-line--needed")
                .contains("<span class=\"ai-form-review-answer\">Left out</span>"
                          + "<span class=\"ai-form-review-note\">At least one Device value is needed</span>");

        // One of them answered: the set is met, and the rest may stay left out.
        answers.put("d2", List.of("ip"));
        assertThat(AiFormPages.unmetSets(questions, answers)).isEmpty();
        assertThat(AiFormPages.canSubmit(questions, answers)).isTrue();
        assertThat(AiFormPages.reviewLines(questions, answers).get(1).answer()).isEqualTo("Record field ip");
        // The values sent are the options' consts, left out included.
        assertThat(pages(List.of(HOST, IP, ENVIRONMENT))).contains("value=\"leave-out\" data-form-field=\"d1\"");
    }

    @Test
    void aSetsQuestionsKeepTheirOrderAsSent() {
        assertThat(AiFormPages.questions(List.of(ENVIRONMENT, HOST, IP)).stream()
                .map(question -> question.field().getName()).toList()).containsExactly("a2", "d1", "d2");
    }

    private static String pages(final List<AiElicitationForm.Field> fields) {
        final HtmlBuilder hb = new HtmlBuilder();
        AiElicitationCard.appendPages(hb, fields, "7", false, null, nav -> nav.span("SUBMIT"));
        return hb.toSafeHtml().asString();
    }

    private static String onePage(final List<AiElicitationForm.Field> fields, final String message) {
        final HtmlBuilder hb = new HtmlBuilder();
        AiElicitationCard.appendPages(hb, fields, "7", false, message, nav -> nav.span("SUBMIT"));
        return hb.toSafeHtml().asString();
    }

    private static int count(final String text, final String part) {
        int count = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + 1)) {
            count++;
        }
        return count;
    }
}
