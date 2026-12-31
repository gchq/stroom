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
import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.ParseException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// `today()`, the `startOf…()` functions, `addPeriod()`, `floorClock()` and `ceilingClock()` on the values of
/// rows. What they give for constants is in the table of cases, `expressions.md`.
class TestAbstractStartOf {

    private static final Val TIME = ValDateTime.create(Instant.parse("2024-08-15T09:45:00Z"));
    private static final Val DAY = ValDate.create(LocalDate.of(2024, 8, 15));

    // In London, an hour ahead of UTC in August, where the time now is 12:00Z on 1 July 2024.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "startOfHour(${field})|2024-08-15T09:00:00.000Z",
            "startOfDay(${field})|2024-08-14T23:00:00.000Z",
            "startOfWeek(${field})|2024-08-11T23:00:00.000Z",
            "startOfMonth(${field})|2024-07-31T23:00:00.000Z",
            "startOfQuarter(${field})|2024-06-30T23:00:00.000Z",
            "startOfYear(${field})|2024-01-01T00:00:00.000Z",
            "startOfDay(${field}, 'UTC')|2024-08-15T00:00:00.000Z",
            "startOfMonth(${field}, 'Asia/Tokyo')|2024-07-31T15:00:00.000Z",
            "startOfHour(${field}, 'Asia/Kolkata')|2024-08-15T09:30:00.000Z",
            "addPeriod(${field}, P1M)|2024-09-15T09:45:00.000Z",
            "addPeriod(${field}, -P1D, 'UTC')|2024-08-14T09:45:00.000Z",
            "${field} + P1M|2024-09-15T09:45:00.000Z",
            "floorClock(${field}, 8h, 6h)|2024-08-15T05:00:00.000Z",
            "ceilingClock(${field}, 8h, 6h)|2024-08-15T13:00:00.000Z",
            "floorClock(${field}, 8h, 6h, 'UTC')|2024-08-15T06:00:00.000Z",
            "floorClock(${field}, 15m)|2024-08-15T09:45:00.000Z"})
    void datetimesOfRows(final String expression, final String expected) throws ParseException {
        final Val val = eval(expression, TIME);
        assertThat(val.type()).isEqualTo(Type.DATETIME);
        assertThat(val).hasToString(expected);
    }

    // A date gives a date, but for the start of a day, which is how a date becomes a datetime.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "startOfDay(${field})|datetime|2024-08-14T23:00:00.000Z",
            "startOfDay(${field}, 'UTC')|datetime|2024-08-15T00:00:00.000Z",
            "startOfWeek(${field})|date|2024-08-12",
            "startOfMonth(${field})|date|2024-08-01",
            "startOfQuarter(${field})|date|2024-07-01",
            "startOfYear(${field})|date|2024-01-01",
            "addPeriod(${field}, P1M)|date|2024-09-15",
            "${field} - P1D|date|2024-08-14"})
    void datesOfRows(final String expression, final String type, final String expected) throws ParseException {
        final Val val = eval(expression, DAY);
        assertThat(val.type().getName()).isEqualToIgnoringCase(type);
        assertThat(val).hasToString(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "startOfHour(${field})|A date has no time of day, so 'startOfHour' takes a datetime. The start of its "
            + "day is startOfDay(Day)",
            "floorClock(${field}, 1h)|A date has no time of day, so 'floorClock' takes a datetime",
            "startOfMonth(${field}, 'UTC')|A date has no time zone, so 'startOfMonth' takes none with one",
            "addPeriod(${field}, P1D, 'UTC')|A date has no time zone, so 'addPeriod' takes none with one",
            "${field} + 1d|Can't add a date and a duration, as a date has no time of day"})
    void datesOfRowsThatAreNotTaken(final String expression, final String message) throws ParseException {
        final Val val = eval(expression, DAY);
        assertThat(val.type()).isEqualTo(Type.ERR);
        assertThat(val.toString()).contains(message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"startOfHour(${field})", "startOfDay(${field})", "startOfWeek(${field})",
            "startOfMonth(${field})", "startOfQuarter(${field})", "startOfYear(${field})",
            "addPeriod(${field}, P1D)", "floorClock(${field}, 1h)", "ceilingClock(${field}, 1h)",
            "startOfDay(${field}, 'UTC')", "floorClock(now(), ${field})", "addPeriod(now(), ${field})"})
    void nullsAndErrorsAreKept(final String expression) throws ParseException {
        assertThat(eval(expression, ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval(expression, ValErr.create("bad"))).isEqualTo(ValErr.create("bad"));
    }

    // A value of a row that is not a date or a datetime is an error for the row.
    @Test
    void otherValuesOfRowsAreErrors() throws ParseException {
        for (final Val val : new Val[]{ValLong.create(5), ValDuration.create(1), ValPeriod.create(0, 0, 1),
                ValBoolean.TRUE}) {
            assertThat(eval("startOfDay(${field}, 'UTC')", val).type()).as(val.toString()).isEqualTo(Type.ERR);
            assertThat(eval("addPeriod(${field}, P1D)", val).type()).as(val.toString()).isEqualTo(Type.ERR);
            assertThat(eval("floorClock(${field}, 1h)", val).type()).as(val.toString()).isEqualTo(Type.ERR);
        }
        assertThat(eval("startOfDay(${field}, 'UTC')", ValString.create("2024-08-15")).toString())
                .contains("Read text, as in startOfDay(parseDatetime(x))");
    }

    // Text is always a time zone, so the only value of a row, whose type is not known until it is read, is a time
    // zone where it is text, and the start is that of the time now. A blank one gives null.
    @Test
    void theOnlyValueOfARowThatIsTextIsAZone() throws ParseException {
        assertThat(eval("startOfDay(${field})", ValString.create("Asia/Tokyo")))
                .hasToString("2024-06-30T15:00:00.000Z");
        assertThat(eval("startOfMonth(${field})", ValString.create("UTC"))).hasToString("2024-07-01T00:00:00.000Z");
        assertThat(eval("startOfHour(${field})", ValString.create("Asia/Kolkata")))
                .hasToString("2024-07-01T11:30:00.000Z");
        assertThat(eval("startOfDay(${field})", ValString.create(""))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("startOfDay(${field})", ValString.create("2024-08-15")).toString())
                .contains("'2024-08-15' is not a time zone");
    }

    // The size and the start of buckets on the local clock, and the number of steps of a period, can come from a
    // row, where one outside its limits is an error for the row.
    @Test
    void sizesOfRows() throws ParseException {
        final String floorClock = "floorClock(datetime('2024-08-15T09:45:00Z'), ${field})";
        assertThat(eval(floorClock, ValDuration.create(3_600_000L))).hasToString("2024-08-15T09:00:00.000Z");
        assertThat(eval(floorClock, ValDuration.create(7L * 3_600_000L)).toString())
                .contains("The size of 'floorClock' is a positive duration that divides 24 hours");
        assertThat(eval(floorClock, ValPeriod.create(0, 0, 1)).toString())
                .contains("The size of 'floorClock' is a duration, and not a period");
        assertThat(eval("floorClock(datetime('2024-08-15T09:45:00Z'), 8h, ${field})",
                ValDuration.create(24L * 3_600_000L)).toString())
                .contains("The start of 'floorClock' is a duration from 0s up to, and not including, 24h");
        // A third value of a row that is text is a time zone.
        assertThat(eval("floorClock(datetime('2024-08-15T09:45:00Z'), 8h, ${field})",
                ValString.create("Asia/Tokyo"))).hasToString("2024-08-15T07:00:00.000Z");
        // Before a time zone it is the start, which text is not, and the zone is not left out.
        assertThat(eval("floorClock(datetime('2024-08-15T09:45:00Z'), 8h, ${field}, 'UTC')",
                ValString.create("Asia/Tokyo")).toString())
                .contains("The start of 'floorClock' is a duration, and not a string");
        assertThat(eval("floorClock(datetime('2024-08-15T09:45:00Z'), 8h, ${field}, 'UTC')",
                ValDuration.create(6L * 3_600_000L))).hasToString("2024-08-15T06:00:00.000Z");

        // Midday on the clock of London, which is an hour ahead of UTC by the end of March.
        assertThat(eval("datetime('2024-01-31T12:00:00Z') + ${field} * P1M", ValLong.create(2)))
                .hasToString("2024-03-31T11:00:00.000Z");
        assertThat(eval("date('2024-01-31') + ${field} * P1D", ValLong.create(2))).hasToString("2024-02-02");
        assertThat(eval("datetime('2024-01-31T12:00:00Z') - ${field} * P1M", ValDouble.create(2.5)).toString())
                .contains("A period is multiplied by a whole number only, which 2.5 is not");
        assertThat(eval("addPeriod(datetime('2024-01-31T12:00:00Z'), ${field})", ValDuration.create(1)).toString())
                .contains("'addPeriod' takes a period, as P1D or P1M, and not a duration");
    }

    // A time zone of a row is data, so is read in any form that data is in, and a blank one gives null.
    @Test
    void zoneOfEachRow() throws ParseException {
        final String expression = "startOfDay(datetime('2024-08-15T09:45:00Z'), ${field})";
        assertThat(eval(expression, ValString.create("America/New_York"))).hasToString("2024-08-15T04:00:00.000Z");
        assertThat(eval(expression, ValString.create("-0400"))).hasToString("2024-08-15T04:00:00.000Z");
        assertThat(eval(expression, ValString.create(""))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval(expression, ValString.create("Mars/Base")).toString())
                .contains("'Mars/Base' is not a time zone");
    }

    // Text is always a time zone, so the text of a field as the only argument is read as one, and the author is
    // told that a value was probably meant. The query still runs.
    @Test
    void theOnlyArgumentOfTextIsAZoneAndIsHinted() throws ParseException {
        final ExpressionContext context = context();
        final Expression expression = parse(context, "startOfDay(toString(${field}))");
        assertThat(context.getHints().list()).hasSize(1);
        assertThat(context.getHints().list().getFirst().toString())
                .contains("The only argument of 'startOfDay' is text, so is read as a time zone",
                        "startOfDay(parseDatetime(x))");
        assertThat(eval(expression, ValString.create("Asia/Tokyo"))).hasToString("2024-06-30T15:00:00.000Z");

        // A zone that is written, and a value that is not text, are not hinted.
        for (final String written : new String[]{"startOfDay('UTC')", "startOfDay(${field})", "startOfDay()",
                "startOfDay(now(), toString(${field}))"}) {
            final ExpressionContext other = context();
            parse(other, written);
            assertThat(other.getHints().isEmpty()).as(written).isTrue();
        }
    }

    // The time now and the date now are worked out once, from the time that the search started.
    @Test
    void theTimeNowIsThatOfTheSearch() throws ParseException {
        assertThat(eval("now()", ValNull.INSTANCE)).hasToString("2024-07-01T12:00:00.000Z");
        assertThat(eval("today()", ValNull.INSTANCE)).isEqualTo(ValDate.create(LocalDate.of(2024, 7, 1)));
        assertThat(eval("today(${field})", ValString.create("Pacific/Kiritimati")))
                .isEqualTo(ValDate.create(LocalDate.of(2024, 7, 2)));
        assertThat(eval("today(${field})", ValString.create(""))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("startOfDay()", ValNull.INSTANCE)).hasToString("2024-06-30T23:00:00.000Z");
        assertThat(eval("startOfHour()", ValNull.INSTANCE)).hasToString("2024-07-01T12:00:00.000Z");
    }

    // A time zone of the query that is not known is refused where the function that needs it is written.
    @Test
    void anUnknownZoneOfTheQueryIsRefused() {
        for (final String expression : new String[]{"startOfDay()", "startOfHour()", "startOfYear()"}) {
            assertThatThrownBy(() -> parse(DateFunctionTestUtil.UNKNOWN_ZONE, expression))
                    .as(expression)
                    .isInstanceOf(TokenException.class)
                    .hasMessageContaining("'Mars/Base' is not a time zone that is known");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "startOfDay(${field}, 'Europe/London')",
            "startOfMonth()",
            "today('UTC')",
            "addPeriod(${field}, P1M, 'UTC')",
            "floorClock(${field}, 8h, 6h, 'Europe/London')",
            "ceilingClock(${field}, 15m)"})
    void textOfTheExpressionIsParsedTheSame(final String expression) throws ParseException {
        assertThat(parse(context(), expression).toString()).isEqualTo(expression);
    }

    private static ExpressionContext context() {
        return ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder()
                        .timeZone(UserTimeZone.fromId("Europe/London"))
                        .referenceTime(Instant.parse("2024-07-01T12:00:00Z").toEpochMilli())
                        .build())
                .build();
    }

    private static Val eval(final String input, final Val field) throws ParseException {
        return eval(parse(context(), input), field);
    }

    private static Val eval(final Expression expression, final Val field) {
        expression.setStaticMappedValues(Map.of());
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        expression.addValueReferences(valueReferenceIndex);
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();
        final Generator generator = expression.createGenerator();
        generator.set(new Val[]{field}, storedValues);
        return generator.eval(storedValues, null);
    }

    private static Expression parse(final ExpressionContext context, final String input) throws ParseException {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("field");
        return new ExpressionParser(new ParamFactory(Map.of())).parse(context, fieldIndex, input);
    }
}
