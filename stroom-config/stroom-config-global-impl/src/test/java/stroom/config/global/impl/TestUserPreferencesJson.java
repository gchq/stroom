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

package stroom.config.global.impl;

import stroom.ai.shared.AskStroomAiConfig;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferences.EditorKeyBindings;
import stroom.ui.config.shared.UserPreferences.Toggle;
import stroom.ui.config.shared.UserPreferencesSection;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestUserPreferencesJson {

    @Test
    void everyPropertyBelongsToExactlyOneSection() {
        final ObjectNode all = UserPreferencesJson.toNode(everythingSet());
        final List<String> sectionProperties = new ArrayList<>();
        for (final UserPreferencesSection section : UserPreferencesSection.values()) {
            sectionProperties.addAll(section.getPropertyNames());
        }

        assertThat(sectionProperties).doesNotHaveDuplicates();
        assertThat(sectionProperties).containsExactlyInAnyOrderElementsOf(names(all));
    }

    @Test
    void effectiveTakesOwnThenDefaultThenBuiltIn() {
        final ObjectNode defaults = UserPreferencesJson.parse("{\"theme\":\"Dark\",\"font\":\"Arial\"}");
        final ObjectNode own = UserPreferencesJson.parse("{\"font\":\"Courier\"}");

        final UserPreferences result = UserPreferencesJson.toPreferences(
                UserPreferencesJson.effective(defaults, own), "test");

        assertThat(result.getFont()).as("own").isEqualTo("Courier");
        assertThat(result.getTheme()).as("default").isEqualTo("Dark");
        assertThat(result.getDensity()).as("built in").isEqualTo(UserPreferences.builder().build().getDensity());
    }

    @Test
    void effectiveNeverTakesTheStroomAiSettingsFromTheDefault() {
        final ObjectNode defaults = UserPreferencesJson.toNode(UserPreferences.builder()
                .askStroomAiConfig(AskStroomAiConfig.builder().chatSystemPrompt("Admin's prompt").build())
                .build());

        final UserPreferences result = UserPreferencesJson.toPreferences(
                UserPreferencesJson.effective(defaults, null), "test");

        assertThat(result.getAskStroomAiConfig()).isNull();
    }

    @Test
    void aRecordWrittenBeforeSectionsReadsAsItDid() {
        final UserPreferences old = everythingSet();
        final ObjectNode defaults = UserPreferencesJson.parse("{\"theme\":\"Dark\",\"font\":\"Arial\"}");

        final UserPreferences result = UserPreferencesJson.toPreferences(
                UserPreferencesJson.effective(defaults, UserPreferencesJson.toNode(old)), "test");

        assertThat(result.copy().askStroomAiConfig(null).build()).isEqualTo(old.copy().askStroomAiConfig(null).build());
        assertThat(result.getAskStroomAiConfig().getChatSystemPrompt()).isEqualTo("Mine");
    }

    @Test
    void anUpdateKeepsOnlyWhatChangedSoTheRestFollowsTheDefault() {
        final ObjectNode defaults = UserPreferencesJson.parse("{\"theme\":\"Dark\"}");
        final ObjectNode before = UserPreferencesJson.effective(defaults, null);
        final UserPreferences submitted = UserPreferencesJson.toPreferences(before, "test").copy()
                .font("Courier")
                .build();

        final ObjectNode own = UserPreferencesJson.ownAfterUpdate(
                null, before, UserPreferencesJson.toNode(submitted));

        assertThat(names(own)).containsExactly("font");
    }

    @Test
    void anUpdateKeepsTheOwnValuesItDidNotChange() {
        final ObjectNode own = UserPreferencesJson.parse("{\"theme\":\"Light\"}");
        final ObjectNode before = UserPreferencesJson.effective(null, own);
        final UserPreferences submitted = UserPreferencesJson.toPreferences(before, "test").copy()
                .fontSize("Large")
                .build();

        final ObjectNode result = UserPreferencesJson.ownAfterUpdate(
                own, before, UserPreferencesJson.toNode(submitted));

        assertThat(names(result)).containsExactlyInAnyOrder("theme", "fontSize");
    }

    @Test
    void anUpdateWithNoStroomAiSettingsRemovesTheOwnOnes() {
        final ObjectNode own = UserPreferencesJson.toNode(UserPreferences.builder()
                .askStroomAiConfig(AskStroomAiConfig.builder().chatSystemPrompt("Mine").build())
                .build());
        final ObjectNode before = UserPreferencesJson.effective(null, own);
        final UserPreferences submitted = UserPreferencesJson.toPreferences(before, "test").copy()
                .askStroomAiConfig(null)
                .build();

        final ObjectNode result = UserPreferencesJson.ownAfterUpdate(
                own, before, UserPreferencesJson.toNode(submitted));

        assertThat(result.has("askStroomAiConfig")).isFalse();
        assertThat(result.has("theme")).as("other own values kept").isTrue();
    }

    @Test
    void anUnchangedUpdateWritesNothingOfTheUsersOwn() {
        final ObjectNode before = UserPreferencesJson.effective(
                UserPreferencesJson.parse("{\"font\":\"Arial\"}"), null);

        final ObjectNode result = UserPreferencesJson.ownAfterUpdate(null, before,
                UserPreferencesJson.toNode(UserPreferencesJson.toPreferences(before, "test")));

        assertThat(names(result)).isEmpty();
    }

    @Test
    void withSectionReplacesOnlyThatSection() {
        final ObjectNode target = UserPreferencesJson.parse(
                "{\"theme\":\"Light\",\"density\":\"Comfortable\",\"dateTimePattern\":\"yyyy\"}");
        final ObjectNode source = UserPreferencesJson.parse("{\"theme\":\"Dark\",\"dateTimePattern\":\"MM\"}");

        final ObjectNode result = UserPreferencesJson.withSection(target, source, UserPreferencesSection.THEME);

        assertThat(result.get("theme").asString()).isEqualTo("Dark");
        assertThat(result.has("density")).as("not set in the source").isFalse();
        assertThat(result.get("dateTimePattern").asString()).as("another section").isEqualTo("yyyy");
        assertThat(target.get("theme").asString()).as("the target is not changed").isEqualTo("Light");
    }

    @Test
    void withoutSectionRemovesOnlyThatSection() {
        final ObjectNode target = UserPreferencesJson.toNode(everythingSet());

        final ObjectNode result = UserPreferencesJson.withoutSection(target, UserPreferencesSection.EDITOR);

        final List<String> expected = names(target);
        expected.removeAll(UserPreferencesSection.EDITOR.getPropertyNames());
        assertThat(names(result)).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void writeSortsThePropertiesByName() {
        final String json = UserPreferencesJson.write(UserPreferencesJson.parse("{\"theme\":\"Dark\",\"font\":\"A\"}"));

        assertThat(json.indexOf("\"font\"")).isLessThan(json.indexOf("\"theme\""));
        assertThat(UserPreferencesJson.parse(json))
                .isEqualTo(UserPreferencesJson.parse("{\"font\":\"A\",\"theme\":\"Dark\"}"));
    }

    @Test
    void parseOrNullGivesNullForARecordThatCantBeRead() {
        assertThat(UserPreferencesJson.parseOrNull("{not json", "test")).isNull();
        assertThat(names(UserPreferencesJson.parse(null))).isEmpty();
        assertThat(names(UserPreferencesJson.parse("[]"))).isEmpty();
    }

    @Test
    void anInvalidThemeIsReplacedByTheDefault() {
        final UserPreferences result = UserPreferencesJson.toPreferences(
                UserPreferencesJson.effective(null, UserPreferencesJson.parse("{\"theme\":\"No such theme\"}")),
                "test");

        assertThat(result.getTheme()).isEqualTo(UserPreferences.DEFAULT_THEME_NAME);
    }

    // --------------------------------------------------------------------------------

    private static UserPreferences everythingSet() {
        return UserPreferences.builder()
                .theme("Dark")
                .editorTheme("chaos")
                .editorKeyBindings(EditorKeyBindings.VIM)
                .editorLiveAutoCompletion(Toggle.ON)
                .density("Comfortable")
                .font("Arial")
                .fontSize("Large")
                .dateTimePattern("yyyy-MM-dd")
                // The time zone is set by the builder.
                .enableTransparency(false)
                .hideConditionalStyles(true)
                .askStroomAiConfig(AskStroomAiConfig.builder().chatSystemPrompt("Mine").build())
                .build();
    }

    private static List<String> names(final ObjectNode node) {
        final List<String> names = new ArrayList<>();
        node.properties().forEach(entry -> names.add(entry.getKey()));
        return names;
    }
}
