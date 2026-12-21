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

class TestJsonValue {

    private static final Val DOC = ValJson.parse("{\"user\":{\"name\":\"Ann\"},\"groups\":[\"a\",\"b\"],"
                                                  + "\"first name\":\"Bo\",\"it's\":1}");

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "jsonValue(${field}, '$.user.name')|json Ann",
            "jsonValue(${field}, '$.groups[1]')|json b",
            "jsonValue(${field}, '$[\"first name\"]')|json Bo",
            "jsonValue(${field}, '$[\"it\\'s\"]')|json 1",
            "jsonValue(${field}, '$.user')|json {\"name\":\"Ann\"}",
            "jsonValue(${field}, '$.groups[9]')|null",
            "jsonValue(${field}, '$.missing.name')|null"})
    void picksAValueByAPath(final String expression, final String expected) throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression, DOC)).isEqualTo(expected);
    }

    @Test
    void textIsReadAsJsonFirst() throws ParseException {
        assertThat(ListJsonTestUtil.eval("jsonValue('{\"a\": [5]}', '$.a[0]')")).isEqualTo("json 5");
        assertThat(ListJsonTestUtil.eval("jsonValue(${field}, '$.a')", ValString.create("{a")))
                .isEqualTo("null");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "user.name", "$.", "$..a", "$[x]", "$[\"a\"", "$a", "$[]"})
    void pathsThatArentPathsAreRefused(final String path) {
        assertThatThrownBy(() -> ListJsonTestUtil.eval("jsonValue(${field}, '" + path + "')", DOC))
                .hasMessageContaining("isn't a path of JSON, such as $.user.name");
    }
}
