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

package stroom.ai.impl.tools.instructions;

import stroom.ai.impl.tools.instructions.GuideSections.Section;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class TestGuideSections {

    private static final String GUIDE = """
            # Mapping

            The introduction.

            ## Rules

            Rule one.

            ### Times

            A time rule.

            ```
            # not a heading, in code
            ```

            ## Data

            Data text.
            """;

    @Test
    void aSectionRunsToTheNextHeadingOfItsLevelOrHigherAndHoldsThoseBelowIt() {
        final GuideSections sections = GuideSections.of(GUIDE);

        assertThat(sections.sections()).extracting(Section::title)
                .containsExactly("Mapping", "Rules", "Times", "Data");
        assertThat(sections.text(sections.find("Rules").getFirst()))
                .startsWith("## Rules\n\nRule one.")
                .contains("### Times", "# not a heading, in code")
                .doesNotContain("## Data");
        assertThat(sections.text(sections.find("Data").getFirst())).isEqualTo("## Data\n\nData text.");
    }

    @Test
    void theTitlesSectionIsTheIntroductionNotTheWholeGuide() {
        final GuideSections sections = GuideSections.of(GUIDE);

        assertThat(sections.text(sections.find("Mapping").getFirst()))
                .isEqualTo("# Mapping\n\nThe introduction.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"times", "### Times", "  TIMES ", "'Times'", "tim"})
    void aHeadingIsFoundHoweverAModelWritesIt(final String given) {
        assertThat(GuideSections.of(GUIDE).find(given)).extracting(Section::title).containsExactly("Times");
    }

    @Test
    void textInSeveralHeadingsFindsThemAllAndNothingFindsNone() {
        final GuideSections sections = GuideSections.of(GUIDE);

        assertThat(sections.find("a")).extracting(Section::title).containsExactly("Mapping", "Data");
        assertThat(sections.find("Nope")).isEmpty();
        assertThat(sections.find("##")).isEmpty();
    }

    @Test
    void theStartIsTheIntroductionAndFirstSectionWhileTheyFit() {
        final GuideSections sections = GuideSections.of(GUIDE);

        assertThat(sections.start(1_000)).hasValueSatisfying(start -> assertThat(start)
                .startsWith("# Mapping\n\nThe introduction.\n\n## Rules")
                .contains("### Times")
                .doesNotContain("## Data"));
        assertThat(sections.start(40)).hasValue("# Mapping\n\nThe introduction.");
        assertThat(sections.start(10)).isEmpty();
    }

    @Test
    void aGuideWithNoTitleStartsWithItsFirstSection() {
        final GuideSections sections = GuideSections.of("Text first.\n\n## One\n\nA.\n\n## Two\n\nB.\n");

        assertThat(sections.sections()).extracting(Section::title).containsExactly("One", "Two");
        assertThat(sections.sections()).extracting(Section::guideTitle).containsOnly(false);
        assertThat(sections.start(1_000)).hasValue("Text first.\n\n## One\n\nA.");
        assertThat(sections.text(sections.find("Two").getFirst())).isEqualTo("## Two\n\nB.");
    }
}
