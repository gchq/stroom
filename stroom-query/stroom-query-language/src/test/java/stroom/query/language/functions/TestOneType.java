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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.ParseException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The values that `if()`, `case()`, `coalesce()`, `max(a, b)` and `min(a, b)` give are of one type, with the
/// widening of arithmetic, in a query whose time zone is Europe/London.
class TestOneType {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // A value of a row widens to the type of the constants.
            "if(${a} > 0, ${a}, 0.5)|long:5|long:0|double 5",
            "if(${a} > 0, ${a}, 0.5)|long:-5|long:0|double 0.5",
            // A whole number written in the expression is a long, though it is a double until the literals of
            // stage 3.
            "if(${a} > 0, 1, ${b})|long:5|double:2.5|long 1",
            "if(${a} > 0, 1, ${b})|long:-5|long:2|long 2",
            "if(${a} > 0, 1, ${b})|long:-5|double:2.5|double 2.5",
            "if(${a} > 0, ${b}, 0.5)|long:5|decimal:2.5|double 2.5",
            "if(${a} > 0, null(), ${b})|long:5|long:2|null null",
            // Only the branch that is given is worked out.
            "if(${a} > 0, ${a}, 1 / 0)|long:5|long:0|double 5",
            // A value of a row of another type is an error for the row.
            "if(${a} > 0, ${b}, 'none')|long:5|long:2|error The values that if() gives must be of one type, but "
            + "are a string and a long",
            "if(${a} > 0, ${b}, 'none')|long:-5|long:2|string none",
            // A date widens to a datetime only in a comparison, so one beside a datetime is an error for the row.
            "if(${a} > 0, ${b}, datetime('2024-07-01T00:00:00Z'))|long:5|date:2024-07-01|error The values that "
                + "if() gives must be of one type, but are a datetime and a date. Say which instant of the day "
                + "is meant, as in startOfDay(Day)",
            "if(${a} > 0, ${b}, 1h)|long:5|period:P1D|error The values that if() gives must be of one type, but "
                + "are a duration and a period. A period has no fixed length, so is never a duration",
            "if(${a} > 0, ${b}, 1h)|long:5|duration:PT24H|duration 1d",
            "if(${a} > 0, ${b}, P1M)|long:5|period:P1Y|period P1Y",
            "case(${a}, 'x', 'one', 'y', 'two', ${b})|string:y|long:9|string two",
            "case(${a}, 'x', 'one', 'y', 'two', ${b})|string:z|long:9|error The values that case() gives must be of "
            + "one type",
            "case(${a}, 'x', 2.5, 'y', ${b}, 0)|string:y|long:9|double 9",
            // Only the tests up to the one that matches, and its result, are worked out.
            "case(${a}, 'x', 'one', 'y', 'two', toString(1 / 0))|string:x|long:0|string one",
            "case(${a}, 'x', 'one', toString(1 / 0), 'two', 'other')|string:x|long:0|string one",
            "case(${a}, 'x', 'one', toString(1 / 0), 'two', 'other')|string:y|long:0|error Can't divide by zero",
            // max(a, b) and min(a, b) see every value, and leave nulls out.
            "max(${a}, ${b})|long:3|double:2.5|double 3",
            "min(${a}, ${b})|long:3|double:2.5|double 2.5",
            "max(${a}, ${b})|long:3|decimal:2.5|decimal 3",
            "max(${a}, ${b}, null())|long:3|long:4|long 4",
            "min(${a}, null())|long:3|long:4|long 3",
            "max(${a}, ${b})|date:2024-07-01|datetime:2024-06-30T23:30:00Z|error The values that max() gives "
                + "must be of one type, but are a date and a datetime",
            "min(${a}, ${b})|date:2024-07-01|datetime:2024-06-30T23:30:00Z|error The values that min() gives "
                + "must be of one type, but are a date and a datetime",
            "max(${a}, ${b})|duration:PT1H|period:P1D|error The values that max() gives must be of one type, but "
                + "are a duration and a period",
            "max(${a}, ${b})|period:P1D|period:P2D|error A period has no order",
            "max(${a}, ${b})|long:3|duration:PT1H|error The values that max() gives must be of one type, but are "
            + "a long and a duration",
            "max(${a}, ${b})|long:3|string:x|error The values that max() gives must be of one type, but are a long "
            + "and a string",
            // A whole number written in the expression is a long, so doesn't widen the others.
            "max(${a}, 0)|long:9007199254740993|long:0|long 9007199254740993",
            "max(${a}, 0)|decimal:0.1|long:0|decimal 0.1",
            "max(${a}, 0)|decimal:-0.1|long:0|decimal 0",
            "min(${a}, 0.5)|long:3|long:0|double 0.5",
            "typeOf(if(${a} > 0, ${a}, 0))|long:-5|long:0|string long",
            // Until stage 4 the type of a field isn't known, so the 0 isn't a decimal.
            "if(${a} > 0, ${b}, 0)|long:-5|decimal:2.5|long 0",
            "if(${a} > 0, ${b}, 0.5)|long:-5|decimal:2.5|double 0.5",
            // An error among the values is the error, rather than their mix of types.
            "max(toString(1 / 0), ${a}, ${b})|duration:PT1H|period:P1D|error Can't divide by zero",
            // A null condition gives the third, and isn't an error.
            "if(${a}, 'yes', 'no')|null:|long:0|string no",
            "if(${a}, ${b}, 0)|null:|long:7|long 0",
            // A test of case() is = with the input, under which numbers are the same exact value whatever their type.
            "case(${a}, 1, 'one', 2, 'two', 'other')|long:2|long:0|string two",
            "case(${a}, 1, 'one', 2, 'two', 'other')|decimal:2|long:0|string two",
            "case(${a}, 0.1, 'tenth', 'other')|decimal:0.1|long:0|string other",
            "case(${a}, 0.1, 'tenth', 'other')|double:0.1|long:0|string tenth"})
    void values(final String expression, final String a, final String b, final String expected)
            throws ParseException {
        final String actual = TestCalculator.evalTyped(expression, a, b);
        if (expected.startsWith("error ")) {
            assertThat(actual).startsWith(expected);
        } else {
            assertThat(actual.trim()).isEqualTo(expected.trim());
        }
    }

    // Constants that aren't of one type are refused when the expression is parsed.
    @ParameterizedTest
    @ValueSource(strings = {
            "if(${a} > 0, 1, 'none')",
            "if(true(), 1, 'none')",
            "case(${a}, 1, 'one', 2, 2, 'other')",
            "case(${a}, 1, 'one', 2, 'two', 0)",
            "coalesce(${a}, 1, 'none')",
            "if(${a} > 0, 1h, 1)",
            "max(1h, 'x')",
            "if(${a} > 0, 1h, P1D)",
            "coalesce(${a}, 90m, P1D)",
            "if(${a} > 0, date('2024-07-01'), datetime('2024-07-01T00:00:00Z'))",
            "coalesce(${a}, datetime('2024-07-01T00:00:00Z'), date('2024-07-01'))"})
    void mixedConstantsAreRefused(final String expression) {
        assertThatThrownBy(() -> TestCalculator.evalTyped(expression, "long:1"))
                .hasMessageContaining("must be of one type");
    }

    // A whole number written in the expression is named as a long, wherever it is.
    @ParameterizedTest
    @ValueSource(strings = {"if(${a} > 0, 1, 'none')", "if(${a} > 0, 'none', 1)"})
    void mixedConstantsAreNamedAlike(final String expression) {
        assertThatThrownBy(() -> TestCalculator.evalTyped(expression, "long:1"))
                .hasMessageContaining("a string")
                .hasMessageContaining("a long");
    }

    // A date that can't be widened, as the time zone of the query can't be used, is an error for the row and doesn't
    // fail the query.
    @ParameterizedTest
    @ValueSource(strings = {
            "max(${a}, ${b})",
            "if(true(), ${a}, datetime('2024-07-01T00:00:00Z'))",
            "coalesce(${a}, datetime('2024-07-01T00:00:00Z'))"})
    void datesThatCantBeWidenedAreAnErrorForTheRow(final String expression) throws ParseException {
        assertThat(TestCalculator.evalTyped(DateFunctionTestUtil.UNKNOWN_ZONE, expression, "date:2024-07-01",
                "datetime:2024-07-01T00:00:00Z")).startsWith("error ");
    }

    // Constants that are of one type, with widening, and null, are not.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "if(true(), 1, 2.5)|double 1",
            "if(true(), 1, 2)|long 1",
            "case(2, 1, 'one', 2, 'two', 'other')|string two",
            "max(1, 2)|long 2",
            "if(false(), 1, null())|null null",
            "if(true(), datetime('2024-07-01T00:00:00Z'), null())|datetime 2024-07-01T00:00:00.000Z",
            "case(2, 1, 'one', 2, 'two', 'other')|string two",
            "case(2, 1, 1, 2, 2.5, 0)|double 2.5",
            "case(3, 1, 1, 2, 2.5, 0)|double 0",
            "coalesce(null(), 1, 2.5)|double 1"})
    void constants(final String expression, final String expected) throws ParseException {
        assertThat(TestCalculator.evalTyped(expression, "long:1").trim()).isEqualTo(expected.trim());
    }
}
