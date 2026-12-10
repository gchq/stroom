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

package stroom.ai.impl.tools.generation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// The data run search: the runs it chooses, in order.
class TestDataRuns {

    // Seeded random lists (one letter a token, a space between lists), the rules writing each, the least run, and
    // the runs (length@list.start,...) the enumeration the suffix array search replaced chose for them, in order.
    // Recorded from that enumeration (DataRuns.chooseByEnumeration, removed 2026-12-09) before it was removed: many
    // repeat a pattern end to end, where a run is chosen at the distance its places are apart.
    private static final String[] ENUMERATED = {
            "caabbee adcabbbbbbbbbbddbbbbb|1 1|4|5@1.4,1.9,1.16",
            "aaaaaaa aaaaaaaaaa aaa|3 1 2|3|3@0.0,0.3,1.0,1.3,1.6,2.0",
            "babaababaa baaba|1 2|4|5@0.2,1.0",
            "aacdcdbbddbc dacd acdd|1 1 1|3|3@0.1,1.1,2.0",
            "babbabaaa|1|3|3@0.0,0.3",
            "aaaaaaaaaaa aaaaaaaaa|1 1|3|3@0.0,0.3,0.6,1.0,1.3,1.6",
            "abcdabebdcc|1|2|2@0.0,0.4",
            "adddbcceb bbaeaeeb|3 1|2|9@0.0 2@1.2,1.4",
            "abbb bbacacbabbacacac|2 1|3|6@1.0,1.8 4@0.0",
            "aaaaaaaaaaaaaa|1|4|4@0.0,0.4,0.8",
            "aaaa aaaaaaaaaa|1 1|2|2@0.0,0.2,1.0,1.2,1.4,1.6,1.8",
            "aaaaaaaaaaaaaaaaaaaaa aaaaaaaaaaa|1 1|3|3@0.0,0.3,0.6,0.9,0.12,0.15,0.18,1.0,1.3,1.6",
            "aaaaaaaaaaaaaaaaaa|2|2|2@0.0,0.2,0.4,0.6,0.8,0.10,0.12,0.14,0.16",
            "acc aacbcc cccbabbbbc cabcccbb|1 1 1 1|3|4@2.0,3.3",
            "aaabbaa bbbbabbaaaaa baaaabaa|1 1 3|4|8@2.0 5@0.2,1.4",
            "aaabcbaca|2|3|9@0.0",
            "aaaaaaaaaaaaa aaaaaa aaaaaaaaa|1 2 1|3|3@0.0,0.3,0.6,0.9,1.0,1.3,2.0,2.3,2.6",
            "adaae ababcde daeccc eee cacbdcbd|1 1 1 1 1|2|3@4.2,4.5 2@0.1,2.0 2@1.0,1.2",
            "aaaaab bbabbbbaba a bbbabaab|1 3 1 1|2|4@1.0,1.5,3.1 2@0.0,0.2,3.5",
            "cbbccbcbc|1|2|2@0.0,0.4,0.6",
            "ccdaafcd adadeddced|2 1|3|8@0.0",
            "baaaabaa|1|2|2@0.1,0.3,0.6",
            "cbacedaff aecfece aacd acfbbbbaea|2 1 1 1|3|9@0.0",
            "caacbb acabcacbcacaac|1 2|2|2@0.0,1.1,1.4,1.8,1.10 2@0.2,1.12 2@1.6",
            "dacadcada bcdadcadc cadcab bdbadcadcadad|2 1 1 1|3|3@0.2,0.5,1.5,2.0,3.5,3.8",
            "bcacaa bcbccacb baabcbcc|1 1 1|2|2@0.0,1.0,1.2,2.3,2.5 2@0.2,1.5 2@0.4,2.1",
            "aabbbabbabbba abaaaabbbabb bbabaa abaabab|1 1 1 1|3|3@0.1,0.5,0.8,1.5,1.9 3@1.0,2.2,3.0,3.3",
            "aaad bdadaaaddaad|1 1|3|3@0.1,1.5,1.9",
            "aaaaaa aaaaaaaaa aa aaaaaaaaaaaaaaa|1 1 2 1|4|5@0.0,1.0,3.0,3.5,3.10",
            "aaa aaaaaaaaaaaaa|1 1|3|3@0.0,1.0,1.3,1.6,1.9",
            "cccbbacb cacc baccbc c ccccbbb|1 1 1 1 1|3|3@0.1,2.2,4.2",
            "caca abcbacacab bcac accc|1 1 1 2|3|3@0.0,1.5,2.1 4@3.0",
            "aaa a aaaaaaa aaaaaa|1 1 2 1|4|6@2.0,3.0",
            "aaaaaaaaaaaaaaaaaaaaaaa|1|2|2@0.0,0.2,0.4,0.6,0.8,0.10,0.12,0.14,0.16,0.18,0.20",
            "cbaabc acaca caabbbcb bb abcbbba|1 1 1 1 2|4|7@4.0",
            "aaaa bbaabbccccccccccccccc|1 1|4|5@1.6,1.11,1.16",
            "cbdcbacc ddddabad ccbacc dbcdad bcddbbb|3 2 1 3 1|4|8@0.0 6@3.0 8@1.0",
            "cbacbb aacca abbcbab|1 1 1|3|3@0.0,2.3",
            "aaaaaa aaaaaaaaa|1 2|3|3@0.0,0.3,1.0,1.3,1.6",
            "baaaabb aaaabaaaaaaaaaa abbba|1 1 1|2|2@0.1,0.3,1.0,1.2,1.5,1.7,1.9,1.11,1.13 2@0.5,2.1",
            "abaaba b abaab|1 1 1|4|5@0.0,2.0",
            "dccaade aebeecfbeaa|1 2|3|11@1.0",
            "acadc a acddc dbaabadaa|1 1 1 1|2|2@0.0,2.0 2@0.2,3.5 2@3.2,3.7",
            "acbbbccc baccbabc|1 1|2|2@0.0,1.1 2@0.4,1.6",
            "caeefbefbedfe befbe|3 2|4|13@0.0 5@1.0",
            "bcccacaa cb cbbccababb caccabbabaa ac|1 1 1 2 1|3|11@3.0 3@0.0,2.2",
            "aaaaaaaaaaa|1|2|2@0.0,0.2,0.4,0.6,0.8",
            "dfeadebb fbde acdedcf caedee fdbbbfdda|2 1 1 1 1|3|8@0.0",
            "aabaa baababb|3 1|2|4@0.0,1.1",
            "bbacbcaa a acababbbbaa cbacabbcbbb ccbabbaba|1 3 1 3 1|3|11@3.0 3@0.0,2.7,4.4",
            "abbccacbcbabba cacbbabbabba|3 3|2|3@0.0,0.10,1.5,1.8 4@0.4,1.0 2@0.8",
            "aacbbcc c abac|3 1 1|3|7@0.0",
            "ababb|2|2|2@0.0,0.2",
            "bababababbbaba bbbabbbaba aab|1 1 1|4|4@0.0,0.4,0.10,1.6",
            "abbccaccaabb bbaaab|1 1|2|2@0.0,0.9,1.4 3@0.3,0.6",
            "dddddaadaa bbbcbbcbbddc|1 1|3|3@0.4,0.7 3@1.1,1.4",
            "babacaacac dd bdbd aadcc ad|1 1 3 1 2|4|4@2.0",
            "abbbba ababaa aa abbbaaaa|1 3 2 1|2|2@0.0,1.0,1.2,3.0 2@1.4,2.0,3.4,3.6 2@0.2,3.2",
            "bbbbbaabaaa|2|3|11@0.0",
            "bbccca caabaccbba ababacba|3 1 1|4|6@0.0 4@1.2,2.2",
            "feedbedebfcada fbaef bebfcadca aeecfdaffc|1 1 1 3|2|10@3.0 6@0.7,2.1 2@0.2,0.5",
            "aaaaaaaa aaaaaaaaaaaaaa|1 1|4|4@0.0,0.4,1.0,1.4,1.8",
            "aaaaaaaaaaaaaaaaaaaa|1|3|4@0.0,0.4,0.8,0.12,0.16",
            "abbbccbbccb cabcb|1 1|4|4@0.2,0.6",
            "abbbbabaabbbab baabbabbbbabbbabbaaa|1 1|4|4@0.3,0.10,1.3,1.8,1.12",
            "acddd bedcdbccdededede cadadbcabca|1 1 1|3|4@1.8,1.12 3@1.4,2.4",
            "aacaaaaacbbaccb|1|3|3@0.0,0.6",
            "aaaa aaaaaaaa aaaaaaaaa aaaaaaaaaa|1 1 1 1|3|4@0.0,1.0,1.4,2.0,2.4,3.0,3.4",
            "baaaabbbaaaa bbaa aabaaabbbbbbb|2 1 2|4|4@0.0,0.7,2.2 7@2.6",
            "bbae|2|4|4@0.0",
            "accbaa|2|3|6@0.0",
            "aaaaaaaaaa|1|2|2@0.0,0.2,0.4,0.6,0.8",
            "bccc cba abbcbbca cabaca|1 1 1 1|3|3@2.1,2.4",
            "aaaaaa aaaa|3 1|4|6@0.0",
            "accecccca daafccaba dccd ceadebecafa aabd|1 1 1 1 1|3|3@0.6,1.4",
            "ccacacbbcc ccbbcc bcb|1 1 1|4|5@0.5,1.1"
    };

    @Test
    void noRunIsChosenFromOneListOneRuleWrites() {
        assertThat(DataRuns.choose(List.of(List.of("a", "b", "c", "d")), new int[]{1}, 2)).isEmpty();
    }

    @Test
    void aListTwoRulesWriteIsOneRun() {
        final List<List<String>> lists = List.of(List.of("a", "b", "c"));
        assertThat(DataRuns.choose(lists, new int[]{2}, 2))
                .containsExactly(new DataRuns.Choice(3, List.of(new DataRuns.Spot(0, 0))));
    }

    @Test
    void aRunRepeatedEndToEndIsChosenAtTheLengthItRepeats() {
        // "a b" at 0 and 2 saves 2; "a b a" overlaps itself (saves 0); "b a" ties "a b" but is met later.
        final List<List<String>> lists = List.of(List.of("a", "b", "a", "b", "a"));
        assertThat(DataRuns.choose(lists, new int[]{1}, 2))
                .containsExactly(new DataRuns.Choice(2, List.of(new DataRuns.Spot(0, 0), new DataRuns.Spot(0, 2))));
    }

    @Test
    void aShorterRunMoreRulesShareWinsOverALongerOneFewerShare() {
        // "x y z" in four lists saves 9; "w x y z v" in two saves 5, "x y z v" 6. What is left repeats nowhere.
        final List<List<String>> lists = List.of(
                List.of("w", "x", "y", "z", "v"),
                List.of("w", "x", "y", "z", "v", "1"),
                List.of("2", "x", "y", "z"),
                List.of("x", "y", "z", "3"));
        assertThat(DataRuns.choose(lists, new int[]{1, 1, 1, 1}, 2))
                .containsExactly(new DataRuns.Choice(3, List.of(new DataRuns.Spot(0, 1), new DataRuns.Spot(1, 1),
                        new DataRuns.Spot(2, 1), new DataRuns.Spot(3, 0))));
    }

    @Test
    void anEmptyListOrNoListsChooseNothing() {
        assertThat(DataRuns.choose(List.of(), new int[0], 2)).isEmpty();
        assertThat(DataRuns.choose(List.of(List.of()), new int[]{3}, 2)).isEmpty();
    }

    @Test
    void aRunShorterThanTheLeastIsNotChosen() {
        final List<List<String>> lists = List.of(List.of("a", "b", "1"), List.of("a", "b", "2"));
        assertThat(DataRuns.choose(lists, new int[]{1, 1}, 3)).isEmpty();
        assertThat(DataRuns.choose(lists, new int[]{1, 1}, 2))
                .containsExactly(new DataRuns.Choice(2, List.of(new DataRuns.Spot(0, 0), new DataRuns.Spot(1, 0))));
    }

    @Test
    void randomListsChooseTheRunsTheEnumerationChose() {
        for (final String row : ENUMERATED) {
            final String[] parts = row.split("\\|");
            final List<List<String>> lists = Arrays.stream(parts[0].split(" "))
                    .map(list -> list.chars().mapToObj(token -> String.valueOf((char) token)).toList())
                    .toList();
            final int[] writers = Arrays.stream(parts[1].split(" ")).mapToInt(Integer::parseInt).toArray();
            final long least = Long.parseLong(parts[2]);
            final List<DataRuns.Choice> expected = new ArrayList<>();
            for (final String run : parts[3].split(" ")) {
                final String[] at = run.split("@");
                final List<DataRuns.Spot> spots = Arrays.stream(at[1].split(","))
                        .map(spot -> spot.split("\\."))
                        .map(spot -> new DataRuns.Spot(Integer.parseInt(spot[0]), Integer.parseInt(spot[1])))
                        .toList();
                expected.add(new DataRuns.Choice(Integer.parseInt(at[0]), spots));
            }
            assertThat(DataRuns.choose(lists, writers, least)).as(row).isEqualTo(expected);
        }
    }
}
