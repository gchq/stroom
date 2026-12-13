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
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Decided by the user on 2026-12-08: the key_value dry run reads what Stroom's Data Splitter reads running the
/// converter the tools write. Data Splitter trims every data element's name and value (`DS3Parser.normaliseBuffer`:
/// characters up to the space off both ends), so white space round the separator (`Logon Type   = 3`), or inside a
/// value's quotes, is not part of the key or the value it writes; the dry run read them untrimmed.
class TestSplitterDryRunKeyValueTrim {

    private static final DataSplitterSchema SCHEMA = DataSplitterSchemas.held();
    private static final SplitterSpec SPACED = SplitterSpec.builder("key_value").delimiter(", ").pairSeparator("=")
            .quote("\"").words(true).singleQuotes(true).build();

    static Stream<Arguments> theDryRunReadsKeysAndValuesAsStroomDoes() {
        return Stream.of(
                Arguments.of("a single-character delimiter", kv("|", "=", null),
                        "Logon Type = 3|User Name =alice| Result= ok\n"),
                Arguments.of("a single-character delimiter, quoted values", kv(";", "=", "\""),
                        "a = 1;b=\" two words \";c =\"x\"\n"),
                Arguments.of("a tab", kv("\t", "=", null),
                        "Logon Type   = 3\tUser = alice smith \tResult=ok\n"),
                Arguments.of("white space, quoted values", kv(" ", "=", "\""),
                        "a=\" padded \" b=\"\" c=\"x y\"\n"),
                Arguments.of("a colon separator, quoted values", kv(" ", ":", "\""),
                        "action:\" Accept \" ifdir:\"inbound\" rule:\"1\"\n"),
                Arguments.of("a spaced delimiter", kv(", ", "=", null),
                        "User=alice, Logon Type   = 3, Result = ok ,\n"),
                Arguments.of("a spaced delimiter, quoted values and words",
                        kv(", ", "=", "\"").toBuilder().words(true).build(),
                        "CISE_Passed 0001 3 2 Device IP Address=10.0.0.1, Logon Type   = 3, "
                        + "msg=\"  said hi, there  \", User Name =alice\n"),
                Arguments.of("a spaced delimiter, single-quoted values",
                        kv(", ", "=", "\"").toBuilder().words(true).singleQuotes(true).build(),
                        "msg=' op=login res=success ', user=' bob smith ', Logon Type   = 3\n"),
                // White space round the separator before a quote, and after a line's first key or words (decided by
                // the user 2026-12-08: read, where the converter left them unmatched).
                Arguments.of("a spaced delimiter, white space before quotes", SPACED,
                        "user=alice, msg = 'said hi', note =  \"a, b\", x=1\n"),
                Arguments.of("a spaced delimiter, white space round a first key's separator", SPACED,
                        "Device IP Address = 10.0.0.1, user=alice\n"),
                Arguments.of("a spaced delimiter, a line's first key spaced", SPACED, "Name    =  \"x\"\n"),
                Arguments.of("a single-character delimiter, white space before a quote", kv(";", "=", "\""),
                        "a = \"x; y\";b=  \"2\"\n"),
                Arguments.of("a tab, white space before a quote", kv("\t", "=", "\""),
                        "a = \"x\ty\"\tb=\t\tc =  \"\"\n"),
                Arguments.of("a spaced delimiter, a single-quoted value of pairs", SPACED,
                        "msg = ' y=1, Logon Type   = 2', b=1\n"),
                Arguments.of("a several-character delimiter, quoted",
                        kv(" :: ", "=", "\"").toBuilder().words(true).build(),
                        "start words  =  \"x :: y\" :: b = 2\n"),
                Arguments.of("a several-character delimiter", kv(" :: ", "=", null).toBuilder().words(true).build(),
                        "start words :: a = 1 ::  b =x y :: Logon Type   = 3 ::\n"),
                Arguments.of("values holding the delimiter", kv(" ", "=", null).toBuilder().spacedValues(true)
                        .build(), "zones=Zone 1, Zone 2 user= An end user  \n"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void theDryRunReadsKeysAndValuesAsStroomDoes(final String name, final SplitterSpec spec, final String sample) {
        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SCHEMA, SplitterXml.converter(spec),
                List.of(sample)).getFirst();

        assertThat(stroom.errors()).isEmpty();
        assertThat(SplitterDryRun.dryRun(spec, sample).records()).as("the dry run's records")
                .isEqualTo(stroom.records());
    }

    static Stream<Arguments> spacingsRoundTheSeparatorAreRead() {
        return Stream.of(
                Arguments.of("user=alice, msg = \"said hi\"", fields("user", "alice", "msg", "said hi")),
                Arguments.of("user=alice, msg = 'said hi'", fields("user", "alice", "msg", "said hi")),
                Arguments.of("msg = ' op=login res=success ', x=1",
                        fields("op", "login res=success", "x", "1")),
                // A line's first key holds spaces as later keys do (decided by the user 2026-12-13).
                Arguments.of("Device IP Address = 10.0.0.1, user=alice",
                        fields("Device IP Address", "10.0.0.1", "user", "alice")),
                Arguments.of("Name    = x", fields("Name", "x")),
                Arguments.of("a\t=\t\"x\"", fields("a", "x")),
                // White space where there is no quote: as before, the value trimmed.
                Arguments.of("a =   , b = 2", fields("a", "", "b", "2")),
                // A delimiter inside the quotes after the white space.
                Arguments.of("a =  \"x, y\", b=1", fields("a", "x, y", "b", "1")));
    }

    @ParameterizedTest
    @MethodSource
    void spacingsRoundTheSeparatorAreRead(final String line, final Map<String, String> expected) {
        assertThat(SplitterDryRun.dryRun(SPACED, line + "\n").records()).containsExactly(expected);
    }

    @Test
    void aSingleQuotedValueHoldingTheSeparatorIsReadAsPairsByBoth() {
        // As without the white space (`regex:'^(\\S+):(\\d+)$'`): a single-quoted value holding the separator is
        // read as pairs, so one that isn't pairs is content neither reads.
        final SplitterSpec spec = SplitterSpec.builder("key_value").delimiter(", ").pairSeparator(":").quote("\"")
                .words(true).singleQuotes(true).build();
        final String sample = "regex: '^([^:\\s]+):(\\d+)$'\n";

        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SCHEMA, SplitterXml.converter(spec),
                List.of(sample)).getFirst();
        final SplitterSpec unspaced = spec;
        final StroomSplitterRun.Result before = StroomSplitterRun.run(SCHEMA, SplitterXml.converter(unspaced),
                List.of(sample.replace(": '", ":'"))).getFirst();

        assertThat(stroom.records()).isEqualTo(SplitterDryRun.dryRun(spec, sample).records())
                .isEqualTo(before.records());
        assertThat(stroom.errors()).hasSameSizeAs(before.errors());
    }

    // Decided by the user 2026-12-08: a single-quoted value of pairs is read with the record's own regexes, words
    // and a trailing delimiter too, so Stroom reads what the dry run reads (before, the converter's group held the
    // pair regex alone: `x y=1` was content it couldn't match).
    static Stream<Arguments> aSingleQuotedValueOfPairsIsReadAsTheRecordIs() {
        final SplitterSpec semicolon = SplitterSpec.builder("key_value").delimiter("; ").pairSeparator("=")
                .quote("\"").words(true).singleQuotes(true).build();
        final SplitterSpec colons = SplitterSpec.builder("key_value").delimiter(" :: ").pairSeparator("=")
                .quote("\"").words(true).singleQuotes(true).build();
        return Stream.of(
                Arguments.of("words before a pair", SPACED, "msg='x y=1, z=2', b=1\n"),
                Arguments.of("words between pairs", SPACED, "msg='a=1, failed for, user=bob', b=1\n"),
                Arguments.of("a trailing delimiter", SPACED, "msg='a=1, b=2, ', c=3\n"),
                Arguments.of("spaced keys and white space inside", SPACED,
                        "msg=' Logon Type   = 3, Device IP Address = 10.0.0.1 ', b=1\n"),
                Arguments.of("quoted values inside", SPACED, "msg='a=\"x, y\", words here', b=1\n"),
                Arguments.of("a semicolon delimiter", semicolon, "msg='start up; a = 1; b=2; '; c=3\n"),
                Arguments.of("a several-character delimiter", colons, "msg='go :: a=1 :: b = 2 ::' :: c=3\n"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void aSingleQuotedValueOfPairsIsReadAsTheRecordIs(final String name,
                                                      final SplitterSpec spec,
                                                      final String sample) {
        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SCHEMA, SplitterXml.converter(spec),
                List.of(sample)).getFirst();

        assertThat(stroom.errors()).isEmpty();
        assertThat(SplitterDryRun.dryRun(spec, sample).records()).isEqualTo(stroom.records());
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stroomReadsHostileSingleQuotedValuesQuickly() {
        // Lines within Stroom's buffer; runs of words and pairs no longer than its regex engine's stack takes.
        final String spaces = " ".repeat(2_000);
        final String text = "msg='" + spaces + "a" + spaces + "=" + spaces + "1" + spaces + "', b=1\n"
                            + "msg='" + "word ".repeat(200) + "a=1', b=1\n"
                            + "msg='a=1, " + "x y=1, ".repeat(200) + "', b=1\n"
                            + "msg='a=1, b" + spaces + "\n"
                            + "msg='" + "x y=1, ".repeat(200) + spaces + "\n";

        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SCHEMA, SplitterXml.converter(SPACED),
                List.of(text)).getFirst();

        assertThat(stroom.errors()).noneMatch(error -> error.contains("took over") || error.contains("complex"));
        assertThat(stroom.records().subList(0, 3)).isEqualTo(SplitterDryRun.dryRun(SPACED, text).records()
                .subList(0, 3));
    }

    @Test
    void whiteSpaceStaysADelimiterWhereItIsOne() {
        // With white space between pairs, `a= b=2` is an empty a, and a quote after white space is no value's.
        final SplitterSpec spec = kv(" ", "=", "\"");

        assertThat(SplitterDryRun.dryRun(spec, "a= b=2\n").records()).containsExactly(fields("a", "", "b", "2"));
        final SplitterSpec tab = kv("\t", "=", "\"");
        assertThat(SplitterDryRun.dryRun(tab, "a=\tb=2\n").records()).containsExactly(fields("a", "", "b", "2"));
    }

    // Hostile text for the white space the regexes now take round the separator, each run of it taken whole (as
    // the dry run and Data Splitter, which has no time limit, run the same regexes).
    static Stream<Arguments> hostileSpacingsAreReadQuickly() {
        // Runs of spaces long; runs of words, pairs and list items no longer than a line of them Stroom's own
        // regex engine can take (one stack frame or more an item, as before: a few thousand overflow it).
        final String spaces = " ".repeat(20_000);
        return Stream.of(
                Arguments.of("an aligned first key", "Name" + spaces + "=" + spaces + "\"x\""),
                Arguments.of("an aligned first key, no separator", "Name" + spaces + "x"),
                Arguments.of("aligned words", "a" + " b".repeat(200) + spaces + "= x"),
                Arguments.of("words and spaces, no separator", ("word" + spaces.substring(0, 100)).repeat(200)),
                Arguments.of("near misses", "a = ".repeat(500)),
                Arguments.of("near-miss quotes", ("a = \"" + spaces).repeat(3)),
                Arguments.of("a long quoted value", "a = \"" + "x, ".repeat(20_000) + "\", b=1"),
                Arguments.of("an unclosed quote", "a = \"" + "x, ".repeat(200) + spaces),
                Arguments.of("a long single-quoted value", "a = '" + "x y=1, ".repeat(200) + "', b=1"),
                Arguments.of("an unclosed single quote", "a = '" + "x y=1, ".repeat(200) + spaces),
                Arguments.of("aligned spacing inside single quotes",
                        "a='" + spaces + "b" + spaces + "=" + spaces + "1" + spaces + "', c=1"),
                Arguments.of("words inside single quotes, unclosed", "a='" + "word ".repeat(200) + spaces));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void hostileSpacingsAreReadQuickly(final String name, final String line) {
        for (final SplitterSpec spec : List.of(SPACED, kv(";", "=", "\""), kv("\t", "=", "\""),
                kv(" :: ", "=", "\"").toBuilder().words(true).singleQuotes(true).build())) {
            SplitterDryRun.dryRun(spec, line + "\n");
            Pattern.compile("^((?=" + spec.guard() + ")(?s:.*))$").matcher(line).find();
        }
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stroomReadsHostileSpacingsQuickly() {
        // Lines within Stroom's buffer.
        final String spaces = " ".repeat(2_000);
        final String text = "Name" + spaces + "=" + spaces + "\"x\", b=1\n"
                            + "a" + " b".repeat(200) + spaces + "= x\n"
                            + "a = \"" + "x, ".repeat(2_000) + "\", b=1\n"
                            + "a = '" + "y=1, ".repeat(200) + "y=1', b=1\n";

        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SCHEMA, SplitterXml.converter(SPACED),
                List.of(text)).getFirst();

        assertThat(stroom.errors()).isEmpty();
        assertThat(stroom.records()).hasSize(4).isEqualTo(SplitterDryRun.dryRun(SPACED, text).records());
    }

    // Decided by the user 2026-12-08: a key of white space alone is no name once trimmed, so Stroom writes the data
    // element unnamed, kept by its place among the record's data elements (PositionalColumns), as the dry run now
    // keeps it.
    static Stream<Arguments> aWhiteSpaceKeyIsKeptByItsPlace() {
        final SplitterSpec bar = kv("|", "=", "\"").toBuilder().singleQuotes(true).build();
        return Stream.of(
                Arguments.of("a pair", kv("|", "=", null), "a=1| =2|b=3\n"),
                Arguments.of("after a key given again", kv("|", "=", null), "a=1|a=5|  =2|b=3\n"),
                Arguments.of("a tab-delimited pair", kv("\t", "=", null), "a=1\t =2\n"),
                Arguments.of("in a single-quoted value of pairs", bar, "a=1|m='x=1| =2'| =3\n"),
                Arguments.of("an alternatives part", SplitterSpec.builder(SplitterSpec.ALTERNATIVES).parts(List.of(
                        SplitterSpec.builder("key_value").variant("pairs").delimiter("|").pairSeparator("=")
                                .build(),
                        SplitterSpec.builder("regex").variant("text").pattern("^(.*)$").names(List.of("message"))
                                .build())).build(), "a=1| =2\n"),
                Arguments.of("a body after a header", SplitterSpec.builder("regex").pattern("^(\\S+) (.*)$")
                        .names(List.of("host", "message")).bodyField("message")
                        .body(kv("|", "=", null)).build(), "h1 a=1| =2\n"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void aWhiteSpaceKeyIsKeptByItsPlace(final String name, final SplitterSpec spec, final String sample) {
        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SCHEMA, SplitterXml.converter(spec),
                List.of(sample)).getFirst();

        assertThat(stroom.errors()).isEmpty();
        assertThat(stroom.records().getFirst().keySet()).anyMatch(key -> key.startsWith("#"));
        assertThat(SplitterDryRun.dryRun(spec, sample).records()).isEqualTo(stroom.records());
    }

    @Test
    void aSpacedKeyAndValueAreReadTrimmed() {
        final SplitterSpec spec = kv(", ", "=", "\"").toBuilder().words(true).build();

        assertThat(SplitterDryRun.dryRun(spec, "User=alice, Logon Type   = 3\n").records())
                .containsExactly(Map.of("User", "alice", "Logon Type", "3"));
    }

    private static Map<String, String> fields(final String... namesAndValues) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            out.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        return out;
    }

    private static SplitterSpec kv(final String delimiter, final String separator, final String quote) {
        return SplitterSpec.builder("key_value").delimiter(delimiter).pairSeparator(separator).quote(quote).build();
    }
}
