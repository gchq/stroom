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

import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolSchema.StringSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.streams.SteppingWalks;
import stroom.ai.impl.tools.streams.SteppingWalks.Walk;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

/// `step_sample` - steps every record of the sample streams to completion and returns one verdict for the whole sample:
/// error groups triaged (blocking / review / benign) with the records they affect, plus per-record status. The
/// correctness check before processing. A clean verdict is recorded in the build's record for the code stepped, for
/// promotion.
///
/// Stepped as the user, who needs the Stepping permission, one stepping session per stream on this node, each ended
/// when its stream is done. It takes a run slot over `/mcp`, says where it is now and then, stops at once when its
/// thread is interrupted (the client gave up on the call, or the run was stopped), and stops before the session's
/// time limit for a long call, with a verdict of the records stepped so far that is not recorded.
///
/// With the build's event type catalogue, it steps on past each stream's head until every catalogued event type has
/// been stepped at least once, within the limit for one call, and says which were and weren't ([SteppedEventTypes]).
class StepSampleTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StepSampleTool.class);
    // first_record_output where every record stepped was passed over: no empty Events shown as its output.
    private static final String NONE_OF_THE_GROUPS = "none: every record stepped was passed over, not of the group's "
                                                     + "source types";

    static final String NAME = "step_sample";
    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String STREAM_IDS_ARG = "stream_ids";
    static final String DRAFT_CODE_ARG = "draft_code";
    static final String MAX_RECORDS_ARG = "max_records";
    static final String RECORDS_PER_STREAM_ARG = "records_per_stream";
    static final String ACCEPT_NOT_STEPPED_ARG = "accept_not_stepped";
    /// Records stepped from the head of each sample stream unless told otherwise.
    static final int PER_STREAM = 50;

    private final PipelineStepping stepping;
    private final int perStream;
    private final int maxSampleRecords;
    // The build's catalogue of event types; none in tests that make the tool themselves.
    private Provider<CatalogueNotes> catalogueNotesProvider;
    // The index plans kept with indexing XSLTs; none in tests that make the tool themselves.
    private Provider<IndexPlans> indexPlansProvider;
    // Reads a pipeline's layout, for the readers its build's sample needs; none in tests that make the tool
    // themselves.
    private Provider<PipelineWrites> writesProvider;

    // Where the survey's example records of each catalogued event type are; none in tests that make the tool
    // themselves.
    private Provider<SteppedSamples> steppedSamplesProvider;

    @Inject
    StepSampleTool(final PipelineStepping stepping) {
        this(stepping, PER_STREAM, PipelineStepping.MAX_SAMPLE_RECORDS);
    }

    /// As the injected constructor, with the records stepped per stream by default and the most stepped in all
    /// given, for tests.
    StepSampleTool(final PipelineStepping stepping, final int perStream, final int maxSampleRecords) {
        this.stepping = stepping;
        this.perStream = perStream;
        this.maxSampleRecords = maxSampleRecords;
    }

    /// Where the build's catalogue of event types is kept (set by injection; none in tests that make the tool
    /// themselves): with one, the sample is stepped until every catalogued event type has been.
    ///
    /// @param catalogueNotes The build's catalogue.
    @Inject
    void setCatalogueNotes(final Provider<CatalogueNotes> catalogueNotes) {
        this.catalogueNotesProvider = catalogueNotes;
    }

    /// Where an indexing pipeline's plan is read (set by injection; none in tests that make the tool themselves):
    /// with one, the planned fields no document stepped held a value for are said.
    ///
    /// @param indexPlans The index plans.
    @Inject
    void setIndexPlans(final Provider<IndexPlans> indexPlans) {
        this.indexPlansProvider = indexPlans;
    }

    /// Where a pipeline's layout is read (set by injection; none in tests that make the tool themselves): with
    /// one, a build's pipeline reading the sample's text without the readers its field separators need is refused
    /// before it is stepped, as create_pipeline and update_pipeline refuse it.
    ///
    /// @param writes Reads pipelines' layouts.
    @Inject
    void setWrites(final Provider<PipelineWrites> writes) {
        this.writesProvider = writes;
    }

    /// Where the survey's example records of each event type of the build's catalogue are read (set by injection;
    /// none in tests that make the tool themselves): an event type a stream's head didn't step is stepped at them.
    ///
    /// @param steppedSamples Reads the build's survey and catalogue ([SteppedSamples#exampleLocations]).
    @Inject
    void setSteppedSamples(final Provider<SteppedSamples> steppedSamples) {
        this.steppedSamplesProvider = steppedSamples;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description(BuildPlan.onboardingLabel(NAME)
                             + "Step every record of the sample streams to completion and return one verdict for "
                             + "the whole sample: error groups triaged (blocking / review / benign) with the records "
                             + "they affect, plus per-record status. This is the correctness check before "
                             + "processing; a blocking group means fix and step again. Large samples are stepped "
                             + "from the head of each stream (records_per_stream); processing covers the rest. "
                             + "With the build's event type catalogue it steps on until each event type is "
                             + "stepped (stepped_by_event_type, not_stepped), at the survey's example records "
                             + "first; an example record that couldn't be stepped makes the verdict partial.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(PIPELINE_UUID_ARG, PipelineStepping.PIPELINE_UUID_DESCRIPTION)
                        .addProperty(STREAM_IDS_ARG, nonEmptyStreamIdsSchema("Sample streams to step through, every "
                                                                       + "record."))
                        .addProperty(DRAFT_CODE_ARG, ObjectSchema.builder()
                                .description(PipelineStepping.DRAFT_CODE_DESCRIPTION)
                                .build())
                        .addIntegerProperty(MAX_RECORDS_ARG, "Stop after this many records: at most "
                                                             + PipelineStepping.MAX_SAMPLE_RECORDS + ", and that "
                                                             + "by default.")
                        .addIntegerProperty(RECORDS_PER_STREAM_ARG, "Step at most this many records from the start "
                                                                    + "of each stream (default " + PER_STREAM
                                                                    + ", unless max_records is given: processing "
                                                                    + "then checks every record).")
                        .addEnumProperty(PipelineStepping.CHILD_TYPE_ARG, PipelineStepping.CHILD_TYPES,
                                PipelineStepping.CHILD_TYPE_DESCRIPTION)
                        .addProperty(ACCEPT_NOT_STEPPED_ARG, ArraySchema.builder()
                                .items(StringSchema.builder().build())
                                .description("Only after telling the user: TypeIds of a partial verdict's "
                                             + "not_stepped event types, so the step is recorded clean without "
                                             + "them.")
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
        // Read-only, although a clean verdict is recorded in the build's record of the pipeline stepped, as
        // check_events records Events that pass. The record is the tools' own bookkeeping, kept only for pipelines in a
        // build (WriteGuard's own), never for anything a person wrote or anything that runs: stepping changes no data,
        // document content or processing, and promotion, which reads the record, asks for its own approval. Taken as a
        // write, every step would need approving over /mcp, and none could be made while the user is away.
        return true;
    }

    @Override
    public boolean usesRunSlot() {
        // It steps up to 500 records, a stepping session per stream.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .requires(AppPermission.STEPPING_PERMISSION)
                .unlockedBy(AppPermission.VIEW_DATA_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW)
                .note("Stepped as the user, only through pipelines they may view, and streams of feeds they may "
                      + "view. View Data lets it tell a JSON array stepped as one record. A clean verdict is "
                      + "recorded in the build record of the pipeline stepped, when it is in a build.")
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        final String pipelineUuid = stringArg(call, PIPELINE_UUID_ARG);
        if (pipelineUuid == null) {
            return JsonResults.refused("Give pipeline_uuid: the pipeline to step.");
        }
        try {
            final List<Long> streamIds = StartOnboardingTool.streamIds(call, STREAM_IDS_ARG);
            if (streamIds.isEmpty()) {
                return JsonResults.refused("Give stream_ids: the sample streams to step through.");
            }
            final Integer maxRecords = atLeastOne(call, MAX_RECORDS_ARG);
            final Integer recordsPerStream = atLeastOne(call, RECORDS_PER_STREAM_ARG);
            final Map<String, String> draftCode = PipelineStepping.draftCode(call, DRAFT_CODE_ARG);
            return JsonResults.of(stepSample(call, context, pipelineUuid, streamIds, draftCode, maxRecords,
                    recordsPerStream));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final ToolTimeoutException e) {
            return JsonResults.refused(PipelineStepping.CANCELLED);
        } catch (final AiChatRunManager.WaitingForUserException e) {
            // A form waits for the user: the call is made again with the answer.
            throw e;
        } catch (final RuntimeException e) {
            return JsonResults.refused(StreamSummaries.reason(e));
        }
    }

    /// The sample stepped: `pipeline`, `records_stepped`, `records_with_errors`, `draft_code_used`, the triage
    /// (`verdict`, `groups_by_class`, `groups`, each group with its `records`), `first_record_output` (the first
    /// record of a group's own source types, not one passed over), and any `hint`,
    /// `stopped_early`, `record` and `next`. A source type group's pipeline's records passed over are no errors:
    /// `records_passed_over`, `passed_over_by_source_type` and `passed_over_note` say them.
    ///
    /// @throws ToolTimeoutException if the call is cancelled.
    Map<String, Object> stepSample(final ToolCall call,
                                   final ToolCallContext context,
                                   final String pipelineUuid,
                                   final List<Long> streamIds,
                                   final Map<String, String> draftCode,
                                   final Integer maxRecords,
                                   final Integer recordsPerStream) {
        return stepping.noteLowTempSpace(new LinkedHashMap<>(sampled(call, context, pipelineUuid, streamIds,
                draftCode, maxRecords, recordsPerStream, false).result()));
    }

    /// As [#stepSample], keeping what each record stepped wrote at the pipeline's output element when asked:
    /// evaluate_pipeline reads the documents an indexing pipeline writes from them.
    ///
    /// @param call             The call, whose id tells its forms apart.
    /// @param context          The call's context.
    /// @param pipelineUuid     The pipeline to step.
    /// @param streamIds        The streams to step through.
    /// @param draftCode        Draft code by element, or null for the saved code.
    /// @param maxRecords       The most records to step, or null for the limit.
    /// @param recordsPerStream The most records to step of each stream, or null for the default.
    /// @param keepOutputs      True to keep each record's output.
    /// @return The verdict, as [#stepSample] gives it, and each record's output (none unless kept). The call's
    /// `child_type` ([PipelineStepping#childType]) steps each part's child stream (its Context) in place of its data.
    /// @throws ToolTimeoutException if the call is cancelled.
    /// @throws ToolRefusal if the call names a child stream that can't be stepped.
    Sampled sampled(final ToolCall call,
                    final ToolCallContext context,
                    final String pipelineUuid,
                    final List<Long> streamIds,
                    final Map<String, String> draftCode,
                    final Integer maxRecords,
                    final Integer recordsPerStream,
                    final boolean keepOutputs) {
        stepping.checkCanStep();
        final String childType = PipelineStepping.childType(call);
        stepping.checkDrafts(call, context, pipelineUuid, draftCode);
        final SteppedPipeline pipeline = stepping.load(pipelineUuid);
        pipeline.refuseMistyped();
        stepping.refuseUnloadedReferences(pipeline);
        // Stepped without the readers its splitter was built for, every record would read as fused fields (seen in
        // a SAP onboarding test, 2026-12-11). stroom_check and sample_check apply the readers themselves (decided
        // 2026-12-02), so only stepping, which runs the pipeline as it is, refuses.
        if (writesProvider != null) {
            writesProvider.get().refuseMissingReaders(stepping.buildOf(pipeline.ref()).orElse(null), pipelineUuid,
                    List.of());
        }
        final int cap = Math.min(maxRecords == null
                ? maxSampleRecords
                : maxRecords, maxSampleRecords);
        // Large sample files (985 records each) were stepped a record per request on a remote Stroom: the head of
        // each stream says whether the translation is right, and processing then reads every record.
        final Integer perStreamLimit = recordsPerStream == null && maxRecords == null
                ? Integer.valueOf(perStream)
                : recordsPerStream;
        // With the build's catalogue, and the head of each stream to step by default, the sample is stepped on
        // until each event type has been (seen in chat 182: of 100 records stepped, 57 were passed over, and nothing
        // said whether any of the build's 7 event types was among the rest).
        final SteppedEventTypes eventTypes = SteppedEventTypes.of(catalogue(pipeline));
        final boolean search = eventTypes != null && recordsPerStream == null && maxRecords == null;
        final Walked walked;
        try {
            final EmptyFields emptyFields = emptyFields(pipelineUuid);
            walked = PipelineStepping.withinTimeLimit(context, () -> walk(context, pipeline, streamIds, draftCode,
                    childType, cap, perStreamLimit, keepOutputs, eventTypes, search, emptyFields));
        } finally {
            stepping.audit(context, streamIds, "Stepped stream(s) through " + pipeline.name() + " with the " + NAME
                                               + " tool");
        }
        return new Sampled(verdict(context, pipeline, streamIds, draftCode, maxRecords, perStreamLimit, cap, walked,
                Set.copyOf(stringListArg(call, ACCEPT_NOT_STEPPED_ARG))), List.copyOf(walked.outputs));
    }

    // What counts the fields of an indexing pipeline's kept plan that its documents fill, or null for a pipeline with
    // no plan (any other pipeline).
    private EmptyFields emptyFields(final String pipelineUuid) {
        if (indexPlansProvider == null) {
            return null;
        }
        try {
            return EmptyFields.of(indexPlansProvider.get().kept(pipelineUuid).orElse(null));
        } catch (final RuntimeException e) {
            // Only the empty fields go untold: never fail the step over it.
            LOGGER.debug(() -> LogUtil.message("Couldn't read the index plan of pipeline {}: {}", pipelineUuid,
                    e.getMessage()));
            return null;
        }
    }

    // The catalogue of event types of the build the pipeline is in, or null when it is in none or the build has none.
    private Catalogue catalogue(final SteppedPipeline pipeline) {
        if (catalogueNotesProvider == null) {
            return null;
        }
        try {
            return stepping.buildOf(pipeline.ref())
                    .flatMap(build -> catalogueNotesProvider.get().catalogue(build))
                    .orElse(null);
        } catch (final RuntimeException e) {
            // Only the event types stepped go untold: never fail the step over it.
            LOGGER.debug(() -> LogUtil.message("Couldn't read the catalogue of pipeline {}'s build: {}",
                    pipeline.ref().getUuid(), e.getMessage()));
            return null;
        }
    }

    // Every stream walked, up to the caps, or until the call's time is up. Each stream's head is its first
    // perStreamLimit records of the group's own (those passed over not counted), stepped past those within an even
    // share of the cap (or perStreamLimit, if more, without a catalogue). With the catalogue's event types to step
    // (search), the streams not yet ended are then stepped on, in turn, an even share of what is left of the cap
    // each, until every event type has been stepped.
    private Walked walk(final ToolCallContext context,
                        final SteppedPipeline pipeline,
                        final List<Long> streamIds,
                        final Map<String, String> draftCode,
                        final String childType,
                        final int cap,
                        final Integer perStreamLimit,
                        final boolean keepOutputs,
                        final SteppedEventTypes eventTypes,
                        final boolean search,
                        final EmptyFields emptyFields) {
        final Walked walked = new Walked(keepOutputs, stepping.unvalidatedOutput(pipeline),
                stepping.finalEvents(pipeline), stepping.passedOver(pipeline), eventTypes, search, emptyFields);
        // Only with the default limits, as the search (seen in TestE2eExistingFeed, 2026-12-12: records_per_stream=2
        // asked for the heads alone).
        walked.examples = eventTypes == null || childType != null || !search
                ? ExampleSteps.none()
                : exampleSteps(pipeline, streamIds);
        final CallProgress progress = CallProgress.of(context);
        final int share = ceilDiv(cap, Math.max(1, streamIds.size()));
        int n = 0;
        for (final long streamId : streamIds) {
            n++;
            final int room = cap - walked.records.size();
            final int limit = perStreamLimit == null
                    ? room
                    : Math.min(perStreamLimit, room);
            if (limit <= 0) {
                // The cap is reached: the streams left are not stepped at all.
                break;
            }
            // Told when each stream starts, and while one is stepped only now and then, never at every record.
            progress.say("Stepping stream " + streamId + " (" + n + " of " + streamIds.size() + ") through "
                         + pipeline.name() + ": up to " + limit + " records");
            final StreamState state = new StreamState();
            walked.states.put(streamId, state);
            // A stream's head is its first perStreamLimit records of the group's own: records a group's pipeline
            // passes over aren't counted (seen in eval case 136: the group's source types in a stream's later parts,
            // and its first 50 records, every one passed over, all that was stepped), stepped past within the
            // stream's share of the cap.
            final int past = search
                    ? share
                    : Math.max(share, perStreamLimit == null
                            ? 0
                            : perStreamLimit);
            final BooleanSupplier more = () -> perStreamLimit == null
                                               || state.judged < perStreamLimit && state.stepped < past;
            stepOn(context, progress, pipeline, streamId, "(" + n + " of " + streamIds.size() + ")", limit, draftCode,
                    childType, cap, walked, state, more, false);
            if (walked.cut) {
                return walked;
            }
        }
        if (walked.wroteEvents > 0 && !walked.examples.isEmpty()) {
            stepExamples(context, progress, pipeline, draftCode, walked);
        }
        if (search && walked.wroteEvents > 0) {
            searchOn(context, progress, pipeline, streamIds, draftCode, childType, cap, walked);
        }
        return walked;
    }

    // The survey's example records of the catalogued event types in the sample streams; none where they can't be
    // read.
    private ExampleSteps exampleSteps(final SteppedPipeline pipeline, final List<Long> streamIds) {
        if (steppedSamplesProvider == null) {
            return ExampleSteps.none();
        }
        try {
            return ExampleSteps.of(steppedSamplesProvider.get().exampleLocations(pipeline), streamIds);
        } catch (final RuntimeException e) {
            // Only the examples go unstepped: never fail the step over it.
            LOGGER.debug(() -> LogUtil.message("Couldn't read the survey's examples of pipeline {}'s build: {}",
                    pipeline.ref().getUuid(), e.getMessage()));
            return ExampleSteps.none();
        }
    }

    // The survey's example records of each catalogued event type the heads didn't step, stepped directly in each
    // stream's session (decided by the user, 2026-12-11), a round at a time, until each is stepped or tried at
    // ExampleSteps.MOST_TRIED records; past the cap for one call (bounded by the catalogue), within the call's time.
    private void stepExamples(final ToolCallContext context,
                              final CallProgress progress,
                              final SteppedPipeline pipeline,
                              final Map<String, String> draftCode,
                              final Walked walked) {
        final String outputElement = pipeline.outputElement();
        for (int round = 0; round < ExampleSteps.MOST_TRIED && !walked.eventTypes.allStepped(); round++) {
            final Set<String> stepped = new HashSet<>();
            walked.records.forEach(one -> stepped.add(one.record()));
            final List<StepLocation> locations = walked.examples.round(round, walked.eventTypes.notStepped(),
                    stepped);
            if (locations.isEmpty()) {
                continue;
            }
            progress.say("Stepping the survey's example records of the event types not stepped yet: "
                         + String.join(", ", walked.eventTypes.notStepped()));
            int at = 0;
            while (at < locations.size()) {
                final long streamId = locations.get(at).getMetaId();
                int end = at;
                while (end < locations.size() && locations.get(end).getMetaId() == streamId) {
                    end++;
                }
                try (final Walk walk = stepping.open(context, pipeline, streamId, draftCode, null)) {
                    for (int i = at; i < end; i++) {
                        if (PipelineStepping.timeIsUp()) {
                            walked.examples.stopped();
                            return;
                        }
                        final StepLocation location = locations.get(i);
                        final SteppingResult result = walk.refresh(location);
                        final boolean found = PipelineStepping.isFound(result);
                        walked.examples.reached(location, found);
                        final String key = found
                                ? SteppingWalks.recordKey(streamId, result.getFoundLocation())
                                : null;
                        if (found && walked.atExamples.add(key)) {
                            walked.perStream.merge(streamId, 1, Integer::sum);
                            record(walked, pipeline, outputElement, result, key, result.getFoundLocation());
                        }
                    }
                } catch (final ToolTimeoutException e) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw e;
                    }
                    // A step outlasted the call's time.
                    walked.examples.stopped();
                    return;
                }
                at = end;
            }
        }
    }

    // The streams not yet ended stepped on, in turn, until every catalogued event type has been stepped, the cap is
    // reached, or the call's time is up (then the search stops: the verdict of the records stepped still holds).
    private void searchOn(final ToolCallContext context,
                          final CallProgress progress,
                          final SteppedPipeline pipeline,
                          final List<Long> streamIds,
                          final Map<String, String> draftCode,
                          final String childType,
                          final int cap,
                          final Walked walked) {
        final SteppedEventTypes eventTypes = walked.eventTypes;
        while (!eventTypes.allStepped() && !walked.searchStopped) {
            final int left = cap - walked.records.size();
            final List<Long> open = streamIds.stream()
                    .filter(id -> walked.states.containsKey(id) && !walked.states.get(id).ended)
                    .toList();
            if (left <= 0 || open.isEmpty()) {
                return;
            }
            for (final long streamId : open) {
                final StreamState state = walked.states.get(streamId);
                final int until = state.stepped + ceilDiv(left, open.size());
                walked.searched = true;
                progress.say("Stepping on in stream " + streamId + " for the event types not stepped yet: "
                             + String.join(", ", eventTypes.notStepped()));
                stepOn(context, progress, pipeline, streamId, "(stepping on)", until - state.stepped, draftCode,
                        childType, cap, walked, state, () -> state.stepped < until && !eventTypes.allStepped(), true);
                if (walked.searchStopped || eventTypes.allStepped()) {
                    return;
                }
            }
        }
    }

    // One stream stepped on from where it was left (from its first record when not yet stepped), in a session of its
    // own ended with it, while `more` holds, until it ends or the cap is reached. Out of time, a stream's head marks
    // the walk cut; the search past the heads only stops. The session of the stream it stopped in is kept, for a call
    // made again to carry on in.
    private void stepOn(final ToolCallContext context,
                        final CallProgress progress,
                        final SteppedPipeline pipeline,
                        final long streamId,
                        final String which,
                        final int limit,
                        final Map<String, String> draftCode,
                        final String childType,
                        final int cap,
                        final Walked walked,
                        final StreamState state,
                        final BooleanSupplier more,
                        final boolean searching) {
        try (final Walk walk = stepping.open(context, pipeline, streamId, draftCode, childType)) {
            try {
                walkOn(progress, pipeline, streamId, which, limit, cap, walked, state, more, searching, walk);
            } catch (final ToolTimeoutException e) {
                if (Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                // A step outlasted the call's time.
                stopped(walked, searching, walk);
            }
        }
    }

    // A stream stepped on in its walk, as stepOn says.
    private void walkOn(final CallProgress progress,
                        final SteppedPipeline pipeline,
                        final long streamId,
                        final String which,
                        final int limit,
                        final int cap,
                        final Walked walked,
                        final StreamState state,
                        final BooleanSupplier more,
                        final boolean searching,
                        final Walk walk) {
        final String outputElement = pipeline.outputElement();
        final int start = state.stepped;
        SteppingResult result = state.last == null
                ? walk.first()
                : walk.forward(state.last.getFoundLocation());
        if (state.last == null && !PipelineStepping.isFound(result)) {
            // An element that fails before the first record (an XSLT that doesn't compile, say) reports it
            // here.
            walked.markers.addAll(SteppingWalks.markers(result, String.valueOf(streamId)));
        }
        while (PipelineStepping.isFound(result) && walked.records.size() < cap && more.getAsBoolean()) {
            final StepLocation location = result.getFoundLocation();
            final String key = SteppingWalks.recordKey(streamId, location);
            state.stepped++;
            // A record stepped already at its event type's survey example isn't counted twice.
            if (!walked.atExamples.contains(key)) {
                walked.perStream.merge(streamId, 1, Integer::sum);
                if (!record(walked, pipeline, outputElement, result, key, location)) {
                    state.judged++;
                }
            }
            state.last = result;
            progress.nowAndThen("Stepping stream " + streamId + " " + which + ": " + (state.stepped - start)
                                + " of up to " + limit + " records stepped");
            if (PipelineStepping.timeIsUp()) {
                stopped(walked, searching, walk);
                return;
            }
            result = walk.forward(location);
        }
        state.ended = !PipelineStepping.isFound(result);
    }

    // The call's time is up: a stream's head cut short, or the search past the heads stopped.
    private static void stopped(final Walked walked, final boolean searching, final Walk walk) {
        walked.kept = walk.keepsSession();
        if (searching) {
            walked.searchStopped = true;
        } else {
            walked.cut = true;
        }
    }

    private static int ceilDiv(final int a, final int b) {
        return -Math.floorDiv(-a, b);
    }

    // What one record's step met and wrote. True if the group's pipeline passed it over.
    private static boolean record(final Walked walked,
                               final SteppedPipeline pipeline,
                               final String outputElement,
                               final SteppingResult result,
                               final String key,
                               final StepLocation location) {
        final String output = SteppingWalks.output(result, outputElement);
        // A source type group's pipeline passes over the records of the feed's other source types: counted apart,
        // never errors.
        final PassedOverRecords.Sifted sifted = walked.passedOver.sift(SteppingWalks.markers(result, key), result,
                location);
        final List<ErrorTriage.Marker> found = new ArrayList<>(sifted.markers());
        found.addAll(SteppingVerdicts.emptyOutput(result, outputElement, key));
        found.addAll(walked.unvalidated.markers(output, key));
        found.addAll(walked.unvalidated.eventMarkers(result, key));
        if (!sifted.passedOver()) {
            // The Events as the pipeline writes them: a template's decoration step after the translation may drop or
            // break them.
            found.addAll(walked.finalEvents.markers(result, key));
        }
        walked.markers.addAll(found);
        walked.records.add(new Stepped(key, found.size(), sifted.passedOver()));
        walked.wrote.put(key, ExampleSteps.wrote(output, sifted.passedOver()));
        if (walked.keepOutputs) {
            walked.outputs.add(output);
        }
        if (walked.emptyFields != null && !sifted.passedOver()) {
            walked.emptyFields.add(output);
        }
        // A record passed over writes an empty Events on purpose: no sign the group's templates select nothing.
        if (!sifted.passedOver() && SteppingVerdicts.writesEvents(output)) {
            walked.wroteEvents++;
            if (EventXml.countEvents(output) > 0) {
                walked.wroteAnEvent++;
            }
            if (walked.eventTypes != null) {
                walked.eventTypes.count(key, output);
            }
            walked.quality.add(key, output);
        }
        if (SteppingVerdicts.writesReferenceData(output)) {
            walked.wroteReference++;
            if (SteppingVerdicts.writesAReference(output)) {
                walked.wroteAReference++;
            }
        }
        if (SteppingVerdicts.writesUnknown(output)) {
            walked.unknown.add(key);
            walked.unknownOutputs.add(output);
        }
        // The group's own first record: one passed over writes an empty Events (seen in chat 238).
        if (walked.firstOutput == null && !sifted.passedOver()) {
            walked.firstOutput = new LinkedHashMap<>();
            for (final String element : pipeline.defaultOutputs()) {
                final String text = SteppingWalks.output(result, element);
                walked.firstOutput.put(element, text.length() > PipelineStepping.MAX_STREAM_CHARS / 4
                        ? text.substring(0, PipelineStepping.MAX_STREAM_CHARS / 4)
                        : text);
            }
        }
        return sifted.passedOver();
    }

    // The verdict of what was stepped, recorded when clean.
    private Map<String, Object> verdict(final ToolCallContext context,
                                        final SteppedPipeline pipeline,
                                        final List<Long> streamIds,
                                        final Map<String, String> draftCode,
                                        final Integer maxRecords,
                                        final Integer perStreamLimit,
                                        final int cap,
                                        final Walked walked,
                                        final Set<String> acceptedNotStepped) {
        final String outputElement = pipeline.outputElement();
        final List<String> keys = walked.records.stream().map(Stepped::record).toList();
        // The records the group's pipeline translates: those it didn't pass over.
        final List<String> judged = walked.records.stream()
                .filter(stepped -> !stepped.passedOver())
                .map(Stepped::record)
                .toList();
        final Map<String, Object> summary = stepping.triage(walked.markers, pipeline, walked.records.size());
        SteppingVerdicts.listRecords(summary, walked.markers);
        if (walked.eventTypes != null) {
            walked.eventTypes.addUnreadIn(summary, walked.markers);
        }
        stepping.addPassedOver(summary, walked.passedOver, pipeline);
        SteppingVerdicts.block(summary, stepping.unagreedUnknown(pipeline, outputElement, walked.unknown,
                walked.records.size(), draftCode, SteppingVerdicts.whatUnknownHolds(walked.unknownOutputs)));
        if (!judged.isEmpty() && walked.wroteEvents == judged.size() && walked.wroteAnEvent == 0) {
            SteppingVerdicts.block(summary, SteppingVerdicts.noEvents(outputElement, judged));
        }
        SteppingVerdicts.block(summary, walked.finalEvents.noEvents());
        SteppingVerdicts.block(summary, walked.quality.blocking(outputElement));
        if (judged.isEmpty() && !keys.isEmpty()) {
            SteppingVerdicts.block(summary, SteppingVerdicts.allPassedOver(outputElement, keys,
                    walked.passedOver));
        }
        if (!keys.isEmpty() && walked.wroteReference == keys.size() && walked.wroteAReference == 0) {
            SteppingVerdicts.block(summary, SteppingVerdicts.noReference(outputElement, keys));
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("pipeline", pipeline.name());
        result.put("records_stepped", keys.size());
        result.put("records_with_errors", walked.records.stream().filter(r -> r.errors() > 0).count());
        walked.passedOver.addTo(result);
        // Only an events pipeline's records write a TypeId: an indexing pipeline of the build is told nothing.
        final boolean toldEventTypes = walked.eventTypes != null && walked.wroteEvents > 0;
        if (toldEventTypes) {
            walked.eventTypes.addTo(result, notSteppedBecause(streamIds, maxRecords, perStreamLimit, cap, walked));
        }
        result.put("draft_code_used", PipelineStepping.draftCodeUsed(draftCode));
        result.putAll(summary);
        walked.unvalidated.eventsSaid().ifPresent(said -> result.put("events_schema_check", said));
        walked.finalEvents.said().ifPresent(said -> result.put("final_events_check", said));
        walked.quality.addTo(result);
        final List<String> alwaysEmpty = walked.emptyFields == null
                ? List.of()
                : walked.emptyFields.alwaysEmpty();
        if (!alwaysEmpty.isEmpty()) {
            result.put("fields_always_empty", alwaysEmpty);
        }
        result.put("first_record_output", walked.firstOutput == null && walked.passedOver.count() > 0
                ? NONE_OF_THE_GROUPS
                : walked.firstOutput);
        if (keys.size() >= cap) {
            // Seen in production: max_records=1000 stepped 500 and said only that the sample had more; the agent
            // called it again the same way, three more minutes for the same 500 records.
            final String asked = maxRecords != null && maxRecords > cap
                    ? " (max_records=" + maxRecords + " is more than it steps)"
                    : "";
            result.put("hint", "Stopped at " + cap + " records, the limit for one step_sample" + asked
                               + ": calling it again steps the same " + cap + ". The rest are checked when the "
                               + "sample is processed: wait_for_processing reports any record that fails, and "
                               + "check_events reads the Events.");
        } else if (walked.search && walked.states.values().stream().anyMatch(state -> !state.ended)) {
            final String passedOver = walked.passedOver.count() > 0
                    ? " (the group's own: records passed over not counted)"
                    : "";
            final String searched = walked.searched
                    ? ", then on through the streams for the event types not yet stepped"
                    : "";
            result.put("hint", "Stepped the first " + perStreamLimit + " records of each stream" + passedOver
                               + searched + ": processing then reads every record, and wait_for_processing "
                               + "reports any that fail.");
        } else if (!walked.search && perStreamLimit != null
                   && walked.states.values().stream().anyMatch(state -> state.judged >= perStreamLimit)) {
            final String passedOver = walked.passedOver.count() > 0
                    ? " (the group's own: records passed over not counted)"
                    : "";
            result.put("hint", "Stepped the first " + perStreamLimit + " records of each stream" + passedOver
                               + ": processing then reads every record, and wait_for_processing reports any that "
                               + "fail.");
        }
        if (toldEventTypes) {
            addToHint(result, walked.eventTypes.said(walked.examples.atExample(walked.eventTypes)));
            partial(result, walked, acceptedNotStepped);
        }
        if (!alwaysEmpty.isEmpty()) {
            addToHint(result, "fields_always_empty: planned fields none of the " + walked.emptyFields.documents()
                              + " documents written held a value for. Check each source against the paths the "
                              + "Events hold (draft_index_mapping's data_sources, summarise_streams' "
                              + "path_population): correct a wrong one, or tell the user why it stays empty.");
        }
        if (pipeline.jsonRootMap() && !keys.isEmpty() && walked.perStream.values().stream().allMatch(n -> n == 1)
            && stepping.streamIsArray(streamIds.getFirst())) {
            // JSON lines need the root map and step as one record too: only an array is told to change it.
            arrayAsOneRecord(summary, pipeline, walked);
            result.put("verdict", summary.get("verdict"));
        }
        if (keys.isEmpty()) {
            SteppingVerdicts.nothingStepped(result, walked.markers, "streams " + ToolText.repr(streamIds));
        }
        if (walked.cut) {
            // A verdict of fewer records than asked for isn't the clean step promotion relies on: not recorded.
            result.put("stopped_early", true);
            final String stopped = PipelineStepping.outOfTime(context, "after " + keys.size() + " records")
                                   + " The verdict is of those records only. " + (walked.kept
                    ? PipelineStepping.CARRIES_ON
                    : PipelineStepping.STARTS_AGAIN);
            // Added to, not in place of, a hint of why no record was stepped.
            addToHint(result, stopped);
            return result;
        }
        final DocRef ref = pipeline.ref();
        stepping.rememberClean(ref, draftCode, result, streamIds);
        if ("clean".equals(result.get("verdict")) && draftCode == null) {
            return stepping.withNext(context, ref, result);
        } else if ("clean".equals(result.get("verdict"))) {
            addToHint(result, "Clean with draft code: save it (build_translation_xslt uuid= for a generated XSLT, "
                              + "else save_xslt uuid=) and step the saved code once more.");
        }
        return result;
    }

    // A clean verdict made partial by the catalogued event types with an example record in the sample that still
    // weren't stepped (decided by the user, 2026-12-11), unless the agent accepts them once the user is told.
    private static void partial(final Map<String, Object> result,
                                final Walked walked,
                                final Set<String> acceptedNotStepped) {
        final Set<String> atExample = walked.examples.atExample(walked.eventTypes);
        final List<String> unproven = walked.examples.unproven(walked.eventTypes);
        walked.examples.explain(result, walked.wrote);
        if (!atExample.isEmpty()) {
            // Covered: their records went through the pipeline, any errors they met counted in the verdict.
            addToHint(result, String.join(", ", atExample) + ": their survey example records were stepped, but "
                              + "wrote other TypeIds or none (" + ExampleSteps.STEPPED_AT_EXAMPLE + " says what "
                              + "each wrote); not blocking. If the translation should write the catalogue's TypeId "
                              + "for them, correct it.");
        }
        if (unproven.isEmpty()) {
            return;
        }
        final List<String> accepted = unproven.stream().filter(acceptedNotStepped::contains).toList();
        if (!accepted.isEmpty()) {
            result.put("accepted_not_stepped", accepted);
        }
        final List<String> open = unproven.stream().filter(typeId -> !acceptedNotStepped.contains(typeId)).toList();
        if (open.isEmpty() || !"clean".equals(result.get("verdict"))) {
            return;
        }
        result.put("verdict", "partial");
        addToHint(result, "Verdict partial, not recorded: " + String.join(", ", open) + " had an example record "
                          + "in the sample from the survey that couldn't be stepped (not_stepped says why). Step "
                          + "again (a call made again carries on where it can); or tell the user which event types "
                          + "and why, and once they agree call again with " + ACCEPT_NOT_STEPPED_ARG
                          + "=[those TypeIds].");
    }

    // Why the catalogued event types not stepped weren't: not in the sample, or not found within the limit.
    private static String notSteppedBecause(final List<Long> streamIds,
                                            final Integer maxRecords,
                                            final Integer perStreamLimit,
                                            final int cap,
                                            final Walked walked) {
        final boolean everyStreamEnded = !walked.cut && !walked.searchStopped
                                         && streamIds.stream().allMatch(id -> walked.states.containsKey(id)
                                                                              && walked.states.get(id).ended);
        if (everyStreamEnded) {
            return "not in the sample: none of the " + walked.records.size() + " records stepped (every stream to "
                   + "its end) is of it";
        }
        if (walked.cut || walked.searchStopped) {
            return "not found within the limit: the call's time for stepping ran out first";
        }
        if (walked.records.size() >= cap) {
            return "not found within the limit: " + (maxRecords != null && maxRecords <= cap
                    ? "max_records=" + cap
                    : "the " + cap + " records one step_sample steps");
        }
        return "not found within the limit: the first " + perStreamLimit + " records of each stream"
               + (walked.search
                ? ""
                : " (records_per_stream)");
    }

    // A sentence added to the result's hint, or the hint when it has none.
    private static void addToHint(final Map<String, Object> result, final String sentence) {
        result.put("hint", result.get("hint") instanceof final String said
                ? said + " " + sentence
                : sentence);
    }

    // Each stream stepped as one record, from a JSON array read with the parser's root map: a review group.
    private static void arrayAsOneRecord(final Map<String, Object> summary,
                                         final SteppedPipeline pipeline,
                                         final Walked walked) {
        final Map<String, Object> example = new LinkedHashMap<>();
        example.put("message", "Each stream stepped as one record: a JSON array read with the parser's root map "
                               + "(jsonParser.addRootObject true) is a single record, however many items it "
                               + "holds, so a large one outlasts Stroom's stepping. Set it false (update_pipeline "
                               + "set_properties=[{element: <the JSON parser>, name: addRootObject, value: "
                               + "false}]) so each item is a record, change the XSLT to match /array/map, and step "
                               + "again.");
        example.put("location", null);
        final Map<String, Object> group = new LinkedHashMap<>();
        group.put("class", ErrorTriage.REVIEW);
        group.put("reason", "Each JSON array stepped as one record");
        group.put("severity", "WARNING");
        group.put("element", pipeline.jsonParser());
        group.put("own_element", true);
        group.put("count", walked.perStream.size());
        group.put("records_affected", walked.perStream.size());
        group.put("records", new TreeSet<>(walked.perStream.keySet().stream().map(String::valueOf).toList())
                .stream().limit(20).toList());
        group.put("examples", List.of(example));
        SteppingVerdicts.groups(summary).addFirst(group);
        SteppingVerdicts.byClass(summary).merge(ErrorTriage.REVIEW, 1, Integer::sum);
        if ("clean".equals(summary.get("verdict"))) {
            summary.put("verdict", ErrorTriage.REVIEW);
        }
    }

    // A whole number argument of at least 1, or null if absent.
    private Integer atLeastOne(final ToolCall call, final String name) {
        if (stringArg(call, name) == null) {
            return null;
        }
        final Integer value = intArg(call, name);
        if (value == null || value < 1) {
            throw new ToolRefusal(name + " must be a whole number of at least 1, not '" + stringArg(call, name)
                                  + "'");
        }
        return value;
    }


    // --------------------------------------------------------------------------------


    /// One record stepped.
    ///
    /// @param record     Its key, e.g. `7:3`.
    /// @param errors     How many errors it met (of a record passed over, only ERROR and FATAL).
    /// @param passedOver True if a source type group's pipeline passed it over: not of the group's source types.
    record Stepped(String record, int errors, boolean passedOver) {

    }

    /// A sample stepped.
    ///
    /// @param result  The verdict, as [#stepSample] gives it.
    /// @param outputs What each record stepped wrote at the pipeline's output element, if kept.
    record Sampled(Map<String, Object> result, List<String> outputs) {

    }

    // What the walks of the streams found.
    private static final class Walked {

        private final List<ErrorTriage.Marker> markers = new ArrayList<>();
        private final List<Stepped> records = new ArrayList<>();
        // Each stream stepped, in the order first stepped.
        private final Map<Long, StreamState> states = new LinkedHashMap<>();
        private final List<String> unknown = new ArrayList<>();
        private final List<String> unknownOutputs = new ArrayList<>();
        private final Map<Long, Integer> perStream = new LinkedHashMap<>();
        // Records whose output is event-logging Events; of those, with an Event.
        private int wroteEvents;
        private int wroteAnEvent;
        private int wroteReference;
        private int wroteAReference;
        private Map<String, Object> firstOutput;
        // Whether each record's output is kept, and the outputs kept.
        private final boolean keepOutputs;
        private final List<String> outputs = new ArrayList<>();
        // Checks each record's output where no schema filter in the pipeline does.
        private final UnvalidatedOutput unvalidated;
        // Checks the Events as the pipeline writes them, after the XSLTs that follow its translation.
        private final FinalEvents finalEvents;
        // The records a source type group's pipeline passed over.
        private final PassedOverRecords passedOver;

        // The build's catalogued event types the records stepped are of; null without a catalogue.
        private final SteppedEventTypes eventTypes;
        // Whether the streams are stepped until every catalogued event type has been.
        private final boolean search;
        // The survey's example records of the catalogued event types, in the sample streams.
        private ExampleSteps examples = ExampleSteps.none();
        // check_events' quality rules over the Events each record wrote.
        private final SteppedQuality quality = new SteppedQuality();
        // The keys of the records stepped at their survey examples.
        private final Set<String> atExamples = new HashSet<>();
        // What each record stepped wrote, by its key ([ExampleSteps#wrote]).
        private final Map<String, String> wrote = new HashMap<>();
        // Counts the planned fields an indexing pipeline's documents fill; null for any other pipeline.
        private final EmptyFields emptyFields;

        // Stopped before the call's time ran out.
        private boolean cut;
        // True if the stepping session of the stream it stopped in is kept, for a call made again to carry on in.
        private boolean kept;
        // Whether the streams were stepped on past their heads for event types not yet stepped, and whether that
        // stopped before the call's time ran out.
        private boolean searched;
        private boolean searchStopped;

        private Walked(final boolean keepOutputs,
                       final UnvalidatedOutput unvalidated,
                       final FinalEvents finalEvents,
                       final PassedOverRecords passedOver,
                       final SteppedEventTypes eventTypes,
                       final boolean search,
                       final EmptyFields emptyFields) {
            this.keepOutputs = keepOutputs;
            this.unvalidated = unvalidated;
            this.finalEvents = finalEvents;
            this.passedOver = passedOver;
            this.eventTypes = eventTypes;
            this.search = search;
            this.emptyFields = emptyFields;
        }
    }

    // How far one stream has been stepped.
    private static final class StreamState {

        // The last record stepped, to step on from; null before the first.
        private SteppingResult last;
        // The records stepped, and of those the ones the group's pipeline didn't pass over.
        private int stepped;
        private int judged;
        // Whether the stream has no record past the last stepped.
        private boolean ended;
    }
}
