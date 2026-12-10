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

package stroom.ai.impl.tools.streams;

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiSteppingConfig;
import stroom.pipeline.stepping.store.SteppingConfig;
import stroom.util.io.TempDirProvider;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Supplier;

/// The most stepping sessions kept on this node between calls ([KeptSteppingSessions]): as many as the stepping
/// store's temp volume has room for, each counted at Stroom's `maxBytesPerStream` (the most a session's capture of
/// a stream may store), after keeping [AiSteppingConfig#getTempReservePercent()] of the volume free; or the number
/// set by [AiSteppingConfig#getMaxKeptSessionsOnNode()]. The free space is read each time, so the cap falls as
/// captures fill the volume and rises again as space is freed.
///
/// Stroom's Stepping thread pool has no size to bound it by (its tasks run on an unbounded pool).
public class SteppingNodeCap {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SteppingNodeCap.class);

    private final Provider<SteppingConfig> steppingConfigProvider;
    private final Provider<AiConfig> aiConfigProvider;
    private final Supplier<Optional<Space>> space;

    /// @param steppingConfigProvider Stroom's stepping config: where its store is and the most a stream's capture
    ///                               stores.
    /// @param tempDirProvider        Stroom's temp directory, under which the stepping store is.
    /// @param aiConfigProvider       The agent's config: any set cap and the share of the volume kept in reserve.
    @Inject
    public SteppingNodeCap(final Provider<SteppingConfig> steppingConfigProvider,
                           final TempDirProvider tempDirProvider,
                           final Provider<AiConfig> aiConfigProvider) {
        this(steppingConfigProvider, aiConfigProvider, () -> spaceOf(tempDirProvider.get()
                .resolve(NullSafe.getOrElse(steppingConfigProvider.get(), SteppingConfig::getStoreSubDir,
                        "stepping"))));
    }

    /// @param steppingConfigProvider Stroom's stepping config.
    /// @param aiConfigProvider       The agent's config.
    /// @param space                  The stepping store volume's space, or empty where it can't be read (tests).
    SteppingNodeCap(final Provider<SteppingConfig> steppingConfigProvider,
                    final Provider<AiConfig> aiConfigProvider,
                    final Supplier<Optional<Space>> space) {
        this.steppingConfigProvider = steppingConfigProvider;
        this.aiConfigProvider = aiConfigProvider;
        this.space = space;
    }

    /// @return The most stepping sessions kept on this node now: 0 to keep none (too little temp space, or the
    /// space can't be read), each walk then ending its own.
    public int get() {
        final AiSteppingConfig config = NullSafe.getOrElseGet(aiConfigProvider.get(), AiConfig::getStepping,
                AiSteppingConfig::new);
        if (config.getMaxKeptSessionsOnNode() > 0) {
            return config.getMaxKeptSessionsOnNode();
        }
        final long perSession = Math.max(1L, NullSafe.getOrElseGet(steppingConfigProvider.get(),
                SteppingConfig::getMaxBytesPerStream, () -> new SteppingConfig().getMaxBytesPerStream()));
        return space.get()
                .map(read -> sessionsWithin(read, config.getTempReservePercent(), perSession))
                .orElse(0);
    }

    // How many sessions of the size given the free space holds past the reserve.
    static int sessionsWithin(final Space space, final int reservePercent, final long perSession) {
        final long reserve = space.total() / 100 * reservePercent;
        final long room = space.usable() - reserve;
        if (room < perSession) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, room / perSession);
    }

    // The space of the volume a directory is on (or would be on, if not made yet), or empty if it can't be read.
    private static Optional<Space> spaceOf(final Path dir) {
        Path existing = dir.toAbsolutePath();
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return Optional.empty();
        }
        try {
            final FileStore store = Files.getFileStore(existing);
            return Optional.of(new Space(store.getUsableSpace(), store.getTotalSpace()));
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug("Unable to read the space of the stepping store's volume at {}", existing, e);
            return Optional.empty();
        }
    }


    // --------------------------------------------------------------------------------


    /// A volume's space.
    ///
    /// @param usable The bytes free for use.
    /// @param total  The volume's size, in bytes.
    record Space(long usable, long total) {

    }
}
