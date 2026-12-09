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

class TestCoalesce {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "coalesce(${a}, ${b})|long:1|long:2|long 1",
            "coalesce(null(), ${b})|long:1|long:2|long 2",
            "coalesce(null(), null(), ${b})|long:1|long:2|long 2",
            "coalesce(null(), null())|long:1|long:2|null null",
            "coalesce(null(), ${b}, 'none')|long:1|long:2|error The values that coalesce() gives must be of one "
            + "type, but are a string and a long",
            // Blank text is a value, and not null.
            "coalesce('', 'x')|long:1|long:2|string ",
            // The values after the first that isn't null aren't worked out, and an error before it is that error.
            "coalesce(${a}, 1 / 0)|long:1|long:2|double 1",
            "coalesce(1 / 0, ${a})|long:1|long:2|error Can't divide by zero",
            "coalesce(null(), ${b}, 0.5)|long:1|long:2|double 2",
            "datetime_diff('day', coalesce(null(), ${a}), ${a})|date:2024-07-01|long:2|long 0"})
    void values(final String expression, final String a, final String b, final String expected)
            throws ParseException {
        final String actual = TestCalculator.evalTyped(expression, a, b);
        if (expected.startsWith("error ")) {
            assertThat(actual).startsWith(expected);
        } else {
            assertThat(actual.trim()).isEqualTo(expected.trim());
        }
    }

    @Test
    void needsTwoValues() {
        assertThatThrownBy(() -> TestCalculator.evalTyped("coalesce(${a})", "long:1"))
                .hasMessageContaining("coalesce");
    }
}
