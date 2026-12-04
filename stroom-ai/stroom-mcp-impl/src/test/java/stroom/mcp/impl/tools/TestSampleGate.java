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

import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

/// The processing gate of a build's survey sample (decided by the user, 2026-12-04): its streams read as sampled,
/// or the sample stopped early by the user. Repro 2026-12-04 (TestRepro1204SurveyGate): the go-ahead was dropped by
/// reading on and by deleting a surveyed stream, and read-in-part streams were never read whole.
class TestSampleGate {

    private static final SurveySamples.Kept SAMPLE = SurveySamples.Kept.of(Map.of(
            SurveySamples.KIND, SurveySamples.STREAMS,
            SurveySamples.SAID, "5 streams spread over the feed's life",
            SurveySamples.IDS, List.of(1, 2, 3, 4, 5)));

    @Test
    void everyStreamReadAsSampledOpensItThoughReadOnlyInPart() {
        // Streams 2 and 3 read only in part (big, multi-part): read to the sample's depth, not whole.
        final Map<String, Object> state = state(List.of(1L, 2L, 3L, 4L, 5L));
        state.put(SurveyDoc.STREAMS_IN_PART, List.of(2L, 3L));

        final SampleGate.Progress progress = SampleGate.progress(SAMPLE, List.of(state), live(1, 5));

        assertThat(progress.open()).isTrue();
        assertThat(progress.readSaid()).isEqualTo("5 of the 5 stream(s) of the build's sample (5 streams spread "
                                                  + "over the feed's life) read as sampled");
    }

    @Test
    void streamsLeftKeepItShutAndAreNamed() {
        final SampleGate.Progress progress = SampleGate.progress(SAMPLE, List.of(state(List.of(1L, 2L))),
                live(1, 5));

        assertThat(progress.open()).isFalse();
        assertThat(progress.left()).containsExactly(3L, 4L, 5L);
        assertThat(progress.readSaid()).contains("2 of the 5", "3 left: [3, 4, 5]");
    }

    @Test
    void aStreamWithAPartSkippedNeverCountsAsRead() {
        final Map<String, Object> state = state(List.of(1L, 2L, 3L, 4L, 5L));
        state.put(SurveyDoc.SHORT_OF_SAMPLE, List.of(4L));

        final SampleGate.Progress progress = SampleGate.progress(SAMPLE, List.of(state), live(1, 5));

        assertThat(progress.open()).isFalse();
        assertThat(progress.shortOf()).containsExactly(4L);
        assertThat(progress.readSaid()).contains("stream(s) [4] read short of the sample");

        // Read again in full by a later call: it counts.
        final Map<String, Object> again = state(List.of(4L));

        assertThat(SampleGate.progress(SAMPLE, List.of(state, again), live(1, 5)).open()).isTrue();
    }

    @Test
    void stoppingEarlyOpensItAndNothingReadAfterUndoesIt() {
        final SurveySamples.Kept stopped = SurveySamples.Kept.of(SAMPLE.stoppedEarly("2026-12-04T00:00:00.000Z", 2,
                5));
        final Map<String, Object> state = state(List.of(1L, 2L));
        // Read on since, a new kind found: the survey doc's own go-ahead is dropped, the sample's stands.
        final Map<String, Object> readOn = state(List.of(3L));
        readOn.put("new_shapes", 1);

        final SampleGate.Progress progress = SampleGate.progress(stopped, List.of(state, readOn), live(1, 5));

        assertThat(progress.open()).isTrue();
        assertThat(progress.readSaid()).endsWith("the user stopped the sample early");
    }

    @Test
    void aSurveyedStreamDeletedSinceLeavesTheSampleAndDoesNotShutIt() {
        // Stream 1 deleted (retention): no longer among the sample's streams now.
        final SampleGate.Progress progress = SampleGate.progress(SAMPLE, List.of(state(List.of(1L, 2L, 3L, 4L,
                5L))), live(2, 5));

        assertThat(progress.open()).isTrue();
        assertThat(progress.total()).isEqualTo(4);
    }

    @Test
    void anUnreadableStreamIsSaidButDoesNotShutItAndOneStillBeingWrittenDoes() {
        final Map<String, Object> state = state(List.of(1L, 2L, 3L, 4L));
        state.put(SurveyDoc.UNREADABLE, List.of(4L));
        final List<Meta> live = new ArrayList<>(live(1, 4));
        live.add(Meta.builder().id(5L).feedName("F").status(Status.LOCKED).createMs(5L).build());

        final SampleGate.Progress progress = SampleGate.progress(SAMPLE, List.of(state), live);

        assertThat(progress.open()).isFalse();
        assertThat(progress.unreadable()).containsExactly(4L);
        assertThat(progress.beingWritten()).containsExactly(5L);
        assertThat(progress.readSaid()).contains("stream(s) [5] still being written",
                "stream(s) [4] unreadable");
    }

    // Decided by the user (2026-12-04): a stream a call's time cut short stays to read until a later call reads it to
    // the survey's depth.
    @Test
    void aStreamCutShortByACallsTimeKeepsItShutUntilReadAgain() {
        final Map<String, Object> state = state(List.of(1L, 2L, 3L, 4L, 5L));
        state.put(SurveyDoc.CUT_SHORT, Map.of("5", CutShort.depth(1, 100, 0)));

        final SampleGate.Progress progress = SampleGate.progress(SAMPLE, List.of(state), live(1, 5));

        assertThat(progress.open()).isFalse();
        assertThat(progress.left()).containsExactly(5L);
        assertThat(progress.cutShort()).containsExactly(5L);
        assertThat(progress.readSaid()).contains("stream(s) [5] cut short by a call's time: the next call reads "
                                                 + "them again");

        // Read to the depth by a later call: it counts.
        assertThat(SampleGate.progress(SAMPLE, List.of(state, state(List.of(5L))), live(1, 5)).open()).isTrue();
    }

    // Decided by the user (2026-12-04): after calls in a row read no further of it, a cut stream is read as far as a
    // call can: said with how far, and not holding the gate shut.
    @Test
    void aStreamReadAsFarAsACallCanIsSaidButDoesNotShutIt() {
        final Map<String, Object> state = state(List.of(1L, 2L, 3L, 4L, 5L));
        state.put(SurveyDoc.AS_FAR_AS_A_CALL_CAN, Map.of("5", CutShort.depth(2, 1_500, 3)));

        final SampleGate.Progress progress = SampleGate.progress(SAMPLE, List.of(state), live(1, 5));

        assertThat(progress.open()).isTrue();
        assertThat(progress.read()).containsExactly(1L, 2L, 3L, 4L);
        assertThat(progress.asFarAsCan()).containsOnlyKeys(5L);
        assertThat(progress.readSaid()).contains("stream(s) 5 (2 part(s), 1,500 record(s), 3 window(s)) read as far "
                                                 + "as a call can");
    }

    // Decided by the user (2026-12-04): find= reads for one source type, outside the sample or in it, and changes
    // neither the sample nor its gate.
    @Test
    void aStreamFindReadForOneSourceTypeIsNotReadAsSampledForTheGroup() {
        final Map<String, Object> state = state(List.of(1L, 2L, 3L, 4L, 5L));
        state.put(SurveyDoc.SCOPE_READ, Map.of("5", List.of("Security")));

        assertThat(SampleGate.progress(SAMPLE, List.of(state), live(1, 5)).left()).containsExactly(5L);

        // The group is that source type alone: read for it.
        state.put("source_types", Map.of("scope", Map.of("source_types", List.of("Security"))));
        assertThat(SampleGate.progress(SAMPLE, List.of(state), live(1, 5)).open()).isTrue();
        // The group's survey read it for the whole group since.
        state.put("source_types", Map.of("scope", Map.of("source_types", List.of("Database", "Security"))));
        assertThat(SampleGate.progress(SAMPLE, List.of(state), live(1, 5)).open()).isFalse();
        final Map<String, Object> again = state(List.of(5L));
        again.put(SurveyDoc.SCOPE_READ, Map.of("5", List.of("Database", "Security")));
        assertThat(SampleGate.progress(SAMPLE, List.of(state, again), live(1, 5)).open()).isTrue();
    }

    @Test
    void nothingSurveyedLeavesEveryStream() {
        final List<Map<String, Object>> none = new ArrayList<>();
        none.add(null);

        final SampleGate.Progress progress = SampleGate.progress(SAMPLE, none, live(1, 12));

        assertThat(progress.left()).hasSize(12);
        assertThat(progress.readSaid()).contains("12 left: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10] and 2 more");
        assertThat(SampleGate.Verdict.UNKNOWN.open()).isNull();
        assertThat(SampleGate.Verdict.UNKNOWN.read()).isEqualTo(Set.of());
    }

    private static Map<String, Object> state(final List<Long> read) {
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("streams_read", new ArrayList<>(read));
        return state;
    }

    private static List<Meta> live(final long first, final long last) {
        return LongStream.rangeClosed(first, last)
                .mapToObj(id -> Meta.builder().id(id).feedName("F").status(Status.UNLOCKED).createMs(id).build())
                .toList();
    }
}
