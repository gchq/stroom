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
import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.analytics.shared.ReportDoc;
import stroom.docref.DocRef;
import stroom.job.api.ScheduleTimeZones;
import stroom.security.api.SecurityContext;
import stroom.security.shared.FindUserContext;
import stroom.security.user.api.UserRefLookup;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.ZoneId;
import java.time.ZoneOffset;

/// The time zones that the schedules of analytic rules and reports are read in: that of the rule or report, as
/// [RuleTimeZones] gives it, as the schedule's user. The rule or report is read as it was last saved. A schedule's user
/// is only run as where the current user may run a schedule as them, as when it is saved, so that no one can run as
/// another user, or learn their time zone, by asking for a schedule's times.
class AnalyticScheduleTimeZones implements ScheduleTimeZones {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AnalyticScheduleTimeZones.class);

    private final Provider<AnalyticRuleStore> analyticRuleStoreProvider;
    private final Provider<ReportStore> reportStoreProvider;
    private final RuleTimeZones ruleTimeZones;
    private final SecurityContext securityContext;
    private final Provider<UserRefLookup> userRefLookupProvider;

    /// @param analyticRuleStoreProvider Reads analytic rules.
    /// @param reportStoreProvider       Reads reports.
    /// @param ruleTimeZones             Gives the time zone of a rule or report.
    /// @param securityContext           Runs as the schedule's user.
    /// @param userRefLookupProvider     Says whether the current user may run a schedule as another.
    @Inject
    AnalyticScheduleTimeZones(final Provider<AnalyticRuleStore> analyticRuleStoreProvider,
                              final Provider<ReportStore> reportStoreProvider,
                              final RuleTimeZones ruleTimeZones,
                              final SecurityContext securityContext,
                              final Provider<UserRefLookup> userRefLookupProvider) {
        this.analyticRuleStoreProvider = analyticRuleStoreProvider;
        this.reportStoreProvider = reportStoreProvider;
        this.ruleTimeZones = ruleTimeZones;
        this.securityContext = securityContext;
        this.userRefLookupProvider = userRefLookupProvider;
    }

    @Override
    public ZoneId zoneIdOf(final DocRef owningDoc, final UserRef runAsUser) {
        // Read as the current user, who may read it, and not as the schedule's user
        final AbstractAnalyticRuleDoc doc = read(owningDoc);
        if (doc == null) {
            return null;
        }
        if (runAsUser == null
            || runAsUser.equals(securityContext.getUserRef())
            || !mayRunAs(runAsUser)) {
            // As the current user, who is the schedule's user when it is saved with none, or with one they may not
            // run as, which saving refuses
            return ruleTimeZones.zoneIdOf(doc);
        }
        try {
            return securityContext.asUserResult(runAsUser, () -> ruleTimeZones.zoneIdOf(doc));
        } catch (final RuntimeException e) {
            // A user that has been deleted or disabled can't be run as, nor can the schedule run
            LOGGER.debug(() -> LogUtil.message("Can't run as {} to read their time zone, so UTC is used: {}",
                    runAsUser, LogUtil.exceptionMessage(e)), e);
            return ZoneOffset.UTC;
        }
    }

    // Whether the current user may run a schedule as a user, as saving one checks
    private boolean mayRunAs(final UserRef runAsUser) {
        try {
            return userRefLookupProvider.get().getByUuid(runAsUser.getUuid(), FindUserContext.RUN_AS).isPresent();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Can't say whether {} may be run as: {}",
                    runAsUser, LogUtil.exceptionMessage(e)), e);
            return false;
        }
    }

    // The rule or report, or null if it is neither or can't be read
    private AbstractAnalyticRuleDoc read(final DocRef docRef) {
        try {
            if (AnalyticRuleDoc.TYPE.equals(docRef.getType())) {
                return analyticRuleStoreProvider.get().readDocument(docRef);
            } else if (ReportDoc.TYPE.equals(docRef.getType())) {
                return reportStoreProvider.get().readDocument(docRef);
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Can't read {} for the time zone of its schedule: {}",
                    docRef, LogUtil.exceptionMessage(e)), e);
        }
        return null;
    }
}
