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

package stroom.aws.s3.client;

import stroom.aws.s3.shared.S3ClientConfig;

import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Client;

import java.util.Objects;
import java.util.function.Function;

public interface S3ClientPool {

    /**
     * Get a pooled {@link S3Client} corresponding to the supplied {@link S3ClientConfig}, using
     * the credentials in the config.
     * <p>
     * The {@link PooledClient} object must be used within a try-with-resources block or closed after
     * use. Do not call close() on the contained client object though.
     * </p>
     */
    default PooledClient<S3Client> getPooledS3Client(final S3ClientConfig config) {
        return getPooledS3Client(new S3ClientKey(config, null));
    }

    /**
     * Get a pooled {@link S3AsyncClient} corresponding to the supplied {@link S3ClientConfig},
     * using the credentials in the config.
     * <p>
     * The {@link PooledClient} object must be used within a try-with-resources block or closed after
     * use. Do not call close() on the contained client object though.
     * </p>
     */
    default PooledClient<S3AsyncClient> getPooledS3AsyncClient(final S3ClientConfig config) {
        return getPooledS3AsyncClient(new S3ClientKey(config, null));
    }

    /// Gets a pooled [S3Client] for the settings and AWS identity in the key. The pooled client must
    /// be closed after use, for example with try-with-resources, but not the client it holds.
    ///
    /// @param key The settings and, optionally, the resolved AWS identity.
    /// @return The pooled client.
    /// @throws StaleAwsIdentityException If the identity's stored credential changed after it was
    ///                                   resolved.
    PooledClient<S3Client> getPooledS3Client(S3ClientKey key);

    /// Gets a pooled [S3AsyncClient] for the settings and AWS identity in the key. The pooled
    /// client must be closed after use, for example with try-with-resources, but not the client it
    /// holds.
    ///
    /// @param key The settings and, optionally, the resolved AWS identity.
    /// @return The pooled client.
    /// @throws StaleAwsIdentityException If the identity's stored credential changed after it was
    ///                                   resolved.
    PooledClient<S3AsyncClient> getPooledS3AsyncClient(S3ClientKey key);

    /// Removes every pooled client built from a stored credential. A client in use is closed once
    /// its last user is done. From then on, a key whose identity was resolved before this call is
    /// refused with [StaleAwsIdentityException], so its caller resolves the identity again and
    /// uses the credential as it is now.
    ///
    /// @param credentialUuid The UUID of the credential.
    void evictClientsUsingCredential(String credentialUuid);

    /// @param key The settings and, optionally, the resolved AWS identity.
    /// @return False if the key's stored credential changed after it was read, so borrowing a
    ///         client for it would throw [StaleAwsIdentityException].
    boolean isCurrent(S3ClientKey key);

    /// Does some work with a pooled [S3Client] that uses the credentials in the S3 client settings,
    /// returning it to the pool afterwards.
    ///
    /// @param config The S3 client settings.
    /// @param work   The work to do with the client.
    /// @param <T>    The type of the work's result.
    /// @return The work's result.
    default <T> T getWithS3Client(final S3ClientConfig config,
                                  final Function<S3Client, T> work) {
        Objects.requireNonNull(config);
        return getWithS3Client(new S3ClientKey(config, null), work);
    }

    /// Does some work with a pooled [S3AsyncClient] that uses the credentials in the S3 client
    /// settings, returning it to the pool afterwards.
    ///
    /// @param config The S3 client settings.
    /// @param work   The work to do with the client.
    /// @param <T>    The type of the work's result.
    /// @return The work's result.
    default <T> T getWithAsyncS3Client(final S3ClientConfig config,
                                       final Function<S3AsyncClient, T> work) {
        Objects.requireNonNull(config);
        return getWithAsyncS3Client(new S3ClientKey(config, null), work);
    }

    /// Does some work with a pooled [S3Client], returning it to the pool afterwards.
    ///
    /// @param key  The settings and, optionally, the resolved AWS identity.
    /// @param work The work to do with the client.
    /// @param <T>  The type of the work's result.
    /// @return The work's result.
    default <T> T getWithS3Client(final S3ClientKey key,
                                  final Function<S3Client, T> work) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(work);
        try (final PooledClient<S3Client> pooledClient = getPooledS3Client(key)) {
            return work.apply(pooledClient.getClient());
        }
    }

    /// Does some work with a pooled [S3AsyncClient], returning it to the pool afterwards.
    ///
    /// @param key  The settings and, optionally, the resolved AWS identity.
    /// @param work The work to do with the client.
    /// @param <T>  The type of the work's result.
    /// @return The work's result.
    default <T> T getWithAsyncS3Client(final S3ClientKey key,
                                       final Function<S3AsyncClient, T> work) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(work);
        try (final PooledClient<S3AsyncClient> pooledClient = getPooledS3AsyncClient(key)) {
            return work.apply(pooledClient.getClient());
        }
    }
}
