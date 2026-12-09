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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The fewest of a survey's streams holding every kind of event it found.
class TestSampleCover {

    @Test
    void theFewestStreamsHoldingEveryShapeArePickedTheBusiestFirst() {
        // Stream 7 holds a, b and c; d is only in 3 and 9; e only in 9.
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(1L, 7L), List.of()),
                "b", shape(List.of(7L, 2L), List.of()),
                "c", shape(List.of(7L), List.of()),
                "d", shape(List.of(3L, 9L), List.of()),
                "e", shape(List.of(9L), List.of())));

        final SampleCover.Read cover = SampleCover.within(List.of(state), null, null);

        assertThat(cover.streams()).containsExactly(7L, 9L);
        assertThat(cover.held()).isEqualTo(5);
        assertThat(cover.shapes()).isEqualTo(5);
        assertThat(cover.said()).containsEntry("said", "2 stream(s) read for every one of the 5 kinds of event the "
                                                       + "survey found");
    }

    @Test
    void anExampleRecordsStreamHoldsItsShapeToo() {
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(1L), List.of()),
                "b", shape(List.of(), List.of(1L))));

        assertThat(SampleCover.within(List.of(state), null, null).streams()).containsExactly(1L);
    }

    @Test
    void theSharedCoverTakesMoreThanTwentySmallStreamsWhileTheyFit() {
        // Decided by the user (2026-12-04): the plan's and the documentation's cover was at most 20 streams, whatever
        // their size; 30 small streams fit the budget.
        final Map<String, Set<Long>> shapes = new LinkedHashMap<>();
        for (long i = 1; i <= 30; i++) {
            shapes.put("s" + i, Set.of(i));
        }

        assertThat(SampleCover.coverWithin(shapes, costs(Map.of(), 1, 100))).hasSize(30);
        assertThat(SampleCover.coverWithin(shapes, null)).hasSize(30);
    }

    @Test
    void theSharedCoverStopsAtTheBudget() {
        final Map<String, Set<Long>> shapes = new LinkedHashMap<>();
        for (long i = 1; i <= 30; i++) {
            shapes.put("s" + i, Set.of(i));
        }

        // Five streams of 10 fit 55; of streams holding as many, the lowest first.
        assertThat(SampleCover.coverWithin(shapes, costs(Map.of(), 10, 55))).containsExactly(1L, 2L, 3L, 4L, 5L);
        // The first stream is read whatever its cost.
        assertThat(SampleCover.coverWithin(shapes, costs(Map.of(), 100, 1))).containsExactly(1L);
    }

    @Test
    void theSharedCoverOfNoShapesOrShapesWithNoStreamsIsEmpty() {
        assertThat(SampleCover.coverWithin(Map.of(), costs(Map.of(), 1, 10))).isEmpty();
        assertThat(SampleCover.coverWithin(Map.of("a", Set.of()), null)).isEmpty();
    }

    @Test
    void aSurveyKeptBeforeShapesKeptLocationsIsCoveredByTheStreamsTheyWereSeenIn() {
        final Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("count", 3);
        legacy.put("streams", List.of(4, 8));
        final Map<String, Object> other = new LinkedHashMap<>();
        other.put("count", 1);
        other.put("streams", List.of(8));

        assertThat(SampleCover.within(List.of(state("F", Map.of("a", legacy, "b", other))), null, null).streams())
                .containsExactly(8L);
    }

    @Test
    void theShapesOfEveryFeedOfTheBuildAreHeld() {
        final SampleCover.Read cover = SampleCover.within(List.of(
                state("F", Map.of("a", shape(List.of(1L), List.of()))),
                state("G", Map.of("a", shape(List.of(2L), List.of())))), null, null);

        assertThat(cover.streams()).containsExactlyInAnyOrder(1L, 2L);
        assertThat(cover.shapes()).isEqualTo(2);
    }

    @Test
    void aSurveyOfNoShapesHoldsNothing() {
        assertThat(SampleCover.within(List.of(state("F", Map.of())), null, null).streams()).isEmpty();
        assertThat(SampleCover.within(List.of(), null, null).streams()).isEmpty();
    }

    @Test
    void theCoverStopsAtTheBudgetAndTheShapesPastItAreReadFromTheirExamples() {
        // Stream 7 holds a, b and c; d only 3 and 9; e only 9. Each stream costs 10; the budget holds one stream.
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(1L, 7L), List.of()),
                "b", shape(List.of(7L, 2L), List.of()),
                "c", shape(List.of(7L), List.of()),
                "d", shape(List.of(3L, 9L), List.of()),
                "e", shape(List.of(9L), List.of())));

        final SampleCover.Read read = SampleCover.within(List.of(state), null, costs(Map.of(), 10, 10));

        assertThat(read.streams()).containsExactly(7L);
        assertThat(read.held()).isEqualTo(3);
        assertThat(read.fromExamples()).isEqualTo(2);
        // d's locations (3 and 9) and e's (9): a few records each, read where the survey found them.
        assertThat(read.examples()).containsOnlyKeys(3L, 9L);
        assertThat(read.examples().get(9L)).containsEntry(0, Set.of(1L));
        assertThat((String) read.said().get("said")).isEqualTo("1 stream(s) read for 3 of the 5 kinds of event the "
                                                               + "survey found; 2 rarer kind(s) read from their "
                                                               + "survey examples only (the catalogue's reading "
                                                               + "budget, 0 MB, holds no more streams)");
    }

    @Test
    void aCoverReadAgainUnderAnotherBudgetSaysThatBudgetAndReadsTheSame() {
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(7L), List.of()),
                "b", shape(List.of(3L, 9L), List.of())));
        final SampleCover.Read kept = SampleCover.over(List.of(state), List.of(7L), null, false, List.of(),
                location -> true);

        final SampleCover.Read picked = kept.withBudget(2_000_000L, true);

        assertThat(picked.examples()).isEqualTo(kept.examples());
        assertThat((String) picked.said().get("said")).endsWith("(the catalogue's reading budget, 2 MB, holds no "
                                                                + "more streams)");
        assertThat((String) kept.said().get("said")).doesNotContain("budget");
    }

    @Test
    void examplesTheBudgetLeftOutAreSaidWithTheCover() {
        // Stream 7 holds a; b only 3 and 9. Each stream costs 10; the budget holds two.
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(7L), List.of()),
                "b", shape(List.of(3L, 9L), List.of())));
        final SampleCover.Read read = SampleCover.over(List.of(state), List.of(7L), 2_000_000L, false, List.of(),
                location -> true);

        // One of b's two examples left out: b keeps the other, so isn't named.
        final SampleCover.Read cut = read.withExamplesCut(List.of(List.of(3L, 0L, 1L)));

        assertThat(read.said()).doesNotContainKey("examples_cut");
        assertThat(cut.said()).containsEntry("examples_cut", 1);
        assertThat((String) cut.said().get("said")).isEqualTo("1 stream(s) read for 1 of the 2 kinds of event the "
                                                              + "survey found; 1 rarer kind(s) read from their "
                                                              + "survey examples only; 1 of their example records "
                                                              + "not read (the catalogue's reading budget, 2 MB, "
                                                              + "holds no more examples)");
        assertThat(cut.said()).doesNotContainKey("kinds_without_examples");
    }

    @Test
    void examplesAreReadBreadthFirstTheRarestKindFirstInEachRound() {
        // Decided by the user 2026-12-07: one example of every kind before a second of any, the rarest first, so
        // the budget can't leave a rare kind with none while common kinds keep extras.
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("common", counted(500, List.of(1L, 2L, 3L)));
        shapes.put("middling", counted(20, List.of(4L, 5L)));
        shapes.put("rare-b", counted(1, List.of(9L)));
        shapes.put("rare-a", counted(1, List.of(8L)));
        shapes.put("held", counted(1, List.of(7L)));
        final SampleCover.Read read = SampleCover.over(List.of(state("F", shapes)), List.of(7L), 2_000_000L, false,
                List.of(), location -> true);

        assertThat(read.examplesInOrder()).containsExactly(
                // Round 1: the two rare kinds (by their keys), then middling, then common.
                List.of(8L, 0L, 1L), List.of(9L, 0L, 1L), List.of(4L, 0L, 1L), List.of(1L, 0L, 1L),
                // Round 2: a second of each kind that has one.
                List.of(5L, 0L, 1L), List.of(2L, 0L, 1L),
                // Round 3.
                List.of(3L, 0L, 1L));
    }

    @Test
    void kindsLeftWithNoExampleReadAreNamedTheRarestFirstAndTheRestCounted() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("common", counted(500, List.of(1L, 2L)));
        for (int i = 1; i <= 7; i++) {
            shapes.put("kv:action=rare" + i, counted(i, List.of(10L + i)));
        }
        shapes.put("kv:" + "x".repeat(70), counted(100, List.of(30L)));
        final SampleCover.Read read = SampleCover.over(List.of(state("F", shapes)), List.of(), 2_000_000L, false,
                List.of(), location -> true);
        final List<List<Long>> cut = new ArrayList<>(read.examplesInOrder());
        // common keeps its first example; the others are all left out.
        cut.remove(List.of(1L, 0L, 1L));

        final Map<String, Object> said = read.withExamplesCut(cut).said();

        assertThat(said).containsEntry("examples_cut", 9)
                .containsEntry("kinds_without_examples", List.of("kv:action=rare1", "kv:action=rare2",
                        "kv:action=rare3", "kv:action=rare4", "kv:action=rare5"));
        assertThat((String) said.get("said")).isEqualTo("0 stream(s) read for 0 of the 9 kinds of event the survey "
                                                        + "found; 9 rarer kind(s) read from their survey examples "
                                                        + "only; 9 of their example records not read, leaving 8 "
                                                        + "kind(s) with no example read: kv:action=rare1, "
                                                        + "kv:action=rare2, kv:action=rare3, kv:action=rare4, "
                                                        + "kv:action=rare5 and 3 more (the catalogue's reading "
                                                        + "budget, 2 MB, holds no more examples)");
    }

    @Test
    void aLongSignatureIsNamedCutShort() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("kv:" + "x".repeat(70), counted(1, List.of(30L)));
        final SampleCover.Read read = SampleCover.over(List.of(state("F", shapes)), List.of(), 2_000_000L, false,
                List.of(), location -> true);

        final Map<String, Object> said = read.withExamplesCut(read.examplesInOrder()).said();

        assertThat(said).containsEntry("kinds_without_examples", List.of("kv:" + "x".repeat(57) + "..."));
    }

    @Test
    void aCheaperStreamIsPickedWhereTheBusiestNoLongerFits() {
        // Stream 9 (before 12, of those holding b) costs more than is left after stream 1; stream 12 fits.
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(1L, 9L), List.of()),
                "b", shape(List.of(9L, 12L), List.of()),
                "c", shape(List.of(1L), List.of())));

        final SampleCover.Read read = SampleCover.within(List.of(state), null, costs(Map.of(9L, 50L), 10, 25));

        assertThat(read.streams()).containsExactly(1L, 12L);
        assertThat(read.held()).isEqualTo(3);
        assertThat(read.examples()).isEmpty();
    }

    @Test
    void theFirstStreamIsReadWhateverItCosts() {
        final Map<String, Object> state = state("F", Map.of("a", shape(List.of(4L), List.of())));

        final SampleCover.Read read = SampleCover.within(List.of(state), null, costs(Map.of(), 100, 1));

        assertThat(read.streams()).containsExactly(4L);
        assertThat(read.fromExamples()).isZero();
    }

    @Test
    void streamsGivenAreReadCoveringFirstThenAsGivenWithinTheBudget() {
        // Of the streams given, 5 holds a and b: read first; then 8 and 6 as given while they fit; 2 left out.
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(5L, 1L), List.of()),
                "b", shape(List.of(5L), List.of()),
                "c", shape(List.of(2L), List.of(1L))));

        final SampleCover.Read read = SampleCover.within(List.of(state), List.of(8L, 6L, 5L, 2L),
                costs(Map.of(), 10, 35));

        assertThat(read.streams()).containsExactly(5L, 2L, 8L);
        assertThat(read.leftOut()).containsExactly(6L);
        assertThat(read.leftOutSaid()).isEqualTo("1 of the stream_ids given not read whole, past the catalogue's "
                                                 + "reading budget (0 MB): [6]");
    }

    @Test
    void aShapeHeldOnlyByStreamsLeftOutIsReadFromItsExamples() {
        // c is in stream 2 (given, past the budget) and has an example in stream 7 (not given): read from both
        // (decided by the user 2026-12-04: examples of streams given or not).
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(1L), List.of()),
                "c", shape(List.of(2L), List.of(7L))));

        final SampleCover.Read read = SampleCover.within(List.of(state), List.of(1L, 2L),
                costs(Map.of(), 10, 10));

        assertThat(read.streams()).containsExactly(1L);
        assertThat(read.leftOut()).containsExactly(2L);
        assertThat(read.examples()).containsOnlyKeys(2L, 7L);
        assertThat(read.leftOutSaid()).endsWith("; the kinds of event only they hold are read from their survey "
                                                + "examples");
    }

    @Test
    void aShapeInNoStreamGivenIsReadFromItsExamplesAndSaid() {
        // Review #12 / 2026-12-04: the plan passes its stream ids; a rarer kind the survey found elsewhere was never
        // read.
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(1L), List.of()),
                "b", shape(List.of(4L), List.of()),
                "c", shape(List.of(), List.of(5L))));

        final SampleCover.Read read = SampleCover.within(List.of(state), List.of(1L), null);

        assertThat(read.streams()).containsExactly(1L);
        assertThat(read.fromExamples()).isEqualTo(2);
        assertThat(read.examples()).containsOnlyKeys(4L, 5L);
        assertThat((String) read.said().get("said")).isEqualTo("1 stream(s) read for 1 of the 3 kinds of event the "
                                                              + "survey found; 2 rarer kind(s) read from their survey "
                                                              + "examples only");
    }

    @Test
    void aStreamReadOnlyToItsShareHoldsNoShapeLocatedPastIt() {
        // Review #12: stream 1's record 1 (b's) wasn't read, so b is read from its location as an example.
        final Map<String, Object> a = shape(List.of(), List.of());
        a.put("locations", List.of(Map.of("stream", 1L, "part", 0, "record", 0)));
        final Map<String, Object> state = state("F", Map.of("a", a, "b", shape(List.of(1L), List.of())));
        final SampleCover.Read picked = SampleCover.within(List.of(state), null, null);

        final SampleCover.Read read = SampleCover.after(List.of(state), picked,
                location -> location.get(2) < 1);

        assertThat(picked.held()).isEqualTo(2);
        assertThat(read.streams()).containsExactly(1L);
        assertThat(read.held()).isEqualTo(1);
        assertThat(read.fromExamples()).isEqualTo(1);
        assertThat(read.examples()).isEqualTo(Map.of(1L, Map.of(0, Set.of(1L))));
    }

    @Test
    void aHeldShapeCommonerInTheSurveyIsReadFromItsExamplesNotYetRead() {
        // Decided by the user (2026-12-09): a logger with a record or two where the catalogue read and dozens past
        // it; its survey examples are read too, up to three, rarest shape first, those read already left out.
        final Map<String, Object> rare = counted(40, List.of(1L));
        rare.put("examples", List.of(example(1L, 1), example(1L, 300), example(1L, 7_000), example(1L, 9_000),
                example(1L, 9_500)));
        final Map<String, Object> common = counted(900, List.of(1L));
        common.put("examples", List.of(example(1L, 8_000)));
        final Map<String, Object> state = state("F", Map.of("rare", rare, "common", common, "other", counted(5,
                List.of(1L))));
        final String rareKey = SampleCover.key(0, state, "rare");
        final String commonKey = SampleCover.key(0, state, "common");

        final SampleCover.Read read = SampleCover.commoner(List.of(state), Set.of(commonKey, rareKey),
                location -> location.get(2) < 5_000);

        assertThat(read.streams()).isEmpty();
        assertThat(read.exampleShapes()).extracting(SampleCover.ExampleShape::key)
                .containsExactlyInAnyOrder(rareKey, commonKey);
        assertThat(read.examples()).isEqualTo(Map.of(1L, Map.of(0, Set.of(7_000L, 9_000L, 9_500L, 8_000L))));
        assertThat(read.examplesInOrder()).containsExactly(List.of(1L, 0L, 7_000L), List.of(1L, 0L, 8_000L),
                List.of(1L, 0L, 9_000L), List.of(1L, 0L, 9_500L));
        assertThat(read.withCommoner(2).said()).isNull();
    }

    @Test
    void theKindsCommonerInTheSurveyReadFromTheirExamplesAreSaid() {
        final Map<String, Object> state = state("F", Map.of("a", shape(List.of(1L), List.of())));

        final SampleCover.Read read = SampleCover.within(List.of(state), null, null).withCommoner(1);

        assertThat(read.said()).containsEntry("shapes_commoner_in_survey", 1)
                .containsEntry("said", "1 stream(s) read for every one of the 1 kinds of event the survey found; 1 "
                                       + "kind(s) far commoner in the survey than in what was read also read from "
                                       + "their survey examples");
    }

    @Test
    void streamsGivenWithoutASurveyAreReadAsGivenWithinTheBudget() {
        final SampleCover.Read read = SampleCover.within(List.of(), List.of(3L, 4L, 5L), costs(Map.of(), 10, 20));

        assertThat(read.streams()).containsExactly(3L, 4L);
        assertThat(read.leftOut()).containsExactly(5L);
        assertThat(read.said()).isNull();
    }

    @Test
    void noBudgetReadsTheWholeCover() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (long i = 1; i <= 30; i++) {
            shapes.put("s" + i, shape(List.of(i), List.of()));
        }

        final SampleCover.Read read = SampleCover.within(List.of(state("F", shapes)), null, null);

        assertThat(read.streams()).hasSize(30);
        assertThat(read.said()).containsEntry("said", "30 stream(s) read for every one of the 30 kinds of event the "
                                                      + "survey found");
    }

    @Test
    void streamsKeptHoldingSomeShapesHaveTheOthersReadFromTheirExamples() {
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(5L), List.of()),
                "b", shape(List.of(), List.of(6L)),
                "c", new LinkedHashMap<>(Map.of("count", 1, "streams", List.of(9)))));

        final SampleCover.Read read = SampleCover.over(List.of(state), List.of(5L), null, false, List.of(),
                location -> true);

        assertThat(read.held()).isEqualTo(1);
        assertThat(read.fromExamples()).isEqualTo(1);
        // c was kept before shapes kept locations: no record of it can be read.
        assertThat(read.unread()).isEqualTo(1);
        assertThat(read.examples()).containsOnlyKeys(6L);
        assertThat((String) read.said().get("said")).contains("1 kind(s) not read");
    }

    // Each stream costing its own where given, else the same; the budget in characters.
    private static SampleCover.Costs costs(final Map<Long, Long> own, final long each, final long budget) {
        return new SampleCover.Costs() {
            @Override
            public long cost(final long streamId) {
                return own.getOrDefault(streamId, each);
            }

            @Override
            public long budget() {
                return budget;
            }
        };
    }

    private static Map<String, Object> state(final String feed, final Map<String, Object> shapes) {
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("feed", feed);
        state.put("shapes", shapes);
        return state;
    }

    // A shape of so many records, with a location in each of the streams.
    private static Map<String, Object> counted(final int count, final List<Long> located) {
        final Map<String, Object> shape = shape(located, List.of());
        shape.put("count", count);
        return shape;
    }

    private static Map<String, Object> example(final long stream, final long record) {
        return Map.of("text", "x" + record, "location", Map.of("stream", stream, "part", 0, "record", record));
    }

    // A shape with a location in each of the streams, and an example in each of the others.
    private static Map<String, Object> shape(final List<Long> located, final List<Long> examples) {
        final List<Object> locations = new ArrayList<>();
        located.forEach(stream -> locations.add(Map.of("stream", stream, "part", 0, "record", 1)));
        final List<Object> examplesKept = new ArrayList<>();
        examples.forEach(stream -> examplesKept.add(Map.of("text", "x", "location", Map.of("stream", stream,
                "part", 0, "record", 2))));
        final Map<String, Object> shape = new LinkedHashMap<>();
        shape.put("count", 1);
        shape.put("locations", locations);
        shape.put("examples", examplesKept);
        return shape;
    }
}
