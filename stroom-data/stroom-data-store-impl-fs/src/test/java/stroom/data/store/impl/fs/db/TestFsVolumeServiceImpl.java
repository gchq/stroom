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

package stroom.data.store.impl.fs.db;


import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.cache.impl.CacheManagerImpl;
import stroom.data.store.api.FsVolumeGroupService;
import stroom.data.store.impl.fs.FsVolumeConfig;
import stroom.data.store.impl.fs.FsVolumeDao;
import stroom.data.store.impl.fs.FsVolumeGroupDao;
import stroom.data.store.impl.fs.FsVolumeGroupServiceImpl;
import stroom.data.store.impl.fs.FsVolumeService;
import stroom.data.store.impl.fs.FsVolumeServiceImpl;
import stroom.data.store.impl.fs.FsVolumeStateDao;
import stroom.data.store.impl.fs.S3VolumeClientKeys;
import stroom.data.store.impl.fs.StoreImpl;
import stroom.data.store.impl.fs.StreamStore;
import stroom.data.store.impl.fs.dao.FsVolumeDaoImpl;
import stroom.data.store.impl.fs.dao.FsVolumeGroupDaoImpl;
import stroom.data.store.impl.fs.dao.FsVolumeStateDaoImpl;
import stroom.data.store.impl.fs.shared.FindFsVolumeCriteria;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolume.VolumeUseStatus;
import stroom.data.store.impl.fs.shared.FsVolumeGroup;
import stroom.data.store.impl.fs.shared.FsVolumeState;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.data.store.impl.fs.shared.ValidationResult;
import stroom.node.api.NodeInfo;
import stroom.node.mock.MockNodeInfo;
import stroom.security.api.SecurityContext;
import stroom.security.mock.MockSecurityContext;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.test.common.util.db.DbTestUtil;
import stroom.test.common.util.test.StroomUnitTest;
import stroom.util.io.FileUtil;
import stroom.util.io.PathCreator;
import stroom.util.io.SimplePathCreator;
import stroom.util.io.capacity.HasCapacitySelectorFactory;
import stroom.util.shared.PermissionException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestFsVolumeServiceImpl extends StroomUnitTest {

    private static final String S3_SETTINGS = """
            {"region": "eu-west-2", "bucketName": "my-bucket"}""";
    private static final AwsIdentity S3_KEY = AwsIdentity.builder()
            .source(AwsIdentitySource.CREDENTIAL)
            .credentialName("s3-key")
            .build();

    //    private static final Path DEFAULT_VOLUMES_PATH;
//    private static final Path DEFAULT_STREAM_VOLUME_PATH;
//
//    static {
//        DEFAULT_VOLUMES_PATH = tempDir.resolve("volumes");
//        DEFAULT_STREAM_VOLUME_PATH = DEFAULT_VOLUMES_PATH.resolve("defaultStreamVolume");
//    }
//
//    private final FsVolume public1a = FsVolume.create(
//            FileUtil.getCanonicalPath(tempDir.resolve("PUBLIC_1A")),
//            FsVolumeState.create(0, 1000));
//    private final FsVolume public1b = FsVolume.create(
//            FileUtil.getCanonicalPath(tempDir.resolve("PUBLIC_1A")),
//            FsVolumeState.create(0, 1000));
//    private final FsVolume public2a = FsVolume.create(
//            FileUtil.getCanonicalPath(tempDir.resolve("PUBLIC_2A")),
//            FsVolumeState.create(0, 1000));
//    private final FsVolume public2b = FsVolume.create(
//            FileUtil.getCanonicalPath(tempDir.resolve("PUBLIC_2B")),
//            FsVolumeState.create(0, 1000));
//    //    private final SecurityContext securityContext = new MockSecurityContext();
    /// /    private FileSystemVolumeConfig volumeConfig = new FileSystemVolumeConfig();
    private FsVolumeService volumeService = null;
    private FsVolumeGroupService volumeGroupService = null;

    @TempDir
    static Path tempDir;
    @Mock
    private StoreImpl mockStoreImpl;
    @Mock
    private StreamStore mockStreamStore;
    @Mock
    private AwsIdentityResolver mockAwsIdentityResolver;
    @Mock
    private S3VolumeClientKeys mockS3VolumeClientKeys;

    @BeforeEach
    void init() {
        // Only checkCurrentUserCanUse is stubbed, so the rule for when it is called is the real one.
        Mockito.lenient()
                .doCallRealMethod()
                .when(mockAwsIdentityResolver)
                .checkCurrentUserCanUseIfChanged(Mockito.any(), Mockito.any(), Mockito.anyBoolean());
//        deleteDefaultVolumesDir();

//        final List<FileVolume> volumeList = new ArrayList<>();
//        volumeList.add(public1a);
//        volumeList.add(public1b);
//        volumeList.add(public2a);
//        volumeList.add(public2b);

        final SecurityContext securityContext = new MockSecurityContext();
        final NodeInfo nodeInfo = new MockNodeInfo();

        final FsDataStoreDbConnProvider fsDataStoreDbConnProvider = DbTestUtil.getTestDbDatasource(
                new FsDataStoreDbModule(), new DataStoreServiceDbConfig());

        final FsVolumeDao fsVolumeDao = new FsVolumeDaoImpl(fsDataStoreDbConnProvider);
        final FsVolumeGroupDao fsVolumeGroupDao = new FsVolumeGroupDaoImpl(fsDataStoreDbConnProvider);
        volumeGroupService = new FsVolumeGroupServiceImpl(
                fsVolumeGroupDao,
                securityContext,
                FsVolumeConfig::new,
                null);
        final FsVolumeStateDao fsVolumeStateDao = new FsVolumeStateDaoImpl(fsDataStoreDbConnProvider);
        final PathCreator pathCreator = new SimplePathCreator(() -> tempDir, () -> tempDir);
        volumeService = new FsVolumeServiceImpl(
                fsVolumeDao,
                volumeGroupService,
                fsVolumeStateDao,
                securityContext,
                FsVolumeConfig::new,
                null,
                null,
                null,
                pathCreator,
                mockStoreImpl,
                nodeInfo,
                new SimpleTaskContextFactory(),
                new HasCapacitySelectorFactory(),
                new CacheManagerImpl(),
                mockS3VolumeClientKeys,
                mockAwsIdentityResolver);
        Mockito.when(mockStoreImpl.getStreamStore(Mockito.any(FsVolumeType.class)))
                .thenReturn(mockStreamStore);
        Mockito.when(mockStreamStore.validateVolume(Mockito.any(FsVolume.class), Mockito.any(), Mockito.any()))
                .thenReturn(ValidationResult.ok());

//        volumeService.volumeList = volumeList;
    }

    @Test
    void test() {
        List<FsVolume> list = volumeService.find(FindFsVolumeCriteria.matchAll())
                .getValues();
        list.forEach(v -> volumeService.delete(v.getId()));

        list = volumeService.find(FindFsVolumeCriteria.matchAll())
                .getValues();
        assertThat(list.size())
                .isZero();

        // Create
        final FsVolumeGroup volumeGroup = volumeGroupService.create("My Volume");
        final FsVolume public1a = FsVolume.create(
                volumeGroup,
                FileUtil.getCanonicalPath(tempDir.resolve("PUBLIC_1A")),
                FsVolumeState.create(0, 1000));
        FsVolume fileVolume = volumeService.create(public1a)
                .copy()
                .byteLimit(2000000L)
                .build();

        // Update
        fileVolume = volumeService.update(fileVolume);

        // Find
        list = volumeService.find(FindFsVolumeCriteria.matchAll())
                .getValues();
        assertThat(list.size()).isOne();
        assertThat(list.getFirst()).isEqualTo(fileVolume);

        // Fetch
        assertThat(volumeService.fetch(fileVolume.getId()))
                .isEqualTo(fileVolume);

        // Delete
        final int count = volumeService.delete(fileVolume.getId());
        assertThat(count).isOne();
        list = volumeService.find(FindFsVolumeCriteria.matchAll())
                .getValues();
        assertThat(list.size())
                .isZero();
    }


    @Test
    void s3VolumeKeepsItsAwsIdentity() {
        final FsVolume created = volumeService.create(s3Volume(S3_KEY));

        assertThat(created.getAwsIdentity()).isEqualTo(S3_KEY);
        assertThat(volumeService.fetch(created.getId()).getAwsIdentity()).isEqualTo(S3_KEY);
        Mockito.verify(mockAwsIdentityResolver).checkCurrentUserCanUse(S3_KEY);

        final AwsIdentity profile = AwsIdentity.builder()
                .source(AwsIdentitySource.PROFILE)
                .profileName("s3-writer")
                .build();
        final FsVolume updated = volumeService.update(volumeService.fetch(created.getId()).copy()
                .awsIdentity(profile)
                .build());
        assertThat(volumeService.fetch(updated.getId()).getAwsIdentity()).isEqualTo(profile);

        final FsVolume cleared = volumeService.update(volumeService.fetch(created.getId()).copy()
                .awsIdentity(null)
                .build());
        assertThat(volumeService.fetch(cleared.getId()).getAwsIdentity()).isNull();
    }

    /// The volume is used as the processing user, so whoever saves it must be able to use its
    /// credential.
    @Test
    void s3VolumeIsNotSavedIfTheUserMayNotUseItsCredential() {
        Mockito.doThrow(new PermissionException(null, "Unable to use credential 's3-key'."))
                .when(mockAwsIdentityResolver).checkCurrentUserCanUse(S3_KEY);
        final int before = volumeService.find(FindFsVolumeCriteria.matchAll()).getValues().size();

        assertThatThrownBy(() -> volumeService.create(s3Volume(S3_KEY)))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("s3-key");
        assertThat(volumeService.find(FindFsVolumeCriteria.matchAll()).getValues().size()).isEqualTo(before);
    }

    /// Another user may change a volume's status without Use on its credential, but not where the
    /// credential is sent.
    @Test
    void credentialIsCheckedWhenWhereItIsSentChanges() {
        final FsVolume created = volumeService.create(s3Volume(S3_KEY));
        Mockito.verify(mockAwsIdentityResolver).checkCurrentUserCanUse(S3_KEY);
        Mockito.clearInvocations(mockAwsIdentityResolver);
        Mockito.doThrow(new PermissionException(null, "Unable to use credential 's3-key'."))
                .when(mockAwsIdentityResolver).checkCurrentUserCanUse(Mockito.any());

        volumeService.update(volumeService.fetch(created.getId()).copy()
                .status(VolumeUseStatus.INACTIVE)
                .build());
        Mockito.verify(mockAwsIdentityResolver, Mockito.never()).checkCurrentUserCanUse(Mockito.any());

        final FsVolume otherEndpoint = volumeService.fetch(created.getId()).copy()
                .s3ClientConfigData("""
                        {"region": "eu-west-2", "bucketName": "my-bucket", "endpointOverride": "https://elsewhere"}""")
                .build();
        assertThatThrownBy(() -> volumeService.update(otherEndpoint))
                .isInstanceOf(PermissionException.class);
        final FsVolume withRole = volumeService.fetch(created.getId()).copy()
                .awsIdentity(S3_KEY.copy().roleArn("arn:aws:iam::123456789012:role/Other").build())
                .build();
        assertThatThrownBy(() -> volumeService.update(withRole))
                .isInstanceOf(PermissionException.class);
        assertThat(volumeService.fetch(created.getId()).getAwsIdentity()).isEqualTo(S3_KEY);
        assertThat(volumeService.fetch(created.getId()).getS3ClientConfigData()).isEqualTo(S3_SETTINGS);
    }

    @Test
    void anotherCredentialIsChecked() {
        final FsVolume created = volumeService.create(s3Volume(S3_KEY));
        Mockito.doThrow(new PermissionException(null, "Unable to use credential 'other-key'."))
                .when(mockAwsIdentityResolver).checkCurrentUserCanUse(Mockito.argThat(identity ->
                        "other-key".equals(identity.getCredentialName())));

        final FsVolume otherKey = volumeService.fetch(created.getId()).copy()
                .awsIdentity(S3_KEY.copy().credentialName("other-key").build())
                .build();
        assertThatThrownBy(() -> volumeService.update(otherKey))
                .isInstanceOf(PermissionException.class);
        assertThat(volumeService.fetch(created.getId()).getAwsIdentity()).isEqualTo(S3_KEY);
    }

    /// An identity that could not be read refuses the volume. The dialog shows it as none, so saving
    /// it unchanged must not drop it and lift the refusal.
    @Test
    void unreadableIdentityIsNotDroppedBySaving() {
        final AwsIdentity unreadable = AwsIdentity.builder().build();
        final FsVolume created = volumeService.create(s3Volume(unreadable));
        final FsVolume statusOnly = volumeService.fetch(created.getId()).copy()
                .status(VolumeUseStatus.INACTIVE)
                .awsIdentity(null)
                .build();

        assertThatThrownBy(() -> volumeService.update(statusOnly))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("could not be read");
        assertThat(volumeService.fetch(created.getId()).getAwsIdentity()).isEqualTo(unreadable);

        final FsVolume chosenAgain = volumeService.update(statusOnly.copy().awsIdentity(S3_KEY).build());
        assertThat(volumeService.fetch(chosenAgain.getId()).getAwsIdentity()).isEqualTo(S3_KEY);
    }

    @Test
    void standardVolumeHasNoAwsIdentity() {
        final FsVolume standard = FsVolume.builder()
                .volumeGroup(volumeGroupService.create("Group " + UUID.randomUUID()))
                .path(FileUtil.getCanonicalPath(tempDir.resolve("standard-" + UUID.randomUUID())))
                .volumeState(FsVolumeState.create(0, 1000))
                .awsIdentity(S3_KEY)
                .build();

        final FsVolume created = volumeService.create(standard);

        assertThat(created.getAwsIdentity()).isNull();
        assertThat(volumeService.fetch(created.getId()).getAwsIdentity()).isNull();
        // No identity, so no credential to check.
        Mockito.verify(mockAwsIdentityResolver, Mockito.never()).checkCurrentUserCanUse(Mockito.notNull());
    }

    private FsVolume s3Volume(final AwsIdentity identity) {
        return FsVolume.builder()
                .volumeGroup(volumeGroupService.create("Group " + UUID.randomUUID()))
                .volumeType(FsVolumeType.S3_V1)
                .volumeState(FsVolumeState.create(0, 1000))
                .s3ClientConfigData(S3_SETTINGS)
                .awsIdentity(identity)
                .build();
    }

//    @Test
//    void testNode1aNodeWithCacheAndSomePuckerLocalStorage() {
//        final Set<FileVolume> call1 = volumeService.getStreamVolumeSet(node1a);
//        final Set<FileVolume> call2 = volumeService.getStreamVolumeSet(node1a);
//        assertThat(call1.size()).isEqualTo(2);
//        assertThat(call2.size()).isEqualTo(2);
//
//        // Check that we only write once in a rack
//        assertThat(call1.contains(public1a) ^ call1.contains(public1b)).isTrue();
//        assertThat(call1.contains(public2a) ^ call1.contains(public2b)).isTrue();
//        assertThat(call2.contains(public1a) ^ call2.contains(public1b)).isTrue();
//        assertThat(call2.contains(public2a) ^ call2.contains(public2b)).isTrue();
//
//        // Check that we round robin OK
//        assertThat(call1.contains(public2a) ^ call2.contains(public2a)).isTrue();
//        assertThat(call1.contains(public2b) ^ call2.contains(public2b)).isTrue();
//    }
//
//    @Test
//    void testNode1cNodeWithNoStorage() {
//        final Set<FileVolume> call1 = volumeService.getStreamVolumeSet(node1c);
//        final Set<FileVolume> call2 = volumeService.getStreamVolumeSet(node1c);
//        assertThat(call1.size()).isEqualTo(2);
//        assertThat(call2.size()).isEqualTo(2);
//
//        // Check that we only write once in a rack
//        assertThat(call1.contains(public1a) ^ call1.contains(public1b)).isTrue();
//        assertThat(call1.contains(public2a) ^ call1.contains(public2b)).isTrue();
//        assertThat(call2.contains(public1a) ^ call2.contains(public1b)).isTrue();
//        assertThat(call2.contains(public2a) ^ call2.contains(public2b)).isTrue();
//
//        // Check that we round robin OK
//        assertThat(call1.contains(public1a) ^ call2.contains(public1a)).isTrue();
//        assertThat(call1.contains(public1b) ^ call2.contains(public1b)).isTrue();
//        assertThat(call1.contains(public2a) ^ call2.contains(public2a)).isTrue();
//        assertThat(call1.contains(public2b) ^ call2.contains(public2b)).isTrue();
//    }
//
//    @Test
//    void testNode2aNodeWithNoCache() {
//        final Set<FileVolume> call1 = volumeService.getStreamVolumeSet(node2a);
//        final Set<FileVolume> call2 = volumeService.getStreamVolumeSet(node2a);
//        assertThat(call1.size()).isEqualTo(2);
//        assertThat(call2.size()).isEqualTo(2);
//
//        // Check that we only write once in a rack
//        assertThat(call1.contains(public1a) ^ call1.contains(public1b)).isTrue();
//        assertThat(call1.contains(public2a) ^ call1.contains(public2b)).isTrue();
//        assertThat(call2.contains(public1a) ^ call2.contains(public1b)).isTrue();
//        assertThat(call2.contains(public2a) ^ call2.contains(public2b)).isTrue();
//
//        // Check that we round robin OK on rack 1
//        assertThat(call1.contains(public1a) ^ call2.contains(public1a)).isTrue();
//        assertThat(call1.contains(public1b) ^ call2.contains(public1b)).isTrue();
//    }
//
//    @Test
//    void testStartup_Disabled() {
//        volumeConfig.setCreateDefaultOnStart(false);
//
//        assertThat(volumeService.saveCalled).isFalse();
//        assertThat(Files.exists(DEFAULT_INDEX_VOLUME_PATH)).isFalse();
//        assertThat(Files.exists(DEFAULT_STREAM_VOLUME_PATH)).isFalse();
//    }
//
//    @Test
//    void testStartup_EnabledExistingVolumes() {
//        volumeConfig.setCreateDefaultOnStart(true);
//
//        assertThat(volumeService.saveCalled).isFalse();
//        assertThat(Files.exists(DEFAULT_INDEX_VOLUME_PATH)).isFalse();
//        assertThat(Files.exists(DEFAULT_STREAM_VOLUME_PATH)).isFalse();
//    }
//
//    @Test
//    void testStartup_EnabledNoExistingVolumes() {
//        volumeConfig.setCreateDefaultOnStart(true);
//        volumeService.volumeList.clear();
//        volumeService.getStreamVolumeSet(node1a);
//        volumeService.startup();
//
//        assertThat(volumeService.saveCalled).isTrue();
//        //make sure both paths have been saved
//        assertThat(volumeService.savedVolumes.stream()
//                .map(FileVolume::getOrCreatePath)
//                .filter(path -> path.equals(FileUtil.getCanonicalPath(DEFAULT_INDEX_VOLUME_PATH)) ||
//                        path.equals(FileUtil.getCanonicalPath(DEFAULT_STREAM_VOLUME_PATH)))
//                .count()).isEqualTo(2);
//        assertThat(Files.exists(DEFAULT_INDEX_VOLUME_PATH)).isTrue();
//        assertThat(Files.exists(DEFAULT_STREAM_VOLUME_PATH)).isTrue();
//    }
//
//    private void deleteDefaultVolumesDir() {
//        FileUtil.deleteDir(DEFAULT_STREAM_VOLUME_PATH);
//        FileUtil.deleteDir(DEFAULT_VOLUMES_PATH);
//    }
}
