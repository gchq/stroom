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

package stroom.query.language.token;

import stroom.query.api.token.Token;
import stroom.query.api.token.TokenType;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests the reading of a query that is only part written, for the help that the editor offers.
class TestQueryHelpTokens {

    /// A text operator of Kusto's is a condition.
    @Test
    void kustoOperatorIsACondition() {
        assertThat(words("where Feed !contains 'a'"))
                .containsExactly(TokenType.WHERE, TokenType.STRING, TokenType.NOT_EQUALS,
                        TokenType.SINGLE_QUOTED_STRING);
        assertThat(words("where Feed startswith_cs \"a\""))
                .containsExactly(TokenType.WHERE, TokenType.STRING, TokenType.EQUALS,
                        TokenType.DOUBLE_QUOTED_STRING);
    }

    /// A text operator that is also a function is a name before a bracket where no value comes before it, as the
    /// name of any function is, and a condition anywhere else.
    @Test
    void textOperatorBeforeABracketIsAFunction() {
        assertThat(words("eval x = has(Message, 'a')"))
                .containsExactly(TokenType.EVAL, TokenType.STRING, TokenType.EQUALS, TokenType.STRING,
                        TokenType.OPEN_BRACKET, TokenType.STRING, TokenType.COMMA, TokenType.SINGLE_QUOTED_STRING,
                        TokenType.CLOSE_BRACKET);
        assertThat(words("select contains_cs (")).containsExactly(TokenType.SELECT, TokenType.STRING,
                TokenType.OPEN_BRACKET);
        assertThat(words("where Message has ('a')")).containsExactly(TokenType.WHERE, TokenType.STRING,
                TokenType.EQUALS, TokenType.OPEN_BRACKET, TokenType.SINGLE_QUOTED_STRING, TokenType.CLOSE_BRACKET);
        assertThat(words("where has(Message, 'a')")).containsExactly(TokenType.WHERE, TokenType.STRING,
                TokenType.OPEN_BRACKET, TokenType.STRING, TokenType.COMMA, TokenType.SINGLE_QUOTED_STRING,
                TokenType.CLOSE_BRACKET);
        assertThat(words("where Message has 'a'")).containsExactly(TokenType.WHERE, TokenType.STRING,
                TokenType.EQUALS, TokenType.SINGLE_QUOTED_STRING);
    }

    /// Literals are read as the grammar reads them.
    @Test
    void literalsAreReadAsTheGrammarReadsThem() {
        assertThat(words("eval d = 1h30m + 2mon, n = 0xFF_FF, t = 2024-01-01T10:00+01:00"))
                .containsExactly(TokenType.EVAL, TokenType.STRING, TokenType.EQUALS, TokenType.DURATION,
                        TokenType.PLUS, TokenType.DURATION, TokenType.COMMA, TokenType.STRING, TokenType.EQUALS,
                        TokenType.NUMBER, TokenType.COMMA, TokenType.STRING, TokenType.EQUALS, TokenType.DATE_TIME);
    }

    /// `is null` and `is not null` are each one condition.
    @Test
    void isNotNullIsOneToken() {
        final List<Token> tokens = QueryHelpTokens.read("where x is not null");

        assertThat(tokens.getLast().getTokenType()).isEqualTo(TokenType.IS_NOT_NULL);
        assertThat(tokens.getLast().getText()).isEqualTo("is not null");
        assertThat(words("where x is null")).endsWith(TokenType.IS_NULL);
        assertThat(words("where x is ")).endsWith(TokenType.IS_NULL);
    }

    /// `is distinct from` is a condition, so that its `from` isn't the start of a query.
    @Test
    void isDistinctFromIsOneCondition() {
        final List<Token> tokens = QueryHelpTokens.read("where a is not distinct from b");

        assertThat(words("where a is not distinct from b"))
                .containsExactly(TokenType.WHERE, TokenType.STRING, TokenType.EQUALS, TokenType.STRING);
        assertThat(tokens.get(4).getText()).isEqualTo("is not distinct from");
        assertThat(words("where a is distinct from "))
                .containsExactly(TokenType.WHERE, TokenType.STRING, TokenType.NOT_EQUALS);
        assertThat(words("where a is distinct")).doesNotContain(TokenType.FROM);
    }

    /// A name with dots is one token, as is a name in `${…}`.
    @Test
    void namesWithDotsAndBracedNames() {
        final List<Token> tokens = QueryHelpTokens.read("on hr.Username = ${my field}");

        assertThat(tokens.get(2).getText()).isEqualTo("hr.Username");
        assertThat(words("on hr.Username = ${my field}"))
                .containsExactly(TokenType.ON, TokenType.STRING, TokenType.EQUALS, TokenType.PARAM);
        assertThat(words("on hr.")).containsExactly(TokenType.ON, TokenType.STRING);
    }

    /// `sql` is a keyword only after a data source, and not as an alias.
    @Test
    void sqlIsAKeywordOnlyInItsPlace() {
        assertThat(words("from X sql")).containsExactly(TokenType.FROM, TokenType.STRING, TokenType.SQL);
        assertThat(words("from X join Y sql")).endsWith(TokenType.JOIN, TokenType.STRING, TokenType.SQL);
        assertThat(words("from sql")).containsExactly(TokenType.FROM, TokenType.STRING);
        assertThat(words("from X where sql = 1")).contains(TokenType.WHERE).doesNotContain(TokenType.SQL);
        assertThat(words("from X as sql")).doesNotContain(TokenType.SQL);
    }

    /// `timezone` is a keyword only after the data sources and before its zone, as text or a parameter.
    @Test
    void timezoneIsAKeywordOnlyInItsPlace() {
        assertThat(words("from X timezone 'Europe/London'"))
                .containsExactly(TokenType.FROM, TokenType.STRING, TokenType.TIMEZONE,
                        TokenType.SINGLE_QUOTED_STRING);
        assertThat(words("from X timezone \"UTC\" where a = 1")).contains(TokenType.TIMEZONE, TokenType.WHERE);
        assertThat(words("from X TimeZone param('tz')")).contains(TokenType.TIMEZONE);
        assertThat(words("from X join Y as y on a = y.a timezone 'UTC'")).contains(TokenType.TIMEZONE);
        assertThat(words("from X sql 'select 1' timezone 'UTC'")).contains(TokenType.SQL, TokenType.TIMEZONE);
        // While it is typed, with nothing or an open quote after it.
        assertThat(words("from X timezone")).containsExactly(TokenType.FROM, TokenType.STRING, TokenType.TIMEZONE);
        assertThat(words("from X timezone 'Eur")).contains(TokenType.TIMEZONE);
        // A field, an alias or a data source of the name is a name.
        assertThat(words("from timezone")).containsExactly(TokenType.FROM, TokenType.STRING);
        assertThat(words("from X as timezone")).doesNotContain(TokenType.TIMEZONE);
        assertThat(words("from X where timezone = 'UTC'")).contains(TokenType.WHERE).doesNotContain(TokenType.TIMEZONE);
        assertThat(words("from X eval timezone = 'UTC'")).doesNotContain(TokenType.TIMEZONE);
        assertThat(words("from X select timezone")).doesNotContain(TokenType.TIMEZONE);
        assertThat(words("from X where a = 1 timezone 'UTC'")).doesNotContain(TokenType.TIMEZONE);
        assertThat(words("from X timezone = 1")).doesNotContain(TokenType.TIMEZONE);
    }

    /// `dictionary` is a keyword only after a spelling of `in`.
    @Test
    void dictionaryIsAKeywordOnlyAfterIn() {
        assertThat(words("where Feed in dictionary My"))
                .containsExactly(TokenType.WHERE, TokenType.STRING, TokenType.IN, TokenType.DICTIONARY,
                        TokenType.STRING);
        assertThat(words("where dictionary = 1")).doesNotContain(TokenType.DICTIONARY);
        assertThat(words("where Feed !in dictionary My")).contains(TokenType.IN, TokenType.DICTIONARY);
        assertThat(words("where Feed in~ dictionary My")).contains(TokenType.IN, TokenType.DICTIONARY);
    }

    /// Each token has where it is in the query.
    @Test
    void tokensHoldWhereTheyAre() {
        final List<Token> tokens = QueryHelpTokens.read("from X\n// c\nwhere");

        assertThat(tokens).extracting(Token::getTokenType)
                .containsExactly(TokenType.FROM, TokenType.WHITESPACE, TokenType.STRING, TokenType.WHITESPACE,
                        TokenType.COMMENT, TokenType.WHITESPACE, TokenType.WHERE);
        assertThat(tokens.getLast().getEnd()).isEqualTo("from X\n// c\nwhere".length() - 1);
    }

    /// Text that isn't closed is found: in triple quotes, or in single or double quotes on the last line.
    @Test
    void textThatIsntClosed() {
        assertThat(List.of(
                "sql \"\"\"select a",
                "sql \"\"\"select \"a\"",
                "sql \"\"\"",
                "where x = 'a",
                "where x = \"a b",
                "where x = 'it\\'s",
                // 'it' is closed, and the quote after it opens text.
                "where x = 'it''s"))
                .allMatch(QueryHelpTokens::endsInsideText);
        assertThat(List.of(
                "sql \"\"\"a\"\"\" where",
                "sql \"\"\"a\"\"\"\"",
                "where x = \"\"",
                "where x = \"a\"",
                "where x = 'a'",
                "where x = 'a\nand y = 1",
                "// \"\"\" 'a"))
                .noneMatch(QueryHelpTokens::endsInsideText);
    }

    /// A character outside the Basic Multilingual Plane, as an emoji, is two chars but one code point to the lexer,
    /// so the tokens after it are still at their places in the query.
    @Test
    void charactersOutsideTheBasicPlane() {
        final List<Token> tokens = QueryHelpTokens.read("where x = '😀' and y is not null");

        assertThat(tokens).filteredOn(token -> token.getTokenType() == TokenType.SINGLE_QUOTED_STRING)
                .singleElement()
                .extracting(Token::getText)
                .isEqualTo("'😀'");
        assertThat(tokens.getLast().getText()).isEqualTo("is not null");
        assertThat(QueryHelpTokens.endsInsideText("where x = '😀' and y = '")).isTrue();
        // Counted in code points, the unclosed quote would seem to be before the newline, so not on the last line.
        assertThat(QueryHelpTokens.endsInsideText("where a = '😀😀😀😀😀' or\nb = '")).isTrue();
        assertThat(QueryHelpTokens.endsInsideText("where a = '😀😀😀😀😀\nor b = 1")).isFalse();
    }

    // The kinds of the tokens that aren't white space or comments.
    private static List<TokenType> words(final String query) {
        return QueryHelpTokens.read(query)
                .stream()
                .map(Token::getTokenType)
                .filter(type -> type != TokenType.WHITESPACE
                                && type != TokenType.COMMENT
                                && type != TokenType.BLOCK_COMMENT)
                .toList();
    }
}
