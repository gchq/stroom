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

class TestIn {

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "'a' in ['a', 'b']|boolean true",
            "'c' in ['a', 'b']|boolean false",
            "'c' not in ['a', 'b']|boolean true",
            "'c' !in ['a', 'b']|boolean true",
            "'A' in ['a', 'b']|boolean false",
            "'A' in~ ['a', 'b']|boolean true",
            "'c' in ['a', null]|null",
            "'a' in ['a', null]|boolean true",
            "1 in [1.0, 2.5]|boolean true",
            "1 in []|boolean false",
            "['a'] in (['a'], ['b'])|boolean true",
            "'a' in ('a', 'b')|boolean true"})
    void aValueIsLookedForInAList(final String expression, final String expected) throws ParseException {
        assertThat(ListJsonTestUtil.eval(expression)).isEqualTo(expected);
    }

    @Test
    void aValueIsLookedForInAListOfARow() throws ParseException {
        assertThat(ListJsonTestUtil.eval("'admin' in ${field}", ListJsonTestUtil.strings("user", "admin")))
                .isEqualTo("boolean true");
        assertThat(ListJsonTestUtil.eval("'admin' in ${field}", ValNull.INSTANCE)).isEqualTo("null");
        assertThat(ListJsonTestUtil.eval("'admin' in ${field}", ValString.create("admin")))
                .isEqualTo("error 'in' with no brackets looks in a list, as in x in Groups, and values are written "
                           + "in brackets, as in x in ('a', 'b'), but this is a string");
        assertThat(ListJsonTestUtil.eval("1 in ${field}", ListJsonTestUtil.strings("1")))
                .isEqualTo("error Can't compare a long and a string. Cast the text, as in toLong(x)");
    }

    @Test
    void aValueOfAnotherKindInAListOfAnyIsNotEqual() throws ParseException {
        final Val mixed = ValList.ofAny(java.util.List.of(ValString.create("1"), ValLong.create(2)));

        assertThat(ListJsonTestUtil.eval("2 in ${field}", mixed)).isEqualTo("boolean true");
        assertThat(ListJsonTestUtil.eval("1 in ${field}", mixed)).isEqualTo("boolean false");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "1 in 2|values are written in brackets, as in x in ('a', 'b'), but this is a long",
            "'a' in ([1])|x in (Groups) looks for x among one value, which is a list. Leave out the brackets",
            "1 in ['a']|Can't compare a long and a string",
            "null in ['a']|A comparison with null is null"})
    void looksThatCantBeAreRefused(final String expression, final String message) {
        assertThatThrownBy(() -> ListJsonTestUtil.eval(expression))
                .hasMessageContaining(message);
    }
}
