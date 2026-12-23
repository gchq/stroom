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
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.atomic.AtomicReference;

/// Adds a document to one shard through a use of its writer, and decides from the writer and the failure how
/// it went. Only here are writer flags and exceptions read; whoever chose the shard acts on the outcome alone.
final class ShardAdds {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ShardAdds.class);

    private ShardAdds() {
    }

    /// Adds a document to a shard, opening its writer first if need be.
    ///
    /// @param indexShardWriterCache The writers.
    /// @param indexShardId          The shard.
    /// @param document              The document.
    /// @param tracker               Told of the shard and writer the document goes to, before and after it is
    ///                              added.
    /// @return How it went.
    /// @throws RunStoppedException        If the run adding it must add nothing more.
    /// @throws IndexRunTrackingException  If the run could not record that it writes to the shard.
    /// @throws NodeStoppingException      If this node is stopping.
    /// @throws TaskTerminatedException    If the task was stopped.
    static ShardAddResult add(final IndexShardWriterCache indexShardWriterCache,
                              final long indexShardId,
                              final IndexDocument document,
                              final IndexRunTracker tracker) {
        try {
            final AtomicReference<IndexShardWriter> toClose = new AtomicReference<>();
            try {
                return indexShardWriterCache.withWriter(indexShardId, indexShardWriter ->
                        addToWriter(document, tracker, indexShardId, indexShardWriter, toClose));
            } finally {
                // Closed once the use has ended, as the close waits for the uses under way.
                final IndexShardWriter unusable = toClose.get();
                if (unusable != null) {
                    indexShardWriterCache.closeIfCurrent(unusable);
                }
            }
        } catch (final RunStoppedException
                       | IndexRunTrackingException
                       | NodeStoppingException
                       | TaskTerminatedException e) {
            // The run's own end, e.g. the task was stopped while waiting for another's open. Nothing is wrong
            // with the shard or the document.
            throw e;
        } catch (final DocumentRefusedException e) {
            return ShardAddResult.of(AddOutcome.REFUSED, e);
        } catch (final ShardBusyException e) {
            // Nothing is wrong with the shard, e.g. its writer is opening, so it is kept and waited for, for
            // longer while it waits for a permit.
            LOGGER.debug(e::getMessage, e);
            return ShardAddResult.busy(e, e.isAwaitingPermit());
        } catch (final UncheckedLockObtainException e) {
            LOGGER.debug(e::getMessage, e);
            return ShardAddResult.of(AddOutcome.BUSY, e);
        } catch (final ShardBrokenException | ShardFullException e) {
            // The shard can take nothing more, so another takes its place. A full or deleted shard is no fault.
            LOGGER.debug(e::getMessage, e);
            final boolean noFault = e instanceof ShardFullException || e instanceof ShardDeletedException;
            return ShardAddResult.leaves(e, !noFault);
        } catch (final ShardOfAnotherNodeException e) {
            // This node can't write to it, as it is on another node's local volume or another node holds
            // its lease. The shard itself is fine.
            LOGGER.debug(e::getMessage, e);
            return ShardAddResult.leaves(e, false);
        } catch (final RuntimeException e) {
            // A failure of this node, e.g. a volume that can't be read or a database that can't be reached,
            // which every shard would meet. The shard is kept.
            LOGGER.debug(e::getMessage, e);
            return ShardAddResult.of(AddOutcome.NODE_ERROR, e);
        }
    }

    // Adds the document within a use of the shard's writer. A writer found to be unusable is put in toClose, to
    // be closed once the use has ended. A failure thrown from here is decided on by the caller.
    private static ShardAddResult addToWriter(final IndexDocument document,
                                              final IndexRunTracker tracker,
                                              final long indexShardId,
                                              final IndexShardWriter indexShardWriter,
                                              final AtomicReference<IndexShardWriter> toClose) {
        // Recorded first, so that the shard never holds documents of the run that the record does not
        // know about. The tracker puts back what it saved if this fails.
        try {
            beforeAdd(tracker, indexShardId, indexShardWriter);
        } catch (final RunStoppedException | DocumentRefusedException | ShardBusyException e) {
            // A busy answer, e.g. the purge before writing met a commit holding the writer, is no failure.
            throw e;
        } catch (final IndexException e) {
            if (indexShardWriter.isLeaseLost()) {
                // The purge before writing found that the writer has lost its lease on the shard. The shard is
                // fine, and is opened again once the lease can be claimed.
                LOGGER.debug(e::getMessage, e);
                toClose.set(indexShardWriter);
                return ShardAddResult.of(AddOutcome.BUSY, e);
            }
            if (indexShardWriter.isUnusable()) {
                toClose.set(indexShardWriter);
            }
            // E.g. a disk that is failing, met by the purge, which is no fault of the shard's. The shard is kept
            // and the task fails, to be run again.
            LOGGER.error(e::getMessage, e);
            throw e;
        }
        try {
            indexShardWriter.addDocument(document);
            tracker.added(indexShardId, indexShardWriter.getWriterId());
            return ShardAddResult.added();

        } catch (final ShardFullException e) {
            tracker.addFailed(indexShardId, indexShardWriter.getWriterId());
            // Closed, as nothing more can be added to it. Full is no fault of the shard's.
            toClose.set(indexShardWriter);
            return ShardAddResult.leaves(e, false);

        } catch (final IndexException e) {
            // The writer has lost its lease on the shard, which is fine, and is opened again once the lease can
            // be claimed.
            LOGGER.debug(e::getMessage, e);
            tracker.addFailed(indexShardId, indexShardWriter.getWriterId());
            toClose.set(indexShardWriter);
            return ShardAddResult.of(AddOutcome.BUSY, e);

        } catch (final RuntimeException e) {
            tracker.addFailed(indexShardId, indexShardWriter.getWriterId());
            return decide(e, indexShardId, indexShardWriter, toClose);
        }
    }

    // Decides how an add that Lucene failed went, from the failure and what it left the writer as.
    private static ShardAddResult decide(final RuntimeException e,
                                         final long indexShardId,
                                         final IndexShardWriter indexShardWriter,
                                         final AtomicReference<IndexShardWriter> toClose) {
        final boolean unusable = indexShardWriter.isUnusable();
        if (isInterrupt(e)) {
            // The task was stopped while Lucene waited, e.g. for a flush to catch up. Nothing is wrong
            // with the document or the shard.
            if (unusable) {
                toClose.set(indexShardWriter);
            }
            Thread.currentThread().interrupt();
            throw new TaskTerminatedException();
        }
        if (unusable) {
            // Close it or it would be used again for every document.
            toClose.set(indexShardWriter);
            final String corruptReason = indexShardWriter.getCorruptReason();
            if (corruptReason != null) {
                // The slot is the judge (D3): its close takes a second look at the files, which marks the shard
                // corrupt only if it finds the corruption too. Until then the shard is busy, so no other is made
                // in its place unless the look hangs, which makes the slot replaceable.
                LOGGER.warn(() -> "Index shard " + indexShardId + " was found corrupt as it was written to, so "
                                  + "its files are read again: " + corruptReason);
                return ShardAddResult.of(AddOutcome.BUSY, new ShardCorruptException(
                        "Index shard " + indexShardId + " was found corrupt: " + corruptReason, e));
            }
        }
        if (indexShardWriter.isLeaseLost()) {
            // Lucene was refused a file as the lease had gone, which is no failure of the disk. The shard
            // is fine, and is opened again once the lease can be claimed.
            LOGGER.debug(e::getMessage, e);
            toClose.set(indexShardWriter);
            return ShardAddResult.of(AddOutcome.BUSY, e);
        }
        if (isIoFailure(e)) {
            // E.g. a disk that is failing or full, which is no fault of the shard's or the document's. The
            // shard is kept and the task fails, to be run again.
            LOGGER.error(e::getMessage, e);
            return ShardAddResult.of(AddOutcome.NODE_ERROR, e);
        }
        if (!unusable) {
            // Lucene refused the document and its writer is fine.
            LOGGER.debug(e::getMessage, e);
            if (indexShardWriter.isFieldTypeClash(e)) {
                // The type of a field has changed since the shard was made, which another shard may take.
                return ShardAddResult.of(AddOutcome.FIELD_TYPE_CLASH, e);
            }
            // The fault is in the document, so no other shard would take it either, and none is made for it.
            return ShardAddResult.of(AddOutcome.REFUSED,
                    new DocumentRefusedException("Unable to index a document: " + e.getMessage(), e));
        }
        if (!indexShardWriter.isBrokenBy(e)) {
            // Unusable for some other reason, e.g. it has lost its lease. The shard is fine, and is opened
            // again.
            LOGGER.debug(e::getMessage, e);
            return ShardAddResult.of(AddOutcome.BUSY, e);
        }
        // The document itself broke the writer. It would break every other writer it was tried in, so it
        // is not tried again. The shard itself may be fine, so it is kept and opened again.
        LOGGER.error(e::getMessage, e);
        return ShardAddResult.of(AddOutcome.BROKE_WRITER, new DocumentBrokeWriterException(indexShardId, e));
    }

    // Lucene's ThreadInterruptedException carries the InterruptedException, which also cleared the flag.
    private static boolean isInterrupt(final Throwable e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof InterruptedException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    // A failure to read or write a file, e.g. of a full or failing disk, which no document or shard is to
    // blame for.
    private static boolean isIoFailure(final Throwable e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof IOException || cause instanceof UncheckedIOException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    // Failing to record that the run is writing to the shard is no fault of the shard's, so it is not taken out
    // of use, and nothing is added to it.
    private static void beforeAdd(final IndexRunTracker tracker,
                                  final long indexShardId,
                                  final IndexShardWriter indexShardWriter) {
        try {
            tracker.beforeAdd(indexShardId, indexShardWriter);
        } catch (final IndexException e) {
            // Includes a stop of the run.
            throw e;
        } catch (final RuntimeException e) {
            throw new IndexRunTrackingException("Unable to record that index shard " + indexShardId
                                                + " is being written to: " + e.getMessage(), e);
        }
    }
}
