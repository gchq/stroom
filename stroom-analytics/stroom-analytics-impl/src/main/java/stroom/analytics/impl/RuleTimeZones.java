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
import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.language.functions.UserTimeZoneUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.time.ZoneId;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// The time zone that an analytic rule or report runs in: the one set on it, or else UTC. It is never the preference
/// of a user, as nobody is present when a rule or a report runs, so one with no zone set runs, and writes, in UTC,
/// whoever it runs as and whatever the zone of the server. Its query's dates and its schedule are read in it, unless
/// the text of its query sets a zone of its own. A zone of `Local`, which is the zone of a user's browser, means
/// nothing on a server, so it is UTC, as a time zone that can't be used is, with a warning in the log, so that a rule
/// never runs differently on another node.
@Singleton
public class RuleTimeZones {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RuleTimeZones.class);
    // The zones that have been warned of, so that each is warned of once and not for every task of a streaming rule
    // and every read of a schedule.
    private static final Set<UserTimeZone> WARNED_ZONES = ConcurrentHashMap.newKeySet();
    private static final int MAX_WARNED_ZONES = 100;

    /// Creates the time zones of rules and reports.
    @Inject
    RuleTimeZones() {
    }

    /// @param doc The rule or report.
    /// @return The time zone that it runs in, never `Local`: the zone that is set on it, or UTC.
    public UserTimeZone timeZoneOf(final AbstractAnalyticRuleDoc doc) {
        return usable(NullSafe.get(doc, AbstractAnalyticRuleDoc::getTimeZone));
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

    /// A zone that the server can use the same on every node.
    ///
    /// @param timeZone A time zone, or null.
    /// @return The time zone, or UTC where it is null, `Local`, or can't be used, which is logged as a warning, once
    ///         for each such zone.
    static UserTimeZone usable(final UserTimeZone timeZone) {
        if (timeZone == null || timeZone.getUse() == null) {
            return UserTimeZone.utc();
        } else if (UserTimeZone.Use.LOCAL.equals(timeZone.getUse())) {
            if (isFirstWarningOf(timeZone)) {
                LOGGER.warn("A rule or report has the time zone Local, which means nothing on a server, so UTC is "
                            + "used");
            }
            return UserTimeZone.utc();
        }
        try {
            UserTimeZoneUtil.getZoneId(timeZone, null);
            return timeZone;
        } catch (final RuntimeException e) {
            if (isFirstWarningOf(timeZone)) {
                LOGGER.warn(() -> LogUtil.message(
                        "The time zone {} of a rule or report can't be used, so UTC is used: {}",
                        timeZone, LogUtil.exceptionMessage(e)));
            }
            return UserTimeZone.utc();
        }
    }

    /// Tells whether a zone that isn't used is yet to be warned of, and notes that it now has been. A limited number
    /// of zones is noted, so that what is noted can't grow without end, and a zone beyond it is not warned of.
    ///
    /// @param timeZone The time zone that isn't used.
    /// @return True the first time that it is asked of the zone, and false after.
    static boolean isFirstWarningOf(final UserTimeZone timeZone) {
        return WARNED_ZONES.size() < MAX_WARNED_ZONES && WARNED_ZONES.add(timeZone);
    }
}
