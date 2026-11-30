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

import stroom.cache.impl.CacheModule;
import stroom.data.store.impl.fs.FsVolumeGroupDao;
import stroom.data.store.impl.fs.FsVolumeStateDao;
import stroom.data.store.impl.fs.db.FsDataStoreDbConnProvider;
import stroom.data.store.impl.fs.db.FsDataStoreDbModule;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FindDataVolumeCriteria;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolume.VolumeUseStatus;
import stroom.data.store.impl.fs.shared.FsVolumeGroup;
import stroom.data.store.impl.fs.shared.FsVolumeState;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.db.util.JooqUtil;
import stroom.security.mock.MockSecurityContextModule;
import stroom.test.common.MockMetricsModule;
import stroom.test.common.util.db.DbTestModule;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Selection;

import com.google.inject.Guice;
import com.google.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static stroom.data.store.impl.fs.db.jooq.tables.FsMetaVolume.FS_META_VOLUME;
import static stroom.data.store.impl.fs.db.jooq.tables.FsVolume.FS_VOLUME;
import static stroom.data.store.impl.fs.db.jooq.tables.FsVolumeGroup.FS_VOLUME_GROUP;
import static stroom.data.store.impl.fs.db.jooq.tables.FsVolumeState.FS_VOLUME_STATE;

class TestDataVolumeDaoImpl {

    private static final long STANDARD_META_ID_1 = 101;
    private static final long STANDARD_META_ID_2 = 102;
    private static final long S3_V1_META_ID = 103;
    private static final long S3_V2_META_ID = 104;

    @Inject
    private DataVolumeDaoImpl dataVolumeDao;
    @Inject
    private FsVolumeDaoImpl fsVolumeDao;
    @Inject
    private FsDataStoreDbConnProvider fsDataStoreDbConnProvider;
    @Inject
    private FsVolumeStateDao volumeStateDao;
    @Inject
    private FsVolumeGroupDao volumeGroupDao;

    private FsVolume standardVolume1;
    private FsVolume standardVolume2;
    private FsVolume s3V1Volume;
    private FsVolume s3V2Volume;

    @BeforeEach
    void beforeEach() {
        Guice.createInjector(
                        new FsDataStoreDaoModule(),
                        new FsDataStoreDbModule(),
                        new MockSecurityContextModule(),
                        new CacheModule(),
                        new MockMetricsModule(),
                        new DbTestModule())
                .injectMembers(this);
        cleanup();

        standardVolume1 = createTestVolume(
                "standardGroup", "/test/standard1", FsVolumeType.STANDARD);
        standardVolume2 = createTestVolume(
                "standardGroup", "/test/standard2", FsVolumeType.STANDARD);
        s3V1Volume = createTestVolume("s3V1Group", null, FsVolumeType.S3_V1);
        s3V2Volume = createTestVolume("s3V2Group", null, FsVolumeType.S3_V2);

        dataVolumeDao.createDataVolume(STANDARD_META_ID_1, standardVolume1);
        dataVolumeDao.createDataVolume(STANDARD_META_ID_2, standardVolume2);
        dataVolumeDao.createDataVolume(S3_V1_META_ID, s3V1Volume);
        dataVolumeDao.createDataVolume(S3_V2_META_ID, s3V2Volume);
    }

    @Test
    void find_shouldReturnAllDataVolumes() {
        final ResultPage<DataVolume> result = dataVolumeDao.find(FindDataVolumeCriteria.matchAll());

        assertThat(result.getValues())
                .extracting(DataVolume::metaId)
                .containsExactlyInAnyOrder(
                        STANDARD_META_ID_1,
                        STANDARD_META_ID_2,
                        S3_V1_META_ID,
                        S3_V2_META_ID);
    }

    @Test
    void find_shouldFilterByVolumeIds() {
        final FindDataVolumeCriteria criteria = createCriteria(
                null,
                selectionOf(standardVolume1.getId(), s3V2Volume.getId()),
                Selection.selectAll(),
                null);

        final ResultPage<DataVolume> result = dataVolumeDao.find(criteria);

        assertThat(result.getValues())
                .extracting(DataVolume::metaId)
                .containsExactlyInAnyOrder(STANDARD_META_ID_1, S3_V2_META_ID);
    }

    @Test
    void find_shouldFilterByMetaIds() {
        final FindDataVolumeCriteria criteria = createCriteria(
                null,
                Selection.selectAll(),
                selectionOf(STANDARD_META_ID_2, S3_V1_META_ID),
                null);

        final ResultPage<DataVolume> result = dataVolumeDao.find(criteria);

        assertThat(result.getValues())
                .extracting(DataVolume::metaId)
                .containsExactlyInAnyOrder(STANDARD_META_ID_2, S3_V1_META_ID);
    }

    @Test
    void find_shouldFilterByVolumeType() {
        final FindDataVolumeCriteria criteria = createCriteria(
                null,
                Selection.selectAll(),
                Selection.selectAll(),
                FsVolumeType.STANDARD);

        final ResultPage<DataVolume> result = dataVolumeDao.find(criteria);

        assertThat(result.getValues())
                .extracting(DataVolume::metaId)
                .containsExactlyInAnyOrder(STANDARD_META_ID_1, STANDARD_META_ID_2);
        assertThat(result.getValues())
                .extracting(DataVolume::getVolumeType)
                .containsOnly(FsVolumeType.STANDARD);
    }

    @Test
    void find_shouldApplyAllCriteria() {
        final FindDataVolumeCriteria criteria = createCriteria(
                null,
                selectionOf(standardVolume1.getId(), s3V1Volume.getId()),
                selectionOf(STANDARD_META_ID_1, STANDARD_META_ID_2, S3_V1_META_ID),
                FsVolumeType.STANDARD);

        final ResultPage<DataVolume> result = dataVolumeDao.find(criteria);

        assertThat(result.getValues())
                .extracting(DataVolume::metaId)
                .containsExactly(STANDARD_META_ID_1);
    }

    @Test
    void find_shouldReturnNoDataVolumesForMatchNone() {
        final ResultPage<DataVolume> result = dataVolumeDao.find(FindDataVolumeCriteria.matchNone());

        assertThat(result.getValues()).isEmpty();
    }

    @Test
    void find_shouldApplyPageRequest() {
        final FindDataVolumeCriteria criteria = createCriteria(
                new PageRequest(0, 2),
                Selection.selectAll(),
                Selection.selectAll(),
                null);

        final ResultPage<DataVolume> result = dataVolumeDao.find(criteria);

        assertThat(result.getValues()).hasSize(2);
        assertThat(result.getPageResponse().getOffset()).isZero();
        assertThat(result.getPageResponse().isExact()).isFalse();
    }

    private void cleanup() {
        JooqUtil.transaction(fsDataStoreDbConnProvider, context -> {
            JooqUtil.deleteAll(context, FS_META_VOLUME);
            JooqUtil.deleteAll(context, FS_VOLUME);
            JooqUtil.deleteAll(context, FS_VOLUME_GROUP);
            JooqUtil.deleteAll(context, FS_VOLUME_STATE);
        });
    }

    private FindDataVolumeCriteria createCriteria(final PageRequest pageRequest,
                                                  final Selection<Integer> volumeIds,
                                                  final Selection<Long> metaIds,
                                                  final FsVolumeType volumeType) {
        return new FindDataVolumeCriteria(
                pageRequest,
                null,
                volumeIds,
                metaIds,
                volumeType);
    }

    @SafeVarargs
    private final <T> Selection<T> selectionOf(final T... values) {
        return new Selection<>(false, Set.of(values));
    }

    private FsVolume createTestVolume(final String volumeGroupName,
                                      final String path,
                                      final FsVolumeType volumeType) {
        final FsVolumeState volumeState = volumeStateDao.create(FsVolumeState.builder()
                .bytesUsed(0L)
                .bytesFree(1_000_000L)
                .bytesTotal(1_000_000L)
                .updateTimeMs(System.currentTimeMillis())
                .build());

        final FsVolumeGroup volumeGroup = volumeGroupDao.getOrCreate(FsVolumeGroup.builder()
                .name(volumeGroupName)
                .stampAudit("test")
                .build());

        final FsVolume volume = FsVolume.builder()
                .volumeGroup(volumeGroup)
                .volumeState(volumeState)
                .path(path)
                .volumeType(volumeType)
                .status(VolumeUseStatus.ACTIVE)
                .byteLimit(1_000_000L)
                .stampAudit("test")
                .build();

        return fsVolumeDao.create(volume);
    }
}
