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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.ParseException;
import java.time.Duration;
import java.time.Period;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestToDuration {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "toDuration('1h30m')|5400000",
            "toDuration('PT1H')|3600000",
            "toDuration(90m)|5400000",
            "toDuration('PT1M')|60000",
            "toDuration('1m')|60000",
            "toDuration(' PT1H ')|3600000",
            "toDuration('-PT1H')|-3600000",
            "toDuration(' 1h30m ')|5400000",
            "toDuration('-1h30m')|-5400000",
            "toDuration('16h48m')|60480000",
            "toDuration(1d)|86400000"})
    void durations(final String expression, final long expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDuration.create(expected));
    }

    // Text is read to the nanosecond.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "toDuration('1500us')|PT0.0015S",
            "toDuration('-1ns')|PT-0.000000001S",
            "toDuration('PT0.000000001S')|PT0.000000001S"})
    void durationsToTheNanosecond(final String expression, final String expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDuration.create(Duration.parse(expected)));
    }

    // Text that isn't a duration is null, as a number is: one is made a duration by multiplying it by a unit.
    @ParameterizedTest
    @ValueSource(strings = {"", "soon", "-5", "1E3", "2.0", "1 h", "P1M", "P1Y", "100MS", "99999999999999999999"})
    void nulls(final String text) throws ParseException {
        assertThat(eval("toDuration(${field})")).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("toDuration(${field})", ValString.create(text))).isEqualTo(ValNull.INSTANCE);
    }

    // A period has no fixed length, so nothing makes a duration of one, of days or of months.
    @ParameterizedTest
    @ValueSource(strings = {"P1D", "P1W", "P1M", "P1Y"})
    void periodsAreRefused(final String period) throws ParseException {
        final Val val = eval("toDuration(${field})", ValPeriod.create(Period.parse(period)));
        assertThat(val).isEqualTo(ValErr.create("A period has no fixed length, so can't be made a duration: P1D is "
                                                + "a day of the calendar. Write a duration, as in 24h or 1d"));
        assertThatThrownBy(() -> eval("toDuration(" + period + ")"))
                .hasMessageContaining("A period has no fixed length");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "toDuration(isNull(1))|A boolean can't be cast to a duration",
            "toDuration(toLong(${field}))|A long is not a duration. Multiply it by a unit, as in x * 1ms"})
    void errors(final String expression, final String message) throws ParseException {
        final Val val = eval(expression, ValString.create("5"));
        assertThat(val.type()).as(val.toString()).isEqualTo(Type.ERR);
        assertThat(val.toString()).contains(message);
    }

    @Test
    void numbersThatAreNotFinite() throws ParseException {
        for (final double number : new double[]{Double.POSITIVE_INFINITY, Double.NaN, 1e300, -1e300}) {
            // Only text is parsed.
            assertThat(eval("parseDuration(${field})", ValDouble.create(number)))
                    .isEqualTo(ValErr.create("parseDuration() takes text, but is given a double"));
            assertThat(eval("toDuration(${field})", ValDouble.create(number)))
                    .isEqualTo(ValErr.create("A double is not a duration. Multiply it by a unit, as in x * 1ms"));
        }
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "toDuration(datetime('2024-01-01T00:00:00Z'))|A datetime can't be cast to a duration",
            "toDuration(1000)|A long is not a duration. Multiply it by a unit, as in x * 1ms",
            "toDuration('-5')|'-5' is a number with no unit, so is not a duration",
            "toDuration('')|'' can't be read as a duration",
            "toDuration(P1M)|A period has no fixed length, so can't be made a duration",
            "toDuration('P1M')|'P1M' has a date part, so is a period and not a duration",
            "toDuration(' -1 M ')|'-1 M' has a space in it",
            "toDuration('1.5h')|'1.5h' has a fraction. The number of each unit is whole, as in 1h30m",
            "toDuration('100MS')|'100MS' has a unit in upper case",
            "toDuration('99999999999999999999h')|is out of range",
            "toDuration('P1Y')|a period is read by parsePeriod()"})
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
