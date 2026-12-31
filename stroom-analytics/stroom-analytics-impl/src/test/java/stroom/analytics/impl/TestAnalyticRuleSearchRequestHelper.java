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
import stroom.docref.DocRef;
import stroom.query.api.JoinKey;
import stroom.query.api.JoinType;
import stroom.query.api.Query;
import stroom.query.api.QueryJoin;
import stroom.query.api.SearchRequest;
import stroom.query.api.UserTimeZone;
import stroom.query.common.v2.ExpressionContextFactory;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.UserTimeZoneUtil;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.ZoneOffset;
import java.util.List;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAnalyticRuleSearchRequestHelper {

    private static final DocRef EVENTS = new DocRef("Index", "events", "events");
    private static final Query PLAIN_QUERY = Query.builder().dataSource(EVENTS).build();
    private static final Query JOINED_QUERY = Query.builder()
            .dataSource(EVENTS)
            .joins(List.of(new QueryJoin(
                    JoinType.LEFT,
                    "hr",
                    Query.builder().dataSource(new DocRef("DataConnection", "hr", "hr")).build(),
                    null,
                    List.of(new JoinKey("${UserId}", "${hr.Username}")),
                    null)))
            .build();

    @Test
    void ruleWithoutJoinsIsCreated() {
        final SearchRequest searchRequest = createHelper(PLAIN_QUERY).create(rule(AnalyticProcessType.STREAMING));

        assertThat(searchRequest.getQuery()).isEqualTo(PLAIN_QUERY);
    }

    @Test
    void streamingRuleWithJoinsIsRefused() {
        assertThatThrownBy(() -> createHelper(JOINED_QUERY).create(rule(AnalyticProcessType.STREAMING)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("A streaming rule can't have joins");
    }

    @Test
    void tableBuilderRuleWithAnAliasIsRefused() {
        final Query aliased = PLAIN_QUERY.copy().alias("e").build();

        assertThatThrownBy(() -> createHelper(aliased).create(rule(AnalyticProcessType.TABLE_BUILDER)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("A table builder rule can't have joins");
    }

    @Test
    void scheduledQueryRuleWithJoinsIsCreated() {
        final SearchRequest searchRequest = createHelper(JOINED_QUERY)
                .create(rule(AnalyticProcessType.SCHEDULED_QUERY));

        assertThat(searchRequest.getQuery()).isEqualTo(JOINED_QUERY);
    }

    // The sample request of a rule is in its time zone, which its query's dates are read in
    @Test
    void ruleIsSearchedInItsTimeZone() {
        final SearchRequestFactory searchRequestFactory = Mockito.mock(SearchRequestFactory.class);
        Mockito.when(searchRequestFactory.create(Mockito.anyString(), Mockito.any(), Mockito.any()))
                .thenReturn(new SearchRequest(null, null, PLAIN_QUERY, null, null, false));
        final ExpressionContextFactory expressionContextFactory = Mockito.mock(ExpressionContextFactory.class);
        Mockito.when(expressionContextFactory.createContext(Mockito.any()))
                .thenReturn(ExpressionContext.builder().build());
        final AnalyticRuleDoc rule = rule(AnalyticProcessType.STREAMING).copy()
                .timeZone(UserTimeZone.fromId("Europe/London"))
                .build();

        new AnalyticRuleSearchRequestHelper(searchRequestFactory, expressionContextFactory, ruleTimeZones())
                .create(rule);

        final ArgumentCaptor<SearchRequest> sample = ArgumentCaptor.forClass(SearchRequest.class);
        Mockito.verify(searchRequestFactory).create(Mockito.anyString(), sample.capture(), Mockito.any());
        assertThat(sample.getValue().getDateTimeSettings().getTimeZone())
                .isEqualTo(UserTimeZone.fromId("Europe/London"));
    }

    // A timezone clause in the text of the query comes before the zone of the rule
    @Test
    void timezoneClauseComesBeforeTheZoneOfTheRule() {
        final AnalyticRuleDoc rule = rule(AnalyticProcessType.SCHEDULED_QUERY).copy()
                .query("""
                        from events
                        timezone 'Asia/Tokyo'
                        eval Late = EventTime > datetime('2024-07-01 09:00')
                        select Late""")
                .timeZone(UserTimeZone.fromId("Europe/London"))
                .build();

        final SearchRequest searchRequest = realHelper().create(rule);

        assertThat(searchRequest.getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.fromId("Asia/Tokyo"));
        // Nine o'clock in Tokyo is midnight UTC.
        assertThat(columnExpression(searchRequest)).contains("datetime('2024-07-01T00:00:00Z')");
    }

    @Test
    void ruleWithNoClauseIsCompiledInItsZone() {
        final AnalyticRuleDoc rule = rule(AnalyticProcessType.SCHEDULED_QUERY).copy()
                .query("from events eval Late = EventTime > datetime('2024-07-01 09:00') select Late")
                .timeZone(UserTimeZone.fromId("Europe/London"))
                .build();

        final SearchRequest searchRequest = realHelper().create(rule);

        assertThat(searchRequest.getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.fromId("Europe/London"));
        assertThat(columnExpression(searchRequest)).contains("datetime('2024-07-01T08:00:00Z')");
    }

    // A rule with no zone and no clause is in UTC, whatever the zone of the server
    @Test
    void ruleWithNoZoneAndNoClauseIsInUtcWhateverTheZoneOfTheServer() {
        final AnalyticRuleDoc rule = rule(AnalyticProcessType.SCHEDULED_QUERY).copy()
                .query("from events eval Late = EventTime > datetime('2024-07-01 09:00') select Late")
                .build();
        final TimeZone serverZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
        try {
            final SearchRequest searchRequest = realHelper().create(rule);

            assertThat(searchRequest.getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.utc());
            assertThat(UserTimeZoneUtil.getZoneId(searchRequest.getDateTimeSettings())).isEqualTo(ZoneOffset.UTC);
            assertThat(columnExpression(searchRequest)).contains("datetime('2024-07-01T09:00:00Z')");
        } finally {
            TimeZone.setDefault(serverZone);
        }
    }

    private static String columnExpression(final SearchRequest request) {
        return request.getResultRequests().getFirst()
                .getMappings().getFirst()
                .getColumns().getFirst()
                .getExpression();
    }

    // A helper that compiles the text of a rule's query, as a run does.
    private static AnalyticRuleSearchRequestHelper realHelper() {
        return new AnalyticRuleSearchRequestHelper(
                RuleZoneTestFactory.searchRequestFactory(), new ExpressionContextFactory(), ruleTimeZones());
    }

    private static AnalyticRuleDoc rule(final AnalyticProcessType processType) {
        return AnalyticRuleDoc.builder()
                .uuid("rule")
                .name("rule")
                .query("from events select UserId")
                .analyticProcessType(processType)
                .build();
    }

    private static AnalyticRuleSearchRequestHelper createHelper(final Query query) {
        final SearchRequestFactory searchRequestFactory = Mockito.mock(SearchRequestFactory.class);
        Mockito.when(searchRequestFactory.create(Mockito.anyString(), Mockito.any(), Mockito.any()))
                .thenReturn(new SearchRequest(null, null, query, null, null, false));
        final ExpressionContextFactory expressionContextFactory = Mockito.mock(ExpressionContextFactory.class);
        Mockito.when(expressionContextFactory.createContext(Mockito.any()))
                .thenReturn(ExpressionContext.builder().build());
        return new AnalyticRuleSearchRequestHelper(searchRequestFactory, expressionContextFactory, ruleTimeZones());
    }

    private static RuleTimeZones ruleTimeZones() {
        return new RuleTimeZones();
    }
}
