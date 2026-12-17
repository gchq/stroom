/*
 * Copyright 2025 Crown Copyright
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
import stroom.meta.shared.Meta;
import stroom.meta.shared.SimpleMeta;
import stroom.task.api.TaskContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Interface for the various implementations of Stream Store, i.e. traditional FS, S3, etc.
 */
public interface StreamStore {

    LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StreamStore.class);

    /**
     * Open a new target (i.e. new file) based on some meta data
     *
     * @return the stream to write to
     */
    Target openTarget(final Meta meta, final DataVolume dataVolume) throws DataException;

//    void physicallyDelete(final Collection<DataVolume> dataVolumes);

    /**
     * Physically delete streams.
     */
    PhysicalDeleteOutcome physicallyDelete(final SimpleMeta simpleMeta,
                                           final DataVolume dataVolume,
                                           final Progress progress);

    /**
     * Finds files that are not associated with a Meta record.
     *
     * @param volume         the volume to scan
     * @param orphanConsumer called for each orphan file
     * @param oldestFileTime files newer than this time must not be reported as orphans
     * @param taskContext    the task context for the scan
     */
    default void findOrphanFiles(final FsVolume volume,
                                 final Consumer<Path> orphanConsumer,
                                 final Instant oldestFileTime,
                                 final TaskContext taskContext) {
        // No-op for stores that do not expose a filesystem.
    }

//    /**
//     * Scans a batch of meta records to identify ones where the data is missing.
//     * orphanConsumer is called for each meta record where the data is missing.
//     *
//     * @param minId          the minimum meta ID to scan from.
//     * @param maxId          the maximum meta ID in the DB when the process was started.
//     * @param orphanConsumer the consumer to call for each orphaned meta
//     * @param progress       the progress of the overall orphan meta scan
//     * @param taskContext    the task context for the scan
//     * @return the minimum meta ID for the next batch, or {@code -1} when complete
//     */
//    long findOrphanMeta(long minId,
//                        long maxId,
//                        Consumer<SimpleMeta> orphanConsumer,
//                        OrphanMetaFinderProgress progress,
//                        TaskContext taskContext);

    /**
     * Scans a batch of {@link DataVolume}s to identify ones where the data is missing.
     * orphanConsumer is called for each meta record where the data is missing.
     * The implementation is responsible for calling {@link OrphanMetaFinderProgress#setId(long)}
     * as it progresses through the batch.
     *
     * @param dataVolumes    the batch of {@link DataVolume}s to check.
     * @param orphanConsumer the consumer to call for each orphaned meta
     * @param progress       the progress of the overall orphan meta scan
     * @param taskContext    the task context for the scan
     * @return the minimum meta ID for the next batch, or {@code -1} when complete
     */
    void findOrphanMeta(List<DataVolume> dataVolumes,
                        BiConsumer<SimpleMeta, String> orphanConsumer,
                        OrphanMetaFinderProgress progress,
                        TaskContext taskContext);

    /**
     * After physicallyDelete is run, implementations may need to do clean up operations, e.g. removing
     * empty directories.
     */
    default void clean(final List<PhysicalDeleteOutcome> ignoredPhysicalDeleteOutcomes,
                       final Instant deleteThreshold,
                       final Progress progress) {
        LOGGER.debug(() -> LogUtil.message("clean() called for stream store {}. A no-op",
                this.getClass().getSimpleName()));
        // no-op
    }

    /**
     * <p>
     * Open a existing stream source.
     * </p>
     *
     * @param meta       The Meta object of the stream to open.
     * @param dataVolume The volume on which the stream exists.
     * @return The stream source if the stream can be found.
     * @throws DataException in case of a IO error or stream volume not visible or non
     *                       existent.
     */
    Source openSource(final Meta meta, final DataVolume dataVolume) throws DataException;

    FsVolumeType getVolumeType();

    /**
     * @return True if this {@link StreamStore} is read-only and doesn't support writes.
     */
    default boolean isReadOnly() {
        return false;
    }

    /**
     * Allow the appropriate {@link StreamStore} implementation to validate the {@link FsVolume} configuration.
     *
     * @param fsVolume            The volume to validate.
     * @param otherVolumesInGroup A list of the other volumes in the same group as the volume to validate,
     *                            not including the volume to validate.
     * @param allOtherVolumes     A list of all other volumes in the system, not including the volume to validate.
     * @return
     */
    ValidationResult validateVolume(final FsVolume fsVolume,
                                    final List<FsVolume> otherVolumesInGroup,
                                    final List<FsVolume> allOtherVolumes);
}
