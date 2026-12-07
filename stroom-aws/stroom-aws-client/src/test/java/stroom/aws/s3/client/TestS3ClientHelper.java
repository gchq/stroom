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
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.credentials.shared.AwsKeySecret;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestS3ClientHelper {

    private static final S3ClientConfig CONFIG = S3ClientConfig.builder()
            .region("eu-west-2")
            .bucketName("my-bucket")
            .build();
    private static final S3ClientKey OLD_KEY = key("old-key");
    private static final S3ClientKey NEW_KEY = key("new-key");

    private final S3ClientPool pool = Mockito.mock(S3ClientPool.class);

    /// Work that needs only the settings, such as deriving a location, resolves nothing.
    @Test
    void keyIsMadeAtTheFirstAwsCall() {
        final Deque<S3ClientKey> keys = new ArrayDeque<>(List.of(OLD_KEY));
        final S3ClientHelper helper = new S3ClientHelper(CONFIG, keys::pop, pool);
        assertThat(keys).hasSize(1);
        givenAClientFor(OLD_KEY, 5L);

        assertThat(helper.getFileSize("my-bucket", "a")).isEqualTo(5L);
        assertThat(helper.getFileSize("my-bucket", "b")).isEqualTo(5L);
        assertThat(keys).isEmpty();
    }

    /// A stream being written keeps its helper, so a credential changed meanwhile must reach it.
    @Test
    void keyIsMadeAgainOnceWhenItsCredentialChanges() {
        final Deque<S3ClientKey> keys = new ArrayDeque<>(List.of(OLD_KEY, NEW_KEY));
        final S3ClientHelper helper = new S3ClientHelper(CONFIG, keys::pop, pool);
        givenAClientFor(OLD_KEY, 5L);
        assertThat(helper.getFileSize("my-bucket", "a")).isEqualTo(5L);

        Mockito.when(pool.getPooledS3Client(OLD_KEY)).thenThrow(new StaleAwsIdentityException(OLD_KEY));
        givenAClientFor(NEW_KEY, 7L);

        assertThat(helper.getFileSize("my-bucket", "a")).isEqualTo(7L);
        assertThat(helper.getFileSize("my-bucket", "b")).isEqualTo(7L);
        assertThat(keys).isEmpty();
        Mockito.verify(pool, Mockito.times(2)).getPooledS3Client(OLD_KEY);
    }

    @Test
    void keyMadeAgainThatIsStillStaleIsNotRetriedForever() {
        final Supplier<S3ClientKey> keySource = () -> OLD_KEY;
        final S3ClientHelper helper = new S3ClientHelper(CONFIG, keySource, pool);
        Mockito.when(pool.getPooledS3Client(OLD_KEY)).thenThrow(new StaleAwsIdentityException(OLD_KEY));

        assertThatThrownBy(() -> helper.getFileSize("my-bucket", "a"))
                .isInstanceOf(StaleAwsIdentityException.class);
        Mockito.verify(pool, Mockito.times(2)).getPooledS3Client(OLD_KEY);
    }

    @Test
    void fixedKeyIsNotMadeAgain() {
        final S3ClientHelper helper = new S3ClientHelper(OLD_KEY, pool);
        Mockito.when(pool.getPooledS3Client(OLD_KEY)).thenThrow(new StaleAwsIdentityException(OLD_KEY));

        assertThatThrownBy(() -> helper.getFileSize("my-bucket", "a"))
                .isInstanceOf(StaleAwsIdentityException.class)
                .hasMessageContaining("old-key");
        Mockito.verify(pool, Mockito.times(1)).getPooledS3Client(OLD_KEY);
    }

    @SuppressWarnings("unchecked")
    private void givenAClientFor(final S3ClientKey key, final long size) {
        final S3Client s3Client = Mockito.mock(S3Client.class);
        final PooledClient<S3Client> pooledClient = Mockito.mock(PooledClient.class);
        Mockito.when(pooledClient.getClient()).thenReturn(s3Client);
        Mockito.when(s3Client.headObject(Mockito.any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().contentLength(size).build());
        Mockito.when(pool.getPooledS3Client(key)).thenReturn(pooledClient);
    }

    private static S3ClientKey key(final String credentialName) {
        return new S3ClientKey(CONFIG, new ResolvedAwsIdentity(
                AwsIdentity.builder()
                        .source(AwsIdentitySource.CREDENTIAL)
                        .credentialName(credentialName)
                        .build(),
                new AwsKeySecret("AKIA" + credentialName, "secret"),
                "uuid-" + credentialName,
                "stroom-node1a",
                "node1a"));
    }
}
