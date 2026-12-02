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

import stroom.ai.client.AskStroomAiPresenter.DockBehaviour;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiConfig.DockLocation;
import stroom.ai.shared.AskStroomAiConfig.DockType;
import stroom.ai.shared.AskStroomAiResource;
import stroom.alert.client.event.ConfirmEvent;
import stroom.docref.DocRef;
import stroom.preferences.client.UserPreferencesManager;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSection;

import com.google.gwt.event.shared.GwtEvent;
import com.google.gwt.junit.GWTMockUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/// The Stroom AI tab of User Preferences: what it saves for the user on OK, how it sets the AI defaults for the
/// dialog's Set As Default, and what it shows once the dialog has cleared the user's own settings. The tab's form is
/// a fake that holds the settings it was last shown, which a test changes as a user would.
class TestAiUserPreferencesTab {

    private static final DocRef MODEL_A = new DocRef("OpenAIModel", "model-a-uuid", "Model A");
    private static final DocRef OWN_MODEL = new DocRef("OpenAIModel", "own-model-uuid", "Own model");
    private static final long DEFAULT_TIMEOUT_MS = 5_000L;

    private final AtomicReference<AskStroomAiConfig> serverDefaults = new AtomicReference<>();
    private final AtomicReference<UserPreferences> stored = new AtomicReference<>();
    // What the tab's form shows.
    private final AtomicReference<AskStroomAiConfig> shown = new AtomicReference<>();
    private final AtomicReference<DockBehaviour> shownDock = new AtomicReference<>();
    // The events the tab fires, e.g. a confirmation to answer.
    private final List<GwtEvent<?>> fired = new ArrayList<>();
    private AskStroomAiResource resource;
    private AiConfigGeneralPresenter generalPresenter;
    private AskStroomAiClient client;

    @BeforeEach
    void setUp() {
        GWTMockUtilities.disarm();
        serverDefaults.set(AskStroomAiConfig.builder()
                .modelRef(MODEL_A)
                .attachmentDownloadTimeoutMs(DEFAULT_TIMEOUT_MS)
                .build());
        stored.set(UserPreferences.builder().build());

        resource = Mockito.mock(AskStroomAiResource.class);
        Mockito.when(resource.getDefaultConfig()).thenAnswer(invocation -> serverDefaults.get());
        Mockito.when(resource.setDefaultAskStroomAIConfig(Mockito.any())).thenAnswer(invocation -> {
            serverDefaults.set(invocation.getArgument(0));
            return true;
        });

        final UserPreferencesManager preferences = Mockito.mock(UserPreferencesManager.class);
        final AtomicReference<UserPreferences> current = new AtomicReference<>(stored.get());
        Mockito.when(preferences.getCurrentUserPreferences()).thenAnswer(invocation -> current.get());
        Mockito.doAnswer(invocation -> {
            current.set(invocation.getArgument(0));
            return null;
        }).when(preferences).setCurrentPreferences(Mockito.any());
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<UserPreferences>>getArgument(0).accept(stored.get());
            return null;
        }).when(preferences).fetch(Mockito.any(), Mockito.any());
        client = new AskStroomAiClient(new FakeRestFactory(resource), preferences);

        generalPresenter = Mockito.mock(AiConfigGeneralPresenter.class);
        Mockito.doAnswer(invocation -> {
            shown.set(invocation.getArgument(0));
            shownDock.set(invocation.getArgument(1));
            return null;
        }).when(generalPresenter).read(Mockito.any(), Mockito.any());
        Mockito.doAnswer(invocation -> {
            final AskStroomAiConfig.Builder builder = invocation.getArgument(0);
            final AskStroomAiConfig config = shown.get();
            builder.modelRef(config.getModelRef())
                    .dockType(shownDock.get().getDockType())
                    .dockLocation(shownDock.get().getDockLocation())
                    .chatSystemPrompt(config.getChatSystemPrompt())
                    .historySummaryPrompt(config.getHistorySummaryPrompt())
                    .showToolCalls(config.isShowToolCalls())
                    .showReasoning(config.isShowReasoning())
                    .enableDebugDetail(config.isEnableDebugDetail())
                    .browserNotifications(config.isBrowserNotifications());
            return null;
        }).when(generalPresenter).write(Mockito.any());
        Mockito.when(generalPresenter.getDockBehaviour()).thenAnswer(invocation -> shownDock.get());
        Mockito.doAnswer(invocation -> {
            fired.add(invocation.getArgument(0));
            return null;
        }).when(generalPresenter).fireEvent(Mockito.any());
    }

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    @Test
    void aUserWhoFollowsTheDefaultsAndChangesNothingKeepsFollowingThem() {
        final AiUserPreferencesTab tab = openedTab();

        assertThat(shown.get().getModelRef()).as("the default model is shown").isEqualTo(MODEL_A);
        assertThat(saved(tab)).as("no settings of the user's own").isNull();
    }

    @Test
    void aChangedPromptIsSavedAsTheUsersOwnFollowingTheDefaultModel() {
        final AiUserPreferencesTab tab = openedTab();
        shown.set(shown.get().copy().chatSystemPrompt("My prompt").build());

        final AskStroomAiConfig saved = saved(tab);

        assertThat(saved).isNotNull();
        assertThat(saved.getChatSystemPrompt()).isEqualTo("My prompt");
        assertThat(saved.getModelRef()).as("the default model is saved as no model").isNull();
        assertThat(saved.getTableAnalysis()).as("table analysis settings apply to everyone").isNull();
    }

    @Test
    void aChangedDockIsSaved() {
        final AiUserPreferencesTab tab = openedTab();
        shownDock.set(new DockBehaviour(DockType.TAB, DockLocation.LEFT));

        final AskStroomAiConfig saved = saved(tab);

        assertThat(saved.getDockType()).isEqualTo(DockType.TAB);
        assertThat(saved.getDockLocation()).isEqualTo(DockLocation.LEFT);
    }

    @Test
    void aUserWithSettingsOfTheirOwnKeepsThemWhenNothingChanges() {
        final AskStroomAiConfig own = AskStroomAiConfig.builder()
                .modelRef(OWN_MODEL)
                .chatSystemPrompt("Own prompt")
                .tableAnalysisConfig(null)
                .build();
        stored.set(stored.get().copy().askStroomAiConfig(own).build());
        final AiUserPreferencesTab tab = openedTab();

        assertThat(shown.get().getModelRef()).isEqualTo(OWN_MODEL);
        assertThat(saved(tab)).isSameAs(own);
    }

    @Test
    void showDefaultsShowsTheDefaultsSoOkSavesNoneOfTheUsersOwnAndCancelPutsBackTheDock() {
        AiSettingsChangeEvent.getType();
        stored.set(stored.get().copy().askStroomAiConfig(AskStroomAiConfig.builder()
                .modelRef(OWN_MODEL)
                .chatSystemPrompt("Own prompt")
                .dockType(DockType.TAB)
                .dockLocation(DockLocation.LEFT)
                .build()).build());
        final AiUserPreferencesTab tab = openedTab();
        final DockBehaviour openedDock = shownDock.get();

        tab.showDefaults(null);

        assertThat(shown.get().getChatSystemPrompt()).isEqualTo(AskStroomAiConfig.DEFAULT_CHAT_SYSTEM_PROMPT);
        assertThat(shown.get().getModelRef()).isEqualTo(MODEL_A);
        assertThat(saved(tab)).as("OK saves no settings of the user's own").isNull();
        Mockito.verify(resource, Mockito.never()).setDefaultAskStroomAIConfig(Mockito.any());

        fired.clear();
        tab.onHide(false);
        final AiSettingsChangeEvent event = (AiSettingsChangeEvent) fired.get(0);
        assertThat(event.getDockBehaviour()).as("Cancel puts back the dock held").isEqualTo(openedDock);
    }

    @Test
    void onceTheUsersOwnSettingsAreClearedTheDefaultsAreShownAndKept() {
        stored.set(stored.get().copy().askStroomAiConfig(AskStroomAiConfig.builder()
                .modelRef(OWN_MODEL)
                .chatSystemPrompt("Own prompt")
                .dockType(DockType.TAB)
                .dockLocation(DockLocation.LEFT)
                .build()).build());
        // So that the tab's events are fired, as they are when the chat listens for them.
        AiSettingsChangeEvent.getType();
        final AiUserPreferencesTab tab = openedTab();
        fired.clear();

        tab.onReset(UserPreferences.builder().build());

        assertThat(shown.get().getChatSystemPrompt()).isEqualTo(AskStroomAiConfig.DEFAULT_CHAT_SYSTEM_PROMPT);
        assertThat(shown.get().getModelRef()).isEqualTo(MODEL_A);
        assertThat(saved(tab)).as("no settings of the user's own").isNull();
        assertThat(fired).as("the chat is told of the settings now held").hasSize(1);

        // Cancelled, the chat keeps the dock now held, not the one shown when the dialog opened.
        fired.clear();
        tab.onHide(false);
        final AiSettingsChangeEvent event = (AiSettingsChangeEvent) fired.get(0);
        assertThat(event.getDockBehaviour()).isEqualTo(shownDock.get());
    }

    @Test
    void setAsDefaultSetsTheSettingsShownButNotTheTimeoutOrTableAnalysis() {
        stored.set(stored.get().copy().askStroomAiConfig(AskStroomAiConfig.builder()
                .modelRef(OWN_MODEL)
                .attachmentDownloadTimeoutMs(1L)
                .build()).build());
        final AiUserPreferencesTab tab = openedTab();
        shown.set(shown.get().copy().historySummaryPrompt("Summary prompt").build());

        final AtomicReference<Boolean> done = new AtomicReference<>(false);
        tab.setAsDefault(null, () -> done.set(true));

        assertThat(done.get()).isTrue();
        final ArgumentCaptor<AskStroomAiConfig> captor = ArgumentCaptor.forClass(AskStroomAiConfig.class);
        Mockito.verify(resource).setDefaultAskStroomAIConfig(captor.capture());
        final AskStroomAiConfig defaults = captor.getValue();
        assertThat(defaults.getModelRef()).isEqualTo(OWN_MODEL);
        assertThat(defaults.getHistorySummaryPrompt()).isEqualTo("Summary prompt");
        assertThat(defaults.getAttachmentDownloadTimeoutMs()).as("not shown on this tab")
                .isEqualTo(DEFAULT_TIMEOUT_MS);
        assertThat(defaults.getTableAnalysis()).as("left as it is").isNull();
        assertThat(fired).as("no offer to switch everyone to the new default model")
                .noneMatch(ConfirmEvent.class::isInstance);
    }

    @Test
    void setAsDefaultBeforeTheSettingsAreReadDoesNothing() {
        final AiUserPreferencesTab tab = new AiUserPreferencesTab(generalPresenter, client);
        final AtomicReference<Boolean> done = new AtomicReference<>(false);

        tab.setAsDefault(null, () -> done.set(true));

        assertThat(done.get()).isFalse();
        Mockito.verify(resource, Mockito.never()).setDefaultAskStroomAIConfig(Mockito.any());
    }

    @Test
    void theTabIsTheStroomAiSection() {
        assertThat(openedTab().getSection()).isEqualTo(UserPreferencesSection.STROOM_AI);
    }

    @Test
    void settingsNotYetReadAreLeftAsTheServerHoldsThem() {
        final AskStroomAiConfig own = AskStroomAiConfig.builder().modelRef(OWN_MODEL).build();
        final AiUserPreferencesTab tab = new AiUserPreferencesTab(generalPresenter, client);
        final UserPreferences.Builder builder = UserPreferences.builder().askStroomAiConfig(own);

        tab.write(builder);

        assertThat(builder.build().getAskStroomAiConfig()).isSameAs(own);
    }

    // --------------------------------------------------------------------------------

    private AiUserPreferencesTab openedTab() {
        final AiUserPreferencesTab tab = new AiUserPreferencesTab(generalPresenter, client);
        tab.read(stored.get());
        return tab;
    }

    // What pressing OK saves for the user.
    private AskStroomAiConfig saved(final AiUserPreferencesTab tab) {
        final UserPreferences.Builder builder = stored.get().copy();
        tab.write(builder);
        return builder.build().getAskStroomAiConfig();
    }
}
