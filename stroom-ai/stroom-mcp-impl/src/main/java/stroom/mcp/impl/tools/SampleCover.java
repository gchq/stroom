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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/// The fewest of a survey's streams that hold every kind of event (shape) it found (decided by the user,
/// 2026-12-03): a greedy set cover over each shape's locations (a record in each of a few streams, and its examples'),
/// so the catalogue reads the records of every shape, not the survey's newest streams. Seen in user testing
/// (2026-12-03): a 24-hour window of 1,000 streams surveyed, and the catalogue read its last 5.
final class SampleCover {

    /// The most of a shape's examples read where no stream read holds it.
    static final int EXAMPLES_A_SHAPE = 3;

    private SampleCover() {
        // Static methods only.
    }

    /// @param states The build's survey states (one a feed).
    /// @param most   The most streams.
    /// @return The streams, in the order picked (each holding the most shapes not yet held), and how many shapes
    /// they hold of how many.
    static Cover of(final List<Map<String, Object>> states, final int most) {
        return ofShapes(shapeStreams(states), most);
    }

    /// As [#of], over shapes' streams already read from the survey states.
    ///
    /// @param shapes Each shape's streams, by the shape.
    /// @param most   The most streams.
    /// @return The streams, in the order picked, and how many shapes they hold of how many.
    static Cover ofShapes(final Map<String, Set<Long>> shapes, final int most) {
        final Set<String> left = new LinkedHashSet<>(shapes.keySet());
        left.removeIf(shape -> shapes.get(shape).isEmpty());
        final List<Long> picked = new ArrayList<>();
        while (!left.isEmpty() && picked.size() < most) {
            // The stream holding the most shapes not yet held; of those holding as many, the lowest id.
            final Map<Long, Integer> holds = new TreeMap<>();
            left.forEach(shape -> shapes.get(shape).forEach(stream -> holds.merge(stream, 1, Integer::sum)));
            final long best = holds.entrySet().stream()
                    .max(Map.Entry.<Long, Integer>comparingByValue()
                            .thenComparing(Map.Entry.<Long, Integer>comparingByKey((a, b) -> Long.compare(b, a))))
                    .orElseThrow()
                    .getKey();
            picked.add(best);
            left.removeIf(shape -> shapes.get(shape).contains(best));
        }
        return new Cover(List.copyOf(picked), held(shapes, picked), shapes.size());
    }

    /// The streams catalogue_event_types reads within its budget (decided by the user, 2026-12-03): the fewest
    /// holding the survey's shapes, picked as [#of] picks them while their costs fit the budget; of streams given,
    /// those holding the shapes first, then the rest in the order given while they fit. The first stream is read
    /// whatever its cost. The shapes the streams picked don't hold are read from a few of their examples only
    /// ([#over]).
    ///
    /// @param states The build's survey states (one a feed); none reads the streams given in order.
    /// @param given  The streams given, or null to pick from the survey's.
    /// @param costs  What a stream costs to read and the budget, or null for no budget.
    /// @return The streams picked, the examples of the shapes they don't hold, and what was left out.
    static Read within(final List<Map<String, Object>> states, final List<Long> given, final Costs costs) {
        final Map<String, Set<Long>> shapes = new LinkedHashMap<>();
        shapeStreams(states).forEach((shape, streams) -> {
            final Set<Long> kept = new LinkedHashSet<>(streams);
            if (given != null) {
                kept.retainAll(given);
            }
            shapes.put(shape, kept);
        });
        final Map<Long, Long> known = new HashMap<>();
        final Budget budget = new Budget(costs, known);
        final Set<String> left = new LinkedHashSet<>(shapes.keySet());
        left.removeIf(shape -> shapes.get(shape).isEmpty());
        final List<Long> picked = new ArrayList<>();
        boolean full = false;
        while (!left.isEmpty()) {
            // The streams holding the most shapes not yet held first; of those holding as many, the lowest id.
            final Map<Long, Integer> holds = new TreeMap<>();
            left.forEach(shape -> shapes.get(shape).forEach(stream -> holds.merge(stream, 1, Integer::sum)));
            final Optional<Long> best = holds.entrySet().stream()
                    .sorted(Map.Entry.<Long, Integer>comparingByValue().reversed()
                            .thenComparing(Map.Entry.comparingByKey()))
                    .map(Map.Entry::getKey)
                    .filter(stream -> picked.isEmpty() || budget.fits(stream))
                    .findFirst();
            if (best.isEmpty()) {
                full = true;
                break;
            }
            budget.take(best.get());
            picked.add(best.get());
            left.removeIf(shape -> shapes.get(shape).contains(best.get()));
        }
        final List<Long> leftOut = new ArrayList<>();
        if (given != null) {
            for (final Long stream : given) {
                if (picked.contains(stream)) {
                    continue;
                }
                if (picked.isEmpty() || budget.fits(stream)) {
                    budget.take(stream);
                    picked.add(stream);
                } else {
                    leftOut.add(stream);
                }
            }
        }
        return over(states, picked, given, costs == null
                ? null
                : costs.budget(), full || !leftOut.isEmpty(), leftOut);
    }

    /// The streams read, and a few examples of each of the survey's shapes they don't hold, read from where the
    /// survey found them.
    ///
    /// @param states  The build's survey states (one a feed).
    /// @param streams The streams read.
    /// @param given   The streams given (examples are read only from them), or null for any.
    /// @param budget  The budget, in characters, or null without one.
    /// @param full    True if the budget held no more streams.
    /// @param leftOut The streams given and left out.
    /// @return What is read.
    static Read over(final List<Map<String, Object>> states,
                     final List<Long> streams,
                     final List<Long> given,
                     final Long budget,
                     final boolean full,
                     final List<Long> leftOut) {
        final Map<String, Set<Long>> shapes = shapeStreams(states);
        shapes.values().removeIf(Set::isEmpty);
        final Map<String, List<List<Long>>> locations = shapeLocations(states);
        final Map<Long, Map<Integer, Set<Long>>> examples = new TreeMap<>();
        int fromExamples = 0;
        int unread = 0;
        for (final Map.Entry<String, Set<Long>> shape : shapes.entrySet()) {
            if (shape.getValue().stream().anyMatch(streams::contains)) {
                continue;
            }
            final List<List<Long>> found = locations.getOrDefault(shape.getKey(), List.of()).stream()
                    .filter(location -> given == null || given.contains(location.getFirst()))
                    .limit(EXAMPLES_A_SHAPE)
                    .toList();
            if (found.isEmpty()) {
                unread++;
                continue;
            }
            fromExamples++;
            found.forEach(location -> examples.computeIfAbsent(location.get(0), stream -> new TreeMap<>())
                    .computeIfAbsent(location.get(1).intValue(), part -> new TreeSet<>())
                    .add(location.get(2)));
        }
        return new Read(List.copyOf(streams), held(shapes, streams), shapes.size(), fromExamples, unread, examples,
                List.copyOf(leftOut), budget, full);
    }

    // Each shape's streams, by the shape (its state and signature): for an aggregated feed's build with a scope, its
    // scope's shapes only, by their examples of the scope's records.
    private static Map<String, Set<Long>> shapeStreams(final List<Map<String, Object>> states) {
        final Map<String, Set<Long>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < states.size(); i++) {
            final Map<String, Object> state = states.get(i);
            // By the state (one a feed) and the signature.
            final String feed = i + "\n" + state.get("feed");
            final Optional<SourceTypeScope> scope = SourceTypeScope.ofSurvey(state, null, List.of());
            JsonValues.mapOrEmpty(state.get("shapes")).forEach((signature, shape) -> {
                if (shape instanceof final Map<?, ?> map && scope.map(found -> found.shapeInScope(map)).orElse(true)) {
                    shapes.put(feed + "\n" + signature, streamsOf(map, scope.orElse(null)));
                }
            });
        }
        return shapes;
    }

    // Each shape's locations (stream, part, record), by the shape as [#shapeStreams] keys it: its locations and its
    // examples' (only its examples of the scope's records, with a scope), in the order kept.
    private static Map<String, List<List<Long>>> shapeLocations(final List<Map<String, Object>> states) {
        final Map<String, List<List<Long>>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < states.size(); i++) {
            final Map<String, Object> state = states.get(i);
            final String feed = i + "\n" + state.get("feed");
            final Optional<SourceTypeScope> scope = SourceTypeScope.ofSurvey(state, null, List.of());
            JsonValues.mapOrEmpty(state.get("shapes")).forEach((signature, shape) -> {
                if (!(shape instanceof final Map<?, ?> map)
                    || !scope.map(found -> found.shapeInScope(map)).orElse(true)) {
                    return;
                }
                final Set<List<Long>> found = new LinkedHashSet<>();
                if (scope.isEmpty()) {
                    JsonValues.listOrEmpty(map.get(Shapes.LOCATIONS)).forEach(location -> addLocation(found,
                            location));
                }
                for (final Map<String, Object> example : JsonValues.maps(map.get("examples"))) {
                    if (scope.map(within -> within.exampleInScope(example)).orElse(true)) {
                        addLocation(found, example.get("location"));
                    }
                }
                shapes.put(feed + "\n" + signature, List.copyOf(found));
            });
        }
        return shapes;
    }

    private static void addLocation(final Set<List<Long>> found, final Object location) {
        if (location instanceof final Map<?, ?> map
            && map.get("stream") instanceof final Number stream
            && map.get("record") instanceof final Number record) {
            final long part = map.get("part") instanceof final Number number
                    ? number.longValue()
                    : 0L;
            found.add(List.of(stream.longValue(), part, record.longValue()));
        }
    }

    private static int held(final Map<String, Set<Long>> shapes, final List<Long> streams) {
        return (int) shapes.values().stream()
                .filter(held -> held.stream().anyMatch(streams::contains))
                .count();
    }

    // A shape's streams: those of its locations and its examples (only its examples of the scope's records, with a
    // scope: a location doesn't say its record's source type); for a survey kept before shapes kept locations, the
    // streams it was seen in.
    private static Set<Long> streamsOf(final Map<?, ?> shape, final SourceTypeScope scope) {
        final Set<Long> streams = new LinkedHashSet<>();
        if (scope == null) {
            JsonValues.listOrEmpty(shape.get(Shapes.LOCATIONS)).forEach(location -> addStream(streams, location));
        }
        JsonValues.listOrEmpty(shape.get("examples")).forEach(example -> {
            if (example instanceof final Map<?, ?> map && (scope == null || scope.exampleInScope(map))) {
                addStream(streams, map.get("location"));
            }
        });
        if (streams.isEmpty() && scope == null) {
            JsonValues.listOrEmpty(shape.get("streams")).forEach(id -> {
                if (id instanceof final Number number) {
                    streams.add(number.longValue());
                }
            });
        }
        return streams;
    }

    private static void addStream(final Set<Long> streams, final Object location) {
        if (location instanceof final Map<?, ?> map && map.get("stream") instanceof final Number number) {
            streams.add(number.longValue());
        }
    }


    // --------------------------------------------------------------------------------


    /// The streams that hold a survey's shapes.
    ///
    /// @param streams The streams, in the order picked.
    /// @param held    How many shapes they hold.
    /// @param shapes  How many shapes the survey found.
    record Cover(List<Long> streams, int held, int shapes) {

        /// @return What was read, said in a catalogue result: the streams, and how many shapes they hold.
        Map<String, Object> said() {
            final Map<String, Object> said = new LinkedHashMap<>();
            said.put("streams", streams);
            said.put("shapes_held", held);
            said.put("shapes", shapes);
            said.put("said", streams.size() + " stream(s) of the survey's sample, the fewest holding "
                             + (held == shapes
                    ? "every one of the " + shapes + " kinds of event it found"
                    : held + " of the " + shapes + " kinds of event it found (the rest past the most read)"));
            return said;
        }
    }


    /// What reading a stream costs, and how much may be read.
    interface Costs {

        /// @param streamId A stream.
        /// @return The characters reading it costs: its size, up to the most read of a stream.
        long cost(long streamId);

        /// @return The most characters read.
        long budget();
    }


    /// What the catalogue reads of a build's sample.
    ///
    /// @param streams      The streams read.
    /// @param held         How many of the survey's shapes they hold.
    /// @param shapes       How many shapes the survey found.
    /// @param fromExamples How many shapes are read from their examples only.
    /// @param unread       How many shapes are read neither way (no example of them where they may be read).
    /// @param examples     The examples' records to read, by stream and part.
    /// @param leftOut      The streams given and left out.
    /// @param budget       The budget, in characters, or null without one.
    /// @param full         True if the budget held no more streams.
    record Read(List<Long> streams,
                int held,
                int shapes,
                int fromExamples,
                int unread,
                Map<Long, Map<Integer, Set<Long>>> examples,
                List<Long> leftOut,
                Long budget,
                boolean full) {

        /// @return What was read, said in a catalogue result; null when the survey found no shapes.
        Map<String, Object> said() {
            if (shapes == 0) {
                return null;
            }
            final Map<String, Object> said = new LinkedHashMap<>();
            said.put("streams", streams);
            said.put("shapes_held", held);
            said.put("shapes", shapes);
            final StringBuilder text = new StringBuilder(streams.size() + " stream(s) read for " + (held == shapes
                    ? "every one of the " + shapes
                    : held + " of the " + shapes) + " kinds of event the survey found");
            if (fromExamples > 0) {
                said.put("shapes_from_examples", fromExamples);
                text.append("; ").append(fromExamples).append(" rarer kind(s) read from their survey examples only");
            }
            if (unread > 0) {
                said.put("shapes_unread", unread);
                text.append("; ").append(unread).append(" kind(s) not read (no example of them in the streams that "
                                                        + "may be read)");
            }
            if (full && budget != null) {
                text.append(" (the catalogue's reading budget, ").append(budget / SurveySamples.BYTES_A_MB)
                        .append(" MB, holds no more streams)");
            }
            said.put("said", text.toString());
            return said;
        }

        /// @return The streams given and left out, said; null when none was.
        String leftOutSaid() {
            if (leftOut.isEmpty()) {
                return null;
            }
            return leftOut.size() + " of the stream_ids given not read whole, past the catalogue's reading budget ("
                   + (budget == null
                    ? "?"
                    : budget / SurveySamples.BYTES_A_MB) + " MB): " + leftOut + (fromExamples > 0
                    ? "; the kinds of event only they hold are read from their survey examples"
                    : "");
        }
    }


    // The costs of the streams weighed, each found once, against what is left of the budget.
    private static final class Budget {

        private final Costs costs;
        private final Map<Long, Long> known;
        private long spent;

        private Budget(final Costs costs, final Map<Long, Long> known) {
            this.costs = costs;
            this.known = known;
        }

        private boolean fits(final long stream) {
            return costs == null || spent + cost(stream) <= costs.budget();
        }

        private void take(final long stream) {
            spent += cost(stream);
        }

        private long cost(final long stream) {
            return costs == null
                    ? 0
                    : known.computeIfAbsent(stream, costs::cost);
        }
    }
}
