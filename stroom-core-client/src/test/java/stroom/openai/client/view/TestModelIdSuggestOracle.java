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

package stroom.openai.client.view;

import com.google.gwt.user.client.ui.SuggestOracle.Request;
import com.google.gwt.user.client.ui.SuggestOracle.Suggestion;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// The suggestions for an AI model's model ID: the endpoint's model IDs containing what is typed.
class TestModelIdSuggestOracle {

    private static final List<String> IDS = List.of("alpha", "GPT-4o", "gpt-4o-mini", "qwen3:32b");

    @Test
    void whatIsTypedIsMatchedAnywhereIgnoringCase() {
        assertThat(ModelIdSuggestOracle.matching(IDS, "4O", 20)).containsExactly("GPT-4o", "gpt-4o-mini");
        assertThat(ModelIdSuggestOracle.matching(IDS, " :32 ", 20)).containsExactly("qwen3:32b");
        assertThat(ModelIdSuggestOracle.matching(IDS, "claude", 20)).isEmpty();
    }

    @Test
    void nothingTypedMatchesEveryIdUpToTheLimit() {
        assertThat(ModelIdSuggestOracle.matching(IDS, null, 20)).isEqualTo(IDS);
        assertThat(ModelIdSuggestOracle.matching(IDS, "  ", 20)).isEqualTo(IDS);
        assertThat(ModelIdSuggestOracle.matching(IDS, "", 2)).containsExactly("alpha", "GPT-4o");
    }

    @Test
    void suggestionsFilterByWhatIsTypedAndGiveTheIdAsTyped() {
        final ModelIdSuggestOracle oracle = new ModelIdSuggestOracle();
        oracle.setModelIds(IDS);

        final List<Suggestion> suggestions = suggest(oracle, "mini");

        assertThat(suggestions).extracting(Suggestion::getReplacementString).containsExactly("gpt-4o-mini");
        assertThat(suggestions).extracting(Suggestion::getDisplayString).containsExactly("gpt-4o-mini");
        assertThat(oracle.isDisplayStringHTML()).as("IDs are shown as text, not HTML").isFalse();
    }

    @Test
    void showingAllOnceIgnoresWhatIsTypedForOneRequestOnly() {
        // The list first shown for a field already holding an ID gives every ID, not just that one.
        final ModelIdSuggestOracle oracle = new ModelIdSuggestOracle();
        oracle.setModelIds(IDS);
        oracle.showAllOnce();

        assertThat(suggest(oracle, "gpt-4o-mini")).hasSize(4);
        assertThat(suggest(oracle, "gpt-4o-mini")).hasSize(1);
    }

    @Test
    void noIdsSuggestNothing() {
        final ModelIdSuggestOracle oracle = new ModelIdSuggestOracle();
        oracle.setModelIds(null);

        assertThat(suggest(oracle, "")).isEmpty();
        assertThat(oracle.getModelIds()).isEmpty();
    }

    private static List<Suggestion> suggest(final ModelIdSuggestOracle oracle, final String query) {
        final List<Suggestion> suggestions = new ArrayList<>();
        oracle.requestSuggestions(new Request(query, 20), (request, response) ->
                suggestions.addAll(response.getSuggestions()));
        return suggestions;
    }
}
