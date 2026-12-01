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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.inject.Singleton;

/// The extra tabs of the User Preferences dialog. A part of Stroom that has settings of its own in the user's
/// preferences registers a tab here when it starts, so the dialog needs to know nothing of it, and an application
/// without that part (e.g. the stand-alone dashboard) shows no such tab.
@Singleton
public class UserPreferencesTabs {

    private final List<Supplier<UserPreferencesTab>> tabFactories = new ArrayList<>();

    /// Adds a tab to the dialog, after the dialog's own tabs and any added before it.
    ///
    /// @param tabFactory Makes the tab, each time the dialog is opened.
    public void register(final Supplier<UserPreferencesTab> tabFactory) {
        tabFactories.add(tabFactory);
    }

    /// @return New instances of the registered tabs, in the order they were registered.
    public List<UserPreferencesTab> createTabs() {
        final List<UserPreferencesTab> tabs = new ArrayList<>();
        for (final Supplier<UserPreferencesTab> tabFactory : tabFactories) {
            tabs.add(tabFactory.get());
        }
        return tabs;
    }
}
