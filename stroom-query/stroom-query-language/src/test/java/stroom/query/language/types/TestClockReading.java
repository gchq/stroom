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

package stroom.query.language.types;

import stroom.query.language.types.ClockReading.Kind;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestClockReading {

    // In London the clocks go forward from 01:00 to 02:00 on 31 March 2024, and back from 02:00 to 01:00 on
    // 27 October. On Lord Howe Island they move by half an hour: forward from 02:00 to 02:30 on 6 October 2024, and
    // back from 02:00 to 01:30 on 7 April.
    @ParameterizedTest
    @CsvSource({
            "Europe/London,2024-07-01T09:30,ONCE,2024-07-01T08:30:00Z",
            "Europe/London,2024-03-31T00:59:59,ONCE,2024-03-31T00:59:59Z",
            "Europe/London,2024-03-31T01:00,SKIPPED,2024-03-31T01:00:00Z",
            "Europe/London,2024-03-31T01:30,SKIPPED,2024-03-31T01:30:00Z",
            "Europe/London,2024-03-31T01:59:59.999999999,SKIPPED,2024-03-31T01:59:59.999999999Z",
            "Europe/London,2024-03-31T02:00,ONCE,2024-03-31T01:00:00Z",
            "Europe/London,2024-10-27T00:59,ONCE,2024-10-26T23:59:00Z",
            "Europe/London,2024-10-27T01:00,TWICE,2024-10-27T00:00:00Z",
            "Europe/London,2024-10-27T01:30,TWICE,2024-10-27T00:30:00Z",
            "Europe/London,2024-10-27T02:00,ONCE,2024-10-27T02:00:00Z",
            "Australia/Lord_Howe,2024-10-06T02:15,SKIPPED,2024-10-05T15:45:00Z",
            "Australia/Lord_Howe,2024-04-07T01:45,TWICE,2024-04-06T14:45:00Z",
            "UTC,2024-03-31T01:30,ONCE,2024-03-31T01:30:00Z",
            "+05:30,2024-03-31T01:30,ONCE,2024-03-30T20:00:00Z"})
    void readingIsAnInstant(final String zone, final LocalDateTime local, final Kind kind, final Instant instant) {
        final ClockReading reading = ClockReading.of(local, ZoneId.of(zone));

        assertThat(reading.kind()).isEqualTo(kind);
        assertThat(reading.instant()).isEqualTo(instant);
        assertThat(reading.local()).isEqualTo(local);
        assertThat(reading.zone()).isEqualTo(ZoneId.of(zone));
    }

    // A reading that the clocks skip moves forward by the length of the gap, so it is the reading of the clock an
    // hour later.
    @Test
    void skippedReadingMovesForwardByTheGap() {
        final ZoneId london = ZoneId.of("Europe/London");
        final ClockReading reading = ClockReading.of(LocalDateTime.parse("2024-03-31T01:30"), london);

        assertThat(reading.instant().atZone(london).toLocalDateTime())
                .isEqualTo(LocalDateTime.parse("2024-03-31T02:30"));
        assertThat(reading.hint())
                .contains("The clocks of Europe/London skip 2024-03-31T01:30")
                .contains("2024-03-31T02:30+01:00");
    }

    // A reading that happens twice is the earlier of the two, which is the one before the clocks go back.
    @Test
    void repeatedReadingIsTheEarlier() {
        final ZoneId london = ZoneId.of("Europe/London");
        final ClockReading reading = ClockReading.of(LocalDateTime.parse("2024-10-27T01:30"), london);

        assertThat(reading.instant().atZone(london).getOffset()).isEqualTo(ZoneOffset.ofHours(1));
        assertThat(reading.hint())
                .contains("2024-10-27T01:30 happens twice in Europe/London")
                .contains("2024-10-27T01:30+01:00");
    }

    @Test
    void readingThatHappensOnceHasNoHint() {
        assertThat(ClockReading.of(LocalDateTime.parse("2024-07-01T09:30"), ZoneId.of("Europe/London")).hint())
                .isNull();
    }

    @Test
    void nothingToRead() {
        assertThatThrownBy(() -> ClockReading.of(null, ZoneOffset.UTC)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ClockReading.of(LocalDateTime.MIN, null)).isInstanceOf(NullPointerException.class);
    }

    // A multiple of rounding is one instant: the moment of the change where the clocks skip it, and the earlier
    // where it happens twice.
    @ParameterizedTest
    @CsvSource({
            "Europe/London,2024-07-01T09:30,2024-07-01T08:30:00Z",
            // 01:00 to 02:00 is skipped, and the clocks change at 01:00Z.
            "Europe/London,2024-03-31T01:00,2024-03-31T01:00:00Z",
            "Europe/London,2024-03-31T01:30,2024-03-31T01:00:00Z",
            "Europe/London,2024-03-31T01:59:59.999999999,2024-03-31T01:00:00Z",
            "Europe/London,2024-03-31T02:00,2024-03-31T01:00:00Z",
            // 01:00 to 02:00 happens twice.
            "Europe/London,2024-10-27T01:30,2024-10-27T00:30:00Z",
            // Midnight is skipped in Beirut, and the whole of 30 December 2011 in Samoa.
            "Asia/Beirut,2024-03-31T00:00,2024-03-30T22:00:00Z",
            "Pacific/Apia,2011-12-30T00:00,2011-12-30T10:00:00Z",
            "Pacific/Apia,2011-12-30T14:00,2011-12-30T10:00:00Z",
            // Midnight happens twice in Havana.
            "America/Havana,2024-11-03T00:00,2024-11-03T04:00:00Z",
            "Australia/Lord_Howe,2024-10-06T02:15,2024-10-05T15:30:00Z",
            "+05:30,2024-03-31T01:30,2024-03-30T20:00:00Z"})
    void multipleIsOneInstant(final String zone, final LocalDateTime local, final Instant instant) {
        assertThat(ClockReading.multiple(local, ZoneId.of(zone))).isEqualTo(instant);
    }

    // The reading that a calendar step has moved a datetime to moves forward by the gap where the clocks skip it,
    // and keeps the offset that the datetime had where it happens twice, if that is one of the two.
    @ParameterizedTest
    @CsvSource({
            "Europe/London,2024-07-01T09:30,+01:00,2024-07-01T08:30:00Z",
            "Europe/London,2024-07-01T09:30,+00:00,2024-07-01T08:30:00Z",
            "Europe/London,2024-03-31T01:30,+00:00,2024-03-31T01:30:00Z",
            "Europe/London,2024-10-27T01:30,+01:00,2024-10-27T00:30:00Z",
            "Europe/London,2024-10-27T01:30,+00:00,2024-10-27T01:30:00Z",
            // An offset that is neither of the two gives the earlier.
            "Europe/London,2024-10-27T01:30,+05:30,2024-10-27T00:30:00Z"})
    void steppedReadingKeepsItsOffset(final String zone,
                                      final LocalDateTime local,
                                      final ZoneOffset offset,
                                      final Instant instant) {
        assertThat(ClockReading.stepped(local, ZoneId.of(zone), offset)).isEqualTo(instant);
    }
}
