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
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/// The fewest of a survey's streams that hold every kind of event (shape) it found (decided by the user,
/// 2026-12-03): a greedy set cover over each shape's locations (a record in each of a few streams, and its examples'),
/// so the catalogue reads the records of every shape, not the survey's newest streams. Seen in user testing
/// (2026-12-03): a 24-hour window of 1,000 streams surveyed, and the catalogue read its last 5.
final class SampleCover {

    /// The most of a shape's examples read where no stream read holds it.
    static final int EXAMPLES_A_SHAPE = 3;
    /// The most kinds of event named as left with no example read.
    static final int MOST_NAMED = 5;
    /// The most characters of a kind's signature named.
    static final int NAME_CHARS = 60;

    private SampleCover() {
        // Static methods only.
    }

    /// The fewest streams holding the shapes given, picked as [#within] picks them: the stream holding the most
    /// shapes not yet held first (of those holding as many, the lowest id), while their costs fit the budget, the
    /// first whatever its cost. One cover for the catalogue's sample, the plan's streams ([StroomBuildFacts]) and the
    /// documentation's stepping ([SurveySteps]) (decided by the user, 2026-12-04: the plan and the documentation
    /// took at most 20 streams, whatever their size).
    ///
    /// @param shapes Each shape's streams, by the shape.
    /// @param costs  What a stream costs to read and the budget, or null for no budget.
    /// @return The streams, in the order picked; the shapes they don't hold are past the budget.
    static List<Long> coverWithin(final Map<String, Set<Long>> shapes, final Costs costs) {
        return cover(shapes, new Budget(costs, new HashMap<>())).streams();
    }

    /// The streams catalogue_event_types reads within its budget (decided by the user, 2026-12-03): the fewest
    /// holding the survey's shapes ([#coverWithin]); of streams given, those holding the shapes first, then the rest
    /// in the order given while they fit. The first stream is read whatever its cost. The shapes the streams picked
    /// don't hold are read from a few of their examples only ([#over]).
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
        final Budget budget = new Budget(costs, new HashMap<>());
        final Picking picking = cover(shapes, budget);
        final List<Long> picked = new ArrayList<>(picking.streams());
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
        return over(states, picked, costs == null
                ? null
                : costs.budget(), picking.full() || !leftOut.isEmpty(), leftOut, location -> true);
    }

    /// What is read once the streams are: a shape is held by a stream read only where one of its locations is within
    /// what was read of it (review #12, decided by the user 2026-12-04: a stream read only to its share holds the
    /// shapes of its records past it no more than a stream not read); the others are read from their examples.
    ///
    /// @param states The build's survey states (one a feed).
    /// @param read   What [#within] picked.
    /// @param readAt Whether a location (stream, part, record) is within what was read of its stream.
    /// @return What is read.
    static Read after(final List<Map<String, Object>> states,
                      final Read read,
                      final Predicate<List<Long>> readAt) {
        return over(states, read.streams(), read.budget(), read.full(), read.leftOut(), readAt);
    }

    // The greedy cover of the shapes within the budget, its costs taken from it: the streams picked, and whether the
    // budget held no more while shapes were left.
    private static Picking cover(final Map<String, Set<Long>> shapes, final Budget budget) {
        final Set<String> left = new LinkedHashSet<>(shapes.keySet());
        left.removeIf(shape -> shapes.get(shape).isEmpty());
        final List<Long> picked = new ArrayList<>();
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
                return new Picking(List.copyOf(picked), true);
            }
            budget.take(best.get());
            picked.add(best.get());
            left.removeIf(shape -> shapes.get(shape).contains(best.get()));
        }
        return new Picking(List.copyOf(picked), false);
    }

    /// The streams read, and a few examples of each of the survey's shapes they don't hold, read from where the
    /// survey found them, in any stream (decided by the user 2026-12-04: of streams given or not).
    ///
    /// @param states  The build's survey states (one a feed).
    /// @param streams The streams read.
    /// @param budget  The budget, in characters, or null without one.
    /// @param full    True if the budget held no more streams.
    /// @param leftOut The streams given and left out.
    /// @param readAt  Whether a location (stream, part, record) of a stream read is within what is read of it.
    /// @return What is read.
    static Read over(final List<Map<String, Object>> states,
                     final List<Long> streams,
                     final Long budget,
                     final boolean full,
                     final List<Long> leftOut,
                     final Predicate<List<Long>> readAt) {
        final Map<String, Set<Long>> shapes = shapeStreams(states);
        shapes.values().removeIf(Set::isEmpty);
        final Map<String, List<List<Long>>> locations = shapeLocations(states);
        final Map<String, Integer> counts = shapeCounts(states);
        final Map<Long, Map<Integer, Set<Long>>> examples = new TreeMap<>();
        final List<ExampleShape> exampleShapes = new ArrayList<>();
        int held = 0;
        int fromExamples = 0;
        int unread = 0;
        for (final Map.Entry<String, Set<Long>> shape : shapes.entrySet()) {
            final List<List<Long>> located = locations.getOrDefault(shape.getKey(), List.of());
            final boolean inRead = located.isEmpty()
                    // A shape kept before shapes kept locations: held by the streams it was seen in.
                    ? shape.getValue().stream().anyMatch(streams::contains)
                    : located.stream().anyMatch(location -> streams.contains(location.getFirst())
                                                            && readAt.test(location));
            if (inRead) {
                held++;
                continue;
            }
            final List<List<Long>> found = located.stream()
                    .limit(EXAMPLES_A_SHAPE)
                    .toList();
            if (found.isEmpty()) {
                unread++;
                continue;
            }
            fromExamples++;
            exampleShapes.add(new ExampleShape(shape.getKey(), counts.getOrDefault(shape.getKey(), 0), found));
            found.forEach(location -> examples.computeIfAbsent(location.get(0), stream -> new TreeMap<>())
                    .computeIfAbsent(location.get(1).intValue(), part -> new TreeSet<>())
                    .add(location.get(2)));
        }
        return new Read(List.copyOf(streams), held, shapes.size(), fromExamples, unread, examples,
                List.copyOf(exampleShapes), List.copyOf(leftOut), budget, full, 0, List.of(), 0);
    }

    /// The survey's examples of shapes the streams read hold, but whose kind values are far commoner in the survey
    /// than in what was read ([SurveyKindCounts], decided by the user 2026-12-09): up to [#EXAMPLES_A_SHAPE] of
    /// each, as for a shape the streams don't hold, those already read left out; to be read in the order
    /// [Read#examplesInOrder()] gives.
    ///
    /// @param states      The build's survey states (one a feed).
    /// @param keys        The shapes, by their keys ([#key]).
    /// @param readAlready Whether a location (stream, part, record) was read already.
    /// @return Only the shapes' examples to read: no streams.
    static Read commoner(final List<Map<String, Object>> states,
                         final Set<String> keys,
                         final Predicate<List<Long>> readAlready) {
        final Map<String, List<List<Long>>> locations = shapeLocations(states);
        final Map<String, Integer> counts = shapeCounts(states);
        final Map<Long, Map<Integer, Set<Long>>> examples = new TreeMap<>();
        final List<ExampleShape> exampleShapes = new ArrayList<>();
        for (final String key : keys) {
            final List<List<Long>> found = locations.getOrDefault(key, List.of()).stream()
                    .filter(location -> !readAlready.test(location))
                    .limit(EXAMPLES_A_SHAPE)
                    .toList();
            if (found.isEmpty()) {
                continue;
            }
            exampleShapes.add(new ExampleShape(key, counts.getOrDefault(key, 0), found));
            found.forEach(location -> examples.computeIfAbsent(location.get(0), stream -> new TreeMap<>())
                    .computeIfAbsent(location.get(1).intValue(), part -> new TreeSet<>())
                    .add(location.get(2)));
        }
        return new Read(List.of(), 0, 0, 0, 0, examples, List.copyOf(exampleShapes), List.of(), null, false, 0,
                List.of(), 0);
    }

    /// @param index     A survey state's index among the build's.
    /// @param state     The survey state.
    /// @param signature A shape's signature in it.
    /// @return The shape's key, as the cover keys it (`<state index>\n<feed>\n<signature>`).
    static String key(final int index, final Map<String, Object> state, final String signature) {
        return index + "\n" + state.get("feed") + "\n" + signature;
    }

    // Each shape's count of records in the survey, by the shape as [#shapeStreams] keys it.
    private static Map<String, Integer> shapeCounts(final List<Map<String, Object>> states) {
        final Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < states.size(); i++) {
            final String feed = i + "\n" + states.get(i).get("feed");
            JsonValues.mapOrEmpty(states.get(i).get("shapes")).forEach((signature, shape) -> {
                if (shape instanceof final Map<?, ?> map && map.get("count") instanceof final Number count) {
                    counts.put(feed + "\n" + signature, count.intValue());
                }
            });
        }
        return counts;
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


    /// What reading a stream costs, and how much may be read.
    interface Costs {

        /// @param streamId A stream.
        /// @return The characters reading it costs: its size, up to the most read of a stream.
        long cost(long streamId);

        /// @return The most characters read.
        long budget();

        /// @param streamId A stream.
        /// @return Its size in bytes, for an estimate of what reading it takes: its Raw Size where known, else its
        /// cost.
        default long size(final long streamId) {
            return cost(streamId);
        }
    }


    /// What the catalogue reads of a build's sample.
    ///
    /// @param streams      The streams read.
    /// @param held         How many of the survey's shapes they hold.
    /// @param shapes       How many shapes the survey found.
    /// @param fromExamples How many shapes are read from their examples only.
    /// @param unread       How many shapes are read neither way (no example of them where they may be read).
    /// @param examples     The examples' records to read, by stream and part.
    /// @param exampleShapes The shapes read from their examples, each with its records' count and its examples.
    /// @param leftOut      The streams given and left out.
    /// @param budget       The budget, in characters, or null without one.
    /// @param full         True if the budget held no more streams.
    /// @param examplesCut  How many of the examples' records were left out, past the budget.
    /// @param noExample    The shapes (their keys) left with no example read, every one of theirs past the budget.
    /// @param commoner     How many shapes the streams hold were read from their examples too, their kind values
    ///                     far commoner in the survey ([#commoner]).
    record Read(List<Long> streams,
                int held,
                int shapes,
                int fromExamples,
                int unread,
                Map<Long, Map<Integer, Set<Long>>> examples,
                List<ExampleShape> exampleShapes,
                List<Long> leftOut,
                Long budget,
                boolean full,
                int examplesCut,
                List<String> noExample,
                int commoner) {

        /// @param budget The budget, in characters, or null without one.
        /// @param full   True if the budget held no more streams.
        /// @return This, picked within that budget: what is read is the same, only what is said of the budget
        /// differs.
        Read withBudget(final Long budget, final boolean full) {
            return new Read(streams, held, shapes, fromExamples, unread, examples, exampleShapes, leftOut, budget,
                    full, examplesCut, noExample, commoner);
        }

        /// @param cut The examples' records left out, past the budget (stream, part, record).
        /// @return This, with how many were left out said, and the shapes left with none of theirs read named.
        Read withExamplesCut(final Collection<List<Long>> cut) {
            final Set<List<Long>> cutAt = Set.copyOf(cut);
            final List<String> none = exampleShapes.stream()
                    .filter(shape -> cutAt.containsAll(shape.locations()))
                    .sorted(ExampleShape.RAREST_FIRST)
                    .map(ExampleShape::key)
                    .toList();
            return new Read(streams, held, shapes, fromExamples, unread, examples, exampleShapes, leftOut, budget,
                    full, cutAt.size(), none, commoner);
        }

        /// @param shapes How many shapes the streams hold were read from their examples too ([SampleCover#commoner]).
        /// @return This, saying so.
        Read withCommoner(final int shapes) {
            return new Read(streams, held, this.shapes, fromExamples, unread, examples, exampleShapes, leftOut,
                    budget, full, examplesCut, noExample, shapes);
        }

        /// The examples' records in the order they are read within the budget (decided by the user 2026-12-07):
        /// breadth-first, one of every shape's first, then a second of each, then a third; within a round the
        /// rarest shapes (fewest records in the survey) first, of those as rare by their key. So the budget can't
        /// leave a rare shape with no example while common shapes keep a second and a third.
        ///
        /// @return The records (stream, part, record), each once.
        List<List<Long>> examplesInOrder() {
            final List<ExampleShape> rarestFirst = exampleShapes.stream()
                    .sorted(ExampleShape.RAREST_FIRST)
                    .toList();
            final Set<List<Long>> order = new LinkedHashSet<>();
            for (int round = 0; round < EXAMPLES_A_SHAPE; round++) {
                for (final ExampleShape shape : rarestFirst) {
                    if (round < shape.locations().size()) {
                        order.add(shape.locations().get(round));
                    }
                }
            }
            return List.copyOf(order);
        }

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
            if (commoner > 0) {
                said.put("shapes_commoner_in_survey", commoner);
                text.append("; ").append(commoner).append(" kind(s) far commoner in the survey than in what was "
                                                          + "read also read from their survey examples");
            }
            if (examplesCut > 0) {
                said.put("examples_cut", examplesCut);
                text.append("; ").append(examplesCut).append(" of their example records not read");
            }
            if (!noExample.isEmpty()) {
                final List<String> named = noExample.stream()
                        .limit(MOST_NAMED)
                        .map(Read::nameOf)
                        .toList();
                said.put("kinds_without_examples", named);
                text.append(", leaving ").append(noExample.size()).append(" kind(s) with no example read: ")
                        .append(String.join(", ", named))
                        .append(noExample.size() > named.size()
                                ? " and " + (noExample.size() - named.size()) + " more"
                                : "");
            }
            if (unread > 0) {
                said.put("shapes_unread", unread);
                text.append("; ").append(unread).append(" kind(s) not read (no example of them in the streams that "
                                                        + "may be read)");
            }
            if ((full || examplesCut > 0) && budget != null) {
                text.append(" (the catalogue's reading budget, ").append(budgetSaid()).append(" MB, holds no more ")
                        .append(full && examplesCut > 0
                                ? "streams or examples"
                                : full
                                        ? "streams"
                                        : "examples")
                        .append(")");
            }
            said.put("said", text.toString());
            return said;
        }

        /// @param key A shape's key (state, feed and signature).
        /// @return It named by its signature (the key's last line), cut short past [SampleCover#NAME_CHARS].
        static String nameOf(final String key) {
            final String signature = key.substring(key.lastIndexOf('\n') + 1);
            return signature.length() > NAME_CHARS
                    ? signature.substring(0, NAME_CHARS) + "..."
                    : signature;
        }

        // The budget in MB, or ? without one.
        private String budgetSaid() {
            return budget == null
                    ? "?"
                    : String.valueOf(budget / SurveySamples.BYTES_A_MB);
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


    /// A shape read from its examples only.
    ///
    /// @param key       The shape, by its state and signature (`<state index>\n<feed>\n<signature>`).
    /// @param count     Its records in the survey.
    /// @param locations Its examples' records (stream, part, record), in the order kept, at most
    ///                  [#EXAMPLES_A_SHAPE].
    record ExampleShape(String key, int count, List<List<Long>> locations) {

        /// The rarest shapes first (fewest records in the survey), of those as rare by their key.
        static final Comparator<ExampleShape> RAREST_FIRST = Comparator.comparingInt(ExampleShape::count)
                .thenComparing(ExampleShape::key);
    }


    // The streams a cover picked, and whether the budget held no more while shapes were left.
    private record Picking(List<Long> streams, boolean full) {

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
