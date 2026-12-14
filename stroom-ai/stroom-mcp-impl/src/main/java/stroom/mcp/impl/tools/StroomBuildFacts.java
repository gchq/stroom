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
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.feed.shared.FeedDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// What the plan reads about a build, from Stroom, as the user.
class StroomBuildFacts implements BuildFacts {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StroomBuildFacts.class);
    // A field processing reported as read by no rule (XsltGenerator.UNREAD_FIELD): its name.
    private static final Pattern UNMAPPED_FIELD = Pattern.compile(Pattern.quote(XsltGenerator.UNREAD_FIELD)
                                                                  + "(\\S+) \\(");
    // The most Error streams of a raw stream, and characters of each, read for those lines.
    private static final int ERROR_STREAMS = 20;
    /// The most Events streams of a build's pipeline read as made before its code last changed, past the newest.
    static final int OLD_EVENTS = 1_000;
    private static final int ERROR_TEXT = 4 * 1024 * 1024;

    /// What a survey doc's name ends with: `<feed> - Survey`. Match names with [#isSurvey], never by this suffix
    /// alone: a reference document's free-text title may end so.
    static final String SURVEY = " - Survey";
    /// A translating pipeline's key ([#translating]) for every feed its processor filters read, beyond those asked
    /// about.
    static final String ALL_FEEDS = "reads_feeds";
    /// The survey state's key for the streams it read whole (or the user stopped at): see [#combine].
    static final String READ_WHOLE = "read_whole";
    /// The combined survey's key for the build's survey sample ([SurveyDoc#SAMPLE], with its `feed`), where one
    /// feed's survey has one: processing defaults to it.
    static final String SURVEY_SAMPLE = "survey_sample";
    /// The combined survey's `source_types` key for its scope's share of the records read ([SourceTypeScope#share]).
    static final String SCOPE_SHARE = "scope_share";
    /// The most characters of an example a survey doc keeps: one this long was cut short.
    static final int MAX_EXAMPLE_CHARS = 4000;
    /// How much of a stream's head is read to profile it.
    static final int HEAD_CHARS = 20_000;
    private static final Pattern SURVEY_STATE = Pattern.compile("```json survey-state\\n(.*?)\\n```",
            Pattern.DOTALL);
    private static final List<String> RAW_TYPES = List.of(StreamTypeNames.RAW_EVENTS,
            StreamTypeNames.RAW_REFERENCE);
    // Event-logging paths whose index fields make the verification dashboard's columns, in this order (seen in VS
    // Code: the user had to ask for the user column).
    private static final List<String> COLUMN_PATHS = List.of("EventTime/TimeCreated", "EventSource/User/Id",
            "EventSource/Device/HostName", "IPAddress", "TypeId", "Action", "Outcome/Success");

    private static final String TRANSLATION = "translation";

    private Provider<SourceTypeRegistries> registriesProvider;
    private Provider<FeedIndexDecisions> feedIndexesProvider;
    private Provider<ExistingTranslations> existingProvider;
    // What each of a build's outputs was made from; none in tests that make the facts themselves.
    private Provider<InputDigests> inputsProvider;
    // Says which Lucene index a pipeline writes to; none in tests that make this themselves.
    private Provider<IndexingRuns> indexingRunsProvider;
    private final WriteGuard guard;
    private final BuildRecords buildRecords;
    private final DocumentAccess documentAccess;
    private final StreamReader streamReader;
    private final PipelineShapes pipelineShapes;
    private final IndexTemplateAgreements agreements;
    private final BuildChecks buildChecks;
    private final KeptMappings keptMappings;
    private final ProcessorFilterAccess processorFilterAccess;
    private final ProcessorFilters processorFilters;
    private final PipelineFeeds pipelineFeeds;
    private final ProcessingStatusTool processingStatus;
    private final SampleProfiling sampleProfiler;
    // Tells Events made before their pipeline's code last changed: its own documents and the pipeline until
    // injection gives the one that follows imports too.
    private EventsFreshness freshness;
    // What a stream costs to read, and the catalogue's reading budget, for the survey's streams the plan names; none
    // in tests that make the facts themselves (no budget).
    private Provider<SampleStreamTexts> sampleStreamTexts;

    @Inject
    StroomBuildFacts(final WriteGuard guard,
                     final BuildRecords buildRecords,
                     final DocumentAccess documentAccess,
                     final StreamReader streamReader,
                     final PipelineShapes pipelineShapes,
                     final IndexTemplateAgreements agreements,
                     final BuildChecks buildChecks,
                     final KeptMappings keptMappings,
                     final ProcessorFilterAccess processorFilterAccess,
                     final ProcessorFilters processorFilters,
                     final PipelineFeeds pipelineFeeds,
                     final ProcessingStatusTool processingStatus,
                     final SampleProfiling sampleProfiler) {
        this.guard = guard;
        this.buildRecords = buildRecords;
        this.documentAccess = documentAccess;
        this.streamReader = streamReader;
        this.pipelineShapes = pipelineShapes;
        this.agreements = agreements;
        this.buildChecks = buildChecks;
        this.keptMappings = keptMappings;
        this.processorFilterAccess = processorFilterAccess;
        this.processorFilters = processorFilters;
        this.pipelineFeeds = pipelineFeeds;
        this.processingStatus = processingStatus;
        this.sampleProfiler = sampleProfiler;
        this.freshness = EventsFreshness.ofOwnDocuments(pipelineShapes, documentAccess);
    }

    /// How Events made before their pipeline's code last changed are told (set by injection; tests that make the
    /// facts themselves read the pipeline's own documents only).
    ///
    /// @param freshness Tells old Events from current ones.
    @Inject
    void setFreshness(final EventsFreshness freshness) {
        this.freshness = freshness;
    }

    /// Where the feeds' source type registries are found (set by injection; none in tests that make the facts
    /// themselves, where no registry is beside any feed).
    ///
    /// @param registries The feeds' registries.
    @Inject
    void setRegistries(final Provider<SourceTypeRegistries> registries) {
        this.registriesProvider = registries;
    }

    /// Where an aggregated feed's source type groups' indexes are found (set by injection; none in tests that make
    /// the facts themselves, where no build joins a group's index).
    ///
    /// @param feedIndexes The feeds' index decisions.
    @Inject
    void setFeedIndexes(final Provider<FeedIndexDecisions> feedIndexes) {
        this.feedIndexesProvider = feedIndexes;
    }

    /// Where the pipelines already translating a build's feed or source type group are found (set by injection;
    /// none in tests that make the facts themselves, where there are none).
    ///
    /// @param existing The existing translations.
    @Inject
    void setExistingTranslations(final Provider<ExistingTranslations> existing) {
        this.existingProvider = existing;
    }

    /// What a stream costs to read, and the catalogue's reading budget, by which the survey's streams the plan names
    /// are picked (set by injection; none in tests that make the facts themselves, where they are picked without a
    /// budget).
    ///
    /// @param sampleStreamTexts What a stream costs to read, and the budget ([SampleStreamTexts#costs()]).
    @Inject
    void setSampleStreamTexts(final Provider<SampleStreamTexts> sampleStreamTexts) {
        this.sampleStreamTexts = sampleStreamTexts;
    }

    /// What each of a build's outputs was made from (set by injection; none in tests that make the facts
    /// themselves, where nothing is out of date).
    ///
    /// @param inputs The inputs' digests.
    @Inject
    void setInputDigests(final Provider<InputDigests> inputs) {
        this.inputsProvider = inputs;
    }

    @Override
    public Optional<String> catalogueStale(final String build) {
        return inputsProvider == null
                ? Optional.empty()
                : inputsProvider.get().catalogueReopened(build)
                        .map(changed -> "The catalogue was confirmed before " + changed.said() + ": "
                                        + CatalogueEventTypesTool.NAME + " build=" + build + " confirm=true "
                                        + "re-checks it over the survey as it is now, and only the kinds nothing "
                                        + "recognises go back to the user (the catch-all's form); propose event types "
                                        + "for those that are events of their own first");
    }

    @Override
    public Optional<String> translationStale(final String build, final List<String> xsltUuids) {
        if (inputsProvider == null) {
            return Optional.empty();
        }
        for (final String uuid : xsltUuids) {
            final Optional<InputDigests.Changed> changed = inputsProvider.get().changed(build,
                    InputDigests.translation(uuid), null);
            if (changed.isPresent()) {
                return Optional.of("The translation XSLT " + uuid + " was saved before " + changed.get().said()
                                   + ": draft_translation_mapping build=" + build + " follows the catalogue now; "
                                   + "save the redraft whole: build_translation_xslt uuid=" + uuid
                                   + " mapping=<the draft>");
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<Map<String, Object>> existingTranslation(final String build, final List<String> sources) {
        return existingProvider == null
                ? Optional.empty()
                : existingProvider.get().find(build, sources, this::translating);
    }

    @Override
    public Map<String, Object> indexingChoices(final String build) {
        try {
            return buildRecords.indexingChoices(build);
        } catch (final RuntimeException e) {
            // Advice: an unreadable record leaves the index step as if nothing were chosen yet.
            LOGGER.debug("Unable to read the indexing choices of build {}", build, e);
            return Map.of();
        }
    }

    @Override
    public Optional<Map<String, Object>> indexPlanState(final String build) {
        try {
            final Optional<String> index = buildRecords.indexPlannedLast(build);
            if (index.isEmpty()) {
                return Optional.empty();
            }
            final Optional<FieldPlan> plan = buildRecords.indexPlan(build, index.get()).map(FieldPlan::fromJson)
                    .filter(found -> found.discovery() == null);
            return plan.map(found -> {
                final Map<String, Object> state = new LinkedHashMap<>();
                state.put("index_name", found.indexName());
                state.put("backend", found.backend());
                state.put("time_field", found.timeField());
                state.put("confirmed", buildRecords.indexPlanConfirmed(build, found.indexName())
                        .filter(IndexPlans.planDigest(found)::equals).isPresent());
                return state;
            });
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read the index plan of build {}", build, e);
            return Optional.empty();
        }
    }

    @Override
    public Optional<Map<String, Object>> joinedGroupIndexing(final String build) {
        if (feedIndexesProvider == null) {
            return Optional.empty();
        }
        try {
            return buildRecords.indexPlannedLast(build)
                    .flatMap(index -> feedIndexesProvider.get().groupIndexing(build, index))
                    .map(made -> {
                        final Map<String, Object> joined = new LinkedHashMap<>();
                        joined.put("index_name", made.index());
                        if (made.pipeline() != null) {
                            joined.put("uuid", made.pipeline().getUuid());
                            joined.put("name", made.pipeline().getName());
                            joined.put("new_name", made.nextName());
                        }
                        return joined;
                    });
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read the group index build {} joins", build, e);
            return Optional.empty();
        }
    }

    @Override
    public Optional<Map<String, Object>> startFrom(final String build) {
        try {
            return buildRecords.startFrom(build);
        } catch (final RuntimeException e) {
            // Advice: an unreadable record leaves the plan as if the user weren't asked yet.
            LOGGER.debug("Unable to read how build {} starts", build, e);
            return Optional.empty();
        }
    }

    @Override
    public Optional<Map<String, Object>> readBackFailed(final String build) {
        try {
            return buildRecords.readBackFailed(build);
        } catch (final RuntimeException e) {
            // Advice: an unreadable record leaves the gate as it was.
            LOGGER.debug("Unable to read build {}'s read-back", build, e);
            return Optional.empty();
        }
    }

    @Override
    public Map<String, String> unreadableSurveys(final String build) {
        return buildRecords.unreadableSurveys(build);
    }

    @Override
    public Set<String> keptAtPromotion(final String build) {
        final List<WriteGuard.BuildDoc> contents = guard.folderContents(build);
        if (contents.isEmpty()) {
            return Set.of();
        }
        final Map<String, Object> entries = BuildRecords.docs(buildRecords.load(build));
        final Set<String> kept = new HashSet<>();
        for (final WriteGuard.BuildDoc doc : contents) {
            if (BuildRecords.keptUnchanged(documentAccess, doc, entries.get(doc.uuid()))) {
                kept.add(doc.uuid());
            }
        }
        return kept;
    }

    @Override
    public List<Map<String, Object>> buildDocs(final String build) {
        final List<WriteGuard.BuildDoc> contents = guard.folderContents(build);
        final Map<String, Object> kept = contents.isEmpty()
                ? Map.of()
                : BuildRecords.docs(buildRecords.load(build));
        final List<Map<String, Object>> docs = new ArrayList<>();
        for (final WriteGuard.BuildDoc doc : contents) {
            final Map<?, ?> entry = kept.get(doc.uuid()) instanceof final Map<?, ?> found
                    ? found
                    : Map.of();
            final Map<String, Object> listed = new LinkedHashMap<>();
            listed.put("type", doc.type());
            listed.put("uuid", doc.uuid());
            listed.put("name", doc.name());
            listed.put("path", doc.path());
            listed.put("working_copy_of", entry.get("copy_of"));
            listed.put("version_of", entry.get("version_of"));
            listed.put("role", doc.role());
            docs.add(listed);
        }
        // A stable order: approvals are bound to the exact plan built from this list.
        docs.sort(Comparator.comparing((Map<String, Object> doc) -> String.valueOf(doc.get("type")))
                .thenComparing(doc -> String.valueOf(doc.get("name")))
                .thenComparing(doc -> String.valueOf(doc.get("uuid"))));
        return docs;
    }

    @Override
    public Map<String, List<Map<String, Object>>> sampleStreams(final String build,
                                                               final List<Map<String, Object>> docs) {
        final Map<String, List<Map<String, Object>>> found = new LinkedHashMap<>();
        for (final Map<String, Object> feed : docs) {
            if (!FeedDoc.TYPE.equals(feed.get("type"))) {
                continue;
            }
            for (final String type : RAW_TYPES) {
                for (final Meta meta : ownStreams(String.valueOf(feed.get("name")), type, 20)) {
                    found.computeIfAbsent(type, ignored -> new ArrayList<>()).add(stream(meta));
                }
            }
        }
        return found;
    }

    @Override
    public String streamHead(final long streamId) {
        streamReader.meta(streamId);
        // Cut at its last line end when cut short: profiled with a record cut part-way through, 50 XML fragments
        // (35 KB) read as key=value, their messages' "User: x" taken for pairs, and create_pipeline refused the
        // XMLFragmentParser (Qwen, VS Code).
        try {
            return streamReader.cachedRawText(streamId, HEAD_CHARS).text();
        } catch (final StreamReader.StreamReadException e) {
            // Without the View Data permission no stream's text is read: the plan goes on without the sample's
            // format, as before a sample is uploaded.
            throw new ToolRefusal(e.getMessage());
        }
    }

    @Override
    public Map<String, Object> profile(final String text) {
        return sampleProfiler.profile(text);
    }

    @Override
    public Optional<KeptMapping.Kept> xsltMapping(final String xsltUuid) {
        // Gone since the build was listed: nothing kept with it.
        return documentAccess.read(new DocRef(XsltDoc.TYPE, xsltUuid), XsltDoc.class)
                .flatMap(xslt -> KeptMapping.readMapping(xslt.getDescription()));
    }

    @Override
    public PipelineShapes.Shape pipelineShape(final String pipelineUuid) {
        return pipelineShapes.shape(pipelineUuid);
    }

    @Override
    public List<String> openSlots(final String pipelineUuid) {
        return openSlots(pipelineShapes.merged(pipelineUuid));
    }

    /// The properties a child must supply for the template's chain to run (its open slots): the parser's text converter
    /// (DSParser, XMLFragmentParser, CombinedParser) and the first XSLT step's xslt, where the template leaves them
    /// unset.
    ///
    /// @param merged A pipeline as Stroom runs it.
    /// @return Each as `element.property`.
    static List<String> openSlots(final MergedPipeline merged) {
        return PipelineWrites.openSlots(merged.elements(), merged.chain(), merged.properties(), null).stream()
                .map(PipelineWrites.Slot::dotted)
                .toList();
    }

    @Override
    public boolean steppedClean(final Map<String, Object> pipeline) {
        return buildRecords.steppedClean(ref(pipeline));
    }

    @Override
    public boolean verified(final Map<String, Object> pipeline) {
        return buildRecords.verified(ref(pipeline));
    }

    @Override
    public List<Long> indexedStreams(final Map<String, Object> pipeline) {
        return buildRecords.indexedStreams(ref(pipeline));
    }

    @Override
    public Set<Long> goneStreams(final Collection<Long> streamIds) {
        return GoneStreams.of(streamReader, streamIds);
    }

    @Override
    public boolean validated(final Map<String, Object> pipeline) {
        return buildRecords.validated(ref(pipeline));
    }

    @Override
    public Set<String> skippedStages(final String build) {
        try {
            return buildRecords.skippedStages(build);
        } catch (final RuntimeException e) {
            // Advice: an unreadable record leaves the plan as if no stage were skipped.
            LOGGER.debug("Unable to read the skipped stages of build {}", build, e);
            return Set.of();
        }
    }

    @Override
    public void rememberSkippedStage(final String build, final String stage) {
        buildRecords.rememberSkippedStage(build, stage);
    }

    @Override
    public Map<String, Map<Integer, Integer>> separatorSentinelsByFeed(final String build) {
        try {
            return buildRecords.separatorSentinelsByFeed(build);
        } catch (final RuntimeException e) {
            // Advice: an unreadable record asks for no readers.
            LOGGER.debug("Unable to read the record of build {}", build, e);
            return Map.of();
        }
    }

    @Override
    public Map<Integer, Integer> separatorSentinels(final String build) {
        try {
            return buildRecords.separatorSentinels(build);
        } catch (final RuntimeException e) {
            // Advice: an unreadable record leaves the sample read as it is.
            LOGGER.debug("Unable to read the record of build {}", build, e);
            return Map.of();
        }
    }

    @Override
    public Optional<List<Long>> checkFailed(final Map<String, Object> pipeline) {
        return buildRecords.checkFailed(ref(pipeline));
    }

    @Override
    public Optional<String> docName(final String type, final String uuid) {
        return documentAccess.findDocRef(uuid)
                .filter(docRef -> type.equals(docRef.getType()))
                .map(DocRef::getName);
    }

    @Override
    public EventsStreams eventsStreams(final Map<String, Object> feed, final List<String> translations) {
        final List<Meta> all = ownStreams(String.valueOf(feed.get("name")), StreamTypeNames.EVENTS, 50);
        // Not made from a raw stream since deleted.
        final Set<Long> goneParents = GoneStreams.of(streamReader, all.stream()
                .map(Meta::getParentMetaId)
                .filter(Objects::nonNull)
                .distinct()
                .toList());
        final List<Meta> live = all.stream()
                .filter(meta -> meta.getParentMetaId() == null || !goneParents.contains(meta.getParentMetaId()))
                .toList();
        List<Meta> current = live;
        final List<Long> staleRaw = new ArrayList<>();
        final List<Meta> byBuild = live.stream()
                .filter(meta -> translations.contains(meta.getPipelineUuid()))
                .toList();
        if (!byBuild.isEmpty()) {
            // Made since the pipeline's code last changed (EventsFreshness), and only those: older Events show what
            // the old code wrote, so the plan's processing is to do again, by reprocessing their raw streams (seen
            // in an eval: a TextConverter changed, the old Events still checked and documented as current).
            // The newest Events of each pipeline, made since its code was last saved, were made by the code as it
            // is now: noted, so a later save that changes no code leaves them current.
            final Map<String, Long> newest = new LinkedHashMap<>();
            byBuild.forEach(meta -> newest.merge(meta.getPipelineUuid(), meta.getCreateMs(), Math::max));
            newest.forEach(freshness::noteMade);
            final Map<String, Long> changed = new LinkedHashMap<>();
            translations.forEach(uuid -> changed.put(uuid, freshness.codeChange(uuid).atMs()));
            current = byBuild.stream()
                    .filter(meta -> EventsFreshness.current(meta.getCreateMs(),
                            changed.getOrDefault(meta.getPipelineUuid(), 0L)))
                    .toList();
            final Set<Long> madeAnew = new HashSet<>();
            current.forEach(meta -> madeAnew.add(meta.getParentMetaId()));
            byBuild.stream()
                    .filter(meta -> !EventsFreshness.current(meta.getCreateMs(),
                            changed.getOrDefault(meta.getPipelineUuid(), 0L)))
                    .map(Meta::getParentMetaId)
                    .filter(Objects::nonNull)
                    .filter(parent -> !madeAnew.contains(parent))
                    .distinct()
                    .forEach(staleRaw::add);
        }
        // Events of the old code past the newest read above, by their own query (found in a review, 2026-12-02: a
        // feed filter wrote newer Events from arriving streams, and the old ones beyond the newest 50 were missed,
        // so the plan's processing was done while Events of the old code were still in the feed).
        final Set<Long> madeAnew = new HashSet<>();
        current.forEach(meta -> madeAnew.add(meta.getParentMetaId()));
        for (final String translation : translations) {
            final long change = freshness.codeChange(translation).atMs();
            if (change == 0) {
                continue;
            }
            olderEvents(String.valueOf(feed.get("name")), translation, change).stream()
                    .map(Meta::getParentMetaId)
                    .filter(Objects::nonNull)
                    .filter(parent -> !madeAnew.contains(parent) && !staleRaw.contains(parent))
                    .distinct()
                    .forEach(staleRaw::add);
        }
        final Set<Long> kept = new TreeSet<>(current.stream().map(Meta::getId).toList());
        return new EventsStreams(current.stream().map(Meta::getId).toList(), all.stream()
                .map(Meta::getId)
                .filter(id -> !kept.contains(id))
                .toList(), staleRaw);
    }

    // The feed's Events streams the pipeline made before the time, from a raw stream still there: up to OLD_EVENTS.
    private List<Meta> olderEvents(final String feed, final String pipelineUuid, final long beforeMs) {
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.EVENTS)
                .addDocRefTerm(MetaFields.PIPELINE, Condition.IS_DOC_REF, new DocRef(PipelineDoc.TYPE, pipelineUuid))
                .addDateTerm(MetaFields.CREATE_TIME, Condition.LESS_THAN, StreamProcessing.iso(beforeMs))
                .build();
        final List<Meta> found;
        try {
            found = NullSafe.list(NullSafe.get(streamReader.find(expression, OLD_EVENTS, true),
                            ResultPage::getValues)).stream()
                    .map(MetaRow::getMeta)
                    .filter(Objects::nonNull)
                    .filter(meta -> meta.getStatus() != Status.DELETED)
                    .filter(meta -> pipelineUuid.equals(meta.getPipelineUuid()))
                    .filter(meta -> !EventsFreshness.current(meta.getCreateMs(), beforeMs))
                    .toList();
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to find the older Events of pipeline {} in feed {}", pipelineUuid, feed, e);
            return List.of();
        }
        final Set<Long> gone = GoneStreams.of(streamReader, found.stream()
                .map(Meta::getParentMetaId)
                .filter(Objects::nonNull)
                .distinct()
                .toList());
        return found.stream()
                .filter(meta -> meta.getParentMetaId() == null || !gone.contains(meta.getParentMetaId()))
                .toList();
    }

    @Override
    public Map<String, List<Long>> unmappedFields(final List<Long> events, final List<String> translations) {
        final Map<String, List<Long>> found = new LinkedHashMap<>();
        if (NullSafe.isEmptyCollection(events) || NullSafe.isEmptyCollection(translations)) {
            return found;
        }
        // The raw streams processed: the Events streams' parents, a build's samples or an existing feed's streams.
        final Set<Long> raw = new LinkedHashSet<>();
        for (final long id : events) {
            try {
                final Long parent = streamReader.meta(id).getParentMetaId();
                if (parent != null) {
                    raw.add(parent);
                }
            } catch (final RuntimeException e) {
                LOGGER.debug("Unable to read stream {}", id, e);
            }
        }
        for (final long stream : raw) {
            final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                    .addIdTerm(MetaFields.PARENT_ID, Condition.EQUALS, stream)
                    .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.ERROR)
                    .build();
            try {
                for (final MetaRow row : NullSafe.list(NullSafe.get(streamReader.find(expression, ERROR_STREAMS,
                        true), ResultPage::getValues))) {
                    if (!translations.contains(row.getMeta().getPipelineUuid())) {
                        continue;
                    }
                    final Matcher line = UNMAPPED_FIELD.matcher(streamReader.errorStreamText(row.getMeta().getId(),
                            ERROR_TEXT).text());
                    while (line.find()) {
                        final List<Long> streams = found.computeIfAbsent(line.group(1), k -> new ArrayList<>());
                        if (!streams.contains(stream)) {
                            streams.add(stream);
                        }
                    }
                }
            } catch (final IOException | RuntimeException e) {
                LOGGER.debug("Unable to read the Error streams of stream {}", stream, e);
            }
        }
        // Mapped since, or left out (ignored_fields): the XSLT names it now.
        final List<String> codes = translationCodes(translations);
        found.keySet().removeIf(field -> codes.stream().anyMatch(code -> code.contains("'" + field + "'")
                                                                        || code.contains("\"" + field + "\"")));
        return found;
    }

    // The code of the pipelines' translation XSLTs.
    private List<String> translationCodes(final List<String> pipelines) {
        final List<String> codes = new ArrayList<>();
        for (final String pipeline : pipelines) {
            try {
                pipelineShapes.merged(pipeline).translationDocs(pipeline).stream()
                        .map(MergedPipeline.TranslationDoc::doc)
                        .filter(doc -> XsltDoc.TYPE.equals(doc.getType()))
                        .forEach(doc -> documentAccess.read(doc, XsltDoc.class)
                                .map(XsltDoc::getData)
                                .ifPresent(codes::add));
            } catch (final RuntimeException e) {
                LOGGER.debug("Unable to read the XSLTs of pipeline {}", pipeline, e);
            }
        }
        return codes;
    }

    @Override
    public Optional<String> kind(final String build) {
        try {
            return buildRecords.kind(build);
        } catch (final RuntimeException e) {
            // Advice: an unreadable record leaves the plan to tell the build's kind from what it holds.
            LOGGER.debug("Unable to read the kind of build {}", build, e);
            return Optional.empty();
        }
    }

    @Override
    public List<Long> referenceStreams(final String feed) {
        return ownStreams(feed, StreamTypeNames.REFERENCE, 5).stream()
                .map(Meta::getId)
                .toList();
    }

    @Override
    public List<String> referencedFeeds(final String pipelineUuid) {
        return documentAccess.read(new DocRef(PipelineDoc.TYPE, pipelineUuid), PipelineDoc.class)
                .map(pipeline -> CurrentTranslations.ownReferences(pipeline).stream()
                        // Context data comes with each stream: no reference feed to wait for.
                        .filter(reference -> !StreamTypeNames.CONTEXT.equals(reference.getStreamType())
                                             && reference.getFeed() != null)
                        .map(reference -> reference.getFeed().getName())
                        .filter(NullSafe::isNonBlankString)
                        .distinct()
                        .toList())
                .orElse(List.of());
    }

    @Override
    public Optional<Map<String, Object>> elasticDestination(final String pipelineUuid) {
        return agreements.elasticDestination(pipelineUuid);
    }

    @Override
    public Optional<String> agreementProblem(final String pipelineUuid, final Map<String, Object> destination) {
        return agreements.pipeline(pipelineUuid)
                .flatMap(pipeline -> agreements.agreementProblem(pipeline, destination));
    }

    @Override
    public List<String> buildChecks(final List<Map<String, Object>> docs) {
        return buildChecks.checks(docs);
    }

    @Override
    public List<String> sourceFeeds(final String build, final List<Map<String, Object>> docs) {
        final List<String> found = new ArrayList<>();
        try {
            found.addAll(JsonValues.strings(buildRecords.load(build).get(BuildRecords.SOURCE_FEEDS)));
        } catch (final RuntimeException e) {
            // Advice and promotion's filters: an unreadable record leaves the rest to go on.
            LOGGER.debug("Unable to read the record of build {}", build, e);
        }
        for (final Map<String, Object> doc : docs) {
            final String name = String.valueOf(doc.get("name"));
            if (DocumentationDoc.TYPE.equals(doc.get("type")) && isSurvey(name)) {
                found.add(surveyFeed(name));
            }
        }
        for (final Map<String, Object> doc : docs) {
            // Either may be missing, and most docs have neither (seen: every upload_sample failed on a build's
            // feed, as requireNonNullElse refuses two nulls).
            final Object original = doc.get("working_copy_of") != null
                    ? doc.get("working_copy_of")
                    : doc.get("version_of");
            if (!PipelineDoc.TYPE.equals(doc.get("type")) || original == null) {
                continue;
            }
            final Map<Object, Object> known = new LinkedHashMap<>();
            for (final ProcessorFilter filter : processorFilterAccess.filtersOf(
                    new DocRef(PipelineDoc.TYPE, String.valueOf(original))).filters()) {
                found.addAll(pipelineFeeds.filterFeeds(ProcessorFilters.terms(filter), known, false));
            }
        }
        final Set<String> own = new LinkedHashSet<>();
        docs.stream()
                .filter(doc -> FeedDoc.TYPE.equals(doc.get("type")))
                .forEach(doc -> own.add(String.valueOf(doc.get("name")).toLowerCase(Locale.ROOT)));
        return new LinkedHashSet<>(found).stream()
                .filter(feed -> !own.contains(feed.toLowerCase(Locale.ROOT)))
                .toList();
    }

    @Override
    public List<String> buildSourceFeeds(final String build, final List<Map<String, Object>> docs) {
        final List<String> all = sourceFeeds(build, docs);
        final Set<String> named = new LinkedHashSet<>();
        try {
            JsonValues.strings(buildRecords.load(build).get(BuildRecords.SOURCE_FEEDS))
                    .forEach(feed -> named.add(feed.toLowerCase(Locale.ROOT)));
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read the record of build {}", build, e);
        }
        for (final Map<String, Object> doc : docs) {
            final String name = String.valueOf(doc.get("name"));
            if (DocumentationDoc.TYPE.equals(doc.get("type")) && isSurvey(name)) {
                named.add(surveyFeed(name).toLowerCase(Locale.ROOT));
            }
        }
        final Map<String, String> own = new LinkedHashMap<>();
        all.stream()
                .filter(feed -> named.contains(feed.toLowerCase(Locale.ROOT)))
                .forEach(feed -> own.putIfAbsent(feed.toLowerCase(Locale.ROOT), feed));
        return own.isEmpty()
                ? all
                : List.copyOf(own.values());
    }

    /// Where a Lucene indexing pipeline's index is read (set by injection; none in tests that make this themselves).
    ///
    /// @param indexingRuns Says which Lucene index a pipeline writes to.
    @Inject
    void setIndexingRuns(final Provider<IndexingRuns> indexingRuns) {
        this.indexingRunsProvider = indexingRuns;
    }

    @Override
    public List<String> indexPerFeed(final String build) {
        try {
            if (!BuildRecords.INDEX_PER_FEED.equals(buildRecords.feedComparison(build).get("index"))) {
                return List.of();
            }
            final List<String> feeds = buildSourceFeeds(build, buildDocs(build));
            return feeds.size() < 2
                    ? List.of()
                    : feeds;
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read build {}'s index choice", build, e);
            return List.of();
        }
    }

    @Override
    public Optional<String> indexNameOf(final String pipelineUuid) {
        try {
            if (indexingRunsProvider != null) {
                final Optional<DocRef> lucene = indexingRunsProvider.get().luceneIndex(pipelineUuid);
                if (lucene.isPresent()) {
                    return Optional.ofNullable(lucene.get().getName());
                }
            }
            return elasticDestination(pipelineUuid).map(destination -> String.valueOf(destination.get(
                    "index name")));
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read the index pipeline {} writes to", pipelineUuid, e);
            return Optional.empty();
        }
    }

    @Override
    public boolean feedsCompared(final String build, final List<Map<String, Object>> docs) {
        try {
            final Map<String, Object> kept = buildRecords.feedComparison(build);
            if (kept.get("digest") == null) {
                return false;
            }
            final Set<String> confirmedFor = new LinkedHashSet<>();
            JsonValues.strings(kept.get("feeds")).forEach(feed -> confirmedFor.add(feed.toLowerCase(Locale.ROOT)));
            final List<String> feeds = buildSourceFeeds(build, docs);
            if (!feeds.stream().allMatch(feed -> confirmedFor.contains(feed.toLowerCase(Locale.ROOT)))) {
                return false;
            }
            final Map<String, Map<String, Object>> states = new LinkedHashMap<>();
            for (final Map<String, Object> doc : docs) {
                final String name = String.valueOf(doc.get("name"));
                if (DocumentationDoc.TYPE.equals(doc.get("type")) && isSurvey(name)) {
                    documentAccess.read(new DocRef(DocumentationDoc.TYPE, String.valueOf(doc.get("uuid"))),
                                    DocumentationDoc.class)
                            .flatMap(read -> readState(BuildRecords.bodyText(read)))
                            .ifPresent(state -> states.put(surveyFeed(name),
                                    state));
                }
            }
            final Map<String, Map<String, Object>> ordered = new LinkedHashMap<>();
            for (final String feed : feeds) {
                states.entrySet().stream()
                        .filter(entry -> entry.getKey().equalsIgnoreCase(feed))
                        .findFirst()
                        .ifPresent(entry -> ordered.put(feed, entry.getValue()));
            }
            return FeedShapeComparison.compare(ordered).digest().equals(kept.get("digest"));
        } catch (final RuntimeException e) {
            // Advice: a record or survey that can't be read leaves the step to do.
            LOGGER.debug("Unable to read whether build {}'s feeds were compared", build, e);
            return false;
        }
    }

    @Override
    public boolean catalogued(final List<Map<String, Object>> docs) {
        return confirmedCatalogue(null, docs).isPresent();
    }

    @Override
    public boolean catalogued(final String build, final List<Map<String, Object>> docs) {
        final Optional<Map<String, Object>> confirmed = confirmedNotes(build, docs);
        return confirmed.isPresent() && !awaitingGoOn(build, confirmed.get());
    }

    @Override
    public boolean awaitingGoOn(final String build, final List<Map<String, Object>> docs) {
        return confirmedNotes(build, docs).filter(notes -> awaitingGoOn(build, notes)).isPresent();
    }

    // Whether a confirmed catalogue keeps no event type (every entry a drop rule, or none) and the user hasn't agreed
    // to go on with it: in this build (its record), or in the build its notes were copied from (the notes carry the
    // answer, for that catalogue only: decided by the user 2026-12-03).
    private boolean awaitingGoOn(final String build, final Map<String, Object> notes) {
        final Catalogue catalogue = SourceNotes.catalogue(notes);
        if (!CatalogueEventTypesTool.keepsNoEventType(catalogue)) {
            return false;
        }
        final String digest = CatalogueEventTypesTool.droppedDigest(catalogue);
        if (digest.equals(CatalogueEventTypesTool.goOnAgreed(notes))) {
            return false;
        }
        try {
            return buildRecords.allDropped(build).filter(digest::equals).isEmpty();
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read whether build {}'s user confirmed dropping every record", build, e);
            return true;
        }
    }

    // The build's catalogue (its source type group's, [BuildCatalogueGroup]), where its every event type and
    // catch-all are confirmed; empty otherwise.
    private Optional<Catalogue> confirmedCatalogue(final String build, final List<Map<String, Object>> docs) {
        return confirmedNotes(build, docs).map(SourceNotes::catalogue);
    }

    // The source notes (its source type group's view, [BuildCatalogueGroup]) of the build's catalogue, where its every
    // event type and catch-all are confirmed; empty otherwise.
    private Optional<Map<String, Object>> confirmedNotes(final String build, final List<Map<String, Object>> docs) {
        return catalogueNotes(build, docs).filter(notes -> {
            final Catalogue catalogue = SourceNotes.catalogue(notes);
            return catalogue.catchAll().confirmed() && catalogue.eventTypes().stream().allMatch(EventType::confirmed);
        });
    }

    // The source notes (its source type group's view, [BuildCatalogueGroup]) holding the build's catalogue, confirmed
    // or not; empty where none does.
    private Optional<Map<String, Object>> catalogueNotes(final String build, final List<Map<String, Object>> docs) {
        final String group = BuildCatalogueGroup.ofDocs(documentAccess, docs, build).orElse(null);
        for (final Map<String, Object> doc : docs) {
            if (DocumentationDoc.TYPE.equals(doc.get("type"))
                && FeedDocNames.isNamed(String.valueOf(doc.get("name")), FeedDocNames.SOURCE_NOTES)) {
                final Optional<Map<String, Object>> notes = documentAccess.read(new DocRef(DocumentationDoc.TYPE,
                                String.valueOf(doc.get("uuid"))), DocumentationDoc.class)
                        .map(read -> GroupCatalogues.view(SourceNotes.readNotes(BuildRecords.bodyText(read)),
                                group));
                if (notes.map(SourceNotes::catalogue).isPresent()) {
                    return notes;
                }
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<String> documentedUnsettled(final String build, final List<Map<String, Object>> docs) {
        return catalogueNotes(build, docs).flatMap(notes -> DocumentedTypes.unsettledSaid(build, notes));
    }

    @Override
    public List<Long> documentedStreams(final String build, final List<Map<String, Object>> docs) {
        return catalogueNotes(build, docs).map(DocumentedTypes::joinedStreams).orElse(List.of());
    }

    /// @param name A document's name (any value; null is no name).
    /// @return True if it is a survey doc's, `<feed> - Survey` ([FeedDocNames#isNamed]): a reference document
    /// titled "... - Survey" never is.
    static boolean isSurvey(final Object name) {
        return name != null && FeedDocNames.isNamed(String.valueOf(name), FeedDocNames.SURVEY);
    }

    /// @param name A survey doc's name.
    /// @return The feed it is named for ([FeedDocNames#feedOf]), or the name whole when it isn't a survey doc's.
    static String surveyFeed(final String name) {
        return FeedDocNames.feedOf(name, FeedDocNames.SURVEY).orElse(name);
    }

    @Override
    public Optional<Map<String, Object>> surveyState(final List<Map<String, Object>> surveys) {
        final List<Map<String, Object>> states = new ArrayList<>();
        for (final Map<String, Object> survey : surveys) {
            // A survey doc unreadable: the plan goes on without it.
            documentAccess.read(new DocRef(DocumentationDoc.TYPE, String.valueOf(survey.get("uuid"))),
                            DocumentationDoc.class)
                    .flatMap(doc -> readState(BuildRecords.bodyText(doc)))
                    // Without the streams deleted since: their shapes are surveyed again, and the plan says so.
                    .map(state -> SurveyDoc.withoutStreams(state, GoneStreams.of(streamReader,
                            SurveyDoc.streams(state))))
                    .ifPresent(states::add);
        }
        return combine(states, states.isEmpty() || sampleStreamTexts == null
                ? null
                : sampleStreamTexts.get().costs());
    }

    @Override
    public SampleGate.Verdict sampleVerdict(final String build,
                                            final List<String> feeds,
                                            final List<Map<String, Object>> surveys) {
        if (NullSafe.isBlankString(build) || feeds.isEmpty()) {
            return SampleGate.Verdict.UNKNOWN;
        }
        final Map<String, Map<String, Object>> states = new LinkedHashMap<>();
        for (final Map<String, Object> survey : surveys) {
            documentAccess.read(new DocRef(DocumentationDoc.TYPE, String.valueOf(survey.get("uuid"))),
                            DocumentationDoc.class)
                    .flatMap(doc -> readState(BuildRecords.bodyText(doc)))
                    .ifPresent(state -> states.put(surveyFeed(String.valueOf(survey.get("name")))
                            .toLowerCase(Locale.ROOT), state));
        }
        final Map<String, Map<String, Object>> samples = new LinkedHashMap<>();
        buildRecords.surveySamples(build).forEach((feed, sample) -> samples.put(feed.toLowerCase(Locale.ROOT),
                sample));
        final List<String> notOpen = new ArrayList<>();
        final Set<Long> read = new TreeSet<>();
        for (final String feed : feeds) {
            final String key = feed.toLowerCase(Locale.ROOT);
            final Map<String, Object> state = states.get(key);
            final Map<String, Object> sample = samples.get(key);
            if (sample == null) {
                notOpen.add(state == null
                        ? "feed " + feed + " isn't surveyed yet (survey_feed build=" + build + " feed=" + feed + ")"
                        : "feed " + feed + "'s survey has no sample (it began before builds kept one): survey_feed "
                          + "build=" + build + " feed=" + feed + " asks the user for one in a form, then reads it "
                          + "(the streams it read before count)");
                continue;
            }
            final SurveySamples.Kept kept = SurveySamples.Kept.of(sample);
            final List<Map<String, Object>> stateList = new ArrayList<>();
            stateList.add(state);
            final SampleGate.Progress progress = SampleGate.progress(kept, stateList, kept.stoppedEarly()
                    ? List.of()
                    : SurveySamples.streamsOf(this::findStreams, feed, kept));
            read.addAll(progress.read());
            if (!progress.open()) {
                notOpen.add("feed " + feed + ": " + progress.readSaid());
            }
        }
        if (notOpen.isEmpty()) {
            return new SampleGate.Verdict(true, null, read);
        }
        return new SampleGate.Verdict(false, "The survey sample of build '" + build + "' isn't read as sampled "
                                             + "yet: " + String.join("; ", notOpen) + ". survey_feed build=" + build
                                             + " reads on through it (only its streams). If the user wants to go "
                                             + "ahead with what is read, they stop the sample early: survey_feed "
                                             + "build=" + build + " feed=<the feed> accept_as_is=true (they confirm "
                                             + "it).", read);
    }

    // Streams found as the user.
    private List<Meta> findStreams(final ExpressionOperator expression, final int limit, final boolean newestFirst) {
        return NullSafe.list(NullSafe.get(streamReader.find(expression, limit, newestFirst), ResultPage::getValues))
                .stream()
                .map(MetaRow::getMeta)
                .toList();
    }

    /// @param states The states the survey docs keep.
    /// @param costs  What a stream costs to read and the catalogue's reading budget ([SampleStreamTexts#costs()]),
    ///               by which its streams are picked, or null for no budget.
    /// @return What they say together: covered (saturated) when every one is, every example's location (for
    /// step_records, at most 60), its streams, and examples of the records (to profile the feed's format); empty
    /// when there are none.
    static Optional<Map<String, Object>> combine(final List<Map<String, Object>> states,
                                                 final SampleCover.Costs costs) {
        if (states.isEmpty()) {
            return Optional.empty();
        }
        final List<Map<?, ?>> examples = new ArrayList<>();
        for (final Map<String, Object> state : states) {
            // An aggregated feed's build with a scope: only the scope's kinds are stepped and make the sample.
            final Optional<SourceTypeScope> scope = SourceTypeScope.ofSurvey(state, null, List.of());
            if (state.get("shapes") instanceof final Map<?, ?> shapes) {
                for (final Object shape : shapes.values()) {
                    if (shape instanceof final Map<?, ?> map && map.get("examples") instanceof final List<?> list
                        && scope.map(found -> found.shapeInScope(map)).orElse(true)) {
                        // A shape of the scope's can hold another source type's records too (the same
                        // fields): only the scope's examples are handed on (seen in chat 177: a value of a
                        // SharePoint record used to check a messaging group's translation found nothing).
                        list.stream()
                                .filter(Map.class::isInstance)
                                .map(Map.class::cast)
                                .filter(example -> scope.map(found -> found.exampleInScope(example)).orElse(true))
                                .forEach(examples::add);
                    }
                }
            }
        }
        final List<Object> locations = examples.stream()
                .map(example -> example.get("location"))
                .filter(location -> location != null && !(location instanceof final Map<?, ?> map && map.isEmpty()))
                .map(location -> (Object) location)
                .toList();
        final Set<Long> streams = new TreeSet<>();
        for (final Object location : locations) {
            if (location instanceof final Map<?, ?> map && map.get("stream") != null
                && String.valueOf(map.get("stream")).matches("\\d+")) {
                streams.add(Long.parseLong(String.valueOf(map.get("stream"))));
            }
        }
        // Only whole examples make the sample: one the survey doc cut short isn't the format any more (seen in
        // testing: JSON lines of 4,720 characters, kept cut at 4,000, read as text, and the plan asked for a Data
        // Splitter).
        final List<String> whole = examples.stream()
                .map(example -> NullSafe.string(NullSafe.get(example.get("text"), String::valueOf)))
                .filter(text -> text.length() < MAX_EXAMPLE_CHARS)
                .limit(20)
                .toList();
        final List<Long> streamList = new ArrayList<>(streams);
        final Map<String, Object> survey = new LinkedHashMap<>();
        survey.put("saturated", states.stream().allMatch(state -> Boolean.TRUE.equals(state.get("saturated"))));
        // The streams read whole, or read in part and stopped at by the user: processing just these needs no more
        // survey.
        final Set<Long> readWhole = new TreeSet<>();
        for (final Map<String, Object> state : states) {
            final Set<Long> inPart = new TreeSet<>();
            JsonValues.listOrEmpty(state.get(SurveyDoc.STREAMS_IN_PART)).forEach(id -> inPart.add(longOf(id)));
            JsonValues.listOrEmpty(state.get(SurveyDoc.STOPPED_STREAMS)).forEach(id -> inPart.remove(longOf(id)));
            JsonValues.listOrEmpty(state.get("streams_read")).stream()
                    .map(StroomBuildFacts::longOf)
                    .filter(id -> !inPart.contains(id))
                    .forEach(readWhole::add);
        }
        survey.put(READ_WHOLE, new ArrayList<>(readWhole));
        // An aggregated feed's source type census not done, or its group not read yet (decided by the user,
        // 2026-12-04): the plan's surveyed step reads it (SourceTypeCensus.holdsSurveyBack).
        if (states.stream().anyMatch(SourceTypeCensus::holdsSurveyBack)) {
            survey.put(SourceTypeCensus.HOLDS_SURVEY_BACK, true);
        }
        // Where the records were read: at the translation's input only where every survey read them there.
        if (states.stream().allMatch(state -> SurveyDoc.AT_TRANSLATION_INPUT.equals(state.get(SurveyDoc.READ_AT)))) {
            survey.put(SurveyDoc.READ_AT, SurveyDoc.AT_TRANSLATION_INPUT);
        }
        survey.put("format", states.stream()
                .map(state -> state.get("format"))
                .filter(format -> format != null && !"".equals(format))
                .findFirst()
                .orElse(null));
        // An aggregated feed's source type field and the scope chosen (SourceTypeProfiles), as the plan's source
        // types step reads them.
        states.stream()
                .map(state -> JsonValues.mapOrEmpty(state.get(SourceTypeProfiles.STATE_KEY)))
                .filter(sources -> !sources.isEmpty())
                .findFirst()
                .ifPresent(sources -> {
                    final Map<String, Object> said = new LinkedHashMap<>();
                    for (final String key : List.of(SourceTypeProfiles.FIELD, "aggregated", SourceTypeProfiles.SCOPE,
                            SourceTypeProfiles.WHOLE_FEED)) {
                        if (sources.get(key) != null) {
                            said.put(key, sources.get(key));
                        }
                    }
                    // The scope's share of the records the survey read, for the plan's coverage step.
                    SourceTypeScope.of(sources, null, List.of())
                            .ifPresent(scope -> said.put(SCOPE_SHARE, scope.share(sources)));
                    survey.put(SourceTypeProfiles.STATE_KEY, said);
                });
        survey.put("locations", !locations.isEmpty() && locations.size() <= 60
                ? locations
                : null);
        // The fewest of the survey's streams holding every kind of event it found (decided by the user, 2026-12-03:
        // the newest 10 missed most of a 24-hour sample's kinds), within the catalogue's reading budget as the
        // catalogue picks them with none given (2026-12-04: at most 20, whatever their size, before).
        final List<Long> covering = SampleCover.within(states, null, costs).streams();
        survey.put("streams", covering.isEmpty()
                ? streamList.subList(Math.max(0, streamList.size() - 10), streamList.size())
                : covering);
        // The build's survey sample (SurveySamples), where one feed's survey has one: processing defaults to it.
        final List<Map<String, Object>> samples = states.stream()
                .filter(state -> state.get(SurveyDoc.SAMPLE) instanceof Map<?, ?>)
                .toList();
        if (samples.size() == 1) {
            final Map<String, Object> sample = new LinkedHashMap<>(JsonValues.mapOrEmpty(samples.getFirst()
                    .get(SurveyDoc.SAMPLE)));
            sample.put("feed", samples.getFirst().get("feed"));
            survey.put(SURVEY_SAMPLE, sample);
        }
        final String sample = String.join("\n", whole);
        survey.put("sample", sample.isEmpty()
                ? null
                : sample);
        return Optional.of(survey);
    }

    private static long longOf(final Object id) {
        return id instanceof final Number number
                ? number.longValue()
                : Long.parseLong(String.valueOf(id));
    }

    /// @param markdown A survey doc's text.
    /// @return The state its fenced JSON keeps, or empty.
    static Optional<Map<String, Object>> readState(final String markdown) {
        final Matcher matcher = SURVEY_STATE.matcher(NullSafe.string(markdown));
        if (!matcher.find()) {
            return Optional.empty();
        }
        try {
            final Object state = JsonUtil.readValue(matcher.group(1), Object.class);
            return state instanceof final Map<?, ?> map
                    ? Optional.of(BuildRecords.asMap(map))
                    : Optional.empty();
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    @Override
    public boolean registryBeside(final List<String> feeds) {
        if (registriesProvider == null) {
            return false;
        }
        try {
            final SourceTypeRegistries registries = registriesProvider.get();
            return feeds.stream().anyMatch(feed -> registries.registry(null, feed).isPresent());
        } catch (final RuntimeException e) {
            // Advice: the plan goes on as if no registry were beside the feed.
            LOGGER.debug("Unable to look for a registry beside {}", feeds, e);
            return false;
        }
    }

    @Override
    public boolean scopeRecorded(final String build, final List<String> feeds) {
        if (registriesProvider == null || build == null) {
            return false;
        }
        try {
            final SourceTypeRegistries registries = registriesProvider.get();
            return feeds.stream()
                    .map(feed -> registries.registry(build, feed))
                    .flatMap(Optional::stream)
                    .filter(found -> !found.promoted())
                    .map(found -> JsonValues.mapOrEmpty(found.state().get(SourceTypeProfiles.SCOPE)))
                    .anyMatch(scope -> build.equals(JsonValues.text(scope.get(SourceTypeScope.BUILD))));
        } catch (final RuntimeException e) {
            // Advice: the plan goes on as if no scope were recorded.
            LOGGER.debug("Unable to read the registry of {} in build {}", feeds, build, e);
            return false;
        }
    }

    @Override
    public List<Map<String, Object>> processingFilters(final String pipelineUuid) {
        final ProcessorFilterAccess.Filters filters = processorFilterAccess.filtersOf(
                new DocRef(PipelineDoc.TYPE, pipelineUuid));
        if (filters.refused() != null) {
            return List.of();
        }
        final Object listed = processingStatus.status(pipelineUuid, filters.filters()).get("filters");
        if (!(listed instanceof final List<?> list)) {
            return List.of();
        }
        return list.stream()
                .filter(Map.class::isInstance)
                .map(map -> BuildRecords.asMap((Map<?, ?>) map))
                .toList();
    }

    @Override
    public List<String> suggestedColumns(final String pipelineUuid) {
        final List<?> fields;
        try {
            fields = keptMappings.keptMapping(pipelineUuid)
                    .filter(kept -> "index".equals(kept.kind()))
                    .map(kept -> kept.payload().get("fields") instanceof final List<?> list
                            ? list
                            : List.of())
                    .orElse(List.of());
        } catch (final RuntimeException e) {
            // A suggestion: never a reason for the plan to fail.
            return List.of();
        }
        final List<String> chosen = new ArrayList<>();
        for (final String path : COLUMN_PATHS) {
            for (final Object field : fields) {
                if (field instanceof final Map<?, ?> map && map.get("name") != null
                    && NullSafe.string(NullSafe.get(map.get("source"), String::valueOf)).endsWith(path)
                    && !chosen.contains(String.valueOf(map.get("name")))) {
                    chosen.add(String.valueOf(map.get("name")));
                }
            }
        }
        return chosen.subList(0, Math.min(8, chosen.size()));
    }

    @Override
    public Optional<String> keptXsltUuid(final String pipelineUuid) {
        return keptMappings.keptXslt(pipelineUuid).map(kept -> kept.xslt().getUuid());
    }

    @Override
    public boolean translationKeepsGeneratedMapping(final String pipelineUuid) {
        return existingProvider != null && existingProvider.get().keepsGeneratedMapping(pipelineUuid);
    }

    @Override
    public List<Map<String, Object>> translating(final List<String> feeds) {
        final List<Map<String, Object>> found = new ArrayList<>();
        // Every feed, not the first 3 (seen in the many-feeds audit: a build of five feeds checked only three for a
        // translation already reading them).
        for (final String feed : feeds) {
            try {
                for (final Map<String, Object> pipeline : processorFilters.pipelinesReading(feed)) {
                    if (Boolean.TRUE.equals(pipeline.get("reads_events"))) {
                        continue;
                    }
                    final Map<String, Object> entry = found.stream()
                            .filter(other -> other.get("uuid").equals(pipeline.get("uuid")))
                            .findFirst()
                            .orElseGet(() -> {
                                final Map<String, Object> made = new LinkedHashMap<>();
                                made.put("name", pipeline.get("name"));
                                made.put("uuid", pipeline.get("uuid"));
                                made.put("feeds", new ArrayList<String>());
                                found.add(made);
                                return made;
                            });
                    @SuppressWarnings("unchecked") final List<String> reads = (List<String>) entry.get("feeds");
                    reads.add(feed);
                }
            } catch (final RuntimeException e) {
                // Advice: a Stroom that can't list its filters leaves the rest of the plan to go on.
                LOGGER.debug("Unable to find the pipelines reading {}", feed, e);
            }
        }
        // Of the pipelines reading the raw data, those that translate it, when any can be told to, not every one (seen
        // in testing: TWITTER's raw data was read by an archiving pipeline, Twitter-RollingFileAppender, and by
        // Twitter-Events; the archiver came first, so the plan offered it as the one a new version follows, and the
        // drafts read its XSLTs, of which it has none).
        final List<Map<String, Object>> translations = found.stream()
                .filter(pipeline -> TRANSLATION.equals(stage(String.valueOf(pipeline.get("uuid")))))
                .toList();
        final List<Map<String, Object>> out = translations.isEmpty()
                ? found
                : translations;
        out.forEach(pipeline -> readsAll(pipeline).ifPresent(all -> pipeline.put(ALL_FEEDS, all)));
        return out;
    }

    // Every feed the pipeline's processor filters read, beyond those asked about: empty when they can't be listed.
    private Optional<List<String>> readsAll(final Map<String, Object> pipeline) {
        if (processorFilterAccess == null || pipelineFeeds == null) {
            return Optional.empty();
        }
        try {
            final ProcessorFilterAccess.Filters filters = processorFilterAccess.filtersOf(
                    new DocRef(PipelineDoc.TYPE, String.valueOf(pipeline.get("uuid"))));
            if (filters.refused() != null) {
                return Optional.empty();
            }
            final Map<Object, Object> known = new LinkedHashMap<>();
            final Set<String> all = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (final ProcessorFilter filter : filters.filters()) {
                all.addAll(pipelineFeeds.filterFeeds(ProcessorFilters.terms(filter), known, false));
            }
            return Optional.of(List.copyOf(all));
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to list the feeds pipeline {} reads", pipeline.get("uuid"), e);
            return Optional.empty();
        }
    }

    // A pipeline's stage, or null when Stroom can't load it.
    private String stage(final String uuid) {
        try {
            return pipelineShapes.shape(uuid).stage();
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read the stage of pipeline {}", uuid, e);
            return null;
        }
    }

    // The feed's streams of a type, not deleted. Streams are filed by feed name, so those of a feed deleted and made
    // again are the new feed's too, shown in its Data tab (seen in testing: a re-created feed's streams refused).
    private List<Meta> ownStreams(final String feed, final String type, final int limit) {
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, type)
                .build();
        return NullSafe.list(NullSafe.get(streamReader.find(expression, limit, true), ResultPage::getValues))
                .stream()
                .map(MetaRow::getMeta)
                .filter(meta -> meta.getStatus() != Status.DELETED)
                .toList();
    }

    private static Map<String, Object> stream(final Meta meta) {
        final Map<String, Object> stream = new LinkedHashMap<>();
        stream.put("id", meta.getId());
        stream.put("feed", meta.getFeedName());
        stream.put("createMs", meta.getCreateMs());
        stream.put("status", NullSafe.get(meta.getStatus(), Status::name));
        return stream;
    }

    private static DocRef ref(final Map<String, Object> doc) {
        return new DocRef(String.valueOf(doc.getOrDefault("type", PipelineDoc.TYPE)), String.valueOf(doc.get("uuid")),
                NullSafe.get(doc.get("name"), String::valueOf));
    }
}
