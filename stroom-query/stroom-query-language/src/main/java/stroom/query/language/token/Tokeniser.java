/*
 * Copyright 2022 Crown Copyright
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

import stroom.query.api.JoinType;
import stroom.query.api.token.ParamToken;
import stroom.query.api.token.QuotedStringToken;
import stroom.query.api.token.QuotedStringToken.Builder;
import stroom.query.api.token.Token;
import stroom.query.api.token.TokenException;
import stroom.query.api.token.TokenType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class Tokeniser {

    private static final Map<String, Pattern> PATTERN_CACHE = new ConcurrentHashMap<>();

    private static final char DOUBLE_QUOTE_CHAR = '\"';
    private static final char SINGLE_QUOTE_CHAR = '\'';
    private static final char ESCAPE_CHAR = '\\';
    private static final char[] COMMENT = new char[]{'/', '/'};
    private static final char[] BLOCK_COMMENT_START = new char[]{'/', '*'};
    private static final char[] BLOCK_COMMENT_END = new char[]{'*', '/'};
    // A triple-quoted string holds its text as written, with no escapes, so SQL with double quotes
    // and backslashes can be pasted in unchanged.
    private static final char[] TRIPLE_QUOTE = new char[]{'"', '"', '"'};
    // 'join' with its kind, if any, in every spelling JoinType has, e.g. 'left outer join'.
    private static final String JOIN_PATTERN = createJoinPattern();
    // 'as' at the end of plain text, which makes the next word an alias.
    private static final Pattern ENDS_WITH_AS = Pattern.compile("(?:^|\\s)as\\s+$", Pattern.CASE_INSENSITIVE);
    // An ISO 8601 date and time with optional fractional seconds and offset. The digits of an offset with no
    // colon can't go on to be something else, such as the '0100s' of a duration or the year of another date.
    // A literal of a duration, as 1h30m, or of a period, as P1M.
    private static final String TIME_LITERAL_REGEX = "(?:\\d++(?:ns|us|ms|s|m|h|d|w))+|P(?:\\d++[YMWD])+";
    private static final String DATE_TIME_PATTERN =
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?"
            + "(?:Z|[+-](?:0\\d|1[0-8])(?::?\\d{2})?(?![\\w.:]|-\\d{2}-))?";

    // A number with an exponent, e.g. '1.5e-3', that is not part of a longer word such as 'host:1e5'.
    private static final String EXPONENT_NUMBER_PATTERN =
            "(?<![^,^/*%+\\-<>=])\\d+(?:\\.\\d+)?[eE][+-]?\\d+(?=[,^/*%+\\-<>=]|!=|$)";

    private List<Token> tokens;

    private Tokeniser(final String string) {
        if (string == null || string.isBlank()) {
            throw new TokenException(null, "Empty query");
        }

        final char[] chars = string.toCharArray();
        final Token unknown = new Token(TokenType.UNKNOWN, chars, 0, chars.length - 1);
        tokens = Collections.singletonList(unknown);

        // Tag quoted strings and comments.
        tokens = extractQuotedTokens(tokens);

        // Add support for parameters.
        tokens = splitParam("\\$\\{[^}]*}", 0, TokenType.PARAM, tokens);

        // Tag keywords.
        TokenType.ALL_KEYWORDS.forEach(token -> {
            // `timezone` is a word of the language only at the start of its clause, which the grammar of StroomQL
            // reads, so this tokeniser leaves it as a name, with the clause that it follows.
            if (!TokenType.TIMEZONE.equals(token)) {
                tokens = tagKeyword(getKeywordPattern(token), token, tokens);
            }
        });
        // A bracketed query starts with 'from' straight after its bracket, as in '(from X ...)'.
        tokens = split("(\\()(from)(\\s|$)", 2, TokenType.FROM, tokens);
        // 'sql' is only a keyword straight after 'from <data source>' or a joined source, so a field
        // or data source named sql elsewhere is not affected.
        tokens = untagSqlOutsideItsClause(tokens);
        // 'join' is only a keyword where a join line can start and 'on' only in a join line, so a field
        // or data source with either name elsewhere is not affected.
        tokens = untagJoinWordsOutsideJoinLines(tokens);

        // Treat NOT/AND/OR as keywords if they are in an expression to make sure they aren't treated as functions,
        // e.g. not().
        tokens = tagLogicalOperators(tokens);

        // Treat other conjunctions as keywords.
        tokens = tagKeyword("in", TokenType.IN, tokens);
        tokens = tagKeyword("by", TokenType.BY, tokens);
        tokens = tagKeyword("as", TokenType.AS, tokens);
        tokens = tagKeyword("between", TokenType.BETWEEN, tokens);
        tokens = tagKeyword("dictionary", TokenType.DICTIONARY, tokens);

        // Tag functions.
        // A name can hold `_`, as Kusto's names such as `datetime_diff` do.
        tokens = split("([a-z][a-zA-Z_]*)(\\()", 1, TokenType.FUNCTION_NAME, tokens);

        // Tag brackets.
        tokens = split("\\(", 0, TokenType.OPEN_BRACKET, tokens);
        tokens = split("\\)", 0, TokenType.CLOSE_BRACKET, tokens);

        // Tag null conditions.
        tokens = split("(^|\\s)(is[\\s]+null)(\\s|$)", 2, TokenType.IS_NULL, tokens);
        tokens = split("(^|\\s)(is[\\s]+not[\\s]+null)(\\s|$)", 2, TokenType.IS_NOT_NULL, tokens);

        // Tag whitespace.
        tokens = split("\\s+", 0, TokenType.WHITESPACE, tokens);

        // Tag dates.
        tokens = split(DATE_TIME_PATTERN, 0, TokenType.DATE_TIME, tokens);

        // Tag numbers with exponents before their signs can be taken for operators.
        tokens = split(EXPONENT_NUMBER_PATTERN, 0, TokenType.NUMBER, tokens);

        tokens = split(",", 0, TokenType.COMMA, tokens);
        tokens = split("\\^", 0, TokenType.ORDER, tokens);
        tokens = split("/", 0, TokenType.DIVISION, tokens);
        tokens = split("\\*", 0, TokenType.MULTIPLICATION, tokens);
        tokens = split("%", 0, TokenType.MODULUS, tokens);
        tokens = split("\\+", 0, TokenType.PLUS, tokens);
        tokens = split("\\-", 0, TokenType.MINUS, tokens);
        tokens = split("!=", 0, TokenType.NOT_EQUALS, tokens);
        tokens = split("<=", 0, TokenType.LESS_THAN_OR_EQUAL_TO, tokens);
        tokens = split(">=", 0, TokenType.GREATER_THAN_OR_EQUAL_TO, tokens);
        tokens = split("<", 0, TokenType.LESS_THAN, tokens);
        tokens = split(">", 0, TokenType.GREATER_THAN, tokens);
        tokens = split("=", 0, TokenType.EQUALS, tokens);

        // Tag durations.
        // Patterns here ignore case, so a unit in the wrong case is tagged too, and is refused when it is read.
        tokens = split("(^|\\s|\\))(" + TIME_LITERAL_REGEX + ")", 2, TokenType.DURATION, tokens);
        // Tag numbers.
        tokens = split("(^|\\s|\\))(\\d+(\\.\\d+)?)", 2, TokenType.NUMBER, tokens);

        // Tag everything else as a string.
        tokens = categorise(TokenType.STRING, tokens);
    }

    // Tags 'and', 'or' and 'not' in the expression clauses: where, filter, having and on. Each bracket
    // is a level of its own, so the clauses of a bracketed query, as in
    // 'where X in (from Y select Z) and A = 1', end at its closing bracket and the clause around it
    // goes on after.
    private static List<Token> tagLogicalOperators(final List<Token> tokens) {
        final List<Token> out = new ArrayList<>();
        // The clause each open bracket is in, innermost last.
        final List<TokenType> outerKeywords = new ArrayList<>();
        TokenType currentKeyword = null;
        for (final Token token : tokens) {
            if (TokenType.ALL_KEYWORDS.contains(token.getTokenType())) {
                currentKeyword = token.getTokenType();
                out.add(token);
            } else if (TokenType.UNKNOWN.equals(token.getTokenType())) {
                // The text between brackets is tagged by the clause it is in. Each piece starts with
                // the bracket before it, so a word straight after '(' is no more a keyword than it was
                // when the text was tagged in one piece.
                final List<Token> pieces = new ArrayList<>();
                final char[] chars = token.getChars();
                int pieceStart = token.getStart();
                for (int i = token.getStart(); i <= token.getEnd(); i++) {
                    if (chars[i] == '(' || chars[i] == ')') {
                        addLogicalOperators(pieces, chars, pieceStart, i - 1, currentKeyword);
                        if (chars[i] == '(') {
                            outerKeywords.add(currentKeyword);
                        } else if (!outerKeywords.isEmpty()) {
                            currentKeyword = outerKeywords.removeLast();
                        }
                        pieceStart = i;
                    }
                }
                addLogicalOperators(pieces, chars, pieceStart, token.getEnd(), currentKeyword);
                out.addAll(pieces);
            } else {
                out.add(token);
            }
        }
        return out;
    }

    // Adds the text from start to end, with 'and', 'or' and 'not' tagged if it is in an expression
    // clause. Plain text is joined to the plain text before it, so a function name and its bracket
    // stay together.
    private static void addLogicalOperators(final List<Token> out,
                                            final char[] chars,
                                            final int start,
                                            final int end,
                                            final TokenType keyword) {
        if (start > end) {
            return;
        }
        List<Token> pieces = List.of(new Token(TokenType.UNKNOWN, chars, start, end));
        if (keyword != null && TokenType.EXPRESSION_KEYWORDS.contains(keyword)) {
            pieces = tagKeyword("and", TokenType.AND, pieces);
            pieces = tagKeyword("or", TokenType.OR, pieces);
            pieces = tagKeyword("not", TokenType.NOT, pieces);
        }
        pieces.forEach(piece -> addJoiningUnknown(out, piece));
    }

    // Every spelling of every kind of join, longest first so 'left outer join' isn't read as 'left'
    // followed by something else, with any white space between the words.
    private static String createJoinPattern() {
        final List<String> spellings = new ArrayList<>();
        for (final JoinType type : JoinType.values()) {
            spellings.add(type.getDisplayValue());
            spellings.add(type.getLongSpelling());
        }
        spellings.sort(Comparator.comparingInt(String::length).reversed());
        return spellings.stream()
                .map(spelling -> spelling.replace(" ", "\\s+"))
                .collect(Collectors.joining("|", "(?:", ")"));
    }

    // The pattern of a keyword's text. A join line starts with 'join' or with its kind and 'join', as in
    // 'left join', which is a single token so the kind does not end up in the clause before it.
    private static String getKeywordPattern(final TokenType keyword) {
        if (TokenType.JOIN.equals(keyword)) {
            return JOIN_PATTERN;
        }
        return keyword.toString().toLowerCase(Locale.ROOT);
    }

    public static List<Token> tagKeyword(final String pattern, final TokenType tokenType, final List<Token> tokens) {
        return split("(^\\s*|[^=]\\s+|\\))(" + pattern + ")(\\s|\\(|$)", 2, tokenType, tokens);
    }

    public static List<Token> parse(final String string) {
        return new Tokeniser(string).tokens;
    }

    public static List<Token> categorise(final TokenType tokenType,
                                   final List<Token> tokens) {
        final List<Token> out = new ArrayList<>();
        for (final Token token : tokens) {
            if (TokenType.UNKNOWN.equals(token.getTokenType())) {
                final Token.Builder builder = new Token.Builder()
                        .tokenType(tokenType)
                        .chars(token.getChars())
                        .start(token.getStart())
                        .end(token.getEnd());
                out.add(builder.build());
            } else {
                out.add(token);
            }
        }
        return out;
    }

    public static List<Token> split(final String regex,
                              final int group,
                              final TokenType tokenType,
                              final List<Token> tokens) {
        final List<Token> out = new ArrayList<>();
        for (final Token token : tokens) {
            if (TokenType.UNKNOWN.equals(token.getTokenType())) {
                out.addAll(splitUnknown(regex, group, tokenType, token));
            } else {
                out.add(token);
            }
        }
        return out;
    }

    private static List<Token> splitUnknown(final String regex,
                                     final int group,
                                     final TokenType tokenType,
                                     final Token token) {
        final Pattern pattern = getPattern(regex);
        final List<Token> out = new ArrayList<>();
        final String str = new String(token.getChars(),
                token.getStart(),
                token.getEnd() - token.getStart() + 1);
        final Matcher matcher = pattern.matcher(str);

        int lastPos = 0;
        while (matcher.find()) {
            final int start = matcher.start(group);
            final int end = matcher.end(group);
            if (start != -1 && end != -1) {
                if (start > lastPos) {
                    out.add(new Token.Builder()
                            .tokenType(token.getTokenType())
                            .chars(token.getChars())
                            .start(token.getStart() + lastPos)
                            .end(token.getStart() + start - 1)
                            .build());
                }

                out.add(new Token.Builder()
                        .tokenType(tokenType)
                        .chars(token.getChars())
                        .start(token.getStart() + start)
                        .end(token.getStart() + end - 1)
                        .build());
                lastPos = end;
            }
        }

        if (token.getStart() + lastPos <= token.getEnd()) {
            out.add(new Token.Builder()
                    .tokenType(token.getTokenType())
                    .chars(token.getChars())
                    .start(token.getStart() + lastPos)
                    .end(token.getEnd())
                    .build());
        }
        return out;
    }

    private List<Token> splitParam(final String regex,
                                   final int group,
                                   final TokenType tokenType,
                                   final List<Token> tokens) {
        final Pattern pattern = getPattern(regex);
        final List<Token> out = new ArrayList<>();
        for (final Token token : tokens) {
            if (TokenType.UNKNOWN.equals(token.getTokenType())) {
                final String str = new String(token.getChars(),
                        token.getStart(),
                        token.getEnd() - token.getStart() + 1);
                final Matcher matcher = pattern.matcher(str);

                int lastPos = 0;
                while (matcher.find()) {
                    final int start = matcher.start(group);
                    final int end = matcher.end(group);
                    if (start != -1 && end != -1) {
                        if (start > lastPos) {
                            out.add(new Token.Builder()
                                    .tokenType(token.getTokenType())
                                    .chars(token.getChars())
                                    .start(token.getStart() + lastPos)
                                    .end(token.getStart() + start - 1)
                                    .build());
                        }

                        out.add(new ParamToken.Builder()
                                .tokenType(tokenType)
                                .chars(token.getChars())
                                .start(token.getStart() + start)
                                .end(token.getStart() + end - 1)
                                .build());
                        lastPos = end;
                    }
                }

                if (token.getStart() + lastPos <= token.getEnd()) {
                    out.add(new Token.Builder()
                            .tokenType(token.getTokenType())
                            .chars(token.getChars())
                            .start(token.getStart() + lastPos)
                            .end(token.getEnd())
                            .build());
                }
            } else {
                out.add(token);
            }
        }
        return out;
    }

    public static List<Token> extractQuotedTokens(final List<Token> tokens) {
        final List<Token> out = new ArrayList<>();
        for (final Token token : tokens) {
            if (TokenType.UNKNOWN.equals(token.getTokenType())) {
                // Break the string into quoted text blocks.
                int lastPos = token.getStart();
                boolean inQuote = false;
                boolean escape = false;
                boolean inComment = false;
                boolean inBlockComment = false;
                TokenType outputType = null;
                for (int i = token.getStart(); i <= token.getEnd(); i++) {
                    final char c = token.getChars()[i];
                    if (inQuote) {
                        if (escape) {
                            escape = false;
                        } else {
                            if (c == ESCAPE_CHAR) {
                                escape = true;
                            } else if ((c == DOUBLE_QUOTE_CHAR && outputType == TokenType.DOUBLE_QUOTED_STRING)
                                    || (c == SINGLE_QUOTE_CHAR && outputType == TokenType.SINGLE_QUOTED_STRING)) {
                                inQuote = false;
                                if (lastPos < i) {
                                    final QuotedStringToken quotedStringToken = new Builder()
                                            .tokenType(outputType)
                                            .chars(token.getChars())
                                            .start(lastPos)
                                            .end(i)
                                            .build();
                                    out.add(quotedStringToken);
                                }
                                lastPos = i + 1;
                            }
                        }
                    } else if (inComment) {
                        if (c == '\n') {
                            inComment = false;
                            out.add(new Token(TokenType.COMMENT, token.getChars(), lastPos, i - 1));
                            lastPos = i;
                        }
                    } else if (inBlockComment) {
                        if (escape) {
                            escape = false;
                        } else {
                            if (c == ESCAPE_CHAR) {
                                escape = true;
                            } else if (testChars(token, BLOCK_COMMENT_END, i)) {
                                inBlockComment = false;
                                out.add(new Token(TokenType.BLOCK_COMMENT, token.getChars(), lastPos, i + 1));
                                lastPos = i + 2;
                            }
                        }
                    } else if (testChars(token, TRIPLE_QUOTE, i)) {
                        final int close = findTripleQuoteEnd(token, i + TRIPLE_QUOTE.length);
                        if (lastPos < i) {
                            out.add(new Token(TokenType.UNKNOWN, token.getChars(), lastPos, i - 1));
                        }
                        if (close < 0) {
                            // Not closed, so leave the rest as unknown text, as for other quotes.
                            lastPos = i;
                            break;
                        }
                        final int textStart = i + TRIPLE_QUOTE.length;
                        out.add(new QuotedStringToken(
                                TokenType.DOUBLE_QUOTED_STRING,
                                token.getChars(),
                                i,
                                close + TRIPLE_QUOTE.length - 1,
                                new String(token.getChars(), textStart, close - textStart)));
                        lastPos = close + TRIPLE_QUOTE.length;
                        i = lastPos - 1;
                    } else if (c == DOUBLE_QUOTE_CHAR || c == SINGLE_QUOTE_CHAR) {
                        outputType = c == DOUBLE_QUOTE_CHAR
                                ? TokenType.DOUBLE_QUOTED_STRING
                                : TokenType.SINGLE_QUOTED_STRING;
                        inQuote = true;
                        if (lastPos < i) {
                            out.add(new Token(TokenType.UNKNOWN, token.getChars(), lastPos, i - 1));
                        }
                        lastPos = i;

                    } else if (testChars(token, COMMENT, i)) {
                        // Comment.
                        inComment = true;
                        if (lastPos < i) {
                            out.add(new Token(TokenType.UNKNOWN, token.getChars(), lastPos, i - 1));
                        }
                        lastPos = i;
                    } else if (testChars(token, BLOCK_COMMENT_START, i)) {
                        // Block comment.
                        inBlockComment = true;
                        if (lastPos < i) {
                            out.add(new Token(TokenType.UNKNOWN, token.getChars(), lastPos, i - 1));
                        }
                        lastPos = i;
                    }
                }

                if (lastPos <= token.getEnd()) {
                    TokenType tokenType = TokenType.UNKNOWN;
                    if (inComment) {
                        tokenType = TokenType.COMMENT;
                    } else if (inBlockComment) {
                        tokenType = TokenType.BLOCK_COMMENT;
                    }
                    out.add(new Token(tokenType, token.getChars(), lastPos, token.getEnd()));
                }
            } else {
                out.add(token);
            }
        }
        return out;
    }

    // The index of the closing triple quote at or after the given index, or -1 if there is none.
    // In a run of more than three quotes the last three close the string, so the text can end with
    // a quote, as SQL ending with a quoted identifier does.
    private static int findTripleQuoteEnd(final Token token, final int from) {
        for (int i = from; i <= token.getEnd(); i++) {
            if (testChars(token, TRIPLE_QUOTE, i)) {
                int close = i;
                while (close + TRIPLE_QUOTE.length <= token.getEnd()
                       && token.getChars()[close + TRIPLE_QUOTE.length] == DOUBLE_QUOTE_CHAR) {
                    close++;
                }
                return close;
            }
        }
        return -1;
    }

    /// Finds whether text ends inside a triple-quoted string that has not been closed, as it does
    /// while SQL is being typed into a `sql` clause.
    ///
    /// @param text Query text, such as the text before the cursor.
    /// @return True if the text ends inside an unclosed triple-quoted string.
    public static boolean endsInsideTripleQuotedString(final String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        final char[] chars = text.toCharArray();
        final List<Token> tokens = extractQuotedTokens(
                List.of(new Token(TokenType.UNKNOWN, chars, 0, chars.length - 1)));
        final Token last = tokens.getLast();
        return TokenType.UNKNOWN.equals(last.getTokenType())
               && last.getText().startsWith(new String(TRIPLE_QUOTE));
    }

    // Turns each SQL keyword back into plain text unless it comes straight after 'from' and the data
    // source, with only white space or comments between. Neighbouring plain text is joined up again,
    // so the text is tokenised exactly as it was before 'sql' was a keyword. 'sql' followed by a
    // triple-quoted string stays a keyword wherever it is, as it can only be a misplaced sql clause,
    // which the parser then reports as being in the wrong place.
    private static List<Token> untagSqlOutsideItsClause(final List<Token> tokens) {
        final List<Token> out = new ArrayList<>(tokens.size());
        TokenType lastKeyword = null;
        boolean valueSinceKeyword = false;
        for (int i = 0; i < tokens.size(); i++) {
            final Token token = tokens.get(i);
            final boolean afterSource = TokenType.FROM.equals(lastKeyword) || TokenType.JOIN.equals(lastKeyword);
            final boolean keepSql = (afterSource && valueSinceKeyword)
                                    || isFollowedByTripleQuotedString(tokens, i);
            final Token current = TokenType.SQL.equals(token.getTokenType()) && !keepSql
                    ? new Token(TokenType.UNKNOWN, token.getChars(), token.getStart(), token.getEnd())
                    : token;

            if (TokenType.ALL_KEYWORDS.contains(current.getTokenType())) {
                lastKeyword = current.getTokenType();
                valueSinceKeyword = false;
            } else if (!TokenType.COMMENT.equals(current.getTokenType())
                       && !TokenType.BLOCK_COMMENT.equals(current.getTokenType())
                       && !current.getText().isBlank()) {
                valueSinceKeyword = true;
            }

            addJoiningUnknown(out, current);
        }
        return out;
    }

    // Turns each 'join' and 'on' keyword back into plain text unless it is where a join line can be,
    // so a field or data source with either name keeps working. A join line can only start after the
    // from source, a sql clause or another join line's keys. 'on' is only a keyword once in each join
    // line, after its source. Brackets are followed so that the clauses of a bracketed query, as in
    // 'join (from X where Y) as x on ...', do not hide the clauses around them.
    private static List<Token> untagJoinWordsOutsideJoinLines(final List<Token> tokens) {
        final List<Token> out = new ArrayList<>(tokens.size());
        // The clause state of each open bracket level.
        final List<ClauseState> levels = new ArrayList<>();
        levels.add(new ClauseState());
        for (int i = 0; i < tokens.size(); i++) {
            final Token token = tokens.get(i);
            final TokenType tokenType = token.getTokenType();
            final ClauseState state = levels.getLast();
            if (TokenType.JOIN.equals(tokenType)) {
                addJoin(token, state, looksLikeJoinLine(tokens, i), out);
            } else if (TokenType.ON.equals(tokenType)) {
                if (state.awaitingOn) {
                    state.keyword(TokenType.ON);
                    addJoiningUnknown(out, token);
                } else {
                    state.valueSinceKeyword = true;
                    addJoiningUnknown(out, toUnknown(token, token.getStart()));
                }
            } else if (TokenType.ALL_KEYWORDS.contains(tokenType)) {
                state.keyword(tokenType);
                addJoiningUnknown(out, token);
            } else {
                if (TokenType.UNKNOWN.equals(tokenType)) {
                    followBrackets(token, levels);
                } else if (!TokenType.COMMENT.equals(tokenType) && !TokenType.BLOCK_COMMENT.equals(tokenType)) {
                    state.valueSinceKeyword = true;
                }
                addJoiningUnknown(out, token);
            }
        }
        return out;
    }

    // Adds a join keyword token, or turns it back into plain text where a join line can't be. The
    // first word of a token such as 'Left semi join' is a name rather than part of the kind straight
    // after 'from', where it is the data source, as in 'from Left join X', and straight after 'as',
    // where it is an alias, as in 'from X as Anti join Y'. A misplaced join line stays a keyword, so
    // the parser can say it is out of place.
    private static void addJoin(final Token token,
                                final ClauseState state,
                                final boolean looksLikeJoinLine,
                                final List<Token> out) {
        final boolean noSourceYet = TokenType.FROM.equals(state.lastKeyword) && !state.valueSinceKeyword;
        final boolean afterSource = TokenType.SQL.equals(state.lastKeyword)
                                    || TokenType.ON.equals(state.lastKeyword)
                                    || TokenType.JOIN.equals(state.lastKeyword)
                                    || (TokenType.FROM.equals(state.lastKeyword) && state.valueSinceKeyword);
        final boolean misplacedJoinLine = !TokenType.FROM.equals(state.lastKeyword) && looksLikeJoinLine;
        final boolean joinLine = afterSource || misplacedJoinLine;

        final int secondWordStart = getSecondWordStart(token);
        if (secondWordStart != -1 && (noSourceYet || (joinLine && followsAs(out)))) {
            addJoiningUnknown(out, new Token(TokenType.UNKNOWN, token.getChars(), token.getStart(),
                    secondWordStart - 1));
            out.add(new Token(TokenType.JOIN, token.getChars(), secondWordStart, token.getEnd()));
            state.keyword(TokenType.JOIN);
        } else if (joinLine) {
            state.keyword(TokenType.JOIN);
            out.add(token);
        } else {
            state.valueSinceKeyword = true;
            addJoiningUnknown(out, toUnknown(token, token.getStart()));
        }
    }

    // The position where the second word of a token starts, or -1 if it has only one word.
    private static int getSecondWordStart(final Token token) {
        final char[] chars = token.getChars();
        int i = token.getStart();
        while (i <= token.getEnd() && !Character.isWhitespace(chars[i])) {
            i++;
        }
        while (i <= token.getEnd() && Character.isWhitespace(chars[i])) {
            i++;
        }
        return i <= token.getEnd()
                ? i
                : -1;
    }

    // True if the plain text just before ends with 'as', so the next word is an alias.
    private static boolean followsAs(final List<Token> out) {
        if (out.isEmpty()) {
            return false;
        }
        final Token previous = out.getLast();
        return TokenType.UNKNOWN.equals(previous.getTokenType())
               && ENDS_WITH_AS.matcher(previous.getText()).find();
    }

    // True if the join keyword at the index is followed by a source, a word, quoted name or bracket,
    // and later by 'on', as a join line is. A field named join is followed by an operator, a comma, a
    // keyword or the end instead.
    private static boolean looksLikeJoinLine(final List<Token> tokens, final int index) {
        boolean sourceFollows = false;
        for (int i = index + 1; i < tokens.size(); i++) {
            final Token next = tokens.get(i);
            final TokenType nextType = next.getTokenType();
            if (TokenType.COMMENT.equals(nextType) || TokenType.BLOCK_COMMENT.equals(nextType)) {
                continue;
            }
            final String text = next.getText().stripLeading();
            if (text.isEmpty()) {
                continue;
            }
            if (!sourceFollows) {
                sourceFollows = next instanceof QuotedStringToken
                                || (TokenType.UNKNOWN.equals(nextType)
                                    && (Character.isLetterOrDigit(text.charAt(0)) || text.charAt(0) == '('));
                if (!sourceFollows) {
                    return false;
                }
            } else if (TokenType.ON.equals(nextType)) {
                return true;
            }
        }
        return false;
    }

    private static Token toUnknown(final Token token, final int start) {
        return new Token(TokenType.UNKNOWN, token.getChars(), start, token.getEnd());
    }

    // Opens and closes bracket levels for the brackets in plain text, and notes any other text as a
    // value. Quoted text and comments are already separate tokens, so every bracket here is a real one.
    private static void followBrackets(final Token token, final List<ClauseState> levels) {
        for (int i = token.getStart(); i <= token.getEnd(); i++) {
            final char c = token.getChars()[i];
            if (c == '(') {
                // A bracketed query or expression is a value of the clause it is in.
                levels.getLast().valueSinceKeyword = true;
                levels.add(new ClauseState());
            } else if (c == ')') {
                if (levels.size() > 1) {
                    levels.removeLast();
                }
            } else if (!Character.isWhitespace(c)) {
                levels.getLast().valueSinceKeyword = true;
            }
        }
    }

    // Adds a token, joining it to the token before if both are plain text that touch, so the text is
    // tokenised exactly as it would have been had the keyword never been tagged.
    private static void addJoiningUnknown(final List<Token> out, final Token current) {
        final Token previous = out.isEmpty()
                ? null
                : out.getLast();
        if (previous != null
            && TokenType.UNKNOWN.equals(previous.getTokenType())
            && TokenType.UNKNOWN.equals(current.getTokenType())
            && previous.getEnd() + 1 == current.getStart()) {
            out.set(out.size() - 1, new Token(
                    TokenType.UNKNOWN, previous.getChars(), previous.getStart(), current.getEnd()));
        } else {
            out.add(current);
        }
    }

    // True if the next token after the one at the index, ignoring white space, is triple-quoted.
    private static boolean isFollowedByTripleQuotedString(final List<Token> tokens, final int index) {
        for (int i = index + 1; i < tokens.size(); i++) {
            final Token next = tokens.get(i);
            if (!next.getText().isBlank()) {
                return next instanceof QuotedStringToken
                       && next.getText().startsWith(new String(TRIPLE_QUOTE));
            }
        }
        return false;
    }

    private static boolean testChars(final Token token, final char[] test, final int pos) {
        if (pos + test.length - 1 > token.getEnd()) {
            return false;
        }
        for (int i = 0; i < test.length; i++) {
            final char c1 = token.getChars()[pos + i];
            final char c2 = test[i];
            if (c1 != c2) {
                return false;
            }
        }
        return true;
    }

    private static Pattern getPattern(final String regex) {
        return PATTERN_CACHE.computeIfAbsent(regex, k ->
                Pattern.compile(k, Pattern.CASE_INSENSITIVE));
    }


    // --------------------------------------------------------------------------------


    // Where the tokens of one bracket level have got to: the last clause keyword, whether a value has
    // followed it, and whether a join line is waiting for its 'on'.
    private static final class ClauseState {

        private TokenType lastKeyword;
        private boolean valueSinceKeyword;
        private boolean awaitingOn;

        // A join line waits for its 'on', still waiting after its own sql clause.
        private void keyword(final TokenType keyword) {
            awaitingOn = TokenType.JOIN.equals(keyword)
                         || (TokenType.SQL.equals(keyword) && awaitingOn);
            lastKeyword = keyword;
            valueSinceKeyword = false;
        }
    }
}
