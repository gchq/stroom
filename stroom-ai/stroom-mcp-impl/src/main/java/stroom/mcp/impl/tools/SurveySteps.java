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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/// The records the documentation steps where the build has a survey (decided by the user, 2026-12-03): chosen for
/// coverage, not a count of records from a few streams. The survey's streams that hold its kinds of event (shapes)
/// are picked as the catalogue picks them, within its reading budget ([SampleCover#coverWithin], 2026-12-04); one
/// record of each shape is taken first, so every shape is stepped (a shape past the budget from its own first
/// location), then a second of each where one is in a stream already taken. The rest of [#MOST_RECORDS] is filled
/// from those streams' first records ([Plan#share()]), for the kinds of event a shape holds more than one of (told by
/// a field's value, which the survey's shapes, by the records' fields, don't tell apart: seen in
/// TestE2eGroupInLaterParts, three operations one shape). The records are given stream by stream, so each stream is
/// captured once for all of its records: stepping costs a capture a stream, not a step a record; no stream is
/// captured for filling alone.
///
/// Seen in user testing (2026-12-03): a 24-hour sample of 1,000 streams surveyed, and the documentation stepped the
/// first 200 records of the build's 10 processed streams and 60 survey examples, so most rules said "(no sample
/// record reaches this rule)".
final class SurveySteps {

    /// The most records stepped from the survey's locations: one of each shape first, then a second of each.
    static final int MOST_RECORDS = 300;
    /// The most records of one shape stepped.
    static final int A_SHAPE = 2;

    private SurveySteps() {
        // Static methods only.
    }

    /// @param states The build's survey states (one a feed).
    /// @param scope  The source type group's scope whose pipeline is stepped (its own shapes and examples only),
    ///               or null for every shape.
    /// @param most   The most records.
    /// @param costs  What a stream costs to read and the catalogue's reading budget ([SampleStreamTexts#costs()]),
    ///               or null for no budget.
    /// @return The records to step, stream by stream; none where the survey kept no locations.
    static Plan of(final List<Map<String, Object>> states,
                   final SourceTypeScope scope,
                   final int most,
                   final SampleCover.Costs costs) {
        final Map<String, List<List<Long>>> shapes = shapeLocations(states, scope);
        final Map<String, Set<Long>> shapeStreams = new LinkedHashMap<>();
        shapes.forEach((shape, locations) -> {
            final Set<Long> streams = new LinkedHashSet<>();
            locations.forEach(location -> streams.add(location.getFirst()));
            shapeStreams.put(shape, streams);
        });
        final List<Long> cover = SampleCover.coverWithin(shapeStreams, costs);
        final Map<Long, Integer> rank = new HashMap<>();
        for (int i = 0; i < cover.size(); i++) {
            rank.put(cover.get(i), i);
        }
        // Each shape's first record in the stream picked first that holds it; a shape the picked streams don't hold
        // (past the reading budget) its first location.
        final Set<List<Long>> chosen = new LinkedHashSet<>();
        final Set<Long> streamsTaken = new LinkedHashSet<>();
        final Map<String, List<Long>> firsts = new LinkedHashMap<>();
        for (final Map.Entry<String, List<List<Long>>> entry : shapes.entrySet()) {
            if (chosen.size() >= most) {
                break;
            }
            final List<Long> first = entry.getValue().stream()
                    .min(Comparator.comparingInt(location -> rank.getOrDefault(location.getFirst(),
                            Integer.MAX_VALUE)))
                    .orElseThrow();
            firsts.put(entry.getKey(), first);
            chosen.add(first);
            streamsTaken.add(first.getFirst());
        }
        // A second of each, from a stream already taken: no stream captured for a second record alone.
        for (final Map.Entry<String, List<Long>> first : firsts.entrySet()) {
            if (chosen.size() >= most) {
                break;
            }
            shapes.get(first.getKey()).stream()
                    .filter(location -> !chosen.contains(location) && streamsTaken.contains(location.getFirst()))
                    .limit(A_SHAPE - 1L)
                    .forEach(chosen::add);
        }
        final List<Long> streamOrder = new ArrayList<>(cover);
        streamsTaken.stream().filter(stream -> !rank.containsKey(stream)).forEach(streamOrder::add);
        final List<StepLocation> locations = chosen.stream()
                .sorted(Comparator.<List<Long>>comparingInt(location -> streamOrder.indexOf(location.getFirst()))
                        .thenComparing(location -> location.get(1))
                        .thenComparing(location -> location.get(2)))
                .map(location -> new StepLocation(location.get(0), location.get(1), location.get(2)))
                .toList();
        return new Plan(locations, shapes.size(), firsts.size(), streamsTaken.size(), sampleSaid(states));
    }

    // Each shape's locations, by the shape (its state and signature), in the order kept: its locations (a record in
    // each of a few streams) and its examples'; with a scope, the scope's shapes only, by their examples of the
    // scope's records (a location doesn't say its record's source type). A shape with none is left out.
    private static Map<String, List<List<Long>>> shapeLocations(final List<Map<String, Object>> states,
                                                                final SourceTypeScope scope) {
        final Map<String, List<List<Long>>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < states.size(); i++) {
            final String feed = i + "\n" + states.get(i).get("feed");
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
                    shapes.put(feed + "\n" + signature, List.copyOf(found));
                }
            });
        }
        return shapes;
    }

    private static void add(final Set<List<Long>> found, final Object location) {
        if (location instanceof final Map<?, ?> map
            && map.get("stream") instanceof final Number stream
            && map.get("record") instanceof final Number record) {
            final long part = map.get("part") instanceof final Number number
                    ? number.longValue()
                    : 0L;
            found.add(List.of(stream.longValue(), part, record.longValue()));
        }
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


    /// The records chosen from a survey to step.
    ///
    /// @param locations     The records, stream by stream, then by part and record.
    /// @param shapes        How many shapes have a location.
    /// @param shapesStepped How many of them have a record chosen (fewer only past the most records).
    /// @param streams       How many streams the records are in.
    /// @param sample        The build's sample in words, e.g. `the 24 hours to 2026-12-03T00:00:00Z, 1,000 streams`.
    record Plan(List<StepLocation> locations, int shapes, int shapesStepped, int streams, String sample) {

        /// @return The most of each stream's first records stepped after its locations: the rest of
        /// [#MOST_RECORDS], an even share a stream; 0 for none left.
        int share() {
            final int left = MOST_RECORDS - locations.size();
            return left <= 0 || streams == 0
                    ? 0
                    : -Math.floorDiv(-left, streams);
        }

        /// @return The line saying which records were stepped, ending with a blank line.
        String said() {
            final String each = shapesStepped == shapes
                    ? "each of the " + String.format(Locale.ROOT, "%,d", shapes)
                    : "each of " + String.format(Locale.ROOT, "%,d of the %,d", shapesStepped, shapes);
            return String.format(Locale.ROOT, "Stepped records chosen from the build's survey: %,d records, one or "
                                              + "two of %s record shapes (sets of fields) the survey found in the "
                                              + "build's sample (%s), from %,d of its streams%s.\n\n",
                    locations.size(), each, sample, streams, shapesStepped == shapes
                            ? share() > 0
                            ? ", then those streams' first records, up to " + MOST_RECORDS + " in all"
                            : ""
                            : "; the other shapes are past the most records stepped (" + MOST_RECORDS + ")");
        }
    }
}
