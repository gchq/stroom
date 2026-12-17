/*
 * Copyright 2019 Crown Copyright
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

import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FindDataVolumeCriteria;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.util.shared.ResultPage;

import java.util.Collection;
import java.util.List;

public interface DataVolumeDao {

    ResultPage<DataVolume> find(FindDataVolumeCriteria criteria);

    DataVolume findDataVolume(long metaId);

    List<DataVolume> findDataVolumes(Collection<Long> metaIds);

    /// Finds data volumes of the supplied type that do not have an S3 location.
    List<DataVolume> findDataVolumesMissingS3Locations(FsVolumeType volumeType, int limit);

    /// Finds data volumes after the supplied meta ID that do not have an S3 location.
    List<DataVolume> findDataVolumesMissingS3Locations(FsVolumeType volumeType,
                                                       long minMetaId,
                                                       int limit);

    /// Gets a batch of data volumes between minId and maxId (inclusive) for a given volume type.
    /// The returned list is in ascending order of metaId.
    List<DataVolume> findBatch(long minId,
                               Long maxId,
                               FsVolumeType volumeType,
                               int batchSize);

    DataVolume createDataVolume(long metaId, FsVolume volume);

    int delete(Collection<Long> metaIdList);

}
