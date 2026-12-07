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

import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.common.shared.AwsAnonymousCredentials;
import stroom.aws.common.shared.AwsAssumeRole;
import stroom.aws.common.shared.AwsAssumeRoleRequest;
import stroom.aws.common.shared.AwsCredentials;
import stroom.aws.common.shared.AwsDefaultCredentials;
import stroom.aws.common.shared.AwsEnvironmentVariableCredentials;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.common.shared.AwsSystemPropertyCredentials;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.cache.impl.CacheManagerImpl;
import stroom.credentials.shared.AwsKeySecret;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;
import software.amazon.awssdk.services.s3.S3Client;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestS3ClientPoolImpl {

    private static final S3ClientConfig CONFIG = S3ClientConfig.builder()
            .region("eu-west-2")
            .credentials(new AwsAnonymousCredentials())
            .build();

    private final CacheManagerImpl cacheManager = new CacheManagerImpl();
    private final S3ClientPoolImpl pool = new S3ClientPoolImpl(cacheManager);

    @AfterEach
    void tearDown() {
        cacheManager.close();
    }

    @Test
    void sameKeySharesAClient() {
        final S3ClientKey key = new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE"));

        try (final PooledClient<S3Client> first = pool.getPooledS3Client(key);
                final PooledClient<S3Client> second = pool.getPooledS3Client(
                        new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE")))) {

            assertThat(second.getClient()).isSameAs(first.getClient());
        }
    }

    @Test
    void differentIdentitiesGetDifferentClients() {
        try (final PooledClient<S3Client> inline = pool.getPooledS3Client(CONFIG);
                final PooledClient<S3Client> one = pool.getPooledS3Client(
                        new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE")));
                final PooledClient<S3Client> other = pool.getPooledS3Client(
                        new S3ClientKey(CONFIG, credential("uuid-2", "AKIATWO")));
                // The same credential with a replaced key.
                final PooledClient<S3Client> replaced = pool.getPooledS3Client(
                        new S3ClientKey(CONFIG, credential("uuid-1", "AKIANEW")))) {

            assertThat(one.getClient())
                    .isNotSameAs(inline.getClient())
                    .isNotSameAs(other.getClient())
                    .isNotSameAs(replaced.getClient());
        }
    }

    @Test
    void identityKeyIsUsedForCredentials() {
        final S3ClientKey key = new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE"));

        try (final PooledClient<S3Client> pooled = pool.getPooledS3Client(key)) {
            final AwsCredentialsIdentity credentials = pooled.getClient()
                    .serviceClientConfiguration()
                    .credentialsProvider()
                    .resolveIdentity()
                    .join();
            assertThat(credentials.accessKeyId()).isEqualTo("AKIAONE");
        }
    }

    @Test
    void evictingACredentialClosesIdleClientsAndGivesNewOnes() {
        final S3ClientKey one = new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE"));
        final S3ClientKey other = new S3ClientKey(CONFIG, credential("uuid-2", "AKIATWO"));
        final S3Client oneClient = clientFor(one);
        final S3Client otherClient = clientFor(other);

        pool.evictClientsUsingCredential("uuid-1");

        // Resolved again, as a caller does when its key is refused.
        assertThat(clientFor(new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE")))).isNotSameAs(oneClient);
        assertThat(clientFor(other)).isSameAs(otherClient);
        // Closed, so it refuses work.
        assertThatThrownBy(() -> oneClient.listBuckets())
                .isInstanceOf(IllegalStateException.class);
    }

    /// A task holding an identity resolved before its credential changed must not build a client
    /// from the old key: the pool refuses the key, so the task resolves the identity again.
    @Test
    void keyResolvedBeforeItsCredentialChangedIsRefused() {
        final S3ClientKey before = new S3ClientKey(CONFIG, credential("uuid-1", "AKIAOLD"));
        final S3ClientKey otherCredential = new S3ClientKey(CONFIG, credential("uuid-2", "AKIATWO"));
        final S3ClientKey inline = new S3ClientKey(CONFIG, null);

        pool.evictClientsUsingCredential("uuid-1");

        assertThatThrownBy(() -> pool.getPooledS3Client(before))
                .isInstanceOf(StaleAwsIdentityException.class)
                .hasMessageContaining("s3-key");
        assertThatThrownBy(() -> pool.getPooledS3AsyncClient(before))
                .isInstanceOf(StaleAwsIdentityException.class);
        final S3ClientKey after = new S3ClientKey(CONFIG, credential("uuid-1", "AKIANEW"));
        assertThat(clientFor(after)).isNotNull();
        assertThat(clientFor(otherCredential)).isNotNull();
        assertThat(clientFor(inline)).isNotNull();
    }

    /// A credential that changes while it is being read must not be missed: the key is out of date
    /// from when the read began, however late the key itself is made.
    @Test
    void keyMadeAfterItsCredentialChangedMidReadIsRefused() {
        final long readStarted = System.nanoTime();
        pool.evictClientsUsingCredential("uuid-1");
        final ResolvedAwsIdentity readDuringChange = new ResolvedAwsIdentity(
                credential("uuid-1", "AKIAOLD").identity(),
                new AwsKeySecret("AKIAOLD", "s3cret"),
                "uuid-1",
                "stroom-node1a",
                "node1a",
                readStarted);
        final S3ClientKey key = new S3ClientKey(CONFIG, readDuringChange);

        assertThat(pool.isCurrent(key)).isFalse();
        assertThatThrownBy(() -> pool.getPooledS3Client(key))
                .isInstanceOf(StaleAwsIdentityException.class);
        assertThat(pool.isCurrent(new S3ClientKey(CONFIG, credential("uuid-1", "AKIANEW")))).isTrue();
        assertThat(pool.isCurrent(new S3ClientKey(CONFIG, null))).isTrue();
    }

    @Test
    void clientInUseIsClosedOnlyWhenItsLastUserIsDone() {
        final S3ClientKey key = new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE"));
        final PooledClient<S3Client> inUse = pool.getPooledS3Client(key);

        pool.evictClientsUsingCredential("uuid-1");

        // Still usable: building a request does not need the network.
        assertThat(inUse.getClient().serviceClientConfiguration().region().id()).isEqualTo("eu-west-2");
        inUse.close();
        assertThatThrownBy(() -> inUse.getClient().listBuckets())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void inlineClientsAreNotEvictedForACredential() {
        final S3Client inline = clientFor(CONFIG);

        pool.evictClientsUsingCredential("uuid-1");

        assertThat(clientFor(CONFIG)).isSameAs(inline);
    }

    /// A client evicted between being got from the cache and being borrowed must not be handed out
    /// closed: the borrow gets a new one.
    @Test
    void borrowingWhileEvictingNeverGivesAClosedClient() throws Exception {
        final ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            final CountDownLatch start = new CountDownLatch(1);
            final Future<?> evictor = executor.submit(() -> {
                await(start);
                for (int i = 0; i < 200; i++) {
                    pool.evictClientsUsingCredential("uuid-1");
                }
            });
            final CompletableFuture<?>[] borrowers = new CompletableFuture<?>[3];
            for (int b = 0; b < borrowers.length; b++) {
                borrowers[b] = CompletableFuture.runAsync(() -> {
                    await(start);
                    for (int i = 0; i < 200; i++) {
                        // Resolved afresh each time, as a key made before an eviction is refused.
                        final S3ClientKey key = new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE"));
                        try (final PooledClient<S3Client> pooled = pool.getPooledS3Client(key)) {
                            // A closed client throws here.
                            pooled.getClient().serviceClientConfiguration();
                            assertThat(pooled.getClient().utilities()).isNotNull();
                        } catch (final StaleAwsIdentityException e) {
                            // Evicted after the key was made: refused, never given a closed client.
                        }
                    }
                }, executor);
            }
            start.countDown();
            evictor.get(30, TimeUnit.SECONDS);
            CompletableFuture.allOf(borrowers).get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void keyEqualityIgnoresTheSecretButNotTheAccessKey() {
        final S3ClientKey key = new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE"));

        assertThat(key).isEqualTo(new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE")));
        assertThat(key).hasSameHashCodeAs(new S3ClientKey(CONFIG, credential("uuid-1", "AKIAONE")));
        assertThat(key).isNotEqualTo(new S3ClientKey(CONFIG, credential("uuid-1", "AKIATWO")));
        assertThat(key).isNotEqualTo(new S3ClientKey(CONFIG, null));
        assertThat(key.usesCredential("uuid-1")).isTrue();
        assertThat(key.usesCredential("uuid-2")).isFalse();
        assertThat(new S3ClientKey(CONFIG, null).usesCredential("uuid-1")).isFalse();
        assertThat(key.toString()).doesNotContain("AKIAONE").doesNotContain("s3cret");
    }

    /// The role settings decide which role a client acts as, so documents that differ only in them
    /// must not share a client.
    @Test
    void keysDifferInTheRoleSettings() {
        final S3ClientConfig roleX = CONFIG.copy()
                .assumeRole(assumeRole("arn:aws:iam::123456789012:role/X"))
                .build();
        final S3ClientConfig roleY = CONFIG.copy()
                .assumeRole(assumeRole("arn:aws:iam::123456789012:role/Y"))
                .build();

        assertThat(new S3ClientKey(roleX, null)).isNotEqualTo(new S3ClientKey(CONFIG, null));
        assertThat(new S3ClientKey(roleX, null)).isNotEqualTo(new S3ClientKey(roleY, null));
        assertThat(new S3ClientKey(roleX, null)).isEqualTo(new S3ClientKey(roleX.copy().build(), null));
        assertThat(new S3ClientKey(roleX, null))
                .hasSameHashCodeAs(new S3ClientKey(roleX.copy().build(), null));
    }

    /// Credentials with no fields are equal to others of their type, so a document read again
    /// reuses its client rather than building another.
    @Test
    void documentReadAgainSharesItsClient() {
        for (final AwsCredentials credentials : List.of(
                new AwsAnonymousCredentials(),
                new AwsDefaultCredentials(),
                new AwsEnvironmentVariableCredentials(),
                new AwsSystemPropertyCredentials())) {
            final S3ClientConfig first = CONFIG.copy().credentials(credentials).build();
            final S3ClientConfig again = JsonUtil.readValue(JsonUtil.writeValueAsString(first), S3ClientConfig.class);

            assertThat(new S3ClientKey(again, null)).isEqualTo(new S3ClientKey(first, null));
            assertThat(new S3ClientKey(again, null)).hasSameHashCodeAs(new S3ClientKey(first, null));
        }
        assertThat(new AwsDefaultCredentials()).isNotEqualTo(new AwsEnvironmentVariableCredentials());
    }

    private static AwsAssumeRole assumeRole(final String roleArn) {
        return new AwsAssumeRole(null, new AwsAssumeRoleRequest(
                roleArn, null, null, null, null, null, null, null, null, null, null, null));
    }

    // Gets the pooled client for a key, and returns it to the pool.
    private S3Client clientFor(final S3ClientKey key) {
        try (final PooledClient<S3Client> pooled = pool.getPooledS3Client(key)) {
            return pooled.getClient();
        }
    }

    private S3Client clientFor(final S3ClientConfig config) {
        return clientFor(new S3ClientKey(config, null));
    }

    private static ResolvedAwsIdentity credential(final String uuid, final String accessKeyId) {
        return new ResolvedAwsIdentity(
                AwsIdentity.builder()
                        .source(AwsIdentitySource.CREDENTIAL)
                        .credentialName("s3-key")
                        .build(),
                new AwsKeySecret(accessKeyId, "s3cret"),
                uuid,
                "stroom-node1a",
                "node1a");
    }

    private static void await(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
