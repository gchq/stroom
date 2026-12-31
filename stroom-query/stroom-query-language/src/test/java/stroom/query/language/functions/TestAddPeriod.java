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

import java.text.ParseException;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAddPeriod {

    private static final ExpressionContext LONDON = DateFunctionTestUtil.at("Europe/London", "2024-07-01T12:00:00Z");

    private static Val time(final String text) {
        return ValDateTime.create(Instant.parse(text));
    }

    // A step is taken on the clock of the zone, and the day of the month is clamped.
    @Test
    void aDatetimeIsSteppedOnTheLocalCalendar() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LONDON, "addPeriod(${field}, P1M)", time("2024-01-31T09:00:00Z")))
                .hasToString("2024-02-29T09:00:00.000Z");
        // The clocks go forward on 31 March, so the same reading of the clock is an hour less of real time.
        assertThat(DateFunctionTestUtil.eval(LONDON, "addPeriod(${field}, P1D)", time("2024-03-30T09:00:00Z")))
                .hasToString("2024-03-31T08:00:00.000Z");
        assertThat(DateFunctionTestUtil.eval(LONDON, "addPeriod(${field}, P1D, 'UTC')", time("2024-03-30T09:00:00Z")))
                .hasToString("2024-03-31T09:00:00.000Z");
        assertThat(DateFunctionTestUtil.eval(LONDON, "addPeriod(${field}, -P1Y2M)", time("2024-07-01T12:00:00Z")))
                .hasToString("2023-05-01T12:00:00.000Z");
    }

    // A reading that the clocks skip moves forward by the gap.
    @Test
    void aReadingThatTheClocksSkipMovesForward() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LONDON, "addPeriod(${field}, P1D)", time("2024-03-30T01:30:00Z")))
                .hasToString("2024-03-31T01:30:00.000Z");
    }

    @Test
    void aDateIsSteppedWithNoZone() throws ParseException {
        final Val val = DateFunctionTestUtil.eval(
                LONDON, "addPeriod(${field}, P1M)", ValDate.create(LocalDate.of(2024, 1, 31)));
        assertThat(val).isEqualTo(ValDate.create(LocalDate.of(2024, 2, 29)));
        final Val withZone = DateFunctionTestUtil.eval(
                LONDON, "addPeriod(${field}, P1M, 'UTC')", ValDate.create(LocalDate.of(2024, 1, 31)));
        assertThat(withZone.toString()).contains("A date has no time zone, so 'addPeriod' takes none with one");
    }

    // The period and the zone can come from a row.
    @Test
    void thePeriodAndTheZoneOfARow() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(
                LONDON, "addPeriod(datetime('2024-03-30T09:00:00Z'), ${field})", ValPeriod.create(0, 0, 1)))
                .hasToString("2024-03-31T08:00:00.000Z");
        assertThat(DateFunctionTestUtil.eval(
                LONDON, "addPeriod(datetime('2024-03-30T09:00:00Z'), P1D, ${field})", ValString.create("UTC")))
                .hasToString("2024-03-31T09:00:00.000Z");
        assertThat(DateFunctionTestUtil.eval(
                LONDON, "addPeriod(datetime('2024-03-30T09:00:00Z'), P1D, ${field})", ValString.create("")))
                .isEqualTo(ValNull.INSTANCE);
        assertThat(DateFunctionTestUtil.eval(
                LONDON, "addPeriod(datetime('2024-03-30T09:00:00Z'), ${field})", ValNull.INSTANCE))
                .isEqualTo(ValNull.INSTANCE);
    }

    // A duration is exact time, which is added with '+'.
    @Test
    void aDurationIsRefused() throws ParseException {
        final String message = "'addPeriod' takes a period, as P1D or P1M, and not a duration. A duration is exact "
                               + "time, and is added with '+', as in Time + 1h";
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(LONDON, "addPeriod(now(), 1h)", ValNull.INSTANCE))
                .hasMessageContaining(message);
        assertThat(DateFunctionTestUtil.eval(LONDON, "addPeriod(now(), ${field})", ValDuration.create(1)).toString())
                .contains(message);
    }

    @Test
    void aResultOutOfRangeIsAnError() throws ParseException {
        final Val val = DateFunctionTestUtil.eval(
                LONDON, "addPeriod(${field}, P1D, 'UTC')", time("9999-12-31T09:00:00Z"));
        assertThat(val.type()).isEqualTo(Type.ERR);
        assertThat(val.toString()).contains("is not in the years 1 to 9999");
    }
}
