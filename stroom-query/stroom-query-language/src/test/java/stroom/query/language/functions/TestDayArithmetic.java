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

import static org.assertj.core.api.Assertions.assertThat;

/// The arithmetic of dates, which are days, as the record of types and comparisons gives it, in a query whose time
/// zone is Europe/London.
class TestDayArithmetic {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // A date and a period give a date, and a month too short for the day gives its last day.
            "${a} + ${b}|date:2024-01-31|period:P1M|date 2024-02-29",
            "${b} + ${a}|date:2024-01-31|period:P1M|date 2024-02-29",
            "${a} - ${b}|date:2024-03-31|period:P1M|date 2024-02-29",
            "${a} + ${b}|date:2024-07-01|period:P1Y2M3D|date 2025-09-04",
            "${a} + ${b}|date:9999-12-31|period:P1D|error The date +10000-01-01 is not in the years 1 to 9999",
            // A date has no time of day, so a duration is not added to one, and what could have been meant is
            // offered.
            "${a} + ${b}|date:2024-07-01|duration:PT2H|error Can't add a date and a duration, as a date has no "
            + "time of day. The next day is Day + P1D, a time on that day is atTime(Day, 9h), and time that has "
            + "passed since the start of the day is startOfDay(Day) + 9h",
            "${b} + ${a}|date:2024-07-01|duration:PT2H|error Can't add a date and a duration, as a date has no "
            + "time of day",
            "${a} - ${b}|date:2024-07-01|duration:PT2H|error Can't subtract a duration from a date, as a date has "
            + "no time of day",
            // Dates are a period of days apart.
            "${a} - ${b}|date:2024-07-03|date:2024-07-01|period P2D",
            "${a} - ${b}|date:2024-01-01|date:2024-07-01|period -P182D",
            // A date and a datetime are not subtracted, and the two things that could have been meant are offered.
            "${a} - ${b}|date:2024-07-01|datetime:2024-06-30T22:00:00Z|error Can't subtract a datetime from a "
            + "date. The time since the start of the day is Time - startOfDay(Day), which is a duration, and the "
            + "days between them are date(Time) - Day, which is a period",
            "${a} - ${b}|datetime:2024-07-01T00:00:00Z|date:2024-07-01|error Can't subtract a date from a "
            + "datetime. The time since the start of the day is Time - startOfDay(Day), which is a duration, and "
            + "the days between them are date(Time) - Day, which is a period",
            // Anything else is refused.
            "${a} + ${b}|date:2024-07-01|date:2024-07-01|error Can't add a date to a date",
            "${a} + ${b}|date:2024-07-01|datetime:2024-07-01T00:00:00Z|error Can't add a date to a datetime",
            "${a} + ${b}|date:2024-07-01|long:1|error Can't add a date and a long, as a number has no unit. "
            + "Add a period, as in P5D",
            "${a} - ${b}|date:2024-07-01|long:1|error Can't subtract a long from a date, as a number has no unit",
            // A date is not a number.
            "-${a}|date:2024-07-01|long:0|error A date can't be negated",
            "${a} ^ ${b}|date:2024-07-01|long:2|error A date is not a number",
            "${b} ^ ${a}|date:2024-07-01|long:2|error A date is not a number",
            "power(${b}, ${a})|date:2024-07-01|long:2|error A date is not a number",
            "${b} - ${a}|date:2024-07-01|period:P1D|error Can't subtract a date from a period",
            "${b} - ${a}|date:2024-07-01|duration:PT1H|error Can't subtract a date from a duration",
            "${b} - ${a}|date:2024-07-01|long:1|error Can't subtract a date from a long",
            "${a} * ${b}|date:2024-07-01|long:2|error Can't multiply a date",
            "${b} * ${a}|date:2024-07-01|long:2|error Can't multiply a date",
            "${a} / ${b}|date:2024-07-01|long:2|error Can't divide a date",
            "${b} / ${a}|date:2024-07-01|long:2|error Can't divide by a date",
            "${a} % ${b}|date:2024-07-01|duration:PT1H|error Can't take the remainder of a date divided by a "
            + "duration"})
    void arithmetic(final String expression, final String a, final String b, final String expected)
            throws ParseException {
        final String actual = TestCalculator.evalTyped(expression, a, b);
        if (expected.startsWith("error ")) {
            assertThat(actual).startsWith(expected);
        } else {
            assertThat(actual).isEqualTo(expected);
        }
    }
}
