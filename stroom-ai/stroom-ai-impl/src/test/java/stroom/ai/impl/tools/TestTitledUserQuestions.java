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

class TestTitledUserQuestions {

    @Test
    void contentWithNoHeadingOfItsOwnIsHeadedByTheFormsTitle() {
        // Seen in chat 246 (2026-12-20): a confirmation's details and a table shown above their forms, headless.
        assertThat(TitledUserQuestions.headed("Start processing", "Process 5 sample stream(s).\n\n- **Pipeline:** P"))
                .isEqualTo("**Start processing**\n\nProcess 5 sample stream(s).\n\n- **Pipeline:** P");
        assertThat(TitledUserQuestions.headed("Create the pipeline", "- **Build:** b\n- **Pipeline name:** p"))
                .startsWith("**Create the pipeline**\n\n- **Build:** b");
        assertThat(TitledUserQuestions.headed("Source type field", "\n| Field | Values |\n| --- | --- |"))
                .startsWith("**Source type field**\n\n");
    }

    @Test
    void contentWithAHeadingOfItsOwnOrNoTitleIsShownAsItIs() {
        for (final String headed : new String[]{"## Index plan\n| a |", "**Event types**\n| a |",
                "Values longer than the parser keeps:\n| a |"}) {
            assertThat(TitledUserQuestions.headed("Title", headed)).isEqualTo(headed);
        }
        assertThat(TitledUserQuestions.headed(null, "| a |")).isEqualTo("| a |");
        assertThat(TitledUserQuestions.headed(" ", "| a |")).isEqualTo("| a |");
        assertThat(TitledUserQuestions.headed("Title", "")).isEmpty();
        // Bold words starting a line aren't a heading.
        assertThat(TitledUserQuestions.headed("Title", "**Build:** b")).startsWith("**Title**\n\n");
    }
}
