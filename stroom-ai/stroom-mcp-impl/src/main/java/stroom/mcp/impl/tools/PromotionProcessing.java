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

import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.impl.tools.StroomLinks;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.Processor;
import stroom.processor.shared.ProcessorFilter;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/// What a build's pipelines go on processing once promoted, and the feed-wide filters made for them, disabled for the
/// user to enable, for `promote_build` to use.
class PromotionProcessing {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PromotionProcessing.class);

    /// The key of a promoted filter's result naming the build's own filters on its pipeline.
    static final String BUILD_FILTERS = "build_filters";
    /// The key of a promoted filter's result saying which of the build's own filters to disable before enabling it.
    static final String BUILD_FILTERS_RUNNING = "disable_first";
    /// The key of a promoted indexing filter's result naming the filter, on the events pipeline promoted with it, to
    /// let process the build's streams again before enabling it.
    static final String WAITS_FOR = "waits_for";
    /// The key of a promoted indexing filter's result saying what its index needs before it is enabled: [#DROP],
    /// [#EMPTY] or [#PRODUCTION].
    static final String BEFORE = "before";
    /// [#BEFORE]: the cluster admin drops the Elasticsearch index, so it starts empty.
    static final String DROP = "drop";
    /// [#BEFORE]: the user deletes the Lucene index's shards, so it starts empty.
    static final String EMPTY = "empty";
    /// [#BEFORE]: a production index, never dropped: the user decides whether indexing into it is meant.
    static final String PRODUCTION = "production";
    /// The key of a promoted indexing filter's result naming its index.
    static final String INDEX = "index";
    /// The key of a promoted filter's result naming the pipelines whose Events it reads.
    static final String READS_PIPELINES = "reads_pipelines";
    /// What every filter promotion makes reads once enabled, as the approval and the review say it.
    static final String READS_EVERY_STREAM = "The new filters are turned off. You turn each on in Stroom, on its "
                                             + "pipeline's Processors tab; once on, a filter processes all matching "
                                             + "streams, existing ones included.";

    private final ProcessorFilterWrites filterWrites;
    private final StreamProcessing streamProcessing;
    private final PipelineOutputs pipelineOutputs;
    private final IndexTemplateAgreements agreements;
    private final IndexingRuns indexingRuns;
    private final PipelineDocs pipelineDocs;
    private final ProductionIndexes productionIndexes;
    private final LongSupplier clockMs;
    // Every processor filter the user can see, for the pipelines reading a new version's predecessor's Events; none
    // in tests that make this themselves.
    private Provider<ProcessorFilters> processorFiltersProvider;
    // Looks an index name up on its cluster, for the indexes left in a build; none in tests that make this
    // themselves.
    private Provider<ExistingIndexes> existingIndexesProvider;
    // Says what each pipeline's stages do, for the kind a filter's pipeline is named by; none in tests that make this
    // themselves.
    private Provider<PipelineShapes> pipelineShapesProvider;

    /// @param filterWrites     Makes and reads processor filters.
    /// @param streamProcessing Reads streams' meta.
    /// @param pipelineOutputs  Says whether a pipeline indexes.
    /// @param agreements       Says where an Elasticsearch indexing pipeline writes.
    /// @param indexingRuns     Says which Lucene index a pipeline writes to, and how its Elasticsearch index is
    ///                         dropped.
    /// @param pipelineDocs      Reads pipelines.
    /// @param productionIndexes Says what else writes to, or names, a promoted pipeline's Elasticsearch index.
    @Inject
    PromotionProcessing(final ProcessorFilterWrites filterWrites,
                        final StreamProcessing streamProcessing,
                        final PipelineOutputs pipelineOutputs,
                        final IndexTemplateAgreements agreements,
                        final IndexingRuns indexingRuns,
                        final PipelineDocs pipelineDocs,
                        final ProductionIndexes productionIndexes) {
        this(filterWrites, streamProcessing, pipelineOutputs, agreements, indexingRuns, pipelineDocs,
                productionIndexes, System::currentTimeMillis);
    }

    /// As the injected constructor, with the clock given, for tests.
    PromotionProcessing(final ProcessorFilterWrites filterWrites,
                        final StreamProcessing streamProcessing,
                        final PipelineOutputs pipelineOutputs,
                        final IndexTemplateAgreements agreements,
                        final IndexingRuns indexingRuns,
                        final PipelineDocs pipelineDocs,
                        final ProductionIndexes productionIndexes,
                        final LongSupplier clockMs) {
        this.filterWrites = filterWrites;
        this.streamProcessing = streamProcessing;
        this.pipelineOutputs = pipelineOutputs;
        this.agreements = agreements;
        this.indexingRuns = indexingRuns;
        this.pipelineDocs = pipelineDocs;
        this.productionIndexes = productionIndexes;
        this.clockMs = clockMs;
    }

    /// The processor filters of every pipeline the user can see (set by injection; none in tests that make this
    /// themselves): a new events version's follow-on pipelines are found by them.
    ///
    /// @param processorFilters Reads every processor filter.
    @Inject
    void setProcessorFilters(final Provider<ProcessorFilters> processorFilters) {
        this.processorFiltersProvider = processorFilters;
    }

    /// Looks an index name up on its cluster (set by injection; none in tests that make this themselves): an index
    /// left in the build is offered for dropping only while it is there.
    ///
    /// @param existingIndexes Looks an index name up on its cluster.
    @Inject
    void setExistingIndexes(final Provider<ExistingIndexes> existingIndexes) {
        this.existingIndexesProvider = existingIndexes;
    }

    /// Says what each pipeline's stages do (set by injection; none in tests that make this themselves): each filter
    /// made carries its pipeline's kind ([PromotionLinks#PIPELINE_KIND]), e.g. an indexing pipeline.
    ///
    /// @param pipelineShapes Says what a pipeline's stages do.
    @Inject
    void setPipelineShapes(final Provider<PipelineShapes> pipelineShapes) {
        this.pipelineShapesProvider = pipelineShapes;
    }

    // A pipeline's kind in words, from what its stages do (an indexing filter: an indexing pipeline; an XSLT
    // translation: a translation pipeline); empty where that isn't known or says no more than "pipeline".
    private Optional<String> kindOf(final DocRef pipeline) {
        if (pipelineShapesProvider == null || pipeline == null) {
            return Optional.empty();
        }
        try {
            final String stage = pipelineShapesProvider.get().shape(pipeline.getUuid()).stage();
            final String kind = PromotionLinks.kindOf(PipelineDoc.TYPE, PipelineShapes.STAGE_ROLES.get(stage));
            return "pipeline".equals(kind)
                    ? Optional.empty()
                    : Optional.of(kind);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No kind for pipeline {}: {}", pipeline.getUuid(), e.getMessage()));
            return Optional.empty();
        }
    }

    /// The drop of an Elasticsearch index the build indexed its sample into that isn't promoted (an indexing stage the
    /// user skipped, or an index the build only tested with): offered as the card's step only while the index is on
    /// its cluster, and never for an index anything outside the build writes to or names (a production index is never
    /// put up for dropping).
    ///
    /// @param pipeline    The build's indexing pipeline writing to it (its agreed template says how it is dropped), or
    ///                    null for none.
    /// @param destination Where it is: its `index name`, `cluster` and cluster UUID
    ///                    ([IndexTemplateAgreements#elasticDestination]).
    /// @param build       The UUIDs of the build's documents: no claim of theirs keeps it.
    /// @return The drop, said and as the card's step; empty where it isn't offered.
    Optional<LeftIndex> leftIndexDrop(final DocRef pipeline,
                                      final Map<String, Object> destination,
                                      final Set<String> build) {
        final String index = NullSafe.get(destination.get("index name"), String::valueOf);
        if (NullSafe.isBlankString(index) || existingIndexesProvider == null) {
            return Optional.empty();
        }
        try {
            final List<ProductionIndexes.Claim> others = pipeline == null
                    ? productionIndexes.claimsBesides(build, index)
                    : productionIndexes.claimsBesides(build, pipeline.getUuid(), index);
            if (!others.isEmpty()) {
                return Optional.empty();
            }
            final ElasticIndexPresence.Presence presence = existingIndexesProvider.get().check(destination);
            if (presence.state() != ElasticIndexPresence.State.PRESENT) {
                return Optional.empty();
            }
            final PipelineDoc held = pipeline == null
                    ? PipelineDoc.builder().build()
                    : pipelineDocs.read(pipeline.getUuid());
            final List<Map<String, Object>> actions = IndexingRuns.dropActions("drop-" + index, held, index).stream()
                    .filter(Objects::nonNull)
                    .toList();
            return Optional.of(new LeftIndex(index, "'" + index + "' on cluster " + destination.get("cluster")
                                                    + " holds the build's sample: the cluster admin may drop it ("
                                                    + IndexingRuns.dropRequest(held, index) + "), the card's step",
                    actions));
        } catch (final RuntimeException e) {
            // Not offered where it can't be told: never a reason for the promotion to fail.
            return Optional.empty();
        }
    }

    /// @param pipelineUuid A pipeline.
    /// @return Where it writes in Elasticsearch, or empty for one that doesn't, or can't be read.
    Optional<Map<String, Object>> elasticDestination(final String pipelineUuid) {
        try {
            return agreements.elasticDestination(pipelineUuid);
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    /// The pipelines reading a predecessor's Events once a new version of it is promoted: every filter outside the
    /// build with a `Pipeline IS_DOC_REF <predecessor>` term (a CEF flattener's, an indexing pipeline's), each to gain
    /// a filter of the same selection reading the new version's Events. A filter selecting streams by id (a build's
    /// sample) is passed over: it selects the predecessor's own streams.
    ///
    /// @param versions The new events (or records) versions promoted, each with its predecessor.
    /// @param outside  True for a pipeline outside the build and every other build.
    /// @return Each filter to follow, in order.
    List<FollowOn> followOns(final Map<DocRef, DocRef> versions, final Predicate<DocRef> outside) {
        if (versions.isEmpty() || processorFiltersProvider == null) {
            return List.of();
        }
        final List<ProcessorFilter> all = processorFiltersProvider.get().all();
        final List<FollowOn> out = new ArrayList<>();
        versions.forEach((version, before) -> {
            for (final ProcessorFilter filter : all) {
                final String uuid = filter.getPipelineUuid();
                if (uuid == null || uuid.equals(before.getUuid()) || uuid.equals(version.getUuid())) {
                    continue;
                }
                final DocRef pipeline = new DocRef(PipelineDoc.TYPE, uuid, pipelineName(filter));
                final ExpressionOperator expression = ProcessorFilterWrites.expressionOf(filter);
                if (ProcessorFilterWrites.pipelineUuids(ProcessorFilterWrites.pipelineTerms(expression))
                            .contains(before.getUuid())
                    && ProcessorFilterWrites.selectedIds(expression).isEmpty()
                    && outside.test(pipeline)) {
                    out.add(new FollowOn(pipeline, filter, before, version));
                }
            }
        });
        return out;
    }

    /// Never two filters handed over that index the same Events into the same index. Otherwise a build's indexing
    /// pipeline, made afresh rather than as a new version of the production one, is promoted with a filter reading the
    /// new events version's Events, and the production indexing pipeline gains a follow-on filter reading them too,
    /// both indexing into the same index: enabled, each event would be indexed twice. A follow-on is passed over where
    /// a pipeline the build promotes ([#promotionProcessing]) already reads the new version's Events and writes to the
    /// same index (a build's test index taken as the production index it stands in for, and a new version's Index doc
    /// as the production index it is a new version of: the new version's Events go to the new doc, not to both), or
    /// where an earlier follow-on does.
    ///
    /// @param followOns   What [#followOns] found.
    /// @param processing  What [#promotionProcessing] planned for the build's pipelines.
    /// @param testIndexes The build's test indexes and new versions' Index docs, each with the UUID of the production
    ///                    index it is taken as ([BuildTestIndexes#sameIndexes]).
    /// @return The follow-ons to make, and what is said of each one passed over.
    Followed withoutDoubleIndexing(final List<FollowOn> followOns,
                                   final List<Entry> processing,
                                   final Map<String, String> testIndexes) {
        final Map<List<String>, String> indexedBy = new LinkedHashMap<>();
        for (final Entry entry : processing) {
            final Optional<String> index = indexKey(entry.pipeline().getUuid(), testIndexes);
            if (index.isEmpty()) {
                continue;
            }
            for (final String source : ProcessorFilterWrites.pipelineUuids(entry.extraTerms())) {
                indexedBy.putIfAbsent(List.of(index.get(), NullSafe.string(source)), entry.pipeline().getName());
            }
        }
        final List<FollowOn> kept = new ArrayList<>();
        final List<String> passedOver = new ArrayList<>();
        for (final FollowOn followOn : followOns) {
            final Optional<String> index = indexKey(followOn.pipeline().getUuid(), testIndexes);
            if (index.isEmpty()) {
                kept.add(followOn);
                continue;
            }
            final List<String> key = List.of(index.get(), followOn.version().getUuid());
            final String already = indexedBy.get(key);
            if (already != null) {
                passedOver.add("'" + followOn.pipeline().getName() + "': no new filter, as '" + already + "' "
                               + "already indexes the Events of '" + followOn.version().getName() + "' into the "
                               + "same index, or a new version of it: a second filter would index each event twice "
                               + "(filter " + followOn.reading().getId() + " is left as it is)");
            } else {
                indexedBy.put(key, followOn.pipeline().getName());
                kept.add(followOn);
            }
        }
        return new Followed(List.copyOf(kept), List.copyOf(passedOver));
    }

    // The index a pipeline writes to, as `lucene:<index doc UUID>` (a build's test index as the production index it
    // stands in for) or `elasticsearch:<index name>`; empty for a pipeline that indexes nothing, or can't be read.
    private Optional<String> indexKey(final String pipelineUuid, final Map<String, String> testIndexes) {
        try {
            final Optional<Map<String, Object>> elastic = agreements.elasticDestination(pipelineUuid);
            if (elastic.isPresent()) {
                return Optional.ofNullable(elastic.get().get("index name"))
                        .map(name -> "elasticsearch:" + String.valueOf(name).toLowerCase(Locale.ROOT));
            }
            return indexingRuns.luceneIndex(pipelineUuid)
                    .map(DocRef::getUuid)
                    .map(uuid -> "lucene:" + testIndexes.getOrDefault(uuid, uuid));
        } catch (final RuntimeException e) {
            // Unread: its follow-on is made, as before.
            return Optional.empty();
        }
    }

    // A filter's pipeline's name, as the filter has it or read; its UUID when neither says.
    private String pipelineName(final ProcessorFilter filter) {
        if (NullSafe.isNonBlankString(filter.getPipelineName())) {
            return filter.getPipelineName();
        }
        return pipelineName(filter.getPipelineUuid());
    }

    // A pipeline's name, read; its UUID when it can't be.
    private String pipelineName(final String pipelineUuid) {
        try {
            return NullSafe.nonBlankStringElse(NullSafe.get(pipelineDocs.read(pipelineUuid), PipelineDoc::getName),
                    pipelineUuid);
        } catch (final RuntimeException e) {
            return pipelineUuid;
        }
    }

    /// Makes each follow-on pipeline's new filter: the same selection, priority, task limit and minimum create time
    /// as the filter it follows, the Pipeline term naming the new version in place of its predecessor, created
    /// disabled for the user to enable in Stroom. The filter it follows is never changed, disabled or removed: that is
    /// the user's, once the new version's output is right. One made already (a promotion called again) isn't made
    /// twice.
    ///
    /// @param links     How the caller links to Stroom.
    /// @param followOns What [#followOns] found.
    /// @return What was made for each, in order.
    List<Map<String, Object>> createFollowOnFilters(final StroomLinks links, final List<FollowOn> followOns) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final FollowOn followOn : followOns) {
            final ExpressionOperator expression = repointed(ProcessorFilterWrites.expressionOf(followOn.reading()),
                    followOn.predecessor().getUuid(), followOn.version());
            final Map<String, Object> result = new LinkedHashMap<>();
            final Optional<ProcessorFilter> already = filterWrites.filters(followOn.pipeline()).stream()
                    .filter(filter -> Objects.equals(ProcessorFilterWrites.expressionOf(filter), expression))
                    .findFirst();
            final ProcessorFilter filter = already.orElseGet(() -> filterWrites.createFilter(followOn.pipeline(),
                    expression, followOn.reading().getPriority(), followOn.reading().getMaxProcessingTasks(),
                    followOn.reading().getMinMetaCreateTimeMs(), false));
            result.put("filter_id", filter.getId());
            result.put("pipeline", followOn.pipeline().getName());
            result.put("reads", followOn.version().getName());
            result.put("in_place_of", followOn.predecessor().getName());
            result.put("copied_from", followOn.reading().getId());
            result.put("enabled", filter.isEnabled());
            if (already.isPresent()) {
                result.put("existing", true);
            }
            result.put("pipeline_link", links.documentTarget(followOn.pipeline()));
            kindOf(followOn.pipeline()).ifPresent(kind -> result.put(PromotionLinks.PIPELINE_KIND, kind));
            out.add(result);
        }
        return out;
    }

    /// @param expression A filter's expression.
    /// @param before     The UUID of the pipeline its Pipeline terms name.
    /// @param version    The pipeline they name instead.
    /// @return The expression with each such term naming the new pipeline, the rest as it was.
    static ExpressionOperator repointed(final ExpressionOperator expression,
                                        final String before,
                                        final DocRef version) {
        final List<ExpressionItem> children = new ArrayList<>();
        for (final ExpressionItem child : NullSafe.list(expression.getChildren())) {
            if (child instanceof final ExpressionOperator operator) {
                children.add(repointed(operator, before, version));
            } else if (child instanceof final ExpressionTerm term
                       && ProcessorFilters.PIPELINE.equals(term.getField())
                       && before.equals(NullSafe.get(term.getDocRef(), DocRef::getUuid))) {
                children.add(term.copy().docRef(new DocRef(PipelineDoc.TYPE, version.getUuid(), version.getName()))
                        .build());
            } else {
                children.add(child);
            }
        }
        return expression.copy().children(children).build();
    }

    /// What each promoted pipeline should go on processing, by what it reads ([PipelineOutputs#reads]): a
    /// translation its source feeds of its own raw type (Raw Events, or Raw Reference for a reference translation),
    /// never another kind's; an indexing or forwarding pipeline the Events of the events pipeline it follows, named by
    /// its sample filters or else each of the build's events pipelines; a context loader nothing. A stage that doesn't
    /// say is read from its sample filters, with the source feeds beside them.
    ///
    /// A build on data already in Stroom works from its source feeds (the feed it surveyed, the one a production
    /// pipeline it copies processes, those start_build was given): a translation pipeline processes those, never the
    /// test feeds that held its copies of their records (otherwise the promoted filter selects the test feed, named
    /// like any other). A pipeline built by stepping only has no sample filters: it processes the source feeds, or
    /// the Events of the build's events pipelines. A pipeline sampled from some of its source feeds processes all of
    /// them (not only the one sampled from, for a build of two feeds sampled from one), in one filter whose feeds are
    /// under an OR ([#createPromotionFilters]).
    ///
    /// @param pipelines The pipelines promoted.
    /// @param sources   The build's source feeds.
    /// @param testFeeds The build's test feeds.
    /// @return A filter to make for each, in order.
    List<Entry> promotionProcessing(final List<DocRef> pipelines,
                                    final List<String> sources,
                                    final List<String> testFeeds) {
        return promotionProcessing(pipelines, sources, testFeeds, Map.of());
    }

    /// As [#promotionProcessing(List, List, List)], an indexing pipeline's Events source that is a working copy of a
    /// promoted pipeline named by its original: the copy only steps and processes in the build, and is deleted at
    /// promotion, while the original goes on writing the Events (an aggregated feed's group pipeline changed through
    /// working copies, its group's index reading only its Events).
    ///
    /// @param pipelines The pipelines promoted.
    /// @param sources   The build's source feeds.
    /// @param testFeeds The build's test feeds.
    /// @param originals The original of each of the build's working copies of a pipeline, by the copy's UUID.
    /// @return A filter to make for each, in order: one per pipeline and stream type for the feeds it reads, one per
    /// source pipeline for the Events it reads.
    List<Entry> promotionProcessing(final List<DocRef> pipelines,
                                    final List<String> sources,
                                    final List<String> testFeeds,
                                    final Map<String, String> originals) {
        final Set<String> tests = new HashSet<>();
        testFeeds.forEach(feed -> tests.add(feed.toLowerCase(Locale.ROOT)));
        final List<String> named = sources.stream()
                .filter(feed -> NullSafe.isNonBlankString(feed) && filterWrites.feedExists(feed))
                .toList();
        final List<DocRef> eventsPipelines = eventsPipelines(pipelines, originals);
        final List<Entry> plan = new ArrayList<>();
        for (final DocRef pipeline : pipelines) {
            final PipelineOutputs.Reads reads = pipelineOutputs.reads(pipeline.getUuid());
            if (reads == PipelineOutputs.Reads.NOTHING) {
                continue;
            }
            final Map<FeedAndType, List<ExpressionTerm>> targets = sampled(pipeline, reads, originals);
            switch (reads) {
                case EVENTS -> plan.addAll(eventsEntries(pipeline, targets, eventsPipelines, tests));
                case RAW_EVENTS, RAW_REFERENCE -> {
                    // Only its own kind of raw feed: never another pipeline's Events, nor a feed of the other raw
                    // type (an events translation never reads a reference feed, nor a reference one an events feed).
                    targets.entrySet().removeIf(entry -> !entry.getValue().isEmpty()
                                                         || !reads.streamType().equals(entry.getKey().streamType())
                                                         || testFeed(entry.getKey().feed(), tests));
                    for (final String feed : named) {
                        if (reads.streamType().equals(filterWrites.feedStreamType(feed))) {
                            targets.putIfAbsent(new FeedAndType(feed, reads.streamType()), List.of());
                        }
                    }
                    plan.addAll(entriesOf(pipeline, targets, tests));
                }
                default -> {
                    // A stage that doesn't say what it reads: as its samples say.
                    if (!pipelineOutputs.isIndexing(pipeline.getUuid())) {
                        targets.entrySet().removeIf(entry -> entry.getValue().isEmpty()
                                                             && testFeed(entry.getKey().feed(), tests));
                        withSources(targets, named);
                    }
                    plan.addAll(entriesOf(pipeline, targets, tests));
                }
            }
        }
        return plan;
    }

    /// The build's events pipelines whose Events a promoted indexing or forwarding pipeline reads where its samples
    /// don't say: each promoted pipeline translating raw events into Events, and the original of each working copy of
    /// one (the copy is deleted at promotion, its original going on writing the Events).
    ///
    /// @param pipelines The pipelines promoted.
    /// @param originals The original of each of the build's working copies of a pipeline, by the copy's UUID.
    /// @return The events pipelines, each once, in order.
    List<DocRef> eventsPipelines(final List<DocRef> pipelines, final Map<String, String> originals) {
        final Map<String, DocRef> out = new LinkedHashMap<>();
        for (final DocRef pipeline : pipelines) {
            if (pipelineOutputs.translatesEvents(pipeline.getUuid())) {
                out.putIfAbsent(pipeline.getUuid(), pipeline);
            }
        }
        for (final String original : new LinkedHashSet<>(originals.values())) {
            if (!out.containsKey(original) && pipelineOutputs.translatesEvents(original)) {
                out.put(original, new DocRef(PipelineDoc.TYPE, original, pipelineName(original)));
            }
        }
        return List.copyOf(out.values());
    }

    /// The promoted pipelines that are given no filter as nothing says which Events they read: an indexing or
    /// forwarding pipeline whose samples name no events pipeline, in a build with none of its own. The review says
    /// each: its filter is the user's to make, in Stroom.
    ///
    /// @param pipelines The pipelines promoted.
    /// @param plan      What [#promotionProcessing] planned for them.
    /// @return Those of them reading Events with no entry in the plan, in order.
    List<DocRef> unplaced(final List<DocRef> pipelines, final List<Entry> plan) {
        final Set<String> planned = new HashSet<>();
        plan.forEach(entry -> planned.add(entry.pipeline().getUuid()));
        return pipelines.stream()
                .filter(pipeline -> !planned.contains(pipeline.getUuid())
                                    && pipelineOutputs.reads(pipeline.getUuid()) == PipelineOutputs.Reads.EVENTS)
                .toList();
    }

    // What a pipeline's sample filters selected: each sampled stream's feed and type, with the filter's Pipeline
    // conditions (a working copy named by its original). For a pipeline reading Events, a sample by stream id alone
    // is named by the pipeline that wrote those Events (otherwise only by the test feed they are in).
    private Map<FeedAndType, List<ExpressionTerm>> sampled(final DocRef pipeline,
                                                           final PipelineOutputs.Reads reads,
                                                           final Map<String, String> originals) {
        final Map<FeedAndType, List<ExpressionTerm>> targets = new LinkedHashMap<>();
        for (final ProcessorFilter filter : filterWrites.filters(pipeline)) {
            final ExpressionOperator expression = ProcessorFilterWrites.expressionOf(filter);
            final List<Long> ids = List.copyOf(ProcessorFilterWrites.selectedIds(expression));
            final List<Meta> metas = ids.isEmpty()
                    ? List.of()
                    : streamProcessing.metas(ids);
            final List<ExpressionTerm> terms = ProcessorFilterWrites.pipelineTerms(expression);
            for (final Meta meta : metas) {
                final List<ExpressionTerm> named = terms.isEmpty()
                                                   && reads == PipelineOutputs.Reads.EVENTS
                                                   && NullSafe.isNonBlankString(meta.getPipelineUuid())
                        ? List.of(ProcessorFilterWrites.pipelineTerm(new DocRef(PipelineDoc.TYPE,
                                meta.getPipelineUuid(), pipelineName(meta.getPipelineUuid()))))
                        : terms;
                targets.putIfAbsent(new FeedAndType(meta.getFeedName(), meta.getTypeName()),
                        toOriginals(named, originals));
            }
        }
        return targets;
    }

    // The entries of a pipeline reading Events: those its samples name by their source pipeline; where they name
    // none, the Events of each of the build's events pipelines, a filter for each. Never a feed of raw data, nor a
    // test feed's Events named by the feed.
    private static List<Entry> eventsEntries(final DocRef pipeline,
                                             final Map<FeedAndType, List<ExpressionTerm>> targets,
                                             final List<DocRef> eventsPipelines,
                                             final Set<String> tests) {
        targets.entrySet().removeIf(entry -> entry.getValue().isEmpty());
        if (!targets.isEmpty()) {
            return entriesOf(pipeline, targets, tests);
        }
        return eventsPipelines.stream()
                .map(source -> new Entry(pipeline, List.of(), PipelineOutputs.EVENTS,
                        List.of(ProcessorFilterWrites.pipelineTerm(source))))
                .toList();
    }

    /// @param sources The build's source feeds.
    /// @return Those no filter can name, as no feed of exactly that name exists: left out of every filter, which the
    /// review says.
    List<String> leftOut(final List<String> sources) {
        return sources.stream()
                .filter(feed -> NullSafe.isNonBlankString(feed) && !filterWrites.feedExists(feed))
                .toList();
    }

    // The build's source feeds added to a pipeline's sampled feeds, each with its own stream type (a reference
    // feed's is Raw Reference, not Raw Events assumed): those of a stream type it was sampled in, or all of them when
    // it was sampled from none. Not for a pipeline reading another pipeline's Events (its sample names that one).
    private void withSources(final Map<FeedAndType, List<ExpressionTerm>> targets, final List<String> sources) {
        if (targets.values().stream().anyMatch(terms -> !terms.isEmpty())) {
            return;
        }
        final Set<String> sampledTypes = new HashSet<>();
        targets.keySet().forEach(target -> sampledTypes.add(target.streamType()));
        for (final String feed : sources) {
            final String streamType = filterWrites.feedStreamType(feed);
            if (sampledTypes.isEmpty() || sampledTypes.contains(streamType)) {
                targets.putIfAbsent(new FeedAndType(feed, streamType), List.of());
            }
        }
    }

    // A pipeline's entries: one per stream type for the feeds it reads (each feed once, whatever its case), one per
    // source pipeline (and stream type) for the Events it reads, named by their source rather than their feed.
    private static List<Entry> entriesOf(final DocRef pipeline,
                                         final Map<FeedAndType, List<ExpressionTerm>> targets,
                                         final Set<String> tests) {
        final Map<String, Map<String, String>> feedsByType = new LinkedHashMap<>();
        final List<Entry> bySourcePipeline = new ArrayList<>();
        final Set<List<String>> bySource = new HashSet<>();
        targets.entrySet().stream()
                .sorted(Comparator.comparing((Map.Entry<FeedAndType, List<ExpressionTerm>> entry) ->
                                NullSafe.string(entry.getKey().streamType()))
                        .thenComparing(entry -> NullSafe.string(entry.getKey().feed()).toLowerCase(Locale.ROOT)))
                .forEach(entry -> {
                    final String feed = entry.getKey().feed();
                    final String streamType = entry.getKey().streamType();
                    final List<ExpressionTerm> extra = entry.getValue();
                    final List<String> sourcesOf = ProcessorFilterWrites.pipelineUuids(extra).stream()
                            .map(NullSafe::string)
                            .sorted()
                            .toList();
                    if (!sourcesOf.isEmpty()) {
                        // Named by its source pipeline, not its feed: one filter whatever feeds the sample was
                        // in (a test feed among them), as the pipeline's Events are those meant.
                        final List<String> key = new ArrayList<>();
                        key.add(streamType);
                        key.addAll(sourcesOf);
                        if (bySource.add(key)) {
                            bySourcePipeline.add(new Entry(pipeline, List.of(), streamType, extra));
                        }
                    } else if (NullSafe.isNonEmptyString(feed) && !testFeed(feed, tests)) {
                        feedsByType.computeIfAbsent(streamType, type -> new LinkedHashMap<>())
                                .putIfAbsent(feed.toLowerCase(Locale.ROOT), feed);
                    }
                });
        final List<Entry> out = new ArrayList<>();
        feedsByType.forEach((streamType, feeds) -> out.add(new Entry(pipeline, List.copyOf(feeds.values()),
                streamType, List.of())));
        out.addAll(bySourcePipeline);
        return out;
    }

    /// @param terms     A filter's Pipeline conditions.
    /// @param originals The original of each working copy of a pipeline, by the copy's UUID.
    /// @return The conditions, one naming a working copy naming its original instead (the name kept).
    static List<ExpressionTerm> toOriginals(final List<ExpressionTerm> terms, final Map<String, String> originals) {
        if (originals.isEmpty()) {
            return terms;
        }
        final List<ExpressionTerm> out = new ArrayList<>();
        for (final ExpressionTerm term : terms) {
            final String uuid = NullSafe.get(term.getDocRef(), DocRef::getUuid);
            final String original = uuid == null
                    ? null
                    : originals.get(uuid);
            out.add(original == null
                    ? term
                    : ProcessorFilterWrites.pipelineTerm(new DocRef(term.getDocRef().getType(), original,
                            term.getDocRef().getName())));
        }
        return out;
    }

    /// Feed-wide filters for promoted pipelines, created disabled for the user to enable in Stroom, with no minimum
    /// stream create time: enabled, a filter processes every stream of its selection, the feed's existing streams
    /// included, and what the pipeline processed in its build too (Stroom processes those again for a new filter). An
    /// index starts fresh: dropped (or emptied) before its filter is enabled, it holds each event once. Every promoted
    /// pipeline gets its filter: a filter the build made never counts as already selecting what arrives (otherwise an
    /// enabled feed filter of the build's is taken as covering the feed, and both versions process each stream that
    /// arrives). The build's own filters are named ([#buildFilters]), those by stream id and its ended windows
    /// disabled. No filter outside the build is changed.
    ///
    /// @param links How the caller links to Stroom.
    /// @param plan  What [#promotionProcessing] planned.
    /// @return What was made for each entry, in order.
    List<Map<String, Object>> createPromotionFilters(final StroomLinks links, final List<Entry> plan) {
        return createPromotionFilters(links, plan, Set.of());
    }

    /// As [#createPromotionFilters(StroomLinks, List)], with what the promotion moved, so a production index is never
    /// put up for dropping or emptying: a new Elasticsearch index is dropped only while nothing but this promotion's
    /// documents writes to it or names it, and a Lucene index only when it is an index doc the promotion moved out of
    /// the build (the build's own). A result's only user actions are what comes before enabling its filter (the
    /// drop request, or the Lucene index to empty): enabling it is the user's, in Stroom.
    ///
    /// @param links    How the caller links to Stroom.
    /// @param plan     What [#promotionProcessing] planned.
    /// @param promoted The UUIDs of the documents the promotion moved out of the build.
    /// @return What was made for each entry, in order.
    List<Map<String, Object>> createPromotionFilters(final StroomLinks links,
                                                     final List<Entry> plan,
                                                     final Set<String> promoted) {
        return createPromotionFilters(links, plan, promoted, Set.of());
    }

    /// As [#createPromotionFilters(StroomLinks, List, Set)], with the new feeds whose uploaded sample streams the
    /// tidy-up marked deleted, and what the build made from them: an indexing filter reading an events pipeline that
    /// works from those feeds alone isn't told to wait for it to process the build's streams again, there being none,
    /// and its index is said to be emptied of the build's documents, their Events being gone.
    ///
    /// @param links        How the caller links to Stroom.
    /// @param plan         What [#promotionProcessing] planned.
    /// @param promoted     The UUIDs of the documents the promotion moved out of the build.
    /// @param samplesGone  The names of the new feeds whose samples were tidied up
    ///                     ([PromotionTidyUp#samplesTidied]).
    /// @return What was made for each entry, in order.
    List<Map<String, Object>> createPromotionFilters(final StroomLinks links,
                                                     final List<Entry> plan,
                                                     final Set<String> promoted,
                                                     final Set<String> samplesGone) {
        return createPromotionFilters(links, plan, promoted, samplesGone, Set.of());
    }

    /// As [#createPromotionFilters(StroomLinks, List, Set, Set)], with the pipelines whose every stream made in the
    /// build the tidy-up marked deleted (the build's Events among them, wherever they landed): an indexing filter
    /// reading only such pipelines isn't told to wait for their filters, and its index is said to be emptied of the
    /// build's documents.
    ///
    /// @param links       How the caller links to Stroom.
    /// @param plan        What [#promotionProcessing] planned.
    /// @param promoted    The UUIDs of the documents the promotion moved out of the build.
    /// @param samplesGone The names of the new feeds whose samples were tidied up
    ///                    ([PromotionTidyUp#samplesTidied]).
    /// @param eventsGone  The UUIDs of the pipelines whose build streams were tidied up
    ///                    ([PromotionTidyUp#eventsTidied]).
    /// @return What was made for each entry, in order.
    List<Map<String, Object>> createPromotionFilters(final StroomLinks links,
                                                     final List<Entry> plan,
                                                     final Set<String> promoted,
                                                     final Set<String> samplesGone,
                                                     final Set<String> eventsGone) {
        return createPromotionFilters(links, plan, promoted, samplesGone, eventsGone, Set.of());
    }

    /// As [#createPromotionFilters(StroomLinks, List, Set, Set, Set)], with the new versions' Index docs the promotion
    /// moved ([LuceneIndexVersions]): each is empty (the build indexed only into its test index), so nothing comes
    /// before enabling the filter indexing into it.
    ///
    /// @param links       How the caller links to Stroom.
    /// @param plan        What [#promotionProcessing] planned.
    /// @param promoted    The UUIDs of the documents the promotion moved out of the build.
    /// @param samplesGone The names of the new feeds whose samples were tidied up
    ///                    ([PromotionTidyUp#samplesTidied]).
    /// @param eventsGone  The UUIDs of the pipelines whose build streams were tidied up
    ///                    ([PromotionTidyUp#eventsTidied]).
    /// @param newVersions The UUIDs of the new versions' Index docs the promotion moved.
    /// @return What was made for each entry, in order.
    List<Map<String, Object>> createPromotionFilters(final StroomLinks links,
                                                     final List<Entry> plan,
                                                     final Set<String> promoted,
                                                     final Set<String> samplesGone,
                                                     final Set<String> eventsGone,
                                                     final Set<String> newVersions) {
        final List<Map<String, Object>> made = new ArrayList<>();
        for (final Entry entry : plan) {
            final String link = links.documentTarget(entry.pipeline());
            final List<String> feeds = entry.feeds();
            final BuildFilters own = buildFilters(entry);
            // The build's own filters of its samples and its ended windows, disabled: once promoted the pipeline is no
            // build's, so set_processor_filter_enabled can't (otherwise a sample's filter left enabled on the indexing
            // pipeline promotion points at production, and the agent loops trying to disable it).
            own.ended().forEach(filterWrites::disable);
            final List<ExpressionItem> children = new ArrayList<>();
            if (!feeds.isEmpty()) {
                children.add(feedsTerm(feeds));
            }
            children.add(ProcessorFilterWrites.term(MetaFields.FIELD_TYPE, entry.streamType()));
            children.addAll(entry.extraTerms());
            final ProcessorFilter created = filterWrites.createFilter(entry.pipeline(),
                    ProcessorFilterWrites.allOf(children), ProcessorFilterWrites.DEFAULT_PRIORITY,
                    ProcessorFilterWrites.MAX_FEED_FILTER_TASKS, null, false);
            final BeforeEnabling before = beforePromotedIndexing(links, entry, promoted, newVersions,
                    buildEventsGone(plan, entry, samplesGone, eventsGone));
            final Map<String, Object> result = entryFor(created.getId(), entry, feeds, false);
            if (!own.said().isEmpty()) {
                result.put(BUILD_FILTERS, own.said());
            }
            if (!own.running().isEmpty()) {
                result.put(BUILD_FILTERS_RUNNING, "Disable the build's " + String.join(", ", own.running())
                                                  + " on [" + entry.pipeline().getName() + "](" + link + ") "
                                                  + "before enabling filter " + created.getId() + ": with no end "
                                                  + "time, it would process what arrives beside it");
            }
            if (before.what() != null) {
                result.put("before_enabling", before.what());
                result.put(BEFORE, before.kind());
                result.put(INDEX, before.index());
            }
            final List<String> reads = entry.extraTerms().stream()
                    .filter(term -> "Pipeline".equals(term.getField()) && term.getDocRef() != null)
                    .map(term -> NullSafe.nonBlankStringElse(term.getDocRef().getName(), term.getDocRef().getUuid()))
                    .toList();
            if (!reads.isEmpty()) {
                result.put(READS_PIPELINES, reads);
            }
            result.put("pipeline_link", link);
            kindOf(entry.pipeline()).ifPresent(kind -> result.put(PromotionLinks.PIPELINE_KIND, kind));
            final List<Map<String, Object>> actions = before.actions().stream().filter(Objects::nonNull).toList();
            if (!actions.isEmpty()) {
                result.put(UserActionEntries.USER_ACTIONS, new ArrayList<>(actions));
            }
            made.add(result);
        }
        eventsPipelinesFirst(plan, made, samplesGone, eventsGone);
        return made;
    }

    // Whether the build's Events an indexing entry reads are gone: each pipeline it reads is promoted with it, and
    // either the tidy-up marked deleted every stream it made in the build, or it works only from new feeds whose
    // samples, and what the build made from them, the tidy-up marked deleted.
    private static boolean buildEventsGone(final List<Entry> plan,
                                           final Entry entry,
                                           final Set<String> samplesGone,
                                           final Set<String> eventsGone) {
        final List<String> sources = ProcessorFilterWrites.pipelineUuids(entry.extraTerms());
        if (sources.isEmpty() || (samplesGone.isEmpty() && eventsGone.isEmpty())) {
            return false;
        }
        return sources.stream().allMatch(uuid -> plan.stream()
                .filter(source -> source.pipeline().getUuid().equals(uuid))
                .anyMatch(source -> nothingLeft(source, samplesGone, eventsGone)));
    }

    // Whether nothing an entry's pipeline made in the build is left for its new filter to process again.
    private static boolean nothingLeft(final Entry entry,
                                       final Set<String> samplesGone,
                                       final Set<String> eventsGone) {
        return eventsGone.contains(entry.pipeline().getUuid())
               || (!entry.feeds().isEmpty() && samplesGone.containsAll(entry.feeds()));
    }

    // An index reading the Events of a pipeline promoted with it: its before_enabling says the events pipeline's new
    // filter goes first. Were both enabled together, the indexing filter would take the build's Events while they were
    // still current, then their re-translation too, and the index would hold the sample twice. Not said where the
    // events pipeline works only from new feeds whose samples, and what the build made from them, were tidied up:
    // nothing of the build's is left to process again, nor where the tidy-up marked deleted every stream it made in
    // the build.
    private static void eventsPipelinesFirst(final List<Entry> plan,
                                             final List<Map<String, Object>> made,
                                             final Set<String> samplesGone,
                                             final Set<String> eventsGone) {
        final Map<String, Integer> fresh = new LinkedHashMap<>();
        for (int i = 0; i < plan.size(); i++) {
            if (!Boolean.TRUE.equals(made.get(i).get("existing"))
                && !nothingLeft(plan.get(i), samplesGone, eventsGone)) {
                fresh.put(plan.get(i).pipeline().getUuid(), i);
            }
        }
        for (int i = 0; i < plan.size(); i++) {
            final Map<String, Object> result = made.get(i);
            final Map<String, Object> first = ProcessorFilterWrites.pipelineUuids(plan.get(i).extraTerms()).stream()
                    .filter(fresh::containsKey)
                    .map(uuid -> made.get(fresh.get(uuid)))
                    .findFirst()
                    .orElse(null);
            if (result.get("before_enabling") != null && first != null) {
                result.put("before_enabling", result.get("before_enabling") + ". Enable it after "
                                              + PromotionLinks.filterOn(first) + " has reprocessed the build's "
                                              + "streams");
                result.put(WAITS_FOR, first.get("filter_id"));
            }
        }
    }

    /// The condition on a promoted filter's feeds: each feed by reference (`Feed is <feed>`, so Stroom tracks it as the
    /// feed's dependency), several under an OR; never by name or by a dictionary.
    ///
    /// @param feeds The feeds, at least one.
    /// @return The one feed's condition, or an OR of each feed's.
    ExpressionItem feedsTerm(final List<String> feeds) {
        if (feeds.size() == 1) {
            return filterWrites.feedTerm(feeds.getFirst());
        }
        final ExpressionOperator.Builder any = ExpressionOperator.builder().op(ExpressionOperator.Op.OR);
        feeds.forEach(feed -> any.addTerm(filterWrites.feedTerm(feed)));
        return any.build();
    }

    /// The build's own filters on a promoted pipeline that select what its new filter will (the entry's feeds and type,
    /// or Events from its source pipeline), each said with what it does from now on. A filter by stream id reads only
    /// its streams, and one with an end time stops there: those still enabled are disabled at promotion
    /// ([#createPromotionFilters]: once promoted the pipeline is no build's, and the tools can't disable them); one
    /// still enabled with no end (made before a build's feed filters were bounded, or by hand) goes on processing what
    /// arrives, so it is left for the user to disable before enabling the new filter.
    ///
    /// @param entry A filter to make for a promoted pipeline.
    /// @return What is said of each, and those still running on what arrives.
    BuildFilters buildFilters(final Entry entry) {
        final List<String> sources = ProcessorFilterWrites.pipelineUuids(entry.extraTerms());
        final List<String> feeds = entry.feeds().isEmpty()
                ? Collections.singletonList(null)
                : entry.feeds();
        final long now = clockMs.getAsLong();
        final List<Integer> byId = new ArrayList<>();
        final List<String> said = new ArrayList<>();
        final List<String> running = new ArrayList<>();
        final List<Integer> ended = new ArrayList<>();
        for (final ProcessorFilter filter : filterWrites.filters(entry.pipeline())) {
            final ExpressionOperator expression = ProcessorFilterWrites.expressionOf(filter);
            if (!ProcessorFilterWrites.selectedIds(expression).isEmpty()) {
                byId.add(filter.getId());
                if (filter.isEnabled()) {
                    ended.add(filter.getId());
                }
                continue;
            }
            if (entry.feeds().isEmpty() && !ProcessorFilterWrites.namesPipeline(expression)) {
                // Any feed's Events: only a filter naming the source pipeline is the same selection.
                continue;
            }
            final boolean selects = feeds.stream().anyMatch(feed -> StreamProcessing.selects(expression,
                    arriving(feed, entry.streamType(), sources, 0)));
            if (!selects) {
                continue;
            }
            final boolean goesOn = feeds.stream().anyMatch(feed -> StreamProcessing.willProcess(filter,
                    arriving(feed, entry.streamType(), sources, now)))
                                   && Optional.ofNullable(filter.getProcessor()).map(Processor::isEnabled)
                                           .orElse(true);
            final Long end = filter.getMaxMetaCreateTimeMs();
            if (goesOn) {
                running.add("filter " + filter.getId());
                said.add("filter " + filter.getId() + ": enabled with no end time, it goes on processing what "
                         + "arrives until disabled");
            } else if (end != null && end != 0) {
                if (filter.isEnabled()) {
                    ended.add(filter.getId());
                }
                said.add("filter " + filter.getId() + ": streams created up to " + StreamProcessing.iso(end)
                         + ", so it takes nothing arriving later; " + (filter.isEnabled()
                        ? "disabled at promotion"
                        : "disabled"));
            } else {
                said.add("filter " + filter.getId() + ": disabled; left as it is");
            }
        }
        if (!byId.isEmpty()) {
            said.addFirst((byId.size() == 1
                    ? "filter "
                    : "filters ") + String.join(", ", byId.stream().map(String::valueOf).toList()) + ": by stream "
                          + "id, the build's samples and reprocessing, so only those streams; " + (ended.stream()
                    .anyMatch(byId::contains)
                    ? "disabled at promotion"
                    : "disabled"));
        }
        return new BuildFilters(List.copyOf(said), List.copyOf(running), List.copyOf(ended));
    }

    // A stream of the feed and type (Events from the source pipeline) made at the time, as a filter would see it.
    private static Meta arriving(final String feed,
                                 final String streamType,
                                 final List<String> sources,
                                 final long createMs) {
        return Meta.builder()
                .id(-1)
                .feedName(NullSafe.string(feed))
                .typeName(streamType)
                .pipelineUuid(sources.isEmpty()
                        ? null
                        : sources.getFirst())
                .createMs(createMs)
                .build();
    }

    // What a promoted indexing pipeline's index needs before its filter is enabled, dropped or emptied so it starts
    // fresh, and the request for it; nothing for any other pipeline. A production index is never put up for dropping
    // (the production index of a promoted feed must not be dropped at the tools' prompt): a new version's own index is
    // dropped only while nothing but this promotion's documents writes to it or names it. A production Lucene index
    // (one this promotion didn't move out of the build) is never put up for emptying either, nor is a new version's
    // Index doc, empty as the build indexed only into its test index. Where the tidy-up deleted the build's Events the
    // index read, emptying it removes the build's documents rather than starting it with them.
    private BeforeEnabling beforePromotedIndexing(final StroomLinks links,
                                                  final Entry entry,
                                                  final Set<String> promoted,
                                                  final Set<String> newVersions,
                                                  final boolean buildEventsGone) {
        final String fresh = buildEventsGone
                ? "so it starts fresh, without the build's documents"
                : "so it starts fresh";
        final DocRef pipeline = entry.pipeline();
        final Optional<Map<String, Object>> destination = agreements.elasticDestination(pipeline.getUuid());
        if (destination.isPresent()) {
            final String index = String.valueOf(destination.get().get("index name"));
            final Set<String> ours = new HashSet<>(promoted);
            ours.add(pipeline.getUuid());
            final List<ProductionIndexes.Claim> others = productionIndexes.claimsBesides(ours, pipeline.getUuid(),
                    index);
            if (!others.isEmpty()) {
                return new BeforeEnabling("'" + index + "' is not dropped: it is a production index ("
                                          + String.join("; ", others.stream().map(ProductionIndexes.Claim::said)
                        .distinct().toList()) + "), never dropped for a promotion. Enabled, this filter indexes "
                                          + "into it beside what it holds: you decide whether that is meant",
                        List.of(), PRODUCTION, index);
            }
            final PipelineDoc held = pipelineDocs.read(pipeline.getUuid());
            final String request = IndexingRuns.dropRequest(held, index);
            return new BeforeEnabling("first the cluster admin drops the index " + fresh + ": " + (request.contains(
                    ", or ")
                    ? request
                    : "`" + request + "`"),
                    IndexingRuns.dropActions("drop-" + index, held, index), DROP, index);
        }
        final Optional<DocRef> lucene = indexingRuns.luceneIndex(pipeline.getUuid());
        if (lucene.isPresent() && !promoted.contains(lucene.get().getUuid())) {
            return new BeforeEnabling(productionLucene(lucene.get(), entry), List.of(), PRODUCTION,
                    lucene.get().getName());
        }
        if (lucene.isPresent() && newVersions.contains(lucene.get().getUuid())) {
            return new BeforeEnabling(null, List.of(), null, null);
        }
        if (lucene.isPresent()) {
            return new BeforeEnabling("first delete the shards of index '" + lucene.get().getName() + "' (its "
                                      + "Shards tab) " + fresh,
                    List.of(UserActionEntries.openDocument(links, ProcessingApprovals.withIndexType(lucene.get()),
                            "delete its shards on the Shards tab, so it starts fresh")), EMPTY, lucene.get().getName());
        }
        return new BeforeEnabling(null, List.of(), null, null);
    }

    /// What a promoted indexing pipeline's filter into a production Lucene index says before it is enabled, in place of
    /// emptying the index (never done for a promotion). Otherwise the handover may ask the user to delete the shards
    /// of a production index, its history with them, as it asks of a new index holding the build's sample. The build
    /// never wrote to the production index (it indexed into its test index), and the filter reads only the Events it
    /// names, which the index doesn't hold. A new version of an indexing pipeline writes to a new Index doc of its own
    /// ([LuceneIndexVersions]), so its history is never indexed twice into one index.
    ///
    /// @param index The production Lucene index.
    /// @param entry The filter's entry: its source pipelines name the new version.
    /// @return What the approval and the result say of it.
    static String productionLucene(final DocRef index, final Entry entry) {
        final List<String> sources = entry.extraTerms().stream()
                .filter(term -> ProcessorFilters.PIPELINE.equals(term.getField()))
                .map(term -> "'" + NullSafe.nonBlankStringElse(NullSafe.get(term.getDocRef(), DocRef::getName),
                        NullSafe.get(term.getDocRef(), DocRef::getUuid)) + "'")
                .toList();
        final String reads = sources.isEmpty()
                ? "what its filter selects"
                : "the Events of " + String.join(", ", sources);
        return "'" + index.getName() + "' is not emptied: it is a production index, never emptied or dropped for a "
               + "promotion (the build indexed only into its test index). Enabled, this filter indexes " + reads
               + " into it beside what it holds; none of those Events are in it yet";
    }

    // A test feed: one of the build's, or one the tools named.
    private static boolean testFeed(final String feed, final Set<String> tests) {
        return NullSafe.isNonEmptyString(feed)
               && (tests.contains(feed.toLowerCase(Locale.ROOT)) || feed.endsWith(OutputFeeds.TEST_FEED));
    }

    private static Map<String, Object> entryFor(final Integer filterId,
                                                final Entry entry,
                                                final List<String> feeds,
                                                final boolean enabled) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("filter_id", filterId);
        result.put("pipeline", entry.pipeline().getName());
        if (feeds.size() > 1) {
            result.put("feeds", feeds);
        } else {
            result.put("feed", feeds.isEmpty()
                    ? null
                    : feeds.getFirst());
        }
        result.put("stream_type", entry.streamType());
        result.put("enabled", enabled);
        return result;
    }


    // --------------------------------------------------------------------------------


    /// A filter to make for a promoted pipeline.
    ///
    /// @param pipeline   The pipeline.
    /// @param feeds      The feeds it processes, or none for Events named by their source pipeline.
    /// @param streamType The stream type it processes.
    /// @param extraTerms Its other conditions (Pipeline IS_DOC_REF the source events pipeline).
    record Entry(DocRef pipeline, List<String> feeds, String streamType, List<ExpressionTerm> extraTerms) {

        /// @param pipeline   The pipeline.
        /// @param feeds      The feeds it processes, or none.
        /// @param streamType The stream type it processes.
        /// @param extraTerms Its other conditions.
        Entry {
            Objects.requireNonNull(pipeline, "pipeline");
            feeds = List.copyOf(NullSafe.list(feeds));
            extraTerms = List.copyOf(NullSafe.list(extraTerms));
        }
    }

    /// A pipeline outside the build reading a predecessor's Events, and the filter it reads them by.
    ///
    /// @param pipeline    The follow-on pipeline.
    /// @param reading     Its filter naming the predecessor.
    /// @param predecessor The predecessor.
    /// @param version     The new version, whose Events its new filter reads.
    record FollowOn(DocRef pipeline, ProcessorFilter reading, DocRef predecessor, DocRef version) {

        /// @return What the approval says of it.
        String said() {
            return "'" + pipeline.getName() + "': a new filter, disabled, as filter " + reading.getId()
                   + " selects but reading the Events of '" + version.getName() + "' in place of '"
                   + predecessor.getName() + "' (filter " + reading.getId() + " is left as it is)";
        }
    }

    /// The follow-ons to make once those indexing Events twice are passed over ([#withoutDoubleIndexing]).
    ///
    /// @param followOns  The follow-ons to make.
    /// @param passedOver What is said of each one passed over.
    record Followed(List<FollowOn> followOns, List<String> passedOver) {

    }

    // A feed and a stream type a pipeline's sample came from.
    private record FeedAndType(String feed, String streamType) {

    }

    /// The build's own filters on a promoted pipeline, as [#buildFilters] says them.
    ///
    /// @param said    What is said of each.
    /// @param running Those still enabled with no end time, e.g. `filter 30`.
    /// @param ended   The ids of those still enabled that take nothing more (by stream id, or ended), to disable.
    record BuildFilters(List<String> said, List<String> running, List<Integer> ended) {

    }

    // What comes before enabling a promoted filter, and its button.
    /// What a promoted indexing pipeline's index needs before its filter is enabled.
    ///
    /// @param what    What is said of it, or null for nothing.
    /// @param actions The user's steps for it.
    /// @param kind    [#DROP], [#EMPTY] or [#PRODUCTION], or null for nothing.
    /// @param index   The index's name, or null for nothing.
    private record BeforeEnabling(String what, List<Map<String, Object>> actions, String kind, String index) {

    }

    /// An Elasticsearch index left in the build holding its sample, and its drop ([#leftIndexDrop]).
    ///
    /// @param index   The index name.
    /// @param said    What the review and the result say of it.
    /// @param actions The drop, as the card's step.
    record LeftIndex(String index, String said, List<Map<String, Object>> actions) {

    }
}
