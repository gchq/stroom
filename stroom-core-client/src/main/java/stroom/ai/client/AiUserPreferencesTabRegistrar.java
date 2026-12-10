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

import stroom.preferences.client.UserPreferencesTabs;

import com.google.inject.Inject;
import com.google.inject.Provider;

/// Adds the Stroom AI tab to the User Preferences dialog, when Stroom starts.
public class AiUserPreferencesTabRegistrar {

    /// @param userPreferencesTabs The extra tabs of the User Preferences dialog.
    /// @param tabProvider         Makes the Stroom AI tab.
    @Inject
    public AiUserPreferencesTabRegistrar(final UserPreferencesTabs userPreferencesTabs,
                                         final Provider<AiUserPreferencesTab> tabProvider) {
        userPreferencesTabs.register(tabProvider::get);
    }
}
