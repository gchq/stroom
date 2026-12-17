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
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.streams.FeedAccess;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.docref.DocRef;
import stroom.entity.shared.ExpressionCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.processor.api.ProcessorTaskService;
import stroom.processor.shared.Processor;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.ProcessorTask;
import stroom.processor.shared.TaskStatus;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;

/// wait_for_processing: each case was seen in testing, as its comment says.
class TestWaitForProcessingTool {

    // The details shown first, over /mcp, before their forms ([#agreeing]).
    private final List<String> shownFirst = new ArrayList<>();

    private static final long FEED_MADE = 1791580000000L;   // 2026-10-09T21:06:40Z
    private static final String BUILD = "acme-v1";
    private static final DocRef P1 = new DocRef(PipelineDoc.TYPE, "p1", "Acme-Events");

    private final BuildWorld world = new BuildWorld();
    private final ProcessorFilterAccess processorFilterAccess = Mockito.mock(ProcessorFilterAccess.class);
    private final FeedAccess feedAccess = Mockito.mock(FeedAccess.class);
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final ProcessorTaskService taskService = Mockito.mock(ProcessorTaskService.class);
    private final StreamSummaries streamSummaries = Mockito.mock(StreamSummaries.class);
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final AtomicInteger pauses = new AtomicInteger();
    private final List<String> said = new ArrayList<>();
    private List<ProcessorFilter> filters = List.of();
    private final Map<Long, List<Meta>> children = new LinkedHashMap<>();
    private final Map<Long, Meta> metas = new LinkedHashMap<>();
    // The tasks the wait reads for the streams (by Meta Id), on each read; and those processing_status counts.
    private Function<Integer, List<ProcessorTask>> streamTasks = read -> List.of();
    private List<ProcessorTask> filterTasks = List.of();
    private final AtomicInteger streamTaskReads = new AtomicInteger();
    private WaitForProcessingTool.Pause pause = duration -> {
        pauses.incrementAndGet();
        clock.addAndGet(duration.toMillis());
    };

    @BeforeEach
    void setUp() {
        elements("xsltFilter", "XSLTFilter", "streamAppender", "StreamAppender");
        Mockito.when(feedAccess.canView(anyString())).thenReturn(true);
        Mockito.when(processorFilterAccess.filtersOf(any())).thenAnswer(inv ->
                new ProcessorFilterAccess.Filters(filters, null));
        Mockito.when(streamReader.children(anyLong(), anyInt())).thenAnswer(inv -> children.getOrDefault(
                (Long) inv.getArgument(0), List.of()).stream().map(meta -> new MetaRow(meta, null, Map.of())).toList());
        Mockito.when(streamReader.metaRow(anyLong())).thenAnswer(inv -> Optional.ofNullable(metas.get(
                (Long) inv.getArgument(0))).map(meta -> new MetaRow(meta, null, Map.of())));
        Mockito.when(taskService.find(any(ExpressionCriteria.class))).thenAnswer(inv -> {
            final ExpressionCriteria criteria = inv.getArgument(0);
            if (criteria.getPageRequest().getOffset() > 0) {
                return ResultPage.empty();
            }
            return criteria.getExpression().toString().contains("Meta Id")
                    ? new ResultPage<>(streamTasks.apply(streamTaskReads.incrementAndGet()))
                    : new ResultPage<>(filterTasks);
        });
    }

    @Test
    void theCodeThatMadeTheOutputIsNoted() {
        // Seen (Azure onboarding): Events made without a processing call recording the code were dated by its latest
        // save, so an identical re-save made them old. The newest output found is noted (EventsFreshness#noteMade).
        inBuildSteppedClean();
        filters = List.of(filter(9, true));
        filterTasks = List.of(task(TaskStatus.COMPLETE, null));
        children.put(5L, List.of(output(20, "Events", 9).copy().createMs(3_000L).build(),
                output(21, "Error", 9).copy().createMs(4_000L).build()));
        final EventsFreshness freshness = Mockito.mock(EventsFreshness.class);
        final WaitForProcessingTool tool = tool();
        tool.setFreshness(() -> freshness);

        BuildToolCalls.json(ShownFirst.execute(tool, BuildToolCalls.call(WaitForProcessingTool.NAME,
                "{\"pipeline_uuid\": "
                + "\"p1\", \"stream_ids\": [5], \"timeout_seconds\": 5, \"filter_id\": 9}"), context()).text());

        Mockito.verify(freshness).noteMade("p1", 3_000L);
    }

    @Test
    void waitCountsOnlyTheGivenFiltersOutputs() {
        inBuildSteppedClean();
        filters = List.of(filter(9, true));
        filterTasks = List.of(task(TaskStatus.COMPLETE, null));
        children.put(5L, List.of(output(20, "Events", 3), output(30, "Events", 9)));

        final Map<String, Object> everything = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                    + "\"timeout_seconds\": 5}");
        final Map<String, Object> latest = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 5, \"filter_id\": 9}");

        assertThat(everything.get("gate")).isEqualTo("fail");
        assertThat(String.valueOf(((List<?>) everything.get("problems")).getFirst())).contains("filter_id");
        assertThat(latest.get("gate")).isEqualTo("pass");
        assertThat(latest.get("streams")).isEqualTo(List.of(Map.of("input", 5, "events", List.of(30),
                "errors", List.of())));
    }

    @Test
    void withNoEventsToShowTheWaitIsForTheStreamsOwnTask() {
        // Seen in e2e: a promoted indexing pipeline's earlier tasks were all complete before its filter made one for
        // the new stream, and the gate passed with nothing indexed.
        inBuildSteppedClean();
        filters = List.of(filter(9, true));
        filterTasks = List.of(task(TaskStatus.COMPLETE, 4L));
        streamTasks = read -> read > 1
                ? List.of(task(TaskStatus.COMPLETE, 5L))
                : List.of();
        selectable(5);

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 60, \"expect_events\": false, "
                                                + "\"filter_id\": 9}");

        assertThat(streamTaskReads.get()).isEqualTo(2);
        assertThat(result.get("finished")).isEqualTo(true);
        assertThat(result.get("gate")).isEqualTo("pass");

        streamTasks = read -> List.of();
        filterTasks = List.of(task(TaskStatus.PROCESSING, 5L));
        final Map<String, Object> waited = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 0, \"expect_events\": false}");
        assertThat(waited.get("finished")).isEqualTo(false);
        assertThat(waited.get("gate")).isEqualTo("fail");
    }

    @ParameterizedTest
    @ValueSource(strings = {"StandardKafkaProducer", "ElasticIndexingFilter"})
    void aPipelineThatWritesNoStreamIsDoneWhenItsTaskEnds(final String type) {
        // Seen in Stroom: an Events pipeline that writes only on error, and an indexing pipeline, each waited out
        // two timeouts at "0 of 3 streams have output; tasks: 6 complete".
        inBuildSteppedClean();
        elements("xsltFilter", "XSLTFilter", "out", type);
        endedTask();

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 60, \"expect_events\": true}");

        assertThat(pauses.get()).isZero();
        assertThat(result.get("gate")).isEqualTo("pass");
        assertThat(result.get("finished")).isEqualTo(true);
        assertThat(String.valueOf(result.get("output"))).contains("none expected");
        assertThat(result.get("streams")).isEqualTo(List.of(Map.of("input", 5, "events", List.of(),
                "errors", List.of())));
    }

    @Test
    void anOutputStillBeingWrittenIsWaitedFor() {
        // Seen in Stroom: "finished" with a 100,000-event stream still being written, so it couldn't be read, and
        // its Error stream not yet made.
        inBuildSteppedClean();
        filters = List.of(filter(9, true));
        selectable(5);
        streamTasks = read -> List.of(task(read > 1
                ? TaskStatus.COMPLETE
                : TaskStatus.PROCESSING, 5L));
        children.put(5L, List.of(locked(output(20, "Events", 9))));
        pause = duration -> {
            pauses.incrementAndGet();
            clock.addAndGet(duration.toMillis());
            children.put(5L, List.of(output(20, "Events", 9)));
        };

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 60, \"filter_id\": 9}");

        assertThat(pauses.get()).isEqualTo(1);
        assertThat(result.get("finished")).isEqualTo(true);
        assertThat(result.get("gate")).isEqualTo("pass");
        assertThat(result.get("streams")).isEqualTo(List.of(Map.of("input", 5, "events", List.of(20),
                "errors", List.of())));
    }

    @Test
    void anOutputWrittenWhileItsTaskIsStillToEndIsWaitedFor() {
        // The Error stream is made as the task ends, after the output is written.
        inBuildSteppedClean();
        filters = List.of(filter(9, true));
        selectable(5);
        streamTasks = read -> List.of(task(read > 1
                ? TaskStatus.COMPLETE
                : TaskStatus.PROCESSING, 5L));
        children.put(5L, List.of(output(20, "Events", 9)));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 60, \"filter_id\": 9}");

        assertThat(pauses.get()).isEqualTo(1);
        assertThat(result.get("gate")).isEqualTo("pass");
    }

    @Test
    void warningsBesideTheOutputAreGivenToLookInto() {
        // Seen in Stroom: a warning that characters not valid in XML were removed went unread, the gate passing.
        inBuildSteppedClean();
        endedTask();
        children.put(5L, List.of(output(20, "Events", 9), output(21, "Error", 9)));
        final String removed = "Some characters that are not valid in XML v1.1 were removed from the input stream";
        Mockito.when(streamSummaries.summariseErrors(21L)).thenReturn(Map.of("groups", List.of(
                errorGroup("WARN", "invalidCharFilterReader", "review", removed, false),
                errorGroup("WARN", "xsltFilter", "benign", "An accepted one", true))));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 60}");

        assertThat(result.get("gate")).isEqualTo("pass");
        assertThat(result.get("look_into")).isEqualTo(List.of(Map.of("severity", "WARN",
                "element", "invalidCharFilterReader", "class", "review", "count", 1, "inputs", List.of(5),
                "message", removed)));
        assertThat(result.get("look_into_hint")).isEqualTo(WaitForProcessingTool.LOOK_INTO_HINT);
        assertThat(result.get("accepted")).isEqualTo("1 kind(s) the user accepted, 1 in all, left out");
    }

    @Test
    void aKindOfWarningIsGivenOnceForEveryStreamItWasWrittenFor() {
        // Seen: a lookup miss of a site's decoration XSLT, about a thousand a stream, listed once for each stream; the
        // XSLT inherited from the pipeline's template, not the build's, yet taken for the translation's.
        world.inBuild(BUILD, PipelineDoc.TYPE, P1.getName(), P1.getUuid());
        world.inBuild(BUILD, XsltDoc.TYPE, "Acme-Translation", "x1");
        world.add(XsltDoc.TYPE, "Site-Decoration", world.folder("System/Shared").uuid, "x9");
        PipelineLayers.given(world.pipelineService, P1.getUuid(), PipelineLayers.of(PipelineLayers.layer(
                        P1.getUuid())
                .chain("xsltFilter", "XSLTFilter", "decorationFilter", "XSLTFilter", "streamAppender",
                        "StreamAppender")
                .property("xsltFilter", "xslt", new DocRef(XsltDoc.TYPE, "x1", "Acme-Translation"))
                .property("decorationFilter", "xslt", new DocRef(XsltDoc.TYPE, "x9", "Site-Decoration"))));
        assertThat(world.records().recordPassed(P1, BuildRecords.STEPPED, null, null)).contains("recorded");
        filters = List.of(filter(9, true));
        filterTasks = List.of(task(TaskStatus.COMPLETE, 5L), task(TaskStatus.COMPLETE, 7L));
        streamTasks = read -> List.of(task(TaskStatus.COMPLETE, 5L), task(TaskStatus.COMPLETE, 7L));
        selectable(5);
        selectable(7);
        children.put(5L, List.of(output(20, "Events", 9), output(21, "Error", 9)));
        children.put(7L, List.of(output(30, "Events", 9), output(31, "Error", 9)));
        final Map<String, Object> missed = errorGroup("WARN", "decorationFilter", "review",
                "Lookup - Key not found (map 'Logins', key 'system')", false);
        missed.put("count", 888);
        final Map<String, Object> other = errorGroup("WARN", "decorationFilter", "review",
                "Lookup - Key not found (map 'Logins', key 'svc-backup')", false);
        other.put("count", 1000);
        Mockito.when(streamSummaries.summariseErrors(21L)).thenReturn(Map.of("groups", List.of(missed)));
        Mockito.when(streamSummaries.summariseErrors(31L)).thenReturn(Map.of("groups", List.of(other)));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5, 7], "
                                                + "\"timeout_seconds\": 60}");

        assertThat(result.get("look_into")).isEqualTo(List.of(Map.of("severity", "WARN",
                "element", "decorationFilter", "class", "review", "count", 1888, "inputs", List.of(5, 7),
                "message", "Lookup - Key not found (map 'Logins', key 'system')",
                "element_code", "runs XSLT 'Site-Decoration', which this build didn't write")));
    }

    @Test
    void theUserAcceptsAKindOfWarningForTheBuildInAForm() {
        inBuildSteppedClean();
        endedTask();
        children.put(5L, List.of(output(20, "Events", 9)));
        final List<String> asked = new ArrayList<>();
        final String accept = "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], \"timeout_seconds\": 5, "
                              + "\"accept_warnings\": [{\"element\": \"decorationFilter\", "
                              + "\"example\": \"Lookup - Key not found (map 'Logins', key 'system')\", "
                              + "\"reason\": \"service accounts have no HR record\"}]}";

        final Map<String, Object> result = BuildToolCalls.json(ShownFirst.execute(tool(), BuildToolCalls.call(
                WaitForProcessingTool.NAME, accept), agreeing(asked)).text());
        // Recorded already: not asked again.
        final Map<String, Object> again = BuildToolCalls.json(ShownFirst.execute(tool(), BuildToolCalls.call(
                WaitForProcessingTool.NAME, accept), agreeing(asked)).text());

        assertThat(asked).hasSize(1);
        assertThat(asked.getFirst()).startsWith("Accept 1 kind(s) of warning or error as expected for build "
                                                + "'acme-v1', so later reports leave them out");
        // Its details shown first, over /mcp too (decided by the user 2026-12-17).
        assertThat(shownFirst).singleElement().asString()
                .contains("decorationFilter: Lookup - Key not found (map 'Logins', key 'system') -- service "
                          + "accounts have no HR record");
        assertThat(result.get("accepted_now")).isEqualTo("1 kind(s), recorded for the build");
        assertThat(again).doesNotContainKey("accepted_now");
        assertThat(world.records().acceptedWarnings(BUILD)).singleElement().satisfies(entry -> {
            assertThat(entry.element()).isEqualTo("decorationFilter");
            assertThat(entry.pattern()).isEqualTo(ErrorTriage.normalise("Lookup - Key not found (map 'Logins', "
                                                                        + "key 'system')"));
            assertThat(entry.reason()).isEqualTo("service accounts have no HR record");
        });
    }

    @Test
    void acceptingNeedsAFormAndAPipelineInABuild() {
        endedTask();
        children.put(5L, List.of(output(20, "Events", 9)));
        world.add(PipelineDoc.TYPE, P1.getName(), world.folder("System/Feeds").uuid, P1.getUuid());
        final String accept = "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], \"accept_warnings\": "
                              + "[{\"example\": \"Lookup - Key not found\", \"reason\": \"expected\"}]}";

        final ToolResult outside = ShownFirst.execute(tool(), BuildToolCalls.call(WaitForProcessingTool.NAME, accept),
                agreeing(new ArrayList<>()));

        assertThat(outside.text()).startsWith("Nothing accepted: accept_warnings are recorded for a pipeline in a "
                                              + "build");
        assertThat(tool().isReadOnly(BuildToolCalls.call(WaitForProcessingTool.NAME, accept))).isFalse();
        assertThat(tool().isReadOnly(BuildToolCalls.call(WaitForProcessingTool.NAME,
                "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5]}"))).isTrue();
        assertThat(tool().confirmsItself()).isTrue();
    }

    @Test
    void errorsThatMustBeFixedBesideTheOutputFailTheGate() {
        inBuildSteppedClean();
        endedTask();
        children.put(5L, List.of(output(20, "Events", 9), output(21, "Error", 9)));
        Mockito.when(streamSummaries.summariseErrors(21L)).thenReturn(Map.of("groups", List.of(
                errorGroup("ERROR", "xsltFilter", "blocking", "Undefined variable", false))));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 60}");

        assertThat(result.get("gate")).isEqualTo("fail");
        assertThat(result.get("problems")).isEqualTo(List.of("Processing of stream(s) [5] wrote ERRORs that must be "
                                                             + "fixed (xsltFilter, 1 in all): Undefined variable. "
                                                             + "summarise_streams (kind=errors) 5"));
    }

    @Test
    void anEndedTaskWithNoEventsFailsAtOnceRatherThanWaiting() {
        inBuildSteppedClean();
        endedTask();
        children.put(5L, List.of(output(7, "Error", 9)));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 60}");

        assertThat(pauses.get()).isZero();
        assertThat(result.get("finished")).isEqualTo(true);
        assertThat(result.get("gate")).isEqualTo("fail");
        assertThat(result).doesNotContainKey("output");
        assertThat(result.get("problems")).isEqualTo(List.of("Stream 5 produced no Events stream, and its task has "
                                                             + "ended, so none is coming: summarise_streams "
                                                             + "(kind=errors) 5 (a failed task, a fatal error, or "
                                                             + "every record filtered out)"));
    }

    @Test
    void withEveryTaskEndedAndNoneForTheStreamWaitingAgainIsNotSuggested() {
        inBuildSteppedClean();
        endedTask();
        selectable(6);

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], "
                                                + "\"timeout_seconds\": 5}");

        assertThat(result.get("finished")).isEqualTo(false);
        assertThat(String.valueOf(result.get("hint"))).startsWith("Every task of the pipeline's filters has ended, "
                                                                  + "but none for stream(s) [6]: waiting again "
                                                                  + "won't change that. explain_processing");
    }

    @Test
    void waitFailsWhileTheCurrentCodeHasNotSteppedClean() {
        // Seen: a filter made after a clean step went on processing once the XSLT was replaced by one that never
        // stepped clean (Unknown nobody agreed to), and the agent documented and indexed its output.
        world.inBuild(BUILD, PipelineDoc.TYPE, P1.getName(), P1.getUuid());
        filters = List.of(filter(9, true));
        filterTasks = List.of(task(TaskStatus.COMPLETE, null));
        children.put(5L, List.of(output(30, "Events", 9)));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 5, \"filter_id\": 9}");

        assertThat(result.get("gate")).isEqualTo("fail");
        assertThat(((Map<?, ?>) ((List<?>) result.get("streams")).getFirst()).get("events")).isEqualTo(List.of(30));
        assertThat(result.get("problems")).isEqualTo(List.of("The pipeline's current code has not stepped clean: "
                                                             + "its output may not be what was checked. step_sample "
                                                             + "over the sample streams until the verdict is clean, "
                                                             + "then reprocess_streams"));
    }

    @Test
    void aPromotedPipelineKeepsNoRecordOfItsStepsAndIsNotGated() {
        // Seen in e2e: production v1 failed the gate on new data.
        world.add(PipelineDoc.TYPE, P1.getName(), world.folder("System/Feeds").uuid, P1.getUuid(),
                WriteGuard.GENERATED);
        filters = List.of(filter(9, true));
        filterTasks = List.of(task(TaskStatus.COMPLETE, null));
        children.put(5L, List.of(output(30, "Events", 9)));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 5, \"filter_id\": 9}");

        assertThat(result.get("gate")).isEqualTo("pass");
        assertThat(result.get("problems")).isEqualTo(List.of());
    }

    @Test
    void withNoProcessorFilterThereIsNothingToWaitFor() {
        // Seen in VS Code: create_processor_filter was refused, and the agent waited out 200 seconds of "tasks still
        // running" for a pipeline with nothing set to process.
        inBuildSteppedClean();

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5], "
                                                + "\"timeout_seconds\": 60, \"expect_events\": false}");

        assertThat(pauses.get()).isZero();
        Mockito.verify(streamReader, Mockito.never()).children(anyLong(), anyInt());
        assertThat(result.get("gate")).isEqualTo("fail");
        assertThat(String.valueOf(((List<?>) result.get("problems")).getFirst())).contains("no processor filter");
        assertThat(String.valueOf(result.get("hint"))).startsWith("create_processor_filter first")
                .contains("don't wait");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void waitingEndsAtOnceWhenNoFilterWillProcessTheStream(final boolean tooEarly) {
        // Seen (Gemma, VS Code): three timeouts of "tasks still running" for a filter whose tracker matched nothing.
        waitingOn(tooEarly
                ? feedFilter(true, "acme", FEED_MADE + 3_600_000)
                : feedFilter(true, "OTHER", null));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], "
                                                + "\"timeout_seconds\": 60}");

        final String reason = tooEarly
                ? "filter 775 selects only streams created after 2026-10-09T22:06:40.000Z"
                : "filter 775 selects Feed EQUALS OTHER, Type EQUALS Raw Events";
        assertThat(pauses.get()).isZero();
        assertThat(result.get("gate")).isEqualTo("fail");
        assertThat(result.get("problems")).isEqualTo(List.of("No processor filter of this pipeline will process "
                                                             + "stream 6 (ACME, Raw Events, created "
                                                             + "2026-10-09T21:07:40.000Z): " + reason));
        assertThat(String.valueOf(result.get("hint"))).startsWith("Nothing will process these streams");
    }

    @Test
    void waitingOnADisabledFilterAsksForTheUserToEnableIt() {
        // Filters are created disabled: nothing runs until the user enables one, so there is nothing to wait out.
        waitingOn(idFilter(false, true));

        final ToolResult toolResult = ShownFirst.execute(tool(), BuildToolCalls.call(WaitForProcessingTool.NAME,
                "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], \"timeout_seconds\": 60}"), context());
        final Map<String, Object> result = BuildToolCalls.json(toolResult.text());

        assertThat(pauses.get()).isZero();
        assertThat(result.get("gate")).isEqualTo("waiting");
        assertThat(result.get("waiting_for")).isEqualTo("the user to enable filter(s) [775]");
        assertThat(String.valueOf(result.get("pipeline_link"))).contains("docUuid=p1");
        assertThat(String.valueOf(result.get("hint"))).contains("Processors tab");
        // As a button too (asked for by the user: Stroom shows user_actions on the tool call's card).
        final List<?> actions = (List<?>) result.get("user_actions");
        assertThat(actions).hasSize(1);
        final Map<?, ?> action = (Map<?, ?>) actions.getFirst();
        assertThat(action.get("action")).isEqualTo("enable_processor_filter");
        assertThat(action.get("filter_id")).isEqualTo(775);
        assertThat(action.get("doc")).isEqualTo(Map.of("type", "Pipeline", "uuid", "p1", "name", "Acme-Events"));
        assertThat(String.valueOf(action.get("link"))).contains("docUuid=p1");
        assertThat(toolResult.userActions()).hasSize(1);
        assertThat(toolResult.userActions().getFirst().action()).isEqualTo("enable_processor_filter");
        assertThat(toolResult.userActions().getFirst().arguments().get("filter_id")).isEqualTo(775);
    }

    @Test
    void waitingOnADisabledProcessorAsksForTheUserToEnableIt() {
        // A disabled processor runs none of its filters, enabled or not (seen on the local stack: the filter
        // enabled, the processor Stroom made with it still disabled, and nothing processed).
        waitingOn(idFilter(true, false));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], "
                                                + "\"timeout_seconds\": 60}");

        assertThat(result.get("gate")).isEqualTo("waiting");
        assertThat(String.valueOf(result.get("waiting_for")))
                .startsWith("the user to enable the processor of filter(s) [775]");
        // No button enables a processor: the pipeline is opened for the user to.
        assertThat(((List<?>) result.get("user_actions")).stream()
                .map(a -> String.valueOf(((Map<?, ?>) a).get("action")))
                .toList()).containsExactly("open_document");
    }

    @Test
    void waitingGoesOnWhileAFilterSelectsTheStream() {
        // Feed names match whatever their case, as in Stroom.
        inBuildSteppedClean();
        waitingOn(feedFilter(true, "acme", FEED_MADE));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], "
                                                + "\"timeout_seconds\": 5}");

        assertThat(pauses.get()).isPositive();
        // Nothing processed by the timeout: the reason is more use than another wait (asked for by the user).
        assertThat(String.valueOf(result.get("hint"))).startsWith("Nothing was processed for these streams by the "
                                                                  + "timeout. Rather than waiting again, "
                                                                  + "explain_processing with this pipeline_uuid");
    }

    @Test
    void waitingStopsBeforeTheSessionsTimeLimitRunsOut() {
        // Seen with Stroom's internal identity provider: a wait of three minutes failed part way as the caller's
        // token ran out. It stops in time and says to call again.
        inBuildSteppedClean();
        waitingOn(feedFilter(true, "acme", FEED_MADE));
        final long started = clock.get();

        final Map<String, Object> result = BuildToolCalls.json(ShownFirst.execute(tool(), BuildToolCalls.call(
                        WaitForProcessingTool.NAME, "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], "
                                                    + "\"timeout_seconds\": 900}"),
                contextBuilder().limits(SessionLimits.of(queryTimeLimit(Duration.ofMinutes(10)))).build()).text());

        assertThat(clock.get() - started).isBetween(Duration.ofSeconds(589).toMillis(),
                Duration.ofSeconds(600).toMillis());
        assertThat(String.valueOf(result.get("hint"))).startsWith("Stopped waiting, with tasks still running, "
                                                                  + "before this session's time limit for a call "
                                                                  + "(600 s) ran out. Call again");
    }

    @Test
    void aCallMayWaitFiveMinutesWhateverShorterLimitTheSessionSets() {
        // Seen: with a two-minute limit for a call, the agent called again and again while a feed's streams were
        // processed.
        inBuildSteppedClean();
        waitingOn(feedFilter(true, "acme", FEED_MADE));
        final long started = clock.get();

        final Map<String, Object> result = BuildToolCalls.json(ShownFirst.execute(tool(), BuildToolCalls.call(
                        WaitForProcessingTool.NAME, "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], "
                                                    + "\"timeout_seconds\": 900}"),
                contextBuilder().limits(SessionLimits.of(queryTimeLimit(Duration.ofMinutes(2)))).build()).text());

        assertThat(clock.get() - started).isBetween(Duration.ofSeconds(289).toMillis(),
                Duration.ofSeconds(300).toMillis());
        assertThat(String.valueOf(result.get("hint"))).startsWith("Stopped waiting, with tasks still running, "
                                                                  + "before this session's time limit for a call "
                                                                  + "(300 s) ran out. Call again");
        assertThat(tool().callTimeLimit(Duration.ofMinutes(2))).isEqualTo(Duration.ofMinutes(5));
        assertThat(tool().callTimeLimit(Duration.ofMinutes(10))).isEqualTo(Duration.ofMinutes(10));
        // None stays none.
        assertThat(tool().callTimeLimit(Duration.ZERO)).isEqualTo(Duration.ZERO);
    }

    @Test
    void aWaitThatStopsBeforeEveryStreamIsDoneGivesCountsOnly() {
        // Seen: a feed's streams, each with its outputs and warnings, listed again on every call while they were
        // processed.
        inBuildSteppedClean();
        filters = List.of(filter(9, true));
        filterTasks = List.of(task(TaskStatus.COMPLETE, 5L), task(TaskStatus.PROCESSING, 6L));
        streamTasks = read -> List.of(task(TaskStatus.COMPLETE, 5L), task(TaskStatus.PROCESSING, 6L));
        selectable(5);
        selectable(6);
        children.put(5L, List.of(output(20, "Events", 9), output(21, "Error", 9)));

        final Map<String, Object> result = call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5, 6], "
                                                + "\"timeout_seconds\": 5}");

        assertThat(result.get("finished")).isEqualTo(false);
        assertThat(result.get("gate")).isEqualTo("fail");
        assertThat(result.get("counts")).isEqualTo(Map.of("streams", 2, "done", 1, "pending", 1, "with_output", 1,
                "error_streams", 1));
        assertThat(result.get("pending")).isEqualTo(List.of(6));
        assertThat(result).doesNotContainKeys("streams", "look_into", "look_into_hint");
        assertThat(result.get("problems")).isEqualTo(List.of());
        assertThat(String.valueOf(result.get("hint"))).endsWith(WaitForProcessingTool.UNTIL_DONE);
        Mockito.verifyNoInteractions(streamSummaries);
    }

    @Test
    void waitingSaysWhereProcessingIsNowAndThen() {
        // Seen: three minutes with nothing shown until the timeout.
        inBuildSteppedClean();
        waitingOn(feedFilter(true, "acme", FEED_MADE));

        call("{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], \"timeout_seconds\": 5}");

        assertThat(said).hasSize(1);
        assertThat(said.getFirst()).startsWith("Waiting for processing: 0 of 1 streams processed, 0 with output; "
                                               + "tasks: ");
    }

    @Test
    void aWaitTheClientGaveUpOnStopsAtOnce() {
        // StroomMcpServer interrupts the thread of a call its client cancels.
        inBuildSteppedClean();
        waitingOn(feedFilter(true, "acme", FEED_MADE));
        pause = duration -> {
            pauses.incrementAndGet();
            throw new InterruptedException();
        };

        final ToolResult result = ShownFirst.execute(tool(), BuildToolCalls.call(WaitForProcessingTool.NAME,
                "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], \"timeout_seconds\": 900}"), context());

        // Cleared, as the thread is the test's.
        assertThat(Thread.interrupted()).isTrue();
        assertThat(pauses.get()).isEqualTo(1);
        assertThat(result.isError()).isTrue();
        assertThat(result.text()).startsWith("Stopped waiting: the call was cancelled.");
    }

    @Test
    void aStoppedRunStopsTheWait() {
        inBuildSteppedClean();
        waitingOn(feedFilter(true, "acme", FEED_MADE));
        final ToolRunContext run = Mockito.mock(ToolRunContext.class);
        Mockito.when(run.getCancelled()).thenReturn(() -> true);

        final ToolResult result = ShownFirst.execute(tool(), BuildToolCalls.call(WaitForProcessingTool.NAME,
                        "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [6], \"timeout_seconds\": 900}"),
                contextBuilder().runContext(run).build());

        assertThat(pauses.get()).isZero();
        assertThat(result.text()).startsWith("Stopped waiting: the call was cancelled.");
    }

    @Test
    void callsWithoutAPipelineOrStreamsAreRefused() {
        assertThat(ShownFirst.execute(tool(), BuildToolCalls.call(WaitForProcessingTool.NAME, "{\"stream_ids\": [5]}"),
                context()).text()).startsWith("Give pipeline_uuid");
        assertThat(ShownFirst.execute(tool(), BuildToolCalls.call(WaitForProcessingTool.NAME,
                "{\"pipeline_uuid\": \"p1\"}"),
                context()).text()).startsWith("Give stream_ids");
        assertThat(ShownFirst.execute(tool(), BuildToolCalls.call(WaitForProcessingTool.NAME,
                "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [\"x\"]}"), context()).text())
                .isEqualTo("stream_ids are stream ids (whole numbers): 'x' is not one");
    }

    @Test
    void filtersStroomWontListAreRefusedSayingWhy() {
        Mockito.when(processorFilterAccess.filtersOf(any())).thenReturn(new ProcessorFilterAccess.Filters(List.of(),
                "You need the Manage Processors permission to list them"));

        final ToolResult result = ShownFirst.execute(tool(), BuildToolCalls.call(WaitForProcessingTool.NAME,
                "{\"pipeline_uuid\": \"p1\", \"stream_ids\": [5]}"), context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).isEqualTo("Stroom refused to list this pipeline's processor filters: You need the "
                                            + "Manage Processors permission to list them.");
    }

    // A client that shows forms, its user agreeing to each; the forms' messages kept in `asked`, the details shown
    // first in `shownFirst`.
    private ToolCallContext agreeing(final List<String> asked) {
        return contextBuilder().userQuestions(new UserQuestions() {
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
                asked.add(intro);
                return new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true));
            }
        }).build();
    }

    private static AiWorkspaceConfig queryTimeLimit(final Duration limit) {
        final AiWorkspaceConfig limits = Mockito.mock(AiWorkspaceConfig.class);
        Mockito.when(limits.getQueryTimeLimit()).thenReturn(StroomDuration.ofMillis(limit.toMillis()));
        return limits;
    }

    private Map<String, Object> call(final String arguments) {
        return BuildToolCalls.json(ShownFirst.execute(tool(), BuildToolCalls.call(WaitForProcessingTool.NAME,
                arguments),
                context()).text());
    }

    private WaitForProcessingTool tool() {
        final PipelineFeeds pipelineFeeds = new PipelineFeeds(processorFilterAccess, world.documentAccess,
                streamReader);
        final ProcessingStatusTool status = new ProcessingStatusTool(processorFilterAccess, world.documentAccess,
                feedAccess, () -> taskService, pipelineFeeds);
        final Consent consent = new Consent(() -> Mockito.mock(AiAuditLog.class));
        final BuildPlan plan = new BuildPlan(new FakeBuildFacts(), world.guard(), consent, new BuildMemory());
        final StreamProcessing streamProcessing = new StreamProcessing(streamReader, feedAccess, () -> taskService);
        return new WaitForProcessingTool(world.documentAccess, processorFilterAccess, status, streamProcessing,
                new PipelineOutputs(world.pipelineShapes), world.guard(), world.records(), plan,
                streamSummaries, consent, clock::get, duration -> pause.pause(duration));
    }

    private ToolCallContext context() {
        return contextBuilder().build();
    }

    private ToolCallContext.Builder contextBuilder() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .progress(said::add);
    }

    // p1, in a build, with a clean step of its current code recorded.
    private void inBuildSteppedClean() {
        world.inBuild(BUILD, PipelineDoc.TYPE, P1.getName(), P1.getUuid());
        assertThat(world.records().recordPassed(P1, BuildRecords.STEPPED, null, null)).contains("recorded");
    }

    // p1's elements, as ids and types in pairs.
    private void elements(final String... ids) {
        PipelineLayers.given(world.pipelineService, P1.getUuid(), PipelineLayers.of(PipelineLayers.layer(
                P1.getUuid()).chain(ids)));
    }

    // Filter 9's task for stream 5 complete.
    private void endedTask() {
        filters = List.of(filter(9, true));
        filterTasks = List.of(task(TaskStatus.COMPLETE, 5L));
        streamTasks = read -> List.of(task(TaskStatus.COMPLETE, 5L));
        selectable(5);
    }

    // Stream 6 of feed ACME, made a minute after the feed, with no output yet; p1 has the one filter given.
    private void waitingOn(final ProcessorFilter filter) {
        if (!world.nodes.containsKey(P1.getUuid())) {
            world.add(PipelineDoc.TYPE, P1.getName(), world.folder("System/Feeds").uuid, P1.getUuid());
        }
        filters = List.of(filter);
        metas.put(6L, Meta.builder().id(6).feedName("ACME").typeName("Raw Events").createMs(FEED_MADE + 60_000)
                .build());
    }

    // A stream any filter selects.
    private void selectable(final long id) {
        metas.put(id, Meta.builder().id(id).feedName("ACME").typeName("Raw Events").createMs(FEED_MADE).build());
    }

    private static ProcessorFilter filter(final int id, final boolean enabled) {
        return ProcessorFilter.builder().id(id).pipelineUuid("p1").enabled(enabled).build();
    }

    private static ProcessorFilter feedFilter(final boolean enabled, final String feed, final Long min) {
        return TestPipelineFeeds.filter(775, enabled,
                        TestPipelineFeeds.term("Feed", Condition.EQUALS, feed, null),
                        TestPipelineFeeds.term("Type", Condition.EQUALS, "Raw Events", null))
                .copy()
                .pipelineUuid("p1")
                .processor(Processor.builder().id(70).enabled(true).build())
                .minMetaCreateTimeMs(min)
                .build();
    }

    private static ProcessorFilter idFilter(final boolean enabled, final boolean processorEnabled) {
        return TestPipelineFeeds.filter(775, enabled, TestPipelineFeeds.term("Id", Condition.EQUALS, "6", null))
                .copy()
                .pipelineUuid("p1")
                .processor(Processor.builder().id(70).enabled(processorEnabled).build())
                .build();
    }

    private static Meta output(final long id, final String type, final int filterId) {
        return Meta.builder().id(id).pipelineUuid("p1").typeName(type).processorFilterId(filterId)
                .status(Status.UNLOCKED).build();
    }

    private static Meta locked(final Meta meta) {
        return meta.copy().status(Status.LOCKED).build();
    }

    // A group of error markers, as the error triage gives it.
    private static Map<String, Object> errorGroup(final String severity,
                                                  final String element,
                                                  final String classification,
                                                  final String message,
                                                  final boolean accepted) {
        final Map<String, Object> group = new LinkedHashMap<>();
        group.put("class", classification);
        group.put("severity", severity);
        group.put("element", element);
        group.put("count", 1);
        group.put("examples", List.of(Map.of("message", message, "location", "1:1")));
        if (accepted) {
            group.put("accepted", true);
        }
        return group;
    }

    private static ProcessorTask task(final TaskStatus status, final Long metaId) {
        return ProcessorTask.builder().id(1).status(status).metaId(metaId).feedName("ACME").build();
    }
}
