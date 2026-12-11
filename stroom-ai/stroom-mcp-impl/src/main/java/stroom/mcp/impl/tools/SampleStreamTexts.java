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

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiSamplingConfig;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.sample.PartSampler;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.streams.StreamCharsets;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamReader.StreamReadException;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Sample streams' raw text, read in place of text sent by the client, so a sample passes through the model once
/// (upload_sample) however many tools then read it.
class SampleStreamTexts {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SampleStreamTexts.class);

    /// What is said to a user without the View Data permission.
    static final String NO_VIEW_DATA = "You don't have permission to view data, so the sample streams can't be "
                                       + "read.";

    // What a text's name ends with where it holds records read further in than its part's own text, read in part
    // ([#furtherIn]).
    private static final String FURTHER_IN = " further in";
    // A text's name: its stream, and its part where the stream has several; then, for records read further in than
    // the part's own text, FURTHER_IN and a number from the second such text of the part on.
    private static final Pattern TEXT_NAME = Pattern.compile("stream (\\d+)(?: part (\\d+))?(" + FURTHER_IN
                                                             + "(?: \\d+)?)?");

    /// What a note says of a text the call's time cut short ([#timedOut(Texts)]).
    static final String TIME_RAN_OUT = "the call's time ran out while";
    /// The most parts of a stream read, as survey_feed reads at most.
    static final int MAX_PARTS = 20;
    /// The key of a scope's count of the records of its source types among those read ([#inScope]): the sample's,
    /// not the streams' totals.
    static final String RECORDS_READ_IN_SCOPE = "records_read_in_scope";

    private final StreamReader streamReader;
    private final DocumentAccess documentAccess;
    private final Provider<AiConfig> aiConfigProvider;

    @Inject
    SampleStreamTexts(final StreamReader streamReader,
                      final DocumentAccess documentAccess,
                      final Provider<AiConfig> aiConfigProvider) {
        this.streamReader = streamReader;
        this.documentAccess = documentAccess;
        this.aiConfigProvider = aiConfigProvider;
    }

    /// Each stream's parts are read, each as its own text: a stream of several files received at once has a part
    /// each, and a pipeline processes them all. Seen in testing: a feed's five latest streams uploaded again as one
    /// stream of five parts; only the first part was read, so the checks saw almost none of its kinds of event and
    /// their extracts "matched nothing", while processing read all five. A stream of more parts than are read has
    /// them chosen spread through it, from its first to its last (seen in user testing: an OpenWebUI audit stream
    /// of 787 parts was read through its first 20 only). Each part is read as a stream of whole events
    /// ([StreamReader#samplePart]), up to its share of the stream's characters (ai.sampling): an event too long to
    /// sample is left out and said, never cut.
    ///
    /// @param streamIds Sample streams.
    /// @return Their text by name (`stream <id>`, or `stream <id> part <n>` for a stream of several, `n` the part's
    /// own number from 0), and notes on what was left out, read only in part, or read through its bytes.
    /// @throws ToolRefusal if the user may not view data, a stream can't be read, or every event read is too long
    /// to sample.
    Texts read(final List<Long> streamIds) {
        if (!documentAccess.canViewData()) {
            throw new ToolRefusal(NO_VIEW_DATA);
        }
        final AiSamplingConfig sampling = sampling();
        final Map<String, String> texts = new LinkedHashMap<>();
        final List<String> notes = new ArrayList<>();
        final List<Cut> cut = new ArrayList<>();
        final List<Skipped> skipped = new ArrayList<>();
        for (final long streamId : streamIds) {
            final int parts;
            try {
                streamReader.meta(streamId);
                // At least the one part a stream always has.
                parts = Math.max(1, streamReader.partCount(streamId));
            } catch (final StreamReadException e) {
                throw new ToolRefusal(e.getMessage());
            }
            final List<Integer> chosen = PartSampler.spread(parts, MAX_PARTS);
            if (parts > chosen.size()) {
                notes.add("stream " + streamId + " has " + parts + " parts: " + chosen.size() + " of them are "
                          + "read, spread through it (parts " + PartSampler.said(chosen) + ")");
            }
            readParts(streamId, parts, chosen, sampling, new Read(texts, notes, cut, skipped));
            final Map<String, Object> report = streamReader.charsetReport(streamId);
            if (report != null) {
                notes.add(StreamCharsets.note(streamId, report));
            }
        }
        if (texts.isEmpty() && !skipped.isEmpty()) {
            throw new ToolRefusal("No event of the sample could be sampled: " + String.join("; ", notes) + ". "
                                  + "Upload a sample of shorter events, or have ai.sampling.maxEventChars raised.");
        }
        if (texts.isEmpty()) {
            throw new ToolRefusal("The sample streams hold no text: " + String.join("; ", notes) + ". Give "
                                  + "stream_ids of streams that hold the source's records.");
        }
        return new Texts(texts, notes, cut, skipped);
    }

    // The parts chosen of one stream, each up to its share of what is left of the stream's characters, and every one
    // at least an event of the most length: the stream's characters bound only how deep each is read.
    private void readParts(final long streamId,
                           final int parts,
                           final List<Integer> chosen,
                           final AiSamplingConfig sampling,
                           final Read read) {
        long left = sampling.getMaxCharsPerStream();
        final List<Integer> inPart = new ArrayList<>();
        for (int i = 0; i < chosen.size(); i++) {
            final int part = chosen.get(i);
            final String name = parts == 1
                    ? "stream " + streamId
                    : "stream " + streamId + " part " + part;
            final int share = PartSampler.share(left, chosen.size() - i, sampling.getMaxEventChars());
            final PartSampler.Sample sample;
            try {
                sample = streamReader.samplePart(streamId, part, new PartSampler.Limits(sampling.getMaxEventChars(),
                        share));
            } catch (final StreamReadException e) {
                throw new ToolRefusal(e.getMessage());
            }
            left -= sample.text().length();
            sample.said(sampling.getMaxEventChars()).forEach(said -> read.notes().add(name + ": " + said));
            if (sample.skipped().count() > 0) {
                read.skipped().add(new Skipped(name, sample.skipped()));
            }
            if (sample.timedOut()) {
                read.notes().add(name + ": " + TIME_RAN_OUT + " it was read, so its sample is what was read by "
                                 + "then");
            }
            if (!sample.whole()) {
                read.cut().add(new Cut(name, streamId, part));
                if (sample.skipped().count() == 0 && !sample.unterminated() && !sample.timedOut()
                    && sample.fellBack() == null) {
                    inPart.add(part);
                }
            }
            if ((sample.mode() == PartSampler.Mode.JSON_ARRAY || sample.mode() == PartSampler.Mode.XML)
                && sample.events() == 0 && !sample.whole()) {
                read.notes().add(name + ": no event of it is in the sample");
                continue;
            }
            if (ToolText.isBlank(sample.text())) {
                // Stream text skips the checks a model's sample has (it is read as it is), so a blank part would
                // reach the draft as a text of no records (stream-paths audit, 2026-11-30). A part whose events
                // were all too long is said already.
                if (sample.skipped().count() == 0) {
                    read.notes().add(name + ": no text (blank), left out of the sample");
                }
                continue;
            }
            read.texts().put(name, sample.text());
        }
        if (!inPart.isEmpty()) {
            read.notes().add((parts == 1
                    ? "stream " + streamId + " is"
                    : "stream " + streamId + " part" + (inPart.size() == 1
                            ? " "
                            : "s ") + PartSampler.said(inPart) + (inPart.size() == 1
                            ? " is"
                            : " are")) + " sampled in part: whole events up to "
                             + (inPart.size() == 1 && parts == 1
                                     ? "the "
                                     : "each part's share of the ")
                             + thousands(sampling.getMaxCharsPerStream()) + " characters of a stream's sample");
        }
    }

    private AiSamplingConfig sampling() {
        return NullSafe.getOrElseGet(aiConfigProvider.get(), AiConfig::getSampling, AiSamplingConfig::new);
    }

    private static String thousands(final long number) {
        return String.format(Locale.ROOT, "%,d", number);
    }

    /// @throws ToolRefusal if the user may not view data, which reading the sample streams needs.
    void requireViewData() {
        if (!documentAccess.canViewData()) {
            throw new ToolRefusal(NO_VIEW_DATA);
        }
    }

    /// What decides the texts [#read] reads of streams, but for their content, which a stream keeps once it is
    /// written: the user (whose permissions they are read with), the limits of the reading (ai.sampling), and each
    /// stream's status, as of when it was last changed (a stream still being written to reads differently once it
    /// is done).
    ///
    /// @param streamIds Streams.
    /// @return Its parts, for a key the reading is kept by.
    /// @throws ToolRefusal if a stream can't be read (there is no such stream, or the user may not view its feed).
    List<Object> readingKey(final List<Long> streamIds) {
        final AiSamplingConfig sampling = sampling();
        final List<Object> key = new ArrayList<>(List.of(streamReader.userKey(), sampling.getMaxCharsPerStream(),
                sampling.getMaxEventChars(), sampling.getCatalogueBudgetMb()));
        for (final long streamId : streamIds) {
            try {
                final Meta meta = streamReader.meta(streamId);
                key.add(Arrays.asList(streamId, meta.getStatus(), meta.getStatusMs()));
            } catch (final StreamReadException e) {
                throw new ToolRefusal(e.getMessage());
            }
        }
        return key;
    }

    /// @param streamIds Streams.
    /// @return The feeds they are in, each once, in the order first met.
    /// @throws ToolRefusal if a stream can't be read.
    List<String> feedsOf(final List<Long> streamIds) {
        final Set<String> feeds = new LinkedHashSet<>();
        for (final long streamId : streamIds) {
            try {
                final String feed = streamReader.meta(streamId).getFeedName();
                if (NullSafe.isNonBlankString(feed)) {
                    feeds.add(feed);
                }
            } catch (final StreamReadException e) {
                throw new ToolRefusal(e.getMessage());
            }
        }
        return List.copyOf(feeds);
    }

    /// The texts read through a build's scope over an aggregated feed: each split into its records, those of
    /// source types outside the scope left out as they are read (by the source type field and the registry's rows,
    /// the first match winning), the rest written back in the text's format. A text that holds none of the scope's
    /// records is left out; one whose format can't be read record by record is kept whole, and said so.
    ///
    /// @param texts The texts read.
    /// @param scope The build's scope.
    /// @return The scope's texts, and what was left out, said for the agent.
    /// @throws ToolRefusal if no text holds a record of the scope.
    static Scoped inScope(final Texts texts, final SourceTypeScope scope) {
        return inScope(texts, scope, name -> Map.of());
    }

    /// As [#inScope(Texts, SourceTypeScope)], where the scope's source type field may be a part's meta attribute
    /// ([SourceTypeScope#byPart()]): each text, a part of a stream, is kept or left out whole by its part's value,
    /// whatever its format.
    ///
    /// @param texts The texts read ([#read]).
    /// @param scope The build's scope.
    /// @return The scope's texts, and what was left out, said for the agent.
    /// @throws ToolRefusal if no text holds a record of the scope.
    Scoped scoped(final Texts texts, final SourceTypeScope scope) {
        if (!scope.byPart()) {
            return inScope(texts, scope);
        }
        final PartAttributes attributes = new PartAttributes(streamReader);
        return inScope(texts, scope, name -> partOf(name)
                .map(part -> attributes.fields(scope.field(), part.stream(), part.part()))
                .orElse(Map.of()));
    }

    /// @param name A text's name, as [#read] gives it: `stream <id>`, or `stream <id> part <n>`; or as
    ///             [#furtherIn] gives it.
    /// @return The stream and part it is of; empty for a name not given so.
    static Optional<Cut> partOf(final String name) {
        final Matcher found = TEXT_NAME.matcher(name == null
                ? ""
                : name);
        if (!found.matches()) {
            return Optional.empty();
        }
        return Optional.of(new Cut(name, Long.parseLong(found.group(1)), found.group(2) == null
                ? 0
                : Integer.parseInt(found.group(2))));
    }

    /// A name for records of a part read further in than a text the part already has (its own, read in part, or
    /// records read further in before), by which they are read alongside it: the part's name with ` further in`,
    /// and a number from the second such text of the part on. [#partOf] gives the same stream and part for it, and
    /// [#isFurtherIn] tells it apart from the part's own text.
    ///
    /// @param name  The part's text's name ([#read]).
    /// @param taken Whether a name is a text's already.
    /// @return The first name of the part's not taken.
    static String furtherIn(final String name, final Predicate<String> taken) {
        String further = name + FURTHER_IN;
        for (int n = 2; taken.test(further); n++) {
            further = name + FURTHER_IN + " " + n;
        }
        return further;
    }

    /// @param name A text's name.
    /// @return True if it holds records read further in than its part's own text ([#furtherIn]), not the part's
    /// own text.
    static boolean isFurtherIn(final String name) {
        final Matcher found = TEXT_NAME.matcher(name == null
                ? ""
                : name);
        return found.matches() && found.group(3) != null;
    }

    // The texts read through the scope, each part's fields laid over its records (a source type field read from a
    // part's meta), by the text's name.
    private static Scoped inScope(final Texts texts,
                                  final SourceTypeScope scope,
                                  final Function<String, Map<String, Object>> partFields) {
        final Map<String, String> kept = new LinkedHashMap<>();
        final List<String> notes = new ArrayList<>(texts.notes());
        final Map<String, Integer> leftOut = new TreeMap<>();
        final List<String> whole = new ArrayList<>();
        int records = 0;
        for (final Map.Entry<String, String> entry : texts.texts().entrySet()) {
            final SourceTypeScope.Filtered filtered = scope.filter(entry.getValue(), partFields.apply(entry.getKey()));
            if (!filtered.filtered()) {
                whole.add(entry.getKey());
                kept.put(entry.getKey(), entry.getValue());
                continue;
            }
            filtered.passedOver().forEach((type, count) -> leftOut.merge(type, count, Integer::sum));
            records += filtered.kept();
            if (filtered.kept() > 0) {
                kept.put(entry.getKey(), filtered.text());
            }
        }
        if (kept.isEmpty()) {
            throw new ToolRefusal("None of the sample's records is in build '" + scope.build() + "''s scope ("
                                  + scope.said() + "): they are all of other source types " + leftOut.keySet()
                                  + ". Give stream_ids of streams that hold the scope's records (the survey's "
                                  + "locations say where they are).");
        }
        if (!whole.isEmpty()) {
            notes.add(String.join(", ", whole) + " can't be read record by record (XML or text): read whole, not "
                      + "through the build's scope");
        }
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("build", scope.build());
        said.put(SourceTypeScope.SOURCE_TYPES, scope.signature());
        said.put("field", scope.field());
        // Counts of what was read, not of the streams (seen in chat 211: records_in_scope, read as the streams'
        // records, was told the user as "1,444 records across the two streams"); a stream's records are known only
        // where it was read whole, which a sample seldom is.
        said.put(RECORDS_READ_IN_SCOPE, records);
        said.put("records_left_out", leftOut);
        said.put("records_read", records + leftOut.values().stream().mapToInt(Integer::intValue).sum());
        said.put("note", "Read through the build's scope: only records of " + scope.said() + " (by '"
                         + scope.field() + "') are in the sample; the others were left out as they were read"
                         + (scope.byPart()
                ? " (each part kept or left out whole, by its stream meta attribute)"
                : "") + ", so the event types and rules here are the scope's. The counts are of the records read "
                         + "(the sample, as far as it was read), not the streams' totals.");
        final List<Cut> cut = texts.cut().stream().filter(part -> kept.containsKey(part.name())).toList();
        return new Scoped(new Texts(kept, notes, cut, texts.skipped()), said);
    }

    /// What a stream costs catalogue_event_types to read, and its budget (ai.sampling.catalogueBudgetMb): a stream's
    /// size (its Raw Size, else its parts measured), up to the most characters read of a stream; the most when it
    /// can't be told.
    ///
    /// @return The costs.
    SampleCover.Costs costs() {
        final AiSamplingConfig sampling = sampling();
        final long most = sampling.getMaxCharsPerStream();
        final long budget = sampling.getCatalogueBudgetMb() * SurveySamples.BYTES_A_MB;
        return new SampleCover.Costs() {
            @Override
            public long cost(final long streamId) {
                return Math.min(most, SampleStreamTexts.this.size(streamId, most));
            }

            @Override
            public long budget() {
                return budget;
            }

            @Override
            public long size(final long streamId) {
                return SampleStreamTexts.this.size(streamId, most);
            }
        };
    }

    // A stream's size in bytes: its Raw Size, else its parts (as many as are read) measured until they reach the
    // most; the most when it can't be told.
    private long size(final long streamId, final long most) {
        try {
            final Optional<String> rawSize = streamReader.metaRow(streamId)
                    .map(row -> NullSafe.map(row.getAttributes()).get(MetaFields.RAW_SIZE.getFldName()))
                    .map(String::strip);
            if (rawSize.isPresent() && !rawSize.get().isEmpty() && rawSize.get().chars().allMatch(Character::isDigit)) {
                return Long.parseLong(rawSize.get());
            }
            final int parts = Math.min(MAX_PARTS, Math.max(1, streamReader.partCount(streamId)));
            long measured = 0;
            for (int part = 0; part < parts && measured < most; part++) {
                measured += streamReader.partSize(streamId, part);
            }
            return measured;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Stream {}'s size can't be told: {}", streamId, e.getMessage()));
            return most;
        }
    }

    /// Records read where a survey found them (its shapes' examples), each as the stream holds it: a text a stream's
    /// part of its records a line each, after the part's header line where it has one (delimited text's); or, for a
    /// part holding its records in a container (a JSON array, the array an object wraps them in, an XML document's
    /// root), its records written back in that container, so they read as the stream's other texts do (2026-12-04:
    /// a JSON array's examples read back as bare JSON lines, and the draft over both read them as neither). A record
    /// that isn't one line, outside a container, can't be read alone, and is said, not read.
    ///
    /// @param records The records, by stream, part and index in the part (as a survey's locations give them).
    /// @return Their texts by name, as [#read] names them, and notes on those not read.
    /// @throws ToolRefusal if the user may not view data.
    Texts readRecords(final Map<Long, Map<Integer, Set<Long>>> records) {
        return readExamples(records, List.of(), Long.MAX_VALUE, said -> {
        }).texts();
    }

    /// As [#readRecords(Map)], each part split once for all its records (seen in a timed reproduction, 2026-12-07:
    /// each record split its part again, 49 s of a call against 0.7 s split once), and the records read no more
    /// than a budget's characters in all, taken in the order given (decided by the user 2026-12-07: breadth-first,
    /// so a rare kind of event keeps its example, [SampleCover.Read#examplesInOrder()]): a record whose text doesn't
    /// fit what is left is left out and counted, and once the budget is spent the rest are left out unread, their
    /// parts not split. A part is split the first time one of its records is reached, for all of its records given,
    /// so it is split once whatever the order; the texts are put together by stream and part as given.
    ///
    /// @param records  The records, by stream, part and index in the part (as a survey's locations give them).
    /// @param order    The records (stream, part, record) in the order they are taken from the budget; those given
    ///                 and not in it are taken after it, by stream, part and index as given.
    /// @param budget   The most characters of the records read, in all.
    /// @param progress Told how far the reading has got, now and then.
    /// @return Their texts by name, as [#read] names them, notes on those not read, and those the budget left out.
    /// @throws ToolRefusal if the user may not view data.
    /// @throws stroom.ai.impl.workspace.ToolTimeoutException if the call's time is up or it was cancelled.
    Examples readExamples(final Map<Long, Map<Integer, Set<Long>>> records,
                          final List<List<Long>> order,
                          final long budget,
                          final Consumer<String> progress) {
        if (!documentAccess.canViewData()) {
            throw new ToolRefusal(NO_VIEW_DATA);
        }
        final Set<List<Long>> given = new LinkedHashSet<>();
        records.forEach((streamId, parts) -> parts.forEach((part, indexes) -> indexes.forEach(index ->
                given.add(List.of(streamId, (long) part, index)))));
        final Set<List<Long>> taking = new LinkedHashSet<>();
        order.stream().filter(given::contains).forEach(taking::add);
        taking.addAll(given);
        final Reading reading = new Reading(budget);
        final Map<List<Long>, PartRead> parts = new LinkedHashMap<>();
        final Set<List<Long>> kept = new LinkedHashSet<>();
        final List<List<Long>> cut = new ArrayList<>();
        final int longest = sampling().getMaxEventChars();
        for (final List<Long> location : taking) {
            ToolDeadline.check();
            if (reading.used >= budget) {
                cut.add(location);
                continue;
            }
            final List<Long> at = location.subList(0, 2);
            PartRead partRead = parts.get(at);
            if (partRead == null) {
                progress.accept("Reading example records: " + thousands(kept.size() + cut.size()) + " of "
                                + thousands(taking.size()));
                partRead = split(location.get(0), location.get(1).intValue(),
                        records.get(location.get(0)).get(location.get(1).intValue()), longest);
                parts.put(at, partRead);
            }
            if (reading.fits(partRead.found(location.get(2)))) {
                kept.add(location);
            } else {
                cut.add(location);
            }
        }
        final Map<String, String> texts = new LinkedHashMap<>();
        final List<String> notes = new ArrayList<>();
        records.forEach((streamId, partsGiven) -> partsGiven.forEach((part, indexes) -> {
            final PartRead partRead = parts.get(List.of(streamId, (long) part));
            if (partRead != null) {
                partText(partRead, indexes.stream()
                        .filter(index -> kept.contains(List.of(streamId, (long) part, index)))
                        .toList(), texts, notes);
            }
        }));
        return new Examples(new Texts(texts, notes), List.copyOf(cut));
    }

    // A part's records given, split once: each one's text as split (null for each where the part is one record), or
    // nothing where the part can't be read.
    private PartRead split(final long streamId, final int part, final Set<Long> indexes, final int longest) {
        String name = "stream " + streamId + " part " + part;
        try {
            if (streamReader.partCount(streamId) <= 1) {
                name = "stream " + streamId;
            }
            final Map<Long, Map<String, Object>> split = streamReader.splitRawEach(streamId, part, indexes,
                    longest);
            final Map<Long, Map<String, Object>> found = new LinkedHashMap<>();
            for (final long index : indexes) {
                found.put(index, split == null
                        ? wholePartRecord(streamId, part, index, longest)
                        : split.getOrDefault(index, Map.of()));
            }
            return new PartRead(name, indexes, found);
        } catch (final ToolTimeoutException | TaskTerminatedException e) {
            throw e;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Records of stream {} part {} not read: {}", streamId, part,
                    e.getMessage()));
            return new PartRead(name, indexes, Map.of());
        }
    }

    // A part Stroom holds as one record, as a split record: its text the one record, or none.
    private Map<String, Object> wholePartRecord(final long streamId,
                                                final int part,
                                                final long index,
                                                final int longest) {
        return Map.of("records", wholePart(streamId, part, index, longest));
    }

    // A part's records kept put together as the stream holds them, by the part's name; or a note why they aren't.
    private static void partText(final PartRead partRead,
                                 final List<Long> kept,
                                 final Map<String, String> texts,
                                 final List<String> notes) {
        final List<String> lines = new ArrayList<>();
        final List<String> contained = new ArrayList<>();
        String header = null;
        String container = null;
        boolean timedOut = false;
        for (final long index : partRead.indexes()) {
            timedOut = timedOut || Boolean.TRUE.equals(partRead.split().getOrDefault(index, Map.of())
                    .get(StreamReader.TIMED_OUT));
        }
        for (final long index : kept) {
            final Map<String, Object> one = partRead.split().getOrDefault(index, Map.of());
            final List<String> found = partRead.found(index);
            if (one.get("header") instanceof final String line) {
                header = line;
            }
            if (one.get(StreamReader.CONTAINER) instanceof final String held) {
                container = held;
                contained.addAll(found);
                continue;
            }
            found.stream().filter(record -> record.indexOf('\n') < 0 && record.indexOf('\r') < 0)
                    .forEach(lines::add);
        }
        final String name = partRead.name();
        if (timedOut) {
            notes.add(name + ": " + TIME_RAN_OUT + " its example records were read, so some of them aren't");
        }
        if (container != null && !contained.isEmpty()) {
            texts.put(name, RecordSplitter.inContainer(container, contained) + "\n");
            return;
        }
        if (lines.isEmpty()) {
            if (!kept.isEmpty()) {
                notes.add(name + ": its example records " + partRead.indexes()
                          + " can't be read alone (not one line each)");
            }
            return;
        }
        texts.put(name, (header == null
                ? ""
                : header + "\n") + String.join("\n", lines) + "\n");
    }

    /// @param texts Texts read.
    /// @return True if the call's time cut any of them short ([#read], [#readExamples]): what was read is not all
    /// that would be.
    static boolean timedOut(final Texts texts) {
        return texts.notes().stream().anyMatch(note -> note.contains(TIME_RAN_OUT));
    }

    // A part Stroom holds as one record (its text one record, as the splitter reads it): record 0 is the part.
    private List<String> wholePart(final long streamId, final int part, final long index, final int longest) {
        if (index != 0) {
            return List.of();
        }
        final StreamReader.RawText raw = streamReader.rawText(streamId, part, longest);
        return raw.truncated() || ToolText.isBlank(raw.text())
                ? List.of()
                : List.of(ToolText.rstrip(raw.text()));
    }

    /// @param streamId A sample stream.
    /// @return Its receipt headers (what `stroom:meta()` reads, e.g. `RemoteFile`), or none when they can't be read.
    Map<String, String> receiptHeaders(final long streamId) {
        try {
            final Object attributes = streamReader.streamAttributes(streamId).get("attributes");
            final Map<String, String> headers = new LinkedHashMap<>();
            if (attributes instanceof final Map<?, ?> map) {
                map.forEach((key, value) -> headers.put(String.valueOf(key), String.valueOf(value)));
            }
            return headers;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Stream {}'s receipt headers can't be read: {}", streamId,
                    e.getMessage()));
            return Map.of();
        }
    }

    /// Each part's meta headers (what `stroom:meta('Key')` reads while the part is processed), the streams' parts in
    /// order, at most [PartAttributes#MOST_PARTS] in all: a part whose headers can't be read is counted as carrying
    /// none.
    ///
    /// @param streamIds Sample streams.
    /// @return Each part's headers.
    List<Map<String, String>> partHeaders(final List<Long> streamIds) {
        final PartAttributes attributes = new PartAttributes(streamReader);
        final List<Map<String, String>> out = new ArrayList<>();
        for (final long streamId : NullSafe.list(streamIds)) {
            final int parts = partCount(streamId);
            for (int part = 0; part < parts && out.size() < PartAttributes.MOST_PARTS; part++) {
                out.add(attributes.of(streamId, part));
            }
        }
        return out;
    }

    // How many parts a stream has; one when that can't be told.
    private int partCount(final long streamId) {
        try {
            return Math.max(1, streamReader.partCount(streamId));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Stream {}'s parts can't be counted: {}", streamId, e.getMessage()));
            return 1;
        }
    }


    // --------------------------------------------------------------------------------


    /// Sample streams' text.
    ///
    /// @param texts   Each stream's text, by name (`stream <id>`).
    /// @param notes   What was left out or read only in part, or read through its bytes.
    /// @param cut     The parts not read whole (read only to the most a sample holds, or events left out).
    /// @param skipped The events left out as too long to sample, by the name of the part they are in.
    record Texts(Map<String, String> texts, List<String> notes, List<Cut> cut, List<Skipped> skipped) {

        /// @param texts Each stream's text, by name.
        /// @param notes What was cut short, or read through its bytes.
        Texts(final Map<String, String> texts, final List<String> notes) {
            this(texts, notes, List.of(), List.of());
        }

        /// @param texts Each stream's text, by name.
        /// @param notes What was cut short, or read through its bytes.
        /// @param cut   The parts not read whole.
        Texts(final Map<String, String> texts, final List<String> notes, final List<Cut> cut) {
            this(texts, notes, cut, List.of());
        }
    }


    /// Events left out of a part's sample as too long to sample.
    ///
    /// @param name   The part's text's name, as in [Texts#texts()].
    /// @param events What was left out.
    record Skipped(String name, PartSampler.SkippedEvents events) {

    }


    // What one call's reading gathers.
    private record Read(Map<String, String> texts, List<String> notes, List<Cut> cut, List<Skipped> skipped) {

    }


    /// Example records read ([#readExamples]).
    ///
    /// @param texts Their texts by name, and notes on those not read.
    /// @param cutAt Those left out, past the budget (stream, part, record).
    record Examples(Texts texts, List<List<Long>> cutAt) {

        /// @return How many were left out, past the budget.
        int cut() {
            return cutAt.size();
        }
    }


    // A part's records given, split once for all of them.
    //
    // name:    Its text's name, as [#read] names it.
    // indexes: Its records given.
    // split:   Each record's split (its records, header, container, whether the time ran out), by its index; none
    //          where the part couldn't be read.
    private record PartRead(String name, Set<Long> indexes, Map<Long, Map<String, Object>> split) {

        // A record's text, as found in the part.
        private List<String> found(final long index) {
            return NullSafe.list(JsonValues.strings(split.getOrDefault(index, Map.of()).get("records")));
        }
    }


    // What reading examples has used of its budget.
    private static final class Reading {

        private final long budget;
        private long used;

        private Reading(final long budget) {
            this.budget = budget;
        }

        // True if a record's text fits what is left of the budget, taken from it.
        private boolean fits(final List<String> found) {
            final long characters = found.stream().mapToLong(String::length).sum();
            if (characters > 0 && used + characters > budget) {
                return false;
            }
            used += characters;
            return true;
        }
    }


    /// Texts read through a build's scope.
    ///
    /// @param texts The scope's texts.
    /// @param said  What was kept and left out, for the tool's result.
    record Scoped(Texts texts, Map<String, Object> said) {

    }


    /// A part not read whole: read only to the most a sample holds, or with events left out.
    ///
    /// @param name   Its text's name in [Texts#texts()].
    /// @param stream The stream.
    /// @param part   The part, from 0.
    record Cut(String name, long stream, int part) {

    }
}
