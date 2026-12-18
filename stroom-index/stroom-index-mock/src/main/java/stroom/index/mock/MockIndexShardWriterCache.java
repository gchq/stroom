/*
 * Copyright 2019 Crown Copyright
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

import stroom.index.impl.IndexShardWriter;
import stroom.index.impl.IndexShardWriterCache;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

@Singleton
public class MockIndexShardWriterCache implements IndexShardWriterCache {

    private final int maxDocumentCount;

    private final Map<Long, IndexShardWriter> openWritersByShardId = new ConcurrentHashMap<>();
    // How many documents each shard holds, kept when its writer closes.
    private final Map<Long, AtomicInteger> documentCounts = new ConcurrentHashMap<>();
    private final Set<Long> flushedInBackground = ConcurrentHashMap.newKeySet();

    @Inject
    MockIndexShardWriterCache() {
        this(Integer.MAX_VALUE);
    }

    public MockIndexShardWriterCache(final int maxDocumentCount) {
        this.maxDocumentCount = maxDocumentCount;
    }

    @Override
    public Optional<IndexShardWriter> getIfPresent(final long indexShardId) {
        return Optional.ofNullable(openWritersByShardId.get(indexShardId));
    }

    @Override
    public <T> T withWriter(final long indexShardId, final Function<IndexShardWriter, T> action) {
        return action.apply(openWritersByShardId.computeIfAbsent(indexShardId, k ->
                new MockIndexShardWriter(indexShardId, maxDocumentCount, documentCounts.computeIfAbsent(
                        indexShardId, id -> new AtomicInteger()))));
    }

    /// Flushes every open writer, as the sweep would once they had been idle long enough.
    public void flushAll() {
        openWritersByShardId.values().parallelStream().forEach(IndexShardWriter::flush);
    }

    @Override
    public boolean flush(final long indexShardId) {
        final IndexShardWriter indexShardWriter = openWritersByShardId.get(indexShardId);
        if (indexShardWriter != null) {
            indexShardWriter.flush();
        }
        return true;
    }

    @Override
    public boolean hasWriter(final long indexShardId) {
        return openWritersByShardId.containsKey(indexShardId);
    }

    @Override
    public boolean commit(final long indexShardId) {
        flush(indexShardId);
        return true;
    }

    @Override
    public void flushInBackground(final long indexShardId) {
        // Tests want to see the commit at once.
        flushedInBackground.add(indexShardId);
        flush(indexShardId);
    }

    /// @return The shards a flush in the background was asked for, since writers were last closed.
    public Set<Long> getFlushedInBackground() {
        return Set.copyOf(flushedInBackground);
    }

    @Override
    public void sweep() {
    }

    @Override
    public void closeIfCurrent(final IndexShardWriter indexShardWriter) {
        // Only the writer in use for its shard, as the real cache does.
        if (openWritersByShardId.remove(indexShardWriter.getIndexShardId(), indexShardWriter)) {
            indexShardWriter.close();
        }
    }

    @Override
    public boolean delete(final long indexShardId) {
        openWritersByShardId.values().forEach(indexShardWriter -> {
            if (indexShardWriter.getIndexShardId() == indexShardId) {
                closeIfCurrent(indexShardWriter);
            }
        });
        return true;
    }

    @Override
    public void closeAll() {
        flushedInBackground.clear();
        openWritersByShardId.values().parallelStream().forEach(this::closeIfCurrent);
    }

    @Override
    public void shutdown() {
        closeAll();
    }

    public Map<Long, IndexShardWriter> getWriters() {
        return openWritersByShardId;
    }
}
