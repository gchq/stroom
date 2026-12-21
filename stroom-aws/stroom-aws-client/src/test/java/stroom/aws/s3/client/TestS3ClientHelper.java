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
import stroom.util.shared.Range;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.Abortable;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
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

    /// A stream keeps its key to the end, so a credential changed meanwhile applies to the next one.
    @Test
    void keyIsMadeOnlyOnce() {
        final Deque<S3ClientKey> keys = new ArrayDeque<>(List.of(OLD_KEY, NEW_KEY));
        final S3ClientHelper helper = new S3ClientHelper(CONFIG, keys::pop, pool);
        givenAClientFor(OLD_KEY, 5L);
        givenAClientFor(NEW_KEY, 7L);

        assertThat(helper.getFileSize("my-bucket", "a")).isEqualTo(5L);
        assertThat(helper.getFileSize("my-bucket", "b")).isEqualTo(5L);
        assertThat(keys).containsExactly(NEW_KEY);
        Mockito.verify(pool, Mockito.never()).getPooledS3Client(NEW_KEY);
    }

    /// A volume refused by the rules is tried again at its next AWS call, rather than failing for
    /// good on the first.
    @Test
    void keyThatCannotBeMadeIsTriedAgain() {
        final Deque<Supplier<S3ClientKey>> attempts = new ArrayDeque<>(List.of(
                () -> {
                    throw new IllegalStateException("Refused");
                },
                () -> OLD_KEY));
        final S3ClientHelper helper = new S3ClientHelper(CONFIG, () -> attempts.pop().get(), pool);
        givenAClientFor(OLD_KEY, 5L);

        assertThatThrownBy(() -> helper.getFileSize("my-bucket", "a"))
                .hasMessage("Refused");
        assertThat(helper.getFileSize("my-bucket", "a")).isEqualTo(5L);
    }

    /// A stream is read after it is returned, so its client stays borrowed until the stream is
    /// closed, and then is returned once however often the stream is closed.
    @Test
    @SuppressWarnings("unchecked")
    void streamKeepsItsClientUntilClosed() throws IOException {
        final S3Client s3Client = Mockito.mock(S3Client.class);
        final PooledClient<S3Client> pooledClient = Mockito.mock(PooledClient.class);
        Mockito.when(pooledClient.getClient()).thenReturn(s3Client);
        Mockito.when(pool.getPooledS3Client(OLD_KEY)).thenReturn(pooledClient);
        Mockito.when(s3Client.getObject(Mockito.any(GetObjectRequest.class)))
                .thenReturn(new ResponseInputStream<>(
                        GetObjectResponse.builder().build(),
                        AbortableInputStream.create(new ByteArrayInputStream(new byte[]{1, 2}))));
        final S3ClientHelper helper = new S3ClientHelper(OLD_KEY, pool);

        final ResponseInputStream<GetObjectResponse> stream = helper.getObject("my-bucket", "a");
        Mockito.verify(pooledClient, Mockito.never()).close();
        assertThat(stream.readAllBytes()).containsExactly(1, 2);

        stream.close();
        stream.close();
        Mockito.verify(pooledClient, Mockito.times(1)).close();
    }

    /// A reader that gives up part way aborts the stream rather than closing it.
    @Test
    @SuppressWarnings("unchecked")
    void abortedStreamReturnsItsClientOnce() throws IOException {
        final PooledClient<S3Client> pooledClient = Mockito.mock(PooledClient.class);
        final Abortable inner = Mockito.mock(Abortable.class);
        final ResponseInputStream<GetObjectResponse> stream = S3ClientHelper.keepBorrowedUntilClosed(
                pooledClient,
                new ResponseInputStream<>(
                        GetObjectResponse.builder().build(),
                        AbortableInputStream.create(new ByteArrayInputStream(new byte[]{1, 2}), inner)));

        stream.abort();
        stream.close();

        Mockito.verify(inner).abort();
        Mockito.verify(pooledClient, Mockito.times(1)).close();
    }

    @Test
    @SuppressWarnings("unchecked")
    void failedGetReturnsItsClient() {
        final S3Client s3Client = Mockito.mock(S3Client.class);
        final PooledClient<S3Client> pooledClient = Mockito.mock(PooledClient.class);
        Mockito.when(pooledClient.getClient()).thenReturn(s3Client);
        Mockito.when(pool.getPooledS3Client(OLD_KEY)).thenReturn(pooledClient);
        Mockito.when(s3Client.getObject(Mockito.any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("Gone").build());
        final S3ClientHelper helper = new S3ClientHelper(OLD_KEY, pool);

        assertThatThrownBy(() -> helper.getObjectByteRange("my-bucket", "a", new Range<>(0L, 10L)))
                .isInstanceOf(NoSuchKeyException.class);
        Mockito.verify(pooledClient).close();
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
