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

import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.dashboard.shared.ComponentConfig;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.QueryComponentSettings;
import stroom.docref.DocRef;
import stroom.docstore.api.DocDependencyService;
import stroom.documentation.shared.DocumentationDoc;
import stroom.feed.shared.FeedDoc;
import stroom.importexport.shared.Dependency;
import stroom.importexport.shared.DependencyCriteria;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexResource;
import stroom.index.shared.IndexShard;
import stroom.index.shared.LuceneIndexDoc;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaExpressionUtil;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Selection;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
import java.util.stream.Collectors;

/// The tidy-up at promotion (on by default, the user can untick it in the approval or pass `tidy_up=false`): what the
/// build made only to test with goes once the build is promoted. Each of the build's test feeds has its streams marked
/// deleted, as Stroom's Data screen deletes them (logically: data retention purges them later; nothing is deleted
/// physically), each of its Lucene test indexes has its shards deleted, as the Index Shards screen deletes them, and
/// then the test documents themselves are deleted: the test feeds, the test index docs (an Elastic Index doc's index on
/// the cluster is never touched), the verification dashboards (whatever index they search: their queries are pinned to
/// the build's test streams) and the build's survey doc. Every stream the build's own processor filters made (any type,
/// on any feed), with what was made from it, is marked deleted and those filters deleted; a pipeline's production
/// filters, and what they make, are never touched (told by the filter recorded on each stream, never by the pipeline).
/// Once nothing else is left in the build, its folder goes with its record. A new feed promoted with the build has
/// the sample streams uploaded to it, and what the build's pipelines made from them, marked deleted the same way; the
/// feed itself stays promoted. Strictly in that order, each step only
/// after the one before it succeeded for that item; a failure is said and that item's later steps skipped, the others
/// carry on.
///
/// Only what the build's record or workspace proves the build made is tidied: a feed or index in the build's own
/// workspace folder, made by the tools, that the record (or the tools' own name for a test feed, `-MCP-TEST`) says is a
/// test feed or test index, and that nothing outside the build reads or uses (a pipeline's processor filter, a pipeline
/// or dashboard naming it). Never a promoted document, a production feed or its streams (but those the build's own
/// filters made), or a feed the build works from. What uses it is checked twice: before the promotion, where a document
/// the promotion moves to production (a dashboard, say) is said to use it up front, and again once the build is
/// promoted, before anything is tidied (a promoted dashboard querying the test index, or a promoted document naming the
/// test feed in a property the promotion doesn't rewrite, can be in the build at the first check, and production would
/// then use what was deleted).
class PromotionTidyUp {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PromotionTidyUp.class);

    /// The tool argument, and the approval form's choice, that turns the tidy-up off (true unless given false).
    static final String TIDY_UP = "tidy_up";
    /// The approval form's choice, as the form titles it.
    static final String CHOICE_TITLE = "Delete the build's test data afterwards (as listed above)";
    /// What a verification dashboard's name ends with ([VerifyIndexTool#dashboardName]).
    static final String VERIFY = VerifyIndexTool.dashboardName("");

    // The streams of a test feed read for their size, a page at a time, and at most so many.
    private static final int STREAM_PAGE = 1_000;
    private static final int MAX_STREAMS_SIZED = 10_000;
    // The most documents read as using one test document.
    private static final int MAX_DEPENDANTS = 500;
    // The most streams of a new feed read for their receipt headers; a feed with more is passed over.
    private static final int MAX_SAMPLE_STREAMS = 200;
    // The most streams made from a new feed's samples, at any depth.
    private static final int MAX_SAMPLE_OUTPUTS = 2_000;
    // The receipt header Stroom's Upload sets on what it stores (the Data screen's Upload, and upload_sample through
    // it): never set on data received from a source.
    private static final String UPLOADED_BY = FeedUploads.UPLOADED_BY;

    private final WriteGuard guard;
    private final BuildRecords records;
    private final DocumentAccess documentAccess;
    private final Provider<ProcessorFilters> processorFiltersProvider;
    private final Provider<MetaService> metaServiceProvider;
    private final Provider<IndexResource> indexResourceProvider;
    private final Provider<DocDependencyService> dependenciesProvider;
    // Reads a stream's receipt headers, telling the build's uploaded samples in its new feed; none in tests that make
    // this themselves.
    private Provider<StreamReader> streamReaderProvider;
    // Lists and deletes the build's own processor filters; none in tests that make this themselves.
    private Provider<ProcessorFilterWrites> filterWritesProvider;
    // The time now, for telling a build filter still processing what arrives.
    private LongSupplier clockMs = System::currentTimeMillis;

    /// @param guard                    Says which build a document is in, and deletes the test documents as the
    ///                                 user.
    /// @param records                  Says which of the build's documents are test feeds and test indexes.
    /// @param documentAccess           Reads the verification dashboards, as the user.
    /// @param processorFiltersProvider Says which pipelines' processor filters read a test feed.
    /// @param metaServiceProvider      Counts a test feed's streams and marks them deleted, as the user.
    /// @param indexResourceProvider    Counts a test index's shards and deletes them, as the user.
    /// @param dependenciesProvider     Says which documents use a test feed or test index.
    @Inject
    PromotionTidyUp(final WriteGuard guard,
                    final BuildRecords records,
                    final DocumentAccess documentAccess,
                    final Provider<ProcessorFilters> processorFiltersProvider,
                    final Provider<MetaService> metaServiceProvider,
                    final Provider<IndexResource> indexResourceProvider,
                    final Provider<DocDependencyService> dependenciesProvider) {
        this.guard = guard;
        this.records = records;
        this.documentAccess = documentAccess;
        this.processorFiltersProvider = processorFiltersProvider;
        this.metaServiceProvider = metaServiceProvider;
        this.indexResourceProvider = indexResourceProvider;
        this.dependenciesProvider = dependenciesProvider;
    }

    /// Reads a stream's receipt headers (set by injection; none in tests that make this themselves): a new feed's
    /// sample streams are told by the header Stroom's Upload sets ([#UPLOADED_BY]).
    ///
    /// @param streamReader Reads a stream's receipt headers, as the user.
    @Inject
    void setStreamReader(final Provider<StreamReader> streamReader) {
        this.streamReaderProvider = streamReader;
    }

    /// Lists and deletes the build's own processor filters (set by injection; none in tests that make this
    /// themselves): what the build's test processing made is told by the filter that made it.
    ///
    /// @param filterWrites Lists and deletes a pipeline's processor filters, as the user.
    @Inject
    void setFilterWrites(final Provider<ProcessorFilterWrites> filterWrites) {
        this.filterWritesProvider = filterWrites;
    }

    /// @param clock The time now, in milliseconds (tests set it).
    void setClock(final LongSupplier clock) {
        this.clockMs = clock;
    }

    /// The build's test documents, never promoted: its test feeds (named as the tools name one,
    /// [OutputFeeds#TEST_FEED], or recorded as the Events output of the feeds the build works from, not a source
    /// type group's own output feed), its test indexes ([BuildTestIndexes]), and the verification dashboards on a
    /// test index with no production index behind it. Any other verification dashboard is promoted, re-pointed at the
    /// production index ([PromotionWrites#repointVerificationDashboards]).
    ///
    /// @param build       The build.
    /// @param docs        Its documents, as the plan lists them.
    /// @param testIndexes Its test indexes, each with the production index doc's UUID it stands in for.
    /// @return Their UUIDs.
    Set<String> testDocs(final String build,
                         final List<Map<String, Object>> docs,
                         final Map<String, String> testIndexes) {
        return testDocs(build, docs, testIndexes, Set.of());
    }

    /// As [#testDocs(String, List, Map)], with the build's documents nothing promoted uses ([PromotionUses]): a Lucene
    /// index doc among them is one the agent made to test with (its name marks it so), a test index too, so an agent's
    /// own test indexes, and the verification dashboards on them, aren't promoted.
    ///
    /// @param build       The build.
    /// @param docs        Its documents, as the plan lists them.
    /// @param testIndexes Its test indexes, each with the production index doc's UUID it stands in for.
    /// @param unused      The UUIDs of its documents nothing promoted uses.
    /// @return Their UUIDs.
    Set<String> testDocs(final String build,
                         final List<Map<String, Object>> docs,
                         final Map<String, String> testIndexes,
                         final Set<String> unused) {
        final Set<String> out = new LinkedHashSet<>();
        for (final Map<String, Object> doc : docs) {
            if (BuildTestFeeds.isTestFeed(records, build, doc)) {
                out.add(String.valueOf(doc.get("uuid")));
            }
        }
        final Set<String> indexes = new LinkedHashSet<>();
        docs.stream()
                .filter(doc -> testIndexes.containsKey(String.valueOf(doc.get("uuid")))
                               || (LuceneIndexDoc.TYPE.equals(doc.get("type"))
                                   || ElasticIndexDoc.TYPE.equals(doc.get("type")))
                                  && unused.contains(String.valueOf(doc.get("uuid"))))
                .map(doc -> String.valueOf(doc.get("uuid")))
                .forEach(indexes::add);
        out.addAll(indexes);
        // A verification dashboard on a test index the agent made to test with: nothing in production to search.
        docs.stream()
                .filter(PromotionWrites::isVerificationDashboard)
                .filter(doc -> searched(ref(doc)).stream()
                        .anyMatch(uuid -> indexes.contains(uuid) && !testIndexes.containsKey(uuid)))
                .forEach(doc -> out.add(String.valueOf(doc.get("uuid"))));
        return out;
    }

    /// @param given The tool's `tidy_up` argument, or null.
    /// @return True unless it is false: the tidy-up is on by default.
    static boolean wanted(final Object given) {
        return given == null || ToolArgs.flag(given);
    }

    /// What the tidy-up will do, read before the promotion (while the build's pipelines are still in the build, so
    /// what reads a test feed from outside it is told apart from the build's own).
    ///
    /// @param build    The build.
    /// @param docs     Its documents, as the plan lists them.
    /// @param steps    The promotion's plan: only what it leaves in the workspace is tidied up.
    /// @param testDocs The build's test documents ([#testDocs]).
    /// @param sources  The feeds the build works from.
    /// @return The tidy-up: each item, and each test document passed over with why.
    Plan plan(final String build,
              final List<Map<String, Object>> docs,
              final List<PromotionLayout.Step> steps,
              final Set<String> testDocs,
              final List<String> sources) {
        final Set<String> kept = new HashSet<>();
        steps.stream()
                .filter(step -> PromotionLayout.KEEP.equals(step.action()))
                .forEach(step -> kept.add(String.valueOf(step.doc().get("uuid"))));
        // What the promotion moves to production: what of it uses a test document uses it from production.
        final Map<String, String> moving = new LinkedHashMap<>();
        // A verification dashboard is re-pointed at production as it is promoted: it no longer searches a test index.
        steps.stream()
                .filter(step -> PromotionLayout.MOVE.equals(step.action())
                                && !PromotionWrites.isVerificationDashboard(step.doc()))
                .forEach(step -> moving.put(String.valueOf(step.doc().get("uuid")),
                        String.valueOf(step.doc().get("type"))));
        final Set<String> sourceNames = new HashSet<>();
        sources.forEach(source -> sourceNames.add(source.toLowerCase(Locale.ROOT)));
        final List<Item> items = new ArrayList<>();
        final List<String> passedOver = new ArrayList<>();
        final List<Map<String, Object>> dashboards = new ArrayList<>();
        for (final Map<String, Object> doc : docs) {
            final String uuid = String.valueOf(doc.get("uuid"));
            if (!testDocs.contains(uuid) || !kept.contains(uuid)) {
                continue;
            }
            final DocRef ref = ref(doc);
            if (DashboardDoc.TYPE.equals(ref.getType())) {
                dashboards.add(doc);
                continue;
            }
            final Kind kind = kindOf(ref.getType());
            if (kind == null) {
                continue;
            }
            final String unproven = unproven(build, ref, kind, sourceNames, moving);
            if (unproven != null) {
                passedOver.add(kind.said() + " '" + ref.getName() + "': " + unproven);
                continue;
            }
            try {
                items.add(switch (kind) {
                    case FEED -> feedItem(ref);
                    case LUCENE_INDEX -> new Item(kind, ref, 0, null, shards(ref.getUuid()), Set.of());
                    default -> new Item(kind, ref, 0, null, 0, Set.of());
                });
            } catch (final RuntimeException e) {
                passedOver.add(kind.said() + " '" + ref.getName() + "': it couldn't be read (" + reason(e) + ")");
            }
        }
        final Set<String> tidiedIndexes = new HashSet<>();
        items.stream()
                .filter(item -> item.kind() == Kind.LUCENE_INDEX || item.kind() == Kind.ELASTIC_INDEX)
                .forEach(item -> tidiedIndexes.add(item.doc().getUuid()));
        for (final Map<String, Object> doc : dashboards) {
            final DocRef ref = ref(doc);
            final Set<String> searched = searched(ref);
            String unproven = unproven(build, ref, Kind.DASHBOARD, sourceNames, moving);
            // A test index it searches stays when it isn't tidied up, and the dashboard with it; a production index it
            // searches (one the build verified into) keeps nothing.
            if (unproven == null && !tidiedIndexes.containsAll(searched.stream().filter(testDocs::contains).toList())) {
                unproven = "it searches a test index that isn't tidied up";
            }
            if (unproven != null) {
                passedOver.add(Kind.DASHBOARD.said() + " '" + ref.getName() + "': " + unproven);
            } else {
                items.add(new Item(Kind.DASHBOARD, ref, 0, null, 0, searched));
            }
        }
        final Set<String> movedPipelines = new HashSet<>();
        moving.forEach((uuid, type) -> {
            if (PipelineDoc.TYPE.equals(type)) {
                movedPipelines.add(uuid);
            }
        });
        // A new feed the promotion moves: the sample streams the build uploaded to it or stepped, and what the
        // build's pipelines made from them, go; the feed itself is promoted.
        final Set<String> pipelines = new HashSet<>();
        docs.stream()
                .filter(doc -> PipelineDoc.TYPE.equals(doc.get("type")))
                .forEach(doc -> pipelines.add(String.valueOf(doc.get("uuid"))));
        for (final Map<String, Object> doc : docs) {
            final String uuid = String.valueOf(doc.get("uuid"));
            if (!FeedDoc.TYPE.equals(moving.get(uuid)) || doc.get("working_copy_of") != null) {
                continue;
            }
            final DocRef ref = ref(doc);
            try {
                if (!build.equals(guard.buildOf(ref).orElse(null)) || !guard.tags(ref).contains(WriteGuard.MANAGED)) {
                    continue;
                }
                sampleItem(build, ref, pipelines, passedOver).ifPresent(items::add);
            } catch (final TooManyStreams e) {
                passedOver.add(Kind.SAMPLE_STREAMS.said() + " '" + ref.getName() + "': " + e.getMessage());
            } catch (final RuntimeException e) {
                passedOver.add(Kind.SAMPLE_STREAMS.said() + " '" + ref.getName() + "': they couldn't be read ("
                               + reason(e) + ")");
            }
        }
        // The build's survey doc, left in the workspace: a later build of the feed surveys it afresh.
        for (final Map<String, Object> doc : docs) {
            final String uuid = String.valueOf(doc.get("uuid"));
            if (!kept.contains(uuid) || !DocumentationDoc.TYPE.equals(doc.get("type"))
                || !FeedDocNames.isNamed(String.valueOf(doc.get("name")), FeedDocNames.SURVEY)) {
                continue;
            }
            final DocRef ref = ref(doc);
            if (!build.equals(guard.buildOf(ref).orElse(null))) {
                // Not the build's own survey doc: nothing to say.
                continue;
            }
            final String unproven = unproven(build, ref, Kind.SURVEY, sourceNames, Map.of());
            if (unproven == null) {
                items.add(new Item(Kind.SURVEY, ref, 0, null, 0, Set.of()));
            } else {
                passedOver.add(Kind.SURVEY.said() + " '" + ref.getName() + "': " + unproven);
            }
        }
        // What the build's own processor filters made, wherever it landed, and the filters themselves.
        final Set<String> testFeedNames = new HashSet<>();
        items.stream()
                .filter(item -> item.kind() == Kind.FEED)
                .forEach(item -> testFeedNames.add(item.doc().getName()));
        for (final Map<String, Object> doc : docs) {
            if (!PipelineDoc.TYPE.equals(doc.get("type"))) {
                continue;
            }
            final DocRef ref = ref(doc);
            try {
                processingItem(build, ref, testFeedNames, passedOver).ifPresent(items::add);
            } catch (final RuntimeException e) {
                passedOver.add(Kind.TEST_PROCESSING.said() + " of '" + ref.getName() + "': its processor filters "
                               + "couldn't be read (" + reason(e) + ")");
            }
        }
        return new Plan(true, List.copyOf(items), List.copyOf(passedOver), Set.copyOf(movedPipelines));
    }

    // The build's own processor filters on one of its pipelines (those made in the build for its samples and
    // reprocessing), with every stream they made, of any type and on any feed, and what was made from those at any
    // depth: empty for none. Told by the filter recorded on each stream, never by the pipeline (a promoted pipeline
    // keeps its UUID, and its production filters' streams are never touched). A filter still enabled with no end
    // time goes on processing what arrives: kept, with its streams, and said. Streams the pipeline made with no filter
    // recorded can't be told apart: listed for the user, not deleted. A test feed's streams are left to its own item.
    private Optional<Item> processingItem(final String build,
                                          final DocRef pipeline,
                                          final Set<String> testFeedNames,
                                          final List<String> passedOver) {
        if (filterWritesProvider == null || !build.equals(guard.buildOf(pipeline).orElse(null))) {
            return Optional.empty();
        }
        final List<Integer> ids = new ArrayList<>();
        boolean anyKept = false;
        for (final ProcessorFilter filter : filterWritesProvider.get().filters(pipeline)) {
            if (stillProcessing(filter)) {
                anyKept = true;
                passedOver.add(Kind.TEST_PROCESSING.said() + " of '" + pipeline.getName() + "': filter "
                               + filter.getId() + " is enabled with no end time, so it goes on processing what "
                               + "arrives: kept, with what it made (disable it in Stroom first)");
            } else {
                ids.add(filter.getId());
            }
        }
        final List<Long> unrecorded = unrecordedOutputs(pipeline, testFeedNames);
        if (!unrecorded.isEmpty()) {
            passedOver.add(Kind.TEST_PROCESSING.said() + " of '" + pipeline.getName() + "': " + (unrecorded.size() == 1
                    ? "stream "
                    : "streams ")
                           + String.join(", ", unrecorded.stream().map(String::valueOf).toList()) + " made by it with "
                           + "no processor filter recorded, so not told apart from production's: kept, to delete in "
                           + "Stroom's Data screen if they are the build's");
        }
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        final List<Long> streams = filterOutputs(ids, testFeedNames);
        final boolean whole = !anyKept && unrecorded.isEmpty();
        return Optional.of(new Item(Kind.TEST_PROCESSING, pipeline, streams.size(), null, 0, Set.of(), null,
                new Processing(List.copyOf(ids), List.copyOf(streams), Set.copyOf(testFeedNames), whole)));
    }

    // Whether a build filter goes on processing what arrives: enabled, selecting no stream ids, with no end time or
    // one still to come.
    private boolean stillProcessing(final ProcessorFilter filter) {
        if (!filter.isEnabled()
            || !ProcessorFilterWrites.selectedIds(ProcessorFilterWrites.expressionOf(filter)).isEmpty()) {
            return false;
        }
        final Long end = filter.getMaxMetaCreateTimeMs();
        return end == null || end == 0 || end > clockMs.getAsLong();
    }

    // The unlocked streams the filters made, and those made from them at any depth, but those on the test feeds
    // given (their own items mark them deleted): by id.
    private List<Long> filterOutputs(final List<Integer> filterIds, final Set<String> testFeedNames) {
        final ExpressionOperator.Builder any = ExpressionOperator.builder().op(ExpressionOperator.Op.OR);
        filterIds.forEach(id -> any.addIdTerm(MetaFields.META_PROCESSOR_FILTER_ID, Condition.EQUALS, id));
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addOperator(any.build())
                .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.UNLOCKED.getDisplayValue())
                .build();
        final FindMetaCriteria criteria = new FindMetaCriteria(expression);
        criteria.setPageRequest(new PageRequest(0, MAX_SAMPLE_OUTPUTS));
        final List<Long> made = new ArrayList<>();
        for (final Meta meta : NullSafe.list(NullSafe.get(metaServiceProvider.get().find(criteria),
                ResultPage::getValues))) {
            if (!testFeedNames.contains(meta.getFeedName())) {
                made.add(meta.getId());
            }
        }
        final List<Long> out = new ArrayList<>(made);
        descendantsOf(made).stream()
                .filter(id -> !out.contains(id))
                .forEach(out::add);
        return out;
    }

    // The unlocked streams made from the given ones, at any depth, by any pipeline: made from test data, they are
    // test data too.
    private List<Long> descendantsOf(final List<Long> parents) {
        final MetaService metaService = metaServiceProvider.get();
        final List<Long> out = new ArrayList<>();
        final Set<Long> seen = new HashSet<>(parents);
        final Deque<Long> pending = new ArrayDeque<>(parents);
        while (!pending.isEmpty() && out.size() < MAX_SAMPLE_OUTPUTS) {
            final long parent = pending.poll();
            final FindMetaCriteria criteria = new FindMetaCriteria(MetaExpressionUtil.createParentIdExpression(
                    parent, Status.UNLOCKED));
            criteria.setPageRequest(new PageRequest(0, MAX_SAMPLE_OUTPUTS));
            for (final Meta child : NullSafe.list(NullSafe.get(metaService.find(criteria), ResultPage::getValues))) {
                if (seen.add(child.getId())) {
                    out.add(child.getId());
                    pending.add(child.getId());
                }
            }
        }
        return out;
    }

    // The unlocked streams the pipeline made with no processor filter recorded, but those on the test feeds given.
    private List<Long> unrecordedOutputs(final DocRef pipeline, final Set<String> testFeedNames) {
        final FindMetaCriteria criteria = new FindMetaCriteria(MetaExpressionUtil.createPipelineExpression(pipeline));
        criteria.setPageRequest(new PageRequest(0, MAX_SAMPLE_OUTPUTS));
        return NullSafe.list(NullSafe.get(metaServiceProvider.get().find(criteria), ResultPage::getValues)).stream()
                .filter(meta -> meta.getProcessorFilterId() == null && !testFeedNames.contains(meta.getFeedName()))
                .map(Meta::getId)
                .toList();
    }

    /// What the layout says of the tidy-up and of the test feeds left in the workspace: the approval is bound to the
    /// layout, so to what the tidy-up will do.
    ///
    /// @param plan     The promotion's plan.
    /// @param testDocs The build's test documents ([#testDocs]).
    /// @param tidy     The tidy-up.
    /// @param counted  True for each item with its streams' count and size, or its shards' count, as of now (shown to
    ///                 the user); false for each by what it is and what is done to it only, which the approval is bound
    ///                 to (bound to the counts, a test feed still being written to would change the review on every
    ///                 call, and the promotion would never be approved).
    /// @return The note, or empty when there is nothing to say.
    static String layoutNote(final List<PromotionLayout.Step> plan,
                             final Set<String> testDocs,
                             final Plan tidy,
                             final boolean counted) {
        final StringBuilder sb = new StringBuilder();
        if (!tidy.items().isEmpty()) {
            sb.append("\n\nTidy-up after promotion (you can untick it in the approval):\n")
                    .append(String.join("\n", (counted
                            ? tidy.said()
                            : tidy.identities()).stream().map(line -> "- " + line).toList()));
        }
        if (tidy.on() && !tidy.passedOver().isEmpty()) {
            sb.append("\n\nNot tidied up, left in the workspace:\n")
                    .append(String.join("\n", tidy.passedOver().stream().map(line -> "- " + line).toList()));
        }
        final Set<String> tidied = new HashSet<>();
        tidy.items().forEach(item -> tidied.add(item.doc().getUuid()));
        final List<String> kept = plan.stream()
                .filter(step -> PromotionLayout.KEEP.equals(step.action())
                                && FeedDoc.TYPE.equals(step.doc().get("type")))
                .map(step -> String.valueOf(step.doc().get("uuid")))
                .filter(uuid -> testDocs.contains(uuid) && !tidied.contains(uuid))
                .map(uuid -> plan.stream()
                        .filter(step -> uuid.equals(String.valueOf(step.doc().get("uuid"))))
                        .map(step -> String.valueOf(step.doc().get("name")))
                        .findFirst()
                        .orElse(uuid))
                .toList();
        if (!kept.isEmpty()) {
            sb.append("\n\nThe build's test feed ").append(String.join(", ", kept)).append(" stays in the build's "
                                                                                         + "workspace: it holds only "
                                                                                         + "the sample's Events and "
                                                                                         + "is never promoted.");
        }
        return sb.toString();
    }

    /// Carries the tidy-up out, once the build is promoted: first what uses each item is checked again (what the
    /// promotion moved is outside the build now), then streams, then shards, then documents. An item something
    /// outside the build now uses is skipped, its later steps too. Never a reason for the promotion to fail: each
    /// failure is said in its item.
    ///
    /// @param build The build.
    /// @param plan  The tidy-up, as approved.
    /// @return What was done to each item: the streams marked deleted, the shards deleted, whether its document was
    /// deleted, and why not where it failed or was skipped.
    List<Map<String, Object>> apply(final String build, final Plan plan) {
        final Map<String, Map<String, Object>> results = new LinkedHashMap<>();
        final Set<String> failed = new HashSet<>();
        for (final Item item : plan.items()) {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("document", document(item));
            results.put(item.doc().getUuid(), result);
        }
        // 0. What uses each item, now the build is promoted: a promoted document using it keeps it.
        for (final Item item : plan.items()) {
            if (item.kind() == Kind.SAMPLE_STREAMS || item.kind() == Kind.TEST_PROCESSING) {
                // The feed or pipeline is promoted: what uses it now is production's, and only the build's own
                // samples, or test processing, go.
                continue;
            }
            final String outside = usedOutsideNow(build, item, plan.movedPipelines());
            if (outside != null) {
                final Map<String, Object> result = results.get(item.doc().getUuid());
                result.put("deleted", false);
                result.put("skipped", "left in the workspace: " + outside);
                failed.add(item.doc().getUuid());
            }
        }
        // 1. Each test feed's streams, marked deleted as the Data screen marks them.
        for (final Item item : plan.items()) {
            if (item.kind() == Kind.FEED) {
                step(item, results, failed, "marking its streams deleted", "streams_marked_deleted",
                        () -> (long) metaServiceProvider.get().updateStatus(new FindMetaCriteria(
                                MetaExpressionUtil.createFeedExpression(item.doc())), null, Status.DELETED));
            }
        }
        // 1b. A new feed's sample streams and what the build's pipelines made from them (made since the review too),
        // marked deleted the same way.
        for (final Item item : plan.items()) {
            if (item.kind() == Kind.SAMPLE_STREAMS && item.samples() != null) {
                step(item, results, failed, "marking its sample streams deleted", "streams_marked_deleted", () -> {
                    final Set<Long> ids = new LinkedHashSet<>(item.samples().uploaded());
                    ids.addAll(outputsOf(item.samples().uploaded(), item.samples().pipelines()));
                    return (long) metaServiceProvider.get().updateStatus(new FindMetaCriteria(
                            MetaExpressionUtil.createDataIdSetExpression(ids)), null, Status.DELETED);
                });
            }
        }
        // 1c. What the build's own processor filters made (made since the review too), wherever it landed, with what
        // was made from it, marked deleted the same way; then those filters deleted.
        for (final Item item : plan.items()) {
            if (item.kind() == Kind.TEST_PROCESSING && item.processing() != null) {
                final Processing processing = item.processing();
                step(item, results, failed, "marking the streams its test processing made deleted",
                        "streams_marked_deleted", () -> {
                            final Set<Long> ids = new LinkedHashSet<>(processing.streams());
                            ids.addAll(filterOutputs(processing.filters(), processing.testFeeds()));
                            return ids.isEmpty()
                                    ? 0L
                                    : (long) metaServiceProvider.get().updateStatus(new FindMetaCriteria(
                                            MetaExpressionUtil.createDataIdSetExpression(ids)), null, Status.DELETED);
                        });
                step(item, results, failed, "deleting its test processor filters", "filters_deleted", () -> {
                    long deleted = 0;
                    for (final Integer id : processing.filters()) {
                        if (filterWritesProvider.get().delete(id)) {
                            deleted++;
                        }
                    }
                    return deleted;
                });
            }
        }
        // 2. Each Lucene test index's shards, deleted as the Index Shards screen deletes them, on every node.
        for (final Item item : plan.items()) {
            if (item.kind() == Kind.LUCENE_INDEX) {
                step(item, results, failed, "deleting its shards", "shards_deleted",
                        () -> Objects.requireNonNullElse(indexResourceProvider.get().reset(item.doc().getUuid()),
                                0L));
            }
        }
        // 3. The documents: a dashboard before the index it searches, the indexes, then the feeds.
        final List<String> deleted = new ArrayList<>();
        for (final Kind kind : List.of(Kind.DASHBOARD, Kind.LUCENE_INDEX, Kind.ELASTIC_INDEX, Kind.FEED, Kind.SURVEY)) {
            for (final Item item : plan.items()) {
                final String uuid = item.doc().getUuid();
                if (item.kind() != kind || failed.contains(uuid)) {
                    continue;
                }
                final Map<String, Object> result = results.get(uuid);
                if (item.searched().stream().anyMatch(failed::contains)) {
                    result.put("deleted", false);
                    result.put("skipped", "left in the workspace: the test index it searches wasn't tidied up");
                    continue;
                }
                try {
                    guard.delete(item.doc());
                    if (guard.buildOf(item.doc()).isPresent()) {
                        throw new IllegalStateException("Stroom didn't delete it");
                    }
                    result.put("deleted", true);
                    deleted.add(uuid);
                } catch (final RuntimeException e) {
                    failed(result, failed, uuid, "deleting it", e);
                }
            }
        }
        if (!deleted.isEmpty()) {
            try {
                // What the build's record kept of them meant something only while they were there.
                records.forget(build, deleted);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("The record of build {} kept the tidied documents: {}", build,
                        e.getMessage()));
            }
        }
        return List.copyOf(results.values());
    }

    // One step of an item, carried out unless an earlier one failed: its count put in the item's result.
    private static void step(final Item item,
                             final Map<String, Map<String, Object>> results,
                             final Set<String> failed,
                             final String doing,
                             final String key,
                             final Step step) {
        final String uuid = item.doc().getUuid();
        if (failed.contains(uuid)) {
            return;
        }
        try {
            results.get(uuid).put(key, step.run());
        } catch (final RuntimeException e) {
            failed(results.get(uuid), failed, uuid, doing, e);
        }
    }

    private static void failed(final Map<String, Object> result,
                               final Set<String> failed,
                               final String uuid,
                               final String doing,
                               final RuntimeException e) {
        LOGGER.warn(() -> LogUtil.message("Tidy-up of {} failed {}: {}", result.get("document"), doing,
                reason(e)), e);
        failed.add(uuid);
        result.put("deleted", false);
        result.put("failed", doing + ": " + reason(e) + " (its later steps were skipped; it is left in the "
                             + "workspace)");
    }

    // What uses an item from outside the build once it is promoted, as the reason it is left; null for nothing. A
    // pipeline the promotion moved isn't said for its processor filters: those made in the build read the sample's
    // streams only for the build, and its Events no longer go to the test feed (a property naming the test feed,
    // which the promotion doesn't rewrite, is still said).
    private String usedOutsideNow(final String build, final Item item, final Set<String> movedPipelines) {
        try {
            final List<String> outside = usedOutside(build, item.doc(), item.kind() == Kind.FEED, Map.of(),
                    movedPipelines);
            return outside.isEmpty()
                    ? null
                    : "used outside the build since it was promoted, by " + String.join(", ", outside);
        } catch (final RuntimeException e) {
            return "what uses it since the build was promoted couldn't be checked (" + reason(e) + ")";
        }
    }

    // Why a test document isn't proven the build's own to tidy up, or null when it is: in the build's workspace,
    // made by the tools, not a feed the build works from, and used by nothing outside the build, nor by what the
    // promotion moves there (but a pipeline: what it names of the build's is rewritten as it is promoted, and is
    // checked again once it is).
    private String unproven(final String build,
                            final DocRef ref,
                            final Kind kind,
                            final Set<String> sources,
                            final Map<String, String> moving) {
        try {
            if (!build.equals(guard.buildOf(ref).orElse(null))) {
                return "it isn't in the build's workspace";
            }
            if (!guard.tags(ref).contains(WriteGuard.MANAGED)) {
                return "the tools didn't make it";
            }
            if (kind == Kind.FEED && sources.contains(NullSafe.string(ref.getName()).toLowerCase(Locale.ROOT))) {
                return "it is a feed the build works from";
            }
            final List<String> outside = usedOutside(build, ref, kind == Kind.FEED, moving, Set.of());
            return outside.isEmpty()
                    ? null
                    : "used outside the build, by " + String.join(", ", outside);
        } catch (final RuntimeException e) {
            return "what uses it couldn't be checked (" + reason(e) + ")";
        }
    }

    // What uses the document from outside the build: a document naming it (a pipeline, a dashboard), and for a
    // feed, a pipeline whose processor filter reads it. A document of the build the promotion moves (moving, by UUID,
    // with its type), but a pipeline, uses it from production too. The processor filters of the pipelines passed
    // over (by UUID) are not said.
    private List<String> usedOutside(final String build,
                                     final DocRef ref,
                                     final boolean feed,
                                     final Map<String, String> moving,
                                     final Set<String> passedOverFilters) {
        final List<String> out = new ArrayList<>();
        final DependencyCriteria criteria = new DependencyCriteria();
        criteria.setPageRequest(new PageRequest(0, MAX_DEPENDANTS));
        criteria.setPartialName(DependencyCriteria.FIELD_DEF_TO_UUID.getFilterQualifier() + ":=" + ref.getUuid());
        final ResultPage<Dependency> page = dependenciesProvider.get().fetchDependencies(criteria, Set.of());
        for (final Dependency dependency : NullSafe.list(NullSafe.get(page, ResultPage::getValues))) {
            final DocRef from = dependency.getFrom();
            if (from == null || dependency.getTo() == null || !ref.getUuid().equals(dependency.getTo().getUuid())
                || ProcessorFilter.ENTITY_TYPE.equals(from.getType())) {
                // A processor filter is told by its pipeline, below.
                continue;
            }
            final String named = from.getType() + " '" + NullSafe.nonBlankStringElse(from.getName(), from.getUuid())
                                 + "'";
            if (!build.equals(guard.buildOf(from).orElse(null))) {
                out.add(named);
            } else if (moving.containsKey(from.getUuid()) && !PipelineDoc.TYPE.equals(moving.get(from.getUuid()))) {
                out.add(named + " (the promotion moves it to production)");
            }
        }
        if (feed) {
            final ProcessorFilters filters = processorFiltersProvider.get();
            if (!filters.canManageProcessors()) {
                throw new IllegalStateException("the processor filters reading it need Manage Processors");
            }
            for (final Map<String, Object> pipeline : filters.pipelinesReading(ref.getName(),
                    this::readsLiveStreams)) {
                final DocRef pipelineRef = new DocRef(PipelineDoc.TYPE, String.valueOf(pipeline.get("uuid")),
                        Objects.toString(pipeline.get("name"), null));
                if (!build.equals(guard.buildOf(pipelineRef).orElse(null))
                    && !passedOverFilters.contains(pipelineRef.getUuid())) {
                    out.add("pipeline '" + pipelineRef.getName() + "' (its processor filter reads it)");
                }
            }
        }
        return out;
    }

    /// Whether a processor filter still reads what it names: a filter selecting streams by id with no Feed term of its
    /// own (a build's sample filter) reads only those streams, so it reads none once every one of them is deleted.
    /// Otherwise an earlier build's sample filter, left on its indexing pipeline when that build was promoted and
    /// selecting a stream of the earlier build's test feed deleted by its tidy-up, would make a later build's test
    /// feed, named the same, read by the production pipeline and never tidied up.
    ///
    /// @param filter A processor filter.
    /// @return False only for a filter by stream id whose streams are all deleted (or gone).
    boolean readsLiveStreams(final ProcessorFilter filter) {
        final Set<Long> ids = ProcessorFilterWrites.selectedIds(ProcessorFilterWrites.expressionOf(filter));
        final boolean namesFeed = ProcessorFilters.terms(filter).stream()
                .anyMatch(term -> MetaFields.FEED.getFldName().equals(term.getField()));
        if (ids.isEmpty() || namesFeed) {
            return true;
        }
        final MetaService metaService = metaServiceProvider.get();
        for (final Long id : ids) {
            try {
                final Meta meta = metaService.getMeta(id, true);
                if (meta != null && meta.getStatus() != Status.DELETED) {
                    return true;
                }
            } catch (final RuntimeException e) {
                // Unread: taken to read it.
                LOGGER.debug(() -> LogUtil.message("Stream {} not read: {}", id, e.getMessage()));
                return true;
            }
        }
        return false;
    }

    // A new feed's sample streams: its raw streams Stroom's Upload stored (the UploadedBy receipt header) that the
    // build uploaded or stepped as its sample (BuildRecords#buildSampleStreams), never a stream received from a
    // source or one someone else uploaded (real historical data goes in through the same Upload), with the streams
    // the build's pipelines made from them; empty for none, or where its streams' headers can't be read. Other
    // uploaded streams are kept, and said in passedOver where none is the build's.
    private Optional<Item> sampleItem(final String build,
                                      final DocRef feed,
                                      final Set<String> pipelines,
                                      final List<String> passedOver) {
        if (streamReaderProvider == null) {
            return Optional.empty();
        }
        final MetaService metaService = metaServiceProvider.get();
        final FindMetaCriteria criteria = new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(feed));
        criteria.setPageRequest(new PageRequest(0, MAX_SAMPLE_STREAMS + 1));
        final List<Meta> metas = NullSafe.list(NullSafe.get(metaService.find(criteria), ResultPage::getValues));
        final List<Meta> raw = metas.stream()
                .filter(meta -> meta.getParentMetaId() == null && meta.getStatus() == Status.UNLOCKED)
                .toList();
        if (metas.size() > MAX_SAMPLE_STREAMS) {
            throw new TooManyStreams("more than " + MAX_SAMPLE_STREAMS + " streams to tell the uploaded samples "
                                     + "from (they stay with the feed: delete them in Stroom's Data screen)");
        }
        final StreamReader streamReader = streamReaderProvider.get();
        final Set<Long> builds = records.buildSampleStreams(build, feed.getUuid());
        final List<Long> uploaded = new ArrayList<>();
        int others = 0;
        for (final Meta meta : raw) {
            final Object headers = streamReader.streamAttributes(meta.getId()).get("attributes");
            if (headers instanceof final Map<?, ?> map && map.containsKey(UPLOADED_BY)) {
                if (builds.contains(meta.getId())) {
                    uploaded.add(meta.getId());
                } else {
                    others++;
                }
            }
        }
        if (uploaded.isEmpty()) {
            if (others > 0) {
                passedOver.add(Kind.SAMPLE_STREAMS.said() + " '" + feed.getName() + "': " + Samples.kept(others)
                               + "; none is one the build uploaded or stepped");
            }
            return Optional.empty();
        }
        final List<Long> outputs = outputsOf(uploaded, pipelines);
        return Optional.of(new Item(Kind.SAMPLE_STREAMS, feed, uploaded.size() + outputs.size(), null, 0,
                Set.of(), new Samples(List.copyOf(uploaded), Set.copyOf(pipelines), others)));
    }

    // The streams the build's pipelines made from the given streams, at any depth (Events, then what reads those):
    // each still there, by its parent stream and the pipeline that made it.
    private List<Long> outputsOf(final List<Long> parents, final Set<String> pipelines) {
        final MetaService metaService = metaServiceProvider.get();
        final List<Long> out = new ArrayList<>();
        final Set<Long> seen = new HashSet<>(parents);
        final Deque<Long> pending = new ArrayDeque<>(parents);
        while (!pending.isEmpty() && out.size() < MAX_SAMPLE_OUTPUTS) {
            final long parent = pending.poll();
            final FindMetaCriteria criteria = new FindMetaCriteria(MetaExpressionUtil.createParentIdExpression(
                    parent, Status.UNLOCKED));
            criteria.setPageRequest(new PageRequest(0, MAX_SAMPLE_OUTPUTS));
            for (final Meta child : NullSafe.list(NullSafe.get(metaService.find(criteria), ResultPage::getValues))) {
                if (pipelines.contains(child.getPipelineUuid()) && seen.add(child.getId())) {
                    out.add(child.getId());
                    pending.add(child.getId());
                }
            }
        }
        return out;
    }

    // A test feed with its unlocked streams' count and size, as its Data tab finds them.
    private Item feedItem(final DocRef feed) {
        final MetaService metaService = metaServiceProvider.get();
        long count = 0;
        long bytes = 0;
        boolean sized = true;
        for (int offset = 0; offset < MAX_STREAMS_SIZED; offset += STREAM_PAGE) {
            final FindMetaCriteria criteria = new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(feed));
            criteria.setPageRequest(new PageRequest(offset, STREAM_PAGE));
            final List<MetaRow> rows = NullSafe.list(NullSafe.get(metaService.findRows(criteria),
                    ResultPage::getValues));
            for (final MetaRow row : rows) {
                count++;
                final String size = row.getAttributeValue(MetaFields.FILE_SIZE.getFldName());
                if (NullSafe.isNonBlankString(size) && size.strip().chars().allMatch(Character::isDigit)) {
                    bytes += Long.parseLong(size.strip());
                } else {
                    sized = false;
                }
            }
            if (rows.size() < STREAM_PAGE) {
                return new Item(Kind.FEED, feed, count, sized
                        ? bytes
                        : null, 0, Set.of());
            }
        }
        // More than are read for their size: counted as Stroom counts them, the size not known.
        final long all = metaService.getSelectionSummary(new FindMetaCriteria(
                MetaExpressionUtil.createFeedExpression(feed))).getItemCount();
        return new Item(Kind.FEED, feed, all, null, 0, Set.of());
    }

    // The shards of a Lucene index not marked deleted, on any node.
    private int shards(final String indexUuid) {
        final ResultPage<IndexShard> shards = indexResourceProvider.get().find(FindIndexShardCriteria.builder()
                .indexUuidSet(new Selection<>(false, Set.of(indexUuid)))
                .build());
        return (int) NullSafe.list(NullSafe.get(shards, ResultPage::getValues)).stream()
                .filter(shard -> shard.getStatus() != IndexShard.IndexShardStatus.DELETED)
                .count();
    }

    // The indexes a dashboard's queries search.
    private Set<String> searched(final DocRef dashboard) {
        final Set<String> found = new LinkedHashSet<>();
        try {
            documentAccess.read(dashboard, DashboardDoc.class)
                    .map(DashboardDoc::getDashboardConfig)
                    .ifPresent(config -> {
                        for (final ComponentConfig component : NullSafe.list(config.getComponents())) {
                            if (component.getSettings() instanceof final QueryComponentSettings query
                                && query.getDataSource() != null) {
                                found.add(query.getDataSource().getUuid());
                            }
                        }
                    });
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read dashboard {}: {}", dashboard, e.getMessage()));
        }
        return found;
    }

    private static Kind kindOf(final String type) {
        if (FeedDoc.TYPE.equals(type)) {
            return Kind.FEED;
        } else if (LuceneIndexDoc.TYPE.equals(type)) {
            return Kind.LUCENE_INDEX;
        } else if (ElasticIndexDoc.TYPE.equals(type)) {
            return Kind.ELASTIC_INDEX;
        }
        return null;
    }

    private static String reason(final RuntimeException e) {
        return NullSafe.nonBlankStringElse(e.getMessage(), e.getClass().getSimpleName());
    }

    /// The new feeds whose uploaded sample streams a tidy-up marked deleted ([Kind#SAMPLE_STREAMS]): nothing of
    /// the build's is left in them for a promoted filter to process again.
    ///
    /// @param plan    The tidy-up planned.
    /// @param tidied  What [#apply] did with it; empty where it wasn't done.
    /// @return The names of those feeds; empty for none.
    static Set<String> samplesTidied(final Plan plan, final List<Map<String, Object>> tidied) {
        final Set<String> marked = tidied.stream()
                .filter(result -> result.get("streams_marked_deleted") != null && result.get("failed") == null)
                .map(result -> String.valueOf(result.get("document")))
                .collect(Collectors.toSet());
        return plan.items().stream()
                .filter(item -> item.kind() == Kind.SAMPLE_STREAMS && marked.contains(document(item)))
                .map(item -> item.doc().getName())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /// The pipelines whose every stream made in the build a tidy-up marked deleted: the build's test processing on
    /// each ([Kind#TEST_PROCESSING]) was whole (no filter of the build's kept running, no stream made with no filter
    /// recorded) and done, and so was every test feed's ([Kind#FEED]), where the rest of what the build's filters made
    /// went. A promoted filter reading such a pipeline's Events has none of the build's left to read again.
    ///
    /// @param plan   The tidy-up planned.
    /// @param tidied What [#apply] did with it; empty where it wasn't done.
    /// @return The UUIDs of those pipelines; empty for none.
    static Set<String> eventsTidied(final Plan plan, final List<Map<String, Object>> tidied) {
        final Set<String> marked = tidied.stream()
                .filter(result -> result.get("streams_marked_deleted") != null && result.get("failed") == null)
                .map(result -> String.valueOf(result.get("document")))
                .collect(Collectors.toSet());
        final boolean feedsTidied = plan.items().stream()
                .filter(item -> item.kind() == Kind.FEED)
                .allMatch(item -> marked.contains(document(item)));
        if (!feedsTidied) {
            return Set.of();
        }
        return plan.items().stream()
                .filter(item -> item.kind() == Kind.TEST_PROCESSING && item.processing() != null
                                && item.processing().whole() && marked.contains(document(item)))
                .map(item -> item.doc().getUuid())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    // An item's document, as its tidy-up result names it.
    private static String document(final Item item) {
        final String named = PromotionLinks.kindOf(item.doc().getType(), null) + " '" + item.doc().getName() + "'";
        if (item.kind() == Kind.TEST_PROCESSING && item.processing() != null) {
            return (item.processing().filters().size() == 1
                    ? "test processor filter "
                    : "test processor filters ") + Processing.ids(item.processing().filters()) + " of " + named;
        }
        return named;
    }

    /// What the tidy-up would have removed, as the user is shown it once the build is promoted with the tidy-up
    /// unticked: each kept by what it is and where it is. A new feed's samples are on the promoted feed, and the
    /// build's test processing is on its pipeline, promoted or not; only the rest is in the build's workspace (whose
    /// folder goes once nothing else is left in it).
    ///
    /// @param tidy The tidy-up, not carried out.
    /// @return The section, as Markdown; empty for nothing to tidy.
    static String keptShown(final Plan tidy) {
        if (tidy.items().isEmpty()) {
            return "";
        }
        final List<String> kept = new ArrayList<>();
        for (final Item item : tidy.items()) {
            final String named = PromotionLinks.capitalised(item.kind().said()) + " '" + item.doc().getName() + "'";
            final String line = switch (item.kind()) {
                case SAMPLE_STREAMS -> {
                    final int uploaded = item.samples().uploaded().size();
                    yield "The build's sample on feed '" + item.doc().getName() + "' (promoted): its "
                          + counted(uploaded, "uploaded sample stream") + " and "
                          + counted(item.streams() - uploaded, "stream") + " the build's pipelines made from "
                          + (uploaded == 1
                            ? "it"
                            : "them");
                }
                case TEST_PROCESSING -> {
                    final List<Integer> filters = item.processing().filters();
                    yield PromotionLinks.capitalised("test " + filtersSaid(filters)) + " of pipeline '"
                          + item.doc().getName() + "' (" + (tidy.movedPipelines().contains(item.doc().getUuid())
                            ? "promoted"
                            : "in the build's workspace") + ")" + (item.streams() > 0
                            ? ", and the " + counted(item.streams(), "stream") + " " + (filters.size() == 1
                            ? "its"
                            : "their") + " processing made"
                            : "");
                }
                case FEED -> named + (item.streams() > 0
                        ? " and its " + counted(item.streams(), "stream")
                        : "") + ", in the build's workspace";
                case LUCENE_INDEX -> named + (item.shards() > 0
                        ? " and its " + counted(item.shards(), "shard")
                        : "") + ", in the build's workspace";
                case ELASTIC_INDEX, DASHBOARD, SURVEY -> named + ", in the build's workspace";
            };
            kept.add("- " + line + ".");
        }
        return "#### Test data kept\n\nAs you chose, none of the build's test data was deleted:\n"
               + String.join("\n", kept);
    }

    /// What the tidy-up did, as the user is shown it once the build is promoted: what it removed, in the past tense,
    /// then what it couldn't remove, and why, each under its own heading.
    ///
    /// @param tidied What it did to each item ([#apply]).
    /// @return The sections, as Markdown; empty for nothing tidied.
    static String tidiedShown(final List<Map<String, Object>> tidied) {
        final List<String> removed = new ArrayList<>();
        final List<String> left = new ArrayList<>();
        for (final Map<String, Object> item : NullSafe.list(tidied)) {
            final String document = String.valueOf(item.get("document"));
            final Object why = item.get("failed") != null
                    ? item.get("failed")
                    : item.get("skipped");
            if (why != null) {
                left.add("- " + PromotionLinks.capitalised(document) + ": "
                         + String.valueOf(why).replaceFirst("^left in the workspace: ", "") + ".");
                continue;
            }
            final long streams = count(item.get("streams_marked_deleted"));
            final long shards = count(item.get("shards_deleted"));
            final String line;
            if (Boolean.TRUE.equals(item.get("deleted")) || item.get("filters_deleted") != null) {
                final String whose = item.get("filters_deleted") != null
                        ? "the " + counted(streams, "stream") + " they made"
                        : "its " + counted(streams, "stream");
                line = "Deleted " + document + (streams > 0
                        ? ", and marked " + whose + " deleted"
                        : "") + (shards > 0
                        ? ", and deleted its " + counted(shards, "shard")
                        : "");
            } else if (streams > 0) {
                line = "Marked deleted the " + counted(streams, "stream") + " of the build's sample on "
                       + document + ", and what was made from them";
            } else {
                continue;
            }
            removed.add("- " + line + ".");
        }
        final List<String> out = new ArrayList<>();
        if (!removed.isEmpty()) {
            out.add("#### Test data removed\n\n" + String.join("\n", removed));
        }
        if (!left.isEmpty()) {
            out.add("#### Test data not removed, left in the workspace\n\n" + String.join("\n", left));
        }
        return String.join("\n\n", out);
    }

    // A count in a tidy-up's result, 0 for none.
    private static long count(final Object value) {
        return value instanceof final Number number
                ? number.longValue()
                : 0L;
    }

    // Processor filters by id, e.g. "processor filter 4", "processor filters 4, 5".
    private static String filtersSaid(final List<Integer> ids) {
        return (ids.size() == 1
                ? "processor filter "
                : "processor filters ") + Processing.ids(ids);
    }

    // A count with its noun, e.g. "1 stream", "12 streams".
    private static String counted(final long count, final String noun) {
        return count + " " + noun + (count == 1
                ? ""
                : "s");
    }

    private static DocRef ref(final Map<String, Object> doc) {
        return new DocRef(String.valueOf(doc.get("type")), String.valueOf(doc.get("uuid")),
                Objects.toString(doc.get("name"), null));
    }


    // --------------------------------------------------------------------------------


    /// The kinds of thing tidied up.
    enum Kind {
        /// A test feed: its streams marked deleted, then the feed deleted.
        FEED("test feed"),
        /// A Lucene test index: its shards deleted, then the index doc deleted.
        LUCENE_INDEX("test index"),
        /// An Elastic Index doc made for testing: the doc deleted, its index on the cluster left as it is.
        ELASTIC_INDEX("test index doc"),
        /// A verification dashboard on test indexes: deleted.
        DASHBOARD("verification dashboard"),
        /// A new feed the build promotes: the sample streams the build uploaded to it or stepped, and what the
        /// build's pipelines made from them, marked deleted; the feed itself is promoted.
        SAMPLE_STREAMS("new feed's sample streams"),
        /// The build's survey doc, left in the workspace: deleted (a later build of the feed surveys it afresh).
        SURVEY("survey doc"),
        /// What the build's own processor filters on one of its pipelines made, wherever it landed, and what was made
        /// from it: marked deleted, then those filters deleted.
        TEST_PROCESSING("the build's test processing");

        private final String said;

        Kind(final String said) {
            this.said = said;
        }

        /// @return The kind, as the review says it, e.g. `test feed`.
        String said() {
            return said;
        }
    }

    /// One thing tidied up.
    ///
    /// @param kind     What it is.
    /// @param doc      Its document.
    /// @param streams  A test feed's unlocked streams.
    /// @param bytes    Their total size, or null when it isn't known.
    /// @param shards   A Lucene test index's shards.
    /// @param searched The indexes a dashboard searches.
    /// @param samples    A new feed's uploaded sample streams, or null for another kind.
    /// @param processing The build's test processing on a pipeline, or null for another kind.
    record Item(Kind kind,
                DocRef doc,
                long streams,
                Long bytes,
                int shards,
                Set<String> searched,
                Samples samples,
                Processing processing) {

        /// One thing tidied up, other than a new feed's sample streams.
        ///
        /// @param kind     What it is.
        /// @param doc      Its document.
        /// @param streams  A test feed's unlocked streams.
        /// @param bytes    Their total size, or null when it isn't known.
        /// @param shards   A Lucene test index's shards.
        /// @param searched The indexes a dashboard searches.
        Item(final Kind kind, final DocRef doc, final long streams, final Long bytes, final int shards,
             final Set<String> searched) {
            this(kind, doc, streams, bytes, shards, searched, null, null);
        }

        /// One thing tidied up, a new feed's sample streams among them.
        ///
        /// @param kind     What it is.
        /// @param doc      Its document.
        /// @param streams  A test feed's unlocked streams, or a new feed's samples and what was made from them.
        /// @param bytes    Their total size, or null when it isn't known.
        /// @param shards   A Lucene test index's shards.
        /// @param searched The indexes a dashboard searches.
        /// @param samples  A new feed's uploaded sample streams, or null for another kind.
        Item(final Kind kind, final DocRef doc, final long streams, final Long bytes, final int shards,
             final Set<String> searched, final Samples samples) {
            this(kind, doc, streams, bytes, shards, searched, samples, null);
        }

        /// @return What it is and what will be done to it, without the counts that change as processing goes on: what
        /// the approval is bound to.
        String identity() {
            final String named = kind.said() + " '" + doc.getName() + "' (" + doc.getUuid() + ")";
            return switch (kind) {
                case FEED -> named + ": its streams marked deleted, then the feed deleted";
                case LUCENE_INDEX -> named + ": its shards deleted, then the index doc deleted";
                case ELASTIC_INDEX -> named + ": deleted (its index on the cluster is left as it is)";
                case DASHBOARD -> named + ": deleted";
                case SAMPLE_STREAMS -> named + ": the streams the build uploaded to it or stepped, and what the "
                                       + "build's pipelines made from them, marked deleted (the feed is promoted)";
                case SURVEY -> named + ": deleted";
                case TEST_PROCESSING -> kind.said() + " of pipeline '" + doc.getName() + "' (" + doc.getUuid()
                                        + "): what its " + filtersSaid(processing.filters())
                                        + " made, on any feed, and what was made from that, marked deleted, then "
                                        + "those filters deleted";
            };
        }

        /// @return What the review says will be done to it.
        String said() {
            final String named = kind.said() + " '" + doc.getName() + "'";
            return switch (kind) {
                case FEED -> named + ": " + (streams == 0
                        ? "it has no streams; the feed deleted"
                        : "its " + counted(streams, "stream") + " (" + (bytes == null
                        ? "size not known"
                        : FeedVolumes.size(bytes)) + ") marked deleted, as Stroom's Data screen deletes them (data "
                          + "retention purges them later), then the feed deleted");
                case LUCENE_INDEX -> named + ": its " + counted(shards, "shard") + " deleted, then the index doc "
                                     + "deleted";
                case ELASTIC_INDEX -> named + ": deleted (its index on the cluster is left as it is)";
                case DASHBOARD -> named + ": deleted";
                case SAMPLE_STREAMS -> named + ": its " + counted(samples.uploaded().size(), "uploaded sample stream")
                                       + " and " + counted(streams - samples.uploaded().size(), "stream")
                                       + " the build's pipelines made from them marked deleted, as Stroom's Data "
                                       + "screen deletes them (data retention purges them later); the feed is "
                                       + "promoted, and any other stream "
                                       + "in it is left" + (samples.othersKept() > 0
                        ? ": " + Samples.kept(samples.othersKept()) + ", not uploaded or stepped by the build"
                        : "");
                case SURVEY -> named + ": deleted (a later build of the feed surveys it afresh)";
                case TEST_PROCESSING -> kind.said() + " of pipeline '" + doc.getName() + "': the "
                                        + counted(streams, "stream") + " its " + filtersSaid(processing.filters())
                                        + " made (any type, on any feed but a test feed tidied up above) and what was "
                                        + "made from them marked deleted, as Stroom's Data screen deletes them (data "
                                        + "retention purges them later), then those filters deleted (the pipeline's "
                                        + "production filters and what they make are never touched)";
            };
        }
    }

    /// A new feed's sample streams ([Kind#SAMPLE_STREAMS]).
    ///
    /// @param uploaded   The raw streams Stroom's Upload stored in it that the build uploaded or stepped, by id.
    /// @param pipelines  The build's pipelines, by UUID: only what they made from the samples goes with them.
    /// @param othersKept The other streams uploaded to it, kept.
    record Samples(List<Long> uploaded, Set<String> pipelines, int othersKept) {

        /// @param others Streams uploaded to a new feed that aren't the build's.
        /// @return Them, as the review says they are kept.
        static String kept(final int others) {
            return counted(others, "other uploaded stream") + " kept";
        }

    }

    /// The build's test processing on one of its pipelines ([Kind#TEST_PROCESSING]).
    ///
    /// @param filters   The build's own processor filters on it, by id.
    /// @param streams   The unlocked streams they made, and those made from them, as of the review, by id.
    /// @param testFeeds The test feeds tidied up as items of their own, whose streams are left to them.
    /// @param whole     True if these are all the build's filters on it, and it made no stream with no filter recorded:
    ///                  tidied up, nothing it made in the build is left.
    record Processing(List<Integer> filters, List<Long> streams, Set<String> testFeeds, boolean whole) {

        /// The build's test processing on a pipeline, all of it.
        ///
        /// @param filters   The build's own processor filters on it, by id.
        /// @param streams   The unlocked streams they made, and those made from them, as of the review, by id.
        /// @param testFeeds The test feeds tidied up as items of their own, whose streams are left to them.
        Processing(final List<Integer> filters, final List<Long> streams, final Set<String> testFeeds) {
            this(filters, streams, testFeeds, true);
        }

        /// @param ids Filter ids.
        /// @return They, as the review says them, e.g. `184, 185`.
        static String ids(final List<Integer> ids) {
            return String.join(", ", ids.stream().map(String::valueOf).toList());
        }
    }

    // More streams in a new feed than are read to tell its uploaded samples.
    private static final class TooManyStreams extends RuntimeException {

        TooManyStreams(final String message) {
            super(message);
        }
    }

    /// The tidy-up a promotion does.
    ///
    /// @param on             False when the user turned it off (`tidy_up=false`).
    /// @param items          What is tidied up, in order.
    /// @param passedOver     Each test document left in the workspace, with why.
    /// @param movedPipelines The pipelines the promotion moves to production, by UUID: their processor filters,
    ///                       made in the build, don't keep a test feed once promoted.
    record Plan(boolean on, List<Item> items, List<String> passedOver, Set<String> movedPipelines) {

        /// The tidy-up turned off: nothing tidied.
        static final Plan OFF = new Plan(false, List.of(), List.of(), Set.of());

        /// @return What the review says of each item.
        List<String> said() {
            return items.stream().map(Item::said).toList();
        }

        /// @return The UUIDs of the items' documents.
        Set<String> documents() {
            final Set<String> out = new LinkedHashSet<>();
            items.forEach(item -> out.add(item.doc().getUuid()));
            return out;
        }

        /// @return What each item is and what is done to it, without its counts ([Item#identity]).
        List<String> identities() {
            return items.stream().map(Item::identity).toList();
        }

        /// @param details The approval's details, shown right above its form (forms are short plain text).
        /// @return They, with each item the tidy-up deletes listed.
        Map<String, Object> inForm(final Map<String, Object> details) {
            if (!items.isEmpty()) {
                details.put("tidy-up after promotion", new Consent.Listed(said()));
            }
            return details;
        }

        /// @param approval The approval.
        /// @return It, offering the tidy-up as a choice, ticked to start, when there is something to tidy up.
        Consent.Request offeredIn(final Consent.Request approval) {
            return items.isEmpty()
                    ? approval
                    : approval.withOption(TIDY_UP, CHOICE_TITLE, true);
        }

        /// @param tidied What the tidy-up did to each item, in their order ([PromotionTidyUp#apply]).
        /// @return The UUIDs of the items it deleted.
        Set<String> deleted(final List<Map<String, Object>> tidied) {
            final Set<String> deleted = new HashSet<>();
            for (int i = 0; i < Math.min(items.size(), tidied.size()); i++) {
                if (Boolean.TRUE.equals(tidied.get(i).get("deleted"))) {
                    deleted.add(items.get(i).doc().getUuid());
                }
            }
            return deleted;
        }

        /// What the promotion's result says of the tidy-up.
        ///
        /// @param result  The result.
        /// @param done    True if the tidy-up was carried out.
        /// @param tidied  What it did to each item ([PromotionTidyUp#apply]).
        void report(final Map<String, Object> result, final boolean done, final List<Map<String, Object>> tidied) {
            if (done) {
                result.put("tidied_up", tidied);
            } else if (!items.isEmpty()) {
                result.put("tidy_up", "not done, as the user chose: the build's test data is kept, each where the "
                                      + "table's 'Test data kept' says");
            }
        }
    }

    // A step of an item, giving its count.
    @FunctionalInterface
    private interface Step {

        long run();
    }
}
