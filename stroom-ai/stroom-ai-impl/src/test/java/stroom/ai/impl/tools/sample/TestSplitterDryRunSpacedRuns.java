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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.draft.SplitterXml;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// The key=value regexes for a delimiter with white space round it (`, `), rewritten on 2026-12-08 (the regex
/// audit): their runs of white space and delimiters taken whole (possessive), where a run written as a repeat of
/// "white space or the delimiter" was split in every possible way, exponential in its length (an aligned
/// `Name      = x`: 24 spaces took 1.2 s, the alternatives guard 5.9 s, in Data Splitter, which has no time limit).
class TestSplitterDryRunSpacedRuns {

    private static final String ALIGNED = "Name" + " ".repeat(64) + "= x";

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void wordsBeforeAnAlignedSeparatorAreReadQuickly() {
        final SplitterSpec spec = kv(", ", "=", "\"", true, false);
        final Pattern words = Pattern.compile("^" + SplitterDryRun.wordsPattern(spec));

        // A line's first key is one word, with any spaces before the separator (2026-12-08): `Name` is a key, not
        // words; `a` words before the key `b`.
        assertThat(words.matcher(ALIGNED).find()).isFalse();
        final Matcher before = words.matcher("a b" + " ".repeat(64) + "=");
        assertThat(before.find()).isTrue();
        assertThat(before.group(1)).isEqualTo("a");
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void anAlternativesPartsGuardIsQuickOnAnAlignedSeparator() {
        final SplitterSpec spec = kv(", ", "=", null, true, false);
        // As SplitterXml writes an alternatives part's guard.
        final Pattern guard = Pattern.compile("^((?=" + spec.guard() + ")(?s:.*))$");

        // Read since 2026-12-08: a first key, or a key after words, may have spaces before the separator.
        assertThat(guard.matcher(ALIGNED).find()).isTrue();
        assertThat(guard.matcher("Logon Type" + " ".repeat(64) + "= 3, user=a").find()).isTrue();
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aSeveralCharacterDelimitersRunsAreQuick() {
        final SplitterSpec spec = kv(" :: ", "=", null, true, false);
        final String line = "a :: b" + " :: ".repeat(40) + " ".repeat(40) + "=";

        assertThat(Pattern.compile("^" + SplitterDryRun.wordsPattern(spec)).matcher(line).find()).isFalse();
        assertThat(Pattern.compile("^((?=" + spec.guard() + ")(?s:.*))$").matcher(line).find()).isFalse();
        assertThat(Pattern.compile("^" + SplitterDryRun.kvPatterns(spec).getFirst())
                .matcher(" ".repeat(40) + " :: ".repeat(40) + "=").find()).isFalse();
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stroomReadsAlignedPairsQuickly() {
        final SplitterSpec spec = kv(", ", "=", "\"", true, false);
        final String text = "User=alice, Logon Type" + " ".repeat(40) + "= 3, Result = ok,\n"
                            + "Name" + " ".repeat(40) + "= alice\n";

        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SplitterXml.converter(spec), text);

        // Before: over the parser's 20 s limit. The second line's first key, a word then spaces, is a key since
        // 2026-12-08.
        assertThat(stroom.errors()).isEmpty();
        assertThat(stroom.records().getFirst()).containsEntry("User", "alice").containsEntry("Result", "ok");
        assertThat(stroom.records().getLast()).containsEntry("Name", "alice");
    }

    static Stream<Arguments> edgeCasesAreReadAsTheyShouldBe() {
        return Stream.of(
                // The delimiter inside a quoted value, and a quoted value holding the quote escaped (kept escaped).
                Arguments.of("user=\"Smith, John\", action=login, msg=\"said \\\"hi, there\\\"\"",
                        fields("user", "Smith, John", "action", "login", "msg", "said \\\"hi, there\\\"")),
                // Empty values, quoted or not.
                Arguments.of("user=, action=\"\", result=ok", fields("user", "", "action", "", "result", "ok")),
                // A trailing delimiter, and a run of delimiters at the end.
                Arguments.of("user=alice, action=login,", fields("user", "alice", "action", "login")),
                Arguments.of("user=alice, action=login, , ;  ",
                        fields("user", "alice", "action", "login", SplitterSpec.WORDS, ";")),
                // Values holding the separator.
                Arguments.of("query=a=b=c, url=http://x/?a=1&b=2, next=1",
                        fields("query", "a=b=c", "url", "http://x/?a=1&b=2", "next", "1")),
                // Keys holding spaces after the delimiter, words before the pairs.
                Arguments.of("CISE_Passed 0001 3 2 Device IP Address=10.0.0.1, Logon Type   = 3, User Name=alice",
                        fields(SplitterSpec.WORDS, "CISE_Passed 0001 3 2 Device IP", "Address", "10.0.0.1",
                                "Logon Type", "3", "User Name", "alice")),
                // Runs of white space and delimiters, a delimiter with no white space round it.
                Arguments.of("a=1 ,  , b=2,c=3 ;d=4 |  e=5", fields("a", "1", "b", "2", "c", "3 ;d=4 |  e=5")),
                Arguments.of("  ,  , leading words , then=pairs ,",
                        fields(SplitterSpec.WORDS, "leading words", "then", "pairs")),
                // Single-quoted values, of pairs and not.
                Arguments.of("msg='op=login res=success', user='bob smith', x=1",
                        fields("op", "login res=success", "user", "bob smith", "x", "1")),
                // Nothing that is a pair.
                Arguments.of("just some words, and more words",
                        fields(SplitterSpec.WORDS, "just some words, and more words")));
    }

    // Keys and values trimmed, as Stroom writes them (decided by the user 2026-12-08, TestSplitterDryRunKeyValueTrim).
    @ParameterizedTest
    @MethodSource
    void edgeCasesAreReadAsTheyShouldBe(final String line, final Map<String, String> expected) {
        final SplitterSpec spec = kv(", ", "=", "\"", true, true);

        assertThat(SplitterDryRun.dryRun(spec, line + "\n").records()).containsExactly(expected);
    }

    @Test
    void aSeveralCharacterDelimiterIsReadAsItShouldBe() {
        final SplitterSpec spec = kv(" :: ", "=", null, true, false);

        assertThat(SplitterDryRun.dryRun(spec, "start words :: a=1 ::  b=x y :: :: c=3 ::\n").records())
                .containsExactly(fields(SplitterSpec.WORDS, "start words", "a", "1", "b", "x y", "c", "3"));
    }

    @Test
    void aDelimiterHoldingAWordCharacterKeepsTheOldForm() {
        // Kept as it was (decided by the user 2026-12-08), as a run may have to give a key's first letter back.
        final SplitterSpec spec = kv(" and ", "=", null, true, false);

        assertThat(SplitterDryRun.wordsPattern(spec)).contains("(?:(?:\\s*and\\s*)|\\s+)+");
        assertThat(SplitterDryRun.dryRun(spec, "a=1 and b=2 and some words and c=3\n").records())
                .containsExactly(fields("a", "1", "b", "2", "some words and c", "3"));
    }

    @Test
    void theConverterAndTheDryRunAgree() {
        final SplitterSpec spec = kv(", ", "=", "\"", true, true);
        final String text = "user=\"Smith, John\", action=login, msg='op=login res=success',\n"
                            + "CISE_Passed 0001 Device IP Address=10.0.0.1, Logon Type   = 3, User Name=alice\n"
                            + "Login failed for, user=bob, , \n";

        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SplitterXml.converter(spec), text);

        assertThat(stroom.errors()).isEmpty();
        assertThat(stroom.records()).isEqualTo(SplitterDryRun.dryRun(spec, text).records());
    }

    private static Map<String, String> fields(final String... namesAndValues) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            out.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        return out;
    }

    private static SplitterSpec kv(final String delimiter,
                                   final String separator,
                                   final String quote,
                                   final boolean words,
                                   final boolean singleQuotes) {
        return SplitterSpec.builder("key_value").delimiter(delimiter).pairSeparator(separator).quote(quote)
                .words(words).singleQuotes(singleQuotes).build();
    }
}
