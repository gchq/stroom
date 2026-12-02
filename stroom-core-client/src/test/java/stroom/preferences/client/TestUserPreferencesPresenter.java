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
import stroom.alert.client.event.AlertEvent;
import stroom.alert.client.event.ConfirmEvent;
import stroom.editor.client.presenter.CurrentPreferences;
import stroom.preferences.client.UserPreferencesPresenter.UserPreferencesView;
import stroom.security.client.api.ClientSecurityContext;
import stroom.security.shared.AppPermission;
import stroom.task.client.TaskMonitorFactory;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSection;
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
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/// The User Preferences dialog's buttons act on the tab shown, i.e. one section of the preferences, leaving the
/// other tabs as they are. Revert To Default is for everyone, shows the defaults and clears the user's own values of
/// the section only on OK; Set As Default and Apply To All Users, on every tab, are for those who may set the
/// defaults, and ask first.
class TestUserPreferencesPresenter {

    private static final String EXTRA_TAB_NAME = "Stroom AI";
    private static final AskStroomAiConfig OWN_AI = AskStroomAiConfig.builder().chatSystemPrompt("Own").build();
    private static final UserPreferences OPENED = UserPreferences.builder()
            .dateTimePattern("MM")
            .askStroomAiConfig(OWN_AI)
            .build();

    private final List<GwtEvent<?>> fired = new ArrayList<>();
    private final AtomicReference<UserPreferences> current = new AtomicReference<>();
    private UserPreferencesView view;
    private UserPreferencesManager userPreferencesManager;
    private ThemePreferencesPresenter themePresenter;
    private EditorPreferencesPresenter editorPresenter;
    private TimePreferencesPresenter timePresenter;
    private UserPreferencesTab extraTab;

    @BeforeEach
    void setUp() {
        GWTMockUtilities.disarm();
        view = Mockito.mock(UserPreferencesView.class);
        Mockito.when(view.getTabBar()).thenReturn(Mockito.mock(TabBar.class));
        Mockito.when(view.getLayerContainer()).thenReturn(Mockito.mock(LayerContainer.class));
        userPreferencesManager = Mockito.mock(UserPreferencesManager.class);
        Mockito.when(userPreferencesManager.getCurrentPreferences()).thenReturn(Mockito.mock(CurrentPreferences.class));
        current.set(UserPreferences.builder().askStroomAiConfig(OWN_AI).build());
        Mockito.when(userPreferencesManager.getCurrentUserPreferences()).thenAnswer(invocation -> current.get());
        Mockito.doAnswer(invocation -> {
            current.set(invocation.getArgument(0));
            return null;
        }).when(userPreferencesManager).setCurrentPreferences(Mockito.any());
        themePresenter = Mockito.mock(ThemePreferencesPresenter.class);
        editorPresenter = Mockito.mock(EditorPreferencesPresenter.class);
        timePresenter = Mockito.mock(TimePreferencesPresenter.class);
        extraTab = Mockito.mock(UserPreferencesTab.class);
        final TabData tabData = new TabDataImpl(EXTRA_TAB_NAME);
        Mockito.when(extraTab.getTabData()).thenReturn(tabData);
        Mockito.when(extraTab.getSection()).thenReturn(UserPreferencesSection.STROOM_AI);
    }

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    @Test
    void anAdministratorHasEveryButtonOnEveryTab() {
        final UserPreferencesPresenter presenter = presenter(true);
        presenter.show(EXTRA_TAB_NAME);
        presenter.show("Date and Time");

        Mockito.verify(view).setAsDefaultVisible(true);
        Mockito.verify(view).setApplyToAllUsersVisible(true);
        Mockito.verify(view, Mockito.never()).setAsDefaultVisible(false);
        Mockito.verify(view, Mockito.never()).setApplyToAllUsersVisible(false);
    }

    @Test
    void aUserWhoMayNotSetTheDefaultsHasOnlyRevertToDefault() {
        final UserPreferencesPresenter presenter = presenter(false);
        presenter.show(EXTRA_TAB_NAME);

        Mockito.verify(view).setAsDefaultVisible(false);
        Mockito.verify(view).setApplyToAllUsersVisible(false);
        Mockito.verify(view, Mockito.never()).setAsDefaultVisible(true);
        Mockito.verify(view, Mockito.never()).setApplyToAllUsersVisible(true);
    }

    @Test
    void theButtonsAreRevertThenSetAsDefaultThenApplyToAllUsers() throws IOException {
        final String uiXml;
        try (final InputStream inputStream = UserPreferencesViewImpl.class.getResourceAsStream(
                "UserPreferencesViewImpl.ui.xml")) {
            assertThat(inputStream).isNotNull();
            uiXml = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }

        final int revert = uiXml.indexOf("ui:field=\"revertToDefault\"");
        final int setAsDefault = uiXml.indexOf("ui:field=\"setAsDefault\"");
        final int applyToAllUsers = uiXml.indexOf("ui:field=\"applyToAllUsers\"");
        assertThat(revert).isNotNegative();
        assertThat(setAsDefault).isGreaterThan(revert);
        assertThat(applyToAllUsers).isGreaterThan(setAsDefault);
        assertThat(uiXml).contains("text=\"Apply To All Users\"").doesNotContain("Apply To All Users...");
    }

    @Test
    void revertToDefaultShowsTheDefaultsOfTheSectionShownAndSavesNothingYet() {
        final UserPreferences defaults = UserPreferences.builder().dateTimePattern("yyyy").build();
        answerFetchDefault(defaults);
        final UserPreferencesPresenter presenter = presenter(false);
        presenter.show("Date and Time");
        presenter.onFetched(OPENED);
        Mockito.clearInvocations(themePresenter, editorPresenter, timePresenter);

        presenter.onRevertToDefault();

        Mockito.verify(timePresenter).read(defaults);
        Mockito.verify(themePresenter, Mockito.never()).read(Mockito.any());
        Mockito.verify(editorPresenter, Mockito.never()).read(Mockito.any());
        Mockito.verify(extraTab, Mockito.never()).showDefaults(Mockito.any());
        assertThat(fired).as("no confirmation").noneMatch(ConfirmEvent.class::isInstance);
        verifyNothingSaved();
    }

    @Test
    void revertToDefaultThenCancelSavesNothing() {
        answerFetchDefault(UserPreferences.builder().dateTimePattern("yyyy").build());
        final UserPreferencesPresenter presenter = presenter(false);
        presenter.show("Date and Time");
        presenter.onFetched(OPENED);
        presenter.onRevertToDefault();
        final AtomicReference<Boolean> hidden = new AtomicReference<>(false);

        presenter.cancel(() -> hidden.set(true));

        assertThat(hidden.get()).isTrue();
        verifyNothingSaved();
        assertThat(current.get()).as("the preferences held are put back").isSameAs(OPENED);
        Mockito.verify(extraTab).onHide(false);
    }

    @Test
    void revertToDefaultThenOkClearsOnlyThatSectionThenSavesTheRest() {
        answerFetchDefault(UserPreferences.builder().dateTimePattern("yyyy").build());
        final UserPreferences cleared = UserPreferences.builder().dateTimePattern("yyyy").build();
        answerResetSection(cleared);
        final UserPreferencesPresenter presenter = presenter(false);
        presenter.show("Date and Time");
        presenter.onFetched(OPENED);
        presenter.onRevertToDefault();
        final AtomicReference<Boolean> hidden = new AtomicReference<>(false);

        presenter.ok(() -> hidden.set(true));

        final InOrder inOrder = Mockito.inOrder(userPreferencesManager);
        inOrder.verify(userPreferencesManager).resetSectionToDefault(
                Mockito.eq(UserPreferencesSection.DATE_AND_TIME), Mockito.any(), Mockito.any());
        inOrder.verify(userPreferencesManager).update(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(userPreferencesManager, Mockito.times(1)).resetSectionToDefault(
                Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(userPreferencesManager, Mockito.never()).resetSectionForAllUsers(
                Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(userPreferencesManager, Mockito.never()).setSectionAsDefault(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void okWithNothingRevertedClearsNoSection() {
        final UserPreferencesPresenter presenter = presenter(false);
        presenter.onFetched(OPENED);

        presenter.ok(() -> {
        });

        Mockito.verify(userPreferencesManager, Mockito.never()).resetSectionToDefault(
                Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void aRevertCancelledIsNotClearedOnTheNextOk() {
        answerFetchDefault(UserPreferences.builder().build());
        final UserPreferencesPresenter presenter = presenter(false);
        presenter.onFetched(OPENED);
        presenter.onRevertToDefault();
        presenter.cancel(() -> {
        });

        presenter.onFetched(OPENED);
        presenter.ok(() -> {
        });

        Mockito.verify(userPreferencesManager, Mockito.never()).resetSectionToDefault(
                Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void revertToDefaultOnAnExtraTabShowsItsDefaultsAndClearsItsSectionOnOk() {
        answerResetSection(UserPreferences.builder().build());
        final UserPreferencesPresenter presenter = presenter(false);
        presenter.show(EXTRA_TAB_NAME);
        presenter.onFetched(OPENED);

        presenter.onRevertToDefault();

        Mockito.verify(extraTab).showDefaults(Mockito.any(TaskMonitorFactory.class));
        Mockito.verify(userPreferencesManager, Mockito.never()).fetchDefault(Mockito.any(), Mockito.any());
        verifyNothingSaved();
        assertThat(current.get().getAskStroomAiConfig()).as("the AI settings in use are kept until OK")
                .isSameAs(OWN_AI);

        presenter.ok(() -> {
        });

        Mockito.verify(userPreferencesManager).resetSectionToDefault(
                Mockito.eq(UserPreferencesSection.STROOM_AI), Mockito.any(), Mockito.any());
    }

    @Test
    void setAsDefaultAsksFirstThenSetsTheSectionShown() {
        final UserPreferences result = UserPreferences.builder().build();
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<UserPreferences>>getArgument(2).accept(result);
            return null;
        }).when(userPreferencesManager).setSectionAsDefault(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any());
        final UserPreferencesPresenter presenter = presenter(true);
        presenter.show("Editor");

        presenter.onSetAsDefault();
        Mockito.verify(userPreferencesManager, Mockito.never()).setSectionAsDefault(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        final ConfirmEvent confirm = lastConfirm();
        assertThat(message(confirm))
                .startsWith("Make the Editor settings shown the default for everyone who hasn't chosen their own?");
        confirm.getCallback().onResult(true);

        Mockito.verify(userPreferencesManager).setSectionAsDefault(
                Mockito.eq(UserPreferencesSection.EDITOR), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(editorPresenter, Mockito.atLeastOnce()).read(Mockito.any());
        Mockito.verify(extraTab, Mockito.never()).setAsDefault(Mockito.any(), Mockito.any());
        assertThat(fired).anyMatch(AlertEvent.class::isInstance);
    }

    @Test
    void setAsDefaultCancelledChangesNothing() {
        final UserPreferencesPresenter presenter = presenter(true);

        presenter.onSetAsDefault();
        lastConfirm().getCallback().onResult(false);

        Mockito.verify(userPreferencesManager, Mockito.never()).setSectionAsDefault(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void setAsDefaultOnAnExtraTabSetsItsDefaultsThenClearsTheUsersOwn() {
        final UserPreferences result = UserPreferences.builder().build();
        answerResetSection(result);
        Mockito.doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(extraTab).setAsDefault(Mockito.any(), Mockito.any());
        final UserPreferencesPresenter presenter = presenter(true);
        presenter.show(EXTRA_TAB_NAME);

        presenter.onSetAsDefault();
        Mockito.verify(extraTab, Mockito.never()).setAsDefault(Mockito.any(), Mockito.any());
        assertThat(message(lastConfirm())).contains("Stroom AI settings shown");
        lastConfirm().getCallback().onResult(true);

        Mockito.verify(extraTab).setAsDefault(Mockito.any(TaskMonitorFactory.class), Mockito.any());
        Mockito.verify(userPreferencesManager).resetSectionToDefault(
                Mockito.eq(UserPreferencesSection.STROOM_AI), Mockito.any(), Mockito.any());
        Mockito.verify(extraTab).onReset(result);
        Mockito.verify(userPreferencesManager, Mockito.never()).setSectionAsDefault(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void applyToAllUsersAsksFirstWithClearWording() {
        final UserPreferences result = UserPreferences.builder().build();
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<Integer>>getArgument(1).accept(3);
            return null;
        }).when(userPreferencesManager).resetSectionForAllUsers(Mockito.any(), Mockito.any(), Mockito.any());
        final UserPreferencesPresenter presenter = presenter(true);
        presenter.show("Theme");
        // After the dialog is shown, as the popup can't be made outside a browser.
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<UserPreferences>>getArgument(0).accept(result);
            return null;
        }).when(userPreferencesManager).fetch(Mockito.any(), Mockito.any());

        presenter.onApplyToAllUsers();
        Mockito.verify(userPreferencesManager, Mockito.never()).resetSectionForAllUsers(
                Mockito.any(), Mockito.any(), Mockito.any());
        final ConfirmEvent confirm = lastConfirm();
        assertThat(message(confirm))
                .startsWith("Reset every user's Theme settings to the default? Their own choices for these settings "
                            + "are lost.");
        confirm.getCallback().onResult(true);

        Mockito.verify(userPreferencesManager).resetSectionForAllUsers(
                Mockito.eq(UserPreferencesSection.THEME), Mockito.any(), Mockito.any());
        Mockito.verify(themePresenter).read(result);
        Mockito.verify(editorPresenter, Mockito.never()).read(result);
        assertThat(fired).anyMatch(AlertEvent.class::isInstance);
    }

    @Test
    void applyToAllUsersOnAnExtraTabResetsItsSection() {
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<Integer>>getArgument(1).accept(1);
            return null;
        }).when(userPreferencesManager).resetSectionForAllUsers(Mockito.any(), Mockito.any(), Mockito.any());
        final UserPreferencesPresenter presenter = presenter(true);
        presenter.show(EXTRA_TAB_NAME);

        presenter.onApplyToAllUsers();
        assertThat(message(lastConfirm())).startsWith("Reset every user's Stroom AI settings");
        lastConfirm().getCallback().onResult(true);

        Mockito.verify(userPreferencesManager).resetSectionForAllUsers(
                Mockito.eq(UserPreferencesSection.STROOM_AI), Mockito.any(), Mockito.any());
    }

    @Test
    void applyToAllUsersCancelledChangesNothing() {
        final UserPreferencesPresenter presenter = presenter(true);

        presenter.onApplyToAllUsers();
        lastConfirm().getCallback().onResult(false);

        Mockito.verify(userPreferencesManager, Mockito.never()).resetSectionForAllUsers(
                Mockito.any(), Mockito.any(), Mockito.any());
    }

    // --------------------------------------------------------------------------------

    private UserPreferencesPresenter presenter(final boolean mayChangeDefaults) {
        final EventBus eventBus = Mockito.mock(EventBus.class);
        Mockito.doAnswer(invocation -> {
            fired.add(invocation.getArgument(0));
            return null;
        }).when(eventBus).fireEventFromSource(Mockito.any(), Mockito.any());
        final ClientSecurityContext securityContext = Mockito.mock(ClientSecurityContext.class);
        Mockito.when(securityContext.hasAppPermission(AppPermission.MANAGE_PROPERTIES_PERMISSION))
                .thenReturn(mayChangeDefaults);
        final UserPreferencesTabs tabs = new UserPreferencesTabs();
        tabs.register(() -> extraTab);
        return new UserPreferencesPresenter(
                eventBus,
                view,
                userPreferencesManager,
                themePresenter,
                editorPresenter,
                timePresenter,
                securityContext,
                tabs);
    }

    private void answerFetchDefault(final UserPreferences defaults) {
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<UserPreferences>>getArgument(0).accept(defaults);
            return null;
        }).when(userPreferencesManager).fetchDefault(Mockito.any(), Mockito.any());
    }

    private void verifyNothingSaved() {
        Mockito.verify(userPreferencesManager, Mockito.never()).resetSectionToDefault(
                Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(userPreferencesManager, Mockito.never()).update(Mockito.any(), Mockito.any(), Mockito.any());
    }

    private void answerResetSection(final UserPreferences result) {
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<UserPreferences>>getArgument(1).accept(result);
            return null;
        }).when(userPreferencesManager).resetSectionToDefault(Mockito.any(), Mockito.any(), Mockito.any());
    }

    // The confirmation's text, as the user reads it.
    private static String message(final ConfirmEvent confirm) {
        return confirm.getMessage().asString().replace("&#39;", "'");
    }

    private ConfirmEvent lastConfirm() {
        ConfirmEvent confirm = null;
        for (final GwtEvent<?> event : fired) {
            if (event instanceof final ConfirmEvent confirmEvent) {
                confirm = confirmEvent;
            }
        }
        assertThat(confirm).as("a confirmation was asked").isNotNull();
        return confirm;
    }
}
