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

import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.impl.AiBuildsConfig;
import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.index.shared.LuceneIndexDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.util.json.JsonUtil;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/// create_processor_filter, its filters and the wrong moves refused, each case's comment saying what it guards.
class TestCreateProcessorFilterTool {

    private static final DocRef P1 = ProcessingWorld.P1;
    private static final DocRef EV = ProcessingWorld.EV;
    private static final ExpressionTerm PIPELINE_TERM = ProcessorFilterWrites.pipelineTerm(EV);

    private static final long DAY = 24L * 60 * 60 * 1000;

    private ProcessingWorld w;

    @BeforeEach
    void setUp() {
        w = new ProcessingWorld();
    }

    @Test
    void processingRefusesAPipelineThatWasNotSteppedClean() {
        translationInBuild(false);
        w.stream(6, "ACME", "Raw Events", null, null);

        final ToolResult result = call(Map.of("stream_ids", List.of(6)));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("no clean step of its current code recorded").contains("step_sample");
        assertThat(w.created).isEmpty();
    }

    @Test
    void aFilterOutsideTheBuildTakingWhatTheProcessingWritesIsNamedInTheApproval() {
        // An older pipeline's filter selecting feed ACME's Events with no Pipeline condition would take this
        // processing's Events too: named in the approval's details, never changed. One naming its pipeline isn't.
        translationInBuild(true);
        w.stream(6, "ACME", "Raw Events", null, null);
        w.pipeline(new DocRef(PipelineDoc.TYPE, "old", "OLD-Indexing"), false, null);
        final ProcessorFilter legacy = ProcessorFilter.builder().id(12).pipelineUuid("old")
                .pipelineName("OLD-Indexing").enabled(false).queryData(QueryData.builder().expression(
                        ProcessorFilterWrites.allOf(List.of(ProcessorFilterWrites.term("Feed", "ACME"),
                                ProcessorFilterWrites.term("Type", "Events")))).build()).build();
        w.filters.computeIfAbsent("old", uuid -> new ArrayList<>()).add(legacy);
        w.filter("old", 13, true, ProcessorFilterWrites.allOf(List.of(ProcessorFilterWrites.term("Type", "Events"),
                ProcessorFilterWrites.pipelineTerm(new DocRef(PipelineDoc.TYPE, "prod", "ACME-Events")))),
                ProcessingWorld.FEED_MADE);

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6)));

        assertThat(details(gated.gates().getFirst()).get(CreateProcessorFilterTool.LEGACY_FILTERS)).asString()
                .contains("filter 12 of pipeline 'OLD-Indexing' (disabled), outside this build, has no Pipeline "
                          + "condition and takes feed ACME's Events streams: it would process those this build "
                          + "writes there too. Nothing is changed")
                .doesNotContain("filter 13");
        assertThat(legacy.isEnabled()).isFalse();
    }

    @Test
    void aCleanStepThatCantBeCheckedIsRefusedSayingWhy() {
        translationInBuild(true);
        w.stream(6, "ACME", "Raw Events", null, null);
        // The lookup of the pipeline's build fails: refused as before, but the reason said, not "not stepped".
        Mockito.when(w.world.documentAccess.nodeOrThrow(Mockito.any())).thenThrow(new IllegalStateException(
                "explorer unavailable"));

        final ToolResult result = call(Map.of("stream_ids", List.of(6)));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("no clean step of its current code recorded", "couldn't be checked",
                "explorer unavailable");
        assertThat(w.created).isEmpty();
    }

    @Test
    void aCleanStepCheckThatThrowsIsNotClean() {
        final BuildRecords records = Mockito.mock(BuildRecords.class);
        Mockito.when(records.steppedCleanCheck(ProcessingWorld.P1)).thenThrow(new IllegalStateException("boom"));

        final BuildRecords.Passed clean = CreateProcessorFilterTool.steppedClean(records, ProcessingWorld.P1);

        assertThat(clean.passed()).isFalse();
        assertThat(clean.failure()).isEqualTo("boom");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void streamsThePipelineAlreadyProcessedGoThroughReprocessing(final boolean filtered) {
        translationInBuild(true);
        w.stream(5, "ACME", "Raw Events", null, null);
        w.stream(6, "ACME", "Raw Events", null, null);
        if (filtered) {
            w.idFilter("p1", 3, 5);
        } else {
            w.output(5, 99, "Events", "p1", 3);
        }

        final ToolResult result = call(Map.of("stream_ids", List.of(5, 6)));

        assertThat(result.text()).contains("already processed stream(s) [5]: use reprocess_streams");
        assertThat(w.created).isEmpty();
    }

    @Test
    void theSamplesFilterIsCreatedEnabledOnceTheUserApproves() {
        // An events pipeline's sample filter, left disabled for them to enable in Stroom.
        translationInBuild(true);
        w.stream(6, "ACME", "Raw Events", null, null);

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6)));

        assertThat(gated.statuses()).containsExactly("needs_approval");
        assertThat(details(gated.gates().getFirst()).get("scope")).isEqualTo("streams [6]");
        assertThat(gated.result().get("filter_id")).isEqualTo(9);
        assertThat(gated.result().get("enabled")).isEqualTo(true);
        assertThat(w.created).hasSize(1);
        assertThat(w.created.getLast().isEnabled()).isTrue();
        assertThat(String.valueOf(gated.result().get("hint"))).contains("filter_id=9");
    }

    @Test
    void theBuildsSampleOfStreamsIsProcessedWhenNoScopeIsGiven() {
        // Processing defaults to the build's whole survey sample, not a few streams the agent picks.
        translationInBuild(true);
        w.stream(6, "ACME", "Raw Events", null, null);
        w.stream(7, "ACME", "Raw Events", null, null);
        final Map<String, Object> sample = new LinkedHashMap<>();
        sample.put(SurveySamples.KIND, SurveySamples.STREAMS);
        sample.put(SurveySamples.COUNT, 2);
        sample.put(SurveySamples.SAID, "2 streams spread over the feed's life");
        sample.put(SurveySamples.IDS, List.of(6, 7));
        w.world.records().rememberSurveySample(ProcessingWorld.BUILD, "ACME", sample);

        final Gated gated = gatedThrough(Map.of());

        assertThat(details(gated.gates().getFirst()).get("scope")).isEqualTo("streams [6, 7]");
        assertThat(details(gated.gates().getFirst()).get("sample")).isEqualTo("the build's survey sample of feed "
                                                                              + "ACME: 2 streams spread over the "
                                                                              + "feed's life");
        assertThat(gated.result().get("enabled")).isEqualTo(true);
    }

    @Test
    void theBuildsSampleOfAPeriodIsProcessedAsTheFeedOverItsEnds() {
        translationInBuild(true);
        final long from = ProcessingWorld.FEED_MADE + 20L * DAY;
        w.stream(Meta.builder().id(13).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(from + DAY / 2).build());
        final Map<String, Object> sample = new LinkedHashMap<>();
        sample.put(SurveySamples.KIND, SurveySamples.PERIOD);
        sample.put(SurveySamples.HOURS, 24);
        sample.put(SurveySamples.COUNT, 1);
        sample.put(SurveySamples.SAID, "the 24 hours to the newest stream");
        sample.put(SurveySamples.ENDS, Map.of("from", Instant.ofEpochMilli(from).toString(), "from_exclusive", true,
                "to", Instant.ofEpochMilli(from + DAY).toString(), "said", "the 24 hours to the newest stream"));
        w.world.records().rememberSurveySample(ProcessingWorld.BUILD, "ACME", sample);

        final Gated gated = gatedThrough(Map.of());

        // From the millisecond after its start (left out of the latest hours) to its end.
        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isEqualTo(from + 1);
        assertThat(w.created.getLast().getMaxMetaCreateTimeMs()).isEqualTo(from + DAY);
        assertThat(String.valueOf(details(gated.gates().getFirst()).get("scope"))).startsWith("feed ACME");
    }

    // A period holding more streams than the sample reads (spread over it) is
    // processed as exactly the streams sampled, not the feed over the whole period, most of whose streams were never
    // surveyed.
    @Test
    void theBuildsSpreadSampleOfAPeriodIsProcessedAsItsStreams() {
        translationInBuild(true);
        final long from = ProcessingWorld.FEED_MADE + 20L * DAY;
        for (final long id : List.of(13L, 15L)) {
            w.stream(Meta.builder().id(id).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                    .createMs(from + DAY / 2 + id).build());
        }
        final Map<String, Object> sample = new LinkedHashMap<>();
        sample.put(SurveySamples.KIND, SurveySamples.PERIOD);
        sample.put(SurveySamples.HOURS, 24);
        sample.put(SurveySamples.COUNT, 2);
        sample.put(SurveySamples.IN_SCOPE, 2_000);
        sample.put(SurveySamples.IDS, List.of(13, 15));
        sample.put(SurveySamples.SAID, "the 24 hours to the newest stream");
        sample.put(SurveySamples.ENDS, Map.of("from", Instant.ofEpochMilli(from).toString(), "from_exclusive", true,
                "to", Instant.ofEpochMilli(from + DAY).toString(), "said", "the 24 hours to the newest stream"));
        w.world.records().rememberSurveySample(ProcessingWorld.BUILD, "ACME", sample);

        final Gated gated = gatedThrough(Map.of());

        assertThat(details(gated.gates().getFirst()).get("scope")).isEqualTo("streams [13, 15]");
    }

    // A period whose every stream the sample reads keeps the feed over its ends: streams arriving in it later are
    // the period's too.
    @Test
    void theBuildsWholeSampleOfAPeriodKeepsTheFeedOverItsEnds() {
        translationInBuild(true);
        final long from = ProcessingWorld.FEED_MADE + 20L * DAY;
        w.stream(Meta.builder().id(13).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(from + DAY / 2).build());
        final Map<String, Object> sample = new LinkedHashMap<>();
        sample.put(SurveySamples.KIND, SurveySamples.PERIOD);
        sample.put(SurveySamples.HOURS, 24);
        sample.put(SurveySamples.COUNT, 1);
        sample.put(SurveySamples.IN_SCOPE, 1);
        sample.put(SurveySamples.IDS, List.of(13));
        sample.put(SurveySamples.SAID, "the 24 hours to the newest stream");
        sample.put(SurveySamples.ENDS, Map.of("from", Instant.ofEpochMilli(from).toString(), "from_exclusive", true,
                "to", Instant.ofEpochMilli(from + DAY).toString(), "said", "the 24 hours to the newest stream"));
        w.world.records().rememberSurveySample(ProcessingWorld.BUILD, "ACME", sample);

        final Gated gated = gatedThrough(Map.of());

        assertThat(String.valueOf(details(gated.gates().getFirst()).get("scope"))).startsWith("feed ACME");
    }

    // Every build has a sample; a feed it made, or of few streams, has all of them.
    @Test
    void theBuildsSampleOfEveryStreamIsProcessedAsTheWholeFeed() {
        translationInBuild(true);
        w.stream(6, "ACME", "Raw Events", null, null);
        w.world.records().rememberSurveySample(ProcessingWorld.BUILD, "ACME", Map.of(SurveySamples.KIND,
                SurveySamples.ALL, SurveySamples.SAID, SurveySamples.ALL_SAID));

        final Gated gated = gatedThrough(Map.of());

        // Neither the epoch nor the time now said (the form is found again by its text).
        assertThat(String.valueOf(details(gated.gates().getFirst()).get("scope")))
                .isEqualTo("feed ACME (Raw Events) streams created until now");
        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isZero();
        assertThat(details(gated.gates().getFirst()).get("sample")).isEqualTo("the build's survey sample of feed "
                                                                              + "ACME: all the feed's streams");
    }

    // The build's sample is the only stored copy of its period's ends.
    @Test
    void aFeedWindowStartingBeforeTheSamplesPeriodIsRefusedFromTheBuildsRecord() {
        translationInBuild(true);
        final long from = ProcessingWorld.FEED_MADE + 20L * DAY;
        w.stream(Meta.builder().id(13).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(from + DAY / 2).build());
        final Map<String, Object> sample = new LinkedHashMap<>();
        sample.put(SurveySamples.KIND, SurveySamples.PERIOD);
        sample.put(SurveySamples.HOURS, 24);
        sample.put(SurveySamples.SAID, "the 24 hours to the newest stream");
        sample.put(SurveySamples.ENDS, Map.of("from", Instant.ofEpochMilli(from).toString(), "from_exclusive", true,
                "to", Instant.ofEpochMilli(from + DAY).toString(), "said", "the 24 hours to the newest stream"));
        w.world.records().rememberSurveySample(ProcessingWorld.BUILD, "ACME", sample);
        // The survey doc's own window (a derived copy) says nothing.
        surveyed(null, null);

        final ToolResult result = call(Map.of("feed", "ACME", "created_after", "2026-10-09T22:00:00Z"));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("starts before the window build 'acme-v1' surveyed feed ACME over (from "
                                           + "2026-10-29T21:06:40.000Z to 2026-10-30T21:06:40.000Z)");
        assertThat(w.created).isEmpty();
    }

    @Test
    void samplesOfSeveralFeedsAreNamedAndTheScopeAskedFor() {
        translationInBuild(true);
        for (final String feed : List.of("ACME", "OTHER")) {
            w.world.records().rememberSurveySample(ProcessingWorld.BUILD, feed, Map.of(SurveySamples.KIND,
                    SurveySamples.STREAMS, SurveySamples.IDS, List.of(6)));
        }

        final ToolResult result = call(Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("survey samples of several feeds (ACME, OTHER)");
        assertThat(w.created).isEmpty();
    }

    @Test
    void noScopeAndNoSampleIsRefusedSayingWhatIsMissing() {
        // Otherwise a call giving neither is told "Give either stream_ids (the sample) or feed, not both".
        translationInBuild(true);

        final ToolResult result = call(Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(result.text())
                .contains("Give stream_ids (the streams to process) or feed")
                .contains("no survey sample")
                .doesNotContain("not both");
    }

    @Test
    void theSampleRunsApprovalIsInPlainWords() {
        // The form must not tell the user to "have the agent create_feed test_feed=true".
        translationInBuild(true);
        w.feeds.facts.sources = List.of("PROD-FEED");
        w.feedAt("System/Feeds", "PROD-FEED", "pf", "Raw Events");
        w.stream(6, "PROD-FEED", "Raw Events", null, null);

        final Map<String, Object> details = details(gatedThrough(Map.of("stream_ids", List.of(6))).gates()
                .getFirst());

        assertThat(String.valueOf(details.get("events go to")))
                .endsWith("in the build (to use another name, decline and say which)");
        assertThat(details).allSatisfy((name, value) -> assertThat(String.valueOf(value))
                .doesNotContain("the agent")
                .doesNotContainPattern("[a-z]+_[a-z]+="));
    }

    @Test
    void sampleStreamsAreProcessedSideBySideUpToTheConfiguredLimit() {
        // e.g. two sample streams of 160 and 211 MB processed one after the other with a limit of 1.
        translationInBuild(true);
        w.stream(6, "ACME", "Raw Events", null, null);

        gatedThrough(Map.of("stream_ids", List.of(6)));

        assertThat(w.created.getLast().getMaxProcessingTasks())
                .isEqualTo(AiBuildsConfig.DEFAULT_MAX_PROCESSING_TASKS).isEqualTo(4);
    }

    @Test
    void theSampleRunsFormSaysWhereTheEventsGoBeforeItsScopeAndLeavesOutTheDefaults() {
        // A form too long for its client is cut from its last details, which say where the Events went.
        translationInBuild(true);
        w.feeds.facts.sources = List.of("PROD-FEED");
        w.feedAt("System/Feeds", "PROD-FEED", "pf", "Raw Events");
        w.stream(6, "PROD-FEED", "Raw Events", null, null);
        w.stream(7, "PROD-FEED", "Raw Events", null, null);

        final Map<String, Object> details = details(gatedThrough(Map.of("stream_ids", List.of(6))).gates()
                .getFirst());
        final Map<String, Object> raised = details(gatedThrough(Map.of("stream_ids", List.of(7), "priority", 20))
                .gates().getFirst());

        assertThat(List.copyOf(details.keySet())).startsWith("pipeline", "events go to", "scope")
                .doesNotContain("priority", "max tasks");
        assertThat(raised).containsEntry("priority", "20");
    }

    @Test
    void anAdministratorSetsHowManyTasksProcessABuildsStreams() {
        w.builds = new AiBuildsConfig(null, 2);
        translationInBuild(true);
        w.stream(6, "ACME", "Raw Events", null, null);

        gatedThrough(Map.of("stream_ids", List.of(6)));

        assertThat(w.created.getLast().getMaxProcessingTasks()).isEqualTo(2);
    }

    @Test
    void aFeedsFilterInABuildRunsOnceTheUserApproves() {
        // The build's events pipeline given the feed must not be left with its filter disabled for the agent to ask the
        // user to enable it between its steps. Approved in a form instead, as a sample is.
        translationInBuild(true);
        w.stream(Meta.builder().id(12).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(ProcessingWorld.FEED_MADE + 100_000_000L).build());

        final Gated gated = gatedThrough(Map.of("feed", "ACME", "created_after", "2026-10-10T00:00:00Z"));

        assertThat(gated.statuses()).containsExactly("needs_approval");
        // The action, naming the pipeline, on its first line: the form's message in Stroom AI's chat; what it reads on
        // the next.
        assertThat(String.valueOf(gated.gates().getFirst().get("summary")).lines().toList()).satisfiesExactly(
                first -> assertThat(first).matches("Create processor filter and process the feed with '[^']+'"),
                second -> assertThat(second).startsWith("Process feed ACME (Raw Events) streams created from"));
        assertThat(String.valueOf(details(gated.gates().getFirst()).get("scope")))
                .isEqualTo("feed ACME (Raw Events) streams created from 2026-10-10T00:00:00.000Z until now");
        assertThat(w.created.getLast().isEnabled()).isTrue();
        assertThat(gated.result().get("enabled")).isEqualTo(true);
    }

    @Test
    void aFeedFormMadeAgainLaterIsTheSameFormSoOneAnswerCompletesTheCall() {
        // The scope must not say the time now, or each time the call is made again its form is another (hundreds of
        // forms in half an hour), and the user's answer to the last is never found.
        translationInBuild(true);
        w.stream(Meta.builder().id(12).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(ProcessingWorld.FEED_MADE + 100_000_000L).build());
        final AtomicLong now = new AtomicLong(ProcessingWorld.NOW);
        final ReplayUser user = new ReplayUser();
        final String arguments = JsonUtil.writeValueAsString(Map.of("pipeline_uuid", "p1", "feed", "ACME",
                "created_after", "2026-10-10T00:00:00Z"));

        for (int call = 0; call < 3; call++) {
            final CreateProcessorFilterTool tool = w.createTool();
            tool.setClock(now::get);
            assertThat(catchThrowable(() -> ShownFirst.execute(tool,
                    BuildToolCalls.call(ToolName.CREATE_PROCESSOR_FILTER.id(),
                    arguments), user.context()))).isInstanceOf(AiChatRunManager.WaitingForUserException.class);
            now.addAndGet(60_000L);
        }
        assertThat(user.asked).hasSize(3);
        assertThat(Set.copyOf(user.asked)).hasSize(1);
        // What it reads, in its details shown first.
        assertThat(user.shownFirst).last().asString().contains("from 2026-10-10T00:00:00.000Z until now");

        user.answered = true;
        final CreateProcessorFilterTool tool = w.createTool();
        tool.setClock(now::get);
        final ToolResult done = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CREATE_PROCESSOR_FILTER.id(),
                arguments),
                user.context());

        assertThat(done.isError()).as(done.text()).isFalse();
        assertThat(user.asked).hasSize(4);
        assertThat(w.created).isNotEmpty();
    }

    @Test
    void aBuildsFeedFilterProcessesAWindowEndingNowAndSaysLaterStreamsWaitForPromotion() {
        // A feed filter with a lower bound only would take every stream arriving from then on, and nothing in the build
        // or promotion would stop it. Its window ends when it is made (its max create time), and the form and the reply
        // say streams arriving later wait for promotion.
        translationInBuild(true);
        w.stream(Meta.builder().id(12).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(ProcessingWorld.FEED_MADE + 100_000_000L).build());

        final Gated gated = gatedThrough(Map.of("feed", "ACME", "created_after", "2026-10-10T00:00:00Z"));

        assertThat(w.created.getLast().getMinMetaCreateTimeMs())
                .isEqualTo(Instant.parse("2026-10-10T00:00:00Z").toEpochMilli());
        assertThat(w.created.getLast().getMaxMetaCreateTimeMs()).isEqualTo(ProcessingWorld.NOW);
        assertThat(String.valueOf(details(gated.gates().getFirst()).get("window")))
                .isEqualTo(CreateProcessorFilterTool.FEED_WINDOW)
                .contains("streams arriving later are not processed until the build is promoted");
        assertThat(gated.result()).containsEntry("window", CreateProcessorFilterTool.FEED_WINDOW);
        assertThat(String.valueOf(gated.result().get("hint"))).contains(CreateProcessorFilterTool.FEED_WINDOW);
        // A stream arriving after the filter was made is not its.
        final ProcessorFilter made = w.filters.get("p1").getLast();
        assertThat(StreamProcessing.willProcess(made, Meta.builder().id(13).feedName("ACME").typeName("Raw Events")
                .status(Status.UNLOCKED).createMs(ProcessingWorld.NOW + 1).build())).isFalse();
        assertThat(StreamProcessing.willProcess(made, w.streams.get(12L))).isTrue();
    }

    @Test
    void aFeedWindowMayEndBeforeNowButNotLater() {
        translationInBuild(true);
        w.stream(Meta.builder().id(12).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(ProcessingWorld.FEED_MADE + 100_000_000L).build());

        final ToolResult later = call(Map.of("feed", "ACME", "created_after", "2026-10-10T00:00:00Z",
                "created_before", Instant.ofEpochMilli(ProcessingWorld.NOW + 60_000).toString()));
        final ToolResult backwards = call(Map.of("feed", "ACME", "created_after", "2026-10-10T00:00:00Z",
                "created_before", "2026-10-09T00:00:00Z"));
        final ToolResult notIso = call(Map.of("feed", "ACME", "created_after", "2026-10-10T00:00:00Z",
                "created_before", "soon"));
        final ToolResult withIds = call(Map.of("stream_ids", List.of(12), "created_before", "2026-10-11T00:00:00Z"));

        assertThat(later.text()).contains("is later than now", "Streams arriving later are processed once the "
                                                               + "build is promoted");
        assertThat(backwards.text()).contains("created_before (2026-10-09T00:00:00.000Z) is before created_after");
        assertThat(notIso.text()).contains("created_before 'soon' is not an ISO time");
        assertThat(withIds.text()).contains("created_before bounds a feed scope's window");
        assertThat(w.created).isEmpty();

        gatedThrough(Map.of("feed", "ACME", "created_after", "2026-10-10T00:00:00Z", "created_before",
                "2026-10-12T00:00:00Z"));

        assertThat(w.created.getLast().getMaxMetaCreateTimeMs())
                .isEqualTo(Instant.parse("2026-10-12T00:00:00Z").toEpochMilli());
    }

    @Test
    void aFilterOnOneSendingElsewhereIsLeftDisabledForTheUser() {
        // A pipeline sending to Kafka: disabled, no form; enabling it in Stroom is the user's approval.
        inBuild();
        w.layers("p1", w.layer("p1", "xsltFilter", "XSLTFilter", "kafka", "StandardKafkaProducer"));
        w.steppedClean(P1);
        w.buildFeed("ACME");
        w.stream(6, "ACME", "Raw Events", null, null);

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6)));

        assertThat(gated.gates()).isEmpty();
        assertThat(gated.result().get("filter_id")).isEqualTo(9);
        assertThat(w.created).hasSize(1);
        assertThat(w.created.getLast().isEnabled()).isFalse();
        assertThat(gated.result().get("enabled")).isEqualTo(false);
        assertThat(String.valueOf(gated.result().get("pipeline_link"))).contains("docUuid=p1");
        assertThat(String.valueOf(gated.result().get("hint")))
                .contains("enable filter 9 on [Acme](?action=open-doc&docType=Pipeline&docUuid=p1) (its Processors "
                          + "tab)")
                .contains("not before");
        assertThat(String.valueOf(details(gated.result(), "enabling_it").get("sends"))).contains("Kafka record");
        // As a button, with nothing to do first here.
        final List<Map<String, Object>> actions = actions(gated.result());
        assertThat(actions).hasSize(1);
        assertThat(actions.getFirst().get("action")).isEqualTo("enable_processor_filter");
        assertThat(actions.getFirst().get("filter_id")).isEqualTo(9);
        assertThat(actions.getFirst()).doesNotContainKey("after");
    }

    @Test
    void elasticsearchIndexingIsApprovedOnceTheTemplateIsCommitted() {
        // The approval also confirms the admin has committed the agreed template.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).last().isEqualTo("needs_approval");
        assertThat(String.valueOf(gated.gates().getLast().get("summary"))).contains("template is committed");
        assertThat(details(gated.gates().getLast()).get("index template")).isEqualTo(
                "the agreed index template 'ecs-acme-v2' for Elasticsearch index 'ecs-acme-v2' is committed to "
                + "cluster ES_DEV");
        assertThat(w.created.getLast().isEnabled()).isTrue();
        assertThat(gated.result().get("enabled")).isEqualTo(true);
        // Stroom reports each document Elasticsearch rejects, so the pipeline keeps its template's batch size.
        assertThat(gated.result()).doesNotContainKey("batch_size");
        assertThat(PipelineDocs.addedProperties(w.pipelineDoc("p1"))).isEmpty();
    }

    @Test
    void elasticsearchIndexingWithTheUsersOwnTemplateIsApprovedWithoutCallingItAnAgreedOne() {
        // No template agreed here: the user said one of their own is committed.
        elasticInBuild(null);

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev",
                "template_committed_by_user", true));

        assertThat(gated.statuses()).last().isEqualTo("needs_approval");
        assertThat(String.valueOf(gated.gates().getLast().get("summary")))
                .contains("Approve only once the index template is committed to the cluster")
                .doesNotContain("agreed");
        assertThat(String.valueOf(details(gated.gates().getLast()).get("index template")))
                .startsWith("the user's own index template for Elasticsearch index 'ecs-acme-v2'");
        assertThat(w.created.getLast().isEnabled()).isTrue();
    }

    // The approval must not say "only once the agreed template is committed" and be accepted before it is, or documents
    // are indexed with a dynamic mapping the template can no longer change.
    @Test
    void elasticsearchIndexingIsRefusedWhileNoMatchingTemplateIsOnTheCluster() {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.elasticIndexDoc("ecs-acme-v2", null);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult called = call(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"),
                user.context());

        assertThat(called.text()).contains("No index template matching Elasticsearch index 'ecs-acme-v2' is on "
                                           + "cluster ES_DEV (read through Elastic Index 'ecs-acme-v2')")
                .contains("the agreed index template 'ecs-acme-v2' (PUT _index_template/ecs-acme-v2,")
                .contains("then create_processor_filter again");
        assertThat(user.forms()).isEmpty();
        assertThat(w.created).isEmpty();
    }

    // The Elastic Index doc is usually made once the index holds documents: before then the cluster is read with the
    // pipeline's cluster's connection, so the first run is held too.
    @Test
    void elasticsearchIndexingIsRefusedWhileNoMatchingTemplateIsOnTheClusterBeforeAnyIndexDocNamesTheIndex() {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.clusterTemplateFor("ecs-acme-v2", null, null);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult called = call(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"),
                user.context());

        assertThat(called.text()).contains("No index template matching Elasticsearch index 'ecs-acme-v2' is on "
                                           + "cluster ES_DEV (read with the cluster's connection)");
        assertThat(w.created).isEmpty();

        w.clusterTemplateFor("ecs-acme-v2", "ecs-acme-v2", "{}");
        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        assertThat(gated.statuses()).last().isEqualTo("needs_approval");
        assertThat(w.created.getLast().isEnabled()).isTrue();
    }

    @Test
    void elasticsearchIndexingIsApprovedWhenATemplateMatchingTheIndexIsOnTheCluster() {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.elasticIndexDoc("ecs-acme-v2", "ecs-acme-v2");

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).last().isEqualTo("needs_approval");
        assertThat(w.created.getLast().isEnabled()).isTrue();
    }

    @ParameterizedTest
    @MethodSource("drops")
    void anIndexThePipelineWroteToIsDroppedFirst(final String devTools, final String drop) {
        // The translation amended and the sample processed again, its new Events indexed, the index would hold the
        // superseded Events' documents beside them. The whole index is dropped and starts fresh: the pipeline indexed
        // Events stream 4 before.
        elasticInBuild(ProcessingWorld.agreed(devTools));
        w.idFilter("p1", 3, 4);
        // What it indexed before is on the cluster.
        w.presences.put("ecs-acme-v2", dataStream(40L));

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));

        // The drop comes first, as a button, not only as a line in the approval form.
        assertThat(gated.statuses()).containsExactly("drop_first", "needs_approval");
        final List<Map<String, Object>> buttons = actions(gated.gates().getFirst());
        assertThat(buttons).hasSize(1);
        assertThat(buttons.getFirst().get("action")).isEqualTo("elasticsearch_request");
        assertThat(buttons.getFirst().get("request")).isEqualTo(drop.substring(0, drop.length() - 1));
        assertThat(String.valueOf(gated.gates().getFirst().get("hint"))).contains("index_dropped=true")
                .contains("another index name: rename_index, then propose_index_template for the new name, then "
                          + "create_processor_filter again");
        // Said in full in the drop_first reply, shown in the chat: the approval form is kept short.
        final String said = String.valueOf(gated.gates().getFirst().get("already_indexed"));
        assertThat(said).contains("the cluster admin drops it first, so it starts fresh: " + drop)
                .doesNotContain("_delete_by_query");
        // Dropped, as the cluster now shows: the approval no longer waits on it.
        assertThat(String.valueOf(gated.gates().getLast().get("summary"))).doesNotContain("once the index is dropped");
        assertThat(gated.result().get("enabled")).isEqualTo(true);
        assertThat(w.created).hasSize(1);
    }

    @Test
    void aFurtherRunOfNewEventsAddsToTheIndexWhileItsIndexingCodeIsUnchanged() {
        // The sample's 50 Events indexed and verified, the rest of the survey window could only come by a second
        // stream-id run (a build's indexing takes stream ids only), which asked for the index to be dropped; declined,
        // nothing more would ever be indexed.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        final Gated first = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        assertThat(first.result().get("enabled")).isEqualTo(true);
        w.stream(7, "ACME-EVENTS", "Events", "ev", 5L);

        final Gated second = gatedThrough(Map.of("stream_ids", List.of(7), "source_pipeline_uuid", "ev"));

        assertThat(second.statuses()).containsExactly("needs_approval");
        final Map<String, Object> details = details(second.gates().getFirst());
        assertThat(details).doesNotContainKeys(IndexingRuns.ALREADY_INDEXED, IndexingRuns.WHY_FRESH);
        assertThat(String.valueOf(details.get(IndexingRuns.ADDS))).contains("nothing dropped")
                .contains("indexing code unchanged");
        assertThat(String.valueOf(second.result().get("index_run"))).startsWith("added: ")
                .contains("nothing was dropped");
        assertThat(w.created).hasSize(2);
        assertThat(ProcessorFilterWrites.selectedIds(w.lastExpression())).containsExactly(7L);
    }

    @Test
    void aFurtherRunStillNeedsTheTemplateOnTheCluster() {
        // Decision 13 holds for every run, a further one too.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.elasticIndexDoc("ecs-acme-v2", "ecs-acme-v2");
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        w.stream(7, "ACME-EVENTS", "Events", "ev", 5L);
        w.elasticIndexDoc("ecs-acme-v2", null);

        final ToolResult called = call(Map.of("stream_ids", List.of(7), "source_pipeline_uuid", "ev"),
                BuildToolCalls.user(Map.of("value", true)).context());

        assertThat(called.text()).contains("No index template matching Elasticsearch index 'ecs-acme-v2'");
        assertThat(w.created).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pipeline", "template"})
    void aFurtherRunAfterTheIndexingCodeChangedDropsTheIndexFirst(final String changed) {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        w.stream(7, "ACME-EVENTS", "Events", "ev", 5L);
        if ("pipeline".equals(changed)) {
            w.elasticSettingChanged("p1");
        } else {
            // The template's body changed: the index keeps the mapping it was made with.
            w.world.docs.put("p1", w.pipelineDoc("p1").copy()
                    .description(ProcessingWorld.withAgreed(ProcessingWorld.agreed(
                            "PUT _index_template/ecs-acme-v2\n{\"priority\":500}")))
                    .build());
        }
        // What it indexed before is on the cluster.
        w.presences.put("ecs-acme-v2", dataStream(40L));

        final Gated second = gatedThrough(Map.of("stream_ids", List.of(7), "source_pipeline_uuid", "ev"));

        assertThat(second.statuses()).containsExactly("drop_first", "needs_approval");
        assertThat(String.valueOf(second.gates().getFirst().get("why_not_added")))
                .contains("changed since this pipeline last indexed");
        assertThat(details(second.gates().getLast())).doesNotContainKey(IndexingRuns.ADDS);
        assertThat(String.valueOf(second.result().get("index_run"))).startsWith("started fresh: ");
    }

    @Test
    void aTemplateAgreedAgainUnchangedIsNoChangeOfTheIndexingCode() {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        w.stream(7, "ACME-EVENTS", "Events", "ev", 5L);
        final Map<String, Object> again = ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}");
        again.put("agreed", "2026-12-02T01:00:00Z");
        w.world.docs.put("p1", w.pipelineDoc("p1").copy().description(ProcessingWorld.withAgreed(again)).build());

        final Gated second = gatedThrough(Map.of("stream_ids", List.of(7), "source_pipeline_uuid", "ev"));

        assertThat(second.statuses()).containsExactly("needs_approval");
    }

    @Test
    void aFurtherRunAfterEventsItIndexedWereSupersededDropsTheIndexFirst() {
        // The reason the drop exists: the translation amended and its sample processed again, the new Events would be
        // indexed beside the superseded Events' documents.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        w.stream(w.streams.get(6L).copy().status(Status.DELETED).build());
        w.stream(8, "ACME-EVENTS", "Events", "ev", 4L);
        // What it indexed before is on the cluster.
        w.presences.put("ecs-acme-v2", dataStream(40L));

        final Gated second = gatedThrough(Map.of("stream_ids", List.of(8), "source_pipeline_uuid", "ev"));

        assertThat(second.statuses()).containsExactly("drop_first", "needs_approval");
        assertThat(String.valueOf(second.gates().getFirst().get("why_not_added")))
                .contains("Events stream(s) [6] this pipeline indexed were superseded since");
    }

    @Test
    void aFurtherRunOfEventsOfARawStreamItIndexedDropsTheIndexFirst() {
        // Events of the same raw stream from another run of the translation, the earlier ones not (yet) marked
        // superseded: their records are in the index already.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        w.stream(8, "ACME-EVENTS", "Events", "ev", 4L);
        // What it indexed before is on the cluster.
        w.presences.put("ecs-acme-v2", dataStream(40L));

        final Gated second = gatedThrough(Map.of("stream_ids", List.of(8), "source_pipeline_uuid", "ev"));

        assertThat(second.statuses()).containsExactly("drop_first", "needs_approval");
        assertThat(String.valueOf(second.gates().getFirst().get("why_not_added")))
                .contains("Events stream(s) [8] are of raw streams whose Events this pipeline indexed before");
    }

    @Test
    void streamsAFurtherRunIndexedBeforeAreRefusedForReprocessing() {
        // Duplicates are refused before the index is considered (L-04): indexing them again is a reprocess, which
        // starts the index fresh.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        w.stream(7, "ACME-EVENTS", "Events", "ev", 5L);

        final ToolResult called = call(Map.of("stream_ids", List.of(6, 7), "source_pipeline_uuid", "ev"),
                BuildToolCalls.user(Map.of("value", true)).context());

        assertThat(called.isError()).isTrue();
        assertThat(called.text()).contains("has already processed stream(s) [6]", "reprocess_streams");
        assertThat(w.created).hasSize(1);
    }

    @Test
    void aFurtherRunOfAPipelineThatIndexedBeforeItsCodeWasRecordedDropsTheIndexFirst() {
        // Indexed before the code was recorded (or by a run this server didn't record): taken as other code.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.idFilter("p1", 3, 5);
        // What it indexed before is on the cluster.
        w.presences.put("ecs-acme-v2", dataStream(40L));

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).containsExactly("drop_first", "needs_approval");
        assertThat(String.valueOf(gated.gates().getFirst().get("why_not_added"))).contains("isn't known");
    }

    @Test
    void anotherPipelinesFirstRunIntoAnIndexHoldingDocumentsStopsAsBefore() {
        // A different pipeline into the same index: its first run, as before (index_exists), whatever p1 recorded.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        final DocRef p2 = new DocRef(P1.getType(), "p2", "Acme-2");
        w.pipeline(p2, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n"
                                                                               + "{}")));
        w.elastic("p2");
        w.steppedClean(p2);
        w.stream(7, "ACME-EVENTS", "Events", "ev", 5L);
        w.presences.put("ecs-acme-v2", dataStream(1L));
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("pipeline_uuid", "p2");
        arguments.put("stream_ids", List.of(7));
        arguments.put("source_pipeline_uuid", "ev");

        final ToolResult called = ShownFirst.execute(w.createTool(),
                BuildToolCalls.call(ToolName.CREATE_PROCESSOR_FILTER.id(),
                JsonUtil.writeValueAsString(arguments)), BuildToolCalls.user(Map.of("value", true)).context());

        assertThat(ProcessingWorld.json(called)).containsEntry("status", ExistingIndexes.STATUS);
        assertThat(w.created).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aLuceneIndexTakesAFurtherRunAsElasticsearchDoes(final boolean codeChanged) {
        final DocRef index = w.world.inBuild(ProcessingWorld.BUILD, LuceneIndexDoc.TYPE, "ACME-INDEX", "i-1");
        w.pipeline(P1, true, "Indexes Acme.");
        w.lucene("p1", index);
        w.steppedClean(P1);
        w.pipeline(EV, true, null);
        w.translation("ev");
        w.stream(6, "ACME-EVENTS", "Events", "ev", 4L);
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        w.stream(7, "ACME-EVENTS", "Events", "ev", 5L);
        if (codeChanged) {
            final PipelineLayers changed = w.layer("p1", "xsltFilter", "XSLTFilter", "indexingFilter", "IndexingFilter")
                    .property("indexingFilter", "index", index)
                    .property("xsltFilter", "usePool", "false");
            w.layers("p1", changed);
            w.world.docs.put("p1", w.pipelineDoc("p1").copy().pipelineData(changed.data()).build());
        }

        final Gated second = gatedThrough(Map.of("stream_ids", List.of(7), "source_pipeline_uuid", "ev"));

        // The build's own Lucene index is emptied once approved, with no drop_first round.
        assertThat(second.statuses()).containsExactly("needs_approval");
        final Map<String, Object> details = details(second.gates().getFirst());
        if (codeChanged) {
            assertThat(details).containsKey("earlier documents").doesNotContainKey(IndexingRuns.ADDS);
            assertThat(String.valueOf(details.get(IndexingRuns.WHY_FRESH))).contains("changed since");
        } else {
            assertThat(details).containsKey(IndexingRuns.ADDS).doesNotContainKey("earlier documents");
        }
    }

    @Test
    void anExistingIndexHoldingDocumentsStopsTheFirstRunBeforeAnythingIsAsked() {
        // The first run going into a data stream of the same name that holds documents must be caught before
        // verify_index's counts, or the agent goes on to hand-write the XSLT.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.presences.put("ecs-acme-v2", dataStream(1234L));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult called = call(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"),
                user.context());

        assertThat(called.isError()).as(called.text()).isFalse();
        final Map<String, Object> result = ProcessingWorld.json(called);
        assertThat(result).containsEntry("status", ExistingIndexes.STATUS)
                .containsEntry("index", "ecs-acme-v2")
                .containsEntry("cluster", "ES_DEV")
                .containsEntry("exists_as", "a data stream")
                .containsEntry("documents", 1234);
        assertThat(String.valueOf(result.get("problem"))).contains("already exists on cluster ES_DEV")
                .contains("1234 document(s) this pipeline didn't index")
                .contains("verify_index's document counts would fail");
        assertThat(String.valueOf(result.get("hint"))).contains("Nothing has been processed")
                .contains("don't change the translation or its XSLT")
                .contains("index_dropped=true")
                .contains("rename_index");
        assertThat(actions(result)).singleElement()
                .satisfies(button -> assertThat(button.get("request")).isEqualTo("DELETE _data_stream/ecs-acme-v2"));
        // Nothing asked, nothing made.
        assertThat(user.forms()).isEmpty();
        assertThat(w.created).isEmpty();
        assertThat(w.lookedUp).containsExactly("c:ecs-acme-v2");

        // Said dropped but still there: checked again, not taken on trust.
        final ToolResult still = call(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev",
                "index_dropped", true), user.context());
        assertThat(String.valueOf(ProcessingWorld.json(still).get("problem")))
                .startsWith("index_dropped=true was given, but 'ecs-acme-v2' still exists");
        assertThat(w.created).isEmpty();

        // Dropped: the approval follows.
        w.presences.remove("ecs-acme-v2");
        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev",
                "index_dropped", true));
        assertThat(gated.statuses()).last().isEqualTo("needs_approval");
        assertThat(details(gated.gates().getLast())).doesNotContainKey(ExistingIndexes.EXISTING_INDEX);
        assertThat(gated.result().get("enabled")).isEqualTo(true);
    }

    @Test
    void anExistingEmptyIndexIsIndexedIntoAndSaidSo() {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.presences.put("ecs-acme-v2", dataStream(0L));

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).containsExactly("needs_approval");
        assertThat(String.valueOf(details(gated.gates().getFirst()).get(ExistingIndexes.EXISTING_INDEX)))
                .contains("already exists on cluster ES_DEV (a data stream), holding no documents");
        assertThat(gated.result().get("enabled")).isEqualTo(true);
    }

    @Test
    void anIndexThatCantBeLookedUpIsIndexedIntoAndSaidSo() {
        // Never a reason to stop: the cluster may refuse the lookup to an account that may write.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.presences.put("ecs-acme-v2", Presence.unknown("action [indices:admin/resolve/index] is unauthorized"));

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).containsExactly("needs_approval");
        assertThat(String.valueOf(details(gated.gates().getFirst()).get(ExistingIndexes.EXISTING_INDEX)))
                .contains("couldn't be checked (action [indices:admin/resolve/index] is unauthorized)");
        assertThat(gated.result().get("enabled")).isEqualTo(true);
    }

    @Test
    void anIndexThePipelineWroteToIsLookedUpBeforeTheDropIsAskedAndAgainOnceSaidDropped() {
        // The pipeline indexed before: the drop is asked for only once the cluster shows the index holds documents,
        // and index_dropped is checked, not taken on trust.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.idFilter("p1", 3, 4);
        w.presences.put("ecs-acme-v2", dataStream(10L));

        final ToolResult first = call(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"),
                BuildToolCalls.user(Map.of("value", true)).context());
        assertThat(ProcessingWorld.json(first)).containsEntry("status", "drop_first");
        assertThat(w.lookedUp).containsExactly("c:ecs-acme-v2");

        final ToolResult said = call(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev",
                "index_dropped", true), BuildToolCalls.user(Map.of("value", true)).context());
        final Map<String, Object> still = ProcessingWorld.json(said);
        assertThat(still).containsEntry("status", ExistingIndexes.STATUS);
        assertThat(String.valueOf(still.get("problem"))).contains("still exists");
        assertThat(w.created).isEmpty();
    }

    @Test
    void aFurtherRunIntoARenamedIndexTheClusterDoesntHaveNeedsNoDrop() {
        // After rename_index the new name holds nothing: asking for it to be dropped would leave the user nothing to
        // do, and index_dropped would never be given.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        w.stream(7, "ACME-EVENTS", "Events", "ev", 5L);
        w.elasticRenamed("p1", "ecs-acme-v3");
        w.lookedUp.clear();

        final Gated second = gatedThrough(Map.of("stream_ids", List.of(7), "source_pipeline_uuid", "ev"));

        assertThat(second.statuses()).containsExactly("needs_approval");
        final Map<String, Object> details = details(second.gates().getFirst());
        assertThat(details).doesNotContainKey(IndexingRuns.ALREADY_INDEXED);
        assertThat(String.valueOf(details.get(ExistingIndexes.EXISTING_INDEX)))
                .contains("'ecs-acme-v3' isn't on cluster ES_DEV yet")
                .contains("nothing to drop");
        assertThat(String.valueOf(second.gates().getFirst().get("summary")))
                .doesNotContain("once the index is dropped");
        assertThat(w.lookedUp).isNotEmpty().containsOnly("c:ecs-acme-v3");
        assertThat(String.valueOf(second.result().get("index_run"))).startsWith("started fresh: ");
        assertThat(w.created).hasSize(2);
    }

    @ParameterizedTest
    @MethodSource("clusterStates")
    void aFurtherRunAsksForADropOnlyWhenTheClusterMayHoldDocuments(final Presence presence,
                                                                    final boolean dropAsked) {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));
        w.stream(7, "ACME-EVENTS", "Events", "ev", 5L);
        w.elasticSettingChanged("p1");
        w.presences.put("ecs-acme-v2", presence);

        final ToolResult called = call(Map.of("stream_ids", List.of(7), "source_pipeline_uuid", "ev"),
                BuildToolCalls.user(Map.of("value", true)).context());

        final Map<String, Object> result = ProcessingWorld.json(called);
        if (dropAsked) {
            assertThat(result).containsEntry("status", "drop_first");
        } else {
            assertThat(result).containsEntry("enabled", true);
        }
    }

    static Stream<Arguments> clusterStates() {
        return Stream.of(
                // Holding documents: dropped first.
                Arguments.of(dataStream(12L), true),
                // There, but its documents couldn't be counted: may hold some, so asked as before.
                Arguments.of(new Presence(State.PRESENT, List.of("ecs-acme-v2"), List.of(), List.of(), null,
                        "count refused"), true),
                // The cluster couldn't be read: asked as before.
                Arguments.of(Presence.unknown("connection refused"), true),
                // There and empty: nothing to drop.
                Arguments.of(dataStream(0L), false),
                // Not there: nothing to drop.
                Arguments.of(Presence.absent(), false));
    }

    @Test
    void anIndexNothingWasIndexedIntoYetNeedsNoDrop() {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));

        assertThat(details(gated.gates().getFirst())).doesNotContainKey("already indexed");
    }

    @ParameterizedTest
    @MethodSource("agreements")
    void indexingIntoElasticsearchNeedsATemplateAgreedForTheCurrentPipeline(final Map<String, Object> agreed,
                                                                             final String message) {
        // Only a template the user confirmed, for this index and the documents the XSLT now writes, is asked about.
        elasticInBuild(agreed);

        final ToolResult result = call(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains(message);
        assertThat(w.created).isEmpty();
    }

    @Test
    void indexingIsRefusedWhileCheckEventsFailsTheEventsItWouldIndex() {
        // The agent must not go on to index after check_events reports ok: false.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        assertThat(w.world.records().recordCheckFailed(EV, List.of(6L))).isTrue();

        final CreateProcessorFilterTool tool = w.createTool();
        tool.setHolds(this::holds);
        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CREATE_PROCESSOR_FILTER.id(),
                JsonUtil.writeValueAsString(Map.of("pipeline_uuid", "p1", "stream_ids", List.of(6),
                        "source_pipeline_uuid", "ev"))), ProcessingWorld.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).startsWith("Nothing indexed: check_events reported ok: false for the Events of "
                                             + "'Acme-Events' (check_events over [6])")
                .contains("reprocess_streams");
        assertThat(w.created).isEmpty();
        // The same from reprocess_streams, for an indexing pipeline.
        w.idFilter("p1", 3, 6);
        final ReprocessStreamsTool reprocess = w.reprocessTool();
        reprocess.setHolds(this::holds);
        assertThat(ShownFirst.execute(reprocess, BuildToolCalls.call(ToolName.REPROCESS_STREAMS.id(),
                JsonUtil.writeValueAsString(Map.of("pipeline_uuid", "p1", "stream_ids", List.of(6),
                        "source_pipeline_uuid", "ev"))), ProcessingWorld.context()).text())
                .startsWith("Nothing indexed");
    }

    @Test
    void anEventsPipelinesOwnRunIsNotHeldByItsFailedCheck() {
        // The hold is on indexing: the translation is reprocessed to fix what failed.
        translationInBuild(true);
        w.stream(6, "ACME", "Raw Events", null, null);
        w.world.records().recordCheckFailed(P1, List.of(9L));

        final CreateProcessorFilterTool tool = w.createTool();
        tool.setHolds(this::holds);

        assertThat(holds().heldRun(P1, List.of(6L))).isEmpty();
    }

    private IndexingHolds holds() {
        return new IndexingHolds(w.world.records(), w.feeds.streamReader, w.world.documentAccess, w.world.guard(),
                w.world.pipelineShapes);
    }

    @Test
    void indexingFilterOnlySelectsEventsFromTheSourceEventsPipeline() {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        w.stream(7, "ACME-EVENTS", "Events", "ev", 4L);

        final Gated gated = gatedThrough(Map.of("stream_ids", List.of(6, 7), "source_pipeline_uuid", "ev"));

        assertThat(w.lastExpression()).isEqualTo(ExpressionOperator.builder().op(Op.AND)
                .addOperator(ExpressionOperator.builder().op(Op.OR)
                        .addTerm(ProcessorFilterWrites.term("Id", 6))
                        .addTerm(ProcessorFilterWrites.term("Id", 7))
                        .build())
                .addTerm(PIPELINE_TERM)
                .build());
        assertThat(String.valueOf(gated.result().get("scope"))).contains("only Events from pipeline 'Acme-Events'");
        assertThat(gated.result().get("events_from_pipeline")).isEqualTo("Acme-Events");
    }

    @Test
    void anIndexingPipelineInABuildTakesStreamIdsOnly() {
        // A feed scope for an indexing pipeline is refused, before any form: an
        // index in a build holds the Events streams it was given; promotion makes the filter that goes on.
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult result = call(Map.of("feed", "ACME", "stream_type", "Events", "created_after",
                "2026-09-29T00:00:00Z", "source_pipeline_uuid", "ev"), user.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("An indexing pipeline in a build takes stream_ids only",
                "indexed once the build is promoted");
        assertThat(user.forms()).isEmpty();
        assertThat(w.created).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("untied")
    void indexingRefusesEventsItCannotTieToTheSource(final List<Meta> streams,
                                                     final List<Integer> ids,
                                                     final String source,
                                                     final String message) {
        elasticInBuild(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}"));
        streams.forEach(w::stream);
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("stream_ids", ids);
        if (source != null) {
            arguments.put("source_pipeline_uuid", source);
        }

        final ToolResult result = call(arguments);

        assertThat(result.text()).contains(message);
        assertThat(w.created).isEmpty();
    }

    @Test
    void translationPipelinesTakeNoSourcePipeline() {
        translationInBuild(true);
        w.stream(6, "ACME", "Raw Events", null, null);

        final ToolResult result = call(Map.of("stream_ids", List.of(6), "source_pipeline_uuid", "ev"));

        assertThat(result.text()).contains("only for indexing pipelines");
    }

    @Test
    void indexingEventsFromAnotherPipelineNeedsTheUsersConfirmation() {
        inBuild();
        w.steppedClean(P1);
        w.layers("p1", w.layer("p1", "indexingFilter", "IndexingFilter"));
        // Not one this server built.
        w.pipeline(EV, false, null);
        w.translation("ev");
        w.stream(6, "ACME-EVENTS", "Events", "ev", 4L);
        final Map<String, Object> arguments = new LinkedHashMap<>(Map.of("stream_ids", List.of(6),
                "source_pipeline_uuid", "ev"));

        // Without a form the user can't be asked: nothing is made, and no id is given to pass back.
        final ToolResult refused = call(arguments);
        assertThat(refused.text()).startsWith("Not done: Index Events from pipeline 'Acme-Events', which this "
                                              + "server did not build?")
                .doesNotContain("confirmation_id");
        assertThat(w.created).isEmpty();

        final Gated gated = gatedThrough(arguments);

        // Each asked once: the confirmation, answered before the approval's details
        // stopped the call over /mcp, is taken on the call made again, not asked again.
        assertThat(gated.statuses()).containsExactly("needs_confirmation", "needs_approval");
        assertThat(String.valueOf(gated.gates().getFirst().get("summary"))).contains("which this server did not build");
        assertThat(gated.result().get("events_from_pipeline")).isEqualTo("Acme-Events");
        assertThat(w.lastExpression().getChildren().get(1)).isEqualTo(PIPELINE_TERM);
    }

    @Test
    void translationPipelinesOnlyProcessTheBuildsFeeds() {
        translationInBuild(true);
        w.feedAt("System/Feeds", "PROD-FEED", "pf", "Raw Events");
        w.stream(6, "PROD-FEED", "Raw Events", null, null);

        final ToolResult refused = call(Map.of("stream_ids", List.of(6)));
        final ToolResult byFeed = call(Map.of("feed", "PROD-FEED", "created_after", "2026-09-29T00:00:00Z"));

        assertThat(refused.text()).contains("Feed(s) ['PROD-FEED'] are not in this build");
        // The way to work on that feed's data is start_build feeds=; never a copy of its records (told to copy them
        // into a test feed, the agent would make one, and a workspace's sample files would go in).
        assertThat(refused.text()).contains("start_build").doesNotContain("upload_sample");
        assertThat(byFeed.text()).contains("not in this build");
        assertThat(w.created).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aBuildsFeedIsFoundWhateverCaseTheStreamDataSpellsIt(final boolean earlierFeed) {
        // DELINEA-SECRETSERVER-V1.0 in the build, an earlier Delinea-SecretServer-V1.0 in another: Stroom files the
        // new feed's sample under the earlier spelling, and processing would be refused as another build's feed. With
        // the earlier feed deleted, no feed has the stream data's spelling at all.
        otherInBuild();
        w.world.createTimeMs = 0;
        w.feeds.buildFeed(ProcessingWorld.BUILD, "DELINEA-SECRETSERVER-V1.0");
        if (earlierFeed) {
            w.feeds.buildFeed("a-earlier", "Delinea-SecretServer-V1.0");
        }
        w.stream(6, "Delinea-SecretServer-V1.0", "Raw Events", null, null);

        final Map<String, Object> made = ProcessingWorld.json(call(Map.of("stream_ids", List.of(6))));

        assertThat(made.get("filter_id")).isEqualTo(9);
        assertThat(w.created).hasSize(1);
    }

    @Test
    void aFeedWideFilterMayStartBeforeItsFeedWasMade() {
        // A feed deleted and made again: its streams from before, shown in its Data tab, must not be refused as an
        // earlier feed's. Stroom files streams by feed name, so they are the feed's own.
        otherInBuild();
        w.buildFeed("ACME");
        w.stream(6, "ACME", "Raw Events", null, null);

        final Gated gated = gatedThrough(Map.of("feed", "ACME", "created_after", "2026-10-01T00:00:00Z"));

        assertThat(w.created.getLast().getMinMetaCreateTimeMs())
                .isEqualTo(Instant.parse("2026-10-01T00:00:00Z").toEpochMilli());
        assertThat(String.valueOf(gated.result().get("scope")))
                .contains("created from 2026-10-01T00:00:00.000Z until now")
                .doesNotContain("when the feed was created");
    }

    @Test
    void aFeedWideFilterThatSelectsNoneOfTheFeedsStreamsIsRefused() {
        // created_after midnight UTC, after the sample arrived, would select nothing, ever.
        otherInBuild();
        w.buildFeed("ACME");
        w.stream(6, "ACME", "Raw Events", null, null);
        // From before the feed was made (one deleted and made again): the feed's own, so listed too.
        w.stream(Meta.builder().id(2).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(ProcessingWorld.FEED_MADE - 60_000).build());

        final ToolResult result = call(Map.of("feed", "ACME", "created_after", "2026-10-10T00:00:00Z"));

        assertThat(result.text()).contains("selects none of the feed's streams")
                .contains(": 2 (2026-10-09T21:05:40.000Z), 6 (2026-10-09T21:07:40.000Z). To process the sample, "
                          + "give stream_ids");
        assertThat(w.created).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFeedFilterForNewDataOnlyIsRefusedInABuild(final boolean filtered) {
        // Not the discovery flow (the sample processed by stream id, then the feed's new data from now on): a build's
        // feed filter is a window of what is there; new data waits for promotion, so a window holding no stream is
        // refused.
        otherInBuild();
        w.buildFeed("ACME");
        w.stream(6, "ACME", "Raw Events", null, null);
        if (filtered) {
            w.idFilter("p1", 3, 6);
        } else {
            w.output(6, 99, "Events", "p1", 3);
        }

        final ToolResult result = call(Map.of("feed", "ACME", "created_after", "2026-10-10T00:00:00Z"));

        assertThat(result.text()).contains("selects none of the feed's streams: none was created then",
                "streams arriving later are processed once the build is promoted");
        assertThat(w.created).isEmpty();
    }

    // Where the user asks for the latest 48 hours only and the survey reads them (2026-11-30T14:55 to
    // 2026-12-02T14:55), the filter must not be given created_after 2026-11-01, translating 142 older raw streams no
    // one surveyed.
    @Test
    void aFeedWindowStartingBeforeTheSurveysWindowIsRefused() {
        translationInBuild(true);
        final long surveyedFrom = ProcessingWorld.FEED_MADE + 20L * DAY;
        surveyed(Instant.ofEpochMilli(surveyedFrom).toString(), Instant.ofEpochMilli(surveyedFrom + 2 * DAY)
                .toString());
        w.stream(Meta.builder().id(12).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(ProcessingWorld.FEED_MADE + DAY).build());
        w.stream(Meta.builder().id(13).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(surveyedFrom + DAY).build());

        final ToolResult result = call(Map.of("feed", "ACME", "created_after", "2026-10-09T22:00:00Z"));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("This filter's window (from 2026-10-09T22:00:00.000Z to "
                                           + "2026-11-08T21:06:40.000Z) starts before the window build 'acme-v1' "
                                           + "surveyed feed ACME over (from 2026-10-29T21:06:40.000Z to "
                                           + "2026-10-31T21:06:40.000Z)",
                "(created_after=2026-10-29T21:06:40.000Z)",
                "survey_feed build=acme-v1 feed=ACME time_from=2026-10-09T22:00:00.000Z");
        assertThat(w.created).isEmpty();
    }

    // Its start at the survey's, its end later than the survey's (streams arriving after it are the feed's later
    // ones), or a survey with no window (a spread over the feed's life) or one open at its start: not refused.
    @ParameterizedTest
    @ValueSource(strings = {"at the survey's start", "no window", "open start"})
    void aFeedWindowWithinOrAfterTheSurveysOrWithNoneIsMade(final String surveyed) {
        translationInBuild(true);
        final long surveyedFrom = ProcessingWorld.FEED_MADE + 20L * DAY;
        switch (surveyed) {
            case "no window" -> surveyed(null, null);
            case "open start" -> surveyed(null, Instant.ofEpochMilli(surveyedFrom).toString());
            default -> surveyed(Instant.ofEpochMilli(surveyedFrom).toString(),
                    Instant.ofEpochMilli(surveyedFrom + 2 * DAY).toString());
        }
        w.stream(Meta.builder().id(13).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(surveyedFrom + 5 * DAY).build());

        final Gated gated = gatedThrough(Map.of("feed", "ACME", "created_after",
                "at the survey's start".equals(surveyed)
                        ? Instant.ofEpochMilli(surveyedFrom).toString()
                        : "2026-10-09T22:00:00Z"));

        assertThat(gated.result().get("enabled")).isEqualTo(true);
        assertThat(w.created).hasSize(1);
    }

    @Test
    void theSameFeedWideFilterIsNotMadeTwice() {
        otherInBuild();
        w.buildFeed("ACME");
        w.filter("p1", 775, true, ExpressionOperator.builder()
                .addTerm(ProcessorFilterWrites.term("Feed", "ACME"))
                .addTerm(ProcessorFilterWrites.term("Type", "Raw Events"))
                .build(), ProcessingWorld.FEED_MADE);
        w.stream(Meta.builder().id(12).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(ProcessingWorld.FEED_MADE + 100_000_000L).build());

        final ToolResult result = call(Map.of("feed", "ACME", "created_after", "2026-10-09T22:00:00Z"));

        assertThat(result.text()).contains("Processor filter 775 on this pipeline already selects these streams");
        assertThat(w.created).isEmpty();
    }

    @Test
    void aFeedWindowOverlappingAnEarlierOnesIsRefusedAndOneAfterItIsMade() {
        // Two filters of the same selection both process the streams created where their windows overlap.
        otherInBuild();
        w.buildFeed("ACME");
        final ExpressionOperator selection = ExpressionOperator.builder()
                .addTerm(ProcessorFilterWrites.term("Feed", "ACME"))
                .addTerm(ProcessorFilterWrites.term("Type", "Raw Events"))
                .build();
        final long ended = ProcessingWorld.FEED_MADE + 50_000_000L;
        w.filters.computeIfAbsent("p1", uuid -> new ArrayList<>()).add(ProcessorFilter.builder().id(775)
                .pipelineUuid("p1").enabled(true).queryData(QueryData.builder().expression(selection).build())
                .minMetaCreateTimeMs(ProcessingWorld.FEED_MADE).maxMetaCreateTimeMs(ended).build());
        w.stream(Meta.builder().id(12).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(ProcessingWorld.FEED_MADE + 100_000_000L).build());

        final ToolResult overlapping = call(Map.of("feed", "ACME", "created_after", "2026-10-09T22:00:00Z"));

        assertThat(overlapping.text()).contains("Processor filter 775 on this pipeline already selects these "
                                                + "streams (created from 2026-10-09T21:06:40.000Z to ",
                "in a window overlapping this one", "created_after later than ");
        assertThat(w.created).isEmpty();

        call(Map.of("feed", "ACME", "created_after", Instant.ofEpochMilli(ended + 1).toString()));

        assertThat(w.created).hasSize(1);
        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isEqualTo(ended + 1);
    }

    @Test
    void anExistingFeedsStreamsAreProcessedIntoATestFeedInTheBuild() {
        // A build on an existing feed's data processes its streams where they are, the
        // Events written to a test feed the server makes in the build through the StreamAppender's feed property;
        // nothing is uploaded and no feed is made for raw samples.
        otherInBuild();
        w.feeds.facts.sources = List.of("PROD-FEED");
        w.feedAt("System/Feeds", "PROD-FEED", "pf", "Raw Events");
        w.stream(6, "PROD-FEED", "Raw Events", null, null);

        final Map<String, Object> result = ProcessingWorld.json(call(Map.of("stream_ids", List.of(6))));

        assertThat(w.created).hasSize(1);
        assertThat(result.get("output_feed")).isEqualTo("PROD-FEED-MCP-TEST");
        assertThat(result.get("enabled")).isEqualTo(false);
        assertThat(String.valueOf(result.get("output_note"))).contains("not into the production feed")
                .contains("Nothing is uploaded").contains("(made now)");
        assertThat(PipelineDocs.addedProperties(w.pipelineDoc("p1")))
                .extracting(property -> property.getElement() + "." + property.getName() + "="
                                        + property.getValue().getEntity().getName())
                .containsExactly("streamAppender.feed=PROD-FEED-MCP-TEST");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPromotedPipelineGetsNoSampleFilterEnabledOrOtherwise(final boolean indexing) {
        // Sample filters are created enabled only in a build. Promotion takes mcp-managed off
        // (only mcp-generated stays), and the write guard then refuses the pipeline before any form or filter.
        w.pipeline(P1, false, null, WriteGuard.GENERATED);
        if (indexing) {
            w.elastic("p1");
        } else {
            w.translation("p1");
        }
        w.stream(6, "ACME", "Raw Events", null, null);

        final ToolResult created = call(Map.of("stream_ids", List.of(6)));
        final ToolResult reprocessed = ShownFirst.execute(w.reprocessTool(),
                BuildToolCalls.call(ToolName.REPROCESS_STREAMS.id(),
                "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6]}"), ProcessingWorld.context());

        assertThat(created.text()).contains("was not created by this server");
        assertThat(reprocessed.text()).contains("was not created by this server");
        assertThat(w.created).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("wrongMoves")
    void aWrongMoveIsStoppedAndSaysWhatToDoInstead(final String name,
                                                   final Map<String, Object> arguments,
                                                   final boolean stepped,
                                                   final boolean elastic,
                                                   final List<String> says) {
        // Each is refused, and the message names the call that puts it right, so an agent that reads it gets back on
        // the path.
        inBuild();
        if (stepped) {
            w.steppedClean(P1);
        }
        if (elastic) {
            w.elastic("p1");
            w.pipeline(EV, true, null);
            w.translation("ev");
            w.stream(5, "ACME-EVENTS", "Events", "ev", 4L);
        } else {
            w.translation("p1");
            w.buildFeed("ACME");
            w.stream(5, "ACME", "Raw Events", null, null);
            w.idFilter("p1", 3, 5);
        }

        final ToolResult result = call(arguments);

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains(says);
        // Never a template the cluster could be given unagreed.
        assertThat(result.text()).doesNotContain("\"dev_tools\"");
    }

    static Stream<Arguments> drops() {
        return Stream.of(
                Arguments.of("PUT _index_template/ecs-acme-v2\n{}", "DELETE ecs-acme-v2."),
                Arguments.of("PUT _index_template/ecs-acme-v2\n{\"data_stream\": {}}",
                        "DELETE _data_stream/ecs-acme-v2."));
    }

    static Stream<Arguments> agreements() {
        final Map<String, Object> otherIndex = ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}");
        otherIndex.put("index", "ecs-acme-v1");
        final Map<String, Object> changed = ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}");
        changed.put("xslt", "feedfacefeedface");
        return Stream.of(
                Arguments.of(null, "No Elasticsearch index template has been agreed with the user for index "
                                   + "'ecs-acme-v2'"),
                Arguments.of(otherIndex, "No Elasticsearch index template has been agreed"),
                Arguments.of(changed, "The indexing XSLT changed since index template 'ecs-acme-v2' was agreed"));
    }

    static Stream<Arguments> untied() {
        final Meta fromOther = Meta.builder().id(6).feedName("ACME-EVENTS").typeName("Events").pipelineUuid("other")
                .status(Status.UNLOCKED).createMs(ProcessingWorld.FEED_MADE).build();
        final Meta raw = Meta.builder().id(7).feedName("ACME").typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(ProcessingWorld.FEED_MADE).build();
        return Stream.of(
                Arguments.of(List.of(), List.of(6), null, "needs source_pipeline_uuid"),
                Arguments.of(List.of(fromOther), List.of(6), "ev", "Stream(s) [6] were not produced by "
                                                                   + "'Acme-Events'"),
                Arguments.of(List.of(raw), List.of(6, 7), "ev", "Mixed stream types"));
    }

    static Stream<Arguments> wrongMoves() {
        return Stream.of(
                Arguments.of("process before a clean step", Map.of("stream_ids", List.of(6)), false, false,
                        List.of("no clean step", "step_sample")),
                Arguments.of("index before the template is agreed (VS Code)",
                        Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"), true, true,
                        List.of("No Elasticsearch index template has been agreed",
                                "propose_index_template pipeline_uuid=p1", "example_template=",
                                "template_committed_by_user=true")),
                Arguments.of("both a sample and a feed scope", Map.of("stream_ids", List.of(5), "feed", "ACME"),
                        true, false, List.of("Give either stream_ids")),
                Arguments.of("a whole feed with no start time", Map.of("feed", "ACME"), true, false,
                        List.of("needs created_after")),
                Arguments.of("process a stream again with a new filter", Map.of("stream_ids", List.of(5)), true,
                        false, List.of("already processed", "reprocess_streams")));
    }

    // p1, a translation pipeline, in the build, its feed ACME the build's, optionally stepped clean.
    private void translationInBuild(final boolean stepped) {
        inBuild();
        w.translation("p1");
        w.buildFeed("ACME");
        if (stepped) {
            w.steppedClean(P1);
        }
    }

    // p1 in the build, neither translation nor indexing (a StreamAppender with no stream type), stepped clean.
    private void otherInBuild() {
        inBuild();
        w.layers("p1", w.layer("p1", "xsltFilter", "XSLTFilter", "streamAppender", "StreamAppender"));
        w.steppedClean(P1);
    }

    // p1, an Elasticsearch indexing pipeline in the build with the agreed template (or none), reading Events
    // stream 6 from ev, an events pipeline of the build.
    private void elasticInBuild(final Map<String, Object> agreed) {
        w.pipeline(P1, true, agreed == null
                ? "Indexes Acme."
                : ProcessingWorld.withAgreed(agreed));
        w.elastic("p1");
        w.steppedClean(P1);
        w.pipeline(EV, true, null);
        w.translation("ev");
        w.stream(6, "ACME-EVENTS", "Events", "ev", 4L);
    }

    @Test
    void aSampleFilterIsRefusedForAStreamAnEnabledFeedFilterOfThePipelineSelects() {
        // A feed-wide filter of the build's translation runs; a stream arrives and, before its task has written
        // anything, is given as a sample. Reading only Id terms and outputs, both filters would process it.
        w.pipeline(P1, true, null);
        w.translation("p1");
        w.buildFeed("ACME");
        w.steppedClean(P1);
        w.filter("p1", 30, true, ExpressionOperator.builder().op(Op.AND)
                .addTerm(ProcessorFilterWrites.term("Feed", "ACME"))
                .addTerm(ProcessorFilterWrites.term("Type", "Raw Events"))
                .build(), ProcessingWorld.FEED_MADE);
        w.stream(6, "ACME", "Raw Events", null, null);

        final ToolResult result = ShownFirst.execute(w.createTool(),
                BuildToolCalls.call(ToolName.CREATE_PROCESSOR_FILTER.id(),
                JsonUtil.writeValueAsString(Map.of("pipeline_uuid", "p1", "stream_ids", List.of(6)))),
                BuildToolCalls.user(Map.of("value", true)).context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("already selects stream(s) 6 (filter 30)", "process them twice",
                "wait_for_processing");
        assertThat(w.created).isEmpty();
    }

    private static Presence dataStream(final long documents) {
        return new Presence(State.PRESENT, List.of("ecs-acme-v2"), List.of(), List.of(), documents, null);
    }

    // The build's survey of feed ACME, of a window of time from and to (ISO times, null for open), or with no
    // window for both null (a spread over the feed's life).
    private void surveyed(final String from, final String to) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", "ACME");
        result.put("format", "json lines");
        result.put("streams_read", List.of(13L));
        result.put("saturated", true);
        if (from != null || to != null) {
            final Map<String, Object> window = new LinkedHashMap<>();
            window.put("time_from", from);
            window.put("time_to", to);
            result.put(SurveyDoc.WINDOW, window);
        }
        final Map<String, Object> state = SurveyDoc.merge(null, result, Map.of(), 2, "now");
        final String survey = w.world.inBuild(ProcessingWorld.BUILD, DocumentationDoc.TYPE,
                SurveyDoc.docName("ACME"), null).getUuid();
        w.world.docs.put(survey, DocumentationDoc.builder().uuid(survey).name(SurveyDoc.docName("ACME"))
                .version("v0").data(SurveyDoc.render(state)).build());
    }

    private void inBuild() {
        w.pipeline(P1, true, null);
    }

    private ToolResult call(final Map<String, Object> arguments) {
        return call(arguments, ProcessingWorld.context());
    }

    private ToolResult call(final Map<String, Object> arguments, final ToolCallContext context) {
        final Map<String, Object> all = new LinkedHashMap<>(arguments);
        all.put("pipeline_uuid", "p1");
        return ShownFirst.execute(w.createTool(), BuildToolCalls.call(ToolName.CREATE_PROCESSOR_FILTER.id(),
                JsonUtil.writeValueAsString(all)), context);
    }

    // Calls as a user agreeing to every gate: the gates seen (each form, as the round it once was, and each
    // drop_first), and the final result.
    private Gated gatedThrough(final Map<String, Object> arguments) {
        final Map<String, Object> given = new LinkedHashMap<>(arguments);
        final List<Map<String, Object>> gates = new ArrayList<>();
        // The user agrees in every form the call shows.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        while (true) {
            final int asked = user.forms().size();
            final ToolResult called = call(given, user.context());
            gates.addAll(user.forms().subList(asked, user.forms().size()));
            assertThat(called.isError()).as(called.text()).isFalse();
            final Map<String, Object> result = ProcessingWorld.json(called);
            final String status = String.valueOf(result.get("status"));
            if ("drop_first".equals(status)) {
                gates.add(result);
                // The cluster admin drops it.
                w.presences.clear();
                given.put("index_dropped", true);
                continue;
            }
            return new Gated(gates, result);
        }
    }

    static Map<String, Object> details(final Map<String, Object> gate) {
        return details(gate, "details");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> details(final Map<String, Object> result, final String key) {
        return (Map<String, Object>) result.get(key);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> actions(final Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("user_actions");
    }


    // --------------------------------------------------------------------------------


    // A user of the chat: a form's answer is found by its id when the call is made again, as the chat does; until the
    // user answers, the call waits (each form asked kept as its id and text).
    static final class ReplayUser implements UserQuestions {

        private final List<String> asked = new ArrayList<>();
        // The details shown first, before their forms.
        private final List<String> shownFirst = new ArrayList<>();
        private boolean answered;

        private ToolCallContext context() {
            return ToolCallContext.builder(ToolSession.chat(1)).userQuestions(this).build();
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public void showingFirst(final NeedsShowing showing) {
            shownFirst.add(String.valueOf(showing.result().get("table")));
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            asked.add(callId + "\n" + intro);
            if (!answered) {
                throw new AiChatRunManager.WaitingForUserException("Waiting for the user");
            }
            return new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true));
        }
    }

    // The gates a call went through, and its result.
    record Gated(List<Map<String, Object>> gates, Map<String, Object> result) {

        List<String> statuses() {
            return gates.stream().map(gate -> String.valueOf(gate.get("status"))).toList();
        }
    }
}
