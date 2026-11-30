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

import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SourceTypeFields;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamReader.RawHead;
import stroom.meta.shared.Meta;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/// The values of survey_feed's source type field candidates counted over more of each stream than its head: a few
/// windows spread through the stream past the head, only the candidates' fields read in them (counted, not
/// profiled), with a cap on the characters read a stream and in all. Seen in user testing (2026-11-30): a feed of
/// 4-5 MB streams whose records sometimes held large XML fragments, so each head held few records from a stream's
/// first minutes, and the form offered 2, then 3, of a field's 6 values, saying nothing of more.
final class SourceValueCounts {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SourceValueCounts.class);

    /// The most windows read past a stream's head.
    static final int WINDOWS = 4;
    /// The most characters in a window.
    static final int WINDOW_CHARS = 250_000;
    /// The most characters read past the heads, over every stream.
    static final int MAX_CHARS = 4_000_000;
    /// The most records counted in a window.
    static final int WINDOW_RECORDS = 2_000;
    // The values an option names; the rest said as "+N more".
    private static final int VALUES_SAID = 4;

    private SourceValueCounts() {
        // Static only.
    }

    /// Counts the candidates' values over windows past each stream's head, added to their counts in the heads.
    ///
    /// @param reader      Reads the windows.
    /// @param candidates  The candidates, as found in the heads.
    /// @param headRecords The records read from the heads, every stream's together.
    /// @param heads       The streams whose heads were read, in order, each with its head and how its records
    ///                    were split (null where they weren't structured).
    /// @param picked      How many streams the candidates were to be read from.
    /// @param timeIsUp    True once the call's time is up: nothing more is read.
    /// @return The candidates with their counts over everything read, and how much that was.
    static Counted count(final StreamReader reader,
                         final List<SourceTypeFields.Candidate> candidates,
                         final List<Map<String, Object>> headRecords,
                         final List<Head> heads,
                         final int picked,
                         final BooleanSupplier timeIsUp) {
        final List<String> fields = candidates.stream()
                .filter(candidate -> !candidate.combination())
                .map(SourceTypeFields.Candidate::field)
                .toList();
        final Map<String, Map<String, Integer>> added = new LinkedHashMap<>();
        fields.forEach(field -> added.put(field, new LinkedHashMap<>()));
        int records = headRecords.size();
        int streams = 0;
        long chars = 0;
        boolean stopped = false;
        for (final Head head : heads) {
            if (stopped) {
                break;
            }
            if (!head.raw().truncated() || head.chunk() == null || fields.isEmpty()) {
                // Read whole already (or nothing to count in it): its head's counts are its own.
                streams++;
                continue;
            }
            final List<StreamReader.Window> windows = windows(reader, head);
            for (final StreamReader.Window window : windows) {
                if (timeIsUp.getAsBoolean() || chars >= MAX_CHARS) {
                    stopped = true;
                    break;
                }
                chars += window.text().length();
                for (final Map<String, Object> record : parsed(head.chunk(), window.text())) {
                    records++;
                    for (final String field : fields) {
                        final String value = SourceTypeFields.valueOf(record, field);
                        if (value != null) {
                            added.get(field).merge(value, 1, Integer::sum);
                        }
                    }
                }
            }
            if (!stopped) {
                streams++;
            }
        }
        final List<SourceTypeFields.Candidate> counted = candidates.stream()
                .map(candidate -> candidate.combination()
                        ? candidate
                        : withCounts(candidate, added.get(candidate.field())))
                .toList();
        return new Counted(counted, records, streams, Math.max(picked, streams));
    }

    /// How the form offers a candidate: its field, how many values it has in how many records of how many streams,
    /// and its commonest values with the share of the records holding each, e.g. `event>appender_ref (6 values in
    /// 1,850 records of 5 streams: a 41%, b 22%, c 9%, d 8%, +2 more)`. Where the call's time ran out before every
    /// stream was read, it says how many were (`read from 1 of 5 streams`), not offering the values as all there
    /// are. A pair of readings is offered by its own label.
    ///
    /// @param candidate A candidate, counted ([#count]).
    /// @param counted   What was read.
    /// @return The option.
    static String option(final SourceTypeFields.Candidate candidate, final Counted counted) {
        if (candidate.combination()) {
            return candidate.label();
        }
        final int size = candidate.values().size();
        final List<String> shares = new ArrayList<>();
        for (final String value : candidate.values().subList(0, Math.min(VALUES_SAID, size))) {
            shares.add(value + " " + percent(candidate.counts().getOrDefault(value, 0), counted.records()));
        }
        if (size > VALUES_SAID) {
            shares.add("+" + (size - VALUES_SAID) + " more");
        }
        final String streams = counted.streams() < counted.picked()
                ? "read from " + counted.streams() + " of " + counted.picked() + " streams"
                : "of " + plural(counted.streams(), "stream");
        return candidate.field() + " (" + plural(size, "value") + " in " + plural(counted.records(), "record") + " "
               + streams + ": " + String.join(", ", shares) + ")";
    }

    // The windows past a stream's head; none when it can't be read further.
    private static List<StreamReader.Window> windows(final StreamReader reader, final Head head) {
        try {
            return Objects.requireNonNullElse(reader.readWindows(head.stream().getId(), 0,
                    head.raw().text().getBytes(StandardCharsets.UTF_8).length, WINDOWS, WINDOW_CHARS), List.of());
        } catch (final RuntimeException e) {
            // A StreamReadException among them: only the heads' counts are had.
            LOGGER.debug(() -> LogUtil.message("No source type values counted past the head of stream {}: {}",
                    head.stream().getId(), e.getMessage()));
            return List.of();
        }
    }

    // A window's records, read as its stream's head was (its header first, for delimited text); none where it reads
    // otherwise.
    private static List<Map<String, Object>> parsed(final RecordSplitter.Chunk head, final String text) {
        try {
            final RecordSplitter.Chunk chunk = RecordSplitter.splitAs(head.format(), head.header() == null
                    ? text
                    : head.header() + "\n" + text, WINDOW_RECORDS, false);
            if (!chunk.format().equals(head.format()) || !Objects.equals(chunk.header(), head.header())) {
                return List.of();
            }
            return chunk.parsed() == null
                    ? List.of()
                    : chunk.parsed().stream().filter(Objects::nonNull).toList();
        } catch (final RuntimeException e) {
            return List.of();
        }
    }

    // The candidate with the values counted past the heads added, its values commonest first.
    private static SourceTypeFields.Candidate withCounts(final SourceTypeFields.Candidate candidate,
                                                         final Map<String, Integer> added) {
        if (added == null || added.isEmpty()) {
            return candidate;
        }
        final Map<String, Integer> counts = new LinkedHashMap<>(candidate.counts());
        added.forEach((value, count) -> counts.merge(value, count, Integer::sum));
        final List<String> values = new ArrayList<>(candidate.values());
        counts.keySet().stream().filter(value -> !values.contains(value)).forEach(values::add);
        // Commonest first; a tie in the order first met.
        final List<String> ordered = values.stream()
                .sorted(Comparator.comparingInt((String value) -> counts.getOrDefault(value, 0)).reversed())
                .toList();
        final int holding = candidate.records() + added.values().stream().mapToInt(Integer::intValue).sum();
        return new SourceTypeFields.Candidate(candidate.field(), ordered, counts, holding, candidate.separation(),
                candidate.holdsKinds(), candidate.formats(), candidate.noValue(), candidate.combined());
    }

    private static String percent(final int count, final int records) {
        if (records <= 0) {
            return "0%";
        }
        final long rounded = Math.round(100.0 * count / records);
        return rounded == 0 && count > 0
                ? "<1%"
                : rounded + "%";
    }

    private static String plural(final int count, final String noun) {
        return String.format(Locale.ROOT, "%,d", count) + " " + noun + (count == 1
                ? ""
                : "s");
    }


    // --------------------------------------------------------------------------------


    /// A stream whose head the candidates were read from.
    ///
    /// @param stream The stream.
    /// @param raw    Its head, as read.
    /// @param chunk  How its head's records were split, or null where they weren't structured.
    record Head(Meta stream, RawHead raw, RecordSplitter.Chunk chunk) {

    }

    /// The candidates counted, and over how much.
    ///
    /// @param candidates The candidates, their values counted over every record read.
    /// @param records    The records read: the heads' and the windows'.
    /// @param streams    The streams read as far as they are to be (each head, and windows past it).
    /// @param picked     The streams the candidates were to be read from.
    record Counted(List<SourceTypeFields.Candidate> candidates, int records, int streams, int picked) {

    }
}
