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

import stroom.ai.impl.workspace.ToolTimeoutException;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestCatalogueReading {

    @Test
    void aLocationIsWithinTheReadOnlyWhereItsPartWasReadToIt() {
        // Review #12 (2026-12-04): stream 3 read only to its share, three records of it; stream 4 whole; stream 5's
        // part 2 not read at all.
        final Map<String, String> texts = new LinkedHashMap<>();
        texts.put("stream 3", "[{\"a\": 1}, {\"a\": 2}, {\"a\": 3}]");
        texts.put("stream 4", "{\"a\": 1}\n");
        texts.put("stream 5 part 0", "{\"a\": 1}\n{\"a\": 2}\n");
        final SampleStreamTexts.Texts read = new SampleStreamTexts.Texts(texts, List.of(),
                List.of(new SampleStreamTexts.Cut("stream 3", 3L, 0)));

        final Predicate<List<Long>> readAt = CatalogueReading.readAt(read);

        assertThat(readAt.test(List.of(3L, 0L, 2L))).isTrue();
        assertThat(readAt.test(List.of(3L, 0L, 3L))).isFalse();
        assertThat(readAt.test(List.of(3L, 0L, 0L))).isTrue();
        // Read whole: every record of it.
        assertThat(readAt.test(List.of(4L, 0L, 40L))).isTrue();
        assertThat(readAt.test(List.of(5L, 0L, 1L))).isTrue();
        assertThat(readAt.test(List.of(5L, 2L, 0L))).isFalse();
        // A stream not read.
        assertThat(readAt.test(List.of(6L, 0L, 0L))).isFalse();
    }

    @Test
    void recordsFurtherInThanAPartReadInPartAreKeptBesideItAndTheReadStillEndsWhereThePartWas() {
        // Found in review (2026-12-09): survey examples further in than a part read only to its share were dropped
        // for the part's own text, of a stream of one part and of several.
        final Map<String, String> head = new LinkedHashMap<>();
        head.put("stream 3", "{\"a\": 1}\n{\"a\": 2}\n");
        head.put("stream 5 part 2", "{\"b\": 1}\n");
        final SampleStreamTexts.Texts read = new SampleStreamTexts.Texts(head, List.of("read in part"), List.of(
                new SampleStreamTexts.Cut("stream 3", 3L, 0), new SampleStreamTexts.Cut("stream 5 part 2", 5L, 2)));
        final Map<String, String> found = new LinkedHashMap<>();
        found.put("stream 3", "{\"a\": 40}\n");
        found.put("stream 5 part 2", "{\"b\": 9}\n");
        found.put("stream 6", "{\"c\": 1}\n");
        final SampleStreamTexts.Texts examples = new SampleStreamTexts.Texts(found, List.of("an example note"));

        final SampleStreamTexts.Texts joined = CatalogueReading.joined(read, examples);
        // A second lot further in (the kinds far commoner in the survey) is kept beside both.
        final SampleStreamTexts.Texts again = CatalogueReading.joined(joined, new SampleStreamTexts.Texts(Map.of(
                "stream 3", "{\"a\": 70}\n"), List.of()));

        assertThat(again.texts()).containsExactly(
                Map.entry("stream 3", "{\"a\": 1}\n{\"a\": 2}\n"),
                Map.entry("stream 5 part 2", "{\"b\": 1}\n"),
                Map.entry("stream 3 further in", "{\"a\": 40}\n"),
                Map.entry("stream 5 part 2 further in", "{\"b\": 9}\n"),
                Map.entry("stream 6", "{\"c\": 1}\n"),
                Map.entry("stream 3 further in 2", "{\"a\": 70}\n"));
        assertThat(again.notes()).containsExactly("read in part", "an example note");
        assertThat(again.cut()).isEqualTo(read.cut());
        // Each is its part's still, as a scope read by part reads it, but not the part read from its start.
        assertThat(SampleStreamTexts.partOf("stream 5 part 2 further in")).hasValueSatisfying(part -> {
            assertThat(part.stream()).isEqualTo(5L);
            assertThat(part.part()).isEqualTo(2);
        });
        assertThat(SampleStreamTexts.partOf("stream 3 further in 2")).hasValueSatisfying(part ->
                assertThat(part.stream()).isEqualTo(3L));
        assertThat(SampleStreamTexts.isFurtherIn("stream 3 further in 2")).isTrue();
        assertThat(SampleStreamTexts.isFurtherIn("stream 3")).isFalse();
        assertThat(SampleStreamTexts.isFurtherIn("stream 5 part 2")).isFalse();
        final Predicate<List<Long>> readAt = CatalogueReading.readAt(again);
        assertThat(readAt.test(List.of(3L, 0L, 1L))).isTrue();
        assertThat(readAt.test(List.of(3L, 0L, 2L))).isFalse();
        assertThat(readAt.test(List.of(5L, 2L, 0L))).isTrue();
        assertThat(readAt.test(List.of(5L, 2L, 1L))).isFalse();
        assertThat(readAt.test(List.of(6L, 0L, 0L))).isTrue();
    }

    @Test
    void aPartReadInPartIsSplitOnceHoweverManyLocationsAreTestedAgainstIt() {
        // Seen in a timed reproduction (2026-12-07): each location past those the tests before had counted split the
        // whole part again, 2,690 splits of a 1 MB part in one call.
        final String part = IntStream.range(0, 50)
                .mapToObj(n -> "{\"n\": " + n + "}")
                .collect(Collectors.joining("\n", "", "\n"));
        final SampleStreamTexts.Texts read = new SampleStreamTexts.Texts(Map.of("stream 3", part), List.of(),
                List.of(new SampleStreamTexts.Cut("stream 3", 3L, 0)));
        final AtomicInteger splits = new AtomicInteger();
        final CatalogueReading.PartCounts counts = new CatalogueReading.PartCounts(text -> {
            splits.incrementAndGet();
            return (int) text.lines().count();
        });

        final Predicate<List<Long>> readAt = CatalogueReading.readAt(read, counts);
        for (long record = 0; record < 60; record++) {
            assertThat(readAt.test(List.of(3L, 0L, record))).isEqualTo(record < 50);
        }
        // The call's second test (the documented records') counts nothing again.
        assertThat(CatalogueReading.readAt(read, counts).test(List.of(3L, 0L, 49L))).isTrue();

        assertThat(splits).hasValue(1);
    }

    @Test
    void aCancelledCallStopsCountingThePartsRecords() {
        final SampleStreamTexts.Texts read = new SampleStreamTexts.Texts(Map.of("stream 3", "{\"a\": 1}\n"),
                List.of(), List.of(new SampleStreamTexts.Cut("stream 3", 3L, 0)));
        final Predicate<List<Long>> readAt = CatalogueReading.readAt(read);

        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> readAt.test(List.of(3L, 0L, 0L))).isInstanceOf(ToolTimeoutException.class);
        } finally {
            Thread.interrupted();
        }
    }
}
