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
import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.generation.ModuleChecks;
import stroom.ai.impl.tools.generation.SourceTypeModule;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.shared.AiToolCategory;
import stroom.dashboard.shared.DashboardDoc;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.ExplorerConstants;
import stroom.explorer.shared.ExplorerNode;
import stroom.feed.shared.FeedDoc;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.query.api.ExpressionTerm;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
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
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// `promote_build` - promotes a build out of the workspace once the user has seen where everything goes and approved
/// it. New documents are moved to their destination folders, working copies written back over their originals after a
/// backup, and feed-wide processor filters made, disabled, for the promoted pipelines: all through Stroom's explorer
/// and stores as the user, once they approve the layout in a short form bound to it. Then it tidies up after itself
/// ([PromotionTidyUp], unless the user turns it off).
class PromoteBuildTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PromoteBuildTool.class);

    static final String BUILD_ARG = "build";
    static final String DESTINATIONS_ARG = "destinations";
    static final String REVIEWED_ARG = "reviewed";
    /// What a working copy's write-back takes from it.
    static final List<String> WRITTEN_BACK = List.of("data", "converterType", "documentation", "description");
    // A promoted pipeline and the code it runs: never written back from a working copy.
    private static final Set<String> CODE_TYPES = Set.of(PipelineDoc.TYPE, XsltDoc.TYPE, TextConverterDoc.TYPE);

    private static final String KEEP = "keep";
    // The status of the result once promoted: content for the user to see as it is.
    // The status of a finished promotion: its table shown to the user as it is (by Stroom AI's chat itself).
    private static final String PROMOTED = "promoted";
    // How the agent closes a promotion: plainly, pointing at the table, which says the rest.
    // The status of a repeat call on a build promoted with nothing new in it since.
    static final String ALREADY_PROMOTED = "already_promoted";
    // What the chat remembers of the latest layout shown for a build: its review id.
    private static final String LAYOUT_SHOWN = "layout shown";
    private static final String REVIEW_ID = "review_id";
    // And the digest of everything that review showed but its hint.
    private static final String SHOWN = "shown";
    // What the chat remembers of where a build of feeds in different folders puts its shared documents.
    private static final String SHARED_FOLDER = "shared folder";
    private static final String FOLDER = "folder";
    private static final String DESCRIBED_IN_PLACE = "described_in_place";
    // What becomes of a build's test feed.
    private static final String TEST_FEED_KEPT = "left in the workspace: the build's test feed, never promoted";
    private static final String TEST_INDEX_KEPT = "left in the workspace: the build's test index, never promoted";
    // The review's and the result's lines on the indexes of the build's Elastic Index docs made to test with.
    private static final String TEST_INDEX_DROPS = "test_index_drops";
    // The review's and the result's lines on what the stages the user skipped made.
    private static final String SKIPPED_STAGE = "skipped_stage";
    // The approval form's two answers.
    private static final String PROMOTE = "Promote";
    private static final String DONT_PROMOTE = "Don't promote";
    private static final String SKIPPED_STAGE_KEPT = "left in the workspace: made by a stage the user skipped";
    private static final String TEST_DASHBOARD_KEPT = "left in the workspace: it searches the build's test index";
    private static final List<String> INDEX_TYPES = List.of(ElasticIndexDoc.TYPE, LuceneIndexDoc.TYPE);
    private static final List<String> INDEXING_STAGES = List.of("indexing", "discovery");

    private final BuildFacts facts;
    private final PromotionLayout layout;
    private final DocumentPlaces places;
    private final WriteGuard guard;
    private final BuildRecords buildRecords;
    private final Consent consent;
    private final PromotionProcessing promotionProcessing;
    private final OutputFeeds outputFeeds;
    private final DocumentWrites writes;
    private final DocumentAccess documentAccess;
    private final XsltHistory history;
    private final PendingDocumentation pendingDocs;
    private final PromotionTidyUp tidyUp;
    private final ChangedOriginals changedOriginals;
    private final PromotionRoleRoots roleLocations;
    private final PromotionWrites stepWrites;
    // A build indexed one index per feed; none in tests that make the tool themselves.
    private Provider<FeedIndexes> perFeedIndexesProvider;
    // An aggregated feed's modules and the reference data its pipelines load; none in tests that make the tool
    // themselves.
    private Provider<SourceTypeGroups> groupsProvider;
    private Provider<GroupReferences> referencesProvider;
    // An aggregated feed's indexes, one per source type group unless shared; none in tests that make the tool
    // themselves.
    private Provider<FeedIndexDecisions> feedIndexesProvider;
    private Provider<BuildTestIndexes> testIndexesProvider;
    // The new versions' Lucene Index docs, and the cut-over to them; none in tests that make the tool themselves.
    private Provider<LuceneIndexVersions> luceneVersionsProvider;
    // Which old filters select the build's feeds, and how much the feeds hold; none in tests that make the tool
    // themselves.
    private Provider<PromotionSwitchOver> switchOverProvider;
    // Finds the filters outside the build that would take what its promoted pipelines write; none in tests that make
    // the tool themselves.
    private Provider<LegacyFilters> legacyFiltersProvider;
    private Provider<FeedVolumes> feedVolumesProvider;
    // The promoted pipelines' inheritance; none in tests that make the tool themselves.
    private Provider<PipelineInheritance> inheritanceProvider;

    @Inject
    PromoteBuildTool(final BuildFacts facts,
                     final PromotionLayout layout,
                     final DocumentPlaces places,
                     final WriteGuard guard,
                     final BuildRecords buildRecords,
                     final Consent consent,
                     final PromotionProcessing promotionProcessing,
                     final OutputFeeds outputFeeds,
                     final DocumentWrites writes,
                     final DocumentAccess documentAccess,
                     final XsltHistory history,
                     final PendingDocumentation pendingDocs,
                     final PromotionTidyUp tidyUp) {
        super(ToolName.PROMOTE_BUILD);
        this.facts = facts;
        this.layout = layout;
        this.places = places;
        this.guard = guard;
        this.buildRecords = buildRecords;
        this.consent = consent;
        this.promotionProcessing = promotionProcessing;
        this.outputFeeds = outputFeeds;
        this.writes = writes;
        this.documentAccess = documentAccess;
        this.history = history;
        this.pendingDocs = pendingDocs;
        this.tidyUp = tidyUp;
        this.changedOriginals = new ChangedOriginals(buildRecords, writes);
        this.roleLocations = new PromotionRoleRoots(facts, layout, places, guard, buildRecords, consent,
                documentAccess);
        this.stepWrites = new PromotionWrites(places, guard, writes, documentAccess, history);
    }

    /// An aggregated feed's modules, put beside the feed (pointed at the originals of an older build's unchanged
    /// working copies, which are discarded), and
    /// the reference data its group pipelines load (set by injection; none in tests that make the tool themselves).
    ///
    /// @param groups     The feed's source type groups.
    /// @param references The reference data its group pipelines load.
    @Inject
    void setAggregated(final Provider<SourceTypeGroups> groups, final Provider<GroupReferences> references) {
        this.groupsProvider = groups;
        this.referencesProvider = references;
    }

    /// An aggregated feed's indexes: each group's gains the build's new fields, recorded in the feed's
    /// registry, once clashes with the fields it has are resolved (set by injection; none in tests that make the
    /// tool themselves).
    ///
    /// @param feedIndexes The feed's indexes.
    @Inject
    void setFeedIndexes(final Provider<FeedIndexDecisions> feedIndexes) {
        this.feedIndexesProvider = feedIndexes;
    }

    /// @param testIndexes The build's test indexes: kept in the workspace at promotion, and a promoted pipeline
    ///                    pointed back at the production index each stood in for.
    @Inject
    void setTestIndexes(final Provider<BuildTestIndexes> testIndexes) {
        this.testIndexesProvider = testIndexes;
    }

    /// @param luceneVersions The new versions' Lucene Index docs: the promotion's next steps say the cut-over from
    ///                       each old Index doc to its new version's, naming the dashboards that use the old one.
    @Inject
    void setLuceneVersions(final Provider<LuceneIndexVersions> luceneVersions) {
        this.luceneVersionsProvider = luceneVersions;
    }

    /// Which old filters select the build's feeds, and how much each feed holds (set by injection; none in tests that
    /// make the tool themselves).
    ///
    /// @param switchOver  Finds the old filters selecting the build's feeds.
    /// @param feedVolumes Counts each feed's streams and their size.
    @Inject
    void setSwitchOver(final Provider<PromotionSwitchOver> switchOver, final Provider<FeedVolumes> feedVolumes) {
        this.switchOverProvider = switchOver;
        this.feedVolumesProvider = feedVolumes;
    }

    /// Finds the processor filters outside the build that would take what its promoted pipelines write (set by
    /// injection; none in tests that make the tool themselves): named as warnings, never changed.
    ///
    /// @param legacyFilters Finds them.
    @Inject
    void setLegacyFilters(final Provider<LegacyFilters> legacyFilters) {
        this.legacyFiltersProvider = legacyFilters;
    }

    /// Says which template each promoted pipeline inherits from (kept as it is), flagged where it isn't its
    /// predecessor's or its siblings' (set by injection; none in tests that make the tool themselves).
    ///
    /// @param inheritance The pipelines' inheritance.
    @Inject
    void setInheritance(final Provider<PipelineInheritance> inheritance) {
        this.inheritanceProvider = inheritance;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // It moves the build into production and makes processor filters.
        return false;
    }

    @Override
    public boolean confirmsItself() {
        // The layout is shown in the chat, then the user approves it in a form bound to it (their one confirmation),
        // before anything is changed.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .unlockedBy(AppPermission.MANAGE_PROCESSORS_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT, DocumentPermission.DELETE)
                .note("Documents are moved, copied, written back and deleted through Stroom's explorer and stores "
                      + "as the user, who needs permission to do each, and to create folders in the destinations; "
                      + "the promoted pipelines' processor filters are made as the user (Manage Processors), only "
                      + "once they approve.")
                .build();
    }

    /// Where a build of one index per feed is read (set by injection; none in tests that make the tool
    /// themselves).
    ///
    /// @param feedIndexes The build's per-feed indexing.
    @Inject
    void setPerFeedIndexes(final Provider<FeedIndexes> feedIndexes) {
        this.perFeedIndexesProvider = feedIndexes;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.PROMOTE_BUILD.id())
                             + "Promote a build out of the workspace, after the user has seen where everything goes "
                             + "and approved it. Where forms can be shown, one call shows the layout as a tree, with "
                             + "everything the approval covers, right above its approval form; the form, bound to "
                             + "that layout, is where the user approves it or says what to change: don't "
                             + "show or ask about the layout yourself. Without forms, the first call returns the "
                             + "layout (needs_review) to show; then call again with reviewed=<its review_id>. "
                             + "Documents with no destination are named all at once, to ask the user about "
                             + "together. A build's documents go in a folder of the source's own: a folder given by "
                             + "type that holds other sources' folders becomes <it>/<feed>, as the siblings have. The "
                             + "build's test feeds and test indexes are never promoted (don't offer them); once it is "
                             + "promoted they are tidied up as the review lists (on unless the user unticks it, or "
                             + "tidy_up=false): their streams marked deleted, shards deleted, then the test docs "
                             + "deleted. A -VERIFY dashboard is promoted with the index it searches, re-pointed at "
                             + "the production index (every stream, the last 7 days). New documents are moved to "
                             + "their destination folders (UUIDs are kept, so filters and references keep "
                             + "working), role first, then version: "
                             + "<root>/<feed>/<Role>/<version> (e.g. Feeds/App-Logs/Events/V1.0, the version from the "
                             + "pipeline's name), or <root>/<feed>/<version> for a role whose location is elsewhere "
                             + "(e.g. Elastic Indices/App-Logs/V1.0); a pipeline's XSLTs, converter, index, "
                             + "documentation and dashboard with it; what nothing the build's pipelines use (a "
                             + "splitter it replaced, say) stays in the build, listed as not_promoted. Each role's "
                             + "location is proposed (where sibling "
                             + "feeds' pipelines of that role are, or a new version's predecessor's) and chosen by "
                             + "the user. A new version (copy_pipeline) goes in a sibling version folder of its "
                             + "predecessor's (Events/V1.1); a promoted pipeline reading the predecessor's Events "
                             + "gains a new filter, disabled, reading the new version's (its own filters are left "
                             + "as they are). The promoted filters select the build's source feeds, each by "
                             + "reference; a new version's select only those, the earlier version's the rest too. "
                             + "Every filter promotion makes is disabled and, once enabled, reads every stream of its "
                             + "selection, existing streams included; where old filters select the same feeds, the "
                             + "result says so. Enabling, ending or splitting filters is the user's, in Stroom (the "
                             + "tools change no old filter or dictionary): the result's buttons open the pipelines, "
                             + "indexes and documentation. Destination folders that don't exist yet are created "
                             + "first. A working copy is written back over its original after the original is "
                             + "backed up to <workspace>/backups, then the copy is deleted (also one whose "
                             + "original was changed in production since it was copied: the review's "
                             + "changed_in_production and the approval say so). The build's workspace "
                             + "folder is removed afterwards if nothing is left in it. An aggregated feed's helpers "
                             + "and common module go in <feed's folder>/Helpers/<version> and Common/<version>, its "
                             + "registry and source notes beside the feed; a source type group's documents in "
                             + "<feed's folder>/<group>/<Role>/<version> (its output feed in <group>/); nothing "
                             + "promoted is rewritten (the feed's other groups keep importing the versions they "
                             + "import); a working copy of a pipeline's code or of a module is refused. Each pipeline "
                             + "running a group's XSLT gains the reference data the group looks up (a pipeline "
                             + "change, in the approval). What build_status says is missing goes in the approval, "
                             + "except documentation the build's own change left behind: write_documentation again "
                             + "first (once promoted, documentation only changes through a working copy).")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(BUILD_ARG, "Build name, e.g. 'acme-door-v1.3'.")
                        .addProperty(DESTINATIONS_ARG, TranslationArgs.object(
                                "Destination folder per document type, per role or per document UUID, e.g. "
                                + "{'Feed': '/Feeds/Acme', 'Indexing': '/Elastic Indices'}: an explorer path, with "
                                + "or without the root System ('System / Feeds' works too). By type: where the "
                                + "feed goes (and documents of no role). By role (Events, Records, Indexing, CEF, "
                                + "Reference): the folder holding the feed's folder for that role, as the user "
                                + "chose (the review's role_locations): the feed's own location (or the feed's "
                                + "folder itself) keeps <feed>/<Role>/<version>, another gives "
                                + "<it>/<feed>/<version>. By UUID: exactly that folder for that document (one "
                                + "nothing the build promotes uses is promoted only so). Working copies ignore "
                                + "this: they are written back over their originals. 'keep' for a document UUID "
                                + "leaves it in the build's workspace folder, not promoted (a test feed made while "
                                + "fixing, say). Documents with no destination are named all at once."))
                        .addStringProperty(REVIEWED_ARG, "Only without forms: the review_id of the needs_review "
                                                         + "reply, once its layout is shown in the chat (not asked "
                                                         + "about first). Not true: a layout "
                                                         + "that changes (other destinations) gets a new id, to "
                                                         + "show again. Left out, the layout last shown in this "
                                                         + "chat, if unchanged.")
                        .addBooleanProperty(PromotionTidyUp.TIDY_UP, "False keeps the build's test feeds, test "
                                                                     + "indexes and their dashboards in the "
                                                                     + "workspace after promotion (default true: "
                                                                     + "tidied up, as the review lists).")
                        .required(BUILD_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        final String build = stringArg(call, BUILD_ARG);
        if (build == null) {
            return JsonResults.refused("Give build: the build's name, as start_onboarding or start_build named it.");
        }
        try {
            // Promoted already with nothing new in it since: said so, rather than refused for what it no longer holds
            // (an agent unsure the approval was given calls again, and a refusal sends it rebuilding).
            final Optional<Map<String, Object>> promoted = alreadyPromoted(call, context, build);
            if (promoted.isPresent()) {
                return JsonResults.of(promoted.get());
            }
            // Not promoted with a doc unwritten (an agent may say the documentation is done with nothing written).
            final Optional<String> undocumented = pendingDocs.warning(context.session());
            if (undocumented.isPresent()) {
                return JsonResults.refused(undocumented.get());
            }
            final Map<String, Object> result = promote(call, context, build);
            return UserActionEntries.withActions(JsonResults.of(result), result);
        } catch (final ToolRefusal | PipelineUnreadableException e) {
            return JsonResults.refused(e.getMessage());
        }
    }

    // The promoted Documentation docs whose text names one of the build's test feeds, each said as a warning: a test
    // feed is never promoted (it is tidied up after promotion), so production has no feed of that name.
    private List<String> testFeedsNamed(final List<Map<String, Object>> docs,
                                        final List<PromotionLayout.Step> plan,
                                        final Set<String> testDocs,
                                        final List<String> sources) {
        final List<String> testFeedNames = docs.stream()
                .filter(doc -> FeedDoc.TYPE.equals(doc.get("type")))
                .filter(doc -> testDocs.contains(String.valueOf(doc.get("uuid"))))
                .map(doc -> String.valueOf(doc.get("name")))
                .toList();
        if (testFeedNames.isEmpty()) {
            return List.of();
        }
        final List<String> said = new ArrayList<>();
        for (final PromotionLayout.Step step : plan) {
            final Map<String, Object> doc = step.doc();
            if (!DocumentationDoc.TYPE.equals(doc.get("type"))
                || !(PromotionLayout.MOVE.equals(step.action()) || PromotionLayout.WRITE_BACK.equals(step.action()))) {
                continue;
            }
            final DocRef ref = new DocRef(DocumentationDoc.TYPE, String.valueOf(doc.get("uuid")));
            final String text = documentAccess.read(ref, DocumentationDoc.class)
                    .map(BuildRecords::bodyText)
                    .orElse("");
            final List<String> named = BuildTestFeeds.named(text, testFeedNames);
            if (!named.isEmpty()) {
                said.add("Documentation '" + doc.get("name") + "' names the build's test feed '"
                         + String.join("', '", named) + "', which isn't promoted (it is tidied up after "
                         + "promotion): write_documentation to name " + BuildTestFeeds.nameInstead(sources)
                         + " instead");
            }
        }
        return said;
    }

    private Map<String, Object> promote(final ToolCall call, final ToolCallContext context, final String build) {
        final Map<String, String> given = destinations(call);
        final Object reviewed = argsMap(call).get(REVIEWED_ARG);
        // A build describing a pipeline in place promotes only what it made new (an index, a forwarder): never the
        // described pipeline or its XSLT.
        final InPlace inPlace = InPlace.of(facts.startFrom(build).orElse(null));
        final List<Map<String, Object>> docs = inPlace == null
                ? facts.buildDocs(build)
                : inPlace.withoutDescribed(facts.buildDocs(build));
        if (inPlace != null && !inPlace.anyNew(docs)) {
            throw inPlace.nothingToPromote(build);
        }
        if (docs.isEmpty()) {
            guard.refuseUnlessABuild(build);
            throw new ToolRefusal("Build '" + build + "' has no documents");
        }
        refuseUncatalogued(build, docs);
        // 'keep' leaves a document in the workspace by its uuid only: given for a type, it is no folder.
        final Set<String> keptByType = keptByType(given, docs);
        final Map<String, String> destinations = new LinkedHashMap<>(given);
        destinations.keySet().removeAll(keptByType);
        // An aggregated feed's build's source type group: its documents in a folder of its own beside the feed.
        final Map<String, ModuleChecks.Marker> markers = markers(docs);
        refuseCodeWorkingCopies(docs, sharedModules(markers));
        final GroupPlace group = group(build, docs, markers);
        // A build on data already in Stroom: its own feeds are test feeds, which stay in the workspace, and its
        // pipelines' filters name the feeds it works from (rather than the test feed).
        final List<String> sources = facts.sourceFeeds(build, docs);
        // The feeds the build is for: its filters select them, and the earlier version keeps the rest.
        final List<String> buildFeeds = facts.buildSourceFeeds(build, docs);
        // What nothing the build promotes uses (an older splitter it replaced, say) stays in the build.
        final Set<String> unused = new LinkedHashSet<>(unused(docs, markers));
        // What a stage the user skipped made after all (build_status skip_stage) stays in the build, untouched.
        final Skipped skipped = skippedStages(build, docs, markers);
        // The build's test feeds (and test indexes, among them those the agent made itself that nothing promoted
        // writes to, and their dashboards) stay in the workspace, whatever the destinations say.
        final Set<String> testFeeds = new LinkedHashSet<>(tidyUp.testDocs(build, docs, testIndexes(build), unused));
        testFeeds.removeAll(skipped.docs());
        // A verification dashboard on a test index standing in for a production one is promoted, re-pointed at the
        // production index, though nothing promoted uses the test index it searches now.
        docs.stream()
                .filter(PromotionWrites::isVerificationDashboard)
                .map(doc -> String.valueOf(doc.get("uuid")))
                .filter(uuid -> !testFeeds.contains(uuid))
                .forEach(unused::remove);
        // The folder of the source's own its documents go in: the feed's, or one named for it where the feed's
        // folder is a parent of sources (the siblings' convention).
        final SourceFolders sourceFolders = new SourceFolders(guard, documentAccess);
        final Source source = source(call, context, build, docs, destinations, buildFeeds, testFeeds,
                sourceFolders);
        // A feed's source type registry goes beside the feed; its survey doc stays in the build.
        final Map<String, String> besideFeeds = besideFeeds(docs, destinations, sourceFolders);
        // An aggregated feed's modules and a group's output feed of its own: beside the feed (the group's own in its
        // group's folder there).
        modulesBeside(build, docs, destinations, sourceFolders, markers).forEach(besideFeeds::putIfAbsent);
        final Placed placed = new Placed(testFeeds, source, sourceFolders, group, sources, unused, skipped.docs());
        final List<PromotionLayout.Step> plan = plan(docs, destinations, sources, besideFeeds, placed, markers);
        if (inPlace != null && !inPlace.anyPromoted(plan)) {
            // Its test feed and survey stay in the build, its notes were written back as it went.
            throw inPlace.nothingToPromote(build);
        }
        // Role first, then version: each role's root chosen, then every document of a role in its version's folder
        // there, and what documents or searches another beside it.
        final List<PromotionRoleRoots.RoleRoot> chosenRoots = roleLocations.roleRoots(call, context, build, docs,
                plan, destinations, placed, markers, reviewed == null);
        final Map<String, String> rootByRole = new LinkedHashMap<>();
        chosenRoots.forEach(root -> rootByRole.put(root.role(), root.root()));
        final List<String> layoutWarnings = new ArrayList<>(roleLocations.layOut(plan, rootByRole, placed,
                markers));
        final List<PromotionRoleRoots.RoleRoot> roots = PromotionRoleRoots.withFolders(chosenRoots, plan);
        besideWhatItDocuments(plan, destinations);
        withWhatItSearches(plan, destinations);
        layoutWarnings.addAll(namedForProduction(plan, testIndexes(build)));
        layoutWarnings.addAll(promotedThoughKeptByType(plan, keptByType));
        refuseUnplaced(plan, placed);
        // Every destination is resolved before approval, so a missing folder can't stop a promotion halfway.
        final Map<String, WriteGuard.Folder> folders = new LinkedHashMap<>();
        final List<String> creating = new ArrayList<>();
        for (final String target : new LinkedHashSet<>(moveTargets(plan))) {
            final WriteGuard.ResolvedFolder resolved = guard.resolveFolder(target);
            folders.put(resolved.folder().path(), resolved.folder());
            for (int n = 1; n <= resolved.missing().size(); n++) {
                final String path = resolved.folder().path() + "/" + String.join("/",
                        resolved.missing().subList(0, n));
                if (!creating.contains(path)) {
                    creating.add(path);
                }
            }
        }
        // The pipelines this promotion moves, and those an earlier one moved before it stopped part way (it stopped
        // before making any filter): theirs are made now.
        final List<DocRef> movedEarlier = movedEarlier(build);
        final List<DocRef> moving = new ArrayList<>(plan.stream()
                .filter(p -> PromotionLayout.MOVE.equals(p.action()) && PipelineDoc.TYPE.equals(p.doc().get("type")))
                .map(p -> ref(p.doc()))
                .toList());
        movedEarlier.stream()
                .filter(earlier -> moving.stream().noneMatch(p -> p.getUuid().equals(earlier.getUuid())))
                .forEach(moving::add);
        final List<String> keptFeeds = plan.stream()
                .filter(p -> PromotionLayout.KEEP.equals(p.action()) && FeedDoc.TYPE.equals(p.doc().get("type")))
                .map(p -> String.valueOf(p.doc().get("name")))
                .toList();
        // New versions' predecessors, read before promotion clears the build's record: the next steps name their
        // filters, for the admin to disable or remove once the new version's output is right (never done by the tools).
        final Map<String, String> predecessors = predecessors(build, moving);
        // A working copy of a promoted pipeline is deleted at promotion, its original going on: an index reading the
        // copy's Events in the build reads the original's once promoted.
        final Map<String, String> originals = new LinkedHashMap<>();
        docs.stream()
                .filter(d -> PipelineDoc.TYPE.equals(d.get("type")) && d.get("working_copy_of") != null)
                .forEach(d -> originals.put(String.valueOf(d.get("uuid")), String.valueOf(d.get("working_copy_of"))));
        // The feeds the promoted pipelines process: those the build is for, and its own new feeds promoted with them
        // (otherwise a pipeline only stepped on a new feed gets no filter at all).
        final List<String> processedFeeds = withNewFeeds(buildFeeds, plan);
        // One index per feed, as the user chose: each indexing pipeline's filter selects its own feed's Events.
        final List<PromotionProcessing.Entry> planned = promotionProcessing.promotionProcessing(moving,
                processedFeeds, keptFeeds, originals);
        final List<PromotionProcessing.Entry> processing = perFeedIndexesProvider == null
                ? planned
                : perFeedIndexesProvider.get().narrowed(build, planned);
        // The promoted pipelines outside the build reading a predecessor's Events (CEF flatteners, indexing): each
        // gains a filter, disabled, reading the new version's Events instead. One with a new version of its own in this
        // build is passed over: its new version reads the new Events. So is one writing to an index a pipeline the
        // build promotes indexes the new Events into already: never two filters indexing the same Events into the same
        // index.
        final PromotionProcessing.Followed followed = promotionProcessing.withoutDoubleIndexing(
                promotionProcessing.followOns(eventsVersions(plan, predecessors), pipeline ->
                        guard.buildOf(pipeline).isEmpty() && !BuildDocumentation.inBuild(docs, pipeline.getUuid())
                        && !predecessors.containsValue(pipeline.getUuid())), processing, sameIndexes(build));
        final List<PromotionProcessing.FollowOn> followOns = followed.followOns();
        // Old filters (any pipeline's) already selecting the new filters' feeds, said as facts (enabling, ending or
        // splitting filters is the user's); and what each earlier version keeps.
        final Set<String> inBuild = new LinkedHashSet<>();
        docs.forEach(doc -> inBuild.add(String.valueOf(doc.get("uuid"))));
        final List<List<PromotionSwitchOver.OldSelection>> overlaps = switchOverProvider == null
                ? processing.stream().map(entry -> List.<PromotionSwitchOver.OldSelection>of()).toList()
                : switchOverProvider.get().overlaps(processing, inBuild::contains);
        final List<String> switchOverSaid = PromotionSwitchOver.said(processing, overlaps);
        final Map<String, List<String>> keeps = keeps(predecessors, processing);
        final List<String> keptSaid = new ArrayList<>();
        keeps.forEach((name, kept) -> {
            if (!kept.isEmpty()) {
                keptSaid.add("'" + name + "' keeps " + String.join(", ", kept) + ": it goes on processing them, as "
                             + "this build doesn't move them");
            }
        });
        // How much each new filter's feeds hold: enabled, a new filter processes every stream it selects.
        final List<String> volumes = volumesSaid(processing, UserTimeZones.preference(context));
        final List<String> followOnSaid = followOns.stream().map(PromotionProcessing.FollowOn::said).toList();
        final List<String> warnings = new ArrayList<>(facts.buildChecks(docs.stream()
                .filter(doc -> !skipped.docs().contains(String.valueOf(doc.get("uuid"))))
                .toList()));
        // An Elasticsearch index a skipped stage's pipeline indexed the sample into: its drop still offered.
        final List<PromotionProcessing.LeftIndex> leftIndexes = leftIndexes(skipped.pipelines(), docs);
        final List<String> skippedSaid = new ArrayList<>(skipped.said());
        leftIndexes.forEach(left -> skippedSaid.add(left.said()));
        // An Elastic Index doc the build made to test with, tidied up: its index on the cluster still holds the
        // sample, offered for dropping.
        final List<PromotionProcessing.LeftIndex> testIndexDrops = testIndexDrops(docs, testFeeds, leftIndexes);
        final List<String> testIndexSaid = testIndexDrops.stream().map(PromotionProcessing.LeftIndex::said).toList();
        warnings.addAll(testFeedsNamed(docs, plan, testFeeds, sources));
        for (final DocRef unplaced : promotionProcessing.unplaced(moving, planned)) {
            warnings.add("No filter is made for '" + unplaced.getName() + "': it reads Events, and neither its "
                         + "samples nor this build name the events pipeline whose Events it reads. Its filter is the "
                         + "user's to make in Stroom (Type Events, and Pipeline that events pipeline)");
        }
        final List<String> leftOut = moving.isEmpty()
                ? List.of()
                : promotionProcessing.leftOut(buildFeeds);
        if (!leftOut.isEmpty()) {
            warnings.add("No filter selects " + String.join(", ", leftOut) + ": no feed of exactly that name "
                         + "exists, so the promoted pipelines' filters leave it out (a filter names each feed by "
                         + "reference)");
        }
        // Filters outside the build with no Pipeline condition that take what the promoted pipelines write: named, as
        // the user's to change or not, in Stroom.
        final List<LegacyFilters.Legacy> legacy = legacyFilters(processing, inBuild, movedEarlier, originals);
        warnings.addAll(LegacyFilters.said(legacy, context.links()));
        final List<String> blocking = warnings.stream().filter(w -> w.endsWith(BuildChecks.BLOCKS)).toList();
        if (!blocking.isEmpty()) {
            throw new ToolRefusal("Not promoted: " + String.join(" ", blocking) + ". Do it in the build first, then "
                                  + "promote_build again: once promoted, the pipeline's documentation can only "
                                  + "change through a working copy.");
        }
        final List<String> processed = processingSaid(processing);
        // The reference data an aggregated feed's group pipelines gain for their groups' lookups: a pipeline change.
        final List<GroupReferences.Change> referenceChanges = referencesProvider == null
                ? List.of()
                : referencesProvider.get().changes(build, docs);
        final List<String> pipelineChanges = referenceChanges.stream().map(GroupReferences.Change::said).toList();
        // An aggregated feed's groups' indexes: held while a field clashes with one the index has.
        final List<FeedIndexDecisions.IndexChange> indexChanges = feedIndexesProvider == null
                ? List.of()
                : feedIndexesProvider.get().changes(build, docs);
        // Any build's indexing pipelines: the Lucene indexes they write to once promoted gain the fields their plans
        // add (an aggregated feed's groups' indexes are the changes above), except a production index a new version
        // of its indexing pipeline writes to, which holds the promotion: the new version has an Index doc of its own.
        final Set<String> handled = new LinkedHashSet<>();
        indexChanges.stream()
                .filter(change -> change.indexDoc() != null)
                .forEach(change -> handled.add(change.indexDoc().getUuid()));
        final List<BuildTestIndexes.FieldAddition> lacking = testIndexesProvider == null
                ? List.of()
                : testIndexesProvider.get().promotionAdditions(build, docs, handled);
        refuseProductionIndexChanges(lacking);
        final List<BuildTestIndexes.FieldAddition> fieldAdditions = lacking.stream()
                .filter(BuildTestIndexes.FieldAddition::given)
                .toList();
        final List<String> indexSaid = new ArrayList<>(indexChanges.stream()
                .map(FeedIndexDecisions.IndexChange::said)
                .toList());
        fieldAdditions.forEach(addition -> indexSaid.add(addition.said()));
        // What is tidied up once promoted: in the layout, so the approval bound to it is bound to the tidy-up too.
        final PromotionTidyUp.Plan tidy = PromotionTidyUp.wanted(argsMap(call).get(PromotionTidyUp.TIDY_UP))
                ? tidyUp.plan(build, docs, plan, testFeeds, sources)
                : PromotionTidyUp.Plan.OFF;
        // A production original changed since its working copy was taken is overwritten all the same, after its backup:
        // the review and the approval say so, never a question of its own.
        final List<String> changedSaid = changedOriginals.said(build, plan, ExplorerConstants.SYSTEM + "/"
                                                                            + guard.workspaceFolder() + "/"
                                                                            + PromotionWrites.BACKUPS,
                UserTimeZones.preference(context));
        // What the tidy-up deletes isn't also said to be left in the workspace.
        final String promotionTree = layout.promotionTree(plan, creating, tidy.documents());
        final String warningsNote = PromotionLayout.warningsNote(layoutWarnings);
        final String laidOut = promotionTree + PromotionRoleRoots.rootsNote(roots) + warningsNote;
        // Shown with the tidy-up's counts, bound to its items alone, and to where each role goes whoever settled it
        // (otherwise the locations the user chose, given again keyed by role, change "as the user chose" to "as given",
        // and the review id with it).
        final String tree = laidOut + PromotionTidyUp.layoutNote(plan, testFeeds, tidy, true);
        // As the user is shown it, above the approval: a tree in a code block, then each folder already there linked.
        final String listed = layout.promotionList(plan, creating, tidy.documents(), path -> existingFolderLink(
                context, path)) + warningsNote + PromotionTidyUp.layoutNote(plan, testFeeds, tidy, true);
        final String bound = promotionTree + PromotionRoleRoots.rootsBound(roots) + warningsNote
                             + PromotionTidyUp.layoutNote(plan, testFeeds, tidy, false);
        // Everything the review shows, whether or not it is shown now: a layout shown in this chat and confirmed
        // there is taken without its review_id only where nothing it showed has changed since.
        final String feedFolder = placed.source() == null
                ? null
                : placed.source().own();
        final String rolesHint = roots.isEmpty() || feedFolder == null
                ? null
                : PromotionRoleRoots.roleKeysHint(feedFolder,
                        roots.stream().map(PromotionRoleRoots.RoleRoot::role).toList(),
                        PromotionRoleRoots.feedKeyCoversRoles(docs, placed.source()));
        final Map<String, Object> review = PromotionReview.review(build, tree, bound, warnings, processed, roots,
                rolesHint, reviewed);
        if (!volumes.isEmpty()) {
            review.put(PromotionReview.FEED_STREAMS, volumes);
            review.put("hint", review.get("hint") + " Say the feed_streams too: each new filter, created disabled, "
                               + "reads every stream of its selection once enabled, these existing streams "
                               + "included.");
        }
        if (!switchOverSaid.isEmpty()) {
            review.put(PromotionSwitchOver.OLD_FILTERS, switchOverSaid);
            review.put("hint", review.get("hint") + " Say the old_filters too, as facts: old filters select the "
                               + "same feeds, so if both are enabled both process the same streams. Enabling, ending "
                               + "or splitting filters is the user's, in Stroom (the tools change no old filter or "
                               + "dictionary).");
        }
        if (!keptSaid.isEmpty()) {
            review.put("earlier_versions_keep", keptSaid);
            review.put("hint", review.get("hint") + " Say the earlier_versions_keep too: those feeds stay with the "
                               + "earlier version, whose filters go on.");
        }
        if (!followOnSaid.isEmpty()) {
            review.put("follow_on_filters", followOnSaid);
            review.put("hint", review.get("hint") + " Say the follow_on_filters too: each promoted pipeline "
                               + "reading the earlier version's Events gains a new filter, disabled, reading the "
                               + "new version's; its own filters are left as they are.");
        }
        if (!followed.passedOver().isEmpty()) {
            review.put("follow_on_filters_passed_over", followed.passedOver());
            review.put("hint", review.get("hint") + " Say the follow_on_filters_passed_over too: no filter is "
                               + "made where it would index the new Events into an index a promoted pipeline "
                               + "indexes them into already.");
        }
        final List<String> inheritance = inheritanceSaid(plan, predecessors);
        if (!inheritance.isEmpty()) {
            review.put("inheritance", inheritance);
            review.put("hint", review.get("hint") + " Say the inheritance too: the template each promoted pipeline "
                               + "inherits from, kept as it is (promotion re-parents nothing), and each flag as a "
                               + "fact: a template unlike its predecessor's or its siblings', or an XSLT of its own "
                               + "where its template supplies one (it won't follow the template).");
        }
        if (!pipelineChanges.isEmpty()) {
            review.put("pipeline_changes", pipelineChanges);
            review.put("hint", review.get("hint") + " Say the pipeline_changes too: the reference data each "
                               + "pipeline gains for its source type group's lookups.");
        }
        if (!indexSaid.isEmpty()) {
            review.put("index_changes", indexSaid);
            review.put("hint", review.get("hint") + " Say the index_changes too: each production index the "
                               + "build's indexing changes (for an aggregated feed, its source type group's: its "
                               + "own, unless the user chose to share one) and the fields this build adds to it "
                               + "(forward only).");
        }
        final List<String> newIndexDocs = luceneVersionsProvider == null
                ? List.of()
                : luceneVersionsProvider.get().reviewSaid(plan);
        if (!newIndexDocs.isEmpty()) {
            review.put("new_index_docs", newIndexDocs);
            review.put("hint", review.get("hint") + " Say the new_index_docs too: the cut-over to each is the "
                               + "user's, its steps given once promoted.");
        }
        if (!changedSaid.isEmpty()) {
            review.put("changed_in_production", changedSaid);
            review.put("hint", review.get("hint") + " Say the changed_in_production too: each is overwritten "
                               + "by its working copy, its production version kept as a backup.");
        }
        if (inPlace != null) {
            review.put(DESCRIBED_IN_PLACE, inPlace.said());
            review.put("hint", review.get("hint") + " Say the described_in_place too: the pipeline the build "
                               + "describes and its XSLT stay as they are, where they are (their description was "
                               + "written in place as the build went); only the build's new documents move.");
        }
        if (!testIndexSaid.isEmpty()) {
            review.put(TEST_INDEX_DROPS, testIndexSaid);
            review.put("hint", review.get("hint") + " Say the test_index_drops too: each index the build tested "
                               + "with still holds its sample, and its drop is the card's step.");
        }
        if (!skippedSaid.isEmpty()) {
            review.put(SKIPPED_STAGE, skippedSaid);
            review.put("hint", review.get("hint") + " Say the skipped_stage too: what a stage the user skipped made "
                               + "stays in the build's workspace, not promoted.");
        }
        final List<String> notPromoted = notUsed(plan);
        if (!notPromoted.isEmpty()) {
            review.put("not_promoted", notPromoted);
            review.put("hint", review.get("hint") + " Say the not_promoted too: nothing the build promotes "
                               + "uses them, so they stay in the build as they are (a folder given by a "
                               + "document's uuid promotes it all the same).");
        }
        if (!tidy.items().isEmpty()) {
            review.put("tidy_up", tidy.said());
            review.put("hint", review.get("hint") + " Say the tidy_up too: once promoted, the build's test data "
                               + "listed is tidied up, unless the user unticks it in the approval.");
        }
        // Left out after the layout was shown in this chat and confirmed there: the latest shown's id, where nothing it
        // showed has changed since (otherwise, when the user says "confirmed", the agent searches the chat's history
        // for the review_id).
        // Without forms only: with forms the layout is shown right above its approval form in this call (in Stroom AI's
        // chat; over /mcp the call stops once to show it), never a review round of its own.
        final boolean forms = context.userQuestions().canAsk();
        final String shown = PromotionReview.shownDigest(review);
        final Map<String, String> shownBefore = reviewed == null || forms
                ? UnsavedChoices.recalled(context, PromotionReview.shownTarget(build), LAYOUT_SHOWN)
                : Map.of();
        final boolean shownUnchanged = shownBefore.get(REVIEW_ID) != null
                                       && Consent.wasReviewed(shownBefore.get(REVIEW_ID), bound)
                                       && shown.equals(shownBefore.get(SHOWN));
        if (!forms && !shownUnchanged && !Consent.wasReviewed(reviewed, bound)) {
            UnsavedChoices.remember(context, PromotionReview.shownTarget(build), LAYOUT_SHOWN, Map.of(REVIEW_ID,
                    Consent.reviewId(bound), SHOWN, shown));
            if (shownBefore.get(REVIEW_ID) != null) {
                review.put("hint", "What was shown before (review_id '" + shownBefore.get(REVIEW_ID) + "') has "
                                   + "changed since: show this. " + review.get("hint"));
            }
            return review;
        }
        // The form stays short; the approval is bound to the exact layout shown, by its review id, which the form
        // doesn't show (it meant nothing to the user).
        final long promoting = plan.stream()
                .filter(p -> PromotionLayout.MOVE.equals(p.action()) || PromotionLayout.WRITE_BACK.equals(p.action()))
                .count();
        final Map<String, Object> shortForm = new LinkedHashMap<>();
        shortForm.put("build", build);
        shortForm.put("layout", promoting + (promoting == 1
                ? " document"
                : " documents"));
        shortForm.put("folders", Consent.Listed.inline(new ArrayList<>(new TreeSet<>(moveTargets(plan)))));
        if (!changedSaid.isEmpty()) {
            // In full: what the user agrees to lose from production but for its backup.
            shortForm.put("changed in production since copied", new Consent.Listed(changedSaid));
        }
        if (!roots.isEmpty()) {
            final List<String> where = new ArrayList<>();
            roots.forEach(root -> where.add(root.role() + ": " + root.folder()));
            shortForm.put("folder for each kind of document", new Consent.Listed(where));
        }
        if (!warnings.isEmpty()) {
            shortForm.put("warnings", new Consent.Listed(warnings));
        }
        if (!processing.isEmpty()) {
            shortForm.put("what each pipeline will process", new Consent.Listed(processed));
        }
        if (!inheritance.isEmpty()) {
            shortForm.put("inheritance", new Consent.Listed(inheritance));
        }
        if (!pipelineChanges.isEmpty()) {
            shortForm.put("pipeline changes", new Consent.Listed(pipelineChanges));
        }
        if (!indexSaid.isEmpty()) {
            shortForm.put("index changes", new Consent.Listed(indexSaid));
        }
        if (!newIndexDocs.isEmpty()) {
            shortForm.put("new index docs", new Consent.Listed(newIndexDocs));
        }
        if (!volumes.isEmpty()) {
            shortForm.put("existing data the new filters will process", new Consent.Listed(volumes));
        }
        if (!switchOverSaid.isEmpty()) {
            shortForm.put("existing filters on the same feeds", new Consent.Listed(switchOverSaid));
        }
        if (!keptSaid.isEmpty()) {
            shortForm.put("what the earlier version keeps doing", new Consent.Listed(keptSaid));
        }
        if (!followOnSaid.isEmpty()) {
            shortForm.put("filters added for pipelines reading the earlier version", new Consent.Listed(followOnSaid));
        }
        if (!followed.passedOver().isEmpty()) {
            shortForm.put("filters not added for pipelines reading the earlier version",
                    new Consent.Listed(followed.passedOver()));
        }
        if (!notPromoted.isEmpty()) {
            shortForm.put("not promoted (nothing uses them)", new Consent.Listed(notPromoted));
        }
        if (!skippedSaid.isEmpty()) {
            shortForm.put("not promoted (stage skipped)", new Consent.Listed(skippedSaid));
        }
        if (!testIndexSaid.isEmpty()) {
            shortForm.put("test indexes to drop", new Consent.Listed(testIndexSaid));
        }
        if (inPlace != null) {
            shortForm.put("documented where they are, not moved", inPlace.said());
        }
        // Every new filter reads every stream of its selection once enabled: enabling it is the user's.
        if (!processing.isEmpty()) {
            shortForm.put("new filters", PromotionProcessing.READS_EVERY_STREAM);
        }
        // The tidy-up, a choice in the form, ticked to start: the user unticks it to keep the test data.
        // Answered on one page in Stroom AI's chat: Promote or Don't promote, the tidy-up tick beside them.
        final Consent.Request approval = tidy.offeredIn(Consent.Request.approval(ToolName.PROMOTE_BUILD.id(),
                        "Promote build '" + build + "': move its documents into the folders shown above and create "
                        + "its processing filters (turned off)", tidy.inForm(shortForm)).boundTo(bound))
                .withShownByTable(shortForm.keySet().toArray(new String[0]))
                .withAnswers(PROMOTE, DONT_PROMOTE);
        final ToolCallContext titled = context.formTitled("Promote the build");
        // The layout and everything the approval covers, shown first (one stop a call over /mcp), then the approval:
        // its details in sections under the layout, none of them listed again (the form's details are all shown by
        // it).
        consent.showFirst(call, titled, PromotionReview.layoutShown(build, listed, shortForm), approval);
        try {
            consent.require(call, titled, approval);
        } catch (final Consent.SentInstead e) {
            // The form is where the user says what to change: their words go back through promote_build as
            // destinations. The user may say where a role's documents should go instead of approving; an agent's
            // correction ({'Feed': <the feed's folder>}) changes nothing, so it is told what does.
            throw new ToolRefusal(e.getMessage() + " If it asks for a change, call promote_build again with their "
                                  + "changes as destinations: the new layout and its approval form are shown the same "
                                  + "way."
                                  + (rolesHint == null
                    ? ""
                    : " " + rolesHint));
        }
        final boolean tidying = !tidy.items().isEmpty() && consent.option(context, PromotionTidyUp.TIDY_UP, true);
        final List<String> done = new ArrayList<>();
        if (groupsProvider != null) {
            // An aggregated feed's modules import the originals their working copies are written back over.
            try {
                done.addAll(groupsProvider.get().toOriginals(context, build, docs));
            } catch (final RuntimeException e) {
                throw new ToolRefusal("Not promoted: the build's modules couldn't be pointed at the originals of "
                                      + "their working copies: " + e.getMessage() + ". Done before it: "
                                      + (done.isEmpty()
                        ? "nothing"
                        : String.join("; ", done)));
            }
        }
        if (!indexChanges.isEmpty()) {
            // Recorded in the registry before it is moved beside the feed.
            try {
                done.addAll(feedIndexesProvider.get().apply(context, build, indexChanges));
            } catch (final RuntimeException e) {
                throw new ToolRefusal("Not promoted: the groups' indexes couldn't be recorded in the feed's "
                                      + "registry: " + e.getMessage() + ". Done before it: " + (done.isEmpty()
                        ? "nothing"
                        : String.join("; ", done)));
            }
        }
        if (!fieldAdditions.isEmpty()) {
            // Before the pipelines writing to them are promoted, so production indexing never meets a field the
            // index lacks.
            try {
                done.addAll(testIndexesProvider.get().apply(fieldAdditions));
            } catch (final RuntimeException e) {
                throw new ToolRefusal("Not promoted: the production indexes couldn't be given the build's new "
                                      + "fields: " + e.getMessage() + ". Done before it: " + (done.isEmpty()
                        ? "nothing"
                        : String.join("; ", done)));
            }
        }
        try {
            carryOut(build, docs, plan, folders, creating, done);
        } catch (final ToolRefusal e) {
            // The pipelines moved before it stopped are kept in the build's record: the next promote_build makes
            // their filters with the rest.
            final List<DocRef> movedNow = movedOutOfTheBuild(plan);
            if (movedNow.isEmpty()) {
                throw e;
            }
            buildRecords.rememberMovedWithoutFilters(build, movedNow);
            throw new ToolRefusal(e.getMessage() + " The pipelines moved before it stopped ("
                                  + String.join(", ", movedNow.stream().map(DocRef::getName).toList())
                                  + ") have no processor filter yet: the next promote_build of this build makes "
                                  + "theirs with the rest.");
        }
        if (!referenceChanges.isEmpty()) {
            done.addAll(referencesProvider.get().apply(referenceChanges));
        }
        // A verification dashboard goes on as the production index's: every stream, the last few days.
        done.addAll(stepWrites.repointVerificationDashboards(plan, testIndexes(build)));
        // What was kept is marked so, with its version, so it doesn't hold the build open on its feed until it
        // changes.
        plan.stream()
                .filter(p -> PromotionLayout.KEEP.equals(p.action()))
                .forEach(p -> {
                    final DocRef kept = ref(p.doc());
                    final Optional<String> version = BuildRecords.version(documentAccess, kept);
                    buildRecords.update(build, kept, entry -> {
                        entry.put(BuildRecords.KEPT_AT_PROMOTION, true);
                        version.ifPresentOrElse(v -> entry.put(BuildRecords.KEPT_VERSION, v),
                                () -> entry.remove(BuildRecords.KEPT_VERSION));
                    });
                });
        // What the record kept about the promoted docs only meant something inside the build; it goes once nothing
        // is left in the build.
        buildRecords.forget(build, plan.stream()
                .filter(p -> !PromotionLayout.KEEP.equals(p.action()))
                .map(p -> String.valueOf(p.doc().get("uuid")))
                .toList());
        // Streams, then shards, then documents: never a reason for the promotion, done now, to fail.
        final List<Map<String, Object>> tidied = tidying
                ? tidyUp.apply(build, tidy)
                : List.of();
        if (guard.removeBuildFolderIfEmpty(build)) {
            done.add("removed the build's workspace folder and its build record, nothing else being left in it");
        } else {
            // What keeps the build folder (its survey doc and record) keeps no role folder emptied by the moves.
            final List<String> emptied = guard.removeEmptyRoleFolders(build);
            if (!emptied.isEmpty()) {
                done.add("removed the build's empty " + (emptied.size() == 1
                        ? "folder: "
                        : "folders: ") + String.join(", ", emptied));
            }
        }
        // What was moved: a production index is never put up for dropping.
        final Set<String> moved = plan.stream()
                .filter(p -> PromotionLayout.MOVE.equals(p.action()))
                .map(p -> String.valueOf(p.doc().get("uuid")))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        movedEarlier.forEach(earlier -> moved.add(earlier.getUuid()));
        // Every filter promotion makes is disabled and reads every stream of its selection once enabled.
        final List<Map<String, Object>> filters = promotionProcessing.createPromotionFilters(context.links(),
                processing, moved, PromotionTidyUp.samplesTidied(tidy, tidied), PromotionTidyUp.eventsTidied(tidy,
                        tidied), LuceneIndexVersions.newVersions(plan).keySet());
        PromotionSwitchOver.note(overlaps, filters);
        if (!movedEarlier.isEmpty()) {
            forgetMovedEarlier(build);
        }
        final List<Map<String, Object>> followOnFilters = followOns.isEmpty()
                ? List.of()
                : promotionProcessing.createFollowOnFilters(context.links(), followOns);
        final List<PromotionLinks.Artefact> artefacts = new ArrayList<>(artefacts(plan, processing, filters, followOns,
                followOnFilters, predecessors, overlaps).stream()
                .map(this::named)
                .toList());
        legacy.forEach(found -> artefacts.add(new PromotionLinks.Artefact(found.pipeline(), "its filter "
                                                                            + found.filterId() + " has no Pipeline "
                                                                            + "condition and takes the "
                                                                            + String.join(", ", found.types())
                                                                            + " streams this build writes to "
                                                                            + String.join(", ", found.feeds()))));
        // What the tidy-up deleted isn't left in the workspace (otherwise the test feed is listed as left, and as
        // deleted).
        final Set<String> tidiedAway = tidy.deleted(tidied);
        final String asPromoted = layout.promotionList(plan, creating, tidiedAway, path -> folderLink(context,
                folders, path)) + PromotionLayout.warningsNote(layoutWarnings);
        final String tidiedSaid = tidying
                ? PromotionTidyUp.tidiedShown(tidied)
                : PromotionTidyUp.keptShown(tidy);
        final Set<String> leftSaid = plan.stream()
                .filter(p -> PromotionLayout.KEEP.equals(p.action())
                             && tidiedAway.contains(String.valueOf(p.doc().get("uuid"))))
                .map(p -> PromotionWrites.leftInTheWorkspace(ref(p.doc())))
                .collect(Collectors.toSet());
        done.removeIf(leftSaid::contains);
        final List<Map<String, Object>> drops = new ArrayList<>();
        leftIndexes.forEach(left -> drops.addAll(left.actions()));
        testIndexDrops.forEach(left -> drops.addAll(left.actions()));
        final Map<String, Object> result = promoted(context, build, plan, asPromoted + (tidiedSaid.isEmpty()
                ? ""
                : "\n\n" + tidiedSaid), done, warnings, filters, followOnFilters, keeps, drops, artefacts, moved);
        if (!skippedSaid.isEmpty()) {
            result.put(SKIPPED_STAGE, skippedSaid);
        }
        if (!testIndexSaid.isEmpty()) {
            result.put(TEST_INDEX_DROPS, testIndexSaid);
        }
        PromotedFeeds.rememberPromotion(context, build, history.now(), promotedDocuments(plan));
        final List<String> selection = PromotedFeeds.remember(context, build, processing, filters,
                switchOverProvider == null
                        ? null
                        : switchOverProvider.get());
        if (!selection.isEmpty()) {
            result.put(PromotedFeeds.FEED_SELECTION, selection);
        }
        tidy.report(result, tidying, tidied);
        if (shownUnchanged) {
            result.put("reviewed", "Taken as the layout shown in this chat (review_id '"
                                   + shownBefore.get(REVIEW_ID) + "'), unchanged since: reviewed was left out.");
        }
        if (!followed.passedOver().isEmpty()) {
            result.put("follow_on_filters_passed_over", followed.passedOver());
        }
        return result;
    }

    // A build promoted, with nothing in it since but what its promotion left there on purpose (its survey, say):
    // what was promoted, and when where this session promoted it. Empty for a build holding anything new (a new
    // version made since goes through the review as any build does), one a destination names a kept document of to
    // promote now, and one neither promoted here nor holding anything kept at promotion.
    private Optional<Map<String, Object>> alreadyPromoted(final ToolCall call,
                                                          final ToolCallContext context,
                                                          final String build) {
        final Optional<PromotedFeeds.Promotion> promotion = PromotedFeeds.promotion(context, build);
        final List<Map<String, Object>> docs = facts.buildDocs(build);
        final Set<String> kept = facts.keptAtPromotion(build);
        if (docs.isEmpty() && promotion.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, String> destinations = destinations(call);
        final boolean nothingNew = docs.stream()
                .map(doc -> String.valueOf(doc.get("uuid")))
                .allMatch(uuid -> kept.contains(uuid) && keptStill(destinations, uuid));
        if (!nothingNew) {
            return Optional.empty();
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", ALREADY_PROMOTED);
        out.put("build", build);
        promotion.ifPresent(done -> {
            final ToolTimeZone zone = UserTimeZones.preference(context);
            out.put("promoted_at", zone.dateTime(done.at()) + " (" + zone.label() + ")");
            if (!done.documents().isEmpty()) {
                out.put("promoted", done.documents());
            }
        });
        final List<String> left = docs.stream()
                .map(doc -> doc.get("name") + " (" + doc.get("type") + ")")
                .toList();
        if (!left.isEmpty()) {
            out.put("left_in_workspace", left);
        }
        out.put("next", "Build '" + build + "' is already promoted" + (promotion.isPresent()
                ? " (promoted_at, as promoted lists)"
                : "") + ": nothing new is in it to promote, so this call changed nothing and nothing needs "
                        + "approving, rebuilding or copying again. Tell the user it is promoted, then call "
                        + "build_status build=" + build + " for the next step. Only a new version made in the build "
                        + "since (copy_pipeline) is promoted again.");
        return Optional.of(out);
    }

    // Whether a document kept at promotion stays kept: no destination given for it, or 'keep'.
    private static boolean keptStill(final Map<String, String> destinations, final String uuid) {
        return !destinations.containsKey(uuid)
               || KEEP.equals(NullSafe.string(destinations.get(uuid)).strip().toLowerCase(Locale.ROOT));
    }

    // What a promotion moved or wrote back, each in a line, as the session keeps it for a repeat call.
    private static List<String> promotedDocuments(final List<PromotionLayout.Step> plan) {
        final List<String> out = new ArrayList<>();
        for (final PromotionLayout.Step step : plan) {
            final String doc = step.doc().get("name") + " (" + step.doc().get("type") + ")";
            if (PromotionLayout.MOVE.equals(step.action())) {
                out.add(doc + " moved to " + step.target());
            } else if (PromotionLayout.WRITE_BACK.equals(step.action())) {
                out.add(doc + " written back over its original");
            }
        }
        return out;
    }

    // An aggregated feed's shared modules among the build's XSLTs (its common module and helpers, by their marks),
    // by UUID: a new version of one goes in a version folder of its own.
    private static Set<String> sharedModules(final Map<String, ModuleChecks.Marker> markers) {
        final Set<String> out = new LinkedHashSet<>();
        markers.forEach((uuid, marker) -> {
            if (ModuleChecks.HELPERS.equals(marker.kind()) || SourceTypeModule.COMMON.equals(marker.kind())) {
                out.add(uuid);
            }
        });
        return out;
    }

    // What the stages the user skipped made (BuildPlan.skipStage), each stage's said in a line: its pipelines (by
    // their stage), what only they use, and for indexing the build's index docs nothing else uses (PromotionUses).
    private Skipped skippedStages(final String build,
                                  final List<Map<String, Object>> docs,
                                  final Map<String, ModuleChecks.Marker> markers) {
        final Set<String> stages = facts.skippedStages(build);
        if (stages.isEmpty()) {
            return Skipped.NONE;
        }
        final Set<String> out = new LinkedHashSet<>();
        final List<DocRef> pipelines = new ArrayList<>();
        final List<String> said = new ArrayList<>();
        for (final String stage : new TreeSet<>(stages)) {
            final Set<String> pipelineStages = BuildPlan.pipelineStagesSkipped(Set.of(stage));
            final Set<String> ofStage = new LinkedHashSet<>();
            docs.stream()
                    .filter(doc -> PipelineDoc.TYPE.equals(doc.get("type"))
                                   && pipelineStages.contains(roleLocations.stageOrNone(String.valueOf(doc.get(
                            "uuid")))))
                    .forEach(doc -> {
                        ofStage.add(String.valueOf(doc.get("uuid")));
                        pipelines.add(ref(doc));
                    });
            final Set<String> made = new LinkedHashSet<>(new PromotionUses(documentAccess).skipped(docs, ofStage,
                    BuildPlan.STAGE_INDEXING.equals(stage), markers.keySet()));
            made.removeAll(out);
            if (made.isEmpty()) {
                continue;
            }
            out.addAll(made);
            said.add("Not promoted, left in the build's workspace as its "
                     + BuildPlan.skippableName(stage) + " stage was skipped: " + String.join(", ", docs.stream()
                    .filter(doc -> made.contains(String.valueOf(doc.get("uuid"))))
                    .map(doc -> doc.get("name") + " (" + doc.get("type") + ")")
                    .toList()));
        }
        return new Skipped(Set.copyOf(out), List.copyOf(pipelines), List.copyOf(said));
    }

    // The Elasticsearch indexes the skipped stages' pipelines indexed the build's sample into, offered for dropping.
    private List<PromotionProcessing.LeftIndex> leftIndexes(final List<DocRef> pipelines,
                                                            final List<Map<String, Object>> docs) {
        final Set<String> inBuild = new LinkedHashSet<>();
        docs.forEach(doc -> inBuild.add(String.valueOf(doc.get("uuid"))));
        final Map<String, PromotionProcessing.LeftIndex> out = new LinkedHashMap<>();
        for (final DocRef pipeline : pipelines) {
            promotionProcessing.elasticDestination(pipeline.getUuid())
                    .flatMap(destination -> promotionProcessing.leftIndexDrop(pipeline, destination, inBuild))
                    .ifPresent(left -> out.putIfAbsent(left.index(), left));
        }
        return List.copyOf(out.values());
    }

    // The filters outside the build that would take what its promoted pipelines write: each translation's output into
    // its feeds, and each pipeline's Error streams beside its input (an Events reader's input the translations'
    // feeds). The build's pipelines, those moved earlier and the originals its working copies are written back over
    // are its own.
    private List<LegacyFilters.Legacy> legacyFilters(final List<PromotionProcessing.Entry> processing,
                                                     final Set<String> inBuild,
                                                     final List<DocRef> movedEarlier,
                                                     final Map<String, String> originals) {
        if (legacyFiltersProvider == null || processing.isEmpty()) {
            return List.of();
        }
        final LegacyFilters legacyFilters = legacyFiltersProvider.get();
        final Set<String> sourceFeeds = new LinkedHashSet<>();
        processing.forEach(entry -> sourceFeeds.addAll(entry.feeds()));
        final Map<String, Set<String>> writes = new LinkedHashMap<>();
        for (final PromotionProcessing.Entry entry : processing) {
            legacyFilters.writes(entry.pipeline(), entry.feeds().isEmpty()
                            ? sourceFeeds
                            : entry.feeds(), null)
                    .forEach((feed, types) -> writes.computeIfAbsent(feed, ignored -> new LinkedHashSet<>())
                            .addAll(types));
        }
        final Set<String> ours = new LinkedHashSet<>(inBuild);
        movedEarlier.forEach(pipeline -> ours.add(pipeline.getUuid()));
        ours.addAll(originals.values());
        try {
            return legacyFilters.selecting(writes, ours::contains);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The filters outside the build couldn't be read: {}", e.getMessage()));
            return List.of();
        }
    }

    // The pipelines an earlier promotion of the build moved out of it before it stopped part way, still outside it,
    // given no filter yet (BuildRecords.MOVED_WITHOUT_FILTERS).
    private List<DocRef> movedEarlier(final String build) {
        try {
            return buildRecords.movedWithoutFilters(build).stream()
                    .filter(pipeline -> guard.buildOf(pipeline).isEmpty()
                                        && documentAccess.read(pipeline, PipelineDoc.class).isPresent())
                    .toList();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The pipelines moved by an earlier promotion of {} couldn't be read: "
                                               + "{}", build, e.getMessage()));
            return List.of();
        }
    }

    // Forgets the pipelines an earlier promotion moved, their filters made; the record may have gone with the build.
    private void forgetMovedEarlier(final String build) {
        try {
            buildRecords.rememberMovedWithoutFilters(build, List.of());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The record of build {} kept the pipelines moved earlier: {}", build,
                    e.getMessage()));
        }
    }

    // The pipelines the plan moves that are out of the build now (a promotion stopped part way).
    private List<DocRef> movedOutOfTheBuild(final List<PromotionLayout.Step> plan) {
        final List<DocRef> out = new ArrayList<>();
        for (final PromotionLayout.Step step : plan) {
            if (PromotionLayout.MOVE.equals(step.action()) && PipelineDoc.TYPE.equals(step.doc().get("type"))) {
                final DocRef pipeline = ref(step.doc());
                try {
                    if (guard.buildOf(pipeline).isEmpty()) {
                        out.add(pipeline);
                    }
                } catch (final RuntimeException e) {
                    // Where it is can't be told: not said to be moved.
                    LOGGER.debug(() -> LogUtil.message("Where {} is couldn't be read: {}", pipeline, e.getMessage()));
                }
            }
        }
        return out;
    }

    // The drops of the indexes of the build's Elastic Index docs made to test with (its test documents, tidied up,
    // never promoted), each on its cluster and no one else's; an index a skipped stage's drop names already is left
    // out.
    private List<PromotionProcessing.LeftIndex> testIndexDrops(final List<Map<String, Object>> docs,
                                                               final Set<String> testDocs,
                                                               final List<PromotionProcessing.LeftIndex> offered) {
        final Set<String> inBuild = new LinkedHashSet<>();
        docs.forEach(doc -> inBuild.add(String.valueOf(doc.get("uuid"))));
        final Map<String, PromotionProcessing.LeftIndex> out = new LinkedHashMap<>();
        offered.forEach(left -> out.put(left.index(), null));
        for (final Map<String, Object> doc : docs) {
            if (!ElasticIndexDoc.TYPE.equals(doc.get("type")) || !testDocs.contains(String.valueOf(doc.get("uuid")))) {
                continue;
            }
            try {
                documentAccess.read(ref(doc), ElasticIndexDoc.class)
                        .filter(index -> index.getClusterRef() != null
                                         && NullSafe.isNonBlankString(index.getIndexName()))
                        .flatMap(index -> {
                            final Map<String, Object> destination = new LinkedHashMap<>();
                            destination.put("index name", index.getIndexName());
                            destination.put("cluster", index.getClusterRef().getName());
                            destination.put(IndexTemplateAgreements.CLUSTER_UUID, index.getClusterRef().getUuid());
                            return promotionProcessing.leftIndexDrop(null, destination, inBuild);
                        })
                        .ifPresent(left -> out.putIfAbsent(left.index(), left));
            } catch (final RuntimeException e) {
                // Not offered where it can't be read.
                LOGGER.debug(() -> LogUtil.message("Elastic Index doc {} not read: {}", doc.get("uuid"),
                        e.getMessage()));
            }
        }
        return out.values().stream().filter(Objects::nonNull).toList();
    }

    // The feeds the build is for, with the build's own feeds the plan moves out of it (a new feed), each once
    // whatever its case.
    private static List<String> withNewFeeds(final List<String> buildFeeds, final List<PromotionLayout.Step> plan) {
        final Map<String, String> out = new LinkedHashMap<>();
        buildFeeds.forEach(feed -> out.putIfAbsent(feed.toLowerCase(Locale.ROOT), feed));
        plan.stream()
                .filter(step -> PromotionLayout.MOVE.equals(step.action())
                                && FeedDoc.TYPE.equals(step.doc().get("type")))
                .map(step -> String.valueOf(step.doc().get("name")))
                .forEach(feed -> out.putIfAbsent(feed.toLowerCase(Locale.ROOT), feed));
        return List.copyOf(out.values());
    }

    // The build's documents nothing it promotes uses (PromotionUses): they stay in the build. An aggregated feed's
    // modules are always promoted.
    private Set<String> unused(final List<Map<String, Object>> docs, final Map<String, ModuleChecks.Marker> markers) {
        return new PromotionUses(documentAccess).unused(docs, markers.keySet());
    }

    // The documents left in the build because nothing promoted uses them, as the approval lists them.
    private static List<String> notUsed(final List<PromotionLayout.Step> plan) {
        return plan.stream()
                .filter(step -> PromotionLayout.KEEP.equals(step.action())
                                && PromotionLayout.NOT_USED.equals(step.target()))
                .map(step -> step.doc().get("name") + " (" + step.doc().get("type") + ")")
                .toList();
    }

    // A build starting from an existing pipeline (the user's choice, or a copy of a hand-written translation pipeline
    // made without it asked) whose catalogue of event types isn't confirmed, each event type and the catch-all: refused
    // before any review. Otherwise a copy of a hand-written pipeline may be promoted with catalogue_event_types never
    // called, or its read-back never put to the user. A new version of an indexing pipeline alone has no catalogue to
    // confirm.
    private void refuseUncatalogued(final String build, final List<Map<String, Object>> docs) {
        final boolean chosen = facts.startFrom(build)
                .map(startFrom -> ExistingTranslations.EXISTING.equals(startFrom.get("choice")))
                .orElse(false);
        if (!chosen && docs.stream().noneMatch(this::translationCopy)) {
            return;
        }
        if (facts.catalogued(docs)) {
            return;
        }
        throw new ToolRefusal("Not promoted: build '" + build + "' starts from an existing pipeline, and its "
                              + "catalogue of event types isn't confirmed by the user yet (each event type, then "
                              + "the catch-all). Its copy's XSLT read back first (rebuild_mapping, where not yet "
                              + "done), then catalogue_event_types build=" + build + " shows the event types read "
                              + "back and their check against the sample, and confirm=true puts them to the user "
                              + "in its forms; then promote_build again.");
    }

    // A new version of a translation pipeline whose XSLT keeps no mapping it was generated from: a pipeline copied into
    // the build (copy_pipeline) whose stage is translation, its original's translation hand-written (one described in
    // place included) or written by the tools as code (onboard, or save_xslt with code), as copy_pipeline's guard tells
    // it (one test judges a copy everywhere). A copy of one keeping a generated mapping carries its promoted catalogue,
    // as before.
    private boolean translationCopy(final Map<String, Object> doc) {
        if (!PipelineDoc.TYPE.equals(doc.get("type")) || doc.get("version_of") == null) {
            return false;
        }
        try {
            return "translation".equals(facts.pipelineShape(String.valueOf(doc.get("uuid"))).stage())
                   && !facts.translationKeepsGeneratedMapping(String.valueOf(doc.get("version_of")));
        } catch (final PipelineUnreadableException e) {
            return false;
        }
    }

    // A working copy of a promoted pipeline, or of the code it runs (its XSLTs, text converters, an aggregated feed's
    // shared modules), from a build opened before new versions became the only way (no change in place of a promoted
    // pipeline or the code it runs, nor of a feed's common module or helpers): refused, not written back. Documentation
    // is updated in place as before; an unchanged XSLT or converter copy is only discarded.
    private void refuseCodeWorkingCopies(final List<Map<String, Object>> docs, final Set<String> shared) {
        final List<String> refused = new ArrayList<>();
        boolean modules = false;
        for (final Map<String, Object> doc : docs) {
            final Object copyOf = doc.get("working_copy_of");
            final String type = String.valueOf(doc.get("type"));
            if (copyOf == null || !CODE_TYPES.contains(type)) {
                continue;
            }
            if (!PipelineDoc.TYPE.equals(type) && stepWrites.unchangedCopy(doc, String.valueOf(copyOf))) {
                continue;
            }
            refused.add(type + " '" + doc.get("name") + "'");
            modules |= shared.contains(String.valueOf(doc.get("uuid")));
        }
        if (!refused.isEmpty()) {
            throw new ToolRefusal("Not promoted: " + String.join(", ", refused) + (refused.size() == 1
                    ? " is a working copy"
                    : " are working copies") + " of a promoted pipeline's code, which changes only by a new "
                                  + "version, never written back in place. In this build, make a new version "
                                  + "instead: copy_pipeline of the promoted pipeline (it copies its code under the "
                                  + "new version's names), carry the change over to the new version's XSLT, and "
                                  + "delete the working copies (in Stroom); then promote_build again." + (modules
                ? " An aggregated feed's common module or helpers changes the same way: delete its working copy, "
                  + "and build_translation_xslt of the build's group makes the new version of it that the group "
                  + "imports."
                : "") + " Nothing was changed.");
        }
    }

    // The new events (or records) versions promoted, each with its predecessor: their follow-on pipelines read the
    // predecessor's Events.
    private Map<DocRef, DocRef> eventsVersions(final List<PromotionLayout.Step> plan,
                                               final Map<String, String> predecessors) {
        final Map<DocRef, DocRef> out = new LinkedHashMap<>();
        for (final PromotionLayout.Step step : plan) {
            final String uuid = String.valueOf(step.doc().get("uuid"));
            if (PromotionLayout.MOVE.equals(step.action()) && PipelineDoc.TYPE.equals(step.doc().get("type"))
                && PromotionRoleRoots.isRole(WriteGuard.SOURCE_ROLES, step.role()) && predecessors.containsKey(uuid)) {
                places.find(predecessors.get(uuid)).ifPresent(before -> out.put(ref(step.doc()),
                        new DocRef(PipelineDoc.TYPE, before.getUuid(), before.getName())));
            }
        }
        return out;
    }

    // What each earlier version keeps once its new version takes the build's feeds, by its name: its filters selecting
    // feeds outside the build (or feeds that can't be listed), never advised to be disabled or removed; none listed
    // for one that keeps nothing. No earlier version given without the switch-over (tests that make the tool
    // themselves), or where its filters can't be read.
    private Map<String, List<String>> keeps(final Map<String, String> predecessors,
                                            final List<PromotionProcessing.Entry> processing) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        if (switchOverProvider == null || predecessors.isEmpty()) {
            return out;
        }
        final Set<String> moving = new LinkedHashSet<>();
        processing.forEach(entry -> moving.addAll(entry.feeds()));
        for (final String predecessor : new LinkedHashSet<>(predecessors.values())) {
            try {
                places.find(predecessor).ifPresent(found -> {
                    final List<String> kept = switchOverProvider.get().keeps(new DocRef(PipelineDoc.TYPE,
                            found.getUuid(), found.getName()), moving);
                    out.put(found.getName(), kept);
                });
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("No filters of the earlier version {}: {}", predecessor,
                        e.getMessage()));
            }
        }
        return out;
    }

    // How much each new filter's feeds hold, as the review and the approval say it; none without the counts (tests
    // that make the tool themselves).
    private List<String> volumesSaid(final List<PromotionProcessing.Entry> processing, final ToolTimeZone zone) {
        if (feedVolumesProvider == null) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        final Set<String> said = new LinkedHashSet<>();
        for (final PromotionProcessing.Entry entry : processing) {
            for (final String feed : entry.feeds()) {
                if (said.add(feed.toLowerCase(Locale.ROOT) + "|" + entry.streamType())) {
                    out.add(feedVolumesProvider.get().volume(feed, entry.streamType()).saidPlainly(zone));
                }
            }
        }
        return out;
    }

    /// What else the user is to know once the build is promoted, of the earlier versions (the tools never enable, end
    /// or change a filter): what each earlier version keeps (never to be disabled or removed while it serves them),
    /// the follow-on filters that stay too, and those reading only an earlier version that translates no other feed,
    /// which the user may disable once the new version's output is right.
    ///
    /// @param followOnFilters What promotion made for the pipelines reading an earlier version's Events.
    /// @param keeps           What each earlier version keeps, by its name (none listed: it keeps nothing; not given:
    ///                        not known, and nothing is said of what reads its Events).
    /// @return The sentences, in order.
    static List<String> laterSteps(final List<Map<String, Object>> followOnFilters,
                                   final Map<String, List<String>> keeps) {
        final List<String> steps = new ArrayList<>();
        keeps.forEach((name, kept) -> {
            if (!kept.isEmpty()) {
                steps.add("Keep '" + name + "' for the feeds this build doesn't move: " + String.join("; ", kept)
                          + ". Don't disable or remove it while it serves them.");
            }
        });
        final List<String> following = new ArrayList<>();
        final List<String> retiring = new ArrayList<>();
        for (final Map<String, Object> filter : followOnFilters) {
            final String on = PromotionLinks.filterOn(filter.get("copied_from"), filter);
            final List<String> kept = keeps.get(String.valueOf(filter.get("in_place_of")));
            if (kept != null && kept.isEmpty()) {
                retiring.add(on);
            } else if (kept != null) {
                following.add(on + " (reading the Events of '" + filter.get("in_place_of") + "')");
            }
        }
        if (!following.isEmpty()) {
            steps.add("Keep these too, as the earlier version they read still translates feeds: "
                      + String.join("; ", following) + ".");
        }
        if (retiring.size() == 1) {
            steps.add("Once the new version's output is right, disable " + retiring.getFirst() + ", which reads the "
                      + "earlier version's Events.");
        } else if (!retiring.isEmpty()) {
            steps.add("Once the new version's output is right, disable these, which read the earlier version's "
                      + "Events: " + String.join("; ", retiring) + ".");
        }
        return steps;
    }

    // Where each document goes: its folder, and the role it is laid out under there (layOut puts it in its role's
    // and version's folders below).
    private List<PromotionLayout.Step> plan(final List<Map<String, Object>> docs,
                                            final Map<String, String> destinations,
                                            final List<String> sources,
                                            final Map<String, String> besideFeeds,
                                            final Placed given,
                                            final Map<String, ModuleChecks.Marker> markers) {
        final List<PromotionLayout.Step> plan = new ArrayList<>();
        for (final Map<String, Object> doc : docs) {
            final String uuid = String.valueOf(doc.get("uuid"));
            final String type = String.valueOf(doc.get("type"));
            final Object copyOf = doc.get("working_copy_of");
            if (!destinations.containsKey(uuid) && given.skipped().contains(uuid)) {
                // Made by a stage the user skipped (build_status skip_stage): never promoted, nor written back, unless
                // given a folder by its uuid.
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.KEEP, SKIPPED_STAGE_KEPT, null));
            } else if (copyOf != null && PipelineDoc.TYPE.equals(type)) {
                // The copied pipeline only existed to step the working copies; the original keeps running.
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.DISCARD, "deleted after write-back", null));
            } else if (copyOf != null && stepWrites.unchangedCopy(doc, String.valueOf(copyOf))) {
                // An unchanged working copy XSLT must not be listed as "updated from its working copy" in the layout
                // and updated_in_place while the promotion discards it. Decided here, so both agree.
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.DISCARD, PromotionWrites.UNCHANGED_COPY, null));
            } else if (copyOf != null) {
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.WRITE_BACK, String.valueOf(copyOf), null));
            } else if (given.testFeeds().contains(uuid)) {
                // The build's test feed must not be in the layout, or the agent asks the user whether to promote it. It
                // holds only the sample's Events: never promoted, whatever the destinations say. A test index,
                // likewise, holds only the sample's documents.
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.KEEP, FeedDoc.TYPE.equals(type)
                        ? TEST_FEED_KEPT
                        : DashboardDoc.TYPE.equals(type)
                                ? TEST_DASHBOARD_KEPT
                                : TEST_INDEX_KEPT, null));
            } else if (!destinations.containsKey(uuid) && given.unused().contains(uuid)) {
                // An older Data Splitter the build has replaced must not be promoted with the rest. A folder given for
                // it by its uuid promotes it all the same.
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.KEEP, PromotionLayout.NOT_USED, null));
            } else if (!destinations.containsKey(uuid) && KEEP.equals(besideFeeds.get(uuid))) {
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.KEEP, "left in the workspace: a survey doc "
                                                                             + "stays in its build", null));
            } else if (!destinations.containsKey(uuid) && besideFeeds.containsKey(uuid)) {
                String target = String.join("/", WriteGuard.folderParts(besideFeeds.get(uuid)));
                // The group's own output feed: in the group's folder beside the feed. A module XSLT is laid out under
                // its role: a shared module's (Common, Helpers) in the feed's folder, a group's with its pipeline in
                // the group's (not at the feed's folder, beside the common module and helpers, apart from its
                // pipeline).
                final String role = PromotionRoleRoots.moduleRole(doc, markers.get(uuid));
                if (role == null && given.group() != null && given.group().docs().contains(uuid)) {
                    target = target + "/" + given.group().name();
                }
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.MOVE, target, role));
            } else if (KEEP.equals(NullSafe.string(destinations.get(uuid)).strip().toLowerCase(Locale.ROOT))) {
                // A test feed the agent made must not have nowhere to go but production: with no way to leave it out,
                // the agent would never promote the fix.
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.KEEP, "left in the workspace", null));
            } else if (FeedDoc.TYPE.equals(type) && !destinations.containsKey(uuid)
                       && (!sources.isEmpty() || String.valueOf(doc.get("name")).endsWith(OutputFeeds.TEST_FEED))) {
                // Promoted only when the user gives it a folder of its own (a new feed version, say).
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.KEEP, "left in the workspace: a test feed",
                        null));
            } else {
                final Placing placing = target(doc, docs, destinations, given.source());
                // A document of a role is laid out under its source's folder, whatever folder its type was given:
                // the role's location is chosen by role (destinations keyed by role), one document's by its uuid. A
                // new version with nowhere else to go is laid out beside its predecessor.
                final String role = destinations.containsKey(uuid) || placing.besideProduction()
                        ? null
                        : firstGiven(roleLocations.roleOf(doc), PromotionRoleRoots.moduleRole(doc, markers.get(uuid)));
                final String placeTarget = role != null && given.source() != null && given.source().own() != null
                        ? given.source().own()
                        : firstGiven(placing.target(), role == null
                                ? null
                                : layout.predecessorFolder(doc)
                                        .map(folder -> PromotionLayout.predecessor(folder).base())
                                        .orElse(null));
                if (placeTarget == null) {
                    // A document of a role may yet go with its pipeline (laid out below); else it is named with the
                    // others that have no destination.
                    plan.add(new PromotionLayout.Step(doc, PromotionLayout.MOVE, null, role));
                    continue;
                }
                String target = String.join("/", WriteGuard.folderParts(placeTarget));
                if (!destinations.containsKey(uuid) && !placing.besideProduction() && given.source() != null) {
                    // In a folder of the source's own, never straight into a parent of other sources (whose role
                    // subfolders every source would share).
                    target = given.folders().ownFolder(target, given.source().name());
                }
                plan.add(new PromotionLayout.Step(doc, PromotionLayout.MOVE, target, role));
            }
        }
        return plan;
    }

    // Every document with no destination, said at once (not one document at a time, the Dashboard's, then the
    // TextConverter's, a failed call each).
    private static void refuseUnplaced(final List<PromotionLayout.Step> plan, final Placed given) {
        final List<Map<String, Object>> unplaced = plan.stream()
                .filter(step -> PromotionLayout.MOVE.equals(step.action()) && step.target() == null)
                .map(PromotionLayout.Step::doc)
                .toList();
        if (!unplaced.isEmpty()) {
            final Set<String> placed = new TreeSet<>(moveTargets(plan));
            final Set<String> types = new TreeSet<>();
            unplaced.forEach(doc -> types.add(String.valueOf(doc.get("type"))));
            throw new ToolRefusal("No destination for " + String.join("; ", unplaced.stream()
                    .map(doc -> doc.get("type") + " '" + doc.get("name") + "' (" + doc.get("uuid") + ")")
                    .toList()) + ". Add each to destinations, by type (" + String.join(", ", types) + ": a folder) "
                                  + "or by document uuid (a folder, or 'keep' to leave it in the workspace), where "
                                  + "the user wants it; a folder is an explorer path, e.g. /Feeds/Events/Acme"
                                  + (placed.isEmpty()
                    ? ""
                    : ". The others have one: " + String.join(", ", placed))
                                  + (given.source() == null
                    ? ""
                    : ". The source's own folder, as its siblings have one: " + given.source().own()
                      + " (a parent of other sources given by type is read as it)") + ". Nothing was changed.");
        }
    }

    /// A pipeline's or index's Documentation (or evaluation report), not given a destination of its own, goes
    /// wherever the document it documents goes, its role subfolder too: a folder given by uuid, a version folder,
    /// or the source's own folder alike (never placed by type apart from it). Where a pipeline and an index share a
    /// name, the Documentation of that name is the pipeline's.
    ///
    /// @param plan         The promotion's steps, changed in place.
    /// @param destinations The destinations given, by document UUID among them.
    static void besideWhatItDocuments(final List<PromotionLayout.Step> plan,
                                      final Map<String, String> destinations) {
        // A pipeline's first: a Documentation doc is named after what it documents, and an index doc named as a
        // pipeline is documented by that pipeline's documentation (its indexing pipeline documents it).
        final Map<String, PromotionLayout.Step> documented = new LinkedHashMap<>();
        for (final boolean pipelines : List.of(true, false)) {
            for (final PromotionLayout.Step step : plan) {
                final Object type = step.doc().get("type");
                final boolean documents = pipelines
                        ? PipelineDoc.TYPE.equals(type)
                        : INDEX_TYPES.contains(String.valueOf(type));
                if (PromotionLayout.MOVE.equals(step.action()) && documents) {
                    documented.putIfAbsent(String.valueOf(step.doc().get("name")), step);
                }
            }
        }
        plan.replaceAll(step -> {
            final String name = String.valueOf(step.doc().get("name"));
            final String named = name.endsWith(WriteDocumentationTool.EVALUATION)
                    ? name.substring(0, name.length() - WriteDocumentationTool.EVALUATION.length())
                    : name;
            final PromotionLayout.Step of = documented.get(named);
            if (of == null || !PromotionLayout.MOVE.equals(step.action())
                || !DocumentationDoc.TYPE.equals(step.doc().get("type"))
                || destinations.containsKey(String.valueOf(step.doc().get("uuid")))) {
                return step;
            }
            return new PromotionLayout.Step(step.doc(), PromotionLayout.MOVE, of.target(), of.role());
        });
    }

    // A verification dashboard, not given a destination of its own, goes wherever the index it searches goes
    // (dashboards with the index they search).
    private void withWhatItSearches(final List<PromotionLayout.Step> plan, final Map<String, String> destinations) {
        final Map<String, String> indexes = new LinkedHashMap<>();
        plan.stream()
                .filter(step -> PromotionLayout.MOVE.equals(step.action())
                                && INDEX_TYPES.contains(String.valueOf(step.doc().get("type"))))
                .forEach(step -> indexes.put(String.valueOf(step.doc().get("uuid")), step.target()));
        if (indexes.isEmpty()) {
            return;
        }
        plan.replaceAll(step -> {
            if (!PromotionLayout.MOVE.equals(step.action()) || !DashboardDoc.TYPE.equals(step.doc().get("type"))
                || destinations.containsKey(String.valueOf(step.doc().get("uuid")))) {
                return step;
            }
            return searched(ref(step.doc())).stream()
                    .filter(indexes::containsKey)
                    .findFirst()
                    .map(index -> step.withTarget(indexes.get(index)))
                    .orElse(step);
        });
    }

    // The types given 'keep' in destinations: keys that are no build document's uuid.
    private static Set<String> keptByType(final Map<String, String> destinations,
                                          final List<Map<String, Object>> docs) {
        final Set<String> uuids = new HashSet<>();
        docs.forEach(doc -> uuids.add(String.valueOf(doc.get("uuid"))));
        final Set<String> types = new LinkedHashSet<>();
        destinations.forEach((key, target) -> {
            if (!uuids.contains(key) && KEEP.equals(NullSafe.string(target).strip().toLowerCase(Locale.ROOT))) {
                types.add(key);
            }
        });
        return types;
    }

    // Each document promoted though its type was given 'keep' (a verification dashboard going with the index it
    // searches, say): said in the layout's warnings, with how to leave it.
    private static List<String> promotedThoughKeptByType(final List<PromotionLayout.Step> plan,
                                                         final Set<String> keptByType) {
        final List<String> said = new ArrayList<>();
        for (final PromotionLayout.Step step : plan) {
            final String type = String.valueOf(step.doc().get("type"));
            if (!PromotionLayout.MOVE.equals(step.action()) || step.target() == null || !keptByType.contains(type)) {
                continue;
            }
            final Object name = Objects.requireNonNullElse(step.doc().get(PromotionLayout.RENAMED_FROM),
                    step.doc().get("name"));
            said.add(type + " '" + name + "' is promoted to " + step.target() + ", though 'keep' was given for "
                     + type + ": 'keep' leaves a document in the workspace only by its uuid (give "
                     + step.doc().get("uuid") + " 'keep' to leave it).");
        }
        return said;
    }

    // A verification dashboard promoted is named for the production index it searches once re-pointed
    // (VerifyIndexTool.dashboardName), as it moves; one whose new name a dashboard in its folder has already keeps its
    // own. Each said in the layout's warnings.
    private List<String> namedForProduction(final List<PromotionLayout.Step> plan,
                                            final Map<String, String> testIndexes) {
        final List<String> said = new ArrayList<>();
        plan.replaceAll(step -> {
            if (!PromotionLayout.MOVE.equals(step.action()) || !PromotionWrites.isVerificationDashboard(step.doc())) {
                return step;
            }
            final String name = String.valueOf(step.doc().get("name"));
            final Optional<String> index = searched(ref(step.doc())).stream()
                    .findFirst()
                    .map(uuid -> testIndexes.getOrDefault(uuid, uuid))
                    .flatMap(documentAccess::findDocRef)
                    .map(DocRef::getName);
            if (index.isEmpty() || VerifyIndexTool.dashboardName(index.get()).equals(name)) {
                return step;
            }
            final String wanted = VerifyIndexTool.dashboardName(index.get());
            if (dashboardIn(step.target(), wanted)) {
                said.add("Dashboard '" + name + "' keeps its name: a dashboard '" + wanted + "' is already in "
                         + step.target() + ".");
                return step;
            }
            said.add("Dashboard '" + name + "' is promoted as '" + wanted + "', named for the production index it "
                     + "searches.");
            final Map<String, Object> doc = new LinkedHashMap<>(step.doc());
            doc.put("name", wanted);
            doc.put(PromotionLayout.RENAMED_FROM, name);
            doc.put(PromotionLayout.RENAMED_WHY, "named for the production index it searches");
            return new PromotionLayout.Step(doc, step.action(), step.target(), step.role());
        });
        return said;
    }

    // Whether a dashboard of a name is in a folder already (none where the folder is yet to be made).
    private boolean dashboardIn(final String path, final String name) {
        final WriteGuard.ResolvedFolder resolved = guard.resolveFolder(path);
        if (!resolved.missing().isEmpty()) {
            return false;
        }
        return documentAccess.children(resolved.folder().docRef()).stream()
                .map(ExplorerNode::getDocRef)
                .filter(Objects::nonNull)
                .anyMatch(child -> DashboardDoc.TYPE.equals(child.getType()) && name.equals(child.getName()));
    }

    // Where each new survey doc and source type registry goes, by uuid: `keep` for a survey doc, which stays in the
    // build (not asked), or the folder of its feed for a registry. A registry always goes beside the feed: the registry
    // is a doc beside the feed, where later builds find it; kept in the build, it would hold the promoted build open on
    // the feed for ever. One whose feed has no folder yet is placed as before.
    private Map<String, String> besideFeeds(final List<Map<String, Object>> docs,
                                            final Map<String, String> destinations,
                                            final SourceFolders folders) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final Map<String, Object> doc : docs) {
            final String name = String.valueOf(doc.get("name"));
            final String uuid = String.valueOf(doc.get("uuid"));
            final boolean survey = FeedDocNames.isNamed(name, FeedDocNames.SURVEY);
            final boolean registry = FeedDocNames.isNamed(name, FeedDocNames.SOURCE_TYPES);
            if (!DocumentationDoc.TYPE.equals(doc.get("type")) || doc.get("working_copy_of") != null
                || !(survey || registry)) {
                continue;
            }
            if (registry && KEEP.equals(NullSafe.string(destinations.get(uuid)).strip().toLowerCase(Locale.ROOT))) {
                throw new ToolRefusal("The source type registry '" + name + "' goes beside its feed, where later "
                                      + "builds find it: it can't be kept in the workspace. Leave its uuid out of "
                                      + "destinations. Nothing was changed.");
            }
            if (destinations.containsKey(uuid)) {
                continue;
            }
            if (survey) {
                out.put(uuid, KEEP);
                continue;
            }
            final String feed = FeedDocNames.feedOf(name, FeedDocNames.SOURCE_TYPES).orElseThrow();
            feedFolder(feed, docs, destinations).ifPresent(folder -> out.put(uuid, folders.ownFolder(folder, feed)));
        }
        return out;
    }

    // An aggregated feed's modules (its helpers, common module and groups, by the marker the generator
    // writes in each) and its groups' output feeds of their own: under the feed, where a later build finds them
    // through the registry (each module laid out in its role's version folder there). Not working copies (written
    // back where their originals are), nor any given a destination.
    private Map<String, String> modulesBeside(final String build,
                                              final List<Map<String, Object>> docs,
                                              final Map<String, String> destinations,
                                              final SourceFolders folders,
                                              final Map<String, ModuleChecks.Marker> markers) {
        final Optional<String> feed = docs.stream()
                .filter(doc -> DocumentationDoc.TYPE.equals(doc.get("type")))
                .map(doc -> String.valueOf(doc.get("name")))
                .flatMap(name -> FeedDocNames.feedOf(name, FeedDocNames.SOURCE_TYPES).stream())
                .findFirst();
        final Optional<String> folder = feed.flatMap(name -> feedFolder(name, docs, destinations)
                .map(found -> folders.ownFolder(found, name)));
        if (folder.isEmpty()) {
            return Map.of();
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final Map<String, Object> doc : docs) {
            final String uuid = String.valueOf(doc.get("uuid"));
            if (destinations.containsKey(uuid) || doc.get("working_copy_of") != null) {
                continue;
            }
            if (markers.containsKey(uuid) || (FeedDoc.TYPE.equals(doc.get("type")) && groupOutput(build, doc))) {
                out.put(uuid, folder.get());
            }
        }
        return out;
    }

    // The group named by the mark of one of the build's group XSLTs: new ones, or working copies.
    private static Optional<String> markedGroup(final List<Map<String, Object>> docs,
                                                final Map<String, ModuleChecks.Marker> markers,
                                                final boolean copies) {
        return docs.stream()
                .filter(doc -> (doc.get("working_copy_of") != null) == copies)
                .map(doc -> markers.get(String.valueOf(doc.get("uuid"))))
                .filter(marker -> marker != null && SourceTypeModule.GROUP.equals(marker.kind()))
                .map(ModuleChecks.Marker::name)
                .filter(NullSafe::isNonBlankString)
                .findFirst();
    }

    // The module mark of each of the build's XSLTs that has one (its helpers, common module or group), by UUID.
    private Map<String, ModuleChecks.Marker> markers(final List<Map<String, Object>> docs) {
        final Map<String, ModuleChecks.Marker> out = new LinkedHashMap<>();
        for (final Map<String, Object> doc : ofType(docs, XsltDoc.TYPE)) {
            documentAccess.read(ref(doc), XsltDoc.class)
                    .flatMap(xslt -> ModuleChecks.marker(NullSafe.string(xslt.getData())))
                    .ifPresent(marker -> out.put(String.valueOf(doc.get("uuid")), marker));
        }
        return out;
    }

    // An aggregated feed's build's source type group (a build makes one): its name, by the build's scope, else by its
    // new group XSLT's mark, else a working copy's (a build joining a group); and the documents of the group's own that
    // go beside the feed (its new XSLT and its output feed of its own), in its folder there. Null for a build of no
    // group: its documents are placed as before. By the first mark found, a second group's build would take the first
    // group's name from the copy of its XSLT the build holds.
    private GroupPlace group(final String build,
                             final List<Map<String, Object>> docs,
                             final Map<String, ModuleChecks.Marker> markers) {
        Optional<String> name = groupsProvider == null
                ? Optional.empty()
                : groupsProvider.get().scopedGroup(build, List.of());
        if (name.isEmpty()) {
            name = markedGroup(docs, markers, false).or(() -> markedGroup(docs, markers, true));
        }
        if (name.isEmpty()) {
            return null;
        }
        final Set<String> own = new LinkedHashSet<>();
        for (final Map<String, Object> doc : docs) {
            final String uuid = String.valueOf(doc.get("uuid"));
            if (doc.get("working_copy_of") != null) {
                continue;
            }
            final ModuleChecks.Marker marker = markers.get(uuid);
            // Another group's XSLT the build holds is placed as a module is, beside the feed.
            if ((marker != null && SourceTypeModule.GROUP.equals(marker.kind())
                 && name.get().equals(NullSafe.string(marker.name()).strip()))
                || (FeedDoc.TYPE.equals(doc.get("type")) && groupOutput(build, doc))) {
                own.add(uuid);
            }
        }
        // A folder's name: a slash in the group's name would make it two.
        return new GroupPlace(name.get().strip().replace('/', '-'), own);
    }

    // A feed made in the build as a source type group's output feed of its own.
    private boolean groupOutput(final String build, final Map<String, Object> feed) {
        return buildRecords.entry(build, String.valueOf(feed.get("uuid"))).get(BuildFeeds.GROUP_OUTPUT) != null;
    }

    // The folder a feed's documents go beside: an existing feed's own, or where the build's feed of that name goes.
    private Optional<String> feedFolder(final String feed,
                                        final List<Map<String, Object>> docs,
                                        final Map<String, String> destinations) {
        final Optional<Map<String, Object>> own = ofType(docs, FeedDoc.TYPE).stream()
                .filter(doc -> feed.equalsIgnoreCase(String.valueOf(doc.get("name"))))
                .findFirst();
        if (own.isPresent()) {
            return Optional.ofNullable(firstGiven(destinations.get(String.valueOf(own.get().get("uuid"))),
                    destinations.get(FeedDoc.TYPE)));
        }
        return places.named(FeedDoc.TYPE, feed).stream()
                .filter(ref -> guard.buildOf(ref).isEmpty())
                .findFirst()
                .flatMap(places::folderOf);
    }

    // The destination a new document goes to, and whether it is beside a production document.
    private Placing target(final Map<String, Object> doc,
                           final List<Map<String, Object>> docs,
                           final Map<String, String> destinations,
                           final Source source) {
        final String uuid = String.valueOf(doc.get("uuid"));
        final String type = String.valueOf(doc.get("type"));
        final String name = String.valueOf(doc.get("name"));
        String target = firstGiven(destinations.get(uuid), destinations.get(type));
        if (target == null && DocumentationDoc.TYPE.equals(type)
            && (FeedDocNames.isNamed(name, FeedDocNames.SOURCE_NOTES) || FeedDocNames.isReference(name))) {
            // The source's notes and reference documents: beside the feed, where later work on it looks (in the
            // source's own folder, as its registry is, not the parent of the sources).
            final List<Map<String, Object>> feeds = ofType(docs, FeedDoc.TYPE);
            target = source != null && source.own() != null
                    ? source.own()
                    : feeds.size() == 1
                            ? firstGiven(destinations.get(String.valueOf(feeds.getFirst().get("uuid"))),
                            destinations.get(FeedDoc.TYPE))
                            : null;
        }
        if (target == null && DocumentationDoc.TYPE.equals(type)) {
            // The documentation of a pipeline promoted with it: wherever that pipeline goes.
            final Map<String, Object> same = docs.stream()
                    .filter(d -> PipelineDoc.TYPE.equals(d.get("type")) && name.equals(d.get("name"))
                                 && d.get("working_copy_of") == null)
                    .findFirst()
                    .orElse(null);
            target = same == null
                    ? null
                    : firstGiven(destinations.get(String.valueOf(same.get("uuid"))),
                            destinations.get(PipelineDoc.TYPE));
        }
        if (target == null && DashboardDoc.TYPE.equals(type)) {
            target = dashboardTarget(doc, docs, destinations);
        }
        if (target == null && DocumentationDoc.TYPE.equals(type)) {
            target = besideProductionDoc(docs, name);
            if (target != null) {
                return new Placing(target, true);
            }
        }
        return new Placing(target, false);
    }

    // The documentation of a production pipeline (an in-place change's) or an existing index: beside it. An
    // evaluation report goes beside the pipeline it evaluates. Null when there is none (or several).
    private String besideProductionDoc(final List<Map<String, Object>> docs, final String name) {
        final String named = name.endsWith(WriteDocumentationTool.EVALUATION)
                ? name.substring(0, name.length() - WriteDocumentationTool.EVALUATION.length())
                : name;
        final List<DocRef> outside = new ArrayList<>();
        for (final String kind : List.of(PipelineDoc.TYPE, ElasticIndexDoc.TYPE, LuceneIndexDoc.TYPE)) {
            places.named(kind, named).stream()
                    .filter(found -> !BuildDocumentation.inBuild(docs, found.getUuid()))
                    .forEach(outside::add);
        }
        return outside.size() == 1
                ? places.folderOf(outside.getFirst()).orElse(null)
                : null;
    }

    // The build's test indexes, each with the production index doc's UUID it stands in for; none without the tool.
    private Map<String, String> testIndexes(final String build) {
        return testIndexesProvider == null
                ? Map.of()
                : testIndexesProvider.get().testIndexes(build);
    }

    // The build's test indexes and new versions' Index docs, each with the production index doc's UUID it is taken as
    // for double indexing; none without the tool.
    private Map<String, String> sameIndexes(final String build) {
        return testIndexesProvider == null
                ? Map.of()
                : testIndexesProvider.get().sameIndexes(build);
    }

    // A production Lucene index lacking fields the index plan of a new version of its indexing pipeline writes holds
    // the promotion: a new version writes to a new Index doc of its own, made with them, and the old one is never
    // changed.
    private static void refuseProductionIndexChanges(final List<BuildTestIndexes.FieldAddition> lacking) {
        final List<String> production = lacking.stream()
                .filter(addition -> !addition.given())
                .map(BuildTestIndexes.FieldAddition::said)
                .toList();
        if (!production.isEmpty()) {
            throw new ToolRefusal("Not promoted: " + String.join("; ", production) + ". A new version of a Lucene "
                                  + "indexing pipeline writes to a new Index doc of its own, never changing the old "
                                  + "one: point it back at the Index doc copy_pipeline made for it (update_pipeline), "
                                  + "or make the new version again with copy_pipeline, then promote_build again.");
        }
    }

    // The source the build's documents are of (the feed it works from, its registry's, or its only new feed) and the
    // folder of its own they go in; null when there is none, or its folder isn't known yet. A build of several source
    // feeds in different folders asks where its shared documents go.
    private Source source(final ToolCall call,
                          final ToolCallContext context,
                          final String build,
                          final List<Map<String, Object>> docs,
                          final Map<String, String> destinations,
                          final List<String> sources,
                          final Set<String> testFeeds,
                          final SourceFolders folders) {
        if (sources.size() > 1) {
            final Optional<Source> shared = sharedFolder(call, context, build, docs, destinations, sources, folders);
            if (shared.isPresent()) {
                return shared.get();
            }
        }
        String name = sources.isEmpty()
                ? null
                : sources.getFirst();
        if (name == null) {
            name = ofType(docs, DocumentationDoc.TYPE).stream()
                    .map(doc -> String.valueOf(doc.get("name")))
                    .flatMap(named -> FeedDocNames.feedOf(named, FeedDocNames.SOURCE_TYPES).stream())
                    .findFirst()
                    .orElse(null);
        }
        if (name == null) {
            final List<String> feeds = ofType(docs, FeedDoc.TYPE).stream()
                    .filter(feed -> feed.get("working_copy_of") == null
                                    && !testFeeds.contains(String.valueOf(feed.get("uuid")))
                                    && !groupOutput(build, feed))
                    .map(feed -> String.valueOf(feed.get("name")))
                    .toList();
            name = feeds.size() == 1
                    ? feeds.getFirst()
                    : null;
        }
        if (name == null) {
            return null;
        }
        final String feed = name;
        return feedFolder(feed, docs, destinations)
                .map(folder -> new Source(feed, folders.ownFolder(folder, feed)))
                .orElse(null);
    }

    /// Where a build of several source feeds puts its shared documents: the folder they all share, as for one feed;
    /// where their folders differ, the one the user chose: a `Feed` destination (for one feed, where a new feed goes,
    /// as before), else asked in a form (the first feed's folder suggested, or one they type) and kept for the calls
    /// that follow; without forms, the question for the agent to ask. The first feed's folder is never taken without a
    /// word.
    ///
    /// @return The source and its folder; empty when the feeds' folders aren't known, to place as for one feed.
    private Optional<Source> sharedFolder(final ToolCall call,
                                          final ToolCallContext context,
                                          final String build,
                                          final List<Map<String, Object>> docs,
                                          final Map<String, String> destinations,
                                          final List<String> sources,
                                          final SourceFolders folders) {
        final Map<String, String> byFeed = new LinkedHashMap<>();
        for (final String feed : sources) {
            feedFolder(feed, docs, destinations).ifPresent(folder -> byFeed.put(feed, folders.ownFolder(folder,
                    feed)));
        }
        if (byFeed.isEmpty()) {
            return Optional.empty();
        }
        final String first = byFeed.values().iterator().next();
        final String name = byFeed.keySet().iterator().next();
        if (byFeed.values().stream().allMatch(folder -> PromotionLayout.sameFolder(folder, first))) {
            return Optional.of(new Source(name, first));
        }
        final String given = firstGiven(destinations.get(FeedDoc.TYPE), UnsavedChoices.recalled(context,
                PromotionReview.shownTarget(build), SHARED_FOLDER).get(FOLDER));
        if (given != null) {
            return Optional.of(new Source(name, SourceFolders.normalised(given)));
        }
        final List<String> where = new ArrayList<>();
        byFeed.forEach((feed, folder) -> where.add(feed + " in " + folder));
        final String intro = "Build '" + build + "' is for feeds in different folders (" + String.join("; ", where)
                             + "). Where do the documents they share go (the pipelines, XSLTs, index and "
                             + "documentation): the first feed's folder, or another folder you name?";
        // Each feed's folder shown in Stroom AI's chat above the form, its message short.
        final String asked = ShownAgain.message(call, context, consent, "The folders of build '" + build + "''s feeds:"
                                                                        + "\n\n| Feed | Folder |\n|---|---|\n"
                                                                        + folderRows(byFeed), "a short form asks the "
                                                                                              + "user where the "
                                                                                              + "shared documents go.",
                "Build '" + build + "' is for feeds in different folders (shown above). Where do the documents they "
                + "share go: the first feed's folder, or another folder you name?");
        final Optional<String> answer = consent.answer(call, context.formTitled("Shared documents folder"),
                ToolName.PROMOTE_BUILD.id(), asked,
                "Folder for the shared documents", first, new Consent.Another("Another folder", "Another folder"));
        if (answer.isEmpty()) {
            throw new ToolRefusal("Not promoted yet: " + intro + " Ask the user, then call again with destinations "
                                  + "{'Feed': '<the folder>'} (" + first + " for the first feed's). Nothing was "
                                  + "changed.");
        }
        final String chosen = SourceFolders.normalised(answer.get());
        UnsavedChoices.remember(context, PromotionReview.shownTarget(build), SHARED_FOLDER, Map.of(FOLDER, chosen));
        return Optional.of(new Source(name, chosen));
    }

    // Each feed and its folder, a Markdown table row each.
    private static String folderRows(final Map<String, String> byFeed) {
        final List<String> rows = new ArrayList<>();
        byFeed.forEach((feed, folder) -> rows.add("| " + CatalogueTables.cell(feed) + " | "
                                                  + CatalogueTables.cell(folder) + " |"));
        return String.join("\n", rows);
    }

    // A verification dashboard: wherever the index it searches goes (otherwise promotion stops for want of its
    // destination), else beside the pipelines.
    private String dashboardTarget(final Map<String, Object> doc,
                                   final List<Map<String, Object>> docs,
                                   final Map<String, String> destinations) {
        final Set<String> searched = searched(ref(doc));
        final Map<String, Object> index = docs.stream()
                .filter(d -> INDEX_TYPES.contains(String.valueOf(d.get("type")))
                             && searched.contains(String.valueOf(d.get("uuid"))))
                .findFirst()
                .orElse(null);
        String target = index == null
                ? null
                : firstGiven(destinations.get(String.valueOf(index.get("uuid"))),
                        destinations.get(String.valueOf(index.get("type"))));
        if (target == null && index == null) {
            // An index from outside the build (a new version writing to an existing index doc): the dashboard goes
            // with the build's indexing pipeline, into its version folder.
            final List<Map<String, Object>> feeding = docs.stream()
                    .filter(d -> PipelineDoc.TYPE.equals(d.get("type")) && d.get("working_copy_of") == null)
                    .filter(d -> INDEXING_STAGES.contains(NullSafe.string(roleLocations.stageOrNone(
                            String.valueOf(d.get("uuid"))))))
                    .toList();
            if (feeding.size() == 1) {
                final String feedingUuid = String.valueOf(feeding.getFirst().get("uuid"));
                target = destinations.get(feedingUuid);
            }
        }
        return target != null
                ? target
                : destinations.get(PipelineDoc.TYPE);
    }

    // The indexes a dashboard's queries search.
    private Set<String> searched(final DocRef dashboard) {
        final Set<String> found = new LinkedHashSet<>();
        try {
            final Map<String, Object> json = writes.fields(dashboard);
            if (json.get("dashboardConfig") instanceof final Map<?, ?> config
                && config.get("components") instanceof final List<?> components) {
                for (final Object item : components) {
                    if (item instanceof final Map<?, ?> component && "query".equals(component.get("type"))
                        && component.get("settings") instanceof final Map<?, ?> settings
                        && settings.get("dataSource") instanceof final Map<?, ?> dataSource) {
                        found.add(String.valueOf(dataSource.get("uuid")));
                    }
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read dashboard {}: {}", dashboard, e.getMessage()));
        }
        return found;
    }


    // Each promoted pipeline's template, and what differs from its predecessor's or its siblings' (those beside its
    // predecessor, else in the folder it moves to).
    private List<String> inheritanceSaid(final List<PromotionLayout.Step> plan,
                                         final Map<String, String> predecessors) {
        final List<String> out = new ArrayList<>();
        if (inheritanceProvider == null) {
            return out;
        }
        for (final PromotionLayout.Step step : plan) {
            if (!PromotionLayout.MOVE.equals(step.action()) || !PipelineDoc.TYPE.equals(step.doc().get("type"))) {
                continue;
            }
            final String uuid = String.valueOf(step.doc().get("uuid"));
            final String predecessor = predecessors.get(uuid);
            try {
                final DocRef target = predecessor != null || step.target() == null
                        ? null
                        : documentAccess.findFolder(step.target()).orElse(null);
                inheritanceProvider.get().facts(uuid, predecessor, target)
                        .filter(facts -> facts.template() != null || !facts.flags().isEmpty())
                        .ifPresent(facts -> out.add(facts.said()));
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("No inheritance read for {}: {}", uuid, e.getMessage()));
            }
        }
        return out;
    }

    private Map<String, String> predecessors(final String build, final List<DocRef> moving) {
        final Map<String, String> predecessors = new LinkedHashMap<>();
        for (final DocRef pipeline : moving) {
            try {
                final Object before = buildRecords.entry(build, pipeline.getUuid()).get("version_of");
                if (before != null) {
                    predecessors.put(pipeline.getUuid(), String.valueOf(before));
                }
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("No predecessor read for {}: {}", pipeline, e.getMessage()));
            }
        }
        return predecessors;
    }

    // What each promoted pipeline goes on processing, as the approval says it.
    private static List<String> processingSaid(final List<PromotionProcessing.Entry> processing) {
        final List<String> said = new ArrayList<>();
        for (final PromotionProcessing.Entry e : processing) {
            if (!e.feeds().isEmpty()) {
                said.add(e.pipeline().getName() + ": " + (e.feeds().size() == 1
                        ? "feed "
                        : "feeds ") + String.join(", ", e.feeds()) + " (" + e.streamType() + ")");
            } else {
                said.add(e.pipeline().getName() + ": " + e.streamType() + " from pipeline " + String.join(", ",
                        e.extraTerms().stream()
                                .filter(t -> "Pipeline".equals(t.getField()))
                                .map(PromoteBuildTool::termDocName)
                                .toList()));
            }
        }
        if (!said.isEmpty()) {
            said.add(PromotionProcessing.READS_EVERY_STREAM);
        }
        return said;
    }

    private static String termDocName(final ExpressionTerm term) {
        return NullSafe.nonBlankStringElse(NullSafe.get(term.getDocRef(), DocRef::getName), "?");
    }

    // Each step is a separate write to Stroom: one that fails leaves the ones before it done. Said, so the user
    // knows what is in production now and what is still in the build, not only that the promotion failed.
    private void carryOut(final String build,
                          final List<Map<String, Object>> docs,
                          final List<PromotionLayout.Step> plan,
                          final Map<String, WriteGuard.Folder> folders,
                          final List<String> creating,
                          final List<String> done) {
        // The build is done: its changes become one line of each XSLT's version history and one row of each doc's.
        String doing = "consolidating version histories";
        try {
            // What stays in the build as nothing uses it is left as it is.
            final Set<String> notUsed = new LinkedHashSet<>();
            plan.stream()
                    .filter(step -> PromotionLayout.NOT_USED.equals(step.target()))
                    .forEach(step -> notUsed.add(String.valueOf(step.doc().get("uuid"))));
            final List<String> versioned = stepWrites.consolidateVersions(docs.stream()
                    .filter(doc -> !notUsed.contains(String.valueOf(doc.get("uuid"))))
                    .toList());
            for (final String path : creating) {
                doing = "creating folder " + path;
                final int slash = path.lastIndexOf('/');
                // Production folders, so not managed: only generated, to show the server made them. One made since
                // the review (by someone else, or in Stroom's UI while the form was open) is used, not twinned.
                final WriteGuard.Folder made = guard.createFolder(folders.get(path.substring(0, slash)),
                        path.substring(slash + 1), Set.of(WriteGuard.GENERATED));
                folders.put(path, made);
                done.add(made.created()
                        ? "created folder " + path
                        : "used the existing folder " + path);
            }
            done.addAll(versioned);
            final Set<String> buildFeeds = new LinkedHashSet<>();
            // Not a group's output feed of its own: promoted with the build, its pipeline goes on writing there.
            ofType(docs, FeedDoc.TYPE).stream()
                    .filter(feed -> !groupOutput(build, feed))
                    .forEach(feed -> buildFeeds.add(String.valueOf(feed.get("uuid"))));
            final Map<String, String> testIndexes = testIndexes(build);
            for (final PromotionLayout.Step step : plan) {
                final String name = String.valueOf(step.doc().get("name"));
                doing = "restoring production settings on '" + name + "'";
                if (PromotionLayout.MOVE.equals(step.action()) && PipelineDoc.TYPE.equals(step.doc().get("type"))) {
                    final String uuid = String.valueOf(step.doc().get("uuid"));
                    if (outputFeeds.restoreOutputFeed(uuid, buildFeeds)) {
                        // Its Events went to the build's test feed (an existing feed's streams, processed in the
                        // build): in production they go into the input's feed.
                        done.add("'" + name + "' writes its Events into its input's feed again (the build's test "
                                 + "feed was for the build only)");
                    }
                    final Optional<String> restored = testIndexesProvider == null
                            ? Optional.empty()
                            : testIndexesProvider.get().restoredIndex(uuid, testIndexes);
                    // It indexed into the build's test index: in production it indexes into the index that stood in
                    // for, a new version's own Index doc or a production index.
                    restored.ifPresent(index -> done.add(LuceneIndexVersions.newVersions(plan).containsKey(index)
                            ? "'" + name + "' indexes into its new production Index doc (the build's test index was "
                              + "for the build only)"
                            : "'" + name + "' indexes into its production index again (the build's test index was "
                              + "for the build only)"));
                }
            }
            final List<String> order = List.of(PromotionLayout.WRITE_BACK, PromotionLayout.MOVE,
                    PromotionLayout.DISCARD, PromotionLayout.KEEP);
            final List<PromotionLayout.Step> ordered = plan.stream()
                    .sorted(Comparator.comparingInt(step -> order.indexOf(step.action())))
                    .toList();
            // A working copy of the feed's source notes writes back only the build's group's catalogue.
            final String group = BuildCatalogueGroup.of(guard, documentAccess, build).orElse(null);
            for (final PromotionLayout.Step step : ordered) {
                doing = step.action() + " " + step.doc().get("type") + " '" + step.doc().get("name") + "'";
                done.add(stepWrites.carryOut(step, folders, group));
            }
        } catch (final RuntimeException e) {
            final String reason = e instanceof ToolRefusal
                    ? e.getMessage()
                    : e.getClass().getSimpleName() + ": " + e.getMessage();
            throw new ToolRefusal("The promotion stopped while " + doing + ": " + reason + ". Done before it: "
                                  + (done.isEmpty()
                    ? "nothing"
                    : String.join("; ", done)) + ". What wasn't promoted is still in the build '" + build + "': "
                                  + "show the user both, fix the cause, then call promote_build again for the "
                                  + "rest.");
        }
    }

    // The link that opens a folder already there, by its path from System; null for one not made yet.
    private String existingFolderLink(final ToolCallContext context, final String path) {
        try {
            final WriteGuard.ResolvedFolder resolved = guard.resolveFolder(path);
            return resolved.missing().isEmpty()
                    ? context.links().documentTarget(resolved.folder().docRef())
                    : null;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No link for folder {}: {}", path, e.getMessage()));
            return null;
        }
    }

    // The link that opens a folder of the layout, by its path from System; null for one not known.
    private static String folderLink(final ToolCallContext context,
                                     final Map<String, WriteGuard.Folder> folders,
                                     final String path) {
        final WriteGuard.Folder folder = folders.get(path);
        return folder == null || folder.uuid() == null
                ? null
                : context.links().documentTarget(new DocRef(ExplorerConstants.FOLDER_TYPE, folder.uuid()));
    }

    // The layout the user approved, as promoted, then what to do next.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private Map<String, Object> promoted(final ToolCallContext context,
                                         final String build,
                                         final List<PromotionLayout.Step> plan,
                                         final String layoutSaid,
                                         final List<String> done,
                                         final List<String> warnings,
                                         final List<Map<String, Object>> filters,
                                         final List<Map<String, Object>> followOnFilters,
                                         final Map<String, List<String>> keeps,
                                         final List<Map<String, Object>> drops,
                                         final List<PromotionLinks.Artefact> artefacts,
                                         final Set<String> moved) {
        final List<String> updated = new ArrayList<>();
        final Map<String, String> kinds = new LinkedHashMap<>();
        final List<DocRef> dashboards = new ArrayList<>();
        for (final PromotionLayout.Step step : plan) {
            final String type = String.valueOf(step.doc().get("type"));
            final String kind = PromotionLinks.kindOf(type, PromotionLayout.roleOf(step));
            if (PromotionLayout.WRITE_BACK.equals(step.action())) {
                updated.add("- [" + kind + " " + step.doc().get("name") + "](" + context.links().documentTarget(
                        new DocRef(type, step.target())) + ")");
            } else if (PromotionLayout.MOVE.equals(step.action())) {
                if (PipelineDoc.TYPE.equals(type)) {
                    kinds.put(String.valueOf(step.doc().get("name")), kind);
                } else if (PromotionWrites.isVerificationDashboard(step.doc())) {
                    dashboards.add(ref(step.doc()));
                }
            }
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        // Content the user is to see as it is (the layout as promoted, what the tidy-up did), with no id to send back:
        // Stroom AI's chat gives its model such a result whole up to a higher limit than other results (otherwise a
        // result of 9,856 characters is stubbed without its layout or tidied_up, and read from the saved result).
        // The layout as promoted and what to do next: shown to the user as they are (in Stroom AI's chat, by the chat
        // itself), so no agent guesses a filter's state in its own words. Its status says the promotion is done:
        // needs_showing was read as an approval still open.
        result.put("status", PROMOTED);
        result.put("build", build);
        final List<String> later = new ArrayList<>(laterSteps(followOnFilters, keeps));
        if (luceneVersionsProvider != null) {
            // A new version's Index doc beside the old: the cut-over to it is the user's, said as steps.
            later.addAll(luceneVersionsProvider.get().cutOver(context.links(), plan));
        }
        result.put("table", promotedShown(build, layoutSaid, updated, PromotionLinks.whatToDoNext(context.links(),
                filters, followOnFilters, artefacts, moved, kinds, dashboards, later, drops)));
        result.put("promoted", done);
        result.put("hint", (context.session().isChat()
                ? "The promotion is done. Its table is shown to the user in the chat already: don't repeat or restyle "
                  + "it."
                : "The promotion is done. Show the user the table exactly as it is.") + " " + closing(build,
                !filters.isEmpty() || !followOnFilters.isEmpty()));
        if (!warnings.isEmpty()) {
            result.put("promoted_with_warnings", warnings);
        }
        if (context.session().isChat()) {
            // Once per build, at its end: the choices made building it, and in earlier chats, written down so the next
            // build follows them. Only in the chat, whose sessions are the evidence.
            result.put("standing_instructions", "Once the user has what they need about the promotion, call "
                                                + "instruction_evidence: if it finds repeated choices, offer once "
                                                + "to propose them as standing instructions for the feed's folder "
                                                + "(propose_instructions, which they review and apply). Don't "
                                                + "offer if it finds none, or if the folder's AGENTS doc says them "
                                                + "already.");
        }
        // The card: the steps before enabling a new filter first (an index's drop), then the other requests (a test
        // index left). No button enables, disables or ends a filter: managing the transition is the user's, in
        // Stroom, in the order the table's list says (a request only to copy can't be waited on).
        final List<Map<String, Object>> first = new ArrayList<>();
        for (final Map<String, Object> filter : Stream.concat(filters.stream(), followOnFilters.stream()).toList()) {
            filter.remove(PromotionSwitchOver.OLD_SELECTIONS);
            final Object actions = filter.remove(UserActionEntries.USER_ACTIONS);
            if (actions instanceof final List<?> list) {
                list.stream()
                        .filter(Map.class::isInstance)
                        .map(action -> JsonValues.mapOrEmpty(action))
                        .forEach(first::add);
            }
        }
        first.addAll(drops);
        final List<Map<String, Object>> buttons = PromotionLinks.card(first);
        if (!buttons.isEmpty()) {
            result.put(UserActionEntries.USER_ACTIONS, buttons);
        }
        if (!followOnFilters.isEmpty()) {
            result.put("follow_on_filters", followOnFilters);
        }
        if (!filters.isEmpty()) {
            result.put("processing_filters", filters);
        }
        return result;
    }

    /// What the agent closes the promotion with, word for word: the build is finished, and the table's "What to do
    /// next" is the one list of what to do, so the agent lists no steps, filters, requests or open items of its own
    /// (retold, they were reordered).
    ///
    /// @param build      The build.
    /// @param newFilters Whether the promotion made processing filters, all created turned off.
    /// @return The closing instruction, with the sentence to say.
    static String closing(final String build, final boolean newFilters) {
        final String said = newFilters
                ? "The build is finished: build '" + build + "' is promoted. Its processing filters are turned off "
                  + "until you enable them, in the order the steps above give."
                : "The build is finished: build '" + build + "' is promoted. The steps above say what to do next.";
        return "Then close with exactly this, and nothing more about the promotion: \"" + said + "\" The steps, the "
               + "filters (processing_filters), the cluster admin's requests (user_actions) and whatever is still to "
               + "do are in the table's What to do next: don't list them again, in any order, nor add open items of "
               + "your own.";
    }

    // The promotion as the user sees it once done: where the build's documents went, as a tree in a code block with
    // each folder linked under it, what the tidy-up did, each document updated in place linked, then what to do next.
    private static String promotedShown(final String build,
                                        final String layoutSaid,
                                        final List<String> updated,
                                        final String next) {
        final List<String> lines = new ArrayList<>(List.of("### Promoted: build '" + build + "'", "",
                "#### Where the build's documents went", "", layoutSaid.strip()));
        if (!updated.isEmpty()) {
            lines.addAll(List.of("", "#### Updated in place", ""));
            lines.addAll(updated);
        }
        lines.addAll(List.of("", next));
        return String.join("\n", lines);
    }

    /// The key artefacts a promotion links in the chat, in order: each promoted pipeline given a new filter (disabled,
    /// on its Processors tab), with its earlier version's pipeline beside it; the pipelines of other old filters
    /// selecting the same feeds; the pipelines given follow-on filters; each promoted index doc (Elastic Index or
    /// Lucene), with its earlier version beside it; and the promoted documentation.
    ///
    /// @param plan            The promotion's layout.
    /// @param processing      What promotion planned for the build's pipelines.
    /// @param filters         What it made for them, in the plan's order.
    /// @param followOns       The follow-on pipelines.
    /// @param followOnFilters What it made for them, in their order.
    /// @param predecessors    Each new version's predecessor's UUID, by the new version's UUID.
    /// @param overlaps        The old filters selecting each new filter's feeds, in the plan's order.
    /// @return The artefacts, each once.
    static List<PromotionLinks.Artefact> artefacts(final List<PromotionLayout.Step> plan,
                                                   final List<PromotionProcessing.Entry> processing,
                                                   final List<Map<String, Object>> filters,
                                                   final List<PromotionProcessing.FollowOn> followOns,
                                                   final List<Map<String, Object>> followOnFilters,
                                                   final Map<String, String> predecessors,
                                                   final List<List<PromotionSwitchOver.OldSelection>> overlaps) {
        final Map<String, PromotionLinks.Artefact> out = new LinkedHashMap<>();
        for (int i = 0; i < processing.size(); i++) {
            final DocRef pipeline = processing.get(i).pipeline();
            final Object filterId = i < filters.size()
                    ? filters.get(i).get("filter_id")
                    : null;
            out.putIfAbsent(pipeline.getUuid(), new PromotionLinks.Artefact(withType(pipeline, PipelineDoc.TYPE),
                    filterId == null
                            ? "promoted"
                            : "its new processor filter " + filterId + ", disabled, is on its Processors tab"));
            final String before = predecessors.get(pipeline.getUuid());
            if (before != null) {
                out.putIfAbsent(before, new PromotionLinks.Artefact(new DocRef(PipelineDoc.TYPE, before),
                        "the earlier version: its processor filters are on its Processors tab"));
            }
            if (i < overlaps.size()) {
                for (final PromotionSwitchOver.OldSelection old : overlaps.get(i)) {
                    out.putIfAbsent(old.pipeline().getUuid(), new PromotionLinks.Artefact(
                            withType(old.pipeline(), PipelineDoc.TYPE), "its filter " + old.filterId()
                                                                         + " selects the same feeds"));
                }
            }
        }
        for (int i = 0; i < followOns.size(); i++) {
            final PromotionProcessing.FollowOn followOn = followOns.get(i);
            final Object filterId = i < followOnFilters.size()
                    ? followOnFilters.get(i).get("filter_id")
                    : null;
            out.putIfAbsent(followOn.pipeline().getUuid(), new PromotionLinks.Artefact(
                    withType(followOn.pipeline(), PipelineDoc.TYPE), "its new processor filter " + filterId
                                                                     + ", disabled, reads the Events of '"
                                                                     + followOn.version().getName() + "', its "
                                                                     + "filter " + followOn.reading().getId()
                                                                     + " those of '"
                                                                     + followOn.predecessor().getName() + "'"));
        }
        for (final PromotionLayout.Step step : plan) {
            final Object type = step.doc().get("type");
            if (!(ElasticIndexDoc.TYPE.equals(type) || LuceneIndexDoc.TYPE.equals(type))
                || !promotes(step)) {
                continue;
            }
            final DocRef index = promotedRef(step);
            out.putIfAbsent(index.getUuid(), new PromotionLinks.Artefact(index, "the promoted index"));
            if (step.doc().get("version_of") != null) {
                final String before = String.valueOf(step.doc().get("version_of"));
                out.putIfAbsent(before, new PromotionLinks.Artefact(new DocRef(String.valueOf(type), before),
                        "the earlier version's index"));
            }
        }
        for (final PromotionLayout.Step step : plan) {
            if (DocumentationDoc.TYPE.equals(step.doc().get("type")) && promotes(step)) {
                final DocRef documentation = promotedRef(step);
                out.putIfAbsent(documentation.getUuid(), new PromotionLinks.Artefact(documentation,
                        "the promoted documentation"));
            }
        }
        return List.copyOf(out.values());
    }

    // An artefact with its document's name, where only its UUID was known (an earlier version's); as it was where
    // the document can't be found.
    private PromotionLinks.Artefact named(final PromotionLinks.Artefact artefact) {
        if (NullSafe.isNonBlankString(artefact.doc().getName())) {
            return artefact;
        }
        try {
            return documentAccess.findDocRef(artefact.doc().getUuid())
                    .map(found -> new PromotionLinks.Artefact(new DocRef(artefact.doc().getType(),
                            artefact.doc().getUuid(), found.getName()), artefact.why()))
                    .orElse(artefact);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No name read for {}: {}", artefact.doc(), e.getMessage()));
            return artefact;
        }
    }

    // A step that moves its document out of the build, or writes it back over its original.
    private static boolean promotes(final PromotionLayout.Step step) {
        return PromotionLayout.MOVE.equals(step.action()) || PromotionLayout.WRITE_BACK.equals(step.action());
    }

    // The document a step leaves in production: the document moved, or the original written back over.
    private static DocRef promotedRef(final PromotionLayout.Step step) {
        final String uuid = PromotionLayout.WRITE_BACK.equals(step.action()) && step.target() != null
                ? step.target()
                : String.valueOf(step.doc().get("uuid"));
        return new DocRef(String.valueOf(step.doc().get("type")), uuid, NullSafe.get(step.doc().get("name"),
                String::valueOf));
    }

    // A reference with its type, where it has none.
    private static DocRef withType(final DocRef ref, final String type) {
        return NullSafe.isNonBlankString(ref.getType())
                ? ref
                : new DocRef(type, ref.getUuid(), ref.getName());
    }

    private static Map<String, String> destinations(final ToolCall call) {
        return objectArg(call, DESTINATIONS_ARG, "{type or document uuid: folder}");
    }

    // An argument that is an object of strings (or its JSON text), as given; empty when it isn't given.
    private static Map<String, String> objectArg(final ToolCall call, final String name, final String shape) {
        Object value = argsMap(call).get(name);
        if (value instanceof final String text && !text.isBlank()) {
            try {
                value = ToolJson.loads(text.strip());
            } catch (final RuntimeException e) {
                throw new ToolRefusal(name + " is an object, " + shape);
            }
        }
        final Map<String, String> out = new LinkedHashMap<>();
        if (value instanceof final Map<?, ?> map) {
            map.forEach((key, given) -> {
                if (given != null) {
                    out.put(String.valueOf(key), String.valueOf(given));
                }
            });
        } else if (value != null && !(value instanceof String)) {
            throw new ToolRefusal(name + " is an object, " + shape);
        }
        return out;
    }

    private static List<String> moveTargets(final List<PromotionLayout.Step> plan) {
        return plan.stream()
                .filter(p -> PromotionLayout.MOVE.equals(p.action()) && p.target() != null)
                .map(PromotionLayout.Step::target)
                .toList();
    }

    /// The build's documents of a type.
    ///
    /// @param docs The build's documents.
    /// @param type The type.
    /// @return Those of the type.
    static List<Map<String, Object>> ofType(final List<Map<String, Object>> docs, final String type) {
        return docs.stream().filter(doc -> type.equals(doc.get("type"))).toList();
    }

    private static String firstGiven(final String... values) {
        for (final String value : values) {
            if (NullSafe.isNonEmptyString(value)) {
                return value;
            }
        }
        return null;
    }

    /// A document as the build lists it, as a doc ref.
    ///
    /// @param doc The document.
    /// @return Its doc ref.
    static DocRef ref(final Map<String, Object> doc) {
        return new DocRef(String.valueOf(doc.get("type")), String.valueOf(doc.get("uuid")),
                Objects.toString(doc.get("name"), null));
    }


    // --------------------------------------------------------------------------------


    /// Where a document goes.
    ///
    /// @param target           Its folder, or null if none is known.
    /// @param besideProduction True if beside a production document, where no role subfolder is kept.
    private record Placing(String target, boolean besideProduction) {

    }


    /// The source a build's documents are of.
    ///
    /// @param name The source feed's name.
    /// @param own  The folder of the source's own its documents go in, normalised.
    record Source(String name, String own) {

    }

    /// What decides where a build's documents go, beside the destinations.
    ///
    /// @param testFeeds The build's test feeds, by UUID: never promoted.
    /// @param source    The source, or null.
    /// @param folders   Tells a folder of the source's own from a parent of sources.
    /// @param group     An aggregated feed's build's source type group, or null.
    /// @param sources   The feeds the build works from.
    /// @param unused    The build's documents nothing it promotes uses, by UUID: left in the build.
    /// @param skipped   The build's documents a stage the user skipped made, by UUID: left in the build.
    record Placed(Set<String> testFeeds, Source source, SourceFolders folders, GroupPlace group,
                          List<String> sources, Set<String> unused, Set<String> skipped) {

    }

    /// What the stages the user skipped (build_status skip_stage) made: left in the build's workspace.
    ///
    /// @param docs      Their UUIDs.
    /// @param pipelines Their pipelines.
    /// @param said      What the review and the result say of them, a line per stage.
    record Skipped(Set<String> docs, List<DocRef> pipelines, List<String> said) {

        /// No stage skipped.
        static final Skipped NONE = new Skipped(Set.of(), List.of(), List.of());
    }

    /// An aggregated feed's build's source type group, whose documents go in a folder of its own in the feed's.
    ///
    /// @param name The group's name: its folder's.
    /// @param docs The documents of its own placed beside the feed (its XSLT, its output feed), by UUID.
    record GroupPlace(String name, Set<String> docs) {

    }

    /// A build describing an existing pipeline in place: it may build other things on it (an index, a forwarder), and
    /// promotion moves only those. The described pipeline and its translation XSLT are never promoted, nor the source
    /// notes it keeps beside the pipeline (written back as the catalogue was confirmed), and with nothing new there is
    /// nothing to promote.
    ///
    /// @param pipeline The described pipeline (`name`, `uuid`).
    /// @param xslt     Its translation XSLT (`type`, `uuid`, `name`); empty where not recorded.
    /// @param notes    The UUID of the source notes beside it, or null.
    record InPlace(Map<String, Object> pipeline, Map<String, Object> xslt, String notes) {

        // The types that alone are nothing new: its test feeds, its survey and notes.
        private static final Set<String> NOT_NEW_TYPES = Set.of(FeedDoc.TYPE, DocumentationDoc.TYPE);

        /// @param startFrom A build's start, or null.
        /// @return It, where the build describes a pipeline in place; null otherwise.
        static InPlace of(final Map<String, Object> startFrom) {
            if (!InPlaceInduction.inPlace(startFrom)) {
                return null;
            }
            final Map<String, Object> described = JsonValues.mapOrEmpty(startFrom.get(InPlaceInduction.IN_PLACE));
            final String notes = JsonValues.text(JsonValues.mapOrEmpty(described.get("notes")).get("uuid"));
            return new InPlace(JsonValues.mapOrEmpty(startFrom.get("pipeline")),
                    JsonValues.mapOrEmpty(described.get(InPlaceInduction.XSLT)), notes.isEmpty()
                            ? null
                            : notes);
        }

        /// @param docs The build's documents.
        /// @return Them without the described pipeline and XSLT, or any copy of either.
        List<Map<String, Object>> withoutDescribed(final List<Map<String, Object>> docs) {
            final Set<String> described = described();
            return docs.stream()
                    .filter(doc -> !described.contains(String.valueOf(doc.get("uuid")))
                                   && !described.contains(String.valueOf(doc.get("working_copy_of"))))
                    .toList();
        }

        /// @param docs The build's documents, without the described ones.
        /// @return True if any could be new: of a type other than a feed or a Documentation doc.
        boolean anyNew(final List<Map<String, Object>> docs) {
            return docs.stream().anyMatch(doc -> !NOT_NEW_TYPES.contains(String.valueOf(doc.get("type"))));
        }

        /// @param plan The promotion's plan.
        /// @return True if it moves or writes back anything but a feed and the notes beside the pipeline.
        boolean anyPromoted(final List<PromotionLayout.Step> plan) {
            return plan.stream()
                    .filter(step -> PromotionLayout.MOVE.equals(step.action())
                                    || PromotionLayout.WRITE_BACK.equals(step.action()))
                    .map(PromotionLayout.Step::doc)
                    .anyMatch(doc -> !FeedDoc.TYPE.equals(doc.get("type"))
                                     && (notes == null || (!notes.equals(String.valueOf(doc.get("uuid")))
                                                           && !notes.equals(String.valueOf(
                                                                   doc.get("working_copy_of"))))));
        }

        /// @return The described pipeline and XSLT, each "documented where they are, not moved".
        List<String> said() {
            final List<String> out = new ArrayList<>();
            out.add("Pipeline '" + name(pipeline) + "': described in place, not promoted");
            if (!xslt.isEmpty()) {
                out.add("XSLT '" + name(xslt) + "': described in place, not promoted");
            }
            return out;
        }

        /// @param build The build.
        /// @return The refusal: nothing new to promote.
        ToolRefusal nothingToPromote(final String build) {
            // Otherwise promotion lays out the notes' working copy and the survey, and the agent puts it to the user.
            return new ToolRefusal("Nothing to promote: build '" + build + "' describes '" + name(pipeline)
                                   + "' in place, with no new version, and has made nothing new (an index or a "
                                   + "forwarder on it would be promoted). Its mapping and the link to its source "
                                   + "notes are written in its translation XSLT's description, and its catalogue in "
                                   + "the source notes beside the pipeline, as catalogue_event_types confirmed them "
                                   + "(its in_place said what was written, and who may write what wasn't). The "
                                   + "build is done: say so to the user.");
        }

        private Set<String> described() {
            final Set<String> out = new LinkedHashSet<>();
            final String pipelineUuid = JsonValues.text(pipeline.get("uuid"));
            final String xsltUuid = JsonValues.text(xslt.get("uuid"));
            if (!pipelineUuid.isEmpty()) {
                out.add(pipelineUuid);
            }
            if (!xsltUuid.isEmpty()) {
                out.add(xsltUuid);
            }
            return out;
        }

        private static String name(final Map<String, Object> ref) {
            return NullSafe.nonBlankStringElse(ToolText.str(ref.get("name")), ToolText.str(ref.get("uuid")));
        }
    }
}
