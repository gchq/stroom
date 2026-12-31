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
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDurationFunction {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "duration(1)               | PT1H",
            "duration(1, 30)           | PT1H30M",
            "duration(1, 30, 15)       | PT1H30M15S",
            "duration(0, 0, 0, 1)      | PT0.000000001S",
            "duration(0)               | PT0S",
            "duration(24)              | PT24H",
            "duration(-1, -30)         | PT-1H-30M",
            "duration(1, -30)          | PT30M",
            "duration(0, 90)           | PT1H30M",
            "duration(1.5)             | PT1H30M",
            "duration(0, 0, 0.5)       | PT0.5S",
            "duration(0, 0, 0, 0.5)    | PT0.000000001S",
            "duration(0, 0, 0, 0.4)    | PT0S",
            "DURATION(2)               | PT2H"})
    void durationFromNumbers(final String expression, final Duration expected) throws ParseException {
        assertThat(eval(expression, ValNull.INSTANCE)).isEqualTo(ValDuration.create(expected));
    }

    @Test
    void numbersOfFields() throws ParseException {
        assertThat(eval("duration(${field})", ValLong.create(2))).isEqualTo(ValDuration.create(Duration.ofHours(2)));
        assertThat(eval("duration(0, ${field})", ValDouble.create(1.5)))
                .isEqualTo(ValDuration.create(Duration.ofSeconds(90)));
        assertThat(eval("duration(${field})", ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval("duration(${field})", ValString.create("1h")).type().isError()).isTrue();
        assertThat(eval("duration(${field})", ValDouble.create(Double.NaN)).type().isError()).isTrue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "duration()                       | duration",
            "duration(1, 2, 3, 4, 5)          | duration",
            "duration('1h')                   | takes a number, but is given a string",
            "duration(true)                   | takes a number, but is given a boolean",
            "duration(9223372036854775807, 0) | out of range"})
    void badConstantIsRefused(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression, ValNull.INSTANCE))
                .isInstanceOfAny(ParseException.class, RuntimeException.class)
                .hasMessageContaining(message);
    }

    private static Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field);
    }
}
