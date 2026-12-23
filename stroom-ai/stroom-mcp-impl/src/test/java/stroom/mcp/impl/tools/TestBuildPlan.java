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
import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.docref.DocRef;
import stroom.security.api.SecurityContext;
import stroom.util.shared.UserRef;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The plan with its state, and `next` in results.
class TestBuildPlan {

    private static final ToolSession SESSION = new ToolSession(ToolSession.Kind.MCP, "s1",
            new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"));

    private final FakeBuildFacts facts = new FakeBuildFacts();
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final Consent consent = new Consent(() -> Mockito.mock(AiAuditLog.class));
    private final BuildWorld world = new BuildWorld();
    private final BuildPlan plan = new BuildPlan(facts, world.guard(), consent, new BuildMemory());

    TestBuildPlan() {
        Mockito.when(securityContext.getUserRef()).thenReturn(UserRef.builder().uuid("u1").build());
    }

    @Test
    void theChecklistCoversBothStagesInOrder() {
        final List<Object> steps = BuildPlan.checklist().stream().map(step -> step.get("step")).toList();
        assertThat(steps.subList(0, 3)).containsExactly("feed", "samples", "converter");
        assertThat(steps.getLast()).isEqualTo("promoted");
        assertThat(steps.indexOf("stepped")).isLessThan(steps.indexOf("processed"));
        assertThat(steps.indexOf("processed")).isLessThan(steps.indexOf("documented"));
        // Fields processing reported as read by no rule are decided before the Events are checked.
        assertThat(steps.indexOf("processed")).isLessThan(steps.indexOf("unmapped"));
        assertThat(steps.indexOf("unmapped")).isLessThan(steps.indexOf("validated"));
        assertThat(steps.indexOf("documented")).isLessThan(steps.indexOf("index"));
        assertThat(BuildPlan.onboardingChecklist()).hasSize(18);
        // The samples surveyed before their kinds are classified: the survey alone finds an aggregated feed.
        assertThat(steps.indexOf("converter")).isLessThan(steps.indexOf("surveyed"));
        assertThat(steps.indexOf("surveyed")).isLessThan(steps.indexOf("source_types"));
        assertThat(steps.indexOf("source_types")).isLessThan(steps.indexOf("catalogue"));
    }

    @Test
    void resultsCarryTheNextStepUntilPromotion() {
        final Map<String, Object> samples = Map.of("step", "samples", "do", "upload", "tools", "upload_sample");
        assertThat(planWithNext(samples).withNext(context(), "b", result("type", "Feed")))
                .containsEntry("next", samples)
                .containsEntry("done", false);
        final Map<String, Object> promoted = Map.of("step", "promoted", "do", "promote", "tools", "promote_build");
        assertThat(planWithNext(promoted).withNext(context(), "b", result("type", "Feed"))).doesNotContainKey("done");
        // A confirmation round, or no build, passes through untouched; a failing status never fails the write.
        assertThat(plan.withNext(context(), "b", result("status", "needs_confirmation")))
                .isEqualTo(Map.of("status", "needs_confirmation"));
        assertThat(plan.withNext(context(), null, result("x", 1))).isEqualTo(Map.of("x", 1));
        facts.docsFail = new RuntimeException("stroom down");
        assertThat(plan.withNext(context(), "b", result("x", 1))).isEqualTo(Map.of("x", 1));
    }

    @Test
    void nextSaysWhatToDoWhenItsToolIsHidden() {
        // With create_pipeline hidden in a VS Code tool group, an agent may write a handoff note and stop.
        final Map<String, Object> next = Map.of("step", "pipeline", "call", Map.of("tool", "create_pipeline",
                "arguments", Map.of()));
        final Map<?, ?> shown = (Map<?, ?>) planWithNext(next).withNext(context(), "b", result("ok", true))
                .get("next");
        assertThat(String.valueOf(shown.get("if_missing")))
                .startsWith("create_pipeline not in your tool list? Call the activate_* tool")
                // A model may make hundreds of calls to made-up activate_* names; only listed ones, else ask.
                .contains("Only a name your list shows")
                .contains("ask the user to enable create_pipeline");
    }

    @Test
    void whatToDoWhenANextToolIsHiddenIsSaidOnceASessionForEachTool() {
        final List<Map<String, Object>> steps = new ArrayList<>();
        final BuildPlan once = new BuildPlan(facts, world.guard(), consent, new BuildMemory()) {
            @Override
            public Optional<Map<String, Object>> nextStep(final String build, final DocRef made) {
                return Optional.of(steps.getLast());
            }
        };
        steps.add(Map.of("step", "pipeline", "call", Map.of("tool", "create_pipeline", "arguments", Map.of())));

        assertThat(nextOf(once.withNext(context(), "b", result("ok", true))))
                .containsKey("if_missing");
        // The same tool named again in the session: the next step alone.
        assertThat(nextOf(once.withNext(context(), "b", result("ok", true))))
                .doesNotContainKey("if_missing");
        // Another tool is told of once too, and the first in another session.
        steps.add(Map.of("step", "stepped", "call", Map.of("tool", "step_sample", "arguments", Map.of())));
        assertThat(String.valueOf((nextOf(once.withNext(context(), "b", result("ok", true))))
                .get("if_missing"))).startsWith("step_sample not in your tool list?");
        steps.add(Map.of("step", "pipeline", "call", Map.of("tool", "create_pipeline", "arguments", Map.of())));
        final ToolCallContext other = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s2",
                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client"))).build();
        assertThat(nextOf(once.withNext(other, "b", result("ok", true)))).containsKey("if_missing");
    }

    @Test
    void theResultTellsTheAgentTheUserChangedTheName() {
        final Consent.Request request = Consent.Request.confirmation("create_feed", "Create feed", Map.of())
                .withEditable("name", "Feed name", "FIREWALL-EDGE-V1.0");
        final ToolCallContext renamed = asking(new ElicitResult(ElicitResult.Action.ACCEPT,
                Map.of("name", "ACME-FW-V1.0")));
        consent.require(new ToolCall("1", "create_feed", "{}"), renamed, request);
        final Map<String, Object> result = planWithNext(null).withNext(renamed, "b",
                result("type", "Feed", "name", "ACME-FW-V1.0"));
        assertThat(result.get("changed_by_user")).isEqualTo(Map.of("name", "ACME-FW-V1.0"));
        assertThat(String.valueOf(result.get("note")))
                .contains("from 'FIREWALL-EDGE-V1.0' to 'ACME-FW-V1.0': use 'ACME-FW-V1.0' from here on");
        // Accepted as proposed: nothing to say.
        final ToolCallContext same = asking(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of()));
        consent.require(new ToolCall("1", "create_feed", "{}"), same, request);
        assertThat(planWithNext(null).withNext(same, "b", result("type", "Feed"))).doesNotContainKey("changed_by_user");
    }

    @Test
    void theBuildIsRememberedForTheSession() {
        assertThatThrownBy(() -> plan.resolveBuild(context(), null, "create_feed"))
                .hasMessage("create_feed needs build: the build this work belongs to, as start_onboarding or "
                            + "start_build named it (e.g. 'onboard-acme-door'). build_status shows a build's state.");
        assertThat(plan.resolveBuild(context(), "b1", "create_feed")).isEqualTo("b1");
        assertThat(plan.resolveBuild(context(), null, "create_feed")).isEqualTo("b1");
        planWithNext(null).withNext(context(), "b2", result("x", 1));
        // Another session doesn't share it.
        final ToolCallContext other = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "s2",
                SESSION.caller())).build();
        assertThatThrownBy(() -> plan.resolveBuild(other, null, "create_feed")).isInstanceOf(ToolRefusal.class);
    }

    @Test
    void theBuildOfAManagedDocumentIsItsFolders() {
        final DocRef managed = world.inBuild("b1", "XSLT", "X", "x");
        final DocRef production = world.add("XSLT", "Prod", world.folder("System/" + BuildWorld.WORKSPACE + "/b1")
                .uuid, "prod").docRef();
        assertThat(plan.buildOf(managed)).contains("b1");
        // Not managed, whatever folder it is in.
        assertThat(plan.buildOf(production)).isEmpty();
        assertThat(planWithNext(null).nextFor(context(), production, result("x", 1))).isEqualTo(Map.of("x", 1));
    }

    @Test
    void nextIsOneCallWithWhatTheBuildAlreadyKnows() {
        // A small model given a list of tools for the next step deliberated between them until its context ran out.
        BuildPlan.NextCall call = BuildPlan.nextCall("stepped", BuildPlan.CallArgs.of("acme-v1", List.of("ACME"),
                List.of(7L, 8L), List.of(), "p-1", null));
        assertThat(call.call()).isEqualTo(Map.of("tool", "step_sample", "arguments", Map.of("pipeline_uuid", "p-1",
                "stream_ids", List.of(7L, 8L))));
        assertThat(call.then()).contains("build_translation_xslt uuid=");
        call = BuildPlan.nextCall("indexed", BuildPlan.CallArgs.of("acme-v1", List.of("ACME"), List.of(7L),
                List.of(9L), "p-1", "p-2"));
        assertThat(call.call().get("arguments")).isEqualTo(Map.of("pipeline_uuid", "p-2", "stream_ids", List.of(9L),
                "source_pipeline_uuid", "p-1"));
        // Every step has one.
        for (final Map<String, Object> step : BuildPlan.checklist()) {
            assertThat(BuildPlan.nextCall(String.valueOf(step.get("step")), BuildPlan.CallArgs.of("b", List.of("F"),
                    List.of(1L), List.of(2L), "p", "q")).call()).containsKeys("tool", "arguments");
        }
    }

    @Test
    void everyIndexingCallSaysWhatTheUserDoes() {
        final List<Object[]> cases = new ArrayList<>();
        for (final String processing : new String[]{null, "running", "finished", "disabled"}) {
            cases.add(new Object[]{"indexed", processing});
        }
        for (final String processing : new String[]{null, "running", "disabled"}) {
            cases.add(new Object[]{"processed", processing});
        }
        for (final Object[] each : cases) {
            final String step = (String) each[0];
            final String processing = (String) each[1];
            final BuildPlan.NextCall call = BuildPlan.nextCall(step, new BuildPlan.CallArgs("b", List.of("F"),
                    List.of(1L), List.of(2L), "p", "q", processing, Map.of("uuid", "i", "backend", "lucene"),
                    List.of(), false, null, null, null, null, null, null, null));
            // The sample's filter is created once the user approves it; one left disabled is waited on only once the
            // user enables it.
            if (processing == null) {
                assertThat(call.then()).as(step).contains("approves it in a form");
            }
            if ("disabled".equals(processing)) {
                assertThat(call.then()).as(step).contains("enable");
            }
        }
    }

    @Test
    void anIndexIsIndexedOnceVerifiedNotOnceStepped() {
        // Stepping the indexing pipeline clean must not count as indexed, or the plan leads on to promotion with
        // nothing agreed, committed or indexed.
        final Map<String, Object> unagreed = elasticStatus(false, false, List.of());
        final Map<String, Object> state = states(unagreed);
        assertThat(state.get("indexing_pipeline")).isEqualTo("done");
        assertThat(state.get("index_template")).isEqualTo("to do");
        assertThat(state.get("indexed")).isEqualTo("to do");
        final Map<?, ?> next = (Map<?, ?>) unagreed.get("next");
        assertThat(next.get("step")).isEqualTo("index_template");
        final Map<?, ?> call = (Map<?, ?>) next.get("call");
        assertThat(call.get("tool")).isEqualTo("propose_index_template");
        assertThat(((Map<?, ?>) call.get("arguments")).get("pipeline_uuid")).isEqualTo("ix");
        assertThat(String.valueOf(((Map<?, ?>) call.get("arguments")).get("example_template")))
                .startsWith("<the user's example index template");

        // Agreed: the processor filter, then the wait while it runs, then verify_index; done once that passes.
        final List<Map<?, ?>> nexts = new ArrayList<>();
        for (final List<Map<String, Object>> filters : List.of(List.<Map<String, Object>>of(),
                List.of(filter(false, true)), List.of(filter(true, true)), List.of(filter(false, false)))) {
            nexts.add((Map<?, ?>) elasticStatus(false, true, filters).get("next"));
        }
        assertThat(nexts).extracting(n -> (Object) n.get("step")).containsOnly("indexed");
        assertThat(nexts).extracting(n -> (Object) ((Map<?, ?>) n.get("call")).get("tool"))
                .containsExactly("create_processor_filter", "wait_for_processing", "verify_index",
                        "wait_for_processing");
        assertThat(String.valueOf(nexts.get(3).get("then"))).startsWith("only once the user says they enabled its "
                                                                         + "filter");
        final Map<?, ?> verify = (Map<?, ?>) ((Map<?, ?>) nexts.get(2).get("call")).get("arguments");
        assertThat(verify.get("index_uuid")).isEqualTo("ix-doc");
        assertThat(verify.get("backend")).isEqualTo("elasticsearch");

        final Map<String, Object> done = elasticStatus(true, true, List.of(filter(true, true)));
        assertThat(states(done).get("indexed")).isEqualTo("done");
        assertThat(((Map<?, ?>) done.get("next")).get("step")).isEqualTo("index_documented");
    }

    @Test
    void anIndexVerifiedOverEventsSinceReprocessedIsToIndexAgain() {
        // After the Events are reprocessed, the plan must not still say indexed, over an index of the Events the
        // reprocess replaced. The build's current Events are stream 9.
        facts.indexedStreams = List.of(9L);
        assertThat(states(elasticStatus(true, true, List.of(selecting(true, 9L)))).get("indexed"))
                .isEqualTo("done");

        // Verified over stream 8, since reprocessed into 9 (8 deleted): its finished filter doesn't count, a new
        // one is made.
        facts.indexedStreams = List.of(8L);
        facts.goneStreams = Set.of(8L);
        final Map<String, Object> stale = elasticStatus(true, true, List.of(selecting(true, 8L)));
        assertThat(states(stale).get("indexed")).isEqualTo("to do");
        final Map<?, ?> next = (Map<?, ?>) stale.get("next");
        assertThat(next.get("step")).isEqualTo("indexed");
        final Map<?, ?> call = (Map<?, ?>) next.get("call");
        assertThat(call.get("tool")).isEqualTo("create_processor_filter");
        assertThat(((Map<?, ?>) call.get("arguments")).get("stream_ids")).isEqualTo(List.of(9L));
        assertThat(String.valueOf(next.get("then"))).contains("dropped first");

        // The new filter on stream 9: waited for, then verified.
        final Map<?, ?> running = (Map<?, ?>) elasticStatus(true, true, List.of(selecting(true, 8L),
                selecting(false, 9L))).get("next");
        assertThat(((Map<?, ?>) running.get("call")).get("tool")).isEqualTo("wait_for_processing");
        final Map<?, ?> finished = (Map<?, ?>) elasticStatus(true, true, List.of(selecting(true, 8L),
                selecting(true, 9L))).get("next");
        assertThat(((Map<?, ?>) finished.get("call")).get("tool")).isEqualTo("verify_index");
    }

    // Where the plan's ECS fields have event.code and no event.type, an agent would offer the user event.type, a name
    // of the convention the index lacks, and lose a dozen calls over it. The suggested columns are the index's own, and
    // said to be.
    @Test
    void theSuggestedColumnsAreTheIndexsOwnFieldsAndSaidToBe() {
        facts.columns = List.of("@timestamp", "user.name", "host.name", "event.code");
        final Map<?, ?> finished = (Map<?, ?>) elasticStatus(false, true, List.of(selecting(true, 9L))).get("next");

        final String fields = String.valueOf(((Map<?, ?>) ((Map<?, ?>) finished.get("call")).get("arguments"))
                .get("fields"));

        assertThat(fields).startsWith("<the columns you suggest, e.g. @timestamp, user.name, host.name, "
                                      + "event.code (the index's own fields")
                .contains("the user ticks them in its form: don't ask them yourself");
        facts.columns = List.of();
        final Map<?, ?> none = (Map<?, ?>) elasticStatus(false, true, List.of(selecting(true, 9L))).get("next");
        assertThat(String.valueOf(((Map<?, ?>) ((Map<?, ?>) none.get("call")).get("arguments")).get("fields")))
                .contains("from the index's own fields, or leave out for the plan's");
    }

    @Test
    void aVerificationRecordedBeforeItsStreamsWereKeptStillCounts() {
        // A build verified before the record kept the streams isn't sent back to index again.
        facts.indexedStreams = List.of();
        assertThat(states(elasticStatus(true, true, List.of(filter(true, true)))).get("indexed"))
                .isEqualTo("done");
        assertThat(BuildPlan.staleIndex(List.of(), List.of(8L), Set.of(8L), false)).isFalse();
        // Deleted since, or left out of the current Events: stale.
        assertThat(BuildPlan.staleIndex(List.of(8L), List.of(), Set.of(8L), false)).isTrue();
        assertThat(BuildPlan.staleIndex(List.of(8L, 9L), List.of(8L), Set.of(), false)).isTrue();
        assertThat(BuildPlan.staleIndex(List.of(9L), List.of(8L), Set.of(), false)).isFalse();
        // A discovery build indexes raw streams, not Events.
        assertThat(BuildPlan.staleIndex(List.of(8L), List.of(8L), Set.of(8L), true)).isFalse();
    }

    @Test
    void anIndexVerifiedOverStreamsOlderThanTheListedOnesStillCounts() {
        // A busy feed: the streams verified are older than the newest streams the plan lists, but still there and
        // not replaced, so the index isn't stale.
        facts.indexedStreams = List.of(3L);
        assertThat(states(elasticStatus(true, true, List.of(selecting(true, 3L)))).get("indexed"))
                .isEqualTo("done");
    }

    @Test
    void aFilterSelectsTheStreamsItNamesById() {
        assertThat(BuildPlan.selectsAny(Map.of("selects", List.of("Id EQUALS 12", "Id EQUALS 13")), List.of(13L)))
                .isTrue();
        assertThat(BuildPlan.selectsAny(Map.of("selects", List.of("OR(Id EQUALS 12, Id EQUALS 13)",
                "Pipeline IS_DOC_REF ACME-Events")), List.of(12L))).isTrue();
        assertThat(BuildPlan.selectsAny(Map.of("selects", List.of("Id EQUALS 123")), List.of(12L))).isFalse();
        assertThat(BuildPlan.selectsAny(Map.of("selects", List.of("Feed EQUALS ACME")), List.of(12L))).isFalse();
        assertThat(BuildPlan.selectsAny(Map.of(), List.of(12L))).isFalse();
    }

    @Test
    void aDashboardWaitsWhileTheBuildsIndexingIsUnverified() {
        // An agent may skip the processor filter and verify_index, and propose a dashboard of its own over the last 24
        // hours, which shows none of the sample's events.
        elasticStatus(false, true, List.of());
        assertThat(plan.unverifiedIndexing("b")).hasValueSatisfying(said -> assertThat(said)
                .startsWith("No dashboard was proposed: build 'b' has an indexing pipeline whose indexing isn't "
                            + "verified yet")
                .contains("indexed: create_processor_filter")
                .contains("verify_index, which makes the build's -VERIFY dashboard"));

        elasticStatus(true, true, List.of(filter(true, true)));
        assertThat(plan.unverifiedIndexing("b")).isEmpty();
        assertThat(plan.unverifiedIndexing(null)).isEmpty();
        // No indexing pipeline yet: nothing to wait for.
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME"));
        assertThat(plan.unverifiedIndexing("b")).isEmpty();
    }

    @Test
    void nextSaysWhereThePlanStandsForTheAgentsTaskList() {
        // The agent's checklist must not stay on 'Process samples into Events' while the work goes on.
        final List<Map<String, Object>> steps = List.of(step("feed", "done"), step("covered", "not needed"),
                step("processed", "done"), step("validated", "to do"), step("documented", "to do"));
        assertThat(BuildPlan.progress(steps, "validated")).isEqualTo("step 3 of 4, validated; done: feed, processed");
    }

    @Test
    void theCoreToolsCarryTheirPlanStep() {
        assertThat(BuildPlan.onboardingLabel("create_pipeline")).isEqualTo("Onboarding step 7 of 18 (pipeline): ");
        assertThat(BuildPlan.onboardingLabel("start_onboarding")).isEqualTo("Onboarding start: ");
        assertThat(BuildPlan.onboardingLabel("build_status")).isEqualTo("Onboarding, any step: ");
        assertThat(BuildPlan.onboardingLabel("locate_event")).isEmpty();
    }

    @Test
    void aSamplesFormatSaysWhetherItNeedsATextConverter() {
        assertThat(BuildPlan.textFormat(FakeBuildFacts.profileOf("key=value")).get("needs_text_converter"))
                .isEqualTo(true);
        assertThat(BuildPlan.textFormat(FakeBuildFacts.profileOf("xml fragments")).get("needs_text_converter"))
                .isEqualTo(true);
        assertThat(BuildPlan.textFormat(FakeBuildFacts.profileOf("json lines")).get("needs_text_converter"))
                .isEqualTo(false);
        // Lines that aren't JSON: the Data Splitter route, as the JSONParser would stop at the first of them.
        final Map<String, Object> malformed = new LinkedHashMap<>(FakeBuildFacts.profileOf("json lines"));
        malformed.put("malformed_lines", List.of(3));
        assertThat(BuildPlan.textFormat(malformed)).containsEntry("format", "json lines (some not JSON)")
                .containsEntry("needs_text_converter", true);
    }

    @Test
    void theSamplesStepSendsEachFileFromTheUsersDiskNotItsText() {
        // `next` after create_feed must not name upload_sample with sample="<one file's text>": the agent would read
        // each file (cut at 2,000 characters) and upload its first two records. The plan's call is upload_sample with
        // files=, a command per file for the user's terminal; sample= only for text the user pasted.
        final Map<String, Object> status = plan.status("b", new DocRef("Feed", "f", "ACME"));
        final Map<?, ?> next = (Map<?, ?>) status.get("next");
        assertThat(next.get("step")).isEqualTo("samples");
        assertThat(next.get("call")).isEqualTo(Map.of("tool", "upload_sample", "arguments", Map.of("feed", "ACME",
                "files", List.of("<each sample file's path, as the user's terminal sees it>"))));
        assertThat(String.valueOf(next.get("then")))
                .contains("run each command it gives in the user's terminal")
                .contains("sample= is only for text the user pasted into the chat")
                .contains("From then on give tools stream_ids, not the text");
    }

    @Test
    void aJustCreatedDocCountsThoughTheListingLeavesItOut() {
        // create_feed's next must not name the feed step again, inviting a second feed.
        final Map<String, Object> status = plan.status("b", new DocRef("Feed", "f", "ACME"));
        assertThat(states(status).get("feed")).isEqualTo("done");
        assertThat(((Map<?, ?>) status.get("next")).get("step")).isEqualTo("samples");
    }

    @Test
    void eventsStreamsLeftOutAreNamedAndNotUsed() {
        // The documentation step must not name the Events of an earlier run, whose raw stream has been deleted.
        facts.eventsLeftOut = List.of(8L);

        final Map<String, Object> status = elasticStatus(false, true, List.of());

        assertThat(status.get("events_streams")).isEqualTo(List.of(9L));
        assertThat(status.get("events_streams_left_out")).isEqualTo(List.of(8L));
        assertThat(String.valueOf(status.get("events_left_out_note"))).contains("made from a raw stream since "
                                                                                + "deleted");
        assertThat(String.valueOf(status.get("next"))).doesNotContain("8]").doesNotContain("8,");
    }

    @Test
    void theSourceIsCataloguedBeforeTheDraftUnlessTheTranslationIsWritten() {
        // The agent proposes the source's event types and the user confirms them (catalogue_event_types) before the
        // translation is drafted (stroom-ai/DESIGN.md, Event type catalogue: the step is named catalogue).
        facts.catalogued = false;
        final Map<String, Object> status = plan.status("b", new DocRef("Feed", "f", "ACME"));
        assertThat(states(status).get("catalogue")).isEqualTo("to do");
        final List<Object> steps = BuildPlan.checklist().stream().map(step -> step.get("step")).toList();
        assertThat(steps.indexOf("catalogue")).isGreaterThan(steps.indexOf("converter"))
                .isLessThan(steps.indexOf("translation"));

        final BuildPlan.NextCall call = BuildPlan.nextCall(BuildPlan.CATALOGUE, BuildPlan.CallArgs.of("b",
                List.of("ACME"), List.of(7L), List.of(), null, null));
        assertThat(call.call()).isEqualTo(Map.of("tool", "catalogue_event_types", "arguments", Map.of("build", "b",
                "stream_ids", List.of(7L))));

        facts.catalogued = true;
        assertThat(states(plan.status("b", new DocRef("Feed", "f", "ACME"))).get("catalogue")).isEqualTo("done");

        // A translation saved from a mapping doesn't make it "not needed" (otherwise the catalogue is skipped after
        // three prompts): to do until catalogued.
        facts.catalogued = false;
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME"), FakeBuildFacts.doc("XSLT", "x", "ACME-T"));
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        assertThat(states(plan.status("b", null)).get("catalogue")).isEqualTo("to do");
        // A translation written by hand keeps no mapping: none needed.
        facts.mappings = Map.of();
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME"), FakeBuildFacts.doc("XSLT", "x", "ACME-T"),
                FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events"));
        facts.stages = Map.of("ev", "translation");
        assertThat(states(plan.status("b", null)).get("catalogue")).isEqualTo("not needed");
    }

    @Test
    void theSamplesAreSurveyedBeforeTheSourceIsCatalogued() {
        // An agent that classifies its own uploads straight away never finds the aggregated feed they came from, which
        // only the survey recognises.
        facts.catalogued = false;
        facts.ownRaw = List.of(7L);
        facts.docs = new ArrayList<>(List.of(FakeBuildFacts.doc("Feed", "f", "ACME")));
        assertThat(states(plan.status("b", null)).get("surveyed")).isEqualTo("to do");
        final BuildPlan.NextCall call = BuildPlan.nextCall("surveyed", BuildPlan.CallArgs.of("b", List.of("ACME"),
                List.of(7L), List.of(), null, null));
        assertThat(call.call()).isEqualTo(Map.of("tool", "survey_feed", "arguments", Map.of("feed", "ACME",
                "build", "b", "stream_ids", List.of(7L))));

        // Surveyed, or the survey refused for nothing readable (catalogue_event_types then goes on, saying so): done.
        facts.docs.add(FakeBuildFacts.doc("Documentation", "s", "ACME" + StroomBuildFacts.SURVEY));
        assertThat(states(plan.status("b", null)).get("surveyed")).isEqualTo("done");
        facts.docs.removeLast();
        // Read from the build's record, so a restart or another node sees it.
        facts.unreadableSurveys.put("ACME", "stream 7: nothing could be split");
        assertThat(states(plan.status("b", null)).get("surveyed")).isEqualTo("done");
        facts.unreadableSurveys.clear();

        // A translation mapping not catalogued yet: the survey the catalogue reads is to do; once catalogued, not
        // needed.
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME"), FakeBuildFacts.doc("XSLT", "x", "ACME-T"));
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        assertThat(states(plan.status("b", null)).get("surveyed")).isEqualTo("to do");
        facts.catalogued = true;
        assertThat(states(plan.status("b", null)).get("surveyed")).isEqualTo("not needed");
    }

    @Test
    void aReferenceDocTitledAsASurveyIsNoSurvey() {
        // A reference doc's title is free text: one ending " - Survey" is never the feed's survey doc.
        facts.catalogued = false;
        facts.ownRaw = List.of(7L);
        facts.docs = new ArrayList<>(List.of(FakeBuildFacts.doc("Feed", "f", "ACME"),
                FakeBuildFacts.doc("Documentation", "r", FeedDocNames.reference("ACME", "Vendor - Survey"))));

        assertThat(states(plan.status("b", null)).get("surveyed")).isEqualTo("to do");
    }

    @Test
    void fieldsProcessingReportsAsReadByNoRuleAreDecidedBeforeTheBuildGoesOn() {
        // Fields processing reports as read by no rule are put to the user (mapped, then reprocessed, or left out)
        // before the build goes on, not left silently unmapped.
        facts.unmapped = new LinkedHashMap<>(Map.of("dlp_policy", List.of(7L)));

        final Map<String, Object> status = elasticStatus(false, true, List.of());

        assertThat(((Map<?, ?>) status.get("next")).get("step")).isEqualTo("unmapped");
        assertThat(String.valueOf(status.get("next")))
                .contains("ask the user about each field in unmapped_fields", "reprocess_streams", "ignored_fields");
        assertThat(status.get("unmapped_fields")).isEqualTo(List.of(Map.of("field", "dlp_policy",
                "streams", List.of(7L))));

        // Mapped or left out: the XSLT names it, so none is reported, and the build goes on.
        facts.unmapped = new LinkedHashMap<>();
        final Map<String, Object> decided = elasticStatus(false, true, List.of());
        assertThat(decided).doesNotContainKey("unmapped_fields");
        assertThat(((Map<?, ?>) decided.get("next")).get("step")).isNotEqualTo("unmapped");
    }

    @Test
    void anXsltSavedAfterItsPipelineWasDocumentedReopensSteppingThenTheDocumentation() {
        // Documentation written after a clean step, then the XSLT rebuilt and stepped again: the plan must say the
        // documentation describes the XSLT the save replaced.
        elasticStatus(true, true, List.of());
        facts.stepped = false;
        facts.checks = List.of("Pipeline 'ACME-Events': no clean step_sample or step_records of its current code is "
                               + "recorded", "Pipeline 'ACME-Events': the documentation's Field mapping predates the "
                                            + "current mapping or XSLT (write_documentation ...)"
                                            + BuildChecks.BLOCKS);

        final Map<String, Object> status = plan.status("b", null);

        assertThat(states(status)).containsEntry("stepped", "to do").containsEntry("documented", "to do");
        final Map<?, ?> next = (Map<?, ?>) status.get("next");
        assertThat(next.get("step")).isEqualTo("stepped");
        assertThat(String.valueOf(next.get("then"))).contains("then update its documentation",
                "describes the XSLT as it was");
    }

    // The plan of an Elasticsearch build with an events pipeline, an index doc and an indexing pipeline, both
    // stepped clean, its events processed and documented.
    private Map<String, Object> elasticStatus(final boolean indexingVerified,
                                              final boolean agreed,
                                              final List<Map<String, Object>> filters) {
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME"),
                FakeBuildFacts.doc("TextConverter", "tc", "ACME-CSV"),
                FakeBuildFacts.doc("XSLT", "x", "ACME-Translation"),
                FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events"),
                FakeBuildFacts.doc("Documentation", "d", "ACME-Events"),
                FakeBuildFacts.doc("ElasticIndex", "ix-doc", "ACME-V1"),
                FakeBuildFacts.doc("Pipeline", "ix", "ACME-Indexing"));
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        facts.stages = Map.of("ev", "translation", "ix", "indexing");
        facts.ownRaw = List.of(7L);
        facts.events = List.of(9L);
        facts.profiler = text -> FakeBuildFacts.profileOf("delimited");
        facts.stepped = true;
        facts.validated = true;
        facts.verified = indexingVerified;
        facts.destinations = Map.of("ix", Map.of("index name", "acme-v1", "cluster", "ES"));
        facts.agreementProblem = agreed
                ? null
                : "not agreed";
        facts.filters = filters;
        return plan.status("b", null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nextOf(final Map<String, Object> result) {
        return (Map<String, Object>) result.get("next");
    }

    private BuildPlan planWithNext(final Map<String, Object> next) {
        return new BuildPlan(facts, world.guard(), consent, new BuildMemory()) {
            @Override
            public Optional<Map<String, Object>> nextStep(final String build, final DocRef made) {
                return Optional.ofNullable(next);
            }
        };
    }

    // An enabled filter selecting a stream by id, as processing_status lists it.
    private static Map<String, Object> selecting(final boolean finished, final long streamId) {
        return Map.of("finished", finished, "enabled", true, "selects", List.of("Id EQUALS " + streamId));
    }

    private static Map<String, Object> filter(final boolean finished, final boolean enabled) {
        return Map.of("finished", finished, "enabled", enabled);
    }

    private static Map<String, Object> step(final String name, final String state) {
        return Map.of("step", name, "state", state);
    }

    static Map<String, Object> states(final Map<String, Object> status) {
        final Map<String, Object> states = new LinkedHashMap<>();
        ((List<?>) status.get("steps")).forEach(step -> states.put(String.valueOf(((Map<?, ?>) step).get("step")),
                ((Map<?, ?>) step).get("state")));
        return states;
    }

    private static Map<String, Object> result(final Object... keysAndValues) {
        final Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            result.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return result;
    }

    private static ToolCallContext context() {
        return ToolCallContext.builder(SESSION).build();
    }

    private static ToolCallContext asking(final ElicitResult answer) {
        return ToolCallContext.builder(SESSION).userQuestions(new UserQuestions() {
            @Override
            public boolean canAsk() {
                return true;
            }

            @Override
            public ElicitResult ask(final String toolName,
                                    final String callId,
                                    final String intro,
                                    final Map<String, Object> form) {
                return answer;
            }
        }).build();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSampleFormatsReadersWriteTheSentinelTheBuildRecorded() {
        // The readers create_pipeline is advised (and refuses without) are the build's: its one reader writes the
        // sentinel recorded for the separator, not the one this stream alone would get.
        final String nulFields = String.join("\n",
                "2026-11-30 10:00:01\u0000alice smith\u0000LOGIN\u0000Head office, floor 2",
                "2026-11-30 10:05:12\u0000bob jones\u0000PAY RUN\u0000Batch #42 (approved)",
                "2026-11-30 10:07:40\u0000carol white\u0000LOGOUT\u0000Head office, floor 2") + "\n";
        facts.ownRaw = List.of(7L);
        facts.heads = streamId -> nulFields;
        facts.profiler = SampleProfiler::profile;

        final List<Map<String, Object>> alone = (List<Map<String, Object>>) plan.sampleFormat("b").orElseThrow()
                .get("readers");
        facts.separatorSentinels = Map.of(0x00, 0x2401);
        final List<Map<String, Object>> inTheBuild = (List<Map<String, Object>>) plan.sampleFormat("b")
                .orElseThrow().get("readers");

        assertThat(alone).singleElement().satisfies(reader ->
                assertThat(reader).containsEntry("replacement", "\\u2400"));
        assertThat(inTheBuild).singleElement().satisfies(reader ->
                assertThat(reader).containsEntry("replacement", "\\u2401"));
    }

    @Test
    void processingTheBuildsSurveySampleIsProposedWithNoStreamsNamed() {
        // Processing defaults to the whole sample, which the tool takes itself.
        final BuildPlan.NextCall call = BuildPlan.nextCall("processed", new BuildPlan.CallArgs("b", List.of("F"),
                List.of(1L), List.of(2L), "p", "q", null, null, List.of(), false, null, null, null, null, null, null,
                Map.of("feed", "F", "chosen", "500 streams spread over the feed's life")));

        assertThat(call.call().get("arguments")).isEqualTo(Map.of("pipeline_uuid", "p"));
        assertThat(call.then()).contains("the build's whole survey sample of F (500 streams spread over the "
                                         + "feed's life)");
        // Without a sample, the sample streams.
        assertThat(BuildPlan.nextCall("processed", BuildPlan.CallArgs.of("b", List.of("F"), List.of(1L),
                List.of(2L), "p", "q")).call().get("arguments")).isEqualTo(Map.of("pipeline_uuid", "p",
                "stream_ids", List.of(1L)));
    }
}
