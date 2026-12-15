/*
 * Copyright 2016-2025 Crown Copyright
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

import stroom.index.impl.db.jooq.tables.IndexVolume;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume.VolumeUseState;
import stroom.index.shared.LuceneVersion;
import stroom.index.shared.LuceneVersionUtil;
import stroom.node.api.NodeInfo;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;
import stroom.util.time.StroomDuration;

import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

public class ActiveShards {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ActiveShards.class);

    // All shards are CLOSED on boot, but if this cache is cleared or items age off
    // then we may shards in other states.
    private static final EnumSet<IndexShardStatus> REQUIRED_SHARD_STATES = EnumSet.of(
            IndexShardStatus.NEW,
            IndexShardStatus.OPEN,
            IndexShardStatus.OPENING,
            IndexShardStatus.CLOSED,
            IndexShardStatus.CLOSING);

    private static final int MAX_ATTEMPTS = 10;
    private static final long BUSY_SHARD_RETRY_MS = 100;

    private final NodeInfo nodeInfo;
    private final IndexShardWriterCache indexShardWriterCache;
    private final IndexShardDao indexShardDao;
    private final IndexShardCreator indexShardCreator;
    private final IndexShardKey indexShardKey;
    private final ReentrantLock lock = new ReentrantLock();
    private final Integer shardsPerPartition;
    private final Integer maxDocsPerShard;
    private final AtomicInteger sequence = new AtomicInteger();
    private final Supplier<StroomDuration> busyShardWaitSupplier;
    private volatile List<IndexShard> indexShards;

    /// Creates the active shards for an index shard key, waiting the default time for a busy shard.
    ///
    /// @param nodeInfo              This node.
    /// @param indexShardWriterCache The cache of open index shard writers.
    /// @param indexShardDao         The index shard DAO.
    /// @param indexShardCreator     Creates new index shards.
    /// @param shardsPerPartition    The number of shards to keep active in each partition.
    /// @param maxDocsPerShard       The most documents a shard may hold.
    /// @param indexShardKey         The index and partition these shards are for.
    public ActiveShards(final NodeInfo nodeInfo,
                        final IndexShardWriterCache indexShardWriterCache,
                        final IndexShardDao indexShardDao,
                        final IndexShardCreator indexShardCreator,
                        final Integer shardsPerPartition,
                        final Integer maxDocsPerShard,
                        final IndexShardKey indexShardKey) {
        this(nodeInfo,
                indexShardWriterCache,
                indexShardDao,
                indexShardCreator,
                shardsPerPartition,
                maxDocsPerShard,
                indexShardKey,
                () -> IndexWriterConfig.DEFAULT_BUSY_SHARD_WAIT);
    }

    /// Creates the active shards for an index shard key.
    ///
    /// @param nodeInfo              This node.
    /// @param indexShardWriterCache The cache of open index shard writers.
    /// @param indexShardDao         The index shard DAO.
    /// @param indexShardCreator     Creates new index shards.
    /// @param shardsPerPartition    The number of shards to keep active in each partition.
    /// @param maxDocsPerShard       The most documents a shard may hold.
    /// @param indexShardKey         The index and partition these shards are for.
    /// @param busyShardWaitSupplier Supplies how long to wait for a busy shard before starting a new
    ///                              shard instead (see {@link IndexWriterConfig#getBusyShardWait()}).
    public ActiveShards(final NodeInfo nodeInfo,
                        final IndexShardWriterCache indexShardWriterCache,
                        final IndexShardDao indexShardDao,
                        final IndexShardCreator indexShardCreator,
                        final Integer shardsPerPartition,
                        final Integer maxDocsPerShard,
                        final IndexShardKey indexShardKey,
                        final Supplier<StroomDuration> busyShardWaitSupplier) {
        this.busyShardWaitSupplier = Objects.requireNonNull(busyShardWaitSupplier);
        this.nodeInfo = nodeInfo;
        this.indexShardWriterCache = indexShardWriterCache;
        this.indexShardDao = indexShardDao;
        this.indexShardCreator = indexShardCreator;
        this.shardsPerPartition = shardsPerPartition;
        this.maxDocsPerShard = maxDocsPerShard;
        this.indexShardKey = indexShardKey;

        indexShards = new ArrayList<>();
        indexShards.addAll(getExistingShards(indexShardKey));
        ensureShards();
    }

    public void addDocument(final IndexDocument document) {
        // Try and add the document silently without locking.
        final boolean success = addDocument(document, false, new ArrayList<>()) == AddResult.ADDED;

        // Attempt under lock if we failed to add.
        if (!success) {
            LOGGER.debug("Trying again under lock");
            // If we failed then try under lock to make sure we get a new writer.
            addDocumentUnderLock(document);
        }
    }

    private void addDocumentUnderLock(final IndexDocument document) {
        boolean success = false;
        lock.lock();
        try {
            final long busyStartNanos = System.nanoTime();
            final long busyShardWaitNanos = NullSafe.getOrElse(
                    busyShardWaitSupplier.get(),
                    StroomDuration::toNanos,
                    0L);
            boolean waitForBusyShards = true;
            int attempt = 0;
            while (!success && attempt < MAX_ATTEMPTS) {
                final List<IndexShard> busyShards = new ArrayList<>();
                final AddResult result = addDocument(document, false, busyShards);
                success = result == AddResult.ADDED;
                if (!success) {
                    if (result == AddResult.BUSY
                        && waitForBusyShards
                        && System.nanoTime() - busyStartNanos < busyShardWaitNanos) {
                        // A busy shard frees up once its earlier writer has closed, so wait for it rather
                        // than start a new, part filled, shard. If the task is being stopped, stop waiting.
                        waitForBusyShards = sleepUnlessInterrupted(BUSY_SHARD_RETRY_MS);
                    } else if (result == AddResult.STALE) {
                        // The writer had already been replaced, and the shard is still fine, so try it again.
                        attempt++;
                    } else if (result == AddResult.BUSY && !waitForBusyShards) {
                        // Interrupted, so the task is being stopped. Don't wait, and don't give up on shards that
                        // are only briefly busy: add a shard for this document.
                        LOGGER.debug("Interrupted waiting for busy index shards, adding a shard instead");
                        addActiveShard(indexShardKey);
                        attempt++;
                    } else if (result == AddResult.BUSY) {
                        // Busy for too long. Stop using these shards, so later documents don't wait for them
                        // too. getIndexShards() starts new shards in their place.
                        LOGGER.warn(() -> LogUtil.message(
                                "Index shard(s) {} still busy after {}, so no longer adding documents to them",
                                busyShards.stream().map(IndexShard::getId).toList(),
                                busyShardWaitSupplier.get()));
                        busyShards.forEach(this::removeActiveShard);
                        attempt++;
                    } else {
                        // If we weren't successful then try adding a shard.
                        addActiveShard(indexShardKey);
                        attempt++;
                    }
                }
            }

            // One final try that will throw an index exception if needed.
            if (!success) {
                final AddResult result;
                try {
                    result = addDocument(document, true, new ArrayList<>());
                } catch (final IndexException e) {
                    throw e;
                } catch (final RuntimeException e) {
                    throw new IndexException(e.getMessage(), e);
                }
                if (result != AddResult.ADDED) {
                    // Don't lose the document without saying so.
                    throw new IndexException(LogUtil.message(
                            "Unable to add document to any index shard for {} after {} attempts",
                            indexShardKey,
                            MAX_ATTEMPTS + 1));
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /// Sleep, unless the thread is interrupted, in which case the interrupt is kept for the caller.
    ///
    /// @return False if the thread was interrupted.
    private static boolean sleepUnlessInterrupted(final long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private AddResult addDocument(final IndexDocument document,
                                  final boolean throwException,
                                  final List<IndexShard> busyShards) {
        final List<IndexShard> indexShards = getIndexShards();
        final int offset = sequence.getAndIncrement();
        final int rem = Math.abs(offset % indexShards.size());

        boolean anyStale = false;
        for (int i = 0; i < indexShards.size(); i++) {
            final IndexShard indexShard = indexShards.get((rem + i) % indexShards.size());
            final AddResult result = addDocument(document, indexShard, throwException);
            if (result == AddResult.ADDED) {
                return AddResult.ADDED;
            }
            if (result == AddResult.BUSY) {
                busyShards.add(indexShard);
            }
            anyStale |= result == AddResult.STALE;
        }
        if (!busyShards.isEmpty()) {
            return AddResult.BUSY;
        }
        return anyStale
                ? AddResult.STALE
                : AddResult.FAILED;
    }

    private AddResult addDocument(final IndexDocument document,
                                  final IndexShard indexShard,
                                  final boolean throwException) {
        try {
            final IndexShardWriter indexShardWriter = indexShardWriterCache.getOrOpenWriter(indexShard.getId());
            try {
                indexShardWriter.addDocument(document);
                return AddResult.ADDED;

            } catch (final IndexException | UncheckedIOException e) {
                LOGGER.trace(e::getMessage, e);

                // A full shard is done with, whichever writer said so. Otherwise, if the cache had already
                // moved on to a newer writer, this one was just stale, and the shard is still fine to use.
                final boolean wasCurrentWriter = indexShardWriterCache.close(indexShardWriter);
                if (wasCurrentWriter || e instanceof ShardFullException) {
                    removeActiveShard(indexShard);
                } else {
                    return AddResult.STALE;
                }

            } catch (final RuntimeException e) {
                if (throwException) {
                    LOGGER.error(e::getMessage, e);
                    throw e;
                } else {
                    LOGGER.debug(e::getMessage, e);
                }
            }
        } catch (final IndexShardBusyException e) {
            // The shard is fine, so keep it, and use another one for now. Even on the last try, as another
            // shard may take the document. The caller throws if none does.
            LOGGER.debug(e::getMessage, e);
            return AddResult.BUSY;
        } catch (final RuntimeException e) {
            if (throwException) {
                LOGGER.error(e::getMessage, e);
                throw e;
            } else {
                LOGGER.debug(e::getMessage, e);
            }
            removeActiveShard(indexShard);
        }
        return AddResult.FAILED;
    }

    private List<IndexShard> getIndexShards() {
        List<IndexShard> indexShards = this.indexShards;

        if (indexShards.size() < shardsPerPartition) {
            indexShards = ensureShards();
        }
        return indexShards;
    }

    private synchronized List<IndexShard> ensureShards() {
        LOGGER.debug(() -> LogUtil.message(
                "ensureShards, indexShards size before: {}", NullSafe.size(indexShards)));
        List<IndexShard> list = indexShards;
        if (list.size() < shardsPerPartition) {
            list = new ArrayList<>(list);
            for (int i = list.size(); i < shardsPerPartition; i++) {
                list.add(createNewShard(indexShardKey));
            }
        }
        indexShards = list;
        LOGGER.debug(() -> LogUtil.message(
                "ensureShards, indexShards size after: {}", NullSafe.size(indexShards)));
        return list;
    }

    private synchronized void addActiveShard(final IndexShardKey indexShardKey) {
        LOGGER.debug("Adding shard for key {}", indexShardKey);
        final IndexShard indexShard = createNewShard(indexShardKey);
        final List<IndexShard> list = new ArrayList<>(indexShards);
        list.add(indexShard);
        indexShards = list;
    }

    private synchronized void removeActiveShard(final IndexShard indexShard) {
        final List<IndexShard> list = new ArrayList<>(indexShards);
        list.remove(indexShard);
        indexShards = list;
    }

    /**
     * Finds existing shards for the specified key.
     */
    private List<IndexShard> getExistingShards(final IndexShardKey indexShardKey) {
        // Get all index shards that are owned by this node.
        final FindIndexShardCriteria criteria = FindIndexShardCriteria.matchAll();
        criteria.getNodeNameSet().add(nodeInfo.getThisNodeName());
        criteria.getIndexUuidSet().add(indexShardKey.getIndexUuid());
        criteria.getPartition().setString(indexShardKey.getPartition().getLabel());

        final List<IndexShard> indexShards = new ArrayList<>();
        final ResultPage<IndexShard> indexShardResultPage = indexShardDao.find(criteria);
        LOGGER.debug(() -> LogUtil.message(
                "getExistingShards(), found {} un-filtered shards, maxDocsPerShard: {}",
                NullSafe.getOrElse(indexShardResultPage, ResultPage::size, 0),
                maxDocsPerShard));
        for (final IndexShard indexShard : indexShardResultPage.getValues()) {
            // Look for non deleted, non-full, non-corrupt index shards.
            final IndexShardStatus status = indexShard.getStatus();
            final boolean isVolumeFull = indexShard.getVolume().getCapacityInfo().isFull();
            final VolumeUseState volumeUseState = indexShard.getVolume().getState();

            // Get the lucene version for the shard.
            LuceneVersion luceneVersion = null;
            try {
                luceneVersion = LuceneVersionUtil.getLuceneVersion(indexShard.getIndexVersion());
            } catch (final RuntimeException e) {
                // Ignore not supported version exception.
                LOGGER.debug(e::getMessage, e);
            }

            if (status != null
                && REQUIRED_SHARD_STATES.contains(status)
                && indexShard.getDocumentCount() < maxDocsPerShard
                && !isVolumeFull
                && VolumeUseState.ACTIVE.equals(volumeUseState)
                && LuceneVersionUtil.CURRENT_LUCENE_VERSION.equals(luceneVersion)) {
                indexShards.add(indexShard);
            } else {
                LOGGER.debug(() -> LogUtil.message(
                        "Ignoring shard {} with status: {}, docCount: {}, isVolumeFull: {}, volumeUseStata: {}",
                        indexShard.getId(), status, indexShard.getDocumentCount(), isVolumeFull, volumeUseState));
            }
        }
        LOGGER.debug(() -> LogUtil.message(
                "getExistingShards(), indexShards size: {}", NullSafe.size(indexShards)));
        return indexShards;
    }

    /**
     * Creates a new index shard writer for the specified key and opens a writer for it.
     */
    private IndexShard createNewShard(final IndexShardKey indexShardKey) {
        final String thisNodeName = nodeInfo.getThisNodeName();
        LOGGER.debug("Creating shard for key {} on {}", indexShardKey, thisNodeName);
        return indexShardCreator.createIndexShard(indexShardKey, thisNodeName);
    }


    // --------------------------------------------------------------------------------


    private enum AddResult {
        ADDED,
        // The shard's earlier writer is still closing.
        BUSY,
        // The writer had already been replaced, so the shard is still fine to use.
        STALE,
        FAILED
    }
}
