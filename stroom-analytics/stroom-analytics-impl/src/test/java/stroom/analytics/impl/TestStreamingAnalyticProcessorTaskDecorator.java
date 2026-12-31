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

import stroom.analytics.shared.AnalyticProcessType;
import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.SearchRequest;
import stroom.query.api.UserTimeZone;
import stroom.query.common.v2.ExpressionContextFactory;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestStreamingAnalyticProcessorTaskDecorator {

    private static final UserTimeZone LONDON = UserTimeZone.fromId("Europe/London");
    private static final UserTimeZone TOKYO = UserTimeZone.fromId("Asia/Tokyo");

    private final RuleTimeZones ruleTimeZones = new RuleTimeZones();

    // The zone that the text of the query sets was compiled into the cached request, and each task keeps it, so
    // what the rule writes is in it, and not in the zone of the rule
    @Test
    void taskKeepsTheZoneOfTheTimezoneClause() {
        final AnalyticRuleDoc rule = rule("from events timezone 'Asia/Tokyo' select Name", LONDON);

        final SearchRequest taskRequest = StreamingAnalyticProcessorTaskDecorator.taskRequest(
                compiled(rule), ruleTimeZones);

        assertThat(taskRequest.getDateTimeSettings().getTimeZone()).isEqualTo(TOKYO);
    }

    @Test
    void taskOfARuleWithNoClauseIsInTheZoneOfTheRule() {
        final AnalyticRuleDoc rule = rule("from events select Name", LONDON);

        final SearchRequest taskRequest = StreamingAnalyticProcessorTaskDecorator.taskRequest(
                compiled(rule), ruleTimeZones);

        assertThat(taskRequest.getDateTimeSettings().getTimeZone()).isEqualTo(LONDON);
    }

    // The request was compiled before the task, so the time that it was compiled at is cleared, and the task is
    // given the time now
    @Test
    void taskHasTheTimeNowAndNotTheTimeOfCompiling() {
        final AnalyticRuleDoc rule = rule("from events select Name", LONDON);
        final SearchRequest cached = SearchRequest.builder()
                .dateTimeSettings(DateTimeSettings.builder()
                        .timeZone(TOKYO)
                        .localZoneId("Europe/Paris")
                        .referenceTime(10L)
                        .build())
                .build();

        final long before = System.currentTimeMillis();
        final SearchRequest taskRequest = StreamingAnalyticProcessorTaskDecorator.taskRequest(
                new StreamingAnalytic("rule", rule, cached, null), ruleTimeZones);

        assertThat(taskRequest.getDateTimeSettings().getReferenceTime())
                .isBetween(before, System.currentTimeMillis());
        assertThat(taskRequest.getDateTimeSettings().getTimeZone()).isEqualTo(TOKYO);
        assertThat(taskRequest.getDateTimeSettings().getLocalZoneId()).isEqualTo("Europe/Paris");
    }

    // A cached request with no settings is given those of the rule, which are UTC where it has no zone
    @Test
    void taskOfARequestWithNoSettingsIsInTheZoneOfTheRule() {
        final SearchRequest cached = SearchRequest.builder().build();

        assertThat(StreamingAnalyticProcessorTaskDecorator.taskRequest(
                        new StreamingAnalytic("rule", rule("from events select Name", LONDON), cached, null),
                        ruleTimeZones)
                .getDateTimeSettings().getTimeZone()).isEqualTo(LONDON);
        assertThat(StreamingAnalyticProcessorTaskDecorator.taskRequest(
                        new StreamingAnalytic("rule", rule("from events select Name", null), cached, null),
                        ruleTimeZones)
                .getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.utc());
    }

    // The rule with its query compiled as the cache of streaming rules compiles it.
    private StreamingAnalytic compiled(final AnalyticRuleDoc rule) {
        final SearchRequest searchRequest = new AnalyticRuleSearchRequestHelper(
                RuleZoneTestFactory.searchRequestFactory(), new ExpressionContextFactory(), ruleTimeZones)
                .create(rule);
        return new StreamingAnalytic("rule", rule, searchRequest, null);
    }

    private static AnalyticRuleDoc rule(final String query, final UserTimeZone timeZone) {
        return AnalyticRuleDoc.builder()
                .uuid("rule")
                .name("rule")
                .query(query)
                .analyticProcessType(AnalyticProcessType.STREAMING)
                .timeZone(timeZone)
                .build();
    }
}
