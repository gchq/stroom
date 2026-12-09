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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// The data run search: the suffix array's choices are the enumeration's, run for run, in order.
class TestDataRuns extends GenerationFixtures {

    // A data run's template, by mode (modes layout) or name (named layout).
    private static final Pattern DATA_TEMPLATE = Pattern.compile("<xsl:template [^>]*(?:mode|name)=\"data_");

    @Test
    void noRunIsChosenFromOneListOneRuleWrites() {
        final List<List<String>> lists = List.of(List.of("a", "b", "c", "d"));
        assertThat(DataRuns.choose(lists, new int[]{1}, 2)).isEmpty();
        assertThat(DataRuns.chooseByEnumeration(lists, new int[]{1}, 2)).isEmpty();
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
        final List<DataRuns.Choice> expected = List.of(
                new DataRuns.Choice(2, List.of(new DataRuns.Spot(0, 0), new DataRuns.Spot(0, 2))));
        assertThat(DataRuns.chooseByEnumeration(lists, new int[]{1}, 2)).isEqualTo(expected);
        assertThat(DataRuns.choose(lists, new int[]{1}, 2)).isEqualTo(expected);
    }

    @Test
    void aShorterRunMoreRulesShareWinsOverALongerOneFewerShare() {
        // "x y z" in four lists saves 9; "w x y z v" in two saves 5.
        final List<List<String>> lists = List.of(
                List.of("w", "x", "y", "z", "v"),
                List.of("w", "x", "y", "z", "v", "1"),
                List.of("2", "x", "y", "z"),
                List.of("x", "y", "z", "3"));
        final List<DataRuns.Choice> enumerated = DataRuns.chooseByEnumeration(lists, new int[]{1, 1, 1, 1}, 2);
        assertThat(enumerated.getFirst().length()).isEqualTo(3);
        assertThat(DataRuns.choose(lists, new int[]{1, 1, 1, 1}, 2)).isEqualTo(enumerated);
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
    void randomListsChooseAsTheEnumerationDoes() {
        final Random random = new Random(5848);
        int chosen = 0;
        for (int round = 0; round < 30_000; round++) {
            final int alphabet = 1 + random.nextInt(round % 3 == 0
                    ? 3
                    : 8);
            final Set<List<String>> distinct = new LinkedHashSet<>();
            final List<String> block = randomTokens(random, alphabet, random.nextInt(12));
            final int listCount = 1 + random.nextInt(7);
            for (int n = 0; n < listCount; n++) {
                final List<String> list = new ArrayList<>(randomTokens(random, alphabet, random.nextInt(16)));
                if (round % 5 == 1) {
                    // A pattern written again and again: runs end to end, overlapping their own repeats.
                    final List<String> pattern = randomTokens(random, alphabet, 1 + random.nextInt(4));
                    for (int times = random.nextInt(8); times > 0; times--) {
                        list.addAll(pattern);
                    }
                }
                if (random.nextBoolean()) {
                    list.addAll(random.nextInt(list.size() + 1), block);
                }
                if (random.nextInt(4) == 0) {
                    list.addAll(random.nextInt(list.size() + 1), block);     // the block twice in one list
                }
                distinct.add(List.copyOf(list));
            }
            final List<List<String>> lists = List.copyOf(distinct);
            final int[] writers = new int[lists.size()];
            for (int n = 0; n < writers.length; n++) {
                writers[n] = random.nextInt(5) == 0
                        ? 2 + random.nextInt(3)
                        : 1;
            }
            final long least = 1 + random.nextInt(4);
            final List<DataRuns.Choice> enumerated = DataRuns.chooseByEnumeration(lists, writers, least);
            assertThat(DataRuns.choose(lists, writers, least))
                    .as("round %s: %s written by %s, least %s", round, lists, writers, least)
                    .isEqualTo(enumerated);
            chosen += enumerated.size();
        }
        assertThat(chosen).isGreaterThan(10_000);
    }

    @Test
    void randomMappingsWriteTheSameXslt() {
        final Random random = new Random(1651);
        final String before = XsltGenerator.dataRunSearch;
        int withRuns = 0;
        try {
            for (int round = 0; round < 300; round++) {
                final TranslationMapping mapping = randomMapping(random);
                XsltGenerator.dataRunSearch = "enumeration";
                final XsltGenerator.Generated enumerated = XsltGenerator.generate(mapping, SCHEMA, "4.1.0");
                XsltGenerator.dataRunSearch = "suffix";
                final XsltGenerator.Generated found = XsltGenerator.generate(mapping, SCHEMA, "4.1.0");
                assertThat(found.xslt()).as("round %s", round).isEqualTo(enumerated.xslt());
                assertThat(found.problems()).as("round %s", round).isEqualTo(enumerated.problems());
                if (enumerated.xslt() != null && DATA_TEMPLATE.matcher(enumerated.xslt()).find()) {
                    withRuns++;
                }
            }
        } finally {
            XsltGenerator.dataRunSearch = before;
        }
        assertThat(withRuns).isGreaterThan(150);
    }

    // Rules writing Data drawn from a few fields, some rules writing the same Data as others, some a block of
    // Data in common, some a field twice.
    private static TranslationMapping randomMapping(final Random random) {
        final int pool = 3 + random.nextInt(10);
        final List<String> block = new ArrayList<>();
        for (int i = 0; i < 2 + random.nextInt(10); i++) {
            block.add("Field" + random.nextInt(pool));
        }
        final List<Object> rules = new ArrayList<>();
        final int ruleCount = 2 + random.nextInt(8);
        List<String> previous = List.of();
        for (int r = 0; r < ruleCount; r++) {
            final List<String> names;
            if (!previous.isEmpty() && random.nextInt(4) == 0) {
                names = previous;       // the same Data as the rule before
            } else {
                final List<String> own = new ArrayList<>();
                for (int i = 0; i < random.nextInt(12); i++) {
                    own.add("Field" + random.nextInt(pool));
                }
                if (random.nextInt(3) > 0) {
                    own.addAll(random.nextInt(own.size() + 1), block);
                }
                if (random.nextInt(5) == 0) {
                    own.addAll(random.nextInt(own.size() + 1), block);
                }
                names = own;
            }
            previous = names;
            final List<Object> fields = new ArrayList<>();
            fields.add(Map.of("path", "EventDetail/TypeId", "value", "Type" + r));
            fields.add(Map.of("path", "EventDetail/Alert/Type", "value", "Other"));
            for (final String name : names) {
                fields.add(Map.of("path", "EventDetail/Alert/Data", "data_name", name, "field", name));
            }
            rules.add(rule("type" + r, List.of(equalsCondition("action", "Type" + r)), fields));
        }
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "data_splitter");
        mapping.put("unmatched", "skip");
        mapping.put("common", BASE);
        mapping.put("events", rules);
        mapping.put("style", Map.of("data_run_min", 2 + random.nextInt(3),
                "layout", random.nextBoolean()
                        ? "modes"
                        : "named"));
        return TranslationMapping.fromJson(mapping);
    }

    private static List<String> randomTokens(final Random random, final int alphabet, final int length) {
        final List<String> tokens = new ArrayList<>();
        for (int i = 0; i < length; i++) {
            tokens.add(String.valueOf((char) ('a' + random.nextInt(alphabet))));
        }
        return tokens;
    }
}
