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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.ParseException;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestToDateTime {

    @ParameterizedTest
    @ValueSource(strings = {"2024-02-30T10:00:00", "2023-02-29T10:00:00Z", "2024-04-31T00:00:00+01:00",
            "2024-04-31T24:00:00Z", "2024-02-30"})
    void dayThatTheMonthDoesNotHave(final String text) throws ParseException {
        // Text is only read as a date by a cast.
        for (final String function : new String[]{"getDayOfMonth", "formatDate", "floorDay"}) {
            assertThat(eval(function + "(${field})", ValString.create(text)))
                    .isEqualTo(ValErr.create("Text is not a date. Cast it, as in toDateTime(x)"));
        }
        // A cast of text that can't be read is null.
        assertThat(eval("toDateTime(${field})", ValString.create(text))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("getDayOfMonth(toDateTime(${field}))", ValString.create(text))).isEqualTo(ValNull.INSTANCE);
        assertThatThrownBy(() -> eval("toDateTime('" + text + "')"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("'" + text + "' can't be read as a datetime");
        assertThatThrownBy(() -> eval("floor(2024-07-01T00:00:00Z, 1d, toDateTime('" + text + "'))", ValNull.INSTANCE))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("can't be read as a datetime");
    }

    // Text of a datetime is not a number, and is only a datetime when cast.
    @Test
    void textOfADateTimeIsNotANumber() throws ParseException {
        final Val text = ValString.create("2024-02-30T10:00:00Z");
        assertThat(eval("toLong(${field})", text)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("toDouble(${field})", text)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("${field} = 2024-02-29T10:00:00Z", text).toString())
                .contains("Can't compare a string and a datetime");
        assertThat(eval("toLong(${field})", ValString.create("2024-02-29T10:00:00Z"))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("toDateTime(${field}) = 2024-02-29T10:00:00Z", ValString.create("2024-02-29T10:00:00Z")))
                .isEqualTo(ValBoolean.TRUE);
    }

    @Test
    void literalOfADayThatTheMonthDoesNotHave() {
        for (final String literal : new String[]{"2024-02-30T10:00:00", "2024-02-30T10:00:00Z"}) {
            assertThatThrownBy(() -> eval(literal, ValNull.INSTANCE))
                    .isInstanceOf(TokenException.class)
                    .hasMessageContaining("'" + literal + "' is not a date and time that there is");
        }
    }

    @ParameterizedTest
    @CsvSource({
            "2024-02-29T10:00:00Z,2024-02-29T10:00:00Z",
            "2023-12-31T24:00:00Z,2024-01-01T00:00:00Z",
            "2024-02-29T24:00:00Z,2024-03-01T00:00:00Z",
            "2024-03-01T00:00:00Z,2024-03-01T00:00:00Z",
            "2024-04-30T00:30:00+01:00,2024-04-29T23:30:00Z"})
    void dayThatTheMonthHas(final String text, final Instant expected) throws ParseException {
        assertThat(eval("toDateTime(${field})", ValString.create(text)))
                .isEqualTo(ValDateTime.create(expected.toEpochMilli()));
    }

    // Text in a field with no offset is cast in UTC unless the cast is given a time zone, and the parts of a date are
    // in the time zone of the query unless the function is given one.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "getHour(toDateTime(${field}))|10",
            "getHour(toDateTime(${field}, 'Europe/London'), 'Europe/London')|9",
            "getHour(toDateTime(${field}, 'UTC'), 'UTC')|9",
            "formatDate(toDateTime(${field}), 'HH')|10",
            "formatDate(toDateTime(${field}, 'Europe/London'), 'HH', 'Europe/London')|09",
            "formatDate(floorDay(toDateTime(${field})), 'yyyy-MM-dd HH')|2024-07-01 00",
            "dateDiff('hour', toDateTime(${field}), 2024-07-01T10:00:00Z)|1",
            "dateDiff('hour', toDateTime(${field}, 'Europe/London'), 2024-07-01T10:00:00Z, 'Europe/London')|2"})
    void textIsInUtcAndPartsAreInTheZoneOfTheQuery(final String expression, final String expected)
            throws ParseException {
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.LONDON, expression, ValString.create("2024-07-01T09:00:00")))
                .hasToString(expected);
    }

    // Text of a day written in the expression is midnight in the time zone of the query, as its author wrote it. In
    // a field it is data, which is in UTC unless the function is given a time zone.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "getDayOfMonth(toDate('2024-07-01'))|1",
            "toDateTime('2024-07-01')|2024-07-01T04:00:00.000Z",
            "toDate('2024-07-01')|2024-07-01",
            "toDateTime(toDate('2024-07-01'))|2024-07-01T04:00:00.000Z",
            "toDateTime(toDate('2024-07-01'), 'UTC')|2024-07-01T00:00:00.000Z",
            // A day is its midnight in the time zone of the query, as it is for every date function.
            "parseDate(toDate('2024-07-01'))|2024-07-01T04:00:00.000Z",
            "parseDate(toDate(${field}))|2024-07-01T04:00:00.000Z",
            "parseDate(toDate(${field}), 'yyyy-MM-dd', 'UTC')|2024-07-01T00:00:00.000Z",
            "toDate(${field})|2024-07-01",
            "parseDate('2024-07-01')|2024-07-01T04:00:00.000Z",
            "formatDate(floorDay(toDate('2024-07-01')), 'yyyy-MM-dd')|2024-07-01",
            "getDayOfMonth(toDateTime(${field}))|30",
            "getDayOfMonth(toDateTime(${field}, 'America/New_York'), 'America/New_York')|1",
            "getDayOfMonth(toDateTime(${field}, 'Asia/Tokyo'), 'Asia/Tokyo')|1",
            "formatDate(floorDay(toDateTime(${field})), 'yyyy-MM-dd')|2024-06-30",
            "toDateTime(${field})|2024-07-01T00:00:00.000Z",
            "parseDate(${field})|2024-07-01T00:00:00.000Z",
            "parseDate(${field}, 'yyyy-MM-dd')|2024-07-01T00:00:00.000Z",
            "parseDate(${field}, 'yyyy-MM-dd', 'America/New_York')|2024-07-01T04:00:00.000Z"})
    void dayWrittenIsInTheZoneOfTheQueryAndDataInUtc(final String expression, final String expected)
            throws ParseException {
        final ExpressionContext newYork = ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder()
                        .timeZone(UserTimeZone.builder().use(Use.ID).id("America/New_York").build())
                        .build())
                .build();
        assertThat(DateFunctionTestUtil.eval(newYork, expression, ValString.create("2024-07-01")))
                .hasToString(expected);
    }

    // A pattern with a part of a millisecond keeps it, as a date is held to the nanosecond.
    @Test
    void patternsToTheNanosecond() throws ParseException {
        final ValString text = ValString.create("2024-07-01T09:00:00.123456789Z");
        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON,
                "parseDate(${field}, \"yyyy-MM-dd'T'HH:mm:ss.SSSSSSSSSX\")", text))
                .hasToString("2024-07-01T09:00:00.123456789Z");
        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON,
                "formatDate(toDateTime(${field}), \"HH:mm:ss.SSSSSSSSS'Z'\")", text))
                .hasToString("09:00:00.123456789Z");
    }

    @Test
    void noTimeZoneIsNeeded() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.UNKNOWN_ZONE, "toDateTime(${field})", ValString.create("2024-01-01T00:00:00Z")))
                .isEqualTo(ValDateTime.create(1704067200000L));
        // Text with no offset is in UTC, so needs no time zone either.
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.UNKNOWN_ZONE, "toDateTime(${field})", ValString.create("2024-01-01T00:00:00")))
                .isEqualTo(ValDateTime.create(1704067200000L));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "2024-07-01T09:00:00Z|2024-07-01T09:00:00Z|2024-07-01T09:00:00Z",
            "2024-07-01T09:00:00+02:00|2024-07-01T07:00:00Z|2024-07-01T07:00:00Z",
            // With no offset, text written in the expression is in the zone of the query, an hour ahead of UTC in
            // July, and text in a field is data, which is in UTC if it doesn't say.
            "2024-07-01T09:00:00|2024-07-01T08:00:00Z|2024-07-01T09:00:00Z",
            "2024-07-01|2024-06-30T23:00:00Z|2024-07-01T00:00:00Z",
            " 2024-07-01T09:00:00.123456789z |2024-07-01T09:00:00.123456789Z|2024-07-01T09:00:00.123456789Z"})
    void texts(final String text, final Instant written, final Instant inField) throws ParseException {
        assertThat(eval("toDateTime('" + text + "')")).isEqualTo(ValDateTime.create(written));
        assertThat(eval("toDateTime(${field})", ValString.create(text))).isEqualTo(ValDateTime.create(inField));
    }

    // Text with an offset needs no time zone, and nor does text with none in a field, which is in UTC.
    @Test
    void zoneGiven() throws ParseException {
        assertThat(eval("toDateTime(${field}, 'America/New_York')", ValString.create("2024-07-01T09:00:00")))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-07-01T13:00:00Z")));
        assertThat(eval("toDateTime('2024-07-01T09:00:00', 'America/New_York')"))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-07-01T13:00:00Z")));
        assertThat(eval("toDateTime(${field}, 'America/New_York')", ValString.create("2024-07-01T09:00:00Z")))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-07-01T09:00:00Z")));
        assertThatThrownBy(() -> eval("toDateTime('2024-07-01T09:00:00', 'Mars/Base')"))
                .isInstanceOf(TokenException.class);
    }

    @Test
    void otherTypes() throws ParseException {
        final ValDateTime date = ValDateTime.create(1719824400000L);
        assertThat(eval("toDateTime(${field})", date)).isEqualTo(date);
        // A day is its midnight in the time zone of the query.
        assertThat(eval("toDateTime(${field})", ValDate.create(LocalDate.of(2024, 7, 1))))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-06-30T23:00:00Z")));
        assertThat(eval("toDateTime(${field})", ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("toDateTime(${field})", ValString.create(""))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("toDateTime(${field})", ValString.create("soon"))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("toDateTime(${field})", ValString.create("1719824400000"))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("toDateTime(${field})", ValErr.create("bad"))).isEqualTo(ValErr.create("bad"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "toDateTime(toLong(${field}))|A long is not a datetime. Use fromEpoch(x, 'ms')",
            "toDateTime(power(10, 300))|A double is not a datetime",
            "toDateTime(isNull(1))|A boolean can't be cast to a datetime"})
    void errors(final String expression, final String message) throws ParseException {
        final Val val = eval(expression, ValString.create("1719824400000"));
        assertThat(val.type()).as(val.toString()).isEqualTo(Type.ERR);
        assertThat(val.toString()).contains(message);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "toDateTime(1h)|A duration can't be cast to a datetime",
            "toDateTime(1d)|A period can't be cast to a datetime",
            "toDateTime(1719824400000)|A long is not a datetime. Use fromEpoch(x, 'ms')",
            "toDateTime('1719824400000')|'1719824400000' can't be read as a datetime",
            "toDateTime('')|'' can't be read as a datetime",
            "toDateTime('soon')|'soon' can't be read as a datetime"})
    void mistakesThatAreReportedWhenTheExpressionIsParsed(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // Text written in the expression that is a datetime in UTC, but out of range in the time zone of the query,
    // says so.
    @Test
    void writtenTextOutOfRangeInTheZoneOfTheQuery() {
        final ExpressionContext newYork = ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder()
                        .timeZone(UserTimeZone.builder().use(Use.ID).id("America/New_York").build())
                        .build())
                .build();
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(
                newYork, "toDateTime('9999-12-31T23:30:00')", ValNull.INSTANCE))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("'9999-12-31T23:30:00' is not in the years 1 to 9999");
    }

    // In a query whose time zone is Europe/London.
    private static Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field);
    }

    private static Val eval(final String expression) throws ParseException {
        return eval(expression, ValNull.INSTANCE);
    }
}
