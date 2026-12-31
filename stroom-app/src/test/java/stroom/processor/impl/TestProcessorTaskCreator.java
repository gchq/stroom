/*
 * Copyright 2019 Crown Copyright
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

package stroom.processor.impl;


import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.entity.shared.ExpressionCriteria;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.api.ProcessorFilterService;
import stroom.processor.api.ProcessorTaskService;
import stroom.processor.impl.ProgressMonitor.Phase;
import stroom.processor.shared.CreateProcessFilterRequest;
import stroom.processor.shared.FeedDependencies;
import stroom.processor.shared.FeedDependency;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.ProcessorFilterTracker;
import stroom.processor.shared.ProcessorType;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.StroomQLLiterals;
import stroom.task.api.SimpleTaskContext;
import stroom.test.AbstractCoreIntegrationTest;
import stroom.test.CommonTestScenarioCreator;
import stroom.test.common.util.test.FileSystemTestUtil;
import stroom.util.date.DateUtil;
import stroom.util.shared.time.SimpleDuration;
import stroom.util.shared.time.TimeUnit;
import stroom.util.time.StroomDuration;

import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestProcessorTaskCreator extends AbstractCoreIntegrationTest {

    public static final Logger LOGGER = LoggerFactory.getLogger(TestProcessorTaskCreator.class);

    @Inject
    private CommonTestScenarioCreator commonTestScenarioCreator;
    @Inject
    private ProcessorTaskCreatorImpl processorTaskCreator;
    @Inject
    private ProcessorTaskService processorTaskService;
    @Inject
    private ProcessorTaskDeleteExecutor streamTaskDeleteExecutor;
    @Inject
    private MetaService metaService;
    @Inject
    private ProcessorFilterService processorFilterService;
    @Inject
    private ProcessorConfig processorConfig;
    @Inject
    private ProcessorFilterDao processorFilterDao;

    @Test
    void testBasic() {
        final String feedName = FileSystemTestUtil.getUniqueTestString();

        commonTestScenarioCreator.createSample2LineRawFile(feedName, StreamTypeNames.RAW_EVENTS);
        assertThat(processorTaskService.find(new ExpressionCriteria()).size()).isZero();
        final List<Meta> streams = metaService.find(new FindMetaCriteria()).getValues();
        assertThat(streams.size()).isEqualTo(1);
        final Meta meta = streams.getFirst();

        ExpressionOperator expression = ExpressionOperator.builder().build();
        runSelectMetaQuery(expression, 1);

        expression = ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feedName).build();
        runSelectMetaQuery(expression, 1);

        expression = ExpressionOperator.builder()
                .addTextTerm(MetaFields.EFFECTIVE_TIME, Condition.EQUALS,
                        DateUtil.createNormalDateTimeString(meta.getEffectiveMs())).build();
        runSelectMetaQuery(expression, 1);

        expression = ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, "otherFed").build();
        runSelectMetaQuery(expression, 0);

        expression = ExpressionOperator.builder()
                .addDocRefTerm(MetaFields.PIPELINE, Condition.IS_DOC_REF,
                        new DocRef(PipelineDoc.TYPE, "1234")).build();
        runSelectMetaQuery(expression, 0);

        // Check DB cleanup.
        expression = ExpressionOperator.builder().build();
        runSelectMetaQuery(expression, 1);
        streamTaskDeleteExecutor.delete(Instant.EPOCH);
        runSelectMetaQuery(expression, 1);
    }

    @Test
    void testBasicTaskCreation() {
        final DocRef pipeline = DocRef
                .builder()
                .type(PipelineDoc.TYPE)
                .uuid(UUID.randomUUID().toString())
                .name("test")
                .build();
        final String eventFeed = FileSystemTestUtil.getUniqueTestString();

        final Instant refTime = Instant.parse("2000-01-01T00:00:00.000Z");
        commonTestScenarioCreator.createSample2LineRawFile(
                eventFeed,
                StreamTypeNames.RAW_EVENTS,
                refTime);

        assertThat(processorTaskService.find(new ExpressionCriteria()).size()).isZero();
        final List<Meta> streams = metaService.find(new FindMetaCriteria()).getValues();
        assertThat(streams.size()).isEqualTo(1);

        // Now create the processor filter using the find stream criteria.
        final QueryData findStreamQueryData = QueryData.builder()
                .dataSource(MetaFields.STREAM_STORE_DOC_REF)
                .expression(ExpressionOperator.builder()
                        .addTextTerm(MetaFields.TYPE, ExpressionTerm.Condition.EQUALS, StreamTypeNames.RAW_EVENTS)
                        .build())
                .build();
        final CreateProcessFilterRequest request = CreateProcessFilterRequest
                .builder()
                .processorType(ProcessorType.PIPELINE)
                .pipeline(pipeline)
                .queryData(findStreamQueryData)
                .autoPriority(true)
                .enabled(true)
                .minMetaCreateTimeMs(0L)
                .maxMetaCreateTimeMs(Long.MAX_VALUE)
                .build();
        final ProcessorFilter filter = processorFilterService.create(request);

        // Create tasks.
        createTasks(filter);

        assertThat(taskCount()).isEqualTo(1);
    }

    // A filter of typed terms chooses exactly the streams that they match, by the database, and one with a condition
    // item, which the database can't work out, is refused when it is saved.
    @Test
    void typedFilterMakesTasksForTheStreamsItChoosesAndAConditionItemIsRefused() {
        final DocRef pipeline = DocRef
                .builder()
                .type(PipelineDoc.TYPE)
                .uuid(UUID.randomUUID().toString())
                .name("test")
                .build();
        final String chosenFeed = FileSystemTestUtil.getUniqueTestString();
        final String otherFeed = FileSystemTestUtil.getUniqueTestString();
        final Instant refTime = Instant.parse("2000-01-01T00:00:00.000Z");
        commonTestScenarioCreator.createSample2LineRawFile(chosenFeed, StreamTypeNames.RAW_EVENTS, refTime);
        commonTestScenarioCreator.createSample2LineRawFile(otherFeed, StreamTypeNames.RAW_EVENTS, refTime);
        assertThat(taskCount()).isZero();

        final ExpressionOperator typed = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field(MetaFields.FEED.getFldName())
                        .condition(Condition.IN)
                        .literal(StroomQLLiterals.list(List.of(
                                StroomQLLiterals.quote(chosenFeed),
                                StroomQLLiterals.quote("NO_SUCH_FEED"))))
                        .build())
                .addTerm(ExpressionTerm.builder()
                        .field(MetaFields.TYPE.getFldName())
                        .condition(Condition.EQUALS)
                        .literal(StroomQLLiterals.quote(StreamTypeNames.RAW_EVENTS))
                        .build())
                .build();
        createTasks(processorFilterService.create(filterRequest(pipeline, typed)));

        assertThat(taskCount()).isEqualTo(1);

        final ExpressionOperator withCondition = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("lowerCase(Feed) = 'a'")
                        .fields(List.of(MetaFields.FEED.getFldName()))
                        .build())
                .build();
        assertThatThrownBy(() -> processorFilterService.create(filterRequest(pipeline, withCondition)))
                .hasMessageContaining("A processor filter can't have the condition 'lowerCase(Feed) = 'a''");
    }

    // A filter saved with a condition item before they were refused can still be disabled and re-prioritised, but
    // its expression can't be changed to another with one.
    @Test
    void storedFilterWithAConditionItemCanStillBeDisabled() {
        final DocRef pipeline = DocRef
                .builder()
                .type(PipelineDoc.TYPE)
                .uuid(UUID.randomUUID().toString())
                .name("test")
                .build();
        final ProcessorFilter filter = processorFilterService.create(filterRequest(pipeline,
                ExpressionOperator.builder().build()));
        final ExpressionOperator withCondition = ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder()
                        .expression("lowerCase(Feed) = 'a'")
                        .fields(List.of(MetaFields.FEED.getFldName()))
                        .build())
                .build();
        // Saved as before condition items were refused.
        final ProcessorFilter stored = processorFilterDao.update(filter.copy()
                .queryData(filter.getQueryData().copy().expression(withCondition).build())
                .build());

        processorFilterService.setEnabled(stored.getId(), false);
        processorFilterService.setPriority(stored.getId(), 5);

        final ProcessorFilter disabled = processorFilterService.fetch(stored.getId()).orElseThrow();
        assertThat(disabled.isEnabled()).isFalse();
        assertThat(disabled.getPriority()).isEqualTo(5);
        final ExpressionOperator changed = withCondition.copy()
                .addTerm(ExpressionTerm.equals(MetaFields.FEED.getFldName(), "B"))
                .build();
        assertThatThrownBy(() -> processorFilterService.update(disabled.copy()
                .queryData(disabled.getQueryData().copy().expression(changed).build())
                .build()))
                .hasMessageContaining("A processor filter can't have the condition");
    }

    private static CreateProcessFilterRequest filterRequest(final DocRef pipeline,
                                                            final ExpressionOperator expression) {
        return CreateProcessFilterRequest
                .builder()
                .processorType(ProcessorType.PIPELINE)
                .pipeline(pipeline)
                .queryData(QueryData.builder()
                        .dataSource(MetaFields.STREAM_STORE_DOC_REF)
                        .expression(expression)
                        .build())
                .autoPriority(true)
                .enabled(true)
                .minMetaCreateTimeMs(0L)
                .maxMetaCreateTimeMs(Long.MAX_VALUE)
                .build();
    }

    @Test
    void testLaggedMaxMetaId() {
        // Ensure we can create tasks immediately after changes.
        processorConfig.setSkipNonProducingFiltersDuration(StroomDuration.ZERO);
        processorConfig.setUseMaxMetaIdFromPreviousPoll(true);

        final DocRef pipeline = DocRef
                .builder()
                .type(PipelineDoc.TYPE)
                .uuid(UUID.randomUUID().toString())
                .name("test")
                .build();
        final String eventFeed = FileSystemTestUtil.getUniqueTestString();
        final Instant refTime = Instant.parse("2000-01-01T00:00:00.000Z");

        final Meta meta = commonTestScenarioCreator.createSample2LineRawFile(
                eventFeed,
                StreamTypeNames.RAW_EVENTS,
                refTime);

        final QueryData findStreamQueryData = QueryData.builder()
                .dataSource(MetaFields.STREAM_STORE_DOC_REF)
                .expression(ExpressionOperator.builder()
                        .addTextTerm(MetaFields.TYPE, ExpressionTerm.Condition.EQUALS, StreamTypeNames.RAW_EVENTS)
                        .build())
                .build();
        final ProcessorFilter filter = processorFilterService.create(CreateProcessFilterRequest
                .builder()
                .processorType(ProcessorType.PIPELINE)
                .pipeline(pipeline)
                .queryData(findStreamQueryData)
                .autoPriority(true)
                .enabled(true)
                .minMetaCreateTimeMs(0L)
                .maxMetaCreateTimeMs(Long.MAX_VALUE)
                .build());

        // The first poll has no previous max meta id to bound task creation with, so it must create
        // nothing and only establish the max for subsequent polls to use.
        pollForTasks(filter);
        assertThat(taskCount()).isZero();
        assertThat(getTracker(filter).getPrevMaxMetaId()).isEqualTo(meta.getId());
        // It must not have moved the tracker on, or we would skip the whole meta table.
        assertThat(getTracker(filter).getMinMetaId()).isZero();

        // The second poll bounds task creation with the max established by the first.
        pollForTasks(filter);
        assertThat(taskCount()).isEqualTo(1);

        // A meta that arrives after the last poll read the max id is not picked up until a further poll
        // has established a max that includes it. This is what gives a meta that was inserted but not
        // yet committed time to become visible before the tracker moves past it.
        final Meta laterMeta = commonTestScenarioCreator.createSample2LineRawFile(
                eventFeed,
                StreamTypeNames.RAW_EVENTS,
                refTime.plusMillis(1));

        pollForTasks(filter);
        assertThat(taskCount()).isEqualTo(1);
        assertThat(getTracker(filter).getPrevMaxMetaId()).isEqualTo(laterMeta.getId());
        // The tracker must not have jumped over the new meta.
        assertThat(getTracker(filter).getMinMetaId()).isEqualTo(meta.getId() + 1);

        pollForTasks(filter);
        assertThat(taskCount()).isEqualTo(2);
    }

    @Test
    void testFeedDependency() {
        // Ensure we can create tasks immediately after changes.
        processorConfig.setSkipNonProducingFiltersDuration(StroomDuration.ZERO);

        final DocRef pipeline = DocRef
                .builder()
                .type(PipelineDoc.TYPE)
                .uuid(UUID.randomUUID().toString())
                .name("test")
                .build();
        final String refFeed = FileSystemTestUtil.getUniqueTestString();
        final String eventFeed = FileSystemTestUtil.getUniqueTestString();

        final Instant refTime = Instant.parse("2000-01-01T00:00:00.000Z");

        commonTestScenarioCreator.createSample2LineRawFile(
                refFeed,
                StreamTypeNames.REFERENCE,
                refTime);
        commonTestScenarioCreator.createSample2LineRawFile(
                eventFeed,
                StreamTypeNames.RAW_EVENTS,
                refTime.plusMillis(1));

        assertThat(processorTaskService.find(new ExpressionCriteria()).size()).isZero();
        List<Meta> streams = metaService.find(new FindMetaCriteria()).getValues();
        assertThat(streams.size()).isEqualTo(2);

        final FeedDependencies feedDependencies = FeedDependencies
                .builder()
                .feedDependencies(List.of(new FeedDependency(
                        UUID.randomUUID().toString(),
                        refFeed,
                        StreamTypeNames.REFERENCE)))
                .build();

        // Now create the processor filter using the find stream criteria.
        final QueryData findStreamQueryData = QueryData.builder()
                .dataSource(MetaFields.STREAM_STORE_DOC_REF)
                .expression(ExpressionOperator.builder()
                        .addTextTerm(MetaFields.TYPE, ExpressionTerm.Condition.EQUALS, StreamTypeNames.RAW_EVENTS)
                        .build())
                .feedDependencies(feedDependencies)
                .build();
        final CreateProcessFilterRequest request = CreateProcessFilterRequest
                .builder()
                .processorType(ProcessorType.PIPELINE)
                .pipeline(pipeline)
                .queryData(findStreamQueryData)
                .autoPriority(true)
                .enabled(true)
                .minMetaCreateTimeMs(0L)
                .maxMetaCreateTimeMs(Long.MAX_VALUE)
                .build();
        final ProcessorFilter filter = processorFilterService.create(request);

        // Create tasks.
        createTasks(filter);

        // Ensure no tasks were created.
        assertThat(taskCount()).isEqualTo(0);

        // Now add a newer ref feed and make sure tasks are created.
        commonTestScenarioCreator.createSample2LineRawFile(
                refFeed,
                StreamTypeNames.REFERENCE,
                refTime.plusMillis(1));
        streams = metaService.find(new FindMetaCriteria()).getValues();
        assertThat(streams.size()).isEqualTo(3);

        createTasks(filter);

        // Ensure a task was created.
        assertThat(taskCount()).isEqualTo(1);
    }

    @Test
    void testMinProcessingDelay() {
        // Ensure we can create tasks immediately after changes.
        processorConfig.setSkipNonProducingFiltersDuration(StroomDuration.ZERO);

        final DocRef pipeline = DocRef
                .builder()
                .type(PipelineDoc.TYPE)
                .uuid(UUID.randomUUID().toString())
                .name("test")
                .build();
        final String eventFeed = FileSystemTestUtil.getUniqueTestString();
        final Instant now = Instant.now();

        // A stream old enough to get past a one day processing delay.
        commonTestScenarioCreator.createSample2LineRawFile(
                eventFeed,
                StreamTypeNames.RAW_EVENTS,
                now.minus(Duration.ofDays(2)));

        final FeedDependencies feedDependencies = FeedDependencies
                .builder()
                .minProcessingDelay(SimpleDuration.builder()
                        .time(1)
                        .timeUnit(TimeUnit.DAYS)
                        .build())
                .build();
        final QueryData findStreamQueryData = QueryData.builder()
                .dataSource(MetaFields.STREAM_STORE_DOC_REF)
                .expression(ExpressionOperator.builder()
                        .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.RAW_EVENTS)
                        .build())
                .feedDependencies(feedDependencies)
                .build();
        final CreateProcessFilterRequest request = CreateProcessFilterRequest
                .builder()
                .processorType(ProcessorType.PIPELINE)
                .pipeline(pipeline)
                .queryData(findStreamQueryData)
                .autoPriority(true)
                .enabled(true)
                .minMetaCreateTimeMs(0L)
                .maxMetaCreateTimeMs(Long.MAX_VALUE)
                .build();
        final ProcessorFilter filter = processorFilterService.create(request);

        // The old enough stream gets a task.
        final ProgressMonitor processingMonitor = createTasks(filter);
        assertThat(taskCount()).isEqualTo(1);
        assertThat(getReport(processingMonitor))
                .doesNotContain(Phase.WAIT_FOR_READY_STREAMS.getPhaseName());

        final long minMetaIdAfterProcessing = getTracker(filter).getMinMetaId();
        assertThat(minMetaIdAfterProcessing).isGreaterThan(0L);

        // Now add a stream that is too new to get past the delay.
        commonTestScenarioCreator.createSample2LineRawFile(
                eventFeed,
                StreamTypeNames.RAW_EVENTS,
                now);

        final ProgressMonitor waitingMonitor = createTasks(filter);

        // No task for the stream we aren't allowed to process yet, and the tracker stays where it is. Winding
        // it back would make us create tasks for every stream all over again.
        assertThat(taskCount()).isEqualTo(1);
        // The filter reports that it is waiting rather than saying nothing at all about what it did.
        assertThat(getReport(waitingMonitor))
                .contains(Phase.WAIT_FOR_READY_STREAMS.getPhaseName());
        assertThat(getTracker(filter).getMinMetaId()).isEqualTo(minMetaIdAfterProcessing);
    }

    private ProgressMonitor createTasks(final ProcessorFilter filter) {
        // These tests create tasks in a single poll, so they can't afford to spend one establishing the
        // max meta id. testLaggedMaxMetaId() covers the lagged behaviour itself.
        processorConfig.setUseMaxMetaIdFromPreviousPoll(false);
        return pollForTasks(filter);
    }

    private ProgressMonitor pollForTasks(final ProcessorFilter filter) {
        final ProgressMonitor progressMonitor = new ProgressMonitor(1);
        processorTaskCreator.createTasksForFilter(
                new SimpleTaskContext(),
                filter,
                progressMonitor,
                100,
                new LongAdder(),
                processorConfig);
        return progressMonitor;
    }

    private String getReport(final ProgressMonitor progressMonitor) {
        return progressMonitor.getFullReport("test", null, true, true, true);
    }

    private ProcessorFilterTracker getTracker(final ProcessorFilter filter) {
        return processorFilterService.fetch(filter.getId())
                .orElseThrow()
                .getProcessorFilterTracker();
    }

    private int taskCount() {
        return processorTaskService.find(ExpressionCriteria.criteriaBuilder().build()).size();
    }

    private void runSelectMetaQuery(final ExpressionOperator expression,
                                    final int expected) {
        final long maxId = metaService.getMaxId().orElse(0L);
        assertThat(processorTaskCreator.runSelectMetaQuery(expression,
                0,
                maxId,
                null,
                null,
                null,
                false,
                100).size()).isEqualTo(expected);
    }

//    @Test
//    void testDeleteQuery() {
//        streamTaskDeleteExecutor.delete(0);
//    }
//
//    @Disabled //performance test to compare time
//    @Test
//    void testMultiInsertPerformance() throws SQLException {
////
////        /*
////        create table insert_test (
////            id INT,
////            col2 varchar(255),
////            col3 varchar(255),
////            col4 varchar(255),
////            col5 varchar(255),
////            col6 varchar(255),
////            col7 varchar(255),
////            col8 varchar(255),
////            col9 varchar(255),
////            col10 varchar(255),
////            col11 varchar(255)
////        );
////         */
////
////        stroomEntityManager.executeNativeUpdate(new SqlBuilder("delete from insert_test"));
////        stroomEntityManager.executeNativeUpdate(new SqlBuilder("delete from insert_test2"));
////        stroomEntityManager.executeNativeUpdate(new SqlBuilder("delete from insert_test3"));
////
////        SqlBuilder singleStmt = new SqlBuilder();
////        singleStmt.append(
// "insert into insert_test (id, col2, col3, col4, col5, col6, col7, col8, col9, col10, col11)")
////                .append(" values (")
////                .arg(1).append(",")
////                .arg("col2 text").append(",")
////                .arg("col3 text").append(",")
////                .arg("col4 text").append(",")
////                .arg("col5 text").append(",")
////                .arg("col6 text").append(",")
////                .arg("col7 text").append(",")
////                .arg("col8 text").append(",")
////                .arg("col9 text").append(",")
////                .arg("col10 text").append(",")
////                .arg("col11 text")
////                .append(")");
////
////        LOGGER.info("Inserting records one by one");
////
////        LOGGER.info("SQL: {}", singleStmt.toString());
////
////        int n = 10_000;
////        int batchSize = 1;
////
////        Instant startTime = Instant.now();
////
////        IntStream.rangeClosed(1, n).forEach(i -> {
////            Object[] args = {i, "x", "x", "x", "x", "x", "x", "x", "x", "x", "x"};
////            SqlBuilder stmt = new SqlBuilder(singleStmt.toString(), args);
//////            dumpSqlBuilder(stmt);
////            stroomEntityManager.executeNativeUpdate(stmt);
////        });
////
////        LOGGER.info("Finished {} inserts in {}", n, Duration.between(startTime, Instant.now()));
////        LOGGER.info("Batch size: {}", batchSize);
////
////        SqlBuilder multiStmt = null;
////        String header =
// "insert into insert_test2 (id, col2, col3, col4, col5, col6, col7, col8, col9, col10, col11) values ";
////
////        int qryCnt = 0;
////        startTime = Instant.now();
////
////        for (int i = 1; i <= n; i++) {
////            if (multiStmt == null) {
////                multiStmt = new SqlBuilder();
////                multiStmt.append(header);
////            }
////            multiStmt
////                    .append("(")
////                    .arg(i).append(",")
////                    .arg("col2 text").append(",")
////                    .arg("col3 text").append(",")
////                    .arg("col4 text").append(",")
////                    .arg("col5 text").append(",")
////                    .arg("col6 text").append(",")
////                    .arg("col7 text").append(",")
////                    .arg("col8 text").append(",")
////                    .arg("col9 text").append(",")
////                    .arg("col10 text").append(",")
////                    .arg("col11 text")
////                    .append(")");
////
////            if (i % batchSize == 0) {
////                try {
////                    stroomEntityManager.executeNativeUpdate(multiStmt);
////                    qryCnt++;
////                } catch (final RuntimeException e) {
////                    dumpSqlBuilder(multiStmt);
////                    throw e;
////                }
////                multiStmt = null;
////            } else {
////                multiStmt.append(",");
////            }
////        }
////
////        String header3 =
// "insert into insert_test3 (id, col2, col3, col4, col5, col6, col7, col8, col9, col10, col11) values ";
////        qryCnt = 0;
////        StringBuilder stringBuilder = null;
////        List<Object> args = null;
////        startTime = Instant.now();
////
////        try (final Connection connection = connectionProvider.getConnection()) {
////            for (int i = 1; i <= n; i++) {
////                if (stringBuilder == null) {
////                    stringBuilder = new StringBuilder();
////                    stringBuilder.append(header3);
////                    args = new ArrayList<>();
////                }
////
////                args.add(i);
////                args.add("col2 text");
////                args.add("col3 text");
////                args.add("col4 text");
////                args.add("col5 text");
////                args.add("col6 text");
////                args.add("col7 text");
////                args.add("col8 text");
////                args.add("col9 text");
////                args.add("col10 text");
////                args.add("col11 text");
////
////                stringBuilder.append("(?,?,?,?,?,?,?,?,?,?,?)");
////
////                if (i % batchSize == 0) {
////                    try {
////                        final int count = ConnectionUtil.executeUpdate(
////                                connection,
////                                stringBuilder.toString(),
////                                args);
////
////                        qryCnt++;
////                    } catch (final RuntimeException e) {
////                        dumpStringBuilder(stringBuilder, args);
////                        throw e;
////                    }
////                    stringBuilder = null;
////                    args = null;
////                } else {
////                    stringBuilder.append(",");
////                }
////            }
////        }
////
////        LOGGER.info("Finished {} direct multi inserts in {}", qryCnt, Duration.between(startTime, Instant.now()));
//    }
//
////    private void dumpSqlBuilder(final SqlBuilder sqlBuilder) {
////
////        String argsStr = StreamSupport.stream(sqlBuilder.getArgs().spliterator(), false)
////                .map(Object::toString)
////                .map(str -> "\"" + str + "\"")
////                .collect(Collectors.joining(","));
////        LOGGER.info("SQL: [{}], args [{}]", sqlBuilder.toString(), argsStr);
////    }
//
//    private void dumpStringBuilder(final StringBuilder stringBuilder, List<Object> args) {
//
//        String argsStr = args.stream()
//                .map(Object::toString)
//                .map(str -> "\"" + str + "\"")
//                .collect(Collectors.joining(","));
//        LOGGER.info("SQL: [{}], args [{}]", stringBuilder.toString(), argsStr);
//    }
}
