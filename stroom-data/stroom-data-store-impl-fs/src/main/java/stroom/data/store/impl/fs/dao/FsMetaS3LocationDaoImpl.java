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

package stroom.data.store.impl.fs.dao;


import stroom.aws.s3.shared.S3Location;
import stroom.data.store.impl.fs.FsMetaS3LocationDao;
import stroom.data.store.impl.fs.db.FsDataStoreDbConnProvider;
import stroom.data.store.impl.fs.db.jooq.tables.FsMetaS3Location;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.S3LocationDataVolume;
import stroom.db.util.JooqUtil;
import stroom.meta.shared.SimpleMeta;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import org.jooq.DSLContext;
import org.jooq.Query;
import org.jooq.Record5;
import org.jspecify.annotations.NonNull;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Gatherers;

import static stroom.data.store.impl.fs.db.jooq.tables.FsMetaS3Location.FS_META_S3_LOCATION;

public class FsMetaS3LocationDaoImpl implements FsMetaS3LocationDao {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FsMetaS3LocationDaoImpl.class);

    private final FsDataStoreDbConnProvider fsDataStoreDbConnProvider;
    private final DataVolumeDaoImpl dataVolumeDaoImpl;

    @Inject
    FsMetaS3LocationDaoImpl(final FsDataStoreDbConnProvider fsDataStoreDbConnProvider,
                            final DataVolumeDaoImpl dataVolumeDaoImpl) {
        this.fsDataStoreDbConnProvider = fsDataStoreDbConnProvider;
        this.dataVolumeDaoImpl = dataVolumeDaoImpl;
    }

    @Override
    public void create(final SimpleMeta meta, final DataVolume dataVolume, final S3Location s3Location) {
        JooqUtil.context(fsDataStoreDbConnProvider, context ->
                createLocations(meta.getId(), Set.of(s3Location), context, dataVolume));
    }

    @Override
    public void tryCreate(final SimpleMeta meta, final DataVolume dataVolume, final S3Location s3Location) {
        try {
            JooqUtil.context(fsDataStoreDbConnProvider, context ->
                    createLocations(meta.getId(), Set.of(s3Location), context, dataVolume));
        } catch (final Exception e) {
            if (JooqUtil.isDuplicateKeyException(e)) {
                // Just swallow
                LOGGER.debug("tryCreate() - Location already exists, doing nothing, meta: {}, " +
                             "dataVolume: {}, s3Location: {}",
                        meta, dataVolume, s3Location);
            } else {
                throw e;
            }
        }
    }

    @Override
    public void createBatch(final List<S3LocationDataVolume> dataVolumes) {
        if (NullSafe.isEmptyCollection(dataVolumes)) {
            return;
        }
        final int locationCount = dataVolumes.stream()
                .mapToInt(dataVolume -> dataVolume.s3Locations().size())
                .sum();
        LOGGER.debug("createBatch() - Inserting {} S3 location records", locationCount);
        JooqUtil.context(fsDataStoreDbConnProvider, context -> {
            @SuppressWarnings("VariableTypeCanBeExplicit")
            var insert = context.insertInto(
                    FS_META_S3_LOCATION,
                    FS_META_S3_LOCATION.META_ID,
                    FS_META_S3_LOCATION.S3_REGION,
                    FS_META_S3_LOCATION.S3_BUCKET,
                    FS_META_S3_LOCATION.S3_KEY);
            for (final S3LocationDataVolume dataVolume : dataVolumes) {
                for (final S3Location s3Location : dataVolume.s3Locations()) {
                    insert = insert.values(
                            dataVolume.metaId(),
                            s3Location.getRegionName(),
                            s3Location.getBucketName(),
                            s3Location.getKey());
                }
            }
            // Use a no-op update rather than onDuplicateKeyIgnore(). The latter may be rendered
            // as INSERT IGNORE on MySQL, which can suppress errors other than duplicate keys.
            insert.onDuplicateKeyUpdate()
                    .set(FS_META_S3_LOCATION.META_ID, FS_META_S3_LOCATION.META_ID)
                    .execute();
        });
    }

    @Override
    public S3LocationDataVolume create(final long metaId,
                                       final FsVolume fsVolume,
                                       final Set<S3Location> s3Locations) {

        Objects.requireNonNull(fsVolume);
        return JooqUtil.transactionResult(fsDataStoreDbConnProvider, txnContext -> {
            // Ensure the link to the volume
            DataVolume dataVolume = dataVolumeDaoImpl.findDataVolume(txnContext, metaId);
            if (dataVolume == null) {
                dataVolume = dataVolumeDaoImpl.createDataVolume(txnContext, metaId, fsVolume);
            }

            if (NullSafe.hasItems(s3Locations)) {
                return createLocations(metaId, s3Locations, txnContext, dataVolume);
            } else {
                return new S3LocationDataVolume(dataVolume, Collections.emptySet());
            }
        });
    }

    private static @NonNull S3LocationDataVolume createLocations(final long metaId,
                                                                 final Set<S3Location> s3Locations,
                                                                 final DSLContext txnContext,
                                                                 final DataVolume dataVolume) {
        final List<S3Location> s3LocationList = List.copyOf(s3Locations);
        @SuppressWarnings("VariableTypeCanBeExplicit")
        var insert = txnContext.insertInto(
                FS_META_S3_LOCATION,
                FS_META_S3_LOCATION.META_ID,
                FS_META_S3_LOCATION.S3_REGION,
                FS_META_S3_LOCATION.S3_BUCKET,
                FS_META_S3_LOCATION.S3_KEY);

        for (final S3Location s3Location : s3LocationList) {
            insert = insert.values(
                    metaId,
                    s3Location.getRegionName(),
                    s3Location.getBucketName(),
                    s3Location.getKey());
        }
        insert.execute();
        LOGGER.debug("createLocations() - Created locations for metaId: {}, dataVolume: {}, s3LocationList: {}",
                metaId, dataVolume, s3LocationList);
        return new S3LocationDataVolume(dataVolume, s3Locations);
    }

    @Override
    public @NonNull Set<S3Location> getS3LocationDataVolume(final DataVolume dataVolume) {
        Objects.requireNonNull(dataVolume);
        final List<S3Location> list = JooqUtil.contextResult(
                        fsDataStoreDbConnProvider, context -> context
                                .select(FS_META_S3_LOCATION.ID,
                                        FS_META_S3_LOCATION.META_ID,
                                        FS_META_S3_LOCATION.S3_REGION,
                                        FS_META_S3_LOCATION.S3_BUCKET,
                                        FS_META_S3_LOCATION.S3_KEY)
                                .from(FS_META_S3_LOCATION)
                                .where(FS_META_S3_LOCATION.META_ID.eq(dataVolume.metaId()))
                                .fetch())
                .map(this::mapRecordToS3Location);
        final Set<S3Location> s3Locations = NullSafe.asSet(list);
        LOGGER.debug("getS3Locations() - dataVolume: {}, s3Locations: {}", dataVolume, s3Locations);
        return s3Locations;
    }

    @Override
    public int delete(final Collection<Long> metaIds) {
        LOGGER.debug(() -> LogUtil.message("delete() - Deleting {} metaIds {}",
                metaIds.size(), LogUtil.getSample(metaIds, 10)));
        if (NullSafe.hasItems(metaIds)) {
            try {
                final int count = JooqUtil.contextResult(fsDataStoreDbConnProvider, context -> context
                        .delete(FS_META_S3_LOCATION)
                        .where(FS_META_S3_LOCATION.META_ID.in(metaIds))
                        .execute());
                LOGGER.debug(() -> LogUtil.message("delete () - metaIds: {}, count: {}",
                        LogUtil.getSample(metaIds, 10), count));
                return count;
            } catch (final Exception e) {
                final String msg = LogUtil.message("Error deleting {} metaIds {}",
                        metaIds.size(), LogUtil.getSample(metaIds, 10));
                LOGGER.error(msg, e);
                throw new RuntimeException(msg, e);
            }
        } else {
            return 0;
        }
    }

    @Override
    public int delete(final Long metaId, final Collection<S3Location> s3Locations) {
        final int count;
        if (NullSafe.hasItems(s3Locations)) {
            count = JooqUtil.contextResult(fsDataStoreDbConnProvider, context -> {
                // Use a batch size in case we get a meta with lots of s3 locations
                return s3Locations.stream()
                        .gather(Gatherers.windowFixed(50))
                        .mapToInt(locationsBatch -> {
                            final List<Query> queries = locationsBatch.stream()
                                    .map(s3Location -> (Query) context
                                            .delete(FsMetaS3Location.FS_META_S3_LOCATION)
                                            .where(FsMetaS3Location.FS_META_S3_LOCATION.META_ID
                                                    .eq(metaId)
                                                    .and(FsMetaS3Location.FS_META_S3_LOCATION.S3_REGION
                                                            .eq(s3Location.getRegionName()))
                                                    .and(FsMetaS3Location.FS_META_S3_LOCATION.S3_BUCKET
                                                            .eq(s3Location.getBucketName()))
                                                    .and(FsMetaS3Location.FS_META_S3_LOCATION.S3_KEY
                                                            .eq(s3Location.getKey()))))
                                    .toList();
                            // Do it as a batch query to reduce jdbc calls. Don't have to worry about batch size
                            // as one meta
                            final int[] counts = context.batch(queries)
                                    .execute();
                            return Arrays.stream(counts).sum();
                        })
                        .sum();
            });
        } else {
            count = 0;
        }
        LOGGER.debug("delete () - metaId: {}, count: {}", metaId, count);
        return count;
    }

//    private S3LocationDataVolume mapRecordToMetaS3Location(final Record5<Long, Long, String, String, String> rec) {
//        Objects.requireNonNull(rec);
//        final S3LocationDataVolume s3LocationDataVolume = new S3LocationDataVolume(
//                rec.get(FS_META_S3_LOCATION.META_ID), rec.get(FS_META_S3_LOCATION.ID),
//                new S3Location(
//                        rec.get(FS_META_S3_LOCATION.S3_REGION),
//                        rec.get(FS_META_S3_LOCATION.S3_BUCKET),
//                        rec.get(FS_META_S3_LOCATION.S3_KEY)));
//        LOGGER.debug("mapRecordToMetaS3Location() - rec: {}, metaS3Location: {}", rec, s3LocationDataVolume);
//        return s3LocationDataVolume;
//    }

    private S3Location mapRecordToS3Location(final Record5<Long, Long, String, String, String> rec) {
        Objects.requireNonNull(rec);
        final S3Location s3Location = new S3Location(
                rec.get(FS_META_S3_LOCATION.S3_REGION),
                rec.get(FS_META_S3_LOCATION.S3_BUCKET),
                rec.get(FS_META_S3_LOCATION.S3_KEY));
        LOGGER.debug("mapRecordToMetaS3Location() - rec: {}, s3Location: {}", rec, s3Location);
        return s3Location;
    }
}
