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
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeGroup;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.util.shared.PermissionException;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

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

    private S3VolumeClientKeys keys(final AwsIdentityRules rules) {
        return new S3VolumeClientKeys(rules, resolver);
    }

    private static AwsIdentityRules allowed() {
        return new AwsIdentityRules(() -> new AwsConfig(true, List.of("s3-writer"), List.of()));
    }

    private static AwsIdentityRules refused() {
        return new AwsIdentityRules(AwsConfig::new);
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
