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


import stroom.aws.s3.shared.S3Location;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.S3LocationDataVolume;
import stroom.meta.shared.SimpleMeta;

import org.jspecify.annotations.NonNull;

import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface FsMetaS3LocationDao {

    /// Creates a {@link S3Location}
    void create(SimpleMeta meta, DataVolume dataVolume, S3Location s3Location);

    /// Creates a {@link S3Location} if it doesn't already exist.
    void tryCreate(final SimpleMeta meta,
                   final DataVolume dataVolume,
                   final S3Location s3Location);

    /// Creates a batch of S3 location records.
    void createBatch(List<S3LocationDataVolume> dataVolumes);

    /// Creates a {@link DataVolume} and {@link S3LocationDataVolume} in one go.
    S3LocationDataVolume create(final long metaId,
                                final FsVolume fsVolume,
                                final Set<S3Location> s3Locations);


    @NonNull
    Set<S3Location> getS3LocationDataVolume(final DataVolume dataVolume);

    int delete(final Collection<Long> metaIds);

    int delete(final Long metaId, final Collection<S3Location> s3Locations);

}
