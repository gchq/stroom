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

package stroom.dataconnection.impl;

import stroom.aws.common.AwsConfig;
import stroom.aws.common.AwsIdentityException;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.credentials.api.StoredSecret;
import stroom.credentials.api.StoredSecrets;
import stroom.credentials.shared.AwsKeySecret;
import stroom.credentials.shared.Credential;
import stroom.credentials.shared.CredentialType;
import stroom.credentials.shared.Secret;
import stroom.credentials.shared.UsernamePasswordSecret;
import stroom.dataconnection.shared.AthenaConnectionSettings;
import stroom.util.shared.PermissionException;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAthenaConnectionResolver {

    private static final String CREDENTIAL_NAME = "athena-reader";
    private static final String ROLE = "arn:aws:iam::123456789012:role/StroomAthenaReadOnly";

    private final StoredSecrets storedSecrets = Mockito.mock(StoredSecrets.class);

    private AthenaConnectionResolver resolver(final AwsConfig awsConfig) {
        return new AthenaConnectionResolver(
                () -> new DataConnectionConfig(null, null, null, null, null, null, null, null,
                        List.of("^eu-west-2/.*$"), null, null, null, null, null),
                () -> AwsTestIdentities.resolver(awsConfig, storedSecrets));
    }

    private AthenaConnectionResolver resolver() {
        return resolver(new AwsConfig(true, List.of("athena-readonly"), List.of("^.*StroomAthena.*$")));
    }

    private void givenSecret(final Secret secret) {
        final Credential credential = new Credential(
                "cred-uuid", CREDENTIAL_NAME, null, null, null, null, CredentialType.AWS_KEY, null, null);
        Mockito.when(storedSecrets.get(CREDENTIAL_NAME)).thenReturn(new StoredSecret(credential, secret, null));
    }

    private static AthenaConnectionSettings.Builder settings(final AwsIdentity identity) {
        return AthenaConnectionSettings.builder()
                .region("eu-west-2")
                .identity(identity);
    }

    @Test
    void defaultsAreApplied() {
        final ResolvedAthenaConnection connection = resolver().resolve(settings(AwsTestIdentities.DEFAULT)
                .workGroup(null)
                .catalog(" ")
                .database(null)
                .build());

        assertThat(connection.region()).isEqualTo("eu-west-2");
        assertThat(connection.workGroup()).isEqualTo(AthenaConnectionSettings.DEFAULT_WORK_GROUP);
        assertThat(connection.catalog()).isEqualTo(AthenaConnectionSettings.DEFAULT_CATALOG);
        assertThat(connection.database()).isEqualTo(AthenaConnectionSettings.DEFAULT_DATABASE);
        assertThat(connection.outputLocation()).isNull();
        assertThat(connection.resultReuseMinutes()).isZero();
    }

    @Test
    void noIdentityIsRefusedNotTreatedAsTheDefault() {
        assertThatThrownBy(() -> resolver().resolve(settings(null).build()))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("Choose an AWS identity.");
        Mockito.verifyNoInteractions(storedSecrets);
    }

    @Test
    void defaultIdentityNeedsTheAdministratorsSwitch() {
        // Otherwise any document creator could query whatever Stroom's own AWS role can read.
        assertThatThrownBy(() -> resolver(new AwsConfig()).resolve(settings(AwsTestIdentities.DEFAULT).build()))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageContaining("aws.allowDefaultCredentials");

        final ResolvedAthenaConnection connection = resolver().resolve(settings(AwsTestIdentities.DEFAULT).build());
        assertThat(connection.identity().identity().getSource()).isEqualTo(AwsIdentitySource.DEFAULT);
        assertThat(connection.identity().awsKey()).isNull();
        Mockito.verifyNoInteractions(storedSecrets);
    }

    @Test
    void profileMustBeAllowed() {
        final AwsIdentity profile = AwsIdentity.builder()
                .source(AwsIdentitySource.PROFILE)
                .profileName("other")
                .build();

        assertThatThrownBy(() -> resolver().resolve(settings(profile).build()))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageContaining("aws.allowedProfiles");
        assertThat(resolver().resolve(settings(profile.copy().profileName("athena-readonly").build()).build())
                .identity()
                .identity()
                .getProfileName())
                .isEqualTo("athena-readonly");
    }

    @Test
    void credentialGivesTheAccessKeyAndAUserSessionName() {
        givenSecret(new AwsKeySecret("AKIAEXAMPLE", "s3cret"));

        final ResolvedAthenaConnection connection = resolver().resolve(
                settings(AwsTestIdentities.credential(CREDENTIAL_NAME).copy().roleArn(ROLE).build()).build());

        assertThat(connection.identity().awsKey()).isEqualTo(new AwsKeySecret("AKIAEXAMPLE", "s3cret"));
        assertThat(connection.identity().roleSessionName()).isEqualTo("stroom-user-" + AwsTestIdentities.SUBJECT_ID);
        assertThat(connection.toString())
                .contains(CREDENTIAL_NAME)
                .doesNotContain("s3cret");
    }

    @Test
    void credentialOfTheWrongTypeIsReported() {
        givenSecret(new UsernamePasswordSecret("reader", "s3cret"));

        assertThatThrownBy(() -> resolver().resolve(settings(AwsTestIdentities.credential(CREDENTIAL_NAME)).build()))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageContaining("does not hold an AWS access key");
    }

    @Test
    void missingOrForbiddenCredentialIsRefused() {
        assertThatThrownBy(() -> resolver().resolve(settings(AwsTestIdentities.credential(CREDENTIAL_NAME)).build()))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("Unable to use credential 'athena-reader'");
    }

    @Test
    void roleMustBeAllowed() {
        final AwsIdentity identity = AwsTestIdentities.credential(CREDENTIAL_NAME)
                .copy()
                .roleArn("arn:aws:iam::123456789012:role/Admin")
                .build();

        assertThatThrownBy(() -> resolver().resolve(settings(identity).build()))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageContaining("aws.allowedRoleArns");
        Mockito.verifyNoInteractions(storedSecrets);
    }

    @Test
    void workGroupNotAllowedIsRefusedBeforeTheCredentialIsRead() {
        assertThatThrownBy(() -> resolver().resolve(AthenaConnectionSettings.builder()
                .region("us-east-1")
                .identity(AwsTestIdentities.credential(CREDENTIAL_NAME))
                .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("allowedAthenaWorkGroups");
        Mockito.verifyNoInteractions(storedSecrets);
    }
}
