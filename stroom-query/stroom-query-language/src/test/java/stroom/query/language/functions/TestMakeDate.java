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

import java.text.ParseException;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestMakeDate {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "makeDate(2024, 7, 1)|2024-07-01",
            "makeDate(2024, 2, 29)|2024-02-29",
            "makeDate(1, 1, 1)|0001-01-01",
            "makeDate(9999, 12, 31)|9999-12-31"})
    void dates(final String expression, final LocalDate expected) throws ParseException {
        assertThat(eval(expression, ValNull.INSTANCE)).isEqualTo(ValDate.create(expected));
    }

    // A part from a field that can't be is an error, and a null is null.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "makeDate(2023, 2, ${field})|long:29|February 29",
            "makeDate(2024, ${field}, 1)|double:1.5|The month '1.5' is not a whole number",
            "makeDate(${field}, 1, 1)|long:10000|The date +10000-01-01 is not in the years 1 to 9999"})
    void fields(final String expression, final String field, final String message) throws ParseException {
        assertThat(TestCalculator.evalTyped(expression.replace("${field}", "${a}"), field))
                .startsWith("error ")
                .contains(message);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "makeDate(2024, 7, 1, 9)|'makeDate' makes a date from a year, a month and a day. Use makeDateTime() "
            + "for a time of day or a time zone",
            "makeDate(2024, 7, 1, 'Europe/London')|Use makeDateTime()",
            "makeDate(2024, 13, 1)|MonthOfYear",
            "makeDate(2024, 1.5, 1)|makeDate() takes a long as its 2nd argument, but is given a double",
            "makeDate('2024', '7', '1')|makeDate() takes a long as its 1st argument, but is given a string. Cast it, "
            + "as in toLong(x)",
            "makeDate(10000, 1, 1)|The year 10000 is not in the years 1 to 9999",
            "makeDate(2024, 1)|Invalid number of parameters"})
    void mistakesThatAreReportedWhenTheExpressionIsParsed(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression, ValNull.INSTANCE)).hasMessageContaining(message);
    }

    private static Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field);
    }
}
