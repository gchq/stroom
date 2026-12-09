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
import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.CatalogueSample;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.draft.PairMatches;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.Extraction;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.processing.TranslationInputText;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SampleTexts;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/// How [CatalogueEventTypesTool] reads the scope's records, as processing will: the sample streams, the Data
/// Splitter and the reading (the build's latest mapping's, or the one a call gives) the catalogue is checked with.
class CatalogueReading {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CatalogueReading.class);

    private static final int MAX_SAMPLE_STREAMS = 5;
    // The most checks kept with a reading: the catalogue as it was, as proposed, and a few re-sends.
    private static final int MOST_CHECKS_KEPT = 8;
    // The keys of a translation mapping that say how a record is read (not how it is translated): what the conditions
    // are evaluated over.
    static final List<String> READING_KEYS = List.of("input", "root", "record", "xml_namespace", "json_layout",
            "json_fields", "xml_fields", "columns", "pairs", "extract", "nil_values", "for_each");
    // A rule for a reading parsed as a mapping, which needs one: never evaluated.
    private static final Map<String, Object> READING_RULE = Map.of("name", "reading", "fields",
            List.of(Map.of("path", "EventDetail/TypeId", "value", "Reading")));

    // Said of records read at a translation's input, as read_with.
    private static final String READ_AT_INPUT = "the translation's input (the pre-processor's output), stepped through "
                                                + "the pipeline described in place";

    private final SampleStreamTexts sampleStreamTexts;
    private final BuildPlan plan;
    private final TranslationBuilds builds;
    private final Provider<BuildRecords> buildRecords;
    // Reads a build's records at its translation's input; none in tests that make the tool themselves.
    private Provider<TranslationInputs> inputs;
    // The readings kept for the calls after: the tool's own, unless the shared ones are set.
    private CatalogueReadings readings = new CatalogueReadings();

    /// @param sampleStreamTexts Reads the sample streams.
    /// @param plan              The build's plan: its sample streams.
    /// @param builds            The builds: the streams their surveys read, their scopes, saved Data Splitters and
    ///                          latest mappings.
    /// @param buildRecords      The build records: the user's choice for long JSON string values, which sets where
    ///                          processing cuts them ([LongValues#cutLength]).
    CatalogueReading(final SampleStreamTexts sampleStreamTexts,
                     final BuildPlan plan,
                     final TranslationBuilds builds,
                     final Provider<BuildRecords> buildRecords) {
        this.sampleStreamTexts = sampleStreamTexts;
        this.plan = plan;
        this.builds = builds;
        this.buildRecords = buildRecords;
    }

    /// @param inputs Reads a build's records at its translation's input (a pipeline described in place whose
    ///               translation a pre-processor feeds).
    void setTranslationInputs(final Provider<TranslationInputs> inputs) {
        this.inputs = inputs;
    }

    /// @param readings The readings kept for the calls after, shared by every call.
    void setReadings(final CatalogueReadings readings) {
        this.readings = readings;
    }

    /// The scope's records, read as processing will: the build's sample streams (or those given, or those the
    /// catalogue was last checked against), only the scope's source types, with the build's saved Data Splitter
    /// unless one is given, and as the build's latest mapping reads them ([#readingOf]).
    ///
    /// @param calling     The call, and what it works on.
    /// @param splitterArg The call's splitter argument exactly as given, or null.
    /// @return The records.
    Records read(final CatalogueEventTypesTool.Calling calling, final String splitterArg) {
        final List<Long> given = StartOnboardingTool.streamIds(calling.call(), CatalogueEventTypesTool.STREAM_IDS_ARG);
        final List<Map<String, Object>> states = calling.build() == null
                ? List.of()
                : builds.surveyStatesInBuild(calling.build());
        final SampleCover.Costs costs = sampleStreamTexts.costs();
        final List<Long> streams;
        String streamsCut = null;
        SampleCover.Read cover = null;
        if (!given.isEmpty()) {
            // Those holding the survey's kinds of event first, then the rest as given, within the catalogue's reading
            // budget (decided by the user 2026-12-03); those past it said, the kinds only they hold read from their
            // survey examples.
            cover = SampleCover.within(states, given, costs);
            streams = cover.streams();
            streamsCut = cover.leftOutSaid();
        } else {
            // The build's recorded sample, which the translation is checked on too: for a survey of the feed, the
            // fewest of its streams holding its kinds of event within the budget.
            final RecordedSample.Picked picked = RecordedSample.picked(calling.notesNow(), plan, builds,
                    calling.build(), MAX_SAMPLE_STREAMS, () -> costs);
            streams = picked.streams();
            cover = picked.cover();
            if (cover == null && !states.isEmpty() && !streams.isEmpty()) {
                // Streams kept (or the build's own): the survey's kinds of event they don't hold read from their
                // examples.
                cover = SampleCover.over(states, streams, null, false, List.of(), location -> true);
            }
        }
        if (streams.isEmpty()) {
            throw new ToolRefusal("No sample streams: upload the samples first, or give stream_ids");
        }
        // A pipeline described in place whose translation a pre-processor feeds: its records read where the
        // translation reads them (decided with the user 2026-11-25), stepped; else the streams as they are.
        final Optional<TranslationInputs.At> at = inputs == null
                ? Optional.empty()
                : inputs.get().forBuild(calling.build());
        final Optional<SourceTypeScope> scope = builds.scope(calling.build());
        SplitterSpec splitter = BuildTranslationXsltTool.Request.splitter(splitterArg);
        String readWith = null;
        String savedSplitter = null;
        if (splitter == null && at.isEmpty()) {
            // The build's saved Data Splitter, where it has one (seen in chat 163: called without splitter, the
            // records read with a spec inferred afresh each time).
            final Optional<Map.Entry<String, String>> saved = builds.dataSplitter(calling.build(), null);
            if (saved.isPresent()) {
                splitter = SplitterSpec.ofConverter(saved.get().getValue());
                readWith = saved.get().getKey();
                savedSplitter = saved.get().getValue();
            }
        }
        final Object givenReading = AbstractBuiltInTool.argsMap(calling.call())
                .get(CatalogueEventTypesTool.READING_ARG);
        final Map<String, Object> keptReading = JsonValues.map(CatalogueEventTypesTool.confirming(calling.notesNow())
                .get(CatalogueEventTypesTool.READING));
        // The latest mapping's reading too where none is given: a kept one that can't be read falls back to it.
        final Optional<Map<String, Object>> latest = givenReading == null
                ? builds.latestMapping(calling.context(), calling.build()).map(CatalogueReading::readingKeys)
                : Optional.empty();
        final Map<Integer, String> columnNames = SourceNotes.columnNames(calling.notesNow());
        final int cutLength = cutLength(calling.build());
        // Everything the reading is derived from but the records read: the same, with the same records, the reading
        // kept from an earlier call is used.
        final List<Object> key = new ArrayList<>(Arrays.asList(calling.build(), splitterArg, savedSplitter,
                calling.source(), columnNames, cutLength, givenReading, keptReading, latest.orElse(null),
                at.isPresent()));
        final SplitterSpec readBy = splitter;
        final Sampled sampled;
        if (at.isPresent()) {
            // Stepped: keyed on the texts stepping gave, as a pre-processor's change shows only in them.
            final SampleStreamTexts.Texts texts = translationInputs(calling, at.get(), streams);
            final SampleStreamTexts.Scoped scoped = scope.map(found -> sampleStreamTexts.scoped(texts, found))
                    .orElse(null);
            final Map<String, String> samples = scoped == null
                    ? texts.texts()
                    : scoped.texts().texts();
            key.add(samples);
            final SampleCover.Read said = cover;
            sampled = readings.reading(key, () -> {
                final Derived derived = derive(calling, samples, readBy, cutLength, columnNames);
                return new Sampled(derived, said, scoped == null
                        ? null
                        : scoped.said(), characters(samples, texts), SurveyKindCounts.of(states).commoner(
                        derived.evidenceRecords(), calling.catalogue().scope().sourceTypeField()));
            }, Sampled::characters);
        } else {
            // Keyed before anything is read (seen in a timed reproduction, 2026-12-07: keyed on the texts read, a
            // call that found its reading kept had already spent some 100 s reading the records again): on what
            // decides the records read ([#sampleKey]).
            sampleStreamTexts.requireViewData();
            key.add(sampleKey(calling, states, streams, cover, scope, costs));
            final SampleCover.Read picked = cover;
            sampled = readings.reading(key, () -> readSample(calling, states, streams, picked, scope, costs,
                    new Deriving(readBy, cutLength, columnNames)), Sampled::characters);
        }
        final Derived derived = sampled.derived();
        // What the cover read said as this call picked it: its budget, and whether the budget held more streams (a
        // reading kept from a call that picked the same streams another way reads the same records).
        final Map<String, Object> sampleSaid = sampled.cover() == null || cover == null
                ? null
                : sampled.cover().withBudget(cover.budget(), cover.full()).said();
        return new Records(streams, at.isPresent()
                ? READ_AT_INPUT
                : readWith == null
                        ? null
                        : "the build's Data Splitter '" + readWith + "'", derived.draft(),
                derived.sample().withFreshMatches(), derived.splitter(), sampled.scopeSaid(), derived.evidenceRecords(),
                derived.given(), streamsCut, derived.checks(), sampleSaid, sampled.commoner(),
                new Progress(calling.context()));
    }

    // What decides the records a call reads from the sample streams, but for how they are then read: the user and
    // the reading's limits, the streams and their status (a stream still being written to reads differently once it
    // is done), the cover and the survey it was taken over (which kinds of event the streams hold, and their
    // examples), the records the documented search joined, the scope and the catalogue's reading budget.
    private List<Object> sampleKey(final CatalogueEventTypesTool.Calling calling,
                                   final List<Map<String, Object>> states,
                                   final List<Long> streams,
                                   final SampleCover.Read cover,
                                   final Optional<SourceTypeScope> scope,
                                   final SampleCover.Costs costs) {
        // The cover by what it reads (its streams, its examples, the streams given left out), not by what it says of
        // the budget: the catalogue's own streams, once kept, read the same records as the survey's cover that picked
        // them (seen in the timed reproduction: a listing after the first proposals read everything again).
        final List<Object> covered = cover == null
                ? null
                : Arrays.asList(cover.streams(), cover.examples(), cover.leftOut());
        return Arrays.asList(sampleStreamTexts.readingKey(streams), covered, digest(states),
                DocumentedTypes.joined(calling.notesNow()), scope.map(found -> Arrays.asList(found.build(),
                        found.field(), found.rows(), found.names())).orElse(null), costs == null
                        ? null
                        : costs.budget());
    }

    // The scope's records read from the sample streams, the survey's kinds of event they don't hold from their
    // examples, and the documented search's records, through the scope; and the reading derived from them.
    private Sampled readSample(final CatalogueEventTypesTool.Calling calling,
                               final List<Map<String, Object>> states,
                               final List<Long> streams,
                               final SampleCover.Read picked,
                               final Optional<SourceTypeScope> scope,
                               final SampleCover.Costs costs,
                               final Deriving deriving) {
        final Progress progress = new Progress(calling.context());
        SampleCover.Read cover = picked;
        final SampleStreamTexts.Texts read = progress.whileWorking("Reading " + thousands(streams.size())
                                                                   + " sample stream(s)", () -> sampleStreamTexts
                .read(streams));
        // The survey's kinds of event the streams hold only past what was read of them: read from their
        // examples too (review #12, 2026-12-04).
        final PartCounts counts = new PartCounts(CatalogueReading::recordCount);
        if (cover != null) {
            final SampleCover.Read before = cover;
            cover = progress.whileWorking("Placing the survey's kinds of event in " + thousands(read.texts()
                    .size()) + " parts", () -> SampleCover.after(states, before, readAt(read, counts)));
        }
        // The records the documented search found of documented event types in the build's scope join the
        // sample (decided by the user, 2026-12-05).
        final Covered covered = withExamples(read, cover, costs, progress::nowAndThen);
        cover = covered.cover();
        final SampleStreamTexts.Texts texts = withDocumented(covered.texts(), calling.notesNow(), counts);
        final ScopedReading first = scopedReading(calling, texts, scope, deriving, progress);
        // The kind values far commoner in the survey than in what was read (decided by the user, 2026-12-09): their
        // shapes' survey examples read too, within what the examples' budget has left, and the reading derived again
        // with them.
        final SurveyKindCounts surveyed = SurveyKindCounts.of(states);
        final SurveyKindCounts.Commoner commoner = surveyed.commoner(first.derived().evidenceRecords(),
                calling.catalogue().scope().sourceTypeField());
        final Set<List<Long>> readAlready = new HashSet<>(DocumentedTypes.joined(calling.notesNow()));
        if (cover != null) {
            cover.examples().forEach((stream, parts) -> parts.forEach((part, records) -> records.forEach(record ->
                    readAlready.add(List.of(stream, (long) part, record)))));
        }
        final Predicate<List<Long>> inRead = readAt(read, counts);
        final SampleCover.Read more = commoner.isEmpty() || cover == null
                ? null
                : SampleCover.commoner(states, surveyed.shapesOf(commoner), location -> readAlready.contains(location)
                                                                                        || inRead.test(location));
        if (more == null || more.examples().isEmpty()) {
            return new Sampled(first.derived(), cover, first.scopeSaid(), first.characters(), commoner);
        }
        final long left = costs == null
                ? Long.MAX_VALUE
                : Math.max(0L, costs.budget() - covered.examplesRead());
        final SampleStreamTexts.Examples examples = sampleStreamTexts.readExamples(more.examples(),
                more.examplesInOrder(), left, progress::nowAndThen);
        if (examples == null || examples.texts().texts().isEmpty()) {
            return new Sampled(first.derived(), cover, first.scopeSaid(), first.characters(), commoner);
        }
        final Set<List<Long>> cutAt = Set.copyOf(examples.cutAt());
        final int shapesRead = (int) more.exampleShapes().stream()
                .filter(shape -> !cutAt.containsAll(shape.locations()))
                .count();
        final SampleStreamTexts.Texts withMore = joined(texts, examples.texts(), "a kind of event commoner in the "
                                                                                 + "survey");
        final ScopedReading again = scopedReading(calling, withMore, scope, deriving, progress);
        return new Sampled(again.derived(), cover.withCommoner(shapesRead), again.scopeSaid(), again.characters(),
                commoner);
    }

    // The scope's records derived from the texts read: the reading, what the scope left out, and the characters.
    private ScopedReading scopedReading(final CatalogueEventTypesTool.Calling calling,
                                        final SampleStreamTexts.Texts texts,
                                        final Optional<SourceTypeScope> scope,
                                        final Deriving deriving,
                                        final Progress progress) {
        final SampleStreamTexts.Scoped scoped = scope.map(found -> sampleStreamTexts.scoped(texts, found))
                .orElse(null);
        final Map<String, String> samples = scoped == null
                ? texts.texts()
                : scoped.texts().texts();
        final Derived derived = progress.whileWorking("Reading the sample's records as processing will",
                () -> derive(calling, samples, deriving.splitter(), deriving.cutLength(), deriving.columnNames()));
        return new ScopedReading(derived, scoped == null
                ? null
                : scoped.said(), characters(samples, texts));
    }

    // The texts with more records read joined, each where it is: a record in a stream of one part read in part is
    // kept under the part's own name; one in a part of several read in part can't be told apart from it, and is said.
    private static SampleStreamTexts.Texts joined(final SampleStreamTexts.Texts texts,
                                                  final SampleStreamTexts.Texts more,
                                                  final String what) {
        final Map<String, String> all = new LinkedHashMap<>(texts.texts());
        final List<String> notesSaid = new ArrayList<>(texts.notes());
        notesSaid.addAll(more.notes());
        more.texts().forEach((name, text) -> {
            if (!all.containsKey(name)) {
                all.put(name, text);
            } else if (SampleStreamTexts.partOf(name).filter(part -> name.equals("stream " + part.stream()))
                    .isPresent() && !all.containsKey(name + " part 0")) {
                all.put(name + " part 0", text);
            } else {
                notesSaid.add(name + ": " + what + "'s record found further in than the sample read of it isn't "
                              + "read with it");
            }
        });
        return new SampleStreamTexts.Texts(all, notesSaid, texts.cut(), texts.skipped());
    }

    private static String thousands(final long number) {
        return String.format(Locale.ROOT, "%,d", number);
    }

    // The characters of the scope's texts a reading is derived from, by which the readings kept are bounded; more
    // than any bound where the call's time cut what was read short, so it is read again by the next call.
    private static long characters(final Map<String, String> samples, final SampleStreamTexts.Texts texts) {
        if (SampleStreamTexts.timedOut(texts)) {
            return Long.MAX_VALUE;
        }
        return samples.values().stream().mapToLong(String::length).sum();
    }

    // A digest of a value as JSON: a key part as long as the survey states is kept as its digest.
    private static String digest(final Object value) {
        try {
            final byte[] hash = MessageDigest.getInstance("SHA-256").digest(ToolJson.dumpsCompact(value)
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /// Whether a survey's location (stream, part, record) is within what was read of its stream: its part read (a
    /// stream of one part by its name alone), whole, or holding that many records from its start.
    ///
    /// @param read The streams' texts, as read.
    /// @return The test of a location.
    static Predicate<List<Long>> readAt(final SampleStreamTexts.Texts read) {
        return readAt(read, new PartCounts(CatalogueReading::recordCount));
    }

    /// As [#readAt(SampleStreamTexts.Texts)], each part read in part counted at most once for every test made
    /// with the counts given (seen in a timed reproduction, 2026-12-07: a part was split again for each location the
    /// tests before hadn't reached, 2,690 splits of a 1 MB part in one call, 63% of its time).
    ///
    /// @param read   The streams' texts, as read.
    /// @param counts The records of the parts read in part, counted once a call.
    /// @return The test of a location.
    static Predicate<List<Long>> readAt(final SampleStreamTexts.Texts read, final PartCounts counts) {
        final Map<List<Long>, String> parts = new HashMap<>();
        read.texts().forEach((name, text) -> SampleStreamTexts.partOf(name).ifPresent(part ->
                parts.put(List.of(part.stream(), (long) part.part()), text)));
        final Set<List<Long>> cut = new HashSet<>();
        read.cut().forEach(part -> cut.add(List.of(part.stream(), (long) part.part())));
        read.skipped().forEach(skipped -> SampleStreamTexts.partOf(skipped.name()).ifPresent(part ->
                cut.add(List.of(part.stream(), (long) part.part()))));
        return location -> {
            final List<Long> part = location.subList(0, 2);
            final String text = parts.get(part);
            if (text == null) {
                return false;
            }
            if (!cut.contains(part)) {
                return true;
            }
            return counts.count(text) > location.get(2);
        };
    }

    // The records of a text read, all of them; none where it can't be split.
    private static int recordCount(final String text) {
        try {
            return RecordSplitter.split(text, Integer.MAX_VALUE - 1, false).records().size();
        } catch (final RuntimeException e) {
            LOGGER.debug("A part read can't be split to count its records: {}", e.getMessage());
            return 0;
        }
    }

    // The streams' texts, and the examples' records of the kinds of event they don't hold (SampleCover.Read), no
    // more of them than the catalogue's reading budget holds; the cover with how many it left out.
    private Covered withExamples(final SampleStreamTexts.Texts texts,
                                 final SampleCover.Read cover,
                                 final SampleCover.Costs costs,
                                 final Consumer<String> progress) {
        if (cover == null || cover.examples().isEmpty()) {
            return new Covered(texts, cover, 0L);
        }
        final SampleStreamTexts.Examples read = sampleStreamTexts.readExamples(cover.examples(),
                cover.examplesInOrder(), costs == null
                        ? Long.MAX_VALUE
                        : costs.budget(), progress);
        final SampleStreamTexts.Texts examples = read == null
                ? null
                : read.texts();
        final SampleCover.Read said = read == null || read.cut() == 0
                ? cover
                : cover.withExamplesCut(read.cutAt());
        if (examples == null || examples.texts().isEmpty() && examples.notes().isEmpty()) {
            return new Covered(texts, said, 0L);
        }
        final Map<String, String> all = new LinkedHashMap<>(texts.texts());
        examples.texts().forEach(all::putIfAbsent);
        final List<String> notes = new ArrayList<>(texts.notes());
        notes.addAll(examples.notes());
        return new Covered(new SampleStreamTexts.Texts(all, notes, texts.cut(), texts.skipped()), said,
                examples.texts().values().stream().mapToLong(String::length).sum());
    }

    // The texts with the records the documented search found of documented event types in the build's scope
    // (DocumentedTypes#joined), each read where it is; those within what was read of their streams already there.
    // A record in a stream of one part read in part is kept under the part's own name; one in a part of several read
    // in part can't be told apart from it, and is said.
    private SampleStreamTexts.Texts withDocumented(final SampleStreamTexts.Texts texts,
                                                   final Map<String, Object> notes,
                                                   final PartCounts counts) {
        final List<List<Long>> located = DocumentedTypes.joined(notes);
        if (located.isEmpty()) {
            return texts;
        }
        final Predicate<List<Long>> readAlready = readAt(texts, counts);
        final Map<Long, Map<Integer, Set<Long>>> toRead = new LinkedHashMap<>();
        for (final List<Long> at : located) {
            if (!readAlready.test(at)) {
                toRead.computeIfAbsent(at.get(0), stream -> new LinkedHashMap<>())
                        .computeIfAbsent(at.get(1).intValue(), part -> new TreeSet<>())
                        .add(at.get(2));
            }
        }
        if (toRead.isEmpty()) {
            return texts;
        }
        final SampleStreamTexts.Texts records = sampleStreamTexts.readRecords(toRead);
        if (records == null || records.texts().isEmpty() && records.notes().isEmpty()) {
            return texts;
        }
        final Map<String, String> all = new LinkedHashMap<>(texts.texts());
        final List<String> notesSaid = new ArrayList<>(texts.notes());
        notesSaid.addAll(records.notes());
        records.texts().forEach((name, text) -> {
            if (!all.containsKey(name)) {
                all.put(name, text);
            } else if (SampleStreamTexts.partOf(name).filter(part -> name.equals("stream " + part.stream()))
                    .isPresent()) {
                all.putIfAbsent(name + " part 0", text);
            } else {
                notesSaid.add(name + ": a documented event type's record found further in than the sample read "
                              + "of it isn't read with it");
            }
        });
        return new SampleStreamTexts.Texts(all, notesSaid, texts.cut(), texts.skipped());
    }

    // The scope's records derived from its texts: the draft, the records as processing reads them, and those listed
    // with their held fields. The texts are split once, for the draft and the evidence both.
    private Derived derive(final CatalogueEventTypesTool.Calling calling,
                           final Map<String, String> samples,
                           final SplitterSpec splitter,
                           final int cutLength,
                           final Map<Integer, String> columnNames) {
        final List<Object> sampleTexts = List.copyOf(samples.values());
        // The pair regexes run once a text for the whole call: the draft's pairs, the check's records and those
        // listed with their held fields are each read from the same texts (seen in eval case 36 on Haiku: 60 pair
        // regexes over 1,000 records three times, some 70% of a call).
        final PairMatches matches = PairMatches.create();
        // The streams' texts as they are, by name (seen in user testing, 2026-11-30: taken for a model's, a JSON
        // line holding an escaped stack trace was unescaped and refused as not JSON, naming no stream).
        final DraftMapping.Records split = DraftMapping.records(samples, splitter);
        // Columns read by position named as the translation's draft names them: from the notes' column list.
        final Map<String, Object> draft = DraftMapping.draft(SampleTexts.asNamedSamples(SampleTexts.asRead(samples),
                null), split, calling.source(), null, null, null, null, matches, columnNames);
        final Map<String, Object> mapping = NullSafe.map(JsonValues.map(draft.get("mapping")));
        final Optional<Map<String, Object>> reading = readingOf(calling, mapping);
        final List<Map<String, Object>> raw = split.records();
        final String variantField = variantField(draft, raw);
        final SplitterSpec readBy = splitter == null
                ? inferred(draft)
                : splitter;
        final CatalogueSample sample = CatalogueSample.read(reading
                .map(CatalogueReading::parsedReading)
                .orElseGet(() -> reading(mapping)), sampleTexts, readBy, cutLength, variantField, matches);
        final Map<String, Object> given = AbstractBuiltInTool.argsMap(calling.call())
                .get(CatalogueEventTypesTool.READING_ARG) == null
                ? null
                : reading.orElse(null);
        return new Derived(draft, sample, readBy, HeldKindRecords.unpacked(raw, reading.orElse(mapping), matches),
                given,
                Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(final Map.Entry<String, CatalogueCheckResult> eldest) {
                        return size() > MOST_CHECKS_KEPT;
                    }
                }));
    }

    // Where processing cuts the build's JSON strings: past the longest where the user chose to keep them whole (the
    // parser's limit raised), else at the parser's default; a condition is checked against the records as cut there.
    private int cutLength(final String build) {
        return LongValues.cutLengthOrDefault(buildRecords, build);
    }

    // Each stream's records at the translation's input, a text a stream ([TranslationInputs]).
    private SampleStreamTexts.Texts translationInputs(final CatalogueEventTypesTool.Calling calling,
                                                      final TranslationInputs.At at,
                                                      final List<Long> streams) {
        final Map<Long, TranslationInputText.Text> stepped = inputs.get().texts(calling.context(), at, streams,
                Math.max(1, TranslationInputs.CATALOGUE_RECORDS / Math.max(1, streams.size())));
        if (stepped.isEmpty()) {
            throw new ToolRefusal("Stepping streams " + streams + " gave nothing at the translation's input: give "
                                  + "stream_ids of the pipeline's raw streams");
        }
        final Map<String, String> texts = new LinkedHashMap<>();
        stepped.forEach((stream, text) -> texts.put("stream " + stream, text.text()));
        return new SampleStreamTexts.Texts(texts, List.of("records read at the translation's input (a "
                                                          + "pre-processor's output), stepped through the pipeline"));
    }

    // How the records are read for the check, as the build will read them: the reading given (over the draft's own),
    // else the one an earlier call gave, else the build's latest mapping's (the one last sent for its translation,
    // else its draft this session, else the one kept with its XSLT) ([#keptElseLatest]); empty for the draft's own.
    // Seen in the reference eval: fields an extraction, pairs or held JSON gave were refused as "no record has the
    // field", the records read only as a fresh draft reads them.
    private Optional<Map<String, Object>> readingOf(final CatalogueEventTypesTool.Calling calling,
                                                    final Map<String, Object> draftMapping) {
        final Object given = AbstractBuiltInTool.argsMap(calling.call()).get(CatalogueEventTypesTool.READING_ARG);
        if (given != null) {
            if (!(given instanceof final Map<?, ?> keys)) {
                throw new ToolRefusal(CatalogueEventTypesTool.READING_ARG + " is an object of a mapping's reading "
                                      + "keys (" + String.join(", ", READING_KEYS) + ")");
            }
            final List<String> others = keys.keySet().stream()
                    .map(String::valueOf)
                    .filter(key -> !READING_KEYS.contains(key))
                    .toList();
            if (!others.isEmpty()) {
                throw new ToolRefusal(CatalogueEventTypesTool.READING_ARG + " takes only how a record is read ("
                                      + String.join(", ", READING_KEYS) + "), not " + String.join(", ", others));
            }
            final Map<String, Object> reading = readingKeys(draftMapping);
            keys.forEach((key, value) -> reading.put(String.valueOf(key), value));
            try {
                parsedReading(reading);
            } catch (final IllegalArgumentException e) {
                throw new ToolRefusal(CatalogueEventTypesTool.READING_ARG + " can't be read: " + e.getMessage());
            }
            return Optional.of(reading);
        }
        return keptElseLatest(calling.build(), JsonValues.map(CatalogueEventTypesTool.confirming(calling.notesNow())
                .get(CatalogueEventTypesTool.READING)), () -> builds.latestMapping(calling.context(), calling.build()));
    }

    /// How the build's catalogue reads its records when a call gives no reading: the reading an earlier call gave
    /// (kept in the source notes' confirmation), else the build's latest mapping's reading keys; empty for the
    /// draft's own. The reading given wins: it is the one the catalogue was told to read by, where a draft made
    /// before it may still read whole records (seen in eval case 69: the catalogue told to read each item of a
    /// batch, the calls after it read whole batches as an earlier draft did). One lookup, for catalogue_event_types
    /// and the draft that follows the catalogue ([TranslationBuilds#catalogueForEach]).
    ///
    /// @param build  The build, for the log.
    /// @param kept   The reading an earlier call gave, or null.
    /// @param latest The build's latest mapping ([TranslationBuilds#latestMapping]), asked for only when no reading
    ///               was kept.
    /// @return The reading; empty when neither can be read.
    static Optional<Map<String, Object>> keptElseLatest(final String build,
                                                        final Map<String, Object> kept,
                                                        final Supplier<Optional<Map<String, Object>>> latest) {
        if (kept != null) {
            try {
                parsedReading(kept);
                return Optional.of(kept);
            } catch (final IllegalArgumentException e) {
                LOGGER.debug(() -> LogUtil.message("The reading kept for {} can't be read: {}", build,
                        e.getMessage()));
            }
        }
        final Optional<Map<String, Object>> mapping = latest.get();
        if (mapping.isPresent()) {
            final Map<String, Object> reading = readingKeys(mapping.get());
            try {
                parsedReading(reading);
                return Optional.of(reading);
            } catch (final IllegalArgumentException e) {
                LOGGER.debug(() -> LogUtil.message("The latest mapping of {} can't be read, so the draft's reading is "
                                                   + "used: {}", build, e.getMessage()));
            }
        }
        return Optional.empty();
    }

    // A mapping's reading keys alone.
    private static Map<String, Object> readingKeys(final Map<String, Object> mapping) {
        final Map<String, Object> reading = new LinkedHashMap<>();
        READING_KEYS.forEach(key -> {
            if (mapping.get(key) != null) {
                reading.put(key, mapping.get(key));
            }
        });
        return reading;
    }

    // A reading as the mapping the conditions are evaluated by (its pairs read as extractions, as the translation
    // reads them).
    private static TranslationMapping parsedReading(final Map<String, Object> reading) {
        final Map<String, Object> json = new LinkedHashMap<>(reading);
        json.putIfAbsent("input", "data_splitter");
        json.put("events", List.of(READING_RULE));
        return TranslationMapping.parse(json);
    }

    // The Data Splitter the draft inferred for the records (a data_splitter input given none), or null.
    @SuppressWarnings("unchecked")
    private static SplitterSpec inferred(final Map<String, Object> draft) {
        if (draft.get("splitter") instanceof final Map<?, ?> spec) {
            try {
                return SplitterSpec.fromMap((Map<String, ?>) spec);
            } catch (final IllegalArgumentException e) {
                LOGGER.debug(() -> LogUtil.message("The draft's Data Splitter can't be read back: {}",
                        e.getMessage()));
            }
        }
        return null;
    }

    // A mapping the conditions are evaluated by: how the draft reads a record (its input, held fields, nil values
    // and extractions), its rules aside.
    private static TranslationMapping reading(final Map<String, Object> mapping) {
        final List<Extraction> extractions = Extraction.allOf(mapping, e -> LOGGER.debug(() -> LogUtil.message(
                "An extraction of the draft can't be read: {}", e.getMessage())));
        final String input = NullSafe.nonBlankStringElse(ToolText.str(mapping.getOrDefault("input", "")),
                "data_splitter");
        return CatalogueSample.reading(input, CatalogueEventTypesTool.text(mapping.get("record")),
                CatalogueEventTypesTool.text(mapping.get("xml_namespace")),
                JsonValues.strings(mapping.get("json_fields")), JsonValues.strings(mapping.get("xml_fields")),
                JsonValues.strings(mapping.get("columns")), JsonValues.strings(mapping.get("nil_values")),
                extractions);
    }

    // The field a record's line format (its variant) is written in, when the records are in several; else none.
    @SuppressWarnings("unchecked")
    private static String variantField(final Map<String, Object> draft, final List<Map<String, Object>> records) {
        if (draft.get("splitter") instanceof final Map<?, ?> spec) {
            try {
                final SplitterSpec read = SplitterSpec.fromMap((Map<String, ?>) spec);
                return NullSafe.isEmptyCollection(read.parts())
                        ? null
                        : read.variantField();
            } catch (final IllegalArgumentException e) {
                // The build's saved converter, whose spec the draft can't read back: its variant field where the
                // records have it.
                return records.stream().anyMatch(record -> record.containsKey(SplitterSpec.VARIANT))
                        ? SplitterSpec.VARIANT
                        : null;
            }
        }
        return null;
    }


    // --------------------------------------------------------------------------------


    /// The scope's records, as read for a call.
    ///
    /// @param streams         The sample streams read.
    /// @param readWith        What they were read with (the build's saved Data Splitter, or the translation's input),
    ///                        said; or null.
    /// @param draft           The draft made from them (its reading and its rules, the seed's).
    /// @param sample          The records as processing reads them, for the check.
    /// @param splitter        The Data Splitter a data_splitter input was read with (given, the build's saved one,
    ///                        or the draft's inferred), or null.
    /// @param scopeSaid       What the scope left out, or null without one.
    /// @param evidenceRecords The records as the draft reads them, the fields inside held values among them.
    /// @param given           The reading the call gave, or null.
    /// @param streamsCut      The stream_ids given past the catalogue's reading budget, said; or null.
    /// @param checks          The checks made over these records, by what each was of ([CatalogueEventTypesTool]),
    ///                        kept with the reading for the calls after.
    /// @param sampleSaid      The streams read, the survey's kinds of event they hold and those read from their
    ///                        examples ([SampleCover.Read#said()]), or null without a survey.
    /// @param commoner        The kind fields' values far commoner in the survey than in what was read, before
    ///                        their survey examples were read ([SurveyKindCounts]).
    /// @param progress        Tells the call's client how a long check is getting on.
    record Records(List<Long> streams,
                   String readWith,
                   Map<String, Object> draft,
                   CatalogueSample sample,
                   SplitterSpec splitter,
                   Map<String, Object> scopeSaid,
                   List<Map<String, Object>> evidenceRecords,
                   Map<String, Object> given,
                   String streamsCut,
                   Map<String, CatalogueCheckResult> checks,
                   Map<String, Object> sampleSaid,
                   SurveyKindCounts.Commoner commoner,
                   Progress progress) {

        /// The check kept with the reading for what it was of, else the one made now, kept: the client told that it
        /// is checking while it does (seen in a timed reproduction, 2026-12-07: a check of 1,930 records took some
        /// 10 s with nothing said).
        ///
        /// @param key   What the check is of ([CatalogueEventTypesTool]).
        /// @param check Makes the check.
        /// @return The check.
        CatalogueCheckResult checked(final String key, final Supplier<CatalogueCheckResult> check) {
            final CatalogueCheckResult kept = checks.get(key);
            if (kept != null) {
                return kept;
            }
            final CatalogueCheckResult made = progress.whileWorking("Checking "
                                                                    + thousands(sample.records().size())
                                                                    + " records", check);
            final CatalogueCheckResult first = checks.putIfAbsent(key, made);
            return first == null
                    ? made
                    : first;
        }

        /// What was read, said in a result.
        ///
        /// @param result The result it is said in.
        void said(final Map<String, Object> result) {
            if (readWith != null) {
                result.put("read_with", readWith);
            }
            if (scopeSaid != null) {
                result.put("scope", scopeSaid);
            }
            if (streamsCut != null) {
                result.put("stream_ids_cut", streamsCut);
            }
            if (sampleSaid != null) {
                result.put("sample_streams", sampleSaid);
            }
        }
    }


    // --------------------------------------------------------------------------------


    // The texts read with the examples' records, the cover, with how many examples its budget left out, and the
    // characters of the examples' records read.
    private record Covered(SampleStreamTexts.Texts texts, SampleCover.Read cover, long examplesRead) {

    }


    // The scope's records derived from the texts read, what the scope left out, said, and the characters of the
    // texts they were derived from.
    private record ScopedReading(Derived derived, Map<String, Object> scopeSaid, long characters) {

    }


    // How the scope's records are derived from its texts, but for the call.
    private record Deriving(SplitterSpec splitter, int cutLength, Map<Integer, String> columnNames) {

    }


    // A call's reading, kept for the calls after ([CatalogueReadings]): the reading derived, the cover as read (the
    // kinds of event the streams hold, and the examples read), what the scope left out, said, and the characters of
    // the texts it was derived from (more than any bound, never to be kept).
    private record Sampled(Derived derived,
                           SampleCover.Read cover,
                           Map<String, Object> scopeSaid,
                           long characters,
                           SurveyKindCounts.Commoner commoner) {

    }


    // What a reading derives from the scope's texts, kept for the calls after ([CatalogueReadings]).
    private record Derived(Map<String, Object> draft,
                           CatalogueSample sample,
                           SplitterSpec splitter,
                           List<Map<String, Object>> evidenceRecords,
                           Map<String, Object> given,
                           Map<String, CatalogueCheckResult> checks) {

    }


    // --------------------------------------------------------------------------------


    /// The records of the parts a call read in part, each counted once however many locations are tested against it
    /// ([#readAt(SampleStreamTexts.Texts, PartCounts)]). Only the counts are kept, not the records split: a part's
    /// text is already held by the call.
    static final class PartCounts {

        private final ToIntFunction<String> counter;
        // By the text itself: the same part's text is the same string in every view of the call's texts.
        private final Map<String, Integer> counted = new IdentityHashMap<>();

        /// @param counter Counts a text's records.
        PartCounts(final ToIntFunction<String> counter) {
            this.counter = counter;
        }

        /// @param text A part's text, as read.
        /// @return Its records, counted the first time it is asked for.
        /// @throws stroom.ai.impl.workspace.ToolTimeoutException if the call's time is up or it was cancelled.
        int count(final String text) {
            final Integer known = counted.get(text);
            if (known != null) {
                return known;
            }
            ToolDeadline.check();
            final int records = counter.applyAsInt(text);
            counted.put(text, records);
            return records;
        }
    }


    // --------------------------------------------------------------------------------


    /// A call's progress, told to its client ([CallProgress]); nothing for a call with no context (a test's).
    static final class Progress {

        private final CallProgress progress;

        /// @param context The call's context, or null.
        Progress(final ToolCallContext context) {
            this.progress = context == null
                    ? null
                    : CallProgress.of(context);
        }

        // Does the work, saying what it is and, now and then until it ends, that it is still working.
        private <T> T whileWorking(final String message, final Supplier<T> work) {
            return progress == null
                    ? work.get()
                    : progress.whileWorking(message, work);
        }

        // Says where a loop is, when nothing has been said for a while.
        private void nowAndThen(final String message) {
            if (progress != null) {
                progress.nowAndThen(message);
            }
        }
    }
}
