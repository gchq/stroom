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

package stroom.data.store.impl.fs;

import stroom.data.store.impl.fs.standard.FileSystemUtil;
import stroom.data.store.impl.fs.standard.FsPathHelper;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.meta.api.MetaService;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.task.api.TaskContext;
import stroom.util.io.AbstractFileVisitor;
import stroom.util.io.FileUtil;
import stroom.util.io.PathCreator;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Finds orphan files in a standard filesystem stream store.
 */
class FsOrphanFileFinder {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FsOrphanFileFinder.class);
    private static final int BATCH_SIZE = 1_000;

    private final MetaService metaService;
    private final SecurityContext securityContext;
    private final PathCreator pathCreator;

    @Inject
    FsOrphanFileFinder(final MetaService metaService,
                       final SecurityContext securityContext,
                       final PathCreator pathCreator) {
        this.metaService = metaService;
        this.securityContext = securityContext;
        this.pathCreator = pathCreator;
    }

    /// Finds orphan files in a standard filesystem volume.
    void findOrphanFiles(final FsVolume volume,
                         final Consumer<Path> orphanConsumer,
                         final Instant oldestFileTime,
                         final TaskContext taskContext) {
        final String volumePath = pathCreator.toAppPath(volume.getPath()).toString();
        final FsOrphanFileFinderProgress progress = new FsOrphanFileFinderProgress(volumePath, taskContext);

        securityContext.secure(AppPermission.DELETE_DATA_PERMISSION, () -> {
            final Path directory = FileSystemUtil.createFileTypeRoot(volumePath);
            if (!Files.isDirectory(directory)) {
                LOGGER.debug(() -> "Skipping non-existent filesystem volume " +
                                   FileUtil.getCanonicalPath(directory));
                return;
            }

            final Map<Long, Set<Path>> fileMap = new HashMap<>();
            final Map<Path, Instant> dirAges = new HashMap<>();
            try {
                Files.walkFileTree(directory,
                        EnumSet.of(FileVisitOption.FOLLOW_LINKS),
                        Integer.MAX_VALUE,
                        new AbstractFileVisitor() {
                            @Override
                            public FileVisitResult preVisitDirectory(final Path dir,
                                                                      final BasicFileAttributes attrs) {
                                progress.addDir();
                                final Instant instant = Instant.ofEpochMilli(attrs.lastModifiedTime().toMillis());
                                dirAges.put(dir, instant);
                                final Path parent = dir.getParent();
                                if (parent != null) {
                                    dirAges.remove(parent);
                                }
                                return super.preVisitDirectory(dir, attrs);
                            }

                            @Override
                            public FileVisitResult postVisitDirectory(final Path dir, final IOException exc) {
                                final Instant age = dirAges.remove(dir);
                                if (age != null && age.isBefore(oldestFileTime)) {
                                    orphanConsumer.accept(dir);
                                }
                                return super.postVisitDirectory(dir, exc);
                            }

                            @Override
                            public FileVisitResult visitFile(final Path file,
                                                             final BasicFileAttributes attrs) {
                                dirAges.remove(file.getParent());
                                progress.addFile();
                                if (Thread.currentThread().isInterrupted() || taskContext.isTerminated()) {
                                    return FileVisitResult.TERMINATE;
                                }

                                final long id = FsPathHelper.getId(file);
                                if (id == -1) {
                                    progress.addOrphanCount();
                                    orphanConsumer.accept(file);
                                } else {
                                    fileMap.computeIfAbsent(id, ignored -> new HashSet<>()).add(file);
                                }

                                if (fileMap.size() >= BATCH_SIZE) {
                                    validateFiles(fileMap, progress, orphanConsumer, taskContext);
                                    fileMap.clear();
                                }
                                return FileVisitResult.CONTINUE;
                            }
                        });
            } catch (final IOException | RuntimeException e) {
                LOGGER.error(e.getMessage(), e);
            }

            if (!Thread.currentThread().isInterrupted() && !taskContext.isTerminated()) {
                validateFiles(fileMap, progress, orphanConsumer, taskContext);
            }
        });
    }

    private void validateFiles(final Map<Long, Set<Path>> fileMap,
                               final FsOrphanFileFinderProgress progress,
                               final Consumer<Path> orphanConsumer,
                               final TaskContext taskContext) {
        final Set<Long> metaIdSet = metaService.exists(fileMap.keySet());
        if (metaIdSet.size() != fileMap.size()) {
            metaIdSet.forEach(fileMap::remove);
            fileMap.values()
                    .stream()
                    .flatMap(Set::stream)
                    .takeWhile(ignored -> !Thread.currentThread().isInterrupted()
                                          && !taskContext.isTerminated())
                    .forEach(file -> {
                        if (Files.isRegularFile(file)) {
                            progress.addOrphanCount();
                            orphanConsumer.accept(file);
                        }
                    });
        }
    }
}
