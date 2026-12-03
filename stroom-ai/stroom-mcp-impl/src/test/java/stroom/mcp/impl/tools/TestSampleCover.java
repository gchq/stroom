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

        final SampleCover.Cover cover = SampleCover.of(List.of(state), 20);

        assertThat(cover.streams()).containsExactly(7L, 9L);
        assertThat(cover.held()).isEqualTo(5);
        assertThat(cover.shapes()).isEqualTo(5);
        assertThat(cover.said()).containsEntry("said", "2 stream(s) of the survey's sample, the fewest holding "
                                                       + "every one of the 5 kinds of event it found");
    }

    @Test
    void anExampleRecordsStreamHoldsItsShapeToo() {
        final Map<String, Object> state = state("F", Map.of(
                "a", shape(List.of(1L), List.of()),
                "b", shape(List.of(), List.of(1L))));

        assertThat(SampleCover.of(List.of(state), 20).streams()).containsExactly(1L);
    }

    @Test
    void noMoreThanTheMostArePickedAndTheShapesLeftAreSaid() {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (long i = 1; i <= 5; i++) {
            shapes.put("s" + i, shape(List.of(i), List.of()));
        }

        final SampleCover.Cover cover = SampleCover.of(List.of(state("F", shapes)), 3);

        // Of streams holding as many, the lowest first.
        assertThat(cover.streams()).containsExactly(1L, 2L, 3L);
        assertThat(cover.held()).isEqualTo(3);
        assertThat((String) cover.said().get("said")).contains("3 of the 5 kinds of event it found (the rest past "
                                                               + "the most read)");
    }

    @Test
    void aSurveyKeptBeforeShapesKeptLocationsIsCoveredByTheStreamsTheyWereSeenIn() {
        final Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("count", 3);
        legacy.put("streams", List.of(4, 8));
        final Map<String, Object> other = new LinkedHashMap<>();
        other.put("count", 1);
        other.put("streams", List.of(8));

        assertThat(SampleCover.of(List.of(state("F", Map.of("a", legacy, "b", other))), 20).streams())
                .containsExactly(8L);
    }

    @Test
    void theShapesOfEveryFeedOfTheBuildAreHeld() {
        final SampleCover.Cover cover = SampleCover.of(List.of(
                state("F", Map.of("a", shape(List.of(1L), List.of()))),
                state("G", Map.of("a", shape(List.of(2L), List.of())))), 20);

        assertThat(cover.streams()).containsExactlyInAnyOrder(1L, 2L);
        assertThat(cover.shapes()).isEqualTo(2);
    }

    @Test
    void aSurveyOfNoShapesHoldsNothing() {
        assertThat(SampleCover.of(List.of(state("F", Map.of())), 20).streams()).isEmpty();
        assertThat(SampleCover.of(List.of(), 20).streams()).isEmpty();
    }

    private static Map<String, Object> state(final String feed, final Map<String, Object> shapes) {
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("feed", feed);
        state.put("shapes", shapes);
        return state;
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
