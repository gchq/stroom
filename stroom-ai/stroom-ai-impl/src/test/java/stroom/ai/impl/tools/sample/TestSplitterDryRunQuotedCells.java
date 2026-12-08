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

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// The regex for a record of named columns without a header line, quoted cells allowed
/// ([SplitterDryRun#namedColumnsPattern]), rewritten on 2026-12-08 (the regex audit): a quoted cell read as a
/// repeat of "a character or a doubled quote" took a level of Java's stack a character, and overflowed it at a
/// cell of 2 KB (Data Splitter, which runs it in processing, failing the stream).
class TestSplitterDryRunQuotedCells {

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

    static Stream<Arguments> cellsAreReadAsTheyShouldBe() {
        return Stream.of(
                Arguments.of(",", "\"", "a,b,c", List.of("a", "b", "c")),
                // A doubled quote inside a quoted cell kept doubled, as Data Splitter's containers leave it.
                Arguments.of(",", "\"", "\"a, \"\"b\"\"\",,\"\"", List.of("a, \"\"b\"\"", "", "")),
                Arguments.of(",", "\"", "\"x,y\",z,\"\"\"\"", List.of("x,y", "z", "\"\"")),
                Arguments.of("|", "'", "'a|b'|''''|c", List.of("a|b", "''", "c")),
                Arguments.of("\t", "\"", "\"a\tb\"\t\t\"c\"", List.of("a\tb", "", "c")));
    }

    @ParameterizedTest
    @MethodSource
    void cellsAreReadAsTheyShouldBe(final String delimiter,
                                    final String quote,
                                    final String line,
                                    final List<String> expected) {
        assertThat(cells(columns(delimiter, quote, expected.size()), line)).isEqualTo(expected);
    }

    @Test
    void aLineThatIsNotTheColumnsIsNotRead() {
        final SplitterSpec spec = columns(",", "\"", 3);

        // An unclosed quote, a quote inside an unquoted cell, too few and too many cells.
        assertThat(cells(spec, "\"unclosed,b,c")).isNull();
        assertThat(cells(spec, "a\"b,c,d")).isNull();
        assertThat(cells(spec, "a,b")).isNull();
        assertThat(cells(spec, "a,b,c,d")).isNull();
    }

    private static List<String> cells(final SplitterSpec spec, final String line) {
        final Matcher m = Pattern.compile(SplitterDryRun.namedColumnsPattern(spec)).matcher(line);
        if (!m.find()) {
            return null;
        }
        final List<String> out = new ArrayList<>();
        for (int g = 1; g <= m.groupCount(); g++) {
            out.add(m.group(g));
        }
        return out;
    }

    private static SplitterSpec columns(final String delimiter, final String quote, final int count) {
        return SplitterSpec.builder("delimited").delimiter(delimiter).quote(quote)
                .header(IntStream.rangeClosed(1, count).mapToObj(n -> "c" + n).toList()).build();
    }
}
