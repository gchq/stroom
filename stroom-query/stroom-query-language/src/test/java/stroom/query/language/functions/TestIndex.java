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

class TestIndex {

    private static final Val DOC = ValJson.parse("{\"user\":{\"name\":\"Ann\",\"age\":30},"
                                                  + "\"groups\":[\"a\",\"b\"],\"none\":null}");

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "['a', 'b'][0]|string a",
            "['a', 'b'][1]|string b",
            "['a', 'b'][2]|null",
            "['a', 'b'][-1]|string b",
            "['a', 'b'][-2]|string a",
            "['a', 'b'][-3]|null",
            "[[1, 2], [3]][0][1]|long 2"})
    void valuesOfAListArePickedByNumberFromZero(final String expression, final String expected)
            throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "${field}['user']['name']|json Ann",
            "toString(${field}['user']['name'])|string Ann",
            "toLong(${field}['user']['age'])|long 30",
            "${field}['groups'][1]|json b",
            "${field}['groups'][5]|null",
            "${field}['missing']['name']|null",
            "${field}['none']|null",
            "${field}[0]|null",
            "${field}['groups']['a']|null",
            "typeOf(${field}['user'])|string json"})
    void valuesOfJsonArePickedByNameOrNumber(final String expression, final String expected)
            throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression, DOC)).isEqualTo(expected);
    }

    @Test
    void aValueOfAListOfARowIsPicked() throws ParseException {
        assertThat(ListJsonTestUtil.eval("${field}[1]", ListJsonTestUtil.strings("x", "y"))).isEqualTo("string y");
        assertThat(ListJsonTestUtil.eval("${field}['a']", ListJsonTestUtil.strings("x")))
                .isEqualTo("error A value of a list is picked by its number, from 0, as in x[0]");
        assertThat(ListJsonTestUtil.eval("${field}[0]", ValString.create("abc")))
                .isEqualTo("error Only a list or JSON has values to pick, as in x[0] or doc['name'], but this is "
                           + "a string");
        assertThat(ListJsonTestUtil.eval("${field}[0]", ValNull.INSTANCE)).isEqualTo("null");
    }

    @Test
    void aValueOfARowCanWidenAWrittenList() throws ParseException {
        // The 1 is widened to a double by the 2.5 of the row, so the pick is a double, which a long sum would not be.
        assertThat(ListJsonTestUtil.eval("[1, ${field}][0] + 0.5", ValDouble.create(2.5))).isEqualTo("double 1.5");
        assertThat(ListJsonTestUtil.eval("typeOf([1, ${field}][0])", ValDouble.create(2.5)))
                .isEqualTo("string double");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "'abc'[0]|Only a list or JSON has values to pick, as in x[0] or doc['name'], but this is a string",
            "['a']['b']|A value of a list is picked by its number, from 0",
            "['a'][0.5]|A value of a list is picked by its number, from 0",
            "parseJson('[1]')[true]|or from JSON by its name in quotes",
            "2024-07-01T09:30['Europe/London']|A time zone is not written in brackets after a datetime"})
    void picksThatCantBeAreRefused(final String expression, final String message) {
        assertThatThrownBy(() -> ListJsonTestUtil.eval(expression))
                .hasMessageContaining(message);
    }
}
