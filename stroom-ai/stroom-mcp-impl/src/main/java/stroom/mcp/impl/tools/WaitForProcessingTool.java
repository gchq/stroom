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

import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.time.StroomDuration;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/// `wait_for_processing` - waits until each input stream's processor task has ended (complete or failed), then reports
/// per input stream the output (Events, or Reference) and Error streams it produced: the gate before the next stage.
///
/// It stops waiting at once when nothing will process the streams (no filter, none selecting them, or only disabled
/// ones, for the user to enable), and before the call's time limit runs out (the session's for a long call, but at
/// least [#CALL_TIME_LIMIT]), saying to call again; until every stream is done it gives only counts and the pending
/// stream ids. It says where processing is now and then while it waits, and stops when its thread is
/// interrupted (the client gave up on the call) or the chat's run is stopped.
///
/// An input stream is only done once none of its outputs is still locked (being written) and no task for it is still to
/// end (otherwise it can say "finished" with a 100,000-event stream still being written, so it can't be read, and its
/// Error stream not yet made). The warnings and errors processing wrote beside the output are given (`look_into`),
/// triaged, for the agent to look into and fix or tell the user of (so that, say, a warning that invalid XML characters
/// were removed doesn't go unread); errors that must be fixed fail the gate.
///
/// Read as the user: the filters and their tasks need the Manage Processors permission and View on the pipeline,
/// and only streams of feeds the user may view are seen.
class WaitForProcessingTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(WaitForProcessingTool.class);

    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String STREAM_IDS_ARG = "stream_ids";
    static final String TIMEOUT_SECONDS_ARG = "timeout_seconds";
    static final String EXPECT_EVENTS_ARG = "expect_events";
    static final String FILTER_ID_ARG = "filter_id";
    static final String OUTPUT_TYPE_ARG = "output_type";
    static final String ACCEPT_WARNINGS_ARG = "accept_warnings";

    /// How long one call may take over MCP at least, whatever shorter limit the session sets: long enough to wait out
    /// most processing in one call (a two-minute limit would have the agent call again and again while a feed's streams
    /// were processed).
    static final Duration CALL_TIME_LIMIT = Duration.ofMinutes(5);
    /// What is kept of the call's time limit for its last reads, after the wait.
    static final Duration MARGIN = Duration.ofSeconds(10);
    static final int DEFAULT_TIMEOUT_SECONDS = (int) CALL_TIME_LIMIT.minus(MARGIN).toSeconds();
    static final int MIN_TIMEOUT_SECONDS = 5;
    static final int MAX_TIMEOUT_SECONDS = 900;
    /// What to do with the warnings and errors processing wrote beside the output.
    static final String LOOK_INTO_HINT = "Processing wrote these warnings or errors beside the output: look into "
                                         + "each (summarise_streams kind=errors gives them in full), then fix its "
                                         + "cause, or tell the user what it is and why it stays. Never pass over "
                                         + "one. One the user says is expected: accept_warnings, which they "
                                         + "confirm.";
    /// What a wait that stops before every stream is done leaves out.
    static final String UNTIL_DONE = "Each stream's outputs, and the warnings and errors to look into, are given "
                                     + "once every stream is done.";
    /// The time between looks at processing.
    static final Duration POLL_INTERVAL = Duration.ofSeconds(3);

    private final DocumentAccess documentAccess;
    private final ProcessorFilterAccess processorFilterAccess;
    private final ProcessingStatusTool processingStatus;
    private final StreamProcessing streamProcessing;
    private final PipelineOutputs pipelineOutputs;
    private final WriteGuard guard;
    private final BuildRecords buildRecords;
    private final BuildPlan plan;
    private final StreamSummaries streamSummaries;
    private final Consent consent;
    private final LongSupplier clockMs;
    private final Pause pause;
    // Notes the code that made the output; none in tests that make the tool themselves.
    private Provider<EventsFreshness> freshnessProvider;

    @Inject
    WaitForProcessingTool(final DocumentAccess documentAccess,
                          final ProcessorFilterAccess processorFilterAccess,
                          final ProcessingStatusTool processingStatus,
                          final StreamProcessing streamProcessing,
                          final PipelineOutputs pipelineOutputs,
                          final WriteGuard guard,
                          final BuildRecords buildRecords,
                          final BuildPlan plan,
                          final StreamSummaries streamSummaries,
                          final Consent consent) {
        this(documentAccess, processorFilterAccess, processingStatus, streamProcessing, pipelineOutputs, guard,
                buildRecords, plan, streamSummaries, consent, System::currentTimeMillis,
                duration -> Thread.sleep(duration.toMillis()));
    }

    /// As the injected constructor, with the clock and the pause between looks given, for tests.
    WaitForProcessingTool(final DocumentAccess documentAccess,
                          final ProcessorFilterAccess processorFilterAccess,
                          final ProcessingStatusTool processingStatus,
                          final StreamProcessing streamProcessing,
                          final PipelineOutputs pipelineOutputs,
                          final WriteGuard guard,
                          final BuildRecords buildRecords,
                          final BuildPlan plan,
                          final StreamSummaries streamSummaries,
                          final Consent consent,
                          final LongSupplier clockMs,
                          final Pause pause) {
        super(ToolName.WAIT_FOR_PROCESSING);
        this.documentAccess = documentAccess;
        this.processorFilterAccess = processorFilterAccess;
        this.processingStatus = processingStatus;
        this.streamProcessing = streamProcessing;
        this.pipelineOutputs = pipelineOutputs;
        this.guard = guard;
        this.buildRecords = buildRecords;
        this.plan = plan;
        this.streamSummaries = streamSummaries;
        this.consent = consent;
        this.clockMs = clockMs;
        this.pause = pause;
    }

    /// How the code that made the output is noted (set by injection; none in tests that make the tool
    /// themselves).
    ///
    /// @param freshnessProvider Notes the code that made a pipeline's output.
    @Inject
    void setFreshness(final Provider<EventsFreshness> freshnessProvider) {
        this.freshnessProvider = freshnessProvider;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.WAIT_FOR_PROCESSING.id())
                             + "Wait until each input stream's processor task has ended (complete or failed), then "
                             + "report per input stream the output (Events, or Reference) and Error streams it "
                             + "produced. The gate before the next stage: exactly one output stream per input "
                             + "stream, or none for a pipeline that writes none (indexing). A missing or duplicate "
                             + "one is flagged with the likely cause. Until every stream is done: counts and the "
                             + "pending ids only.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(PIPELINE_UUID_ARG, "The pipeline that is processing.")
                        .addProperty(STREAM_IDS_ARG, nonEmptyStreamIdsSchema("Input streams to wait for."))
                        .addIntegerProperty(TIMEOUT_SECONDS_ARG, "The longest to wait, in seconds ("
                                                                 + MIN_TIMEOUT_SECONDS + " to " + MAX_TIMEOUT_SECONDS
                                                                 + "; default " + DEFAULT_TIMEOUT_SECONDS + ").")
                        .addBooleanProperty(EXPECT_EVENTS_ARG, "Whether each input gives an output stream. Left "
                                                               + "out: from the pipeline: a translation pipeline's "
                                                               + "StreamAppender writes one per input; an indexing "
                                                               + "pipeline, or one with no StreamAppender (sending "
                                                               + "to Kafka, say), writes only an Error stream when "
                                                               + "something went wrong.")
                        .addIntegerProperty(FILTER_ID_ARG, "Only count outputs from this processor filter, e.g. the "
                                                           + "one reprocess_streams made.")
                        .addStringProperty(OUTPUT_TYPE_ARG, "The stream type expected per input (Events, Reference, "
                                                            + "Records, ...). Left out: what the pipeline writes, "
                                                            + "from its stream appender.")
                        .addProperty(ACCEPT_WARNINGS_ARG, ArraySchema.builder()
                                .description("Only what the user said: look_into warnings or errors they say are "
                                             + "expected, each with their reason. They confirm in a form; later "
                                             + "reports leave them out, counted.")
                                .items(WriteDocumentationTool.acceptedError())
                                .build())
                        .required(PIPELINE_UUID_ARG, STREAM_IDS_ARG)
                        .build())
                .build();
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.PROCESSING;
    }

    @Override
    public boolean isReadOnly() {
        // Accepting warnings records the user's word in the build.
        return false;
    }

    @Override
    public boolean isReadOnly(final ToolCall call) {
        return argsMap(call).get(ACCEPT_WARNINGS_ARG) == null;
    }

    @Override
    public boolean hasReadOnlyCalls() {
        return true;
    }

    @Override
    public boolean isDestructive() {
        // It only adds accepted warnings to the build's record.
        return false;
    }

    @Override
    public boolean confirmsItself() {
        // The user confirms the warnings accepted in a form (Consent).
        return true;
    }

    @Override
    public boolean usesRunSlot() {
        // It waits for minutes at a time.
        return true;
    }

    /// @param sessionLimit The session's limit for a call.
    /// @return The longer of the session's limit and [#CALL_TIME_LIMIT], or the session's when it sets none (zero).
    @Override
    public Duration callTimeLimit(final Duration sessionLimit) {
        if (sessionLimit == null || !sessionLimit.isPositive()) {
            return sessionLimit;
        }
        return sessionLimit.compareTo(CALL_TIME_LIMIT) >= 0
                ? sessionLimit
                : CALL_TIME_LIMIT;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .requires(AppPermission.MANAGE_PROCESSORS_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW)
                .note("Streams are read only where the user may view their feeds.")
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        final String pipelineUuid = stringArg(call, PIPELINE_UUID_ARG);
        if (pipelineUuid == null) {
            return JsonResults.refused("Give pipeline_uuid: the pipeline that is processing.");
        }
        try {
            final List<Long> streamIds = StartOnboardingTool.streamIds(call, STREAM_IDS_ARG);
            if (streamIds.isEmpty()) {
                return JsonResults.refused("Give stream_ids: the input streams to wait for.");
            }
            final Integer timeout = intArg(call, TIMEOUT_SECONDS_ARG);
            final Request request = new Request(pipelineUuid, streamIds,
                    Math.clamp(Objects.requireNonNullElse(timeout, DEFAULT_TIMEOUT_SECONDS), MIN_TIMEOUT_SECONDS,
                            MAX_TIMEOUT_SECONDS),
                    booleanArg(call, EXPECT_EVENTS_ARG), intArg(call, FILTER_ID_ARG),
                    stringArg(call, OUTPUT_TYPE_ARG));
            final int acceptedNow = accept(call, context, pipelineUuid);
            final Map<String, Object> result = waitFor(context, request);
            if (acceptedNow > 0) {
                result.put("accepted_now", acceptedNow + " kind(s), recorded for the build");
            }
            return UserActionEntries.withActions(JsonResults.of(result), result);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final ToolTimeoutException e) {
            // Interrupted: the client gave up on the call, or the run was stopped.
            return JsonResults.refused("Stopped waiting: the call was cancelled. Call wait_for_processing again to "
                                       + "go on waiting.");
        }
    }

    // Records the warnings the user accepts as expected for the pipeline's build, once they confirm them in a form
    // (accepted while the build processes, not only at its documentation). Those recorded already aren't asked again.
    private int accept(final ToolCall call, final ToolCallContext context, final String pipelineUuid) {
        final List<WriteDocumentationTool.Accepted> given = WriteDocumentationTool.acceptedErrors(call,
                ACCEPT_WARNINGS_ARG);
        if (given.isEmpty()) {
            return 0;
        }
        final DocRef pipeline = new DocRef(PipelineDoc.TYPE, pipelineUuid);
        final String build = plan.buildOf(pipeline).orElseThrow(() -> new ToolRefusal("Nothing accepted: "
                + ACCEPT_WARNINGS_ARG + " are recorded for a pipeline in a build, and this one is in none. "
                + "write_documentation accept_errors records them with a pipeline's documentation."));
        final String today = LocalDate.now(ZoneOffset.UTC).toString();
        final List<AcceptedErrors.Entry> recorded = buildRecords.acceptedWarnings(build);
        final List<AcceptedErrors.Entry> entries = new ArrayList<>();
        final List<String> said = new ArrayList<>();
        for (final WriteDocumentationTool.Accepted accepted : given) {
            final AcceptedErrors.Entry entry = WriteDocumentationTool.entryOf(accepted, today);
            if (!AcceptedErrors.recorded(recorded, entry) && !AcceptedErrors.recorded(entries, entry)) {
                entries.add(entry);
                said.add(WriteDocumentationTool.acceptedSaid(accepted));
            }
        }
        if (entries.isEmpty()) {
            return 0;
        }
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("warnings", said);
        consent.require(call, context.formTitled("Accept warnings"),
                Consent.Request.confirmation(ToolName.WAIT_FOR_PROCESSING.id(),
                "Accept " + entries.size() + " kind(s) "
                + "of warning or error as expected for build '" + build + "', so later reports leave them out",
                details));
        buildRecords.rememberAcceptedWarnings(build, entries);
        return entries.size();
    }

    // Waits, then reports.
    private Map<String, Object> waitFor(final ToolCallContext context, final Request request) {
        final DocRef pipeline = documentAccess.findDocRef(request.pipelineUuid())
                .filter(docRef -> PipelineDoc.TYPE.equals(docRef.getType()))
                .orElse(null);
        final DocRef ref = Objects.requireNonNullElseGet(pipeline,
                () -> new DocRef(PipelineDoc.TYPE, request.pipelineUuid(), request.pipelineUuid()));
        final Deadline deadline = deadline(context, request.timeoutSeconds());
        // A pipeline that writes no output stream has none to wait for, whatever was asked (otherwise an Events
        // pipeline that writes only on error, or an indexing pipeline, would wait out timeouts with every task
        // complete).
        final boolean expected = !Boolean.FALSE.equals(request.expectEvents())
                                 && pipelineOutputs.writesOutput(request.pipelineUuid());
        final String outputType = expected && request.outputType() == null
                ? pipelineOutputs.outputStreamType(request.pipelineUuid())
                : request.outputType();
        final CallProgress progress = CallProgress.of(context);
        boolean checked = false;
        Map<String, Object> status;
        Map<Long, List<Meta>> outputs;
        List<Long> pending;
        while (true) {
            final List<ProcessorFilter> filters = filters(pipeline);
            status = processingStatus.status(request.pipelineUuid(), filters);
            if (filters.isEmpty()) {
                // Nothing was set to process: waiting would only run out the timeout, as if tasks were running.
                return plan.nextFor(context, ref, noFilter(request));
            }
            // Tasks first, outputs after: a task ends once its output is written, so an ended task's output is read.
            final StreamProcessing.Tasks tasks = streamProcessing.tasks(request.filterId() != null
                    ? List.of(request.filterId())
                    : filters.stream().map(ProcessorFilter::getId).toList(), request.streamIds());
            outputs = new LinkedHashMap<>();
            for (final Long raw : request.streamIds()) {
                outputs.put(raw, streamProcessing.outputs(raw, request.pipelineUuid(), request.filterId()));
            }
            if (!checked) {
                checked = true;
                final List<Meta> noOutput = streamProcessing.metas(outputs.entrySet().stream()
                        .filter(entry -> entry.getValue().isEmpty())
                        .map(Map.Entry::getKey)
                        .toList());
                final StreamProcessing.Waiting waiting = StreamProcessing.waitingOn(filters, noOutput);
                if (!waiting.what().isEmpty()) {
                    return plan.nextFor(context, ref, waitingForTheUser(context, request, ref, waiting));
                }
                final List<String> unselected = StreamProcessing.unselected(filters, noOutput,
                        UserTimeZones.preference(context));
                if (!unselected.isEmpty()) {
                    return plan.nextFor(context, ref, nothingWillProcess(request, unselected));
                }
            }
            // A stream is done once its own task has ended (a promoted indexing pipeline's earlier tasks can all be
            // complete before its filter makes one for the new stream, which would pass the gate with nothing
            // indexed), or once it has its output, Stroom deleting old tasks; but never while one of its
            // outputs is still being written, or a task for it is still to end.
            final Map<Long, List<Meta>> found = outputs;
            pending = request.streamIds().stream()
                    .filter(raw -> !done(found.get(raw), tasks, raw, expected))
                    .toList();
            if (pending.isEmpty() || clockMs.getAsLong() > deadline.atMs()) {
                break;
            }
            // Where processing is, now and then while waiting (not minutes of silence until the timeout).
            progress.nowAndThen(whereProcessingIs(request, status, outputs, pending, expected, deadline));
            pauseOrStop(context);
        }
        noteMade(request.pipelineUuid(), outputs);
        final Map<String, Object> result = report(request, status, outputs, pending, expected, outputType, ref,
                deadline);
        return plan.nextFor(context, ref, result);
    }

    // The output found was made by the pipeline's code: noted, so a later save that changes no code leaves it
    // current (EventsFreshness#noteMade).
    private void noteMade(final String pipelineUuid, final Map<Long, List<Meta>> outputs) {
        if (freshnessProvider == null) {
            return;
        }
        final long newest = outputs.values().stream()
                .flatMap(List::stream)
                .filter(meta -> !"Error".equals(meta.getTypeName()))
                .mapToLong(Meta::getCreateMs)
                .max()
                .orElse(0L);
        if (newest > 0) {
            try {
                freshnessProvider.get().noteMade(pipelineUuid, newest);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Unable to note the code that made pipeline {}'s output: {}",
                        pipelineUuid, e.getMessage()), e);
            }
        }
    }

    // What the wait found, with the gate: per input stream once every one is done; until then, only how far it got (not
    // a feed's hundreds of streams listed again on every call while they are processed).
    private Map<String, Object> report(final Request request,
                                       final Map<String, Object> status,
                                       final Map<Long, List<Meta>> outputs,
                                       final List<Long> pending,
                                       final boolean expected,
                                       final String outputType,
                                       final DocRef ref,
                                       final Deadline deadline) {
        final boolean finished = pending.isEmpty();
        final List<Map<String, Object>> perStream = new ArrayList<>();
        final List<String> problems = new ArrayList<>();
        final LookInto lookInto = new LookInto(finished
                ? notTheBuilds(ref)
                : Map.of());
        int withOutput = 0;
        int errorStreams = 0;
        for (final Map.Entry<Long, List<Meta>> output : outputs.entrySet()) {
            final long raw = output.getKey();
            final List<Meta> metas = output.getValue();
            final List<Long> events = expected
                    ? metas.stream().filter(meta -> Objects.equals(meta.getTypeName(), outputType))
                            .map(Meta::getId).toList()
                    : List.of();
            final List<Long> errors = metas.stream().filter(meta -> "Error".equals(meta.getTypeName()))
                    .map(Meta::getId).toList();
            withOutput += events.isEmpty()
                    ? 0
                    : 1;
            errorStreams += errors.size();
            if (!finished) {
                // Only what is wrong with a done stream's output; its Error streams are counted, and read once
                // every stream is done.
                if (expected && !pending.contains(raw)) {
                    problems.addAll(problems(raw, events, List.of(), false, outputType));
                }
                continue;
            }
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("input", raw);
            entry.put("events", events);
            entry.put("errors", errors);
            if (expected && !PipelineOutputs.EVENTS.equals(outputType)) {
                entry.put("output_type", outputType);
            }
            perStream.add(entry);
            problems.addAll(problems(raw, events, errors, !expected, outputType));
            if (expected && !events.isEmpty() && !errors.isEmpty()) {
                lookInto(raw, errors, lookInto);
            }
        }
        problems.addAll(lookInto.blocking());
        // Only while the pipeline is in a build, where its code changes: a promoted one keeps no record of its steps.
        if (guard.tags(ref).contains(WriteGuard.MANAGED) && !steppedClean(ref)) {
            // A filter made after a clean step would otherwise keep processing once the XSLT was replaced by one that
            // never stepped clean, and the agent would go on to document and index its output.
            problems.add("The pipeline's current code has not stepped clean: its output may not be what was "
                         + "checked. step_sample over the sample streams until the verdict is clean, then "
                         + ToolName.REPROCESS_STREAMS.id());
        }
        // Every task of every filter ended, and none for these streams: waiting again would only run out another
        // timeout.
        final boolean idle = filtersOf(status).stream().allMatch(filter -> Boolean.TRUE.equals(filter.get("finished")));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("pipeline", request.pipelineUuid());
        result.put("finished", finished);
        if (finished) {
            result.put("streams", perStream);
        } else {
            final Map<String, Object> counts = new LinkedHashMap<>();
            counts.put("streams", outputs.size());
            counts.put("done", outputs.size() - pending.size());
            counts.put("pending", pending.size());
            if (expected) {
                counts.put("with_output", withOutput);
            }
            counts.put("error_streams", errorStreams);
            result.put("counts", counts);
            result.put("pending", pending);
        }
        if (!expected) {
            result.put("output", "none expected: the pipeline writes no output stream (indexing, or no "
                                 + "StreamAppender), so only Error streams are reported");
        }
        result.put("gate", problems.isEmpty() && finished
                ? "pass"
                : "fail");
        result.put("problems", problems);
        if (!lookInto.entries().isEmpty()) {
            result.put("look_into", lookInto.entries());
            result.put("look_into_hint", LOOK_INTO_HINT);
        }
        if (lookInto.acceptedKinds() > 0) {
            result.put("accepted", lookInto.acceptedKinds() + " kind(s) the user accepted, "
                                   + lookInto.acceptedCount() + " in all, left out");
        }
        // Nothing done for any stream asked about: the reason is more use than another wait.
        final boolean nothingDone = !pending.isEmpty() && pending.size() == outputs.size();
        result.put("hint", finished
                ? null
                : hint(idle, nothingDone, pending, deadline) + " " + UNTIL_DONE);
        return result;
    }

    // Whether an input stream is done: its task ended, or its output is there (Stroom deleting old tasks), and none
    // of its outputs is still being written and no task for it is still to end.
    private static boolean done(final List<Meta> outputs,
                                final StreamProcessing.Tasks tasks,
                                final long raw,
                                final boolean expected) {
        if (tasks.open().contains(raw) || outputs.stream().anyMatch(meta -> meta.getStatus() == Status.LOCKED)) {
            return false;
        }
        return tasks.ended().contains(raw) || (expected && !outputs.isEmpty());
    }

    // What processing wrote to the Error streams beside an input's output (warnings, errors), triaged: each group the
    // build hasn't accepted, to look into, merged with the same group of the other inputs (so one lookup miss isn't
    // listed once for each of a feed's streams). Errors that must be fixed are a problem too.
    @SuppressWarnings("unchecked")
    private void lookInto(final long raw, final List<Long> errors, final LookInto lookInto) {
        for (final long errorStream : errors) {
            final Map<String, Object> summary;
            try {
                summary = streamSummaries.summariseErrors(errorStream);
            } catch (final RuntimeException e) {
                lookInto.unread(raw, errorStream, StreamSummaries.reason(e));
                continue;
            }
            for (final Map<?, ?> group : NullSafe.list((List<Map<?, ?>>) summary.get("groups"))) {
                lookInto.add(raw, group);
            }
        }
    }

    // The elements of a pipeline in a build that run code (an XSLT, a text converter) the build didn't write, each
    // said: its warnings come from code that isn't the build's (so a lookup miss from a site's shared decoration XSLT,
    // inherited from the pipeline's template, isn't taken for the translation's). None outside a build.
    private Map<String, String> notTheBuilds(final DocRef pipeline) {
        try {
            final Optional<String> build = plan.buildOf(pipeline);
            if (build.isEmpty()) {
                return Map.of();
            }
            final Map<String, String> said = new LinkedHashMap<>();
            pipelineOutputs.merged(pipeline.getUuid()).translationDocs(pipeline.getUuid()).forEach(code -> {
                if (!build.equals(guard.buildOf(code.doc()))) {
                    said.put(code.element(), "runs " + code.doc().getType() + " '"
                                             + NullSafe.nonBlankStringElse(code.doc().getName(), code.doc().getUuid())
                                             + "', which this build didn't write" + (code.inheritedFromTemplate()
                            ? " (set by template '" + code.setBy() + "')"
                            : ""));
                }
            });
            return said;
        } catch (final RuntimeException e) {
            // A courtesy: a pipeline that can't be read says nothing of its elements.
            return Map.of();
        }
    }

    private static String firstMessage(final Map<?, ?> group) {
        return group.get("examples") instanceof final List<?> examples && !examples.isEmpty()
               && examples.getFirst() instanceof final Map<?, ?> example
                ? String.valueOf(example.get("message"))
                : "";
    }

    // The problems with one input stream's outputs.
    private static List<String> problems(final long raw,
                                         final List<Long> events,
                                         final List<Long> errors,
                                         final boolean errorsOnly,
                                         final String outputType) {
        if (errorsOnly) {
            return errors.isEmpty()
                    ? List.of()
                    : List.of("Stream " + raw + " produced Error stream(s) " + ToolText.repr(errors)
                              + ": summarise_streams (kind=errors) " + raw);
        }
        if (events.isEmpty()) {
            return List.of("Stream " + raw + " produced no " + outputType + " stream, and its task has ended, so "
                           + "none is coming: summarise_streams (kind=errors) " + raw + " (a failed task, a fatal "
                           + "error, or every record filtered out)");
        }
        if (events.size() > 1) {
            return List.of("Stream " + raw + " has " + events.size() + " " + outputType + " streams: it was "
                           + "processed more than once. After reprocess_streams, pass its filter_id so only the new "
                           + "output counts; otherwise ask the user which to keep");
        }
        return List.of();
    }

    private static String hint(final boolean idle,
                               final boolean nothingDone,
                               final List<Long> pending,
                               final Deadline deadline) {
        if (idle) {
            return "Every task of the pipeline's filters has ended, but none for stream(s) "
                   + ToolText.repr(pending) + ": waiting again won't change that. explain_processing with "
                   + "these stream_ids, one at a time, says why (which filter selects each, its tracker and "
                   + "tasks).";
        }
        if (deadline.bySessionLimit() != null) {
            return "Stopped waiting, with tasks still running, before this session's time limit for a call ("
                   + deadline.bySessionLimit().toSeconds() + " s) ran out. Call again: each call has its own "
                   + "time, so there is nothing for the user to do.";
        }
        if (nothingDone) {
            // Hand over to the diagnosis rather than wait again.
            return "Nothing was processed for these streams by the timeout. Rather than waiting again, "
                   + "explain_processing with this pipeline_uuid says what is stopping it (the jobs and nodes, "
                   + "each filter's tracker and profile, where its tasks wait, and the filters ahead of it).";
        }
        return "Tasks were still running at the timeout; call again.";
    }

    private Map<String, Object> noFilter(final Request request) {
        final Map<String, Object> result = notStarted(request, "fail");
        result.put("problems", List.of("This pipeline has no processor filter, so nothing is processing and there "
                                       + "is nothing to wait for."));
        result.put("hint", "create_processor_filter first. If it was refused, do what its message says; don't "
                           + "wait.");
        return result;
    }

    private Map<String, Object> waitingForTheUser(final ToolCallContext context,
                                                  final Request request,
                                                  final DocRef pipeline,
                                                  final StreamProcessing.Waiting waiting) {
        final String disabled = waiting.what();
        final Map<String, Object> result = notStarted(request, "waiting");
        result.put("waiting_for", "the user to enable " + disabled);
        result.put("pipeline_link", context.links().documentTarget(pipeline));
        final List<Map<String, Object>> actions = new ArrayList<>();
        waiting.disabled().forEach(id -> actions.add(UserActionEntries.enableFilter(context.links(), id, pipeline,
                "")));
        if (!waiting.stopped().isEmpty()) {
            actions.add(UserActionEntries.openDocument(context.links(), pipeline, "enable its processor (the row "
                                                                                  + "above its filters) on the "
                                                                                  + "Processors tab"));
        }
        UserActionEntries.withEntries(result, actions);
        // Created disabled: nothing runs until the user enables it, so waiting would only run out the timeout.
        result.put("hint", "Processing hasn't started: " + disabled + " disabled, and enabling is the user's. Ask "
                           + "them to enable it on " + StroomLinksText.pipeline(context.links(), pipeline)
                           + " (its Processors tab) and to tell you when they have; then wait_for_processing "
                           + "again.");
        return result;
    }

    private static Map<String, Object> nothingWillProcess(final Request request, final List<String> problems) {
        final Map<String, Object> result = notStarted(request, "fail");
        result.put("problems", problems);
        result.put("hint", "Nothing will process these streams, so there is nothing to wait for: "
                           + "create_processor_filter with stream_ids= them, then wait.");
        return result;
    }

    private static Map<String, Object> notStarted(final Request request, final String gate) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("pipeline", request.pipelineUuid());
        result.put("finished", false);
        result.put("streams", List.of());
        result.put("gate", gate);
        return result;
    }

    private String whereProcessingIs(final Request request,
                                            final Map<String, Object> status,
                                            final Map<Long, List<Meta>> outputs,
                                            final List<Long> pending,
                                            final boolean expected,
                                            final Deadline deadline) {
        final Map<String, Integer> tasks = new TreeMap<>();
        for (final Map<String, Object> filter : filtersOf(status)) {
            if (filter.get("tasks") instanceof final Map<?, ?> counts) {
                counts.forEach((name, count) -> tasks.merge(String.valueOf(name), ((Number) count).intValue(),
                        Integer::sum));
            }
        }
        final String taskText = tasks.entrySet().stream()
                .map(entry -> entry.getValue() + " " + entry.getKey().toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(", "));
        final long withOutput = outputs.values().stream().filter(metas -> !metas.isEmpty()).count();
        final long left = Math.max(0, (deadline.atMs() - clockMs.getAsLong()) / 1000);
        return "Waiting for processing: " + (request.streamIds().size() - pending.size()) + " of "
               + request.streamIds().size() + " streams processed"
               + (expected
                ? ", " + withOutput + " with output"
                : "")
               + "; tasks: " + (taskText.isEmpty()
                ? "none yet"
                : taskText) + "; " + left + " s left";
    }

    // The pipeline's filters, as the Processors tab lists them.
    private List<ProcessorFilter> filters(final DocRef pipeline) {
        final ProcessorFilterAccess.Filters found = processorFilterAccess.filtersOf(pipeline);
        if (found.refused() != null) {
            throw new ToolRefusal("Stroom refused to list this pipeline's processor filters: " + found.refused()
                                  + ".");
        }
        return found.filters();
    }

    private boolean steppedClean(final DocRef ref) {
        try {
            return buildRecords.steppedClean(ref);
        } catch (final RuntimeException e) {
            // Code that can't be read can't be known to have stepped clean.
            return false;
        }
    }

    // Until when to wait: the timeout asked for, or sooner, before the call's time limit runs out (the session's for
    // a long call, its tool or query time limit, but at least CALL_TIME_LIMIT).
    private Deadline deadline(final ToolCallContext context, final int timeoutSeconds) {
        final long now = clockMs.getAsLong();
        final Duration timeout = Duration.ofSeconds(timeoutSeconds);
        final AiWorkspaceConfig config = context.limits().workspace();
        final Duration tool = NullSafe.get(config, AiWorkspaceConfig::getToolTimeLimit, StroomDuration::getDuration);
        final Duration query = NullSafe.get(config, AiWorkspaceConfig::getQueryTimeLimit,
                StroomDuration::getDuration);
        final Duration session = tool == null || (query != null && query.compareTo(tool) > 0)
                ? query
                : tool;
        final Duration limit = callTimeLimit(session);
        if (limit != null && limit.isPositive() && limit.minus(MARGIN).compareTo(timeout) < 0) {
            final Duration waited = limit.minus(MARGIN).compareTo(Duration.ofSeconds(MIN_TIMEOUT_SECONDS)) < 0
                    ? Duration.ofSeconds(MIN_TIMEOUT_SECONDS)
                    : limit.minus(MARGIN);
            return new Deadline(now + waited.toMillis(), limit);
        }
        return new Deadline(now + timeout.toMillis(), null);
    }

    // Pauses before the next look, stopping if the call has been cancelled.
    private void pauseOrStop(final ToolCallContext context) {
        final boolean stopped = context.runContext()
                .map(ToolRunContext::getCancelled)
                .map(BooleanSupplier::getAsBoolean)
                .orElse(false);
        if (stopped || Thread.currentThread().isInterrupted()) {
            throw new ToolTimeoutException();
        }
        try {
            pause.pause(POLL_INTERVAL);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolTimeoutException();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> filtersOf(final Map<String, Object> status) {
        return status.get("filters") instanceof final List<?> list
                ? (List<Map<String, Object>>) list
                : List.of();
    }

    // The value of a true or false argument, or null if it was absent or neither.
    private static Boolean booleanArg(final ToolCall call, final String name) {
        final Object value = argsMap(call).get(name);
        if (value instanceof final Boolean bool) {
            return bool;
        }
        if (value != null && ("true".equalsIgnoreCase(String.valueOf(value).strip())
                              || "false".equalsIgnoreCase(String.valueOf(value).strip()))) {
            return Boolean.parseBoolean(String.valueOf(value).strip());
        }
        return null;
    }


    // --------------------------------------------------------------------------------


    /// The pause between looks at processing.
    @FunctionalInterface
    interface Pause {

        /// @param duration How long to pause.
        /// @throws InterruptedException if the thread is interrupted while it pauses.
        void pause(Duration duration) throws InterruptedException;
    }

    // The warnings and errors to look into, one entry per element and kind of message across the inputs, with the
    // inputs it was written for and its count in all; and those the user accepted, counted.
    private static final class LookInto {

        private final Map<String, String> notTheBuilds;
        private final Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        private final List<Map<String, Object>> unread = new ArrayList<>();
        private final Map<String, Long> acceptedCounts = new LinkedHashMap<>();

        private LookInto(final Map<String, String> notTheBuilds) {
            this.notTheBuilds = notTheBuilds;
        }

        private void unread(final long raw, final long errorStream, final String reason) {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("input", raw);
            entry.put("error_stream", errorStream);
            entry.put("unread", reason);
            unread.add(entry);
        }

        @SuppressWarnings("unchecked")
        private void add(final long raw, final Map<?, ?> group) {
            final String message = firstMessage(group);
            final String key = group.get("severity") + "\n" + group.get("element") + "\n"
                               + ErrorTriage.normalise(message);
            final long count = group.get("count") instanceof final Number number
                    ? number.longValue()
                    : 0;
            if (Boolean.TRUE.equals(group.get("accepted"))) {
                acceptedCounts.merge(key, count, Long::sum);
                return;
            }
            final Map<String, Object> entry = merged.computeIfAbsent(key, k -> {
                final Map<String, Object> made = new LinkedHashMap<>();
                made.put("severity", group.get("severity"));
                made.put("element", group.get("element"));
                made.put("class", group.get("class"));
                made.put("count", 0L);
                made.put("inputs", new ArrayList<Long>());
                made.put("message", message);
                final String code = notTheBuilds.get(String.valueOf(group.get("element")));
                if (code != null) {
                    made.put("element_code", code);
                }
                return made;
            });
            entry.put("count", (Long) entry.get("count") + count);
            final List<Long> inputs = (List<Long>) entry.get("inputs");
            if (!inputs.contains(raw)) {
                inputs.add(raw);
            }
        }

        private List<Map<String, Object>> entries() {
            final List<Map<String, Object>> entries = new ArrayList<>(merged.values());
            entries.addAll(unread);
            return entries;
        }

        // The errors that must be fixed, one problem per kind.
        @SuppressWarnings("unchecked")
        private List<String> blocking() {
            return merged.values().stream()
                    .filter(entry -> ErrorTriage.BLOCKING.equals(entry.get("class")))
                    .map(entry -> {
                        final List<Long> inputs = (List<Long>) entry.get("inputs");
                        return "Processing of stream(s) " + ToolText.repr(inputs) + " wrote " + entry.get("severity")
                               + "s that must be fixed (" + entry.get("element") + ", " + entry.get("count")
                               + " in all): " + entry.get("message") + ". summarise_streams (kind=errors) "
                               + inputs.getFirst();
                    })
                    .toList();
        }

        private int acceptedKinds() {
            return acceptedCounts.size();
        }

        private long acceptedCount() {
            return acceptedCounts.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    // What was asked for.
    private record Request(String pipelineUuid,
                           List<Long> streamIds,
                           int timeoutSeconds,
                           Boolean expectEvents,
                           Integer filterId,
                           String outputType) {

    }

    // Until when to wait, and the session's time limit when that is what it comes from.
    private record Deadline(long atMs, Duration bySessionLimit) {

    }
}
