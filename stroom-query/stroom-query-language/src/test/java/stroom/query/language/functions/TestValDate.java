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

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValDate {

    @Test
    void aDayInNoTimeZone() {
        final ValDate date = date(2024, 7, 1);
        assertThat(date).hasToString("2024-07-01");
        assertThat(date.type()).isEqualTo(Type.DATE);
        assertThat(date.type().getName()).isEqualTo("date");
        assertThat(date.getDate()).isEqualTo(LocalDate.of(2024, 7, 1));
        assertThat(date.unwrap()).isEqualTo(LocalDate.of(2024, 7, 1));
        assertThat(date).isEqualTo(date(2024, 7, 1)).hasSameHashCodeAs(date(2024, 7, 1));
    }

    // It is not the instant of its midnight, nor a number of days.
    @Test
    void isNotANumberNorADatetime() {
        final ValDate date = date(2024, 7, 1);
        assertThat(date.type().isNumber()).isFalse();
        assertThat(date.hasNumericValue()).isFalse();
        assertThat(date.toLong()).isNull();
        assertThat(date.toDouble()).isNull();
        assertThat(date.toBoolean()).isNull();
        assertThat(date).isNotEqualTo(ValDateTime.create("2024-07-01T00:00:00.000Z"));
    }

    @Test
    void yearsOneTo9999() {
        assertThat(ValDate.create(ValDate.MIN)).hasToString("0001-01-01");
        assertThat(ValDate.create(ValDate.MAX)).hasToString("9999-12-31");
        assertThat(ValDate.ofEpochDay(ValDate.create(ValDate.MIN).getEpochDay()))
                .isEqualTo(ValDate.create(ValDate.MIN));
        final LocalDate before = ValDate.MIN.minusDays(1);
        assertThatThrownBy(() -> ValDate.create(before))
                .isInstanceOf(ArithmeticException.class)
                .hasMessage("The date 0000-12-31 is not in the years 1 to 9999");
        final LocalDate after = ValDate.MAX.plusDays(1);
        assertThatThrownBy(() -> ValDate.create(after))
                .isInstanceOf(ArithmeticException.class)
                .hasMessage("The date +10000-01-01 is not in the years 1 to 9999");
    }

    @Test
    void storedAsDaysSince1970() {
        assertThat(date(1970, 1, 1).getEpochDay()).isZero();
        assertThat(date(1969, 12, 31).getEpochDay()).isEqualTo(-1);
        assertThat(date(2024, 7, 1).getEpochDay()).isEqualTo(19905);
        assertThat(ValDate.ofEpochDay(19905)).isEqualTo(date(2024, 7, 1));
    }

    @Test
    void sortsByDay() {
        final List<Val> values = new ArrayList<>(List.of(date(2024, 7, 1), date(1, 1, 1), date(2024, 1, 31),
                date(9999, 12, 31)));
        values.sort(date(2024, 7, 1).getDefaultComparator(false));
        assertThat(values).containsExactly(date(1, 1, 1), date(2024, 1, 31), date(2024, 7, 1), date(9999, 12, 31));
    }

    @Test
    void json() {
        final ValDate date = date(2024, 7, 1);
        final String json = JsonUtil.writeValueAsString(date);
        assertThat(json)
                .containsPattern("\"type\"\\s*:\\s*\"localDate\"")
                .containsPattern("\"epochDay\"\\s*:\\s*19905");
        assertThat(JsonUtil.readValue(json, Val.class)).isEqualTo(date);
    }

    // A datetime keeps the name it has always had between nodes.
    @Test
    void datetimeJsonIsAsItWas() {
        final ValDateTime dateTime = ValDateTime.create("2024-07-01T00:00:00.000Z");
        assertThat(JsonUtil.writeValueAsString(dateTime)).containsPattern("\"type\"\\s*:\\s*\"date\"");
        assertThat(JsonUtil.readValue(JsonUtil.writeValueAsString(dateTime), Val.class)).isEqualTo(dateTime);
    }

    @Test
    void fromJava() {
        assertThat(Val.create(LocalDate.of(2024, 7, 1))).isEqualTo(date(2024, 7, 1));
    }

    private static ValDate date(final int year, final int month, final int day) {
        return ValDate.create(LocalDate.of(year, month, day));
    }
}
