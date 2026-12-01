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

package stroom.preferences.client;

import stroom.ai.shared.AskStroomAiConfig;
import stroom.alert.client.event.ConfirmEvent;
import stroom.editor.client.presenter.CurrentPreferences;
import stroom.preferences.client.UserPreferencesPresenter.UserPreferencesView;
import stroom.security.client.api.ClientSecurityContext;
import stroom.security.shared.AppPermission;
import stroom.task.client.TaskMonitorFactory;
import stroom.ui.config.shared.UserPreferences;
import stroom.widget.tab.client.presenter.TabBar;
import stroom.widget.tab.client.presenter.TabData;
import stroom.widget.tab.client.presenter.TabDataImpl;

import com.google.gwt.event.shared.GwtEvent;
import com.google.gwt.junit.GWTMockUtilities;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.LayerContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/// The User Preferences dialog's buttons act on the tab shown: on an extra tab (e.g. Stroom AI) on its settings
/// only, and on the dialog's own tabs on the app preferences only.
class TestUserPreferencesPresenter {

    private static final String EXTRA_TAB_NAME = "Stroom AI";

    private final List<GwtEvent<?>> fired = new ArrayList<>();
    private UserPreferencesView view;
    private UserPreferencesManager userPreferencesManager;
    private UserPreferencesTab extraTab;

    @BeforeEach
    void setUp() {
        GWTMockUtilities.disarm();
        view = Mockito.mock(UserPreferencesView.class);
        Mockito.when(view.getTabBar()).thenReturn(Mockito.mock(TabBar.class));
        Mockito.when(view.getLayerContainer()).thenReturn(Mockito.mock(LayerContainer.class));
        userPreferencesManager = Mockito.mock(UserPreferencesManager.class);
        Mockito.when(userPreferencesManager.getCurrentPreferences()).thenReturn(Mockito.mock(CurrentPreferences.class));
        extraTab = Mockito.mock(UserPreferencesTab.class);
        final TabData tabData = new TabDataImpl(EXTRA_TAB_NAME);
        Mockito.when(extraTab.getTabData()).thenReturn(tabData);
        Mockito.when(extraTab.isApplyToAllUsersAllowed()).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    @Test
    void theExtraTabsButtonsActOnItsSettings() {
        final UserPreferencesPresenter presenter = presenter();
        presenter.show(EXTRA_TAB_NAME);

        presenter.onSetAsDefault();
        presenter.onRevertToDefault();
        presenter.onApplyToAllUsers();

        Mockito.verify(extraTab).setAsDefault(Mockito.any(TaskMonitorFactory.class));
        Mockito.verify(extraTab).revertToDefault(Mockito.any(TaskMonitorFactory.class));
        Mockito.verify(extraTab).applyToAllUsers(Mockito.any(TaskMonitorFactory.class));
        Mockito.verify(userPreferencesManager, Mockito.never())
                .resetToDefaultUserPreferences(Mockito.any(), Mockito.any());
        assertThat(fired).as("no confirmation for the app preferences").isEmpty();
    }

    @Test
    void applyToAllUsersIsShownOnlyOnATabThatAllowsIt() {
        final UserPreferencesPresenter presenter = presenter();
        Mockito.verify(view).setApplyToAllUsersVisible(false);

        presenter.show(EXTRA_TAB_NAME);
        Mockito.verify(view).setApplyToAllUsersVisible(true);

        Mockito.when(extraTab.isApplyToAllUsersAllowed()).thenReturn(false);
        presenter.show(EXTRA_TAB_NAME);
        Mockito.verify(view, Mockito.times(2)).setApplyToAllUsersVisible(false);
    }

    @Test
    void applyToAllUsersDoesNothingOnTheAppTabs() {
        final UserPreferencesPresenter presenter = presenter();

        presenter.onApplyToAllUsers();

        Mockito.verify(extraTab, Mockito.never()).applyToAllUsers(Mockito.any());
    }

    @Test
    void revertToDefaultOnAnAppTabKeepsTheUsersOwnAiSettings() {
        final AskStroomAiConfig ownAiConfig = AskStroomAiConfig.builder().chatSystemPrompt("Own prompt").build();
        final UserPreferences held = UserPreferences.builder()
                .theme("Dark")
                .askStroomAiConfig(ownAiConfig)
                .build();
        final UserPreferences defaults = UserPreferences.builder().theme("Light").build();
        answerFetch(held);
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<UserPreferences>>getArgument(0).accept(defaults);
            return null;
        }).when(userPreferencesManager).resetToDefaultUserPreferences(Mockito.any(), Mockito.any());
        final UserPreferencesPresenter presenter = presenter();

        presenter.onRevertToDefault();

        final ArgumentCaptor<UserPreferences> captor = ArgumentCaptor.forClass(UserPreferences.class);
        Mockito.verify(userPreferencesManager).update(captor.capture(), Mockito.any(), Mockito.any());
        assertThat(captor.getValue().getTheme()).isEqualTo("Light");
        assertThat(captor.getValue().getAskStroomAiConfig()).isSameAs(ownAiConfig);
        Mockito.verify(extraTab, Mockito.never()).revertToDefault(Mockito.any());
        Mockito.verify(extraTab, Mockito.never()).read(Mockito.any());
    }

    @Test
    void revertToDefaultOnAnAppTabSavesNothingMoreForAUserWithNoAiSettings() {
        answerFetch(UserPreferences.builder().build());
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<UserPreferences>>getArgument(0).accept(UserPreferences.builder().build());
            return null;
        }).when(userPreferencesManager).resetToDefaultUserPreferences(Mockito.any(), Mockito.any());
        final UserPreferencesPresenter presenter = presenter();

        presenter.onRevertToDefault();

        Mockito.verify(userPreferencesManager, Mockito.never()).update(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(userPreferencesManager).setCurrentPreferences(Mockito.any());
    }

    @Test
    void setAsDefaultOnAnAppTabSetsTheAppPreferencesOnlyAndKeepsTheUsersOwnAiSettings() {
        final AskStroomAiConfig ownAiConfig = AskStroomAiConfig.builder().chatSystemPrompt("Own prompt").build();
        final UserPreferences held = UserPreferences.builder().askStroomAiConfig(ownAiConfig).build();
        answerFetch(held);
        Mockito.when(userPreferencesManager.getCurrentUserPreferences()).thenReturn(held);
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<UserPreferences>>getArgument(1).accept(invocation.getArgument(0));
            return null;
        }).when(userPreferencesManager).setDefaultUserPreferences(Mockito.any(), Mockito.any(), Mockito.any());
        final UserPreferencesPresenter presenter = presenter();

        presenter.onSetAsDefault();
        final ConfirmEvent confirm = (ConfirmEvent) fired.get(0);
        confirm.getCallback().onResult(true);

        final ArgumentCaptor<UserPreferences> defaults = ArgumentCaptor.forClass(UserPreferences.class);
        Mockito.verify(userPreferencesManager).setDefaultUserPreferences(defaults.capture(), Mockito.any(),
                Mockito.any());
        assertThat(defaults.getValue().getAskStroomAiConfig()).as("the AI settings have defaults of their own")
                .isNull();
        final ArgumentCaptor<UserPreferences> restored = ArgumentCaptor.forClass(UserPreferences.class);
        Mockito.verify(userPreferencesManager).update(restored.capture(), Mockito.any(), Mockito.any());
        assertThat(restored.getValue().getAskStroomAiConfig()).isSameAs(ownAiConfig);
        Mockito.verify(extraTab, Mockito.never()).setAsDefault(Mockito.any());
    }

    // --------------------------------------------------------------------------------

    private UserPreferencesPresenter presenter() {
        final EventBus eventBus = Mockito.mock(EventBus.class);
        Mockito.doAnswer(invocation -> {
            fired.add(invocation.getArgument(0));
            return null;
        }).when(eventBus).fireEventFromSource(Mockito.any(), Mockito.any());
        final ClientSecurityContext securityContext = Mockito.mock(ClientSecurityContext.class);
        Mockito.when(securityContext.hasAppPermission(AppPermission.MANAGE_PROPERTIES_PERMISSION)).thenReturn(true);
        final UserPreferencesTabs tabs = new UserPreferencesTabs();
        tabs.register(() -> extraTab);
        return new UserPreferencesPresenter(
                eventBus,
                view,
                userPreferencesManager,
                Mockito.mock(ThemePreferencesPresenter.class),
                Mockito.mock(EditorPreferencesPresenter.class),
                Mockito.mock(TimePreferencesPresenter.class),
                securityContext,
                tabs);
    }

    private void answerFetch(final UserPreferences held) {
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<UserPreferences>>getArgument(0).accept(held);
            return null;
        }).when(userPreferencesManager).fetch(Mockito.any(), Mockito.any());
    }
}
