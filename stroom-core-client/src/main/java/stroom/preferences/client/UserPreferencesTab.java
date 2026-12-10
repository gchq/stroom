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

import stroom.task.client.TaskMonitorFactory;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSection;
import stroom.widget.tab.client.presenter.TabData;

import com.gwtplatform.mvp.client.Layer;

/// A tab that another part of Stroom adds to the User Preferences dialog, for settings of its own that are kept in
/// the user's preferences (e.g. the Stroom AI settings), as one section of them. The dialog's buttons act on the
/// tab's section only: Revert To Default asks the tab to show the defaults, and on OK the dialog clears the user's
/// own values of the section; Apply To All Users clears everyone's own values of it on the server, then the tab is
/// given the preferences as now held; Set As Default asks the tab to make its settings the default, where it keeps
/// its defaults. A new tab is made each time the dialog is opened (see
/// [UserPreferencesTabs]).
public interface UserPreferencesTab {

    /// @return The tab, with its name.
    TabData getTabData();

    /// @return The section of the user's preferences that the tab shows.
    UserPreferencesSection getSection();

    /// @return What the tab shows.
    Layer getLayer();

    /// Puts the focus in the tab, when the dialog opens on it.
    void focus();

    /// Shows the settings as they are held for the user.
    ///
    /// @param userPreferences The user's preferences, as read from the server when the dialog opened.
    void read(UserPreferences userPreferences);

    /// Puts the settings shown into the preferences to save, when the user presses OK.
    ///
    /// @param builder The preferences to save.
    void write(UserPreferences.Builder builder);

    /// Called once the dialog has closed.
    ///
    /// @param ok True if the user pressed OK and the preferences were saved, false if they cancelled.
    void onHide(boolean ok);

    /// Makes the settings shown the defaults for everyone who has not chosen their own, where the tab keeps its
    /// defaults. Only offered to users who may set the defaults, once they have confirmed it. The dialog then clears
    /// the user's own values of the section, as they are now the defaults.
    ///
    /// @param taskMonitorFactory Shows the change in progress.
    /// @param onDone             Called once the defaults are set; not called if they were not.
    void setAsDefault(TaskMonitorFactory taskMonitorFactory, Runnable onDone);

    /// Shows the defaults in place of the user's own settings, for Revert To Default. Nothing is saved until OK,
    /// when the dialog clears the user's own values of the section; Cancel puts back what was shown before.
    ///
    /// @param taskMonitorFactory Shows the defaults being read.
    void showDefaults(TaskMonitorFactory taskMonitorFactory);

    /// Called once the user's own values of the tab's section were cleared on the server, so that they follow the
    /// defaults: shows the settings as now held, and keeps them if the dialog is cancelled.
    ///
    /// @param userPreferences The user's preferences, as the server now holds them.
    void onReset(UserPreferences userPreferences);
}
