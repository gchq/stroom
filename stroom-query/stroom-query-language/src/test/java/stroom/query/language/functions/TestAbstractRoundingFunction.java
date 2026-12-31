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

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;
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

/// `floor`, `ceiling` and `round` with the different things that they can round by, as written in expressions:
/// a number of decimal places, a duration, which is counted on the timeline, and a period, which is counted on
/// the calendar.
class TestAbstractRoundingFunction {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // A period is counted on the calendar of London, which is an hour ahead of UTC in May.
            "floor(datetime('2024-05-15T10:20:00Z'), P1D)|2024-05-14T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1W)|2024-05-12T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P3M)|2024-03-31T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1Y)|2024-01-01T00:00:00Z",
            "ceiling(datetime('2024-05-15T10:20:00Z'), P1D)|2024-05-15T23:00:00Z",
            "round(datetime('2024-05-15T10:20:00Z'), P3M)|2024-03-31T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P7D)|2024-05-12T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), toPeriod('P3M'))|2024-03-31T23:00:00Z",
            "floor(fromEpoch(1715768400000, 'ms'), P1D)|2024-05-14T23:00:00Z",
            // A duration is counted on the timeline from Monday 1970-01-05T00:00Z, whatever the time zone.
            "ceiling(datetime('2024-05-15T10:20:00Z'), 15m)|2024-05-15T10:30:00Z",
            "round(datetime('2024-05-15T10:20:00Z'), 15m)|2024-05-15T10:15:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), toDuration('PT15M'))|2024-05-15T10:15:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), 1h30m)|2024-05-15T09:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), 1d)|2024-05-15T00:00:00Z",
            // 13 May 2024 is a Monday, so 7 days are a week from a Monday in UTC.
            "floor(datetime('2024-05-15T10:20:00Z'), 7d)|2024-05-13T00:00:00Z",
            "floor(datetime('1970-01-08T00:00:00Z'), 84h)|1970-01-05T00:00:00Z",
            "floor(toDateTime('2024-05-15T10:20:00'), 1h)|2024-05-15T09:00:00Z",
            "floor(toDateTime('2024-05-15T10:20:00', 'America/New_York'), 1h)|2024-05-15T14:00:00Z",
            // An origin of a datetime that is rounded by a duration is a datetime.
            "floor(datetime('2024-05-15T10:20:00Z'), 1h, datetime('2024-01-01T00:15:00Z'))|2024-05-15T10:15:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), 7d, datetime('2024-01-07T00:00:00Z'))|2024-05-12T00:00:00Z",
            // An origin of a datetime that is rounded by a period is a datetime, which is read on the clock of the
            // zone, or a date, which is its local midnight, as a fiscal year starts on 1 April wherever it is.
            "floor(datetime('2024-03-15T10:00:00Z'), P1Y, datetime('2024-04-01T00:00:00Z'))|2023-04-01T00:00:00Z",
            "floor(datetime('2024-03-15T10:00:00Z'), P1Y, date('2024-04-01'))|2023-03-31T23:00:00Z",
            "floor(datetime('2024-03-15T10:00:00Z'), P1Y, date('2024-04-01'), "
            + "'America/New_York')|2023-04-01T04:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1Y, date('2024-04-01'), "
            + "'America/New_York')|2024-04-01T04:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1W, parseDate('2024 01 07', 'yyyy MM dd'))|2024-05-11T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1W, date('2024-01-07'))|2024-05-11T23:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1Y, fromEpoch(1711929600000, 'ms'))|2024-04-01T00:00:00Z",
            // A literal with no offset is in the zone of the query, whatever the zone of the call.
            "floor(datetime('2024-05-15T10:20:00Z'), P1Y, datetime('2024-04-01T00:00:00'), "
            + "'America/New_York')|2024-03-31T23:00:00Z",
            // Time zones, which only a datetime that is rounded by a period takes. Text in the third place is one.
            "floor(datetime('2024-05-15T10:20:00Z'), P1D, 'America/New_York')|2024-05-15T04:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1D, '+05:30')|2024-05-14T18:30:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1D, '-05:00')|2024-05-15T05:00:00Z",
            "floor(datetime('2024-05-15T10:20:00Z'), P1D, 'UTC')|2024-05-15T00:00:00Z"})
    void datetimes(final String expression, final Instant expected) throws ParseException {
        assertThat(eval(expression, Map.of(), ValNull.INSTANCE)).isEqualTo(ValDateTime.create(expected));
    }

    // A date is rounded by a period and gives a date, with no time zone.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "floor(date('2024-05-15'), P1M)|2024-05-01",
            "ceiling(date('2024-05-15'), P1M)|2024-06-01",
            "round(date('2024-05-15'), P1M)|2024-05-01",
            "round(date('2024-05-17'), P1M)|2024-06-01",
            "floor(date('2024-05-15'), P1W)|2024-05-13",
            "floor(date('2024-05-15'), P3M)|2024-04-01",
            "floor(date('2024-05-15'), P1Y)|2024-01-01",
            "floor(toDate('2024-05-15'), P1M)|2024-05-01",
            "floor(date('2024-05-15'), P1D)|2024-05-15",
            // Fiscal years from 1 April, and weeks from a Sunday.
            "floor(date('2024-03-15'), P1Y, date('2024-04-01'))|2023-04-01",
            "floor(date('2024-05-15'), P1W, date('2024-01-07'))|2024-05-12"})
    void dates(final String expression, final LocalDate expected) throws ParseException {
        assertThat(eval(expression, Map.of(), ValNull.INSTANCE)).isEqualTo(ValDate.create(expected));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "floor(100m, 1h)|PT1H",
            "ceiling(100m, 1h)|PT2H",
            "round(100m, 1h)|PT2H",
            "round(1h + 30m, 1h)|PT2H",
            "floor(30h, 1d)|PT24H",
            "floor(-100m, 1h)|PT-2H",
            "floor(toDuration('100m'), 1h)|PT1H",
            "floor(datetime('2024-05-15T10:20:00Z') - datetime('2024-05-15T09:01:00Z'), 5m)|PT1H15M",
            // There is no smallest size.
            "floor(1500us, 1ms)|PT0.001S",
            "ceiling(1500us, 1ms)|PT0.002S",
            "round(1500us, 1ms)|PT0.002S",
            "round(1400us, 1ms)|PT0.001S",
            "floor(-1500us, 1ms)|PT-0.002S",
            "floor(1700ns, 500ns)|PT0.0000015S",
            // An origin of a duration is a duration.
            "floor(65m, 1h, 10m)|PT10M",
            "ceiling(65m, 1h, 10m)|PT1H10M"})
    void durations(final String expression, final Duration expected) throws ParseException {
        assertThat(eval(expression, Map.of(), ValNull.INSTANCE)).isEqualTo(ValDuration.create(expected));
    }

    // Text is not rounded, so text of a row is an error, which isn't null, so that the mistake is seen.
    @ParameterizedTest
    @ValueSource(strings = {"N/A", "06/07/2024", "2024-07-06 12:00:00", "-12345678901234567890", "true", " ", "",
            "2h", "+2h", "PT1H", "P1M", "1H", "2024-07-06T12:00:00Z", "1719820800000"})
    void textIsAnError(final String text) throws ParseException {
        for (final String expression : new String[]{"floor(${field}, P1D)", "ceiling(${field}, P1M)",
                "round(${field}, 1h)", "floor(${field}, 1h, datetime('2024-01-01T00:00:00Z'))"}) {
            final Val val = eval(expression, Map.of(), ValString.create(text));
            assertThat(val.type()).as(expression).isEqualTo(Type.ERR);
            assertThat(val.toString()).as(expression).contains("doesn't read text. Read it first, as in");
        }
        for (final String expression : new String[]{"isWeekend(${field})", "floor(${field})", "round(${field}, 2)"}) {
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

    // A datetime is held to the nanosecond, and a size can be less than a millisecond.
    @Test
    void datetimesWithAPartOfAMillisecond() throws ParseException {
        final Val date = ValDateTime.create(Instant.parse("2024-01-01T00:00:00.0017Z"));
        assertThat(eval("floor(${field}, 1ms)", Map.of(), date))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:00.001Z")));
        assertThat(eval("ceiling(${field}, 1ms)", Map.of(), date))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:00.002Z")));
        assertThat(eval("floor(${field}, 1500us)", Map.of(), date))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:00.0015Z")));
    }

    // A date, a datetime or a duration has no decimal places, and there is no size that it is rounded by when none
    // is given.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "floor(datetime('2024-05-15T10:20:00Z'))|'floor' of a datetime takes a size, as in floor(x, 1h)",
            "ceiling(date('2024-05-15'))|'ceiling' of a date takes a size, as in ceiling(x, P1M)",
            "round(90m)|'round' of a duration takes a size, as in round(x, 1h)",
            "round(now())|'round' of a datetime takes a size, as in round(x, 1h)"})
    void aSizeIsNeeded(final String expression, final String message) {
        assertThatThrownBy(() -> parse(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"floor(${field})", "ceiling(${field})", "round(${field})", "round(${field}, 2)"})
    void aSizeIsNeededForAValueOfARow(final String expression) throws ParseException {
        assertThat(eval(expression, Map.of(), ValDateTime.create(0)).toString())
                .contains("of a datetime takes a size, which is a duration or a period, as in", "(x, 1h)");
        assertThat(eval(expression, Map.of(), ValDate.create(LocalDate.of(2024, 5, 15))).toString())
                .contains("of a date takes a size, which is a duration or a period, as in", "(x, P1M)");
        assertThat(eval(expression, Map.of(), ValDuration.create(1)).toString())
                .contains("of a duration takes a size");
        assertThat(eval(expression, Map.of(), ValPeriod.create(0, 0, 1)).toString())
                .contains("A period is not rounded, as it has no fixed length");
    }

    // A size that is not a constant is read for each row, and a number of decimal places is a constant.
    @Test
    void sizeOfEachRow() throws ParseException {
        final String expression = "floor(datetime('2024-05-15T10:20:00Z'), ${field})";

        assertThat(eval(expression, Map.of(), ValDuration.create(Duration.ofMinutes(15))))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T10:15:00Z")));
        assertThat(eval(expression, Map.of(), ValPeriod.create(0, 0, 1)))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-14T23:00:00Z")));
        assertThat(eval(expression, Map.of(), ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval(expression, Map.of(), ValErr.create("bad"))).isEqualTo(ValErr.create("bad"));
        assertThat(eval(expression, Map.of(), ValDuration.create(0)).toString())
                .contains("a size must be more than zero");
        assertThat(eval(expression, Map.of(), ValPeriod.create(0, 1, 2)).toString())
                .contains("has months or days, and not both");
        assertThat(eval(expression, Map.of(), ValLong.create(2)).toString())
                .contains("The number of decimal places of 'floor' must be a constant, and a size is a duration or "
                          + "a period");
        assertThat(eval(expression, Map.of(), ValString.create("15m")).toString())
                .contains("The second argument of 'floor' is text");
        assertThat(eval(expression, Map.of(), ValBoolean.TRUE).toString())
                .contains("The size of 'floor' is a duration or a period, and not a boolean");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "floor(100m, P1M)|A duration is rounded by a duration, and not by a period, as a period has no fixed "
            + "length. Write the size as a duration, as in floor(Elapsed, 1d)",
            "floor(100m, P1D)|A duration is rounded by a duration, and not by a period",
            "floor(date('2024-05-15'), 6h)|A date is rounded by a period, and not by a duration, as it has no time "
            + "of day. Round the start of its day, as in floor(startOfDay(Day), 6h), or round by a period, as P1M",
            "floor(power(10, 300), P1D)|A number is not rounded by a duration or a period, as it has no unit",
            "floor(1715768400000, P1D)|A number is not rounded by a duration or a period, as it has no unit. Give "
            + "it one, as in floor(x * 1ms, 1s), or make a datetime, as in fromEpoch(x * 1ms)",
            "floor(isNull(1), P1D)|but is given a boolean",
            "floor(P1D, 1h)|A period is not rounded, as it has no fixed length",
            // Origins are of the type that fits what is rounded and what it is rounded by.
            "floor(100m, 1h, datetime('2024-01-01T00:00:00Z'))|The origin of 'floor' is a duration here, and not a "
            + "datetime",
            "floor(now(), 1h, 5m)|The origin of 'floor' is a datetime here, and not a duration",
            "floor(now(), 1h, date('2024-01-01'))|The origin of a datetime that is rounded by a duration is a "
            + "datetime, and not a date, as a duration is counted with no time zone. Write the start of its day, as "
            + "in startOfDay(Origin[, zone])",
            "floor(now(), P1D, 5m)|The origin of 'floor' is a date or a datetime here, and not a duration",
            "floor(${field}, P1D, 5m)|The origin of 'floor' is a date or a datetime here, and not a duration",
            "floor(date('2024-05-15'), P1M, datetime('2024-01-01T00:00:00Z'))|The origin of a date that is rounded "
            + "is a date, and not a datetime, so that no time zone is used. Write its date, as in "
            + "date(Origin[, zone])",
            "floor(date('2024-05-15'), P1M, 5m)|The origin of 'floor' is a date here, and not a duration",
            // A query parameter is text, which is read.
            "floor(${field}, param('missing'))|The second argument of 'floor' is text, which is not a number of "
            + "decimal places, a duration or a period. Read it, as in floor(x, parseDuration(param('by')))",
            "floor(${field}, parseDuration('15mm'))|has a unit that a duration",
            "floor(${field}, parseDuration('soon'))|is not a duration, which is written as 1h30m",
            // A cast isn't worked out until the expression has its query parameters.
            "floor(${field}, toPeriod('P1M2D'))|has months or days, and not both",
            "floor(${field}, 0h)|a size must be more than zero",
            "floor(${field}, -1h)|a size must be more than zero"})
    void errors(final String expression, final String message) {
        assertRefusedOrError(() -> eval(expression, Map.of(), ValDateTime.create(0)), message);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "floor(${field}, count())|The number of decimal places of 'floor' must be a constant",
            // A third argument that is worked out for each row can only be a time zone, as an origin is constant.
            "floor(${field}, 1h, ${field})|The third argument of 'floor' is worked out for each row, so is read "
            + "as a time zone. An origin must be a constant, as date('2024-01-07')",
            "floor(${field}, 1h, 'Europe/London')|'floor' reads no clock when it rounds by a duration",
            "floor(${field}, 1h, datetime('2024-01-01T00:00:00Z'), 'Europe/London')|'floor' reads no clock when it "
            + "rounds by a duration",
            "floor(${field}, P1D, startOfDay(${field}), 'UTC')|The origin of 'floor' must be a constant",
            "floor(${field}, P1D, null(), 'Europe/London')|There is no null to hold the place of an origin of "
            + "'floor'. Leave it out: a time zone is told from an origin by its type, as in floor(Time, P1D, 'UTC')",
            "floor(${field}, 0)|must be positive",
            "floor(${field}, 309)|is too large",
            "floor(${field}, 1719820800000)|is too large",
            "floor(${field}, datetime('2024-01-01T00:00:00Z'))|but is given a datetime",
            "floor(${field}, 0h)|a size must be more than zero",
            "floor(${field}, P0M)|a size must be more than zero",
            "floor(${field}, P1M2D)|has months or days, and not both",
            "floor(${field}, 2, now())|floor",
            "floor(${field}, P1D, 1e20)|floor",
            "floor(${field}, P1D, toDateTime('2024-02-30T00:00:00'))|'2024-02-30T00:00:00' can't be read as a "
            + "datetime",
            "floor(${field}, P1D, date('2024-01-01'), 'Mars/Base')|'Mars/Base' is not a time zone that is known",
            "floor(${field}, P1D, 'Mars/Base')|'Mars/Base' is not a time zone that is known",
            "floor(${field}, P1D, 'GMT')|The time zone 'GMT' is written 'UTC'",
            "floor(${field}, P1D, '+0530')|The time zone '+0530' is written '+05:30'",
            "floor(${field}, P1D, date('2024-01-01'), 'BST')|The time zone 'BST' doesn't say which place's changes "
            + "of the clock it follows, if any",
            "floor(${field}, P1D, '')|A time zone can't be blank",
            // Text is never a value to round or a size.
            "floor('2024-05-15T10:20:00Z', P1D)|'floor' doesn't read text. Read it first, as in "
            + "floor(parseDatetime(x), 1h)",
            "floor(datetime('2024-05-15T10:20:00Z'), 'PT15M')|The second argument of 'floor' is text, which is not "
            + "a number of decimal places, a duration or a period",
            "floor(${field}, '1E3')|The second argument of 'floor' is text",
            "floor(${field}, 'soon')|The second argument of 'floor' is text",
            "round(1.25, '1')|The second argument of 'round' is text",
            "floor(${field}, P1D, '2024-04-01')|The third argument of 'floor' is text, so is a time zone, which "
            + "'2024-04-01' is not. An origin is a date, a datetime or a duration, as date('2024-01-07')",
            // The functions that rounded to a unit, and by a size that was text, say what to write.
            "floorTime(${field}, 1h)|'floorTime' is not a function",
            "ceilingTime(${field}, P1D)|'ceilingTime' is not a function",
            "roundTime(${field}, P3M)|'roundTime' is not a function",
            "floorMonth(${field})|'floorMonth' is not a function. Write floor(x, P1M), which is counted on the "
            + "local calendar",
            "roundYear(${field})|'roundYear' is not a function"})
    void mistakesThatAreReportedWhenTheExpressionIsParsed(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression, Map.of(), ValDateTime.create(0)))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // A query parameter is text, so is read or cast, as other text is.
    @Test
    void queryParameters() throws ParseException {
        final Val time = ValDateTime.create(Instant.parse("2024-05-15T10:20:00Z").toEpochMilli());

        for (final String by : new String[]{"PT15M", "15m"}) {
            assertThat(eval("floor(${field}, toDuration(param('by')))", Map.of("by", by), time))
                    .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T10:15:00Z").toEpochMilli()));
        }
        assertThat(eval("floor(${field}, parseDuration(param('by')))", Map.of("by", "15m"), time))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T10:15:00Z").toEpochMilli()));
        assertThat(eval("floor(${field}, toPeriod(param('by')))", Map.of("by", "P3M"), time))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-03-31T23:00:00Z").toEpochMilli()));
        assertThat(eval("floor(${field}, toLong(param('by')))", Map.of("by", "2"), ValDouble.create(1.239)))
                .isEqualTo(ValDouble.create(1.23));
        assertThatThrownBy(() -> eval("floor(${field}, param('by'))", Map.of("by", "15m"), time))
                .hasMessageContaining("The second argument of 'floor' is text");
        // Text that the author wrote with no offset is in the time zone of the query.
        assertThat(eval("floor(${field}, P1W, toDateTime(param('origin')))", Map.of("origin", "2024-01-07T00:00:00"),
                time)).isEqualTo(ValDateTime.create(Instant.parse("2024-05-11T23:00:00Z").toEpochMilli()));
        // A query parameter is text, so in the third place it is a time zone, which the text of a date is not.
        assertThat(eval("floor(${field}, P1W, param('origin'))", Map.of("origin", "2024-01-07T00:00:00"), time)
                .type())
                .isEqualTo(Type.ERR);
        assertThat(eval("floor(${field}, P1D, param('zone'))", Map.of("zone", "America/New_York"), time))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T04:00:00Z").toEpochMilli()));
        assertThat(eval("floor(${field}, P1D, param('zone'))", Map.of("zone", "EST"), time).toString())
                .contains("The time zone 'EST' doesn't say which place's changes of the clock it follows");
        assertThatThrownBy(() -> eval("floor(${field}, param('by') + 1)", Map.of("by", "1"), ValDouble.create(1.239)))
                .hasMessageContaining("'+' joins text only to text");
        assertThat(eval("floor(${field}, P1D, date('2024-01-01'), param('zone'))",
                Map.of("zone", "America/New_York"), time))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-05-15T04:00:00Z").toEpochMilli()));
    }

    @Test
    void zoneOfEachRow() throws ParseException {
        final String expression = "floor(datetime('2024-05-15T10:20:00Z'), P1D, date('2024-01-01'), ${field})";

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
            "floor(date('2024-05-15'), P1M, ${field})|The third argument of 'floor' is worked out for each row, "
            + "so is read as a time zone. An origin must be a constant",
            "floor(26h, P1D, 'UTC')|A duration has no time zone, so 'floor' takes none with one",
            "floor(26h, P1D, ${field})|The third argument of 'floor' is worked out for each row, so is read as "
            + "a time zone. An origin must be a constant"})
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

    // A datetime that is rounded by whole days of a duration gets days of UTC, which the author is told where the
    // time zone of the query is not UTC. The query still runs.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "floor(${field}, 1d)|Europe/London|floor(x, P1D)",
            "ceiling(now(), 7d)|Europe/London|ceiling(x, P1W)",
            "round(now(), 2d)|Europe/London|round(x, P2D)",
            "floor(now(), 1d)|UTC|",
            "floor(now(), 12h)|Europe/London|",
            "floor(now(), P1D)|Europe/London|",
            "floor(date('2024-05-15'), P1M)|Europe/London|",
            "floor(26h, 1d)|Europe/London|"})
    void wholeDaysOfADurationAreHinted(final String expression, final String zone, final String advice)
            throws ParseException {
        final ExpressionContext context = ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder()
                        .timeZone(UserTimeZone.builder().use(Use.ID).id(zone).build())
                        .build())
                .build();
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("field");
        new ExpressionParser(new ParamFactory(Map.of())).parse(context, fieldIndex, expression);

        if (advice == null) {
            assertThat(context.getHints().isEmpty()).isTrue();
        } else {
            assertThat(context.getHints().list()).hasSize(1);
            assertThat(context.getHints().list().getFirst().toString())
                    .contains("gives days of 24 hours that start at midnight in UTC", "Europe/London", advice);
        }
    }

    @Test
    void namedExpressions() throws ParseException {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("field");
        final ExpressionParser parser = new ExpressionParser(new ParamFactory(Map.of(
                "perRow", parse("${field} + 1"),
                "constant", parse("toDuration(param('by'))"))));

        // A size can be worked out for each row. This one is a number, which is not a size.
        final Expression sizeOfRow = parser.parse(
                DateFunctionTestUtil.LONDON, fieldIndex, "floor(datetime('2024-07-01T09:45:00Z'), perRow)");
        final Val perRow = eval(sizeOfRow, Map.of(), ValLong.create(1));
        assertThat(perRow.type()).isEqualTo(Type.ERR);
        assertThat(perRow.toString())
                .contains("The number of decimal places of 'floor' must be a constant, and a size is a duration");

        // A size that is a constant is read from the parameter of the query.
        assertThat(eval(
                parser.parse(DateFunctionTestUtil.LONDON, fieldIndex, "floor(${field}, constant)"),
                Map.of("by", "1h"),
                ValDateTime.create(Instant.parse("2024-07-01T09:45:00Z"))))
                .hasToString("2024-07-01T09:00:00.000Z");
    }

    // A third argument that is worked out for each row is read as a time zone, as an origin is a constant. Where
    // it can't be one, the author, who wrote no time zone, is told that an origin must be a constant.
    @Test
    void anOriginOfARowIsToldThatItMustBeAConstant() throws ParseException {
        final String guessed = "The third argument of 'floor' is worked out for each row, so is read as a time "
                               + "zone. An origin must be a constant, as date('2024-01-07')";
        // Refused where the size is known to be a duration, or the value to be a date or a duration.
        assertRefusedOrError(() -> eval("floor(now(), 1h, ${field})", Map.of(), ValNull.INSTANCE), guessed);
        assertRefusedOrError(() -> eval("floor(1h, 1m, ${field})", Map.of(), ValNull.INSTANCE), guessed);
        assertRefusedOrError(() -> eval("floor(today(), P1W, ${field})", Map.of(), ValNull.INSTANCE), guessed);
        // An error for the row where its value is what an origin would be.
        final String byPeriod = "floor(datetime('2024-07-01T09:45:00Z'), P1W, ${field})";
        assertThat(eval(byPeriod, Map.of(), ValDate.create(LocalDate.of(2024, 1, 7))).toString())
                .contains(guessed);
        assertThat(eval(byPeriod, Map.of(), ValDuration.create(1)).toString()).contains(guessed);
        // Text is still a time zone, and text that is not one says so.
        assertThat(eval(byPeriod, Map.of(), ValString.create("UTC"))).hasToString("2024-07-01T00:00:00.000Z");
        assertThat(eval(byPeriod, Map.of(), ValString.create("2024-01-07")).toString())
                .contains("'2024-01-07' is not a time zone");
        // A time zone that is written keeps its own messages.
        assertRefusedOrError(() -> eval("floor(now(), 1h, 'UTC')", Map.of(), ValNull.INSTANCE),
                "'floor' reads no clock when it rounds by a duration");
        assertRefusedOrError(() -> eval("floor(now(), 1h, toString(${field}))", Map.of(), ValNull.INSTANCE),
                "'floor' reads no clock when it rounds by a duration");
    }

    // A parameter of the query that was given no value is blank text, which parseDuration() reads as null, so the
    // size is null and so is what is rounded by it. The absent parameter is reported by the hints of the compile.
    @Test
    void aSizeFromAParameterWithNoValueIsNull() throws ParseException {
        assertThat(eval("floor(${field}, parseDuration(param('missing')))", Map.of(),
                ValDateTime.create(Instant.parse("2024-07-01T09:45:00Z"))))
                .isEqualTo(ValNull.INSTANCE);
    }

    // A size that is beyond any instant is said as a datetime that is out of range is, and not in Java's words.
    @Test
    void aMultipleBeyondAnyInstantIsOutOfRange() {
        assertRefusedOrError(
                () -> eval("ceiling(${field}, 9000000000000000000s)", Map.of(),
                        ValDateTime.create(Instant.parse("2024-07-01T09:45:00Z"))),
                "The datetime is out of range, as it is not in the years 1 to 9999");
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
        return eval(parse(input), params, field);
    }

    private static Val eval(final Expression expression, final Map<String, String> params, final Val field) {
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
