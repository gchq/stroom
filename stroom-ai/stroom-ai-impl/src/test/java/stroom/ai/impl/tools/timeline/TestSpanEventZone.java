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

package stroom.ai.impl.tools.timeline;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestSpanEventZone {

    private static final ZoneId CANBERRA = ZoneId.of("Australia/Canberra");
    // Daylight saving in Canberra: +10:00 on 1 October 2026, +11:00 from 4 October.
    private static final Instant WINTER = Instant.parse("2026-10-01T00:00:00Z");
    private static final Instant SUMMER = Instant.parse("2026-11-02T00:00:00Z");

    @Test
    void aChartInUtcOrNamingNoZoneIsShownInUtcTheLatterSayingSo() {
        assertThat(SpanEventZone.of("UTC", CANBERRA, List.of(SUMMER)))
                .isEqualTo(new SpanEventZone(ZoneOffset.UTC, "UTC", null));
        assertThat(SpanEventZone.of(null, CANBERRA, List.of(SUMMER)))
                .isEqualTo(new SpanEventZone(ZoneOffset.UTC, "UTC", SpanEventZone.NO_ZONE));
        assertThat(SpanEventZone.of("  ", null, List.of()).note()).isEqualTo(SpanEventZone.NO_ZONE);
    }

    @Test
    void theUsersOwnZoneIsUsedWhereItHasTheChartsOffsetsAtTheEventsTimes() {
        // Across a change of clocks: only a region gives each event its own offset.
        assertThat(SpanEventZone.of("GMT +10:00 / +11:00", CANBERRA, List.of(WINTER, SUMMER)))
                .isEqualTo(new SpanEventZone(CANBERRA, "GMT +10:00 / +11:00", null));
        assertThat(SpanEventZone.of("GMT +11:00", CANBERRA, List.of(SUMMER)).zone()).isEqualTo(CANBERRA);
    }

    @Test
    void aSingleOffsetIsUsedAsItIsWhereTheUsersZoneDoesNotFit() {
        assertThat(SpanEventZone.of("GMT +05:30", CANBERRA, List.of(SUMMER)))
                .isEqualTo(new SpanEventZone(ZoneOffset.ofHoursMinutes(5, 30), "GMT +05:30", null));
        assertThat(SpanEventZone.of("GMT -04:00", null, List.of(SUMMER)).zone()).isEqualTo(ZoneOffset.ofHours(-4));
    }

    @Test
    void offsetsAcrossAChangeOfClocksInAZoneNotKnownHereAreShownInUtcSayingWhy() {
        final SpanEventZone zone = SpanEventZone.of("GMT -05:00 / -04:00", CANBERRA, List.of(WINTER, SUMMER));

        assertThat(zone.zone()).isEqualTo(ZoneOffset.UTC);
        assertThat(zone.label()).isEqualTo("UTC");
        assertThat(zone.note()).isEqualTo("The chart's times are in GMT -05:00 / -04:00, across a change of clocks "
                                          + "in a time zone that isn't known here, so times are in UTC.");
    }

    @Test
    void anOlderChartsZoneIdIsUsedAndOneThatIsntAZoneSaysSo() {
        assertThat(SpanEventZone.of("times in Australia/Canberra", null, List.of(SUMMER)))
                .isEqualTo(new SpanEventZone(CANBERRA, "Australia/Canberra", null));
        assertThat(SpanEventZone.of("Mars/Olympus", null, List.of()).note())
                .isEqualTo("The chart's time zone 'Mars/Olympus' isn't one known here, so times are in UTC.");
        assertThat(SpanEventZone.of("GMT soon", null, List.of()).zone()).isEqualTo(ZoneOffset.UTC);
    }
}
