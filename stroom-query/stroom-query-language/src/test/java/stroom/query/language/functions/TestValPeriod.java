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

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Period;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValPeriod {

    // A year is held as 12 months, and the days are kept as they are given.
    @Test
    void monthsAndDays() {
        final ValPeriod period = ValPeriod.create(0, 18, 40);

        assertThat(period.getMonths()).isEqualTo(18);
        assertThat(period.getDays()).isEqualTo(40);
        assertThat(period.toPeriod()).isEqualTo(Period.of(1, 6, 40));
        assertThat(period).hasToString("P1Y6M40D");
        assertThat(period).isEqualTo(Val.create(Period.of(0, 18, 40)));
        assertThat(period).isEqualTo(ValPeriod.create(1, 6, 40)).hasSameHashCodeAs(ValPeriod.create(1, 6, 40));
        assertThat(ValPeriod.create(1, -13, 0)).isEqualTo(ValPeriod.create(0, -1, 0)).hasToString("-P1M");
        assertThat(ValPeriod.create(0, 0, 14)).hasToString("P14D");
        assertThat(ValPeriod.create(0, 1, -3)).hasToString("P1M-3D");
        assertThat(ValPeriod.create(0, 0, 0)).hasToString("P0D");
        assertThat(period).isNotEqualTo(ValPeriod.create(0, 19, 10));
    }

    @Test
    void tooManyMonths() {
        assertThatThrownBy(() -> ValPeriod.create(Integer.MAX_VALUE, 0, 0))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> ValPeriod.create(1, Integer.MAX_VALUE, 0))
                .isInstanceOf(ArithmeticException.class);
    }

    // Not a number, so it has no numeric value, and no fixed length, so it has no milliseconds, whatever its parts.
    @Test
    void isNotANumber() {
        for (final ValPeriod period : List.of(ValPeriod.create(0, 0, 2), ValPeriod.create(1, 0, 2),
                ValPeriod.create(0, 1, 2), ValPeriod.create(0, 0, 0))) {
            assertThat(period.type().isNumber()).isFalse();
            assertThat(period.hasNumericValue()).isFalse();
            assertThat(period.toLong()).isNull();
            assertThat(period.toInteger()).isNull();
            assertThat(period.toDouble()).isNull();
            assertThat(period.toFloat()).isNull();
            assertThat(period.toBoolean()).isNull();
            assertThat(period.toNumber()).isNull();
        }
        assertThat(Millis.cutOff(ValPeriod.create(0, 0, 2))).isNull();
        assertThat(Millis.cutOffAsDouble(ValPeriod.create(0, 0, 2))).isNull();
        assertThat(Millis.cutOff(ValPeriod.create(0, 1, 2))).isNull();
    }

    // By months and then days, and never by an estimated length: a month is not counted as a number of days.
    @Test
    void sortsByMonthsAndThenDays() {
        final List<Val> sorted = List.of(
                ValPeriod.create(-1, 0, 0),
                ValPeriod.create(0, 0, 0),
                ValPeriod.create(0, 0, 30),
                ValPeriod.create(0, 0, 31),
                ValPeriod.create(0, 0, 366),
                ValPeriod.create(0, 1, 0),
                ValPeriod.create(0, 1, 1),
                ValPeriod.create(0, 2, 0),
                ValPeriod.create(1, 0, 0));
        final List<Val> reversed = new ArrayList<>(sorted.reversed());

        reversed.sort(ValComparators.getSortComparator(Type.PERIOD).orElseThrow());
        assertThat(reversed).isEqualTo(sorted);

        final List<Val> generic = new ArrayList<>(sorted.reversed());
        generic.sort(ValComparators.getComparator(false));
        assertThat(generic).isEqualTo(sorted);
    }

    @ParameterizedTest
    @CsvSource({
            "0,0,7,P7D",
            "0,3,0,P3M",
            "2,0,0,P2Y",
            "0,24,0,P2Y",
            "0,18,0,P1Y6M",
            "1,-12,5,P5D",
            "0,0,0,P0D",
            "1,2,3,P1Y2M3D",
            "0,-1,0,-P1M",
            "0,-1,-2,-P1M2D",
            "0,1,-3,'period(0, 1, -3)'"})
    void expressionText(final int years, final int months, final int days, final String expected) {
        final StringBuilder sb = new StringBuilder();
        ValPeriod.create(years, months, days).appendString(sb);

        assertThat(sb).hasToString(expected);
    }

    @Test
    void json() {
        final Val period = ValPeriod.create(1, -2, 3);

        final String json = JsonUtil.writeValueAsString(period);
        assertThat(JsonUtil.readValue(json, Val.class)).isEqualTo(period);
    }
}
