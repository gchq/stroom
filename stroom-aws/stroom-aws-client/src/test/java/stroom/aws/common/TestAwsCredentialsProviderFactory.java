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

import stroom.aws.common.shared.AwsAnonymousCredentials;
import stroom.aws.common.shared.AwsAssumeRole;
import stroom.aws.common.shared.AwsAssumeRoleClientConfig;
import stroom.aws.common.shared.AwsAssumeRoleRequest;
import stroom.aws.common.shared.AwsDefaultCredentials;
import stroom.aws.common.shared.AwsEnvironmentVariableCredentials;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.common.shared.AwsProfileCredentials;
import stroom.aws.common.shared.AwsSystemPropertyCredentials;
import stroom.aws.common.shared.AwsWebCredentials;
import stroom.credentials.shared.AwsKeySecret;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.EnvironmentVariableCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.auth.credentials.SystemPropertyCredentialsProvider;
import software.amazon.awssdk.auth.credentials.WebIdentityTokenFileCredentialsProvider;
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider;
import software.amazon.awssdk.services.sts.auth.StsCredentialsProvider;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAwsCredentialsProviderFactory {

    private static final String ROLE = "arn:aws:iam::123456789012:role/StroomAthenaReadOnly";
    private static final String REGION = "eu-west-2";

    @Test
    void storedLongTermKeyGivesBasicCredentials() {
        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(
                resolved(AwsIdentitySource.CREDENTIAL, new AwsKeySecret("AKIAEXAMPLE", "s3cret"), null),
                REGION)) {

            assertThat(provider.getDelegate()).isInstanceOf(StaticCredentialsProvider.class);
            final AwsCredentials credentials = provider.resolveCredentials();
            assertThat(credentials).isInstanceOf(AwsBasicCredentials.class);
            assertThat(credentials.accessKeyId()).isEqualTo("AKIAEXAMPLE");
        }
    }

    @Test
    void storedTemporaryKeyGivesSessionCredentials() {
        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(
                resolved(AwsIdentitySource.CREDENTIAL, new AwsKeySecret("ASIAEXAMPLE", "s3cret", "tok3n"), null),
                REGION)) {

            final AwsCredentials credentials = provider.resolveCredentials();
            assertThat(credentials).isInstanceOf(AwsSessionCredentials.class);
            assertThat(((AwsSessionCredentials) credentials).sessionToken()).isEqualTo("tok3n");
        }
    }

    @Test
    void providerTypePerSource() {
        assertDelegate(resolved(AwsIdentitySource.PROFILE, null, null), ProfileCredentialsProvider.class);
        assertDelegate(resolved(AwsIdentitySource.DEFAULT, null, null), DefaultCredentialsProvider.class);
        assertDelegate(resolved(AwsIdentitySource.ANONYMOUS, null, null), AnonymousCredentialsProvider.class);
    }

    @Test
    void roleIsAssumedWithARefreshingProvider() {
        for (final AwsIdentitySource source : new AwsIdentitySource[]{
                AwsIdentitySource.CREDENTIAL, AwsIdentitySource.PROFILE, AwsIdentitySource.DEFAULT}) {
            final AwsKeySecret key = source == AwsIdentitySource.CREDENTIAL
                    ? new AwsKeySecret("AKIAEXAMPLE", "s3cret")
                    : null;
            assertDelegate(resolved(source, key, ROLE), StsAssumeRoleCredentialsProvider.class);
        }
    }

    @Test
    void profileIsReadFromTheServersAwsFiles(@TempDir final Path tempDir) throws IOException {
        final Path credentialsFile = tempDir.resolve("credentials");
        Files.writeString(credentialsFile, """
                [athena-readonly]
                aws_access_key_id = AKIAPROFILE
                aws_secret_access_key = profileSecret
                """);
        final Path configFile = tempDir.resolve("config");
        Files.writeString(configFile, "");
        final String oldCredentials = System.getProperty("aws.sharedCredentialsFile");
        final String oldConfig = System.getProperty("aws.configFile");
        System.setProperty("aws.sharedCredentialsFile", credentialsFile.toString());
        System.setProperty("aws.configFile", configFile.toString());
        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(
                resolved(AwsIdentitySource.PROFILE, null, null), REGION)) {

            assertThat(provider.resolveCredentials().accessKeyId()).isEqualTo("AKIAPROFILE");
        } finally {
            restore("aws.sharedCredentialsFile", oldCredentials);
            restore("aws.configFile", oldConfig);
        }
    }

    @Test
    void inlineProviderTypes() {
        assertInlineDelegate(null, DefaultCredentialsProvider.class);
        assertInlineDelegate(new AwsDefaultCredentials(), DefaultCredentialsProvider.class);
        assertInlineDelegate(new AwsAnonymousCredentials(), AnonymousCredentialsProvider.class);
        assertInlineDelegate(new AwsEnvironmentVariableCredentials(), EnvironmentVariableCredentialsProvider.class);
        assertInlineDelegate(new AwsSystemPropertyCredentials(), SystemPropertyCredentialsProvider.class);
        assertInlineDelegate(new AwsProfileCredentials("p", null), ProfileCredentialsProvider.class);
        assertInlineDelegate(new stroom.aws.common.shared.AwsBasicCredentials("AKIA", "secret"),
                StaticCredentialsProvider.class);
        assertInlineDelegate(new stroom.aws.common.shared.AwsSessionCredentials("ASIA", "secret", "token"),
                StaticCredentialsProvider.class);
    }

    @Test
    void inlineProfileFileIsRead(@TempDir final Path tempDir) throws IOException {
        final Path credentialsFile = tempDir.resolve("credentials");
        Files.writeString(credentialsFile, """
                [inline]
                aws_access_key_id = AKIAINLINE
                aws_secret_access_key = inlineSecret
                """);

        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(
                new AwsProfileCredentials("inline", credentialsFile.toString()), null, REGION)) {

            assertThat(provider.resolveCredentials().accessKeyId()).isEqualTo("AKIAINLINE");
        }
    }

    @Test
    void inlineAssumeRoleUsesARefreshingProvider() {
        final AwsAssumeRoleRequest request = new AwsAssumeRoleRequest(
                ROLE, null, null, null, null, null, null, null, null, null, null, null);
        final AwsAssumeRole assumeRole = new AwsAssumeRole(
                new AwsAssumeRoleClientConfig(
                        new stroom.aws.common.shared.AwsBasicCredentials("AKIA", "secret"),
                        REGION,
                        "https://sts.example.org"),
                request);

        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(
                new AwsAnonymousCredentials(), assumeRole, null)) {

            assertThat(provider.getDelegate()).isInstanceOf(StsAssumeRoleCredentialsProvider.class);
        }
    }

    @Test
    void roleRenewsInBackgroundOnlyForLongLivedClients() {
        final ResolvedAwsIdentity resolved = resolved(AwsIdentitySource.DEFAULT, null, ROLE);
        try (final CloseableAwsCredentialsProvider longLived = AwsCredentialsProviderFactory.create(
                resolved, REGION);
                final CloseableAwsCredentialsProvider oneRequest = AwsCredentialsProviderFactory.create(
                        resolved, REGION, false)) {

            assertThat(renewsInBackground(longLived)).isTrue();
            assertThat(renewsInBackground(oneRequest)).isFalse();
        }
    }

    /// STS accepts an MFA token code once, so renewing with it in the background would only fail.
    @Test
    void inlineRoleWithAnMfaCodeIsNotRenewedInBackground() {
        final AwsAssumeRoleRequest withMfa = new AwsAssumeRoleRequest(
                ROLE, null, null, null, null, null, null, null,
                "arn:aws:iam::123456789012:mfa/user", "123456", null, null);
        final AwsAssumeRoleRequest blankMfa = new AwsAssumeRoleRequest(
                ROLE, null, null, null, null, null, null, null, " ", " ", null, null);

        try (final CloseableAwsCredentialsProvider mfa = AwsCredentialsProviderFactory.create(
                null, new AwsAssumeRole(null, withMfa), REGION);
                final CloseableAwsCredentialsProvider noMfa = AwsCredentialsProviderFactory.create(
                        null, new AwsAssumeRole(null, blankMfa), REGION)) {

            assertThat(renewsInBackground(mfa)).isFalse();
            assertThat(renewsInBackground(noMfa)).isTrue();
        }
    }

    /// Blank web identity settings are taken as unset, not as an empty path or a bad duration.
    @Test
    void blankInlineWebSettingsAreUnset() {
        final AwsWebCredentials web = new AwsWebCredentials(
                ROLE, " ", "", false, " ", "", " ");

        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(
                web, null, REGION)) {

            assertThat(provider.getDelegate()).isInstanceOf(WebIdentityTokenFileCredentialsProvider.class);
        }
    }

    @Test
    void inlineAssumeRoleWithNoCredentialsOrRegion() {
        final AwsAssumeRoleRequest request = new AwsAssumeRoleRequest(
                ROLE, null, null, null, null, null, null, null, null, null, null, null);

        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(
                null, new AwsAssumeRole(null, request), REGION)) {

            assertThat(provider.getDelegate()).isInstanceOf(StsAssumeRoleCredentialsProvider.class);
        }
    }

    @Test
    void inlineAssumeRoleWithNoRequestUsesTheCredentials() {
        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(
                new AwsAnonymousCredentials(), new AwsAssumeRole(null, null), REGION)) {

            assertThat(provider.getDelegate()).isInstanceOf(AnonymousCredentialsProvider.class);
        }
    }

    @Test
    void badStsEndpointIsReported() {
        final AwsAssumeRoleRequest request = new AwsAssumeRoleRequest(
                ROLE, null, null, null, null, null, null, null, null, null, null, null);
        final AwsAssumeRole assumeRole = new AwsAssumeRole(
                new AwsAssumeRoleClientConfig(null, REGION, "not a uri"),
                request);

        assertThatThrownBy(() -> AwsCredentialsProviderFactory.create(null, assumeRole, REGION))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void closeClosesWhatItOwnsEvenAfterAFailure() {
        final boolean[] closed = new boolean[2];
        final CloseableAwsCredentialsProvider provider = new CloseableAwsCredentialsProvider(
                AnonymousCredentialsProvider.create(),
                List.of(
                        () -> {
                            closed[0] = true;
                            throw new IllegalStateException("Boom");
                        },
                        () -> closed[1] = true));

        provider.close();

        assertThat(closed).containsExactly(true, true);
    }

    private static ResolvedAwsIdentity resolved(final AwsIdentitySource source,
                                                final AwsKeySecret key,
                                                final String roleArn) {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(source)
                .credentialName(source == AwsIdentitySource.CREDENTIAL
                        ? "athena-key"
                        : null)
                .profileName(source == AwsIdentitySource.PROFILE
                        ? "athena-readonly"
                        : null)
                .roleArn(roleArn)
                .build();
        return new ResolvedAwsIdentity(identity, key, key == null
                ? null
                : "cred-uuid", "stroom-test", "node1a");
    }

    private static void assertDelegate(final ResolvedAwsIdentity resolved, final Class<?> type) {
        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(resolved,
                REGION)) {
            assertThat(provider.getDelegate()).isInstanceOf(type);
        }
    }

    private static void assertInlineDelegate(final stroom.aws.common.shared.AwsCredentials credentials,
                                             final Class<?> type) {
        try (final CloseableAwsCredentialsProvider provider = AwsCredentialsProviderFactory.create(
                credentials, null, REGION)) {
            assertThat(provider.getDelegate()).isInstanceOf(type);
        }
    }

    // The SDK has no getter for this, so it is read from the provider's field.
    private static boolean renewsInBackground(final CloseableAwsCredentialsProvider provider) {
        try {
            final Field field = StsCredentialsProvider.class.getDeclaredField("asyncCredentialUpdateEnabled");
            field.setAccessible(true);
            return Boolean.TRUE.equals(field.get(provider.getDelegate()));
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void restore(final String property, final String value) {
        if (value == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, value);
        }
    }
}
