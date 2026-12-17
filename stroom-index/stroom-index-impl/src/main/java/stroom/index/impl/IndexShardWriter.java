/*
 * Copyright 2016 Crown Copyright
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

import stroom.index.shared.IndexConstants;
import stroom.index.shared.IndexException;

import java.util.function.BooleanSupplier;

public interface IndexShardWriter {

    void addDocument(IndexDocument document) throws IndexException;

    void setMaxDocumentCount(int maxDocumentCount);

    void flush();

    void close();

    int getDocumentCount();

    long getIndexShardId();

    long getCreationTime();

    /// Gets the id of this opening of the shard, which is recorded on the shard and on every row of
    /// `index_shard_task` that this writer is given documents for.
    ///
    /// @return The id, or null if none has been given, as for a writer that only prunes.
    String getWriterId();

    /// Sets the id of this opening of the shard, before it is given any documents.
    ///
    /// @param writerId The id.
    void setWriterId(String writerId);

    /// Deletes every document that a processor task indexed from a stream, found by the internal fields
    /// [IndexConstants#INTERNAL_STREAM_ID] and [IndexConstants#INTERNAL_TASK_ID]. Another task's documents of
    /// the same stream are kept. Not committed until the writer next commits. Lucene applies a delete only to
    /// the documents added before it, so documents added afterwards are kept.
    ///
    /// @param streamId The id of the stream the task indexed.
    /// @param taskId   The id of the task.
    /// @throws IndexException If the writer can't delete, e.g. as it has lost its lease or is closed.
    default void deleteTaskDocuments(final long streamId, final long taskId) throws IndexException {
        throw new IndexException("This index shard writer can't delete documents");
    }

    /// @return True if the writer has found that its lease on the shard is no longer held, so that it can write
    /// nothing more. Always false for a shard on a local volume, which has no lease.
    default boolean isLeaseLost() {
        return false;
    }

    /// @return True if the last flush failed to commit, e.g. on an error of the disk that left the writer
    /// usable, so that what has been added is still not committed.
    default boolean isLastFlushFailed() {
        return false;
    }

    /// Says why the shard itself is unusable, if the writer has found it to be, e.g. as Lucene found its index
    /// corrupt. Such a writer is unusable, and its shard is marked as corrupt when it closes.
    ///
    /// @return The reason, or null if the writer has found nothing wrong with the shard.
    default String getCorruptReason() {
        return null;
    }

    /// Says what corruption the writer found as it was written to, which a second look at the shard's files as
    /// the writer closed then did not find, e.g. as a read of a network volume failed for a moment. Such a shard
    /// is not marked as corrupt, unless it is found so again soon after.
    ///
    /// @return What was found, or null if nothing was found or the second look found it too.
    default String getClearedCorruption() {
        return null;
    }

    /// Closes the writer without a commit, discarding what has not been committed, e.g. as its shard has been
    /// deleted. A writer that can't roll back closes as [#close()] does.
    default void rollback() {
        close();
    }

    /// Gives the writer something to tell about each commit it makes while it is open.
    ///
    /// @param commitListener What to tell.
    default void setCommitListener(final IndexShardCommitListener commitListener) {
        // Writers that keep no record of what they commit have nothing to tell.
    }

    /// Says whether this writer closed cleanly: it took no document once its close began, and committed
    /// everything it had been given while it still held any lease on the shard. Only then does the close make
    /// safe the documents of runs that had not ended.
    ///
    /// @return True if it closed cleanly.
    default boolean isClosedCleanly() {
        return false;
    }

    /// Says whether this writer can never be used again, because it has been closed, has given up its shard
    /// or has been closed by Lucene after an error it could not recover from. Such a writer must be taken
    /// out of use, or its shard can't be opened by anything else.
    ///
    /// @return True if the writer can never be used again.
    default boolean isUnusable() {
        return false;
    }

    /// Gives the writer a way to check that this node still holds the lease on the shard. The writer must
    /// then refuse to add documents or commit once the lease is no longer held, and discard what it has not
    /// committed, because another node may by then be writing to the shard. A writer that is never given a
    /// check, as for a shard on a local volume, always writes.
    ///
    /// @param leaseInstanceId The process that holds the lease, which the shard's row is only changed under.
    /// @param leaseHeld       Returns true while this node holds the lease on the shard.
    default void setLeaseCheck(final String leaseInstanceId, final BooleanSupplier leaseHeld) {
        // Writers that can't be used on shared volumes need no lease.
    }

    /// Says whether an exception thrown by [#addDocument(IndexDocument)] is the one that left this writer
    /// unusable, so that the document itself broke the writer. False if the writer was already closed, e.g.
    /// by another thread, when the document was given to it.
    ///
    /// @param e The exception thrown while adding a document.
    /// @return True if the document broke the writer.
    default boolean isBrokenBy(final Throwable e) {
        return false;
    }

    /// Says whether an exception thrown by [#addDocument(IndexDocument)] means that a field of the document
    /// has a different type from the same field in documents the shard holds or has held, e.g. as the type
    /// of the index field has been changed since. A new shard would take the document.
    ///
    /// @param e The exception thrown while adding a document.
    /// @return True if the document clashes with the shard's fields.
    default boolean isFieldTypeClash(final Throwable e) {
        return false;
    }

    /// Says whether the shard holds commits that this writer has replaced but is keeping for a while, for
    /// the sake of readers on other nodes that may still be using them.
    ///
    /// @return True if there are replaced commits still to be removed.
    default boolean hasReplacedCommits() {
        return false;
    }

    /// Removes any commits this writer is keeping that have been replaced, whatever their age. Only for use
    /// once the period they had to be kept for is known to have passed.
    default void pruneReplacedCommits() {
        // Writers that keep no replaced commits have nothing to remove.
    }

    /// Gives the call this writer has made to its shard's files that has been in flight the longest, from
    /// which its slot sees that its work has hung.
    ///
    /// @return The call, or null if none is in flight or the writer does not time its file calls.
    default FileCall getOldestFileCall() {
        return null;
    }
}
