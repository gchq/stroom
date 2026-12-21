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

package stroom.query.common.v2;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TestWordBoundaryPredicateFactory {

    @TestFactory
    List<DynamicTest> wordBoundaryMatches() {
        return List.of(
                makeTest("Word boundary match 1",
                        "TIMF",
                        List.of("THIS_IS_MY_FEED",
                                "THIS__IS__MY__FEED",
                                "THIS-IS-MY-FEED",
                                "THIS  IS  MY  FEED",
                                "this.is.my.feed",
                                "THIS IS MY FEED",
                                "this_is_my_feed",
                                "SO_IS_THIS_IS_MY_FEED",
                                "SO_IS_THIS_IS_MY_FEED_TOO"),
                        List.of("timf", "TIMF")),

                makeTest("Word boundary match 2",
                        "ThIsMF",
                        List.of("THIS_IS_MY_FEED",
                                "THIS-IS-MY-FEED",
                                "THIS IS MY FEED",
                                "this.is.my.feed",
                                "this_is_my_feed",
                                "SO_IS_THIS_IS_MY_FEED"),
                        List.of("TXHIS_IS_MY_FEED", "timf", "TIMF")),

                makeTest("Word boundary match 3",
                        "OTheiMa",
                        List.of("the cat sat on their mat",
                                "on their mat",
                                "Of their magic"),
                        List.of("the cat sat on the mat", "sat on there mat", "ON THE MIX")),

                makeTest("Word boundary match 4",
                        "OTheiMa",
                        List.of("theCatSatOnTheirMat",
                                "TheCatSatOnTheirMat",
                                "OfTheirMagic"),
                        List.of("theCatSatOnTheMat", "satOnThereMat", "OnTheMix", "on their moat")),

                makeTest("Word boundary match 5",
                        "CPSP",
                        List.of("CountPipelineSQLPipe",
                                "CountPipelineSwimPipe",
                                "CountPipelineSoQueueLongPipe"),
                        List.of("CountPipelineSoQueueLong")),

                makeTest("Word boundary match 5b",
                        "TIMF",
                        List.of("THIS_IS_MY_OTHER_FEED"),
                        List.of("timf", "TIMF")),

                makeTest("Word boundary match 5c",
                        "TIMF",
                        List.of("THIS_IS_MY_a99_FEED"),
                        List.of("timf", "TIMF")),

                makeTest("Word boundary match 6 (camel + delimited) ",
                        "JDCN",
                        List.of("stroom.job.db.connection.jdbcDriverClassName"),
                        List.of("stroom.job.db.connection.jdbcDriverPassword")),

                makeTest("Word boundary match 7 (camel + delimited) ",
                        "SJDCJDCN",
                        List.of("stroom.job.db.connection.jdbcDriverClassName"),
                        List.of("stroom.job.db.connection.jdbcDriverPassword")),

                makeTest("Word boundary match 8",
                        "MFN",
                        List.of("MY_FEED NAME"),
                        List.of("MY FEEDNAME")),

                makeTest("Word boundary match 9 (one word)",
                        "A",
                        List.of("alpha",
                                "alpha bravo",
                                "bravo alpha"),
                        List.of("bravo")),

                makeTest("Word boundary (brackets)",
                        "Xml",
                        List.of("Events (XML)",
                                "Events (XML) too",
                                "Events [XML] too",
                                "Events XML",
                                "(XML) Events",
                                "(XML)"),
                        List.of("XXML")),

                makeTest("Word boundary match (numbers)",
                        "A99",
                        List.of("THIS_IS_MY_FEED_a99",
                                "a99_this_is_my_feed",
                                "IS_THIS_IS_a99_FEED"),
                        List.of("TXHIS_IS_MY_FEED", "timf", "TIMF"))
        );
    }

    // A regular expression of `.*?\\W+` between the words typed tried every way of skipping words before failing, which
    // took minutes for a few hundred characters
    @Test
    @Timeout(5)
    void longTextThatFailsIsQuick() {
        final String text = "a ".repeat(100_000);

        assertThat(WordBoundaryPredicateFactory.create("AAAAAAAAAAZ").test(text)).isFalse();
    }

    @Test
    void wordsBetweenAreSkipped() {
        // M is found at the first 'm' word, and F at the first 'f' word after it, past the words between
        assertThat(WordBoundaryPredicateFactory.create("MF").test("my cat; mighty feed")).isTrue();
    }

    @Test
    void firstPartOfLowerCaseIsFoundAnywhere() {
        assertThat(WordBoundaryPredicateFactory.create("xmlF").test("the_somexml_feed")).isTrue();
        assertThat(WordBoundaryPredicateFactory.create("xmlF").test("the_somexml")).isFalse();
    }

    @Test
    void nullIsNoMatch() {
        assertThat(WordBoundaryPredicateFactory.create("MF").test(null)).isFalse();
    }

    @Test
    void longCamelCaseTokenIsNotSplit() {
        final String longToken = "a" + "Bc".repeat(100);

        assertThat(WordBoundaryPredicateFactory.create("AB").test(longToken)).isFalse();
    }

    private DynamicTest makeTest(final String testName,
                                 final String userInput,
                                 final List<String> expectedMatches,
                                 final List<String> expectedNonMatches) {
        return DynamicTest.dynamicTest(testName, () -> {
            final Predicate<String> predicate = WordBoundaryPredicateFactory.create(userInput);
            assertThat(Stream.concat(expectedMatches.stream(), expectedNonMatches.stream()).filter(predicate))
                    .containsExactlyInAnyOrderElementsOf(expectedMatches);
        });
    }
}
