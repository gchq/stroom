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

import stroom.alert.client.event.AlertEvent;
import stroom.alert.client.event.ConfirmEvent;
import stroom.editor.client.presenter.ChangeCurrentPreferencesEvent;
import stroom.editor.client.presenter.CurrentPreferences;
import stroom.preferences.client.UserPreferencesPresenter.UserPreferencesView;
import stroom.security.client.api.ClientSecurityContext;
import stroom.security.shared.AppPermission;
import stroom.ui.config.shared.Theme;
import stroom.ui.config.shared.ThemeType;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSection;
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

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/// The User Preferences dialog. Its buttons act on the tab shown, i.e. one section of the preferences
/// ([UserPreferencesSection]), leaving the other tabs as they are: Revert To Default (everyone) shows the defaults,
/// and on OK the user's own values of it are cleared (Cancel undoes it, as any other change); Set As Default
/// (administrators) makes the values shown the default for everyone who has not chosen their own; and Apply To All
/// Users (administrators) clears everyone's own values of it, once confirmed.
public final class UserPreferencesPresenter
        extends MyPresenterWidget<UserPreferencesView>
        implements UserPreferencesUiHandlers {

    private static final TabData THEME = new TabDataImpl(UserPreferencesSection.THEME.getDisplayName());
    private static final TabData EDITOR = new TabDataImpl(UserPreferencesSection.EDITOR.getDisplayName());
    private static final TabData DATE_AND_TIME = new TabDataImpl(UserPreferencesSection.DATE_AND_TIME.getDisplayName());

    private final UserPreferencesManager userPreferencesManager;
    private final ThemePreferencesPresenter themePreferencesPresenter;
    private final EditorPreferencesPresenter editorPreferencesPresenter;
    private final TimePreferencesPresenter timePreferencesPresenter;
    // Tabs added by other parts of Stroom, for settings of their own (e.g. Stroom AI).
    private final List<UserPreferencesTab> extraTabs;
    // The sections reverted to the default since the dialog opened, whose own values are cleared on OK.
    private final Set<UserPreferencesSection> revertedSections = new LinkedHashSet<>();
    // The user's preferences as the server holds them, put back on Cancel.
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
        // The buttons that change the defaults, or everyone's preferences, are for those who may set the defaults,
        // on every tab.
        final boolean mayChangeDefaults = clientSecurityContext
                .hasAppPermission(AppPermission.MANAGE_PROPERTIES_PERMISSION);
        view.setAsDefaultVisible(mayChangeDefaults);
        view.setApplyToAllUsersVisible(mayChangeDefaults);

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

    // The extra tab that shows the section, or null if it is one of the dialog's own.
    private UserPreferencesTab getExtraTab(final UserPreferencesSection section) {
        for (final UserPreferencesTab extraTab : extraTabs) {
            if (extraTab.getSection() == section) {
                return extraTab;
            }
        }
        return null;
    }

    // The section of the preferences that the tab shows.
    private UserPreferencesSection getSection(final TabData tabData) {
        if (Objects.equals(EDITOR, tabData)) {
            return UserPreferencesSection.EDITOR;
        } else if (Objects.equals(DATE_AND_TIME, tabData)) {
            return UserPreferencesSection.DATE_AND_TIME;
        } else {
            final UserPreferencesTab extraTab = getExtraTab(tabData);
            return extraTab != null
                    ? extraTab.getSection()
                    : UserPreferencesSection.THEME;
        }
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
    public void onRevertToDefault() {
        final UserPreferencesSection section = getSection(selectedTab);
        final UserPreferencesTab extraTab = getExtraTab(section);
        if (extraTab != null) {
            extraTab.showDefaults(this);
            revertedSections.add(section);
        } else {
            userPreferencesManager.fetchDefault(defaults -> {
                readAppSection(section, defaults);
                revertedSections.add(section);
                onChange();
            }, this);
        }
    }

    @Override
    public void onSetAsDefault() {
        final UserPreferencesSection section = getSection(selectedTab);
        final String name = section.getDisplayName();
        ConfirmEvent.fire(this,
                "Make the " + name + " settings shown the default for everyone who hasn't chosen their own? "
                + "The defaults on the other tabs are not changed.",
                ok -> {
                    if (ok) {
                        final UserPreferencesTab extraTab = getExtraTab(selectedTab);
                        if (extraTab != null) {
                            // The tab keeps its defaults elsewhere; the user's own values are now the defaults.
                            extraTab.setAsDefault(this, () -> userPreferencesManager.resetSectionToDefault(
                                    section, result -> onDefaultSet(section, result), this));
                        } else {
                            final UserPreferences shown = write(userPreferencesManager.getCurrentUserPreferences());
                            userPreferencesManager.setSectionAsDefault(section, shown,
                                    result -> onDefaultSet(section, result), this);
                        }
                    }
                });
    }

    @Override
    public void onApplyToAllUsers() {
        final UserPreferencesSection section = getSection(selectedTab);
        final String name = section.getDisplayName();
        ConfirmEvent.fire(this,
                "Reset every user's " + name + " settings to the default? Their own choices for these settings "
                + "are lost. The other tabs' settings are not changed.",
                ok -> {
                    if (ok) {
                        userPreferencesManager.resetSectionForAllUsers(section, count ->
                                userPreferencesManager.fetch(result -> {
                                    onReset(section, result);
                                    AlertEvent.fireInfo(this,
                                            "Reset the " + name + " settings of " + count + " "
                                            + (count == 1
                                                    ? "user"
                                                    : "users")
                                            + " to the default. Users with Stroom open get them when they next "
                                            + "load it.",
                                            null);
                                }, this), this);
                    }
                });
    }

    private void onDefaultSet(final UserPreferencesSection section, final UserPreferences result) {
        onReset(section, result);
        AlertEvent.fireInfo(this, "The " + section.getDisplayName() + " defaults were updated.", null);
    }

    // The user's own values of a section were cleared on the server: show the section as now held, keeping what
    // the other tabs show.
    private void onReset(final UserPreferencesSection section, final UserPreferences result) {
        fetchedUserPreferences = result;
        // The Stroom AI settings in use are those held, as they are only taken from the dialog on OK.
        final UserPreferences current = userPreferencesManager.getCurrentUserPreferences();
        userPreferencesManager.setCurrentPreferences(current.copy()
                .askStroomAiConfig(result.getAskStroomAiConfig())
                .build());
        final UserPreferencesTab extraTab = getExtraTab(section);
        if (extraTab != null) {
            extraTab.onReset(result);
        } else {
            readAppSection(section, result);
        }
        onChange();
    }

    // Shows one of the dialog's own sections as in the preferences given, leaving the other tabs as they are.
    private void readAppSection(final UserPreferencesSection section, final UserPreferences userPreferences) {
        if (section == UserPreferencesSection.THEME) {
            themePreferencesPresenter.read(userPreferences);
        } else if (section == UserPreferencesSection.EDITOR) {
            // The editor themes offered are those of the theme shown, which may not be saved yet.
            final UserPreferences shown = write(userPreferencesManager.getCurrentUserPreferences());
            editorPreferencesPresenter.read(userPreferences.copy().theme(shown.getTheme()).build());
        } else if (section == UserPreferencesSection.DATE_AND_TIME) {
            timePreferencesPresenter.read(userPreferences);
        }
    }

    /// Opens the dialog on its first tab.
    public void show() {
        show(null);
    }

    /// Opens the dialog on the tab of the name given.
    ///
    /// @param tabLabel The name of the tab to show first, e.g. "Stroom AI", or null (or a name no tab has) for the
    ///                 first tab.
    public void show(final String tabLabel) {
        final String caption = "User Preferences";
        final TabData firstTab = findTab(tabLabel);
        switchTab(firstTab);

        revertedSections.clear();
        userPreferencesManager.fetch(userPreferences -> {
            onFetched(userPreferences);
            ShowPopupEvent.builder(this)
                    .popupType(PopupType.OK_CANCEL_DIALOG)
                    .popupSize(PopupSize.resizable(533, 588, 533, 588))
                    .caption(caption)
                    .onShow(e -> focus(firstTab))
                    .onHideRequest(e -> {
                        if (e.isOk()) {
                            ok(e::hide);
                        } else {
                            cancel(e::hide);
                        }
                    })
                    .fire();
        }, this);
    }

    /// Shows the user's preferences as read from the server when the dialog opens.
    ///
    /// @param userPreferences The user's preferences.
    void onFetched(final UserPreferences userPreferences) {
        fetchedUserPreferences = userPreferences;
        read(userPreferences);
    }

    /// Saves the preferences shown, as when the user presses OK.
    ///
    /// @param hide Closes the dialog, once they are saved.
    void ok(final Runnable hide) {
        final UserPreferences before = userPreferencesManager.getCurrentUserPreferences();
        final UserPreferences newUserPreferences = writeAll(before);
        userPreferencesManager.setCurrentPreferences(newUserPreferences);
        save(newUserPreferences, () -> {
            hide.run();
            onHide(true);
        });
    }

    /// Puts back the preferences the server holds, saving nothing, as when the user presses Cancel.
    ///
    /// @param hide Closes the dialog.
    void cancel(final Runnable hide) {
        revertedSections.clear();
        userPreferencesManager.setCurrentPreferences(fetchedUserPreferences);
        // Ensure screens revert to the old prefs
        triggerThemeChange(userPreferencesManager.getCurrentPreferences());
        hide.run();
        onHide(false);
    }

    // Saves the preferences shown on OK: first clearing the user's own values of the sections reverted to the
    // default, so they follow it rather than keep the defaults of the time as their own, then the rest, of which
    // only what differs from what the server then holds is kept as the user's own.
    private void save(final UserPreferences newUserPreferences, final Runnable onSaved) {
        if (!revertedSections.isEmpty()) {
            final UserPreferencesSection section = revertedSections.iterator().next();
            userPreferencesManager.resetSectionToDefault(section, result -> {
                revertedSections.remove(section);
                fetchedUserPreferences = result;
                save(newUserPreferences, onSaved);
            }, this);
        } else if (!Objects.equals(newUserPreferences, fetchedUserPreferences)) {
            userPreferencesManager.update(newUserPreferences, result -> onSaved.run(), this);
        } else {
            onSaved.run();
        }
    }

    private TabData findTab(final String tabLabel) {
        if (tabLabel != null) {
            for (final TabData tabData : List.of(THEME, EDITOR, DATE_AND_TIME)) {
                if (tabLabel.equals(tabData.getLabel())) {
                    return tabData;
                }
            }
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
        themePreferencesPresenter.read(userPreferences);
        editorPreferencesPresenter.read(userPreferences);
        timePreferencesPresenter.read(userPreferences);
        for (final UserPreferencesTab extraTab : extraTabs) {
            extraTab.read(userPreferences);
        }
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
