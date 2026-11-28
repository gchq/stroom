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

package stroom.ai.impl.tools.time;

import stroom.query.api.UserTimeZone;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserIdentity;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesService;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.function.Supplier;

/// Reads the user's Stroom time zone preference ([UserPreferences#getTimeZone()]) for the tools' default time zone
/// ([UserTimeZones]): the user's own preferences, else the site's default preferences, as
/// [UserPreferencesService#fetch()] gives them.
@Singleton
public class PreferredTimeZones {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PreferredTimeZones.class);

    private final Provider<UserPreferencesService> userPreferencesServiceProvider;
    private final Provider<SecurityContext> securityContextProvider;

    /// @param userPreferencesServiceProvider The users' preferences.
    /// @param securityContextProvider        The current user, whose preference is read.
    @Inject
    public PreferredTimeZones(final Provider<UserPreferencesService> userPreferencesServiceProvider,
                              final Provider<SecurityContext> securityContextProvider) {
        this.userPreferencesServiceProvider = userPreferencesServiceProvider;
        this.securityContextProvider = securityContextProvider;
    }

    /// Captures the current user (the one a tool call is made for, on the thread the call's context is made on), so
    /// the preference is read as them on whatever thread a tool asks for it.
    ///
    /// @return Gives the current user's time zone preference (UTC if their preferences have none), or null if it
    /// can't be read. It is read each time it is
    /// asked for: [stroom.ai.impl.tools.ToolCallContext] asks once per call.
    public Supplier<UserTimeZone> forCurrentUser() {
        final SecurityContext securityContext = securityContextProvider.get();
        final UserIdentity user = securityContext.getUserIdentity();
        return () -> {
            try {
                final UserPreferences preferences = user == null
                        ? userPreferencesServiceProvider.get().fetch()
                        : securityContext.asUserResult(user, () -> userPreferencesServiceProvider.get().fetch());
                // Preferences without a zone have Stroom's default for it, UTC.
                return NullSafe.getOrElseGet(preferences, UserPreferences::getTimeZone, UserTimeZone::utc);
            } catch (final RuntimeException e) {
                LOGGER.warn(() -> LogUtil.message("Unable to read the time zone preference of {}: {}",
                        NullSafe.get(user, UserIdentity::getDisplayName), e.getMessage()), e);
                return null;
            }
        };
    }
}
