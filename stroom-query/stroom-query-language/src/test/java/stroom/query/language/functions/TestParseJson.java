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

class TestParseJson {

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "parseJson('{\"a\": [1, true]}')|json {\"a\":[1,true]}",
            "parseJson('\"text\"')|json text",
            "parseJson('null')|null",
            "isJson(parseJson('1'))|boolean true",
            "isJson('1')|boolean false",
            "isList(['a'])|boolean true",
            "isList(parseJson('[1]'))|boolean false",
            "toLong(parseJson('5'))|long 5"})
    void readsJson(final String expression, final String expected) throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "parseJson(${field})|string:{a|null",
            "parseJson(${field})|string:[1]|json [1]"})
    void textOfARowThatIsntJsonIsNull(final String expression, final String field, final String expected)
            throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression, ValString.create(field.substring(7)))).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "parseJson('{a')|The text isn't JSON",
            "parseJson('[1]]')|The text isn't JSON",
            "parseJson(1)|parseJson() takes a string or a JSON value, but is given a long",
            "parseJson('{}') = parseJson('{}')|JSON can't be compared"})
    void textThatIsntJsonIsRefused(final String expression, final String message) {
        assertThatThrownBy(() -> ListJsonTestUtil.eval(expression))
                .hasMessageContaining(message);
    }
}
