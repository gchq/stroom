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

import stroom.aws.common.CloseableAwsCredentialsProvider;
import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.credentials.shared.AwsKeySecret;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.services.athena.AthenaClient;
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAthenaClientFactoryImpl {

    private static final String ROLE = "arn:aws:iam::123456789012:role/StroomAthenaReadOnly";

    private static ResolvedAthenaConnection connection(final AwsIdentity identity, final AwsKeySecret key) {
        return new ResolvedAthenaConnection(
                "eu-west-2", "primary", "AwsDataCatalog", "default", null, 0,
                new ResolvedAwsIdentity(identity, key, key == null
                        ? null
                        : "cred-uuid", "stroom-jbloggs", "node1a"));
    }

    @Test
    void storedKeyWithASessionTokenIsUsed() {
        final AwsKeySecret key = new AwsKeySecret("ASIAEXAMPLE", "s3cret", "tok3n");

        try (final CloseableAthenaClient athenaClient = new AthenaClientFactoryImpl().create(connection(
                AwsTestIdentities.credential("athena-key"), key))) {

            assertThat(athenaClient.client().serviceClientConfiguration().region().id()).isEqualTo("eu-west-2");
            final AwsSessionCredentials credentials = (AwsSessionCredentials) athenaClient.client()
                    .serviceClientConfiguration()
                    .credentialsProvider()
                    .resolveIdentity()
                    .join();
            assertThat(credentials.sessionToken()).isEqualTo("tok3n");
        }
    }

    @Test
    void providerPerSource() {
        assertProvider(AwsTestIdentities.DEFAULT, DefaultCredentialsProvider.class);
        assertProvider(AwsIdentity.builder()
                        .source(AwsIdentitySource.PROFILE)
                        .profileName("athena-readonly")
                        .build(),
                ProfileCredentialsProvider.class);
    }

    @Test
    void roleWrapsTheBaseIdentity() {
        assertProvider(AwsTestIdentities.DEFAULT.copy().roleArn(ROLE).build(),
                StsAssumeRoleCredentialsProvider.class);
    }

    @Test
    void closingClosesTheCredentialsToo() {
        final boolean[] closed = new boolean[1];
        final AthenaClient client = Mockito.mock(AthenaClient.class);
        final CloseableAthenaClient athenaClient = new CloseableAthenaClient(client, () -> closed[0] = true);

        athenaClient.close();

        Mockito.verify(client).close();
        assertThat(closed[0]).isTrue();
    }

    @Test
    void credentialsAreClosedEvenIfTheClientFailsToClose() {
        final boolean[] closed = new boolean[1];
        final AthenaClient client = Mockito.mock(AthenaClient.class);
        Mockito.doThrow(new IllegalStateException("boom")).when(client).close();
        final CloseableAthenaClient athenaClient = new CloseableAthenaClient(client, () -> closed[0] = true);

        assertThatThrownBy(athenaClient::close).hasMessage("boom");
        assertThat(closed[0]).isTrue();
    }

    @Test
    void credentialsAreClosedIfTheClientCannotBeBuilt() {
        // A region the SDK cannot parse fails after the credentials provider is made.
        final RecordingProvider provider = new RecordingProvider();

        assertThatThrownBy(() -> AthenaClientFactoryImpl.build("", provider))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(provider.closed).isTrue();
    }

    private static void assertProvider(final AwsIdentity identity, final Class<?> type) {
        try (final CloseableAthenaClient athenaClient = new AthenaClientFactoryImpl().create(
                connection(identity, null))) {
            assertThat(athenaClient.credentials())
                    .isInstanceOf(CloseableAwsCredentialsProvider.class);
            assertThat(((CloseableAwsCredentialsProvider) athenaClient.credentials())
                    .getDelegate())
                    .isInstanceOf(type);
        }
    }

    // A credentials provider that records being closed.
    private static final class RecordingProvider implements AwsCredentialsProvider, AutoCloseable {

        private boolean closed;

        @Override
        public AwsCredentials resolveCredentials() {
            return AwsBasicCredentials.create("AKIAEXAMPLE", "s3cret");
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
