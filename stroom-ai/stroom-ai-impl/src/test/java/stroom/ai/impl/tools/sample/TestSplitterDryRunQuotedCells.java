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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// The regex for a record of named columns without a header line, quoted cells allowed
/// ([SplitterDryRun#namedColumnsPattern]), rewritten on 2026-12-08 (the regex audit): a quoted cell read as a
/// repeat of "a character or a doubled quote" took a level of Java's stack a character, and overflowed it at a
/// cell of 2 KB (Data Splitter, which runs it in processing, failing the stream). Old and new run side by side over
/// a long cell, random strings and every sample line held, and must read every line alike.
class TestSplitterDryRunQuotedCells {

    private static final long BUDGET = 20_000_000L;
    private static final List<String> DELIMITERS = List.of(",", "|", ";", "\t");
    private static final List<String> QUOTES = List.of("\"", "'");
    private static final int MOST_COLUMNS = 40;

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aLongQuotedCellIsRead() {
        final SplitterSpec spec = columns(",", "\"", 3);
        final String cell = "x".repeat(20_000) + "\"\"y\"\"" + ",z".repeat(1_000);
        final Matcher m = Pattern.compile(SplitterDryRun.namedColumnsPattern(spec)).matcher("\"" + cell + "\",b,c");

        // Before: StackOverflowError at a cell of 2 KB.
        assertThat(m.find()).isTrue();
        assertThat(m.group(1)).isEqualTo(cell);
        assertThat(m.group(2)).isEqualTo("b");
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stroomReadsALongQuotedCell() {
        // A cell past 2 KB, where the old regex overflowed the stack; within the parser's buffer.
        final SplitterSpec spec = columns(",", "\"", 3);
        final String text = "\"" + "x".repeat(8_000) + "\",b,c\n\"a, \"\"b\"\"\",,\"\"\n";

        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SplitterXml.converter(spec), text);

        assertThat(stroom.errors()).isEmpty();
        assertThat(stroom.records()).isEqualTo(SplitterDryRun.dryRun(spec, text).records());
        assertThat(stroom.records().getFirst().get("c1")).hasSize(8_000);
        assertThat(stroom.records().getLast()).containsEntry("c1", "a, \"\"b\"\"").containsEntry("c3", "");
    }

    @Test
    void randomStringsAreReadAsBefore() {
        final Map<String, String> differences = new LinkedHashMap<>();
        for (final String delimiter : DELIMITERS) {
            for (final String quote : QUOTES) {
                final List<String> texts = RegexSamples.random("a" + delimiter + quote + quote + " ", 10, 20_000,
                        delimiter.hashCode() + quote.hashCode());
                for (int n = 1; n <= 4; n++) {
                    compare(columns(delimiter, quote, n), texts, differences);
                }
            }
        }

        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
    }

    @Test
    void everySampleLineIsReadAsBefore() {
        final List<String> lines = RegexSamples.lines();
        final Map<String, String> differences = new LinkedHashMap<>();
        int oldFailed = 0;
        for (final String delimiter : DELIMITERS) {
            for (final String quote : QUOTES) {
                final Map<Integer, List<String>> byCount = new LinkedHashMap<>();
                for (final String line : lines) {
                    final int cells = line.split(Pattern.quote(delimiter), -1).length;
                    for (int n = Math.max(1, cells - 1); n <= Math.min(MOST_COLUMNS, cells + 1); n++) {
                        byCount.computeIfAbsent(n, k -> new ArrayList<>()).add(line);
                    }
                }
                for (final Map.Entry<Integer, List<String>> entry : byCount.entrySet()) {
                    oldFailed += compare(columns(delimiter, quote, entry.getKey()), entry.getValue(), differences);
                }
            }
        }

        System.out.println("Quoted cells: " + lines.size() + " distinct lines; old failed on " + oldFailed
                           + " readings; differences " + differences.size());
        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
    }

    // Each line read by old and new: the count the old failed on (its stack overflowed), which the new must not.
    private static int compare(final SplitterSpec spec, final List<String> lines, final Map<String, String> out) {
        final Pattern before = Pattern.compile(oldPattern(spec));
        final Pattern now = Pattern.compile(SplitterDryRun.namedColumnsPattern(spec));
        int failed = 0;
        for (final String line : lines) {
            final String b = groups(now, line);
            final String a = groups(before, line);
            if (b.startsWith("failed")) {
                out.put(line, "new failed, delimiter '" + spec.delimiter() + "' quote " + spec.quote());
            } else if (a.startsWith("failed")) {
                failed++;
            } else if (!a.equals(b)) {
                out.put(line, spec.delimiter() + " " + spec.quote() + " " + spec.columns().size() + " before " + a
                              + " now " + b);
            }
        }
        return failed;
    }

    private static String groups(final Pattern pattern, final String line) {
        try {
            final Matcher m = pattern.matcher(new BudgetText(line, BUDGET));
            if (!m.find()) {
                return "-";
            }
            final StringBuilder out = new StringBuilder();
            for (int g = 1; g <= m.groupCount(); g++) {
                out.append('[').append(m.group(g)).append(']');
            }
            return out.toString();
        } catch (final BudgetText.OverBudget | StackOverflowError e) {
            return "failed";
        }
    }

    // The regex as SplitterDryRun wrote it before 2026-12-08, copied.
    private static String oldPattern(final SplitterSpec spec) {
        final String d = ToolText.escape(spec.delimiter());
        final String q = ToolText.escape(spec.quote());
        final String cell = q + "?((?<=" + q + ")(?:[^" + q + "]|" + q + q + ")*(?=" + q + ")|(?<!" + q + ")[^" + d
                            + q + "]*)" + q + "?";
        return "^" + String.join(d, IntStream.range(0, spec.columns().size()).mapToObj(n -> cell).toList()) + "$";
    }

    private static SplitterSpec columns(final String delimiter, final String quote, final int count) {
        return SplitterSpec.builder("delimited").delimiter(delimiter).quote(quote)
                .header(IntStream.rangeClosed(1, count).mapToObj(n -> "c" + n).toList()).build();
    }
}
