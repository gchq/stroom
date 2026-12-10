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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Objects;

/// A request to act on one section of the user preferences, e.g. to set the Theme settings as the default.
@JsonInclude(Include.NON_NULL)
public class UserPreferencesSectionRequest {

    @JsonProperty
    private final UserPreferencesSection section;
    @JsonProperty
    private final UserPreferences userPreferences;

    /// @param section         The section to act on.
    /// @param userPreferences The preferences to take the section's values from, or null where the request takes
    ///                        none (e.g. reverting to the default).
    @JsonCreator
    public UserPreferencesSectionRequest(@JsonProperty("section") final UserPreferencesSection section,
                                         @JsonProperty("userPreferences") final UserPreferences userPreferences) {
        this.section = section;
        this.userPreferences = userPreferences;
    }

    /// @return The section to act on.
    public UserPreferencesSection getSection() {
        return section;
    }

    /// @return The preferences to take the section's values from, or null.
    public UserPreferences getUserPreferences() {
        return userPreferences;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final UserPreferencesSectionRequest that = (UserPreferencesSectionRequest) o;
        return section == that.section && Objects.equals(userPreferences, that.userPreferences);
    }

    @Override
    public int hashCode() {
        return Objects.hash(section, userPreferences);
    }

    @Override
    public String toString() {
        return "UserPreferencesSectionRequest{" +
               "section=" + section +
               ", userPreferences=" + userPreferences +
               '}';
    }
}
