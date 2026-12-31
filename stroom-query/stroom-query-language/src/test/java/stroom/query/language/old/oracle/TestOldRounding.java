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

package stroom.query.language.old.oracle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Pins the oracle of the old rounding by the expected values of the tests that the rounding functions had at
/// commit `3d7f4ca611`: `TestExpressionParser.testTime`, `TestAbstractRoundTimeToDuration`, and the tests of each
/// function, as `TestRoundDay` and `TestFloorTime`. They are what the old functions gave, so no value here is to
/// be changed.
class TestOldRounding {

    private static final ZoneId UTC = ZoneOffset.UTC;
    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private static final ZoneId KOLKATA = ZoneId.of("Asia/Kolkata");

    // --------------------------------------------------------------------------------
    // To a unit
    // --------------------------------------------------------------------------------

    // The table of TestExpressionParser.testTime, which ran in UTC.
    @ParameterizedTest
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
            expr, input, expectedResult
            floorSecond, 2014-02-22T12:12:12.888Z, 2014-02-22T12:12:12.000Z
            floorMinute, 2014-02-22T12:12:12.888Z, 2014-02-22T12:12:00.000Z
            floorHour, 2014-02-22T12:12:12.888Z, 2014-02-22T12:00:00.000Z
            floorDay, 2014-02-22T12:12:12.888Z, 2014-02-22T00:00:00.000Z
            floorMonth, 2014-02-22T12:12:12.888Z, 2014-02-01T00:00:00.000Z
            floorYear, 2014-02-22T12:12:12.888Z, 2014-01-01T00:00:00.000Z

            ceilingSecond, 2014-02-22T12:12:12.888Z, 2014-02-22T12:12:13.000Z
            ceilingMinute, 2014-02-22T12:12:12.888Z, 2014-02-22T12:13:00.000Z
            ceilingHour, 2014-02-22T12:12:12.888Z, 2014-02-22T13:00:00.000Z
            ceilingDay, 2014-02-22T12:12:12.888Z, 2014-02-23T00:00:00.000Z
            ceilingMonth, 2014-02-22T12:12:12.888Z, 2014-03-01T00:00:00.000Z
            ceilingYear, 2014-02-22T12:12:12.888Z, 2015-01-01T00:00:00.000Z

            roundSecond, 2014-02-22T12:12:12.888Z, 2014-02-22T12:12:13.000Z
            roundMinute, 2014-02-22T12:12:12.888Z, 2014-02-22T12:12:00.000Z
            roundHour, 2014-02-22T12:12:12.888Z, 2014-02-22T12:00:00.000Z
            roundDay, 2014-02-22T12:12:12.888Z, 2014-02-23T00:00:00.000Z
            roundMonth, 2014-02-22T12:12:12.888Z, 2014-03-01T00:00:00.000Z
            roundYear, 2014-02-22T12:12:12.888Z, 2014-01-01T00:00:00.000Z
            """)
    void toAUnit(final String expr, final String input, final String expectedResult) {
        assertThat(roundToUnit(expr, input, UTC)).isEqualTo(Instant.parse(expectedResult));
    }

    // From TestFloorWeek, TestCeilingWeek and TestRoundWeek: 7 April 2025 is a Monday.
    @Test
    void weekStartsOnMonday() {
        assertThat(roundToUnit("floorWeek", "2025-04-10T10:30:30Z", UTC)).isEqualTo("2025-04-07T00:00:00Z");
        assertThat(roundToUnit("ceilingWeek", "2025-04-10T10:30:30Z", UTC)).isEqualTo("2025-04-14T00:00:00Z");
        assertThat(roundToUnit("roundWeek", "2025-04-10T12:31:00Z", UTC)).isEqualTo("2025-04-14T00:00:00Z");
        assertThat(roundToUnit("roundWeek", "2025-04-10T00:00:00Z", UTC)).isEqualTo("2025-04-07T00:00:00Z");
    }

    // From TestRoundSecond, TestRoundHour, TestRoundDay, TestRoundMonth and TestRoundYear: a time went up only
    // after the halfway point, and the point itself went down.
    @Test
    void halfwayPointsOfRoundingToAUnit() {
        assertThat(roundToUnit("roundSecond", "2025-04-07T10:30:30.501Z", UTC)).isEqualTo("2025-04-07T10:30:31Z");
        assertThat(roundToUnit("roundSecond", "2025-04-07T10:30:30.500Z", UTC)).isEqualTo("2025-04-07T10:30:30Z");
        assertThat(roundToUnit("roundHour", "2025-04-07T12:30:01Z", UTC)).isEqualTo("2025-04-07T13:00:00Z");
        assertThat(roundToUnit("roundHour", "2025-04-07T12:30:00Z", UTC)).isEqualTo("2025-04-07T12:00:00Z");
        assertThat(roundToUnit("roundDay", "2025-04-07T12:00:01Z", UTC)).isEqualTo("2025-04-08T00:00:00Z");
        assertThat(roundToUnit("roundDay", "2025-04-07T12:00:00Z", UTC)).isEqualTo("2025-04-07T00:00:00Z");
        assertThat(roundToUnit("roundMonth", "2025-04-16T12:31:00Z", UTC)).isEqualTo("2025-05-01T00:00:00Z");
        assertThat(roundToUnit("roundMonth", "2025-04-14T00:00:00Z", UTC)).isEqualTo("2025-04-01T00:00:00Z");
        assertThat(roundToUnit("roundYear", "2025-07-01T00:00:01Z", UTC)).isEqualTo("2026-01-01T00:00:00Z");
        assertThat(roundToUnit("roundYear", "2025-07-01T00:00:00Z", UTC)).isEqualTo("2025-01-01T00:00:00Z");
    }

    // From TestFloorDay and TestCeilingDay.
    @Test
    void dayInUtc() {
        assertThat(roundToUnit("floorDay", "2025-04-07T10:30:30Z", UTC)).isEqualTo("2025-04-07T00:00:00Z");
        assertThat(roundToUnit("ceilingDay", "2021-01-20T06:30:55Z", UTC)).isEqualTo("2021-01-21T00:00:00Z");
    }

    // A time at the start of a unit stayed where it was, as the old ceiling only moved a time that was after it.
    @Test
    void ceilingOfTheStartOfAUnitIsItself() {
        assertThat(roundToUnit("ceilingDay", "2025-04-07T00:00:00Z", UTC)).isEqualTo("2025-04-07T00:00:00Z");
        assertThat(roundToUnit("ceilingMonth", "2025-04-01T00:00:00Z", UTC)).isEqualTo("2025-04-01T00:00:00Z");
    }

    // The old functions rounded on the wall clock of the zone of the query, by ZonedDateTime, which this repeats.
    @Test
    void unitsFollowTheZoneOfTheQuery() {
        // 00:30 on 1 July in London is 23:30 UTC on 30 June.
        assertThat(roundToUnit("floorDay", "2025-06-30T23:30:00Z", LONDON)).isEqualTo("2025-06-30T23:00:00Z");
        assertThat(roundToUnit("floorMonth", "2025-06-30T23:30:00Z", LONDON)).isEqualTo("2025-06-30T23:00:00Z");
        assertThat(roundToUnit("ceilingDay", "2025-06-30T23:30:00Z", LONDON)).isEqualTo("2025-07-01T23:00:00Z");
        // 10:44 in Kolkata, +05:30, is in the local hour from 10:00, which is 04:30 UTC.
        assertThat(roundToUnit("floorHour", "2025-04-07T05:14:00Z", KOLKATA)).isEqualTo("2025-04-07T04:30:00Z");
    }

    @ParameterizedTest
    @EnumSource(value = OldUnit.class, names = {"NANOSECONDS", "MILLISECONDS"})
    void unitsThatNoOldFunctionRoundedTo(final OldUnit unit) {
        assertThatThrownBy(() -> OldRounding.floor(unit, 0, UTC)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OldRounding.ceiling(unit, 0, UTC)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OldRounding.round(unit, 0, UTC)).isInstanceOf(IllegalArgumentException.class);
    }

    // --------------------------------------------------------------------------------
    // To a size: the sizes
    // --------------------------------------------------------------------------------

    // From TestAbstractRoundTimeToDuration.
    @Test
    void negativeSizeIsRefused() {
        assertThatThrownBy(() -> OldRounding.parseSize("-PT5M"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid duration: -PT5M - it must be at least one millisecond");
    }

    // From TestAbstractRoundTimeToDuration.
    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT0.0005S"})
    void sizeUnderOneMillisecondIsRefused(final String size) {
        assertThatThrownBy(() -> OldRounding.parseSize(size))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("it must be at least one millisecond");
        // The message has the text as it was written.
        assertThatThrownBy(() -> OldRounding.floorTime(0, size, UTC))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid duration: " + size + " - it must be at least one millisecond");
    }

    // From TestAbstractRoundTimeToDuration, TestFloorTime and TestCeilingTime.
    @Test
    void textThatIsNotASizeIsRefused() {
        assertThatThrownBy(() -> OldRounding.parseSize("INVALID"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid duration format: INVALID");
    }

    // --------------------------------------------------------------------------------
    // To a size: in UTC
    // --------------------------------------------------------------------------------

    // From TestFloorTime and TestCeilingTime.
    @ParameterizedTest
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
            input, size, floor, ceiling
            2025-04-07T10:44:30.550Z, PT15M, 2025-04-07T10:30:00Z, 2025-04-07T10:45:00Z
            2025-04-07T10:29:30Z, PT1H, 2025-04-07T10:00:00Z, 2025-04-07T11:00:00Z
            2025-04-07T11:44:30Z, P1D, 2025-04-07T00:00:00Z, 2025-04-08T00:00:00Z
            2025-04-07T10:00:14.750Z, PT15S, 2025-04-07T10:00:00Z, 2025-04-07T10:00:15Z
            2025-04-07T10:30:00Z, PT30M, 2025-04-07T10:30:00Z, 2025-04-07T10:30:00Z
            2025-04-07T10:29:59.999Z, PT30M, 2025-04-07T10:00:00Z, 2025-04-07T10:30:00Z
            2025-04-07T23:55:00Z, PT15M, 2025-04-07T23:45:00Z, 2025-04-08T00:00:00Z
            """)
    void floorAndCeilingToASize(final String input, final String size, final String floor, final String ceiling) {
        assertThat(roundToSize("floorTime", input, size, UTC)).isEqualTo(Instant.parse(floor));
        assertThat(roundToSize("ceilingTime", input, size, UTC)).isEqualTo(Instant.parse(ceiling));
    }

    // From TestFloorTime and TestCeilingTime: 10:44:30.550 at +02:00, where the functions still ran in UTC.
    @Test
    void floorAndCeilingOfATimeThatWasWrittenWithAnOffset() {
        final String input = LocalDateTime.of(2025, 4, 7, 10, 44, 30, 550_000_000)
                .toInstant(ZoneOffset.ofHours(2))
                .toString();
        assertThat(roundToSize("floorTime", input, "PT15M", UTC)).isEqualTo("2025-04-07T08:30:00Z");
        assertThat(roundToSize("ceilingTime", input, "PT15M", UTC)).isEqualTo("2025-04-07T08:45:00Z");
    }

    // From TestRoundDateTimeConstantDuration.
    @Test
    void floorToTenMinutes() {
        assertThat(roundToSize("floorTime", "2026-01-01T10:44:30Z", "PT10M", UTC)).isEqualTo("2026-01-01T10:40:00Z");
    }

    // From TestAbstractRoundTimeToDuration: the halfway point of roundTime.
    @ParameterizedTest
    @CsvSource({
            // To one millisecond leaves the time alone.
            "1000001, PT0.001S, 1000001",
            // 2 ms past a multiple of 5 ms is nearer the multiple below.
            "1000002, PT0.005S, 1000000",
            "1000003, PT0.005S, 1000005",
            // Exactly halfway rounds up.
            "1000002, PT0.004S, 1000004"})
    void roundToASize(final long input, final String size, final long expected) {
        assertThat(OldRounding.roundTime(input, size, UTC)).isEqualTo(expected);
    }

    // --------------------------------------------------------------------------------
    // To a size: time zones, from TestAbstractRoundTimeToDuration
    // --------------------------------------------------------------------------------

    @Test
    void floorToADayStartsAtLocalMidnight() {
        // 00:30 on 1 July in London (BST, +01:00).
        assertThat(roundToSize("floorTime", "2025-06-30T23:30:00Z", "P1D", LONDON))
                .isEqualTo("2025-06-30T23:00:00Z");
    }

    @Test
    void ceilingToADayEndsAtLocalMidnight() {
        assertThat(roundToSize("ceilingTime", "2025-06-30T22:30:00Z", "P1D", LONDON))
                .isEqualTo("2025-06-30T23:00:00Z");
    }

    @Test
    void floorToAnHourFollowsAHalfHourOffset() {
        // 10:44 in Kolkata (+05:30) floors to 10:00 there, not to 10:30.
        assertThat(roundToSize("floorTime", "2025-04-07T05:14:00Z", "PT1H", KOLKATA))
                .isEqualTo("2025-04-07T04:30:00Z");
    }

    @Test
    void roundToAnHourFollowsAHalfHourOffset() {
        // 10:44 in Kolkata rounds to 11:00 there.
        assertThat(roundToSize("roundTime", "2025-04-07T05:14:00Z", "PT1H", KOLKATA))
                .isEqualTo("2025-04-07T05:30:00Z");
    }

    @Test
    void floorBefore1970FollowsTheZone() {
        // 12:20 on 10 March 1965 in Kolkata floors to local midnight.
        assertThat(roundToSize("floorTime", "1965-03-10T06:50:00Z", "P1D", KOLKATA))
                .isEqualTo("1965-03-09T18:30:00Z");
    }

    @Test
    void floorIntoTheGapWhenClocksGoForwardGivesTheMomentOfTheChange() {
        // On 30 March 2025 London jumps from 01:00 GMT to 02:00 BST. 02:10 BST floors to 01:30 local, which never
        // happens, so the result is the change itself rather than a later time.
        assertThat(roundToSize("floorTime", "2025-03-30T01:10:00Z", "PT90M", LONDON))
                .isEqualTo("2025-03-30T01:00:00Z");
    }

    @Test
    void ceilingIntoTheGapWhenClocksGoForwardGivesTheMomentOfTheChange() {
        // 00:50 GMT rounds up to 01:30 local, which never happens.
        assertThat(roundToSize("ceilingTime", "2025-03-30T00:50:00Z", "PT90M", LONDON))
                .isEqualTo("2025-03-30T01:00:00Z");
    }

    @Test
    void floorWhenClocksGoBackKeepsTheFirstOffset() {
        // On 26 October 2025 London goes from 02:00 BST back to 01:00 GMT, so 01:00 to 02:00 local happens twice.
        // 01:40 BST, the first time round, floors to 01:30 BST.
        assertThat(roundToSize("floorTime", "2025-10-26T00:40:00Z", "PT30M", LONDON))
                .isEqualTo("2025-10-26T00:30:00Z");
    }

    @Test
    void floorWhenClocksGoBackKeepsTheSecondOffset() {
        // 01:40 GMT, the second time round, floors to 01:30 GMT.
        assertThat(roundToSize("floorTime", "2025-10-26T01:40:00Z", "PT30M", LONDON))
                .isEqualTo("2025-10-26T01:30:00Z");
    }

    // The old name of a function of a unit, as floorDay, on the oracle.
    private static Instant roundToUnit(final String function, final String input, final ZoneId zoneId) {
        final long timeMs = Instant.parse(input).toEpochMilli();
        final long result;
        if (function.startsWith("floor")) {
            result = OldRounding.floor(unit(function.substring("floor".length())), timeMs, zoneId);
        } else if (function.startsWith("ceiling")) {
            result = OldRounding.ceiling(unit(function.substring("ceiling".length())), timeMs, zoneId);
        } else {
            result = OldRounding.round(unit(function.substring("round".length())), timeMs, zoneId);
        }
        return Instant.ofEpochMilli(result);
    }

    private static OldUnit unit(final String name) {
        return OldUnit.valueOf(name.toUpperCase() + "S");
    }

    // The old name of a function of a size, as floorTime, on the oracle.
    private static Instant roundToSize(final String function,
                                       final String input,
                                       final String size,
                                       final ZoneId zoneId) {
        final long timeMs = Instant.parse(input).toEpochMilli();
        final long result = switch (function) {
            case "floorTime" -> OldRounding.floorTime(timeMs, size, zoneId);
            case "ceilingTime" -> OldRounding.ceilingTime(timeMs, size, zoneId);
            case "roundTime" -> OldRounding.roundTime(timeMs, size, zoneId);
            default -> throw new IllegalArgumentException(function);
        };
        return Instant.ofEpochMilli(result);
    }
}
