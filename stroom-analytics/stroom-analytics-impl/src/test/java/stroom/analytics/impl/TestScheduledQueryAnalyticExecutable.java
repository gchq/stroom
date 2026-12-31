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

import stroom.analytics.impl.ScheduledQueryAnalyticExecutable.MappedRequestBundle;
import stroom.analytics.shared.AnalyticProcessType;
import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.TableSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.common.v2.ExpressionContextFactory;
import stroom.query.common.v2.Sizes;
import stroom.query.language.functions.UserTimeZoneUtil;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestScheduledQueryAnalyticExecutable {

    private static final Sizes DEFAULT_SIZES = Sizes.create(List.of(1_000_000L, 100L, 10L, 1L));
    private static final UserTimeZone LONDON = UserTimeZone.fromId("Europe/London");
    private static final UserTimeZone TOKYO = UserTimeZone.fromId("Asia/Tokyo");
    private static final Instant EXECUTION_TIME = Instant.parse("2024-07-01T20:00:00Z");

    @Test
    void limitBelowTheDefaultIsRaisedToTheDefaultAtTheTopLevelOnly() {
        // A single limit is the limit of every level, so the lower levels keep it.
        assertThat(raisedLimits(List.of(5L))).containsExactly(1_000_000L, 5L);
        assertThat(raisedLimits(List.of(5L, 3L))).containsExactly(1_000_000L, 3L);
    }

    @Test
    void limitAboveTheDefaultIsKept() {
        assertThat(raisedLimits(List.of(2_000_000L))).containsExactly(2_000_000L, 2_000_000L);
        assertThat(raisedLimits(List.of(2_000_000L, 50L))).containsExactly(2_000_000L, 50L);
    }

    @Test
    void tableWithNoLimitKeepsNone() {
        assertThat(raisedLimits(null)).isNull();
    }

    private static List<Long> raisedLimits(final List<Long> maxResults) {
        final SearchRequest searchRequest = SearchRequest.builder()
                .addResultRequests(ResultRequest.builder()
                        .componentId("table")
                        .addMappings(TableSettings.builder().maxResults(maxResults).build())
                        .build())
                .build();
        return ScheduledQueryAnalyticExecutable.raiseRowLimits(searchRequest, DEFAULT_SIZES)
                .getResultRequests()
                .getFirst()
                .getMappings()
                .getFirst()
                .getMaxResults();
    }

    // What is made of the results of a run, as the values of its detections, is compiled in the context of the
    // bundle, so that context has the zone of the query's timezone clause, and not the zone of the rule
    @Test
    void contextOfTheBundleHasTheZoneOfTheTimezoneClause() {
        final MappedRequestBundle bundle = executable().buildMappedSearchRequest(
                rule("from events timezone 'Asia/Tokyo' select EventTime", LONDON), EXECUTION_TIME, null);

        assertThat(bundle.mappedRequest().getDateTimeSettings().getTimeZone()).isEqualTo(TOKYO);
        assertThat(bundle.expressionContext().getDateTimeSettings())
                .isEqualTo(bundle.mappedRequest().getDateTimeSettings());
        assertThat(UserTimeZoneUtil.getZoneId(bundle.expressionContext())).isEqualTo(ZoneId.of("Asia/Tokyo"));
        // The time of the run is the time now of the query.
        assertThat(bundle.expressionContext().getDateTimeSettings().getReferenceTime())
                .isEqualTo(EXECUTION_TIME.toEpochMilli());
        // The request that the query was compiled from is in the zone of the rule.
        assertThat(bundle.sampleRequest().getDateTimeSettings().getTimeZone()).isEqualTo(LONDON);
    }

    @Test
    void contextOfTheBundleOfARuleWithNoClauseHasTheZoneOfTheRule() {
        final MappedRequestBundle withZone = executable().buildMappedSearchRequest(
                rule("from events select EventTime", LONDON), EXECUTION_TIME, null);
        assertThat(UserTimeZoneUtil.getZoneId(withZone.expressionContext())).isEqualTo(ZoneId.of("Europe/London"));

        final MappedRequestBundle withNone = executable().buildMappedSearchRequest(
                rule("from events select EventTime", null), EXECUTION_TIME, null);
        assertThat(UserTimeZoneUtil.getZoneId(withNone.expressionContext())).isEqualTo(ZoneOffset.UTC);
    }

    private static AnalyticRuleDoc rule(final String query, final UserTimeZone timeZone) {
        return AnalyticRuleDoc.builder()
                .uuid("rule")
                .name("rule")
                .query(query)
                .analyticProcessType(AnalyticProcessType.SCHEDULED_QUERY)
                .timeZone(timeZone)
                .build();
    }

    // An executable that compiles the text of a rule's query, and has nothing that a run needs after that.
    private static ScheduledQueryAnalyticExecutable executable() {
        return new ScheduledQueryAnalyticExecutable(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                RuleZoneTestFactory.searchRequestFactory(),
                new ExpressionContextFactory(),
                null,
                null,
                null,
                null,
                null,
                null,
                RuleTimeZones::new);
    }

    // Rows that having left out are reported as a warning, which doesn't make the run fail.
    @Test
    void onlyAnErrorFailsTheRun() {
        assertThat(ScheduledQueryAnalyticExecutable.failsTheRun(
                new ErrorMessage(Severity.WARNING, "Rows left out as the having condition was an error: 1")))
                .isFalse();
        assertThat(ScheduledQueryAnalyticExecutable.failsTheRun(new ErrorMessage(Severity.INFO, "info"))).isFalse();
        assertThat(ScheduledQueryAnalyticExecutable.failsTheRun(new ErrorMessage(null, "none"))).isTrue();
        assertThat(ScheduledQueryAnalyticExecutable.failsTheRun(new ErrorMessage(Severity.ERROR, "error"))).isTrue();
        assertThat(ScheduledQueryAnalyticExecutable.failsTheRun(new ErrorMessage(Severity.FATAL_ERROR, "fatal")))
                .isTrue();
    }
}
