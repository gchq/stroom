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

package stroom.query.language.functions;

import stroom.query.language.functions.TimeRounder.Mode;
import stroom.query.language.old.oracle.OldRounding;
import stroom.query.language.old.oracle.OldUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestTimeRounder {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private static final ZoneId KOLKATA = ZoneId.of("Asia/Kolkata");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    // Each has a time, a period to round to, then its floor, ceiling and nearest, on the calendar of UTC.
    @ParameterizedTest
    @CsvSource({
            // Weeks start on a Monday, and so do 7 days, as days are counted from Monday 5 January 1970.
            "2024-05-15T10:00:00,P1W,2024-05-13T00:00:00,2024-05-20T00:00:00,2024-05-13T00:00:00",
            "2024-05-15T10:00:00,P7D,2024-05-13T00:00:00,2024-05-20T00:00:00,2024-05-13T00:00:00",
            "2024-05-15T10:00:00,P2W,2024-05-13T00:00:00,2024-05-27T00:00:00,2024-05-13T00:00:00",
            "1965-03-10T10:00:00,P1W,1965-03-08T00:00:00,1965-03-15T00:00:00,1965-03-08T00:00:00",
            "2024-05-15T10:00:00,P1D,2024-05-15T00:00:00,2024-05-16T00:00:00,2024-05-15T00:00:00",
            "1970-01-04T10:00:00,P10D,1969-12-26T00:00:00,1970-01-05T00:00:00,1970-01-05T00:00:00",
            "1970-01-06T10:00:00,P10D,1970-01-05T00:00:00,1970-01-15T00:00:00,1970-01-05T00:00:00",
            // Quarters from January, months that run on across years, and the middles of months and years.
            "2024-05-15T10:00:00,P3M,2024-04-01T00:00:00,2024-07-01T00:00:00,2024-04-01T00:00:00",
            "1965-03-10T10:00:00,P3M,1965-01-01T00:00:00,1965-04-01T00:00:00,1965-04-01T00:00:00",
            "1971-02-10T00:00:00,P5M,1970-11-01T00:00:00,1971-04-01T00:00:00,1971-04-01T00:00:00",
            "2024-02-15T12:00:00,P1M,2024-02-01T00:00:00,2024-03-01T00:00:00,2024-03-01T00:00:00",
            "2024-02-15T11:59:59,P1M,2024-02-01T00:00:00,2024-03-01T00:00:00,2024-02-01T00:00:00",
            "2025-01-15T12:00:00,P1M,2025-01-01T00:00:00,2025-02-01T00:00:00,2025-01-01T00:00:00",
            "2025-01-16T12:00:00,P1M,2025-01-01T00:00:00,2025-02-01T00:00:00,2025-02-01T00:00:00",
            "2025-07-02T12:00:00,P1Y,2025-01-01T00:00:00,2026-01-01T00:00:00,2026-01-01T00:00:00",
            "2024-05-15T10:00:00,P10Y,2020-01-01T00:00:00,2030-01-01T00:00:00,2020-01-01T00:00:00",
            "2024-05-15T10:00:00,P18M,2024-01-01T00:00:00,2025-07-01T00:00:00,2024-01-01T00:00:00",
            // On a multiple.
            "2024-04-01T00:00:00,P3M,2024-04-01T00:00:00,2024-04-01T00:00:00,2024-04-01T00:00:00",
            "2024-05-13T00:00:00,P1W,2024-05-13T00:00:00,2024-05-13T00:00:00,2024-05-13T00:00:00"})
    void onTheCalendar(final LocalDateTime time,
                       final Period size,
                       final LocalDateTime floor,
                       final LocalDateTime ceiling,
                       final LocalDateTime nearest) {
        assertThat(onCalendar(Mode.FLOOR, time, size, null)).isEqualTo(floor);
        assertThat(onCalendar(Mode.CEILING, time, size, null)).isEqualTo(ceiling);
        assertThat(onCalendar(Mode.ROUND, time, size, null)).isEqualTo(nearest);
    }

    @ParameterizedTest
    @CsvSource({
            // A financial year, weeks from a Sunday and days from 06:00.
            "2024-03-15T10:00:00,P1Y,2020-04-01T00:00:00,2023-04-01T00:00:00,2024-04-01T00:00:00",
            "2024-05-15T10:00:00,P1W,2024-01-07T00:00:00,2024-05-12T00:00:00,2024-05-19T00:00:00",
            "2024-05-15T05:00:00,P1D,2024-01-01T06:00:00,2024-05-14T06:00:00,2024-05-15T06:00:00",
            // The origin can be after the time.
            "2024-03-15T10:00:00,P1Y,2030-04-01T00:00:00,2023-04-01T00:00:00,2024-04-01T00:00:00",
            "2024-03-15T10:00:00,P1M,2024-06-10T00:00:00,2024-03-10T00:00:00,2024-04-10T00:00:00",
            // Each multiple is the origin with a whole number of the size added, clamped on its own, so from an
            // origin on 31 January, multiples of a month fall on 29 February, 31 March and 30 April.
            "2024-02-29T00:00:00,P1M,2024-01-31T00:00:00,2024-02-29T00:00:00,2024-02-29T00:00:00",
            "2024-02-29T00:00:01,P1M,2024-01-31T00:00:00,2024-02-29T00:00:00,2024-03-31T00:00:00",
            "2024-02-28T23:00:00,P1M,2024-01-31T00:00:00,2024-01-31T00:00:00,2024-02-29T00:00:00",
            "2024-04-30T00:00:00,P1M,2024-01-31T00:00:00,2024-04-30T00:00:00,2024-04-30T00:00:00",
            "2023-11-30T12:00:00,P1M,2024-01-31T00:00:00,2023-11-30T00:00:00,2023-12-31T00:00:00"})
    void onTheCalendarFromAnOrigin(final LocalDateTime time,
                                   final Period size,
                                   final LocalDateTime origin,
                                   final LocalDateTime floor,
                                   final LocalDateTime ceiling) {
        assertThat(onCalendar(Mode.FLOOR, time, size, origin)).isEqualTo(floor);
        assertThat(onCalendar(Mode.CEILING, time, size, origin)).isEqualTo(ceiling);
    }

    @ParameterizedTest
    @CsvSource({
            // 27 October 2024 is 25 hours long in London, so its middle is 12.5 hours after midnight, at 11:30Z.
            "2024-10-27T11:29:59Z,2024-10-26T23:00:00Z",
            "2024-10-27T11:30:00Z,2024-10-28T00:00:00Z",
            // 31 March 2024 is 23 hours long, so its middle is 11.5 hours after midnight, at 11:30Z.
            "2024-03-31T11:29:59Z,2024-03-31T00:00:00Z",
            "2024-03-31T11:30:00Z,2024-03-31T23:00:00Z"})
    void nearestIsByRealTime(final Instant time, final Instant expected) {
        assertThat(TimeRounder.onCalendar(Mode.ROUND, time, Period.ofDays(1), null, LONDON)).isEqualTo(expected);
    }

    // Each has a zone, a time and a period, then its floor, ceiling and nearest.
    @ParameterizedTest
    @CsvSource({
            // On 31 March 2024 the clocks in Beirut went from 00:00 to 01:00, so the day started at the moment
            // of the change.
            "Asia/Beirut,2024-03-31T10:00:00Z,P1D,2024-03-30T22:00:00Z,2024-03-31T21:00:00Z,2024-03-31T21:00:00Z",
            "Asia/Beirut,2024-03-30T10:00:00Z,P1D,2024-03-29T22:00:00Z,2024-03-30T22:00:00Z,2024-03-30T22:00:00Z",
            "Asia/Beirut,2024-03-30T22:00:00Z,P1D,2024-03-30T22:00:00Z,2024-03-30T22:00:00Z,2024-03-30T22:00:00Z",
            // On 27 October 2024 they went from 00:00 back to 23:00 on the day before.
            "Asia/Beirut,2024-10-26T21:30:00Z,P1D,2024-10-25T21:00:00Z,2024-10-26T22:00:00Z,2024-10-26T22:00:00Z",
            // On 26 April 2024 the clocks in Cairo went from 00:00 to 01:00.
            "Africa/Cairo,2024-04-26T10:00:00Z,P1D,2024-04-25T22:00:00Z,2024-04-26T21:00:00Z,2024-04-26T21:00:00Z",
            // On 3 November 2024 the clocks in Havana went from 01:00 back to 00:00, so midnight happened twice,
            // and the day starts at the earlier.
            "America/Havana,2024-11-03T04:30:00Z,P1D,2024-11-03T04:00:00Z,2024-11-04T05:00:00Z,2024-11-03T04:00:00Z",
            "America/Havana,2024-11-03T15:00:00Z,P1D,2024-11-03T04:00:00Z,2024-11-04T05:00:00Z,2024-11-03T04:00:00Z",
            "America/Havana,2024-11-03T05:00:00Z,P1D,2024-11-03T04:00:00Z,2024-11-04T05:00:00Z,2024-11-03T04:00:00Z",
            "America/Havana,2024-11-02T15:00:00Z,P1D,2024-11-02T04:00:00Z,2024-11-03T04:00:00Z,2024-11-02T04:00:00Z",
            "America/Havana,2024-11-03T15:00:00Z,P1M,2024-11-01T04:00:00Z,2024-12-01T05:00:00Z,2024-11-01T04:00:00Z",
            // Samoa had no 30 December 2011: its multiple is the moment of the change, the start of the 31st.
            "Pacific/Apia,2011-12-31T00:00:00Z,P1D,2011-12-30T10:00:00Z,2011-12-31T10:00:00Z,2011-12-31T10:00:00Z",
            "Pacific/Apia,2011-12-30T00:00:00Z,P1D,2011-12-29T10:00:00Z,2011-12-30T10:00:00Z,2011-12-30T10:00:00Z"})
    void clockChanges(final ZoneId zone,
                      final Instant time,
                      final Period size,
                      final Instant floor,
                      final Instant ceiling,
                      final Instant nearest) {
        assertThat(TimeRounder.onCalendar(Mode.FLOOR, time, size, null, zone)).isEqualTo(floor);
        assertThat(TimeRounder.onCalendar(Mode.CEILING, time, size, null, zone)).isEqualTo(ceiling);
        assertThat(TimeRounder.onCalendar(Mode.ROUND, time, size, null, zone)).isEqualTo(nearest);
    }

    // London on 31 March 2024, when 01:00 GMT becomes 02:00 BST, and days counted from an origin at 01:30: that
    // day's multiple falls in the hour that is skipped, and is 02:00 BST, the moment of the change.
    @Test
    void aMultipleThatTheClocksSkipIsTheMomentOfTheChange() {
        final LocalDateTime origin = LocalDateTime.parse("2024-01-01T01:30:00");
        final Period day = Period.ofDays(1);

        assertThat(TimeRounder.onCalendar(Mode.FLOOR, Instant.parse("2024-03-31T10:00:00Z"), day, origin, LONDON))
                .isEqualTo(Instant.parse("2024-03-31T01:00:00Z"));
        assertThat(TimeRounder.onCalendar(Mode.CEILING, Instant.parse("2024-03-31T00:45:00Z"), day, origin, LONDON))
                .isEqualTo(Instant.parse("2024-03-31T01:00:00Z"));
        assertThat(TimeRounder.onCalendar(Mode.FLOOR, Instant.parse("2024-03-31T00:45:00Z"), day, origin, LONDON))
                .isEqualTo(Instant.parse("2024-03-30T01:30:00Z"));
    }

    // Whatever the zone and the size, floors and ceilings are multiples, are on the right side of the time, have
    // no multiple between them, and never go back as time goes on.
    @ParameterizedTest
    @CsvSource({
            "Europe/London,2024-10-25T00:00:00Z",
            "Europe/London,2024-03-29T00:00:00Z",
            "Asia/Beirut,2024-03-29T00:00:00Z",
            "Asia/Beirut,2024-10-25T00:00:00Z",
            "America/Havana,2024-11-01T00:00:00Z",
            "America/Havana,2024-03-08T00:00:00Z",
            "Australia/Lord_Howe,2024-04-05T00:00:00Z",
            "Australia/Lord_Howe,2024-10-04T00:00:00Z",
            "Pacific/Apia,2011-12-28T00:00:00Z",
            "Asia/Kolkata,2024-03-29T00:00:00Z"})
    void floorsAndCeilingsAgree(final ZoneId zone, final Instant from) {
        final List<Rounding> roundings = List.of(
                new Rounding("7m", (mode, time) -> TimeRounder.onTimeline(mode, time, Duration.ofMinutes(7), null)),
                new Rounding("1h", (mode, time) -> TimeRounder.onTimeline(mode, time, Duration.ofHours(1), null)),
                new Rounding("36h", (mode, time) -> TimeRounder.onTimeline(mode, time, Duration.ofHours(36), null)),
                new Rounding("P1D", (mode, time) -> TimeRounder.onCalendar(mode, time, Period.ofDays(1), null, zone)),
                new Rounding("P1W", (mode, time) -> TimeRounder.onCalendar(mode, time, Period.ofWeeks(1), null, zone)),
                new Rounding("P1M", (mode, time) ->
                        TimeRounder.onCalendar(mode, time, Period.ofMonths(1), null, zone)),
                new Rounding("clock 15m", (mode, time) ->
                        TimeRounder.onClock(mode, "f", time, Duration.ofMinutes(15), Duration.ZERO, zone)),
                new Rounding("clock 90m", (mode, time) ->
                        TimeRounder.onClock(mode, "f", time, Duration.ofMinutes(90), Duration.ZERO, zone)),
                new Rounding("clock 8h from 6h", (mode, time) ->
                        TimeRounder.onClock(mode, "f", time, Duration.ofHours(8), Duration.ofHours(6), zone)));
        for (final Rounding rounding : roundings) {
            Instant lastFloor = Instant.MIN;
            Instant lastCeiling = Instant.MIN;
            for (int i = 0; i < 4 * 24 * 12; i++) {
                final Instant time = from.plus(Duration.ofMinutes(i * 5L));
                final String what = rounding.name() + " at " + time + " in " + zone;
                final Instant floor = rounding.rounder().round(Mode.FLOOR, time);
                final Instant ceiling = rounding.rounder().round(Mode.CEILING, time);

                assertThat(floor).as(what).isBeforeOrEqualTo(time).isAfterOrEqualTo(lastFloor);
                assertThat(ceiling).as(what).isAfterOrEqualTo(time).isAfterOrEqualTo(lastCeiling);
                assertThat(rounding.rounder().round(Mode.FLOOR, floor)).as(what).isEqualTo(floor);
                assertThat(rounding.rounder().round(Mode.CEILING, floor)).as(what).isEqualTo(floor);
                assertThat(rounding.rounder().round(Mode.FLOOR, ceiling)).as(what).isEqualTo(ceiling);
                assertThat(rounding.rounder().round(Mode.CEILING, ceiling)).as(what).isEqualTo(ceiling);
                assertThat(floor.equals(time)).as(what).isEqualTo(ceiling.equals(time));
                if (!floor.equals(time)) {
                    assertThat(rounding.rounder().round(Mode.FLOOR, ceiling.minusNanos(1))).as(what).isEqualTo(floor);
                }
                lastFloor = floor;
                lastCeiling = ceiling;
            }
        }
    }

    // A duration is counted on the timeline, from Monday 1970-01-05T00:00Z, whatever the zone: an hour falls on
    // the hour in UTC, a day at midnight in UTC and a week on a Monday in UTC, and a size that doesn't divide a day
    // runs on across days.
    @ParameterizedTest
    @CsvSource({
            "2024-05-15T10:07:30Z,PT15M,2024-05-15T10:00:00Z,2024-05-15T10:15:00Z,2024-05-15T10:15:00Z",
            "2024-05-15T10:07:29.999999999Z,PT15M,2024-05-15T10:00:00Z,2024-05-15T10:15:00Z,2024-05-15T10:00:00Z",
            "2024-05-15T10:20:00Z,PT1H,2024-05-15T10:00:00Z,2024-05-15T11:00:00Z,2024-05-15T10:00:00Z",
            "2024-05-15T10:20:00Z,PT24H,2024-05-15T00:00:00Z,2024-05-16T00:00:00Z,2024-05-15T00:00:00Z",
            // 13 May 2024 is a Monday.
            "2024-05-15T10:20:00Z,PT168H,2024-05-13T00:00:00Z,2024-05-20T00:00:00Z,2024-05-13T00:00:00Z",
            // Multiples of 7 hours from Monday 5 January 1970 run on across days.
            "1970-01-05T20:00:00Z,PT7H,1970-01-05T14:00:00Z,1970-01-05T21:00:00Z,1970-01-05T21:00:00Z",
            "1970-01-06T05:00:00Z,PT7H,1970-01-06T04:00:00Z,1970-01-06T11:00:00Z,1970-01-06T04:00:00Z",
            // Before the Monday that multiples are counted from.
            "1969-12-31T23:59:00Z,PT1H,1969-12-31T23:00:00Z,1970-01-01T00:00:00Z,1970-01-01T00:00:00Z",
            "1970-01-01T00:00:00Z,PT168H,1969-12-29T00:00:00Z,1970-01-05T00:00:00Z,1969-12-29T00:00:00Z",
            // There is no smallest size.
            "2024-05-15T10:00:00.000000007Z,PT0.000000005S,2024-05-15T10:00:00.000000005Z,"
            + "2024-05-15T10:00:00.00000001Z,2024-05-15T10:00:00.000000005Z",
            // On a multiple.
            "2024-05-15T10:00:00Z,PT1H,2024-05-15T10:00:00Z,2024-05-15T10:00:00Z,2024-05-15T10:00:00Z"})
    void onTheTimeline(final Instant time,
                       final Duration size,
                       final Instant floor,
                       final Instant ceiling,
                       final Instant nearest) {
        assertThat(TimeRounder.onTimeline(Mode.FLOOR, time, size, null)).isEqualTo(floor);
        assertThat(TimeRounder.onTimeline(Mode.CEILING, time, size, null)).isEqualTo(ceiling);
        assertThat(TimeRounder.onTimeline(Mode.ROUND, time, size, null)).isEqualTo(nearest);
    }

    @Test
    void onTheTimelineFromAnOrigin() {
        final Instant origin = Instant.parse("2024-01-01T00:15:00Z");
        final Instant time = Instant.parse("2024-05-15T10:20:00Z");

        assertThat(TimeRounder.onTimeline(Mode.FLOOR, time, Duration.ofHours(1), origin))
                .isEqualTo(Instant.parse("2024-05-15T10:15:00Z"));
        assertThat(TimeRounder.onTimeline(Mode.CEILING, time, Duration.ofHours(1), origin))
                .isEqualTo(Instant.parse("2024-05-15T11:15:00Z"));
        // An origin after the time.
        assertThat(TimeRounder.onTimeline(Mode.FLOOR, time, Duration.ofHours(1),
                Instant.parse("2030-01-01T00:15:00Z")))
                .isEqualTo(Instant.parse("2024-05-15T10:15:00Z"));
    }

    // Each has a duration, a size, then its floor, ceiling and nearest, in milliseconds. The floor is towards
    // minus infinity, and a tie goes up.
    @ParameterizedTest
    @CsvSource({
            "5400000,PT1H,3600000,7200000,7200000",
            "5399999,PT1H,3600000,7200000,3600000",
            "-5400000,PT1H,-7200000,-3600000,-3600000",
            "-5400001,PT1H,-7200000,-3600000,-7200000",
            "3600000,PT1H,3600000,3600000,3600000",
            "100000000,PT24H,86400000,172800000,86400000",
            "0,PT1H,0,0,0"})
    void durations(final long millis,
                   final Duration size,
                   final long floor,
                   final long ceiling,
                   final long nearest) {
        final Duration duration = Duration.ofMillis(millis);
        assertThat(TimeRounder.ofDuration(Mode.FLOOR, duration, size, null)).isEqualTo(Duration.ofMillis(floor));
        assertThat(TimeRounder.ofDuration(Mode.CEILING, duration, size, null)).isEqualTo(Duration.ofMillis(ceiling));
        assertThat(TimeRounder.ofDuration(Mode.ROUND, duration, size, null)).isEqualTo(Duration.ofMillis(nearest));
    }

    @Test
    void durationsToTheNanosecondAndFromAnOrigin() {
        assertThat(TimeRounder.ofDuration(Mode.CEILING, Duration.ofNanos(1_500_000L), Duration.ofMillis(1), null))
                .isEqualTo(Duration.ofMillis(2));
        assertThat(TimeRounder.ofDuration(Mode.ROUND, Duration.ofNanos(999_999L), Duration.ofMillis(2), null))
                .isEqualTo(Duration.ZERO);
        assertThat(TimeRounder.ofDuration(Mode.ROUND, Duration.ofNanos(1_000_000L), Duration.ofMillis(2), null))
                .isEqualTo(Duration.ofMillis(2));
        assertThat(TimeRounder.ofDuration(Mode.FLOOR, Duration.ofNanos(-1L), Duration.ofMillis(1), null))
                .isEqualTo(Duration.ofMillis(-1));
        assertThat(TimeRounder.ofDuration(Mode.FLOOR, Duration.ofNanos(7L), Duration.ofNanos(3L), null))
                .isEqualTo(Duration.ofNanos(6L));
        // Multiples of an hour that are counted from 10 minutes.
        assertThat(TimeRounder.ofDuration(
                Mode.FLOOR, Duration.ofMinutes(65), Duration.ofHours(1), Duration.ofMinutes(10)))
                .isEqualTo(Duration.ofMinutes(10));
        assertThat(TimeRounder.ofDuration(
                Mode.CEILING, Duration.ofMinutes(65), Duration.ofHours(1), Duration.ofMinutes(10)))
                .isEqualTo(Duration.ofMinutes(70));
    }

    @Test
    void aDurationThatIsOutOfRangeIsAnError() {
        // A duration that was once the longest is rounded, and the longest of all can't be rounded up.
        assertThat(TimeRounder.ofDuration(
                Mode.CEILING, Duration.ofMillis(315537897599999L), Duration.ofHours(1), null))
                .isEqualTo(Duration.ofMillis(315537897600000L));
        assertThatThrownBy(() -> TimeRounder.ofDuration(
                Mode.CEILING, Duration.ofSeconds(Long.MAX_VALUE), Duration.ofHours(1), null))
                .isInstanceOf(ArithmeticException.class)
                .hasMessage(ValDuration.OUT_OF_RANGE);
    }

    // A date is rounded by a period on its own days, with no zone, and the nearest is by days.
    @ParameterizedTest
    @CsvSource({
            "2024-03-15,P1M,,2024-03-01,2024-04-01,2024-03-01",
            "2024-03-17,P1M,,2024-03-01,2024-04-01,2024-04-01",
            // 30 days of April: 15 days either side of the 16th is a tie, which goes up.
            "2024-04-16,P1M,,2024-04-01,2024-05-01,2024-05-01",
            "2024-04-15,P1M,,2024-04-01,2024-05-01,2024-04-01",
            // 15 May 2024 is a Wednesday.
            "2024-05-15,P1W,,2024-05-13,2024-05-20,2024-05-13",
            "2024-05-17,P1W,,2024-05-13,2024-05-20,2024-05-20",
            "2024-05-15,P1D,,2024-05-15,2024-05-15,2024-05-15",
            "2024-05-15,P3M,,2024-04-01,2024-07-01,2024-04-01",
            "2024-05-15,P1Y,,2024-01-01,2025-01-01,2024-01-01",
            // Financial years from 1 April, and weeks from a Sunday.
            "2024-03-15,P1Y,2024-04-01,2023-04-01,2024-04-01,2024-04-01",
            "2024-05-15,P1W,2024-01-07,2024-05-12,2024-05-19,2024-05-12",
            "2024-02-29,P1M,2024-01-31,2024-02-29,2024-02-29,2024-02-29",
            "2024-03-01,P1M,2024-01-31,2024-02-29,2024-03-31,2024-02-29"})
    void dates(final LocalDate date,
               final Period size,
               final LocalDate origin,
               final LocalDate floor,
               final LocalDate ceiling,
               final LocalDate nearest) {
        assertThat(TimeRounder.onCalendar(Mode.FLOOR, date, size, origin)).isEqualTo(floor);
        assertThat(TimeRounder.onCalendar(Mode.CEILING, date, size, origin)).isEqualTo(ceiling);
        assertThat(TimeRounder.onCalendar(Mode.ROUND, date, size, origin)).isEqualTo(nearest);
    }

    // Each has a zone, a time, a size and a start, then its floor and its ceiling on the local clock.
    @ParameterizedTest
    @CsvSource({
            // Shifts that start at 06:00, 14:00 and 22:00 in London, in summer.
            "Europe/London,2024-07-01T12:30:00Z,PT8H,PT6H,2024-07-01T05:00:00Z,2024-07-01T13:00:00Z",
            "Europe/London,2024-07-01T03:00:00Z,PT8H,PT6H,2024-06-30T21:00:00Z,2024-07-01T05:00:00Z",
            "Europe/London,2024-07-01T05:00:00Z,PT8H,PT6H,2024-07-01T05:00:00Z,2024-07-01T05:00:00Z",
            // The shift that starts at 22:00 is 9 hours long on the night that the clocks go back, and 7 on the
            // night that they go forward.
            "Europe/London,2024-10-27T03:00:00Z,PT8H,PT6H,2024-10-26T21:00:00Z,2024-10-27T06:00:00Z",
            "Europe/London,2024-03-31T03:00:00Z,PT8H,PT6H,2024-03-30T22:00:00Z,2024-03-31T05:00:00Z",
            // Where the clocks go back by an hour, on the hour, the hour that repeats is one bucket of two hours.
            "Europe/London,2024-10-27T00:30:00Z,PT1H,PT0S,2024-10-27T00:00:00Z,2024-10-27T02:00:00Z",
            "Europe/London,2024-10-27T01:30:00Z,PT1H,PT0S,2024-10-27T00:00:00Z,2024-10-27T02:00:00Z",
            "Europe/London,2024-10-27T01:00:00Z,PT1H,PT0S,2024-10-27T00:00:00Z,2024-10-27T02:00:00Z",
            // Boundaries of 15 minutes in the hour that repeats are those of its first pass.
            "Europe/London,2024-10-27T00:50:00Z,PT15M,PT0S,2024-10-27T00:45:00Z,2024-10-27T02:00:00Z",
            "Europe/London,2024-10-27T01:20:00Z,PT15M,PT0S,2024-10-27T00:45:00Z,2024-10-27T02:00:00Z",
            // A boundary that the clocks skip is the moment of the change: 01:30 on 31 March 2024 in London.
            "Europe/London,2024-03-31T00:50:00Z,PT90M,PT0S,2024-03-31T00:00:00Z,2024-03-31T01:00:00Z",
            "Europe/London,2024-03-31T01:10:00Z,PT90M,PT0S,2024-03-31T01:00:00Z,2024-03-31T02:00:00Z",
            // The local hour of a zone of a half hour.
            "Asia/Kolkata,2024-07-01T09:45:00Z,PT1H,PT0S,2024-07-01T09:30:00Z,2024-07-01T10:30:00Z",
            // A reading before the start of its day is past a boundary of the day before.
            "UTC,2024-07-01T03:00:00Z,PT12H,PT6H,2024-06-30T18:00:00Z,2024-07-01T06:00:00Z"})
    void onTheLocalClock(final ZoneId zone,
                         final Instant time,
                         final Duration size,
                         final Duration start,
                         final Instant floor,
                         final Instant ceiling) {
        assertThat(TimeRounder.onClock(Mode.FLOOR, "floorClock", time, size, start, zone)).isEqualTo(floor);
        assertThat(TimeRounder.onClock(Mode.CEILING, "ceilingClock", time, size, start, zone)).isEqualTo(ceiling);
    }

    @ParameterizedTest
    @CsvSource({
            "PT7H,PT0S,is a positive duration that divides 24 hours",
            "PT0S,PT0S,is a positive duration that divides 24 hours",
            "PT-1H,PT0S,is a positive duration that divides 24 hours",
            "PT48H,PT0S,is a positive duration that divides 24 hours",
            "PT8H,PT24H,is a duration from 0s up to",
            "PT8H,PT-1H,is a duration from 0s up to"})
    void sizesAndStartsOfTheLocalClockOutsideTheirLimits(final Duration size,
                                                         final Duration start,
                                                         final String message) {
        assertThatThrownBy(() -> TimeRounder.checkClock("floorClock", size, start))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'floorClock'")
                .hasMessageContaining(message);
    }

    @Test
    void sizesOfTheLocalClockWithinTheirLimits() {
        for (final Duration size : List.of(Duration.ofNanos(1), Duration.ofMinutes(15), Duration.ofMinutes(90),
                Duration.ofHours(8), Duration.ofHours(24))) {
            TimeRounder.checkClock("floorClock", size, Duration.ofHours(23).plusMinutes(59));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "PT0S,a size must be more than zero",
            "PT-1H,a size must be more than zero"})
    void badSizesOfADuration(final Duration size, final String message) {
        assertThatThrownBy(() -> TimeRounder.checkSize(size))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource({
            "P0D,a size must be more than zero",
            "P-1M,a size must be more than zero",
            "P-1Y11M,a size must be more than zero",
            "P1M2D,has months or days, and not both",
            "P1Y2D,has months or days, and not both"})
    void badSizesOfAPeriod(final Period size, final String message) {
        assertThatThrownBy(() -> TimeRounder.checkSize(size))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
    }

    // The old functions that rounded to a unit of the calendar counted as a period is counted now, so the new
    // forms give what the oracle of the old arithmetic gives, in zones whose midnights the clocks don't skip or
    // repeat.
    @Test
    void periodsAgreeWithTheOldRoundingToAUnit() {
        final Map<OldUnit, Period> sizes = Map.of(
                OldUnit.DAYS, Period.ofDays(1),
                OldUnit.WEEKS, Period.ofWeeks(1),
                OldUnit.MONTHS, Period.ofMonths(1),
                OldUnit.YEARS, Period.ofYears(1));
        for (final ZoneId zone : List.of(ZoneOffset.UTC, LONDON, NEW_YORK, KOLKATA)) {
            for (final Instant time : sweep()) {
                sizes.forEach((unit, size) -> {
                    final String what = unit + " at " + time + " in " + zone;
                    assertThat(TimeRounder.onCalendar(Mode.FLOOR, time, size, null, zone).toEpochMilli())
                            .as(what)
                            .isEqualTo(OldRounding.floor(unit, time.toEpochMilli(), zone));
                    assertThat(TimeRounder.onCalendar(Mode.CEILING, time, size, null, zone).toEpochMilli())
                            .as(what)
                            .isEqualTo(OldRounding.ceiling(unit, time.toEpochMilli(), zone));
                });
            }
        }
    }

    // A minute, a second and a size that divides 15 minutes were counted on the local clock, which is the
    // timeline wherever the offset of the zone is a multiple of the size, as every offset in use today is. The
    // ceiling is compared where the clocks don't change, as the old one could land an hour late where they did.
    @Test
    void durationsAgreeWithTheOldRounding() {
        for (final ZoneId zone : List.of(ZoneOffset.UTC, LONDON, NEW_YORK, KOLKATA)) {
            for (final Instant time : sweep()) {
                final String what = time + " in " + zone;
                final long millis = time.toEpochMilli();
                assertThat(TimeRounder.onTimeline(Mode.FLOOR, time, Duration.ofMinutes(1), null).toEpochMilli())
                        .as(what)
                        .isEqualTo(OldRounding.floor(OldUnit.MINUTES, millis, zone));
                assertThat(TimeRounder.onTimeline(Mode.FLOOR, time, Duration.ofSeconds(1), null).toEpochMilli())
                        .as(what)
                        .isEqualTo(OldRounding.floor(OldUnit.SECONDS, millis, zone));
                assertThat(TimeRounder.onTimeline(Mode.FLOOR, time, Duration.ofMinutes(5), null).toEpochMilli())
                        .as(what)
                        .isEqualTo(OldRounding.floorTime(millis, "PT5M", zone));
            }
        }
        for (final ZoneId zone : List.of(ZoneOffset.UTC, KOLKATA)) {
            for (final Instant time : sweep()) {
                final String what = time + " in " + zone;
                final long millis = time.toEpochMilli();
                assertThat(TimeRounder.onTimeline(Mode.CEILING, time, Duration.ofMinutes(5), null).toEpochMilli())
                        .as(what)
                        .isEqualTo(OldRounding.ceilingTime(millis, "PT5M", zone));
                // The local hour, and other sizes that divide a day, are readings of the local clock.
                assertThat(TimeRounder.onClock(
                        Mode.FLOOR, "f", time, Duration.ofHours(1), Duration.ZERO, zone).toEpochMilli())
                        .as(what)
                        .isEqualTo(OldRounding.floor(OldUnit.HOURS, millis, zone));
                assertThat(TimeRounder.onClock(
                        Mode.FLOOR, "f", time, Duration.ofHours(6), Duration.ZERO, zone).toEpochMilli())
                        .as(what)
                        .isEqualTo(OldRounding.floorTime(millis, "PT6H", zone));
                assertThat(TimeRounder.onClock(
                        Mode.CEILING, "f", time, Duration.ofHours(6), Duration.ZERO, zone).toEpochMilli())
                        .as(what)
                        .isEqualTo(OldRounding.ceilingTime(millis, "PT6H", zone));
            }
        }
    }

    // Times through two years, at a step that is no multiple of a minute, with the ends of 2024's changes of the
    // clocks in London and New York among them.
    private static List<Instant> sweep() {
        final List<Instant> times = new java.util.ArrayList<>();
        final Instant from = Instant.parse("2023-12-30T00:00:00Z");
        for (int i = 0; i < 2_000; i++) {
            times.add(from.plus(Duration.ofMillis(i * 31_556_927L)));
        }
        for (final String day : List.of("2024-03-10", "2024-03-31", "2024-10-27", "2024-11-03")) {
            final Instant start = Instant.parse(day + "T00:00:00Z");
            for (int i = 0; i < 24 * 4; i++) {
                times.add(start.plus(Duration.ofMillis(i * 900_007L)));
            }
        }
        return times;
    }

    private static LocalDateTime onCalendar(final Mode mode,
                                            final LocalDateTime time,
                                            final Period size,
                                            final LocalDateTime origin) {
        final Instant rounded = TimeRounder.onCalendar(
                mode, time.toInstant(ZoneOffset.UTC), size, origin, ZoneOffset.UTC);
        return LocalDateTime.ofInstant(rounded, ZoneOffset.UTC);
    }


    // --------------------------------------------------------------------------------


    private interface Rounder {

        Instant round(Mode mode, Instant time);
    }


    // --------------------------------------------------------------------------------


    private record Rounding(String name, Rounder rounder) {

    }
}
