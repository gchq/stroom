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
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.ZoneId;

/// The time zones that the schedules of analytic rules and reports are read in: that of the rule or report, as
/// [RuleTimeZones] gives it, which is the zone that is set on it, or UTC. The rule or report is read as it was last
/// saved, as the current user, who may read it. The zone is never that of a user, so the user that a schedule runs as
/// has no part in it, and nobody is run as to find it.
class AnalyticScheduleTimeZones implements ScheduleTimeZones {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AnalyticScheduleTimeZones.class);

    private final Provider<AnalyticRuleStore> analyticRuleStoreProvider;
    private final Provider<ReportStore> reportStoreProvider;
    private final RuleTimeZones ruleTimeZones;

    /// @param analyticRuleStoreProvider Reads analytic rules.
    /// @param reportStoreProvider       Reads reports.
    /// @param ruleTimeZones             Gives the time zone of a rule or report.
    @Inject
    AnalyticScheduleTimeZones(final Provider<AnalyticRuleStore> analyticRuleStoreProvider,
                              final Provider<ReportStore> reportStoreProvider,
                              final RuleTimeZones ruleTimeZones) {
        this.analyticRuleStoreProvider = analyticRuleStoreProvider;
        this.reportStoreProvider = reportStoreProvider;
        this.ruleTimeZones = ruleTimeZones;
    }

    @Override
    public ZoneId zoneIdOf(final DocRef owningDoc, final UserRef runAsUser) {
        final AbstractAnalyticRuleDoc doc = read(owningDoc);
        return doc == null
                ? null
                : ruleTimeZones.zoneIdOf(doc);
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
