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

import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SourceTypeFields;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.shared.Meta;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;

class TestSourceValueCounts {

    private final StreamReader reader = Mockito.mock(StreamReader.class);

    @Test
    void anOptionSaysTheValuesWithTheirSharesAndHowMuchWasRead() {
        final SourceTypeFields.Candidate candidate = candidate("event>appender_ref",
                counts("a", 760, "b", 410, "c", 170, "d", 150, "e", 3, "f", 2));

        assertThat(SourceValueCounts.option(candidate, new SourceValueCounts.Counted(List.of(candidate), 1_850, 5,
                5))).isEqualTo("event>appender_ref (6 values in 1,850 records of 5 streams: a 41%, b 22%, c 9%, "
                               + "d 8%, +2 more)");
        // One value of a few records in many: not rounded away.
        final SourceTypeFields.Candidate rare = candidate("source", counts("a", 9_990, "b", 10));
        assertThat(SourceValueCounts.option(rare, new SourceValueCounts.Counted(List.of(rare), 10_000, 1, 1)))
                .isEqualTo("source (2 values in 10,000 records of 1 stream: a 100%, b <1%)");
    }

    @Test
    void anOptionReadFromFewerStreamsThanPickedSaysSo() {
        final SourceTypeFields.Candidate candidate = candidate("source", counts("a", 30, "b", 10));

        assertThat(SourceValueCounts.option(candidate, new SourceValueCounts.Counted(List.of(candidate), 40, 1, 5)))
                .isEqualTo("source (2 values in 40 records read from 1 of 5 streams: a 75%, b 25%)");
    }

    @Test
    void valuesPastTheHeadsAreCountedAndTheCallsTimeStopsTheReading() {
        final List<Map<String, Object>> headRecords = records(40, "a", "b");
        final SourceTypeFields.Candidate candidate = candidate("source", counts("a", 20, "b", 20));
        final RecordSplitter.Chunk chunk = RecordSplitter.split(lines(40, "a", "b"), 100, true);
        Mockito.when(reader.readWindows(eq(1L), eq(0), anyLong(), anyInt(), anyInt())).thenReturn(List.of(
                new StreamReader.Window(lines(10, "c"), 41, 1_000), new StreamReader.Window(lines(10, "a"), 900,
                        9_000)));
        Mockito.when(reader.readWindows(eq(2L), eq(0), anyLong(), anyInt(), anyInt())).thenReturn(List.of(
                new StreamReader.Window(lines(10, "d"), 41, 1_000)));
        final List<SourceValueCounts.Head> heads = List.of(head(1, chunk), head(2, chunk));

        final SourceValueCounts.Counted all = SourceValueCounts.count(reader, List.of(candidate), headRecords, heads,
                2, () -> false);

        assertThat(all.records()).isEqualTo(70);
        assertThat(all.streams()).isEqualTo(2);
        assertThat(all.candidates().getFirst().values()).containsExactly("a", "b", "c", "d");
        assertThat(all.candidates().getFirst().counts()).containsEntry("a", 30).containsEntry("c", 10);

        // The call's time up after the first window: the rest not read, and the streams read said.
        final AtomicInteger asked = new AtomicInteger();
        final SourceValueCounts.Counted cut = SourceValueCounts.count(reader, List.of(candidate), headRecords,
                heads, 2, () -> asked.incrementAndGet() > 1);

        assertThat(cut.records()).isEqualTo(50);
        assertThat(cut.streams()).isZero();
        assertThat(SourceValueCounts.option(cut.candidates().getFirst(), cut)).contains("read from 0 of 2 streams");
    }

    private static SourceValueCounts.Head head(final long id, final RecordSplitter.Chunk chunk) {
        final Meta meta = Meta.builder().id(id).build();
        return new SourceValueCounts.Head(meta, new StreamReader.RawHead(lines(40, "a", "b"), true, 1), chunk);
    }

    private static SourceTypeFields.Candidate candidate(final String field, final Map<String, Integer> counts) {
        return new SourceTypeFields.Candidate(field, List.copyOf(counts.keySet()), counts,
                counts.values().stream().mapToInt(Integer::intValue).sum(), 0.9, true);
    }

    private static Map<String, Integer> counts(final Object... valuesAndCounts) {
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < valuesAndCounts.length; i += 2) {
            counts.put((String) valuesAndCounts[i], (Integer) valuesAndCounts[i + 1]);
        }
        return counts;
    }

    private static String lines(final int count, final String... sources) {
        return IntStream.range(0, count)
                .mapToObj(i -> "{\"source\": \"" + sources[i % sources.length] + "\", \"n\": " + i + "}\n")
                .collect(Collectors.joining());
    }

    private static List<Map<String, Object>> records(final int count, final String... sources) {
        return IntStream.range(0, count)
                .mapToObj(i -> Map.<String, Object>of("source", sources[i % sources.length], "n", i))
                .toList();
    }
}
