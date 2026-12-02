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

package stroom.config.global.impl;

import stroom.ui.config.shared.UserPreferences;
import stroom.util.shared.UserRef;

import java.util.Optional;
import java.util.function.UnaryOperator;

public interface UserPreferencesDao {

    Optional<UserPreferences> fetchDefault();

    Optional<UserPreferences> fetch(UserRef userRef);

    int update(UserRef userRef,
               UserPreferences userPreferences);

    int updateDefault(UserRef userRef,
                      UserPreferences userPreferences);

    int delete(UserRef userRef);

    /// @param userRef The user.
    /// @return The user's own preferences record, as stored, or empty if they have none.
    Optional<String> fetchJson(UserRef userRef);

    /// @return The default preferences record, as stored, or empty if there is none.
    Optional<String> fetchDefaultJson();

    /// Saves a user's own preferences record, as given.
    ///
    /// @param userRef The user, who is recorded as the last to update it.
    /// @param json    The record.
    /// @return How many records were written.
    int updateJson(UserRef userRef, String json);

    /// Saves the default preferences record, as given.
    ///
    /// @param userRef The user doing it, recorded as the last to update it.
    /// @param json    The record.
    /// @return How many records were written.
    int updateDefaultJson(UserRef userRef, String json);

    /// Changes every user's own preferences record, not the default one.
    ///
    /// @param userRef The user doing it, recorded as the last to update each changed record.
    /// @param change  Given each record as stored, gives it back as it is to be stored; a record given back
    ///                equal is left as it is.
    /// @return How many records were changed.
    int updateAllUsersJson(UserRef userRef, UnaryOperator<String> change);
}
