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

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestGroupValues {

    // A whole number that fits a long is a long, whatever its type.
    @Test
    void wholeNumbersAreLongs() {
        assertThat(GroupValues.keyForm(ValDouble.create(5.0))).isEqualTo(ValLong.create(5));
        assertThat(GroupValues.keyForm(ValFloat.create(5.0F))).isEqualTo(ValLong.create(5));
        assertThat(GroupValues.keyForm(ValInteger.create(5))).isEqualTo(ValLong.create(5));
        assertThat(GroupValues.keyForm(ValDecimal.create(new BigDecimal("5.000")))).isEqualTo(ValLong.create(5));
        assertThat(GroupValues.keyForm(ValDouble.create(-0.0))).isEqualTo(ValLong.create(0));
        assertThat(GroupValues.keyForm(ValLong.create(7))).isEqualTo(ValLong.create(7));
    }

    // Any other number is a decimal of its exact value where that fits, so equal numbers have one form.
    @Test
    void otherNumbersAreExactDecimals() {
        assertThat(GroupValues.keyForm(ValDouble.create(1.5)))
                .isEqualTo(ValDecimal.create(new BigDecimal("1.5")));
        assertThat(GroupValues.keyForm(ValDecimal.create(new BigDecimal("1.50"))))
                .isEqualTo(ValDecimal.create(new BigDecimal("1.5")));
        // A float is the double of its shortest text, which is too long for a decimal, so stays a double
        assertThat(GroupValues.keyForm(ValFloat.create(1.1F)))
                .isEqualTo(GroupValues.keyForm(ValDouble.create(1.1)));
        final Val tenth = ValDouble.create(0.1);
        assertThat(GroupValues.keyForm(tenth)).isSameAs(tenth);
        // The double 0.1 is not the decimal 0.1
        assertThat(GroupValues.keyForm(tenth))
                .isNotEqualTo(GroupValues.keyForm(ValDecimal.create(new BigDecimal("0.1"))));
        // Too big for a long
        assertThat(GroupValues.keyForm(ValDouble.create(1e20)))
                .isEqualTo(ValDecimal.create(new BigDecimal("100000000000000000000")));
    }

    // A double that isn't finite, and a value that isn't a number, is as it is.
    @Test
    void otherValuesAreAsTheyAre() {
        final Val nan = ValDouble.create(Double.NaN);
        final Val text = ValString.create("5");
        assertThat(GroupValues.keyForm(nan)).isSameAs(nan);
        assertThat(GroupValues.keyForm(text)).isSameAs(text);
        assertThat(GroupValues.keyForm(ValNull.INSTANCE)).isSameAs(ValNull.INSTANCE);
        assertThat(GroupValues.keyForm(null)).isNull();
    }

    /// A period is never keyed as a duration, so `P1D` and `24h` are two groups and never match as the keys of a
    /// join, though `1d` and `24h` are one duration, and `P2W` and `P14D` one period.
    @Test
    void periodsAreNeverKeyedAsDurations() {
        final Val day = ValPeriod.create(0, 0, 1);
        final Val hours = ValDuration.create(Duration.ofHours(24));
        assertThat(GroupValues.keyForm(day)).isSameAs(day);
        assertThat(GroupValues.keyForm(day)).isNotEqualTo(GroupValues.keyForm(hours));
        assertThat(GroupValues.joinKey(day)).isNotEqualTo(GroupValues.joinKey(hours));
        assertThat(GroupValues.joinKey(ValPeriod.create(0, 0, 7)))
                .isNotEqualTo(GroupValues.joinKey(ValDuration.create(Duration.ofDays(7))));
        assertThat(GroupValues.joinKey(ValDuration.create(Duration.ofDays(1)))).isEqualTo(GroupValues.joinKey(hours));
        assertThat(GroupValues.joinKey(ValPeriod.create(Period.ofWeeks(2))))
                .isEqualTo(GroupValues.joinKey(ValPeriod.create(0, 0, 14)));
        final Val month = ValPeriod.create(0, 1, 0);
        assertThat(GroupValues.keyForm(month)).isSameAs(month);
        assertThat(GroupValues.joinKey(month)).isNotEqualTo(GroupValues.joinKey(ValDuration.create(
                Duration.ofDays(30))));
        assertThat(GroupValues.joinRefusal(Type.DURATION, Type.PERIOD))
                .isEqualTo("The keys of a join must be of one kind, but are a duration and a period, which never "
                           + "match. A period has no fixed length");
        assertThat(GroupValues.joinRefusal(Type.PERIOD, Type.DURATION)).contains("A period has no fixed length");
        assertThat(GroupValues.joinRefusal(Type.PERIOD, Type.PERIOD)).isNull();
        assertThat(GroupValues.joinRefusal(Type.DURATION, Type.DURATION)).isNull();
        assertThat(GroupValues.joinRefusal(Type.DATETIME, Type.PERIOD)).contains("must be of one kind");
    }

    /// A date is never joined with a datetime, and the refusal names the date of the datetime first.
    @Test
    void dateAndDatetimeAreNeverJoined() {
        assertThat(GroupValues.joinRefusal(Type.DATE, Type.DATETIME))
                .isEqualTo("The keys of a join must be of one kind, but are a date and a datetime, which never "
                           + "match. Take the date of the datetime, as in date(x), or the start of the day of the "
                           + "date, as in startOfDay(x)");
        assertThat(GroupValues.joinRefusal(Type.DATETIME, Type.DATE)).contains("as in date(x)");
        final Val day = ValDate.create(LocalDate.parse("2024-07-01"));
        final Val midnight = ValDateTime.create(Instant.parse("2024-07-01T00:00:00Z"));
        assertThat(GroupValues.joinKey(day)).isNotEqualTo(GroupValues.joinKey(midnight));
        assertThat(GroupValues.keyForm(day)).isNotEqualTo(GroupValues.keyForm(midnight));
    }

    // A list is of the key forms of its values.
    @Test
    void listsAreOfKeyForms() {
        final ValList longs = ValList.create(Type.LONG, List.of(ValLong.create(1), ValLong.create(2)));
        assertThat(GroupValues.keyForm(longs)).isSameAs(longs);
        assertThat(GroupValues.keyForm(ValList.ofAny(List.of(ValDouble.create(1.0), ValLong.create(2)))))
                .isEqualTo(GroupValues.keyForm(ValList.ofAny(List.of(ValLong.create(1), ValLong.create(2)))));
    }
}
