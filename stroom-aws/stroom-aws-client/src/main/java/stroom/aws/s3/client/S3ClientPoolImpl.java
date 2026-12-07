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

import stroom.aws.common.AwsCredentialsProviderFactory;
import stroom.aws.common.CloseableAwsCredentialsProvider;
import stroom.aws.s3.shared.AwsHttpConfig;
import stroom.aws.s3.shared.AwsProxyConfig;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.cache.api.CacheManager;
import stroom.cache.api.LoadingStroomCache;
import stroom.util.cache.CacheConfig;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.time.StroomDuration;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.crt.S3CrtHttpConfiguration;
import software.amazon.awssdk.services.s3.crt.S3CrtProxyConfiguration;
import software.amazon.awssdk.services.s3.crt.S3CrtRetryConfiguration;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

@Singleton
public class S3ClientPoolImpl implements S3ClientPool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3ClientPoolImpl.class);
    private static final StroomDuration EXPIRE_AFTER_ACCESS_DURATION = StroomDuration.ofHours(1);
    private static final int MAX_CACHE_SIZE = 100;

    public static final String CACHE_NAME_SYNC = "S3 Client Cache (Sync)";
    public static final String CACHE_NAME_ASYNC = "S3 Client Cache (Async)";

    // A client can be evicted between being got from the cache and being borrowed. The next get
    // then loads a new one, so a few tries are always enough.
    private static final int MAX_BORROW_TRIES = 5;

    private final LoadingStroomCache<S3ClientKey, PooledClientImpl<S3Client>> syncCache;
    private final LoadingStroomCache<S3ClientKey, PooledClientImpl<S3AsyncClient>> asyncCache;
    // When each stored credential was last changed or deleted, as System.nanoTime(), so a key
    // resolved before then is refused rather than used to build a client with the old key. One
    // entry per credential ever changed while this node runs.
    private final Map<String, Long> credentialChangedNanos = new ConcurrentHashMap<>();

    @Inject
    public S3ClientPoolImpl(final CacheManager cacheManager) {

        this.syncCache = cacheManager.createLoadingCache(
                CACHE_NAME_SYNC,
                () -> CacheConfig.builder()
                        .maximumSize(MAX_CACHE_SIZE)
                        .expireAfterAccess(EXPIRE_AFTER_ACCESS_DURATION)
                        .build(),
                key -> {
                    final CloseableAwsCredentialsProvider credentialsProvider = createCredentialsProvider(key);
                    try {
                        final S3Client client = createClient(key.getConfig(), credentialsProvider);
                        return new PooledClientImpl<>(client, credentialsProvider, key);
                    } catch (final RuntimeException e) {
                        credentialsProvider.close();
                        throw e;
                    }
                },
                (key, pooledClient) -> {
                    LOGGER.debug("Evicting S3Client for key: {}", key);
                    pooledClient.setEvicted();
                });

        this.asyncCache = cacheManager.createLoadingCache(
                CACHE_NAME_ASYNC,
                () -> CacheConfig.builder()
                        .maximumSize(MAX_CACHE_SIZE)
                        .expireAfterAccess(EXPIRE_AFTER_ACCESS_DURATION)
                        .build(),
                key -> {
                    final CloseableAwsCredentialsProvider credentialsProvider = createCredentialsProvider(key);
                    try {
                        final S3AsyncClient client = createAsyncClient(key.getConfig(), credentialsProvider);
                        return new PooledClientImpl<>(client, credentialsProvider, key);
                    } catch (final RuntimeException e) {
                        credentialsProvider.close();
                        throw e;
                    }
                },
                (key, pooledClient) -> {
                    LOGGER.debug("Evicting S3AsyncClient for key: {}", key);
                    pooledClient.setEvicted();
                });
    }

    @Override
    public PooledClient<S3Client> getPooledS3Client(final S3ClientKey key) {
        return borrowCurrent(syncCache, key);
    }

    @Override
    public PooledClient<S3AsyncClient> getPooledS3AsyncClient(final S3ClientKey key) {
        return borrowCurrent(asyncCache, key);
    }

    @Override
    public void evictClientsUsingCredential(final String credentialUuid) {
        LOGGER.debug("evictClientsUsingCredential() - credentialUuid: {}", credentialUuid);
        // Recorded first, so a borrow that starts after the clients are evicted is refused.
        credentialChangedNanos.put(credentialUuid, System.nanoTime());
        syncCache.invalidateEntries((key, pooledClient) -> key.usesCredential(credentialUuid));
        asyncCache.invalidateEntries((key, pooledClient) -> key.usesCredential(credentialUuid));
    }

    // Borrows a client, unless the key's credential changed after the key was made. Checked again
    // after borrowing, as the credential may change while the client is built.
    private <T extends AutoCloseable> PooledClient<T> borrowCurrent(
            final LoadingStroomCache<S3ClientKey, PooledClientImpl<T>> cache,
            final S3ClientKey key) {
        throwIfStale(key);
        final PooledClient<T> pooledClient = borrow(cache, key);
        try {
            throwIfStale(key);
        } catch (final StaleAwsIdentityException e) {
            pooledClient.close();
            // Built from the old key, so no current key should use it.
            cache.invalidate(key);
            throw e;
        }
        return pooledClient;
    }

    @Override
    public boolean isCurrent(final S3ClientKey key) {
        final String credentialUuid = key.getCredentialUuid();
        if (credentialUuid == null) {
            return true;
        }
        final Long changedNanos = credentialChangedNanos.get(credentialUuid);
        return changedNanos == null || !key.madeAtOrBefore(changedNanos);
    }

    private void throwIfStale(final S3ClientKey key) {
        if (!isCurrent(key)) {
            LOGGER.debug("throwIfStale() - credential changed after it was read, key: {}", key);
            throw new StaleAwsIdentityException(key);
        }
    }

    private static <T extends AutoCloseable> PooledClient<T> borrow(
            final LoadingStroomCache<S3ClientKey, PooledClientImpl<T>> cache,
            final S3ClientKey key) {
        Objects.requireNonNull(key);
        for (int i = 0; i < MAX_BORROW_TRIES; i++) {
            final PooledClientImpl<T> pooledClient = cache.get(key);
            if (pooledClient.tryBorrow()) {
                return pooledClient;
            }
            LOGGER.debug("borrow() - client evicted before it could be borrowed, trying again, key: {}", key);
        }
        throw new IllegalStateException("Unable to borrow an S3 client after " + MAX_BORROW_TRIES + " tries");
    }

    private S3AsyncClient createAsyncClient(final S3ClientConfig s3ClientConfig,
                                            final CloseableAwsCredentialsProvider awsCredentialsProvider) {
        LOGGER.debug("Creating S3AsyncClient for s3ClientConfig: {}", s3ClientConfig);
        return S3AsyncClient
                .crtBuilder()
                .credentialsProvider(awsCredentialsProvider)
                .region(createRegion(s3ClientConfig.getRegion()))
                .minimumPartSizeInBytes(s3ClientConfig.getMinimalPartSizeInBytes())
                .targetThroughputInGbps(s3ClientConfig.getTargetThroughputInGbps())
                .maxConcurrency(s3ClientConfig.getMaxConcurrency())
                .endpointOverride(createUri(s3ClientConfig.getEndpointOverride()))
                .checksumValidationEnabled(s3ClientConfig.getChecksumValidationEnabled())
                .initialReadBufferSizeInBytes(s3ClientConfig.getReadBufferSizeInBytes())
                .httpConfiguration(createHttpConfiguration(s3ClientConfig.getHttpConfiguration()))
                .retryConfiguration(S3CrtRetryConfiguration
                        .builder()
                        .numRetries(s3ClientConfig.getNumRetries())
                        .build())
                .accelerate(s3ClientConfig.getAccelerate())
                .forcePathStyle(s3ClientConfig.getForcePathStyle())
                .crossRegionAccessEnabled(s3ClientConfig.isCrossRegionAccessEnabled())
                .thresholdInBytes(s3ClientConfig.getThresholdInBytes())
                .build();
    }

    private S3Client createClient(final S3ClientConfig s3ClientConfig,
                                  final CloseableAwsCredentialsProvider awsCredentialsProvider) {
        LOGGER.debug("Creating S3Client for s3ClientConfig: {}", s3ClientConfig);
        return S3Client
                .builder()
                .credentialsProvider(awsCredentialsProvider)
                .region(createRegion(s3ClientConfig.getRegion()))
                .endpointOverride(createUri(s3ClientConfig.getEndpointOverride()))
                .accelerate(s3ClientConfig.getAccelerate())
                .forcePathStyle(s3ClientConfig.getForcePathStyle())
                .crossRegionAccessEnabled(s3ClientConfig.isCrossRegionAccessEnabled())
                .build();
    }

    private URI createUri(final String uri) {
        return NullSafe.mapNonBlankString(uri, URI::create);
    }

    private Region createRegion(final String region) {
        return NullSafe.mapNonBlankString(region, Region::of);
    }

    private S3CrtHttpConfiguration createHttpConfiguration(final AwsHttpConfig awsHttpConfig) {
        if (awsHttpConfig == null) {
            return null;
        }

        return S3CrtHttpConfiguration
                .builder()
                .connectionTimeout(Duration.parse(awsHttpConfig.getConnectionTimeout()))
                .trustAllCertificatesEnabled(awsHttpConfig.getTrustAllCertificatesEnabled())
                .proxyConfiguration(createProxyConfiguration(awsHttpConfig.getProxyConfiguration()))
                .build();
    }

    private S3CrtProxyConfiguration createProxyConfiguration(final AwsProxyConfig awsProxyConfig) {
        if (awsProxyConfig == null) {
            return null;
        }

        return S3CrtProxyConfiguration
                .builder()
                .host(awsProxyConfig.getHost())
                .port(awsProxyConfig.getPort())
                .scheme(awsProxyConfig.getScheme())
                .username(awsProxyConfig.getUsername())
                .password(awsProxyConfig.getPassword())
                .useSystemPropertyValues(awsProxyConfig.getUseSystemPropertyValues())
                .build();
    }

    private CloseableAwsCredentialsProvider createCredentialsProvider(final S3ClientKey key) {
        final S3ClientConfig s3ClientConfig = key.getConfig();
        if (key.getIdentity() != null) {
            return AwsCredentialsProviderFactory.create(key.getIdentity(), s3ClientConfig.getRegion());
        }
        return AwsCredentialsProviderFactory.create(
                s3ClientConfig.getCredentials(),
                s3ClientConfig.getAssumeRole(),
                s3ClientConfig.getRegion());
    }


    // --------------------------------------------------------------------------------


    private static class PooledClientImpl<T extends AutoCloseable> implements PooledClient<T> {

        private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PooledClientImpl.class);

        private final T client;
        // Owned by this pooled client, as the AWS client does not close it.
        private final CloseableAwsCredentialsProvider credentialsProvider;
        private final S3ClientKey key;
        // Guarded by this, so a client is never borrowed after it is evicted and closed.
        private int refCount;
        private boolean evicted;
        private boolean closed;

        private PooledClientImpl(final T client,
                                 final CloseableAwsCredentialsProvider credentialsProvider,
                                 final S3ClientKey key) {
            this.client = client;
            this.credentialsProvider = credentialsProvider;
            this.key = key;
        }

        @Override
        public T getClient() {
            return client;
        }

        // Returns false if the client has been evicted, so the caller gets another from the cache.
        private synchronized boolean tryBorrow() {
            LOGGER.debug("tryBorrow() - {}", this);
            if (evicted) {
                return false;
            }
            refCount++;
            return true;
        }

        private void setEvicted() {
            final boolean closeNow;
            synchronized (this) {
                LOGGER.debug("setEvicted() - {}", this);
                closeNow = !evicted && refCount == 0;
                evicted = true;
            }
            if (closeNow) {
                // Nothing holds it, so close it now.
                closeClient();
            }
        }

        @Override
        public void close() {
            final boolean closeNow;
            synchronized (this) {
                LOGGER.debug("close() - {}", this);
                if (refCount > 0) {
                    refCount--;
                }
                // Evicted, and this was its last user.
                closeNow = evicted && refCount == 0;
            }
            if (closeNow) {
                closeClient();
            }
        }

        private void closeClient() {
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
            }
            LOGGER.debug("closeClient() - {}", this);
            try {
                client.close();
            } catch (final Exception e) {
                // Swallow the ex as it is not really the caller's problem
                LOGGER.error(() -> LogUtil.message("Error closing client with key {} - {}",
                        key, LogUtil.exceptionMessage(e)), e);
            }
            // Logs rather than throws any failure.
            credentialsProvider.close();
        }

        @Override
        public synchronized String toString() {
            return "PooledClientImpl{" +
                   "client=" + client +
                   ", key=" + key +
                   ", refCount=" + refCount +
                   ", evicted=" + evicted +
                   ", closed=" + closed +
                   '}';
        }
    }
}
