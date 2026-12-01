/*
 * Copyright 2021 Crown Copyright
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
import stroom.editor.client.presenter.ChangeCurrentPreferencesEvent;
import stroom.editor.client.presenter.CurrentPreferences;
import stroom.preferences.client.UserPreferencesPresenter.UserPreferencesView;
import stroom.security.client.api.ClientSecurityContext;
import stroom.security.shared.AppPermission;
import stroom.ui.config.shared.Theme;
import stroom.ui.config.shared.ThemeType;
import stroom.ui.config.shared.UserPreferences;
import stroom.widget.popup.client.event.ShowPopupEvent;
import stroom.widget.popup.client.presenter.PopupSize;
import stroom.widget.popup.client.presenter.PopupType;
import stroom.widget.tab.client.presenter.TabBar;
import stroom.widget.tab.client.presenter.TabData;
import stroom.widget.tab.client.presenter.TabDataImpl;

import com.google.gwt.event.shared.HasHandlers;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.HasUiHandlers;
import com.gwtplatform.mvp.client.Layer;
import com.gwtplatform.mvp.client.LayerContainer;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

public final class UserPreferencesPresenter
        extends MyPresenterWidget<UserPreferencesView>
        implements UserPreferencesUiHandlers {

    private static final TabData THEME = new TabDataImpl("Theme");
    private static final TabData EDITOR = new TabDataImpl("Editor");
    private static final TabData DATE_AND_TIME = new TabDataImpl("Date and Time");

    private final UserPreferencesManager userPreferencesManager;
    private final ThemePreferencesPresenter themePreferencesPresenter;
    private final EditorPreferencesPresenter editorPreferencesPresenter;
    private final TimePreferencesPresenter timePreferencesPresenter;
    // Tabs added by other parts of Stroom, for settings of their own (e.g. Stroom AI).
    private final List<UserPreferencesTab> extraTabs;
    private UserPreferences fetchedUserPreferences;
    private TabData selectedTab;

    @Inject
    public UserPreferencesPresenter(
            final EventBus eventBus,
            final UserPreferencesView view,
            final UserPreferencesManager userPreferencesManager,
            final ThemePreferencesPresenter themePreferencesPresenter,
            final EditorPreferencesPresenter editorPreferencesPresenter,
            final TimePreferencesPresenter timePreferencesPresenter,
            final ClientSecurityContext clientSecurityContext,
            final UserPreferencesTabs userPreferencesTabs) {
        super(eventBus, view);
        this.userPreferencesManager = userPreferencesManager;
        this.themePreferencesPresenter = themePreferencesPresenter;
        this.editorPreferencesPresenter = editorPreferencesPresenter;
        this.timePreferencesPresenter = timePreferencesPresenter;
        this.extraTabs = userPreferencesTabs.createTabs();
        view.setUiHandlers(this);
        view.setAsDefaultVisible(clientSecurityContext
                .hasAppPermission(AppPermission.MANAGE_PROPERTIES_PERMISSION));

        addTab(THEME);
        addTab(EDITOR);
        addTab(DATE_AND_TIME);
        for (final UserPreferencesTab extraTab : extraTabs) {
            addTab(extraTab.getTabData());
        }
        view.getTabBar().selectTab(THEME);
        switchTab(THEME);
    }

    private void addTab(final TabData tabData) {
        getView().getTabBar().addTab(tabData);
    }

    @Override
    protected void onBind() {
        registerHandler(getView().getTabBar().addSelectionHandler(e ->
                switchTab(e.getSelectedItem())));
        registerHandler(themePreferencesPresenter.addChangeHandler(this::onChange));
        registerHandler(editorPreferencesPresenter.addChangeHandler(this::onChange));
        registerHandler(timePreferencesPresenter.addChangeHandler(this::onChange));
    }

    private void switchTab(final TabData tabData) {
        selectedTab = tabData;
        getView().getTabBar().selectTab(tabData);
        if (Objects.equals(THEME, tabData)) {
            setLayer(themePreferencesPresenter);
        } else if (Objects.equals(EDITOR, tabData)) {
            setLayer(editorPreferencesPresenter);
        } else if (Objects.equals(DATE_AND_TIME, tabData)) {
            setLayer(timePreferencesPresenter);
        } else {
            final UserPreferencesTab extraTab = getExtraTab(tabData);
            if (extraTab != null) {
                setLayer(extraTab.getLayer());
            }
        }
        // Apply To All Users is only for the settings of a tab that offers it, never the app preferences.
        final UserPreferencesTab extraTab = getExtraTab(tabData);
        getView().setApplyToAllUsersVisible(extraTab != null && extraTab.isApplyToAllUsersAllowed());
    }

    private void setLayer(final Layer layer) {
        getView().getLayerContainer().show(layer);
    }

    // The extra tab shown as this tab, or null if it is one of the dialog's own.
    private UserPreferencesTab getExtraTab(final TabData tabData) {
        for (final UserPreferencesTab extraTab : extraTabs) {
            if (Objects.equals(extraTab.getTabData(), tabData)) {
                return extraTab;
            }
        }
        return null;
    }

    @Override
    public void onChange() {
        final UserPreferences before = userPreferencesManager.getCurrentUserPreferences();
        UserPreferences after = write(before);

        if (!Objects.equals(before.getTheme(), after.getTheme())) {
            // Theme changed
            final ThemeType themeTypeBefore = Theme.getThemeType(before.getTheme());
            final ThemeType themeTypeAfter = Theme.getThemeType(after.getTheme());
            final boolean change = editorPreferencesPresenter.updateTheme(themeTypeBefore, themeTypeAfter);
            if (change) {
                // Update the prefs with the change
                after = write(before);
            }
        }
        userPreferencesManager.setCurrentPreferences(after);

//        GWT.log("theme: " + userPreferencesManager.getCurrentPreferences().getTheme()
//                + ", editorTheme: " + userPreferencesManager.getCurrentPreferences().getEditorTheme());
        triggerThemeChange(userPreferencesManager.getCurrentPreferences());
    }

    private void triggerThemeChange(final CurrentPreferences currentPreferences) {
        final HasHandlers handlers = event -> getEventBus().fireEvent(event);
        ChangeCurrentPreferencesEvent.fire(handlers, currentPreferences);
    }

    @Override
    public void onSetAsDefault() {
        final UserPreferencesTab extraTab = getExtraTab(selectedTab);
        if (extraTab != null) {
            extraTab.setAsDefault(this);
            return;
        }
        ConfirmEvent.fire(this,
                "Are you sure you want to set the current preferences as the defaults for ALL users?" +
                "\nThis will not change individual users' saved preferences.",
                (ok) -> {
                    if (ok) {
                        final UserPreferences before = userPreferencesManager.getCurrentUserPreferences();
                        // Only the app preferences: the Stroom AI settings have defaults of their own.
                        final UserPreferences userPreferences = write(before).copy()
                                .askStroomAiConfig(null)
                                .build();
                        keepingOwnExtraSettings(consumer ->
                                userPreferencesManager.setDefaultUserPreferences(userPreferences, consumer, this));
                    }
                });
    }

    @Override
    public void onRevertToDefault() {
        final UserPreferencesTab extraTab = getExtraTab(selectedTab);
        if (extraTab != null) {
            extraTab.revertToDefault(this);
        } else {
            keepingOwnExtraSettings(consumer ->
                    userPreferencesManager.resetToDefaultUserPreferences(consumer, this));
        }
    }

    @Override
    public void onApplyToAllUsers() {
        final UserPreferencesTab extraTab = getExtraTab(selectedTab);
        if (extraTab != null && extraTab.isApplyToAllUsersAllowed()) {
            extraTab.applyToAllUsers(this);
        }
    }

    // Setting the app preferences as the default, or reverting to the default, removes the user's own preferences
    // record on the server, with their Stroom AI settings in it. Those buttons act on the app preferences only, so
    // the user's own Stroom AI settings, as the server holds them, are put back.
    private void keepingOwnExtraSettings(final Consumer<Consumer<UserPreferences>> resetAction) {
        userPreferencesManager.fetch(held -> resetAction.accept(result -> {
            final AskStroomAiConfig ownAiConfig = held != null
                    ? held.getAskStroomAiConfig()
                    : null;
            if (ownAiConfig != null) {
                final UserPreferences restored = result.copy()
                        .askStroomAiConfig(ownAiConfig)
                        .build();
                userPreferencesManager.update(restored, done -> reset(restored), this);
            } else {
                reset(result);
            }
        }), this);
    }

    private void reset(final UserPreferences userPreferences) {
        fetchedUserPreferences = userPreferences;
        readAppPreferences(userPreferences);
        userPreferencesManager.setCurrentPreferences(userPreferences);
        triggerThemeChange(userPreferencesManager.getCurrentPreferences());
    }

    /// Opens the dialog on its first tab.
    public void show() {
        show(null);
    }

    /// Opens the dialog on the tab of the name given.
    ///
    /// @param tabLabel The name of the tab to show first, e.g. "Stroom AI", or null for the first tab.
    public void show(final String tabLabel) {
        final String caption = "User Preferences";
        final TabData firstTab = findTab(tabLabel);
        switchTab(firstTab);

        userPreferencesManager.fetch(userPreferences -> {
            fetchedUserPreferences = userPreferences;
            read(userPreferences);
            ShowPopupEvent.builder(this)
                    .popupType(PopupType.OK_CANCEL_DIALOG)
                    .popupSize(PopupSize.resizable(533, 588, 533, 588))
                    .caption(caption)
                    .onShow(e -> focus(firstTab))
                    .onHideRequest(e -> {
                        if (e.isOk()) {
                            final UserPreferences before = userPreferencesManager.getCurrentUserPreferences();
                            final UserPreferences newUserPreferences = writeAll(before);
                            userPreferencesManager.setCurrentPreferences(newUserPreferences);
                            if (!Objects.equals(newUserPreferences, fetchedUserPreferences)) {
                                userPreferencesManager.update(newUserPreferences, (result) -> {
                                    e.hide();
                                    onHide(true);
                                }, this);
                            } else {
                                e.hide();
                                onHide(true);
                            }
                        } else {
                            userPreferencesManager.setCurrentPreferences(fetchedUserPreferences);
                            // Ensure screens revert to the old prefs
                            triggerThemeChange(userPreferencesManager.getCurrentPreferences());
                            e.hide();
                            onHide(false);
                        }
                    })
                    .fire();
        }, this);
    }

    private TabData findTab(final String tabLabel) {
        if (tabLabel != null) {
            for (final UserPreferencesTab extraTab : extraTabs) {
                if (tabLabel.equals(extraTab.getTabData().getLabel())) {
                    return extraTab.getTabData();
                }
            }
        }
        return THEME;
    }

    private void focus(final TabData tabData) {
        final UserPreferencesTab extraTab = getExtraTab(tabData);
        if (extraTab != null) {
            extraTab.focus();
        } else {
            themePreferencesPresenter.getView().focus();
        }
    }

    private void onHide(final boolean ok) {
        for (final UserPreferencesTab extraTab : extraTabs) {
            extraTab.onHide(ok);
        }
    }

    private void read(final UserPreferences userPreferences) {
        readAppPreferences(userPreferences);
        for (final UserPreferencesTab extraTab : extraTabs) {
            extraTab.read(userPreferences);
        }
    }

    private void readAppPreferences(final UserPreferences userPreferences) {
        themePreferencesPresenter.read(userPreferences);
        editorPreferencesPresenter.read(userPreferences);
        timePreferencesPresenter.read(userPreferences);
    }

    // The app preferences only, as shown, on top of those given. These are applied as they change, to preview them.
    private UserPreferences write(final UserPreferences userPreferences) {
        final UserPreferences.Builder builder = userPreferences.copy();
        themePreferencesPresenter.write(builder);
        editorPreferencesPresenter.write(builder);
        timePreferencesPresenter.write(builder);
        return builder.build();
    }

    // Everything shown, including the settings of the extra tabs, to save on OK.
    private UserPreferences writeAll(final UserPreferences userPreferences) {
        final UserPreferences.Builder builder = write(userPreferences).copy();
        for (final UserPreferencesTab extraTab : extraTabs) {
            extraTab.write(builder);
        }
        return builder.build();
    }

    public interface UserPreferencesView extends View, HasUiHandlers<UserPreferencesUiHandlers> {

        TabBar getTabBar();

        LayerContainer getLayerContainer();

        void setAsDefaultVisible(boolean visible);

        /// @param visible True to show the Apply To All Users button.
        void setApplyToAllUsersVisible(boolean visible);
    }
}
