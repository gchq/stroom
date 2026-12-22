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
import stroom.ai.impl.tools.sample.FeedSampling;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.meta.shared.MetaFields;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/// `create_processor_filter` - creates a processor filter for Stroom to process streams through a pipeline in a build:
/// the sample stream ids, or a feed's streams.
///
/// For an events (or records) or indexing pipeline the user approves it in a form, then it is created enabled and
/// processing starts; any other pipeline's filter is created disabled, for the user to enable. The filter is made
/// through Stroom's processor filter service as the user (Manage Processors, and View on the pipeline), as the data
/// browser's Process action makes one.
class CreateProcessorFilterTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CreateProcessorFilterTool.class);

    /// The approval's detail naming the filters outside the build that would take what the processing writes.
    static final String LEGACY_FILTERS = "filters outside the build taking this output";
    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String STREAM_IDS_ARG = "stream_ids";
    static final String FEED_ARG = "feed";
    static final String STREAM_TYPE_ARG = "stream_type";
    static final String CREATED_AFTER_ARG = "created_after";
    static final String CREATED_BEFORE_ARG = "created_before";
    static final String PRIORITY_ARG = "priority";
    static final String SOURCE_PIPELINE_UUID_ARG = "source_pipeline_uuid";
    static final String INDEX_DROPPED_ARG = "index_dropped";
    static final String TEMPLATE_COMMITTED_BY_USER_ARG = "template_committed_by_user";

    /// The source pipeline's argument, as both processing tools describe it.
    static final String SOURCE_PIPELINE_DESCRIPTION = "Indexing pipelines reading Events: the events pipeline that "
                                                      + "produced them (one the agent built, or another with the "
                                                      + "user's confirmation). The filter only selects Events from "
                                                      + "exactly that pipeline.";
    /// The template-committed argument.
    static final String TEMPLATE_COMMITTED_DESCRIPTION = "Elasticsearch: true only when the user says an index "
                                                         + "template of their own is already committed to the "
                                                         + "cluster for this index, and wants to go on without "
                                                         + "agreeing one here. They confirm it in a form; it is then "
                                                         + "kept with the pipeline in place of an agreed one.";
    /// The index-dropped argument.
    static final String INDEX_DROPPED_DESCRIPTION = "From an earlier drop_first or index_exists reply: true once the "
                                                    + "user says the index has been dropped (or its shards deleted). "
                                                    + "An Elasticsearch index is checked again: one still holding "
                                                    + "documents gets index_exists.";

    /// What a feed scope's form and reply say of its window.
    static final String FEED_WINDOW = "Only the streams created in this window are processed; streams arriving later "
                                      + "are not processed until the build is promoted.";

    private static final int MIN_PRIORITY = 1;
    private static final int MAX_PRIORITY = 100;

    private final ProcessorFilterWrites filterWrites;
    private final ProcessingSources sources;
    private final ProcessingApprovals approvals;
    private final IndexingRuns indexingRuns;
    private final IndexTemplateAgreements agreements;
    private final PipelineOutputs pipelineOutputs;
    private final PipelineShapes pipelineShapes;
    private final SampleStreamTexts sampleStreamTexts;
    private final BuildRecords buildRecords;
    private final Consent consent;
    private final BuildPlan plan;
    // A build indexed one index per feed; none in tests that make the tool themselves.
    private Provider<FeedIndexes> feedIndexesProvider;
    // Reads the cluster's index templates; none in tests that make the tool themselves.
    private Provider<ClusterTemplates> clusterTemplatesProvider;
    // Indexing held while check_events fails its Events; none in tests that make the tool themselves.
    private Provider<IndexingHolds> holdsProvider;
    // Finds the filters outside the build that would take what the processing writes; none in tests that make the
    // tool themselves.
    private Provider<LegacyFilters> legacyFiltersProvider;
    // Dates the code processed; none in tests that make the tool themselves.
    private Provider<EventsFreshness> freshnessProvider;
    // The code an indexing pipeline last indexed with; none in tests that make the tool themselves (a further run
    // then starts its index fresh).
    private Provider<IndexingCode> indexingCodeProvider;
    // The build's survey docs, whose window a feed scope may not start before; none in tests that make the tool
    // themselves.
    private Provider<SurveyDocuments> surveyDocumentsProvider;
    // The time now, which a feed scope's window ends at unless the call says otherwise.
    private LongSupplier clockMs = System::currentTimeMillis;

    @Inject
    CreateProcessorFilterTool(final ProcessorFilterWrites filterWrites,
                              final ProcessingSources sources,
                              final ProcessingApprovals approvals,
                              final IndexingRuns indexingRuns,
                              final IndexTemplateAgreements agreements,
                              final PipelineOutputs pipelineOutputs,
                              final PipelineShapes pipelineShapes,
                              final SampleStreamTexts sampleStreamTexts,
                              final BuildRecords buildRecords,
                              final Consent consent,
                              final BuildPlan plan) {
        super(ToolName.CREATE_PROCESSOR_FILTER);
        this.filterWrites = filterWrites;
        this.sources = sources;
        this.approvals = approvals;
        this.indexingRuns = indexingRuns;
        this.agreements = agreements;
        this.pipelineOutputs = pipelineOutputs;
        this.pipelineShapes = pipelineShapes;
        this.sampleStreamTexts = sampleStreamTexts;
        this.buildRecords = buildRecords;
        this.consent = consent;
        this.plan = plan;
    }

    /// Where a build of one index per feed is read (set by injection; none in tests that make the tool
    /// themselves).
    ///
    /// @param feedIndexes The build's per-feed indexing.
    @Inject
    void setFeedIndexes(final Provider<FeedIndexes> feedIndexes) {
        this.feedIndexesProvider = feedIndexes;
    }

    /// Where the cluster's index templates are read (set by injection; none in tests that make the tool
    /// themselves).
    ///
    /// @param clusterTemplates Reads which template applies to an index on its cluster.
    @Inject
    void setClusterTemplates(final Provider<ClusterTemplates> clusterTemplates) {
        this.clusterTemplatesProvider = clusterTemplates;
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

    /// @param indexingCode Keeps the code an indexing pipeline last indexed with, so a further run adds to its index
    ///                     while that code is unchanged.
    @Inject
    void setIndexingCode(final Provider<IndexingCode> indexingCode) {
        this.indexingCodeProvider = indexingCode;
    }

    /// @param surveyDocuments Reads a build's survey of a feed, whose window of time a feed scope may not start
    ///                        before.
    @Inject
    void setSurveyDocuments(final Provider<SurveyDocuments> surveyDocuments) {
        this.surveyDocumentsProvider = surveyDocuments;
    }

    /// @param clockMs The time now, for tests: a feed scope's window ends at it unless the call says otherwise.
    void setClock(final LongSupplier clockMs) {
        this.clockMs = clockMs;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.CREATE_PROCESSOR_FILTER.id())
                             + "Create a processor filter for Stroom to process streams through the pipeline. Scope "
                             + "it to the sample stream ids, or to a feed's streams: for an events (or records) or "
                             + "indexing pipeline the user approves it in a form, then it is created enabled and "
                             + "processing starts. Any other pipeline (CEF output, reference data) is created "
                             + "disabled, for the user to enable in Stroom (the pipeline's Processors tab). A feed "
                             + "scope is a window of its history, created_after to created_before (now): it "
                             + "processes the streams created then and stops, at most "
                             + ProcessorFilterWrites.MAX_FEED_FILTER_TASKS + " tasks at a time; streams arriving "
                             + "later are processed once promoted. An indexing pipeline takes stream_ids only. "
                             + "Streams the pipeline already processed are refused: use reprocess_streams for those. "
                             + "An indexing pipeline's further run adds Events streams new to its index while its "
                             + "indexing code, index plan and template are unchanged since it last indexed. If they "
                             + "changed, or Events it indexed were superseded since (the translation processed "
                             + "their raw streams again), a drop_first reply comes before the approval, saying why "
                             + "and what the cluster admin drops (a build's own Lucene index is emptied, its shards "
                             + "deleted, with no such step). The sample's first run into an Elasticsearch index "
                             + "that already exists holding documents (made by something else) gets an "
                             + "index_exists reply before anything is asked or processed: not a translation "
                             + "problem; the cluster admin drops it or the user chooses another name. An index name "
                             + "a pipeline or Elastic Index doc outside the build writes to or names is production's: "
                             + "refused before anything is asked, never dropped. An indexing "
                             + "pipeline reading Events needs "
                             + "source_pipeline_uuid, and its filter only selects Events from exactly that events "
                             + "pipeline. For an Elasticsearch indexing pipeline, the index template for its "
                             + "destination index must have been agreed with the user (propose_index_template, "
                             + "check_index_template); the user enables the filter only once it is committed to the "
                             + "cluster, so the index is created with it. A translation pipeline processes the "
                             + "build's own feeds, or the existing feeds the build works from (start_build feeds=): "
                             + "those streams are processed where they are, and their Events go to a test feed the "
                             + "server makes in the build (output_feed in the reply; promotion leaves it in the "
                             + "workspace). Sample filters run one task a stream, several streams side by side. A "
                             + "disabled filter: give the user the reply's pipeline_link and what enabling does; "
                             + "once they say it is enabled, wait_for_processing. An enabled one: "
                             + "wait_for_processing with its filter_id.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(PIPELINE_UUID_ARG, "A pipeline the agent created.")
                        .addProperty(STREAM_IDS_ARG, streamIdsSchema("Process exactly these streams (the "
                                                                       + "sample). Left out with feed: the "
                                                                       + "build's survey sample (its streams, or "
                                                                       + "its period as a feed scope)."))
                        .addStringProperty(FEED_ARG, "Or process a whole feed's streams of stream_type.")
                        .addStringProperty(STREAM_TYPE_ARG, "Stream type to process with a feed scope. Left out: "
                                                            + "Events for a pipeline that indexes Events, else the "
                                                            + "feed's own (Raw Events, Raw Reference, ...).")
                        .addStringProperty(CREATED_AFTER_ARG, "With a feed scope: the window's start, an ISO time. "
                                                              + "Required for a feed scope; refused if the window "
                                                              + "holds none of the feed's streams, or starts before "
                                                              + "the window the build's survey of the feed read. To "
                                                              + "process the sample, give stream_ids instead.")
                        .addStringProperty(CREATED_BEFORE_ARG, "With a feed scope: the window's end, an ISO time "
                                                               + "no later than now. Left out: now.")
                        .addIntegerProperty(PRIORITY_ARG, "The filter's priority (" + MIN_PRIORITY + " to "
                                                          + MAX_PRIORITY + "; default "
                                                          + ProcessorFilterWrites.DEFAULT_PRIORITY + ").")
                        .addStringProperty(SOURCE_PIPELINE_UUID_ARG, SOURCE_PIPELINE_DESCRIPTION)
                        .addBooleanProperty(INDEX_DROPPED_ARG, INDEX_DROPPED_DESCRIPTION)
                        .addBooleanProperty(TEMPLATE_COMMITTED_BY_USER_ARG, TEMPLATE_COMMITTED_DESCRIPTION)
                        .required(PIPELINE_UUID_ARG)
                        .build())
                .build();
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.PROCESSING;
    }

    @Override
    public boolean isReadOnly() {
        // It creates a processor filter, which processes streams.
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
            final Map<String, Object> result = create(call, context);
            return UserActionEntries.withActions(JsonResults.of(result), result);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final PipelineUnreadableException e) {
            return JsonResults.refused(e.getMessage());
        }
    }

    private Map<String, Object> create(final ToolCall call, final ToolCallContext context) {
        final String pipelineUuid = stringArg(call, PIPELINE_UUID_ARG);
        if (pipelineUuid == null) {
            throw new ToolRefusal("Give pipeline_uuid: a pipeline the agent created.");
        }
        PipelineDoc pipeline = filterWrites.managedPipeline(context.session(), pipelineUuid);
        final DocRef ref = ProcessorFilterWrites.ref(pipeline);
        final List<Long> givenIds = StartOnboardingTool.streamIds(call, STREAM_IDS_ARG);
        final String givenFeed = stringArg(call, FEED_ARG);
        // Neither given: the build's whole survey sample, where it has one.
        final Optional<BuildSample> sample = givenIds.isEmpty() && givenFeed == null && !indexesEvents(pipelineUuid)
                ? buildSample(ref)
                : Optional.empty();
        final List<Long> streamIds = sample.map(BuildSample::streamIds).orElse(givenIds);
        final String feed = sample.isPresent()
                ? sample.get().feed()
                : givenFeed;
        final String createdAfter = sample.isPresent()
                ? sample.get().createdAfter()
                : stringArg(call, CREATED_AFTER_ARG);
        final String createdBefore = sample.isPresent()
                ? sample.get().createdBefore()
                : stringArg(call, CREATED_BEFORE_ARG);
        if (streamIds.isEmpty() && feed == null) {
            throw new ToolRefusal(indexesEvents(pipelineUuid)
                    ? "Give stream_ids: the Events streams to index"
                    : "Give stream_ids (the streams to process) or feed: the pipeline's build has no survey sample "
                      + "to process instead");
        }
        if (!streamIds.isEmpty() && feed != null) {
            throw new ToolRefusal("Give either stream_ids (the sample) or feed, not both");
        }
        if (feed != null && indexesEvents(pipelineUuid)) {
            // An index in a build holds the Events streams it was given, and only promotion makes a filter that goes on
            // taking what arrives.
            throw new ToolRefusal("An indexing pipeline in a build takes stream_ids only, not a feed: give the "
                                  + "Events streams to index (wait_for_processing lists those the events pipeline "
                                  + "wrote; stream_meta finds others), at most a page at a time. Events written "
                                  + "later are indexed once the build is promoted.");
        }
        final int priority = priority(call);
        final BuildRecords.Passed clean = steppedClean(buildRecords, ref);
        if (!clean.passed()) {
            throw new ToolRefusal("Pipeline '" + pipeline.getName() + "' has no clean step of its current code "
                                  + "recorded: step_sample (or step_records) over the sample streams until the "
                                  + "verdict is clean, then process. A change to its XSLT or converter since the "
                                  + "last clean step needs stepping again." + clean.said());
        }
        // Not while check_events reports ok: false for the Events it would index.
        if (holdsProvider != null) {
            holdsProvider.get().heldRun(ref, streamIds).ifPresent(held -> {
                throw new ToolRefusal(held);
            });
        }
        final Optional<String> uncovered = plan.buildOf(ref).flatMap(build -> plan.uncovered(build, streamIds));
        if (uncovered.isPresent()) {
            throw new ToolRefusal(uncovered.get());
        }
        if (feedIndexesProvider != null) {
            // One index per feed, as the user chose: an indexing pipeline processes only its own feed's Events.
            plan.buildOf(ref).ifPresent(build -> feedIndexesProvider.get().refuseOtherFeeds(build, pipelineUuid,
                    streamIds));
        }
        final Map<String, Object> destination = agreements.elasticDestination(pipelineUuid).orElse(null);
        final List<ProcessorFilter> filters = filterWrites.filters(ref);
        // A production Elasticsearch index is refused before anything is looked up, asked, made or processed, whatever
        // the pipeline and against every index doc, the build's own included: a build's copy of a promoted pipeline,
        // under the same names, with an Elastic Index doc of the build's for the same index, would otherwise have the
        // user asked to drop the production index.
        if (destination != null) {
            indexingRuns.refuseUnsafeIndex(pipeline, destination, filters.isEmpty() && newVersion(ref));
        }
        final Optional<OutputFeeds.OutputFeed> output = sources.buildFeedsOnly(ref, streamIds, feed);
        // A build's indexing pipeline indexes into the build's test index, never a production one.
        final List<BuildTestIndexes.TestIndex> testIndexes = sources.buildIndexesOnly(ref);
        if (feed != null && createdAfter == null) {
            throw new ToolRefusal("A feed-wide filter needs created_after, so it does not reprocess the feed's "
                                  + "history");
        }
        if (feed == null && createdBefore != null) {
            throw new ToolRefusal("created_before bounds a feed scope's window: stream_ids select their streams "
                                  + "already");
        }
        String streamType = stringArg(call, STREAM_TYPE_ARG);
        if (feed != null && streamType == null) {
            streamType = indexesEvents(pipelineUuid)
                    ? ProcessorFilters.EVENTS
                    : filterWrites.feedStreamType(feed);
        }
        final ProcessingSources.EventsSource source = sources.eventsSource(call, context, pipeline,
                stringArg(call, SOURCE_PIPELINE_UUID_ARG), streamIds, streamType);
        final Scope scope = streamIds.isEmpty()
                ? feedScope(ref, feed, streamType, createdAfter, createdBefore, source.pipeline(),
                        UserTimeZones.preference(context))
                : sampleScope(pipeline, streamIds);
        ExpressionOperator expression = scope.expression();
        String said = scope.said();
        if (source.pipeline() != null) {
            expression = ProcessorFilterWrites.allOf(List.of(expression,
                    ProcessorFilterWrites.pipelineTerm(source.pipeline())));
            said += ", only Events from pipeline '" + source.pipeline().getName() + "'";
        }
        if (feed != null) {
            ProcessorFilterWrites.refuseDuplicate(filters, expression, scope.minMs(), scope.maxMs(),
                    UserTimeZones.preference(context));
        }
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("pipeline", pipeline.getName());
        // Where the output goes first, after the pipeline: a form too long is cut from its last details (otherwise the
        // destination could be cut from a create_processor_filter form, the user asked to agree without it).
        // Plain words for the user (not "have the agent create_feed test_feed=true"): what declining is for, not how
        // the agent does it.
        output.ifPresent(feedOut -> details.put("events go to", "test feed " + feedOut.name() + " in the build (to "
                                                                + "use another name, decline and say which)"));
        testIndexes.forEach(test -> details.put("indexes into", "test index " + test.name() + " in the build, not "
                                                                + "the production index " + test.productionName()));
        // Filters outside the build that would take what this processing writes into a feed: said before the rest, as
        // the user's to change or not, in Stroom.
        final List<String> legacy = legacyFiltersProvider == null
                ? List.of()
                : legacyFiltersProvider.get().saidFor(context.links(), ref, streamIds, feed,
                        output.map(OutputFeeds.OutputFeed::name).orElse(null));
        if (!legacy.isEmpty()) {
            details.put(LEGACY_FILTERS, new Consent.Listed(legacy));
        }
        if (pipelineOutputs.sendsToKafka(pipelineUuid)) {
            // Stepping sends nothing; processing does: the destination (ArcSight, say) receives these records.
            details.put("sends", "each processed Event as a Kafka record, through the pipeline's KafkaConfig: the "
                                 + "destination (ArcSight, say) receives them");
        }
        details.put("scope", said);
        sample.ifPresent(found -> details.put("sample", found.said()));
        if (scope.maxMs() != null) {
            details.put("window", FEED_WINDOW);
        }
        // Only when not what a filter the tools make has: the defaults say nothing the user decides.
        if (priority != ProcessorFilterWrites.DEFAULT_PRIORITY) {
            details.put("priority", priority);
        }
        if (scope.maxTasks() != filterWrites.buildMaxTasks()) {
            details.put("max tasks", scope.maxTasks() != 0
                    ? scope.maxTasks()
                    : "unlimited");
        }
        String existingNote = null;
        // The sample's first run into an Elasticsearch index: one already holding documents stops it here, before
        // anything is asked or processed (otherwise a data stream of the same name is found only by verify_index's
        // counts after indexing).
        if (destination != null && !streamIds.isEmpty() && filters.isEmpty()) {
            final Presence existing = indexingRuns.existingIndex(pipeline, destination);
            if (existing.holdsDocuments()) {
                return plan.nextFor(context, ref, ExistingIndexes.stop(pipeline, destination, existing,
                        ToolArgs.flag(call, INDEX_DROPPED_ARG), ToolName.CREATE_PROCESSOR_FILTER.id()));
            }
            existingNote = ExistingIndexes.note(existing, destination).orElse(null);
        }
        if (destination != null) {
            final ProcessingApprovals.Committed committed = approvals.committed(call, context, pipeline, destination,
                    ToolName.CREATE_PROCESSOR_FILTER.id(), ToolArgs.flag(call, TEMPLATE_COMMITTED_BY_USER_ARG));
            details.put(ProcessingApprovals.INDEX_TEMPLATE, committed.text());
            pipeline = committed.pipeline();
            if (clusterTemplatesProvider != null) {
                clusterTemplatesProvider.get().refuseWithoutTemplate(pipeline, destination,
                        ToolName.CREATE_PROCESSOR_FILTER.id());
            }
        }
        // After the template's condition, which the user must act on: a long note before it cut it from the form.
        if (existingNote != null) {
            details.put(ExistingIndexes.EXISTING_INDEX, existingNote);
        }
        // Events indexed into an index this pipeline already wrote to: new Events streams are added while its indexing
        // code is unchanged and none it indexed was superseded (a build's indexing takes stream ids only, so more
        // Events come by further runs); otherwise the index starts fresh, dropped first. The streams it indexed before
        // were refused above (sampleScope).
        final DocRef lucene = indexingRuns.luceneIndex(pipelineUuid).orElse(null);
        boolean clear = false;
        if (!streamIds.isEmpty() && (destination != null || lucene != null) && !filters.isEmpty()) {
            final IndexingRuns.FreshIndex fresh = indexingRuns.furtherRun(pipeline, destination, lucene, filters,
                    streamIds, indexingCodeChanged(pipeline));
            details.putAll(fresh.details());
            clear = fresh.empty();
        }
        final Map<String, Object> common = new LinkedHashMap<>();
        common.put("pipeline", pipeline.getName());
        common.put("scope", said);
        sample.ifPresent(found -> common.put("sample", found.said()));
        if (scope.maxMs() != null) {
            common.put("window", FEED_WINDOW);
        }
        if (source.pipeline() != null) {
            common.put("events_from_pipeline", source.pipeline().getName());
        }
        output.ifPresent(feedOut -> {
            common.put("output_feed", feedOut.name());
            common.put("output_note", ProcessingApprovals.outputNote(feedOut));
        });
        if (!testIndexes.isEmpty()) {
            common.put("test_index", testIndexes.stream().map(BuildTestIndexes.TestIndex::toMap).toList());
            common.put("test_index_note", testIndexes.stream().map(BuildTestIndexes.TestIndex::said)
                    .collect(Collectors.joining(" ")));
        }
        final Run run = new Run(pipeline, ref, expression, priority, scope, destination, lucene, details, common,
                clear, streamIds);
        if (approvals.reprocessRuns(pipelineUuid)) {
            return approved(call, context, run);
        }
        // A pipeline that sends elsewhere (CEF to Kafka) or loads reference data: disabled, so there is no approval
        // form: enabling it in Stroom is the user's approval.
        recordCode(pipelineUuid);
        final ProcessorFilter created = filterWrites.createFilter(ref, expression, priority, scope.maxTasks(),
                scope.minMs(), scope.maxMs(), false);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("filter_id", created.getId());
        result.putAll(common);
        result.put("enabled", false);
        result.putAll(ProcessingApprovals.forTheUser(context.links(), ref, created.getId(), details,
                ProcessingApprovals.beforeActions(context.links(), pipeline, destination, lucene, details)));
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

    // The build's sample, or a feed's streams, through an events or indexing pipeline: processed once the user approves
    // it, rather than made disabled, which leaves it for the user to enable in Stroom and, in a build, has the agent
    // ask them to between its steps. Every such pipeline is in a build (managedPipeline).
    private Map<String, Object> approved(final ToolCall call, final ToolCallContext context, final Run run) {
        final Map<String, Object> details = run.details();
        if (details.containsKey(IndexingRuns.ALREADY_INDEXED) && !ToolArgs.flag(call, INDEX_DROPPED_ARG)) {
            return plan.nextFor(context, run.ref(), ProcessingApprovals.dropFirst(context.links(), run.pipeline(),
                    run.destination(), run.lucene(), details, ToolName.CREATE_PROCESSOR_FILTER.id()));
        }
        final Optional<Map<String, Object>> stillThere = stillHoldsDocuments(indexingRuns, call, run.pipeline(),
                run.destination(), details, ToolName.CREATE_PROCESSOR_FILTER.id());
        if (stillThere.isPresent()) {
            return plan.nextFor(context, run.ref(), stillThere.get());
        }
        // The action on its first line, the form's message in Stroom AI's chat; what it reads on the next, shown in the
        // chat above the form with the details.
        String summary = run.streamIds().isEmpty()
                ? "Create processor filter and process the feed with '" + run.pipeline().getName() + "'\nProcess "
                  + run.common().get("scope") + "."
                : "Create processor filter and process the sample with '" + run.pipeline().getName() + "'\nProcess "
                  + run.streamIds().size() + " sample stream(s).";
        if (details.containsKey(IndexingRuns.ALREADY_INDEXED)) {
            summary += " Approve only once the index is dropped, as said below.";
        }
        if (details.containsKey(ProcessingApprovals.INDEX_TEMPLATE)) {
            // The details say which: the template agreed here, or the user's own.
            summary += " Approve only once the index template is committed to the cluster, as said below.";
        }
        consent.require(call, context.formTitled("Start processing"),
                Consent.Request.approval(ToolName.CREATE_PROCESSOR_FILTER.id(), summary,
                details).withDocuments(run.ref()));
        if (run.clear()) {
            indexingRuns.deleteIndexShards(run.lucene().getUuid());
        }
        recordCode(run.ref().getUuid());
        final ProcessorFilter created = filterWrites.createFilter(run.ref(), run.expression(), run.priority(),
                run.scope().maxTasks(), run.scope().minMs(), run.scope().maxMs(), true);
        if ((run.destination() != null || run.lucene() != null) && indexingCodeProvider != null) {
            indexingCodeProvider.get().record(run.pipeline());
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("filter_id", created.getId());
        result.putAll(run.common());
        result.put("enabled", true);
        if (details.containsKey(IndexingRuns.ADDS)) {
            result.put("index_run", "added: these Events streams are new to the index, and its indexing code is "
                                    + "unchanged since this pipeline last indexed, so nothing was dropped");
        } else if (details.containsKey(IndexingRuns.WHY_FRESH)) {
            result.put("index_run", "started fresh: " + details.get(IndexingRuns.WHY_FRESH));
        }
        result.put("hint", "Processing has started: wait_for_processing with filter_id=" + created.getId() + "."
                           + (run.scope().maxMs() != null
                ? " " + FEED_WINDOW
                : ""));
        return plan.nextFor(context, run.ref(), result);
    }

    /// Where the user said an Elasticsearch index this pipeline wrote to was dropped (`index_dropped=true`), whether it
    /// still holds documents: checked rather than taken on trust, so its earlier documents are not mixed in.
    ///
    /// @param indexingRuns Looks the index up.
    /// @param call         The call.
    /// @param pipeline     The indexing pipeline.
    /// @param destination  Its Elasticsearch destination, or null.
    /// @param details      What the approval says, with what is already indexed.
    /// @param tool         The tool calling.
    /// @return The `index_exists` reply when it still holds documents; else empty.
    static Optional<Map<String, Object>> stillHoldsDocuments(final IndexingRuns indexingRuns,
                                                            final ToolCall call,
                                                            final PipelineDoc pipeline,
                                                            final Map<String, Object> destination,
                                                            final Map<String, Object> details,
                                                            final String tool) {
        if (destination == null || !details.containsKey(IndexingRuns.ALREADY_INDEXED)
            || !ToolArgs.flag(call, INDEX_DROPPED_ARG)) {
            return Optional.empty();
        }
        final Presence existing = indexingRuns.existingIndex(pipeline, destination);
        return existing.holdsDocuments()
                ? Optional.of(ExistingIndexes.stop(pipeline, destination, existing, true, tool))
                : Optional.empty();
    }

    // Exactly the sample's streams, unless the pipeline already processed any, or an enabled filter of it selects
    // them (it processes them: a second filter would process them twice).
    private Scope sampleScope(final PipelineDoc pipeline, final List<Long> streamIds) {
        final DocRef ref = ProcessorFilterWrites.ref(pipeline);
        final Map<Long, Integer> running = filterWrites.enabledSelecting(ref, streamIds);
        if (!running.isEmpty()) {
            final List<String> said = new ArrayList<>();
            running.forEach((stream, filter) -> said.add(stream + " (filter " + filter + ")"));
            throw new ToolRefusal("An enabled processor filter of pipeline '" + pipeline.getName() + "' already "
                                  + "selects stream(s) " + String.join(", ", said) + ": it processes them, so a "
                                  + "second filter would process them twice. wait_for_processing with that "
                                  + "filter_id; to process them again once done, reprocess_streams.");
        }
        final List<Long> done = filterWrites.alreadyProcessed(ref, streamIds);
        if (!done.isEmpty()) {
            throw new ToolRefusal("Pipeline '" + pipeline.getName() + "' has already processed stream(s) "
                                  + ToolText.repr(done) + ": use reprocess_streams (at most "
                                  + ProcessorFilterWrites.MAX_REPROCESS_STREAMS + " per call)");
        }
        return new Scope(ProcessorFilterWrites.anyOf(streamIds), "streams " + ToolText.repr(streamIds),
                filterWrites.buildMaxTasks(), null, null);
    }

    // A feed's streams of the type created in the window: from created_after to created_before, now when left out.
    private Scope feedScope(final DocRef pipeline,
                            final String feed,
                            final String streamType,
                            final String createdAfter,
                            final String createdBefore,
                            final DocRef source,
                            final ToolTimeZone zone) {
        final long given = ProcessorFilterWrites.isoMs(createdAfter);
        final long now = clockMs.getAsLong();
        final long until = createdBefore == null
                ? now
                : ProcessorFilterWrites.isoMs(createdBefore, CREATED_BEFORE_ARG);
        if (until > now) {
            throw new ToolRefusal("created_before (" + zone.dateTime(until) + ") is later than now: a build's feed "
                                  + "filter processes streams already in the feed, and stops. Streams arriving later "
                                  + "are processed once the build is promoted. Leave created_before out for now.");
        }
        refuseBeforeSurvey(pipeline, feed, given, until, zone);
        final ProcessorFilterWrites.FeedBounds bounds = filterWrites.feedBounds(pipeline, feed, streamType, given,
                until, createdBefore == null, zone);
        // With the source pipeline named (below), its Events are those meant, whatever feed they are in: no feed
        // condition.
        final List<ExpressionItem> children = new ArrayList<>();
        if (source == null) {
            children.add(filterWrites.feedTerm(feed));
        }
        children.add(ProcessorFilterWrites.term(MetaFields.FIELD_TYPE, streamType));
        final String said = source != null
                ? streamType + " streams created " + bounds.said()
                : "feed " + feed + " (" + streamType + ") streams created " + bounds.said();
        return new Scope(ProcessorFilterWrites.allOf(children), said, ProcessorFilterWrites.MAX_FEED_FILTER_TASKS,
                bounds.minMs(), bounds.maxMs());
    }

    // A build's feed scope starting before the window of time its survey of the feed read (otherwise, where the user
    // asked for the latest 48 hours only and the survey read them, the filter could start a month earlier, translating
    // 142 raw streams no one had surveyed). Its end may be later: streams arriving after the survey are the feed's
    // later ones. A survey with no window (a spread over the feed's life) or a window open at its start refuses
    // nothing.
    private void refuseBeforeSurvey(final DocRef pipeline,
                                    final String feed,
                                    final long fromMs,
                                    final long untilMs,
                                    final ToolTimeZone zone) {
        if (surveyDocumentsProvider == null) {
            return;
        }
        final String build = plan.buildOf(pipeline).orElse(null);
        if (build == null) {
            return;
        }
        final Map<String, Object> state;
        try {
            state = surveyDocumentsProvider.get().load(build, feed)
                    .map(record -> SurveyDoc.readState(record.text()))
                    .orElse(null);
        } catch (final RuntimeException e) {
            // A survey that can't be read says nothing of its window: the filter is judged as before.
            LOGGER.debug(() -> LogUtil.message("No survey of feed {} read for build {}: {}", feed, build,
                    e.getMessage()), e);
            return;
        }
        // The build's sample is the only stored copy of its period's ends: its record's, where it has one; the survey's
        // own window for a survey from before samples.
        final Optional<SurveySamples.Kept> sample = buildRecords.surveySample(build, feed).map(SurveySamples.Kept::of);
        final SurveyWindow window = sample.map(SurveySamples.Kept::window).orElse(null);
        final Instant surveyedFrom = sample.isPresent()
                ? NullSafe.get(window, SurveyWindow::fromMs, Instant::ofEpochMilli)
                : SurveyDoc.windowFrom(state).orElse(null);
        if (surveyedFrom == null || fromMs >= surveyedFrom.toEpochMilli()) {
            return;
        }
        final Optional<Instant> surveyedTo = sample.isPresent()
                ? Optional.ofNullable(NullSafe.get(window, SurveyWindow::toMs, Instant::ofEpochMilli))
                : SurveyDoc.windowTo(state);
        final String surveyed = "from " + zone.dateTime(surveyedFrom) + surveyedTo
                .map(to -> " to " + zone.dateTime(to))
                .orElse("");
        throw new ToolRefusal("This filter's window (from " + zone.dateTime(fromMs) + " to " + zone.dateTime(untilMs)
                              + ") starts before the window build '" + build + "' surveyed feed " + feed + " over ("
                              + surveyed + "): streams created before it were never surveyed, so kinds of event "
                              + "only they hold would go through the catch-all unseen. Start at the survey's start "
                              + "(created_after=" + zone.dateTime(surveyedFrom) + "), or survey the earlier streams "
                              + "first (survey_feed build=" + build + " feed=" + feed + " time_from="
                              + zone.dateTime(fromMs) + "). Nothing was processed.");
    }

    // Why the indexing pipeline's code isn't the code its index was last written with; taken as changed where it
    // can't be told.
    private Optional<String> indexingCodeChanged(final PipelineDoc pipeline) {
        if (indexingCodeProvider == null) {
            return Optional.of("the code this pipeline indexed with before isn't known");
        }
        return indexingCodeProvider.get().changedSince(pipeline);
    }

    // Whether a feed scope's default stream type is Events: the pipeline indexes them.
    // The build's survey sample as a filter's scope: a number of streams, or a period spread over, by their ids; a
    // period whose every stream is sampled, as a feed scope over its ends (no earlier than the window the survey
    // read). Empty for a pipeline in no build, or a build with no
    // sample; refused for a build with samples of several feeds, which are named.
    private Optional<BuildSample> buildSample(final DocRef ref) {
        final String build = plan.buildOf(ref).orElse(null);
        final Map<String, Map<String, Object>> samples = buildRecords.surveySamples(build);
        if (samples.isEmpty()) {
            return Optional.empty();
        }
        if (samples.size() > 1) {
            throw new ToolRefusal("Build '" + build + "' has survey samples of several feeds (" + String.join(", ",
                    samples.keySet()) + "): give stream_ids, or feed with created_after, for the one to process");
        }
        final Map.Entry<String, Map<String, Object>> only = samples.entrySet().iterator().next();
        final SurveySamples.Kept kept = SurveySamples.Kept.of(only.getValue());
        final String said = "the build's survey sample of feed " + only.getKey() + ": " + kept.said();
        if (SurveySamples.ALL.equals(kept.kind()) && kept.ids().isEmpty()) {
            // Every one of the feed's streams (a feed the build made, or one of few streams): the feed's, from its
            // first.
            return Optional.of(new BuildSample(List.of(), only.getKey(), FeedSampling.iso(0), null, said));
        }
        // A period spread over (more streams than the sample reads): exactly the streams sampled, not the feed over its
        // ends, most of whose streams the survey never read.
        if (SurveySamples.STREAMS.equals(kept.kind()) || SurveySamples.ALL.equals(kept.kind()) || kept.spread()) {
            if (kept.ids().isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new BuildSample(kept.ids(), null, null, null, said));
        }
        final SurveyWindow window = kept.window();
        if (window == null || window.fromMs() == null) {
            return Optional.empty();
        }
        // A window's start left out of it (the latest hours) is the millisecond after.
        final long from = window.fromExclusive()
                ? window.fromMs() + 1
                : window.fromMs();
        return Optional.of(new BuildSample(List.of(), only.getKey(), FeedSampling.iso(from), window.toMs() == null
                ? null
                : FeedSampling.iso(window.toMs()), said));
    }

    private boolean indexesEvents(final String pipelineUuid) {
        try {
            return "indexing".equals(pipelineShapes.shape(pipelineUuid).stage());
        } catch (final RuntimeException e) {
            return pipelineOutputs.isIndexing(pipelineUuid);
        }
    }

    /// @param buildRecords The builds' records.
    /// @param ref          A pipeline.
    /// @return Whether a clean step of its current code is recorded, and why it couldn't be told when a lookup
    /// failed (then not clean: code that can't be read can't be known to have stepped clean).
    static BuildRecords.Passed steppedClean(final BuildRecords buildRecords, final DocRef ref) {
        try {
            return buildRecords.steppedCleanCheck(ref);
        } catch (final RuntimeException e) {
            final String reason = NullSafe.nonBlankStringElse(e.getMessage(), e.getClass().getSimpleName());
            LOGGER.warn(() -> LogUtil.message("Unable to tell whether pipeline {} stepped clean: {}", ref.getUuid(),
                    reason), e);
            return new BuildRecords.Passed(false, reason);
        }
    }

    // Whether the pipeline is a new version of a promoted one (copy_pipeline, or create_pipeline version_of=).
    private boolean newVersion(final DocRef ref) {
        return newVersion(buildRecords, plan, ref);
    }

    /// @param buildRecords The builds' records.
    /// @param plan         Says which build a document is in.
    /// @param ref          A pipeline.
    /// @return Whether its build records it as a new version of a promoted pipeline (`version_of`).
    static boolean newVersion(final BuildRecords buildRecords, final BuildPlan plan, final DocRef ref) {
        return plan.buildOf(ref)
                .map(build -> buildRecords.entry(build, ref.getUuid()).get("version_of") != null)
                .orElse(false);
    }

    private int priority(final ToolCall call) {
        if (rawArg(call, PRIORITY_ARG) == null) {
            return ProcessorFilterWrites.DEFAULT_PRIORITY;
        }
        final Integer given = intArg(call, PRIORITY_ARG);
        if (given == null || given < MIN_PRIORITY || given > MAX_PRIORITY) {
            throw new ToolRefusal("priority is a whole number from " + MIN_PRIORITY + " to " + MAX_PRIORITY);
        }
        return given;
    }


    // --------------------------------------------------------------------------------


    // What a filter selects, how the approval says it, its task limit and window (none for stream ids).
    private record Scope(ExpressionOperator expression, String said, int maxTasks, Long minMs, Long maxMs) {

    }

    // Everything the run of a filter needs once the gates before it are passed.
    private record Run(PipelineDoc pipeline,
                       DocRef ref,
                       ExpressionOperator expression,
                       int priority,
                       Scope scope,
                       Map<String, Object> destination,
                       DocRef lucene,
                       Map<String, Object> details,
                       Map<String, Object> common,
                       boolean clear,
                       List<Long> streamIds) {

    }

    /// The build's survey sample as a filter's scope: its stream ids, or a feed and window.
    ///
    /// @param streamIds     The sample's streams, for a number of them; none for a period.
    /// @param feed          The feed, for a period; null for stream ids.
    /// @param createdAfter  The period's start, an ISO time; null for stream ids.
    /// @param createdBefore The period's end, an ISO time, or null.
    /// @param said          The sample in words.
    private record BuildSample(List<Long> streamIds,
                               String feed,
                               String createdAfter,
                               String createdBefore,
                               String said) {

    }
}
