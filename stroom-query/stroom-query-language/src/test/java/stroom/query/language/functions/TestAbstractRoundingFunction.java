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

import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingSupplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// `floor`, `ceiling` and `round` with the different things that they can round by, and the functions that are
/// shorthand for them, as written in expressions.
class TestAbstractRoundingFunction {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // In London, which is an hour ahead of UTC in May.
            "floor(datetime('2024-05-15T10:20:00Z'), P1D)|2024-05-14T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1W)|2024-05-12T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P3M)|2024-03-31T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1Y)|2024-01-01T00:00:00Z",
            "ceiling(datetime('2024-05-15T10:20:00Z'), 15m)|2024-05-15T10:30:00Z",
            "round(datetime('2024-05-15T10:20:00Z'), 15m)|2024-05-15T10:15:00Z",
            // Text is cast, as it is only read as a duration or a period by a cast.
            "floor(datetime('2024-05-15T10:20:00Z'), toDuration('PT15M'))|2024-05-15T10:15:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), toPeriod('P3M'))|2024-03-31T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), toDuration('1h30m'))|2024-05-15T09:30:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), toPeriod('P1W'))|2024-05-12T23:00:00Z",
            // A number is made a date by a function that says its unit.
            "floor(fromEpoch(1715768400000, 'ms'), P1D)|2024-05-14T23:00:00Z",
            // Origins.
            "floor(datetime('2024-03-15T10:00:00Z'), P1Y, datetime('2024-04-01T00:00:00Z'))|2023-04-01T00:00:00Z",
            // A date is midnight in the zone of the call, as a fiscal year starts on 1 April wherever it is.
            "floor(datetime('2024-03-15T10:00:00Z'), P1Y, toDate('2024-04-01'))|2023-03-31T23:00:00Z",
            "floor(datetime('2024-03-15T10:00:00Z'), P1Y, toDate('2024-04-01'), "
                + "'America/New_York')|2023-04-01T04:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1Y, toDate('2024-04-01'), "
                + "'America/New_York')|2024-04-01T04:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1W, parseDate('2024 01 07', 'yyyy MM dd'))|2024-05-11T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1D, null())|2024-05-14T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1Y, fromEpoch(1711929600000, 'ms'))|2024-04-01T00:00:00Z",
            // Text that the author wrote with no offset is in the time zone of the query when it is cast.
            "floorTime(toDateTime('2024-05-15T10:20:00'), 1h)|2024-05-15T09:00:00Z",
            "floorMonth(toDate('2024-05-15'))|2024-04-30T23:00:00Z",
            "floor(toDateTime('2024-05-15T10:20:00', 'America/New_York'), 1h)|2024-05-15T14:00:00Z",
            // A multiple of 0.7 days since 1970, as 0.7 days is not 16h47m59s999ms.
            "floor(datetime('1970-01-08T00:00:00'), toDuration('16h48m'))|1970-01-07T23:00:00Z",
            "floor(datetime('1970-01-08T00:00:00'), toDuration('84h'))|1970-01-07T23:00:00Z",
            // A literal with no offset is in the zone of the query, whatever the zone of the call.
            "floor(datetime('2024-05-15T10:20:00Z'), P1Y, datetime('2024-04-01T00:00:00'), "
                + "'America/New_York')|2024-03-31T23:00:00Z",
            // Time zones.
            "floor(datetime('2024-05-15T10:20:00Z'), P1D, null(), 'America/New_York')|2024-05-15T04:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1D, null(), '+05:30')|2024-05-14T18:30:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1D, null(), '-05:00')|2024-05-15T05:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P7D)|2024-05-12T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P2W)|2024-05-12T23:00:00Z",
            // The shorthand functions.
            "floorTime(datetime('2024-05-15T10:20:00Z'), 15m)|2024-05-15T10:15:00Z",
            "ceilingTime(datetime('2024-05-15T10:20:00Z'), P1D)|2024-05-15T23:00:00Z",
            "roundTime(datetime('2024-05-15T10:20:00Z'), P3M)|2024-03-31T23:00:00Z",
            // A cast of ISO text of days is a duration, so P7D is 168 hours and not a week from a Monday.
            "floorTime(datetime('2024-05-15T10:20:00Z'), 7d)|2024-05-08T23:00:00Z",
            "floorTime(datetime('2024-05-15T10:20:00Z'), 7d, "
                + "datetime('2024-01-01T00:00:00Z'))|2024-05-12T23:00:00Z",
            "floorTime(datetime('2024-05-15T10:20:00Z'), P1W)|2024-05-12T23:00:00Z",
            "floorTime(datetime('2024-05-15T10:20:00Z'), toPeriod('P3M'))|2024-03-31T23:00:00Z",
            // A date is its midnight.
            "floor(toDate('2024-05-15'), P1W)|2024-05-12T23:00:00Z"})
    void dates(final String expression, final Instant expected) throws ParseException {
        assertThat(eval(expression, Map.of(), ValNull.INSTANCE)).isEqualTo(ValDateTime.create(expected.toEpochMilli()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "floor(100m, 1h)|3600000",
            "ceiling(100m, 1h)|7200000",
            "round(100m, 1h)|7200000",
            "round(1h + 30m, 1h)|7200000",
            "floor(30h, P1D)|86400000",
            "floor(toDuration('100m'), 1h)|3600000",
            "floor(datetime('2024-05-15T10:20:00Z') - datetime('2024-05-15T09:01:00Z'), 5m)|4500000"})
    void durations(final String expression, final long expected) throws ParseException {
        assertThat(eval(expression, Map.of(), ValNull.INSTANCE)).isEqualTo(ValDuration.create(expected));
    }

    // Text is only read as a date or a duration by a cast, so text of a row is an error, which isn't null, so that
    // the mistake is seen.
    @ParameterizedTest
    @ValueSource(strings = {"N/A", "06/07/2024", "2024-07-06 12:00:00", "-12345678901234567890", "true", " ", "",
            "2h", "+2h", "PT1H", "P1M", "1H", "2024-07-06T12:00:00Z", "1719820800000"})
    void textIsAnError(final String text) throws ParseException {
        for (final String expression : new String[]{"floorDay(${field})", "ceilingMonth(${field})",
                "roundHour(${field})", "floorTime(${field}, 1h)", "isWeekend(${field})", "floor(${field}, 1h)",
                "floor(${field})", "round(${field}, 2)"}) {
            final Val val = eval(expression, Map.of(), ValString.create(text));
            assertThat(val.type()).as(expression).isEqualTo(Type.ERR);
            assertThat(val.toString()).as(expression).contains("Cast it, as in");
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "floor(1.28, 1)|1.2",
            "ceiling(1.22, 1)|1.3",
            "round(1.25, 1)|1.3",
            "round(1.5)|2",
            // These are not exact as doubles.
            "ceiling(1.1, 2)|1.1",
            "floor(0.29, 2)|0.29",
            "floor(4.35, 2)|4.35",
            "round(1.005, 2)|1.01",
            "round(1.5, 20)|1.5",
            "floor(1719820800000.0, 300)|1719820800000",
            "ceiling(1.5, 308)|1.5",
            "round(478934961435163.94, 1)|478934961435163.9",
            // Halfway is rounded up.
            "round(2.5, 1)|2.5",
            "round(0.25, 1)|0.3",
            "round(0 - 0.25, 1)|-0.2",
            "round(0 - 0.26, 1)|-0.3"})
    void numbers(final String expression, final double expected) throws ParseException {
        assertThat(eval(expression, Map.of(), ValNull.INSTANCE)).isEqualTo(ValDouble.create(expected));
    }

    // Recorded before dates and durations could be rounded, as nothing about numbers was meant to change, except that
    // decimal places are now exact.
    @ParameterizedTest
    @CsvFileSource(resources = "TestAbstractRoundingFunction_numbers.csv")
    void numbersAreRoundedAsTheyWere(final String function, final double number, final double expected)
            throws ParseException {
        assertThat(eval(function.replace("{}", "${field}"), Map.of(), ValDouble.create(number)))
                .isEqualTo(ValDouble.create(expected));
    }

    // One with a part of a millisecond is rounded to a whole one, by the function's mode.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "round(1500us)|PT0.002S",
            "floor(1500us)|PT0.001S",
            "ceiling(1500us)|PT0.002S",
            "round(1400us)|PT0.001S",
            "floor(-1500us)|PT-0.002S",
            "round(1500us, 2)|PT0.002S"})
    void durationsWithAPartOfAMillisecond(final String expression, final Duration expected)
            throws ParseException {
        assertThat(eval(expression, Map.of(), ValNull.INSTANCE)).isEqualTo(ValDuration.create(expected));
    }

    @Test
    void datesWithAPartOfAMillisecond() throws ParseException {
        final Val date = ValDateTime.create(Instant.parse("2024-01-01T00:00:00.0015Z"));
        assertThat(eval("floor(${field})", Map.of(), date))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:00.001Z")));
        assertThat(eval("ceiling(${field})", Map.of(), date))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:00.002Z")));
    }

    // A multiple is exact, so one with a part of a millisecond is refused.
    @Test
    void multipleWithAPartOfAMillisecond() throws ParseException {
        final Val date = ValDateTime.create(Instant.parse("2024-01-01T00:00:00Z"));
        assertThat(eval("floorTime(${field}, toDuration('PT0.0015S'))", Map.of(), date).toString())
                .contains("a whole number of milliseconds");
        // A constant multiple is reported when the expression is parsed.
        assertThatThrownBy(() -> eval("floor(${field}, 1500us)", Map.of(), date))
                .hasMessageContaining("a whole number of milliseconds");
    }

    // They are whole milliseconds.
    @ParameterizedTest
    @ValueSource(strings = {
            "floor({})", "ceiling({})", "round({})", "floor({}, 1)", "ceiling({}, 6)", "round({}, 8)", "floor({}, 20)",
            "round({}, 308)"})
    void datesAndDurationsHaveNoDecimalPlaces(final String function) throws ParseException {
        final String expression = function.replace("{}", "${field}");
        for (final long millis : new long[]{0, 1788713250100L, 31041600, 1719820800001L, -1, 253402300799999L}) {
            assertThat(eval(expression, Map.of(), ValDateTime.create(millis))).isEqualTo(ValDateTime.create(millis));
            assertThat(eval(expression, Map.of(), ValDuration.create(millis))).isEqualTo(ValDuration.create(millis));
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "floor(100m, P1M)|Can't round a duration by a period of months or years",
            "floor(power(10, 300), P1D)|A double is not a date",
            "floor(power(10, 300), P1D)|A double is not a date",
            "floor(isNull(1), P1D)|floor() takes a number, a duration, a date or a datetime as its 1st argument, but "
            + "is given a boolean",
            "floor(100m, 1h, datetime('2024-01-01T00:00:00Z'))|An origin can only be used to round a date",
            // A query parameter is text, so is cast.
            "floor(${field}, param('missing'))|floor() takes a long, a duration or a period as its 2nd argument, "
            + "but is given a string. Cast it, as in toDuration(x)",
            "floor(${field}, parseDuration('15mm'))|has a unit that a duration",
            "floorTime(${field}, parseDuration('soon'))|is not a duration, which is written as 1h30m",
            // A whole number written in the expression is a double until the literals of stage 3.
            "floor(1715768400000, P1D)|is not a date. Make a number a datetime with its unit, as in fromEpoch(x, 'ms')",
            // A cast isn't worked out until the expression has its query parameters.
            "floor(${field}, toPeriod('P1M2D'))|it can't have both months and days",
            "ceilingMonth(isNull(1))|ceilingMonth() takes a date or a datetime, but is given a boolean",
            "floorTime(${field}, 0h)|it must be at least one millisecond",
            // An origin of a query parameter that has no value.
            // A query parameter that has no value, in the place of an origin or a time zone.
            "floor(${field}, P1D, param('missing'))|Invalid origin: param('missing') - no value was supplied for it"})
    void errors(final String expression, final String message) {
        assertRefusedOrError(() -> eval(expression, Map.of(), ValDateTime.create(0)), message);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "floor(${field}, ${field})|expected to be a numeric or time period",
            "floor(${field}, ${field} + 1)|expected to be a numeric or time period",
            "floor(${field}, concat('1', ${field}))|floor() takes a long, a duration or a period as its 2nd "
            + "argument, but is given a string",
            "floor(${field}, count())|expected to be a numeric or time period",
            // A third argument that is worked out for each row can only be a time zone, as an origin is constant.
            "floor(${field}, 1h, day() + ${field})|'floor' reads no clock when it rounds by a duration, so a time "
            + "zone could never apply. Leave the time zone out, or round by a period, as P1D",
            "floor(${field}, 1h, 'Europe/London')|'floor' reads no clock when it rounds by a duration",
            "floor(${field}, 1h, null(), 'Europe/London')|'floor' reads no clock when it rounds by a duration",
            "floor(${field}, 0)|must be positive",
            "floor(${field}, 309)|is too large",
            "floor(${field}, 1719820800000)|is too large",
            "floor(${field}, datetime('2024-01-01T00:00:00Z'))|floor() takes a long, a duration or a period as its "
                + "2nd argument, "
            + "but is given a datetime",
            "floor(${field}, 0h)|it must be at least one millisecond",
            "floor(${field}, P0M)|it must be more than zero",
            "floor(${field}, 2, day())|floor() takes a duration or a period as its 2nd argument, but is given a long",
            "floor(${field}, P1D, 5m)|floor() takes a date, a datetime or a string as its 3rd argument, but is given a "
            + "duration",
            "floorTime(${field}, P1M, 5m)|floorTime() takes a date or a datetime as its 3rd argument",
            "floor(${field}, P1D, 1e20)|floor() takes a date, a datetime or a string as its 3rd argument",
            "floor(${field}, P1D, toDateTime('2024-02-30T00:00:00'))|'2024-02-30T00:00:00' can't be read as a "
            + "datetime",
            "floor(${field}, P1D, null(), 'Mars/Base')|'Mars/Base' is not a time zone that is known",
            "floor(${field}, P1D, 'Mars/Base')|'Mars/Base' is not a time zone that is known",
            "floor(${field}, P1D, 'GMT')|The time zone 'GMT' is written 'UTC'",
            "floor(${field}, P1D, null(), '+0530')|The time zone '+0530' is written '+05:30'",
            "floor(${field}, P1D, null(), 'BST')|The time zone 'BST' doesn't say which place's changes of the clock it "
            + "follows, if any",
            "floor(${field}, P1D, null(), '')|A time zone can't be blank",
            // Text is only read as a date, a duration or a number by a cast.
            "floor('2024-05-15T10:20:00Z', P1D)|floor() takes a number, a duration, a date or a datetime as its 1st "
            + "argument, but is given a string. Cast it, as in toDouble(x)",
            "floor(datetime('2024-05-15T10:20:00Z'), 'PT15M')|floor() takes a long, a duration or a period as its "
                + "2nd argument, "
            + "but is given a string. Cast it, as in toDuration(x)",
            "floor(${field}, '1E3')|but is given a string",
            "floor(${field}, 'soon')|but is given a string",
            "round(1.25, '1')|round() takes a long, a duration or a period as its 2nd argument, but is given a string",
            "floor(${field}, P1D, '2024-04-01')|The third argument of 'floor' is text, so is a time zone, which "
            + "'2024-04-01' is not. An origin is a date or a datetime. Cast it, as in toDateTime(x)",
            "floorTime(${field}, P1M, 'soon')|floorTime() takes a date or a datetime as its 3rd argument",
            "floorTime('2024-05-15T10:20:00', 1h)|floorTime() takes a date or a datetime as its 1st argument, but is "
            + "given a string. Cast it, as in toDateTime(x)",
            "floorMonth('2024-05-15')|floorMonth() takes a date or a datetime, but is given a string",
            "floorTime(${field}, '15m')|floorTime() takes a duration or a period as its 2nd argument, but is given a "
            + "string. Cast it, as in toDuration(x)",
            "floor(P1D, 1h)|floor() takes a number, a duration, a date or a datetime as its 1st argument, but is given "
            + "a period",
            "roundYear(P1D)|roundYear() takes a date or a datetime, but is given a period",
            "floorTime(100m, 1h)|floorTime() takes a date or a datetime as its 1st argument, but is given a duration"})
    void mistakesThatAreReportedWhenTheExpressionIsParsed(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression, Map.of(), ValDateTime.create(0)))
                .hasMessageContaining(message);
    }

    // A query parameter is text, so is cast, as other text is.
    @Test
    void queryParameters() throws ParseException {
        final Val time = ValDateTime.create(Instant.parse("2024-05-15T10:20:00Z").toEpochMilli());

        for (final String by : new String[]{"PT15M", "15m"}) {
            assertThat(eval("floor(${field}, toDuration(param('by')))", Map.of("by", by), time))
                    .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T10:15:00Z").toEpochMilli()));
        }
        assertThat(eval("floor(${field}, toPeriod(param('by')))", Map.of("by", "P3M"), time))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-03-31T23:00:00Z").toEpochMilli()));
        assertThat(eval("floor(${field}, toLong(param('by')))", Map.of("by", "2"), ValDouble.create(1.239)))
                .isEqualTo(ValDouble.create(1.23));
        assertThatThrownBy(() -> eval("floor(${field}, param('by'))", Map.of("by", "15m"), time))
                .hasMessageContaining("but is given a string. Cast it, as in toDuration(x)");
        // Text that the author wrote with no offset is in the time zone of the query.
        assertThat(eval("floor(${field}, P1W, toDateTime(param('origin')))", Map.of("origin", "2024-01-07T00:00:00"),
                time)).isEqualTo(ValDateTime.create(Instant.parse("2024-05-11T23:00:00Z").toEpochMilli()));
        // A query parameter is text, so in the third place it is a time zone, which the text of a date is not.
        assertThat(eval("floor(${field}, P1W, param('origin'))", Map.of("origin", "2024-01-07T00:00:00"), time)
                .toString())
                .contains("The third argument of 'floor' is text, so is a time zone", "Cast it, as in toDateTime(x)");
        assertThat(eval("floor(${field}, P1D, param('zone'))", Map.of("zone", "America/New_York"), time))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T04:00:00Z").toEpochMilli()));
        assertThat(eval("floor(${field}, P1D, param('zone'))", Map.of("zone", "EST"), time).toString())
                .contains("The time zone 'EST' doesn't say which place's changes of the clock it follows");
        assertThatThrownBy(() -> eval("floor(${field}, param('by') + 1)", Map.of("by", "1"), ValDouble.create(1.239)))
                .hasMessageContaining("'+' joins text only to text");
        assertThat(eval("floor(${field}, P1D, null(), param('zone'))", Map.of("zone", "America/New_York"), time))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T04:00:00Z").toEpochMilli()));
    }

    @Test
    void zoneOfEachRow() throws ParseException {
        final String expression = "floor(datetime('2024-05-15T10:20:00Z'), P1D, null(), ${field})";

        assertThat(eval(expression, Map.of(), ValString.create("America/New_York")))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T04:00:00Z").toEpochMilli()));
        assertThat(eval(expression, Map.of(), ValString.create("Mars/Base")).toString())
                .contains("'Mars/Base' is not a time zone");
        // A zone from a field is data, so it is read in any form that data is in, and a blank one gives null.
        assertThat(eval(expression, Map.of(), ValString.create("-0400")))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T04:00:00Z").toEpochMilli()));
        assertThat(eval(expression, Map.of(), ValString.create(""))).isEqualTo(ValNull.INSTANCE);
        // The third argument is the time zone where it is text, or is worked out for each row.
        assertThat(eval("floor(datetime('2024-05-15T10:20:00Z'), P1D, ${field})", Map.of(),
                ValString.create("America/New_York")))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T04:00:00Z").toEpochMilli()));
        assertThat(eval("floor(datetime('2024-05-15T10:20:00Z'), P1D, 'America/New_York')", Map.of(),
                ValNull.INSTANCE))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T04:00:00Z").toEpochMilli()));
        // A date has no time zone, so a zone is an error beside one that is in a field.
        assertThat(eval("floor(${field}, P1M, 'UTC')", Map.of(), ValDate.create(LocalDate.of(2024, 5, 15)))
                .toString())
                .contains("A date has no time zone, so 'floor' takes none with one");
        assertThat(eval("floor(${field}, P1D, 'UTC')", Map.of(), ValDuration.create(Duration.ofHours(26)))
                .toString())
                .contains("A duration has no time zone, so 'floor' takes none with one");
        // A null time zone gives null, as a function given a null does.
        assertThat(eval(expression, Map.of(), ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval(expression, Map.of(), ValErr.create("bad"))).isEqualTo(ValErr.create("bad"));
    }

    // A zone beside a constant date or duration is refused when the expression is compiled, as getYear() refuses it,
    // whether the zone is a constant or is worked out for each row.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "floor(date('2024-05-15'), P1M, 'UTC')|A date has no time zone, so 'floor' takes none with one",
            "ceiling(date('2024-05-15'), P1M, 'Europe/London')|A date has no time zone, so 'ceiling' takes none",
            "round(date('2024-05-15'), P1M, date('2024-01-01'), 'UTC')|A date has no time zone, so 'round' takes",
            "floor(date('2024-05-15'), P1M, ${field})|A date has no time zone, so 'floor' takes none with one",
            "floor(26h, P1D, 'UTC')|A duration has no time zone, so 'floor' takes none with one",
            "floor(26h, P1D, ${field})|A duration has no time zone, so 'floor' takes none with one"})
    void zoneBesideAConstantDateOrDurationIsRefusedAtCompile(final String expression, final String message) {
        assertThatThrownBy(() -> parse(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // A constant datetime that is rounded by a period takes a zone, and a date with no zone is not refused.
    @Test
    void zoneBesideAConstantDatetimeIsTaken() throws ParseException {
        assertThat(eval("floor(datetime('2024-05-15T10:20:00Z'), P1D, 'America/New_York')", Map.of(),
                ValNull.INSTANCE))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T04:00:00Z").toEpochMilli()));
        assertThat(eval("floor(date('2024-05-15'), P1M)", Map.of(), ValNull.INSTANCE).type().isError()).isFalse();
    }

    @Test
    void namedExpressions() throws ParseException {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("field");
        final ExpressionParser parser = new ExpressionParser(new ParamFactory(Map.of(
                "perRow", parse("${field} + 1"),
                "constant", parse("toDuration(param('by'))"))));

        assertThatThrownBy(() -> parser.parse(DateFunctionTestUtil.LONDON, fieldIndex, "floor(${field}, perRow)"))
                .hasMessageContaining("expected to be a numeric or time period");
        assertThat(parser.parse(DateFunctionTestUtil.LONDON, fieldIndex, "floor(${field}, constant)")).isNotNull();
    }

    @Test
    void nullsAndErrorsAreKept() throws ParseException {
        assertThat(eval("floor(${field}, P1D)", Map.of(), ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("floor(${field}, P1D)", Map.of(), ValErr.create("bad"))).isEqualTo(ValErr.create("bad"));
    }

    @Test
    void textOfTheExpressionIsParsedTheSame() throws ParseException {
        final String expression = "floor(${field}, P3M, datetime('2024-04-01T00:00:00Z'), 'Europe/Paris')";

        assertThat(parse(expression).toString()).isEqualTo(expression);
    }

    // A mistake that can be seen when the expression is compiled is refused then, and one that can't is an error for
    // the row, with the same message.
    private static void assertRefusedOrError(final ThrowingSupplier<Val> eval, final String message) {
        final Val val;
        try {
            val = eval.get();
        } catch (final Throwable e) {
            assertThat(e).isInstanceOf(TokenException.class).hasMessageContaining(message);
            return;
        }
        assertThat(val.type()).as(val.toString()).isEqualTo(Type.ERR);
        assertThat(val.toString()).contains(message);
    }

    private static Val eval(final String input,
                            final Map<String, String> params,
                            final Val field) throws ParseException {
        final Expression expression = parse(input);
        expression.setStaticMappedValues(params);
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        expression.addValueReferences(valueReferenceIndex);
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();
        final Generator generator = expression.createGenerator();
        generator.set(new Val[]{field}, storedValues);
        return generator.eval(storedValues, null);
    }

    private static Expression parse(final String input) throws ParseException {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("field");
        return new ExpressionParser(new ParamFactory(Map.of()))
                .parse(DateFunctionTestUtil.LONDON, fieldIndex, input);
    }
}
