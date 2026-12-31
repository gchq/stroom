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

class TestToList {

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "toList(['a'])|list ['a']",
            "toList('a')|list ['a']",
            "toList(parseJson('[1, \"a\", null]'))|list [1, \"a\", null]",
            "toList(parseJson('{\"a\": 1}'))|null",
            "toList(parseJson('[\"a\", \"b\"]'), 'string')|list ['a', 'b']",
            "typeOf(toList(parseJson('[1, 2.5]'), 'double')[0])|string double",
            "toList(parseJson('[1, true, \"a\"]'), 'long')|list [1, 1, null]",
            "toList(['1', 'x'], 'long')|list [1, null]",
            "toList('5', 'long')|list [5]",
            "toList(['2024-07-01T10:00:00Z'], 'datetime')|list [2024-07-01T10:00:00.000Z]",
            "toList(parseJson('[\"2024-07-01\", \"x\"]'), 'date')|list [2024-07-01, null]",
            "toList(parseJson('[\"10.0.0.1\"]'), 'ip')|list [10.0.0.1]",
            "toList(5)|list [5]",
            "toList(true)|list [true]",
            "toList(1h)|list [1h]",
            "toList(5, 'string')|list ['5']",
            "toList(null)|null"})
    void makesALists(final String expression, final String expected) throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "toList('a', 'colour')|toList() can't cast to 'colour'. Name one of [string, boolean, long",
            "toList('a', ${field})|The type of the values of toList() is written in quotes",
            "toList([1h], 'long')|A duration is not a number. Divide it by a unit"})
    void listsThatCantBeAreRefused(final String expression, final String message) {
        assertThatThrownBy(() -> ListJsonTestUtil.eval(expression))
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "toList(${field})|list [1]"})
    void otherValuesOfARowAreListsOfOne(final String expression, final String expected) throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression, ValLong.create(1))).isEqualTo(expected);
    }
}
