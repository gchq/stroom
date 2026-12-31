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

import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.task.api.TaskContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Delegates orphan-file finding to the stream store for the volume type.
 */
class OrphanFileFinder {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(OrphanFileFinder.class);

    private final Map<FsVolumeType, StreamStore> streamStoreMap;

    @Inject
    OrphanFileFinder(final Map<FsVolumeType, StreamStore> streamStoreMap) {
        this.streamStoreMap = streamStoreMap;
    }

    /// Finds orphan files using the stream store for the volume type.
    void findOrphanFiles(final FsVolume volume,
                         final Consumer<Path> orphanConsumer,
                         final Instant oldestFileTime,
                         final TaskContext taskContext) {
        Objects.requireNonNull(volume);
        Objects.requireNonNull(orphanConsumer);
        Objects.requireNonNull(oldestFileTime);
        Objects.requireNonNull(taskContext);

        final FsVolumeType volumeType = Objects.requireNonNull(
                volume.getVolumeType(), "Volume type must not be null");
        final StreamStore streamStore = streamStoreMap.get(volumeType);
        if (streamStore == null) {
            throw new IllegalArgumentException("No StreamStore for " + volumeType);
        }

        LOGGER.debug("Delegating orphan-file scan for volume {} to {}",
                volume, streamStore.getClass().getSimpleName());
        streamStore.findOrphanFiles(volume, orphanConsumer, oldestFileTime, taskContext);
    }
}
