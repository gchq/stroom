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

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/// The scope's readings kept for the calls after (decided by the user 2026-12-03): by all they are derived from,
/// bounded by their texts' characters, the least recently used dropped first, and dropped a while after last use.
class TestCatalogueReadings {

    private final AtomicLong now = new AtomicLong(1_000L);
    private final AtomicInteger derived = new AtomicInteger();

    @Test
    void aReadingIsDerivedOnceForTheSameKey() {
        final CatalogueReadings readings = new CatalogueReadings(now::get, 100);

        final String first = readings.reading(List.of("acme", "text a"), 10, this::derive);
        final String again = readings.reading(List.of("acme", "text a"), 10, this::derive);
        final String other = readings.reading(List.of("acme", "text b"), 10, this::derive);

        assertThat(again).isSameAs(first);
        assertThat(other).isNotEqualTo(first);
        assertThat(derived).hasValue(2);
        assertThat(readings.size()).isEqualTo(2);
    }

    @Test
    void theLeastRecentlyUsedIsDroppedPastTheBound() {
        final CatalogueReadings readings = new CatalogueReadings(now::get, 100);
        readings.reading(List.of("a"), 40, this::derive);
        readings.reading(List.of("b"), 40, this::derive);
        // a used again: b is now the least recently used.
        readings.reading(List.of("a"), 40, this::derive);

        readings.reading(List.of("c"), 40, this::derive);

        assertThat(readings.size()).isEqualTo(2);
        assertThat(derived).hasValue(3);
        readings.reading(List.of("a"), 40, this::derive);
        assertThat(derived).as("a kept").hasValue(3);
        readings.reading(List.of("b"), 40, this::derive);
        assertThat(derived).as("b dropped, derived again").hasValue(4);
    }

    @Test
    void aReadingPastTheBoundIsNeverKeptAndOneUnusedAWhileIsDropped() {
        final CatalogueReadings readings = new CatalogueReadings(now::get, 100);

        readings.reading(List.of("huge"), 101, this::derive);
        assertThat(readings.size()).isZero();

        readings.reading(List.of("a"), 10, this::derive);
        now.addAndGet(CatalogueReadings.KEPT_MS + 1);
        readings.reading(List.of("a"), 10, this::derive);
        assertThat(derived).hasValue(3);
    }

    @Test
    void aReadingWhoseSizeIsKnownOnlyOnceDerivedIsKeptByItAndOneMarkedTooBigIsNot() {
        final CatalogueReadings readings = new CatalogueReadings(now::get, 100);

        readings.reading(List.of("a"), this::derive, derived -> 10L);
        readings.reading(List.of("a"), this::derive, derived -> 10L);
        readings.reading(List.of("cut short"), this::derive, derived -> Long.MAX_VALUE);

        assertThat(derived).hasValue(2);
        assertThat(readings.size()).isEqualTo(1);
    }

    private String derive() {
        return "reading " + derived.incrementAndGet();
    }
}
