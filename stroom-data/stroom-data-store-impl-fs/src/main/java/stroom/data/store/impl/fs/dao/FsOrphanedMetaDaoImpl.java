/*
 * Copyright 2022 Crown Copyright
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

package stroom.data.store.impl.fs.dao;

import stroom.data.store.impl.fs.FsOrphanedMetaDao;
import stroom.data.store.impl.fs.db.FsDataStoreDbConnProvider;
import stroom.data.store.impl.fs.db.jooq.tables.records.FsOrphanedMetaTrackerRecord;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.data.store.impl.fs.shared.OrphanMetaTracker;
import stroom.db.util.JooqUtil;
import stroom.util.logging.LogUtil;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static stroom.data.store.impl.fs.db.jooq.tables.FsOrphanedMetaTracker.FS_ORPHANED_META_TRACKER;

@Singleton // So ensureTrackerRow is run once
public class FsOrphanedMetaDaoImpl implements FsOrphanedMetaDao {

    private static final int TRACKER_ID = 1;

    private final FsDataStoreDbConnProvider fsDataStoreDbConnProvider;

    @Inject
    public FsOrphanedMetaDaoImpl(final FsDataStoreDbConnProvider fsDataStoreDbConnProvider) {
        this.fsDataStoreDbConnProvider = fsDataStoreDbConnProvider;
        ensureTrackerRows();
    }

    @Override
    public List<OrphanMetaTracker> getMetaIdTrackers() {
        return JooqUtil.contextResult(fsDataStoreDbConnProvider, context ->
                context
                        .select(
                                FS_ORPHANED_META_TRACKER.MIN_META_ID,
                                FS_ORPHANED_META_TRACKER.VOLUME_TYPE)
                        .from(FS_ORPHANED_META_TRACKER)
                        .where(FS_ORPHANED_META_TRACKER.ID.eq(TRACKER_ID))
                        .fetch(record -> new OrphanMetaTracker(
                                record.get(FS_ORPHANED_META_TRACKER.MIN_META_ID),
                                FsVolumeType.fromId(record.get(FS_ORPHANED_META_TRACKER.VOLUME_TYPE)))));
    }

    @Override
    public void updateMetaIdTracker(final FsVolumeType volumeType, final long lastMinMetaId) {
        final int result = JooqUtil.contextResult(fsDataStoreDbConnProvider, context ->
                context
                        .update(FS_ORPHANED_META_TRACKER)
                        .set(FS_ORPHANED_META_TRACKER.MIN_META_ID, lastMinMetaId)
                        .where(FS_ORPHANED_META_TRACKER.ID.eq(TRACKER_ID)
                                .and(FS_ORPHANED_META_TRACKER.VOLUME_TYPE.eq(volumeType.getId())))
                        .execute());
        if (result != 1) {
            throw new RuntimeException(LogUtil.message(
                    "Expected to update one record, but updated {}, ID: {}, volume type: {}",
                    result,
                    TRACKER_ID,
                    volumeType));
        }
    }

    private void ensureTrackerRows() {
        final List<OrphanMetaTracker> metaIdTrackers = getMetaIdTrackers();
        final Set<FsVolumeType> typesInTracker = metaIdTrackers.stream()
                .map(OrphanMetaTracker::volumeType)
                .collect(Collectors.toSet());

        if (typesInTracker.size() != FsVolumeType.values().length) {
            for (final FsVolumeType volumeType : FsVolumeType.values()) {
                if (!typesInTracker.contains(volumeType)) {
                    final FsOrphanedMetaTrackerRecord record = new FsOrphanedMetaTrackerRecord(
                            TRACKER_ID,
                            0L,
                            volumeType.getId());

                    JooqUtil.tryCreate(
                            fsDataStoreDbConnProvider,
                            record,
                            FS_ORPHANED_META_TRACKER.ID,
                            FS_ORPHANED_META_TRACKER.VOLUME_TYPE);
                }
            }
        }
    }
}
