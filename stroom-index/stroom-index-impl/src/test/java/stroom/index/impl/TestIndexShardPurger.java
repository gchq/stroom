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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;

class TestIndexShardPurger {

    private static final long SHARD = 1;
    private static final long STREAM = 100;
    private static final long OWN_TASK = 10;
    private static final String WRITER = "writer";

    private IndexShardPurgeDao purgeDao;
    private IndexShardTaskDao taskDao;
    private HeldProcessorTaskService heldProcessorTaskService;
    private IndexRunRegistry runRegistry;
    private IndexShardWriter writer;
    private IndexShardWriterCache writerCache;
    private IndexShardPurger purger;

    @BeforeEach
    void setUp() {
        purgeDao = Mockito.mock(IndexShardPurgeDao.class);
        taskDao = Mockito.mock(IndexShardTaskDao.class);
        heldProcessorTaskService = Mockito.mock(HeldProcessorTaskService.class);
        runRegistry = new IndexRunRegistry();
        writer = Mockito.mock(IndexShardWriter.class);
        Mockito.when(writer.getWriterId()).thenReturn(WRITER);
        Mockito.when(purgeDao.fetch(SHARD, OWN_TASK)).thenReturn(Optional.empty());
        Mockito.when(purgeDao.markDeleted(any(), any())).thenAnswer(invocation -> Optional.of(
                invocation.<IndexShardPurge>getArgument(0)));
        writerCache = Mockito.mock(IndexShardWriterCache.class, Mockito.CALLS_REAL_METHODS);
        purger = new IndexShardPurger(purgeDao, taskDao, heldProcessorTaskService, runRegistry,
                () -> writerCache);
    }

    @Test
    void testBeforeWriting_onlyItsOwnTasksPurgeIsLookedAt() {
        purger.purgeBeforeWriting(SHARD, OWN_TASK, writer);

        // Purges of other tasks can't delete what this run writes, so are left to the commit and the sweep.
        Mockito.verify(purgeDao).fetch(SHARD, OWN_TASK);
        Mockito.verify(purgeDao, Mockito.never()).findByShard(anyLong());
        Mockito.verify(writer, Mockito.never()).deleteTaskDocuments(anyLong(), anyLong());
        Mockito.verifyNoInteractions(taskDao);
    }

    @Test
    void testBeforeWriting_waitingPurgeIsDoneAndRecorded() {
        final IndexShardPurge waiting = purge(OWN_TASK, null, 1);
        Mockito.when(purgeDao.fetch(SHARD, OWN_TASK)).thenReturn(Optional.of(waiting));

        purger.purgeBeforeWriting(SHARD, OWN_TASK, writer);

        final InOrder inOrder = Mockito.inOrder(writer, purgeDao);
        inOrder.verify(writer).deleteTaskDocuments(STREAM, OWN_TASK);
        inOrder.verify(purgeDao).markDeleted(waiting, WRITER);
    }

    @Test
    void testBeforeWriting_commitHoldsTheWriter_answersBusyWithoutWaitingForIt() throws Exception {
        final IndexShardPurge waiting = purge(OWN_TASK, null, 1);
        Mockito.when(purgeDao.fetch(SHARD, OWN_TASK)).thenReturn(Optional.of(waiting));
        // The slot says a commit holds the writer.
        Mockito.doThrow(new ShardBusyException("committing"))
                .when(writerCache).runPurge(Mockito.eq(SHARD), any());
        final CountDownLatch holding = new CountDownLatch(1);
        final CountDownLatch endCommit = new CountDownLatch(1);
        // A commit holds the writer's lock for as long as it syncs.
        final Thread commit = new Thread(() -> {
            synchronized (writer) {
                holding.countDown();
                try {
                    endCommit.await();
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        commit.start();
        try {
            assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

            final CompletableFuture<Void> purge = CompletableFuture.runAsync(() ->
                    purger.purgeBeforeWriting(SHARD, OWN_TASK, writer));

            assertThat(purge).failsWithin(Duration.ofSeconds(5))
                    .withThrowableOfType(ExecutionException.class)
                    .withCauseInstanceOf(ShardBusyException.class);
        } finally {
            endCommit.countDown();
            commit.join();
        }
        Mockito.verify(writer, Mockito.never()).deleteTaskDocuments(anyLong(), anyLong());
        Mockito.verify(purgeDao, Mockito.never()).markDeleted(any(), any());
    }

    @Test
    void testBeforeWriting_purgeNotRecorded_nothingMayBeAdded() {
        Mockito.when(purgeDao.fetch(SHARD, OWN_TASK)).thenReturn(Optional.of(purge(OWN_TASK, null, 1)));
        Mockito.doReturn(Optional.empty()).when(purgeDao).markDeleted(any(), any());

        assertThatThrownBy(() -> purger.purgeBeforeWriting(SHARD, OWN_TASK, writer))
                .isInstanceOf(IndexRunTrackingException.class);
    }

    @Test
    void testBeforeWriting_alreadyDoneByThisWriter_isNotDoneAgain() {
        Mockito.when(purgeDao.fetch(SHARD, OWN_TASK)).thenReturn(Optional.of(purge(OWN_TASK, WRITER, 2)));

        purger.purgeBeforeWriting(SHARD, OWN_TASK, writer);

        Mockito.verify(writer, Mockito.never()).deleteTaskDocuments(anyLong(), anyLong());
    }

    @Test
    void testBeforeWriting_doneByAWriterThatHasGone_isDoneAgain() {
        final IndexShardPurge waitingAgain = purge(OWN_TASK, null, 3);
        Mockito.when(purgeDao.fetch(SHARD, OWN_TASK))
                .thenReturn(Optional.of(purge(OWN_TASK, "goneWriter", 2)))
                .thenReturn(Optional.of(purge(OWN_TASK, "goneWriter", 2)))
                .thenReturn(Optional.of(waitingAgain));

        purger.purgeBeforeWriting(SHARD, OWN_TASK, writer);

        Mockito.verify(purgeDao).request(SHARD, OWN_TASK, STREAM);
        Mockito.verify(writer).deleteTaskDocuments(STREAM, OWN_TASK);
        Mockito.verify(purgeDao).markDeleted(waitingAgain, WRITER);
    }

    @Test
    void testPurgeWaiting_onlyWaitingPurges_andOneFailureStopsNoOther() {
        final IndexShardPurge first = purge(101, null, 1);
        final IndexShardPurge done = purge(102, WRITER, 2);
        final IndexShardPurge third = purge(103, null, 1);
        Mockito.when(purgeDao.findByShard(SHARD)).thenReturn(List.of(first, done, third));
        Mockito.when(purgeDao.fetch(SHARD, 101)).thenReturn(Optional.of(first));
        Mockito.when(purgeDao.fetch(SHARD, 103)).thenReturn(Optional.of(third));
        Mockito.doThrow(new RuntimeException("closing")).when(writer).deleteTaskDocuments(STREAM, 101);

        purger.purgeWaiting(SHARD, writer);

        Mockito.verify(writer).deleteTaskDocuments(STREAM, 103);
        Mockito.verify(writer, Mockito.never()).deleteTaskDocuments(STREAM, 102);
        Mockito.verify(purgeDao).markDeleted(third, WRITER);
    }

    @Test
    void testPurgeWaitingInUse_eachThroughTheSlot() {
        final IndexShardPurge first = purge(101, null, 1);
        final IndexShardPurge done = purge(102, WRITER, 2);
        Mockito.when(purgeDao.findByShard(SHARD)).thenReturn(List.of(first, done));
        Mockito.when(purgeDao.fetch(SHARD, 101)).thenReturn(Optional.of(first));

        purger.purgeWaitingInUse(SHARD, writer);

        // So that a commit waits for it.
        Mockito.verify(writerCache).runPurge(Mockito.eq(SHARD), any());
        Mockito.verify(writer).deleteTaskDocuments(STREAM, 101);
        Mockito.verify(writer, Mockito.never()).deleteTaskDocuments(STREAM, 102);
    }

    @Test
    void testPurgeWaitingInUse_commitHoldsTheWriter_busySoTheSweepTriesAgain() {
        final IndexShardPurge first = purge(101, null, 1);
        Mockito.when(purgeDao.findByShard(SHARD)).thenReturn(List.of(first));
        Mockito.doThrow(new ShardBusyException("committing"))
                .when(writerCache).runPurge(Mockito.eq(SHARD), any());

        assertThatThrownBy(() -> purger.purgeWaitingInUse(SHARD, writer)).isInstanceOf(ShardBusyException.class);
        Mockito.verify(writer, Mockito.never()).deleteTaskDocuments(anyLong(), anyLong());
    }

    @Test
    void testPurge_replacedRunOfTheTaskOnThisNodeIsStoppedFirst() {
        final TaskIndexRunTracker replacedRun = run(OWN_TASK, 1, true);
        final TaskIndexRunTracker liveRun = run(OWN_TASK, 2, true);
        final TaskIndexRunTracker otherTasksRun = run(31, 1, true);
        Mockito.when(heldProcessorTaskService.getStates(any())).thenReturn(Map.of(
                OWN_TASK, state(OWN_TASK, TaskStatus.PROCESSING, 2)));
        Mockito.when(taskDao.fetch(OWN_TASK, SHARD)).thenReturn(Optional.empty());
        final IndexShardPurge waiting = purge(OWN_TASK, null, 1);
        Mockito.when(purgeDao.findByShard(SHARD)).thenReturn(List.of(waiting));
        Mockito.when(purgeDao.fetch(SHARD, OWN_TASK)).thenReturn(Optional.of(waiting));

        purger.purgeWaiting(SHARD, writer);

        final InOrder inOrder = Mockito.inOrder(replacedRun, writer);
        inOrder.verify(replacedRun).stop();
        inOrder.verify(writer).deleteTaskDocuments(STREAM, OWN_TASK);
        // Its task is still on that run, so it is not stopped.
        Mockito.verify(liveRun, Mockito.never()).stop();
        // Another task's documents are not deleted, so its run is left alone.
        Mockito.verify(otherTasksRun, Mockito.never()).stop();
    }

    @Test
    void testPurge_replacedRunNotStoppedInTime_purgeIsLeftWaiting() {
        final TaskIndexRunTracker replacedRun = run(OWN_TASK, 1, false);
        Mockito.when(heldProcessorTaskService.getStates(any())).thenReturn(Map.of(
                OWN_TASK, state(OWN_TASK, TaskStatus.PROCESSING, 2)));
        Mockito.when(taskDao.fetch(OWN_TASK, SHARD)).thenReturn(Optional.empty());
        final IndexShardPurge waiting = purge(OWN_TASK, null, 1);
        Mockito.when(purgeDao.findByShard(SHARD)).thenReturn(List.of(waiting));
        Mockito.when(purgeDao.fetch(SHARD, OWN_TASK)).thenReturn(Optional.of(waiting));

        purger.purgeWaiting(SHARD, writer);

        // A document it is still adding would survive the delete, so nothing is deleted or recorded yet.
        Mockito.verify(replacedRun).stop();
        Mockito.verify(writer, Mockito.never()).deleteTaskDocuments(anyLong(), anyLong());
        Mockito.verify(purgeDao, Mockito.never()).markDeleted(any(), any());
        // And a run about to write to the shard adds nothing to it.
        assertThatThrownBy(() -> purger.purgeBeforeWriting(SHARD, OWN_TASK, writer))
                .isInstanceOf(IndexRunTrackingException.class);
    }

    private TaskIndexRunTracker run(final long taskId, final int run, final boolean stops) {
        final TaskIndexRunTracker tracker = Mockito.mock(TaskIndexRunTracker.class);
        Mockito.when(tracker.getTaskId()).thenReturn(taskId);
        Mockito.when(tracker.getRun()).thenReturn(run);
        Mockito.when(tracker.hasWrittenTo(SHARD)).thenReturn(true);
        Mockito.when(tracker.stop()).thenReturn(stops);
        runRegistry.addIfAbsent(tracker);
        return tracker;
    }

    private static IndexShardPurge purge(final long taskId, final String writerId, final int version) {
        return new IndexShardPurge(SHARD, taskId, STREAM, writerId, version, 0);
    }

    private static ProcessorTaskState state(final long taskId, final TaskStatus status, final int runCount) {
        return new ProcessorTaskState(taskId, status, runCount);
    }
}
