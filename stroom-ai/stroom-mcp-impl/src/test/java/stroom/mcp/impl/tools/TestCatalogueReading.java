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
