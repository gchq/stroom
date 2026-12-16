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

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// The record keeping for a pipeline run that has no processor task, e.g. one run by stepping.
///
/// No task waits for what such a run writes to be committed, and nothing would put it back if a writer later
/// closed without committing, so its documents could be lost without trace. It therefore commits the shards
/// it wrote to when the run ends. The commits run in the background, so that the end of the run, e.g. a step,
/// never waits behind a slow commit.
class UntrackedIndexRunTracker implements IndexRunTracker {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UntrackedIndexRunTracker.class);

    private final IndexShardWriterCache indexShardWriterCache;
    private final Set<Long> writtenShardIds = ConcurrentHashMap.newKeySet();

    /// @param indexShardWriterCache Commits the shards the run wrote to.
    UntrackedIndexRunTracker(final IndexShardWriterCache indexShardWriterCache) {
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

    /// Starts a commit of every shard the run wrote to. A shard whose writer has closed since was committed by
    /// the close, and one with a flush already under way gets another after it, as that one may have begun
    /// before the run's last documents were added. A failure is logged.
    @Override
    public void end() {
        final List<Long> shardIds = new ArrayList<>(writtenShardIds);
        writtenShardIds.clear();
        for (final Long shardId : shardIds) {
            try {
                indexShardWriterCache.flushInBackground(shardId);
            } catch (final RuntimeException e) {
                LOGGER.error(() -> LogUtil.message(
                        "Unable to commit index shard {} at the end of a run with no processor task: {}",
                        shardId,
                        e.getMessage()), e);
            }
        }
    }
}
