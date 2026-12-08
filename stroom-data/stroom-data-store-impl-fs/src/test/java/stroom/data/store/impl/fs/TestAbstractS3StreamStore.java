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

import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolumeGroup;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.data.store.impl.fs.shared.ValidationResult;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestAbstractS3StreamStore {

    private static final AwsIdentity IDENTITY = AwsIdentity.builder()
            .source(AwsIdentitySource.CREDENTIAL)
            .credentialName("s3-key")
            .build();

    // Only the validation methods are used, and they are real, as is the base class's
    // validateS3Config.
    private final AbstractS3StreamStore store = Mockito.mock(
            AbstractS3StreamStore.class, Mockito.CALLS_REAL_METHODS);

    /// The settings are checked as the dialog sends them: JSON text, not yet read.
    @ParameterizedTest
    @ValueSource(strings = {
            """
            {"region": "eu-west-2", "bucketName": "b", "credentials": {"type": "default"}}""",
            """
            {"region": "eu-west-2", "bucketName": "b",
             "assumeRole": {"request": {"roleArn": "arn:aws:iam::1:role/R"}}}"""
    })
    void identityBesideInlineCredentialsIsRefused(final String settings) {
        final ValidationResult result = store.validateVolume(volume(settings, IDENTITY), List.of(), List.of());

        assertThat(result.isError()).isTrue();
        assertThat(result.getMessage()).isEqualTo(AwsIdentityRules.BOTH_FORMS);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void eitherFormAloneIsValid(final boolean withIdentity) {
        final String settings = withIdentity
                ? """
                  {"region": "eu-west-2", "bucketName": "b"}"""
                : """
                  {"region": "eu-west-2", "bucketName": "b", "credentials": {"type": "default"}}""";

        final ValidationResult result = store.validateVolume(
                volume(settings, withIdentity
                        ? IDENTITY
                        : null),
                List.of(),
                List.of());

        assertThat(result.isOk()).as(result.getMessage()).isTrue();
    }

    private static FsVolume volume(final String settings, final AwsIdentity identity) {
        return FsVolume.builder()
                .volumeType(FsVolumeType.S3_V1)
                .volumeGroup(FsVolumeGroup.builder().id(1).name("Group").build())
                .s3ClientConfigData(settings)
                .awsIdentity(identity)
                .build();
    }
}
