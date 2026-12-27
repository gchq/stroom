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
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.util.json.JsonUtil;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestShownAgain {

    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final Consent consent = new Consent(() -> auditLog);

    @Test
    void theReasonGivesTheTimePassedAndTheCallToMake() {
        assertThat(ShownAgain.why(250_000L, 90_000L, "tool confirm=true"))
                .isEqualTo("Shown again: 4 min 10 s passed since it was shown, more than 90 s; show it and call tool "
                           + "confirm=true straight after, in the same turn. ");
    }

    @Test
    void aChatThatShowsTablesShowsOneByItsCallAndDigestAndAnMcpClientShowsNone() {
        final List<String> shown = new ArrayList<>();
        final UserQuestions chatUser = new UserQuestions() {
            @Override
            public boolean canAsk() {
                return true;
            }

            @Override
            public ElicitResult ask(final String toolName,
                                    final String callId,
                                    final String intro,
                                    final Map<String, Object> form) {
                throw new AssertionError("Not asked");
            }

            @Override
            public boolean canShow() {
                return true;
            }

            @Override
            public boolean show(final String toolName,
                                final String callId,
                                final String key,
                                final String markdown) {
                shown.add(toolName + " " + callId + " " + key + " " + markdown);
                return true;
            }
        };
        final ToolCallContext chat = ToolCallContext.builder(ToolSession.chat(1)).userQuestions(chatUser).build();
        final ToolCall call = new ToolCall("c1", "tool", "{}");

        assertThat(ShownAgain.shownInChat(call, chat, "| a |")).isTrue();
        assertThat(shown).containsExactly("tool c1 table-" + Consent.reviewId("| a |") + " | a |");

        final ToolCallContext mcp = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"))).build();
        assertThat(ShownAgain.shownInChat(call, mcp, "| a |")).isFalse();
    }

    @Test
    void aMarkKnowsWhereTheChatStoodAndAnMcpClientHasNone() {
        final ChatTalk talk = new ChatTalk();
        final ToolCallContext chat = ToolCallContext.builder(ToolSession.chat(1)).chatPlace(talk).build();
        assertThat(ShownAgain.placeOf(chat)).containsEntry(ShownAgain.CHAT, "1").containsKey(ShownAgain.PLACE);

        final ToolCallContext mcp = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"))).build();
        assertThat(ShownAgain.placeOf(mcp)).isEmpty();
        assertThat(ShownAgain.notRepliedInChat(mcp, null, null)).isFalse();
    }

    @Test
    void aFormAnsweredInTheChatWaitsForAReply() {
        final ChatTalk talk = new ChatTalk();
        final ToolCallContext chat = ToolCallContext.builder(ToolSession.chat(1)).chatPlace(talk).build();
        final Map<String, Object> mark = ShownAgain.placeOf(chat);
        talk.anotherCall();
        assertThat(ShownAgain.notRepliedInChat(chat, mark.get(ShownAgain.CHAT), mark.get(ShownAgain.PLACE)))
                .isTrue();
        talk.agentReplies();
        assertThat(ShownAgain.notRepliedInChat(chat, mark.get(ShownAgain.CHAT), mark.get(ShownAgain.PLACE)))
                .isFalse();
    }

    // One short form text everywhere, its detail always shown first.
    @Test
    void askingGivesTheOneShortMessageItsDetailShownInTheChatInTheSameCall() {
        final ToolCall call = new ToolCall("c1", "tool", "{}");
        final BuildToolCalls.FormUser chatUser = BuildToolCalls.user(Map.of()).showingTables();
        final ToolCallContext chat = chatUser.chatContext();

        final ShownAgain.Asking shown = ShownAgain.asking(call, chat, consent, null, null, null, "| detail |", 0L, "",
                "Short?");
        assertThat(shown.message()).isEqualTo("Short?");
        assertThat(shown.showsFirst()).isFalse();
        assertThat(chatUser.chat()).containsExactly("table: | detail |");
        // No detail: the same message, nothing shown.
        assertThat(ShownAgain.asking(call, chat, consent, null, null, null, "", 0L, "", "Short?").message())
                .isEqualTo("Short?");
    }

    // With no build, the mark kept in the MCP session's own state, so every form shows its detail first over /mcp
    // too, never a long form text instead.
    @Test
    void theCallToMakeAgainRepeatsItsShortArgumentsAndGivesALongOneAsInThisCall() {
        final ToolCall small = new ToolCall("c1", "build_translation_xslt",
                "{\"build\": \"b\", \"include_xslt\": true}");
        assertThat(ShownAgain.sameCallAgain("build_translation_xslt", small)).isEqualTo(Map.of(
                "tool", "build_translation_xslt",
                "arguments", Map.of("build", "b", "include_xslt", true),
                "then", "asks the user in a short form"));

        // A sample of 1,000 characters is too long to repeat; a name at the limit (with its quotes) is repeated.
        final String atLimit = "y".repeat(EventSourceStep.LONG_ARGUMENT - 2);
        final ToolCall large = new ToolCall("c2", "build_translation_xslt", JsonUtil.writeValueAsString(Map.of(
                "build", "b", "sample", "x".repeat(1_000), "name", atLimit), false));
        assertThat(ShownAgain.sameCallAgain("build_translation_xslt", large).get("arguments")).isEqualTo(Map.of(
                "build", "b", "sample", "<as in this call>", "name", atLimit));
    }

    @Test
    void aFormWithNoBuildOverMcpShowsItsDetailFirstThenAsksItsShortForm() {
        final ToolCallContext mcp = mcp("s1");
        final ToolCall call = new ToolCall("c1", "survey_feed", "{\"feed\": \"A\", \"build\": null}");

        assertThatThrownBy(() -> ShownAgain.message(call, mcp, consent, "- streams to read: 100", "a short form "
                                                                                             + "asks the user which "
                                                                                             + "streams.",
                "Which streams?"))
                .isInstanceOfSatisfying(NeedsShowing.class, stop -> assertThat(stop.result())
                        .containsEntry("status", "needs_showing")
                        .containsEntry("table", "- **Streams to read:** 100")
                        .hasEntrySatisfying("hint", hint -> assertThat(hint).asString()
                                .startsWith("Show the table to the user in your reply, as it is, whole")
                                .endsWith("call survey_feed again with the same arguments: a short form asks the "
                                          + "user which streams. There is no form waiting in Stroom; only your next "
                                          + "call of survey_feed, in this same turn, asks it."))
                        .hasEntrySatisfying("next", next -> assertThat(((Map<?, ?>) next).get("tool"))
                                .isEqualTo("survey_feed")));
        // The call made again with the same arguments (in another order), within 90 s: the short form, nothing
        // shown again.
        assertThat(ShownAgain.message(new ToolCall("c2", "survey_feed", "{\"build\": null, \"feed\": \"A\"}"), mcp,
                consent, "- streams to read: 100", "", "Which streams?")).isEqualTo("Which streams?");
        // Another form, or another detail: shown first again.
        assertThatThrownBy(() -> ShownAgain.message(new ToolCall("c3", "survey_feed", "{\"feed\": \"B\"}"), mcp,
                consent, "- streams to read: 100", "", "Which streams of B?")).isInstanceOf(NeedsShowing.class);
        assertThatThrownBy(() -> ShownAgain.message(call, mcp, consent, "- streams to read: 200", "",
                "Which streams?")).isInstanceOf(NeedsShowing.class);
    }

    @Test
    void aCallMadeAgainWithAnArgumentAddedOrDroppedAsksItsFormNotShowingItsDetailAgain() {
        // Made again with an answer the form makes no use of, or without an argument, the detail and the form are as
        // shown: the form is asked, not the detail shown again and again.
        final ToolCallContext mcp = mcp("s1");
        final ToolCall first = new ToolCall("c1", "draft_index_mapping",
                "{\"index_name\": \"x\", \"events_stream_ids\": [1]}");
        assertThat(ShownAgain.showFirst(first, mcp, consent, null, null, null, "| detail |", 0L, "Index x?"))
                .isPresent();

        final ToolCall added = new ToolCall("c2", "draft_index_mapping",
                "{\"index_name\": \"x\", \"events_stream_ids\": [1], \"user_answer\": \"yes\"}");
        assertThat(ShownAgain.showFirst(added, mcp, consent, null, null, null, "| detail |", 0L, "Index x?"))
                .isEmpty();
        final ToolCall dropped = new ToolCall("c3", "draft_index_mapping", "{\"index_name\": \"x\"}");
        assertThat(ShownAgain.showFirst(dropped, mcp, consent, null, null, null, "| detail |", 0L, "Index x?"))
                .isEmpty();
        // Another form for the same detail is shown first.
        assertThat(ShownAgain.showFirst(dropped, mcp, consent, null, null, null, "| detail |", 0L, "Index y?"))
                .isPresent();
    }

    @Test
    void theCallToMakeAgainLeavesOutAUserAnswer() {
        final ToolCall call = new ToolCall("c1", "draft_index_mapping",
                "{\"index_name\": \"x\", \"user_answer\": \"yes\"}");
        assertThat(ShownAgain.sameCallAgain("draft_index_mapping", call).get("arguments"))
                .isEqualTo(Map.of("index_name", "x"));
    }

    @Test
    void aDetailShownFirstInOneMcpSessionIsShownAgainInAnother() {
        final ToolCall call = new ToolCall("c1", "survey_feed", "{\"feed\": \"A\"}");
        assertThatThrownBy(() -> ShownAgain.message(call, mcp("s1"), consent, "| detail |", "", "Short?"))
                .isInstanceOf(NeedsShowing.class);
        assertThat(ShownAgain.message(call, mcp("s1"), consent, "| detail |", "", "Short?")).isEqualTo("Short?");

        // The same call in another session: its agent never showed the detail.
        assertThatThrownBy(() -> ShownAgain.message(call, mcp("s2"), consent, "| detail |", "", "Short?"))
                .isInstanceOf(NeedsShowing.class);
        // Nor does another consent (another node's) know of it.
        assertThatThrownBy(() -> ShownAgain.message(call, mcp("s1"), new Consent(() -> auditLog), "| detail |", "",
                "Short?")).isInstanceOf(NeedsShowing.class);
    }

    // A client opening a new MCP session for each message: a call naming a build finds the mark its build's record
    // keeps, within the 90 s; past it, or for another build or form, the detail is shown first again.
    @Test
    void aDetailShownFirstForABuildIsNotShownAgainInAnotherMcpSessionOfTheSameBuildWithin90Seconds() {
        final BuildWorld world = new BuildWorld();
        world.inBuild("b1", "Feed", "A", "f1");
        world.inBuild("b2", "Feed", "B", "f2");
        world.records().rememberDraftChoice("b1", "made", true);
        world.records().rememberDraftChoice("b2", "made", true);
        final Consent kept = new Consent(() -> auditLog);
        kept.setBuildRecords(world::records);
        final ToolCall call = new ToolCall("c1", "catalogue_event_types", "{\"build\": \"b1\", \"confirm\": true}");
        assertThat(ShownAgain.showFirst(call, mcp("s1"), kept, null, null, null, "| detail |",
                System.currentTimeMillis(), "Accept?")).isPresent();

        // Another session, another call id: the form is asked, the detail not shown again.
        final ToolCall again = new ToolCall("c2", "catalogue_event_types", "{\"build\": \"b1\", \"confirm\": true}");
        assertThat(ShownAgain.showFirst(again, mcp("s2"), kept, null, null, null, "| detail |",
                System.currentTimeMillis(), "Accept?")).isEmpty();
        // Past 90 s: shown again, saying why.
        assertThat(ShownAgain.showFirst(again, mcp("s3"), kept, null, null, null, "| detail |",
                System.currentTimeMillis() + 200_000L, "Accept?"))
                .hasValueSatisfying(showing -> assertThat(showing.get("hint")).asString()
                        .startsWith("Shown again: 3 min 20 s passed since it was shown, more than 90 s;"));
        // Another build, or another form of the same build: shown first.
        assertThat(ShownAgain.showFirst(new ToolCall("c3", "catalogue_event_types", "{\"build\": \"b2\"}"),
                mcp("s4"), kept, null, null, null, "| detail |", System.currentTimeMillis(), "Accept?")).isPresent();
        assertThat(ShownAgain.showFirst(again, mcp("s5"), kept, null, null, null, "| detail |",
                System.currentTimeMillis(), "Accept the roles?")).isPresent();
        // A detail joined to another table, marked in one session, is taken as shown in another of the build.
        ShownAgain.markShown(call, mcp("s6"), kept, "| joined |");
        assertThat(ShownAgain.shownLately(again, mcp("s7"), kept, "| joined |")).isTrue();
        assertThat(ShownAgain.shownLately(new ToolCall("c4", "catalogue_event_types", "{\"build\": \"b2\"}"),
                mcp("s7"), kept, "| joined |")).isFalse();
    }

    // A build with no record yet: the mark stays in the session, and no record is made for it.
    @Test
    void aDetailShownFirstForABuildWithNoRecordIsMarkedInTheSessionOnly() {
        final BuildWorld world = new BuildWorld();
        world.inBuild("b1", "Feed", "A", "f1");
        final Consent kept = new Consent(() -> auditLog);
        kept.setBuildRecords(world::records);
        final ToolCall call = new ToolCall("c1", "create_feed", "{\"build\": \"b1\"}");
        assertThat(ShownAgain.showFirst(call, mcp("s1"), kept, null, null, null, "| detail |",
                System.currentTimeMillis(), "Create?")).isPresent();

        assertThat(ShownAgain.showFirst(call, mcp("s1"), kept, null, null, null, "| detail |",
                System.currentTimeMillis(), "Create?")).isEmpty();
        assertThat(ShownAgain.showFirst(call, mcp("s2"), kept, null, null, null, "| detail |",
                System.currentTimeMillis(), "Create?")).isPresent();
        assertThat(world.guard().folderContents("b1", true)).extracting(WriteGuard.BuildDoc::name)
                .doesNotContain(BuildRecords.NAME);
    }

    @Test
    void aDetailShownLongerAgoThan90SecondsIsShownAgainSayingWhy() {
        final ToolCall call = new ToolCall("c1", "tool", "{}");
        final ToolCallContext mcp = mcp("s1");
        assertThat(ShownAgain.showFirst(call, mcp, consent, null, null, null, "| detail |", 0L, "")).isPresent();

        final long late = System.currentTimeMillis() + 200_000L;
        assertThat(ShownAgain.showFirst(call, mcp, consent, null, null, null, "| detail |", late, ""))
                .hasValueSatisfying(showing -> assertThat(showing.get("hint")).asString()
                        .startsWith("Shown again: 3 min 20 s passed since it was shown, more than 90 s;")
                        .endsWith("call tool again with the same arguments: a short form asks the user. There is no "
                                  + "form waiting in Stroom; only your next call of tool, in this same turn, asks "
                                  + "it."));
    }

    @Test
    void theStopIsKeptWithTheCallsQuestions() {
        final List<NeedsShowing> kept = new ArrayList<>();
        final UserQuestions client = new UserQuestions() {
            @Override
            public boolean canAsk() {
                return true;
            }

            @Override
            public ElicitResult ask(final String toolName,
                                    final String callId,
                                    final String intro,
                                    final Map<String, Object> form) {
                throw new AssertionError("Not asked");
            }

            @Override
            public void showingFirst(final NeedsShowing showing) {
                kept.add(showing);
            }
        };
        final ToolCallContext mcp = ToolCallContext.builder(session("s1")).userQuestions(client).build();
        // A tool's catch-all that takes the stop for a failure doesn't lose it: the call returns it all the same.
        assertThatThrownBy(() -> ShownAgain.message(new ToolCall("c1", "tool", "{}"), mcp.formTitled("Form"), consent,
                "| detail |", "", "Short?")).isInstanceOf(NeedsShowing.class);
        assertThat(kept).singleElement().satisfies(stop -> assertThat(stop.result()).containsEntry("status",
                "needs_showing"));
    }

    private static ToolCallContext mcp(final String session) {
        return ToolCallContext.builder(session(session)).userQuestions(BuildToolCalls.user(Map.of())).build();
    }

    private static ToolSession session(final String id) {
        return new ToolSession(ToolSession.Kind.MCP, id, new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT,
                "A test client"));
    }

    @Test
    void aTableIsFreshUpTo90SecondsAndLateAfter() {
        assertThat(ShownAgain.fresh(1_000L, 91_000L)).isTrue();
        assertThat(ShownAgain.late(1_000L, 91_000L)).isEmpty();
        assertThat(ShownAgain.fresh(1_000L, 91_001L)).isFalse();
        assertThat(ShownAgain.late(1_000L, 251_000L)).contains(250_000L);
    }

    @Test
    void durationsAreReadable() {
        assertThat(ShownAgain.duration(0L)).isEqualTo("0 s");
        assertThat(ShownAgain.duration(45_400L)).isEqualTo("45 s");
        assertThat(ShownAgain.duration(90_001L)).isEqualTo("1 min 30 s");
        assertThat(ShownAgain.duration(300_000L)).isEqualTo("5 min");
        assertThat(ShownAgain.duration(3_900_000L)).isEqualTo("1 h 5 min");
        assertThat(ShownAgain.duration(7_319_000L)).isEqualTo("2 h 1 min");
        assertThat(ShownAgain.duration(-5L)).isEqualTo("0 s");
    }
}
