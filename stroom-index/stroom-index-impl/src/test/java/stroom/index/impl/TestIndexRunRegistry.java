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
import stroom.processor.api.RunIndexing;
import stroom.processor.shared.ProcessorTask;
import stroom.security.mock.MockSecurityContext;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;

class TestIndexRunRegistry {

    private static final long SHARD = 1;

    private final IndexRunRegistry registry = new IndexRunRegistry();

    @Test
    void testAddIfAbsent_sameRunOfATaskTwice_sharesTheFirst() {
        final TaskIndexRunTracker first = run(10, 1);

        assertThat(registry.addIfAbsent(first)).isSameAs(first);
        // As when a pipeline has two indexing filters, which share the run's rows.
        assertThat(registry.addIfAbsent(run(10, 1))).isSameAs(first);
        // Another run of the task, or a run of another task, is a run of its own.
        final TaskIndexRunTracker nextRun = run(10, 2);
        assertThat(registry.addIfAbsent(nextRun)).isSameAs(nextRun);
        final TaskIndexRunTracker otherTask = run(11, 1);
        assertThat(registry.addIfAbsent(otherTask)).isSameAs(otherTask);
    }

    @Test
    void testAddIfAbsent_afterTheRunIsTakenOut_addsTheNewOne() {
        registry.addIfAbsent(run(10, 1));

        registry.remove(10, 1);

        final TaskIndexRunTracker again = run(10, 1);
        assertThat(registry.addIfAbsent(again)).isSameAs(again);
    }

    @Test
    void testFindWriting_onlyRunsOfTheTaskThatWroteToTheShard() {
        final TaskIndexRunTracker wrote = run(10, 1);
        Mockito.when(wrote.hasWrittenTo(SHARD)).thenReturn(true);
        final TaskIndexRunTracker didNotWrite = run(10, 2);
        final TaskIndexRunTracker otherTask = run(11, 1);
        Mockito.when(otherTask.hasWrittenTo(SHARD)).thenReturn(true);
        registry.addIfAbsent(wrote);
        registry.addIfAbsent(didNotWrite);
        registry.addIfAbsent(otherTask);

        assertThat(registry.findWriting(SHARD, 10)).containsExactly(wrote);
    }

    @Test
    void testFactory_secondIndexingFilterOfARun_sharesTheTracker() {
        final IndexRunTrackerFactoryImpl factory = new IndexRunTrackerFactoryImpl(
                Mockito.mock(IndexShardTaskDao.class),
                Mockito.mock(HeldProcessorTaskService.class),
                new MockSecurityContext(),
                Mockito.mock(IndexShardPurger.class),
                registry,
                Mockito.mock(IndexShardWriterCache.class));
        final ProcessorTask task = ProcessorTask.builder().id(10).metaId(100L).runCount(1).build();

        final RunIndexing runIndexing = new RunIndexing();

        // E.g. a pipeline that indexes the same events into two indexes.
        final IndexRunTracker first = factory.create(task, runIndexing);
        final IndexRunTracker second = factory.create(task, runIndexing);

        assertThat(second).isSameAs(first);
    }

    private static TaskIndexRunTracker run(final long taskId, final int run) {
        final TaskIndexRunTracker tracker = Mockito.mock(TaskIndexRunTracker.class);
        Mockito.when(tracker.getTaskId()).thenReturn(taskId);
        Mockito.when(tracker.getRun()).thenReturn(run);
        return tracker;
    }
}
