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


import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.meta.shared.SimpleMeta;
import stroom.util.logging.LogUtil;

import java.util.Objects;

public record MetaVolume(SimpleMeta meta, DataVolume dataVolume) {

    public MetaVolume {
        Objects.requireNonNull(meta);
        Objects.requireNonNull(dataVolume);
        if (meta.getId() != dataVolume.metaId()) {
            throw new RuntimeException(LogUtil.message(
                    "Meta ID {} does not match metaId in the data volume {}",
                    meta.getId(), dataVolume.metaId()));
        }
    }

    public long getId() {
        return meta.getId();
    }

    public String getTypeName() {
        return meta.getTypeName();
    }

    public String getFeedName() {
        return meta.getFeedName();
    }

    public long getCreateMs() {
        return meta.getCreateMs();
    }

    public Long getStatusMs() {
        return meta.getStatusMs();
    }

    public long metaId() {
        return dataVolume.metaId();
    }

    public FsVolume volume() {
        return dataVolume.volume();
    }

    public Integer getVolumeId() {
        return dataVolume.getVolumeId();
    }

    public FsVolumeType getVolumeType() {
        return dataVolume.getVolumeType();
    }

    public String getVolumeGroupName() {
        return dataVolume.getVolumeGroupName();
    }
}
