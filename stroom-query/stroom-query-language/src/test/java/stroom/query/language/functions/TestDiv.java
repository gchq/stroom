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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.text.ParseException;

import static org.assertj.core.api.Assertions.assertThat;

class TestDiv {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "div(${a}, ${b})|long:7|long:2|long 3",
            "div(${a}, ${b})|long:-7|long:2|long -3",
            "div(${a}, ${b})|long:-9223372036854775808|long:-1|error The result of",
            "div(${a}, ${b})|long:7|long:0|error Can't divide by zero",
            "div(${a}, ${b})|decimal:7.5|long:2|decimal 3",
            "div(${a}, ${b})|double:-7.5|long:2|double -3",
            "div(${a}, ${b})|double:7.5|double:0|error Can't divide by zero",
            "div(${a}, ${b}) * ${b} + ${a} % ${b}|long:-7|long:2|long -7",
            // 1.0 / 0.1 rounds up to 10, but 1.0 % 0.1 is 0.0999..., so the whole quotient is 9.
            "div(${a}, ${b})|double:1.0|double:0.1|double 9",
            "div(${a}, ${b})|double:-1.0|double:0.1|double -9",
            "div(${a}, ${b})|duration:PT1H|long:2|error Can't divide a duration by a long with div()"})
    void values(final String expression, final String a, final String b, final String expected) throws ParseException {
        final String actual = TestCalculator.evalTyped(expression, a, b);
        if (expected.startsWith("error ")) {
            assertThat(actual).startsWith(expected);
        } else {
            assertThat(actual).isEqualTo(expected);
        }
    }
}
