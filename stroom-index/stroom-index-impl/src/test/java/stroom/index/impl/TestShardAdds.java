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

import stroom.index.shared.IndexException;
import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
class TestShardAdds {

    private static final long SHARD = 7L;
    private static final String WRITER_ID = "writer-1";

    @Mock
    IndexShardWriterCache cache;
    @Mock
    IndexShardWriter writer;
    @Mock
    IndexRunTracker tracker;

    private final IndexDocument document = new IndexDocument();

    @BeforeEach
    void setup() {
        Mockito.lenient().when(cache.withWriter(anyLong(), any())).thenAnswer(invocation ->
                invocation.<Function<IndexShardWriter, Object>>getArgument(1).apply(writer));
        Mockito.lenient().when(writer.getWriterId()).thenReturn(WRITER_ID);
    }

    @AfterEach
    void clearInterrupt() {
        // A test of a stopped task leaves the flag set, which must not reach the next test.
        Thread.interrupted();
    }

    @Test
    void testAdded() {
        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.ADDED);
        assertThat(result.failure()).isNull();
        Mockito.verify(tracker).beforeAdd(SHARD, writer);
        Mockito.verify(tracker).added(SHARD, WRITER_ID);
        Mockito.verify(cache, never()).closeIfCurrent(any());
    }

    @Test
    void testShardBusy_busy() {
        openFails(new ShardBusyException("closing"));

        assertThat(add().outcome()).isEqualTo(AddOutcome.BUSY);
        assertThat(add().awaitingPermit()).isFalse();
    }

    @Test
    void testShardBusyAwaitingAPermit_busyAndSaysSo() {
        openFails(new ShardBusyException("its open is waiting for a writer permit", true));

        final ShardAddResult result = add();

        // So that the document waits up to flushTimeout for it.
        assertThat(result.outcome()).isEqualTo(AddOutcome.BUSY);
        assertThat(result.awaitingPermit()).isTrue();
    }

    @Test
    void testLuceneLockHeld_busy() {
        openFails(new UncheckedLockObtainException(new IOException("lock held")));

        assertThat(add().outcome()).isEqualTo(AddOutcome.BUSY);
    }

    @Test
    void testShardFullAtOpen_leavesWithNoFault() {
        openFails(new ShardFullException("full"));

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.LEAVES);
        assertThat(result.shardAtFault()).isFalse();
    }

    @Test
    void testShardDeleted_leavesWithNoFault() {
        openFails(new ShardDeletedException("deleted"));

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.LEAVES);
        assertThat(result.shardAtFault()).isFalse();
    }

    @Test
    void testShardBroken_leavesAtFault() {
        openFails(new ShardBrokenException("unreadable"));

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.LEAVES);
        assertThat(result.shardAtFault()).isTrue();
        assertThat(result.failure()).hasMessageContaining("unreadable");
    }

    @Test
    void testShardOfAnotherNode_leavesWithNoFault() {
        openFails(new ShardOfAnotherNodeException("on a local volume of node B"));

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.LEAVES);
        assertThat(result.shardAtFault()).isFalse();
    }

    @Test
    void testOpenFailsForThisNode_nodeError() {
        final IllegalStateException failure = new IllegalStateException("database down");
        openFails(failure);

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.NODE_ERROR);
        assertThat(result.failure()).isSameAs(failure);
    }

    @Test
    void testFullOnAdd_leavesWithNoFaultAndWriterClosed() {
        Mockito.doThrow(new ShardFullException("full")).when(writer).addDocument(document);

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.LEAVES);
        assertThat(result.shardAtFault()).isFalse();
        Mockito.verify(tracker).addFailed(SHARD, WRITER_ID);
        Mockito.verify(cache).closeIfCurrent(writer);
    }

    @Test
    void testCorruptOnAdd_busyAndWriterClosedForTheSecondLook() {
        Mockito.doThrow(new IllegalStateException("bad checksum")).when(writer).addDocument(document);
        Mockito.when(writer.isUnusable()).thenReturn(true);
        Mockito.when(writer.getCorruptReason()).thenReturn("bad checksum");

        final ShardAddResult result = add();

        // The close takes a second look, which alone marks the shard corrupt (D3).
        assertThat(result.outcome()).isEqualTo(AddOutcome.BUSY);
        assertThat(result.failure()).isInstanceOf(ShardCorruptException.class)
                .hasMessageContaining("bad checksum");
        Mockito.verify(cache).closeIfCurrent(writer);
    }

    @Test
    void testFieldTypeClash() {
        final IllegalArgumentException clash = new IllegalArgumentException("cannot change field type");
        Mockito.doThrow(clash).when(writer).addDocument(document);
        Mockito.when(writer.isFieldTypeClash(clash)).thenReturn(true);

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.FIELD_TYPE_CLASH);
        assertThat(result.failure()).isSameAs(clash);
        Mockito.verify(cache, never()).closeIfCurrent(any());
    }

    @Test
    void testBadValue_refused() {
        Mockito.doThrow(new IllegalArgumentException("term too long")).when(writer).addDocument(document);

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.REFUSED);
        assertThat(result.failure()).isInstanceOf(DocumentRefusedException.class)
                .hasMessageContaining("term too long");
        Mockito.verify(cache, never()).closeIfCurrent(any());
    }

    @Test
    void testDocumentBrokeWriter() {
        final IllegalStateException tragedy = new IllegalStateException("tragic");
        Mockito.doThrow(tragedy).when(writer).addDocument(document);
        Mockito.when(writer.isUnusable()).thenReturn(true);
        Mockito.when(writer.isBrokenBy(tragedy)).thenReturn(true);

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.BROKE_WRITER);
        assertThat(result.failure()).isInstanceOf(DocumentBrokeWriterException.class);
        Mockito.verify(cache).closeIfCurrent(writer);
    }

    @Test
    void testWriterUnusableForAnotherReason_busyAndWriterClosed() {
        Mockito.doThrow(new IllegalStateException("closed")).when(writer).addDocument(document);
        Mockito.when(writer.isUnusable()).thenReturn(true);

        assertThat(add().outcome()).isEqualTo(AddOutcome.BUSY);
        Mockito.verify(cache).closeIfCurrent(writer);
    }

    @Test
    void testLeaseLostOnAdd_busyAndWriterClosed() {
        Mockito.doThrow(new IllegalStateException("file refused")).when(writer).addDocument(document);
        Mockito.when(writer.isLeaseLost()).thenReturn(true);

        assertThat(add().outcome()).isEqualTo(AddOutcome.BUSY);
        Mockito.verify(cache).closeIfCurrent(writer);
    }

    @Test
    void testIoFailureOnAdd_nodeError() {
        Mockito.doThrow(new UncheckedIOException(new IOException("no space left")))
                .when(writer).addDocument(document);

        assertThat(add().outcome()).isEqualTo(AddOutcome.NODE_ERROR);
    }

    @Test
    void testLeaseLostInPurgeBeforeWriting_busyAndWriterClosed() {
        Mockito.doThrow(new IndexException("lease lost")).when(tracker).beforeAdd(SHARD, writer);
        Mockito.when(writer.isLeaseLost()).thenReturn(true);

        assertThat(add().outcome()).isEqualTo(AddOutcome.BUSY);
        Mockito.verify(writer, never()).addDocument(any());
        Mockito.verify(cache).closeIfCurrent(writer);
    }

    @Test
    void testPurgeBeforeWritingFails_nodeError() {
        final IndexException failure = new IndexException("disk failing");
        Mockito.doThrow(failure).when(tracker).beforeAdd(SHARD, writer);

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.NODE_ERROR);
        assertThat(result.failure()).isSameAs(failure);
        Mockito.verify(writer, never()).addDocument(any());
    }

    @Test
    void testRunTrackingFails_thrown() {
        Mockito.doThrow(new IllegalStateException("lock wait timeout")).when(tracker).beforeAdd(SHARD, writer);

        assertThatThrownBy(this::add).isInstanceOf(IndexRunTrackingException.class);
        Mockito.verify(writer, never()).addDocument(any());
    }

    @Test
    void testRunStopped_thrown() {
        Mockito.doThrow(new RunStoppedException("replaced")).when(tracker).beforeAdd(SHARD, writer);

        assertThatThrownBy(this::add).isInstanceOf(RunStoppedException.class);
    }

    @Test
    void testNodeStopping_thrown() {
        openFails(new NodeStoppingException("stopping"));

        assertThatThrownBy(this::add).isInstanceOf(NodeStoppingException.class);
    }

    @Test
    void testInterruptedInLucene_taskTerminated() {
        Mockito.doThrow(new IllegalStateException(new InterruptedException()))
                .when(writer).addDocument(document);

        assertThatThrownBy(this::add).isInstanceOf(TaskTerminatedException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    @Test
    void testCorruptAtOpen_leavesAtFault() {
        openFails(new ShardCorruptException("bad checksum"));

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.LEAVES);
        assertThat(result.shardAtFault()).isTrue();
    }

    @Test
    void testTaskStoppedWhileOpening_thrown() {
        openFails(new TaskTerminatedException());

        assertThatThrownBy(this::add).isInstanceOf(TaskTerminatedException.class);
    }

    @Test
    void testRefusedInPurgeBeforeWriting_refusedWithSameFailure() {
        final DocumentRefusedException refusal = new DocumentRefusedException("refused", null);
        Mockito.doThrow(refusal).when(tracker).beforeAdd(SHARD, writer);

        final ShardAddResult result = add();

        assertThat(result.outcome()).isEqualTo(AddOutcome.REFUSED);
        assertThat(result.failure()).isSameAs(refusal);
        Mockito.verify(writer, never()).addDocument(any());
    }

    @Test
    void testPurgeBeforeWritingFails_unusableWriterClosed() {
        Mockito.doThrow(new IndexException("disk failing")).when(tracker).beforeAdd(SHARD, writer);
        Mockito.when(writer.isUnusable()).thenReturn(true);

        assertThat(add().outcome()).isEqualTo(AddOutcome.NODE_ERROR);
        Mockito.verify(cache).closeIfCurrent(writer);
    }

    @Test
    void testPurgeBeforeWritingFails_usableWriterKept() {
        Mockito.doThrow(new IndexException("disk failing")).when(tracker).beforeAdd(SHARD, writer);

        assertThat(add().outcome()).isEqualTo(AddOutcome.NODE_ERROR);
        Mockito.verify(cache, never()).closeIfCurrent(any());
    }

    @Test
    void testIndexExceptionOnAdd_busyAndFailureRecorded() {
        Mockito.doThrow(new IndexException("lease gone")).when(writer).addDocument(document);

        assertThat(add().outcome()).isEqualTo(AddOutcome.BUSY);
        Mockito.verify(tracker).addFailed(SHARD, WRITER_ID);
        Mockito.verify(tracker, never()).added(anyLong(), any());
        Mockito.verify(cache).closeIfCurrent(writer);
    }

    @Test
    void testFailedAdd_failureRecordedAndNotAdded() {
        Mockito.doThrow(new IllegalArgumentException("term too long")).when(writer).addDocument(document);

        add();

        Mockito.verify(tracker).addFailed(SHARD, WRITER_ID);
        Mockito.verify(tracker, never()).added(anyLong(), any());
    }

    @Test
    void testInterruptedWithUnusableWriter_writerClosed() {
        Mockito.doThrow(new IllegalStateException(new InterruptedException()))
                .when(writer).addDocument(document);
        Mockito.when(writer.isUnusable()).thenReturn(true);

        assertThatThrownBy(this::add).isInstanceOf(TaskTerminatedException.class);
        Mockito.verify(cache).closeIfCurrent(writer);
    }

    @Test
    void testCorruptAndLeaseLost_corruptComesFirst() {
        Mockito.doThrow(new IllegalStateException("bad checksum")).when(writer).addDocument(document);
        Mockito.when(writer.isUnusable()).thenReturn(true);
        Mockito.when(writer.getCorruptReason()).thenReturn("bad checksum");
        Mockito.lenient().when(writer.isLeaseLost()).thenReturn(true);

        assertThat(add().failure()).isInstanceOf(ShardCorruptException.class);
    }

    @Test
    void testLeaseLostAndIoFailure_leaseLostComesFirst() {
        Mockito.doThrow(new UncheckedIOException(new IOException("refused")))
                .when(writer).addDocument(document);
        Mockito.when(writer.isLeaseLost()).thenReturn(true);

        assertThat(add().outcome()).isEqualTo(AddOutcome.BUSY);
    }

    @Test
    void testIoFailureThatBrokeWriter_nodeErrorNotBrokeWriter() {
        final UncheckedIOException failure = new UncheckedIOException(new IOException("disk failing"));
        Mockito.doThrow(failure).when(writer).addDocument(document);
        Mockito.when(writer.isUnusable()).thenReturn(true);
        Mockito.lenient().when(writer.isBrokenBy(failure)).thenReturn(true);

        assertThat(add().outcome()).isEqualTo(AddOutcome.NODE_ERROR);
    }

    @Test
    void testClashWithUnusableWriter_notAClash() {
        final IllegalStateException failure = new IllegalStateException("cannot change field type");
        Mockito.doThrow(failure).when(writer).addDocument(document);
        Mockito.when(writer.isUnusable()).thenReturn(true);
        Mockito.lenient().when(writer.isFieldTypeClash(failure)).thenReturn(true);

        assertThat(add().outcome()).isNotEqualTo(AddOutcome.FIELD_TYPE_CLASH);
    }

    @Test
    void testCloseFails_failureDecidedAsAnyOther() {
        Mockito.doThrow(new ShardFullException("full")).when(writer).addDocument(document);
        Mockito.doThrow(new IllegalStateException("database down")).when(cache).closeIfCurrent(writer);

        assertThat(add().outcome()).isEqualTo(AddOutcome.NODE_ERROR);
    }

    @Test
    void testResult_ofRejectsAddedAndLeaves() {
        assertThatThrownBy(() -> ShardAddResult.of(AddOutcome.LEAVES, new IllegalStateException()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ShardAddResult.of(AddOutcome.ADDED, new IllegalStateException()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testResult_addedHasNoFailure() {
        assertThatThrownBy(() -> new ShardAddResult(AddOutcome.ADDED, new IllegalStateException(), false, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testResult_onlyLeavesCanBeAtFault() {
        assertThatThrownBy(() -> new ShardAddResult(AddOutcome.BUSY, new IllegalStateException(), true, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testResult_onlyBusyCanAwaitAPermit() {
        assertThatThrownBy(() -> new ShardAddResult(AddOutcome.NODE_ERROR, new IllegalStateException(), false,
                true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testResult_notAddedHasFailure() {
        assertThatThrownBy(() -> ShardAddResult.of(AddOutcome.NODE_ERROR, null))
                .isInstanceOf(NullPointerException.class);
    }

    private ShardAddResult add() {
        return ShardAdds.add(cache, SHARD, document, tracker);
    }

    private void openFails(final RuntimeException e) {
        Mockito.doThrow(e).when(cache).withWriter(anyLong(), any());
    }
}
