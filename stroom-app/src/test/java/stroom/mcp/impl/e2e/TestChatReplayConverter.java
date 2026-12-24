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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.EvalChat;
import stroom.ai.impl.FakeModelServer.Reply;
import stroom.mcp.impl.e2e.ChatReplayScript.Outcome;
import stroom.mcp.impl.e2e.ChatReplayScript.Step;
import stroom.mcp.impl.e2e.ChatReplayScript.Turn;
import stroom.mcp.impl.e2e.ChatReplayScript.UserKind;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestChatReplayConverter {

    private static final String DOC = "6c9ea55c-3f76-432c-9e22-8e982dae9e09";
    private static final String OTHER = "0724fe81-19a5-4348-9a9b-f2d098bb9f9b";

    @Test
    void aTranscriptBecomesTurnsOfCallsWithReferencesToEarlierResults() {
        final List<String> transcript = List.of(
                assistant("m1", text("Making the feed."), use("u1", "create_feed", Map.of("name", "F"))),
                result("u1", "{\"uuid\":\"" + DOC + "\",\"name\":\"F\",\"stream_id\":42}", false),
                // Two calls made together: what was said goes with the first.
                assistant("m2", text("Two at once."),
                        use("u2", "upload_sample", Map.of("feed", DOC, "stream_id", 42)),
                        use("u3", "describe_feed", Map.of("feed", "F", "type_id", "logon"))),
                result("u2", "{\"status\":\"needs_showing\",\"table\":\"x\"}", false),
                result("u3", "{\"type_id\":\"logon\"}", false),
                // Made again after the result that stopped to show something.
                assistant("m3", use("u4", "upload_sample", Map.of("feed", DOC, "stream_id", 42, "stream_ids",
                        List.of(3)))),
                result("u4", "refused", true),
                finished("First turn done."),
                assistant("m4", use("u5", "promote_build", Map.of("destinations", Map.of(DOC, "/Feeds", OTHER,
                        "keep")))),
                result("u5", "{\"promoted\":true}", false),
                finished("Promoted."));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("build", "eval-01-1");
        result.put("decisions", List.of("records beyond the sample stored in stream 1, received x", "promote",
                "done"));
        result.put("forms", List.of(Map.of("message", "Go?", "action", "accept", "content", Map.of("go", true))));
        result.put("stage1", true);
        result.put("indexed", true);
        result.put("events", 3);
        result.put("valid_events", 3);
        result.put("type_ids", List.of("logon"));
        result.put("run_checks", List.of(Map.of("check", "a", "passed", true), Map.of("check", "b", "passed",
                false)));
        final List<String> sides = List.of(JsonUtil.writeValueAsString(Map.of("structured_output",
                Map.of("verdict", "ok", "notes", List.of())), false), "{\"is_error\":true}",
                JsonUtil.writeValueAsString(Map.of("structured_output", Map.of("verdict", "drop"), "question",
                        "Event type Delete-File: keep it?"), false));

        final ChatReplayScript script = ChatReplayConverter.convert(transcript, result, sides, "here",
                EvalCases.load("01_csv_vpn"));

        assertThat(script.feed()).isEqualTo("EVAL-01-1");
        assertThat(script.turns()).hasSize(2);
        final Turn first = script.turns().getFirst();
        assertThat(first.user()).isEqualTo(UserKind.SAID);
        assertThat(first.text()).startsWith("Onboard \"").contains("Name the build `eval-01-1` and the feed "
                                                                     + "`EVAL-01-1`.");
        assertThat(first.answer()).isEqualTo("First turn done.");
        assertThat(first.steps()).extracting(Step::tool)
                .containsExactly("create_feed", "upload_sample", "describe_feed", "upload_sample");
        assertThat(first.steps()).extracting(Step::said).containsExactly("Making the feed.", "Two at once.", null,
                null);
        final Step upload = first.steps().get(1);
        assertThat(upload.arguments()).isEqualTo(Map.of("feed", "${c0:/uuid#0}", "stream_id",
                Map.of("$ref", "c0:/stream_id", "was", 42)));
        assertThat(upload.status()).isEqualTo("needs_showing");
        assertThat(upload.continues()).isFalse();
        // A type id is the agent's own name, not an id a result gave.
        assertThat(first.steps().get(2).arguments()).isEqualTo(Map.of("feed", "F", "type_id", "logon"));
        assertThat(first.steps().get(3).continues()).isTrue();
        // A stream no result gave (one the user's upload made) is the run's n-th.
        assertThat(first.steps().get(3).arguments()).isEqualTo(Map.of("feed", "${c0:/uuid#0}", "stream_id",
                Map.of("$ref", "c0:/stream_id", "was", 42), "stream_ids", List.of(Map.of("$stream", 3))));
        assertThat(first.steps().get(3).error()).isTrue();

        final Turn second = script.turns().get(1);
        assertThat(second.user()).isEqualTo(UserKind.SAID);
        assertThat(second.text()).isEqualTo(ChatReplayConverter.PROMOTE_NO);
        // A UUID a key holds is referenced; one no result gave is kept.
        assertThat(second.steps().getFirst().arguments()).isEqualTo(Map.of("destinations",
                Map.of("${c0:/uuid#0}", "/Feeds", OTHER, "keep")));

        assertThat(script.beyondStream()).isEqualTo(1L);
        // No upload_sample here stored a sample to have stored them before.
        assertThat(script.beyondFirst()).isFalse();
        assertThat(script.forms()).hasSize(1);
        // Each answer with the question it answered, where the run kept it.
        assertThat(script.sides()).hasSize(2);
        assertThat(script.sides().getFirst().keys()).containsExactly("notes", "verdict");
        assertThat(script.sides().getFirst().question()).isNull();
        assertThat(script.sides().get(1).question()).isEqualTo("Event type Delete-File: keep it?");
        assertThat(script.outcome()).isEqualTo(new Outcome(true, true, 3, 3, List.of("logon"),
                Map.of("run_checks", Map.of("a", true, "b", false))));
        assertThat(ChatReplayScript.parse(script.toJson())).isEqualTo(script);
    }

    @Test
    void anIdIsTakenFromTheLatestResultGivingAnIdOfItsKind() {
        final List<String> transcript = List.of(
                assistant("m1", use("u1", "upload_sample", Map.of("feed", "F"))),
                result("u1", "{\"stream_id\":1,\"census\":{\"streams\":5,\"streams_read_now\":1}}", false),
                assistant("m2", use("u2", "create_processor_filter", Map.of("stream_ids", List.of(1)))),
                result("u2", "{\"filter_id\":1,\"stream_ids\":[1]}", false),
                assistant("m3", use("u3", "wait_for_processing", Map.of("filter_id", 1, "stream_ids", List.of(1),
                        "stream_id", 5))),
                result("u3", "{}", false),
                finished("Done."));
        final ChatReplayScript script = ChatReplayConverter.convert(transcript,
                Map.of("build", "eval-01-1", "decisions", List.of()), List.of(), "here", EvalCases.load("01_csv_vpn"));

        // A filter's id from the filter's result, not a stream's of the same value; a stream's from the latest; a
        // count is no id.
        assertThat(script.steps().get(2).arguments()).isEqualTo(Map.of(
                "filter_id", Map.of("$ref", "c1:/filter_id", "was", 1),
                "stream_ids", List.of(Map.of("$ref", "c1:/stream_ids/0", "was", 1)),
                "stream_id", Map.of("$stream", 5)));
        assertThat(ChatReplayConverter.idFamily("events")).isEqualTo("stream");
        assertThat(ChatReplayConverter.idFamily("processor_filter_id")).isEqualTo("filter");
        assertThat(ChatReplayConverter.idFamily("task_ids")).isEqualTo("task");
    }

    @Test
    void aTurnAfterCommandsHandedOverStartsWithWhatCameOfThem() {
        final List<String> transcript = List.of(
                assistant("m1", use("u1", "upload_sample", Map.of("feed", "F"))),
                result("u1", "{\"commands\":[{\"file\":\"a.json\",\"bash\":\"curl\"}]}", false),
                finished("Run these."),
                assistant("m2", use("u2", "build_status", Map.of("build", "b"))),
                result("u2", "{}", false),
                finished("Done."));
        final ChatReplayScript script = ChatReplayConverter.convert(transcript,
                Map.of("build", "eval-01-1", "decisions", List.of("done")), List.of(), "here",
                EvalCases.load("01_csv_vpn"));

        assertThat(script.turns()).extracting(Turn::user).containsExactly(UserKind.SAID, UserKind.ACTED);
        assertThat(script.turns().get(1).text()).isNull();
    }

    @Test
    void theReplayerTakesReferencesFromItsOwnResultsAndStopsWhereTheChatDiffers() {
        final ChatReplayScript script = new ChatReplayScript("01_csv_vpn", "here", "b", "F", List.of(
                new Turn(UserKind.SAID, "Go", List.of(
                        new Step("create_feed", null, Map.of("name", "F"), false, null, false, true),
                        new Step("upload_sample", "Uploading", Map.of("stream_id", Map.of("$ref", "c0:/stream_id")),
                                false, "needs_showing", false, true),
                        new Step("upload_sample", null, Map.of("stream_id", Map.of("$ref", "c0:/stream_id")), false,
                                null, true, true),
                        new Step("describe_feed", null, Map.of("feed", "${c0:/uuid#0}"), false, null, false, true)),
                        "All done.")), List.of(), List.of(), new Outcome(true, true, 0, 0, List.of(), Map.of()), null,
                false);
        final List<EvalChat.Call> calls = new ArrayList<>();
        final List<ChatReplayer.Played> played = new ArrayList<>();
        final ChatReplayer replayer = new ChatReplayer(script, () -> calls, played::add, path -> null, n -> 100 + n,
                tool -> {
                });
        final Map<String, Object> request = Map.of("tools", List.of());
        replayer.startTurn(0);

        assertThat(replayer.apply(request)).isEqualTo(Reply.called("create_feed", "{\"name\":\"F\"}"));
        calls.add(call("create_feed", "{\"uuid\":\"" + DOC + "\",\"stream_id\":7}\n\nA reminder.", false));
        assertThat(replayer.apply(request)).isEqualTo(Reply.calledSaying("Uploading", "upload_sample",
                "{\"stream_id\":7}"));
        // The chat showed and asked in one call: the call made again is left out.
        calls.add(call("upload_sample", "{\"status\":\"stored\"}", false));
        assertThat(replayer.apply(request)).isEqualTo(Reply.called("describe_feed", "{\"feed\":\"" + DOC + "\"}"));
        assertThat(replayer.differences()).singleElement().asString().contains("not made again");
        // Refused where the run's ran: the replay stops there.
        calls.add(call("describe_feed", "No such feed", true));
        assertThat(replayer.apply(request).answer()).contains("stopped at call 3");
        assertThat(replayer.divergence()).isNotNull();
        assertThat(replayer.divergence().describe()).contains("call 3").contains("the chat refused it")
                .contains("No such feed");
        assertThat(played).extracting(ChatReplayer.Played::tool).containsExactly("create_feed", "upload_sample");
    }

    @Test
    void aCallMadeAgainWithOtherArgumentsIsStillMadeWhenTheChatAskedInOne() {
        final Map<String, Object> drafted = Map.of("index_name", "I", "events_stream_ids",
                List.of(Map.of("$ref", "c0:/stream_id", "was", 2)));
        final ChatReplayScript script = new ChatReplayScript("01_csv_vpn", "here", "b", "F", List.of(
                new Turn(UserKind.SAID, "Go", List.of(
                        new Step("upload_sample", null, Map.of(), false, null, false, true),
                        new Step("draft_index_mapping", null, drafted, false, "needs_showing", false, true),
                        new Step("draft_index_mapping", null, Map.of("index_name", "I", "events_stream_ids",
                                List.of(Map.of("$ref", "c0:/stream_id", "was", 2)), "changes", Map.of("fields",
                                        List.of(Map.of("name", "GatewayName")))), false, "needs_showing", true, true),
                        new Step("draft_index_mapping", null, Map.of("index_name", "I", "events_stream_ids",
                                List.of(Map.of("$ref", "c1:/events/0", "was", 2)), "changes", Map.of("fields",
                                        List.of(Map.of("name", "GatewayName"))), "user_answer", "true"), false, null,
                                true, true)),
                        "Done.")), List.of(), List.of(), new Outcome(true, true, 0, 0, List.of(), Map.of()), null,
                false);
        final List<EvalChat.Call> calls = new ArrayList<>();
        final ChatReplayer replayer = new ChatReplayer(script, () -> calls, played -> {
        }, path -> null, n -> null, tool -> {
        });
        final Map<String, Object> request = Map.of("tools", List.of());
        replayer.startTurn(0);

        replayer.apply(request);
        calls.add(call("upload_sample", "{\"stream_id\":2,\"events\":[2]}", false));
        replayer.apply(request);
        // The chat put the draft to the user at once: the run's next call, which changes the plan, is the agent's own
        // and is made; the call after it, the same again with its answer, is left out.
        calls.add(call("draft_index_mapping", "{\"status\":\"confirmed\"}", false));
        final Reply changed = replayer.apply(request);
        assertThat(changed.tool()).isEqualTo("draft_index_mapping");
        assertThat(JsonUtil.readValue(changed.argumentsJson(), Map.class)).isEqualTo(Map.of("index_name", "I",
                "events_stream_ids", List.of(2), "changes", Map.of("fields", List.of(Map.of("name", "GatewayName")))));
        calls.add(call("draft_index_mapping", "{\"status\":\"confirmed\"}", false));
        assertThat(replayer.apply(request)).isEqualTo(Reply.answered("Done."));
        assertThat(replayer.divergence()).isNull();
        assertThat(ChatReplayer.repeats(drafted, Map.of("index_name", "I", "events_stream_ids",
                List.of(Map.of("$ref", "c3:/events/0", "was", 2)), "answered", true))).isTrue();
        assertThat(ChatReplayer.repeats(drafted, Map.of("index_name", "I", "events_stream_ids",
                List.of(Map.of("$ref", "c0:/stream_id", "was", 3))))).isFalse();
    }

    @Test
    void aStreamNoResultGaveIsTheReplaysStreamThatStandsForIt() {
        final ChatReplayScript script = new ChatReplayScript("01_csv_vpn", "here", "b", "F", List.of(
                new Turn(UserKind.SAID, "Go", List.of(), "Done.")), List.of(), List.of(),
                new Outcome(true, true, 0, 0, List.of(), Map.of()), null, false);
        final ChatReplayer replayer = new ChatReplayer(script, List::of, played -> {
        }, path -> null, n -> 100 + n, tool -> {
        });

        assertThat(replayer.resolved(Map.of("$stream", 2))).isEqualTo(102L);
        replayer.sameStream(2, 55);
        assertThat(replayer.resolved(List.of(Map.of("$stream", 2)))).isEqualTo(List.of(55L));
        // A reference the replay's results can't give, to a stream it knows the run's for.
        assertThat(replayer.resolved(Map.of("$ref", "c0:/stream_ids/1", "was", 2))).isEqualTo(55L);
    }

    @Test
    void aResultInWordsWhereTheRunsGaveAResultIsADivergence() {
        final ChatReplayScript script = new ChatReplayScript("01_csv_vpn", "here", "b", "F", List.of(
                new Turn(UserKind.SAID, "Go", List.of(
                        new Step("catalogue_event_types", null, Map.of(), false, "needs_showing", false, true)),
                        "Done.")), List.of(), List.of(), new Outcome(true, true, 0, 0, List.of(), Map.of()), null,
                false);
        final List<EvalChat.Call> calls = new ArrayList<>();
        final ChatReplayer replayer = new ChatReplayer(script, () -> calls, played -> {
        }, path -> null, n -> null, tool -> {
        });
        replayer.startTurn(0);

        replayer.apply(Map.of());
        calls.add(call("catalogue_event_types", "Not put to the user: an element is left empty.", false));
        assertThat(replayer.apply(Map.of()).answer()).contains("stopped at call 0");
        assertThat(replayer.divergence().chat()).contains("in words");
    }

    @Test
    void aResultInWordsIsNoDivergenceWhereTheToolsTextIsWordsBesideTheStructuredContentTheRunsClientWasGiven() {
        final ChatReplayScript script = new ChatReplayScript("01_csv_vpn", "here", "b", "F", List.of(
                new Turn(UserKind.SAID, "Go", List.of(
                        new Step("get_instructions", null, Map.of(), false, null, false, true)),
                        "Done.")), List.of(), List.of(), new Outcome(true, true, 0, 0, List.of(), Map.of()), null,
                false);
        final List<EvalChat.Call> calls = new ArrayList<>();
        final ChatReplayer replayer = new ChatReplayer(script, () -> calls, played -> {
        }, path -> null, n -> null, tool -> {
        }).inWordsAt(Set.of(0));
        replayer.startTurn(0);

        assertThat(replayer.apply(Map.of())).isEqualTo(Reply.called("get_instructions", "{}"));
        assertThat(replayer.sending()).isZero();
        calls.add(call("get_instructions", "No AGENTS docs apply there.", false));
        assertThat(replayer.apply(Map.of())).isEqualTo(Reply.answered("Done."));
        assertThat(replayer.divergence()).isNull();
        assertThat(replayer.differences()).singleElement().asString().contains("in words");
    }

    @Test
    void theReplayerTurnsOnAToolsGroupFirst() {
        final ChatReplayScript script = new ChatReplayScript("01_csv_vpn", "here", "b", "F", List.of(
                new Turn(UserKind.SAID, "Go", List.of(
                        new Step("step_sample", null, Map.of(), false, null, false, true)), "Done.")),
                List.of(), List.of(), new Outcome(true, true, 0, 0, List.of(), Map.of()), null, false);
        final List<EvalChat.Call> calls = new ArrayList<>();
        final ChatReplayer replayer = new ChatReplayer(script, () -> calls, played -> {
        }, path -> "{\"ok\":true}", n -> null, tool -> {
        });
        final Map<String, Object> request = Map.of("tools", List.of(
                Map.of("function", Map.of("name", "ls", "description", "Lists")),
                Map.of("function", Map.of("name", "activate_stepping", "description",
                        "Turns on: step_sample, step_records."))));
        replayer.startTurn(0);

        assertThat(replayer.apply(request)).isEqualTo(Reply.called("activate_stepping", "{}"));
        calls.add(call("activate_stepping", "On.", false));
        assertThat(replayer.apply(request)).isEqualTo(Reply.called("step_sample", "{}"));
        calls.add(call("step_sample", "The result was too large to show in full (9 characters, 1 lines), so it has "
                                      + "been saved to the workspace file /outputs/turn-1/call-3.txt. It starts",
                false));
        assertThat(replayer.apply(request)).isEqualTo(Reply.answered("Done."));
        assertThat(replayer.played().getFirst().parsed()).isEqualTo(Map.of("ok", true));
        assertThat(replayer.divergence()).isNull();
    }

    @Test
    void formsAreMatchedByTheirMessagesWithoutLinksAndUuids() {
        final ReplayForms forms = new ReplayForms(List.of(
                new ChatReplayScript.RecordedForm("Claude Code wants to use Stroom's create_feed tool", "accept",
                        Map.of()),
                new ChatReplayScript.RecordedForm("Keep [the feed](https://x/?action=open-doc&uuid=" + DOC
                                                  + ") as it is? Details are in the chat above.", "accept",
                        Map.of("keep_" + DOC, true, "note", "fine")),
                new ChatReplayScript.RecordedForm("Delete it?", "decline", Map.of())));
        final Map<String, Object> schema = Map.of("title", "Keep", "properties", Map.of(
                "keep_" + OTHER, Map.of("type", "boolean"),
                "note", Map.of("type", "string"),
                "when", Map.of("type", "string", "default", "now")));

        assertThat(forms.apply(new EvalChat.Form(1, "t", "Keep the feed as it is?", schema, List.of())))
                .isEqualTo(Map.of("keep_" + OTHER, "true", "note", "fine", "when", "now"));
        assertThat(forms.apply(new EvalChat.Form(2, "t", "Delete it?", Map.of(), List.of()))).isNull();
        assertThat(forms.apply(new EvalChat.Form(3, "t", "Something new?", Map.of(), List.of()))).isEmpty();
        assertThat(forms.unmatched()).singleElement().asString().contains("Something new?");
        assertThat(forms.unasked()).isEmpty();
    }

    @Test
    void aCallMadeAgainWithConfirmIsLeftOutWhereTheChatShowedAndAskedInOne() {
        final ChatReplayScript script = new ChatReplayScript("01_csv_vpn", "here", "b", "F", List.of(
                new Turn(UserKind.SAID, "Go", List.of(
                        new Step("catalogue_event_types", null, Map.of("build", "b"), false, "needs_showing", false,
                                true),
                        new Step("catalogue_event_types", null, Map.of("build", "b", "confirm", true), false,
                                "start_from_existing", true, true),
                        new Step("copy_pipeline", null, Map.of("build", "b"), false, null, false, true),
                        new Step("set_shape_handling", null, Map.of("build", "b"), false, "needs_showing", false,
                                true),
                        new Step("set_shape_handling", null, Map.of("build", "b", "confirm", true), false,
                                "needs_showing", true, true),
                        new Step("set_shape_handling", null, Map.of("build", "b", "confirm", true), false, null,
                                true, true),
                        new Step("describe_feed", null, Map.of("feed", "F"), false, null, false, true)),
                        "All done.")), List.of(), List.of(), new Outcome(true, true, 0, 0, List.of(), Map.of()), null,
                false);
        final List<EvalChat.Call> calls = new ArrayList<>();
        final ChatReplayer replayer = new ChatReplayer(script, () -> calls, played -> {
        }, path -> null, n -> 100 + n, tool -> {
        });
        final Map<String, Object> request = Map.of("tools", List.of());
        replayer.startTurn(0);

        assertThat(replayer.apply(request)).isEqualTo(Reply.called("catalogue_event_types", "{\"build\":\"b\"}"));
        // The chat showed and asked in one call, giving what the run's call made again (with confirm) gave.
        calls.add(call("catalogue_event_types", "{\"status\":\"start_from_existing\"}", false));
        assertThat(replayer.apply(request)).isEqualTo(Reply.called("copy_pipeline", "{\"build\":\"b\"}"));
        assertThat(replayer.differences()).singleElement().asString().contains("not made again");
        calls.add(call("copy_pipeline", "{\"name\":\"P\"}", false));
        assertThat(replayer.apply(request)).isEqualTo(Reply.called("set_shape_handling", "{\"build\":\"b\"}"));
        // The run stopped twice to show first (one form after another); the chat's one call did it all.
        calls.add(call("set_shape_handling", "{\"handling\":\"drop\"}", false));
        assertThat(replayer.apply(request)).isEqualTo(Reply.called("describe_feed", "{\"feed\":\"F\"}"));
        assertThat(replayer.differences()).hasSize(3);
    }

    @Test
    void aTickListIsAnsweredByTheRunsTicksTheChatsFormOffers() {
        final ReplayForms forms = new ReplayForms(List.of(
                new ChatReplayScript.RecordedForm("Create the dashboard?", "accept",
                        Map.of("value", true, "columns", List.of("EventTime", "UserId", "Gone")))));
        final Map<String, Object> schema = Map.of("title", "Dashboard columns", "properties", Map.of(
                "value", Map.of("type", "boolean"),
                "columns", Map.of("type", "array", "items", Map.of("type", "string",
                        "enum", List.of("EventTime", "UserId", "TypeId")))));

        assertThat(forms.apply(new EvalChat.Form(1, "t", "Create the dashboard?", schema, List.of())))
                .isEqualTo(Map.of("value", "true", "columns", "[\"EventTime\",\"UserId\"]"));
        assertThat(forms.notes()).singleElement().asString().contains("Gone");
    }

    @Test
    void aReplayLosesWhatTheRunPassedAndNotesWhatItDoesNotScore() {
        final Outcome run = new Outcome(true, true, 3, 3, List.of("a", "b"), Map.of("run_checks",
                Map.of("kept", true, "lost", true, "failed anyway", false, "held back", true)));
        final Map<String, Object> replay = Map.of("stage1", true, "indexed", false, "events", 3, "valid_events", 2,
                "type_ids", List.of("b", "a"), "run_checks", List.of(
                        Map.of("check", "kept", "passed", true),
                        Map.of("check", "lost", "passed", false),
                        Map.of("check", "failed anyway", "passed", List.of())));
        final List<String> notScored = new ArrayList<>();

        assertThat(TestE2eChatReplay.compared(run, replay, notScored))
                .containsExactlyInAnyOrder("indexed", "valid events: 3 in the run, 2 in the replay",
                        "run_checks: lost");
        assertThat(notScored).containsExactly("run_checks: held back");
    }

    @Test
    void firstJsonLeavesOutWhatFollowsTheResult() {
        assertThat(ChatReplayer.firstJson("{\"a\":\"}{\\\"\"}\n\nNote")).isEqualTo("{\"a\":\"}{\\\"\"}");
        assertThat(ChatReplayer.firstJson("plain")).isEqualTo("plain");
    }

    private static EvalChat.Call call(final String tool, final String text, final boolean error) {
        return new EvalChat.Call(1, tool, "{}", error, text, List.of());
    }

    private static String assistant(final String id, final Map<?, ?>... blocks) {
        return JsonUtil.writeValueAsString(Map.of("type", "assistant", "message", Map.of("id", id, "content",
                List.of(blocks))), false);
    }

    private static Map<String, Object> text(final String text) {
        return Map.of("type", "text", "text", text);
    }

    private static Map<String, Object> use(final String id, final String tool, final Map<String, Object> input) {
        return Map.of("type", "tool_use", "id", id, "name", ChatReplayConverter.PREFIX + tool, "input", input);
    }

    private static String result(final String id, final String text, final boolean error) {
        return JsonUtil.writeValueAsString(Map.of("type", "user", "message", Map.of("content", List.of(Map.of(
                "type", "tool_result", "tool_use_id", id, "is_error", error, "content", List.of(Map.of("type",
                        "text", "text", text)))))), false);
    }

    private static String finished(final String text) {
        return JsonUtil.writeValueAsString(Map.of("type", "result", "result", text), false);
    }

    @Test
    void aDivergenceOnlyTheChatMakesFails() {
        final TestE2eChatReplay.Result chat = diverged(12);

        assertThatThrownBy(() -> TestE2eChatReplay.judged("s", chat, new TestE2eChatReplay.Result(null, null,
                List.of()))).isInstanceOf(AssertionError.class).hasMessageContaining("where /mcp on this code doesn't");
        assertThatThrownBy(() -> TestE2eChatReplay.judged("s", chat, diverged(20)))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> TestE2eChatReplay.judged("s", chat, null)).isInstanceOf(AssertionError.class);
    }

    @Test
    void aDivergenceMcpMakesTooAtOrBeforeTheChatsIsReportedForRecordingAgain() {
        assertThatThrownBy(() -> TestE2eChatReplay.judged("s", diverged(12), diverged(12)))
                .isInstanceOf(TestAbortedException.class).hasMessageContaining("RE-RECORD NEEDED");
        assertThatThrownBy(() -> TestE2eChatReplay.judged("s", diverged(12), diverged(5)))
                .isInstanceOf(TestAbortedException.class);
    }

    @Test
    void aLostCheckIsTheChatsOnlyWhereMcpKeptIt() {
        final TestE2eChatReplay.Result chat = new TestE2eChatReplay.Result(null, null, List.of("indexed"));

        assertThatThrownBy(() -> TestE2eChatReplay.judged("s", chat, new TestE2eChatReplay.Result(null, null,
                List.of()))).isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> TestE2eChatReplay.judged("s", chat, new TestE2eChatReplay.Result(null, null,
                List.of("indexed")))).isInstanceOf(TestAbortedException.class);
        assertThatThrownBy(() -> TestE2eChatReplay.judged("s", chat, diverged(3)))
                .isInstanceOf(TestAbortedException.class);
    }

    @Test
    void aReplayThatFollowedTheRunPasses() {
        assertThatCode(() -> TestE2eChatReplay.judged("s", new TestE2eChatReplay.Result(null, null, List.of()),
                diverged(3))).doesNotThrowAnyException();
    }

    @Test
    void aSideCallIsAnsweredByTheRunsAnswerNamingWhatItAsksAbout() {
        final TestE2eChatReplay.Sides sides = new TestE2eChatReplay.Sides(List.of(
                new ChatReplayScript.SideAnswer(List.of("verdict"), "{\"verdict\":\"Logon-User keep\"}", null),
                new ChatReplayScript.SideAnswer(List.of("verdict"), "{\"verdict\":\"Delete-File drop\"}", null)));
        final Map<String, Object> schema = Map.of("properties", Map.of("verdict", Map.of("type", "string")));

        assertThat(sides.answer(schema, "", "Is the placement of Delete-File's path right?")).contains("Delete-File");
        assertThat(sides.answer(schema, "", "Is the placement of Logon-User's name right?")).contains("Logon-User");
        assertThat(sides.answer(schema, "", "Anything else?")).isEqualTo("{\"verdict\":\"\"}");
    }

    @Test
    void aSideCallIsMatchedByWhatItsOwnQuestionNamesNotTheWordsEveryQuestionOfItsKindHas() {
        final TestE2eChatReplay.Sides sides = new TestE2eChatReplay.Sides(List.of(
                new ChatReplayScript.SideAnswer(List.of("placements"),
                        "{\"placements\":[{\"field\":\"result\",\"path\":\"Outcome/Success\",\"map\":[{\"value\":"
                        + "\"ok\",\"to\":\"true\"}]}]}", null),
                new ChatReplayScript.SideAnswer(List.of("placements"),
                        "{\"placements\":[{\"field\":\"json.file.path\",\"path\":\"Source/File/Path\",\"map\":[]}]}",
                        null),
                new ChatReplayScript.SideAnswer(List.of("placements"), "{\"placements\":[]}", null)));
        final Map<String, Object> schema = Map.of("properties", Map.of("placements", Map.of("type", "array")));
        final String system = "Answer {\"placements\": [{\"field\": ..., \"path\": ..., \"map\": [{\"value\": ..., "
                              + "\"to\": ...}]}], e.g. Outcome/Success true where the element takes set values.";

        // The words of the kind's own instructions name the first answer more, but the question names the second's
        // field.
        assertThat(sides.answer(schema, system, "Event type Download-File. Fields: json.file.path; e.g. '/a.xlsx'"))
                .contains("json.file.path");
        // A question naming none of the answers' own words: the answer placing nothing, not one naming other fields.
        assertThat(sides.answer(schema, system, "Event type Seal-Vault. Fields: none"))
                .isEqualTo("{\"placements\":[]}");
        assertThat(sides.answer(schema, system, "Event type Logon-Admin. Fields: result; e.g. 'ok'"))
                .contains("Outcome/Success");
    }

    @Test
    void aSideCallIsAnsweredByTheRunsAnswerToTheQuestionItAsks() {
        final TestE2eChatReplay.Sides sides = new TestE2eChatReplay.Sides(List.of(
                new ChatReplayScript.SideAnswer(List.of("placements"),
                        "{\"placements\":[{\"field\":\"event.MailboxOwnerUPN\",\"path\":\"User/EmailAddress\"}]}",
                        "Event type Create-InboxRule. Fields: event.MailboxOwnerUPN; event.Parameters"),
                new ChatReplayScript.SideAnswer(List.of("placements"), "{\"placements\":[]}",
                        "Event type Read-MailItems. Fields: event.MailboxOwnerUPN; event.MailboxGuid"),
                new ChatReplayScript.SideAnswer(List.of("placements"),
                        "{\"placements\":[{\"field\":\"event.MailboxGuid\",\"path\":\"Source/Id\"}]}",
                        "Event type Send-Mail. Fields: event.MailboxGuid; event.Item.Recipients")));
        final Map<String, Object> schema = Map.of("properties", Map.of("placements", Map.of("type", "array")));

        // Asked in another order than the run's: each gets the answer to its own question, not the one naming most
        // of it.
        assertThat(sides.answer(schema, "", "Event type Read-MailItems. Fields: event.MailboxOwnerUPN; "
                                            + "event.MailboxGuid")).isEqualTo("{\"placements\":[]}");
        // A question worded a little differently now: the answer to the run's question most like it.
        assertThat(sides.answer(schema, "", "Event type Send-Mail (2 records). Fields: event.MailboxGuid; "
                                            + "event.Item.Recipients")).contains("Source/Id");
        assertThat(sides.answer(schema, "", "Event type Create-InboxRule. Fields: event.MailboxOwnerUPN; "
                                            + "event.Parameters")).contains("User/EmailAddress");
    }

    private static TestE2eChatReplay.Result diverged(final int call) {
        return new TestE2eChatReplay.Result(new ChatReplayer.Divergence(call, 0, "t", "{}", "ran",
                "the chat refused it", "Error"), null, List.of());
    }
}
