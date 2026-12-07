/*
 * Copyright 2016 Crown Copyright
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

import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.s3.client.S3ClientKey;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.cache.api.CacheManager;
import stroom.cache.api.LoadingStroomCache;
import stroom.cluster.lock.api.ClusterLockService;
import stroom.data.store.api.FsVolumeGroupService;
import stroom.data.store.impl.fs.shared.FindFsVolumeCriteria;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolume.VolumeUseStatus;
import stroom.data.store.impl.fs.shared.FsVolumeGroup;
import stroom.data.store.impl.fs.shared.FsVolumeState;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.data.store.impl.fs.shared.ValidationResult;
import stroom.node.api.NodeInfo;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.statistics.api.InternalStatisticEvent;
import stroom.statistics.api.InternalStatisticKey;
import stroom.statistics.api.InternalStatisticsReceiver;
import stroom.task.api.TaskContextFactory;
import stroom.util.date.DateUtil;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;
import stroom.util.entityevent.EntityEventBus;
import stroom.util.entityevent.EntityEventHandler;
import stroom.util.io.FileUtil;
import stroom.util.io.PathCreator;
import stroom.util.io.capacity.HasCapacitySelector;
import stroom.util.io.capacity.HasCapacitySelectorFactory;
import stroom.util.logging.AsciiTable;
import stroom.util.logging.AsciiTable.Column;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;
import stroom.util.sysinfo.SystemInfoResult;
import stroom.util.time.StroomDuration;

import com.google.common.collect.ImmutableSortedMap;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import org.jspecify.annotations.NullMarked;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.SortedMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Singleton
// We need to know about changes to volume groups AND volumes as we hold a cache of current volumes
// grouped by their names, so a volume group may get renamed
@EntityEventHandler(type = FsVolumeService.ENTITY_TYPE, action = {
        EntityAction.CREATE,
        EntityAction.UPDATE,
        EntityAction.DELETE})
@EntityEventHandler(type = FsVolumeGroupServiceImpl.ENTITY_TYPE, action = {
        EntityAction.UPDATE,
        EntityAction.CREATE,
        EntityAction.DELETE})
public class FsVolumeServiceImpl implements FsVolumeService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FsVolumeServiceImpl.class);

    private static final String LOCK_NAME = "REFRESH_FS_VOLUMES";
    private static final String S3_VOLUME_CACHE_NAME = "S3 Volume Cache";

    private final FsVolumeDao fsVolumeDao;
    private final FsVolumeGroupService fsVolumeGroupService;
    private final FsVolumeStateDao fileSystemVolumeStateDao;
    private final SecurityContext securityContext;
    private final Provider<FsVolumeConfig> volumeConfigProvider;
    private final InternalStatisticsReceiver statisticsReceiver;
    private final ClusterLockService clusterLockService;
    private final Provider<EntityEventBus> entityEventBusProvider;
    private final PathCreator pathCreator;
    // Use the impl as we are using methods not exposed on the public interface
    private final StoreImpl storeImpl;
    // Hold a cache of the current picture of available volumes, with their used/free/total/etc. stats.
    // Allows for fast volume selection without having to hit the db each time.
    private final AtomicReference<Volumes> currentVolumes = new AtomicReference<>();
    private final AtomicReference<HasCapacitySelector> volumeSelector = new AtomicReference<>();
    private final NodeInfo nodeInfo;
    private final TaskContextFactory taskContextFactory;
    private final HasCapacitySelectorFactory hasCapacitySelectorFactory;
    private final S3VolumeClientKeys s3VolumeClientKeys;
    private final AwsIdentityResolver awsIdentityResolver;
    private final LoadingStroomCache<S3CacheKey, Optional<FsVolume>> s3VolumeCache;

    private volatile boolean createdDefaultVolumes = false;

    @Inject
    public FsVolumeServiceImpl(final FsVolumeDao fsVolumeDao,
                               final FsVolumeGroupService fsVolumeGroupService,
                               final FsVolumeStateDao fileSystemVolumeStateDao,
                               final SecurityContext securityContext,
                               final Provider<FsVolumeConfig> volumeConfigProvider,
                               final InternalStatisticsReceiver statisticsReceiver,
                               final ClusterLockService clusterLockService,
                               final Provider<EntityEventBus> entityEventBusProvider,
                               final PathCreator pathCreator,
                               final StoreImpl storeImpl,
                               final NodeInfo nodeInfo,
                               final TaskContextFactory taskContextFactory,
                               final HasCapacitySelectorFactory hasCapacitySelectorFactory,
                               final CacheManager cacheManager,
                               final S3VolumeClientKeys s3VolumeClientKeys,
                               final AwsIdentityResolver awsIdentityResolver) {
        this.fsVolumeDao = fsVolumeDao;
        this.fsVolumeGroupService = fsVolumeGroupService;
        this.fileSystemVolumeStateDao = fileSystemVolumeStateDao;
        this.securityContext = securityContext;
        this.volumeConfigProvider = volumeConfigProvider;
        this.statisticsReceiver = statisticsReceiver;
        this.clusterLockService = clusterLockService;
        this.entityEventBusProvider = entityEventBusProvider;
        this.pathCreator = pathCreator;
        this.storeImpl = storeImpl;
        this.nodeInfo = nodeInfo;
        this.taskContextFactory = taskContextFactory;
        this.hasCapacitySelectorFactory = hasCapacitySelectorFactory;
        this.s3VolumeClientKeys = s3VolumeClientKeys;
        this.awsIdentityResolver = awsIdentityResolver;

        this.s3VolumeCache = cacheManager.createLoadingCache(
                S3_VOLUME_CACHE_NAME,
                () -> volumeConfigProvider.get().getS3VolumeCache(),
                this::doGetS3Volume);
    }

    @Override
    public FsVolume create(final FsVolume fsVolume) {
        return securityContext.secureResult(AppPermission.MANAGE_VOLUMES_PERMISSION, () -> {
            final FsVolume withIdentity = withAwsIdentityIfS3(fsVolume);
            FsVolume.Builder builder = withIdentity.copy();
            final Path volPath = getAbsVolumePath(withIdentity);
            validateVolume(withIdentity);
            checkCanUseCredential(withIdentity, null);
            final FsVolumeType volumeType = withIdentity.getVolumeType();
            try {
                if (!volumeType.isS3VolumeType()
                    && withIdentity.getPath() != null
                    && withIdentity.getByteLimit() == null) {
                    //set an arbitrary default limit size of 250MB on each volume to prevent the
                    //filesystem from running out of space, assuming they have 500MB free of course.
                    getDefaultVolumeLimit(volPath)
                            .ifPresent(builder::byteLimit);
                }
                builder.status(FsVolume.VolumeUseStatus.ACTIVE);

                final FsVolumeState fileVolumeState = fileSystemVolumeStateDao.create(FsVolumeState.builder().build());
                builder.volumeState(fileVolumeState);

                builder.stampAudit(securityContext);
                builder = fsVolumeDao.create(builder.build()).copy();
                builder.volumeState(fileVolumeState);

            } catch (final Exception e) {
                LOGGER.error("Unable to create volume - {}", LogUtil.exceptionMessage(e), e);
                final String msg;
                if (volPath.toString().equals(e.getMessage())) {
                    // Some java IO exceptions just have the path as the message, helpful.
                    msg = e.getClass().getSimpleName();
                } else {
                    msg = e.getMessage();
                }

                throw new RuntimeException(LogUtil.message(
                        "Unable to create volume due to an error creating directory {}: {}",
                        volPath, msg), e);
            }

            final FsVolume result = builder.build();
            fireChange(NullSafe.get(result, FsVolume::getId), EntityAction.CREATE);
            return result;
        });
    }

    // Only S3 volumes have an AWS identity.
    private static FsVolume withAwsIdentityIfS3(final FsVolume fsVolume) {
        return fsVolume.getVolumeType().isS3VolumeType() || fsVolume.getAwsIdentity() == null
                ? fsVolume
                : fsVolume.copy().awsIdentity(null).build();
    }

    // An identity that could not be read is stored as one with no source, so the volume is refused
    // rather than falling back to its settings' credentials or the server's own identity. The
    // dialog shows it as no identity, so saving it unchanged would drop it and lift the refusal.
    private static void checkKeepsUnreadableIdentity(final FsVolume fsVolume, final FsVolume existingFsVolume) {
        final AwsIdentity existing = existingFsVolume.getAwsIdentity();
        final AwsIdentity identity = fsVolume.getAwsIdentity();
        if (existing != null
            && existing.getSource() == null
            && fsVolume.getVolumeType().isS3VolumeType()
            && (identity == null || identity.getSource() == null)) {
            throw new IllegalArgumentException("The AWS identity of volume " + existingFsVolume.getId()
                                               + " could not be read. Choose its AWS identity again "
                                               + "before saving it.");
        }
    }

    // The volume is used as the processing user, so whoever chooses where its credential is sent
    // (the credential, role, bucket, endpoint and so on) must be able to use the credential.
    // Saving a volume with its identity and settings unchanged, e.g. to change its status,
    // needs no Use.
    private void checkCanUseCredential(final FsVolume fsVolume, final FsVolume existingFsVolume) {
        final AwsIdentity identity = fsVolume.getAwsIdentity();
        if (credentialName(identity) != null
            && (existingFsVolume == null
                || !Objects.equals(AwsIdentityRules.clean(identity),
                    AwsIdentityRules.clean(existingFsVolume.getAwsIdentity()))
                || !Objects.equals(fsVolume.getS3ClientConfigData(), existingFsVolume.getS3ClientConfigData()))) {
            awsIdentityResolver.checkCurrentUserCanUse(identity);
        }
    }

    private static String credentialName(final AwsIdentity identity) {
        final AwsIdentity cleaned = AwsIdentityRules.clean(identity);
        return cleaned != null && cleaned.getSource() == AwsIdentitySource.CREDENTIAL
                ? cleaned.getCredentialName()
                : null;
    }

    private void validateVolume(final FsVolume fsVolume) {
        final ValidationResult validationResult = validate(fsVolume);
        LOGGER.debug("validateVolume() - validationResult: {}", validationResult);
        if (validationResult.isError()) {
            throw new RuntimeException(validationResult.getMessage());
        }
    }

    @Override
    public FsVolume update(final FsVolume fileVolume) {
        return securityContext.secureResult(AppPermission.MANAGE_VOLUMES_PERMISSION, () -> {
            final FsVolume withIdentity = withAwsIdentityIfS3(fileVolume);
            validateVolume(withIdentity);
            final FsVolume existingFsVolume = fsVolumeDao.fetch(withIdentity.getId());
            Objects.requireNonNull(existingFsVolume, "Volume does not exist with id " + withIdentity.getId());

            if (!Objects.equals(existingFsVolume.getVolumeGroupId(), withIdentity.getVolumeGroupId())) {
                throw new IllegalStateException("Volume group id cannot be changed");
            }
            checkKeepsUnreadableIdentity(withIdentity, existingFsVolume);
            checkCanUseCredential(withIdentity, existingFsVolume);

            final FsVolume result = fsVolumeDao.update(withIdentity.copy()
                    .stampAudit(securityContext)
                    .build());
            fireChange(result.getId(), EntityAction.UPDATE);
            return result;
        });
    }

    @Override
    public int delete(final int id) {
        return securityContext.secureResult(AppPermission.MANAGE_VOLUMES_PERMISSION, () -> {
            final int result = fsVolumeDao.delete(id);

            fireChange(id, EntityAction.DELETE);

            return result;
        });
    }

    @Override
    public FsVolume fetch(final int id) {
        return securityContext.secureResult(AppPermission.MANAGE_VOLUMES_PERMISSION, () ->
                fsVolumeDao.fetch(id));
    }

    @Override
    public ResultPage<FsVolume> find(final FindFsVolumeCriteria criteria) {
        // Can't call this in the ctor as it causes a circular dep problem with EntityEventBus
        ensureDefaultVolumes();
        // Enumerating volumes (server paths, capacity, usage, state) is a volume-management read, gated like
        // create/update/fetch.
        return securityContext.secureResult(AppPermission.MANAGE_VOLUMES_PERMISSION, () ->
                doFind(criteria));
    }

    private ResultPage<FsVolume> doFind(final FindFsVolumeCriteria criteria) {
        return fsVolumeDao.find(criteria);
    }

    /**
     * @return An active and non-full volume selected by the configured volume selector
     */
    @Override
    public FsVolume getVolume(final String volumeGroupName) {
        final String effectiveVolumeGroupName = getOrDefaultVolumeGroupName(volumeGroupName);

        return securityContext.insecureResult(() -> {
            // Can't call this in the ctor as it causes a circular dep problem with EntityEventBus
            ensureDefaultVolumes();

            final Set<FsVolume> set = getVolumeSet(effectiveVolumeGroupName, VolumeUseStatus.ACTIVE);
            if (!set.isEmpty()) {
                final FsVolume volume = set.iterator().next();
                LOGGER.trace("getVolume() - Using volume {}", volume);
                return volume;
            } else {
                LOGGER.trace("getVolume() - No volume found for group {}", effectiveVolumeGroupName);
                return null;
            }
        });
    }

    /**
     * Gets a {@link FsVolume} matching the supplied fsVolumeType, regionName, bucketName.
     */
    @NullMarked
    @Override
    public Optional<FsVolume> getS3Volume(final String regionName,
                                          final String bucketName) {
        Objects.requireNonNull(regionName);
        Objects.requireNonNull(bucketName);
        final Optional<FsVolume> optVolume = s3VolumeCache.get(new S3CacheKey(regionName, bucketName));
        LOGGER.debug("getS3Volume() - regionName: {}, bucketName: {}, optVolume: {}",
                regionName, bucketName, optVolume);
        return optVolume;
    }

    Optional<FsVolume> doGetS3Volume(final S3CacheKey s3CacheKey) {
        Objects.requireNonNull(s3CacheKey);

        final Optional<FsVolume> s3Volume = getCurrentVolumes()
                .streamAllVolumes()
                .filter(fsVolume ->
                        fsVolume.getStatus() == VolumeUseStatus.ACTIVE)
                .filter(vol -> vol.getVolumeType() != null)
                .filter(fsVolume -> {
                    final S3ClientConfig s3ClientConfig = fsVolume.getS3ClientConfig();
                    if (s3ClientConfig != null) {
                        return Objects.equals(s3ClientConfig.getBucketName(), s3CacheKey.bucketName)
                               && Objects.equals(s3ClientConfig.getRegion(), s3CacheKey.regionName);
                    } else {
                        return false;
                    }
                })
                .findAny();

        LOGGER.debug("doGetS3Volume() - s3CacheKey: {}, s3Volume: {}", s3CacheKey, s3Volume);
        return s3Volume;
    }

    private String getOrDefaultVolumeGroupName(final String volumeGroupName) {
        // Use the default volume group if null.
        if (NullSafe.isBlankString(volumeGroupName)) {
            LOGGER.debug("Using default volume group");
            return volumeConfigProvider.get().getDefaultStreamVolumeGroupName();
        } else {
            return volumeGroupName;
        }
    }

    private Set<FsVolume> getVolumeSet(final String volumeGroup, final VolumeUseStatus streamStatus) {
        final HasCapacitySelector volumeSelector = getVolumeSelector();
        final List<FsVolume> allVolumeList = getCurrentVolumes()
                .groupNameToVolumesMap()
                .getOrDefault(volumeGroup, Collections.emptyList());
        LOGGER.trace("allVolumeList {}", allVolumeList);
        final List<FsVolume> freeVolumes = FsVolumeListUtil.removeFullVolumes(allVolumeList);
        LOGGER.trace("freeVolumes {}", freeVolumes);
        final Set<FsVolume> set;

        final List<FsVolume> filteredVolumeList = getFilteredVolumeList(freeVolumes, streamStatus);
        if (!filteredVolumeList.isEmpty()) {
            final FsVolume selectedVolume = volumeSelector.select(filteredVolumeList);
            LOGGER.debug(() -> LogUtil.message("Selected volume {} ({}) out of {} eligible volumes.",
                    selectedVolume.getPath(),
                    selectedVolume.getCapacityInfo(),
                    filteredVolumeList.size()));
            if (selectedVolume == null) {
                LOGGER.warn("Selector {} returned null, this should not happen. " +
                            "all vols: {}, non-full vols: {}, non-full {} vols: 0",
                        volumeSelector.getClass().getSimpleName(),
                        allVolumeList.size(),
                        freeVolumes.size(),
                        streamStatus);
                set = Collections.emptySet();
            } else {
                set = Collections.singleton(selectedVolume);
            }
        } else {
            set = Collections.emptySet();
        }

        if (set.isEmpty()) {
            LOGGER.warn("No eligible {} volumes found, all vols: {}, non-full vols: {}, non-full {} vols: 0",
                    streamStatus,
                    allVolumeList.size(),
                    freeVolumes.size(),
                    streamStatus);

            LOGGER.debug(() -> LogUtil.message("All FS Volumes:\n{}",
                    generateAllVolumesAsciiTable(allVolumeList)));
        }
        LOGGER.trace("getVolumeSet() - volumeGroup: {}, streamStatus: {}, set: {}", volumeGroup, streamStatus, set);
        return set;
    }

    private String generateAllVolumesAsciiTable(final List<FsVolume> allVolumes) {
        return AsciiTable.builder(allVolumes)
                .withColumn(Column.of("Path", FsVolume::getPath))
                .withColumn(Column.of("Status", FsVolume::getStatus))
                .withColumn(Column.integer(
                        "Total",
                        vol -> vol.getCapacityInfo().getTotalCapacityBytes().orElse(-1)))
                .withColumn(Column.decimal(
                        "Used %",
                        vol -> vol.getCapacityInfo().getUsedCapacityPercent().orElse(-1),
                        2))
                .withColumn(Column.decimal(
                        "Free %",
                        vol -> vol.getCapacityInfo().getFreeCapacityPercent().orElse(-1),
                        2))
                .withColumn(Column.of("Is Full", vol -> vol.getCapacityInfo().isFull()))
                .build();
    }

    private List<FsVolume> getFilteredVolumeList(final List<FsVolume> allVolumes,
                                                 final VolumeUseStatus streamStatus) {
        final List<FsVolume> list = new ArrayList<>();
        for (final FsVolume volume : allVolumes) {
            // Check the volume type matches.
            boolean ok = true;

            // Check the stream volume use status matches.
            if (streamStatus != null) {
                ok = streamStatus.equals(volume.getStatus());
            }

            if (ok) {
                list.add(volume);
            }
        }
        return list;
    }

    private HasCapacitySelector getVolumeSelector() {
        String requiredSelectorName = null;

        try {
            requiredSelectorName = volumeConfigProvider.get().getVolumeSelector();
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage);
        }

        final HasCapacitySelector currentSelector = volumeSelector.get();
        if (currentSelector != null
            && requiredSelectorName != null
            && currentSelector.getName().equals(requiredSelectorName)) {
            return currentSelector;
        } else {
            final String requiredSelectorNameCopy = requiredSelectorName;
            // Atomically update the selector reference to the new one
            return volumeSelector.accumulateAndGet(
                    null,
                    (curr, next) -> {
                        if (curr == null
                            || requiredSelectorNameCopy == null
                            || !curr.getName().equals(requiredSelectorNameCopy)) {
                            return hasCapacitySelectorFactory.createSelectorOrDefault(
                                    requiredSelectorNameCopy);
                        } else {
                            // Existing one is ok, maybe another thread did it
                            return curr;
                        }
                    });
        }
    }

    @Override
    public void onChange(final EntityEvent event) {
        LOGGER.debug("onChange() - event: {}", event);
        final EntityAction action = event.getAction();
        if (action == EntityAction.CREATE
            || action == EntityAction.UPDATE
            || action == EntityAction.DELETE) {

            // Changes to volumes/groups are pretty rare so the blunt approach of clearing the whole
            // cache is OK.
            clearCurrentVolumeListAndCache();
            s3VolumeCache.clear();
        }
    }

    private synchronized void clearCurrentVolumeListAndCache() {
        LOGGER.debug("Clearing currentVolumeList");
        currentVolumes.set(null);
        // s3VolumeCache gets its values from currentVolumes, so clear the cache too
        s3VolumeCache.clear();
    }

    private void fireChange(final Integer id, final EntityAction action) {
        LOGGER.debug("fireChange() - id: {}, action: {}", id, action);
        NullSafe.consume(entityEventBusProvider, Provider::get, entityEventBus -> {
            try {
                entityEventBus.buildFiring()
                        .withDocRef(EVENT_DOCREF)
                        .withAction(action)
                        .withIntData(id)
                        .fire();
            } catch (final Exception e) {
                LOGGER.error(LogUtil.message("Error firing change event for id {} and action {} - {}",
                        id, action, LogUtil.exceptionMessage(e)), e);
            }
        });
    }

    /**
     * For use in testing
     */
    @Override
    public synchronized void clear() {
        final List<FsVolume> volumeList = doFind(FindFsVolumeCriteria.matchAll()).getValues();
        for (final FsVolume volume : volumeList) {
            final Path path = getAbsVolumePath(volume);
            if (!FileUtil.deleteDir(path)) {
                LOGGER.error(() -> "Unable to delete dir: " + FileUtil.getCanonicalPath(path));
            }
            // Delete the db record
            fsVolumeDao.delete(volume.getId());
        }

        // Delete default volumes.
        LOGGER.info(() -> "Deleting default volumes");
        if (volumeConfigProvider.get().getDefaultStreamVolumePaths() != null) {
            final List<String> paths = volumeConfigProvider.get().getDefaultStreamVolumePaths();
            for (final String path : paths) {
                final Path resolvedPath = pathCreator.toAppPath(path);
                LOGGER.info("Deleting directory {}", resolvedPath.toAbsolutePath().normalize().toString());
                FileUtil.deleteDir(resolvedPath);
            }
        }

        // Clear state between tests.
        clearCurrentVolumeListAndCache();
        // Now recreate the default vols
        createdDefaultVolumes = false;
        LOGGER.debug("createdDefaultVolumes set to false");
    }

    private Volumes getCurrentVolumes() {
        Volumes volumes = currentVolumes.get();
        if (volumes == null) {
            synchronized (this) {
                volumes = currentVolumes.get();
                if (volumes == null) {
                    volumes = refreshVolumeList(true);
                    currentVolumes.set(volumes);
                }
            }
        }
        LOGGER.trace("getCurrentVolumes() - returning: {}", volumes);
        return volumes;
    }

    @Override
    public void flush() {
        // Called from UI so make sure it is up to date
        refreshVolumeList(true);
    }

    void updateStatus() {
        // Each node needs to get a lock so that the first one in can update the state and then
        // every other node can then just read the state written by the first node.
        clusterLockService.lock(LOCK_NAME, () ->
                refreshVolumeList(false));
    }

    private synchronized Volumes refreshVolumeList(final boolean isForcedRefresh) {
        taskContextFactory.current().info(() -> "Refreshing volumes");

        // Can't call this in the ctor as it causes a circular dep problem with EntityEventBus
        ensureDefaultVolumes();

        final Instant now = Instant.now();
        final Map<String, List<FsVolume>> groupNameToVolumesMap = new HashMap<>();

        final FindFsVolumeCriteria findVolumeCriteria = FindFsVolumeCriteria.matchAll();
        findVolumeCriteria.addSort(FindFsVolumeCriteria.FIELD_ID, false, false);
        final List<FsVolume> dbVolumes = find(findVolumeCriteria).getValues();
        final Map<Integer, String> groupIdToNameMap = fsVolumeGroupService
                .getAll()
                .stream()
                .collect(Collectors.toMap(FsVolumeGroup::getId, FsVolumeGroup::getName));

        final StroomDuration volumeStateUpdateThreshold = volumeConfigProvider.get().getMaxVolumeStateAge();
        final long updateTimeCutOffEpochMs = now.minus(volumeStateUpdateThreshold.getDuration()).toEpochMilli();

        // Get the oldest update time from the list then use that to see if we need to update all
        final Optional<Long> optMinUpdateTimeEpochMs = dbVolumes.stream()
                .map(vol -> NullSafe.get(vol, FsVolume::getVolumeState, FsVolumeState::getUpdateTimeMs))
                .filter(Objects::nonNull)
                .min(Comparator.naturalOrder());

        if (optMinUpdateTimeEpochMs.isEmpty()
            || isForcedRefresh
            || optMinUpdateTimeEpochMs.get() < updateTimeCutOffEpochMs) {
            for (final FsVolume volume : dbVolumes) {
                final FsVolumeType volumeType = volume.getVolumeType();
                final String groupName = groupIdToNameMap.get(volume.getVolumeGroupId());

                final FsVolume updatedVol;
                if (FsVolumeType.STANDARD == volumeType) {
                    taskContextFactory.current().info(() -> "Refreshing volume '" + getAbsVolumePath(volume) + "'");
                    // Update the volume state and save in the DB.
                    updatedVol = updateVolumeState(volume);

                    // Record some statistics for the use of this volume.
                    recordStats(updatedVol);
                } else {
                    // We would have to make a LOT of api calls to get all size stats for S3 vols.
                    // Could maybe look into using
                    // https://docs.aws.amazon.com/AmazonS3/latest/userguide/storage-inventory.html
                    LOGGER.debug("Can't capture stats for volume type {}", volumeType);
                    updatedVol = volume;
                }
                addVolumeToMap(updatedVol, groupIdToNameMap, groupNameToVolumesMap);
            }
        } else {
            LOGGER.debug(() -> LogUtil.message("Not updating state for vols {}, with min update time {}",
                    dbVolumes,
                    optMinUpdateTimeEpochMs.map(DateUtil::createNormalDateTimeString)));
            dbVolumes.forEach(volume ->
                    addVolumeToMap(volume, groupIdToNameMap, groupNameToVolumesMap));
        }

        final Volumes newList = new Volumes(now.toEpochMilli(), groupNameToVolumesMap);
        final Volumes currentList = currentVolumes.get();
        if (currentList == null || currentList.createTime < newList.createTime) {
            currentVolumes.set(newList);
        }

        LOGGER.debug("refreshVolumeList() - Returning: {}", newList);
        return newList;
    }

    private void addVolumeToMap(final FsVolume volume,
                                final Map<Integer, String> groupIdToNameMap,
                                final Map<String, List<FsVolume>> groupNameToVolumesMap) {
        final String groupName = groupIdToNameMap.get(volume.getVolumeGroupId());
        groupNameToVolumesMap.computeIfAbsent(groupName, ignored -> new ArrayList<>())
                .add(volume);
    }

    private void recordStats(final FsVolume volume) {
        if (statisticsReceiver != null) {
            try {
                final FsVolumeState volumeState = volume.getVolumeState();

                final long now = System.currentTimeMillis();
                final List<InternalStatisticEvent> events = new ArrayList<>();
                addStatisticEvent(events, now, volume, "Limit", volume.getByteLimit());
                addStatisticEvent(events, now, volume, "Used", volumeState.getBytesUsed());
                addStatisticEvent(events, now, volume, "Free", volumeState.getBytesFree());
                addStatisticEvent(events, now, volume, "Total", volumeState.getBytesTotal());
                statisticsReceiver.putEvents(events);
            } catch (final RuntimeException e) {
                LOGGER.warn(e::getMessage);
                LOGGER.debug(e::getMessage, e);
            }
        }
    }

    private void addStatisticEvent(final List<InternalStatisticEvent> events,
                                   final long timeMs,
                                   final FsVolume volume,
                                   final String type,
                                   final Long bytes) {
        if (bytes != null) {
            final SortedMap<String, String> tags = ImmutableSortedMap.<String, String>naturalOrder()
                    .put("Id", String.valueOf(volume.getId()))
                    .put("Path", getAbsVolumePath(volume).toString())
                    .put("Type", type)
                    .put("Node", nodeInfo.getThisNodeName())
                    .build();

            final InternalStatisticEvent event = InternalStatisticEvent.createValueStat(
                    InternalStatisticKey.VOLUMES, timeMs, tags, bytes.doubleValue());
            events.add(event);
        }
    }

    private FsVolume updateVolumeState(final FsVolume volume) {
        final FsVolume.Builder builder = volume.copy();
        final Path absPath = getAbsVolumePath(volume);

        try {
            FsVolumeState volumeState = volume.getVolumeState()
                    .copy()
                    .updateTimeMs(System.currentTimeMillis())
                    .build();

            // Ensure the path exists
            if (Files.isDirectory(absPath)) {
                LOGGER.debug("updateVolumeState() path exists: {}", absPath);
                volumeState = setSizes(absPath, volume, volumeState);
            } else {
                Files.createDirectories(absPath);
                LOGGER.debug("updateVolumeState() path created: {}", absPath);
                volumeState = setSizes(absPath, volume, volumeState);
            }

            volumeState = saveVolumeState(volumeState);
            builder.volumeState(volumeState)
                    .build();

            LOGGER.debug("updateVolumeState() exit {}", volume);

        } catch (final IOException | RuntimeException e) {
            LOGGER.error("updateVolumeState() path not created: {}", absPath);
        }
        return builder.build();
    }

    private FsVolumeState setSizes(final Path path,
                                   final FsVolume fsVolume,
                                   final FsVolumeState volumeState) throws IOException {
        final FileStore fileStore = Files.getFileStore(path);
        final long osUsableSpace = fileStore.getUsableSpace();
        final long osFreeSpace = fileStore.getUnallocatedSpace();
        final long totalSpace = fileStore.getTotalSpace();
        final long usedSpace = totalSpace - osFreeSpace;
        // Calc free space based on the limit if one is set
        final long freeSpace = fsVolume.getCapacityInfo().getCapacityLimitBytes()
                .stream()
                .map(limit -> Math.max(limit - usedSpace, 0))
                .findAny()
                .orElse(osUsableSpace);

        return volumeState
                .copy()
                .bytesTotal(totalSpace)
                .bytesFree(freeSpace)
                .bytesUsed(usedSpace)
                .build();
    }

    private FsVolumeState saveVolumeState(final FsVolumeState volumeState) {
        // If another node updates the state at the same time it doesn't matter
        // as they will be updating to the same value. This saves having to
        // get a cluster lock
        return fileSystemVolumeStateDao.updateWithoutOptimisticLocking(volumeState);
    }

    /**
     * Public for use in tests that tear down volumes
     */
    @Override
    public void ensureDefaultVolumes() {
        LOGGER.debug("ensureDefaultVolumes called, createdDefaultVolumes: {}", createdDefaultVolumes);
        if (!createdDefaultVolumes) {
            // will check createdDefaultVolumes again under sync inside createDefaultVolumes()
            securityContext.asProcessingUser(this::createDefaultVolumes);
        }
    }

    private synchronized void createDefaultVolumes() {
        LOGGER.debug("createDefaultVolumes called, createDefaultVolumes: {}", createdDefaultVolumes);

        // (re-)check state now we hold synch lock
        if (!createdDefaultVolumes) {
            try {
                securityContext.insecure(() -> {
                    final FsVolumeConfig volumeConfig = volumeConfigProvider.get();
                    final boolean isEnabled = volumeConfig.isCreateDefaultStreamVolumesOnStart();
                    if (isEnabled) {
                        final FindFsVolumeCriteria findVolumeCriteria = FindFsVolumeCriteria.matchAll();
                        findVolumeCriteria.addSort(FindFsVolumeCriteria.FIELD_ID, false, false);
                        final List<FsVolume> existingVolumes = doFind(findVolumeCriteria).getValues();
                        if (existingVolumes.isEmpty()) {
                            final Optional<FsVolumeGroup> optVolGroup =
                                    fsVolumeGroupService.getOrCreateDefaultVolumeGroup();

                            if (optVolGroup.isPresent()) {
                                final FsVolumeGroup fsVolumeGroup = optVolGroup.get();
                                final long count = NullSafe.stream(volumeConfig.getDefaultStreamVolumePaths())
                                        .filter(NullSafe::isNonBlankString)
                                        .mapToInt(path -> {
                                            final Path resolvedPath = pathCreator.toAppPath(path);
                                            LOGGER.info("Creating default data volume with path {} " +
                                                        "in volume group {}",
                                                    resolvedPath.toAbsolutePath().normalize(),
                                                    fsVolumeGroup.getName());
                                            createVolume(fsVolumeGroup, resolvedPath);
                                            return 1;
                                        })
                                        .sum();

                                if (count == 0) {
                                    LOGGER.error("Property createDefaultStreamVolumesOnStart is set to true but no " +
                                                 "volume paths were configured in property defaultStreamVolumePaths. " +
                                                 "No volumes were created.");
                                } else {
                                    LOGGER.info("Created {} volumes in volume group {}",
                                            count, fsVolumeGroup.getName());
                                }
                            } else {
                                LOGGER.error(
                                        "Property createDefaultStreamVolumesOnStart is set to true but no " +
                                        "volume group name is configured in property defaultStreamVolumeGroupName");
                            }
                        } else {
                            LOGGER.info("Existing volumes exist, won't create default volumes");
                        }
                    } else {
                        LOGGER.info("Creation of default volumes is currently disabled by property " +
                                    "createDefaultStreamVolumesOnStart");
                    }
                });
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
            } finally {
                createdDefaultVolumes = true;
                LOGGER.debug("createdDefaultVolumes set to true");
            }
        } else {
            LOGGER.debug("Volumes already created");
        }
    }

    private void createVolume(final FsVolumeGroup fsVolumeGroup, final Path path) {
        final FsVolume fileVolume = FsVolume
                .builder()
                .volumeGroup(fsVolumeGroup)
                .volumeType(FsVolumeType.STANDARD)
                .path(FileUtil.getCanonicalPath(path))
                .build();
        create(fileVolume);
    }

    private OptionalLong getDefaultVolumeLimit(final Path path) {
        try {
            final long totalBytes = Files.getFileStore(path).getTotalSpace();
            // set an arbitrary limit of 90% of the filesystem total size to ensure we don't fill up the
            // filesystem.  Limit can be configured from within stroom.
            // Should be noted that although if you have multiple volumes on a filesystem the limit will apply
            // to all volumes and any other data on the filesystem. I.e. once the amount of the filesystem in use
            // is greater than the limit writes to those volumes will be prevented. See Volume.isFull() and
            // this.updateVolumeState()
            return OptionalLong.of((long) (totalBytes * volumeConfigProvider.get()
                    .getDefaultStreamVolumeFilesystemUtilisation()));
        } catch (final IOException e) {
            LOGGER.warn(() -> LogUtil.message("Unable to determine the total space on the filesystem for path: {}." +
                                              " Please manually set limit for volume. {}",
                    FileUtil.getCanonicalPath(path), e.getMessage()));
            return OptionalLong.empty();
        }
    }

    @Override
    public SystemInfoResult getSystemInfo() {
        final Volumes volumes = securityContext.asProcessingUserResult(this::getCurrentVolumes);
        final List<Map<String, Object>> volInfoList = volumes.streamAllVolumes()
                .map(vol -> {
                    // Use HashMap so we can cope with null values
                    final Map<String, Object> map = new HashMap<>();
                    map.put("group", NullSafe.get(vol.getVolumeGroup(), FsVolumeGroup::getName));
                    map.put("type", vol.getVolumeType());
                    map.put("path", getAbsVolumePath(vol));
                    map.put("limit", vol.getByteLimit());
                    map.put("state", vol.getStatus());
                    map.put("free", NullSafe.get(
                            vol.getVolumeState(),
                            FsVolumeState::getBytesFree));
                    map.put("total", NullSafe.get(
                            vol.getVolumeState(),
                            FsVolumeState::getBytesTotal));
                    map.put("used", NullSafe.get(
                            vol.getVolumeState(),
                            FsVolumeState::getBytesUsed));
                    map.put("dbStateUpdateTime", NullSafe.get(
                            vol.getVolumeState(),
                            FsVolumeState::getUpdateTimeMs,
                            DateUtil::createNormalDateTimeString));
                    return map;
                })
                .toList();

        return SystemInfoResult.builder(this)
                .addDetail("volumeSelector", volumeConfigProvider.get().getVolumeSelector())
                .addDetail("volumeListCreateTime", DateUtil.createNormalDateTimeString(volumes.createTime()))
                .addDetail("volumeList", volInfoList)
                .build();
    }

    @Override
    public ValidationResult validate(final FsVolume volume) {
        Objects.requireNonNull(volume);
        ValidationResult validationResult;

        final FsVolumeType volumeType = Objects.requireNonNull(
                volume.getVolumeType(), "You must specify a volume type");
        try {
            // Delegate validation to the streamStore that understands the volume type
            final StreamStore streamStore = Objects.requireNonNull(storeImpl.getStreamStore(volumeType),
                    () -> LogUtil.message("No stream store found for volume type {}", volumeType));

            // Get all the other vols in the group so the stream store can check for dups and the like
            final List<FsVolume> allOtherVolumes = getAllOtherVolumes(volume);
            final List<FsVolume> otherVolumesInGroup = getOtherVolumesInGroup(volume, allOtherVolumes);

            validationResult = streamStore.validateVolume(volume, otherVolumesInGroup, allOtherVolumes);
        } catch (final RuntimeException e) {
            validationResult = ValidationResult.error(e.getMessage());
        }
        return validationResult;
    }

    private List<FsVolume> getAllOtherVolumes(final FsVolume volume) {
        Objects.requireNonNull(volume);
        final List<FsVolume> volumes = fsVolumeDao.getAll();
        final List<FsVolume> otherVolumes = NullSafe.stream(volumes)
                .filter(vol ->
                        !Objects.equals(vol.getId(), volume.getId()))
                .toList();
        LOGGER.debug("getAllOtherVolumes() - volume: {}, otherVolumes: {}", volume, otherVolumes);
        return otherVolumes;
    }

    private List<FsVolume> getOtherVolumesInGroup(final FsVolume volume,
                                                  final List<FsVolume> allOtherVolumes) {
        Objects.requireNonNull(volume);
        final List<FsVolume> otherVolumes = NullSafe.stream(allOtherVolumes)
                .filter(otherVol ->
                        Objects.equals(otherVol.getVolumeGroupId(), volume.getVolumeGroupId()))
                .toList();
        LOGGER.debug("getOtherVolumesInGroup() - volume: {}, otherVolumes: {}", volume, otherVolumes);
        return otherVolumes;
    }

    private Path getAbsVolumePath(final FsVolume volume) {
        return pathCreator.toAppPath(volume.getPath());
    }

    @Override
    public Optional<S3ClientKey> getS3ClientKey(final String regionName, final String bucketName) {
        return getS3Volume(regionName, bucketName)
                .map(s3VolumeClientKeys::keyFor);
    }


    // --------------------------------------------------------------------------------


    private record Volumes(long createTime,
                           Map<String, List<FsVolume>> groupNameToVolumesMap) {

        private Volumes {
            Objects.requireNonNull(groupNameToVolumesMap);
        }

        public Stream<FsVolume> streamAllVolumes() {
            return groupNameToVolumesMap.values()
                    .stream()
                    .flatMap(List::stream);
        }
    }


    // --------------------------------------------------------------------------------


    @NullMarked
    private record S3CacheKey(
            String regionName,
            String bucketName) {

        private S3CacheKey {
            Objects.requireNonNull(regionName);
            Objects.requireNonNull(bucketName);
        }
    }
}
