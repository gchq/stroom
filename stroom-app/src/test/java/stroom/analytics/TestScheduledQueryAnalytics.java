/*
 * Copyright 2023 Crown Copyright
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

package stroom.analytics;

import stroom.ai.impl.mock.MockAiModule;
import stroom.analytics.impl.ExecutionScheduleDao;
import stroom.analytics.impl.ScheduledExecutorService;
import stroom.analytics.impl.ScheduledQueryAnalyticExecutable;
import stroom.analytics.shared.AnalyticProcessType;
import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.analytics.shared.AnalyticRuleLevel;
import stroom.analytics.shared.AnalyticRuleStatus;
import stroom.analytics.shared.ExecutionHistory;
import stroom.analytics.shared.ExecutionHistoryRequest;
import stroom.analytics.shared.ExecutionSchedule;
import stroom.analytics.shared.QueryLanguageVersion;
import stroom.analytics.shared.ScheduleBounds;
import stroom.app.guice.CoreModule;
import stroom.app.guice.JerseyModule;
import stroom.app.uri.UriFactoryModule;
import stroom.docref.DocRef;
import stroom.docstore.impl.DocFinderModule;
import stroom.index.VolumeTestConfigModule;
import stroom.meta.statistics.impl.MockMetaStatisticsModule;
import stroom.node.api.NodeInfo;
import stroom.query.api.TimeRange;
import stroom.resource.impl.ResourceModule;
import stroom.test.BootstrapTestModule;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;
import stroom.util.shared.scheduler.Schedule;
import stroom.util.shared.scheduler.ScheduleType;

import jakarta.inject.Inject;
import name.falgout.jeffrey.testing.junit.guice.GuiceExtension;
import name.falgout.jeffrey.testing.junit.guice.IncludeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Instant;
import java.util.Collections;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(GuiceExtension.class)
@IncludeModule(UriFactoryModule.class)
@IncludeModule(CoreModule.class)
@IncludeModule(BootstrapTestModule.class)
@IncludeModule(ResourceModule.class)
@IncludeModule(stroom.cluster.impl.MockClusterModule.class)
@IncludeModule(VolumeTestConfigModule.class)
@IncludeModule(MockMetaStatisticsModule.class)
@IncludeModule(stroom.test.DatabaseTestControlModule.class)
@IncludeModule(JerseyModule.class)
@IncludeModule(MockAiModule.class)
@IncludeModule(DocFinderModule.class)
class TestScheduledQueryAnalytics extends AbstractAnalyticsTest {

    @Inject
    private ScheduledQueryAnalyticExecutable analyticsExecutor;
    @Inject
    private AnalyticsDataSetup analyticsDataSetup;
    @Inject
    private NodeInfo nodeInfo;
    @Inject
    private ExecutionScheduleDao executionScheduleDao;
    @Inject
    private ScheduledExecutorService<AnalyticRuleDoc> scheduledExecutorService;

    private static final String QUERY = """
            from index_view
            where UserId = 'user5'
            select StreamId, EventId, UserId""";

    private static final String RULE_DOCUMENTATION = "Internal notes that must not leave Stroom.";

    // The test events of user5 are one in each of five months of 2007, which are all whole windows
    // of the time that the rule searches.
    @Test
    void testWindowScheduledQuery() {
        final String query = """
                from index_view
                where UserId = 'user5'
                window EventTime by P1M
                group by UserId
                select windowStart() as Month, UserId, count() as Events""";
        basicTest(query, 9, 6);
        assertThat(readNewestStream())
                .contains("<value name=\"Month\">2007-01-01T00:00:00.000Z</value>")
                .doesNotContain("__window__");
    }

    // A window that is still filling when the rule is run is not judged, so there are no detections.
    @Test
    void testWindowCutShortIsNotJudged() {
        final String query = """
                from index_view
                where UserId = 'user5'
                window EventTime by P1000Y
                group by UserId
                select windowStart() as Start, UserId, count() as Events""";
        createScheduleAndRun(writeRule(ruleBuilder().query(query).build()));

        analyticsDataSetup.checkStreamCount(8);
    }

    // The time range of the rule is March 2007, so March is the window it judges. Its lag() reads
    // February, which is before the range, so the rule searches February too and judges March with it.
    @Test
    void testWindowLagReadsTheWindowBeforeTheTimeRange() {
        final String query = """
                from index_view
                where UserId = 'user5'
                window EventTime by P1M
                eval Before = lag(count(), 1, 0)
                group by UserId
                select windowStart() as Month, UserId, count() as Events, Before""";
        runRule(ruleBuilder()
                .query(query)
                .timeRange(new TimeRange("March 2007", "2007-03-01T00:00:00.000Z", "2007-04-01T00:00:00.000Z"))
                .build());

        testDetectionsStream(9, 2);
        assertThat(readNewestStream())
                .contains("<value name=\"Month\">2007-03-01T00:00:00.000Z</value>")
                .contains("<value name=\"Before\">1</value>")
                .doesNotContain("2007-02-01T00:00:00.000Z");
    }

    // The limit of the query applies to the windows that the rule judges, so the row of February, which
    // is searched only for lag(), does not take the place of March.
    @Test
    void testWindowLimitAppliesToTheWindowsJudged() {
        final String query = """
                from index_view
                where UserId = 'user5'
                window EventTime by P1M
                eval Before = lag(count(), 1, 0)
                group by UserId
                limit 1
                select windowStart() as Month, UserId, count() as Events, Before""";
        runRule(ruleBuilder()
                .query(query)
                .timeRange(new TimeRange("March 2007", "2007-03-01T00:00:00.000Z", "2007-04-01T00:00:00.000Z"))
                .build());

        testDetectionsStream(9, 2);
        assertThat(readNewestStream())
                .contains("<value name=\"Month\">2007-03-01T00:00:00.000Z</value>");
    }

    // A range that starts part way through a window judges the window, as long as the window ends in
    // the range, so a rule run on a schedule that does not line up with its windows still judges each
    // window once. Here February ends in the range and March is wholly in it.
    @Test
    void testWindowThatEndsInTheTimeRangeIsJudged() {
        final String query = """
                from index_view
                where UserId = 'user5'
                window EventTime by P1M
                group by UserId
                select windowStart() as Month, UserId, count() as Events""";
        runRule(ruleBuilder()
                .query(query)
                .timeRange(new TimeRange(
                        "Mid February to March",
                        "2007-02-15T00:00:00.000Z",
                        "2007-04-01T00:00:00.000Z"))
                .build());

        testDetectionsStream(9, 3);
        assertThat(readNewestStream())
                .contains("<value name=\"Month\">2007-02-01T00:00:00.000Z</value>")
                .contains("<value name=\"Month\">2007-03-01T00:00:00.000Z</value>")
                .doesNotContain("2007-01-01T00:00:00.000Z");
    }

    @Test
    void testSingleEventScheduledQuery() {
        basicTest(QUERY, 9, 6);
    }

    /**
     * A rule told not to include its documentation must not put it in the detections it writes, whichever way
     * the rule is processed. Detections can leave Stroom, e.g. by email, so this is not merely cosmetic.
     */
    @Test
    void testRuleDocumentationExcludedFromDetections() {
        runRule(ruleBuilder()
                .description(RULE_DOCUMENTATION)
                .includeRuleDocumentation(false)
                .build());

        assertThat(readNewestStream())
                .contains("user5")
                .doesNotContain(RULE_DOCUMENTATION)
                .doesNotContain("<detailedDescription>");
    }

    @Test
    void testRuleDocumentationIncludedInDetections() {
        runRule(ruleBuilder()
                .description(RULE_DOCUMENTATION)
                .includeRuleDocumentation(true)
                .build());

        assertThat(readNewestStream())
                .contains(RULE_DOCUMENTATION);
    }

    /**
     * A rule's level and status are declared on the rule and written to every detection it produces,
     * whichever way the rule is processed.
     */
    @Test
    void testLevelAndStatusIncludedInDetections() {
        runRule(ruleBuilder()
                .level(AnalyticRuleLevel.HIGH)
                .status(AnalyticRuleStatus.STABLE)
                .build());

        assertThat(readNewestStream())
                .contains("<level>High</level>")
                .contains("<status>Stable</status>");
    }

    @Test
    void testLevelAndStatusOmittedWhenNotSet() {
        // Neither is mandatory, so a rule that declares neither produces detections without the elements.
        runRule(ruleBuilder().build());

        assertThat(readNewestStream())
                .contains("user5")
                .doesNotContain("<level>")
                .doesNotContain("<status>");
    }

    private AnalyticRuleDoc.Builder ruleBuilder() {
        return AnalyticRuleDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .languageVersion(QueryLanguageVersion.STROOM_QL_VERSION_0_1)
                .query(QUERY)
                .analyticProcessType(AnalyticProcessType.SCHEDULED_QUERY)
                .notifications(createNotificationConfig())
                .errorFeed(analyticsDataSetup.getDetections());
    }

    private void runRule(final AnalyticRuleDoc analyticRuleDoc) {
        createScheduleAndRun(writeRule(analyticRuleDoc));
    }

    private ExecutionSchedule createScheduleAndRun(final DocRef docRef) {
        final long now = System.currentTimeMillis();
        final ExecutionSchedule executionSchedule = executionScheduleDao.createExecutionSchedule(ExecutionSchedule
                .builder()
                .name("Test")
                .enabled(true)
                .nodeName(nodeInfo.getThisNodeName())
                .schedule(Schedule
                        .builder()
                        .type(ScheduleType.CRON)
                        .expression("* * * * * ?")
                        .build())
                .contiguous(true)
                .scheduleBounds(ScheduleBounds
                        .builder()
                        .startTimeMs(now)
                        .endTimeMs(now)
                        .build())
                .owningDoc(docRef)
                .build());

        assertThat(executionSchedule).isNotNull();

        // Now run the search process.
        scheduledExecutorService.exec(analyticsExecutor);

        return executionSchedule;
    }

    private void basicTest(final String query,
                           final int expectedStreams,
                           final int expectedRecords) {
        final AnalyticRuleDoc analyticRuleDoc = ruleBuilder()
                .query(query)
                .build();
        final ExecutionSchedule executionSchedule = createScheduleAndRun(writeRule(analyticRuleDoc));

        // As we have created alerts ensure we now have more streams.
        testDetectionsStream(expectedStreams, expectedRecords);

        // Get execution history.
        final ExecutionHistoryRequest request = new ExecutionHistoryRequest(
                PageRequest.createDefault(),
                Collections.emptyList(),
                executionSchedule);
        ResultPage<ExecutionHistory> resultPage = executionScheduleDao.fetchExecutionHistory(request);
        assertThat(resultPage.size()).isOne();

        // Delete execution history.

        // First make sure we don't delete the current history if the age is the same as the current time.
        executionScheduleDao.deleteOldExecutionHistory(
                Instant.ofEpochMilli(resultPage.getValues().getFirst().getExecutionTimeMs()));
        resultPage = executionScheduleDao.fetchExecutionHistory(request);
        assertThat(resultPage.size()).isOne();

        // Now delete all old history items.
        executionScheduleDao.deleteOldExecutionHistory(Instant.now().plusMillis(1));
        resultPage = executionScheduleDao.fetchExecutionHistory(request);
        assertThat(resultPage.size()).isZero();
    }
}
