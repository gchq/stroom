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

import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestTermLiterals {

    // What is typed is written as a literal of the type of the field, as StroomQL's where writes one.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "TEXT         | EQUALS       | abc                    | 'abc'",
            "TEXT         | EQUALS       | it's                   | 'it\\'s'",
            "TEXT         | EQUALS       | 'a, b'                 | 'a, b'",
            "TEXT         | EQUALS       | 10                     | '10'",
            "KEYWORD      | IN           | a, 'b, c' , d          | ('a', 'b, c', 'd')",
            "IPV4_ADDRESS | EQUALS       | 10.0.0.1               | '10.0.0.1'",
            "IPV4_ADDRESS | EQUALS       | 192.168.1.0/24         | '192.168.1.0/24'",
            "IPV4_ADDRESS | EQUALS       | 2001:db8::1            | '2001:db8::1'",
            "IPV4_ADDRESS | EQUALS       | ::ffff:10.0.0.1        | '::ffff:10.0.0.1'",
            "IPV4_ADDRESS | EQUALS       | 1:2:3:4:5:6:7:8        | '1:2:3:4:5:6:7:8'",
            "IPV4_ADDRESS | EQUALS       | 2001:db8::/32          | '2001:db8::/32'",
            "IPV4_ADDRESS | IN           | 10.0.0.1, 10.0.0.2     | ('10.0.0.1', '10.0.0.2')",
            "IPV4_ADDRESS | CONTAINS     | 10.0.                  | '10.0.'",
            "LONG         | EQUALS       | -10                    | -10",
            "LONG         | IN           | 1, 0x1F                | (1, 0x1F)",
            "INTEGER      | BETWEEN      | 1                      | ",
            "DOUBLE       | GREATER_THAN | 1.5e3                  | 1.5e3",
            "DECIMAL      | EQUALS       | 0.10                   | 0.10",
            "BOOLEAN      | EQUALS       | TRUE                   | true",
            "DATE         | GREATER_THAN | 2024-01-01T00:00:00Z   | datetime('2024-01-01T00:00:00Z')",
            "DATE         | GREATER_THAN | day() - P1W            | day() - P1W",
            "DATE         | GREATER_THAN | now() - 1d             | now() - 1d",
            "DAY          | EQUALS       | 2024-02-29             | date('2024-02-29')",
            "DURATION     | LESS_THAN    | 1h30m                  | 1h30m",
            "DURATION     | LESS_THAN    | 1d2h                   | 1d2h",
            // A parameter alone is kept for the server to read as the field's type, and one in text is joined
            "LONG         | EQUALS       | ${n}                   | ${n}",
            "TEXT         | EQUALS       | host-${n}              | 'host-${n}'",
            // contains, has and the like compare text whatever the field
            "LONG         | CONTAINS     | 10                     | '10'",
            "TEXT         | HAS          | error log              | 'error log'",
            // A field whose type isn't known is read by the shape of the value
            "ANY          | EQUALS       | 10                     | 10",
            "ANY          | EQUALS       | '10'                   | '10'",
            "ANY          | EQUALS       | abc                    | 'abc'"})
    void typedValueIsWrittenAsALiteralOfTheFieldsType(final FieldType type,
                                                       final Condition condition,
                                                       final String typed,
                                                       final String literal) {
        if (literal == null) {
            assertThat(TermLiterals.reason(type, condition, List.of(typed))).isNotNull();
        } else {
            assertThat(TermLiterals.write(type, condition, List.of(typed))).isEqualTo(literal);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "LONG     | 1.5         | Must be a whole number, as 10",
            "LONG     | 99999999999999999999 | Must be a whole number, as 10",
            "DOUBLE   | abc         | Must be a number, as 1.5",
            "BOOLEAN  | yes         | Must be true or false",
            "DATE | yesterday  | Must be a date and time, as 2024-01-01T00:00:00Z, or an expression, as now() - P1D",
            "DATE | 2024-02-30 | Must be a date and time, as 2024-01-01T00:00:00Z, or an expression, as now() - P1D",
            "DAY      | 2024-01-01T00:00:00Z | Must be a date, as 2024-01-01, or an expression, as date(now()) - P1D",
            "DURATION | 1M          | Must be a duration, as 1h30m, 90s or 2d",
            "DURATION | 1.5d        | Must be a duration, as 1h30m, 90s or 2d",
            "DURATION | 1.5h        | Must be a duration, as 1h30m, 90s or 2d",
            "DURATION | PT1H        | Must be a duration, as 1h30m, 90s or 2d",
            "DURATION | 01:30:00    | Must be a duration, as 1h30m, 90s or 2d",
            "IPV4_ADDRESS | 10.0.0.999 | Must be an IP address, as 10.0.0.1, or a network, as 10.0.0.0/8",
            "IPV4_ADDRESS | 10.0.0    | Must be an IP address, as 10.0.0.1, or a network, as 10.0.0.0/8",
            "IPV4_ADDRESS | 010.0.0.1 | Must be an IP address, as 10.0.0.1, or a network, as 10.0.0.0/8",
            "IPV4_ADDRESS | host      | Must be an IP address, as 10.0.0.1, or a network, as 10.0.0.0/8",
            "IPV4_ADDRESS | 10.0.0.0/33 | Must be an IP address, as 10.0.0.1, or a network, as 10.0.0.0/8",
            "IPV4_ADDRESS | 1::2::3   | Must be an IP address, as 10.0.0.1, or a network, as 10.0.0.0/8",
            "IPV4_ADDRESS | 1:2:3:4:5:6:7:8:9 | Must be an IP address, as 10.0.0.1, or a network, as 10.0.0.0/8",
            "IPV4_ADDRESS | fe80::1%eth0 | Must be an IP address, as 10.0.0.1, or a network, as 10.0.0.0/8",
            "LONG     | 1${n}       | A parameter in a value of a long field must be the whole value, as ${n}"})
    void valueThatCantBeReadAsTheTypeIsRefusedWithTheReason(final FieldType type,
                                                            final String typed,
                                                            final String reason) {
        assertThat(TermLiterals.reason(type, Condition.EQUALS, List.of(typed))).isEqualTo(reason);
        assertThatThrownBy(() -> TermLiterals.write(type, Condition.EQUALS, List.of(typed)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(reason);
    }

    // A ${x} in a term that StroomQL wrote is text, kept so while its value isn't edited
    @Test
    void parameterIsTextWhereTheTermTakesNone() {
        assertThat(TermLiterals.write(FieldType.TEXT, Condition.EQUALS, List.of("${x}"), false)).isEqualTo("'${x}'");
        assertThat(TermLiterals.write(FieldType.TEXT, Condition.CONTAINS, List.of("${x}"), false)).isEqualTo("'${x}'");
        assertThat(TermLiterals.write(FieldType.TEXT, Condition.EQUALS, List.of("${x}"), true)).isEqualTo("${x}");
        assertThat(TermLiterals.write(FieldType.TEXT, Condition.EQUALS, List.of("a ${x}"), false))
                .isEqualTo("'a ${x}'");
    }

    @Test
    void betweenTakesAValueToStartFromAndOneToEndAt() {
        assertThat(TermLiterals.write(FieldType.LONG, Condition.BETWEEN, List.of("1", "5"))).isEqualTo("(1, 5)");
        assertThat(TermLiterals.reason(FieldType.LONG, Condition.BETWEEN, List.of("1", "")))
                .isEqualTo("Must have a value to start from and one to end at");
    }

    @Test
    void conditionThatTakesNoValueHasNoLiteral() {
        assertThat(TermLiterals.write(FieldType.TEXT, Condition.IS_NULL, List.of())).isNull();
        assertThat(TermLiterals.write(FieldType.TEXT, Condition.IN_DICTIONARY, List.of("Dict"))).isNull();
        assertThat(TermLiterals.write(FieldType.TEXT, Condition.EQUALS, List.of(" "))).isNull();
    }

    // The boxes show a literal as it is typed, so that it is written again as it is
    @Test
    void boxesShowALiteralAsItIsTyped() {
        assertThat(TermLiterals.boxes(Condition.IN, "('a, b', 'c', 5)")).containsExactly("'a, b', c, 5");
        assertThat(TermLiterals.boxes(Condition.EQUALS, "'a, b'")).containsExactly("a, b");
        assertThat(TermLiterals.boxes(Condition.EQUALS, "' a'")).containsExactly("' a'");
        assertThat(TermLiterals.boxes(Condition.BETWEEN, "(1, 5)")).containsExactly("1", "5");
        for (final String literal : List.of("('a, b', 'c')", "'it\\'s'", "' a'")) {
            final Condition condition = literal.startsWith("(")
                    ? Condition.IN
                    : Condition.EQUALS;
            assertThat(TermLiterals.write(FieldType.TEXT, condition, TermLiterals.boxes(condition, literal)))
                    .isEqualTo(literal);
        }
    }

    @Test
    void splitKeepsAValueInQuotesWhole() {
        assertThat(TermLiterals.split(" a , 'b, c',, \"d,e\" ")).containsExactly("a", "'b, c'", "\"d,e\"");
        assertThat(TermLiterals.split(null)).isEmpty();
    }

    // An old untyped = of text had wildcards and ignored case
    @Test
    void noteSaysWhatAnOldTermNowMeans() {
        assertThat(TermLiterals.noteForOldTerm(FieldType.TEXT, Condition.EQUALS, List.of("ab*")))
                .startsWith("Now exact: * and ? are characters");
        assertThat(TermLiterals.noteForOldTerm(FieldType.KEYWORD, Condition.IN, List.of("abc")))
                .startsWith("Now exact: case matters");
        assertThat(TermLiterals.noteForOldTerm(FieldType.TEXT, Condition.EQUALS, List.of("123"))).isNull();
        assertThat(TermLiterals.noteForOldTerm(FieldType.LONG, Condition.EQUALS, List.of("5"))).isNull();
        assertThat(TermLiterals.noteForOldTerm(FieldType.TEXT, Condition.CONTAINS, List.of("ab*"))).isNull();
    }
}
