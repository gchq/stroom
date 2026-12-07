/*
 * Copyright 2020 Crown Copyright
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

package stroom.query.common.v2;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;
import stroom.query.api.token.AbstractToken;
import stroom.query.api.token.TokenException;
import stroom.query.language.token.StructureBuilder;
import stroom.query.language.token.Tokeniser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDateExpressionParser {

    private final Instant instant = Instant.parse("2015-02-03T01:22:33.056Z");
    private final long nowEpochMilli = ZonedDateTime.ofInstant(instant, ZoneOffset.UTC).toInstant().toEpochMilli();

    @Test
    void testSimple() {
        testSimple("2015-02-03T01:22:33.056Z");
        testSimple("2016-01-01T00:00:00.000Z");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2024-02-30T10:00:00Z", "2024-02-30T10:00:00.000Z", "2024-02-30T10:00:00+01:00",
            "2024-02-30T10:00:00+0100", "2024-02-30T10:00:00", "2024-02-30T24:00:00Z", "2024-02-30T24:00:00"})
    void dayThatTheMonthDoesNotHave(final String text) {
        for (final String value : new String[]{text, text + " + 1h"}) {
            assertThatThrownBy(() -> DateExpressionParser.parse(value, nowEpochMilli))
                    .isInstanceOf(DateTimeException.class)
                    .hasMessageContaining("'" + text + "' is not a date and time that there is");
        }
        assertThatThrownBy(() -> DateExpressionParser.getMs("Time", text))
                .hasMessageContaining("'" + text + "' is not a date and time that there is");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "2024-13-01T10:00:00Z|'2024-13-01T10:00:00Z' is not a date and time that there is",
            "2024-13-01T10:00:00+0100|'2024-13-01T10:00:00+0100' is not a date and time that there is",
            "2024-13-01T10:00:00|'2024-13-01T10:00:00' is not a date and time that there is",
            "2024-07-01T25:00:00Z|'2024-07-01T25:00:00Z' is not a date and time that there is",
            "2024-07-01T10:00:00Z[Europe/London]|A time zone is not written in brackets after a datetime",
            "2024-07-01T10:00:00Zsoon|'2024-07-01T10:00:00Zsoon' is refused, as a value can't have a letter",
            "soon|A date is worked out once, so can't name a field, as 'soon' does",
            "1719820800000|A long is not a datetime. Use fromEpoch(x, 'ms')",
            "day() + 5000|Can't add",
            "'2024-07-01T00:00:00Z'|Text is not a date and time. Write one without quotes",
            "1w|A period is not a date and time. Add it to one, as in day() - 1w",
            "count() + day()|can't have an aggregate"})
    void theErrorSaysWhatIsWrong(final String text, final String message) {
        assertThatThrownBy(() -> DateExpressionParser.parse(text, nowEpochMilli))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource({
            "2024-07-01T24:00:00Z,2024-07-02T00:00:00Z",
            "2024-07-01T24:00:00+01:00,2024-07-01T23:00:00Z",
            "2024-07-01T24:00:00,2024-07-02T00:00:00Z",
            "2024-02-29T24:00:00,2024-03-01T00:00:00Z",
            "2023-12-31T24:00,2024-01-01T00:00:00Z"})
    void endOfADay(final String text, final Instant expected) {
        assertThat(DateExpressionParser.parse(text, nowEpochMilli).orElseThrow().toInstant()).isEqualTo(expected);
    }

    @Test
    void dayThatTheMonthHas() {
        for (final String text : new String[]{"2024-02-29T10:00:00Z", "2024-02-29T11:00:00+0100",
                "2024-02-29T11:00:00+01"}) {
            assertThat(DateExpressionParser.parse(text, nowEpochMilli).orElseThrow().toInstant())
                    .isEqualTo(Instant.parse("2024-02-29T10:00:00Z"));
        }
    }

    private void testSimple(final String time) {
        assertThat(DateExpressionParser.parse(time, nowEpochMilli).get()).isEqualTo(ZonedDateTime.parse(time));
    }

    @Test
    void testComplex1() {
        assertThat(DateExpressionParser.parse("2015-02-03T01:22:33.056Z + 2y", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2017-02-03T01:22:33.056Z"));
    }

    @Test
    void testComplex2() {
        assertThat(DateExpressionParser.parse("2015-02-03T01:22:33.056Z + 2y+3d+1h+2s", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2017-02-06T02:22:35.056Z"));
    }

    @Test
    void testComplex3() {
        assertThat(DateExpressionParser.parse("2015-02-03T01:22:33.056Z + 2y + 3d + 1h2s", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2017-02-06T02:22:35.056Z"));
    }

    @Test
    void testComplex4() {
        assertThat(DateExpressionParser.parse("2015-02-03T01:22:33.056Z + 2y - 3d - 1h2s", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2017-01-31T00:22:31.056Z"));
    }

    @Test
    void testComplex5() {
        assertThat(DateExpressionParser.parse("2015-02-03T01:22:33.056Z + 2y - 3d - 1h + 2s", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2017-01-31T00:22:35.056Z"));
    }

    @Test
    void testComplex6() {
        assertThat(DateExpressionParser.parse("2015-02-03T01:22:33.056Z + 2y - 3d - 1h - 2s", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2017-01-31T00:22:31.056Z"));
    }

    @Test
    void testNow() {
        assertThat(DateExpressionParser.parse("now()", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:22:33.056Z"));
    }

    @Test
    void testSecond() {
        assertThat(DateExpressionParser.parse("second()", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:22:33.000Z"));
    }

    @Test
    void testMinute() {
        assertThat(DateExpressionParser.parse("minute()", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:22:00.000Z"));
    }

    @Test
    void testHour() {
        assertThat(DateExpressionParser.parse("hour()", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:00:00.000Z"));
    }

    @Test
    void testDay() {
        assertThat(DateExpressionParser.parse("day()", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T00:00:00.000Z"));
    }

    @Test
    void testWeek() {
        assertThat(DateExpressionParser.parse("week()", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-02T00:00:00.000Z"));
    }

    @Test
    void testMonth() {
        assertThat(DateExpressionParser.parse("month()", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-01T00:00:00.000Z"));
    }

    @Test
    void testYear() {
        assertThat(DateExpressionParser.parse("year()", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-01-01T00:00:00.000Z"));
    }

    @Test
    void testSecondPlus() {
        assertThat(DateExpressionParser.parse("second()+4d", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-07T01:22:33.000Z"));
    }

    @Test
    void testHourMinus() {
        assertThat(DateExpressionParser.parse("hour()+5h-1h", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T05:00:00.000Z"));
    }

    @Test
    void testWeekPlus() {
        assertThat(DateExpressionParser.parse("week()+1w", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-09T00:00:00.000Z"));
    }

    @Test
    void testMilliseconds() {
        assertThat(DateExpressionParser.parse("second()+5ms", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:22:33.005Z"));
        assertThat(DateExpressionParser.parse("second()-5ms", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:22:32.995Z"));
        assertThat(DateExpressionParser.parse("second()+1m5ms", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:23:33.005Z"));
        assertThat(DateExpressionParser.parse("second()+1000000ns", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:22:33.001Z"));
    }

    @Test
    void testUnitsAreCaseSensitive() {
        assertThat(DateExpressionParser.parse("second()+1m", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:23:33.000Z"));
        assertThat(DateExpressionParser.parse("second()+1M", nowEpochMilli).get())
                .isEqualTo(ZonedDateTime.parse("2015-03-03T01:22:33.000Z"));
    }

    @Test
    void testFinerThanMillisecond() {
        final DateTimeSettings dateTimeSettings = DateTimeSettings.builder().referenceTime(nowEpochMilli).build();
        assertThat(DateExpressionParser.parse(tokens("second()+1500us"), dateTimeSettings).orElseThrow())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:22:33.001500Z"));
        assertThat(DateExpressionParser.parse(tokens("second()-1ns"), dateTimeSettings).orElseThrow())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:22:32.999999999Z"));
        // A time of milliseconds is cut to the millisecond that it is in.
        assertThat(DateExpressionParser.getMs("EventTime", "2024-07-01T00:00:00Z-1ns"))
                .isEqualTo(Instant.parse("2024-06-30T23:59:59.999Z").toEpochMilli());
    }

    @Test
    void testTokens() {
        final DateTimeSettings dateTimeSettings = DateTimeSettings.builder().referenceTime(nowEpochMilli).build();
        assertThat(DateExpressionParser.parse(tokens("second()+5ms"), dateTimeSettings).orElseThrow())
                .isEqualTo(ZonedDateTime.parse("2015-02-03T01:22:33.005Z"));
        assertThat(DateExpressionParser.parse(tokens("second()+1M"), dateTimeSettings).orElseThrow())
                .isEqualTo(ZonedDateTime.parse("2015-03-03T01:22:33.000Z"));
    }

    @Test
    void testBadDurationTokens() {
        assertBadDurationToken("1H", "'1H' is refused");
        assertBadDurationToken("99999999999999999999s", "too large");
        // These can be read, but take the time out of range.
        assertBadDurationToken("9223372036854775807s", "");
        assertBadDurationToken("9223372036854775807w", "");
    }

    // A period and a duration can't be in one literal.
    @Test
    void testPeriodAndDurationInOneLiteral() {
        assertReason("second()-1d2h3ms", "A period and a duration can't be in one literal, as in 1d2h3ms");
    }

    private void assertBadDurationToken(final String duration, final String message) {
        final DateTimeSettings dateTimeSettings = DateTimeSettings.builder().referenceTime(nowEpochMilli).build();
        assertThatThrownBy(() -> DateExpressionParser.parse(tokens("second()+" + duration), dateTimeSettings))
                .isInstanceOfSatisfying(TokenException.class, e ->
                        assertThat(e.getToken().getText()).isEqualTo(duration))
                .hasMessageContaining(message);
    }

    @Test
    void testDayAndWeekAcrossClockChange() {
        // The clocks go forward on 31 March 2024, so the day is 23 hours long in London, the zone of the query.
        final DateTimeSettings london = DateTimeSettings.builder()
                .referenceTime(nowEpochMilli)
                .timeZone(UserTimeZone.builder().use(Use.ID).id("Europe/London").build())
                .build();
        final String time = "2024-03-30T12:00:00.000+00:00";
        assertInstant(time + " + 1d", london, "2024-03-31T11:00:00Z");
        assertInstant(time + " + 24h", london, "2024-03-31T12:00:00Z");
        assertInstant(time + " + 1w", london, "2024-04-06T11:00:00Z");
    }

    @Test
    void testQueryZone() {
        // 23:30 on 30 June in UTC is 00:30 on 1 July in London.
        final DateTimeSettings london = DateTimeSettings.builder()
                .referenceTime(Instant.parse("2024-06-30T23:30:00Z").toEpochMilli())
                .timeZone(UserTimeZone.builder().use(Use.ID).id("Europe/London").build())
                .build();
        assertInstant("now()", london, "2024-06-30T23:30:00Z");
        assertInstant("day()", london, "2024-06-30T23:00:00Z");
        assertInstant("week()", london, "2024-06-30T23:00:00Z");
        assertInstant("month()", london, "2024-06-30T23:00:00Z");
        assertInstant("year()", london, "2024-01-01T00:00:00Z");
        // The clocks go back on 27 October.
        assertInstant("day()+5M", london, "2024-12-01T00:00:00Z");
        // A period follows the calendar in the time zone of the query, so a datetime with an offset is 00:30 on
        // 1 July in London, and 5 months later is 00:30 on 1 December, which is in GMT.
        assertInstant("2024-06-30T23:30:00.000Z+5M", london, "2024-12-01T00:30:00Z");
    }

    // A date term is any expression of no fields that gives a datetime, or a date, which is its midnight in the time
    // zone of the query. Text is first read as a datetime, by the one reader of them.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "floorTime(now(), 1h)|2024-06-30T23:00:00Z",
            "day() - 1w + 2h|2024-06-24T01:00:00Z",
            "2024-07-01|2024-06-30T23:00:00Z",
            "2024-07-01 + 1d|2024-07-01T23:00:00Z",
            "fromEpoch(1719820800000, 'ms')|2024-07-01T08:00:00Z",
            "if(true, day(), now())|2024-06-30T23:00:00Z",
            "(now())|2024-06-30T23:30:00Z"})
    void testExpressions(final String expression, final String expected) {
        final DateTimeSettings london = DateTimeSettings.builder()
                .referenceTime(Instant.parse("2024-06-30T23:30:00Z").toEpochMilli())
                .timeZone(UserTimeZone.builder().use(Use.ID).id("Europe/London").build())
                .build();
        assertInstant(expression, london, expected);
    }

    // The one reader of datetimes reads what the grammar doesn't, as a lower case t and z, of text that isn't in a
    // query.
    @Test
    void testTextIsReadByTheReaderFirst() {
        assertThat(DateExpressionParser.parse("2024-07-01t09:30:00z", nowEpochMilli).orElseThrow().toInstant())
                .isEqualTo(Instant.parse("2024-07-01T09:30:00Z"));
        assertThat(DateExpressionParser.parse(" 2024-07-01T09:30:00.1234567891Z ", nowEpochMilli).orElseThrow()
                .toInstant())
                .isEqualTo(Instant.parse("2024-07-01T09:30:00.123456789Z"));
    }

    @Test
    void testHourInZoneWithHalfHourOffset() {
        final DateTimeSettings kolkata = DateTimeSettings.builder()
                .referenceTime(Instant.parse("2024-06-30T23:45:00Z").toEpochMilli())
                .timeZone(UserTimeZone.builder().use(Use.ID).id("Asia/Kolkata").build())
                .build();
        assertInstant("hour()", kolkata, "2024-06-30T23:30:00Z");
    }

    @Test
    void testNoZoneIsUtc() {
        final DateTimeSettings noZone = DateTimeSettings.builder()
                .referenceTime(Instant.parse("2024-06-30T23:30:00Z").toEpochMilli())
                .build();
        assertInstant("day()", noZone, "2024-06-30T00:00:00Z");
    }

    @Test
    void testOffsets() {
        final DateTimeSettings noZone = DateTimeSettings.builder().referenceTime(nowEpochMilli).build();
        assertInstant("2024-07-01T09:00:00+01:00", noZone, "2024-07-01T08:00:00Z");
        // As formatDate() writes an offset.
        assertInstant("2024-07-01T09:00:00.000+0100", noZone, "2024-07-01T08:00:00Z");
        assertInstant("2024-07-01T09:00:00.000+0100-1d", noZone, "2024-06-30T08:00:00Z");
        assertInstant("2024-07-01T09:00:00.000-0530+1h", noZone, "2024-07-01T15:30:00Z");
    }

    @Test
    void testCompound() {
        final DateTimeSettings noZone = DateTimeSettings.builder().referenceTime(nowEpochMilli).build();
        assertInstant("second() - 1d - 2h3ms", noZone, "2015-02-01T23:22:32.997Z");
    }

    @Test
    void testUnreadableDurationsSayWhy() {
        assertReason("now()-1H", "'1H' is refused");
        assertReason("now() - 1H", "'1H' is refused");
        assertReason("now()-1mo", "'1mo' is refused");
        assertReason("now()-1d-1H", "'1H' is refused");
        assertReason("now()-1d2H", "'1d2' is refused");
        assertReason("2015-02-03T01:22:33.056Z+1D", "'1D' is refused");
        assertReason("2015-02-03T01:22:33.056-1H", "'1H' is refused");
        // The hyphens of a date that can't be read are not durations.
        assertReason("2015-02-03T99:22:33.056Z", "'2015-02-03T99:22:33.056Z' is not a date and time that there is");
        assertReason("yesterday", "can't name a field, as 'yesterday' does");
    }

    @Test
    void testGetMsGivesReason() {
        assertThatThrownBy(() -> DateExpressionParser.getMs("EventTime", "now()-1H"))
                .hasMessageStartingWith("Expected a standard date value for field \"EventTime\" but was given "
                                        + "string \"now()-1H\": '1H' is refused");
        assertThatThrownBy(() -> DateExpressionParser.getMs("EventTime", " "))
                .hasMessage("Expected a standard date value for field \"EventTime\" but was given string \" \": "
                            + "There is no date");
        assertThatThrownBy(() -> DateExpressionParser.getMs("EventTime", null))
                .hasMessage("Expected a standard date value for field \"EventTime\" but was given string \"null\": "
                            + "There is no date");
    }

    @Test
    void testUnreadableDateTokenSaysWhy() {
        final DateTimeSettings dateTimeSettings = DateTimeSettings.builder().referenceTime(nowEpochMilli).build();
        assertThatThrownBy(() -> DateExpressionParser.parse(tokens("2024-13-01T00:00:00Z-1d"), dateTimeSettings))
                .isInstanceOfSatisfying(TokenException.class, e ->
                        assertThat(e.getToken().getText()).isEqualTo("2024-13-01T00:00:00Z"))
                .hasMessageContaining("'2024-13-01T00:00:00Z' is not a date and time that there is");
    }

    @Test
    void testUnknownZone() {
        final DateTimeSettings unknown = DateTimeSettings.builder()
                .referenceTime(nowEpochMilli)
                .timeZone(UserTimeZone.builder().use(Use.ID).id("Mars/Base").build())
                .build();
        assertThatThrownBy(() -> DateExpressionParser.getMs("EventTime", "now()-1d", unknown))
                .hasMessageEndingWith("Unknown time zone 'Mars/Base'. Use a name such as Europe/London");
        assertThatThrownBy(() -> DateExpressionParser.getMs("EventTime", "2024-07-01T00:00:00", unknown))
                .hasMessageEndingWith("Unknown time zone 'Mars/Base'. Use a name such as Europe/London");
        assertThat(DateExpressionParser.getMs("EventTime", "2024-07-01T00:00:00Z", unknown))
                .isEqualTo(Instant.parse("2024-07-01T00:00:00Z").toEpochMilli());
    }

    // A date with no time is its midnight in the zone of the query, so a zone that is unknown is said to be where
    // the date is in the query.
    @Test
    void testUnknownZoneForADate() {
        final DateTimeSettings unknown = DateTimeSettings.builder()
                .referenceTime(nowEpochMilli)
                .timeZone(UserTimeZone.builder().use(Use.ID).id("Mars/Base").build())
                .build();
        assertThatThrownBy(() -> DateExpressionParser.parse(tokens("2024-07-01 + 1d"), unknown))
                .isInstanceOfSatisfying(TokenException.class, e ->
                        assertThat(e.getToken().getText()).isEqualTo("2024-07-01"))
                .hasMessageEndingWith("Unknown time zone 'Mars/Base'. Use a name such as Europe/London");
    }

    // The values of between and in are split at commas, but not at those of a function.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "day()|day()",
            "day() - 1w, day()|day() - 1w;day()",
            "floorTime(now(), 1d), now()|floorTime(now(), 1d);now()",
            "' a, b ', now()|' a, b ';now()",
            "makeDateTime(2024, 7, 1)|makeDateTime(2024, 7, 1)",
            // As String.split gives them, with no empty ones at the end.
            "a,,b,,|a;;b",
            "\"\"|"})
    void testSplitValues(final String value, final String expected) {
        assertThat(DateExpressionParser.splitValues(value))
                .containsExactly(expected == null
                        ? new String[0]
                        : expected.split(";", -1));
    }

    private void assertReason(final String expression, final String reason) {
        assertThatThrownBy(() -> DateExpressionParser.parse(expression, nowEpochMilli))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining(reason);
    }

    // Checks that text means the same time as it does when a query's where clause gives it as tokens.
    private static void assertInstant(final String expression,
                                      final DateTimeSettings dateTimeSettings,
                                      final String expected) {
        assertThat(DateExpressionParser.parse(expression, dateTimeSettings).orElseThrow().toInstant())
                .as(expression)
                .isEqualTo(Instant.parse(expected));
        assertThat(DateExpressionParser.parse(tokens(expression), dateTimeSettings).orElseThrow().toInstant())
                .as("Tokens of " + expression)
                .isEqualTo(Instant.parse(expected));
    }

    // The tokens of a StroomQL term's value, as the query language passes them on.
    private static List<AbstractToken> tokens(final String value) {
        return StructureBuilder.createBasic(Tokeniser.parse(value)).getChildren();
    }

    @Test
    public void testMissingTime() {
        testError("+1w", "A period is not a date and time. Add it to one, as in day() - 1w");
    }

    @Test
    public void testTwoTimes1() {
        testError("now()+now()", "Can't add a date to a date");
    }

    @Test
    public void testTwoTimes2() {
        testError("now() now()", "'now' is not expected here");
    }


    @Test
    public void testMissingSign1() {
        testError("now() 1w", "'1w' is not expected here");
    }

    @Test
    public void testMissingSign2() {
        testError("1w", "A period is not a date and time. Add it to one, as in day() - 1w");
    }

    private void testError(final String expression, final String expectedMessage) {
        DateTimeException dateTimeException = null;
        try {
            DateExpressionParser.parse(expression, nowEpochMilli).get();
        } catch (final DateTimeException e) {
            dateTimeException = e;
        }
        assertThat(dateTimeException.getMessage())
                .isEqualTo(expectedMessage);
    }
}
