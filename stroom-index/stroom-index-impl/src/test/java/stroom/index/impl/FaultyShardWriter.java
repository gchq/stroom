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

import stroom.index.impl.WriterFaults.Op;
import stroom.index.shared.IndexException;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/// A writer that keeps its documents in memory and whose file work fails, hangs or is slow on demand, through
/// the faults of its volume and of its shard. It behaves as `stroom.index.lucene.LuceneIndexShardWriter` does
/// where the slot map can see it:
///
/// - It refuses to add or delete once the lease is not held.
/// - A flush or close never throws. A failed flush sets [#isLastFlushFailed()]; a failed close rolls back.
/// - A flush or close that finds the lease gone discards what was not committed, and the writer is then
///   unusable.
/// - Each flush and close records the shard's document count through the DAO, unless the lease is lost.
/// - A document with no fields is not added.
/// - A document can break the writer, as Lucene's tragic errors do, once [#breakOnAddFailure(boolean)] is set.
/// - The shard's lock is let go when the writer closes or is broken, as Lucene's write lock is.
/// - Its file work is timed as file calls, a flush or a close as a sync, from which its slot sees a hang.
///
/// - A writer that found its shard corrupt takes a second look as it closes, which finds the corruption again
///   unless [#secondLookClears()] was called.
/// - A rollback discards what was not committed.
///
/// What it does not do: tell a commit listener of its commits.
final class FaultyShardWriter implements IndexShardWriter {

    private final long indexShardId;
    private final boolean shared;
    private final List<WriterFaults> faults;
    private final IndexShardDao indexShardDao;
    // Lets go of the shard's lock held by this writer. May be told more than once.
    private final Consumer<FaultyShardWriter> unlock;
    // The shard's committed documents, which outlive this writer, as a shard's files do.
    private final AtomicInteger committed;
    private final AtomicInteger uncommitted = new AtomicInteger();
    private final long creationTime = System.currentTimeMillis();
    private volatile int maxDocumentCount;
    private volatile String writerId;
    private volatile String leaseInstanceId;
    private volatile BooleanSupplier leaseHeld = () -> true;
    private volatile boolean leaseLost;
    private volatile boolean open = true;
    private volatile boolean closedCleanly;
    private volatile boolean lastFlushFailed;
    private volatile boolean replacedCommits;
    // Set to make a failed add break the writer, true if that is as corruption of the shard.
    private volatile Boolean breakOnAddFailure;
    // The exception that broke the writer, as Lucene's tragic exception, or null.
    private volatile Throwable tragic;
    private volatile String corruptReason;
    // Set to make the second look as the writer closes find nothing wrong, as when a read failed for a moment.
    private volatile boolean secondLookClears;
    // The corruption the second look did not find, or null.
    private volatile String clearedCorruption;
    private volatile boolean rolledBack;
    // The file calls under way, each with when it was made.
    private final Map<Object, FileCall> fileCalls = new ConcurrentHashMap<>();

    /// @param indexShardId     The shard.
    /// @param shared           Whether the shard is on a shared volume, where replaced commits are kept.
    /// @param maxDocumentCount How many documents the shard can hold.
    /// @param faults           The faults to apply to each piece of work, those of the volume first.
    /// @param indexShardDao    Records the shard's document count as the writer commits.
    /// @param committed        The shard's committed documents.
    /// @param unlock           Lets go of the shard's lock held by the writer. May be told more than once.
    FaultyShardWriter(final long indexShardId,
                      final boolean shared,
                      final int maxDocumentCount,
                      final List<WriterFaults> faults,
                      final IndexShardDao indexShardDao,
                      final AtomicInteger committed,
                      final Consumer<FaultyShardWriter> unlock) {
        this.indexShardId = indexShardId;
        this.shared = shared;
        this.maxDocumentCount = maxDocumentCount;
        this.faults = faults;
        this.indexShardDao = indexShardDao;
        this.committed = committed;
        this.unlock = unlock;
    }

    @Override
    public void addDocument(final IndexDocument document) throws IndexException {
        if (document.getValues().isEmpty()) {
            // Lucene is given nothing for a document with no fields.
            return;
        }
        if (!isLeaseHeld()) {
            throw new IndexException("Unable to add to index shard " + indexShardId
                                     + " as this node no longer holds the lease on it");
        }
        if (uncommitted.getAndIncrement() + committed.get() >= maxDocumentCount) {
            uncommitted.decrementAndGet();
            throw new ShardFullException("Shard is full");
        }
        try {
            checkWriterOpen();
            apply(Op.ADD);
        } catch (final RuntimeException e) {
            // Nothing was added.
            uncommitted.decrementAndGet();
            breakBy(e);
            throw e;
        }
    }

    @Override
    public void deleteTaskDocuments(final long streamId, final long taskId) throws IndexException {
        if (!isLeaseHeld()) {
            throw new IndexException("Unable to delete documents from index shard " + indexShardId
                                     + " as this node no longer holds the lease on it");
        }
        if (!open) {
            throw new IndexException("Unable to delete documents from index shard " + indexShardId
                                     + " as its writer is closed");
        }
        checkWriterOpen();
        apply(Op.ADD);
    }

    @Override
    public synchronized void flush() {
        if (!open) {
            return;
        }
        final long startMs = System.currentTimeMillis();
        try {
            checkWriterOpen();
            apply(Op.FLUSH);
            if (isLeaseHeld()) {
                commit();
                updateShardInfo(startMs);
            } else {
                // As a real commit that finds the lease gone between its two steps: rolled back and closed.
                discardUncommitted();
                unlock.accept(this);
            }
            lastFlushFailed = false;
        } catch (final RuntimeException e) {
            // Nothing is recorded, as the shard holds no more than it did at the last commit.
            lastFlushFailed = true;
        }
    }

    @Override
    public synchronized void close() {
        if (!open) {
            return;
        }
        final long startMs = System.currentTimeMillis();
        try {
            apply(Op.CLOSE);
            checkWriterOpen();
            if (isLeaseHeld()) {
                commit();
                closedCleanly = true;
            } else {
                discardUncommitted();
            }
        } catch (final RuntimeException e) {
            // A failed close rolls back.
            uncommitted.set(0);
        } finally {
            open = false;
            secondLook();
            updateShardInfo(startMs);
            unlock.accept(this);
        }
    }

    @Override
    public synchronized void rollback() {
        if (!open) {
            return;
        }
        final long startMs = System.currentTimeMillis();
        try {
            apply(Op.CLOSE);
        } catch (final RuntimeException e) {
            // A rollback still lets go of the shard.
        } finally {
            uncommitted.set(0);
            rolledBack = true;
            open = false;
            secondLook();
            updateShardInfo(startMs);
            unlock.accept(this);
        }
    }

    // Reads the shard again as Lucene's writer does once closed, if it found the shard corrupt.
    private void secondLook() {
        if (corruptReason != null && secondLookClears) {
            clearedCorruption = corruptReason;
            corruptReason = null;
        }
    }

    /// Makes the second look as the writer closes find nothing wrong with a shard found corrupt.
    void secondLookClears() {
        secondLookClears = true;
    }

    /// @return True once the writer was rolled back.
    boolean isRolledBack() {
        return rolledBack;
    }

    @Override
    public String getClearedCorruption() {
        return clearedCorruption;
    }

    @Override
    public synchronized void pruneReplacedCommits() {
        if (open && shared) {
            apply(Op.PRUNE);
            replacedCommits = false;
        }
    }

    @Override
    public boolean hasReplacedCommits() {
        return replacedCommits;
    }

    /// Makes every later add that fails break the writer, as a document that Lucene can't take does, after
    /// which the writer is unusable and [#isBrokenBy(Throwable)] names the exception.
    ///
    /// @param corrupt Whether the failure is Lucene finding the shard corrupt, so that the shard is marked
    ///                corrupt when it closes.
    void breakOnAddFailure(final boolean corrupt) {
        breakOnAddFailure = corrupt;
    }

    /// @return How many documents were added since the last commit.
    int getUncommittedCount() {
        return uncommitted.get();
    }

    /// @return True once the writer is closed, by a close or by finding the lease gone.
    boolean isClosed() {
        return !open;
    }

    @Override
    public int getDocumentCount() {
        return committed.get() + uncommitted.get();
    }

    @Override
    public void setMaxDocumentCount(final int maxDocumentCount) {
        this.maxDocumentCount = maxDocumentCount;
    }

    @Override
    public long getIndexShardId() {
        return indexShardId;
    }

    @Override
    public long getCreationTime() {
        return creationTime;
    }

    @Override
    public String getWriterId() {
        return writerId;
    }

    @Override
    public void setWriterId(final String writerId) {
        this.writerId = writerId;
    }

    @Override
    public void setLeaseCheck(final String leaseInstanceId, final BooleanSupplier leaseHeld) {
        this.leaseInstanceId = leaseInstanceId;
        this.leaseHeld = leaseHeld;
    }

    @Override
    public boolean isLeaseLost() {
        return !isLeaseHeld();
    }

    @Override
    public boolean isLastFlushFailed() {
        return lastFlushFailed;
    }

    @Override
    public String getCorruptReason() {
        return corruptReason;
    }

    @Override
    public boolean isClosedCleanly() {
        return closedCleanly;
    }

    @Override
    public boolean isUnusable() {
        return leaseLost || !open || tragic != null;
    }

    @Override
    public boolean isBrokenBy(final Throwable e) {
        return e != null && e == tragic;
    }

    @Override
    public FileCall getOldestFileCall() {
        return fileCalls.values()
                .stream()
                .min(Comparator.comparingLong(FileCall::startNanos))
                .orElse(null);
    }

    private boolean isLeaseHeld() {
        return !leaseLost && leaseHeld.getAsBoolean();
    }

    private void breakBy(final RuntimeException e) {
        final Boolean corrupt = breakOnAddFailure;
        if (corrupt != null && tragic == null) {
            tragic = e;
            if (corrupt) {
                corruptReason = e.getMessage();
            }
            // Lucene lets go of its write lock as it closes a broken writer.
            unlock.accept(this);
        }
    }

    // As Lucene refuses all work once its writer has been broken.
    private void checkWriterOpen() {
        if (tragic != null) {
            throw new IllegalStateException("this IndexWriter is closed", tragic);
        }
    }

    private void commit() {
        committed.addAndGet(uncommitted.getAndSet(0));
        if (shared) {
            // The commit it replaced is kept for readers on other nodes.
            replacedCommits = true;
        }
    }

    private void discardUncommitted() {
        leaseLost = true;
        uncommitted.set(0);
        open = false;
    }

    private void updateShardInfo(final long startMs) {
        if (leaseLost) {
            // The shard's row is no longer this node's to change.
            return;
        }
        try {
            final long nowMs = System.currentTimeMillis();
            indexShardDao.update(indexShardId, getDocumentCount(), nowMs - startMs, nowMs, 0L, leaseInstanceId);
        } catch (final RuntimeException e) {
            // Ignored, as the real writer only logs it.
        }
    }

    private void apply(final Op op) {
        final Object call = new Object();
        fileCalls.put(call, new FileCall(op == Op.FLUSH || op == Op.CLOSE, System.nanoTime()));
        try {
            for (final WriterFaults writerFaults : faults) {
                writerFaults.get(op).apply();
            }
        } finally {
            fileCalls.remove(call);
        }
    }
}
