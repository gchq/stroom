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
    /// of (survey_feed `from`/`to` or `latest_hours`): `from` and `to`, ISO times, null for an end left open. The
    /// state keeps its windows' earliest start and latest end, and only for a survey that read by windows from its
    /// first call: one that read a spread over the feed's life first has none.
    public static final String WINDOW = "window";
    /// The state's key for the build's survey sample as survey_feed's reply says it (what was chosen, how, its cap
    /// and coverage; no stream ids): the plan says it where processing defaults to it.
    public static final String SAMPLE = "sample";

    /// The survey doc's section listing every value of each kind field.
    public static final String KIND_VALUES_HEADING = "## Kind values";
    // What the survey says of kinds told apart within source types.
    private static final String WITHIN_SAID = "The event types are told apart within each source type, not "
                                              + "across the feed: catalogue_event_types catalogues them over the "
                                              + "build's own source types' records.";

    // A window's ends ([#WINDOW]).
    private static final String WINDOW_FROM = "from";
    private static final String WINDOW_TO = "to";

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

    /// Shape signatures for the names given: exact signatures, or text found in exactly one signature.
    ///
    /// @param state A survey state.
    /// @param names Signatures, or text in them, e.g. `loggerName=org.jgroups`.
    /// @return The signatures, each once, in order.
    /// @throws ToolRefusal for a name in no signature or in several.
    public static List<String> resolve(final Map<String, Object> state, final List<String> names) {
        final Map<String, Object> shapes = shapes(state);
        final Set<String> out = new LinkedHashSet<>();
        for (final String name : names) {
            if (shapes.containsKey(name)) {
                out.add(name);
                continue;
            }
            final List<String> hits = shapes.keySet().stream().filter(signature -> signature.contains(name)).toList();
            if (hits.size() != 1) {
                throw new ToolRefusal("'" + name + "' matches " + hits.size() + " kinds of event in the survey; "
                                      + "give the exact signature");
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
        } else if (!resultStreams.isEmpty() && result.get("new_shapes") instanceof final Number found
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
                "new_shapes", result.getOrDefault("new_shapes", 0)));
        final Map<String, Object> keptShapes = (Map<String, Object>) merged.get("shapes");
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
            final List<Map<String, Object>> examples = (List<Map<String, Object>>) kept.get("examples");
            final Set<Object> texts = new LinkedHashSet<>();
            examples.forEach(example -> texts.add(Shapes.exampleKey(example.get("text"))));
            for (final Map<String, Object> example : (List<Map<String, Object>>) shape.get("examples")) {
                if (examples.size() >= examplesPerShape) {
                    break;
                }
                if (!texts.contains(Shapes.exampleKey(example.get("text")))) {
                    examples.add(SampleProfiler.map("text", ToolText.head((String) example.get("text"),
                            MAX_EXAMPLE_CHARS), "location", example.get("location")));
                }
            }
            for (final String value : JsonValues.strings(shape.get(Shapes.SOURCE_VALUES))) {
                kept.put(Shapes.SOURCE_VALUES, SourceTypeScope.withValue(kept.get(Shapes.SOURCE_VALUES) == null
                        ? null
                        : new ArrayList<>(JsonValues.strings(kept.get(Shapes.SOURCE_VALUES))), value));
            }
        }
        return merged;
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
                ? earlier(windowEnd(merged, WINDOW_FROM).orElse(null), instantOf(window.get(WINDOW_FROM)))
                : instantOf(window.get(WINDOW_FROM));
        final Instant to = kept
                ? later(windowEnd(merged, WINDOW_TO).orElse(null), instantOf(window.get(WINDOW_TO)))
                : instantOf(window.get(WINDOW_TO));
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
    /// @return The document's Markdown: the kinds of event, their examples, the surveys made, and the state.
    @SuppressWarnings("unchecked")
    public static String render(final Map<String, Object> state) {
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
        final List<String> lines = new ArrayList<>(List.of("# " + docName(feed), "",
                "Kinds of event found in feed **" + feed + "** (" + ToolText.str(state.get("format")) + "): "
                + shapes.size() + " from " + records + " records in " + ((List<?>) state.get("streams_read")).size()
                + " streams"
                + (span != null
                        ? ", created " + ToolText.str(span.get("oldest")) + " to " + ToolText.str(span.get("newest"))
                        : "") + ". "
                + (JsonValues.truthy(state.get("saturated"))
                        ? "The last survey found nothing new: the feed looks covered."
                        : "Not saturated yet: more streams may show more kinds of event.")
                + (drop.isEmpty()
                        ? ""
                        : " " + drop.size() + " kind(s) are left untranslated by choice (Handling)."), "",
                "Last survey: " + ToolText.str(last.get("at")) + ". Examples are the feed's own records; where each "
                + "one "
                + "is (stream:part:record) is given so it can be stepped. Streams expire under retention, so older "
                + "locations may be gone.", "",
                "## Kinds of event", "",
                "| # | Shape | Records | Share | Streams | Handling | Example |",
                "| --- | --- | --- | --- | --- | --- | --- |"));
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
            lines.add("| " + n + " | " + cell(signature, 90) + " | " + count(shape) + " | "
                      + ToolText.floatRepr(ToolText.round(100.0 * count(shape) / total, 1)) + "% | "
                      + ((List<?>) shape.get("streams")).size() + " | " + handling + " | " + cell(example, 100) + " |");
            n++;
        }
        lines.addAll(List.of("", "## Examples", ""));
        n = 1;
        for (final Map.Entry<String, Object> entry : shapes) {
            lines.add("**" + n + ". " + entry.getKey() + "**");
            lines.add("");
            final Map<String, Object> shape = (Map<String, Object>) entry.getValue();
            for (final Map<String, Object> example : (List<Map<String, Object>>) shape.get("examples")) {
                final Map<String, Object> location = (Map<String, Object>) example.get("location");
                lines.addAll(List.of("Stream " + ToolText.str(location.get("stream")) + ", part "
                                     + ToolText.str(location.get("part")) + ", record "
                                     + ToolText.str(location.get("record")) + ":", "", "```",
                        ToolText.str(example.get("text")), "```", ""));
            }
            n++;
        }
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
                      + ToolText.str(survey.get("records")) + " | " + ToolText.str(survey.get("new_shapes")) + " |");
        }
        lines.addAll(List.of("", "## Survey state", "",
                "Read by survey_feed to carry on where the last survey stopped; do not edit.", "",
                "```json survey-state", ToolJson.dumps(state, 1), "```", ""));
        return String.join("\n", lines);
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
