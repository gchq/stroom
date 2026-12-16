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
import stroom.analytics.shared.AnalyticProcessType;
import stroom.analytics.shared.ExecutionSchedule;
import stroom.analytics.shared.ExecutionTracker;
import stroom.pipeline.errorhandler.ErrorReceiverProxy;
import stroom.task.api.TaskContext;
import stroom.util.scheduler.Trigger;
import stroom.util.shared.Severity;

import jakarta.inject.Provider;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

abstract class AbstractScheduledQueryExecutable<T extends AbstractAnalyticRuleDoc>
        implements ScheduledExecutable<T> {

    private final Provider<AnalyticErrorWriter> analyticErrorWriterProvider;
    private final Provider<ErrorReceiverProxy> errorReceiverProxyProvider;
    private final Provider<AnalyticRuleHolder> analyticRuleHolderProvider;
    private final Provider<RuleTimeZones> ruleTimeZonesProvider;

    AbstractScheduledQueryExecutable(final Provider<AnalyticErrorWriter> analyticErrorWriterProvider,
                                     final Provider<ErrorReceiverProxy> errorReceiverProxyProvider,
                                     final Provider<AnalyticRuleHolder> analyticRuleHolderProvider,
                                     final Provider<RuleTimeZones> ruleTimeZonesProvider) {
        this.analyticErrorWriterProvider = analyticErrorWriterProvider;
        this.errorReceiverProxyProvider = errorReceiverProxyProvider;
        this.analyticRuleHolderProvider = analyticRuleHolderProvider;
        this.ruleTimeZonesProvider = ruleTimeZonesProvider;
    }

    /// @return What gives the time zone that a rule or report runs in.
    RuleTimeZones ruleTimeZones() {
        return ruleTimeZonesProvider.get();
    }

    /// The time zone of the rule or report: the one set on it, or that of the user it runs as, which it is run
    /// as when this is asked.
    @Override
    public ZoneId getZoneId(final T doc) {
        return ruleTimeZones().zoneIdOf(doc);
    }

    @Override
    public void log(final Severity severity, final String message, final Throwable e) {
        final String prefixedMessage = prefixWithRuleIdentity(message);
        errorReceiverProxyProvider.get()
                .getErrorReceiver()
                .log(severity, null, null, prefixedMessage, e);
    }

    @Override
    public boolean shouldRun(final T doc) {
        return AnalyticProcessType.SCHEDULED_QUERY.equals(doc.getAnalyticProcessType());
    }

    @Override
    public void beforeProcess(final T doc,
                              final Trigger trigger,
                              final Instant executionTime,
                              final Instant effectiveExecutionTime,
                              final ExecutionSchedule executionSchedule,
                              final ExecutionTracker currentTracker,
                              final TaskContext taskContext,
                              final Function<TaskContext, T> function) {
        final String errorFeedName = getErrorFeedName(doc);
        final AnalyticRuleHolder analyticRuleHolder = analyticRuleHolderProvider.get();
        analyticRuleHolder.setAnalyticRuleDoc(doc);
        final AnalyticErrorWriter analyticErrorWriter = analyticErrorWriterProvider.get();
        analyticErrorWriter.exec(
                errorFeedName,
                null,
                taskContext,
                function);
    }

    abstract String getErrorFeedName(T doc);

    @Override
    public List<T> getDocs() {
        final List<T> list = new ArrayList<>();
        final List<T> rules = getRules();
        for (final T rule : rules) {
            if (AnalyticProcessType.SCHEDULED_QUERY.equals(rule.getAnalyticProcessType())) {
                list.add(rule);
            }
        }
        return list;
    }

    abstract List<T> getRules();

    private String prefixWithRuleIdentity(final String message) {
        final AnalyticRuleHolder holder = analyticRuleHolderProvider.get();
        final String ruleIdentity = holder.getRuleIdentity();
        if (ruleIdentity != null) {
            return ruleIdentity + ": " + message;
        }
        return message;
    }
}
