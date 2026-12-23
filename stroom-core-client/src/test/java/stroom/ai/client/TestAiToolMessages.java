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

package stroom.ai.client;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestAiToolMessages {

    @Test
    void callsWithoutArgumentsHaveNone() {
        assertThat(AiToolMessages.hasArguments(null)).isFalse();
        assertThat(AiToolMessages.hasArguments(" ")).isFalse();
        assertThat(AiToolMessages.hasArguments("{}")).isFalse();
        assertThat(AiToolMessages.hasArguments("{ \n }")).isFalse();
        assertThat(AiToolMessages.hasArguments("{\"name\":\"ACME\"}")).isTrue();
    }

    @Test
    void anIndexTemplateUnderReviewIsShownAsAJsonBlockWithItsNotes() {
        // Otherwise the form may ask the user to confirm an index template the agent never showed them.
        final String shown = AiToolMessages.devToolsMarkdown("PUT _index_template/acme\n{\"priority\": 500}\n",
                List.of("user.name: keyword, as the example"), List.of("composes ecs@mappings"));

        assertThat(shown)
                .contains("```json\nPUT _index_template/acme\n{\"priority\": 500}\n```\n")
                .contains("**From your example:**\n\n- user.name: keyword, as the example\n")
                .contains("**Notes:**\n\n- composes ecs@mappings\n")
                .contains("not to go on the cluster until you have confirmed it");
        assertThat(AiToolMessages.devToolsMarkdown(null, List.of(), List.of())).isNull();
        assertThat(AiToolMessages.devToolsMarkdown(" ", List.of(), List.of())).isNull();
    }

    @Test
    void aTemplateHoldingBackticksCantEndItsBlock() {
        final String shown = AiToolMessages.devToolsMarkdown("PUT x\n{\"description\": \"```\"}", List.of(),
                List.of());

        assertThat(shown).contains("````json\n").endsWith("\n````\n").doesNotContain("Notes");
    }

    @Test
    void whatAReviewGivesTheUserIsShownByTheChat() {
        // record_source_types' table and build_translation_xslt's show_user are shown by the chat, not left for the
        // agent to show, as their forms speak of "the table shown in the chat".
        assertThat(AiToolMessages.shown(AiToolMessages.NEEDS_REVIEW, null, "| Source type |", null))
                .isEqualTo("| Source type |");
        assertThat(AiToolMessages.shown(AiToolMessages.NEEDS_REVIEW, null, null, "**Event types you confirmed**"))
                .isEqualTo("**Event types you confirmed**");
        // An index template as before.
        assertThat(AiToolMessages.shown(AiToolMessages.NEEDS_REVIEW, "```json\n{}\n```", null, null))
                .isEqualTo("```json\n{}\n```");
    }

    @Test
    void aTableToShowIsShownAndNothingElse() {
        assertThat(AiToolMessages.shown(AiToolMessages.NEEDS_SHOWING, null, "| # | Kind |", null))
                .isEqualTo("| # | Kind |");
        // Only a table is shown of a result to show.
        assertThat(AiToolMessages.shown(AiToolMessages.NEEDS_SHOWING, null, null, "records")).isNull();
        // Nothing of any other result, nor a blank field.
        assertThat(AiToolMessages.shown("confirmed", null, "| # | Kind |", "records")).isNull();
        assertThat(AiToolMessages.shown(null, null, "| # | Kind |", null)).isNull();
        assertThat(AiToolMessages.shown(AiToolMessages.NEEDS_REVIEW, " ", " ", " ")).isNull();
        assertThat(AiToolMessages.shown(AiToolMessages.NEEDS_SHOWING, null, " ", null)).isNull();
    }

    @Test
    void aFinishedPromotionsTableIsShownByTheChat() {
        // Its status says the promotion is done, and the chat still shows its table, as it showed a needs_showing one.
        assertThat(AiToolMessages.shown(AiToolMessages.PROMOTED, null, "### Promoted: build 'b'", "records"))
                .isEqualTo("### Promoted: build 'b'");
    }
}
