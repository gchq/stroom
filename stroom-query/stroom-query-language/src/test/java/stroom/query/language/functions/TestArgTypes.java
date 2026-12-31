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

import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// What the arguments of functions take, as their help says, and the refusal of a constant of another type, as text
/// is only read as another type by a cast.
class TestArgTypes {

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            // Text is only read as another type by a cast, which the message names.
            "abs('5')|abs() takes a number or a duration, but is given a string. Cast it, as in toDouble(x)",
            "getYear('2024-07-01')|getYear() takes a date or a datetime, but is given a string. Cast it, as in "
            + "toDateTime(x)",
            "if('true', 1, 2)|if() takes a boolean as its 1st argument, but is given a string. Cast it, as in "
            + "toBoolean(x)",
            "floorClock(now(), '1h')|floorClock() takes a duration as its 2nd argument, but is given a string. Cast "
            + "it, as in toDuration(x)",
            "substring('abc', '1', 2)|substring() takes a long as its 2nd argument, but is given a string. Cast it, "
            + "as in toLong(x)",
            "'5' * 2|'*' takes a number, a duration or a period as its 1st argument, but is given a string",
            // A number is made a datetime or a duration with its unit.
            "getYear(5)|getYear() takes a date or a datetime, but is given a long. Make a number a datetime with its "
            + "unit, as in fromEpoch(x, 'ms')",
            "floorClock(now(), 5)|floorClock() takes a duration as its 2nd argument, but is given a long. Make a "
            + "number a duration with its unit, as in x * 1ms",
            // A whole number is a long, so a fraction isn't one.
            "substring('abc', 1.5, 2)|substring() takes a long as its 2nd argument, but is given a double",
            // What any of the signatures that have as many arguments take.
            "stDev(1, 'x')|stDev() takes a number, a duration or a period as its 2nd argument, but is given a string",
            // Text is never a size to round by, and what reads it is named.
            "floor(x, '15m')|The second argument of 'floor' is text, which is not a number of decimal places, a "
            + "duration or a period. Read it, as in floor(x, parseDuration(param('by')))",
            // Each of the booleans of and() and or() is checked, however many there are.
            "and(true(), true(), 'x')|and() takes a boolean as its 3rd argument, but is given a string",
            "or(true(), false(), true(), 'x')|or() takes a boolean as its 4th argument, but is given a string",
            // A standard deviation or variance of datetimes isn't taken.
            "stDev(1, datetime('2024-07-01T00:00:00Z'))|stDev() takes a number, a duration or a period as its 2nd "
                + "argument, but "
            + "is given a datetime",
            "variance(1, datetime('2024-07-01T00:00:00Z'))|variance() takes a number, a duration or a period as its "
                + "2nd "
            + "argument, but is given a datetime",
            "floor(datetime('2024-07-01T00:00:00Z'), 1d, 5m)|The origin of 'floor' is a datetime here, and not a "
            + "duration",
            // Text is joined only to text.
            "'a' + 1|'+' joins text only to text. Use concat(), which joins values of any type, or cast the text, as "
            + "in toLong(x)"})
    void constantsOfOtherTypesAreRefused(final String expression, final String message) {
        assertThatThrownBy(() -> TestCalculator.evalTyped(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            // A boolean argument takes a number, of which 0 is false.
            "if(1, 'yes', 'no')|string yes",
            "if(0, 'yes', 'no')|string no",
            "not(2)|boolean false",
            // A whole number written in the expression is a long, though it is a double until stage 3.
            "substring('abcd', 1, 3)|string bc",
            // A text function shows a value of any type as text, as concat() does.
            "upperCase(true())|string TRUE",
            "stringLength(12345)|integer 5",
            "substring(12345, 0, 2)|string 12",
            "concat(1, 'a', 1h)|string 1a1h",
            // A pattern is shown as text too.
            "include(404, 404)|string 404",
            "match(200, 200)|boolean true",
            "replace('v7', 7, 8)|string v8",
            "decode(404, 200, 'OK', 404, 'NF', 'other')|string NF",
            // Text is cast, and a cast of a constant is a constant.
            "abs(toDouble('-5'))|double 5",
            "getYear(toDate('2024-07-01'))|integer 2024",
            "'a' + 'b'|string ab"})
    void constantsThatAreTaken(final String expression, final String expected) throws ParseException {
        assertThat(TestCalculator.evalTyped(expression)).isEqualTo(expected);
    }

    // A value of a row of a type that the function doesn't take is an error for the row, until the types of fields
    // are known when a query is compiled.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "getYear(${a})|string:2024-07-01|error Text is not a date. Cast it, as in toDateTime(x)",
            "getYear(${a})|long:5|error A long is not a date. Make a number a datetime with its unit, as in "
            + "fromEpoch(x, 'ms')",
            "if(${a}, 1, 2)|string:true|error if() takes a boolean, but is given a string. Cast it, as in "
            + "toBoolean(x)",
            "and(${a}, true())|string:true|error and() takes a boolean, but is given a string. Cast it, as in "
            + "toBoolean(x)",
            "not(${a})|string:false|error not() takes a boolean, but is given a string. Cast it, as in toBoolean(x)",
            "substring('abc', ${a}, 2)|string:1|error substring() takes a long, but is given a string. Cast it, as in "
            + "toLong(x)",
            "formatDuration(${a})|string:1h|error Text is not a duration. Cast it, as in toDuration(x)",
            "${a} + 1|string:5|error '+' joins text only to text. Use concat(), which joins values of any type, or "
            + "cast the text, as in toLong(x)",
            "${a} * 2|string:5|error Expected a number but got '5'",
            // Text joined to a null is null, as concat() is for leaving nulls out.
            "${a} + 'b'|null:|null null",
            "getYear(toDateTime(${a}))|string:2024-07-01T00:00:00Z|integer 2024",
            "average(${a}, 7)|string:5|error average() takes a number, but is given a string. Cast it, as in "
            + "toDouble(x)",
            "variance(${a}, 7)|string:5|error variance() takes a number, but is given a string. Cast it, as in "
            + "toDouble(x)",
            // The variance of durations is in milliseconds squared, as the help says.
            "variance(${a}, 3s)|duration:PT1S|double 1000000"})
    void rowsOfOtherTypesAreErrors(final String expression, final String a, final String expected)
            throws ParseException {
        assertThat(TestCalculator.evalTyped(expression, a)).isEqualTo(expected);
    }

    // Each type that the help of a function names is one that is checked.
    @Test
    void everyArgumentTypeIsKnown() {
        final List<String> unknown = new ArrayList<>();
        for (final FunctionDef def : FunctionFactory.getFunctionDefinitions()) {
            for (final FunctionSignature signature : def.signatures()) {
                for (final FunctionArg arg : signature.args()) {
                    assertThat(arg.argType()).as(def.name() + " " + arg.name()).isNotEmpty();
                    for (final Class<? extends Val> argType : arg.argType()) {
                        if (ArgTypes.names(List.of(argType)).equals("a value")) {
                            unknown.add(def.name() + " " + arg.name() + " " + argType.getSimpleName());
                        }
                    }
                }
            }
        }
        assertThat(unknown).isEmpty();
    }

    @Test
    void names() {
        assertThat(ArgTypes.names(List.of(ValDate.class, ValDateTime.class))).isEqualTo("a date or a datetime");
        assertThat(ArgTypes.names(List.of(ValNumber.class, ValDuration.class, ValPeriod.class)))
                .isEqualTo("a number, a duration or a period");
        assertThat(ArgTypes.names(List.of(ValInteger.class, ValLong.class))).isEqualTo("a long");
        assertThat(ArgTypes.names(List.of(Val.class))).isEqualTo("any value");
    }

    @Test
    void conditions() {
        assertThat(ArgTypes.condition("if", ValBoolean.TRUE)).isTrue();
        assertThat(ArgTypes.condition("if", ValLong.create(0))).isFalse();
        assertThat(ArgTypes.condition("if", ValDecimal.create(java.math.BigDecimal.ONE))).isTrue();
        assertThatThrownBy(() -> ArgTypes.condition("if", ValString.create("true")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("if() takes a boolean, but is given a string. Cast it, as in toBoolean(x)");
        assertThatThrownBy(() -> ArgTypes.condition("if", ValDuration.create(1)))
                .hasMessage("if() takes a boolean, but is given a duration");
    }
}
