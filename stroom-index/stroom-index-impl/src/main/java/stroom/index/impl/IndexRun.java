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

import stroom.index.shared.IndexShardKey;
import stroom.pipeline.state.StreamProcessorHolder;
import stroom.processor.api.RunIndexing;
import stroom.processor.shared.ProcessorTask;

/// What an indexing filter does for the run of the processor task it is part of: it keeps the record of the
/// shards the run writes to, and says how indexing went, which decides how the run ends. A pipeline that is
/// not run by a task, e.g. when stepping, says nothing, and commits what it wrote when it ends.
class IndexRun {

    private final IndexRunTracker tracker;
    private final RunIndexing runIndexing;
    // The task's stream and id, which every document it indexes carries, or null if no task is being run.
    private final Long streamId;
    private final Long taskId;
    private boolean held;

    private IndexRun(final IndexRunTracker tracker,
                     final RunIndexing runIndexing,
                     final Long streamId,
                     final Long taskId) {
        this.tracker = tracker;
        this.runIndexing = runIndexing;
        this.streamId = streamId;
        this.taskId = taskId;
    }

    /// Starts the record keeping for the run the pipeline is part of, if it is a run of a processor task.
    ///
    /// @param holder  Holds the task the pipeline is being run for, if any.
    /// @param factory Makes the record keeping.
    /// @return What the filter is to use.
    static IndexRun start(final StreamProcessorHolder holder, final IndexRunTrackerFactory factory) {
        final ProcessorTask task = holder == null
                ? null
                : holder.getStreamTask();
        final RunIndexing runIndexing = holder == null
                ? null
                : holder.getRunIndexing();
        if (task == null || runIndexing == null || task.getMetaId() == null) {
            return new IndexRun(factory.createUntracked(), null, null, null);
        }
        return new IndexRun(factory.create(task, runIndexing), runIndexing, task.getMetaId(), task.getId());
    }

    /// Adds a document to the index, and says how it went. A document of a task carries the task's stream and
    /// id, so that a purge can delete only what the task indexed.
    ///
    /// @param indexer  Adds the document.
    /// @param key      Says which index and partition.
    /// @param document The document.
    /// @throws DocumentRefusedException     If Lucene will not take the document, which is to be skipped.
    /// @throws DocumentBrokeWriterException If the document broke a writer, which counts as a fault.
    void addDocument(final Indexer indexer, final IndexShardKey key, final IndexDocument document) {
        if (taskId != null) {
            document.setIndexedBy(streamId, taskId);
        }
        try {
            indexer.addDocument(key, document, tracker);
        } catch (final RunStoppedException e) {
            // How the run is to end has been said already.
            throw e;
        } catch (final DocumentRefusedException e) {
            // The document is skipped, which the filter reports. The task is not charged a fault for it, as
            // aborting the task would purge everything else it indexed.
            throw e;
        } catch (final DocumentBrokeWriterException e) {
            // The cause is in the stream, so it would break a writer every time. Its documents that the writer
            // lost would put the task back without a fault, again and again, so this one counts.
            couldNotIndex(e.getMessage(), true);
            throw e;
        } catch (final RuntimeException e) {
            // The index could not be written to, which every task would hit.
            couldNotIndex(e.getMessage(), false);
            throw e;
        }
        // Held as soon as anything has been written, so that the task waits for it to be committed even if
        // the pipeline goes on to fail.
        if (!held && runIndexing != null && tracker.hasWritten()) {
            runIndexing.hold();
            held = true;
        }
    }

    /// Ends the record keeping when the pipeline run ends, however it ends.
    void end() {
        tracker.end();
    }

    private void couldNotIndex(final String reason, final boolean counted) {
        if (runIndexing != null) {
            runIndexing.couldNotIndex(reason, counted);
        }
    }
}
