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

package stroom.index.mock;

import stroom.index.impl.IndexRunTracker;
import stroom.index.impl.IndexRunTrackerFactory;
import stroom.index.impl.IndexShardWriter;
import stroom.index.impl.IndexShardWriterCache;
import stroom.processor.api.RunIndexing;
import stroom.processor.shared.ProcessorTask;

import jakarta.inject.Inject;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// Keeps no record of what runs of processor tasks write. A run with no task commits the shards it wrote to as
/// it ends, as the real one does, so that tests see that the run was ended.
public class MockIndexRunTrackerFactory implements IndexRunTrackerFactory {

    private final IndexShardWriterCache indexShardWriterCache;

    @Inject
    MockIndexRunTrackerFactory(final IndexShardWriterCache indexShardWriterCache) {
        this.indexShardWriterCache = indexShardWriterCache;
    }

    @Override
    public IndexRunTracker create(final ProcessorTask task, final RunIndexing runIndexing) {
        return IndexRunTracker.NONE;
    }

    @Override
    public IndexRunTracker createUntracked() {
        return new UntrackedRun(indexShardWriterCache);
    }


    // --------------------------------------------------------------------------------


    // Commits the shards a run wrote to as it ends.
    private static final class UntrackedRun implements IndexRunTracker {

        private final IndexShardWriterCache indexShardWriterCache;
        private final Set<Long> writtenShardIds = ConcurrentHashMap.newKeySet();

        private UntrackedRun(final IndexShardWriterCache indexShardWriterCache) {
            this.indexShardWriterCache = indexShardWriterCache;
        }

        @Override
        public void beforeAdd(final long indexShardId, final IndexShardWriter writer) {
            // Nothing is recorded before the add.
        }

        @Override
        public void added(final long indexShardId, final String writerId) {
            writtenShardIds.add(indexShardId);
        }

        @Override
        public void addFailed(final long indexShardId, final String writerId) {
            // Nothing was written.
        }

        @Override
        public boolean hasWritten() {
            return !writtenShardIds.isEmpty();
        }

        @Override
        public void end() {
            final List<Long> shardIds = List.copyOf(writtenShardIds);
            writtenShardIds.clear();
            shardIds.forEach(indexShardWriterCache::flushInBackground);
        }
    }
}
