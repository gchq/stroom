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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestIndexRunRegistry {

    private static final long SHARD = 1;

    private final IndexRunRegistry registry = new IndexRunRegistry();

    @Test
    void testAdd_sameRunOfATaskTwice_isRefused() {
        final TaskIndexRunTracker first = run(10, 1);

        assertThat(registry.add(first)).isTrue();
        // As when a pipeline has two indexing filters, which would share the run's rows.
        assertThat(registry.add(run(10, 1))).isFalse();
        // Another run of the task, or a run of another task, is fine.
        assertThat(registry.add(run(10, 2))).isTrue();
        assertThat(registry.add(run(11, 1))).isTrue();
    }

    @Test
    void testAdd_afterTheRunIsTakenOut_isAllowed() {
        assertThat(registry.add(run(10, 1))).isTrue();

        registry.remove(10, 1);

        assertThat(registry.add(run(10, 1))).isTrue();
    }

    @Test
    void testFindWriting_onlyRunsOfTheTaskThatWroteToTheShard() {
        final TaskIndexRunTracker wrote = run(10, 1);
        Mockito.when(wrote.hasWrittenTo(SHARD)).thenReturn(true);
        final TaskIndexRunTracker didNotWrite = run(10, 2);
        final TaskIndexRunTracker otherTask = run(11, 1);
        Mockito.when(otherTask.hasWrittenTo(SHARD)).thenReturn(true);
        registry.add(wrote);
        registry.add(didNotWrite);
        registry.add(otherTask);

        assertThat(registry.findWriting(SHARD, 10)).containsExactly(wrote);
    }

    @Test
    void testFactory_secondIndexingFilterOfARun_isAnIllegalState() {
        final IndexRunTrackerFactoryImpl factory = new IndexRunTrackerFactoryImpl(
                Mockito.mock(IndexShardTaskDao.class),
                Mockito.mock(HeldProcessorTaskService.class),
                new MockSecurityContext(),
                Mockito.mock(IndexShardPurger.class),
                registry);
        final ProcessorTask task = ProcessorTask.builder().id(10).metaId(100L).runCount(1).build();

        factory.create(task, new RunIndexing());

        assertThatThrownBy(() -> factory.create(task, new RunIndexing()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("more than one indexing filter");
    }

    private static TaskIndexRunTracker run(final long taskId, final int run) {
        final TaskIndexRunTracker tracker = Mockito.mock(TaskIndexRunTracker.class);
        Mockito.when(tracker.getTaskId()).thenReturn(taskId);
        Mockito.when(tracker.getRun()).thenReturn(run);
        return tracker;
    }
}
