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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// In a query whose time zone is Europe/London.
class TestDateTimeDiff {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // The boundaries that begin after the second and up to the first, as Kusto counts them.
            "dateTimeDiff('day', datetime('2024-07-03T00:00:00Z'), datetime('2024-07-01T00:00:00Z'))|2",
            "dateTimeDiff('day', datetime('2024-07-01T00:00:00Z'), datetime('2024-07-03T00:00:00Z'))|-2",
            "datetime_diff('day', datetime('2024-07-03T00:00:00Z'), datetime('2024-07-01T00:00:00Z'))|2",
            "datetime_diff('Day', datetime('2024-07-03T00:00:00Z'), datetime('2024-07-01T00:00:00Z'))|2",
            "dateTimeDiff('MONTH', datetime('2024-02-01T00:00:00Z'), datetime('2024-01-31T00:00:00Z'))|1",
            // Kusto gives 5, as its weeks begin on a Sunday.
            "datetime_diff('week', datetime('2017-10-29T00:00:00Z'), datetime('2017-09-30T23:59:00Z'))|4",
            "dateTimeDiff('month', datetime('2024-02-01T00:00:00Z'), datetime('2024-01-31T00:00:00Z'))|1",
            "dateTimeDiff('year', datetime('2025-01-01T00:00:00Z'), datetime('2024-12-31T23:00:00Z'))|1",
            "dateTimeDiff('quarter', datetime('2024-04-01T00:00:00Z'), datetime('2024-03-31T00:00:00Z'))|1",
            "dateTimeDiff('quarter', datetime('2025-01-01T00:00:00Z'), datetime('2024-01-01T00:00:00Z'))|4",
            // A week begins on a Monday: 6 July 2024 is a Saturday and 8 July a Monday.
            "dateTimeDiff('week', datetime('2024-07-08T00:00:00Z'), datetime('2024-07-06T00:00:00Z'))|1",
            "dateTimeDiff('week', datetime('2024-07-07T00:00:00Z'), datetime('2024-07-06T00:00:00Z'))|0",
            "dateTimeDiff('hour', datetime('2024-07-01T10:00:00Z'), datetime('2024-07-01T09:59:59Z'))|1",
            "dateTimeDiff('minute', datetime('2024-07-01T10:00:00Z'), datetime('2024-07-01T09:59:59Z'))|1",
            "dateTimeDiff('second', datetime('2024-07-01T10:00:00.001Z'), datetime('2024-07-01T09:59:59.999Z'))|1",
            "dateTimeDiff('millisecond', datetime('2024-07-01T10:00:00.001Z'), "
                + "datetime('2024-07-01T10:00:00.000999Z'))|1",
            "dateTimeDiff('microsecond', datetime('2024-07-01T10:00:00.000001Z'), datetime('2024-07-01T10:00:00Z'))|1",
            "dateTimeDiff('nanosecond', datetime('2024-07-01T10:00:00.000000001Z'), "
                + "datetime('2024-07-01T10:00:00Z'))|1",
            // Days in the time zone of the query: 23:30 UTC on 1 July is 2 July in London.
            "dateTimeDiff('day', datetime('2024-07-01T23:30:00Z'), datetime('2024-07-01T12:00:00Z'))|1",
            "dateTimeDiff('day', datetime('2024-07-01T23:30:00Z'), datetime('2024-07-01T12:00:00Z'), 'UTC')|0",
            // Hours begin on the clock of the time zone, which in India is at half past in UTC.
            "dateTimeDiff('hour', datetime('2024-07-01T10:31:00Z'), datetime('2024-07-01T10:29:00Z'), "
                + "'Asia/Kolkata')|1",
            "dateTimeDiff('hour', datetime('2024-07-01T10:31:00Z'), datetime('2024-07-01T10:29:00Z'), 'UTC')|0",
            // The clocks went back at 02:00 on 27 October 2024, so the day had 25 hours.
            "dateTimeDiff('hour', datetime('2024-10-28T00:00:00Z'), datetime('2024-10-27T00:00:00Z'))|24",
            "dateTimeDiff('hour', datetime('2024-10-28T00:00:00Z'), datetime('2024-10-26T23:00:00Z'))|25",
            // A date is midnight in the time zone.
            "dateTimeDiff('day', date(2024, 7, 3), date(2024, 7, 1))|2",
            "dateTimeDiff('hour', date(2024, 7, 1), datetime('2024-06-30T22:00:00Z'))|1",
            // The time zone picks the midnights of two dates, so it is taken with them: the day that the clocks
            // went back had 25 hours in London.
            "dateTimeDiff('hour', date(2024, 10, 28), date(2024, 10, 27), 'Europe/London')|25",
            "dateTimeDiff('hour', date(2024, 10, 28), date(2024, 10, 27), 'UTC')|24",
            "dateTimeDiff('nanosecond', datetime('9999-01-01T00:00:00Z'), datetime('0001-01-01T00:00:00Z'))|error "
                + "The number of "
            + "nanoseconds between them is out of the range of a long"})
    void boundaries(final String expression, final String expected) throws ParseException {
        final Val val = DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, ValNull.INSTANCE);
        if (expected.startsWith("error ")) {
            assertThat(val.type()).isEqualTo(Type.ERR);
            assertThat(val.toString()).contains(expected.substring("error ".length()));
        } else {
            assertThat(val).isEqualTo(ValLong.create(Long.parseLong(expected)));
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "dateTimeDiff('days', datetime('2024-07-03T00:00:00Z'), datetime('2024-07-01T00:00:00Z'))|Unknown part "
                + "'days'. Use one of "
            + "year, quarter, month, week, day, hour, minute, second, millisecond, microsecond, nanosecond",
            "dateTimeDiff('day', datetime('2024-07-03T00:00:00Z'))|Invalid number of parameters",
            "dateTimeDiff('day', datetime('2024-07-03T00:00:00Z'), datetime('2024-07-01T00:00:00Z'), "
                + "'Mars/Base')|is not a time zone that is known"})
    void mistakesThatAreReportedWhenTheExpressionIsParsed(final String expression, final String message) {
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression,
                ValNull.INSTANCE)).hasMessageContaining(message);
    }
}
