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

package stroom.ai.impl.tools.workspace;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class TestChartTimeRange {

    private static final ZoneId SYDNEY = ZoneId.of("Australia/Sydney");

    @Test
    void utcIsSaidAsUtc() {
        // Chat 197 (2026-11-29): "(times in UTC)" in place of the range the chart is of.
        assertThat(ChartTimeRange.text(at("2026-10-23T00:00:00Z"), at("2026-10-31T00:00:00Z"), ZoneOffset.UTC))
                .isEqualTo("2026-10-23 00:00 – 2026-10-31 00:00 (UTC)");
        assertThat(ChartTimeRange.text(at("2026-10-23T00:00:00Z"), at("2026-10-24T00:00:00Z"), ZoneId.of("UTC")))
                .endsWith("(UTC)");
        assertThat(ChartTimeRange.text(at("2026-10-23T00:00:00Z"), at("2026-10-24T00:00:00Z"),
                ZoneId.of("Etc/UTC"))).endsWith("(UTC)");
    }

    @Test
    void anotherZoneIsSaidAsItsOffsetItsTimesInIt() {
        assertThat(ChartTimeRange.text(at("2026-11-01T13:00:00Z"), at("2026-11-08T13:00:00Z"), SYDNEY))
                .isEqualTo("2026-11-02 00:00 – 2026-11-09 00:00 (GMT +11:00)");
        assertThat(ChartTimeRange.text(at("2026-11-02T14:00:00Z"), at("2026-11-02T22:30:00Z"),
                ZoneId.of("America/New_York"))).isEqualTo("2026-11-02 09:00 – 2026-11-02 17:30 (GMT -05:00)");
        // A zone of no offset that isn't UTC itself (London in winter) says its offset.
        assertThat(ChartTimeRange.text(at("2026-11-02T09:00:00Z"), at("2026-11-02T10:00:00Z"),
                ZoneId.of("Europe/London"))).endsWith("(GMT +00:00)");
    }

    @Test
    void aRangeOverAChangeOfOffsetSaysEach() {
        // Sydney's daylight saving began on 2026-10-04 at 02:00 (+10:00 to +11:00).
        assertThat(ChartTimeRange.text(at("2026-10-01T14:00:00Z"), at("2026-10-07T13:00:00Z"), SYDNEY))
                .isEqualTo("2026-10-02 00:00 – 2026-10-08 00:00 (GMT +10:00 / +11:00)");
    }

    @Test
    void aRangeWithinADayStillSaysItsDates() {
        assertThat(ChartTimeRange.text(at("2026-11-23T09:00:00Z"), at("2026-11-23T09:40:00Z"), ZoneOffset.UTC))
                .isEqualTo("2026-11-23 09:00 – 2026-11-23 09:40 (UTC)");
        // An end before the start is held to it.
        assertThat(ChartTimeRange.text(at("2026-11-23T09:00:00Z"), at("2026-11-23T08:00:00Z"), ZoneOffset.UTC))
                .isEqualTo("2026-11-23 09:00 – 2026-11-23 09:00 (UTC)");
    }

    private static long at(final String time) {
        return Instant.parse(time).toEpochMilli();
    }
}
