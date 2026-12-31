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

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Token;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// Checks that the colouring of StroomQL in the editor, `mode-stroom_query.js`, reads words and literals as the
/// lexer of StroomQL does.
class TestStroomQueryMode {

    private static final Path MODE = Path.of("../../stroom-core-client-widget/src/main/java/edu/ycp/cs/dh/acegwt/"
                                             + "public/ace/mode-stroom_query.js");
    private static final Pattern STRING = Pattern.compile("\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Set<Integer> LITERAL_TYPES = Set.of(StroomQLLexer.BARE_DATETIME, StroomQLLexer.BARE_DATE,
            StroomQLLexer.DURATION, StroomQLLexer.PERIOD, StroomQLLexer.BAD_DURATION, StroomQLLexer.BAD_PERIOD,
            StroomQLLexer.DOUBLE, StroomQLLexer.LONG);
    // What the lexer reads as one word and its reader refuses, which is coloured as wrong.
    private static final Set<String> REFUSED = Set.of("BARE_DATETIME", "BARE_DATE", "BAD_DURATION", "BAD_PERIOD");

    private static String mode;
    private static List<Literal> literals;

    /// Reads the mode.
    ///
    /// @throws IOException If it can't be read.
    @BeforeAll
    static void readMode() throws IOException {
        mode = Files.readString(MODE);
        literals = readLiterals();
    }

    /// Each word of the lexer is coloured as a keyword, an operator or a value, and nothing else is.
    @Test
    void wordsAreTheLexersWords() {
        final Set<String> modeWords = new HashSet<>();
        modeWords.addAll(words("KEYWORDS"));
        modeWords.addAll(words("OPERATOR_WORDS"));
        modeWords.addAll(words("CONSTANTS"));

        final Set<String> lexerWords = new HashSet<>();
        for (int type = 1; type <= StroomQLLexer.VOCABULARY.getMaxTokenType(); type++) {
            final String word = StroomQLLexer.VOCABULARY.getSymbolicName(type)
                    .toLowerCase()
                    .replaceFirst("^bang_", "!")
                    .replaceFirst("_tilde$", "~");
            final List<? extends Token> tokens = lex(word);
            // A token is a word if its name, written as a word, is that token.
            if (type != StroomQLLexer.NAME && tokens.size() == 1 && tokens.getFirst().getType() == type) {
                lexerWords.add(word);
            }
        }

        assertThat(modeWords).containsExactlyInAnyOrderElementsOf(lexerWords);
        assertThat(words("CONSTANTS")).containsExactlyInAnyOrder("true", "false", "null");
    }

    /// The words that mean something in one place are names to the lexer.
    @Test
    void wordsOfOnePlaceAreNamesToTheLexer() {
        for (final String word : words("CONTEXT_WORDS")) {
            assertThat(lex(word))
                    .as(word)
                    .singleElement()
                    .extracting(Token::getType)
                    .isEqualTo(StroomQLLexer.NAME);
        }
    }

    /// The literals are tried in the order that gives the lexer's longest match.
    // The word of the timezone clause is coloured as a keyword only before its zone, as text or param(, so a field
    // of the name is coloured as a name.
    @Test
    void timezoneIsAKeywordOnlyBeforeItsZone() {
        assertThat(words("CONTEXT_WORDS")).contains("timezone");
        assertThat(mode).contains(
                "anyCase(\"timezone\") + \"(?=\\\\s*[\\\"']|\\\\s+\" + anyCase(\"param\") + \"\\\\s*\\\\()\"");
        final Pattern zoneAfter = Pattern.compile("(?i)timezone(?=\\s*[\"']|\\s+param\\s*\\()");
        for (final String text : new String[]{"timezone 'Europe/London'", "timezone \"UTC\"", "TIMEZONE param('tz')",
                "timezone\n  'UTC'", "timezone param ('tz')"}) {
            assertThat(zoneAfter.matcher(text).lookingAt()).as(text).isTrue();
        }
        for (final String text : new String[]{"timezone = 'UTC'", "timezone, Name", "timezone", "timezone params"}) {
            assertThat(zoneAfter.matcher(text).lookingAt()).as(text).isFalse();
        }
    }

    @Test
    void literalsAreTriedInTheLexersOrder() {
        assertThat(literals).extracting(Literal::name)
                .containsExactly("BARE_DATETIME", "BARE_DATE", "DURATION", "PERIOD", "BAD_DURATION", "BAD_PERIOD",
                        "DOUBLE", "LONG");
    }

    /// The literals that the mode colours as wrong are those that the reader refuses.
    @Test
    void refusedLiteralsAreColouredAsWrong() {
        assertThat(words("REFUSED_LITERALS")).containsExactlyInAnyOrderElementsOf(REFUSED);
    }

    /// Each literal is coloured as far as the lexer reads it, as the type that it reads it as, and one that is refused
    /// isn't coloured as a literal, other than a bare date or datetime, which is coloured as wrong.
    ///
    /// @param text The text of a literal, or of one that is refused.
    @ParameterizedTest
    @ValueSource(strings = {
            "2024-01-01T10:00:00.123Z", "2024-01-01T10:00", "2024-01-01T10:00+01:00", "2024-01-01T10:00:00-0530",
            "2024-01-01", "2024-7-1", "2024-10", "2024-01-01x", "2024-01-01T10", "2024-01-01T10:00Zx",
            "1h", "1.5h", "1h30m", "90s", "250ms", "10us", "5ns", "1_000ms", "1h1d", "1hx",
            "1d", "2w", "2mon", "1y2M", "1M", "3mo", "1D", "1H", "2024-01-01t10:00", "007s", "1h30M", "1.5d",
            "P1D", "P2W", "P3M", "P1Y", "P1Y2M3D", "P1_000D", "P1D1M", "P01D", "p1d", "P1m", "PT1H", "pt1h30m",
            "P1DT2H", "P1DT", "P1.5D", "PT1.5S", "P", "P1", "PT", "P1Dx", "P1D-3D", "P1D.",
            "1.5", ".5", "1e5", "1.5E-3", "1_000.000_1", "1.", "1.x", "1.5.",
            "0", "10", "1_000", "0xFF", "0xff_ff", "0XFF", "07", "5L", "1_", "0x", "-1", "10-5", "2024-01-01-1d"})
    void literalIsColouredAsTheLexerReadsIt(final String text) {
        final List<? extends Token> tokens = lex(text);
        final Token first = tokens.getFirst();
        // As the reader of StroomQL refuses a literal with a letter, digit, '_' or '.' straight after it.
        final boolean literal = LITERAL_TYPES.contains(first.getType())
                                && (tokens.size() == 1
                                    || !isRefusedAfterALiteral(text.charAt(first.getStopIndex() + 1)));

        final Literal match = literals.stream()
                .filter(one -> one.pattern().matcher(text).lookingAt())
                .findFirst()
                .orElse(null);

        if (literal) {
            assertThat(match).as(text).isNotNull();
            final Matcher matcher = match.pattern().matcher(text);
            assertThat(matcher.lookingAt()).isTrue();
            assertThat(matcher.end()).as(text).isEqualTo(first.getStopIndex() + 1);
            assertThat(match.name())
                    .as(text)
                    .isEqualTo(StroomQLLexer.VOCABULARY.getSymbolicName(first.getType()));
        } else if (match != null) {
            // A bare date or datetime is coloured as wrong, whatever is straight after it.
            assertThat(match.name()).as(text).isIn("BARE_DATETIME", "BARE_DATE");
        }
    }

    private static boolean isRefusedAfterALiteral(final char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '.';
    }

    private static List<? extends Token> lex(final String text) {
        final StroomQLLexer lexer = new StroomQLLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        return lexer.getAllTokens();
    }

    // The words of a table of the mode, as `var KEYWORDS = ["from", ...];`.
    private static List<String> words(final String table) {
        final Matcher matcher = Pattern.compile("var " + table + " = \\[(.*?)];", Pattern.DOTALL).matcher(mode);
        assertThat(matcher.find()).as(table).isTrue();
        final List<String> words = new ArrayList<>();
        final Matcher string = STRING.matcher(matcher.group(1));
        while (string.find()) {
            words.add(string.group(1));
        }
        return words;
    }

    // The literals of the mode, each a name and its pattern, which is made of strings and of the variables before
    // it joined with `+`, as JavaScript would make them.
    private static List<Literal> readLiterals() {
        final Map<String, String> variables = new HashMap<>();
        final Matcher variable = Pattern.compile(
                        "var ([A-Z_]+) = ((?:\"(?:\\\\.|[^\"\\\\])*\"|[A-Z_]+|\\s*\\+\\s*)+);")
                .matcher(mode);
        while (variable.find()) {
            variables.put(variable.group(1), join(variable.group(2), variables));
        }
        final Matcher table = Pattern.compile("var LITERALS = \\[(.*?)\\n];", Pattern.DOTALL).matcher(mode);
        assertThat(table.find()).isTrue();
        final List<Literal> literals = new ArrayList<>();
        final Matcher entry = Pattern.compile("\\[\"([A-Z_]+)\", (.*?)]\\s*(?:,|$)", Pattern.DOTALL)
                .matcher(table.group(1).trim());
        while (entry.find()) {
            literals.add(new Literal(entry.group(1),
                    Pattern.compile(join(entry.group(2), variables))));
        }
        return literals;
    }

    // The value of JavaScript strings and variables joined with `+`.
    private static String join(final String expression, final Map<String, String> variables) {
        final StringBuilder sb = new StringBuilder();
        final Matcher part = Pattern.compile("\"((?:\\\\.|[^\"\\\\])*)\"|([A-Z_]+)").matcher(expression);
        while (part.find()) {
            if (part.group(1) != null) {
                sb.append(part.group(1).replace("\\\\", "\\"));
            } else {
                final String value = variables.get(part.group(2));
                assertThat(value).as(part.group(2)).isNotNull();
                sb.append(value);
            }
        }
        return sb.toString();
    }

    private record Literal(String name, Pattern pattern) {

    }
}
