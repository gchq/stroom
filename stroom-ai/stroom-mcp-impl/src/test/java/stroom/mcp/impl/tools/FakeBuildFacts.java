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

import stroom.ai.impl.tools.documents.KeptMapping;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/// What a build holds, as the plan's tests set it.
final class FakeBuildFacts implements BuildFacts {

    List<Map<String, Object>> docs = new ArrayList<>();
    List<String> sources = List.of();
    Map<String, String> stages = new LinkedHashMap<>();
    Map<String, String> parsers = new LinkedHashMap<>();
    Map<String, KeptMapping.Kept> mappings = new LinkedHashMap<>();
    boolean stepped;
    boolean verified;
    // The streams the passed verification searched, as the record keeps them (none: an older record).
    List<Long> indexedStreams = List.of();
    // Streams deleted since (an Events reprocess deletes the Events it replaces).
    Set<Long> goneStreams = Set.of();
    boolean validated;
    // The stages the user said each build is not to do, as its record keeps them.
    final Map<String, Set<String>> skippedStages = new LinkedHashMap<>();
    // The Events of the last check_events that failed for the current code (null: none recorded).
    List<Long> checkFailed;
    List<Long> ownRaw = List.of();
    // Raw Reference sample streams of the build's own feed.
    List<Long> ownRawReference = List.of();
    String kind;
    // Each feed's Reference streams, by its name.
    Map<String, List<Long>> referenceStreams = new LinkedHashMap<>();
    // Each pipeline's referenced feeds, by its UUID.
    Map<String, List<String>> referencedFeeds = new LinkedHashMap<>();
    List<Long> events = List.of();
    List<Long> eventsLeftOut = List.of();
    // Raw streams whose Events the build's pipeline made before its code last changed.
    List<Long> staleRaw = List.of();
    // Why the catalogue is out of date (InputDigests), or null.
    String catalogueStale;
    // Why documented event types the sample has no record of are unsettled (DocumentedTypes), or null.
    String documentedUnsettled;
    // The streams holding the records the documented search found (DocumentedTypes).
    List<Long> documentedStreams = List.of();
    // Why a translation is out of date (InputDigests), or null; the XSLTs it was asked about.
    String translationStale;
    // Where set, a translation's staleness is judged by the digests kept with it, as StroomBuildFacts judges it.
    InputDigests inputs;
    final List<String> translationsJudged = new ArrayList<>();
    Map<String, List<Long>> unmapped = new LinkedHashMap<>();
    // Whether the source is catalogued (catalogued unless a test says not).
    boolean catalogued = true;
    // Whether its confirmed catalogue keeps no event type and waits for the user to agree to go on with it.
    boolean awaitingGoOn;
    Map<String, Object> survey;
    // Each feed's own survey state, by the feed's name, for a build of several feeds (none: `survey` for every doc).
    Map<String, Map<String, Object>> surveysByFeed = new LinkedHashMap<>();
    // Whether the build's survey samples open its processing: unknown (the survey's saturation tells it) unless set.
    SampleGate.Verdict sampleVerdict = SampleGate.Verdict.UNKNOWN;
    // The feeds the build is for, when they differ from `sources` (null: `sources`).
    List<String> buildSources;
    // Whether the user confirmed how a build of several feeds' surveys differ (compare_feeds).
    boolean feedsCompared;
    // The feeds, where the user chose one index per feed.
    List<String> indexPerFeed = List.of();
    // The index each indexing pipeline writes to, by its UUID.
    Map<String, String> indexNames = new LinkedHashMap<>();
    // The build whose own registry holds the scope it chose, or null.
    String scopeRecordedBy;
    List<String> checks = List.of();
    // The documents the last buildChecks was given.
    List<Map<String, Object>> checkedDocs = List.of();
    String keptXslt;
    // Whether the tools built a pipeline's translation, as the start question tells it (a generated mapping kept, or
    // the XSLT tagged generated); null follows keptXslt. Only the fallback for translationKeepsGeneratedMapping.
    Boolean translationBuiltByTools;
    // Whether a pipeline's translation keeps a mapping it was generated from; null follows translationBuiltByTools.
    Boolean translationKeepsGeneratedMapping;
    List<Map<String, Object>> filters = List.of();
    Map<String, Map<String, Object>> destinations = new LinkedHashMap<>();
    String agreementProblem;
    Map<String, String> names = new LinkedHashMap<>();
    List<Map<String, Object>> translating = List.of();
    // The pipeline already translating what the build is to, and how the user chose to start (none by default).
    Map<String, Object> existing;
    Map<String, Object> startFrom;
    // The indexing choices recorded with the build (none by default).
    Map<String, Object> indexingChoices = Map.of();
    // The build's index plan and whether it is confirmed (none by default).
    Map<String, Object> indexPlanState;
    Map<String, Object> joinedGroupIndexing;
    // The copied XSLT rebuild_mapping couldn't read back (none by default).
    Map<String, Object> readBackFailed;
    Set<String> keptAtPromotion = Set.of();
    List<String> columns = List.of();
    Function<String, Map<String, Object>> profiler = text -> profileOf("json lines");
    // Each stream's head, as the build's sample streams are read.
    Function<Long, String> heads = streamId -> "head of " + streamId;
    // The sentinel each field separator is read as, as the build's record keeps them (none by default).
    Map<Integer, Integer> separatorSentinels = Map.of();
    Map<String, Map<Integer, Integer>> separatorSentinelsByFeed = Map.of();
    RuntimeException docsFail;
    // Each feed whose survey read nothing, with why, as the build's record keeps them.
    Map<String, String> unreadableSurveys = new LinkedHashMap<>();

    /// @return A build's document, as the plan lists them.
    static Map<String, Object> doc(final String type, final String uuid, final String name, final Object... extra) {
        final Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", type);
        doc.put("uuid", uuid);
        doc.put("name", name);
        doc.put("path", "b");
        doc.put("working_copy_of", null);
        doc.put("version_of", null);
        for (int i = 0; i + 1 < extra.length; i += 2) {
            doc.put(String.valueOf(extra[i]), extra[i + 1]);
        }
        return doc;
    }

    /// @return A profile of the format, as the profiler gives one.
    static Map<String, Object> profileOf(final String format) {
        final Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("format", format);
        profile.put("suggested_parser", BuildPlan.PARSER_FOR_FORMAT.getOrDefault(format, List.of("DSParser"))
                .getFirst());
        return profile;
    }

    static KeptMapping.Kept kept(final String kind, final Map<String, Object> payload) {
        return new KeptMapping.Kept(kind, payload);
    }

    @Override
    public boolean catalogued(final List<Map<String, Object>> docs) {
        return catalogued;
    }

    @Override
    public boolean awaitingGoOn(final String build, final List<Map<String, Object>> docs) {
        return awaitingGoOn;
    }

    @Override
    public Optional<String> catalogueStale(final String build) {
        return Optional.ofNullable(catalogueStale);
    }

    @Override
    public Optional<String> documentedUnsettled(final String build, final List<Map<String, Object>> docs) {
        return Optional.ofNullable(documentedUnsettled);
    }

    @Override
    public List<Long> documentedStreams(final String build, final List<Map<String, Object>> docs) {
        return documentedStreams;
    }

    @Override
    public Optional<String> translationStale(final String build, final List<String> xsltUuids) {
        translationsJudged.addAll(xsltUuids);
        if (inputs != null) {
            // Judged as StroomBuildFacts judges it: by the digests kept with each translation.
            return xsltUuids.stream()
                    .flatMap(uuid -> inputs.changed(build, InputDigests.translation(uuid), null).stream()
                            .map(changed -> "The translation XSLT " + uuid + " was saved before " + changed.said()))
                    .findFirst();
        }
        return Optional.ofNullable(translationStale);
    }

    @Override
    public Map<String, String> unreadableSurveys(final String build) {
        return Map.copyOf(unreadableSurveys);
    }

    @Override
    public List<Map<String, Object>> buildDocs(final String build) {
        if (docsFail != null) {
            throw docsFail;
        }
        return docs;
    }

    @Override
    public Map<String, List<Map<String, Object>>> sampleStreams(final String build,
                                                               final List<Map<String, Object>> buildDocs) {
        final Map<String, List<Map<String, Object>>> streams = new LinkedHashMap<>();
        if (!ownRaw.isEmpty()) {
            streams.put("Raw Events", ownRaw.stream().map(id -> {
                final Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("id", id);
                meta.put("feed", "F");
                meta.put("createMs", id);
                return meta;
            }).toList());
        }
        if (!ownRawReference.isEmpty()) {
            streams.put("Raw Reference", ownRawReference.stream().map(id -> {
                final Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("id", id);
                meta.put("feed", "REF");
                meta.put("createMs", id);
                return meta;
            }).toList());
        }
        return streams;
    }

    @Override
    public String streamHead(final long streamId) {
        return heads.apply(streamId);
    }

    @Override
    public Map<Integer, Integer> separatorSentinels(final String build) {
        return separatorSentinels;
    }

    @Override
    public Map<String, Map<Integer, Integer>> separatorSentinelsByFeed(final String build) {
        return separatorSentinelsByFeed;
    }

    @Override
    public Map<String, Object> profile(final String text) {
        return profiler.apply(text);
    }

    @Override
    public Optional<KeptMapping.Kept> xsltMapping(final String xsltUuid) {
        return Optional.ofNullable(mappings.get(xsltUuid));
    }

    @Override
    public PipelineShapes.Shape pipelineShape(final String pipelineUuid) {
        final String stage = stages.get(pipelineUuid);
        if (stage == null) {
            throw new PipelineUnreadableException("no such pipeline " + pipelineUuid);
        }
        return new PipelineShapes.Shape(stage, null, List.of(), parsers.get(pipelineUuid), List.of(), List.of(),
                List.of(), Map.of());
    }

    @Override
    public List<String> openSlots(final String pipelineUuid) {
        return List.of();
    }

    @Override
    public boolean scopeRecorded(final String build, final List<String> feeds) {
        return build != null && build.equals(scopeRecordedBy) && !feeds.isEmpty();
    }

    @Override
    public boolean steppedClean(final Map<String, Object> pipeline) {
        return stepped;
    }

    @Override
    public boolean verified(final Map<String, Object> pipeline) {
        return verified;
    }

    @Override
    public List<Long> indexedStreams(final Map<String, Object> pipeline) {
        return indexedStreams;
    }

    @Override
    public Set<Long> goneStreams(final Collection<Long> streamIds) {
        return streamIds.stream()
                .filter(goneStreams::contains)
                .collect(Collectors.toSet());
    }

    @Override
    public boolean validated(final Map<String, Object> pipeline) {
        return validated;
    }

    @Override
    public Set<String> skippedStages(final String build) {
        return Set.copyOf(skippedStages.getOrDefault(build, Set.of()));
    }

    @Override
    public void rememberSkippedStage(final String build, final String stage) {
        skippedStages.computeIfAbsent(build, ignored -> new TreeSet<>()).add(stage);
    }

    @Override
    public Optional<List<Long>> checkFailed(final Map<String, Object> pipeline) {
        return Optional.ofNullable(checkFailed);
    }

    @Override
    public Optional<String> docName(final String type, final String uuid) {
        return Optional.of(names.getOrDefault(uuid, uuid));
    }

    @Override
    public EventsStreams eventsStreams(final Map<String, Object> feed, final List<String> translations) {
        return new EventsStreams(events, eventsLeftOut, staleRaw);
    }

    @Override
    public Map<String, List<Long>> unmappedFields(final List<Long> events, final List<String> translations) {
        return unmapped;
    }

    @Override
    public Optional<Map<String, Object>> elasticDestination(final String pipelineUuid) {
        return Optional.ofNullable(destinations.get(pipelineUuid));
    }

    @Override
    public Optional<String> agreementProblem(final String pipelineUuid, final Map<String, Object> destination) {
        return Optional.ofNullable(agreementProblem);
    }

    @Override
    public List<String> buildChecks(final List<Map<String, Object>> buildDocs) {
        checkedDocs = List.copyOf(buildDocs);
        return checks;
    }

    @Override
    public List<String> sourceFeeds(final String build, final List<Map<String, Object>> buildDocs) {
        return sources;
    }

    @Override
    public SampleGate.Verdict sampleVerdict(final String build,
                                            final List<String> feeds,
                                            final List<Map<String, Object>> surveys) {
        return sampleVerdict;
    }

    @Override
    public Optional<Map<String, Object>> surveyState(final List<Map<String, Object>> surveys) {
        if (surveysByFeed.isEmpty()) {
            return Optional.ofNullable(survey);
        }
        final List<Map<String, Object>> states = surveys.stream()
                .map(doc -> String.valueOf(doc.get("name")))
                .map(name -> surveysByFeed.get(name.substring(0, name.length() - StroomBuildFacts.SURVEY.length())))
                .filter(Objects::nonNull)
                .toList();
        if (states.isEmpty()) {
            return Optional.empty();
        }
        // As the docs' states combine: covered only when each is.
        final Map<String, Object> combined = new LinkedHashMap<>(states.getFirst());
        combined.put("saturated", states.stream().allMatch(state -> Boolean.TRUE.equals(state.get("saturated"))));
        return Optional.of(combined);
    }

    @Override
    public List<String> indexPerFeed(final String build) {
        return indexPerFeed;
    }

    @Override
    public Optional<String> indexNameOf(final String pipelineUuid) {
        return Optional.ofNullable(indexNames.get(pipelineUuid));
    }

    @Override
    public boolean feedsCompared(final String build, final List<Map<String, Object>> buildDocs) {
        return feedsCompared;
    }

    @Override
    public List<String> buildSourceFeeds(final String build, final List<Map<String, Object>> buildDocs) {
        return buildSources == null
                ? sources
                : buildSources;
    }

    @Override
    public List<Map<String, Object>> processingFilters(final String pipelineUuid) {
        return filters;
    }

    @Override
    public List<String> suggestedColumns(final String pipelineUuid) {
        return columns;
    }

    @Override
    public Optional<String> keptXsltUuid(final String pipelineUuid) {
        return Optional.ofNullable(keptXslt);
    }

    @Override
    public boolean translationKeepsGeneratedMapping(final String pipelineUuid) {
        if (translationKeepsGeneratedMapping != null) {
            return translationKeepsGeneratedMapping;
        }
        return translationBuiltByTools == null
                ? keptXslt != null
                : translationBuiltByTools;
    }

    @Override
    public List<Map<String, Object>> translating(final List<String> feeds) {
        return translating;
    }

    @Override
    public Optional<String> kind(final String build) {
        return Optional.ofNullable(kind);
    }

    @Override
    public List<Long> referenceStreams(final String feed) {
        return referenceStreams.getOrDefault(feed, List.of());
    }

    @Override
    public List<String> referencedFeeds(final String pipelineUuid) {
        return referencedFeeds.getOrDefault(pipelineUuid, List.of());
    }

    @Override
    public Optional<Map<String, Object>> existingTranslation(final String build, final List<String> sources) {
        return Optional.ofNullable(existing);
    }

    @Override
    public Optional<Map<String, Object>> startFrom(final String build) {
        return Optional.ofNullable(startFrom);
    }

    @Override
    public Map<String, Object> indexingChoices(final String build) {
        return indexingChoices;
    }

    @Override
    public Optional<Map<String, Object>> indexPlanState(final String build) {
        return Optional.ofNullable(indexPlanState);
    }

    @Override
    public Optional<Map<String, Object>> joinedGroupIndexing(final String build) {
        return Optional.ofNullable(joinedGroupIndexing);
    }

    @Override
    public Optional<Map<String, Object>> readBackFailed(final String build) {
        return Optional.ofNullable(readBackFailed);
    }

    @Override
    public Set<String> keptAtPromotion(final String build) {
        return keptAtPromotion;
    }
}
