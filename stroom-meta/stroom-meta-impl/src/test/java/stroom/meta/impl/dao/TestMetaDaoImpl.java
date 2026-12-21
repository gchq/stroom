/*
 * Copyright 2020 Crown Copyright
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

package stroom.meta.impl.dao;

import stroom.cache.impl.CacheModule;
import stroom.cluster.lock.mock.MockClusterLockModule;
import stroom.collection.mock.MockCollectionModule;
import stroom.data.retention.api.DataRetentionRuleAction;
import stroom.data.retention.api.RetentionRuleOutcome;
import stroom.data.retention.shared.DataRetentionRule;
import stroom.data.shared.StreamTypeNames;
import stroom.db.util.JooqUtil;
import stroom.dictionary.mock.MockWordListProviderModule;
import stroom.docref.DocRef;
import stroom.docstore.mock.MockDocFinderModule;
import stroom.entity.shared.ExpressionCriteria;
import stroom.feed.shared.FeedDoc;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.EffectiveMeta;
import stroom.meta.api.EffectiveMetaDataCriteria;
import stroom.meta.api.MetaProperties;
import stroom.meta.impl.MetaServiceConfig;
import stroom.meta.impl.db.MetaDbConnProvider;
import stroom.meta.impl.db.MetaDbModule;
import stroom.meta.impl.db.jooq.tables.MetaFeed;
import stroom.meta.impl.db.jooq.tables.MetaProcessor;
import stroom.meta.impl.db.jooq.tables.MetaType;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaExpressionUtil;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.SelectionSummary;
import stroom.meta.shared.SimpleMeta;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDuration;
import stroom.security.mock.MockSecurityContextModule;
import stroom.task.mock.MockTaskModule;
import stroom.test.common.MockMetricsModule;
import stroom.test.common.TestUtil;
import stroom.test.common.util.db.DbTestModule;
import stroom.util.Period;
import stroom.util.logging.AsciiTable;
import stroom.util.logging.AsciiTable.Column;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.ResultPage;
import stroom.util.shared.time.TimeUnit;
import stroom.util.time.TimePeriod;

import com.google.common.base.Strings;
import com.google.inject.AbstractModule;
import com.google.inject.Guice;
import com.google.inject.TypeLiteral;
import io.vavr.Tuple;
import jakarta.inject.Inject;
import org.jooq.Record1;
import org.jooq.Record9;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class TestMetaDaoImpl {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestMetaDaoImpl.class);

    private static final String RAW_STREAM_TYPE_NAME = "RAW_TEST_STREAM_TYPE";
    private static final String PROCESSED_STREAM_TYPE_NAME = "TEST_STREAM_TYPE";
    private static final String RAW_REF_STREAM_TYPE_NAME = "RAW_REF_STREAM_TYPE";
    private static final String REF_STREAM_TYPE_NAME = StreamTypeNames.REFERENCE;

    private static final String TEST1_FEED_NAME = "TEST1";
    private static final String TEST2_FEED_NAME = "TEST2";
    private static final String TEST3_FEED_NAME = "TEST3";
    private static final String REF1_FEED_NAME = "REF1";

    private static final DocRef TEST1_FEED =
            new DocRef(FeedDoc.TYPE, UUID.randomUUID().toString(), TEST1_FEED_NAME);
    private static final DocRef TEST2_FEED =
            new DocRef(FeedDoc.TYPE, UUID.randomUUID().toString(), TEST2_FEED_NAME);
    private static final DocRef TEST3_FEED =
            new DocRef(FeedDoc.TYPE, UUID.randomUUID().toString(), TEST3_FEED_NAME);
    private static final DocRef REF1_FEED =
            new DocRef(FeedDoc.TYPE, UUID.randomUUID().toString(), REF1_FEED_NAME);

    private static final stroom.meta.impl.db.jooq.tables.Meta META_M = MetaDaoImpl.META_M;
    private static final MetaFeed META_FEED_F = MetaDaoImpl.META_FEED_F;
    private static final MetaProcessor META_PROCESSOR_P = MetaDaoImpl.META_PROCESSOR_P;
    private static final MetaType META_TYPE_T = MetaDaoImpl.META_TYPE_T;

    @Inject
    private Cleanup cleanup;
    @Inject
    private MetaDaoImpl metaDao;
    @Inject
    private MetaDbConnProvider metaDbConnProvider;

    private MetaServiceConfig metaServiceConfigSpy = Mockito.spy(new MetaServiceConfig());

    private int totalMetaCount = 0;
    private int test1FeedCount = 0;
    private int test2FeedCount = 0;
    private int test3FeedCount = 0;

    @BeforeEach
    void setup() {
        final AbstractModule localModule = new AbstractModule() {
            @Override
            protected void configure() {
                bind(MetaServiceConfig.class)
                        .toInstance(metaServiceConfigSpy);
            }
        };
        Guice.createInjector(
                        new MetaTestModule(),
                        new MetaDbModule(),
                        new MetaDaoModule(),
                        new MockClusterLockModule(),
                        new MockSecurityContextModule(),
                        new MockTaskModule(),
                        new MockCollectionModule(),
                        new MockWordListProviderModule(),
                        new MockMetricsModule(),
                        new CacheModule(),
                        new DbTestModule(),
                        new MockDocFinderModule(),
                        localModule
                )
                .injectMembers(this);

        populateDb();
    }

    private void populateDb() {
        // Delete everything`
        LOGGER.debug("Running cleanup");
        cleanup.cleanup();

        totalMetaCount = 0;
        test1FeedCount = 0;
        test2FeedCount = 0;

        LOGGER.debug("Populating DB");
        // Add some test data.
        for (int i = 0; i < 10; i++) {
            final Meta parent = metaDao.create(createRawProperties(TEST1_FEED_NAME));
            final Meta myMeta = metaDao.create(createProcessedProperties(parent, TEST1_FEED_NAME));

            final AttributeMap attributeMap = new AttributeMap();
            attributeMap.put(MetaFields.REC_READ.getFldName(), "" + 100 * i);
            attributeMap.put(MetaFields.REC_WRITE.getFldName(), "" + 10 * i);
            unlockWithAttributes(myMeta, attributeMap);
            totalMetaCount += 2; // parent + myMeta
            test1FeedCount += 2; // parent + myMeta
        }
        for (int i = 0; i < 10; i++) {
            final Meta parent = metaDao.create(createRawProperties(TEST2_FEED_NAME));
            final Meta myMeta = metaDao.create(createProcessedProperties(parent, TEST2_FEED_NAME));
            final AttributeMap attributeMap = new AttributeMap();
            attributeMap.put(MetaFields.REC_READ.getFldName(), "" + 1000 * i);
            attributeMap.put(MetaFields.REC_WRITE.getFldName(), "" + 100 * i);
            unlockWithAttributes(myMeta, attributeMap);
            totalMetaCount += 2; // parent + myMeta
            test2FeedCount += 2; // parent + myMeta
        }

        // Unlock all streams.
        unlockAllLockedStreams();
    }

    private int updateStatus(final Meta meta,
                             final Status currentStatus,
                             final Status newStatus,
                             final long statusTime,
                             final AttributeMap attributes) {
        return metaDao.updateStatus(
                meta.getId(),
                MetaExpressionUtil.createDataIdExpression(meta.getId()),
                currentStatus,
                newStatus,
                statusTime,
                attributes);
    }

    private ExpressionOperator feedExpression(final String feedName) {
        return ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feedName)
                .build();
    }

    private void unlockWithAttributes(final Meta meta, final AttributeMap attributes) {
        updateStatus(meta, Status.LOCKED, Status.UNLOCKED, Instant.now().toEpochMilli(), attributes);
    }

    private Meta getMeta(final Meta meta) {
        return metaDao.find(new FindMetaCriteria(MetaExpressionUtil.createDataIdExpression(meta.getId())))
                .getFirst();
    }

    private void unlockAllLockedStreams() {
        JooqUtil.context(metaDbConnProvider, context -> {
            final byte unlockedId = Status.UNLOCKED.getPrimitiveValue();
            final byte lockedId = Status.LOCKED.getPrimitiveValue();
            final int count = context.update(META_M)
                    .set(META_M.STATUS, unlockedId)
                    .set(META_M.STATUS_TIME, Instant.now().toEpochMilli())
                    .where(META_M.STATUS.eq(lockedId))
                    .execute();
            LOGGER.debug("Unlocked {} meta records", count);
        });
    }

    private List<EffectiveMeta> populateDbWithRefStreams(final Instant baseEffectiveTime) {


        final List<EffectiveMeta> effectiveMetaList = new ArrayList<>();
        // 10 raw + 10 cooked ref with effective times 1 day apart
        for (int i = 0; i < 10; i++) {

            final Meta parent = metaDao.create(createRawRefProperties(
                    REF1_FEED_NAME,
                    baseEffectiveTime.plus(i, ChronoUnit.DAYS)));
            final Meta myMeta = metaDao.create(createProcessedRefMetaProperties(parent, REF1_FEED_NAME));
            final EffectiveMeta effectiveMeta = new EffectiveMeta(myMeta);
            effectiveMetaList.add(effectiveMeta);

            final AttributeMap attributeMap = new AttributeMap();
            attributeMap.put(MetaFields.REC_READ.getFldName(), "" + 100 * i);
            attributeMap.put(MetaFields.REC_WRITE.getFldName(), "" + 10 * i);
            unlockWithAttributes(myMeta, attributeMap);
            totalMetaCount += 2; // parent + myMeta
            test1FeedCount += 2; // parent + myMeta
        }
        unlockAllLockedStreams();

        return effectiveMetaList;
    }

    private void makeCreateTimesOlder() {
        final long newCreateTimeMs = Instant.now().minus(1, ChronoUnit.DAYS).toEpochMilli();
        // Make sure all meta records are a day or so old
        JooqUtil.context(metaDbConnProvider, context -> {
            context
                    .update(META_M)
                    .set(META_M.CREATE_TIME, newCreateTimeMs)
                    .execute();
        });
    }

    @TestFactory
    Stream<DynamicTest> testLogicalDelete() {
        final TimePeriod allTimePeriod = TimePeriod.fromEpochTo(Instant.now());

        LOGGER.doIfDebugEnabled(this::dumpMetaTableToDebug);

        return TestUtil.buildDynamicTestStream()
                .withInputType(ExpressionOperator.class)
                .withOutputType(Integer.class)
                .withTestFunction(testCase -> {
                    final ExpressionOperator expressionOperator = testCase.getInput();
                    final List<DataRetentionRuleAction> ruleActions = buildRuleActions(expressionOperator);
                    return metaDao.logicalDelete(ruleActions, allTimePeriod);
                })
                .withSimpleEqualityAssertion()

                // Delete all
                .addCase(ExpressionOperator.builder().build(), totalMetaCount)

                // Delete one feed only
                .addCase(ExpressionOperator.builder()
                                .addTerm(createFeedTerm(TEST1_FEED, true))
                                .build(),
                        test1FeedCount)

                // Delete one feed that exists and one that doesn't
                .addCase(ExpressionOperator.builder()
                                .op(Op.OR)
                                .addTerm(createFeedTerm(TEST1_FEED, true))
                                .addTerm(createFeedTerm(TEST3_FEED, true))
                                .build(),
                        test1FeedCount)

                // Delete everything that is not feed3, i.e. all rows
                .addCase(ExpressionOperator.builder()
                                .op(Op.NOT)
                                .addTerm(createFeedTerm(TEST3_FEED, true))
                                .build(),
                        totalMetaCount)

                // Delete all processed by test1 pipeline
                .addCase(ExpressionOperator.builder()
                                .addTerm(createPipelineTerm(getPipelineUuid(TEST1_FEED.getName()), true))
                                .build(),
                        test1FeedCount / 2) // not the parent metas

                .withBeforeTestCaseAction(() -> {
                    populateDb();
                    makeCreateTimesOlder();
                })
                .build();
    }

    private void dumpMetaTableToDebug() {
        JooqUtil.context(metaDbConnProvider, context -> {
            final List<Record9<Long, Long, Long, Long, Byte, Integer, String, String, String>> metaRows = context
                    .select(
                            META_M.ID,
                            META_M.CREATE_TIME,
                            META_M.EFFECTIVE_TIME,
                            META_M.PARENT_ID,
                            META_M.STATUS,
                            META_M.FEED_ID,
                            META_FEED_F.NAME,
                            META_PROCESSOR_P.PIPELINE_UUID,
                            META_TYPE_T.NAME)
                    .from(META_M)
                    .straightJoin(META_FEED_F).on(META_M.FEED_ID.eq(META_FEED_F.ID))
                    .straightJoin(META_TYPE_T).on(META_M.TYPE_ID.eq(META_TYPE_T.ID))
                    .leftOuterJoin(META_PROCESSOR_P).on(META_M.PROCESSOR_ID.eq(META_PROCESSOR_P.ID))
                    .orderBy(META_M.ID)
                    .stream()
                    .toList();

            LOGGER.debug("meta rows:\n{}",
                    AsciiTable.builder(metaRows)
                            .withColumn(Column.of("Id", row -> row.get(META_M.ID)))
                            .withColumn(Column.of("Create Time", row ->
                                    Instant.ofEpochMilli(row.get(META_M.CREATE_TIME))
                                    + " (" + row.get(META_M.CREATE_TIME) + ")"))
                            .withColumn(Column.of("Effective Time", row ->
                                    Instant.ofEpochMilli(row.get(META_M.EFFECTIVE_TIME))
                                    + " (" + row.get(META_M.EFFECTIVE_TIME) + ")"))
                            .withColumn(Column.of("Parent Id", row -> row.get(META_M.PARENT_ID)))
                            .withColumn(Column.of("Status", row -> row.get(META_M.STATUS)))
                            .withColumn(Column.of("Feed", row ->
                                    row.get(META_FEED_F.NAME) + " (" + row.get(META_M.FEED_ID) + ")"))
                            .withColumn(Column.of("Pipe UUID", row -> row.get(META_PROCESSOR_P.PIPELINE_UUID)))
                            .withColumn(Column.of("Type Name", row -> row.get(META_TYPE_T.NAME)))
                            .build());
        });
    }


    private List<DataRetentionRuleAction> buildRuleActions(final ExpressionOperator expressionOperator) {
        final DataRetentionRuleAction dataRetentionRuleAction = new DataRetentionRuleAction(
                new DataRetentionRule(
                        1,
                        Instant.now().toEpochMilli(),
                        "My Rule",
                        true,
                        expressionOperator,
                        1,
                        TimeUnit.MINUTES,
                        false),
                RetentionRuleOutcome.DELETE);
        return List.of(dataRetentionRuleAction);
    }

    @TestFactory
    Stream<DynamicTest> testFind() {
        final AtomicInteger testNo = new AtomicInteger(1);
        return Stream.of(

                // Find all.
                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder().build(), totalMetaCount),

                // Find feed 1.
                makeTest(testNo.getAndIncrement(), MetaExpressionUtil.createFeedExpression(
                        TEST1_FEED_NAME), 20),

                // Find feed 2.
                makeTest(testNo.getAndIncrement(), MetaExpressionUtil.createFeedExpression(TEST2_FEED_NAME), 20),

                // Find both feeds.
                makeTest(testNo.getAndIncrement(), MetaExpressionUtil.createFeedsExpression(TEST1_FEED_NAME,
                        TEST2_FEED_NAME), totalMetaCount),

                // Find none.
                makeTest(testNo.getAndIncrement(), MetaExpressionUtil.createFeedsExpression(), 0),

                // Find with doc ref.
                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTerm(createFeedTerm(TEST1_FEED, true))
                        .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.UNLOCKED.getDisplayValue())
                        .build(), 20),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTerm(createFeedTerm(TEST1_FEED, true))
                        .addTerm(createFeedTerm(TEST2_FEED, true))
                        .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.UNLOCKED.getDisplayValue())
                        .build(), 0),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTerm(createFeedTerm(TEST1_FEED, true))
                        .addTerm(createFeedTerm(TEST2_FEED, true))
                        .build(), 0),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTerm(createFeedTerm(TEST1_FEED, true))
                        .addTerm(createFeedTerm(TEST2_FEED, false))
                        .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.UNLOCKED.getDisplayValue())
                        .build(), 20),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTerm(createFeedTerm(TEST1_FEED, false))
                        .addTerm(createFeedTerm(TEST2_FEED, true))
                        .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.UNLOCKED.getDisplayValue())
                        .build(), 20),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTerm(createFeedTerm(TEST1_FEED, false))
                        .addTerm(createFeedTerm(TEST2_FEED, false))
                        .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.UNLOCKED.getDisplayValue())
                        .build(), totalMetaCount),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTerm(createFeedTerm(TEST1_FEED, false))
                        .addTerm(createFeedTerm(TEST2_FEED, false))
                        .build(), totalMetaCount),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTerm(createFeedTerm(TEST1_FEED, false))
                        .addTerm(createFeedTerm(TEST2_FEED, false))
                        .addTerm(createFeedTerm(TEST3_FEED, false))
                        .build(), totalMetaCount),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTerm(createFeedTerm(TEST1_FEED, false))
                        .addTerm(createFeedTerm(TEST2_FEED, false))
                        .addTerm(createFeedTerm(TEST3_FEED, true))
                        .build(), 0),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                        .addTextTerm(MetaFields.TYPE, Condition.EQUALS, RAW_STREAM_TYPE_NAME)
                        .build(), 10),

                // Or tests.
                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addOperator(
                                ExpressionOperator.builder()
                                        .op(Op.OR)
                                        .addTerm(createFeedTerm(TEST1_FEED, true))
                                        .addTerm(createFeedTerm(TEST2_FEED, true))
                                        .build())
                        .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.UNLOCKED.getDisplayValue())
                        .build(), totalMetaCount),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addOperator(
                                ExpressionOperator.builder()
                                        .op(Op.OR)
                                        .addTerm(createFeedTerm(TEST1_FEED, true))
                                        .addTerm(createFeedTerm(TEST2_FEED, true))
                                        .build())
                        .build(), totalMetaCount),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addOperator(
                                ExpressionOperator.builder()
                                        .op(Op.OR)
                                        .addTerm(createFeedTerm(TEST1_FEED, true))
                                        .addTerm(createFeedTerm(TEST2_FEED, false))
                                        .build())
                        .build(), 20),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addOperator(
                                ExpressionOperator.builder()
                                        .op(Op.OR)
                                        .addTerm(createFeedTerm(TEST1_FEED, false))
                                        .addTerm(createFeedTerm(TEST2_FEED, false))
                                        .build())
                        .build(), totalMetaCount),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addOperator(
                                ExpressionOperator.builder()
                                        .op(Op.OR)
                                        .addTerm(createFeedTerm(TEST1_FEED, false))
                                        .addTerm(createFeedTerm(TEST2_FEED, false))
                                        .addTerm(createFeedTerm(TEST3_FEED, false))
                                        .build())
                        .build(), totalMetaCount),

                makeTest(testNo.getAndIncrement(), ExpressionOperator.builder()
                        .addOperator(
                                ExpressionOperator.builder()
                                        .op(Op.OR)
                                        .addTerm(createFeedTerm(TEST1_FEED, false))
                                        .addTerm(createFeedTerm(TEST2_FEED, false))
                                        .addTerm(createFeedTerm(TEST3_FEED, true))
                                        .build())
                        .build(), 0)
        ).sequential();
    }

    @Test
    void testComplexQuery() {
        final AttributeMap attributeMap = new AttributeMap();
        attributeMap.put(MetaFields.REC_READ.getFldName(), "" + 100);
        attributeMap.put(MetaFields.REC_WRITE.getFldName(), "" + 10);
        attributeMap.put(MetaFields.REC_ERROR.getFldName(), "" + 100);
        attributeMap.put(MetaFields.REC_FATAL.getFldName(), "" + 10);

        final Meta parent = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final Meta myMeta = metaDao.create(createErrorProperties(parent, TEST1_FEED_NAME));

        unlockWithAttributes(myMeta, attributeMap);

        // Unlock all streams.
        unlockAllLockedStreams();

        ExpressionOperator expression = ExpressionOperator.builder()
                .addTextTerm(MetaFields.STATUS, Condition.EQUALS, "Unlocked")
                .addDateTerm(MetaFields.CREATE_TIME, Condition.GREATER_THAN, "2000-01-01T00:00:00.000Z")
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.ERROR)
                .addIdTerm(MetaFields.ID, Condition.EQUALS, myMeta.getId())
                .build();
        ResultPage<Meta> resultPage = metaDao.find(new FindMetaCriteria(expression));
        assertThat(resultPage.size()).isOne();

        expression = ExpressionOperator.builder()
                .addTextTerm(MetaFields.STATUS, Condition.EQUALS, "Unlocked")
                .addDateTerm(MetaFields.CREATE_TIME, Condition.GREATER_THAN, "2000-01-01T00:00:00.000Z")
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.ERROR)
                .addIdTerm(MetaFields.ID, Condition.EQUALS, myMeta.getId())
                .addOperator(
                        ExpressionOperator.builder()
                                .op(Op.OR)
                                .addIdTerm(MetaFields.REC_ERROR, Condition.GREATER_THAN, 0)
                                .addIdTerm(MetaFields.REC_FATAL, Condition.GREATER_THAN, 0)
                                .build()
                )
                .build();
        resultPage = metaDao.find(new FindMetaCriteria(expression));
        assertThat(resultPage.size()).isOne();
    }

    private DynamicTest makeTest(final int testNo, final ExpressionOperator expression, final int expected) {
        return DynamicTest.dynamicTest(
                Strings.padStart(String.valueOf(testNo), 2, '0')
                + " - "
                + expression.toString(),
                () -> {
                    final ResultPage<Meta> resultPage = metaDao.find(new FindMetaCriteria(expression));
                    assertThat(resultPage.size()).isEqualTo(expected);
                });
    }

    private ExpressionTerm createFeedTerm(final DocRef feed, final boolean enabled) {
        return ExpressionTerm
                .builder()
                .field(MetaFields.FEED.getFldName())
                .condition(Condition.IS_DOC_REF)
                .docRef(feed)
                .enabled(enabled)
                .build();
    }

    private ExpressionTerm createPipelineTerm(final String pipelineUuid, final boolean enabled) {
        return ExpressionTerm
                .builder()
                .field(MetaFields.PIPELINE.getFldName())
                .condition(Condition.IS_DOC_REF)
                .docRef(PipelineDoc.buildDocRef().uuid(pipelineUuid).build())
                .enabled(enabled)
                .build();
    }

    // A typed term finds a feed or a status by exactly its name, with case and with a `*` as itself, where an untyped
    // one ignores case and reads wildcards.
    @Test
    void typedFeedAndStatusAreExact() {
        assertThat(findTyped(MetaFields.FEED, Condition.EQUALS, "'TEST1'")).isEqualTo(20);
        assertThat(findTyped(MetaFields.FEED, Condition.EQUALS, "'test1'")).isZero();
        assertThat(findTyped(MetaFields.FEED, Condition.EQUALS, "'TEST*'")).isZero();
        assertThat(findTyped(MetaFields.FEED, Condition.IN, "('TEST1', 'TEST2')")).isEqualTo(totalMetaCount);
        assertThat(findTyped(MetaFields.FEED, Condition.NOT_EQUALS, "'TEST1'")).isEqualTo(totalMetaCount - 20);
        assertThat(findTyped(MetaFields.STATUS, Condition.EQUALS, "'" + Status.UNLOCKED.getDisplayValue() + "'"))
                .isPositive();
        assertThat(findTyped(MetaFields.STATUS, Condition.EQUALS,
                "'" + Status.UNLOCKED.getDisplayValue().toUpperCase() + "'")).isZero();

        assertThat(metaDao.find(new FindMetaCriteria(MetaExpressionUtil.createFeedExpression("test1"))).size())
                .isEqualTo(20);
    }

    // Data for a feed named in another case puts that name in the feed cache, which a typed term doesn't use, as it
    // finds a feed by exactly its stored name.
    @Test
    void typedFeedIsTheStoredName() {
        metaDao.create(createRawProperties("test1"));

        final ResultPage<Meta> resultPage = metaDao.find(new FindMetaCriteria(ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field(MetaFields.FEED.getFldName())
                        .condition(Condition.EQUALS)
                        .literal("'test1'")
                        .build())
                .build()));

        assertThat(resultPage.getValues()).allSatisfy(meta -> assertThat(meta.getFeedName()).isEqualTo("test1"));
    }

    private int findTyped(final QueryField field, final Condition condition, final String literal) {
        return metaDao.find(new FindMetaCriteria(ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field(field.getFldName())
                                .condition(condition)
                                .literal(literal)
                                .build())
                        .build()))
                .size();
    }

    @Test
    void testExtendedFind() {
        ResultPage<Meta> resultPage = metaDao.find(new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(
                TEST1_FEED_NAME)));
        assertThat(resultPage.size())
                .isEqualTo(20);

        resultPage = metaDao.find(new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(TEST2_FEED_NAME)));
        assertThat(resultPage.size())
                .isEqualTo(20);

        resultPage = metaDao.find(new FindMetaCriteria(MetaExpressionUtil.createFeedsExpression(TEST1_FEED_NAME,
                TEST2_FEED_NAME)));
        assertThat(resultPage.size())
                .isEqualTo(totalMetaCount);

        resultPage = metaDao.find(new FindMetaCriteria(MetaExpressionUtil.createFeedsExpression()));
        assertThat(resultPage.size())
                .isEqualTo(0);

        final ExpressionOperator expression = ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder().op(Op.OR)
                        .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                        .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST2_FEED_NAME)
                        .build())
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, PROCESSED_STREAM_TYPE_NAME)
                .addTerm(MetaFields.REC_WRITE.getFldName(), Condition.EQUALS, "0")
                .addTerm(MetaFields.REC_READ.getFldName(), Condition.GREATER_THAN_OR_EQUAL_TO, "0")
                .build();

        System.err.println("About to find...");
        resultPage = metaDao.find(new FindMetaCriteria(expression));
        assertThat(resultPage.size())
                .isEqualTo(2);
    }

    @Test
    void testFindReprocess() {
        ResultPage<Meta> resultPage = metaDao.findReprocess(
                new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(TEST1_FEED_NAME)));
        assertThat(resultPage.size())
                .isEqualTo(10);

        resultPage = metaDao.findReprocess(new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(
                TEST2_FEED_NAME)));
        assertThat(resultPage.size())
                .isEqualTo(10);

        resultPage = metaDao.findReprocess(new FindMetaCriteria(MetaExpressionUtil.createFeedsExpression(
                TEST1_FEED_NAME,
                TEST2_FEED_NAME)));
        assertThat(resultPage.size())
                .isEqualTo(20);

        resultPage = metaDao.findReprocess(new FindMetaCriteria(MetaExpressionUtil.createFeedsExpression()));
        assertThat(resultPage.size())
                .isEqualTo(0);

        final ExpressionOperator expression = ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder().op(Op.OR)
                        .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                        .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST2_FEED_NAME)
                        .build())
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, RAW_STREAM_TYPE_NAME)
                .build();
        resultPage = metaDao.findReprocess(new FindMetaCriteria(expression));
        assertThat(resultPage.size())
                .isEqualTo(0);
    }

    @Test
    void testFindReprocess_ensureSingleParent() {
        final Meta parent = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final Meta processedMeta = metaDao.create(createProcessedProperties(parent, TEST1_FEED_NAME));
        final Meta errorMeta = metaDao.create(createErrorProperties(parent, TEST1_FEED_NAME));

        // Unlock all streams.
        unlockAllLockedStreams();

        ResultPage<Meta> resultPage = metaDao.findReprocess(
                new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(TEST1_FEED_NAME)));
        assertThat(resultPage.size())
                .isEqualTo(11);

        final ExpressionOperator expression = ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder().op(Op.OR)
                        .addIdTerm(MetaFields.ID, Condition.EQUALS, processedMeta.getId())
                        .addIdTerm(MetaFields.ID, Condition.EQUALS, errorMeta.getId())
                        .build())
                .build();
        resultPage = metaDao.findReprocess(new FindMetaCriteria(expression));
        assertThat(resultPage.size())
                .isOne();
    }

    @Test
    void testGetSelectionSummary() {
        SelectionSummary selectionSummary = metaDao.getSelectionSummary(new FindMetaCriteria(
                MetaExpressionUtil.createFeedExpression(TEST1_FEED_NAME)));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(20);
        assertThat(selectionSummary.getDistinctFeeds())
                .containsExactly(TEST1_FEED_NAME);
        assertThat(selectionSummary.getDistinctTypes())
                .containsExactlyInAnyOrder(RAW_STREAM_TYPE_NAME, PROCESSED_STREAM_TYPE_NAME);
        assertThat(selectionSummary.getDistinctStatuses())
                .containsExactlyInAnyOrder(Status.UNLOCKED.getDisplayValue());

        selectionSummary = metaDao.getSelectionSummary(new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(
                TEST2_FEED_NAME)));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(20);
        assertThat(selectionSummary.getDistinctFeeds())
                .containsExactly(TEST2_FEED_NAME);
        assertThat(selectionSummary.getDistinctTypes())
                .containsExactlyInAnyOrder(RAW_STREAM_TYPE_NAME, PROCESSED_STREAM_TYPE_NAME);
        assertThat(selectionSummary.getDistinctStatuses())
                .containsExactlyInAnyOrder(Status.UNLOCKED.getDisplayValue());

        selectionSummary = metaDao.getSelectionSummary(new FindMetaCriteria(MetaExpressionUtil.createFeedsExpression(
                TEST1_FEED_NAME,
                TEST2_FEED_NAME)));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(totalMetaCount);
        assertThat(selectionSummary.getDistinctFeeds())
                .containsExactlyInAnyOrder(TEST1_FEED_NAME, TEST2_FEED_NAME);
        assertThat(selectionSummary.getDistinctTypes())
                .containsExactlyInAnyOrder(RAW_STREAM_TYPE_NAME, PROCESSED_STREAM_TYPE_NAME);
        assertThat(selectionSummary.getDistinctStatuses())
                .containsExactlyInAnyOrder(Status.UNLOCKED.getDisplayValue());

        selectionSummary = metaDao.getSelectionSummary(
                new FindMetaCriteria(MetaExpressionUtil.createFeedsExpression()));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(0);

        dumpMetaTableToDebug();

        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, RAW_STREAM_TYPE_NAME)
                .build();
        selectionSummary = metaDao.getSelectionSummary(new FindMetaCriteria(expression));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(10);
        assertThat(selectionSummary.getDistinctFeeds())
                .containsExactly(TEST1_FEED_NAME);
        assertThat(selectionSummary.getDistinctTypes())
                .containsExactly(RAW_STREAM_TYPE_NAME);
        assertThat(selectionSummary.getDistinctStatuses())
                .containsExactlyInAnyOrder(Status.UNLOCKED.getDisplayValue());
    }

    @Test
    void testGetReprocessSelectionSummary() {
        SelectionSummary selectionSummary = metaDao.getReprocessSelectionSummary(
                new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(
                        TEST1_FEED_NAME)));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(10);

        selectionSummary = metaDao.getReprocessSelectionSummary(
                new FindMetaCriteria(MetaExpressionUtil.createFeedExpression(TEST2_FEED_NAME)));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(10);

        selectionSummary = metaDao.getReprocessSelectionSummary(
                new FindMetaCriteria(MetaExpressionUtil.createFeedsExpression(TEST1_FEED_NAME, TEST2_FEED_NAME)));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(20);

        selectionSummary = metaDao.getReprocessSelectionSummary(
                new FindMetaCriteria(MetaExpressionUtil.createFeedsExpression()));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(0);

        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, RAW_STREAM_TYPE_NAME)
                .build();
        selectionSummary = metaDao.getReprocessSelectionSummary(new FindMetaCriteria(expression));
        assertThat(selectionSummary.getItemCount())
                .isEqualTo(0);
    }

    @TestFactory
    Stream<DynamicTest> testGetEffectiveStreams() {
        final Instant baseEffectiveTime = LocalDateTime.of(2022, 1, 1, 1, 0)
                .toInstant(ZoneOffset.UTC);
        // Starting at the above time, creates 10 ref streams each a day apart
        final List<EffectiveMeta> allEffectiveMetaData = populateDbWithRefStreams(baseEffectiveTime);
        final Set<Instant> allTimes = allEffectiveMetaData.stream()
                .map(EffectiveMeta::getEffectiveMs)
                .map(Instant::ofEpochMilli)
                .collect(Collectors.toSet());

        final Instant time1 = baseEffectiveTime.plus(1, ChronoUnit.DAYS);
        final Instant time2 = baseEffectiveTime.plus(2, ChronoUnit.DAYS);
        final Instant time3 = baseEffectiveTime.plus(3, ChronoUnit.DAYS);

        LOGGER.doIfDebugEnabled(this::dumpMetaTableToDebug);

        return TestUtil.buildDynamicTestStream()
                .withInputTypes(Instant.class, Instant.class)
                .withWrappedOutputType(new TypeLiteral<Set<Instant>>() {
                })
                .withTestFunction(testCase -> {
                    final EffectiveMetaDataCriteria criteria = new EffectiveMetaDataCriteria(
                            new Period(testCase.getInput()._1.toEpochMilli(), testCase.getInput()._2.toEpochMilli()),
                            REF1_FEED_NAME,
                            REF_STREAM_TYPE_NAME);

                    return metaDao.getEffectiveStreams(criteria)
                            .stream()
                            .map(EffectiveMeta::getEffectiveMs)
                            .map(Instant::ofEpochMilli)
                            .collect(Collectors.toSet());
                })
                .withAssertions(testOutcome -> {
                    assertThat(testOutcome.getActualOutput())
                            .containsExactlyInAnyOrderElementsOf(testOutcome.getExpectedOutput());
                })
                .addNamedCase(
                        "No effective streams", // Range before all streams
                        Tuple.of(
                                baseEffectiveTime.minus(10, ChronoUnit.DAYS),
                                baseEffectiveTime.minus(5, ChronoUnit.DAYS)),
                        Collections.emptySet())
                .addNamedCase(
                        "No streams in range", // Will get one stream prior
                        Tuple.of(
                                time1.plusSeconds(5),
                                time1.plusSeconds(10)),
                        Set.of(time1))
                .addNamedCase(
                        "One in range", // Will get one stream prior + one in range
                        Tuple.of(
                                time1.plusSeconds(5),
                                time1.plusSeconds(5).plus(1, ChronoUnit.DAYS)),
                        Set.of(
                                time1,
                                time2))
                .addNamedCase(
                        "Two in range", // Will get one stream prior + two in range
                        Tuple.of(
                                time1.plusSeconds(5),
                                time1.plusSeconds(5).plus(2, ChronoUnit.DAYS)),
                        Set.of(
                                time1,
                                time2,
                                time3))
                .build();
    }

    @Test
    void testGetLogicallyDeleted() {
        final List<Meta> metaList = new ArrayList<>();
        final Instant baseTime = addDeletedData(metaList);

        final Instant threshold = baseTime
                .minus(2, ChronoUnit.DAYS)
                .plus(1, ChronoUnit.HOURS);

        final List<SimpleMeta> simpleMetas = metaDao.getLogicallyDeleted(threshold, 4, Collections.emptySet());

        assertThat(simpleMetas)
                .hasSize(4);

        assertThat(simpleMetas)
                .extracting(SimpleMeta::getId)
                .containsExactly(
                        metaList.get(2).getId(),
                        metaList.get(3).getId(),
                        metaList.get(4).getId(),
                        metaList.get(5).getId());

        assertThat(simpleMetas)
                .extracting(SimpleMeta::getFeedName)
                .containsOnly(TEST1_FEED_NAME);

        assertThat(simpleMetas)
                .extracting(SimpleMeta::getTypeName)
                .containsOnly(RAW_STREAM_TYPE_NAME);

        for (final SimpleMeta simpleMeta : simpleMetas) {
            assertThat(Instant.ofEpochMilli(simpleMeta.getStatusMs()))
                    .isBeforeOrEqualTo(threshold);
        }
    }

    @Test
    void testUpdateByCriteria() {
        Mockito.when(metaServiceConfigSpy.getMetaStatusUpdateBatchSize())
                .thenReturn(12);

        final FindMetaCriteria criteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .build());

        final FindMetaCriteria deletedCriteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.DELETED.getDisplayValue())
                .build());

        metaDao.updateStatus(criteria, Status.UNLOCKED, Status.DELETED, Instant.now().toEpochMilli(), false);

        final int expectedCount = 20;
        ResultPage<Meta> metaResultPage = metaDao.find(deletedCriteria);
        assertThat(metaResultPage.getValues())
                .hasSize(expectedCount);

        // Now re-run and nothing should change
        metaDao.updateStatus(criteria, Status.UNLOCKED, Status.DELETED, Instant.now().toEpochMilli(), false);

        metaResultPage = metaDao.find(deletedCriteria);
        assertThat(metaResultPage.getValues())
                .hasSize(expectedCount);

        dumpMetaTable();
    }

    @Test
    void testUpdateByCriteria_withMetaValPredicate() {
        Mockito.when(metaServiceConfigSpy.getMetaStatusUpdateBatchSize())
                .thenReturn(2);

        final FindMetaCriteria criteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .addIdTerm(MetaFields.REC_READ, Condition.LESS_THAN, 500)
                .addIdTerm(MetaFields.REC_WRITE, Condition.LESS_THAN, 50)
                .build());

        final FindMetaCriteria deletedCriteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .addIdTerm(MetaFields.REC_READ, Condition.LESS_THAN, 500)
                .addIdTerm(MetaFields.REC_WRITE, Condition.LESS_THAN, 50)
                .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.DELETED.getDisplayValue())
                .build());

        metaDao.updateStatus(criteria, Status.UNLOCKED, Status.DELETED, Instant.now().toEpochMilli(), false);

        final int expectedCount = 5;
        ResultPage<Meta> metaResultPage = metaDao.find(deletedCriteria);
        assertThat(metaResultPage.getValues())
                .hasSize(expectedCount);

        // Now re-run and nothing should change
        metaDao.updateStatus(criteria, Status.UNLOCKED, Status.DELETED, Instant.now().toEpochMilli(), false);

        metaResultPage = metaDao.find(deletedCriteria);
        assertThat(metaResultPage.getValues())
                .hasSize(expectedCount);

        dumpMetaTable();
    }

    @Test
    void testUpdateByCriteria_withProcessorAndMetaValPredicates() {
        Mockito.when(metaServiceConfigSpy.getMetaStatusUpdateBatchSize())
                .thenReturn(2);

        final FindMetaCriteria criteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .addTerm(createPipelineTerm(getPipelineUuid(TEST1_FEED_NAME), true))
                .addIdTerm(MetaFields.REC_READ, Condition.LESS_THAN, 500)
                .addIdTerm(MetaFields.REC_WRITE, Condition.LESS_THAN, 50)
                .build());

        final FindMetaCriteria deletedCriteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .addTerm(createPipelineTerm(getPipelineUuid(TEST1_FEED_NAME), true))
                .addIdTerm(MetaFields.REC_READ, Condition.LESS_THAN, 500)
                .addIdTerm(MetaFields.REC_WRITE, Condition.LESS_THAN, 50)
                .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.DELETED.getDisplayValue())
                .build());

        metaDao.updateStatus(criteria, Status.UNLOCKED, Status.DELETED, Instant.now().toEpochMilli(), false);

        final int expectedCount = 5;
        ResultPage<Meta> metaResultPage = metaDao.find(deletedCriteria);
        assertThat(metaResultPage.getValues())
                .hasSize(expectedCount);

        // Now re-run and nothing should change
        metaDao.updateStatus(criteria, Status.UNLOCKED, Status.DELETED, Instant.now().toEpochMilli(), false);

        metaResultPage = metaDao.find(deletedCriteria);
        assertThat(metaResultPage.getValues())
                .hasSize(expectedCount);

        dumpMetaTable();
    }

    @Test
    void testUpdateByCriteria_withProcessorPredicate() {
        Mockito.when(metaServiceConfigSpy.getMetaStatusUpdateBatchSize())
                .thenReturn(6);

        final FindMetaCriteria criteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .addTerm(createPipelineTerm(getPipelineUuid(TEST1_FEED_NAME), true))
                .build());

        final FindMetaCriteria deletedCriteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST1_FEED_NAME)
                .addTerm(createPipelineTerm(getPipelineUuid(TEST1_FEED_NAME), true))
                .addTextTerm(MetaFields.STATUS, Condition.EQUALS, Status.DELETED.getDisplayValue())
                .build());

        metaDao.updateStatus(criteria, Status.UNLOCKED, Status.DELETED, Instant.now().toEpochMilli(), false);

        final int expectedCount = 10;
        ResultPage<Meta> metaResultPage = metaDao.find(deletedCriteria);
        assertThat(metaResultPage.getValues())
                .hasSize(expectedCount);

        // Now re-run and nothing should change
        metaDao.updateStatus(criteria, Status.UNLOCKED, Status.DELETED, Instant.now().toEpochMilli(), false);

        metaResultPage = metaDao.find(deletedCriteria);
        assertThat(metaResultPage.getValues())
                .hasSize(expectedCount);

        dumpMetaTable();
    }

    @Test
    void testFindBatch_maxInsideBatch() {
        // meta contains ids 1 => 40
        final Long metaMinId = getMinMetaId();
        final long minId = metaMinId + 10;
        final Long maxId = minId + 4;
        final int batchSize = 10;

        final List<SimpleMeta> metaList = metaDao.findBatch(minId, maxId, batchSize);

        assertThat(metaList)
                .extracting(SimpleMeta::getId)
                .containsExactlyElementsOf(LongStream.rangeClosed(minId, maxId)
                        .boxed()
                        .toList());
    }

    @Test
    void testFindBatch_maxOutsideBatch() {
        // meta contains ids 1 => 40
        final Long metaMinId = getMinMetaId();
        final long minId = metaMinId + 10;
        final Long maxId = minId + 40;
        final int batchSize = 5;

        final List<SimpleMeta> metaList = metaDao.findBatch(minId, maxId, batchSize);

        assertThat(metaList)
                .extracting(SimpleMeta::getId)
                .containsExactlyElementsOf(LongStream.range(minId, minId + 5)
                        .boxed()
                        .toList());
    }

    @Test
    void testFindBatch_noMax() {

        // meta contains ids 1 => 40
        final Long metaMinId = getMinMetaId();
        final long minId = metaMinId + 10;
        final Long maxId = null;
        final int batchSize = 5;

        final List<SimpleMeta> metaList = metaDao.findBatch(minId, maxId, batchSize);

        assertThat(metaList)
                .extracting(SimpleMeta::getId)
                .containsExactlyElementsOf(LongStream.range(minId, minId + 5)
                        .boxed()
                        .toList());
    }

    @Test
    void testExists_none() {

        // meta contains 40 sequential ids
        final Long metaMinId = getMinMetaId();
        final long minId = metaMinId + 100; // outside valid ids

        final Set<Long> ids = metaDao.exists(LongStream.range(minId, minId + 5)
                .boxed()
                .collect(Collectors.toSet()));

        assertThat(ids)
                .isEmpty();
    }

    @Test
    void testExists_all() {

        // meta contains 40 sequential ids
        final Long metaMinId = getMinMetaId();
        final long minId = metaMinId; // outside valid ids

        final Set<Long> inputIds = LongStream.range(minId, minId + 5)
                .boxed()
                .collect(Collectors.toSet());

        final Set<Long> ids = metaDao.exists(inputIds);

        assertThat(ids)
                .containsExactlyInAnyOrderElementsOf(inputIds);
    }

    @Test
    void testExists_some() {

        // meta contains 40 sequential ids
        final Long metaMinId = getMinMetaId();
        final long minId = metaMinId; // outside valid ids

        final Set<Long> inputIds = LongStream.range(minId, minId + 50)
                .boxed()
                .collect(Collectors.toSet());

        final Set<Long> ids = metaDao.exists(inputIds);

        assertThat(ids)
                .containsExactlyInAnyOrderElementsOf(LongStream.range(metaMinId, metaMinId + 40)
                        .boxed()
                        .toList());

        assertThat(inputIds.containsAll(ids))
                .isTrue();
    }

    @Test
    void testSearch() {
        final List<QueryField> fields = MetaFields.getAllFields();

        for (final QueryField field : fields) {
            final FieldIndex fieldIndex = new FieldIndex();
            fieldIndex.create(field.getFldName());

            final AtomicInteger count = new AtomicInteger();
            metaDao.search(new ExpressionCriteria(), fieldIndex, values -> {
                count.incrementAndGet();
                assertThat(values.length).isEqualTo(1);
            });
            assertThat(count.get()).isEqualTo(40);
        }
    }

    @Test
    void testAttributeColumnsCoverNumericExtendedFields() {
        // The text extended fields are held with the stream data, not in the database. Duration is held as its
        // milliseconds.
        assertThat(MetaDaoImpl.ATTRIBUTE_COLUMNS.keySet())
                .extracting(QueryField::getFldName)
                .containsExactlyInAnyOrderElementsOf(MetaFields.getExtendedFields()
                        .stream()
                        .filter(field -> FieldType.LONG.equals(field.getFldType())
                                         || FieldType.DURATION.equals(field.getFldType()))
                        .map(QueryField::getFldName)
                        .toList());
    }

    @Test
    void testUpdateStatus_setsStatusAndAttributes() {
        final Meta meta = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final AttributeMap attributeMap = new AttributeMap();
        attributeMap.put(MetaFields.REC_READ.getFldName(), "1");
        attributeMap.put(MetaFields.REC_WRITE.getFldName(), "2");
        attributeMap.put(MetaFields.REC_INFO.getFldName(), "3");
        attributeMap.put(MetaFields.REC_WARN.getFldName(), "4");
        attributeMap.put(MetaFields.REC_ERROR.getFldName(), "5");
        attributeMap.put(MetaFields.REC_FATAL.getFldName(), "not a number");
        attributeMap.put(MetaFields.DURATION.getFldName(), "7");
        attributeMap.put(MetaFields.FILE_SIZE.getFldName(), "8");
        attributeMap.put(MetaFields.RAW_SIZE.getFldName(), "9");
        attributeMap.put("Custom", "10");
        final long statusTime = Instant.now().plus(1, ChronoUnit.HOURS).toEpochMilli();

        final int count = updateStatus(meta, Status.LOCKED, Status.UNLOCKED, statusTime, attributeMap);

        assertThat(count)
                .isOne();
        final Meta updatedMeta = getMeta(meta);
        assertThat(updatedMeta.getStatus())
                .isEqualTo(Status.UNLOCKED);
        assertThat(updatedMeta.getStatusMs())
                .isEqualTo(statusTime);
        assertThat(metaDao.getAttributes(List.of(meta.getId())))
                .containsOnlyKeys(meta.getId())
                .extractingByKey(meta.getId())
                .isEqualTo(Map.of(
                        MetaFields.REC_READ.getFldName(), "1",
                        MetaFields.REC_WRITE.getFldName(), "2",
                        MetaFields.REC_INFO.getFldName(), "3",
                        MetaFields.REC_WARN.getFldName(), "4",
                        MetaFields.REC_ERROR.getFldName(), "5",
                        MetaFields.DURATION.getFldName(), "7",
                        MetaFields.FILE_SIZE.getFldName(), "8",
                        MetaFields.RAW_SIZE.getFldName(), "9"));
    }

    /// A term of the duration attribute can give a duration, as `1h`, and the attribute's value is a duration.
    @Test
    void testSearch_durationAttributeIsADuration() {
        final Meta meta = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final AttributeMap attributeMap = new AttributeMap();
        attributeMap.put(MetaFields.DURATION.getFldName(), "3600000");
        updateStatus(meta, Status.LOCKED, Status.UNLOCKED, Instant.now().toEpochMilli(), attributeMap);

        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create(MetaFields.DURATION.getFldName());
        final List<Val> found = new ArrayList<>();
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addIdTerm(MetaFields.ID, Condition.EQUALS, meta.getId())
                .addTerm(MetaFields.DURATION.getFldName(), Condition.GREATER_THAN_OR_EQUAL_TO, "1h")
                .build();
        metaDao.search(new ExpressionCriteria(expression), fieldIndex, values -> found.add(values[0]));

        assertThat(found).containsExactly(ValDuration.create(3_600_000L));

        final List<Val> notFound = new ArrayList<>();
        final ExpressionOperator longer = ExpressionOperator.builder()
                .addIdTerm(MetaFields.ID, Condition.EQUALS, meta.getId())
                .addTerm(MetaFields.DURATION.getFldName(), Condition.GREATER_THAN, "1h")
                .build();
        metaDao.search(new ExpressionCriteria(longer), fieldIndex, values -> notFound.add(values[0]));

        assertThat(notFound).isEmpty();
    }

    @Test
    void testUpdateStatus_wrongStatusStoresNothing() {
        final Meta meta = metaDao.create(createRawProperties(TEST1_FEED_NAME), Status.UNLOCKED);
        final AttributeMap attributeMap = new AttributeMap();
        attributeMap.put(MetaFields.REC_READ.getFldName(), "1");

        final int count = updateStatus(
                meta, Status.LOCKED, Status.DELETED, Instant.now().toEpochMilli(), attributeMap);

        assertThat(count)
                .isZero();
        assertThat(getMeta(meta).getStatus())
                .isEqualTo(Status.UNLOCKED);
        assertThat(metaDao.getAttributes(List.of(meta.getId())))
                .isEmpty();
    }

    @Test
    void testUpdateStatus_onlyUpdatesTheGivenId() {
        final Meta meta1 = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final Meta meta2 = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final AttributeMap attributeMap = new AttributeMap();
        attributeMap.put(MetaFields.REC_READ.getFldName(), "1");

        // The filter matches both records, but only the one with the given id is updated.
        final int count = metaDao.updateStatus(
                meta1.getId(),
                feedExpression(TEST1_FEED_NAME),
                Status.LOCKED,
                Status.UNLOCKED,
                Instant.now().toEpochMilli(),
                attributeMap);

        assertThat(count)
                .isOne();
        assertThat(getMeta(meta1).getStatus())
                .isEqualTo(Status.UNLOCKED);
        assertThat(getMeta(meta2).getStatus())
                .isEqualTo(Status.LOCKED);
        assertThat(metaDao.getAttributes(List.of(meta1.getId(), meta2.getId())))
                .containsOnlyKeys(meta1.getId());
    }

    @Test
    void testUpdateStatus_filterNotMatched() {
        final Meta meta = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final AttributeMap attributeMap = new AttributeMap();
        attributeMap.put(MetaFields.REC_READ.getFldName(), "1");

        final int count = metaDao.updateStatus(
                meta.getId(),
                feedExpression(TEST2_FEED_NAME),
                Status.LOCKED,
                Status.UNLOCKED,
                Instant.now().toEpochMilli(),
                attributeMap);

        assertThat(count)
                .isZero();
        assertThat(getMeta(meta).getStatus())
                .isEqualTo(Status.LOCKED);
        assertThat(metaDao.getAttributes(List.of(meta.getId())))
                .isEmpty();
    }

    @Test
    void testUpdateStatus_keepsOtherAttributeValues() {
        final Meta meta = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final AttributeMap first = new AttributeMap();
        first.put(MetaFields.REC_READ.getFldName(), "1");
        first.put(MetaFields.REC_WRITE.getFldName(), "2");
        unlockWithAttributes(meta, first);
        final AttributeMap second = new AttributeMap();
        second.put(MetaFields.REC_WRITE.getFldName(), "3");
        updateStatus(meta, Status.UNLOCKED, Status.LOCKED, Instant.now().toEpochMilli(), second);

        assertThat(metaDao.getAttributes(List.of(meta.getId())))
                .extractingByKey(meta.getId())
                .isEqualTo(Map.of(
                        MetaFields.REC_READ.getFldName(), "1",
                        MetaFields.REC_WRITE.getFldName(), "3"));
    }

    @Test
    void testUpdateStatus_nothingToStore() {
        final Meta meta1 = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final Meta meta2 = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final Meta meta3 = metaDao.create(createRawProperties(TEST1_FEED_NAME));
        final AttributeMap attributeMap = new AttributeMap();
        attributeMap.put("Custom", "10");
        attributeMap.put(MetaFields.REC_READ.getFldName(), "");

        unlockWithAttributes(meta1, attributeMap);
        unlockWithAttributes(meta2, new AttributeMap());
        unlockWithAttributes(meta3, null);

        assertThat(List.of(meta1, meta2, meta3))
                .extracting(meta -> getMeta(meta).getStatus())
                .containsOnly(Status.UNLOCKED);
        assertThat(metaDao.getAttributes(List.of(meta1.getId(), meta2.getId(), meta3.getId())))
                .isEmpty();
    }

    @Test
    void testGetAttributes_noIds() {
        assertThat(metaDao.getAttributes(List.of()))
                .isEmpty();
    }

    @Test
    void testSearch_attributeValues() {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create(MetaFields.REC_READ.getFldName());
        final ExpressionCriteria criteria = new ExpressionCriteria(ExpressionOperator.builder()
                .addIdTerm(MetaFields.REC_READ, Condition.GREATER_THAN_OR_EQUAL_TO, 5000)
                .build());

        final List<Long> values = new ArrayList<>();
        metaDao.search(criteria, fieldIndex, vals -> values.add(vals[0].toLong()));

        assertThat(values)
                .containsExactlyInAnyOrder(5000L, 6000L, 7000L, 8000L, 9000L);
    }

    @Test
    void testFind_attributeBetween() {
        final FindMetaCriteria criteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTerm(MetaFields.REC_READ.getFldName(), Condition.BETWEEN, "2000,4000")
                .build());

        final List<Long> ids = metaDao.find(criteria)
                .getValues()
                .stream()
                .map(Meta::getId)
                .toList();
        final Map<Long, Map<String, String>> attributes = metaDao.getAttributes(ids);

        assertThat(ids)
                .extracting(id -> attributes.get(id).get(MetaFields.REC_READ.getFldName()))
                .containsExactlyInAnyOrder("2000", "3000", "4000");
    }

    @Test
    void testFind_sortedByAttribute() {
        final FindMetaCriteria criteria = new FindMetaCriteria(ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, TEST2_FEED_NAME)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, PROCESSED_STREAM_TYPE_NAME)
                .build());
        criteria.setSort(MetaFields.REC_READ.getFldName(), true, false);

        final List<Long> ids = metaDao.find(criteria)
                .getValues()
                .stream()
                .map(Meta::getId)
                .toList();
        final Map<Long, Map<String, String>> attributes = metaDao.getAttributes(ids);

        assertThat(ids)
                .extracting(id -> attributes.get(id).get(MetaFields.REC_READ.getFldName()))
                .containsExactly("9000", "8000", "7000", "6000", "5000", "4000", "3000", "2000", "1000", "0");
    }

    private Instant addDeletedData(final List<Meta> metaList) {
        assertThat(JooqUtil.getTableCount(metaDbConnProvider, META_M))
                .isEqualTo(40);

//        dumpMetaTable();

        final Instant baseTime = LocalDateTime.of(
                        2016, 6, 20, 14, 0, 0)
                .toInstant(ZoneOffset.UTC);

        LOGGER.debug("baseTime: {}", baseTime);
        for (int i = 0; i < 10; i++) {
            final Instant time = baseTime.minus(Duration.ofDays(i));
            LOGGER.debug("time: {}", time);
            final Meta meta = metaDao.create(createRawProperties(TEST1_FEED_NAME, time));
            meta.setStatus(Status.DELETED);
            metaList.add(meta);
        }
        // Logically delete all the added ones
        JooqUtil.context(metaDbConnProvider, context ->
                context.update(META_M)
                        .set(META_M.STATUS, Status.DELETED.getPrimitiveValue())
                        .where(META_M.ID.in(metaList.stream()
                                .map(Meta::getId)
                                .collect(Collectors.toSet())))
                        .execute());

        assertThat(JooqUtil.getTableCount(metaDbConnProvider, META_M))
                .isEqualTo(40 + 10);

        return baseTime;
    }

    /**
     * Mostly to aid in testing
     */
    Long getMinMetaId() {
        return JooqUtil.contextResult(metaDbConnProvider, context -> context
                        .select(DSL.min(META_M.ID))
                        .from(META_M)
                        .fetchOptional())
                .map(Record1::value1)
                .orElse(null);
    }

    static void dumpMetaTable(final MetaDbConnProvider metaDbConnProvider) {
        JooqUtil.context(metaDbConnProvider, context ->
                LOGGER.debug("processor:\n{}", JooqUtil.toAsciiTable(context.select(
                                META_M.ID,
                                META_M.STATUS,
                                META_TYPE_T.NAME,
                                META_FEED_F.NAME,
                                META_M.CREATE_TIME,
                                META_M.STATUS_TIME)
                        .from(META_M)
                        .straightJoin(META_TYPE_T).on(META_M.TYPE_ID.eq(META_TYPE_T.ID))
                        .straightJoin(META_FEED_F).on(META_M.FEED_ID.eq(META_FEED_F.ID))
                        .orderBy(META_M.ID)
                        .fetch(), false)));
    }

    void dumpMetaTable() {
        dumpMetaTable(metaDbConnProvider);
    }

    @Test
    void testGetMaxId() {
        final long expected = getMaxIdViaAggregate(Long.MAX_VALUE);

        assertThat(metaDao.getMaxId())
                .hasValue(expected);
    }

    @Test
    void testGetMaxId_noData() {
        cleanup.cleanup();

        assertThat(metaDao.getMaxId())
                .isEmpty();
    }

    @Test
    void testGetMaxId_beforeCutOff() {
        final Instant baseTime = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        // Ten more streams, each a day older than the last, so ids ascend as create times descend.
        final List<Meta> metas = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            metas.add(metaDao.create(createRawProperties(TEST3_FEED_NAME, baseTime.minus(Duration.ofDays(i)))));
        }

        // The newest of the ten is the only one at or before its own create time that is also the highest id
        // created at or before it, as everything after it in id order is older.
        final Meta newest = metas.getFirst();

        assertThat(metaDao.getMaxId(0, newest.getCreateMs()))
                .hasValue(metas.getLast().getId());

        // A cut off before all of the ten falls back to the streams created by populateDb().
        assertThat(metaDao.getMaxId(0, baseTime.minus(Duration.ofDays(20)).toEpochMilli()))
                .isEmpty();
    }

    @Test
    void testGetMaxId_beforeCutOffMatchesAggregate() {
        // Deliberately interleave create times so that ids and create times are not in ascending lockstep,
        // which is what makes `order by id desc limit 1` a valid substitute for `max(id)` rather than a guess.
        final Instant baseTime = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        final long[] dayOffsets = new long[]{5, 1, 9, 3, 7, 0, 8, 2, 6, 4};
        for (final long dayOffset : dayOffsets) {
            metaDao.create(createRawProperties(TEST3_FEED_NAME, baseTime.minus(Duration.ofDays(dayOffset))));
        }

        // Whatever the cut off, the result must match the equivalent `max(id)` aggregate.
        for (long dayOffset = 12; dayOffset >= 0; dayOffset--) {
            final long cutOff = baseTime.minus(Duration.ofDays(dayOffset)).toEpochMilli();
            final long expected = getMaxIdViaAggregate(cutOff);

            assertThat(metaDao.getMaxId(0, cutOff))
                    .describedAs("cut off %s days before base time", dayOffset)
                    .isEqualTo(expected == 0
                            ? Optional.empty()
                            : Optional.of(expected));
        }
    }

    @Test
    void testGetMaxId_minIdBound() {
        final long maxId = metaDao.getMaxId().orElseThrow();
        final long cutOff = Long.MAX_VALUE;

        // The bound must not exclude the row we are looking for.
        assertThat(metaDao.getMaxId(maxId, cutOff))
                .hasValue(maxId);

        // Once the bound is above every row there is nothing left to find, which is how a caught up filter
        // tells that it has nothing to do.
        assertThat(metaDao.getMaxId(maxId + 1, cutOff))
                .isEmpty();
    }

    /**
     * The `max(id)` aggregate that {@link MetaDaoImpl#getMaxId(long, long)} replaced, so that the replacement
     * can be checked against it.
     *
     * @return The max id at or before the cut off, or 0 if there is none.
     */
    private long getMaxIdViaAggregate(final long maxCreateTimeMs) {
        return JooqUtil.contextResult(metaDbConnProvider, context -> context
                        .select(DSL.max(META_M.ID))
                        .from(META_M)
                        .where(META_M.CREATE_TIME.le(maxCreateTimeMs))
                        .fetchOptional())
                .map(Record1::value1)
                .orElse(0L);
    }

    private MetaProperties createRawProperties(final String feedName) {
        return MetaProperties.builder()
                .createMs(System.currentTimeMillis())
                .feedName(feedName)
                .typeName(RAW_STREAM_TYPE_NAME)
                .build();
    }

    private MetaProperties createRawProperties(final String feedName, final Instant time) {
        return MetaProperties.builder()
                .createMs(time.toEpochMilli())
                .statusMs(time.toEpochMilli())
                .feedName(feedName)
                .typeName(RAW_STREAM_TYPE_NAME)
                .build();
    }

    private MetaProperties createRawRefProperties(final String feedName, final Instant effectiveTime) {
        return MetaProperties.builder()
                .createMs(System.currentTimeMillis())
                .effectiveMs(effectiveTime.toEpochMilli())
                .feedName(feedName)
                .typeName(RAW_REF_STREAM_TYPE_NAME)
                .build();
    }

    private MetaProperties createProcessedRefMetaProperties(final Meta parent,
                                                            final String feedName) {
        Objects.requireNonNull(parent.getEffectiveMs());
        return MetaProperties.builder()
                .parent(parent)
                .effectiveMs(parent.getEffectiveMs())
                .feedName(feedName)
                .processorUuid(getProcessorUuid(feedName))
                .pipelineUuid(getPipelineUuid(feedName))
                .typeName(REF_STREAM_TYPE_NAME)
                .build();
    }

    private MetaProperties createProcessedProperties(final Meta parent, final String feedName) {
        return createMetaProperties(parent, feedName, PROCESSED_STREAM_TYPE_NAME);
    }

    private MetaProperties createErrorProperties(final Meta parent, final String feedName) {
        return createMetaProperties(parent, feedName, StreamTypeNames.ERROR);
    }

    private MetaProperties createMetaProperties(final Meta parent, final String feedName, final String typeName) {
        return MetaProperties.builder()
                .parent(parent)
                .createMs(System.currentTimeMillis())
                .feedName(feedName)
                .processorUuid(getProcessorUuid(feedName))
                .pipelineUuid(getPipelineUuid(feedName))
                .typeName(typeName)
                .build();
    }

    private String getPipelineUuid(final String feedName) {
        return feedName.toUpperCase() + "_PIPELINE_UUID";
    }

    private String getProcessorUuid(final String feedName) {
        return feedName.toUpperCase() + "_PROCESSOR_UUID";
    }
}
