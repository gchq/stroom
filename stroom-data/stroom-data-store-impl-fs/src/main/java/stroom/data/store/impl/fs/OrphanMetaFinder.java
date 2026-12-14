/*
 * Copyright 2021 Crown Copyright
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

package stroom.data.store.impl.fs;

import stroom.data.store.impl.fs.OrphanMetaFinderExecutor.OrphanMetaConsumer;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.data.store.impl.fs.shared.OrphanMetaTracker;
import stroom.meta.api.MetaService;
import stroom.meta.shared.SimpleMeta;
import stroom.task.api.TaskContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/// Job to scan over all meta records to find ones that are missing their associated data files.
/// Keeps track of where it has got to using a DB table.
class OrphanMetaFinder {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(OrphanMetaFinder.class);

    private final MetaService metaService;
    private final DataVolumeServiceImpl dataVolumeService;
    private final Provider<FsVolumeConfig> fsVolumeConfigProvider;
    private final Map<FsVolumeType, StreamStore> streamStoreMap;

    @Inject
    public OrphanMetaFinder(final MetaService metaService,
                            final DataVolumeServiceImpl dataVolumeService,
                            final Provider<FsVolumeConfig> fsVolumeConfigProvider,
                            final Map<FsVolumeType, StreamStore> streamStoreMap) {
        this.metaService = metaService;
        this.dataVolumeService = dataVolumeService;
        this.fsVolumeConfigProvider = fsVolumeConfigProvider;
        this.streamStoreMap = streamStoreMap;
    }

    /// Loops over all volume types and for each one, scans all associated meta records for
    /// missing data files. If an error occurs during the scan, it is passed to the error consumer
    /// so scanning can continue with the next volume type. At the end of scanning, if an error
    /// has occurred, an exception is thrown.
    ///
    /// @param orphanConsumer Consumer of meta records that are missing their associated data files.
    /// @param errorConsumer  A consumer of errors that occur during the scan. This may be called
    ///                       multiple times, up to once per volume type.
    /// @return
    public OrphanMetaFinderProgress scan(final OrphanMetaConsumer orphanConsumer,
                                         final Consumer<Throwable> errorConsumer,
                                         final TaskContext taskContext) {
        final long maxId = metaService.getMaxId().orElse(0L);
        final int batchSize = fsVolumeConfigProvider.get().getFindOrphanedMetaBatchSize();
        final OrphanMetaFinderProgress progress = new OrphanMetaFinderProgress(
                taskContext,
                maxId,
                batchSize);

        // Process vol types in consistent order
        final List<OrphanMetaTracker> trackers = dataVolumeService.getOrphanedMetaTrackerValues()
                .stream()
                .sorted(Comparator.comparingInt(tracker -> tracker.volumeType().getId()))
                .toList();

        // Scan each volume type in turn.
        final List<FsVolumeType> failedTypes = new ArrayList<>(FsVolumeType.values().length);
        for (final OrphanMetaTracker tracker : trackers) {
            if (isTerminated(taskContext)) {
                break;
            }

            // Progress is used for all types, so reset the position info before each type
            progress.resetIds();

            final FsVolumeType volumeType = tracker.volumeType();
            LOGGER.info("{} - Starting scan of volume type {} from id: {}",
                    OrphanMetaFinderExecutor.TASK_NAME,
                    volumeType.name(),
                    tracker.minId());
            try {
                scanVolumeType(orphanConsumer, taskContext, tracker, maxId, batchSize, progress);
                LOGGER.info("{} - Completed scan of volume type {}",
                        OrphanMetaFinderExecutor.TASK_NAME,
                        volumeType.name());
            } catch (final Exception e) {
                final String msg = LogUtil.message(
                        "Error scanning volume type {} for metas with missing data - {}",
                        volumeType.name(),
                        LogUtil.exceptionMessage(e));
                LOGGER.error(msg, e);
                // Swallow the error so a failure with one volume type doesn't stop the scan
                errorConsumer.accept(new RuntimeException(msg, e));
                failedTypes.add(volumeType);
            }
            LOGGER.debug(LogUtil.message("Total file list duration: {}, avg: {}",
                    progress.getTotalFileListDuration(),
                    progress.getAverageFileListDuration()));
        }

        if (!failedTypes.isEmpty()) {
            throw new RuntimeException("Failed to scan volume types: " + failedTypes);
        }

        return progress;
    }

    private void scanVolumeType(final OrphanMetaConsumer orphanConsumer,
                                final TaskContext taskContext,
                                final OrphanMetaTracker tracker,
                                final long maxId,
                                final int batchSize,
                                final OrphanMetaFinderProgress progress) {
        final FsVolumeType volumeType = tracker.volumeType();
        final StreamStore streamStore = getStreamStore(volumeType);
        long minId = tracker.minId();
        LOGGER.info("Starting orphaned meta finder scan for volume type {} with min ID {}, " +
                    "max ID {}, batch size {}",
                volumeType, minId, maxId, batchSize);
        progress.setMinId(minId);
        progress.log();

        final BiConsumer<SimpleMeta, String> consumer = orphanConsumer.asBiConsumer(tracker.volumeType());

        while (minId != -1 && !isTerminated(taskContext)) {
            minId = findOrphanMeta(minId, maxId, consumer, progress, taskContext, volumeType, streamStore);
        }

        if (isTerminated(taskContext)) {
            LOGGER.info(() -> LogUtil.message(
                    "Aborted orphaned meta finder scan for volume type {} at meta ID {}, " +
                    "max ID {}, batch size {}, progress.id {}",
                    volumeType, progress.getId(), maxId, batchSize, progress.getId()));
        } else {
            LOGGER.info("Stopped orphaned meta finder scan for volume type {} with min ID {}, " +
                        "max ID {}, batch size {}, progress.id {}",
                    volumeType, minId, maxId, batchSize, progress.getId());
        }
    }


    private long findOrphanMeta(final long minId,
                                final long maxId,
                                final BiConsumer<SimpleMeta, String> orphanConsumer,
                                final OrphanMetaFinderProgress progress,
                                final TaskContext taskContext,
                                final FsVolumeType volumeType,
                                final StreamStore streamStore) {

        // Get an ordered batch of data volumes, i.e. metas for our vol type
        final List<DataVolume> dataVolumesBatch = LOGGER.logDurationIfDebugEnabled(() ->
                        dataVolumeService.findBatch(minId, maxId, volumeType, progress.getBatchSize()),
                list -> LogUtil.message("Found {} data volume records, minId: {}, maxId: {}",
                        list.size(), minId, maxId));

        final long result;
        if (NullSafe.hasItems(dataVolumesBatch)) {
            streamStore.findOrphanMeta(dataVolumesBatch, orphanConsumer, progress, taskContext);

            if (progress.getId() == -1 || progress.getId() >= maxId) {
                dataVolumeService.updateOrphanedMetaTracker(volumeType, 0);
                result = -1;
            } else {
                final long nextMinId = progress.getId() + 1;
                dataVolumeService.updateOrphanedMetaTracker(volumeType, nextMinId);
                result = nextMinId;
            }
        } else {
            dataVolumeService.updateOrphanedMetaTracker(volumeType, 0);
            result = -1;
        }

        if (result == -1 && progress.getId() != -1) {
            LOGGER.info("Completed orphaned meta finder scan for volume type {} at ID {}",
                    volumeType, progress.getId());
        }
        return result;
    }

    private StreamStore getStreamStore(final FsVolumeType volumeType) {
        Objects.requireNonNull(volumeType, "FsVolumeType must not be null");
        final StreamStore streamStore = streamStoreMap.get(volumeType);
        if (streamStore == null) {
            throw new IllegalArgumentException("No StreamStore for " + volumeType);
        }
        return streamStore;
    }

    private boolean isTerminated(final TaskContext taskContext) {
        return Thread.currentThread().isInterrupted() || taskContext.isTerminated();
    }
}
