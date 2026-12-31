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

package stroom.processor.impl.dao;

import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.db.util.ExpressionMapper;
import stroom.db.util.ExpressionMapper.MultiConverter;
import stroom.db.util.ExpressionMapperFactory;
import stroom.db.util.JooqUtil;
import stroom.db.util.ValueMapper;
import stroom.db.util.ValueMapper.Mapper;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.entity.shared.ExpressionCriteria;
import stroom.meta.shared.Meta;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.api.InclusiveRanges;
import stroom.processor.api.InclusiveRanges.InclusiveRange;
import stroom.processor.api.ProcessorTaskState;
import stroom.processor.impl.ExistingCreatedTask;
import stroom.processor.impl.FilterPollBackoff;
import stroom.processor.impl.ProcessorConfig;
import stroom.processor.impl.ProcessorFilterCache;
import stroom.processor.impl.ProcessorTaskDao;
import stroom.processor.impl.ProgressMonitor.FilterProgressMonitor;
import stroom.processor.impl.ProgressMonitor.Phase;
import stroom.processor.impl.TaskStatusChange;
import stroom.processor.impl.db.ProcessorDbConnProvider;
import stroom.processor.impl.db.jooq.tables.records.ProcessorTaskRecord;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.ProcessorFilterTracker;
import stroom.processor.shared.ProcessorFilterTrackerStatus;
import stroom.processor.shared.ProcessorTask;
import stroom.processor.shared.ProcessorTaskFields;
import stroom.processor.shared.ProcessorTaskSummary;
import stroom.processor.shared.ProcessorType;
import stroom.processor.shared.TaskStatus;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValuesConsumer;
import stroom.util.logging.DurationTimer;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;
import stroom.util.string.StringUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import org.jooq.BatchBindStep;
import org.jooq.Condition;
import org.jooq.Cursor;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.OrderField;
import org.jooq.Record;
import org.jooq.Record1;
import org.jooq.Record2;
import org.jooq.Record3;
import org.jooq.Record6;
import org.jooq.Result;
import org.jooq.Row2;
import org.jooq.SelectJoinStep;
import org.jooq.UpdateConditionStep;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;

import java.sql.SQLIntegrityConstraintViolationException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static stroom.processor.impl.db.jooq.tables.Processor.PROCESSOR;
import static stroom.processor.impl.db.jooq.tables.ProcessorFeed.PROCESSOR_FEED;
import static stroom.processor.impl.db.jooq.tables.ProcessorFilter.PROCESSOR_FILTER;
import static stroom.processor.impl.db.jooq.tables.ProcessorFilterTracker.PROCESSOR_FILTER_TRACKER;
import static stroom.processor.impl.db.jooq.tables.ProcessorNode.PROCESSOR_NODE;
import static stroom.processor.impl.db.jooq.tables.ProcessorTask.PROCESSOR_TASK;

@Singleton
class ProcessorTaskDaoImpl implements ProcessorTaskDao {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ProcessorTaskDaoImpl.class);

    private static final int BATCH_SIZE = 1_000;

    /**
     * How many times to attempt a status update in the face of transient errors (deadlock,
     * connection loss). A failed optimistic version check is NOT retried - that is a lost
     * lease and the write is abandoned (gh-5699, see changeTaskStatus).
     */
    private static final int MAX_TASK_STATUS_UPDATE_TRIES = 5;
    /**
     * How long to wait after an error updating a task before trying again.
     */
    private static final long TASK_STATUS_UPDATE_ERROR_DELAY_MS = 1_000;

    //    private static final Function<Record, Processor> RECORD_TO_PROCESSOR_MAPPER = new RecordToProcessorMapper();
//    private static final Function<Record, ProcessorFilter> RECORD_TO_PROCESSOR_FILTER_MAPPER =
//            new RecordToProcessorFilterMapper();
//    private static final Function<Record, ProcessorFilterTracker> RECORD_TO_PROCESSOR_FILTER_TRACKER_MAPPER =
//            new RecordToProcessorFilterTrackerMapper();
    private static final Function<Record, ProcessorTask> RECORD_TO_PROCESSOR_TASK_MAPPER =
            new RecordToProcessorTaskMapper();
    private static final Condition ACTIVE_TASKS_STATUS_CONDITION = PROCESSOR_TASK.STATUS.in(
            TaskStatus.QUEUED.getPrimitiveValue(),
            TaskStatus.ASSIGNED.getPrimitiveValue(),
            TaskStatus.PROCESSING.getPrimitiveValue());

    // What deleting a filter or processor deletes. Finished tasks are left to be aged off, and a COMMITTING task has
    // been run so is left to finish. FAILED is deprecated, but a row that has it is finished.
    @SuppressWarnings("deprecation")
    private static final Condition DELETED_WITH_FILTER_CONDITION = PROCESSOR_TASK.STATUS.notIn(
            TaskStatus.COMMITTING.getPrimitiveValue(),
            TaskStatus.COMPLETE.getPrimitiveValue(),
            TaskStatus.FAILED.getPrimitiveValue(),
            TaskStatus.ABORTED.getPrimitiveValue(),
            TaskStatus.DELETED.getPrimitiveValue());

    static final String REASON_NODE_STARTED = "Put back when the node that had it was started";
    static final String REASON_NO_HEARTBEAT = "Put back as the node that had it sent no heartbeat";
    static final String REASON_LEFT_QUEUED = "Put back as the master task queue left it queued";
    static final String REASON_NOT_STARTED = "Put back as its run could not tell whether it had started";
    static final String REASON_MASTER_GONE = "Put back as it was left queued by a node that is not active";

    private static final Field<Integer> COUNT = DSL.count();

    private static final Map<String, Field<?>> FIELD_MAP = Map.ofEntries(
            Map.entry(ProcessorTaskFields.FIELD_ID, PROCESSOR_TASK.ID),
            Map.entry(ProcessorTaskFields.FIELD_CREATE_TIME, PROCESSOR_TASK.CREATE_TIME_MS),
            Map.entry(ProcessorTaskFields.FIELD_START_TIME, PROCESSOR_TASK.START_TIME_MS),
            Map.entry(ProcessorTaskFields.FIELD_END_TIME_DATE, PROCESSOR_TASK.END_TIME_MS),
            Map.entry(ProcessorTaskFields.FIELD_FEED, PROCESSOR_FEED.NAME),
            Map.entry(ProcessorTaskFields.FIELD_PRIORITY, PROCESSOR_FILTER.PRIORITY),
            Map.entry(ProcessorTaskFields.FIELD_PIPELINE, PROCESSOR.PIPELINE_UUID),
            Map.entry(ProcessorTaskFields.FIELD_PIPELINE_NAME, PROCESSOR.PIPELINE_UUID),
            Map.entry(ProcessorTaskFields.FIELD_STATUS, PROCESSOR_TASK.STATUS),
            Map.entry(ProcessorTaskFields.FIELD_COUNT, COUNT),
            Map.entry(ProcessorTaskFields.FIELD_NODE, PROCESSOR_NODE.NAME),
            Map.entry(ProcessorTaskFields.FIELD_POLL_AGE, PROCESSOR_FILTER_TRACKER.LAST_POLL_MS)
    );

    private static final Field<?>[] PROCESSOR_TASK_COLUMNS = new Field<?>[]{
            PROCESSOR_TASK.VERSION,
            PROCESSOR_TASK.CREATE_TIME_MS,
            PROCESSOR_TASK.STATUS,
            PROCESSOR_TASK.STATUS_TIME_MS,
            PROCESSOR_TASK.FK_PROCESSOR_FEED_ID,
            PROCESSOR_TASK.META_ID,
            PROCESSOR_TASK.DATA,
            PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID};
    private static final Object[] PROCESSOR_TASK_VALUES = new Object[PROCESSOR_TASK_COLUMNS.length];

    private final ProcessorNodeCache processorNodeCache;
    private final ProcessorFeedCache processorFeedCache;
    private final ProcessorFilterTrackerDaoImpl processorFilterTrackerDao;
    private final ProcessorFilterCache processorFilterCache;
    private final Provider<ProcessorConfig> processorConfigProvider;
    private final ProcessorDbConnProvider processorDbConnProvider;
    //    private final ProcessorFilterMarshaller marshaller;
    private final DocFinder docFinder;
    private final ExpressionMapper expressionMapper;
    private final ValueMapper valueMapper;

    @Inject
    ProcessorTaskDaoImpl(final ProcessorNodeCache processorNodeCache,
                         final ProcessorFeedCache processorFeedCache,
                         final ProcessorFilterTrackerDaoImpl processorFilterTrackerDao,
                         final ProcessorFilterCache processorFilterCache,
                         final Provider<ProcessorConfig> processorConfigProvider,
                         final ProcessorDbConnProvider processorDbConnProvider,
                         final ExpressionMapperFactory expressionMapperFactory,
                         final DocFinder docFinder) {
        this.processorNodeCache = processorNodeCache;
        this.processorFeedCache = processorFeedCache;
        this.processorFilterTrackerDao = processorFilterTrackerDao;
        this.processorFilterCache = processorFilterCache;
        this.processorConfigProvider = processorConfigProvider;
        this.processorDbConnProvider = processorDbConnProvider;
        this.docFinder = docFinder;

        expressionMapper = expressionMapperFactory.create();
        expressionMapper.map(ProcessorTaskFields.CREATE_TIME, PROCESSOR_TASK.CREATE_TIME_MS, value ->
                DateExpressionParser.getMs(ProcessorTaskFields.CREATE_TIME.getFldName(), value));
        expressionMapper.map(ProcessorTaskFields.CREATE_TIME_MS, PROCESSOR_TASK.CREATE_TIME_MS, Long::valueOf);
        expressionMapper.map(ProcessorTaskFields.START_TIME, PROCESSOR_TASK.START_TIME_MS, value ->
                DateExpressionParser.getMs(ProcessorTaskFields.START_TIME.getFldName(), value));
        expressionMapper.map(ProcessorTaskFields.START_TIME_MS, PROCESSOR_TASK.START_TIME_MS, Long::valueOf);
        expressionMapper.map(ProcessorTaskFields.END_TIME, PROCESSOR_TASK.END_TIME_MS, value ->
                DateExpressionParser.getMs(ProcessorTaskFields.END_TIME.getFldName(), value));
        expressionMapper.map(ProcessorTaskFields.END_TIME_MS, PROCESSOR_TASK.END_TIME_MS, Long::valueOf);
        expressionMapper.map(ProcessorTaskFields.STATUS_TIME, PROCESSOR_TASK.STATUS_TIME_MS, value ->
                DateExpressionParser.getMs(ProcessorTaskFields.STATUS_TIME.getFldName(), value));
        expressionMapper.map(ProcessorTaskFields.STATUS_TIME_MS, PROCESSOR_TASK.STATUS_TIME_MS, Long::valueOf);
        expressionMapper.map(ProcessorTaskFields.META_ID, PROCESSOR_TASK.META_ID, Long::valueOf);
        expressionMapper.map(ProcessorTaskFields.NODE_NAME, PROCESSOR_NODE.NAME, value -> value);
        expressionMapper.map(ProcessorTaskFields.FEED, PROCESSOR_FEED.NAME, value -> value, true);
        // Get a uuid for the selected pipe doc
        expressionMapper.map(ProcessorTaskFields.PIPELINE, PROCESSOR.PIPELINE_UUID, value -> value, false);
        // Get 0-many uuids for a pipe name (partial/wild-carded)
        expressionMapper.multiMap(ProcessorTaskFields.PIPELINE_NAME,
                PROCESSOR.PIPELINE_UUID,
                MultiConverter.byName(this::findPipelines),
                true);
        expressionMapper.map(ProcessorTaskFields.PROCESSOR_FILTER_ID, PROCESSOR_FILTER.ID, Integer::valueOf);
        expressionMapper.map(ProcessorTaskFields.PROCESSOR_FILTER_PRIORITY,
                PROCESSOR_FILTER.PRIORITY,
                Integer::valueOf);
        expressionMapper.map(ProcessorTaskFields.PROCESSOR_ID, PROCESSOR.ID, Integer::valueOf);
        expressionMapper.map(ProcessorTaskFields.STATUS,
                PROCESSOR_TASK.STATUS,
                value -> TaskStatus.valueOf(value.toUpperCase()).getPrimitiveValue(),
                ProcessorTaskDaoImpl::exactStatus);
        expressionMapper.map(ProcessorTaskFields.TASK_ID, PROCESSOR_TASK.ID, Long::valueOf);

        // TODO AT: This could be moved out into a singleton class, see IndexShardValueMapper
        //  to save it being create each time
        valueMapper = new ValueMapper();
        valueMapper.map(ProcessorTaskFields.CREATE_TIME, PROCESSOR_TASK.CREATE_TIME_MS, ValDateTime::ofStored);
        valueMapper.map(ProcessorTaskFields.CREATE_TIME_MS, PROCESSOR_TASK.CREATE_TIME_MS, ValLong::create);
        valueMapper.map(ProcessorTaskFields.START_TIME, PROCESSOR_TASK.START_TIME_MS, ValDateTime::ofStored);
        valueMapper.map(ProcessorTaskFields.START_TIME_MS, PROCESSOR_TASK.START_TIME_MS, ValLong::create);
        valueMapper.map(ProcessorTaskFields.END_TIME, PROCESSOR_TASK.END_TIME_MS, ValDateTime::ofStored);
        valueMapper.map(ProcessorTaskFields.END_TIME_MS, PROCESSOR_TASK.END_TIME_MS, ValLong::create);
        valueMapper.map(ProcessorTaskFields.STATUS_TIME, PROCESSOR_TASK.STATUS_TIME_MS, ValDateTime::ofStored);
        valueMapper.map(ProcessorTaskFields.STATUS_TIME_MS, PROCESSOR_TASK.STATUS_TIME_MS, ValLong::create);
        valueMapper.map(ProcessorTaskFields.META_ID, PROCESSOR_TASK.META_ID, ValLong::create);
        valueMapper.map(ProcessorTaskFields.NODE_NAME, PROCESSOR_NODE.NAME, ValString::create);
        valueMapper.map(ProcessorTaskFields.FEED, PROCESSOR_FEED.NAME, ValString::create);
        valueMapper.map(ProcessorTaskFields.PIPELINE, PROCESSOR.PIPELINE_UUID, this::getPipelineName);
        valueMapper.map(ProcessorTaskFields.PIPELINE_NAME, PROCESSOR.PIPELINE_UUID, this::getPipelineName);
        valueMapper.map(ProcessorTaskFields.PROCESSOR_FILTER_ID, PROCESSOR_FILTER.ID, ValInteger::create);
        valueMapper.map(ProcessorTaskFields.PROCESSOR_FILTER_PRIORITY, PROCESSOR_FILTER.PRIORITY, ValInteger::create);
        valueMapper.map(ProcessorTaskFields.PROCESSOR_ID, PROCESSOR.ID, ValInteger::create);
        valueMapper.map(ProcessorTaskFields.STATUS,
                PROCESSOR_TASK.STATUS,
                v -> ValString.create(TaskStatus.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(v).getDisplayValue()));
        valueMapper.map(ProcessorTaskFields.TASK_ID, PROCESSOR_TASK.ID, ValLong::create);
    }

    private Val getPipelineName(final String uuid) {
        String val = uuid;
        if (docFinder != null) {
            val = docFinder.getName(new DocRef(PipelineDoc.TYPE, uuid)).orElse(uuid);
        }
        return ValString.create(val);
    }

    /**
     * Release tasks and make them unowned.
     *
     * @param nodeName The node name to release task ownership for.
     * @return The number of tasks released.
     */
    @Override
    public long releaseOwnedTasks(final String nodeName) {
        LOGGER.info(() -> "Releasing owned tasks for " + nodeName);
        final List<Condition> conditions = new ArrayList<>();

        // Release tasks for the specified nodes.
        final Integer nodeId = processorNodeCache.getOrCreate(nodeName);
        conditions.add(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(nodeId));

        // Only alter tasks that are marked as queued, assigned or processing,
        // i.e. ignore tasks that are waiting, committing or finished.
        conditions.add(ACTIVE_TASKS_STATUS_CONDITION);

        // Release tasks.
        final long count = releaseTasks(conditions, REASON_NODE_STARTED);

        LOGGER.info(() -> "Set " + count + " tasks back to CREATED that were " +
                          "QUEUED, ASSIGNED, PROCESSING");

        return count;
    }

    @Override
    public long reapDeadTasks(final Instant statusOlderThan) {
        final long nowMs = System.currentTimeMillis();
        final Supplier<String> msgSupplier = () -> LogUtil.message(
                "reapDeadTasks - statusOlderThan: {}", statusOlderThan);

        // One atomic statement, so a task whose heartbeat renews between any read and this
        // write cannot be falsely reaped - the staleness condition is evaluated with the row
        // lock held. The version bump is the fence against the original owner (see the
        // interface javadoc). Bounded by the cluster-wide PROCESSING count, which is bounded
        // by cluster thread count, so no batching is needed; EXPLAIN verified to use
        // processor_task_status_create_time_ms_idx (TestProcessorTaskQueryPlans).
        final int count = JooqUtil.contextResult(processorDbConnProvider, context ->
                JooqUtil.withDeadlockRetries(() -> context
                                .update(PROCESSOR_TASK)
                                .setNull(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID)
                                .set(PROCESSOR_TASK.STATUS, TaskStatus.CREATED.getPrimitiveValue())
                                .set(PROCESSOR_TASK.STATUS_TIME_MS, nowMs)
                                .setNull(PROCESSOR_TASK.START_TIME_MS)
                                .setNull(PROCESSOR_TASK.END_TIME_MS)
                                .set(PROCESSOR_TASK.REASON, REASON_NO_HEARTBEAT)
                                .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                                .where(PROCESSOR_TASK.STATUS.eq(TaskStatus.PROCESSING.getPrimitiveValue()))
                                .and(PROCESSOR_TASK.STATUS_TIME_MS.lt(statusOlderThan.toEpochMilli()))
                                .execute(),
                        msgSupplier));
        if (count > 0) {
            LOGGER.warn(() -> "Reaped " + count + " dead tasks (PROCESSING with no heartbeat since " +
                              statusOlderThan + ") back to CREATED");
        }
        return count;
    }

    @Override
    public int countDeadTasks(final Instant statusOlderThan) {
        return JooqUtil.contextResult(processorDbConnProvider, context -> context
                .selectCount()
                .from(PROCESSOR_TASK)
                .where(PROCESSOR_TASK.STATUS.eq(TaskStatus.PROCESSING.getPrimitiveValue()))
                .and(PROCESSOR_TASK.STATUS_TIME_MS.lt(statusOlderThan.toEpochMilli()))
                .fetchOne(0, int.class));
    }

    @Override
    public int renewTaskHeartbeats(final String nodeName,
                                   final Collection<Long> taskIds,
                                   final long nowMs) {
        final Integer nodeId = processorNodeCache.getOrCreate(nodeName);

        // Chunked so a node processing a very large number of tasks cannot produce an
        // unbounded IN list. Rows that are no longer PROCESSING, or no longer owned by this
        // node, are deliberately left alone, and the version column is not touched so
        // optimistic locking on status changes is unaffected.
        int count = 0;
        final List<Long> remaining = new ArrayList<>(taskIds);
        for (int from = 0; from < remaining.size(); from += BATCH_SIZE) {
            final List<Long> chunk = remaining.subList(from, Math.min(from + BATCH_SIZE, remaining.size()));
            count += JooqUtil.contextResult(processorDbConnProvider, context -> context
                    .update(PROCESSOR_TASK)
                    .set(PROCESSOR_TASK.STATUS_TIME_MS, nowMs)
                    .where(PROCESSOR_TASK.ID.in(chunk))
                    .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.PROCESSING.getPrimitiveValue()))
                    .and(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(nodeId))
                    .execute());
        }
        return count;
    }

    @Override
    public Map<Long, Integer> findProcessingVersions(final String nodeName,
                                                     final Collection<Long> taskIds) {
        final Integer nodeId = processorNodeCache.getOrCreate(nodeName);
        final Map<Long, Integer> versions = new HashMap<>();
        final List<Long> remaining = new ArrayList<>(taskIds);
        for (int from = 0; from < remaining.size(); from += BATCH_SIZE) {
            final List<Long> chunk = remaining.subList(from, Math.min(from + BATCH_SIZE, remaining.size()));
            versions.putAll(JooqUtil.contextResult(processorDbConnProvider, context -> context
                            .select(PROCESSOR_TASK.ID, PROCESSOR_TASK.VERSION)
                            .from(PROCESSOR_TASK)
                            .where(PROCESSOR_TASK.ID.in(chunk))
                            .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.PROCESSING.getPrimitiveValue()))
                            .and(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(nodeId))
                            .fetch())
                    .intoMap(PROCESSOR_TASK.ID, PROCESSOR_TASK.VERSION));
        }
        return versions;
    }

    @Override
    public List<ProcessorTask> claimTasks(final int filterId, final String nodeName, final int limit) {
        if (limit <= 0) {
            return List.of();
        }
        final long now = System.currentTimeMillis();
        final Integer nodeId = processorNodeCache.getOrCreate(nodeName);
        final Supplier<String> msgSupplier = () -> LogUtil.message(
                "claimTasks - filterId: {}, nodeName: {}, limit: {}", filterId, nodeName, limit);

        final Result<Record> claimedRecords = JooqUtil.withDeadlockRetries(() ->
                        JooqUtil.transactionResult(processorDbConnProvider, context -> {
                            // Lock the oldest waiting tasks, stepping over any row another node is
                            // already claiming rather than queueing behind it. Read in index order so
                            // FIFO costs nothing - EXPLAIN verified in TestProcessorTaskQueryPlans.
                            final List<Long> ids = context
                                    .select(PROCESSOR_TASK.ID)
                                    .from(PROCESSOR_TASK)
                                    .where(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(filterId))
                                    .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.CREATED.getPrimitiveValue()))
                                    .orderBy(PROCESSOR_TASK.ID)
                                    .limit(limit)
                                    .forUpdate()
                                    .skipLocked()
                                    .fetch(PROCESSOR_TASK.ID);

                            if (ids.isEmpty()) {
                                return null;
                            }

                            // Straight to PROCESSING - there is no queue to sit in - so the tasks
                            // handed back are already ours and the handler does not transition them
                            // again. The version bump is what a lost lease is later detected by.
                            final int count = context
                                    .update(PROCESSOR_TASK)
                                    .set(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID, nodeId)
                                    .set(PROCESSOR_TASK.STATUS, TaskStatus.PROCESSING.getPrimitiveValue())
                                    .set(PROCESSOR_TASK.STATUS_TIME_MS, now)
                                    .set(PROCESSOR_TASK.START_TIME_MS, now)
                                    .setNull(PROCESSOR_TASK.END_TIME_MS)
                                    .set(PROCESSOR_TASK.RUN_COUNT, PROCESSOR_TASK.RUN_COUNT.plus(1))
                                    // The reason is kept, as a claim may be given back without being run. The run
                                    // sets its own when it ends.
                                    .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                                    .where(PROCESSOR_TASK.ID.in(ids))
                                    .execute();
                            if (count != ids.size()) {
                                // We hold the row locks, so nothing else can have changed them.
                                throw new RuntimeException("Claimed " + ids.size() + " tasks but updated " + count);
                            }

                            return select(context, PROCESSOR_TASK.ID.in(ids));
                        }),
                msgSupplier);

        // Convert after the commit, so that a filter cache miss never takes a second connection while
        // this claim's connection and row locks are held.
        final List<ProcessorTask> claimed = NullSafe.getOrElse(claimedRecords, this::convert, List.of());

        LOGGER.debug(() -> LogUtil.message("claimTasks() - filter {} asked for {}, claimed {}",
                filterId, limit, claimed.size()));
        return claimed;
    }

    @Override
    public long sweepQueuedTasks(final Instant statusOlderThan) {
        final long nowMs = System.currentTimeMillis();
        final Supplier<String> msgSupplier = () -> LogUtil.message(
                "sweepQueuedTasks - statusOlderThan: {}", statusOlderThan);

        // Same shape and same index as the dead task reap, and bounded by the same argument: the
        // population is whatever the master queue was holding, not the size of the table.
        final int count = JooqUtil.contextResult(processorDbConnProvider, context ->
                JooqUtil.withDeadlockRetries(() -> context
                                .update(PROCESSOR_TASK)
                                .setNull(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID)
                                .set(PROCESSOR_TASK.STATUS, TaskStatus.CREATED.getPrimitiveValue())
                                .set(PROCESSOR_TASK.STATUS_TIME_MS, nowMs)
                                .setNull(PROCESSOR_TASK.START_TIME_MS)
                                .setNull(PROCESSOR_TASK.END_TIME_MS)
                                .set(PROCESSOR_TASK.REASON, REASON_LEFT_QUEUED)
                                .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                                .where(PROCESSOR_TASK.STATUS.in(
                                        TaskStatus.QUEUED.getPrimitiveValue(),
                                        TaskStatus.ASSIGNED.getPrimitiveValue()))
                                .and(PROCESSOR_TASK.STATUS_TIME_MS.lt(statusOlderThan.toEpochMilli()))
                                .execute(),
                        msgSupplier));
        if (count > 0) {
            LOGGER.warn(() -> "Swept " + count + " tasks left QUEUED or ASSIGNED by the master task queue "
                              + "(no status change since " + statusOlderThan + ") back to CREATED");
        }
        return count;
    }

    @Override
    public Map<Integer, Long> getTaskAvailability(final Collection<Integer> filterIds) {
        if (NullSafe.isEmptyCollection(filterIds)) {
            return Map.of();
        }

        // Chunked so that a deployment with a very large number of filters cannot produce an
        // unbounded IN list. Chunking does not change the shape of the work: each chunk is still
        // one index descent per filter it names, so the total cost tracks the number of filters
        // asked about rather than the size of the CREATED backlog behind them.
        final Map<Integer, Long> availability = new HashMap<>();
        final List<Integer> remaining = new ArrayList<>(filterIds);
        for (int from = 0; from < remaining.size(); from += BATCH_SIZE) {
            final List<Integer> chunk = remaining.subList(from, Math.min(from + BATCH_SIZE, remaining.size()));
            JooqUtil.contextResult(processorDbConnProvider, context -> context
                            .select(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID, DSL.min(PROCESSOR_TASK.ID))
                            .from(PROCESSOR_TASK)
                            .where(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.in(chunk))
                            .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.CREATED.getPrimitiveValue()))
                            .groupBy(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID)
                            .fetch())
                    .forEach(record -> availability.put(record.value1(), record.value2()));
        }
        LOGGER.debug(() -> LogUtil.message("getTaskAvailability() - {}/{} filters have created tasks",
                availability.size(), filterIds.size()));
        return availability;
    }

    private long releaseTasks(final List<Condition> conditions, final String reason) {
        final AtomicLong minId = new AtomicLong(-1);
        boolean complete = false;
        long count = 0;

        while (!complete) {
            final List<Record2<Long, Byte>> results = JooqUtil.contextResult(processorDbConnProvider,
                    context ->
                            context
                                    .select(PROCESSOR_TASK.ID, PROCESSOR_TASK.STATUS)
                                    .from(PROCESSOR_TASK)
                                    .where(conditions)
                                    .and(PROCESSOR_TASK.ID.gt(minId.get()))
                                    .orderBy(PROCESSOR_TASK.ID)
                                    .limit(BATCH_SIZE)
                                    .fetch());
            if (results.isEmpty()) {
                complete = true;
            } else {
                // Group by status.
                final Map<TaskStatus, Set<Long>> idSetMap = new HashMap<>();
                for (final Record2<Long, Byte> record : results) {
                    minId.set(record.value1());

                    final TaskStatus status = TaskStatus.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(record.value2());
                    final long id = record.value1();
                    idSetMap.computeIfAbsent(status, k -> new HashSet<>()).add(id);
                }

                for (final Entry<TaskStatus, Set<Long>> entry : idSetMap.entrySet()) {
                    final Condition updateCondition = PROCESSOR_TASK.ID.in(entry.getValue())
                            .and(PROCESSOR_TASK.STATUS.eq(entry.getKey().getPrimitiveValue()));
                    count += JooqUtil.contextResult(processorDbConnProvider, context ->
                            changeStatus(context,
                                    null,
                                    TaskStatus.CREATED,
                                    System.currentTimeMillis(),
                                    DSL.val(reason),
                                    updateCondition));
                }
            }
        }

        return count;
    }

    /**
     * Create new tasks for the specified filter and add them to the queue.
     * <p>
     * This must only be done on one node at a time, i.e. under a cluster lock.
     * <p>
     * Synchronised to avoid the risk of any table locking when being called concurrently
     * by multiple threads on the master node
     *
     * @param filter          The fitter to create tasks for
     * @param tracker         The tracker that tracks the task creation progress for the
     *                        filter.
     * @param streamQueryTime The time that we queried for streams that match the stream
     *                        processor filter.
     * @param streams         The map of streams and optional event ranges to create stream
     *                        tasks for.
     * @param reachedLimit    For search based stream task creation this indicates if we
     *                        have reached the limit of stream tasks created for a single
     *                        search. This limit is imposed to stop search based task
     *                        creation running forever.
     */
    @Override
    public synchronized int createNewTasks(final ProcessorFilter filter,
                                           final ProcessorFilterTracker tracker,
                                           final FilterProgressMonitor filterProgressMonitor,
                                           final long streamQueryTime,
                                           final Map<Meta, InclusiveRanges> streams,
                                           final Long maxMetaId,
                                           final boolean reachedLimit) {
        // Get the current time.
        final long statusTimeMs = System.currentTimeMillis();
        final CreationState creationState = new CreationState();

        try {
            // Create all bind values.
            final Object[][] allBindValues = new Object[streams.size()][];
            int rowCount = 0;
            for (final Entry<Meta, InclusiveRanges> entry : streams.entrySet()) {
                final Meta meta = entry.getKey();
                final InclusiveRanges eventRanges = entry.getValue();

                String eventRangeData = null;
                if (eventRanges != null) {
                    eventRangeData = eventRanges.rangesToString();
                    creationState.eventCount += eventRanges.count();
                }

                // Update the max event id if this stream id is greater than
                // any we have seen before.
                if (creationState.streamIdRange == null || meta.getId() > creationState.streamIdRange.getMax()) {
                    if (eventRanges != null) {
                        creationState.eventIdRange = eventRanges.getOuterRange();
                    } else {
                        creationState.eventIdRange = null;
                    }
                }

                creationState.streamIdRange = InclusiveRange.extend(creationState.streamIdRange, meta.getId());
                creationState.streamMsRange = InclusiveRange.extend(creationState.streamMsRange, meta.getCreateMs());

                final Object[] bindValues = new Object[PROCESSOR_TASK_COLUMNS.length];

                bindValues[0] = 1; //version
                bindValues[1] = statusTimeMs; //create_ms
                bindValues[2] = TaskStatus.CREATED.getPrimitiveValue(); //stat
                bindValues[3] = statusTimeMs; //stat_ms
                bindValues[4] = processorFeedCache.getOrCreate(meta.getFeedName());
                bindValues[5] = meta.getId(); //fk_strm_id
                if (eventRangeData != null && !eventRangeData.isEmpty()) {
                    bindValues[6] = eventRangeData; //dat
                }
                bindValues[7] = filter.getId(); //fk_strm_proc_filt_id
                allBindValues[rowCount++] = bindValues;
            }

            // Do everything within a single transaction.
            JooqUtil.transaction(processorDbConnProvider, context -> {
                if (allBindValues.length > 0) {

                    // Insert tasks.
                    final DurationTimer durationTimer = DurationTimer.start();
                    try {
                        insertTasks(context, allBindValues);
                        creationState.totalTasksCreated = allBindValues.length;
                    } catch (final RuntimeException e) {
                        LOGGER.error(e::getMessage, e);
                        throw e;
                    }
                    filterProgressMonitor.logPhase(Phase.INSERT_NEW_TASKS, durationTimer, allBindValues.length);
                }

                // Update tracker.
                final DurationTimer durationTimer = DurationTimer.start();
                // Anything created?
                if (creationState.totalTasksCreated > 0) {
                    log(creationState, creationState.streamIdRange);

                    // If we have never created tasks before or the last poll gave
                    // us no tasks then start to report a new creation range.
                    if (tracker.getMinMetaCreateMs() == null || (tracker.getLastPollTaskCount() != null
                                                                 && tracker.getLastPollTaskCount().longValue() == 0L)) {
                        tracker.setMinMetaCreateMs(creationState.streamMsRange.getMin());
                    }
                    // Report where we have got to.
                    tracker.setMetaCreateMs(creationState.streamMsRange.getMax());

                    // Only create tasks for streams with an id 1 or more greater
                    // than the greatest stream id we have created tasks for this
                    // time round in future.
                    if (creationState.eventIdRange != null) {
                        tracker.setMinMetaId(creationState.streamIdRange.getMax());
                        tracker.setMinEventId(creationState.eventIdRange.getMax() + 1);
                    } else {
                        tracker.setMinMetaId(creationState.streamIdRange.getMax() + 1);
                        tracker.setMinEventId(0L);
                    }

                } else {
                    // We have completed all tasks so update the window to be from
                    // now
                    tracker.setMinMetaCreateMs(streamQueryTime);

                    // Report where we have got to.
                    tracker.setMetaCreateMs(streamQueryTime);

                    // Only create tasks for streams with an id greater
                    // than the current max stream id in future as we didn't manage
                    // to create any tasks.
                    // Never move the tracker backwards. The max meta id can be lower than where the
                    // tracker has already got to, e.g. feed dependencies can move the effective max
                    // backwards, and re-scanning meta we have already created tasks for would create
                    // duplicate tasks as there is no unique constraint on (filter, meta).
                    if (maxMetaId != null && maxMetaId + 1 > tracker.getMinMetaId()) {
                        tracker.setMinMetaId(maxMetaId + 1);
                        tracker.setMinEventId(0L);
                    }
                }

                if (tracker.getMetaCount() != null) {
                    if (creationState.totalTasksCreated > 0) {
                        tracker.setMetaCount(tracker.getMetaCount() + creationState.totalTasksCreated);
                    }
                } else {
                    tracker.setMetaCount((long) creationState.totalTasksCreated);
                }
                if (creationState.eventCount > 0) {
                    if (tracker.getEventCount() != null) {
                        tracker.setEventCount(tracker.getEventCount() + creationState.eventCount);
                    } else {
                        tracker.setEventCount(creationState.eventCount);
                    }
                }

                // Work out when to poll this filter again before we overwrite the state that the
                // calculation is derived from. Filters that keep creating nothing get polled
                // progressively less often.
                tracker.setNextPollMs(FilterPollBackoff.calculateNextPollMs(
                        filter,
                        tracker,
                        processorConfigProvider.get(),
                        statusTimeMs,
                        creationState.totalTasksCreated));
                tracker.setLastPollMs(statusTimeMs);
                tracker.setLastPollTaskCount(creationState.totalTasksCreated);
                tracker.setStatus(ProcessorFilterTrackerStatus.CREATED);

                // If the filter has a max meta creation time then let the tracker know.
                if (filter.getMaxMetaCreateTimeMs() != null && tracker.getMaxMetaCreateMs() == null) {
                    tracker.setMaxMetaCreateMs(filter.getMaxMetaCreateTimeMs());
                }
                // Has this filter finished creating tasks for good, i.e. is there
                // any possibility of getting more tasks in future?
                if (reachedLimit ||
                    (tracker.getMaxMetaCreateMs() != null && tracker.getMetaCreateMs() != null
                     && tracker.getMetaCreateMs() > tracker.getMaxMetaCreateMs())) {
                    LOGGER.debug(() ->
                            "processProcessorFilter() - Completed task creation for bounded filter " +
                            filter.getId());
                    LOGGER.trace(() ->
                            "processProcessorFilter() - Completed task creation for bounded filter " +
                            filter);
                    tracker.setStatus(ProcessorFilterTrackerStatus.COMPLETE);
                }

                // Save the tracker state within the transaction.
                final int updatedTrackerCount = processorFilterTrackerDao.update(context, tracker);
                filterProgressMonitor.logPhase(Phase.UPDATE_TRACKERS, durationTimer, updatedTrackerCount);
            });
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
            return 0;
        }

        return creationState.totalTasksCreated;
    }

    /**
     * Change the node ownership of the tasks in the id set and select them back to include in the queue.
     *
     * @param idSet    The ids of the tasks to take ownership of.
     * @param nodeName This node name.
     * @return A list of tasks to queue.
     */

    @Override
    public List<ProcessorTask> queueTasks(final Set<Long> idSet,
                                          final String nodeName) {
        final long now = System.currentTimeMillis();
        final Integer nodeId;
        if (nodeName != null) {
            nodeId = processorNodeCache.getOrCreate(nodeName);
        } else {
            nodeId = null;
        }

        // Do everything within a single transaction.
        final Result<Record> result = JooqUtil.transactionResult(
                processorDbConnProvider, context -> {
                    // Change created tasks to queued.
                    final Condition updateCondition = PROCESSOR_TASK.ID.in(idSet)
                            .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.CREATED.getPrimitiveValue()));
                    final int count = changeStatus(
                            context,
                            nodeId,
                            TaskStatus.QUEUED,
                            now,
                            // Why the task was put back is kept until it is run.
                            PROCESSOR_TASK.REASON,
                            updateCondition);

                    // Select back the updated records.
                    final Condition selectCondition = PROCESSOR_TASK.ID.in(idSet)
                            .and(PROCESSOR_TASK.STATUS_TIME_MS.eq(now))
                            .and(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(nodeId))
                            .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.QUEUED.getPrimitiveValue()));
                    final Result<Record> r = select(context, selectCondition);

                    if (r.size() != count) {
                        throw new RuntimeException(
                                "Unexpected number of stream tasks selected back after update.");
                    }

                    return r;
                });

        return convert(result);
    }

    @Override
    public int putBackTasks(final Collection<ProcessorTask> tasks,
                            final Set<TaskStatus> currentStatuses,
                            final String reason) {
        final Field<String> reasonField = DSL.coalesce(PROCESSOR_TASK.REASON, DSL.val(truncateReason(reason)));
        final List<ProcessorTask> remaining = List.copyOf(tasks);
        final List<Byte> statuses = currentStatuses.stream().map(TaskStatus::getPrimitiveValue).toList();
        int count = 0;
        for (int from = 0; from < remaining.size(); from += BATCH_SIZE) {
            final List<Row2<Long, Integer>> rows = remaining
                    .subList(from, Math.min(from + BATCH_SIZE, remaining.size()))
                    .stream()
                    .map(task -> DSL.row(task.getId(), task.getVersion()))
                    .toList();
            final Condition condition = DSL.row(PROCESSOR_TASK.ID, PROCESSOR_TASK.VERSION).in(rows)
                    .and(PROCESSOR_TASK.STATUS.in(statuses));
            count += JooqUtil.contextResult(processorDbConnProvider, context -> changeStatus(
                    context,
                    null,
                    TaskStatus.CREATED,
                    System.currentTimeMillis(),
                    reasonField,
                    condition));
        }
        return count;
    }

    @Override
    public boolean putBackUnstarted(final ProcessorTask task, final String nodeName) {
        final Integer nodeId = processorNodeCache.getOrCreate(nodeName);
        final Condition notStarted = PROCESSOR_TASK.STATUS.eq(TaskStatus.QUEUED.getPrimitiveValue())
                .and(PROCESSOR_TASK.VERSION.eq(task.getVersion()));
        final Condition started = PROCESSOR_TASK.STATUS.eq(TaskStatus.PROCESSING.getPrimitiveValue())
                .and(PROCESSOR_TASK.VERSION.eq(task.getVersion() + 1))
                .and(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(nodeId))
                .and(PROCESSOR_TASK.RUN_COUNT.eq(task.getRunCount() + 1));
        return JooqUtil.contextResult(processorDbConnProvider, context -> changeStatus(
                context,
                null,
                TaskStatus.CREATED,
                System.currentTimeMillis(),
                DSL.val(REASON_NOT_STARTED),
                PROCESSOR_TASK.ID.eq(task.getId()).and(notStarted.or(started)))) == 1;
    }

    @Override
    public List<ProcessorTask> findQueuedTasks(final String nodeName,
                                               final Instant statusOlderThan,
                                               final long afterId,
                                               final int limit) {
        final Integer nodeId = processorNodeCache.getOrCreate(nodeName);
        return JooqUtil.contextResult(processorDbConnProvider, context -> context
                        .select(PROCESSOR_TASK.ID, PROCESSOR_TASK.VERSION)
                        .from(PROCESSOR_TASK)
                        .where(PROCESSOR_TASK.STATUS.eq(TaskStatus.QUEUED.getPrimitiveValue()))
                        .and(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(nodeId))
                        .and(PROCESSOR_TASK.STATUS_TIME_MS.lt(statusOlderThan.toEpochMilli()))
                        .and(PROCESSOR_TASK.ID.gt(afterId))
                        .orderBy(PROCESSOR_TASK.ID)
                        .limit(limit)
                        .fetch())
                .map(record -> ProcessorTask.builder()
                        .id(record.get(PROCESSOR_TASK.ID))
                        .version(record.get(PROCESSOR_TASK.VERSION))
                        .status(TaskStatus.QUEUED)
                        .build());
    }

    @Override
    public long sweepQueuedTasksOfInactiveNodes(final Instant statusOlderThan,
                                                final Set<String> activeNodeNames) {
        final Set<Integer> activeNodeIds = activeNodeNames
                .stream()
                .map(processorNodeCache::getOrCreate)
                .collect(Collectors.toSet());
        long count = 0;
        while (true) {
            // Found first, and then put back by id and version, so that one that has just been started is never put
            // back.
            final List<ProcessorTask> tasks = JooqUtil.contextResult(processorDbConnProvider, context -> context
                            .select(PROCESSOR_TASK.ID, PROCESSOR_TASK.VERSION)
                            .from(PROCESSOR_TASK)
                            .where(PROCESSOR_TASK.STATUS.eq(TaskStatus.QUEUED.getPrimitiveValue()))
                            .and(PROCESSOR_TASK.STATUS_TIME_MS.lt(statusOlderThan.toEpochMilli()))
                            .and(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.isNull()
                                    .or(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.notIn(activeNodeIds)))
                            .orderBy(PROCESSOR_TASK.ID)
                            .limit(BATCH_SIZE)
                            .fetch())
                    .map(record -> ProcessorTask.builder()
                            .id(record.get(PROCESSOR_TASK.ID))
                            .version(record.get(PROCESSOR_TASK.VERSION))
                            .build());
            if (tasks.isEmpty()) {
                break;
            }
            final int putBack = changeStatusOfQueued(tasks, REASON_MASTER_GONE);
            count += putBack;
            if (putBack == 0) {
                // They have all changed since they were found, so will not be found again.
                break;
            }
        }
        if (count > 0) {
            LOGGER.warn("Put back {} tasks left queued by a node that is not active", count);
        }
        return count;
    }

    private int changeStatusOfQueued(final List<ProcessorTask> tasks, final String reason) {
        final List<Row2<Long, Integer>> rows = tasks
                .stream()
                .map(task -> DSL.row(task.getId(), task.getVersion()))
                .toList();
        return JooqUtil.contextResult(processorDbConnProvider, context -> changeStatus(
                context,
                null,
                TaskStatus.CREATED,
                System.currentTimeMillis(),
                DSL.val(reason),
                DSL.row(PROCESSOR_TASK.ID, PROCESSOR_TASK.VERSION).in(rows)
                        .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.QUEUED.getPrimitiveValue()))));
    }

    /**
     * Count the current number of tasks for a filter matching the specified status.
     *
     * @param filterId The filter to count tasks for.
     * @param status   Task status.
     * @return The number of tasks matching the specified status.
     */
    @Override
    public int countTasksForFilter(final int filterId, final TaskStatus status) {
        return JooqUtil.contextResult(
                processorDbConnProvider, context ->
                        context
                                .selectCount()
                                .from(PROCESSOR_TASK)
                                .where(PROCESSOR_TASK.STATUS.eq(status.getPrimitiveValue()))
                                .and(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(filterId))
                                .fetchOne(0, int.class));
    }

    @Override
    public FilterTaskCounts countTasksForFilter(final int filterId,
                                                final String nodeName,
                                                final TaskStatus status) {
        final Integer nodeId = processorNodeCache.getOrCreate(nodeName);
        return JooqUtil.contextResult(processorDbConnProvider, context -> {
            // Count by node so that we get the node and cluster counts from a single consistent view. There is
            // one row per node that has tasks for the filter, so at most one row per node in the cluster.
            final Result<Record2<Integer, Integer>> result = context
                    .select(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID, DSL.count())
                    .from(PROCESSOR_TASK)
                    .where(PROCESSOR_TASK.STATUS.eq(status.getPrimitiveValue()))
                    .and(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(filterId))
                    .groupBy(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID)
                    .fetch();

            int nodeCount = 0;
            int clusterCount = 0;
            for (final Record2<Integer, Integer> record : result) {
                final int count = record.value2();
                // Tasks with no node still count towards the cluster total.
                clusterCount += count;
                if (Objects.equals(nodeId, record.value1())) {
                    nodeCount = count;
                }
            }
            return new FilterTaskCounts(nodeCount, clusterCount);
        });
    }

    private Result<Record> select(final DSLContext context,
                                  final Condition condition) {
        return context
                .select()
                .from(PROCESSOR_TASK)
                .leftOuterJoin(PROCESSOR_NODE).on(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(PROCESSOR_NODE.ID))
                .leftOuterJoin(PROCESSOR_FEED).on(PROCESSOR_TASK.FK_PROCESSOR_FEED_ID.eq(PROCESSOR_FEED.ID))
//                .join(PROCESSOR_FILTER).on(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(PROCESSOR_FILTER.ID))
//                .join(PROCESSOR_FILTER_TRACKER).on(PROCESSOR_FILTER.FK_PROCESSOR_FILTER_TRACKER_ID.eq(
//                        PROCESSOR_FILTER_TRACKER.ID))
//                .join(PROCESSOR).on(PROCESSOR_FILTER.FK_PROCESSOR_ID.eq(PROCESSOR.ID))
                .where(condition)
                .orderBy(PROCESSOR_TASK.ID)
                .fetch();
    }

    private int changeStatus(final DSLContext context,
                             final Integer nodeId,
                             final TaskStatus newStatus,
                             final Long statusTime,
                             final Field<String> reason,
                             final Condition condition) {
        Objects.requireNonNull(condition, "Null condition");
        final Supplier<String> msgSupplier = () -> LogUtil.message(
                "changeStatus - nodeId: {}, newStatus: {}, statusTime: {}, condition: {}",
                nodeId,
                newStatus,
                statusTime,
                condition);
        LOGGER.debug(msgSupplier);

        return JooqUtil.withDeadlockRetries(() ->
                        context
                                .update(PROCESSOR_TASK)
                                .set(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID, nodeId)
                                .set(PROCESSOR_TASK.STATUS, newStatus.getPrimitiveValue())
                                .set(PROCESSOR_TASK.STATUS_TIME_MS, statusTime)
                                .setNull(PROCESSOR_TASK.START_TIME_MS)
                                .setNull(PROCESSOR_TASK.END_TIME_MS)
                                .set(PROCESSOR_TASK.REASON, reason)
                                .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                                .where(condition)
                                .execute(),
                msgSupplier);
    }

    private void insertTasks(final DSLContext context,
                             final Object[][] allBindValues) {
        BatchBindStep batchBindStep = null;
        int i = 0;
        final int maxBatchSize = processorConfigProvider.get().getDatabaseMultiInsertMaxBatchSize();

        for (final Object[] bindValues : allBindValues) {
            i++;

            if (batchBindStep == null) {
                batchBindStep = context
                        .batch(
                                context
                                        .insertInto(PROCESSOR_TASK)
                                        .columns(PROCESSOR_TASK_COLUMNS)
                                        .values(PROCESSOR_TASK_VALUES));
            }

            batchBindStep = batchBindStep.bind(bindValues);

            // Execute insert if we have reached batch size.
            if (i >= maxBatchSize) {
                executeInsert(batchBindStep, i);
                i = 0;
                batchBindStep = null;
            }
        }

        // Do final execution.
        if (batchBindStep != null) {
            executeInsert(batchBindStep, i);
        }
    }

    private void executeInsert(final BatchBindStep batchBindStep, final int rowCount) {
        try {
            LOGGER.logDurationIfTraceEnabled(
                    batchBindStep::execute,
                    () -> LogUtil.message("Execute for {} rows", rowCount));
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    private void log(final CreationState creationState,
                     final InclusiveRange streamIdRange) {
        LOGGER.debug(() -> "processProcessorFilter() - Created " +
                           creationState.totalTasksCreated +
                           " tasks in the range " +
                           streamIdRange);
    }

    @Override
    public ResultPage<ProcessorTask> find(final ExpressionCriteria criteria) {
        final Condition condition = expressionMapper.apply(criteria.getExpression());
        final Collection<OrderField<?>> orderFields = JooqUtil.getOrderFields(FIELD_MAP, criteria);
        final int offset = JooqUtil.getOffset(criteria.getPageRequest());
        final int limit = JooqUtil.getLimit(criteria.getPageRequest(), true);
        final Result<Record> result = JooqUtil.contextResult(processorDbConnProvider, context ->
                context
                        .select()
                        .from(PROCESSOR_TASK)
                        .leftOuterJoin(PROCESSOR_NODE).on(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(PROCESSOR_NODE.ID))
                        .leftOuterJoin(PROCESSOR_FEED).on(PROCESSOR_TASK.FK_PROCESSOR_FEED_ID.eq(PROCESSOR_FEED.ID))
                        .join(PROCESSOR_FILTER).on(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(PROCESSOR_FILTER.ID))
                        .join(PROCESSOR_FILTER_TRACKER).on(PROCESSOR_FILTER.FK_PROCESSOR_FILTER_TRACKER_ID.eq(
                                PROCESSOR_FILTER_TRACKER.ID))
                        .join(PROCESSOR).on(PROCESSOR_FILTER.FK_PROCESSOR_ID.eq(PROCESSOR.ID))
                        .where(condition)
                        .orderBy(orderFields)
                        .limit(offset, limit)
                        .fetch());
        return convert(criteria, result);
    }

    private ResultPage<ProcessorTask> convert(final ExpressionCriteria criteria,
                                              final Result<Record> result) {
        final List<ProcessorTask> list = convert(result);
        return ResultPage.createCriterialBasedList(list, criteria);
    }

    private List<ProcessorTask> convert(final Result<Record> result) {
        return result.map(record -> {
            final Integer processorFilterId = record.get(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID);
            final Optional<ProcessorFilter> processorFilter = processorFilterCache.get(processorFilterId);
            return RECORD_TO_PROCESSOR_TASK_MAPPER.apply(record)
                    .copy()
                    .processorFilter(processorFilter.orElse(null))
                    .build();
        });
    }

//    private List<ProcessorTask> convert(final Result<Record> result) {
//        final Map<Integer, ProcessorFilter> processorFilterCache = new HashMap<>();
//        return result.map(record -> {
//            final Integer processorFilterId = record.get(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID);
//            final ProcessorFilter processorFilter = processorFilterCache.computeIfAbsent(processorFilterId,
//                    pfid -> {
//                        final Processor processor = RECORD_TO_PROCESSOR_MAPPER.apply(record);
//                        final ProcessorFilterTracker processorFilterTracker =
//                                RECORD_TO_PROCESSOR_FILTER_TRACKER_MAPPER.apply(record);
//
//                        final ProcessorFilter filter = RECORD_TO_PROCESSOR_FILTER_MAPPER.apply(record);
//                        filter.setProcessor(processor);
//                        filter.setProcessorFilterTracker(processorFilterTracker);
//                        return marshaller.unmarshal(filter);
//                    });
//
//            final ProcessorTask processorTask = RECORD_TO_PROCESSOR_TASK_MAPPER.apply(record);
//            processorTask.setProcessorFilter(marshaller.unmarshal(processorFilter));
//
//            return processorTask;
//        });
//    }

    @Override
    public ResultPage<ProcessorTaskSummary> findSummary(final ExpressionCriteria criteria) {
        final Condition condition = expressionMapper.apply(criteria.getExpression());
        final Collection<OrderField<?>> orderFields = JooqUtil.getOrderFields(FIELD_MAP, criteria);
        final PageRequest pageRequest = criteria.getPageRequest();
        final int offset = JooqUtil.getOffset(pageRequest);
        final int limit = JooqUtil.getLimit(pageRequest, true);
        final Result<Record6<String, String, String, Integer, Byte, Integer>> result =
                JooqUtil.contextResult(processorDbConnProvider, context -> context
                        .select(
                                PROCESSOR.TASK_TYPE,
                                PROCESSOR_FEED.NAME,
                                PROCESSOR.PIPELINE_UUID,
                                PROCESSOR_FILTER.PRIORITY,
                                PROCESSOR_TASK.STATUS,
                                COUNT
                        )
                        .from(PROCESSOR_TASK)
                        .leftOuterJoin(PROCESSOR_NODE).on(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(PROCESSOR_NODE.ID))
                        .join(PROCESSOR_FEED).on(PROCESSOR_TASK.FK_PROCESSOR_FEED_ID.eq(PROCESSOR_FEED.ID))
                        .join(PROCESSOR_FILTER).on(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(PROCESSOR_FILTER.ID))
                        .join(PROCESSOR).on(PROCESSOR_FILTER.FK_PROCESSOR_ID.eq(PROCESSOR.ID))
                        .where(condition)
                        .groupBy(
                                PROCESSOR.TASK_TYPE,
                                PROCESSOR_FEED.NAME,
                                PROCESSOR.PIPELINE_UUID,
                                PROCESSOR_FILTER.PRIORITY,
                                PROCESSOR_TASK.STATUS)
                        .orderBy(orderFields)
                        .limit(offset, limit)
                        .fetch());

        final List<ProcessorTaskSummary> list = result.map(record -> {
            final ProcessorType processorType = ProcessorType.fromDisplayValue(record.get(PROCESSOR.TASK_TYPE));
            final String docType;
            if (ProcessorType.STREAMING_ANALYTIC.equals(processorType)) {
                docType = AnalyticRuleDoc.TYPE;
            } else {
                docType = PipelineDoc.TYPE;
            }

            final String feed = record.get(PROCESSOR_FEED.NAME);
            final String pipelineUuid = record.get(PROCESSOR.PIPELINE_UUID);
            final int priority = record.get(PROCESSOR_FILTER.PRIORITY);
            final TaskStatus status = TaskStatus.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(record.get(
                    PROCESSOR_TASK.STATUS));
            final int count = record.get(COUNT);
            DocRef pipelineDocRef = new DocRef(docType, pipelineUuid);
            final Optional<String> pipelineName = docFinder.getName(pipelineDocRef);
            if (pipelineName.isPresent()) {
                pipelineDocRef = pipelineDocRef.copy().name(pipelineName.get()).build();
            }
            return new ProcessorTaskSummary(pipelineDocRef, feed, priority, status, (long) count);
        });

        return ResultPage.createCriterialBasedList(list, criteria);
    }

    private boolean isUsed(final Set<String> fieldSet,
                           final String[] resultFields,
                           final ExpressionCriteria criteria) {
        return Arrays.stream(resultFields).filter(Objects::nonNull).anyMatch(fieldSet::contains) ||
               ExpressionUtil.termCount(criteria.getExpression(), fieldSet) > 0;
    }

    @Override
    public void search(final ExpressionCriteria criteria,
                       final FieldIndex fieldIndex,
                       final ValuesConsumer consumer) {
        final Set<String> processorFields = Set.of(
                ProcessorTaskFields.PROCESSOR_FILTER_ID.getFldName(),
                ProcessorTaskFields.PROCESSOR_FILTER_PRIORITY.getFldName());

        validateExpressionTerms(criteria.getExpression());

        final String[] fieldNames = fieldIndex.getFields();
        final boolean nodeUsed = isUsed(Set.of(ProcessorTaskFields.NODE_NAME.getFldName()), fieldNames, criteria);
        final boolean feedUsed = isUsed(Set.of(ProcessorTaskFields.FEED.getFldName()), fieldNames, criteria);
        final boolean processorFilterUsed = isUsed(processorFields, fieldNames, criteria);
        final boolean processorUsed =
                isUsed(Set.of(ProcessorTaskFields.PROCESSOR_ID.getFldName()), fieldNames, criteria);
        final boolean pipelineUsed =
                isUsed(Set.of(
                        ProcessorTaskFields.PIPELINE.getFldName(),
                        ProcessorTaskFields.PIPELINE_NAME.getFldName()), fieldNames, criteria);

        final PageRequest pageRequest = criteria.getPageRequest();
        final Condition condition = expressionMapper.apply(criteria.getExpression());
        final Collection<OrderField<?>> orderFields = JooqUtil.getOrderFields(FIELD_MAP, criteria);
        final List<Field<?>> dbFields = new ArrayList<>(valueMapper.getDbFieldsByNameAsList(fieldNames));
        final Mapper<?>[] mappers = valueMapper.getMappersForFieldNames(fieldNames);

        JooqUtil.context(processorDbConnProvider, context -> {
            Integer offset = null;
            Integer numberOfRows = null;

            if (pageRequest != null) {
                offset = pageRequest.getOffset();
                numberOfRows = pageRequest.getLength();
            }

            SelectJoinStep<Record> select = context.select(dbFields).from(PROCESSOR_TASK);
            if (nodeUsed) {
                select = select.leftOuterJoin(PROCESSOR_NODE)
                        .on(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.eq(PROCESSOR_NODE.ID));
            }
            if (feedUsed) {
                select = select.leftOuterJoin(PROCESSOR_FEED)
                        .on(PROCESSOR_TASK.FK_PROCESSOR_FEED_ID.eq(PROCESSOR_FEED.ID));
            }
            if (processorFilterUsed || processorUsed || pipelineUsed) {
                select = select.join(PROCESSOR_FILTER)
                        .on(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(PROCESSOR_FILTER.ID));
            }
            if (processorUsed || pipelineUsed) {
                select = select.join(PROCESSOR)
                        .on(PROCESSOR_FILTER.FK_PROCESSOR_ID.eq(PROCESSOR.ID));
            }

            try (final Cursor<?> cursor = select
                    .where(condition)
                    .orderBy(orderFields)
                    .limit(offset, numberOfRows)
                    .fetchLazy()) {

                while (cursor.hasNext()) {
                    final Result<?> result = cursor.fetchNext(BATCH_SIZE);

                    result.forEach(r -> {
                        final Val[] arr = new Val[fieldNames.length];
                        for (int i = 0; i < fieldNames.length; i++) {
                            Val val = ValNull.INSTANCE;
                            final Mapper<?> mapper = mappers[i];
                            if (mapper != null) {
                                val = mapper.map(r);
                            }
                            arr[i] = val;
                        }
                        consumer.accept(Val.of(arr));
                    });
                }
            }
        });
    }

    @Override
    public TaskStatusChange changeTaskStatus(final ProcessorTask processorTask,
                                             final String nodeName,
                                             final TaskStatus status,
                                             final Long startTime,
                                             final Long endTime,
                                             final String reason,
                                             final boolean countFault) {
        LOGGER.debug(() -> LogUtil.message(
                "changeTaskStatus({}) - Changing task status on node {}, {}",
                status, nodeName, processorTask));
        final ProcessorTask updated = processorTask.copy()
                .nodeName(nodeName)
                .status(status)
                .statusTimeMs(System.currentTimeMillis())
                .startTimeMs(startTime)
                .endTimeMs(endTime)
                // Setting a task to PROCESSING starts a new run of it.
                .runCount(TaskStatus.PROCESSING.equals(status)
                        ? processorTask.getRunCount() + 1
                        : processorTask.getRunCount())
                .faultCount(countFault
                        ? processorTask.getFaultCount() + 1
                        : processorTask.getFaultCount())
                .reason(truncateReason(reason))
                .build();

        // An interrupt must not stop the status from being changed, as that would leave the task to be reaped, so
        // it is put off until this has finished.
        boolean interrupted = Thread.interrupted();
        boolean replyLost = false;
        RuntimeException lastError = null;
        try {
            for (int tries = 0; tries < MAX_TASK_STATUS_UPDATE_TRIES; tries++) {
                if (tries > 0) {
                    // Wait before trying this operation again.
                    try {
                        waitBeforeTryingStatusUpdateAgain();
                    } catch (final InterruptedException e) {
                        LOGGER.debug(e::getMessage, e);
                        interrupted = true;
                    }
                }

                try {
                    final Integer nodeId = nodeName != null
                            ? processorNodeCache.getOrCreate(nodeName)
                            : null;

                    final boolean done;
                    try {
                        done = updateProcessorTask(nodeId, processorTask, updated);
                    } catch (final RuntimeException e) {
                        // The update may have been made, and only the reply to it lost.
                        replyLost = true;
                        throw e;
                    }

                    // An update that is refused after an earlier one's reply was lost may be because the earlier
                    // one was made.
                    if (done || (replyLost && isUpdateMade(nodeId, processorTask, updated))) {
                        return TaskStatusChange.done(updated.copy()
                                .version(processorTask.getVersion() + 1)
                                .build());
                    }

                    // gh-5699. The version check failed: the task has been changed by
                    // something else since we last saw it, which for a task we believed we
                    // held means we have lost the lease - most likely the reaper decided
                    // our heartbeat was dead and returned the task to CREATED, possibly
                    // for another node to claim. An earlier version of this method
                    // reloaded the row and re-applied the status change over the top;
                    // that force-write is exactly how a half-dead node stamps COMPLETE on
                    // a task another node now owns, so we now log loudly and abandon the
                    // write instead (PROCESSOR_WORKER_TASK_QUEUEING_DESIGN.md §3.4).
                    reportLostLease(processorTask, status);
                    return TaskStatusChange.lost();

                } catch (final RuntimeException e) {
                    // A thrown exception is a transient problem (deadlock, connection loss),
                    // not a version verdict, so retrying with the SAME expected version is
                    // safe - it can only ever succeed against an unchanged row.
                    LOGGER.debug(() -> LogUtil.message(
                            "changeTaskStatus({}) - {} - retrying {}",
                            status, e.getMessage(), processorTask), e);
                    lastError = e;
                    if (Thread.interrupted()) {
                        interrupted = true;
                    }
                }
            }

            final RuntimeException error = lastError;
            LOGGER.error(() -> LogUtil.message("Error changing task status to {} for task '{}': {}",
                    status, processorTask, NullSafe.get(error, Exception::getMessage)), error);
            return TaskStatusChange.unknown();

        } finally {
            if (interrupted) {
                // Continue to interrupt this thread.
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public int putBackRetryTasks(final int filterId, final Instant statusOlderThan, final int limit) {
        final Condition condition = PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(filterId)
                .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.RETRY.getPrimitiveValue()))
                .and(PROCESSOR_TASK.STATUS_TIME_MS.lt(statusOlderThan.toEpochMilli()));

        // Found by a read that takes no locks, as it may have to look at a lot of tasks that are still waiting.
        final List<Long> ids = JooqUtil.contextResult(processorDbConnProvider, context -> context
                .select(PROCESSOR_TASK.ID)
                .from(PROCESSOR_TASK)
                .where(condition)
                .orderBy(PROCESSOR_TASK.STATUS_TIME_MS, PROCESSOR_TASK.ID)
                .limit(limit)
                .fetch(PROCESSOR_TASK.ID));
        if (ids.isEmpty()) {
            return 0;
        }

        final int count = JooqUtil.contextResult(processorDbConnProvider, context ->
                JooqUtil.withDeadlockRetries(() -> context
                                .update(PROCESSOR_TASK)
                                .setNull(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID)
                                .set(PROCESSOR_TASK.STATUS, TaskStatus.CREATED.getPrimitiveValue())
                                .set(PROCESSOR_TASK.STATUS_TIME_MS, System.currentTimeMillis())
                                .setNull(PROCESSOR_TASK.START_TIME_MS)
                                .setNull(PROCESSOR_TASK.END_TIME_MS)
                                .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                                .where(PROCESSOR_TASK.ID.in(ids))
                                // They may have been changed since they were found.
                                .and(condition)
                                .execute(),
                        () -> LogUtil.message(
                                "putBackRetryTasks - filterId: {}, statusOlderThan: {}", filterId, statusOlderThan)));
        LOGGER.debug(() -> LogUtil.message(
                "putBackRetryTasks() - put back {} tasks of filter {}", count, filterId));
        return count;
    }

    @Override
    public boolean completeHeld(final long taskId, final int runCount) {
        // The times of the run are kept, as it is the run that was completed.
        return JooqUtil.contextResult(processorDbConnProvider, context ->
                JooqUtil.withDeadlockRetries(() -> context
                                .update(PROCESSOR_TASK)
                                .set(PROCESSOR_TASK.STATUS, TaskStatus.COMPLETE.getPrimitiveValue())
                                .set(PROCESSOR_TASK.STATUS_TIME_MS, System.currentTimeMillis())
                                .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                                .where(heldBy(taskId, runCount))
                                .execute(),
                        () -> LogUtil.message("completeHeld - taskId: {}, runCount: {}", taskId, runCount))) == 1;
    }

    @Override
    public boolean putBackHeld(final long taskId, final int runCount, final String reason) {
        return JooqUtil.contextResult(processorDbConnProvider, context -> changeStatus(
                context,
                null,
                TaskStatus.CREATED,
                System.currentTimeMillis(),
                DSL.val(truncateReason(reason)),
                heldBy(taskId, runCount))) == 1;
    }

    private Condition heldBy(final long taskId, final int runCount) {
        return PROCESSOR_TASK.ID.eq(taskId)
                .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.COMMITTING.getPrimitiveValue()))
                .and(PROCESSOR_TASK.RUN_COUNT.eq(runCount));
    }

    @Override
    public Map<Long, ProcessorTaskState> getStates(final Collection<Long> taskIds) {
        final Map<Long, ProcessorTaskState> states = new HashMap<>();
        final List<Long> ids = taskIds.stream().distinct().toList();
        for (int from = 0; from < ids.size(); from += BATCH_SIZE) {
            final List<Long> batch = ids.subList(from, Math.min(from + BATCH_SIZE, ids.size()));
            JooqUtil.contextResult(processorDbConnProvider, context -> context
                            .select(PROCESSOR_TASK.ID, PROCESSOR_TASK.STATUS, PROCESSOR_TASK.RUN_COUNT)
                            .from(PROCESSOR_TASK)
                            .where(PROCESSOR_TASK.ID.in(batch))
                            .fetch())
                    .forEach(record -> states.put(record.get(PROCESSOR_TASK.ID), toState(record)));
        }
        // Those that no longer exist.
        ids.forEach(id -> states.computeIfAbsent(id, missing ->
                new ProcessorTaskState(missing, TaskStatus.DELETED, 0)));
        return states;
    }

    @Override
    public List<ProcessorTaskState> findHeld(final Instant olderThan, final long afterId, final int limit) {
        return JooqUtil.contextResult(processorDbConnProvider, context -> context
                        .select(PROCESSOR_TASK.ID, PROCESSOR_TASK.STATUS, PROCESSOR_TASK.RUN_COUNT)
                        .from(PROCESSOR_TASK)
                        .where(PROCESSOR_TASK.STATUS.eq(TaskStatus.COMMITTING.getPrimitiveValue()))
                        .and(PROCESSOR_TASK.STATUS_TIME_MS.lt(olderThan.toEpochMilli()))
                        .and(PROCESSOR_TASK.ID.gt(afterId))
                        .orderBy(PROCESSOR_TASK.ID)
                        .limit(limit)
                        .fetch())
                .map(this::toState);
    }

    private ProcessorTaskState toState(final Record3<Long, Byte, Integer> record) {
        return new ProcessorTaskState(
                record.get(PROCESSOR_TASK.ID),
                TaskStatus.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(record.get(PROCESSOR_TASK.STATUS)),
                record.get(PROCESSOR_TASK.RUN_COUNT));
    }

    @Override
    public Map<Integer, Integer> countRetryTasksByFilter() {
        return JooqUtil.contextResult(processorDbConnProvider, context -> context
                        .select(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID, COUNT)
                        .from(PROCESSOR_TASK)
                        .where(PROCESSOR_TASK.STATUS.eq(TaskStatus.RETRY.getPrimitiveValue()))
                        .groupBy(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID)
                        .fetch())
                .intoMap(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID, COUNT);
    }

    @Override
    public Optional<String> findLatestRetryReason(final int filterId) {
        return JooqUtil.contextResult(processorDbConnProvider, context -> context
                .select(PROCESSOR_TASK.REASON)
                .from(PROCESSOR_TASK)
                .where(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(filterId))
                .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.RETRY.getPrimitiveValue()))
                .orderBy(PROCESSOR_TASK.STATUS_TIME_MS.desc(), PROCESSOR_TASK.ID.desc())
                .limit(1)
                .fetchOptional(PROCESSOR_TASK.REASON));
    }

    /**
     * Diagnose and report a failed version check on a status change. Deletion and aborting are
     * routine and reported quietly; anything else means the task was taken from us while we thought we
     * held it, which is the loud case - it implies this node processed (or is processing)
     * work whose output may be duplicated elsewhere.
     */
    private void reportLostLease(final ProcessorTask processorTask, final TaskStatus newStatus) {
        final ProcessorTask reloaded = fetch(processorTask).orElse(null);
        if (reloaded == null) {
            LOGGER.warn(() -> LogUtil.message(
                    "changeTaskStatus({}) - Abandoning status change, task does not exist, " +
                    "task may have been physically deleted {}",
                    newStatus, processorTask));
        } else if (TaskStatus.PROCESSING.equals(newStatus)) {
            // Nothing has been done, so nothing can be duplicated.
            LOGGER.warn("changeTaskStatus({}) - Not starting task as it has changed since it was handed out {}",
                    newStatus, processorTask);
        } else if (TaskStatus.DELETED.equals(reloaded.getStatus())
                   || TaskStatus.ABORTED.equals(reloaded.getStatus())) {
            LOGGER.warn(() -> LogUtil.message(
                    "changeTaskStatus({}) - Abandoning status change, task has been {} {}",
                    newStatus,
                    TaskStatus.DELETED.equals(reloaded.getStatus())
                            ? "logically deleted"
                            : "aborted",
                    processorTask));
        } else {
            LOGGER.error(() -> LogUtil.message(
                    "changeTaskStatus({}) - LEASE LOST - task was changed by another node while this " +
                    "node held it, so the status change is abandoned rather than overwriting. " +
                    "This node's work on the task may be duplicated by the task's new owner. " +
                    "Task as this node knew it: {}. Task as it now is: status {}, version {}, " +
                    "status time {}.",
                    newStatus,
                    processorTask,
                    reloaded.getStatus(),
                    reloaded.getVersion(),
                    reloaded.getStatusTimeMs()));
        }
    }

    /// Waits after an error updating a task's status before trying again. Not private so that a test can skip the
    /// wait.
    ///
    /// @throws InterruptedException If the thread is interrupted while waiting.
    void waitBeforeTryingStatusUpdateAgain() throws InterruptedException {
        Thread.sleep(TASK_STATUS_UPDATE_ERROR_DELAY_MS);
    }

    /// Updates a task, but only if it still has the version the caller last knew. Not private so that a test can make
    /// it fail.
    ///
    /// @param nodeId   The id of the node to give it, or null.
    /// @param expected The task as the caller last knew it.
    /// @param updated  The task as it is to be.
    /// @return True if it was updated.
    boolean updateProcessorTask(final Integer nodeId,
                                final ProcessorTask expected,
                                final ProcessorTask updated) {
        final int runCountIncrement = updated.getRunCount() - expected.getRunCount();
        final int faultCountIncrement = updated.getFaultCount() - expected.getFaultCount();
        return JooqUtil.contextResult(processorDbConnProvider, context -> context
                .update(PROCESSOR_TASK)
                .set(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID, nodeId)
                .set(PROCESSOR_TASK.STATUS, updated.getStatus().getPrimitiveValue())
                .set(PROCESSOR_TASK.STATUS_TIME_MS, updated.getStatusTimeMs())
                .set(PROCESSOR_TASK.START_TIME_MS, updated.getStartTimeMs())
                .set(PROCESSOR_TASK.END_TIME_MS, updated.getEndTimeMs())
                .set(PROCESSOR_TASK.RUN_COUNT, PROCESSOR_TASK.RUN_COUNT.plus(runCountIncrement))
                .set(PROCESSOR_TASK.FAULT_COUNT, PROCESSOR_TASK.FAULT_COUNT.plus(faultCountIncrement))
                .set(PROCESSOR_TASK.REASON, updated.getReason())
                .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                .where(PROCESSOR_TASK.ID.eq(expected.getId()))
                .and(PROCESSOR_TASK.VERSION.eq(expected.getVersion()))
                .execute()) == 1;
    }

    // Finds out whether a task is just as it would be if an update had been made and nothing had changed it since.
    private boolean isUpdateMade(final Integer nodeId,
                                 final ProcessorTask expected,
                                 final ProcessorTask updated) {
        return JooqUtil.contextResult(processorDbConnProvider, context -> context
                .fetchExists(PROCESSOR_TASK,
                        PROCESSOR_TASK.ID.eq(expected.getId())
                                .and(PROCESSOR_TASK.VERSION.eq(expected.getVersion() + 1))
                                .and(PROCESSOR_TASK.STATUS.eq(updated.getStatus().getPrimitiveValue()))
                                .and(PROCESSOR_TASK.RUN_COUNT.eq(updated.getRunCount()))
                                .and(PROCESSOR_TASK.FK_PROCESSOR_NODE_ID.isNotDistinctFrom(nodeId))));
    }

    private String truncateReason(final String reason) {
        // Half of a character that takes two chars can't be stored, so one is never split.
        return StringUtil.truncate(reason, PROCESSOR_TASK.REASON.getDataType().length());
    }

    private Optional<ProcessorTask> fetch(final ProcessorTask processorTask) {
        return JooqUtil.contextResult(processorDbConnProvider, context -> context
                .select(PROCESSOR_TASK.ID,
                        PROCESSOR_TASK.VERSION,
                        PROCESSOR_TASK.META_ID,
                        PROCESSOR_TASK.DATA,
                        PROCESSOR_TASK.FK_PROCESSOR_NODE_ID,
                        PROCESSOR_TASK.FK_PROCESSOR_FEED_ID,
                        PROCESSOR_TASK.CREATE_TIME_MS,
                        PROCESSOR_TASK.STATUS_TIME_MS,
                        PROCESSOR_TASK.START_TIME_MS,
                        PROCESSOR_TASK.END_TIME_MS,
                        PROCESSOR_TASK.STATUS,
                        PROCESSOR_TASK.RUN_COUNT,
                        PROCESSOR_TASK.FAULT_COUNT,
                        PROCESSOR_TASK.REASON)
                .from(PROCESSOR_TASK)
                .where(PROCESSOR_TASK.ID.eq(processorTask.getId()))
                .fetchOptional()
                .map(record -> processorTask
                        .copy()
                        .id(record.get(PROCESSOR_TASK.ID))
                        .version(record.get(PROCESSOR_TASK.VERSION))
                        .metaId(record.get(PROCESSOR_TASK.META_ID))
                        .data(record.get(PROCESSOR_TASK.DATA))
                        .createTimeMs(record.get(PROCESSOR_TASK.CREATE_TIME_MS))
                        .statusTimeMs(record.get(PROCESSOR_TASK.STATUS_TIME_MS))
                        .startTimeMs(record.get(PROCESSOR_TASK.START_TIME_MS))
                        .endTimeMs(record.get(PROCESSOR_TASK.END_TIME_MS))
                        .status(TaskStatus.PRIMITIVE_VALUE_CONVERTER
                                .fromPrimitiveValue(record.get(PROCESSOR_TASK.STATUS)))
                        .runCount(record.get(PROCESSOR_TASK.RUN_COUNT))
                        .faultCount(record.get(PROCESSOR_TASK.FAULT_COUNT))
                        .reason(record.get(PROCESSOR_TASK.REASON))
                        .build()));
    }

    private boolean validateExpressionTerms(final ExpressionItem expressionItem) {
        // TODO: 31/10/2022 Ideally this would be done in CommonExpressionMapper but we
        //  seem to have a load of expressions using unsupported conditions so would get
        //  exceptions all over the place.

        if (expressionItem == null) {
            return true;
        } else {
            final Map<String, QueryField> fieldMap = ProcessorTaskFields.getFieldMap();

            return ExpressionUtil.validateExpressionTerms(expressionItem, term -> {
                final QueryField field = fieldMap.get(term.getField());
                if (field == null) {
                    throw new RuntimeException(LogUtil.message("Unknown field {} in term {}, in expression {}",
                            term.getField(), term, expressionItem));
                } else {
                    final boolean isValid = field.supportsCondition(term.getCondition());
                    if (!isValid) {
                        throw new RuntimeException(LogUtil.message("Condition '{}' is not supported by field '{}' " +
                                                                   "of type {}. Term: {}",
                                term.getCondition(),
                                term.getField(),
                                field.getFldType(), term));
                    } else {
                        return true;
                    }
                }
            });
        }
    }

    // The pipelines of some names, which may have wildcards, each with its uuid.
    private List<Map.Entry<String, String>> findPipelines(final List<String> pipelineNames) {
        // Can't cache this in a simple map due to pipes being renamed, but
        // docRefInfoService should cache most of this anyway.
        return docFinder.findByNames(PipelineDoc.TYPE, pipelineNames, true)
                .stream()
                .map(docRef -> Map.entry(docRef.getName(), docRef.getUuid()))
                .toList();
    }

    // The status of exactly the name a row shows, or null if there is none.
    private static Byte exactStatus(final String displayValue) {
        for (final TaskStatus status : TaskStatus.values()) {
            if (status.getDisplayValue().equals(displayValue)) {
                return status.getPrimitiveValue();
            }
        }
        return null;
    }

    @Override
    public int logicalDeleteByProcessorFilterId(final int processorFilterId) {
        final int count = JooqUtil.withDeadlockRetries(
                () ->
                        JooqUtil.contextResult(processorDbConnProvider, context -> context
                                .update(PROCESSOR_TASK)
                                .set(PROCESSOR_TASK.STATUS, TaskStatus.DELETED.getPrimitiveValue())
                                .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                                .set(PROCESSOR_TASK.STATUS_TIME_MS, Instant.now().toEpochMilli())
                                .setNull(PROCESSOR_TASK.REASON)
                                .where(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(processorFilterId))
                                .and(DELETED_WITH_FILTER_CONDITION)
                                .execute()),
                () -> "");

        LOGGER.debug("Logically deleted {} processor tasks", count);
        return count;
    }

    @Override
    public int logicalDeleteByProcessorId(final int processorId) {
        final int count = JooqUtil.withDeadlockRetries(
                () -> JooqUtil.contextResult(processorDbConnProvider, context -> {
                    final UpdateConditionStep<ProcessorTaskRecord> query = context
                            .update(PROCESSOR_TASK)
                            .set(PROCESSOR_TASK.STATUS, TaskStatus.DELETED.getPrimitiveValue())
                            .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                            .set(PROCESSOR_TASK.STATUS_TIME_MS, Instant.now().toEpochMilli())
                            .setNull(PROCESSOR_TASK.REASON)
                            .where(DSL.exists(
                                    DSL.selectZero()
                                            .from(PROCESSOR_FILTER)
                                            .innerJoin(PROCESSOR)
                                            .on(PROCESSOR_FILTER.FK_PROCESSOR_ID.eq(PROCESSOR.ID))
                                            .where(PROCESSOR.ID.eq(processorId))
                                            .and(PROCESSOR_FILTER.ID.eq(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID))))
                            .and(DELETED_WITH_FILTER_CONDITION);

                    LOGGER.trace("logicalDeleteByProcessorId query:\n{}", query);
                    return query.execute();
                }),
                () -> "Logically delete tasks for processorId: " + processorId
        );
        LOGGER.debug("Logically deleted {} processor tasks", count);
        return count;
    }

    /**
     * Logically delete tasks that are associated with filters that have been logically deleted for longer than the
     * threshold.
     *
     * @param deleteThreshold Only logically delete tasks with an update time older than the threshold.
     * @return The number of logically deleted tasks.
     */
    @Override
    public int logicalDeleteForDeletedProcessorFilters(final Instant deleteThreshold) {
        final List<Integer> result =
                JooqUtil.contextResult(processorDbConnProvider, context -> context
                        .select(PROCESSOR_FILTER.ID)
                        .from(PROCESSOR_FILTER)
                        .where(PROCESSOR_FILTER.DELETED.eq(true))
                        .and(PROCESSOR_FILTER.UPDATE_TIME_MS.lessThan(deleteThreshold.toEpochMilli()))
                        .fetch(PROCESSOR_FILTER.ID));

        LOGGER.debug(() ->
                LogUtil.message("Found {} logically deleted filters with an update time older than {}",
                        result.size(), deleteThreshold));

        final AtomicInteger totalCount = new AtomicInteger();
        // Delete one by one.
        result.forEach(processorFilterId -> {
            try {
                final int count = JooqUtil.withDeadlockRetries(() ->
                                JooqUtil.contextResult(processorDbConnProvider, context -> context
                                        .update(PROCESSOR_TASK)
                                        .set(PROCESSOR_TASK.STATUS, TaskStatus.DELETED.getPrimitiveValue())
                                        .set(PROCESSOR_TASK.VERSION, PROCESSOR_TASK.VERSION.plus(1))
                                        .set(PROCESSOR_TASK.STATUS_TIME_MS, Instant.now().toEpochMilli())
                                        .setNull(PROCESSOR_TASK.REASON)
                                        .where(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(processorFilterId))
                                        .and(PROCESSOR_TASK.STATUS.notEqual(TaskStatus.DELETED.getPrimitiveValue()))
                                        .execute()),
                        () -> "Logically delete processor tasks for processorFilterId {}");

                LOGGER.debug("Logically deleted {} processor tasks for processorFilterId {}", count, processorFilterId);
                totalCount.addAndGet(count);
            } catch (final DataAccessException e) {
                if (e.getCause() instanceof final SQLIntegrityConstraintViolationException sqlEx) {
                    LOGGER.debug("Expected constraint violation exception: " + sqlEx.getMessage(), e);
                } else {
                    throw e;
                }
            }
        });
        LOGGER.debug(() -> "logicalDeleteForDeletedProcessorFilters returning: " + totalCount.get());

        return totalCount.get();
    }

    /**
     * Physically delete tasks that are logically deleted or complete for longer than the threshold.
     *
     * @param deleteThreshold Only physically delete tasks with an update time older than the threshold.
     * @return The number of physically deleted tasks.
     */
    @Override
    public int physicallyDeleteOldTasks(final Instant deleteThreshold) {
        LOGGER.debug("Deleting old COMPLETE or DELETED processor tasks");
        return physicallyDeleteOldTasks(
                PROCESSOR_TASK.STATUS.in(
                        TaskStatus.COMPLETE.getPrimitiveValue(),
                        TaskStatus.DELETED.getPrimitiveValue()),
                deleteThreshold);
    }

    @Override
    public int physicallyDeleteOldAbortedTasks(final Instant deleteThreshold) {
        LOGGER.debug("Deleting old ABORTED processor tasks");
        return physicallyDeleteOldTasks(
                PROCESSOR_TASK.STATUS.eq(TaskStatus.ABORTED.getPrimitiveValue()),
                deleteThreshold);
    }

    private int physicallyDeleteOldTasks(final Condition statusCondition, final Instant deleteThreshold) {
        final AtomicInteger totalDeleteCount = new AtomicInteger();
        final Condition condition = DSL.and(
                statusCondition,
                PROCESSOR_TASK.STATUS_TIME_MS.isNull()
                        .or(PROCESSOR_TASK.STATUS_TIME_MS.lessThan(deleteThreshold.toEpochMilli())));
        LOGGER.debug("Using condition: {}", condition);
        while (true) {
            final List<Long> idList = JooqUtil.contextResult(processorDbConnProvider, context ->
                    context
                            .select(PROCESSOR_TASK.ID)
                            .from(PROCESSOR_TASK)
                            .where(condition)
                            .limit(BATCH_SIZE)
                            .fetch()
                            .map(Record1::value1));

            if (NullSafe.isEmptyCollection(idList)) {
                LOGGER.debug("No IDs found, breaking out of loop");
                break;
            }

            // Ideally we would re-use the additional status/time condition as we are doing this
            // outside of a txn so state may have changed, but we don't have code that un-logically-deletes.
            // The where on the idList should mean we don't create any gap-locks or next-key locks which
            // can deadlock updates on this table
            final int count = JooqUtil.contextResult(processorDbConnProvider, context ->
                    context
                            .deleteFrom(PROCESSOR_TASK)
                            .where(PROCESSOR_TASK.ID.in(idList))
                            .execute());

            totalDeleteCount.addAndGet(count);

            LOGGER.debug(() -> LogUtil.message(
                    "Physically deleted a batch of {} processor tasks with status time older than {} " +
                    "for an idList size of {}, totalDeleteCount: {}",
                    count, deleteThreshold, idList.size(), totalDeleteCount));
        }

        LOGGER.debug("Physically deleted {} processor tasks with status time older than {}",
                totalDeleteCount, deleteThreshold);
        return totalDeleteCount.get();
    }

    @Override
    public List<ExistingCreatedTask> findExistingCreatedTasks(final long lastTaskId,
                                                              final int filterId,
                                                              final int limit) {
        final Result<Record2<Long, Long>> records = JooqUtil.contextResult(processorDbConnProvider, context ->
                context
                        .select(PROCESSOR_TASK.ID, PROCESSOR_TASK.META_ID)
                        .from(PROCESSOR_TASK)
                        .where(PROCESSOR_TASK.ID.gt(lastTaskId))
                        .and(PROCESSOR_TASK.STATUS.eq(TaskStatus.CREATED.getPrimitiveValue()))
                        .and(PROCESSOR_TASK.FK_PROCESSOR_FILTER_ID.eq(filterId))
                        .orderBy(PROCESSOR_TASK.ID)
                        .limit(limit)
                        .fetch());
        return records.map(r -> new ExistingCreatedTask(r.value1(), r.value2()));
    }



// --------------------------------------------------------------------------------


    private static class CreationState {

        InclusiveRange streamIdRange;
        InclusiveRange streamMsRange;
        InclusiveRange eventIdRange;
        int totalTasksCreated;
        long eventCount;
    }
}
