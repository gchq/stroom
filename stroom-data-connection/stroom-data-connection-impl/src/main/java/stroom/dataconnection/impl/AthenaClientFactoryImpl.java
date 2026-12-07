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

import stroom.credentials.shared.AwsKeySecret;
import stroom.util.shared.NullSafe;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.athena.AthenaClient;

/// Makes Amazon Athena clients with the AWS SDK.
///
/// A static access key from a Credential is used if the document names one, with its session token
/// if it has one. Otherwise the default
/// credentials chain gives Stroom's own AWS identity: environment variables, system properties, web
/// identity, the shared profile file or the instance or container role.
class AthenaClientFactoryImpl implements AthenaClientFactory {

    @Override
    public AthenaClient create(final ResolvedAthenaConnection connection) {
        return AthenaClient.builder()
                .region(Region.of(connection.region()))
                .credentialsProvider(credentialsProvider(connection))
                // Several HTTP clients are on Stroom's class path, so name the one to use.
                .httpClientBuilder(Apache5HttpClient.builder())
                .build();
    }

    private static AwsCredentialsProvider credentialsProvider(final ResolvedAthenaConnection connection) {
        if (connection.awsKey() == null) {
            return DefaultCredentialsProvider.builder().build();
        }
        return StaticCredentialsProvider.create(credentials(connection.awsKey()));
    }

    /// Makes AWS credentials from a stored access key. Package-private for testing.
    ///
    /// @param awsKey The access key, with a session token if it is temporary.
    /// @return Session credentials if the key has a non-blank session token, otherwise basic
    /// credentials of the access key ID and secret access key alone.
    static AwsCredentials credentials(final AwsKeySecret awsKey) {
        if (NullSafe.isBlankString(awsKey.getSessionToken())) {
            return AwsBasicCredentials.create(awsKey.getAccessKeyId(), awsKey.getSecretAccessKey());
        }
        return AwsSessionCredentials.create(
                awsKey.getAccessKeyId(),
                awsKey.getSecretAccessKey(),
                awsKey.getSessionToken());
    }
}
