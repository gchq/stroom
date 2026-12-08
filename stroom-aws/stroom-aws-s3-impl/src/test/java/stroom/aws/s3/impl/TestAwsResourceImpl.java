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

package stroom.aws.s3.impl;

import stroom.aws.common.AwsConfig;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentityCheck;
import stroom.aws.common.shared.AwsIdentityCheckRequest;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.util.json.JsonUtil;
import stroom.util.shared.PermissionException;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAwsResourceImpl {

    private static final String SECRET_PATTERN = "^arn:aws:iam::123456789012:role/StroomSecret.*$";

    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);

    private AwsResourceImpl resource(final AwsConfig config) {
        return new AwsResourceImpl(() -> new AwsIdentityRules(() -> config), () -> securityContext);
    }

    /// Only a user who may manage volumes can change one, so the allow lists that keep the
    /// server's identities from document authors do not apply; the endpoint rules still do.
    @Test
    void s3VolumeIsNotLimitedByTheAllowLists() {
        Mockito.when(securityContext.hasAppPermission(AppPermission.MANAGE_VOLUMES_PERMISSION)).thenReturn(true);
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.DEFAULT)
                .roleArn("arn:aws:iam::123456789012:role/Admin")
                .build();

        final AwsIdentityCheck check = resource(new AwsConfig()).checkIdentity(
                new AwsIdentityCheckRequest(identity, AwsCaller.S3_VOLUME, "{\"region\": \"eu-west-2\"}"));
        final AwsIdentityCheck withEndpoint = resource(new AwsConfig()).checkIdentity(new AwsIdentityCheckRequest(
                identity, AwsCaller.S3_VOLUME, "{\"endpointOverride\": \"https://elsewhere.example.com\"}"));

        assertThat(check.isDefaultAllowed()).isTrue();
        assertThat(check.getProblems()).isEmpty();
        assertThat(withEndpoint.getProblems()).singleElement().asString().contains("endpointOverride");
    }

    /// The answer for a volume names every profile on the node.
    @Test
    void s3VolumeCheckNeedsManageVolumes() {
        final AwsIdentityCheckRequest request = new AwsIdentityCheckRequest(
                AwsIdentity.builder().source(AwsIdentitySource.DEFAULT).build(), AwsCaller.S3_VOLUME);

        assertThatThrownBy(() -> resource(new AwsConfig()).checkIdentity(request))
                .isInstanceOf(PermissionException.class);
    }

    @Test
    void overlongSettingsAreRefused() {
        final AwsIdentityCheckRequest request = new AwsIdentityCheckRequest(
                AwsIdentity.builder().source(AwsIdentitySource.DEFAULT).build(),
                AwsCaller.S3,
                " ".repeat(AwsResourceImpl.MAX_SETTINGS_LENGTH + 1));

        assertThatThrownBy(() -> resource(new AwsConfig()).checkIdentity(request))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void allowedChoicesAndProblemsAreReturned() {
        final AwsConfig config = new AwsConfig(false, List.of("athena-readonly"), List.of(SECRET_PATTERN));
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.DEFAULT)
                .roleArn("arn:aws:iam::123456789012:role/Admin")
                .build();

        final AwsIdentityCheck check = resource(config).checkIdentity(
                new AwsIdentityCheckRequest(identity, AwsCaller.ATHENA));

        assertThat(check.isDefaultAllowed()).isFalse();
        assertThat(check.getProfiles()).containsExactly("athena-readonly");
        assertThat(check.getProblems()).hasSize(2);
        assertThat(check.getProblems().get(0)).contains("aws.allowDefaultCredentials");
        assertThat(check.getProblems().get(1)).contains("aws.allowedRoleArns");
    }

    @Test
    void rolePatternsAreNeverReturned() {
        // The patterns can name roles a user has no business knowing about.
        final AwsConfig config = new AwsConfig(true, List.of(), List.of(SECRET_PATTERN));
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.DEFAULT)
                .roleArn("arn:aws:iam::123456789012:role/Other")
                .build();

        final AwsIdentityCheck check = resource(config).checkIdentity(
                new AwsIdentityCheckRequest(identity, AwsCaller.S3));

        assertThat(JsonUtil.writeValueAsString(check)).doesNotContain("StroomSecret");
    }

    @Test
    void noIdentityIsAProblem() {
        final AwsIdentityCheck check = resource(new AwsConfig()).checkIdentity(
                new AwsIdentityCheckRequest(null, AwsCaller.ATHENA));

        assertThat(check.getProblems()).containsExactly("Choose an AWS identity.");
    }

    @Test
    void anonymousIsOnlyForS3() {
        final AwsIdentity anonymous = AwsIdentity.builder()
                .source(AwsIdentitySource.ANONYMOUS)
                .build();

        assertThat(resource(new AwsConfig()).checkIdentity(
                new AwsIdentityCheckRequest(anonymous, AwsCaller.ATHENA)).getProblems()).hasSize(1);
        assertThat(resource(new AwsConfig()).checkIdentity(
                new AwsIdentityCheckRequest(anonymous, AwsCaller.S3)).getProblems()).isEmpty();
    }

    /// With no identity chosen, the settings' own credentials are checked, with the warning for a
    /// secret key held in the document.
    @Test
    void s3SettingsWithoutIdentityCheckTheInlineCredentials() {
        final String withKey = """
                {"credentials": {"type": "basic", "accessKeyId": "AKIA", "secretAccessKey": "secret"}}""";
        final String withDefault = """
                {"region": "eu-west-2"}""";

        assertThat(resource(new AwsConfig()).checkIdentity(
                new AwsIdentityCheckRequest(null, AwsCaller.S3, withKey)).getProblems())
                .singleElement()
                .asString()
                .contains("secret key is stored in the document");
        assertThat(resource(new AwsConfig()).checkIdentity(
                new AwsIdentityCheckRequest(null, AwsCaller.S3, withDefault)).getProblems())
                .singleElement()
                .asString()
                .contains("aws.allowDefaultCredentials");
    }

    @Test
    void s3SettingsWithAnIdentity() {
        final AwsIdentity defaultIdentity = AwsIdentity.builder()
                .source(AwsIdentitySource.DEFAULT)
                .build();
        final AwsConfig allowingDefault = new AwsConfig(true, List.of(), List.of());

        assertThat(resource(allowingDefault).checkIdentity(new AwsIdentityCheckRequest(
                defaultIdentity, AwsCaller.S3, """
                {"region": "eu-west-2"}""")).getProblems()).isEmpty();
        assertThat(resource(allowingDefault).checkIdentity(new AwsIdentityCheckRequest(
                defaultIdentity, AwsCaller.S3, """
                {"credentials": {"type": "anonymous"}}""")).getProblems())
                .singleElement()
                .asString()
                .contains("may not set credentials or assumeRole");
        assertThat(resource(allowingDefault).checkIdentity(new AwsIdentityCheckRequest(
                defaultIdentity, AwsCaller.S3, """
                {"endpointOverride": "https://minio.example.org"}""")).getProblems())
                .singleElement()
                .asString()
                .contains("endpointOverride");
    }

    @Test
    void s3SettingsThatCannotBeReadAreReported() {
        assertThat(resource(new AwsConfig()).checkIdentity(new AwsIdentityCheckRequest(
                null, AwsCaller.S3, "{not json")).getProblems())
                .containsExactly(AwsResourceImpl.INVALID_SETTINGS);
    }

    @Test
    void blankS3SettingsAreTheDefaultChain() {
        assertThat(resource(new AwsConfig()).checkIdentity(new AwsIdentityCheckRequest(
                null, AwsCaller.S3, " ")).getProblems())
                .singleElement()
                .asString()
                .contains("aws.allowDefaultCredentials");
    }

    @Test
    void requestAndCallerAreRequired() {
        assertThatThrownBy(() -> resource(new AwsConfig()).checkIdentity(new AwsIdentityCheckRequest(null, null)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("caller");
        assertThatThrownBy(() -> resource(new AwsConfig()).checkIdentity(null))
                .isInstanceOf(BadRequestException.class);
    }
}
