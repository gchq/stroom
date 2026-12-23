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

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.streams.KeptSteppingSessions;
import stroom.docref.DocRef;
import stroom.docstore.shared.AbstractDoc;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/// The records the documentation's Field mapping is written from, stepped through the pipeline. Where the build has a
/// survey that kept where its kinds of event (shapes) are, they are the records [SurveySteps] chooses for coverage:
/// up to three of each event type of the build's catalogue and of each shape, a round at a time, event types first
/// ([SurveyEventTypes]), within the reading budget and the most records (the user asked once whether to go on where
/// they stop short: [DocumentationSampling]), each stream captured once (otherwise, with a 24-hour sample of 1,000
/// streams surveyed, the documentation would step only the first 200 records of 10 streams and 60 survey examples,
/// leaving most rules "(no sample record reaches this rule)").
/// Without one, the sample streams' first records ([PipelineStepping#outputs]).
///
/// What was stepped is kept for the session, so the documentation's later rounds (a call a round of field
/// descriptions) don't step the same records again (some 20 rounds could otherwise each step the same
/// 200 records). Kept by everything the steps depend on: the pipeline and every document it runs, by version, the code
/// stepped in place of an element's own, the streams, the element and the records chosen. The survey's records a call's
/// time cut short are kept as far as they got, with the stepping session of the stream it stopped in, so a call made
/// again carries on from there; the streams' first records cut short are not kept.
///
/// What is kept is bounded by the estimated size of the stepped records ([#MOST_BYTES]), across sessions, the least
/// recently used steppings dropped first; a dropped stepping is simply stepped again where it is needed. A stepping
/// past the bound alone is returned but never kept.
@Singleton
class SteppedSamples {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SteppedSamples.class);

    /// How long a session's stepped records are kept.
    static final Duration TTL = Duration.ofHours(4);
    // The most steppings kept for a session, and the most sessions kept: the oldest forgotten first.
    private static final int PER_SESSION = 4;
    private static final int MAX_SESSIONS = 200;
    /// The most bytes of stepped records kept, all sessions together, as estimated by [#bytesOf]. Without it, the
    /// keep's bounds above allowed some 1.6 GB of heap in theory (200 sessions of
    /// 4 steppings, each 1-2 MB at the 1,000-record ceiling, and more where the user goes on until all have three).
    static final long MOST_BYTES = 100_000_000L;
    // A rough allowance for each record's map entry and string headers, besides its characters.
    private static final long RECORD_OVERHEAD_BYTES = 64L;

    private final PipelineStepping stepping;
    private final WriteGuard guard;
    private final Provider<DocumentAccess> documentAccessProvider;
    private final LongSupplier clock;
    private final long mostBytes;
    // What a stream costs to read, and the catalogue's reading budget; none in tests that make the samples themselves
    // (no budget).
    private Provider<SampleStreamTexts> sampleStreamTexts;
    // Reads the build's catalogue, whose event types are each stepped first; none in tests that make the samples
    // themselves (chosen by shape alone).
    private Provider<InputDigests> inputDigests;
    // The steppings kept, by session, then key, a session's least recently used first. Guarded by this.
    private final Map<String, Map<String, Kept>> kept = new HashMap<>();
    // Every stepping kept, across sessions, least recently used first, with its estimated size. Guarded by this.
    private final Map<Slot, Long> sizes = new LinkedHashMap<>(16, 0.75F, true);
    // The sum of the sizes. Guarded by this.
    private long keptBytes;

    /// @param stepping               Steps records through a pipeline.
    /// @param guard                  Lists a build's documents.
    /// @param documentAccessProvider Reads documents, as the user.
    @Inject
    SteppedSamples(final PipelineStepping stepping,
                   final WriteGuard guard,
                   final Provider<DocumentAccess> documentAccessProvider) {
        this(stepping, guard, documentAccessProvider, System::currentTimeMillis, MOST_BYTES);
    }

    /// As the injected constructor, with the clock given, for tests.
    ///
    /// @param stepping               Steps records through a pipeline.
    /// @param guard                  Lists a build's documents.
    /// @param documentAccessProvider Reads documents, as the user.
    /// @param clock                  The time now, in milliseconds.
    SteppedSamples(final PipelineStepping stepping,
                   final WriteGuard guard,
                   final Provider<DocumentAccess> documentAccessProvider,
                   final LongSupplier clock) {
        this(stepping, guard, documentAccessProvider, clock, MOST_BYTES);
    }

    /// As the injected constructor, with the clock and the bound given, for tests.
    ///
    /// @param stepping               Steps records through a pipeline.
    /// @param guard                  Lists a build's documents.
    /// @param documentAccessProvider Reads documents, as the user.
    /// @param clock                  The time now, in milliseconds.
    /// @param mostBytes              The most bytes of stepped records kept, all sessions together.
    SteppedSamples(final PipelineStepping stepping,
                   final WriteGuard guard,
                   final Provider<DocumentAccess> documentAccessProvider,
                   final LongSupplier clock,
                   final long mostBytes) {
        this.stepping = stepping;
        this.guard = guard;
        this.documentAccessProvider = documentAccessProvider;
        this.clock = clock;
        this.mostBytes = mostBytes;
    }

    /// Where the survey's streams stepped are picked within the catalogue's reading budget (set by injection; tests
    /// that make the samples themselves pick them without one).
    ///
    /// @param sampleStreamTexts What a stream costs to read, and the budget ([SampleStreamTexts#costs()]).
    @Inject
    void setSampleStreamTexts(final Provider<SampleStreamTexts> sampleStreamTexts) {
        this.sampleStreamTexts = sampleStreamTexts;
    }

    /// Where the build's catalogue is read, so a record of each of its event types is stepped first (set by
    /// injection; tests that make the samples themselves choose by shape alone).
    ///
    /// @param inputDigests Reads the build's catalogue and how its records are read
    ///                     ([InputDigests#catalogueRead]).
    @Inject
    void setInputDigests(final Provider<InputDigests> inputDigests) {
        this.inputDigests = inputDigests;
    }

    /// @param context   The call's context.
    /// @param pipeline  The pipeline.
    /// @param streamIds The sample streams.
    /// @param element   The element whose output and input are read.
    /// @param code      Code to step in place of an element's own, by element, or null.
    /// @param cap       The most of the streams' first records stepped, where the build's survey gives no records.
    /// @param build     The build whose survey chooses the records, or null for the streams' first records.
    /// @return The records' outputs and inputs by record key, whether the call's time ran out first, which records
    /// they are and where the time ran out: as kept earlier in the session where nothing they depend on has changed,
    /// a survey's records cut short carried on from where they got to.
    Sample stepped(final ToolCallContext context,
                   final SteppedPipeline pipeline,
                   final List<Long> streamIds,
                   final String element,
                   final Map<String, String> code,
                   final int cap,
                   final String build) {
        return stepped(context, pipeline, streamIds, element, code, cap, build, null);
    }

    /// As [#stepped(ToolCallContext, SteppedPipeline, List, String, Map, int, String)], asking how far the survey's
    /// records go where the limits stop them short: the rounds are planned within
    /// the reading budget and [SurveySteps#MOST_RECORDS]; where that leaves an event type or kind of record short of
    /// three records, the asker settles whether to go on ([DocumentationSampling]), and the records are planned again
    /// within what it settles.
    ///
    /// @param context   The call's context.
    /// @param pipeline  The pipeline.
    /// @param streamIds The sample streams.
    /// @param element   The element whose output and input are read.
    /// @param code      Code to step in place of an element's own, by element, or null.
    /// @param cap       The most of the streams' first records stepped, where the build's survey gives no records.
    /// @param build     The build whose survey chooses the records, or null for the streams' first records.
    /// @param asker     Settles how far the sample goes past its limits, or null to stop at them.
    /// @return As [#stepped(ToolCallContext, SteppedPipeline, List, String, Map, int, String)].
    Sample stepped(final ToolCallContext context,
                   final SteppedPipeline pipeline,
                   final List<Long> streamIds,
                   final String element,
                   final Map<String, String> code,
                   final int cap,
                   final String build,
                   final DocumentationSampling.Asker asker) {
        final List<Map<String, Object>> states = surveyStates(build);
        final SourceTypeScope scope = stepping.groupScope(pipeline).orElse(null);
        final SampleCover.Costs costs = states.isEmpty() || sampleStreamTexts == null
                ? null
                : sampleStreamTexts.get().costs();
        final SurveyEventTypes.Typed typed = typed(build, states, scope);
        SurveySteps.Plan plan = SurveySteps.of(states, scope, SurveySteps.Limits.defaults(costs), typed);
        if (plan.shortfall() != null && asker != null) {
            final DocumentationSampling.Extent extent = asker.extent(plan.shortfall());
            if (!DocumentationSampling.Extent.STOP_HERE.equals(extent)) {
                plan = SurveySteps.of(states, scope, extent.limits(costs), typed);
            }
        }
        final List<StepLocation> chosen = PipelineStepping.inStreamOrder(plan.locations());
        final String key = key(pipeline, streamIds, element, code, cap, chosen);
        final String session = context.session().id();
        final Kept earlier = key == null
                ? null
                : keptFor(session, key);
        final boolean fresh = earlier != null && clock.getAsLong() - earlier.atMs() < TTL.toMillis();
        if (fresh && !earlier.sample().outputs().stopped()) {
            LOGGER.debug("Stepped records for {} reused", pipeline.name());
            return earlier.sample();
        }
        if (chosen.isEmpty()) {
            final PipelineStepping.Outputs first = stepping.outputs(context, pipeline, streamIds, element, code, cap);
            if (key != null && !first.stopped()) {
                keep(session, key, new Kept(new Sample(first, null, List.of(), 0, false), 0, clock.getAsLong(),
                        bytesOf(first)));
            }
            return new Sample(first, null, List.of(), 0, false);
        }
        // A survey's records cut short in an earlier call: carried on from the first not stepped.
        final int from = fresh
                ? earlier.stepped()
                : 0;
        final PipelineStepping.Located more = stepping.outputsAt(context, pipeline, chosen.subList(from,
                chosen.size()), element, code, plan.share());
        final PipelineStepping.Outputs all = fresh
                ? merged(earlier.sample().outputs(), more.outputs())
                : more.outputs();
        final int stepped = from + more.stepped();
        final boolean cut = all.stopped();
        final Sample sample = new Sample(all, plan.said(), more.notReached(), cut
                ? chosen.size() - stepped - more.notReached().size()
                : 0, cut && key != null, more.sessionKept(), chosen.size(), stepping.keepsNone());
        if (key != null) {
            keep(session, key, new Kept(sample, stepped, clock.getAsLong(), bytesOf(all)));
        }
        return sample;
    }

    /// The survey's example records of each event type of the catalogue of the pipeline's build, as the
    /// documentation's records are chosen from ([SurveyEventTypes]): step_sample steps them where a stream's head
    /// didn't step the event type ([ExampleSteps]).
    ///
    /// @param pipeline The pipeline stepped: its build's survey and catalogue, and its source type group's scope.
    /// @return The example records by TypeId, in the order the survey judged them; none without a build, a survey or
    /// a catalogue, or where they can't be told.
    Map<String, List<StepLocation>> exampleLocations(final SteppedPipeline pipeline) {
        final String build = stepping.buildOf(pipeline.ref()).orElse(null);
        final List<Map<String, Object>> states = surveyStates(build);
        final SurveyEventTypes.Typed typed = typed(build, states, stepping.groupScope(pipeline).orElse(null));
        if (typed == null) {
            return Map.of();
        }
        final Map<String, List<StepLocation>> out = new LinkedHashMap<>();
        typed.byType().forEach((typeId, examples) -> {
            if (!examples.isEmpty()) {
                out.put(typeId, examples.stream()
                        .map(SurveyEventTypes.Example::location)
                        .map(location -> new StepLocation(location.get(0), location.get(1), location.get(2)))
                        .toList());
            }
        });
        return out;
    }

    // The survey's examples each event type of the build's catalogue recognises; null without a survey, a catalogue
    // or anything told (then the records are chosen by shape alone, as before).
    private SurveyEventTypes.Typed typed(final String build,
                                         final List<Map<String, Object>> states,
                                         final SourceTypeScope scope) {
        if (states.isEmpty() || inputDigests == null) {
            return null;
        }
        try {
            return inputDigests.get().catalogueRead(build)
                    .map(read -> SurveyEventTypes.typedKept(read.catalogue(), states, scope, read.reading(),
                            read.splitterText(), read.splitter(), read.cut()))
                    .orElse(null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No event types told for build {}: {}", build, e.getMessage()), e);
            return null;
        }
    }

    /// @param outputs Stepped records' outputs and inputs.
    /// @return Their estimated size in heap, in bytes: two bytes a character of every key and text, and an allowance
    /// for each record.
    static long bytesOf(final PipelineStepping.Outputs outputs) {
        return bytesOf(outputs.outputs()) + bytesOf(outputs.inputs());
    }

    private static long bytesOf(final Map<String, String> texts) {
        long bytes = 0;
        for (final Map.Entry<String, String> entry : NullSafe.map(texts).entrySet()) {
            bytes += RECORD_OVERHEAD_BYTES
                     + 2L * (lengthOf(entry.getKey()) + lengthOf(entry.getValue()));
        }
        return bytes;
    }

    private static int lengthOf(final String text) {
        return text == null
                ? 0
                : text.length();
    }

    /// @return The estimated bytes of the stepped records kept, all sessions together.
    synchronized long keptBytes() {
        return keptBytes;
    }

    // The stepping kept for the session by the key, marked as used; null where none is.
    private synchronized Kept keptFor(final String session, final String key) {
        final Map<String, Kept> steppings = kept.get(session);
        final Kept found = steppings == null
                ? null
                : steppings.get(key);
        if (found != null) {
            // Read to mark it the most recently used across sessions.
            sizes.get(new Slot(session, key));
        }
        return found;
    }

    // Keeps the stepping in place of any kept by the key, dropping the least recently used to stay within the
    // bounds; one past the size bound alone is not kept (and any kept by the key is dropped, being out of date).
    private synchronized void keep(final String session, final String key, final Kept stepped) {
        drop(new Slot(session, key));
        if (stepped.bytes() > mostBytes) {
            LOGGER.debug(() -> LogUtil.message("Stepped records of {} bytes not kept, past the bound of {} bytes",
                    stepped.bytes(), mostBytes));
            return;
        }
        int dropped = 0;
        while (keptBytes + stepped.bytes() > mostBytes && !sizes.isEmpty()) {
            drop(sizes.keySet().iterator().next());
            dropped++;
        }
        if (dropped > 0) {
            final int count = dropped;
            final long left = keptBytes;
            LOGGER.debug("{} steppings dropped for size, {} bytes still kept", count, left);
        }
        final Map<String, Kept> steppings = kept.computeIfAbsent(session, k -> new LinkedHashMap<>(4, 0.75F, true));
        steppings.put(key, stepped);
        sizes.put(new Slot(session, key), stepped.bytes());
        keptBytes += stepped.bytes();
        if (steppings.size() > PER_SESSION) {
            drop(new Slot(session, steppings.keySet().iterator().next()));
        }
        while (kept.size() > MAX_SESSIONS) {
            final String eldest = leastRecentlyUsedSession();
            List.copyOf(kept.get(eldest).keySet()).forEach(eldestKey -> drop(new Slot(eldest, eldestKey)));
        }
    }

    // The session whose most recently used stepping was used longest ago.
    private String leastRecentlyUsedSession() {
        // Sessions in the order of their most recent use, as the order of their last slot.
        final Set<String> sessions = new LinkedHashSet<>();
        for (final Slot slot : sizes.keySet()) {
            sessions.remove(slot.session());
            sessions.add(slot.session());
        }
        return sessions.iterator().next();
    }

    // Forgets the stepping in the slot, if kept, and its session once it keeps none.
    private void drop(final Slot slot) {
        final Long bytes = sizes.remove(slot);
        if (bytes != null) {
            keptBytes -= bytes;
        }
        final Map<String, Kept> steppings = kept.get(slot.session());
        if (steppings != null) {
            steppings.remove(slot.key());
            if (steppings.isEmpty()) {
                kept.remove(slot.session());
            }
        }
    }

    // The build's survey states, one a feed; none without a build or a survey, or where they can't be read.
    private List<Map<String, Object>> surveyStates(final String build) {
        if (NullSafe.isBlankString(build)) {
            return List.of();
        }
        final List<Map<String, Object>> states = new ArrayList<>();
        try {
            for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
                if (DocumentationDoc.TYPE.equals(doc.type()) && StroomBuildFacts.isSurvey(doc.name())) {
                    documentAccessProvider.get().read(doc.docRef(), DocumentationDoc.class)
                            .map(read -> SurveyDoc.readState(BuildRecords.bodyText(read)))
                            .ifPresent(states::add);
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No survey read for build {}: {}", build, e.getMessage()));
            return List.of();
        }
        return states;
    }

    // What the steps depend on, as one key; null when a document's version can't be read (then nothing is kept).
    private String key(final SteppedPipeline pipeline,
                       final List<Long> streamIds,
                       final String element,
                       final Map<String, String> code,
                       final int cap,
                       final List<StepLocation> chosen) {
        try {
            final List<Object> parts = new ArrayList<>();
            parts.add(pipeline.ref().getUuid());
            parts.add(version(pipeline.ref()));
            pipeline.merged().templateChain().forEach(template -> parts.add(template.getUuid() + "@"
                                                                            + version(template)));
            for (final Object value : pipeline.merged().properties().values()) {
                if (value instanceof final Map<?, ?> doc && doc.get("uuid") != null && doc.get("type") != null) {
                    final DocRef ref = new DocRef(String.valueOf(doc.get("type")), String.valueOf(doc.get("uuid")));
                    parts.add(ref.getUuid() + "@" + version(ref));
                }
            }
            parts.add(new TreeMap<>(NullSafe.map(code)));
            parts.add(List.copyOf(streamIds));
            parts.add(element);
            parts.add(cap);
            parts.add(chosen.stream()
                    .map(location -> location.getMetaId() + ":" + location.getPartIndex() + ":"
                                     + location.getRecordIndex())
                    .toList());
            return XsltCode.sha256(String.valueOf(parts));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Stepped records for {} not kept: {}", pipeline.name(),
                    e.getMessage()));
            return null;
        }
    }

    // A document's version, which Stroom changes on every save.
    private String version(final DocRef ref) {
        return documentAccessProvider.get().read(ref)
                .filter(AbstractDoc.class::isInstance)
                .map(doc -> ((AbstractDoc) doc).getVersion())
                .orElseThrow(() -> new IllegalStateException("no version for " + ref));
    }

    private static PipelineStepping.Outputs merged(final PipelineStepping.Outputs first,
                                                   final PipelineStepping.Outputs more) {
        final Map<String, String> outputs = new LinkedHashMap<>(first.outputs());
        final Map<String, String> inputs = new LinkedHashMap<>(first.inputs());
        more.outputs().forEach(outputs::putIfAbsent);
        more.inputs().forEach(inputs::putIfAbsent);
        return new PipelineStepping.Outputs(outputs, inputs, more.stopped(), first.passedOver() + more.passedOver());
    }


    // --------------------------------------------------------------------------------


    /// Records stepped for the documentation.
    ///
    /// @param outputs     Their outputs and inputs by record key, and whether the call's time ran out first.
    /// @param said        The line saying which records they are ([SurveySteps.Plan#said()]), or null for the
    ///                    streams' first records.
    /// @param notReached  The record whose step the call's time ran out in, with how far Stroom's capture had got.
    /// @param notTried    How many of the records chosen weren't stepped for the call's time, besides those.
    /// @param carriesOn   True if a call made again carries on from where this one stopped (the records stepped
    ///                    are kept for the session).
    /// @param sessionKept True if the stepping session of the stream it stopped in is kept too, so Stroom's capture
    ///                    of it carries on.
    /// @param chosen       How many records were chosen to step.
    /// @param lowTempSpace True if the node had too little temp space to keep stepping sessions between calls.
    record Sample(PipelineStepping.Outputs outputs,
                  String said,
                  List<Map<String, Object>> notReached,
                  int notTried,
                  boolean carriesOn,
                  boolean sessionKept,
                  int chosen,
                  boolean lowTempSpace) {

        /// Records stepped that aren't a survey's.
        ///
        /// @param outputs    Their outputs and inputs by record key, and whether the call's time ran out first.
        /// @param said       Null.
        /// @param notReached None.
        /// @param notTried   0.
        /// @param carriesOn  False.
        Sample(final PipelineStepping.Outputs outputs,
               final String said,
               final List<Map<String, Object>> notReached,
               final int notTried,
               final boolean carriesOn) {
            this(outputs, said, notReached, notTried, carriesOn, false, outputs.outputs().size(), false);
        }

        /// @return What a section says of records the call's time cut short, ending with a blank line; empty for
        /// records all stepped.
        String cutNote() {
            if (!outputs.stopped()) {
                return "";
            }
            return "Note: Stepping stopped at this session's time limit for a call" + (said != null
                    ? chosenNotStepped() + ", so a rule only they reach shows no sample record here"
                    : String.format(Locale.ROOT, ", so the values above come from %,d records",
                            outputs.outputs().size())) + whereAndWhatNext() + "\n\n";
        }

        /// @return How many of the survey's records chosen the call's time left unstepped, as `: 3 of the 4 records
        /// chosen were not stepped`; empty for the streams' first records (none chosen) or records all stepped.
        String chosenNotStepped() {
            if (!outputs.stopped() || said == null) {
                return "";
            }
            return String.format(Locale.ROOT, ": %,d of the %,d records chosen were not stepped",
                    notTried + notReached.size(), chosen);
        }

        /// @return Where Stroom's capture had got to when the call's time ran out, if said, then what a call made
        /// again does, each a sentence after the one it follows (starting `. `); empty for records all stepped.
        String whereAndWhatNext() {
            if (!outputs.stopped()) {
                return "";
            }
            final StringBuilder note = new StringBuilder();
            if (!notReached.isEmpty()) {
                final Map<String, Object> at = notReached.getFirst();
                note.append(". Stroom's capture of stream ").append(at.get("stream")).append(" had not reached part ")
                        .append(at.get("part")).append(" record ").append(at.get("record"));
                if (at.get("capture_reached") instanceof final Map<?, ?> reached) {
                    note.append(" (it had got to part ").append(reached.get("part")).append(" record ")
                            .append(reached.get("record")).append(')');
                }
            }
            note.append(". ");
            if (carriesOn) {
                note.append("Call ").append(ToolName.WRITE_DOCUMENTATION.id())
                        .append(" again with the same arguments to carry on: the records stepped are kept for this "
                                + "session");
                note.append(sessionKept
                        ? ", and the stepping session of the stream it stopped in is kept, so Stroom's capture of "
                          + "it carries on from where it got to."
                        : ".");
            } else {
                note.append("A call made again steps the records from the start again.");
            }
            if (lowTempSpace) {
                note.append(' ').append(KeptSteppingSessions.LOW_TEMP_SPACE);
            }
            return note.toString();
        }
    }

    private record Kept(Sample sample, int stepped, long atMs, long bytes) {

    }

    private record Slot(String session, String key) {

    }
}
