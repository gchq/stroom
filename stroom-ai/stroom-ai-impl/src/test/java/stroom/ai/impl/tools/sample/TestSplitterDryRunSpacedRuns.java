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

import stroom.ai.impl.tools.BudgetText;
import stroom.ai.impl.tools.RegexSamples;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.draft.SplitterXml;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// The key=value regexes for a delimiter with white space round it (`, `), rewritten on 2026-12-08 (the regex
/// audit): their runs of white space and delimiters taken whole (possessive), where a run written as a repeat of
/// "white space or the delimiter" was split in every possible way, exponential in its length. Old and new are run
/// side by side, the old as the converter wrote it before (kept here), over hostile text, edge cases, random strings
/// and every sample held, and must read every text alike; and Stroom's own Data Splitter, which has no time limit,
/// is run over the samples with the converter written each way.
class TestSplitterDryRunSpacedRuns {

    // How many characters an old regex may read on one text before it is taken as too slow on it.
    private static final long BUDGET = 4_000_000L;
    private static final String ALIGNED = "Name" + " ".repeat(64) + "= x";

    static Stream<SplitterSpec> specs() {
        final List<SplitterSpec> out = new ArrayList<>();
        for (final String delimiter : List.of(", ", "; ", " | ", " , ", " - ", " :: ", ",  ", " and ")) {
            for (final String separator : List.of("=", ":")) {
                out.add(kv(delimiter, separator, null, true, false));
                out.add(kv(delimiter, separator, "\"", true, true));
                out.add(kv(delimiter, separator, "\"", false, false));
            }
        }
        return out.stream();
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void wordsBeforeAnAlignedSeparatorAreReadQuickly() {
        final SplitterSpec spec = kv(", ", "=", "\"", true, false);

        // As Data Splitter runs it (no time limit): 24 spaces took 1.2 s before, each 4 more some 16 times longer.
        // Read as the old regex reads the same line with a few spaces: a line's first key is one word, so `Name`
        // before the spaces is neither a key nor words before one.
        assertSameAsBefore("^" + SplitterDryRun.wordsPattern(spec), "^" + Old.wordsPattern(spec), ALIGNED,
                "Name    = x");
        assertSameAsBefore("^" + SplitterDryRun.wordsPattern(spec), "^" + Old.wordsPattern(spec),
                "a b" + " ".repeat(64) + "=", "a b    =");
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void anAlternativesPartsGuardIsQuickOnAnAlignedSeparator() {
        final SplitterSpec spec = kv(", ", "=", null, true, false);
        // As SplitterXml writes an alternatives part's guard: 24 spaces took 5.9 s before.
        final String now = "^((?=" + spec.guard() + ")(?s:.*))$";
        final String before = "^((?=" + Old.guard(spec) + ")(?s:.*))$";

        assertSameAsBefore(now, before, ALIGNED, "Name    = x");
        assertSameAsBefore(now, before, "Logon Type" + " ".repeat(64) + "= 3, user=a", "Logon Type    = 3, user=a");
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aSeveralCharacterDelimitersRunsAreQuick() {
        final SplitterSpec spec = kv(" :: ", "=", null, true, false);

        assertSameAsBefore("^" + SplitterDryRun.wordsPattern(spec), "^" + Old.wordsPattern(spec),
                "a :: b" + " :: ".repeat(40) + " ".repeat(40) + "=", "a :: b :: ::     =");
        assertSameAsBefore("^((?=" + spec.guard() + ")(?s:.*))$", "^((?=" + Old.guard(spec) + ")(?s:.*))$",
                "a :: b" + " :: ".repeat(40) + " ".repeat(40) + "=", "a :: b :: ::     =");
        assertSameAsBefore("^" + SplitterDryRun.kvPatterns(spec).getFirst(), "^" + Old.kvPattern(spec),
                " ".repeat(40) + " :: ".repeat(40) + "=", "   ::  :: =");
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stroomReadsAlignedPairsQuickly() {
        final SplitterSpec spec = kv(", ", "=", "\"", true, false);
        final String text = "User=alice, Logon Type" + " ".repeat(40) + "= 3, Result = ok,\n"
                            + "Name" + " ".repeat(40) + "= alice\n";

        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SplitterXml.converter(spec), text);

        // Before: over the parser's 20 s limit. The second line's first key, a word then spaces, is no key, as
        // before: its text unmatched.
        assertThat(stroom.errors()).singleElement().asString().contains("unmatched content: [Name");
        assertThat(stroom.records().getFirst()).containsEntry("User", "alice").containsEntry("Result", "ok");
    }

    static Stream<String> edgeCases() {
        return Stream.of(
                // The delimiter inside a quoted value, and a quoted value holding the quote escaped.
                "user=\"Smith, John\", action=login, msg=\"said \\\"hi, there\\\"\"",
                // Empty values, quoted or not.
                "user=, action=\"\", result=ok",
                // Trailing delimiters, with and without white space after them.
                "user=alice, action=login,",
                "user=alice, action=login, , ;  ",
                // Values holding the separator.
                "query=a=b=c, url=http://x/?a=1&b=2, next=1",
                // Keys holding spaces after the delimiter, words between pairs.
                "CISE_Passed 0001 3 2 Device IP Address=10.0.0.1, Logon Type   = 3, User Name=alice",
                // Runs of white space and delimiters, a delimiter with no white space round it.
                "a=1 ,  , b=2,c=3 ;d=4 |  e=5",
                "  ,  , leading words , then=pairs ,",
                // Single-quoted values, of pairs and not.
                "msg='op=login res=success', user='bob smith', x=1",
                // Nothing that is a pair.
                "just some words, and more words",
                "=, = ,=x, y=",
                "");
    }

    @ParameterizedTest
    @MethodSource("edgeCases")
    void edgeCasesAreReadAsBefore(final String line) {
        specs().forEach(spec -> {
            final Map<String, String> differences = new LinkedHashMap<>();
            compare(spec, line, differences);
            assertThat(differences).as(describe(spec)).isEmpty();
        });
    }

    @Test
    void edgeCasesAreReadAsTheyShouldBe() {
        final SplitterSpec spec = kv(", ", "=", "\"", true, true);

        assertThat(SplitterDryRun.dryRun(spec, "user=\"Smith, John\", action=, result=ok,\n").records().getFirst())
                .containsEntry("user", "Smith, John").containsEntry("action", "").containsEntry("result", "ok");
        assertThat(SplitterDryRun.dryRun(spec, "query=a=b=c, Logon Type   = 3\n").records().getFirst())
                .containsEntry("query", "a=b=c");
        assertThat(SplitterDryRun.dryRun(spec, "Login failed for, user=bob\n").records().getFirst())
                .containsEntry(SplitterSpec.WORDS, "Login failed for").containsEntry("user", "bob");
    }

    @Test
    void randomStringsAreReadAsBefore() {
        final Map<String, String> differences = new ConcurrentHashMap<>();
        final List<String> texts = new ArrayList<>(RegexSamples.random(" ,a=b.\t", 10, 20_000, 42));
        texts.addAll(RegexSamples.random(" ,;|-:a=b\"'\\", 10, 20_000, 43));
        specs().forEach(spec -> texts.parallelStream().forEach(text -> compareEverywhere(spec, text, differences)));

        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
    }

    @Test
    void everySampleIsReadAsBefore() {
        final Map<String, String> differences = new ConcurrentHashMap<>();
        final List<String> lines = RegexSamples.lines();
        final LongAdder slow = new LongAdder();
        final LongAdder bothSlow = new LongAdder();
        specs().forEach(spec -> lines.parallelStream().forEach(line -> {
            if (!compare(spec, line, differences)) {
                slow.increment();
                if (reading(spec, line).startsWith("too slow")) {
                    bothSlow.increment();
                }
            }
        }));

        System.out.println("Spaced key=value runs: " + lines.size() + " distinct lines, " + specs().count()
                           + " specs; old too slow (or its stack overflowed) on " + slow.sum()
                           + " line readings, the new too on " + bothSlow.sum() + "; differences "
                           + differences.size());
        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
    }

    @Test
    void stroomReadsEverySampleAsBefore() {
        // Stroom's own parser over each text (its first lines), with the converter as written before and now, for
        // the texts holding pairs.
        final List<SplitterSpec> specs = List.of(kv(", ", "=", "\"", true, true), kv("; ", ":", "\"", true, false),
                kv(" | ", "=", null, true, false), alternatives(kv(", ", "=", null, true, false)));
        final Map<String, String> differences = new LinkedHashMap<>();
        int runs = 0;
        for (final RegexSamples.Sample sample : RegexSamples.samples()) {
            final String text = sample.text().lines().limit(200).collect(Collectors.joining("\n", "", "\n"));
            if (!text.contains("=") && !text.contains(":")) {
                continue;
            }
            for (final SplitterSpec spec : specs) {
                final String core = ToolText.strip(SplitterSpec.ALTERNATIVES.equals(spec.kind())
                        ? spec.parts().getFirst().delimiter()
                        : spec.delimiter());
                if (!text.contains(core) || !quickForOld(spec, text)) {
                    continue;
                }
                final String now = SplitterXml.converter(spec);
                final String before = oldConverter(spec, now);
                final StroomSplitterRun.Result a = StroomSplitterRun.run(before, text);
                final StroomSplitterRun.Result b = StroomSplitterRun.run(now, text);
                runs++;
                if (!a.records().equals(b.records()) || !a.errors().equals(b.errors())) {
                    differences.put(sample.source() + " " + describe(spec), a.records() + " / " + b.records());
                }
            }
        }

        System.out.println("Spaced key=value runs: Stroom's parser run " + runs + " times each way; differences "
                           + differences.size());
        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
    }

    // The new regex on a hostile text, matched as the old matches a short text of the same shape.
    private static void assertSameAsBefore(final String now,
                                           final String before,
                                           final String hostile,
                                           final String shortText) {
        final Matcher a = Pattern.compile(before).matcher(shortText);
        final Matcher b = Pattern.compile(now).matcher(hostile);
        final boolean found = a.find();
        assertThat(b.find()).as(hostile).isEqualTo(found);
        if (found && a.groupCount() > 0 && a.group(1) != null && !a.group(1).isBlank()) {
            assertThat(b.group(1).replaceAll("\\s+", " ")).isEqualTo(a.group(1).replaceAll("\\s+", " "));
        }
    }

    // --- the comparison ---

    // Reads a line as Data Splitter's converter does (SplitterXml.anchoredPairsXml, and the dry run): at each place
    // the first of its regexes that matches, until none does; and the guard. False if the old regexes were too
    // slow on it (the new never may be).
    private static boolean compare(final SplitterSpec spec, final String line, final Map<String, String> differences) {
        final String before;
        try {
            before = walk(patterns(spec, true), line) + " guard=" + guard(spec, true, line);
        } catch (final BudgetText.OverBudget | StackOverflowError e) {
            // Too slow, or too deep for the stack: not compared. (The new may be too, on a long line: the key's
            // own class, kept as it was, scans the words ahead of each word; the guard's repeat of pairs and words
            // is as deep.)
            return false;
        }
        final String now = reading(spec, line);
        if (!before.equals(now)) {
            differences.put(line, describe(spec) + " before " + before + " now " + now);
        }
        return true;
    }

    private static String reading(final SplitterSpec spec, final String line) {
        try {
            return walk(patterns(spec, false), line) + " guard=" + guard(spec, false, line);
        } catch (final BudgetText.OverBudget e) {
            return "too slow";
        } catch (final StackOverflowError e) {
            return "stack overflow";
        }
    }

    // Each regex at every place of a short text.
    private static void compareEverywhere(final SplitterSpec spec,
                                          final String text,
                                          final Map<String, String> differences) {
        final List<Pattern> before = patterns(spec, true);
        final List<Pattern> now = patterns(spec, false);
        for (int i = 0; i < before.size(); i++) {
            for (int at = 0; at <= text.length(); at++) {
                final String a = outcome(before.get(i), text, at);
                final String b = outcome(now.get(i), text, at);
                if (!a.equals(b)) {
                    differences.put(text, describe(spec) + " regex " + i + " at " + at + " before " + a + " now " + b);
                    return;
                }
            }
        }
        final String a = guard(spec, true, text);
        final String b = guard(spec, false, text);
        if (!a.equals(b)) {
            differences.put(text, describe(spec) + " guard before " + a + " now " + b);
        }
    }

    private static String walk(final List<Pattern> patterns, final String line) {
        final StringBuilder out = new StringBuilder();
        int at = 0;
        while (at < line.length()) {
            int found = -1;
            Matcher m = null;
            for (int i = 0; i < patterns.size() && found < 0; i++) {
                m = ToolText.matchFrom(patterns.get(i), new BudgetText(line, BUDGET), at);
                if (m != null && m.end() > at) {
                    found = i;
                }
            }
            if (found < 0) {
                break;
            }
            out.append(found).append(groups(m)).append(';');
            at = m.end();
        }
        return out.append(" rest=").append(line.substring(at)).toString();
    }

    private static String outcome(final Pattern pattern, final String text, final int at) {
        final Matcher m = ToolText.matchFrom(pattern, new BudgetText(text, BUDGET), at);
        return m == null
                ? "-"
                : groups(m);
    }

    private static String groups(final Matcher m) {
        final StringBuilder out = new StringBuilder().append(m.end());
        for (int g = 1; g <= m.groupCount(); g++) {
            out.append('[').append(m.group(g)).append(']');
        }
        return out.toString();
    }

    private static String guard(final SplitterSpec spec, final boolean old, final String text) {
        final String guard = old
                ? Old.guard(spec)
                : spec.guard();
        return String.valueOf(Pattern.compile("^((?=" + guard + ")(?s:.*))$")
                .matcher(new BudgetText(text, BUDGET)).find());
    }

    // The regexes in the order the converter tries them: single-quoted (pairs, then any), the pair, a trailing
    // delimiter, words.
    private static List<Pattern> patterns(final SplitterSpec spec, final boolean old) {
        final List<String> out = new ArrayList<>();
        if (spec.singleQuotes()) {
            out.addAll(old
                    ? Old.singleQuotedPatterns(spec)
                    : SplitterDryRun.singleQuotedPatterns(spec));
        }
        out.add(old
                ? Old.kvPattern(spec)
                : SplitterDryRun.kvPatterns(spec).getFirst());
        out.add(old
                ? Old.trailingDelimiter(spec)
                : SplitterDryRun.trailingDelimiter(spec));
        if (spec.words()) {
            out.add(old
                    ? Old.wordsPattern(spec)
                    : SplitterDryRun.wordsPattern(spec));
        }
        return out.stream().map(Pattern::compile).toList();
    }

    private static boolean quickForOld(final SplitterSpec spec, final String text) {
        final SplitterSpec part = SplitterSpec.ALTERNATIVES.equals(spec.kind())
                ? spec.parts().getFirst()
                : spec;
        final Map<String, String> ignored = new ConcurrentHashMap<>();
        return text.lines().parallel().allMatch(line -> compare(part, line, ignored));
    }

    // The converter as written before: each regex the rewrite changed in its old form.
    private static String oldConverter(final SplitterSpec spec, final String converter) {
        final SplitterSpec part = SplitterSpec.ALTERNATIVES.equals(spec.kind())
                ? spec.parts().getFirst()
                : spec;
        final Map<String, String> replaced = new LinkedHashMap<>();
        if (part != spec) {
            replaced.put("^((?=" + part.guard() + ")(?s:.*))$", "^((?=" + Old.guard(part) + ")(?s:.*))$");
        }
        if (part.singleQuotes()) {
            replaced.put("^" + SplitterDryRun.singleQuotedPatterns(part).getFirst(),
                    "^" + Old.singleQuotedPatterns(part).getFirst());
            replaced.put("^" + SplitterDryRun.singleQuotedPatterns(part).getLast(),
                    "^" + Old.singleQuotedPatterns(part).getLast());
        }
        replaced.put("^" + SplitterDryRun.kvPatterns(part).getFirst(), "^" + Old.kvPattern(part));
        replaced.put("^" + SplitterDryRun.trailingDelimiter(part), "^" + Old.trailingDelimiter(part));
        replaced.put("^" + SplitterDryRun.wordsPattern(part), "^" + Old.wordsPattern(part));
        String out = converter;
        for (final Map.Entry<String, String> entry : replaced.entrySet()) {
            final String from = "pattern=\"" + attr(entry.getKey()) + "\"";
            assertThat(out).as("the converter holds " + entry.getKey()).contains(from);
            out = out.replace(from, "pattern=\"" + attr(entry.getValue()) + "\"");
        }
        return out;
    }

    private static String attr(final String text) {
        return text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\n", "\\n").replace("\t", "\\t");
    }

    private static SplitterSpec kv(final String delimiter,
                                   final String separator,
                                   final String quote,
                                   final boolean words,
                                   final boolean singleQuotes) {
        return SplitterSpec.builder("key_value").delimiter(delimiter).pairSeparator(separator).quote(quote)
                .words(words).singleQuotes(singleQuotes).build();
    }

    private static SplitterSpec alternatives(final SplitterSpec part) {
        return SplitterSpec.builder(SplitterSpec.ALTERNATIVES).parts(List.of(
                SplitterSpec.builder("key_value").variant("pairs").delimiter(part.delimiter())
                        .pairSeparator(part.pairSeparator()).quote(part.quote()).words(part.words()).build(),
                SplitterSpec.builder("regex").variant("text").pattern("^(.*)$").names(List.of("message"))
                        .build())).build();
    }

    private static String describe(final SplitterSpec spec) {
        return "delimiter '" + spec.delimiter() + "' separator '" + spec.pairSeparator() + "' quote " + spec.quote()
               + " words " + spec.words() + " single quotes " + spec.singleQuotes();
    }

    // The key=value regexes for a spaced delimiter as SplitterDryRun wrote them before 2026-12-08, copied.
    private static final class Old {

        private static String delimiter(final SplitterSpec spec) {
            return "(?:\\s*" + ToolText.escape(ToolText.strip(spec.delimiter())) + "\\s*)";
        }

        private static String delimiterIn(final SplitterSpec spec) {
            return ToolText.escape(ToolText.strip(spec.delimiter()));
        }

        private static String lead(final SplitterSpec spec) {
            return "(?:" + delimiter(spec) + "|\\s)*";
        }

        private static String keyClass(final SplitterSpec spec) {
            final String after = ToolText.escape(ToolText.strip(spec.delimiter())) + "\\s{0,9}";
            return "(?:(?<=" + after + ")\\w[\\w .-]*|(?<!" + after + ")\\w[\\w.-]*)";
        }

        private static String trailingDelimiter(final SplitterSpec spec) {
            return delimiter(spec) + "+\\s*$";
        }

        private static String kvPattern(final SplitterSpec spec) {
            final String d = delimiterIn(spec);
            final String s = ToolText.escape(spec.pairSeparator());
            final String key = keyClass(spec);
            if (spec.quote() != null) {
                final String q = ToolText.escape(spec.quote());
                final String quoted = ToolText.escapedRun(spec.quote());
                return lead(spec) + "(" + key + ")" + s + q + "?((?<=" + q + ")" + quoted + "(?=" + q + ")|(?<!" + q
                       + ")[^" + d + q + "]*)" + q + "?";
            }
            return lead(spec) + "(" + key + ")" + s + "([^" + d + "]*)";
        }

        private static List<String> singleQuotedPatterns(final SplitterSpec spec) {
            final String s = ToolText.escape(spec.pairSeparator());
            final String key = lead(spec) + "(" + keyClass(spec) + ")" + s + "'";
            return List.of(key + "([^']*" + s + "[^']*)'", key + "([^']*)'");
        }

        private static String wordsPattern(final SplitterSpec spec) {
            final String d = delimiterIn(spec);
            final String s = ToolText.escape(spec.pairSeparator());
            final String q = spec.quote() == null
                    ? ""
                    : ToolText.escape(spec.quote());
            final String token = "[^" + s + d + q + "\\s]+";
            final String between = "(?:" + delimiter(spec) + "|\\s+)+";
            return lead(spec) + "(" + token + "(?:" + between + token + ")*?)(?=" + between + keyClass(spec) + s + "|"
                   + delimiter(spec) + "*\\s*$)";
        }

        private static String guard(final SplitterSpec spec) {
            return spec.words()
                    ? "(?=[^\\n]*=)(?:" + kvPattern(spec) + "|" + wordsPattern(spec) + ")+(?:"
                      + trailingDelimiter(spec) + "|\\s*$)"
                    : "(?:" + kvPattern(spec) + ")+(?:" + trailingDelimiter(spec) + "|\\s*$)";
        }
    }
}
