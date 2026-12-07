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

import stroom.query.api.token.TokenException;
import stroom.query.api.token.TokenType;
import stroom.query.language.grammar.StroomQLLexer;
import stroom.query.language.grammar.StroomQLParser;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/// The text of a piece of StroomQL, which may be part of a longer text, such as an expression of a query, with the
/// parser that reads it. A mistake is reported as a [TokenException] at the place in the longer text that it is, in
/// words of stroom-query-language/docs/types-and-comparisons.md, rather than in those of ANTLR.
final class SourceText {

    private static final Pattern WORD = Pattern.compile("[\\p{L}_][\\p{L}\\p{Nd}_]*");
    private static final Set<Integer> LITERALS = Set.of(
            StroomQLLexer.LONG,
            StroomQLLexer.DOUBLE,
            StroomQLLexer.DATE,
            StroomQLLexer.DATETIME,
            StroomQLLexer.DURATION,
            StroomQLLexer.PERIOD);
    private static final Set<String> CALENDAR_UNITS = Set.of("d", "w", "M", "y", "mon");

    private final char[] chars;
    private final int start;
    private final String text;

    /// @param chars The longer text.
    /// @param start Where the piece starts in it.
    /// @param end   Where the piece ends in it, after its last character.
    SourceText(final char[] chars, final int start, final int end) {
        this.chars = chars;
        this.start = start;
        this.text = new String(chars, start, end - start);
    }

    /// Makes a parser of the text, which throws a [TokenException] at the first mistake.
    ///
    /// @return The parser.
    /// @throws TokenException If a literal has a letter or digit straight after it.
    StroomQLParser parser() {
        final StroomQLLexer lexer = new StroomQLLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        final CommonTokenStream tokens = new CommonTokenStream(lexer);
        tokens.fill();
        checkNothingAfterLiterals(tokens.getTokens());
        final StroomQLParser parser = new StroomQLParser(tokens);
        parser.removeErrorListeners();
        parser.addErrorListener(new ErrorListener());
        return parser;
    }

    /// Refuses what is written at a token.
    ///
    /// @param token   The token.
    /// @param message Why it is refused.
    /// @return The exception to throw.
    TokenException refuse(final Token token, final String message) {
        return refuse(token, message, null);
    }

    /// Refuses what is written at a token, for a reason that has an exception of its own.
    ///
    /// @param token   The token.
    /// @param message Why it is refused.
    /// @param cause   The exception that says why, or null.
    /// @return The exception to throw.
    TokenException refuse(final Token token, final String message, final Throwable cause) {
        return refuse(token, token, message, cause);
    }

    // Refuses what is written from one token to another.
    private TokenException refuse(final Token first, final Token token, final String message, final Throwable cause) {
        final int last = Math.max(text.length() - 1, 0);
        final int from = first.getType() == Token.EOF
                ? last
                : Math.min(toCharIndex(first.getStartIndex()), last);
        final int to = token.getType() == Token.EOF
                ? last
                : Math.max(from, Math.min(toCharIndex(token.getStopIndex() + 1) - 1, last));
        final TokenException exception = new TokenException(new stroom.query.api.token.Token(
                TokenType.UNKNOWN, chars, start + from, start + to), message);
        if (cause != null) {
            exception.initCause(cause);
        }
        return exception;
    }

    // ANTLR counts code points, and the text is counted in chars.
    private int toCharIndex(final int codePointIndex) {
        try {
            return text.offsetByCodePoints(0, codePointIndex);
        } catch (final IndexOutOfBoundsException e) {
            return text.length();
        }
    }

    // A literal that a letter or a digit comes straight after is refused, as in 07, 5L, 1d2h and 1.5d.
    private void checkNothingAfterLiterals(final List<Token> tokens) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            final Token literal = tokens.get(i);
            final Token next = tokens.get(i + 1);
            if (LITERALS.contains(literal.getType())
                && next.getType() != Token.EOF
                && next.getChannel() == Token.DEFAULT_CHANNEL
                && next.getStartIndex() == literal.getStopIndex() + 1) {
                final char first = next.getText().charAt(0);
                if (Character.isLetterOrDigit(first) || first == '_' || next.getType() == StroomQLLexer.DOT) {
                    throw refuse(literal, next, nothingAfter(literal, next), null);
                }
            }
        }
    }

    private static String nothingAfter(final Token literal, final Token next) {
        final String both = literal.getText() + next.getText();
        if (literal.getType() == StroomQLLexer.LONG
            && literal.getText().equals("0")
            && Character.isDigit(next.getText().charAt(0))) {
            return "A number can't start with 0 and another digit, as " + both + " does";
        } else if (literal.getType() == StroomQLLexer.PERIOD && next.getType() == StroomQLLexer.DURATION) {
            return "A period and a duration can't be in one literal, as in " + both + ". Write "
                   + literal.getText() + " + " + next.getText() + ", or the duration in hours";
        } else if (literal.getType() == StroomQLLexer.DOUBLE && CALENDAR_UNITS.contains(next.getText())) {
            return "A calendar unit can't have a fraction, as in " + both + ". Use an exact unit, as in 36h";
        } else if (next.getType() == StroomQLLexer.DOT) {
            return "'" + both + "' is refused. Write " + literal.getText() + " or " + literal.getText() + ".0";
        }
        return "'" + both + "' is refused, as a value can't have a letter or digit straight after it. Put a space "
               + "or an operator between them";
    }

    private String describe(final Parser parser, final Token token) {
        final String tokenText = token.getText();
        if (token.getType() == Token.EOF) {
            return parser.getExpectedTokens().contains(StroomQLLexer.RIGHT_PAREN)
                    ? "A ')' is missing at the end"
                    : "It ends before it is finished";
        } else if (token.getType() == StroomQLLexer.UNKNOWN) {
            return switch (tokenText) {
                case "'", "\"" -> "Text has no quote to end it";
                case "!" -> "'!' is only used in != and !~, and before a text operator, as in !contains";
                default -> "'" + tokenText + "' is not part of StroomQL. A name with a space or a symbol is "
                           + "written ${…}, as in ${annotation:Status}";
            };
        } else if (token.getType() != StroomQLLexer.NAME && WORD.matcher(tokenText).matches()) {
            return "'" + tokenText + "' is a keyword, so a name that is one is written ${" + tokenText + "}";
        } else if (parser.getExpectedTokens().contains(StroomQLLexer.RIGHT_PAREN)) {
            return "'" + tokenText + "' is not expected here. A ')' or ',' may be missing before it";
        }
        return "'" + tokenText + "' is not expected here";
    }


    // --------------------------------------------------------------------------------


    private final class ErrorListener extends BaseErrorListener {

        @Override
        public void syntaxError(final Recognizer<?, ?> recognizer,
                                final Object offendingSymbol,
                                final int line,
                                final int charPositionInLine,
                                final String msg,
                                final RecognitionException e) {
            final Token token = (Token) offendingSymbol;
            throw refuse(token, describe((Parser) recognizer, token));
        }
    }
}
