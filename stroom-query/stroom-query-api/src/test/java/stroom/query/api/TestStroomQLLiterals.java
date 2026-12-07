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

package stroom.query.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestStroomQLLiterals {

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "'abc'                  | abc",
            "\"abc\"                | abc",
            "'it\\'s'               | it's",
            "'a\\\\b'               | a\\b",
            "'a\\tb'                | `a\tb`",
            "'\\u0041'              | A",
            "10                     | 10",
            "2024-01-01T00:00:00Z   | 2024-01-01T00:00:00Z",
            "now() - 1d             | now() - 1d",
            "''                     | ``"})
    void textIsThePlainTextOfALiteral(final String literal, final String expected) {
        assertThat(StroomQLLiterals.text(literal)).isEqualTo(expected);
    }

    @Test
    void valuesOfAListAreSplitOutsideQuotesAndBrackets() {
        assertThat(StroomQLLiterals.values("('a, b', \"c)\", now() - toDuration(1d), 10)"))
                .containsExactly("'a, b'", "\"c)\"", "now() - toDuration(1d)", "10");
    }

    @Test
    void valueThatIsNotAListIsOne() {
        assertThat(StroomQLLiterals.values(" 'a, b' ")).containsExactly("'a, b'");
    }

    @Test
    void anEmptyListHasNoValues() {
        assertThat(StroomQLLiterals.values("()")).isEmpty();
    }

    @Test
    void quoteEscapesWhatTextCanNotHold() {
        assertThat(StroomQLLiterals.quote("it's a\\b\n")).isEqualTo("'it\\'s a\\\\b\\n'");
        assertThat(StroomQLLiterals.text(StroomQLLiterals.quote("it's a\\b\n\t"))).isEqualTo("it's a\\b\n\t");
    }

    @Test
    void listWritesValuesInBrackets() {
        assertThat(StroomQLLiterals.list(List.of("'a'", "10"))).isEqualTo("('a', 10)");
    }

    @Test
    void tripleQuotedTextIsAsItIsWritten() {
        assertThat(StroomQLLiterals.text("\"\"\"C:\\new\"\"\"")).isEqualTo("C:\\new");
        // Quotes straight after the closing three are part of the text.
        assertThat(StroomQLLiterals.text("\"\"\"say \"hi\"\"\"\"")).isEqualTo("say \"hi\"");
    }

    @Test
    void escapeOfUnicodeThatIsNotOneIsKept() {
        assertThat(StroomQLLiterals.text("'\\u12'")).isEqualTo("\\u12");
        assertThat(StroomQLLiterals.text("'\\uZZZZ'")).isEqualTo("\\uZZZZ");
    }

    @Test
    void isTextOnlyOfQuotedValues() {
        assertThat(StroomQLLiterals.isText("'a'")).isTrue();
        assertThat(StroomQLLiterals.isText("\"a\"")).isTrue();
        assertThat(StroomQLLiterals.isText("10")).isFalse();
        assertThat(StroomQLLiterals.isText("now()")).isFalse();
    }

    @Test
    void mapValuesChangesEachValueAndKeepsTheForm() {
        assertThat(StroomQLLiterals.mapValues("'a'", value -> List.of(value + "x"))).isEqualTo("'a'x");
        assertThat(StroomQLLiterals.mapValues("('a', 'b')", value -> List.of(value, value)))
                .isEqualTo("('a', 'a', 'b', 'b')");
        // One value that becomes two is a list.
        assertThat(StroomQLLiterals.mapValues("'a'", value -> List.of("'b'", "'c'"))).isEqualTo("('b', 'c')");
    }
}
