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
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.generation.SourceTypeModule;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.streams.KeptSteppingSessions;
import stroom.ai.impl.tools.streams.SteppingWalks;
import stroom.ai.impl.tools.streams.SteppingWalks.Walk;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.OutputSchemas;
import stroom.ai.impl.tools.validation.XmlTrees;
import stroom.ai.impl.tools.validation.XsltChecks;
import stroom.ai.impl.tools.validation.XsltSafety;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.pipeline.factory.ElementRegistry;
import stroom.pipeline.factory.ElementRegistryFactory;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineElementType;
import stroom.pipeline.shared.data.PipelinePropertyType;
import stroom.pipeline.shared.data.PipelineReference;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/// What the stepping tools (`step_pipeline`, `step_sample`, `step_records` and `compare_outputs`) share: reading the
/// pipeline, refusing draft XSLT check_xslt rejects, a pipeline with a mistyped property or reference data not loaded
/// yet, triaging what the steps met, the blocking check for EventDetail/Unknown nobody agreed to, recording a clean
/// step in the build's record, stepping records spread over several streams, and keeping within the session's time
/// limit for a long call.
///
/// Stepping is done through Stroom's stepping service in-process, as the user, who needs the Stepping permission;
/// a stepping session lives on this node. Each stream's steps are made in one session ([SteppingWalks]).
class PipelineStepping {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PipelineStepping.class);

    /// The most records one call steps.
    static final int MAX_SAMPLE_RECORDS = EventLocations.MAX_RECORDS;
    /// The most records a source type group's pipeline passes over that a spread of records over the sample
    /// streams steps past, an even share of them a stream ([#stepSpread]).
    static final int MAX_PASSED_OVER = MAX_SAMPLE_RECORDS;
    /// The most characters of output a result gives in all.
    static final int MAX_STREAM_CHARS = 20_000;
    /// The longest one step may take.
    static final Duration STEP_TIME_LIMIT = EventLocations.STEP_TIME_LIMIT;
    /// What is kept of the session's time limit for a long call for the call's work after stepping (triage, the
    /// build's record, the plan).
    static final Duration MARGIN = Duration.ofSeconds(10);
    /// The examples kept per triaged group.
    static final int EXAMPLES = 3;
    /// What a call stopped by its client says.
    static final String CANCELLED = "Stepping was stopped: the call was cancelled.";
    /// The description of `draft_code`, as each stepping tool gives it.
    static final String DRAFT_CODE_DESCRIPTION = "Unsaved code to step with instead of the saved documents, keyed "
                                                 + "by element id, e.g. {'translationFilter': '<xsl:stylesheet "
                                                 + "...>'}. Nothing is saved.";
    /// The argument naming a child stream to step in place of the streams' data.
    static final String CHILD_TYPE_ARG = "child_type";
    /// The child streams that can be stepped: a stream's context data, through a context loader pipeline.
    static final List<String> CHILD_TYPES = List.of(StreamTypeNames.CONTEXT);
    /// The description of `child_type`, as each stepping tool gives it.
    static final String CHILD_TYPE_DESCRIPTION = "Context to step each stream part's Context child (its context "
                                                 + "data) in place of its data: for a context loader pipeline, "
                                                 + "as Stroom loads it. Leave out to step the data.";
    /// The description of `pipeline_uuid`, as each stepping tool gives it.
    static final String PIPELINE_UUID_DESCRIPTION = "UUID of the pipeline to step.";

    private final SteppingWalks steppingWalks;
    private final DocumentAccess documentAccess;
    private final Provider<SecurityContext> securityContextProvider;
    private final Provider<ElementRegistryFactory> elementRegistryFactoryProvider;
    private final StreamSummaries streamSummaries;
    private final AcceptedErrors acceptedErrors;
    private final CheckXsltTool checkXslt;
    private final StreamReader streamReader;
    private final SampleStreamTexts sampleStreamTexts;
    private final WriteGuard guard;
    private final KeptMappings keptMappings;
    private final BuildRecords buildRecords;
    private final BuildPlan plan;
    private final AiAuditLog auditLog;
    private final LookupAgreements lookups;
    private final OutputSchemas outputSchemas;

    @Inject
    PipelineStepping(final SteppingWalks steppingWalks,
                     final DocumentAccess documentAccess,
                     final Provider<SecurityContext> securityContextProvider,
                     final Provider<ElementRegistryFactory> elementRegistryFactoryProvider,
                     final StreamSummaries streamSummaries,
                     final AcceptedErrors acceptedErrors,
                     final CheckXsltTool checkXslt,
                     final StreamReader streamReader,
                     final SampleStreamTexts sampleStreamTexts,
                     final WriteGuard guard,
                     final KeptMappings keptMappings,
                     final BuildRecords buildRecords,
                     final BuildPlan plan,
                     final AiAuditLog auditLog,
                     final LookupAgreements lookups,
                     final OutputSchemas outputSchemas) {
        this.steppingWalks = steppingWalks;
        this.documentAccess = documentAccess;
        this.securityContextProvider = securityContextProvider;
        this.elementRegistryFactoryProvider = elementRegistryFactoryProvider;
        this.streamSummaries = streamSummaries;
        this.acceptedErrors = acceptedErrors;
        this.checkXslt = checkXslt;
        this.streamReader = streamReader;
        this.sampleStreamTexts = sampleStreamTexts;
        this.guard = guard;
        this.keptMappings = keptMappings;
        this.buildRecords = buildRecords;
        this.plan = plan;
        this.auditLog = auditLog;
        this.lookups = lookups;
        this.outputSchemas = outputSchemas;
    }

    // --------------------------------------------------------------------------------
    // Before stepping.
    // --------------------------------------------------------------------------------

    /// @throws ToolRefusal if the user doesn't have the Stepping permission.
    void checkCanStep() {
        boolean can;
        try {
            can = securityContextProvider.get().hasAppPermission(AppPermission.STEPPING_PERMISSION);
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to check the Stepping permission", e);
            can = false;
        }
        if (!can) {
            throw new ToolRefusal("You don't have permission to step pipelines (Stepping), so nothing can be "
                                  + "stepped.");
        }
    }

    /// Refuses draft XSLT that check_xslt rejects, with its reasons. Stepping would otherwise report the symptom
    /// only: an unknown stroom: function as a compile error, or a missing namespace as empty output.
    ///
    /// A function the element's saved XSLT already calls (e.g. stroom:http-call()) stays allowed, as when the code
    /// is saved: a person put it there. A DNS lookup it doesn't call is stepped once the user agrees, as when the
    /// code is saved ([LookupAgreements]): stepping runs it on Stroom, so the lookup is made then too.
    ///
    /// @param call         The call, whose id tells its forms apart.
    /// @param context      The call's context.
    /// @param pipelineUuid The pipeline stepped.
    /// @param draftCode    Draft code by element, or null.
    /// @throws ToolRefusal if a draft XSLT is rejected, or the user didn't agree to its DNS lookups.
    void checkDrafts(final ToolCall call,
                     final ToolCallContext context,
                     final String pipelineUuid,
                     final Map<String, String> draftCode) {
        NullSafe.map(draftCode).forEach((element, code) -> {
            if (code == null || !code.contains(XmlTrees.XSL)) {
                return;
            }
            final Optional<XsltDoc> saved = savedXslt(pipelineUuid, element);
            final Map<String, Object> result = checkXslt.check(code, null, null);
            if (!Boolean.TRUE.equals(result.get("ok"))) {
                final Set<String> allowed = XsltSafety.keptBy(XsltChecks.unescaped(code).text(),
                        saved.map(XsltDoc::getData).orElse(null));
                final List<String> errors = NullSafe.list((List<?>) result.get("errors")).stream()
                        .map(String::valueOf)
                        .filter(error -> !allowed.contains(error))
                        .toList();
                if (!errors.isEmpty()) {
                    throw new ToolRefusal("draft_code[" + ToolText.repr(element)
                                          + "] is not stepped: " + String.join("; ", errors));
                }
            }
            agreeLookups(call, context, pipelineUuid, element, XsltChecks.unescaped(code).text(), saved);
        });
    }

    /// Refuses draft XSLT that calls what the tools won't save ([XsltSafety#unsafeInXslt(String)]), unless the
    /// element's saved XSLT calls it too: stepping runs it with Stroom's access, as processing would. A DNS lookup
    /// is stepped once the user agrees, as [#checkDrafts] steps one.
    ///
    /// @param call         The call, whose id tells its forms apart.
    /// @param context      The call's context.
    /// @param pipelineUuid The pipeline stepped.
    /// @param draftCode    Draft code by element, or null.
    /// @throws ToolRefusal if a draft XSLT is refused, or the user didn't agree to its DNS lookups.
    void refuseUnsafeDrafts(final ToolCall call,
                            final ToolCallContext context,
                            final String pipelineUuid,
                            final Map<String, String> draftCode) {
        NullSafe.map(draftCode).forEach((element, code) -> {
            if (code == null || !code.contains(XmlTrees.XSL)) {
                return;
            }
            final String xslt = XsltChecks.unescaped(code).text();
            final Optional<XsltDoc> saved = savedXslt(pipelineUuid, element);
            final List<XsltSafety.Unsafe> unsafe = XsltSafety.unsafeInXslt(xslt);
            if (!unsafe.isEmpty()) {
                final Set<String> allowed = XsltSafety.keptBy(xslt, saved.map(XsltDoc::getData).orElse(null));
                final List<String> refused = unsafe.stream()
                        .map(XsltSafety.Unsafe::why)
                        .filter(why -> !allowed.contains(why))
                        .toList();
                if (!refused.isEmpty()) {
                    throw new ToolRefusal("draft_code[" + ToolText.repr(element) + "] is not stepped: "
                                          + String.join("; ", refused));
                }
            }
            agreeLookups(call, context, pipelineUuid, element, xslt, saved);
        });
    }

    // Asks the user to agree to the DNS lookups the draft calls that the element's saved XSLT doesn't: remembered
    // for the saved XSLT (so an agreement covers saving the draft over it), or for the pipeline's element if it has
    // none.
    private void agreeLookups(final ToolCall call,
                              final ToolCallContext context,
                              final String pipelineUuid,
                              final String element,
                              final String xslt,
                              final Optional<XsltDoc> saved) {
        final String document = saved.map(XsltDoc::getUuid).orElse(pipelineUuid + "/" + element);
        lookups.require(call, context, document, "Step draft XSLT for element '" + element + "'",
                "draft_code[" + ToolText.repr(element) + "] is not stepped", xslt, saved.map(XsltDoc::getData)
                        .orElse(null));
    }

    // The XSLT the pipeline's element runs now; empty if it has none or it can't be read.
    private Optional<XsltDoc> savedXslt(final String pipelineUuid, final String element) {
        try {
            return MergedPipeline.load(documentAccess, pipelineUuid).stream()
                    .flatMap(merged -> merged.translationDocs(pipelineUuid).stream())
                    .filter(doc -> element.equals(doc.element()) && XsltDoc.TYPE.equals(doc.doc().getType()))
                    .findFirst()
                    .flatMap(doc -> documentAccess.read(doc.doc(), XsltDoc.class));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the saved XSLT of {}: {}", element, e.getMessage()));
            return Optional.empty();
        }
    }

    /// @param uuid A pipeline's UUID.
    /// @return It, as stepping needs it.
    /// @throws ToolRefusal if it, or a template it inherits from, can't be read.
    SteppedPipeline load(final String uuid) {
        final MergedPipeline merged = MergedPipeline.load(documentAccess, uuid)
                .orElseThrow(() -> new ToolRefusal("Pipeline " + uuid + " can't be read: it doesn't exist, or you "
                                                   + "don't have permission to view it or a template it inherits "
                                                   + "from"));
        final ElementRegistry registry = elementRegistry();
        return SteppedPipeline.of(merged, (type, name) -> declaredType(registry, type, name));
    }

    /// A pipeline reference to a feed with no processed reference stream yet: a step now finds no reference data,
    /// and Stroom keeps that answer for 10 minutes (its effective stream cache), so steps after the reference data
    /// is processed still find none (seen: eval case 15, Haiku, which then gave up on reference data for
    /// dictionaries).
    ///
    /// @param pipeline The pipeline.
    /// @throws ToolRefusal if a reference feed has no stream of its type yet.
    void refuseUnloadedReferences(final SteppedPipeline pipeline) {
        final List<String> missing = new ArrayList<>();
        for (final PipelineReference reference : pipeline.references()) {
            final String feed = NullSafe.get(reference.getFeed(), DocRef::getName);
            // Context data comes with each stream (its Context child), loaded as the stream is read: nothing to wait
            // for.
            if (NullSafe.isBlankString(feed) || StreamTypeNames.CONTEXT.equals(reference.getStreamType())) {
                continue;
            }
            final String kind = NullSafe.isBlankString(reference.getStreamType())
                    ? "Reference"
                    : reference.getStreamType();
            final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                    .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                    .addTextTerm(MetaFields.TYPE, Condition.EQUALS, kind)
                    .build();
            final List<MetaRow> rows = NullSafe.list(NullSafe.get(streamReader.find(expression, 5, true),
                    ResultPage::getValues));
            if (rows.stream().noneMatch(row -> row.getMeta() != null
                                               && row.getMeta().getStatus() != Status.DELETED)) {
                missing.add(feed + " (" + kind + ")");
            }
        }
        if (!missing.isEmpty()) {
            throw new ToolRefusal("Pipeline '" + pipeline.name() + "' looks up reference data from "
                                  + String.join(", ", missing) + ", which has no stream of that type yet. Process "
                                  + "the reference data first (create_processor_filter on its reference pipeline, "
                                  + "then wait_for_processing), then step: a step now would find none, and Stroom "
                                  + "keeps that answer for 10 minutes, so steps after it is loaded would still "
                                  + "fail.");
        }
    }

    // --------------------------------------------------------------------------------
    // Stepping.
    // --------------------------------------------------------------------------------

    /// @param pipeline The pipeline.
    /// @param streamId The stream to walk.
    /// @param code     Draft code by element, or null for the saved code.
    /// @return A walk of the stream, in one stepping session, to close when done.
    Walk open(final SteppedPipeline pipeline, final long streamId, final Map<String, String> code) {
        return open(pipeline, streamId, code, null);
    }

    /// As [#open(SteppedPipeline, long, Map)], stepping a child stream of each part in place of its data.
    ///
    /// @param pipeline  The pipeline.
    /// @param streamId  The stream.
    /// @param code      Draft code by element, or null.
    /// @param childType The child stream to step ([#CHILD_TYPES]), or null for the stream's data.
    /// @return A walk of the stream, to close when done.
    Walk open(final SteppedPipeline pipeline,
              final long streamId,
              final Map<String, String> code,
              final String childType) {
        return steppingWalks.open(pipeline.doc(), streamId, code, STEP_TIME_LIMIT, childType);
    }

    /// As [#open(SteppedPipeline, long, Map, String)], for a call that can be made again to carry on: the walk
    /// carries on in the stepping session the call's chat or MCP session kept from its last walk of the stream
    /// (whatever code it stepped with), and keeps its own when it ends ([SteppingWalks.Walk#keepsSession()]), for
    /// [KeptSteppingSessions#IDLE_EXPIRY].
    ///
    /// @param context   The call's context.
    /// @param pipeline  The pipeline.
    /// @param streamId  The stream.
    /// @param code      Draft code by element, or null.
    /// @param childType The child stream to step ([#CHILD_TYPES]), or null for the stream's data.
    /// @return A walk of the stream, to close when done.
    Walk open(final ToolCallContext context,
              final SteppedPipeline pipeline,
              final long streamId,
              final Map<String, String> code,
              final String childType) {
        return steppingWalks.open(pipeline.doc(), streamId, code, STEP_TIME_LIMIT, childType, context.session());
    }

    /// @param call A call.
    /// @return The child stream it asks to step in place of the streams' data ([#CHILD_TYPE_ARG]), as Stroom names
    /// it; null for the data.
    /// @throws ToolRefusal if it names a child stream that can't be stepped.
    static String childType(final ToolCall call) {
        final Object given = AbstractBuiltInTool.argsMap(call).get(CHILD_TYPE_ARG);
        if (given == null || String.valueOf(given).isBlank()) {
            return null;
        }
        return CHILD_TYPES.stream()
                .filter(type -> type.equalsIgnoreCase(String.valueOf(given).strip()))
                .findFirst()
                .orElseThrow(() -> new ToolRefusal(CHILD_TYPE_ARG + " '" + given + "' can't be stepped: give "
                                                   + String.join(" or ", CHILD_TYPES) + " (a stream's context "
                                                   + "data, through a context loader pipeline), or leave it out "
                                                   + "to step the streams' data."));
    }

    /// Up to `cap` records stepped, an even share from each stream, then what a short stream left over taken from
    /// those with more. In stream order, then record order.
    ///
    /// A source type group's pipeline's records are its own: those it passes over (another source type's, told as
    /// [PassedOverRecords] tells them) are stepped past, not counted nor kept, at most [#MAX_PASSED_OVER] of them, an
    /// even share a stream. Seen in eval case 134 (2026-12-01): an aggregated stream's group documented from the
    /// streams' first records, 4 of 232 its own; its source type was the stream's third part.
    ///
    /// Stroom before gchq/stroom#5662 read a stream from its start for every step, so a step cost more the further
    /// in its record was (seen in production: 0.15 s near the start, 1.1 s at the 151st record), and 200 records
    /// from one stream took 132 s of a write_documentation call. Fifty from each of four are a fraction of that,
    /// and a better sample: kinds that only the later streams hold are in it. Each stream's share is stepped in
    /// one session, so Stroom captures the stream once for it.
    ///
    /// @param context   The call's context, for its progress.
    /// @param pipeline  The pipeline.
    /// @param streamIds The streams.
    /// @param code      Draft code by element, or null for the saved code.
    /// @param cap       The most records.
    /// @return The steps, and whether the call's time ran out before they were all made.
    /// @throws ToolTimeoutException if the call is cancelled.
    Spread stepSpread(final ToolCallContext context,
                      final SteppedPipeline pipeline,
                      final List<Long> streamIds,
                      final Map<String, String> code,
                      final int cap) {
        final Map<Long, SpreadState> states = new LinkedHashMap<>();
        streamIds.forEach(id -> states.put(id, new SpreadState()));
        final PassedOverRecords passedOver = passedOver(pipeline);
        final int pastShare = ceilDiv(MAX_PASSED_OVER, Math.max(1, streamIds.size()));
        // Told once, then now and then while stepping (seen: 200 records took 132 s of a write_documentation
        // call).
        final CallProgress progress = CallProgress.of(context);
        progress.say("Stepping up to " + cap + " records of " + streamIds.size() + " stream"
                     + (streamIds.size() != 1
                ? "s"
                : "") + " through " + pipeline.name());
        boolean stopped = false;
        for (final long streamId : streamIds) {
            stopped = take(progress, pipeline, streamId, states, code, ceilDiv(cap, Math.max(1, streamIds.size())),
                    cap, passedOver, pastShare);
            if (stopped) {
                break;
            }
        }
        while (!stopped) {
            final int left = cap - total(states);
            final List<Long> more = streamIds.stream().filter(id -> !states.get(id).done).toList();
            if (left <= 0 || more.isEmpty()) {
                break;
            }
            for (final long streamId : more) {
                stopped = take(progress, pipeline, streamId, states, code, ceilDiv(left, more.size()), cap,
                        passedOver, pastShare);
                if (stopped) {
                    break;
                }
            }
        }
        final List<Spread.Step> steps = new ArrayList<>();
        streamIds.forEach(id -> steps.addAll(states.get(id).steps));
        return new Spread(steps.subList(0, Math.min(cap, steps.size())), stopped, passedOver.count());
    }

    // One stream's share, in a session for the share, closed with it: the records a group's pipeline passes over
    // stepped past, not counted, until the stream's share of them is stepped (then the stream is done). True if the
    // call's time ran out.
    private boolean take(final CallProgress progress,
                         final SteppedPipeline pipeline,
                         final long streamId,
                         final Map<Long, SpreadState> states,
                         final Map<String, String> code,
                         final int share,
                         final int cap,
                         final PassedOverRecords passedOver,
                         final int pastShare) {
        final SpreadState state = states.get(streamId);
        int budget = share;
        try (final Walk walk = open(pipeline, streamId, code)) {
            if (state.result == null) {
                state.result = walk.first();
            }
            while (budget > 0 && isFound(state.result) && state.passedOver < pastShare) {
                final StepLocation location = state.result.getFoundLocation();
                if (isPassedOver(passedOver, streamId, state.result)) {
                    state.passedOver++;
                } else {
                    state.steps.add(new Spread.Step(streamId, location, state.result));
                    budget--;
                }
                progress.nowAndThen("Stepping through " + pipeline.name() + ": " + total(states) + " of up to "
                                    + cap + " records stepped");
                if (timeIsUp()) {
                    // Before the call's time runs out: fewer records, rather than a call refused part way.
                    state.done = true;
                    return true;
                }
                state.result = walk.forward(location);
            }
            state.done = !isFound(state.result) || state.passedOver >= pastShare;
            return false;
        } catch (final ToolTimeoutException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            state.done = true;
            return true;
        }
    }

    // Whether a group's pipeline passed over the record stepped (counted by passedOver if so).
    private static boolean isPassedOver(final PassedOverRecords passedOver,
                                        final long streamId,
                                        final SteppingResult result) {
        final StepLocation location = result.getFoundLocation();
        return passedOver.sift(SteppingWalks.markers(result, SteppingWalks.recordKey(streamId, location)), result,
                location).passedOver();
    }

    /// Each record's output at the element, up to `cap` records spread over the streams ([#stepSpread]).
    ///
    /// @return The outputs (and the inputs the element got) by record key, and whether the call's time ran out
    /// first.
    Outputs outputs(final ToolCallContext context,
                    final SteppedPipeline pipeline,
                    final List<Long> streamIds,
                    final String element,
                    final Map<String, String> code,
                    final int cap) {
        final Spread spread = stepSpread(context, pipeline, streamIds, code, cap);
        final Map<String, String> outputs = new LinkedHashMap<>();
        final Map<String, String> inputs = new LinkedHashMap<>();
        for (final Spread.Step step : spread.steps()) {
            final String key = SteppingWalks.recordKey(step.streamId(), step.location());
            outputs.put(key, SteppingWalks.output(step.result(), element));
            inputs.put(key, SteppingWalks.input(step.result(), element));
        }
        return new Outputs(outputs, inputs, spread.stopped(), spread.passedOver());
    }

    /// Each record at the locations given, its output and input at the element, the locations of one stream stepped
    /// in one session (Stroom captures the stream once for them), in stream order ([#inStreamOrder(List)]), until the
    /// call's time is up.
    /// The records a source type group's pipeline passes over are left out, counted.
    ///
    /// @param pipeline  The pipeline.
    /// @param locations The records, each `stream`, `part` and `record` as survey_feed's locations give them.
    /// @param element   The element whose output and input are read.
    /// @param code      Code to step in place of an element's own, by element, or null.
    /// @return The outputs and inputs by record key (a record not found left out), and whether the time ran out.
    Outputs outputsAt(final SteppedPipeline pipeline,
                      final List<StepLocation> locations,
                      final String element,
                      final Map<String, String> code) {
        return located(null, pipeline, locations, element, code, 0).outputs();
    }

    /// As [#outputsAt(SteppedPipeline, List, String, Map)], for a call that can be made again to carry on: each
    /// stream's locations are stepped in the stepping session the call's chat or MCP session kept from its last walk
    /// of the stream, and each stream's session is kept ([#open(ToolCallContext, SteppedPipeline, long, Map,
    /// String)]), so a call made again for the locations left carries on in Stroom's capture of it. The locations are
    /// stepped in stream order ([#inStreamOrder(List)]), so each stream is walked once; the count stepped is of
    /// that order.
    ///
    /// Each stream's locations are followed, in the same walk (one capture), by up to `share` of its first records
    /// not stepped already (kinds of event its locations don't tell apart, e.g. by a field's value), the records a
    /// source type group's pipeline passes over stepped past within the stream's share of [#MAX_PASSED_OVER].
    ///
    /// @param context   The call's context.
    /// @param pipeline  The pipeline.
    /// @param locations The records, each `stream`, `part` and `record` as survey_feed's locations give them.
    /// @param element   The element whose output and input are read.
    /// @param code      Code to step in place of an element's own, by element, or null.
    /// @param share     The most of each stream's first records stepped after its locations; 0 for none.
    /// @return The outputs and inputs by record key, how many locations were stepped (from the first), and where
    /// the call's time ran out.
    Located outputsAt(final ToolCallContext context,
                      final SteppedPipeline pipeline,
                      final List<StepLocation> locations,
                      final String element,
                      final Map<String, String> code,
                      final int share) {
        return located(context, pipeline, locations, element, code, share);
    }

    /// Locations in stream order: each stream's together, the streams in the order of their first location, and a
    /// stream's by part then record (a sort that keeps equal locations in the order given), so a walk of each stream
    /// steps all of its locations in one capture, onwards through the stream (seen 2026-12-04: locations of
    /// streams A, B, A captured A twice in one call).
    ///
    /// @param locations The locations, in any order.
    /// @return They, in stream order.
    static List<StepLocation> inStreamOrder(final List<StepLocation> locations) {
        final Map<Long, Integer> streamOrder = new HashMap<>();
        for (final StepLocation location : locations) {
            streamOrder.putIfAbsent(location.getMetaId(), streamOrder.size());
        }
        return locations.stream()
                .sorted(Comparator.<StepLocation>comparingInt(location -> streamOrder.get(location.getMetaId()))
                        .thenComparingLong(StepLocation::getPartIndex)
                        .thenComparingLong(StepLocation::getRecordIndex))
                .toList();
    }

    // The locations stepped, in stream order, in sessions kept for the call's chat or MCP session where a context is
    // given.
    private Located located(final ToolCallContext context,
                            final SteppedPipeline pipeline,
                            final List<StepLocation> given,
                            final String element,
                            final Map<String, String> code,
                            final int share) {
        final List<StepLocation> locations = inStreamOrder(given);
        final Map<String, String> outputs = new LinkedHashMap<>();
        final Map<String, String> inputs = new LinkedHashMap<>();
        final PassedOverRecords passedOver = passedOver(pipeline);
        final int pastShare = ceilDiv(MAX_PASSED_OVER, (int) Math.max(1, locations.stream()
                .map(StepLocation::getMetaId)
                .distinct()
                .count()));
        final int[] filled = new int[1];
        final CallProgress progress = context == null
                ? null
                : CallProgress.of(context);
        if (progress != null) {
            progress.say("Stepping " + locations.size() + " records through " + pipeline.name());
        }
        int at = 0;
        while (at < locations.size()) {
            final long streamId = locations.get(at).getMetaId();
            int end = at;
            while (end < locations.size() && locations.get(end).getMetaId() == streamId) {
                end++;
            }
            try (final Walk walk = context == null
                    ? open(pipeline, streamId, code)
                    : open(context, pipeline, streamId, code, null)) {
                for (int i = at; i < end; i++) {
                    final StepLocation location = locations.get(i);
                    if (timeIsUp()) {
                        // Kept, so a call made again for the records left carries on in it.
                        return new Located(new Outputs(outputs, inputs, true, passedOver.count()), i, List.of(),
                                walk.keepsSession(), filled[0]);
                    }
                    final SteppingResult result;
                    try {
                        result = walk.refresh(location);
                    } catch (final ToolTimeoutException e) {
                        if (Thread.currentThread().isInterrupted()) {
                            throw e;
                        }
                        // The step outlasted the call's time: Stroom's capture had not reached the record.
                        return new Located(new Outputs(outputs, inputs, true, passedOver.count()), i,
                                List.of(notReached(location, walk.progress().orElse(null))), walk.keepsSession(),
                                filled[0]);
                    }
                    if (isFound(result) && !isPassedOver(passedOver, streamId, result)) {
                        final String key = SteppingWalks.recordKey(streamId, result.getFoundLocation());
                        outputs.put(key, SteppingWalks.output(result, element));
                        inputs.put(key, SteppingWalks.input(result, element));
                    }
                    if (progress != null) {
                        progress.nowAndThen("Stepping records through " + pipeline.name() + ": " + (i + 1) + " of "
                                            + locations.size() + " stepped");
                    }
                }
                if (share > 0 && fillFromHead(walk, streamId, share, pastShare, passedOver, element, outputs, inputs,
                        filled)) {
                    // Cut while filling: the stream's locations are stepped, so a call made again goes on from
                    // the next stream's.
                    return new Located(new Outputs(outputs, inputs, true, passedOver.count()), end, List.of(), false,
                            filled[0]);
                }
            } catch (final ToolTimeoutException e) {
                if (Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                return new Located(new Outputs(outputs, inputs, true, passedOver.count()), at, List.of(), false,
                        filled[0]);
            }
            at = end;
        }
        return new Located(new Outputs(outputs, inputs, false, passedOver.count()), locations.size(), List.of(),
                false, filled[0]);
    }

    // Up to `share` of the stream's first records not stepped already, in the walk its locations were stepped in;
    // those a group's pipeline passes over stepped past, at most pastShare. True if the call's time ran out.
    private boolean fillFromHead(final Walk walk,
                                 final long streamId,
                                 final int share,
                                 final int pastShare,
                                 final PassedOverRecords passedOver,
                                 final String element,
                                 final Map<String, String> outputs,
                                 final Map<String, String> inputs,
                                 final int[] filled) {
        int added = 0;
        int past = 0;
        try {
            SteppingResult result = walk.first();
            while (added < share && past < pastShare && isFound(result)) {
                final StepLocation location = result.getFoundLocation();
                final String key = SteppingWalks.recordKey(streamId, location);
                if (isPassedOver(passedOver, streamId, result)) {
                    past++;
                } else if (!outputs.containsKey(key)) {
                    outputs.put(key, SteppingWalks.output(result, element));
                    inputs.put(key, SteppingWalks.input(result, element));
                    added++;
                    filled[0]++;
                }
                if (timeIsUp()) {
                    return true;
                }
                result = walk.forward(location);
            }
            return false;
        } catch (final ToolTimeoutException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            return true;
        }
    }

    /// @param location A record the call's time ran out before Stroom's capture reached.
    /// @param captured How far the capture had got, or null if not said.
    /// @return It as a result says it: `stream`, `part`, `record`, and `capture_reached` where said.
    static Map<String, Object> notReached(final StepLocation location, final StepLocation captured) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("stream", location.getMetaId());
        entry.put("part", location.getPartIndex());
        entry.put("record", location.getRecordIndex());
        if (captured != null && captured.getMetaId() == location.getMetaId()) {
            entry.put("capture_reached", Map.of("part", captured.getPartIndex(), "record",
                    captured.getRecordIndex()));
        }
        return entry;
    }

    // --------------------------------------------------------------------------------
    // After stepping.
    // --------------------------------------------------------------------------------

    /// @param markers     The errors the steps met.
    /// @param pipeline    The pipeline stepped.
    /// @param recordCount How many records were stepped, or null if not known.
    /// @return The markers triaged by the environment's rules and Stroom's own, with the errors the user accepted
    /// as benign for the pipeline and those its build explains: `verdict`, `groups_by_class` and `groups`.
    Map<String, Object> triage(final List<ErrorTriage.Marker> markers,
                               final SteppedPipeline pipeline,
                               final Integer recordCount) {
        final Map<String, Object> triaged = streamSummaries.errorTriage().triage(markers, pipeline.own(), recordCount,
                EXAMPLES, acceptedErrors.acceptedFor(pipeline.doc().getUuid()),
                acceptedErrors.explainedFor(pipeline.doc().getUuid()));
        return withSplitAdvice(triaged, pipeline);
    }

    /// Adds to the triage's group of an XSLT step past its element limit what to do on this pipeline: the element id
    /// of its SplitFilter (or that it has none) and the depth where the build's sample's records sit.
    ///
    /// @param triaged  A step's triage.
    /// @param pipeline The pipeline stepped.
    /// @return It, the group given `split_advice` where there is one.
    Map<String, Object> withSplitAdvice(final Map<String, Object> triaged, final SteppedPipeline pipeline) {
        if (!(triaged.get("groups") instanceof final List<?> groups)
            || groups.stream().noneMatch(PipelineStepping::pastElementLimit)) {
            return triaged;
        }
        final String advice = splitAdvice(pipeline);
        final List<Object> advised = new ArrayList<>();
        for (final Object group : groups) {
            if (pastElementLimit(group)) {
                final Map<String, Object> with = new LinkedHashMap<>();
                ((Map<?, ?>) group).forEach((key, value) -> with.put(String.valueOf(key), value));
                with.put("split_advice", advice);
                advised.add(with);
            } else {
                advised.add(group);
            }
        }
        final Map<String, Object> out = new LinkedHashMap<>(triaged);
        out.put("groups", advised);
        return out;
    }

    // Whether a triage group is of an XSLT step past its element limit (error_rules.yaml's rule for it).
    private static boolean pastElementLimit(final Object group) {
        return group instanceof final Map<?, ?> map
               && String.valueOf(map.get("reason")).contains("stroom.pipeline.xslt.maxElements");
    }

    // What to set on this pipeline: its SplitFilter's id and the depth where the build's sample's records sit.
    private String splitAdvice(final SteppedPipeline pipeline) {
        final List<String> splitters = pipeline.types().entrySet().stream()
                .filter(entry -> PipelineStructure.SPLIT_FILTER.equals(entry.getValue()))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
        Optional<Integer> depth = Optional.empty();
        try {
            depth = guard.buildOf(pipeline.ref())
                    .flatMap(plan::sampleFormat)
                    .map(format -> format.get("split_depth") instanceof final Number number
                            ? number.intValue()
                            : null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No sample depth for {}: {}", pipeline.name(), e.getMessage()));
        }
        final String depthText = depth.map(String::valueOf).orElse("<where the records sit: profile_sample's "
                                                                   + "split_depth>");
        final String where = depth.map(found -> " (the build's sample's records sit at depth " + found + ")")
                .orElse("");
        final String call = "update_pipeline pipeline_uuid=" + pipeline.ref().getUuid() + " split={depth: "
                            + depthText + "}";
        if (splitters.isEmpty()) {
            return "Pipeline '" + pipeline.name() + "' has no SplitFilter: " + call + " adds one after its "
                   + "parser" + where + ".";
        }
        final String id = splitters.getFirst();
        final Object now = pipeline.merged().properties().get(new ElementProperty(id, PipelineStructure.SPLIT_DEPTH));
        return call + " sets " + id + "'s splitDepth" + (now == null
                ? ""
                : " (now " + now + ")") + where + ".";
    }

    /// Adds to a step's triage the warnings of the records a group's pipeline passed over, as benign groups by
    /// source type ([PassedOverRecords#addSetAsideTo]), grouped as the step's own are.
    ///
    /// @param summary    The step's triage.
    /// @param passedOver The records passed over.
    /// @param pipeline   The pipeline stepped.
    void addPassedOver(final Map<String, Object> summary,
                       final PassedOverRecords passedOver,
                       final SteppedPipeline pipeline) {
        passedOver.addSetAsideTo(summary, markers -> streamSummaries.errorTriage().triage(markers, pipeline.own(),
                null, EXAMPLES, List.of(), List.of()));
    }

    /// @param pipeline The pipeline about to be walked.
    /// @return The check of its output against the schema of its namespace, for each record, when no schema filter
    /// in it checks that output.
    UnvalidatedOutput unvalidatedOutput(final SteppedPipeline pipeline) {
        return UnvalidatedOutput.of(outputSchemas, pipeline);
    }

    /// @param output A record's output.
    /// @return The model of the event-logging schema its Events are written to; empty for any other output, or where
    /// it can't be read.
    Optional<EventSchema> eventSchemaOf(final String output) {
        return outputSchemas.eventSchemaOf(output);
    }

    /// @param pipeline The pipeline about to be walked.
    /// @return The check of the Events as it writes them, after the XSLTs that follow its translation (a template's
    /// decoration step, say), for each record.
    FinalEvents finalEvents(final SteppedPipeline pipeline) {
        return FinalEvents.of(outputSchemas, pipeline);
    }

    /// @param pipeline A pipeline.
    /// @return The scope of the source type group whose pipeline it is (its source type field, the registry's rows
    /// and the group's source types), where its XSLT keeps the group's mapping; empty for any other pipeline.
    Optional<SourceTypeScope> groupScope(final SteppedPipeline pipeline) {
        return passedOver(pipeline).scope();
    }

    /// @param pipeline The pipeline about to be walked.
    /// @return A count of the records a source type group's pipeline passes over, told from the feed's registry kept
    /// with the group's mapping (its source type field and rows, the first match winning) where its XSLT keeps one.
    PassedOverRecords passedOver(final SteppedPipeline pipeline) {
        try {
            final SourceTypeModule module = keptMappings.keptMapping(pipeline.ref().getUuid())
                    .filter(kept -> XsltSaves.TRANSLATION.equals(kept.kind()))
                    .map(kept -> TranslationMapping.parse(kept.payload().get("mapping")))
                    .map(TranslationMapping::module)
                    .filter(SourceTypeModule::isGroup)
                    .orElse(null);
            if (module == null) {
                return PassedOverRecords.none();
            }
            // The group's XSLT is the pipeline's first own XSLT: its input is the record it judges.
            return PassedOverRecords.of(module, pipeline.defaultOutputs().getFirst(), pipeline.outputElement(),
                    new PartAttributes(streamReader));
        } catch (final RuntimeException e) {
            // Only the records passed over go untold: never fail the step over it.
            LOGGER.debug(() -> LogUtil.message("Couldn't read pipeline {}'s group mapping: {}",
                    pipeline.ref().getUuid(), e.getMessage()));
            return PassedOverRecords.none();
        }
    }

    /// A blocking group when a build's own pipeline writes EventDetail/Unknown from an XSLT saved without a
    /// mapping: build_translation_xslt refuses Unknown where the records show an action and puts the rest to the
    /// user, and a hand-written XSLT got past both (seen: every TRAFFIC record of a firewall sample as an empty
    /// Unknown).
    ///
    /// @param pipeline  The pipeline stepped.
    /// @param element   Its output element.
    /// @param unknown   The records that came out as Unknown.
    /// @param total     How many records were stepped.
    /// @param draftCode Draft code by element, or null.
    /// @param held      What the Unknown events hold, or an empty string.
    /// @return The group, or null when nothing needs agreeing.
    Map<String, Object> unagreedUnknown(final SteppedPipeline pipeline,
                                        final String element,
                                        final List<String> unknown,
                                        final int total,
                                        final Map<String, String> draftCode,
                                        final String held) {
        if (unknown.isEmpty() || draftCode != null) {
            return null;
        }
        try {
            final DocRef ref = pipeline.ref();
            if (!guard.tags(ref).contains(WriteGuard.MANAGED) || guard.copyOf(ref).isPresent()) {
                // Not the build's own new pipeline: someone else's design.
                return null;
            }
            if (keptMappings.keptMapping(ref.getUuid()).isPresent()) {
                // Saved from a mapping, where Unknown was checked and agreed.
                return null;
            }
        } catch (final RuntimeException e) {
            // The check is a guard on top; never fail the step over it.
            LOGGER.warn(() -> LogUtil.message(
                    "Couldn't check pipeline {} for Unknown events: {}",
                    pipeline.doc().getUuid(),
                    e.getMessage()));
            return null;
        }
        final String message = unknown.size() + " of " + total + " records come out as EventDetail/Unknown (e.g. "
                               + unknown.getFirst() + (held.isEmpty()
                ? ""
                : "; they hold " + held) + "), from an XSLT saved without a mapping, so nobody agreed to Unknown "
                               + "for them. Records whose values show what happened take that action element: a "
                               + "connection allowed or denied Network/Permit or Network/Deny, a logon "
                               + "Authenticate, a configuration change Update, an alert Alert. Draft the mapping "
                               + "from the sample (draft_translation_mapping) and save the XSLT with "
                               + "build_translation_xslt: it checks each rule against the records, and puts "
                               + "Unknown to the user for the records nothing else describes.";
        return SteppingVerdicts.blocking("Events written as EventDetail/Unknown that nobody agreed to", element,
                unknown.size(), message, new ArrayList<>(new TreeSet<>(unknown)));
    }

    /// @param streamId A raw stream.
    /// @return True if the head of its first part is a JSON array; false if not, or if it can't be read (or the
    /// user may not view data).
    boolean streamIsArray(final long streamId) {
        if (!documentAccess.canViewData()) {
            return false;
        }
        try {
            final String text = streamReader.readHead(streamId, 0, MAX_STREAM_CHARS).text();
            return SampleProfiler.JSON_ARRAY.equals(SampleProfiler.profile(text).get("format"));
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to profile stream {}", streamId, e);
            return false;
        }
    }

    /// Records the code a clean step_sample or step_records ran, for promotion's checks, and the streams it ran on
    /// (write_documentation's default sample); the result says when the record couldn't be saved.
    ///
    /// @param pipeline  The pipeline stepped.
    /// @param draftCode Draft code by element, or null.
    /// @param result    The tool's result: recorded only when its verdict is clean and it stepped records.
    /// @param streams   The streams stepped.
    void rememberClean(final DocRef pipeline,
                       final Map<String, String> draftCode,
                       final Map<String, Object> result,
                       final List<Long> streams) {
        if (!"clean".equals(result.get("verdict"))
            || !(result.get("records_stepped") instanceof final Number stepped) || stepped.intValue() == 0) {
            return;
        }
        final Map<String, Object> extra = streams.isEmpty() || draftCode != null
                ? null
                : Map.of("stepped_streams", new TreeSet<>(streams).stream().limit(20).toList());
        buildRecords.recordPassed(pipeline, BuildRecords.STEPPED, draftCode, extra)
                .filter(outcome -> !"recorded".equals(outcome))
                .ifPresent(outcome -> result.put("record", outcome));
    }

    /// Keeps with the pipeline's build the required EventSource elements the records stepped left empty (none clears
    /// those kept before), so the build's next translation save asks the user for a fallback for each
    /// ([EventSourceAnswers#EMPTY], decided by the user 2026-12-12).
    ///
    /// @param pipeline The pipeline stepped.
    /// @param empty    Each element below EventSource, with how many records left it empty.
    void rememberEmptyEventSource(final DocRef pipeline, final Map<String, Integer> empty) {
        final String build = buildOf(pipeline).orElse(null);
        if (build == null) {
            return;
        }
        try {
            final boolean kept = buildRecords.draftChoice(build, EventSourceAnswers.EMPTY)
                    .map(JsonValues::mapOrEmpty)
                    .filter(map -> !map.isEmpty())
                    .isPresent();
            if (!empty.isEmpty() || kept) {
                buildRecords.rememberDraftChoice(build, EventSourceAnswers.EMPTY, new LinkedHashMap<>(empty));
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep build {}'s empty EventSource elements: {}", build,
                    e.getMessage()), e);
        }
    }

    /// Updates the required EventSource elements kept as empty with the pipeline's build from what step_records or
    /// step_pipeline found in the records they stepped (decided by the user 2026-12-13: seen in Haiku eval 01, a
    /// finding of a step_sample run made while the splitter was broken was asked as a fallback after the agent had
    /// fixed the splitter and stepped with these tools, which kept nothing). Unlike step_sample's
    /// ([#rememberEmptyEventSource]), the findings aren't replaced whole, as these tools may step a single record: an
    /// element they found filled is cleared, one they found empty is kept (with the most records found leaving it
    /// so), and those they didn't see are left as they were.
    ///
    /// @param pipeline The pipeline stepped.
    /// @param empty    Each element below EventSource the records left empty, with how many records did.
    /// @param filled   The elements below EventSource every Event the records wrote holds a value at.
    void updateEmptyEventSource(final DocRef pipeline, final Map<String, Integer> empty, final Set<String> filled) {
        final String build = buildOf(pipeline).orElse(null);
        if (build == null) {
            return;
        }
        try {
            final Map<String, Object> kept = new LinkedHashMap<>(buildRecords.draftChoice(build,
                    EventSourceAnswers.EMPTY).map(JsonValues::mapOrEmpty).orElse(Map.of()));
            final Map<String, Object> updated = new LinkedHashMap<>(kept);
            filled.stream().filter(element -> !empty.containsKey(element)).forEach(updated::remove);
            empty.forEach((element, records) -> updated.put(element, Math.max(records,
                    kept.get(element) instanceof final Number before
                            ? before.intValue()
                            : 0)));
            if (!updated.equals(kept)) {
                buildRecords.rememberDraftChoice(build, EventSourceAnswers.EMPTY, updated);
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't update build {}'s empty EventSource elements: {}", build,
                    e.getMessage()), e);
        }
    }

    /// @param context  The call's context.
    /// @param pipeline The pipeline stepped.
    /// @param result   The tool's result.
    /// @return The result with the plan's next step, for a pipeline in a build.
    Map<String, Object> withNext(final ToolCallContext context,
                                 final DocRef pipeline,
                                 final Map<String, Object> result) {
        return plan.withNext(context, plan.buildOf(pipeline).orElse(null), result);
    }

    /// @param pipeline A pipeline.
    /// @return The build it is in, or empty when it is in none.
    Optional<String> buildOf(final DocRef pipeline) {
        return plan.buildOf(pipeline);
    }

    /// Records that the streams were stepped, as the data they hold is shown.
    ///
    /// @param context   The call's context.
    /// @param streamIds The streams stepped.
    /// @param purpose   What was done, e.g. "Stepped stream(s) through ACME with the step_sample tool".
    void audit(final ToolCallContext context, final List<Long> streamIds, final String purpose) {
        try {
            auditLog.streamsViewed(context.session(), new TreeSet<>(streamIds), purpose);
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to audit the streams stepped", e);
        }
    }

    // --------------------------------------------------------------------------------
    // Time limits and arguments.
    // --------------------------------------------------------------------------------

    /// @param context A call's context.
    /// @return The session's time limit for a long call (its query time limit), or empty if it sets none.
    static Optional<Duration> timeLimit(final ToolCallContext context) {
        return Optional.ofNullable(NullSafe.get(context.limits().workspace(), AiWorkspaceConfig::getQueryTimeLimit,
                StroomDuration::getDuration));
    }

    /// Steps within the session's time limit for a long call, less [#MARGIN] for what is done after.
    ///
    /// @param context A call's context.
    /// @param work    The stepping.
    /// @param <T>     What it gives.
    /// @return What it gives.
    static <T> T withinTimeLimit(final ToolCallContext context, final Supplier<T> work) {
        final Optional<Duration> limit = timeLimit(context);
        if (limit.isEmpty()) {
            return work.get();
        }
        final Duration stepping = limit.get().minus(MARGIN);
        return ToolDeadline.run(stepping.isNegative()
                ? Duration.ZERO
                : stepping, work);
    }

    /// @return True once the call's time for stepping has passed.
    /// @throws ToolTimeoutException at once if the call's thread is interrupted (the run stopped, or the client gave
    /// up on the call).
    static boolean timeIsUp() {
        try {
            ToolDeadline.check();
            return false;
        } catch (final ToolTimeoutException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            return true;
        }
    }

    /// What a call that stopped before the session's time limit ran out says of it; what to do next is the
    /// caller's to say, as only it knows whether a call made again gets further ([#CARRIES_ON], [#STARTS_AGAIN]).
    ///
    /// @param context A call's context.
    /// @param what    Where it stopped, e.g. `after 40 records`.
    /// @return It.
    static String outOfTime(final ToolCallContext context, final String what) {
        return "Stopped " + what + " before this session's time limit for a call ("
               + timeLimit(context).map(limit -> limit.toSeconds() + " s").orElse("none") + ") ran out.";
    }

    /// @return True if this node has too little temp space to keep stepping sessions between calls now.
    boolean keepsNone() {
        return steppingWalks.keepsNone();
    }

    /// Adds `stepping_note` ([KeptSteppingSessions#LOW_TEMP_SPACE]) to a stepping call's result where this node has
    /// too little temp space to keep stepping sessions between calls.
    ///
    /// @param result The call's result.
    /// @return The result.
    Map<String, Object> noteLowTempSpace(final Map<String, Object> result) {
        if (keepsNone()) {
            result.put("stepping_note", KeptSteppingSessions.LOW_TEMP_SPACE);
        }
        return result;
    }

    /// The advice of a stepping call whose stepping session is kept ([#open(ToolCallContext, SteppedPipeline, long,
    /// Map, String)]).
    static final String CARRIES_ON = "Call again with the same pipeline (draft_code may change) within "
                                     + KeptSteppingSessions.IDLE_EXPIRY.toMinutes() + " minutes: the stepping "
                                     + "session is kept, so Stroom's capture of the stream carries on from where it "
                                     + "got to.";
    /// The advice of a stepping call whose stepping sessions are not kept: made again, it captures each stream again
    /// from its start and stops at the same place.
    static final String STARTS_AGAIN = "A call made again steps from each stream's start again, so give it less "
                                       + "to step.";

    /// @param call A call.
    /// @param name The draft code argument's name.
    /// @return The draft code by element, or null if none was given.
    /// @throws ToolRefusal if it isn't code by element id.
    static Map<String, String> draftCode(final ToolCall call, final String name) {
        Object value = AbstractBuiltInTool.argsMap(call).get(name);
        if (value instanceof final String text && !text.isBlank()) {
            try {
                value = JsonUtil.readValue(text, Map.class);
            } catch (final RuntimeException e) {
                value = text;
            }
        }
        if (value == null || (value instanceof final String text && text.isBlank())) {
            return null;
        }
        if (!(value instanceof final Map<?, ?> map)) {
            throw new ToolRefusal(name + " is unsaved code keyed by element id, e.g. {'translationFilter': "
                                  + "'<xsl:stylesheet ...>'}");
        }
        final Map<String, String> code = new LinkedHashMap<>();
        map.forEach((element, text) -> code.put(String.valueOf(element), text == null
                ? null
                : String.valueOf(text)));
        return code.isEmpty()
                ? null
                : code;
    }

    /// @param draftCode Draft code by element, or null.
    /// @return The elements it is for, sorted (a result's `draft_code_used`).
    static List<String> draftCodeUsed(final Map<String, String> draftCode) {
        return List.copyOf(new TreeSet<>(NullSafe.map(draftCode).keySet()));
    }

    /// @param result A step, or null.
    /// @return True if it found a record.
    static boolean isFound(final SteppingResult result) {
        return result != null && result.isFoundRecord();
    }

    private ElementRegistry elementRegistry() {
        try {
            return elementRegistryFactoryProvider.get().get();
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read the pipeline element types", e);
            return null;
        }
    }

    // The type Stroom declares for an element type's property, or null.
    private static String declaredType(final ElementRegistry registry, final String elementType, final String name) {
        if (registry == null || elementType == null) {
            return null;
        }
        try {
            final PipelineElementType type = registry.getElementType(elementType);
            final PipelinePropertyType property = type == null
                    ? null
                    : registry.getPropertyType(type, name);
            return NullSafe.get(property, PipelinePropertyType::getType);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    private static int total(final Map<Long, SpreadState> states) {
        return states.values().stream().mapToInt(state -> state.steps.size()).sum();
    }

    private static int ceilDiv(final int a, final int b) {
        return -Math.floorDiv(-a, b);
    }


    // --------------------------------------------------------------------------------


    /// Records stepped spread over streams.
    ///
    /// @param steps      The steps, in stream order, then record order.
    /// @param stopped    True if the call's time ran out before they were all made.
    /// @param passedOver How many records stepped a source type group's pipeline passed over, left out of them.
    record Spread(List<Step> steps, boolean stopped, int passedOver) {

        /// One record stepped.
        ///
        /// @param streamId The stream.
        /// @param location Where in it.
        /// @param result   The step.
        record Step(long streamId, StepLocation location, SteppingResult result) {

        }
    }

    /// Records' outputs at an element.
    ///
    /// @param outputs    Each record's output, by record key.
    /// @param inputs     Each record's input at the element (null where the step gave none), by record key.
    /// @param stopped    True if the call's time ran out before every record was stepped.
    /// @param passedOver How many records stepped a source type group's pipeline passed over, left out of them.
    record Outputs(Map<String, String> outputs, Map<String, String> inputs, boolean stopped, int passedOver) {

        /// Outputs with no record passed over.
        ///
        /// @param outputs Each record's output, by record key.
        /// @param inputs  Each record's input at the element (null where the step gave none), by record key.
        /// @param stopped True if the call's time ran out before every record was stepped.
        Outputs(final Map<String, String> outputs, final Map<String, String> inputs, final boolean stopped) {
            this(outputs, inputs, stopped, 0);
        }

        /// Outputs whose inputs aren't known.
        ///
        /// @param outputs Each record's output, by record key.
        /// @param stopped True if the call's time ran out before every record was stepped.
        Outputs(final Map<String, String> outputs, final boolean stopped) {
            this(outputs, Map.of(), stopped);
        }
    }

    /// Records stepped at the locations given, in sessions a call made again carries on in.
    ///
    /// @param outputs     The outputs and inputs by record key, and whether the call's time ran out first.
    /// @param stepped     How many of the locations, from the first, were stepped (found or not).
    /// @param notReached  The location whose step the call's time ran out in, with how far Stroom's capture had got
    ///                    ([#notReached]); none where the time ran out between steps.
    /// @param sessionKept True if the stepping session of the stream the call stopped in is kept, so a call made
    ///                    again carries on in its capture.
    /// @param filled      How many of the streams' first records were stepped after their locations.
    record Located(Outputs outputs,
                   int stepped,
                   List<Map<String, Object>> notReached,
                   boolean sessionKept,
                   int filled) {

        /// Records stepped at the locations alone.
        ///
        /// @param outputs     The outputs and inputs by record key, and whether the call's time ran out first.
        /// @param stepped     How many of the locations, from the first, were stepped.
        /// @param notReached  The location whose step the call's time ran out in.
        /// @param sessionKept True if the stepping session of the stream the call stopped in is kept.
        Located(final Outputs outputs,
                final int stepped,
                final List<Map<String, Object>> notReached,
                final boolean sessionKept) {
            this(outputs, stepped, notReached, sessionKept, 0);
        }
    }

    // Where one stream's walk is.
    private static final class SpreadState {

        private final List<Spread.Step> steps = new ArrayList<>();
        private SteppingResult result;
        private boolean done;
        // The records stepped past, passed over by a group's pipeline.
        private int passedOver;
    }
}
