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

import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSection;
import stroom.ui.config.shared.UserPreferencesService;
import stroom.util.shared.PermissionException;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import tools.jackson.databind.node.ObjectNode;

import java.util.Objects;

/// The user preferences: each user's own record and the default one, read property by property (see
/// [UserPreferencesJson]), so that a section of them (a tab of the User Preferences dialog) can be set as the
/// default, or reset to it, without changing the others.
public class UserPreferencesServiceImpl implements UserPreferencesService {

    private static final String DEFAULT_OWNER = "default";

    private final UserPreferencesDao userPreferencesDao;
    private final SecurityContext securityContext;

    @Inject
    public UserPreferencesServiceImpl(final UserPreferencesDao userPreferencesDao,
                                      final SecurityContext securityContext) {
        this.userPreferencesDao = userPreferencesDao;
        this.securityContext = securityContext;
    }

    @Override
    public UserPreferences fetchDefault() {
        return UserPreferencesJson.toPreferences(
                UserPreferencesJson.effective(fetchDefaultNode(), null),
                DEFAULT_OWNER);
    }

    @Override
    public boolean delete(final UserRef userRef) {
        // A user can't delete their own user preferences
        return securityContext.secureResult(() -> {
            if (securityContext.hasAppPermission(AppPermission.MANAGE_USERS_PERMISSION)
                || securityContext.isCurrentUser(userRef)) {

                return userPreferencesDao.delete(userRef) > 0;
            } else {
                throw new PermissionException(securityContext.getUserRef(),
                        "You must be the owner of the user preferences to delete them, or hold "
                        + AppPermission.MANAGE_USERS_PERMISSION.getDisplayValue() + " permission");
            }
        });
    }

    @Override
    public UserPreferences fetch() {
        return securityContext.secureResult(() -> fetch(securityContext.getUserRef()));
    }

    /// Saves the current user's preferences. Only the values that differ from their preferences as held are kept
    /// as their own; the others keep following the default.
    ///
    /// @param userPreferences The preferences, as the user saved them.
    /// @return How many records were written.
    public int update(final UserPreferences userPreferences) {
        Objects.requireNonNull(userPreferences, "userPreferences");
        return securityContext.secureResult(() -> {
            final UserRef userRef = securityContext.getUserRef();
            final ObjectNode own = fetchOwnNode(userRef);
            final ObjectNode before = UserPreferencesJson.effective(fetchDefaultNode(), own);
            final ObjectNode after = UserPreferencesJson.ownAfterUpdate(
                    own, before, UserPreferencesJson.toNode(userPreferences));
            return userPreferencesDao.updateJson(userRef, UserPreferencesJson.write(after));
        });
    }

    /// Removes the current user's own preferences, so that they follow the default in everything.
    ///
    /// @return True if they had preferences of their own.
    public boolean delete() {
        return delete(securityContext.getUserRef());
    }

    /// Makes the preferences given the default for everyone, in every section but the Stroom AI one, and removes
    /// the current user's own preferences. Needs the Manage Properties permission.
    ///
    /// @param userPreferences The new default preferences.
    /// @return The preferences given.
    public UserPreferences setDefaultUserPreferences(final UserPreferences userPreferences) {
        return securityContext.secureResult(AppPermission.MANAGE_PROPERTIES_PERMISSION, () -> {
            // Special userUuid for the default prefs
            final UserRef loggedInUserRef = securityContext.getUserRef();
            // The Stroom AI settings have defaults of their own, so a user's are never made the default.
            final ObjectNode defaults = UserPreferencesJson.withoutSection(
                    UserPreferencesJson.toNode(userPreferences), UserPreferencesSection.STROOM_AI);
            userPreferencesDao.updateDefaultJson(loggedInUserRef, UserPreferencesJson.write(defaults));
            // The user has made the default prefs match their own, so there is no point in
            // them having a prefs record as it is the same as the default.
            userPreferencesDao.delete(loggedInUserRef);
            return userPreferences;
        });
    }

    /// Makes the values of one section of the preferences given the default for everyone who has not chosen their
    /// own, leaving the other sections' defaults as they are, and clears the current user's own values of that
    /// section, as they are now the default. Needs the Manage Properties permission.
    ///
    /// @param section         The section; not [UserPreferencesSection#STROOM_AI], whose defaults are kept in
    ///                        the Stroom AI configuration.
    /// @param userPreferences The preferences to take the section's values from.
    /// @return The current user's preferences afterwards.
    public UserPreferences setSectionAsDefault(final UserPreferencesSection section,
                                               final UserPreferences userPreferences) {
        Objects.requireNonNull(section, "section");
        Objects.requireNonNull(userPreferences, "userPreferences");
        if (!section.hasDefaultsInPreferences()) {
            throw new IllegalArgumentException("The defaults of the " + section.getDisplayName()
                                               + " settings are not kept in the user preferences");
        }
        return securityContext.secureResult(AppPermission.MANAGE_PROPERTIES_PERMISSION, () -> {
            final UserRef userRef = securityContext.getUserRef();
            final ObjectNode defaults = fetchDefaultNode();
            final ObjectNode newDefaults = UserPreferencesJson.withSection(
                    defaults != null
                            ? defaults
                            : UserPreferencesJson.parse(null),
                    UserPreferencesJson.toNode(userPreferences),
                    section);
            userPreferencesDao.updateDefaultJson(userRef, UserPreferencesJson.write(newDefaults));
            clearOwnSection(userRef, section);
            return fetch(userRef);
        });
    }

    /// Clears the current user's own values of one section of the preferences, so that they follow the default,
    /// leaving their other sections as they are.
    ///
    /// @param section The section.
    /// @return The current user's preferences afterwards.
    public UserPreferences resetSectionToDefault(final UserPreferencesSection section) {
        Objects.requireNonNull(section, "section");
        return securityContext.secureResult(() -> {
            final UserRef userRef = securityContext.getUserRef();
            clearOwnSection(userRef, section);
            return fetch(userRef);
        });
    }

    /// Clears every user's own values of one section of the preferences, so that everyone follows the default for
    /// it, leaving their other sections as they are. Needs the Manage Properties permission.
    ///
    /// @param section The section.
    /// @return How many users' records were changed.
    public int resetSectionForAllUsers(final UserPreferencesSection section) {
        Objects.requireNonNull(section, "section");
        return securityContext.secureResult(AppPermission.MANAGE_PROPERTIES_PERMISSION, () ->
                userPreferencesDao.updateAllUsersJson(securityContext.getUserRef(), json -> {
                    final ObjectNode own = UserPreferencesJson.parseOrNull(json, "a user");
                    if (own == null) {
                        // Left as it is, rather than lose it.
                        return json;
                    }
                    final ObjectNode cleared = UserPreferencesJson.withoutSection(own, section);
                    return cleared.equals(own)
                            ? json
                            : UserPreferencesJson.write(cleared);
                }));
    }

    private UserPreferences fetch(final UserRef userRef) {
        return UserPreferencesJson.toPreferences(
                UserPreferencesJson.effective(fetchDefaultNode(), fetchOwnNode(userRef)),
                userRef.getUuid());
    }

    private void clearOwnSection(final UserRef userRef, final UserPreferencesSection section) {
        final ObjectNode own = fetchOwnNode(userRef);
        if (own != null) {
            final ObjectNode cleared = UserPreferencesJson.withoutSection(own, section);
            if (!cleared.equals(own)) {
                userPreferencesDao.updateJson(userRef, UserPreferencesJson.write(cleared));
            }
        }
    }

    // The user's own record, or null if they have none or it can't be read.
    private ObjectNode fetchOwnNode(final UserRef userRef) {
        return userPreferencesDao.fetchJson(userRef)
                .map(json -> UserPreferencesJson.parseOrNull(json, userRef.getUuid()))
                .orElse(null);
    }

    // The default record, or null if there is none or it can't be read.
    private ObjectNode fetchDefaultNode() {
        return userPreferencesDao.fetchDefaultJson()
                .map(json -> UserPreferencesJson.parseOrNull(json, DEFAULT_OWNER))
                .orElse(null);
    }
}
