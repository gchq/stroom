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

/// What a survey call's streams cover: when they were made, their records, and which are quiet.
class TestStreamCoverage {

    @Test
    void theDaysHoursAndRecordsOfTheStreamsReadAreSaid() {
        final List<Map<String, Object>> perStream = List.of(
                stream(1, "2026-11-22T09:10:00.000Z", 6),
                stream(2, "2026-11-22T13:40:00.000Z", 4),
                // A part's error entry, with no records: not a stream of its own.
                Map.of("stream", 2L, "part", 1, "error", "unreadable"),
                stream(3, "2026-11-23T09:55:00.000Z", 5));

        final Map<String, Object> coverage = StreamCoverage.of(perStream).orElseThrow();

        assertThat(coverage).containsEntry("first", "2026-11-22T09:10:00.000Z")
                .containsEntry("last", "2026-11-23T09:55:00.000Z")
                .containsEntry("days", List.of("2026-11-22", "2026-11-23"))
                .containsEntry("hours_of_day_utc", List.of(9, 13))
                .containsEntry("records_per_stream", Map.of("fewest", 4L, "median", 5L, "most", 6L))
                .doesNotContainKeys("quiet_streams", "busier_window");
        assertThat((String) coverage.get("said")).isEqualTo("3 stream(s) read, made over 2 day(s), in 2 of the 24 "
                                                            + "hours of the day (UTC).");
    }

    @Test
    void aMostlyQuietReadSuggestsABusierWindow() {
        // Seen in eval case 142's feed: a spread over three days landed on night and weekend streams (a record a
        // part, no user activity) as often as the quiet hours came.
        final List<Map<String, Object>> perStream = new ArrayList<>();
        perStream.add(stream(1, "2026-11-22T02:00:00.000Z", 2));
        perStream.add(stream(2, "2026-11-22T04:00:00.000Z", 0));
        perStream.add(stream(3, "2026-11-23T08:20:00.000Z", 6));
        perStream.add(stream(4, "2026-11-23T17:45:00.000Z", 5));
        perStream.add(stream(5, "2026-11-23T23:00:00.000Z", 2));
        perStream.add(stream(6, "2026-11-24T03:00:00.000Z", 1));
        perStream.add(stream(7, "2026-11-24T10:00:00.000Z", 6));

        final Map<String, Object> coverage = StreamCoverage.of(perStream).orElseThrow();

        assertThat(coverage).containsEntry("quiet_streams", List.of(1L, 2L, 5L, 6L));
        assertThat((String) coverage.get("said")).contains("4 quiet", "most are", "busier window");
        // The day with the most busy streams, from the hour of its first to the end of the hour of its last.
        assertThat(coverage.get("busier_window")).isEqualTo(Map.of("time_from", "2026-11-23T08:00:00.000Z",
                "time_to", "2026-11-23T18:00:00.000Z", "why",
                "the hours of the day with the most busy streams read (2)"));
    }

    @Test
    void aSingleStreamIsNeverQuietUnlessItHoldsNothing() {
        assertThat(StreamCoverage.of(List.of(stream(1, "2026-11-22T09:10:00.000Z", 1))).orElseThrow())
                .doesNotContainKey("quiet_streams");
        assertThat(StreamCoverage.of(List.of(stream(1, "2026-11-22T09:10:00.000Z", 0))).orElseThrow())
                .containsEntry("quiet_streams", List.of(1L)).doesNotContainKey("busier_window");
    }

    @Test
    void streamsThatDontSayWhenTheyWereMadeCoverNothing() {
        final Map<String, Object> unknown = new LinkedHashMap<>(stream(1, "x", 3));
        unknown.put("created", null);

        assertThat(StreamCoverage.of(List.of(unknown))).isEmpty();
        assertThat(StreamCoverage.of(List.of(stream(1, "not a time", 3)))).isEmpty();
        assertThat(StreamCoverage.of(List.of())).isEmpty();
    }

    private static Map<String, Object> stream(final long id, final String created, final long records) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("stream", id);
        entry.put("created", created);
        entry.put("records", records);
        entry.put("head_only", false);
        return entry;
    }
}
