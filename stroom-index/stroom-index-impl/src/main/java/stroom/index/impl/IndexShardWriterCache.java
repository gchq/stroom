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

import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/// The writers of the shards this node writes to. Each shard's writer is owned by its slot, and is only ever
/// written to within a use of it, so that it is never closed under an add.
public interface IndexShardWriterCache {

    /// Gives a shard's writer if it is open, for reading or to change its settings. This is not a use: it
    /// does not open the writer, keep it open or hold up its close, so it must not be written to.
    ///
    /// @param indexShardId The id of the shard.
    /// @return The writer, or empty if it is not open.
    Optional<IndexShardWriter> getIfPresent(long indexShardId);

    /// Runs an action with a shard's writer, opening it first if need be. The writer is not closed while the
    /// action runs. The action must not ask for the writer to be closed and wait, as the close waits for it.
    ///
    /// @param indexShardId The id of the shard.
    /// @param action       What to do with the writer.
    /// @param <T>          What the action gives.
    /// @return What the action gave.
    /// @throws ShardBusyException   If the writer is closing, or its close has still to be recorded.
    /// @throws ShardBrokenException If the shard is broken.
    <T> T withWriter(long indexShardId, Function<IndexShardWriter, T> action);

    /// Adds a document to a shard, opening its writer first if need be, and says how it went. Failures of the
    /// shard, the document or this node are given as the outcome, not thrown, so that the caller never has to
    /// read writer flags or exceptions.
    ///
    /// @param indexShardId The id of the shard.
    /// @param document     The document.
    /// @param tracker      Told of the shard and writer the document goes to, before and after it is added.
    /// @return How it went.
    /// @throws RunStoppedException       If the run adding it must add nothing more.
    /// @throws IndexRunTrackingException If the run could not record that it writes to the shard.
    /// @throws NodeStoppingException     If this node is stopping.
    /// @throws stroom.task.api.TaskTerminatedException If the task was stopped.
    default ShardAddResult addDocument(final long indexShardId,
                                       final IndexDocument document,
                                       final IndexRunTracker tracker) {
        return ShardAdds.add(this, indexShardId, document, tracker);
    }

    /// Says whether this node has a writer for a shard, including one being opened or closed, or a closed
    /// shard whose replaced commits are being pruned, so that its files must not be deleted.
    ///
    /// @param indexShardId The id of the shard.
    /// @return True if it has.
    boolean hasWriter(long indexShardId);

    /// Commits a shard once, e.g. so that the purges waiting for it are made. A writer that is open already is
    /// flushed. Otherwise one is opened for the commit and closed again, which gives up any lease, so that
    /// other nodes can write to the shard. Not a use, so it does not keep an idle writer open. A shard that
    /// another thread is opening, or whose replaced commits are being pruned, or that is closing or broken, is
    /// left as it is, and the caller may try again later.
    ///
    /// @param indexShardId The id of the shard.
    /// @return True if the shard was committed, false if it was left as it is.
    /// @throws ShardBusyException If the shard's lease is held elsewhere.
    boolean commit(long indexShardId);

    /// Purges a shard in one run, for the sweep of shards nobody has open (D3). Its use of the writer retries
    /// while the shard is busy for up to `busyWait`, asking for the open if the shard is closed. The purge does
    /// not count as a write, and once it is done the writer is offered a close, which commits the purge and gives
    /// up any lease, unless the shard is written to first.
    ///
    /// @param indexShardId The id of the shard.
    /// @param purge        Deletes what is waiting to be purged, given the writer.
    /// @param busyWait     How long to keep trying while the shard is busy.
    /// @return True if the purge ran, false if the shard stayed busy.
    default boolean purgeInOneRun(final long indexShardId,
                                  final Consumer<IndexShardWriter> purge,
                                  final Duration busyWait) {
        return withWriter(indexShardId, writer -> {
            purge.accept(writer);
            return true;
        });
    }

    /// Commits a shard's writer now if it is open, and waits for the commit, for up to `flushTimeout`. Not a
    /// use, so it does not keep an idle writer open.
    ///
    /// @param indexShardId The id of the shard.
    /// @return True if committed, or nothing here was open to commit. False if the commit failed or had not
    /// finished within `flushTimeout`.
    boolean flush(long indexShardId);

    /// Commits a shard's writer, if this node has one open, in the background without waiting. If a flush of
    /// the shard is under way already, one more follows it.
    ///
    /// @param indexShardId The id of the shard.
    void flushInBackground(long indexShardId);

    /// Marks a shard as deleted and closes any writer this node has for it. A shard another node is writing
    /// to is not deleted, as that node would not know.
    ///
    /// @param indexShardId The id of the shard.
    /// @return True if the shard has been marked as deleted.
    boolean delete(long indexShardId);

    /// Flushes and closes idle writers, keeps to the most open writers, and forgets closed shards. Records that
    /// could not be written try again by themselves. Run every minute.
    void sweep();

    /// Closes a writer in the background, once the uses under way have ended. Does nothing if the writer is not
    /// the one open for its shard, as it has then been closed already, and the one that replaced it must be
    /// left alone.
    ///
    /// @param indexShardWriter The writer.
    void closeIfCurrent(IndexShardWriter indexShardWriter);

    /// Closes every writer and waits for them, as [#shutdown()] does, but leaves this node able to open writers
    /// again, e.g. between tests.
    void closeAll();

    /// Closes every writer, waiting for them for no longer than the shutdown timeout. No writer is opened
    /// afterwards.
    void shutdown();

    /// Says what this node's slot for a shard says about it, for choosing the shards to write to (D6), e.g. so
    /// that shards open here are chosen first, and a slot whose work has hung is replaced.
    ///
    /// @param indexShardId The shard.
    /// @return The facts, which are [SlotFacts#NONE] if it has no slot.
    default SlotFacts getSlotFacts(final long indexShardId) {
        return SlotFacts.NONE;
    }

    /// Says which volumes are suspect on this node: those on which a slot has a call to its shard's files that
    /// has hung (D7). New shards keep off them, and their shards don't count towards a partition's cap. Worked
    /// out from the slots each time, so a volume is no longer suspect once its hung calls return.
    ///
    /// @return The ids of the suspect volumes.
    default Set<Integer> getSuspectVolumeIds() {
        return Set.of();
    }

    /// Deletes documents from a shard from within a use of it, e.g. a task's purge before it writes (D3). The
    /// purge answers busy while a commit holds the writer, rather than wait for the writer's lock behind it.
    ///
    /// @param indexShardId The shard.
    /// @param purge        The deletion.
    /// @throws ShardBusyException If a commit holds the writer.
    default void runPurge(final long indexShardId, final Runnable purge) {
        purge.run();
    }
}
