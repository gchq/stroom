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

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.text.ParseException;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDatetimeFunction {

    // The query is in London, where 1 July is an hour ahead of UTC and 1 January is not.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "datetime('2024-07-01T09:30:00Z')                 | 2024-07-01T09:30:00Z",
            "datetime('2024-07-01T09:30Z')                    | 2024-07-01T09:30:00Z",
            "datetime('2024-07-01 09:30Z')                    | 2024-07-01T09:30:00Z",
            "datetime('2024-07-01T09:30:00.123456789+01:00')  | 2024-07-01T08:30:00.123456789Z",
            "datetime('2024-07-01T09:30+0100')                | 2024-07-01T08:30:00Z",
            "datetime('2024-07-01T09:30-05')                  | 2024-07-01T14:30:00Z",
            "datetime('2024-07-01T09:30')                     | 2024-07-01T08:30:00Z",
            "datetime('2024-01-01T09:30')                     | 2024-01-01T09:30:00Z",
            "datetime('2024-07-01T09:30', 'Europe/Paris')     | 2024-07-01T07:30:00Z",
            "datetime('2024-07-01T09:30', 'UTC')              | 2024-07-01T09:30:00Z",
            "datetime('2024-07-01T09:30+02:00[Europe/Paris]') | 2024-07-01T07:30:00Z",
            "datetime('2024-07-01T09:30[Europe/Paris]')       | 2024-07-01T07:30:00Z",
            "DATETIME('2024-07-01T09:30Z')                    | 2024-07-01T09:30:00Z"})
    void datetimeFromText(final String expression, final Instant expected) throws ParseException {
        assertThat(eval(expression)).isEqualTo(ValDateTime.create(expected));
    }

    // A reading that the clocks skip moves forward by the gap, and one that happens twice is the earlier.
    @Test
    void readingWhereTheClocksChange() throws ParseException {
        assertThat(eval("datetime('2024-03-31T01:30')"))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-03-31T01:30:00Z")));
        assertThat(eval("datetime('2024-10-27T01:30')"))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-10-27T00:30:00Z")));
        assertThat(eval("datetime('2024-10-27T01:30', 'Europe/Paris')"))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-10-26T23:30:00Z")));
    }

    // Constant text of a date term is told of such a reading as datetime() tells it, and text of a reading that
    // the clocks have once is told nothing.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "'2024-03-31T01:30' | 2024-03-31T01:30:00Z | true",
            "'2024-10-27T01:30' | 2024-10-27T00:30:00Z | true",
            "'2024-07-01T09:30' | 2024-07-01T08:30:00Z | false",
            "'2024-07-01'       | 2024-06-30T23:00:00Z | false"})
    void constantTextOfADateTermWhereTheClocksChange(final String term, final Instant expected, final boolean told) {
        final ExpressionContext context = ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder()
                        .timeZone(UserTimeZone.builder().use(Use.ID).id("Europe/London").build())
                        .build())
                .build();
        final ExpressionContext forFunction = ExpressionContext.builder()
                .dateTimeSettings(context.getDateTimeSettings())
                .build();

        assertThat(ExpressionParser.parseDateTerm(context, term)).isEqualTo(expected);

        assertThat(context.getHints().isEmpty()).isEqualTo(!told);
        if (told) {
            ExpressionParser.parseDateTerm(forFunction, "datetime(" + term + ")");
            assertThat(context.getHints().list()).isEqualTo(forFunction.getHints().list());
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "datetime('2024-07-01')                         | 2024-07-01",
            "datetime('2024-02-30T09:30Z')                  | 2024-02-30",
            "datetime('2024-07-01T24:00Z')                  | 24",
            "datetime('2024-07-01T25:00Z')                  | 2024-07-01T25:00Z",
            "datetime('2024-07-01T09:30:00.1234567891Z')    | 9 digits",
            "datetime('2024-07-01T09:30+01:00[Europe/London]x') | x",
            "datetime('2024-07-01T09:30Z[Europe/Paris]')    | Europe/Paris",
            "datetime('1 July 2024 09:30')                  | 1 July 2024 09:30",
            "datetime('1719826200000')                      | 1719826200000",
            "datetime('2024-07-01T09:30', 'Mars/Base')      | Mars/Base",
            "datetime()                                     | datetime",
            "datetime(1719826200000)                        | datetime"})
    void badConstantIsRefused(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression))
                .isInstanceOfAny(ParseException.class, RuntimeException.class)
                .hasMessageContaining(message);
    }

    // Text with no offset needs the time zone of the query, so is refused where that is not known.
    @Test
    void unknownZoneOfTheQuery() throws ParseException {
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(DateFunctionTestUtil.UNKNOWN_ZONE,
                "datetime('2024-07-01T09:30')", ValNull.INSTANCE))
                .hasMessageContaining("Mars/Base");
        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.UNKNOWN_ZONE,
                "datetime('2024-07-01T09:30Z')", ValNull.INSTANCE))
                .isEqualTo(ValDateTime.create(Instant.parse("2024-07-01T09:30:00Z")));
    }

    // A field of text is not constant text, so is not read here, and is an error. Blank constant text is nothing.
    @Test
    void textOfAFieldIsNotRead() throws ParseException {
        final Val val = DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "datetime(${field})",
                ValString.create("2024-07-01T09:30Z"));

        assertThat(val.type().isError()).isTrue();
        assertThat(eval("datetime('')")).isEqualTo(ValNull.INSTANCE);
    }

    private static Val eval(final String expression) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, ValNull.INSTANCE);
    }
}
