/*
 * Copyright 2017 Crown Copyright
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
import stroom.docstore.api.DocumentNotFoundException;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.LuceneIndexDoc;
import stroom.node.api.NodeInfo;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskUtil;
import stroom.task.api.TerminateHandlerFactory;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.io.FileUtil;
import stroom.util.io.PathCreator;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResultPage;
import stroom.util.shared.StringUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * Pool API into open index shards.
 */
@Singleton
public class IndexShardManager {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardManager.class);

    private final IndexStore indexStore;
    private final IndexShardDao indexShardDao;
    private final IndexShardWriterCache indexShardWriterCache;
    private final NodeInfo nodeInfo;
    private final Executor executor;
    private final TaskContextFactory taskContextFactory;
    private final SecurityContext securityContext;
    private final PathCreator pathCreator;
    private final AtomicBoolean deletingShards = new AtomicBoolean();
    private final Provider<Executor> executorProvider;
    private final IndexShardResponsibility indexShardResponsibility;
    private final IndexVolumeDao indexVolumeDao;
    private final Provider<ActiveShardsCache> activeShardsCacheProvider;

    @Inject
    IndexShardManager(final IndexStore indexStore,
                      final IndexShardDao indexShardDao,
                      final IndexShardWriterCache indexShardWriterCache,
                      final NodeInfo nodeInfo,
                      final Executor executor,
                      final TaskContextFactory taskContextFactory,
                      final SecurityContext securityContext,
                      final PathCreator pathCreator,
                      final Provider<Executor> executorProvider,
                      final IndexShardResponsibility indexShardResponsibility,
                      final IndexVolumeDao indexVolumeDao,
                      final Provider<ActiveShardsCache> activeShardsCacheProvider) {
        this.indexStore = indexStore;
        this.indexShardDao = indexShardDao;
        this.indexShardWriterCache = indexShardWriterCache;
        this.nodeInfo = nodeInfo;
        this.executor = executor;
        this.taskContextFactory = taskContextFactory;
        this.securityContext = securityContext;
        this.pathCreator = pathCreator;
        this.executorProvider = executorProvider;
        this.indexShardResponsibility = indexShardResponsibility;
        this.indexVolumeDao = indexVolumeDao;
        this.activeShardsCacheProvider = activeShardsCacheProvider;
    }

    // Finds the shards this node looks after: the ones it owns on local volumes, and its share of the ones
    // on shared volumes, which belong to no node. See IndexShardResponsibility.
    private List<IndexShard> findShardsToLookAfter(final Set<IndexShardStatus> statuses) {
        final Map<Long, IndexShard> shards = new LinkedHashMap<>();

        final FindIndexShardCriteria ownCriteria = FindIndexShardCriteria.matchAll();
        ownCriteria.getNodeNameSet().add(nodeInfo.getThisNodeName());
        // An empty set of statuses means shards of any status.
        if (!statuses.isEmpty()) {
            ownCriteria.getIndexShardStatusSet().addAll(statuses);
        }
        indexShardDao.find(ownCriteria).getValues().forEach(shard -> shards.put(shard.getId(), shard));

        final List<Integer> sharedVolumeIds = indexVolumeDao.getAll()
                .stream()
                .filter(IndexVolume::isShared)
                .map(IndexVolume::getId)
                .toList();
        if (!sharedVolumeIds.isEmpty()) {
            final FindIndexShardCriteria sharedCriteria = FindIndexShardCriteria.matchAll();
            sharedCriteria.getVolumeIdSet().addAll(sharedVolumeIds);
            if (!statuses.isEmpty()) {
                sharedCriteria.getIndexShardStatusSet().addAll(statuses);
            }
            indexShardDao.find(sharedCriteria).getValues().forEach(shard -> shards.put(shard.getId(), shard));
        }

        final Predicate<IndexShard> isResponsible = indexShardResponsibility.createTest();
        return shards.values()
                .stream()
                .filter(isResponsible)
                .toList();
    }

    /**
     * Delete anything that has been marked to delete
     */
    public void deleteFromDisk() {
        LOGGER.debug("deleteFromDisk()");
        securityContext.secure(AppPermission.MANAGE_INDEX_SHARDS_PERMISSION, () -> {
            if (deletingShards.compareAndSet(false, true)) {
                try {
                    final List<IndexShard> shards = findShardsToLookAfter(Set.of(IndexShardStatus.DELETED));
                    if (NullSafe.hasItems(shards)) {
                        deleteShardsFromDisk(indexShardWriterCache, ResultPage.createUnboundedList(shards));
                    } else {
                        LOGGER.debug("No matching shards to delete");
                    }
                } catch (final RuntimeException e) {
                    LOGGER.error(e::getMessage, e);
                } finally {
                    deletingShards.set(false);
                }
            } else {
                LOGGER.debug("Another thread is deleting shards, we will just drop out quietly");
            }
        });
    }

    private void deleteShardsFromDisk(final IndexShardWriterCache indexShardWriterCache,
                                      final ResultPage<IndexShard> shards) {
        LOGGER.debug(() -> LogUtil.message("deleteShardsFromDisk() - shard count: {}", NullSafe.size(shards)));
        final Runnable runnable = taskContextFactory.context(
                "Delete Logically Deleted Shards",
                TerminateHandlerFactory.NOOP_FACTORY,
                taskContext -> {
                    try {
                        taskContext.info(() -> LogUtil.message("Deleting {} Logically Deleted Shard{}...",
                                shards.size(), StringUtil.pluralSuffix(shards.size())));

                        LOGGER.logDurationIfDebugEnabled(() -> {
                            final Iterator<IndexShard> iter = shards.getValues().iterator();
                            while (!Thread.currentThread().isInterrupted() && iter.hasNext()) {
                                final IndexShard shard = iter.next();
                                try {
                                    // Not only an open writer: one closing may still be committing to the
                                    // files.
                                    if (indexShardWriterCache.hasWriter(shard.getId())) {
                                        LOGGER.debug(() ->
                                                "deleteShardsFromDisk() - Unable to delete index " +
                                                "shard " + shard.getId() + " as it is currently " +
                                                "in use");
                                    } else {
                                        deleteFromDisk(shard);
                                    }
                                } catch (final RuntimeException e) {
                                    LOGGER.error(e::getMessage, e);
                                }
                            }
                        }, "deleteShardsFromDisk()");
                    } finally {
                        deletingShards.set(false);
                    }
                });

        // In tests, we don't have a task manager.
        NullSafe.consumeOr(
                executor,
                ex -> ex.execute(runnable),
                runnable);
    }

    private void deleteFromDisk(final IndexShard shard) {
        try {
            // A shard on a shared volume may still be open on another node, which this node's writer cache
            // knows nothing of. Its files must stay until that node has closed it and given up the lease.
            // Once it has, the shard can't be opened again as it is marked as deleted.
            if (indexShardDao != null
                && NullSafe.test(shard.getVolume(), IndexVolume::isShared)
                && indexShardDao.isLeased(shard.getId())) {
                LOGGER.debug(() -> LogUtil.message(
                        "deleteFromDisk() - Unable to delete index shard {} as a node holds a lease on it",
                        shard.getId()));
                return;
            }
            // Find the index shard dir.
            final Path dir = IndexShardUtil.getIndexPath(shard, pathCreator);
            LOGGER.debug(() -> LogUtil.message("deleteFromDisk() - shard ID: {}, dir: '{}'",
                    shard.getId(), LogUtil.path(dir)));

            // See if there are any files in the directory.
            if (!Files.isDirectory(dir) || FileUtil.deleteDir(dir)) {
                // The directory either doesn't exist or we have
                // successfully deleted it so delete this index
                // shard from the database.
                if (indexShardDao != null) {
                    indexShardDao.delete(shard.getId());
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
        }
    }

    public Long performAction(final FindIndexShardCriteria criteria, final IndexShardAction action) {
        return securityContext.secureResult(AppPermission.MANAGE_INDEX_SHARDS_PERMISSION, () -> {
            final ResultPage<IndexShard> shards = indexShardDao.find(criteria);

            // Only perform actions on shards this node looks after, i.e. the ones it owns on local volumes
            // and its share of the ones on shared volumes.
            final List<IndexShard> ownedShards = shards
                    .stream()
                    .filter(indexShardResponsibility.createTest())
                    .toList();
            return performAction(ownedShards, action);
        });
    }

    private long performAction(final List<IndexShard> ownedShards, final IndexShardAction action) {
        final AtomicLong shardCount = new AtomicLong();
        if (NullSafe.hasItems(ownedShards)) {
            taskContextFactory.context(
                    "Index Shard Manager",
                    TerminateHandlerFactory.NOOP_FACTORY,
                    parentTaskContext -> {
                        parentTaskContext.info(() -> action.getActivity() + " index shards");

                        // Create an atomic integer to count the number of index shard writers yet to complete the
                        // specified action.
                        final AtomicInteger remaining = new AtomicInteger(ownedShards.size());
                        final AtomicInteger errorCount = new AtomicInteger();

                        // Create a scheduled executor for us to continually log index shard writer action progress.
                        try (final ScheduledExecutorService scheduledLoggingExecutor =
                                Executors.newSingleThreadScheduledExecutor()) {
                            // Start logging action progress.
                            scheduledLoggingExecutor.scheduleAtFixedRate(
                                    () -> LOGGER.info(() -> LogUtil.message(
                                            "Waiting for {} index shards to {}", remaining.get(), action.getName())),
                                    10,
                                    10,
                                    TimeUnit.SECONDS);

                            // Perform action on all the index shard writers in parallel.
                            final Executor executor = executorProvider.get();
                            final CompletableFuture<?>[] futures = ownedShards.stream()
                                    .takeWhile(TaskUtil.createTaskTerminatedCheck(parentTaskContext, LOGGER))
                                    .map(shard -> {
                                        // We use a child tak context here to create child messages in the
                                        // UI but also to ensure the task is performed in the context of the parent
                                        // user.
                                        final Runnable runnable = taskContextFactory.childContext(
                                                parentTaskContext,
                                                "Index Shard Manager",
                                                TerminateHandlerFactory.NOOP_FACTORY,
                                                taskContext -> {
                                                    taskContext.info(() ->
                                                            action.getActivity() + " index shard: " + shard.getId());
                                                    switch (action) {
                                                        case FLUSH -> flush(shard);
                                                        case DELETE -> delete(shard);
                                                    }
                                                });

                                        return CompletableFuture.runAsync(runnable, executor)
                                                .handle((ignored, e) -> {
                                                    // This handle method is called for success or failure
                                                    // Log and swallow the error
                                                    ThreadUtil.consumeCompletionException(e, cause ->
                                                            LOGGER.error("Error performing {} on shard {} - {}",
                                                                    action,
                                                                    shard.getId(),
                                                                    LogUtil.exceptionMessage(cause), cause));
                                                    remaining.getAndDecrement();
                                                    if (e != null) {
                                                        errorCount.incrementAndGet();
                                                    } else {
                                                        shardCount.incrementAndGet();
                                                    }
                                                    return null; // runnable, so no return
                                                });
                                    }).toArray(CompletableFuture[]::new);

                            // Wait for all tasks to complete.
                            CompletableFuture.allOf(futures)
                                    .join();

                            // Shut down the progress logging executor.
                            scheduledLoggingExecutor.shutdown();
                        }

                        LOGGER.info(() -> LogUtil.message("Finished {} {} index shards, error count: {}",
                                action.getActivity().toLowerCase(), shardCount, errorCount));
                    }).run();
        }
        return shardCount.get();
    }

    private void flush(final IndexShard indexShard) {
        LOGGER.debug("flush() - indexShard: {}", indexShard);
        if (!indexShardWriterCache.flush(indexShard.getId())) {
            // Counted as an error, so the user is not told that it was flushed.
            throw new IndexException("Unable to flush index shard " + indexShard.getId()
                                     + " as its commit failed or had not finished within flushTimeout");
        }
    }

    private void delete(final IndexShard indexShard) {
        LOGGER.debug("delete() - indexShard: {}", indexShard);
        final DocRef indexDocRef = DocRef
                .builder()
                .type(LuceneIndexDoc.TYPE)
                .uuid(indexShard.getIndexUuid())
                .build();
        if (!securityContext.hasDocumentPermission(indexDocRef,
                DocumentPermission.DELETE)) {
            throw new PermissionException(
                    securityContext.getUserRef(),
                    "You do not have permission to delete index shard");
        } else if (!deleteAndChooseAgain(indexShard)) {
            // Counted as an error, so the user is not told that it was deleted. Retention tries again itself.
            throw new IndexException("Unable to delete index shard " + indexShard.getId()
                                     + " as another node is writing to it, or it no longer exists");
        }
    }

    // Deletes a shard, and has its partition's shards chosen again, so that e.g. a partition at its cap, whose
    // CORRUPT shards an operator deletes, can make a shard at once (D6). Other nodes see the delete at their
    // next refresh.
    private boolean deleteAndChooseAgain(final IndexShard indexShard) {
        final boolean deleted = indexShardWriterCache.delete(indexShard.getId());
        if (deleted) {
            activeShardsCacheProvider.get().chooseAgain(indexShard.getIndexUuid(), indexShard.getPartition());
        }
        return deleted;
    }

    public void checkRetention() {
        taskContextFactory.current().info(() -> "Checking index shard retention");
        securityContext.secure(AppPermission.MANAGE_INDEX_SHARDS_PERMISSION, () -> {
            for (final IndexShard shard : findShardsToLookAfter(Set.of())) {
                checkRetention(shard);
            }
        });
    }

    private void checkRetention(final IndexShard shard) {
        try {
            // Delete this shard if it is older than the retention age.
            final LuceneIndexDoc index = indexStore.readDocument(
                    new DocRef(LuceneIndexDoc.TYPE, shard.getIndexUuid()));
            if (index == null) {
                // If there is no associated index then delete the shard.
                deleteAndChooseAgain(shard);
            } else {
                final Integer retentionDayAge = index.getRetentionDayAge();
                final Long partitionToTime = shard.getPartitionToTime();
                if (retentionDayAge != null
                    && partitionToTime != null
                    && !IndexShardStatus.DELETED.equals(shard.getStatus())) {
                    // See if this index shard is older than the index retention
                    // period.
                    final long retentionTime = ZonedDateTime.now(ZoneOffset.UTC)
                            .minusDays(retentionDayAge)
                            .toInstant()
                            .toEpochMilli();

                    if (partitionToTime < retentionTime) {
                        deleteAndChooseAgain(shard);
                    }
                }
            }
        } catch (final DocumentNotFoundException e) {
            // If there is no associated index then delete the shard.
            deleteAndChooseAgain(shard);

        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
        }
    }


    // --------------------------------------------------------------------------------


    public enum IndexShardAction {
        FLUSH("flush", "Flushing"),
        DELETE("delete", "Deleting");

        private final String name;
        private final String activity;

        IndexShardAction(final String name, final String activity) {
            this.name = name;
            this.activity = activity;
        }

        /**
         * @return "flush" or "Deleting"
         */
        public String getName() {
            return name;
        }

        /**
         * @return "Flushing" or "Deleting"
         */
        public String getActivity() {
            return activity;
        }
    }
}
