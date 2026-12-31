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

package stroom.query.common.v2;

import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.Format;
import stroom.query.api.UserTimeZone;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestComparatorFactory {

    private static final DateTimeSettings UTC = DateTimeSettings.builder().timeZone(UserTimeZone.utc()).build();

    // With no format, values are in order of kind first, nulls first and errors last.
    @Test
    void noFormatIsInOrderOfKind() {
        assertSorted(Column.builder().build(), List.of(
                ValNull.INSTANCE,
                ValLong.create(3),
                ValLong.create(100),
                ValDuration.create(Duration.ofSeconds(1)),
                ValPeriod.create(0, 0, 1),
                ValString.create("20"),
                ValString.create("foo"),
                ValErr.create("bad")));
    }

    // Numbers are in order by their exact values, whatever their types: the double 0.1 is a little more than a
    // tenth, so after the decimal.
    @Test
    void numbersAreInOrderExactly() {
        assertSorted(Column.builder().build(), List.of(
                ValDecimal.create(new BigDecimal("0.10000000000000000001")),
                ValDouble.create(0.1),
                ValLong.create(1),
                ValDouble.create(1.5),
                ValLong.create(9_007_199_254_740_993L),
                ValDecimal.create(new BigDecimal("9007199254740993.5"))));
    }

    // Periods have no <, but are put in order by months and then days.
    @Test
    void periodsAreByMonthsThenDays() {
        assertSorted(Column.builder().build(), List.of(
                ValPeriod.create(0, 0, 1),
                ValPeriod.create(0, 0, 400),
                ValPeriod.create(0, 1, 0),
                ValPeriod.create(0, 2, 0),
                ValPeriod.create(1, 0, 0)));
    }

    // A date is at its midnight in the time zone of the table, among datetimes.
    @Test
    void datesAreAmongDatetimes() {
        assertSorted(Column.builder().build(), List.of(
                ValDateTime.create(Instant.parse("2024-06-30T23:00:00Z")),
                ValDate.create(LocalDate.of(2024, 7, 1)),
                ValDateTime.create(Instant.parse("2024-07-01T00:00:01Z"))));
    }

    // Lists are by their values, one by one, and a list that starts another is first.
    @Test
    void listsAreByTheirValues() {
        assertSorted(Column.builder().build(), List.of(
                ValList.create(Type.LONG, List.of(ValLong.create(1))),
                ValList.create(Type.LONG, List.of(ValLong.create(1), ValLong.create(2))),
                ValList.create(Type.LONG, List.of(ValLong.create(2)))));
    }

    // A column's format says how its values are read, as its filters read them, and what can't be read is with the
    // nulls.
    @Test
    void formatReadsTheValues() {
        assertSorted(Column.builder().format(Format.DURATION).build(), List.of(
                ValString.create("apple"),
                ValDuration.create(-5),
                ValLong.create(1_000L),
                ValString.create("5s"),
                ValDuration.create(9_000L),
                ValString.create("PT1H"),
                ValDuration.create(Duration.ofDays(1)),
                ValErr.create("bad")));
        // A period is not a duration, of days or not, so is with what can't be read.
        assertSorted(Column.builder().format(Format.DURATION).build(), List.of(
                ValPeriod.create(0, 0, 1),
                ValDuration.create(-5),
                ValDuration.create(9_000L)));
        assertSorted(Column.builder().format(Format.NUMBER).build(), List.of(
                ValString.create("lots"),
                ValString.create("2.5"),
                ValLong.create(3),
                ValString.create("20")));
        // Text is in order of the text shown, so the number 100 is before 20
        assertSorted(Column.builder().format(Format.TEXT).build(), List.of(
                ValLong.create(100),
                ValLong.create(20),
                ValLong.create(3)));
        assertSorted(Column.builder().format(Format.DATE_TIME).build(), List.of(
                ValString.create("never"),
                ValString.create("2024-07-01T00:00:00Z"),
                ValDateTime.create(Instant.parse("2024-07-02T00:00:00Z"))));
    }

    // A column of datetimes shows whole-number text as milliseconds, so it is in order as they are.
    @Test
    void millisTextInADateTimeColumn() {
        assertSorted(Column.builder().format(Format.DATE_TIME).build(), List.of(
                ValString.create("never"),
                ValString.create("1600000000000"),
                ValDateTime.create(Instant.ofEpochMilli(1_650_000_000_000L)),
                ValString.create("1700000000000")));
    }

    // A column of numbers shows a boolean as 1 or 0, so they are in order as they are shown. A period is no number,
    // of days or not, so is with what can't be read.
    @Test
    void periodsAndBooleansInANumberColumn() {
        assertSorted(Column.builder().format(Format.NUMBER).build(), List.of(
                ValPeriod.create(1, 0, 0),
                ValBoolean.create(false),
                ValBoolean.create(true),
                ValLong.create(2),
                ValLong.create(100_000_000L)));
        assertSorted(Column.builder().format(Format.NUMBER).build(), List.of(
                ValPeriod.create(0, 0, 3),
                ValBoolean.create(false),
                ValLong.create(2)));
    }

    // A table whose time zone can't be used still sorts, with a date at its midnight in UTC.
    @Test
    void timeZoneThatCantBeUsed() {
        final DateTimeSettings broken = DateTimeSettings.builder().timeZone(UserTimeZone.fromId(null)).build();
        final List<Val> expected = List.of(
                ValDateTime.create(Instant.parse("2024-06-30T23:00:00Z")),
                ValDate.create(LocalDate.of(2024, 7, 1)),
                ValString.create("a"));
        final List<Val> values = new ArrayList<>(expected.reversed());
        values.sort(ComparatorFactory.create(Column.builder().build(), broken));
        assertThat(values).isEqualTo(expected);
    }

    // Text is in order ignoring case, as sorts always have been, until a sort can say otherwise.
    @Test
    void textIgnoresCase() {
        assertSorted(Column.builder().build(), List.of(
                ValString.create("apple"),
                ValString.create("Banana"),
                ValString.create("cherry")));
    }

    private static void assertSorted(final Column column, final List<Val> expected) {
        final List<Val> values = new ArrayList<>(expected.reversed());
        values.sort(ComparatorFactory.create(column, UTC));
        assertThat(values).isEqualTo(expected);
    }
}
