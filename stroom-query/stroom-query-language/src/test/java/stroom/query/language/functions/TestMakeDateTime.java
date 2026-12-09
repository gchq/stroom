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
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestMakeDateTime {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "makeDateTime(2024, 7, 1)|2024-06-30T23:00:00Z",
            "makeDateTime(2024, 7, 1, 9)|2024-07-01T08:00:00Z",
            "makeDateTime(2024, 7, 1, 9, 30, 15, 250)|2024-07-01T08:30:15.250Z",
            // Zones.
            "makeDateTime(2024, 7, 1, 'America/New_York')|2024-07-01T04:00:00Z",
            "makeDateTime(2024, 7, 1, 9, 30, 'America/New_York')|2024-07-01T13:30:00Z",
            "makeDateTime(2024, 7, 1, '+02')|2024-06-30T22:00:00Z",
            "makeDateTime(2024, 7, 1, '-05:00')|2024-07-01T05:00:00Z",
            "makeDateTime(2024, 7, 1, 9, '+0400')|2024-07-01T05:00:00Z",
            "makeDateTime(2024, 7, 1, 9, 30, 15, 250, 'America/New_York')|2024-07-01T13:30:15.250Z",
            // 01:30 doesn't happen on 31 March, so it moves forward to 02:30.
            "makeDateTime(2024, 3, 31, 1, 30)|2024-03-31T01:30:00Z",
            // 01:30 happens twice on 27 October, and the first is used.
            "makeDateTime(2024, 10, 27, 1, 30)|2024-10-27T00:30:00Z"})
    void dates(final String expression, final Instant expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDateTime.create(expected.toEpochMilli()));
    }

    @Test
    void fields() throws ParseException {
        assertThat(eval("makeDateTime(2024, ${field}, 1)", ValLong.create(7)))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-06-30T23:00:00Z").toEpochMilli()));
        assertThat(eval("makeDateTime(2024, 7, 1, 0, 0, 0, 0, ${field})", ValString.create("UTC")))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-07-01T00:00:00Z").toEpochMilli()));
        assertThat(eval("makeDateTime(2024, ${field}, 1)", ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "makeDateTime(2024, 7, 1, param('p'))|America/New_York|2024-07-01T04:00:00Z",
            "makeDateTime(2024, 7, 1, param('p'))|+02|2024-06-30T22:00:00Z",
            // A query parameter is text, so a part is cast.
            "makeDateTime(2024, 7, 1, toLong(param('p')))|9|2024-07-01T08:00:00Z",
            "makeDateTime(2024, 7, toLong(param('p')))|2|2024-07-01T23:00:00Z",
            "makeDateTime(2024, 7, 1, 0, 0, 0, 0, param('p'))|UTC|2024-07-01T00:00:00Z"})
    void queryParameters(final String expression, final String param, final Instant expected) throws ParseException {
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.LONDON, expression, Map.of("p", param), ValNull.INSTANCE))
                .isEqualTo(ValDateTime.create(expected.toEpochMilli()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "makeDateTime(2024, 7, 1, param('p'))|BST|Unknown time zone 'BST'",
            // A query parameter is text, so is refused as the day.
            "makeDateTime(2024, 7, param('p'))|UTC|makeDateTime() takes a long as its 3rd argument, but is given a "
            + "string",
            "makeDateTime(2024, 7, 1, param('p'))|9|The hour is text, not a whole number. Cast it, as in toLong(x)"})
    void queryParametersThatCantBeUsed(final String expression,
                                       final String param,
                                       final String message) throws ParseException {
        assertRefusedOrError(() -> DateFunctionTestUtil.eval(
                DateFunctionTestUtil.LONDON, expression, Map.of("p", param), ValNull.INSTANCE), message);
    }

    // Blank text is text, which is not a number, a duration or a name of a unit.
    @ParameterizedTest
    @ValueSource(strings = {
            "makeDateTime(2024, '', 1)", "makeDate(2024, '', 1)", "makePeriod(1, ' ', 0)", "ago('')",
            "dateDiff('', 2024-01-01T00:00:00Z, day())", "dateTimeDiff('', 2024-01-01T00:00:00Z, day())",
            "datePart(2024-01-01T00:00:00Z, '')", "fromEpoch(1, '')", "toEpoch(2024-01-01T00:00:00Z, '')"})
    void blanksAreRefused(final String expression) {
        assertThatThrownBy(() -> eval(expression)).isInstanceOf(TokenException.class);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "makeDateTime(2023, 2, 29)|February 29",
            "makeDateTime(2024, 20 - 7, 1)|MonthOfYear",
            "makeDateTime(9999 + 1, 1, 1)|The datetime +10000-01-01T00:00:00Z is not in the years 1 to 9999",
            "makeDateTime(2024, ${field}, 1)|The month '1.5' is not a whole number"})
    void errors(final String expression, final String message) throws ParseException {
        final Val val = eval(expression, ValDouble.create(1.5));
        assertThat(val.type()).as(val.toString()).isEqualTo(Type.ERR);
        assertThat(val.toString()).contains(message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "makeDateTime(2024, 13, 1)|MonthOfYear",
            "makeDateTime(2024, 1, 1, 24)|HourOfDay",
            "makeDateTime(2024, 1, 1, 0, 0, 0, 1000)|MilliOfSecond",
            "makeDateTime(2024, 1.5, 1)|makeDateTime() takes a long as its 2nd argument, but is given a double",
            "makeDateTime(2024, 1, 1, 9h)|makeDateTime() takes a long or a string as its 4th argument, but is given a "
            + "duration",
            "makeDateTime(2024, 1, 1, 'Mars/Base')|Unknown time zone 'Mars/Base'",
            "makeDateTime(2024, 7, 'Europe/London')|makeDateTime() takes a long as its 3rd argument, but is given a "
            + "string. Cast it, as in toLong(x)",
            "makeDateTime(2024, 7, '-1')|makeDateTime() takes a long as its 3rd argument, but is given a string",
            "makeDateTime(2024, 1, 1d)|makeDateTime() takes a long as its 3rd argument, but is given a period",
            "makeDateTime(2024, '2h', 1)|makeDateTime() takes a long as its 2nd argument, but is given a string",
            // Text is only read as a number by a cast.
            "makeDateTime('2024', '7', '1')|makeDateTime() takes a long as its 1st argument, but is given a string",
            "makeDateTime(2024, 7, 1, '9')|The hour is text, not a whole number. Cast it, as in toLong(x)",
            "makeDateTime(2024, 1)|Invalid number of parameters",
            "makeDateTime(10000, 1, 1)|The year 10000 is not in the years 1 to 9999",
            "makeDateTime(0, 1, 1)|The year 0 is not in the years 1 to 9999"})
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
}
