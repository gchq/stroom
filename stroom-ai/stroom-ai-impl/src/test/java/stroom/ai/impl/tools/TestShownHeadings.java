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

package stroom.ai.impl.tools;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestShownHeadings {

    @Test
    void contentWithNoHeadingOfItsOwnIsHeadedByTheFormsTitleAsAMarkdownHeading() {
        // A confirmation's details and a table shown above their forms must not be headless, nor headed in bold.
        assertThat(ShownHeadings.headed("Start processing", "Process 5 sample stream(s).\n\n- **Pipeline:** P"))
                .isEqualTo("### Start processing\n\nProcess 5 sample stream(s).\n\n- **Pipeline:** P");
        assertThat(ShownHeadings.headed("Create the pipeline", "- **Build:** b\n- **Pipeline name:** p"))
                .startsWith("### Create the pipeline\n\n- **Build:** b");
        assertThat(ShownHeadings.headed("Source type field", "\n| Field | Values |\n| --- | --- |"))
                .startsWith("### Source type field\n\n| Field |");
        // Bold words starting a line aren't a heading.
        assertThat(ShownHeadings.headed("Title", "**Build:** b")).isEqualTo("### Title\n\n**Build:** b");
    }

    @Test
    void aSentenceEndingInAColonIsHeadedByTheFormsTitle() {
        // "Users' Ids that carry a domain:" said nothing of the form below it (Split user domains).
        assertThat(ShownHeadings.headed("Split user domains", "Users' Ids that carry a domain:\n\n| Field |"))
                .isEqualTo("### Split user domains\n\nUsers' Ids that carry a domain:\n\n| Field |");
    }

    @Test
    void aBoldFirstLineBecomesTheHeading() {
        assertThat(ShownHeadings.headed("Title", "**Event types**\n\n| a |")).isEqualTo("### Event types\n\n| a |");
        assertThat(ShownHeadings.headed(null, "**Index template:**\n| a |")).isEqualTo("### Index template\n\n| a |");
    }

    @Test
    void aHeadingOfItsOwnIsMovedToTheOneLevelWithTheHeadingsUnderIt() {
        assertThat(ShownHeadings.headed("Title", "## Event types\n\n### Logons\n| a |"))
                .isEqualTo("### Event types\n\n#### Logons\n| a |");
        assertThat(ShownHeadings.headed(null, "### Index plan\n| a |")).isEqualTo("### Index plan\n| a |");
        // Never inside a code block.
        assertThat(ShownHeadings.headed("Title", "# Plan\n\n```\n# not a heading\n```"))
                .isEqualTo("### Plan\n\n```\n# not a heading\n```");
        // Headings under a title put above the content go under it.
        assertThat(ShownHeadings.headed("Promote the build", "Where it goes:\n\n## Inheritance\n- a"))
                .isEqualTo("### Promote the build\n\nWhere it goes:\n\n#### Inheritance\n- a");
    }

    @Test
    void contentWithNoHeadingAndNoTitleIsShownAsItIs() {
        assertThat(ShownHeadings.headed(null, "| a |")).isEqualTo("| a |");
        assertThat(ShownHeadings.headed(" ", "| a |")).isEqualTo("| a |");
        assertThat(ShownHeadings.headed("Title", "")).isEmpty();
        assertThat(ShownHeadings.headed("Title", null)).isNull();
    }

    @Test
    void headingIsTheSameShownTwice() {
        final String once = ShownHeadings.headed("Title", "Lead-in:\n\n## Part\n| a |");
        assertThat(ShownHeadings.headed("Title", once)).isEqualTo(once);
        assertThat(ShownHeadings.headed(null, once)).isEqualTo(once);
    }
}
