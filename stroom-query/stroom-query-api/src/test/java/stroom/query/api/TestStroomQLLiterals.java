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

    // A parameter's value is written as StroomQL would read it if it were written in the expression.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "3                    | 3",
            "-3                   | -3",
            "1_000                | 1_000",
            "0x1F                 | 0x1F",
            "1.5                  | 1.5",
            ".5                   | .5",
            "1e3                  | 1e3",
            "-1.5E-3              | -1.5E-3",
            "TRUE                 | TRUE",
            "false                | false",
            "2024-01-01           | '2024-01-01'",
            "2024-01-01T10:00     | '2024-01-01T10:00'",
            "2024-01-01T10:00:00.5Z | '2024-01-01T10:00:00.5Z'",
            "2024-01-01T10:00+01:00 | '2024-01-01T10:00+01:00'",
            "2024-01-01T10:00+0100  | '2024-01-01T10:00+0100'",
            "1h30m                | 1h30m",
            "1.5s                 | '1.5s'",
            "-90m                 | -90m",
            "1d2h30m              | 1d2h30m",
            "1w                   | 1w",
            "500ms                | 500ms",
            "2h1d                 | '2h1d'",
            "1h1h                 | '1h1h'",
            "1H                   | '1H'",
            "01h                  | '01h'",
            "P1D                  | P1D",
            "P1Y2M3D              | P1Y2M3D",
            "-P1M                 | -P1M",
            "P2W                  | P2W",
            "p1d                  | 'p1d'",
            "PT1H                 | 'PT1H'",
            "P1DT2H               | 'P1DT2H'",
            "P1D2M                | 'P1D2M'",
            "P                    | 'P'",
            "1y2M                 | '1y2M'",
            "3mon                 | '3mon'",
            "prod                 | 'prod'",
            "user1 user2          | 'user1 user2'",
            "it's                 | 'it\\'s'",
            "010                  | '010'",
            "1.                   | '1.'",
            "1_                   | '1_'",
            "1.5d                 | '1.5d'",
            "1h2d                 | '1h2d'",
            "1min                 | '1min'",
            "2024-1-1             | '2024-1-1'",
            "2024-01-01T10        | '2024-01-01T10'",
            "NaN                  | 'NaN'",
            "-                    | '-'",
            "+3                   | +3",
            "+1h                  | +1h",
            "9223372036854775807  | 9223372036854775807",
            "-9223372036854775808 | -9223372036854775808",
            "9223372036854775808  | '9223372036854775808'",
            "0x7FFFFFFFFFFFFFFF   | 0x7FFFFFFFFFFFFFFF",
            "0x8000000000000000   | '0x8000000000000000'",
            "1e400                | '1e400'",
            "1e-400               | '1e-400'",
            "0.0e-400             | 0.0e-400",
            "2024-02-29           | '2024-02-29'",
            "2023-02-29           | '2023-02-29'",
            "2024-02-30           | '2024-02-30'",
            "2024-13-01           | '2024-13-01'",
            "0000-01-01           | '0000-01-01'",
            "2024-01-01T24:00     | '2024-01-01T24:00'",
            "2024-01-01T24:01     | '2024-01-01T24:01'",
            "2024-01-01T10:60     | '2024-01-01T10:60'",
            "2024-01-01T10:00+19:00 | '2024-01-01T10:00+19:00'",
            "1234567890d          | 1234567890d",
            "2147483648d          | 2147483648d",
            "306783379w           | 306783379w",
            "178956970y           | '178956970y'",
            "178956971y           | '178956971y'",
            "1.5ns                | '1.5ns'",
            "1.5us                | '1.5us'",
            "1.0000000001s        | '1.0000000001s'",
            "1.000000001s         | '1.000000001s'",
            "2562047788015215h    | 2562047788015215h",
            "9223372036854775807s999ms999us999ns | 9223372036854775807s999ms999us999ns",
            "9223372036854775808s | '9223372036854775808s'",
            "2562047788015216h    | '2562047788015216h'",
            "2562047788015215h60m | '2562047788015215h60m'",
            "'prod'               | 'prod'",
            "'it\\'s'            | 'it\\'s'",
            "'a'b'                | '\\'a\\'b\\''"})
    void parameterValueIsReadAsStroomQLWouldReadIt(final String value, final String expected) {
        assertThat(StroomQLLiterals.ofParameter(value)).isEqualTo(expected);
    }

    @Test
    void emptyParameterValueIsEmptyText() {
        assertThat(StroomQLLiterals.ofParameter("")).isEqualTo("''");
    }
}
