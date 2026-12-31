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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.text.ParseException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestPeriodFunction {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "period(1, 2, 3)    | 1  | 2  | 3",
            "period(0, 0, 0)    | 0  | 0  | 0",
            "period(0, 1, -3)   | 0  | 1  | -3",
            "period(-1, 0, 0)   | -1 | 0  | 0",
            "period(0, 14, 0)   | 0  | 14 | 0",
            "period(0, 0, 14)   | 0  | 0  | 14",
            "PERIOD(1, 0, 0)    | 1  | 0  | 0"})
    void periodFromNumbers(final String expression,
                           final int years,
                           final int months,
                           final int days) throws ParseException {
        assertThat(eval(expression, ValNull.INSTANCE)).isEqualTo(ValPeriod.create(years, months, days));
    }

    // A period of mixed signs has no literal, so is written with the function, and is read back as the same value.
    @Test
    void mixedSignsAreWrittenWithTheFunction() throws ParseException {
        final Val period = ValPeriod.create(0, 1, -3);
        final StringBuilder written = new StringBuilder();
        period.appendString(written);

        assertThat(written.toString()).isEqualTo("period(0, 1, -3)");
        assertThat(eval(written.toString(), ValNull.INSTANCE)).isEqualTo(period);
    }

    @Test
    void numbersOfFields() throws ParseException {
        assertThat(eval("period(0, ${field}, 0)", ValLong.create(2))).isEqualTo(ValPeriod.create(0, 2, 0));
        assertThat(eval("period(0, ${field}, 0)", ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("period(0, ${field}, 0)", ValDouble.create(1.5)).type().isError()).isTrue();
        assertThat(eval("period(0, ${field}, 0)", ValString.create("P1M")).type().isError()).isTrue();
    }

    // All three numbers are needed, as one number alone wouldn't say its unit.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "period()                    | needs years, months and days",
            "period(1)                   | needs years, months and days",
            "period(1, 2)                | needs years, months and days",
            "period(1, count())          | needs years, months and days",
            "period(1, 2, 3, 4)          | period",
            "period(1.5, 0, 0)           | takes a long as its 1st argument, but is given a double",
            "period('P1M', 0, 0)         | takes a long as its 1st argument, but is given a string",
            "period(0, 0, 99999999999)   | days",
            "period(2147483647, 12, 0)   | period"})
    void badConstantIsRefused(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression, ValNull.INSTANCE))
                .isInstanceOfAny(ParseException.class, RuntimeException.class)
                .hasMessageContaining(message);
    }

    private static Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field);
    }
}
