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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.text.ParseException;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDateFunction {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "date('2024-07-01')    | 2024-07-01",
            "date(' 2024-02-29 ')  | 2024-02-29",
            "date('0001-01-01')    | 0001-01-01",
            "date('9999-12-31')    | 9999-12-31",
            "date(2024, 7, 1)      | 2024-07-01",
            "date(2024, 2, 29)     | 2024-02-29",
            "DATE(2024, 12, 31)    | 2024-12-31"})
    void dateFromTextOrNumbers(final String expression, final LocalDate expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDate.create(expected));
    }

    // Constant text that is not a date in the one form that is read is refused when the query is compiled, with why.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "date('2024-02-30')          | 2024-02-30",
            "date('2023-02-29')          | 2023-02-29",
            "date('2024-13-01')          | 13",
            "date('2024-7-1')            | 2024-7-1",
            "date('01/07/2024')          | 01/07/2024",
            "date('2024-07-01T09:30Z')   | 2024-07-01T09:30Z",
            "date('20240701')            | 20240701",
            "date('0000-01-01')          | 0000-01-01",
            "date('tomorrow')            | tomorrow",
            "date()                      | date",
            "date(2024, 7)               | date",
            "date(2024, 7, 1, 0)         | date",
            "date(2024, 123, 1)          | is not a day that the calendar has"})
    void badConstantIsRefused(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression))
                .isInstanceOfAny(ParseException.class, RuntimeException.class)
                .hasMessageContaining(message);
    }

    // Numbers that the calendar doesn't have are refused where they are constant.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "date(2024, 2, 30)",
            "date(2024, 13, 1)",
            "date(2024, 0, 1)",
            "date(0, 1, 1)",
            "date(10000, 1, 1)"})
    void numbersThatAreNotADateAreRefused(final String expression) {
        assertThatThrownBy(() -> eval(expression)).isInstanceOfAny(ParseException.class, RuntimeException.class);
    }

    // The day of a datetime is in the time zone that is given, or else in that of the query.
    @Test
    void dateOfADatetime() throws ParseException {
        final Val late = ValDateTime.create(Instant.parse("2024-06-30T23:30:00Z"));

        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "date(${field})", late))
                .isEqualTo(ValDate.create(LocalDate.of(2024, 7, 1)));
        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "date(${field}, 'UTC')", late))
                .isEqualTo(ValDate.create(LocalDate.of(2024, 6, 30)));
        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "date(${field})", ValNull.INSTANCE))
                .isEqualTo(ValNull.INSTANCE);
    }

    // A field of text is not constant text, so is not read here, and is an error that names parseDate(), which
    // reads data. Blank constant text is nothing.
    @Test
    void textOfAFieldIsNotRead() throws ParseException {
        final Val val = DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "date(${field})",
                ValString.create("2024-07-01"));

        assertThat(val.type().isError()).isTrue();
        assertThat(val.toString()).contains("parseDate()");
        assertThat(eval("date('')")).isEqualTo(ValNull.INSTANCE);
        // With a time zone too, it is not told to write the text of the row as if it were constant.
        final Val withZone = DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "date(${field}, 'UTC')",
                ValString.create("2024-07-01"));
        assertThat(withZone.type().isError()).isTrue();
        assertThat(withZone.toString()).contains("parseDate()").doesNotContain("Write date('2024-07-01')");
    }

    private static Val eval(final String expression) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, ValNull.INSTANCE);
    }
}
