/*
 * Copyright 2023 Crown Copyright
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

package stroom.data.store.impl.fs.s3v1;

import stroom.aws.s3.client.S3Util;
import stroom.aws.s3.impl.S3FileExtensions;
import stroom.aws.s3.impl.S3Manager;
import stroom.aws.s3.shared.S3Location;
import stroom.cache.api.TemplateCache;
import stroom.cluster.lock.api.ClusterLockService;
import stroom.data.store.api.DataException;
import stroom.data.store.api.Source;
import stroom.data.store.api.Target;
import stroom.data.store.impl.DataVolumeService;
import stroom.data.store.impl.fs.AbstractS3StreamStore;
import stroom.data.store.impl.fs.FsMetaS3LocationDao;
import stroom.data.store.impl.fs.OrphanMetaFinderProgress;
import stroom.data.store.impl.fs.PhysicalDeleteExecutor.Progress;
import stroom.data.store.impl.fs.PhysicalDeleteOutcome;
import stroom.data.store.impl.fs.S3VolumeClientKeys;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.data.store.impl.fs.shared.S3LocationDataVolume;
import stroom.data.store.impl.fs.shared.ValidationResult;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Meta;
import stroom.meta.shared.SimpleMeta;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.util.io.FileUtil;
import stroom.util.io.TempDirProvider;
import stroom.util.logging.DurationTimer;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.string.CIKey;
import stroom.util.string.StringIdUtil;
import stroom.util.string.TemplateUtil;
import stroom.util.string.TemplateUtil.Template;
import stroom.util.time.TimeBasis;
import stroom.util.zip.ZipUtil;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.NonNull;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

@Singleton
public class S3StreamStore extends AbstractS3StreamStore {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3StreamStore.class);
    static final TimeBasis TIME_BASIS = TimeBasis.META_CREATION_TIME;

    private static final int MAX_CACHED_ITEMS = 10;
    private static final int LOCATION_REPAIR_BATCH_SIZE = 500;
    private static final String LOCATION_REPAIR_LOCK_NAME = "S3StreamStore location repair";
    private static final CIKey FEED_VAR = CIKey.internStaticKey("feed");
    private static final CIKey TYPE_VAR = CIKey.internStaticKey("type");
    private static final CIKey ID_VAR = CIKey.internStaticKey("id");
    private static final CIKey ID_PATH_VAR = CIKey.internStaticKey("idPath");
    private static final CIKey ID_PADDED_VAR = CIKey.internStaticKey("idPadded");

    private final Map<Long, TrackedSource> cacheByMetaId = new ConcurrentHashMap<>();
    private final Set<TrackedSource> evictable = new HashSet<>();
    private final MetaService metaService;
    private final TemplateCache templateCache;
    private final S3VolumeClientKeys s3VolumeClientKeys;
    private final DataVolumeService dataVolumeService;
    private final FsMetaS3LocationDao fsMetaS3LocationDao;
    private final Path tempDir;
    private final ClusterLockService clusterLockService;
    private final TaskContextFactory taskContextFactory;
    private final ExecutorProvider executorProvider;

    @Inject
    S3StreamStore(final TempDirProvider tempDirProvider,
                  final MetaService metaService,
                  final DataVolumeService dataVolumeService,
                  final S3VolumeClientKeys s3VolumeClientKeys,
                  final TemplateCache templateCache,
                  final FsMetaS3LocationDao fsMetaS3LocationDao,
                  final ClusterLockService clusterLockService,
                  final TaskContextFactory taskContextFactory,
                  final ExecutorProvider executorProvider) {
        super(templateCache);
        this.metaService = metaService;
        this.dataVolumeService = dataVolumeService;
        this.s3VolumeClientKeys = s3VolumeClientKeys;
        this.templateCache = templateCache;
        this.fsMetaS3LocationDao = fsMetaS3LocationDao;
        this.clusterLockService = clusterLockService;
        this.taskContextFactory = taskContextFactory;
        this.executorProvider = executorProvider;

        try {
            // TODO should this be in the temp dir?  It could be very big.
            tempDir = tempDirProvider.get().resolve("s3_cache");
            Files.createDirectories(tempDir);
            FileUtil.deleteContents(tempDir);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }

        startS3LocationRepairIfRequired();
    }

    private void startS3LocationRepairIfRequired() {
        // Legacy streams may still exist with no record in the s3Locations table,
        // as <7.14 we used to always derive the s3 bucket/key.
        // Check for any fs_meta_volume records for this vol type
        // that do not have any fs_meta_s3_location records.
        // config have changed then we have no idea where the data is in S3.
        final DurationTimer timer = DurationTimer.start();
        final boolean required = !dataVolumeService
                .findDataVolumesMissingS3Locations(getVolumeType(), 1)
                .isEmpty();
        LOGGER.debug("S3 location repair probe completed in {}", timer);
        if (required) {
            // Run it async as it might take a while
            final Runnable task = taskContextFactory.context(
                    "Repair S3 v1 data volumes with missing locations",
                    taskContext -> clusterLockService.tryLock(
                            LOCATION_REPAIR_LOCK_NAME,
                            () -> repairS3Locations(taskContext)));
            CompletableFuture.runAsync(task, executorProvider.get());
        }
    }

    private void repairS3Locations(final TaskContext taskContext) {
        final DurationTimer timer = DurationTimer.start();
        LOGGER.info("Starting S3 v1 location repair in the background");
        taskContext.info(() -> "Starting S3 v1 location repair");
        int processedCount = 0;
        long minMetaId = 0;
        final Long2ObjectMap<S3Manager> s3ManagerMap = new Long2ObjectOpenHashMap<>();
        try {
            List<DataVolume> dataVolumes;
            do {
                if (isTerminated(taskContext)) {
                    return;
                }
                dataVolumes = dataVolumeService.findDataVolumesMissingS3Locations(
                        FsVolumeType.S3_V1,
                        minMetaId,
                        LOCATION_REPAIR_BATCH_SIZE);
                final List<S3LocationDataVolume> locations = new ArrayList<>();
                for (final DataVolume dataVolume : dataVolumes) {
                    if (isTerminated(taskContext)) {
                        return;
                    }
                    final Meta meta = metaService.getMeta(dataVolume.metaId());
                    final S3Location derivedS3Location = deriveS3Location(dataVolume, meta);
                    final S3Manager s3Manager = s3ManagerMap.computeIfAbsent(
                            dataVolume.getVolumeId(),
                            ignored -> s3VolumeClientKeys.managerFor(dataVolume));

                    if (s3Manager.keyExists(derivedS3Location, null)) {
                        locations.add(new S3LocationDataVolume(dataVolume, derivedS3Location));
                    } else {
                        final String groupName = dataVolume.getVolumeGroupName();
                        final int volumeId = dataVolume.getVolumeId();
                        LOGGER.error("S3 object missing for meta ID {} at presumed location {}, " +
                                     "volume type: {}, volume group name {}, volume ID {}",
                                meta.getId(), derivedS3Location, getVolumeType(), groupName, volumeId);
                    }
                    processedCount++;
                    final int processedCountCopy = processedCount;
                    taskContext.info(() -> "Checked " + processedCountCopy + " S3 v1 locations");
                }
                fsMetaS3LocationDao.createBatch(locations);
                if (!dataVolumes.isEmpty()) {
                    minMetaId = dataVolumes.getLast().metaId();
                }
            } while (!dataVolumes.isEmpty());
        } finally {
            final int processedCountCopy = processedCount;
            LOGGER.info("Finished S3 v1 location repair in {}, checked {} locations", timer, processedCountCopy);
            taskContext.info(() -> "Finished S3 v1 location repair, checked " + processedCountCopy + " locations");
        }
    }

    @NonNull
    private S3Location getS3Location(final SimpleMeta meta,
                                     final DataVolume dataVolume,
                                     final boolean storeLocation) {
        Objects.requireNonNull(meta);
        Objects.requireNonNull(dataVolume);
        final Set<S3Location> s3Locations = dataVolumeService.findS3Locations(dataVolume);
        final S3Location s3Location;
        if (NullSafe.isEmptyCollection(s3Locations)) {
            // Legacy streams may still exist with no record in the s3Locations table,
            // as <7.14 we used to always derive the s3 bucket/key. Thus, it may be null, in which
            // case it will be derived based on the config. If the region/bucket/key patterns in the
            // config have changed then we have no idea where the data is in S3.
            s3Location = deriveS3Location(dataVolume, meta);
            Objects.requireNonNull(s3Location, "S3Location cannot be null after derivation");
            if (storeLocation) {
                // Store it in the db, so next time we can avoid deriving it.
                // It is possible we are storing a location that is not valid if the config
                // has changed, but not a lot we can do.
                // Use tryCreate in case another node is hitting the same stream.
                dataVolumeService.tryCreateS3Location(meta, dataVolume, s3Location);
            }
        } else {
            if (NullSafe.hasMoreThanOneItem(s3Locations)) {
                throw new IllegalStateException(LogUtil.message(
                        "DataVolume {} has more than one S3Location. This store only supports one S3Location. " +
                        "s3Locations: {}",
                        dataVolume, s3Locations));
            }
            s3Location = NullSafe.first(s3Locations);
        }
        return Objects.requireNonNull(s3Location);
    }

    @Override
    public Source openSource(final Meta meta, final DataVolume dataVolume) throws DataException {
        final S3Location s3Location = getS3Location(meta, dataVolume, true);
        return openSource(meta, dataVolume, s3Location, FilePadStyle.MULTIPLE_OF_THREE_DIGITS);
    }

    Source openSource(final Meta meta,
                      final DataVolume dataVolume,
                      final S3Location s3Location,
                      final FilePadStyle filePadStyle) throws DataException {
        Objects.requireNonNull(meta);
        Objects.requireNonNull(dataVolume);
        Objects.requireNonNull(s3Location);
        Objects.requireNonNull(filePadStyle);

        LOGGER.debug(
                "openSource() - meta: {}, dataVolume: {}, s3Location: {}, filePadStyle: {}, s3Location: {}",
                meta, dataVolume, s3Location, filePadStyle, s3Location);

        final TrackedSource trackedSource = cacheByMetaId.compute(meta.getId(), (ignored, v) -> {
            if (v == null) {
                final Path tempPath = createTempPath(meta.getId());
                try {
                    // Create zip.
                    Path zipFile = null;
                    try {
                        zipFile = tempPath.resolve(S3FileExtensions.ZIP_FILE_NAME);
                        // Download the zip from S3.
                        final S3Manager s3Manager = createS3Manager(dataVolume);

                        s3Manager.download(
                                meta,
                                null,
                                s3Location.getBucketName(),
                                s3Location.getKey(),
                                zipFile,
                                true);

                        ZipUtil.unzip(zipFile, tempPath);
                    } catch (final IOException e) {
                        LOGGER.error(e::getMessage, e);
                        throw new UncheckedIOException(e);
                    } finally {
                        deleteFile("Deleting source zip: ", zipFile);
                    }
                } catch (final RuntimeException e) {
                    LOGGER.debug(e::getMessage, e);
                    deleteDir("Deleting source dir: ", tempPath);
                    throw e;
                }

                final TrackedSource trackedSource2 = new TrackedSource(
                        meta.getId(),
                        tempPath,
                        Instant.now(),
                        new AtomicInteger(1),
                        s3Location);

                LOGGER.debug("openSource() - Created trackedSource2: {}", trackedSource2);

                return trackedSource2;
            } else {
                synchronized (S3StreamStore.this) {
                    evictable.remove(v);
                }
                v.getUseCount().incrementAndGet();
                return v;
            }
        });

        return new S3Source(
                this,
                trackedSource.getPath(),
                s3Location,
                meta,
                filePadStyle);
    }

    @Override
    public FsVolumeType getVolumeType() {
        return FsVolumeType.S3_V1;
    }

    @Override
    public Target openTarget(final Meta meta, final DataVolume dataVolume) throws DataException {
        final Path tempDir = createTempPath(meta.getId());
        return new S3Target(metaService, dataVolumeService, this, tempDir, dataVolume, meta);
    }

    @Override
    public PhysicalDeleteOutcome physicallyDelete(final SimpleMeta simpleMeta,
                                                  final DataVolume dataVolume,
                                                  final Progress progress) {
        Objects.requireNonNull(simpleMeta);
        Objects.requireNonNull(dataVolume);
        LOGGER.debug("physicallyDelete() - simpleMeta: {}, dataVolume: {}", simpleMeta, dataVolume);
        // Remove the files on S3 first.
        // No point storing a derived location as we are deleting it anyway.
        // However, check that a derived location exists before deleting it. If the volume
        // configuration has changed, an idempotent delete against the derived location could
        // otherwise report success while leaving the legacy object at its original location.
        final Set<S3Location> persistedLocations = dataVolumeService.findS3Locations(dataVolume);
        final S3Location s3Location = getS3Location(simpleMeta, dataVolume, false);
        final S3Manager s3Manager = createS3Manager(dataVolume);

        if (NullSafe.isEmptyCollection(persistedLocations)
                && !s3Manager.keyExists(s3Location, null)) {
            LOGGER.warn("Unable to delete legacy S3 object as the derived key does not exist. " +
                        "The S3 configuration may have changed. s3Location: {}", s3Location);
            return new S3PhysicalDeleteOutcome(false, dataVolume, simpleMeta, List.of());
        }

        try {
            s3Manager.delete(s3Location);
        } catch (final NoSuchKeyException e) {
            // Deletion of an already absent object is safe and idempotent. This can occur if
            // another process deleted the object after the existence check above.
            LOGGER.warn("S3 object was already absent during deletion. s3Location: {}", s3Location);
        }

        // Only remove the location record after the S3 deletion has succeeded. Retaining it on
        // failure is essential as it is the authoritative location for the next retry.
        final int count = fsMetaS3LocationDao.delete(List.of(simpleMeta.getId()));
        LOGGER.debug("physicallyDelete() - simpleMeta: {}, dataVolume: {}, count: {}",
                simpleMeta, dataVolume, count);

        if (!deleteCachedData(simpleMeta.getId())) {
            LOGGER.warn("Unable to delete cached data for meta {}", simpleMeta.getId());
        }

        return new S3PhysicalDeleteOutcome(true, dataVolume, simpleMeta, List.of(s3Location));
    }

    /// Deletes the locally cached source for a stream.
    ///
    /// @param metaId the ID of the stream whose cache should be deleted
    /// @return {@code true} if the cache was deleted or was not present
    boolean deleteCachedData(final long metaId) {
        final boolean[] success = {true};
        cacheByMetaId.compute(metaId, (k, v) -> {
            if (v == null) {
                return null;
            }

            if (deleteDir("Deleting cached data for meta " + metaId + " - ", v.getPath())) {
                synchronized (S3StreamStore.this) {
                    evictable.remove(v);
                }
                return null;
            } else {
                success[0] = false;
                return v;
            }
        });
        return success[0];
    }

    @Override
    public ValidationResult validateVolume(final FsVolume volume,
                                           final List<FsVolume> otherVolumesInGroup,
                                           final List<FsVolume> allOtherVolumes) {
        return super.validateVolume(volume, otherVolumesInGroup, allOtherVolumes);
    }

    @Override
    public void findOrphanMeta(final List<DataVolume> dataVolumes,
                               final BiConsumer<SimpleMeta, String> orphanConsumer,
                               final OrphanMetaFinderProgress progress,
                               final TaskContext taskContext) {
        final Int2ObjectMap<S3Manager> volIdToS3ManagerMap = new Int2ObjectOpenHashMap<>();
        for (final DataVolume dataVolume : dataVolumes) {
            if (!isTerminated(taskContext)) {
                final int volumeId = dataVolume.getVolumeId();
                final S3Manager s3Manager = volIdToS3ManagerMap.computeIfAbsent(volumeId,
                        ignored -> s3VolumeClientKeys.managerFor(dataVolume));

                final Set<S3Location> s3Locations = dataVolumeService.findS3Locations(dataVolume);
                if (NullSafe.isEmptyCollection(s3Locations)) {
                    final Meta meta = metaService.getMeta(dataVolume.metaId());
                    orphanConsumer.accept(meta, "Missing S3 Location DB record");
                } else {
                    for (final S3Location s3Location : s3Locations) {
                        final boolean exists = s3Manager.keyExists(s3Location, null);
                        if (!exists) {
                            final Meta meta = metaService.getMeta(dataVolume.metaId());
                            orphanConsumer.accept(meta, "Missing S3 Object " + s3Location.getDisplayValue());
                            break;
                        }
                    }
                }
                // Advance progress
                progress.setId(dataVolume.metaId());
            }
        }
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

    private S3Location deriveS3Location(final DataVolume dataVolume,
                                        final SimpleMeta simpleMeta) {
        Objects.requireNonNull(dataVolume);
        Objects.requireNonNull(simpleMeta);
        final S3Manager s3Manager = createS3Manager(dataVolume);
        final S3Location s3Location = s3Manager.deriveS3Location(simpleMeta, TIME_BASIS);
        LOGGER.debug("deriveS3Location() - dataVolume: {}, simpleMeta: {}, s3Location: {}",
                dataVolume, simpleMeta, s3Location);
        return s3Location;
    }

    void release(final Meta meta, final Path path) {
        cacheByMetaId.compute(meta.getId(), (ignored, v) -> {
            if (v == null) {
                deleteDir("Release deleting: ", path);
            } else {
                final int count = v.getUseCount().decrementAndGet();
                assert count >= 0;
                if (count == 0) {
                    synchronized (S3StreamStore.this) {
                        evictable.add(v);
                    }
                }
            }
            return v;
        });

        evict();
    }

    private void evict() {
        if (cacheByMetaId.size() > MAX_CACHED_ITEMS) {
            final List<TrackedSource> list;
            synchronized (S3StreamStore.this) {
                list = new ArrayList<>(evictable);
            }
            list.sort(Comparator.comparing(TrackedSource::getCreateTime));

            for (final TrackedSource trackedSource : list) {
                if (cacheByMetaId.size() > MAX_CACHED_ITEMS) {
                    cacheByMetaId.compute(trackedSource.metaId, (ignored, v) -> {
                        if (v == null || v.getUseCount().get() == 0) {
                            deleteDir("Evict delete dir: ", trackedSource.getPath());
                            synchronized (S3StreamStore.this) {
                                evictable.remove(trackedSource);
                            }
                            return null;
                        }
                        return v;
                    });
                }
            }
        }
    }

    /**
     * Zips the contents of tempDir into a single ZIP file then uploads it to S3
     */
    public S3Location upload(final Path tempDir,
                             final DataVolume dataVolume,
                             final Meta meta,
                             final AttributeMap attributeMap) {
        final S3Location s3Location;
        // Create zip.
        Path zipFile = null;
        try {
            zipFile = tempDir.resolve(S3FileExtensions.ZIP_FILE_NAME);
            ZipUtil.zip(zipFile, tempDir);

            // Upload the zip to S3.
            final S3Manager s3Manager = createS3Manager(dataVolume);
            s3Location = s3Manager.deriveS3Location(meta, TIME_BASIS);
            LOGGER.debug(() -> LogUtil.message("upload() - tempDir: {}, metaId: {}, attributeMap: {}, s3Location: {}",
                    tempDir, NullSafe.get(meta, Meta::getId), attributeMap, s3Location));
            s3Manager.upload(
                    s3Location.getBucketName(),
                    s3Location.getKey(),
                    meta,
                    attributeMap,
                    null,
                    zipFile,
                    false);
        } catch (final IOException e) {
            LOGGER.error(e::getMessage, e);
            throw new UncheckedIOException(e);
        } finally {
            deleteFile("Deleting target zip: ", zipFile);
        }
        return s3Location;
    }

    private Path createTempPath(final Long metaId) {
        try {
            final Path path = tempDir.resolve(metaId + "__" + UUID.randomUUID());
            Files.createDirectories(path);
            return path;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private boolean deleteDir(final String message, final Path dir) {
        if (dir != null) {
            try {
                LOGGER.debug(() -> message + FileUtil.getCanonicalPath(dir));
                FileUtil.deleteDir(dir);
                return true;
            } catch (final RuntimeException e) {
                LOGGER.debug(e::getMessage, e);
                return false;
            }
        } else {
            return true;
        }
    }

    private void deleteFile(final String message, final Path file) {
        if (file != null) {
            try {
                LOGGER.debug(() -> message + FileUtil.getCanonicalPath(file));
                Files.delete(file);
            } catch (final IOException e) {
                LOGGER.debug(e::getMessage, e);
            }
        }
    }

    private S3Manager createS3Manager(final DataVolume dataVolume) {
        // Checks the volume against the aws configuration and resolves its identity when used.
        return s3VolumeClientKeys.managerFor(dataVolume);
    }

    public String createBucketName(final String bucketNamePattern,
                                   final SimpleMeta simpleMeta) {
        final Template template = templateCache.getTemplate(bucketNamePattern);
        String bucketName = template.buildExecutor()
                .addLazyReplacement(FEED_VAR, simpleMeta::getFeedName)
                .addLazyReplacement(TYPE_VAR, simpleMeta::getTypeName)
                .execute();

        bucketName = S3Util.cleanBucketName(bucketName);
        final int len = bucketName.length();
        if (len < 3) {
            LOGGER.error("Bucket name too short, must be >=3. bucketName: '{}'", bucketName);
            throw new RuntimeException(LogUtil.message("Bucket name too short, must be >=3. bucketName: '{}'",
                    bucketName));
        } else if (len > 63) {
            LOGGER.warn("Truncating bucket name: '{}'. Length must be >=3 and <=63.", bucketName);
            return bucketName.substring(0, 63);
        }

        return bucketName;
    }

    public String createKey(final String keyPattern, final SimpleMeta meta) {
        return createKey(keyPattern, meta, null);
    }

    public String createKey(final String keyPattern, final SimpleMeta meta, final String childStreamType) {
        final Template template;
        if (TemplateUtil.isStaticTemplate(keyPattern)) {
            // No point hitting the cache if our keyPattern is a static one containing something
            // with high cardinality like a meta id.
            template = TemplateUtil.parseTemplate(keyPattern);
        } else {
            template = templateCache.getTemplate(keyPattern);
        }
        final Supplier<ZonedDateTime> zonedDateTimeSupplier = () -> ZonedDateTime.ofInstant(
                Instant.ofEpochMilli(meta.getCreateMs()), ZoneOffset.UTC);

        String keyName = template.buildExecutor()
                .addStandardTimeReplacements(zonedDateTimeSupplier)
                .addLazyReplacement(FEED_VAR, meta::getFeedName)
                .addLazyReplacement(TYPE_VAR, meta::getTypeName)
                .addLazyReplacement(ID_VAR, () -> String.valueOf(meta.getId()))
                .addLazyReplacement(ID_PATH_VAR, () -> StringIdUtil.getIdPath(meta.getId()))
                .addLazyReplacement(ID_PADDED_VAR, () -> StringIdUtil.idToString(meta.getId()))
                .execute();

        keyName = S3Util.cleanKeyName(keyName);

        final int keyBytesLen = keyName.getBytes(StandardCharsets.UTF_8).length;
        if (keyBytesLen > 1024) {
            throw new RuntimeException(LogUtil.message("Key name '{}' too long {}, must be less than 1,024 bytes",
                    keyName, keyBytesLen));
        }

        return keyName;
    }

    public void shutdown() {
        synchronized (S3StreamStore.this) {
            LOGGER.debug(() -> LogUtil.message("shutdown() - Deleting {} cached items", cacheByMetaId.size()));
            final AtomicInteger cnt = new AtomicInteger();
            cacheByMetaId.forEach((ignored, trackedSource) -> {
                if (trackedSource != null) {
                    deleteDir("Shutdown deleting: ", trackedSource.getPath());
                    try {
                        Files.delete(trackedSource.getPath());
                        cnt.incrementAndGet();
                    } catch (final IOException e) {
                        // It may have been deleted by cache eviction
                        LOGGER.debug("Failed to delete file {}", trackedSource.getPath(), e);
                    }
                }
            });
            LOGGER.debug("shutdown() - Deleted {} cached items", cnt);
        }
    }


    // --------------------------------------------------------------------------------


    private static class TrackedSource {

        private final Long metaId;
        private final Path path;
        private final Instant createTime;
        private final AtomicInteger useCount;
        private final S3Location s3Location;

        public TrackedSource(final Long metaId,
                             final Path path,
                             final Instant createTime,
                             final AtomicInteger useCount,
                             final S3Location s3Location) {
            this.metaId = metaId;
            this.path = path;
            this.createTime = createTime;
            this.useCount = useCount;
            this.s3Location = s3Location;
        }

        public Long getMetaId() {
            return metaId;
        }

        public Path getPath() {
            return path;
        }

        public Instant getCreateTime() {
            return createTime;
        }

        public AtomicInteger getUseCount() {
            return useCount;
        }

        public S3Location getS3Location() {
            return s3Location;
        }

        @Override
        public boolean equals(final Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            final TrackedSource that = (TrackedSource) o;
            return Objects.equals(metaId, that.metaId) && Objects.equals(path, that.path);
        }

        @Override
        public int hashCode() {
            return Objects.hash(metaId, path);
        }

        @Override
        public String toString() {
            return "TrackedSource{" +
                   "metaId=" + metaId +
                   ", path=" + path +
                   ", createTime=" + createTime +
                   ", useCount=" + useCount +
                   ", s3Location=" + s3Location +
                   '}';
        }
    }


    // --------------------------------------------------------------------------------


    record S3PhysicalDeleteOutcome(
            boolean wasSuccessful,
            DataVolume dataVolume,
            SimpleMeta simpleMeta,
            List<S3Location> s3Locations) implements PhysicalDeleteOutcome {

    }
}
