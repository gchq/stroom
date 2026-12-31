/*
 * Copyright 2018 Crown Copyright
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


import stroom.data.store.api.DataException;
import stroom.data.store.api.Source;
import stroom.data.store.api.Target;
import stroom.data.store.impl.fs.PhysicalDeleteExecutor.Progress;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.data.store.impl.fs.shared.ValidationResult;
import stroom.data.store.impl.fs.standard.FsFileDeleter;
import stroom.data.store.impl.fs.standard.FsPathHelper;
import stroom.data.store.impl.fs.standard.FsSource;
import stroom.data.store.impl.fs.standard.FsTarget;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Meta;
import stroom.meta.shared.SimpleMeta;
import stroom.task.api.TaskContext;
import stroom.util.collections.CollectionUtil;
import stroom.util.io.FileUtil;
import stroom.util.io.PathCreator;
import stroom.util.logging.DurationTimer;
import stroom.util.logging.DurationTimer.IterationTimer;
import stroom.util.logging.DurationTimer.TimedResult;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

// TODO - On master, move this class to stroom.data.store.impl.fs.standard

/**
 * A file system stream store.
 * Stores streams in the stream store indexed by some metadata.
 */
@Singleton
class FsStreamStore implements StreamStore {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FsStreamStore.class);
    private static final String TEMP_FILE_PREFIX = "stroomFsVolVal";

    private final FsPathHelper fileSystemStreamPathHelper;
    private final MetaService metaService;
    private final DataVolumeServiceImpl dataVolumeService;
    // Provider to avoid a circular ref in Guice bindings
    private final Provider<FsVolumeService> fsVolumeServiceProvider;
    private final PathCreator pathCreator;
    private final FsFileDeleter fsFileDeleter;
    private final FsOrphanFileFinder fsOrphanFileFinder;
    private final Provider<DataStoreServiceConfig> dataStoreServiceConfigProvider;
    private final ScheduledExecutorService cleanUpExecutorService = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean hasShutdown = new AtomicBoolean(false);

    @Inject
    FsStreamStore(final FsPathHelper fileSystemStreamPathHelper,
                  final MetaService metaService,
                  final DataVolumeServiceImpl dataVolumeService,
                  final Provider<FsVolumeService> fsVolumeServiceProvider,
                  final PathCreator pathCreator,
                  final FsFileDeleter fsFileDeleter,
                  final FsOrphanFileFinder fsOrphanFileFinder,
                  final Provider<DataStoreServiceConfig> dataStoreServiceConfigProvider) {

        this.fileSystemStreamPathHelper = fileSystemStreamPathHelper;
        this.metaService = metaService;
        this.dataVolumeService = dataVolumeService;
        this.fsVolumeServiceProvider = fsVolumeServiceProvider;
        this.pathCreator = pathCreator;
        this.fsFileDeleter = fsFileDeleter;
        this.fsOrphanFileFinder = fsOrphanFileFinder;
        this.dataStoreServiceConfigProvider = dataStoreServiceConfigProvider;
    }


//    private @NonNull Target createFsTarget(final DataVolume dataVolume, final Meta meta) {
//        final Path volumePath = pathCreator.toAppPath(dataVolume.volume().getPath());
//        final FsTarget fsTarget = FsTarget.create(
//                metaService,
//                fileSystemStreamPathHelper,
//                meta,
//                volumePath);
//        // Force Creation of the files
//        fsTarget.getOutputStream();
//        return fsTarget;
//    }

//    @Override
//    public void logicallyDeleteTarget(final Target target) {
//        LOGGER.debug(() -> LogUtil.message("deleteTarget() - target: {}", LogUtil.typedValue(target)));
//        // Make sure the stream is closed.
//        try {
//            target.logicallyDelete();
//        } catch (final RuntimeException e) {
//            LOGGER.error(() -> "Unable to delete stream target! " + e.getMessage(), e);
//        }
//    }

//    /**
//     * <p>
//     * Open a existing stream source.
//     * </p>
//     *
//     * @param streamId  The stream id to open a stream source for.
//     * @param anyStatus Used to specify if this method will return stream sources that
//     *                  are logically deleted or locked. If false only unlocked stream
//     *                  sources will be returned, null otherwise.
//     * @return The loaded stream source if it exists (has not been physically
//     * deleted) else null. Also returns null if one exists but is
//     * logically deleted or locked unless <code>anyStatus</code> is
//     * true.
//     * @throws DataException Could be thrown if no volume
//     */
//    @Override
//    public Source openSource(final long streamId, final boolean anyStatus) throws DataException {
//        try {
//            LOGGER.debug("openSource() - streamId: {}", streamId);
//
//            final Meta meta = metaService.getMeta(streamId, anyStatus);
//            if (meta == null) {
//                if (anyStatus) {
//                    throw new DataException("Unable to find meta data for id=" + streamId + " with any status");
//                } else {
//                    throw new DataException("Unable to find meta data for id=" + streamId + " with valid status");
//                }
//            }
//
//            final DataVolume dataVolume = dataVolumeService.findDataVolume(meta.getId());
//            if (dataVolume == null) {
//                throw new DataException("Unable to find any volume for " + meta);
//            }
//
//            final FsVolume volume = dataVolume.volume();
//            final FsVolumeType volumeType = volume.getVolumeType();
//            final Source source = switch (volumeType) {
//                case STANDARD -> {
//                    final Path volumePath = pathCreator.toAppPath(dataVolume.volume().getPath());
//                    yield FsSource.create(fileSystemStreamPathHelper, meta, volumePath, meta.getTypeName());
//                }
//                case S3_V1 -> s3Store.getSource(dataVolume, meta);
//                case S3_V2 -> s3ZstdStore.getSource(dataVolume, meta);
//                case null -> throw new UnsupportedOperationException("Null volume type for metaId: " + meta.getId());
//            };
//            LOGGER.debug(() -> LogUtil.message("openSource() - returning target: {}, volumeId: {}, meta: {}",
//                    source.getClass(), dataVolume.volume().getId(), meta));
//            return source;
//        } catch (final DataException e) {
//            LOGGER.debug(e::getMessage, e);
//            throw e;
//        }
//    }

    @Override
    public Target openTarget(final Meta meta, final DataVolume dataVolume) throws DataException {
        final Path volumePath = pathCreator.toAppPath(dataVolume.volume().getPath());
        final FsTarget fsTarget = FsTarget.create(
                metaService,
                fileSystemStreamPathHelper,
                meta,
                volumePath,
                dataStoreServiceConfigProvider.get().getFsyncMode());
        // Force Creation of the files
        fsTarget.getOutputStream();
        return fsTarget;
    }

//    @Override
//    public void physicallyDelete(final Collection<DataVolume> dataVolumes) {
//        // TODO Refactor code from PhysicalDeleteExecutor
//        throw new UnsupportedOperationException("TODO");
//    }

    @Override
    public PhysicalDeleteOutcome physicallyDelete(final SimpleMeta simpleMeta,
                                                  final DataVolume dataVolume,
                                                  final Progress progress) {
        Objects.requireNonNull(simpleMeta);
        Objects.requireNonNull(dataVolume);
        if (FsVolumeType.STANDARD != dataVolume.getVolumeType()) {
            throw new IllegalArgumentException("Volume type must be " + FsVolumeType.STANDARD);
        }

        final Path volumePath = pathCreator.toAppPath(dataVolume.volume().getPath());
        final Path file = fileSystemStreamPathHelper.getRootPath(
                volumePath,
                simpleMeta,
                simpleMeta.getTypeName());
        final Path dir = file.getParent();
        String baseName = file.getFileName().toString();
        baseName = baseName.substring(0, baseName.indexOf("."));

        final boolean isSuccessful;
        if (Files.isDirectory(dir)) {
            isSuccessful = fsFileDeleter.deleteFilesByBaseName(
                    simpleMeta.getId(),
                    dir,
                    baseName,
                    progress::addFileDeletes);
        } else {
            isSuccessful = true;
            LOGGER.warn(() -> LogUtil.message(
                    "{} - Directory '{}' does not exist for meta {}",
                    PhysicalDeleteExecutor.TASK_NAME, FileUtil.getCanonicalPath(dir), simpleMeta));
        }

        return new FsPhysicalDeleteOutcome(
                simpleMeta,
                dataVolume,
                isSuccessful,
                volumePath,
                dir);
    }

    /// Finds orphan files in the standard filesystem volume.
    @Override
    public void findOrphanFiles(final FsVolume volume,
                                final Consumer<Path> orphanConsumer,
                                final Instant oldestFileTime,
                                final TaskContext taskContext) {
        fsOrphanFileFinder.findOrphanFiles(volume, orphanConsumer, oldestFileTime, taskContext);
    }

    @Override
    public void clean(final List<PhysicalDeleteOutcome> ignoredPhysicalDeleteOutcomes,
                      final Instant deleteThreshold,
                      final Progress progress) {

        final List<PhysicalDeleteOutcome> successfulOutcomes = NullSafe.stream(ignoredPhysicalDeleteOutcomes)
                .filter(PhysicalDeleteOutcome::wasSuccessful)
                .toList();

        final AtomicLong deleteCount = new AtomicLong();
        successfulOutcomes.stream()
                .filter(outcome -> outcome instanceof FsPhysicalDeleteOutcome)
                .map(outcome -> (FsPhysicalDeleteOutcome) outcome)
                .forEach(outcome ->
                        fsFileDeleter.tryDeleteDir(
                                outcome.rootDir,
                                outcome.dir,
                                deleteThreshold.toEpochMilli(),
                                count -> {
                                    deleteCount.addAndGet(count);
                                    progress.addDirDeletes(count);
                                }));

        LOGGER.debug(() -> LogUtil.message(
                "{} - Deleted {} empty directories for {} meta IDs",
                PhysicalDeleteExecutor.TASK_NAME, deleteCount, successfulOutcomes.size()));
    }

    @Override
    public void findOrphanMeta(final List<DataVolume> dataVolumes,
                               final BiConsumer<SimpleMeta, String> orphanConsumer,
                               final OrphanMetaFinderProgress progress,
                               final TaskContext taskContext) {
        final Set<Long> metaIds = dataVolumes.stream()
                .map(DataVolume::metaId)
                .collect(Collectors.toCollection(() -> new HashSet<>(dataVolumes.size())));

        final Set<SimpleMeta> metaSet = LOGGER.logDurationIfDebugEnabled(() ->
                        metaService.getSimpleMetas(metaIds),
                set -> LogUtil.message("Found {} meta records", set.size()));

        final Long2ObjectMap<SimpleMeta> idToMetaMap = CollectionUtil.mapByUniqueId(SimpleMeta::getId, metaSet);

        final Map<String, Map<Path, Set<Path>>> localDirListingMap = new HashMap<>();
        final IterationTimer getRootPathIterationTimer = DurationTimer.newIterationTimer();
        for (final DataVolume dataVolume : dataVolumes) {
            if (!isTerminated(taskContext)) {
                final long metaId = dataVolume.metaId();
                final SimpleMeta meta = idToMetaMap.get(metaId);
                Objects.requireNonNull(meta, "Meta not found for data volume: " + dataVolume);
                final String streamTypeName = meta.getTypeName();
                final Path volumePath = pathCreator.toAppPath(dataVolume.volume().getPath());
                final TimedResult<Path> rootFileResult = getRootPathIterationTimer.measureIf(
                        LOGGER.isDebugEnabled(),
                        () -> fileSystemStreamPathHelper.getRootPath(
                                volumePath,
                                meta,
                                streamTypeName));

                final Path rootFile = rootFileResult.getResult();
                final Map<Path, Set<Path>> parentPathToRootFilesMap = localDirListingMap.computeIfAbsent(
                        streamTypeName, ignored -> new HashMap<>(1_000));
                final Path parent = rootFile.getParent();
                if (parent != null) {
                    final Set<Path> rootFilePaths = parentPathToRootFilesMap.computeIfAbsent(
                            parent, parent2 -> progress.getCachedRootFiles(streamTypeName, parent2)
                                    .orElseGet(() -> {
                                        progress.recordCacheMiss();
                                        final TimedResult<Set<Path>> rootFilesResult =
                                                DurationTimer.measureIf(
                                                        LOGGER.isDebugEnabled(),
                                                        () -> fileSystemStreamPathHelper.findRootStreamFiles(
                                                                streamTypeName, parent));
                                        if (LOGGER.isDebugEnabled()) {
                                            progress.recordFileListDuration(rootFilesResult.getDuration());
                                        }
                                        return rootFilesResult.getResult();
                                    }));

                    if (!rootFilePaths.contains(rootFile)) {
                        LOGGER.trace("rootFilePath '{}' not found in parent '{}'", rootFile, parent);
                        progress.foundOrphan();
                        progress.log();
                        orphanConsumer.accept(meta, "Missing root path " + rootFile);
                    }
                } else {
                    LOGGER.error("Root stream file '{}' for meta ID {} has no parent", rootFile, metaId);
                }

                LOGGER.debug("getRootPath timings: {}", getRootPathIterationTimer);

                // Finished our batch so update the passed in map to match what we found on this run.
                // Can't hold for every batch as the number of paths involved is vast.
                // At most, we are holding two batches worth in the hope that parent paths from the prev
                // batch are useful in the next.
                progress.updateCachedRootFiles(localDirListingMap);

                progress.setId(metaId);
            }
        }
    }

    @Override
    public Source openSource(final Meta meta, final DataVolume dataVolume) throws DataException {
        final Path volumePath = pathCreator.toAppPath(dataVolume.volume().getPath());
        final FsSource fsSource = FsSource.create(fileSystemStreamPathHelper, meta, volumePath, meta.getTypeName());
        LOGGER.debug("openSource() - meta: {}, dataVolume: {}, fsSource: {}", meta, dataVolume, fsSource);
        return fsSource;
    }

    @Override
    public FsVolumeType getVolumeType() {
        return FsVolumeType.STANDARD;
    }

    private static void logBatchToDebug(final List<SimpleMeta> metaList) {
        LOGGER.debug("Metas in batch: {}, IDs: {} => {}",
                metaList.size(),
                metaList.stream()
                        .mapToLong(SimpleMeta::getId)
                        .min()
                        .orElse(-1),
                metaList.stream()
                        .mapToLong(SimpleMeta::getId)
                        .max()
                        .orElse(-1));
    }

    private boolean isTerminated(final TaskContext taskContext) {
        return Thread.currentThread().isInterrupted() || taskContext.isTerminated();
    }

    @Override
    public ValidationResult validateVolume(final FsVolume volume,
                                           final List<FsVolume> otherVolumesInGroup,
                                           final List<FsVolume> allOtherVolumes) {
        Objects.requireNonNull(volume);
        ValidationResult validationResult = ValidationResult.ok();

        validationResult = validationResult.errorIfNot(
                "S3 Configuration is not supported for this volume type",
                () -> NullSafe.isBlankString(volume.getS3ClientConfigData()));

        if (validationResult.isOk()) {
            if (NullSafe.isBlankString(volume, FsVolume::getPath)) {
                validationResult = ValidationResult.error("You must provide a path for the volume.");
            } else {
                final FsVolumeService volumeService = fsVolumeServiceProvider.get();
                final String existingPath = NullSafe.get(
                        volume.getId(),
                        volumeService::fetch,
                        FsVolume::getPath);
                final boolean hasPathChanged = !Objects.equals(existingPath, volume.getPath());
                if (hasPathChanged) {
                    validationResult = validateForDupPath(volume, otherVolumesInGroup);

                    if (validationResult.isOk()) {
                        validationResult = validateVolumePath(volume);
                    }
                }
            }
        }
        return validationResult;
    }

    public ValidationResult validateForDupPath(final FsVolume volume,
                                               final List<FsVolume> otherVolumesInGroup) {
        final Path absPath = getAbsVolumePath(volume);
        // We need to get all, so we can make all the db one's absolute in the same was as our one
        final boolean foundDup = NullSafe.stream(otherVolumesInGroup)
                .anyMatch(dbVol ->
                        Objects.equals(getAbsVolumePath(dbVol), absPath));
        if (foundDup) {
            return ValidationResult.error(LogUtil.message(
                    "Another volume already exists in this group with path '{}'", absPath));
        } else {
            return ValidationResult.ok();
        }
    }

    public ValidationResult validateVolumePath(final FsVolume volume) {
        final Path absPath = getAbsVolumePath(volume);
        LOGGER.debug("path: {}", absPath);

        if (!Files.exists(absPath)) {
            try {
                LOGGER.info(() -> LogUtil.message("Creating volume in {}", absPath));
                Files.createDirectories(absPath);
            } catch (final IOException e) {
                final String msg;
                if (absPath.toString().equals(e.getMessage())) {
                    // Some java IO exceptions just have the path as the message, helpful.
                    msg = e.getClass().getSimpleName();
                } else {
                    msg = e.getMessage();
                }
                return ValidationResult.error(LogUtil.message(
                        "Error creating volume path '{}': {}",
                        absPath,
                        msg));
            }
        } else if (!Files.isDirectory(absPath)) {
            return ValidationResult.error(LogUtil.message(
                    "Error creating volume path '{}': The path exists but is not a directory.",
                    absPath));
        } else {
            // The validation step creates a temp file to test access, so need to ignore that
            final long count = FileUtil.count(absPath, filePath ->
                    filePath.getFileName().toString().startsWith(TEMP_FILE_PREFIX));
            if (count > 0) {
                throw new RuntimeException(
                        "Attempt to create volume in a directory that is not empty: " + absPath);
            }
        }

        // Can't seem to find a good way of checking if we have write perms on the dir so create a file
        // then delete it, after a small delay
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile(absPath, TEMP_FILE_PREFIX, null);


        } catch (final IOException e) {
            return ValidationResult.error(LogUtil.message(
                    "Error creating test file in directory {}. " +
                    "Does Stroom have the right permissions on this directory? " +
                    "Error message: {} {}",
                    absPath,
                    e.getClass().getSimpleName(),
                    e.getMessage()));
        } finally {
            if (tempFile != null) {
                try {
                    // Try a sync delete first
                    Files.deleteIfExists(tempFile);
                } catch (final IOException e) {
                    LOGGER.debug("Error deleting tempFile {}", tempFile, e);
                    // Wait a few secs before we delete the file in case some file systems prevent deletion
                    // immediately after creation
                    final Path finalTempFile = tempFile;
                    cleanUpExecutorService.schedule(() -> {
                        LOGGER.debug("About to delete file {}", finalTempFile);
                        try {
                            Files.deleteIfExists(finalTempFile);
                        } catch (final IOException e2) {
                            LOGGER.error("Unable to delete temporary file {}", finalTempFile, e2);
                        }
                    }, 10, TimeUnit.SECONDS);
                }
            }
        }

        return ValidationResult.ok();
    }

    /// Shutdown and clean up executor service
    void shutdown() {
        if (!hasShutdown.getAndSet(true)) {
            cleanUpExecutorService.shutdown();
            cleanUpExecutorService.close();
        }
    }

    private Path getAbsVolumePath(final FsVolume volume) {
        return pathCreator.toAppPath(volume.getPath());
    }


    // --------------------------------------------------------------------------------


    record FsPhysicalDeleteOutcome(SimpleMeta simpleMeta,
                                   DataVolume dataVolume,
                                   boolean wasSuccessful,
                                   Path rootDir,
                                   Path dir) implements PhysicalDeleteOutcome {

        FsPhysicalDeleteOutcome {
            Objects.requireNonNull(simpleMeta);
            Objects.requireNonNull(dataVolume);
            Objects.requireNonNull(rootDir);
            Objects.requireNonNull(dir);
        }

        @Override
        public boolean wasSuccessful() {
            return wasSuccessful;
        }

        @Override
        public DataVolume dataVolume() {
            return dataVolume;
        }

        @Override
        public SimpleMeta simpleMeta() {
            return simpleMeta;
        }
    }
}
