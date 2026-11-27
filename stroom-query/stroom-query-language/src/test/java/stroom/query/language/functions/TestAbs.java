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

class TestAbs {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "abs(${a})|long:-5|long 5",
            "abs(${a})|long:-9223372036854775808|error abs() of -9223372036854775808 is out of the range of a long",
            "abs(${a})|double:-5.5|double 5.5",
            "abs(${a})|double:NaN|error abs() of a value that is not a number is not a number",
            "abs(${a})|decimal:-0.1|decimal 0.1",
            "abs(${a})|duration:PT-1H|duration 1h",
            "abs(${a})|period:P-1D|error abs() of a period is refused"})
    void values(final String expression, final String a, final String expected) throws ParseException {
        final String actual = TestCalculator.evalTyped(expression, a);
        if (expected.startsWith("error ")) {
            assertThat(actual).startsWith(expected);
        } else {
            assertThat(actual).isEqualTo(expected);
        }
    }
}
