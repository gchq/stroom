/*
 * Copyright 2024 Crown Copyright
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

import stroom.util.shared.UserRef;

public interface UserPreferencesService {

    UserPreferences fetchDefault();

    /// @return The current user's preferences: for each one, their own value, else the default, else the built-in
    /// one. The Stroom AI settings are the user's own only, as their defaults are kept elsewhere.
    UserPreferences fetch();

    /**
     * Delete the user preferences for a user.
     */
    boolean delete(final UserRef userRef);
}
