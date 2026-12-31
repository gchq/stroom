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

import stroom.query.api.token.AbstractToken;
import stroom.query.api.token.Token;
import stroom.query.api.token.TokenException;
import stroom.query.api.token.TokenType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestExpressionBuilder {

    // Literals are of the type that they are written as. A datetime with no offset is in the time zone of the query,
    // which is London.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "5|long 5",
            "0x1F|long 31",
            "1_000|long 1000",
            "-9223372036854775808|long -9223372036854775808",
            "5.5|double 5.5",
            ".5|double 0.5",
            "1e3|double 1000",
            "1_000.000_1|double 1000.0001",
            "true|boolean true",
            "FALSE|boolean false",
            "Null|null",
            "'it\\'s'|string it's",
            "\"a 'b'\"|string a 'b'",
            "'tab\\there'|string tab\there",
            "'\\u0041'|string A",
            "\"\"\"C:\\Users\"\"\"|string C:\\Users",
            // A date and a datetime have no literal, and are made from constant text.
            "date('2024-07-01')|date 2024-07-01",
            "date(2024, 7, 1)|date 2024-07-01",
            "datetime('2024-07-01T09:30')|datetime 2024-07-01T08:30:00.000Z",
            "datetime('2024-01-01T09:30')|datetime 2024-01-01T09:30:00.000Z",
            "datetime('2024-07-01 09:30')|datetime 2024-07-01T08:30:00.000Z",
            "datetime('2024-07-01T09:30', 'UTC')|datetime 2024-07-01T09:30:00.000Z",
            "datetime('2024-07-01T09:30:00.123456789+01:00')|datetime 2024-07-01T08:30:00.123456789Z",
            "datetime('2024-07-01T09:30Z')|datetime 2024-07-01T09:30:00.000Z",
            "90m|duration 1h30m",
            "1h30m|duration 1h30m",
            "250us|duration 250us",
            "1ns|duration 1ns",
            "1_000ms|duration 1s",
            // A day and a week of a duration are 24 hours and 7 of those days.
            "1_000d|duration 1000d",
            "1d|duration 1d",
            "1w2d|duration 9d",
            "1d2h|duration 1d2h",
            "24h = 1d|boolean true",
            "duration(1, 30)|duration 1h30m",
            "duration(0, 0, 1.5)|duration 1s500ms",
            // A period is written in the date form of ISO 8601.
            "P1D|period P1D",
            "P1_000D|period P1000D",
            "P3M|period P3M",
            "P1Y2M|period P1Y2M",
            "P1W2D|period P9D",
            "-P1M|period -P1M",
            "period(0, 1, -3)|period P1M-3D",
            "period(1, 2, 3)|period P1Y2M3D"})
    void literals(final String expression, final String expected) throws ParseException {
        assertThat(describe(eval(expression, ValNull.INSTANCE))).isEqualTo(expected);
    }

    // What the record refuses is refused when the expression is read, with the reason.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "9223372036854775808|is too large for a long. Write it with a point",
            "07|A number can't start with 0 and another digit, as 07 does",
            "007s|A number can't start with 0",
            "5L|'5L' is refused, as a value can't have a letter or digit straight after it",
            "1H|'1H' has a unit in upper case, and the units of a duration are in lower case. Write 1h",
            "1M|'1M' is refused, as M is the month of a period, which is written P1M. A minute is m, as in 1m",
            "1y|'1y' is refused, as a duration has no unit for a year. A period has, and is written P1Y",
            "3mon|'3mon' is refused, as a month is of a period, which is written P3M",
            "1.5h|'1.5h' has a fraction, and the number of each unit of a duration is whole. Write 1h30m",
            "30m1h|30m1h",
            "PT1H|'PT1H' is refused, as ISO 8601 is not a literal of a duration. Write 1h",
            "P1DT2H|'P1DT2H' is refused, as a period has no time part. Add each to the date or the datetime, as in "
            + "Time + P1D + 2h",
            "p1d|'p1d' is refused, as a period is written in upper case. Write P1D. A field with this name is "
            + "written ${p1d}",
            "P1M-3D|'P1M-3D' is refused, as a literal of a period has no sign inside it. Write P1M - P3D, or its "
            + "years, months and days, as in period(0, 1, -3)",
            "P1D1M|P1D1M",
            "makeDate(2024, 7, 1)|'makeDate' is not a function. A date is made from a year, a month and a day by "
            + "date(y, m, d)",
            "makeDateTime(2024, 7, 1)|'makeDateTime' is not a function",
            "makePeriod(0, 1, 0)|'makePeriod' is not a function",
            "date('2024-7-1')|2024-7-1",
            "date('2024-02-30')|2024-02-30",
            "datetime('2024-07-01T24:00Z')|24",
            "datetime('2024-07-01')|startOfDay",
            "datetime('2024-07-01T09:30Z', 'UTC')|UTC",
            "duration()|duration",
            "period(1, 2)|'period' needs years, months and days, all three",
            "period(0, 1.5, 0)|period() takes a long as its 2nd argument, but is given a double",
            "5.|Write 5 or 5.0",
            "1.5d|'1.5d' has a fraction, and the number of each unit of a duration is whole. Write 1d12h",
            "1h30x|straight after it",
            "'C:\\Users'|'\\U' is not an escape",
            "2024-07-01|There is no literal of a date, so '2024-07-01' is refused. Write date('2024-07-01')",
            "2024-7-1|There is no literal of a date, so '2024-7-1' is refused. Write date('2024-07-01')",
            "2024-07-01T09:30Z|There is no literal of a datetime, so '2024-07-01T09:30Z' is refused. Write "
            + "datetime('2024-07-01T09:30Z')",
            "1e400|'1e400' is out of the range of a double",
            "1 < 2 < 3|A comparison of a comparison, as in a < b < c, is refused",
            "1 = 1 = true|A comparison of a comparison",
            "'a' has '!'|The pattern of has has no word",
            "['a', 1]|The values of a list must be of one type",
            "'abc'[0]|Only a list or JSON has values to pick",
            "1 in 2|'in' with no brackets looks in a list",
            "(1 + 2|A ')' is missing at the end",
            "1 +|It ends before it is finished",
            "from + 1|'from' is a keyword, so a name that is one is written ${from}",
            "1 # 2|'#' is not part of StroomQL",
            "1h in (P1M)|A period has no fixed length",
            "1h in (P1D)|A period has no fixed length",
            "1 is distinct from 'a'|Can't compare a long and a string",
            "1 in (2, null)|A comparison with null is null whatever the other value is, so is never true",
            "field = null|Ask whether a value is null with x is null, or isNull(x)",
            "upperCase(annotation:Status)|':' is not part of StroomQL. A name with a space or a symbol is written ${…}",
            "'abc|Text has no quote to end it",
            "1 ! 2|'!' is only used in != and !~",
            "max(1 2)|'2' is not expected here. A ')' or ',' may be missing before it",
            "foo(1)|Unknown function 'foo'",
            "period(1)|'period' needs years, months and days, all three, as period(1) wouldn't say its unit",
            "-true|A boolean can't be negated",
            "-(-9223372036854775808)|out of range",
            "'a' matches regex '('|'(' is not a regular expression"})
    void refused(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression, ValNull.INSTANCE))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // Signs first, then ^, then * / %, then + -, then comparisons and the text operators, then not, then and,
    // then or. Those at one level go from left to right.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "-2 ^ 2|double 4",
            "2 ^ 3 ^ 2|double 64",
            "2 + 3 * 4|long 14",
            "10 - 3 + 2|long 9",
            "7 % 3 * 2|long 2",
            "(2 + 3) * 4|long 20",
            "date('2024-07-01') - P1D|date 2024-06-30",
            "not 1 = 2|boolean true",
            "not true and false|boolean false",
            "true or false and false|boolean true",
            "TRUE AND NOT false|boolean true",
            "not(1 = 2)|boolean true",
            "and(true, false)|boolean false",
            "or(false, true)|boolean true",
            "1 + /* two */ 2 // the end|long 3",
            "'a' == 'a'|boolean true",
            "1 != 2|boolean true",
            "1 <= 1|boolean true"})
    void order(final String expression, final String expected) throws ParseException {
        assertThat(describe(eval(expression, ValNull.INSTANCE))).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "5 between 1 and 10|boolean true",
            "1 between 1 and 10|boolean true",
            "10 between 1 and 10|boolean true",
            "5 not between 1 and 3|boolean true",
            "5 between 1 and 3 and true|boolean false",
            "2 in (1, 2)|boolean true",
            "3 not in (1, 2)|boolean true",
            "'A' in ('a', 'b')|boolean false",
            "'A' in~ ('a', 'b')|boolean true",
            "'A' not in~ ('a')|boolean false",
            "'A' !in ('a')|boolean true",
            "'A' !in~ ('a')|boolean false",
            "1 in (2, field)|null",
            "1 in (1, field)|boolean true",
            "field in (1)|null",
            "null is null|boolean true",
            "1 is null|boolean false",
            "1 is not null|boolean true",
            "null is distinct from null|boolean false",
            "1 is distinct from null|boolean true",
            "1 is distinct from 1.0|boolean false",
            "1 is not distinct from null|boolean false",
            "null is not distinct from null|boolean true",
            "1h in (2h, 60m)|boolean true"})
    void conditions(final String expression, final String expected) throws ParseException {
        assertThat(describe(eval(expression, ValNull.INSTANCE))).isEqualTo(expected);
    }

    // Case matters for like, matches regex and =, and not for contains, starts with and ends with. The other way is
    // written with ~ or _cs. not, or Kusto's !, gives the opposite.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "field like 'a%'|string:abc|boolean true",
            "field like 'a%'|string:ABC|boolean false",
            "field like~ 'a%'|string:ABC|boolean true",
            "field like 'a_c'|string:abc|boolean true",
            "field like 'b'|string:abc|boolean false",
            "field like 'a\\\\_c'|string:a_c|boolean true",
            "field like 'a\\\\_c'|string:abc|boolean false",
            "field like \"\"\"100\\%\"\"\"|string:100%|boolean true",
            "field like '%'|string:a\\nb|boolean true",
            "field not like 'a%'|string:abc|boolean false",
            "field matches regex 'b'|string:abc|boolean true",
            "field matches regex 'b'|string:ABC|boolean false",
            "field matches regex~ 'b'|string:ABC|boolean true",
            "field matches regex '^b'|string:abc|boolean false",
            "field not matches regex 'z'|string:abc|boolean true",
            "field contains 'b'|string:ABC|boolean true",
            "field contains_cs 'b'|string:ABC|boolean false",
            "field !contains 'b'|string:ABC|boolean false",
            "field !contains_cs 'b'|string:ABC|boolean true",
            "field not contains 'z'|string:ABC|boolean true",
            "contains(field, 'b')|string:ABC|boolean true",
            "field has 'LOGIN'|string:Failed login|boolean true",
            "field has_cs 'LOGIN'|string:Failed login|boolean false",
            "field !has 'log'|string:Failed login|boolean true",
            "field !has_cs 'LOGIN'|string:Failed login|boolean true",
            "field !has_cs 'login'|string:Failed login|boolean false",
            "field has '\"failed login\"'|string:a failed login|boolean true",
            "has(field, 'failed')|string:Failed login|boolean true",
            "field starts with 'a'|string:Abc|boolean true",
            "field starts with_cs 'a'|string:Abc|boolean false",
            "field startswith 'a'|string:Abc|boolean true",
            "field startswith_cs 'A'|string:Abc|boolean true",
            "field !startswith 'a'|string:Abc|boolean false",
            "field not starts with 'b'|string:Abc|boolean true",
            "field ends with 'C'|string:abc|boolean true",
            "field ends with_cs 'C'|string:abc|boolean false",
            "field endswith 'C'|string:abc|boolean true",
            "field !endswith_cs 'C'|string:abc|boolean true",
            "field =~ 'abc'|string:ABC|boolean true",
            "field !~ 'abc'|string:ABC|boolean false",
            "field = 'abc'|string:ABC|boolean false",
            "field like 'a'|null|null",
            "field contains 'a'|null|null",
            "field like 'a'|error:bad|error bad",
            "field like '5'|long:5|error 'like' takes a string, but is given a long. Cast it, as in toString(x)",
            "field contains '5'|long:5|error contains() takes a string, but is given a long. Cast it, as in "
            + "toString(x)"})
    void textOperators(final String expression, final String field, final String expected) throws ParseException {
        assertThat(describe(eval(expression, field(field)))).isEqualTo(expected);
    }

    // Text operators take text, so a constant of another type is refused.
    @Test
    void textOperatorOfAConstantThatIsNotText() {
        assertThatThrownBy(() -> eval("5 like '5'", ValNull.INSTANCE))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("'like' takes a string as its 1st argument, but is given a long");
    }

    // An expression with an operator is written back as it was, so that it is read again as the same.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "field like 'a%'|like",
            "field like~ 'a%'|like~",
            "field not like 'a%'|like",
            "field matches regex 'b'|matches regex",
            "field matches regex~ 'b'|matches regex~",
            "field contains 'a'|contains",
            "field contains_cs 'a'|contains_cs",
            "field has 'a'|has",
            "field has_cs 'a'|has_cs",
            "field !contains 'a'|contains",
            "field starts with 'a'|starts with",
            "field starts with_cs 'a'|starts with_cs",
            "field startswith 'a'|starts with",
            "field ends with 'a'|ends with",
            "field ends with_cs 'a'|ends with_cs",
            "field =~ 'abc'|=~",
            "field !~ 'abc'|!~",
            "field == 'abc'|=",
            "field in ('a', 'b')|in",
            "field in~ ('a', 'b')|in~",
            "field !in ('a')|in",
            "field between 'a' and 'b'|>=",
            "field not between 'a' and 'b'|<=",
            "field is null|isNull",
            "field is not null|isNull",
            "replace(field, '\\n\\t\\r', ' ')|\\n\\t\\r",
            "contains(field, 'a')|contains(",
            "distinct(field, ', ')|distinct("})
    void writtenBackAsItWas(final String expression, final String written) throws ParseException {
        final String text = parse(expression).toString();
        assertThat(text).contains(written);
        assertThat(parse(text).toString()).isEqualTo(text);
    }

    // A value is written back so that it is read again as the same value, of the same type.
    @Test
    void valuesWrittenBackAsTheyWere() throws ParseException {
        final List<Val> values = List.of(
                ValLong.create(Long.MIN_VALUE),
                ValInteger.create(5),
                ValDouble.create(5),
                ValDouble.create(-0.5),
                ValDouble.create(1e20),
                ValDouble.create(1e21),
                ValDouble.create(1e-7),
                ValFloat.create(0.1F),
                ValDecimal.create(new BigDecimal("0.10")),
                ValDecimal.create(new BigDecimal("12345678901234567890")),
                ValBoolean.TRUE,
                ValString.create("it's \\ a\nb\tc\rd"),
                ValDate.create(LocalDate.of(2024, 7, 1)),
                ValDateTime.create(Instant.parse("2024-07-01T09:30:00.123456789Z")),
                ValDuration.create(Duration.parse("-PT26H30M0.000000001S")),
                ValPeriod.create(Period.of(1, 2, 3)),
                ValIp.create(new byte[]{10, 0, 0, 1}),
                ValNull.INSTANCE);
        for (final Val value : values) {
            final StringBuilder sb = new StringBuilder();
            value.appendString(sb);
            final Val read = eval(sb.toString(), ValNull.INSTANCE);
            assertThat(read).as(sb.toString()).isEqualTo(value);
            assertThat(read.type()).as(sb.toString()).isEqualTo(value.type());
        }
    }

    // A name can have any number of dots, as a field of a joined source or a nested field does.
    @Test
    void namesWithDots() throws ParseException {
        assertThat(parse("source.geo.city").toString()).isEqualTo("${source.geo.city}");
        assertThat(parse("${a b}.c").toString()).isEqualTo("${a b.c}");
    }

    // A name on its own that a query gives is a name, whatever it is.
    @Test
    void nameOnItsOwn() throws ParseException {
        for (final String name : new String[]{"Matches", "Null", "annotation:Status", "Feed Name", "true"}) {
            assertThat(new ExpressionParser(new ParamFactory(Map.of())).parseName(new FieldIndex(), name).toString())
                    .isEqualTo("${" + name + "}");
        }
    }

    // A mistake in an expression that is part of a longer text, such as a query, is at its place in that text.
    @Test
    void mistakeIsAtItsPlaceInTheLongerText() {
        final char[] chars = "eval x = 1 + 07 // end".toCharArray();
        final List<AbstractToken> tokens = List.of(
                new Token(TokenType.NUMBER, chars, 9, 9),
                new Token(TokenType.NUMBER, chars, 13, 14));
        assertThatThrownBy(() -> new ExpressionParser(new ParamFactory(Map.of()))
                .parse(DateFunctionTestUtil.LONDON, new FieldIndex(), tokens))
                .isInstanceOfSatisfying(TokenException.class, e -> {
                    assertThat(e.getToken().getStart()).isEqualTo(13);
                    assertThat(e.getToken().getChars()).isSameAs(chars);
                });
    }

    // A datetime with no offset needs the time zone of the query, and one with an offset doesn't.
    @Test
    void datetimeWithNoOffsetNeedsTheZone() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.UNKNOWN_ZONE,
                "datetime('2024-07-01T09:00Z')",
                ValNull.INSTANCE).toString()).isEqualTo("2024-07-01T09:00:00.000Z");
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(DateFunctionTestUtil.UNKNOWN_ZONE,
                "datetime('2024-07-01T09:00')", ValNull.INSTANCE))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("Mars/Base");
    }

    private static Expression parse(final String expression) throws ParseException {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("field");
        return new ExpressionParser(new ParamFactory(Map.of()))
                .parse(DateFunctionTestUtil.LONDON, fieldIndex, expression);
    }

    private static Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field);
    }

    // A field of a type, as `type:value`, or `null`.
    private static Val field(final String spec) {
        if (spec == null || spec.equals("null")) {
            return ValNull.INSTANCE;
        }
        final int colon = spec.indexOf(':');
        final String value = spec.substring(colon + 1);
        return switch (spec.substring(0, colon)) {
            case "long" -> ValLong.create(Long.parseLong(value));
            case "string" -> ValString.create(value.replace("\\n", "\n"));
            case "error" -> ValErr.create(value);
            default -> throw new IllegalArgumentException(spec);
        };
    }

    // The type and text of a value, `null` or `error` and its message.
    private static String describe(final Val val) {
        if (val.type().isNull()) {
            return "null";
        } else if (val instanceof final ValErr err) {
            return "error " + err.getMessage();
        }
        return val.type().getName() + " " + val;
    }
}
