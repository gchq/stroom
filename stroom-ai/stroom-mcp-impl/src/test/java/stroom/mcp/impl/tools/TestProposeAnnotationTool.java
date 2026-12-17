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
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.annotation.shared.AbstractAnnotationChange;
import stroom.annotation.shared.AddAnnotationTable;
import stroom.annotation.shared.AddTag;
import stroom.annotation.shared.Annotation;
import stroom.annotation.shared.AnnotationEntry;
import stroom.annotation.shared.AnnotationEntryType;
import stroom.annotation.shared.ChangeComment;
import stroom.annotation.shared.CreateAnnotationRequest;
import stroom.annotation.shared.EventId;
import stroom.annotation.shared.LinkEvents;
import stroom.annotation.shared.SetTag;
import stroom.annotation.shared.StringEntryValue;
import stroom.util.json.JsonUtil;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

class TestProposeAnnotationTool {

    // A query's results: two events of jsmith's, and a row with no event.
    private static final String RESULTS = """
            EventTime,UserId,Action,StreamId,EventId
            2026-11-20T22:00:00.000Z,jsmith,Archive,7,1
            2026-11-20T22:05:30.000Z,jsmith,Upload,7,2
            2026-11-20T22:07:00.000Z,jsmith,Logoff,,
            """;
    private static final String TABLE = "/outputs/results.csv";

    @TempDir
    Path tempDir;

    private AnnotationWorld world;
    private final AtomicLong now = new AtomicLong(1_000_000L);
    private ProposeAnnotationTool tool;

    @BeforeEach
    void setUp() {
        world = new AnnotationWorld(tempDir);
        world.table(TABLE, RESULTS);
        tool = new ProposeAnnotationTool(world.access, new Consent(() -> Mockito.mock(AiAuditLog.class)),
                new AnnotationProposals(now::get));
    }

    @Test
    void aNewCaseIsSummarisedThenApprovedInAFormBoundToTheSummary() {
        final Annotation made = Annotation.builder().uuid("new").name("jsmith leaver").id(2147L).build();
        Mockito.when(world.access.create(any())).thenReturn(made);
        Mockito.when(world.access.linkedEvents(made)).thenReturn(List.of(new EventId(7L, 1L), new EventId(7L, 2L)));
        final String arguments = """
                {"title": "jsmith leaver", "subject": "jsmith", "status": "open",
                 "rows": {"path": "/outputs/results.csv", "select": ["EventTime", "Action"]},
                 "comment": "Archive then upload at 2026-11-20T22:05:30Z, 5 minutes apart (rows above)."}""";

        // First the summary, for the chat: nothing asked, nothing written.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of(ProposeAnnotationTool.CHANGES,
                ProposeAnnotationTool.APPROVE));
        final Map<String, Object> shown = json(call(arguments, world.mcp(user)));
        assertThat(shown).containsEntry("status", ProposeAnnotationTool.NEEDS_SHOWING);
        final String summary = (String) shown.get("table");
        assertThat(summary)
                .startsWith("## New annotation: 'jsmith leaver'\n\n- Subject: jsmith\n- Status: Open\n")
                // The table's own column names, in the order picked; the times as the user sees them.
                .contains("### Rows: 3 (of 3 matching in /outputs/results.csv)\n\n| EventTime | Action |\n"
                          + "| --- | --- |\n| 2026-11-21 09:00 | Archive |\n| 2026-11-21 09:05 | Upload |\n"
                          + "| 2026-11-21 09:07 | Logoff |\n")
                // Read from the whole rows, though StreamId and EventId aren't picked.
                .contains("### Events to link: 2\n\n1 row gives no event.")
                .contains("### Comment, as it will be written\n\n> Archive then upload at 2026-11-21 09:05, 5 "
                          + "minutes apart (rows above).")
                .endsWith("Times are in the user's preferences: yyyy-MM-dd HH:mm, in Australia/Canberra (+11:00). "
                          + "Nothing is written until the user approves.");
        assertThat(user.shown()).isEmpty();
        Mockito.verify(world.access, Mockito.never()).create(any());

        // Then the form: a short line bound to that summary, approved.
        final Map<String, Object> done = json(call(confirmed(arguments), world.mcp(user)));
        assertThat(user.shown()).singleElement().asString()
                .startsWith("Create a new annotation 'jsmith leaver' with 3 rows, 2 events linked and 1 comment, as "
                            + "shown in the chat?");
        assertThat(user.schemas().getFirst().toString()).contains("Approve");

        final ArgumentCaptor<CreateAnnotationRequest> created = ArgumentCaptor.forClass(CreateAnnotationRequest.class);
        Mockito.verify(world.access).create(created.capture());
        assertThat(created.getValue().getTitle()).isEqualTo("jsmith leaver");
        assertThat(created.getValue().getStatus()).isEqualTo("Open");
        assertThat(created.getValue().getTable().getColumns()).containsExactly("EventTime", "Action");
        assertThat(created.getValue().getTable().getValues()).containsExactly(
                List.of("2026-11-21 09:00", "Archive"),
                List.of("2026-11-21 09:05", "Upload"),
                List.of("2026-11-21 09:07", "Logoff"));
        assertThat(created.getValue().getLinkedEvents()).containsExactly(new EventId(7L, 1L), new EventId(7L, 2L));
        final List<AbstractAnnotationChange> changes = changes(made);
        assertThat(changes).singleElement().isInstanceOfSatisfying(ChangeComment.class, comment ->
                assertThat(comment.getComment()).isEqualTo("Archive then upload at 2026-11-21 09:05, 5 minutes "
                                                           + "apart (rows above)."));
        assertThat(done).containsEntry("status", ProposeAnnotationTool.DONE)
                .containsEntry("rows_added", 3)
                .containsEntry("events_linked", 2);
        assertThat(map(done, "annotation")).containsEntry("id", 2147).containsEntry("new", true);
    }

    @Test
    void anExistingCaseGetsANewTableEntryItsLinkedEventsSkippedAndCounted() {
        final Annotation annotation = world.annotation(2147L, "jsmith leaver", AnnotationWorld.OPEN);
        Mockito.when(world.access.linkedEvents(annotation))
                // Read for the summary, for the form (twice: its details shown first, then the call made again),
                // then once written.
                .thenReturn(List.of(new EventId(7L, 1L)))
                .thenReturn(List.of(new EventId(7L, 1L)))
                .thenReturn(List.of(new EventId(7L, 1L)))
                .thenReturn(List.of(new EventId(7L, 1L), new EventId(7L, 2L)));
        final String arguments = """
                {"annotation": 2147, "rows": {"path": "/outputs/results.csv",
                 "where": [{"column": "Action", "op": "!=", "value": "Logoff"}]},
                 "comment": "Two staging steps.", "status": "Closed", "add_tags": ["leavers"]}""";

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        final String summary = (String) json(call(arguments, world.mcp(user))).get("table");
        assertThat(summary)
                .startsWith("## Annotation #2147 'jsmith leaver'\n\n- Status: Open\n- Assigned to: lead\n"
                            + "- Added to: collection 'Leavers'\n")
                .contains("### Changes\n\n- Status: 'Open' → 'Closed'\n")
                .contains("### Rows: 2 (of 2 matching in /outputs/results.csv)\n\n"
                          + "| EventTime | UserId | Action | StreamId | EventId |\n")
                .contains("### Events to link: 1\n\n1 event already linked, skipped.");

        final Map<String, Object> done = json(call(confirmed(arguments), world.mcp(user)));
        assertThat(user.shown()).singleElement().asString()
                .startsWith("Add 2 rows, link 1 event, add 1 comment and make 2 changes to annotation #2147 'jsmith "
                            + "leaver' (Open), as shown in the chat?");
        final List<AbstractAnnotationChange> changes = changes(annotation);
        assertThat(changes).hasSize(5);
        assertThat(changes.get(0)).isInstanceOfSatisfying(AddAnnotationTable.class, added ->
                assertThat(added.getTable().getValues()).hasSize(2));
        assertThat(changes.get(1)).isInstanceOfSatisfying(LinkEvents.class, linked ->
                assertThat(linked.getEvents()).containsExactly(new EventId(7L, 2L)));
        assertThat(changes.get(2)).isInstanceOfSatisfying(SetTag.class, status ->
                assertThat(status.getTag()).isEqualTo(AnnotationWorld.CLOSED));
        assertThat(changes.get(3)).isInstanceOf(ChangeComment.class);
        assertThat(changes.get(4)).isInstanceOfSatisfying(AddTag.class, tag ->
                assertThat(tag.getTag()).isEqualTo(AnnotationWorld.LEAVERS));
        assertThat(done).containsEntry("events_linked", 1).containsEntry("events_already_linked", 1);
    }

    @Test
    void withoutEditOnTheCaseItIsRefusedSayingWhy() {
        final Annotation annotation = world.annotation(5L, "Someone else's case", AnnotationWorld.OPEN);
        Mockito.when(world.access.canEdit(annotation)).thenReturn(false);

        assertThat(refusal("{\"annotation\": 5, \"comment\": \"x\"}", world.mcp(BuildToolCalls.user(Map.of()))))
                .isEqualTo("You do not have permission to edit annotation #5 'Someone else's case' (Edit on it), so "
                           + "nothing can be added to it.");

        Mockito.doThrow(new ToolRefusal("You do not have permission to use annotations")).when(world.access)
                .checkCanUse();
        assertThat(refusal("{\"title\": \"x\"}", world.mcp(BuildToolCalls.user(Map.of()))))
                .isEqualTo("You do not have permission to use annotations");
        Mockito.verify(world.access, Mockito.never()).change(any(), any());
    }

    @Test
    void onlyTheUsersOwnCommentsAreEditedNeverAnothers() {
        final Annotation annotation = world.annotation(9L, "Case", AnnotationWorld.OPEN);
        Mockito.when(world.access.entries(annotation)).thenReturn(List.of(
                comment(5L, AnnotationWorld.OTHER, "The lead's view."),
                comment(6L, AnnotationWorld.ME, "My first take, at 2026-11-20T22:00:00Z."),
                AnnotationEntry.builder().id(7L).entryType(AnnotationEntryType.STATUS)
                        .entryUser(AnnotationWorld.ME).entryValue(StringEntryValue.of("Open")).build()));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());

        assertThat(refusal("{\"annotation\": 9, \"edit_comments\": [{\"entry\": 5, \"text\": \"changed\"}]}",
                world.mcp(user)))
                .isEqualTo("Entry 5 is a comment by lead, not by you: another user's comment is never changed. Add a "
                           + "comment that corrects it instead.");
        assertThat(refusal("{\"annotation\": 9, \"edit_comments\": [{\"entry\": 7, \"text\": \"changed\"}]}",
                world.mcp(user)))
                .startsWith("Entry 7 of annotation #9 isn't a comment");

        final String arguments = "{\"annotation\": 9, \"edit_comments\": [{\"entry\": 6, \"text\": \"My second take, "
                                 + "at 2026-11-20T23:00:00Z.\"}]}";
        assertThat((String) json(call(arguments, world.mcp(user))).get("table"))
                .contains("### Your comment (entry 6) edited\n\nNow:\n\n> My first take, at 2026-11-20T22:00:00Z."
                          + "\n\nAfter:\n\n> My second take, at 2026-11-21 10:00.");
        json(call(confirmed(arguments), world.mcp(user)));
        Mockito.verify(world.access).changeComment(annotation, 6L, "My second take, at 2026-11-21 10:00.");
        Mockito.verify(world.access, Mockito.never()).changeComment(any(), Mockito.eq(5L), anyString());
    }

    @Test
    void changesTypedInTheFormWriteNothingAndAreRevisedFrom() {
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final String arguments = "{\"annotation\": 3, \"comment\": \"Draft summary.\"}";
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of(ProposeAnnotationTool.CHANGES,
                "say it was on his last day"));
        json(call(arguments, world.mcp(user)));

        final Map<String, Object> typed = json(call(confirmed(arguments), world.mcp(user)));
        assertThat(typed).containsEntry("status", ProposeAnnotationTool.CHANGES_ASKED)
                .containsEntry(ProposeAnnotationTool.CHANGES, "say it was on his last day");
        Mockito.verify(world.access, Mockito.never()).change(any(), any());

        // The same proposal again isn't put to them until it is revised, or their question answered.
        assertThat(refusal(confirmed(arguments), world.mcp(user)))
                .startsWith("The user typed in this proposal's form: \"say it was on his last day\". Nothing was "
                            + "written.");
        final Map<String, Object> answered = json(call("{\"annotation\": 3, \"comment\": \"Draft summary.\", "
                                                        + "\"confirm\": true, \"answered\": true}", world.mcp(user)));
        assertThat(answered).containsEntry("status", ProposeAnnotationTool.NEEDS_SHOWING);

        // Revised: a new summary, then its own form.
        final String revised = "{\"annotation\": 3, \"comment\": \"Draft summary: on his last day.\"}";
        assertThat(json(call(revised, world.mcp(user)))).containsEntry("status",
                ProposeAnnotationTool.NEEDS_SHOWING);
        assertThat(user.shown()).hasSize(1);
    }

    @Test
    void declinedTheProposalIsDiscarded() {
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final String arguments = "{\"annotation\": 3, \"comment\": \"Draft summary.\"}";
        final BuildToolCalls.FormUser user = BuildToolCalls.declining();
        json(call(arguments, world.mcp(user)));

        assertThat(refusal(confirmed(arguments), world.mcp(user)))
                .isEqualTo("The user discarded it: nothing was written to annotation #3 'Case' (Open).");
        Mockito.verify(world.access, Mockito.never()).change(any(), any());
    }

    @Test
    void theFormAsksOnlyAboutTheSummaryLatelyShown() {
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        json(call("{\"annotation\": 3, \"comment\": \"One thing.\"}", world.mcp(user)));

        // Another proposal than the one shown: shown first, no form.
        assertThat(json(call("{\"annotation\": 3, \"comment\": \"Another thing.\", \"confirm\": true}",
                world.mcp(user))))
                .containsEntry("status", ProposeAnnotationTool.NEEDS_SHOWING);
        assertThat(user.shown()).isEmpty();

        // Shown long ago: shown again before its form.
        now.addAndGet(AnnotationProposals.SHOWN_FRESH_MS + 1);
        final Map<String, Object> again = json(call("{\"annotation\": 3, \"comment\": \"Another thing.\", "
                                                    + "\"confirm\": true}", world.mcp(user)));
        assertThat(again).containsEntry("status", ProposeAnnotationTool.NEEDS_SHOWING);
        assertThat((String) again.get("hint")).startsWith("Shown again: 1 min 30 s passed since it was shown, "
                                                          + "more than 90 s; show it and call propose_annotation (the "
                                                          + "same arguments, confirm=true) straight after, in the "
                                                          + "same turn.");
        assertThat(user.shown()).isEmpty();

        json(call("{\"annotation\": 3, \"comment\": \"Another thing.\", \"confirm\": true}", world.mcp(user)));
        assertThat(user.shown()).hasSize(1);
    }

    @Test
    void overMcpASummaryShownAgainStopsOnceItsFormsDetailsWithItThenAsksItsForm() {
        // Decided by the user 2026-12-17 ("one stop"; seen in eval case 154, the catalogue's sets): the summary shown
        // again with its form's details, the call made again asks the form, not stopping again for the details.
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final String arguments = "{\"annotation\": 3, \"comment\": \"One thing.\"}";
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        final ToolCallContext context = world.mcp(user);
        json(overMcp(arguments, context));
        now.addAndGet(AnnotationProposals.SHOWN_FRESH_MS + 1);

        final Map<String, Object> first = ShownFirst.once(tool, BuildToolCalls.mcpCall(ProposeAnnotationTool.NAME,
                confirmed(arguments)), context);
        final Map<String, Object> again = ShownFirst.once(tool, BuildToolCalls.mcpCall(ProposeAnnotationTool.NAME,
                confirmed(arguments)), context);

        assertThat(again).as("asked at once, not stopped again").containsEntry("status", ProposeAnnotationTool.DONE);
        assertThat(first).containsEntry("status", ProposeAnnotationTool.NEEDS_SHOWING);
        // Its one detail only pointed at the summary: left out under it (decided by the user 2026-12-17).
        assertThat(String.valueOf(first.get("table"))).startsWith("## Annotation #3 'Case'")
                .doesNotContain("- **What is written:**");
        assertThat(user.shown()).hasSize(1);
    }

    @Test
    void aSummaryShownAgainForTakingTooLongSaysWhy() {
        // Seen in an external /mcp onboarding (2026-12-07): the same table shown again and again, taken by the agent
        // for forms not round-tripping in its client. Decided with the user: no fallback, the reason said.
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final String arguments = "{\"annotation\": 3, \"comment\": \"One thing.\"}";
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        json(overMcp(arguments, world.mcp(user)));
        now.addAndGet(4 * 60_000L + 10_000L);

        final Map<String, Object> again = json(overMcp(confirmed(arguments), world.mcp(user)));

        assertThat(again).containsEntry("status", ProposeAnnotationTool.NEEDS_SHOWING);
        assertThat((String) again.get("hint")).startsWith("Shown again: 4 min 10 s passed since it was shown, "
                                                          + "more than 90 s; show it and call propose_annotation (the "
                                                          + "same arguments, confirm=true) straight after, in the "
                                                          + "same turn. Show the user this summary");
        assertThat(user.shown()).isEmpty();
    }

    @Test
    void aChangedSummaryShownAgainLateIsNotSaidToBeShownAgain() {
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        json(overMcp("{\"annotation\": 3, \"comment\": \"One thing.\"}", world.mcp(user)));
        now.addAndGet(5 * 60_000L);

        final Map<String, Object> changed = json(overMcp(confirmed("{\"annotation\": 3, \"comment\": "
                                                                   + "\"Another thing.\"}"), world.mcp(user)));

        assertThat(changed).containsEntry("status", ProposeAnnotationTool.NEEDS_SHOWING);
        assertThat((String) changed.get("hint")).doesNotContain("Shown again")
                .startsWith("The summary is shown again, as the one the form would ask about isn't in view.");
    }

    @Test
    void inTheChatTheSummaryIsShownAndItsFormAskedInTheFirstCall() {
        // Decided by the user 2026-12-16 (seen in chats 220 and 223: the agent given a table to show ended its turn
        // before calling again for its form): the summary shown in the chat and the form asked in one call, made
        // again with the answer as the chat makes it.
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final String arguments = "{\"annotation\": 3, \"comment\": \"One thing.\"}";
        final ChatTableUser user = ChatTableUser.answering(Map.of(ProposeAnnotationTool.CHANGES,
                ProposeAnnotationTool.APPROVE));

        final Map<String, Object> done = json(user.run(BuildToolCalls.mcpCall(ProposeAnnotationTool.NAME,
                arguments), tool::execute, () -> world.chat(user, new ChatTalk())));

        assertThat(done).containsEntry("status", ProposeAnnotationTool.DONE);
        // The summary, its form's details under it (one message, decided by the user 2026-12-17), its form.
        assertThat(user.chat()).hasSize(2);
        assertThat(user.chat().getFirst()).startsWith(ChatTableUser.TABLE);
        assertThat(user.tables()).singleElement().asString().contains("One thing.")
                .doesNotContain("- **What is written:** ");
        assertThat(user.forms()).singleElement().asString().startsWith("Add 1 comment to annotation #3");

        // Called with confirm, as an agent used to the two calls may: the same, the summary shown with its form.
        final ChatTableUser again = ChatTableUser.answering(Map.of(ProposeAnnotationTool.CHANGES,
                ProposeAnnotationTool.APPROVE));
        assertThat(json(again.run(BuildToolCalls.mcpCall(ProposeAnnotationTool.NAME, confirmed(arguments)),
                tool::execute, () -> world.chat(again, new ChatTalk())))).containsEntry("status",
                ProposeAnnotationTool.DONE);
        assertThat(again.chat()).hasSize(2);
    }

    @Test
    void inTheChatChangesTypedInTheFormGoBackAndTheProposalIsPutAgainWithItsSummary() {
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final String arguments = "{\"annotation\": 3, \"comment\": \"Draft summary.\"}";
        final ChatTalk talk = new ChatTalk();
        final List<String> answers = new ArrayList<>(List.of("why this case?", ProposeAnnotationTool.APPROVE));
        final ChatTableUser user = new ChatTableUser((message, form) -> Map.of(ProposeAnnotationTool.CHANGES,
                answers.removeFirst()));
        // Each call has a context of its own, as in the chat.
        assertThat(json(user.run(BuildToolCalls.mcpCall(ProposeAnnotationTool.NAME, arguments), tool::execute,
                () -> world.chat(user, talk)))).containsEntry("status", ProposeAnnotationTool.CHANGES_ASKED);
        final String answered = "{\"annotation\": 3, \"comment\": \"Draft summary.\", \"answered\": true}";
        assertThat(overMcp(answered, world.chat(user, talk)).text()).contains("nothing has been said to them since");
        talk.agentReplies();

        assertThat(json(user.run(BuildToolCalls.mcpCall(ProposeAnnotationTool.NAME, answered), tool::execute,
                () -> world.chat(user, talk)))).containsEntry("status", ProposeAnnotationTool.DONE);
        // The summary shown again with its fresh form, a call of its own.
        assertThat(user.chat()).extracting(said -> said.substring(0, said.indexOf(':')))
                .containsExactly("table", "form", "table", "form");
    }

    @Test
    void inTheChatAQuestionTypedInTheFormIsAnsweredBeforeTheProposalIsPutAgain() {
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final String arguments = "{\"annotation\": 3, \"comment\": \"Draft summary.\"}";
        final ChatTalk talk = new ChatTalk();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of(ProposeAnnotationTool.CHANGES,
                "why this case?"));
        json(overMcp(arguments, world.chat(user, talk)));
        assertThat(json(overMcp(confirmed(arguments), world.chat(user, talk)))).containsEntry("status",
                ProposeAnnotationTool.CHANGES_ASKED);
        final String answered = "{\"annotation\": 3, \"comment\": \"Draft summary.\", \"confirm\": true, "
                                + "\"answered\": true}";

        assertThat(overMcp(answered, world.chat(user, talk)).text()).contains("why this case?",
                "nothing has been said to them since", "Answer their question in the chat first");

        talk.agentReplies();
        assertThat(json(overMcp(answered, world.chat(user, talk)))).containsEntry("status",
                ProposeAnnotationTool.NEEDS_SHOWING);
    }

    @Test
    void aSlowCallStillReachesTheFormOverMcp() {
        // As catalogue_event_types was seen doing in external testing (2026-12-07): the proposal is built (the
        // annotation read, its linked events and the table's rows) before the summary's freshness is checked, so
        // a call whose own work takes longer than the window finds its summary stale every time over /mcp (a new
        // call id each time) and shows it again, never asking the form.
        final Annotation existing = world.annotation(3L, "Case", AnnotationWorld.OPEN);
        Mockito.when(world.access.get(3L)).thenAnswer(invocation -> {
            now.addAndGet(AnnotationProposals.SHOWN_FRESH_MS + 1_000L);
            return existing;
        });
        final String arguments = "{\"annotation\": 3, \"comment\": \"One thing.\"}";
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of(ProposeAnnotationTool.CHANGES,
                ProposeAnnotationTool.APPROVE));
        assertThat(json(overMcp(arguments, world.mcp(user)))).containsEntry("status",
                ProposeAnnotationTool.NEEDS_SHOWING);

        final List<Object> statuses = confirmedOverMcpUntilAsked(arguments, user, 2);

        assertThat(user.shown()).as("a form asked within 2 calls of confirm=true with nothing changed; the "
                                    + "statuses were %s", statuses).isNotEmpty();
    }

    @Test
    void aClientWithNoFormsChangesNothingAndIsGivenNoIdToApproveWith() {
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final String arguments = "{\"annotation\": 3, \"comment\": \"Agreed in the chat.\", \"confirm\": true}";

        // Approved only in a form: a model given an id to pass back could approve its own call.
        final String refused = refusal(arguments, world.noForms());
        assertThat(refused).startsWith("Not done: Add 1 comment to annotation #3 'Case' (Open). This needs the "
                                       + "user's agreement in a form that their MCP client shows")
                .doesNotContain("review_id");
        assertThat(refusal("{\"annotation\": 3, \"comment\": \"Agreed in the chat.\", \"confirm\": true, "
                           + "\"reviewed\": \"abc\"}", world.noForms())).isEqualTo(refused);
        Mockito.verify(world.access, Mockito.never()).change(any(), any());
    }

    @Test
    void inAChatTheSummaryIsShownByTheChatAndNeverApprovedForAUserAway() {
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final Map<String, Object> shown = json(call("{\"annotation\": 3, \"comment\": \"x\"}",
                world.chat(BuildToolCalls.user(Map.of()))));
        // A chat the user is away from shows nothing itself: the summary goes back, as it can't be approved.
        assertThat(shown).containsEntry("status", ProposeAnnotationTool.NEEDS_SHOWING);
        assertThat((String) shown.get("hint")).startsWith("The chat shows the user this summary itself");

        final ToolCallContext away = ToolCallContext.builder(ToolSession.chat(1)).build();
        assertThat(refusal("{\"annotation\": 3, \"comment\": \"x\", \"confirm\": true}", away))
                .startsWith("Not done: Add 1 comment to annotation #3 'Case' (Open). This needs the user's agreement "
                            + "in a form, and they are away from the chat");
    }

    @Test
    void whatCantBeDoneIsRefusedSayingWhy() {
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        world.annotation(3L, "Case", AnnotationWorld.OPEN);

        assertThat(refusal("{\"comment\": \"x\"}", world.mcp(user)))
                .isEqualTo("Give a new annotation's title, or the id of an existing one as annotation.");
        assertThat(refusal("{\"annotation\": \"the leaver case\"}", world.mcp(user)))
                .startsWith("annotation takes an annotation's id, a whole number");
        assertThat(refusal("{\"annotation\": 3}", world.mcp(user)))
                .startsWith("Nothing to add to or change in annotation #3");
        assertThat(refusal("{\"title\": \"x\", \"status\": \"Pending\"}", world.mcp(user)))
                .isEqualTo("There is no annotation status 'Pending'; there are: Open, Closed.");
        assertThat(refusal("{\"title\": \"x\", \"rows\": {\"path\": \"/outputs/results.csv\", \"select\": "
                           + "[\"Host\"]}}", world.mcp(user)))
                .isEqualTo("/outputs/results.csv has no column 'Host'; its columns are EventTime, UserId, Action, "
                           + "StreamId, EventId.");
        assertThat(refusal("{\"title\": \"x\", \"rows\": \"/outputs/results.csv\"}", world.mcp(user)))
                .startsWith("rows takes {\"path\"");
        assertThat(refusal("{\"title\": \"x\", \"add_tags\": [\"VIP\"]}", world.mcp(user)))
                .isEqualTo("There is no annotation label or collection 'VIP'; there are: Leavers.");
        assertThat(refusal("{\"title\": \"x\", \"edit_comments\": [{\"entry\": 1, \"text\": \"y\"}]}",
                world.mcp(user)))
                .isEqualTo("A new annotation has no comments to edit.");
        assertThat(user.shown()).isEmpty();
    }

    @Test
    void aFindingsTablesEvidenceIsLinked() {
        world.table("/outputs/run/skill-findings.csv", """
                indicator,person,time,end,source,evidence,why,confidence,skill
                staging_chain,jsmith,2026-11-20T22:00:00Z,2026-11-20T22:05:30Z,edr,7:1;7:2,archive then upload,high,dm
                source_silence,jsmith,2026-11-21T01:00:00Z,,edr,,silent on ws-01 only,medium,dm
                """);
        world.annotation(3L, "Case", AnnotationWorld.OPEN);
        final String summary = (String) json(call("{\"annotation\": 3, \"rows\": {\"path\": "
                                                  + "\"/outputs/run/skill-findings.csv\", \"select\": [\"indicator\", "
                                                  + "\"time\", \"why\", \"confidence\"]}}",
                world.mcp(BuildToolCalls.user(Map.of())))).get("table");

        assertThat(summary).contains("| staging_chain | 2026-11-21 09:00 | archive then upload | high |")
                .contains("### Events to link: 2\n\n1 row gives no event.");
    }

    @Test
    void itApprovesItsOwnChangesAndNeverDeletes() {
        assertThat(tool.isReadOnly()).isFalse();
        assertThat(tool.confirmsItself()).isTrue();
        assertThat(tool.isDestructive()).isFalse();
        assertThat(tool.definition().parameters().properties()).doesNotContainKeys("delete", "deleteEntries");
    }

    private static AnnotationEntry comment(final long id, final UserRef by, final String text) {
        return AnnotationEntry.builder()
                .id(id)
                .entryType(AnnotationEntryType.COMMENT)
                .entryUser(by)
                .entryTime(1_763_676_000_000L)
                .entryValue(StringEntryValue.of(text))
                .build();
    }

    private List<AbstractAnnotationChange> changes(final Annotation annotation) {
        final ArgumentCaptor<AbstractAnnotationChange> captor = ArgumentCaptor.forClass(
                AbstractAnnotationChange.class);
        Mockito.verify(world.access, Mockito.atLeast(0)).change(Mockito.eq(annotation), captor.capture());
        return new ArrayList<>(captor.getAllValues());
    }

    private static String confirmed(final String arguments) {
        final Map<String, Object> args = new LinkedHashMap<>(BuildToolCalls.json(arguments));
        args.put(ProposeAnnotationTool.CONFIRM_ARG, true);
        return JsonUtil.writeValueAsString(args, false);
    }

    private ToolResult call(final String arguments, final ToolCallContext context) {
        return ShownFirst.execute(tool, new ToolCall("call-1", ProposeAnnotationTool.NAME, arguments), context);
    }

    // As Stroom's /mcp endpoint makes it: a new call id every call.
    private ToolResult overMcp(final String arguments, final ToolCallContext context) {
        return ShownFirst.execute(tool, BuildToolCalls.mcpCall(ProposeAnnotationTool.NAME, arguments), context);
    }

    // confirm=true made again over /mcp, nothing changed, until a form is asked or the calls run out: each call's
    // status (the form's call has none of its own).
    private List<Object> confirmedOverMcpUntilAsked(final String arguments,
                                                    final BuildToolCalls.FormUser user,
                                                    final int calls) {
        final List<Object> statuses = new ArrayList<>();
        for (int i = 0; i < calls && user.shown().isEmpty(); i++) {
            final ToolResult result = overMcp(confirmed(arguments), world.mcp(user));
            statuses.add(result.isError()
                    ? result.text()
                    : BuildToolCalls.json(result.text()).get("status"));
        }
        return statuses;
    }

    private String refusal(final String arguments, final ToolCallContext context) {
        final ToolResult result = call(arguments, context);
        assertThat(result.isError()).as(result.text()).isTrue();
        return result.text();
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(final Map<String, Object> result, final String key) {
        return (Map<String, Object>) result.get(key);
    }
}
