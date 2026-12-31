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
import stroom.query.language.functions.ref.KryoDataReader;
import stroom.query.language.functions.ref.KryoDataWriter;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;
import stroom.query.language.types.TextReader;

import com.esotericsoftware.kryo.io.ByteBufferInput;
import com.esotericsoftware.kryo.io.ByteBufferOutput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.text.ParseException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The arithmetic and comparison of dates, durations and periods, as it is written in expressions.
class TestDateArithmetic {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // Periods are added on the local line. The clocks go forward on 31 March and back on 27 October 2024.
            "datetime('2024-03-30T12:00:00Z') + P1D|2024-03-31T11:00:00.000Z",
            "datetime('2024-03-30T12:00:00Z') + 24h|2024-03-31T12:00:00.000Z",
            "datetime('2024-10-26T12:00:00+01:00') + P1W|2024-11-02T12:00:00.000Z",
            "datetime('2024-01-31T09:00:00Z') + P1M|2024-02-29T09:00:00.000Z",
            "datetime('2024-02-29T09:00:00Z') + P1Y|2025-02-28T09:00:00.000Z",
            "P1M + datetime('2024-01-31T09:00:00Z')|2024-02-29T09:00:00.000Z",
            "datetime('2024-03-31T09:00:00+01:00') - P1M|2024-02-29T09:00:00.000Z",
            "datetime('2024-03-31T12:00:00+01:00') - P1D|2024-03-30T12:00:00.000Z",
            // 01:30 doesn't happen on 31 March, so it moves forward by the hour that is skipped.
            "datetime('2024-03-30T01:30:00Z') + P1D|2024-03-31T01:30:00.000Z",
            // Left to right.
            "datetime('2024-01-30T09:00:00Z') + P1M + P1D|2024-03-01T09:00:00.000Z",
            "datetime('2024-01-30T09:00:00Z') + P1D + P1M|2024-02-29T09:00:00.000Z",
            "datetime('2024-01-31T09:00:00Z') + 2 * P1M|2024-03-31T08:00:00.000Z",
            "datetime('2024-01-31T09:00:00Z') + P1M + 2h|2024-02-29T11:00:00.000Z",
            // Durations.
            "datetime('2024-01-01T00:00:00Z') + 90m|2024-01-01T01:30:00.000Z",
            "90m + datetime('2024-01-01T00:00:00Z')|2024-01-01T01:30:00.000Z",
            "datetime('2024-01-01T00:00:00Z') - 90m|2023-12-31T22:30:00.000Z",
            "sum(datetime('2024-03-30T12:00:00Z'), P1D)|2024-03-31T11:00:00.000Z"})
    void datesWithAmounts(final String expression, final String expected) throws ParseException {
        assertThat(eval(expression))
                .isEqualTo(ValDateTime.create(DateUtil.parseNormalDateTimeString(expected)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "datetime('2024-01-02T00:00:00Z') - datetime('2024-01-01T12:00:00Z')|43200000",
            "datetime('2024-01-01T12:00:00Z') - datetime('2024-01-02T00:00:00Z')|-43200000",
            "1h + 30m|5400000",
            "1h - 30m|1800000",
            "1h * 1.5|5400000",
            "3 * 20m|3600000",
            "1h / 4|900000",
            "-(1h)|-3600000",
            "parseDuration('1m1s')|61000",
            "parseDuration('-12h')|-43200000",
            "parseDuration('1d2h30m')|95400000",
            "max(1h, 25m)|3600000",
            "min(1h, 25m)|1500000",
            "max(1d, 1w)|604800000",
            "average(1h, 2h)|5400000",
            "average(1d, 3d)|172800000",
            "stDev(1h, 3h)|3600000",
            "stDev(1d, 3d)|86400000",
            "stDev(3h, 1h)|3600000",
            "stDev(2h, 0)|3600000",
            // Too many milliseconds for a double to be exact.
            "315537897599999ms % 10ms|9",
            "100m % 1h|2400000",
            "-100m % 1h|-2400000",
            "100m % 1h % 25m|900000",
            "floor(average(90m, 100m), 1h)|3600000"})
    void durations(final String expression, final long expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDuration.create(expected));
    }

    // Durations are worked out to the nanosecond, as a part of a millisecond is no longer rounded away.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "10ms / 3|PT0.003333333S",
            "average(1ms, 2ms)|PT0.0015S",
            "stDev(1h, 5400000, 2h)|PT24M29.69384567S",
            "-500us|PT-0.0005S",
            "-(1500us)|PT-0.0015S",
            "negate(1500us)|PT-0.0015S",
            "1500us + 1500us|PT0.003S",
            "-1500us * 1|PT-0.0015S",
            "1500us * 1.5|PT0.00225S",
            "1500us % 1ms|PT0.0005S",
            "-1500us % 1ms|PT-0.0005S",
            "10ms / 4|PT0.0025S",
            "1ns - 2ns|PT-0.000000001S",
            // A whole double too large for a long is read exactly.
            "1ns * 1e19|PT10000000000S",
            "(1ns * 1e19) / 1e19|PT0.000000001S",
            "datetime('2024-07-01T00:00:00.000000500Z') - datetime('2024-07-01T00:00:00Z')|PT0.0000005S"})
    void durationsToTheNanosecond(final String expression, final String expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDuration.create(Duration.parse(expected)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "datetime('2024-07-01T00:00:00Z') + 500us|2024-07-01T00:00:00.000500Z",
            "datetime('2024-07-01T00:00:00Z') - 1ns|2024-06-30T23:59:59.999999999Z",
            "datetime('2024-07-01T00:00:00.000000500Z') + P1M|2024-08-01T00:00:00.000000500Z",
            "datetime('2024-07-01T00:00:00.000000500Z') + P1D|2024-07-02T00:00:00.000000500Z"})
    void datesToTheNanosecond(final String expression, final Instant expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDateTime.create(expected));
    }

    // Text is only read as another type by a cast, and the types that an operator or function doesn't take are
    // refused when the expression is parsed.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "formatISODuration(P1D)|formatISODuration() takes a duration, but is given a period",
            "parseDuration(P1D)|parseDuration() takes a string, but is given a period. Cast it, as in toString(x)",
            "parseDuration(61s)|parseDuration() takes a string, but is given a duration. Cast it, as in toString(x)",
            "parseISODuration(90m)|parseISODuration() takes a string, but is given a duration. Cast it, as in "
            + "toString(x)",
            "datetime('2024-01-01T00:00:00Z') * 2|'*' takes a number, a duration or a period as its 1st argument, "
                + "but is given a "
            + "datetime",
            "datetime('2024-01-01T00:00:00Z') / 1h|'/' takes a number or a duration as its 1st argument, but is "
                + "given a datetime",
            "datetime('2024-01-01T00:00:00Z') / P1D|'/' takes a number or a duration as its 1st argument, but is "
                + "given a datetime",
            "datetime('2024-01-01T00:00:00Z') / 0|'/' takes a number or a duration as its 1st argument, but is given "
                + "a datetime",
            "2 / datetime('2024-01-01T00:00:00Z')|'/' takes a number or a duration as its 2nd argument, but is given "
                + "a datetime",
            "datetime('2024-01-01T00:00:00Z') / datetime('2024-01-01T00:00:00Z')|'/' takes a number or a duration as "
                + "its 1st argument, but is "
            + "given a datetime",
            "P1M / 2|'/' takes a number or a duration as its 1st argument, but is given a period",
            "P1D / 2|'/' takes a number or a duration as its 1st argument, but is given a period",
            "P1Y / P1M|'/' takes a number or a duration as its 1st argument, but is given a period",
            "5 % P1M|'%' takes a number or a duration as its 2nd argument, but is given a period",
            "P1M % 5|'%' takes a number or a duration as its 1st argument, but is given a period",
            "P1M % 1h|'%' takes a number or a duration as its 1st argument, but is given a period",
            "1h % P1M|'%' takes a number or a duration as its 2nd argument, but is given a period",
            "round(P1D)|A period is not rounded, as it has no fixed length",
            "formatDuration(P1M)|formatDuration() takes a duration, but is given a period",
            "formatISODuration(P1Y)|formatISODuration() takes a duration, but is given a period",
            "parseISODuration(P1M)|parseISODuration() takes a string, but is given a period. Cast it, as in "
                + "toString(x)",
            "P1D - 'soon'|'-' takes a number, a date, a datetime, a duration or a period as its 2nd argument, but is "
            + "given a string. Cast it, as in toDouble(x)",
            "'5' * P1D|'*' takes a number, a duration or a period as its 1st argument, but is given a string. Cast it, "
            + "as in toDouble(x)",
            "1h / '2'|'/' takes a number or a duration as its 2nd argument, but is given a string. Cast it, as in "
            + "toDouble(x)",
            "1h % '2'|'%' takes a number or a duration as its 2nd argument, but is given a string. Cast it, as in "
            + "toDouble(x)",
            "datetime('2024-01-01T00:00:00Z') / 1000|'/' takes a number or a duration as its 1st argument, but is "
                + "given a datetime",
            "P1D / 1h|'/' takes a number or a duration as its 1st argument, but is given a period",
            "36h / P1D|'/' takes a number or a duration as its 2nd argument, but is given a period",
            "1h % datetime('2024-01-01T00:00:00Z')|'%' takes a number or a duration as its 2nd argument, but is "
                + "given a datetime",
            "datetime('1970-01-01T01:40:00Z') % 1h|'%' takes a number or a duration as its 1st argument, but is "
                + "given a datetime",
            "25h % P1D|'%' takes a number or a duration as its 2nd argument, but is given a period",
            "P3D % P2D|'%' takes a number or a duration as its 1st argument, but is given a period",
            "datetime('2024-01-01T00:00:00Z') ^ 2|'^' takes a number as its 1st argument, but is given a datetime",
            "1h ^ 2|'^' takes a number as its 1st argument, but is given a duration",
            "P1D ^ 2|'^' takes a number as its 1st argument, but is given a period",
            "power(2, P1D)|power() takes a number as its 2nd argument, but is given a period"})
    void refusedForTheirTypes(final String expression, final String message) {
        assertThatThrownBy(() -> TestCalculator.evalTyped(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // A datetime, a duration or a period is not a number: one is made by naming the unit. A constant that can't be
    // cast is reported when the expression is parsed.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "toLong(-1500us)|A duration is not a number. Divide it by a unit",
            "toDouble(1h)|A duration is not a number",
            "toInteger(1h)|A duration is not a number",
            "toLong(datetime('2024-01-01T00:00:00Z'))|A datetime is not a number. Use toEpoch",
            "toDouble(datetime('2024-01-01T00:00:00Z'))|A datetime is not a number",
            "toLong(P1D)|A period is not a number, and has no fixed length",
            "toLong(P1M)|A period is not a number, and has no fixed length",
            "toDouble(P1M)|A period is not a number",
            "toInteger(P1D)|A period is not a number"})
    void notANumber(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // A period has no order, so max() and min() of one are refused, with a duration or without.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "min(90m, P1D)|A period has no order",
            "max(90m, P1D)|A period has no order",
            "max(P1M, 1000h)|A period has no order",
            "min(1000h, P1M)|A period has no order",
            "min(P1M, P1D, 1h)|A period has no order",
            "min(1h, P1D, P1M)|A period has no order",
            "max(1h, P1D, P1Y)|A period has no order",
            "max(P1D, P1W)|A period has no order",
            "min(P1D, P2D)|A period has no order",
            "max(P1M)|A period has no order"})
    void durationsAndPeriodsAreNotOneType(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "-1500us / 1ms|-1.5",
            "1h / 1s|3600",
            "toEpoch(datetime('2024-01-01T00:00:00Z'), 's')|1704067200",
            "36d / 24h|36"})
    void madeNumbersByTheirUnit(final String expression, final double expected) throws ParseException {
        assertThat(eval(expression).toDouble()).isEqualTo(expected);
    }

    // A number has no unit, so is not mixed with a datetime, a duration or a period, and a period follows the
    // calendar, so is not mixed with a duration, as the record says.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "datetime('2024-01-01T00:00:00Z') + 1000|as a number has no unit",
            "1000 + 1h|as a number has no unit",
            "1h + 1000|as a number has no unit",
            "1h - 1000|as a number has no unit",
            "1000 - 1h|as a number has no unit",
            "P1D + 5|as a number has no unit",
            "1h + 1.6|as a number has no unit",
            "average(1h, 1000)|as a number has no unit",
            "1000 / 1s|Can't divide a long by a duration",
            "P1D + 2h|Can't mix a duration and a period",
            "2h + P1D|Can't mix a duration and a period",
            "P1W - 1h|Can't mix a duration and a period",
            "1h - P1D|Can't mix a duration and a period",
            "average(P1D, 2h)|Can't mix a duration and a period",
            "5000 % 3s|Can't take the remainder of a long divided by a duration. Both must be durations",
            "100m % 60000|Can't take the remainder of a duration divided by a long, as a number has no unit. Give "
            + "it one, as in Elapsed % (n * 1ms)",
            "10ms % 2.5|Can't take the remainder of a duration divided by a double, as a number has no unit",
            "average(datetime('2024-01-01T00:00:00Z'), 1h)|Can't average a datetime and a duration",
            "average(1h, datetime('2024-01-01T00:00:00Z'))|Can't average a datetime and a duration"})
    void mixedTypesAreRefused(final String expression, final String message) throws ParseException {
        assertRefusedOrError(expression, message);
    }

    // The average of datetimes is a datetime, as Kusto's is. A standard deviation or variance of them isn't taken, as
    // they aren't amounts. The variance of durations is a number of milliseconds squared.
    @Test
    void totalsOfDatetimes() throws ParseException {
        assertThat(eval("average(datetime('1970-01-01T00:00:01Z'), datetime('1970-01-01T00:00:02Z'))"))
                .isEqualTo(ValDateTime.create(Instant.parse("1970-01-01T00:00:01.500Z")));
        assertThat(eval("average(datetime('2024-01-01T00:00:00Z'), datetime('2024-01-01T00:00:00.000000001Z'), "
                        + "datetime('2024-01-01T00:00:00.000000002Z'))"))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:00.000000001Z")));
        assertThatThrownBy(() -> eval("stDev(datetime('1970-01-01T00:00:01Z'), datetime('1970-01-01T00:00:03Z'))"))
                .hasMessageContaining("stDev() takes a number, a duration or a period as its 1st argument, but is "
                                      + "given a datetime");
        assertThat(eval("variance(1s, 3s)")).isEqualTo(ValDouble.create(1_000_000));
        assertThat(eval("variance(1d, 3d)")).isEqualTo(ValDouble.create(86_400_000.0 * 86_400_000.0));
        assertThat(eval("sum(datetime('1970-01-01T00:00:01Z'), datetime('1970-01-01T00:00:02Z'))").toString())
                .contains("Can't add a datetime to a datetime");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "P1Y + P2M + P3D|1|2|3",
            "P1Y - P2M|1|-2|0",
            "P1W + P1D|0|0|8",
            "3 * P1M|0|3|0",
            "P1M * 3|0|3|0",
            "P1D * 2|0|0|2",
            "-P1M|0|-1|0",
            "-(P1Y + P1D)|-1|0|-1"})
    void periods(final String expression, final int years, final int months, final int days) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValPeriod.create(years, months, days));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "90m / 1h|1.5",
            // Numbers are still used as milliseconds.
            "average(1, 2)|1.5",
            // The average of dates is worked out from the total of their milliseconds.
            "stDev(1, 3)|1",
            "7.0 % 4|3"})
    void numbers(final String expression, final double expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDouble.create(expected));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "datetime('2024-01-01T00:00:00Z') + datetime('2024-01-01T00:00:00Z')|Can't add a datetime to a " +
            "datetime. The "
            + "time between two of them is one less the other, as in End - Start",
            "1h - datetime('2024-01-01T00:00:00Z')|Can't subtract a datetime from a duration. Turn it round, as in "
            + "Time - 1h",
            "P1M - datetime('2024-01-01T00:00:00Z')|Can't subtract a datetime from a period. Turn it round, as in "
            + "Time - P1D",
            "P1M + 1h|Can't mix a duration and a period",
            "1h - P1Y|Can't mix a duration and a period",
            "P1M + 5|as a number has no unit",
            "1h * 1h|Can't multiply a duration by a duration",
            "1h * P1D|Can't multiply a duration by a period",
            "P1M * 1.5|A period is multiplied by a whole number only, which 1.5 is not",
            "P1M * 3000000000|The period is out of range, as a period holds at most 2147483647 months and as many "
            + "days",
            "1h / 0|Can't divide by zero",
            "1h * 10000000000000000|The duration is out of range",
            "9223372036854775807s + 1s|The duration is out of range",
            "-9223372036854775807s - 1s|The duration is out of range",
            "1h % 0|as a number has no unit",
            "1h % 0h|Can't divide by zero",
            "1h / 0h|Can't divide by zero",
            "5 % 0|Can't divide by zero",
            "P1D > 'P1M'|A period has no order",
            "1h = P1M|A period has no fixed length",
            "24h = P1D|A period has no fixed length",
            "25h > P1D|A period has no fixed length",
            "P1D != 24h|A period has no fixed length",
            "P1W = 168h|A period has no fixed length",
            "P1D <= 23h|A period has no fixed length",
            "inRange(2h, 1h, P1D)|A period has no fixed length",
            "1h in (P1D, 60m)|A period has no fixed length",
            "24h is distinct from P1D|A period has no fixed length",
            "toDuration(P1D)|A period has no fixed length, so can't be made a duration",
            "P1M > 1h|A period has no fixed length",
            "P1M < P31D|A period has no order",
            "P1Y <= P12M|A period has no order",
            "P1Y >= P1Y|A period has no order",
            "P1D < P1M|A period has no order",
            "P1M < 'foo'|A period has no order",
            "P1M = 5|Can't compare a period and a long",
            "datetime('2024-01-01T00:00:00Z') = P1D|Can't compare a datetime and a period",
            "P1M != 5|Can't compare a period and a long",
            "datetime('2024-01-01T00:00:00Z') < P1D|A period has no order",
            "parseDuration(parsePeriod('P1M'))|parseDuration() takes a string, but is given a period",
            "average(parsePeriod('P1M'), P1Y)|Can't average a period",
            "max(P1Y, P1Y)|A period has no order",
            "inRange(P1D, 1h, P1M)|A period has no fixed length",
            "inRange(P12M, P1Y, P2Y)|A period has no order",
            "inRange(datetime('2024-01-01T00:00:00Z'), P1D, P7D)|A period has no order",
            "inRange(P1M, 1h, 2h)|A period has no fixed length",
            "inRange(1h, 1m, P1M)|A period has no fixed length",
            "inRange(datetime('2024-07-03T10:00:00Z'), '2024-07-01', '2024-07-31')|Can't compare a datetime and a "
                + "string",
            "inRange(1h, 'now', '2h')|Can't compare a duration and a string",
            "inRange(true(), '0', '2')|A value of type boolean has no order",
            // Two periods have no order, even of days.
            "P1D < P1W|A period has no order",
            "P1M < ${field}|A period has no order",
            // Text is only read as a datetime or a duration by a cast.
            "inRange(datetime('2024-07-03T10:00:00Z'), '2024-07-03T09:00:00Z', '2024-07-03T12:00:00+01:00')|Can't "
                + "compare a "
            + "datetime and a string",
            "inRange('2024-07-03T10:00:00Z', datetime('2024-07-03T10:00:00Z'), "
                + "datetime('2024-07-03T11:00:00Z'))|Can't compare a string "
            + "and a datetime",
            "inRange(90m, '1h', '2h')|Can't compare a duration and a string",
            "inRange('90m', 1h, P1D)|Can't compare a string and a duration",
            "inRange(10, '9', '11')|Can't compare a long and a string",
            "formatDuration(parsePeriod('P1M'))|but is given a period. A period has no fixed length",
            "formatISODuration(parsePeriod('P1Y'))|but is given a period. A period has no fixed length",
            "parseDuration('106751991167301d')|is out of range"})
    void errors(final String expression, final String message) throws ParseException {
        assertRefusedOrError(expression, message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "25h > 1d|true",
            "24h = 1d|true",
            "1d >= 25h|false",
            "P1W = P7D|true",
            "P1Y = P12M|true",
            "P1Y = P1Y|true",
            "P1Y != P12M|false",
            "1d < 1w|true",
            "1w <= 7d|true",
            "inRange(2h, 1h, 1d)|true",
            "inRange(2d, 1h, 1d)|false",
            "inRange(2d, 1d, 1w)|true",
            // A day and a week of a duration are 24 and 168 hours.
            "1w = 168h|true",
            "1d <= 23h|false",
            "1h in (1d, 60m)|true",
            "24h is distinct from 1d|false",
            // A duration that was once too long to be one.
            "106751991167d8h > 3652059d|true",
            // Two texts are only text.
            "equals('1M', 'P1M')|false",
            "inRange(datetime('2024-07-03T10:00:00Z'), toDateTime('2024-07-03T09:00:00Z'), "
            + "toDateTime('2024-07-03T12:00:00+01:00'))|true",
            "inRange(datetime('2024-07-03T10:00:00Z'), toDateTime('2024-07-03T09:00:00Z'), "
            + "toDateTime('2024-07-03T10:30:00+01:00'))|false",
            // Text is compared as text, by its code points, however it looks.
            "inRange('2024-07-03T10:00:00Z', '2024-07-03T09:00:00Z', '2024-07-03T10:00:00Z')|true",
            "inRange('2024-07-03T10:00:00Z', '2024-07-01', '2024-07-31')|true",
            "inRange('soon', '1h', '2h')|false",
            "inRange('90m', '1h', '2h')|false",
            "inRange('150m', '1h', '2h')|false",
            "inRange('30m', '1h', '2h')|false",
            "inRange('10', '9', '11')|false",
            "inRange('2024-07-03', '2024-07-01', '2024-07-31')|true",
            "inRange('2024-08-03', '2024-07-01', '2024-07-31')|false"})
    void comparisons(final String expression, final boolean expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValBoolean.create(expected));
    }

    // A comparison with a blank is null.
    @Test
    void periodsCompareWithABlankAsNull() throws ParseException {
        assertThat(eval("P1M = ${field}")).isEqualTo(ValNull.INSTANCE);
    }

    /// A period is never compared with a duration, and nothing advises making it one.
    @Test
    void nothingAdvisesCastingAPeriodToADuration() {
        assertThatThrownBy(() -> eval("1h = P1D"))
                .hasMessageContaining("A period has no fixed length")
                .hasMessageNotContaining("toDuration");
        assertThatThrownBy(() -> eval("P1D < P2D"))
                .hasMessageContaining("daysBetween()")
                .hasMessageNotContaining("toDuration");
        assertThatThrownBy(() -> eval("5 = P1D"))
                .hasMessageContaining("Can't compare a long and a period")
                .hasMessageNotContaining("toDuration");
        assertThatThrownBy(() -> eval("datetime('2024-01-01T00:00:00Z') = P1D"))
                .hasMessageContaining("Can't compare a datetime and a period")
                .hasMessageNotContaining("toDuration");
    }

    // A date is compared with a datetime in the time zone of the query, so one that can't be used is an error for
    // the row, and not one that ends the search.
    @ParameterizedTest
    @ValueSource(strings = {
            "toDate('2024-07-01') = ${field}",
            "toDate('2024-07-01') < ${field}",
            "toDate('2024-07-01') in (${field})",
            "inRange(${field}, toDate('2024-07-01'), toDate('2024-07-02'))",
            "toDate('2024-07-01') is distinct from ${field}",
            "case(${field}, toDate('2024-07-01'), 'a', 'b')"})
    void anUnusableZoneIsAnErrorForTheRow(final String expression) throws ParseException {
        final Val result = DateFunctionTestUtil.eval(DateFunctionTestUtil.UNKNOWN_ZONE, expression,
                ValDateTime.create(Instant.parse("2024-07-01T12:00:00Z")));
        assertThat(result.type().isError())
                .as(result.toString())
                .isTrue();
    }

    // Text is only read as a period by a cast, and a number has no unit, so neither is compared with a period.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "86400000 = P1D|Can't compare a long and a period",
            "P1M = 'P1M'|Can't compare a period and a string. Cast the text, as in toPeriod(x)",
            "equals('P1M', P1M)|Can't compare a string and a period",
            "P1D = '25h'|Can't compare a period and a string",
            "notEquals('2d', P1D)|Can't compare a string and a period"})
    void textAndNumbersAreNotComparedWithPeriods(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "round(datetime('2024-01-01T00:00:00.123Z'), 1s)|datetime",
            "floor(datetime('2024-01-01T00:00:00.123Z'), P1D)|datetime",
            "floor(date('2024-01-01'), P1M)|date",
            "ceiling(1h, 1m)|duration",
            "round(1.5)|double",
            "P1D|period",
            "negate(1h)|duration",
            "toLong(1d / 24h)|long",
            "average(1h)|duration",
            "stDev(1h)|duration",
            "100m % 1h|duration"})
    void types(final String expression, final String expected) throws ParseException {
        assertThat(eval("typeOf(" + expression + ")")).isEqualTo(ValString.create(expected));
    }

    @Test
    void fieldsAreWorkedOutAsConstantsAre() throws ParseException {
        final Val date = ValDateTime.create(DateUtil.parseNormalDateTimeString("2024-03-30T12:00:00Z"));

        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "${field} + P1D", date))
                .isEqualTo(ValDateTime.create(DateUtil.parseNormalDateTimeString("2024-03-31T11:00:00Z")));
        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.NO_SETTINGS, "${field} + P1D", date))
                .isEqualTo(ValDateTime.create(DateUtil.parseNormalDateTimeString("2024-03-31T12:00:00Z")));
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.LONDON, "${field} + P1M", ValDuration.create(1)).type()).isEqualTo(Type.ERR);
        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "${field} - P1M", ValNull.INSTANCE))
                .isEqualTo(ValNull.INSTANCE);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "formatISODuration(61s)|PT1M1S",
            "formatDuration(90m)|1.5h",
            "concat(datetime('2024-01-01T00:01:01Z') - datetime('2024-01-01T00:00:00Z'), '')|1m1s",
            "concat(datetime('2024-01-01T00:00:00Z') - datetime('2024-01-01T12:00:00Z'), '')|-12h"})
    void durationText(final String expression, final String expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValString.create(expected));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "${field} + P1M", "${field} + 1h", "P1M + ${field}", "1h + ${field}", "${field} - P1M", "${field} - 1h"})
    void nothingIsMadeFromABlank(final String expression) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValNull.INSTANCE);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "true() + P1D|'+' takes a number, a string, a date, a datetime, a duration, a period or a list as its 1st "
            + "argument, but is given a boolean",
            "P1D + true()|but is given a boolean",
            "true() * 1h|but is given a boolean",
            "sum(1h, true())|but is given a boolean",
            "sum(P1D, true())|but is given a boolean"})
    void valuesThatAreNotNumbers(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // A field of type any is checked when the query runs, and a null of a row is null.
    @Test
    void theFirstValueThatIsNotANumberDecidesTheResult() throws ParseException {
        assertThat(eval("P1D + ${field} + P1D")).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("add(P1D, ${field}, P1D)")).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("sum(P1D, ${field}, P1D)")).isEqualTo(ValPeriod.create(0, 0, 2));
    }

    // As an average is, by way of a total.

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // Left to right.
            "datetime('2024-03-30T12:00:00Z') - P1D + 2h|2024-03-29T14:00:00.000Z",
            "datetime('2024-03-31T12:00:00+01:00') - 1h + P1D - 2h|2024-04-01T08:00:00.000Z",
            "datetime('2024-03-31T09:00:00+01:00') - P1M + P1M|2024-03-29T09:00:00.000Z",
            "datetime('2024-01-01T00:00:00Z') + 3h / 2 * 4|2024-01-01T06:00:00.000Z",
            "datetime('2024-01-01T00:00:00Z') + 100m % 1h * 2|2024-01-01T01:20:00.000Z",
            // Exponents.
            "datetime('2024-01-01T00:00:00Z') + 1e3 * 1ms|2024-01-01T00:00:01.000Z",
            "datetime('2024-01-01T00:00:00Z') + 1E-3 * 1h|2024-01-01T00:00:03.600Z",
            "datetime('2024-01-01T00:00:00Z') - 1.5e3 * 1s|2023-12-31T23:35:00.000Z",
            "datetime('2024-01-01T00:00:00-01')+1e0 * 1h|2024-01-01T02:00:00.000Z",
            "datetime('2024-01-01T00:00:00+0100')-1e1 * 1s|2023-12-31T22:59:50.000Z",
            "datetime('2024-01-01T00:00:00Z')+1e2 * P1D|2024-04-09T23:00:00.000Z"})
    void orderAndExponents(final String expression, final String expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDateTime.create(DateUtil.parseNormalDateTimeString(expected)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "(1h < 2h) = true()|true",
            "(1d = 24h) = true()|true",
            "(1h = 2h) = false()|true",
            "(datetime('2024-01-01T00:00:00Z') < datetime('2024-01-02T00:00:00Z')) != false()|true"})
    void chainedComparisons(final String expression, final boolean expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValBoolean.create(expected));
    }

    @Test
    void totalsSkipBlanks() {
        final Calculator calculator = Add.Calc.createForSum(null);
        final ValPeriod month = ValPeriod.create(0, 1, 0);
        final ValDuration hour = ValDuration.create(3_600_000);

        assertThat(calculator.calc(calculator.calc(month, ValNull.INSTANCE), month))
                .isEqualTo(ValPeriod.create(0, 2, 0));
        assertThat(calculator.calc(ValNull.INSTANCE, month)).isEqualTo(month);
        assertThat(calculator.calc(calculator.calc(hour, ValNull.INSTANCE), hour))
                .isEqualTo(ValDuration.create(7_200_000));
    }

    @Test
    void totalsSkipText() {
        final Calculator calculator = Add.Calc.createForSum(null);
        final ValDuration hour = ValDuration.create(3_600_000);
        final ValPeriod month = ValPeriod.create(0, 1, 0);

        for (final Val text : List.of(ValString.create(""), ValString.create("foo"))) {
            for (final Val val : List.of(hour, month)) {
                assertThat(calculator.calc(text, val)).isEqualTo(val);
                assertThat(calculator.calc(val, text)).isEqualTo(val);
            }
        }
    }

    @Test
    void averagesOfGroups() throws ParseException {
        final ValDuration one = ValDuration.create(3_600_000);
        final ValDuration three = ValDuration.create(10_800_000);
        final ValPeriod day = ValPeriod.create(0, 0, 1);
        final ValDuration two = ValDuration.create(7_200_000);

        assertThat(evalGroup("average(${field})", one, three)).isEqualTo(two);
        assertThat(evalGroup("stDev(${field})", one, three)).isEqualTo(one);
        // A period has no fixed length, of days or not, so is left out of a spread and is not averaged.
        assertThat(evalGroup("stDev(${field})", day, ValPeriod.create(0, 0, 3))).isEqualTo(ValNull.INSTANCE);
        assertThat(evalGroup("average(${field})", day, ValPeriod.create(0, 0, 3)).toString())
                .contains("Can't average a period");
        assertThat(evalGroup("max(${field})", day, ValPeriod.create(0, 0, 3)).toString())
                .contains("A period has no order");
        assertThat(evalGroup("min(${field})", ValDuration.create(1), day).toString())
                .contains("A period has no order");
        // Whichever is first, and whether or not the other is skipped.
        assertThat(evalGroup("stDev(${field})", ValLong.create(0), two)).isEqualTo(one);
        assertThat(evalGroup("stDev(${field})", two, ValLong.create(0))).isEqualTo(one);
        assertThat(evalGroup("stDev(${field})", one, ValString.create("soon"))).isEqualTo(ValDuration.create(0));
        assertThat(evalGroup("average(${field})", ValLong.create(1), ValLong.create(2)))
                .isEqualTo(ValDouble.create(1.5));
        assertThat(evalGroup("stDev(${field})", ValLong.create(1), ValLong.create(3)))
                .isEqualTo(ValDouble.create(1));
        assertThat(evalGroup("stDev(${field})", ValDateTime.create(1), ValDateTime.create(3)))
                .isEqualTo(ValNull.INSTANCE);
        assertThat(evalGroup("variance(${field})", one, three)).isEqualTo(ValDouble.create(3_600_000.0 * 3_600_000.0));
        assertThat(evalGroup("average(${field})", ValPeriod.create(0, 1, 0), day).toString())
                .contains("Can't average a period");
        // A list and JSON are refused as an IP address is, and left out of the spread as it is.
        final Val list = ValList.ofAny(List.of(ValLong.create(1)));
        assertThat(evalGroup("average(${field})", ValLong.create(1), list).toString())
                .contains("Can't average a list");
        assertThat(evalGroup("average(${field})", ValLong.create(1), ValJson.parse("2")).toString())
                .contains("Can't average a JSON value");
        assertThat(evalGroup("sum(${field})", ValLong.create(1), list)).isInstanceOf(ValErr.class);
        assertThat(evalGroup("stDev(${field})", ValLong.create(1), ValLong.create(3), list))
                .isEqualTo(ValDouble.create(1));
        // Text is only read as a number by a cast, so is left out, as it is of a total.
        assertThat(evalGroup("average(${field})", ValString.create("a"), ValString.create("b")))
                .isEqualTo(ValNull.INSTANCE);
        assertThat(evalGroup("average(${field})", ValString.create("1"), ValLong.create(3)))
                .isEqualTo(ValDouble.create(3));
        assertThat(evalGroup("stDev(${field})", ValDuration.create(-315537897599999L),
                ValDuration.create(315537897599999L))).isEqualTo(ValDuration.create(315537897599999L));
    }

    // The values in turn, and as results that are merged and then stored.
    private static Val evalGroup(final String input, final Val... values) throws ParseException {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("field");
        final Expression expression = new ExpressionParser(new ParamFactory(Map.of()))
                .parse(DateFunctionTestUtil.LONDON, fieldIndex, input);
        expression.setStaticMappedValues(Map.of());
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        expression.addValueReferences(valueReferenceIndex);
        final Generator generator = expression.createGenerator();

        final StoredValues inTurn = valueReferenceIndex.createStoredValues();
        for (final Val value : values) {
            generator.set(new Val[]{value}, inTurn);
        }

        final StoredValues merged = valueReferenceIndex.createStoredValues();
        final StoredValues other = valueReferenceIndex.createStoredValues();
        for (int i = 0; i < values.length; i++) {
            generator.set(new Val[]{values[i]}, i < values.length / 2
                    ? merged
                    : other);
        }
        generator.merge(merged, other);

        final Val result = generator.eval(inTurn, null);
        assertThat(generator.eval(merged, null)).isEqualTo(result);
        final ByteBufferOutput output = new ByteBufferOutput(1000);
        valueReferenceIndex.write(merged, new KryoDataWriter(output));
        final StoredValues stored = valueReferenceIndex.read(
                new KryoDataReader(new ByteBufferInput(output.toBytes())));
        assertThat(generator.eval(stored, null)).isEqualTo(result);
        return result;
    }

    @Test
    void inRangeOfAField() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.LONDON, "inRange(${field}, 1h, 24h)", ValDuration.create(7_200_000)))
                .isEqualTo(ValBoolean.TRUE);
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.LONDON, "inRange(${field}, 1, 10)", ValLong.create(11)))
                .isEqualTo(ValBoolean.FALSE);
    }

    // A group's datetimes are averaged as their mean, which is merged from the means of each node.
    @Test
    void datetimesOfGroupsAreAveragedAsTheirMean() throws ParseException {
        assertThat(evalGroup("average(${field})", ValDateTime.create(Instant.parse("2024-01-01T00:00:00Z")),
                ValDateTime.create(Instant.parse("2024-01-01T00:00:03Z"))))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:01.500Z")));
    }

    // Decimals give a decimal, to 38 places, and longs a double, from a total that can pass the largest long.
    @Test
    void numbersOfGroupsAreAveragedByTheirType() throws ParseException {
        final ValDecimal zero = ValDecimal.create(BigDecimal.ZERO);
        assertThat(evalGroup("average(${field})", ValDecimal.create(new BigDecimal("0.1")), zero, zero))
                .isEqualTo(ValDecimal.create(new BigDecimal("0.03333333333333333333333333333333333333")));
        assertThat(evalGroup("average(${field})", ValLong.create(1), ValDecimal.create(BigDecimal.ONE)))
                .isEqualTo(ValDecimal.create(BigDecimal.ONE));
        final ValLong nanos = ValLong.create(1_700_000_000_000_000_000L);
        assertThat(evalGroup("average(${field})", nanos, nanos, nanos, nanos, nanos, nanos))
                .isEqualTo(ValDouble.create(1.7e18));
    }

    // An error in a row's value is left out of a total, so that one bad row doesn't spoil it, but an error of the
    // total itself is kept.
    @Test
    void errorsOfRowsAreLeftOutOfTotals() throws ParseException {
        final ValErr bad = ValErr.create("bad");
        assertThat(evalGroup("sum(${field})", ValLong.create(1), bad, ValLong.create(2))).isEqualTo(ValLong.create(3));
        assertThat(evalGroup("max(${field})", bad, ValLong.create(2))).isEqualTo(ValLong.create(2));
        assertThat(evalGroup("min(${field})", ValLong.create(2), bad)).isEqualTo(ValLong.create(2));
        assertThat(evalGroup("average(${field})", ValLong.create(1), bad, ValLong.create(3)))
                .isEqualTo(ValDouble.create(2));
        assertThat(evalGroup("sum(${field})", bad)).isEqualTo(ValNull.INSTANCE);
        assertThat(evalGroup("sum(${field})", ValLong.create(Long.MAX_VALUE), ValLong.create(1)).type())
                .isEqualTo(Type.ERR);
    }

    // A null isn't averaged, so isn't counted, for datetimes and numbers alike.
    @Test
    void nullsOfGroupsAreNotAveraged() throws ParseException {
        assertThat(evalGroup("average(${field})", ValDateTime.create(Instant.parse("2024-01-01T00:00:00Z")),
                ValNull.INSTANCE, ValDateTime.create(Instant.parse("2024-01-01T00:00:03Z"))))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-01-01T00:00:01.500Z")));
        assertThat(evalGroup("average(${field})", ValLong.create(1), ValNull.INSTANCE, ValLong.create(3)))
                .isEqualTo(ValDouble.create(2));
    }

    // An error in a row's value is left out, and a datetime isn't averaged with anything else, whichever comes
    // first.
    @Test
    void datetimesOfGroupsAreNotAveragedWithOtherValues() throws ParseException {
        final ValDateTime dateTime = ValDateTime.create(Instant.parse("2024-01-01T00:00:00Z"));
        assertThat(evalGroup("average(${field})", ValErr.create("bad"), dateTime)).isEqualTo(dateTime);
        assertThat(evalGroup("average(${field})", dateTime, ValErr.create("bad"))).isEqualTo(dateTime);
        assertThat(evalGroup("average(${field})", dateTime, ValDuration.create(3_600_000L)).toString())
                .contains("Can't average a datetime and a duration");
        assertThat(evalGroup("average(${field})", ValDuration.create(3_600_000L), dateTime).toString())
                .contains("Can't average a datetime and a duration");
    }

    // A date or an IP address is neither totalled nor averaged, and is refused rather than passed over as text that
    // isn't a number is.
    @Test
    void datesAndAddressesOfGroupsAreNotTotalled() throws ParseException {
        final ValDate first = ValDate.create(LocalDate.of(2024, 7, 1));
        final ValIp address = ValIp.create(TextReader.readIp("10.0.0.1"));
        for (final Val[] values : new Val[][]{{first, first}, {first}, {ValLong.create(1), first}}) {
            assertThat(evalGroup("sum(${field})", values).type()).isEqualTo(Type.ERR);
            assertThat(evalGroup("average(${field})", values).toString()).contains("Can't average a date");
        }
        assertThat(evalGroup("sum(${field})", address).type()).isEqualTo(Type.ERR);
        assertThat(evalGroup("average(${field})", ValLong.create(1), address).toString())
                .contains("Can't average an IP address");
        assertThat(evalGroup("average(${field})", ValDateTime.create(Instant.parse("2024-07-01T00:00:00Z")),
                address).toString()).contains("Can't average an IP address");
    }

    // By the milliseconds, with any part of one, and the number exactly, until a mix of types is refused.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1ms = 1.9|Can't compare a duration and a double. Make a number a duration with its unit, as in x * 1ms",
            "1500us > 1|Can't compare a duration and a long",
            "P1D = 86400000|Can't compare a period and a long",
            "datetime('2024-01-01T00:00:00Z') > 1704067199999.5|Can't compare a datetime and a double. Make a number "
                + "a datetime "
            + "with its unit, as in fromEpoch(x, 'ms')",
            "datetime('2024-01-01T00:00:00.000500Z') = 1704067200000.5|Can't compare a datetime and a double"})
    void notComparedWithNumbers(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // A datetime and a duration can't be compared, so go in an order of their types, the datetime first.
    @Test
    void datetimesAreOrderedBeforeDurations() {
        final Comparator<Val> comparator = ValComparators.GENERIC_CASE_SENSITIVE_COMPARATOR;
        final ValDateTime dateTime = ValDateTime.create(Instant.parse("2024-01-01T00:00:00Z"));
        final ValDuration duration = ValDuration.create(1);
        assertThat(comparator.compare(dateTime, duration)).isNegative();
        assertThat(comparator.compare(duration, dateTime)).isPositive();
        assertThat(comparator.compare(ValShort.create((short) 2), ValDuration.create(1))).isPositive();
        assertThat(comparator.compare(ValByte.create((byte) 1), ValDuration.create(1))).isZero();
    }

    @Test
    void timeOutOfRange() {
        assertThatThrownBy(() -> DateArithmetic.add(
                ValDateTime.create(253_402_300_799_999L), ValPeriod.create(1, 0, 0), () -> ZoneOffset.UTC))
                .isInstanceOfAny(DateTimeException.class, ArithmeticException.class);
    }

    // A mistake that can be seen when the expression is compiled is refused then, and one that can't is an error for
    // the row, with the same message.
    private static void assertRefusedOrError(final String expression, final String message) throws ParseException {
        final Val val;
        try {
            val = eval(expression);
        } catch (final TokenException e) {
            assertThat(e.getMessage()).contains(message);
            return;
        }
        assertThat(val.type()).as(val.toString()).isEqualTo(Type.ERR);
        assertThat(val.toString()).contains(message);
    }

    private static Val eval(final String expression) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, ValNull.INSTANCE);
    }
}
