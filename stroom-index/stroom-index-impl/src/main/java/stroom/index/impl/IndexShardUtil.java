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

package stroom.index.impl;

import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.LuceneVersionUtil;
import stroom.util.io.PathCreator;
import stroom.util.io.PathSegmentUtil;
import stroom.util.shared.NullSafe;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Not very OO but added here for GWT reasons.
 */
public class IndexShardUtil {

    public static Path getIndexPath(final IndexShard indexShard,
                                    final PathCreator pathCreator) {
        try {
            Path path = pathCreator.toAppPath(indexShard.getVolume().getPath());

            if (!Files.isDirectory(path)) {
                throw new IOException("Volume path not found: " + indexShard.getVolume().getPath());
            }

            path = path.resolve("index");
            path = path.resolve(PathSegmentUtil.requireSafeSegment(indexShard.getIndexUuid()));
            path = path.resolve(PathSegmentUtil.requireSafeSegment(indexShard.getPartition()));
            path = path.resolve(String.valueOf(indexShard.getId()));

            return path;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// @param indexShard The shard.
    /// @return True if the shard is on a shared volume, so that writing to it needs its lease (D8).
    public static boolean isOnSharedVolume(final IndexShard indexShard) {
        return NullSafe.test(indexShard.getVolume(), IndexVolume::isShared);
    }

    /// Shards of older Lucene versions, e.g. 5.5.3, are only read. Nothing writes, purges or prunes them, and
    /// they are never chosen, as only shards of the current version are written to by tasks.
    ///
    /// @param indexShard The shard.
    /// @return True if the shard is of the current Lucene version, false if it is of an older one or of a
    ///         version that is not supported at all.
    public static boolean isCurrentVersion(final IndexShard indexShard) {
        try {
            return LuceneVersionUtil.CURRENT_LUCENE_VERSION.equals(
                    LuceneVersionUtil.getLuceneVersion(indexShard.getIndexVersion()));
        } catch (final RuntimeException e) {
            return false;
        }
    }
}
