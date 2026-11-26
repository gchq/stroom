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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestToDate {

    @ParameterizedTest
    @ValueSource(strings = {"2024-02-30T10:00:00", "2023-02-29T10:00:00Z", "2024-04-31T00:00:00+01:00",
            "2024-04-31T24:00:00Z", "2024-02-30"})
    void dayThatTheMonthDoesNotHave(final String text) throws ParseException {
        for (final String function : new String[]{"toDate", "getDayOfMonth", "formatDate"}) {
            assertThat(eval(function + "(${field})", ValString.create(text)))
                    .isEqualTo(ValErr.create("'" + text + "' is not a date"));
        }
        assertThat(eval("floorDay(${field})", ValString.create(text))).isEqualTo(ValNull.INSTANCE);
        assertThatThrownBy(() -> eval("floor(2024-07-01T00:00:00Z, 1d, '" + text + "')", ValNull.INSTANCE))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("Invalid date");
    }

    @Test
    void textUsedAsANumberWithADayThatTheMonthDoesNotHave() throws ParseException {
        final Val text = ValString.create("2024-02-30T10:00:00Z");
        assertThat(eval("toLong(${field})", text).type()).isEqualTo(Type.ERR);
        assertThat(eval("toDouble(${field})", text).type()).isEqualTo(Type.ERR);
        assertThat(eval("${field} = 2024-02-29T10:00:00Z", text)).isEqualTo(ValBoolean.FALSE);
        assertThat(eval("toLong(${field})", ValString.create("2024-02-29T10:00:00Z")))
                .isEqualTo(ValLong.create(1_709_200_800_000L));
        assertThat(eval("${field} = 2024-02-29T10:00:00Z", ValString.create("2024-02-29T10:00:00Z")))
                .isEqualTo(ValBoolean.TRUE);
    }

    @Test
    void literalOfADayThatTheMonthDoesNotHave() {
        for (final String literal : new String[]{"2024-02-30T10:00:00", "2024-02-30T10:00:00Z"}) {
            assertThatThrownBy(() -> eval(literal, ValNull.INSTANCE))
                    .isInstanceOf(TokenException.class)
                    .hasMessageContaining("Invalid date 'FEBRUARY 30'");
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
        assertThat(eval("toDate(${field})", ValString.create(text)))
                .isEqualTo(ValDateTime.create(expected.toEpochMilli()));
    }

    // Text in a field with no offset is in UTC unless the function is given a time zone, and the parts of a date are
    // in the time zone of the query unless it is given one.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "getHour(${field})|10",
            "getHour(${field}, 'Europe/London')|9",
            "getHour(${field}, 'UTC')|9",
            "formatDate(${field}, 'HH')|10",
            "formatDate(${field}, 'HH', 'Europe/London')|09",
            "formatDate(floorDay(${field}), 'yyyy-MM-dd HH')|2024-07-01 00",
            "dateDiff('hour', ${field}, 2024-07-01T10:00:00Z)|1",
            "dateDiff('hour', ${field}, 2024-07-01T10:00:00Z, 'Europe/London')|2"})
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
            "getDayOfMonth('2024-07-01')|1",
            "toDate('2024-07-01')|2024-07-01T04:00:00.000Z",
            "parseDate('2024-07-01')|2024-07-01T04:00:00.000Z",
            "formatDate(floorDay('2024-07-01'), 'yyyy-MM-dd')|2024-07-01",
            "getDayOfMonth(${field})|30",
            "getDayOfMonth(${field}, 'America/New_York')|1",
            "getDayOfMonth(${field}, 'Asia/Tokyo')|1",
            "formatDate(floorDay(${field}), 'yyyy-MM-dd')|2024-06-30",
            "toDate(${field})|2024-07-01T00:00:00.000Z",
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
                "formatDate(toDate(${field}), \"HH:mm:ss.SSSSSSSSS'Z'\")", text))
                .hasToString("09:00:00.123456789Z");
    }

    @Test
    void noTimeZoneIsNeeded() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.UNKNOWN_ZONE, "toDate(${field})", ValString.create("2024-01-01T00:00:00Z")))
                .isEqualTo(ValDateTime.create(1704067200000L));
        // Text with no offset is in UTC, so needs no time zone either.
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.UNKNOWN_ZONE, "toDate(${field})", ValString.create("2024-01-01T00:00:00")))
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
            "1719824400000|2024-07-01T09:00:00Z|2024-07-01T09:00:00Z"})
    void texts(final String text, final Instant written, final Instant inField) throws ParseException {
        assertThat(eval("toDate('" + text + "')")).isEqualTo(ValDateTime.create(written));
        assertThat(eval("toDate(${field})", ValString.create(text))).isEqualTo(ValDateTime.create(inField));
    }

    @Test
    void otherTypes() throws ParseException {
        final ValDateTime date = ValDateTime.create(1719824400000L);
        assertThat(eval("toDate(${field})", ValLong.create(1719824400000L))).isEqualTo(date);
        assertThat(eval("toDate(${field})", date)).isEqualTo(date);
        assertThat(eval("toDate(${field})", ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("toDate(${field})", ValString.create(""))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("toDate(${field})", ValErr.create("bad"))).isEqualTo(ValErr.create("bad"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "toDate(${field})|'soon' is not a date",
            "toDate(power(10, 300))|A double is not a date",
            "toDate(isNull(1))|A boolean is not a date"})
    void errors(final String expression, final String message) throws ParseException {
        final Val val = eval(expression, ValString.create("soon"));
        assertThat(val.type()).as(val.toString()).isEqualTo(Type.ERR);
        assertThat(val.toString()).contains(message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "toDate(1h)|A duration is not a date",
            "toDate(1d)|A period is not a date"})
    void mistakesThatAreReportedWhenTheExpressionIsParsed(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // In a query whose time zone is Europe/London.
    private static Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field);
    }

    private static Val eval(final String expression) throws ParseException {
        return eval(expression, ValNull.INSTANCE);
    }
}
