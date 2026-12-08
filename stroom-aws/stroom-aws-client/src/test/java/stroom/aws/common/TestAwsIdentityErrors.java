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

package stroom.aws.common;

import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.credentials.shared.AwsKeySecret;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.profiles.ProfileFile;
import software.amazon.awssdk.services.sts.model.StsException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchRuntimeException;

class TestAwsIdentityErrors {

    private static final String ROLE = "arn:aws:iam::123456789012:role/StroomAthenaReadOnly";
    private static final AwsIdentity PROFILE = AwsIdentity.builder()
            .source(AwsIdentitySource.PROFILE)
            .profileName("athena-readonly")
            .build();

    private static ResolvedAwsIdentity resolved(final AwsIdentity identity) {
        return new ResolvedAwsIdentity(identity, null, null, "stroom-jbloggs", "node1a");
    }

    @Test
    void missingProfileNamesTheNode() {
        final SdkClientException cause = SdkClientException.create(
                "Profile file contained no credentials for profile 'athena-readonly': ProfileFile(...)");

        final RuntimeException result = AwsIdentityErrors.translate(resolved(PROFILE), cause);

        assertThat(result)
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("The AWS profile 'athena-readonly' is not defined on node 'node1a'. Ask an "
                            + "administrator to add it to every node's AWS config.")
                .hasCause(cause);
    }

    /// AWS's text names the principal that asked, which can be the node's own identity, so only
    /// the role, the base identity and advice are shown.
    @Test
    void refusedRoleNamesTheRoleAndBaseIdentity() {
        final StsException cause = (StsException) StsException.builder()
                .message("full SDK text")
                .awsErrorDetails(AwsErrorDetails.builder()
                        .errorCode("AccessDenied")
                        .errorMessage("User: arn:aws:sts::123456789012:assumed-role/StroomNode/i-0abc is not "
                                      + "authorized to perform: sts:AssumeRole")
                        .build())
                .build();
        // The SDK wraps the STS failure when it is met fetching credentials.
        final SdkClientException wrapped = SdkClientException.create("Unable to load credentials", cause);

        final RuntimeException result = AwsIdentityErrors.translate(
                resolved(PROFILE.copy().roleArn(ROLE).build()), wrapped);

        assertThat(result)
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("Stroom could not assume the role '" + ROLE + "' as the AWS profile "
                            + "'athena-readonly'. The role's trust policy must allow it, and the base "
                            + "identity's policies must allow sts:AssumeRole on it.")
                .message()
                .doesNotContain("StroomNode");
    }

    @Test
    void otherStsFailureGivesNoTrustPolicyAdvice() {
        // An expired stored session token is not the trust policy's fault.
        final StsException cause = (StsException) StsException.builder()
                .awsErrorDetails(AwsErrorDetails.builder()
                        .errorCode("ExpiredToken")
                        .errorMessage("The security token included in the request is expired")
                        .build())
                .build();
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .credentialName("athena-key")
                .roleArn(ROLE)
                .build();

        final ResolvedAwsIdentity resolved = new ResolvedAwsIdentity(
                identity, new AwsKeySecret("ASIAEXAMPLE", "s3cret", "tok3n"), "cred-uuid", "stroom-jbloggs", "node1a");

        assertThat(AwsIdentityErrors.translate(resolved, cause))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("Stroom could not assume the role '" + ROLE + "' as the stored credential "
                            + "'athena-key'. AWS gave the error code 'ExpiredToken'. The Stroom log has the "
                            + "details.");
    }

    @Test
    void stsFailureWithNoMessageIsStillExplained() {
        final StsException cause = (StsException) StsException.builder().statusCode(503).build();

        assertThat(AwsIdentityErrors.translate(resolved(PROFILE.copy().roleArn(ROLE).build()), cause))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("Stroom could not assume the role '" + ROLE + "' as the AWS profile "
                            + "'athena-readonly'. AWS gave the error code '503'. The Stroom log has the details.")
                .hasCause(cause);
    }

    @Test
    void realSdkMissingProfileFailureIsRecognised() {
        // Built from the SDK itself, so a change to its wording on upgrade is caught.
        final ProfileFile empty = ProfileFile.builder()
                .content("")
                .type(ProfileFile.Type.CREDENTIALS)
                .build();
        final RuntimeException sdkFailure;
        try (final ProfileCredentialsProvider provider = ProfileCredentialsProvider.builder()
                .profileFile(empty)
                .profileName("athena-readonly")
                .build()) {
            sdkFailure = catchRuntimeException(provider::resolveCredentials);
        }

        assertThat(AwsIdentityErrors.translate(resolved(PROFILE), sdkFailure))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessageStartingWith("The AWS profile 'athena-readonly' is not defined on node 'node1a'.");
    }

    @Test
    void noCredentialsNamesTheSource() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.DEFAULT)
                .build();
        final SdkClientException cause = SdkClientException.create(
                "Unable to load credentials from any of the providers in the chain");

        assertThat(AwsIdentityErrors.translate(resolved(identity), cause))
                .isInstanceOf(AwsIdentityException.class)
                .hasMessage("No AWS credentials were found for Stroom's default AWS identity.");
    }

    @Test
    void otherFailuresAreUnchanged() {
        final IllegalStateException other = new IllegalStateException("TABLE_NOT_FOUND");
        final SdkClientException network = SdkClientException.create("Unable to execute HTTP request");

        assertThat(AwsIdentityErrors.translate(resolved(PROFILE), other)).isSameAs(other);
        assertThat(AwsIdentityErrors.translate(resolved(PROFILE), network)).isSameAs(network);
    }

    @Test
    void describeNeverShowsASecret() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .credentialName("athena-key")
                .roleArn(ROLE)
                .build();

        assertThat(AwsIdentityErrors.describe(identity))
                .isEqualTo("the role '" + ROLE + "' assumed as the stored credential 'athena-key'");
        assertThat(AwsIdentityErrors.describe(AwsIdentity.builder().build())).isEqualTo("no AWS identity");
        assertThat(AwsIdentityErrors.describeBase(AwsIdentity.builder()
                .source(AwsIdentitySource.ANONYMOUS)
                .build()))
                .isEqualTo("no credentials");
    }
}
