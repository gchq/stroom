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

import stroom.docref.DocRef;
import stroom.index.impl.WriterFaults.Op;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.LuceneVersion;
import stroom.index.shared.LuceneVersionUtil;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.QueryKey;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.util.shared.NullSafe;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/// Makes [FaultyShardWriter]s, whose file work fails, hangs or is slow on demand, per shard or for every shard
/// on a volume. The shards' files and faults are shared by every node, as a shared volume is, so that a fault
/// of a volume is met by every node that writes to it. Each node gets its writers through
/// [#forNode(String)], which, as Lucene's lock within a process, refuses to open a shard that the node still
/// has a writer on.
final class FaultyLuceneProvider {

    private final IndexShardDao indexShardDao;
    private final Map<Long, WriterFaults> shardFaults = new ConcurrentHashMap<>();
    private final Map<Integer, WriterFaults> volumeFaults = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> committed = new ConcurrentHashMap<>();
    private final Map<Long, List<FaultyShardWriter>> writers = new ConcurrentHashMap<>();
    // The writer holding each node's lock on a shard.
    private final Map<LockKey, FaultyShardWriter> locks = new ConcurrentHashMap<>();

    /// @param indexShardDao Records the shards' document counts as writers commit.
    FaultyLuceneProvider(final IndexShardDao indexShardDao) {
        this.indexShardDao = indexShardDao;
    }

    /// @param nodeName The node.
    /// @return What makes the node's writers.
    LuceneProvider forNode(final String nodeName) {
        return new NodeProvider(nodeName);
    }

    /// @param indexShardId The shard.
    /// @return The faults of the shard's file work.
    WriterFaults shard(final long indexShardId) {
        return shardFaults.computeIfAbsent(indexShardId, id -> new WriterFaults());
    }

    /// @param volumeId The volume.
    /// @return The faults of the file work of every shard on the volume.
    WriterFaults volume(final int volumeId) {
        return volumeFaults.computeIfAbsent(volumeId, id -> new WriterFaults());
    }

    /// Lets all file work through, and lets hung work go on. Tests that hang work call this as they end.
    void clear() {
        shardFaults.values().forEach(WriterFaults::clear);
        volumeFaults.values().forEach(WriterFaults::clear);
    }

    /// @param indexShardId The shard.
    /// @return Every writer opened on the shard, by any node, oldest first.
    List<FaultyShardWriter> writers(final long indexShardId) {
        return List.copyOf(writers.getOrDefault(indexShardId, List.of()));
    }

    /// @param indexShardId The shard.
    /// @return How many documents the shard holds committed.
    int committedCount(final long indexShardId) {
        return committed(indexShardId).get();
    }

    private FaultyShardWriter createWriter(final String nodeName,
                                           final IndexShard indexShard,
                                           final int maxDocumentCount,
                                           final FileCalls fileCalls) {
        final long indexShardId = indexShard.getId();
        final List<WriterFaults> faults = faultsOf(indexShard);
        final LockKey lockKey = new LockKey(nodeName, indexShardId);
        final FaultyShardWriter writer = new FaultyShardWriter(
                indexShardId,
                NullSafe.test(indexShard.getVolume(), IndexVolume::isShared),
                maxDocumentCount,
                faults,
                indexShardDao,
                committed(indexShardId),
                closed -> locks.remove(lockKey, closed),
                fileCalls);
        // Taken before the files are read, as Lucene's lock is.
        if (locks.putIfAbsent(lockKey, writer) != null) {
            throw new UncheckedLockObtainException(new IOException(
                    "Lock held by this process on index shard " + indexShardId));
        }
        // Timed as a read, as the open reads the shard's files.
        try (final FileCalls.InFlight ignored = fileCalls.begin(false)) {
            for (final WriterFaults writerFaults : faults) {
                writerFaults.get(Op.OPEN).apply();
            }
        } catch (final RuntimeException e) {
            locks.remove(lockKey, writer);
            throw e;
        }
        writers.computeIfAbsent(indexShardId, id -> new CopyOnWriteArrayList<>()).add(writer);
        return writer;
    }

    // Those of the volume first, as a hung volume holds up every shard on it.
    private List<WriterFaults> faultsOf(final IndexShard indexShard) {
        final List<WriterFaults> faults = new ArrayList<>();
        final Integer volumeId = NullSafe.get(indexShard.getVolume(), IndexVolume::getId);
        if (volumeId != null) {
            faults.add(volume(volumeId));
        }
        faults.add(shard(indexShard.getId()));
        return faults;
    }

    private AtomicInteger committed(final long indexShardId) {
        return committed.computeIfAbsent(indexShardId, id -> new AtomicInteger());
    }


    // --------------------------------------------------------------------------------


    private record LockKey(String nodeName, long indexShardId) {

    }

    // Makes one node's writers.
    private final class NodeProvider implements LuceneProvider {

        private final String nodeName;

        private NodeProvider(final String nodeName) {
            this.nodeName = nodeName;
        }

        @Override
        public IndexShardWriter createIndexShardWriter(final IndexShard indexShard,
                                                       final int maxDocumentCount,
                                                       final FileCalls fileCalls) {
            return createWriter(nodeName, indexShard, maxDocumentCount, fileCalls);
        }

        @Override
        public LuceneVersion getLuceneVersion() {
            return LuceneVersionUtil.CURRENT_LUCENE_VERSION;
        }

        @Override
        public LuceneShardSearcher createLuceneShardSearcher(final DocRef indexDocRef,
                                                             final IndexFieldCache indexFieldCache,
                                                             final ExpressionOperator expression,
                                                             final DateTimeSettings dateTimeSettings,
                                                             final QueryKey queryKey) {
            throw new UnsupportedOperationException("Not searched");
        }

        @Override
        public HighlightProvider createHighlightProvider() {
            throw new UnsupportedOperationException("Not searched");
        }

        @Override
        public IndexSearchPlan createSearchPlan(final DocRef indexDocRef,
                                                final IndexFieldCache indexFieldCache) {
            throw new UnsupportedOperationException("Not searched");
        }

        @Override
        public IndexSystemInfoProvider getIndexSystemInfoProvider() {
            throw new UnsupportedOperationException("Not searched");
        }
    }
}
