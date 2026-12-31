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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingSupplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.ParseException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDatePart {

    // An hour ahead of UTC in July, so this is 00:30 on Monday 1 July in London.
    private static final String TIME = "datetime('2024-06-30T23:30:45.678Z')";

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "getYear|year|2024|2024",
            "getQuarter|quarter|3|2",
            "getMonth|month|7|6",
            "getDayOfMonth|dayOfMonth|1|30",
            "getDayOfWeek|dayOfWeek|1|7",
            "getDayOfYear|dayOfYear|183|182",
            "getWeekOfYear|weekOfYear|27|26",
            "getWeekBasedYear|weekBasedYear|2024|2024",
            "getHour|hour|0|23",
            "getMinute|minute|30|30",
            "getSecond|second|45|45",
            "getMillisecond|millisecond|678|678"})
    void parts(final String function, final String part, final int london, final int utc) throws ParseException {
        assertThat(eval(function + "(" + TIME + ")")).isEqualTo(ValInteger.create(london));
        assertThat(eval(function + "(" + TIME + ", 'UTC')")).isEqualTo(ValInteger.create(utc));
        assertThat(eval(function + "(" + TIME + ", ${field})", ValString.create("UTC")))
                .isEqualTo(ValInteger.create(utc));
        assertThat(eval("datePart(" + TIME + ", '" + part + "')")).isEqualTo(ValInteger.create(london));
        assertThat(eval("datePart(" + TIME + ", '" + part + "', 'UTC')")).isEqualTo(ValInteger.create(utc));
        assertThat(eval("datePart(" + TIME + ", ${field}, 'UTC')", ValString.create(part)))
                .isEqualTo(ValInteger.create(utc));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // The week belongs to the year that most of it is in.
            "2024-12-30T12:00:00Z|1|2025",
            "2021-01-03T12:00:00Z|53|2020"})
    void weeks(final String time, final int week, final int year) throws ParseException {
        assertThat(eval("getWeekOfYear(datetime('" + time + "'))")).isEqualTo(ValInteger.create(week));
        assertThat(eval("getWeekBasedYear(datetime('" + time + "'))")).isEqualTo(ValInteger.create(year));
    }

    // Text is only read as a date by a cast, which reads data with no offset in UTC.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "2024-06-30T23:30:00Z|7",
            "2024-07-01T00:30:00|7",
            "2024-06-30T23:30:00+02:00|6"})
    void text(final String text, final int expected) throws ParseException {
        assertThat(eval("getMonth(toDateTime(${field}))", ValString.create(text)))
                .isEqualTo(ValInteger.create(expected));
        assertThat(eval("getMonth(${field})", ValString.create(text)))
                .isEqualTo(ValErr.create("Text is not a date. Cast it, as in toDateTime(x)"));
    }

    // A number is made a date by a function that says its unit.
    @Test
    void numbers() throws ParseException {
        assertThat(eval("getMonth(fromEpoch(${field}, 'ms'))", ValLong.create(1719790200000L)))
                .isEqualTo(ValInteger.create(7));
        assertThat(eval("getMonth(${field})", ValLong.create(1719790200000L)).toString())
                .contains("A long is not a date. Make a number a datetime with its unit, as in fromEpoch(x, 'ms')");
        assertThatThrownBy(() -> eval("getMonth(1719790200000)"))
                .hasMessageContaining("getMonth() takes a date or a datetime, but is given a long");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "getYear(${field})", "datePart(${field}, 'year')", "datePart(datetime('2024-01-01T00:00:00Z'), ${field})"})
    void nullsAndErrorsAreKept(final String expression) throws ParseException {
        assertThat(eval(expression, ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        // Blank text is text, and not null.
        assertThat(eval(expression, ValString.create(" ")).type()).isEqualTo(Type.ERR);
        assertThat(eval(expression, ValErr.create("bad"))).isEqualTo(ValErr.create("bad"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "getYear(${field})|Text is not a date. Cast it, as in toDateTime(x)",
            "getYear(power(10, 300))|getYear() takes a date or a datetime, but is given a double. Make a number a "
            + "datetime with its unit, as in fromEpoch(x, 'ms')",
            "datePart(datetime('2024-01-01T00:00:00Z'), ${field})|Unknown part of a date 'soon'. Use one of year, "
                + "quarter",
            "getYear(datetime('2024-01-01T00:00:00Z'), ${field})|Unknown time zone 'soon'"})
    void errors(final String expression, final String message) {
        assertRefusedOrError(() -> eval(expression, ValString.create("soon")), message);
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

    @ParameterizedTest
    @CsvSource({"' '", "''"})
    void blankZoneIsAnError(final String zone) throws ParseException {
        assertThat(eval("getYear(datetime('2024-01-01T00:00:00Z'), ${field})", ValString.create(zone)).toString())
                .contains("There is no time zone");
        // A null time zone gives null, as a function given a null does.
        assertThat(eval("getYear(datetime('2024-01-01T00:00:00Z'), ${field})", ValNull.INSTANCE))
                .isEqualTo(ValNull.INSTANCE);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "datePart(${field}, 'Year')|Unknown part of a date 'Year'",
            "getYear(${field}, 'Mars/Base')|Unknown time zone 'Mars/Base'",
            "getYear(${field}, '')|There is no time zone",
            "datePart(${field}, 'year', 'Mars/Base')|Unknown time zone 'Mars/Base'",
            "getYear(1h)|getYear() takes a date or a datetime, but is given a duration",
            "getYear(P1M)|getYear() takes a date or a datetime, but is given a period"})
    void mistakesThatAreReportedWhenTheExpressionIsParsed(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression)).hasMessageContaining(message);
    }

    // In a query whose time zone is Europe/London.
    private static Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field);
    }

    private static Val eval(final String expression) throws ParseException {
        return eval(expression, ValNull.INSTANCE);
    }
}
