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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.sample.Shapes;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// The records the documentation steps where the build has a survey (decided by the user, 2026-12-03): chosen for
/// coverage, not a count of records from a few streams. The survey's streams that hold its kinds of record (shapes)
/// are picked as the catalogue picks them, within its reading budget ([SampleCover#coverWithin], 2026-12-04), and
/// the records are given stream by stream, so each stream is captured once for all of its records: stepping costs a
/// capture a stream, then a step a record.
///
/// The records are taken in rounds, up to [#ROUNDS] (decided by the user, 2026-12-07): round 1 takes one record of
/// each event type of the build's catalogue ([SurveyEventTypes]), then the catch-all's, then one of each shape not yet
/// held; round 2 a second of each event type, then of each shape; round 3 a third. In each, a record in a stream
/// already taken comes first, else in the stream the cover picked first. The survey keeps at most three locations of
/// a shape ([Shapes#LOCATIONS]), so three is the most of one. The event types come first because the documentation is
/// written by event type, and a feed of some 15,500 shapes left event types' records past the most stepped.
///
/// Every event type has its first record whatever the limits, and the shapes their firsts, rarest first (the fewest
/// records in the survey), up to the most records whatever the budget (decided by the user, 2026-12-07): in a stream
/// already taken where one serves, else in the cover's, else at its own first location. The second and third rounds
/// stop at whichever comes first: the reading budget (no record whose stream would be captured
/// past it: the cover's streams are within it, and any other stream is taken only while it still fits) or the most
/// records ([Limits#most()]). Where they stop before every event type and shape has its three (or every record the
/// survey kept of it), the plan says by how much ([Shortfall]), so the user is asked once for the build whether to go
/// on ([DocumentationSampling]).
///
/// Where no catalogue tells event types, the streams' first records fill up to [#FILLED_TO] once every round is done
/// ([Plan#share()]), as before: for the kinds of event a shape holds more than one of (told by a field's value, which
/// the survey's shapes don't tell apart: seen in TestE2eGroupInLaterParts, three operations one shape). Where one does,
/// its event types' three records each are what told those kinds apart, so nothing is filled.
///
/// Seen in user testing (2026-12-03): a 24-hour sample of 1,000 streams surveyed, and the documentation stepped the
/// first 200 records of the build's 10 processed streams and 60 survey examples, so most rules said "(no sample
/// record reaches this rule)".
final class SurveySteps {

    /// The most records of one event type or shape stepped: a round each.
    static final int ROUNDS = 3;
    /// The most records stepped unless the user chooses to go on (decided by the user, 2026-12-07). Measured on e2e
    /// data (2026-12-07): a record steps in some 3 to 60 ms once its stream is captured, so 1,000 records are under a
    /// minute; the captures, bounded by the reading budget, cost more ([#CAPTURE_MS_PER_MB]).
    static final int MOST_RECORDS = 1_000;
    /// The most records stepped, the streams' first records filling up to it, where no catalogue tells event types.
    static final int FILLED_TO = 300;
    /// About how long Stroom's capture of a stream for stepping takes before reading it, in milliseconds (measured on
    /// e2e data, 2026-12-07: some 60 to 130 ms for a stream of a few KB).
    static final long CAPTURE_MS = 100;
    /// About how long Stroom's capture of a stream takes a megabyte of it, in milliseconds (measured on e2e data,
    /// 2026-12-07: 34.5 s to capture a stream of 40,000 records, about 5.2 MB, before its first record was stepped).
    static final long CAPTURE_MS_PER_MB = 6_500;
    /// About how long stepping a record takes once its stream is captured, in milliseconds (measured on e2e data,
    /// 2026-12-07: 3 to 61 ms, the more for the first records of a large stream).
    static final long RECORD_MS = 50;

    private SurveySteps() {
        // Static methods only.
    }

    /// @param states The build's survey states (one a feed).
    /// @param scope  The source type group's scope whose pipeline is stepped (its own shapes and examples only),
    ///               or null for every shape.
    /// @param most   The most records.
    /// @param costs  What a stream costs to read and the catalogue's reading budget ([SampleStreamTexts#costs()]),
    ///               or null for no budget.
    /// @return The records to step, stream by stream, chosen by shape alone (no catalogue); none where the survey kept
    /// no locations.
    static Plan of(final List<Map<String, Object>> states,
                   final SourceTypeScope scope,
                   final int most,
                   final SampleCover.Costs costs) {
        return of(states, scope, new Limits(costs, most, null), null);
    }

    /// As [#of(List, SourceTypeScope, Limits, SurveyEventTypes.Typed)], within the most records and the budget.
    ///
    /// @param states The build's survey states (one a feed).
    /// @param scope  The source type group's scope whose pipeline is stepped, or null for every shape.
    /// @param most   The most records.
    /// @param costs  What a stream costs to read and the catalogue's reading budget, or null for no budget.
    /// @param typed  The survey's examples each event type recognises, or null to choose by shape alone.
    /// @return The records to step, stream by stream; none where the survey kept no locations.
    static Plan of(final List<Map<String, Object>> states,
                   final SourceTypeScope scope,
                   final int most,
                   final SampleCover.Costs costs,
                   final SurveyEventTypes.Typed typed) {
        return of(states, scope, new Limits(costs, most, null), typed);
    }

    /// The records to step, in rounds up to [#ROUNDS] (decided by the user, 2026-12-07): in each, the catalogue's
    /// event types first (and, in the first, the catch-all's), then the shapes; each record in a stream already taken
    /// where one serves, else in the stream picked first. Where the limits stop the rounds short, the plan's
    /// [Plan#shortfall()] says what going on would take, from the plan without them.
    ///
    /// @param states The build's survey states (one a feed).
    /// @param scope  The source type group's scope whose pipeline is stepped, or null for every shape.
    /// @param limits The reading budget and the most records.
    /// @param typed  The survey's examples each event type recognises, or null to choose by shape alone (no
    ///               catalogue, or none of its event types could be told).
    /// @return The records to step, stream by stream; none where the survey kept no locations.
    static Plan of(final List<Map<String, Object>> states,
                   final SourceTypeScope scope,
                   final Limits limits,
                   final SurveyEventTypes.Typed typed) {
        final Map<String, List<List<Long>>> shapes = shapeLocations(states, scope);
        final Map<String, Set<Long>> shapeStreams = new LinkedHashMap<>();
        shapes.forEach((shape, locations) -> {
            final Set<Long> streams = new LinkedHashSet<>();
            locations.forEach(location -> streams.add(location.getFirst()));
            shapeStreams.put(shape, streams);
        });
        final SampleCover.Costs costs = remembered(limits.costs());
        final List<Long> cover = SampleCover.coverWithin(shapeStreams, costs);
        final List<String> rarestFirst = rarestFirst(states, shapes);
        final Chooser limited = choose(shapes, rarestFirst, typed, cover, new Limits(costs, limits.most(),
                limits.said()));
        final Shortfall shortfall = limited.stopped()
                ? shortfall(limited, choose(shapes, rarestFirst, typed, cover, Limits.NONE), costs)
                : null;
        final List<String> missing = typed == null
                ? List.of()
                : typed.missing();
        final Map<Long, Integer> streamOrder = new HashMap<>();
        cover.forEach(stream -> streamOrder.putIfAbsent(stream, streamOrder.size()));
        limited.streamsTaken.forEach(stream -> streamOrder.putIfAbsent(stream, streamOrder.size()));
        final List<StepLocation> locations = limited.chosen.stream()
                .sorted(Comparator.<List<Long>>comparingInt(location -> streamOrder.get(location.getFirst()))
                        .thenComparing(location -> location.get(1))
                        .thenComparing(location -> location.get(2)))
                .map(location -> new StepLocation(location.get(0), location.get(1), location.get(2)))
                .toList();
        return new Plan(locations, shapes.size(), limited.held(limited.shapeCounts), limited.streamsTaken.size(),
                sampleSaid(states), typed == null
                ? 0
                : typed.byType().size(), limited.held(limited.typeCounts), List.copyOf(missing), typed == null,
                limits, shortfall);
    }

    // The rounds (decided by the user, 2026-12-07): every event type's first (and the catch-all's) whatever the limits;
    // the shapes' firsts, rarest first, within the most records whatever the budget; the seconds and thirds within
    // both.
    private static Chooser choose(final Map<String, List<List<Long>>> shapes,
                                  final List<String> rarestFirst,
                                  final SurveyEventTypes.Typed typed,
                                  final List<Long> cover,
                                  final Limits limits) {
        final Chooser chooser = new Chooser(shapes, typed, cover, limits);
        for (int round = 1; round <= ROUNDS; round++) {
            if (typed != null) {
                for (final Map.Entry<String, List<SurveyEventTypes.Example>> type : typed.byType().entrySet()) {
                    if (!type.getValue().isEmpty() && chooser.typeCounts.get(type.getKey()) < round) {
                        chooser.pick(type.getValue().stream().map(SurveyEventTypes.Example::location).toList(),
                                round == 1
                                        ? Bound.NONE
                                        : Bound.BOTH);
                    }
                }
                if (round == 1 && !typed.uncatalogued().isEmpty()) {
                    chooser.pick(typed.uncatalogued().stream().map(SurveyEventTypes.Example::location).toList(),
                            Bound.NONE);
                }
            }
            for (final String shape : round == 1
                    ? rarestFirst
                    : List.copyOf(shapes.keySet())) {
                if (chooser.shapeCounts.get(shape) < round) {
                    chooser.pick(shapes.get(shape), round == 1
                            ? Bound.MOST
                            : Bound.BOTH);
                }
            }
        }
        return chooser;
    }

    // The shapes, the fewest records in the survey first (its own count on the shape; one without, last), of those as
    // rare in the order kept.
    private static List<String> rarestFirst(final List<Map<String, Object>> states,
                                            final Map<String, List<List<Long>>> shapes) {
        final Map<String, Long> counts = new HashMap<>();
        for (int i = 0; i < states.size(); i++) {
            final int state = i;
            JsonValues.mapOrEmpty(states.get(i).get("shapes")).forEach((signature, shape) -> {
                if (shape instanceof final Map<?, ?> map && map.get("count") instanceof final Number count) {
                    counts.put(shapeKey(state, states.get(state).get("feed"), String.valueOf(signature)),
                            count.longValue());
                }
            });
        }
        return shapes.keySet().stream()
                .sorted(Comparator.comparingLong(shape -> counts.getOrDefault(shape, Long.MAX_VALUE)))
                .toList();
    }

    // What the limits left short, against the rounds without them: the event types and shapes with fewer records
    // than they would have, and the records and streams (and their sizes) going on would add.
    private static Shortfall shortfall(final Chooser limited,
                                       final Chooser all,
                                       final SampleCover.Costs costs) {
        final int types = limited.fewer(limited.typeCounts, all.typeCounts);
        final int shapes = limited.fewer(limited.shapeCounts, all.shapeCounts);
        if (types == 0 && shapes == 0) {
            return null;
        }
        final List<String> none = limited.shapeCounts.entrySet().stream()
                .filter(entry -> entry.getValue() == 0 && all.shapeCounts.getOrDefault(entry.getKey(), 0) > 0)
                .map(Map.Entry::getKey)
                .toList();
        final Set<Long> more = new LinkedHashSet<>(all.streamsTaken);
        more.removeAll(limited.streamsTaken);
        long bytes = 0;
        if (costs != null) {
            for (final Long stream : more) {
                bytes += costs.size(stream);
            }
        }
        return new Shortfall(limited.chosen.size(), limited.typeCounts.size(), limited.shapeCounts.size(), types,
                shapes, none.size(), none.stream().limit(SampleCover.MOST_NAMED).map(SampleCover.Read::nameOf)
                        .toList(), Math.max(0, all.chosen.size() - limited.chosen.size()), more.size(),
                bytes, limited.overBudget, limited.overMost, all.chosen.size());
    }

    // The costs, each stream's found once: the plan weighs some streams more than once.
    private static SampleCover.Costs remembered(final SampleCover.Costs costs) {
        if (costs == null) {
            return null;
        }
        final Map<Long, Long> known = new HashMap<>();
        final Map<Long, Long> sizes = new HashMap<>();
        return new SampleCover.Costs() {
            @Override
            public long cost(final long streamId) {
                return known.computeIfAbsent(streamId, costs::cost);
            }

            @Override
            public long budget() {
                return costs.budget();
            }

            @Override
            public long size(final long streamId) {
                return sizes.computeIfAbsent(streamId, costs::size);
            }
        };
    }

    // Each shape's locations, by the shape (its state and signature), in the order kept: its locations (a record in
    // each of a few streams) and its examples'; with a scope, the scope's shapes only, by their examples of the
    // scope's records (a location doesn't say its record's source type). A shape with none is left out.
    private static Map<String, List<List<Long>>> shapeLocations(final List<Map<String, Object>> states,
                                                                final SourceTypeScope scope) {
        final Map<String, List<List<Long>>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < states.size(); i++) {
            final int state = i;
            JsonValues.mapOrEmpty(states.get(i).get("shapes")).forEach((signature, shape) -> {
                if (!(shape instanceof final Map<?, ?> map) || scope != null && !scope.shapeInScope(map)) {
                    return;
                }
                final Set<List<Long>> found = new LinkedHashSet<>();
                if (scope == null) {
                    JsonValues.listOrEmpty(map.get(Shapes.LOCATIONS)).forEach(location -> add(found, location));
                }
                for (final Map<String, Object> example : JsonValues.maps(map.get("examples"))) {
                    if (scope == null || scope.exampleInScope(example)) {
                        add(found, example.get("location"));
                    }
                }
                if (!found.isEmpty()) {
                    shapes.put(shapeKey(state, states.get(state).get("feed"), String.valueOf(signature)),
                            List.copyOf(found));
                }
            });
        }
        return shapes;
    }

    /// @param state     The survey state's place in the build's states.
    /// @param feed      Its feed.
    /// @param signature A shape's signature in it.
    /// @return The shape's key, as the records chosen are keyed by shape.
    static String shapeKey(final int state, final Object feed, final String signature) {
        return state + "\n" + feed + "\n" + signature;
    }

    /// @param location A survey location: `stream`, `record` and, optionally, `part`.
    /// @return It as stream, part and record; null where it isn't one.
    static List<Long> location(final Object location) {
        if (location instanceof final Map<?, ?> map
            && map.get("stream") instanceof final Number stream
            && map.get("record") instanceof final Number record) {
            final long part = map.get("part") instanceof final Number number
                    ? number.longValue()
                    : 0L;
            return List.of(stream.longValue(), part, record.longValue());
        }
        return null;
    }

    private static void add(final Set<List<Long>> found, final Object location) {
        NullSafe.consume(location(location), found::add);
    }

    // The build's sample as its survey says it: the sample the user chose (SurveyDoc.SAMPLE) where one feed's
    // survey has one, else the streams the surveys read.
    private static String sampleSaid(final List<Map<String, Object>> states) {
        if (states.size() == 1 && states.getFirst().get(SurveyDoc.SAMPLE) instanceof final Map<?, ?> sample
            && sample.get(SurveySamples.SAID) instanceof final String said && !said.isBlank()) {
            return SurveySamples.PERIOD.equals(sample.get(SurveySamples.KIND))
                   && sample.get(SurveySamples.COUNT) instanceof final Number streams
                    ? said + String.format(Locale.ROOT, ", %,d streams", streams.longValue())
                    : said;
        }
        final Set<Long> read = new LinkedHashSet<>();
        states.forEach(state -> read.addAll(SurveyDoc.streams(state)));
        return String.format(Locale.ROOT, "%,d streams surveyed", read.size()) + (states.size() > 1
                ? " of " + states.size() + " feeds"
                : "");
    }


    // --------------------------------------------------------------------------------


    /// The limits the rounds stop at.
    ///
    /// @param costs What a stream costs to read and the reading budget, or null for no budget.
    /// @param most  The most records.
    /// @param said  The user's choice to go on past the default limits, a sentence for the documentation's note, e.g.
    ///              `The user chose to go on up to 3,000 records.`; null for the defaults.
    record Limits(SampleCover.Costs costs, int most, String said) {

        /// No budget and no most records: every round done.
        static final Limits NONE = new Limits(null, Integer.MAX_VALUE, null);

        /// @param costs What a stream costs to read and the reading budget, or null for no budget.
        /// @return The defaults: the reading budget and [#MOST_RECORDS].
        static Limits defaults(final SampleCover.Costs costs) {
            return new Limits(costs, MOST_RECORDS, null);
        }
    }


    /// What the limits left short of every event type and kind of record having its three records (or every one
    /// the survey kept of it), and what going on would take. Every event type has its first record whatever the
    /// limits; a kind of record may have none, past the most records.
    ///
    /// @param records     The records the limits allow.
    /// @param types       How many event types were looked for.
    /// @param shapes      How many kinds of record (shapes) were looked for.
    /// @param typesShort  How many event types have fewer records than going on would give them.
    /// @param shapesShort How many kinds of record do.
    /// @param shapesNone  How many of those kinds of record have none.
    /// @param noneNamed   The first [SampleCover#MOST_NAMED] of them, each named by its signature.
    /// @param moreRecords The records going on would add.
    /// @param moreStreams The streams going on would capture besides.
    /// @param moreBytes   Their size, in bytes (their Raw Size where known).
    /// @param budget      True if the reading budget stopped a record.
    /// @param most        True if the most records did.
    /// @param allRecords  The records going on would step in all.
    record Shortfall(int records,
                     int types,
                     int shapes,
                     int typesShort,
                     int shapesShort,
                     int shapesNone,
                     List<String> noneNamed,
                     int moreRecords,
                     int moreStreams,
                     long moreBytes,
                     boolean budget,
                     boolean most,
                     int allRecords) {

        /// @return About how long going on would take, in milliseconds: a capture a stream, by its size, and a step a
        /// record.
        long estimateMs() {
            return moreStreams * CAPTURE_MS + moreBytes * CAPTURE_MS_PER_MB / SurveySamples.BYTES_A_MB
                   + moreRecords * RECORD_MS;
        }

        /// @return The form's message, short plain text, e.g. `The documentation's sample is 1,000 records: every
        /// event type has at least one; 40 kinds of record have none and 2,300 kinds of record have fewer than
        /// three. Going on needs about 4,100 more records from 40 more streams (about 60 MB, an estimated 4 min).`
        String summary() {
            final String minutes = SurveySamples.minutes(estimateMs());
            final String time = minutes.startsWith("under")
                    ? minutes
                    : "an estimated " + minutes;
            final String streams = moreStreams == 0
                    ? "from the same streams (" + time + ")"
                    : String.format(Locale.ROOT, "from %,d more streams (about %s, %s)", moreStreams,
                            SurveySamples.megabytes(moreBytes), time);
            return String.format(Locale.ROOT, "The documentation's sample is %,d records: %s. Going on needs about "
                                              + "%,d more records %s.", records, shortSaid(), moreRecords, streams);
        }

        /// @return What is short, e.g. `every event type has at least one; 40 kinds of record have none and 2,300
        /// kinds of record have fewer than three`, or `every event type and kind of record has at least one; 12 event
        /// types have fewer than three`.
        String shortSaid() {
            if (shapesNone == 0) {
                return (types > 0
                        ? "every event type and kind of record has at least one; "
                        : "every kind of record has at least one; ") + fewerSaid();
            }
            final int fewer = typesShort + shapesShort - shapesNone;
            return (types > 0
                    ? "every event type has at least one; "
                    : "") + kinds(0, shapesNone) + (shapesNone == 1
                    ? " has"
                    : " have") + " none" + (fewer == 0
                    ? ""
                    : " and " + kinds(typesShort, shapesShort - shapesNone) + (fewer == 1
                            ? " has"
                            : " have") + " fewer than three");
        }

        /// @return [#summary()] and its question, for the agent to ask in the chat.
        String question() {
            return summary() + " Continue sampling?";
        }

        /// @return Which event types and kinds of record have fewer than three, e.g. `12 event types and 2,300 kinds
        /// of record have fewer than three`.
        String fewerSaid() {
            return kinds(typesShort, shapesShort) + (typesShort + shapesShort == 1
                    ? " has"
                    : " have") + " fewer than three";
        }

        // How many event types and kinds of record, in words, e.g. "12 event types and 2,300 kinds of record".
        private static String kinds(final int eventTypes, final int shapes) {
            final String typesSaid = String.format(Locale.ROOT, "%,d event type%s", eventTypes, eventTypes == 1
                    ? ""
                    : "s");
            final String shapesSaid = String.format(Locale.ROOT, "%,d kind%s of record", shapes, shapes == 1
                    ? ""
                    : "s");
            if (eventTypes == 0) {
                return shapesSaid;
            }
            return shapes == 0
                    ? typesSaid
                    : typesSaid + " and " + shapesSaid;
        }
    }


    /// The records chosen from a survey to step.
    ///
    /// @param locations     The records, stream by stream, then by part and record.
    /// @param shapes        How many shapes have a location.
    /// @param shapesStepped How many of them have a record chosen (fewer only past the limits).
    /// @param streams       How many streams the records are in.
    /// @param sample        The build's sample in words, e.g. `the 24 hours to 2026-12-03T00:00:00Z, 1,000 streams`.
    /// @param types         How many event types of the build's catalogue were looked for; 0 where none was.
    /// @param typesStepped  How many of them have a record chosen.
    /// @param missing       Those of them none of the survey's examples read is recognised as.
    /// @param byShape       True if the records were chosen by shape alone (no catalogue told event types), so the
    ///                      streams' first records fill up to [#FILLED_TO].
    /// @param limits        The limits the rounds stopped at.
    /// @param shortfall     What the limits left short, or null where every round was done.
    record Plan(List<StepLocation> locations,
                int shapes,
                int shapesStepped,
                int streams,
                String sample,
                int types,
                int typesStepped,
                List<String> missing,
                boolean byShape,
                Limits limits,
                Shortfall shortfall) {

        /// @return The most of each stream's first records stepped after its locations: where the records were
        /// chosen by shape alone and every round was done, the rest of [#FILLED_TO] (within the most records), an
        /// even share a stream; 0 for none.
        int share() {
            if (!byShape || shortfall != null) {
                return 0;
            }
            final int left = Math.min(FILLED_TO, limits.most()) - locations.size();
            return left <= 0 || streams == 0
                    ? 0
                    : -Math.floorDiv(-left, streams);
        }

        /// @return The line saying which records were stepped and what they cover, ending with a blank line: every
        /// event type and kind of record at three, or the shortfall; with the event types no record was found of
        /// named.
        String said() {
            final String each = shapesStepped == shapes
                    ? "each of the " + String.format(Locale.ROOT, "%,d", shapes)
                    : "each of " + String.format(Locale.ROOT, "%,d of the %,d", shapesStepped, shapes);
            final String byType = types == 0
                    ? ""
                    : "of each of " + (typesStepped == types
                            ? String.format(Locale.ROOT, "the %,d", types)
                            : String.format(Locale.ROOT, "%,d of the %,d", typesStepped, types))
                      + " event types of the build's catalogue, then ";
            final String said = String.format(Locale.ROOT, "Stepped records chosen from the build's survey: %,d "
                                                           + "records, up to three %sof %s kinds of record (by the "
                                                           + "values naming them, else by their fields) the survey "
                                                           + "found in the build's sample (%s), "
                                                           + "from %,d of its streams%s.",
                    locations.size(), byType, each, sample, streams, share() > 0
                            ? ", then those streams' first records, up to " + Math.min(FILLED_TO, limits.most())
                              + " in all"
                            : "");
            final String chose = limits.said() == null
                    ? ""
                    : " " + limits.said();
            final String none = missing.isEmpty()
                    ? ""
                    : " No sample record of: " + String.join(", ", missing) + (missing.size() == 1
                            ? " (none of the survey's examples read is recognised as it, so its rules show no sample "
                              + "record here)."
                            : " (none of the survey's examples read is recognised as them, so their rules show no "
                              + "sample record here).");
            return said + coverage() + chose + none + "\n\n";
        }

        // What the records cover: every event type and kind of record at three (or every record the survey kept of
        // it), or where the limits stopped and what is short.
        private String coverage() {
            if (shortfall == null) {
                return types == 0
                        ? " Every kind of record has three records, or every one the survey kept of it."
                        : " Every event type and kind of record has three records, or every one the survey kept of "
                          + "it.";
            }
            final List<String> stops = new ArrayList<>();
            if (shortfall.budget() && limits.costs() != null) {
                stops.add("the reading budget (" + limits.costs().budget() / SurveySamples.BYTES_A_MB + " MB)");
            }
            if (shortfall.most()) {
                stops.add(String.format(Locale.ROOT, "the most records stepped (%,d)", limits.most()));
            }
            final String none = shortfall.shapesNone() == 0
                    ? ""
                    : " No record of: " + String.join(", ", shortfall.noneNamed()) + (shortfall.shapesNone()
                                                                                     > shortfall.noneNamed().size()
                            ? String.format(Locale.ROOT, " and %,d more", shortfall.shapesNone()
                                                                         - shortfall.noneNamed().size())
                            : "") + ".";
            return " Stopped at " + String.join(" and ", stops) + ": " + shortfall.shortSaid() + "." + none;
        }
    }


    // The rounds' choice so far: the records chosen, the streams taken, each event type's and shape's records, and
    // what the limits stopped.
    private static final class Chooser {

        private final Limits limits;
        // The cover's streams by the order picked: within the budget.
        private final Map<Long, Integer> rank = new HashMap<>();
        private final Map<List<Long>, String> shapeAt = new HashMap<>();
        private final Map<List<Long>, List<String>> typesAt = new HashMap<>();
        private final Set<List<Long>> chosen = new LinkedHashSet<>();
        private final Set<Long> streamsTaken = new LinkedHashSet<>();
        private final Map<String, Integer> shapeCounts = new LinkedHashMap<>();
        private final Map<String, Integer> typeCounts = new LinkedHashMap<>();
        // The budget spent: the cover's streams from the start, so another stream is taken only where it still fits.
        private long spent;
        private boolean overBudget;
        private boolean overMost;

        private Chooser(final Map<String, List<List<Long>>> shapes,
                        final SurveyEventTypes.Typed typed,
                        final List<Long> cover,
                        final Limits limits) {
            this.limits = limits;
            for (int i = 0; i < cover.size(); i++) {
                rank.put(cover.get(i), i);
                if (limits.costs() != null) {
                    spent += limits.costs().cost(cover.get(i));
                }
            }
            shapes.forEach((shape, locations) -> {
                shapeCounts.put(shape, 0);
                locations.forEach(location -> shapeAt.putIfAbsent(location, shape));
            });
            if (typed != null) {
                typed.byType().forEach((type, examples) -> {
                    typeCounts.put(type, 0);
                    examples.forEach(example -> {
                        typesAt.computeIfAbsent(example.location(), k -> new ArrayList<>()).add(type);
                        placeShape(example);
                    });
                });
                typed.uncatalogued().forEach(this::placeShape);
            }
        }

        private void placeShape(final SurveyEventTypes.Example example) {
            if (shapeCounts.containsKey(example.shape())) {
                shapeAt.putIfAbsent(example.location(), example.shape());
            }
        }

        // One of the candidates not yet chosen: in a stream already taken, else the cover's first, else the first
        // given (a shape's own first location), within the bound; what stops it noted.
        private void pick(final List<List<Long>> candidates, final Bound bound) {
            final List<List<Long>> open = candidates.stream()
                    .filter(location -> !chosen.contains(location))
                    .toList();
            if (open.isEmpty()) {
                return;
            }
            if (bound != Bound.NONE && chosen.size() >= limits.most()) {
                overMost = true;
                return;
            }
            final Optional<List<Long>> best = open.stream()
                    .filter(location -> bound != Bound.BOTH || fits(location))
                    .min(Comparator.<List<Long>>comparingInt(location -> streamsTaken.contains(location.getFirst())
                                    ? 0
                                    : 1)
                            .thenComparingInt(location -> rank.getOrDefault(location.getFirst(),
                                    Integer.MAX_VALUE)));
            if (best.isEmpty()) {
                overBudget = true;
                return;
            }
            take(best.get());
        }

        // A record whose stream is taken or the cover's, or that still fits the budget (the first whatever its cost).
        private boolean fits(final List<Long> location) {
            final long stream = location.getFirst();
            return limits.costs() == null
                   || streamsTaken.contains(stream)
                   || rank.containsKey(stream)
                   || streamsTaken.isEmpty() && rank.isEmpty()
                   || spent + limits.costs().cost(stream) <= limits.costs().budget();
        }

        private void take(final List<Long> location) {
            chosen.add(location);
            final long stream = location.getFirst();
            if (streamsTaken.add(stream) && limits.costs() != null && !rank.containsKey(stream)) {
                spent += limits.costs().cost(stream);
            }
            NullSafe.consume(shapeAt.get(location), shape -> shapeCounts.merge(shape, 1, Integer::sum));
            typesAt.getOrDefault(location, List.of()).forEach(type -> typeCounts.merge(type, 1, Integer::sum));
        }

        private boolean stopped() {
            return overBudget || overMost;
        }

        // How many have a record.
        private int held(final Map<String, Integer> counts) {
            return (int) counts.values().stream().filter(count -> count > 0).count();
        }

        // How many have fewer records here than the rounds without limits give them (up to ROUNDS).
        private int fewer(final Map<String, Integer> here, final Map<String, Integer> all) {
            int fewer = 0;
            for (final Map.Entry<String, Integer> entry : here.entrySet()) {
                if (entry.getValue() < Math.min(ROUNDS, all.getOrDefault(entry.getKey(), 0))) {
                    fewer++;
                }
            }
            return fewer;
        }
    }


    // Which limits a pick is within.
    private enum Bound {
        // None: an event type's first record.
        NONE,
        // The most records, whatever the budget: a shape's first.
        MOST,
        // The most records and the budget: a second or third.
        BOTH
    }
}
