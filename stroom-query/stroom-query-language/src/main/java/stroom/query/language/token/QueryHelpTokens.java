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
import stroom.query.language.grammar.StroomQLLexer;

import org.antlr.v4.runtime.CharStreams;

import java.util.ArrayList;
import java.util.List;

/// Reads a query that is only part written, as it is up to where it is being typed, into tokens for the help that
/// the editor offers there. The tokens are those of the lexer of StroomQL, so that a word is read as the grammar
/// reads it, and each is given the kind of token that the help's rules know.
public final class QueryHelpTokens {

    private static final String SQL = "sql";
    private static final String DICTIONARY = "dictionary";
    private static final String TIMEZONE = "timezone";
    private static final String PARAM = "param";
    private static final String TWO_QUOTES = "\"\"";

    private QueryHelpTokens() {
        // Static methods only.
    }

    /// Reads a query that is only part written into tokens, with white space and comments, which the help counts.
    /// `sql` is the keyword of a sql clause after the data source of `from` or of a join, or before triple quotes,
    /// but not as an alias, `dictionary` is one after `in`, and `timezone` is one after the data sources of `from`
    /// and the join lines, before its zone. `is null`, `is not null`, `is distinct from` and
    /// `is not distinct from` are each one condition, and a name with dots, as `hr.Username`, is one token too, as is
    /// a part of one, as `hr.`.
    ///
    /// @param partialQuery The query up to where it is being typed.
    /// @return The tokens, each with the index of its first and last characters.
    public static List<Token> read(final String partialQuery) {
        final char[] chars = partialQuery.toCharArray();
        final int[] charIndexes = charIndexes(partialQuery);
        final List<? extends org.antlr.v4.runtime.Token> lexed = lex(partialQuery);
        final List<Token> tokens = new ArrayList<>(lexed.size());
        TokenType lastKeyword = null;
        boolean valueSinceKeyword = false;
        int i = 0;
        while (i < lexed.size()) {
            final org.antlr.v4.runtime.Token token = lexed.get(i);
            final int start = token.getStartIndex();
            int end = token.getStopIndex();
            TokenType type = typeOf(token);
            if (token.getType() == StroomQLLexer.NAME || token.getType() == StroomQLLexer.BRACED_NAME) {
                // A name and the names after it with dots are one.
                while (i + 1 < lexed.size()
                       && lexed.get(i + 1).getType() == StroomQLLexer.DOT
                       && lexed.get(i + 1).getStartIndex() == end + 1) {
                    end = lexed.get(i + 1).getStopIndex();
                    i++;
                    if (i + 1 < lexed.size()
                        && isName(lexed.get(i + 1))
                        && lexed.get(i + 1).getStartIndex() == end + 1) {
                        end = lexed.get(i + 1).getStopIndex();
                        i++;
                    }
                }
                if (end == token.getStopIndex()) {
                    type = keywordOfName(token, lexed, i, tokens, lastKeyword, valueSinceKeyword);
                }
            } else if (isOperatorThatIsAFunction(token)) {
                // `contains` and `has`, and their `_cs` forms, are the names of functions where a bracket follows
                // and no value comes before, as in `has(x, 'a')`; after a value, as in `x has ('a')`, they compare.
                final int next = nextWord(lexed, i);
                if (next != -1
                    && lexed.get(next).getType() == StroomQLLexer.LEFT_PAREN
                    && !isValue(previousWord(lexed, i))) {
                    type = TokenType.STRING;
                }
            } else if (token.getType() == StroomQLLexer.IS) {
                // `is null`, `is not null`, `is distinct from` and `is not distinct from`, or as much of them as is
                // written, so that the `from` of one isn't taken as the start of a query.
                final int notAt = nextWord(lexed, i);
                final boolean not = notAt != -1 && lexed.get(notAt).getType() == StroomQLLexer.NOT;
                final int wordAt = not
                        ? nextWord(lexed, notAt)
                        : notAt;
                type = not
                        ? TokenType.IS_NOT_NULL
                        : TokenType.IS_NULL;
                if (wordAt != -1 && lexed.get(wordAt).getType() == StroomQLLexer.NULL) {
                    end = lexed.get(wordAt).getStopIndex();
                    i = wordAt;
                } else if (wordAt != -1 && lexed.get(wordAt).getType() == StroomQLLexer.DISTINCT) {
                    final int fromAt = nextWord(lexed, wordAt);
                    i = fromAt != -1 && lexed.get(fromAt).getType() == StroomQLLexer.FROM
                            ? fromAt
                            : wordAt;
                    end = lexed.get(i).getStopIndex();
                    type = not
                            ? TokenType.EQUALS
                            : TokenType.NOT_EQUALS;
                } else if (not) {
                    end = lexed.get(notAt).getStopIndex();
                    i = notAt;
                }
            }

            if (TokenType.isKeyword(type)) {
                lastKeyword = type;
                valueSinceKeyword = false;
            } else if (type != TokenType.WHITESPACE && type != TokenType.COMMENT && type != TokenType.BLOCK_COMMENT) {
                valueSinceKeyword = true;
            }
            // The lexer counts code points, and the tokens are counted in chars.
            tokens.add(new Token(type, chars, charIndex(charIndexes, start),
                    charIndex(charIndexes, end + 1) - 1));
            i++;
        }
        return tokens;
    }

    /// Tells whether a query that is only part written ends in text that isn't closed, where StroomQL has no help
    /// to offer: in triple quotes, as the SQL of a sql clause is while it is typed, or in single or double quotes on
    /// its last line, as text can't go on to another line.
    ///
    /// @param partialQuery The query up to where it is being typed.
    /// @return Whether it ends in text.
    public static boolean endsInsideText(final String partialQuery) {
        final List<? extends org.antlr.v4.runtime.Token> lexed = lex(partialQuery);
        final int[] charIndexes = charIndexes(partialQuery);
        for (int i = 0; i < lexed.size(); i++) {
            // A quote that the lexer couldn't make text of has no closing quote on its line.
            final org.antlr.v4.runtime.Token token = lexed.get(i);
            if (token.getType() == StroomQLLexer.UNKNOWN
                && (token.getText().equals("'") || token.getText().equals("\""))
                && partialQuery.indexOf('\n', charIndex(charIndexes, token.getStartIndex())) == -1
                && partialQuery.indexOf('\r', charIndex(charIndexes, token.getStartIndex())) == -1) {
                return true;
            }
        }
        return endsInsideTripleQuotedText(lexed);
    }

    private static boolean endsInsideTripleQuotedText(final List<? extends org.antlr.v4.runtime.Token> lexed) {
        for (int i = 0; i + 1 < lexed.size(); i++) {
            // Closed triple quotes are one token, as the longer match, so `""` with a quote straight after it is
            // the start of triple quotes that aren't closed, which hold the rest of the query.
            final org.antlr.v4.runtime.Token token = lexed.get(i);
            final org.antlr.v4.runtime.Token next = lexed.get(i + 1);
            if (TWO_QUOTES.equals(token.getText())
                && next.getStartIndex() == token.getStopIndex() + 1
                && next.getText().startsWith("\"")) {
                return true;
            }
        }
        return false;
    }

    // The index in chars of each index in code points, which the lexer counts in, up to the end of the text, as a
    // character outside the Basic Multilingual Plane, as an emoji, is two chars; or null if each character is one
    // char, as is most often so. Made once for a text, as the help reads the query at each key that is pressed.
    private static int[] charIndexes(final String text) {
        final int codePoints = text.codePointCount(0, text.length());
        if (codePoints == text.length()) {
            return null;
        }
        final int[] indexes = new int[codePoints + 1];
        int charIndex = 0;
        for (int i = 0; i < codePoints; i++) {
            indexes[i] = charIndex;
            charIndex += Character.charCount(text.codePointAt(charIndex));
        }
        indexes[codePoints] = text.length();
        return indexes;
    }

    // The index in chars of an index in code points, by the indexes that charIndexes made.
    private static int charIndex(final int[] charIndexes, final int codePointIndex) {
        if (charIndexes == null) {
            return codePointIndex;
        }
        return charIndexes[Math.max(0, Math.min(codePointIndex, charIndexes.length - 1))];
    }

    private static List<? extends org.antlr.v4.runtime.Token> lex(final String text) {
        final StroomQLLexer lexer = new StroomQLLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        return lexer.getAllTokens();
    }

    private static boolean isName(final org.antlr.v4.runtime.Token token) {
        return token.getType() == StroomQLLexer.NAME || token.getType() == StroomQLLexer.BRACED_NAME;
    }

    // The index of the next token after one that isn't white space or a comment, or -1 if there is none.
    // Whether a token is a text operator that is also the name of a function.
    private static boolean isOperatorThatIsAFunction(final org.antlr.v4.runtime.Token token) {
        return switch (token.getType()) {
            case StroomQLLexer.CONTAINS, StroomQLLexer.CONTAINS_CS, StroomQLLexer.HAS, StroomQLLexer.HAS_CS -> true;
            default -> false;
        };
    }

    // The token before one, other than white space and comments, or null if there is none.
    private static org.antlr.v4.runtime.Token previousWord(final List<? extends org.antlr.v4.runtime.Token> lexed,
                                                           final int index) {
        for (int i = index - 1; i >= 0; i--) {
            final int type = lexed.get(i).getType();
            if (type != StroomQLLexer.WHITESPACE
                && type != StroomQLLexer.LINE_COMMENT
                && type != StroomQLLexer.BLOCK_COMMENT) {
                return lexed.get(i);
            }
        }
        return null;
    }

    // Whether a token ends a value, so that what follows it is an operator.
    private static boolean isValue(final org.antlr.v4.runtime.Token token) {
        if (token == null) {
            return false;
        }
        return switch (token.getType()) {
            case StroomQLLexer.NAME, StroomQLLexer.BRACED_NAME, StroomQLLexer.TEXT, StroomQLLexer.TRIPLE_TEXT,
                 StroomQLLexer.BAD_TEXT, StroomQLLexer.BARE_DATE, StroomQLLexer.BARE_DATETIME,
                 StroomQLLexer.LONG, StroomQLLexer.DOUBLE, StroomQLLexer.BAD_DURATION, StroomQLLexer.BAD_PERIOD,
                 StroomQLLexer.DURATION, StroomQLLexer.PERIOD, StroomQLLexer.TRUE, StroomQLLexer.FALSE,
                 StroomQLLexer.NULL, StroomQLLexer.RIGHT_PAREN, StroomQLLexer.RIGHT_BRACKET -> true;
            default -> false;
        };
    }

    private static int nextWord(final List<? extends org.antlr.v4.runtime.Token> lexed, final int index) {
        for (int i = index + 1; i < lexed.size(); i++) {
            final int type = lexed.get(i).getType();
            if (type != StroomQLLexer.WHITESPACE
                && type != StroomQLLexer.LINE_COMMENT
                && type != StroomQLLexer.BLOCK_COMMENT) {
                return i;
            }
        }
        return -1;
    }

    // The kind of a name, which is a keyword where it is `sql` or `dictionary` in their places.
    private static TokenType keywordOfName(final org.antlr.v4.runtime.Token token,
                                           final List<? extends org.antlr.v4.runtime.Token> lexed,
                                           final int index,
                                           final List<Token> before,
                                           final TokenType lastKeyword,
                                           final boolean valueSinceKeyword) {
        if (token.getType() != StroomQLLexer.NAME) {
            return TokenType.PARAM;
        }
        final String text = token.getText();
        if (SQL.equalsIgnoreCase(text) && !lastWordIs(before, TokenType.AS)) {
            final boolean afterSource = (lastKeyword == TokenType.FROM || lastKeyword == TokenType.JOIN)
                                        && valueSinceKeyword;
            final int next = nextWord(lexed, index);
            final boolean beforeTripleQuotes = next != -1 && lexed.get(next).getType() == StroomQLLexer.TRIPLE_TEXT;
            if (afterSource || beforeTripleQuotes) {
                return TokenType.SQL;
            }
        } else if (DICTIONARY.equalsIgnoreCase(text) && lastWordIs(before, TokenType.IN)) {
            return TokenType.DICTIONARY;
        } else if (TIMEZONE.equalsIgnoreCase(text)
                   // After `as` the word is an alias.
                   && !lastWordIs(before, TokenType.AS)
                   && isAfterSources(lastKeyword, valueSinceKeyword)
                   && isBeforeZone(lexed, index)) {
            return TokenType.TIMEZONE;
        }
        return TokenType.STRING;
    }

    // Whether a word is where a timezone clause can be: after the data source of from, its sql clause or a join
    // line.
    private static boolean isAfterSources(final TokenType lastKeyword, final boolean valueSinceKeyword) {
        return valueSinceKeyword
               && (lastKeyword == TokenType.FROM
                   || lastKeyword == TokenType.SQL
                   || lastKeyword == TokenType.JOIN
                   || lastKeyword == TokenType.ON);
    }

    // Whether what follows a word is the zone of a timezone clause, as far as it is written: nothing yet, text in
    // quotes, or `param` and its bracket.
    private static boolean isBeforeZone(final List<? extends org.antlr.v4.runtime.Token> lexed, final int index) {
        final int next = nextWord(lexed, index);
        if (next == -1) {
            return true;
        }
        final org.antlr.v4.runtime.Token token = lexed.get(next);
        return switch (token.getType()) {
            case StroomQLLexer.TEXT, StroomQLLexer.TRIPLE_TEXT, StroomQLLexer.BAD_TEXT -> true;
            // A quote that isn't closed yet is the start of the zone.
            case StroomQLLexer.UNKNOWN -> token.getText().equals("'") || token.getText().equals("\"");
            case StroomQLLexer.NAME -> {
                final int bracket = nextWord(lexed, next);
                yield PARAM.equalsIgnoreCase(token.getText())
                      && (bracket == -1 || lexed.get(bracket).getType() == StroomQLLexer.LEFT_PAREN);
            }
            default -> false;
        };
    }

    private static boolean lastWordIs(final List<Token> tokens, final TokenType type) {
        for (int i = tokens.size() - 1; i >= 0; i--) {
            final TokenType tokenType = tokens.get(i).getTokenType();
            if (tokenType != TokenType.WHITESPACE
                && tokenType != TokenType.COMMENT
                && tokenType != TokenType.BLOCK_COMMENT) {
                return tokenType == type;
            }
        }
        return false;
    }

    // The kind of a token of the lexer for the help: keywords are themselves, conditions and arithmetic are the
    // kinds that the help takes them as, and values are text, numbers, dates or durations.
    private static TokenType typeOf(final org.antlr.v4.runtime.Token token) {
        return switch (token.getType()) {
            case StroomQLLexer.WHITESPACE -> TokenType.WHITESPACE;
            case StroomQLLexer.LINE_COMMENT -> TokenType.COMMENT;
            case StroomQLLexer.BLOCK_COMMENT -> TokenType.BLOCK_COMMENT;
            case StroomQLLexer.FROM -> TokenType.FROM;
            case StroomQLLexer.WHERE -> TokenType.WHERE;
            case StroomQLLexer.FILTER -> TokenType.FILTER;
            case StroomQLLexer.EVAL -> TokenType.EVAL;
            case StroomQLLexer.EXPAND -> TokenType.EXPAND;
            case StroomQLLexer.SELECT -> TokenType.SELECT;
            case StroomQLLexer.SORT -> TokenType.SORT;
            case StroomQLLexer.GROUP -> TokenType.GROUP;
            case StroomQLLexer.BY -> TokenType.BY;
            case StroomQLLexer.HAVING -> TokenType.HAVING;
            case StroomQLLexer.LIMIT -> TokenType.LIMIT;
            case StroomQLLexer.WINDOW -> TokenType.WINDOW;
            case StroomQLLexer.SHOW -> TokenType.SHOW;
            case StroomQLLexer.JOIN -> TokenType.JOIN;
            case StroomQLLexer.ON -> TokenType.ON;
            case StroomQLLexer.AS -> TokenType.AS;
            case StroomQLLexer.AND -> TokenType.AND;
            case StroomQLLexer.OR -> TokenType.OR;
            case StroomQLLexer.NOT -> TokenType.NOT;
            case StroomQLLexer.BETWEEN -> TokenType.BETWEEN;
            // Each spelling of `in`, as any can be followed by a dictionary.
            case StroomQLLexer.IN, StroomQLLexer.IN_TILDE, StroomQLLexer.BANG_IN,
                 StroomQLLexer.BANG_IN_TILDE -> TokenType.IN;
            case StroomQLLexer.EQUALS, StroomQLLexer.DOUBLE_EQUALS, StroomQLLexer.EQUALS_TILDE,
                 StroomQLLexer.LIKE, StroomQLLexer.LIKE_TILDE, StroomQLLexer.MATCHES,
                 StroomQLLexer.REGEX, StroomQLLexer.REGEX_TILDE, StroomQLLexer.CONTAINS, StroomQLLexer.CONTAINS_CS,
                 StroomQLLexer.STARTS, StroomQLLexer.ENDS, StroomQLLexer.WITH, StroomQLLexer.WITH_CS,
                 StroomQLLexer.STARTSWITH, StroomQLLexer.STARTSWITH_CS, StroomQLLexer.ENDSWITH,
                 StroomQLLexer.ENDSWITH_CS, StroomQLLexer.HAS, StroomQLLexer.HAS_CS -> TokenType.EQUALS;
            case StroomQLLexer.NOT_EQUALS, StroomQLLexer.NOT_TILDE, StroomQLLexer.BANG_CONTAINS,
                 StroomQLLexer.BANG_CONTAINS_CS, StroomQLLexer.BANG_STARTSWITH, StroomQLLexer.BANG_STARTSWITH_CS,
                 StroomQLLexer.BANG_ENDSWITH, StroomQLLexer.BANG_ENDSWITH_CS, StroomQLLexer.BANG_HAS,
                 StroomQLLexer.BANG_HAS_CS -> TokenType.NOT_EQUALS;
            case StroomQLLexer.LESS -> TokenType.LESS_THAN;
            case StroomQLLexer.LESS_EQUAL -> TokenType.LESS_THAN_OR_EQUAL_TO;
            case StroomQLLexer.GREATER -> TokenType.GREATER_THAN;
            case StroomQLLexer.GREATER_EQUAL -> TokenType.GREATER_THAN_OR_EQUAL_TO;
            case StroomQLLexer.PLUS -> TokenType.PLUS;
            case StroomQLLexer.MINUS -> TokenType.MINUS;
            case StroomQLLexer.TIMES -> TokenType.MULTIPLICATION;
            case StroomQLLexer.DIVIDE -> TokenType.DIVISION;
            case StroomQLLexer.MODULUS -> TokenType.MODULUS;
            case StroomQLLexer.POWER -> TokenType.ORDER;
            case StroomQLLexer.LEFT_PAREN, StroomQLLexer.LEFT_BRACKET -> TokenType.OPEN_BRACKET;
            case StroomQLLexer.RIGHT_PAREN, StroomQLLexer.RIGHT_BRACKET -> TokenType.CLOSE_BRACKET;
            case StroomQLLexer.COMMA -> TokenType.COMMA;
            case StroomQLLexer.TEXT, StroomQLLexer.BAD_TEXT -> token.getText().startsWith("'")
                    ? TokenType.SINGLE_QUOTED_STRING
                    : TokenType.DOUBLE_QUOTED_STRING;
            case StroomQLLexer.TRIPLE_TEXT -> TokenType.DOUBLE_QUOTED_STRING;
            case StroomQLLexer.LONG, StroomQLLexer.DOUBLE -> TokenType.NUMBER;
            case StroomQLLexer.BARE_DATE, StroomQLLexer.BARE_DATETIME -> TokenType.DATE_TIME;
            case StroomQLLexer.DURATION, StroomQLLexer.PERIOD, StroomQLLexer.BAD_DURATION,
                 StroomQLLexer.BAD_PERIOD -> TokenType.DURATION;
            case StroomQLLexer.TRUE, StroomQLLexer.FALSE, StroomQLLexer.NULL, StroomQLLexer.DISTINCT,
                 StroomQLLexer.IS, StroomQLLexer.NAME -> TokenType.STRING;
            case StroomQLLexer.BRACED_NAME -> TokenType.PARAM;
            default -> TokenType.UNKNOWN;
        };
    }
}
