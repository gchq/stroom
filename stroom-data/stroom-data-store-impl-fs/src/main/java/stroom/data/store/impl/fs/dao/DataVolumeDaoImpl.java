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

package stroom.data.store.impl.fs.dao;

import stroom.data.store.impl.fs.DataVolumeDao;
import stroom.data.store.impl.fs.db.FsDataStoreDbConnProvider;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FindDataVolumeCriteria;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.db.util.JooqUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record2;
import org.jooq.SelectJoinStep;
import org.jooq.impl.DSL;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static stroom.data.store.impl.fs.db.jooq.tables.FsMetaVolume.FS_META_VOLUME;
import static stroom.data.store.impl.fs.db.jooq.tables.FsVolume.FS_VOLUME;

public class DataVolumeDaoImpl implements DataVolumeDao {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DataVolumeDaoImpl.class);

    private final FsDataStoreDbConnProvider fsDataStoreDbConnProvider;
    private final FsVolumeCache fsVolumeCache;

    @Inject
    public DataVolumeDaoImpl(final FsDataStoreDbConnProvider fsDataStoreDbConnProvider,
                             final FsVolumeCache fsVolumeCache) {
        this.fsDataStoreDbConnProvider = fsDataStoreDbConnProvider;
        this.fsVolumeCache = fsVolumeCache;
    }

    @Override
    public ResultPage<DataVolume> find(final FindDataVolumeCriteria criteria) {
        final FsVolumeType fsVolumeType = criteria.getFsVolumeType();
        final Optional<Condition> optTypeCondition = Optional.ofNullable(fsVolumeType)
                .map(volType ->
                        FS_VOLUME.VOLUME_TYPE.eq(volType.getId()));

        final Collection<Condition> conditions = JooqUtil.conditions(
                JooqUtil.getSetCondition(FS_META_VOLUME.FS_VOLUME_ID, criteria.getVolumeIdSet()),
                JooqUtil.getSetCondition(FS_META_VOLUME.META_ID, criteria.getMetaIdSet()),
                optTypeCondition);

        final int offset = JooqUtil.getOffset(criteria.getPageRequest());
        final int limit = JooqUtil.getLimit(criteria.getPageRequest(), true);
        final List<DataVolume> list = JooqUtil.contextResult(fsDataStoreDbConnProvider, context -> {
            SelectJoinStep<Record2<Long, Integer>> selectJoinStep = context.select(FS_META_VOLUME.META_ID,
                            FS_META_VOLUME.FS_VOLUME_ID)
                    .from(FS_META_VOLUME);

            if (fsVolumeType != null) {
                selectJoinStep = selectJoinStep.innerJoin(FS_VOLUME)
                        .on(FS_VOLUME.ID.eq(FS_META_VOLUME.FS_VOLUME_ID))
                        .and(FS_VOLUME.VOLUME_TYPE.eq(fsVolumeType.getId()));
            }

            // The caller is iterating over each meta in sequence and maintaining a tracker, so we need
            // to order by meta ID.
            return selectJoinStep.where(conditions)
                    .orderBy(FS_META_VOLUME.META_ID.asc())
                    .limit(offset, limit)
                    .fetch()
                    .map((Record2<Long, Integer> rec) -> mapRecordToDataVolume(context, rec));
        });
        return ResultPage.createCriterialBasedList(list, criteria);
    }

    /**
     * Return the meta data volumes for a meta id.
     */
    @Override
    public DataVolume findDataVolume(final long metaId) {
        return JooqUtil.contextResult(fsDataStoreDbConnProvider, context ->
                findDataVolume(context, metaId));
    }

    /**
     * Return the meta data volumes for a meta id.
     */
    DataVolume findDataVolume(final DSLContext context, final long metaId) {

        final DataVolume dataVolume = context.select(FS_META_VOLUME.META_ID,
                        FS_META_VOLUME.FS_VOLUME_ID)
                .from(FS_META_VOLUME)
                .where(FS_META_VOLUME.META_ID.eq(metaId))
                .fetchOptional()
                .map(rec -> mapRecordToDataVolume(context, rec))
                .orElse(null);
        LOGGER.debug("findDataVolume - metaId: {}, dataVolume: {}", metaId, dataVolume);
        return dataVolume;
    }

    @Override
    public List<DataVolume> findDataVolumes(final Collection<Long> metaIds) {
        if (NullSafe.hasItems(metaIds)) {
            final List<DataVolume> dataVolumes = JooqUtil.contextResult(
                    fsDataStoreDbConnProvider, context -> context
                            .select(FS_META_VOLUME.META_ID, FS_META_VOLUME.FS_VOLUME_ID)
                            .from(FS_META_VOLUME)
                            .where(FS_META_VOLUME.META_ID.in(metaIds))
                            .fetch()
                            .map((Record2<Long, Integer> rec) -> mapRecordToDataVolume(context, rec)));
            LOGGER.debug("findDataVolumes - metaIds: {}, dataVolumes: {}", metaIds, dataVolumes);
            return dataVolumes;
        } else {
            return Collections.emptyList();
        }
    }

    @Override
    public List<DataVolume> findDataVolumesMissingS3Locations(final FsVolumeType volumeType,
                                                               final int limit) {
        return findDataVolumesMissingS3Locations(volumeType, null, limit);
    }

    @Override
    public List<DataVolume> findDataVolumesMissingS3Locations(final FsVolumeType volumeType,
                                                               final long minMetaId,
                                                               final int limit) {
        Objects.requireNonNull(volumeType);
        if (minMetaId < 0 || limit <= 0) {
            return Collections.emptyList();
        }
        return findDataVolumesMissingS3Locations(volumeType, Long.valueOf(minMetaId), limit);
    }

    private List<DataVolume> findDataVolumesMissingS3Locations(final FsVolumeType volumeType,
                                                               final Long minMetaId,
                                                               final int limit) {
        return JooqUtil.contextResult(fsDataStoreDbConnProvider, context -> context
                .select(FS_META_VOLUME.META_ID, FS_META_VOLUME.FS_VOLUME_ID)
                .from(FS_META_VOLUME)
                .innerJoin(FS_VOLUME)
                .on(FS_META_VOLUME.FS_VOLUME_ID.eq(FS_VOLUME.ID))
                .where(FS_VOLUME.VOLUME_TYPE.eq(volumeType.getId()))
                .and(minMetaId == null
                        ? DSL.noCondition()
                        : FS_META_VOLUME.META_ID.greaterThan(minMetaId))
                .andNotExists(context.selectOne()
                        .from(stroom.data.store.impl.fs.db.jooq.tables.FsMetaS3Location.FS_META_S3_LOCATION)
                        .where(stroom.data.store.impl.fs.db.jooq.tables.FsMetaS3Location.FS_META_S3_LOCATION.META_ID
                                .eq(FS_META_VOLUME.META_ID)))
                .orderBy(FS_META_VOLUME.META_ID)
                .limit(limit)
                .fetch()
                .map((Record2<Long, Integer> rec) -> mapRecordToDataVolume(context, rec)));
    }

    @Override
    public List<DataVolume> findBatch(final long minId,
                                      final Long maxId,
                                      final FsVolumeType volumeType,
                                      final int batchSize) {

        if ((maxId != null && maxId < minId)
            || batchSize <= 0) {
            return Collections.emptyList();
        } else {
            Objects.requireNonNull(volumeType);
            if (minId < 0) {
                throw new IllegalArgumentException("minId must be >= 0");
            }

            final List<DataVolume> dataVolumes = JooqUtil.contextResult(
                    fsDataStoreDbConnProvider, context -> {
                        @SuppressWarnings("VariableTypeCanBeExplicit")
                        var selectStep = context
                                .select(FS_META_VOLUME.META_ID, FS_META_VOLUME.FS_VOLUME_ID)
                                .from(FS_META_VOLUME)
                                .innerJoin(FS_VOLUME)
                                .on(FS_META_VOLUME.FS_VOLUME_ID.eq(FS_VOLUME.ID))
                                .where(FS_VOLUME.VOLUME_TYPE.eq(volumeType.getId()))
                                .and(FS_META_VOLUME.META_ID.greaterOrEqual(minId));

                        if (maxId != null) {
                            selectStep = selectStep.and(FS_META_VOLUME.META_ID.lessOrEqual(maxId));
                        }
                        return selectStep
                                .orderBy(FS_META_VOLUME.META_ID)
                                .limit(batchSize)
                                .fetch()
                                .map((Record2<Long, Integer> rec) ->
                                        mapRecordToDataVolume(context, rec));
                    });
            LOGGER.debug("findBatch - minId: {}, maxId: {}, volumeType: {}, batchSize: {}",
                    minId, maxId, volumeType, batchSize);
            return dataVolumes;
        }
    }

    private DataVolume mapRecordToDataVolume(final DSLContext context,
                                             final Record2<Long, Integer> rec) {
        final long metaId = rec.get(FS_META_VOLUME.META_ID); // NOT_NULL
        final int volumeId = rec.get(FS_META_VOLUME.FS_VOLUME_ID); // NOT_NULL
        Objects.requireNonNull(context);
        final FsVolume volume = fsVolumeCache.get(context, volumeId);
        Objects.requireNonNull(volume, () -> LogUtil.message(
                "Volume not found for volumeId: {}, metaId: {}", volumeId, metaId));
        return new DataVolumeImpl(metaId, volume);
    }

    DataVolume createDataVolume(final DSLContext context,
                                final long metaId,
                                final FsVolume volume) {
        context.insertInto(FS_META_VOLUME, FS_META_VOLUME.META_ID, FS_META_VOLUME.FS_VOLUME_ID)
                .values(metaId, volume.getId())
                .execute();
        return new DataVolumeImpl(metaId, volume);
    }

    @Override
    public DataVolume createDataVolume(final long metaId, final FsVolume volume) {
        return JooqUtil.contextResult(fsDataStoreDbConnProvider, context ->
                createDataVolume(context, metaId, volume));
    }

    @Override
    public int delete(final Collection<Long> metaIdList) {
        if (NullSafe.hasItems(metaIdList)) {
            final Integer count = JooqUtil.contextResult(fsDataStoreDbConnProvider, context -> context
                    .deleteFrom(FS_META_VOLUME)
                    .where(FS_META_VOLUME.META_ID.in(metaIdList))
                    .execute());
            LOGGER.debug("delete - metaIdList: {}, count: {}", metaIdList, count);
            return count;
        } else {
            return 0;
        }
    }


    // --------------------------------------------------------------------------------


    private record DataVolumeImpl(long metaId, FsVolume volume) implements DataVolume {

        private DataVolumeImpl {
            Objects.requireNonNull(volume);
        }

        @Override
        public boolean equals(final Object o) {
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            final DataVolumeImpl that = (DataVolumeImpl) o;
            return metaId == that.metaId
                   && Objects.equals(volume.getId(), that.volume.getId());
        }

        @Override
        public int hashCode() {
            return Objects.hash(metaId, volume.getId());
        }
    }
}
