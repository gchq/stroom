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

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.query.api.ExpressionOperator;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// `reprocess_streams` - processes streams again through a pipeline under development, after changing it, at most
/// [ProcessorFilterWrites#MAX_REPROCESS_STREAMS] a call, one task a stream, up to
/// [ProcessorFilterWrites#buildMaxTasks()] at once.
///
/// A new filter on the pipeline selects the streams by id, made through Stroom's processor filter service as the
/// user, as the data browser's Process action makes one with the pipeline chosen; Stroom marks the pipeline's
/// earlier outputs for those streams deleted once the new ones are written. For an events (or records) or indexing
/// pipeline the user approves it in a form and it is created enabled; any other pipeline's filter is created
/// disabled, for the user to enable.
class ReprocessStreamsTool extends AbstractBuiltInTool {

    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String STREAM_IDS_ARG = "stream_ids";

    private final ProcessorFilterWrites filterWrites;
    private final ProcessingSources sources;
    private final ProcessingApprovals approvals;
    private final IndexingRuns indexingRuns;
    private final IndexTemplateAgreements agreements;
    private final SampleStreamTexts sampleStreamTexts;
    private final Consent consent;
    private final BuildPlan plan;
    private final BuildRecords buildRecords;
    // Indexing held while check_events fails its Events; none in tests that make the tool themselves.
    private Provider<IndexingHolds> holdsProvider;
    // Finds the filters outside the build that would take what the processing writes; none in tests that make the
    // tool themselves.
    private Provider<LegacyFilters> legacyFiltersProvider;
    // Dates the code processed; none in tests that make the tool themselves.
    private Provider<EventsFreshness> freshnessProvider;
    // Reads the cluster's index templates; none in tests that make the tool themselves.
    private Provider<ClusterTemplates> clusterTemplatesProvider;
    // Keeps the code an indexing pipeline last indexed with; none in tests that make the tool themselves.
    private Provider<IndexingCode> indexingCodeProvider;

    @Inject
    ReprocessStreamsTool(final ProcessorFilterWrites filterWrites,
                         final ProcessingSources sources,
                         final ProcessingApprovals approvals,
                         final IndexingRuns indexingRuns,
                         final IndexTemplateAgreements agreements,
                         final SampleStreamTexts sampleStreamTexts,
                         final Consent consent,
                         final BuildPlan plan,
                         final BuildRecords buildRecords) {
        super(ToolName.REPROCESS_STREAMS);
        this.filterWrites = filterWrites;
        this.sources = sources;
        this.approvals = approvals;
        this.indexingRuns = indexingRuns;
        this.agreements = agreements;
        this.sampleStreamTexts = sampleStreamTexts;
        this.consent = consent;
        this.plan = plan;
        this.buildRecords = buildRecords;
    }

    /// @param legacyFilters Finds the filters outside the build that would take what the processing writes into a
    ///                      feed: named in the approval's details, never changed.
    @Inject
    void setLegacyFilters(final Provider<LegacyFilters> legacyFilters) {
        this.legacyFiltersProvider = legacyFilters;
    }

    /// @param holds Holds indexing while check_events reports `ok: false` for the Events it would index.
    @Inject
    void setHolds(final Provider<IndexingHolds> holds) {
        this.holdsProvider = holds;
    }

    /// @param freshness Dates the code processed, for telling old Events from current ones.
    @Inject
    void setFreshness(final Provider<EventsFreshness> freshness) {
        this.freshnessProvider = freshness;
    }

    /// Where the cluster's index templates are read (set by injection; none in tests that make the tool
    /// themselves, where no template is read).
    ///
    /// @param clusterTemplates Reads which template applies to an index on its cluster.
    @Inject
    void setClusterTemplates(final Provider<ClusterTemplates> clusterTemplates) {
        this.clusterTemplatesProvider = clusterTemplates;
    }

    /// @param indexingCode Keeps the code an indexing pipeline last indexed with: what a reprocess writes its index
    ///                     with, so create_processor_filter's further runs add to it while that code is unchanged.
    @Inject
    void setIndexingCode(final Provider<IndexingCode> indexingCode) {
        this.indexingCodeProvider = indexingCode;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.REPROCESS_STREAMS.id())
                             + "Process streams again through a pipeline under development, after changing it and "
                             + "stepping it clean (its current code, as create_processor_filter needs). At "
                             + "most " + ProcessorFilterWrites.MAX_REPROCESS_STREAMS + " streams per call, one "
                             + "task a stream, several side by side. Stroom marks the pipeline's earlier outputs for "
                             + "these streams deleted once the new ones are written; pass the returned filter_id to "
                             + "wait_for_processing so only the new outputs count. An events (or records) or "
                             + "indexing pipeline: the user approves it in a form, then its filter is created "
                             + "enabled and processing starts (for Elasticsearch indexing the approval also "
                             + "confirms the index template is applied on the cluster; an index the pipeline wrote "
                             + "to before gets a drop_first reply ahead of the approval, the user dropping it, "
                             + "except a build's own Lucene index, emptied once approved, its shards deleted; an "
                             + "Elasticsearch index said dropped is checked again, index_exists if it still holds "
                             + "documents). Any "
                             + "other pipeline (CEF output, reference data): the filter is created disabled, for "
                             + "the user to enable. Promoted pipelines are refused by the write guard: reprocessing "
                             + "production data is the user's.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(PIPELINE_UUID_ARG, "A pipeline the agent built, after a change.")
                        .addProperty(STREAM_IDS_ARG, nonEmptyStreamIdsSchema("Streams it already processed, to process "
                                                                       + "again."))
                        .addStringProperty(CreateProcessorFilterTool.SOURCE_PIPELINE_UUID_ARG,
                                CreateProcessorFilterTool.SOURCE_PIPELINE_DESCRIPTION)
                        .addBooleanProperty(CreateProcessorFilterTool.INDEX_DROPPED_ARG,
                                CreateProcessorFilterTool.INDEX_DROPPED_DESCRIPTION)
                        .addBooleanProperty(CreateProcessorFilterTool.TEMPLATE_COMMITTED_BY_USER_ARG,
                                CreateProcessorFilterTool.TEMPLATE_COMMITTED_DESCRIPTION)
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
        // It creates a processor filter, which processes streams again.
        return false;
    }

    @Override
    public boolean confirmsItself() {
        // The user approves a filter that runs in a form; any other is made disabled, for them to enable.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .requires(AppPermission.MANAGE_PROCESSORS_PERMISSION)
                .unlockedBy(AppPermission.VIEW_DATA_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("Only for a pipeline in a build. Emptying a build's own Lucene index needs the Manage Index "
                      + "Shards permission. Reading why Elasticsearch refused earlier runs (their Error streams) "
                      + "needs the View Data permission: without it, the index is taken to hold what they sent.")
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            final Map<String, Object> result = reprocess(call, context);
            return UserActionEntries.withActions(JsonResults.of(result), result);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final PipelineUnreadableException e) {
            return JsonResults.refused(e.getMessage());
        }
    }

    private Map<String, Object> reprocess(final ToolCall call, final ToolCallContext context) {
        final String pipelineUuid = stringArg(call, PIPELINE_UUID_ARG);
        if (pipelineUuid == null) {
            throw new ToolRefusal("Give pipeline_uuid: a pipeline the agent built, after a change.");
        }
        PipelineDoc pipeline = filterWrites.managedPipeline(context.session(), pipelineUuid);
        final DocRef ref = ProcessorFilterWrites.ref(pipeline);
        final List<Long> streamIds = StartOnboardingTool.streamIds(call, STREAM_IDS_ARG);
        final int limit = ProcessorFilterWrites.MAX_REPROCESS_STREAMS;
        if (streamIds.isEmpty() || streamIds.size() > limit) {
            throw new ToolRefusal("Give 1 to " + limit + " streams per call; order more once these finish");
        }
        final Set<Long> done = Set.copyOf(filterWrites.alreadyProcessed(ref, streamIds));
        final List<Long> fresh = streamIds.stream().filter(id -> !done.contains(id)).toList();
        if (!fresh.isEmpty()) {
            throw new ToolRefusal("Stream(s) " + ToolText.repr(fresh) + " have not been processed by '"
                                  + pipeline.getName() + "': use create_processor_filter");
        }
        // As create_processor_filter: reprocessing is of code proved first (otherwise streams could be reprocessed
        // through code never stepped).
        final BuildRecords.Passed clean = CreateProcessorFilterTool.steppedClean(buildRecords, ref);
        if (!clean.passed()) {
            throw new ToolRefusal("Pipeline '" + pipeline.getName() + "' has no clean step of its current code "
                                  + "recorded: step_sample (or step_records) over the streams until the verdict is "
                                  + "clean, then reprocess. A change to its XSLT or converter since the last clean "
                                  + "step needs stepping again." + clean.said());
        }
        // As create_processor_filter: not while check_events reports ok: false for the Events it would index.
        if (holdsProvider != null) {
            holdsProvider.get().heldRun(ref, streamIds).ifPresent(held -> {
                throw new ToolRefusal(held);
            });
        }
        final Map<String, Object> destination = agreements.elasticDestination(pipelineUuid).orElse(null);
        final List<ProcessorFilter> filters = filterWrites.filters(ref);
        // A production Elasticsearch index is refused first, before the drop_first round could name it (otherwise a
        // build's copy of a promoted pipeline could be offered the drop of the production index).
        if (destination != null) {
            final boolean firstRunOfNewVersion = filters.isEmpty()
                                                 && CreateProcessorFilterTool.newVersion(buildRecords, plan, ref);
            indexingRuns.refuseUnsafeIndex(pipeline, destination, firstRunOfNewVersion);
        }
        final Optional<OutputFeeds.OutputFeed> output = sources.buildFeedsOnly(ref, streamIds, null);
        // A build's indexing pipeline indexes into the build's test index, never a production one.
        final List<BuildTestIndexes.TestIndex> testIndexes = sources.buildIndexesOnly(ref);
        final ProcessingSources.EventsSource source = sources.eventsSource(call, context, pipeline,
                stringArg(call, CreateProcessorFilterTool.SOURCE_PIPELINE_UUID_ARG), streamIds,
                ProcessorFilters.EVENTS);
        final int maxTasks = filterWrites.buildMaxTasks();
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("pipeline", pipeline.getName());
        // Where the output goes first, as create_processor_filter's form: a form too long is cut from its last
        // details. The task limit is a build's own, never the user's to decide, so it isn't said.
        testIndexes.forEach(test -> details.put("indexes into", "test index " + test.name() + " in the build, not "
                                                                + "the production index " + test.productionName()));
        details.put("streams", streamIds);
        // Filters outside the build that would take what this processing writes into a feed: the user's to change or
        // not, in Stroom.
        final List<String> legacy = legacyFiltersProvider == null
                ? List.of()
                : legacyFiltersProvider.get().saidFor(context.links(), ref, streamIds, null,
                        output.map(OutputFeeds.OutputFeed::name).orElse(null));
        if (!legacy.isEmpty()) {
            details.put(CreateProcessorFilterTool.LEGACY_FILTERS, new Consent.Listed(legacy));
        }
        if (source.pipeline() != null) {
            details.put("only Events from pipeline", source.pipeline().getName());
        }
        details.put("earlier outputs", "superseded: Stroom marks them deleted once the new ones are written");
        ExpressionOperator expression = ProcessorFilterWrites.anyOf(streamIds);
        if (source.pipeline() != null) {
            expression = ProcessorFilterWrites.allOf(List.of(expression,
                    ProcessorFilterWrites.pipelineTerm(source.pipeline())));
        }
        if (destination != null) {
            final ProcessingApprovals.Committed committed = approvals.committed(call, context, pipeline, destination,
                    ToolName.REPROCESS_STREAMS.id(), ToolArgs.flag(call,
                            CreateProcessorFilterTool.TEMPLATE_COMMITTED_BY_USER_ARG));
            details.put(ProcessingApprovals.INDEX_TEMPLATE, committed.text());
            pipeline = committed.pipeline();
            // As create_processor_filter: not while no template matching the index is on the cluster.
            if (clusterTemplatesProvider != null) {
                clusterTemplatesProvider.get().refuseWithoutTemplate(pipeline, destination,
                        ToolName.REPROCESS_STREAMS.id());
            }
        }
        // Stroom's purgeOnReprocess does not apply to a second filter on the same streams, nor does it remove a Lucene
        // index's documents (an index would hold each event twice after its indexing XSLT was fixed and the stream
        // reprocessed), and the tools have no Elasticsearch access: the index is dropped first and starts fresh.
        final DocRef lucene = indexingRuns.luceneIndex(pipelineUuid).orElse(null);
        final IndexingRuns.FreshIndex freshIndex = indexingRuns.freshIndex(pipeline, destination, lucene, filters);
        final boolean runs = approvals.reprocessRuns(pipelineUuid);
        final boolean clear = freshIndex.empty() && runs;
        details.putAll(freshIndex.details());
        // Reprocessing an events or indexing pipeline while it is developed in a build runs once the user approves it;
        // every other filter is made disabled, for the user to enable.
        if (!runs) {
            recordCode(pipelineUuid);
            final ProcessorFilter created = filterWrites.createFilter(ref, expression,
                    ProcessorFilterWrites.DEFAULT_PRIORITY, maxTasks, null, false);
            final Map<String, Object> result = result(created, pipeline, streamIds, maxTasks, false);
            result.putAll(ProcessingApprovals.forTheUser(context.links(), ref, created.getId(), details,
                    ProcessingApprovals.beforeActions(context.links(), pipeline, destination, lucene, details)));
            return plan.nextFor(context, ref, result);
        }
        if (details.containsKey(IndexingRuns.ALREADY_INDEXED)
            && !ToolArgs.flag(call, CreateProcessorFilterTool.INDEX_DROPPED_ARG)) {
            return plan.nextFor(context, ref, ProcessingApprovals.dropFirst(context.links(), pipeline, destination,
                    lucene, details, ToolName.REPROCESS_STREAMS.id()));
        }
        final Optional<Map<String, Object>> stillThere = CreateProcessorFilterTool.stillHoldsDocuments(indexingRuns,
                call, pipeline, destination, details, ToolName.REPROCESS_STREAMS.id());
        if (stillThere.isPresent()) {
            return plan.nextFor(context, ref, stillThere.get());
        }
        // The action on its first line, the form's message in Stroom AI's chat; what to know on the next, shown in the
        // chat above the form with the details.
        final List<String> notes = new ArrayList<>();
        final List<String> verified = verifiedIndexingBesides(ref);
        if (!verified.isEmpty()) {
            notes.add("Until the new Events are indexed, searches of the build's index won't show these streams' "
                      + "events.");
        }
        if (details.containsKey(IndexingRuns.ALREADY_INDEXED)) {
            notes.add("Approve only once the index is dropped, as said below.");
        }
        final String summary = "Create processor filter and reprocess " + streamIds.size() + " stream(s) with '"
                               + pipeline.getName() + "'" + (notes.isEmpty()
                ? ""
                : "\n" + String.join(" ", notes));
        consent.require(call, context.formTitled("Reprocess streams"),
                Consent.Request.approval(ToolName.REPROCESS_STREAMS.id(), summary,
                details).withDocuments(ref,
                source.pipeline()));
        if (clear) {
            indexingRuns.deleteIndexShards(lucene.getUuid());
        }
        recordCode(pipelineUuid);
        final ProcessorFilter created = filterWrites.createFilter(ref, expression,
                ProcessorFilterWrites.DEFAULT_PRIORITY, maxTasks, null, true);
        if ((destination != null || lucene != null) && indexingCodeProvider != null) {
            indexingCodeProvider.get().record(pipeline);
        }
        final Map<String, Object> result = result(created, pipeline, streamIds, maxTasks, true);
        result.put("hint", "wait_for_processing with filter_id=" + created.getId() + " so only this run's outputs "
                           + "count." + reindexHint(verified, runningIndexing(ref)));
        return plan.nextFor(context, ref, result);
    }

    // The code about to be processed, recorded in the pipeline's build record entry before processing writes Events:
    // its digest, dated by the code's latest save when new or changed and kept while it stays the same (never the
    // time of this call), so a later save that changes no code leaves the Events current. After every gate and
    // form, just before the filter is made.
    private void recordCode(final String pipelineUuid) {
        if (freshnessProvider != null) {
            freshnessProvider.get().recordCodeChange(pipelineUuid);
        }
    }

    // The build's other pipelines verified as indexing, or none (a hint only: the plan's next step still says
    // what indexing needs).
    private List<String> verifiedIndexingBesides(final DocRef ref) {
        try {
            return buildRecords.verifiedIndexingBesides(ref);
        } catch (final RuntimeException e) {
            return List.of();
        }
    }

    // The build's enabled indexing filters reading this pipeline's Events by what they are, not stream ids; none
    // when they can't be read.
    private List<String> runningIndexing(final DocRef ref) {
        try {
            return holdsProvider == null
                    ? List.of()
                    : holdsProvider.get().runningIndexing(ref);
        } catch (final RuntimeException e) {
            return List.of();
        }
    }

    // An Events reprocess leaves a verified index without the new Events (the plan would still say indexed, over an
    // index of the Events the reprocess replaced), and its documents of the replaced Events out of every search: a
    // search looks up each hit's stream, and the reprocess deletes the Events it replaces (so a search of the index
    // finds nothing after a reprocess, with no reason the agent can see). An indexing filter reading this pipeline's
    // Events by what they are (made before a build's indexing took stream ids only) indexes the new Events itself as
    // they are written: the hint then says so, rather than to index them.
    private static String reindexHint(final List<String> verified, final List<String> running) {
        if (!running.isEmpty()) {
            return " Enabled " + String.join(", ", running) + " " + (running.size() == 1
                    ? "reads"
                    : "read") + " this pipeline's Events by their pipeline, not by stream id, so the new Events "
                   + "are indexed as they are written, with no create_processor_filter for them. The index also "
                   + "keeps the documents of the Events this replaces; searches don't show those, as a search looks "
                   + "up each hit's stream and reprocessing deletes the Events it replaces.";
        }
        if (verified.isEmpty()) {
            return "";
        }
        return " The build's index (verified through " + String.join(", ", verified) + ") holds the Events this "
               + "replaces, and searches won't show them from now on: a search looks up each hit's stream, and "
               + "reprocessing deletes the Events it replaces. So a search of the index finding none of these "
               + "events is expected, not a broken index or query. Once processing finishes, offer the user to "
               + "index the new Events (the plan's next step: create_processor_filter on the indexing pipeline "
               + "with the new Events stream ids, dropping the index first, then wait_for_processing and "
               + "verify_index).";
    }

    private static Map<String, Object> result(final ProcessorFilter created,
                                              final PipelineDoc pipeline,
                                              final List<Long> streamIds,
                                              final int maxTasks,
                                              final boolean enabled) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("filter_id", created.getId());
        result.put("pipeline", pipeline.getName());
        result.put("streams", streamIds);
        result.put("max_tasks", maxTasks);
        result.put("enabled", enabled);
        return result;
    }
}
