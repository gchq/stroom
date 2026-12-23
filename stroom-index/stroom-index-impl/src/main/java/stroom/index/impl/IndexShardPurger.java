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

package stroom.index.impl;

import stroom.processor.api.HeldProcessorTaskService;
import stroom.processor.api.ProcessorTaskState;
import stroom.processor.shared.TaskStatus;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/// Deletes what tasks indexed that is waiting to be purged from a shard, with a writer that has the shard open,
/// and records that it has, so that the writer's next commit removes the purges. Only the task's own documents
/// go, found by the internal fields every document a task indexes carries, so another task's copy of the same
/// stream stays. No commit is needed between a purge and new documents, as Lucene applies a delete only to the
/// documents added before it.
@Singleton
public class IndexShardPurger {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardPurger.class);

    private final IndexShardPurgeDao purgeDao;
    private final IndexShardTaskDao taskDao;
    private final HeldProcessorTaskService heldProcessorTaskService;
    private final IndexRunRegistry runRegistry;
    private final Provider<IndexShardWriterCache> indexShardWriterCacheProvider;

    /// Creates the purger.
    ///
    /// @param purgeDao                      Reads and marks the purges.
    /// @param taskDao                       Reads the rows of runs that may have to be stopped.
    /// @param heldProcessorTaskService      Reads the status of their tasks.
    /// @param runRegistry                   The runs on this node, which may have to be stopped.
    /// @param indexShardWriterCacheProvider The slots, through which a purge before writing is made, so that it
    ///                                      answers busy while a commit holds the writer.
    @Inject
    IndexShardPurger(final IndexShardPurgeDao purgeDao,
                     final IndexShardTaskDao taskDao,
                     final HeldProcessorTaskService heldProcessorTaskService,
                     final IndexRunRegistry runRegistry,
                     final Provider<IndexShardWriterCache> indexShardWriterCacheProvider) {
        this.purgeDao = purgeDao;
        this.taskDao = taskDao;
        this.heldProcessorTaskService = heldProcessorTaskService;
        this.runRegistry = runRegistry;
        this.indexShardWriterCacheProvider = indexShardWriterCacheProvider;
    }

    /// Logs that rows have been turned into purges, and why.
    ///
    /// @param rows   The rows that were turned into purges.
    /// @param reason Why, as a clause that follows "as", e.g. "it has been aborted".
    static void logRequested(final List<IndexShardTaskRow> rows, final String reason) {
        rows.stream()
                .collect(Collectors.groupingBy(IndexShardTaskRow::taskId))
                .forEach((taskId, taskRows) -> LOGGER.info(() -> LogUtil.message(
                        "Asked for what processor task {} indexed from stream {} to be purged from index shards "
                        + "{}, as {}",
                        taskId,
                        taskRows.getFirst().streamId(),
                        taskRows.stream()
                                .map(IndexShardTaskRow::indexShardId)
                                .collect(Collectors.toCollection(TreeSet::new)),
                        reason)));
    }

    /// Purges what earlier runs of a task indexed into a shard, before a run's first document goes into it
    /// (rule 1). Purges of other tasks are left to the commit and the sweep, as they can only delete their own
    /// task's documents.
    ///
    /// @param indexShardId The id of the shard.
    /// @param taskId       The id of the task the run belongs to.
    /// @param writer       The writer the run is about to write to.
    /// @throws IndexRunTrackingException If the purge could not be done or recorded as done, so that nothing
    ///                                   must be added to the shard.
    /// @throws ShardBusyException        If a commit holds the writer, so the document tries another shard.
    public void purgeBeforeWriting(final long indexShardId,
                                   final long taskId,
                                   final IndexShardWriter writer) {
        final Optional<IndexShardPurge> purge = purgeDao.fetch(indexShardId, taskId);
        if (purge.isPresent() && !writer.getWriterId().equals(purge.get().writerId())) {
            if (!purge(indexShardId, taskId, writer, true)) {
                throw new IndexRunTrackingException("Unable to purge what processor task " + taskId
                                                    + " indexed earlier from index shard " + indexShardId, null);
            }
        }
    }

    /// Purges everything that is waiting to be purged from a shard, e.g. before its writer commits (rule 2) or
    /// when a shard nobody has open is swept (rule 3). A purge that can't be done stays waiting, for the next
    /// commit.
    ///
    /// @param indexShardId The id of the shard.
    /// @param writer       The writer that has the shard open.
    public void purgeWaiting(final long indexShardId, final IndexShardWriter writer) {
        for (final IndexShardPurge purge : purgeDao.findByShard(indexShardId)) {
            if (purge.isWaiting()) {
                try {
                    // Not through the slot, as this is the commit's own purge, made holding the writer.
                    purge(indexShardId, purge.taskId(), writer, false);
                } catch (final RuntimeException e) {
                    LOGGER.error(() -> LogUtil.message(
                            "Unable to purge what processor task {} indexed from index shard {}: {}",
                            purge.taskId(), indexShardId, LogUtil.exceptionMessage(e)), e);
                }
            }
        }
    }

    /// Purges everything that is waiting to be purged from a shard within a use of its writer, for the sweep of
    /// shards nobody has open (D3). Each purge goes through the shard's slot, so a commit waits for it. A purge
    /// that can't be done stays waiting, for the next sweep or commit.
    ///
    /// @param indexShardId The id of the shard.
    /// @param writer       The writer, held by the caller's use.
    /// @throws ShardBusyException If a commit holds the writer, so the sweep tries again.
    public void purgeWaitingInUse(final long indexShardId, final IndexShardWriter writer) {
        for (final IndexShardPurge purge : purgeDao.findByShard(indexShardId)) {
            if (purge.isWaiting()) {
                try {
                    purge(indexShardId, purge.taskId(), writer, true);
                } catch (final ShardBusyException e) {
                    throw e;
                } catch (final RuntimeException e) {
                    LOGGER.error(() -> LogUtil.message(
                            "Unable to purge what processor task {} indexed from index shard {}: {}",
                            purge.taskId(), indexShardId, LogUtil.exceptionMessage(e)), e);
                }
            }
        }
    }

    // Purges of one shard take turns on its writer, and each looks at the purge again before it deletes. A purge
    // through the slot answers busy while a commit holds the writer: it goes through the slot before it takes
    // the writer's lock, which a commit holds for as long as it syncs. Returns false if the purge was not done,
    // or not recorded as done.
    private boolean purge(final long indexShardId,
                          final long taskId,
                          final IndexShardWriter writer,
                          final boolean throughSlot) {
        if (!throughSlot) {
            return purgeHoldingWriter(indexShardId, taskId, writer);
        }
        final AtomicBoolean done = new AtomicBoolean();
        indexShardWriterCacheProvider.get().runPurge(indexShardId, () ->
                done.set(purgeHoldingWriter(indexShardId, taskId, writer)));
        return done.get();
    }

    private boolean purgeHoldingWriter(final long indexShardId,
                                       final long taskId,
                                       final IndexShardWriter writer) {
        synchronized (writer) {
            final String writerId = Objects.requireNonNull(writer.getWriterId());
            Optional<IndexShardPurge> purge = purgeDao.fetch(indexShardId, taskId);
            if (purge.isEmpty() || writerId.equals(purge.get().writerId())) {
                // Done meanwhile, or already done by this writer.
                return true;
            }
            if (!purge.get().isWaiting()) {
                // Deleted by a writer that is no longer the shard's, so it was never committed.
                purgeDao.request(indexShardId, taskId, purge.get().streamId());
                purge = purgeDao.fetch(indexShardId, taskId);
                if (purge.isEmpty()) {
                    return true;
                }
            }
            final long streamId = purge.get().streamId();
            if (!stopReplacedRuns(indexShardId, taskId)) {
                // A document of a replaced run may still be going in, and would survive the delete.
                LOGGER.warn(() -> LogUtil.message("Not yet purging what processor task {} indexed from stream {} "
                                                  + "from index shard {}, as a replaced run of it is still adding "
                                                  + "a document. It is left for a later commit or the sweep.",
                        taskId, streamId, indexShardId));
                return false;
            }
            writer.deleteTaskDocuments(streamId, taskId);
            final boolean recorded = purgeDao.markDeleted(purge.get(), writerId).isPresent();
            LOGGER.info("Purged what processor task {} indexed from stream {} from index shard {}, to be "
                        + "committed{}", taskId, streamId, indexShardId, recorded
                    ? ""
                    : ", though the purge had changed meanwhile, so it is done again later");
            return recorded;
        }
    }

    // A run of this node of the task that wrote to the shard, but no longer has a row there and whose task is
    // no longer on it, has been replaced. Stopped now, it can add nothing after the documents are deleted.
    // Returns false if a run could not be stopped in time, as it was still adding a document.
    private boolean stopReplacedRuns(final long indexShardId, final long taskId) {
        final List<TaskIndexRunTracker> runs = runRegistry.findWriting(indexShardId, taskId);
        if (runs.isEmpty()) {
            return true;
        }
        final ProcessorTaskState state = heldProcessorTaskService.getStates(Set.of(taskId)).get(taskId);
        boolean allStopped = true;
        for (final TaskIndexRunTracker run : runs) {
            final boolean hasRow = taskDao.fetch(taskId, indexShardId)
                    .map(row -> row.run() == run.getRun())
                    .orElse(false);
            final boolean stillOnRun = state != null
                                       && TaskStatus.PROCESSING.equals(state.status())
                                       && state.runCount() == run.getRun();
            if (!hasRow && !stillOnRun && !run.stop()) {
                allStopped = false;
            }
        }
        return allStopped;
    }
}
