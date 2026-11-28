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
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValDecimal {

    // So that values that are equal are stored and grouped as one.
    @Test
    void eachValueHasOneForm() {
        assertThat(decimal("1.50")).isEqualTo(decimal("1.5")).hasSameHashCodeAs(decimal("1.5"));
        assertThat(decimal("1.50").getValue().scale()).isEqualTo(1);
        assertThat(decimal("1e3")).isEqualTo(decimal("1000"));
        assertThat(decimal("1e3").getValue().scale()).isZero();
        assertThat(decimal("-0.00")).isEqualTo(decimal("0"));
        assertThat(decimal("-0.00").getValue()).isSameAs(BigDecimal.ZERO);
    }

    @Test
    void shownAsItsDigits() {
        assertThat(decimal("0.10")).hasToString("0.1");
        assertThat(decimal("1e37")).hasToString("10000000000000000000000000000000000000");
        assertThat(decimal("1e-38")).hasToString("0.00000000000000000000000000000000000001");
        assertThat(decimal("-5")).hasToString("-5");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e38", "123456789012345678901234567890123456789", "1e-39",
            "0.123456789012345678901234567890123456789"})
    void tooManyDigits(final String text) {
        final BigDecimal value = new BigDecimal(text);
        assertThatThrownBy(() -> ValDecimal.create(value))
                .isInstanceOf(ArithmeticException.class)
                .hasMessageContaining("doesn't fit 38 digits");
    }

    @Test
    void isANumber() {
        final ValDecimal decimal = decimal("-5.7");
        assertThat(decimal.type()).isEqualTo(Type.DECIMAL);
        assertThat(decimal.type().isNumber()).isTrue();
        assertThat(decimal.hasNumericValue()).isTrue();
        assertThat(decimal.hasFractionalPart()).isTrue();
        assertThat(decimal("5").hasFractionalPart()).isFalse();
        assertThat(decimal.toDouble()).isEqualTo(-5.7);
        assertThat(decimal.toLong()).isEqualTo(-5L);
        assertThat(decimal.toBoolean()).isTrue();
        assertThat(decimal("0").toBoolean()).isFalse();
        assertThat(decimal.unwrap()).isEqualTo(new BigDecimal("-5.7"));
    }

    // Its fraction is dropped towards zero, and a value that doesn't fit is null, as it is never wrapped.
    @Test
    void asLong() {
        assertThat(decimal("-5.7").toLong()).isEqualTo(-5L);
        assertThat(decimal("9223372036854775807.9").toLong()).isEqualTo(Long.MAX_VALUE);
        assertThat(decimal("-9223372036854775808").toLong()).isEqualTo(Long.MIN_VALUE);
        assertThat(decimal("9223372036854775808").toLong()).isNull();
        assertThat(decimal("18446744073709551616").toLong()).isNull();
        assertThat(decimal("2147483647.5").toInteger()).isEqualTo(Integer.MAX_VALUE);
        assertThat(decimal("2147483648").toInteger()).isNull();
    }

    // Exactly, and not as longs or doubles, which would lose what a decimal is for.
    @Test
    void comparedWithOtherNumbers() {
        final Comparator<Val> comparator = ValComparators.GENERIC_CASE_SENSITIVE_COMPARATOR;
        assertThat(comparator.compare(decimal("18446744073709551616"), ValLong.create(0))).isPositive();
        assertThat(comparator.compare(decimal("9223372036854775808"), ValLong.create(5))).isPositive();
        assertThat(comparator.compare(ValLong.create(Long.MAX_VALUE), decimal("9223372036854775808")))
                .isNegative();
        assertThat(comparator.compare(decimal("1.00000000000000000001"), ValLong.create(1))).isPositive();
        assertThat(comparator.compare(decimal("5"), ValLong.create(5))).isZero();
        assertThat(comparator.compare(decimal("5"), ValInteger.create(5))).isZero();
        // A double as its shortest text, so 0.1 is the decimal 0.1.
        assertThat(comparator.compare(decimal("0.1"), ValDouble.create(0.1))).isZero();
        assertThat(comparator.compare(decimal("0.10000000000000001"), ValDouble.create(0.1))).isPositive();
        // A float is compared by its own shortest text, as it is shown.
        assertThat(comparator.compare(decimal("0.1"), ValFloat.create(0.1F))).isZero();
        assertThat(comparator.compare(ValFloat.create(0.1F), decimal("0.10000000149011612"))).isNegative();
        assertThat(comparator.compare(ValDouble.create(-2.5), decimal("-2.4"))).isNegative();
        // Text by its exact value, not one that is cut to a whole number.
        assertThat(comparator.compare(decimal("1.2"), ValString.create("1.5"))).isNegative();
        assertThat(comparator.compare(decimal("1"), ValString.create("1.5"))).isNegative();
        assertThat(comparator.compare(decimal("1.5"), ValString.create("1.5"))).isZero();
        // A duration by its milliseconds, with any part of one, until a mix of types is refused.
        assertThat(comparator.compare(decimal("1.2"), ValDuration.create(Duration.ofNanos(1_500_000L)))).isNegative();
        assertThat(comparator.compare(decimal("1.5"), ValDuration.create(Duration.ofNanos(1_500_000L)))).isZero();
    }

    @Test
    void sortsByValue() {
        final List<Val> values = new ArrayList<>(List.of(decimal("10"), decimal("-1.5"), decimal("2"),
                decimal("0.1")));
        values.sort(decimal("0").getDefaultComparator(false));
        assertThat(values).containsExactly(decimal("-1.5"), decimal("0.1"), decimal("2"), decimal("10"));
    }

    @Test
    void json() {
        final ValDecimal decimal = decimal("12345678901234567890123456789.012345678");
        final String json = JsonUtil.writeValueAsString(decimal);
        assertThat(JsonUtil.readValue(json, Val.class)).isEqualTo(decimal);
    }

    @Test
    void fromJava() {
        assertThat(Val.create(new BigDecimal("1.50"))).isEqualTo(decimal("1.5"));
    }

    private static ValDecimal decimal(final String text) {
        return ValDecimal.create(new BigDecimal(text));
    }
}
