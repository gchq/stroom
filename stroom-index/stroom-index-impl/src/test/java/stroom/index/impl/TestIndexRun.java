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

import stroom.index.shared.AllPartition;
import stroom.index.shared.IndexShardKey;
import stroom.pipeline.state.StreamProcessorHolder;
import stroom.processor.api.RunIndexing;
import stroom.processor.shared.ProcessorTask;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;

class TestIndexRun {

    private static final IndexShardKey KEY = new IndexShardKey("index", AllPartition.INSTANCE);

    private final IndexDocument document = new IndexDocument();
    private Indexer indexer;
    private IndexRunTracker tracker;
    private IndexRunTracker untrackedTracker;
    private IndexRunTrackerFactory factory;
    private RunIndexing runIndexing;
    private StreamProcessorHolder holder;

    @BeforeEach
    void setUp() {
        indexer = Mockito.mock(Indexer.class);
        tracker = Mockito.mock(IndexRunTracker.class);
        factory = Mockito.mock(IndexRunTrackerFactory.class);
        Mockito.when(factory.create(any(), any())).thenReturn(tracker);
        untrackedTracker = Mockito.mock(IndexRunTracker.class);
        Mockito.when(factory.createUntracked()).thenReturn(untrackedTracker);
        runIndexing = new RunIndexing();
        holder = new StreamProcessorHolder();
        holder.setStreamProcessor(
                null,
                ProcessorTask.builder().id(10).metaId(100L).runCount(1).build(),
                null,
                runIndexing);
    }

    @Test
    void testNotARunOfATask_usesUntrackedRecordKeeping() {
        final IndexRun indexRun = IndexRun.start(new StreamProcessorHolder(), factory);

        indexRun.addDocument(indexer, KEY, document);

        Mockito.verify(indexer).addDocument(KEY, document, untrackedTracker);
        Mockito.verify(factory, Mockito.never()).create(any(), any());
        // No task, so nothing could ever purge it.
        assertThat(document.getStreamId()).isNull();
        assertThat(document.getTaskId()).isNull();
    }

    @Test
    void testNotARunOfATask_endCommitsWhatWasWritten() {
        final IndexRun indexRun = IndexRun.start(new StreamProcessorHolder(), factory);
        indexRun.addDocument(indexer, KEY, document);

        indexRun.end();

        // No task waits for the commit, so the run must make it.
        Mockito.verify(untrackedTracker).end();
    }

    @Test
    void testRunOfATask_endLeavesTheCommitToTheTask() {
        final IndexRun indexRun = IndexRun.start(holder, factory);
        indexRun.addDocument(indexer, KEY, document);

        indexRun.end();

        Mockito.verify(tracker).end();
        Mockito.verify(factory, Mockito.never()).createUntracked();
    }

    @Test
    void testRunOfATask_documentCarriesItsStreamAndTask() {
        final IndexRun indexRun = IndexRun.start(holder, factory);

        indexRun.addDocument(indexer, KEY, document);

        // So that a purge can delete only what this task indexed.
        assertThat(document.getStreamId()).isEqualTo(100L);
        assertThat(document.getTaskId()).isEqualTo(10L);
    }

    @Test
    void testFirstDocumentWritten_runIsHeld() {
        final IndexRun indexRun = IndexRun.start(holder, factory);
        Mockito.when(tracker.hasWritten()).thenReturn(false).thenReturn(true);

        indexRun.addDocument(indexer, KEY, document);
        assertThat(runIndexing.isHeld()).isFalse();
        indexRun.addDocument(indexer, KEY, document);

        assertThat(runIndexing.isHeld()).isTrue();
        Mockito.verify(indexer, Mockito.times(2)).addDocument(KEY, document, tracker);
    }

    @Test
    void testDocumentRefused_skippedWithoutAFault() {
        final IndexRun indexRun = IndexRun.start(holder, factory);
        Mockito.doThrow(new DocumentRefusedException("immense term", null))
                .doNothing()
                .when(indexer).addDocument(any(), any(), any());

        // The filter reports it and goes on to the next document.
        assertThatThrownBy(() -> indexRun.addDocument(indexer, KEY, document))
                .isInstanceOf(DocumentRefusedException.class);
        indexRun.addDocument(indexer, KEY, document);

        // Charging the task a fault would in the end abort it, and purge everything else it indexed.
        assertThat(runIndexing.getCouldNotIndexReason()).isEmpty();
    }

    @Test
    void testDocumentBrokeTheWriter_countedFault() {
        final IndexRun indexRun = IndexRun.start(holder, factory);
        Mockito.doThrow(new DocumentBrokeWriterException(1, new IllegalStateException("tragic event")))
                .when(indexer).addDocument(any(), any(), any());

        assertThatThrownBy(() -> indexRun.addDocument(indexer, KEY, document))
                .isInstanceOf(DocumentBrokeWriterException.class);

        // Its writer lost what it had not committed, which would put the task back without a fault for ever.
        assertThat(runIndexing.getCouldNotIndexReason()).hasValueSatisfying(reason ->
                assertThat(reason).contains("tragic event"));
        assertThat(runIndexing.isCouldNotIndexCounted()).isTrue();
    }

    @Test
    void testIndexNotWritable_faultNotCounted() {
        final IndexRun indexRun = IndexRun.start(holder, factory);
        Mockito.doThrow(new RuntimeException("no volume")).when(indexer).addDocument(any(), any(), any());

        assertThatThrownBy(() -> indexRun.addDocument(indexer, KEY, document)).hasMessage("no volume");

        assertThat(runIndexing.getCouldNotIndexReason()).contains("no volume");
        assertThat(runIndexing.isCouldNotIndexCounted()).isFalse();
    }

    @Test
    void testRecordCouldNotBeKept_faultNotCounted() {
        final IndexRun indexRun = IndexRun.start(holder, factory);
        Mockito.doThrow(new IndexRunTrackingException("no database", null))
                .when(indexer).addDocument(any(), any(), any());

        assertThatThrownBy(() -> indexRun.addDocument(indexer, KEY, document))
                .isInstanceOf(IndexRunTrackingException.class);

        assertThat(runIndexing.getCouldNotIndexReason()).contains("no database");
        assertThat(runIndexing.isCouldNotIndexCounted()).isFalse();
    }

    @Test
    void testRunStopped_saysNothingMore() {
        final IndexRun indexRun = IndexRun.start(holder, factory);
        Mockito.doThrow(new RunStoppedException("replaced")).when(indexer).addDocument(any(), any(), any());

        assertThatThrownBy(() -> indexRun.addDocument(indexer, KEY, document))
                .isInstanceOf(RunStoppedException.class);

        assertThat(runIndexing.getCouldNotIndexReason()).isEmpty();
    }
}
