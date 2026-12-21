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

package stroom.analytics.impl;

import stroom.analytics.shared.AbstractAnalyticRuleDoc;
import stroom.analytics.shared.TableBuilderAnalyticProcessConfig;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.language.functions.UserTimeZoneUtil;
import stroom.security.api.SecurityContext;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesService;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// The time zone that an analytic rule or report runs in: the one set on it, or else the preference of the user it
/// runs as. That is the user of a table builder rule's processing, else the current user, as a scheduled rule or
/// report runs as the user of its schedule and a streaming rule as that of its processor filter. Its query's dates and
/// its schedule are read in it, and the dates of what it gives are written in it. A zone of `Local`, which is the
/// zone of a user's browser, means nothing on a server, so it is UTC, as a time zone that can't be used is, so that
/// a rule never runs differently on another node. A user's time zone is kept for a minute, so that working out the
/// zones of many rules, or of each task of a streaming rule, doesn't read the user's preferences each time.
@Singleton
public class RuleTimeZones {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RuleTimeZones.class);
    private static final long KEEP_MS = 60_000L;

    private final Provider<UserPreferencesService> userPreferencesServiceProvider;
    private final SecurityContext securityContext;
    private final Map<String, Kept> keptByUserUuid = new ConcurrentHashMap<>();

    /// @param userPreferencesServiceProvider Gives the preferences of the current user.
    /// @param securityContext                Runs as the user of a table builder rule's processing.
    @Inject
    RuleTimeZones(final Provider<UserPreferencesService> userPreferencesServiceProvider,
                  final SecurityContext securityContext) {
        this.userPreferencesServiceProvider = userPreferencesServiceProvider;
        this.securityContext = securityContext;
    }

    /// @param doc The rule or report.
    /// @return The time zone that it runs in, never `Local`.
    public UserTimeZone timeZoneOf(final AbstractAnalyticRuleDoc doc) {
        final UserTimeZone set = NullSafe.get(doc, AbstractAnalyticRuleDoc::getTimeZone);
        if (set != null) {
            return usable(set);
        }
        // A table builder rule's store is made by its processing, and opened by those who look at it, so it is
        // always in the zone of the user it runs as
        final UserRef runAsUser = NullSafe.get(doc, AbstractAnalyticRuleDoc::getAnalyticProcessConfig)
                instanceof final TableBuilderAnalyticProcessConfig tableBuilder
                ? tableBuilder.getRunAsUser()
                : null;
        if (runAsUser == null) {
            return usable(userTimeZone());
        }
        try {
            return usable(securityContext.asUserResult(runAsUser, this::userTimeZone));
        } catch (final RuntimeException e) {
            // A user that has been deleted or disabled can't be run as
            LOGGER.debug(() -> LogUtil.message("Can't run as {} to read their time zone, so UTC is used: {}",
                    runAsUser, LogUtil.exceptionMessage(e)), e);
            return UserTimeZone.utc();
        }
    }

    /// @param doc The rule or report.
    /// @return The time zone that it runs in, as a zone ID.
    public ZoneId zoneIdOf(final AbstractAnalyticRuleDoc doc) {
        return UserTimeZoneUtil.getZoneId(timeZoneOf(doc), null);
    }

    /// @param doc           The rule or report.
    /// @param referenceTime The time that `now()` and relative times are read from, in milliseconds since the epoch,
    ///                      or null for the time that they are read.
    /// @return The settings of dates of the rule's query and of what it gives: its time zone, and the time.
    public DateTimeSettings dateTimeSettingsOf(final AbstractAnalyticRuleDoc doc, final Long referenceTime) {
        return DateTimeSettings.builder()
                .timeZone(timeZoneOf(doc))
                .referenceTime(referenceTime)
                .build();
    }

    // The current user's preference, the user the rule runs as, as kept for a minute
    private UserTimeZone userTimeZone() {
        final String userUuid = NullSafe.get(securityContext.getUserRef(), UserRef::getUuid);
        if (userUuid == null) {
            return readUserTimeZone();
        }
        final long now = System.currentTimeMillis();
        final Kept kept = keptByUserUuid.get(userUuid);
        if (kept != null && kept.until() > now) {
            return kept.timeZone();
        }
        final UserTimeZone timeZone = readUserTimeZone();
        keptByUserUuid.put(userUuid, new Kept(timeZone, now + KEEP_MS));
        return timeZone;
    }

    // The current user's preference, read
    private UserTimeZone readUserTimeZone() {
        try {
            return NullSafe.get(userPreferencesServiceProvider.get().fetch(), UserPreferences::getTimeZone);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Can't read the time zone of the user, so UTC is used: {}",
                    LogUtil.exceptionMessage(e)), e);
            return null;
        }
    }

    /// A zone that the server can use the same on every node.
    ///
    /// @param timeZone A time zone, or null.
    /// @return The time zone, or UTC where it is null, `Local`, or can't be used.
    static UserTimeZone usable(final UserTimeZone timeZone) {
        if (timeZone == null || timeZone.getUse() == null || UserTimeZone.Use.LOCAL.equals(timeZone.getUse())) {
            return UserTimeZone.utc();
        }
        try {
            UserTimeZoneUtil.getZoneId(timeZone, null);
            return timeZone;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The time zone {} can't be used, so UTC is used: {}",
                    timeZone, LogUtil.exceptionMessage(e)), e);
            return UserTimeZone.utc();
        }
    }


    // --------------------------------------------------------------------------------


    // A user's time zone, or null for none, and when to read it again
    private record Kept(UserTimeZone timeZone, long until) {

    }
}
