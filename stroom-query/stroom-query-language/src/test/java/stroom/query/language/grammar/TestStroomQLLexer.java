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

package stroom.query.language.grammar;

import stroom.query.language.cases.CaseTable;
import stroom.query.language.cases.CaseTable.Case;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TestStroomQLLexer {

    @TestFactory
    Stream<DynamicTest> tokens() {
        return CaseTable.read("stroomql-lexer.md")
                .stream()
                .map(c -> DynamicTest.dynamicTest(c.name(), () -> test(c)));
    }

    // A space between tokens is kept, for the parser's messages, and not passed to it.
    @Test
    void spacesAreHidden() {
        final List<Token> tokens = lex(" 1 +\t2\n");
        assertThat(tokens)
                .extracting(Token::getType)
                .containsExactly(StroomQLLexer.WHITESPACE, StroomQLLexer.LONG, StroomQLLexer.WHITESPACE,
                        StroomQLLexer.PLUS, StroomQLLexer.WHITESPACE, StroomQLLexer.LONG, StroomQLLexer.WHITESPACE);
        assertThat(tokens)
                .filteredOn(token -> token.getType() == StroomQLLexer.WHITESPACE)
                .extracting(Token::getChannel)
                .containsOnly(Token.HIDDEN_CHANNEL);
    }

    // The parser needs where each token is to say where a mistake is.
    @Test
    void tokensKnowWhereTheyAre() {
        final List<Token> tokens = lex("a\n  2024-07-01");
        final Token date = tokens.getLast();
        assertThat(date.getText()).isEqualTo("2024-07-01");
        assertThat(date.getLine()).isEqualTo(2);
        assertThat(date.getCharPositionInLine()).isEqualTo(2);
    }

    // Text that isn't ended on its line doesn't take what is on the next.
    @Test
    void textEndsWithItsLine() {
        assertThat(lex("'C:\\\n| eval x = 'y'"))
                .filteredOn(token -> token.getChannel() == Token.DEFAULT_CHANNEL)
                .extracting(Token::getType)
                .containsExactly(StroomQLLexer.UNKNOWN, StroomQLLexer.NAME, StroomQLLexer.UNKNOWN,
                        StroomQLLexer.UNKNOWN, StroomQLLexer.UNKNOWN, StroomQLLexer.EVAL, StroomQLLexer.NAME,
                        StroomQLLexer.EQUALS, StroomQLLexer.TEXT);
    }

    private static void test(final Case c) {
        c.requireNoZone();
        Assumptions.assumeThat(c.isDue()).as(c.due()).isTrue();
        final String tokens = lex(c.get("Typed"))
                .stream()
                .filter(token -> token.getChannel() == Token.DEFAULT_CHANNEL)
                .map(token -> StroomQLLexer.VOCABULARY.getSymbolicName(token.getType()))
                .collect(Collectors.joining(" "));
        assertThat(tokens).as(c.where()).isEqualTo(c.get("Tokens"));
    }

    private static List<Token> lex(final String text) {
        final StroomQLLexer lexer = new StroomQLLexer(CharStreams.fromString(text));
        final List<String> errors = new ArrayList<>();
        lexer.removeErrorListeners();
        lexer.addErrorListener(new BaseErrorListener() {
            @Override
            public void syntaxError(final Recognizer<?, ?> recognizer,
                                    final Object offendingSymbol,
                                    final int line,
                                    final int charPositionInLine,
                                    final String msg,
                                    final RecognitionException e) {
                errors.add(msg);
            }
        });
        final List<Token> tokens = new ArrayList<>(lexer.getAllTokens());
        // The lexer never fails, as anything it doesn't know is a token of its own.
        assertThat(errors).as(text).isEmpty();
        return tokens;
    }
}
