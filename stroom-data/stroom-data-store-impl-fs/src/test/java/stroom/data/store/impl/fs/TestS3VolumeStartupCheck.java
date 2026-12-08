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
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolume.VolumeUseStatus;
import stroom.data.store.impl.fs.shared.FsVolumeGroup;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.security.api.SecurityContext;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class TestS3VolumeStartupCheck {

    private static final S3ClientConfig SETTINGS = S3ClientConfig.builder()
            .region("eu-west-2")
            .bucketName("my-bucket")
            .build();
    // No credentials of their own, so signed with the server's identity, and sent elsewhere.
    private static final S3ClientConfig REFUSED_SETTINGS = SETTINGS.copy()
            .endpointOverride("https://elsewhere.example.com")
            .build();
    private static final AwsIdentity PROFILE = AwsIdentity.builder()
            .source(AwsIdentitySource.PROFILE)
            .profileName("s3-writer")
            .build();

    private final FsVolumeDao fsVolumeDao = Mockito.mock(FsVolumeDao.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);

    /// The aws properties do not limit volumes, so with nothing allowed only a volume the other
    /// rules refuse is named.
    @Test
    void refusedVolumesAreNamed() {
        givenVolumes(
                volume(1, REFUSED_SETTINGS, null),
                volume(2, SETTINGS, PROFILE),
                volume(3, SETTINGS, null),
                volume(4, SETTINGS, AwsIdentity.builder().source(AwsIdentitySource.ANONYMOUS).build()));

        assertThat(check(new AwsConfig()).findRefusals())
                .singleElement()
                .asString()
                .startsWith("S3 volume 1 (bucket 'my-bucket') cannot be used until this is fixed: ")
                .contains("endpointOverride");
    }

    @Test
    void allowedVolumesAreSilent() {
        givenVolumes(volume(1, SETTINGS, null), volume(2, SETTINGS, PROFILE));

        assertThat(check(new AwsConfig(true, List.of("s3-writer"), List.of())).findRefusals()).isEmpty();
    }

    /// Inactive volumes are still read, so they are checked.
    @Test
    void inactiveVolumesAreChecked() {
        givenVolumes(volume(5, REFUSED_SETTINGS, null).copy().status(VolumeUseStatus.INACTIVE).build());

        assertThat(check(new AwsConfig()).findRefusals())
                .singleElement()
                .asString()
                .startsWith("S3 volume 5 ");
    }

    /// Closed volumes are not used, and other volume types have no AWS identity.
    @Test
    void closedAndStandardVolumesAreNotChecked() {
        givenVolumes(
                volume(1, SETTINGS, null).copy().status(VolumeUseStatus.CLOSED).build(),
                volume(2, null, null).copy().volumeType(FsVolumeType.STANDARD).build());

        assertThat(check(new AwsConfig()).findRefusals()).isEmpty();
    }

    @Test
    void volumeWithoutReadableSettingsIsRefused() {
        givenVolumes(volume(4, null, PROFILE));

        assertThat(check(new AwsConfig(true, List.of("s3-writer"), List.of())).findRefusals())
                .containsExactly("S3 volume 4 (bucket 'null') cannot be used until this is fixed: "
                                 + "Its S3 client settings are missing or cannot be read.");
    }

    /// The check must never stop Stroom starting.
    @Test
    void failureToListTheVolumesDoesNotStopStartup() {
        Mockito.when(securityContext.asProcessingUserResult(Mockito.<Supplier<List<String>>>any()))
                .thenThrow(new RuntimeException("No database"));

        assertThatCode(() -> check(new AwsConfig()).run()).doesNotThrowAnyException();
    }

    @Test
    void runChecksAsTheProcessingUser() {
        givenVolumes(volume(1, SETTINGS, null));
        Mockito.when(securityContext.asProcessingUserResult(Mockito.<Supplier<List<String>>>any()))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());

        check(new AwsConfig()).run();

        Mockito.verify(securityContext).asProcessingUserResult(Mockito.<Supplier<List<String>>>any());
        Mockito.verify(fsVolumeDao).getAll();
    }

    private S3VolumeStartupCheck check(final AwsConfig awsConfig) {
        return new S3VolumeStartupCheck(fsVolumeDao, new AwsIdentityRules(() -> awsConfig), securityContext);
    }

    private void givenVolumes(final FsVolume... volumes) {
        Mockito.when(fsVolumeDao.getAll()).thenReturn(List.of(volumes));
    }

    private static FsVolume volume(final int id, final S3ClientConfig settings, final AwsIdentity identity) {
        return FsVolume.builder()
                .id(id)
                .volumeType(FsVolumeType.S3_V1)
                .status(VolumeUseStatus.ACTIVE)
                .volumeGroup(FsVolumeGroup.builder().id(1).name("Group").build())
                .s3ClientConfig(settings)
                .awsIdentity(identity)
                .build();
    }
}
