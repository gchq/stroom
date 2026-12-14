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

import stroom.aws.common.AwsClientWithCredentials;
import stroom.aws.common.AwsCredentialsProviderFactory;

import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.athena.AthenaClient;

/// Makes Amazon Athena clients with the AWS SDK, with credentials from the connection's resolved
/// AWS identity: a stored access key, a profile, Stroom's default identity, or a role assumed as
/// one of these.
class AthenaClientFactoryImpl implements AthenaClientFactory {

    @Override
    public AwsClientWithCredentials<AthenaClient> create(final ResolvedAthenaConnection connection) {
        // Each client serves one query or test, so a role's session is not renewed in the background.
        return build(connection.region(), AwsCredentialsProviderFactory.create(
                connection.identity(),
                connection.region(),
                false));
    }

    /// Builds a client with the credentials provider given, closing the provider if the client
    /// cannot be built.
    ///
    /// @param region              The AWS region.
    /// @param credentialsProvider The credentials provider, which the returned client owns.
    /// @param <P>                 The provider's type.
    /// @return A client, with its credentials provider, that the caller must close.
    static <P extends AwsCredentialsProvider & AutoCloseable> AwsClientWithCredentials<AthenaClient> build(
            final String region,
            final P credentialsProvider) {
        try {
            final AthenaClient client = AthenaClient.builder()
                    .region(Region.of(region))
                    .credentialsProvider(credentialsProvider)
                    // Several HTTP clients are on Stroom's class path, so name the one to use.
                    .httpClientBuilder(Apache5HttpClient.builder())
                    .build();
            return new AwsClientWithCredentials<>(client, credentialsProvider);
        } catch (final RuntimeException e) {
            try {
                credentialsProvider.close();
            } catch (final Exception closeException) {
                e.addSuppressed(closeException);
            }
            throw e;
        }
    }
}
