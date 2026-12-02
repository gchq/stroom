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

package stroom.ui.config.shared;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/// A part of a user's preferences that is shown on one tab of the User Preferences dialog, and that the dialog's
/// Revert To Default, Set As Default and Apply To All Users buttons act on as a whole. Each names the JSON properties
/// of [UserPreferences] it holds; every property belongs to exactly one section.
public enum UserPreferencesSection {

    THEME("Theme",
            "theme",
            "density",
            "font",
            "fontSize",
            "enableTransparency",
            "hideConditionalStyles"),
    EDITOR("Editor",
            "editorTheme",
            "editorKeyBindings",
            "editorLiveAutoCompletion"),
    DATE_AND_TIME("Date and Time",
            "dateTimePattern",
            "timeZone"),
    /// The user's own Stroom AI settings. Their defaults are not kept in the default preferences but in the
    /// Stroom AI configuration, so this section is never set as a default here.
    STROOM_AI("Stroom AI",
            "askStroomAiConfig");

    private final String displayName;
    private final List<String> propertyNames;

    UserPreferencesSection(final String displayName, final String... propertyNames) {
        this.displayName = displayName;
        this.propertyNames = Collections.unmodifiableList(Arrays.asList(propertyNames));
    }

    /// @return The name of the section, as its tab is named, e.g. "Date and Time".
    public String getDisplayName() {
        return displayName;
    }

    /// @return The JSON property names of [UserPreferences] that this section holds.
    public List<String> getPropertyNames() {
        return propertyNames;
    }

    /// @return True if the defaults of this section are kept in the default preferences.
    public boolean hasDefaultsInPreferences() {
        return this != STROOM_AI;
    }
}
