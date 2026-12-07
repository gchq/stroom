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

import stroom.aws.common.AwsConfig;
import stroom.aws.common.AwsIdentityException;
import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.common.shared.AwsBasicCredentials;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.s3.client.S3ClientKey;
import stroom.aws.s3.client.S3ClientPool;
import stroom.aws.s3.impl.S3Manager;
import stroom.aws.s3.impl.S3ManagerFactory;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeGroup;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.util.shared.PermissionException;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestS3VolumeClientKeys {

    private static final S3ClientConfig SETTINGS = S3ClientConfig.builder()
            .region("eu-west-2")
            .bucketName("my-bucket")
            .build();
    private static final AwsIdentity PROFILE = AwsIdentity.builder()
            .source(AwsIdentitySource.PROFILE)
            .profileName("s3-writer")
            .build();

    private final AwsIdentityResolver resolver = Mockito.mock(AwsIdentityResolver.class);
    private final S3ManagerFactory s3ManagerFactory = Mockito.mock(S3ManagerFactory.class);
    private final S3ClientPool s3ClientPool = Mockito.mock(S3ClientPool.class);
    // The aws configuration the rules and the cache see, which a test may change.
    private AwsConfig awsConfig;

    /// Streams on a volume share its key rather than each looking the credential up.
    @Test
    void keyIsReusedWhileNothingChanges() {
        final ResolvedAwsIdentity resolved = new ResolvedAwsIdentity(
                PROFILE, null, null, "stroom-node1a", "node1a");
        Mockito.when(resolver.resolveForBackground(PROFILE, AwsCaller.S3)).thenReturn(resolved);
        Mockito.when(s3ClientPool.isCurrent(Mockito.any())).thenReturn(true);
        final S3VolumeClientKeys keys = keys(allowed());

        final S3ClientKey first = keys.keyFor(volume(SETTINGS, PROFILE));
        final S3ClientKey second = keys.keyFor(volume(SETTINGS, PROFILE));

        assertThat(second).isSameAs(first);
        Mockito.verify(resolver, Mockito.times(1)).resolveForBackground(PROFILE, AwsCaller.S3);
    }

    /// The pool says when the key's credential changed, so the key is made again.
    @Test
    void keyIsMadeAgainWhenItsCredentialChanges() {
        Mockito.when(resolver.resolveForBackground(PROFILE, AwsCaller.S3)).thenAnswer(invocation ->
                new ResolvedAwsIdentity(PROFILE, null, null, "stroom-node1a", "node1a"));
        Mockito.when(s3ClientPool.isCurrent(Mockito.any())).thenReturn(false);
        final S3VolumeClientKeys keys = keys(allowed());

        keys.keyFor(volume(SETTINGS, PROFILE));
        keys.keyFor(volume(SETTINGS, PROFILE));

        Mockito.verify(resolver, Mockito.times(2)).resolveForBackground(PROFILE, AwsCaller.S3);
    }

    @Test
    void keyIsMadeAgainWhenTheVolumeChanges() {
        final AwsIdentity otherProfile = PROFILE.copy().profileName("s3-other").build();
        Mockito.when(resolver.resolveForBackground(Mockito.any(), Mockito.eq(AwsCaller.S3))).thenAnswer(invocation ->
                new ResolvedAwsIdentity(invocation.getArgument(0), null, null, "stroom-node1a", "node1a"));
        Mockito.when(s3ClientPool.isCurrent(Mockito.any())).thenReturn(true);
        final S3VolumeClientKeys keys = keys(new AwsConfig(false, List.of("s3-writer", "s3-other"), List.of()));
        final S3ClientConfig otherBucket = SETTINGS.copy().bucketName("other-bucket").build();

        keys.keyFor(volume(SETTINGS, PROFILE));
        assertThat(keys.keyFor(volume(SETTINGS, otherProfile)).getIdentity().identity()).isEqualTo(otherProfile);
        assertThat(keys.keyFor(volume(otherBucket, otherProfile)).getConfig()).isEqualTo(otherBucket);

        Mockito.verify(resolver, Mockito.times(3)).resolveForBackground(Mockito.any(), Mockito.eq(AwsCaller.S3));
    }

    /// A key made while the configuration allowed the volume is not reused once it refuses it.
    @Test
    void keyIsNotReusedWhenTheConfigurationChanges() {
        Mockito.when(resolver.resolveForBackground(PROFILE, AwsCaller.S3)).thenReturn(
                new ResolvedAwsIdentity(PROFILE, null, null, "stroom-node1a", "node1a"));
        Mockito.when(s3ClientPool.isCurrent(Mockito.any())).thenReturn(true);
        final S3VolumeClientKeys keys = keys(allowed());
        keys.keyFor(volume(SETTINGS, PROFILE));

        awsConfig = new AwsConfig();

        assertThatThrownBy(() -> keys.keyFor(volume(SETTINGS, PROFILE)))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageContaining("aws.allowedProfiles");
    }

    /// The manager is made without resolving anything; the key is made when it first calls AWS.
    @Test
    @SuppressWarnings("unchecked")
    void managerResolvesTheIdentityOnlyWhenItCallsAws() {
        final ResolvedAwsIdentity resolved = new ResolvedAwsIdentity(
                PROFILE, null, null, "stroom-node1a", "node1a");
        Mockito.when(resolver.resolveForBackground(PROFILE, AwsCaller.S3)).thenReturn(resolved);
        final S3Manager s3Manager = Mockito.mock(S3Manager.class);
        final ArgumentCaptor<Supplier<S3ClientKey>> keySource = ArgumentCaptor.forClass(Supplier.class);
        Mockito.when(s3ManagerFactory.createS3ManagerWithKeySource(Mockito.eq(SETTINGS), keySource.capture()))
                .thenReturn(s3Manager);

        assertThat(keys(allowed()).managerFor(volume(SETTINGS, PROFILE))).isSameAs(s3Manager);
        Mockito.verifyNoInteractions(resolver);

        assertThat(keySource.getValue().get()).isEqualTo(new S3ClientKey(SETTINGS, resolved));
    }

    /// A refused volume can still derive where its objects are, as that makes no AWS call.
    @Test
    @SuppressWarnings("unchecked")
    void refusedVolumeIsRefusedWhenItCallsAws() {
        final ArgumentCaptor<Supplier<S3ClientKey>> keySource = ArgumentCaptor.forClass(Supplier.class);
        Mockito.when(s3ManagerFactory.createS3ManagerWithKeySource(Mockito.eq(SETTINGS), keySource.capture()))
                .thenReturn(Mockito.mock(S3Manager.class));

        keys(refused()).managerFor(volume(SETTINGS, null));

        assertThatThrownBy(() -> keySource.getValue().get())
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageContaining("aws.allowDefaultCredentials");
    }

    @Test
    void managerForVolumeWithoutSettingsIsRefused() {
        assertThatThrownBy(() -> keys(allowed()).managerFor(volume(null, PROFILE)))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("S3 volume 7 has no S3 client settings");
        Mockito.verifyNoInteractions(s3ManagerFactory);
    }

    /// Volumes are used by no real user, so the identity is resolved for background work.
    @Test
    void identityIsResolvedForBackgroundWork() {
        final ResolvedAwsIdentity resolved = new ResolvedAwsIdentity(
                PROFILE, null, null, "stroom-node1a", "node1a");
        Mockito.when(resolver.resolveForBackground(PROFILE, AwsCaller.S3)).thenReturn(resolved);

        final S3ClientKey key = keys(allowed()).keyFor(volume(SETTINGS, PROFILE));

        assertThat(key).isEqualTo(new S3ClientKey(SETTINGS, resolved));
        assertThat(key.getIdentity()).isSameAs(resolved);
    }

    @Test
    void volumeWithoutAnIdentityUsesItsSettingsWhenAllowed() {
        final S3ClientConfig withKey = SETTINGS.copy()
                .credentials(new AwsBasicCredentials("AKIA", "secret"))
                .build();

        assertThat(keys(refused()).keyFor(volume(withKey, null))).isEqualTo(new S3ClientKey(withKey, null));
        assertThat(keys(allowed()).keyFor(volume(SETTINGS, null))).isEqualTo(new S3ClientKey(SETTINGS, null));
        Mockito.verifyNoInteractions(resolver);
    }

    /// Without credentials of their own, the settings would use the server's identity.
    @Test
    void volumeTheRulesRefuseIsNotUsed() {
        assertThatThrownBy(() -> keys(refused()).keyFor(volume(SETTINGS, null)))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageStartingWith("S3 volume 7 (bucket 'my-bucket') cannot be used: ")
                .hasMessageContaining("aws.allowDefaultCredentials");
        assertThatThrownBy(() -> keys(refused()).keyFor(volume(SETTINGS, PROFILE)))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageContaining("aws.allowedProfiles");
        Mockito.verifyNoInteractions(resolver);
    }

    @Test
    void identityBesideInlineCredentialsIsRefused() {
        final S3ClientConfig withKey = SETTINGS.copy()
                .credentials(new AwsBasicCredentials("AKIA", "secret"))
                .build();

        assertThatThrownBy(() -> keys(allowed()).keyFor(volume(withKey, PROFILE)))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageContaining(AwsIdentityRules.BOTH_FORMS);
    }

    @Test
    void credentialThatIsGoneIsReportedForTheVolume() {
        final AwsIdentity credential = AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .credentialName("s3-key")
                .build();
        Mockito.when(resolver.resolveForBackground(credential, AwsCaller.S3))
                .thenThrow(new PermissionException(null, "Unable to use credential 's3-key'."));

        assertThatThrownBy(() -> keys(allowed()).keyFor(volume(SETTINGS, credential)))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("S3 volume 7 (bucket 'my-bucket') cannot be used: Unable to use credential 's3-key'.")
                .hasCauseInstanceOf(PermissionException.class);
    }

    @Test
    void volumeWithoutSettingsIsRefused() {
        assertThatThrownBy(() -> keys(allowed()).keyFor(volume(null, PROFILE)))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("S3 volume 7 has no S3 client settings");
    }

    private S3VolumeClientKeys keys(final AwsConfig config) {
        awsConfig = config;
        return new S3VolumeClientKeys(
                new AwsIdentityRules(() -> awsConfig), resolver, s3ManagerFactory, s3ClientPool, () -> awsConfig);
    }

    private static AwsConfig allowed() {
        return new AwsConfig(true, List.of("s3-writer"), List.of());
    }

    private static AwsConfig refused() {
        return new AwsConfig();
    }

    private static FsVolume volume(final S3ClientConfig settings, final AwsIdentity identity) {
        return FsVolume.builder()
                .id(7)
                .volumeType(FsVolumeType.S3_V1)
                .volumeGroup(FsVolumeGroup.builder().id(1).name("Group").build())
                .s3ClientConfig(settings)
                .awsIdentity(identity)
                .build();
    }
}
