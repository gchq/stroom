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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The survey record: a Documentation document per surveyed feed, readable by people and by survey_feed. Its
/// format is what is stored, so it changes only in ways a survey document already kept still reads.
///
/// The document shows which kinds of event the feed holds (counts, shares, streams, examples with where they are),
/// and ends with a fenced JSON block that survey_feed reads back to carry on where the last survey stopped: which
/// streams were read, which shapes are known, and which kinds the user chose to leave untranslated
/// (set_shape_handling). Example records are stored as they are; who can read them is down to the permissions on
/// the folder the document lives in, as for the feed's data.
///
/// The state is JSON: `feed`, `format`, `time_range` (`oldest`, `newest`), `streams_read`, `saturated`, `surveys`
/// (each `at`, `streams`, `records`, `new_shapes`), `shapes` (by signature: `count`, `streams`, `examples` with
/// `text` and `location`, `first_seen`, and for an aggregated feed `source_values`), `handling` (by signature:
/// `handling`, `reason`, `at`), and for an aggregated feed `source_types` ([SourceTypeProfiles], with the build's
/// scope), `scope_read` (what each stream was read for), and `window` ([#WINDOW]) for a survey of a window of time.
public final class SurveyDoc {

    /// The fenced block holding the state.
    public static final Pattern STATE_FENCE = ToolText.re("```json survey-state\\n(.*?)\\n```", Pattern.DOTALL);
    /// The most characters of an example record kept.
    public static final int MAX_EXAMPLE_CHARS = 4000;
    /// The most shape locations a survey state keeps ([Shapes#LOCATIONS]): past them, a shape keeps one.
    public static final int MOST_LOCATIONS = 1_500;
    /// The streams read only in part, in a survey's result and its state: a survey with no streams left to pick
    /// isn't complete while one of them is unsettled.
    public static final String STREAMS_IN_PART = "streams_in_part";
    /// The streams read short of the depth the survey reads them to, in a survey's result and its state: a part of
    /// one was skipped (it read as another format than the survey's) or couldn't be split into records. Such a
    /// stream is read in part ([#STREAMS_IN_PART]) and never counts as read for a build's sample (seen in user
    /// testing, 2026-12-04: a part of another format skipped, and its stream said read whole). One read again in
    /// full later leaves it.
    public static final String SHORT_OF_SAMPLE = "short_of_sample";
    /// The key, in a survey_feed call's result and the state, for the streams of a build's sample a call's time cut
    /// short (decided by the user, 2026-12-04), by stream id, each with how far it was read (`parts`, `records`,
    /// `windows`) and the calls since that read no further of it (`stalls`): still to read, so a later call reads it
    /// again, and it doesn't count as read for the sample until one reads it to the survey's depth.
    public static final String CUT_SHORT = "cut_short";
    /// The key, in a survey_feed call's result and the state, for the streams of a build's sample read as far as a
    /// call can (decided by the user, 2026-12-04): cut short by the calls' time, and calls in a row read no further
    /// of them ([#CUT_SHORT]'s `stalls`). By stream id, each with how far it was read: said, and no longer holding
    /// the sample's gate shut, as a stream Stroom can't read doesn't.
    public static final String AS_FAR_AS_A_CALL_CAN = "read_as_far_as_a_call_can";
    /// The key, in a survey_feed call's result and the state, for an aggregated feed's source type census (decided
    /// by the user, 2026-12-04): the source type field's values counted over the whole of the build's sample before
    /// the user chooses the build's group. A call's census takes the place of the one kept (it is made from it).
    public static final String CENSUS = "census";
    /// The state's key for the fields that tell the kinds of event apart: `fields` (a list; [KindFields#ONE_KIND]
    /// alone for one kind) and `by` (`user` or `tool`); or, for an aggregated feed, `by` [#WITHIN_SOURCE_TYPES],
    /// `fields` empty and `within` the source type field ([#kindsWithinSourceTypes(String)]).
    public static final String KIND_FIELDS = "kind_fields";
    /// The key, in a survey_feed call's result and the state, for the fields named like kind fields whose values
    /// turned out each a record's own (an id, a counter: [Shapes#notKinds()]): records are not signed by them, and
    /// shapes kept signed by them are merged (seen in chat 211, 2026-12-05: a per-message id made 252 kinds of one
    /// record each).
    public static final String NOT_KINDS = "not_kind_fields";
    /// The key, on an example the state keeps, for how many of its long free-text values were cut
    /// ([ExampleValues]): the record isn't the stream's text any more, which its location says where to read.
    public static final String VALUES_CUT = "values_cut";
    /// The `by` of [#KIND_FIELDS] that says the kinds of event are told apart within each source type, not across
    /// the feed: catalogue_event_types catalogues the event types over the build's scope's records.
    public static final String WITHIN_SOURCE_TYPES = "source_types";
    /// The state's key for the streams read only in part that couldn't be read further in a call, which the user
    /// chose to stop at: settled, as a part read deeper and stopped is.
    public static final String STOPPED_STREAMS = "stopped_streams";
    /// The key, in a survey_feed call's result and the state, for the streams Stroom couldn't read (every part
    /// tried failed): tried, so not read again while their status stays as it was, and said apart from those read.
    public static final String UNREADABLE = "unreadable";
    /// The key, in a survey_feed call's result and the state, for the status each [#UNREADABLE] stream had when
    /// it was tried (e.g. `Unlocked`), by stream id: one whose status has changed since is tried again.
    public static final String UNREADABLE_STATUS = "unreadable_status";
    /// A kept shape's key for the kinds of event (the earlier shapes' signatures) its text template widens: a known
    /// kind under a wider template, not a new kind ([#kindsOf]).
    public static final String WIDENS = "widens";
    /// The state's key for the user's going ahead with the survey as it is (`at`, `streams_read`): covered as far
    /// as they chose, until reading on finds a new kind of event.
    public static final String ACCEPTED = "accepted";
    /// The state's key for the records read in each envelope format, where a survey read more than one (each part
    /// is read in its own format: decided 2026-12-04, a format per source type).
    public static final String FORMATS = "formats";
    /// The state's key for where its records were read, when not as the parser reads them:
    /// [#AT_TRANSLATION_INPUT] for a pipeline described in place (or copied) whose translation a pre-processor
    /// feeds. A survey of the raw records no longer counts for such a build (decided 2026-11-25).
    public static final String READ_AT = "read_at";
    /// [#READ_AT]'s value: at the translation's input, the pre-processor's output.
    public static final String AT_TRANSLATION_INPUT = "translation_input";
    /// The state's key for the streams a call the user agreed to survey the feed with, below the default.
    public static final String FEWER_STREAMS = "fewer_streams";
    /// The state's key for what each stream read was read for, by its id: the source types of the build's scope it
    /// was read through ([SourceTypeScope#signature()]), or [SourceTypeScope#ALL] for every one. A stream read with
    /// no entry was read before scopes were kept: for every source type.
    public static final String SCOPE_READ = "scope_read";
    /// The key, in a survey_feed call's result and the state, for the window of time the survey read every stream
    /// of (survey_feed `time_from`/`time_to` or `latest_hours`): in the state, `from` and `to`, ISO times, null for an
    /// end left open (the result says them as `time_from` and `time_to`, as they are given). The state keeps its
    /// windows' earliest start and latest end, and only for a survey that read by windows from its first call: one
    /// that read a spread over the feed's life first has none.
    public static final String WINDOW = "window";
    /// The state's key for the build's survey sample as survey_feed's reply says it (what was chosen, how, its cap
    /// and coverage; no stream ids): the plan says it where processing defaults to it.
    public static final String SAMPLE = "sample";

    /// The state's key for the survey's field blocks ([FieldBlocks#toState()]): the fields of the records read, in
    /// blocks of identical presence, numbered from 1; each kind counts its records by block ([KindEntries]).
    public static final String FIELD_BLOCKS = "field_blocks";
    /// The state's key for the fields past [FieldBlocks#MOST_FIELDS] counted, not placed in blocks.
    public static final String FIELDS_UNTRACKED = "fields_untracked";
    /// The key, in a survey_feed call's result as [#merge] takes it (never said), for the blocks the call's records
    /// split, new block to the block it split from: the kinds kept split alike before the call's are added.
    public static final String BLOCK_SPLITS = "block_splits";
    /// The most characters of example records a survey state keeps before each kind keeps only one more, cut short
    /// (decided by the user, 2026-12-15), so the document stays small whatever is read.
    public static final int MOST_EXAMPLE_CHARS = 1_500_000;
    /// The most characters of an example record kept once a survey keeps [#MOST_EXAMPLE_CHARS] of them.
    public static final int SHORT_EXAMPLE_CHARS = 1_000;
    /// The most characters of a survey document: past them, examples' text is left out, commonest kind first, their
    /// locations kept (unreached while the caps hold: a guard, never a refusal to save).
    public static final int MAX_DOC_CHARS = 4_000_000;

    /// The survey doc's section listing every value of each kind field.
    public static final String KIND_VALUES_HEADING = "## Kind values";
    // What the survey says of kinds told apart within source types.
    private static final String WITHIN_SAID = "The event types are told apart within each source type, not "
                                              + "across the feed: catalogue_event_types catalogues them over the "
                                              + "build's own source types' records.";

    // A window's ends ([#WINDOW]).
    private static final String WINDOW_FROM = "from";
    private static final String WINDOW_TO = "to";
    // A call's result's window's ends, named as survey_feed's arguments are (survey_feed's SurveyWindow).
    private static final String RESULT_WINDOW_FROM = "time_from";
    private static final String RESULT_WINDOW_TO = "time_to";

    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final Pattern WHITESPACE = ToolText.re("\\s+");

    private SurveyDoc() {
        // Static methods only.
    }

    /// @param feed A feed's name.
    /// @return The name of its survey document.
    public static String docName(final String feed) {
        return FeedDocNames.name(feed, FeedDocNames.SURVEY);
    }

    /// @param instant A time.
    /// @return It as the survey record writes times, e.g. `2026-10-22T09:30:00Z`.
    public static String at(final Instant instant) {
        return AT.format(instant);
    }

    /// @param markdown A survey document's text, or null.
    /// @return The survey state its fenced block holds, or null if it has none (or it isn't JSON).
    @SuppressWarnings("unchecked")
    public static Map<String, Object> readState(final String markdown) {
        final Matcher match = STATE_FENCE.matcher(markdown == null
                ? ""
                : markdown);
        if (!match.find()) {
            return null;
        }
        try {
            final Object state = ToolJson.loads(match.group(1));
            return state instanceof Map
                    ? (Map<String, Object>) state
                    : null;
        } catch (final ToolJson.JsonDecodeException e) {
            return null;
        }
    }

    /// @param state A survey state.
    /// @return Every stream it names: those read, those its shapes were seen in, and those its examples are in.
    public static Set<Long> streams(final Map<String, Object> state) {
        final Set<Long> ids = new TreeSet<>();
        JsonValues.listOrEmpty(state.get("streams_read")).forEach(id -> addId(ids, id));
        JsonValues.mapOrEmpty(state.get("shapes")).values().forEach(shape -> {
            if (shape instanceof final Map<?, ?> map) {
                JsonValues.listOrEmpty(map.get("streams")).forEach(id -> addId(ids, id));
                JsonValues.listOrEmpty(map.get("examples")).forEach(example -> addId(ids, streamOf(example)));
            }
        });
        return ids;
    }

    /// The state without streams that are gone (deleted, or no longer there). Seen in testing: a feed's streams
    /// deleted part-way through a build and uploaded again; the shapes the survey knew kept examples only in the
    /// deleted streams, so a later survey took them as known and gave no locations to step them at. So the gone
    /// streams are no longer read; a shape's examples in them are dropped; a shape left with no example is dropped,
    /// to be found again (how the user said to handle it is kept, by signature); and the survey is no longer
    /// covered.
    ///
    /// @param state A survey state.
    /// @param gone  The streams that are gone.
    /// @return A copy of the state without them, or the state itself if it names none of them.
    @SuppressWarnings("unchecked")
    public static Map<String, Object> withoutStreams(final Map<String, Object> state, final Set<Long> gone) {
        if (gone.isEmpty() || Collections.disjoint(streams(state), gone)) {
            return state;
        }
        final Map<String, Object> kept = new LinkedHashMap<>(state);
        kept.put("streams_read", new ArrayList<>(JsonValues.listOrEmpty(state.get("streams_read")).stream()
                .filter(id -> !gone.contains(idOf(id)))
                .toList()));
        kept.put(STREAMS_IN_PART, new ArrayList<>(JsonValues.listOrEmpty(state.get(STREAMS_IN_PART)).stream()
                .filter(id -> !gone.contains(idOf(id)))
                .toList()));
        final Map<String, Object> shapes = new LinkedHashMap<>();
        JsonValues.mapOrEmpty(state.get("shapes")).forEach((signature, shape) -> {
            if (!(shape instanceof final Map<?, ?> map)) {
                return;
            }
            final List<Object> examples = JsonValues.listOrEmpty(map.get("examples")).stream()
                    .filter(example -> !gone.contains(idOf(streamOf(example))))
                    .toList();
            if (examples.isEmpty()) {
                return;
            }
            final Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) map);
            copy.put("examples", new ArrayList<>(examples));
            if (map.get(Shapes.LOCATIONS) != null) {
                copy.put(Shapes.LOCATIONS, new ArrayList<>(JsonValues.listOrEmpty(map.get(Shapes.LOCATIONS)).stream()
                        .filter(location -> !gone.contains(idOf(location instanceof final Map<?, ?> at
                                ? at.get("stream")
                                : null)))
                        .toList()));
            }
            copy.put("streams", new ArrayList<>(JsonValues.listOrEmpty(map.get("streams")).stream()
                    .filter(id -> !gone.contains(idOf(id)))
                    .toList()));
            shapes.put(String.valueOf(signature), copy);
        });
        kept.put("shapes", shapes);
        kept.put("saturated", false);
        return kept;
    }

    private static Object streamOf(final Object example) {
        return example instanceof final Map<?, ?> map && map.get("location") instanceof final Map<?, ?> location
                ? location.get("stream")
                : null;
    }

    private static void addId(final Set<Long> ids, final Object id) {
        final Long value = idOf(id);
        if (value != null) {
            ids.add(value);
        }
    }

    private static Long idOf(final Object id) {
        return id instanceof final Number number
                ? number.longValue()
                : null;
    }

    /// The kinds of event named (decided by the user, 2026-12-15): a kind's key, its kind pairs (`Operation=Send`, or
    /// `Workload=Exchange` naming every kind holding that pair, all of them shown in the table the user confirms), or
    /// text found in exactly one key (`loggerName=org.jgroups`, a text template's words).
    ///
    /// @param state A survey state.
    /// @param names Keys, pairs, or text in them.
    /// @return The kinds' keys, each once, in order.
    /// @throws ToolRefusal for a name naming no kind, or text found in several.
    public static List<String> resolve(final Map<String, Object> state, final List<String> names) {
        final Map<String, Object> shapes = shapes(state);
        final Set<String> out = new LinkedHashSet<>();
        for (final String name : names) {
            if (shapes.containsKey(name)) {
                out.add(name);
                continue;
            }
            final List<String> asked = KindKeys.pairs(name.strip());
            if (!asked.isEmpty()) {
                final List<String> holding = shapes.keySet().stream()
                        .filter(key -> KindKeys.pairs(key).containsAll(asked))
                        .toList();
                if (!holding.isEmpty()) {
                    out.addAll(holding);
                    continue;
                }
            }
            final List<String> hits = shapes.keySet().stream().filter(signature -> signature.contains(name)).toList();
            if (hits.size() != 1) {
                throw new ToolRefusal("'" + name + "' matches " + hits.size() + " kinds of event in the survey"
                                      + (hits.isEmpty()
                        ? ""
                        : " (" + String.join("; ", hits.stream().limit(5).map(hit -> ToolText.head(hit, 80))
                        .toList()) + (hits.size() > 5
                        ? "; ..."
                        : "") + ")")
                                      + "; give a kind as survey_feed's kinds give it, or its pairs (Operation=Send)");
            }
            out.add(hits.getFirst());
        }
        return new ArrayList<>(out);
    }

    /// Records that kinds of event are left untranslated (drop), or are translated again (translate).
    ///
    /// @param state      A survey state, changed in place.
    /// @param signatures The kinds' signatures.
    /// @param handling   `drop` or `translate`.
    /// @param reason     Why, in the user's words.
    /// @param at         When, as [#at(Instant)] writes it.
    @SuppressWarnings("unchecked")
    public static void setHandling(final Map<String, Object> state,
                                   final List<String> signatures,
                                   final String handling,
                                   final String reason,
                                   final String at) {
        final Map<String, Object> kept = (Map<String, Object>) state.computeIfAbsent("handling",
                k -> new LinkedHashMap<String, Object>());
        for (final String signature : signatures) {
            if ("drop".equals(handling)) {
                kept.put(signature, SampleProfiler.map("handling", "drop", "reason", reason, "at", at));
            } else {
                kept.remove(signature);
            }
        }
    }

    /// @param state A survey state, or null.
    /// @return Signature to reason, for the kinds of event the user chose to leave untranslated.
    public static Map<String, String> dropped(final Map<String, Object> state) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (state == null || !(state.get("handling") instanceof final Map<?, ?> handling)) {
            return out;
        }
        handling.forEach((signature, value) -> {
            if (value instanceof final Map<?, ?> entry && "drop".equals(entry.get("handling"))) {
                out.put((String) signature, ToolText.str(entry.get("reason")));
            }
        });
        return out;
    }

    /// Adds one survey_feed call to the record, now: counts add up, examples are kept up to the limit.
    ///
    /// @param state            The record's state so far, changed in place, or null for a new record.
    /// @param result           The call's result: `feed`, `format`, `time_range`, `streams_read`, `saturated`,
    ///                         `records_read` and `new_shapes`.
    /// @param shapes           The call's shapes, by signature (see [Shapes#shapes()]).
    /// @param examplesPerShape The most examples kept a shape.
    /// @return The state.
    public static Map<String, Object> merge(final Map<String, Object> state,
                                            final Map<String, Object> result,
                                            final Map<String, Map<String, Object>> shapes,
                                            final int examplesPerShape) {
        return merge(state, result, shapes, examplesPerShape, at(Instant.now()));
    }

    /// Adds one survey_feed call to the record: counts add up, examples are kept up to the limit.
    ///
    /// @param state            The record's state so far, changed in place, or null for a new record.
    /// @param result           The call's result: `feed`, `format`, `time_range`, `streams_read`, `saturated`,
    ///                         `records_read` and `new_shapes`.
    /// @param shapes           The call's shapes, by signature (see [Shapes#shapes()]).
    /// @param examplesPerShape The most examples kept a shape.
    /// @param now              When, as [#at(Instant)] writes it.
    /// @return The state.
    @SuppressWarnings("unchecked")
    public static Map<String, Object> merge(final Map<String, Object> state,
                                            final Map<String, Object> result,
                                            final Map<String, Map<String, Object>> shapes,
                                            final int examplesPerShape,
                                            final String now) {
        final Map<String, Object> merged = state != null && !state.isEmpty()
                ? state
                : SampleProfiler.map("feed", result.get("feed"), "format", result.get("format"),
                        "streams_read", new ArrayList<>(), "surveys", new ArrayList<>(),
                        "shapes", new LinkedHashMap<String, Object>());
        // The survey's format is its first call's, but a call within a build's scope reads its group's (decided
        // 2026-12-04: a format per source type), which a group's pipeline parses.
        merged.put("format", JsonValues.truthy(merged.get("format"))
                             && !(result.get("scope") instanceof Map<?, ?> && JsonValues.truthy(result.get("format")))
                ? merged.get("format")
                : result.get("format"));
        if (result.get(FORMATS) instanceof final Map<?, ?> formats) {
            // Each envelope format's records read, where the survey read more than one.
            final Map<String, Object> counted = new LinkedHashMap<>(JsonValues.mapOrEmpty(merged.get(FORMATS)));
            formats.forEach((format, records) -> counted.merge(String.valueOf(format), records,
                    (a, b) -> ((Number) a).longValue() + ((Number) b).longValue()));
            merged.put(FORMATS, counted);
        }
        merged.put("time_range", JsonValues.truthy(result.get("time_range"))
                ? result.get("time_range")
                : merged.get("time_range"));
        final List<Object> resultStreams = JsonValues.truthy(result.get("streams_read"))
                ? (List<Object>) result.get("streams_read")
                : List.of();
        mergeWindow(merged, result);
        merged.put("streams_read", sortedUnion((Collection<Object>) merged.get("streams_read"), resultStreams));
        merged.put(STREAMS_IN_PART, inPart(merged, result, resultStreams));
        final List<Object> shortOf = shortOfSample(merged, result, resultStreams);
        if (shortOf.isEmpty()) {
            merged.remove(SHORT_OF_SAMPLE);
        } else {
            merged.put(SHORT_OF_SAMPLE, shortOf);
        }
        // The fields that tell the feed's kinds of event apart, chosen once (KindFields): kept for later calls.
        if (result.get(KIND_FIELDS) != null) {
            merged.put(KIND_FIELDS, result.get(KIND_FIELDS));
        }
        if (result.get(STOPPED_STREAMS) instanceof final List<?> stopped && !stopped.isEmpty()) {
            final List<Object> before = new ArrayList<>(JsonValues.listOrEmpty(merged.get(STOPPED_STREAMS)));
            merged.put(STOPPED_STREAMS, sortedUnion(before, new ArrayList<>(stopped)));
        }
        mergeUnreadable(merged, result, resultStreams);
        if (result.get(CENSUS) instanceof final Map<?, ?> census) {
            merged.put(CENSUS, census);
        }
        mergeByStream(merged, result, resultStreams, CUT_SHORT);
        mergeByStream(merged, result, resultStreams, AS_FAR_AS_A_CALL_CAN);
        if (result.get(FEWER_STREAMS) != null) {
            merged.put(FEWER_STREAMS, result.get(FEWER_STREAMS));
        }
        if (result.get(READ_AT) != null) {
            merged.put(READ_AT, result.get(READ_AT));
        }
        if (result.get(SAMPLE) instanceof final Map<?, ?> sample) {
            merged.put(SAMPLE, sample);
        }
        // An aggregated feed's source type field and what each source type's records showed (SourceTypeProfiles):
        // counts add up call by call.
        if (result.get(SourceTypeProfiles.STATE_KEY) instanceof final Map<?, ?> sources) {
            merged.put(SourceTypeProfiles.STATE_KEY, SourceTypeProfiles.merge(
                    JsonValues.truthy(merged.get(SourceTypeProfiles.STATE_KEY))
                            ? (Map<String, Object>) merged.get(SourceTypeProfiles.STATE_KEY)
                            : null, (Map<String, Object>) sources));
        }
        if (result.get(SCOPE_READ) instanceof final Map<?, ?> signed && !signed.isEmpty()) {
            merged.put(SCOPE_READ, signed(JsonValues.mapOrEmpty(merged.get(SCOPE_READ)),
                    (Map<String, Object>) signed));
        }
        if (result.get(ACCEPTED) != null) {
            merged.put(ACCEPTED, result.get(ACCEPTED));
        } else if (!resultStreams.isEmpty() && result.get("new_kinds") instanceof final Number found
                   && found.intValue() > 0) {
            // Read on since, and new kinds of event found: covered or not by what it reads now. Reading on that
            // finds nothing new leaves the go-ahead standing (decided by the user, 2026-12-01; seen in lane 5a's
            // review: any read-on dropped it, and the plan sent the agent back to the survey at indexing time).
            merged.remove(ACCEPTED);
        }
        // Covered while the user's go-ahead stands, whatever a later call read.
        merged.put("saturated", JsonValues.truthy(result.get("saturated")) || merged.get(ACCEPTED) != null);
        // How far each part read only in part has been read, and what the user chose for it (survey_feed's
        // SurveyDepth), by stream:part: a later call reads on from there, or doesn't ask again.
        if (result.get("depth") instanceof final List<?> depth && !depth.isEmpty()) {
            final Map<String, Object> parts = new LinkedHashMap<>(JsonValues.mapOrEmpty(merged.get("depth")));
            for (final Object item : depth) {
                final Map<String, Object> part = (Map<String, Object>) item;
                parts.put(part.get("stream") + ":" + part.get("part"), part);
            }
            merged.put("depth", parts);
        }
        ((List<Object>) merged.get("surveys")).add(SampleProfiler.map("at", now,
                "streams", new ArrayList<>(resultStreams),
                "records", result.getOrDefault("records_read", 0),
                "new_kinds", result.getOrDefault("new_kinds", 0)));
        final Map<String, Object> keptShapes = (Map<String, Object>) merged.get("shapes");
        // The kinds kept split as the call's records split the blocks (FieldBlocks), before the call's are added.
        final Map<Integer, Integer> splits = splitsOf(result.get(BLOCK_SPLITS));
        keptShapes.values().forEach(kind -> KindEntries.split((Map<String, Object>) kind, splits));
        if (result.get(FIELD_BLOCKS) instanceof final List<?> blocks) {
            merged.put(FIELD_BLOCKS, blocks);
        }
        if (result.get(FIELDS_UNTRACKED) instanceof final Number untracked && untracked.longValue() > 0) {
            merged.put(FIELDS_UNTRACKED, untracked);
        }
        final int examplesNow = exampleChars(keptShapes) >= MOST_EXAMPLE_CHARS
                ? 1
                : examplesPerShape;
        int locations = keptShapes.values().stream()
                .mapToInt(shape -> JsonValues.listOrEmpty(((Map<String, Object>) shape).get(Shapes.LOCATIONS)).size())
                .sum();
        for (final Map.Entry<String, Map<String, Object>> entry : shapes.entrySet()) {
            final Map<String, Object> shape = entry.getValue();
            final long count = ((Number) shape.get("count")).longValue();
            if (count == 0) {
                continue;
            }
            final List<String> widened = Boolean.TRUE.equals(shape.get("known"))
                                         && !keptShapes.containsKey(entry.getKey())
                    ? kindsWidened(keptShapes, entry.getKey())
                    : List.of();
            final Map<String, Object> kept = (Map<String, Object>) keptShapes.computeIfAbsent(entry.getKey(),
                    k -> SampleProfiler.map("count", 0L, "streams", new ArrayList<>(), "examples", new ArrayList<>(),
                            "first_seen", now));
            if (!widened.isEmpty()) {
                kept.put(WIDENS, widened);
            }
            kept.put("count", ((Number) kept.get("count")).longValue() + count);
            final List<Object> streams = sortedUnion((Collection<Object>) kept.get("streams"),
                    (Collection<Object>) shape.get("streams"));
            kept.put("streams", new ArrayList<>(streams.subList(0, Math.min(50, streams.size()))));
            locations += mergeLocations(kept, shape, locations);
            KindEntries.addCounts(kept, shape);
            addExamples(kept, (List<Map<String, Object>>) shape.get("examples"), examplesNow);
            KindEntries.addUncovered(kept, shape);
            for (final String value : JsonValues.strings(shape.get(Shapes.SOURCE_VALUES))) {
                kept.put(Shapes.SOURCE_VALUES, SourceTypeScope.withValue(kept.get(Shapes.SOURCE_VALUES) == null
                        ? null
                        : new ArrayList<>(JsonValues.strings(kept.get(Shapes.SOURCE_VALUES))), value));
            }
        }
        mergeNotKinds(merged, result, examplesPerShape);
        cutKeptExamples(keptShapes);
        return merged;
    }

    // Examples added to a kept kind's, chosen to cover its field blocks (KindEntries#offer): not one kept already (by
    // its text, or its location: an example kept with its values cut is the same record as the call's whole one),
    // its long free-text values cut, and cut short once the state keeps the most example text.
    @SuppressWarnings("unchecked")
    private static void addExamples(final Map<String, Object> kept,
                                    final List<Map<String, Object>> added,
                                    final int examplesPerShape) {
        final List<Map<String, Object>> examples = (List<Map<String, Object>>) kept.computeIfAbsent("examples",
                k -> new ArrayList<Map<String, Object>>());
        // Alike in text to one kept before the call, or where one is kept: the same record. The call's own records
        // alike in text at other locations are each offered, as before.
        final Set<Object> texts = new LinkedHashSet<>();
        final Set<String> locations = new LinkedHashSet<>();
        examples.forEach(example -> {
            texts.add(Shapes.exampleKey(example.get("text")));
            locations.add(locationKey(example.get("location")));
        });
        for (final Map<String, Object> example : added) {
            final String location = locationKey(example.get("location"));
            if (texts.contains(Shapes.exampleKey(example.get("text")))
                || location != null && locations.contains(location)) {
                continue;
            }
            locations.add(location);
            final Map<String, Object> keptExample = example.containsKey(VALUES_CUT)
                    ? new LinkedHashMap<>(example)
                    : exampleKept(ToolText.str(example.get("text")), example.get("location"), examplesPerShape == 1
                            ? SHORT_EXAMPLE_CHARS
                            : MAX_EXAMPLE_CHARS);
            if (example.get(KindEntries.BLOCKS) != null) {
                keptExample.put(KindEntries.BLOCKS, example.get(KindEntries.BLOCKS));
            }
            KindEntries.offer(kept, keptExample, examplesPerShape);
        }
    }

    // The characters of example text a state's kinds keep.
    private static long exampleChars(final Map<String, Object> keptShapes) {
        long chars = 0;
        for (final Object kind : keptShapes.values()) {
            for (final Map<String, Object> example : JsonValues.maps(JsonValues.mapOrEmpty(kind).get("examples"))) {
                chars += ToolText.str(example.get("text")).length();
            }
        }
        return chars;
    }

    // The blocks a call's records split ([#BLOCK_SPLITS]), new block to the block it split from, in order.
    private static Map<Integer, Integer> splitsOf(final Object said) {
        final Map<Integer, Integer> out = new java.util.TreeMap<>();
        JsonValues.mapOrEmpty(said).forEach((made, from) -> out.put(Integer.valueOf(made),
                ((Number) from).intValue()));
        return out;
    }

    // An example as the state keeps it: its long free-text values cut (ExampleValues), then cut to the most kept.
    private static Map<String, Object> exampleKept(final String text, final Object location, final int most) {
        final ExampleValues.Cut cut = ExampleValues.cut(text);
        final Map<String, Object> example = SampleProfiler.map("text", ToolText.head(cut.text(), most),
                "location", location);
        if (cut.values() > 0) {
            example.put(VALUES_CUT, cut.values());
        }
        return example;
    }

    // A location as `stream:part:record`, or null for none.
    private static String locationKey(final Object location) {
        if (!(location instanceof final Map<?, ?> map) || !(map.get("stream") instanceof final Number stream)) {
            return null;
        }
        final long part = map.get("part") instanceof final Number number
                ? number.longValue()
                : 0L;
        return stream.longValue() + ":" + part + ":" + ToolText.str(map.get("record"));
    }

    // The examples a state kept before their long free-text values were cut (2026-12-05), cut now.
    @SuppressWarnings("unchecked")
    private static void cutKeptExamples(final Map<String, Object> keptShapes) {
        keptShapes.values().forEach(shape -> {
            final List<Map<String, Object>> examples = (List<Map<String, Object>>) ((Map<String, Object>) shape)
                    .get("examples");
            for (int i = 0; i < examples.size(); i++) {
                final Map<String, Object> example = examples.get(i);
                if (!example.containsKey(VALUES_CUT) && example.get("text") instanceof final String text
                    && ExampleValues.cut(text).values() > 0) {
                    final Map<String, Object> cut = exampleKept(text, example.get("location"), MAX_EXAMPLE_CHARS);
                    if (example.get(KindEntries.BLOCKS) != null) {
                        cut.put(KindEntries.BLOCKS, example.get(KindEntries.BLOCKS));
                    }
                    examples.set(i, cut);
                }
            }
        });
    }

    // The fields named like kind fields whose values are each a record's own: those the call found, those kept, and
    // those the kept shapes show over every call (KindFields#valuesPerRecord), the chosen kind fields aside. The kept
    // shapes signed by them are merged, as the call's were (Shapes#withoutPairs).
    @SuppressWarnings("unchecked")
    private static void mergeNotKinds(final Map<String, Object> merged,
                                      final Map<String, Object> result,
                                      final int examplesPerShape) {
        final Map<String, Object> keptShapes = (Map<String, Object>) merged.get("shapes");
        final Set<String> fields = new TreeSet<>(JsonValues.strings(merged.get(NOT_KINDS)));
        fields.addAll(JsonValues.strings(result.get(NOT_KINDS)));
        final Map<String, Long> records = new HashMap<>();
        final Map<String, Set<String>> values = new HashMap<>();
        keptShapes.forEach((signature, shape) -> {
            final String naming = !KindKeys.pairs(signature).isEmpty()
                    ? signature
                    : signature.startsWith("fields:") || signature.startsWith("json:")
                            ? KindValues.namingPart(signature)
                            : null;
            if (naming == null) {
                return;
            }
            for (final String pair : naming.split(", ")) {
                final int eq = pair.indexOf('=');
                if (eq > 0) {
                    records.merge(pair.substring(0, eq), count(shape), Long::sum);
                    values.computeIfAbsent(pair.substring(0, eq), k -> new HashSet<>()).add(pair.substring(eq + 1));
                }
            }
        });
        final List<String> chosen = JsonValues.strings(JsonValues.mapOrEmpty(merged.get(KIND_FIELDS)).get("fields"));
        records.forEach((field, held) -> {
            if (!chosen.contains(field) && KindFields.valuesPerRecord(held, values.get(field).size())) {
                fields.add(field);
            }
        });
        if (fields.isEmpty()) {
            return;
        }
        merged.put(NOT_KINDS, new ArrayList<>(fields));
        final Map<String, Object> handling = merged.get("handling") instanceof final Map<?, ?> kept
                ? (Map<String, Object>) kept
                : null;
        final Map<String, Object> rekeyed = new LinkedHashMap<>();
        final FieldBlocks blocks = FieldBlocks.of(merged.get(FIELD_BLOCKS), 0L);
        keptShapes.forEach((signature, shape) -> {
            final String without = Shapes.kindWithout(signature, (Map<String, Object>) shape, fields, blocks);
            final Object into = rekeyed.get(without);
            if (into == null) {
                rekeyed.put(without, shape);
            } else {
                mergeKept((Map<String, Object>) into, (Map<String, Object>) shape, examplesPerShape);
            }
            if (handling != null && !without.equals(signature) && handling.containsKey(signature)) {
                handling.putIfAbsent(without, handling.remove(signature));
            }
        });
        keptShapes.clear();
        keptShapes.putAll(rekeyed);
    }

    // A kept shape merged into another of the same signature: counts add up, streams, locations and source type
    // values are joined, examples kept up to the most, and the first seen is the earlier.
    @SuppressWarnings("unchecked")
    private static void mergeKept(final Map<String, Object> into,
                                  final Map<String, Object> shape,
                                  final int examplesPerShape) {
        into.put("count", count(into) + count(shape));
        final List<Object> streams = sortedUnion(JsonValues.listOrEmpty(into.get("streams")),
                JsonValues.listOrEmpty(shape.get("streams")));
        into.put("streams", new ArrayList<>(streams.subList(0, Math.min(50, streams.size()))));
        mergeLocations(into, shape, 0);
        KindEntries.addCounts(into, shape);
        addExamples(into, JsonValues.maps(shape.get("examples")), examplesPerShape);
        KindEntries.addUncovered(into, shape);
        for (final String value : JsonValues.strings(shape.get(Shapes.SOURCE_VALUES))) {
            into.put(Shapes.SOURCE_VALUES, SourceTypeScope.withValue(into.get(Shapes.SOURCE_VALUES) == null
                    ? null
                    : new ArrayList<>(JsonValues.strings(into.get(Shapes.SOURCE_VALUES))), value));
        }
        if (shape.get("first_seen") instanceof final String seen
            && (!(into.get("first_seen") instanceof final String before) || seen.compareTo(before) < 0)) {
            into.put("first_seen", seen);
        }
        if (shape.get(WIDENS) != null) {
            final Set<String> widens = new TreeSet<>(JsonValues.strings(into.get(WIDENS)));
            widens.addAll(JsonValues.strings(shape.get(WIDENS)));
            into.put(WIDENS, new ArrayList<>(widens));
        }
    }

    // A shape's locations kept with the call's, each in another stream, up to a few a shape (one once the state
    // keeps the most): returns how many were added.
    @SuppressWarnings("unchecked")
    private static int mergeLocations(final Map<String, Object> kept,
                                      final Map<String, Object> shape,
                                      final int keptSoFar) {
        final List<Object> locations = new ArrayList<>(JsonValues.listOrEmpty(kept.get(Shapes.LOCATIONS)));
        final int before = locations.size();
        final int most = keptSoFar >= MOST_LOCATIONS
                ? 1
                : Shapes.LOCATIONS_A_SHAPE;
        final Set<Object> streams = new LinkedHashSet<>();
        locations.forEach(location -> streams.add(idOf(location instanceof final Map<?, ?> map
                ? map.get("stream")
                : null)));
        for (final Object location : JsonValues.listOrEmpty(shape.get(Shapes.LOCATIONS))) {
            if (locations.size() >= most) {
                break;
            }
            if (location instanceof final Map<?, ?> map && streams.add(idOf(map.get("stream")))) {
                locations.add(new LinkedHashMap<>((Map<String, Object>) map));
            }
        }
        if (!locations.isEmpty()) {
            kept.put(Shapes.LOCATIONS, locations);
        }
        return locations.size() - before;
    }

    /// @param state A survey state, or null.
    /// @return When the window of time the survey read every stream of starts ([#WINDOW]); empty when it has no
    /// window, its window's start is open, or doesn't read.
    public static Optional<Instant> windowFrom(final Map<String, Object> state) {
        return windowEnd(state, WINDOW_FROM);
    }

    /// @param state A survey state, or null.
    /// @return When the window of time the survey read every stream of ends ([#WINDOW]); empty when it has no
    /// window, its window's end is open, or doesn't read.
    public static Optional<Instant> windowTo(final Map<String, Object> state) {
        return windowEnd(state, WINDOW_TO);
    }

    private static Optional<Instant> windowEnd(final Map<String, Object> state, final String end) {
        if (state == null || !(state.get(WINDOW) instanceof final Map<?, ?> window)
            || !(window.get(end) instanceof final String time)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(time));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    // The window a call read, added to the state's: the earliest start and the latest end, an open end staying open.
    // A survey that read streams before without a window (a spread over the feed's life) is given none.
    private static void mergeWindow(final Map<String, Object> merged, final Map<String, Object> result) {
        if (!(result.get(WINDOW) instanceof final Map<?, ?> window)) {
            return;
        }
        final boolean kept = merged.get(WINDOW) instanceof Map<?, ?>;
        if (!kept && !JsonValues.listOrEmpty(merged.get("streams_read")).isEmpty()) {
            return;
        }
        final Instant from = kept
                ? earlier(windowEnd(merged, WINDOW_FROM).orElse(null), instantOf(window.get(RESULT_WINDOW_FROM)))
                : instantOf(window.get(RESULT_WINDOW_FROM));
        final Instant to = kept
                ? later(windowEnd(merged, WINDOW_TO).orElse(null), instantOf(window.get(RESULT_WINDOW_TO)))
                : instantOf(window.get(RESULT_WINDOW_TO));
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(WINDOW_FROM, NullSafe.get(from, Instant::toString));
        out.put(WINDOW_TO, NullSafe.get(to, Instant::toString));
        merged.put(WINDOW, out);
    }

    // Null for an open end.
    private static Instant earlier(final Instant one, final Instant other) {
        return one == null || other == null
                ? null
                : one.isBefore(other)
                        ? one
                        : other;
    }

    // Null for an open end.
    private static Instant later(final Instant one, final Instant other) {
        return one == null || other == null
                ? null
                : one.isAfter(other)
                        ? one
                        : other;
    }

    // A time a window gives, or null for an open end (or one that doesn't read, taken as open).
    private static Instant instantOf(final Object value) {
        if (!(value instanceof final String time)) {
            return null;
        }
        try {
            return Instant.parse(time);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// @param state  A survey state.
    /// @param stream A stream.
    /// @return What the stream was read for: the source types of the scope it was read through,
    /// [SourceTypeScope#ALL] for every one (a stream read with no scope, or before scopes were kept); empty when it
    /// wasn't read.
    public static List<String> readFor(final Map<String, Object> state, final long stream) {
        final List<String> signed = JsonValues.strings(JsonValues.mapOrEmpty(state.get(SCOPE_READ))
                .get(String.valueOf(stream)));
        if (!signed.isEmpty()) {
            return signed;
        }
        final boolean read = JsonValues.listOrEmpty(state.get("streams_read")).stream()
                .anyMatch(id -> id instanceof final Number number && number.longValue() == stream);
        return read
                ? List.of(SourceTypeScope.ALL)
                : List.of();
    }

    // What each stream was read for, a call's added: every source type once either says so, else the union.
    private static Map<String, Object> signed(final Map<String, Object> kept, final Map<String, Object> call) {
        final Map<String, Object> out = new LinkedHashMap<>(kept);
        call.forEach((stream, now) -> {
            final Set<String> union = new TreeSet<>(JsonValues.strings(out.get(stream)));
            union.addAll(JsonValues.strings(now));
            out.put(stream, union.contains(SourceTypeScope.ALL)
                    ? List.of(SourceTypeScope.ALL)
                    : new ArrayList<>(union));
        });
        return out;
    }

    // A map by stream id ([#CUT_SHORT], [#AS_FAR_AS_A_CALL_CAN]) as a call leaves it: the call's own entries for
    // the streams it read, in place of those kept for them; those kept for streams it didn't read stay.
    private static void mergeByStream(final Map<String, Object> merged,
                                      final Map<String, Object> result,
                                      final List<Object> resultStreams,
                                      final String key) {
        final Map<String, Object> out = new LinkedHashMap<>(JsonValues.mapOrEmpty(merged.get(key)));
        resultStreams.forEach(id -> out.remove(String.valueOf(idOf(id))));
        JsonValues.mapOrEmpty(result.get(key)).forEach(out::put);
        if (out.isEmpty()) {
            merged.remove(key);
        } else {
            merged.put(key, out);
        }
    }

    // The streams read short of the survey's depth so far: those read so now, and those before that this call didn't
    // read again.
    private static List<Object> shortOfSample(final Map<String, Object> merged,
                                              final Map<String, Object> result,
                                              final List<Object> resultStreams) {
        final Set<Long> out = new TreeSet<>();
        JsonValues.listOrEmpty(merged.get(SHORT_OF_SAMPLE)).forEach(id -> addId(out, id));
        resultStreams.forEach(id -> {
            final Long value = idOf(id);
            if (value != null) {
                out.remove(value);
            }
        });
        JsonValues.listOrEmpty(result.get(SHORT_OF_SAMPLE)).forEach(id -> addId(out, id));
        return new ArrayList<>(out);
    }

    // The streams read only in part so far: those read so now, and those before that this call didn't read whole.
    private static List<Object> inPart(final Map<String, Object> merged,
                                       final Map<String, Object> result,
                                       final List<Object> resultStreams) {
        final Set<Long> now = new TreeSet<>();
        JsonValues.listOrEmpty(result.get(STREAMS_IN_PART)).forEach(id -> now.add(((Number) id).longValue()));
        final Set<Long> readWhole = new TreeSet<>();
        resultStreams.forEach(id -> readWhole.add(((Number) id).longValue()));
        readWhole.removeAll(now);
        final Set<Long> out = new TreeSet<>(now);
        JsonValues.listOrEmpty(merged.get(STREAMS_IN_PART)).forEach(id -> out.add(((Number) id).longValue()));
        out.removeAll(readWhole);
        return new ArrayList<>(out);
    }

    /// The kinds of event a shape stands for, as survey_feed counts them: those of the kept shapes its text template
    /// widens ([#WIDENS]), else its own signature.
    ///
    /// @param signature A kept shape's signature.
    /// @param shape     The kept shape.
    /// @return The kinds.
    public static List<String> kindsOf(final String signature, final Map<?, ?> shape) {
        final List<String> widens = JsonValues.strings(shape.get(WIDENS));
        return widens.isEmpty()
                ? List.of(signature)
                : widens;
    }

    // The kinds of event of the kept shapes a known shape's text template widens: a routine record differing from a
    // known kind in one word is no new kind (seen in the live-data review, 2026-12-02: `user root` then `user alice`
    // widened the template, survey_feed said no new kind, and the survey digest changed all the same).
    private static List<String> kindsWidened(final Map<String, Object> keptShapes, final String signature) {
        final Set<String> kinds = new TreeSet<>();
        keptShapes.forEach((kept, shape) -> {
            if (Shapes.widens(signature, kept) && shape instanceof final Map<?, ?> map) {
                kinds.addAll(kindsOf(kept, map));
            }
        });
        return new ArrayList<>(kinds);
    }

    // The streams Stroom couldn't read, and their status then: a stream read in this call leaves them (tried again,
    // as its status changed), unless it failed again; the call's own are added.
    private static void mergeUnreadable(final Map<String, Object> merged,
                                        final Map<String, Object> result,
                                        final List<Object> resultStreams) {
        final List<Object> now = JsonValues.listOrEmpty(result.get(UNREADABLE));
        final Set<Long> tried = new TreeSet<>();
        resultStreams.forEach(id -> tried.add(((Number) id).longValue()));
        final Set<Long> kept = new TreeSet<>();
        JsonValues.listOrEmpty(merged.get(UNREADABLE)).forEach(id -> kept.add(((Number) id).longValue()));
        kept.removeAll(tried);
        now.forEach(id -> kept.add(((Number) id).longValue()));
        final Map<String, Object> statuses = new LinkedHashMap<>(JsonValues.mapOrEmpty(merged.get(UNREADABLE_STATUS)));
        statuses.putAll(JsonValues.mapOrEmpty(result.get(UNREADABLE_STATUS)));
        statuses.keySet().removeIf(id -> !kept.contains(Long.parseLong(id)));
        if (kept.isEmpty()) {
            merged.remove(UNREADABLE);
            merged.remove(UNREADABLE_STATUS);
            return;
        }
        merged.put(UNREADABLE, new ArrayList<Object>(kept));
        if (statuses.isEmpty()) {
            merged.remove(UNREADABLE_STATUS);
        } else {
            merged.put(UNREADABLE_STATUS, statuses);
        }
    }

    // sorted(set(a) | set(b)), of stream ids.
    private static List<Object> sortedUnion(final Collection<Object> a, final Collection<Object> b) {
        final Set<Long> ids = new TreeSet<>();
        a.forEach(id -> ids.add(((Number) id).longValue()));
        b.forEach(id -> ids.add(((Number) id).longValue()));
        return new ArrayList<>(ids);
    }

    private static String cell(final String text, final int width) {
        final String flat = ToolText.sub(WHITESPACE, " ", text).replace("|", "\\|");
        return ToolText.len(flat) <= width
                ? flat
                : ToolText.head(flat, width - 1) + "…";
    }

    /// The kind fields an aggregated feed's survey keeps (asked for by the user, 2026-11-18: an aggregated feed of 65
    /// source types, its kind field chosen over all of them together, and only the times they share put to the user):
    /// none chosen feed-wide, the kinds told apart within each source type.
    ///
    /// @param sourceTypeField The source type field, as the survey reads it.
    /// @return The [#KIND_FIELDS] entry: `fields` empty, `by` [#WITHIN_SOURCE_TYPES], `within` the field, and
    /// `said` what it means.
    public static Map<String, Object> kindsWithinSourceTypes(final String sourceTypeField) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("fields", List.of());
        out.put("by", WITHIN_SOURCE_TYPES);
        out.put("within", sourceTypeField);
        out.put("said", WITHIN_SAID);
        return out;
    }

    /// @param kinds A [#KIND_FIELDS] entry, or null.
    /// @return True if it says the kinds of event are told apart within source types ([#kindsWithinSourceTypes]).
    public static boolean withinSourceTypes(final Map<String, Object> kinds) {
        return kinds != null && WITHIN_SOURCE_TYPES.equals(kinds.get("by"));
    }

    /// Writes the survey document.
    ///
    /// @param state A survey state.
    /// @return The document's Markdown: the kinds of event, their fields, their examples, the surveys made, and the
    /// state; past [#MAX_DOC_CHARS], its examples' text cut short, then left out (their locations kept).
    public static String render(final Map<String, Object> state) {
        final String text = renderWhole(state);
        if (text.length() <= MAX_DOC_CHARS) {
            return text;
        }
        final String cut = renderWhole(examplesCut(state, SHORT_EXAMPLE_CHARS));
        if (cut.length() <= MAX_DOC_CHARS) {
            return cut;
        }
        return renderWhole(examplesCut(state, 0));
    }

    // A copy of the state with its examples' text cut to the most characters given (none: left out).
    @SuppressWarnings("unchecked")
    private static Map<String, Object> examplesCut(final Map<String, Object> state, final int most) {
        final Map<String, Object> copy = new LinkedHashMap<>(state);
        final Map<String, Object> kinds = new LinkedHashMap<>();
        shapes(state).forEach((key, kind) -> {
            final Map<String, Object> kept = new LinkedHashMap<>((Map<String, Object>) kind);
            final List<Map<String, Object>> examples = new ArrayList<>();
            for (final Map<String, Object> example : JsonValues.maps(kept.get("examples"))) {
                final Map<String, Object> cut = new LinkedHashMap<>(example);
                cut.put("text", ToolText.head(ToolText.str(example.get("text")), most));
                examples.add(cut);
            }
            kept.put("examples", examples);
            kinds.put(key, kept);
        });
        copy.put("shapes", kinds);
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static String renderWhole(final Map<String, Object> state) {
        final List<Map.Entry<String, Object>> shapes = new ArrayList<>(shapes(state).entrySet());
        shapes.sort((a, b) -> Long.compare(count(b.getValue()), count(a.getValue())));
        final long total = Math.max(1, shapes.stream().mapToLong(entry -> count(entry.getValue())).sum());
        final Map<String, String> drop = dropped(state);
        final Map<String, Object> span = state.get("time_range") instanceof final Map<?, ?> range && !range.isEmpty()
                ? (Map<String, Object>) range
                : null;
        final List<Map<String, Object>> surveys = (List<Map<String, Object>>) state.get("surveys");
        final Map<String, Object> last = surveys.isEmpty()
                ? Map.of()
                : surveys.getLast();
        final long records = surveys.stream().mapToLong(s -> ((Number) s.get("records")).longValue()).sum();
        final String feed = ToolText.str(state.get("feed"));
        final Optional<SourceTypeScope> scope = SourceTypeScope.of(JsonValues.mapOrEmpty(
                state.get(SourceTypeProfiles.STATE_KEY)), null, null);
        final long kindRecords = shapes.stream().mapToLong(entry -> count(entry.getValue())).sum();
        final List<String> lines = new ArrayList<>(List.of("# " + docName(feed), "",
                found(state, scope.orElse(null), shapes.size(), records, kindRecords)
                + (span != null
                        ? ", created " + ToolText.str(span.get("oldest")) + " to " + ToolText.str(span.get("newest"))
                        : "") + ". "
                + (JsonValues.truthy(state.get("saturated"))
                        ? "The last survey found nothing new: " + (scope.isPresent()
                        ? "these source types look covered."
                        : "the feed looks covered.")
                        : "Not saturated yet: more streams may show more kinds of event.")
                + (drop.isEmpty()
                        ? ""
                        : " " + drop.size() + " kind(s) are left untranslated by choice (Handling).")
                + others(scope.orElse(null), records, kindRecords), "",
                "Last survey: " + ToolText.str(last.get("at")) + ". Examples are the feed's own records, kept once, "
                + "in the survey state below, their long free-text values cut short; where each one is "
                + "(stream:part:record) is given so it can be stepped. Streams expire under retention, so older "
                + "locations may be gone.", "",
                "## Kinds of event", "",
                "| # | Kind | Records | Share | Streams | Handling | Example |",
                "| --- | --- | --- | --- | --- | --- | --- |"));
        final Set<String> everyShapeHas = keysOfEvery(shapes.stream().map(Map.Entry::getKey).toList());
        int n = 1;
        for (final Map.Entry<String, Object> entry : shapes) {
            final String signature = entry.getKey();
            final Map<String, Object> shape = (Map<String, Object>) entry.getValue();
            final List<Map<String, Object>> examples = (List<Map<String, Object>>) shape.get("examples");
            final String example = examples.isEmpty()
                    ? ""
                    : ToolText.str(examples.getFirst().get("text"));
            final String handling = drop.containsKey(signature)
                    ? "left untranslated: " + cell(drop.get(signature), 60)
                    : "translate";
            lines.add("| " + n + " | " + cell(shapeSaid(signature, everyShapeHas), 90) + " | " + count(shape) + " | "
                      + ToolText.floatRepr(ToolText.round(100.0 * count(shape) / total, 1)) + "% | "
                      + ((List<?>) shape.get("streams")).size() + " | " + handling + " | " + cell(example, 100) + " |");
            n++;
        }
        // Each kind's signature whole and where its examples are: the records themselves are in the survey state, kept
        // once (seen in chat 211, 2026-12-05: every example written here and again in the state, a 1 MB document).
        lines.addAll(List.of("", "## Examples", "", "Where each kind's examples are (stream:part:record); the records "
                                                    + "are in the survey state, `shapes`, by the kind's signature.",
                ""));
        n = 1;
        for (final Map.Entry<String, Object> entry : shapes) {
            final Map<String, Object> shape = (Map<String, Object>) entry.getValue();
            final List<String> at = new ArrayList<>();
            for (final Map<String, Object> example : (List<Map<String, Object>>) shape.get("examples")) {
                final String location = locationKey(example.get("location"));
                if (location != null) {
                    at.add(location);
                }
            }
            lines.add(n + ". `" + entry.getKey().replace("`", "'") + "`: " + (at.isEmpty()
                    ? "no example kept"
                    : String.join(", ", at)));
            n++;
        }
        lines.add("");
        lines.addAll(fieldsSaid(state, shapes));
        final Map<String, Long> counts = new LinkedHashMap<>();
        shapes.forEach(entry -> counts.put(entry.getKey(), count(entry.getValue())));
        final List<String> kindValues = KindValues.said(KindValues.count(counts));
        if (!kindValues.isEmpty()) {
            // Every value of each kind field, which survey_feed's reply shows only the commonest of.
            lines.addAll(List.of(KIND_VALUES_HEADING, "", "Every value of each field that names the kind of event, "
                                                          + "with its records, commonest first:", ""));
            lines.addAll(kindValues);
            lines.add("");
        }
        sourceTypes(state).ifPresent(said -> lines.addAll(List.of("## Source types", "", said, "")));
        lines.addAll(List.of("## Surveys", "", "| When | Streams read | Records | New kinds |",
                "| --- | --- | --- | --- |"));
        for (final Map<String, Object> survey : surveys) {
            final List<String> streams = new ArrayList<>();
            ((List<?>) survey.get("streams")).forEach(stream -> streams.add(ToolText.str(stream)));
            lines.add("| " + ToolText.str(survey.get("at")) + " | " + String.join(", ", streams) + " | "
                      + ToolText.str(survey.get("records")) + " | " + ToolText.str(survey.get("new_kinds")) + " |");
        }
        lines.addAll(List.of("", "## Survey state", "",
                "Read by survey_feed to carry on where the last survey stopped; do not edit.", "",
                "```json survey-state", ToolJson.dumps(state, 1), "```", ""));
        return String.join("\n", lines);
    }

    // Each kind's field blocks, and the blocks' fields (decided by the user, 2026-12-14: a wide record's fields said a
    // block at a time, each field once in the document); none for a survey of no fields (text).
    private static List<String> fieldsSaid(final Map<String, Object> state,
                                           final List<Map.Entry<String, Object>> kinds) {
        final FieldBlocks blocks = FieldBlocks.of(state.get(FIELD_BLOCKS), 0L);
        if (blocks.size() == 0) {
            return List.of();
        }
        // The blocks every kind's records have, said once.
        Set<Integer> everyKind = null;
        for (final Map.Entry<String, Object> kind : kinds) {
            final Map<?, ?> map = (Map<?, ?>) kind.getValue();
            if (JsonValues.mapOrEmpty(map.get(KindEntries.BLOCKS)).isEmpty()) {
                continue;
            }
            final Set<Integer> always = new TreeSet<>(KindEntries.always(map));
            if (everyKind == null) {
                everyKind = always;
            } else {
                everyKind.retainAll(always);
            }
        }
        final Set<Integer> common = everyKind == null
                ? Set.of()
                : everyKind;
        final List<String> lines = new ArrayList<>(List.of("## Fields of each kind", "",
                "Each kind's field blocks (Field blocks, below): those all its records have, then those some have "
                + "with how many, then any no example has with where a record of it is (stream:part:record)."
                + (common.isEmpty()
                        ? ""
                        : " Every kind's records have block(s) " + joined(common) + "."), ""));
        final Map<Integer, Long> records = new java.util.TreeMap<>();
        int n = 1;
        for (final Map.Entry<String, Object> entry : kinds) {
            final Map<?, ?> kind = (Map<?, ?>) entry.getValue();
            final Map<String, Object> counted = JsonValues.mapOrEmpty(kind.get(KindEntries.BLOCKS));
            counted.forEach((block, held) -> records.merge(Integer.valueOf(block), ((Number) held).longValue(),
                    Long::sum));
            final List<Integer> always = new ArrayList<>(KindEntries.always(kind));
            always.removeAll(common);
            final List<String> sometimes = new ArrayList<>();
            counted.entrySet().stream()
                    .filter(held -> ((Number) held.getValue()).longValue() < count(kind))
                    .sorted((a, b) -> Long.compare(((Number) b.getValue()).longValue(),
                            ((Number) a.getValue()).longValue()))
                    .forEach(held -> sometimes.add(held.getKey() + " (" + held.getValue() + ")"));
            final List<String> uncovered = new ArrayList<>();
            JsonValues.mapOrEmpty(kind.get(KindEntries.UNCOVERED)).forEach((block, location) ->
                    uncovered.add(block + " (" + locationKey(location) + ")"));
            final List<String> parts = new ArrayList<>();
            parts.add("always " + (always.isEmpty()
                    ? "no others"
                    : joined(always)));
            if (!sometimes.isEmpty()) {
                parts.add("sometimes " + String.join(", ", sometimes));
            }
            if (!uncovered.isEmpty()) {
                parts.add("in no example " + String.join(", ", uncovered));
            }
            lines.add(n + ". `" + entry.getKey().replace("`", "'") + "`: " + String.join("; ", parts));
            n++;
        }
        lines.addAll(List.of("", "## Field blocks", "", "Fields in one block are present together in every record "
                                                        + "read.", "", "| Block | Fields | Records |",
                "| --- | --- | --- |"));
        for (int block = 1; block <= blocks.size(); block++) {
            lines.add("| " + block + " | " + String.join(", ", blocks.fieldsOf(block)).replace("|", "\\|") + " | "
                      + records.getOrDefault(block, 0L) + " |");
        }
        if (state.get(FIELDS_UNTRACKED) instanceof final Number untracked && untracked.longValue() > 0) {
            lines.add("");
            lines.add(untracked + " further fields past the first " + FieldBlocks.MOST_FIELDS + " are counted, "
                      + "not placed in blocks.");
        }
        lines.add("");
        return lines;
    }

    private static String joined(final Collection<Integer> blocks) {
        return String.join(", ", blocks.stream().map(String::valueOf).toList());
    }

    // What the survey found, as the document's first line starts: the kinds and the records they are of; within a
    // build's scope, said to be its source types' (seen in chat 211, 2026-12-05: "found in feed ... the feed looks
    // covered" over the kinds of 41% of the records read).
    private static String found(final Map<String, Object> state,
                                final SourceTypeScope scope,
                                final int kinds,
                                final long records,
                                final long kindRecords) {
        final String feed = ToolText.str(state.get("feed"));
        final String streams = ((List<?>) state.get("streams_read")).size() + " streams";
        if (scope == null) {
            return "Kinds of event found in feed **" + feed + "** (" + ToolText.str(state.get("format")) + "): "
                   + kinds + " from " + records + " records in " + streams;
        }
        return "Kinds of event found in feed **" + feed + "** (" + ToolText.str(state.get("format")) + ") for build '"
               + scope.build() + "', in the records of its source types (" + scope.said() + ") only: " + kinds
               + " from " + kindRecords + " of the " + records + " records read in " + streams;
    }

    // Within a build's scope, the records read of other source types, which no kind here is of; empty for none.
    private static String others(final SourceTypeScope scope, final long records, final long kindRecords) {
        if (scope == null || records <= kindRecords) {
            return "";
        }
        final long others = records - kindRecords;
        return " The other " + others + " records read (" + ToolText.floatRepr(ToolText.round(100.0 * others
                                                                                                / records, 1))
               + "%) are of other source types: counted by source type (Source types), not told apart into kinds "
               + "here.";
    }

    // The keys every structured shape's records have (`fields:` and `json:` signatures), which tell none apart.
    private static Set<String> keysOfEvery(final List<String> signatures) {
        Set<String> every = null;
        for (final String signature : signatures) {
            final List<String> keys = keysOf(signature);
            if (keys == null) {
                continue;
            }
            if (every == null) {
                every = new LinkedHashSet<>(keys);
            } else {
                every.retainAll(keys);
            }
        }
        return every == null
                ? Set.of()
                : every;
    }

    // A structured shape's keys, as its signature lists them; null for another shape.
    private static List<String> keysOf(final String signature) {
        final String prefix = signature.startsWith("fields:")
                ? "fields:"
                : signature.startsWith("json:")
                        ? "json:"
                        : null;
        if (prefix == null) {
            return null;
        }
        int end = signature.length();
        for (final String after : List.of(" | ", " > ")) {
            final int at = signature.indexOf(after);
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        return List.of(signature.substring(prefix.length(), end).split(","));
    }

    // A shape as the table shows it: a structured one by what tells it apart first, its kind values, then the keys
    // not every shape has, then its message's shape (seen in chat 211, 2026-12-05: every shape cut to the same first
    // 90 characters of its keys); any other as it is.
    private static String shapeSaid(final String signature, final Set<String> everyShapeHas) {
        final List<String> keys = keysOf(signature);
        if (keys == null) {
            return signature;
        }
        final String naming = KindValues.namingPart(signature);
        final List<String> own = keys.stream().filter(key -> !everyShapeHas.contains(key)).toList();
        final int message = signature.indexOf(" > ");
        final List<String> parts = new ArrayList<>();
        if (naming != null && !naming.isBlank()) {
            parts.add(naming);
        }
        parts.add(own.isEmpty()
                ? "no other fields"
                : "+" + String.join(",", own));
        if (message >= 0) {
            parts.add(signature.substring(message + 3));
        }
        return String.join("; ", parts);
    }

    // The source types counted, in a line: the field and each value's records read.
    private static Optional<String> sourceTypes(final Map<String, Object> state) {
        final Map<String, Object> sources = JsonValues.mapOrEmpty(state.get(SourceTypeProfiles.STATE_KEY));
        if (sources.get(SourceTypeProfiles.FIELD) == null) {
            return Optional.empty();
        }
        final List<String> counted = new ArrayList<>();
        SourceTypeProfiles.valueCounts(sources).entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(30)
                .forEach(entry -> counted.add(entry.getKey() + " (" + entry.getValue() + ")"));
        final String scope = SourceTypeScope.of(sources, null, null)
                .map(found -> " " + Character.toUpperCase(found.shareSaid(sources).charAt(0))
                              + found.shareSaid(sources).substring(1) + ": the survey reads only its records, "
                              + "the others counted by source type.")
                .orElse("");
        final String within = withinSourceTypes(JsonValues.mapOrEmpty(state.get(KIND_FIELDS)))
                ? " " + WITHIN_SAID
                : "";
        return Optional.of("An aggregated feed: its records' source is told by `"
                                     + ToolText.str(sources.get(SourceTypeProfiles.FIELD)) + "`. Records read by "
                                     + "value: " + String.join(", ", counted) + ". The registry, `"
                                     + SourceTypeRegistry.docName(ToolText.str(state.get("feed")))
                                     + "`, profiles each source type." + scope + within);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> shapes(final Map<String, Object> state) {
        final Object shapes = state.get("shapes");
        return shapes instanceof Map<?, ?>
                ? (Map<String, Object>) shapes
                : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static long count(final Object shape) {
        return ((Number) ((Map<String, Object>) shape).get("count")).longValue();
    }
}
