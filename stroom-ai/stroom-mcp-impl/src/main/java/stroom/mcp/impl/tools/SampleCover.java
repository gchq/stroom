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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/// The fewest of a survey's streams that hold every kind of event (shape) it found (decided by the user,
/// 2026-12-03): a greedy set cover over each shape's locations (a record in each of a few streams, and its examples'),
/// so the catalogue reads the records of every shape, not the survey's newest streams. Seen in user testing
/// (2026-12-03): a 24-hour window of 1,000 streams surveyed, and the catalogue read its last 5.
final class SampleCover {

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

    /// @param states  The build's survey states (one a feed).
    /// @param streams Streams read.
    /// @return Whether they are the streams [#of] picks (in any order): the cover said; empty otherwise.
    static Optional<Cover> ifCover(final List<Map<String, Object>> states,
                                   final List<Long> streams,
                                   final int most) {
        if (states.isEmpty() || streams.isEmpty()) {
            return Optional.empty();
        }
        final Cover cover = of(states, most);
        return Set.copyOf(cover.streams()).equals(Set.copyOf(streams))
                ? Optional.of(cover)
                : Optional.empty();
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
}
