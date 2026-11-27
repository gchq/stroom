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

import stroom.processor.api.ProcessorTaskListener;
import stroom.processor.shared.ProcessorTask;
import stroom.processor.shared.TaskStatus;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import jakarta.inject.Inject;

import java.util.List;
import java.util.function.Predicate;

/// Keeps the rows of `index_shard_task` in step with how each run of a processor task goes. The processor
/// decides the task's status. This only changes the rows, and completes tasks once their rows are committed.
/// A call that is missed, e.g. as the node dies, is made up for by the one-minute job.
class IndexShardTaskListener implements ProcessorTaskListener {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardTaskListener.class);

    // Tries at marking a held run's rows as written before leaving it to the one-minute job.
    private final IndexShardTaskDao taskDao;
    private final IndexShardTaskCompletion completion;
    private final IndexRunRegistry runRegistry;

    /// Creates the listener.
    ///
    /// @param taskDao     Reads and changes the tasks' rows.
    /// @param completion  Completes the tasks whose rows are all committed.
    /// @param runRegistry The runs on this node, from which each is taken out as it ends.
    @Inject
    IndexShardTaskListener(final IndexShardTaskDao taskDao,
                           final IndexShardTaskCompletion completion,
                           final IndexRunRegistry runRegistry) {
        this.taskDao = taskDao;
        this.completion = completion;
        this.runRegistry = runRegistry;
    }

    /// Turns the rows of earlier runs into purges, so that what they wrote is deleted before the shards are
    /// written to again, and the run starts with no rows.
    ///
    /// @param task The task, with the run's run count.
    @Override
    public void beforeRerun(final ProcessorTask task) {
        toPurges(task, row -> row.run() < task.getRunCount(), "it is being run again");
    }

    /// Marks the run's rows as *written*, as it has ended and its task is `Committing`, and completes the task
    /// if every shard it wrote to has committed already. Tried once, as this is the processor's thread. If it
    /// fails, the one-minute job does it for any held task whose rows are still being written.
    ///
    /// @param task The task, with the run's run count.
    @Override
    public void held(final ProcessorTask task) {
        runRegistry.remove(task.getId(), task.getRunCount());
        try {
            taskDao.markWritten(task.getId(), task.getRunCount());
            // Every shard may have closed before the run ended.
            completion.check(List.of(task.getId()));
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Unable to mark the rows of processor task {} as written, which "
                                               + "the one-minute job will do: {}",
                    task.getId(), LogUtil.exceptionMessage(e)), e);
        }
    }

    /// Turns all the task's rows into purges if it has been aborted. Rows of a task that is to be run again
    /// are left for that run to deal with.
    ///
    /// @param task   The task, with the run's run count.
    /// @param status The status it has been set to.
    @Override
    public void ended(final ProcessorTask task, final TaskStatus status) {
        runRegistry.remove(task.getId(), task.getRunCount());
        if (TaskStatus.ABORTED.equals(status)) {
            toPurges(task, row -> true, "it has been aborted");
        }
    }

    /// Turns the rows the run still has into purges, as its task has been taken from it.
    ///
    /// @param task The task, with the run's run count.
    @Override
    public void replaced(final ProcessorTask task) {
        runRegistry.remove(task.getId(), task.getRunCount());
        toPurges(task, row -> row.run() == task.getRunCount(), "its run has been replaced");
    }

    private void toPurges(final ProcessorTask task,
                          final Predicate<IndexShardTaskRow> filter,
                          final String reason) {
        final List<IndexShardTaskRow> rows = taskDao.findByTask(task.getId())
                .stream()
                .filter(filter)
                .toList();
        if (!rows.isEmpty()) {
            IndexShardPurger.logRequested(taskDao.toPurges(rows), reason);
        }
    }
}
