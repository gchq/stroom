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

package stroom.ai.impl;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// Long lists pasted in a chat message are found by their shape alone, and replaced by a note in later turns.
class TestPastedLists {

    @Test
    void aListOfOneValueALineIsFoundWithoutTheLineIntroducingIt() {
        final String text = "Count Windows events for each of these hosts over the past week:\n"
                            + lines(5000, i -> "host-" + i + ".example.com") + "\nThanks for your help.";

        final List<PastedLists.PastedList> lists = PastedLists.find(text);

        assertThat(lists).hasSize(1);
        final PastedLists.PastedList list = lists.getFirst();
        assertThat(list.columns()).containsExactly("value");
        assertThat(list.rows()).hasSize(5000);
        assertThat(list.rows().getFirst()).containsExactly("host-0.example.com");
        assertThat(list.rows().getLast()).containsExactly("host-4999.example.com");
        assertThat(text.substring(list.start(), list.end()))
                .startsWith("host-0.example.com")
                .endsWith("host-4999.example.com");
    }

    @Test
    void onlyARunOfMoreLinesThanATableGivenInFullIsAList() {
        assertThat(PastedLists.find(lines(ContextAssembler.MAX_FULL_TABLE_ROWS, i -> "h" + i))).isEmpty();
        assertThat(PastedLists.find(lines(ContextAssembler.MAX_FULL_TABLE_ROWS + 1, i -> "h" + i))).hasSize(1);
    }

    @Test
    void delimitedLinesOfTheSameShapeAreOneListAndQuotesAreRemoved() {
        final String text = "user,host\n" + lines(300, i -> "\"J" + i + "\",host" + i) + "\r\n";

        final List<PastedLists.PastedList> lists = PastedLists.find(text);

        assertThat(lists).hasSize(1);
        assertThat(lists.getFirst().columns()).containsExactly("value_1", "value_2");
        // The header line has the same shape, so is the first row.
        assertThat(lists.getFirst().rows()).hasSize(301);
        assertThat(lists.getFirst().rows().get(1)).containsExactly("J0", "host0");
        assertThat(lists.getFirst().note("/attachments/9.md"))
                .isEqualTo("(list of 301 rows of 2 values, saved as /attachments/9.md)");
    }

    @Test
    void tabsAndCarriageReturnsAreRead() {
        final String text = lines(250, i -> "a" + i + "\tb" + i).replace("\n", "\r\n");

        final List<PastedLists.PastedList> lists = PastedLists.find(text);

        assertThat(lists).hasSize(1);
        assertThat(lists.getFirst().rows().getLast()).containsExactly("a249", "b249");
    }

    @Test
    void aBlankLineOrAChangeOfShapeEndsARunAndTwoListsAreBothFound() {
        final String two = lines(250, i -> "h" + i) + "\n\n" + lines(220, i -> i + ";x");
        assertThat(PastedLists.find(two)).extracting(list -> list.rows().size()).containsExactly(250, 220);

        // Split by a blank line into two short runs: neither is a list.
        final String split = lines(150, i -> "h" + i) + "\n\n" + lines(150, i -> "h" + i);
        assertThat(PastedLists.find(split)).isEmpty();

        // A different number of values a line breaks the run.
        final String mixed = lines(150, i -> "a,b") + "\n" + lines(150, i -> "a,b,c");
        assertThat(PastedLists.find(mixed)).isEmpty();
    }

    @Test
    void valuesWithSpacesAreAListOfTheirOwn() {
        final String text = lines(210, i -> "Jo Smith" + i) + "\nhost1";

        final List<PastedLists.PastedList> lists = PastedLists.find(text);

        assertThat(lists).hasSize(1);
        assertThat(lists.getFirst().rows()).hasSize(210);
        assertThat(lists.getFirst().rows().getFirst()).containsExactly("Jo Smith0");
    }

    @Test
    void ordinaryTextAndOverlongLinesAreNotLists() {
        assertThat(PastedLists.find(null)).isEmpty();
        assertThat(PastedLists.find("  ")).isEmpty();
        assertThat(PastedLists.find("How many logons failed yesterday?")).isEmpty();
        assertThat(PastedLists.find(lines(300, i -> "x".repeat(PastedLists.MAX_LINE_LENGTH + 1)))).isEmpty();
    }

    @Test
    void laterTurnsGetANoteInPlaceOfTheListWithTheTextRoundItKept() {
        final String text = "Count events for these hosts:\n" + lines(300, i -> "h" + i) + "\nover the past week.";

        assertThat(PastedLists.abbreviate(text, List.of("/attachments/12.md")))
                .isEqualTo("Count events for these hosts:\n(list of 300 values, saved as /attachments/12.md)\n"
                           + "over the past week.");
        // Not saved: kept as it is.
        assertThat(PastedLists.abbreviate(text, List.of())).isEqualTo(text);
        assertThat(PastedLists.abbreviate("no list", List.of("/attachments/12.md"))).isEqualTo("no list");

        // Two lists, only the first saved.
        final String two = lines(250, i -> "h" + i) + "\n\nand\n\n" + lines(220, i -> "u" + i);
        assertThat(PastedLists.abbreviate(two, List.of("/attachments/1.md")))
                .startsWith("(list of 250 values, saved as /attachments/1.md)\n\nand\n\nu0\n")
                .endsWith("u219");
    }

    private static String lines(final int count, final IntFunction<String> line) {
        return IntStream.range(0, count).mapToObj(line).collect(Collectors.joining("\n"));
    }
}
