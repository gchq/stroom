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

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.instructions.AgentInstructions;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

/// start_build: the build's folder, the existing feeds it works from, and the kind of work recorded.
class TestStartBuildTool {

    private final FeedWorld feeds = new FeedWorld();
    private final AgentInstructions agentInstructions = Mockito.mock(AgentInstructions.class);
    private final StartBuildTool tool = new StartBuildTool(feeds.world.guard(), feeds.world.records(),
            feeds.feedNames, agentInstructions, feeds.plan, feeds.consent);

    @Test
    void startBuildRecordsTheExistingFeedsItWorksFrom() {
        Mockito.when(agentInstructions.applicableInstructions(any(), anyString(), any()))
                .thenReturn(Map.of("instructions", List.of()));
        feeds.feedAt("System/Feeds/ACME", "ACME", "prod");
        feeds.buildFeed("bb", "ACME-COPY");

        final Map<String, Object> started = json(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME,
                "{\"build\": \"bb\", \"feeds\": [\"ACME\", \"ACME-COPY\", \"NEW\"], \"carry_on\": true}"),
                BuildToolCalls.context()));

        // Only a feed outside the build counts: the build's own (a test feed) and one not made yet don't.
        assertThat(started).containsEntry("works_from", List.of("ACME"))
                .containsEntry("folder", "System/MCP Workspace/bb")
                .containsEntry("standing_instructions", Map.of("instructions", List.of()))
                .containsEntry("task_list", BuildPlan.TASK_LIST)
                .containsEntry("done", false)
                .containsKeys("uuid", "plan");
        assertThat(feeds.world.records().load("bb").get(BuildRecords.SOURCE_FEEDS)).isEqualTo(List.of("ACME"));
        // One not here is said: the user may mean another cluster.
        assertThat(String.valueOf(started.get("not_found"))).startsWith("No feed named 'NEW' in this Stroom.")
                .endsWith(" (A feed this build is to create is fine: it doesn't exist yet.)");
    }

    @Test
    @SuppressWarnings("unchecked")
    void startBuildOnATranslatedFeedAdvisesTheSurveyNotACopy() {
        // Seen in eval case 97 (2026-11-25, Haiku and Sonnet): a feed translated by a hand-written pipeline, asked to
        // add a field; start_build's advice offered copy_pipeline, so both copied it at once and the survey and the
        // catalogue's offer to start from that pipeline (and its confirmation) were skipped. Decided by the user:
        // every existing translation goes through the survey first.
        Mockito.when(agentInstructions.applicableInstructions(any(), anyString(), any()))
                .thenReturn(Map.of("instructions", List.of()));
        feeds.feedAt("System/Feeds/ACME", "ACME", "prod");
        feeds.facts.sources = List.of("ACME");
        feeds.facts.translating = List.of(Map.of("name", "ACME-Events", "uuid", "prod-ev"));

        final Map<String, Object> started = json(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME,
                "{\"build\": \"bb\", \"feeds\": [\"ACME\"], \"carry_on\": true}"), BuildToolCalls.context()));

        final Map<String, Object> next = (Map<String, Object>) started.get("next");
        assertThat(String.valueOf(next.get("then")))
                .contains("ACME is translated now by 'ACME-Events' (prod-ev)")
                .contains("survey_feed build=bb feed=ACME first")
                .contains("catalogue_event_types")
                .contains("copy_pipeline of that indexing pipeline only")
                .doesNotContain("copy_pipeline source_uuid", "rebuild_mapping");
    }

    @Test
    void theBuildStartedIsTheOneLaterCallsNamingNoneWorkOn() {
        // Found reviewing the tools: start_onboarding remembered its build, start_build didn't, so a later call
        // naming no build was refused rather than taking it.
        Mockito.when(agentInstructions.applicableInstructions(any(), anyString(), any()))
                .thenReturn(Map.of("instructions", List.of()));
        final ToolCallContext context = BuildToolCalls.context();

        ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME, "{\"build\": \"bb\"}"), context);

        assertThat(feeds.plan.currentBuild(context)).contains("bb");
    }

    @Test
    void aBuildWithNoFeedsIsJustItsFolder() {
        final Map<String, Object> started = json(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME,
                "{\"build\": \"acme-door-v1.3\"}"), BuildToolCalls.context()));

        assertThat(started).containsEntry("build", "acme-door-v1.3").doesNotContainKeys("works_from", "not_found");
        assertThat(feeds.world.guard().buildFolder("acme-door-v1.3", false)).isPresent();
        assertThat(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME, "{\"build\": \"a b\"}"),
                BuildToolCalls.context()).text()).startsWith("Build names are 2 to 64 letters");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theKindOfWorkIsRecordedAndThePlanFollowsIt() {
        // Asked for by the user: a table to look values up in, or raw data to explore, named at the start.
        Mockito.when(agentInstructions.applicableInstructions(any(), anyString(), any()))
                .thenReturn(Map.of("instructions", List.of()));
        // The plan reads the build's kind from Stroom (here, the fake facts) as the record keeps it.
        feeds.facts.kind = "reference";
        final Map<String, Object> started = json(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME,
                "{\"build\": \"hr-users\", \"kind\": \"reference\"}"), BuildToolCalls.context()));

        assertThat(feeds.world.records().kind("hr-users")).hasValue("reference");
        assertThat(started).containsEntry("kind", "reference");
        assertThat(((List<Map<String, Object>>) started.get("plan")).stream().map(step -> step.get("step")))
                .as("the build's own steps")
                .contains("feed", "samples", "reference_pipeline", "reference_processed", "promoted")
                .doesNotContain("translation", "index");
        assertThat(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME,
                "{\"build\": \"hr-users\", \"kind\": \"lookup\"}"), BuildToolCalls.context()).text())
                .contains("kind is one of ['events', 'discovery', 'reference', 'assessment'], not 'lookup'");
    }

    @Test
    void aBuildWithWorkDoneIsPutToTheUserBeforeCarryingOn() {
        // Seen in chat 164: an earlier chat's build left in place, and the agent went straight on to indexing.
        Mockito.when(agentInstructions.applicableInstructions(any(), anyString(), any()))
                .thenReturn(Map.of("instructions", List.of()));
        existingBuildWithAFeed();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", StartBuildTool.CARRY_ON));

        final Map<String, Object> started = json(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME,
                "{\"build\": \"bb\"}"), user.context()));

        assertThat(user.shown()).singleElement().asString().startsWith("Build 'bb' already exists, with ")
                .isEqualTo("Build 'bb' already exists, with 2 steps done, up to catalogue.");
        assertThat(started).containsEntry("build", "bb").containsKeys("plan", "next");
        // The session now works on it: not asked again.
        ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME, "{\"build\": \"bb\"}"), user.context());
        assertThat(user.shown()).hasSize(1);
    }

    @Test
    void theExistingBuildsMessageCountsItsStepsDoneAndNamesTheLast() {
        // Decided by the user 2026-12-17: short form wording, not every step done listed (the 2026-12-17 audit: all
        // 16).
        final List<String> sixteen = new ArrayList<>();
        for (int i = 1; i <= 15; i++) {
            sixteen.add("step" + i);
        }
        sixteen.add("index_documented");

        assertThat(StartBuildTool.alreadyExists("x", sixteen))
                .isEqualTo("Build 'x' already exists, with 16 steps done, up to index_documented.");
        assertThat(StartBuildTool.alreadyExists("x", List.of("feed")))
                .isEqualTo("Build 'x' already exists, with 1 step done: feed.");
        assertThat(StartBuildTool.alreadyExists("x", List.of("feed", "samples")))
                .isEqualTo("Build 'x' already exists, with 2 steps done, up to samples.");
    }

    @Test
    void startingAfreshChangesNothing() {
        existingBuildWithAFeed();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("answer", StartBuildTool.START_AFRESH));

        final Map<String, Object> result = json(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME,
                "{\"build\": \"bb\", \"kind\": \"reference\"}"), user.context()));

        assertThat(result).containsEntry("status", "start_afresh").doesNotContainKey("user_says");
        assertThat((String) result.get("hint")).contains("nothing was changed").contains("new build name");
        assertThat(feeds.world.records().kind("bb")).as("nothing recorded").isEmpty();
        assertThat(feeds.plan.currentBuild(user.context())).isEmpty();
    }

    @Test
    void withoutFormsTheAgentIsToldToAskAndCarriesOnOnlyWithTheUsersWord() {
        Mockito.when(agentInstructions.applicableInstructions(any(), anyString(), any()))
                .thenReturn(Map.of("instructions", List.of()));
        existingBuildWithAFeed();

        final Map<String, Object> asked = json(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME,
                "{\"build\": \"bb\"}"), BuildToolCalls.context()));
        final Map<String, Object> carried = json(ShownFirst.execute(tool, BuildToolCalls.call(StartBuildTool.NAME,
                "{\"build\": \"bb\", \"carry_on\": true}"), BuildToolCalls.context()));

        assertThat(asked).containsEntry("status", "needs_user").doesNotContainKey("plan");
        assertThat((String) asked.get("hint")).contains("Ask the user").contains("carry_on=true");
        assertThat(carried).containsKeys("plan", "next").doesNotContainKey("status");
    }

    @Test
    void itMakesTheBuildsFolderWithoutAskingFirst() {
        assertThat(tool.isReadOnly()).isFalse();
        assertThat(tool.confirmsItself()).isFalse();
        assertThat(tool.definition().description()).startsWith("Onboarding start: ");
    }

    // Build 'bb', made by an earlier session, with its feed made.
    private void existingBuildWithAFeed() {
        feeds.world.guard().buildFolder("bb");
        feeds.facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME"));
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }
}
