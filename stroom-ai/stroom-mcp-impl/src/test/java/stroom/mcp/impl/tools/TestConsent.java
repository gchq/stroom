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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.ChatForms;
import stroom.ai.impl.ElicitationSchema;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.ChatUserQuestions;
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.shared.AiMessageType;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Confirmations and approvals before a write: always a form; where the session can't show one, a refusal, never a
/// pending id for the model to pass back.
class TestConsent {

    private static final ToolSession SESSION = new ToolSession(ToolSession.Kind.MCP, "s1",
            new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"));
    private static final ToolCall CALL = new ToolCall("call-1", "create_feed", "{}");
    private static final String SOURCE_QUESTION = "Which field says which source a record came from?";

    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final Consent consent = new Consent(() -> auditLog);

    @Test
    void aTypedAnswerAcceptsAProposalWhenItSaysYesOrAsksForItAsProposed() {
        // A client showing no buttons: the user typing their acceptance of the proposed timeline roles three ways must
        // not have each taken for role changes and the roles asked again and again.
        assertThat(Consent.acceptsAsProposed("As proposed in the table above.")).isTrue();
        assertThat(Consent.acceptsAsProposed("Use the timeline roles proposed in the table above.")).isTrue();
        assertThat(Consent.acceptsAsProposed("as proposed")).isTrue();
        assertThat(Consent.acceptsAsProposed("Keep them as they are")).isTrue();
        assertThat(Consent.acceptsAsProposed("Go with the suggested roles")).isTrue();
        assertThat(Consent.acceptsAsProposed("Accept the proposed roles, please")).isTrue();
        assertThat(Consent.acceptsAsProposed("yes")).isTrue();
        assertThat(Consent.acceptsAsProposed("As proposed, but the switch is a focus")).isFalse();
        assertThat(Consent.acceptsAsProposed("Use the proposed roles except the switch")).isFalse();
        assertThat(Consent.acceptsAsProposed("Not as proposed")).isFalse();
        assertThat(Consent.acceptsAsProposed("Why is the switch proposed as active?")).isFalse();
        assertThat(Consent.acceptsAsProposed("The switch starts a remote session")).isFalse();
        assertThat(Consent.acceptsAsProposed("The switch is a focus, the rest as proposed")).isFalse();
        assertThat(Consent.acceptsAsProposed("Use focus for the switch, the rest as proposed")).isFalse();
        assertThat(Consent.acceptsAsProposed("Keep the switch as focus")).isFalse();
        assertThat(Consent.acceptsAsProposed("As focus for the switch, as proposed for the rest")).isFalse();
        assertThat(Consent.acceptsAsProposed(null)).isFalse();
        assertThat(Consent.acceptsAsProposed("")).isFalse();
    }

    @Test
    void aTypedAnswerAcceptsAsItIsOnlyWhenItSaysYesAndAsksForNothingElse() {
        // An acceptance typed in a form must not be taken for amendments.
        assertThat(Consent.acceptsAsIs("Accept all 2 event types as they are. Timeline roles are left for the "
                                       + "timeline to judge; nothing I know settles them.")).isTrue();
        assertThat(Consent.acceptsAsIs("yes")).isTrue();
        assertThat(Consent.acceptsAsIs(" OK, go with these ")).isTrue();
        assertThat(Consent.acceptsAsIs("true")).isTrue();
        assertThat(Consent.acceptsAsIs("Accept them, but rename the second")).isFalse();
        assertThat(Consent.acceptsAsIs("Accept all except Delete-Records")).isFalse();
        assertThat(Consent.acceptsAsIs("ok? how is a logon recognised")).isFalse();
        assertThat(Consent.acceptsAsIs("Yes, though the logoff should be a timeout")).isFalse();
        assertThat(Consent.acceptsAsIs("logout is a session timeout")).isFalse();
        assertThat(Consent.acceptsAsIs("Don't accept")).isFalse();
        assertThat(Consent.acceptsAsIs(null)).isFalse();
        assertThat(Consent.acceptsAsIs("")).isFalse();
        // Saying yes alone is the survey's go-ahead, whatever follows.
        assertThat(Consent.saysYes("Go ahead, but note the gap")).isTrue();
        assertThat(Consent.saysYes("Keep surveying")).isFalse();
    }

    @Test
    void everyWholeYesAnswerSaysYesAndAShortYesNeedsToBeWhole() {
        assertThat(Consent.YES_ANSWERS).allSatisfy(answer -> {
            assertThat(Consent.saysYes(answer)).as(answer).isTrue();
            assertThat(Consent.saysYes(" " + answer.toUpperCase(Locale.ROOT) + " ")).as(answer).isTrue();
        });
        assertThat(Consent.saysYes("y")).isTrue();
        assertThat(Consent.saysYes("you should drop message")).isFalse();
    }

    @Test
    void anMcpClientThatCantShowFormsIsRefusedAndGivenNoId() {
        // The model must never be handed an id it could pass back to approve its own call: a client without forms
        // (MCP elicitation) can't be asked, so nothing is done.
        assertThatThrownBy(() -> consent.require(CALL, textOnly(), confirmation()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage(FormsRequired.cannotAsk(SESSION, "create_feed", "Create feed A"))
                .hasMessageStartingWith("Not done: Create feed A. This needs the user's agreement in a form that "
                                        + "their MCP client shows (MCP elicitation)")
                .hasMessageContaining("nothing was done", "Calls that need no agreement still work")
                .hasMessageNotContaining("_id");
        assertThatThrownBy(() -> consent.require(CALL, textOnly(), Consent.Request.approval("promote_build",
                "Promote", Map.of("plan", List.of("a")))))
                .hasMessageStartingWith("Not done: Promote.")
                .hasMessageNotContaining("approval_id");
        Mockito.verify(auditLog, Mockito.times(2)).processed(Mockito.eq(SESSION), Mockito.isNull(),
                Mockito.anyString(), Mockito.anyString(), Mockito.eq("refused: no form can be shown"),
                Mockito.eq(false));
    }

    @Test
    void aChatTheUserIsAwayFromIsRefusedUntilTheyAreBack() {
        final ToolSession chat = ToolSession.chat(7);

        assertThatThrownBy(() -> consent.require(CALL, textOnly(chat), confirmation()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("Not done: Create feed A. This needs the user's agreement in a form, and they are away "
                            + "from the chat, so they can't be asked now: nothing was done. Carry on with what "
                            + "doesn't need their agreement, and call create_feed again when they are back: they are "
                            + "asked then.");
    }

    @Test
    void aChatAsksThroughItsOwnForm() {
        // In the chat the form is an ask_user card: the run stops while it waits, and the same call, made again
        // with the answer, goes on.
        final McpElicitations elicitations = Mockito.mock(McpElicitations.class);
        final AiChatRunManager runManager = Mockito.mock(AiChatRunManager.class);
        Mockito.when(runManager.isUnattended(7)).thenReturn(false);
        Mockito.when(elicitations.askUser(Mockito.eq(7), Mockito.eq("create_feed"), Mockito.anyString(),
                        Mockito.anyString(), Mockito.anyMap()))
                .thenThrow(new AiChatRunManager.WaitingForUserException("waiting"))
                .thenReturn(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final ToolCallContext context = ToolCallContext.builder(ToolSession.chat(7))
                .userQuestions(new ChatUserQuestions(7, () -> elicitations, () -> runManager))
                .build();

        assertThatThrownBy(() -> consent.require(CALL, context, confirmation()))
                .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        consent.require(CALL, context, confirmation());

        // The details shown in the chat right above the form, the form's message the one-line action.
        Mockito.verify(elicitations, Mockito.times(2)).showTable(Mockito.eq(7), Mockito.eq("create_feed"),
                Mockito.startsWith("call-1" + UserQuestions.FORM_SEPARATOR + "details-"),
                Mockito.eq("- **Feed name:** A"));
        Mockito.verify(elicitations, Mockito.times(2)).askUser(Mockito.eq(7), Mockito.eq("create_feed"),
                Mockito.startsWith("call-1" + UserQuestions.FORM_SEPARATOR + "confirmation-"),
                Mockito.eq("Create feed A\n" + Consent.DETAILS_ABOVE), Mockito.anyMap());
    }

    @Test
    void aFormIsUsedWhenTheSessionCanAsk() {
        final Questions accept = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        required(CALL, accept.context(), Consent.Request.confirmation("create_feed",
                "Create feed X", Map.of("feed name", "X")));
        assertThat(accept.intros.getFirst()).isEqualTo("Create feed X\n" + Consent.DETAILS_ABOVE);
        final Map<?, ?> value = (Map<?, ?>) ((Map<?, ?>) accept.forms.getFirst().get("properties")).get("value");
        assertThat(value.get("type")).isEqualTo("boolean");
        assertThat(value.get("title")).isEqualTo(Consent.CONFIRM);

        final Questions no = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", false)));
        assertThatThrownBy(() -> required(CALL, no.context(), Consent.Request.confirmation("create_feed",
                "Create feed X", Map.of()))).hasMessage("The user did not agree to: Create feed X");

        final Questions decline = new Questions(new ElicitResult(ElicitResult.Action.DECLINE, null));
        assertThatThrownBy(() -> required(CALL, decline.context(), Consent.Request.confirmation(
                "create_feed", "Create feed X", Map.of()))).hasMessageContaining("did not agree");

        // Closed or run out without an answer (Stroom answers cancel when its form expires): not a refusal.
        final Questions cancel = new Questions(new ElicitResult(ElicitResult.Action.CANCEL, null));
        assertThatThrownBy(() -> required(CALL, cancel.context(), Consent.Request.confirmation(
                "create_feed", "Create feed X", Map.of())))
                .hasMessageMatching("No answer yet to: Create feed X\\..*call create_feed again.*");
    }

    // The catalogue's timeline roles asked in a form of their own, the choice its only field, with no yes or no beside
    // it.
    @Test
    void aConfirmationAskingOnlyAQuestionHasNoYesOrNoField() {
        final Consent.Request request = Consent.Request.confirmation("catalogue_event_types",
                        "The proposed timeline roles, in the table above", Map.of())
                .withQuestion("roles", Consent.Question.unchosen("Timeline roles?", List.of("Accept", "Leave")));
        final Questions chose = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("roles",
                "Leave")));

        final ToolCallContext context = chose.context();

        consent.require(CALL, context, request);

        assertThat(asMap(chose.forms.getFirst().get("properties"))).containsOnlyKeys("roles");
        assertThat(chose.forms.getFirst().get("required")).isEqualTo(List.of("roles"));
        assertThat(consent.chosen(context, "roles")).contains("Leave");

        final Questions decline = new Questions(new ElicitResult(ElicitResult.Action.DECLINE, null));
        assertThatThrownBy(() -> consent.require(CALL, decline.context(), request))
                .hasMessageContaining("did not agree");
    }

    // A summary too long for a heading is said whole in the message, its field a short prompt, not the summary cut off;
    // and every yes or no field so, never repeating the message.
    @Test
    void aSummaryTooLongForAHeadingHasAShortPrompt() {
        final String summary = "Save the mapping rebuilt from XSLT 'Acme-VPN-V1.0' (mappings), and the XSLT "
                               + "regenerated "
                               + "from it: it wrote the same output as the XSLT for all 120 records of the sample";
        assertThat(summary).hasSizeGreaterThan(150);
        final Questions approve = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        required(CALL, approve.context(), Consent.Request.approval("rebuild_mapping", summary, Map.of()));
        assertThat(approve.intros.getFirst()).isEqualTo(Consent.heading(summary) + "\n" + Consent.DETAILS_ABOVE);
        final Map<?, ?> approval = (Map<?, ?>) ((Map<?, ?>) approve.forms.getFirst().get("properties")).get("value");
        assertThat(approval.get("title")).isEqualTo(Consent.APPROVE);
        assertThat(approval.containsKey("description")).isFalse();

        final Questions agree = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        required(CALL, agree.context(), Consent.Request.confirmation("rebuild_mapping", summary, Map.of()));
        final Map<?, ?> confirmation = (Map<?, ?>) ((Map<?, ?>) agree.forms.getFirst().get("properties"))
                .get("value");
        assertThat(confirmation.get("title")).isEqualTo(Consent.CONFIRM);
        assertThat(confirmation.containsKey("description")).isFalse();
    }

    // An approval worded with two answers: its tick to agree names both (Stroom AI's chat shows them as buttons), its
    // choices beside it kept; declining with the second answer is not agreeing.
    @Test
    void anApprovalWithTwoAnswersNamesThemOnItsTickToAgree() {
        final Consent.Request request = Consent.Request.approval("promote_build", "Promote build 'bb'", Map.of())
                .withOption("tidy_up", "Delete the build's test data afterwards", true)
                .withAnswers("Promote", "Don't promote");
        final Questions promote = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("value", true, "tidy_up", false)));
        final ToolCallContext promoteCall = promote.context();
        required(CALL, promoteCall, request);
        final Map<String, Object> properties = asMap(promote.forms.getFirst().get("properties"));
        final Map<String, Object> agree = asMap(properties.get("value"));
        assertThat(agree.get("title")).isEqualTo(Consent.APPROVE);
        assertThat(agree.get(Consent.AGREE_KEY)).isEqualTo("Promote");
        assertThat(agree.get(Consent.DECLINE_KEY)).isEqualTo("Don't promote");
        assertThat(properties.keySet()).containsExactly("value", "tidy_up");
        assertThat(promote.forms.getFirst().get("required")).isEqualTo(List.of("value"));
        assertThat(consent.option(promoteCall, "tidy_up", true)).isFalse();

        final Questions dontPromote = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("value", false, "tidy_up", true)));
        assertThatThrownBy(() -> consent.require(CALL, dontPromote.context(), request))
                .hasMessageContaining("did not agree");

        // Without answers, no words for buttons.
        final Questions plain = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        required(CALL, plain.context(), Consent.Request.approval("promote_build", "Promote build 'cc'", Map.of()));
        assertThat(asMap(asMap(plain.forms.getFirst().get("properties")).get("value")))
                .doesNotContainKeys(Consent.AGREE_KEY, Consent.DECLINE_KEY);
    }

    // A question of a several-question form with a detail: its heading the question, the detail under it.
    @Test
    void aQuestionsDetailIsSaidUnderIt() {
        final Questions picked = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("q1", "Same")));
        consent.chooseEach(CALL, picked.context(), "a_tool", "Clashes.", Map.of("UserId", new Consent.Question(
                "Does field UserId mean the same here as in index audit?", List.of("Same", "Different"),
                "Here it reads EventSource/User/Id; in index audit it reads EventDetail/Authenticate/User/Id.")));
        final Map<?, ?> field = (Map<?, ?>) ((Map<?, ?>) picked.forms.getFirst().get("properties")).get("q1");
        assertThat(field.get("title")).isEqualTo("Does field UserId mean the same here as in index audit?");
        assertThat(field.get("description"))
                .isEqualTo("Here it reads EventSource/User/Id; in index audit it reads "
                           + "EventDetail/Authenticate/User/Id.");
    }

    @Test
    void anApprovalOffersAChoiceTickedToStartThatTheUserCanUntick() {
        // Promotion's tidy-up is a choice in its approval, on by default.
        final Consent.Request approval = Consent.Request.approval("promote_build", "Promote build 'bb'",
                Map.of("layout", "3 document(s)")).withOption("tidy_up", "Tidy up", true);
        final Questions ticked = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final ToolCallContext tickedCall = ticked.context();
        required(CALL, tickedCall, approval);

        final Map<String, Object> properties = asMap(ticked.forms.getFirst().get("properties"));
        assertThat(properties.keySet()).containsExactly("value", "tidy_up");
        assertThat(asMap(properties.get("tidy_up"))).containsEntry("type", "boolean")
                .containsEntry("title", "Tidy up").containsEntry("default", true);
        assertThat(ticked.forms.getFirst().get("required")).isEqualTo(List.of("value"));
        assertThat(ElicitationSchema.check(ticked.intros.getFirst(), ticked.forms.getFirst())).isNull();
        // Left as it started: ticked.
        assertThat(consent.option(tickedCall, "tidy_up", false)).isTrue();

        final Questions unticked = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true,
                "tidy_up", false)));
        final ToolCallContext untickedCall = unticked.context();
        required(CALL, untickedCall, approval);
        assertThat(consent.option(untickedCall, "tidy_up", true)).isFalse();

        // A choice is part of what is agreed: the form's id differs from the same approval without it.
        final Questions plain = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final ToolCallContext plainCall = plain.context();
        required(CALL, plainCall, Consent.Request.approval("promote_build", "Promote build 'bb'",
                Map.of("layout", "3 document(s)")));
        assertThat(plain.callIds.getFirst()).isNotEqualTo(ticked.callIds.getFirst());
        assertThat(consent.option(plainCall, "tidy_up", true)).isTrue();
        assertThat(consent.option(plainCall, "tidy_up", false)).isFalse();

        // Declined: nothing agreed, so no choice either.
        final Questions declined = new Questions(new ElicitResult(ElicitResult.Action.DECLINE, null));
        final ToolCallContext declinedCall = declined.context();
        assertThatThrownBy(() -> required(CALL, declinedCall, approval))
                .hasMessageContaining("did not agree");
        assertThat(consent.option(declinedCall, "tidy_up", false)).isFalse();
    }

    @Test
    void aConfirmationOffersSeveralChoicesAsOneTickListNotAQuestionEach() {
        // A dashboard's columns: those proposed ticked, the others offered unticked, in one field of several values.
        final Consent.Request confirmation = Consent.Request.confirmation("verify_index", "Create the dashboard",
                Map.of("index", "acme")).withTicks("columns", "Columns", List.of("@timestamp", "user.name",
                "source.ip"), List.of("@timestamp", "user.name", "not.offered"));
        final Questions asIs = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final ToolCallContext asIsCall = asIs.context();
        required(CALL, asIsCall, confirmation);

        final Map<String, Object> properties = asMap(asIs.forms.getFirst().get("properties"));
        assertThat(properties.keySet()).containsExactly("value", "columns");
        assertThat(asMap(properties.get("columns"))).containsEntry("type", "array")
                .containsEntry("title", "Columns")
                .containsEntry("minItems", 1)
                .containsEntry("default", List.of("@timestamp", "user.name"))
                .containsEntry("items", Map.of("type", "string", "enum", List.of("@timestamp", "user.name",
                        "source.ip")));
        assertThat(ElicitationSchema.check(asIs.intros.getFirst(), asIs.forms.getFirst())).isNull();
        // Left as it started: those proposed.
        assertThat(consent.ticked(asIsCall, "columns", List.of())).containsExactly("@timestamp", "user.name");

        // Ticked otherwise: in the order offered, a value not offered left out.
        final Questions changed = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true,
                "columns", List.of("source.ip", "@timestamp", "made.up"))));
        final ToolCallContext changedCall = changed.context();
        required(CALL, changedCall, confirmation);
        assertThat(consent.ticked(changedCall, "columns", List.of())).containsExactly("@timestamp", "source.ip");

        // Not offered by the call's confirmation: the fallback.
        final Questions plain = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final ToolCallContext plainCall = plain.context();
        required(CALL, plainCall, Consent.Request.confirmation("verify_index", "Create the dashboard",
                Map.of("index", "acme")));
        assertThat(consent.ticked(plainCall, "columns", List.of("x"))).containsExactly("x");
        assertThat(plain.callIds.getFirst()).isNotEqualTo(asIs.callIds.getFirst());
    }

    @Test
    void aQuestionAskedBesideValuesToEditComesFirst() {
        // The cluster decides which index names are free there: asked before the names.
        final Consent.Request request = Consent.Request.confirmation("create_index_doc", "Create the index doc",
                Map.of("backend", "elasticsearch")).withEditable("name", "Index doc name", "ACME")
                .withEditable("index_name", "Elasticsearch index name", "acme-v1")
                .withQuestion("cluster", new Consent.Question("Elasticsearch cluster", List.of("ES_DEV",
                        "ES_PROD")));
        final Questions asked = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of()));
        required(CALL, asked.context(), request);

        assertThat(asMap(asked.forms.getFirst().get("properties")).keySet()).containsExactly("cluster", "name",
                "index_name");
    }

    @Test
    void aProposedNameCanBeCorrectedInTheForm() {
        final Consent.Request request = Consent.Request.confirmation("create_feed", "Create feed",
                Map.of("feed name", "FIREWALL-EDGE-V1.0")).withEditable("name", "Feed name",
                "FIREWALL-EDGE-V1.0");
        final Questions corrected = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("name", " ACME-FW-V1.0 ")));
        final ToolCallContext context = corrected.context();
        required(CALL, context, request);
        final Map<?, ?> properties = (Map<?, ?>) corrected.forms.getFirst().get("properties");
        // One prompt: accepting it confirms.
        assertThat(new ArrayList<Object>(properties.keySet())).containsExactly("name");
        final Map<?, ?> field = (Map<?, ?>) properties.get("name");
        assertThat(field.get("type")).isEqualTo("string");
        assertThat(field.get("default")).isEqualTo("FIREWALL-EDGE-V1.0");
        assertThat(field.containsKey("examples")).isFalse();
        assertThat(field.get("title")).isEqualTo("Feed name");
        // Short, not repeating the proposal the field is filled with.
        assertThat(field.get("description")).isEqualTo(Consent.PROPOSAL_STANDS);
        assertThat(consent.edited(context, "name", "FIREWALL-EDGE-V1.0")).isEqualTo("ACME-FW-V1.0");
        assertThat(consent.changes(context)).isEqualTo(Map.of("name",
                new Consent.Change("FIREWALL-EDGE-V1.0", "ACME-FW-V1.0")));

        // Left empty, the proposal stands.
        final Questions empty = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("name", "")));
        final ToolCallContext same = empty.context();
        required(CALL, same, request);
        assertThat(consent.edited(same, "name", "FIREWALL-EDGE-V1.0")).isEqualTo("FIREWALL-EDGE-V1.0");
        assertThat(consent.changes(same)).isEmpty();

        // Declining the form stops it; a form that ran out is no answer yet, not a refusal.
        assertThatThrownBy(() -> required(CALL, new Questions(new ElicitResult(ElicitResult.Action.DECLINE,
                null)).context(), request)).hasMessageContaining("did not agree");
        assertThatThrownBy(() -> required(CALL, new Questions(new ElicitResult(ElicitResult.Action.CANCEL,
                null)).context(), request)).hasMessageMatching("No answer yet to: Create feed.*they didn't decline.*");
    }

    @Test
    void aSuggestedAnswerIsOfferedToChooseAndTheUserMayTypeTheirOwn() {
        // The catalogue's acceptance is a way to accept, not a filled box.
        final Consent.Request request = Consent.Request.confirmation("catalogue_event_types",
                "Accept all 2 event types, or type your amendments", Map.of("event types", "two")).withSuggested(
                "amendments", "Your answer", "Accept all 2 event types");
        final Questions chosen = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("amendments", "Accept all 2 event types")));
        final ToolCallContext context = chosen.context();
        required(CALL, context, request);
        final Map<?, ?> properties = (Map<?, ?>) chosen.forms.getFirst().get("properties");
        assertThat(new ArrayList<Object>(properties.keySet())).containsExactly("amendments",
                "amendments" + Consent.TYPED_SUFFIX);
        final Map<?, ?> field = (Map<?, ?>) properties.get("amendments");
        assertThat(field.get("type")).isEqualTo("string");
        assertThat(field.get("title")).isEqualTo("Your answer");
        assertThat(String.valueOf(field.get("description"))).doesNotContain("Accept all 2 event types", "Decline");
        // Offered as an answer to choose (a button in Stroom AI's chat), chosen to start, not filling the box; the box
        // shown by the last option.
        assertThat(field.get("examples")).isNull();
        assertThat(field.get("default")).isEqualTo("Accept all 2 event types");
        // Chosen, it is the proposal: nothing changed.
        assertThat(consent.edited(context, "amendments", "Accept all 2 event types"))
                .isEqualTo("Accept all 2 event types");
        assertThat(consent.changes(context)).isEmpty();

        // Left empty, the proposal stands.
        final Questions empty = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of()));
        final ToolCallContext same = empty.context();
        required(CALL, same, request);
        assertThat(consent.edited(same, "amendments", "Accept all 2 event types"))
                .isEqualTo("Accept all 2 event types");
        assertThat(consent.changes(same)).isEmpty();

        // Their own words: a change.
        final Questions typed = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("amendments", " logout is a session timeout ")));
        final ToolCallContext own = typed.context();
        required(CALL, own, request);
        assertThat(consent.changes(own)).isEqualTo(Map.of("amendments",
                new Consent.Change("Accept all 2 event types", "logout is a session timeout")));

        // Declining the form stops it.
        assertThatThrownBy(() -> required(CALL, new Questions(new ElicitResult(ElicitResult.Action.DECLINE,
                null)).context(), request)).hasMessageContaining("did not agree");
    }

    // The catalogue's timeline roles question as buttons with a box under them, as Stroom AI's chat shows a form whose
    // every field suggests its answers.
    @Test
    @SuppressWarnings("unchecked")
    void severalSuggestedAnswersAreOfferedToChooseWithABoxAndNoneStandsForAnEmptyAnswer() {
        final List<String> answers = List.of("Accept the proposed roles", "Leave them for the timeline to decide",
                "Change them");
        final Consent.Request request = Consent.Request.confirmation("catalogue_event_types",
                "The timeline roles proposed in the table above", Map.of()).withSuggested("roles",
                "Timeline roles for the event types above?", answers);
        final Questions chosen = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("roles", "Leave them for the timeline to decide")));
        final ToolCallContext context = chosen.context();

        consent.require(CALL, context, request);

        final Map<String, Object> schema = chosen.forms.getFirst();
        assertThat(asMap(schema.get("properties"))).containsOnlyKeys("roles", "roles" + Consent.TYPED_SUFFIX);
        final Map<String, Object> field = asMap(asMap(schema.get("properties")).get("roles"));
        // Options, the last showing a box, no drop-down (enum), none chosen to start.
        assertThat(field).containsEntry("type", "string")
                .containsEntry("title", "Timeline roles for the event types above?")
                .doesNotContainKey("examples")
                .doesNotContainKey("enum")
                .doesNotContainKey("default");
        assertThat((List<Map<String, Object>>) field.get("oneOf")).extracting(option -> option.get("const"))
                .containsExactly("Accept the proposed roles", "Leave them for the timeline to decide", "Change them",
                        Consent.ANOTHER_ANSWER);
        assertThat(String.valueOf(field.get("description"))).doesNotContain("stands");
        // None stands for an empty answer: the user must give one.
        assertThat(schema.get("required")).isEqualTo(List.of("roles"));
        assertThat(consent.edited(context, "roles", "")).isEqualTo("Leave them for the timeline to decide");

        // Their own words, as they typed them.
        final Questions typed = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("roles", " The switch starts a remote session ")));
        final ToolCallContext own = typed.context();
        consent.require(CALL, own, request);
        assertThat(consent.edited(own, "roles", "")).isEqualTo("The switch starts a remote session");

        // Left empty: no answer, nothing chosen for them.
        final Questions empty = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of()));
        final ToolCallContext none = empty.context();
        consent.require(CALL, none, request);
        assertThat(consent.edited(none, "roles", "")).isEmpty();
        assertThat(consent.changes(none)).isEmpty();

        // Declining the form stops it.
        assertThatThrownBy(() -> consent.require(CALL, new Questions(new ElicitResult(ElicitResult.Action.DECLINE,
                null)).context(), request)).hasMessageContaining("did not agree");
    }

    // The suggested placements' question: "Give corrections" itself shows the box, required for it, with no separate
    // "Another answer".
    @Test
    @SuppressWarnings("unchecked")
    void anAnswerGivenAsTheOneShowingTheBoxShowsItRequiredInPlaceOfAnotherAnswer() {
        final Consent.Another corrections = new Consent.Another("Give corrections", "Keep it as Data (your "
                                                                                    + "corrections)");
        final Consent.Request request = Consent.Request.confirmation("catalogue_event_types",
                "Apply the 2 suggested placements", Map.of()).withSuggested("placements",
                "Suggested placements in the table above?", List.of("Apply all 2 (recommended)",
                        "Give corrections", "Leave them as Data"), corrections);
        final Questions typed = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("placements", "Give corrections", "placements" + Consent.TYPED_SUFFIX,
                        " Keep level as Data ")));
        final ToolCallContext own = typed.context();

        consent.require(CALL, own, request);

        final Map<String, Object> properties = asMap(typed.forms.getFirst().get("properties"));
        final Map<String, Object> field = asMap(properties.get("placements"));
        assertThat((List<Map<String, Object>>) field.get("oneOf")).extracting(option -> option.get("const"))
                .containsExactly("Apply all 2 (recommended)", "Leave them as Data", "Give corrections");
        final Map<String, Object> box = asMap(properties.get("placements" + Consent.TYPED_SUFFIX));
        assertThat(box).containsEntry("title", "Give corrections")
                .containsEntry(Consent.PLACEHOLDER, "Keep it as Data (your corrections)");
        assertThat(asMap(box.get(Consent.TYPED_FOR))).containsEntry("field", "placements")
                .containsEntry("options", List.of("Give corrections"))
                .containsEntry("required_for", List.of("Give corrections"));
        // Their words, as typed in its box.
        assertThat(consent.edited(own, "placements", "Apply all 2 (recommended)")).isEqualTo("Keep level as Data");

        // Chosen with the box empty all the same: the option itself, never the proposal standing for none.
        final Questions empty = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("placements", "Give corrections")));
        final ToolCallContext none = empty.context();
        consent.require(CALL, none, request);
        assertThat(consent.edited(none, "placements", "Apply all 2 (recommended)")).isEqualTo("Give corrections");

        // Another answer chosen: as chosen.
        final Questions left = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("placements", "Leave them as Data")));
        final ToolCallContext leaving = left.context();
        consent.require(CALL, leaving, request);
        assertThat(consent.edited(leaving, "placements", "Apply all 2 (recommended)")).isEqualTo("Leave them as Data");
    }

    @Test
    void eachFormACallAsksHasAnIdOfItsOwn() {
        // In a chat the call is made again once a form is answered: a confirmation and then a choice are told apart.
        final Questions questions = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("value", true, "choice", "B")));
        final ToolCallContext context = questions.context();
        required(CALL, context, confirmation());
        assertThat(consent.choose(CALL, context, "create_feed", "Which?", List.of("A", "B"), null)).contains("B");
        assertThat(questions.callIds).hasSize(2).doesNotHaveDuplicates()
                .allSatisfy(id -> assertThat(UserQuestions.toolCallId(id)).isEqualTo("call-1"));
    }

    @Test
    void aChoiceIsMadeInAForm() {
        final Questions picked = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("choice", "B")));
        assertThat(consent.choose(CALL, picked.context(), "create_feed", "Which feed?", List.of("A", "B"), null))
                .contains("B");
        final Map<?, ?> choice = (Map<?, ?>) ((Map<?, ?>) picked.forms.getFirst().get("properties")).get("choice");
        assertThat(choice.get("enum")).isEqualTo(List.of("A", "B"));
        assertThat(choice.get("title")).isEqualTo("Which feed?");
        // Cancelling the form stops the call, as declining a confirmation does.
        assertThatThrownBy(() -> consent.choose(CALL, new Questions(new ElicitResult(ElicitResult.Action.CANCEL,
                null)).context(), "create_feed", "Which feed?", List.of("A", "B"), null))
                .hasMessage("The user made no choice: Which feed?");
        // Without a form, the agent asks.
        assertThat(consent.choose(CALL, textOnly(), "create_feed", "Which feed?", List.of("A"), null)).isEmpty();
        assertThat(consent.choose(CALL, picked.context(), "create_feed", "Which feed?", List.of(), null)).isEmpty();
    }

    @Test
    void aQuestionIsAnsweredWithTheSuggestionOrInTheUsersWordsNotBoth() {
        // One field: the suggested answer as a button, the user's own words in the box under it.
        final Questions accepted = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("answer", " Accept all 3 ")));
        assertThat(consent.answer(CALL, accepted.context(), "catalogue_event_types", "Review them.", "Accept all 3, or "
                                                                                              + "type amendments",
                "Accept all 3")).contains("Accept all 3");
        final Map<?, ?> properties = (Map<?, ?>) accepted.forms.getFirst().get("properties");
        // The suggestion an option, the user's own words in the box its last option shows.
        assertThat(List.copyOf(properties.keySet())).isEqualTo(List.of("answer", "answer" + Consent.TYPED_SUFFIX));
        assertThat(((Map<?, ?>) properties.get("answer")).get("examples")).isNull();
        assertThat(accepted.forms.getFirst().get("required")).isEqualTo(List.of("answer"));
        // Declined, or sent empty: the call stops.
        assertThatThrownBy(() -> consent.answer(CALL, new Questions(new ElicitResult(ElicitResult.Action.DECLINE,
                null)).context(), "catalogue_event_types", "Review them.", "Accept?", "Accept"))
                .hasMessage("The user declined: Accept?");
        assertThatThrownBy(() -> consent.answer(CALL, new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("answer", "  "))).context(), "catalogue_event_types", "Review them.", "Accept?", "Accept"))
                .isInstanceOf(ToolRefusal.class);
        // Without a form, the agent asks.
        assertThat(consent.answer(CALL, textOnly(), "catalogue_event_types", "Review them.", "Accept?", "Accept"))
                .isEmpty();
    }

    @Test
    void aQuestionPutAsideByAMessageTheUserTypedTellsTheAgentToReadTheMessageNotToAskAgain() {
        // survey_feed's "Which field says which source a record came from?" form shown, and the user typing a question
        // in the chat instead of answering it: the call, made again, must not be told the form was closed or ran out,
        // and to call survey_feed again with the same arguments, or the form is shown again and the user's question
        // never answered.
        final ChatForms chat = new ChatForms(7);
        final ToolCall call = new ToolCall("call-1", "survey_feed", "{\"feed\": \"ACME\"}");
        final ToolCallContext context = chat.context();
        final String intro = "Feed 'ACME' may aggregate several sources.";
        final List<String> options = List.of("event.app", "event.logger_name", "Not aggregated");
        assertThatThrownBy(() -> consent.answer(call, context, "survey_feed", intro, SOURCE_QUESTION, options))
                .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        final String typed = "What's the difference between event.app and event.logger_name?";
        assertThat(chat.userSendsInstead(typed)).isEqualTo(1);

        final String told = toldTheAgent(() -> consent.answer(call, context, "survey_feed", intro,
                SOURCE_QUESTION, options));

        assertThat(told).as("what the re-made call tells the agent")
                .containsIgnoringCase("sent a message instead")
                .contains(typed)
                .doesNotContain("closed or ran out")
                .doesNotContain("again with the same arguments");
    }

    @Test
    void aQuestionPutAsideByAMessageIsFoundWhenItsIntroCountsHaveChangedSinceItWasAsked() {
        // survey_feed's source type question says "N values over M records" from the newest stream; a stream coming in
        // between the ask and the call made again changes the intro's counts, and the form put aside must still be
        // found, not a fresh form shown (the run stopped again) instead of the agent being told to reply to the user's
        // message.
        final ChatForms chat = new ChatForms(7);
        final ToolCall call = new ToolCall("call-1", "survey_feed", "{\"feed\": \"ACME\"}");
        final ToolCallContext context = chat.context();
        final List<String> options = List.of("event.app", "Not aggregated");
        assertThatThrownBy(() -> consent.answer(call, context, "survey_feed",
                "event.app: 4 values over 1,000 records", SOURCE_QUESTION, options))
                .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        final String typed = "How many streams have you surveyed?";
        assertThat(chat.userSendsInstead(typed)).isEqualTo(1);
        final int formsShown = forms(chat);

        final String told = toldTheAgent(() -> consent.answer(call, context, "survey_feed",
                "event.app: 5 values over 1,000 records", SOURCE_QUESTION, options));

        assertThat(told).as("what the re-made call tells the agent")
                .containsIgnoringCase("sent a message instead")
                .contains(typed);
        assertThat(forms(chat)).as("forms shown").isEqualTo(formsShown);
    }

    @Test
    void anAnsweredQuestionIsTakenWhenItsIntroCountsHaveChangedSinceItWasAsked() {
        // The call made again once the user has answered is given their answer, though the counts it says moved.
        final ChatForms chat = new ChatForms(7);
        final ToolCall call = new ToolCall("call-1", "survey_feed", "{\"feed\": \"ACME\"}");
        final ToolCallContext context = chat.context();
        final List<String> options = List.of("event.app", "Not aggregated");
        assertThatThrownBy(() -> consent.answer(call, context, "survey_feed",
                "event.app: 4 values over 1,000 records", SOURCE_QUESTION, options))
                .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        assertThat(chat.userAnswers(Map.of("answer", "event.app"))).isTrue();

        assertThat(consent.answer(call, context, "survey_feed", "event.app: 5 values over 1,000 records",
                SOURCE_QUESTION, options)).contains("event.app");
        assertThat(forms(chat)).as("forms shown").isEqualTo(1);
    }

    @Test
    void aConfirmationPutAsideByAMessageTheUserTypedTellsTheAgentToReadTheMessageNotToAskAgain() {
        // As for a question (above): a confirmation's form put aside by a message the user typed.
        final ChatForms chat = new ChatForms(7);
        final ToolCallContext context = chat.context();
        assertThatThrownBy(() -> consent.require(CALL, context, confirmation()))
                .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        final String typed = "Hang on, why is it called A?";
        assertThat(chat.userSendsInstead(typed)).isEqualTo(1);

        final String told = toldTheAgent(() -> {
            consent.require(CALL, context, confirmation());
            return null;
        });

        assertThat(told).as("what the re-made call tells the agent")
                .containsIgnoringCase("sent a message instead")
                .contains(typed)
                .doesNotContain("closed or ran out")
                .doesNotContain("again with the same arguments");
    }

    @Test
    void aQuestionPutAsideByAMessageIsAnsweredInTheChatFromThenOnItsFormNotShownAgain() {
        // Once put aside, the question's answer is the one said in the chat; a later call (its argument the user's
        // answer, or without it) never shows the form again.
        final ChatForms chat = new ChatForms(7);
        final ToolCallContext context = chat.context();
        final ToolCall call = new ToolCall("call-1", "survey_feed", "{}");
        final List<String> options = List.of("event.app", "Not aggregated");
        assertThatThrownBy(() -> consent.answer(call, context, "survey_feed", "Intro", SOURCE_QUESTION, options))
                .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        chat.userSendsInstead("Why do you ask?");
        assertThatThrownBy(() -> consent.answer(call, context, "survey_feed", "Intro", SOURCE_QUESTION, options))
                .isInstanceOf(ToolRefusal.class);
        final int formsShown = forms(chat);

        final ToolCall later = new ToolCall("call-2", "survey_feed", "{\"source_type_field\": \"event.app\"}");
        final Optional<String> asked = consent.answer(later, context, "survey_feed", "Intro", SOURCE_QUESTION,
                options);

        assertThat(asked).as("asked in a form again").isEmpty();
        assertThat(forms(chat)).as("forms shown").isEqualTo(formsShown);
        assertThat(consent.takesChatAnswer(context, "survey_feed", SOURCE_QUESTION))
                .as("the argument taken as the user's chat answer").isTrue();
        assertThat(consent.whyInChat(context, "survey_feed", SOURCE_QUESTION)).as("why it isn't in a form")
                .contains("put it aside");
        assertThat(consent.wasAskedInChat(context, "survey_feed", SOURCE_QUESTION))
                .as("the agent was told the answer is said in the chat").isTrue();
        // Another question of the tool is asked in its form as ever.
        assertThat(consent.takesChatAnswer(context, "survey_feed", "Another question?")).isFalse();
    }

    @Test
    void aQuestionPutAsideToHaveMoreReadIsShownAgainWhenTheToolAsksItOverMore() {
        // survey_feed's source type field form: the user asks for more to be read before answering. The agent is
        // told how; the call reading more shows the form again (its own call, a fresh form), not the chat answer.
        final ChatForms chat = new ChatForms(7);
        final ToolCallContext context = chat.context();
        final ToolCall call = new ToolCall("call-1", "survey_feed", "{}");
        final List<String> options = List.of("event.app", "Not aggregated");
        final String more = "To read more first, call survey_feed again with a larger max_streams.";
        assertThatThrownBy(() -> consent.answer(call, context, "survey_feed", "Intro", SOURCE_QUESTION, options,
                more)).isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        chat.userSendsInstead("Read more streams first");

        final String told = toldTheAgent(() -> consent.answer(call, context, "survey_feed", "Intro",
                SOURCE_QUESTION, options, more));

        assertThat(told).contains("Read more streams first", more);
        final int formsShown = forms(chat);
        consent.showAgain(context, "survey_feed", "Another question?");
        assertThat(consent.takesChatAnswer(context, "survey_feed", SOURCE_QUESTION))
                .as("still put aside: another question was shown again").isTrue();

        final ToolCall wider = new ToolCall("call-2", "survey_feed", "{\"max_streams\": 20}");
        consent.showAgain(context, "survey_feed", SOURCE_QUESTION);

        assertThat(consent.takesChatAnswer(context, "survey_feed", SOURCE_QUESTION)).isFalse();
        assertThat(consent.wasAskedInChat(context, "survey_feed", SOURCE_QUESTION)).isFalse();
        assertThatThrownBy(() -> consent.answer(wider, context, "survey_feed", "Intro, read wider",
                SOURCE_QUESTION, options, more)).isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        assertThat(forms(chat)).as("forms shown").isEqualTo(formsShown + 1);
    }

    @Test
    void aConfirmationPutAsideByAMessageIsNeverTakenFromTheChatButAskedInItsFormAgain() {
        // A confirmation is only ever given in a form (the agent could otherwise agree for the user).
        final ChatForms chat = new ChatForms(7);
        final ToolCallContext context = chat.context();
        assertThatThrownBy(() -> consent.require(CALL, context, confirmation()))
                .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        chat.userSendsInstead("Go on then");
        final String told = refusal(() -> consent.require(CALL, context, confirmation()));
        assertThat(told).contains("Go on then").contains("asked to agree in the form again");
        final int formsShown = forms(chat);

        assertThatThrownBy(() -> consent.require(new ToolCall("call-2", CALL.name(), "{}"), context,
                confirmation())).as("a later call").isInstanceOf(AiChatRunManager.WaitingForUserException.class);

        assertThat(forms(chat)).as("forms shown").isEqualTo(formsShown + 1);
        assertThat(consent.takesChatAnswer(context, CALL.name(), confirmation().summary())).isFalse();
    }

    @Test
    void eachFormHelperPutAsideByAMessageTellsTheAgentToReplyToIt() {
        // choose, chooseEach, chooseOrTypeEach, pick and review alike, as answer is (above).
        final Map<String, BiFunction<ToolCall, ToolCallContext, Object>> helpers = new LinkedHashMap<>();
        helpers.put("choose", (call, context) -> consent.choose(call, context, "a_tool", "Which one?",
                List.of("A", "B"), null));
        helpers.put("chooseEach", (call, context) -> consent.chooseEach(call, context, "a_tool", "Choose each",
                Map.of("x", new Consent.Question("Which x?", List.of("A", "B")))));
        helpers.put("chooseOrTypeEach", (call, context) -> consent.chooseOrTypeEach(call, context, "a_tool",
                "Answer each", Map.of("x", new Consent.OpenQuestion("Which x?", List.of("A", "B"), "another (type it)",
                        "Another x"))));
        helpers.put("pick", (call, context) -> consent.pick(call, context, "a_tool", "Pick", "Which?",
                Map.of("A", "a", "B", "b"), "Name", null));
        helpers.put("review", (call, context) -> consent.review(call, context, "a_tool", "Review",
                Map.of("x", new Consent.Editable("X", "x")), "Anything else?"));
        int chatId = 10;
        for (final Map.Entry<String, BiFunction<ToolCall, ToolCallContext, Object>> helper : helpers.entrySet()) {
            final ChatForms chat = new ChatForms(chatId++);
            final ToolCallContext context = chat.context();
            final ToolCall call = new ToolCall("call-1", "a_tool", "{}");
            assertThatThrownBy(() -> helper.getValue().apply(call, context)).as("%s shows its form", helper.getKey())
                    .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
            chat.userSendsInstead("A message to " + helper.getKey());

            final String told = toldTheAgent(() -> helper.getValue().apply(call, context));

            assertThat(told).as(helper.getKey()).contains("sent a message instead")
                    .contains("A message to " + helper.getKey()).contains("Don't call a_tool again")
                    .doesNotContain("made no choice").doesNotContain("declined").doesNotContain("closed or ran out");
        }
    }

    @Test
    void wordsInAFormAreTakenForAnAnswerOnlyWhenTheyAreOneWhole() {
        final List<String> options = List.of("Use these patterns", "One source type per value");

        assertThat(Consent.exactly("  use THESE patterns ", options)).contains("Use these patterns");
        assertThat(Consent.exactly("one source type per value", options)).contains("One source type per value");
        assertThat(Consent.exactly("which pattern would match?", options)).isEmpty();
        assertThat(Consent.exactly("Use these patterns, but why?", options)).isEmpty();
        assertThat(Consent.exactly("One", options)).isEmpty();
        assertThat(Consent.exactly("", options)).isEmpty();
        assertThat(Consent.exactly(null, options)).isEmpty();
    }

    @Test
    void wordsWrittenInsteadOfAnAnswerArePutToTheAgentAndTheQuestionAnsweredInTheChat() {
        final ChatForms chat = new ChatForms(7);
        final ToolCallContext context = chat.context();
        final String typed = "What's the difference?";

        final ToolRefusal refusal = consent.wroteInstead(context, "survey_feed", SOURCE_QUESTION, typed,
                "ask them in the chat which field it is.");

        assertThat(refusal.getMessage()).contains("\"" + typed + "\"").contains("If it's a question, answer it "
                                                                                    + "first")
                .contains("ask them in the chat which field it is.");
        assertThat(consent.takesChatAnswer(context, "survey_feed", SOURCE_QUESTION)).isTrue();
        assertThat(consent.answer(new ToolCall("call-2", "survey_feed", "{}"), context, "survey_feed", "Intro",
                SOURCE_QUESTION, List.of("event.app"))).as("asked in a form again").isEmpty();
        assertThat(forms(chat)).isZero();
    }

    // The forms shown in the chat so far.
    private static int forms(final ChatForms chat) {
        return (int) chat.messages().stream()
                .filter(message -> message.getMessageType() == AiMessageType.ELICITATION)
                .count();
    }

    @Test
    void aChoiceTooLargeForAFormIsLeftToTheAgentRatherThanRefused() {
        // E.g. a question naming every field of a wide mapping, too long for a form; refused, it would stop the
        // call where the user could never answer it.
        final Questions picked = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("choice", "A")));
        final String longQuestion = "Overwrite fields " + "attr_001, ".repeat(250) + "?";
        final List<String> manyOptions = IntStream.range(0, 400)
                .mapToObj(i -> "System/Indexes/Department " + i + "/Some long folder name/Index " + i)
                .toList();

        assertThat(consent.choose(CALL, picked.context(), "hand_edit", longQuestion, List.of("A", "B"), null))
                .isEmpty();
        assertThat(consent.choose(CALL, picked.context(), "get_field_conventions", "Which index?", manyOptions,
                null)).isEmpty();
        assertThat(consent.chooseEach(CALL, picked.context(), "build_translation_xslt", "Stand-ins?",
                IntStream.range(0, ElicitationSchema.MAX_FIELDS + 1).boxed().collect(Collectors.toMap(
                        i -> "v" + i, i -> new Consent.Question("v" + i, List.of("Keep", "Leave out")),
                        (a, b) -> a, LinkedHashMap::new)))).isEmpty();
        // Not asked at all: the agent asks in the chat, as when no form can be shown.
        assertThat(picked.forms).isEmpty();
        Mockito.verify(auditLog, Mockito.times(3)).processed(Mockito.any(), Mockito.isNull(), Mockito.eq("choice"),
                Mockito.anyString(), Mockito.startsWith("not asked in a form, as its"), Mockito.eq(false));
    }

    @Test
    void theDocumentsAFormNamesAreLinkedByTheirUuids() {
        // The pipeline an approval names opens from its form, as the document it is.
        final DocRef pipeline = new DocRef("Pipeline", "a123a852-baaf-4ead-866f-96f756da1dea", "Twitter_Events");
        final String link = "[Twitter\\_Events](?action=open-doc&docType=Pipeline&docUuid="
                            + "a123a852-baaf-4ead-866f-96f756da1dea)";
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("pipeline", "Twitter_Events");
        details.put("streams", List.of(1));

        assertThat(Consent.chatDetails(Consent.Request.approval("reprocess", "Reprocess\nReprocess 1 stream(s) with "
                                                                             + "'Twitter_Events'.", details)
                .withDocuments(pipeline, null)))
                .isEqualTo("Reprocess 1 stream(s) with '" + link + "'.\n\n- **Pipeline:** " + link
                           + "\n- **Streams:** 1");
        // Not part of what is agreed to: the request is the same one without them.
        assertThat(Consent.Request.approval("t", "s", details).withDocuments(pipeline, null).documents())
                .containsExactly(pipeline);
        assertThat(Consent.chatDetails(Consent.Request.confirmation("create_feed", "Create feed X", Map.of("name",
                "X")).withDocuments(pipeline)))
                .isEqualTo("- **Name:** X");
    }

    // In Stroom AI's chat a confirmation's details are shown in the chat right above its form, in the same call, and
    // the form says only the action.
    @Test
    void aConfirmationsDetailsAreShownInTheChatAboveItsOneLineForm() {
        final DocRef template = new DocRef("Pipeline", "b123a852-baaf-4ead-866f-96f756da1dea", "Event Data (JSON)");
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("build", "b1");
        details.put("template", "Event Data (JSON)");
        details.put("sets", List.of("splitFilter.splitCount", "xsltFilter.xslt"));
        details.put("columns", Consent.Listed.inline(List.of("EventTime", "UserId")));
        details.put("steps", new Consent.Listed(List.of("first", "second")));
        final Consent.Request request = Consent.Request.confirmation("create_pipeline",
                        "Create pipeline 'P1' from template 'Event Data (JSON)'", details)
                .withDocuments(template);
        final ChatShowing chat = new ChatShowing(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final ToolCall call = new ToolCall("call-9", "create_pipeline", "{}");

        // The run stops while the form waits; the call made again with the answer goes on.
        assertThatThrownBy(() -> consent.require(call, chat.context(), request))
                .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        consent.require(call, chat.context(), request);

        final String link = "[Event Data \\(JSON\\)](?action=open-doc&docType=Pipeline&docUuid="
                            + "b123a852-baaf-4ead-866f-96f756da1dea)";
        // Shown once, however often the call is made again.
        assertThat(chat.shown).containsExactly("- **Build:** b1\n"
                                               + "- **Template:** " + link + "\n"
                                               + "- **Sets:** splitFilter.splitCount, xsltFilter.xslt\n"
                                               + "- **Columns:** EventTime, UserId\n"
                                               + "- **Steps:**\n  - First\n  - Second");
        assertThat(chat.shownIds).singleElement().asString().startsWith("call-9" + UserQuestions.FORM_SEPARATOR
                                                                        + "details-");
        assertThat(chat.intros).containsOnly("Create pipeline 'P1' from template '" + link + "'\n"
                                             + Consent.DETAILS_ABOVE);
        final Map<String, Object> field = asMap(asMap(chat.forms.getFirst().get("properties")).get("value"));
        assertThat(field).containsEntry("title", Consent.CONFIRM).doesNotContainKey("description");
    }

    // Over /mcp too, a confirmation's details are shown first (needs_showing), then its form says only the action, as
    // in Stroom AI's chat: one form text for every client.
    @Test
    void aConfirmationOverMcpShowsItsDetailsFirstThenAsksItsOneLineForm() {
        final Questions client = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final Consent.Request request = Consent.Request.confirmation("create_feed", "Create feed X", Map.of(
                "feed name", "X"));

        final Map<String, Object> shown = showing(() -> consent.require(CALL, client.context(), request));

        assertThat(client.forms).as("nothing asked before the details are shown").isEmpty();
        assertThat(shown).containsEntry("status", "needs_showing").containsEntry("table", "- **Feed name:** X");
        assertThat(shown.get("hint")).asString().endsWith("call create_feed again with the same arguments: a short "
                                                          + "form asks the user to confirm: Create feed X. There is no "
                                                          + "form waiting in Stroom; only your next call of "
                                                          + "create_feed, in this same turn, asks it.");
        Mockito.verify(auditLog).processed(Mockito.eq(SESSION), Mockito.isNull(), Mockito.eq("confirmation"),
                Mockito.anyString(), Mockito.eq("not asked yet: its details shown first"), Mockito.eq(false));

        // The call made again: the one-line form, its details not in it.
        consent.require(CALL, client.context(), request);
        assertThat(client.intros).containsExactly("Create feed X\n" + Consent.DETAILS_ABOVE);
    }

    // The details shown before a form read as the chat's do, each label bold and in sentence case, whatever case the
    // tool gave it.
    @Test
    void detailsShownFirstHaveBoldSentenceCaseLabels() {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("pipeline name", "ACME-VPN-EVENTS");
        details.put("filled from the build", "EventSource/System/Name");
        details.put("reference data", new Consent.Listed(List.of("ACME-USERS", "ACME-HOSTS")));

        assertThat(Consent.chatDetails(Consent.Request.confirmation("create_pipeline", "Create pipeline", details)))
                .isEqualTo("""
                        - **Pipeline name:** ACME-VPN-EVENTS
                        - **Filled from the build:** EventSource/System/Name
                        - **Reference data:**
                          - ACME-USERS
                          - ACME-HOSTS""");
    }

    @Test
    void aSummarysOtherLinesAndALongFirstLineAreShownInTheChatNotTheForm() {
        final String first = "Use the Elasticsearch index template 'acme-template' for the index 'acme-events-v1' "
                             + "on cluster 'ES_DEV', which the indexing pipeline writes every Event to";
        assertThat(first).hasSizeGreaterThan(150);
        final ChatShowing chat = new ChatShowing(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));

        consent.require(CALL, chat.answered(), Consent.Request.approval("create_processor_filter", first
                                                                            + "\nApprove only once it is committed.",
                Map.of()));

        assertThat(chat.shown).containsExactly(first + "\nApprove only once it is committed.");
        assertThat(chat.intros.getFirst()).isEqualTo(Consent.heading(first) + "\n" + Consent.DETAILS_ABOVE)
                .endsWith("…\n" + Consent.DETAILS_ABOVE);
    }

    @Test
    void aConfirmationWithNothingMoreToSayShowsNothingMore() {
        // Its form says it all.
        final ChatShowing plain = new ChatShowing(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value",
                true)));
        consent.require(CALL, plain.answered(), Consent.Request.confirmation("create_feed", "Create feed A",
                Map.of()));
        assertThat(plain.shown).isEmpty();
        assertThat(plain.intros).containsExactly("Create feed A");
    }

    // A request bound to what was shown (a layout, a template, a table) shows its details first too, its binding kept
    // (otherwise a promotion's warnings, folders and follow-on filters are shown nowhere). nowhere). In Stroom AI's
    // chat they are shown above its one-line form, in the same call.
    @Test
    void aRequestBoundToWhatWasShownShowsItsDetailsFirstInTheChat() {
        final ChatShowing bound = new ChatShowing(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value",
                true)));

        consent.require(CALL, bound.answered(), boundApproval());

        assertThat(bound.shown).containsExactly("- **Build:** b1\n- **Warnings:** changed in production since copied");
        assertThat(bound.intros).containsExactly("Promote build 'b1' as shown in the chat\n" + Consent.DETAILS_ABOVE);
    }

    // One table, not the catalogue's set table then its form's details in a second message: where the tool shows its
    // own table in the chat, the details are under it, one message, both when the call waits for the user's answer and
    // when the chat makes it again with it.
    @Test
    void inTheChatDetailsJoinedToTheToolsTableAreNotShownAgainInAMessageOfTheirOwn() {
        final ChatShowing chat = new ChatShowing(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value",
                true)));
        final String table = "| Kind | Records |\n| --- | --- |\n| logon | 8 |";

        for (final ToolCallContext context : List.of(chat.context(), chat.context())) {
            final String joined = consent.withDetails(CALL, context, table, boundApproval());
            context.userQuestions().show(CALL.name(), CALL.id(), "table", joined);
            try {
                consent.require(CALL, context, boundApproval());
            } catch (final AiChatRunManager.WaitingForUserException e) {
                // The chat waits for the user's answer, then makes the call again.
            }
        }

        assertThat(chat.shown).containsExactly(table + "\n\n- **Build:** b1\n- **Warnings:** changed in production "
                                               + "since copied");
        assertThat(chat.intros).hasSize(2).allSatisfy(intro -> assertThat(intro)
                .isEqualTo("Promote build 'b1' as shown in the chat\n" + Consent.DETAILS_ABOVE));
    }

    // The same over /mcp: needs_showing with its details, then the one-line form on the call made again.
    @Test
    void aRequestBoundToWhatWasShownShowsItsDetailsFirstOverMcp() {
        final Questions client = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));

        final Map<String, Object> shown = showing(() -> consent.require(CALL, client.context(), boundApproval()));

        assertThat(client.forms).as("nothing asked before the details are shown").isEmpty();
        assertThat(shown).containsEntry("status", "needs_showing")
                .containsEntry("table", "- **Build:** b1\n- **Warnings:** changed in production since copied");
        consent.require(CALL, client.context(), boundApproval());
        assertThat(client.intros).containsExactly("Promote build 'b1' as shown in the chat\n" + Consent.DETAILS_ABOVE);
    }

    // A client opening a new MCP session for each message (a script resuming its session, a reconnect): a
    // confirmation of a build whose details were shown in one session is asked by the next session's call within the
    // 90 s, not stopped again; another build's, or another form's, is shown first.
    @Test
    void aConfirmationsDetailsShownForABuildAreNotShownAgainInANewMcpSessionOfTheBuild() {
        final BuildWorld world = new BuildWorld();
        world.inBuild("b1", PipelineDoc.TYPE, "P", "p1");
        world.inBuild("b2", PipelineDoc.TYPE, "Q", "q1");
        world.records().rememberDraftChoice("b1", "made", true);
        world.records().rememberDraftChoice("b2", "made", true);
        consent.setBuildRecords(world::records);
        final ElicitResult yes = new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true));

        final Questions first = new Questions(yes);
        assertThat(showing(() -> consent.require(inBuild("call-1", "b1"), first.context(mcp("s1")), confirmation())))
                .containsEntry("status", "needs_showing");
        assertThat(first.intros).isEmpty();

        final Questions second = new Questions(yes);
        consent.require(inBuild("call-2", "b1"), second.context(mcp("s2")), confirmation());
        assertThat(second.intros).containsExactly("Create feed A\n" + Consent.DETAILS_ABOVE);

        final Questions other = new Questions(yes);
        assertThat(showing(() -> consent.require(inBuild("call-3", "b2"), other.context(mcp("s3")), confirmation())))
                .containsEntry("status", "needs_showing");
        assertThat(showing(() -> consent.require(inBuild("call-4", "b1"), other.context(mcp("s4")),
                Consent.Request.confirmation("create_feed", "Create feed B", Map.of("feed name", "B")))))
                .containsEntry("status", "needs_showing");
        assertThat(other.intros).isEmpty();
    }

    // The same for details joined to a tool's table (the catalogue's set): marked shown with the table in one session,
    // the form is asked at once by the call made again in a new session of the build.
    @Test
    void detailsJoinedToATableOfABuildAreTakenAsShownInANewMcpSessionOfTheBuild() {
        final BuildWorld world = new BuildWorld();
        world.inBuild("b1", PipelineDoc.TYPE, "P", "p1");
        world.records().rememberDraftChoice("b1", "made", true);
        consent.setBuildRecords(world::records);
        final Questions client = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));

        consent.withDetails(inBuild("call-1", "b1"), client.context(mcp("s1")), "| Kind |\n| --- |\n| logon |",
                boundApproval());
        consent.require(inBuild("call-2", "b1"), client.context(mcp("s2")), boundApproval());

        assertThat(client.intros).containsExactly("Promote build 'b1' as shown in the chat\n" + Consent.DETAILS_ABOVE);
    }

    // Over /mcp, a form answered in a call that a later form's details then stopped isn't asked again on the same call
    // made again; its answer is taken once, then forgotten.
    @Test
    void aFormAnsweredBeforeALaterFormsDetailsStoppedTheCallIsNotAskedAgain() {
        final Questions client = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final Consent.Request confirming = Consent.Request.confirmation("create_feed", "Create feed A", Map.of(
                "feed name", "A"));
        final Consent.Request approving = Consent.Request.approval("create_feed", "Process feed A", Map.of(
                "streams", "6"));

        // The first call: the confirmation's details shown first.
        showing(() -> twoForms(client.context(), confirming, approving));
        // Made again: the confirmation asked, then the approval's details stop the call.
        showing(() -> twoForms(client.context(), confirming, approving));
        assertThat(client.intros).containsExactly("Create feed A\n" + Consent.DETAILS_ABOVE);
        // Made again: the confirmation's answer taken, the approval asked.
        twoForms(client.context(), confirming, approving);
        assertThat(client.intros).containsExactly("Create feed A\n" + Consent.DETAILS_ABOVE,
                "Process feed A\n" + Consent.DETAILS_ABOVE);

        // Taken once: the call made after that asks both again (their details still in view).
        twoForms(client.context(), confirming, approving);
        assertThat(client.intros).hasSize(4);
    }

    // A call's kept answers are for the same call in the same session only.
    @Test
    void aFormAnsweredInAStoppedCallIsAskedAgainByAnotherCallOrSession() {
        final Questions client = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final Consent.Request confirming = Consent.Request.confirmation("create_feed", "Create feed A", Map.of(
                "feed name", "A"));
        final Consent.Request approving = Consent.Request.approval("create_feed", "Process feed A", Map.of(
                "streams", "6"));
        showing(() -> twoForms(client.context(), confirming, approving));
        showing(() -> twoForms(client.context(), confirming, approving));
        assertThat(client.intros).hasSize(1);

        // Other arguments: asked again (its details, the same and shown lately, not shown first again).
        final ToolCall other = new ToolCall("call-2", "create_feed", "{\"feed\": \"B\"}");
        consent.require(other, client.context(), confirming);
        assertThat(client.intros).hasSize(2);

        // Another session: asked again.
        final ToolSession another = new ToolSession(ToolSession.Kind.MCP, "s2",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"));
        final ToolCallContext elsewhere = ToolCallContext.builder(another).userQuestions(client).build();
        showing(() -> consent.require(CALL, elsewhere, confirming));
        consent.require(CALL, elsewhere, confirming);
        assertThat(client.intros).hasSize(3);
    }

    // One call asking two forms in turn.
    private void twoForms(final ToolCallContext context,
                          final Consent.Request first,
                          final Consent.Request second) {
        consent.require(CALL, context, first);
        consent.require(CALL, context, second);
    }

    private static Consent.Request boundApproval() {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("build", "b1");
        details.put("warnings", "changed in production since copied");
        return Consent.Request.approval("promote_build", "Promote build 'b1' as shown in the chat", details)
                .boundTo("the layout");
    }

    @Test
    void aChatThatShowsNothingAfterAllAsksTheSameOneLineForm() {
        // One form text whatever the chat shows: never the details in the form.
        final ChatShowing chat = new ChatShowing(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)),
                false);
        consent.require(CALL, chat.answered(), confirmation());
        assertThat(chat.intros).containsExactly("Create feed A\n" + Consent.DETAILS_ABOVE);
    }


    // An MCP client: the details stay in the form's message (for now: no second call for every confirmation), a line
    // each, no list inside a list, a Listed value never cut.
    @Test
    void anMcpClientsConfirmationShowsItsDetailsALineEachFirst() {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("columns", Consent.Listed.inline(List.of("EventTime", "UserId")));
        details.put("steps", new Consent.Listed(List.of("first", "second")));
        final Questions questions = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value",
                true)));
        final Consent.Request request = Consent.Request.confirmation("verify_index",
                "Create the verification dashboard 'D'", details);

        assertThat(showing(() -> consent.require(CALL, questions.context(), request)).get("table"))
                .isEqualTo("- **Columns:** EventTime, UserId\n"
                           + "- **Steps:**\n  - First\n  - Second");
        consent.require(CALL, questions.context(), request);

        assertThat(questions.intros).containsExactly("Create the verification dashboard 'D'\n"
                                                     + Consent.DETAILS_ABOVE);
    }


    @Test
    void aReviewIdIsOfExactlyWhatWasShown() {
        final String id = Consent.reviewId("the layout");
        assertThat(id).hasSize(12);
        assertThat(Consent.wasReviewed(id.toUpperCase(), "the layout")).isTrue();
        assertThat(Consent.wasReviewed(true, "the layout")).isFalse();
        assertThat(Consent.wasReviewed(id, "another layout")).isFalse();
        assertThat(Consent.reviewNote(true)).endsWith("true is not one.");
        assertThat(Consent.reviewNote("abc")).contains("the one given was for something else");
        assertThat(Consent.reviewNote(null)).isEmpty();
    }

    @Test
    void anAnswerIsBoundToWhatWasShownWithoutTheFormShowingItsReviewId() {
        // "as shown in the chat: e998d10dadc5" means nothing to a user. The answer is still bound to exactly what the
        // chat showed: the same form over another table is another question.
        final Questions questions = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));
        final ToolCallContext context = questions.context();
        // With no details to show first: asked at once.
        final Consent.Request plain = Consent.Request.confirmation("create_feed", "Create feed A", Map.of());
        consent.require(CALL, context, plain.boundTo("the table shown"));
        consent.require(CALL, context, plain.boundTo("the table shown"));
        consent.require(CALL, context, plain.boundTo("another table"));

        assertThat(questions.intros).allSatisfy(intro -> assertThat(intro)
                .isEqualTo("Create feed A")
                .doesNotContain(Consent.reviewId("the table shown"), Consent.reviewId("another table")));
        assertThat(questions.callIds.get(0)).isEqualTo(questions.callIds.get(1));
        assertThat(questions.callIds.get(2)).isNotEqualTo(questions.callIds.get(0));
    }

    @Test
    void theSameQuestionsAskedAgainInALaterRoundOfACallAreAFormOfTheirOwn() {
        // A form's key is worked out from what it asks, not its intro: re-asked with only the intro changed (an
        // answer that was no folder), the same key was the same form, given the answer just refused again.
        final Questions questions = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("a1", "Here")));
        final ToolCallContext context = questions.context();
        final Map<String, Consent.OpenQuestion> asked = Map.of("Events", new Consent.OpenQuestion("Where Events goes",
                List.of("Here"), "Another folder", "The folder"));

        consent.chooseOrTypeEach(CALL, context, "a_tool", "Where each goes.", asked);
        consent.chooseOrTypeEach(CALL, context, "a_tool", "Where each goes, again.", asked, 1);
        consent.chooseOrTypeEach(CALL, context, "a_tool", "Not a folder. Where each goes.", asked, 2);
        consent.chooseOrTypeEach(CALL, context, "a_tool", "Not a folder. Where each goes.", asked, 3);

        assertThat(questions.callIds.get(1)).as("round 1 is the form as first asked")
                .isEqualTo(questions.callIds.get(0));
        assertThat(questions.callIds.subList(1, 4)).doesNotHaveDuplicates();
    }

    @Test
    void openQuestionsGiveBackTheChoiceAndTheTypedTextBoth() {
        final Map<String, Object> content = new LinkedHashMap<>();
        content.put("a1", "Header 'Environment'");
        content.put("a1" + Consent.TYPED_SUFFIX, " Production ");
        content.put("a2" + Consent.TYPED_SUFFIX, "web01");
        final Questions questions = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, content));
        final Map<String, Consent.OpenQuestion> asked = new LinkedHashMap<>();
        asked.put("System/Environment", new Consent.OpenQuestion("System/Environment",
                List.of("Header 'Environment'"), "Another value", "Another value, or for parts without it"));
        // A question with no option of its own: only another value, typed.
        asked.put("Device/HostName", new Consent.OpenQuestion("Device/HostName", List.of(), "Another value",
                "The device's host name"));

        final Map<String, Consent.OpenAnswer> answers = consent.chooseAndTypeEach(CALL, questions.context(),
                "a_tool", "Where each value comes from.", asked).orElseThrow();

        assertThat(answers).containsEntry("System/Environment",
                        new Consent.OpenAnswer("Header 'Environment'", "Production"))
                .containsEntry("Device/HostName", new Consent.OpenAnswer("Another value", "web01"));
        // chooseOrTypeEach gives the typed text where there is one, as before.
        assertThat(consent.chooseOrTypeEach(CALL, questions.context(), "a_tool", "Where each value comes from.",
                asked).orElseThrow()).containsEntry("System/Environment", "Production");
        // Without forms, nothing.
        assertThat(consent.chooseAndTypeEach(CALL, textOnly(), "a_tool", "Where each value comes from.", asked))
                .isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void anOpenQuestionIsATitledChoiceWithItsTypedBoxTiedToTheOptionsShowingIt() {
        // Each option a titled choice (oneOf) with a reason, where it comes from and its bare value; the typed box
        // names its choice field and the options that show it; the question a short tab label and a fuller description
        // (forms are paged).
        final Questions questions = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("a1",
                "'Prod' (suggested)")));
        final Map<String, Consent.OpenQuestion> asked = new LinkedHashMap<>();
        // A question of a set at least one of which is answered, one option taking optional typed text (a fallback).
        asked.put("System/Environment", new Consent.OpenQuestion("Environment", List.of("Header 'Env'",
                "'Prod' (suggested)", Consent.LEAVE_OUT), "Another value", "Type another environment", Map.of(
                "Header 'Env'", new Consent.OptionNote(null, "header", null),
                "'Prod' (suggested)", new Consent.OptionNote("Most sources are production", "suggested", "Prod")),
                List.of("Header 'Env'"), "Which environment the source system runs in.", "System"));
        // An existing caller's question: no notes, its box shown for its other answer only.
        asked.put("Events", new Consent.OpenQuestion("Where Events goes", List.of("Here"), "Another folder",
                "The folder"));

        final Map<String, Consent.OpenAnswer> answers = consent.chooseAndTypeEach(CALL, questions.context(),
                "a_tool", "Where each value comes from.", asked).orElseThrow();

        assertThat(answers).containsEntry("System/Environment", new Consent.OpenAnswer("'Prod' (suggested)", ""));
        final Map<String, Object> properties = (Map<String, Object>) questions.forms.getFirst().get("properties");
        final Map<String, Object> choice = (Map<String, Object>) properties.get("a1");
        assertThat(choice).containsEntry("title", "Environment")
                .containsEntry("description", "Which environment the source system runs in.")
                .containsEntry("default", "Header 'Env'")
                .containsEntry(Consent.AT_LEAST_ONE, "System")
                .containsEntry(Consent.LEAVE_OUT_KEY, Consent.LEAVE_OUT)
                .doesNotContainKey("enum");
        assertThat((List<Map<String, Object>>) choice.get("oneOf")).containsExactly(
                Map.of("const", "Header 'Env'", "title", "Header 'Env'", Consent.SOURCE, "header"),
                Map.of("const", "'Prod' (suggested)", "title", "'Prod' (suggested)", "description",
                        "Most sources are production", Consent.SOURCE, "suggested", Consent.VALUE, "Prod"),
                Map.of("const", Consent.LEAVE_OUT, "title", Consent.LEAVE_OUT),
                Map.of("const", "Another value", "title", "Another value"));
        // The header's typed text is its fallback, optional: only another value needs it.
        assertThat((Map<String, Object>) properties.get("a1" + Consent.TYPED_SUFFIX))
                .containsEntry("title", "Type another environment")
                .containsEntry(Consent.TYPED_FOR, Map.of("field", "a1", "options", List.of("Another value",
                        "Header 'Env'"), "required_for", List.of("Another value")));
        final Map<String, Object> plain = (Map<String, Object>) properties.get("a2");
        assertThat(plain).doesNotContainKey("description").doesNotContainKey(Consent.AT_LEAST_ONE);
        assertThat((List<Map<String, Object>>) plain.get("oneOf")).extracting(option -> option.get("const"))
                .containsExactly("Here", "Another folder");
        assertThat((Map<String, Object>) properties.get("a2" + Consent.TYPED_SUFFIX))
                .containsEntry(Consent.TYPED_FOR, Map.of("field", "a2", "options", List.of("Another folder")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theUsersOwnAnswerIsALastOptionRevealingItsTypedBox() {
        // Never a text box standing alone under the options; a last option shows it, as the EventSource forms' "Another
        // value" does.
        final Questions answered = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("answer",
                Consent.ANOTHER_ANSWER, "answer" + Consent.TYPED_SUFFIX, " Drop A ")));
        assertThat(consent.answer(CALL, answered.context(), "a_tool", "Review them.", "Accept all 3?",
                List.of("Accept all 3"))).contains("Drop A");
        final Map<String, Object> properties = (Map<String, Object>) answered.forms.getFirst().get("properties");
        assertThat((Map<String, Object>) properties.get("answer")).doesNotContainKey("examples")
                .containsEntry("default", "Accept all 3");
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) properties.get("answer")).get("oneOf"))
                .extracting(option -> option.get("const")).containsExactly("Accept all 3", Consent.ANOTHER_ANSWER);
        assertThat((Map<String, Object>) properties.get("answer" + Consent.TYPED_SUFFIX))
                .containsEntry(Consent.TYPED_FOR, Map.of("field", "answer", "options", List.of(
                        Consent.ANOTHER_ANSWER)));
        assertThat((Map<String, Object>) properties.get("answer" + Consent.TYPED_SUFFIX))
                .containsEntry(Consent.PLACEHOLDER, "Another answer");
        // Its last option saying what the answer is.
        final Questions dated = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("answer",
                "Another date", "answer" + Consent.TYPED_SUFFIX, "2026-12-01")));
        assertThat(consent.answer(CALL, dated.context(), "a_tool", "When?", "From date", "2026-12-18",
                new Consent.Another("Another date", "yyyy-MM-dd (another date)"))).contains("2026-12-01");
        assertThat((Map<String, Object>) ((Map<String, Object>) dated.forms.getFirst().get("properties"))
                .get("answer" + Consent.TYPED_SUFFIX)).containsEntry(Consent.PLACEHOLDER, "yyyy-MM-dd (another date)")
                .containsEntry(Consent.TYPED_FOR, Map.of("field", "answer", "options", List.of("Another date")));
        // A suggested answer chosen, or a client sending the user's words in the choice itself.
        assertThat(consent.answer(CALL, new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("answer",
                "Accept all 3"))).context(), "a_tool", "Review them.", "Accept all 3?", List.of("Accept all 3")))
                .contains("Accept all 3");
        assertThat(consent.answer(CALL, new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("answer",
                "Drop B"))).context(), "a_tool", "Review them.", "Accept all 3?", List.of("Accept all 3")))
                .contains("Drop B");

        // A request's suggested answer: the same shape, the typed text its value when the last option is chosen.
        final Consent.Request request = Consent.Request.confirmation("catalogue_event_types", "Accept all 2",
                Map.of()).withSuggested("amendments", "Your answer", "Accept all 2 event types");
        final Questions typed = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("amendments",
                Consent.ANOTHER_ANSWER, "amendments" + Consent.TYPED_SUFFIX, "Leave out A")));
        final ToolCallContext typedContext = typed.context();
        required(CALL, typedContext, request);
        assertThat(consent.edited(typedContext, "amendments", "Accept all 2 event types")).isEqualTo("Leave out A");
        final Map<String, Object> fields = (Map<String, Object>) typed.forms.getFirst().get("properties");
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) fields.get("amendments")).get("oneOf"))
                .extracting(option -> option.get("const"))
                .containsExactly("Accept all 2 event types", Consent.ANOTHER_ANSWER);
        assertThat((Map<String, Object>) fields.get("amendments" + Consent.TYPED_SUFFIX))
                .containsEntry(Consent.TYPED_FOR, Map.of("field", "amendments", "options", List.of(
                        Consent.ANOTHER_ANSWER)));
        final Questions accepted = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("amendments",
                "Accept all 2 event types")));
        final ToolCallContext acceptedContext = accepted.context();
        required(CALL, acceptedContext, request);
        assertThat(consent.edited(acceptedContext, "amendments", "x")).isEqualTo("Accept all 2 event types");
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyTextBoxCarriesAPlaceholderItsExampleFirstThenWhatItIsFor() {
        // A placeholder on every text box of every form, a clear example first and what the box is for in brackets
        // after it, else what it is for alone.
        final Questions questions = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("a1",
                "Header 'Version'")));
        final Map<String, Consent.OpenQuestion> asked = new LinkedHashMap<>();
        // Given by the caller.
        asked.put("Generator", new Consent.OpenQuestion("Generator", List.of("Header 'Version'"), "Another value",
                "Type the generator for parts without the header, or another generator")
                .withPlaceholder("Office 365 API v1.0 (written where the Version header is missing)"));
        // Not given: an option's bare value its example, the box's title its purpose.
        asked.put("System/Environment", new Consent.OpenQuestion("Environment", List.of("'Prod' (suggested)"),
                "Another value", "Type another environment", Map.of("'Prod' (suggested)",
                        new Consent.OptionNote(null, "suggested", "Prod")), List.of(), null, null));
        // No example: its purpose alone.
        asked.put("Events", new Consent.OpenQuestion("Where Events goes", List.of("Here"), "Another folder",
                "The folder"));

        consent.chooseAndTypeEach(CALL, questions.context(), "a_tool", "Where each value comes from.", asked);

        final Map<String, Object> properties = (Map<String, Object>) questions.forms.getFirst().get("properties");
        assertThat((Map<String, Object>) properties.get("a1" + Consent.TYPED_SUFFIX)).containsEntry(
                Consent.PLACEHOLDER, "Office 365 API v1.0 (written where the Version header is missing)");
        assertThat((Map<String, Object>) properties.get("a2" + Consent.TYPED_SUFFIX)).containsEntry(
                Consent.PLACEHOLDER, "Prod (another environment)");
        assertThat((Map<String, Object>) properties.get("a3" + Consent.TYPED_SUFFIX)).containsEntry(
                Consent.PLACEHOLDER, "The folder");
        // A choice has none.
        assertThat((Map<String, Object>) properties.get("a1")).doesNotContainKey(Consent.PLACEHOLDER);

        // A value to correct: its proposal the example; a suggested answer's box: what the caller gives.
        final Questions edited = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("name",
                "ACME-FW-V1.0")));
        required(CALL, edited.context(), Consent.Request.confirmation("create_feed", "Create feed", Map.of())
                .withEditable("name", "Feed name", "ACME-FW-V1.0"));
        assertThat((Map<String, Object>) ((Map<String, Object>) edited.forms.getFirst().get("properties"))
                .get("name")).containsEntry(Consent.PLACEHOLDER, "ACME-FW-V1.0 (feed name)");
        final Questions amended = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("amendments",
                "Accept all 2 event types")));
        required(CALL, amended.context(), Consent.Request.confirmation("catalogue_event_types", "Accept all 2",
                Map.of()).withSuggested("amendments", "Your answer", "Accept all 2 event types")
                .withPlaceholder("amendments", "Rename Send-Send to Send-Mail (your changes)"));
        assertThat((Map<String, Object>) ((Map<String, Object>) amended.forms.getFirst().get("properties"))
                .get("amendments" + Consent.TYPED_SUFFIX)).containsEntry(Consent.PLACEHOLDER,
                "Rename Send-Send to Send-Mail (your changes)");

        // A question answered with a suggestion or in the user's own words; a list's free-text box.
        final Questions answered = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("answer",
                "Accept")));
        consent.answer(CALL, answered.context(), "a_tool", "Review them.", "Accept?", "Accept");
        assertThat((Map<String, Object>) ((Map<String, Object>) answered.forms.getFirst().get("properties"))
                .get("answer" + Consent.TYPED_SUFFIX)).containsEntry(Consent.PLACEHOLDER, "Another answer");
        final Questions picking = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("picked",
                List.of("a"), "text", "Messaging")));
        consent.pick(CALL, picking.context(), "a_tool", "Pick", "Which?", Map.of("a", "A"), "Group name", null,
                "Messaging (the source type group's name)");
        assertThat((Map<String, Object>) ((Map<String, Object>) picking.forms.getFirst().get("properties"))
                .get("text")).containsEntry(Consent.PLACEHOLDER, "Messaging (the source type group's name)");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anOpenQuestionsTargetsAreAChoiceShownWithItsTypedBoxForItsOtherAnswer() {
        // One "Another value" for Device, with which of its values it is chosen beside the typed box, in place of an
        // option typing each.
        final Map<String, Object> content = new LinkedHashMap<>();
        content.put("a1", "Another value");
        content.put("a1" + Consent.TYPED_SUFFIX, "Office 365");
        content.put("a1" + Consent.TARGET_SUFFIX, "Device/Name");
        // Another question's target sent by a client: none to choose, so none read.
        content.put("a2" + Consent.TARGET_SUFFIX, "Device/Name");
        final Questions questions = new Questions(new ElicitResult(ElicitResult.Action.ACCEPT, content));
        final Map<String, String> labels = new LinkedHashMap<>();
        labels.put("Device/HostName", "HostName");
        labels.put("Device/Name", "Name");
        final Map<String, Consent.OpenQuestion> asked = new LinkedHashMap<>();
        asked.put("Device", new Consent.OpenQuestion("Device", List.of(), "Another value", "Type the value",
                Map.of(), List.of(), null, "Device", new Consent.Targets("Which Device value it is", labels)));
        asked.put("Events", new Consent.OpenQuestion("Where Events goes", List.of("Here"), "Another folder",
                "The folder"));

        final Map<String, Consent.OpenAnswer> answers = consent.chooseAndTypeEach(CALL, questions.context(),
                "a_tool", "Where each value comes from.", asked).orElseThrow();

        assertThat(answers).containsEntry("Device", new Consent.OpenAnswer("Another value", "Office 365",
                "Device/Name")).containsEntry("Events", new Consent.OpenAnswer("Here", ""));
        final Map<String, Object> properties = (Map<String, Object>) questions.forms.getFirst().get("properties");
        // Not required: a client not showing it sends the proposal, or nothing.
        assertThat((List<String>) questions.forms.getFirst().get("required")).containsExactly("a1", "a2");
        assertThat((Map<String, Object>) properties.get("a1" + Consent.TARGET_SUFFIX)).isEqualTo(Map.of(
                "type", "string",
                "title", "Which Device value it is",
                "default", "Device/HostName",
                "oneOf", List.of(Map.of("const", "Device/HostName", "title", "HostName"),
                        Map.of("const", "Device/Name", "title", "Name")),
                Consent.TYPED_FOR, Map.of("field", "a1", "options", List.of("Another value"), "required_for",
                        List.of("Another value"))));
        assertThat(properties).doesNotContainKey("a2" + Consent.TARGET_SUFFIX);

        // None chosen, or one not offered: the first.
        content.remove("a1" + Consent.TARGET_SUFFIX);
        assertThat(consent.chooseAndTypeEach(CALL, new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                content)).context(), "a_tool", "Where each value comes from, again.", asked).orElseThrow()
                .get("Device").target()).isEqualTo("Device/HostName");
        content.put("a1" + Consent.TARGET_SUFFIX, "System/Name");
        assertThat(consent.chooseAndTypeEach(CALL, new Questions(new ElicitResult(ElicitResult.Action.ACCEPT,
                content)).context(), "a_tool", "Where each value comes from, once more.", asked).orElseThrow()
                .get("Device").target()).isEqualTo("Device/HostName");
    }

    @Test
    void valuesToEditTooManyForAFormAreShownInTheChatThenConfirmedInOneShortForm() {
        // A new version's names, a field each: past what a form holds, the form was never shown and the call could
        // never go on.
        Consent.Request request = Consent.Request.confirmation("copy_pipeline", "Copy pipeline 'P' as 'P V2.0'",
                Map.of("build", "b"));
        for (int i = 1; i <= ElicitationSchema.MAX_FIELDS + 5; i++) {
            request = request.withEditable("doc" + i, "Copy of XSLT " + i, "XSLT " + i + " V2.0");
        }
        final Consent.Request many = request;
        final Questions user = Questions.strict(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true)));

        // Shown first, as every form's detail is: the call stops with them.
        final Map<String, Object> shown = showing(() -> consent.require(CALL, user.context(), many));

        assertThat(user.forms).as("nothing asked before the values are shown").isEmpty();
        assertThat(shown.get("table")).asString().contains("- **Build:** b", "- **Values proposed:**",
                "  - **Copy of XSLT 1:** XSLT 1 V2.0", "  - **Copy of XSLT 25:** XSLT 25 V2.0")
                .doesNotContain("shown_id");
        assertThat(shown.get("hint")).asString().contains("again with the same arguments", "too many to edit in "
                                                                                           + "one form");
        // Other values are not what was shown: shown again, and nothing asked.
        final Consent.Request other = many.withEditable("doc1", "Copy of XSLT 1", "XSLT 1 V3.0");
        assertThat(showing(() -> consent.require(CALL, user.context(), other)).get("table")).asString()
                .contains("XSLT 1 V3.0");
        assertThat(user.forms).isEmpty();

        // The same call again, with the values shown: confirmed in one short form, no argument passed back.
        consent.require(CALL, user.context(), many);

        assertThat(user.forms).singleElement().satisfies(form -> assertThat(asMap(form.get("properties")))
                .containsOnlyKeys("value"));
        assertThat(user.intros).containsExactly("Copy pipeline 'P' as 'P V2.0'\n" + Consent.DETAILS_ABOVE);
        // The values stand as proposed.
        assertThat(consent.changes(user.context())).isEmpty();
    }

    @Test
    void aConfirmationTheClientCantShowIsRefusedNotConfirmedInTheChat() {
        // A confirmation is given only in a form: the agent can't approve for the user. The refusal says why the form
        // wasn't shown, not that no form can be shown here.
        final Questions client = Questions.refusing();
        final Consent.Request request = Consent.Request.confirmation("create_feed", "Create feed A", Map.of(
                "feed name", "A")).withEditable("name", "Feed name", "A");

        final String refused = refusal(() -> required(CALL, client.context(), request));

        assertThat(refused).startsWith("The client couldn't show the form, so the user wasn't asked to agree and "
                                       + "nothing was done")
                .contains("Create feed A", "given only in a form, not in the chat")
                .doesNotContain("confirmed_in_chat");
        // The same call again is refused again: nothing passed back grants it.
        assertThat(refusal(() -> required(withArg("confirmed_in_chat", "anything"), client.context(),
                request))).contains("given only in a form");
        Mockito.verify(auditLog, Mockito.never()).processed(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.anyString(), Mockito.anyString(), Mockito.eq(true));
    }

    @Test
    void aFormThatCantBeShownLetsTheNextCallTakeTheUsersChatAnswer() {
        // Otherwise a scope form too large to show, the agent told to ask in the chat and pass the answer, and the
        // answer refused (forms can be shown in the session), would ask again, for ever.
        final Questions user = Questions.strict(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("choice", "A")));
        final List<String> manyOptions = IntStream.range(0, 400)
                .mapToObj(i -> "System/Indexes/Department " + i + "/Some long folder name/Index " + i)
                .toList();
        assertThat(consent.takesChatAnswer(user.context(), "get_field_conventions", "Which index?")).isFalse();

        assertThat(consent.choose(CALL, user.context(), "get_field_conventions", "Which index?", manyOptions,
                null)).isEmpty();

        assertThat(consent.takesChatAnswer(user.context(), "get_field_conventions", "Which index?")).isTrue();
        assertThat(consent.whyInChat(user.context(), "get_field_conventions", "Which index?"))
                .isEqualTo("The form was too large to show (its form is too large)");
        // Another question, tool or session isn't.
        assertThat(consent.takesChatAnswer(user.context(), "get_field_conventions", "Which backend?")).isFalse();
        assertThat(consent.takesChatAnswer(user.context(), "create_feed", "Which index?")).isFalse();
        assertThat(consent.takesChatAnswer(ToolCallContext.builder(ToolSession.chat(3)).userQuestions(user)
                .build(), "get_field_conventions", "Which index?")).isFalse();
        // Where no form can be shown at all, the chat's answer is the user's, as before.
        assertThat(consent.takesChatAnswer(textOnly(), "create_feed", "Which index?")).isTrue();
        assertThat(consent.whyInChat(textOnly(), "create_feed", "Which index?"))
                .isEqualTo("No form can be shown in this session now");
        // A form shown for the question since: asked in forms again.
        assertThat(consent.choose(CALL, user.context(), "get_field_conventions", "Which index?", List.of("A", "B"),
                null)).contains("A");
        assertThat(consent.takesChatAnswer(user.context(), "get_field_conventions", "Which index?")).isFalse();
    }

    @Test
    void aFormTheClientCantShowIsLeftToTheChatRatherThanRefusingTheCall() {
        // Over /mcp, a client answering a form with an error must not have the call refused and every call after ask it
        // again.
        final Questions client = Questions.refusing();

        assertThat(consent.choose(CALL, client.context(), "build_translation_xslt", "Where?", List.of("A", "B"),
                "Where do the Events go?")).isEmpty();

        assertThat(consent.takesChatAnswer(client.context(), "build_translation_xslt", "Where do the Events go?"))
                .isTrue();
        assertThat(consent.whyInChat(client.context(), "build_translation_xslt", "Where do the Events go?"))
                .isEqualTo("The client couldn't show the form");
    }

    @Test
    void manyOptionsArePickedInOneListNoneTickedToStart() {
        final Map<String, String> options = new LinkedHashMap<>();
        IntStream.rangeClosed(1, 65).forEach(i -> options.put("Source type " + i, "about 1% of the records "
                                                                                 + "read; json"));
        final Questions user = Questions.strict(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of(
                "picked", List.of("Source type 9", "Source type 2", "Not offered"), "text", " Group ")));

        final Optional<Consent.Picked> picked = consent.pick(CALL, user.context(), "record_source_types",
                "Which go in the group?", "Source types to put in the group", options, "What is it called?",
                "Suggested");

        assertThat(picked).contains(new Consent.Picked(List.of("Source type 2", "Source type 9"), "Group"));
        final Map<String, Object> properties = asMap(user.forms.getFirst().get("properties"));
        assertThat(properties).containsOnlyKeys("picked", "text");
        final Map<String, Object> list = asMap(properties.get("picked"));
        assertThat(list).containsEntry("type", "array").containsEntry("default", List.of());
        assertThat(asMap(list.get("items")).get("optionDescriptions")).asList().hasSize(65)
                .first().isEqualTo("about 1% of the records read; json");
        assertThat(asMap(properties.get("text"))).containsEntry("default", "Suggested");
    }

    @Test
    void aListInAFormsMessageIsItsFirstLinesAndHowManyMore() {
        final List<String> lines = IntStream.rangeClosed(1, 65).mapToObj(i -> "Row " + i).toList();

        assertThat(Consent.firstLines(lines, "all are in the table shown in the chat"))
                .isEqualTo("Row 1\nRow 2\nRow 3\nRow 4\nRow 5\nAnd 60 more (all are in the table shown in the "
                           + "chat).");
        assertThat(Consent.firstLines(lines.subList(0, 2), "x")).isEqualTo("Row 1\nRow 2");
    }

    // choose keys its form on its question and its options: keyed on its question only, the same question asked again
    // with other options would be given the first's answer back, which isn't one of its options. chooseEach puts each
    // question's options in its key; choose does too.
    @Test
    void aChoiceOfOtherOptionsIsAnotherFormAsAChoiceOfEachIs() {
        final Replaying questions = new Replaying();
        final ToolCallContext context = questions.context();
        final ToolCall call = new ToolCall("call-1", "a_tool", "{}");
        final String question = "Which zone does the source write its times in?";

        final Optional<String> first = consent.choose(call, context, "a_tool", question,
                List.of("Europe/London", "UTC"), null);
        final Optional<String> second = consent.choose(call, context, "a_tool", question,
                List.of("field:tz", "UTC"), null);
        consent.chooseEach(call, context, "a_tool", "Zones.", Map.of("zone",
                new Consent.Question(question, List.of("Europe/London", "UTC"))));
        consent.chooseEach(call, context, "a_tool", "Zones.", Map.of("zone",
                new Consent.Question(question, List.of("field:tz", "UTC"))));

        assertThat(first).contains("Europe/London");
        assertThat(questions.callIds.get(3)).as("chooseEach: other options, another form")
                .isNotEqualTo(questions.callIds.get(2));
        assertThat(questions.callIds.get(1)).as("choose: other options, another form")
                .isNotEqualTo(questions.callIds.get(0));
        assertThat(second).as("the second choice's answer: one of its own options").contains("field:tz");
    }

    // formDigest must not join the parts with String.valueOf, or ["Stop, then read more"] and ["Stop", "then read
    // more"] are one form, the second given the first's answer.
    @Test
    void suggestedAnswersHoldingTheListSeparatorAreAnotherFormThanTheSameWordsSplit() {
        final Replaying questions = new Replaying();
        final ToolCallContext context = questions.context();
        final ToolCall call = new ToolCall("call-1", "a_tool", "{}");

        consent.answer(call, context, "a_tool", "Intro", "How far?", List.of("Stop, then read more"));
        consent.answer(call, context, "a_tool", "Intro", "How far?", List.of("Stop", "then read more"));
        consent.chooseEach(call, context, "a_tool", "Zones.", Map.of("zone",
                new Consent.Question("Which zone?", List.of("UTC, then local"))));
        consent.chooseEach(call, context, "a_tool", "Zones.", Map.of("zone",
                new Consent.Question("Which zone?", List.of("UTC", "then local"))));

        assertThat(questions.callIds.get(1)).as("answer").isNotEqualTo(questions.callIds.get(0));
        assertThat(questions.callIds.get(3)).as("chooseEach").isNotEqualTo(questions.callIds.get(2));
    }

    // A form whose items hold no ", " keeps the key it had before the change, so a form answered before it is still
    // given its answer when the call is made again after it.
    @Test
    void aFormWithNoSeparatorInItsItemsKeepsItsKey() {
        final Replaying questions = new Replaying();
        final ToolCallContext context = questions.context();
        final ToolCall call = new ToolCall("call-1", "a_tool", "{}");
        final List<String> suggested = List.of("Stop", "Read more");

        consent.answer(call, context, "a_tool", "Intro", "How far?", suggested);
        consent.chooseEach(call, context, "a_tool", "Zones.", Map.of("zone",
                new Consent.Question("Which zone?", List.of("Europe/London", "UTC"))));

        final String before = XsltCode.sha256("a_tool\nHow far?\n" + suggested).substring(0, 16);
        assertThat(questions.callIds.get(0)).endsWith("answer-" + before);
        final String chosenBefore = XsltCode.sha256("a_tool\n[zone]\n[Which zone?=[Europe/London, UTC]]")
                .substring(0, 16);
        assertThat(questions.callIds.get(1)).endsWith("choices-" + chosenBefore);
    }

    // The same choice asked again (the call made again once it is answered) is the same form, given its answer.
    @Test
    void theSameChoiceAskedAgainIsTheSameForm() {
        final Replaying questions = new Replaying();
        final ToolCallContext context = questions.context();
        final ToolCall call = new ToolCall("call-1", "a_tool", "{}");
        final String question = "Which zone does the source write its times in?";

        consent.choose(call, context, "a_tool", question, List.of("Europe/London", "UTC"), null);
        consent.choose(call, context, "a_tool", question, List.of("Europe/London", "UTC"), null);

        assertThat(questions.callIds.get(1)).isEqualTo(questions.callIds.get(0));
    }

    // The refusal's message.
    private static String refusal(final Runnable call) {
        try {
            call.run();
        } catch (final ToolRefusal e) {
            return e.getMessage();
        }
        throw new AssertionError("Not refused");
    }

    // What the agent is told by a call that asks the user: the refusal it is given (as the tool's result), else
    // the answer.
    private static String toldTheAgent(final Supplier<Object> ask) {
        try {
            return "answered: " + ask.get();
        } catch (final ToolRefusal e) {
            return e.getMessage();
        }
    }

    private static ToolCall withArg(final String name, final String value) {
        return new ToolCall(CALL.id(), CALL.name(), "{\"" + name + "\": \"" + value + "\"}");
    }

    private static ToolCall inBuild(final String id, final String build) {
        return new ToolCall(id, CALL.name(), "{\"build\": \"" + build + "\"}");
    }

    private static ToolSession mcp(final String id) {
        return new ToolSession(ToolSession.Kind.MCP, id, new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT,
                "A test client"));
    }

    private static Consent.Request confirmation() {
        return Consent.Request.confirmation("create_feed", "Create feed A", Map.of("feed name", "A"));
    }

    private static ToolCallContext textOnly() {
        return textOnly(SESSION);
    }

    private static ToolCallContext textOnly(final ToolSession session) {
        return ToolCallContext.builder(session).userQuestions(UserQuestions.NONE).build();
    }

    // Answers every form with the same answer, and keeps what was asked.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(final Object value) {
        return (Map<String, Object>) value;
    }

    // Requires as a client over /mcp does: where the call stops to show the details first, it is made again.
    private void required(final ToolCall call, final ToolCallContext context, final Consent.Request request) {
        try {
            consent.require(call, context, request);
        } catch (final NeedsShowing shown) {
            consent.require(call, context, request);
        }
    }

    // The needs_showing result a call stopped with to show a form's details first.
    private static Map<String, Object> showing(final Runnable call) {
        try {
            call.run();
        } catch (final NeedsShowing stop) {
            return stop.result();
        }
        throw new AssertionError("Not stopped to show the details first");
    }

    private static final class Questions implements UserQuestions {

        private final ElicitResult answer;
        // Fails a test given a form Stroom couldn't show.
        private final boolean strict;
        // Answers as a client that can't show the form does.
        private final boolean refuses;
        private final List<String> intros = new ArrayList<>();
        private final List<String> callIds = new ArrayList<>();
        private final List<Map<String, Object>> forms = new ArrayList<>();

        private Questions(final ElicitResult answer) {
            this(answer, false, false);
        }

        private Questions(final ElicitResult answer, final boolean strict, final boolean refuses) {
            this.answer = answer;
            this.strict = strict;
            this.refuses = refuses;
        }

        // Answers every form so, and fails the test given one too large to show.
        private static Questions strict(final ElicitResult answer) {
            return new Questions(answer, true, false);
        }

        // A client that answers every form with an error.
        private static Questions refusing() {
            return new Questions(null, false, true);
        }

        private ToolCallContext context() {
            return context(SESSION);
        }

        private ToolCallContext context(final ToolSession session) {
            return ToolCallContext.builder(session).userQuestions(this).build();
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            if (strict) {
                assertThat(ElicitationSchema.check(intro, form)).as("a form too large to show: %s", intro).isNull();
            }
            if (refuses) {
                throw new ToolRefusal(ElicitationSchema.cannotShow("the client said: no"));
            }
            intros.add(intro);
            callIds.add(callId);
            forms.add(form);
            return Optional.ofNullable(answer).orElseThrow();
        }
    }


    // Stroom AI's chat, while the user watches it: what a call shows is shown once for it (as McpElicitations keeps
    // it), and a form waits for its answer the first time it is asked, the call made again with it.
    private static final class ChatShowing implements UserQuestions {

        private final ElicitResult answer;
        private final boolean shows;
        private final List<String> shown = new ArrayList<>();
        private final List<String> shownIds = new ArrayList<>();
        private final List<String> intros = new ArrayList<>();
        private final List<Map<String, Object>> forms = new ArrayList<>();
        private final List<String> waited = new ArrayList<>();
        private boolean waits = true;

        private ChatShowing(final ElicitResult answer) {
            this(answer, true);
        }

        private ChatShowing(final ElicitResult answer, final boolean shows) {
            this.answer = answer;
            this.shows = shows;
        }

        private ToolCallContext context() {
            return ToolCallContext.builder(ToolSession.chat(7)).userQuestions(this).build();
        }

        // As context(), its forms answered at once.
        private ToolCallContext answered() {
            waits = false;
            return context();
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public boolean canShow() {
            return true;
        }

        @Override
        public boolean show(final String toolName, final String callId, final String key, final String markdown) {
            if (!shows) {
                return false;
            }
            final String id = UserQuestions.formCallId(callId, key);
            if (!shownIds.contains(id)) {
                shownIds.add(id);
                shown.add(markdown);
            }
            return true;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            intros.add(intro);
            forms.add(form);
            if (waits && !waited.contains(callId)) {
                waited.add(callId);
                throw new AiChatRunManager.WaitingForUserException("waiting");
            }
            return answer;
        }
    }


    // A chat as McpElicitations has it: a form id asked again is given the answer stored under it, without the
    // user seeing the form; a new id is answered by a user choosing each field's first option.
    private static final class Replaying implements UserQuestions {

        private final Map<String, ElicitResult> stored = new HashMap<>();
        private final List<String> callIds = new ArrayList<>();

        private ToolCallContext context() {
            return ToolCallContext.builder(SESSION).userQuestions(this).build();
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            callIds.add(callId);
            return stored.computeIfAbsent(callId, id -> new ElicitResult(ElicitResult.Action.ACCEPT,
                    firstOptions(form)));
        }

        // Each field's first option (enum) or suggested answer (examples).
        private static Map<String, Object> firstOptions(final Map<String, Object> form) {
            final Map<String, Object> answer = new HashMap<>();
            ((Map<?, ?>) form.get("properties")).forEach((key, field) -> {
                final Map<?, ?> spec = (Map<?, ?>) field;
                final Object options = spec.containsKey("enum")
                        ? spec.get("enum")
                        : spec.containsKey("oneOf")
                                ? ((List<?>) spec.get("oneOf")).stream().map(one -> ((Map<?, ?>) one).get("const"))
                                        .toList()
                                : spec.get("examples");
                if (options instanceof final List<?> list && !list.isEmpty()) {
                    answer.put(String.valueOf(key), list.getFirst());
                }
            });
            return answer;
        }
    }
}
