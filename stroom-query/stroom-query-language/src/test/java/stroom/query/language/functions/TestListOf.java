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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestListOf {

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "['a', 'b']|list ['a', 'b']",
            "[]|list []",
            "[null]|list [null]",
            "[1, 2.5]|list [1, 2.5]",
            "typeOf([1, 2.5][0])|string double",
            "[1, null, 3]|list [1, null, 3]",
            "[[1], [2, 3]]|list [[1], [2, 3]]",
            "typeOf(['a'])|string list",
            "['a'] = ['a']|boolean true",
            "['a', null] = [null, 'a']|boolean false"})
    void listsAreWritten(final String expression, final String expected) throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "['a', 1]|The values of a list must be of one type, but are a string and a long",
            "[1h, P1D]|The values of a list must be of one type, but are a duration and a period. A period has no "
                + "fixed length, so is never a duration",
            "[date('2024-07-01'), datetime('2024-07-01T12:00Z')]|The values of a list must be of one type, but are "
                + "a date and a datetime. Say which instant of the day is meant, as in startOfDay(Day)",
            "['a'] < ['b']|A list has no order"})
    void valuesOfMoreThanOneTypeAreRefused(final String expression, final String message) {
        assertThatThrownBy(() -> ListJsonTestUtil.eval(expression))
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "[${field}, 1]|long:5|list [5, 1]",
            "[${field}, 1]|string:a|error The values of a list must be of one type, but are a string and a long. "
            + "Cast one, as in toString(x)",
            "[${field}, 1]|error:bad|error bad",
            "[${field}]|null|list [null]"})
    void valuesOfARowAreOfOneType(final String expression, final String field, final String expected)
            throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression, field(field))).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "['a'] + ['b', 'c']|list ['a', 'b', 'c']",
            "typeOf(([1] + [2.5])[0])|string double",
            "[] + []|list []"})
    void listsAreJoinedByAdding(final String expression, final String expected) throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "[1] + 1|'+' joins a list only to a list",
            "['a'] + 'b'|'+' joins a list only to a list",
            "['a'] + 'b' + ${field}|'+' joins a list only to a list",
            "[1] - [1]|'-' takes a number, a date, a datetime, a duration or a period",
            "[1] + ['a']|The values of a list must be of one type"})
    void otherAdditionsAreRefused(final String expression, final String message) {
        assertThatThrownBy(() -> ListJsonTestUtil.eval(expression))
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "['a'] + ${field}|null|null",
            "['a'] + ${field}|string:b|error '+' joins a list only to a list. Write a value in one to add it, "
            + "as in x + [y]"})
    void additionsOfARow(final String expression, final String field, final String expected) throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression, field(field))).isEqualTo(expected);
    }

    private static Val field(final String spec) {
        if (spec.equals("null")) {
            return ValNull.INSTANCE;
        }
        final String value = spec.substring(spec.indexOf(':') + 1);
        return switch (spec.substring(0, spec.indexOf(':'))) {
            case "long" -> ValLong.create(Long.parseLong(value));
            case "string" -> ValString.create(value);
            case "error" -> ValErr.create(value);
            default -> throw new IllegalArgumentException(spec);
        };
    }
}
